/**
 * GeminiQin — Stateless Multi-Turn Cloudflare Worker for Yemot HaMashiach
 *
 * Powered by Gemini 4 (gemini-4-hydrogen) with configurable thinking levels
 * (LOW / MEDIUM / HIGH), native Yemot DTMF downlink (f-00..f-15), and
 * true multi-turn conversation in a SINGLE call via chained id_list_message + read!
 *
 * Reply Modes (1st digit of DTMF uplink payload):
 *   '1' = Voice (Yemot TTS)
 *   '2' = FSK Text (LOW thinking)
 *   '3' = DTMF Text — Gemini 4 Thinking: LOW (מהיר)
 *   '4' = DTMF Text — Gemini 4 Thinking: MEDIUM (מאוזן)
 *   '5' = DTMF Text — Gemini 4 Thinking: HIGH (עמוק)
 *
 * Environment Variables:
 *   - GEMINI_API_KEY (Secret): Google AI Studio API key
 *   - GEMINI_MODEL   (Optional, default: "gemini-4-hydrogen")
 */

const MODE_VOICE = "1";
const MODE_FSK = "2";
const MODE_DTMF_LOW = "3";
const MODE_DTMF_MEDIUM = "4";
const MODE_DTMF_HIGH = "5";
const MODE_DTMF_RESET = "6";
const MODE_P2P_SEND = "7";
const MODE_P2P_FETCH = "8";

const SYNC_PREFIX = "0099";

const VALID_MODES = new Set([
  MODE_VOICE,
  MODE_FSK,
  MODE_DTMF_LOW,
  MODE_DTMF_MEDIUM,
  MODE_DTMF_HIGH,
  MODE_DTMF_RESET,
  MODE_P2P_SEND,
  MODE_P2P_FETCH,
]);

// 83-char uplink table (01..83): 27 Hebrew (U+05D0..U+05EA) + space + 0-9 + a-z + punct + '|'
const HEBREW_CHARS = Array.from({ length: 27 }, (_, i) => String.fromCharCode(0x05d0 + i)).join("");
const CHARSET = HEBREW_CHARS + " 0123456789abcdefghijklmnopqrstuvwxyz.,?!:;-'\"()/+=@%\n_|";

const CODE_TO_CHAR = new Map();
for (let i = 0; i < CHARSET.length; i++) {
  const code = String(i + 1).padStart(2, "0");
  CODE_TO_CHAR.set(code, CHARSET[i]);
}

const SAMPLE_RATE = 8000;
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
  "הגבל את התשובה לעד 70 תווים ללא אימוג'ים וללא סימני עיצוב מארקדאון.";

const SYSTEM_PROMPT_VOICE =
  "אתה Gemini, עוזר אישי חכם הפועל על טלפון מקשים דרך שיחת טלפון קולית. " +
  "ענה תמיד בעברית טבעית, ברורה וקצרה שמתאימה להקראה קולית, ללא אימוג'ים וללא סימני עיצוב.";

// Per-phone Gemini multi-turn conversation history (persists across silent calls in same isolate)
const PHONE_HISTORY = new Map();
// P2P WhatsApp FSK/DTMF inboxes keyed by normalized 10-digit Israeli phone (optional KV + memory fallback)
const P2P_INBOXES = new Map();

function normalizePhone(raw) {
  let digits = String(raw || "").replace(/\D/g, "");
  if (digits.startsWith("972") && digits.length >= 11) {
    digits = "0" + digits.slice(3);
  }
  if (digits.length === 9 && digits.startsWith("5")) {
    digits = "0" + digits;
  }
  return digits;
}

function getThinkingLevel(mode) {
  if (mode === MODE_DTMF_HIGH) return "HIGH";
  if (mode === MODE_DTMF_MEDIUM) return "MEDIUM";
  return "LOW";
}

function computeChecksum(digits) {
  let sum = 0;
  for (let i = 0; i < digits.length; i++) {
    sum += digits.charCodeAt(i) - 48;
  }
  return String(sum % 100).padStart(2, "0");
}

function decodeDtmfStrict(cleaned) {
  if (cleaned.length < 3 || !/^\d+$/.test(cleaned) || (cleaned.length - 3) % 2 !== 0) {
    throw new Error("Malformed payload");
  }
  const raw = cleaned.slice(0, -2);
  const expectedCs = cleaned.slice(-2);
  if (computeChecksum(raw) !== expectedCs) {
    throw new Error("Checksum mismatch");
  }
  const mode = raw[0];
  if (!VALID_MODES.has(mode)) {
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

function decodeDtmfPayload(payload) {
  if (!payload) throw new Error("Empty payload");
  const cleaned = payload.trim().replace(/#+$/, "");
  // Scan for self-synchronizing '0099' prefix (tolerates stray leading IVR digits!)
  let searchEnd = cleaned.length;
  while (searchEnd >= SYNC_PREFIX.length) {
    const idx = cleaned.lastIndexOf(SYNC_PREFIX, searchEnd - SYNC_PREFIX.length);
    if (idx < 0) break;
    const candidate = cleaned.slice(idx + SYNC_PREFIX.length);
    try {
      return decodeDtmfStrict(candidate);
    } catch (_) {
      searchEnd = idx;
    }
  }
  return decodeDtmfStrict(cleaned);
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

function packHebrewText(text, maxBytes = 72) {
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

/**
 * Build compact native Yemot id_list_message using relative filenames in the current extension
 * (f-00..f-15) — cuts response length in half compared to absolute paths!
 * Format: Sync A(10), B(11), C(12), D(13) + high/low nibbles of [Len][Payload][CRC16].
 */
function buildYemotDtmfFileList(packed) {
  const frame = buildFrameFromPacked(packed);
  const indices = [10, 11, 12, 13];
  for (let i = 0; i < frame.length; i++) {
    indices.push((frame[i] >> 4) & 0x0f);
    indices.push(frame[i] & 0x0f);
  }
  return indices.map((n) => `f-${String(n).padStart(2, "0")}`).join(".");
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
  const toneSamples = 760; // 95ms
  const gapSamples = 680;  // 85ms
  const rampSamples = 24;
  const padSamples = 2000;
  const amp = 0.42 * 32767.0;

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
  for (let p = 0; p < 3; p++) {
    for (let b = 7; b >= 0; b--) bits.push((0xaa >> b) & 1);
  }
  for (let b = 15; b >= 0; b--) bits.push((0xd391 >> b) & 1);
  for (let i = 0; i < frame.length; i++) {
    for (let b = 7; b >= 0; b--) bits.push((frame[i] >> b) & 1);
  }
  bits.push(1, 1, 1, 1);

  const samplesPerBit = 160;
  const padSamples = 1600;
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

async function discoverBestModel(apiKey) {
  try {
    const resp = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models?key=${encodeURIComponent(apiKey)}`
    );
    if (!resp.ok) return null;
    const data = await resp.json();
    const list = (data && data.models) || [];
    const usable = list
      .filter(
        (m) =>
          m &&
          typeof m.name === "string" &&
          Array.isArray(m.supportedGenerationMethods) &&
          m.supportedGenerationMethods.includes("generateContent")
      )
      .map((m) => m.name.replace(/^models\//, ""))
      .filter((n) => !n.includes("image") && !n.includes("audio") && !n.includes("tts") && !n.includes("live"));

    const g4 = usable.filter((n) => n.startsWith("gemini-4"));
    if (g4.length > 0) {
      if (g4.includes("gemini-4-hydrogen")) return "gemini-4-hydrogen";
      return g4[0];
    }
    const flash = usable.filter((n) => n.includes("flash"));
    if (flash.length > 0) {
      flash.sort().reverse();
      return flash[0];
    }
    return usable.length > 0 ? usable[0] : null;
  } catch (_) {
    return null;
  }
}

async function tryGenerateWithModel(model, apiKey, sysPrompt, contents, mode) {
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(
    model
  )}:generateContent?key=${encodeURIComponent(apiKey)}`;

  const thinkingLevel = getThinkingLevel(mode);
  const isGemini4 = model.startsWith("gemini-4");
  const maxTokens =
    mode === MODE_VOICE
      ? 600
      : thinkingLevel === "HIGH"
      ? 1400
      : thinkingLevel === "MEDIUM"
      ? 800
      : 400;

  const genConfig = isGemini4
    ? {
        maxOutputTokens: maxTokens,
        thinkingConfig: { thinkingLevel },
      }
    : {
        temperature: 0.7,
        maxOutputTokens: mode === MODE_VOICE ? 200 : 120,
      };

  const resp = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      system_instruction: { parts: [{ text: sysPrompt }] },
      contents,
      generationConfig: genConfig,
    }),
  });
  if (!resp.ok) {
    let errMsg = `HTTP ${resp.status}`;
    try {
      const errJson = await resp.json();
      if (errJson?.error?.message) errMsg += `: ${errJson.error.message}`;
    } catch (_) {}
    return { ok: false, status: resp.status, error: `${model} -> ${errMsg}` };
  }
  const data = await resp.json();
  const parts = data?.candidates?.[0]?.content?.parts || [];
  const reply = parts
    .filter((p) => !p.thought)
    .map((p) => p.text || "")
    .join("")
    .replace(/[*_`#]/g, "")
    .trim();
  if (reply) {
    return { ok: true, model, thinkingLevel, reply };
  }
  return { ok: false, status: 200, error: `${model} -> empty candidates` };
}

async function callGeminiWithFallback(contents, mode, env) {
  const apiKey = (env && env.GEMINI_API_KEY ? String(env.GEMINI_API_KEY) : "").trim();
  const preferredModel = (env && env.GEMINI_MODEL ? String(env.GEMINI_MODEL) : "").trim();
  const lastUserText =
    contents.length > 0 ? contents[contents.length - 1].parts[0].text : "שלום";

  if (!apiKey) {
    return {
      ok: true,
      model: "demo",
      thinkingLevel: getThinkingLevel(mode),
      reply: `שלום מ-Gemini! קיבלתי: ${lastUserText}`,
    };
  }

  const sysPrompt = mode === MODE_VOICE ? SYSTEM_PROMPT_VOICE : SYSTEM_PROMPT_TEXT;
  const candidates = [
    preferredModel,
    "gemini-4-hydrogen",
    "gemini-4-neon",
    "gemini-3.5-flash-lite",
    "gemini-3.5-flash",
  ];
  const models = [];
  for (const m of candidates) {
    if (m && !models.includes(m)) models.push(m);
  }

  let lastErr = "unknown";
  for (const model of models) {
    try {
      const res = await tryGenerateWithModel(model, apiKey, sysPrompt, contents, mode);
      if (res.ok) return res;
      lastErr = res.error;
      if (res.status === 404 || res.status === 429 || res.status === 403 || res.status >= 500) {
        continue;
      }
      break;
    } catch (e) {
      lastErr = `${model} -> ${String(e)}`;
    }
  }

  const discovered = await discoverBestModel(apiKey);
  if (discovered && !models.includes(discovered)) {
    try {
      const res = await tryGenerateWithModel(discovered, apiKey, sysPrompt, contents, mode);
      if (res.ok) return res;
      lastErr = res.error;
    } catch (e) {
      lastErr = `${discovered} -> ${String(e)}`;
    }
  }

  return {
    ok: false,
    error: lastErr,
    reply: "שגיאה בחיבור לשרת Gemini. נסה שוב בעוד רגע.",
  };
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

/**
 * Extract all multi-turn payloads (m1, m2, ... or legacy dtmf_msg) from Yemot query params.
 */
function extractTurnPayloads(params) {
  const turns = [];
  for (let i = 1; i <= 25; i++) {
    const vals = params.getAll(`m${i}`).map((v) => v.trim()).filter(Boolean);
    if (vals.length > 0) {
      turns.push({ index: i, raw: vals[vals.length - 1] });
    } else {
      break;
    }
  }
  if (turns.length === 0) {
    const legacy = params.getAll("dtmf_msg").map((v) => v.trim()).filter(Boolean);
    if (legacy.length > 0) {
      turns.push({ index: 1, raw: legacy[legacy.length - 1] });
    }
  }
  return turns;
}

async function pushP2PMessage(env, recipientPhone, senderPhone, messageText) {
  const to = normalizePhone(recipientPhone);
  const from = normalizePhone(senderPhone) || "0000000000";
  if (!to) return;
  const entry = { from, text: messageText, ts: Date.now() };

  if (env && env.QINCHAT_KV) {
    try {
      const key = `inbox:${to}`;
      const existing = (await env.QINCHAT_KV.get(key, "json")) || [];
      existing.push(entry);
      while (existing.length > 20) existing.shift();
      await env.QINCHAT_KV.put(key, JSON.stringify(existing), { expirationTtl: 86400 * 7 });
      return;
    } catch (_) {}
  }

  const list = P2P_INBOXES.get(to) || [];
  list.push(entry);
  while (list.length > 20) list.shift();
  if (P2P_INBOXES.size > 200) P2P_INBOXES.clear();
  P2P_INBOXES.set(to, list);
}

async function popP2PMessage(env, ownerPhone) {
  const me = normalizePhone(ownerPhone);
  if (!me) return null;

  if (env && env.QINCHAT_KV) {
    try {
      const key = `inbox:${me}`;
      const existing = (await env.QINCHAT_KV.get(key, "json")) || [];
      if (existing.length === 0) return null;
      const first = existing.shift();
      await env.QINCHAT_KV.put(key, JSON.stringify(existing), { expirationTtl: 86400 * 7 });
      return first;
    } catch (_) {}
  }

  const list = P2P_INBOXES.get(me);
  if (!list || list.length === 0) return null;
  const first = list.shift();
  P2P_INBOXES.set(me, list);
  return first;
}

function buildDtmfHangupResponse(text, maxBytes = 72) {
  const packed = packHebrewText(text, maxBytes);
  const fileList = buildYemotDtmfFileList(packed);
  return textResponse(`id_list_message=${fileList}&go_to_folder=hangup`, 200);
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/" || path === "/health") {
      return textResponse("OK", 200);
    }

    if (path === "/diag") {
      const hasKey = Boolean(env && env.GEMINI_API_KEY && String(env.GEMINI_API_KEY).trim());
      const res = await callGeminiWithFallback(
        [{ role: "user", parts: [{ text: "ענה במילה אחת: שלום" }] }],
        MODE_DTMF_LOW,
        env
      );
      return new Response(
        JSON.stringify(
          {
            version: "2.0",
            hasKey,
            hasKv: Boolean(env && env.QINCHAT_KV),
            ok: res.ok,
            model: res.model || null,
            thinkingLevel: res.thinkingLevel || null,
            error: res.error || null,
            sample: res.reply,
          },
          null,
          2
        ),
        { status: 200, headers: { "Content-Type": "application/json; charset=utf-8" } }
      );
    }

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
          params.append(k, v);
        }
      }

      if (params.get("hangup") === "yes") {
        return textResponse("ok", 200);
      }

      const turns = extractTurnPayloads(params);

      // Step 1: Call entered extension -> play ready.wav (D*D) & collect m1 (max=*, min=6, sec_wait=3 -> ZERO '#' needed!)
      if (turns.length === 0) {
        return textResponse("read=f-ready=m1,no,*,6,3,No,no,no,,,,,,", 200);
      }

      const callerPhone = normalizePhone(params.get("ApiPhone") || "");
      const currentTurn = turns[turns.length - 1];
      let decoded;
      try {
        decoded = decodeDtmfPayload(currentTurn.raw);
      } catch (_) {
        // Re-prompt cleanly if partial digits arrived early
        const retryParam = `m${currentTurn.index + 1}`;
        return textResponse(`read=f-ready=${retryParam},no,*,6,3,No,no,no,,,,,,`, 200);
      }

      // === QinChat P2P WhatsApp Relay: Mode '7' (Send) ===
      if (decoded.mode === MODE_P2P_SEND) {
        const sep = decoded.text.indexOf("|");
        if (sep > 0) {
          const recipient = decoded.text.slice(0, sep).trim();
          const msgBody = decoded.text.slice(sep + 1).trim();
          if (recipient && msgBody) {
            await pushP2PMessage(env, recipient, callerPhone, msgBody);
          }
        }
        // Piggyback check: if sender also has an unread message waiting, return it right away!
        const incoming = await popP2PMessage(env, callerPhone);
        if (incoming) {
          return buildDtmfHangupResponse(`MSG|${incoming.from}|${incoming.text}`, 80);
        }
        return buildDtmfHangupResponse("OK", 16);
      }

      // === QinChat P2P WhatsApp Relay: Mode '8' (Fetch Unread) ===
      if (decoded.mode === MODE_P2P_FETCH) {
        const requestedOwner = normalizePhone(decoded.text);
        const inboxOwner = requestedOwner.length >= 9 ? requestedOwner : callerPhone;
        const incoming = await popP2PMessage(env, inboxOwner);
        if (incoming) {
          return buildDtmfHangupResponse(`MSG|${incoming.from}|${incoming.text}`, 80);
        }
        return buildDtmfHangupResponse("EMPTY", 16);
      }

      // === Gemini 4 AI Chat (Modes '1'..'6') with persistent ApiPhone history ===
      const histKey = callerPhone || (params.get("ApiCallId") || "anon").trim();
      let history = PHONE_HISTORY.get(histKey) || [];
      if (decoded.mode === MODE_DTMF_RESET) {
        history = [];
      }

      const userPrompt = decoded.text.trim() || "שלום";
      const contents = [
        ...history.slice(-12),
        { role: "user", parts: [{ text: userPrompt }] },
      ];

      const effectiveMode = decoded.mode === MODE_DTMF_RESET ? MODE_DTMF_LOW : decoded.mode;
      const result = await callGeminiWithFallback(contents, effectiveMode, env);
      const reply = result.reply;

      history.push({ role: "user", parts: [{ text: userPrompt }] });
      history.push({ role: "model", parts: [{ text: reply }] });
      while (history.length > 16) history.shift();
      if (PHONE_HISTORY.size > 200) PHONE_HISTORY.clear();
      PHONE_HISTORY.set(histKey, history);

      if (effectiveMode === MODE_VOICE) {
        const tts = sanitizeForYemotTts(reply);
        return textResponse(`id_list_message=t-${tts}&go_to_folder=hangup`, 200);
      }

      return buildDtmfHangupResponse(reply, 72);
    }

    return textResponse("Not Found", 404);
  },
};
