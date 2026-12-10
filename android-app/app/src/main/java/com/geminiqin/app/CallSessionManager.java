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
 * Manages outbound Yemot HaMashiach voice calls, 8kHz PCM AudioRecord capture
 * (with VOICE_CALL -> VOICE_DOWNLINK -> VOICE_COMMUNICATION -> MIC fallback),
 * WAV backup saving, and DTMF/FSK demodulation with graceful voice fallback.
 */
public final class CallSessionManager {

    public interface Callback {
        void onStateChanged(boolean active, String statusText);
        void onRecordingTick(int elapsedSeconds);
        void onTextDecoded(String decodedText, String backupWavPath, int durationSec);
        void onVoiceRecorded(String wavPath, int durationSec, boolean isFallbackFromText);
        void onSessionError(String message);
    }

    private static final int SAMPLE_RATE = 8000;
    private static final int MAX_RECORD_SECONDS = 90;
    private static final int MAX_SAMPLES = SAMPLE_RATE * MAX_RECORD_SECONDS;

    private final Context appContext;
    private final TelephonyManager telephonyManager;
    private final Handler mainHandler;
    private final Callback callback;

    private volatile boolean sessionActive = false;
    private volatile boolean recording = false;
    private volatile boolean seenOffhook = false;
    private volatile char activeMode = DtmfCodec.MODE_DTMF_TEXT;
    private volatile int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;

    private AudioRecord audioRecord;
    private Thread recordThread;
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
                int elapsed = (int) ((System.currentTimeMillis() - recordStartMs) / 1000L);
                callback.onRecordingTick(elapsed);
                mainHandler.postDelayed(this, 500L);
            }
        }
    };

    public CallSessionManager(Context context, Callback callback) {
        this.appContext = context.getApplicationContext();
        this.telephonyManager = (TelephonyManager) appContext.getSystemService(Context.TELEPHONY_SERVICE);
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.callback = callback;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    public void startCallSession(
            String phone,
            String extensionPath,
            int initialPauses,
            String promptText,
            char mode,
            int audioSource) {
        if (sessionActive) {
            return;
        }
        this.activeMode = mode;
        this.preferredAudioSource = audioSource;
        this.sessionActive = true;
        this.seenOffhook = false;
        this.recording = false;
        this.pcmSampleCount = 0;

        acquireWakeLock();
        if (telephonyManager != null) {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        }

        final String dialString = DtmfCodec.buildDialString(
                phone, extensionPath, initialPauses, promptText, mode);

        final String extLabel = (extensionPath == null || extensionPath.trim().isEmpty())
                ? "1,1" : extensionPath.trim();
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onStateChanged(true, appContext.getString(R.string.status_dialing, extLabel));
            }
        });

        try {
            // Keep literal ',' pauses for Android 4.4.4 KitKat telephony; only encode '#' as %23
            String encodedDial = dialString.replace("#", "%23");
            Uri callUri = Uri.parse("tel:" + encodedDial);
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
                    callback.onStateChanged(false, "");
                    callback.onSessionError(err);
                }
            });
        }
    }

    /**
     * Allows the user to manually stop recording & finalize at any moment via the red Stop button.
     */
    public void stopAndFinalizeManually() {
        if (!sessionActive) {
            return;
        }
        finalizeSession();
    }

    public void release() {
        recording = false;
        sessionActive = false;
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
        this.pcmBuffer = new short[SAMPLE_RATE * 16]; // grows dynamically up to MAX_SAMPLES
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
                short[] chunk = new short[800]; // 100ms chunks at 8kHz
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
            // Skip duplicates already attempted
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
                // Try next source in fallback chain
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
        mainHandler.removeCallbacks(tickRunnable);
        cleanupListenerAndWakeLock();

        final Thread worker = recordThread;
        final char modeSnapshot = activeMode;

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onStateChanged(true, appContext.getString(R.string.status_decoding));
            }
        });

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
                            callback.onStateChanged(false, "");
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

                // Voice mode: directly deliver playable voice recording
                if (modeSnapshot == DtmfCodec.MODE_VOICE) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onStateChanged(false, "");
                            if (finalWavPath != null) {
                                callback.onVoiceRecorded(finalWavPath, durationSec, false);
                            } else {
                                callback.onSessionError(appContext.getString(R.string.status_empty_recording));
                            }
                        }
                    });
                    return;
                }

                // Text modes: run DTMF or FSK demodulator (with cross-check fallback)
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
                        callback.onStateChanged(false, "");
                        if (finalDecoded != null && !finalDecoded.trim().isEmpty()) {
                            callback.onTextDecoded(finalDecoded.trim(), finalWavPath, durationSec);
                        } else if (finalWavPath != null) {
                            // Graceful fallback to playable voice bubble if GSM noise corrupted CRC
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
                wakeLock.acquire(120000L);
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
