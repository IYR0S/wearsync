package com.geminiqin.app;

import java.util.HashMap;
import java.util.Map;

/**
 * DTMF Uplink Codec for GeminiQin.
 *
 * Encodes Hebrew (א-ת including finals ךםןףץ), space, digits 0-9, lowercase
 * English a-z, and punctuation into 2-digit DTMF codes (01..82), prefixed by
 * mode/thinking digit and suffixed with a 2-digit checksum (sum of digits % 100):
 *   '1' = Voice (Yemot TTS)
 *   '2' = FSK Text (LOW thinking)
 *   '3' = DTMF Text — Gemini 4 Hydrogen Thinking: LOW (מהיר)
 *   '4' = DTMF Text — Gemini 4 Hydrogen Thinking: MEDIUM (מאוזן)
 *   '5' = DTMF Text — Gemini 4 Hydrogen Thinking: HIGH (עמוק)
 *
 * Exact protocol mirror of cloudflare_worker/worker.js & yemot_server/dtmf_codec.py.
 */
public final class DtmfCodec {

    public static final String DEFAULT_PHONE = "0772224568";
    public static final String DEFAULT_EXTENSION_PATH = "1,3";
    public static final int DEFAULT_INITIAL_PAUSES = 2;

    public static final char MODE_VOICE = '1';
    public static final char MODE_FSK = '2';
    public static final char MODE_DTMF_TEXT = '3';
    public static final char MODE_DTMF_MEDIUM = '4';
    public static final char MODE_DTMF_HIGH = '5';
    public static final char DEFAULT_MODE = MODE_DTMF_TEXT;

    private static final String CHARSET;
    private static final Map<Character, String> CHAR_TO_CODE = new HashMap<Character, String>();
    private static final Map<String, Character> CODE_TO_CHAR = new HashMap<String, Character>();

    static {
        StringBuilder sb = new StringBuilder(82);
        for (int cp = 0x05D0; cp <= 0x05EA; cp++) {
            sb.append((char) cp);
        }
        sb.append(' ');
        sb.append("0123456789");
        sb.append("abcdefghijklmnopqrstuvwxyz");
        sb.append(".,?!:;-'\"()/+=@%\n_");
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
                || mode == MODE_DTMF_HIGH;
    }

    public static boolean isDtmfTextMode(char mode) {
        return mode == MODE_DTMF_TEXT
                || mode == MODE_DTMF_MEDIUM
                || mode == MODE_DTMF_HIGH;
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

    public static String buildDialString(
            String phone,
            String extensionPath,
            int initialPauses,
            String text,
            char mode) {
        String cleanPhone = (phone == null || phone.trim().isEmpty())
                ? DEFAULT_PHONE
                : phone.trim();

        StringBuilder dial = new StringBuilder();
        dial.append(cleanPhone);
        int pauses = Math.max(0, initialPauses);
        for (int i = 0; i < pauses; i++) {
            dial.append(',');
        }
        String ext = extensionPath == null ? "" : extensionPath.trim();
        if (mode == MODE_VOICE) {
            if (!ext.isEmpty()) {
                dial.append(ext);
            }
            return dial.toString();
        }
        String payload = encode(text, mode);
        if (!ext.isEmpty()) {
            dial.append(ext);
            dial.append(",,");
        }
        dial.append(payload);
        dial.append('#');
        return dial.toString();
    }
}
