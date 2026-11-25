package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import com.anysoftkeyboard.AnySoftKeyboardRobolectricTestRunner;
import com.mautilus.emcare.entity.Action;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Local integration tests of the SQL rules used by PushData. No HTTP is performed. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class SyncStateEdgeCasesTest {
    @Test public void failedBatchOnlyReturnsItsOwnRowsToPending() {
        withDatabase(db -> {
            insert(db, 1); insert(db, 2); insert(db, 3);
            markInFlight(db, "batch-A", 1, 2);
            markInFlight(db, "batch-B", 3);
            ContentValues rollback = new ContentValues();
            rollback.put(Action.FIELD_SYNC_STATUS, Action.STATUS_PENDING);
            rollback.putNull(Action.FIELD_SENT_AT);
            rollback.putNull(Action.FIELD_BATCH_ID);
            assertEquals(2, db.update(Action.TABLE_NAME, rollback,
                    Action.FIELD_BATCH_ID + "=? AND " + Action.FIELD_SYNC_STATUS + "=?",
                    new String[]{"batch-A", Action.STATUS_IN_FLIGHT}));
            assertEquals(2, count(db, "sync_status='PENDING' AND batch_id IS NULL"));
            assertEquals(1, count(db, "sync_status='IN_FLIGHT' AND batch_id='batch-B'"));
        });
    }

    @Test public void interruptedInFlightRowsCanBeRecoveredWithoutLosingSentRows() {
        withDatabase(db -> {
            insert(db, 1); insert(db, 2); insert(db, 3);
            markInFlight(db, "interrupted", 1, 2);
            ContentValues sent = new ContentValues();
            sent.put(Action.FIELD_SYNC_STATUS, Action.STATUS_SENT);
            sent.put(Action.FIELD_SENT_AT, 123456L);
            assertEquals(1, db.update(Action.TABLE_NAME, sent, "em_id=3", null));
            ContentValues recover = new ContentValues();
            recover.put(Action.FIELD_SYNC_STATUS, Action.STATUS_PENDING);
            recover.putNull(Action.FIELD_BATCH_ID);
            assertEquals(2, db.update(Action.TABLE_NAME, recover,
                    Action.FIELD_SYNC_STATUS + "=?", new String[]{Action.STATUS_IN_FLIGHT}));
            assertEquals(2, count(db, "sync_status='PENDING' AND batch_id IS NULL"));
            assertEquals(1, count(db, "sync_status='SENT' AND sent_at=123456"));
        });
    }

    @Test public void sentRowCannotBeAcknowledgedAgainByStaleBatch() {
        withDatabase(db -> {
            insert(db, 1);
            markInFlight(db, "old-batch", 1);
            ContentValues sent = new ContentValues();
            sent.put(Action.FIELD_SYNC_STATUS, Action.STATUS_SENT);
            sent.put(Action.FIELD_SENT_AT, 900L);
            sent.putNull(Action.FIELD_BATCH_ID);
            assertEquals(1, db.update(Action.TABLE_NAME, sent,
                    "batch_id=? AND sync_status=?",
                    new String[]{"old-batch", Action.STATUS_IN_FLIGHT}));
            assertEquals(0, db.update(Action.TABLE_NAME, sent,
                    "batch_id=? AND sync_status=?",
                    new String[]{"old-batch", Action.STATUS_IN_FLIGHT}));
            assertEquals(1, count(db, "sync_status='SENT' AND sent_at=900"));
        });
    }

    @Test public void retentionNeverDeletesPendingOrInFlightRows() {
        withDatabase(db -> {
            for (int i = 1; i <= 5; i++) insert(db, i);
            db.execSQL("UPDATE em_action SET sync_status='SENT',sent_at=1 WHERE em_id=1");
            db.execSQL("UPDATE em_action SET sync_status='SENT',sent_at=999999 WHERE em_id=2");
            db.execSQL("UPDATE em_action SET sync_status='IN_FLIGHT',sent_at=1,batch_id='x' WHERE em_id=3");
            db.execSQL("UPDATE em_action SET sent_at=1 WHERE em_id=4");
            assertEquals(1, db.delete(Action.TABLE_NAME,
                    "sync_status=? AND sent_at<?", new String[]{Action.STATUS_SENT, "500000"}));
            assertEquals(0, count(db, "em_id=1"));
            assertEquals(1, count(db, "em_id=2 AND sync_status='SENT'"));
            assertEquals(1, count(db, "em_id=3 AND sync_status='IN_FLIGHT'"));
            assertEquals(2, count(db, "sync_status='PENDING'"));
        });
    }

    @Test public void batchSelectionIsLimitedAndOrdered() {
        withDatabase(db -> {
            for (int i = 1; i <= 12; i++) insert(db, i);
            markInFlight(db, "busy", 3, 4);
            try (Cursor cursor = db.query(Action.TABLE_NAME,
                    new String[]{Action.FIELD_ID_NAME}, "sync_status=?",
                    new String[]{Action.STATUS_PENDING}, null, null, "em_id ASC", "5")) {
                long[] expected = {1, 2, 5, 6, 7};
                for (long id : expected) {
                    assertTrue(cursor.moveToNext());
                    assertEquals(id, cursor.getLong(0));
                }
                assertFalse(cursor.moveToNext());
            }
        });
    }

    @Test public void transactionRollbackDoesNotLeavePartialBatch() {
        withDatabase(db -> {
            insert(db, 1); insert(db, 2);
            db.beginTransaction();
            try {
                markInFlight(db, "incomplete", 1);
                // Simulates failure before setTransactionSuccessful().
            } finally { db.endTransaction(); }
            assertEquals(2, count(db, "sync_status='PENDING' AND batch_id IS NULL"));
        });
    }

    private interface DatabaseCase { void run(SQLiteDatabase db); }

    private static void withDatabase(DatabaseCase testCase) {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "emboard_sync_edges_" + UUID.randomUUID() + ".db";
        SQLiteHelper helper = new SQLiteHelper(context, name, null, 2);
        try { testCase.run(helper.getWritableDatabase()); }
        finally { helper.close(); context.deleteDatabase(name); }
    }

    private static void insert(SQLiteDatabase db, long id) {
        ContentValues cv = new ContentValues();
        cv.put(Action.FIELD_ID_NAME, id);
        cv.put(Action.FIELD_TYPE_NAME, 16);
        cv.put(Action.FIELD_TIME_NAME, id * 1000L);
        db.insertOrThrow(Action.TABLE_NAME, null, cv);
    }

    private static void markInFlight(SQLiteDatabase db, String batch, long... ids) {
        ContentValues values = new ContentValues();
        values.put(Action.FIELD_SYNC_STATUS, Action.STATUS_IN_FLIGHT);
        values.put(Action.FIELD_BATCH_ID, batch);
        for (long id : ids) assertEquals(1, db.update(Action.TABLE_NAME, values,
                "em_id=?", new String[]{Long.toString(id)}));
    }

    private static int count(SQLiteDatabase db, String where) {
        try (Cursor cursor = db.query(Action.TABLE_NAME, new String[]{"COUNT(*)"},
                where, null, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        }
    }
}
