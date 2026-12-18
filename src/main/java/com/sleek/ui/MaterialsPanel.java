package com.sleek.ui;

import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import com.sleek.config.SleekConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.Item;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MaterialsPanel {

    @FunctionalInterface
    public interface ClickRegistrar {
        void add(int x, int y, int w, int h, Runnable action);
    }

    private static boolean showRemainingOnly = false;
    private static double targetScroll = 0.0;
    private static double displayScroll = 0.0;
    private static float chipHoverAnim = 0f;
    private static float reqToggleHoverAnim = 0f;
    private static float reqToggleAnim = -1f;
    private static float animTime = 0f;
    private static final Map<String, Float> rowHoverAnim = new HashMap<>();
    private static final Map<Item, Boolean> prevCompleteState = new HashMap<>();
    private static final Map<Item, Float> completionShimmer = new HashMap<>();

    private MaterialsPanel() {}

    public static void scroll(double scrollY) {
        targetScroll -= scrollY * 26.0;
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, ClickRegistrar clicks) {
        render(g, font, x, y, w, h, mouseX, mouseY, 0.016f, 1f, SleekTheme.ACCENT_EMERALD, clicks);
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, float dt, float alpha, ClickRegistrar clicks) {
        render(g, font, x, y, w, h, mouseX, mouseY, dt, alpha, SleekTheme.ACCENT_EMERALD, clicks);
    }

    private static void drawOnScreenReqToggle(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                                              int mouseX, int mouseY, float dt, float alpha, int accentColor,
                                              ClickRegistrar clicks) {
        SleekConfig cfg = SleekConfig.get();
        boolean enabled = cfg.showBlockRequirementsHud;
        boolean hovered = SleekTheme.isHovered(mouseX, mouseY, x, y, w, h);
        reqToggleHoverAnim = SleekTheme.approach(reqToggleHoverAnim, hovered ? 1f : 0f, 16f, dt);
        if (reqToggleAnim < 0f) {
            reqToggleAnim = enabled ? 1f : 0f;
        } else {
            reqToggleAnim = SleekTheme.approach(reqToggleAnim, enabled ? 1f : 0f, 16f, dt);
        }

        SleekTheme.drawGlassCard(g, x, y, w, h, reqToggleHoverAnim, alpha, mouseX, mouseY, accentColor);
        String title = SleekTheme.trimText(font, "Show On-Screen Block List Requirements", Math.max(80, w - 54));
        String sub = SleekTheme.trimText(font, "Shows 1 item at a time until stocked in marked storage (skips water)", Math.max(80, w - 54));
        g.text(font, title, x + 10, y + 5, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        g.text(font, sub, x + 10, y + 16, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);
        SleekTheme.drawTogglePill(g, x + w - 38, y + (h - 14) / 2, enabled, reqToggleAnim, reqToggleHoverAnim, accentColor, alpha);
        clicks.add(x, y, w, h, () -> {
            cfg.showBlockRequirementsHud = !cfg.showBlockRequirementsHud;
            SleekConfig.save();
            SleekTheme.playClickSound(Minecraft.getInstance(), cfg.showBlockRequirementsHud ? 1.14f : 0.92f);
        });
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, float dt, float alpha, int accentColor, ClickRegistrar clicks) {
        animTime += dt;
        Blueprint bp = BlueprintManager.getActiveBlueprint();
        int reqToggleH = 28;
        if (bp == null) {
            drawOnScreenReqToggle(g, font, x, y, w, reqToggleH, mouseX, mouseY, dt, alpha, accentColor, clicks);
            int emptyY = y + reqToggleH + 6;
            int emptyH = Math.max(40, h - reqToggleH - 6);
            SleekTheme.fillRounded(g, x, emptyY, w, emptyH, 6, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));
            SleekTheme.drawBorder(g, x, emptyY, w, emptyH, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, alpha));
            String m1 = "No blueprint selected";
            String m2 = "Load a blueprint or Test Hut in the Blueprints tab";
            g.text(font, m1, x + (w - font.width(m1)) / 2, emptyY + emptyH / 2 - 10,
                    SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            g.text(font, m2, x + (w - font.width(m2)) / 2, emptyY + emptyH / 2 + 4,
                    SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);
            return;
        }

        List<MaterialTracker.MaterialEntry> entries = MaterialTracker.computeLiveMaterials().stream()
                .filter(e -> !showRemainingOnly || e.remainingToPlace() > 0)
                .sorted(Comparator
                        .comparingInt((MaterialTracker.MaterialEntry e) -> showRemainingOnly ? e.remainingToPlace() : e.totalRequired())
                        .reversed()
                        .thenComparing(MaterialTracker.MaterialEntry::displayName))
                .toList();

        int totalCount = 0;
        for (MaterialTracker.MaterialEntry e : entries) {
            totalCount += showRemainingOnly ? e.remainingToPlace() : e.totalRequired();
        }

        // Top summary card with real-block-color Schematic Palette Strip mosaic
        int topH = entries.isEmpty() ? 26 : 37;
        SleekTheme.drawGlassCard(g, x, y, w, topH, 0.16f, alpha, mouseX, mouseY, accentColor);

        // Draw Schematic Palette Strip first so we know if the user is hovering a specific color swatch
        MaterialTracker.MaterialEntry hoveredSwatch = null;
        int hoveredSwatchColor = accentColor;
        float hoveredSwatchPct = 0f;
        if (!entries.isEmpty() && totalCount > 0) {
            int stripX = x + 10;
            int stripY = y + 26;
            int stripW = Math.max(24, w - 20);
            int stripH = 6;
            SleekTheme.fillRounded(g, stripX, stripY, stripW, stripH, 3, SleekTheme.withAlpha(SleekTheme.CONTROL_BG, alpha));

            int curSegX = stripX;
            int segEnd = stripX + stripW;
            int drawn = 0;
            for (int i = 0; i < entries.size() && curSegX < segEnd; i++) {
                MaterialTracker.MaterialEntry e = entries.get(i);
                int cnt = showRemainingOnly ? e.remainingToPlace() : e.totalRequired();
                if (cnt <= 0) continue;
                float frac = (float) cnt / totalCount;
                int segW = (i == entries.size() - 1)
                        ? (segEnd - curSegX)
                        : Math.max(2, Math.round(stripW * frac));
                if (curSegX + segW > segEnd) segW = segEnd - curSegX;
                if (segW <= 0) continue;

                int swatchCol = SleekTheme.deriveItemPaletteColor(e.item(), accentColor);
                boolean swatchHover = SleekTheme.isHovered(mouseX, mouseY, curSegX, stripY - 2, segW, stripH + 4);
                if (swatchHover) {
                    hoveredSwatch = e;
                    hoveredSwatchColor = swatchCol;
                    hoveredSwatchPct = frac * 100f;
                }
                int drawCol = swatchHover ? SleekTheme.lerpColor(swatchCol, 0xFFFFFFFF, 0.30f) : swatchCol;
                g.fill(curSegX, stripY, curSegX + segW, stripY + stripH, SleekTheme.withAlpha(drawCol, alpha));
                if (swatchHover) {
                    g.fill(curSegX, stripY - 1, curSegX + segW, stripY, SleekTheme.withAlpha(0xFFFFFFFF, alpha * 0.9f));
                }
                // Crisp 1px obsidian divider between color swatches
                if (drawn > 0 && segW >= 3) {
                    g.fill(curSegX, stripY, curSegX + 1, stripY + stripH, SleekTheme.withAlpha(0x88080B12, alpha));
                }
                curSegX += segW;
                drawn++;
                if (drawn >= 28 && curSegX < segEnd) {
                    g.fill(curSegX, stripY, segEnd, stripY + stripH, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha * 0.7f));
                    break;
                }
            }
            // Subtle glossy top highlight across the palette mosaic
            g.fill(stripX + 1, stripY, segEnd - 1, stripY + 1, SleekTheme.withAlpha(0x28FFFFFF, alpha));
        }

        // Smooth Total / Left switch chip
        int chipW = 70;
        int chipX = x + w - chipW - 6;
        int chipY = y + 4;
        boolean chipHover = SleekTheme.isHovered(mouseX, mouseY, chipX, chipY, chipW, 17);
        chipHoverAnim = SleekTheme.approach(chipHoverAnim, chipHover ? 1f : 0f, 16f, dt);

        if (hoveredSwatch != null) {
            SleekTheme.fillRounded(g, x + 10, y + 9, 7, 7, 2, SleekTheme.withAlpha(hoveredSwatchColor, alpha));
            String pctStr = String.format(Locale.US, "  %.1f%%", hoveredSwatchPct);
            String swLabel = SleekTheme.trimText(font, hoveredSwatch.displayName(), Math.max(40, (chipX - (x + 22)) - font.width(pctStr) - 6));
            g.text(font, swLabel, x + 21, y + 9, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            g.text(font, pctStr, x + 21 + font.width(swLabel), y + 9, SleekTheme.withAlpha(hoveredSwatchColor, alpha), false);
        } else {
            String suffix = "  •  " + totalCount + " blk (" + entries.size() + ")";
            int maxNameW = Math.max(48, w - 88 - font.width(suffix));
            String header = SleekTheme.trimText(font, bp.name(), maxNameW) + suffix;
            g.text(font, header, x + 10, y + 9, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        }

        int chipBg = showRemainingOnly
                ? SleekTheme.lerpColor(SleekTheme.setAlpha(accentColor, 48), SleekTheme.setAlpha(accentColor, 76), chipHoverAnim)
                : SleekTheme.lerpColor(SleekTheme.CONTROL_BG, SleekTheme.CARD_HOVER, chipHoverAnim);
        int chipBorder = showRemainingOnly
                ? accentColor
                : SleekTheme.lerpColor(SleekTheme.BORDER_SUBTLE, SleekTheme.setAlpha(accentColor, 160), chipHoverAnim);

        SleekTheme.fillRounded(g, chipX, chipY, chipW, 17, 4, SleekTheme.withAlpha(chipBg, alpha));
        SleekTheme.drawBorder(g, chipX, chipY, chipW, 17, SleekTheme.withAlpha(chipBorder, alpha));
        String chipLabel = showRemainingOnly ? "Left Only" : "Full Build";
        int chipText = showRemainingOnly
                ? accentColor
                : SleekTheme.lerpColor(SleekTheme.TEXT_SECONDARY, SleekTheme.TEXT_PRIMARY, chipHoverAnim);
        g.text(font, chipLabel, chipX + (chipW - font.width(chipLabel)) / 2, chipY + 5,
                SleekTheme.withAlpha(chipText, alpha), false);
        clicks.add(chipX, chipY, chipW, 17, () -> {
            showRemainingOnly = !showRemainingOnly;
            targetScroll = 0.0;
        });

        // On-Screen Block List Requirements toggle bar
        int toggleY = y + topH + 5;
        drawOnScreenReqToggle(g, font, x, toggleY, w, reqToggleH, mouseX, mouseY, dt, alpha, accentColor, clicks);

        // Scrollable material list container
        int listY = toggleY + reqToggleH + 5;
        int listH = Math.max(48, h - (listY - y));
        SleekTheme.fillRounded(g, x, listY, w, listH, 6, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));
        SleekTheme.drawBorder(g, x, listY, w, listH, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, alpha));

        if (entries.isEmpty()) {
            String msg = "All blocks placed!";
            g.text(font, msg, x + (w - font.width(msg)) / 2, listY + listH / 2 - 4,
                    SleekTheme.withAlpha(SleekTheme.STATUS_GREEN, alpha), false);
            return;
        }

        int rowH = 29;
        int gap = 4;
        int pad = 7;
        int totalContentH = entries.size() * (rowH + gap) + pad;
        int maxScroll = Math.max(0, totalContentH - listH);
        targetScroll = Math.clamp(targetScroll, 0.0, maxScroll);
        displayScroll = SleekTheme.approachDouble(displayScroll, targetScroll, 15.0, dt);
        int rightPad = maxScroll > 0 ? (pad + 6) : pad;

        g.enableScissor(x + 2, listY + 2, x + w - 2, listY + listH - 2);
        int curY = listY + pad - (int) Math.round(displayScroll);

        int rowIndex = 0;
        for (MaterialTracker.MaterialEntry entry : entries) {
            boolean complete = entry.remainingToPlace() <= 0;
            Item item = entry.item();
            Boolean wasComplete = prevCompleteState.put(item, complete);
            if (complete && wasComplete != null && !wasComplete) {
                completionShimmer.put(item, 0.001f);
            }
            float shimmerP = completionShimmer.getOrDefault(item, 0f);
            if (shimmerP > 0f) {
                shimmerP += dt * 1.45f;
                if (shimmerP >= 1f) {
                    completionShimmer.remove(item);
                    shimmerP = 0f;
                } else {
                    completionShimmer.put(item, shimmerP);
                }
            }

            int rowX = x + pad;
            int rowW = w - pad - rightPad;
            if (curY + rowH >= listY && curY <= listY + listH) {
                boolean hovered = mouseY >= listY && mouseY <= listY + listH
                        && SleekTheme.isHovered(mouseX, mouseY, rowX, curY, rowW, rowH);
                String key = entry.displayName();
                float hp = SleekTheme.approach(rowHoverAnim.getOrDefault(key, 0f), hovered ? 1f : 0f, 15f, dt);
                rowHoverAnim.put(key, hp);

                float doneFrac = entry.totalRequired() > 0
                        ? Math.clamp((float) (entry.totalRequired() - entry.remainingToPlace()) / entry.totalRequired(), 0f, 1f)
                        : 1f;

                int rowAccent = complete ? SleekTheme.STATUS_GREEN : accentColor;
                SleekTheme.drawGlassCard(g, rowX, curY, rowW, rowH, hp, alpha, mouseX, mouseY, rowAccent);

                // Completion emerald shimmer sweep (instant celebration on hitting 100% + gentle ambient pulse)
                if (shimmerP > 0f) {
                    SleekTheme.drawSpecularSweep(g, rowX, curY, rowW, rowH, shimmerP, SleekTheme.STATUS_GREEN, alpha * 1.15f);
                } else if (complete) {
                    float periodic = (animTime * 0.24f + rowIndex * 0.17f) % 1.8f;
                    if (periodic < 0.75f) {
                        SleekTheme.drawSpecularSweep(g, rowX, curY, rowW, rowH, periodic / 0.75f,
                                SleekTheme.STATUS_GREEN, alpha * 0.45f);
                    }
                }

                // 3D Block / Item Icon
                g.item(entry.iconStack(), rowX + 7, curY + 6);

                // Count badge text
                int count = showRemainingOnly ? entry.remainingToPlace() : entry.totalRequired();
                int maxStack = Math.max(1, entry.iconStack().getMaxStackSize());
                String countText = complete && !showRemainingOnly
                        ? "DONE  (" + entry.totalRequired() + ")"
                        : ((count >= maxStack && maxStack > 1)
                        ? ("x " + count + "  (" + entry.formatCount(count) + ")")
                        : ("x " + count));

                int countW = font.width(countText);
                int nameAreaW = Math.max(30, rowW - countW - 48);
                String name = SleekTheme.trimText(font, entry.displayName(), nameAreaW);
                g.text(font, name, rowX + 28, curY + 6,
                        SleekTheme.withAlpha(complete ? SleekTheme.STATUS_GREEN : SleekTheme.TEXT_PRIMARY, alpha), false);

                // Compact per-material completion bar beneath item name
                int barX = rowX + 28;
                int barY = curY + 19;
                int barW = Math.min(124, Math.max(36, nameAreaW - 8));
                SleekTheme.fillRounded(g, barX, barY, barW, 3, 1, SleekTheme.withAlpha(SleekTheme.CONTROL_BG, alpha));
                int barFill = Math.round(barW * doneFrac);
                if (barFill > 0) {
                    int fillCol = complete ? SleekTheme.STATUS_GREEN : SleekTheme.deriveItemPaletteColor(item, accentColor);
                    SleekTheme.fillRounded(g, barX, barY, Math.max(3, barFill), 3, 1, SleekTheme.withAlpha(fillCol, alpha));
                    // Subtle twinkling sparkle pixels along completed bars
                    if (complete && barW >= 24) {
                        float sp = 0.5f + 0.5f * (float) Math.sin(animTime * 4.5f + rowIndex * 1.9f);
                        int sx1 = barX + (int) (((animTime * 22f + rowIndex * 17f) % (barW - 4)));
                        g.fill(sx1, barY, sx1 + 2, barY + 1, SleekTheme.setAlpha(0xFFFFFFFF, Math.round(160f * sp * alpha)));
                    }
                }

                // Right-aligned count badge
                int badgeBg = complete ? 0x2834D399 : SleekTheme.setAlpha(accentColor, 38);
                int badgeTxt = complete ? SleekTheme.STATUS_GREEN : accentColor;
                SleekTheme.drawBadge(g, font, countText, rowX + rowW - countW - 18, curY + 8,
                        SleekTheme.withAlpha(badgeBg, alpha), SleekTheme.withAlpha(badgeTxt, alpha));
            }
            curY += rowH + gap;
            rowIndex++;
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 6, listY + 5, listH - 10, displayScroll, maxScroll, totalContentH, accentColor, alpha);
    }
}