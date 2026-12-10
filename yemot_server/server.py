"""Zero-dependency Yemot HaMashiach Webhook Server for GeminiQin.

Pure Python 3 standard library (no pip install needed). Ready for Render.com.

Endpoints:
  GET /health               -> 200 OK ("OK")
  GET /audio/<filename>.wav -> 8kHz 16-bit mono WAV file (audio/wav)
  GET /yemot                -> Yemot HaMashiach API extension handler
"""

import json
import os
import re
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Deque, Dict, List, Optional

# Ensure sibling modules are importable regardless of CWD
_THIS_DIR = os.path.dirname(os.path.abspath(__file__))
if _THIS_DIR not in sys.path:
    sys.path.insert(0, _THIS_DIR)

import dtmf_codec
import dtmf_modem
import fsk_modem

PORT = int(os.environ.get("PORT", "8080"))
GEMINI_API_KEY = os.environ.get("GEMINI_API_KEY", "").strip()
GEMINI_MODEL = os.environ.get("GEMINI_MODEL", "gemini-4-hydrogen").strip()
PUBLIC_BASE_URL = (
    os.environ.get("PUBLIC_BASE_URL")
    or os.environ.get("RENDER_EXTERNAL_URL")
    or ""
).rstrip("/")

AUDIO_DIR = os.environ.get(
    "AUDIO_DIR", os.path.join(tempfile.gettempdir(), "geminiqin_audio")
)
os.makedirs(AUDIO_DIR, exist_ok=True)

AUDIO_TTL_SECONDS = 3600  # Delete generated WAV files older than 1 hour
MAX_HISTORY_TURNS = 10    # Per-phone conversation turns (user + model pairs)

_HISTORY_LOCK = threading.Lock()
_PHONE_HISTORIES: Dict[str, Deque[Dict[str, object]]] = {}

_SAFE_FILENAME_RE = re.compile(r"^[a-zA-Z0-9_\-]+\.wav$")

_SYSTEM_PROMPT_TEXT = (
    "אתה Gemini, עוזר אישי חכם הפועל על טלפון מקשים Xiaomi Qin 1s+ דרך שיחת טלפון. "
    "ענה תמיד בעברית ברורה, ישירה ותמציתית. "
    "במצב טקסט הגבל את התשובה לעד 180 תווים ללא אימוג'ים וללא עיצוב מארקדאון (כוכביות או סולמיות)."
)

_SYSTEM_PROMPT_VOICE = (
    "אתה Gemini, עוזר אישי חכם הפועל על טלפון מקשים דרך שיחת טלפון קולית. "
    "ענה תמיד בעברית טבעית, ברורה וקצרה שמתאימה להקראה קולית, ללא אימוג'ים וללא סימני עיצוב."
)


def cleanup_old_audio() -> None:
    """Remove stale generated WAV files to keep disk usage minimal."""
    now = time.time()
    try:
        for fname in os.listdir(AUDIO_DIR):
            if not fname.endswith(".wav"):
                continue
            fpath = os.path.join(AUDIO_DIR, fname)
            try:
                if now - os.path.getmtime(fpath) > AUDIO_TTL_SECONDS:
                    os.remove(fpath)
            except OSError:
                pass
    except OSError:
        pass


def sanitize_for_yemot_tts(text: str) -> str:
    """Sanitize Hebrew text for Yemot id_list_message=t-<text>."""
    # Yemot splits id_list_message parameters on '.', '-', '&', '='
    cleaned = text.replace("\n", " ").replace("\r", " ")
    cleaned = re.sub(r"[&=.#\-\*\[\]{}|\\/<>~`^_\"']", " ", cleaned)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    if not cleaned:
        return "לא התקבלה תשובה"
    return cleaned[:400]


def _get_history(phone_key: str) -> List[Dict[str, object]]:
    with _HISTORY_LOCK:
        hist = _PHONE_HISTORIES.get(phone_key)
        return list(hist) if hist else []


def _append_history(phone_key: str, user_text: str, model_text: str) -> None:
    with _HISTORY_LOCK:
        if phone_key not in _PHONE_HISTORIES:
            _PHONE_HISTORIES[phone_key] = deque(maxlen=MAX_HISTORY_TURNS * 2)
        hist = _PHONE_HISTORIES[phone_key]
        hist.append({"role": "user", "parts": [{"text": user_text}]})
        hist.append({"role": "model", "parts": [{"text": model_text}]})


def call_gemini(prompt: str, phone_key: str, mode: str) -> str:
    """Call Gemini REST API with per-phone history, or demo echo if key unset."""
    api_key = os.environ.get("GEMINI_API_KEY", GEMINI_API_KEY).strip()
    if not prompt.strip():
        prompt = "שלום, תן לי ברכה קצרה בעברית"

    if not api_key:
        # Demo fallback when GEMINI_API_KEY is not configured
        reply = f"שלום מ-Gemini! קיבלתי: {prompt}"
        _append_history(phone_key, prompt, reply)
        return reply

    system_instruction = (
        _SYSTEM_PROMPT_VOICE if mode == dtmf_codec.MODE_VOICE else _SYSTEM_PROMPT_TEXT
    )
    contents = _get_history(phone_key)
    contents.append({"role": "user", "parts": [{"text": prompt}]})

    payload = {
        "system_instruction": {"parts": [{"text": system_instruction}]},
        "contents": contents,
        "generationConfig": {
            "temperature": 0.7,
            "maxOutputTokens": 200 if mode == dtmf_codec.MODE_VOICE else 120,
        },
    }

    url = (
        f"https://generativelanguage.googleapis.com/v1beta/models/"
        f"{GEMINI_MODEL}:generateContent?key={urllib.parse.quote(api_key)}"
    )
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )

    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            body = json.loads(resp.read().decode("utf-8"))
        candidates = body.get("candidates") or []
        if candidates:
            parts = candidates[0].get("content", {}).get("parts") or []
            reply = "".join(p.get("text", "") for p in parts).strip()
            if reply:
                # Strip markdown formatting that could waste modem bandwidth
                reply = re.sub(r"[*_`#]", "", reply).strip()
                _append_history(phone_key, prompt, reply)
                return reply
        return "מצטער, לא הצלחתי להפיק תשובה כרגע."
    except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError, ValueError) as exc:
        sys.stderr.write(f"[GeminiQin] Gemini API error: {exc}\n")
        return "שגיאה בחיבור לשרת Gemini. נסה שוב בעוד רגע."


class YemotRequestHandler(BaseHTTPRequestHandler):
    """HTTP handler for /health, /audio/<file>.wav, and /yemot."""

    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args) -> None:
        sys.stdout.write(f"[GeminiQin] {self.address_string()} - {fmt % args}\n")
        sys.stdout.flush()

    def _send_text(self, status: int, text: str, content_type: str = "text/plain; charset=utf-8") -> None:
        data = text.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def _get_public_base_url(self) -> str:
        env_base = (
            os.environ.get("PUBLIC_BASE_URL")
            or os.environ.get("RENDER_EXTERNAL_URL")
            or PUBLIC_BASE_URL
        ).rstrip("/")
        if env_base:
            return env_base
        host = self.headers.get("Host") or f"127.0.0.1:{PORT}"
        proto = self.headers.get("X-Forwarded-Proto", "http")
        return f"{proto}://{host}"

    def _handle_audio(self, filename: str) -> None:
        if not _SAFE_FILENAME_RE.match(filename):
            self._send_text(400, "Invalid audio filename")
            return
        fpath = os.path.join(AUDIO_DIR, filename)
        if not os.path.isfile(fpath):
            self._send_text(404, "Audio file not found")
            return
        with open(fpath, "rb") as fh:
            data = fh.read()
        self.send_response(200)
        self.send_header("Content-Type", "audio/wav")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        self.wfile.write(data)

    def _handle_yemot(self, params: Dict[str, List[str]]) -> None:
        dtmf_msg = (params.get("dtmf_msg") or [""])[0].strip()
        api_phone = (params.get("ApiPhone") or ["anonymous"])[0].strip() or "anonymous"

        # Step 1: No dtmf_msg yet -> instruct Yemot to collect DTMF payload
        if not dtmf_msg:
            self._send_text(200, "read=t- =dtmf_msg,no,240,5,15,No,no,no,,")
            return

        # Step 2: Decode DTMF payload
        try:
            mode, prompt = dtmf_codec.decode(dtmf_msg)
        except ValueError as exc:
            sys.stderr.write(f"[GeminiQin] Invalid dtmf_msg={dtmf_msg!r}: {exc}\n")
            self._send_text(
                200,
                "id_list_message=t-שגיאה בקליטת ההודעה נסה לשלוח שוב&hangup=yes",
            )
            return

        # Step 3: Query Gemini (or demo fallback)
        reply = call_gemini(prompt, api_phone, mode)
        cleanup_old_audio()

        # Step 4: Return response according to requested reply mode
        if mode == dtmf_codec.MODE_VOICE:
            tts_text = sanitize_for_yemot_tts(reply)
            self._send_text(200, f"id_list_message=t-{tts_text}&hangup=yes")
            return

        filename = f"{mode}_{uuid.uuid4().hex[:12]}.wav"
        wav_path = os.path.join(AUDIO_DIR, filename)
        if mode == dtmf_codec.MODE_FSK:
            fsk_modem.encode_to_wav(reply, wav_path)
        else:
            # Default: Mode '3' (DTMF_TEXT)
            dtmf_modem.encode_to_wav(reply, wav_path)

        base_url = self._get_public_base_url()
        audio_url = f"{base_url}/audio/{filename}"
        self._send_text(200, f"id_list_message=f-{audio_url}&hangup=yes")

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path

        if path == "/health" or path == "/":
            self._send_text(200, "OK")
            return

        if path.startswith("/audio/"):
            filename = path[len("/audio/") :]
            self._handle_audio(filename)
            return

        if path == "/yemot":
            params = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
            self._handle_yemot(params)
            return

        self._send_text(404, "Not Found")

    def do_POST(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/yemot":
            length = int(self.headers.get("Content-Length", "0") or "0")
            body = self.rfile.read(length).decode("utf-8", errors="ignore") if length > 0 else ""
            params = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
            body_params = urllib.parse.parse_qs(body, keep_blank_values=True)
            params.update(body_params)
            self._handle_yemot(params)
            return
        self._send_text(404, "Not Found")


def create_server(host: str = "0.0.0.0", port: int = PORT) -> ThreadingHTTPServer:
    """Create and return the ThreadingHTTPServer instance."""
    return ThreadingHTTPServer((host, port), YemotRequestHandler)


def main() -> None:
    server = create_server("0.0.0.0", PORT)
    print(f"[GeminiQin] Yemot webhook server listening on http://0.0.0.0:{PORT}")
    print(f"[GeminiQin] Gemini API key configured: {'yes' if bool(GEMINI_API_KEY) else 'no (demo echo mode)'}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n[GeminiQin] Shutting down...")
        server.server_close()


if __name__ == "__main__":
    main()
