package com.geminiqin.app;

/**
 * Represents a single message in the GeminiQin chat stream.
 */
public final class ChatMessage {

    public static final int TYPE_USER = 0;
    public static final int TYPE_AI_TEXT = 1;
    public static final int TYPE_AI_VOICE = 2;

    public final long id;
    public final int type;
    public final String text;
    public final String audioPath;
    public final int durationSec;
    public final long timestamp;

    public ChatMessage(
            long id,
            int type,
            String text,
            String audioPath,
            int durationSec,
            long timestamp) {
        this.id = id;
        this.type = type;
        this.text = text == null ? "" : text;
        this.audioPath = audioPath;
        this.durationSec = durationSec;
        this.timestamp = timestamp;
    }

    public boolean isVoice() {
        return type == TYPE_AI_VOICE && audioPath != null && !audioPath.isEmpty();
    }

    public String getFormattedDuration() {
        int secs = Math.max(0, durationSec);
        int mins = secs / 60;
        int rem = secs % 60;
        return mins + ":" + (rem < 10 ? "0" : "") + rem;
    }
}
