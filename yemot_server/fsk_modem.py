"""
fsk_modem.py - Narrowband GSM-Resilient BFSK Audio Modem (8000 Hz, 50 baud)
Exact protocol mirror of Android FskDemodulator.java.

Designed specifically to survive cellular GSM/AMR-NB voice compression (300-3400 Hz):
  - Sample rate: 8000 Hz (16-bit signed PCM mono)
  - Mark ('1'):  1200 Hz
  - Space ('0'): 2200 Hz
  - Baud rate:   50 bps (160 samples per bit = 20ms)
  - Compact 1-byte Hebrew codepage (א-ת mapped to 0x80..0x9A) -> cuts transmission time in HALF!
  - Framing:
      [Lead Silence 120ms]
      [Preamble: 0xAA, 0xAA] (16 bits alternating 1010... for carrier/AGC lock)
      [Sync Word: 0xD3, 0x91] (16 bits)
      [Length: 1 byte (1..240)]
      [Payload: Length bytes in compact Hebrew/ASCII encoding]
      [CRC-16-CCITT: 2 bytes big-endian]
      [Trail Silence 120ms]
"""

import math
import struct
import wave
from typing import List, Optional

SAMPLE_RATE = 8000
BAUD_RATE = 50
SAMPLES_PER_BIT = SAMPLE_RATE // BAUD_RATE  # 160 samples = 20ms
FREQ_MARK = 1200.0   # bit '1'
FREQ_SPACE = 2200.0  # bit '0'

PREAMBLE_BYTES = bytes([0xAA, 0xAA])
SYNC_WORD = bytes([0xD3, 0x91])
MAX_PAYLOAD_BYTES = 240

# Compact 1-byte Hebrew codepage (0x80..0x9A) matching FskDemodulator.java
HEBREW_CHARS = "אבגדהוזחטיכךלמםנןסעפףצץקרשת"
HEB_TO_BYTE = {ch: 0x80 + idx for idx, ch in enumerate(HEBREW_CHARS)}
BYTE_TO_HEB = {0x80 + idx: ch for idx, ch in enumerate(HEBREW_CHARS)}


def pack_text(text: str, max_bytes: int = MAX_PAYLOAD_BYTES) -> bytes:
    """Packs Hebrew + ASCII text into compact 1-byte-per-character format."""
    out = bytearray()
    for ch in text:
        if len(out) >= max_bytes:
            break
        if ch in HEB_TO_BYTE:
            out.append(HEB_TO_BYTE[ch])
        else:
            code = ord(ch)
            if 0x20 <= code <= 0x7E or ch == "\n":
                out.append(code)
            elif ch == "\r":
                continue
            else:
                out.append(ord(" "))
    return bytes(out)


def unpack_text(data: bytes) -> str:
    """Unpacks compact 1-byte-per-character Hebrew/ASCII payload back to Unicode string."""
    chars = []
    for b in data:
        if b in BYTE_TO_HEB:
            chars.append(BYTE_TO_HEB[b])
        elif 0x20 <= b <= 0x7E or b == 0x0A:
            chars.append(chr(b))
        else:
            chars.append("?")
    return "".join(chars)


def crc16_ccitt(data: bytes) -> int:
    """Computes standard CRC-16-CCITT (poly 0x1021, init 0xFFFF)."""
    crc = 0xFFFF
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            if crc & 0x8000:
                crc = ((crc << 1) ^ 0x1021) & 0xFFFF
            else:
                crc = (crc << 1) & 0xFFFF
    return crc


def build_frame(text: str) -> bytes:
    """Builds full binary FSK frame: Preamble + Sync + Length + Payload + CRC16."""
    payload = pack_text(text)
    if not payload:
        payload = b" "
    header_and_payload = bytes([len(payload)]) + payload
    crc = crc16_ccitt(header_and_payload)
    return PREAMBLE_BYTES + SYNC_WORD + header_and_payload + struct.pack(">H", crc)


def encode_to_pcm(text: str, amplitude: float = 0.75) -> List[int]:
    """Modulates text into phase-continuous 8000 Hz 16-bit mono PCM samples."""
    frame = build_frame(text)
    bits: List[int] = []
    for byte in frame:
        for shift in range(7, -1, -1):
            bits.append((byte >> shift) & 1)

    samples: List[int] = []
    # Lead silence (120ms = 960 samples)
    samples.extend([0] * 960)

    phase = 0.0
    two_pi = 2.0 * math.pi
    scale = int(32767 * amplitude)

    for bit in bits:
        freq = FREQ_MARK if bit == 1 else FREQ_SPACE
        phase_inc = two_pi * freq / SAMPLE_RATE
        for _ in range(SAMPLES_PER_BIT):
            samples.append(int(math.sin(phase) * scale))
            phase += phase_inc
            if phase >= two_pi:
                phase -= two_pi

    # Trail silence (120ms)
    samples.extend([0] * 960)
    return samples


def encode_to_wav(text: str, wav_path: str, amplitude: float = 0.75) -> float:
    """Writes modulated FSK audio to an 8000 Hz 16-bit mono WAV file. Returns duration in seconds."""
    samples = encode_to_pcm(text, amplitude=amplitude)
    with wave.open(wav_path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(struct.pack(f"<{len(samples)}h", *samples))
    return len(samples) / float(SAMPLE_RATE)


def _goertzel_power(samples: List[int], start: int, length: int, target_freq: float) -> float:
    """Goertzel single-bin DFT energy (identical to Android FskDemodulator.java)."""
    omega = 2.0 * math.pi * target_freq / SAMPLE_RATE
    coeff = 2.0 * math.cos(omega)
    s_prev = 0.0
    s_prev2 = 0.0
    end = start + length
    for i in range(start, end):
        s = samples[i] + coeff * s_prev - s_prev2
        s_prev2 = s_prev
        s_prev = s
    return s_prev2 * s_prev2 + s_prev * s_prev - coeff * s_prev * s_prev2


def decode_from_pcm(samples: List[int]) -> Optional[str]:
    """
    Demodulates 8000 Hz PCM samples back into Hebrew/ASCII text.
    Scans multiple sub-bit phase offsets (0, 20, 40, ..., 140) to lock onto the 16-bit sync word
    regardless of arbitrary call start latency or jitter, then verifies CRC-16.
    """
    n = len(samples)
    if n < SAMPLES_PER_BIT * 40:
        return None

    sync_target = 0xD391

    # Try 8 phase alignments across one bit period (20-sample step = 2.5ms)
    for phase_offset in range(0, SAMPLES_PER_BIT, 20):
        # Extract bit stream for this alignment
        num_bits = (n - phase_offset) // SAMPLES_PER_BIT
        bits: List[int] = []
        for b in range(num_bits):
            idx = phase_offset + b * SAMPLES_PER_BIT
            # Evaluate inner 120 samples (skipping 20-sample edges for ISI immunity)
            p_mark = _goertzel_power(samples, idx + 20, SAMPLES_PER_BIT - 40, FREQ_MARK)
            p_space = _goertzel_power(samples, idx + 20, SAMPLES_PER_BIT - 40, FREQ_SPACE)
            bits.append(1 if p_mark >= p_space else 0)

        # Slide 16-bit shift register to find SYNC_WORD (0xD391)
        reg = 0
        for i, bit in enumerate(bits):
            reg = ((reg << 1) | bit) & 0xFFFF
            if i >= 15 and reg == sync_target:
                start_bit = i + 1
                if start_bit + 8 > len(bits):
                    continue
                length = 0
                for k in range(8):
                    length = (length << 1) | bits[start_bit + k]
                if length < 1 or length > MAX_PAYLOAD_BYTES:
                    continue
                total_needed_bits = (1 + length + 2) * 8
                if start_bit + total_needed_bits > len(bits):
                    continue

                raw_bytes = bytearray()
                for byte_idx in range(1 + length + 2):
                    val = 0
                    base = start_bit + byte_idx * 8
                    for k in range(8):
                        val = (val << 1) | bits[base + k]
                    raw_bytes.append(val)

                body = bytes(raw_bytes[:-2])
                recv_crc = (raw_bytes[-2] << 8) | raw_bytes[-1]
                if crc16_ccitt(body) == recv_crc:
                    return unpack_text(body[1:])

    return None


def decode_from_wav(wav_path: str) -> Optional[str]:
    """Reads an 8000 Hz 16-bit mono WAV file and decodes the FSK frame."""
    with wave.open(wav_path, "rb") as wf:
        if wf.getframerate() != SAMPLE_RATE or wf.getnchannels() != 1 or wf.getsampwidth() != 2:
            raise ValueError("Expected 8000 Hz, 16-bit mono WAV")
        raw = wf.readframes(wf.getnframes())
    count = len(raw) // 2
    samples = list(struct.unpack(f"<{count}h", raw))
    return decode_from_pcm(samples)
