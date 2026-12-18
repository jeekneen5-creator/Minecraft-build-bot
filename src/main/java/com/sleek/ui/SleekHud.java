package com.sleek.ui;

import com.sleek.SleekClient;
import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import com.sleek.config.SleekConfig;
import com.sleek.human.AutoDigController;
import com.sleek.human.HumanPlacer;
import com.sleek.survival.SurvivalSupplyManager;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.Comparator;
import java.util.List;

public final class SleekHud {
    private static long lastFrameNanos = System.nanoTime();
    private static float animTime = 0f;
    private static float fadeAlpha = 0f;
    private static float displayBoxW = 0f;
    private static float displayBoxH = 0f;
    private static float displayProgress = 0f;
    private static float barReveal = 0f;
    private static int displayAccentColor = SleekTheme.ACCENT_CYAN;

    // On-screen Block List Requirements tracker state
    private static Blueprint reqLastBlueprint = null;
    private static Item reqTrackedItem = null;
    private static ItemStack reqTrackedIcon = ItemStack.EMPTY;
    private static String reqTrackedName = "";
    private static int reqTrackedNeeded = 0;
    private static int reqTrackedStocked = 0;
    private static float reqCompletedTimer = 0f;
    private static float reqFadeAlpha = 0f;
    private static float reqItemSlide = 1f;
    private static float reqDisplayFrac = 0f;
    private static float reqDisplayW = 0f;
    private static float reqDisplayH = 0f;
    private static int reqDisplayAccent = SleekTheme.ACCENT_CYAN;

    private SleekHud() {}

    public static void resetAnimation() {
        fadeAlpha = 0f;
        displayBoxW = 0f;
        displayBoxH = 0f;
        displayProgress = 0f;
        barReveal = 0f;
        resetRequirementTracker();
        lastFrameNanos = System.nanoTime();
    }

    private static void resetRequirementTracker() {
        reqLastBlueprint = null;
        reqTrackedItem = null;
        reqTrackedIcon = ItemStack.EMPTY;
        reqTrackedName = "";
        reqTrackedNeeded = 0;
        reqTrackedStocked = 0;
        reqCompletedTimer = 0f;
        reqFadeAlpha = 0f;
        reqItemSlide = 1f;
        reqDisplayFrac = 0f;
        reqDisplayW = 0f;
        reqDisplayH = 0f;
        reqDisplayAccent = SleekTheme.ACCENT_CYAN;
    }

    public static void extract(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        SleekConfig cfg = SleekConfig.get();
        boolean showMain = cfg.showHud;
        boolean hasBp = BlueprintManager.hasPlacement();
        boolean showReq = cfg.showBlockRequirementsHud && hasBp;

        if (mc.player == null || mc.gui.hud.isHidden() || (!showMain && !showReq)) {
            fadeAlpha = 0f;
            reqFadeAlpha = 0f;
            lastFrameNanos = System.nanoTime();
            return;
        }
        if (mc.gui.screen() instanceof SleekDashboardScreen || mc.gui.screen() instanceof SleekIntroScreen) {
            fadeAlpha = 0f;
            reqFadeAlpha = 0f;
            lastFrameNanos = System.nanoTime();
            return;
        }

        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.0001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;
        animTime += dt;

        Font font = mc.font;
        int nextTopY = 10;

        if (showMain) {
            fadeAlpha = SleekTheme.approach(fadeAlpha, 1f, 9f, dt);
            float easedAlpha = SleekTheme.easeOutCubic(fadeAlpha);
            if (easedAlpha > 0.01f) {
                int mainH = renderMainStatusPill(graphics, font, hasBp, dt, easedAlpha);
                nextTopY = 10 + mainH + 7;
            }
        } else {
            fadeAlpha = 0f;
        }

        if (showReq) {
            reqFadeAlpha = SleekTheme.approach(reqFadeAlpha, 1f, 9f, dt);
            float reqAlpha = SleekTheme.easeOutCubic(reqFadeAlpha);
            if (reqAlpha > 0.01f) {
                renderBlockRequirementTab(graphics, mc, font, nextTopY, dt, reqAlpha);
            }
        } else {
            resetRequirementTracker();
        }
    }

    private static int renderMainStatusPill(GuiGraphicsExtractor graphics, Font font, boolean hasBp, float dt, float easedAlpha) {
        boolean diggingSession = AutoDigController.isSessionActive();
        float rawProgress = diggingSession
                ? AutoDigController.getDigProgress()
                : (hasBp ? BlueprintManager.getProgress() : 0f);
        displayProgress = SleekTheme.approach(displayProgress, rawProgress, 10f, dt);
        barReveal = SleekTheme.approach(barReveal, hasBp ? 1f : 0f, 11f, dt);
        int pct = Math.round(rawProgress * 100f);

        String layerTag = "";
        if (hasBp && !diggingSession && SleekConfig.get().layerByLayer) {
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
        } else if (AutoDigController.isRunning()) {
            String live = AutoDigController.getStatusText();
            statusText = live + "  " + pct + "%";
            boolean stalled = live.startsWith("LOW ")
                    || live.startsWith("NO ")
                    || live.startsWith("CANT ")
                    || live.startsWith("NEED")
                    || live.equals("STALLED");
            targetAccent = stalled ? SleekTheme.STATUS_AMBER : SleekTheme.STATUS_GREEN;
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

        SleekTheme.drawShadow(graphics, x, y, boxW, boxH, 6, 3, easedAlpha * 0.85f);
        SleekTheme.fillRoundedVerticalGradient(graphics, x, y, boxW, boxH, 6,
                SleekTheme.withAlpha(0xE8111827, easedAlpha),
                SleekTheme.withAlpha(0xE00B0F17, easedAlpha));
        if (boxW > 14) {
            graphics.fill(x + 6, y + 1, x + boxW - 6, y + 2, SleekTheme.withAlpha(0x1CFFFFFF, easedAlpha));
        }
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, easedAlpha));

        SleekTheme.fillRounded(graphics, x + 2, y + 5, 2, Math.max(6, boxH - 10), 1,
                SleekTheme.withAlpha(displayAccentColor, easedAlpha * 0.9f));

        graphics.enableScissor(x + 4, y + 1, x + boxW - 3, y + boxH - 1);

        SleekTheme.drawGlowDot(graphics, x + 10, y + 9, 5, displayAccentColor, animTime, easedAlpha);

        int textX = x + 19;
        graphics.text(font, title, textX, y + 7, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, easedAlpha), false);
        graphics.fill(textX + titleW + 5, y + 6, textX + titleW + 6, y + 16,
                SleekTheme.withAlpha(SleekTheme.BORDER_HIGHLIGHT, easedAlpha));
        graphics.text(font, statusText, textX + titleW + 10, y + 7,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, easedAlpha), false);

        if (barReveal > 0.03f) {
            int barX = x + 9;
            int barY = y + boxH - 6;
            int barW = Math.max(12, boxW - 18);
            SleekTheme.drawAnimatedProgressBar(graphics, barX, barY, barW, 3,
                    displayProgress, animTime, easedAlpha * barReveal);
        }

        graphics.disableScissor();
        return boxH;
    }

    /**
     * Step-by-step on-screen material requirement tab. Displays one non-water block/item at a time,
     * tracks live counts inside all marked supply storage (chests, barrels, shulker boxes), flashes
     * "COMPLETED" when enough is stocked, and automatically advances to the next needed item.
     */
    private static void renderBlockRequirementTab(GuiGraphicsExtractor graphics, Minecraft mc, Font font,
                                                  int topY, float dt, float alpha) {
        Blueprint activeBp = BlueprintManager.getActiveBlueprint();
        if (activeBp == null) return;
        if (activeBp != reqLastBlueprint) {
            reqLastBlueprint = activeBp;
            reqTrackedItem = null;
            reqTrackedIcon = ItemStack.EMPTY;
            reqTrackedName = "";
            reqTrackedNeeded = 0;
            reqTrackedStocked = 0;
            reqCompletedTimer = 0f;
            reqItemSlide = 0f;
            reqDisplayFrac = 0f;
        }

        List<MaterialTracker.MaterialEntry> nonWater = MaterialTracker.computeLiveMaterials().stream()
                .filter(e -> e.item() != Items.WATER_BUCKET)
                .sorted(Comparator
                        .comparingInt(MaterialTracker.MaterialEntry::totalRequired)
                        .reversed()
                        .thenComparing(MaterialTracker.MaterialEntry::displayName))
                .toList();

        if (nonWater.isEmpty()) return;

        int totalTypes = nonWater.size();
        int doneTypes = 0;
        MaterialTracker.MaterialEntry firstPending = null;
        MaterialTracker.MaterialEntry currentEntry = null;

        for (MaterialTracker.MaterialEntry entry : nonWater) {
            int needed = entry.remainingToPlace();
            int stocked = SurvivalSupplyManager.countItemInMarkedStorage(entry.item());
            boolean satisfied = needed <= 0 || stocked >= needed;
            if (satisfied) {
                doneTypes++;
            } else if (firstPending == null) {
                firstPending = entry;
            }
            if (reqTrackedItem != null && entry.item() == reqTrackedItem) {
                currentEntry = entry;
            }
        }

        // Advance / celebrate state machine
        if (reqCompletedTimer > 0f) {
            reqCompletedTimer = Math.max(0f, reqCompletedTimer - dt);
            if (reqCompletedTimer <= 0f) {
                if (firstPending != null) {
                    selectRequirementEntry(firstPending);
                } else {
                    reqTrackedItem = null;
                }
            }
        } else if (reqTrackedItem != null) {
            int liveNeeded = currentEntry != null ? currentEntry.remainingToPlace() : 0;
            int liveStocked = SurvivalSupplyManager.countItemInMarkedStorage(reqTrackedItem);
            if (liveNeeded <= 0 || liveStocked >= liveNeeded) {
                reqTrackedStocked = Math.max(reqTrackedNeeded, liveStocked);
                reqCompletedTimer = 2.1f;
                SleekTheme.playClickSound(mc, 1.32f);
            } else {
                reqTrackedNeeded = liveNeeded;
                reqTrackedStocked = liveStocked;
                reqTrackedIcon = currentEntry.iconStack();
                reqTrackedName = currentEntry.displayName();
            }
        } else if (firstPending != null) {
            selectRequirementEntry(firstPending);
        }

        reqItemSlide = Math.min(1f, reqItemSlide + dt * 5.2f);
        float itemEase = SleekTheme.easeOutQuint(reqItemSlide);

        boolean celebrating = reqCompletedTimer > 0f;
        boolean allComplete = !celebrating && firstPending == null;
        int targetAccent = (celebrating || allComplete) ? SleekTheme.STATUS_GREEN : SleekTheme.ACCENT_CYAN;
        float colorFactor = 1f - (float) Math.exp(-10f * dt);
        reqDisplayAccent = SleekTheme.lerpColor(reqDisplayAccent, targetAccent, colorFactor);

        int slideInX = Math.round((1f - SleekTheme.easeOutQuint(reqFadeAlpha)) * -8f);
        int x = 10 + slideInX;
        int y = topY;

        if (allComplete) {
            String leftLabel = "BLOCK LIST";
            String badgeTxt = "ALL COMPLETED";
            int badgeW = font.width(badgeTxt) + 10;
            float targetW = Math.max(166f, 20 + font.width(leftLabel) + 12 + badgeW + 10);
            float targetH = 26f;
            if (reqDisplayW <= 1f) {
                reqDisplayW = targetW;
                reqDisplayH = targetH;
            } else {
                reqDisplayW = SleekTheme.approach(reqDisplayW, targetW, 13f, dt);
                reqDisplayH = SleekTheme.approach(reqDisplayH, targetH, 13f, dt);
            }
            int boxW = Math.round(reqDisplayW);
            int boxH = Math.round(reqDisplayH);

            drawRequirementShell(graphics, x, y, boxW, boxH, reqDisplayAccent, alpha);
            graphics.enableScissor(x + 4, y + 1, x + boxW - 3, y + boxH - 1);
            SleekTheme.drawGlowDot(graphics, x + 10, y + 10, 5, SleekTheme.STATUS_GREEN, animTime, alpha);
            graphics.text(font, leftLabel, x + 19, y + 9, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            SleekTheme.drawBadge(graphics, font, badgeTxt, x + boxW - badgeW - 8, y + 6,
                    SleekTheme.withAlpha(0x3234D399, alpha), SleekTheme.withAlpha(SleekTheme.STATUS_GREEN, alpha));
            graphics.disableScissor();
            return;
        }

        int markedChests = SurvivalSupplyManager.getMarkedStorageCount();
        String headerLabel = celebrating ? "COMPLETED!" : "NEXT REQUIREMENT";
        String progressChip = doneTypes + "/" + totalTypes;
        String countRight;
        if (celebrating) {
            countRight = "COMPLETED";
        } else {
            int remToStock = Math.max(0, reqTrackedNeeded - reqTrackedStocked);
            int maxStack = Math.max(1, reqTrackedIcon.getMaxStackSize());
            if (remToStock >= maxStack && maxStack > 1) {
                int stacks = remToStock / maxStack;
                int rem = remToStock % maxStack;
                String stackHint = rem == 0 ? (stacks + "s") : (stacks + "s+" + rem);
                countRight = reqTrackedStocked + "/" + reqTrackedNeeded + " (" + stackHint + ")";
            } else {
                countRight = reqTrackedStocked + "/" + reqTrackedNeeded;
            }
        }

        int countBadgeW = font.width(countRight) + 10;
        String trimmedName = SleekTheme.trimText(font, reqTrackedName, 118);
        int neededRowW = 30 + font.width(trimmedName) + 10 + countBadgeW + 10;
        int neededTopW = 20 + font.width(headerLabel) + 14 + font.width(progressChip) + 18;
        float targetW = Math.max(204f, Math.min(276f, Math.max(neededRowW, neededTopW)));
        float targetH = (markedChests == 0 && !celebrating) ? 53f : 44f;

        if (reqDisplayW <= 1f) {
            reqDisplayW = targetW;
            reqDisplayH = targetH;
        } else {
            reqDisplayW = SleekTheme.approach(reqDisplayW, targetW, 13f, dt);
            reqDisplayH = SleekTheme.approach(reqDisplayH, targetH, 13f, dt);
        }

        float rawFrac = celebrating
                ? 1f
                : (reqTrackedNeeded > 0 ? Math.clamp((float) reqTrackedStocked / reqTrackedNeeded, 0f, 1f) : 1f);
        reqDisplayFrac = SleekTheme.approach(reqDisplayFrac, rawFrac, 11f, dt);

        int boxW = Math.round(reqDisplayW);
        int boxH = Math.round(reqDisplayH);

        drawRequirementShell(graphics, x, y, boxW, boxH, reqDisplayAccent, alpha);
        graphics.enableScissor(x + 4, y + 1, x + boxW - 3, y + boxH - 1);

        // Top mini header row
        SleekTheme.drawGlowDot(graphics, x + 10, y + 7, 5, reqDisplayAccent, animTime, alpha);
        int headerCol = celebrating ? SleekTheme.STATUS_GREEN : SleekTheme.TEXT_MUTED;
        graphics.text(font, headerLabel, x + 19, y + 6, SleekTheme.withAlpha(headerCol, alpha), false);

        int chipW = font.width(progressChip) + 8;
        SleekTheme.fillRounded(graphics, x + boxW - chipW - 8, y + 4, chipW, 11, 3,
                SleekTheme.withAlpha(0x22FFFFFF, alpha));
        graphics.text(font, progressChip, x + boxW - chipW - 4, y + 6,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha), false);

        // Animated item row (glides up smoothly when advancing to the next requirement)
        int rowShiftY = Math.round((1f - itemEase) * 6f);
        float rowAlpha = alpha * Math.min(1f, itemEase * 1.35f);
        int rowY = y + 18 + rowShiftY;

        if (!reqTrackedIcon.isEmpty()) {
            graphics.item(reqTrackedIcon, x + 9, rowY - 1);
        }
        int nameMaxW = Math.max(46, boxW - 30 - countBadgeW - 14);
        String nameLabel = SleekTheme.trimText(font, reqTrackedName, nameMaxW);
        int nameCol = celebrating ? SleekTheme.STATUS_GREEN : SleekTheme.TEXT_PRIMARY;
        graphics.text(font, nameLabel, x + 29, rowY + 3, SleekTheme.withAlpha(nameCol, rowAlpha), false);

        int badgeBg = celebrating ? 0x3434D399 : 0x2638BDF8;
        int badgeFg = celebrating ? SleekTheme.STATUS_GREEN : SleekTheme.ACCENT_CYAN;
        SleekTheme.drawBadge(graphics, font, countRight, x + boxW - countBadgeW - 8, rowY,
                SleekTheme.withAlpha(badgeBg, rowAlpha), SleekTheme.withAlpha(badgeFg, rowAlpha));

        if (markedChests == 0 && !celebrating) {
            String hint = SleekTheme.trimText(font, "Mark storage chests in Survival tab", boxW - 20);
            graphics.text(font, hint, x + 10, y + boxH - 16,
                    SleekTheme.withAlpha(SleekTheme.STATUS_AMBER, alpha * 0.9f), false);
        }

        // Bottom live stocking progress bar
        int barX = x + 9;
        int barY = y + boxH - 6;
        int barW = Math.max(16, boxW - 18);
        if (celebrating) {
            SleekTheme.fillRounded(graphics, barX, barY, barW, 3, 1,
                    SleekTheme.withAlpha(SleekTheme.STATUS_GREEN, alpha));
        } else {
            SleekTheme.drawAnimatedProgressBar(graphics, barX, barY, barW, 3, reqDisplayFrac, animTime, alpha);
        }

        graphics.disableScissor();
    }

    private static void selectRequirementEntry(MaterialTracker.MaterialEntry entry) {
        reqTrackedItem = entry.item();
        reqTrackedIcon = entry.iconStack();
        reqTrackedName = entry.displayName();
        reqTrackedNeeded = entry.remainingToPlace();
        reqTrackedStocked = SurvivalSupplyManager.countItemInMarkedStorage(entry.item());
        reqItemSlide = 0f;
        reqDisplayFrac = reqTrackedNeeded > 0
                ? Math.clamp((float) reqTrackedStocked / reqTrackedNeeded, 0f, 1f)
                : 0f;
    }

    private static void drawRequirementShell(GuiGraphicsExtractor graphics, int x, int y, int boxW, int boxH,
                                             int accentColor, float alpha) {
        SleekTheme.drawShadow(graphics, x, y, boxW, boxH, 6, 3, alpha * 0.85f);
        SleekTheme.fillRoundedVerticalGradient(graphics, x, y, boxW, boxH, 6,
                SleekTheme.withAlpha(0xE8111827, alpha),
                SleekTheme.withAlpha(0xE00B0F17, alpha));
        if (boxW > 14) {
            graphics.fill(x + 6, y + 1, x + boxW - 6, y + 2, SleekTheme.withAlpha(0x1CFFFFFF, alpha));
        }
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, alpha));
        SleekTheme.fillRounded(graphics, x + 2, y + 5, 2, Math.max(6, boxH - 10), 1,
                SleekTheme.withAlpha(accentColor, alpha * 0.92f));
    }
}