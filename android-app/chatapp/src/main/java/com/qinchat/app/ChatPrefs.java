package com.qinchat.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaRecorder;

/**
 * SharedPreferences for QinChat (WhatsApp FSK).
 * Supports 1-tap identity selection between:
 *   - 0556736912 (Voicemail: 151556736912)
 *   - 0504118442 (Voicemail: 151504118442)
 * and dual transport:
 *   - TRANSPORT_YEMOT_SILENT (100% silent RFC-2833 DTMF relay via 0772224568 ext 1,1 — recommended!)
 *   - TRANSPORT_VOICEMAIL_FSK (direct carrier voicemail 151... / *151 with GSM-hardened BFSK!)
 */
public final class ChatPrefs {

    private static final String PREFS_NAME = "qinchat_prefs";
    private static final String KEY_PREFS_VERSION = "prefs_version";
    private static final int CURRENT_PREFS_VERSION = 2;

    public static final int TRANSPORT_YEMOT_SILENT = 0;
    public static final int TRANSPORT_VOICEMAIL_FSK = 1;

    private static final String KEY_MY_PHONE = "my_phone";
    private static final String KEY_TRANSPORT = "transport_mode";
    private static final String KEY_YEMOT_PHONE = "yemot_phone";
    private static final String KEY_YEMOT_EXT = "yemot_ext";
    private static final String KEY_AD_DELAY_SEC = "ad_delay_sec";
    private static final String KEY_VM_GREETING_SEC = "vm_greeting_sec";
    private static final String KEY_MWI_AUTO_FETCH = "mwi_auto_fetch";
    private static final String KEY_POLL_MINUTES = "poll_minutes";
    private static final String KEY_STEALTH_MODE = "stealth_mode";
    private static final String KEY_DARK_MODE = "dark_mode";
    private static final String KEY_AUDIO_SOURCE = "audio_source";
    private static final String KEY_LAST_YEMOT_MS = "last_yemot_ms";

    public static final int DEFAULT_AD_DELAY_SEC = 24;
    public static final int FAST_AD_DELAY_SEC = 4;
    public static final long AD_CACHE_WINDOW_MS = 14L * 60L * 1000L;
    public static final int DEFAULT_VM_GREETING_SEC = 9;

    private final SharedPreferences prefs;

    public ChatPrefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getInt(KEY_PREFS_VERSION, 0) < CURRENT_PREFS_VERSION) {
            prefs.edit()
                    .putInt(KEY_TRANSPORT, TRANSPORT_VOICEMAIL_FSK)
                    .putBoolean(KEY_MWI_AUTO_FETCH, true)
                    .putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION)
                    .apply();
        }
    }

    public String getMyPhone() {
        return prefs.getString(KEY_MY_PHONE, VoicemailCalc.MY_DEFAULT_PHONE);
    }

    public int getTransportMode() {
        return prefs.getInt(KEY_TRANSPORT, TRANSPORT_VOICEMAIL_FSK);
    }

    public String getYemotPhone() {
        return prefs.getString(KEY_YEMOT_PHONE, DtmfCodec.DEFAULT_YEMOT_PHONE);
    }

    public String getYemotExt() {
        return prefs.getString(KEY_YEMOT_EXT, DtmfCodec.DEFAULT_YEMOT_EXT);
    }

    public int getAdDelaySec() {
        return prefs.getInt(KEY_AD_DELAY_SEC, DEFAULT_AD_DELAY_SEC);
    }

    public int getVoicemailGreetingSec() {
        return prefs.getInt(KEY_VM_GREETING_SEC, DEFAULT_VM_GREETING_SEC);
    }

    public boolean isMwiAutoFetchEnabled() {
        return prefs.getBoolean(KEY_MWI_AUTO_FETCH, true);
    }

    public int getPollMinutes() {
        return prefs.getInt(KEY_POLL_MINUTES, 0); // 0 = manual / MWI only
    }

    public boolean isStealthMode() {
        return prefs.getBoolean(KEY_STEALTH_MODE, true);
    }

    public boolean isDarkMode() {
        return prefs.getBoolean(KEY_DARK_MODE, false);
    }

    public void setDarkMode(boolean dark) {
        prefs.edit().putBoolean(KEY_DARK_MODE, dark).apply();
    }

    public int getAudioSource() {
        return prefs.getInt(KEY_AUDIO_SOURCE, MediaRecorder.AudioSource.VOICE_CALL);
    }

    public boolean canUseFastAdSkip() {
        long last = prefs.getLong(KEY_LAST_YEMOT_MS, 0L);
        return last > 0L && (System.currentTimeMillis() - last) < AD_CACHE_WINDOW_MS;
    }

    public void markYemotSuccess() {
        prefs.edit().putLong(KEY_LAST_YEMOT_MS, System.currentTimeMillis()).apply();
    }

    public void clearYemotCache() {
        prefs.edit().putLong(KEY_LAST_YEMOT_MS, 0L).apply();
    }

    public void saveAll(
            String myPhone,
            int transportMode,
            String yemotPhone,
            String yemotExt,
            int adDelaySec,
            int vmGreetingSec,
            boolean mwiAutoFetch,
            int pollMinutes,
            boolean stealthMode,
            boolean darkMode) {
        String cleanMy = VoicemailCalc.normalizePhone(myPhone);
        if (cleanMy.isEmpty()) cleanMy = VoicemailCalc.MY_DEFAULT_PHONE;
        String cleanYemot = VoicemailCalc.normalizePhone(yemotPhone);
        if (cleanYemot.isEmpty()) cleanYemot = DtmfCodec.DEFAULT_YEMOT_PHONE;
        String cleanExt = (yemotExt == null || yemotExt.trim().isEmpty())
                ? DtmfCodec.DEFAULT_YEMOT_EXT : yemotExt.trim();

        prefs.edit()
                .putString(KEY_MY_PHONE, cleanMy)
                .putInt(KEY_TRANSPORT, transportMode)
                .putString(KEY_YEMOT_PHONE, cleanYemot)
                .putString(KEY_YEMOT_EXT, cleanExt)
                .putInt(KEY_AD_DELAY_SEC, Math.max(2, Math.min(60, adDelaySec)))
                .putInt(KEY_VM_GREETING_SEC, Math.max(3, Math.min(25, vmGreetingSec)))
                .putBoolean(KEY_MWI_AUTO_FETCH, mwiAutoFetch)
                .putInt(KEY_POLL_MINUTES, Math.max(0, pollMinutes))
                .putBoolean(KEY_STEALTH_MODE, stealthMode)
                .putBoolean(KEY_DARK_MODE, darkMode)
                .apply();
    }
}
