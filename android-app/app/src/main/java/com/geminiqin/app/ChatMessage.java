package com.geminiqin.app;

public class ChatMessage {
    public static final int TYPE_USER = 0;
    public static final int TYPE_GEMINI_TEXT = 1;
    public static final int TYPE_GEMINI_VOICE = 2;
    public static final int TYPE_GEMINI_STATUS = 3;

    public long id;
    public int type;
    public String text;
    public String audioPath;
    public int durationSec;
    public long timestamp;

    public ChatMessage(long id, int type, String text, String audioPath, int durationSec, long timestamp) {
        this.id = id;
        this.type = type;
        this.text = text;
        this.audioPath = audioPath;
        this.durationSec = durationSec;
        this.timestamp = timestamp;
    }

    public boolean hasAudio() {
        return audioPath != null && audioPath.length() > 0;
    }
}
