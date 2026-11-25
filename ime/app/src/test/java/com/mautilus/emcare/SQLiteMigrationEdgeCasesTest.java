package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import com.anysoftkeyboard.AnySoftKeyboardRobolectricTestRunner;
import com.mautilus.emcare.entity.Action;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Upgrade checks with representative legacy nullable values and multiple events. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class SQLiteMigrationEdgeCasesTest {
    @Test public void migrationPreservesLegacyPayloadIncludingNullsAndIds() {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "emboard_legacy_payload_" + UUID.randomUUID() + ".db";
        makeVersionOneDatabase(context, name);
        SQLiteHelper helper = new SQLiteHelper(context, name, null, 2);
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            assertEquals(2, db.getVersion());
            try (Cursor rows = db.rawQuery("SELECT em_id, em_type, em_time, em_time_start, "
                    + "em_added_count, em_removed_count, sync_status, sent_at, batch_id "
                    + "FROM em_action ORDER BY em_id", null)) {
                assertEquals(3, rows.getCount());
                assertTrue(rows.moveToNext());
                assertEquals(1, rows.getInt(0));
                assertEquals("16", rows.getString(1));
                assertEquals(123L, rows.getLong(2));
                assertEquals(120L, rows.getLong(3));
                assertEquals(1, rows.getInt(4));
                assertTrue(rows.isNull(5));
                assertEquals(Action.STATUS_PENDING, rows.getString(6));
                assertTrue(rows.isNull(7));
                assertTrue(rows.isNull(8));
                assertTrue(rows.moveToNext());
                assertEquals(7, rows.getInt(0));
                assertEquals("17", rows.getString(1));
                assertTrue(rows.isNull(2));
                assertEquals(2, rows.getInt(5));
                assertEquals(Action.STATUS_PENDING, rows.getString(6));
                assertTrue(rows.moveToNext());
                assertEquals(99, rows.getInt(0));
                assertEquals("16", rows.getString(1));
                assertEquals(999L, rows.getLong(2));
                assertFalse(rows.moveToNext());
            }
        } finally { helper.close(); context.deleteDatabase(name); }
    }

    @Test public void reopeningMigratedDatabaseDoesNotReapplyColumnAdditions() {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "emboard_reopen_migrated_" + UUID.randomUUID() + ".db";
        makeVersionOneDatabase(context, name);
        SQLiteHelper first = new SQLiteHelper(context, name, null, 2);
        try { assertEquals(2, first.getWritableDatabase().getVersion()); }
        finally { first.close(); }
        SQLiteHelper second = new SQLiteHelper(context, name, null, 2);
        try {
            SQLiteDatabase db = second.getWritableDatabase();
            assertEquals(2, db.getVersion());
            try (Cursor rows = db.rawQuery("SELECT COUNT(*) FROM em_action", null)) {
                assertTrue(rows.moveToFirst());
                assertEquals(3, rows.getInt(0));
            }
        } finally { second.close(); context.deleteDatabase(name); }
    }

    private static void makeVersionOneDatabase(Context context, String name) {
        SQLiteDatabase db = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null);
        try {
            db.execSQL("CREATE TABLE em_action (em_id INTEGER PRIMARY KEY, em_type VARCHAR(200), "
                    + "em_added_count INTEGER, em_removed_count INTEGER, em_time_start INTEGER, em_time INTEGER)");
            db.execSQL("CREATE TABLE em_parameters (em_id INTEGER PRIMARY KEY, "
                    + "em_key VARCHAR(200), em_value VARCHAR(200))");
            db.execSQL("INSERT INTO em_action (em_id,em_type,em_time,em_time_start,em_added_count) "
                    + "VALUES (1,'16',123,120,1)");
            db.execSQL("INSERT INTO em_action (em_id,em_type,em_removed_count) VALUES (7,'17',2)");
            db.execSQL("INSERT INTO em_action (em_id,em_type,em_time) VALUES (99,'16',999)");
            db.setVersion(1);
        } finally { db.close(); }
    }
}
