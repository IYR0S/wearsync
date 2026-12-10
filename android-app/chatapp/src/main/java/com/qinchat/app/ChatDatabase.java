package com.qinchat.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Local SQLite database for QinChat (WhatsApp FSK) storing contacts, messages,
 * unread counters, and delivery ticks (0=sending, 1=sent, 2=delivered, 3=failed).
 */
public final class ChatDatabase extends SQLiteOpenHelper {

    private static final String DB_NAME = "qinchat.db";
    private static final int DB_VERSION = 1;

    public static final int STATUS_SENDING = 0;
    public static final int STATUS_SENT = 1;
    public static final int STATUS_DELIVERED = 2;
    public static final int STATUS_FAILED = 3;

    public static final class ContactRow {
        public final String phone;
        public final String name;
        public final String lastMsg;
        public final long lastTs;
        public final int unread;

        public ContactRow(String phone, String name, String lastMsg, long lastTs, int unread) {
            this.phone = phone;
            this.name = name;
            this.lastMsg = lastMsg;
            this.lastTs = lastTs;
            this.unread = unread;
        }
    }

    public static final class MessageRow {
        public final long id;
        public final String peerPhone;
        public final boolean outgoing;
        public final String body;
        public final long ts;
        public final int status;
        public final int transport;

        public MessageRow(long id, String peerPhone, boolean outgoing, String body, long ts, int status, int transport) {
            this.id = id;
            this.peerPhone = peerPhone;
            this.outgoing = outgoing;
            this.body = body;
            this.ts = ts;
            this.status = status;
            this.transport = transport;
        }
    }

    private static ChatDatabase instance;

    public static synchronized ChatDatabase getInstance(Context context) {
        if (instance == null) {
            instance = new ChatDatabase(context.getApplicationContext());
        }
        return instance;
    }

    private ChatDatabase(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE contacts ("
                + "phone TEXT PRIMARY KEY, "
                + "name TEXT NOT NULL, "
                + "last_msg TEXT NOT NULL DEFAULT '', "
                + "last_ts INTEGER NOT NULL DEFAULT 0, "
                + "unread INTEGER NOT NULL DEFAULT 0)");

        db.execSQL("CREATE TABLE messages ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "peer_phone TEXT NOT NULL, "
                + "outgoing INTEGER NOT NULL, "
                + "body TEXT NOT NULL, "
                + "ts INTEGER NOT NULL, "
                + "status INTEGER NOT NULL, "
                + "transport INTEGER NOT NULL DEFAULT 0)");

        db.execSQL("CREATE INDEX idx_messages_peer ON messages(peer_phone, ts)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v1 initial schema
    }

    /**
     * Ensures the opposite default participant (050-4118442 vs 055-6736912) is pre-seeded
     * in the Chats list so the user can open a chat immediately on first launch.
     */
    public synchronized void ensureDefaultContact(String myPhone) {
        String me = VoicemailCalc.normalizePhone(myPhone);
        String peer = me.equals(VoicemailCalc.FRIEND_DEFAULT_PHONE)
                ? VoicemailCalc.MY_DEFAULT_PHONE
                : VoicemailCalc.FRIEND_DEFAULT_PHONE;
        String label = me.equals(VoicemailCalc.FRIEND_DEFAULT_PHONE)
                ? "חבר (055)"
                : "חבר (050)";

        if (getContact(peer) == null) {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("phone", peer);
            cv.put("name", label);
            cv.put("last_msg", "הקש לפתיחת שיחה ב-FSK / DTMF");
            cv.put("last_ts", System.currentTimeMillis());
            cv.put("unread", 0);
            db.insertWithOnConflict("contacts", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
        }
    }

    public synchronized ContactRow getContact(String rawPhone) {
        String phone = VoicemailCalc.normalizePhone(rawPhone);
        if (phone.isEmpty()) return null;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query("contacts",
                new String[]{"phone", "name", "last_msg", "last_ts", "unread"},
                "phone = ?", new String[]{phone}, null, null, null);
        try {
            if (c.moveToFirst()) {
                return new ContactRow(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4));
            }
            return null;
        } finally {
            c.close();
        }
    }

    public synchronized List<ContactRow> getContacts() {
        List<ContactRow> list = new ArrayList<ContactRow>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query("contacts",
                new String[]{"phone", "name", "last_msg", "last_ts", "unread"},
                null, null, null, null, "last_ts DESC");
        try {
            while (c.moveToNext()) {
                list.add(new ContactRow(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4)));
            }
        } finally {
            c.close();
        }
        return list;
    }

    public synchronized void upsertContact(String rawPhone, String name) {
        String phone = VoicemailCalc.normalizePhone(rawPhone);
        if (phone.isEmpty()) return;
        String cleanName = (name == null || name.trim().isEmpty())
                ? VoicemailCalc.formatDisplayPhone(phone) : name.trim();
        SQLiteDatabase db = getWritableDatabase();
        ContactRow existing = getContact(phone);
        if (existing == null) {
            ContentValues cv = new ContentValues();
            cv.put("phone", phone);
            cv.put("name", cleanName);
            cv.put("last_msg", "");
            cv.put("last_ts", System.currentTimeMillis());
            cv.put("unread", 0);
            db.insert("contacts", null, cv);
        } else {
            ContentValues cv = new ContentValues();
            cv.put("name", cleanName);
            db.update("contacts", cv, "phone = ?", new String[]{phone});
        }
    }

    public synchronized long insertOutgoing(String rawPeerPhone, String body, int transport) {
        String peer = VoicemailCalc.normalizePhone(rawPeerPhone);
        if (peer.isEmpty()) return -1L;
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (getContact(peer) == null) {
                ContentValues ccv = new ContentValues();
                ccv.put("phone", peer);
                ccv.put("name", VoicemailCalc.formatDisplayPhone(peer));
                ccv.put("last_msg", body);
                ccv.put("last_ts", now);
                ccv.put("unread", 0);
                db.insert("contacts", null, ccv);
            } else {
                ContentValues ucv = new ContentValues();
                ucv.put("last_msg", "אתה: " + body);
                ucv.put("last_ts", now);
                db.update("contacts", ucv, "phone = ?", new String[]{peer});
            }

            ContentValues mcv = new ContentValues();
            mcv.put("peer_phone", peer);
            mcv.put("outgoing", 1);
            mcv.put("body", body);
            mcv.put("ts", now);
            mcv.put("status", STATUS_SENDING);
            mcv.put("transport", transport);
            long id = db.insert("messages", null, mcv);
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    public synchronized void updateMessageStatus(long msgId, int status) {
        if (msgId <= 0) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("status", status);
        db.update("messages", cv, "id = ?", new String[]{String.valueOf(msgId)});
    }

    /**
     * Checks if the exact same incoming message from the same sender was already stored recently
     * (prevents duplicate notifications when carrier voicemail still retains an unread message).
     */
    public synchronized boolean isDuplicateIncoming(String rawPeerPhone, String body, long windowMs) {
        String peer = VoicemailCalc.normalizePhone(rawPeerPhone);
        if (peer.isEmpty() || body == null) return false;
        long minTs = System.currentTimeMillis() - windowMs;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query("messages",
                new String[]{"id"},
                "peer_phone = ? AND outgoing = 0 AND body = ? AND ts >= ?",
                new String[]{peer, body, String.valueOf(minTs)},
                null, null, "id DESC", "1");
        try {
            return c.moveToFirst();
        } finally {
            c.close();
        }
    }

    public synchronized long insertIncoming(String rawPeerPhone, String body, int transport, boolean markRead) {
        String peer = VoicemailCalc.normalizePhone(rawPeerPhone);
        if (peer.isEmpty()) peer = VoicemailCalc.FRIEND_DEFAULT_PHONE;
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContactRow existing = getContact(peer);
            if (existing == null) {
                ContentValues ccv = new ContentValues();
                ccv.put("phone", peer);
                ccv.put("name", VoicemailCalc.formatDisplayPhone(peer));
                ccv.put("last_msg", body);
                ccv.put("last_ts", now);
                ccv.put("unread", markRead ? 0 : 1);
                db.insert("contacts", null, ccv);
            } else {
                ContentValues ucv = new ContentValues();
                ucv.put("last_msg", body);
                ucv.put("last_ts", now);
                ucv.put("unread", markRead ? 0 : (existing.unread + 1));
                db.update("contacts", ucv, "phone = ?", new String[]{peer});
            }

            ContentValues mcv = new ContentValues();
            mcv.put("peer_phone", peer);
            mcv.put("outgoing", 0);
            mcv.put("body", body);
            mcv.put("ts", now);
            mcv.put("status", STATUS_DELIVERED);
            mcv.put("transport", transport);
            long id = db.insert("messages", null, mcv);
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    public synchronized void clearUnread(String rawPeerPhone) {
        String peer = VoicemailCalc.normalizePhone(rawPeerPhone);
        if (peer.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("unread", 0);
        db.update("contacts", cv, "phone = ?", new String[]{peer});
    }

    public synchronized List<MessageRow> getMessages(String rawPeerPhone) {
        List<MessageRow> list = new ArrayList<MessageRow>();
        String peer = VoicemailCalc.normalizePhone(rawPeerPhone);
        if (peer.isEmpty()) return list;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query("messages",
                new String[]{"id", "peer_phone", "outgoing", "body", "ts", "status", "transport"},
                "peer_phone = ?", new String[]{peer}, null, null, "ts ASC, id ASC");
        try {
            while (c.moveToNext()) {
                list.add(new MessageRow(
                        c.getLong(0),
                        c.getString(1),
                        c.getInt(2) == 1,
                        c.getString(3),
                        c.getLong(4),
                        c.getInt(5),
                        c.getInt(6)));
            }
        } finally {
            c.close();
        }
        return list;
    }

    public synchronized void clearChat(String rawPeerPhone) {
        String peer = VoicemailCalc.normalizePhone(rawPeerPhone);
        if (peer.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("messages", "peer_phone = ?", new String[]{peer});
            ContentValues cv = new ContentValues();
            cv.put("last_msg", "");
            cv.put("unread", 0);
            db.update("contacts", cv, "phone = ?", new String[]{peer});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
