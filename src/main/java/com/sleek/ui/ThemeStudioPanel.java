package com.sleek.ui;

import com.sleek.config.SleekConfig;
import com.sleek.config.UiThemeConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Interactive Appearance & Theme Studio tab for SleekDashboardScreen.
 * Supports 12 distinct presets with independent per-preset saved overrides,
 * a live HSV color studio for all 7 color channels, corner/backdrop geometry selectors,
 * glass/glow sliders, and liquid-spring juice toggles.
 */
public final class ThemeStudioPanel {

    @FunctionalInterface
    public interface ClickRegistrar {
        void register(String key, int x, int y, int w, int h, Runnable action);
    }

    private enum ColorChannel {
        PRIMARY("Primary", "Buttons, active tab & sliders"),
        SECONDARY("Second", "Right shimmer & gradients"),
        STATUS("Active", "Running HUD & completion glow"),
        WINDOW("Window", "Main obsidian window surface"),
        SIDEBAR("Cards", "Sidebar & glass card tint"),
        BORDER("Border", "Edge rims & spotlight glow"),
        TEXT("Text", "Primary typography tint");

        final String shortLabel;
        final String desc;

        ColorChannel(String shortLabel, String desc) {
            this.shortLabel = shortLabel;
            this.desc = desc;
        }
    }

    private record BarDragTarget(String id, int x, int y, int w, int h, Consumer<Float> onDrag) {}

    private static final int[] ACCENT_SWATCHES = {
            0x38BDF8, 0x6366F1, 0xA855F7, 0xEC4899, 0xF43F5E, 0xF97316,
            0xF59E0B, 0x34D399, 0x14B8A6, 0x00F0FF, 0xE2E8F0, 0xFFFFFF
    };

    private static final int[] SURFACE_SWATCHES = {
            0x0B0F17, 0x0E131E, 0x100B1C, 0x07120E, 0x140A0D, 0x130F0A,
            0x0E1824, 0x07060F, 0x170E18, 0x06121A, 0x0A0A0C, 0x1B1310
    };

    private static double scrollTarget = 0.0;
    private static double scrollCurrent = 0.0;
    private static ColorChannel selectedChannel = ColorChannel.PRIMARY;

    private static final Map<String, Float> hoverAnim = new HashMap<>();
    private static final Map<String, Float> toggleAnim = new HashMap<>();
    private static final Map<String, Float> toggleVel = new HashMap<>();

    private static final List<BarDragTarget> dragBars = new ArrayList<>();
    private static BarDragTarget activeDrag = null;

    // Preserved hue/sat when value hits 0 or sat hits 0 so dragging HSV bars feels completely smooth
    private static ColorChannel hsvCacheChannel = null;
    private static int hsvCacheRgb = -1;
    private static float cachedHue = 0.55f;
    private static float cachedSat = 0.75f;
    private static float cachedVal = 0.95f;

    private ThemeStudioPanel() {}

    public static void scroll(double delta) {
        scrollTarget -= delta * 26.0;
    }

    public static boolean isDragging() {
        return activeDrag != null;
    }

    public static boolean mouseClicked(double mouseX, double mouseY) {
        for (BarDragTarget bar : dragBars) {
            if (SleekTheme.isHovered(mouseX, mouseY, bar.x(), bar.y(), bar.w(), bar.h())) {
                activeDrag = bar;
                applyBarDrag(mouseX);
                return true;
            }
        }
        return false;
    }

    public static boolean mouseDragged(double mouseX) {
        if (activeDrag != null) {
            applyBarDrag(mouseX);
            return true;
        }
        return false;
    }

    public static boolean mouseReleased() {
        if (activeDrag != null) {
            activeDrag = null;
            SleekConfig.save();
            return true;
        }
        return false;
    }

    private static void applyBarDrag(double mouseX) {
        if (activeDrag == null) return;
        float norm = (float) Math.clamp((mouseX - activeDrag.x()) / Math.max(1.0, activeDrag.w()), 0.0, 1.0);
        activeDrag.onDrag().accept(norm);
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, float dt, float alpha, int accentColor,
                              ClickRegistrar clickRegistrar) {
        dragBars.clear();
        SleekConfig cfg = SleekConfig.get();
        UiThemeConfig.UiThemeProfile active = SleekConfig.getActiveTheme();
        UiThemeConfig.PresetDefinition activeDef = UiThemeConfig.getPresetDefinition(cfg.activeUiPreset);
        boolean activeModified = cfg.isPresetModified(activeDef.id());

        // Top Header Strip (fixed, non-scrolling)
        int topH = 28;
        SleekTheme.drawGlassCard(g, x, y, w, topH, 0.2f, alpha, mouseX, mouseY, accentColor);
        SleekTheme.fillRounded(g, x + 8, y + 7, 14, 14, SleekTheme.theme().cornerStyle == UiThemeConfig.CORNER_SHARP ? 1 : 4,
                SleekTheme.withAlpha(0xFF000000 | active.primaryAccent, alpha));
        SleekTheme.drawBorder(g, x + 8, y + 7, 14, 14, SleekTheme.withAlpha(SleekTheme.borderHighlight(), alpha));

        int nameX = x + 28;
        g.text(font, activeDef.name(), nameX, y + 6, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);
        g.text(font, activeDef.tagline(), nameX, y + 16, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);

        if (activeModified) {
            int badgeX = nameX + font.width(activeDef.name()) + 6;
            if (badgeX + 46 < x + w - 138) {
                SleekTheme.drawBadge(g, font, "CUSTOM", badgeX, y + 4,
                        SleekTheme.withAlpha(SleekTheme.setAlpha(accentColor, 44), alpha),
                        SleekTheme.withAlpha(accentColor, alpha));
            }
        }

        // Right-side Reset buttons
        int resetAllW = 58;
        int resetPresetW = 74;
        int resetAllX = x + w - resetAllW - 6;
        int resetPresetX = resetAllX - resetPresetW - 4;
        drawMiniButton(g, font, "theme_reset_one", resetPresetX, y + 5, resetPresetW, 18, "Reset Preset",
                activeModified, mouseX, mouseY, dt, alpha, accentColor, clickRegistrar, () -> {
                    cfg.resetActiveThemeToDefault();
                    hsvCacheRgb = -1;
                    SleekTheme.playClickSound(Minecraft.getInstance(), 0.96f);
                });
        drawMiniButton(g, font, "theme_reset_all", resetAllX, y + 5, resetAllW, 18, "Reset All",
                false, mouseX, mouseY, dt, alpha, accentColor, clickRegistrar, () -> {
                    cfg.resetAllThemesToDefault();
                    hsvCacheRgb = -1;
                    SleekTheme.playClickSound(Minecraft.getInstance(), 0.88f);
                });

        // Scrollable studio body
        int listY = y + topH + 6;
        int listH = Math.max(40, (y + h) - listY);
        int presetRows = (UiThemeConfig.PRESETS.size() + 1) / 2;
        int presetsBlockH = 14 + presetRows * 34;
        int colorStudioH = 14 + 132;
        int styleSelectorsH = 14 + 44 + 44 + 8;
        int slidersBlockH = 5 * 36;
        int togglesBlockH = 5 * 32;
        int totalContentH = presetsBlockH + 8 + colorStudioH + 8 + styleSelectorsH + slidersBlockH + togglesBlockH + 10;

        int maxScroll = Math.max(0, totalContentH - listH);
        scrollTarget = Math.clamp(scrollTarget, 0.0, maxScroll);
        scrollCurrent = SleekTheme.approachDouble(scrollCurrent, scrollTarget, 15.0, dt);

        int contentW = maxScroll > 0 ? (w - 8) : w;
        int clipTop = listY;
        int clipBottom = y + h;

        g.enableScissor(x - 2, clipTop, x + w + 2, clipBottom);
        int curY = listY - (int) Math.round(scrollCurrent);

        // --- 1. UI Presets Gallery (12 Distinct Presets) ---
        if (curY + 12 > clipTop && curY < clipBottom) {
            g.text(font, "UI PRESETS  (edits save automatically per preset)", x + 2, curY + 2,
                    SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);
        }
        curY += 14;

        int colGap = 6;
        int colW = (contentW - colGap) / 2;
        List<UiThemeConfig.PresetDefinition> presets = UiThemeConfig.PRESETS;
        for (int i = 0; i < presets.size(); i += 2) {
            int rowH = 30;
            if (curY + rowH > clipTop && curY < clipBottom) {
                drawPresetCard(g, font, x, curY, colW, rowH, presets.get(i), cfg,
                        mouseX, mouseY, dt, alpha, clipTop, clipBottom, clickRegistrar);
                if (i + 1 < presets.size()) {
                    drawPresetCard(g, font, x + colW + colGap, curY, colW, rowH, presets.get(i + 1), cfg,
                            mouseX, mouseY, dt, alpha, clipTop, clipBottom, clickRegistrar);
                }
            }
            curY += 34;
        }

        curY += 8;

        // --- 2. Live Interactive Color Studio ---
        if (curY + 12 > clipTop && curY < clipBottom) {
            g.text(font, "CUSTOM COLOR STUDIO", x + 2, curY + 2,
                    SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);
        }
        curY += 14;

        int studioCardH = 132;
        if (curY + studioCardH > clipTop && curY < clipBottom) {
            drawColorStudioCard(g, font, x, curY, contentW, studioCardH, cfg, active, activeDef,
                    mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom, clickRegistrar);
        }
        curY += studioCardH + 8;

        // --- 3. Geometry & Surface Style Selectors ---
        if (curY + 12 > clipTop && curY < clipBottom) {
            g.text(font, "GEOMETRY, SURFACE & PHYSICS", x + 2, curY + 2,
                    SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);
        }
        curY += 14;

        // Corner Style card
        if (curY + 40 > clipTop && curY < clipBottom) {
            drawSegmentedCard(g, font, "corner", x, curY, contentW, 40, "Corner Geometry",
                    new String[]{"Sharp CAD", "Sleek", "Soft Pill"},
                    active.cornerStyle, mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom,
                    clickRegistrar, idx -> {
                        active.cornerStyle = idx;
                        SleekConfig.save();
                    });
        }
        curY += 44;

        // Backdrop Pattern card
        if (curY + 40 > clipTop && curY < clipBottom) {
            drawSegmentedCard(g, font, "pattern", x, curY, contentW, 40, "Drafting Backdrop Pattern",
                    new String[]{"Dot Grid", "Crosshairs", "CAD Lines", "Clean"},
                    active.backdropPattern, mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom,
                    clickRegistrar, idx -> {
                        active.backdropPattern = idx;
                        SleekConfig.save();
                    });
        }
        curY += 48;

        // --- 4. Granular Surface & Glow Sliders ---
        curY = drawStudioSlider(g, font, "win_opacity", x, curY, contentW, "Window Glass Opacity",
                Math.round(active.windowOpacity * 100f) + "%",
                (active.windowOpacity - 0.55f) / 0.45f,
                norm -> active.windowOpacity = 0.55f + norm * 0.45f,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom);

        curY = drawStudioSlider(g, font, "card_contrast", x, curY, contentW, "Card Surface Contrast",
                Math.round(active.cardContrast * 100f) + "%",
                (active.cardContrast - 0.35f) / 1.05f,
                norm -> active.cardContrast = 0.35f + norm * 1.05f,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom);

        curY = drawStudioSlider(g, font, "grid_glow", x, curY, contentW, "Grid & Cursor Halo Intensity",
                Math.round(active.gridIntensity * 100f) + "%",
                active.gridIntensity,
                norm -> active.gridIntensity = norm,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom);

        curY = drawStudioSlider(g, font, "spotlight_glow", x, curY, contentW, "Magnetic Spotlight Rim",
                Math.round(active.spotlightStrength * 100f) + "%",
                active.spotlightStrength,
                norm -> active.spotlightStrength = norm,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom);

        curY = drawStudioSlider(g, font, "shimmer_speed", x, curY, contentW, "Top Shimmer Bar Speed",
                String.format(Locale.US, "%.1fx", active.shimmerSpeed),
                active.shimmerSpeed / 2.0f,
                norm -> active.shimmerSpeed = norm * 2.0f,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom);

        // --- 5. Juice & Behavior Toggles ---
        curY = drawStudioToggle(g, font, "unify_tabs", x, curY, contentW,
                "Unify All Tab Accents", "Use preset's primary accent across every sidebar tab",
                () -> active.unifyTabAccents, v -> active.unifyTabAccents = v,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom, clickRegistrar);

        curY = drawStudioToggle(g, font, "hud_theme", x, curY, contentW,
                "Force Preset Colors on HUD", "Override Chameleon block tinting with this theme's palette",
                () -> active.themeHudOverride, v -> active.themeHudOverride = v,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom, clickRegistrar);

        curY = drawStudioToggle(g, font, "liquid_phys", x, curY, contentW,
                "Liquid-Spring Physics", "Gliding stretch tab pill, squishy switches & elastic sliders",
                () -> active.liquidPhysics, v -> active.liquidPhysics = v,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom, clickRegistrar);

        curY = drawStudioToggle(g, font, "click_ripples", x, curY, contentW,
                "Tactile Click Ripples", "Expanding glass wave from the exact pixel you click",
                () -> active.clickRipples, v -> active.clickRipples = v,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom, clickRegistrar);

        drawStudioToggle(g, font, "hover_sounds", x, curY, contentW,
                "Subtle Hover Click Sounds", "Featherlight Minecraft click tick when hovering controls",
                () -> active.hoverSounds, v -> active.hoverSounds = v,
                mouseX, mouseY, dt, alpha, accentColor, clipTop, clipBottom, clickRegistrar);

        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 4, listY + 2, listH - 4, scrollCurrent, maxScroll, totalContentH, accentColor, alpha);
    }

    private static void drawPresetCard(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                                       UiThemeConfig.PresetDefinition def, SleekConfig cfg,
                                       int mouseX, int mouseY, float dt, float alpha,
                                       int clipTop, int clipBottom, ClickRegistrar clickRegistrar) {
        UiThemeConfig.UiThemeProfile p = cfg.getThemeForPreset(def.id());
        boolean selected = def.id().equals(cfg.activeUiPreset);
        boolean modified = cfg.isPresetModified(def.id());
        int hitTop = Math.max(y, clipTop);
        int hitBot = Math.min(y + h, clipBottom);
        boolean hovered = hitBot > hitTop && SleekTheme.isHovered(mouseX, mouseY, x, hitTop, w, hitBot - hitTop);
        String key = "preset:" + def.id();
        float hp = updateHover(key, hovered, dt);

        int pAccent = 0xFF000000 | p.primaryAccent;
        int pSecond = 0xFF000000 | p.secondaryAccent;
        int pStatus = 0xFF000000 | p.statusAccent;
        int rad = SleekTheme.cardRadius();

        int bgTop = selected
                ? SleekTheme.lerpColor(SleekTheme.cardBgTop(), SleekTheme.setAlpha(pAccent, 68), 0.35f)
                : SleekTheme.lerpColor(SleekTheme.cardBgTop(), SleekTheme.cardHover(), hp);
        int bgBot = selected
                ? SleekTheme.lerpColor(SleekTheme.cardBg(), SleekTheme.setAlpha(pAccent, 46), 0.25f)
                : SleekTheme.lerpColor(SleekTheme.cardBg(), SleekTheme.cardHover(), hp * 0.75f);
        SleekTheme.fillRoundedVerticalGradient(g, x, y, w, h, rad,
                SleekTheme.withAlpha(bgTop, alpha), SleekTheme.withAlpha(bgBot, alpha));
        SleekTheme.drawRipples(g, key, x, y, w, h, alpha);

        int borderCol = selected
                ? SleekTheme.withAlpha(pAccent, alpha * 0.92f)
                : SleekTheme.withAlpha(SleekTheme.lerpColor(SleekTheme.borderSubtle(), SleekTheme.setAlpha(pAccent, 145), hp), alpha);
        SleekTheme.drawBorder(g, x, y, w, h, borderCol);
        SleekTheme.drawSpotlightBorder(g, x, y, w, h, mouseX, mouseY, pAccent, alpha * 0.85f);

        // Mini live preset preview swatch chip (shows the preset's saved window tint + 3 color dots!)
        int chipX = x + 6;
        int chipY = y + 5;
        int chipW = 24;
        int chipH = 20;
        int chipRad = p.cornerStyle == UiThemeConfig.CORNER_SHARP ? 1 : (p.cornerStyle == UiThemeConfig.CORNER_PILL ? 5 : 3);
        SleekTheme.fillRounded(g, chipX, chipY, chipW, chipH, chipRad,
                SleekTheme.withAlpha(0xFF000000 | p.windowBg, alpha));
        // Mini top shimmer strip inside chip
        g.fill(chipX + 2, chipY + 1, chipX + chipW / 2, chipY + 3, SleekTheme.withAlpha(pAccent, alpha));
        g.fill(chipX + chipW / 2, chipY + 1, chipX + chipW - 2, chipY + 3, SleekTheme.withAlpha(pSecond, alpha));
        // 3 mini palette dots inside chip
        SleekTheme.fillRounded(g, chipX + 3, chipY + 11, 5, 5, 2, SleekTheme.withAlpha(pAccent, alpha));
        SleekTheme.fillRounded(g, chipX + 10, chipY + 11, 5, 5, 2, SleekTheme.withAlpha(pSecond, alpha));
        SleekTheme.fillRounded(g, chipX + 17, chipY + 11, 4, 5, 2, SleekTheme.withAlpha(pStatus, alpha));
        SleekTheme.drawBorder(g, chipX, chipY, chipW, chipH, SleekTheme.withAlpha(SleekTheme.setAlpha(p.borderColor, 76), alpha));

        int textX = chipX + chipW + 6;
        int maxTextW = Math.max(30, w - (textX - x) - (modified ? 26 : 8));
        g.text(font, SleekTheme.trimText(font, def.name(), maxTextW), textX, y + 6,
                SleekTheme.withAlpha(selected ? SleekTheme.textPrimary() : SleekTheme.lerpColor(SleekTheme.textSecondary(), SleekTheme.textPrimary(), Math.max(0.55f, hp)), alpha), false);
        g.text(font, SleekTheme.trimText(font, def.tagline(), w - (textX - x) - 6), textX, y + 17,
                SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);

        if (modified) {
            int dotX = x + w - 22;
            SleekTheme.fillRounded(g, dotX, y + 5, 17, 9, 2, SleekTheme.withAlpha(SleekTheme.setAlpha(pAccent, 42), alpha));
            g.text(font, "ED", dotX + 3, y + 6, SleekTheme.withAlpha(pAccent, alpha), false);
        }

        if (hitBot > hitTop) {
            clickRegistrar.register(key, x, hitTop, w, hitBot - hitTop, () -> {
                cfg.selectUiPreset(def.id());
                hsvCacheRgb = -1;
                SleekTheme.playClickSound(Minecraft.getInstance(), 1.12f);
            });
        }
    }

    private static void drawColorStudioCard(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                                            SleekConfig cfg, UiThemeConfig.UiThemeProfile active,
                                            UiThemeConfig.PresetDefinition activeDef,
                                            int mouseX, int mouseY, float dt, float alpha, int accentColor,
                                            int clipTop, int clipBottom, ClickRegistrar clickRegistrar) {
        SleekTheme.drawGlassCard(g, x, y, w, h, 0.16f, alpha, mouseX, mouseY, accentColor);

        // 7 Channel Selector Chips across the top
        ColorChannel[] channels = ColorChannel.values();
        int pad = 8;
        int gap = 3;
        int chipW = (w - pad * 2 - gap * (channels.length - 1)) / channels.length;
        int chipY = y + 7;
        int chipH = 18;
        for (int i = 0; i < channels.length; i++) {
            ColorChannel ch = channels[i];
            int cx = x + pad + i * (chipW + gap);
            boolean sel = ch == selectedChannel;
            int hitTop = Math.max(chipY, clipTop);
            int hitBot = Math.min(chipY + chipH, clipBottom);
            boolean hov = hitBot > hitTop && SleekTheme.isHovered(mouseX, mouseY, cx, hitTop, chipW, hitBot - hitTop);
            String key = "ch:" + ch.name();
            float hp = updateHover(key, hov, dt);

            int chRgb = getChannelColor(active, ch);
            int chCol = 0xFF000000 | chRgb;
            int bg = sel
                    ? SleekTheme.setAlpha(accentColor, 48)
                    : SleekTheme.lerpColor(SleekTheme.surfaceInset(), SleekTheme.cardHover(), hp);
            SleekTheme.fillRounded(g, cx, chipY, chipW, chipH, SleekTheme.buttonRadius(), SleekTheme.withAlpha(bg, alpha));
            SleekTheme.drawRipples(g, key, cx, chipY, chipW, chipH, alpha);
            SleekTheme.drawBorder(g, cx, chipY, chipW, chipH,
                    SleekTheme.withAlpha(sel ? accentColor : SleekTheme.lerpColor(SleekTheme.borderSubtle(), chCol, hp * 0.65f), alpha));

            // Mini swatch dot + label
            SleekTheme.fillRounded(g, cx + 4, chipY + 5, 7, 8, 2, SleekTheme.withAlpha(chCol, alpha));
            SleekTheme.drawBorder(g, cx + 4, chipY + 5, 7, 8, SleekTheme.withAlpha(0x55FFFFFF, alpha));
            int availTxt = Math.max(8, chipW - 14);
            String lbl = SleekTheme.trimText(font, ch.shortLabel, availTxt);
            g.text(font, lbl, cx + 13, chipY + 5,
                    SleekTheme.withAlpha(sel ? SleekTheme.textPrimary() : SleekTheme.textSecondary(), alpha), false);

            if (hitBot > hitTop) {
                clickRegistrar.register(key, cx, hitTop, chipW, hitBot - hitTop, () -> {
                    selectedChannel = ch;
                    hsvCacheChannel = null;
                    SleekTheme.playClickSound(Minecraft.getInstance(), 1.18f);
                });
            }
        }

        // Sync HSV cache with currently selected channel color
        int curRgb = getChannelColor(active, selectedChannel);
        if (hsvCacheChannel != selectedChannel || hsvCacheRgb != curRgb) {
            float[] hsv = SleekTheme.rgbToHsv(curRgb);
            if (hsv[1] > 0.02f && hsv[2] > 0.02f) {
                cachedHue = hsv[0];
            }
            if (hsv[2] > 0.02f) {
                cachedSat = hsv[1];
            }
            cachedVal = hsv[2];
            hsvCacheChannel = selectedChannel;
            hsvCacheRgb = curRgb;
        }

        // Channel header + Hex readout + Quick Swatches + Reset Color button
        int infoY = chipY + chipH + 7;
        SleekTheme.fillRounded(g, x + pad, infoY, 16, 16, SleekTheme.buttonRadius(),
                SleekTheme.withAlpha(0xFF000000 | curRgb, alpha));
        SleekTheme.drawBorder(g, x + pad, infoY, 16, 16, SleekTheme.withAlpha(SleekTheme.borderHighlight(), alpha));

        String hex = SleekTheme.formatHex(curRgb);
        g.text(font, selectedChannel.shortLabel + "  " + hex, x + pad + 21, infoY + 1,
                SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);
        g.text(font, selectedChannel.desc, x + pad + 21, infoY + 10,
                SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);

        // Reset just this single color channel to preset factory value
        int factoryRgb = getChannelColor(activeDef.factory(), selectedChannel);
        boolean colorChanged = curRgb != factoryRgb;
        int rstW = 54;
        if (infoY + 16 > clipTop && infoY < clipBottom) {
            drawMiniButton(g, font, "ch_reset_col", x + w - pad - rstW, infoY, rstW, 15, "Default",
                    colorChanged, mouseX, mouseY, dt, alpha, accentColor, clickRegistrar, () -> {
                        setChannelColor(active, selectedChannel, factoryRgb);
                        hsvCacheRgb = -1;
                        SleekConfig.save();
                        SleekTheme.playClickSound(Minecraft.getInstance(), 1.0f);
                    });
        }

        // 12 Quick 1-click Swatches row
        int swY = infoY + 21;
        int[] swatches = (selectedChannel == ColorChannel.WINDOW || selectedChannel == ColorChannel.SIDEBAR)
                ? SURFACE_SWATCHES
                : ACCENT_SWATCHES;
        int swGap = 3;
        int swW = (w - pad * 2 - swGap * (swatches.length - 1)) / swatches.length;
        int swH = 12;
        for (int i = 0; i < swatches.length; i++) {
            int sx = x + pad + i * (swW + swGap);
            int swRgb = swatches[i];
            boolean match = swRgb == curRgb;
            int hitTop = Math.max(swY, clipTop);
            int hitBot = Math.min(swY + swH, clipBottom);
            boolean hov = hitBot > hitTop && SleekTheme.isHovered(mouseX, mouseY, sx, hitTop, swW, hitBot - hitTop);

            SleekTheme.fillRounded(g, sx, swY, swW, swH, 2, SleekTheme.withAlpha(0xFF000000 | swRgb, alpha));
            int border = match
                    ? 0xFFFFFFFF
                    : (hov ? SleekTheme.setAlpha(accentColor, 200) : SleekTheme.setAlpha(0xFFFFFF, 46));
            SleekTheme.drawBorder(g, sx, swY, swW, swH, SleekTheme.withAlpha(border, alpha));

            if (hitBot > hitTop) {
                clickRegistrar.register("sw:" + selectedChannel.name() + ":" + i, sx, hitTop, swW, hitBot - hitTop, () -> {
                    setChannelColor(active, selectedChannel, swRgb);
                    hsvCacheRgb = -1;
                    SleekConfig.save();
                    SleekTheme.playClickSound(Minecraft.getInstance(), 1.24f);
                });
            }
        }

        // Interactive HSV Bars (Hue, Saturation, Brightness)
        int barLabelW = 24;
        int barX = x + pad + barLabelW;
        int barW = w - pad * 2 - barLabelW;
        int barH = 11;

        int hueY = swY + swH + 8;
        drawHsvBar(g, font, "hsv_hue", x + pad, hueY, barX, barW, barH, "HUE", cachedHue,
                clipTop, clipBottom, alpha,
                frac -> 0xFF000000 | SleekTheme.hsvToRgb(frac, 1f, 1f),
                norm -> {
                    cachedHue = norm;
                    int rgb = SleekTheme.hsvToRgb(cachedHue, cachedSat, cachedVal);
                    hsvCacheRgb = rgb;
                    setChannelColor(active, selectedChannel, rgb);
                });

        int satY = hueY + barH + 5;
        drawHsvBar(g, font, "hsv_sat", x + pad, satY, barX, barW, barH, "SAT", cachedSat,
                clipTop, clipBottom, alpha,
                frac -> 0xFF000000 | SleekTheme.hsvToRgb(cachedHue, frac, Math.max(0.25f, cachedVal)),
                norm -> {
                    cachedSat = norm;
                    int rgb = SleekTheme.hsvToRgb(cachedHue, cachedSat, cachedVal);
                    hsvCacheRgb = rgb;
                    setChannelColor(active, selectedChannel, rgb);
                });

        int valY = satY + barH + 5;
        drawHsvBar(g, font, "hsv_val", x + pad, valY, barX, barW, barH, "BRI", cachedVal,
                clipTop, clipBottom, alpha,
                frac -> 0xFF000000 | SleekTheme.hsvToRgb(cachedHue, cachedSat, frac),
                norm -> {
                    cachedVal = norm;
                    int rgb = SleekTheme.hsvToRgb(cachedHue, cachedSat, cachedVal);
                    hsvCacheRgb = rgb;
                    setChannelColor(active, selectedChannel, rgb);
                });
    }

    private static void drawHsvBar(GuiGraphicsExtractor g, Font font, String id,
                                   int labelX, int y, int barX, int barW, int barH,
                                   String label, float normValue, int clipTop, int clipBottom, float alpha,
                                   java.util.function.Function<Float, Integer> colorAtFrac,
                                   Consumer<Float> onDrag) {
        g.text(font, label, labelX, y + 2, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);

        int steps = Math.max(12, Math.min(44, barW / 5));
        for (int i = 0; i < steps; i++) {
            int sx = barX + (i * barW) / steps;
            int ex = barX + ((i + 1) * barW) / steps;
            if (ex <= sx) continue;
            float frac = (i + 0.5f) / steps;
            g.fill(sx, y + 1, ex, y + barH - 1, SleekTheme.withAlpha(colorAtFrac.apply(frac), alpha));
        }
        SleekTheme.drawBorder(g, barX, y, barW, barH, SleekTheme.withAlpha(SleekTheme.borderHighlight(), alpha));

        // Crisp glowing thumb indicator
        int thumbX = barX + Math.clamp(Math.round(normValue * (barW - 4)), 0, Math.max(0, barW - 4));
        g.fill(thumbX - 1, y - 1, thumbX + 5, y + barH + 1, SleekTheme.withAlpha(0xCC050810, alpha));
        g.fill(thumbX, y, thumbX + 4, y + barH, SleekTheme.withAlpha(0xFFFFFFFF, alpha));

        int hitTop = Math.max(y - 2, clipTop);
        int hitBot = Math.min(y + barH + 2, clipBottom);
        if (hitBot > hitTop) {
            dragBars.add(new BarDragTarget(id, barX, hitTop, barW, hitBot - hitTop, onDrag));
        }
    }

    private static void drawSegmentedCard(GuiGraphicsExtractor g, Font font, String id,
                                          int x, int y, int w, int h, String title, String[] options,
                                          int selectedIdx, int mouseX, int mouseY, float dt, float alpha,
                                          int accentColor, int clipTop, int clipBottom,
                                          ClickRegistrar clickRegistrar, Consumer<Integer> onSelect) {
        SleekTheme.drawGlassCard(g, x, y, w, h, 0.14f, alpha, mouseX, mouseY, accentColor);
        g.text(font, title, x + 10, y + 5, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);

        int pad = 10;
        int gap = 5;
        int btnY = y + 18;
        int btnH = 16;
        int btnW = (w - pad * 2 - gap * (options.length - 1)) / options.length;
        for (int i = 0; i < options.length; i++) {
            int bx = x + pad + i * (btnW + gap);
            boolean sel = i == selectedIdx;
            int idx = i;
            if (btnY + btnH > clipTop && btnY < clipBottom) {
                drawMiniButton(g, font, "seg:" + id + ":" + i, bx, btnY, btnW, btnH, options[i],
                        sel, mouseX, mouseY, dt, alpha, accentColor, clickRegistrar, () -> {
                            onSelect.accept(idx);
                            SleekTheme.playClickSound(Minecraft.getInstance(), 1.14f);
                        });
            }
        }
    }

    private static int drawStudioSlider(GuiGraphicsExtractor g, Font font, String id, int x, int y, int w,
                                        String title, String valueText, float normVal, Consumer<Float> onDrag,
                                        int mouseX, int mouseY, float dt, float alpha, int accentColor,
                                        int clipTop, int clipBottom) {
        int h = 32;
        if (y + h > clipTop && y < clipBottom) {
            int hitTop = Math.max(y, clipTop);
            int hitBot = Math.min(y + h, clipBottom);
            boolean dragging = activeDrag != null && activeDrag.id().equals("tsld:" + id);
            boolean hovered = dragging || (hitBot > hitTop && SleekTheme.isHovered(mouseX, mouseY, x, hitTop, w, hitBot - hitTop));
            float hp = updateHover("tsld_" + id, hovered, dt);

            SleekTheme.drawGlassCard(g, x, y, w, h, hp, alpha, mouseX, mouseY, accentColor);
            g.text(font, title, x + 10, y + 5, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);
            g.text(font, valueText, x + w - font.width(valueText) - 10, y + 5,
                    SleekTheme.withAlpha(accentColor, alpha), false);

            int sx = x + 10;
            int sy = y + 16;
            int sw = w - 20;
            SleekTheme.drawSlider(g, sx, sy, sw, Math.clamp(normVal, 0f, 1f), hp, dragging, accentColor, alpha);

            int sTop = Math.max(sy - 2, clipTop);
            int sBot = Math.min(sy + 14, clipBottom);
            if (sBot > sTop) {
                dragBars.add(new BarDragTarget("tsld:" + id, sx, sTop, sw, sBot - sTop, onDrag));
            }
        }
        return y + 36;
    }

    private static int drawStudioToggle(GuiGraphicsExtractor g, Font font, String id, int x, int y, int w,
                                        String title, String desc, Supplier<Boolean> getter, Consumer<Boolean> setter,
                                        int mouseX, int mouseY, float dt, float alpha, int accentColor,
                                        int clipTop, int clipBottom, ClickRegistrar clickRegistrar) {
        int h = 30;
        if (y + h > clipTop && y < clipBottom) {
            int hitTop = Math.max(y, clipTop);
            int hitBot = Math.min(y + h, clipBottom);
            boolean hovered = hitBot > hitTop && SleekTheme.isHovered(mouseX, mouseY, x, hitTop, w, hitBot - hitTop);
            boolean enabled = getter.get();
            String key = "ttgl:" + id;
            float hp = updateHover(key, hovered, dt);

            float target = enabled ? 1f : 0f;
            float cur = toggleAnim.getOrDefault(id, target);
            float vel = toggleVel.getOrDefault(id, 0f);
            if (SleekTheme.theme().liquidPhysics) {
                float force = (target - cur) * 340f;
                vel = (vel + force * dt) * (float) Math.exp(-17.5f * dt);
                cur += vel * dt;
                if (Math.abs(target - cur) < 0.002f && Math.abs(vel) < 0.02f) {
                    cur = target;
                    vel = 0f;
                }
            } else {
                cur = SleekTheme.approach(cur, target, 18f, dt);
                vel = 0f;
            }
            toggleAnim.put(id, cur);
            toggleVel.put(id, vel);

            SleekTheme.drawGlassCard(g, x, y, w, h, hp, alpha, mouseX, mouseY, accentColor);
            SleekTheme.drawRipples(g, key, x, y, w, h, alpha);
            g.text(font, title, x + 10, y + 6, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);
            g.text(font, SleekTheme.trimText(font, desc, w - 58), x + 10, y + 17,
                    SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);
            SleekTheme.drawTogglePill(g, x + w - 38, y + 8, enabled, cur, hp, accentColor, alpha, vel);

            if (hitBot > hitTop) {
                clickRegistrar.register(key, x, hitTop, w, hitBot - hitTop, () -> {
                    setter.accept(!getter.get());
                    SleekConfig.save();
                    SleekTheme.playClickSound(Minecraft.getInstance(), getter.get() ? 1.18f : 0.96f);
                });
            }
        }
        return y + 32;
    }

    private static void drawMiniButton(GuiGraphicsExtractor g, Font font, String id, int x, int y, int w, int h,
                                       String label, boolean accent, int mouseX, int mouseY, float dt,
                                       float alpha, int accentColor, ClickRegistrar clickRegistrar, Runnable onClick) {
        boolean hovered = SleekTheme.isHovered(mouseX, mouseY, x, y, w, h);
        float hp = updateHover("mb_" + id, hovered, dt);
        int bg = accent
                ? SleekTheme.lerpColor(SleekTheme.setAlpha(accentColor, 48), SleekTheme.setAlpha(accentColor, 86), hp)
                : SleekTheme.lerpColor(SleekTheme.cardBg(), SleekTheme.cardHover(), hp);
        int border = accent
                ? SleekTheme.lerpColor(accentColor, 0xFFFFFFFF, 0.25f * hp)
                : SleekTheme.lerpColor(SleekTheme.borderSubtle(), SleekTheme.setAlpha(accentColor, 150), hp);

        SleekTheme.fillRounded(g, x, y, w, h, SleekTheme.buttonRadius(), SleekTheme.withAlpha(bg, alpha));
        SleekTheme.drawRipples(g, id, x, y, w, h, alpha);
        SleekTheme.drawBorder(g, x, y, w, h, SleekTheme.withAlpha(border, alpha));

        int textW = font.width(label);
        int textCol = accent
                ? SleekTheme.lerpColor(accentColor, 0xFFFFFFFF, 0.35f + hp * 0.2f)
                : SleekTheme.lerpColor(SleekTheme.textSecondary(), SleekTheme.textPrimary(), Math.max(0.55f, hp));
        g.text(font, label, x + (w - textW) / 2, y + (h - 7) / 2, SleekTheme.withAlpha(textCol, alpha), false);
        clickRegistrar.register(id, x, y, w, h, onClick);
    }

    private static int getChannelColor(UiThemeConfig.UiThemeProfile p, ColorChannel ch) {
        return switch (ch) {
            case PRIMARY -> p.primaryAccent;
            case SECONDARY -> p.secondaryAccent;
            case STATUS -> p.statusAccent;
            case WINDOW -> p.windowBg;
            case SIDEBAR -> p.sidebarBg;
            case BORDER -> p.borderColor;
            case TEXT -> p.textColor;
        };
    }

    private static void setChannelColor(UiThemeConfig.UiThemeProfile p, ColorChannel ch, int rgb) {
        int clean = rgb & 0x00FFFFFF;
        switch (ch) {
            case PRIMARY -> p.primaryAccent = clean;
            case SECONDARY -> p.secondaryAccent = clean;
            case STATUS -> p.statusAccent = clean;
            case WINDOW -> p.windowBg = clean;
            case SIDEBAR -> p.sidebarBg = clean;
            case BORDER -> p.borderColor = clean;
            case TEXT -> p.textColor = clean;
        }
    }

    private static float updateHover(String key, boolean hovered, float dt) {
        float next = SleekTheme.approach(hoverAnim.getOrDefault(key, 0f), hovered ? 1f : 0f, 16f, dt);
        hoverAnim.put(key, next);
        return next;
    }
}
