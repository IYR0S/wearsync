"""
server.py - Yemot HaMashiach API Webhook Server for GeminiQin
Zero external dependencies (pure Python 3 stdlib).

How Yemot HaMashiach connects:
  In your Yemot extension (ext.ini):
    type=api
    api_link=https://YOUR_PUBLIC_HOST/yemot

Flow:
  1. Qin dials your Yemot number and automatically sends DTMF payload ending with '#'.
  2. First hit (no 'dtmf_msg' param yet):
       Returns: read=t- =dtmf_msg,no,240,1,12,No,no,no,,
       (Silent DTMF capture up to 240 digits, terminated by '#')
  3. Second hit (with 'dtmf_msg' from Yemot):
       - Decodes DTMF -> (mode, hebrew_prompt)
       - Sends prompt to Gemini API (keeping short per-phone conversation memory)
       - Mode '1' (VOICE): returns id_list_message=t-<reply> (Yemot speaks it; Qin records voice bubble)
       - Mode '2' (FSK):   encodes reply to 8kHz WAV via fsk_modem.py, serves it at /audio/<id>.wav
                           (or uploads to Yemot via UploadFile API if YEMOT_TOKEN is set),
                           and returns id_list_message=f-... so Qin decodes exact Hebrew text offline!
"""

import json
import os
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Dict, List

from dtmf_codec import MODE_FSK, MODE_VOICE, decode as decode_dtmf
from fsk_modem import MAX_PAYLOAD_BYTES, encode_to_wav

PORT = int(os.environ.get("PORT", "8080"))
GEMINI_API_KEY = os.environ.get("GEMINI_API_KEY", "")
GEMINI_MODEL = os.environ.get("GEMINI_MODEL", "gemini-2.5-flash")
PUBLIC_BASE_URL = os.environ.get("PUBLIC_BASE_URL", f"http://localhost:{PORT}").rstrip("/")
AUDIO_DIR = os.environ.get("AUDIO_DIR", os.path.join(os.path.dirname(__file__), "generated_audio"))
os.makedirs(AUDIO_DIR, exist_ok=True)

# In-memory short conversation history per caller phone number
SESSIONS: Dict[str, List[Dict[str, str]]] = {}
MAX_HISTORY_TURNS = 6


def call_gemini(phone: str, user_prompt: str, fsk_mode: bool) -> str:
    """Calls Gemini REST API directly using stdlib urllib. Falls back to echo if key is unset."""
    history = SESSIONS.setdefault(phone, [])
    history.append({"role": "user", "text": user_prompt})
    if len(history) > MAX_HISTORY_TURNS * 2:
        history[:] = history[-MAX_HISTORY_TURNS * 2 :]

    if not GEMINI_API_KEY:
        reply = f"מצב דמו ללא מפתח API. קיבלתי: {user_prompt}"
        history.append({"role": "model", "text": reply})
        return reply[:180] if fsk_mode else reply

    system_instruction = (
        "אתה ג'מיני בטלפון מקשים קטן (Xiaomi Qin). ענה בעברית ברורה, ישירה ותמציתית בלי סימני Markdown או אימוג'ים. "
        + (
            "הגבל את התשובה לעד 180 תווים כדי שתעבור מהר במודם אודיו."
            if fsk_mode
            else "ענה ב-2 עד 4 משפטים ברורים המתאימים להקראה קולית."
        )
    )

    contents = [
        {"role": msg["role"], "parts": [{"text": msg["text"]}]}
        for msg in history
    ]
    payload = {
        "system_instruction": {"parts": [{"text": system_instruction}]},
        "contents": contents,
        "generationConfig": {
            "temperature": 0.4,
            "maxOutputTokens": 120 if fsk_mode else 260,
        },
    }

    url = (
        f"https://generativelanguage.googleapis.com/v1beta/models/"
        f"{GEMINI_MODEL}:generateContent?key={urllib.parse.quote(GEMINI_API_KEY)}"
    )
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            text = (
                data["candidates"][0]["content"]["parts"][0]["text"]
                .replace("*", "")
                .replace("#", "")
                .strip()
            )
    except Exception as exc:
        text = f"שגיאת תקשורת מול השרת: {str(exc)[:60]}"

    if fsk_mode and len(text) > MAX_PAYLOAD_BYTES:
        text = text[: MAX_PAYLOAD_BYTES - 3] + "..."

    history.append({"role": "model", "text": text})
    return text


def sanitize_for_yemot_tts(text: str) -> str:
    """Strips characters that break Yemot's id_list_message=t-... syntax."""
    for bad in (".", "-", "=", "&", "\n", "\r"):
        text = text.replace(bad, " ")
    return " ".join(text.split())


class YemotHandler(BaseHTTPRequestHandler):
    def _send_text(self, body: str, status: int = 200) -> None:
        encoded = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)

        # Health check
        if parsed.path == "/health":
            self._send_text("OK")
            return

        # Serve generated FSK WAV files
        if parsed.path.startswith("/audio/"):
            filename = os.path.basename(parsed.path)
            filepath = os.path.join(AUDIO_DIR, filename)
            if not os.path.isfile(filepath):
                self._send_text("Not Found", 404)
                return
            with open(filepath, "rb") as f:
                wav_bytes = f.read()
            self.send_response(200)
            self.send_header("Content-Type", "audio/wav")
            self.send_header("Content-Length", str(len(wav_bytes)))
            self.end_headers()
            self.wfile.write(wav_bytes)
            return

        # Yemot HaMashiach API Webhook
        if parsed.path == "/yemot":
            params = urllib.parse.parse_qs(parsed.query)
            phone = params.get("ApiPhone", ["unknown"])[0]
            dtmf_msg = params.get("dtmf_msg", [""])[0]

            # Step 1: Wait silently for Qin app's DTMF payload (terminated by #)
            if not dtmf_msg:
                # read=t- <prompt>=<param>,<allow_voice>,<max_digits>,<min_digits>,<timeout_sec>,...
                self._send_text("read=t- =dtmf_msg,no,240,5,15,No,no,no,,")
                return

            # Step 2: Decode DTMF -> Call Gemini -> Return Voice or FSK WAV
            try:
                mode, user_prompt = decode_dtmf(dtmf_msg)
            except ValueError as err:
                self._send_text(f"id_list_message=t-שגיאה בקליטת ההודעה&hangup=yes")
                print(f"[{phone}] DTMF decode error: {err} (raw={dtmf_msg})")
                return

            print(f"[{phone}] Mode={mode} Prompt={user_prompt}")
            reply = call_gemini(phone, user_prompt, fsk_mode=(mode == MODE_FSK))
            print(f"[{phone}] Reply={reply}")

            if mode == MODE_VOICE:
                clean_tts = sanitize_for_yemot_tts(reply)
                # Speak reply then hang up cleanly so Qin ends recording automatically
                self._send_text(f"id_list_message=t-{clean_tts}&hangup=yes")
            else:
                wav_name = f"fsk_{int(time.time())}_{uuid.uuid4().hex[:6]}.wav"
                wav_path = os.path.join(AUDIO_DIR, wav_name)
                duration = encode_to_wav(reply, wav_path)
                wav_url = f"{PUBLIC_BASE_URL}/audio/{wav_name}"
                print(f"[{phone}] FSK WAV ready ({duration:.1f}s): {wav_url}")
                # Yemot plays remote WAV via f- URL or uploaded path, then hangs up cleanly
                self._send_text(f"id_list_message=f-{wav_url}&hangup=yes")
            return

        self._send_text("GeminiQin Yemot Server Running", 200)

    def log_message(self, fmt: str, *args) -> None:
        print(f"[HTTP] {self.address_string()} - {fmt % args}")


def run_server() -> None:
    server = ThreadingHTTPServer(("0.0.0.0", PORT), YemotHandler)
    print(f"GeminiQin Yemot server listening on port {PORT}")
    print(f"Webhook endpoint: {PUBLIC_BASE_URL}/yemot")
    server.serve_forever()


if __name__ == "__main__":
    run_server()
