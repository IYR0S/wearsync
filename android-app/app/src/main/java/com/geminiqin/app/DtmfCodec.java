package com.geminiqin.app;

import java.util.HashMap;
import java.util.Map;

/**
 * DTMF Uplink Codec v2.0 for GeminiQin.
 *
 * Encodes Hebrew (א-ת including finals ךםןףץ), space, digits 0-9, lowercase
 * English a-z, and punctuation (including '|') into 2-digit DTMF codes (01..83),
 * prefixed by mode/thinking digit and suffixed with a 2-digit checksum (sum % 100):
 *   '1' = Voice (Yemot TTS)
 *   '2' = FSK Text (LOW thinking)
 *   '3' = DTMF Text — Gemini 4 Hydrogen Thinking: LOW (מהיר)
 *   '4' = DTMF Text — Gemini 4 Hydrogen Thinking: MEDIUM (מאוזן)
 *   '5' = DTMF Text — Gemini 4 Hydrogen Thinking: HIGH (עמוק)
 *   '6' = DTMF Text — Reset Conversation History + LOW thinking
 *   '7' = QinChat P2P Send
 *   '8' = QinChat P2P Fetch
 *
 * Uses self-synchronizing '0099' framing and ZERO '#' characters so Android 4.4.4
 * RIL sends silent carrier-grade RFC-2833 post-dial DTMF without USSD errors.
 *
 * Exact protocol mirror of cloudflare_worker/worker.js & yemot_server/dtmf_codec.py.
 */
public final class DtmfCodec {

    public static final String DEFAULT_PHONE = "0772224568";
    public static final String DEFAULT_EXTENSION_PATH = "1,1";
    public static final int DEFAULT_INITIAL_PAUSES = 1;
    public static final String SYNC_PREFIX = "0099";

    public static final char MODE_VOICE = '1';
    public static final char MODE_FSK = '2';
    public static final char MODE_DTMF_TEXT = '3';
    public static final char MODE_DTMF_MEDIUM = '4';
    public static final char MODE_DTMF_HIGH = '5';
    public static final char MODE_DTMF_RESET = '6';
    public static final char MODE_P2P_SEND = '7';
    public static final char MODE_P2P_FETCH = '8';
    public static final char DEFAULT_MODE = MODE_DTMF_TEXT;

    private static final String CHARSET;
    private static final Map<Character, String> CHAR_TO_CODE = new HashMap<Character, String>();
    private static final Map<String, Character> CODE_TO_CHAR = new HashMap<String, Character>();

    static {
        StringBuilder sb = new StringBuilder(83);
        for (int cp = 0x05D0; cp <= 0x05EA; cp++) {
            sb.append((char) cp);
        }
        sb.append(' ');
        sb.append("0123456789");
        sb.append("abcdefghijklmnopqrstuvwxyz");
        sb.append(".,?!:;-'\"()/+=@%\n_|");
        CHARSET = sb.toString();

        for (int i = 0; i < CHARSET.length(); i++) {
            char ch = CHARSET.charAt(i);
            int codeNum = i + 1;
            String code = (codeNum < 10 ? "0" : "") + codeNum;
            CHAR_TO_CODE.put(ch, code);
            CODE_TO_CHAR.put(code, ch);
        }
    }

    private DtmfCodec() {
    }

    public static boolean isValidMode(char mode) {
        return mode == MODE_VOICE
                || mode == MODE_FSK
                || mode == MODE_DTMF_TEXT
                || mode == MODE_DTMF_MEDIUM
                || mode == MODE_DTMF_HIGH
                || mode == MODE_DTMF_RESET
                || mode == MODE_P2P_SEND
                || mode == MODE_P2P_FETCH;
    }

    public static boolean isDtmfTextMode(char mode) {
        return mode == MODE_DTMF_TEXT
                || mode == MODE_DTMF_MEDIUM
                || mode == MODE_DTMF_HIGH
                || mode == MODE_DTMF_RESET;
    }

    public static String normalizeText(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '\u05f3':
                case '\u2018':
                case '\u2019':
                    out.append('\'');
                    break;
                case '\u05f4':
                case '\u201c':
                case '\u201d':
                    out.append('"');
                    break;
                case '\u2013':
                case '\u2014':
                    out.append('-');
                    break;
                case '\r':
                    break;
                case '\t':
                    out.append(' ');
                    break;
                default:
                    if (ch >= 'A' && ch <= 'Z') {
                        out.append((char) (ch - 'A' + 'a'));
                    } else if (CHAR_TO_CODE.containsKey(ch)) {
                        out.append(ch);
                    }
                    break;
            }
        }
        return out.toString();
    }

    public static String computeChecksum(String digits) {
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            sum += (digits.charAt(i) - '0');
        }
        int cs = sum % 100;
        return (cs < 10 ? "0" : "") + cs;
    }

    public static String encode(String text, char mode) {
        if (!isValidMode(mode)) {
            throw new IllegalArgumentException("Invalid reply mode: " + mode);
        }
        String cleaned = normalizeText(text);
        if (cleaned.length() > 50) {
            cleaned = cleaned.substring(0, 50);
        }
        StringBuilder raw = new StringBuilder(1 + cleaned.length() * 2 + 2);
        raw.append(mode);
        for (int i = 0; i < cleaned.length(); i++) {
            String code = CHAR_TO_CODE.get(cleaned.charAt(i));
            if (code != null) {
                raw.append(code);
            }
        }
        String rawStr = raw.toString();
        return rawStr + computeChecksum(rawStr);
    }

    public static String encodeFramed(String text, char mode) {
        return SYNC_PREFIX + encode(text, mode);
    }

    public static String sanitizePhoneDigits(String phone) {
        if (phone == null) {
            return DEFAULT_PHONE;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < phone.length(); i++) {
            char c = phone.charAt(i);
            if ((c >= '0' && c <= '9') || (c == '+' && sb.length() == 0)) {
                sb.append(c);
            }
        }
        return sb.length() > 0 ? sb.toString() : DEFAULT_PHONE;
    }

    /**
     * Builds a ZERO-'#' RFC-2833 post-dial string for Android 4.4.4 KitKat:
     *   <phone>,<firstExt><adCommas><restExt>,,0099<PAYLOAD>
     *
     * Android RIL automatically waits for ACTIVE call answer, sends silent carrier-grade
     * RFC-2833 DTMF (never blocked by hardware AEC!), and NEVER triggers USSD '#' errors.
     * Yemot read= uses sec_wait=3 so it submits cleanly 3 seconds after the last digit.
     */
    public static String buildStealthPostDialString(
            String phone,
            String extensionPath,
            int adDelaySec,
            String text,
            char mode) {
        String cleanPhone = sanitizePhoneDigits(phone);
        String ext = (extensionPath == null || extensionPath.trim().isEmpty())
                ? DEFAULT_EXTENSION_PATH
                : extensionPath.trim();

        String firstExt;
        String restExt;
        int commaIdx = ext.indexOf(',');
        if (commaIdx > 0 && commaIdx < ext.length() - 1) {
            firstExt = ext.substring(0, commaIdx).trim();
            restExt = ext.substring(commaIdx + 1).trim();
        } else if (ext.length() >= 2) {
            firstExt = ext.substring(0, 1);
            restExt = ext.substring(1);
        } else {
            firstExt = ext;
            restExt = "";
        }

        // Each ',' in KitKat GsmConnection pauses ~2.5-3.0s AFTER Yemot answers!
        int adCommas = Math.max(1, (int) Math.ceil(Math.max(2, adDelaySec) / 2.6));
        String framed = encodeFramed(text, mode);

        StringBuilder dial = new StringBuilder(64 + framed.length());
        dial.append(cleanPhone);
        // 1 comma (~2.5-3s) after Yemot answers main menu -> press first digit ('1')
        dial.append(',');
        if (!firstExt.isEmpty()) {
            dial.append(firstExt);
        }
        if (!restExt.isEmpty()) {
            for (int i = 0; i < adCommas; i++) {
                dial.append(',');
            }
            dial.append(restExt);
        }
        // 2 commas (~5s) for Yemot to enter ext 1/1, call Worker, and play ready.wav -> send 0099<PAYLOAD>
        dial.append(",,");
        dial.append(framed);
        return dial.toString();
    }
}
