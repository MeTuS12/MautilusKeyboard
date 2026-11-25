package com.mautilus.emcare;

import android.content.Context;

public final class ActionTracker {
    private static final int KEYBOARD_EVENT_TYPE = 16;
    private ActionTracker() {}

    public static void LogKeyboardEvent(Context context) {
        // Preserve legacy event semantics: one event for each invocation.
        EventPersistor.log(context, KEYBOARD_EVENT_TYPE, System.currentTimeMillis(), 1, 0);
    }

    public static void ForcePush(Context context) {
        EventPersistor.forcePush(context);
    }
}
