package com.sleek.ui;

import com.sleek.config.SleekConfig;
import com.sleek.config.UiThemeConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

public final class SleekTheme {
    // Deep Obsidian Glass Palette (Full 0xAARRGGBB required in MC 26.3!)
    public static final int BACKDROP         = 0x82050810;
    public static final int WINDOW_BG        = 0xEE0B0F17;
    public static final int WINDOW_BG_TOP    = 0xF2101624;
    public static final int SIDEBAR_BG       = 0xF40E131E;
    public static final int SIDEBAR_BG_TOP   = 0xF6131A29;
    public static final int CARD_BG          = 0xDC141B29;
    public static final int CARD_BG_TOP      = 0xE2182133;
    public static final int CARD_HOVER       = 0xEA1C2639;
    public static final int SURFACE_INSET    = 0xA6080B12;
    public static final int CONTROL_BG       = 0xFF1E273A;
    public static final int BORDER_SUBTLE    = 0x24FFFFFF;
    public static final int BORDER_HIGHLIGHT = 0x38FFFFFF;
    public static final int BORDER_ACCENT    = 0x8838BDF8;

    // Accents & Per-Tab Studio Moods
    public static final int ACCENT_CYAN      = 0xFF38BDF8;
    public static final int ACCENT_TEAL      = 0xFF2DD4BF;
    public static final int ACCENT_INDIGO    = 0xFF6366F1;
    public static final int ACCENT_EMERALD   = 0xFF34D399;
    public static final int ACCENT_VIOLET    = 0xFFA78BFA;
    public static final int ACCENT_AMBER     = 0xFFFBBF24;
    public static final int ACCENT_ROSE      = 0xFFFB7185;
    public static final int STATUS_GREEN     = 0xFF34D399;
    public static final int STATUS_AMBER     = 0xFFFBBF24;
    public static final int STATUS_RED       = 0xFFF87171;

    // Typography
    public static final int TEXT_PRIMARY     = 0xFFF8FAFC;
    public static final int TEXT_SECONDARY   = 0xFF94A3B8;
    public static final int TEXT_MUTED       = 0xFF64748B;

    private SleekTheme() {}

    // ---------------- Live Customizable Theme Getters ----------------

    public static UiThemeConfig.UiThemeProfile theme() {
        return SleekConfig.getActiveTheme();
    }

    public static int primaryAccent() {
        return 0xFF000000 | (theme().primaryAccent & 0x00FFFFFF);
    }

    public static int secondaryAccent() {
        return 0xFF000000 | (theme().secondaryAccent & 0x00FFFFFF);
    }

    public static int statusAccent() {
        return 0xFF000000 | (theme().statusAccent & 0x00FFFFFF);
    }

    public static int winBg() {
        UiThemeConfig.UiThemeProfile t = theme();
        int alpha = Math.clamp(Math.round(t.windowOpacity * 255f), 115, 255);
        return setAlpha(t.windowBg, alpha);
    }

    public static int winBgTop() {
        UiThemeConfig.UiThemeProfile t = theme();
        int alpha = Math.clamp(Math.round(Math.min(1f, t.windowOpacity + 0.02f) * 255f), 125, 255);
        return setAlpha(shiftRgb(t.windowBg, 0.045f), alpha);
    }

    public static int sidebarBg() {
        UiThemeConfig.UiThemeProfile t = theme();
        int alpha = Math.clamp(Math.round(Math.min(1f, t.windowOpacity + 0.02f) * 255f), 130, 255);
        return setAlpha(t.sidebarBg, alpha);
    }

    public static int sidebarBgTop() {
        UiThemeConfig.UiThemeProfile t = theme();
        int alpha = Math.clamp(Math.round(Math.min(1f, t.windowOpacity + 0.03f) * 255f), 135, 255);
        return setAlpha(shiftRgb(t.sidebarBg, 0.04f), alpha);
    }

    public static int cardBg() {
        UiThemeConfig.UiThemeProfile t = theme();
        int base = shiftRgb(t.sidebarBg, 0.035f * t.cardContrast);
        int alpha = Math.clamp(Math.round((0.72f + 0.16f * t.windowOpacity) * 255f), 120, 245);
        return setAlpha(base, alpha);
    }

    public static int cardBgTop() {
        UiThemeConfig.UiThemeProfile t = theme();
        int base = shiftRgb(t.sidebarBg, 0.070f * t.cardContrast);
        int alpha = Math.clamp(Math.round((0.76f + 0.16f * t.windowOpacity) * 255f), 130, 248);
        return setAlpha(base, alpha);
    }

    public static int cardHover() {
        UiThemeConfig.UiThemeProfile t = theme();
        int base = shiftRgb(t.sidebarBg, 0.115f * t.cardContrast);
        int alpha = Math.clamp(Math.round((0.82f + 0.14f * t.windowOpacity) * 255f), 145, 252);
        return setAlpha(base, alpha);
    }

    public static int controlBg() {
        UiThemeConfig.UiThemeProfile t = theme();
        return 0xFF000000 | shiftRgb(t.sidebarBg, 0.10f * t.cardContrast);
    }

    public static int surfaceInset() {
        UiThemeConfig.UiThemeProfile t = theme();
        int base = shiftRgb(t.windowBg, -0.025f);
        int alpha = Math.clamp(Math.round((0.55f + 0.25f * t.windowOpacity) * 255f), 110, 235);
        return setAlpha(base, alpha);
    }

    public static int borderSubtle() {
        UiThemeConfig.UiThemeProfile t = theme();
        int a = Math.clamp(Math.round(36f * t.cardContrast), 18, 64);
        return setAlpha(t.borderColor, a);
    }

    public static int borderHighlight() {
        UiThemeConfig.UiThemeProfile t = theme();
        int a = Math.clamp(Math.round(58f * t.cardContrast), 28, 96);
        return setAlpha(t.borderColor, a);
    }

    public static int textPrimary() {
        return 0xFF000000 | (theme().textColor & 0x00FFFFFF);
    }

    public static int textSecondary() {
        return 0xFF000000 | lerpColor(0xFF000000 | theme().textColor, 0xFF000000 | shiftRgb(theme().sidebarBg, 0.30f), 0.42f);
    }

    public static int textMuted() {
        return 0xFF000000 | lerpColor(0xFF000000 | theme().textColor, 0xFF000000 | shiftRgb(theme().sidebarBg, 0.18f), 0.64f);
    }

    public static int windowRadius() {
        return switch (theme().cornerStyle) {
            case UiThemeConfig.CORNER_SHARP -> 2;
            case UiThemeConfig.CORNER_PILL -> 11;
            default -> 8;
        };
    }

    public static int cardRadius() {
        return switch (theme().cornerStyle) {
            case UiThemeConfig.CORNER_SHARP -> 1;
            case UiThemeConfig.CORNER_PILL -> 8;
            default -> 5;
        };
    }

    public static int buttonRadius() {
        return switch (theme().cornerStyle) {
            case UiThemeConfig.CORNER_SHARP -> 1;
            case UiThemeConfig.CORNER_PILL -> 7;
            default -> 5;
        };
    }

    public static int shiftRgb(int rgb, float delta) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        int shift = Math.round(delta * 255f);
        r = Math.clamp(r + shift, 0, 255);
        g = Math.clamp(g + shift, 0, 255);
        b = Math.clamp(b + shift, 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    public static float[] rgbToHsv(int rgb) {
        float r = ((rgb >>> 16) & 0xFF) / 255f;
        float g = ((rgb >>> 8) & 0xFF) / 255f;
        float b = (rgb & 0xFF) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float d = max - min;
        float h = 0f;
        if (d > 1e-5f) {
            if (max == r) {
                h = ((g - b) / d) % 6f;
            } else if (max == g) {
                h = ((b - r) / d) + 2f;
            } else {
                h = ((r - g) / d) + 4f;
            }
            h /= 6f;
            if (h < 0f) h += 1f;
        }
        float s = max <= 1e-5f ? 0f : (d / max);
        return new float[]{h, s, max};
    }

    public static int hsvToRgb(float h, float s, float v) {
        h = ((h % 1f) + 1f) % 1f;
        s = Math.clamp(s, 0f, 1f);
        v = Math.clamp(v, 0f, 1f);
        float c = v * s;
        float x = c * (1f - Math.abs((h * 6f) % 2f - 1f));
        float m = v - c;
        float r, g, b;
        int sector = (int) Math.floor(h * 6f) % 6;
        switch (sector) {
            case 0 -> { r = c; g = x; b = 0; }
            case 1 -> { r = x; g = c; b = 0; }
            case 2 -> { r = 0; g = c; b = x; }
            case 3 -> { r = 0; g = x; b = c; }
            case 4 -> { r = x; g = 0; b = c; }
            default -> { r = c; g = 0; b = x; }
        }
        int ri = Math.clamp(Math.round((r + m) * 255f), 0, 255);
        int gi = Math.clamp(Math.round((g + m) * 255f), 0, 255);
        int bi = Math.clamp(Math.round((b + m) * 255f), 0, 255);
        return (ri << 16) | (gi << 8) | bi;
    }

    public static String formatHex(int rgb) {
        return String.format(Locale.ROOT, "#%06X", rgb & 0x00FFFFFF);
    }

    // ---------------- Tactile Click Ripple Engine ----------------

    private static final class ClickRipple {
        final String key;
        final float originX;
        final float originY;
        final int color;
        float progress;

        ClickRipple(String key, float originX, float originY, int color) {
            this.key = key;
            this.originX = originX;
            this.originY = originY;
            this.color = color;
            this.progress = 0f;
        }
    }

    private static final List<ClickRipple> activeRipples = new ArrayList<>();

    public static void spawnRipple(String key, double clickX, double clickY, int color) {
        if (!theme().clickRipples || key == null) return;
        if (activeRipples.size() >= 18) {
            activeRipples.removeFirst();
        }
        activeRipples.add(new ClickRipple(key, (float) clickX, (float) clickY, color));
    }

    public static void tickRipples(float dt) {
        if (activeRipples.isEmpty()) return;
        Iterator<ClickRipple> it = activeRipples.iterator();
        while (it.hasNext()) {
            ClickRipple r = it.next();
            r.progress += dt * 2.35f;
            if (r.progress >= 1f) {
                it.remove();
            }
        }
    }

    public static void clearRipples() {
        activeRipples.clear();
    }

    /**
     * Draws any active click ripples belonging to {@code key}, strictly clamped inside [x..x+w, y..y+h]
     * using scanline circles (zero nested scissor calls!).
     */
    public static void drawRipples(GuiGraphicsExtractor g, String key, int x, int y, int w, int h, float alphaMult) {
        if (!theme().clickRipples || activeRipples.isEmpty() || w <= 4 || h <= 4 || alphaMult <= 0.02f) return;
        int minX = x + 1, maxX = x + w - 1;
        int minY = y + 1, maxY = y + h - 1;
        float maxRad = Math.max(w, h) * 0.88f;

        for (int i = 0, n = activeRipples.size(); i < n; i++) {
            ClickRipple r = activeRipples.get(i);
            if (!r.key.equals(key)) continue;
            float eased = easeOutCubic(r.progress);
            float fade = (1f - r.progress);
            fade = fade * fade;
            float radius = 3f + eased * maxRad;
            float innerRad = Math.max(0f, radius - 5.5f);
            int fillA = Math.round(38f * fade * alphaMult);
            int ringA = Math.round(112f * fade * alphaMult);
            if (fillA <= 1 && ringA <= 1) continue;

            int fillCol = setAlpha(lerpColor(r.color, 0xFFFFFFFF, 0.35f), fillA);
            int ringCol = setAlpha(lerpColor(r.color, 0xFFFFFFFF, 0.65f), ringA);

            int yStart = Math.max(minY, (int) Math.floor(r.originY - radius));
            int yEnd = Math.min(maxY, (int) Math.ceil(r.originY + radius));
            for (int py = yStart; py < yEnd; py++) {
                float dy = (py + 0.5f) - r.originY;
                float outerSpanSq = radius * radius - dy * dy;
                if (outerSpanSq <= 0f) continue;
                int outerSpan = (int) Math.round(Math.sqrt(outerSpanSq));
                int ox0 = Math.max(minX, Math.round(r.originX) - outerSpan);
                int ox1 = Math.min(maxX, Math.round(r.originX) + outerSpan);
                if (ox1 <= ox0) continue;

                float innerSpanSq = innerRad * innerRad - dy * dy;
                if (innerSpanSq > 0f && ringA > 2) {
                    int innerSpan = (int) Math.round(Math.sqrt(innerSpanSq));
                    int ix0 = Math.clamp(Math.round(r.originX) - innerSpan, ox0, ox1);
                    int ix1 = Math.clamp(Math.round(r.originX) + innerSpan, ox0, ox1);
                    if (ix0 > ox0) g.fill(ox0, py, ix0, py + 1, ringCol);
                    if (ix1 > ix0 && fillA > 1) g.fill(ix0, py, ix1, py + 1, fillCol);
                    if (ox1 > ix1) g.fill(ix1, py, ox1, py + 1, ringCol);
                } else {
                    g.fill(ox0, py, ox1, py + 1, ringCol);
                }
            }
        }
    }

    // ---------------- Easing & Animation Math ----------------

    public static float easeOutCubic(float t) {
        float c = Math.clamp(t, 0f, 1f);
        float inv = 1f - c;
        return 1f - inv * inv * inv;
    }

    public static float easeOutQuint(float t) {
        float c = Math.clamp(t, 0f, 1f);
        float inv = 1f - c;
        return 1f - inv * inv * inv * inv * inv;
    }

    public static float easeOutBack(float t) {
        float c = Math.clamp(t, 0f, 1f);
        float c1 = 1.35f;
        float c3 = c1 + 1f;
        float inv = c - 1f;
        return 1f + c3 * inv * inv * inv + c1 * inv * inv;
    }

    public static float easeInOutSine(float t) {
        float c = Math.clamp(t, 0f, 1f);
        return (float) (-(Math.cos(Math.PI * c) - 1.0) * 0.5);
    }

    public static float easeInOutCubic(float t) {
        float c = Math.clamp(t, 0f, 1f);
        if (c < 0.5f) {
            return 4f * c * c * c;
        }
        float inv = -2f * c + 2f;
        return 1f - (inv * inv * inv) * 0.5f;
    }

    private static long lastHoverSoundNanos = 0L;
    private static int hoverSoundStep = 0;
    private static final float[] HOVER_PITCHES = {1.72f, 1.77f, 1.81f, 1.75f};

    /**
     * Plays a crisp vanilla Minecraft UI click sound at the given pitch (safe no-op if unavailable).
     */
    public static void playClickSound(Minecraft mc, float pitch) {
        if (mc == null) return;
        try {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
        } catch (Throwable ignored) {
        }
    }

    /**
     * Plays a subtle, featherlight Minecraft UI click sound on hover with gentle pitch variation
     * and short anti-spam throttling so sweeping across adjacent controls stays crisp.
     */
    public static void playHoverSound(Minecraft mc) {
        if (mc == null || !theme().hoverSounds) return;
        long now = System.nanoTime();
        if (now - lastHoverSoundNanos < 45_000_000L) return;
        lastHoverSoundNanos = now;
        float pitch = HOVER_PITCHES[hoverSoundStep++ & 3];
        try {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), pitch, 0.075f));
        } catch (Throwable ignored) {
        }
    }

    /**
     * Frame-rate-independent exponential smoothing toward {@code target}.
     */
    public static float approach(float current, float target, float speed, float dt) {
        if (Math.abs(target - current) < 1.0e-4f) return target;
        float factor = 1f - (float) Math.exp(-speed * Math.max(0f, dt));
        return current + (target - current) * factor;
    }

    public static double approachDouble(double current, double target, double speed, float dt) {
        if (Math.abs(target - current) < 0.05) return target;
        double factor = 1.0 - Math.exp(-speed * Math.max(0.0, dt));
        return current + (target - current) * factor;
    }

    public static int withAlpha(int argb, float alphaMult) {
        float m = Math.clamp(alphaMult, 0f, 1f);
        int a = (argb >>> 24) & 0xFF;
        int na = Math.round(a * m);
        return (na << 24) | (argb & 0x00FFFFFF);
    }

    public static int setAlpha(int rgb, int alpha255) {
        int a = Math.clamp(alpha255, 0, 255);
        return (a << 24) | (rgb & 0x00FFFFFF);
    }

    // ---------------- Core Shapes & Surfaces ----------------

    /**
     * Draws a crisp rounded rectangle using scanline slices (100% compatible with 26.3 Vulkan/Blaze3D).
     */
    public static void fillRounded(GuiGraphicsExtractor g, int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0 || ((color >>> 24) & 0xFF) == 0) return;
        int r = Math.min(radius, Math.min(w / 2, h / 2));
        if (r <= 1) {
            g.fill(x, y, x + w, y + h, color);
            return;
        }
        g.fill(x, y + r, x + w, y + h - r, color);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = r - (int) Math.round(Math.sqrt(Math.max(0, r * r - dy * dy)));
            g.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            g.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, color);
        }
    }

    /**
     * Draws a subtle vertically-shaded obsidian glass panel with rounded corners.
     */
    public static void fillRoundedVerticalGradient(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                                   int radius, int topColor, int bottomColor) {
        if (w <= 0 || h <= 0) return;
        int r = Math.min(radius, Math.min(w / 2, h / 2));
        if (r <= 1) {
            fillVerticalGradientRect(g, x, y, w, h, topColor, bottomColor);
            return;
        }
        int midH = h - r * 2;
        if (midH > 0) {
            int midTop = lerpColor(topColor, bottomColor, (float) r / Math.max(1, h));
            int midBot = lerpColor(topColor, bottomColor, (float) (h - r) / Math.max(1, h));
            fillVerticalGradientRect(g, x, y + r, w, midH, midTop, midBot);
        }
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = r - (int) Math.round(Math.sqrt(Math.max(0, r * r - dy * dy)));
            int tc = lerpColor(topColor, bottomColor, (float) i / Math.max(1, h));
            int bc = lerpColor(topColor, bottomColor, (float) (h - 1 - i) / Math.max(1, h));
            g.fill(x + inset, y + i, x + w - inset, y + i + 1, tc);
            g.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, bc);
        }
    }

    private static void fillVerticalGradientRect(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                                 int topColor, int bottomColor) {
        if (w <= 0 || h <= 0) return;
        if (topColor == bottomColor || h <= 2) {
            g.fill(x, y, x + w, y + h, topColor);
            return;
        }
        int bands = Math.min(h, 24);
        for (int i = 0; i < bands; i++) {
            int sy = y + (i * h) / bands;
            int ey = y + ((i + 1) * h) / bands;
            if (ey <= sy) continue;
            int col = lerpColor(topColor, bottomColor, (i + 0.5f) / bands);
            g.fill(x, sy, x + w, ey, col);
        }
    }

    /**
     * Draws a soft multi-layer drop shadow beneath floating windows or modals.
     */
    public static void drawShadow(GuiGraphicsExtractor g, int x, int y, int w, int h, int radius, int layers, float alphaMult) {
        if (w <= 0 || h <= 0 || alphaMult <= 0.01f) return;
        for (int i = layers; i >= 1; i--) {
            int pad = i * 2;
            float layerAlpha = (0.14f / i) * alphaMult;
            int col = setAlpha(0x0002040A, Math.round(layerAlpha * 255f));
            fillRounded(g, x - pad, y - pad + i, w + pad * 2, h + pad * 2, radius + pad / 2, col);
        }
    }

    /**
     * Draws a crisp 1px subtle outline around a card/window.
     */
    public static void drawBorder(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        if (w <= 2 || h <= 2 || ((color >>> 24) & 0xFF) == 0) return;
        if (theme().cornerStyle == UiThemeConfig.CORNER_SHARP) {
            g.fill(x, y, x + w, y + 1, color);
            g.fill(x, y + h - 1, x + w, y + h, color);
            g.fill(x, y + 1, x + 1, y + h - 1, color);
            g.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
            return;
        }
        g.fill(x + 2, y, x + w - 2, y + 1, color);
        g.fill(x + 2, y + h - 1, x + w - 2, y + h, color);
        g.fill(x, y + 2, x + 1, y + h - 2, color);
        g.fill(x + w - 1, y + 2, x + w, y + h - 2, color);
        g.fill(x + 1, y + 1, x + 2, y + 2, color);
        g.fill(x + w - 2, y + 1, x + w - 1, y + 2, color);
        g.fill(x + 1, y + h - 2, x + 2, y + h - 1, color);
        g.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, color);
    }

    /**
     * Draws an ultra-subtle architectural blueprint backdrop clamped inside [x..x+w, y..y+h].
     */
    public static void drawDraftingBackdrop(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                            int accentColor, float animTimeSec, float alphaMult) {
        drawDraftingBackdrop(g, x, y, w, h, accentColor, animTimeSec, alphaMult, Integer.MIN_VALUE, Integer.MIN_VALUE);
    }

    /**
     * Draws the active preset's backdrop pattern (Dots, Crosshairs, CAD Lines, or Clean) with a subtle
     * cursor-reactive halo right around the mouse pointer (zero corner glow blobs).
     */
    public static void drawDraftingBackdrop(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                            int accentColor, float animTimeSec, float alphaMult,
                                            int mouseX, int mouseY) {
        UiThemeConfig.UiThemeProfile t = theme();
        if (w <= 24 || h <= 24 || alphaMult <= 0.02f || t.backdropPattern == UiThemeConfig.PATTERN_CLEAN
                || t.gridIntensity <= 0.01f) {
            return;
        }

        float intensity = t.gridIntensity * alphaMult;
        int baseRgb = t.borderColor;
        boolean hasCursor = mouseX != Integer.MIN_VALUE && mouseY != Integer.MIN_VALUE
                && mouseX >= x - 64 && mouseX <= x + w + 64 && mouseY >= y - 64 && mouseY <= y + h + 64;
        float cursorRadius = 64f;
        float cursorRadiusSq = cursorRadius * cursorRadius;

        if (t.backdropPattern == UiThemeConfig.PATTERN_CAD_LINES) {
            int spacing = 24;
            int lineCol = setAlpha(baseRgb, Math.round(13f * intensity));
            for (int dx = x + 12; dx < x + w - 4; dx += spacing) {
                g.fill(dx, y + 4, dx + 1, y + h - 4, lineCol);
            }
            for (int dy = y + 12; dy < y + h - 4; dy += spacing) {
                g.fill(x + 4, dy, x + w - 4, dy + 1, lineCol);
            }
            if (hasCursor) {
                for (int dy = y + 12; dy < y + h - 4; dy += spacing) {
                    int ddy = dy - mouseY;
                    int ddySq = ddy * ddy;
                    if (ddySq > cursorRadiusSq) continue;
                    for (int dx = x + 12; dx < x + w - 4; dx += spacing) {
                        int ddx = dx - mouseX;
                        int distSq = ddx * ddx + ddySq;
                        if (distSq < cursorRadiusSq) {
                            float k = 1f - (float) Math.sqrt(distSq) / cursorRadius;
                            int glowCol = setAlpha(accentColor, Math.round(92f * k * k * intensity));
                            g.fill(dx - 2, dy, dx + 3, dy + 1, glowCol);
                            g.fill(dx, dy - 2, dx + 1, dy + 3, glowCol);
                        }
                    }
                }
            }
            return;
        }

        if (t.backdropPattern == UiThemeConfig.PATTERN_CROSSHAIRS) {
            int spacing = 22;
            int baseCol = setAlpha(baseRgb, Math.round(20f * intensity));
            for (int dy = y + 12; dy < y + h - 6; dy += spacing) {
                int ddy = hasCursor ? (dy - mouseY) : 9999;
                int ddySq = ddy * ddy;
                for (int dx = x + 12; dx < x + w - 6; dx += spacing) {
                    int col = baseCol;
                    if (hasCursor && ddySq < cursorRadiusSq) {
                        int ddx = dx - mouseX;
                        int distSq = ddx * ddx + ddySq;
                        if (distSq < cursorRadiusSq) {
                            float k = 1f - (float) Math.sqrt(distSq) / cursorRadius;
                            col = setAlpha(lerpColor(0xFF000000 | baseRgb, accentColor, k),
                                    Math.round((20f + 85f * k * k) * intensity));
                        }
                    }
                    g.fill(dx - 1, dy, dx + 2, dy + 1, col);
                    g.fill(dx, dy - 1, dx + 1, dy + 2, col);
                }
            }
            return;
        }

        // Default: Crisp 16px architectural dot-grid with subtle cursor-reactive brightening
        int dotBase = setAlpha(baseRgb, Math.round(22f * intensity));
        int spacing = 16;
        int startX = x + 10;
        int startY = y + 10;
        int endX = x + w - 6;
        int endY = y + h - 6;
        for (int dy = startY; dy < endY; dy += spacing) {
            int ddy = hasCursor ? (dy - mouseY) : 9999;
            int ddySq = ddy * ddy;
            for (int dx = startX; dx < endX; dx += spacing) {
                int col = dotBase;
                if (hasCursor && ddySq < cursorRadiusSq) {
                    int ddx = dx - mouseX;
                    int distSq = ddx * ddx + ddySq;
                    if (distSq < cursorRadiusSq) {
                        float k = 1f - (float) Math.sqrt(distSq) / cursorRadius;
                        col = setAlpha(lerpColor(0xFF000000 | baseRgb, accentColor, k * 0.85f),
                                Math.round((22f + 98f * k * k) * intensity));
                    }
                }
                g.fill(dx, dy, dx + 1, dy + 1, col);
            }
        }
    }

    /**
     * Cursor-reactive magnetic spotlight border: illuminates the 1px glass rim segments closest
     * to the mouse pointer, even as the cursor approaches nearby cards.
     */
    public static void drawSpotlightBorder(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                           int mouseX, int mouseY, int accentColor, float alphaMult) {
        float strength = theme().spotlightStrength;
        if (w <= 6 || h <= 6 || alphaMult <= 0.02f || strength <= 0.02f) return;
        alphaMult *= strength;
        final float radius = 64f;
        if (mouseX < x - radius || mouseX > x + w + radius || mouseY < y - radius || mouseY > y + h + radius) {
            return;
        }
        int brightAccent = lerpColor(accentColor, 0xFFFFFFFF, 0.36f);

        // Top & bottom edges
        int hSegs = Math.max(4, Math.min(14, w / 16));
        for (int i = 0; i < hSegs; i++) {
            int sx = x + 2 + ((w - 4) * i) / hSegs;
            int ex = x + 2 + ((w - 4) * (i + 1)) / hSegs;
            if (ex <= sx) continue;
            float cx = (sx + ex) * 0.5f;
            float dx = cx - mouseX;

            float dyTop = y - mouseY;
            float dTop = (float) Math.sqrt(dx * dx + dyTop * dyTop);
            if (dTop < radius) {
                float k = 1f - dTop / radius;
                float intensity = k * k;
                int col = setAlpha(lerpColor(accentColor, brightAccent, intensity), Math.round(175f * intensity * alphaMult));
                g.fill(sx, y, ex, y + 1, col);
            }

            float dyBot = (y + h - 1) - mouseY;
            float dBot = (float) Math.sqrt(dx * dx + dyBot * dyBot);
            if (dBot < radius) {
                float k = 1f - dBot / radius;
                float intensity = k * k;
                int col = setAlpha(lerpColor(accentColor, brightAccent, intensity), Math.round(145f * intensity * alphaMult));
                g.fill(sx, y + h - 1, ex, y + h, col);
            }
        }

        // Left & right edges
        int vSegs = Math.max(2, Math.min(10, h / 12));
        for (int i = 0; i < vSegs; i++) {
            int sy = y + 2 + ((h - 4) * i) / vSegs;
            int ey = y + 2 + ((h - 4) * (i + 1)) / vSegs;
            if (ey <= sy) continue;
            float cy = (sy + ey) * 0.5f;
            float dy = cy - mouseY;

            float dxL = x - mouseX;
            float dL = (float) Math.sqrt(dxL * dxL + dy * dy);
            if (dL < radius) {
                float k = 1f - dL / radius;
                float intensity = k * k;
                int col = setAlpha(lerpColor(accentColor, brightAccent, intensity), Math.round(160f * intensity * alphaMult));
                g.fill(x, sy, x + 1, ey, col);
            }

            float dxR = (x + w - 1) - mouseX;
            float dR = (float) Math.sqrt(dxR * dxR + dy * dy);
            if (dR < radius) {
                float k = 1f - dR / radius;
                float intensity = k * k;
                int col = setAlpha(lerpColor(accentColor, brightAccent, intensity), Math.round(160f * intensity * alphaMult));
                g.fill(x + w - 1, sy, x + w, ey, col);
            }
        }
    }

    /**
     * Sweeps a crisp diagonal specular light sheen across a button or card surface (0..1 progress)
     * without requiring nested scissor states.
     */
    public static void drawSpecularSweep(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                         float progress, int accentColor, float alphaMult) {
        if (w <= 8 || h <= 4 || progress <= 0.005f || progress >= 0.995f || alphaMult <= 0.02f) return;
        float fade = (float) Math.sin(Math.clamp(progress, 0f, 1f) * Math.PI);
        int bandW = Math.max(6, Math.min(18, w / 4));
        float slant = Math.min(14f, h * 0.62f);
        float centerX = x - bandW - slant + progress * (w + bandW * 2 + slant * 2);
        int coreCol = setAlpha(lerpColor(accentColor, 0xFFFFFFFF, 0.72f), Math.round(58f * fade * alphaMult));
        int softCol = setAlpha(lerpColor(accentColor, 0xFFFFFFFF, 0.40f), Math.round(24f * fade * alphaMult));

        int minX = x + 2;
        int maxX = x + w - 2;
        for (int row = 1; row < h - 1; row++) {
            float rowFrac = (float) row / Math.max(1, h);
            int rx = Math.round(centerX - rowFrac * slant);

            int sx0 = Math.max(minX, rx - bandW);
            int sx1 = Math.min(maxX, rx + bandW);
            if (sx1 > sx0) {
                g.fill(sx0, y + row, sx1, y + row + 1, softCol);
            }
            int cx0 = Math.max(minX, rx - bandW / 3);
            int cx1 = Math.min(maxX, rx + bandW / 3);
            if (cx1 > cx0) {
                g.fill(cx0, y + row, cx1, y + row + 1, coreCol);
            }
        }
    }

    /**
     * Draws a horizontal gradient strip with an optional animated traveling light sheen.
     */
    public static void drawShimmerBar(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                      int leftColor, int rightColor, float animTimeSec, float alphaMult) {
        if (w <= 0 || h <= 0 || alphaMult <= 0.01f) return;
        int steps = Math.max(4, Math.min(28, w / 10));
        float speed = theme().shimmerSpeed;
        float shimmerCenter = speed > 0.02f ? ((animTimeSec * 0.42f * speed) % 1.6f - 0.3f) : -10f;
        for (int i = 0; i < steps; i++) {
            int sx = x + (i * w) / steps;
            int ex = x + ((i + 1) * w) / steps;
            if (ex <= sx) continue;
            float frac = (i + 0.5f) / steps;
            int base = lerpColor(leftColor, rightColor, frac);
            float dist = Math.abs(frac - shimmerCenter);
            if (dist < 0.16f) {
                float boost = (1f - dist / 0.16f);
                boost = boost * boost * 0.55f;
                base = lerpColor(base, 0xFFFFFFFF, boost);
            }
            g.fill(sx, y, ex, y + h, withAlpha(base, alphaMult));
        }
    }

    public static void drawAnimatedProgressBar(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                               float progress, float animTimeSec, float alphaMult) {
        drawAnimatedProgressBar(g, x, y, w, h, progress, animTimeSec, ACCENT_CYAN, ACCENT_INDIGO, alphaMult);
    }

    public static void drawAnimatedProgressBar(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                               float progress, float animTimeSec,
                                               int leftColor, int rightColor, float alphaMult) {
        if (w <= 0 || h <= 0 || alphaMult <= 0.01f) return;
        int r = Math.max(1, h / 2);
        fillRounded(g, x, y, w, h, r, withAlpha(CONTROL_BG, alphaMult));
        float clamped = Math.clamp(progress, 0f, 1f);
        int fillW = Math.round(w * clamped);
        if (fillW > 0) {
            int actualW = Math.max(Math.min(w, h), fillW);
            drawShimmerBar(g, x, y, actualW, h, leftColor, rightColor, animTimeSec, alphaMult);
            if (actualW >= 4 && actualW < w) {
                g.fill(x + actualW - 2, y, x + actualW, y + h, withAlpha(0xCCFFFFFF, alphaMult));
            }
        }
    }

    /**
     * Crisp integer Bresenham line renderer using 1px GuiGraphicsExtractor fills (safe across 26.3 Vulkan/Blaze3D).
     */
    public static void drawLine(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int color) {
        if (((color >>> 24) & 0xFF) == 0) return;
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1;
        int sy = y0 < y1 ? 1 : -1;
        int err = dx - dy;
        int cx = x0;
        int cy = y0;
        int guard = 0;
        while (guard++ < 512) {
            g.fill(cx, cy, cx + 1, cy + 1, color);
            if (cx == x1 && cy == y1) break;
            int e2 = 2 * err;
            if (e2 > -dy) {
                err -= dy;
                cx += sx;
            }
            if (e2 < dx) {
                err += dx;
                cy += sy;
            }
        }
    }

    /**
     * Samples the active block material's MapColor and lifts dark/neutral shades into a vivid,
     * high-contrast HUD accent so obsidian, deepslate, wood, copper, and amethyst all pop cleanly.
     */
    public static int deriveChameleonAccent(BlockState state, ClientLevel level, BlockPos pos, int fallback) {
        if (state == null || state.isAir()) return fallback;
        if (state.is(Blocks.REDSTONE_WIRE) || state.is(Blocks.REDSTONE_TORCH)
                || state.is(Blocks.REDSTONE_WALL_TORCH) || state.is(Blocks.REDSTONE_BLOCK)) {
            return 0xFFFB5A5A;
        }
        if (state.is(Blocks.WATER) || state.is(Blocks.BUBBLE_COLUMN)) {
            return 0xFF38BDF8;
        }
        if (state.is(Blocks.LAVA)) {
            return 0xFFFB923C;
        }
        int raw = 0;
        if (level != null && pos != null) {
            try {
                MapColor mc = state.getMapColor(level, pos);
                if (mc != null && mc != MapColor.NONE) raw = mc.col;
            } catch (Throwable ignored) {
            }
        }
        if (raw == 0) {
            try {
                MapColor def = state.getBlock().defaultMapColor();
                if (def != null && def != MapColor.NONE) raw = def.col;
            } catch (Throwable ignored) {
            }
        }
        if (raw == 0) return fallback;

        float r = ((raw >> 16) & 0xFF) / 255f;
        float g = ((raw >> 8) & 0xFF) / 255f;
        float b = (raw & 0xFF) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float delta = max - min;

        // Neutral gray/dark stones (cobble, deepslate, obsidian, stone bricks) -> crisp ice/slate-cyan glow
        if (delta < 0.08f) {
            return lerpColor(fallback, 0xFFE2E8F0, Math.clamp(max * 0.55f + 0.15f, 0.20f, 0.65f));
        }

        // Normalize channel brightness so dark woods/terracotta still glow brightly on dark obsidian glass
        if (max < 0.86f) {
            float gain = 0.88f / Math.max(0.20f, max);
            r = Math.min(1f, r * gain);
            g = Math.min(1f, g * gain);
            b = Math.min(1f, b * gain);
        }
        // Subtle neon saturation boost
        float luma = r * 0.299f + g * 0.587f + b * 0.114f;
        r = Math.clamp(luma + (r - luma) * 1.24f, 0f, 1f);
        g = Math.clamp(luma + (g - luma) * 1.24f, 0f, 1f);
        b = Math.clamp(luma + (b - luma) * 1.24f, 0f, 1f);

        int ri = Math.round(r * 255f);
        int gi = Math.round(g * 255f);
        int bi = Math.round(b * 255f);
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }

    /**
     * Resolves a vibrant Minecraft block/item swatch color for schematic palette strips.
     */
    public static int deriveItemPaletteColor(Item item, int fallback) {
        if (item == null || item == Items.AIR) return fallback;
        if (item == Items.WATER_BUCKET) return 0xFF38BDF8;
        if (item == Items.LAVA_BUCKET) return 0xFFFB923C;
        if (item == Items.REDSTONE || item == Items.REPEATER || item == Items.COMPARATOR || item == Items.REDSTONE_TORCH) {
            return 0xFFFB5A5A;
        }
        if (item == Items.SLIME_BALL) return 0xFF84CC16;
        if (item == Items.GLOWSTONE_DUST) return 0xFFFACC15;
        if (item == Items.STRING) return 0xFFE2E8F0;
        try {
            Block block = Block.byItem(item);
            if (block != null && block != Blocks.AIR) {
                return deriveChameleonAccent(block.defaultBlockState(), null, null, fallback);
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /**
     * Draws a glowing breathing status dot (soft halo + bright core).
     */
    public static void drawGlowDot(GuiGraphicsExtractor g, int x, int y, int size, int color, float pulsePhase, float alphaMult) {
        float pulse = 0.55f + 0.45f * (float) Math.sin(pulsePhase * 3.2f);
        int haloAlpha = Math.round(68f * pulse * alphaMult);
        fillRounded(g, x - 2, y - 2, size + 4, size + 4, (size + 4) / 2, setAlpha(color, haloAlpha));
        fillRounded(g, x, y, size, size, Math.max(1, size / 2), withAlpha(color, alphaMult));
    }

    public static void drawGlassCard(GuiGraphicsExtractor g, int x, int y, int w, int h, boolean hovered) {
        drawGlassCard(g, x, y, w, h, hovered ? 1f : 0f, 1f);
    }

    public static void drawGlassCard(GuiGraphicsExtractor g, int x, int y, int w, int h, float hoverProgress, float alphaMult) {
        drawGlassCard(g, x, y, w, h, hoverProgress, alphaMult, Integer.MIN_VALUE, Integer.MIN_VALUE, ACCENT_CYAN);
    }

    public static void drawGlassCard(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                     float hoverProgress, float alphaMult, int mouseX, int mouseY, int accentColor) {
        float hp = Math.clamp(hoverProgress, 0f, 1f);
        int cBgTop = cardBgTop();
        int cBg = cardBg();
        int cHover = cardHover();
        int topCol = withAlpha(lerpColor(cBgTop, cHover, hp), alphaMult);
        int botCol = withAlpha(lerpColor(cBg, lerpColor(cBg, cHover, 0.72f), hp), alphaMult);
        int accentRim = setAlpha(accentColor, 132);
        int borderCol = withAlpha(lerpColor(borderSubtle(), accentRim, hp), alphaMult);
        fillRoundedVerticalGradient(g, x, y, w, h, cardRadius(), topCol, botCol);
        // Subtle 1px top specular highlight
        if (w > 10) {
            int baseSheen = setAlpha(theme().borderColor, Math.round(20f * theme().cardContrast));
            int sheen = withAlpha(lerpColor(baseSheen, setAlpha(accentColor, 56), hp), alphaMult);
            g.fill(x + 4, y + 1, x + w - 4, y + 2, sheen);
        }
        drawBorder(g, x, y, w, h, borderCol);
        if (mouseX != Integer.MIN_VALUE) {
            drawSpotlightBorder(g, x, y, w, h, mouseX, mouseY, accentColor, alphaMult);
        }
    }

    public static void drawTogglePill(GuiGraphicsExtractor g, int x, int y, boolean enabled, float animProgress) {
        drawTogglePill(g, x, y, enabled, animProgress, 0f, primaryAccent(), 1f, 0f);
    }

    public static void drawTogglePill(GuiGraphicsExtractor g, int x, int y, boolean enabled,
                                      float animProgress, float hoverProgress, float alphaMult) {
        drawTogglePill(g, x, y, enabled, animProgress, hoverProgress, primaryAccent(), alphaMult, 0f);
    }

    public static void drawTogglePill(GuiGraphicsExtractor g, int x, int y, boolean enabled,
                                      float animProgress, float hoverProgress, int accentColor, float alphaMult) {
        drawTogglePill(g, x, y, enabled, animProgress, hoverProgress, accentColor, alphaMult, 0f);
    }

    public static void drawTogglePill(GuiGraphicsExtractor g, int x, int y, boolean enabled,
                                      float animProgress, float hoverProgress, int accentColor,
                                      float alphaMult, float velocity) {
        int w = 28;
        int h = 14;
        int trackRad = theme().cornerStyle == UiThemeConfig.CORNER_SHARP ? 2 : 7;
        float colorAp = Math.clamp(animProgress, 0f, 1f);
        int trackColor = withAlpha(lerpColor(controlBg(), accentColor, colorAp), alphaMult);
        fillRounded(g, x, y, w, h, trackRad, trackColor);
        int border = lerpColor(borderSubtle(), setAlpha(theme().borderColor, 110), Math.max(colorAp * 0.75f, hoverProgress * 0.6f));
        drawBorder(g, x, y, w, h, withAlpha(border, alphaMult));

        // Liquid-spring squishy stretch along velocity vector mid-flight
        int stretch = theme().liquidPhysics ? Math.min(5, Math.round(Math.abs(velocity) * 0.42f)) : 0;
        int knobH = 10 - (stretch >= 3 ? 1 : 0);
        int knobW = 10 + stretch;
        int knobY = y + (h - knobH) / 2;
        int rawKnobX = x + 2 + Math.round((w - knobW - 4) * animProgress);
        int knobX = Math.clamp(rawKnobX, x + 1, x + w - knobW - 1);
        if (hoverProgress > 0.05f || colorAp > 0.1f) {
            int bloomA = Math.round((36f * colorAp + 28f * hoverProgress) * alphaMult);
            fillRounded(g, knobX - 2, knobY - 2, knobW + 4, knobH + 4, trackRad, setAlpha(accentColor, bloomA));
        }
        fillRounded(g, knobX, knobY, knobW, knobH, Math.min(trackRad, knobH / 2), withAlpha(textPrimary(), alphaMult));
    }

    public static void drawSlider(GuiGraphicsExtractor g, int x, int y, int w, float value, boolean hovered) {
        drawSlider(g, x, y, w, value, hovered ? 1f : 0f, false, primaryAccent(), 1f);
    }

    public static void drawSlider(GuiGraphicsExtractor g, int x, int y, int w, float value,
                                  float hoverProgress, boolean dragging, float alphaMult) {
        drawSlider(g, x, y, w, value, hoverProgress, dragging, primaryAccent(), alphaMult);
    }

    public static void drawSlider(GuiGraphicsExtractor g, int x, int y, int w, float value,
                                  float hoverProgress, boolean dragging, int accentColor, float alphaMult) {
        int trackH = 4;
        int trackY = y + 5;
        int trackRad = theme().cornerStyle == UiThemeConfig.CORNER_SHARP ? 1 : 2;
        float norm = Math.clamp(value, 0f, 1f);
        float hp = Math.clamp(dragging ? 1f : hoverProgress, 0f, 1f);

        fillRounded(g, x, trackY, w, trackH, trackRad, withAlpha(controlBg(), alphaMult));

        int fillW = Math.max(4, Math.round(w * norm));
        int fillRight = lerpColor(accentColor, 0xFFFFFFFF, 0.26f);
        if (hp > 0.08f && theme().liquidPhysics) {
            int glowA = Math.round((dragging ? 56f : 32f) * hp * alphaMult);
            fillRounded(g, x - 1, trackY - 1, fillW + 2, trackH + 2, trackRad + 1, setAlpha(accentColor, glowA));
        }
        fillRounded(g, x, trackY, fillW, trackH, trackRad, withAlpha(lerpColor(accentColor, fillRight, norm * 0.45f), alphaMult));

        int knobSize = theme().liquidPhysics
                ? (dragging ? 13 : (hp > 0.4f ? 12 : 10))
                : ((hp > 0.5f || dragging) ? 12 : 10);
        int knobRad = theme().cornerStyle == UiThemeConfig.CORNER_SHARP ? 2 : (knobSize / 2);
        int knobX = x + Math.round((w - knobSize) * norm);
        int knobY = trackY + (trackH - knobSize) / 2;
        if (hp > 0.05f) {
            int haloA = Math.round((dragging ? 96f : 58f) * hp * alphaMult);
            fillRounded(g, knobX - 2, knobY - 2, knobSize + 4, knobSize + 4, knobRad + 2,
                    setAlpha(accentColor, haloA));
        }
        fillRounded(g, knobX, knobY, knobSize, knobSize, knobRad, withAlpha(textPrimary(), alphaMult));
        if (hp > 0.15f) {
            drawBorder(g, knobX - 1, knobY - 1, knobSize + 2, knobSize + 2, withAlpha(setAlpha(accentColor, 185), hp * alphaMult));
        }
    }

    public static void drawBadge(GuiGraphicsExtractor g, Font font, String label, int x, int y, int bgColor, int textColor) {
        int textW = font.width(label);
        int padX = 5;
        int rad = theme().cornerStyle == UiThemeConfig.CORNER_SHARP ? 1 : 3;
        fillRounded(g, x, y, textW + padX * 2, 13, rad, bgColor);
        g.text(font, label, x + padX, y + 3, textColor, false);
    }

    /**
     * Draws a crisp keyboard keycap chip (e.g. "RSHIFT", "P", "G") and returns its total pixel width.
     */
    public static int drawKeycap(GuiGraphicsExtractor g, Font font, String keyLabel, int x, int y, float alphaMult) {
        int tw = font.width(keyLabel);
        int w = tw + 10;
        int h = 15;
        int rad = theme().cornerStyle == UiThemeConfig.CORNER_SHARP ? 1 : 3;
        int accent = primaryAccent();
        // Bottom bevel
        fillRounded(g, x, y + 1, w, h, rad, withAlpha(surfaceInset(), alphaMult));
        // Key top face
        fillRoundedVerticalGradient(g, x, y, w, h - 1, rad,
                withAlpha(cardHover(), alphaMult), withAlpha(cardBg(), alphaMult));
        drawBorder(g, x, y, w, h - 1, withAlpha(setAlpha(accent, 96), alphaMult));
        g.text(font, keyLabel, x + 5, y + 3, withAlpha(accent, alphaMult), false);
        return w;
    }

    public static void drawScrollbar(GuiGraphicsExtractor g, int trackX, int trackY, int trackH,
                                     double scrollOffset, int maxScroll, int contentH) {
        drawScrollbar(g, trackX, trackY, trackH, scrollOffset, maxScroll, contentH, ACCENT_CYAN, 1f);
    }

    public static void drawScrollbar(GuiGraphicsExtractor g, int trackX, int trackY, int trackH,
                                     double scrollOffset, int maxScroll, int contentH, float alphaMult) {
        drawScrollbar(g, trackX, trackY, trackH, scrollOffset, maxScroll, contentH, ACCENT_CYAN, alphaMult);
    }

    public static void drawScrollbar(GuiGraphicsExtractor g, int trackX, int trackY, int trackH,
                                     double scrollOffset, int maxScroll, int contentH, int accentColor, float alphaMult) {
        if (maxScroll <= 0 || trackH <= 10 || contentH <= 0 || alphaMult <= 0.02f) return;
        fillRounded(g, trackX, trackY, 3, trackH, 1, withAlpha(0x28FFFFFF, alphaMult));
        int thumbH = Math.max(16, Math.round(trackH * ((float) trackH / contentH)));
        thumbH = Math.min(trackH, thumbH);
        float frac = (float) Math.clamp(scrollOffset / maxScroll, 0.0, 1.0);
        int thumbY = trackY + Math.round((trackH - thumbH) * frac);
        fillRounded(g, trackX, thumbY, 3, thumbH, 1, withAlpha(setAlpha(accentColor, 184), alphaMult));
    }

    public static String trimText(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        String ellipsis = "...";
        int target = Math.max(0, maxWidth - font.width(ellipsis));
        return font.plainSubstrByWidth(text, target) + ellipsis;
    }

    /**
     * Word-wraps and draws plain text cleanly within {@code maxWidth}, returning the bottom Y coordinate.
     */
    public static int drawWrappedText(GuiGraphicsExtractor g, Font font, String text,
                                      int x, int y, int maxWidth, int lineHeight, int color) {
        if (text == null || text.isEmpty() || maxWidth <= 12) return y;
        List<String> lines = wrapLines(font, text, maxWidth);
        int cy = y;
        for (String line : lines) {
            g.text(font, line, x, cy, color, false);
            cy += lineHeight;
        }
        return cy;
    }

    public static List<String> wrapLines(Font font, String text, int maxWidth) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        String[] words = text.split(" ");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            if (current.isEmpty()) {
                current.append(word);
            } else {
                String cand = current + " " + word;
                if (font.width(cand) <= maxWidth) {
                    current.append(' ').append(word);
                } else {
                    out.add(current.toString());
                    current.setLength(0);
                    current.append(word);
                }
            }
        }
        if (!current.isEmpty()) {
            out.add(current.toString());
        }
        return out;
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

    /**
     * Mechanical rolling odometer text renderer: unchanged digits stay locked while any updated digit
     * character glides vertically through its own clipped slot.
     */
    public static final class OdometerText {
        private String current = "";
        private String previous = "";
        private float[] slotAnim = new float[0];
        private int[] slotDir = new int[0];

        public void reset() {
            current = "";
            previous = "";
            slotAnim = new float[0];
            slotDir = new int[0];
        }

        public void update(String target, float dt) {
            String next = target != null ? target : "";
            if (!next.equals(current)) {
                int len = next.length();
                float[] nextAnim = new float[len];
                int[] nextDir = new int[len];
                String old = current;
                // Align from right for numeric suffixes when lengths differ slightly
                int oldLen = old.length();
                int offset = oldLen - len;
                for (int i = 0; i < len; i++) {
                    int oi = i + offset;
                    char nc = next.charAt(i);
                    char oc = (oi >= 0 && oi < oldLen) ? old.charAt(oi) : '\0';
                    if (nc == oc || !Character.isDigit(nc)) {
                        nextAnim[i] = 1f;
                        nextDir[i] = 1;
                    } else {
                        nextAnim[i] = 0f;
                        nextDir[i] = (oc == '\0' || nc >= oc) ? 1 : -1;
                    }
                }
                previous = old;
                current = next;
                slotAnim = nextAnim;
                slotDir = nextDir;
            }
            for (int i = 0; i < slotAnim.length; i++) {
                if (slotAnim[i] < 1f) {
                    slotAnim[i] = Math.min(1f, slotAnim[i] + dt * 7.2f);
                }
            }
        }

        public int width(Font font) {
            return font.width(current);
        }

        public void draw(GuiGraphicsExtractor g, Font font, int x, int y, int color, float alphaMult) {
            if (current.isEmpty() || alphaMult <= 0.01f) return;
            int len = current.length();
            int oldLen = previous.length();
            int offset = oldLen - len;
            int curX = x;
            int lineH = 9;

            for (int i = 0; i < len; i++) {
                char nc = current.charAt(i);
                String ns = String.valueOf(nc);
                int cw = font.width(ns);
                float t = (i < slotAnim.length) ? slotAnim[i] : 1f;

                if (t >= 0.995f || !Character.isDigit(nc) || cw <= 0) {
                    g.text(font, ns, curX, y, withAlpha(color, alphaMult), false);
                } else {
                    int oi = i + offset;
                    char oc = (oi >= 0 && oi < oldLen) ? previous.charAt(oi) : '\0';
                    int dir = (i < slotDir.length) ? slotDir[i] : 1;
                    float eased = easeOutBack(t);
                    int travel = 9;

                    g.enableScissor(curX - 1, y - 1, curX + cw + 1, y + lineH + 1);
                    if (oc != '\0' && Character.isDigit(oc)) {
                        int outY = y - Math.round(eased * travel * dir);
                        float outAlpha = alphaMult * Math.clamp(1f - t * 1.45f, 0f, 1f);
                        if (outAlpha > 0.02f) {
                            g.text(font, String.valueOf(oc), curX, outY, withAlpha(color, outAlpha), false);
                        }
                    }
                    int inY = y + Math.round((1f - eased) * travel * dir);
                    float inAlpha = alphaMult * Math.clamp(t * 1.35f, 0f, 1f);
                    if (inAlpha > 0.02f) {
                        g.text(font, ns, curX, inY, withAlpha(color, inAlpha), false);
                    }
                    g.disableScissor();
                }
                curX += cw;
            }
        }
    }
}