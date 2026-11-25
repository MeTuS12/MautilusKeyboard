package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import com.anysoftkeyboard.AnySoftKeyboardRobolectricTestRunner;
import com.mautilus.emcare.EmdClient.PushOutcome;
import com.mautilus.emcare.entity.Action;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Exercises the actual PushData batch loop using an injectable fake HTTP transport. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class PushDataTransportTest {
    private Context context;
    private SQLiteDatabase db;

    @Before public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        EmdTestSupport.completeOnboarding(context);
        db = DatabaseConnection.getDatabase(context);
        db.delete(Action.TABLE_NAME, null, null);
    }

    @Test public void successfulResponseAcknowledgesBatch() throws Exception {
        insert(3);
        AtomicInteger calls = new AtomicInteger();
        PushData pusher = new PushData(payload -> {
            assertEquals(3, payload.length());
            calls.incrementAndGet();
            return PushOutcome.ACCEPTED;
        }, () -> false);
        pusher.pushPendingForTest(context);
        assertEquals(1, calls.get());
        assertEquals(3, count("sync_status='SENT' AND sent_at IS NOT NULL AND batch_id IS NULL"));
    }

    @Test public void http500EquivalentRetainsPendingEvents() throws Exception {
        insert(4);
        PushData pusher = new PushData(payload -> PushOutcome.RETRY, () -> false);
        pusher.pushPendingForTest(context);
        assertEquals(4, count("sync_status='PENDING' AND batch_id IS NULL"));
        assertEquals(0, count("sync_status='SENT'"));
    }

    @Test public void timeoutEquivalentRetainsPendingEvents() throws Exception {
        insert(2);
        PushData pusher = new PushData(payload -> { throw new java.net.SocketTimeoutException("simulated timeout"); }, () -> false);
        try {
            pusher.pushPendingForTest(context);
            fail("Expected simulated timeout");
        } catch (java.net.SocketTimeoutException expected) {
            assertEquals(2, count("sync_status='PENDING' AND batch_id IS NULL"));
        }
    }

    @Test public void newEventsDuringUploadAreNotAccidentallyAcknowledged() throws Exception {
        insert(2);
        AtomicInteger calls = new AtomicInteger();
        PushData pusher = new PushData(payload -> {
            if (calls.getAndIncrement() == 0) {
                assertEquals(2, payload.length());
                // Simulates insertion while HTTP is in progress.
                insert(1);
                return PushOutcome.RETRY;
            }
            throw new AssertionError("No second batch expected after failed upload");
        }, () -> false);
        pusher.pushPendingForTest(context);
        assertEquals(3, count("sync_status='PENDING'"));
        assertEquals(0, count("sync_status='SENT'"));
    }

    @Test public void recoversOrphanedInFlightEventsOnNextRun() throws Exception {
        insert(2);
        db.execSQL("UPDATE em_action SET sync_status='IN_FLIGHT', batch_id='dead-process'");
        PushData pusher = new PushData(payload -> PushOutcome.ACCEPTED, () -> false);
        pusher.pushPendingForTest(context);
        assertEquals(2, count("sync_status='SENT' AND batch_id IS NULL"));
    }

    @Test public void splitsMoreThanFiveHundredEventsIntoBoundedBatches() throws Exception {
        insert(503);
        AtomicInteger batches = new AtomicInteger();
        PushData pusher = new PushData(payload -> {
            assertTrue(payload.length() > 0);
            assertTrue(payload.length() <= 500);
            batches.incrementAndGet();
            return PushOutcome.ACCEPTED;
        }, () -> false);
        pusher.pushPendingForTest(context);
        assertEquals(2, batches.get());
        assertEquals(503, count("sync_status='SENT'"));
    }

    @Test public void concurrentRequestsDoNotStartSecondTransport() throws Exception {
        insert(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        CountDownLatch rejectedCallback = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        PushData pusher = new PushData(payload -> {
            calls.incrementAndGet();
            entered.countDown();
            if (!unblock.await(10, TimeUnit.SECONDS)) throw new IOException("Timed out waiting in fake transport");
            return PushOutcome.ACCEPTED;
        }, () -> false);
        try {
            pusher.push(context, finished::countDown);
            assertTrue("First upload did not begin", entered.await(10, TimeUnit.SECONDS));
            pusher.push(context, rejectedCallback::countDown);
            assertTrue("Concurrent attempt should be rejected", rejectedCallback.await(2, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        } finally {
            unblock.countDown();
        }
        assertTrue("Original upload did not complete", finished.await(10, TimeUnit.SECONDS));
        assertEquals(1, count("sync_status='SENT'"));
    }

    @Test public void failedUploadReleasesLockForNextAttempt() throws Exception {
        insert(1);
        CountDownLatch firstCompleted = new CountDownLatch(1);
        CountDownLatch secondCompleted = new CountDownLatch(1);
        PushData failure = new PushData(payload -> PushOutcome.RETRY, () -> false);
        failure.push(context, firstCompleted::countDown);
        assertTrue(firstCompleted.await(10, TimeUnit.SECONDS));
        assertEquals(1, count("sync_status='PENDING'"));
        PushData success = new PushData(payload -> PushOutcome.ACCEPTED, () -> false);
        success.push(context, secondCompleted::countDown);
        assertTrue(secondCompleted.await(10, TimeUnit.SECONDS));
        assertEquals(1, count("sync_status='SENT'"));
    }

    private void insert(int amount) {
        for (int i = 0; i < amount; i++) {
            ContentValues values = new ContentValues();
            values.put(Action.FIELD_TYPE_NAME, 16);
            values.put(Action.FIELD_TIME_NAME, System.currentTimeMillis() + i);
            values.put(Action.FIELD_ADDED_NAME, 1);
            values.put(Action.FIELD_REMOVED_NAME, 0);
            assertTrue(db.insertOrThrow(Action.TABLE_NAME, null, values) > 0);
        }
    }

    private int count(String where) {
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + Action.TABLE_NAME + " WHERE " + where, null)) {
            assertTrue(c.moveToFirst());
            return c.getInt(0);
        }
    }
}
