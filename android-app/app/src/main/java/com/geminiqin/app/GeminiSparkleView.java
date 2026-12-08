package com.geminiqin.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * Custom Canvas 4-point Gemini Sparkle view with authentic Gemini gradient
 * (#4285F4 -> #9B72CB -> #D96570) and smooth pulse/rotation animation while
 * calling or decoding. Zero vector XML drawables (100% KitKat API 19 native).
 */
public final class GeminiSparkleView extends View {

    private static final int[] GEMINI_COLORS = new int[]{
            0xFF4285F4, // Blue
            0xFF9B72CB, // Purple
            0xFFD96570  // Coral
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path starPath = new Path();

    private boolean animating = false;
    private float phase = 0f;

    private final Runnable animTick = new Runnable() {
        @Override
        public void run() {
            if (!animating) {
                return;
            }
            phase += 0.12f;
            if (phase > (float) (Math.PI * 2.0)) {
                phase -= (float) (Math.PI * 2.0);
            }
            invalidate();
            postDelayed(this, 40L);
        }
    };

    public GeminiSparkleView(Context context) {
        super(context);
        init();
    }

    public GeminiSparkleView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public GeminiSparkleView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        paint.setStyle(Paint.Style.FILL);
    }

    public void setAnimating(boolean active) {
        if (this.animating == active) {
            return;
        }
        this.animating = active;
        removeCallbacks(animTick);
        if (active) {
            post(animTick);
        } else {
            phase = 0f;
            invalidate();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            paint.setShader(new LinearGradient(
                    0f, 0f, (float) w, (float) h,
                    GEMINI_COLORS,
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
            rebuildStarPath(w, h);
        }
    }

    private void rebuildStarPath(int w, int h) {
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float r = Math.min(w, h) * 0.48f;
        float ctrl = r * 0.14f;

        starPath.reset();
        // Top point
        starPath.moveTo(cx, cy - r);
        // Curve to right point
        starPath.quadTo(cx + ctrl, cy - ctrl, cx + r, cy);
        // Curve to bottom point
        starPath.quadTo(cx + ctrl, cy + ctrl, cx, cy + r);
        // Curve to left point
        starPath.quadTo(cx - ctrl, cy + ctrl, cx - r, cy);
        // Curve back to top point
        starPath.quadTo(cx - ctrl, cy - ctrl, cx, cy - r);
        starPath.close();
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

        canvas.save();
        if (animating) {
            float scale = 0.88f + 0.14f * (float) Math.sin(phase);
            float degrees = (phase / (float) (Math.PI * 2.0)) * 90f;
            canvas.scale(scale, scale, cx, cy);
            canvas.rotate(degrees, cx, cy);
        }
        canvas.drawPath(starPath, paint);
        canvas.restore();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(animTick);
        super.onDetachedFromWindow();
    }
}
