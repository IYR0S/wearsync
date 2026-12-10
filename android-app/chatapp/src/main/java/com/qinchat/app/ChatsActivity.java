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
 * WhatsApp-Style Chats List Activity for QinChat (Xiaomi Qin 1s+ Android 4.4.4 KitKat).
 */
public final class ChatsActivity extends Activity {

    private ChatPrefs prefs;
    private ChatDatabase db;
    private ChatTransportManager transport;
    private WaTheme theme;

    private LinearLayout rootLayout;
    private LinearLayout headerLayout;
    private TextView txtTitle;
    private TextView btnTransportBadge;
    private TextView btnSync;
    private TextView btnAdd;
    private TextView btnSettings;
    private LinearLayout statusStrip;
    private TextView txtStatusStrip;
    private TextView btnCancelSync;
    private ListView listChats;
    private TextView txtMyIdentityBar;

    private final List<ChatDatabase.ContactRow> contacts = new ArrayList<ChatDatabase.ContactRow>();
    private ChatsAdapter adapter;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver chatReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (ChatTransportManager.ACTION_CHAT_UPDATED.equals(action)) {
                reloadContacts();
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

        // Start silent background MWI / periodic inbox monitor
        VoicemailMonitorService.ensureRunning(this);
        db.ensureDefaultContact(prefs.getMyPhone());

        rootLayout = (LinearLayout) findViewById(R.id.chats_root);
        headerLayout = (LinearLayout) findViewById(R.id.chats_header);
        txtTitle = (TextView) findViewById(R.id.txt_wa_title);
        btnTransportBadge = (TextView) findViewById(R.id.btn_transport_badge);
        btnSync = (TextView) findViewById(R.id.btn_sync_inbox);
        btnAdd = (TextView) findViewById(R.id.btn_add_contact);
        btnSettings = (TextView) findViewById(R.id.btn_open_settings);
        statusStrip = (LinearLayout) findViewById(R.id.status_strip);
        txtStatusStrip = (TextView) findViewById(R.id.txt_status_strip);
        btnCancelSync = (TextView) findViewById(R.id.btn_cancel_sync);
        listChats = (ListView) findViewById(R.id.list_chats);
        txtMyIdentityBar = (TextView) findViewById(R.id.txt_my_identity_bar);

        adapter = new ChatsAdapter();
        listChats.setAdapter(adapter);

        listChats.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < contacts.size()) {
                    openChatRoom(contacts.get(position));
                }
            }
        });

        btnTransportBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });

        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerInboxSync();
            }
        });

        btnAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddContactDialog();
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
        reloadContacts();
        syncDeviceContactNamesInBackground();
    }

    private void syncDeviceContactNamesInBackground() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int updated = ContactsSyncHelper.syncNamesIntoDatabase(ChatsActivity.this, db, false);
                if (updated > 0) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            reloadContacts();
                        }
                    });
                }
            }
        }, "QinChat-ContactsSync").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        db.ensureDefaultContact(prefs.getMyPhone());
        applyTheme();
        reloadContacts();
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
        txtTitle.setTextColor(theme.headerText);

        boolean isVm = prefs.getTransportMode() == ChatPrefs.TRANSPORT_VOICEMAIL_FSK;
        btnTransportBadge.setText(isVm ? R.string.transport_badge_vm : R.string.transport_badge_silent);
        btnTransportBadge.setTextColor(theme.headerText);
        btnTransportBadge.setBackground(theme.makeFocusablePill(this, 0x26FFFFFF, 0x55FFFFFF, 10f));

        btnSync.setTextColor(theme.headerText);
        btnSync.setBackground(theme.makeHeaderActionBg(this));
        btnAdd.setTextColor(theme.headerText);
        btnAdd.setBackground(theme.makeHeaderActionBg(this));
        btnSettings.setTextColor(theme.headerText);
        btnSettings.setBackground(theme.makeHeaderActionBg(this));

        statusStrip.setBackgroundColor(theme.statusBannerBg);
        txtStatusStrip.setTextColor(theme.textPrimary);
        btnCancelSync.setTextColor(theme.tickFailed);
        btnCancelSync.setBackground(theme.makeHeaderActionBg(this));

        listChats.setBackgroundColor(theme.listBg);
        listChats.setDivider(new ColorDrawable(theme.divider));
        listChats.setDividerHeight(WaTheme.dp(this, 1));

        String myPhone = prefs.getMyPhone();
        String myVm = VoicemailCalc.computeDirectVoicemailNumber(myPhone);
        txtMyIdentityBar.setBackgroundColor(theme.dark ? 0xFF182229 : 0xFFF0F2F5);
        txtMyIdentityBar.setTextColor(theme.textSecondary);
        txtMyIdentityBar.setText("אני: " + VoicemailCalc.formatDisplayPhone(myPhone) + " | תא קולי: " + myVm);

        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void reloadContacts() {
        contacts.clear();
        contacts.addAll(db.getContacts());
        if (adapter != null) {
            adapter.notifyDataSetChanged();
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

    private void showAddContactDialog() {
        final List<ContactsSyncHelper.DeviceContact> deviceContacts =
                ContactsSyncHelper.loadDeviceContacts(this);

        if (deviceContacts.isEmpty()) {
            showManualAddContactDialog();
            return;
        }

        final String[] labels = new String[deviceContacts.size() + 2];
        labels[0] = "＋ הוסף מספר טלפון ידנית";
        labels[1] = "↻ ייבא את כל אנשי הקשר (" + deviceContacts.size() + ")";
        for (int i = 0; i < deviceContacts.size(); i++) {
            ContactsSyncHelper.DeviceContact dc = deviceContacts.get(i);
            labels[i + 2] = dc.name + "  (" + VoicemailCalc.formatDisplayPhone(dc.phone) + ")";
        }

        new AlertDialog.Builder(this)
                .setTitle("בחר איש קשר (" + deviceContacts.size() + ")")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            showManualAddContactDialog();
                        } else if (which == 1) {
                            int count = ContactsSyncHelper.syncNamesIntoDatabase(ChatsActivity.this, db, true);
                            reloadContacts();
                            Toast.makeText(ChatsActivity.this, "סונכרנו " + count + " אנשי קשר", Toast.LENGTH_SHORT).show();
                        } else {
                            ContactsSyncHelper.DeviceContact picked = deviceContacts.get(which - 2);
                            db.upsertContact(picked.phone, picked.name);
                            reloadContacts();
                            ChatDatabase.ContactRow row = db.getContact(picked.phone);
                            if (row != null) {
                                openChatRoom(row);
                            }
                        }
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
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
                        reloadContacts();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private final class ChatsAdapter extends BaseAdapter {
        private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);

        @Override
        public int getCount() {
            return contacts.size();
        }

        @Override
        public Object getItem(int position) {
            return contacts.get(position);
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
            ChatDatabase.ContactRow row = contacts.get(position);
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
            txtAvatar.setTextColor(t.avatarText);
            txtAvatar.setBackground(t.makeCircle(ChatsActivity.this, t.avatarBg));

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
}
