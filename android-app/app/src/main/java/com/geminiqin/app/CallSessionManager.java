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
import android.speech.tts.TextToSpeech;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;

/**
 * Manages outbound Yemot HaMashiach calls on Xiaomi Qin 1s+ (Android 4.4.4 KitKat):
 *   - Always dials clean digits ONLY (tel:0772224568) — never ',' or '#' in ACTION_CALL.
 *   - Accounts for Yemot opening commercials via configurable Ad Delay countdown
 *     plus instant 1-tap manual trigger ("הקש 1,1").
 *   - NEVER sends '#' in Voice mode (1,1 Gemini Deep SIP bridge), avoiding Asterisk/Yemot
 *     blind-transfer / call-forwarding errors.
 *   - Converts typed user prompts into speech via Android TextToSpeech (KitKat API 19 safe)
 *     so typed messages can be spoken directly to Gemini Deep, with honest fallback if no
 *     Hebrew TTS engine is installed on the Qin ROM.
 */
public final class CallSessionManager {

    public interface Callback {
        void onStateChanged(boolean active, String statusText, boolean canSendExt, boolean canSpeakPrompt);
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

    private final Object dtmfLock = new Object();

    private volatile boolean sessionActive = false;
    private volatile boolean recording = false;
    private volatile boolean seenOffhook = false;
    private volatile char activeMode = DtmfCodec.MODE_VOICE;
    private volatile int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;
    private volatile String activeExtensionPath = DtmfCodec.DEFAULT_EXTENSION_PATH;
    private volatile int activeAdDelaySec = AppPrefs.DEFAULT_AD_DELAY_SEC;
    private volatile String activePromptText = "";
    private volatile boolean hasTypedPrompt = false;
    private volatile String pendingDtmfPayload = null;
    private volatile boolean extensionSent = false;
    private volatile boolean triggerExtEarly = false;
    private volatile boolean busySendingAudio = false;

    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private volatile boolean hebrewTtsSupported = false;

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
                if (extensionSent && !busySendingAudio) {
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
        initTts();
    }

    private void initTts() {
        try {
            tts = new TextToSpeech(appContext, new TextToSpeech.OnInitListener() {
                @Override
                public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS && tts != null) {
                        ttsReady = true;
                        int heRes = trySetLocale(new Locale("he", "IL"));
                        if (heRes < 0) {
                            heRes = trySetLocale(new Locale("iw", "IL"));
                        }
                        hebrewTtsSupported = (heRes >= 0);
                        if (!hebrewTtsSupported) {
                            trySetLocale(Locale.US);
                        }
                    }
                }
            });
        } catch (Exception ignored) {
            ttsReady = false;
            hebrewTtsSupported = false;
        }
    }

    private int trySetLocale(Locale locale) {
        try {
            int avail = tts.isLanguageAvailable(locale);
            if (avail >= TextToSpeech.LANG_AVAILABLE) {
                tts.setLanguage(locale);
                return avail;
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    public void startCallSession(
            String phone,
            String extensionPath,
            int adDelaySec,
            String promptText,
            boolean isUserTypedText,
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
        this.activePromptText = (promptText == null) ? "" : promptText.trim();
        this.hasTypedPrompt = isUserTypedText && !this.activePromptText.isEmpty();
        // NEVER send DTMF payload or '#' in Voice mode (prevents Asterisk/Yemot transfer error)
        this.pendingDtmfPayload = (mode == DtmfCodec.MODE_VOICE)
                ? null
                : (DtmfCodec.encode(this.activePromptText, mode) + "#");

        this.sessionActive = true;
        this.seenOffhook = false;
        this.recording = false;
        this.extensionSent = false;
        this.triggerExtEarly = false;
        this.busySendingAudio = false;
        this.pcmSampleCount = 0;

        acquireWakeLock();
        if (telephonyManager != null) {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        }

        final String extLabel = activeExtensionPath.isEmpty() ? "1,1" : activeExtensionPath;
        postState(true, appContext.getString(R.string.status_dialing, extLabel), true, hasTypedPrompt);

        try {
            // Pure phone digits ONLY — guaranteed compatible with Qin 1s+ Spreadtrum VoLTE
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
     * Triggered when user taps "הקש 1,1" right as the Yemot ad finishes.
     * Immediately wakes the waiting thread (or plays extension DTMF directly if already past countdown).
     */
    public void triggerExtensionNow() {
        if (!sessionActive) {
            return;
        }
        synchronized (dtmfLock) {
            triggerExtEarly = true;
            dtmfLock.notifyAll();
        }
        if (extensionSent && !busySendingAudio) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    transmitExtensionAndPayload();
                }
            }, "GeminiQin-ManualExt").start();
        }
    }

    /**
     * Speaks the user's typed text aloud into the active voice call using Android TextToSpeech.
     */
    public void speakPendingPromptNow() {
        if (!sessionActive || activePromptText.isEmpty()) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                speakPromptOverCall(activePromptText);
            }
        }, "GeminiQin-SpeakTTS").start();
    }

    private void startCallControlThread() {
        controlThread = new Thread(new Runnable() {
            @Override
            public void run() {
                if (activeAdDelaySec <= 0) {
                    // Pure manual mode: wait until user taps "הקש 1,1" (or uses physical keypad)
                    postState(true, appContext.getString(R.string.status_wait_ad_manual, activeExtensionPath), true, hasTypedPrompt);
                    synchronized (dtmfLock) {
                        while (sessionActive && !triggerExtEarly) {
                            try {
                                dtmfLock.wait(500L);
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                    }
                    if (!sessionActive) {
                        return;
                    }
                } else {
                    // Ad-aware live countdown with instant skip via "הקש 1,1"
                    for (int sec = activeAdDelaySec; sec > 0 && sessionActive && !triggerExtEarly; sec--) {
                        postState(
                                true,
                                appContext.getString(R.string.status_wait_ad_fmt, sec),
                                true,
                                hasTypedPrompt);
                        synchronized (dtmfLock) {
                            if (!triggerExtEarly && sessionActive) {
                                try {
                                    dtmfLock.wait(1000L);
                                } catch (InterruptedException e) {
                                    return;
                                }
                            }
                        }
                    }
                    if (!sessionActive) {
                        return;
                    }
                }

                transmitExtensionAndPayload();
                extensionSent = true;

                // If user typed a text message in Voice mode, speak it once Gemini Deep connects
                if (sessionActive && activeMode == DtmfCodec.MODE_VOICE && hasTypedPrompt) {
                    postState(true, appContext.getString(R.string.status_connecting_gemini), true, true);
                    if (!sleepInterruptible(4500L)) {
                        return;
                    }
                    speakPromptOverCall(activePromptText);
                }
            }
        }, "GeminiQin-CallControl");
        controlThread.start();
    }

    private void transmitExtensionAndPayload() {
        final String ext = activeExtensionPath;
        final String payload = pendingDtmfPayload;
        if ((ext == null || ext.isEmpty()) && (payload == null || payload.isEmpty())) {
            return;
        }
        busySendingAudio = true;
        postState(true, appContext.getString(R.string.status_dialing_ext, ext), true, hasTypedPrompt);

        boolean prevSpeaker = false;
        int prevMusicVol = -1;
        ToneGenerator tg = null;
        try {
            if (audioManager != null) {
                prevSpeaker = audioManager.isSpeakerphoneOn();
                audioManager.setSpeakerphoneOn(true);
                int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                prevMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                audioManager.setStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        Math.max(1, (int) (maxVol * 0.85f)),
                        0);
            }
            if (!sleepInterruptible(300L)) {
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
            busySendingAudio = false;
        }
    }

    @SuppressWarnings("deprecation")
    private void speakPromptOverCall(String text) {
        if (!sessionActive || text == null || text.trim().isEmpty()) {
            return;
        }
        boolean hasHebrewChars = containsHebrew(text);
        if (!ttsReady || tts == null || (hasHebrewChars && !hebrewTtsSupported)) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    callback.onSessionError(appContext.getString(R.string.status_no_hebrew_tts));
                }
            });
            return;
        }

        busySendingAudio = true;
        postState(true, appContext.getString(R.string.status_speaking_prompt), true, true);

        boolean prevSpeaker = false;
        int prevVol = -1;
        try {
            if (hasHebrewChars) {
                if (trySetLocale(new Locale("he", "IL")) < 0) {
                    trySetLocale(new Locale("iw", "IL"));
                }
            } else {
                trySetLocale(Locale.US);
            }

            if (audioManager != null) {
                prevSpeaker = audioManager.isSpeakerphoneOn();
                audioManager.setSpeakerphoneOn(true);
                int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                prevVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0);
            }
            if (!sleepInterruptible(300L)) {
                return;
            }

            // KitKat API 19 safe speak() overload
            HashMap<String, String> params = new HashMap<String, String>();
            params.put(TextToSpeech.Engine.KEY_PARAM_STREAM, String.valueOf(AudioManager.STREAM_MUSIC));
            params.put(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "gemini_prompt");
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params);

            // Wait up to 15 seconds while TTS is speaking
            sleepInterruptible(500L);
            long deadline = System.currentTimeMillis() + 15000L;
            while (sessionActive && tts.isSpeaking() && System.currentTimeMillis() < deadline) {
                if (!sleepInterruptible(200L)) {
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (audioManager != null) {
                try {
                    if (prevVol >= 0) {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, prevVol, 0);
                    }
                    audioManager.setSpeakerphoneOn(prevSpeaker);
                } catch (Exception ignored) {
                }
            }
            busySendingAudio = false;
        }
    }

    private static boolean containsHebrew(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x0590 && c <= 0x05FF) {
                return true;
            }
        }
        return false;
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

    private void sendDtmfSequence(ToneGenerator tg, String seq, int toneMs, int gapMs) {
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

    private void postState(
            final boolean active,
            final String text,
            final boolean canSendExt,
            final boolean canSpeakPrompt) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onStateChanged(active, text, canSendExt, canSpeakPrompt);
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
        busySendingAudio = false;
        synchronized (dtmfLock) {
            dtmfLock.notifyAll();
        }
        if (controlThread != null) {
            controlThread.interrupt();
        }
        mainHandler.removeCallbacks(tickRunnable);
        cleanupListenerAndWakeLock();
        stopAudioRecordQuietly();
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Exception ignored) {
            }
            tts = null;
        }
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
        busySendingAudio = false;
        synchronized (dtmfLock) {
            dtmfLock.notifyAll();
        }
        if (controlThread != null) {
            controlThread.interrupt();
        }
        if (tts != null) {
            try {
                tts.stop();
            } catch (Exception ignored) {
            }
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
