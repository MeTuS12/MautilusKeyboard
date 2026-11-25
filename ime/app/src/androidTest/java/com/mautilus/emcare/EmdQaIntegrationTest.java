package com.mautilus.emcare;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.mautilus.emcare.EmdClient.PushOutcome;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Integration test of the real EMBoard client against the EMData QA environment (debug build,
 * BuildConfig.EMD_BASE_URL). It registers a disposable QA device (study "EMB-QA-AUTOTEST"), checks
 * the Keystore-protected credentials and pushes one synthetic event.
 *
 * <p>Opt-in only, so regular instrumentation runs never create records in EMData:
 * {@code -Pandroid.testInstrumentationRunnerArguments.emdQa=true}. Use a disposable emulator.
 */
@RunWith(AndroidJUnit4.class)
public class EmdQaIntegrationTest {

    @Test public void registersAndPushesAgainstEmdQa() throws Exception {
        assumeTrue("Set instrumentation argument emdQa=true to run against EMData QA",
                "true".equals(InstrumentationRegistry.getArguments().getString("emdQa")));
        assumeTrue("EMD_BASE_URL not configured for this build", EmdConfig.isConfigured());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

        EmdDeviceStore store = new EmdDeviceStore(context);
        store.withdrawConsent();
        store.acceptConsent(System.currentTimeMillis());
        store.saveRegistrationData("EMB-QA-AUTOTEST", "QA automated test", "EMB-QA-" + System.currentTimeMillis(), "");

        EmdClient client = new EmdClient();
        EmdClient.RegistrationResult reg = client.register(store);
        assertTrue("Registration failed: " + reg.httpStatus + " " + reg.error, reg.ok);
        assertTrue(store.isRegistered());
        assertFalse(store.subjectKey().isEmpty());
        assertEquals(EmdDeviceStore.STATUS_PENDING, store.status());

        long now = System.currentTimeMillis();
        JSONArray events = new JSONArray().put(new JSONObject()
                .put("em_type", 16).put("em_time", now).put("em_added_count", 1).put("em_removed_count", 0));
        assertEquals(PushOutcome.ACCEPTED, client.push(store, events));

        // Leave no QA credentials behind on the test installation.
        store.withdrawConsent();
    }
}
