package com.geminiqin.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.media.AudioManager;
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
 * Android 4.4.4 KitKat Stealth Telephony Helper:
 *   1. Hides the system InCallUI dialer during calls using a brief matching-theme
 *      TYPE_PHONE veil + immediate FLAG_ACTIVITY_REORDER_TO_FRONT pull-back.
 *   2. Silences earpiece/speaker audio (speakerphone OFF, STREAM_VOICE_CALL = 0)
 *      while keeping AudioRecord(VOICE_CALL) digital PCM capture active.
 *   3. Ends calls silently via ITelephony.endCall() reflection the instant decoding completes.
 */
public final class StealthCallHelper {

    private final Context appContext;
    private final AudioManager audioManager;
    private final WindowManager windowManager;
    private final Handler mainHandler;

    private View veilView;
    private boolean audioMuted = false;
    private boolean prevSpeakerphone = false;
    private int prevVoiceVol = -1;

    public StealthCallHelper(Context context) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        this.windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    /**
     * Silences all phone call audio (earpiece to 0, speakerphone OFF) so the user
     * hears nothing from the cellular line while AudioRecord(VOICE_CALL) still captures DSP PCM.
     */
    public synchronized void muteCallAudio() {
        if (audioManager == null || audioMuted) {
            return;
        }
        try {
            prevSpeakerphone = audioManager.isSpeakerphoneOn();
            prevVoiceVol = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
            audioManager.setSpeakerphoneOn(false);
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
            audioMuted = true;
        } catch (Throwable ignored) {
        }
    }

    /**
     * Re-applies minimum earpiece volume once the telephony HAL enters MODE_IN_CALL.
     */
    public synchronized void enforceMuteInCall() {
        if (audioManager == null || !audioMuted) {
            return;
        }
        try {
            audioManager.setSpeakerphoneOn(false);
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0);
        } catch (Throwable ignored) {
        }
    }

    public synchronized void restoreCallAudio() {
        if (audioManager == null || !audioMuted) {
            return;
        }
        try {
            if (prevVoiceVol >= 0) {
                audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, prevVoiceVol, 0);
            }
            audioManager.setSpeakerphoneOn(prevSpeakerphone);
        } catch (Throwable ignored) {
        } finally {
            audioMuted = false;
            prevVoiceVol = -1;
        }
    }

    /**
     * Briefly places an opaque matching-theme veil over the screen while pulling the
     * target Activity back in front of Android's stock InCallActivity so the user
     * NEVER sees the phone dialer flash.
     */
    public void coverDialTransition(final Class<?> targetActivity, final boolean darkMode, final String statusLabel) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                showVeilInternal(darkMode, statusLabel);
            }
        });

        // Pull our app Activity back over InCallActivity repeatedly during call setup
        long[] pullDelays = new long[]{140L, 380L, 720L, 1150L, 1750L};
        for (long delay : pullDelays) {
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    bringActivityToFront(targetActivity);
                }
            }, delay);
        }

        // Remove the temporary veil right after our Activity is firmly on top
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                dismissVeil();
            }
        }, 1450L);
    }

    public void bringActivityToFront(final Class<?> targetActivity) {
        if (targetActivity == null) {
            return;
        }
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
        if (windowManager == null) {
            return;
        }
        dismissVeilInternal();
        try {
            ThemeHelper t = ThemeHelper.of(darkMode);
            LinearLayout box = new LinearLayout(appContext);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.setBackgroundColor(t.bg);

            GeminiSparkleView sparkle = new GeminiSparkleView(appContext);
            int sz = ThemeHelper.dp(appContext, 32);
            box.addView(sparkle, new LinearLayout.LayoutParams(sz, sz));
            sparkle.setAnimating(true);

            TextView tv = new TextView(appContext);
            tv.setText(statusLabel != null ? statusLabel : "Gemini חושב...");
            tv.setTextColor(t.textSecondary);
            tv.setTextSize(14f);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = ThemeHelper.dp(appContext, 10);
            box.addView(tv, lp);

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

    /**
     * Silently ends the active phone call via Android 4.4.4 KitKat ITelephony reflection.
     */
    public static boolean endCallSilently(TelephonyManager tm) {
        if (tm == null) {
            return false;
        }
        try {
            Method getITelephony = tm.getClass().getDeclaredMethod("getITelephony");
            getITelephony.setAccessible(true);
            Object iTelephony = getITelephony.invoke(tm);
            if (iTelephony != null) {
                Method endCall = iTelephony.getClass().getDeclaredMethod("endCall");
                endCall.setAccessible(true);
                Object res = endCall.invoke(iTelephony);
                return Boolean.TRUE.equals(res);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
