package com.geminiqin.app;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Bidirectional Hebrew/English/Digit <-> DTMF Codec.
 * Exact protocol mirror of yemot_server/dtmf_codec.py.
 *
 * Frame format: <MODE_DIGIT><2-DIGIT_CHAR_CODES...><2-DIGIT_CHECKSUM>
 *   MODE_VOICE = '1' (Yemot TTS -> recorded as voice bubble on Qin)
 *   MODE_FSK   = '2' (Server FSK WAV -> decoded to Hebrew text bubble on Qin)
 */
public final class DtmfCodec {

    public static final String MODE_VOICE = "1";
    public static final String MODE_FSK = "2";

    private static final Map<Character, String> CHAR_TO_CODE = new HashMap<Character, String>();
    private static final Map<String, Character> CODE_TO_CHAR = new HashMap<String, Character>();

    static {
        // Hebrew letters (01..27)
        register('א', "01"); register('ב', "02"); register('ג', "03"); register('ד', "04");
        register('ה', "05"); register('ו', "06"); register('ז', "07"); register('ח', "08");
        register('ט', "09"); register('י', "10"); register('כ', "11"); register('ך', "12");
        register('ל', "13"); register('מ', "14"); register('ם', "15"); register('נ', "16");
        register('ן', "17"); register('ס', "18"); register('ע', "19"); register('פ', "20");
        register('ף', "21"); register('צ', "22"); register('ץ', "23"); register('ק', "24");
        register('ר', "25"); register('ש', "26"); register('ת', "27");

        // Space & punctuation (28..39)
        register(' ', "28"); register('.', "29"); register(',', "30"); register('?', "31");
        register('!', "32"); register('-', "33"); register(':', "34"); register('\'', "35");
        register('"', "36"); register('(', "37"); register(')', "38"); register('/', "39");

        // Digits 0-9 (40..49)
        for (int i = 0; i <= 9; i++) {
            register((char) ('0' + i), String.format(Locale.US, "%02d", 40 + i));
        }

        // Lowercase English a-z (50..75)
        for (int i = 0; i < 26; i++) {
            register((char) ('a' + i), String.format(Locale.US, "%02d", 50 + i));
        }

        // Extra symbols (76..82)
        register('+', "76"); register('=', "77"); register('%', "78"); register('@', "79");
        register('\n', "80"); register('_', "81"); register('$', "82");
    }

    private static void register(char ch, String code) {
        CHAR_TO_CODE.put(ch, code);
        CODE_TO_CHAR.put(code, ch);
    }

    private DtmfCodec() {}

    public static String encode(String text, String mode) {
        if (text == null) {
            text = "";
        }
        String normalized = text.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append(mode);

        int checksum = Integer.parseInt(mode);
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            String code = CHAR_TO_CODE.get(ch);
            if (code == null) {
                code = "28"; // fallback to space
            }
            sb.append(code);
            checksum = (checksum + Integer.parseInt(code)) % 100;
        }
        sb.append(String.format(Locale.US, "%02d", checksum));
        return sb.toString();
    }

    /**
     * Builds the full dialer URI string with pauses (',') for Yemot HaMashiach.
     * Example: "0771234567,,1,201020304#"
     */
    public static String buildDialString(String phoneNumber, String extensionPath, int pauseCount, String dtmfPayload) {
        StringBuilder dial = new StringBuilder();
        dial.append(phoneNumber.trim());

        int pauses = Math.max(1, Math.min(pauseCount, 6));
        for (int i = 0; i < pauses; i++) {
            dial.append(',');
        }
        if (extensionPath != null && extensionPath.trim().length() > 0) {
            dial.append(extensionPath.trim());
            dial.append(",,");
        }
        dial.append(dtmfPayload);
        dial.append('#');
        return dial.toString();
    }
}
