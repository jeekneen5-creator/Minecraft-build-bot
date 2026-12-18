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
    private static long lastFrameNanos = System.nanoTime();
    private static float animTime = 0f;
    private static float fadeAlpha = 0f;
    private static float displayBoxW = 0f;
    private static float displayBoxH = 0f;
    private static float displayProgress = 0f;
    private static float barReveal = 0f;
    private static int displayAccentColor = SleekTheme.ACCENT_CYAN;

    private SleekHud() {}

    public static void resetAnimation() {
        fadeAlpha = 0f;
        displayBoxW = 0f;
        displayBoxH = 0f;
        displayProgress = 0f;
        barReveal = 0f;
        lastFrameNanos = System.nanoTime();
    }

    public static void extract(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.gui.hud.isHidden() || !SleekConfig.get().showHud) {
            fadeAlpha = 0f;
            lastFrameNanos = System.nanoTime();
            return;
        }
        if (mc.gui.screen() instanceof SleekDashboardScreen || mc.gui.screen() instanceof SleekIntroScreen) {
            fadeAlpha = 0f;
            lastFrameNanos = System.nanoTime();
            return;
        }

        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.0001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;

        animTime += dt;
        fadeAlpha = SleekTheme.approach(fadeAlpha, 1f, 9f, dt);
        float easedAlpha = SleekTheme.easeOutCubic(fadeAlpha);
        if (easedAlpha <= 0.01f) return;

        Font font = mc.font;
        boolean hasBp = BlueprintManager.hasPlacement();
        float rawProgress = hasBp ? BlueprintManager.getProgress() : 0f;
        displayProgress = SleekTheme.approach(displayProgress, rawProgress, 10f, dt);
        barReveal = SleekTheme.approach(barReveal, hasBp ? 1f : 0f, 11f, dt);
        int pct = Math.round(rawProgress * 100f);

        String layerTag = "";
        if (hasBp && SleekConfig.get().layerByLayer) {
            int layerNum = BlueprintManager.getDisplayLayerNumber();
            int totalLayers = BlueprintManager.getActiveBlueprint().height();
            if (layerNum > 0 && totalLayers > 0) {
                layerTag = "  L" + layerNum + "/" + totalLayers;
            }
        }

        String statusText;
        int targetAccent;
        if (SleekClient.isPaused()) {
            statusText = "PAUSED  [P]";
            targetAccent = SleekTheme.STATUS_AMBER;
        } else if (HumanPlacer.isRunning()) {
            String live = HumanPlacer.getStatusText();
            statusText = live + layerTag + "  " + pct + "%";
            boolean stalled = live.startsWith("NEED:")
                    || live.startsWith("CANT REACH:")
                    || live.startsWith("FLOATING:")
                    || live.startsWith("FREE ")
                    || live.startsWith("BAG FULL")
                    || live.equals("WAITING");
            targetAccent = stalled ? SleekTheme.STATUS_AMBER : SleekTheme.STATUS_GREEN;
        } else if (hasBp) {
            String bpName = SleekTheme.trimText(font, BlueprintManager.getActiveBlueprint().name(), 95);
            statusText = bpName + layerTag + "  " + pct + "%";
            targetAccent = SleekTheme.ACCENT_CYAN;
        } else {
            statusText = "IDLE  [RSHIFT]";
            targetAccent = SleekTheme.STATUS_GREEN;
        }

        float colorFactor = 1f - (float) Math.exp(-10f * dt);
        displayAccentColor = SleekTheme.lerpColor(displayAccentColor, targetAccent, colorFactor);

        String title = "SLEEK";
        int titleW = font.width(title);
        int statusW = font.width(statusText);
        float targetBoxW = Math.max(138, 19 + titleW + 10 + statusW + 11);
        float targetBoxH = hasBp ? 29f : 23f;

        if (displayBoxW <= 1f) {
            displayBoxW = targetBoxW;
            displayBoxH = targetBoxH;
        } else {
            displayBoxW = SleekTheme.approach(displayBoxW, targetBoxW, 14f, dt);
            displayBoxH = SleekTheme.approach(displayBoxH, targetBoxH, 14f, dt);
        }

        int boxW = Math.round(displayBoxW);
        int boxH = Math.round(displayBoxH);
        int slideOffset = Math.round((1f - SleekTheme.easeOutQuint(fadeAlpha)) * -8f);
        int x = 10 + slideOffset;
        int y = 10;

        // Soft drop shadow + obsidian glass gradient container
        SleekTheme.drawShadow(graphics, x, y, boxW, boxH, 6, 3, easedAlpha * 0.85f);
        SleekTheme.fillRoundedVerticalGradient(graphics, x, y, boxW, boxH, 6,
                SleekTheme.withAlpha(0xE8111827, easedAlpha),
                SleekTheme.withAlpha(0xE00B0F17, easedAlpha));
        // Subtle top specular highlight
        if (boxW > 14) {
            graphics.fill(x + 6, y + 1, x + boxW - 6, y + 2, SleekTheme.withAlpha(0x1CFFFFFF, easedAlpha));
        }
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, easedAlpha));

        // Left live-status accent strip
        SleekTheme.fillRounded(graphics, x + 2, y + 5, 2, Math.max(6, boxH - 10), 1,
                SleekTheme.withAlpha(displayAccentColor, easedAlpha * 0.9f));

        // Clipped interior so smooth width transitions never overflow the rounded border
        graphics.enableScissor(x + 4, y + 1, x + boxW - 3, y + boxH - 1);

        // Breathing glowing status dot
        SleekTheme.drawGlowDot(graphics, x + 10, y + 9, 5, displayAccentColor, animTime, easedAlpha);

        // Brand title, divider & live status text
        int textX = x + 19;
        graphics.text(font, title, textX, y + 7, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, easedAlpha), false);
        graphics.fill(textX + titleW + 5, y + 6, textX + titleW + 6, y + 16,
                SleekTheme.withAlpha(SleekTheme.BORDER_HIGHLIGHT, easedAlpha));
        graphics.text(font, statusText, textX + titleW + 10, y + 7,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, easedAlpha), false);

        // Animated shimmering bottom progress bar when a blueprint is placed
        if (barReveal > 0.03f) {
            int barX = x + 9;
            int barY = y + boxH - 6;
            int barW = Math.max(12, boxW - 18);
            SleekTheme.drawAnimatedProgressBar(graphics, barX, barY, barW, 3,
                    displayProgress, animTime, easedAlpha * barReveal);
        }

        graphics.disableScissor();
    }
}