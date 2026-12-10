package com.geminiqin.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaRecorder;

/**
 * SharedPreferences wrapper for GeminiQin v2.0+:
 *   - Default Yemot number 0772224568, extension 1,1 (clean GeminiQin DTMF API)
 *   - Default Ad Delay: 24s (measured Yemot post-key-1 commercial length), auto-skipped
 *     for 15 minutes after a successful call for fast Wi-Fi-like follow-up turns
 *   - Stealth Mode ON by default (no dialer shown, earpiece muted, auto-hangup)
 *   - Gemini 4 Hydrogen Thinking Level: LOW ('3'), MEDIUM ('4'), HIGH ('5')
 *   - Light/Dark theme persistence
 */
public final class AppPrefs {

    private static final String PREFS_NAME = "geminiqin_prefs";
    private static final String KEY_PREFS_VERSION = "prefs_version";
    private static final int CURRENT_PREFS_VERSION = 7;

    private static final String KEY_PHONE = "yemot_phone";
    private static final String KEY_EXT_PATH = "extension_path";
    private static final String KEY_AD_DELAY_SEC = "ad_delay_sec";
    private static final String KEY_REPLY_MODE = "reply_mode";
    private static final String KEY_THINKING_LEVEL = "thinking_level";
    private static final String KEY_AUDIO_SOURCE = "audio_source";
    private static final String KEY_DARK_MODE = "dark_mode";
    private static final String KEY_STEALTH_MODE = "stealth_mode";
    private static final String KEY_LAST_SUCCESS_MS = "last_success_ms";
    private static final String KEY_PENDING_RESET = "pending_server_reset";

    public static final int THINKING_LOW = 0;    // Mode '3' — מהיר
    public static final int THINKING_MEDIUM = 1; // Mode '4' — מאוזן
    public static final int THINKING_HIGH = 2;   // Mode '5' — עמוק

    public static final String DEFAULT_PHONE = DtmfCodec.DEFAULT_PHONE; // 0772224568
    public static final String DEFAULT_EXT_PATH = DtmfCodec.DEFAULT_EXTENSION_PATH; // 1,1
    public static final int DEFAULT_AD_DELAY_SEC = 24; // Measured 23s Yemot ad after pressing 1
    public static final int FAST_FOLLOWUP_DELAY_SEC = 4; // Within 15 min, Yemot skips the ad!
    public static final long AD_CACHE_WINDOW_MS = 14L * 60L * 1000L; // 14 minutes
    public static final char DEFAULT_REPLY_MODE = DtmfCodec.MODE_DTMF_TEXT; // '3'
    public static final int DEFAULT_THINKING_LEVEL = THINKING_LOW;
    public static final int DEFAULT_AUDIO_SOURCE = MediaRecorder.AudioSource.VOICE_CALL;
    public static final boolean DEFAULT_DARK_MODE = false;
    public static final boolean DEFAULT_STEALTH_MODE = true;

    private final SharedPreferences prefs;

    public AppPrefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        migrateIfNeeded();
    }

    private void migrateIfNeeded() {
        int ver = prefs.getInt(KEY_PREFS_VERSION, 0);
        if (ver < CURRENT_PREFS_VERSION) {
            boolean keepDark = prefs.getBoolean(KEY_DARK_MODE, DEFAULT_DARK_MODE);
            prefs.edit()
                    .putString(KEY_PHONE, DEFAULT_PHONE)
                    .putString(KEY_EXT_PATH, DEFAULT_EXT_PATH)
                    .putInt(KEY_AD_DELAY_SEC, DEFAULT_AD_DELAY_SEC)
                    .putString(KEY_REPLY_MODE, String.valueOf(DEFAULT_REPLY_MODE))
                    .putInt(KEY_THINKING_LEVEL, DEFAULT_THINKING_LEVEL)
                    .putInt(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE)
                    .putBoolean(KEY_DARK_MODE, keepDark)
                    .putBoolean(KEY_STEALTH_MODE, DEFAULT_STEALTH_MODE)
                    .putLong(KEY_LAST_SUCCESS_MS, 0L)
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

    public int getAdDelaySeconds() {
        return prefs.getInt(KEY_AD_DELAY_SEC, DEFAULT_AD_DELAY_SEC);
    }

    public boolean isStealthMode() {
        return prefs.getBoolean(KEY_STEALTH_MODE, DEFAULT_STEALTH_MODE);
    }

    public void setStealthMode(boolean stealth) {
        prefs.edit().putBoolean(KEY_STEALTH_MODE, stealth).apply();
    }

    public boolean canUseFastAdSkip() {
        long last = prefs.getLong(KEY_LAST_SUCCESS_MS, 0L);
        return last > 0L && (System.currentTimeMillis() - last) < AD_CACHE_WINDOW_MS;
    }

    public void markCallSucceeded() {
        prefs.edit().putLong(KEY_LAST_SUCCESS_MS, System.currentTimeMillis()).apply();
    }

    public void clearAdCache() {
        prefs.edit().putLong(KEY_LAST_SUCCESS_MS, 0L).apply();
    }

    public void requestServerReset() {
        prefs.edit().putBoolean(KEY_PENDING_RESET, true).apply();
    }

    public boolean consumePendingServerReset() {
        boolean pending = prefs.getBoolean(KEY_PENDING_RESET, false);
        if (pending) {
            prefs.edit().putBoolean(KEY_PENDING_RESET, false).apply();
        }
        return pending;
    }

    public char getReplyMode() {
        String s = prefs.getString(KEY_REPLY_MODE, String.valueOf(DEFAULT_REPLY_MODE));
        if (s != null && s.length() > 0) {
            char c = s.charAt(0);
            if (DtmfCodec.isValidMode(c)) {
                return c;
            }
        }
        return DEFAULT_REPLY_MODE;
    }

    public char getEffectiveMode() {
        char base = getReplyMode();
        if (base == DtmfCodec.MODE_VOICE || base == DtmfCodec.MODE_FSK) {
            return base;
        }
        int level = getThinkingLevel();
        if (level == THINKING_HIGH) return DtmfCodec.MODE_DTMF_HIGH;
        if (level == THINKING_MEDIUM) return DtmfCodec.MODE_DTMF_MEDIUM;
        return DtmfCodec.MODE_DTMF_TEXT;
    }

    public int getThinkingLevel() {
        int val = prefs.getInt(KEY_THINKING_LEVEL, DEFAULT_THINKING_LEVEL);
        return Math.max(THINKING_LOW, Math.min(THINKING_HIGH, val));
    }

    public void setThinkingLevel(int level) {
        int clamped = Math.max(THINKING_LOW, Math.min(THINKING_HIGH, level));
        prefs.edit().putInt(KEY_THINKING_LEVEL, clamped).apply();
    }

    public int getAudioSource() {
        return prefs.getInt(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE);
    }

    public boolean isDarkMode() {
        return prefs.getBoolean(KEY_DARK_MODE, DEFAULT_DARK_MODE);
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
            int adDelaySec,
            char replyMode,
            int thinkingLevel,
            int audioSource,
            boolean darkMode,
            boolean stealthMode) {
        String cleanPhone = (phone == null || phone.trim().isEmpty()) ? DEFAULT_PHONE : phone.trim();
        String cleanExt = extPath == null ? "" : extPath.trim();
        int clampedDelay = Math.max(2, Math.min(60, adDelaySec));
        int clampedThink = Math.max(THINKING_LOW, Math.min(THINKING_HIGH, thinkingLevel));

        prefs.edit()
                .putString(KEY_PHONE, cleanPhone)
                .putString(KEY_EXT_PATH, cleanExt)
                .putInt(KEY_AD_DELAY_SEC, clampedDelay)
                .putString(KEY_REPLY_MODE, String.valueOf(replyMode))
                .putInt(KEY_THINKING_LEVEL, clampedThink)
                .putInt(KEY_AUDIO_SOURCE, audioSource)
                .putBoolean(KEY_DARK_MODE, darkMode)
                .putBoolean(KEY_STEALTH_MODE, stealthMode)
                .putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION)
                .apply();
    }
}
