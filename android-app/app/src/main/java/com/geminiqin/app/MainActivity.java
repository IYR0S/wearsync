package com.geminiqin.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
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
 * Main Gemini Mobile UI activity (True Black Dark & Soft Blue Light) matching
 * the latest 2025/2026 Google Gemini Android layout on Xiaomi Qin 1s+ (240x320 QVGA).
 */
public final class MainActivity extends Activity implements CallSessionManager.Callback {

    private AppPrefs prefs;
    private ChatDbHelper dbHelper;
    private CallSessionManager callSessionManager;
    private ChatAdapter chatAdapter;
    private ThemeHelper theme;

    private View rootMain;
    private GeminiSparkleView headerSparkle;
    private GeminiSparkleView welcomeSparkle;
    private GeminiSparkleView statusSparkle;
    private TextView headerTitle;
    private IconButtonView btnSettings;
    private IconButtonView btnTheme;
    private IconButtonView btnNewChat;
    private View emptyStateContainer;
    private TextView txtSubtitle;
    private TextView chip1;
    private TextView chip2;
    private TextView chip3;
    private ListView chatList;
    private View statusBanner;
    private TextView txtStatus;
    private TextView btnSendExtNow;
    private TextView btnSpeakPromptNow;
    private View bottomInputPill;
    private EditText inputMessage;
    private TextView btnModeBadge;
    private IconButtonView btnRecord;
    private IconButtonView btnLiveOrSend;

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
        updatePrimaryActionIcon();
        refreshMessages();
    }

    private void bindViews() {
        rootMain = findViewById(R.id.root_main);
        headerSparkle = (GeminiSparkleView) findViewById(R.id.header_sparkle);
        welcomeSparkle = (GeminiSparkleView) findViewById(R.id.welcome_sparkle);
        statusSparkle = (GeminiSparkleView) findViewById(R.id.status_sparkle);
        headerTitle = (TextView) findViewById(R.id.header_title);
        btnSettings = (IconButtonView) findViewById(R.id.btn_settings);
        btnTheme = (IconButtonView) findViewById(R.id.btn_theme);
        btnNewChat = (IconButtonView) findViewById(R.id.btn_new_chat);
        emptyStateContainer = findViewById(R.id.empty_state_container);
        txtSubtitle = (TextView) findViewById(R.id.txt_subtitle);
        chip1 = (TextView) findViewById(R.id.chip_1);
        chip2 = (TextView) findViewById(R.id.chip_2);
        chip3 = (TextView) findViewById(R.id.chip_3);
        chatList = (ListView) findViewById(R.id.chat_list);
        statusBanner = findViewById(R.id.status_banner);
        txtStatus = (TextView) findViewById(R.id.txt_status);
        btnSendExtNow = (TextView) findViewById(R.id.btn_send_ext_now);
        btnSpeakPromptNow = (TextView) findViewById(R.id.btn_speak_prompt_now);
        bottomInputPill = findViewById(R.id.bottom_input_pill);
        inputMessage = (EditText) findViewById(R.id.input_message);
        btnModeBadge = (TextView) findViewById(R.id.btn_mode_badge);
        btnRecord = (IconButtonView) findViewById(R.id.btn_record);
        btnLiveOrSend = (IconButtonView) findViewById(R.id.btn_live_or_send);

        btnSettings.setIconType(IconButtonView.ICON_MENU);
        btnNewChat.setIconType(IconButtonView.ICON_NEW_CHAT);
        btnRecord.setIconType(IconButtonView.ICON_MIC);
        btnLiveOrSend.setIconType(IconButtonView.ICON_LIVE_WAVE);

        chatList.setAdapter(chatAdapter);
    }

    private void applyCurrentTheme() {
        theme = ThemeHelper.of(prefs.isDarkMode());

        rootMain.setBackgroundColor(theme.bg);
        headerTitle.setTextColor(theme.textPrimary);

        btnSettings.applyTheme(theme);
        btnTheme.setIconType(theme.dark ? IconButtonView.ICON_SUN : IconButtonView.ICON_MOON);
        btnTheme.applyTheme(theme);
        btnNewChat.applyTheme(theme);

        txtSubtitle.setTextColor(theme.textPrimary);

        TextView[] chips = new TextView[]{chip1, chip2, chip3};
        for (TextView chip : chips) {
            chip.setBackground(theme.makeFocusablePill(
                    this, theme.surface, theme.surfacePressed, theme.divider, 18f));
            chip.setTextColor(theme.textPrimary);
        }

        statusBanner.setBackground(theme.makeLiveBannerBg(this));
        txtStatus.setTextColor(theme.textPrimary);

        btnSendExtNow.setBackground(theme.makeFocusablePill(
                this, theme.accent, theme.accent, 0, 12f));
        btnSendExtNow.setTextColor(theme.sendIconFg);

        btnSpeakPromptNow.setBackground(theme.makeFocusablePill(
                this, theme.accentSoft, theme.surfacePressed, 0, 12f));
        btnSpeakPromptNow.setTextColor(theme.accent);

        bottomInputPill.setBackground(theme.makePillBg(
                this, theme.surfaceElevated, theme.divider, 22f));
        inputMessage.setBackground(theme.makeFocusablePill(
                this, 0x00000000, 0x00000000, 0, 12f));
        inputMessage.setTextColor(theme.textPrimary);
        inputMessage.setHintTextColor(theme.textHint);

        btnModeBadge.setBackground(theme.makeFocusablePill(
                this, theme.surfacePressed, theme.accentSoft, 0, 12f));
        btnModeBadge.setTextColor(theme.textSecondary);

        btnRecord.applyTheme(theme);
        btnLiveOrSend.applyTheme(theme);
        chatAdapter.applyTheme(theme);
    }

    private void setupListeners() {
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });

        btnTheme.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTheme();
            }
        });

        btnNewChat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmNewChat();
            }
        });

        btnModeBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleReplyMode();
            }
        });

        btnSendExtNow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                callSessionManager.triggerExtensionNow();
            }
        });

        btnSpeakPromptNow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                callSessionManager.speakPendingPromptNow();
            }
        });

        View.OnClickListener chipClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (v instanceof TextView) {
                    String raw = ((TextView) v).getText().toString().trim();
                    // Strip leading emoji/spaces from chip text for clean prompt
                    String prompt = raw.replaceAll("^[^\\p{L}\\p{N}]+", "").trim();
                    if (!prompt.isEmpty()) {
                        sendPrompt(prompt, true, prefs.getReplyMode());
                    }
                }
            }
        };
        chip1.setOnClickListener(chipClick);
        chip2.setOnClickListener(chipClick);
        chip3.setOnClickListener(chipClick);

        // Circular Mic Button: direct voice recording / stop if active
        btnRecord.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (callSessionManager.isSessionActive()) {
                    callSessionManager.stopAndFinalizeManually();
                } else {
                    String typed = inputMessage.getText().toString().trim();
                    boolean hasTyped = !typed.isEmpty();
                    String label = hasTyped ? typed : getString(R.string.voice_prompt_default);
                    sendPrompt(label, hasTyped, DtmfCodec.MODE_VOICE);
                }
            }
        });

        // Signature Gemini Live Waveform / Send / Stop Button
        btnLiveOrSend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (callSessionManager.isSessionActive()) {
                    callSessionManager.stopAndFinalizeManually();
                    return;
                }
                String typed = inputMessage.getText().toString().trim();
                if (!typed.isEmpty()) {
                    sendPrompt(typed, true, prefs.getReplyMode());
                } else {
                    sendPrompt(getString(R.string.voice_prompt_default), false, DtmfCodec.MODE_VOICE);
                }
            }
        });

        inputMessage.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updatePrimaryActionIcon();
            }

            @Override
            public void afterTextChanged(Editable s) {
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
                        sendPrompt(text, true, prefs.getReplyMode());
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

    private void updatePrimaryActionIcon() {
        if (callSessionManager.isSessionActive()) {
            btnLiveOrSend.setIconType(IconButtonView.ICON_STOP);
            btnLiveOrSend.setContentDescription(getString(R.string.cd_stop_record));
            btnRecord.setIconType(IconButtonView.ICON_STOP);
            btnRecord.setContentDescription(getString(R.string.cd_stop_record));
            return;
        }
        btnRecord.setIconType(IconButtonView.ICON_MIC);
        btnRecord.setContentDescription(getString(R.string.cd_record));
        boolean hasText = inputMessage.getText().toString().trim().length() > 0;
        if (hasText) {
            btnLiveOrSend.setIconType(IconButtonView.ICON_SEND);
            btnLiveOrSend.setContentDescription(getString(R.string.cd_send));
        } else {
            btnLiveOrSend.setIconType(IconButtonView.ICON_LIVE_WAVE);
            btnLiveOrSend.setContentDescription(getString(R.string.cd_live));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyCurrentTheme();
        updateModeBadge();
        updatePrimaryActionIcon();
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

    private void confirmNewChat() {
        if (chatAdapter.getCount() == 0) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_clear_confirm_title)
                .setMessage(R.string.settings_clear_confirm_msg)
                .setPositiveButton(R.string.dialog_yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        chatAdapter.stopPlayback();
                        dbHelper.clearAllMessages();
                        refreshMessages();
                        Toast.makeText(MainActivity.this, R.string.settings_cleared, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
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

    private void sendPrompt(String promptText, boolean isUserTypedText, char mode) {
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
                prefs.getAdDelaySeconds(),
                promptText,
                isUserTypedText,
                mode,
                prefs.getAudioSource());
    }

    @Override
    public void onStateChanged(boolean active, String statusText, boolean canSendExt, boolean canSpeakPrompt) {
        headerSparkle.setAnimating(active);
        welcomeSparkle.setAnimating(active);
        statusSparkle.setAnimating(active);

        if (active) {
            statusBanner.setVisibility(View.VISIBLE);
            txtStatus.setText(statusText);
            btnSendExtNow.setVisibility(canSendExt ? View.VISIBLE : View.GONE);
            btnSpeakPromptNow.setVisibility(canSpeakPrompt ? View.VISIBLE : View.GONE);
        } else {
            statusBanner.setVisibility(View.GONE);
        }
        updatePrimaryActionIcon();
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
