package com.qinchat.app;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;

/**
 * Authentic WhatsApp Light & Dark Palette + KitKat (API 19) Programmatic Drawables.
 * Zero <vector> dependencies; crisp D-Pad focus rings for Xiaomi Qin 1s+ keypad navigation.
 */
public final class WaTheme {

    public final boolean dark;
    public final int headerBg;
    public final int headerText;
    public final int headerSubtext;
    public final int wallpaperBg;
    public final int listBg;
    public final int rowBg;
    public final int rowFocusBg;
    public final int outBubbleBg;
    public final int inBubbleBg;
    public final int textPrimary;
    public final int textSecondary;
    public final int textTime;
    public final int accentGreen;
    public final int unreadBadgeBg;
    public final int unreadBadgeText;
    public final int tickSent;
    public final int tickDelivered;
    public final int tickFailed;
    public final int inputBarBg;
    public final int inputPillBg;
    public final int divider;
    public final int focusStroke;
    public final int statusBannerBg;
    public final int avatarBg;
    public final int avatarText;

    private static final WaTheme LIGHT = new WaTheme(
            false,
            0xFF075E54, // headerBg (WhatsApp Teal)
            0xFFFFFFFF, // headerText
            0xFFD0ECE8, // headerSubtext
            0xFFECE5DD, // wallpaperBg (WhatsApp warm beige)
            0xFFFFFFFF, // listBg
            0xFFFFFFFF, // rowBg
            0xFFE7F5EE, // rowFocusBg
            0xFFDCF8C6, // outBubbleBg (WhatsApp light green)
            0xFFFFFFFF, // inBubbleBg
            0xFF111B21, // textPrimary
            0xFF667781, // textSecondary
            0xFF667781, // textTime
            0xFF25D366, // accentGreen
            0xFF25D366, // unreadBadgeBg
            0xFFFFFFFF, // unreadBadgeText
            0xFF8696A0, // tickSent
            0xFF34B7F1, // tickDelivered (WhatsApp blue ticks)
            0xFFD93025, // tickFailed
            0xFFECE5DD, // inputBarBg
            0xFFFFFFFF, // inputPillBg
            0xFFE2E6E9, // divider
            0xFF075E54, // focusStroke
            0xFFE1F3EA, // statusBannerBg
            0xFF128C7E, // avatarBg
            0xFFFFFFFF  // avatarText
    );

    private static final WaTheme DARK = new WaTheme(
            true,
            0xFF1F2C34, // headerBg
            0xFFE9EDEF, // headerText
            0xFF8696A0, // headerSubtext
            0xFF0B141A, // wallpaperBg (WhatsApp dark wallpaper)
            0xFF111B21, // listBg
            0xFF111B21, // rowBg
            0xFF1D2B34, // rowFocusBg
            0xFF005C4B, // outBubbleBg (WhatsApp dark green)
            0xFF202C33, // inBubbleBg
            0xFFE9EDEF, // textPrimary
            0xFF8696A0, // textSecondary
            0xFF99AEB9, // textTime
            0xFF00A884, // accentGreen
            0xFF00A884, // unreadBadgeBg
            0xFF0B141A, // unreadBadgeText
            0xFF8696A0, // tickSent
            0xFF53BDEB, // tickDelivered
            0xFFF28B82, // tickFailed
            0xFF0B141A, // inputBarBg
            0xFF2A3942, // inputPillBg
            0xFF222E35, // divider
            0xFF00A884, // focusStroke
            0xFF182229, // statusBannerBg
            0xFF00A884, // avatarBg
            0xFF0B141A  // avatarText
    );

    private WaTheme(
            boolean dark, int headerBg, int headerText, int headerSubtext,
            int wallpaperBg, int listBg, int rowBg, int rowFocusBg,
            int outBubbleBg, int inBubbleBg, int textPrimary, int textSecondary, int textTime,
            int accentGreen, int unreadBadgeBg, int unreadBadgeText,
            int tickSent, int tickDelivered, int tickFailed,
            int inputBarBg, int inputPillBg, int divider, int focusStroke,
            int statusBannerBg, int avatarBg, int avatarText) {
        this.dark = dark;
        this.headerBg = headerBg;
        this.headerText = headerText;
        this.headerSubtext = headerSubtext;
        this.wallpaperBg = wallpaperBg;
        this.listBg = listBg;
        this.rowBg = rowBg;
        this.rowFocusBg = rowFocusBg;
        this.outBubbleBg = outBubbleBg;
        this.inBubbleBg = inBubbleBg;
        this.textPrimary = textPrimary;
        this.textSecondary = textSecondary;
        this.textTime = textTime;
        this.accentGreen = accentGreen;
        this.unreadBadgeBg = unreadBadgeBg;
        this.unreadBadgeText = unreadBadgeText;
        this.tickSent = tickSent;
        this.tickDelivered = tickDelivered;
        this.tickFailed = tickFailed;
        this.inputBarBg = inputBarBg;
        this.inputPillBg = inputPillBg;
        this.divider = divider;
        this.focusStroke = focusStroke;
        this.statusBannerBg = statusBannerBg;
        this.avatarBg = avatarBg;
        this.avatarText = avatarText;
    }

    private static final int[] AVATAR_PALETTE = new int[]{
            0xFF128C7E, // WhatsApp teal
            0xFF00A884, // Emerald
            0xFF1E88E5, // Sky blue
            0xFF7E57C2, // Violet
            0xFFEF6C00, // Warm amber
            0xFFD81B60, // Rose
            0xFF00897B, // Deep teal
            0xFF5C6BC0  // Indigo
    };

    public static int avatarColorFor(String key) {
        if (key == null || key.isEmpty()) return AVATAR_PALETTE[0];
        return AVATAR_PALETTE[Math.abs(key.hashCode()) % AVATAR_PALETTE.length];
    }

    public static WaTheme of(boolean dark) {
        return dark ? DARK : LIGHT;
    }

    public static int dp(Context ctx, int dp) {
        float density = ctx.getResources().getDisplayMetrics().density;
        return Math.max(1, Math.round(dp * density));
    }

    public static float dpF(Context ctx, float dp) {
        return dp * ctx.getResources().getDisplayMetrics().density;
    }

    public Drawable makePill(Context ctx, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fillColor);
        d.setCornerRadius(dpF(ctx, radiusDp));
        if (strokeColor != 0) {
            d.setStroke(dp(ctx, 1), strokeColor);
        }
        return d;
    }

    public Drawable makeCircle(Context ctx, int fillColor) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fillColor);
        return d;
    }

    public Drawable makeFocusablePill(Context ctx, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setColor(fillColor);
        normal.setCornerRadius(dpF(ctx, radiusDp));
        if (strokeColor != 0) {
            normal.setStroke(dp(ctx, 1), strokeColor);
        }

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setColor(fillColor);
        focused.setCornerRadius(dpF(ctx, radiusDp));
        focused.setStroke(dp(ctx, 2), focusStroke);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public Drawable makeFocusableCircle(Context ctx, int fillColor) {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.OVAL);
        normal.setColor(fillColor);

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.OVAL);
        focused.setColor(fillColor);
        focused.setStroke(dp(ctx, 2), 0xFFFFFFFF);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public Drawable makeHeaderActionBg(Context ctx) {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setColor(0x00000000);
        normal.setCornerRadius(dpF(ctx, 14f));

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setColor(0x33FFFFFF);
        focused.setCornerRadius(dpF(ctx, 14f));
        focused.setStroke(dp(ctx, 1), 0xFFFFFFFF);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public Drawable makeBubble(Context ctx, boolean outgoing) {
        float r = dpF(ctx, 11f);
        float tail = dpF(ctx, 2.5f);
        // RTL: outgoing is right-aligned (tight top-right); incoming is left-aligned (tight top-left)
        float[] radii = outgoing
                ? new float[]{r, r, tail, tail, r, r, r, r}
                : new float[]{tail, tail, r, r, r, r, r, r};

        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setColor(outgoing ? outBubbleBg : inBubbleBg);
        normal.setCornerRadii(radii);
        if (!dark && !outgoing) {
            normal.setStroke(dp(ctx, 1), 0xFFD9D5CE);
        }

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setColor(outgoing ? outBubbleBg : inBubbleBg);
        focused.setCornerRadii(radii);
        focused.setStroke(dp(ctx, 2), focusStroke);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public Drawable makeRowBg(Context ctx) {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setColor(rowBg);

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setColor(rowFocusBg);
        focused.setStroke(dp(ctx, 1), focusStroke);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }
}
