package com.geminiqin.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * Custom Canvas icon button for Android 4.4.4 KitKat (zero vector XML).
 * Matches latest 2025/2026 Gemini Android icons:
 *   - ICON_MENU (3-line minimal hamburger)
 *   - ICON_NEW_CHAT (compose square + pencil)
 *   - ICON_SUN / ICON_MOON (Light/Dark toggle)
 *   - ICON_MIC (circular mic pill like Gemini 2025/2026)
 *   - ICON_LIVE_WAVE (signature Gemini Live 3-bar waveform + mini sparkle!)
 *   - ICON_SEND (accent circle send arrow)
 *   - ICON_STOP (pulsing red stop square during active call)
 */
public final class IconButtonView extends View {

    public static final int ICON_MENU = 0;
    public static final int ICON_MIC = 1;
    public static final int ICON_STOP = 2;
    public static final int ICON_SEND = 3;
    public static final int ICON_SUN = 4;
    public static final int ICON_MOON = 5;
    public static final int ICON_NEW_CHAT = 6;
    public static final int ICON_LIVE_WAVE = 7;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gradPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private int iconType = ICON_SEND;
    private ThemeHelper theme = ThemeHelper.of(true);
    private boolean pulsing = false;
    private float pulsePhase = 0f;

    private final Runnable pulseTick = new Runnable() {
        @Override
        public void run() {
            if (!pulsing) {
                return;
            }
            pulsePhase += 0.25f;
            if (pulsePhase > (float) (Math.PI * 2.0)) {
                pulsePhase -= (float) (Math.PI * 2.0);
            }
            invalidate();
            postDelayed(this, 60L);
        }
    };

    public IconButtonView(Context context) {
        super(context);
        init();
    }

    public IconButtonView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public IconButtonView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        gradPaint.setStyle(Paint.Style.FILL);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            gradPaint.setShader(new LinearGradient(
                    0f, 0f, (float) w, (float) h,
                    new int[]{0xFF4285F4, 0xFF9B72CB, 0xFFD96570},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
        }
    }

    public void applyTheme(ThemeHelper theme) {
        this.theme = theme;
        refreshBackground();
        invalidate();
    }

    public void setIconType(int type) {
        this.iconType = type;
        setPulsing(type == ICON_STOP);
        refreshBackground();
        invalidate();
    }

    private void refreshBackground() {
        if (iconType == ICON_STOP) {
            setBackground(theme.makeOvalButton(getContext(), theme.recordRed, 0xFFB3261E));
        } else if (iconType == ICON_SEND) {
            setBackground(theme.makeOvalButton(getContext(), theme.accent, theme.accent));
        } else if (iconType == ICON_MIC) {
            setBackground(theme.makeOvalButton(getContext(), theme.micBg, theme.surfacePressed));
        } else if (iconType == ICON_LIVE_WAVE) {
            setBackground(theme.makeOvalButton(getContext(), theme.accentSoft, theme.surfacePressed));
        } else {
            setBackground(theme.makeOvalButton(getContext(), 0x00000000, theme.surfacePressed));
        }
    }

    private void setPulsing(boolean active) {
        if (this.pulsing == active) {
            return;
        }
        this.pulsing = active;
        removeCallbacks(pulseTick);
        if (active) {
            post(pulseTick);
        } else {
            pulsePhase = 0f;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float r = Math.min(w, h) * 0.27f;

        switch (iconType) {
            case ICON_MENU:
                drawMenu(canvas, cx, cy, r);
                break;
            case ICON_NEW_CHAT:
                drawNewChat(canvas, cx, cy, r);
                break;
            case ICON_MIC:
                drawMic(canvas, cx, cy, r);
                break;
            case ICON_LIVE_WAVE:
                drawLiveWave(canvas, cx, cy, r);
                break;
            case ICON_STOP:
                drawStop(canvas, cx, cy, r);
                break;
            case ICON_SUN:
                drawSun(canvas, cx, cy, r);
                break;
            case ICON_MOON:
                drawMoon(canvas, cx, cy, r);
                break;
            default:
                drawSend(canvas, cx, cy, r);
                break;
        }
    }

    private void drawMenu(Canvas canvas, float cx, float cy, float r) {
        strokePaint.setColor(theme.textSecondary);
        strokePaint.setStrokeWidth(Math.max(2f, r * 0.24f));
        float halfW = r * 0.95f;
        float dy = r * 0.58f;
        canvas.drawLine(cx - halfW, cy - dy, cx + halfW, cy - dy, strokePaint);
        canvas.drawLine(cx - halfW, cy, cx + halfW, cy, strokePaint);
        canvas.drawLine(cx - halfW, cy + dy, cx + halfW, cy + dy, strokePaint);
    }

    private void drawNewChat(Canvas canvas, float cx, float cy, float r) {
        strokePaint.setColor(theme.textSecondary);
        strokePaint.setStrokeWidth(Math.max(1.8f, r * 0.22f));
        // Rounded square frame with open top-right corner + compose stroke
        float s = r * 0.78f;
        rect.set(cx - s, cy - s, cx + s, cy + s);
        canvas.drawRoundRect(rect, r * 0.26f, r * 0.26f, strokePaint);
        // Plus inside compose box
        float p = r * 0.36f;
        canvas.drawLine(cx - p, cy, cx + p, cy, strokePaint);
        canvas.drawLine(cx, cy - p, cx, cy + p, strokePaint);
    }

    private void drawSun(Canvas canvas, float cx, float cy, float r) {
        fillPaint.setColor(0xFFFBBF24);
        strokePaint.setColor(0xFFFBBF24);
        strokePaint.setStrokeWidth(Math.max(1.8f, r * 0.22f));
        canvas.drawCircle(cx, cy, r * 0.44f, fillPaint);
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0);
            float x1 = cx + (float) Math.cos(ang) * (r * 0.70f);
            float y1 = cy + (float) Math.sin(ang) * (r * 0.70f);
            float x2 = cx + (float) Math.cos(ang) * (r * 1.02f);
            float y2 = cy + (float) Math.sin(ang) * (r * 1.02f);
            canvas.drawLine(x1, y1, x2, y2, strokePaint);
        }
    }

    private void drawMoon(Canvas canvas, float cx, float cy, float r) {
        strokePaint.setColor(theme.accent);
        strokePaint.setStrokeWidth(Math.max(2.2f, r * 0.28f));
        rect.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f);
        canvas.drawArc(rect, 35f, 240f, false, strokePaint);
    }

    private void drawMic(Canvas canvas, float cx, float cy, float r) {
        fillPaint.setColor(theme.textPrimary);
        strokePaint.setColor(theme.textPrimary);
        strokePaint.setStrokeWidth(Math.max(1.9f, r * 0.22f));

        float capW = r * 0.38f;
        float capTop = cy - r * 0.90f;
        float capBot = cy + r * 0.14f;
        rect.set(cx - capW, capTop, cx + capW, capBot);
        canvas.drawRoundRect(rect, capW, capW, fillPaint);

        float arcR = r * 0.68f;
        rect.set(cx - arcR, cy - r * 0.40f, cx + arcR, cy + r * 0.52f);
        canvas.drawArc(rect, 0f, 180f, false, strokePaint);

        canvas.drawLine(cx, cy + r * 0.52f, cx, cy + r * 0.94f, strokePaint);
        canvas.drawLine(cx - r * 0.42f, cy + r * 0.94f, cx + r * 0.42f, cy + r * 0.94f, strokePaint);
    }

    /**
     * Signature Gemini Live icon: 3 vertical soundwave bars + tiny 4-point sparkle.
     */
    private void drawLiveWave(Canvas canvas, float cx, float cy, float r) {
        float barW = Math.max(2.4f, r * 0.26f);
        float halfW = barW * 0.5f;
        float gap = r * 0.54f;

        // Left bar (medium)
        rect.set(cx - gap - halfW, cy - r * 0.44f, cx - gap + halfW, cy + r * 0.44f);
        canvas.drawRoundRect(rect, halfW, halfW, gradPaint);

        // Center bar (tall)
        rect.set(cx - halfW, cy - r * 0.85f, cx + halfW, cy + r * 0.85f);
        canvas.drawRoundRect(rect, halfW, halfW, gradPaint);

        // Right bar (lower)
        rect.set(cx + gap - halfW, cy - r * 0.18f, cx + gap + halfW, cy + r * 0.52f);
        canvas.drawRoundRect(rect, halfW, halfW, gradPaint);

        // Tiny Gemini sparkle at top-right
        float sx = cx + gap;
        float sy = cy - r * 0.72f;
        float sr = r * 0.34f;
        path.reset();
        path.moveTo(sx, sy - sr);
        path.quadTo(sx, sy, sx + sr, sy);
        path.quadTo(sx, sy, sx, sy + sr);
        path.quadTo(sx, sy, sx - sr, sy);
        path.quadTo(sx, sy, sx, sy - sr);
        path.close();
        canvas.drawPath(path, gradPaint);
    }

    private void drawStop(Canvas canvas, float cx, float cy, float r) {
        float scale = pulsing ? (0.85f + 0.18f * (float) Math.sin(pulsePhase)) : 1.0f;
        float half = r * 0.56f * scale;
        fillPaint.setColor(0xFFFFFFFF);
        rect.set(cx - half, cy - half, cx + half, cy + half);
        canvas.drawRoundRect(rect, half * 0.22f, half * 0.22f, fillPaint);
    }

    private void drawSend(Canvas canvas, float cx, float cy, float r) {
        fillPaint.setColor(theme.sendIconFg);
        path.reset();
        path.moveTo(cx - r * 0.82f, cy);
        path.lineTo(cx + r * 0.72f, cy - r * 0.70f);
        path.lineTo(cx + r * 0.38f, cy);
        path.lineTo(cx + r * 0.72f, cy + r * 0.70f);
        path.close();
        canvas.drawPath(path, fillPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(pulseTick);
        super.onDetachedFromWindow();
    }
}
