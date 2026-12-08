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
 * Draws crisp Settings gear, Microphone, pulsing Stop square, or Send arrow.
 */
public final class IconButtonView extends View {

    public static final int ICON_SETTINGS = 0;
    public static final int ICON_MIC = 1;
    public static final int ICON_STOP = 2;
    public static final int ICON_SEND = 3;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private int iconType = ICON_SEND;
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

    public void setIconType(int type) {
        this.iconType = type;
        if (type == ICON_STOP) {
            setBackgroundResource(R.drawable.bg_record_active);
            setPulsing(true);
        } else {
            setBackgroundResource(R.drawable.bg_icon_btn);
            setPulsing(false);
        }
        invalidate();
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
        float r = Math.min(w, h) * 0.30f;

        if (iconType == ICON_SETTINGS) {
            drawGear(canvas, cx, cy, r);
        } else if (iconType == ICON_MIC) {
            drawMic(canvas, cx, cy, r);
        } else if (iconType == ICON_STOP) {
            drawStop(canvas, cx, cy, r);
        } else {
            drawSend(canvas, cx, cy, r);
        }
    }

    private void drawGear(Canvas canvas, float cx, float cy, float r) {
        strokePaint.setColor(0xFF9AA0A6);
        strokePaint.setStrokeWidth(Math.max(2f, r * 0.28f));
        canvas.drawCircle(cx, cy, r * 0.55f, strokePaint);
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0);
            float x1 = cx + (float) Math.cos(ang) * (r * 0.72f);
            float y1 = cy + (float) Math.sin(ang) * (r * 0.72f);
            float x2 = cx + (float) Math.cos(ang) * (r * 1.05f);
            float y2 = cy + (float) Math.sin(ang) * (r * 1.05f);
            canvas.drawLine(x1, y1, x2, y2, strokePaint);
        }
    }

    private void drawMic(Canvas canvas, float cx, float cy, float r) {
        fillPaint.setColor(0xFFE3E3E3);
        strokePaint.setColor(0xFFE3E3E3);
        strokePaint.setStrokeWidth(Math.max(2f, r * 0.24f));

        // Capsule body
        float capW = r * 0.42f;
        float capTop = cy - r * 0.95f;
        float capBot = cy + r * 0.15f;
        rect.set(cx - capW, capTop, cx + capW, capBot);
        canvas.drawRoundRect(rect, capW, capW, fillPaint);

        // Cradle arc
        float arcR = r * 0.72f;
        rect.set(cx - arcR, cy - r * 0.45f, cx + arcR, cy + r * 0.55f);
        canvas.drawArc(rect, 0f, 180f, false, strokePaint);

        // Stem + base
        canvas.drawLine(cx, cy + r * 0.55f, cx, cy + r * 0.98f, strokePaint);
        canvas.drawLine(cx - r * 0.45f, cy + r * 0.98f, cx + r * 0.45f, cy + r * 0.98f, strokePaint);
    }

    private void drawStop(Canvas canvas, float cx, float cy, float r) {
        float scale = pulsing ? (0.85f + 0.18f * (float) Math.sin(pulsePhase)) : 1.0f;
        float half = r * 0.58f * scale;
        fillPaint.setColor(0xFFFFFFFF);
        rect.set(cx - half, cy - half, cx + half, cy + half);
        canvas.drawRoundRect(rect, half * 0.22f, half * 0.22f, fillPaint);
    }

    private void drawSend(Canvas canvas, float cx, float cy, float r) {
        // Point left for RTL Hebrew send direction (➤ mirrored)
        fillPaint.setColor(0xFF8AB4F8);
        path.reset();
        path.moveTo(cx - r * 0.95f, cy);
        path.lineTo(cx + r * 0.85f, cy - r * 0.82f);
        path.lineTo(cx + r * 0.45f, cy);
        path.lineTo(cx + r * 0.85f, cy + r * 0.82f);
        path.close();
        canvas.drawPath(path, fillPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(pulseTick);
        super.onDetachedFromWindow();
    }
}
