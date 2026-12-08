package com.geminiqin.app;

import android.content.Context;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.widget.TextView;

/**
 * TextView that renders text using the signature Gemini Mobile gradient
 * (#4285F4 -> #9B72CB -> #D96570) via LinearGradient Shader.
 */
public final class GradientTextView extends TextView {

    private static final int[] GEMINI_COLORS = new int[]{
            0xFF4285F4,
            0xFF9B72CB,
            0xFFD96570
    };

    public GradientTextView(Context context) {
        super(context);
    }

    public GradientTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public GradientTextView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        int width = right - left;
        if (width > 0) {
            getPaint().setShader(new LinearGradient(
                    0f, 0f, (float) width, 0f,
                    GEMINI_COLORS,
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
        }
    }
}
