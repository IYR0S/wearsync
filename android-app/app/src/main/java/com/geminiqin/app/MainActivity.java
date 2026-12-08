package com.geminiqin.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Main Gemini-styled chat screen tailored for Xiaomi Qin 1s+ (240x320 QVGA, Android 4.4.4 KitKat).
 *
 * Physical Keypad Shortcuts:
 *  - DPAD UP/DOWN: Scroll chat history & select voice bubbles
 *  - DPAD CENTER on voice bubble: Play / Stop recorded AI reply
 *  - '#' key (when input not focused) or Mode badge: Toggle FSK Text <-> Voice Recording mode
 *  - MENU key or Settings button: Open Yemot HaMashiach settings
 */
public class MainActivity extends Activity implements CallSessionManager.Callback {

    public static final String PREFS_NAME = "gemini_qin_prefs";
    public static final String KEY_PHONE = "yemot_phone";
    public static final String KEY_EXT = "yemot_ext";
    public static final String KEY_PAUSES = "yemot_pauses";
    public static final String KEY_MODE = "reply_mode";
    public static final String KEY_AUDIO_SOURCE = "audio_source";

    private ChatDbHelper dbHelper;
    private CallSessionManager callManager;
    private ChatAdapter adapter;
    private final List<ChatMessage> messages = new ArrayList<ChatMessage>();

    private ListView lvChat;
    private LinearLayout emptyState;
    private EditText etPrompt;
    private Button btnSend;
    private TextView tvModeBadge;
    private TextView btnSettings;
    private GeminiSparkleView headerSparkle;

    private String currentMode = DtmfCodec.MODE_FSK;
    private MediaPlayer mediaPlayer;
    private long playingMsgId = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        dbHelper = new ChatDbHelper(this);
        callManager = new CallSessionManager(this, this);

        lvChat = (ListView) findViewById(R.id.lv_chat);
        emptyState = (LinearLayout) findViewById(R.id.empty_state);
        etPrompt = (EditText) findViewById(R.id.et_prompt);
        btnSend = (Button) findViewById(R.id.btn_send);
        tvModeBadge = (TextView) findViewById(R.id.tv_mode_badge);
        btnSettings = (TextView) findViewById(R.id.btn_settings);
        headerSparkle = (GeminiSparkleView) findViewById(R.id.header_sparkle);

        adapter = new ChatAdapter(this, messages);
        lvChat.setAdapter(adapter);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        currentMode = prefs.getString(KEY_MODE, DtmfCodec.MODE_FSK);
        updateModeBadge();

        loadMessages();

        btnSend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendCurrentPrompt();
            }
        });

        tvModeBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleMode();
            }
        });

        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });

        lvChat.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                ChatMessage msg = messages.get(position);
                if (msg.hasAudio()) {
                    toggleAudioPlayback(msg);
                }
            }
        });

        etPrompt.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER) {
                    sendCurrentPrompt();
                    return true;
                }
                return false;
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        currentMode = prefs.getString(KEY_MODE, currentMode);
        updateModeBadge();
        loadMessages();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_POUND && !etPrompt.hasFocus()) {
            toggleMode();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void toggleMode() {
        currentMode = DtmfCodec.MODE_FSK.equals(currentMode)
                ? DtmfCodec.MODE_VOICE
                : DtmfCodec.MODE_FSK;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_MODE, currentMode)
                .apply();
        updateModeBadge();
        Toast.makeText(
                this,
                DtmfCodec.MODE_FSK.equals(currentMode) ? "מצב: טקסט FSK" : "מצב: הקלטה קולית",
                Toast.LENGTH_SHORT
        ).show();
    }

    private void updateModeBadge() {
        if (DtmfCodec.MODE_FSK.equals(currentMode)) {
            tvModeBadge.setText("FSK טקסט");
            tvModeBadge.setTextColor(0xFFA8C7FA);
        } else {
            tvModeBadge.setText("קול");
            tvModeBadge.setTextColor(0xFFC58AF9);
        }
    }

    private void loadMessages() {
        messages.clear();
        messages.addAll(dbHelper.getAllMessages());
        adapter.notifyDataSetChanged();
        emptyState.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
        lvChat.setVisibility(messages.isEmpty() ? View.GONE : View.VISIBLE);
        if (!messages.isEmpty()) {
            lvChat.setSelection(messages.size() - 1);
        }
    }

    private void sendCurrentPrompt() {
        if (callManager.isSessionActive()) {
            Toast.makeText(this, "שיחה פעילה כרגע...", Toast.LENGTH_SHORT).show();
            return;
        }

        String text = etPrompt.getText().toString().trim();
        if (text.length() == 0) {
            return;
        }

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String yemotPhone = prefs.getString(KEY_PHONE, "").trim();
        String yemotExt = prefs.getString(KEY_EXT, "").trim();
        int pauses = prefs.getInt(KEY_PAUSES, 2);
        int audioSource = prefs.getInt(KEY_AUDIO_SOURCE, MediaRecorder.AudioSource.VOICE_CALL);

        if (yemotPhone.length() == 0) {
            Toast.makeText(this, "הגדר קודם מספר קו ימות המשיח בהגדרות", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }

        stopAudioPlayback();
        etPrompt.setText("");

        dbHelper.insertMessage(ChatMessage.TYPE_USER, text, null, 0);
        long pendingId = dbHelper.insertMessage(
                ChatMessage.TYPE_GEMINI_STATUS,
                "שולח הודעה ל-Gemini...",
                null,
                0
        );
        loadMessages();
        headerSparkle.setAnimating(true);

        callManager.startCallSession(
                pendingId,
                yemotPhone,
                yemotExt,
                pauses,
                currentMode,
                audioSource,
                text
        );
    }

    private void toggleAudioPlayback(ChatMessage msg) {
        if (playingMsgId == msg.id) {
            stopAudioPlayback();
            return;
        }
        stopAudioPlayback();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(msg.audioPath);
            mediaPlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    stopAudioPlayback();
                }
            });
            mediaPlayer.prepare();
            mediaPlayer.start();
            playingMsgId = msg.id;
            adapter.setPlayingMessageId(msg.id);
        } catch (IOException e) {
            Toast.makeText(this, "שגיאה בהשמעת ההקלטה", Toast.LENGTH_SHORT).show();
            stopAudioPlayback();
        }
    }

    private void stopAudioPlayback() {
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.stop();
                }
            } catch (Exception ignored) {
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
        playingMsgId = -1;
        adapter.setPlayingMessageId(-1);
    }

    @Override
    public void onStatusChanged(long pendingMessageId, String statusText) {
        dbHelper.updateMessage(pendingMessageId, ChatMessage.TYPE_GEMINI_STATUS, statusText, null, 0);
        loadMessages();
    }

    @Override
    public void onReplyCompleted(long pendingMessageId, int finalType, String text, String audioPath, int durationSec) {
        headerSparkle.setAnimating(false);
        dbHelper.updateMessage(pendingMessageId, finalType, text, audioPath, durationSec);
        loadMessages();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopAudioPlayback();
        callManager.release();
        dbHelper.close();
    }
}
