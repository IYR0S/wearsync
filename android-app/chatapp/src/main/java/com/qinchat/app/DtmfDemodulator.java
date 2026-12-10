package com.qinchat.app;

import java.util.ArrayList;
import java.util.List;

/**
 * GSM-Hardened 2-Pass Adaptive Goertzel DTMF Downlink Demodulator for QinChat.
 * Decodes Yemot 16-symbol DTMF responses (A B C D + Len + Hebrew/ASCII + CRC-16).
 */
public final class DtmfDemodulator {

    public static final int SAMPLE_RATE = 8000;
    public static final int WINDOW_SAMPLES = 200;
    public static final int HOP_SAMPLES = 80;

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
        if (sym >= '0' && sym <= '9') return sym - '0';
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
        double s1 = 0.0, s2 = 0.0;
        for (int i = 0; i < WINDOW_SAMPLES; i++) {
            double s0 = window[i] + coeff * s1 - s2;
            s2 = s1;
            s1 = s0;
        }
        return s1 * s1 + s2 * s2 - coeff * s1 * s2;
    }

    private static char detectFrameSymbol(
            short[] samples, int start, double[] windowBuf,
            double minEnergy, double minDominance, double minTwist, double maxTwist, double minPurity) {
        double energy = 0.0;
        for (int i = 0; i < WINDOW_SAMPLES; i++) {
            double x = samples[start + i] * HANN[i];
            windowBuf[i] = x;
            energy += x * x;
        }
        if (energy < minEnergy) return 0;

        int rBest = 0;
        double rMax = -1.0, rSecond = -1.0;
        for (int i = 0; i < 4; i++) {
            double p = goertzelWindowed(windowBuf, ROW_COEFFS[i]);
            if (p > rMax) { rSecond = rMax; rMax = p; rBest = i; }
            else if (p > rSecond) { rSecond = p; }
        }
        int cBest = 0;
        double cMax = -1.0, cSecond = -1.0;
        for (int i = 0; i < 4; i++) {
            double p = goertzelWindowed(windowBuf, COL_COEFFS[i]);
            if (p > cMax) { cSecond = cMax; cMax = p; cBest = i; }
            else if (p > cSecond) { cSecond = p; }
        }
        if (rMax < minDominance * (rSecond + 1.0) || cMax < minDominance * (cSecond + 1.0)) return 0;
        double twist = cMax / (rMax + 1.0);
        if (twist < minTwist || twist > maxTwist) return 0;
        double purity = (rMax + cMax) / (energy * (WINDOW_SAMPLES * 0.5) + 1.0);
        if (purity < minPurity) return 0;
        return DTMF_GRID[rBest][cBest];
    }

    private static List<Character> demodulateSymbolsWithProfile(
            short[] samples, int startOffset, int sampleCount,
            double minEnergy, double minDominance, double minTwist, double maxTwist, double minPurity) {
        List<Character> symbols = new ArrayList<Character>();
        if (samples == null || sampleCount < WINDOW_SAMPLES || startOffset < 0) return symbols;
        int endLimit = Math.min(samples.length, startOffset + sampleCount);
        double[] windowBuf = new double[WINDOW_SAMPLES];
        char activeSym = 0;
        int runCount = 0;
        boolean emitted = false;

        for (int pos = startOffset; pos + WINDOW_SAMPLES <= endLimit; pos += HOP_SAMPLES) {
            char sym = detectFrameSymbol(samples, pos, windowBuf, minEnergy, minDominance, minTwist, maxTwist, minPurity);
            if (sym != 0) {
                if (sym == activeSym) {
                    runCount++;
                    if (!emitted && runCount >= 2) {
                        symbols.add(sym);
                        emitted = true;
                    }
                } else {
                    activeSym = sym;
                    runCount = 1;
                    emitted = false;
                }
            } else {
                activeSym = 0;
                runCount = 0;
                emitted = false;
            }
        }
        return symbols;
    }

    private static String decodeFromSymbols(List<Character> symbols) {
        int n = symbols.size();
        if (n < 10) return null;
        for (int i = 0; i <= n - 10; i++) {
            if (symbols.get(i) == 'A' && symbols.get(i + 1) == 'B'
                    && symbols.get(i + 2) == 'C' && symbols.get(i + 3) == 'D') {
                int lenHi = symbolToNibble(symbols.get(i + 4));
                int lenLo = symbolToNibble(symbols.get(i + 5));
                if (lenHi < 0 || lenLo < 0) continue;
                int len = (lenHi << 4) | lenLo;
                int totalNeeded = 4 + 2 + len * 2 + 4;
                if (i + totalNeeded > n) continue;

                byte[] frameBody = new byte[1 + len];
                frameBody[0] = (byte) len;
                int pos = i + 6;
                boolean valid = true;
                for (int b = 0; b < len; b++) {
                    int hi = symbolToNibble(symbols.get(pos));
                    int lo = symbolToNibble(symbols.get(pos + 1));
                    if (hi < 0 || lo < 0) { valid = false; break; }
                    frameBody[1 + b] = (byte) ((hi << 4) | lo);
                    pos += 2;
                }
                if (!valid) continue;

                int c0 = symbolToNibble(symbols.get(pos));
                int c1 = symbolToNibble(symbols.get(pos + 1));
                int c2 = symbolToNibble(symbols.get(pos + 2));
                int c3 = symbolToNibble(symbols.get(pos + 3));
                if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) continue;
                int rxCrc = (((c0 << 4) | c1) << 8) | ((c2 << 4) | c3);
                int calcCrc = FskModem.crc16Ccitt(frameBody, 0, frameBody.length);
                if (calcCrc == rxCrc) {
                    return FskModem.unpackHebrewText(frameBody, 1, len);
                }
            }
        }
        return null;
    }

    public static String decodeRange(short[] samples, int startOffset, int count) {
        if (samples == null || count < WINDOW_SAMPLES * 8 || startOffset < 0) return null;
        String res = decodeFromSymbols(demodulateSymbolsWithProfile(
                samples, startOffset, count, 3.0e4, 2.6, 0.08, 12.0, 0.09));
        if (res != null) return res;
        return decodeFromSymbols(demodulateSymbolsWithProfile(
                samples, startOffset, count, 1.0e4, 2.0, 0.04, 25.0, 0.06));
    }

    public static String decode(short[] samples, int sampleCount) {
        return decodeRange(samples, 0, sampleCount);
    }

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
