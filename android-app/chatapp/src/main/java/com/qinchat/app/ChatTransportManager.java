package com.qinchat.app;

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

import java.util.Arrays;

/**
 * Dual-Transport Pure-Number Stealth Messaging Engine for QinChat (WhatsApp FSK).
 *
 * Key Fix (v1.1):
 *   - ALWAYS dials ONLY pure phone numbers via Uri.fromParts("tel", cleanPhone, null):
 *       0772224568 (Yemot Relay), 151504118442 / 151556736912 (Direct Voicemail), or *151 (Self VM).
 *     ZERO commas, ZERO '#' in tel: URI -> NEVER triggers "מספר לא תקין" on Spreadtrum/VoLTE!
 *   - Uses dual-probe ad handling + D*D ready-beacon auto-sync + GSM-hardened AudioTrack DTMF/FSK.
 */
public final class ChatTransportManager {

    public static final String ACTION_CHAT_UPDATED = "com.qinchat.app.ACTION_CHAT_UPDATED";
    public static final String ACTION_TRANSPORT_STATUS = "com.qinchat.app.ACTION_TRANSPORT_STATUS";
    public static final String EXTRA_STATUS_TEXT = "status_text";
    public static final String EXTRA_BUSY = "busy";
    public static final String EXTRA_PEER_PHONE = "peer_phone";

    private static final int SAMPLE_RATE = 8000;
    private static final int MAX_RECORD_SECONDS = 125;
    private static final int MAX_SAMPLES = SAMPLE_RATE * MAX_RECORD_SECONDS;

    private static final int OP_NONE = 0;
    private static final int OP_YEMOT_SEND = 1;
    private static final int OP_YEMOT_FETCH = 2;
    private static final int OP_VM_SEND = 3;
    private static final int OP_VM_FETCH = 4;

    private static ChatTransportManager instance;
    private static volatile String activeChatRoomPeer = null;

    public static synchronized ChatTransportManager getInstance(Context context) {
        if (instance == null) {
            instance = new ChatTransportManager(context.getApplicationContext());
        }
        return instance;
    }

    public static void setActiveChatRoomPeer(String rawPhone) {
        activeChatRoomPeer = (rawPhone == null) ? null : VoicemailCalc.normalizePhone(rawPhone);
    }

    public static String getActiveChatRoomPeer() {
        return activeChatRoomPeer;
    }

    private final Context appContext;
    private final ChatPrefs prefs;
    private final ChatDatabase db;
    private final TelephonyManager telephonyManager;
    private final StealthCallHelper stealthHelper;
    private final Handler mainHandler;
    private final Object stateLock = new Object();

    private volatile boolean busy = false;
    private volatile boolean recording = false;
    private volatile boolean seenOffhook = false;
    private volatile boolean opCompleted = false;
    private volatile int currentOp = OP_NONE;
    private volatile boolean activeStealth = true;
    private volatile String currentStatusText = "";
    private volatile int replyScanStartSample = 0;

    private long activeMsgId = -1L;
    private String activePeerPhone = "";
    private String activeMsgBody = "";
    private Class<?> activeReturnActivity = null;

    private AudioRecord audioRecord;
    private Thread recordThread;
    private Thread workerThread;
    private short[] pcmBuffer;
    private int pcmSampleCount = 0;
    private PowerManager.WakeLock wakeLock;

    private final Runnable offhookWatchdog = new Runnable() {
        @Override
        public void run() {
            synchronized (stateLock) {
                if (!busy || seenOffhook || opCompleted) {
                    return;
                }
            }
            StealthCallHelper.endCallSilently(telephonyManager);
            failActiveOperation("לא ניתן להתחבר לקו כרגע");
        }
    };

    private final PhoneStateListener phoneStateListener = new PhoneStateListener() {
        @Override
        public void onCallStateChanged(int state, String incomingNumber) {
            boolean shouldStart = false;
            boolean shouldFinalize = false;
            synchronized (stateLock) {
                if (!busy) return;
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
                    if (activeReturnActivity != null) {
                        stealthHelper.bringActivityToFront(activeReturnActivity);
                    }
                }
                startAudioCapture();
                startOperationWorker();
            } else if (shouldFinalize) {
                finalizeOperation();
            }
        }
    };

    private ChatTransportManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = new ChatPrefs(appContext);
        this.db = ChatDatabase.getInstance(appContext);
        this.telephonyManager = (TelephonyManager) appContext.getSystemService(Context.TELEPHONY_SERVICE);
        this.stealthHelper = new StealthCallHelper(appContext);
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    public boolean isBusy() {
        return busy;
    }

    public String getCurrentStatusText() {
        return currentStatusText;
    }

    public boolean sendMessage(String rawPeerPhone, String text, long retryMsgId, Class<?> returnActivity) {
        String peer = VoicemailCalc.normalizePhone(rawPeerPhone);
        String body = (text == null) ? "" : text.trim();
        if (peer.isEmpty() || body.isEmpty()) {
            return false;
        }
        int transport = prefs.getTransportMode();

        synchronized (stateLock) {
            if (busy) return false;
            busy = true;
            opCompleted = false;
            activePeerPhone = peer;
            activeMsgBody = body;
            activeReturnActivity = returnActivity;
            currentOp = (transport == ChatPrefs.TRANSPORT_VOICEMAIL_FSK) ? OP_VM_SEND : OP_YEMOT_SEND;
        }

        if (retryMsgId > 0) {
            activeMsgId = retryMsgId;
            db.updateMessageStatus(retryMsgId, ChatDatabase.STATUS_SENDING);
        } else {
            activeMsgId = db.insertOutgoing(peer, body, transport);
        }
        broadcastChatUpdated(peer);

        if (currentOp == OP_VM_SEND) {
            String vmDial = VoicemailCalc.computeDirectVoicemailNumber(peer);
            launchPureDial(vmDial, "שולח ב-FSK לתא קולי...");
        } else {
            launchPureDial(prefs.getYemotPhone(), "שולח הודעה...");
        }
        return true;
    }

    public boolean checkInbox(boolean fromUi) {
        return checkInbox(fromUi, fromUi ? ChatsActivity.class : null);
    }

    public boolean checkInbox(boolean fromUi, Class<?> returnActivity) {
        int transport = prefs.getTransportMode();
        synchronized (stateLock) {
            if (busy) return false;
            busy = true;
            opCompleted = false;
            activeMsgId = -1L;
            activePeerPhone = "";
            activeMsgBody = "";
            activeReturnActivity = fromUi ? returnActivity : null;
            currentOp = (transport == ChatPrefs.TRANSPORT_VOICEMAIL_FSK) ? OP_VM_FETCH : OP_YEMOT_FETCH;
        }

        if (currentOp == OP_VM_FETCH) {
            String selfVm = VoicemailCalc.computeSelfVoicemailNumber(prefs.getMyPhone());
            launchPureDial(selfVm, "בודק תא קולי FSK...");
        } else {
            launchPureDial(prefs.getYemotPhone(), "בודק הודעות חדשות...");
        }
        return true;
    }

    public void cancelCurrentOperation() {
        long failedId;
        String peer;
        synchronized (stateLock) {
            if (!busy) return;
            opCompleted = true;
            failedId = activeMsgId;
            peer = activePeerPhone;
        }
        if (failedId > 0) {
            db.updateMessageStatus(failedId, ChatDatabase.STATUS_FAILED);
            broadcastChatUpdated(peer);
        }
        StealthCallHelper.endCallSilently(telephonyManager);
        cleanupState();
        broadcastStatus(false, "");
    }

    private void launchPureDial(String pureNumber, String statusLabel) {
        String dialNum = sanitizeDialNumber(pureNumber);
        if (dialNum.isEmpty()) {
            failActiveOperation("מספר יעד חסר");
            return;
        }
        synchronized (stateLock) {
            seenOffhook = false;
            recording = false;
            opCompleted = false;
            activeStealth = prefs.isStealthMode();
            pcmSampleCount = 0;
            replyScanStartSample = 0;
            maxCapturedAbs = 0;
            checkedMuteCapture = false;
        }

        broadcastStatus(true, statusLabel);
        acquireWakeLock();
        if (telephonyManager != null) {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        }

        if (activeStealth) {
            stealthHelper.muteCallAudio();
            stealthHelper.coverDialTransition(activeReturnActivity, prefs.isDarkMode(), statusLabel);
        }

        mainHandler.removeCallbacks(offhookWatchdog);
        mainHandler.postDelayed(offhookWatchdog, 16000L);

        try {
            // PURE digits (and '*' for *151) via Uri.fromParts -> NEVER "Invalid Number"!
            Uri callUri = Uri.fromParts("tel", dialNum, null);
            Intent intent = new Intent(Intent.ACTION_CALL, callUri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appContext.startActivity(intent);
        } catch (Throwable e) {
            failActiveOperation("שגיאה בפתיחת ערוץ התקשורת");
        }
    }

    private void startOperationWorker() {
        final int op = currentOp;
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                if (op == OP_VM_SEND) {
                    runVoicemailFskSendWorker();
                } else if (op == OP_VM_FETCH) {
                    runVoicemailFskFetchWorker();
                } else {
                    runYemotRelayWorker(op);
                }
            }
        }, "QinChat-Worker");
        workerThread.start();
    }

    /**
     * Pure-Number Yemot Relay Worker (Modes '7' Send & '8' Fetch):
     * Dual-probes ext 1,1 with D*D ready-beacon detection, sends framed 0099<PAYLOAD>,
     * then polls live DTMF reply until CRC-16 passes!
     */
    private void runYemotRelayWorker(int op) {
        String ext = prefs.getYemotExt();
        String firstExt = "1";
        String restExt = "1";
        if (ext != null && !ext.trim().isEmpty()) {
            String trimmed = ext.trim();
            int ci = trimmed.indexOf(',');
            if (ci > 0 && ci < trimmed.length() - 1) {
                firstExt = trimmed.substring(0, ci).trim();
                restExt = trimmed.substring(ci + 1).trim();
            } else if (trimmed.length() >= 2) {
                firstExt = trimmed.substring(0, 1);
                restExt = trimmed.substring(1);
            } else {
                firstExt = trimmed;
                restExt = "";
            }
        }

        if (!sleepWhileBusy(2200L)) return;
        if (activeStealth) stealthHelper.enforceMuteInCall();

        if (!firstExt.isEmpty()) {
            stealthHelper.sendDtmfSequence(telephonyManager, firstExt);
        }
        long afterFirstMs = System.currentTimeMillis();

        if (!restExt.isEmpty()) {
            if (!sleepWhileBusy(2600L)) return;
            int scanFrom = getSampleCount();
            stealthHelper.sendDtmfSequence(telephonyManager, restExt);
            boolean ready = waitForReadyBeacon(scanFrom, 5200L);

            if (!ready && busy && !opCompleted) {
                long elapsed = System.currentTimeMillis() - afterFirstMs;
                long rem = (prefs.getAdDelaySec() * 1000L) - elapsed;
                if (rem > 800L) {
                    if (!sleepWhileBusy(rem)) return;
                }
                if (!busy || opCompleted) return;
                scanFrom = getSampleCount();
                stealthHelper.sendDtmfSequence(telephonyManager, restExt);
                waitForReadyBeacon(scanFrom, 6500L);
            }
        } else {
            waitForReadyBeacon(getSampleCount(), 4500L);
        }

        if (!busy || opCompleted) return;
        if (!sleepWhileBusy(350L)) return;

        String payload;
        if (op == OP_YEMOT_SEND) {
            payload = DtmfCodec.encodeFramed(activePeerPhone + "|" + activeMsgBody, DtmfCodec.MODE_P2P_SEND);
        } else {
            payload = DtmfCodec.encodeFramed(prefs.getMyPhone(), DtmfCodec.MODE_P2P_FETCH);
        }
        stealthHelper.sendDtmfSequence(telephonyManager, payload);

        replyScanStartSample = getSampleCount();
        if (activeStealth) {
            stealthHelper.enforceMuteInCall();
        }

        long deadline = System.currentTimeMillis() + 55000L;
        while (busy && !opCompleted && System.currentTimeMillis() < deadline) {
            if (!sleepWhileBusy(650L)) return;
            if (activeStealth) {
                stealthHelper.enforceMuteInCall();
            }
            String decoded = tryDecodeReplyDtmf();
            if (decoded != null && !decoded.trim().isEmpty()) {
                handleYemotDecodedReply(decoded.trim());
                return;
            }
        }

        if (busy && !opCompleted) {
            StealthCallHelper.endCallSilently(telephonyManager);
            finalizeOperation();
        }
    }

    private void runVoicemailFskSendWorker() {
        int greetingMaxSec = prefs.getVoicemailGreetingSec();
        long startMs = System.currentTimeMillis();
        long maxWaitMs = Math.max(4000L, greetingMaxSec * 1000L);
        long minWaitMs = 2500L;

        while (busy && !opCompleted) {
            long elapsed = System.currentTimeMillis() - startMs;
            if (elapsed >= maxWaitMs) break;
            if (elapsed >= minWaitMs) {
                short[] snap;
                synchronized (stateLock) {
                    int win = Math.min(pcmSampleCount, SAMPLE_RATE * 3);
                    if (pcmBuffer != null && win >= 3200) {
                        snap = new short[win];
                        System.arraycopy(pcmBuffer, pcmSampleCount - win, snap, 0, win);
                    } else {
                        snap = null;
                    }
                }
                if (snap != null && FskModem.detectRecordingBeepEnded(snap, 0, snap.length)) {
                    break;
                }
            }
            if (!sleepWhileBusy(300L)) return;
        }

        if (!busy || opCompleted) return;
        recording = false;
        stopAudioRecordQuietly();

        broadcastStatus(true, "משדר הודעת FSK לתא קולי...");
        String payload = prefs.getMyPhone() + "|" + activeMsgBody;
        // Single clean frame (~3s) at gentle 38% level (instead of loud 10s 90% screech)
        short[] fskPcm = FskModem.encodeToPcm(payload, false);
        boolean completedPlay = stealthHelper.playFskBurst(fskPcm, 38);

        if (!completedPlay || !busy || opCompleted) {
            return;
        }
        if (!sleepWhileBusy(400L)) return;

        long msgId;
        String peer;
        synchronized (stateLock) {
            if (opCompleted) return;
            opCompleted = true;
            msgId = activeMsgId;
            peer = activePeerPhone;
        }

        StealthCallHelper.endCallSilently(telephonyManager);
        if (msgId > 0) {
            db.updateMessageStatus(msgId, ChatDatabase.STATUS_SENT);
            broadcastChatUpdated(peer);
        }
        cleanupState();
        broadcastStatus(false, "נשלח לתא קולי FSK ✓");
    }

    private void runVoicemailFskFetchWorker() {
        // On Israeli carrier voicemail (*151 Pelephone/Rami Levy), wait 3.5s for greeting then press '1' to play new message
        if (!sleepWhileBusy(3500L)) return;
        stealthHelper.sendDtmfSequence(telephonyManager, "1");
        if (activeStealth) {
            stealthHelper.enforceMuteInCall();
        }

        long startPollMs = System.currentTimeMillis();
        long deadline = startPollMs + 40000L;
        boolean sentSecondOne = false;

        while (busy && !opCompleted && System.currentTimeMillis() < deadline) {
            if (!sleepWhileBusy(850L)) return;
            if (activeStealth) {
                stealthHelper.enforceMuteInCall();
            }
            // If carrier IVR had a two-level menu ("new messages: press 1"), nudge once at +7.5s
            if (!sentSecondOne && (System.currentTimeMillis() - startPollMs) > 7500L) {
                sentSecondOne = true;
                stealthHelper.sendDtmfSequence(telephonyManager, "1");
                if (activeStealth) {
                    stealthHelper.enforceMuteInCall();
                }
            }
            String decoded = tryDecodeTailFsk();
            if (decoded != null && !decoded.trim().isEmpty()) {
                // Press '7' (standard Pelephone/Rami Levy *151 delete key) so the same voicemail won't replay
                stealthHelper.sendDtmfSequence(telephonyManager, "7");
                sleepWhileBusy(350L);
                handleVoicemailFskDecoded(decoded.trim());
                return;
            }
        }
        if (busy && !opCompleted) {
            StealthCallHelper.endCallSilently(telephonyManager);
            finalizeOperation();
        }
    }

    private boolean sleepWhileBusy(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (busy && !opCompleted) {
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
        while (busy && !opCompleted && System.currentTimeMillis() < deadline) {
            if (!sleepWhileBusy(350L)) return false;
            short[] snap;
            synchronized (stateLock) {
                if (pcmBuffer == null || pcmSampleCount <= fromSample + 800) continue;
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

    private int getSampleCount() {
        synchronized (stateLock) {
            return pcmSampleCount;
        }
    }

    private void handleYemotDecodedReply(String reply) {
        int op;
        long msgId;
        String peer;
        synchronized (stateLock) {
            if (opCompleted) return;
            opCompleted = true;
            op = currentOp;
            msgId = activeMsgId;
            peer = activePeerPhone;
        }
        prefs.markYemotSuccess();
        StealthCallHelper.endCallSilently(telephonyManager);
        cleanupState();
        processYemotReplyPayload(op, msgId, peer, reply);
    }

    private void processYemotReplyPayload(int op, long msgId, String peer, String reply) {
        String statusMsg = "";
        if (op == OP_YEMOT_SEND && msgId > 0) {
            db.updateMessageStatus(msgId, ChatDatabase.STATUS_DELIVERED);
            broadcastChatUpdated(peer);
            statusMsg = "נמסר ✓✓";
        }
        if (reply.startsWith("MSG|") || reply.startsWith("MSG+|")) {
            String rest = reply.startsWith("MSG+|") ? reply.substring(5) : reply.substring(4);
            int sep = rest.indexOf('|');
            String fromPhone = sep > 0 ? VoicemailCalc.normalizePhone(rest.substring(0, sep)) : getOppositeDefaultPhone();
            String msgText = sep > 0 ? rest.substring(sep + 1).trim() : rest.trim();
            if (!msgText.isEmpty()) {
                deliverIncomingMessage(fromPhone, msgText, ChatPrefs.TRANSPORT_YEMOT_SILENT);
                statusMsg = "התקבלה הודעה חדשה!";
            }
        } else if ("EMPTY".equalsIgnoreCase(reply)) {
            statusMsg = "אין הודעות חדשות";
        }
        broadcastStatus(false, statusMsg);
    }

    private void handleVoicemailFskDecoded(String payload) {
        synchronized (stateLock) {
            if (opCompleted) return;
            opCompleted = true;
        }
        StealthCallHelper.endCallSilently(telephonyManager);
        cleanupState();
        processVoicemailPayload(payload);
    }

    private void processVoicemailPayload(String payload) {
        int sep = payload.indexOf('|');
        String fromPhone = sep > 0 ? VoicemailCalc.normalizePhone(payload.substring(0, sep)) : getOppositeDefaultPhone();
        String msgText = sep > 0 ? payload.substring(sep + 1).trim() : payload.trim();
        if (fromPhone.isEmpty()) fromPhone = getOppositeDefaultPhone();

        if (!msgText.isEmpty() && !db.isDuplicateIncoming(fromPhone, msgText, 10L * 60L * 1000L)) {
            deliverIncomingMessage(fromPhone, msgText, ChatPrefs.TRANSPORT_VOICEMAIL_FSK);
            broadcastStatus(false, "התקבלה הודעת FSK חדשה!");
        } else {
            broadcastStatus(false, "אין הודעות חדשות");
        }
    }

    private void deliverIncomingMessage(String rawFromPhone, String msgText, int transport) {
        String from = VoicemailCalc.normalizePhone(rawFromPhone);
        if (from.isEmpty()) from = getOppositeDefaultPhone();
        boolean viewingThisChat = from.equals(activeChatRoomPeer);
        db.insertIncoming(from, msgText, transport, viewingThisChat);
        broadcastChatUpdated(from);

        if (!viewingThisChat) {
            ChatDatabase.ContactRow row = db.getContact(from);
            String senderName = (row != null && row.name != null) ? row.name : VoicemailCalc.formatDisplayPhone(from);
            ChatNotifier.notifyIncoming(appContext, from, senderName, msgText);
        }
    }

    private String getOppositeDefaultPhone() {
        String me = prefs.getMyPhone();
        return VoicemailCalc.FRIEND_DEFAULT_PHONE.equals(me)
                ? VoicemailCalc.MY_DEFAULT_PHONE
                : VoicemailCalc.FRIEND_DEFAULT_PHONE;
    }

    private String tryDecodeReplyDtmf() {
        short[] slice;
        int len;
        synchronized (stateLock) {
            if (pcmBuffer == null) return null;
            int start = Math.max(0, Math.min(replyScanStartSample, pcmSampleCount));
            len = pcmSampleCount - start;
            if (len < SAMPLE_RATE * 2) return null;
            int maxTail = SAMPLE_RATE * 34;
            if (len > maxTail) {
                start = pcmSampleCount - maxTail;
                len = maxTail;
            }
            slice = new short[len];
            System.arraycopy(pcmBuffer, start, slice, 0, len);
        }
        return DtmfDemodulator.decode(slice, len);
    }

    private String tryDecodeTailFsk() {
        short[] slice;
        int len;
        synchronized (stateLock) {
            if (pcmBuffer == null || pcmSampleCount < SAMPLE_RATE * 3) return null;
            len = Math.min(pcmSampleCount, SAMPLE_RATE * 24);
            int start = pcmSampleCount - len;
            slice = new short[len];
            System.arraycopy(pcmBuffer, start, slice, 0, len);
        }
        return FskModem.decode(slice, len);
    }

    private void finalizeOperation() {
        final int op;
        final long msgId;
        final String peer;
        final boolean wasCompleted;
        final int scanStart;

        synchronized (stateLock) {
            if (!busy) return;
            op = currentOp;
            msgId = activeMsgId;
            peer = activePeerPhone;
            wasCompleted = opCompleted;
            scanStart = replyScanStartSample;
            busy = false;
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
                        recWorker.join(700L);
                    } catch (InterruptedException ignored) {
                    }
                }

                short[] samplesSnapshot;
                int countSnapshot;
                synchronized (stateLock) {
                    samplesSnapshot = pcmBuffer;
                    countSnapshot = pcmSampleCount;
                    pcmBuffer = null;
                    pcmSampleCount = 0;
                }

                if (wasCompleted) return;

                if (samplesSnapshot != null && countSnapshot >= SAMPLE_RATE * 2) {
                    if (op == OP_YEMOT_SEND || op == OP_YEMOT_FETCH) {
                        int start = Math.max(0, Math.min(scanStart, countSnapshot));
                        int len = countSnapshot - start;
                        String decoded = (len >= SAMPLE_RATE)
                                ? DtmfDemodulator.decodeRange(samplesSnapshot, start, len) : null;
                        if (decoded == null) {
                            decoded = DtmfDemodulator.decode(samplesSnapshot, countSnapshot);
                        }
                        if (decoded != null && !decoded.trim().isEmpty()) {
                            prefs.markYemotSuccess();
                            processYemotReplyPayload(op, msgId, peer, decoded.trim());
                            return;
                        }
                    } else if (op == OP_VM_FETCH) {
                        String decoded = FskModem.decode(samplesSnapshot, countSnapshot);
                        if (decoded != null && !decoded.trim().isEmpty()) {
                            processVoicemailPayload(decoded.trim());
                            return;
                        }
                    }
                }

                if (op == OP_VM_SEND && msgId > 0) {
                    db.updateMessageStatus(msgId, ChatDatabase.STATUS_FAILED);
                    broadcastChatUpdated(peer);
                    broadcastStatus(false, "התא הקולי 151 ניתק — ודא שיש תא קולי פעיל או עבור לממסר שקט");
                } else if (op == OP_YEMOT_SEND && msgId > 0) {
                    db.updateMessageStatus(msgId, ChatDatabase.STATUS_FAILED);
                    broadcastChatUpdated(peer);
                    broadcastStatus(false, "השליחה נכשלה — הקש על ההודעה לניסיון חוזר");
                } else {
                    broadcastStatus(false, "אין הודעות חדשות");
                }
            }
        }, "QinChat-Finalize").start();
    }

    private void failActiveOperation(String message) {
        long msgId;
        String peer;
        synchronized (stateLock) {
            msgId = activeMsgId;
            peer = activePeerPhone;
            opCompleted = true;
        }
        if (msgId > 0) {
            db.updateMessageStatus(msgId, ChatDatabase.STATUS_FAILED);
            broadcastChatUpdated(peer);
        }
        cleanupState();
        broadcastStatus(false, message);
    }

    private void cleanupState() {
        mainHandler.removeCallbacks(offhookWatchdog);
        synchronized (stateLock) {
            busy = false;
            recording = false;
            currentOp = OP_NONE;
            pcmBuffer = null;
            pcmSampleCount = 0;
        }
        if (workerThread != null && workerThread != Thread.currentThread()) {
            workerThread.interrupt();
        }
        workerThread = null;
        cleanupListenerAndWakeLock();
        stopAudioRecordQuietly();
        stealthHelper.dismissVeil();
        stealthHelper.restoreCallAudio();
    }

    private void startAudioCapture() {
        if (recording) return;
        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int readBufBytes = Math.max(minBuf, 1600);
        AudioRecord rec = openAudioRecordWithFallback(readBufBytes);
        if (rec == null) return;

        synchronized (stateLock) {
            this.audioRecord = rec;
            this.pcmBuffer = new short[SAMPLE_RATE * 16];
            this.pcmSampleCount = 0;
            this.recording = true;
        }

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
        }, "QinChat-AudioRecord");
        recordThread.start();
    }

    private AudioRecord openAudioRecordWithFallback(int bufferSizeBytes) {
        int[] chain = new int[]{
                prefs.getAudioSource(),
                MediaRecorder.AudioSource.VOICE_CALL,
                MediaRecorder.AudioSource.VOICE_DOWNLINK,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC
        };
        for (int i = 0; i < chain.length; i++) {
            int src = chain[i];
            boolean dup = false;
            for (int j = 0; j < i; j++) {
                if (chain[j] == src) { dup = true; break; }
            }
            if (dup) continue;
            try {
                AudioRecord rec = new AudioRecord(
                        src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, bufferSizeBytes * 2);
                if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    return rec;
                }
                rec.release();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private int maxCapturedAbs = 0;
    private boolean checkedMuteCapture = false;

    private void appendSamples(short[] chunk, int count) {
        synchronized (stateLock) {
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

            if (!checkedMuteCapture && pcmSampleCount >= SAMPLE_RATE * 2 + 1600) {
                checkedMuteCapture = true;
                if (maxCapturedAbs < 12 && activeStealth) {
                    stealthHelper.fallbackUnmuteVoiceStreamOnly();
                }
            }
        }
    }

    private void stopAudioRecordQuietly() {
        AudioRecord rec;
        synchronized (stateLock) {
            rec = audioRecord;
            audioRecord = null;
        }
        if (rec != null) {
            try {
                if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop();
                }
            } catch (Throwable ignored) {
            }
            try {
                rec.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QinChat:StealthSync");
                wakeLock.acquire(180000L);
            }
        } catch (Throwable ignored) {
        }
    }

    private void cleanupListenerAndWakeLock() {
        if (telephonyManager != null) {
            try {
                telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE);
            } catch (Throwable ignored) {
            }
        }
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                }
            } catch (Throwable ignored) {
            }
            wakeLock = null;
        }
    }

    private static String sanitizeDialNumber(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= '0' && c <= '9') || c == '*' || c == '+') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void broadcastChatUpdated(final String peerPhone) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                Intent i = new Intent(ACTION_CHAT_UPDATED);
                i.setPackage(appContext.getPackageName());
                if (peerPhone != null) {
                    i.putExtra(EXTRA_PEER_PHONE, peerPhone);
                }
                appContext.sendBroadcast(i);
            }
        });
    }

    private void broadcastStatus(final boolean isBusy, final String statusText) {
        this.currentStatusText = statusText == null ? "" : statusText;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                Intent i = new Intent(ACTION_TRANSPORT_STATUS);
                i.setPackage(appContext.getPackageName());
                i.putExtra(EXTRA_BUSY, isBusy);
                i.putExtra(EXTRA_STATUS_TEXT, currentStatusText);
                appContext.sendBroadcast(i);
            }
        });
    }
}
