package com.mautilus.emcare;

import com.menny.android.anysoftkeyboard.BuildConfig;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * EMData (EMD v1.0.r2) endpoint configuration and client-side contract rules. The base URL is injected per build type from
 * Gradle ({@code emdBaseUrl} / {@code emdBaseUrlQa}); no credential is compiled into the app.
 */
public final class EmdConfig {
    public static final String PATH_REGISTER = "/api/v1/register-device";
    public static final String PATH_PUSH = "/api/v1/push";
    /** Version of the information/consent text the user accepts (see SRS PEMB, consent). */
    public static final String CONSENT_VERSION = "EMB-CONSENT-1.0";
    /** Retry interval after the backend reports the device as blocked (HTTP 403). */
    public static final long BLOCKED_RETRY_MS = 24L * 60 * 60 * 1000;

    /**
     * Study and doctor codes accepted by EMD v1.0.r2 (SRS-053): upper-case letters, digits and
     * hyphens, 4-32 characters, starting with a letter or digit. Same pattern as the server.
     */
    static final Pattern ENROLMENT_CODE = Pattern.compile("^[A-Z0-9][A-Z0-9-]{3,31}$");
    /** Maximum length EMD accepts for optional client metadata (app/OS version, model). */
    static final int MAX_META_LEN = 64;

    private EmdConfig() {}

    /** Trims and upper-cases a study/doctor code, as the server does before validating it. */
    public static String normalizeCode(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }

    /** @return true if the (already normalized) code matches the EMD enrolment code format. */
    public static boolean isValidCode(String code) {
        return code != null && ENROLMENT_CODE.matcher(code).matches();
    }

    /**
     * Makes an optional metadata value acceptable to EMD: trimmed, non-printable characters
     * removed, at most {@link #MAX_META_LEN} characters. Returns "" when nothing remains.
     */
    static String metaValue(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : raw.trim().toCharArray()) {
            if (c >= 0x20 && c < 0x7f) sb.append(c);
        }
        String v = sb.toString().trim();
        return v.length() > MAX_META_LEN ? v.substring(0, MAX_META_LEN).trim() : v;
    }

    /** @return the configured HTTPS base URL without trailing slash, or "" if not configured. */
    public static String baseUrl() {
        return normalize(BuildConfig.EMD_BASE_URL);
    }

    static String normalize(String raw) {
        if (raw == null) return "";
        String url = raw.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        // Credentials and events are only ever sent over TLS.
        return url.startsWith("https://") ? url : "";
    }

    public static boolean isConfigured() {
        return !baseUrl().isEmpty();
    }
}
