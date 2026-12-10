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
 * Main Gemini Mobile UI activity (Dark & Light modes) adapted for Xiaomi Qin 1s+
 * (240x320 QVGA) with physical D-Pad/keypad support, direct voice-record button,
 * and one-tap Hero Call CTA to Gemini Deep (1,1).
 */
public final class MainActivity extends Activity implements CallSessionManager.Callback {

    private AppPrefs prefs;
    private ChatDbHelper dbHelper;
    private CallSessionManager callSessionManager;
    private ChatAdapter chatAdapter;
    private ThemeHelper theme;

    private View rootMain;
    private View topDivider;
    private GeminiSparkleView headerSparkle;
    private GeminiSparkleView welcomeSparkle;
    private GeminiSparkleView statusSparkle;
    private TextView headerTitle;
    private TextView btnModeBadge;
    private IconButtonView btnTheme;
    private IconButtonView btnSettings;
    private View emptyStateContainer;
    private TextView txtSubtitle;
    private TextView btnHeroCall;
    private TextView chip1;
    private TextView chip2;
    private TextView chip3;
    private ListView chatList;
    private View statusBanner;
    private TextView txtStatus;
    private View bottomInputPill;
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
        applyCurrentTheme();
        updateModeBadge();
        refreshMessages();
    }

    private void bindViews() {
        rootMain = findViewById(R.id.root_main);
        topDivider = findViewById(R.id.top_divider);
        headerSparkle = (GeminiSparkleView) findViewById(R.id.header_sparkle);
        welcomeSparkle = (GeminiSparkleView) findViewById(R.id.welcome_sparkle);
        statusSparkle = (GeminiSparkleView) findViewById(R.id.status_sparkle);
        headerTitle = (TextView) findViewById(R.id.header_title);
        btnModeBadge = (TextView) findViewById(R.id.btn_mode_badge);
        btnTheme = (IconButtonView) findViewById(R.id.btn_theme);
        btnSettings = (IconButtonView) findViewById(R.id.btn_settings);
        emptyStateContainer = findViewById(R.id.empty_state_container);
        txtSubtitle = (TextView) findViewById(R.id.txt_subtitle);
        btnHeroCall = (TextView) findViewById(R.id.btn_hero_call);
        chip1 = (TextView) findViewById(R.id.chip_1);
        chip2 = (TextView) findViewById(R.id.chip_2);
        chip3 = (TextView) findViewById(R.id.chip_3);
        chatList = (ListView) findViewById(R.id.chat_list);
        statusBanner = findViewById(R.id.status_banner);
        txtStatus = (TextView) findViewById(R.id.txt_status);
        bottomInputPill = findViewById(R.id.bottom_input_pill);
        inputMessage = (EditText) findViewById(R.id.input_message);
        btnRecord = (IconButtonView) findViewById(R.id.btn_record);
        btnSend = (IconButtonView) findViewById(R.id.btn_send);

        btnSettings.setIconType(IconButtonView.ICON_SETTINGS);
        btnRecord.setIconType(IconButtonView.ICON_MIC);
        btnSend.setIconType(IconButtonView.ICON_SEND);

        chatList.setAdapter(chatAdapter);
    }

    private void applyCurrentTheme() {
        theme = ThemeHelper.of(prefs.isDarkMode());

        rootMain.setBackgroundColor(theme.bg);
        topDivider.setBackgroundColor(theme.divider);
        headerTitle.setTextColor(theme.textPrimary);

        btnModeBadge.setBackground(theme.makeFocusablePill(
                this, theme.accentSoft, theme.surfacePressed, 0, 11f));
        btnModeBadge.setTextColor(theme.accent);

        btnTheme.setIconType(theme.dark ? IconButtonView.ICON_SUN : IconButtonView.ICON_MOON);
        btnTheme.applyTheme(theme);
        btnSettings.applyTheme(theme);

        txtSubtitle.setTextColor(theme.textSecondary);
        btnHeroCall.setBackground(theme.makeHeroCallButton(this));
        btnHeroCall.setTextColor(theme.textPrimary);

        TextView[] chips = new TextView[]{chip1, chip2, chip3};
        for (TextView chip : chips) {
            chip.setBackground(theme.makeFocusablePill(
                    this, theme.surface, theme.surfacePressed, theme.divider, 14f));
            chip.setTextColor(theme.textPrimary);
        }

        statusBanner.setBackground(theme.makePillBg(this, theme.accentSoft, 0, 12f));
        txtStatus.setTextColor(theme.accent);

        bottomInputPill.setBackground(theme.makePillBg(this, theme.surface, theme.divider, 22f));
        inputMessage.setBackground(theme.makeFocusablePill(
                this, 0x00000000, 0x00000000, 0, 16f));
        inputMessage.setTextColor(theme.textPrimary);
        inputMessage.setHintTextColor(theme.textHint);

        btnRecord.applyTheme(theme);
        btnSend.applyTheme(theme);
        chatAdapter.applyTheme(theme);
    }

    private void setupListeners() {
        btnModeBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleReplyMode();
            }
        });

        btnTheme.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTheme();
            }
        });

        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });

        btnHeroCall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendPrompt(getString(R.string.voice_prompt_default), DtmfCodec.MODE_VOICE);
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
        chip1.setOnClickListener(chipClick);
        chip2.setOnClickListener(chipClick);
        chip3.setOnClickListener(chipClick);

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
                char mode = prefs.getReplyMode();
                if (text.isEmpty() && mode == DtmfCodec.MODE_VOICE) {
                    text = getString(R.string.voice_prompt_default);
                }
                if (!text.isEmpty()) {
                    sendPrompt(text, mode);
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
        applyCurrentTheme();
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
            if (!inputMessage.hasFocus() || inputMessage.getText().length() == 0) {
                cycleReplyMode();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void toggleTheme() {
        boolean nextDark = !prefs.isDarkMode();
        prefs.setDarkMode(nextDark);
        applyCurrentTheme();
        Toast.makeText(
                this,
                nextDark ? R.string.theme_switched_dark : R.string.theme_switched_light,
                Toast.LENGTH_SHORT).show();
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private void cycleReplyMode() {
        char current = prefs.getReplyMode();
        char next;
        if (current == DtmfCodec.MODE_VOICE) {
            next = DtmfCodec.MODE_DTMF_TEXT;
        } else if (current == DtmfCodec.MODE_DTMF_TEXT) {
            next = DtmfCodec.MODE_FSK;
        } else {
            next = DtmfCodec.MODE_VOICE;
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
