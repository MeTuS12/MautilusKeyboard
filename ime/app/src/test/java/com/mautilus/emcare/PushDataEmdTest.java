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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** PushData behaviour against EMD v1.0 outcomes, consent and registration gating. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class PushDataEmdTest {
    private Context context;
    private SQLiteDatabase db;

    @Before public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        db = DatabaseConnection.getDatabase(context);
        db.delete(Action.TABLE_NAME, null, null);
        EmdTestSupport.completeOnboarding(context);
    }

    @Test public void noConsentMeansNothingIsSent() throws Exception {
        insert(2);
        EmdTestSupport.reset(context);
        AtomicInteger calls = new AtomicInteger();
        new PushData(p -> { calls.incrementAndGet(); return PushOutcome.ACCEPTED; }, () -> true)
                .pushPendingForTest(context);
        assertEquals(0, calls.get());
        assertEquals(2, count("sync_status='PENDING'"));
    }

    @Test public void unregisteredDeviceRegistersBeforeSending() throws Exception {
        insert(1);
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.clearCredentials();
        AtomicInteger registrations = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        new PushData(p -> { calls.incrementAndGet(); return PushOutcome.ACCEPTED; },
                () -> { registrations.incrementAndGet(); return true; }).pushPendingForTest(context);
        assertEquals(1, registrations.get());
        assertEquals(1, calls.get());
    }

    @Test public void unregisteredDeviceWithFailedRegistrationRetainsEvents() throws Exception {
        insert(1);
        new EmdDeviceStore(context).clearCredentials();
        AtomicInteger calls = new AtomicInteger();
        new PushData(p -> { calls.incrementAndGet(); return PushOutcome.ACCEPTED; }, () -> false)
                .pushPendingForTest(context);
        assertEquals(0, calls.get());
        assertEquals(1, count("sync_status='PENDING'"));
    }

    @Test public void unauthorizedTriggersSingleReRegistrationThenRetry() throws Exception {
        insert(2);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger registrations = new AtomicInteger();
        new PushData(p -> calls.getAndIncrement() == 0 ? PushOutcome.UNAUTHORIZED : PushOutcome.ACCEPTED,
                () -> { registrations.incrementAndGet(); return true; }).pushPendingForTest(context);
        assertEquals(1, registrations.get());
        assertEquals(2, calls.get());
        assertEquals(2, count("sync_status='SENT'"));
    }

    @Test public void repeatedUnauthorizedStopsAfterOneReRegistration() throws Exception {
        insert(1);
        AtomicInteger registrations = new AtomicInteger();
        new PushData(p -> PushOutcome.UNAUTHORIZED,
                () -> { registrations.incrementAndGet(); return true; }).pushPendingForTest(context);
        assertEquals(1, registrations.get());
        assertEquals(1, count("sync_status='PENDING'"));
    }

    @Test public void blockedDeviceStopsSendingAndIsSkippedNextRun() throws Exception {
        insert(1);
        AtomicInteger calls = new AtomicInteger();
        PushData pusher = new PushData(p -> { calls.incrementAndGet(); return PushOutcome.BLOCKED; }, () -> true);
        pusher.pushPendingForTest(context);
        pusher.pushPendingForTest(context);
        assertEquals(1, calls.get());
        assertEquals(EmdDeviceStore.STATUS_BLOCKED, new EmdDeviceStore(context).status());
        assertEquals(1, count("sync_status='PENDING'"));
    }

    @Test public void tooLargeHalvesTheBatch() throws Exception {
        insert(10);
        List<Integer> sizes = new ArrayList<>();
        new PushData(p -> {
            sizes.add(p.length());
            return sizes.size() == 1 ? PushOutcome.TOO_LARGE : PushOutcome.ACCEPTED;
        }, () -> true).pushPendingForTest(context);
        assertEquals(10, (int) sizes.get(0));
        assertTrue(sizes.get(1) <= PushData.MAX_BATCH / 2);
        assertEquals(10, count("sync_status='SENT'"));
    }

    @Test public void rejectedBatchIsRetainedWithoutLooping() throws Exception {
        insert(3);
        AtomicInteger calls = new AtomicInteger();
        new PushData(p -> { calls.incrementAndGet(); return PushOutcome.REJECTED; }, () -> true)
                .pushPendingForTest(context);
        assertEquals(1, calls.get());
        assertEquals(3, count("sync_status='PENDING'"));
    }

    @Test public void payloadUsesEmdSchemaWithNumericValues() throws Exception {
        ContentValues values = new ContentValues();
        values.put(Action.FIELD_TYPE_NAME, 3);
        values.put(Action.FIELD_TIME_NAME, 1_800_000_002_000L);
        values.put(Action.FIELD_TIME_START_NAME, 1_800_000_001_000L);
        values.put(Action.FIELD_ADDED_NAME, 42);
        db.insertOrThrow(Action.TABLE_NAME, null, values);
        List<JSONObject> seen = new ArrayList<>();
        new PushData(p -> { seen.add(p.getJSONObject(0)); return PushOutcome.ACCEPTED; }, () -> true)
                .pushPendingForTest(context);
        JSONObject e = seen.get(0);
        assertEquals(3L, e.getLong("em_type"));
        assertEquals(1_800_000_002_000L, e.getLong("em_time"));
        assertEquals(1_800_000_001_000L, e.getLong("em_start_time"));
        assertFalse(e.has("em_time_start"));
        assertEquals(42L, e.getLong("em_added_count"));
        assertFalse(e.has("em_removed_count"));
        assertTrue(e.get("em_type") instanceof Number);
    }

    @Test public void eventsCapturedBeforeConsentAreDiscardedAndNeverSent() throws Exception {
        // Consent accepted at 1_700_000_000_000 (EmdTestSupport); legacy rows from an older version.
        insertAt(1_600_000_000_000L);
        insertAt(1_699_999_999_999L);
        insertAt(null);
        insert(2);
        List<Long> sentTimes = new ArrayList<>();
        new PushData(p -> {
            for (int i = 0; i < p.length(); i++) sentTimes.add(p.getJSONObject(i).getLong("em_time"));
            return PushOutcome.ACCEPTED;
        }, () -> true).pushPendingForTest(context);
        assertEquals(2, sentTimes.size());
        for (Long t : sentTimes) assertTrue(t >= 1_700_000_000_000L);
        assertEquals(0, count("em_time IS NULL OR em_time<1700000000000"));
        assertEquals(2, count("sync_status='SENT'"));
    }

    @Test public void consentAcceptancePurgeKeepsLaterAndAcknowledgedEvents() throws Exception {
        insertAt(1_000L);
        insertAt(5_000L);
        db.execSQL("UPDATE " + Action.TABLE_NAME + " SET sync_status='SENT' WHERE em_time=5000");
        insertAt(9_000L);
        PushData.purgeEventsBeforeConsent(context, 8_000L);
        assertEquals(0, count("em_time=1000"));
        assertEquals(1, count("em_time=5000 AND sync_status='SENT'"));
        assertEquals(1, count("em_time=9000"));
    }

    @Test public void consentWithdrawalDiscardsLocalEvents() throws Exception {
        insert(4);
        new EmdDeviceStore(context).withdrawConsent();
        PushData.discardLocalEvents(context);
        assertEquals(0, count("1=1"));
        assertFalse(EmdDeviceStore.hasConsent(context));
        assertFalse(new EmdDeviceStore(context).isRegistered());
    }

    private void insertAt(Long time) {
        ContentValues values = new ContentValues();
        values.put(Action.FIELD_TYPE_NAME, 16);
        if (time == null) values.putNull(Action.FIELD_TIME_NAME);
        else values.put(Action.FIELD_TIME_NAME, time);
        values.put(Action.FIELD_ADDED_NAME, 1);
        assertTrue(db.insertOrThrow(Action.TABLE_NAME, null, values) > 0);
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
