package com.sleek.ui;

import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import com.sleek.config.SleekConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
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
    private static final Map<String, Float> rowHoverAnim = new HashMap<>();

    private MaterialsPanel() {}

    public static void scroll(double scrollY) {
        targetScroll -= scrollY * 26.0;
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, ClickRegistrar clicks) {
        render(g, font, x, y, w, h, mouseX, mouseY, 0.016f, 1f, clicks);
    }

    private static void drawOnScreenReqToggle(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                                              int mouseX, int mouseY, float dt, float alpha, ClickRegistrar clicks) {
        SleekConfig cfg = SleekConfig.get();
        boolean enabled = cfg.showBlockRequirementsHud;
        boolean hovered = SleekTheme.isHovered(mouseX, mouseY, x, y, w, h);
        reqToggleHoverAnim = SleekTheme.approach(reqToggleHoverAnim, hovered ? 1f : 0f, 16f, dt);
        if (reqToggleAnim < 0f) {
            reqToggleAnim = enabled ? 1f : 0f;
        } else {
            reqToggleAnim = SleekTheme.approach(reqToggleAnim, enabled ? 1f : 0f, 16f, dt);
        }

        SleekTheme.drawGlassCard(g, x, y, w, h, reqToggleHoverAnim, alpha);
        String title = SleekTheme.trimText(font, "Show On-Screen Block List Requirements", Math.max(80, w - 54));
        String sub = SleekTheme.trimText(font, "Shows 1 item at a time until stocked in marked storage (skips water)", Math.max(80, w - 54));
        g.text(font, title, x + 10, y + 5, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        g.text(font, sub, x + 10, y + 16, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);
        SleekTheme.drawTogglePill(g, x + w - 38, y + (h - 14) / 2, enabled, reqToggleAnim, reqToggleHoverAnim, alpha);
        clicks.add(x, y, w, h, () -> {
            cfg.showBlockRequirementsHud = !cfg.showBlockRequirementsHud;
            SleekConfig.save();
            SleekTheme.playClickSound(Minecraft.getInstance(), cfg.showBlockRequirementsHud ? 1.14f : 0.92f);
        });
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, float dt, float alpha, ClickRegistrar clicks) {
        Blueprint bp = BlueprintManager.getActiveBlueprint();
        int reqToggleH = 28;
        if (bp == null) {
            drawOnScreenReqToggle(g, font, x, y, w, reqToggleH, mouseX, mouseY, dt, alpha, clicks);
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

        // Top summary header bar
        int topH = 26;
        SleekTheme.drawGlassCard(g, x, y, w, topH, 0.15f, alpha);

        String suffix = "  •  " + totalCount + " blocks (" + entries.size() + " types)";
        int maxNameW = Math.max(48, w - 88 - font.width(suffix));
        String header = SleekTheme.trimText(font, bp.name(), maxNameW) + suffix;
        g.text(font, header, x + 10, y + 9, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);

        // Smooth Total / Left switch chip
        int chipW = 70;
        int chipX = x + w - chipW - 5;
        int chipY = y + 4;
        boolean chipHover = SleekTheme.isHovered(mouseX, mouseY, chipX, chipY, chipW, 18);
        chipHoverAnim = SleekTheme.approach(chipHoverAnim, chipHover ? 1f : 0f, 16f, dt);

        int chipBg = showRemainingOnly
                ? SleekTheme.lerpColor(0x3038BDF8, 0x4838BDF8, chipHoverAnim)
                : SleekTheme.lerpColor(SleekTheme.CONTROL_BG, SleekTheme.CARD_HOVER, chipHoverAnim);
        int chipBorder = showRemainingOnly
                ? SleekTheme.ACCENT_CYAN
                : SleekTheme.lerpColor(SleekTheme.BORDER_SUBTLE, SleekTheme.BORDER_ACCENT, chipHoverAnim);

        SleekTheme.fillRounded(g, chipX, chipY, chipW, 18, 4, SleekTheme.withAlpha(chipBg, alpha));
        SleekTheme.drawBorder(g, chipX, chipY, chipW, 18, SleekTheme.withAlpha(chipBorder, alpha));
        String chipLabel = showRemainingOnly ? "Left Only" : "Full Build";
        int chipText = showRemainingOnly
                ? SleekTheme.ACCENT_CYAN
                : SleekTheme.lerpColor(SleekTheme.TEXT_SECONDARY, SleekTheme.TEXT_PRIMARY, chipHoverAnim);
        g.text(font, chipLabel, chipX + (chipW - font.width(chipLabel)) / 2, chipY + 5,
                SleekTheme.withAlpha(chipText, alpha), false);
        clicks.add(chipX, chipY, chipW, 18, () -> {
            showRemainingOnly = !showRemainingOnly;
            targetScroll = 0.0;
        });

        // On-Screen Block List Requirements toggle bar
        int toggleY = y + topH + 6;
        drawOnScreenReqToggle(g, font, x, toggleY, w, reqToggleH, mouseX, mouseY, dt, alpha, clicks);

        // Scrollable material list container
        int listY = toggleY + reqToggleH + 6;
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

        for (MaterialTracker.MaterialEntry entry : entries) {
            int rowX = x + pad;
            int rowW = w - pad - rightPad;
            if (curY + rowH >= listY && curY <= listY + listH) {
                boolean hovered = mouseY >= listY && mouseY <= listY + listH
                        && SleekTheme.isHovered(mouseX, mouseY, rowX, curY, rowW, rowH);
                String key = entry.displayName();
                float hp = SleekTheme.approach(rowHoverAnim.getOrDefault(key, 0f), hovered ? 1f : 0f, 15f, dt);
                rowHoverAnim.put(key, hp);

                boolean complete = entry.remainingToPlace() <= 0;
                float doneFrac = entry.totalRequired() > 0
                        ? Math.clamp((float) (entry.totalRequired() - entry.remainingToPlace()) / entry.totalRequired(), 0f, 1f)
                        : 1f;

                SleekTheme.drawGlassCard(g, rowX, curY, rowW, rowH, hp, alpha);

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
                    int fillCol = complete ? SleekTheme.STATUS_GREEN : SleekTheme.ACCENT_CYAN;
                    SleekTheme.fillRounded(g, barX, barY, Math.max(3, barFill), 3, 1, SleekTheme.withAlpha(fillCol, alpha));
                }

                // Right-aligned count badge
                int badgeBg = complete ? 0x2834D399 : 0x2638BDF8;
                int badgeTxt = complete ? SleekTheme.STATUS_GREEN : SleekTheme.ACCENT_CYAN;
                SleekTheme.drawBadge(g, font, countText, rowX + rowW - countW - 18, curY + 8,
                        SleekTheme.withAlpha(badgeBg, alpha), SleekTheme.withAlpha(badgeTxt, alpha));
            }
            curY += rowH + gap;
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 6, listY + 5, listH - 10, displayScroll, maxScroll, totalContentH, alpha);
    }
}