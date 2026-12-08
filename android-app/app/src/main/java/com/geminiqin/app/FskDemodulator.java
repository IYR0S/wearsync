package com.geminiqin.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Backup BFSK Downlink Demodulator + 16-bit mono WAV writer for GeminiQin.
 *
 * Parameters:
 *   - 8000 Hz, 16-bit signed mono PCM
 *   - 1200 Hz (mark '1') / 2200 Hz (space '0'), 50 baud (160 samples/bit)
 *   - 8 sub-bit phase alignments (20-sample steps)
 *   - 16-bit sync word 0xD391
 *   - CRC-16-CCITT (False): poly 0x1021, init 0xFFFF
 *   - Compact 1-byte Hebrew unpacker (0x80..0x9A -> U+05D0..U+05EA)
 *
 * Exact protocol mirror of yemot_server/fsk_modem.py.
 */
public final class FskDemodulator {

    public static final int SAMPLE_RATE = 8000;
    public static final int BAUD_RATE = 50;
    public static final int SAMPLES_PER_BIT = SAMPLE_RATE / BAUD_RATE; // 160
    public static final double FREQ_MARK = 1200.0;
    public static final double FREQ_SPACE = 2200.0;
    public static final int SYNC_WORD = 0xD391;
    public static final int NUM_PHASES = 8;

    private static final int HEBREW_BASE = 0x05D0;
    private static final int HEBREW_BYTE_BASE = 0x80;
    private static final int HEBREW_BYTE_END = 0x9A;

    private FskDemodulator() {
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

    public static String decode(short[] samples, int sampleCount) {
        if (samples == null || sampleCount < SAMPLES_PER_BIT * 40) {
            return null;
        }
        double coeffMark = 2.0 * Math.cos(2.0 * Math.PI * FREQ_MARK / SAMPLE_RATE);
        double coeffSpace = 2.0 * Math.cos(2.0 * Math.PI * FREQ_SPACE / SAMPLE_RATE);
        int phaseStep = SAMPLES_PER_BIT / NUM_PHASES; // 20

        int maxBits = sampleCount / SAMPLES_PER_BIT + 1;
        byte[] bits = new byte[maxBits];

        for (int phase = 0; phase < NUM_PHASES; phase++) {
            int offset = phase * phaseStep;
            int bitCount = 0;
            int pos = offset;
            while (pos + SAMPLES_PER_BIT <= sampleCount) {
                double pMark = goertzelPower(samples, pos, SAMPLES_PER_BIT, coeffMark);
                double pSpace = goertzelPower(samples, pos, SAMPLES_PER_BIT, coeffSpace);
                bits[bitCount++] = (byte) (pMark >= pSpace ? 1 : 0);
                pos += SAMPLES_PER_BIT;
            }
            String decoded = decodeBits(bits, bitCount);
            if (decoded != null) {
                return decoded;
            }
        }
        return null;
    }

    public static String decode(short[] samples) {
        return samples == null ? null : decode(samples, samples.length);
    }

    /**
     * Write 16-bit signed mono PCM samples to a standard WAV file.
     */
    public static void writeWavFile(File outFile, short[] samples, int sampleCount, int sampleRate)
            throws IOException {
        int byteRate = sampleRate * 2;
        int dataSize = sampleCount * 2;
        int chunkSize = 36 + dataSize;

        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        FileOutputStream fos = new FileOutputStream(outFile);
        try {
            byte[] header = new byte[44];
            // "RIFF"
            header[0] = 'R'; header[1] = 'I'; header[2] = 'F'; header[3] = 'F';
            writeIntLE(header, 4, chunkSize);
            // "WAVE"
            header[8] = 'W'; header[9] = 'A'; header[10] = 'V'; header[11] = 'E';
            // "fmt "
            header[12] = 'f'; header[13] = 'm'; header[14] = 't'; header[15] = ' ';
            writeIntLE(header, 16, 16);            // Subchunk1Size (PCM)
            writeShortLE(header, 20, (short) 1);   // AudioFormat = 1 (PCM)
            writeShortLE(header, 22, (short) 1);   // NumChannels = 1 (mono)
            writeIntLE(header, 24, sampleRate);    // SampleRate
            writeIntLE(header, 28, byteRate);      // ByteRate
            writeShortLE(header, 32, (short) 2);   // BlockAlign
            writeShortLE(header, 34, (short) 16);  // BitsPerSample
            // "data"
            header[36] = 'd'; header[37] = 'a'; header[38] = 't'; header[39] = 'a';
            writeIntLE(header, 40, dataSize);
            fos.write(header);

            byte[] buf = new byte[4096];
            int bufPos = 0;
            for (int i = 0; i < sampleCount; i++) {
                short s = samples[i];
                buf[bufPos++] = (byte) (s & 0xFF);
                buf[bufPos++] = (byte) ((s >> 8) & 0xFF);
                if (bufPos == buf.length) {
                    fos.write(buf, 0, bufPos);
                    bufPos = 0;
                }
            }
            if (bufPos > 0) {
                fos.write(buf, 0, bufPos);
            }
        } finally {
            fos.close();
        }
    }

    private static void writeIntLE(byte[] dst, int offset, int val) {
        dst[offset] = (byte) (val & 0xFF);
        dst[offset + 1] = (byte) ((val >> 8) & 0xFF);
        dst[offset + 2] = (byte) ((val >> 16) & 0xFF);
        dst[offset + 3] = (byte) ((val >> 24) & 0xFF);
    }

    private static void writeShortLE(byte[] dst, int offset, short val) {
        dst[offset] = (byte) (val & 0xFF);
        dst[offset + 1] = (byte) ((val >> 8) & 0xFF);
    }
}
