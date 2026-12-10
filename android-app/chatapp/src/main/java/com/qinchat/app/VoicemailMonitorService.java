package com.qinchat.app;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;

/**
 * Silent Background Monitor for QinChat (WhatsApp FSK).
 *
 * 1. Voicemail FSK Mode: Listens for carrier MWI (Message Waiting Indicator) broadcast via
 *    PhoneStateListener.LISTEN_MESSAGE_WAITING_INDICATOR. When a new voicemail lands, silently
 *    dials *151 in the background, decodes the FSK audio message, hangs up, and posts a normal
 *    Android status-bar notification!
 * 2. Silent Yemot Relay Mode (or Voicemail fallback): Optional periodic background inbox check
 *    every N minutes (when phone is idle) so incoming messages trigger normal notifications.
 */
public final class VoicemailMonitorService extends Service {

    private static final long MWI_DEBOUNCE_MS = 90L * 1000L;

    private TelephonyManager telephonyManager;
    private ChatPrefs prefs;
    private Handler handler;
    private long lastMwiTriggerMs = 0L;
    private boolean lastMwiState = false;

    private final PhoneStateListener mwiListener = new PhoneStateListener() {
        @Override
        public void onMessageWaitingIndicatorChanged(boolean mwi) {
            boolean becameTrue = mwi && !lastMwiState;
            lastMwiState = mwi;
            if (!becameTrue) {
                return;
            }
            if (prefs == null || !prefs.isMwiAutoFetchEnabled()) {
                return;
            }
            if (prefs.getTransportMode() != ChatPrefs.TRANSPORT_VOICEMAIL_FSK) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastMwiTriggerMs < MWI_DEBOUNCE_MS) {
                return;
            }
            if (telephonyManager != null && telephonyManager.getCallState() != TelephonyManager.CALL_STATE_IDLE) {
                return;
            }
            ChatTransportManager tm = ChatTransportManager.getInstance(VoicemailMonitorService.this);
            if (tm.isBusy()) {
                return;
            }
            lastMwiTriggerMs = now;
            // Short delay so voicemail system finishes committing the recording before *151 retrieval
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (telephonyManager != null && telephonyManager.getCallState() != TelephonyManager.CALL_STATE_IDLE) {
                        return;
                    }
                    ChatTransportManager.getInstance(VoicemailMonitorService.this).checkInbox(false);
                }
            }, 3500L);
        }
    };

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            int mins = prefs != null ? prefs.getPollMinutes() : 0;
            if (mins > 0) {
                boolean idle = telephonyManager == null
                        || telephonyManager.getCallState() == TelephonyManager.CALL_STATE_IDLE;
                ChatTransportManager mgr = ChatTransportManager.getInstance(VoicemailMonitorService.this);
                if (idle && !mgr.isBusy()) {
                    mgr.checkInbox(false);
                }
                handler.postDelayed(this, mins * 60L * 1000L);
            }
        }
    };

    public static void ensureRunning(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context.getApplicationContext(), VoicemailMonitorService.class);
            context.getApplicationContext().startService(intent);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        this.prefs = new ChatPrefs(this);
        this.handler = new Handler(Looper.getMainLooper());
        this.telephonyManager = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        if (telephonyManager != null) {
            try {
                telephonyManager.listen(mwiListener, PhoneStateListener.LISTEN_MESSAGE_WAITING_INDICATOR);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        reschedulePoll();
        return START_STICKY;
    }

    private void reschedulePoll() {
        if (handler == null) return;
        handler.removeCallbacks(pollRunnable);
        int mins = prefs != null ? prefs.getPollMinutes() : 0;
        if (mins > 0) {
            handler.postDelayed(pollRunnable, mins * 60L * 1000L);
        }
    }

    @Override
    public void onDestroy() {
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        if (telephonyManager != null) {
            try {
                telephonyManager.listen(mwiListener, PhoneStateListener.LISTEN_NONE);
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
