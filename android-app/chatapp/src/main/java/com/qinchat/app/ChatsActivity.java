package com.qinchat.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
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
 * Authentic WhatsApp Main Screen (Chats + Synced Device Contacts Tab + Green FAB)
 * for Xiaomi Qin 1s+ (Android 4.4.4 KitKat).
 */
public final class ChatsActivity extends Activity {

    private static final int TAB_CHATS = 0;
    private static final int TAB_CONTACTS = 1;

    private ChatPrefs prefs;
    private ChatDatabase db;
    private ChatTransportManager transport;
    private WaTheme theme;

    private FrameLayout rootLayout;
    private LinearLayout headerLayout;
    private LinearLayout tabBarLayout;
    private TextView txtTitle;
    private TextView btnSync;
    private TextView btnSettings;

    private LinearLayout tabChatsBtn;
    private LinearLayout tabContactsBtn;
    private TextView txtTabChats;
    private TextView txtTabContacts;
    private View indTabChats;
    private View indTabContacts;

    private LinearLayout statusStrip;
    private TextView txtStatusStrip;
    private TextView btnCancelSync;
    private ListView listChats;
    private ListView listDeviceContacts;
    private WaFabView fabNewChat;

    private int activeTab = TAB_CHATS;
    private final List<ChatDatabase.ContactRow> chatRows = new ArrayList<ChatDatabase.ContactRow>();
    private final List<ContactsSyncHelper.DeviceContact> deviceContacts =
            new ArrayList<ContactsSyncHelper.DeviceContact>();
    private ChatsAdapter chatsAdapter;
    private DeviceContactsAdapter deviceContactsAdapter;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver chatReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (ChatTransportManager.ACTION_CHAT_UPDATED.equals(action)) {
                reloadChats();
            } else if (ChatTransportManager.ACTION_TRANSPORT_STATUS.equals(action)) {
                boolean busy = intent.getBooleanExtra(ChatTransportManager.EXTRA_BUSY, false);
                String text = intent.getStringExtra(ChatTransportManager.EXTRA_STATUS_TEXT);
                updateStatusStrip(busy, text);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_chats);

        prefs = new ChatPrefs(this);
        db = ChatDatabase.getInstance(this);
        transport = ChatTransportManager.getInstance(this);

        VoicemailMonitorService.ensureRunning(this);
        db.ensureDefaultContact(prefs.getMyPhone());

        rootLayout = (FrameLayout) findViewById(R.id.chats_root);
        headerLayout = (LinearLayout) findViewById(R.id.chats_header);
        tabBarLayout = (LinearLayout) findViewById(R.id.wa_tab_bar);
        txtTitle = (TextView) findViewById(R.id.txt_wa_title);
        btnSync = (TextView) findViewById(R.id.btn_sync_inbox);
        btnSettings = (TextView) findViewById(R.id.btn_open_settings);

        tabChatsBtn = (LinearLayout) findViewById(R.id.tab_chats_btn);
        tabContactsBtn = (LinearLayout) findViewById(R.id.tab_contacts_btn);
        txtTabChats = (TextView) findViewById(R.id.txt_tab_chats);
        txtTabContacts = (TextView) findViewById(R.id.txt_tab_contacts);
        indTabChats = findViewById(R.id.ind_tab_chats);
        indTabContacts = findViewById(R.id.ind_tab_contacts);

        statusStrip = (LinearLayout) findViewById(R.id.status_strip);
        txtStatusStrip = (TextView) findViewById(R.id.txt_status_strip);
        btnCancelSync = (TextView) findViewById(R.id.btn_cancel_sync);
        listChats = (ListView) findViewById(R.id.list_chats);
        listDeviceContacts = (ListView) findViewById(R.id.list_device_contacts);
        fabNewChat = (WaFabView) findViewById(R.id.fab_new_chat);

        chatsAdapter = new ChatsAdapter();
        listChats.setAdapter(chatsAdapter);

        deviceContactsAdapter = new DeviceContactsAdapter();
        listDeviceContacts.setAdapter(deviceContactsAdapter);

        listChats.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < chatRows.size()) {
                    openChatRoom(chatRows.get(position));
                }
            }
        });

        listDeviceContacts.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position == 0) {
                    showManualAddContactDialog();
                    return;
                }
                int idx = position - 1;
                if (idx >= 0 && idx < deviceContacts.size()) {
                    ContactsSyncHelper.DeviceContact picked = deviceContacts.get(idx);
                    db.upsertContact(picked.phone, picked.name);
                    reloadChats();
                    ChatDatabase.ContactRow row = db.getContact(picked.phone);
                    if (row != null) {
                        switchTab(TAB_CHATS);
                        openChatRoom(row);
                    }
                }
            }
        });

        tabChatsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_CHATS);
            }
        });

        tabContactsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_CONTACTS);
            }
        });

        fabNewChat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_CONTACTS);
            }
        });

        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerInboxSync();
            }
        });

        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });

        btnCancelSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                transport.cancelCurrentOperation();
            }
        });

        applyTheme();
        switchTab(TAB_CHATS);
        reloadChats();
        syncDeviceContactsInBackground();
    }

    private void syncDeviceContactsInBackground() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<ContactsSyncHelper.DeviceContact> loaded =
                        ContactsSyncHelper.loadDeviceContacts(ChatsActivity.this);
                ContactsSyncHelper.syncNamesIntoDatabase(ChatsActivity.this, db, false);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        deviceContacts.clear();
                        deviceContacts.addAll(loaded);
                        txtTabContacts.setText(loaded.isEmpty()
                                ? "אנשי קשר"
                                : "אנשי קשר (" + loaded.size() + ")");
                        deviceContactsAdapter.notifyDataSetChanged();
                        reloadChats();
                    }
                });
            }
        }, "QinChat-ContactsSync").start();
    }

    private void switchTab(int tab) {
        activeTab = tab;
        boolean isChats = (tab == TAB_CHATS);
        listChats.setVisibility(isChats ? View.VISIBLE : View.GONE);
        listDeviceContacts.setVisibility(isChats ? View.GONE : View.VISIBLE);
        fabNewChat.setVisibility(isChats ? View.VISIBLE : View.GONE);
        updateTabAppearance();
        if (!isChats && deviceContacts.isEmpty()) {
            syncDeviceContactsInBackground();
        }
    }

    private void updateTabAppearance() {
        if (theme == null) return;
        boolean isChats = (activeTab == TAB_CHATS);
        int activeText = theme.dark ? theme.accentGreen : 0xFFFFFFFF;
        int inactiveText = theme.dark ? 0xFF8696A0 : 0xB3FFFFFF;
        int indColor = theme.dark ? theme.accentGreen : 0xFFFFFFFF;

        txtTabChats.setTextColor(isChats ? activeText : inactiveText);
        txtTabContacts.setTextColor(isChats ? inactiveText : activeText);
        indTabChats.setBackgroundColor(isChats ? indColor : 0x00000000);
        indTabContacts.setBackgroundColor(isChats ? 0x00000000 : indColor);
    }

    @Override
    protected void onResume() {
        super.onResume();
        db.ensureDefaultContact(prefs.getMyPhone());
        applyTheme();
        reloadChats();
        updateStatusStrip(transport.isBusy(), transport.getCurrentStatusText());

        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(ChatTransportManager.ACTION_CHAT_UPDATED);
            filter.addAction(ChatTransportManager.ACTION_TRANSPORT_STATUS);
            registerReceiver(chatReceiver, filter);
            receiverRegistered = true;
        }
    }

    @Override
    protected void onPause() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(chatReceiver);
            } catch (Throwable ignored) {
            }
            receiverRegistered = false;
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (activeTab == TAB_CONTACTS) {
            switchTab(TAB_CHATS);
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            openSettings();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_STAR) {
            triggerInboxSync();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_POUND) {
            prefs.setDarkMode(!prefs.isDarkMode());
            applyTheme();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void applyTheme() {
        theme = WaTheme.of(prefs.isDarkMode());
        rootLayout.setBackgroundColor(theme.listBg);
        headerLayout.setBackgroundColor(theme.headerBg);
        tabBarLayout.setBackgroundColor(theme.headerBg);
        txtTitle.setTextColor(theme.headerText);

        btnSync.setTextColor(theme.headerText);
        btnSync.setBackground(theme.makeHeaderActionBg(this));
        btnSettings.setTextColor(theme.headerText);
        btnSettings.setBackground(theme.makeHeaderActionBg(this));

        tabChatsBtn.setBackground(theme.makeHeaderActionBg(this));
        tabContactsBtn.setBackground(theme.makeHeaderActionBg(this));
        updateTabAppearance();

        statusStrip.setBackgroundColor(theme.statusBannerBg);
        txtStatusStrip.setTextColor(theme.textPrimary);
        btnCancelSync.setTextColor(theme.tickFailed);
        btnCancelSync.setBackground(theme.makeHeaderActionBg(this));

        ColorDrawable div = new ColorDrawable(theme.divider);
        int divH = WaTheme.dp(this, 1);
        listChats.setBackgroundColor(theme.listBg);
        listChats.setDivider(div);
        listChats.setDividerHeight(divH);

        listDeviceContacts.setBackgroundColor(theme.listBg);
        listDeviceContacts.setDivider(div);
        listDeviceContacts.setDividerHeight(divH);

        fabNewChat.setFillColor(theme.accentGreen);

        if (chatsAdapter != null) chatsAdapter.notifyDataSetChanged();
        if (deviceContactsAdapter != null) deviceContactsAdapter.notifyDataSetChanged();
    }

    private void reloadChats() {
        chatRows.clear();
        chatRows.addAll(db.getContacts());
        if (chatsAdapter != null) {
            chatsAdapter.notifyDataSetChanged();
        }
    }

    private void updateStatusStrip(boolean busy, String text) {
        if (busy) {
            statusStrip.setVisibility(View.VISIBLE);
            txtStatusStrip.setText((text != null && !text.isEmpty()) ? text : "מסנכרן...");
            btnCancelSync.setVisibility(View.VISIBLE);
        } else if (text != null && !text.isEmpty()) {
            statusStrip.setVisibility(View.VISIBLE);
            txtStatusStrip.setText(text);
            btnCancelSync.setVisibility(View.GONE);
        } else {
            statusStrip.setVisibility(View.GONE);
        }
    }

    private void triggerInboxSync() {
        if (transport.isBusy()) {
            Toast.makeText(this, "כבר מתבצע סנכרון ברקע...", Toast.LENGTH_SHORT).show();
            return;
        }
        transport.checkInbox(true, ChatsActivity.class);
    }

    private void openChatRoom(ChatDatabase.ContactRow row) {
        Intent i = new Intent(this, ChatRoomActivity.class);
        i.putExtra(ChatRoomActivity.EXTRA_PEER_PHONE, row.phone);
        i.putExtra(ChatRoomActivity.EXTRA_PEER_NAME, row.name);
        startActivity(i);
    }

    private void openSettings() {
        startActivity(new Intent(this, ChatSettingsActivity.class));
    }

    private void showManualAddContactDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = WaTheme.dp(this, 12);
        box.setPadding(pad, pad, pad, pad);

        final EditText editName = new EditText(this);
        editName.setHint(R.string.hint_contact_name);
        editName.setSingleLine(true);

        final EditText editPhone = new EditText(this);
        editPhone.setHint(R.string.hint_contact_phone);
        editPhone.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        editPhone.setSingleLine(true);

        box.addView(editName);
        box.addView(editPhone);

        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_add_contact_title)
                .setView(box)
                .setPositiveButton(R.string.action_save, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String phone = VoicemailCalc.normalizePhone(editPhone.getText().toString());
                        String name = editName.getText().toString().trim();
                        if (phone.length() < 9) {
                            Toast.makeText(ChatsActivity.this, "מספר טלפון לא תקין", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        db.upsertContact(phone, name);
                        reloadChats();
                        ChatDatabase.ContactRow row = db.getContact(phone);
                        if (row != null) {
                            switchTab(TAB_CHATS);
                            openChatRoom(row);
                        }
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private final class ChatsAdapter extends BaseAdapter {
        private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);

        @Override
        public int getCount() {
            return chatRows.size();
        }

        @Override
        public Object getItem(int position) {
            return chatRows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(ChatsActivity.this).inflate(R.layout.item_chat_row, parent, false);
            }
            ChatDatabase.ContactRow row = chatRows.get(position);
            WaTheme t = theme != null ? theme : WaTheme.of(false);

            View rowRoot = v.findViewById(R.id.row_root);
            TextView txtAvatar = (TextView) v.findViewById(R.id.txt_avatar);
            TextView txtName = (TextView) v.findViewById(R.id.txt_contact_name);
            TextView txtTime = (TextView) v.findViewById(R.id.txt_last_time);
            TextView txtLastMsg = (TextView) v.findViewById(R.id.txt_last_msg);
            TextView txtUnread = (TextView) v.findViewById(R.id.txt_unread_badge);

            rowRoot.setBackground(t.makeRowBg(ChatsActivity.this));

            String initial = (row.name != null && !row.name.isEmpty()) ? row.name.substring(0, 1) : "ח";
            txtAvatar.setText(initial);
            txtAvatar.setTextColor(0xFFFFFFFF);
            txtAvatar.setBackground(t.makeCircle(ChatsActivity.this, WaTheme.avatarColorFor(row.phone)));

            txtName.setText(row.name);
            txtName.setTextColor(t.textPrimary);

            txtTime.setText(row.lastTs > 0 ? timeFmt.format(new Date(row.lastTs)) : "");
            txtTime.setTextColor(row.unread > 0 ? t.accentGreen : t.textTime);

            txtLastMsg.setText(row.lastMsg != null ? row.lastMsg : "");
            txtLastMsg.setTextColor(t.textSecondary);

            if (row.unread > 0) {
                txtUnread.setVisibility(View.VISIBLE);
                txtUnread.setText(String.valueOf(row.unread));
                txtUnread.setTextColor(t.unreadBadgeText);
                txtUnread.setBackground(t.makePill(ChatsActivity.this, t.unreadBadgeBg, 0, 9f));
            } else {
                txtUnread.setVisibility(View.GONE);
            }
            return v;
        }
    }

    private final class DeviceContactsAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return deviceContacts.size() + 1;
        }

        @Override
        public Object getItem(int position) {
            return position == 0 ? null : deviceContacts.get(position - 1);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(ChatsActivity.this).inflate(R.layout.item_chat_row, parent, false);
            }
            WaTheme t = theme != null ? theme : WaTheme.of(false);

            View rowRoot = v.findViewById(R.id.row_root);
            TextView txtAvatar = (TextView) v.findViewById(R.id.txt_avatar);
            TextView txtName = (TextView) v.findViewById(R.id.txt_contact_name);
            TextView txtTime = (TextView) v.findViewById(R.id.txt_last_time);
            TextView txtSub = (TextView) v.findViewById(R.id.txt_last_msg);
            TextView txtUnread = (TextView) v.findViewById(R.id.txt_unread_badge);

            rowRoot.setBackground(t.makeRowBg(ChatsActivity.this));
            txtTime.setText("");
            txtUnread.setVisibility(View.GONE);

            if (position == 0) {
                txtAvatar.setText("＋");
                txtAvatar.setTextColor(0xFFFFFFFF);
                txtAvatar.setBackground(t.makeCircle(ChatsActivity.this, t.accentGreen));
                txtName.setText("איש קשר חדש");
                txtName.setTextColor(t.textPrimary);
                txtSub.setText("הוסף מספר טלפון ידנית");
                txtSub.setTextColor(t.textSecondary);
            } else {
                ContactsSyncHelper.DeviceContact dc = deviceContacts.get(position - 1);
                String initial = (dc.name != null && !dc.name.isEmpty()) ? dc.name.substring(0, 1) : "ח";
                txtAvatar.setText(initial);
                txtAvatar.setTextColor(0xFFFFFFFF);
                txtAvatar.setBackground(t.makeCircle(ChatsActivity.this, WaTheme.avatarColorFor(dc.phone)));
                txtName.setText(dc.name);
                txtName.setTextColor(t.textPrimary);
                txtSub.setText(VoicemailCalc.formatDisplayPhone(dc.phone));
                txtSub.setTextColor(t.textSecondary);
            }
            return v;
        }
    }
}
