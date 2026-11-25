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

/** Test against a physically created v1 database; never touches the installed app database. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class SQLiteMigrationTest {
    @Test public void upgradesV1WithoutDeletingEvents() {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "emcare_migration_" + UUID.randomUUID() + ".db";
        SQLiteDatabase old = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null);
        try {
            old.execSQL("CREATE TABLE em_action (em_id INTEGER PRIMARY KEY, em_type VARCHAR(200), "
                    + "em_added_count INTEGER, em_removed_count INTEGER, "
                    + "em_time_start INTEGER, em_time INTEGER)");
            old.execSQL("CREATE TABLE em_parameters (em_id INTEGER PRIMARY KEY, em_key VARCHAR(200), "
                    + "em_value VARCHAR(200))");
            old.execSQL("INSERT INTO em_action (em_id, em_type, em_added_count, em_time) "
                    + "VALUES (42, '16', 1, 123456)");
            old.setVersion(1);
        } finally { old.close(); }

        SQLiteHelper helper = new SQLiteHelper(context, name, null, 2);
        try {
            SQLiteDatabase upgraded = helper.getWritableDatabase();
            assertEquals(2, upgraded.getVersion());
            try (Cursor rows = upgraded.query(Action.TABLE_NAME,
                    new String[]{Action.FIELD_ID_NAME, Action.FIELD_TYPE_NAME,
                            Action.FIELD_TIME_NAME, Action.FIELD_SYNC_STATUS,
                            Action.FIELD_SENT_AT, Action.FIELD_BATCH_ID},
                    null, null, null, null, null)) {
                assertEquals(1, rows.getCount());
                assertTrue(rows.moveToFirst());
                assertEquals(42, rows.getInt(0));
                assertEquals("16", rows.getString(1));
                assertEquals(123456L, rows.getLong(2));
                assertEquals(Action.STATUS_PENDING, rows.getString(3));
                assertTrue(rows.isNull(4));
                assertTrue(rows.isNull(5));
            }
        } finally { helper.close(); context.deleteDatabase(name); }
    }

    @Test public void freshV2DatabaseHasExpectedColumnsAndDefaults() {
        Context context = ApplicationProvider.getApplicationContext();
        String name = "emcare_fresh_" + UUID.randomUUID() + ".db";
        SQLiteHelper helper = new SQLiteHelper(context, name, null, 2);
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.execSQL("INSERT INTO em_action (em_type, em_time) VALUES (16, 789)");
            try (Cursor row = db.rawQuery(
                    "SELECT sync_status, sent_at, batch_id FROM em_action", null)) {
                assertTrue(row.moveToFirst());
                assertEquals(Action.STATUS_PENDING, row.getString(0));
                assertTrue(row.isNull(1));
                assertTrue(row.isNull(2));
            }
        } finally { helper.close(); context.deleteDatabase(name); }
    }
}
