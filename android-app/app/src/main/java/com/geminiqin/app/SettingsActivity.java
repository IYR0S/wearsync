package com.geminiqin.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Hebrew Gemini Settings screen v2.0:
 *   - Hydrogen Light / Dark theme
 *   - Wi-Fi Stealth Mode (hides dialer & mutes line audio — ON by default)
 *   - Default extension 1,1 on 0772224568, 24s ad delay (auto-skipped for 14m)
 *   - Gemini 4 Hydrogen Thinking Level (LOW / MEDIUM / HIGH)
 */
public final class SettingsActivity extends Activity {

    private static final int[] THINKING_VALUES = new int[]{
            AppPrefs.THINKING_LOW,
            AppPrefs.THINKING_MEDIUM,
            AppPrefs.THINKING_HIGH
    };

    private static final char[] MODE_VALUES = new char[]{
            DtmfCodec.MODE_DTMF_TEXT,
            DtmfCodec.MODE_FSK,
            DtmfCodec.MODE_VOICE
    };

    private static final int[] AUDIO_SOURCE_VALUES = new int[]{
            MediaRecorder.AudioSource.VOICE_CALL,
            MediaRecorder.AudioSource.VOICE_DOWNLINK,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC
    };

    private AppPrefs prefs;
    private ChatDbHelper dbHelper;

    private View rootSettings;
    private View settingsDivider;
    private TextView headerTitle;
    private TextView btnBack;
    private TextView txtDialPreview;
    private Spinner spinnerTheme;
    private Spinner spinnerStealth;
    private EditText editPhone;
    private EditText editExtension;
    private EditText editPauses;
    private Spinner spinnerThinking;
    private Spinner spinnerMode;
    private Spinner spinnerAudioSource;
    private Button btnSave;
    private Button btnClearChat;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        prefs = new AppPrefs(this);
        dbHelper = new ChatDbHelper(this);

        rootSettings = findViewById(R.id.root_settings);
        settingsDivider = findViewById(R.id.settings_divider);
        headerTitle = (TextView) findViewById(R.id.settings_header_title);
        btnBack = (TextView) findViewById(R.id.btn_back);
        txtDialPreview = (TextView) findViewById(R.id.txt_dial_preview);
        spinnerTheme = (Spinner) findViewById(R.id.spinner_theme);
        spinnerStealth = (Spinner) findViewById(R.id.spinner_stealth);
        editPhone = (EditText) findViewById(R.id.edit_phone);
        editExtension = (EditText) findViewById(R.id.edit_extension);
        editPauses = (EditText) findViewById(R.id.edit_pauses);
        spinnerThinking = (Spinner) findViewById(R.id.spinner_thinking);
        spinnerMode = (Spinner) findViewById(R.id.spinner_mode);
        spinnerAudioSource = (Spinner) findViewById(R.id.spinner_audio_source);
        btnSave = (Button) findViewById(R.id.btn_save);
        btnClearChat = (Button) findViewById(R.id.btn_clear_chat);

        setupSpinners();
        loadValues();
        applyTheme(prefs.isDarkMode());
        updateDialPreview();

        spinnerTheme.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                applyTheme(position == 1);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveValues();
            }
        });

        btnClearChat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearChat();
            }
        });
    }

    private void applyTheme(boolean dark) {
        ThemeHelper t = ThemeHelper.of(dark);
        rootSettings.setBackgroundColor(t.bg);
        settingsDivider.setBackgroundColor(t.divider);
        headerTitle.setTextColor(t.textPrimary);

        btnBack.setBackground(t.makeFocusablePill(this, t.surface, t.surfacePressed, t.divider, 11f));
        btnBack.setTextColor(t.textPrimary);

        txtDialPreview.setBackground(t.makePillBg(this, t.accentSoft, 0, 10f));
        txtDialPreview.setTextColor(t.accent);

        int[] labelIds = new int[]{
                R.id.lbl_theme, R.id.lbl_stealth, R.id.lbl_phone, R.id.lbl_ext,
                R.id.lbl_pauses, R.id.lbl_thinking, R.id.lbl_mode, R.id.lbl_audio
        };
        for (int id : labelIds) {
            ((TextView) findViewById(id)).setTextColor(t.textSecondary);
        }

        EditText[] inputs = new EditText[]{editPhone, editExtension, editPauses};
        for (EditText et : inputs) {
            et.setBackground(t.makeFocusablePill(this, t.surface, t.surface, t.divider, 10f));
            et.setTextColor(t.textPrimary);
        }

        Spinner[] spinners = new Spinner[]{spinnerTheme, spinnerStealth, spinnerThinking, spinnerMode, spinnerAudioSource};
        for (Spinner sp : spinners) {
            sp.setBackground(t.makeFocusablePill(this, t.surface, t.surfacePressed, t.divider, 10f));
        }

        btnSave.setBackground(t.makeFocusablePill(this, t.accent, t.accent, 0, 14f));
        btnSave.setTextColor(t.sendIconFg);
        btnClearChat.setBackground(t.makeFocusablePill(this, t.surface, t.surfacePressed, t.recordRed, 14f));
        btnClearChat.setTextColor(t.recordRed);
    }

    private void setupSpinners() {
        String[] themeLabels = new String[]{
                getString(R.string.theme_opt_light),
                getString(R.string.theme_opt_dark)
        };
        ArrayAdapter<String> themeAdapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_item, themeLabels);
        themeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerTheme.setAdapter(themeAdapter);

        String[] stealthLabels = new String[]{
                getString(R.string.stealth_opt_on),
                getString(R.string.stealth_opt_off)
        };
        ArrayAdapter<String> stealthAdapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_item, stealthLabels);
        stealthAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerStealth.setAdapter(stealthAdapter);

        String[] thinkingLabels = new String[]{
                getString(R.string.think_opt_low),
                getString(R.string.think_opt_medium),
                getString(R.string.think_opt_high)
        };
        ArrayAdapter<String> thinkingAdapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_item, thinkingLabels);
        thinkingAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerThinking.setAdapter(thinkingAdapter);

        String[] modeLabels = new String[]{
                getString(R.string.mode_opt_dtmf),
                getString(R.string.mode_opt_fsk),
                getString(R.string.mode_opt_voice)
        };
        ArrayAdapter<String> modeAdapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_item, modeLabels);
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerMode.setAdapter(modeAdapter);

        String[] audioLabels = new String[]{
                getString(R.string.audio_src_voice_call),
                getString(R.string.audio_src_downlink),
                getString(R.string.audio_src_comm),
                getString(R.string.audio_src_mic)
        };
        ArrayAdapter<String> audioAdapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_item, audioLabels);
        audioAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerAudioSource.setAdapter(audioAdapter);
    }

    private void loadValues() {
        spinnerTheme.setSelection(prefs.isDarkMode() ? 1 : 0);
        spinnerStealth.setSelection(prefs.isStealthMode() ? 0 : 1);
        editPhone.setText(prefs.getPhone());
        editExtension.setText(prefs.getExtensionPath());
        editPauses.setText(String.valueOf(prefs.getAdDelaySeconds()));

        int currentThinking = prefs.getThinkingLevel();
        for (int i = 0; i < THINKING_VALUES.length; i++) {
            if (THINKING_VALUES[i] == currentThinking) {
                spinnerThinking.setSelection(i);
                break;
            }
        }

        char currentMode = prefs.getReplyMode();
        if (DtmfCodec.isDtmfTextMode(currentMode)) {
            currentMode = DtmfCodec.MODE_DTMF_TEXT;
        }
        for (int i = 0; i < MODE_VALUES.length; i++) {
            if (MODE_VALUES[i] == currentMode) {
                spinnerMode.setSelection(i);
                break;
            }
        }

        int currentSource = prefs.getAudioSource();
        for (int i = 0; i < AUDIO_SOURCE_VALUES.length; i++) {
            if (AUDIO_SOURCE_VALUES[i] == currentSource) {
                spinnerAudioSource.setSelection(i);
                break;
            }
        }
    }

    private void updateDialPreview() {
        txtDialPreview.setText(getString(
                R.string.settings_dial_preview_fmt,
                prefs.getPhone(),
                prefs.getExtensionPath(),
                prefs.getAdDelaySeconds()));
    }

    private void saveValues() {
        String phone = editPhone.getText().toString().trim();
        String ext = editExtension.getText().toString().trim();
        int adDelaySec = AppPrefs.DEFAULT_AD_DELAY_SEC;
        try {
            adDelaySec = Integer.parseInt(editPauses.getText().toString().trim());
        } catch (NumberFormatException ignored) {
        }
        int thinkIdx = Math.max(0, Math.min(THINKING_VALUES.length - 1, spinnerThinking.getSelectedItemPosition()));
        int modeIdx = Math.max(0, Math.min(MODE_VALUES.length - 1, spinnerMode.getSelectedItemPosition()));
        int srcIdx = Math.max(0, Math.min(AUDIO_SOURCE_VALUES.length - 1, spinnerAudioSource.getSelectedItemPosition()));
        boolean darkMode = (spinnerTheme.getSelectedItemPosition() == 1);
        boolean stealthMode = (spinnerStealth.getSelectedItemPosition() == 0);

        prefs.saveAll(
                phone,
                ext,
                adDelaySec,
                MODE_VALUES[modeIdx],
                THINKING_VALUES[thinkIdx],
                AUDIO_SOURCE_VALUES[srcIdx],
                darkMode,
                stealthMode);
        prefs.clearAdCache();
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
        finish();
    }

    private void confirmClearChat() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_clear_confirm_title)
                .setMessage(R.string.settings_clear_confirm_msg)
                .setPositiveButton(R.string.dialog_yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dbHelper.clearAllMessages();
                        prefs.requestServerReset();
                        Toast.makeText(SettingsActivity.this, R.string.settings_cleared, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }
}
