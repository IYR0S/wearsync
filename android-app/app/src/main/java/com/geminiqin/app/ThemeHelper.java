package com.geminiqin.app;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;

/**
 * Authentic Gemini Mobile Dark & Light theme palette and rounded drawable factory
 * for Android 4.4.4 KitKat (API 19).
 */
public final class ThemeHelper {

    public final boolean dark;
    public final int bg;
    public final int surface;
    public final int surfacePressed;
    public final int userBubble;
    public final int userBubbleStroke;
    public final int divider;
    public final int textPrimary;
    public final int textSecondary;
    public final int textHint;
    public final int accent;
    public final int accentSoft;
    public final int focusRing;
    public final int sendIconFg;
    public final int recordRed;

    private ThemeHelper(boolean dark) {
        this.dark = dark;
        this.recordRed = 0xFFEA4335;
        if (dark) {
            this.bg = 0xFF131314;
            this.surface = 0xFF1E1F20;
            this.surfacePressed = 0xFF2B2D30;
            this.userBubble = 0xFF282A2C;
            this.userBubbleStroke = 0xFF3A3D42;
            this.divider = 0xFF2E3035;
            this.textPrimary = 0xFFE8EAED;
            this.textSecondary = 0xFF9AA0A6;
            this.textHint = 0xFF7A8087;
            this.accent = 0xFF8AB4F8;
            this.accentSoft = 0xFF24334A;
            this.focusRing = 0xFF8AB4F8;
            this.sendIconFg = 0xFF131314;
        } else {
            // Authentic Google Gemini Mobile Light Theme
            this.bg = 0xFFFFFFFF;
            this.surface = 0xFFF0F4F9;
            this.surfacePressed = 0xFFE2E9F3;
            this.userBubble = 0xFFE8F0FE;
            this.userBubbleStroke = 0xFFD2E3FC;
            this.divider = 0xFFDDE3EA;
            this.textPrimary = 0xFF1F1F1F;
            this.textSecondary = 0xFF5F6368;
            this.textHint = 0xFF747775;
            this.accent = 0xFF1A73E8;
            this.accentSoft = 0xFFD3E3FD;
            this.focusRing = 0xFF1A73E8;
            this.sendIconFg = 0xFFFFFFFF;
        }
    }

    public static ThemeHelper of(boolean dark) {
        return new ThemeHelper(dark);
    }

    public static int dp(Context ctx, float dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    public Drawable makePillBg(Context ctx, int fill, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (stroke != 0) {
            d.setStroke(Math.max(1, dp(ctx, 1f)), stroke);
        }
        return d;
    }

    public Drawable makeFocusablePill(Context ctx, int normalFill, int pressedFill, int stroke, float radiusDp) {
        int r = dp(ctx, radiusDp);
        int border = Math.max(1, dp(ctx, 1f));
        int focusW = Math.max(2, dp(ctx, 1.5f));

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setColor(pressedFill);
        focused.setCornerRadius(r);
        focused.setStroke(focusW, focusRing);

        GradientDrawable pressed = new GradientDrawable();
        pressed.setShape(GradientDrawable.RECTANGLE);
        pressed.setColor(pressedFill);
        pressed.setCornerRadius(r);
        if (stroke != 0) pressed.setStroke(border, stroke);

        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setColor(normalFill);
        normal.setCornerRadius(r);
        if (stroke != 0) normal.setStroke(border, stroke);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_selected}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public Drawable makeUserBubble(Context ctx) {
        float big = dp(ctx, 16f);
        float tight = dp(ctx, 4f);
        // RTL Hebrew: tighter top-right corner
        float[] radii = new float[]{big, big, tight, tight, big, big, big, big};
        int border = Math.max(1, dp(ctx, 1f));
        int focusW = Math.max(2, dp(ctx, 1.5f));

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setColor(userBubble);
        focused.setCornerRadii(radii);
        focused.setStroke(focusW, focusRing);

        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setColor(userBubble);
        normal.setCornerRadii(radii);
        normal.setStroke(border, userBubbleStroke);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public Drawable makeOvalButton(Context ctx, int normalFill, int pressedFill) {
        int focusW = Math.max(2, dp(ctx, 1.5f));

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.OVAL);
        focused.setColor(pressedFill);
        focused.setStroke(focusW, focusRing);

        GradientDrawable pressed = new GradientDrawable();
        pressed.setShape(GradientDrawable.OVAL);
        pressed.setColor(pressedFill);

        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.OVAL);
        normal.setColor(normalFill);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public Drawable makeHeroCallButton(Context ctx) {
        int r = dp(ctx, 18f);
        int border = Math.max(2, dp(ctx, 1.5f));

        GradientDrawable outer = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF4285F4, 0xFF9B72CB, 0xFFD96570});
        outer.setCornerRadius(r);

        GradientDrawable innerNormal = new GradientDrawable();
        innerNormal.setShape(GradientDrawable.RECTANGLE);
        innerNormal.setColor(dark ? 0xFF1A1D24 : 0xFFF4F8FF);
        innerNormal.setCornerRadius(Math.max(1, r - border));

        android.graphics.drawable.LayerDrawable normalLayer =
                new android.graphics.drawable.LayerDrawable(new Drawable[]{outer, innerNormal});
        normalLayer.setLayerInset(1, border, border, border, border);

        GradientDrawable focused = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF4285F4, 0xFF9B72CB, 0xFFD96570});
        focused.setCornerRadius(r);
        focused.setStroke(Math.max(2, dp(ctx, 2f)), dark ? 0xFFFFFFFF : 0xFF1F1F1F);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, focused);
        sld.addState(new int[]{}, normalLayer);
        return sld;
    }
}
