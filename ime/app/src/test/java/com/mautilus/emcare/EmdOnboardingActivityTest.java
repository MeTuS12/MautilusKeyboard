package com.mautilus.emcare;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.view.View;
import android.widget.CheckBox;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import com.anysoftkeyboard.AnySoftKeyboardRobolectricTestRunner;
import com.menny.android.anysoftkeyboard.R;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/** Onboarding UI: consent gate, registration form and display of the assigned key. */
@RunWith(AnySoftKeyboardRobolectricTestRunner.class)
public class EmdOnboardingActivityTest {
    private Context context;

    @Before public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        EmdTestSupport.reset(context);
    }

    @Test public void withoutConsentOnlyConsentStepIsShownAndCaptureIsBlocked() throws Exception {
        try (ActivityController<EmdOnboardingActivity> c =
                     Robolectric.buildActivity(EmdOnboardingActivity.class).setup()) {
            EmdOnboardingActivity a = c.get();
            assertEquals(View.VISIBLE, a.findViewById(R.id.emboard_consent_group).getVisibility());
            assertEquals(View.GONE, a.findViewById(R.id.emboard_register_group).getVisibility());
            assertFalse(a.findViewById(R.id.emboard_consent_accept).isEnabled());
        }
        assertFalse(EmdDeviceStore.hasConsent(context));
        DatabaseConnection.getDatabase(context).delete("em_action", null, null);
        EventPersistor.log(context, 16, 1L, 1, 0);
        Thread.sleep(300);
        assertEquals(0, rows());
    }

    @Test public void acceptingConsentShowsRegistrationForm() {
        try (ActivityController<EmdOnboardingActivity> c =
                     Robolectric.buildActivity(EmdOnboardingActivity.class).setup()) {
            EmdOnboardingActivity a = c.get();
            ((CheckBox) a.findViewById(R.id.emboard_consent_checkbox)).setChecked(true);
            assertTrue(a.findViewById(R.id.emboard_consent_accept).isEnabled());
            a.findViewById(R.id.emboard_consent_accept).performClick();
            ShadowLooper.idleMainLooper();
            assertTrue(EmdDeviceStore.hasConsent(context));
            assertEquals(View.GONE, a.findViewById(R.id.emboard_consent_group).getVisibility());
            assertEquals(View.VISIBLE, a.findViewById(R.id.emboard_register_group).getVisibility());
        }
    }

    @Test public void missingInitialDataIsReportedWithoutNetwork() {
        EmdTestSupport.grantConsent(context);
        try (ActivityController<EmdOnboardingActivity> c =
                     Robolectric.buildActivity(EmdOnboardingActivity.class).setup()) {
            EmdOnboardingActivity a = c.get();
            a.findViewById(R.id.emboard_register_button).performClick();
            TextView error = a.findViewById(R.id.emboard_register_error);
            assertEquals(View.VISIBLE, error.getVisibility());
            assertEquals(a.getString(R.string.emboard_register_missing_fields), error.getText().toString());
            assertFalse(new EmdDeviceStore(context).isRegistered());
        }
    }

    @Test public void invalidStudyOrDoctorCodeIsReportedWithoutNetwork() {
        EmdTestSupport.grantConsent(context);
        try (ActivityController<EmdOnboardingActivity> c =
                     Robolectric.buildActivity(EmdOnboardingActivity.class).setup()) {
            EmdOnboardingActivity a = c.get();
            ((android.widget.EditText) a.findViewById(R.id.emboard_register_study)).setText("ST-0001");
            ((android.widget.EditText) a.findViewById(R.id.emboard_register_doctor)).setText("Dr. Test");
            ((android.widget.EditText) a.findViewById(R.id.emboard_register_participant)).setText("P-1");
            a.findViewById(R.id.emboard_register_button).performClick();
            TextView error = a.findViewById(R.id.emboard_register_error);
            assertEquals(View.VISIBLE, error.getVisibility());
            assertEquals(a.getString(R.string.emboard_register_invalid_codes), error.getText().toString());
            assertFalse(new EmdDeviceStore(context).isRegistered());
            assertFalse(new EmdDeviceStore(context).hasRegistrationData());
        }
    }

    @Test public void registeredDeviceShowsAssignedKeyForAdminValidation() throws Exception {
        EmdTestSupport.completeOnboarding(context);
        try (ActivityController<EmdOnboardingActivity> c =
                     Robolectric.buildActivity(EmdOnboardingActivity.class).setup()) {
            EmdOnboardingActivity a = c.get();
            assertEquals(View.VISIBLE, a.findViewById(R.id.emboard_status_group).getVisibility());
            assertEquals("KEY-ABC", ((TextView) a.findViewById(R.id.emboard_status_key)).getText().toString());
            assertTrue(((TextView) a.findViewById(R.id.emboard_status_device_id)).getText().toString().contains("dev-123"));
        }
    }

    @Test public void withdrawingConsentReturnsToConsentStepAndClearsCredentials() throws Exception {
        EmdTestSupport.completeOnboarding(context);
        try (ActivityController<EmdOnboardingActivity> c =
                     Robolectric.buildActivity(EmdOnboardingActivity.class).setup()) {
            EmdOnboardingActivity a = c.get();
            a.withdraw();
            assertEquals(View.VISIBLE, a.findViewById(R.id.emboard_consent_group).getVisibility());
            assertFalse(EmdDeviceStore.hasConsent(context));
            assertFalse(new EmdDeviceStore(context).isRegistered());
        }
    }

    @Test public void redirectIfIncompleteOnlyWhenOnboardingPending() throws Exception {
        try (ActivityController<EmdOnboardingActivity> c =
                     Robolectric.buildActivity(EmdOnboardingActivity.class).setup()) {
            assertTrue(EmdOnboardingActivity.redirectIfIncomplete(c.get()));
            EmdTestSupport.completeOnboarding(context);
            assertFalse(EmdOnboardingActivity.redirectIfIncomplete(c.get()));
        }
    }

    private int rows() {
        try (Cursor cur = DatabaseConnection.getDatabase(context).rawQuery("SELECT COUNT(*) FROM em_action", null)) {
            cur.moveToFirst();
            return cur.getInt(0);
        }
    }
}
