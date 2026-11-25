package com.mautilus.emcare;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.mautilus.emcare.entity.Parameters;

public class ParametersHelper {
    private final SQLiteDatabase db;

    public ParametersHelper(Context appContext) { db = DatabaseConnection.getDatabase(appContext); }

    public String get(String key) {
        try (Cursor cursor = db.query(Parameters.TABLE_NAME,
                new String[]{Parameters.FIELD_VALUE_NAME}, Parameters.FIELD_KEY_NAME + "=?",
                new String[]{key}, null, null, null)) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    public void set(String key, String value) {
        ContentValues values = new ContentValues();
        values.put(Parameters.FIELD_KEY_NAME, key);
        values.put(Parameters.FIELD_VALUE_NAME, value);
        int affected = db.update(Parameters.TABLE_NAME, values,
                Parameters.FIELD_KEY_NAME + "=?", new String[]{key});
        if (affected == 0) db.insertOrThrow(Parameters.TABLE_NAME, null, values);
    }
}
