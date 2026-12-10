package com.geminiqin.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaRecorder;

/**
 * SharedPreferences wrapper with hardcoded pre-configured defaults for Xiaomi Qin 1s+.
 */
public final class AppPrefs {

    private static final String PREFS_NAME = "geminiqin_prefs";

    private static final String KEY_PHONE = "yemot_phone";
    private static final String KEY_EXT_PATH = "extension_path";
    private static final String KEY_INITIAL_PAUSES = "initial_pauses";
    private static final String KEY_REPLY_MODE = "reply_mode";
    private static final String KEY_AUDIO_SOURCE = "audio_source";

    public static final String DEFAULT_PHONE = DtmfCodec.DEFAULT_PHONE; // 0772224568
    public static final String DEFAULT_EXT_PATH = DtmfCodec.DEFAULT_EXTENSION_PATH; // 1,1
    public static final int DEFAULT_INITIAL_PAUSES = DtmfCodec.DEFAULT_INITIAL_PAUSES; // 2
    public static final char DEFAULT_REPLY_MODE = DtmfCodec.MODE_VOICE; // '1' (1,1 Gemini Deep)
    public static final int DEFAULT_AUDIO_SOURCE = MediaRecorder.AudioSource.VOICE_CALL;

    private final SharedPreferences prefs;

    public AppPrefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getPhone() {
        return prefs.getString(KEY_PHONE, DEFAULT_PHONE);
    }

    public String getExtensionPath() {
        return prefs.getString(KEY_EXT_PATH, DEFAULT_EXT_PATH);
    }

    public int getInitialPauses() {
        return prefs.getInt(KEY_INITIAL_PAUSES, DEFAULT_INITIAL_PAUSES);
    }

    public char getReplyMode() {
        String s = prefs.getString(KEY_REPLY_MODE, String.valueOf(DEFAULT_REPLY_MODE));
        if (s != null && s.length() > 0) {
            char c = s.charAt(0);
            if (c == DtmfCodec.MODE_VOICE || c == DtmfCodec.MODE_FSK || c == DtmfCodec.MODE_DTMF_TEXT) {
                return c;
            }
        }
        return DEFAULT_REPLY_MODE;
    }

    public int getAudioSource() {
        return prefs.getInt(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE);
    }

    public void setReplyMode(char mode) {
        prefs.edit().putString(KEY_REPLY_MODE, String.valueOf(mode)).apply();
    }

    public void saveAll(String phone, String extPath, int initialPauses, char replyMode, int audioSource) {
        String cleanPhone = (phone == null || phone.trim().isEmpty()) ? DEFAULT_PHONE : phone.trim();
        String cleanExt = extPath == null ? "" : extPath.trim();
        int pauses = Math.max(0, Math.min(10, initialPauses));

        prefs.edit()
                .putString(KEY_PHONE, cleanPhone)
                .putString(KEY_EXT_PATH, cleanExt)
                .putInt(KEY_INITIAL_PAUSES, pauses)
                .putString(KEY_REPLY_MODE, String.valueOf(replyMode))
                .putInt(KEY_AUDIO_SOURCE, audioSource)
                .apply();
    }
}
