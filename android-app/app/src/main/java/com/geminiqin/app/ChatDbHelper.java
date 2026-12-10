package com.geminiqin.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Local SQLite database persisting multiple Gemini conversations, messages, and recorded .wav paths.
 * Seamlessly migrates v1 single-chat history into Conversation #1 on upgrade.
 */
public final class ChatDbHelper extends SQLiteOpenHelper {

    public static final class Conversation {
        public final long id;
        public final String title;
        public final long updatedAt;
        public final int messageCount;

        public Conversation(long id, String title, long updatedAt, int messageCount) {
            this.id = id;
            this.title = title;
            this.updatedAt = updatedAt;
            this.messageCount = messageCount;
        }
    }

    private static final String DB_NAME = "geminiqin_chat.db";
    private static final int DB_VERSION = 2;

    private static final String TABLE_CONVERSATIONS = "conversations";
    private static final String TABLE_MESSAGES = "messages";
    private static final String COL_ID = "_id";
    private static final String COL_CONV_ID = "conv_id";
    private static final String COL_TITLE = "title";
    private static final String COL_UPDATED_AT = "updated_at";
    private static final String COL_TYPE = "msg_type";
    private static final String COL_TEXT = "text";
    private static final String COL_AUDIO_PATH = "audio_path";
    private static final String COL_DURATION = "duration_sec";
    private static final String COL_TIMESTAMP = "timestamp";

    public static final String DEFAULT_CONV_TITLE = "שיחה חדשה";

    public ChatDbHelper(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE " + TABLE_CONVERSATIONS + " ("
                        + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + COL_TITLE + " TEXT NOT NULL, "
                        + COL_UPDATED_AT + " INTEGER NOT NULL"
                        + ");"
        );
        db.execSQL(
                "CREATE TABLE " + TABLE_MESSAGES + " ("
                        + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + COL_CONV_ID + " INTEGER NOT NULL DEFAULT 1, "
                        + COL_TYPE + " INTEGER NOT NULL, "
                        + COL_TEXT + " TEXT, "
                        + COL_AUDIO_PATH + " TEXT, "
                        + COL_DURATION + " INTEGER DEFAULT 0, "
                        + COL_TIMESTAMP + " INTEGER NOT NULL"
                        + ");"
        );
        db.execSQL("CREATE INDEX idx_msg_conv ON " + TABLE_MESSAGES + "(" + COL_CONV_ID + ", " + COL_ID + ");");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL(
                    "CREATE TABLE IF NOT EXISTS " + TABLE_CONVERSATIONS + " ("
                            + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + COL_TITLE + " TEXT NOT NULL, "
                            + COL_UPDATED_AT + " INTEGER NOT NULL"
                            + ");"
            );
            try {
                db.execSQL("ALTER TABLE " + TABLE_MESSAGES + " ADD COLUMN " + COL_CONV_ID + " INTEGER NOT NULL DEFAULT 1;");
            } catch (Throwable ignored) {
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_conv ON " + TABLE_MESSAGES + "(" + COL_CONV_ID + ", " + COL_ID + ");");

            // Migrate existing messages into Conversation #1 if any exist
            Cursor c = db.rawQuery("SELECT " + COL_TEXT + ", " + COL_TIMESTAMP + " FROM " + TABLE_MESSAGES
                    + " ORDER BY " + COL_ID + " ASC LIMIT 1", null);
            try {
                if (c.moveToFirst()) {
                    String firstText = c.getString(0);
                    long ts = c.getLong(1);
                    String title = makeTitleFromPrompt(firstText);
                    ContentValues cv = new ContentValues();
                    cv.put(COL_ID, 1L);
                    cv.put(COL_TITLE, title);
                    cv.put(COL_UPDATED_AT, ts > 0 ? ts : System.currentTimeMillis());
                    db.insertWithOnConflict(TABLE_CONVERSATIONS, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                }
            } finally {
                c.close();
            }
        }
    }

    private static String makeTitleFromPrompt(String text) {
        if (text == null) return DEFAULT_CONV_TITLE;
        String clean = text.replaceAll("[\\r\\n]+", " ").trim();
        if (clean.isEmpty()) return DEFAULT_CONV_TITLE;
        if (clean.length() > 30) {
            return clean.substring(0, 30) + "…";
        }
        return clean;
    }

    public synchronized long createConversation(String initialTitle) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put(COL_TITLE, (initialTitle == null || initialTitle.trim().isEmpty())
                ? DEFAULT_CONV_TITLE : makeTitleFromPrompt(initialTitle));
        cv.put(COL_UPDATED_AT, System.currentTimeMillis());
        return db.insert(TABLE_CONVERSATIONS, null, cv);
    }

    public synchronized List<Conversation> getConversations() {
        List<Conversation> list = new ArrayList<Conversation>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT c." + COL_ID + ", c." + COL_TITLE + ", c." + COL_UPDATED_AT
                        + ", (SELECT COUNT(*) FROM " + TABLE_MESSAGES + " m WHERE m." + COL_CONV_ID + " = c." + COL_ID + ") "
                        + "FROM " + TABLE_CONVERSATIONS + " c "
                        + "ORDER BY c." + COL_UPDATED_AT + " DESC, c." + COL_ID + " DESC",
                null);
        try {
            while (c.moveToNext()) {
                list.add(new Conversation(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3)));
            }
        } finally {
            c.close();
        }
        return list;
    }

    public synchronized long getMostRecentConversationId() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(
                TABLE_CONVERSATIONS,
                new String[]{COL_ID},
                null, null, null, null,
                COL_UPDATED_AT + " DESC, " + COL_ID + " DESC",
                "1");
        try {
            if (c.moveToFirst()) {
                return c.getLong(0);
            }
        } finally {
            c.close();
        }
        return -1L;
    }

    public synchronized ChatMessage insertMessage(long convId, int type, String text, String audioPath, int durationSec) {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        if (convId <= 0) {
            convId = createConversation(type == ChatMessage.TYPE_USER ? text : DEFAULT_CONV_TITLE);
        }

        ContentValues cv = new ContentValues();
        cv.put(COL_CONV_ID, convId);
        cv.put(COL_TYPE, type);
        cv.put(COL_TEXT, text == null ? "" : text);
        cv.put(COL_AUDIO_PATH, audioPath);
        cv.put(COL_DURATION, durationSec);
        cv.put(COL_TIMESTAMP, now);
        long id = db.insert(TABLE_MESSAGES, null, cv);

        // Update conversation timestamp (and auto-title from first user message)
        ContentValues convCv = new ContentValues();
        convCv.put(COL_UPDATED_AT, now);
        if (type == ChatMessage.TYPE_USER && text != null && !text.trim().isEmpty()) {
            Cursor tc = db.query(TABLE_CONVERSATIONS, new String[]{COL_TITLE},
                    COL_ID + " = ?", new String[]{String.valueOf(convId)}, null, null, null);
            try {
                if (tc.moveToFirst() && DEFAULT_CONV_TITLE.equals(tc.getString(0))) {
                    convCv.put(COL_TITLE, makeTitleFromPrompt(text));
                }
            } finally {
                tc.close();
            }
        }
        db.update(TABLE_CONVERSATIONS, convCv, COL_ID + " = ?", new String[]{String.valueOf(convId)});

        return new ChatMessage(id, type, text, audioPath, durationSec, now);
    }

    public synchronized List<ChatMessage> getMessagesForConversation(long convId) {
        List<ChatMessage> list = new ArrayList<ChatMessage>();
        if (convId <= 0) return list;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(
                TABLE_MESSAGES,
                new String[]{COL_ID, COL_TYPE, COL_TEXT, COL_AUDIO_PATH, COL_DURATION, COL_TIMESTAMP},
                COL_CONV_ID + " = ?",
                new String[]{String.valueOf(convId)},
                null, null,
                COL_ID + " ASC"
        );
        try {
            while (c.moveToNext()) {
                list.add(new ChatMessage(
                        c.getLong(0), c.getInt(1), c.getString(2),
                        c.getString(3), c.getInt(4), c.getLong(5)));
            }
        } finally {
            c.close();
        }
        return list;
    }

    public synchronized void deleteConversation(long convId) {
        if (convId <= 0) return;
        List<ChatMessage> msgs = getMessagesForConversation(convId);
        for (ChatMessage msg : msgs) {
            if (msg.audioPath != null && !msg.audioPath.isEmpty()) {
                File f = new File(msg.audioPath);
                if (f.exists()) f.delete();
            }
        }
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TABLE_MESSAGES, COL_CONV_ID + " = ?", new String[]{String.valueOf(convId)});
        db.delete(TABLE_CONVERSATIONS, COL_ID + " = ?", new String[]{String.valueOf(convId)});
    }

    public synchronized void clearAllMessages() {
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.query(TABLE_MESSAGES, new String[]{COL_AUDIO_PATH}, null, null, null, null, null);
        try {
            while (c.moveToNext()) {
                String p = c.getString(0);
                if (p != null && !p.isEmpty()) {
                    File f = new File(p);
                    if (f.exists()) f.delete();
                }
            }
        } finally {
            c.close();
        }
        db.delete(TABLE_MESSAGES, null, null);
        db.delete(TABLE_CONVERSATIONS, null, null);
    }
}
