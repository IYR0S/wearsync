package com.geminiqin.app;

import java.util.ArrayList;
import java.util.List;

/**
 * GSM-Hardened 8-frequency Goertzel DTMF Downlink Demodulator for GeminiQin.
 *
 * Uses a 2-pass adaptive decoder (Standard Telephony -> Harsh GSM/High-Band Twist)
 * so 1633 Hz column attenuation (which affects A, B, C, D sync symbols on cellular lines!)
 * never prevents locking onto the A B C D header. CRC-16-CCITT guarantees 100% exact text.
 */
public final class DtmfDemodulator {

    public static final int SAMPLE_RATE = 8000;
    public static final int WINDOW_SAMPLES = 200; // 25ms
    public static final int HOP_SAMPLES = 80;     // 10ms

    private static final double[] ROW_FREQS = {697.0, 770.0, 852.0, 941.0};
    private static final double[] COL_FREQS = {1209.0, 1336.0, 1477.0, 1633.0};

    private static final char[][] DTMF_GRID = {
        {'1', '2', '3', 'A'},
        {'4', '5', '6', 'B'},
        {'7', '8', '9', 'C'},
        {'*', '0', '#', 'D'}
    };

    private static final double[] HANN = new double[WINDOW_SAMPLES];
    private static final double[] ROW_COEFFS = new double[4];
    private static final double[] COL_COEFFS = new double[4];

    static {
        for (int i = 0; i < WINDOW_SAMPLES; i++) {
            HANN[i] = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (WINDOW_SAMPLES - 1)));
        }
        for (int i = 0; i < 4; i++) {
            ROW_COEFFS[i] = 2.0 * Math.cos(2.0 * Math.PI * ROW_FREQS[i] / SAMPLE_RATE);
            COL_COEFFS[i] = 2.0 * Math.cos(2.0 * Math.PI * COL_FREQS[i] / SAMPLE_RATE);
        }
    }

    private DtmfDemodulator() {
    }

    private static int symbolToNibble(char sym) {
        if (sym >= '0' && sym <= '9') {
            return sym - '0';
        }
        switch (sym) {
            case 'A': return 10;
            case 'B': return 11;
            case 'C': return 12;
            case 'D': return 13;
            case '*': return 14;
            case '#': return 15;
            default:  return -1;
        }
    }

    private static double goertzelWindowed(double[] window, double coeff) {
        double s1 = 0.0;
        double s2 = 0.0;
        for (int i = 0; i < WINDOW_SAMPLES; i++) {
            double s0 = window[i] + coeff * s1 - s2;
            s2 = s1;
            s1 = s0;
        }
        return s1 * s1 + s2 * s2 - coeff * s1 * s2;
    }

    private static char detectFrameSymbol(
            short[] samples,
            int start,
            double[] windowBuf,
            double minEnergy,
            double minDominance,
            double minTwist,
            double maxTwist,
            double minPurity) {
        double energy = 0.0;
        for (int i = 0; i < WINDOW_SAMPLES; i++) {
            double x = samples[start + i] * HANN[i];
            windowBuf[i] = x;
            energy += x * x;
        }
        if (energy < minEnergy) {
            return 0;
        }

        int rBest = 0;
        double rMax = -1.0;
        double rSecond = -1.0;
        for (int i = 0; i < 4; i++) {
            double p = goertzelWindowed(windowBuf, ROW_COEFFS[i]);
            if (p > rMax) {
                rSecond = rMax;
                rMax = p;
                rBest = i;
            } else if (p > rSecond) {
                rSecond = p;
            }
        }

        int cBest = 0;
        double cMax = -1.0;
        double cSecond = -1.0;
        for (int i = 0; i < 4; i++) {
            double p = goertzelWindowed(windowBuf, COL_COEFFS[i]);
            if (p > cMax) {
                cSecond = cMax;
                cMax = p;
                cBest = i;
            } else if (p > cSecond) {
                cSecond = p;
            }
        }

        if (rMax <= minDominance * Math.max(rSecond, 1.0)) {
            return 0;
        }
        if (cMax <= minDominance * Math.max(cSecond, 1.0)) {
            return 0;
        }
        if (cMax <= 0.0) {
            return 0;
        }
        double twist = rMax / cMax;
        if (twist < minTwist || twist > maxTwist) {
            return 0;
        }
        double purity = (rMax + cMax) / (energy * (WINDOW_SAMPLES * 0.5));
        if (purity < minPurity) {
            return 0;
        }
        return DTMF_GRID[rBest][cBest];
    }

    private static List<Character> demodulateSymbolsWithProfile(
            short[] samples,
            int startOffset,
            int sampleCount,
            double minEnergy,
            double minDominance,
            double minTwist,
            double maxTwist,
            double minPurity) {
        List<Character> emitted = new ArrayList<Character>();
        if (samples == null || sampleCount < WINDOW_SAMPLES || startOffset < 0) {
            return emitted;
        }
        int endLimit = Math.min(samples.length, startOffset + sampleCount);
        double[] windowBuf = new double[WINDOW_SAMPLES];
        char candidate = 0;
        int candidateCount = 0;
        char latched = 0;
        int noneCount = 0;

        for (int pos = startOffset; pos + WINDOW_SAMPLES <= endLimit; pos += HOP_SAMPLES) {
            char sym = detectFrameSymbol(
                    samples, pos, windowBuf, minEnergy, minDominance, minTwist, maxTwist, minPurity);
            if (sym == 0) {
                noneCount++;
                candidate = 0;
                candidateCount = 0;
                if (noneCount >= 1) {
                    latched = 0;
                }
            } else {
                noneCount = 0;
                if (sym == candidate) {
                    candidateCount++;
                } else {
                    candidate = sym;
                    candidateCount = 1;
                }
                if (candidateCount >= 2 && sym != latched) {
                    emitted.add(sym);
                    latched = sym;
                }
            }
        }
        return emitted;
    }

    public static List<Character> demodulateSymbols(short[] samples, int sampleCount) {
        return demodulateSymbolsWithProfile(
                samples, 0, sampleCount, 3.0e4, 2.6, 0.08, 12.0, 0.09);
    }

    public static String decodeFromSymbols(List<Character> symbols) {
        int n = symbols.size();
        if (n < 10) {
            return null;
        }

        // Scan from start to find any valid A B C D + Length + Payload + CRC-16-CCITT frame
        for (int i = 0; i <= n - 10; i++) {
            if (symbols.get(i) == 'A'
                    && symbols.get(i + 1) == 'B'
                    && symbols.get(i + 2) == 'C'
                    && symbols.get(i + 3) == 'D') {
                int pos = i + 4;
                int hiLen = symbolToNibble(symbols.get(pos));
                int loLen = symbolToNibble(symbols.get(pos + 1));
                if (hiLen < 0 || loLen < 0) {
                    continue;
                }
                int len = (hiLen << 4) | loLen;
                pos += 2;

                int needed = (len + 2) * 2;
                if (pos + needed > n) {
                    continue;
                }

                byte[] frameBody = new byte[1 + len];
                frameBody[0] = (byte) len;
                boolean valid = true;
                for (int b = 0; b < len; b++) {
                    int hi = symbolToNibble(symbols.get(pos));
                    int lo = symbolToNibble(symbols.get(pos + 1));
                    if (hi < 0 || lo < 0) {
                        valid = false;
                        break;
                    }
                    frameBody[1 + b] = (byte) ((hi << 4) | lo);
                    pos += 2;
                }
                if (!valid) {
                    continue;
                }

                int crcHi0 = symbolToNibble(symbols.get(pos));
                int crcHi1 = symbolToNibble(symbols.get(pos + 1));
                int crcLo0 = symbolToNibble(symbols.get(pos + 2));
                int crcLo1 = symbolToNibble(symbols.get(pos + 3));
                if (crcHi0 < 0 || crcHi1 < 0 || crcLo0 < 0 || crcLo1 < 0) {
                    continue;
                }
                int rxCrc = (((crcHi0 << 4) | crcHi1) << 8) | ((crcLo0 << 4) | crcLo1);
                int calcCrc = FskDemodulator.crc16Ccitt(frameBody, 0, frameBody.length);
                if (calcCrc == rxCrc) {
                    return FskDemodulator.unpackHebrewText(frameBody, 1, len);
                }
            }
        }
        return null;
    }

    /**
     * 2-pass adaptive decoder over a range [startOffset, startOffset + count).
     */
    public static String decodeRange(short[] samples, int startOffset, int count) {
        if (samples == null || count < WINDOW_SAMPLES * 8 || startOffset < 0) {
            return null;
        }
        // Pass 1: Standard telephony (up to ~11 dB twist tolerance for 1633 Hz GSM rolloff)
        List<Character> syms1 = demodulateSymbolsWithProfile(
                samples, startOffset, count, 3.0e4, 2.6, 0.08, 12.0, 0.09);
        String res = decodeFromSymbols(syms1);
        if (res != null) {
            return res;
        }
        // Pass 2: Harsh GSM / quiet recording / heavy high-band attenuation (~14 dB twist)
        List<Character> syms2 = demodulateSymbolsWithProfile(
                samples, startOffset, count, 1.0e4, 2.0, 0.04, 25.0, 0.06);
        return decodeFromSymbols(syms2);
    }

    public static String decode(short[] samples, int sampleCount) {
        return decodeRange(samples, 0, sampleCount);
    }

    public static String decode(short[] samples) {
        return samples == null ? null : decodeRange(samples, 0, samples.length);
    }

    /**
     * Detects Yemot ext 1/3 ready.wav beacon (D, *, D) with GSM-tolerant 1633 Hz twist handling.
     */
    public static boolean containsReadyBeacon(short[] samples, int startOffset, int count) {
        if (samples == null || count < WINDOW_SAMPLES * 3 || startOffset < 0 || startOffset + count > samples.length) {
            return false;
        }
        List<Character> symbols = demodulateSymbolsWithProfile(
                samples, startOffset, count, 1.5e4, 2.2, 0.05, 20.0, 0.07);
        for (int i = 0; i <= symbols.size() - 3; i++) {
            if (symbols.get(i) == 'D' && symbols.get(i + 1) == '*' && symbols.get(i + 2) == 'D') {
                return true;
            }
        }
        return false;
    }
}
