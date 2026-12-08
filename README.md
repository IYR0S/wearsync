# GeminiQin — אפליקציית Gemini לאופליין למכשיר Xiaomi Qin 1s+ (Android 4.4.4 KitKat)

מערכת מלאה המאפשרת לשוחח עם **Gemini** ממכשיר מקשים **Xiaomi Qin 1s+** (מסך `240x320`, ללא Wi-Fi, ללא גלישה סלולרית וללא SMS — **שיחות קוליות בלבד**) באמצעות שלוחת API במערכת **ימות המשיח**, בממשק כהה אותנטי של אפליקציית Gemini Mobile בעברית מלאה.

---

## מבנה הפרויקט

- `android-app/` — אפליקציית Android 4.4.4 KitKat (API 19) ב-Java 8 טהור ללא AndroidX (~250KB APK).
- `yemot_server/` — שרת Webhook לימות המשיח ב-Python 3 טהור (ללא תלויות חיצוניות, מוכן ל-Render.com חינמי).
- `.github/workflows/build-apk.yml` — בנייה אוטומטית של קובץ `GeminiQin-KitKat-APK` ב-GitHub Actions.
- `tests/test_roundtrip.py` — בדיקות מקיפות (קידוד/פענוח DTMF ו-FSK תחת רעש GSM + בדיקת E2E מול השרת).

---

## ברירות מחדל מוגדרות מראש (ניתנות לעריכה בהגדרות)

| הגדרה | ברירת מחדל |
|---|---|
| מספר מערכת ימות המשיח | `0772224568` |
| נתיב שלוחה | `1,1` |
| השהיות פתיחה (פסיקים) | `2` (מחרוזת חיוג: `0772224568,,1,1,,<DTMF_PAYLOAD>#`) |
| מצב תשובה ברירת מחדל | `DTMF` (מצב `3` — עמיד במיוחד לרעשי GSM) |
| מקור הקלטת שמע | `VOICE_CALL` (עם גיבוי אוטומטי `VOICE_DOWNLINK → VOICE_COMMUNICATION → MIC`) |

---

## קיצורי מקשים במכשיר Qin 1s+

- **חיצי ניווט (D-Pad) + OK** — ניווט מלא בין שבבי ההצעות, בועות השיחה, כפתור ההקלטה וכפתור השליחה (מסגרת מיקוד כחולה `#8AB4F8`).
- **כפתור המיקרופון (`🎙`) בשורת ההקלדה** — שולח מיד ב**מצב הקלטה קולית (מצב 1)** ושומר את תשובת Gemini כבועת שמע לניגון ישיר. בזמן שיחה פעילה הכפתור הופך ל**עצור ושמור (`■`)** אדום.
- **מקש `#`** — החלפה מהירה בין מצבי התשובה (`DTMF` / `FSK` / `קול`).
- **מקש `MENU`** — פתיחת מסך ההגדרות.

---

## פריסת השרת ב-Cloudflare Workers (מומלץ — חינם, מהיר ולא נרדם לעולם)

קובץ בודד ללא תלויות וללא KV/R2: [`cloudflare_worker/worker.js`](cloudflare_worker/worker.js).

1. היכנס ל-[Cloudflare Dashboard](https://dash.cloudflare.com) → **Workers & Pages** → **Create** → **Create Worker** (למשל `geminiqin-yemot`).
2. לחץ **Edit Code**, הדבק את כל התוכן של `cloudflare_worker/worker.js` ולחץ **Deploy**.
3. ב-**Settings** → **Variables and Secrets** הוסף Secret בשם **`GEMINI_API_KEY`** עם מפתח Gemini שלך.
4. כתובת ה-API שלך לימות המשיח היא: `https://<worker-name>.<subdomain>.workers.dev/yemot`.

---

## פריסת השרת ב-Render.com (חלופה ב-Python, ללא תלויות)

1. העלה את הריפו ל-GitHub.
2. היכנס ל-[Render.com](https://render.com) → **New +** → **Web Service** וחבר את הריפו.
3. הגדר:
   - **Root Directory:** `yemot_server`
   - **Runtime:** `Python 3`
   - **Build Command:** `python3 --version`
   - **Start Command:** `python3 server.py`
   - **Health Check Path:** `/health`
4. הוסף משתני סביבה (**Environment Variables**):
   - `GEMINI_API_KEY` — מפתח ה-API שלך מ-Google AI Studio (אם לא מוגדר, השרת פועל במצב הדגמה).
   - `PUBLIC_BASE_URL` — כתובת השרת שלך ב-Render, לדוגמה: `https://geminiqin-yemot-server.onrender.com` (ללא `/` בסוף).

---

## הגדרת שלוחה `1/1` בימות המשיח (`ext.ini`)

בתיקיית השלוחה `1/1` במערכת ימות המשיח (לדוגמה בנתיב `/1/1/ext.ini`), הגדר:

```ini
type=api
api_link=https://YOUR-WORKER-OR-SERVER/yemot
api_add_0=dtmf_msg
```

> החלף את `YOUR-WORKER-OR-SERVER` בכתובת ה-Cloudflare Worker (או Render) שלך.

---

## הרצת בדיקות מקומית

```bash
python3 tests/test_roundtrip.py
```

## בניית ה-APK

הפעל את ה-Workflow **`Build GeminiQin KitKat APK`** בלשונית **Actions** ב-GitHub והורד את הארטיפקט **`GeminiQin-KitKat-APK`** (`app-debug.apk`).
