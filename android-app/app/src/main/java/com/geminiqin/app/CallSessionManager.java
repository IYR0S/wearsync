package com.geminiqin.app;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

/**
 * Multi-Turn Pure DTMF Call Session Manager for Xiaomi Qin 1s+ (Android 4.4.4 KitKat):
 *
 * 1. Exact Yemot Ad Flow for extension "1,3":
 *      - Dials pure phone digits ONLY (tel:0772224568) -> no "Call not sent" errors.
 *      - On CALL_STATE_OFFHOOK: waits 3.0s for main menu -> presses FIRST digit ("1") immediately!
 *      - THEN waits the configurable Ad Delay (default 15s, with live countdown + instant 1-tap
 *        "הקש 3" skip + live D*D beacon auto-skip in case no ad plays).
 *      - Presses remaining extension digit ("3") -> listens for ready.wav (D*D) -> transmits DTMF!
 *
 * 2. Live In-Call DTMF Decoding + Continuous Multi-Turn Chat on ONE Call:
 *      - Right after transmitting a turn's DTMF payload, polls the live 8kHz AudioRecord stream
 *        every 400ms for Gemini's DTMF reply (A B C D + Len + Hebrew + CRC-16).
 *      - As soon as decoded, emits the Hebrew reply bubble IMMEDIATELY while keeping the call OPEN!
 *      - Yemot automatically plays ready.wav (D*D) for the next turn -> marks readyForNextTurn=true
 *        so the user can send Turn 2, Turn 3, Turn 4... instantly without redialing or waiting for ads!
 */
public final class CallSessionManager {

    public interface Callback {
        void onStateChanged(
                boolean callActive,
                boolean readyForNextTurn,
                String statusText,
                String extButtonLabel,
                boolean canSendExt,
                boolean canSendPayload);
        void onTextDecoded(String decodedText, String backupWavPath, int durationSec);
        void onVoiceRecorded(String wavPath, int durationSec, boolean isFallbackFromText);
        void onSessionError(String message);
    }

    private static final int SAMPLE_RATE = 8000;
    private static final int MAX_RECORD_SECONDS = 300; // 5 minutes for multi-turn calls
    private static final int MAX_SAMPLES = SAMPLE_RATE * MAX_RECORD_SECONDS;

    private final Context appContext;
    private final TelephonyManager telephonyManager;
    private final AudioManager audioManager;
    private final Handler mainHandler;
    private final Callback callback;

    private final Object controlLock = new Object();

    private volatile boolean sessionActive = false;
    private volatile boolean recording = false;
    private volatile boolean seenOffhook = false;
    private volatile boolean readyForNextTurn = false;
    private volatile char activeMode = DtmfCodec.MODE_DTMF_TEXT;
    private volatile int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;
    private volatile String activeFirstExt = "1";
    private volatile String activeRestExt = "3";
    private volatile String activeFullExt = "1,3";
    private volatile int activeAdDelaySec = AppPrefs.DEFAULT_AD_DELAY_SEC;

    private volatile String queuedPayload = null;
    private volatile String lastSentPayload = null;
    private volatile boolean firstExtSent = false;
    private volatile boolean restExtSent = false;
    private volatile boolean triggerRestExtNow = false;
    private volatile boolean triggerPayloadManual = false;
    private volatile boolean busySendingDtmf = false;
    private volatile boolean awaitingReply = false;
    private volatile int replyScanStartSample = 0;

    private AudioRecord audioRecord;
    private Thread recordThread;
    private Thread controlThread;
    private short[] pcmBuffer;
    private int pcmSampleCount = 0;
    private long turnStartMs = 0L;
    private PowerManager.WakeLock wakeLock;

    private final PhoneStateListener phoneStateListener = new PhoneStateListener() {
        @Override
        public void onCallStateChanged(int state, String incomingNumber) {
            if (!sessionActive) {
                return;
            }
            if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
                if (!seenOffhook) {
                    seenOffhook = true;
                    startAudioCapture();
                    startMultiTurnControlLoop();
                }
            } else if (state == TelephonyManager.CALL_STATE_IDLE) {
                if (seenOffhook) {
                    finalizeSession();
                }
            }
        }
    };

    public CallSessionManager(Context context, Callback callback) {
        this.appContext = context.getApplicationContext();
        this.telephonyManager = (TelephonyManager) appContext.getSystemService(Context.TELEPHONY_SERVICE);
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.callback = callback;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    public boolean isReadyForNextTurn() {
        return sessionActive && readyForNextTurn;
    }

    /**
     * Send a message on the ALREADY-OPEN call (multi-turn — zero redial, zero ad!).
     */
    public boolean sendNextTurnPrompt(String promptText, char mode) {
        if (!sessionActive || !seenOffhook) {
            return false;
        }
        String cleanPrompt = (promptText == null) ? "" : promptText.trim();
        this.activeMode = mode;
        this.queuedPayload = DtmfCodec.encode(cleanPrompt, mode) + "#";
        this.readyForNextTurn = false;
        this.awaitingReply = false;
        this.triggerPayloadManual = false;
        synchronized (controlLock) {
            controlLock.notifyAll();
        }
        return true;
    }

    public void startCallSession(
            String phone,
            String extensionPath,
            int adDelaySec,
            String promptText,
            char mode,
            int audioSource) {
        if (sessionActive) {
            // If call is already active, route seamlessly into multi-turn!
            sendNextTurnPrompt(promptText, mode);
            return;
        }
        String cleanPhone = sanitizePhoneDigits(phone);
        this.activeMode = mode;
        this.preferredAudioSource = audioSource;
        this.activeAdDelaySec = Math.max(0, adDelaySec);
        parseExtensionPath(extensionPath);

        String cleanPrompt = (promptText == null) ? "" : promptText.trim();
        this.queuedPayload = DtmfCodec.encode(cleanPrompt, mode) + "#";
        this.lastSentPayload = this.queuedPayload;

        this.sessionActive = true;
        this.seenOffhook = false;
        this.recording = false;
        this.readyForNextTurn = false;
        this.firstExtSent = false;
        this.restExtSent = false;
        this.triggerRestExtNow = false;
        this.triggerPayloadManual = false;
        this.busySendingDtmf = false;
        this.awaitingReply = false;
        this.pcmSampleCount = 0;
        this.replyScanStartSample = 0;

        acquireWakeLock();
        if (telephonyManager != null) {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        }

        String nextBtn = activeRestExt.isEmpty() ? activeFullExt : activeRestExt;
        postState(true, false, appContext.getString(R.string.status_dialing, activeFullExt), nextBtn, true, true);

        try {
            Uri callUri = Uri.parse("tel:" + cleanPhone);
            Intent intent = new Intent(Intent.ACTION_CALL, callUri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                appContext.startActivity(intent);
            } catch (SecurityException secEx) {
                Intent dialIntent = new Intent(Intent.ACTION_DIAL, callUri);
                dialIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appContext.startActivity(dialIntent);
            }
        } catch (Exception e) {
            cleanupListenerAndWakeLock();
            sessionActive = false;
            final String err = appContext.getString(R.string.status_call_failed) + ": " + e.getMessage();
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    callback.onStateChanged(false, false, "", "", false, false);
                    callback.onSessionError(err);
                }
            });
        }
    }

    private void parseExtensionPath(String extensionPath) {
        String raw = (extensionPath == null || extensionPath.trim().isEmpty())
                ? DtmfCodec.DEFAULT_EXTENSION_PATH
                : extensionPath.trim();
        this.activeFullExt = raw;
        int commaIdx = raw.indexOf(',');
        if (commaIdx > 0 && commaIdx < raw.length() - 1) {
            this.activeFirstExt = raw.substring(0, commaIdx).trim();
            this.activeRestExt = raw.substring(commaIdx + 1).trim();
        } else if (raw.length() >= 2) {
            this.activeFirstExt = raw.substring(0, 1);
            this.activeRestExt = raw.substring(1);
        } else {
            this.activeFirstExt = raw;
            this.activeRestExt = "";
        }
    }

    /**
     * Triggered when user taps "הקש 3" right as the post-digit-1 Yemot ad finishes.
     */
    public void triggerExtensionNow() {
        if (!sessionActive) {
            return;
        }
        synchronized (controlLock) {
            triggerRestExtNow = true;
            controlLock.notifyAll();
        }
        if (restExtSent && !busySendingDtmf) {
            final String toSend = activeRestExt.isEmpty() ? activeFullExt : activeRestExt;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    transmitDtmfString(toSend, 320, 350, R.string.status_dialing_ext, toSend);
                }
            }, "GeminiQin-ManualExt").start();
        }
    }

    /**
     * Triggered when user taps "📡 שלח DTMF" to immediately send/re-send the current DTMF payload.
     */
    public void triggerPayloadNow() {
        if (!sessionActive) {
            return;
        }
        final String payload = (queuedPayload != null) ? queuedPayload : lastSentPayload;
        if (payload == null) {
            return;
        }
        synchronized (controlLock) {
            triggerRestExtNow = true;
            triggerPayloadManual = true;
            if (queuedPayload == null) {
                queuedPayload = payload;
                readyForNextTurn = false;
            }
            controlLock.notifyAll();
        }
    }

    private void startMultiTurnControlLoop() {
        controlThread = new Thread(new Runnable() {
            @Override
            public void run() {
                final String extBtnLabel = activeRestExt.isEmpty() ? activeFullExt : activeRestExt;

                // STEP 1: Wait 3s for call answer + main menu, then press FIRST digit ("1") immediately!
                postState(true, false, appContext.getString(R.string.status_wait_menu, activeFirstExt), extBtnLabel, true, true);
                if (!sleepInterruptible(3000L)) {
                    return;
                }
                if (!activeFirstExt.isEmpty() && !triggerPayloadManual) {
                    transmitDtmfString(activeFirstExt, 320, 300, R.string.status_dialing_ext, activeFirstExt);
                    firstExtSent = true;
                }
                if (!sessionActive) {
                    return;
                }

                // STEP 2: Wait for Yemot ad AFTER pressing '1' (default 15s, instant skip via "הקש 3" or D*D beacon)
                if (!activeRestExt.isEmpty() && !triggerPayloadManual) {
                    if (activeAdDelaySec <= 0) {
                        postState(true, false, appContext.getString(R.string.status_wait_ad_manual, activeRestExt), extBtnLabel, true, true);
                        while (sessionActive && !triggerRestExtNow && !triggerPayloadManual && !checkBeaconInRecentAudio()) {
                            waitOnControlLock(300L);
                        }
                    } else {
                        for (int sec = activeAdDelaySec; sec > 0 && sessionActive && !triggerRestExtNow && !triggerPayloadManual; sec--) {
                            postState(true, false, appContext.getString(R.string.status_wait_ad_fmt, sec, activeRestExt), extBtnLabel, true, true);
                            for (int q = 0; q < 4 && sessionActive && !triggerRestExtNow && !triggerPayloadManual; q++) {
                                if (checkBeaconInRecentAudio()) {
                                    triggerRestExtNow = true;
                                    restExtSent = true;
                                    break;
                                }
                                waitOnControlLock(250L);
                            }
                        }
                    }
                    if (!sessionActive) {
                        return;
                    }

                    // STEP 3: Press remaining extension digit ("3") to enter ext 1/3!
                    if (!restExtSent && !triggerPayloadManual) {
                        transmitDtmfString(activeRestExt, 320, 350, R.string.status_dialing_ext, activeRestExt);
                        restExtSent = true;
                    }
                } else {
                    restExtSent = true;
                }

                // STEP 4: Multi-turn conversation loop on this SINGLE open call!
                int turnNumber = 0;
                while (sessionActive) {
                    // Wait until a user message payload is queued
                    while (sessionActive && queuedPayload == null) {
                        readyForNextTurn = true;
                        postState(true, true, appContext.getString(R.string.status_ready_next_turn), extBtnLabel, false, false);
                        waitOnControlLock(500L);
                    }
                    if (!sessionActive) {
                        return;
                    }

                    turnNumber++;
                    readyForNextTurn = false;
                    final String payloadToSend = queuedPayload;
                    queuedPayload = null;
                    lastSentPayload = payloadToSend;

                    // Wait for Yemot ready.wav (D*D beacon) on turn 1 (on turn 2+, Yemot already opened read!)
                    if (turnNumber == 1 && !triggerPayloadManual) {
                        boolean beacon = checkBeaconInRecentAudio();
                        if (!beacon) {
                            postState(true, false, appContext.getString(R.string.status_wait_beacon), extBtnLabel, true, true);
                            long deadline = System.currentTimeMillis() + 12000L;
                            while (sessionActive && !triggerPayloadManual && System.currentTimeMillis() < deadline) {
                                if (checkBeaconInRecentAudio()) {
                                    beacon = true;
                                    break;
                                }
                                waitOnControlLock(250L);
                            }
                        }
                        if (!sessionActive) {
                            return;
                        }
                        if (beacon && !sleepInterruptible(300L)) {
                            return;
                        }
                    }
                    triggerPayloadManual = false;

                    // Transmit the encoded DTMF prompt (e.g. 3/4/5 + hebrew + checksum + #)
                    transmitDtmfString(payloadToSend, 145, 110, R.string.status_sending_dtmf, "");
                    if (!sessionActive) {
                        return;
                    }

                    // Mark exact sample position right AFTER uplink ends so live decoder ONLY scans downlink!
                    replyScanStartSample = getCurrentSampleCount();
                    turnStartMs = System.currentTimeMillis();
                    awaitingReply = true;

                    if (activeMode == DtmfCodec.MODE_VOICE) {
                        // Voice mode: record reply until user hits Stop or hangs up (or sends next message)
                        postState(true, true, appContext.getString(R.string.status_voice_listening), extBtnLabel, false, false);
                        readyForNextTurn = true;
                        while (sessionActive && queuedPayload == null) {
                            waitOnControlLock(500L);
                        }
                        continue;
                    }

                    // Live DTMF / FSK downlink decoding loop (up to 45s per turn)
                    postState(true, false, appContext.getString(R.string.status_waiting_reply), extBtnLabel, false, true);
                    String decodedReply = null;
                    long replyDeadline = System.currentTimeMillis() + 45000L;

                    while (sessionActive && queuedPayload == null && System.currentTimeMillis() < replyDeadline) {
                        waitOnControlLock(450L);
                        if (!sessionActive) {
                            return;
                        }
                        decodedReply = tryLiveDecodeReply(replyScanStartSample, activeMode);
                        if (decodedReply != null && !decodedReply.trim().isEmpty()) {
                            break;
                        }
                        int secs = (int) ((System.currentTimeMillis() - turnStartMs) / 1000L);
                        postState(true, false, appContext.getString(R.string.status_receiving_fmt, secs), extBtnLabel, false, true);
                    }

                    awaitingReply = false;
                    if (!sessionActive) {
                        return;
                    }

                    if (decodedReply != null && !decodedReply.trim().isEmpty()) {
                        final String cleanReply = decodedReply.trim();
                        final int durSec = Math.max(1, (int) ((System.currentTimeMillis() - turnStartMs) / 1000L));
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                callback.onTextDecoded(cleanReply, null, durSec);
                            }
                        });
                        // Wait briefly for Yemot's chained ready.wav (D*D) before enabling next turn
                        int afterReplyPos = getCurrentSampleCount();
                        long nextReadyDeadline = System.currentTimeMillis() + 3000L;
                        while (sessionActive && queuedPayload == null && System.currentTimeMillis() < nextReadyDeadline) {
                            if (checkBeaconSince(afterReplyPos)) {
                                sleepInterruptible(250L);
                                break;
                            }
                            waitOnControlLock(250L);
                        }
                    } else if (queuedPayload == null) {
                        // Timed out without decoding — still let user retry or send next turn!
                        postState(true, true, appContext.getString(R.string.status_retry_or_next), extBtnLabel, false, true);
                        readyForNextTurn = true;
                        while (sessionActive && queuedPayload == null) {
                            waitOnControlLock(500L);
                        }
                    }
                }
            }
        }, "GeminiQin-MultiTurnControl");
        controlThread.start();
    }

    private synchronized int getCurrentSampleCount() {
        return pcmSampleCount;
    }

    private String tryLiveDecodeReply(int fromSample, char mode) {
        short[] slice;
        int len;
        synchronized (this) {
            if (pcmBuffer == null || pcmSampleCount - fromSample < SAMPLE_RATE) {
                return null;
            }
            len = pcmSampleCount - fromSample;
            slice = new short[len];
            System.arraycopy(pcmBuffer, fromSample, slice, 0, len);
        }
        if (mode == DtmfCodec.MODE_FSK) {
            String fsk = FskDemodulator.decode(slice, len);
            if (fsk != null) return fsk;
            return DtmfDemodulator.decode(slice, len);
        }
        String dtmf = DtmfDemodulator.decode(slice, len);
        if (dtmf != null) return dtmf;
        return FskDemodulator.decode(slice, len);
    }

    private boolean checkBeaconInRecentAudio() {
        int cur = getCurrentSampleCount();
        int from = Math.max(0, cur - SAMPLE_RATE * 2);
        return checkBeaconSince(from);
    }

    private boolean checkBeaconSince(int fromSample) {
        short[] snapshot;
        int len;
        synchronized (this) {
            if (pcmBuffer == null || pcmSampleCount - fromSample < 2400) {
                return false;
            }
            int windowLen = Math.min(pcmSampleCount - fromSample, SAMPLE_RATE * 2);
            int start = pcmSampleCount - windowLen;
            snapshot = new short[windowLen];
            System.arraycopy(pcmBuffer, start, snapshot, 0, windowLen);
            len = windowLen;
        }
        return DtmfDemodulator.containsReadyBeacon(snapshot, 0, len);
    }

    private void waitOnControlLock(long ms) {
        synchronized (controlLock) {
            try {
                controlLock.wait(ms);
            } catch (InterruptedException ignored) {
            }
        }
    }

    private void transmitDtmfString(String seq, int toneMs, int gapMs, int statusResId, String statusArg) {
        if (seq == null || seq.isEmpty() || !sessionActive) {
            return;
        }
        busySendingDtmf = true;
        String statusText = (statusArg == null || statusArg.isEmpty())
                ? appContext.getString(statusResId)
                : appContext.getString(statusResId, statusArg);
        String extBtnLabel = activeRestExt.isEmpty() ? activeFullExt : activeRestExt;
        postState(true, false, statusText, extBtnLabel, !restExtSent, false);

        boolean prevSpeaker = false;
        int prevMusicVol = -1;
        ToneGenerator tg = null;
        try {
            if (audioManager != null) {
                prevSpeaker = audioManager.isSpeakerphoneOn();
                audioManager.setSpeakerphoneOn(true);
                int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                prevMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                // 75% volume avoids speaker clipping so DTMF dual-tones stay razor-clean for Yemot
                audioManager.setStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        Math.max(1, (int) (maxVol * 0.75f)),
                        0);
            }
            if (!sleepInterruptible(280L)) {
                return;
            }

            tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
            for (int i = 0; i < seq.length() && sessionActive; i++) {
                char ch = seq.charAt(i);
                if (ch == ',') {
                    if (!sleepInterruptible(2000L)) {
                        return;
                    }
                    continue;
                }
                int tone = charToDtmfTone(ch);
                if (tone >= 0) {
                    tg.startTone(tone, toneMs);
                    if (!sleepInterruptible(toneMs + gapMs)) {
                        return;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (tg != null) {
                try {
                    tg.release();
                } catch (Exception ignored) {
                }
            }
            if (audioManager != null) {
                try {
                    if (prevMusicVol >= 0) {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, prevMusicVol, 0);
                    }
                    audioManager.setSpeakerphoneOn(prevSpeaker);
                } catch (Exception ignored) {
                }
            }
            busySendingDtmf = false;
        }
    }

    private static String sanitizePhoneDigits(String phone) {
        if (phone == null) {
            return DtmfCodec.DEFAULT_PHONE;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < phone.length(); i++) {
            char c = phone.charAt(i);
            if ((c >= '0' && c <= '9') || (c == '+' && sb.length() == 0)) {
                sb.append(c);
            }
        }
        return sb.length() > 0 ? sb.toString() : DtmfCodec.DEFAULT_PHONE;
    }

    private static int charToDtmfTone(char ch) {
        switch (ch) {
            case '0': return ToneGenerator.TONE_DTMF_0;
            case '1': return ToneGenerator.TONE_DTMF_1;
            case '2': return ToneGenerator.TONE_DTMF_2;
            case '3': return ToneGenerator.TONE_DTMF_3;
            case '4': return ToneGenerator.TONE_DTMF_4;
            case '5': return ToneGenerator.TONE_DTMF_5;
            case '6': return ToneGenerator.TONE_DTMF_6;
            case '7': return ToneGenerator.TONE_DTMF_7;
            case '8': return ToneGenerator.TONE_DTMF_8;
            case '9': return ToneGenerator.TONE_DTMF_9;
            case '*': return ToneGenerator.TONE_DTMF_S;
            case '#': return ToneGenerator.TONE_DTMF_P;
            default:  return -1;
        }
    }

    private boolean sleepInterruptible(long ms) {
        long deadline = System.currentTimeMillis() + ms;
        while (sessionActive && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(Math.min(80L, deadline - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                return false;
            }
        }
        return sessionActive;
    }

    private void postState(
            final boolean callActive,
            final boolean readyNext,
            final String text,
            final String extBtnLabel,
            final boolean canSendExt,
            final boolean canSendPayload) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onStateChanged(callActive, readyNext, text, extBtnLabel, canSendExt, canSendPayload);
            }
        });
    }

    public void stopAndFinalizeManually() {
        if (!sessionActive) {
            return;
        }
        finalizeSession();
    }

    public void release() {
        recording = false;
        sessionActive = false;
        readyForNextTurn = false;
        busySendingDtmf = false;
        synchronized (controlLock) {
            controlLock.notifyAll();
        }
        if (controlThread != null) {
            controlThread.interrupt();
        }
        cleanupListenerAndWakeLock();
        stopAudioRecordQuietly();
    }

    private void startAudioCapture() {
        if (recording) {
            return;
        }
        final int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        final int readBufBytes = Math.max(minBuf, 1600);

        AudioRecord rec = openAudioRecordWithFallback(readBufBytes);
        if (rec == null) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    callback.onSessionError(appContext.getString(R.string.status_empty_recording));
                }
            });
            return;
        }

        this.audioRecord = rec;
        this.pcmBuffer = new short[SAMPLE_RATE * 16];
        this.pcmSampleCount = 0;
        this.recording = true;

        try {
            rec.startRecording();
        } catch (IllegalStateException e) {
            recording = false;
            stopAudioRecordQuietly();
            return;
        }

        recordThread = new Thread(new Runnable() {
            @Override
            public void run() {
                short[] chunk = new short[800];
                while (recording) {
                    AudioRecord currentRec = audioRecord;
                    if (currentRec == null) {
                        break;
                    }
                    int read = currentRec.read(chunk, 0, chunk.length);
                    if (read > 0) {
                        appendSamples(chunk, read);
                        if (pcmSampleCount >= MAX_SAMPLES) {
                            recording = false;
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    finalizeSession();
                                }
                            });
                            break;
                        }
                    }
                }
            }
        }, "GeminiQin-AudioRecord");
        recordThread.start();
    }

    private AudioRecord openAudioRecordWithFallback(int bufferSizeBytes) {
        int[] fallbackChain = new int[]{
                preferredAudioSource,
                MediaRecorder.AudioSource.VOICE_CALL,
                MediaRecorder.AudioSource.VOICE_DOWNLINK,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC
        };

        for (int i = 0; i < fallbackChain.length; i++) {
            int source = fallbackChain[i];
            boolean alreadyTried = false;
            for (int j = 0; j < i; j++) {
                if (fallbackChain[j] == source) {
                    alreadyTried = true;
                    break;
                }
            }
            if (alreadyTried) {
                continue;
            }
            try {
                AudioRecord rec = new AudioRecord(
                        source,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSizeBytes * 2);
                if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    return rec;
                }
                rec.release();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private synchronized void appendSamples(short[] chunk, int count) {
        if (pcmBuffer == null) {
            return;
        }
        int needed = pcmSampleCount + count;
        if (needed > MAX_SAMPLES) {
            count = MAX_SAMPLES - pcmSampleCount;
            if (count <= 0) {
                return;
            }
            needed = pcmSampleCount + count;
        }
        if (needed > pcmBuffer.length) {
            int newCap = Math.min(MAX_SAMPLES, Math.max(needed, pcmBuffer.length * 2));
            pcmBuffer = Arrays.copyOf(pcmBuffer, newCap);
        }
        System.arraycopy(chunk, 0, pcmBuffer, pcmSampleCount, count);
        pcmSampleCount += count;
    }

    private void finalizeSession() {
        if (!sessionActive) {
            return;
        }
        final boolean wasAwaitingReply = this.awaitingReply;
        final int scanFrom = this.replyScanStartSample;
        final char modeSnapshot = this.activeMode;

        sessionActive = false;
        recording = false;
        readyForNextTurn = false;
        busySendingDtmf = false;
        awaitingReply = false;
        synchronized (controlLock) {
            controlLock.notifyAll();
        }
        if (controlThread != null) {
            controlThread.interrupt();
        }
        cleanupListenerAndWakeLock();

        final Thread worker = recordThread;

        postState(true, false, appContext.getString(R.string.status_decoding), "", false, false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                stopAudioRecordQuietly();
                if (worker != null) {
                    try {
                        worker.join(1000L);
                    } catch (InterruptedException ignored) {
                    }
                }

                short[] samplesSnapshot;
                int countSnapshot;
                synchronized (CallSessionManager.this) {
                    samplesSnapshot = pcmBuffer;
                    countSnapshot = pcmSampleCount;
                    pcmBuffer = null;
                    pcmSampleCount = 0;
                }

                // If all text turns were already live-decoded and this wasn't voice mode, finish cleanly!
                if (!wasAwaitingReply && modeSnapshot != DtmfCodec.MODE_VOICE) {
                    postState(false, false, "", "", false, false);
                    return;
                }

                if (samplesSnapshot == null || countSnapshot < SAMPLE_RATE / 4) {
                    postState(false, false, "", "", false, false);
                    return;
                }

                final int durationSec = Math.max(1, Math.round(countSnapshot / (float) SAMPLE_RATE));
                File recordingsDir = new File(appContext.getFilesDir(), "recordings");
                File wavFile = new File(recordingsDir, "gemini_" + System.currentTimeMillis() + ".wav");
                String savedPath = null;
                try {
                    FskDemodulator.writeWavFile(wavFile, samplesSnapshot, countSnapshot, SAMPLE_RATE);
                    savedPath = wavFile.getAbsolutePath();
                } catch (IOException ignored) {
                }
                final String finalWavPath = savedPath;

                if (modeSnapshot == DtmfCodec.MODE_VOICE) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onStateChanged(false, false, "", "", false, false);
                            if (finalWavPath != null) {
                                callback.onVoiceRecorded(finalWavPath, durationSec, false);
                            }
                        }
                    });
                    return;
                }

                // Final decode attempt over pending turn slice (then full recording as fallback)
                int start = Math.max(0, Math.min(scanFrom, countSnapshot));
                String decoded = DtmfDemodulator.decodeRange(samplesSnapshot, start, countSnapshot - start);
                if (decoded == null && start > 0) {
                    decoded = DtmfDemodulator.decode(samplesSnapshot, countSnapshot);
                }
                if (decoded == null) {
                    decoded = FskDemodulator.decode(samplesSnapshot, countSnapshot);
                }

                final String finalDecoded = decoded;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onStateChanged(false, false, "", "", false, false);
                        if (finalDecoded != null && !finalDecoded.trim().isEmpty()) {
                            callback.onTextDecoded(finalDecoded.trim(), finalWavPath, durationSec);
                        } else if (finalWavPath != null) {
                            callback.onVoiceRecorded(finalWavPath, durationSec, true);
                        }
                    }
                });
            }
        }, "GeminiQin-Decode").start();
    }

    private void stopAudioRecordQuietly() {
        AudioRecord rec = audioRecord;
        audioRecord = null;
        if (rec != null) {
            try {
                if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop();
                }
            } catch (Exception ignored) {
            }
            try {
                rec.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GeminiQin:CallSession");
                wakeLock.acquire(360000L);
            }
        } catch (Exception ignored) {
        }
    }

    private void cleanupListenerAndWakeLock() {
        if (telephonyManager != null) {
            try {
                telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE);
            } catch (Exception ignored) {
            }
        }
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                }
            } catch (Exception ignored) {
            }
            wakeLock = null;
        }
    }
}
