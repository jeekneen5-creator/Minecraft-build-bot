package com.sleek.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

public final class SleekTheme {
    // Deep Obsidian Glass Palette (Full 0xAARRGGBB required in MC 26.3!)
    public static final int BACKDROP       = 0x7A06080E;
    public static final int WINDOW_BG      = 0xEB0C1018;
    public static final int SIDEBAR_BG     = 0xF2101520;
    public static final int CARD_BG        = 0xD8151B28;
    public static final int CARD_HOVER     = 0xE61C2436;
    public static final int CONTROL_BG     = 0xFF1F2738;
    public static final int BORDER_SUBTLE  = 0x24FFFFFF;
    public static final int BORDER_ACCENT  = 0x8038BDF8;

    // Accents
    public static final int ACCENT_CYAN    = 0xFF38BDF8;
    public static final int ACCENT_INDIGO  = 0xFF6366F1;
    public static final int STATUS_GREEN   = 0xFF34D399;
    public static final int STATUS_AMBER   = 0xFFFBBF24;
    public static final int STATUS_RED     = 0xFFF87171;

    // Typography
    public static final int TEXT_PRIMARY   = 0xFFF8FAFC;
    public static final int TEXT_SECONDARY = 0xFF94A3B8;
    public static final int TEXT_MUTED     = 0xFF64748B;

    private SleekTheme() {}

    /**
     * Draws a crisp rounded rectangle using scanline slices (100% compatible with 26.3 Vulkan/Blaze3D).
     */
    public static void fillRounded(GuiGraphicsExtractor g, int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) return;
        int r = Math.min(radius, Math.min(w / 2, h / 2));
        if (r <= 1) {
            g.fill(x, y, x + w, y + h, color);
            return;
        }
        // Center body
        g.fill(x, y + r, x + w, y + h - r, color);
        // Top and bottom rounded caps
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = r - (int) Math.round(Math.sqrt(Math.max(0, r * r - dy * dy)));
            g.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            g.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, color);
        }
    }

    /**
     * Draws a crisp 1px subtle outline around a card/window.
     */
    public static void drawBorder(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        g.fill(x + 2, y, x + w - 2, y + 1, color);
        g.fill(x + 2, y + h - 1, x + w - 2, y + h, color);
        g.fill(x, y + 2, x + 1, y + h - 2, color);
        g.fill(x + w - 1, y + 2, x + w, y + h - 2, color);
        // Corner pixels for smooth join
        g.fill(x + 1, y + 1, x + 2, y + 2, color);
        g.fill(x + w - 2, y + 1, x + w - 1, y + 2, color);
        g.fill(x + 1, y + h - 2, x + 2, y + h - 1, color);
        g.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, color);
    }

    public static void drawGlassCard(GuiGraphicsExtractor g, int x, int y, int w, int h, boolean hovered) {
        fillRounded(g, x, y, w, h, 5, hovered ? CARD_HOVER : CARD_BG);
        drawBorder(g, x, y, w, h, hovered ? BORDER_ACCENT : BORDER_SUBTLE);
    }

    public static void drawTogglePill(GuiGraphicsExtractor g, int x, int y, boolean enabled, float animProgress) {
        int w = 28;
        int h = 14;
        int trackColor = lerpColor(CONTROL_BG, ACCENT_CYAN, animProgress);
        fillRounded(g, x, y, w, h, 7, trackColor);
        drawBorder(g, x, y, w, h, enabled ? 0x40FFFFFF : BORDER_SUBTLE);

        int knobSize = 10;
        int knobX = x + 2 + Math.round((w - knobSize - 4) * animProgress);
        fillRounded(g, knobX, y + 2, knobSize, knobSize, 5, TEXT_PRIMARY);
    }

    public static void drawSlider(GuiGraphicsExtractor g, int x, int y, int w, float value, boolean hovered) {
        int trackH = 4;
        int trackY = y + 5;
        fillRounded(g, x, trackY, w, trackH, 2, CONTROL_BG);

        int fillW = Math.max(4, Math.round(w * Math.clamp(value, 0f, 1f)));
        fillRounded(g, x, trackY, fillW, trackH, 2, ACCENT_CYAN);

        int knobSize = hovered ? 12 : 10;
        int knobX = x + Math.round((w - knobSize) * Math.clamp(value, 0f, 1f));
        int knobY = trackY + (trackH - knobSize) / 2;
        fillRounded(g, knobX, knobY, knobSize, knobSize, knobSize / 2, TEXT_PRIMARY);
        if (hovered) {
            drawBorder(g, knobX - 1, knobY - 1, knobSize + 2, knobSize + 2, BORDER_ACCENT);
        }
    }

    public static void drawBadge(GuiGraphicsExtractor g, Font font, String label, int x, int y, int bgColor, int textColor) {
        int textW = font.width(label);
        int padX = 5;
        fillRounded(g, x, y, textW + padX * 2, 13, 3, bgColor);
        g.text(font, label, x + padX, y + 3, textColor, false);
    }

    public static void drawScrollbar(GuiGraphicsExtractor g, int trackX, int trackY, int trackH,
                                     double scrollOffset, int maxScroll, int contentH) {
        if (maxScroll <= 0 || trackH <= 10 || contentH <= 0) return;
        fillRounded(g, trackX, trackY, 3, trackH, 1, 0x30FFFFFF);
        int thumbH = Math.max(16, Math.round(trackH * ((float) trackH / contentH)));
        thumbH = Math.min(trackH, thumbH);
        float frac = (float) Math.clamp(scrollOffset / maxScroll, 0.0, 1.0);
        int thumbY = trackY + Math.round((trackH - thumbH) * frac);
        fillRounded(g, trackX, thumbY, 3, thumbH, 1, 0xA038BDF8);
    }

    public static String trimText(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        String ellipsis = "...";
        int target = Math.max(0, maxWidth - font.width(ellipsis));
        return font.plainSubstrByWidth(text, target) + ellipsis;
    }

    public static int lerpColor(int from, int to, float t) {
        t = Math.clamp(t, 0f, 1f);
        int a1 = (from >>> 24) & 0xFF, r1 = (from >>> 16) & 0xFF, g1 = (from >>> 8) & 0xFF, b1 = from & 0xFF;
        int a2 = (to >>> 24) & 0xFF,   r2 = (to >>> 16) & 0xFF,   g2 = (to >>> 8) & 0xFF,   b2 = to & 0xFF;
        int a = Math.round(a1 + (a2 - a1) * t);
        int r = Math.round(r1 + (r2 - r1) * t);
        int gr = Math.round(g1 + (g2 - g1) * t);
        int b = Math.round(b1 + (b2 - b1) * t);
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    public static boolean isHovered(double mouseX, double mouseY, int x, int y, int w, int h) {
        return mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
    }
}