package com.sleek.ui;

import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.human.HumanPlacer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

public final class SleekHud {
    private SleekHud() {}

    public static void extract(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.gui.hud.isHidden() || !SleekConfig.get().showHud) {
            return;
        }
        if (mc.gui.screen() instanceof SleekDashboardScreen) {
            return;
        }

        Font font = mc.font;
        boolean hasBp = BlueprintManager.hasPlacement();
        int pct = Math.round(BlueprintManager.getProgress() * 100f);

        String layerTag = "";
        if (hasBp && SleekConfig.get().layerByLayer) {
            int layerNum = BlueprintManager.getDisplayLayerNumber();
            int totalLayers = BlueprintManager.getActiveBlueprint().height();
            if (layerNum > 0 && totalLayers > 0) {
                layerTag = "  L" + layerNum + "/" + totalLayers;
            }
        }

        String statusText;
        int dotColor;
        if (SleekClient.isPaused()) {
            statusText = "PAUSED  [P]";
            dotColor = SleekTheme.STATUS_AMBER;
        } else if (HumanPlacer.isRunning()) {
            String live = HumanPlacer.getStatusText();
            statusText = live + layerTag + "  " + pct + "%";
            boolean stalled = live.startsWith("NEED:")
                    || live.startsWith("CANT REACH:")
                    || live.startsWith("FLOATING:")
                    || live.startsWith("FREE ")
                    || live.startsWith("BAG FULL")
                    || live.equals("WAITING");
            dotColor = stalled ? SleekTheme.STATUS_AMBER : SleekTheme.STATUS_GREEN;
        } else if (hasBp) {
            String bpName = SleekTheme.trimText(font, BlueprintManager.getActiveBlueprint().name(), 95);
            statusText = bpName + layerTag + "  " + pct + "%";
            dotColor = SleekTheme.ACCENT_CYAN;
        } else {
            statusText = "IDLE  [RSHIFT]";
            dotColor = SleekTheme.STATUS_GREEN;
        }

        String title = "SLEEK";
        int titleW = font.width(title);
        int statusW = font.width(statusText);
        int boxW = Math.max(130, 14 + titleW + 10 + statusW + 10);
        int boxH = hasBp ? 27 : 22;
        int x = 10;
        int y = 10;

        SleekTheme.fillRounded(graphics, x, y, boxW, boxH, 5, 0xD80C1018);
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.BORDER_SUBTLE);

        // Status dot
        SleekTheme.fillRounded(graphics, x + 7, y + 8, 5, 5, 2, dotColor);

        // Brand title & divider & status
        graphics.text(font, title, x + 16, y + 7, SleekTheme.TEXT_PRIMARY, false);
        graphics.fill(x + 16 + titleW + 5, y + 6, x + 16 + titleW + 6, y + 16, SleekTheme.BORDER_SUBTLE);
        graphics.text(font, statusText, x + 16 + titleW + 10, y + 7, SleekTheme.TEXT_SECONDARY, false);

        // Sleek bottom progress bar when a blueprint is placed
        if (hasBp) {
            int barX = x + 7;
            int barY = y + boxH - 5;
            int barW = boxW - 14;
            SleekTheme.fillRounded(graphics, barX, barY, barW, 2, 1, SleekTheme.CONTROL_BG);
            int fillW = Math.round(barW * BlueprintManager.getProgress());
            if (fillW > 0) {
                SleekTheme.fillRounded(graphics, barX, barY, Math.max(2, fillW), 2, 1, SleekTheme.ACCENT_CYAN);
            }
        }
    }
}