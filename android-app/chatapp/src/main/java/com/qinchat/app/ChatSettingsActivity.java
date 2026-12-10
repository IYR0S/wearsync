package com.qinchat.app;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/**
 * QinChat (WhatsApp FSK) Settings Activity.
 * Includes 1-tap identity presets for 055-6736912 vs 050-4118442, live Israeli direct-to-voicemail
 * calculation (151556736912 / 151504118442 / *151), and transport mode configuration.
 */
public final class ChatSettingsActivity extends Activity {

    private static final int[] POLL_VALUES = new int[]{0, 5, 15, 30};
    private static final String[] POLL_LABELS = new String[]{
            "ידני / MWI בלבד",
            "כל 5 דקות",
            "כל 15 דקות",
            "כל 30 דקות"
    };

    private ChatPrefs prefs;

    private ScrollView scrollView;
    private LinearLayout container;
    private TextView txtHeader;
    private Button btnPresetMe;
    private Button btnPresetFriend;
    private EditText editMyPhone;
    private TextView txtVmCalcSummary;
    private RadioButton rbYemotSilent;
    private RadioButton rbVoicemailFsk;
    private CheckBox chkMwiAuto;
    private CheckBox chkStealth;
    private CheckBox chkDarkMode;
    private Spinner spnPoll;
    private EditText editYemotPhone;
    private EditText editYemotExt;
    private EditText editAdSec;
    private EditText editVmSec;
    private Button btnSave;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_chat_settings);

        prefs = new ChatPrefs(this);

        scrollView = (ScrollView) findViewById(R.id.settings_scroll);
        container = (LinearLayout) findViewById(R.id.settings_container);
        txtHeader = (TextView) findViewById(R.id.txt_settings_header);
        btnPresetMe = (Button) findViewById(R.id.btn_preset_me);
        btnPresetFriend = (Button) findViewById(R.id.btn_preset_friend);
        editMyPhone = (EditText) findViewById(R.id.edit_my_phone);
        txtVmCalcSummary = (TextView) findViewById(R.id.txt_vm_calc_summary);
        rbYemotSilent = (RadioButton) findViewById(R.id.rb_yemot_silent);
        rbVoicemailFsk = (RadioButton) findViewById(R.id.rb_voicemail_fsk);
        chkMwiAuto = (CheckBox) findViewById(R.id.chk_mwi_auto);
        chkStealth = (CheckBox) findViewById(R.id.chk_stealth);
        chkDarkMode = (CheckBox) findViewById(R.id.chk_dark_mode);
        spnPoll = (Spinner) findViewById(R.id.spn_poll_interval);
        editYemotPhone = (EditText) findViewById(R.id.edit_yemot_phone);
        editYemotExt = (EditText) findViewById(R.id.edit_yemot_ext);
        editAdSec = (EditText) findViewById(R.id.edit_ad_sec);
        editVmSec = (EditText) findViewById(R.id.edit_vm_sec);
        btnSave = (Button) findViewById(R.id.btn_save_chat_settings);

        ArrayAdapter<String> pollAdapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_item, POLL_LABELS);
        pollAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spnPoll.setAdapter(pollAdapter);

        editMyPhone.setText(prefs.getMyPhone());
        if (prefs.getTransportMode() == ChatPrefs.TRANSPORT_VOICEMAIL_FSK) {
            rbVoicemailFsk.setChecked(true);
        } else {
            rbYemotSilent.setChecked(true);
        }
        chkMwiAuto.setChecked(prefs.isMwiAutoFetchEnabled());
        chkStealth.setChecked(prefs.isStealthMode());
        chkDarkMode.setChecked(prefs.isDarkMode());

        int pollMins = prefs.getPollMinutes();
        int pollIdx = 0;
        for (int i = 0; i < POLL_VALUES.length; i++) {
            if (POLL_VALUES[i] == pollMins) {
                pollIdx = i;
                break;
            }
        }
        spnPoll.setSelection(pollIdx);

        editYemotPhone.setText(prefs.getYemotPhone());
        editYemotExt.setText(prefs.getYemotExt());
        editAdSec.setText(String.valueOf(prefs.getAdDelaySec()));
        editVmSec.setText(String.valueOf(prefs.getVoicemailGreetingSec()));

        btnPresetMe.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editMyPhone.setText(VoicemailCalc.MY_DEFAULT_PHONE);
            }
        });

        btnPresetFriend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editMyPhone.setText(VoicemailCalc.FRIEND_DEFAULT_PHONE);
            }
        });

        editMyPhone.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                refreshVoicemailSummary();
            }
        });

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveAndClose();
            }
        });

        applyTheme();
        refreshVoicemailSummary();
    }

    private void applyTheme() {
        WaTheme t = WaTheme.of(prefs.isDarkMode());
        scrollView.setBackgroundColor(t.listBg);
        container.setBackgroundColor(t.listBg);
        txtHeader.setTextColor(t.dark ? t.accentGreen : t.headerBg);

        int[] labelIds = new int[]{
                R.id.lbl_identity, R.id.lbl_my_phone, R.id.lbl_transport,
                R.id.lbl_poll, R.id.lbl_yemot_phone, R.id.lbl_yemot_ext,
                R.id.lbl_ad_sec, R.id.lbl_vm_sec
        };
        for (int id : labelIds) {
            TextView tv = (TextView) findViewById(id);
            if (tv != null) tv.setTextColor(t.textSecondary);
        }

        rbYemotSilent.setTextColor(t.textPrimary);
        rbVoicemailFsk.setTextColor(t.textPrimary);
        chkMwiAuto.setTextColor(t.textPrimary);
        chkStealth.setTextColor(t.textPrimary);
        chkDarkMode.setTextColor(t.textPrimary);

        EditText[] edits = new EditText[]{editMyPhone, editYemotPhone, editYemotExt, editAdSec, editVmSec};
        for (EditText ed : edits) {
            ed.setTextColor(t.textPrimary);
            ed.setBackground(t.makeFocusablePill(this, t.inputPillBg, t.divider, 8f));
            int p = WaTheme.dp(this, 6);
            ed.setPadding(p, p, p, p);
        }

        txtVmCalcSummary.setTextColor(t.textPrimary);
        txtVmCalcSummary.setBackground(t.makePill(this, t.statusBannerBg, t.divider, 8f));

        btnPresetMe.setTextColor(0xFFFFFFFF);
        btnPresetMe.setBackground(t.makeFocusablePill(this, t.headerBg, 0, 8f));
        btnPresetFriend.setTextColor(0xFFFFFFFF);
        btnPresetFriend.setBackground(t.makeFocusablePill(this, t.avatarBg, 0, 8f));
        btnSave.setTextColor(0xFFFFFFFF);
        btnSave.setBackground(t.makeFocusablePill(this, t.accentGreen, 0, 10f));
    }

    private void refreshVoicemailSummary() {
        String myNum = VoicemailCalc.normalizePhone(editMyPhone.getText().toString());
        if (myNum.isEmpty()) myNum = VoicemailCalc.MY_DEFAULT_PHONE;
        String peerNum = VoicemailCalc.FRIEND_DEFAULT_PHONE.equals(myNum)
                ? VoicemailCalc.MY_DEFAULT_PHONE
                : VoicemailCalc.FRIEND_DEFAULT_PHONE;

        String myVm = VoicemailCalc.computeDirectVoicemailNumber(myNum);
        String mySelf = VoicemailCalc.computeSelfVoicemailNumber(myNum);
        String myCarrier = VoicemailCalc.detectCarrierHebrew(myNum);
        String peerVm = VoicemailCalc.computeDirectVoicemailNumber(peerNum);
        String peerCarrier = VoicemailCalc.detectCarrierHebrew(peerNum);

        String summary = "תא קולי שלי (" + myCarrier + "):\n"
                + "• כניסה ישירה: " + myVm + " | משיכה: " + mySelf + "\n"
                + "תא קולי חבר (" + VoicemailCalc.formatDisplayPhone(peerNum) + " — " + peerCarrier + "):\n"
                + "• כניסה ישירה: " + peerVm;
        txtVmCalcSummary.setText(summary);
    }

    private void saveAndClose() {
        int transport = rbVoicemailFsk.isChecked()
                ? ChatPrefs.TRANSPORT_VOICEMAIL_FSK
                : ChatPrefs.TRANSPORT_YEMOT_SILENT;
        int adSec = parseIntSafe(editAdSec.getText().toString(), ChatPrefs.DEFAULT_AD_DELAY_SEC);
        int vmSec = parseIntSafe(editVmSec.getText().toString(), ChatPrefs.DEFAULT_VM_GREETING_SEC);
        int pollPos = spnPoll.getSelectedItemPosition();
        int pollMins = (pollPos >= 0 && pollPos < POLL_VALUES.length) ? POLL_VALUES[pollPos] : 0;

        prefs.saveAll(
                editMyPhone.getText().toString(),
                transport,
                editYemotPhone.getText().toString(),
                editYemotExt.getText().toString(),
                adSec,
                vmSec,
                chkMwiAuto.isChecked(),
                pollMins,
                chkStealth.isChecked(),
                chkDarkMode.isChecked());

        ChatDatabase.getInstance(this).ensureDefaultContact(prefs.getMyPhone());
        VoicemailMonitorService.ensureRunning(this);
        Toast.makeText(this, "ההגדרות נשמרו", Toast.LENGTH_SHORT).show();
        finish();
    }

    private static int parseIntSafe(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
