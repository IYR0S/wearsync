package com.geminiqin.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaRecorder;

/**
 * SharedPreferences wrapper with hardcoded pre-configured defaults for Xiaomi Qin 1s+,
 * automatic migration to clean-dial + in-call DTMF for 1,1 (Gemini Deep),
 * and Light/Dark theme persistence.
 */
public final class AppPrefs {

    private static final String PREFS_NAME = "geminiqin_prefs";
    private static final String KEY_PREFS_VERSION = "prefs_version";
    private static final int CURRENT_PREFS_VERSION = 3;

    private static final String KEY_PHONE = "yemot_phone";
    private static final String KEY_EXT_PATH = "extension_path";
    private static final String KEY_INITIAL_PAUSES = "initial_pauses";
    private static final String KEY_REPLY_MODE = "reply_mode";
    private static final String KEY_AUDIO_SOURCE = "audio_source";
    private static final String KEY_DARK_MODE = "dark_mode";
    private static final String KEY_IN_CALL_DTMF = "in_call_dtmf";

    public static final String DEFAULT_PHONE = DtmfCodec.DEFAULT_PHONE; // 0772224568
    public static final String DEFAULT_EXT_PATH = DtmfCodec.DEFAULT_EXTENSION_PATH; // 1,1
    public static final int DEFAULT_INITIAL_PAUSES = DtmfCodec.DEFAULT_INITIAL_PAUSES; // 2
    public static final char DEFAULT_REPLY_MODE = DtmfCodec.MODE_VOICE; // '1' (1,1 Gemini Deep)
    public static final int DEFAULT_AUDIO_SOURCE = MediaRecorder.AudioSource.VOICE_CALL;
    public static final boolean DEFAULT_DARK_MODE = true;
    public static final boolean DEFAULT_IN_CALL_DTMF = true;

    private final SharedPreferences prefs;

    public AppPrefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        migrateIfNeeded();
    }

    private void migrateIfNeeded() {
        int ver = prefs.getInt(KEY_PREFS_VERSION, 0);
        if (ver < CURRENT_PREFS_VERSION) {
            prefs.edit()
                    .putString(KEY_PHONE, DEFAULT_PHONE)
                    .putString(KEY_EXT_PATH, DEFAULT_EXT_PATH)
                    .putInt(KEY_INITIAL_PAUSES, DEFAULT_INITIAL_PAUSES)
                    .putString(KEY_REPLY_MODE, String.valueOf(DEFAULT_REPLY_MODE))
                    .putInt(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE)
                    .putBoolean(KEY_IN_CALL_DTMF, DEFAULT_IN_CALL_DTMF)
                    .putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION)
                    .apply();
        }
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

    public boolean isDarkMode() {
        return prefs.getBoolean(KEY_DARK_MODE, DEFAULT_DARK_MODE);
    }

    public boolean useInCallDtmf() {
        return prefs.getBoolean(KEY_IN_CALL_DTMF, DEFAULT_IN_CALL_DTMF);
    }

    public void setDarkMode(boolean darkMode) {
        prefs.edit().putBoolean(KEY_DARK_MODE, darkMode).apply();
    }

    public void setReplyMode(char mode) {
        prefs.edit().putString(KEY_REPLY_MODE, String.valueOf(mode)).apply();
    }

    public void saveAll(
            String phone,
            String extPath,
            int initialPauses,
            char replyMode,
            int audioSource,
            boolean darkMode) {
        String cleanPhone = (phone == null || phone.trim().isEmpty()) ? DEFAULT_PHONE : phone.trim();
        String cleanExt = extPath == null ? "" : extPath.trim();
        int pauses = Math.max(0, Math.min(10, initialPauses));

        prefs.edit()
                .putString(KEY_PHONE, cleanPhone)
                .putString(KEY_EXT_PATH, cleanExt)
                .putInt(KEY_INITIAL_PAUSES, pauses)
                .putString(KEY_REPLY_MODE, String.valueOf(replyMode))
                .putInt(KEY_AUDIO_SOURCE, audioSource)
                .putBoolean(KEY_DARK_MODE, darkMode)
                .putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION)
                .apply();
    }
}
