package com.qinchat.app;

/**
 * GSM / Voicemail-Hardened Bidirectional BFSK Modem for QinChat (WhatsApp FSK).
 *
 * Designed specifically to survive DOUBLE cellular AMR-NB voice compression
 * (sender uplink -> carrier voicemail storage -> recipient downlink playback):
 *   - Primary Voicemail Profile:
 *       8000 Hz, 16-bit signed mono PCM
 *       Mark ('1') = 1000 Hz, Space ('0') = 1800 Hz (dead-center of 300-3400 Hz GSM band!)
 *       Baud rate  = 32 baud (250 samples/bit = 31.25ms/bit)
 *   - Secondary Compatibility Profile (auto-decoded on receive):
 *       Mark ('1') = 1200 Hz, Space ('0') = 2200 Hz, 50 baud (160 samples/bit)
 *
 * Frame format (MSB-first):
 *   - Preamble: 32 alternating bits (0xAA x 4)
 *   - Sync word: 16-bit 0xD391
 *   - Length: 1 byte (1..180)
 *   - Payload: compact 1-byte Hebrew (0x80..0x9A) + ASCII (0x0A, 0x20..0x7E)
 *   - CRC-16-CCITT (False): 2 bytes big-endian over [Length + Payload]
 *
 * Includes adaptive Mark/Space tilt compensation (handles up to 12 dB GSM frequency rolloff!)
 * and a voicemail recording-beep detector.
 */
public final class FskModem {

    public static final int SAMPLE_RATE = 8000;

    // Primary voicemail-hardened profile (1000/1800 Hz @ 32 baud)
    public static final int PRIMARY_BAUD = 32;
    public static final int PRIMARY_SPB = SAMPLE_RATE / PRIMARY_BAUD; // 250 samples/bit
    public static final double PRIMARY_MARK = 1000.0;
    public static final double PRIMARY_SPACE = 1800.0;

    // Legacy compatibility profile (1200/2200 Hz @ 50 baud)
    public static final int LEGACY_BAUD = 50;
    public static final int LEGACY_SPB = SAMPLE_RATE / LEGACY_BAUD; // 160 samples/bit
    public static final double LEGACY_MARK = 1200.0;
    public static final double LEGACY_SPACE = 2200.0;

    public static final int SYNC_WORD = 0xD391;
    private static final int HEBREW_BASE = 0x05D0;
    private static final int HEBREW_END = 0x05EA;
    private static final int HEBREW_BYTE_BASE = 0x80;
    private static final int HEBREW_BYTE_END = 0x9A;

    private FskModem() {
    }

    public static int crc16Ccitt(byte[] data, int offset, int length) {
        int crc = 0xFFFF;
        int end = offset + length;
        for (int i = offset; i < end; i++) {
            crc ^= (data[i] & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return crc;
    }

    public static byte[] packHebrewText(String text, int maxBytes) {
        if (text == null || text.isEmpty()) {
            return new byte[0];
        }
        byte[] tmp = new byte[Math.min(maxBytes, text.length())];
        int n = 0;
        for (int i = 0; i < text.length() && n < maxBytes; i++) {
            char ch = text.charAt(i);
            if (ch == '\u05f3' || ch == '\u2018' || ch == '\u2019') ch = '\'';
            else if (ch == '\u05f4' || ch == '\u201c' || ch == '\u201d') ch = '"';
            else if (ch == '\u2013' || ch == '\u2014') ch = '-';
            else if (ch == '\r') continue;
            else if (ch == '\t') ch = ' ';

            if (ch >= HEBREW_BASE && ch <= HEBREW_END) {
                tmp[n++] = (byte) (HEBREW_BYTE_BASE + (ch - HEBREW_BASE));
            } else if (ch == 0x0A || (ch >= 0x20 && ch <= 0x7E)) {
                tmp[n++] = (byte) ch;
            }
        }
        byte[] out = new byte[n];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    public static String unpackHebrewText(byte[] payload, int offset, int length) {
        StringBuilder sb = new StringBuilder(length);
        int end = offset + length;
        for (int i = offset; i < end; i++) {
            int b = payload[i] & 0xFF;
            if (b >= HEBREW_BYTE_BASE && b <= HEBREW_BYTE_END) {
                sb.append((char) (HEBREW_BASE + (b - HEBREW_BYTE_BASE)));
            } else if (b == 0x0A || (b >= 0x20 && b <= 0x7E)) {
                sb.append((char) b);
            }
        }
        return sb.toString();
    }

    /**
     * Encodes Hebrew/ASCII text into 8000 Hz 16-bit mono BFSK PCM (1000/1800 Hz @ 32 baud).
     * Transmits the frame twice with a short gap for double-redundancy over voicemail!
     */
    public static short[] encodeToPcm(String text, boolean doubleRedundancy) {
        byte[] payload = packHebrewText(text, 160);
        byte[] body = new byte[1 + payload.length];
        body[0] = (byte) payload.length;
        System.arraycopy(payload, 0, body, 1, payload.length);
        int crc = crc16Ccitt(body, 0, body.length);

        byte[] frame = new byte[body.length + 2];
        System.arraycopy(body, 0, frame, 0, body.length);
        frame[body.length] = (byte) ((crc >> 8) & 0xFF);
        frame[body.length + 1] = (byte) (crc & 0xFF);

        // 32 preamble + 16 sync + frame bits + 8 trailing mark bits
        int totalBits = 32 + 16 + frame.length * 8 + 8;
        byte[] bits = new byte[totalBits];
        int bi = 0;
        for (int p = 0; p < 4; p++) {
            for (int b = 7; b >= 0; b--) {
                bits[bi++] = (byte) ((0xAA >> b) & 1);
            }
        }
        for (int b = 15; b >= 0; b--) {
            bits[bi++] = (byte) ((SYNC_WORD >> b) & 1);
        }
        for (int i = 0; i < frame.length; i++) {
            int v = frame[i] & 0xFF;
            for (int b = 7; b >= 0; b--) {
                bits[bi++] = (byte) ((v >> b) & 1);
            }
        }
        for (int t = 0; t < 8; t++) {
            bits[bi++] = 1;
        }

        int copies = doubleRedundancy ? 2 : 1;
        int leadSilence = 2400; // 300ms
        int midGap = 2400;      // 300ms
        int trailSilence = 2400; // 300ms
        int frameSamples = totalBits * PRIMARY_SPB;
        int totalSamples = leadSilence + copies * frameSamples + (copies - 1) * midGap + trailSilence;
        short[] out = new short[totalSamples];

        double amp = 0.72 * 32767.0;
        double twoPiOverSr = 2.0 * Math.PI / SAMPLE_RATE;
        int pos = leadSilence;

        for (int copy = 0; copy < copies; copy++) {
            double phase = 0.0;
            int rampSamples = 24;
            for (int k = 0; k < totalBits; k++) {
                double freq = (bits[k] == 1) ? PRIMARY_MARK : PRIMARY_SPACE;
                double delta = twoPiOverSr * freq;
                for (int s = 0; s < PRIMARY_SPB; s++) {
                    double env = 1.0;
                    int sampleInFrame = k * PRIMARY_SPB + s;
                    if (sampleInFrame < rampSamples) {
                        env = sampleInFrame / (double) rampSamples;
                    } else if (sampleInFrame >= frameSamples - rampSamples) {
                        env = (frameSamples - 1 - sampleInFrame) / (double) rampSamples;
                    }
                    int val = (int) Math.round(amp * env * Math.sin(phase));
                    out[pos++] = (short) Math.max(-32768, Math.min(32767, val));
                    phase += delta;
                    if (phase >= 2.0 * Math.PI) {
                        phase -= 2.0 * Math.PI;
                    }
                }
            }
            if (copy < copies - 1) {
                pos += midGap;
            }
        }
        return out;
    }

    private static double goertzelPower(short[] samples, int start, int length, double coeff) {
        double s1 = 0.0;
        double s2 = 0.0;
        int end = start + length;
        for (int i = start; i < end; i++) {
            double s0 = samples[i] + coeff * s1 - s2;
            s2 = s1;
            s1 = s0;
        }
        return s1 * s1 + s2 * s2 - coeff * s1 * s2;
    }

    private static String decodeBits(byte[] bits, int bitCount) {
        if (bitCount < 16 + 8 + 16) {
            return null;
        }
        int shift = 0;
        for (int i = 0; i < bitCount; i++) {
            shift = ((shift << 1) | (bits[i] & 1)) & 0xFFFF;
            if (i >= 15 && shift == SYNC_WORD) {
                int pos = i + 1;
                if (pos + 8 + 16 > bitCount) {
                    continue;
                }
                int len = 0;
                for (int b = 0; b < 8; b++) {
                    len = (len << 1) | (bits[pos++] & 1);
                }
                if (len == 0 || len > 200) {
                    continue;
                }
                int needed = (len + 2) * 8;
                if (pos + needed > bitCount) {
                    continue;
                }
                byte[] frameBody = new byte[1 + len];
                frameBody[0] = (byte) len;
                for (int idx = 0; idx < len; idx++) {
                    int val = 0;
                    for (int b = 0; b < 8; b++) {
                        val = (val << 1) | (bits[pos++] & 1);
                    }
                    frameBody[1 + idx] = (byte) val;
                }
                int rxCrc = 0;
                for (int b = 0; b < 16; b++) {
                    rxCrc = (rxCrc << 1) | (bits[pos++] & 1);
                }
                int calcCrc = crc16Ccitt(frameBody, 0, frameBody.length);
                if (calcCrc == rxCrc) {
                    return unpackHebrewText(frameBody, 1, len);
                }
            }
        }
        return null;
    }

    private static String decodeWithProfile(
            short[] samples,
            int sampleCount,
            double freqMark,
            double freqSpace,
            int spb,
            int numPhases) {
        if (samples == null || sampleCount < spb * 40) {
            return null;
        }
        double coeffMark = 2.0 * Math.cos(2.0 * Math.PI * freqMark / SAMPLE_RATE);
        double coeffSpace = 2.0 * Math.cos(2.0 * Math.PI * freqSpace / SAMPLE_RATE);
        int phaseStep = Math.max(1, spb / numPhases);
        int maxBits = sampleCount / spb + 1;
        byte[] bits = new byte[maxBits];

        // Try standard balance (1.0) plus GSM high-band rolloff tilt factors (space attenuated!)
        double[] spaceGains = new double[]{1.0, 2.5, 6.0, 0.4};

        for (int phase = 0; phase < numPhases; phase++) {
            int offset = phase * phaseStep;
            int bitCount = 0;
            int pos = offset;
            double[] pM = new double[maxBits];
            double[] pS = new double[maxBits];
            while (pos + spb <= sampleCount) {
                pM[bitCount] = goertzelPower(samples, pos, spb, coeffMark);
                pS[bitCount] = goertzelPower(samples, pos, spb, coeffSpace);
                bitCount++;
                pos += spb;
            }
            for (int g = 0; g < spaceGains.length; g++) {
                double gain = spaceGains[g];
                for (int i = 0; i < bitCount; i++) {
                    bits[i] = (byte) (pM[i] >= pS[i] * gain ? 1 : 0);
                }
                String decoded = decodeBits(bits, bitCount);
                if (decoded != null) {
                    return decoded;
                }
            }
        }
        return null;
    }

    /**
     * Decodes FSK audio automatically trying both the voicemail-hardened 1000/1800 Hz @ 32 baud
     * profile AND the legacy 1200/2200 Hz @ 50 baud profile.
     */
    public static String decode(short[] samples, int sampleCount) {
        String res = decodeWithProfile(samples, sampleCount, PRIMARY_MARK, PRIMARY_SPACE, PRIMARY_SPB, 10);
        if (res != null) {
            return res;
        }
        return decodeWithProfile(samples, sampleCount, LEGACY_MARK, LEGACY_SPACE, LEGACY_SPB, 8);
    }

    public static String decode(short[] samples) {
        return samples == null ? null : decode(samples, samples.length);
    }

    /**
     * Detects carrier voicemail recording beep (450-1200 Hz steady tone for >= 220ms followed by
     * >= 120ms quiet) inside the latest audio window so FSK send starts right after the beep!
     */
    public static boolean detectRecordingBeepEnded(short[] samples, int startOffset, int count) {
        if (samples == null || count < 3200 || startOffset < 0 || startOffset + count > samples.length) {
            return false;
        }
        final int win = 160; // 20ms
        final double[] beepFreqs = new double[]{440.0, 500.0, 600.0, 800.0, 900.0, 1000.0, 1100.0};
        double[] coeffs = new double[beepFreqs.length];
        for (int f = 0; f < beepFreqs.length; f++) {
            coeffs[f] = 2.0 * Math.cos(2.0 * Math.PI * beepFreqs[f] / SAMPLE_RATE);
        }

        int consecutiveBeep = 0;
        int maxBeepRun = 0;
        int quietAfterBeep = 0;

        for (int pos = startOffset; pos + win <= startOffset + count; pos += win) {
            double energy = 0.0;
            for (int i = 0; i < win; i++) {
                double x = samples[pos + i];
                energy += x * x;
            }
            if (energy < 1.2e7) {
                if (maxBeepRun >= 11) { // >= 220ms steady tone seen before silence
                    quietAfterBeep++;
                    if (quietAfterBeep >= 6) { // >= 120ms silence after beep
                        return true;
                    }
                }
                consecutiveBeep = 0;
                continue;
            }

            double bestTone = 0.0;
            for (int f = 0; f < coeffs.length; f++) {
                double p = goertzelPower(samples, pos, win, coeffs[f]);
                if (p > bestTone) bestTone = p;
            }
            // Pure sine tone has high ratio of single-bin power to total energy
            double purity = bestTone / (energy * (win * 0.5) + 1.0);
            if (purity > 0.42) {
                consecutiveBeep++;
                if (consecutiveBeep > maxBeepRun) {
                    maxBeepRun = consecutiveBeep;
                }
                quietAfterBeep = 0;
            } else {
                consecutiveBeep = 0;
            }
        }
        return false;
    }
}
