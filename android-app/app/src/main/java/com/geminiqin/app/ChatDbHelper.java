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
 * Local SQLite database persisting all chat messages and recorded .wav paths.
 */
public final class ChatDbHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "geminiqin_chat.db";
    private static final int DB_VERSION = 1;

    private static final String TABLE_MESSAGES = "messages";
    private static final String COL_ID = "_id";
    private static final String COL_TYPE = "msg_type";
    private static final String COL_TEXT = "text";
    private static final String COL_AUDIO_PATH = "audio_path";
    private static final String COL_DURATION = "duration_sec";
    private static final String COL_TIMESTAMP = "timestamp";

    public ChatDbHelper(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE " + TABLE_MESSAGES + " ("
                        + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + COL_TYPE + " INTEGER NOT NULL, "
                        + COL_TEXT + " TEXT, "
                        + COL_AUDIO_PATH + " TEXT, "
                        + COL_DURATION + " INTEGER DEFAULT 0, "
                        + COL_TIMESTAMP + " INTEGER NOT NULL"
                        + ");"
        );
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_MESSAGES);
        onCreate(db);
    }

    public ChatMessage insertMessage(int type, String text, String audioPath, int durationSec) {
        long now = System.currentTimeMillis();
        ContentValues cv = new ContentValues();
        cv.put(COL_TYPE, type);
        cv.put(COL_TEXT, text == null ? "" : text);
        cv.put(COL_AUDIO_PATH, audioPath);
        cv.put(COL_DURATION, durationSec);
        cv.put(COL_TIMESTAMP, now);

        SQLiteDatabase db = getWritableDatabase();
        long id = db.insert(TABLE_MESSAGES, null, cv);
        return new ChatMessage(id, type, text, audioPath, durationSec, now);
    }

    public List<ChatMessage> getAllMessages() {
        List<ChatMessage> list = new ArrayList<ChatMessage>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(
                TABLE_MESSAGES,
                new String[]{COL_ID, COL_TYPE, COL_TEXT, COL_AUDIO_PATH, COL_DURATION, COL_TIMESTAMP},
                null, null, null, null,
                COL_ID + " ASC"
        );
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                int type = c.getInt(1);
                String text = c.getString(2);
                String audioPath = c.getString(3);
                int duration = c.getInt(4);
                long ts = c.getLong(5);
                list.add(new ChatMessage(id, type, text, audioPath, duration, ts));
            }
        } finally {
            c.close();
        }
        return list;
    }

    public void clearAllMessages() {
        List<ChatMessage> existing = getAllMessages();
        for (ChatMessage msg : existing) {
            if (msg.audioPath != null && !msg.audioPath.isEmpty()) {
                File f = new File(msg.audioPath);
                if (f.exists()) {
                    f.delete();
                }
            }
        }
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TABLE_MESSAGES, null, null);
    }
}
