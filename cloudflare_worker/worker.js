/**
 * GeminiQin — Stateless Cloudflare Worker for Yemot HaMashiach
 *
 * Zero dependencies, zero KV/R2 required, 0ms cold start, free tier friendly.
 * Exact protocol mirror of Android DtmfCodec / DtmfDemodulator / FskDemodulator.
 *
 * Environment Variables (Cloudflare Dashboard -> Settings -> Variables & Secrets):
 *   - GEMINI_API_KEY (Secret): Google AI Studio API key
 *   - GEMINI_MODEL   (Optional, default: "gemini-2.5-flash")
 *
 * Endpoints:
 *   GET /health                  -> 200 "OK"
 *   GET /yemot                   -> Yemot HaMashiach API handler
 *   GET /audio/dtmf/<token>.wav  -> On-the-fly 8kHz 16-bit mono DTMF WAV
 *   GET /audio/fsk/<token>.wav   -> On-the-fly 8kHz 16-bit mono BFSK WAV
 */

const MODE_VOICE = "1";
const MODE_FSK = "2";
const MODE_DTMF_TEXT = "3";

// 82-char uplink table (01..82): 27 Hebrew (U+05D0..U+05EA) + space + 0-9 + a-z + punct
const HEBREW_CHARS = Array.from({ length: 27 }, (_, i) => String.fromCharCode(0x05d0 + i)).join("");
const CHARSET = HEBREW_CHARS + " 0123456789abcdefghijklmnopqrstuvwxyz.,?!:;-'\"()/+=@%\n_";

const CODE_TO_CHAR = new Map();
for (let i = 0; i < CHARSET.length; i++) {
  const code = String(i + 1).padStart(2, "0");
  CODE_TO_CHAR.set(code, CHARSET[i]);
}

const SAMPLE_RATE = 8000;

// DTMF ITU-T Q.23 parameters
const ROW_FREQS = [697, 770, 852, 941];
const COL_FREQS = [1209, 1336, 1477, 1633];
const DTMF_GRID = [
  ["1", "2", "3", "A"],
  ["4", "5", "6", "B"],
  ["7", "8", "9", "C"],
  ["*", "0", "#", "D"],
];
const NIBBLE_TO_SYMBOL = "0123456789ABCD*#";
const SYMBOL_TO_FREQS = {};
for (let r = 0; r < 4; r++) {
  for (let c = 0; c < 4; c++) {
    SYMBOL_TO_FREQS[DTMF_GRID[r][c]] = [ROW_FREQS[r], COL_FREQS[c]];
  }
}

const SYSTEM_PROMPT_TEXT =
  "אתה Gemini, עוזר אישי חכם הפועל על טלפון מקשים Xiaomi Qin 1s+ דרך שיחת טלפון. " +
  "ענה תמיד בעברית ברורה, ישירה ותמציתית. " +
  "הגבל את התשובה לעד 160 תווים ללא אימוג'ים וללא עיצוב מארקדאון.";

const SYSTEM_PROMPT_VOICE =
  "אתה Gemini, עוזר אישי חכם הפועל על טלפון מקשים דרך שיחת טלפון קולית. " +
  "ענה תמיד בעברית טבעית, ברורה וקצרה שמתאימה להקראה קולית, ללא אימוג'ים וללא סימני עיצוב.";

function computeChecksum(digits) {
  let sum = 0;
  for (let i = 0; i < digits.length; i++) {
    sum += digits.charCodeAt(i) - 48;
  }
  return String(sum % 100).padStart(2, "0");
}

function decodeDtmfPayload(payload) {
  if (!payload) throw new Error("Empty payload");
  const cleaned = payload.trim().replace(/#+$/, "");
  if (cleaned.length < 3 || !/^\d+$/.test(cleaned) || (cleaned.length - 3) % 2 !== 0) {
    throw new Error("Malformed payload");
  }
  const raw = cleaned.slice(0, -2);
  const expectedCs = cleaned.slice(-2);
  if (computeChecksum(raw) !== expectedCs) {
    throw new Error("Checksum mismatch");
  }
  const mode = raw[0];
  if (mode !== MODE_VOICE && mode !== MODE_FSK && mode !== MODE_DTMF_TEXT) {
    throw new Error("Unknown mode");
  }
  let text = "";
  for (let i = 1; i < raw.length; i += 2) {
    const ch = CODE_TO_CHAR.get(raw.slice(i, i + 2));
    if (ch === undefined) throw new Error("Invalid char code");
    text += ch;
  }
  return { mode, text };
}

function crc16Ccitt(bytes) {
  let crc = 0xffff;
  for (let i = 0; i < bytes.length; i++) {
    crc ^= (bytes[i] & 0xff) << 8;
    for (let b = 0; b < 8; b++) {
      if (crc & 0x8000) {
        crc = ((crc << 1) ^ 0x1021) & 0xffff;
      } else {
        crc = (crc << 1) & 0xffff;
      }
    }
  }
  return crc;
}

function packHebrewText(text, maxBytes = 255) {
  const out = [];
  for (let i = 0; i < text.length && out.length < maxBytes; i++) {
    let ch = text[i];
    if (ch === "\u05f3" || ch === "\u2018" || ch === "\u2019") ch = "'";
    else if (ch === "\u05f4" || ch === "\u201c" || ch === "\u201d") ch = '"';
    else if (ch === "\u2013" || ch === "\u2014") ch = "-";
    else if (ch === "\r") continue;
    else if (ch === "\t") ch = " ";

    const code = ch.charCodeAt(0);
    if (code >= 0x05d0 && code <= 0x05ea) {
      out.push(0x80 + (code - 0x05d0));
    } else if (code === 0x0a || (code >= 0x20 && code <= 0x7e)) {
      out.push(code);
    }
  }
  return new Uint8Array(out);
}

function toBase64Url(bytes) {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function fromBase64Url(str) {
  const padded = str.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (str.length % 4)) % 4);
  const bin = atob(padded);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    bytes[i] = bin.charCodeAt(i);
  }
  return bytes;
}

function buildFrameFromPacked(packed) {
  const len = Math.min(packed.length, 255);
  const body = new Uint8Array(1 + len);
  body[0] = len;
  body.set(packed.subarray(0, len), 1);
  const crc = crc16Ccitt(body);
  const frame = new Uint8Array(body.length + 2);
  frame.set(body, 0);
  frame[body.length] = (crc >> 8) & 0xff;
  frame[body.length + 1] = crc & 0xff;
  return frame;
}

function encodeWavBytes(samples) {
  const dataSize = samples.length * 2;
  const buf = new ArrayBuffer(44 + dataSize);
  const view = new DataView(buf);
  const writeStr = (off, s) => {
    for (let i = 0; i < s.length; i++) view.setUint8(off + i, s.charCodeAt(i));
  };
  writeStr(0, "RIFF");
  view.setUint32(4, 36 + dataSize, true);
  writeStr(8, "WAVE");
  writeStr(12, "fmt ");
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, SAMPLE_RATE, true);
  view.setUint32(28, SAMPLE_RATE * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  writeStr(36, "data");
  view.setUint32(40, dataSize, true);
  let pos = 44;
  for (let i = 0; i < samples.length; i++) {
    view.setInt16(pos, samples[i], true);
    pos += 2;
  }
  return new Uint8Array(buf);
}

function synthDtmfWav(packed) {
  const frame = buildFrameFromPacked(packed);
  const symbols = ["A", "B", "C", "D"];
  for (let i = 0; i < frame.length; i++) {
    symbols.push(NIBBLE_TO_SYMBOL[(frame[i] >> 4) & 0x0f]);
    symbols.push(NIBBLE_TO_SYMBOL[frame[i] & 0x0f]);
  }

  const toneSamples = 440; // 55ms
  const gapSamples = 280;  // 35ms
  const rampSamples = 24;  // 3ms
  const padSamples = 2000; // 250ms
  const amp = 0.38 * 32767.0;

  const total = padSamples * 2 + symbols.length * (toneSamples + gapSamples);
  const samples = new Int16Array(total);
  let offset = padSamples;

  for (let s = 0; s < symbols.length; s++) {
    const [fRow, fCol] = SYMBOL_TO_FREQS[symbols[s]];
    const wRow = (2.0 * Math.PI * fRow) / SAMPLE_RATE;
    const wCol = (2.0 * Math.PI * fCol) / SAMPLE_RATE;
    for (let i = 0; i < toneSamples; i++) {
      let env = 1.0;
      if (i < rampSamples) env = i / rampSamples;
      else if (i >= toneSamples - rampSamples) env = (toneSamples - 1 - i) / rampSamples;
      const val = amp * env * (Math.sin(wRow * i) + Math.sin(wCol * i));
      samples[offset + i] = Math.max(-32768, Math.min(32767, Math.round(val)));
    }
    offset += toneSamples + gapSamples;
  }
  return encodeWavBytes(samples);
}

function synthFskWav(packed) {
  const frame = buildFrameFromPacked(packed);
  const bits = [];
  // 24-bit preamble (0xAA * 3)
  for (let p = 0; p < 3; p++) {
    for (let b = 7; b >= 0; b--) bits.push((0xaa >> b) & 1);
  }
  // 16-bit sync word 0xD391
  for (let b = 15; b >= 0; b--) bits.push((0xd391 >> b) & 1);
  // Frame bytes MSB-first
  for (let i = 0; i < frame.length; i++) {
    for (let b = 7; b >= 0; b--) bits.push((frame[i] >> b) & 1);
  }
  // 4 trailing mark bits
  bits.push(1, 1, 1, 1);

  const samplesPerBit = 160; // 50 baud at 8kHz
  const padSamples = 1600;   // 200ms
  const amp = 0.75 * 32767.0;
  const twoPiOverSr = (2.0 * Math.PI) / SAMPLE_RATE;

  const samples = new Int16Array(padSamples * 2 + bits.length * samplesPerBit);
  let offset = padSamples;
  let phase = 0.0;

  for (let i = 0; i < bits.length; i++) {
    const delta = twoPiOverSr * (bits[i] === 1 ? 1200.0 : 2200.0);
    for (let k = 0; k < samplesPerBit; k++) {
      samples[offset++] = Math.max(-32768, Math.min(32767, Math.round(amp * Math.sin(phase))));
      phase += delta;
      if (phase >= 2.0 * Math.PI) phase -= 2.0 * Math.PI;
    }
  }
  return encodeWavBytes(samples);
}

function sanitizeForYemotTts(text) {
  const cleaned = text
    .replace(/[\r\n]+/g, " ")
    .replace(/[&=.#\-\*\[\]{}|\\/<>~`^_"']/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  return cleaned ? cleaned.slice(0, 400) : "לא התקבלה תשובה";
}

async function callGemini(prompt, mode, env) {
  const cleanPrompt = prompt.trim() || "שלום, תן לי ברכה קצרה בעברית";
  const apiKey = (env && env.GEMINI_API_KEY ? String(env.GEMINI_API_KEY) : "").trim();
  const model = (env && env.GEMINI_MODEL ? String(env.GEMINI_MODEL) : "gemini-2.5-flash").trim();

  if (!apiKey) {
    return `שלום מ-Gemini! קיבלתי: ${cleanPrompt}`;
  }

  const sysPrompt = mode === MODE_VOICE ? SYSTEM_PROMPT_VOICE : SYSTEM_PROMPT_TEXT;
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(
    model
  )}:generateContent?key=${encodeURIComponent(apiKey)}`;

  try {
    const resp = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        system_instruction: { parts: [{ text: sysPrompt }] },
        contents: [{ role: "user", parts: [{ text: cleanPrompt }] }],
        generationConfig: {
          temperature: 0.7,
          maxOutputTokens: mode === MODE_VOICE ? 200 : 120,
        },
      }),
    });
    if (!resp.ok) {
      return "שגיאה בחיבור לשרת Gemini. נסה שוב בעוד רגע.";
    }
    const data = await resp.json();
    const parts = data?.candidates?.[0]?.content?.parts || [];
    const reply = parts.map((p) => p.text || "").join("").replace(/[*_`#]/g, "").trim();
    return reply || "מצטער, לא הצלחתי להפיק תשובה כרגע.";
  } catch (_) {
    return "שגיאה בחיבור לשרת Gemini. נסה שוב בעוד רגע.";
  }
}

function textResponse(body, status = 200) {
  return new Response(body, {
    status,
    headers: {
      "Content-Type": "text/plain; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/" || path === "/health") {
      return textResponse("OK", 200);
    }

    // Stateless on-the-fly WAV synthesis for Yemot audio playback
    const audioMatch = path.match(/^\/audio\/(dtmf|fsk)\/([A-Za-z0-9\-_]+)\.wav$/);
    if (audioMatch) {
      try {
        const modemType = audioMatch[1];
        const packed = fromBase64Url(audioMatch[2]);
        const wav = modemType === "fsk" ? synthFskWav(packed) : synthDtmfWav(packed);
        return new Response(wav, {
          status: 200,
          headers: {
            "Content-Type": "audio/wav",
            "Content-Length": String(wav.byteLength),
            "Cache-Control": "public, max-age=3600",
          },
        });
      } catch (_) {
        return textResponse("Invalid audio token", 400);
      }
    }

    if (path === "/yemot") {
      const params = new URLSearchParams(url.search);
      if (request.method === "POST") {
        const bodyText = await request.text();
        for (const [k, v] of new URLSearchParams(bodyText).entries()) {
          params.set(k, v);
        }
      }

      const dtmfMsg = (params.get("dtmf_msg") || "").trim();
      if (!dtmfMsg) {
        return textResponse("read=t- =dtmf_msg,no,240,5,15,No,no,no,,", 200);
      }

      let decoded;
      try {
        decoded = decodeDtmfPayload(dtmfMsg);
      } catch (_) {
        return textResponse("id_list_message=t-שגיאה בקליטת ההודעה נסה לשלוח שוב&hangup=yes", 200);
      }

      const reply = await callGemini(decoded.text, decoded.mode, env);

      if (decoded.mode === MODE_VOICE) {
        return textResponse(`id_list_message=t-${sanitizeForYemotTts(reply)}&hangup=yes`, 200);
      }

      const packed = packHebrewText(reply, 200);
      const token = toBase64Url(packed);
      const modemType = decoded.mode === MODE_FSK ? "fsk" : "dtmf";
      const audioUrl = `${url.origin}/audio/${modemType}/${token}.wav`;
      return textResponse(`id_list_message=f-${audioUrl}&hangup=yes`, 200);
    }

    return textResponse("Not Found", 404);
  },
};
