package com.mautilus.emcare;

import com.menny.android.anysoftkeyboard.BuildConfig;

/**
 * EMData (EMD v1.0.r1) endpoint configuration. The base URL is injected per build type from
 * Gradle ({@code emdBaseUrl} / {@code emdBaseUrlQa}); no credential is compiled into the app.
 */
public final class EmdConfig {
    public static final String PATH_REGISTER = "/api/v1/register-device";
    public static final String PATH_PUSH = "/api/v1/push";
    /** Version of the information/consent text the user accepts (see SRS PEMB, consent). */
    public static final String CONSENT_VERSION = "EMB-CONSENT-1.0";
    /** Retry interval after the backend reports the device as blocked (HTTP 403). */
    public static final long BLOCKED_RETRY_MS = 24L * 60 * 60 * 1000;

    private EmdConfig() {}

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
