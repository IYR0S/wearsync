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
 * GeminiQin MainActivity v2.0 — Wi-Fi-Like Authentic Gemini Hydrogen Mobile UX:
 *   - Zero phone-call UI clutter: invisible stealth RFC-2833 transport in background
 *   - Luminous radial sky-blue Light mode & midnight-blue Dark mode
 *   - Spacious 15sp chat bubbles & floating prompt sheet ("יש לך שאלה ל-Gemini?")
 *   - Gemini 4 Hydrogen Thinking Level selector ("Hydrogen • מהיר / מאוזן / עמוק ▾")
 *   - Continuous conversation memory across messages with 1-tap New Chat reset
 */
public final class MainActivity extends Activity implements CallSessionManager.Callback {

    private AppPrefs prefs;
    private ChatDbHelper dbHelper;
    private CallSessionManager callSessionManager;
    private ChatAdapter chatAdapter;
    private ThemeHelper theme;
    private long activeConversationId = -1L;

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
    private TextView tabChat;
    private TextView tabVoice;
    private TextView chip1;
    private TextView chip2;
    private TextView chip3;
    private ListView chatList;
    private View statusBanner;
    private TextView txtStatus;
    private TextView btnCancelThinking;
    private View bottomInputPill;
    private EditText inputMessage;
    private TextView btnThinkingBadge;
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
        activeConversationId = dbHelper.getMostRecentConversationId();

        bindViews();
        setupListeners();
        applyCurrentTheme();
        updateThinkingBadge();
        updateModeTabs();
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
        tabChat = (TextView) findViewById(R.id.tab_chat);
        tabVoice = (TextView) findViewById(R.id.tab_voice);
        chip1 = (TextView) findViewById(R.id.chip_1);
        chip2 = (TextView) findViewById(R.id.chip_2);
        chip3 = (TextView) findViewById(R.id.chip_3);
        chatList = (ListView) findViewById(R.id.chat_list);
        statusBanner = findViewById(R.id.status_banner);
        txtStatus = (TextView) findViewById(R.id.txt_status);
        btnCancelThinking = (TextView) findViewById(R.id.btn_cancel_thinking);
        bottomInputPill = findViewById(R.id.bottom_input_pill);
        inputMessage = (EditText) findViewById(R.id.input_message);
        btnThinkingBadge = (TextView) findViewById(R.id.btn_thinking_badge);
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

        rootMain.setBackground(theme.makeAmbientCanvas(this));
        headerTitle.setTextColor(theme.textPrimary);

        btnSettings.applyTheme(theme);
        btnTheme.setIconType(theme.dark ? IconButtonView.ICON_SUN : IconButtonView.ICON_MOON);
        btnTheme.applyTheme(theme);
        btnNewChat.applyTheme(theme);

        txtSubtitle.setTextColor(theme.textPrimary);
        updateModeTabs();

        TextView[] chips = new TextView[]{chip1, chip2, chip3};
        for (TextView chip : chips) {
            chip.setBackground(theme.makeFocusablePill(
                    this, theme.aiCardBg, theme.surfacePressed, theme.divider, 18f));
            chip.setTextColor(theme.textPrimary);
        }

        statusBanner.setBackground(theme.makeLiveBannerBg(this));
        txtStatus.setTextColor(theme.textPrimary);
        btnCancelThinking.setBackground(theme.makeFocusablePill(
                this, theme.surface, theme.surfacePressed, 0, 12f));
        btnCancelThinking.setTextColor(theme.textSecondary);

        bottomInputPill.setBackground(theme.makeFloatingInputSheet(this));
        inputMessage.setBackground(theme.makeFocusablePill(
                this, 0x00000000, 0x00000000, 0, 12f));
        inputMessage.setTextColor(theme.textPrimary);
        inputMessage.setHintTextColor(theme.textHint);

        btnThinkingBadge.setBackground(theme.makeFocusablePill(
                this, theme.micBg, theme.accentSoft, 0, 13f));
        btnThinkingBadge.setTextColor(theme.textPrimary);

        btnRecord.applyTheme(theme);
        btnLiveOrSend.applyTheme(theme);
        chatAdapter.applyTheme(theme);
    }

    private void updateModeTabs() {
        if (theme == null) return;
        boolean isVoice = (prefs.getReplyMode() == DtmfCodec.MODE_VOICE);
        if (isVoice) {
            tabChat.setBackground(theme.makeFocusablePill(this, 0x00000000, theme.surfacePressed, 0, 14f));
            tabChat.setTextColor(theme.textSecondary);
            tabVoice.setBackground(theme.makeFocusablePill(this, theme.surface, theme.surfacePressed, theme.divider, 14f));
            tabVoice.setTextColor(theme.textPrimary);
        } else {
            tabChat.setBackground(theme.makeFocusablePill(this, theme.surface, theme.surfacePressed, theme.divider, 14f));
            tabChat.setTextColor(theme.textPrimary);
            tabVoice.setBackground(theme.makeFocusablePill(this, 0x00000000, theme.surfacePressed, 0, 14f));
            tabVoice.setTextColor(theme.textSecondary);
        }
    }

    private void setupListeners() {
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showConversationsDrawer();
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
                startNewConversation();
            }
        });

        tabChat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setReplyMode(DtmfCodec.MODE_DTMF_TEXT);
                updateModeTabs();
                Toast.makeText(MainActivity.this, R.string.mode_switched_chat, Toast.LENGTH_SHORT).show();
            }
        });

        tabVoice.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setReplyMode(DtmfCodec.MODE_VOICE);
                updateModeTabs();
                Toast.makeText(MainActivity.this, R.string.mode_switched_voice, Toast.LENGTH_SHORT).show();
            }
        });

        btnThinkingBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleThinkingLevel();
            }
        });

        btnCancelThinking.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                callSessionManager.cancelSession();
            }
        });

        View.OnClickListener chipClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (v instanceof TextView) {
                    String raw = ((TextView) v).getText().toString().trim();
                    String prompt = raw.replaceAll("^[^\\p{L}\\p{N}]+", "").trim();
                    if (!prompt.isEmpty()) {
                        sendPrompt(prompt, prefs.getEffectiveMode());
                    }
                }
            }
        };
        chip1.setOnClickListener(chipClick);
        chip2.setOnClickListener(chipClick);
        chip3.setOnClickListener(chipClick);

        btnRecord.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (callSessionManager.isSessionActive()) {
                    callSessionManager.cancelSession();
                } else {
                    String typed = inputMessage.getText().toString().trim();
                    String label = typed.isEmpty() ? getString(R.string.voice_prompt_default) : typed;
                    sendPrompt(label, DtmfCodec.MODE_VOICE);
                }
            }
        });

        btnLiveOrSend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (callSessionManager.isSessionActive()) {
                    callSessionManager.cancelSession();
                    return;
                }
                String typed = inputMessage.getText().toString().trim();
                if (!typed.isEmpty()) {
                    sendPrompt(typed, prefs.getEffectiveMode());
                } else {
                    sendPrompt(getString(R.string.voice_prompt_default), DtmfCodec.MODE_VOICE);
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
                    if (!text.isEmpty() && !callSessionManager.isSessionActive()) {
                        sendPrompt(text, prefs.getEffectiveMode());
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
        boolean hasText = inputMessage.getText().toString().trim().length() > 0;
        boolean active = callSessionManager.isSessionActive();

        if (active) {
            btnLiveOrSend.setIconType(IconButtonView.ICON_STOP);
            btnLiveOrSend.setContentDescription(getString(R.string.cd_stop_record));
            btnRecord.setIconType(IconButtonView.ICON_STOP);
            return;
        }
        btnRecord.setIconType(IconButtonView.ICON_MIC);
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
        updateThinkingBadge();
        updateModeTabs();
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
                cycleThinkingLevel();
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

    private void cycleThinkingLevel() {
        int next = (prefs.getThinkingLevel() + 1) % 3;
        prefs.setThinkingLevel(next);
        updateThinkingBadge();
        String label = getThinkingShortLabel(next);
        Toast.makeText(this, getString(R.string.think_switched_fmt, label), Toast.LENGTH_SHORT).show();
    }

    private String getThinkingShortLabel(int level) {
        if (level == AppPrefs.THINKING_HIGH) return getString(R.string.think_high);
        if (level == AppPrefs.THINKING_MEDIUM) return getString(R.string.think_medium);
        return getString(R.string.think_low);
    }

    private void updateThinkingBadge() {
        btnThinkingBadge.setText(getThinkingShortLabel(prefs.getThinkingLevel()));
    }

    private void startNewConversation() {
        chatAdapter.stopPlayback();
        activeConversationId = -1L;
        prefs.requestServerReset();
        refreshMessages();
        Toast.makeText(this, "שיחה חדשה נפתחה", Toast.LENGTH_SHORT).show();
    }

    private void showConversationsDrawer() {
        final List<ChatDbHelper.Conversation> convs = dbHelper.getConversations();
        final java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US);

        final int extraItems = (activeConversationId > 0) ? 3 : 2;
        final String[] items = new String[extraItems + convs.size()];
        items[0] = "＋ שיחה חדשה";
        items[1] = "⚙ הגדרות";
        if (activeConversationId > 0) {
            items[2] = "🗑 מחק שיחה נוכחית";
        }
        for (int i = 0; i < convs.size(); i++) {
            ChatDbHelper.Conversation c = convs.get(i);
            String prefix = (c.id == activeConversationId) ? "✓ " : "💬 ";
            String timeStr = c.updatedAt > 0 ? (" (" + fmt.format(new java.util.Date(c.updatedAt)) + ")") : "";
            items[extraItems + i] = prefix + c.title + timeStr;
        }

        new AlertDialog.Builder(this)
                .setTitle("היסטוריית שיחות Gemini (" + convs.size() + ")")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            startNewConversation();
                        } else if (which == 1) {
                            openSettings();
                        } else if (activeConversationId > 0 && which == 2) {
                            confirmDeleteCurrentConversation();
                        } else {
                            int idx = which - extraItems;
                            if (idx >= 0 && idx < convs.size()) {
                                chatAdapter.stopPlayback();
                                activeConversationId = convs.get(idx).id;
                                refreshMessages();
                            }
                        }
                    }
                })
                .show();
    }

    private void confirmDeleteCurrentConversation() {
        if (activeConversationId <= 0) return;
        new AlertDialog.Builder(this)
                .setTitle("מחיקת שיחה")
                .setMessage("למחוק את השיחה הנוכחית מההיסטוריה?")
                .setPositiveButton(R.string.dialog_yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        chatAdapter.stopPlayback();
                        dbHelper.deleteConversation(activeConversationId);
                        activeConversationId = dbHelper.getMostRecentConversationId();
                        refreshMessages();
                    }
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private void refreshMessages() {
        List<ChatMessage> list = dbHelper.getMessagesForConversation(activeConversationId);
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

        if (activeConversationId <= 0) {
            activeConversationId = dbHelper.createConversation(promptText);
        }

        ChatMessage userMsg = dbHelper.insertMessage(
                activeConversationId, ChatMessage.TYPE_USER, promptText, null, 0);
        chatAdapter.addMessage(userMsg);
        updateEmptyState();
        chatList.setSelection(chatAdapter.getCount() - 1);
        inputMessage.setText("");

        char effectiveMode = mode;
        if (DtmfCodec.isDtmfTextMode(mode) && prefs.consumePendingServerReset()) {
            effectiveMode = DtmfCodec.MODE_DTMF_RESET;
        }

        callSessionManager.sendMessage(
                prefs.getPhone(),
                prefs.getExtensionPath(),
                prefs.getAdDelaySeconds(),
                promptText,
                effectiveMode,
                prefs.getAudioSource(),
                prefs.isStealthMode(),
                prefs.isDarkMode());
    }

    @Override
    public void onThinkingChanged(boolean thinking, String statusText) {
        headerSparkle.setAnimating(thinking);
        welcomeSparkle.setAnimating(thinking);
        statusSparkle.setAnimating(thinking);

        if (thinking) {
            statusBanner.setVisibility(View.VISIBLE);
            txtStatus.setText(statusText);
        } else {
            statusBanner.setVisibility(View.GONE);
        }
        updatePrimaryActionIcon();
    }

    @Override
    public void onTextDecoded(String decodedText, String backupWavPath, int durationSec) {
        if (activeConversationId <= 0) {
            activeConversationId = dbHelper.createConversation(ChatDbHelper.DEFAULT_CONV_TITLE);
        }
        ChatMessage aiMsg = dbHelper.insertMessage(
                activeConversationId, ChatMessage.TYPE_AI_TEXT, decodedText, backupWavPath, durationSec);
        chatAdapter.addMessage(aiMsg);
        updateEmptyState();
        chatList.setSelection(chatAdapter.getCount() - 1);
    }

    @Override
    public void onVoiceRecorded(String wavPath, int durationSec, boolean isFallbackFromText) {
        if (activeConversationId <= 0) {
            activeConversationId = dbHelper.createConversation(ChatDbHelper.DEFAULT_CONV_TITLE);
        }
        String label = isFallbackFromText
                ? getString(R.string.status_audio_fallback)
                : getString(R.string.voice_message_label);
        ChatMessage voiceMsg = dbHelper.insertMessage(
                activeConversationId, ChatMessage.TYPE_AI_VOICE, label, wavPath, durationSec);
        chatAdapter.addMessage(voiceMsg);
        updateEmptyState();
        chatList.setSelection(chatAdapter.getCount() - 1);
    }

    @Override
    public void onSessionError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
