package com.mautilus.emcare;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import androidx.annotation.Nullable;
import com.mautilus.emcare.entity.Action;
import com.mautilus.emcare.entity.Parameters;

public class SQLiteHelper extends SQLiteOpenHelper {
    public SQLiteHelper(@Nullable Context context, @Nullable String name,
                        @Nullable SQLiteDatabase.CursorFactory factory, int version) {
        super(context, name, factory, version);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL(Action.CREATE_TABLE);
        db.execSQL(Parameters.CREATE_TABLE);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Non-destructive migration: all previously captured events remain pending.
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE " + Action.TABLE_NAME + " ADD COLUMN " + Action.FIELD_SYNC_STATUS
                    + " TEXT NOT NULL DEFAULT 'PENDING'");
            db.execSQL("ALTER TABLE " + Action.TABLE_NAME + " ADD COLUMN " + Action.FIELD_SENT_AT + " INTEGER");
            db.execSQL("ALTER TABLE " + Action.TABLE_NAME + " ADD COLUMN " + Action.FIELD_BATCH_ID + " TEXT");
        }
    }
}
