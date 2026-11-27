package com.mautilus.emcare;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.anysoftkeyboard.ui.settings.MainSettingsActivity;
import com.anysoftkeyboard.ui.settings.setup.SetupSupport;
import com.anysoftkeyboard.ui.settings.setup.SetupWizardActivity;
import com.menny.android.anysoftkeyboard.R;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * EMBoard initial screen: (1) informed consent with link to the privacy policy, (2) EMData
 * device registration with study / doctor / participant reference, (3) display of the key
 * assigned by EMData so an administrator can validate it. Data capture and transmission stay
 * blocked until consent is given (and transmission until registration succeeds).
 */
public class EmdOnboardingActivity extends AppCompatActivity {
    /** When true, "Continue" proceeds to the regular EMBoard/AnySoftKeyboard entry flow. */
    public static final String EXTRA_CONTINUE_TO_APP = "emboard_continue_to_app";

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private EmdDeviceStore mStore;
    private View mConsentGroup;
    private View mRegisterGroup;
    private View mStatusGroup;
    private Button mRegisterButton;
    private TextView mRegisterError;

    public static Intent createIntent(Context context, boolean continueToApp) {
        return new Intent(context, EmdOnboardingActivity.class)
                .putExtra(EXTRA_CONTINUE_TO_APP, continueToApp);
    }

    /** @return true if the caller must not proceed because onboarding was started instead. */
    public static boolean redirectIfIncomplete(android.app.Activity activity) {
        if (new EmdDeviceStore(activity).isOnboardingComplete()) return false;
        activity.startActivity(createIntent(activity, true));
        return true;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.emboard_onboarding_activity);
        mStore = new EmdDeviceStore(this);
        mConsentGroup = findViewById(R.id.emboard_consent_group);
        mRegisterGroup = findViewById(R.id.emboard_register_group);
        mStatusGroup = findViewById(R.id.emboard_status_group);
        mRegisterButton = findViewById(R.id.emboard_register_button);
        mRegisterError = findViewById(R.id.emboard_register_error);

        CheckBox consentBox = findViewById(R.id.emboard_consent_checkbox);
        Button accept = findViewById(R.id.emboard_consent_accept);
        consentBox.setOnCheckedChangeListener((b, checked) -> accept.setEnabled(checked));
        accept.setOnClickListener(v -> {
            if (!consentBox.isChecked()) return;
            long acceptedAt = System.currentTimeMillis();
            mStore.acceptConsent(acceptedAt);
            Context app = getApplicationContext();
            EXECUTOR.execute(() -> PushData.purgeEventsBeforeConsent(app, acceptedAt));
            refresh();
        });
        findViewById(R.id.emboard_consent_policy_link).setOnClickListener(v ->
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(getString(R.string.emboard_privacy_policy_url)))));

        ((EditText) findViewById(R.id.emboard_register_study)).setText(mStore.study());
        ((EditText) findViewById(R.id.emboard_register_doctor)).setText(mStore.doctor());
        ((EditText) findViewById(R.id.emboard_register_participant)).setText(mStore.participantReference());
        mRegisterButton.setOnClickListener(v -> register());

        findViewById(R.id.emboard_status_copy).setOnClickListener(v -> copyKey());
        findViewById(R.id.emboard_status_continue).setOnClickListener(v -> proceed());
        findViewById(R.id.emboard_status_withdraw).setOnClickListener(v -> confirmWithdraw());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @VisibleForTesting
    void refresh() {
        boolean consent = EmdDeviceStore.hasConsent(this);
        boolean registered = mStore.isRegistered();
        mConsentGroup.setVisibility(consent ? View.GONE : View.VISIBLE);
        mRegisterGroup.setVisibility(consent && !registered ? View.VISIBLE : View.GONE);
        mStatusGroup.setVisibility(consent && registered ? View.VISIBLE : View.GONE);
        if (consent && !registered) {
            String emcaKey = mStore.existingKey().isEmpty() ? EmdClient.readEmcaKey(this) : mStore.existingKey();
            TextView emca = findViewById(R.id.emboard_register_emca_key);
            emca.setVisibility(emcaKey.isEmpty() ? View.GONE : View.VISIBLE);
            emca.setText(getString(R.string.emboard_register_emca_key, emcaKey));
            emca.setTag(emcaKey);
            if (!EmdConfig.isConfigured()) {
                showRegisterError(getString(R.string.emboard_register_not_configured));
                mRegisterButton.setEnabled(false);
            }
        }
        if (consent && registered) {
            ((TextView) findViewById(R.id.emboard_status_key)).setText(mStore.subjectKey());
            ((TextView) findViewById(R.id.emboard_status_device_id))
                    .setText(getString(R.string.emboard_status_device_id, mStore.deviceId()));
            ((TextView) findViewById(R.id.emboard_status_state))
                    .setText(getString(R.string.emboard_status_state, statusLabel()));
        }
    }

    private String statusLabel() {
        String status = mStore.status();
        if (EmdDeviceStore.STATUS_BLOCKED.equals(status)) return getString(R.string.emboard_status_blocked);
        if (EmdDeviceStore.STATUS_VALIDATED.equals(status)) return getString(R.string.emboard_status_validated);
        return getString(R.string.emboard_status_pending);
    }

    private void register() {
        String study = EmdConfig.normalizeCode(text(R.id.emboard_register_study));
        String doctor = EmdConfig.normalizeCode(text(R.id.emboard_register_doctor));
        String participant = text(R.id.emboard_register_participant);
        if (study.isEmpty() || doctor.isEmpty() || participant.isEmpty()) {
            showRegisterError(getString(R.string.emboard_register_missing_fields));
            return;
        }
        if (!EmdConfig.isValidCode(study) || !EmdConfig.isValidCode(doctor)) {
            showRegisterError(getString(R.string.emboard_register_invalid_codes));
            return;
        }
        Object tag = findViewById(R.id.emboard_register_emca_key).getTag();
        String emcaKey = tag == null ? "" : tag.toString();
        mStore.saveRegistrationData(study, doctor, participant, emcaKey);
        mRegisterError.setVisibility(View.GONE);
        mRegisterButton.setEnabled(false);
        mRegisterButton.setText(R.string.emboard_register_in_progress);
        EmdDeviceStore store = mStore;
        EXECUTOR.execute(() -> {
            EmdClient.RegistrationResult result = new EmdClient().register(store);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                mRegisterButton.setEnabled(true);
                mRegisterButton.setText(R.string.emboard_register_button);
                if (result.ok) {
                    refresh();
                    // Send anything captured since consent was given.
                    ActionTracker.ForcePush(getApplicationContext());
                } else if (result.httpStatus == EmdClient.HTTP_NOT_AUTHORISED) {
                    showRegisterError(getString(R.string.emboard_register_not_authorised));
                } else if (result.httpStatus == 400) {
                    showRegisterError(getString(R.string.emboard_register_invalid_codes));
                } else {
                    String reason = result.httpStatus > 0 ? "HTTP " + result.httpStatus : result.error;
                    showRegisterError(getString(R.string.emboard_register_failed, reason));
                }
            });
        });
    }

    private String text(int id) {
        return ((EditText) findViewById(id)).getText().toString().trim();
    }

    private void showRegisterError(String message) {
        mRegisterError.setText(message);
        mRegisterError.setVisibility(View.VISIBLE);
    }

    private void copyKey() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("EMBoard key", mStore.subjectKey()));
        Toast.makeText(this, R.string.emboard_status_copied, Toast.LENGTH_SHORT).show();
    }

    private void confirmWithdraw() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.emboard_withdraw_confirm)
                .setPositiveButton(R.string.emboard_withdraw_yes, (d, w) -> withdraw())
                .setNegativeButton(R.string.emboard_withdraw_no, null)
                .show();
    }

    @VisibleForTesting
    void withdraw() {
        mStore.withdrawConsent();
        EventPersistor.clearQueue();
        Context app = getApplicationContext();
        EXECUTOR.execute(() -> PushData.discardLocalEvents(app));
        ((CheckBox) findViewById(R.id.emboard_consent_checkbox)).setChecked(false);
        refresh();
    }

    private void proceed() {
        if (getIntent().getBooleanExtra(EXTRA_CONTINUE_TO_APP, false)) {
            Class<?> next = SetupSupport.isThisKeyboardEnabled(getApplication())
                    ? MainSettingsActivity.class : SetupWizardActivity.class;
            startActivity(new Intent(this, next));
        }
        finish();
    }
}
