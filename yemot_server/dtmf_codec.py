"""
dtmf_codec.py - Bidirectional Hebrew/English/Digit <-> DTMF Codec
Exact protocol mirror of Android DtmfCodec.java for Xiaomi Qin <-> Yemot HaMashiach.

Encoding format:
  Each character maps to a 2-digit DTMF code (01..99).
  Full frame: <MODE_DIGIT><PAYLOAD_DIGITS><2-DIGIT_CHECKSUM>
  Where MODE_DIGIT is:
    '1' = Voice reply (Yemot TTS recorded as voice bubble on Qin)
    '2' = FSK Text reply (Audio-modem WAV decoded back to Hebrew text on Qin)
  Checksum = (sum of all 2-digit code values) % 100, formatted as 2 digits.
"""

from typing import Tuple

# 2-digit DTMF table (01..99)
CHAR_TO_CODE = {
    # Hebrew letters (01..27)
    "א": "01", "ב": "02", "ג": "03", "ד": "04", "ה": "05",
    "ו": "06", "ז": "07", "ח": "08", "ט": "09", "י": "10",
    "כ": "11", "ך": "12", "ל": "13", "מ": "14", "ם": "15",
    "נ": "16", "ן": "17", "ס": "18", "ע": "19", "פ": "20",
    "ף": "21", "צ": "22", "ץ": "23", "ק": "24", "ר": "25",
    "ש": "26", "ת": "27",
    # Space & common punctuation (28..39)
    " ": "28", ".": "29", ",": "30", "?": "31", "!": "32",
    "-": "33", ":": "34", "'": "35", '"': "36", "(": "37",
    ")": "38", "/": "39",
    # Digits 0-9 (40..49)
    "0": "40", "1": "41", "2": "42", "3": "43", "4": "44",
    "5": "45", "6": "46", "7": "47", "8": "48", "9": "49",
    # Lowercase English a-z (50..75)
    "a": "50", "b": "51", "c": "52", "d": "53", "e": "54",
    "f": "55", "g": "56", "h": "57", "i": "58", "j": "59",
    "k": "60", "l": "61", "m": "62", "n": "63", "o": "64",
    "p": "65", "q": "66", "r": "67", "s": "68", "t": "69",
    "u": "70", "v": "71", "w": "72", "x": "73", "y": "74",
    "z": "75",
    # Extra symbols (76..82)
    "+": "76", "=": "77", "%": "78", "@": "79", "\n": "80",
    "_": "81", "$": "82",
}

CODE_TO_CHAR = {v: k for k, v in CHAR_TO_CODE.items()}

MODE_VOICE = "1"
MODE_FSK = "2"


def encode(text: str, mode: str = MODE_FSK) -> str:
    """Encodes a Hebrew/English string into a DTMF digit string with mode prefix and checksum."""
    if mode not in (MODE_VOICE, MODE_FSK):
        raise ValueError(f"Unsupported mode: {mode}")

    normalized = text.strip().lower()
    codes = []
    checksum = int(mode)
    for ch in normalized:
        code = CHAR_TO_CODE.get(ch)
        if code is None:
            # Replace unsupported chars with space to keep frame valid
            code = CHAR_TO_CODE[" "]
        codes.append(code)
        checksum = (checksum + int(code)) % 100

    return f"{mode}{''.join(codes)}{checksum:02d}"


def decode(dtmf_digits: str) -> Tuple[str, str]:
    """
    Decodes a DTMF string back to (mode, text).
    Strips any leading/trailing '*' or '#' or whitespace.
    Raises ValueError if frame length or checksum is invalid.
    """
    cleaned = "".join(ch for ch in dtmf_digits if ch.isdigit())
    if len(cleaned) < 5 or (len(cleaned) - 3) % 2 != 0:
        raise ValueError(f"Invalid DTMF payload length: {len(cleaned)}")

    mode = cleaned[0]
    if mode not in (MODE_VOICE, MODE_FSK):
        raise ValueError(f"Invalid mode digit: {mode}")

    payload = cleaned[1:-2]
    expected_checksum = int(cleaned[-2:])

    calc_checksum = int(mode)
    chars = []
    for i in range(0, len(payload), 2):
        code = payload[i : i + 2]
        calc_checksum = (calc_checksum + int(code)) % 100
        chars.append(CODE_TO_CHAR.get(code, "?"))

    if calc_checksum != expected_checksum:
        raise ValueError(
            f"DTMF checksum mismatch: expected {expected_checksum:02d}, got {calc_checksum:02d}"
        )

    return mode, "".join(chars)
