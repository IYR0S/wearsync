package com.geminiqin.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Main Gemini Mobile dark UI activity adapted for Xiaomi Qin 1s+ (240x320 QVGA)
 * with full physical D-Pad/keypad support and direct voice-record button.
 */
public final class MainActivity extends Activity implements CallSessionManager.Callback {

    private AppPrefs prefs;
    private ChatDbHelper dbHelper;
    private CallSessionManager callSessionManager;
    private ChatAdapter chatAdapter;

    private GeminiSparkleView headerSparkle;
    private GeminiSparkleView welcomeSparkle;
    private GeminiSparkleView statusSparkle;
    private TextView btnModeBadge;
    private IconButtonView btnSettings;
    private View emptyStateContainer;
    private ListView chatList;
    private View statusBanner;
    private TextView txtStatus;
    private EditText inputMessage;
    private IconButtonView btnRecord;
    private IconButtonView btnSend;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = new AppPrefs(this);
        dbHelper = new ChatDbHelper(this);
        callSessionManager = new CallSessionManager(this, this);
        chatAdapter = new ChatAdapter(this);

        bindViews();
        setupListeners();
        updateModeBadge();
        refreshMessages();
    }

    private void bindViews() {
        headerSparkle = (GeminiSparkleView) findViewById(R.id.header_sparkle);
        welcomeSparkle = (GeminiSparkleView) findViewById(R.id.welcome_sparkle);
        statusSparkle = (GeminiSparkleView) findViewById(R.id.status_sparkle);
        btnModeBadge = (TextView) findViewById(R.id.btn_mode_badge);
        btnSettings = (IconButtonView) findViewById(R.id.btn_settings);
        emptyStateContainer = findViewById(R.id.empty_state_container);
        chatList = (ListView) findViewById(R.id.chat_list);
        statusBanner = findViewById(R.id.status_banner);
        txtStatus = (TextView) findViewById(R.id.txt_status);
        inputMessage = (EditText) findViewById(R.id.input_message);
        btnRecord = (IconButtonView) findViewById(R.id.btn_record);
        btnSend = (IconButtonView) findViewById(R.id.btn_send);

        btnSettings.setIconType(IconButtonView.ICON_SETTINGS);
        btnRecord.setIconType(IconButtonView.ICON_MIC);
        btnSend.setIconType(IconButtonView.ICON_SEND);

        chatList.setAdapter(chatAdapter);
    }

    private void setupListeners() {
        btnModeBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleReplyMode();
            }
        });

        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });

        View.OnClickListener chipClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (v instanceof TextView) {
                    String prompt = ((TextView) v).getText().toString().trim();
                    if (!prompt.isEmpty()) {
                        inputMessage.setText(prompt);
                        sendPrompt(prompt, prefs.getReplyMode());
                    }
                }
            }
        };
        findViewById(R.id.chip_1).setOnClickListener(chipClick);
        findViewById(R.id.chip_2).setOnClickListener(chipClick);
        findViewById(R.id.chip_3).setOnClickListener(chipClick);

        // Direct Mic / Voice-Record button (or Stop & Save when active)
        btnRecord.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (callSessionManager.isSessionActive()) {
                    callSessionManager.stopAndFinalizeManually();
                } else {
                    String text = inputMessage.getText().toString().trim();
                    if (text.isEmpty()) {
                        text = getString(R.string.voice_prompt_default);
                    }
                    sendPrompt(text, DtmfCodec.MODE_VOICE);
                }
            }
        });

        btnSend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String text = inputMessage.getText().toString().trim();
                if (!text.isEmpty()) {
                    sendPrompt(text, prefs.getReplyMode());
                }
            }
        });

        inputMessage.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    String text = inputMessage.getText().toString().trim();
                    if (!text.isEmpty()) {
                        sendPrompt(text, prefs.getReplyMode());
                        return true;
                    }
                }
                return false;
            }
        });

        chatList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                ChatMessage msg = chatAdapter.getItem(position);
                if (msg != null && msg.isVoice()) {
                    chatAdapter.toggleVoicePlayback(msg);
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateModeBadge();
        refreshMessages();
    }

    @Override
    protected void onDestroy() {
        chatAdapter.stopPlayback();
        callSessionManager.release();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            openSettings();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_POUND) {
            // Allow '#' to quickly cycle DTMF/FSK/Voice when not typing text
            if (!inputMessage.hasFocus() || inputMessage.getText().length() == 0) {
                cycleReplyMode();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private void cycleReplyMode() {
        char current = prefs.getReplyMode();
        char next;
        if (current == DtmfCodec.MODE_DTMF_TEXT) {
            next = DtmfCodec.MODE_FSK;
        } else if (current == DtmfCodec.MODE_FSK) {
            next = DtmfCodec.MODE_VOICE;
        } else {
            next = DtmfCodec.MODE_DTMF_TEXT;
        }
        prefs.setReplyMode(next);
        updateModeBadge();
        Toast.makeText(
                this,
                getString(R.string.mode_switched_fmt, getModeLabel(next)),
                Toast.LENGTH_SHORT).show();
    }

    private String getModeLabel(char mode) {
        if (mode == DtmfCodec.MODE_FSK) {
            return getString(R.string.mode_fsk);
        }
        if (mode == DtmfCodec.MODE_VOICE) {
            return getString(R.string.mode_voice);
        }
        return getString(R.string.mode_dtmf);
    }

    private void updateModeBadge() {
        btnModeBadge.setText(getModeLabel(prefs.getReplyMode()));
    }

    private void refreshMessages() {
        List<ChatMessage> list = dbHelper.getAllMessages();
        chatAdapter.setMessages(list);
        updateEmptyState();
        if (!list.isEmpty()) {
            chatList.setSelection(list.size() - 1);
        }
    }

    private void updateEmptyState() {
        boolean isEmpty = (chatAdapter.getCount() == 0);
        emptyStateContainer.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        chatList.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
    }

    private void sendPrompt(String promptText, char mode) {
        if (callSessionManager.isSessionActive()) {
            return;
        }
        chatAdapter.stopPlayback();

        ChatMessage userMsg = dbHelper.insertMessage(ChatMessage.TYPE_USER, promptText, null, 0);
        chatAdapter.addMessage(userMsg);
        updateEmptyState();
        chatList.setSelection(chatAdapter.getCount() - 1);
        inputMessage.setText("");

        callSessionManager.startCallSession(
                prefs.getPhone(),
                prefs.getExtensionPath(),
                prefs.getInitialPauses(),
                promptText,
                mode,
                prefs.getAudioSource());
    }

    @Override
    public void onStateChanged(boolean active, String statusText) {
        headerSparkle.setAnimating(active);
        welcomeSparkle.setAnimating(active);
        statusSparkle.setAnimating(active);

        if (active) {
            statusBanner.setVisibility(View.VISIBLE);
            txtStatus.setText(statusText);
            btnRecord.setIconType(IconButtonView.ICON_STOP);
            btnRecord.setContentDescription(getString(R.string.cd_stop_record));
        } else {
            statusBanner.setVisibility(View.GONE);
            btnRecord.setIconType(IconButtonView.ICON_MIC);
            btnRecord.setContentDescription(getString(R.string.cd_record));
        }
    }

    @Override
    public void onRecordingTick(int elapsedSeconds) {
        int mins = elapsedSeconds / 60;
        int secs = elapsedSeconds % 60;
        String formatted = mins + ":" + (secs < 10 ? "0" : "") + secs;
        txtStatus.setText(getString(R.string.status_recording_fmt, formatted));
    }

    @Override
    public void onTextDecoded(String decodedText, String backupWavPath, int durationSec) {
        ChatMessage aiMsg = dbHelper.insertMessage(
                ChatMessage.TYPE_AI_TEXT, decodedText, backupWavPath, durationSec);
        chatAdapter.addMessage(aiMsg);
        updateEmptyState();
        chatList.setSelection(chatAdapter.getCount() - 1);
    }

    @Override
    public void onVoiceRecorded(String wavPath, int durationSec, boolean isFallbackFromText) {
        String label = isFallbackFromText
                ? getString(R.string.status_audio_fallback)
                : getString(R.string.voice_message_label);
        ChatMessage voiceMsg = dbHelper.insertMessage(
                ChatMessage.TYPE_AI_VOICE, label, wavPath, durationSec);
        chatAdapter.addMessage(voiceMsg);
        updateEmptyState();
        chatList.setSelection(chatAdapter.getCount() - 1);
    }

    @Override
    public void onSessionError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
