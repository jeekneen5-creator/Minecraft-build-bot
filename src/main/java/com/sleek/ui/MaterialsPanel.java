package com.sleek.ui;

import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.Comparator;
import java.util.List;

public final class MaterialsPanel {

    @FunctionalInterface
    public interface ClickRegistrar {
        void add(int x, int y, int w, int h, Runnable action);
    }

    private static boolean showRemainingOnly = false;
    private static double scrollOffset = 0;

    private MaterialsPanel() {}

    public static void scroll(double scrollY) {
        scrollOffset -= scrollY * 22.0;
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, ClickRegistrar clicks) {
        Blueprint bp = BlueprintManager.getActiveBlueprint();
        if (bp == null) {
            SleekTheme.fillRounded(g, x, y, w, h, 6, 0x900A0D14);
            SleekTheme.drawBorder(g, x, y, w, h, SleekTheme.BORDER_SUBTLE);
            String m1 = "No blueprint selected";
            String m2 = "Load a blueprint or Test Hut in the Blueprints tab";
            g.text(font, m1, x + (w - font.width(m1)) / 2, y + h / 2 - 10, SleekTheme.TEXT_PRIMARY, false);
            g.text(font, m2, x + (w - font.width(m2)) / 2, y + h / 2 + 4, SleekTheme.TEXT_MUTED, false);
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

        // Clean top header bar
        int topH = 24;
        SleekTheme.fillRounded(g, x, y, w, topH, 5, SleekTheme.CARD_BG);
        SleekTheme.drawBorder(g, x, y, w, topH, SleekTheme.BORDER_SUBTLE);

        String suffix = "  •  " + totalCount + " blocks (" + entries.size() + " types)";
        int maxNameW = Math.max(48, w - 84 - font.width(suffix));
        String header = SleekTheme.trimText(font, bp.name(), maxNameW) + suffix;
        g.text(font, header, x + 9, y + 8, SleekTheme.TEXT_PRIMARY, false);

        // Simple Total / Left switch
        int chipW = 68;
        int chipX = x + w - chipW - 4;
        int chipY = y + 3;
        boolean chipHover = SleekTheme.isHovered(mouseX, mouseY, chipX, chipY, chipW, 18);
        SleekTheme.fillRounded(g, chipX, chipY, chipW, 18, 4,
                showRemainingOnly ? 0x3538BDF8 : (chipHover ? SleekTheme.CARD_HOVER : SleekTheme.CONTROL_BG));
        SleekTheme.drawBorder(g, chipX, chipY, chipW, 18,
                showRemainingOnly ? SleekTheme.ACCENT_CYAN : SleekTheme.BORDER_SUBTLE);
        String chipLabel = showRemainingOnly ? "Left Only" : "Full Build";
        g.text(font, chipLabel, chipX + (chipW - font.width(chipLabel)) / 2, chipY + 5,
                showRemainingOnly ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_SECONDARY, false);
        clicks.add(chipX, chipY, chipW, 18, () -> {
            showRemainingOnly = !showRemainingOnly;
            scrollOffset = 0;
        });

        // Clean scrollable block list
        int listY = y + topH + 8;
        int listH = h - topH - 8;
        SleekTheme.fillRounded(g, x, listY, w, listH, 6, 0x900A0D14);
        SleekTheme.drawBorder(g, x, listY, w, listH, SleekTheme.BORDER_SUBTLE);

        if (entries.isEmpty()) {
            String msg = "All blocks placed!";
            g.text(font, msg, x + (w - font.width(msg)) / 2, listY + listH / 2 - 4, SleekTheme.STATUS_GREEN, false);
            return;
        }

        int rowH = 26;
        int gap = 4;
        int pad = 7;
        int totalContentH = entries.size() * (rowH + gap) + pad;
        int maxScroll = Math.max(0, totalContentH - listH);
        scrollOffset = Math.clamp(scrollOffset, 0, maxScroll);
        int rightPad = maxScroll > 0 ? (pad + 6) : pad;

        g.enableScissor(x + 2, listY + 2, x + w - 2, listY + listH - 2);
        int curY = listY + pad - (int) scrollOffset;

        for (MaterialTracker.MaterialEntry entry : entries) {
            int rowX = x + pad;
            int rowW = w - pad - rightPad;
            if (curY + rowH >= listY && curY <= listY + listH) {
                boolean hovered = mouseY >= listY && mouseY <= listY + listH
                        && SleekTheme.isHovered(mouseX, mouseY, rowX, curY, rowW, rowH);

                SleekTheme.fillRounded(g, rowX, curY, rowW, rowH, 5, hovered ? SleekTheme.CARD_HOVER : SleekTheme.CARD_BG);
                SleekTheme.drawBorder(g, rowX, curY, rowW, rowH, hovered ? SleekTheme.BORDER_ACCENT : SleekTheme.BORDER_SUBTLE);

                // 3D Block / Item Icon
                g.item(entry.iconStack(), rowX + 6, curY + 5);

                // Block / Item Name
                int count = showRemainingOnly ? entry.remainingToPlace() : entry.totalRequired();
                int maxStack = Math.max(1, entry.iconStack().getMaxStackSize());
                String countText = (count >= maxStack && maxStack > 1)
                        ? ("x " + count + "  (" + entry.formatCount(count) + ")")
                        : ("x " + count);

                int countW = font.width(countText);
                String name = SleekTheme.trimText(font, entry.displayName(), Math.max(30, rowW - countW - 44));
                g.text(font, name, rowX + 27, curY + 9, SleekTheme.TEXT_PRIMARY, false);

                // Crisp right-aligned count badge
                SleekTheme.drawBadge(g, font, countText, rowX + rowW - countW - 18, curY + 6,
                        0x2638BDF8, SleekTheme.ACCENT_CYAN);
            }
            curY += rowH + gap;
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 6, listY + 5, listH - 10, scrollOffset, maxScroll, totalContentH);
    }
}