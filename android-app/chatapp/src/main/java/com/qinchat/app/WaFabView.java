package com.qinchat.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * Authentic WhatsApp Green Floating Action Button (FAB) drawn cleanly with Canvas
 * for Android 4.4.4 KitKat (zero <vector> dependencies, crisp D-pad focus ring).
 */
public final class WaFabView extends View {

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bubbleRect = new RectF();
    private final Path tailPath = new Path();

    private int fillColor = 0xFF25D366;

    public WaFabView(Context context) {
        super(context);
        init();
    }

    public WaFabView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public WaFabView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setClickable(true);
        setFocusable(true);
        bgPaint.setStyle(Paint.Style.FILL);
        iconPaint.setStyle(Paint.Style.FILL);
        iconPaint.setColor(0xFFFFFFFF);
        focusPaint.setStyle(Paint.Style.STROKE);
        focusPaint.setColor(0xFFFFFFFF);
    }

    public void setFillColor(int color) {
        this.fillColor = color;
        invalidate();
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float r = Math.min(w, h) * 0.46f;

        bgPaint.setColor(fillColor);
        canvas.drawCircle(cx, cy, r, bgPaint);

        if (isFocused() || isPressed()) {
            focusPaint.setStrokeWidth(Math.max(2f, r * 0.11f));
            canvas.drawCircle(cx, cy, r - focusPaint.getStrokeWidth() * 0.5f, focusPaint);
        }

        // Authentic WhatsApp rounded chat-bubble icon inside the FAB
        float bw = r * 0.98f;
        float bh = r * 0.72f;
        float left = cx - bw * 0.5f;
        float top = cy - bh * 0.54f;
        bubbleRect.set(left, top, left + bw, top + bh);
        float cr = bh * 0.28f;
        canvas.drawRoundRect(bubbleRect, cr, cr, iconPaint);

        // Little bottom-right bubble tail
        tailPath.reset();
        tailPath.moveTo(left + bw * 0.65f, top + bh - 1f);
        tailPath.lineTo(left + bw * 0.90f, top + bh + r * 0.22f);
        tailPath.lineTo(left + bw * 0.88f, top + bh - 2f);
        tailPath.close();
        canvas.drawPath(tailPath, iconPaint);

        // Two subtle message lines inside bubble
        Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        linePaint.setColor(fillColor);
        linePaint.setStrokeWidth(Math.max(1.5f, r * 0.085f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        float padX = bw * 0.22f;
        float y1 = top + bh * 0.36f;
        float y2 = top + bh * 0.64f;
        canvas.drawLine(left + padX, y1, left + bw - padX, y1, linePaint);
        canvas.drawLine(left + padX * 1.4f, y2, left + bw - padX, y2, linePaint);
    }
}
