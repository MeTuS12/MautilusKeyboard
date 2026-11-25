package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.mautilus.emcare.entity.Action;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Real Android SQLite tests: NEVER touches the application database. */
@RunWith(AndroidJUnit4.class)
public class SQLiteDeviceIntegrationTest {
    @Test public void realSQLitePreservesValuesAndDefaultsToPending() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String dbName = "emboard_it_" + UUID.randomUUID() + ".db";
        SQLiteHelper helper = new SQLiteHelper(context, dbName, null, 2);
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues values = new ContentValues();
            values.put(Action.FIELD_TYPE_NAME, 16);
            values.put(Action.FIELD_TIME_NAME, 1700000000000L);
            values.put(Action.FIELD_ADDED_NAME, 1);
            values.put(Action.FIELD_REMOVED_NAME, 0);
            long id = db.insertOrThrow(Action.TABLE_NAME, null, values);
            try (Cursor c = db.query(Action.TABLE_NAME,
                    new String[]{Action.FIELD_TIME_NAME, Action.FIELD_SYNC_STATUS, Action.FIELD_SENT_AT},
                    Action.FIELD_ID_NAME + "=?", new String[]{Long.toString(id)}, null, null, null)) {
                assertTrue(c.moveToFirst());
                assertEquals(1700000000000L, c.getLong(0));
                assertEquals(Action.STATUS_PENDING, c.getString(1));
                assertTrue(c.isNull(2));
                assertFalse(c.moveToNext());
            }
        } finally {
            helper.close();
            context.deleteDatabase(dbName);
        }
    }

    @Test public void realSQLiteMigrationRetainsLegacyRecord() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String dbName = "emboard_migration_it_" + UUID.randomUUID() + ".db";
        // Explicitly construct a v1 database with the columns used by existing installations.
        SQLiteHelper legacy = new SQLiteHelper(context, dbName, null, 1) {
            @Override public void onCreate(SQLiteDatabase db) {
                db.execSQL("CREATE TABLE " + Action.TABLE_NAME + " ("
                        + Action.FIELD_ID_NAME + " INTEGER PRIMARY KEY, "
                        + Action.FIELD_TYPE_NAME + " VARCHAR(200), "
                        + Action.FIELD_ADDED_NAME + " INTEGER, "
                        + Action.FIELD_REMOVED_NAME + " INTEGER, "
                        + Action.FIELD_TIME_START_NAME + " INTEGER, "
                        + Action.FIELD_TIME_NAME + " INTEGER)");
            }
        };
        try {
            SQLiteDatabase db = legacy.getWritableDatabase();
            ContentValues old = new ContentValues();
            old.put(Action.FIELD_TYPE_NAME, 16);
            old.put(Action.FIELD_TIME_NAME, 123456789L);
            long originalId = db.insertOrThrow(Action.TABLE_NAME, null, old);
            legacy.close();
            SQLiteHelper current = new SQLiteHelper(context, dbName, null, 2);
            try {
                db = current.getWritableDatabase();
                try (Cursor c = db.query(Action.TABLE_NAME,
                        new String[]{Action.FIELD_ID_NAME, Action.FIELD_TIME_NAME, Action.FIELD_SYNC_STATUS},
                        null, null, null, null, null)) {
                    assertTrue(c.moveToFirst());
                    assertEquals(originalId, c.getLong(0));
                    assertEquals(123456789L, c.getLong(1));
                    assertEquals(Action.STATUS_PENDING, c.getString(2));
                    assertFalse(c.moveToNext());
                }
            } finally { current.close(); }
        } finally {
            legacy.close();
            context.deleteDatabase(dbName);
        }
    }
}
