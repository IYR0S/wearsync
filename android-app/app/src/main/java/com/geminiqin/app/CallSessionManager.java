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
 * Pure DTMF-first Call Session Manager for Xiaomi Qin 1s+ (Android 4.4.4 KitKat):
 *   - ZERO TTS — 100% DTMF text uplink & DTMF/FSK downlink.
 *   - Dials clean phone digits ONLY (tel:0772224568) to avoid Spreadtrum VoLTE "Call not sent".
 *   - Accounts for Yemot opening commercials with configurable Ad Delay countdown + instant
 *     1-tap "הקש 1,3" button (or manual physical keypad).
 *   - Listens LIVE on the 8kHz AudioRecord stream for Yemot's ready.wav beacon (D * D).
 *     The exact millisecond D * D is detected, automatically transmits the encoded DTMF
 *     payload (3<encoded_hebrew><checksum>#) at clean distortion-free volume!
 *   - Also provides 1-tap "📡 שלח DTMF" button in case user wants to send/re-send payload manually.
 *   - On hangup (or manual Stop), decodes Gemini's DTMF/FSK reply back into exact Hebrew text
 *     (with graceful fallback to playable voice bubble if GSM noise corrupts CRC).
 */
public final class CallSessionManager {

    public interface Callback {
        void onStateChanged(boolean active, String statusText, boolean canSendExt, boolean canSendPayload);
        void onRecordingTick(int elapsedSeconds);
        void onTextDecoded(String decodedText, String backupWavPath, int durationSec);
        void onVoiceRecorded(String wavPath, int durationSec, boolean isFallbackFromText);
        void onSessionError(String message);
    }

    private static final int SAMPLE_RATE = 8000;
    private static final int MAX_RECORD_SECONDS = 150;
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
    private volatile char activeMode = DtmfCodec.MODE_DTMF_TEXT;
    private volatile int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;
    private volatile String activeExtensionPath = DtmfCodec.DEFAULT_EXTENSION_PATH;
    private volatile int activeAdDelaySec = AppPrefs.DEFAULT_AD_DELAY_SEC;
    private volatile String pendingDtmfPayload = null;
    private volatile boolean extensionSent = false;
    private volatile boolean payloadSent = false;
    private volatile boolean triggerExtEarly = false;
    private volatile boolean triggerPayloadManual = false;
    private volatile boolean busySendingDtmf = false;

    private AudioRecord audioRecord;
    private Thread recordThread;
    private Thread controlThread;
    private short[] pcmBuffer;
    private int pcmSampleCount = 0;
    private long recordStartMs = 0L;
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
                    startCallControlThread();
                }
            } else if (state == TelephonyManager.CALL_STATE_IDLE) {
                if (seenOffhook) {
                    finalizeSession();
                }
            }
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (sessionActive && recording) {
                if (payloadSent && !busySendingDtmf) {
                    int elapsed = (int) ((System.currentTimeMillis() - recordStartMs) / 1000L);
                    callback.onRecordingTick(elapsed);
                }
                mainHandler.postDelayed(this, 500L);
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

    public void startCallSession(
            String phone,
            String extensionPath,
            int adDelaySec,
            String promptText,
            char mode,
            int audioSource) {
        if (sessionActive) {
            return;
        }
        String cleanPhone = sanitizePhoneDigits(phone);
        this.activeMode = mode;
        this.preferredAudioSource = audioSource;
        this.activeExtensionPath = (extensionPath == null) ? "" : extensionPath.trim();
        this.activeAdDelaySec = Math.max(0, adDelaySec);
        String cleanPrompt = (promptText == null) ? "" : promptText.trim();
        this.pendingDtmfPayload = DtmfCodec.encode(cleanPrompt, mode) + "#";

        this.sessionActive = true;
        this.seenOffhook = false;
        this.recording = false;
        this.extensionSent = false;
        this.payloadSent = false;
        this.triggerExtEarly = false;
        this.triggerPayloadManual = false;
        this.busySendingDtmf = false;
        this.pcmSampleCount = 0;

        acquireWakeLock();
        if (telephonyManager != null) {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        }

        final String extLabel = activeExtensionPath.isEmpty() ? "1,3" : activeExtensionPath;
        postState(true, appContext.getString(R.string.status_dialing, extLabel), true, true);

        try {
            // Pure phone digits ONLY — never fails on Spreadtrum VoLTE / Qin 1s+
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
                    callback.onStateChanged(false, "", false, false);
                    callback.onSessionError(err);
                }
            });
        }
    }

    /**
     * Triggered when user taps "הקש 1,3" as soon as the Yemot commercial ends.
     */
    public void triggerExtensionNow() {
        if (!sessionActive) {
            return;
        }
        synchronized (controlLock) {
            triggerExtEarly = true;
            controlLock.notifyAll();
        }
        if (extensionSent && !busySendingDtmf) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    transmitDtmfString(activeExtensionPath, 300, 350, R.string.status_dialing_ext, activeExtensionPath);
                }
            }, "GeminiQin-ManualExt").start();
        }
    }

    /**
     * Triggered when user taps "📡 שלח DTMF" to immediately send/resend the encoded DTMF payload.
     */
    public void triggerPayloadNow() {
        if (!sessionActive || pendingDtmfPayload == null) {
            return;
        }
        synchronized (controlLock) {
            triggerExtEarly = true;
            triggerPayloadManual = true;
            controlLock.notifyAll();
        }
        if (payloadSent && !busySendingDtmf) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    transmitDtmfString(pendingDtmfPayload, 150, 110, R.string.status_sending_dtmf, "");
                }
            }, "GeminiQin-ManualPayload").start();
        }
    }

    private void startCallControlThread() {
        controlThread = new Thread(new Runnable() {
            @Override
            public void run() {
                // Phase 1: Wait for Yemot opening commercial (or manual skip / ready beacon)
                if (activeAdDelaySec <= 0) {
                    postState(true, appContext.getString(R.string.status_wait_ad_manual, activeExtensionPath), true, true);
                    while (sessionActive && !triggerExtEarly && !triggerPayloadManual && !checkBeaconInRecentAudio()) {
                        waitOnControlLock(350L);
                    }
                } else {
                    for (int sec = activeAdDelaySec; sec > 0 && sessionActive && !triggerExtEarly && !triggerPayloadManual; sec--) {
                        postState(true, appContext.getString(R.string.status_wait_ad_fmt, sec), true, true);
                        for (int q = 0; q < 4 && sessionActive && !triggerExtEarly && !triggerPayloadManual; q++) {
                            if (checkBeaconInRecentAudio()) {
                                triggerExtEarly = true;
                                extensionSent = true;
                                break;
                            }
                            waitOnControlLock(250L);
                        }
                    }
                }
                if (!sessionActive) {
                    return;
                }

                // Phase 2: Send extension path (e.g. 1,3) unless already inside ext 1/3 (beacon heard)
                if (!extensionSent && !triggerPayloadManual && activeExtensionPath != null && !activeExtensionPath.isEmpty()) {
                    transmitDtmfString(activeExtensionPath, 300, 350, R.string.status_dialing_ext, activeExtensionPath);
                    extensionSent = true;
                }
                if (!sessionActive) {
                    return;
                }

                // Phase 3: Listen LIVE for Yemot ext 1/3 ready.wav beacon (D * D) up to 12 seconds
                //          (or send immediately if user tapped "שלח DTMF").
                boolean beaconDetected = checkBeaconInRecentAudio();
                if (!beaconDetected && !triggerPayloadManual) {
                    postState(true, appContext.getString(R.string.status_wait_beacon), true, true);
                    long beaconDeadline = System.currentTimeMillis() + 12000L;
                    while (sessionActive && !triggerPayloadManual && System.currentTimeMillis() < beaconDeadline) {
                        if (checkBeaconInRecentAudio()) {
                            beaconDetected = true;
                            break;
                        }
                        waitOnControlLock(250L);
                    }
                }
                if (!sessionActive) {
                    return;
                }

                if (beaconDetected) {
                    // Brief guard after D*D finishes so Yemot read() is cleanly open
                    if (!sleepInterruptible(300L)) {
                        return;
                    }
                }

                // Phase 4: Transmit encoded DTMF payload (e.g. 326130614...#)
                if (pendingDtmfPayload != null && !pendingDtmfPayload.isEmpty()) {
                    transmitDtmfString(pendingDtmfPayload, 150, 110, R.string.status_sending_dtmf, "");
                    payloadSent = true;
                    postState(true, appContext.getString(R.string.status_waiting_reply), false, true);
                }
            }
        }, "GeminiQin-DtmfControl");
        controlThread.start();
    }

    private void waitOnControlLock(long ms) {
        synchronized (controlLock) {
            try {
                controlLock.wait(ms);
            } catch (InterruptedException ignored) {
            }
        }
    }

    /**
     * Checks the last 1.6 seconds of live captured PCM audio for Yemot's ready.wav beacon (D * D).
     */
    private boolean checkBeaconInRecentAudio() {
        short[] snapshot;
        int len;
        synchronized (this) {
            if (pcmBuffer == null || pcmSampleCount < 3200) {
                return false;
            }
            int windowLen = Math.min(pcmSampleCount, SAMPLE_RATE * 2); // last 2.0s
            int start = pcmSampleCount - windowLen;
            snapshot = new short[windowLen];
            System.arraycopy(pcmBuffer, start, snapshot, 0, windowLen);
            len = windowLen;
        }
        return DtmfDemodulator.containsReadyBeacon(snapshot, 0, len);
    }

    private void transmitDtmfString(String seq, int toneMs, int gapMs, int statusResId, String statusArg) {
        if (seq == null || seq.isEmpty() || !sessionActive) {
            return;
        }
        busySendingDtmf = true;
        String statusText = (statusArg == null || statusArg.isEmpty())
                ? appContext.getString(statusResId)
                : appContext.getString(statusResId, statusArg);
        postState(true, statusText, true, true);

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
            if (!sleepInterruptible(300L)) {
                return;
            }

            tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
            for (int i = 0; i < seq.length() && sessionActive; i++) {
                char ch = seq.charAt(i);
                if (ch == ',') {
                    if (!sleepInterruptible(2200L)) {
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
            final boolean active,
            final String text,
            final boolean canSendExt,
            final boolean canSendPayload) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onStateChanged(active, text, canSendExt, canSendPayload);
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
        busySendingDtmf = false;
        synchronized (controlLock) {
            controlLock.notifyAll();
        }
        if (controlThread != null) {
            controlThread.interrupt();
        }
        mainHandler.removeCallbacks(tickRunnable);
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
        this.recordStartMs = System.currentTimeMillis();

        try {
            rec.startRecording();
        } catch (IllegalStateException e) {
            recording = false;
            stopAudioRecordQuietly();
            return;
        }

        mainHandler.post(tickRunnable);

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
        sessionActive = false;
        recording = false;
        busySendingDtmf = false;
        synchronized (controlLock) {
            controlLock.notifyAll();
        }
        if (controlThread != null) {
            controlThread.interrupt();
        }
        mainHandler.removeCallbacks(tickRunnable);
        cleanupListenerAndWakeLock();

        final Thread worker = recordThread;
        final char modeSnapshot = activeMode;

        postState(true, appContext.getString(R.string.status_decoding), false, false);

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

                if (samplesSnapshot == null || countSnapshot < SAMPLE_RATE / 4) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onStateChanged(false, "", false, false);
                            callback.onSessionError(appContext.getString(R.string.status_empty_recording));
                        }
                    });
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
                            callback.onStateChanged(false, "", false, false);
                            if (finalWavPath != null) {
                                callback.onVoiceRecorded(finalWavPath, durationSec, false);
                            } else {
                                callback.onSessionError(appContext.getString(R.string.status_empty_recording));
                            }
                        }
                    });
                    return;
                }

                // Decode DTMF (primary) or FSK (backup)
                String decoded = null;
                if (modeSnapshot == DtmfCodec.MODE_DTMF_TEXT) {
                    decoded = DtmfDemodulator.decode(samplesSnapshot, countSnapshot);
                    if (decoded == null) {
                        decoded = FskDemodulator.decode(samplesSnapshot, countSnapshot);
                    }
                } else if (modeSnapshot == DtmfCodec.MODE_FSK) {
                    decoded = FskDemodulator.decode(samplesSnapshot, countSnapshot);
                    if (decoded == null) {
                        decoded = DtmfDemodulator.decode(samplesSnapshot, countSnapshot);
                    }
                }

                final String finalDecoded = decoded;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onStateChanged(false, "", false, false);
                        if (finalDecoded != null && !finalDecoded.trim().isEmpty()) {
                            callback.onTextDecoded(finalDecoded.trim(), finalWavPath, durationSec);
                        } else if (finalWavPath != null) {
                            callback.onVoiceRecorded(finalWavPath, durationSec, true);
                        } else {
                            callback.onSessionError(appContext.getString(R.string.status_empty_recording));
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
                wakeLock.acquire(180000L);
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
