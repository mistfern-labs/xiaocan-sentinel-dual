package com.xiaocan.sentinel.cloud;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.json.JSONException;
import org.json.JSONObject;

/** Android app-private cache. All calls guarded by the repository namespace lock. */
final class SnapshotStore {
    // Android's JSON serializer can escape additional characters (e.g. /).
    // Retain enough headroom for a valid wire snapshot and the private metadata envelope.
    private static final int MAX_FILE_BYTES = Snapshot.MAX_BODY_BYTES * 2 + 8192;
    private final Context application;
    private final String namespace;
    private File base;

    SnapshotStore(Context context, String namespace) {
        Context app = context.getApplicationContext();
        this.application = app == null ? context : app;
        this.namespace = namespace;
    }

    private File base() {
        if (base == null) base = new File(application.getNoBackupFilesDir(), "sentinel-cloud-v1/" + namespace);
        return base;
    }

    static String namespace(String origin, String localScope) {
        byte[] input = (origin + "\n" + localScope).getBytes(StandardCharsets.UTF_8);
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(input);
            StringBuilder result = new StringBuilder(64);
            for (byte value : bytes) {
                result.append(Character.forDigit((value >> 4) & 15, 16));
                result.append(Character.forDigit(value & 15, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private AtomicFile file(String area, Snapshot.Source source) {
        return new AtomicFile(new File(base(), area + "." + source.wireName() + ".json"));
    }

    Snapshot read(String area, Snapshot.Source source) {
        try (FileInputStream in = file(area, source).openRead()) {
            String json = SnapshotClient.decodeUtf8(
                    SnapshotClient.readBounded(in, MAX_FILE_BYTES, 0));
            JSONObject wrapper = Snapshot.objectFrom(json);
            JSONObject value = wrapper.getJSONObject("snapshot");
            Snapshot entry = Snapshot.parse(value, area, source);
            return Boolean.TRUE.equals(wrapper.opt("serverExpired")) ? entry.markServerExpired() : entry;
        } catch (IOException | JSONException | Snapshot.IncompleteException invalidOrMissing) {
            return null; // A partial/corrupt read is not interpreted as "0 activities".
        }
    }

    void write(Snapshot entry) throws IOException {
        byte[] bytes;
        try {
            JSONObject wrapper = new JSONObject().put("snapshot", entry.toJson())
                    .put("serverExpired", entry.isConfirmedExpired());
            bytes = wrapper.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException invalid) {
            throw new IOException("Cannot encode snapshot");
        }
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("Snapshot cache is too large");
        writeAtomic(file(entry.getArea(), entry.getSource()), bytes);
        Snapshot restored = read(entry.getArea(), entry.getSource());
        if (restored == null || !restored.equivalent(entry)
                || restored.isConfirmedExpired() != entry.isConfirmedExpired()) {
            throw new IOException("Snapshot cache write could not be confirmed");
        }
    }

    private AtomicFile blockedFile() { return new AtomicFile(new File(base(), "auth-blocked")); }

    boolean blocked() {
        File flag = new File(base(), "auth-blocked");
        return flag.exists() || new File(base(), "auth-blocked.bak").exists()
                || new File(base(), "auth-blocked.new").exists();
    }

    boolean block() {
        try {
            writeAtomic(blockedFile(), new byte[]{1});
            return blocked();
        } catch (IOException error) {
            return false;
        }
    }

    boolean unblock() {
        blockedFile().delete();
        return !blocked();
    }

    boolean clear() {
        File base = base();
        File[] files = base.listFiles();
        if (files == null) return !base.exists();
        boolean ok = true;
        for (File child : files) {
            if (!child.delete() && child.exists()) ok = false;
        }
        if (ok && !base.delete() && base.exists()) return false;
        return ok;
    }

    private void writeAtomic(AtomicFile target, byte[] data) throws IOException {
        File base = base();
        if (!base.isDirectory() && !base.mkdirs() && !base.isDirectory()) {
            throw new IOException("Cannot create private snapshot cache");
        }
        FileOutputStream stream = target.startWrite();
        try {
            stream.write(data);
            // AtomicFile handles replacement and sync at finishWrite.
        } catch (IOException | RuntimeException failure) {
            target.failWrite(stream);
            throw failure;
        }
        target.finishWrite(stream);
    }
}
