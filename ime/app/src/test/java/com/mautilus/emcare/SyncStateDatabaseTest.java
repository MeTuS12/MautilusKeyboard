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

/** Checks SQL state transitions used by PushData, not the HTTP implementation itself. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class SyncStateDatabaseTest {
    @Test public void acknowledgementIsScopedToBatchAndDoesNotTouchNewEvents() {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "emcare_sync_" + UUID.randomUUID() + ".db";
        SQLiteHelper helper = new SQLiteHelper(context, name, null, 2);
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            insert(db, 1); insert(db, 2);
            ContentValues lock = new ContentValues();
            lock.put(Action.FIELD_SYNC_STATUS, Action.STATUS_IN_FLIGHT);
            lock.put(Action.FIELD_BATCH_ID, "batch-1");
            assertEquals(2, db.update(Action.TABLE_NAME, lock,
                    Action.FIELD_ID_NAME + " IN (?,?)", new String[]{"1", "2"}));
            insert(db, 3); // Event captured while batch-1 is being transmitted.

            ContentValues done = new ContentValues();
            done.put(Action.FIELD_SYNC_STATUS, Action.STATUS_SENT);
            done.put(Action.FIELD_SENT_AT, 100000L);
            done.putNull(Action.FIELD_BATCH_ID);
            assertEquals(2, db.update(Action.TABLE_NAME, done,
                    Action.FIELD_BATCH_ID + "=? AND " + Action.FIELD_SYNC_STATUS + "=?",
                    new String[]{"batch-1", Action.STATUS_IN_FLIGHT}));
            assertEquals(2, countWhere(db, "sync_status='SENT'"));
            assertEquals(1, countWhere(db, "sync_status='PENDING' AND em_id=3"));
            assertEquals(3, countWhere(db, null));
        } finally { helper.close(); context.deleteDatabase(name); }
    }

    @Test public void cleanupDeletesOnlyAcknowledgedOldRows() {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "emcare_retention_" + UUID.randomUUID() + ".db";
        SQLiteHelper helper = new SQLiteHelper(context, name, null, 2);
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            insert(db, 1); insert(db, 2); insert(db, 3);
            db.execSQL("UPDATE em_action SET sync_status='SENT', sent_at=100 WHERE em_id=1");
            db.execSQL("UPDATE em_action SET sync_status='SENT', sent_at=99999 WHERE em_id=2");
            assertEquals(1, db.delete(Action.TABLE_NAME,
                    Action.FIELD_SYNC_STATUS + "=? AND " + Action.FIELD_SENT_AT + "<?",
                    new String[]{Action.STATUS_SENT, "50000"}));
            assertEquals(0, countWhere(db, "em_id=1"));
            assertEquals(1, countWhere(db, "em_id=2"));
            assertEquals(1, countWhere(db, "em_id=3 AND sync_status='PENDING'"));
        } finally { helper.close(); context.deleteDatabase(name); }
    }

    private static void insert(SQLiteDatabase db, long id) {
        ContentValues values = new ContentValues();
        values.put(Action.FIELD_ID_NAME, id);
        values.put(Action.FIELD_TYPE_NAME, 16);
        values.put(Action.FIELD_TIME_NAME, id * 1000);
        db.insertOrThrow(Action.TABLE_NAME, null, values);
    }

    private static int countWhere(SQLiteDatabase db, String where) {
        try (Cursor cursor = db.query(Action.TABLE_NAME, new String[]{"COUNT(*)"},
                where, null, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        }
    }
}
