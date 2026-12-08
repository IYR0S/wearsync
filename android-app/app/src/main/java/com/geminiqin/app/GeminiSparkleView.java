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
 * Custom Canvas 4-point Gemini Sparkle logo with authentic blue-to-purple-to-coral gradient.
 * Works natively on Android 4.4.4 KitKat (API 19) with zero VectorDrawable compatibility issues.
 */
public class GeminiSparkleView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private float pulsePhase = 0f;
    private boolean animating = false;

    private final Runnable pulseTicker = new Runnable() {
        @Override
        public void run() {
            if (!animating) {
                return;
            }
            pulsePhase += 0.14f;
            if (pulsePhase > (float) (Math.PI * 2.0)) {
                pulsePhase -= (float) (Math.PI * 2.0);
            }
            invalidate();
            postDelayed(this, 45);
        }
    };

    public GeminiSparkleView(Context context) {
        super(context);
    }

    public GeminiSparkleView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public GeminiSparkleView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setAnimating(boolean active) {
        if (this.animating == active) {
            return;
        }
        this.animating = active;
        removeCallbacks(pulseTicker);
        if (active) {
            post(pulseTicker);
        } else {
            pulsePhase = 0f;
            invalidate();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            LinearGradient gradient = new LinearGradient(
                    0, 0, w, h,
                    new int[]{0xFF4285F4, 0xFF9B72CB, 0xFFD96570},
                    new float[]{0.0f, 0.55f, 1.0f},
                    Shader.TileMode.CLAMP
            );
            paint.setShader(gradient);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) {
            return;
        }

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float scale = animating ? (0.86f + 0.14f * (float) Math.sin(pulsePhase)) : 1.0f;
        float r = Math.min(w, h) * 0.46f * scale;
        float c = r * 0.18f; // sharp inward control curve for the signature 4-point Gemini star

        path.reset();
        path.moveTo(cx, cy - r);
        path.quadTo(cx + c, cy - c, cx + r, cy);
        path.quadTo(cx + c, cy + c, cx, cy + r);
        path.quadTo(cx - c, cy + c, cx - r, cy);
        path.quadTo(cx - c, cy - c, cx, cy - r);
        path.close();

        canvas.drawPath(path, paint);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(pulseTicker);
    }
}
