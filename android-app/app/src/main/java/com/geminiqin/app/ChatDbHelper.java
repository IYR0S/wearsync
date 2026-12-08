package com.geminiqin.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public class ChatDbHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "gemini_qin.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE_MESSAGES = "messages";

    public ChatDbHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE " + TABLE_MESSAGES + " (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                        "type INTEGER NOT NULL," +
                        "text TEXT," +
                        "audio_path TEXT," +
                        "duration_sec INTEGER DEFAULT 0," +
                        "timestamp INTEGER NOT NULL" +
                        ")"
        );
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_MESSAGES);
        onCreate(db);
    }

    public long insertMessage(int type, String text, String audioPath, int durationSec) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("type", type);
        cv.put("text", text);
        cv.put("audio_path", audioPath);
        cv.put("duration_sec", durationSec);
        cv.put("timestamp", System.currentTimeMillis());
        return db.insert(TABLE_MESSAGES, null, cv);
    }

    public void updateMessage(long id, int type, String text, String audioPath, int durationSec) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("type", type);
        cv.put("text", text);
        cv.put("audio_path", audioPath);
        cv.put("duration_sec", durationSec);
        db.update(TABLE_MESSAGES, cv, "id = ?", new String[]{String.valueOf(id)});
    }

    public List<ChatMessage> getAllMessages() {
        List<ChatMessage> list = new ArrayList<ChatMessage>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(TABLE_MESSAGES, null, null, null, null, null, "id ASC");
        try {
            while (c.moveToNext()) {
                list.add(new ChatMessage(
                        c.getLong(0),
                        c.getInt(1),
                        c.getString(2),
                        c.getString(3),
                        c.getInt(4),
                        c.getLong(5)
                ));
            }
        } finally {
            c.close();
        }
        return list;
    }

    public void clearAll() {
        getWritableDatabase().delete(TABLE_MESSAGES, null, null);
    }
}
