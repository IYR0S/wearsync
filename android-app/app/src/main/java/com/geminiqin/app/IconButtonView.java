package com.geminiqin.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * Custom Canvas icon button for KitKat API 19 (no vector XML drawables).
 * Supports Light & Dark themes and draws Settings gear, Sun/Moon theme toggle,
 * Microphone, pulsing red Stop square, and Gemini accent Send arrow.
 */
public final class IconButtonView extends View {

    public static final int ICON_SETTINGS = 0;
    public static final int ICON_MIC = 1;
    public static final int ICON_STOP = 2;
    public static final int ICON_SEND = 3;
    public static final int ICON_SUN = 4;
    public static final int ICON_MOON = 5;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        float r = Math.min(w, h) * 0.28f;

        if (iconType == ICON_SETTINGS) {
            drawGear(canvas, cx, cy, r);
        } else if (iconType == ICON_MIC) {
            drawMic(canvas, cx, cy, r);
        } else if (iconType == ICON_STOP) {
            drawStop(canvas, cx, cy, r);
        } else if (iconType == ICON_SUN) {
            drawSun(canvas, cx, cy, r);
        } else if (iconType == ICON_MOON) {
            drawMoon(canvas, cx, cy, r);
        } else {
            drawSend(canvas, cx, cy, r);
        }
    }

    private void drawGear(Canvas canvas, float cx, float cy, float r) {
        strokePaint.setColor(theme.textSecondary);
        strokePaint.setStrokeWidth(Math.max(2f, r * 0.26f));
        canvas.drawCircle(cx, cy, r * 0.52f, strokePaint);
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0);
            float x1 = cx + (float) Math.cos(ang) * (r * 0.72f);
            float y1 = cy + (float) Math.sin(ang) * (r * 0.72f);
            float x2 = cx + (float) Math.cos(ang) * (r * 1.05f);
            float y2 = cy + (float) Math.sin(ang) * (r * 1.05f);
            canvas.drawLine(x1, y1, x2, y2, strokePaint);
        }
    }

    private void drawSun(Canvas canvas, float cx, float cy, float r) {
        fillPaint.setColor(0xFFFBBF24);
        strokePaint.setColor(0xFFFBBF24);
        strokePaint.setStrokeWidth(Math.max(1.8f, r * 0.24f));
        canvas.drawCircle(cx, cy, r * 0.46f, fillPaint);
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0);
            float x1 = cx + (float) Math.cos(ang) * (r * 0.72f);
            float y1 = cy + (float) Math.sin(ang) * (r * 0.72f);
            float x2 = cx + (float) Math.cos(ang) * (r * 1.05f);
            float y2 = cy + (float) Math.sin(ang) * (r * 1.05f);
            canvas.drawLine(x1, y1, x2, y2, strokePaint);
        }
    }

    private void drawMoon(Canvas canvas, float cx, float cy, float r) {
        // Crisp crescent moon using two overlapping arcs
        strokePaint.setColor(theme.accent);
        strokePaint.setStrokeWidth(Math.max(2.2f, r * 0.30f));
        rect.set(cx - r * 0.78f, cy - r * 0.78f, cx + r * 0.78f, cy + r * 0.78f);
        canvas.drawArc(rect, 35f, 240f, false, strokePaint);
    }

    private void drawMic(Canvas canvas, float cx, float cy, float r) {
        fillPaint.setColor(theme.textPrimary);
        strokePaint.setColor(theme.textPrimary);
        strokePaint.setStrokeWidth(Math.max(2f, r * 0.24f));

        float capW = r * 0.40f;
        float capTop = cy - r * 0.92f;
        float capBot = cy + r * 0.14f;
        rect.set(cx - capW, capTop, cx + capW, capBot);
        canvas.drawRoundRect(rect, capW, capW, fillPaint);

        float arcR = r * 0.70f;
        rect.set(cx - arcR, cy - r * 0.42f, cx + arcR, cy + r * 0.54f);
        canvas.drawArc(rect, 0f, 180f, false, strokePaint);

        canvas.drawLine(cx, cy + r * 0.54f, cx, cy + r * 0.96f, strokePaint);
        canvas.drawLine(cx - r * 0.44f, cy + r * 0.96f, cx + r * 0.44f, cy + r * 0.96f, strokePaint);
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
        path.moveTo(cx - r * 0.85f, cy);
        path.lineTo(cx + r * 0.75f, cy - r * 0.74f);
        path.lineTo(cx + r * 0.40f, cy);
        path.lineTo(cx + r * 0.75f, cy + r * 0.74f);
        path.close();
        canvas.drawPath(path, fillPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(pulseTick);
        super.onDetachedFromWindow();
    }
}
