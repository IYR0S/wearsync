package com.geminiqin.app;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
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
 * Pure-Number Stealth Call Session Manager for Xiaomi Qin 1s+ (Android 4.4.4 KitKat).
 *
 * Key Fix (v2.1):
 *   - ALWAYS dials ONLY pure digits via Uri.fromParts("tel", cleanPhone, null) — ZERO commas,
 *     ZERO '#' -> NEVER triggers Spreadtrum/carrier "Invalid Number" ("מספר לא תקין")!
 *   - Dual-Probe Ad + D*D Ready-Beacon Auto-Sync in ONE call:
 *       1. t = 2.2s after OFFHOOK: sends first extension digit ('1').
 *       2. t = 5.0s: probes second extension digit ('1') and listens for Yemot ready.wav (D*D).
 *          - If no ad is playing (repeat call within 14 min): D*D arrives in ~2.5s -> sends immediately!
 *          - If 23s Yemot ad IS playing: stays 100% silent until adDelaySec (24s), sends '1' again,
 *            waits for D*D, then sends 0099<PAYLOAD>!
 *   - StealthCallHelper hides InCallUI, mutes earpiece during the ad and reply, and hangs up
 *     silently via ITelephony.endCall() the instant Gemini's DTMF text passes CRC-16!
 */
public final class CallSessionManager {

    public interface Callback {
        void onThinkingChanged(boolean thinking, String statusText);
        void onTextDecoded(String decodedText, String backupWavPath, int durationSec);
        void onVoiceRecorded(String wavPath, int durationSec, boolean isFallbackFromText);
        void onSessionError(String message);
    }

    private static final int SAMPLE_RATE = 8000;
    private static final int MAX_RECORD_SECONDS = 125;
    private static final int MAX_SAMPLES = SAMPLE_RATE * MAX_RECORD_SECONDS;

    private final Context appContext;
    private final AppPrefs prefs;
    private final TelephonyManager telephonyManager;
    private final StealthCallHelper stealthHelper;
    private final Handler mainHandler;
    private final Callback callback;
    private final Object stateLock = new Object();

    private volatile boolean sessionActive = false;
    private volatile boolean recording = false;
    private volatile boolean seenOffhook = false;
    private volatile boolean replyDelivered = false;
    private volatile boolean activeStealth = true;
    private volatile char activeMode = DtmfCodec.MODE_DTMF_TEXT;
    private volatile int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;
    private volatile String activePrompt = "";
    private volatile String activeFirstExt = "1";
    private volatile String activeRestExt = "1";
    private volatile int activeAdDelaySec = AppPrefs.DEFAULT_AD_DELAY_SEC;
    private volatile int replyScanStartSample = 0;

    private AudioRecord audioRecord;
    private Thread recordThread;
    private Thread workerThread;
    private short[] pcmBuffer;
    private int pcmSampleCount = 0;
    private long sessionStartMs = 0L;
    private PowerManager.WakeLock wakeLock;

    private final Runnable offhookWatchdog = new Runnable() {
        @Override
        public void run() {
            synchronized (stateLock) {
                if (!sessionActive || seenOffhook || replyDelivered) {
                    return;
                }
                replyDelivered = true;
            }
            StealthCallHelper.endCallSilently(telephonyManager);
            cleanupSessionState();
            postThinking(false, "");
            final String err = appContext.getString(R.string.status_connection_error);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    callback.onSessionError(err);
                }
            });
        }
    };

    private final PhoneStateListener phoneStateListener = new PhoneStateListener() {
        @Override
        public void onCallStateChanged(int state, String incomingNumber) {
            boolean shouldStart = false;
            boolean shouldFinalize = false;
            synchronized (stateLock) {
                if (!sessionActive) {
                    return;
                }
                if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
                    if (!seenOffhook) {
                        seenOffhook = true;
                        shouldStart = true;
                    }
                } else if (state == TelephonyManager.CALL_STATE_IDLE) {
                    if (seenOffhook) {
                        shouldFinalize = true;
                    }
                }
            }
            if (shouldStart) {
                mainHandler.removeCallbacks(offhookWatchdog);
                if (activeStealth) {
                    stealthHelper.enforceMuteInCall();
                    stealthHelper.bringActivityToFront(MainActivity.class);
                }
                startAudioCapture();
                startSessionWorker();
            } else if (shouldFinalize) {
                finalizeSession();
            }
        }
    };

    public CallSessionManager(Context context, Callback callback) {
        this.appContext = context.getApplicationContext();
        this.prefs = new AppPrefs(appContext);
        this.telephonyManager = (TelephonyManager) appContext.getSystemService(Context.TELEPHONY_SERVICE);
        this.stealthHelper = new StealthCallHelper(appContext);
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.callback = callback;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    public void sendMessage(
            String phone,
            String extensionPath,
            int fullAdDelaySec,
            String promptText,
            char mode,
            int audioSource,
            boolean stealthMode,
            boolean darkMode) {
        synchronized (stateLock) {
            if (sessionActive) {
                return;
            }
            sessionActive = true;
            seenOffhook = false;
            recording = false;
            replyDelivered = false;
            pcmSampleCount = 0;
            replyScanStartSample = 0;
            maxCapturedAbs = 0;
            checkedMuteCapture = false;
            sessionStartMs = System.currentTimeMillis();
        }

        String cleanPhone = sanitizePhoneDigits(phone);
        if (cleanPhone.isEmpty()) {
            cleanPhone = DtmfCodec.DEFAULT_PHONE;
        }
        parseExtensionPath(extensionPath);
        this.activeAdDelaySec = Math.max(4, Math.min(60, fullAdDelaySec));
        this.activePrompt = (promptText == null) ? "" : promptText.trim();
        this.activeMode = mode;
        this.preferredAudioSource = audioSource;
        this.activeStealth = stealthMode;

        acquireWakeLock();
        if (telephonyManager != null) {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        }

        String statusLabel = appContext.getString(R.string.status_thinking);
        postThinking(true, statusLabel);

        if (activeStealth) {
            stealthHelper.muteCallAudio();
            stealthHelper.coverDialTransition(MainActivity.class, darkMode, statusLabel);
        }

        mainHandler.removeCallbacks(offhookWatchdog);
        mainHandler.postDelayed(offhookWatchdog, 16000L);

        try {
            // PURE digits ONLY (no commas, no '#') -> NEVER "Invalid Number" on Spreadtrum/VoLTE!
            Uri callUri = Uri.fromParts("tel", cleanPhone, null);
            Intent intent = new Intent(Intent.ACTION_CALL, callUri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appContext.startActivity(intent);
        } catch (Exception e) {
            cleanupSessionState();
            postThinking(false, "");
            final String err = appContext.getString(R.string.status_connection_error);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    callback.onSessionError(err);
                }
            });
        }
    }

    private void startSessionWorker() {
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 1. Wait 2.2s for Yemot main menu to answer, then send first extension ('1')
                    if (!sleepWhileActive(2200L)) return;
                    if (activeStealth) stealthHelper.enforceMuteInCall();

                    if (!activeFirstExt.isEmpty()) {
                        stealthHelper.sendDtmfSequence(telephonyManager, activeFirstExt);
                    }
                    long afterFirstExtMs = System.currentTimeMillis();

                    // 2. Dual-Probe Ad Handling:
                    //    Probe second ext ('1') at +2.6s. If no Yemot ad is playing, D*D arrives in ~2.5s!
                    boolean readyDetected = false;
                    if (!activeRestExt.isEmpty()) {
                        if (!sleepWhileActive(2600L)) return;
                        int scanFrom = getSampleCount();
                        stealthHelper.sendDtmfSequence(telephonyManager, activeRestExt);
                        readyDetected = waitForReadyBeacon(scanFrom, 5200L);

                        // If no D*D arrived, Yemot's 23s commercial is playing -> wait silently & send '1' again!
                        if (!readyDetected && sessionActive && !replyDelivered) {
                            long elapsedSinceFirst = System.currentTimeMillis() - afterFirstExtMs;
                            long targetWaitMs = activeAdDelaySec * 1000L;
                            long remainingMs = targetWaitMs - elapsedSinceFirst;
                            if (remainingMs > 800L) {
                                if (!sleepWhileActive(remainingMs)) return;
                            }
                            if (!sessionActive || replyDelivered) return;
                            scanFrom = getSampleCount();
                            stealthHelper.sendDtmfSequence(telephonyManager, activeRestExt);
                            waitForReadyBeacon(scanFrom, 6500L);
                        }
                    } else {
                        waitForReadyBeacon(getSampleCount(), 4500L);
                    }

                    if (!sessionActive || replyDelivered) return;

                    // 3. Send framed 0099<PAYLOAD> (Worker uses sec_wait=3 -> ZERO '#' needed!)
                    if (!sleepWhileActive(350L)) return;
                    String framedPayload = DtmfCodec.encodeFramed(activePrompt, activeMode);
                    stealthHelper.sendDtmfSequence(telephonyManager, framedPayload);

                    // Mark start of reply window right after our uplink finishes
                    replyScanStartSample = getSampleCount();
                    if (activeStealth) {
                        stealthHelper.enforceMuteInCall();
                    }

                    // 4. Live-poll downlink for Gemini's DTMF reply (CRC-16 validated)
                    long deadline = System.currentTimeMillis() + 62000L;
                    while (sessionActive && !replyDelivered && System.currentTimeMillis() < deadline) {
                        if (!sleepWhileActive(650L)) return;
                        if (activeStealth) {
                            stealthHelper.enforceMuteInCall();
                        }
                        if (activeMode == DtmfCodec.MODE_VOICE) {
                            continue;
                        }
                        String decoded = tryDecodeReplyWindow();
                        if (decoded != null && !decoded.trim().isEmpty()) {
                            synchronized (stateLock) {
                                if (replyDelivered) return;
                                replyDelivered = true;
                            }
                            prefs.markCallSucceeded();
                            final String cleanReply = decoded.trim();
                            final int durSec = Math.max(1, (int) ((System.currentTimeMillis() - sessionStartMs) / 1000L));

                            StealthCallHelper.endCallSilently(telephonyManager);
                            cleanupSessionState();

                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    callback.onThinkingChanged(false, "");
                                    callback.onTextDecoded(cleanReply, null, durSec);
                                }
                            });
                            return;
                        }
                    }

                    if (sessionActive && !replyDelivered) {
                        StealthCallHelper.endCallSilently(telephonyManager);
                        finalizeSession();
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "GeminiQin-Session");
        workerThread.start();
    }

    private boolean sleepWhileActive(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (sessionActive && !replyDelivered) {
            long rem = end - System.currentTimeMillis();
            if (rem <= 0) return true;
            try {
                Thread.sleep(Math.min(rem, 300L));
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }

    private boolean waitForReadyBeacon(int fromSample, long maxWaitMs) {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        while (sessionActive && !replyDelivered && System.currentTimeMillis() < deadline) {
            if (!sleepWhileActive(350L)) return false;
            short[] snap;
            synchronized (this) {
                if (pcmBuffer == null || pcmSampleCount <= fromSample + 800) {
                    continue;
                }
                int len = Math.min(pcmSampleCount - fromSample, SAMPLE_RATE * 6);
                int start = pcmSampleCount - len;
                snap = new short[len];
                System.arraycopy(pcmBuffer, start, snap, 0, len);
            }
            if (DtmfDemodulator.containsReadyBeacon(snap, 0, snap.length)) {
                return true;
            }
        }
        return false;
    }

    private synchronized int getSampleCount() {
        return pcmSampleCount;
    }

    private String tryDecodeReplyWindow() {
        short[] slice;
        int len;
        synchronized (this) {
            if (pcmBuffer == null) return null;
            int start = Math.max(0, Math.min(replyScanStartSample, pcmSampleCount));
            len = pcmSampleCount - start;
            if (len < SAMPLE_RATE * 2) return null;
            int maxTail = SAMPLE_RATE * 36;
            if (len > maxTail) {
                start = pcmSampleCount - maxTail;
                len = maxTail;
            }
            slice = new short[len];
            System.arraycopy(pcmBuffer, start, slice, 0, len);
        }
        if (activeMode == DtmfCodec.MODE_FSK) {
            String fsk = FskDemodulator.decode(slice, len);
            if (fsk != null) return fsk;
            return DtmfDemodulator.decode(slice, len);
        }
        return DtmfDemodulator.decode(slice, len);
    }

    public void cancelSession() {
        synchronized (stateLock) {
            if (!sessionActive) return;
            replyDelivered = true;
        }
        StealthCallHelper.endCallSilently(telephonyManager);
        cleanupSessionState();
        postThinking(false, "");
    }

    public void release() {
        synchronized (stateLock) {
            replyDelivered = true;
        }
        cleanupSessionState();
    }

    private void cleanupSessionState() {
        mainHandler.removeCallbacks(offhookWatchdog);
        synchronized (stateLock) {
            sessionActive = false;
            recording = false;
        }
        if (workerThread != null && workerThread != Thread.currentThread()) {
            workerThread.interrupt();
        }
        workerThread = null;
        cleanupListenerAndWakeLock();
        stopAudioRecordQuietly();
        synchronized (this) {
            pcmBuffer = null;
            pcmSampleCount = 0;
        }
        stealthHelper.dismissVeil();
        stealthHelper.restoreCallAudio();
    }

    private void startAudioCapture() {
        if (recording) return;
        final int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        final int readBufBytes = Math.max(minBuf, 1600);
        AudioRecord rec = openAudioRecordWithFallback(readBufBytes);
        if (rec == null) return;

        this.audioRecord = rec;
        synchronized (this) {
            this.pcmBuffer = new short[SAMPLE_RATE * 16];
            this.pcmSampleCount = 0;
        }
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
                    if (currentRec == null) break;
                    int read = currentRec.read(chunk, 0, chunk.length);
                    if (read > 0) {
                        appendSamples(chunk, read);
                        if (pcmSampleCount >= MAX_SAMPLES) {
                            recording = false;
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
            boolean dup = false;
            for (int j = 0; j < i; j++) {
                if (fallbackChain[j] == source) { dup = true; break; }
            }
            if (dup) continue;
            try {
                AudioRecord rec = new AudioRecord(
                        source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, bufferSizeBytes * 2);
                if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    return rec;
                }
                rec.release();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private int maxCapturedAbs = 0;
    private boolean checkedMuteCapture = false;

    private synchronized void appendSamples(short[] chunk, int count) {
        if (pcmBuffer == null) return;
        for (int i = 0; i < count; i++) {
            int a = Math.abs((int) chunk[i]);
            if (a > maxCapturedAbs) maxCapturedAbs = a;
        }
        int needed = pcmSampleCount + count;
        if (needed > MAX_SAMPLES) {
            count = MAX_SAMPLES - pcmSampleCount;
            if (count <= 0) return;
            needed = pcmSampleCount + count;
        }
        if (needed > pcmBuffer.length) {
            int newCap = Math.min(MAX_SAMPLES, Math.max(needed, pcmBuffer.length * 2));
            pcmBuffer = Arrays.copyOf(pcmBuffer, newCap);
        }
        System.arraycopy(chunk, 0, pcmBuffer, pcmSampleCount, count);
        pcmSampleCount += count;

        // If 2.2s of capture is pure digital zero, fallback-unmute RX stream (earpiece vol 0)
        if (!checkedMuteCapture && pcmSampleCount >= SAMPLE_RATE * 2 + 1600) {
            checkedMuteCapture = true;
            if (maxCapturedAbs < 12 && activeStealth) {
                stealthHelper.fallbackUnmuteVoiceStreamOnly();
            }
        }
    }

    private void finalizeSession() {
        final boolean wasDelivered;
        final char modeSnapshot;
        final int scanStart;
        synchronized (stateLock) {
            if (!sessionActive) return;
            wasDelivered = this.replyDelivered;
            modeSnapshot = this.activeMode;
            scanStart = this.replyScanStartSample;
            sessionActive = false;
            recording = false;
        }

        mainHandler.removeCallbacks(offhookWatchdog);
        stealthHelper.abortPlayback();
        if (workerThread != null && workerThread != Thread.currentThread()) {
            workerThread.interrupt();
        }
        workerThread = null;
        cleanupListenerAndWakeLock();
        stealthHelper.dismissVeil();
        stealthHelper.restoreCallAudio();

        final Thread recWorker = recordThread;
        recordThread = null;

        new Thread(new Runnable() {
            @Override
            public void run() {
                stopAudioRecordQuietly();
                if (recWorker != null) {
                    try {
                        recWorker.join(800L);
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

                if (wasDelivered) {
                    postThinking(false, "");
                    return;
                }

                if (modeSnapshot != DtmfCodec.MODE_VOICE && samplesSnapshot != null && countSnapshot >= SAMPLE_RATE) {
                    int start = Math.max(0, Math.min(scanStart, countSnapshot));
                    int len = countSnapshot - start;
                    String decoded = (len >= SAMPLE_RATE)
                            ? DtmfDemodulator.decodeRange(samplesSnapshot, start, len)
                            : null;
                    if (decoded == null) {
                        decoded = DtmfDemodulator.decode(samplesSnapshot, countSnapshot);
                    }
                    if (decoded == null) {
                        decoded = FskDemodulator.decode(samplesSnapshot, countSnapshot);
                    }
                    if (decoded != null && !decoded.trim().isEmpty()) {
                        prefs.markCallSucceeded();
                        final String clean = decoded.trim();
                        final int durSec = Math.max(1, Math.round(countSnapshot / (float) SAMPLE_RATE));
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                callback.onThinkingChanged(false, "");
                                callback.onTextDecoded(clean, null, durSec);
                            }
                        });
                        return;
                    }
                }

                if (modeSnapshot == DtmfCodec.MODE_VOICE && samplesSnapshot != null && countSnapshot >= SAMPLE_RATE / 2) {
                    final int durationSec = Math.max(1, Math.round(countSnapshot / (float) SAMPLE_RATE));
                    File recordingsDir = new File(appContext.getFilesDir(), "recordings");
                    File wavFile = new File(recordingsDir, "gemini_" + System.currentTimeMillis() + ".wav");
                    String savedPath = null;
                    try {
                        FskDemodulator.writeWavFile(wavFile, samplesSnapshot, countSnapshot, SAMPLE_RATE);
                        savedPath = wavFile.getAbsolutePath();
                    } catch (IOException ignored) {
                    }
                    final String finalWav = savedPath;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onThinkingChanged(false, "");
                            if (finalWav != null) {
                                callback.onVoiceRecorded(finalWav, durationSec, false);
                            }
                        }
                    });
                    return;
                }

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onThinkingChanged(false, "");
                        callback.onSessionError(appContext.getString(R.string.status_retry_clean));
                    }
                });
            }
        }, "GeminiQin-Finalize").start();
    }

    private void parseExtensionPath(String extPath) {
        String ext = (extPath == null || extPath.trim().isEmpty())
                ? DtmfCodec.DEFAULT_EXTENSION_PATH : extPath.trim();
        int commaIdx = ext.indexOf(',');
        if (commaIdx > 0 && commaIdx < ext.length() - 1) {
            activeFirstExt = ext.substring(0, commaIdx).trim();
            activeRestExt = ext.substring(commaIdx + 1).trim();
        } else if (ext.length() >= 2) {
            activeFirstExt = ext.substring(0, 1);
            activeRestExt = ext.substring(1);
        } else {
            activeFirstExt = ext;
            activeRestExt = "";
        }
    }

    private static String sanitizePhoneDigits(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= '0' && c <= '9') || c == '+' || c == '*') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void postThinking(final boolean thinking, final String text) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onThinkingChanged(thinking, text);
            }
        });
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
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GeminiQin:StealthCall");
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
