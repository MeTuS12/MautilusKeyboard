package com.mautilus.emcare;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

public final class DatabaseConnection {
    public static final String DATABASE_NAME = "db_em_local";
    private static final int VERSION = 2;
    private static SQLiteHelper helper;

    private DatabaseConnection() {}

    static synchronized SQLiteDatabase getDatabase(Context context) {
        if (helper == null) {
            helper = new SQLiteHelper(context.getApplicationContext(), DATABASE_NAME, null, VERSION);
        }
        return helper.getWritableDatabase();
    }
}
