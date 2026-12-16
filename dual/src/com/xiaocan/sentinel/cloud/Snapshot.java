package com.xiaocan.sentinel.cloud;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** One complete, immutable observation for one server area and source. */
public final class Snapshot {
    public enum Source {
        XIAOCAN("xiaocan"), WAIMAI("waimai");
        private final String wireName;

        Source(String wireName) { this.wireName = wireName; }
        public String wireName() { return wireName; }
    }

    // The server accepts 128 KiB of ingest JSON. GET also includes the 64-hex version.
    static final int MAX_BODY_BYTES = 129 * 1024;
    private static final int MAX_CARDS = 500;
    private static final long MAX_OBSERVATION_MS = 86_400_000L;
    private static final Pattern VERSION = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final long MAX_SAFE_INTEGER = 9007199254740991L;

    private final String area;
    private final Source source;
    private final String version;
    private final long observedAt;
    private final long expiresAt;
    private final String cardsJson;
    private final boolean confirmedExpired;

    private Snapshot(String area, Source source, String version, long observedAt,
                     long expiresAt, String cardsJson, boolean confirmedExpired) {
        this.area = area;
        this.source = source;
        this.version = version;
        this.observedAt = observedAt;
        this.expiresAt = expiresAt;
        this.cardsJson = cardsJson;
        this.confirmedExpired = confirmedExpired;
    }

    public String getArea() { return area; }
    public Source getSource() { return source; }
    public String getVersion() { return version; }
    public long getObservedAt() { return observedAt; }
    public long getExpiresAt() { return expiresAt; }

    /** Evaluated at render/action time. A network revalidation never extends it. */
    public boolean isFresh(long nowMs) {
        return !confirmedExpired && nowMs >= observedAt && nowMs < expiresAt;
    }

    /** Receipt data only; a fresh observation does not imply individual rebate eligibility. */
    public JSONArray getCards() {
        try {
            return new JSONArray(cardsJson);
        } catch (JSONException impossible) {
            throw new IllegalStateException("Validated activity snapshot is unreadable");
        }
    }

    static JSONObject objectFrom(String json) throws JSONException {
        requireBoundedJson(json);
        JSONTokener tokenizer = new JSONTokener(json);
        Object value = tokenizer.nextValue();
        if (!(value instanceof JSONObject) || tokenizer.nextClean() != '\0') {
            throw new JSONException("Expected one JSON object");
        }
        return (JSONObject) value;
    }

    private static void requireBoundedJson(String json) throws JSONException {
        if (json == null) throw new JSONException("Missing snapshot body");
        int depth = 0;
        boolean quoted = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (quoted) {
                if (ch < 0x20) throw new JSONException("Control character in JSON");
                if (escaped) escaped = false;
                else if (ch == '\\') escaped = true;
                else if (ch == '"') quoted = false;
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == '{' || ch == '[') {
                if (++depth > 12) throw new JSONException("Snapshot JSON is too deeply nested");
            } else if (ch == '}' || ch == ']') {
                if (--depth < 0) throw new JSONException("Unbalanced JSON");
            } else if (ch == '/' || ch == '#' || ch == '\'' || ch == '=' || ch == ';') {
                throw new JSONException("Non-JSON syntax");
            } else if (ch < 0x20 && ch != '\r' && ch != '\n' && ch != '\t') {
                throw new JSONException("Control character in JSON");
            }
        }
        if (depth != 0 || quoted) throw new JSONException("Incomplete JSON");
    }

    static Snapshot parse(JSONObject value, String area, Source source)
            throws JSONException, IncompleteException {
        if (!area.equals(value.opt("area")) || !source.wireName().equals(value.opt("source"))) {
            throw new JSONException("Unexpected snapshot scope");
        }
        Object complete = value.opt("complete");
        if (Boolean.FALSE.equals(complete)) throw new IncompleteException();
        if (!Boolean.TRUE.equals(complete)) throw new JSONException("Invalid completeness flag");
        Object versionValue = value.opt("version");
        if (!(versionValue instanceof String) || !VERSION.matcher((String) versionValue).matches()) {
            throw new JSONException("Invalid snapshot version");
        }
        String version = (String) versionValue;
        long observedAt = positiveInteger(value.opt("observedAt"));
        long expiresAt = positiveInteger(value.opt("expiresAt"));
        if (expiresAt <= observedAt || expiresAt - observedAt > MAX_OBSERVATION_MS) {
            throw new JSONException("Invalid snapshot time range");
        }

        Object cardsValue = value.opt("cards");
        if (!(cardsValue instanceof JSONArray)) throw new JSONException("Missing activity list");
        JSONArray cards = (JSONArray) cardsValue;
        if (cards.length() > MAX_CARDS) throw new JSONException("Too many activities");
        JSONArray normalized = new JSONArray();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < cards.length(); i++) {
            Object raw = cards.opt(i);
            if (!(raw instanceof JSONObject)) throw new JSONException("Invalid activity row");
            JSONObject row = (JSONObject) raw;
            Object idValue = row.opt("id");
            if (!(idValue instanceof String) || !ID.matcher((String) idValue).matches()
                    || !ids.add((String) idValue)) throw new JSONException("Invalid activity ID");
            JSONObject card = new JSONObject().put("id", idValue)
                    .put("name", publicText(row.opt("name"), 120));
            if (row.has("detail")) card.put("detail", publicText(row.opt("detail"), 320));
            if (row.has("active")) {
                Object active = row.opt("active");
                if (!(active instanceof Boolean)) throw new JSONException("Invalid activity state");
                card.put("active", active);
            }
            normalized.put(card); // Reject bad required values; never cache undeclared fields.
        }
        return new Snapshot(area, source, version, observedAt, expiresAt, normalized.toString(), false);
    }

    private static String publicText(Object value, int maxLength) throws JSONException {
        if (!(value instanceof String)) throw new JSONException("Expected text");
        String text = (String) value;
        if (text.trim().isEmpty() || !text.trim().equals(text) || text.length() > maxLength) {
            throw new JSONException("Invalid text");
        }
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            if (Character.isISOControl(cp) || (cp >= 0xd800 && cp <= 0xdfff)
                    || (cp >= 0x2028 && cp <= 0x202e) || (cp >= 0x2066 && cp <= 0x2069)) {
                throw new JSONException("Unsafe activity text");
            }
            i += Character.charCount(cp);
        }
        return text;
    }

    String etag() { return "\"" + version + "\""; }
    boolean isConfirmedExpired() { return confirmedExpired; }

    Snapshot markServerExpired() {
        return new Snapshot(area, source, version, observedAt, expiresAt, cardsJson, true);
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("area", area).put("source", source.wireName())
                .put("version", version).put("observedAt", observedAt).put("expiresAt", expiresAt)
                .put("complete", true).put("cards", getCards());
    }

    private static long positiveInteger(Object value) throws JSONException {
        if (!(value instanceof Number)) throw new JSONException("Expected an integer");
        Number number = (Number) value;
        long integer = number.longValue();
        if (integer <= 0 || integer > MAX_SAFE_INTEGER || number.doubleValue() != integer) {
            throw new JSONException("Integer is out of range");
        }
        return integer;
    }

    boolean equivalent(Snapshot other) {
        return area.equals(other.area) && source == other.source && version.equals(other.version)
                && observedAt == other.observedAt && expiresAt == other.expiresAt
                && cardsJson.equals(other.cardsJson);
    }

    static final class IncompleteException extends Exception {
        private static final long serialVersionUID = 1L;
    }
}
