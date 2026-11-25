package com.mautilus.emcare;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;
import com.mautilus.emcare.entity.Action;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** In-process FIFO: events not yet persisted may be lost if Android kills the process. */
public final class EventPersistor {
    private static final String TAG = "EMBoardPersistor";
    private static final int CAPACITY = 4096;
    private static final long PUSH_INTERVAL_MS = TimeUnit.DAYS.toMillis(1);
    private static final BlockingQueue<Event> QUEUE = new ArrayBlockingQueue<>(CAPACITY);
    private static final AtomicInteger DROPPED = new AtomicInteger();
    private static final Object LIFECYCLE = new Object();
    private static volatile Thread worker;

    private EventPersistor() {}

    static final class Event {
        final int type;
        final long time;
        final Integer added;
        final Integer removed;
        Event(int type, long time, Integer added, Integer removed) {
            this.type = type;
            this.time = time;
            this.added = added;
            this.removed = removed;
        }
    }

    public static void log(Context context, int type, long timestamp, Integer added, Integer removed) {
        Context app = context.getApplicationContext();
        // Nothing is captured without the user's informed consent (cached check, no I/O after first).
        if (!EmdDeviceStore.hasConsent(app)) return;
        // No SQLite, network, or wait in the keyboard callback.
        if (!QUEUE.offer(new Event(type, timestamp, added, removed))) {
            int lost = DROPPED.incrementAndGet();
            if (lost == 1 || lost % 100 == 0) Log.w(TAG, "Dropped events: " + lost);
        }
        ensureRunning(app);
    }

    public static void forcePush(Context context) {
        Context app = context.getApplicationContext();
        // Queue the trigger behind existing events. If saturated, the daily scheduler still retries.
        if (!QUEUE.offer(new Event(-1, System.currentTimeMillis(), null, null))) {
            Log.w(TAG, "Could not enqueue manual push request");
        }
        ensureRunning(app);
    }

    /** Drops events still waiting in memory (used on consent withdrawal). */
    public static void clearQueue() {
        QUEUE.clear();
    }

    public static void ensureRunning(Context context) {
        Thread current = worker;
        if (current != null && current.isAlive()) return;
        synchronized (LIFECYCLE) {
            if (worker != null && worker.isAlive()) return;
            Context app = context.getApplicationContext();
            worker = new Thread(() -> loop(app), "EMBoard-EventPersistor");
            worker.setDaemon(false);
            worker.start();
        }
    }

    private static void loop(Context app) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Event event = QUEUE.take();
                try {
                    if (event.type == -1) {
                        new PushData().push(app);
                        continue;
                    }
                    // Consent may have been withdrawn while the event was queued.
                    if (!EmdDeviceStore.hasConsent(app)) continue;
                    SQLiteDatabase db = DatabaseConnection.getDatabase(app);
                    ContentValues values = new ContentValues();
                    values.put(Action.FIELD_TYPE_NAME, event.type);
                    values.put(Action.FIELD_TIME_NAME, event.time);
                    if (event.added != null) values.put(Action.FIELD_ADDED_NAME, event.added);
                    if (event.removed != null) values.put(Action.FIELD_REMOVED_NAME, event.removed);
                    long rowId = db.insertOrThrow(Action.TABLE_NAME, null, values);
                    if (rowId <= 0) throw new IllegalStateException("insert returned " + rowId);
                    maybeSchedulePush(app);
                } catch (Exception e) {
                    // Avoid blocking the keyboard; explicitly account for lost events.
                    int lost = DROPPED.incrementAndGet();
                    Log.e(TAG, "Could not persist event; total lost=" + lost, e);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (LIFECYCLE) {
                if (worker == Thread.currentThread()) worker = null;
            }
            if (!QUEUE.isEmpty()) ensureRunning(app);
        }
    }

    private static void maybeSchedulePush(Context context) {
        try {
            ParametersHelper prefs = new ParametersHelper(context);
            String raw = prefs.get("TEXT_SYNC");
            long now = System.currentTimeMillis();
            long due;
            try { due = raw == null ? 0L : Long.parseLong(raw); }
            catch (NumberFormatException ignored) { due = 0L; }
            if (due == 0L) {
                prefs.set("TEXT_SYNC", Long.toString(now + PUSH_INTERVAL_MS));
            } else if (now >= due) {
                // Worker calls this *after* inserting an event.
                prefs.set("TEXT_SYNC", Long.toString(now + PUSH_INTERVAL_MS));
                new PushData().push(context);
            }
        } catch (Exception e) {
            Log.e(TAG, "Could not check push schedule", e);
        }
    }
}
