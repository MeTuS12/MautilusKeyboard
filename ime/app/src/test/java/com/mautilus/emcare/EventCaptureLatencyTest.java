package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.lang.reflect.Field;
import androidx.test.core.app.ApplicationProvider;
import com.anysoftkeyboard.AnySoftKeyboardRobolectricTestRunner;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

/** JVM smoke/performance regression test, not a device latency acceptance test. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class EventCaptureLatencyTest {
    @Test public void enqueueDoesNotWaitForSQLitePersistence() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        // Capture requires informed consent (EMBoard SRS).
        new EmdDeviceStore(context).acceptConsent(System.currentTimeMillis());
        // Avoid any live push request while the writer drains this test workload.
        new ParametersHelper(context).set("TEXT_SYNC", Long.toString(
                System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30)));
        long start = System.nanoTime();
        final int samples = 250;
        final long first = 950_000_000L;
        for (int i = 0; i < samples; i++) {
            EventPersistor.log(context, 16, first + i, 1, 0);
        }
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue("Enqueue workload took " + durationMs + "ms; investigate caller blocking", durationMs < 5000);
        Field field = EventPersistor.class.getDeclaredField("worker");
        field.setAccessible(true);
        Thread writer = (Thread) field.get(null);
        assertNotNull(writer);
        assertNotSame("Persistence must run on a different thread", Thread.currentThread(), writer);
        assertEquals("EMBoard-EventPersistor", writer.getName());
        SQLiteDatabase db = DatabaseConnection.getDatabase(context);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        int stored;
        do {
            try (Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM em_action WHERE em_time BETWEEN ? AND ?",
                    new String[]{Long.toString(first), Long.toString(first + samples - 1)})) {
                assertTrue(cursor.moveToFirst());
                stored = cursor.getInt(0);
            }
            if (stored == samples || System.nanoTime() >= deadline) break;
            Thread.sleep(25);
        } while (true);
        assertEquals("Events not persisted after enqueue", samples, stored);
        db.delete("em_action", "em_time BETWEEN ? AND ?",
                new String[]{Long.toString(first), Long.toString(first + samples - 1)});
    }
}
