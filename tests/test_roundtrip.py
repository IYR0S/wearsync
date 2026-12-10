"""End-to-end verification tests for GeminiQin.

Covers:
  1. Hebrew / English / Digits / Finals DTMF uplink encode/decode & checksum corruption rejection across all 3 modes.
  2. Default dial string verification (0772224568,,1,1,,<PAYLOAD>#).
  3. DTMF downlink WAV roundtrip under simulated GSM noise (attenuation + AWGN + random leading offset).
  4. FSK downlink WAV roundtrip under simulated GSM noise (attenuation + AWGN + random leading offset).
  5. Live local HTTP E2E test of /health and /yemot for Mode 1 (Voice), Mode 2 (FSK), and Mode 3 (DTMF Text).
"""

import os
import random
import sys
import tempfile
import threading
import unittest
import urllib.parse
import urllib.request

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SERVER_DIR = os.path.join(ROOT_DIR, "yemot_server")
if SERVER_DIR not in sys.path:
    sys.path.insert(0, SERVER_DIR)

import dtmf_codec
import dtmf_modem
import fsk_modem
import server as yemot_server


def apply_gsm_channel(samples, seed=42, attenuation=0.45, noise_std=900.0):
    """Simulate GSM voice channel: random leading offset + attenuation + AWGN."""
    rng = random.Random(seed)
    leading = [int(max(-32768, min(32767, rng.gauss(0, noise_std)))) for _ in range(rng.randint(37, 419))]
    out = list(leading)
    for s in samples:
        noisy = s * attenuation + rng.gauss(0.0, noise_std)
        out.append(max(-32768, min(32767, int(round(noisy)))))
    return out


class TestDtmfUplinkCodec(unittest.TestCase):
    def test_roundtrip_all_modes_hebrew_english_digits(self):
        sample_text = "שלום עולם! 1234567890 abc xyz ךםןףץ?.,-"
        for mode in dtmf_codec.VALID_MODES:
            payload = dtmf_codec.encode(sample_text, mode=mode)
            dec_mode, dec_text = dtmf_codec.decode(payload)
            self.assertEqual(dec_mode, mode)
            self.assertEqual(dec_text, sample_text)

    def test_uppercase_normalized_to_lowercase(self):
        payload = dtmf_codec.encode("Hello Gemini 2026!", mode=dtmf_codec.MODE_DTMF_TEXT)
        mode, text = dtmf_codec.decode(payload)
        self.assertEqual(mode, dtmf_codec.MODE_DTMF_TEXT)
        self.assertEqual(text, "hello gemini 2026!")

    def test_checksum_corruption_rejected(self):
        for mode in dtmf_codec.VALID_MODES:
            payload = dtmf_codec.encode("בדיקת תקינות 42", mode=mode)
            # Flip the last digit of checksum
            bad_last = str((int(payload[-1]) + 1) % 10)
            corrupted = payload[:-1] + bad_last
            with self.assertRaises(ValueError):
                dtmf_codec.decode(corrupted)
            # Flip a body digit
            bad_mid = str((int(payload[2]) + 1) % 10)
            corrupted_body = payload[:2] + bad_mid + payload[3:]
            with self.assertRaises(ValueError):
                dtmf_codec.decode(corrupted_body)

    def test_default_dial_string(self):
        dial = dtmf_codec.build_dial_string("0772224568", "1,1", 2, "שלום", dtmf_codec.MODE_DTMF_TEXT)
        self.assertTrue(dial.startswith("0772224568,,1,1,,3"))
        self.assertTrue(dial.endswith("#"))
        payload = dial.split(",,")[-1][:-1]
        mode, text = dtmf_codec.decode(payload)
        self.assertEqual(mode, dtmf_codec.MODE_DTMF_TEXT)
        self.assertEqual(text, "שלום")

    def test_v2_sync_prefix_and_stray_leading_digits(self):
        p2p_text = "0504118442|שלום אחי מה נשמע?"
        raw = dtmf_codec.encode(p2p_text, mode=dtmf_codec.MODE_P2P_SEND)
        framed = "110099" + raw  # simulates stray IVR extension digits before 0099 sync
        mode, text = dtmf_codec.decode(framed)
        self.assertEqual(mode, dtmf_codec.MODE_P2P_SEND)
        self.assertEqual(text, p2p_text)

        reset_framed = "0099" + dtmf_codec.encode("שאלה חדשה", mode=dtmf_codec.MODE_DTMF_RESET)
        r_mode, r_text = dtmf_codec.decode(reset_framed)
        self.assertEqual(r_mode, dtmf_codec.MODE_DTMF_RESET)
        self.assertEqual(r_text, "שאלה חדשה")

        fetch_framed = "0099" + dtmf_codec.encode("0556736912", mode=dtmf_codec.MODE_P2P_FETCH)
        f_mode, f_text = dtmf_codec.decode(fetch_framed)
        self.assertEqual(f_mode, dtmf_codec.MODE_P2P_FETCH)
        self.assertEqual(f_text, "0556736912")


class TestDownlinkModems(unittest.TestCase):
    def test_dtmf_wav_roundtrip_under_gsm_noise(self):
        msg = "שלום מ-Gemini! תשובה קצרה בעברית 2026, עם אותיות סופיות: ךםןףץ."
        with tempfile.TemporaryDirectory() as tmp:
            wav_path = os.path.join(tmp, "dtmf_test.wav")
            dtmf_modem.encode_to_wav(msg, wav_path)
            clean_samples = fsk_modem.read_wav_file(wav_path)

            # Clean decode
            self.assertEqual(dtmf_modem.decode_from_wav(wav_path), msg)

            # GSM noise decode across multiple seeds/offsets
            for seed in (1, 7, 42, 99):
                noisy = apply_gsm_channel(clean_samples, seed=seed, attenuation=0.42, noise_std=1100.0)
                decoded = dtmf_modem.decode_from_samples(noisy)
                self.assertEqual(decoded, msg, f"DTMF failed under GSM noise (seed={seed})")

    def test_fsk_wav_roundtrip_under_gsm_noise(self):
        msg = "שלום! בדיקת מודם FSK בעברית 12345 ךםןףץ."
        with tempfile.TemporaryDirectory() as tmp:
            wav_path = os.path.join(tmp, "fsk_test.wav")
            fsk_modem.encode_to_wav(msg, wav_path)
            clean_samples = fsk_modem.read_wav_file(wav_path)

            # Clean decode
            self.assertEqual(fsk_modem.decode_from_wav(wav_path), msg)

            # GSM noise decode across multiple seeds/offsets
            for seed in (3, 19, 42, 77):
                noisy = apply_gsm_channel(clean_samples, seed=seed, attenuation=0.40, noise_std=1000.0)
                decoded = fsk_modem.decode_from_samples(noisy)
                self.assertEqual(decoded, msg, f"FSK failed under GSM noise (seed={seed})")


class TestYemotHttpE2E(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Force demo echo mode for deterministic offline E2E test
        cls._prev_key = os.environ.pop("GEMINI_API_KEY", None)
        cls._prev_base = os.environ.pop("PUBLIC_BASE_URL", None)
        yemot_server.GEMINI_API_KEY = ""
        yemot_server.PUBLIC_BASE_URL = ""

        cls.httpd = yemot_server.create_server("127.0.0.1", 0)
        cls.port = cls.httpd.server_address[1]
        cls.base_url = f"http://127.0.0.1:{cls.port}"
        cls.thread = threading.Thread(target=cls.httpd.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()
        if cls._prev_key is not None:
            os.environ["GEMINI_API_KEY"] = cls._prev_key
        if cls._prev_base is not None:
            os.environ["PUBLIC_BASE_URL"] = cls._prev_base

    def _get(self, path):
        with urllib.request.urlopen(self.base_url + path, timeout=10) as resp:
            return resp.status, resp.headers.get("Content-Type", ""), resp.read()

    def test_health(self):
        status, _, body = self._get("/health")
        self.assertEqual(status, 200)
        self.assertEqual(body.decode("utf-8"), "OK")

    def test_yemot_initial_prompt(self):
        status, _, body = self._get("/yemot?ApiPhone=0501234567")
        self.assertEqual(status, 200)
        self.assertEqual(body.decode("utf-8"), "read=t- =dtmf_msg,no,240,5,15,No,no,no,,")

    def test_yemot_mode1_voice(self):
        payload = dtmf_codec.encode("מה שלומך", mode=dtmf_codec.MODE_VOICE)
        status, _, body = self._get(f"/yemot?ApiPhone=0501234567&dtmf_msg={payload}")
        self.assertEqual(status, 200)
        text = body.decode("utf-8")
        self.assertTrue(text.startswith("id_list_message=t-"), text)
        self.assertTrue(text.endswith("&hangup=yes"), text)
        self.assertIn("מה שלומך", text)

    def test_yemot_mode2_fsk(self):
        payload = dtmf_codec.encode("בדיקת FSK", mode=dtmf_codec.MODE_FSK)
        status, _, body = self._get(f"/yemot?ApiPhone=0501234567&dtmf_msg={payload}")
        self.assertEqual(status, 200)
        text = body.decode("utf-8")
        self.assertTrue(text.startswith("id_list_message=f-http://127.0.0.1:"), text)
        self.assertTrue(text.endswith("&hangup=yes"), text)

        audio_url = text[len("id_list_message=f-") : -len("&hangup=yes")]
        parsed = urllib.parse.urlparse(audio_url)
        a_status, ctype, wav_bytes = self._get(parsed.path)
        self.assertEqual(a_status, 200)
        self.assertIn("audio/wav", ctype)

        with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as tf:
            tf.write(wav_bytes)
            wav_path = tf.name
        try:
            decoded = fsk_modem.decode_from_wav(wav_path)
            self.assertIsNotNone(decoded)
            self.assertIn("בדיקת fsk", decoded.lower())
        finally:
            os.remove(wav_path)

    def test_yemot_mode3_dtmf_text(self):
        payload = dtmf_codec.encode("בדיקת DTMF בעברית", mode=dtmf_codec.MODE_DTMF_TEXT)
        status, _, body = self._get(f"/yemot?ApiPhone=0501234567&dtmf_msg={payload}")
        self.assertEqual(status, 200)
        text = body.decode("utf-8")
        self.assertTrue(text.startswith("id_list_message=f-http://127.0.0.1:"), text)
        self.assertTrue(text.endswith("&hangup=yes"), text)

        audio_url = text[len("id_list_message=f-") : -len("&hangup=yes")]
        parsed = urllib.parse.urlparse(audio_url)
        a_status, ctype, wav_bytes = self._get(parsed.path)
        self.assertEqual(a_status, 200)
        self.assertIn("audio/wav", ctype)

        with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as tf:
            tf.write(wav_bytes)
            wav_path = tf.name
        try:
            decoded = dtmf_modem.decode_from_wav(wav_path)
            self.assertIsNotNone(decoded)
            self.assertIn("בדיקת dtmf בעברית", decoded.lower())
        finally:
            os.remove(wav_path)


if __name__ == "__main__":
    unittest.main(verbosity=2)
