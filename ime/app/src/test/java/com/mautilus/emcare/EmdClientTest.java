package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import com.anysoftkeyboard.AnySoftKeyboardRobolectricTestRunner;
import com.mautilus.emcare.EmdClient.PushOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** EMD v1.0.r1 device API contract, using a fake HTTP client. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class EmdClientTest {
    private static final String BASE = "https://emd.test";

    private static final class FakeHttp implements HttpClient {
        final List<String> urls = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        Response next = new Response(200, "{}");
        Exception failure;

        @Override public Response postJson(String url, Map<String, String> h, String body) throws Exception {
            urls.add(url);
            headers.add(h);
            bodies.add(body);
            if (failure != null) throw failure;
            return next;
        }
    }

    private Context context;
    private FakeHttp http;
    private EmdClient client;

    @Before public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        EmdTestSupport.grantConsent(context);
        http = new FakeHttp();
        client = new EmdClient(http, BASE);
    }

    // ---- registration (happy path) ----

    @Test public void registerSendsInitialDataAndStoresCredentials() throws Exception {
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.saveRegistrationData("STUDY-1", "Dr. Who", "P-007", "EMCA-KEY-1");
        http.next = new HttpClient.Response(201,
                "{\"device_id\":\"d1\",\"device_token\":\"t1\",\"key\":\"SRV-KEY\",\"status\":\"pending\"}");

        assertTrue(client.register(store).ok);

        assertEquals(BASE + "/api/v1/register-device", http.urls.get(0));
        JSONObject body = new JSONObject(http.bodies.get(0));
        assertEquals("STUDY-1", body.getString("study"));
        assertEquals("Dr. Who", body.getString("doctor"));
        assertEquals("P-007", body.getString("participant_reference"));
        assertEquals("EMCA-KEY-1", body.getString("existing_key"));
        JSONObject device = body.getJSONObject("device");
        assertEquals("EMBoard", device.getString("app"));
        assertEquals(EmdConfig.CONSENT_VERSION, device.getString("consent_version"));
        assertFalse(http.headers.get(0).containsKey("Authorization"));

        assertTrue(store.isRegistered());
        assertEquals("d1", store.deviceId());
        assertEquals("t1", store.token());
        assertEquals("SRV-KEY", store.subjectKey());
        assertEquals("pending", store.status());
        // token is never stored in clear text
        String raw = context.getSharedPreferences(EmdDeviceStore.PREFS, Context.MODE_PRIVATE)
                .getString(EmdDeviceStore.K_TOKEN, "");
        assertNotEquals("t1", raw);
    }

    @Test public void registerOmitsExistingKeyWhenNoEmcaKey() throws Exception {
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.saveRegistrationData("S", "D", "P", "");
        http.next = new HttpClient.Response(201, "{\"device_id\":\"d\",\"device_token\":\"t\",\"key\":\"k\",\"status\":\"pending\"}");
        assertTrue(client.register(store).ok);
        assertFalse(new JSONObject(http.bodies.get(0)).has("existing_key"));
    }

    // ---- registration (error cases) ----

    @Test public void registerRequiresAllInitialData() {
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.saveRegistrationData("S", "", "P", "");
        assertFalse(client.register(store).ok);
        assertTrue(http.urls.isEmpty());
    }

    @Test public void registerFailsClosedWithoutEndpoint() {
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.saveRegistrationData("S", "D", "P", "");
        assertFalse(new EmdClient(http, "").register(store).ok);
        assertTrue(http.urls.isEmpty());
    }

    @Test public void registerHttpErrorKeepsDeviceUnregistered() {
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.saveRegistrationData("S", "D", "P", "");
        http.next = new HttpClient.Response(503, "");
        EmdClient.RegistrationResult r = client.register(store);
        assertFalse(r.ok);
        assertEquals(503, r.httpStatus);
        assertFalse(store.isRegistered());
    }

    @Test public void registerRejectsIncompleteResponse() {
        EmdDeviceStore store = new EmdDeviceStore(context);
        store.saveRegistrationData("S", "D", "P", "");
        http.next = new HttpClient.Response(201, "{\"device_id\":\"d\"}");
        assertFalse(client.register(store).ok);
        assertFalse(store.isRegistered());
    }

    // ---- push ----

    @Test public void pushUsesDeviceCredentialsAndJsonWithoutKey() throws Exception {
        EmdDeviceStore store = EmdTestSupport.completeOnboarding(context);
        http.next = new HttpClient.Response(200, "{\"status\":\"OK\",\"stored\":1,\"device_id\":\"dev-123\",\"key\":\"KEY-ABC\"}");
        JSONArray events = new JSONArray().put(new JSONObject().put("em_type", 16).put("em_time", 1L));

        assertEquals(PushOutcome.ACCEPTED, client.push(store, events));

        assertEquals(BASE + "/api/v1/push", http.urls.get(0));
        assertEquals("dev-123", http.headers.get(0).get("X-Device-ID"));
        assertEquals("Bearer tok-secret", http.headers.get(0).get("Authorization"));
        JSONObject body = new JSONObject(http.bodies.get(0));
        assertFalse(body.has("key"));
        assertEquals(1, body.getJSONArray("data").length());
    }

    @Test public void pushUpdatesDisplayedKeyAfterAdminReconciliation() throws Exception {
        EmdDeviceStore store = EmdTestSupport.completeOnboarding(context);
        http.next = new HttpClient.Response(200, "{\"status\":\"OK\",\"key\":\"VALIDATED-KEY\"}");
        client.push(store, new JSONArray().put(new JSONObject().put("em_time", 1L)));
        assertEquals("VALIDATED-KEY", store.subjectKey());
    }

    @Test public void pushWithoutCredentialsIsUnauthorizedAndSendsNothing() {
        EmdDeviceStore store = new EmdDeviceStore(context);
        assertEquals(PushOutcome.UNAUTHORIZED, client.push(store, new JSONArray()));
        assertTrue(http.urls.isEmpty());
    }

    @Test public void networkFailureIsRetry() throws Exception {
        EmdDeviceStore store = EmdTestSupport.completeOnboarding(context);
        http.failure = new java.net.SocketTimeoutException("timeout");
        assertEquals(PushOutcome.RETRY, client.push(store, new JSONArray()));
    }

    @Test public void classifiesEmdResponses() {
        assertEquals(PushOutcome.ACCEPTED, EmdClient.classify(new HttpClient.Response(200, "{\"status\":\"OK\"}")));
        assertEquals(PushOutcome.RETRY, EmdClient.classify(new HttpClient.Response(200, "{\"status\":\"KO\"}")));
        assertEquals(PushOutcome.RETRY, EmdClient.classify(new HttpClient.Response(200, "not json")));
        assertEquals(PushOutcome.REJECTED, EmdClient.classify(new HttpClient.Response(400, "")));
        assertEquals(PushOutcome.UNAUTHORIZED, EmdClient.classify(new HttpClient.Response(401, "")));
        assertEquals(PushOutcome.BLOCKED, EmdClient.classify(new HttpClient.Response(403, "")));
        assertEquals(PushOutcome.TOO_LARGE, EmdClient.classify(new HttpClient.Response(413, "")));
        assertEquals(PushOutcome.RETRY, EmdClient.classify(new HttpClient.Response(429, "")));
        assertEquals(PushOutcome.RETRY, EmdClient.classify(new HttpClient.Response(500, "")));
        assertEquals(PushOutcome.RETRY, EmdClient.classify(new HttpClient.Response(503, "")));
    }

    @Test public void endpointMustBeHttps() {
        assertEquals("https://a.b", EmdConfig.normalize(" https://a.b/ "));
        assertEquals("", EmdConfig.normalize("http://a.b"));
        assertEquals("", EmdConfig.normalize(null));
    }
}
