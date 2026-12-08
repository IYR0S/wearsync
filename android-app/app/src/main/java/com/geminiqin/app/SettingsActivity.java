package com.geminiqin.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Toast;

/**
 * Hebrew dark Gemini settings screen with pre-configured editable defaults:
 *   - Phone: 0772224568
 *   - Extension path: 1,1
 *   - Initial pauses: 2
 *   - Reply mode: DTMF_TEXT (Mode '3')
 *   - Audio source: VOICE_CALL
 */
public final class SettingsActivity extends Activity {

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

    private EditText editPhone;
    private EditText editExtension;
    private EditText editPauses;
    private Spinner spinnerMode;
    private Spinner spinnerAudioSource;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        prefs = new AppPrefs(this);
        dbHelper = new ChatDbHelper(this);

        editPhone = (EditText) findViewById(R.id.edit_phone);
        editExtension = (EditText) findViewById(R.id.edit_extension);
        editPauses = (EditText) findViewById(R.id.edit_pauses);
        spinnerMode = (Spinner) findViewById(R.id.spinner_mode);
        spinnerAudioSource = (Spinner) findViewById(R.id.spinner_audio_source);

        setupSpinners();
        loadValues();

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        findViewById(R.id.btn_save).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveValues();
            }
        });

        findViewById(R.id.btn_clear_chat).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearChat();
            }
        });
    }

    private void setupSpinners() {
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
        editPhone.setText(prefs.getPhone());
        editExtension.setText(prefs.getExtensionPath());
        editPauses.setText(String.valueOf(prefs.getInitialPauses()));

        char currentMode = prefs.getReplyMode();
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

    private void saveValues() {
        String phone = editPhone.getText().toString().trim();
        String ext = editExtension.getText().toString().trim();
        int pauses = AppPrefs.DEFAULT_INITIAL_PAUSES;
        try {
            pauses = Integer.parseInt(editPauses.getText().toString().trim());
        } catch (NumberFormatException ignored) {
        }
        int modeIdx = Math.max(0, Math.min(MODE_VALUES.length - 1, spinnerMode.getSelectedItemPosition()));
        int srcIdx = Math.max(0, Math.min(AUDIO_SOURCE_VALUES.length - 1, spinnerAudioSource.getSelectedItemPosition()));

        prefs.saveAll(phone, ext, pauses, MODE_VALUES[modeIdx], AUDIO_SOURCE_VALUES[srcIdx]);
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
                        Toast.makeText(SettingsActivity.this, R.string.settings_cleared, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }
}
