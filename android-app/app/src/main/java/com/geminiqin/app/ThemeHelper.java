package com.geminiqin.app;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

/**
 * Authentic December 2026 Gemini Hydrogen Theme System matching the user's reference UI:
 *   - Light Mode: Luminous white canvas with soft radial sky-blue aura (#D6EBFF -> #F2F8FF -> #FFFFFF),
 *                 floating pure-white 26dp pill input with hairline border, crisp dark typography (#1F1F1F).
 *   - Dark Mode:  Deep obsidian canvas (#080A0F) with subtle midnight-blue radial aura (#13213A),
 *                 elevated graphite 26dp pill input (#1B1E26), crisp light typography (#F1F3F4).
 */
public final class ThemeHelper {

    public final boolean dark;
    public final int bg;
    public final int glowCenter;
    public final int glowMid;
    public final int glowEdge;
    public final int surface;
    public final int surfaceElevated;
    public final int surfacePressed;
    public final int userBubble;
    public final int userBubbleStroke;
    public final int aiCardBg;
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
            this.bg = 0xFF080A0F;
            this.glowCenter = 0xFF14233D;
            this.glowMid = 0xFF0D1320;
            this.glowEdge = 0xFF080A0F;
            this.surface = 0xFF161920;
            this.surfaceElevated = 0xFF1C2029;
            this.surfacePressed = 0xFF282E3B;
            this.userBubble = 0xFF233044;
            this.userBubbleStroke = 0xFF334766;
            this.aiCardBg = 0xCC161A22;
            this.divider = 0xFF2A313E;
            this.textPrimary = 0xFFF2F4F8;
            this.textSecondary = 0xFF9AA4B2;
            this.textHint = 0xFF7D8796;
            this.accent = 0xFF8AB4F8;
            this.accentSoft = 0xFF1E2D45;
            this.focusRing = 0xFF8AB4F8;
            this.sendIconFg = 0xFF062E6F;
            this.micBg = 0xFF262B36;
        } else {
            // Exact match to December 2026 Gemini Hydrogen Light screenshot
            this.bg = 0xFFFFFFFF;
            this.glowCenter = 0xFFD5EAFF;
            this.glowMid = 0xFFEEF6FF;
            this.glowEdge = 0xFFFFFFFF;
            this.surface = 0xFFFFFFFF;
            this.surfaceElevated = 0xFFFFFFFF;
            this.surfacePressed = 0xFFE8F1FC;
            this.userBubble = 0xFFDCEBFF;
            this.userBubbleStroke = 0xFFC2DCFC;
            this.aiCardBg = 0xEBFFFFFF;
            this.divider = 0xFFD7E3F1;
            this.textPrimary = 0xFF1F1F1F;
            this.textSecondary = 0xFF5F6368;
            this.textHint = 0xFF747775;
            this.accent = 0xFF1A73E8;
            this.accentSoft = 0xFFD8E8FD;
            this.focusRing = 0xFF1A73E8;
            this.sendIconFg = 0xFFFFFFFF;
            this.micBg = 0xFFF1F5FB;
        }
    }

    public static ThemeHelper of(boolean dark) {
        return new ThemeHelper(dark);
    }

    public static int dp(Context ctx, float dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    /**
     * Soft radial sky-blue ambient glow matching the Hydrogen reference screenshot.
     */
    public Drawable makeAmbientCanvas(Context ctx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        gd.setColors(new int[]{glowCenter, glowMid, glowEdge});
        gd.setGradientCenter(0.5f, 0.52f);
        gd.setGradientRadius(dp(ctx, 195f));
        return gd;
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

    public Drawable makeFloatingInputSheet(Context ctx) {
        int r = dp(ctx, 24f);
        int border = Math.max(1, dp(ctx, 1.2f));
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(surfaceElevated);
        d.setCornerRadius(r);
        d.setStroke(border, divider);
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
        float tight = dp(ctx, 5f);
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

    public Drawable makeAiBubble(Context ctx) {
        return makeFocusablePill(ctx, aiCardBg, surfacePressed, divider, 16f);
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
        inner.setColor(dark ? 0xFF141824 : 0xFFFFFFFF);
        inner.setCornerRadius(Math.max(1, r - border));

        LayerDrawable layer = new LayerDrawable(new Drawable[]{outer, inner});
        layer.setLayerInset(1, border, border, border, border);
        return layer;
    }
}
