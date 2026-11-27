package com.mautilus.emcare;

import android.content.Context;

/** Test helpers for the EMBoard consent / EMData registration state. */
public final class EmdTestSupport {
    /** Reversible fake: Robolectric has no AndroidKeyStore. */
    public static final TokenCipher FAKE_CIPHER = new TokenCipher() {
        @Override public String encrypt(String plain) { return "enc:" + new StringBuilder(plain).reverse(); }

        @Override public String decrypt(String stored) {
            if (!stored.startsWith("enc:")) throw new IllegalArgumentException("not encrypted");
            return new StringBuilder(stored.substring(4)).reverse().toString();
        }
    };

    private EmdTestSupport() {}

    /** Clears consent/registration and static caches. */
    public static void reset(Context context) {
        EmdDeviceStore.setCipherForTest(FAKE_CIPHER);
        new EmdDeviceStore(context).withdrawConsent();
        EmdDeviceStore.resetCacheForTest();
    }

    public static EmdDeviceStore grantConsent(Context context) {
        reset(context);
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.acceptConsent(1_700_000_000_000L);
        return store;
    }

    public static EmdDeviceStore completeOnboarding(Context context) throws Exception {
        EmdDeviceStore store = grantConsent(context);
        store.saveRegistrationData("STUDY-1", "DR-TEST-01", "P-001", "");
        store.saveCredentials("dev-123", "tok-secret", "KEY-ABC", EmdDeviceStore.STATUS_PENDING);
        return store;
    }
}
