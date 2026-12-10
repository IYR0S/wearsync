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
 * Manages outbound Yemot HaMashiach voice calls on Xiaomi Qin 1s+ (Android 4.4.4 KitKat):
 *   - Dials pure phone digits (tel:0772224568) to avoid Spreadtrum VoLTE "Call not sent"
 *     errors caused by ',' post-dial pauses in ACTION_CALL URIs.
 *   - Once CALL_STATE_OFFHOOK is active, automatically transmits crisp in-band DTMF tones
 *     for the extension path (e.g. "1,1") and optional DTMF payload via ToneGenerator.
 *   - Captures 8kHz 16-bit mono PCM AudioRecord (VOICE_CALL -> VOICE_DOWNLINK ->
 *     VOICE_COMMUNICATION -> MIC fallback), writes .wav backup, and runs DTMF/FSK
 *     demodulation for text modes or delivers playable voice bubble for voice mode.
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
    private static final int MAX_RECORD_SECONDS = 120;
    private static final int MAX_SAMPLES = SAMPLE_RATE * MAX_RECORD_SECONDS;

    private final Context appContext;
    private final TelephonyManager telephonyManager;
    private final AudioManager audioManager;
    private final Handler mainHandler;
    private final Callback callback;

    private volatile boolean sessionActive = false;
    private volatile boolean recording = false;
    private volatile boolean seenOffhook = false;
    private volatile char activeMode = DtmfCodec.MODE_VOICE;
    private volatile int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;
    private volatile String activeExtensionPath = DtmfCodec.DEFAULT_EXTENSION_PATH;
    private volatile int activeInitialPauses = DtmfCodec.DEFAULT_INITIAL_PAUSES;
    private volatile String pendingDtmfPayload = null;
    private volatile boolean sendingExtensionDtmf = false;

    private AudioRecord audioRecord;
    private Thread recordThread;
    private Thread dtmfSenderThread;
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
                    startAutoExtensionDtmf();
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
                if (!sendingExtensionDtmf) {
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
            int initialPauses,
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
        this.activeInitialPauses = Math.max(0, initialPauses);
        this.pendingDtmfPayload = (mode == DtmfCodec.MODE_VOICE)
                ? null
                : (DtmfCodec.encode(promptText, mode) + "#");

        this.sessionActive = true;
        this.seenOffhook = false;
        this.recording = false;
        this.sendingExtensionDtmf = false;
        this.pcmSampleCount = 0;

        acquireWakeLock();
        if (telephonyManager != null) {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        }

        final String extLabel = activeExtensionPath.isEmpty() ? "1,1" : activeExtensionPath;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onStateChanged(true, appContext.getString(R.string.status_dialing, extLabel));
            }
        });

        try {
            // Dial pure phone digits ONLY (no commas!) so Spreadtrum/Qin 1s+ VoLTE never fails
            // with "Call not sent"; extension 1,1 is sent automatically in-call via DTMF tones.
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
                    callback.onStateChanged(false, "");
                    callback.onSessionError(err);
                }
            });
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

    /**
     * Automatically sends in-band DTMF tones for the configured extension path (e.g. "1,1")
     * after the call connects so Yemot HaMashiach routes directly into extension 1/1 without
     * requiring ',' in the ACTION_CALL URI.
     */
    private void startAutoExtensionDtmf() {
        final String ext = activeExtensionPath;
        final String payload = pendingDtmfPayload;
        if ((ext == null || ext.isEmpty()) && (payload == null || payload.isEmpty())) {
            return;
        }

        dtmfSenderThread = new Thread(new Runnable() {
            @Override
            public void run() {
                // Wait for call ring + Yemot answer + greeting (~2.5s + initialPauses * 2s)
                long initialWaitMs = 2500L + (activeInitialPauses * 2000L);
                if (!sleepInterruptible(initialWaitMs)) {
                    return;
                }

                sendingExtensionDtmf = true;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (sessionActive) {
                            callback.onStateChanged(
                                    true,
                                    appContext.getString(R.string.status_dialing_ext, ext));
                        }
                    }
                });

                boolean prevSpeaker = false;
                int prevMusicVol = -1;
                ToneGenerator tg = null;
                try {
                    if (audioManager != null) {
                        prevSpeaker = audioManager.isSpeakerphoneOn();
                        // Speakerphone couples crisp DTMF tones into the uplink mic on KitKat
                        audioManager.setSpeakerphoneOn(true);
                        int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        prevMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                        audioManager.setStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                Math.max(1, (int) (maxVol * 0.85f)),
                                0);
                    }
                    if (!sleepInterruptible(350L)) {
                        return;
                    }

                    tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
                    if (ext != null && !ext.isEmpty()) {
                        sendDtmfSequence(tg, ext, 350, 350);
                    }
                    if (payload != null && !payload.isEmpty() && sessionActive) {
                        if (!sleepInterruptible(3000L)) {
                            return;
                        }
                        sendDtmfSequence(tg, payload, 120, 100);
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
                    sendingExtensionDtmf = false;
                }
            }
        }, "GeminiQin-AutoDtmf");
        dtmfSenderThread.start();
    }

    private void sendDtmfSequence(ToneGenerator tg, String seq, int toneMs, int gapMs) {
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
                Thread.sleep(Math.min(100L, deadline - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                return false;
            }
        }
        return sessionActive;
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
        sendingExtensionDtmf = false;
        if (dtmfSenderThread != null) {
            dtmfSenderThread.interrupt();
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
        sendingExtensionDtmf = false;
        if (dtmfSenderThread != null) {
            dtmfSenderThread.interrupt();
        }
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
