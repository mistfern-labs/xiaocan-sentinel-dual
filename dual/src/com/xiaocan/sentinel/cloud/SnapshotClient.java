package com.xiaocan.sentinel.cloud;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Read-only client for a user-approved, first-party HTTPS origin. Never calls activity providers. */
public final class SnapshotClient {
    private static final Pattern AREA = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern BEARER = Pattern.compile("[A-Za-z0-9._~\\-]{32,128}");
    private static final Pattern ETAG = Pattern.compile("\"[0-9a-f]{64}\"");
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 12000;
    private static final long BODY_DEADLINE_NS = 20_000_000_000L;

    /** Called on a background thread. Return a read-only token from an external secret store. */
    public interface TokenProvider { String getReadToken(); }

    private final String origin;
    private final TokenProvider tokenProvider;

    public SnapshotClient(String approvedHttpsOrigin, TokenProvider tokenProvider) {
        if (tokenProvider == null) throw new IllegalArgumentException("Read token provider required");
        this.origin = checkedOrigin(approvedHttpsOrigin);
        this.tokenProvider = tokenProvider;
    }

    private static String checkedOrigin(String value) {
        if (value == null) throw new IllegalArgumentException("HTTPS origin required");
        try {
            URI uri = new URI(value);
            int port = uri.getPort();
            String path = uri.getRawPath();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !(path.isEmpty() || "/".equals(path))
                    || port == 0 || port > 65535) {
                throw new IllegalArgumentException("Provide an HTTPS origin without path or credentials");
            }
            return new URI("https", null, uri.getHost().toLowerCase(Locale.ROOT),
                    port == 443 ? -1 : port, null, null, null).toASCIIString();
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("Invalid HTTPS origin");
        }
    }

    public static String checkedArea(String area) {
        if (area == null || !AREA.matcher(area).matches()) {
            throw new IllegalArgumentException("Provide a public, non-identifying area ID");
        }
        return area;
    }

    static boolean validEtag(String etag) {
        return etag != null && ETAG.matcher(etag).matches();
    }

    public String origin() { return origin; }

    Response get(String area, Snapshot.Source source, String etag) throws IOException {
        checkedArea(area);
        if (source == null) throw new IllegalArgumentException("Source required");
        String token = tokenProvider.getReadToken();
        if (token == null || !BEARER.matcher(token).matches()) {
            return new Response(401, null, null);
        }
        URL url = URI.create(origin + "/v1/snapshot?area=" + area + "&source=" + source.wireName()).toURL();
        return request(url, token, etag, Snapshot.MAX_BODY_BYTES);
    }

    public String events(String area, String source, long cursor) throws IOException {
        checkedArea(area);
        if (!("pair".equals(source) || "xiaocan".equals(source) || "waimai".equals(source)))
            throw new IllegalArgumentException();
        String token = tokenProvider.getReadToken();
        if (token == null || !BEARER.matcher(token).matches()) throw new IOException("AUTH");
        URL url = URI.create(origin + "/v1/events?area=" + area + "&source=" + source
                + (cursor < 0 ? "" : "&after=" + cursor)).toURL();
        Response response = request(url, token, null, 512 * 1024);
        if (response.status == 200) return response.body;
        if (response.status == 410 && response.body != null) {
            try {
                if ("CURSOR_GONE".equals(new org.json.JSONObject(response.body).optString("error")))
                    throw new IOException("CURSOR_GONE");
            } catch (org.json.JSONException ignored) { }
        }
        throw new IOException("HTTP " + response.status);
    }

    private Response request(URL url, String token, String etag, int limit) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Cache-Control", "no-cache");
        connection.setRequestProperty("Authorization", "Bearer " + token);
        if (validEtag(etag)) connection.setRequestProperty("If-None-Match", etag);
        try {
            int status = connection.getResponseCode();
            String responseTag = connection.getHeaderField("ETag");
            if (status != 200) {
                if (status == 410 && connection.getErrorStream() != null) {
                    try (InputStream error = connection.getErrorStream()) {
                        return new Response(status, responseTag, decodeUtf8(readBounded(error,4096,BODY_DEADLINE_NS)));
                    }
                }
                return new Response(status, responseTag, null);
            }
            String contentType = connection.getContentType();
            String mediaType = contentType == null ? "" : contentType.split(";", 2)[0].trim();
            if (!"application/json".equalsIgnoreCase(mediaType)) throw new InvalidResponseException();
            long length = connection.getContentLengthLong();
            if (length > limit) throw new InvalidResponseException();
            try (InputStream in = connection.getInputStream()) {
                byte[] bytes = readBounded(in, limit, BODY_DEADLINE_NS);
                return new Response(status, responseTag, decodeUtf8(bytes));
            }
        } finally {
            connection.disconnect();
        }
    }

    static byte[] readBounded(InputStream input, int max, long maxNs) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long start = System.nanoTime();
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > max - output.size() || (maxNs > 0 && System.nanoTime() - start > maxNs)) {
                throw new InvalidResponseException();
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    static String decodeUtf8(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }

    static final class InvalidResponseException extends IOException {
        private static final long serialVersionUID = 1L;
        InvalidResponseException() { super("Invalid or oversized snapshot"); }
    }

    static final class Response {
        final int status;
        final String etag;
        final String body;

        Response(int status, String etag, String body) {
            this.status = status;
            this.etag = etag;
            this.body = body;
        }
    }
}
