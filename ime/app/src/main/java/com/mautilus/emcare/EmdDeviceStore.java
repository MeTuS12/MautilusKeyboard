package com.mautilus.emcare;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * Local state of the EMBoard ↔ EMData association: consent, registration form data and the
 * device credentials returned by {@code POST /api/v1/register-device}. The device token is stored
 * only encrypted ({@link TokenCipher}) and is never logged.
 */
public final class EmdDeviceStore {
    private static final String TAG = "EMBoardEmdStore";
    static final String PREFS = "emboard_emd";

    static final String K_CONSENT_VERSION = "consent_version";
    static final String K_CONSENT_AT = "consent_accepted_at";
    static final String K_STUDY = "study";
    static final String K_DOCTOR = "doctor";
    static final String K_PARTICIPANT = "participant_reference";
    static final String K_EXISTING_KEY = "existing_key";
    static final String K_DEVICE_ID = "device_id";
    static final String K_TOKEN = "device_token_enc";
    static final String K_SUBJECT_KEY = "subject_key";
    static final String K_STATUS = "status";
    static final String K_BLOCKED_AT = "blocked_at";
    static final String K_LAST_PUSH_OK_AT = "last_push_ok_at";

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_VALIDATED = "validated";
    public static final String STATUS_BLOCKED = "blocked";

    private static volatile TokenCipher cipherOverride;
    private static volatile Boolean consentCache;

    private final SharedPreferences prefs;
    private final TokenCipher cipher;

    public EmdDeviceStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        TokenCipher override = cipherOverride;
        cipher = override != null ? override : new TokenCipher.Keystore();
    }

    /** Test hook: Robolectric has no AndroidKeyStore provider. */
    static void setCipherForTest(TokenCipher testCipher) {
        cipherOverride = testCipher;
    }

    // ---- consent ----

    /** Fast check used on the keyboard event path (cached after first read). */
    public static boolean hasConsent(Context context) {
        Boolean cached = consentCache;
        if (cached != null) return cached;
        boolean value = new EmdDeviceStore(context).readConsent();
        consentCache = value;
        return value;
    }

    private boolean readConsent() {
        return EmdConfig.CONSENT_VERSION.equals(prefs.getString(K_CONSENT_VERSION, null));
    }

    public void acceptConsent(long now) {
        prefs.edit().putString(K_CONSENT_VERSION, EmdConfig.CONSENT_VERSION)
                .putLong(K_CONSENT_AT, now).commit();
        consentCache = true;
    }

    public long consentAcceptedAt() {
        return prefs.getLong(K_CONSENT_AT, 0L);
    }

    /** Withdrawal: forget consent, credentials and registration data. */
    public void withdrawConsent() {
        prefs.edit().clear().commit();
        consentCache = false;
    }

    static void resetCacheForTest() {
        consentCache = null;
    }

    // ---- registration form ----

    public void saveRegistrationData(String study, String doctor, String participant,
                                     String existingKey) {
        prefs.edit().putString(K_STUDY, study).putString(K_DOCTOR, doctor)
                .putString(K_PARTICIPANT, participant)
                .putString(K_EXISTING_KEY, existingKey).commit();
    }

    public String study() { return prefs.getString(K_STUDY, ""); }

    public String doctor() { return prefs.getString(K_DOCTOR, ""); }

    public String participantReference() { return prefs.getString(K_PARTICIPANT, ""); }

    public String existingKey() { return prefs.getString(K_EXISTING_KEY, ""); }

    public boolean hasRegistrationData() {
        return !study().isEmpty() && !doctor().isEmpty() && !participantReference().isEmpty();
    }

    // ---- credentials ----

    public void saveCredentials(String deviceId, String token, String subjectKey, String status)
            throws Exception {
        prefs.edit().putString(K_DEVICE_ID, deviceId)
                .putString(K_TOKEN, cipher.encrypt(token))
                .putString(K_SUBJECT_KEY, subjectKey)
                .putString(K_STATUS, status == null ? STATUS_PENDING : status)
                .remove(K_BLOCKED_AT).commit();
    }

    public void clearCredentials() {
        prefs.edit().remove(K_DEVICE_ID).remove(K_TOKEN).remove(K_SUBJECT_KEY)
                .remove(K_STATUS).remove(K_BLOCKED_AT).commit();
    }

    public boolean isRegistered() {
        return !deviceId().isEmpty() && prefs.contains(K_TOKEN);
    }

    public String deviceId() { return prefs.getString(K_DEVICE_ID, ""); }

    /** @return the decrypted token, or null if missing/unreadable (credentials are then cleared). */
    String token() {
        String stored = prefs.getString(K_TOKEN, null);
        if (stored == null) return null;
        try {
            return cipher.decrypt(stored);
        } catch (Exception e) {
            Log.w(TAG, "Stored device token unreadable; registration required");
            clearCredentials();
            return null;
        }
    }

    /** Subject key assigned by EMD (shown to the user so an administrator can validate it). */
    public String subjectKey() { return prefs.getString(K_SUBJECT_KEY, ""); }

    public void updateSubjectKey(String key) {
        if (key != null && !key.isEmpty() && !key.equals(subjectKey())) {
            prefs.edit().putString(K_SUBJECT_KEY, key).commit();
        }
    }

    public String status() { return prefs.getString(K_STATUS, ""); }

    public void markBlocked(long now) {
        prefs.edit().putString(K_STATUS, STATUS_BLOCKED).putLong(K_BLOCKED_AT, now).commit();
    }

    public boolean isBlocked(long now) {
        return STATUS_BLOCKED.equals(status())
                && now - prefs.getLong(K_BLOCKED_AT, 0L) < EmdConfig.BLOCKED_RETRY_MS;
    }

    public void markPushAccepted(long now) {
        SharedPreferences.Editor edit = prefs.edit().putLong(K_LAST_PUSH_OK_AT, now);
        // EMD ingests for pending and validated devices; a 200 after a block means it was lifted.
        if (STATUS_BLOCKED.equals(status())) edit.putString(K_STATUS, STATUS_PENDING).remove(K_BLOCKED_AT);
        edit.commit();
    }

    public long lastPushAcceptedAt() { return prefs.getLong(K_LAST_PUSH_OK_AT, 0L); }

    /** Onboarding is complete when consent is current and the device holds EMD credentials. */
    public boolean isOnboardingComplete() {
        return readConsent() && isRegistered();
    }
}
