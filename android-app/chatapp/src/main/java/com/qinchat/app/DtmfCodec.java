package com.qinchat.app;

import java.util.HashMap;
import java.util.Map;

/**
 * Shared v2.0 DTMF Codec for QinChat Silent Yemot Relay (Modes '7' Send & '8' Fetch).
 * Exact protocol mirror of cloudflare_worker/worker.js.
 */
public final class DtmfCodec {

    public static final String DEFAULT_YEMOT_PHONE = "0772224568";
    public static final String DEFAULT_YEMOT_EXT = "1,1";
    public static final String SYNC_PREFIX = "0099";

    public static final char MODE_P2P_SEND = '7';
    public static final char MODE_P2P_FETCH = '8';

    private static final String CHARSET;
    private static final Map<Character, String> CHAR_TO_CODE = new HashMap<Character, String>();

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
            int codeNum = i + 1;
            String code = (codeNum < 10 ? "0" : "") + codeNum;
            CHAR_TO_CODE.put(CHARSET.charAt(i), code);
        }
    }

    private DtmfCodec() {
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

    public static String encodeFramed(String text, char mode) {
        String cleaned = normalizeText(text);
        if (cleaned.length() > 55) {
            cleaned = cleaned.substring(0, 55);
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
        return SYNC_PREFIX + rawStr + computeChecksum(rawStr);
    }

    public static String buildStealthPostDialString(
            String yemotPhone,
            String extPath,
            int adDelaySec,
            String text,
            char mode) {
        String cleanPhone = VoicemailCalc.normalizePhone(yemotPhone);
        if (cleanPhone.isEmpty()) {
            cleanPhone = DEFAULT_YEMOT_PHONE;
        }
        String ext = (extPath == null || extPath.trim().isEmpty()) ? DEFAULT_YEMOT_EXT : extPath.trim();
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

        int adCommas = Math.max(1, (int) Math.ceil(Math.max(2, adDelaySec) / 2.6));
        String framed = encodeFramed(text, mode);

        StringBuilder dial = new StringBuilder(64 + framed.length());
        dial.append(cleanPhone).append(',');
        if (!firstExt.isEmpty()) {
            dial.append(firstExt);
        }
        if (!restExt.isEmpty()) {
            for (int i = 0; i < adCommas; i++) {
                dial.append(',');
            }
            dial.append(restExt);
        }
        dial.append(",,").append(framed);
        return dial.toString();
    }
}
