package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import com.anysoftkeyboard.AnySoftKeyboardRobolectricTestRunner;
import com.mautilus.emcare.entity.Action;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Integration of real FIFO worker + SQLite under Robolectric. Does not issue HTTP requests. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class EventPersistorTest {
    @Test public void concurrentProducersPersistAllEventsAndPreservePayload() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        // Capture requires informed consent (EMBoard SRS).
        new EmdDeviceStore(context).acceptConsent(System.currentTimeMillis());
        SQLiteDatabase db = DatabaseConnection.getDatabase(context);
        db.delete(Action.TABLE_NAME, null, null);
        // Avoid real HTTP during this test: the production worker checks this value after INSERT.
        new ParametersHelper(context).set("TEXT_SYNC", Long.toString(
                System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30)));

        final int producers = 4;
        final int perProducer = 50;
        final int expected = producers * perProducer;
        final long baseTime = 1000000L;
        ExecutorService executor = Executors.newFixedThreadPool(producers);
        CountDownLatch ready = new CountDownLatch(producers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(producers);
        try {
            for (int p = 0; p < producers; p++) {
                final int producer = p;
                executor.execute(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        for (int i = 0; i < perProducer; i++) {
                            EventPersistor.log(context, 16, baseTime + producer * perProducer + i, 1, 0);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally { finished.countDown(); }
                });
            }
            assertTrue("Producers did not start", ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertTrue("Producers did not finish", finished.await(15, TimeUnit.SECONDS));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (count(db) < expected && System.nanoTime() < until) {
                Thread.sleep(25);
            }
            assertEquals("Worker did not persist all events", expected, count(db));
            try (Cursor cursor = db.rawQuery(
                    "SELECT COUNT(*), COUNT(DISTINCT em_time), MIN(em_time), MAX(em_time), "
                    + "SUM(CASE WHEN sync_status='PENDING' AND em_type=16 "
                    + "AND em_added_count=1 AND em_removed_count=0 THEN 1 ELSE 0 END) "
                    + "FROM em_action", null)) {
                assertTrue(cursor.moveToFirst());
                assertEquals(expected, cursor.getInt(0));
                assertEquals("Unexpected duplicate timestamps", expected, cursor.getInt(1));
                assertEquals(baseTime, cursor.getLong(2));
                assertEquals(baseTime + expected - 1, cursor.getLong(3));
                assertEquals("Unexpected event payload or initial sync state", expected, cursor.getInt(4));
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test public void eventPayloadIsImmutableAfterCreation() {
        EventPersistor.Event event = new EventPersistor.Event(17, 456789L, 2, 1);
        assertEquals(17, event.type);
        assertEquals(456789L, event.time);
        assertEquals(Integer.valueOf(2), event.added);
        assertEquals(Integer.valueOf(1), event.removed);
    }

    private static int count(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM em_action", null)) {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        }
    }
}
