package com.xiaocan.sentinel.cloud;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.util.regex.Pattern;
import org.json.JSONException;

/** Blocking app data adapter: disk first; refresh only after the UI has drawn local state. */
public final class SnapshotRepository implements AutoCloseable {
    public enum Status {
        UPDATED, NOT_MODIFIED, NO_DATA, EXPIRED, INCOMPLETE, AUTH_REQUIRED,
        NETWORK_ERROR, SERVER_ERROR, REJECTED, STORAGE_ERROR, CLOSED
    }

    public static final class Result {
        public final Status status;
        /** Last complete local observation, never fabricated. Null if none or access was denied. */
        public final Snapshot snapshot;

        private Result(Status status, Snapshot snapshot) {
            this.status = status;
            this.snapshot = snapshot;
        }
    }

    private static final Pattern LOCAL_SCOPE = Pattern.compile("[A-Za-z0-9_-]{12,128}");
    private static final long MAX_FUTURE_OBSERVATION_MS = 300_000L;
    private static final Object[] NAMESPACE_LOCKS = locks(32);
    private static final Object[] REFRESH_LOCKS = locks(64);
    private final SnapshotClient client;
    private final SnapshotStore store;
    private final String namespace;
    private final Object stateLock;
    private boolean closed;
    private boolean authBlockedInMemory;
    private long generation;

    /**
     * localScope is a non-secret local entitlement ID, preferably a random UUID generated locally;
     * rotate it when switching users/entitlements, not each app launch. Never transmitted.
     */
    public SnapshotRepository(Context context, String approvedHttpsOrigin,
                              SnapshotClient.TokenProvider readTokenProvider, String localScope) {
        if (context == null || localScope == null || !LOCAL_SCOPE.matcher(localScope).matches()) {
            throw new IllegalArgumentException("Local cache scope is required");
        }
        client = new SnapshotClient(approvedHttpsOrigin, readTokenProvider);
        namespace = SnapshotStore.namespace(client.origin(), localScope);
        stateLock = stripe(NAMESPACE_LOCKS, namespace);
        store = new SnapshotStore(context, namespace);
    }

    /** Disk read; run on an executor. It never initiates network. */
    public Snapshot read(String area, Snapshot.Source source) {
        SnapshotClient.checkedArea(area);
        requireSource(source);
        synchronized (stateLock) {
            return closed || blocked() ? null : store.read(area, source);
        }
    }

    /** Call on an executor. Never load a source other than the explicitly chosen area/source. */
    public Result refresh(String area, Snapshot.Source source) {
        SnapshotClient.checkedArea(area);
        requireSource(source);
        synchronized (stripe(REFRESH_LOCKS, namespace + "\n" + area + "\n" + source.wireName())) {
            final long ticket;
            final Snapshot requestBaseline;
            synchronized (stateLock) {
                if (closed) return result(Status.CLOSED, null);
                ticket = generation;
                Snapshot saved = blocked() ? null : store.read(area, source);
                requestBaseline = saved == null || saved.isConfirmedExpired() ? null : saved;
            }
            SnapshotClient.Response response;
            try {
                response = client.get(area, source,
                        requestBaseline == null ? null : requestBaseline.etag());
            } catch (SnapshotClient.InvalidResponseException | CharacterCodingException invalid) {
                return failure(ticket, area, source, Status.REJECTED);
            } catch (IOException network) {
                return failure(ticket, area, source, Status.NETWORK_ERROR);
            } catch (RuntimeException configurationOrSecretStore) {
                return failure(ticket, area, source, Status.REJECTED);
            }

            synchronized (stateLock) {
                if (invalidated(ticket)) return result(Status.CLOSED, null);
                if (response.status == 401 || response.status == 403) {
                    generation++;
                    authBlockedInMemory = true;
                    // Fail closed after process restart, as well as in memory. If the flag
                    // cannot be written, try to remove potentially sensitive local data.
                    if (!store.block()) store.clear();
                    return result(Status.AUTH_REQUIRED, null);
                }
                Snapshot old = store.read(area, source);
                Snapshot visible = blocked() ? null : old;
                switch (response.status) {
                    case 200:
                        return save200(response, area, source, old, visible);
                    case 304:
                        if (requestBaseline == null || visible == null
                                || !visible.equivalent(requestBaseline)
                                || !requestBaseline.etag().equals(response.etag)) {
                            return result(Status.REJECTED, visible);
                        }
                        // Deliberately preserve the observation timestamps.
                        return result(Status.NOT_MODIFIED, visible);
                    case 404:
                        return result(Status.NO_DATA, visible);
                    case 410:
                        if (visible != null && !visible.isConfirmedExpired()) {
                            visible = visible.markServerExpired();
                            try { store.write(visible); } catch (IOException ignored) {
                                // Still report expired to the caller. Don't clear a legitimate cache.
                            }
                        }
                        return result(Status.EXPIRED, visible);
                    case 429:
                        return result(Status.SERVER_ERROR, visible);
                    default:
                        return result(response.status >= 500 ? Status.SERVER_ERROR : Status.REJECTED,
                                visible);
                }
            }
        }
    }

    private Result save200(SnapshotClient.Response response, String area, Snapshot.Source source,
                           Snapshot old, Snapshot visible) {
        final Snapshot incoming;
        try {
            incoming = Snapshot.parse(Snapshot.objectFrom(response.body), area, source);
        } catch (Snapshot.IncompleteException incomplete) {
            return result(Status.INCOMPLETE, visible);
        } catch (JSONException invalid) {
            return result(Status.REJECTED, visible);
        }
        long now = System.currentTimeMillis();
        if (!SnapshotClient.validEtag(response.etag) || !incoming.etag().equals(response.etag)
                || incoming.getObservedAt() - now > MAX_FUTURE_OBSERVATION_MS) {
            return result(Status.REJECTED, visible);
        }
        if (incoming.getExpiresAt() <= now) {
            // An expired response cannot supersede a previously valid observation.
            return result(Status.EXPIRED, visible);
        }
        if (old != null && (old.getObservedAt() > incoming.getObservedAt()
                || (old.getObservedAt() == incoming.getObservedAt() && !old.equivalent(incoming))
                || (old.getVersion().equals(incoming.getVersion()) && !old.equivalent(incoming))
                || (old.isConfirmedExpired() && old.getVersion().equals(incoming.getVersion())))) {
            return result(Status.REJECTED, visible);
        }
        if (visible != null && incoming.equivalent(visible)) {
            return result(Status.NOT_MODIFIED, visible);
        }
        try {
            store.write(incoming);
            if (blocked() && !store.unblock()) return result(Status.STORAGE_ERROR, null);
            authBlockedInMemory = false;
            return result(Status.UPDATED, incoming);
        } catch (IOException writing) {
            return result(Status.STORAGE_ERROR, visible);
        }
    }

    private Result failure(long ticket, String area, Snapshot.Source source, Status status) {
        synchronized (stateLock) {
            if (invalidated(ticket)) return result(Status.CLOSED, null);
            return result(status, blocked() ? null : store.read(area, source));
        }
    }

    /**
     * Retire this object before switching origin/entitlement. A request already in flight can
     * finish, but cannot update disk or yield data. Ignore host callbacks from retired contexts.
     */
    @Override public void close() {
        synchronized (stateLock) {
            closed = true;
            generation++;
        }
    }

    /** Permanently retire this object and remove its local namespace. Run on an executor. */
    public boolean clearCache() {
        synchronized (stateLock) {
            close();
            return store.clear();
        }
    }

    private boolean invalidated(long ticket) { return closed || generation != ticket; }
    private boolean blocked() { return authBlockedInMemory || store.blocked(); }
    private static Result result(Status status, Snapshot snapshot) { return new Result(status, snapshot); }

    private static void requireSource(Snapshot.Source source) {
        if (source == null) throw new IllegalArgumentException("Source required");
    }

    private static Object[] locks(int count) {
        Object[] result = new Object[count];
        for (int i = 0; i < count; i++) result[i] = new Object();
        return result;
    }

    private static Object stripe(Object[] stripes, String key) {
        return stripes[(key.hashCode() & 0x7fffffff) % stripes.length];
    }
}
