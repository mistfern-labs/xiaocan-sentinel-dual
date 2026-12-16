package com.xiaocan.sentinel.dual;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

/** Encrypted event wire format for the optional two-device relay. */
final class RelayWire {
    static final long CACHE_WINDOW = 12 * 60 * 60 * 1000L;
    private static final int MAX_PACKET = 3900;
    private static final int MAX_STREAM = 2_000_000;
    private static final SecureRandom random = new SecureRandom();
    private static final Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    private final SecretKeySpec key;
    private final String baseUrl;
    final String topic;

    static String generate() {
        byte[] data = new byte[16];
        random.nextBytes(data);
        return encoder.encodeToString(data);
    }

    RelayWire(String code) throws Exception {
        this(code, "https://ntfy.sh");
    }

    RelayWire(String code, String origin) throws Exception {
        if (!code.matches("[a-zA-Z0-9_-]{22}") ||
                !encoder.encodeToString(Base64.getUrlDecoder().decode(code)).equals(code))
            throw new IllegalArgumentException("invalid pairing code");
        URI uri = new URI(origin);
        String scheme = uri.getScheme();
        boolean localHttp = "http".equalsIgnoreCase(scheme) &&
                ("127.0.0.1".equals(uri.getHost()) || "localhost".equalsIgnoreCase(uri.getHost()));
        if ((!"https".equalsIgnoreCase(scheme) && !localHttp) || uri.getHost() == null ||
                uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null ||
                (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath())))
            throw new IllegalArgumentException("invalid relay origin");
        baseUrl = scheme + "://" + uri.getRawAuthority();
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        key = new SecretKeySpec(hash.digest(("key1:" + code).getBytes(StandardCharsets.UTF_8)), "AES");
        topic = "xc1-" + encoder.encodeToString(hash.digest(("topic1:" + code).getBytes(StandardCharsets.UTF_8)));
    }

    private Cipher cipher(int mode, byte[] nonce) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(128, nonce));
        c.updateAAD(topic.getBytes(StandardCharsets.US_ASCII));
        return c;
    }

    String seal(String title, String detail, int priority, long now, boolean gap) throws Exception {
        if (priority < 0 || priority > 2) throw new IllegalArgumentException("invalid priority");
        JSONObject event = new JSONObject()
                .put("kind", "event")
                .put("id", generate())
                .put("at", now)
                .put("priority", priority)
                .put("gap", gap)
                .put("title", clip(title, 100))
                .put("detail", clip(detail, 400));
        return seal(event);
    }

    String sealAck(String eventId, long now) throws Exception {
        if (!validId(eventId)) throw new IllegalArgumentException("invalid event id");
        return seal(new JSONObject().put("kind", "ack").put("id", generate())
                .put("ref", eventId).put("at", now));
    }

    private String seal(JSONObject event) throws Exception {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        byte[] payload = cipher(Cipher.ENCRYPT_MODE, nonce)
                .doFinal(event.toString().getBytes(StandardCharsets.UTF_8));
        String sealed = encoder.encodeToString(nonce) + "." + encoder.encodeToString(payload);
        if (sealed.length() > MAX_PACKET) throw new IOException("relay packet too large");
        return sealed;
    }

    static String clip(String text, int limit) {
        String value = text == null ? "" : text;
        if (value.codePointCount(0, value.length()) <= limit) return value;
        return value.substring(0, value.offsetByCodePoints(0, limit)) + "…";
    }

    JSONObject open(String line, long now) throws Exception {
        if (line == null || line.length() > MAX_PACKET || line.indexOf('.') != 16)
            throw new IOException("invalid relay packet");
        Base64.Decoder decoder = Base64.getUrlDecoder();
        byte[] nonce = decoder.decode(line.substring(0, 16));
        if (nonce.length != 12) throw new IOException("invalid relay nonce");
        byte[] clear = cipher(Cipher.DECRYPT_MODE, nonce).doFinal(decoder.decode(line.substring(17)));
        JSONObject event = new JSONObject(new String(clear, StandardCharsets.UTF_8));
        String kind = event.getString("kind");
        long at = event.getLong("at");
        if (!validId(event.getString("id")) || at < 0 || at > now + 120_000L)
            throw new IOException("invalid relay event metadata");
        if (now - at > CACHE_WINDOW) throw new ExpiredEventException();
        if ("event".equals(kind)) {
            int priority = event.getInt("priority");
            if (priority < 0 || priority > 2 || event.getString("title").length() > 400 ||
                    event.getString("detail").length() > 1600)
                throw new IOException("invalid relay event fields");
        } else if ("ack".equals(kind)) {
            if (!validId(event.getString("ref"))) throw new IOException("invalid relay acknowledgement");
        } else {
            throw new IOException("unknown relay event");
        }
        return event;
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-zA-Z0-9_-]{22}");
    }

    interface Sink { void accept(JSONObject event) throws Exception; }

    static final class HistoryGapException extends IOException {
        HistoryGapException() { super("relay history truncated by service"); }
    }

    private static final class ExpiredEventException extends IOException {
        ExpiredEventException() { super("relay event expired"); }
    }

    void read(InputStream input, long now, Sink sink) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        int total = 0;
        StringBuilder line = new StringBuilder();
        for (int ch; (ch = reader.read()) != -1;) {
            if (++total > MAX_STREAM || line.length() > 16_384) throw new IOException("relay response too large");
            if (ch != '\n') {
                line.append((char) ch);
                continue;
            }
            consume(line, now, sink);
            line.setLength(0);
        }
        if (line.length() > 0) consume(line, now, sink);
    }

    private void consume(StringBuilder line, long now, Sink sink) throws Exception {
        if (line.length() == 0) return;
        JSONObject wrapper;
        try {
            wrapper = new JSONObject(line.toString());
        } catch (JSONException malformed) {
            throw new IOException("invalid relay response", malformed);
        }
        if (!"message".equals(wrapper.optString("event"))) return;
        JSONObject event;
        try {
            event = open(wrapper.getString("message"), now);
            event.put("_server_id", wrapper.optString("id", ""));
        } catch (ExpiredEventException expired) {
            sink.accept(new JSONObject().put("kind", "gap")
                    .put("_server_id", wrapper.optString("id", "")));
            return;
        } catch (Exception malformed) {
            sink.accept(new JSONObject().put("kind", "gap")
                    .put("_server_id", wrapper.optString("id", "")));
            return;
        }
        sink.accept(event);
    }

    void exchange(String sealed, Sink sink) throws Exception {
        exchange(sealed, "", sink);
    }

    void exchange(String sealed, String cursor, Sink sink) throws Exception {
        boolean send = sealed != null;
        String query = "poll=1&since=" + URLEncoder.encode(cursor == null || cursor.isEmpty() ? "all" : cursor,
                StandardCharsets.UTF_8);
        URL url = new URL(baseUrl + "/" + topic + (send ? "" : "/json?" + query));
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(10_000);
            connection.setUseCaches(false);
            if (send) {
                byte[] bytes = sealed.getBytes(StandardCharsets.US_ASCII);
                connection.setDoOutput(true);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                connection.setRequestProperty("Firebase", "no");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            }
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("relay request failed");
            if (!send) {
                if ("1".equals(connection.getHeaderField("X-Messages-Truncated")))
                    sink.accept(new JSONObject().put("kind", "gap"));
                try (InputStream input = connection.getInputStream()) {
                    read(input, System.currentTimeMillis(), sink);
                }
            } else {
                try (InputStream input = connection.getInputStream()) { while (input.read() != -1) { } }
            }
        } finally {
            connection.disconnect();
        }
    }
}
