package com.mautilus.emcare;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import com.menny.android.anysoftkeyboard.BuildConfig;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Client of the EMData v1.0.r2 device API: device registration (handshake) and authenticated
 * push. Contract: {@code POST /api/v1/register-device} {study, doctor, participant_reference,
 * device, os_version?, device_model?} → 201 {device_id, device_token, key, status}; 400 invalid
 * code format, 403 study/doctor not authorised; {@code POST /api/v1/push} with {@code
 * X-Device-ID} + {@code Authorization: Bearer} and {data, app_version?, app_build?}.
 */
public class EmdClient {
    private static final String TAG = "EMBoardEmd";
    public static final String URL_EMCA_KEY_PROVIDER = "content://com.mautilus.emcare.key.provider";

    /** Classification of a push response (see SRS PEMB transmission-failure handling). */
    public enum PushOutcome {
        /** 200 + status OK: batch stored by EMD. */
        ACCEPTED,
        /** 5xx, 503 rate limit, network failure: retry later, events retained. */
        RETRY,
        /** 401: credentials rejected; re-registration required. */
        UNAUTHORIZED,
        /** 403: device blocked by an administrator. */
        BLOCKED,
        /** 413: batch too large; resend in smaller batches. */
        TOO_LARGE,
        /** 400 or other 4xx: payload rejected; retained, not retried in a loop. */
        REJECTED
    }

    /** Registration rejected because study or doctor is not authorised in EMD (HTTP 403). */
    public static final int HTTP_NOT_AUTHORISED = 403;

    public static final class RegistrationResult {
        public final boolean ok;
        public final int httpStatus;
        public final String error;

        RegistrationResult(boolean ok, int httpStatus, String error) {
            this.ok = ok;
            this.httpStatus = httpStatus;
            this.error = error;
        }
    }

    private final HttpClient http;
    private final String baseUrl;

    public EmdClient() {
        this(HttpClient.DEFAULT, EmdConfig.baseUrl());
    }

    EmdClient(HttpClient http, String baseUrl) {
        this.http = http;
        this.baseUrl = baseUrl;
    }

    /** Reads the EMCA Key if EMCare Android is installed; optional since EMD registration. */
    public static String readEmcaKey(Context context) {
        try (Cursor cursor = context.getContentResolver().query(
                Uri.parse(URL_EMCA_KEY_PROVIDER), null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String key = cursor.getString(cursor.getColumnIndexOrThrow("Key"));
                if (key != null && !key.trim().isEmpty()) return key.trim();
            }
        } catch (Exception e) {
            Log.i(TAG, "EMCA key provider not available");
        }
        return "";
    }

    static JSONObject deviceMetadata(EmdDeviceStore store) throws Exception {
        JSONObject device = new JSONObject();
        device.put("app", "EMBoard");
        device.put("app_version", BuildConfig.VERSION_NAME);
        device.put("app_version_code", BuildConfig.VERSION_CODE);
        device.put("platform", "android");
        device.put("android_sdk", Build.VERSION.SDK_INT);
        device.put("manufacturer", Build.MANUFACTURER);
        device.put("model", Build.MODEL);
        device.put("consent_version", EmdConfig.CONSENT_VERSION);
        device.put("consent_accepted_at", store.consentAcceptedAt());
        return device;
    }

    /**
     * Registers this device with the registration data held in {@code store}. Must not run on the
     * UI thread. On success, credentials are persisted in {@code store}.
     */
    public RegistrationResult register(EmdDeviceStore store) {
        if (baseUrl.isEmpty()) return new RegistrationResult(false, 0, "EMD endpoint not configured");
        if (!store.hasRegistrationData()) return new RegistrationResult(false, 0, "missing registration data");
        try {
            JSONObject body = new JSONObject();
            String study = EmdConfig.normalizeCode(store.study());
            String doctor = EmdConfig.normalizeCode(store.doctor());
            if (!EmdConfig.isValidCode(study) || !EmdConfig.isValidCode(doctor)) {
                return new RegistrationResult(false, 0, "invalid study or doctor code");
            }
            body.put("study", study);
            body.put("doctor", doctor);
            body.put("participant_reference", store.participantReference());
            if (!store.existingKey().isEmpty()) body.put("existing_key", store.existingKey());
            body.put("device", deviceMetadata(store));
            putMeta(body, "os_version", Build.VERSION.RELEASE);
            putMeta(body, "device_model", deviceModel());
            HttpClient.Response r = http.postJson(baseUrl + EmdConfig.PATH_REGISTER,
                    new HashMap<>(), body.toString());
            if (r.status != 201 && r.status != 200) {
                return new RegistrationResult(false, r.status, errorMessage(r));
            }
            JSONObject json = new JSONObject(r.body);
            String deviceId = json.optString("device_id", "");
            String token = json.optString("device_token", "");
            if (deviceId.isEmpty() || token.isEmpty()) {
                return new RegistrationResult(false, r.status, "incomplete registration response");
            }
            store.saveCredentials(deviceId, token, json.optString("key", ""),
                    json.optString("status", EmdDeviceStore.STATUS_PENDING));
            Log.i(TAG, "Device registered with EMD; status=" + store.status());
            return new RegistrationResult(true, r.status, null);
        } catch (Exception e) {
            Log.w(TAG, "Device registration failed: " + e.getClass().getSimpleName());
            return new RegistrationResult(false, 0, e.getClass().getSimpleName());
        }
    }

    /** Sends one batch. Must not run on the UI thread. */
    public PushOutcome push(EmdDeviceStore store, JSONArray events) {
        String deviceId = store.deviceId();
        String token = store.token();
        if (baseUrl.isEmpty() || deviceId.isEmpty() || token == null) return PushOutcome.UNAUTHORIZED;
        try {
            JSONObject body = new JSONObject();
            // No "key": EMD binds the batch to the device's server-side subject key.
            body.put("data", events);
            putMeta(body, "app_version", BuildConfig.VERSION_NAME);
            body.put("app_build", BuildConfig.VERSION_CODE);
            Map<String, String> headers = new HashMap<>();
            headers.put("X-Device-ID", deviceId);
            headers.put("Authorization", "Bearer " + token);
            HttpClient.Response r = http.postJson(baseUrl + EmdConfig.PATH_PUSH, headers, body.toString());
            PushOutcome outcome = classify(r);
            if (outcome == PushOutcome.ACCEPTED) {
                store.updateSubjectKey(new JSONObject(r.body).optString("key", ""));
            } else {
                Log.w(TAG, "Push HTTP " + r.status + " -> " + outcome);
            }
            return outcome;
        } catch (Exception e) {
            Log.w(TAG, "Push failed: " + e.getClass().getSimpleName());
            return PushOutcome.RETRY;
        }
    }

    /** "Manufacturer Model", without repeating the manufacturer when the model already has it. */
    static String deviceModel() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        if (manufacturer.isEmpty()
                || model.toLowerCase(java.util.Locale.ROOT)
                        .startsWith(manufacturer.toLowerCase(java.util.Locale.ROOT))) {
            return model;
        }
        return manufacturer + " " + model;
    }

    private static void putMeta(JSONObject body, String name, String raw) throws Exception {
        String value = EmdConfig.metaValue(raw);
        if (!value.isEmpty()) body.put(name, value);
    }

    static PushOutcome classify(HttpClient.Response r) {
        if (r.status == 200) {
            try {
                return "OK".equals(new JSONObject(r.body).optString("status"))
                        ? PushOutcome.ACCEPTED : PushOutcome.RETRY;
            } catch (Exception e) {
                return PushOutcome.RETRY;
            }
        }
        if (r.status == 401) return PushOutcome.UNAUTHORIZED;
        if (r.status == 403) return PushOutcome.BLOCKED;
        if (r.status == 413) return PushOutcome.TOO_LARGE;
        if (r.status >= 400 && r.status < 500 && r.status != 408 && r.status != 429) {
            return PushOutcome.REJECTED;
        }
        return PushOutcome.RETRY;
    }

    private static String errorMessage(HttpClient.Response r) {
        try {
            return new JSONObject(r.body).optString("error", "HTTP " + r.status);
        } catch (Exception e) {
            return "HTTP " + r.status;
        }
    }
}
