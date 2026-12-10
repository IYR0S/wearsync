"""DTMF Uplink Codec for GeminiQin.

Encodes Hebrew, digits, lowercase English, and punctuation into 2-digit DTMF
codes (01..82), prefixed with a 1-digit reply mode ('1'=Voice, '2'=FSK,
'3'=DTMF Text) and suffixed with a 2-digit checksum (sum of digits % 100).

Exact protocol mirror of android-app/app/src/main/java/com/geminiqin/app/DtmfCodec.java.
"""

from typing import Tuple

MODE_VOICE = "1"
MODE_FSK = "2"
MODE_DTMF_TEXT = "3"
MODE_DTMF_MEDIUM = "4"
MODE_DTMF_HIGH = "5"
MODE_DTMF_RESET = "6"
MODE_P2P_SEND = "7"
MODE_P2P_FETCH = "8"

SYNC_PREFIX = "0099"

VALID_MODES = (
    MODE_VOICE,
    MODE_FSK,
    MODE_DTMF_TEXT,
    MODE_DTMF_MEDIUM,
    MODE_DTMF_HIGH,
    MODE_DTMF_RESET,
    MODE_P2P_SEND,
    MODE_P2P_FETCH,
)

# 27 Hebrew letters in Unicode order U+05D0..U+05EA (includes finals ךםןףץ)
_HEBREW_CHARS = "".join(chr(c) for c in range(0x05D0, 0x05EB))
_DIGITS = "0123456789"
_ENGLISH = "abcdefghijklmnopqrstuvwxyz"
_PUNCT = ".,?!:;-'\"()/+=@%\n_|"

# Index 0 -> code "01", ..., index 82 -> code "83"
CHARSET = _HEBREW_CHARS + " " + _DIGITS + _ENGLISH + _PUNCT
assert len(CHARSET) == 83, f"Expected 83 charset entries, got {len(CHARSET)}"

_CHAR_TO_CODE = {ch: f"{idx + 1:02d}" for idx, ch in enumerate(CHARSET)}
_CODE_TO_CHAR = {f"{idx + 1:02d}": ch for idx, ch in enumerate(CHARSET)}

# Normalize common typography variants to supported ASCII punctuation
_NORMALIZE_MAP = {
    "\u05f3": "'",   # Hebrew geresh
    "\u05f4": '"',   # Hebrew gershayim
    "\u2018": "'",
    "\u2019": "'",
    "\u201c": '"',
    "\u201d": '"',
    "\u2013": "-",
    "\u2014": "-",
    "\r": "",
    "\t": " ",
}


def normalize_text(text: str) -> str:
    """Normalize input text for DTMF encoding (lowercase English, clean quotes)."""
    out = []
    for ch in text:
        if ch in _NORMALIZE_MAP:
            mapped = _NORMALIZE_MAP[ch]
            if mapped:
                out.append(mapped)
        elif "A" <= ch <= "Z":
            out.append(ch.lower())
        elif ch in _CHAR_TO_CODE:
            out.append(ch)
        # Unsupported characters (niqqud, emojis, etc.) are silently dropped
    return "".join(out)


def compute_checksum(digits: str) -> str:
    """Compute 2-digit checksum: sum of all digit values modulo 100."""
    total = sum(ord(ch) - ord("0") for ch in digits)
    return f"{total % 100:02d}"


def encode(text: str, mode: str = MODE_DTMF_TEXT) -> str:
    """Encode a message and mode into a DTMF digit payload with checksum."""
    if mode not in VALID_MODES:
        raise ValueError(f"Invalid mode {mode!r}; expected one of {VALID_MODES}")
    cleaned = normalize_text(text)
    body = "".join(_CHAR_TO_CODE[ch] for ch in cleaned)
    raw = mode + body
    return raw + compute_checksum(raw)


def encode_framed(text: str, mode: str = MODE_DTMF_TEXT) -> str:
    """Encode with self-synchronizing 0099 prefix (tolerant of stray leading IVR digits)."""
    return SYNC_PREFIX + encode(text, mode)


def _decode_strict(cleaned: str) -> Tuple[str, str]:
    if len(cleaned) < 3:
        raise ValueError(f"Payload too short: {len(cleaned)}")
    if not cleaned.isdigit():
        raise ValueError("Payload contains non-digit characters")
    if (len(cleaned) - 3) % 2 != 0:
        raise ValueError(f"Invalid payload length {len(cleaned)} (expected odd >= 3)")

    raw = cleaned[:-2]
    expected_cs = cleaned[-2:]
    actual_cs = compute_checksum(raw)
    if actual_cs != expected_cs:
        raise ValueError(
            f"Checksum mismatch: expected {expected_cs}, computed {actual_cs}"
        )

    mode = raw[0]
    if mode not in VALID_MODES:
        raise ValueError(f"Unknown mode digit: {mode!r}")

    body = raw[1:]
    chars = []
    for i in range(0, len(body), 2):
        code = body[i : i + 2]
        if code not in _CODE_TO_CHAR:
            raise ValueError(f"Invalid 2-digit character code: {code!r}")
        chars.append(_CODE_TO_CHAR[code])

    return mode, "".join(chars)


def decode(payload: str) -> Tuple[str, str]:
    """Decode and validate a DTMF digit payload into (mode, text).

    Supports both direct payloads and self-synchronizing '0099' framed payloads
    (ignoring any stray leading IVR navigation digits before '0099').
    Raises ValueError on malformed payload or checksum mismatch.
    """
    if not payload:
        raise ValueError("Empty DTMF payload")

    cleaned = payload.strip().rstrip("#")
    # First try locating a 0099 sync prefix if present (scans from rightmost to leftmost)
    search_end = len(cleaned)
    while True:
        idx = cleaned.rfind(SYNC_PREFIX, 0, search_end)
        if idx < 0:
            break
        candidate = cleaned[idx + len(SYNC_PREFIX) :]
        try:
            return _decode_strict(candidate)
        except ValueError:
            search_end = idx

    return _decode_strict(cleaned)


def build_dial_string(
    phone: str,
    extension_path: str,
    initial_pauses: int,
    text: str,
    mode: str = MODE_DTMF_TEXT,
) -> str:
    """Build full dial string: <phone><pauses><ext>,,<payload>#."""
    payload = encode(text, mode)
    pauses = "," * max(0, initial_pauses)
    ext = extension_path.strip()
    if ext:
        return f"{phone}{pauses}{ext},,{payload}#"
    return f"{phone}{pauses}{payload}#"
