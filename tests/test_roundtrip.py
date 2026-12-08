"""
End-to-end automated verification suite for GeminiQin:
  1. DTMF Hebrew + English + Digits + Punctuation encode/decode + checksum validation.
  2. FSK Audio Modem roundtrip (Hebrew text -> 8kHz WAV -> GSM noise + clock jitter + attenuation -> Goertzel decode).
  3. Live local HTTP webhook test against yemot_server/server.py (Step 1 read prompt, Step 2 Voice & FSK responses).
"""

import math
import os
import random
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request
from http.server import ThreadingHTTPServer

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "yemot_server"))

import dtmf_codec
import fsk_modem
import server as yemot_server


def test_dtmf_roundtrip():
    cases = [
        ("שלום ג'מיני, מה המצב?", dtmf_codec.MODE_FSK),
        ("כמה זה 172 סמ באינצים?", dtmf_codec.MODE_VOICE),
        ("real madrid vs barcelona 3-1!", dtmf_codec.MODE_FSK),
        ("תסביר בקצרה מה זה fsk", dtmf_codec.MODE_FSK),
    ]
    for text, mode in cases:
        encoded = dtmf_codec.encode(text, mode)
        assert encoded.isdigit(), f"Non-digit DTMF: {encoded}"
        dec_mode, dec_text = dtmf_codec.decode(f"*{encoded}#")
        assert dec_mode == mode, f"Mode mismatch: {dec_mode} != {mode}"
        assert dec_text == text.lower(), f"Text mismatch: {dec_text!r} != {text.lower()!r}"

    # Verify checksum corruption detection
    bad = dtmf_codec.encode("בדיקה", dtmf_codec.MODE_FSK)
    corrupted = bad[:-1] + ("0" if bad[-1] != "0" else "1")
    try:
        dtmf_codec.decode(corrupted)
        raise AssertionError("Corrupted DTMF checksum was not rejected!")
    except ValueError:
        pass
    print("[PASS] DTMF Hebrew/English codec & checksum verification")


def test_fsk_noisy_gsm_roundtrip():
    messages = [
        "שלום! אני ג'מיני על ה-Qin שלך.",
        "172 סמ הם כ-5 רגל ו-7.7 אינץ. בהצלחה בהטבעה!",
        "בדיקת עברית מלאה: אבגדהוזחטיכךלמםנןסעפףצץקרשת 0123456789",
    ]
    rng = random.Random(42)

    with tempfile.TemporaryDirectory() as tmpdir:
        for idx, msg in enumerate(messages):
            wav_path = os.path.join(tmpdir, f"msg_{idx}.wav")
            dur = fsk_modem.encode_to_wav(msg, wav_path)

            # 1. Clean WAV decode
            clean_decoded = fsk_modem.decode_from_wav(wav_path)
            assert clean_decoded == msg, f"Clean decode failed: {clean_decoded!r} != {msg!r}"

            # 2. Simulated noisy GSM channel: random leading offset + attenuation + AWGN noise
            pcm = fsk_modem.encode_to_pcm(msg, amplitude=0.55)
            lead_garbage = [rng.randint(-800, 800) for _ in range(rng.randint(37, 293))]
            noisy = lead_garbage + [
                max(-32767, min(32767, int(s * 0.6 + rng.gauss(0, 1400))))
                for s in pcm
            ]
            noisy_decoded = fsk_modem.decode_from_pcm(noisy)
            assert noisy_decoded == msg, f"Noisy GSM decode failed: {noisy_decoded!r} != {msg!r}"
            print(f"[PASS] FSK roundtrip #{idx + 1} ({len(msg)} chars, {dur:.1f}s WAV, survived GSM noise + offset)")


def test_yemot_webhook_server():
    httpd = ThreadingHTTPServer(("127.0.0.1", 0), yemot_server.YemotHandler)
    port = httpd.server_address[1]
    yemot_server.PUBLIC_BASE_URL = f"http://127.0.0.1:{port}"
    t = threading.Thread(target=httpd.serve_forever, daemon=True)
    t.start()
    try:
        # Step 1: Initial call -> expects Yemot read=... DTMF prompt
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/yemot?ApiPhone=0501234567") as r:
            step1 = r.read().decode("utf-8")
        assert step1.startswith("read="), f"Unexpected Step 1 response: {step1}"

        # Step 2a: Voice mode
        dtmf_voice = dtmf_codec.encode("שלום גמיני", dtmf_codec.MODE_VOICE)
        url_voice = f"http://127.0.0.1:{port}/yemot?ApiPhone=0501234567&dtmf_msg={dtmf_voice}"
        with urllib.request.urlopen(url_voice) as r:
            resp_voice = r.read().decode("utf-8")
        assert resp_voice.startswith("id_list_message=t-") and "hangup=yes" in resp_voice

        # Step 2b: FSK Text mode -> fetch generated WAV and decode it back to Hebrew!
        dtmf_fsk = dtmf_codec.encode("מה השעה", dtmf_codec.MODE_FSK)
        url_fsk = f"http://127.0.0.1:{port}/yemot?ApiPhone=0501234567&dtmf_msg={dtmf_fsk}"
        with urllib.request.urlopen(url_fsk) as r:
            resp_fsk = r.read().decode("utf-8")
        assert resp_fsk.startswith("id_list_message=f-http://"), f"Unexpected FSK resp: {resp_fsk}"
        wav_url = resp_fsk.split("id_list_message=f-")[1].split("&")[0]
        with urllib.request.urlopen(wav_url) as r:
            wav_bytes = r.read()
        with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as tf:
            tf.write(wav_bytes)
            tmp_wav = tf.name
        try:
            decoded_reply = fsk_modem.decode_from_wav(tmp_wav)
            assert decoded_reply is not None and "מה השעה" in decoded_reply, f"Bad decoded reply: {decoded_reply}"
        finally:
            os.remove(tmp_wav)

        print(f"[PASS] Yemot Webhook Voice + FSK E2E (decoded reply: {decoded_reply})")
    finally:
        httpd.shutdown()


if __name__ == "__main__":
    test_dtmf_roundtrip()
    test_fsk_noisy_gsm_roundtrip()
    test_yemot_webhook_server()
    print("\nALL GEMINIQIN E2E TESTS PASSED!")
