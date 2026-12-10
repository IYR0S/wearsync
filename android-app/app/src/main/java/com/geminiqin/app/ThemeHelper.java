package com.geminiqin.app;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

/**
 * Authentic 2025/2026 Google Gemini Mobile Android Theme System:
 *   - Dark Mode: True AMOLED black (#000000) canvas + elevated graphite (#1B1C1F) prompt sheet & pills
 *   - Light Mode: Signature Gemini soft bluish-gray (#F0F4F9) canvas + crisp pure white (#FFFFFF) cards
 */
public final class ThemeHelper {

    public final boolean dark;
    public final int bg;
    public final int surface;
    public final int surfaceElevated;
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
    public final int micBg;
    public final int recordRed;

    private ThemeHelper(boolean dark) {
        this.dark = dark;
        this.recordRed = 0xFFEA4335;
        if (dark) {
            // Latest Gemini Android True-Black AMOLED Dark Theme
            this.bg = 0xFF000000;
            this.surface = 0xFF161719;
            this.surfaceElevated = 0xFF1E1F22;
            this.surfacePressed = 0xFF2B2D31;
            this.userBubble = 0xFF282A2E;
            this.userBubbleStroke = 0xFF35383E;
            this.divider = 0xFF292B2F;
            this.textPrimary = 0xFFF1F3F4;
            this.textSecondary = 0xFF9AA0A6;
            this.textHint = 0xFF80868B;
            this.accent = 0xFF8AB4F8;
            this.accentSoft = 0xFF1E2B3D;
            this.focusRing = 0xFF8AB4F8;
            this.sendIconFg = 0xFF062E6F;
            this.micBg = 0xFF282A2E;
        } else {
            // Latest Gemini Android Soft Bluish-Gray Light Theme
            this.bg = 0xFFF0F4F9;
            this.surface = 0xFFFFFFFF;
            this.surfaceElevated = 0xFFFFFFFF;
            this.surfacePressed = 0xFFE3EAF4;
            this.userBubble = 0xFFDCE8FC;
            this.userBubbleStroke = 0xFFC5DAF9;
            this.divider = 0xFFDCE3ED;
            this.textPrimary = 0xFF1F1F1F;
            this.textSecondary = 0xFF5F6368;
            this.textHint = 0xFF747775;
            this.accent = 0xFF1A73E8;
            this.accentSoft = 0xFFD3E3FD;
            this.focusRing = 0xFF1A73E8;
            this.sendIconFg = 0xFFFFFFFF;
            this.micBg = 0xFFE9EEF6;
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
        float big = dp(ctx, 18f);
        float tight = dp(ctx, 4f);
        // RTL Hebrew: tighter top-right corner like real Gemini Mobile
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

    public Drawable makeLiveBannerBg(Context ctx) {
        int r = dp(ctx, 16f);
        int border = Math.max(2, dp(ctx, 1.5f));

        GradientDrawable outer = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF4285F4, 0xFF9B72CB, 0xFFD96570});
        outer.setCornerRadius(r);

        GradientDrawable inner = new GradientDrawable();
        inner.setShape(GradientDrawable.RECTANGLE);
        inner.setColor(dark ? 0xFF141720 : 0xFFFFFFFF);
        inner.setCornerRadius(Math.max(1, r - border));

        LayerDrawable layer = new LayerDrawable(new Drawable[]{outer, inner});
        layer.setLayerInset(1, border, border, border, border);
        return layer;
    }
}
