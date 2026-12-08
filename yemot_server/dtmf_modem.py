"""DTMF Downlink Modem for GeminiQin (Primary GSM-Resilient Text Downlink, Mode '3').

Audio format: 8000 Hz, 16-bit signed PCM mono WAV.
Modulation: 16-symbol ITU-T Q.23 DTMF tones (55ms tone + 35ms silence gap).
  Row frequencies: 697, 770, 852, 941 Hz
  Col frequencies: 1209, 1336, 1477, 1633 Hz
Frame format:
  - Sync header: 4 symbols 'A', 'B', 'C', 'D'
  - Frame bytes: [Length (1B)] + [Compact 1-byte Hebrew Payload] + [CRC-16-CCITT (2B)]
  - Each byte is transmitted as 2 nibbles (high nibble, then low nibble)
    mapped to the 16 DTMF symbols ('0'-'9', 'A'-'D', '*', '#').

Demodulator:
  - 8-frequency Goertzel at 8000 Hz, 25ms window (200 samples), 10ms hop (80 samples)
  - Dual-tone dominance + twist checks + 2-frame debounce state machine

Exact protocol mirror of android-app/app/src/main/java/com/geminiqin/app/DtmfDemodulator.java.
"""

import math
from typing import Dict, List, Optional, Sequence, Tuple

from fsk_modem import (
    SAMPLE_RATE,
    build_frame,
    crc16_ccitt,
    read_wav_file,
    unpack_hebrew_text,
    write_wav_file,
)

ROW_FREQS = (697.0, 770.0, 852.0, 941.0)
COL_FREQS = (1209.0, 1336.0, 1477.0, 1633.0)

DTMF_GRID = (
    ("1", "2", "3", "A"),
    ("4", "5", "6", "B"),
    ("7", "8", "9", "C"),
    ("*", "0", "#", "D"),
)

# 16 nibbles (0x0..0xF) <-> 16 DTMF symbols
NIBBLE_TO_SYMBOL = "0123456789ABCD*#"
SYMBOL_TO_NIBBLE: Dict[str, int] = {ch: idx for idx, ch in enumerate(NIBBLE_TO_SYMBOL)}

SYMBOL_TO_FREQS: Dict[str, Tuple[float, float]] = {}
for _r, _rf in enumerate(ROW_FREQS):
    for _c, _cf in enumerate(COL_FREQS):
        SYMBOL_TO_FREQS[DTMF_GRID[_r][_c]] = (_rf, _cf)

SYNC_SYMBOLS = ("A", "B", "C", "D")

TONE_MS = 55
GAP_MS = 35
RAMP_MS = 3
TONE_SAMPLES = (SAMPLE_RATE * TONE_MS) // 1000  # 440
GAP_SAMPLES = (SAMPLE_RATE * GAP_MS) // 1000    # 280
RAMP_SAMPLES = (SAMPLE_RATE * RAMP_MS) // 1000  # 24
TONE_AMPLITUDE = 0.38 * 32767.0  # sum of 2 sines = 0.76 full scale

# Demodulator Goertzel parameters
WINDOW_SAMPLES = 200  # 25ms at 8kHz
HOP_SAMPLES = 80      # 10ms at 8kHz

# Precomputed Hann window and Goertzel coefficients
_HANN = [
    0.5 * (1.0 - math.cos(2.0 * math.pi * i / (WINDOW_SAMPLES - 1)))
    for i in range(WINDOW_SAMPLES)
]
_ROW_COEFFS = [2.0 * math.cos(2.0 * math.pi * f / SAMPLE_RATE) for f in ROW_FREQS]
_COL_COEFFS = [2.0 * math.cos(2.0 * math.pi * f / SAMPLE_RATE) for f in COL_FREQS]


def _synth_tone(symbol: str) -> List[int]:
    """Synthesize a single 55ms DTMF tone with 3ms fade-in/out."""
    f_row, f_col = SYMBOL_TO_FREQS[symbol]
    w_row = 2.0 * math.pi * f_row / SAMPLE_RATE
    w_col = 2.0 * math.pi * f_col / SAMPLE_RATE
    out = [0] * TONE_SAMPLES
    for i in range(TONE_SAMPLES):
        env = 1.0
        if i < RAMP_SAMPLES:
            env = i / float(RAMP_SAMPLES)
        elif i >= TONE_SAMPLES - RAMP_SAMPLES:
            env = (TONE_SAMPLES - 1 - i) / float(RAMP_SAMPLES)
        val = TONE_AMPLITUDE * env * (math.sin(w_row * i) + math.sin(w_col * i))
        out[i] = max(-32768, min(32767, int(round(val))))
    return out


def encode_to_symbols(text: str) -> List[str]:
    """Encode text into the full DTMF symbol sequence (sync + nibbles)."""
    frame = build_frame(text)
    symbols = list(SYNC_SYMBOLS)
    for byte in frame:
        symbols.append(NIBBLE_TO_SYMBOL[(byte >> 4) & 0x0F])
        symbols.append(NIBBLE_TO_SYMBOL[byte & 0x0F])
    return symbols


def encode_to_samples(text: str) -> List[int]:
    """Encode text into 8kHz 16-bit signed PCM mono DTMF samples."""
    symbols = encode_to_symbols(text)
    samples: List[int] = [0] * int(0.25 * SAMPLE_RATE)  # 250ms leading silence
    gap = [0] * GAP_SAMPLES
    for sym in symbols:
        samples.extend(_synth_tone(sym))
        samples.extend(gap)
    samples.extend([0] * int(0.25 * SAMPLE_RATE))  # 250ms trailing silence
    return samples


def encode_to_wav(text: str, wav_path: str) -> str:
    """Encode text directly to a DTMF WAV file and return its path."""
    samples = encode_to_samples(text)
    write_wav_file(wav_path, samples)
    return wav_path


def _goertzel_windowed(window: Sequence[float], coeff: float) -> float:
    """Compute Goertzel power over a pre-windowed frame."""
    s1 = 0.0
    s2 = 0.0
    for x in window:
        s0 = x + coeff * s1 - s2
        s2 = s1
        s1 = s0
    return s1 * s1 + s2 * s2 - coeff * s1 * s2


def _detect_frame_symbol(samples: Sequence[int], start: int) -> Optional[str]:
    """Detect a single DTMF symbol in a 25ms window using 8-freq Goertzel."""
    window = [samples[start + i] * _HANN[i] for i in range(WINDOW_SAMPLES)]

    # Frame energy check (reject silence/very quiet noise)
    energy = 0.0
    for x in window:
        energy += x * x
    if energy < 1.0e5:
        return None

    row_powers = [_goertzel_windowed(window, c) for c in _ROW_COEFFS]
    col_powers = [_goertzel_windowed(window, c) for c in _COL_COEFFS]

    # Top-2 row frequencies
    r_best = 0
    r_max = row_powers[0]
    r_second = -1.0
    for idx in range(1, 4):
        p = row_powers[idx]
        if p > r_max:
            r_second = r_max
            r_max = p
            r_best = idx
        elif p > r_second:
            r_second = p

    # Top-2 col frequencies
    c_best = 0
    c_max = col_powers[0]
    c_second = -1.0
    for idx in range(1, 4):
        p = col_powers[idx]
        if p > c_max:
            c_second = c_max
            c_max = p
            c_best = idx
        elif p > c_second:
            c_second = p

    # Dominance checks (primary must strongly dominate second-best in group)
    if r_max <= 3.5 * max(r_second, 1.0):
        return None
    if c_max <= 3.5 * max(c_second, 1.0):
        return None

    # Twist check (balance between row and column tones)
    if c_max <= 0.0:
        return None
    twist = r_max / c_max
    if twist < 0.15 or twist > 6.5:
        return None

    # Spectral purity: the two DTMF tones must carry a meaningful share of energy
    # For a 200-sample Hann-windowed pure dual sine, (r_max + c_max) / (energy * N/2) ~ 0.65-0.95
    purity = (r_max + c_max) / (energy * (WINDOW_SAMPLES * 0.5))
    if purity < 0.12:
        return None

    return DTMF_GRID[r_best][c_best]


def demodulate_symbols(samples: Sequence[int]) -> List[str]:
    """Extract debounced DTMF symbol sequence from 8kHz PCM samples."""
    n = len(samples)
    emitted: List[str] = []

    candidate: Optional[str] = None
    candidate_count = 0
    latched: Optional[str] = None
    none_count = 0

    pos = 0
    while pos + WINDOW_SAMPLES <= n:
        sym = _detect_frame_symbol(samples, pos)
        if sym is None:
            none_count += 1
            candidate = None
            candidate_count = 0
            if none_count >= 1:
                latched = None
        else:
            none_count = 0
            if sym == candidate:
                candidate_count += 1
            else:
                candidate = sym
                candidate_count = 1

            # 2-frame debounce
            if candidate_count >= 2 and sym != latched:
                emitted.append(sym)
                latched = sym
        pos += HOP_SAMPLES

    return emitted


def decode_from_symbols(symbols: Sequence[str]) -> Optional[str]:
    """Locate A B C D sync header, verify CRC-16-CCITT, and unpack Hebrew text."""
    n = len(symbols)
    if n < 4 + 2 + 4:
        return None

    for i in range(n - 9):
        if (
            symbols[i] == "A"
            and symbols[i + 1] == "B"
            and symbols[i + 2] == "C"
            and symbols[i + 3] == "D"
        ):
            pos = i + 4
            hi_len = SYMBOL_TO_NIBBLE.get(symbols[pos])
            lo_len = SYMBOL_TO_NIBBLE.get(symbols[pos + 1])
            if hi_len is None or lo_len is None:
                continue
            length = (hi_len << 4) | lo_len
            pos += 2

            needed = (length + 2) * 2
            if pos + needed > n:
                continue

            payload = bytearray(length)
            valid = True
            for b_idx in range(length):
                hi = SYMBOL_TO_NIBBLE.get(symbols[pos])
                lo = SYMBOL_TO_NIBBLE.get(symbols[pos + 1])
                if hi is None or lo is None:
                    valid = False
                    break
                payload[b_idx] = (hi << 4) | lo
                pos += 2
            if not valid:
                continue

            crc_bytes = bytearray(2)
            for c_idx in range(2):
                hi = SYMBOL_TO_NIBBLE.get(symbols[pos])
                lo = SYMBOL_TO_NIBBLE.get(symbols[pos + 1])
                if hi is None or lo is None:
                    valid = False
                    break
                crc_bytes[c_idx] = (hi << 4) | lo
                pos += 2
            if not valid:
                continue

            rx_crc = (crc_bytes[0] << 8) | crc_bytes[1]
            body = bytes([length]) + bytes(payload)
            if crc16_ccitt(body) == rx_crc:
                return unpack_hebrew_text(bytes(payload))
    return None


def decode_from_samples(samples: Sequence[int]) -> Optional[str]:
    """Demodulate and decode DTMF downlink text from 8kHz PCM samples."""
    symbols = demodulate_symbols(samples)
    return decode_from_symbols(symbols)


def decode_from_wav(wav_path: str) -> Optional[str]:
    """Demodulate and decode DTMF downlink text from an 8kHz mono WAV file."""
    return decode_from_samples(read_wav_file(wav_path))
