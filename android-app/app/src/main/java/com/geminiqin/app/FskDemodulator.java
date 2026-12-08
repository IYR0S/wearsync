package com.geminiqin.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * GSM-Resilient BFSK Audio Demodulator (8000 Hz, 50 baud, 1200/2200 Hz).
 * Exact mirror of yemot_server/fsk_modem.py.
 * Runs cleanly on low-end KitKat (API 19) CPUs using the Goertzel algorithm.
 */
public final class FskDemodulator {

    public static final int SAMPLE_RATE = 8000;
    public static final int BAUD_RATE = 50;
    public static final int SAMPLES_PER_BIT = SAMPLE_RATE / BAUD_RATE; // 160 samples = 20ms
    public static final double FREQ_MARK = 1200.0;  // '1'
    public static final double FREQ_SPACE = 2200.0; // '0'

    private static final int SYNC_WORD = 0xD391;
    private static final int MAX_PAYLOAD_BYTES = 240;
    private static final String HEBREW_CHARS = "אבגדהוזחטיכךלמםנןסעפףצץקרשת";

    private FskDemodulator() {}

    public static String decode(short[] samples, int sampleCount) {
        if (samples == null || sampleCount < SAMPLES_PER_BIT * 40) {
            return null;
        }

        // Scan 8 sub-bit phase offsets (step = 20 samples = 2.5ms)
        for (int phaseOffset = 0; phaseOffset < SAMPLES_PER_BIT; phaseOffset += 20) {
            int numBits = (sampleCount - phaseOffset) / SAMPLES_PER_BIT;
            if (numBits < 40) {
                continue;
            }
            byte[] bits = new byte[numBits];
            for (int b = 0; b < numBits; b++) {
                int idx = phaseOffset + b * SAMPLES_PER_BIT;
                double pMark = goertzelPower(samples, idx + 20, SAMPLES_PER_BIT - 40, FREQ_MARK);
                double pSpace = goertzelPower(samples, idx + 20, SAMPLES_PER_BIT - 40, FREQ_SPACE);
                bits[b] = (byte) (pMark >= pSpace ? 1 : 0);
            }

            int reg = 0;
            for (int i = 0; i < numBits; i++) {
                reg = ((reg << 1) | (bits[i] & 1)) & 0xFFFF;
                if (i >= 15 && reg == SYNC_WORD) {
                    int startBit = i + 1;
                    if (startBit + 8 > numBits) {
                        continue;
                    }
                    int length = readByte(bits, startBit);
                    if (length < 1 || length > MAX_PAYLOAD_BYTES) {
                        continue;
                    }
                    int totalBytes = 1 + length + 2;
                    if (startBit + totalBytes * 8 > numBits) {
                        continue;
                    }

                    byte[] raw = new byte[totalBytes];
                    for (int byteIdx = 0; byteIdx < totalBytes; byteIdx++) {
                        raw[byteIdx] = (byte) readByte(bits, startBit + byteIdx * 8);
                    }

                    int recvCrc = ((raw[totalBytes - 2] & 0xFF) << 8) | (raw[totalBytes - 1] & 0xFF);
                    int calcCrc = crc16Ccitt(raw, 0, totalBytes - 2);
                    if (calcCrc == recvCrc) {
                        return unpackText(raw, 1, length);
                    }
                }
            }
        }
        return null;
    }

    private static int readByte(byte[] bits, int offset) {
        int val = 0;
        for (int k = 0; k < 8; k++) {
            val = (val << 1) | (bits[offset + k] & 1);
        }
        return val;
    }

    private static double goertzelPower(short[] samples, int start, int length, double targetFreq) {
        double omega = 2.0 * Math.PI * targetFreq / SAMPLE_RATE;
        double coeff = 2.0 * Math.cos(omega);
        double sPrev = 0.0;
        double sPrev2 = 0.0;
        int end = start + length;
        for (int i = start; i < end; i++) {
            double s = samples[i] + coeff * sPrev - sPrev2;
            sPrev2 = sPrev;
            sPrev = s;
        }
        return sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2;
    }

    public static int crc16Ccitt(byte[] data, int offset, int length) {
        int crc = 0xFFFF;
        for (int i = offset; i < offset + length; i++) {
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

    private static String unpackText(byte[] data, int offset, int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = offset; i < offset + length; i++) {
            int b = data[i] & 0xFF;
            if (b >= 0x80 && b < 0x80 + HEBREW_CHARS.length()) {
                sb.append(HEBREW_CHARS.charAt(b - 0x80));
            } else if ((b >= 0x20 && b <= 0x7E) || b == 0x0A) {
                sb.append((char) b);
            } else {
                sb.append('?');
            }
        }
        return sb.toString();
    }

    /** Writes 8000 Hz 16-bit mono PCM samples to a playable WAV file (fallback backup). */
    public static void writeWavFile(File outFile, short[] samples, int sampleCount) throws IOException {
        int dataSize = sampleCount * 2;
        FileOutputStream fos = new FileOutputStream(outFile);
        try {
            byte[] header = new byte[44];
            int totalDataLen = dataSize + 36;
            int byteRate = SAMPLE_RATE * 2;

            header[0] = 'R'; header[1] = 'I'; header[2] = 'F'; header[3] = 'F';
            writeIntLE(header, 4, totalDataLen);
            header[8] = 'W'; header[9] = 'A'; header[10] = 'V'; header[11] = 'E';
            header[12] = 'f'; header[13] = 'm'; header[14] = 't'; header[15] = ' ';
            writeIntLE(header, 16, 16);
            header[20] = 1; header[21] = 0; // PCM
            header[22] = 1; header[23] = 0; // Mono
            writeIntLE(header, 24, SAMPLE_RATE);
            writeIntLE(header, 28, byteRate);
            header[32] = 2; header[33] = 0; // Block align
            header[34] = 16; header[35] = 0; // Bits per sample
            header[36] = 'd'; header[37] = 'a'; header[38] = 't'; header[39] = 'a';
            writeIntLE(header, 40, dataSize);
            fos.write(header);

            byte[] buf = new byte[4096];
            int pos = 0;
            for (int i = 0; i < sampleCount; i++) {
                short s = samples[i];
                buf[pos++] = (byte) (s & 0xFF);
                buf[pos++] = (byte) ((s >> 8) & 0xFF);
                if (pos == buf.length) {
                    fos.write(buf, 0, pos);
                    pos = 0;
                }
            }
            if (pos > 0) {
                fos.write(buf, 0, pos);
            }
        } finally {
            fos.close();
        }
    }

    private static void writeIntLE(byte[] buf, int offset, int value) {
        buf[offset] = (byte) (value & 0xFF);
        buf[offset + 1] = (byte) ((value >> 8) & 0xFF);
        buf[offset + 2] = (byte) ((value >> 16) & 0xFF);
        buf[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }
}
