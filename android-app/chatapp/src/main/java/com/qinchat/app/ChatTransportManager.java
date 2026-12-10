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
 * Dual-Transport Silent Messaging Engine for QinChat (WhatsApp FSK).
 *
 * Transport 0 (Default — Recommended): Yemot Silent RFC-2833 Relay
 *   - Sends via tel:0772224568,1,<ad>,1,,0099<MODE_7_PAYLOAD> (ZERO '#' -> 100% silent, no AEC!).
 *   - Fetches via MODE_8 (also piggybacks unread messages on every SEND!).
 *   - Adaptive 14-minute ad-skip cache + automatic silent retry if unexpected ad plays.
 *
 * Transport 1: Direct Carrier Voicemail FSK
 *   - Sends straight to recipient's voicemail (0504118442 -> 151504118442, 0556736912 -> 151556736912)
 *     WITHOUT ringing their phone! Detects voicemail recording beep, transmits double-redundant
 *     1000/1800 Hz @ 32 baud BFSK burst, and hangs up silently.
 *   - Fetches from self voicemail (*151) automatically on carrier MWI or manual sync, decodes FSK,
 *     and posts a regular WhatsApp notification!
 */
public final class ChatTransportManager {

    public static final String ACTION_CHAT_UPDATED = "com.qinchat.app.ACTION_CHAT_UPDATED";
    public static final String ACTION_TRANSPORT_STATUS = "com.qinchat.app.ACTION_TRANSPORT_STATUS";
    public static final String EXTRA_STATUS_TEXT = "status_text";
    public static final String EXTRA_BUSY = "busy";
    public static final String EXTRA_PEER_PHONE = "peer_phone";

    private static final int SAMPLE_RATE = 8000;
    private static final int MAX_RECORD_SECONDS = 115;
    private static final int MAX_SAMPLES = SAMPLE_RATE * MAX_RECORD_SECONDS;
    private static final int LIVE_TAIL_SAMPLES = SAMPLE_RATE * 34;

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
    private volatile boolean usedFastAdSkip = false;
    private volatile boolean alreadyRetriedWithAd = false;
    private volatile String currentStatusText = "";

    private long activeMsgId = -1L;
    private String activePeerPhone = "";
    private String activeMsgBody = "";
    private Class<?> activeReturnActivity = null;
    private boolean activeFromUi = true;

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
                if (!busy) {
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
                    if (activeReturnActivity != null) {
                        stealthHelper.bringActivityToFront(activeReturnActivity);
                    }
                }
                startAudioCapture();
                startOperationWorker();
            } else if (shouldFinalize) {
                finalizeOperation(false);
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
            if (busy) {
                return false;
            }
            busy = true;
            opCompleted = false;
            alreadyRetriedWithAd = false;
            activePeerPhone = peer;
            activeMsgBody = body;
            activeReturnActivity = returnActivity;
            activeFromUi = true;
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
            launchDial(vmDial, false, "שולח ב-FSK לתא קולי...");
        } else {
            boolean fastSkip = prefs.canUseFastAdSkip();
            int delaySec = fastSkip ? ChatPrefs.FAST_AD_DELAY_SEC : prefs.getAdDelaySec();
            String dialStr = DtmfCodec.buildStealthPostDialString(
                    prefs.getYemotPhone(),
                    prefs.getYemotExt(),
                    delaySec,
                    peer + "|" + body,
                    DtmfCodec.MODE_P2P_SEND);
            launchDial(dialStr, fastSkip, "שולח הודעה...");
        }
        return true;
    }

    public boolean checkInbox(boolean fromUi) {
        return checkInbox(fromUi, fromUi ? ChatsActivity.class : null);
    }

    public boolean checkInbox(boolean fromUi, Class<?> returnActivity) {
        int transport = prefs.getTransportMode();
        synchronized (stateLock) {
            if (busy) {
                return false;
            }
            busy = true;
            opCompleted = false;
            alreadyRetriedWithAd = false;
            activeMsgId = -1L;
            activePeerPhone = "";
            activeMsgBody = "";
            activeFromUi = fromUi;
            activeReturnActivity = fromUi ? returnActivity : null;
            currentOp = (transport == ChatPrefs.TRANSPORT_VOICEMAIL_FSK) ? OP_VM_FETCH : OP_YEMOT_FETCH;
        }

        if (currentOp == OP_VM_FETCH) {
            String selfVm = VoicemailCalc.computeSelfVoicemailNumber(prefs.getMyPhone());
            launchDial(selfVm, false, "בודק תא קולי FSK...");
        } else {
            boolean fastSkip = prefs.canUseFastAdSkip();
            int delaySec = fastSkip ? ChatPrefs.FAST_AD_DELAY_SEC : prefs.getAdDelaySec();
            String dialStr = DtmfCodec.buildStealthPostDialString(
                    prefs.getYemotPhone(),
                    prefs.getYemotExt(),
                    delaySec,
                    prefs.getMyPhone(),
                    DtmfCodec.MODE_P2P_FETCH);
            launchDial(dialStr, fastSkip, "בודק הודעות חדשות...");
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

    private void launchDial(String dialStr, boolean fastSkip, String statusLabel) {
        synchronized (stateLock) {
            seenOffhook = false;
            recording = false;
            opCompleted = false;
            usedFastAdSkip = fastSkip;
            activeStealth = prefs.isStealthMode();
            pcmSampleCount = 0;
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
            Uri callUri = Uri.parse("tel:" + dialStr);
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
                    runYemotSilentWorker();
                }
            }
        }, "QinChat-Worker");
        workerThread.start();
    }

    /**
     * Yemot Silent Relay Worker (Modes '7' Send & '8' Fetch):
     * Polls tail PCM window with DtmfDemodulator every 800ms, hangs up the instant CRC-16 passes!
     */
    private void runYemotSilentWorker() {
        int expectedDelay = usedFastAdSkip ? ChatPrefs.FAST_AD_DELAY_SEC : prefs.getAdDelaySec();
        long timeoutMs = (expectedDelay + 62L) * 1000L;
        long deadline = System.currentTimeMillis() + timeoutMs;

        while (busy && !opCompleted && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(800L);
            } catch (InterruptedException e) {
                return;
            }
            if (!busy || opCompleted) return;
            if (activeStealth) {
                stealthHelper.enforceMuteInCall();
            }

            String decoded = tryDecodeTailDtmf();
            if (decoded != null && !decoded.trim().isEmpty()) {
                handleYemotDecodedReply(decoded.trim());
                return;
            }
        }

        if (busy && !opCompleted) {
            StealthCallHelper.endCallSilently(telephonyManager);
            finalizeOperation(true);
        }
    }

    /**
     * Direct Voicemail FSK Send Worker:
     * Listens silently for carrier voicemail recording beep (or greeting timeout),
     * transmits double-redundant 1000/1800 Hz @ 32 baud FSK PCM burst, then hangs up cleanly!
     */
    private void runVoicemailFskSendWorker() {
        int greetingMaxSec = prefs.getVoicemailGreetingSec();
        long startMs = System.currentTimeMillis();
        long maxWaitMs = Math.max(4000L, greetingMaxSec * 1000L);
        long minWaitMs = 2500L;

        while (busy && !opCompleted) {
            long elapsed = System.currentTimeMillis() - startMs;
            if (elapsed >= maxWaitMs) {
                break;
            }
            if (elapsed >= minWaitMs) {
                short[] snap;
                int count;
                synchronized (stateLock) {
                    count = pcmSampleCount;
                    int win = Math.min(count, SAMPLE_RATE * 3);
                    if (pcmBuffer != null && win >= 3200) {
                        snap = new short[win];
                        System.arraycopy(pcmBuffer, count - win, snap, 0, win);
                    } else {
                        snap = null;
                    }
                }
                if (snap != null && FskModem.detectRecordingBeepEnded(snap, 0, snap.length)) {
                    break;
                }
            }
            try {
                Thread.sleep(300L);
            } catch (InterruptedException e) {
                return;
            }
        }

        if (!busy || opCompleted) {
            return;
        }

        // Stop downlink capture while playing FSK uplink burst
        recording = false;
        stopAudioRecordQuietly();

        broadcastStatus(true, "משדר אות FSK לתא קולי...");
        String payload = prefs.getMyPhone() + "|" + activeMsgBody;
        short[] fskPcm = FskModem.encodeToPcm(payload, true);
        stealthHelper.playFskBurst(fskPcm, 90);

        if (!busy || opCompleted) {
            return;
        }
        try {
            Thread.sleep(450L);
        } catch (InterruptedException ignored) {
        }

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

    /**
     * Direct Voicemail FSK Fetch Worker (*151):
     * Mutes earpiece, records voicemail playback, decodes 1000/1800 Hz (or legacy 1200/2200 Hz) FSK,
     * saves message + posts WhatsApp notification, and hangs up silently!
     */
    private void runVoicemailFskFetchWorker() {
        long deadline = System.currentTimeMillis() + 38000L;

        while (busy && !opCompleted && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(900L);
            } catch (InterruptedException e) {
                return;
            }
            if (!busy || opCompleted) return;
            if (activeStealth) {
                stealthHelper.enforceMuteInCall();
            }

            String decoded = tryDecodeTailFsk();
            if (decoded != null && !decoded.trim().isEmpty()) {
                handleVoicemailFskDecoded(decoded.trim());
                return;
            }
        }

        if (busy && !opCompleted) {
            StealthCallHelper.endCallSilently(telephonyManager);
            finalizeOperation(true);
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

        String statusMsg = "";
        if (op == OP_YEMOT_SEND && msgId > 0) {
            db.updateMessageStatus(msgId, ChatDatabase.STATUS_DELIVERED);
            broadcastChatUpdated(peer);
            statusMsg = "נמסר ✓✓";
        }

        if (reply.startsWith("MSG|") || reply.startsWith("MSG+|")) {
            String rest = reply.startsWith("MSG+|") ? reply.substring(5) : reply.substring(4);
            int sep = rest.indexOf('|');
            String fromPhone;
            String msgText;
            if (sep > 0) {
                fromPhone = VoicemailCalc.normalizePhone(rest.substring(0, sep));
                msgText = rest.substring(sep + 1).trim();
            } else {
                fromPhone = getOppositeDefaultPhone();
                msgText = rest.trim();
            }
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

        int sep = payload.indexOf('|');
        String fromPhone;
        String msgText;
        if (sep > 0) {
            fromPhone = VoicemailCalc.normalizePhone(payload.substring(0, sep));
            msgText = payload.substring(sep + 1).trim();
        } else {
            fromPhone = getOppositeDefaultPhone();
            msgText = payload.trim();
        }
        if (fromPhone.isEmpty()) {
            fromPhone = getOppositeDefaultPhone();
        }

        if (!msgText.isEmpty()) {
            if (!db.isDuplicateIncoming(fromPhone, msgText, 10L * 60L * 1000L)) {
                deliverIncomingMessage(fromPhone, msgText, ChatPrefs.TRANSPORT_VOICEMAIL_FSK);
                broadcastStatus(false, "התקבלה הודעת FSK חדשה!");
            } else {
                broadcastStatus(false, "אין הודעות חדשות");
            }
        } else {
            broadcastStatus(false, "אין הודעות חדשות");
        }
    }

    private void deliverIncomingMessage(String rawFromPhone, String msgText, int transport) {
        String from = VoicemailCalc.normalizePhone(rawFromPhone);
        if (from.isEmpty()) {
            from = getOppositeDefaultPhone();
        }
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

    private String tryDecodeTailDtmf() {
        short[] slice;
        int len;
        synchronized (stateLock) {
            if (pcmBuffer == null || pcmSampleCount < SAMPLE_RATE * 2) return null;
            len = Math.min(pcmSampleCount, LIVE_TAIL_SAMPLES);
            int start = pcmSampleCount - len;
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

    private void finalizeOperation(boolean fromTimeout) {
        final int op;
        final long msgId;
        final String peer;
        final boolean wasCompleted;
        final boolean canRetryAd;

        synchronized (stateLock) {
            if (!busy) return;
            op = currentOp;
            msgId = activeMsgId;
            peer = activePeerPhone;
            wasCompleted = opCompleted;
            canRetryAd = (op == OP_YEMOT_SEND || op == OP_YEMOT_FETCH)
                    && usedFastAdSkip && !alreadyRetriedWithAd && !wasCompleted;
            busy = false;
            recording = false;
        }

        mainHandler.removeCallbacks(offhookWatchdog);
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

                if (wasCompleted) {
                    return;
                }

                // Final full-buffer decode pass before concluding failure
                if (samplesSnapshot != null && countSnapshot >= SAMPLE_RATE * 2) {
                    if (op == OP_YEMOT_SEND || op == OP_YEMOT_FETCH) {
                        String decoded = DtmfDemodulator.decode(samplesSnapshot, countSnapshot);
                        if (decoded != null && !decoded.trim().isEmpty()) {
                            handleFinalDecodedYemot(op, msgId, peer, decoded.trim());
                            return;
                        }
                    } else if (op == OP_VM_FETCH) {
                        String decoded = FskModem.decode(samplesSnapshot, countSnapshot);
                        if (decoded != null && !decoded.trim().isEmpty()) {
                            handleFinalDecodedVm(decoded.trim());
                            return;
                        }
                    }
                }

                // Smart silent retry if fast ad-skip missed due to unexpected Yemot commercial
                if (canRetryAd && !opCompleted) {
                    prefs.clearYemotCache();
                    synchronized (stateLock) {
                        alreadyRetriedWithAd = true;
                        busy = true;
                        currentOp = op;
                    }
                    broadcastStatus(true, "מסנכרן מחדש...");
                    try {
                        Thread.sleep(1500L);
                    } catch (InterruptedException ignored) {
                    }
                    if (opCompleted) {
                        synchronized (stateLock) { busy = false; }
                        return;
                    }
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (opCompleted || !busy) {
                                return;
                            }
                            int fullAd = prefs.getAdDelaySec();
                            if (op == OP_YEMOT_SEND) {
                                String dialStr = DtmfCodec.buildStealthPostDialString(
                                        prefs.getYemotPhone(), prefs.getYemotExt(), fullAd,
                                        activePeerPhone + "|" + activeMsgBody, DtmfCodec.MODE_P2P_SEND);
                                launchDial(dialStr, false, "שולח הודעה...");
                            } else {
                                String dialStr = DtmfCodec.buildStealthPostDialString(
                                        prefs.getYemotPhone(), prefs.getYemotExt(), fullAd,
                                        prefs.getMyPhone(), DtmfCodec.MODE_P2P_FETCH);
                                launchDial(dialStr, false, "בודק הודעות חדשות...");
                            }
                        }
                    });
                    return;
                }

                if ((op == OP_YEMOT_SEND || op == OP_VM_SEND) && msgId > 0) {
                    db.updateMessageStatus(msgId, ChatDatabase.STATUS_FAILED);
                    broadcastChatUpdated(peer);
                    broadcastStatus(false, "השליחה נכשלה — הקש על ההודעה לניסיון חוזר");
                } else {
                    broadcastStatus(false, "אין הודעות חדשות");
                }
            }
        }, "QinChat-Finalize").start();
    }

    private void handleFinalDecodedYemot(int op, long msgId, String peer, String reply) {
        prefs.markYemotSuccess();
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

    private void handleFinalDecodedVm(String payload) {
        int sep = payload.indexOf('|');
        String fromPhone = sep > 0 ? VoicemailCalc.normalizePhone(payload.substring(0, sep)) : getOppositeDefaultPhone();
        String msgText = sep > 0 ? payload.substring(sep + 1).trim() : payload.trim();
        if (!msgText.isEmpty() && !db.isDuplicateIncoming(fromPhone, msgText, 10L * 60L * 1000L)) {
            deliverIncomingMessage(fromPhone, msgText, ChatPrefs.TRANSPORT_VOICEMAIL_FSK);
            broadcastStatus(false, "התקבלה הודעת FSK חדשה!");
        } else {
            broadcastStatus(false, "אין הודעות חדשות");
        }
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

    private void appendSamples(short[] chunk, int count) {
        synchronized (stateLock) {
            if (pcmBuffer == null) return;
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
