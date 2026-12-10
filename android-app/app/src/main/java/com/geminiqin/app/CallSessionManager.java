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
 * Wi-Fi-Like Stealth RFC-2833 Call Session Manager for Xiaomi Qin 1s+ (Android 4.4.4 KitKat).
 *
 * Why v2.0 works where speakerphone ToneGenerator failed:
 *   - Uses real carrier-grade RFC-2833 post-dial DTMF via Android RIL:
 *       tel:0772224568,1,<adCommas>,1,,0099<PAYLOAD>   (ZERO '#' -> no USSD error!)
 *   - 100% immune to hardware Acoustic Echo Cancellation (AEC) and 100% SILENT!
 *   - StealthCallHelper hides the stock dialer (veil + REORDER_TO_FRONT), mutes earpiece
 *     (STREAM_VOICE_CALL = 0, speaker OFF), and calls ITelephony.endCall() the instant
 *     Gemini's DTMF text reply passes CRC-16 validation.
 *   - Adaptive Ad Cache: 1st call waits ~24s after pressing '1' for Yemot's commercial;
 *     follow-up messages within 14 minutes skip the ad (~10-15s total!), with automatic
 *     silent fallback retry if an unexpected ad plays.
 */
public final class CallSessionManager {

    public interface Callback {
        void onThinkingChanged(boolean thinking, String statusText);
        void onTextDecoded(String decodedText, String backupWavPath, int durationSec);
        void onVoiceRecorded(String wavPath, int durationSec, boolean isFallbackFromText);
        void onSessionError(String message);
    }

    private static final int SAMPLE_RATE = 8000;
    private static final int MAX_RECORD_SECONDS = 120;
    private static final int MAX_SAMPLES = SAMPLE_RATE * MAX_RECORD_SECONDS;
    private static final int LIVE_TAIL_SAMPLES = SAMPLE_RATE * 34;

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
    private volatile boolean usedFastAdSkip = false;
    private volatile boolean alreadyRetriedWithAd = false;
    private volatile boolean activeStealth = true;
    private volatile char activeMode = DtmfCodec.MODE_DTMF_TEXT;
    private volatile int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;
    private volatile String lastPrompt = "";
    private volatile String lastPhone = DtmfCodec.DEFAULT_PHONE;
    private volatile String lastExt = DtmfCodec.DEFAULT_EXTENSION_PATH;
    private volatile int lastFullAdDelaySec = AppPrefs.DEFAULT_AD_DELAY_SEC;

    private AudioRecord audioRecord;
    private Thread recordThread;
    private Thread pollThread;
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
                startLiveDecoderLoop();
            } else if (shouldFinalize) {
                finalizeSession(false);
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
        }
        this.lastPhone = phone;
        this.lastExt = extensionPath;
        this.lastFullAdDelaySec = Math.max(2, fullAdDelaySec);
        this.lastPrompt = (promptText == null) ? "" : promptText.trim();
        this.activeMode = mode;
        this.preferredAudioSource = audioSource;
        this.activeStealth = stealthMode;
        this.alreadyRetriedWithAd = false;

        boolean fastSkip = prefs.canUseFastAdSkip();
        int delayToUse = fastSkip ? AppPrefs.FAST_FOLLOWUP_DELAY_SEC : this.lastFullAdDelaySec;
        launchAttempt(delayToUse, fastSkip, darkMode);
    }

    private void launchAttempt(int adDelaySec, boolean fastSkip, boolean darkMode) {
        synchronized (stateLock) {
            this.usedFastAdSkip = fastSkip;
            this.sessionActive = true;
            this.seenOffhook = false;
            this.recording = false;
            this.replyDelivered = false;
            this.pcmSampleCount = 0;
            this.sessionStartMs = System.currentTimeMillis();
        }

        String dialStr = DtmfCodec.buildStealthPostDialString(
                lastPhone, lastExt, adDelaySec, lastPrompt, activeMode);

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
            // Pure digits + literal ',' pauses ONLY (ZERO '#' -> never triggers USSD "Call not sent")
            Uri callUri = Uri.parse("tel:" + dialStr);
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

    private void startLiveDecoderLoop() {
        pollThread = new Thread(new Runnable() {
            @Override
            public void run() {
                // Max wait: adDelay + 70s for uplink + Gemini 4 HIGH thinking + DTMF reply
                int expectedDelay = usedFastAdSkip ? AppPrefs.FAST_FOLLOWUP_DELAY_SEC : lastFullAdDelaySec;
                long timeoutMs = (expectedDelay + 70L) * 1000L;
                long deadline = System.currentTimeMillis() + timeoutMs;

                while (sessionActive && !replyDelivered && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(800L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!sessionActive || replyDelivered) {
                        return;
                    }
                    if (activeStealth) {
                        stealthHelper.enforceMuteInCall();
                    }

                    if (activeMode == DtmfCodec.MODE_VOICE) {
                        continue;
                    }

                    String decoded = tryLiveDecode();
                    if (decoded != null && !decoded.trim().isEmpty()) {
                        synchronized (stateLock) {
                            if (replyDelivered) {
                                return;
                            }
                            replyDelivered = true;
                        }
                        prefs.markCallSucceeded();
                        final String cleanReply = decoded.trim();
                        final int durSec = Math.max(1, (int) ((System.currentTimeMillis() - sessionStartMs) / 1000L));

                        // Hang up immediately and silently as soon as CRC-16 passes!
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

                // Timed out before call hung up on its own -> silently hang up and finalize/retry
                if (sessionActive && !replyDelivered) {
                    StealthCallHelper.endCallSilently(telephonyManager);
                    finalizeSession(true);
                }
            }
        }, "GeminiQin-LiveDecode");
        pollThread.start();
    }

    private String tryLiveDecode() {
        short[] slice;
        int len;
        synchronized (this) {
            if (pcmBuffer == null || pcmSampleCount < SAMPLE_RATE * 2) {
                return null;
            }
            len = Math.min(pcmSampleCount, LIVE_TAIL_SAMPLES);
            int start = pcmSampleCount - len;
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
            if (!sessionActive && !alreadyRetriedWithAd) {
                return;
            }
            replyDelivered = true; // Prevent auto-retry on manual cancel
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
        if (pollThread != null && pollThread != Thread.currentThread()) {
            pollThread.interrupt();
        }
        pollThread = null;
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

    private void finalizeSession(final boolean fromTimeout) {
        final boolean wasDelivered;
        final char modeSnapshot;
        final boolean wasFastSkip;
        final boolean canRetry;
        synchronized (stateLock) {
            if (!sessionActive) {
                return;
            }
            wasDelivered = this.replyDelivered;
            modeSnapshot = this.activeMode;
            wasFastSkip = this.usedFastAdSkip;
            canRetry = wasFastSkip && !alreadyRetriedWithAd && modeSnapshot != DtmfCodec.MODE_VOICE && !wasDelivered;
            sessionActive = false;
            recording = false;
        }

        mainHandler.removeCallbacks(offhookWatchdog);
        if (pollThread != null && pollThread != Thread.currentThread()) {
            pollThread.interrupt();
        }
        pollThread = null;
        cleanupListenerAndWakeLock();
        stealthHelper.dismissVeil();
        stealthHelper.restoreCallAudio();

        final Thread worker = recordThread;
        recordThread = null;
        new Thread(new Runnable() {
            @Override
            public void run() {
                stopAudioRecordQuietly();
                if (worker != null) {
                    try {
                        worker.join(800L);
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

                // Final full-buffer decode pass before giving up
                if (modeSnapshot != DtmfCodec.MODE_VOICE && samplesSnapshot != null && countSnapshot >= SAMPLE_RATE) {
                    String decoded = DtmfDemodulator.decode(samplesSnapshot, countSnapshot);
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

                // Smart silent retry if we tried fast ad-skip and Yemot actually played an ad!
                if (canRetry && !replyDelivered) {
                    alreadyRetriedWithAd = true;
                    prefs.clearAdCache();
                    postThinking(true, appContext.getString(R.string.status_retrying));
                    try {
                        Thread.sleep(1500L);
                    } catch (InterruptedException ignored) {
                    }
                    if (replyDelivered) {
                        return;
                    }
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!replyDelivered) {
                                launchAttempt(lastFullAdDelaySec, false, prefs.isDarkMode());
                            }
                        }
                    });
                    return;
                }

                // Voice mode (or debug fallback if stealth OFF and audio captured)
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

                // Text mode couldn't decode: show clean Wi-Fi-style retry message (no phone jargon!)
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
