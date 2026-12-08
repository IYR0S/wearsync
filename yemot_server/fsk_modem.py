"""BFSK Downlink Modem for GeminiQin (Backup Text Downlink, Mode '2').

Audio format: 8000 Hz, 16-bit signed PCM mono WAV.
Modulation: Continuous-phase BFSK at 50 baud (160 samples/bit):
  - Mark ('1'): 1200 Hz
  - Space ('0'): 2200 Hz
Frame format (MSB-first):
  - Preamble: 24 alternating bits (0xAA, 0xAA, 0xAA)
  - Sync word: 16-bit 0xD391
  - Length: 1 byte (0..255)
  - Payload: compact 1-byte Hebrew (0x80..0x9A) + ASCII (0x0A, 0x20..0x7E)
  - CRC-16-CCITT (False): 2 bytes (big-endian), computed over [Length] + Payload

Exact protocol mirror of android-app/app/src/main/java/com/geminiqin/app/FskDemodulator.java.
"""

import math
import struct
import wave
from typing import List, Optional, Sequence

SAMPLE_RATE = 8000
BAUD_RATE = 50
SAMPLES_PER_BIT = SAMPLE_RATE // BAUD_RATE  # 160
FREQ_MARK = 1200.0   # bit 1
FREQ_SPACE = 2200.0  # bit 0
SYNC_WORD = 0xD391
AMPLITUDE = 0.75 * 32767.0
NUM_PHASES = 8

_HEBREW_BASE = 0x05D0
_HEBREW_END = 0x05EA
_HEBREW_BYTE_BASE = 0x80

_CHAR_REPLACEMENTS = {
    "\u05f3": "'",
    "\u05f4": '"',
    "\u2018": "'",
    "\u2019": "'",
    "\u201c": '"',
    "\u201d": '"',
    "\u2013": "-",
    "\u2014": "-",
    "\r": "",
    "\t": " ",
}


def crc16_ccitt(data: bytes) -> int:
    """Compute CRC-16-CCITT (False): poly 0x1021, init 0xFFFF."""
    crc = 0xFFFF
    for byte in data:
        crc ^= (byte & 0xFF) << 8
        for _ in range(8):
            if crc & 0x8000:
                crc = ((crc << 1) ^ 0x1021) & 0xFFFF
            else:
                crc = (crc << 1) & 0xFFFF
    return crc


def pack_hebrew_text(text: str, max_bytes: int = 255) -> bytes:
    """Pack Hebrew + ASCII text into compact 1-byte representation."""
    out = bytearray()
    for ch in text:
        if len(out) >= max_bytes:
            break
        if ch in _CHAR_REPLACEMENTS:
            rep = _CHAR_REPLACEMENTS[ch]
            if not rep:
                continue
            ch = rep
        code = ord(ch)
        if _HEBREW_BASE <= code <= _HEBREW_END:
            out.append(_HEBREW_BYTE_BASE + (code - _HEBREW_BASE))
        elif code == 0x0A or 0x20 <= code <= 0x7E:
            out.append(code)
    return bytes(out)


def unpack_hebrew_text(data: bytes) -> str:
    """Unpack compact 1-byte Hebrew + ASCII representation back to str."""
    chars = []
    for b in data:
        if _HEBREW_BYTE_BASE <= b <= _HEBREW_BYTE_BASE + (_HEBREW_END - _HEBREW_BASE):
            chars.append(chr(_HEBREW_BASE + (b - _HEBREW_BYTE_BASE)))
        elif b == 0x0A or 0x20 <= b <= 0x7E:
            chars.append(chr(b))
    return "".join(chars)


def build_frame(text: str) -> bytes:
    """Build [Length][Payload][CRC16_HI][CRC16_LO] frame."""
    payload = pack_hebrew_text(text, max_bytes=255)
    body = bytes([len(payload)]) + payload
    crc = crc16_ccitt(body)
    return body + bytes([(crc >> 8) & 0xFF, crc & 0xFF])


def encode_to_samples(text: str) -> List[int]:
    """Encode text into 8kHz 16-bit signed PCM mono BFSK samples."""
    frame = build_frame(text)
    bits: List[int] = []

    # 24-bit alternating preamble (0xAA, 0xAA, 0xAA)
    for _ in range(3):
        for i in range(7, -1, -1):
            bits.append((0xAA >> i) & 1)

    # 16-bit sync word 0xD391
    for i in range(15, -1, -1):
        bits.append((SYNC_WORD >> i) & 1)

    # Frame bytes MSB-first
    for byte in frame:
        for i in range(7, -1, -1):
            bits.append((byte >> i) & 1)

    # 4 trailing mark bits
    bits.extend([1, 1, 1, 1])

    samples: List[int] = []
    # Leading 200ms silence
    samples.extend([0] * int(0.2 * SAMPLE_RATE))

    phase = 0.0
    two_pi_over_sr = 2.0 * math.pi / SAMPLE_RATE
    for bit in bits:
        freq = FREQ_MARK if bit == 1 else FREQ_SPACE
        delta = two_pi_over_sr * freq
        for _ in range(SAMPLES_PER_BIT):
            val = int(round(AMPLITUDE * math.sin(phase)))
            samples.append(max(-32768, min(32767, val)))
            phase += delta
            if phase >= 2.0 * math.pi:
                phase -= 2.0 * math.pi

    # Trailing 200ms silence
    samples.extend([0] * int(0.2 * SAMPLE_RATE))
    return samples


def write_wav_file(path: str, samples: Sequence[int], sample_rate: int = SAMPLE_RATE) -> None:
    """Write 16-bit signed mono PCM samples to a WAV file."""
    with wave.open(path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        wf.writeframes(struct.pack(f"<{len(samples)}h", *samples))


def read_wav_file(path: str) -> List[int]:
    """Read 16-bit signed mono PCM samples from a WAV file."""
    with wave.open(path, "rb") as wf:
        n_frames = wf.getnframes()
        raw = wf.readframes(n_frames)
        return list(struct.unpack(f"<{n_frames}h", raw))


def encode_to_wav(text: str, wav_path: str) -> str:
    """Encode text directly to a WAV file and return its path."""
    samples = encode_to_samples(text)
    write_wav_file(wav_path, samples)
    return wav_path


def _goertzel_power(samples: Sequence[int], start: int, length: int, coeff: float) -> float:
    """Compute Goertzel magnitude squared for one target frequency."""
    s1 = 0.0
    s2 = 0.0
    end = start + length
    for i in range(start, end):
        s0 = samples[i] + coeff * s1 - s2
        s2 = s1
        s1 = s0
    return s1 * s1 + s2 * s2 - coeff * s1 * s2


def _decode_bits(bits: List[int]) -> Optional[str]:
    """Scan a bit stream for 0xD391 sync word and validate CRC-16-CCITT."""
    n = len(bits)
    if n < 16 + 8 + 16:
        return None

    shift = 0
    for i in range(n):
        shift = ((shift << 1) | bits[i]) & 0xFFFF
        if i >= 15 and shift == SYNC_WORD:
            pos = i + 1
            if pos + 8 + 16 > n:
                continue
            # Read length byte
            length = 0
            for _ in range(8):
                length = (length << 1) | bits[pos]
                pos += 1
            total_needed = (length + 2) * 8
            if pos + total_needed > n:
                continue
            payload = bytearray(length)
            for b_idx in range(length):
                val = 0
                for _ in range(8):
                    val = (val << 1) | bits[pos]
                    pos += 1
                payload[b_idx] = val
            rx_crc = 0
            for _ in range(16):
                rx_crc = (rx_crc << 1) | bits[pos]
                pos += 1
            body = bytes([length]) + bytes(payload)
            if crc16_ccitt(body) == rx_crc:
                return unpack_hebrew_text(bytes(payload))
    return None


def decode_from_samples(samples: Sequence[int]) -> Optional[str]:
    """Demodulate BFSK samples across 8 sub-bit phase alignments."""
    n = len(samples)
    if n < SAMPLES_PER_BIT * 40:
        return None

    coeff_mark = 2.0 * math.cos(2.0 * math.pi * FREQ_MARK / SAMPLE_RATE)
    coeff_space = 2.0 * math.cos(2.0 * math.pi * FREQ_SPACE / SAMPLE_RATE)
    phase_step = SAMPLES_PER_BIT // NUM_PHASES  # 20 samples

    for phase in range(NUM_PHASES):
        offset = phase * phase_step
        bits: List[int] = []
        pos = offset
        while pos + SAMPLES_PER_BIT <= n:
            p_mark = _goertzel_power(samples, pos, SAMPLES_PER_BIT, coeff_mark)
            p_space = _goertzel_power(samples, pos, SAMPLES_PER_BIT, coeff_space)
            bits.append(1 if p_mark >= p_space else 0)
            pos += SAMPLES_PER_BIT

        decoded = _decode_bits(bits)
        if decoded is not None:
            return decoded
    return None


def decode_from_wav(wav_path: str) -> Optional[str]:
    """Demodulate BFSK text from an 8kHz 16-bit mono WAV file."""
    return decode_from_samples(read_wav_file(wav_path))
