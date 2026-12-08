package com.geminiqin.app;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

/**
 * Coordinates the Yemot HaMashiach voice call lifecycle:
 *  1. Places ACTION_CALL with DTMF-encoded Hebrew prompt.
 *  2. Listens for CALL_STATE_OFFHOOK -> starts 8000 Hz 16-bit mono PCM capture
 *     trying VOICE_CALL -> VOICE_DOWNLINK -> VOICE_COMMUNICATION -> MIC.
 *  3. On CALL_STATE_IDLE -> stops capture, writes WAV backup, and if in FSK mode
 *     runs FskDemodulator.decode() on a background thread.
 */
public class CallSessionManager {

    public interface Callback {
        void onStatusChanged(long pendingMessageId, String statusText);
        void onReplyCompleted(long pendingMessageId, int finalType, String text, String audioPath, int durationSec);
    }

    // Max 90 seconds of 8kHz mono PCM (~1.44 MB RAM — safe for Xiaomi Qin 1s+)
    private static final int MAX_RECORD_SECONDS = 90;
    private static final int MAX_SAMPLES = FskDemodulator.SAMPLE_RATE * MAX_RECORD_SECONDS;

    private final Context appContext;
    private final TelephonyManager telephonyManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Callback callback;

    private volatile boolean sessionActive = false;
    private volatile boolean isRecording = false;
    private volatile boolean sawOffhook = false;

    private long currentPendingMsgId = -1;
    private String currentMode = DtmfCodec.MODE_FSK;
    private int preferredAudioSource = MediaRecorder.AudioSource.VOICE_CALL;

    private short[] pcmBuffer;
    private int recordedSamples = 0;
    private Thread recordThread;
    private PhoneStateListener phoneListener;

    public CallSessionManager(Context context, Callback callback) {
        this.appContext = context.getApplicationContext();
        this.telephonyManager = (TelephonyManager) appContext.getSystemService(Context.TELEPHONY_SERVICE);
        this.callback = callback;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    public void startCallSession(
            long pendingMsgId,
            String phoneNumber,
            String extensionPath,
            int pauseCount,
            String mode,
            int audioSource,
            String promptText
    ) {
        if (sessionActive) {
            return;
        }
        this.currentPendingMsgId = pendingMsgId;
        this.currentMode = mode;
        this.preferredAudioSource = audioSource;
        this.sessionActive = true;
        this.sawOffhook = false;
        this.recordedSamples = 0;

        String dtmfPayload = DtmfCodec.encode(promptText, mode);
        String dialString = DtmfCodec.buildDialString(phoneNumber, extensionPath, pauseCount, dtmfPayload);

        registerPhoneListener();
        postStatus("מחייג לקו ימות המשיח...");

        try {
            Intent callIntent = new Intent(Intent.ACTION_CALL);
            callIntent.setData(Uri.parse("tel:" + Uri.encode(dialString)));
            callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appContext.startActivity(callIntent);
        } catch (SecurityException se) {
            sessionActive = false;
            unregisterPhoneListener();
            postResult(ChatMessage.TYPE_GEMINI_TEXT, "חסרה הרשאת שיחה (CALL_PHONE).", null, 0);
        } catch (Exception e) {
            sessionActive = false;
            unregisterPhoneListener();
            postResult(ChatMessage.TYPE_GEMINI_TEXT, "שגיאה בהפעלת שיחה: " + e.getMessage(), null, 0);
        }
    }

    public void stopAndFinalizeManually() {
        if (sessionActive && isRecording) {
            finishCaptureAndProcess();
        } else {
            sessionActive = false;
            unregisterPhoneListener();
        }
    }

    public void release() {
        isRecording = false;
        sessionActive = false;
        unregisterPhoneListener();
    }

    private void registerPhoneListener() {
        unregisterPhoneListener();
        phoneListener = new PhoneStateListener() {
            @Override
            public void onCallStateChanged(int state, String incomingNumber) {
                if (!sessionActive) {
                    return;
                }
                if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
                    if (!sawOffhook) {
                        sawOffhook = true;
                        startPcmCapture();
                    }
                } else if (state == TelephonyManager.CALL_STATE_IDLE) {
                    if (sawOffhook) {
                        finishCaptureAndProcess();
                    }
                }
            }
        };
        telephonyManager.listen(phoneListener, PhoneStateListener.LISTEN_CALL_STATE);
    }

    private void unregisterPhoneListener() {
        if (phoneListener != null) {
            try {
                telephonyManager.listen(phoneListener, PhoneStateListener.LISTEN_NONE);
            } catch (Exception ignored) {
            }
            phoneListener = null;
        }
    }

    private AudioRecord openBestAudioRecord(int minBufBytes) {
        int[] sources = new int[]{
                preferredAudioSource,
                MediaRecorder.AudioSource.VOICE_CALL,
                MediaRecorder.AudioSource.VOICE_DOWNLINK,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC
        };
        for (int src : sources) {
            try {
                AudioRecord rec = new AudioRecord(
                        src,
                        FskDemodulator.SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(minBufBytes * 2, 4096)
                );
                if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    return rec;
                }
                rec.release();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void startPcmCapture() {
        if (isRecording) {
            return;
        }
        isRecording = true;
        postStatus(DtmfCodec.MODE_FSK.equals(currentMode)
                ? "מאזין לשידור טקסט (FSK)..."
                : "מקליט תשובה קולית...");

        recordThread = new Thread(new Runnable() {
            @Override
            public void run() {
                int minBuf = AudioRecord.getMinBufferSize(
                        FskDemodulator.SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                );
                AudioRecord recorder = openBestAudioRecord(minBuf);
                if (recorder == null) {
                    isRecording = false;
                    sessionActive = false;
                    unregisterPhoneListener();
                    postResult(ChatMessage.TYPE_GEMINI_TEXT, "לא ניתן לפתוח הקלטת שיחה במכשיר.", null, 0);
                    return;
                }

                pcmBuffer = new short[MAX_SAMPLES];
                recordedSamples = 0;
                short[] chunk = new short[1024];

                try {
                    recorder.startRecording();
                    while (isRecording && recordedSamples < MAX_SAMPLES) {
                        int read = recorder.read(chunk, 0, chunk.length);
                        if (read > 0) {
                            int copyLen = Math.min(read, MAX_SAMPLES - recordedSamples);
                            System.arraycopy(chunk, 0, pcmBuffer, recordedSamples, copyLen);
                            recordedSamples += copyLen;
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    try {
                        recorder.stop();
                    } catch (Exception ignored) {
                    }
                    recorder.release();
                }
            }
        }, "GeminiQin-AudioCapture");
        recordThread.start();
    }

    private void finishCaptureAndProcess() {
        isRecording = false;
        sessionActive = false;
        unregisterPhoneListener();

        final long msgId = currentPendingMsgId;
        final String mode = currentMode;

        new Thread(new Runnable() {
            @Override
            public void run() {
                if (recordThread != null) {
                    try {
                        recordThread.join(1500);
                    } catch (InterruptedException ignored) {
                    }
                }

                final int count = recordedSamples;
                final short[] captured = (pcmBuffer != null && count > 0)
                        ? Arrays.copyOf(pcmBuffer, count)
                        : null;
                pcmBuffer = null;

                if (captured == null || count < FskDemodulator.SAMPLE_RATE / 2) {
                    postResultFor(msgId, ChatMessage.TYPE_GEMINI_TEXT, "השיחה הסתיימה לפני שהתקבלה תשובה.", null, 0);
                    return;
                }

                int durationSec = Math.max(1, count / FskDemodulator.SAMPLE_RATE);
                File audioDir = new File(appContext.getFilesDir(), "voice_replies");
                if (!audioDir.exists()) {
                    audioDir.mkdirs();
                }
                File wavFile = new File(audioDir, "reply_" + System.currentTimeMillis() + ".wav");
                String savedPath = null;
                try {
                    FskDemodulator.writeWavFile(wavFile, captured, count);
                    savedPath = wavFile.getAbsolutePath();
                } catch (IOException ignored) {
                }

                if (DtmfCodec.MODE_FSK.equals(mode)) {
                    postStatusFor(msgId, "מפענח טקסט עברי מ-FSK...");
                    String decoded = FskDemodulator.decode(captured, count);
                    if (decoded != null && decoded.trim().length() > 0) {
                        postResultFor(msgId, ChatMessage.TYPE_GEMINI_TEXT, decoded.trim(), savedPath, durationSec);
                    } else {
                        // Graceful fallback: keep the recorded audio bubble if GSM noise broke CRC
                        postResultFor(
                                msgId,
                                ChatMessage.TYPE_GEMINI_VOICE,
                                "פענוח FSK נכשל עקב רעש קו — נשמר כהקלטה",
                                savedPath,
                                durationSec
                        );
                    }
                } else {
                    postResultFor(msgId, ChatMessage.TYPE_GEMINI_VOICE, "תשובה קולית מג'מיני", savedPath, durationSec);
                }
            }
        }, "GeminiQin-Decoder").start();
    }

    private void postStatus(final String status) {
        postStatusFor(currentPendingMsgId, status);
    }

    private void postStatusFor(final long msgId, final String status) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (callback != null) {
                    callback.onStatusChanged(msgId, status);
                }
            }
        });
    }

    private void postResult(int type, String text, String audioPath, int durationSec) {
        postResultFor(currentPendingMsgId, type, text, audioPath, durationSec);
    }

    private void postResultFor(final long msgId, final int type, final String text, final String audioPath, final int durationSec) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (callback != null) {
                    callback.onReplyCompleted(msgId, type, text, audioPath, durationSec);
                }
            }
        });
    }
}
