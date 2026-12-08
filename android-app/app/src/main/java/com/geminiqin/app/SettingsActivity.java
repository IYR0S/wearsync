package com.geminiqin.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.Toast;

public class SettingsActivity extends Activity {

    private EditText etPhone;
    private EditText etExt;
    private EditText etPauses;
    private RadioButton rbFsk;
    private RadioButton rbVoice;
    private RadioButton rbSrcVoiceCall;
    private RadioButton rbSrcMic;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        etPhone = (EditText) findViewById(R.id.et_yemot_phone);
        etExt = (EditText) findViewById(R.id.et_yemot_ext);
        etPauses = (EditText) findViewById(R.id.et_pauses);
        rbFsk = (RadioButton) findViewById(R.id.rb_mode_fsk);
        rbVoice = (RadioButton) findViewById(R.id.rb_mode_voice);
        rbSrcVoiceCall = (RadioButton) findViewById(R.id.rb_src_voice_call);
        rbSrcMic = (RadioButton) findViewById(R.id.rb_src_mic);

        Button btnSave = (Button) findViewById(R.id.btn_save_settings);
        Button btnClear = (Button) findViewById(R.id.btn_clear_chat);

        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        etPhone.setText(prefs.getString(MainActivity.KEY_PHONE, ""));
        etExt.setText(prefs.getString(MainActivity.KEY_EXT, ""));
        etPauses.setText(String.valueOf(prefs.getInt(MainActivity.KEY_PAUSES, 2)));

        String mode = prefs.getString(MainActivity.KEY_MODE, DtmfCodec.MODE_FSK);
        if (DtmfCodec.MODE_FSK.equals(mode)) {
            rbFsk.setChecked(true);
        } else {
            rbVoice.setChecked(true);
        }

        int src = prefs.getInt(MainActivity.KEY_AUDIO_SOURCE, MediaRecorder.AudioSource.VOICE_CALL);
        if (src == MediaRecorder.AudioSource.MIC) {
            rbSrcMic.setChecked(true);
        } else {
            rbSrcVoiceCall.setChecked(true);
        }

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int pauses = 2;
                try {
                    pauses = Integer.parseInt(etPauses.getText().toString().trim());
                } catch (Exception ignored) {
                }
                pauses = Math.max(1, Math.min(6, pauses));

                getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putString(MainActivity.KEY_PHONE, etPhone.getText().toString().trim())
                        .putString(MainActivity.KEY_EXT, etExt.getText().toString().trim())
                        .putInt(MainActivity.KEY_PAUSES, pauses)
                        .putString(MainActivity.KEY_MODE, rbFsk.isChecked() ? DtmfCodec.MODE_FSK : DtmfCodec.MODE_VOICE)
                        .putInt(MainActivity.KEY_AUDIO_SOURCE,
                                rbSrcMic.isChecked() ? MediaRecorder.AudioSource.MIC : MediaRecorder.AudioSource.VOICE_CALL)
                        .apply();

                Toast.makeText(SettingsActivity.this, "ההגדרות נשמרו", Toast.LENGTH_SHORT).show();
                finish();
            }
        });

        btnClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ChatDbHelper db = new ChatDbHelper(SettingsActivity.this);
                db.clearAll();
                db.close();
                Toast.makeText(SettingsActivity.this, "היסטוריית הצ'אט נמחקה", Toast.LENGTH_SHORT).show();
            }
        });
    }
}
