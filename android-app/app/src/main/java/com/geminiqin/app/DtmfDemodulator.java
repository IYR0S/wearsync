package com.geminiqin.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Primary GSM-Resilient DTMF Downlink Demodulator for GeminiQin (Mode '3').
 *
 * 8-frequency Goertzel DTMF decoder:
 *   - Row frequencies: 697, 770, 852, 941 Hz
 *   - Col frequencies: 1209, 1336, 1477, 1633 Hz
 *   - Sample rate: 8000 Hz, 25ms window (200 samples), 10ms hop (80 samples)
 *   - 2-frame debounce, dual-tone dominance + twist checks
 *   - Locks onto sync header A B C D, reads [Length][1-byte Hebrew][CRC-16-CCITT]
 *
 * Exact protocol mirror of yemot_server/dtmf_modem.py.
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

    private static char detectFrameSymbol(short[] samples, int start, double[] windowBuf) {
        double energy = 0.0;
        for (int i = 0; i < WINDOW_SAMPLES; i++) {
            double x = samples[start + i] * HANN[i];
            windowBuf[i] = x;
            energy += x * x;
        }
        if (energy < 1.0e5) {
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

        // Dominance checks
        if (rMax <= 3.5 * Math.max(rSecond, 1.0)) {
            return 0;
        }
        if (cMax <= 3.5 * Math.max(cSecond, 1.0)) {
            return 0;
        }

        // Twist check
        if (cMax <= 0.0) {
            return 0;
        }
        double twist = rMax / cMax;
        if (twist < 0.15 || twist > 6.5) {
            return 0;
        }

        // Spectral purity check
        double purity = (rMax + cMax) / (energy * (WINDOW_SAMPLES * 0.5));
        if (purity < 0.12) {
            return 0;
        }

        return DTMF_GRID[rBest][cBest];
    }

    public static List<Character> demodulateSymbols(short[] samples, int sampleCount) {
        List<Character> emitted = new ArrayList<Character>();
        if (samples == null || sampleCount < WINDOW_SAMPLES) {
            return emitted;
        }

        double[] windowBuf = new double[WINDOW_SAMPLES];
        char candidate = 0;
        int candidateCount = 0;
        char latched = 0;
        int noneCount = 0;

        for (int pos = 0; pos + WINDOW_SAMPLES <= sampleCount; pos += HOP_SAMPLES) {
            char sym = detectFrameSymbol(samples, pos, windowBuf);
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
                // 2-frame debounce
                if (candidateCount >= 2 && sym != latched) {
                    emitted.add(sym);
                    latched = sym;
                }
            }
        }
        return emitted;
    }

    public static String decodeFromSymbols(List<Character> symbols) {
        int n = symbols.size();
        if (n < 10) {
            return null;
        }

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

    public static String decode(short[] samples, int sampleCount) {
        List<Character> symbols = demodulateSymbols(samples, sampleCount);
        return decodeFromSymbols(symbols);
    }

    public static String decode(short[] samples) {
        return samples == null ? null : decode(samples, samples.length);
    }

    /**
     * Detects the Yemot ext 1/3 ready.wav beacon sequence (D, *, D) in a live PCM slice
     * so CallSessionManager knows the exact millisecond Yemot is listening for DTMF input.
     */
    public static boolean containsReadyBeacon(short[] samples, int startOffset, int count) {
        if (samples == null || count < WINDOW_SAMPLES * 3 || startOffset < 0 || startOffset + count > samples.length) {
            return false;
        }
        short[] slice = new short[count];
        System.arraycopy(samples, startOffset, slice, 0, count);
        List<Character> symbols = demodulateSymbols(slice, count);
        for (int i = 0; i <= symbols.size() - 3; i++) {
            if (symbols.get(i) == 'D' && symbols.get(i + 1) == '*' && symbols.get(i + 2) == 'D') {
                return true;
            }
        }
        return false;
    }
}
