package com.qinchat.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.telephony.TelephonyManager;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;

/**
 * Android 4.4.4 KitKat Stealth Telephony & Gentle FSK/DTMF Helper for QinChat (WhatsApp FSK).
 * Mutes phone-line RX audio completely, aborts AudioTrack instantly on hangup/cancel,
 * and uses gentle raised-cosine tones instead of harsh full-blast speaker noise.
 */
public final class StealthCallHelper {

    private final Context appContext;
    private final AudioManager audioManager;
    private final WindowManager windowManager;
    private final Handler mainHandler;

    private View veilView;
    private boolean audioMuted = false;
    private boolean voiceStreamHardMuted = false;
    private boolean prevSpeakerphone = false;
    private int prevVoiceVol = -1;
    private int prevDtmfVol = -1;

    private volatile boolean playbackAborted = false;
    private volatile AudioTrack activeTrack = null;

    public StealthCallHelper(Context context) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        this.windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    public synchronized void muteCallAudio() {
        if (audioManager == null || audioMuted) return;
        playbackAborted = false;
        try {
            prevSpeakerphone = audioManager.isSpeakerphoneOn();
            prevVoiceVol = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
            prevDtmfVol = audioManager.getStreamVolume(AudioManager.STREAM_DTMF);
            audioManager.setSpeakerphoneOn(false);
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
            audioManager.setStreamVolume(AudioManager.STREAM_DTMF, 0, 0);
            audioManager.setStreamMute(AudioManager.STREAM_VOICE_CALL, true);
            audioManager.setStreamMute(AudioManager.STREAM_DTMF, true);
            voiceStreamHardMuted = true;
            audioMuted = true;
        } catch (Throwable ignored) {
        }
    }

    public synchronized void enforceMuteInCall() {
        if (audioManager == null || !audioMuted) return;
        try {
            audioManager.setSpeakerphoneOn(false);
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
            audioManager.setStreamVolume(AudioManager.STREAM_DTMF, 0, 0);
        } catch (Throwable ignored) {
        }
    }

    public synchronized void fallbackUnmuteVoiceStreamOnly() {
        if (audioManager == null || !audioMuted || !voiceStreamHardMuted) return;
        try {
            audioManager.setStreamMute(AudioManager.STREAM_VOICE_CALL, false);
            audioManager.setSpeakerphoneOn(false);
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
            voiceStreamHardMuted = false;
        } catch (Throwable ignored) {
        }
    }

    public synchronized void restoreCallAudio() {
        abortPlayback();
        if (audioManager == null || !audioMuted) return;
        try {
            if (voiceStreamHardMuted) {
                audioManager.setStreamMute(AudioManager.STREAM_VOICE_CALL, false);
                voiceStreamHardMuted = false;
            }
            audioManager.setStreamMute(AudioManager.STREAM_DTMF, false);
            if (prevVoiceVol >= 0) {
                audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, prevVoiceVol, 0);
            }
            if (prevDtmfVol >= 0) {
                audioManager.setStreamVolume(AudioManager.STREAM_DTMF, prevDtmfVol, 0);
            }
            audioManager.setSpeakerphoneOn(prevSpeakerphone);
        } catch (Throwable ignored) {
        } finally {
            audioMuted = false;
            prevVoiceVol = -1;
            prevDtmfVol = -1;
        }
    }

    public void abortPlayback() {
        playbackAborted = true;
        AudioTrack t = activeTrack;
        activeTrack = null;
        if (t != null) {
            try {
                t.stop();
            } catch (Throwable ignored) {
            }
            try {
                t.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Plays a gentle FSK PCM burst into the active voicemail call while keeping STREAM_VOICE_CALL muted.
     * Immediately halts if abortPlayback() is invoked (e.g., if carrier voicemail hangs up early).
     */
    public boolean playFskBurst(short[] pcmSamples, int volumePercent) {
        if (pcmSamples == null || pcmSamples.length == 0 || audioManager == null || playbackAborted) {
            return false;
        }
        int prevMusicVol = -1;
        AudioTrack track = null;
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
            audioManager.setSpeakerphoneOn(true);
            int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            prevMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int clampedPct = Math.max(15, Math.min(80, volumePercent));
            int targetVol = Math.max(1, (int) Math.round(maxVol * (clampedPct / 100.0f)));
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0);
            if (!sleepCheckingAbort(150L)) return false;

            int bufBytes = Math.max(
                    AudioTrack.getMinBufferSize(FskModem.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT),
                    pcmSamples.length * 2);
            track = new AudioTrack(
                    AudioManager.STREAM_MUSIC,
                    FskModem.SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes,
                    AudioTrack.MODE_STATIC);
            activeTrack = track;
            track.write(pcmSamples, 0, pcmSamples.length);
            if (playbackAborted) return false;
            track.play();

            long durMs = (pcmSamples.length * 1000L) / FskModem.SAMPLE_RATE + 140L;
            return sleepCheckingAbort(durMs);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (activeTrack == track) {
                activeTrack = null;
            }
            if (track != null) {
                try {
                    track.stop();
                    track.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                if (prevMusicVol >= 0) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, prevMusicVol, 0);
                }
                audioManager.setSpeakerphoneOn(false);
                audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    public void coverDialTransition(final Class<?> targetActivity, final boolean darkMode, final String statusLabel) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                showVeilInternal(darkMode, statusLabel);
            }
        });

        if (targetActivity != null) {
            long[] pullDelays = new long[]{140L, 380L, 720L, 1150L, 1750L};
            for (long delay : pullDelays) {
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        bringActivityToFront(targetActivity);
                    }
                }, delay);
            }
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    dismissVeil();
                }
            }, 1500L);
        }
    }

    public void bringActivityToFront(final Class<?> targetActivity) {
        if (targetActivity == null) return;
        try {
            Intent back = new Intent(appContext, targetActivity);
            back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            appContext.startActivity(back);
        } catch (Throwable ignored) {
        }
    }

    private void showVeilInternal(boolean darkMode, String statusLabel) {
        if (windowManager == null) return;
        dismissVeilInternal();
        try {
            WaTheme t = WaTheme.of(darkMode);
            LinearLayout box = new LinearLayout(appContext);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.setBackgroundColor(t.wallpaperBg);

            TextView badge = new TextView(appContext);
            badge.setText(statusLabel != null ? statusLabel : "שולח הודעה...");
            badge.setTextColor(t.textPrimary);
            badge.setTextSize(14f);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(t.makePill(appContext, t.inBubbleBg, t.divider, 18f));
            int pad = WaTheme.dp(appContext, 14);
            badge.setPadding(pad, WaTheme.dp(appContext, 8), pad, WaTheme.dp(appContext, 8));
            box.addView(badge);

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.OPAQUE);
            windowManager.addView(box, params);
            veilView = box;
        } catch (Throwable ignored) {
            veilView = null;
        }
    }

    public void dismissVeil() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                dismissVeilInternal();
            }
        });
    }

    private void dismissVeilInternal() {
        if (veilView != null && windowManager != null) {
            try {
                windowManager.removeView(veilView);
            } catch (Throwable ignored) {
            }
            veilView = null;
        }
    }

    public static boolean endCallSilently(TelephonyManager tm) {
        if (tm == null) return false;
        try {
            Method getITelephony = tm.getClass().getDeclaredMethod("getITelephony");
            getITelephony.setAccessible(true);
            Object iTelephony = getITelephony.invoke(tm);
            if (iTelephony != null) {
                Method endCall = iTelephony.getClass().getDeclaredMethod("endCall");
                endCall.setAccessible(true);
                return Boolean.TRUE.equals(endCall.invoke(iTelephony));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public void sendDtmfSequence(TelephonyManager tm, String digits) {
        if (digits == null || digits.isEmpty() || playbackAborted) return;
        if (trySendDtmfViaITelephony(tm, digits)) return;
        if (audioManager == null) return;

        short[] pcm = synthDtmfSequencePcm(digits);
        if (pcm.length == 0) return;

        int prevMusicVol = -1;
        AudioTrack track = null;
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
            audioManager.setSpeakerphoneOn(true);
            int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            prevMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int targetVol = Math.max(1, (int) Math.round(maxVol * 0.38f));
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0);
            if (!sleepCheckingAbort(140L)) return;

            int minBuf = AudioTrack.getMinBufferSize(
                    8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufBytes = Math.max(minBuf, pcm.length * 2);
            track = new AudioTrack(
                    AudioManager.STREAM_MUSIC,
                    8000,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes,
                    AudioTrack.MODE_STATIC);
            activeTrack = track;
            track.write(pcm, 0, pcm.length);
            if (playbackAborted) return;
            track.play();

            long durMs = (pcm.length * 1000L) / 8000L + 120L;
            sleepCheckingAbort(durMs);
        } catch (Throwable ignored) {
        } finally {
            if (activeTrack == track) {
                activeTrack = null;
            }
            if (track != null) {
                try {
                    track.stop();
                    track.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                if (prevMusicVol >= 0) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, prevMusicVol, 0);
                }
                if (audioMuted) {
                    audioManager.setSpeakerphoneOn(false);
                    audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean sleepCheckingAbort(long totalMs) {
        long end = System.currentTimeMillis() + totalMs;
        while (!playbackAborted) {
            long rem = end - System.currentTimeMillis();
            if (rem <= 0) return true;
            try {
                Thread.sleep(Math.min(rem, 60L));
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }

    private boolean trySendDtmfViaITelephony(TelephonyManager tm, String digits) {
        if (tm == null) return false;
        try {
            Method getITelephony = tm.getClass().getDeclaredMethod("getITelephony");
            getITelephony.setAccessible(true);
            Object iTel = getITelephony.invoke(tm);
            if (iTel == null) return false;

            Method singleCharMethod = null;
            Method stringMethod = null;
            for (Method m : iTel.getClass().getMethods()) {
                String name = m.getName().toLowerCase();
                if (!name.contains("dtmf")) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 1 && (p[0] == char.class || p[0] == byte.class)) {
                    singleCharMethod = m;
                    break;
                }
                if (p.length == 1 && p[0] == String.class) {
                    stringMethod = m;
                }
            }
            if (singleCharMethod != null) {
                singleCharMethod.setAccessible(true);
                boolean isByte = singleCharMethod.getParameterTypes()[0] == byte.class;
                for (int i = 0; i < digits.length() && !playbackAborted; i++) {
                    char c = digits.charAt(i);
                    if (c == ',') {
                        if (!sleepCheckingAbort(1500L)) return true;
                        continue;
                    }
                    if ((c >= '0' && c <= '9') || c == '*' || c == '#') {
                        singleCharMethod.invoke(iTel, isByte ? (byte) c : c);
                        if (!sleepCheckingAbort(175L)) return true;
                    }
                }
                return true;
            }
            if (stringMethod != null) {
                stringMethod.setAccessible(true);
                stringMethod.invoke(iTel, digits);
                sleepCheckingAbort(digits.length() * 180L);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static short[] synthDtmfSequencePcm(String digits) {
        final int sr = 8000;
        final int toneSamples = 960;
        final int gapSamples = 640;
        final int rampSamples = 48;
        final int leadPad = 320;
        final double[] rowFreqs = {697.0, 770.0, 852.0, 941.0};
        final double[] colFreqs = {1209.0, 1336.0, 1477.0, 1633.0};
        final char[][] grid = {
                {'1', '2', '3', 'A'},
                {'4', '5', '6', 'B'},
                {'7', '8', '9', 'C'},
                {'*', '0', '#', 'D'}
        };

        int count = 0;
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if ((c >= '0' && c <= '9') || c == '*' || c == '#' || (c >= 'A' && c <= 'D')) {
                count++;
            }
        }
        if (count == 0) return new short[0];

        short[] out = new short[leadPad + count * (toneSamples + gapSamples) + leadPad];
        int pos = leadPad;
        final double ampRow = 0.28 * 32767.0;
        final double ampCol = 0.36 * 32767.0;

        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            int rIdx = -1, cIdx = -1;
            for (int r = 0; r < 4; r++) {
                for (int col = 0; col < 4; col++) {
                    if (grid[r][col] == c) {
                        rIdx = r;
                        cIdx = col;
                    }
                }
            }
            if (rIdx < 0) continue;
            double wRow = 2.0 * Math.PI * rowFreqs[rIdx] / sr;
            double wCol = 2.0 * Math.PI * colFreqs[cIdx] / sr;
            for (int s = 0; s < toneSamples; s++) {
                double env = 1.0;
                if (s < rampSamples) {
                    env = 0.5 * (1.0 - Math.cos(Math.PI * s / rampSamples));
                } else if (s >= toneSamples - rampSamples) {
                    env = 0.5 * (1.0 - Math.cos(Math.PI * (toneSamples - 1 - s) / rampSamples));
                }
                double val = env * (ampRow * Math.sin(wRow * s) + ampCol * Math.sin(wCol * s));
                out[pos + s] = (short) Math.max(-32768, Math.min(32767, Math.round(val)));
            }
            pos += toneSamples + gapSamples;
        }
        return out;
    }
}
