package com.qinchat.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Authentic WhatsApp Chat Room Activity for QinChat (Xiaomi Qin 1s+ Android 4.4.4 KitKat).
 * Feels 100% like an internet messaging chat: zero phone-call UI, crisp 15sp RTL bubbles,
 * delivery ticks (◔ / ✓ / ✓✓), and instant tap-to-retry on failed messages.
 */
public final class ChatRoomActivity extends Activity {

    public static final String EXTRA_PEER_PHONE = "peer_phone";
    public static final String EXTRA_PEER_NAME = "peer_name";

    private ChatPrefs prefs;
    private ChatDatabase db;
    private ChatTransportManager transport;
    private WaTheme theme;

    private String peerPhone;
    private String peerName;

    private LinearLayout rootLayout;
    private LinearLayout headerLayout;
    private TextView btnBack;
    private TextView txtAvatar;
    private TextView txtName;
    private TextView txtStatus;
    private TextView btnSync;
    private TextView btnCancel;
    private ListView listMessages;
    private LinearLayout inputBar;
    private EditText editMessage;
    private TextView btnSend;

    private final List<ChatDatabase.MessageRow> messages = new ArrayList<ChatDatabase.MessageRow>();
    private MessagesAdapter adapter;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver roomReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (ChatTransportManager.ACTION_CHAT_UPDATED.equals(action)) {
                reloadMessages();
            } else if (ChatTransportManager.ACTION_TRANSPORT_STATUS.equals(action)) {
                boolean busy = intent.getBooleanExtra(ChatTransportManager.EXTRA_BUSY, false);
                String text = intent.getStringExtra(ChatTransportManager.EXTRA_STATUS_TEXT);
                updateHeaderStatus(busy, text);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_chat_room);

        prefs = new ChatPrefs(this);
        db = ChatDatabase.getInstance(this);
        transport = ChatTransportManager.getInstance(this);

        rootLayout = (LinearLayout) findViewById(R.id.room_root);
        headerLayout = (LinearLayout) findViewById(R.id.room_header);
        btnBack = (TextView) findViewById(R.id.btn_room_back);
        txtAvatar = (TextView) findViewById(R.id.txt_room_avatar);
        txtName = (TextView) findViewById(R.id.txt_room_name);
        txtStatus = (TextView) findViewById(R.id.txt_room_status);
        btnSync = (TextView) findViewById(R.id.btn_room_sync);
        btnCancel = (TextView) findViewById(R.id.btn_room_cancel);
        listMessages = (ListView) findViewById(R.id.list_messages);
        inputBar = (LinearLayout) findViewById(R.id.room_input_bar);
        editMessage = (EditText) findViewById(R.id.edit_wa_message);
        btnSend = (TextView) findViewById(R.id.btn_wa_send);

        adapter = new MessagesAdapter();
        listMessages.setAdapter(adapter);

        loadPeerFromIntent(getIntent());

        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!transport.isBusy()) {
                    transport.checkInbox(true, ChatRoomActivity.class);
                }
            }
        });

        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                transport.cancelCurrentOperation();
            }
        });

        btnSend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendTypedMessage();
            }
        });

        editMessage.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    sendTypedMessage();
                    return true;
                }
                return false;
            }
        });

        listMessages.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < messages.size()) {
                    ChatDatabase.MessageRow msg = messages.get(position);
                    if (msg.outgoing && msg.status == ChatDatabase.STATUS_FAILED && !transport.isBusy()) {
                        transport.sendMessage(peerPhone, msg.body, msg.id, ChatRoomActivity.class);
                    }
                }
            }
        });

        applyTheme();
        reloadMessages();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        loadPeerFromIntent(intent);
        applyTheme();
        reloadMessages();
    }

    private void loadPeerFromIntent(Intent intent) {
        String p = intent != null ? intent.getStringExtra(EXTRA_PEER_PHONE) : null;
        String n = intent != null ? intent.getStringExtra(EXTRA_PEER_NAME) : null;
        peerPhone = VoicemailCalc.normalizePhone(p);
        if (peerPhone.isEmpty()) {
            peerPhone = VoicemailCalc.FRIEND_DEFAULT_PHONE;
        }
        ChatDatabase.ContactRow row = db.getContact(peerPhone);
        if (n != null && !n.trim().isEmpty()) {
            peerName = n.trim();
        } else if (row != null && row.name != null) {
            peerName = row.name;
        } else {
            peerName = VoicemailCalc.formatDisplayPhone(peerPhone);
        }
        txtName.setText(peerName);
        txtAvatar.setText(peerName.isEmpty() ? "ח" : peerName.substring(0, 1));
    }

    @Override
    protected void onResume() {
        super.onResume();
        ChatTransportManager.setActiveChatRoomPeer(peerPhone);
        db.clearUnread(peerPhone);
        ChatNotifier.cancelForPeer(this, peerPhone);
        applyTheme();
        reloadMessages();
        updateHeaderStatus(transport.isBusy(), transport.getCurrentStatusText());

        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(ChatTransportManager.ACTION_CHAT_UPDATED);
            filter.addAction(ChatTransportManager.ACTION_TRANSPORT_STATUS);
            registerReceiver(roomReceiver, filter);
            receiverRegistered = true;
        }
    }

    @Override
    protected void onPause() {
        ChatTransportManager.setActiveChatRoomPeer(null);
        if (receiverRegistered) {
            try {
                unregisterReceiver(roomReceiver);
            } catch (Throwable ignored) {
            }
            receiverRegistered = false;
        }
        super.onPause();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showRoomMenu();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void showRoomMenu() {
        String vmNum = VoicemailCalc.computeDirectVoicemailNumber(peerPhone);
        String[] items = new String[]{
                "בדוק הודעות חדשות (↻)",
                "נקה היסטוריית שיחה",
                "תא קולי של איש קשר: " + vmNum
        };
        new AlertDialog.Builder(this)
                .setTitle(peerName)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            if (!transport.isBusy()) {
                                transport.checkInbox(true, ChatRoomActivity.class);
                            }
                        } else if (which == 1) {
                            db.clearChat(peerPhone);
                            reloadMessages();
                        }
                    }
                })
                .show();
    }

    private void applyTheme() {
        theme = WaTheme.of(prefs.isDarkMode());
        rootLayout.setBackgroundColor(theme.wallpaperBg);
        headerLayout.setBackgroundColor(theme.headerBg);
        btnBack.setTextColor(theme.headerText);
        btnBack.setBackground(theme.makeHeaderActionBg(this));
        txtAvatar.setTextColor(0xFFFFFFFF);
        txtAvatar.setBackground(theme.makeCircle(this, WaTheme.avatarColorFor(peerPhone)));
        txtName.setTextColor(theme.headerText);
        txtStatus.setTextColor(theme.headerSubtext);
        btnSync.setTextColor(theme.headerText);
        btnSync.setBackground(theme.makeHeaderActionBg(this));
        btnCancel.setTextColor(0xFFFFB4AB);
        btnCancel.setBackground(theme.makeHeaderActionBg(this));

        listMessages.setBackgroundResource(
                prefs.isDarkMode() ? R.drawable.wa_wallpaper_dark : R.drawable.wa_wallpaper_light);
        inputBar.setBackgroundColor(theme.inputBarBg);
        editMessage.setBackground(theme.makeFocusablePill(this, theme.inputPillBg, theme.divider, 18f));
        editMessage.setTextColor(theme.textPrimary);
        editMessage.setHintTextColor(theme.textSecondary);
        btnSend.setBackground(theme.makeFocusableCircle(this, theme.accentGreen));

        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void updateHeaderStatus(boolean busy, String text) {
        if (busy) {
            txtStatus.setText((text != null && !text.isEmpty()) ? text : "שולח...");
            btnSync.setVisibility(View.GONE);
            btnCancel.setVisibility(View.VISIBLE);
        } else {
            txtStatus.setText((text != null && !text.isEmpty()) ? text : getString(R.string.status_online));
            btnSync.setVisibility(View.VISIBLE);
            btnCancel.setVisibility(View.GONE);
        }
    }

    private void sendTypedMessage() {
        String text = editMessage.getText().toString().trim();
        if (text.isEmpty()) {
            return;
        }
        if (transport.isBusy()) {
            Toast.makeText(this, "המתן לסיום הפעולה הנוכחית", Toast.LENGTH_SHORT).show();
            return;
        }
        editMessage.setText("");
        transport.sendMessage(peerPhone, text, -1L, ChatRoomActivity.class);
        reloadMessages();
    }

    private void reloadMessages() {
        messages.clear();
        messages.addAll(db.getMessages(peerPhone));
        db.clearUnread(peerPhone);
        if (adapter != null) {
            adapter.notifyDataSetChanged();
            if (!messages.isEmpty()) {
                listMessages.setSelection(messages.size() - 1);
            }
        }
    }

    private final class MessagesAdapter extends BaseAdapter {
        private static final int TYPE_IN = 0;
        private static final int TYPE_OUT = 1;
        private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);

        @Override
        public int getCount() {
            return messages.size();
        }

        @Override
        public Object getItem(int position) {
            return messages.get(position);
        }

        @Override
        public long getItemId(int position) {
            return messages.get(position).id;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return messages.get(position).outgoing ? TYPE_OUT : TYPE_IN;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ChatDatabase.MessageRow msg = messages.get(position);
            WaTheme t = theme != null ? theme : WaTheme.of(false);
            String timeStr = timeFmt.format(new Date(msg.ts));

            if (msg.outgoing) {
                View v = convertView;
                if (v == null) {
                    v = LayoutInflater.from(ChatRoomActivity.this).inflate(R.layout.item_wa_out, parent, false);
                }
                View bubble = v.findViewById(R.id.wa_out_bubble);
                TextView txtBody = (TextView) v.findViewById(R.id.txt_wa_out_body);
                TextView txtTime = (TextView) v.findViewById(R.id.txt_wa_out_time);
                TextView txtTick = (TextView) v.findViewById(R.id.txt_wa_out_tick);

                bubble.setBackground(t.makeBubble(ChatRoomActivity.this, true));
                txtBody.setText(msg.body);
                txtBody.setTextColor(t.textPrimary);
                txtTime.setText(timeStr);
                txtTime.setTextColor(t.textTime);

                if (msg.status == ChatDatabase.STATUS_DELIVERED) {
                    txtTick.setText("✓✓");
                    txtTick.setTextColor(t.tickDelivered);
                } else if (msg.status == ChatDatabase.STATUS_SENT) {
                    txtTick.setText("✓");
                    txtTick.setTextColor(t.tickSent);
                } else if (msg.status == ChatDatabase.STATUS_FAILED) {
                    txtTick.setText("!");
                    txtTick.setTextColor(t.tickFailed);
                } else {
                    txtTick.setText("◔");
                    txtTick.setTextColor(t.tickSent);
                }
                return v;
            } else {
                View v = convertView;
                if (v == null) {
                    v = LayoutInflater.from(ChatRoomActivity.this).inflate(R.layout.item_wa_in, parent, false);
                }
                View bubble = v.findViewById(R.id.wa_in_bubble);
                TextView txtBody = (TextView) v.findViewById(R.id.txt_wa_in_body);
                TextView txtTime = (TextView) v.findViewById(R.id.txt_wa_in_time);

                bubble.setBackground(t.makeBubble(ChatRoomActivity.this, false));
                txtBody.setText(msg.body);
                txtBody.setTextColor(t.textPrimary);
                txtTime.setText(timeStr);
                txtTime.setTextColor(t.textTime);
                return v;
            }
        }
    }
}
