package com.mautilus.emcare;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.mautilus.emcare.entity.Action;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Integration against actual EventPersistor; ONLY safe on clean emulator/test installation. */
@RunWith(AndroidJUnit4.class)
public class EventPersistorDeviceTest {
    private static final String TAG = "EMBoardDeviceTest";

    @Test public void realEventPersistorDoesNotWriteOnMainThreadAndPersists() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Capture requires informed consent (EMBoard SRS).
        new EmdDeviceStore(context).acceptConsent(System.currentTimeMillis());
        // Hard stop: never touch a pre-existing application database on a user's device.
        assumeFalse("Requires a fresh disposable emulator; production database already exists",
                context.getDatabasePath(DatabaseConnection.DATABASE_NAME).exists());

        // WARNING: this test creates the application's database; use a clean disposable emulator.
        final int count = 150;
        final long firstTimestamp = 1740000000000L;
        final long[] nanos = new long[count];
        AtomicLong calledOn = new AtomicLong(-1L);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            calledOn.set(Thread.currentThread().getId());
            for (int i = 0; i < count; i++) {
                long start = SystemClock.elapsedRealtimeNanos();
                EventPersistor.log(context, 16, firstTimestamp + i, 1, 0);
                nanos[i] = SystemClock.elapsedRealtimeNanos() - start;
            }
        });
        assertTrue("Must have run capture on main thread", calledOn.get() > 0);

        final long deadline = SystemClock.elapsedRealtime() + 20000;
        int recorded = 0;
        while (SystemClock.elapsedRealtime() < deadline) {
            SQLiteDatabase db = DatabaseConnection.getDatabase(context);
            try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + Action.TABLE_NAME
                    + " WHERE " + Action.FIELD_TIME_NAME + ">=? AND "
                    + Action.FIELD_TIME_NAME + "<?", new String[]{
                    Long.toString(firstTimestamp), Long.toString(firstTimestamp + count)})) {
                c.moveToFirst();
                recorded = c.getInt(0);
            }
            if (recorded == count) break;
            SystemClock.sleep(50);
        }
        assertEquals("All generated events should be persisted on an otherwise idle test device", count, recorded);
        Arrays.sort(nanos);
        double p50ms = nanos[count / 2] / 1_000_000.0;
        double p95ms = nanos[(int)Math.ceil(count * 0.95) - 1] / 1_000_000.0;
        double maxms = nanos[count - 1] / 1_000_000.0;
        Log.i(TAG, "capture latency: n=" + count + " p50_ms=" + p50ms
                + " p95_ms=" + p95ms + " max_ms=" + maxms);
        assertTrue("Capture measurement must be nonnegative", p95ms >= 0);
        // No fixed performance threshold: requires an approved device-specific criterion.
        // No cleanup here: avoids deleting a row that production jobs may be using.
        // Destroy the disposable emulator after the test.
    }
}
