package com.qinchat.app;

/**
 * Israeli Cellular Direct-to-Voicemail Calculator for QinChat (WhatsApp FSK).
 *
 * Pre-configured participants:
 *   - User:   055-6736912 (רמי לוי תקשורת — רשת פלאפון) -> Direct voicemail: 151556736912, Self: *151
 *   - Friend: 050-4118442 (פלאפון כשר)                 -> Direct voicemail: 151504118442, Self: *151
 *
 * Standard Israeli direct-to-voicemail rule:
 *   Prefix "151" + 9-digit mobile number WITHOUT leading '0' (drops straight into voicemail
 *   without ringing the recipient's phone!).
 */
public final class VoicemailCalc {

    public static final String MY_DEFAULT_PHONE = "0556736912";
    public static final String FRIEND_DEFAULT_PHONE = "0504118442";
    public static final String FRIEND_DEFAULT_NAME = "חבר";
    public static final String MY_DEFAULT_NAME = "אני";

    private VoicemailCalc() {
    }

    /**
     * Normalizes any Israeli phone format (+9725..., 9725..., 05X-XXXXXXX) into 10-digit 05XXXXXXXX.
     */
    public static String normalizePhone(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        String digits = sb.toString();
        if (digits.startsWith("972") && digits.length() >= 11) {
            digits = "0" + digits.substring(3);
        } else if (digits.length() == 9 && digits.startsWith("5")) {
            digits = "0" + digits;
        }
        return digits;
    }

    /**
     * Computes Israeli direct-to-voicemail dial number (does NOT ring recipient's phone!):
     *   0556736912 -> 151556736912
     *   0504118442 -> 151504118442
     */
    public static String computeDirectVoicemailNumber(String phone) {
        String norm = normalizePhone(phone);
        if (norm.length() == 10 && norm.startsWith("0")) {
            return "151" + norm.substring(1);
        }
        if (norm.startsWith("151") && norm.length() >= 11) {
            return norm;
        }
        return norm;
    }

    /**
     * Computes the carrier self-voicemail retrieval number dialed from the recipient's own phone.
     */
    public static String computeSelfVoicemailNumber(String myPhone) {
        String norm = normalizePhone(myPhone);
        if (norm.startsWith("052")) {
            return "*80"; // Cellcom
        }
        // Pelephone (050), Rami Levy (055-67), Partner (054), HOT (053), Golan (058)
        return "*151";
    }

    /**
     * Returns the carrier label in Hebrew based on Israeli prefix (note: number portability may vary).
     */
    public static String detectCarrierHebrew(String phone) {
        String norm = normalizePhone(phone);
        if (norm.startsWith("05567") || norm.startsWith("05555") || norm.startsWith("0556")) {
            return "רמי לוי (פלאפון)";
        }
        if (norm.startsWith("050")) {
            return "פלאפון";
        }
        if (norm.startsWith("052")) {
            return "סלקום";
        }
        if (norm.startsWith("053")) {
            return "הוט מובייל";
        }
        if (norm.startsWith("054")) {
            return "פרטנר";
        }
        if (norm.startsWith("058")) {
            return "גולן טלקום";
        }
        return "סלולר ישראל";
    }

    public static String formatDisplayPhone(String phone) {
        String norm = normalizePhone(phone);
        if (norm.length() == 10 && norm.startsWith("05")) {
            return norm.substring(0, 3) + "-" + norm.substring(3);
        }
        return phone == null ? "" : phone;
    }
}
