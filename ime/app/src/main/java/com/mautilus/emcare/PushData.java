package com.mautilus.emcare;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;
import com.mautilus.emcare.EmdClient.PushOutcome;
import com.mautilus.emcare.entity.Action;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * EMData v1.0 transport: asynchronous batch upload with selective acknowledgement, gated by
 * user consent and EMD device registration.
 */
public final class PushData {
    private static final String TAG = "EMBoardPush";
    static final int MAX_BATCH = 500;
    private static final long RETAIN_SENT_MS = 7L * 24 * 60 * 60 * 1000;
    private static final AtomicBoolean ACTIVE = new AtomicBoolean(false);
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    /** EMD payload field for the event start time (local column is {@code em_time_start}). */
    static final String JSON_START_TIME = "em_start_time";

    /** Transport substitution is package-private and used by deterministic local tests. */
    interface Transport {
        PushOutcome send(JSONArray events) throws Exception;
    }

    /** Re-registration used once per run after an HTTP 401. */
    interface Registrar {
        boolean register();
    }

    private final Transport transport;
    private final Registrar registrar;

    public PushData() {
        this(null, null);
    }

    PushData(Transport transport, Registrar registrar) {
        this.transport = transport;
        this.registrar = registrar;
    }

    /** Synchronous entry point for tests; callers must never run this on the UI thread. */
    void pushPendingForTest(Context context) throws Exception {
        pushPending(context);
    }

    public void push(Context context) { push(context, null); }

    public void push(Context context, Runnable onFinished) {
        if (!ACTIVE.compareAndSet(false, true)) {
            if (onFinished != null) onFinished.run();
            return;
        }
        Context app = context.getApplicationContext();
        try {
            EXECUTOR.execute(() -> {
                try { pushPending(app); }
                catch (Exception e) { Log.e(TAG, "Push failed; events retained", e); }
                finally { ACTIVE.set(false); if (onFinished != null) onFinished.run(); }
            });
        } catch (RuntimeException e) {
            ACTIVE.set(false);
            Log.e(TAG, "Could not schedule push", e);
            if (onFinished != null) onFinished.run();
        }
    }

    private void pushPending(Context context) throws Exception {
        SQLiteDatabase db = DatabaseConnection.getDatabase(context);
        // Interrupted in-flight batches from an earlier process are retryable.
        ContentValues reset = new ContentValues();
        reset.put(Action.FIELD_SYNC_STATUS, Action.STATUS_PENDING);
        reset.putNull(Action.FIELD_BATCH_ID);
        db.update(Action.TABLE_NAME, reset, Action.FIELD_SYNC_STATUS + "=?",
                new String[]{Action.STATUS_IN_FLIGHT});

        EmdDeviceStore store = new EmdDeviceStore(context);
        if (!EmdDeviceStore.hasConsent(context)) {
            Log.i(TAG, "No user consent; nothing is transmitted");
            return;
        }
        // Never transmit events captured before the current consent (e.g. rows kept from a
        // previous app version or installation that had no consent gate).
        int purged = purgeEventsBeforeConsent(db, store.consentAcceptedAt());
        if (purged > 0) Log.i(TAG, "Discarded " + purged + " events captured before consent");
        long now = System.currentTimeMillis();
        if (store.isBlocked(now)) {
            Log.w(TAG, "Device blocked by EMD administrator; events retained");
            return;
        }
        EmdClient client = new EmdClient();
        Transport send = transport != null ? transport : events -> client.push(store, events);
        Registrar reg = registrar != null ? registrar : () -> client.register(store).ok;
        boolean reRegistered = false;
        if (!store.isRegistered()) {
            if (!store.hasRegistrationData() || !reg.register()) {
                Log.w(TAG, "Device not registered with EMD; events retained");
                return;
            }
            reRegistered = true;
        }

        int batchSize = MAX_BATCH;
        while (true) {
            String batchId = UUID.randomUUID().toString();
            JSONArray data = new JSONArray();
            List<Long> ids = new ArrayList<>();
            db.beginTransaction();
            try {
                String[] columns = {Action.FIELD_ID_NAME, Action.FIELD_TYPE_NAME, Action.FIELD_TIME_NAME,
                        Action.FIELD_TIME_START_NAME, Action.FIELD_ADDED_NAME, Action.FIELD_REMOVED_NAME};
                try (Cursor cursor = db.query(Action.TABLE_NAME, columns,
                        Action.FIELD_SYNC_STATUS + "=?", new String[]{Action.STATUS_PENDING},
                        null, null, Action.FIELD_ID_NAME + " ASC", Integer.toString(batchSize))) {
                    while (cursor.moveToNext()) {
                        ids.add(cursor.getLong(0));
                        data.put(toEmdEvent(cursor));
                    }
                }
                if (!ids.isEmpty()) {
                    ContentValues lock = new ContentValues();
                    lock.put(Action.FIELD_SYNC_STATUS, Action.STATUS_IN_FLIGHT);
                    lock.put(Action.FIELD_BATCH_ID, batchId);
                    for (Long id : ids) db.update(Action.TABLE_NAME, lock, Action.FIELD_ID_NAME + "=?",
                            new String[]{Long.toString(id)});
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
            if (ids.isEmpty()) break;
            PushOutcome outcome = PushOutcome.RETRY;
            try { outcome = send.send(data); }
            finally { settle(db, batchId, outcome == PushOutcome.ACCEPTED); }
            switch (outcome) {
                case ACCEPTED:
                    store.markPushAccepted(System.currentTimeMillis());
                    continue;
                case TOO_LARGE:
                    if (batchSize > 1) { batchSize = Math.max(1, batchSize / 2); continue; }
                    return;
                case UNAUTHORIZED:
                    store.clearCredentials();
                    if (!reRegistered && store.hasRegistrationData() && reg.register()) {
                        reRegistered = true;
                        continue;
                    }
                    return;
                case BLOCKED:
                    store.markBlocked(System.currentTimeMillis());
                    return;
                default:
                    // RETRY / REJECTED: events retained for the next scheduled attempt.
                    return;
            }
        }
        // Cleanup only acknowledged rows older than the retention period.
        db.delete(Action.TABLE_NAME, Action.FIELD_SYNC_STATUS + "=? AND "
                + Action.FIELD_SENT_AT + "<?", new String[]{Action.STATUS_SENT,
                Long.toString(System.currentTimeMillis() - RETAIN_SENT_MS)});
    }

    private static void settle(SQLiteDatabase db, String batchId, boolean accepted) {
        ContentValues result = new ContentValues();
        if (accepted) {
            result.put(Action.FIELD_SYNC_STATUS, Action.STATUS_SENT);
            result.put(Action.FIELD_SENT_AT, System.currentTimeMillis());
        } else {
            result.put(Action.FIELD_SYNC_STATUS, Action.STATUS_PENDING);
            result.putNull(Action.FIELD_SENT_AT);
        }
        result.putNull(Action.FIELD_BATCH_ID);
        db.update(Action.TABLE_NAME, result,
                Action.FIELD_BATCH_ID + "=? AND " + Action.FIELD_SYNC_STATUS + "=?",
                new String[]{batchId, Action.STATUS_IN_FLIGHT});
    }

    /** Maps a local row to the EMD v1.0 event schema (numeric values, {@code em_start_time}). */
    static JSONObject toEmdEvent(Cursor cursor) throws Exception {
        JSONObject event = new JSONObject();
        for (int col = 1; col < cursor.getColumnCount(); col++) {
            if (cursor.isNull(col)) continue;
            String name = cursor.getColumnName(col);
            if (Action.FIELD_TIME_START_NAME.equals(name)) name = JSON_START_TIME;
            String raw = cursor.getString(col);
            try {
                event.put(name, Long.parseLong(raw.trim()));
            } catch (NumberFormatException notNumeric) {
                event.put(name, raw);
            }
        }
        return event;
    }

    /**
     * Deletes every not-yet-acknowledged event whose timestamp is missing or earlier than the
     * consent acceptance time. Returns the number of deleted rows.
     */
    static int purgeEventsBeforeConsent(SQLiteDatabase db, long consentAcceptedAt) {
        return db.delete(Action.TABLE_NAME, Action.FIELD_SYNC_STATUS + "<>? AND ("
                        + Action.FIELD_TIME_NAME + " IS NULL OR CAST(" + Action.FIELD_TIME_NAME
                        + " AS INTEGER)<?)",
                new String[]{Action.STATUS_SENT, Long.toString(consentAcceptedAt)});
    }

    /** Called when consent is accepted: discards events captured before that moment. */
    public static void purgeEventsBeforeConsent(Context context, long consentAcceptedAt) {
        int purged = purgeEventsBeforeConsent(DatabaseConnection.getDatabase(context), consentAcceptedAt);
        if (purged > 0) Log.i(TAG, "Discarded " + purged + " events captured before consent");
    }

    /** Deletes every locally stored event (used on consent withdrawal). */
    public static void discardLocalEvents(Context context) {
        DatabaseConnection.getDatabase(context).delete(Action.TABLE_NAME, null, null);
    }
}
