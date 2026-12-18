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
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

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
    private static int displayChameleonColor = SleekTheme.ACCENT_INDIGO;

    // Visor inertia parallax state
    private static float prevPlayerYaw = Float.NaN;
    private static float prevPlayerPitch = Float.NaN;
    private static float visorOffsetX = 0f;
    private static float visorOffsetY = 0f;

    // Mechanical rolling odometer readouts
    private static final SleekTheme.OdometerText mainLayerOdometer = new SleekTheme.OdometerText();
    private static final SleekTheme.OdometerText mainPctOdometer = new SleekTheme.OdometerText();
    private static final SleekTheme.OdometerText reqChipOdometer = new SleekTheme.OdometerText();
    private static final SleekTheme.OdometerText reqCountOdometer = new SleekTheme.OdometerText();

    // 3D hologram crystal card fade
    private static float holoFadeAlpha = 0f;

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
        holoFadeAlpha = 0f;
        displayBoxW = 0f;
        displayBoxH = 0f;
        displayProgress = 0f;
        barReveal = 0f;
        prevPlayerYaw = Float.NaN;
        prevPlayerPitch = Float.NaN;
        visorOffsetX = 0f;
        visorOffsetY = 0f;
        displayAccentColor = SleekTheme.ACCENT_CYAN;
        displayChameleonColor = SleekTheme.ACCENT_INDIGO;
        mainLayerOdometer.reset();
        mainPctOdometer.reset();
        SleekHologramCard.reset();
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
        reqChipOdometer.reset();
        reqCountOdometer.reset();
    }

    public static void extract(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        SleekConfig cfg = SleekConfig.get();
        boolean showMain = cfg.showHud;
        boolean hasBp = BlueprintManager.hasPlacement();
        boolean showHolo = cfg.showHud && cfg.showHologramHud && hasBp;
        boolean showReq = cfg.showBlockRequirementsHud && hasBp;

        if (mc.player == null || mc.gui.hud.isHidden() || (!showMain && !showReq && !showHolo)) {
            fadeAlpha = 0f;
            holoFadeAlpha = 0f;
            reqFadeAlpha = 0f;
            prevPlayerYaw = Float.NaN;
            prevPlayerPitch = Float.NaN;
            lastFrameNanos = System.nanoTime();
            return;
        }
        if (mc.gui.screen() instanceof SleekDashboardScreen || mc.gui.screen() instanceof SleekIntroScreen) {
            fadeAlpha = 0f;
            holoFadeAlpha = 0f;
            reqFadeAlpha = 0f;
            prevPlayerYaw = Float.NaN;
            prevPlayerPitch = Float.NaN;
            lastFrameNanos = System.nanoTime();
            return;
        }

        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.0001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;
        animTime += dt;

        // Visor Inertia: subtle spring-damped HUD parallax responding to turn rate & vertical motion
        updateVisorInertia(mc, dt);
        int baseX = 10 + Math.round(visorOffsetX);
        int baseY = 10 + Math.round(visorOffsetY);

        Font font = mc.font;
        int nextTopY = baseY;

        if (showMain) {
            fadeAlpha = SleekTheme.approach(fadeAlpha, 1f, 9f, dt);
            float easedAlpha = SleekTheme.easeOutCubic(fadeAlpha);
            if (easedAlpha > 0.01f) {
                int mainH = renderMainStatusPill(graphics, mc, font, hasBp, baseX, baseY, dt, easedAlpha);
                nextTopY = baseY + mainH + 7;
            }
        } else {
            fadeAlpha = 0f;
        }

        if (showHolo) {
            holoFadeAlpha = SleekTheme.approach(holoFadeAlpha, 1f, 8.5f, dt);
            float holoAlpha = SleekTheme.easeOutCubic(holoFadeAlpha);
            if (holoAlpha > 0.01f && graphics.guiHeight() >= nextTopY + 120) {
                int slideHoloX = baseX + Math.round((1f - SleekTheme.easeOutQuint(holoFadeAlpha)) * -8f);
                int holoH = SleekHologramCard.render(graphics, mc, font, slideHoloX, nextTopY,
                        displayAccentColor, displayChameleonColor,
                        visorOffsetX * 0.35f, visorOffsetY * 0.35f,
                        animTime, dt, holoAlpha);
                if (holoH > 0) {
                    nextTopY += holoH + 7;
                }
            }
        } else {
            holoFadeAlpha = 0f;
        }

        if (showReq) {
            reqFadeAlpha = SleekTheme.approach(reqFadeAlpha, 1f, 9f, dt);
            float reqAlpha = SleekTheme.easeOutCubic(reqFadeAlpha);
            if (reqAlpha > 0.01f) {
                renderBlockRequirementTab(graphics, mc, font, baseX, nextTopY, dt, reqAlpha);
            }
        } else {
            resetRequirementTracker();
        }
    }

    private static void updateVisorInertia(Minecraft mc, float dt) {
        if (mc.player == null) return;
        float yaw = mc.player.getYRot();
        float pitch = mc.player.getXRot();
        float targetX = 0f;
        float targetY = 0f;

        if (!Float.isNaN(prevPlayerYaw)) {
            float dyaw = Mth.wrapDegrees(yaw - prevPlayerYaw);
            float dpitch = pitch - prevPlayerPitch;
            float invDt = Math.min(80f, 1f / Math.max(0.004f, dt));
            float yawRate = dyaw * invDt;
            float pitchRate = dpitch * invDt;
            targetX = Mth.clamp(-yawRate * 0.018f, -4.0f, 4.0f);
            targetY = Mth.clamp(-pitchRate * 0.016f, -3.0f, 3.0f);
        }
        prevPlayerYaw = yaw;
        prevPlayerPitch = pitch;

        Vec3 vel = mc.player.getDeltaMovement();
        targetY = Mth.clamp(targetY + (float) Mth.clamp(-vel.y * 4.5, -2.2, 2.2), -4.0f, 4.0f);

        visorOffsetX = SleekTheme.approach(visorOffsetX, targetX, 11f, dt);
        visorOffsetY = SleekTheme.approach(visorOffsetY, targetY, 11f, dt);
    }

    private static int resolveChameleonTarget(Minecraft mc, int fallback) {
        SleekConfig cfg = SleekConfig.get();
        if (!cfg.chameleonHud || mc.level == null) return fallback;

        if (AutoDigController.isRunning()) {
            BlockPos digPos = AutoDigController.getCurrentTargetPos();
            if (digPos != null && mc.level.isLoaded(digPos)) {
                return SleekTheme.deriveChameleonAccent(mc.level.getBlockState(digPos), mc.level, digPos, fallback);
            }
        }
        if (HumanPlacer.isRunning() || BlueprintManager.hasPlacement()) {
            BlockState targetState = HumanPlacer.getCurrentTargetState();
            BlockPos targetPos = HumanPlacer.getCurrentTargetPos();
            if (targetState != null && !targetState.isAir()) {
                return SleekTheme.deriveChameleonAccent(targetState, mc.level, targetPos, fallback);
            }
        }
        return fallback;
    }

    private static int renderMainStatusPill(GuiGraphicsExtractor graphics, Minecraft mc, Font font,
                                            boolean hasBp, int baseX, int baseY, float dt, float easedAlpha) {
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
                layerTag = "L" + layerNum + "/" + totalLayers;
            }
        }

        String statusPrefix;
        String layerText = "";
        String pctText = "";
        int baseStatusAccent;
        if (SleekClient.isPaused()) {
            statusPrefix = "PAUSED  [P]";
            baseStatusAccent = SleekTheme.STATUS_AMBER;
        } else if (AutoDigController.isRunning()) {
            String live = AutoDigController.getStatusText();
            statusPrefix = live;
            pctText = pct + "%";
            boolean stalled = live.startsWith("LOW ")
                    || live.startsWith("NO ")
                    || live.startsWith("CANT ")
                    || live.startsWith("NEED")
                    || live.equals("STALLED");
            baseStatusAccent = stalled ? SleekTheme.STATUS_AMBER : SleekTheme.STATUS_GREEN;
        } else if (HumanPlacer.isRunning()) {
            String live = HumanPlacer.getStatusText();
            statusPrefix = live;
            layerText = layerTag;
            pctText = pct + "%";
            boolean stalled = live.startsWith("NEED:")
                    || live.startsWith("CANT REACH:")
                    || live.startsWith("FLOATING:")
                    || live.startsWith("FREE ")
                    || live.startsWith("BAG FULL")
                    || live.equals("WAITING");
            baseStatusAccent = stalled ? SleekTheme.STATUS_AMBER : SleekTheme.STATUS_GREEN;
        } else if (hasBp) {
            String bpName = SleekTheme.trimText(font, BlueprintManager.getActiveBlueprint().name(), 95);
            statusPrefix = bpName;
            layerText = layerTag;
            pctText = pct + "%";
            baseStatusAccent = SleekTheme.ACCENT_CYAN;
        } else {
            statusPrefix = "IDLE  [RSHIFT]";
            baseStatusAccent = SleekTheme.STATUS_GREEN;
        }

        mainLayerOdometer.update(layerText, dt);
        mainPctOdometer.update(pctText, dt);

        int rawChameleon = resolveChameleonTarget(mc, baseStatusAccent);
        int targetAccent = (SleekConfig.get().chameleonHud && baseStatusAccent != SleekTheme.STATUS_AMBER)
                ? SleekTheme.lerpColor(baseStatusAccent, rawChameleon, 0.58f)
                : baseStatusAccent;
        int targetChameleon = SleekConfig.get().chameleonHud ? rawChameleon : SleekTheme.ACCENT_INDIGO;

        float colorFactor = 1f - (float) Math.exp(-8f * dt);
        displayAccentColor = SleekTheme.lerpColor(displayAccentColor, targetAccent, colorFactor);
        displayChameleonColor = SleekTheme.lerpColor(displayChameleonColor, targetChameleon, colorFactor);

        String title = "SLEEK";
        int titleW = font.width(title);
        int gapW = font.width("  ");
        int layerW = layerText.isEmpty() ? 0 : gapW + Math.max(font.width(layerText), mainLayerOdometer.width(font));
        int pctW = pctText.isEmpty() ? 0 : gapW + Math.max(font.width(pctText), mainPctOdometer.width(font));
        int statusW = font.width(statusPrefix) + layerW + pctW;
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
        int x = baseX + slideOffset;
        int y = baseY;

        SleekTheme.drawShadow(graphics, x, y, boxW, boxH, 6, 3, easedAlpha * 0.85f);
        SleekTheme.fillRoundedVerticalGradient(graphics, x, y, boxW, boxH, 6,
                SleekTheme.withAlpha(0xE8111827, easedAlpha),
                SleekTheme.withAlpha(0xE00B0F17, easedAlpha));
        if (boxW > 14) {
            int sheenCol = SleekTheme.lerpColor(0x1CFFFFFF, displayChameleonColor, 0.34f);
            graphics.fill(x + 6, y + 1, x + boxW - 6, y + 2, SleekTheme.withAlpha(sheenCol, easedAlpha * 0.55f));
        }
        int rimCol = SleekTheme.lerpColor(SleekTheme.BORDER_SUBTLE, displayChameleonColor, 0.25f);
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.withAlpha(rimCol, easedAlpha));

        SleekTheme.fillRounded(graphics, x + 2, y + 5, 2, Math.max(6, boxH - 10), 1,
                SleekTheme.withAlpha(displayAccentColor, easedAlpha * 0.92f));

        graphics.enableScissor(x + 4, y + 1, x + boxW - 3, y + boxH - 1);

        SleekTheme.drawGlowDot(graphics, x + 10, y + 9, 5, displayAccentColor, animTime, easedAlpha);

        int textX = x + 19;
        graphics.text(font, title, textX, y + 7, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, easedAlpha), false);
        graphics.fill(textX + titleW + 5, y + 6, textX + titleW + 6, y + 16,
                SleekTheme.withAlpha(SleekTheme.BORDER_HIGHLIGHT, easedAlpha));
        int drawX = textX + titleW + 10;
        graphics.text(font, statusPrefix, drawX, y + 7,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, easedAlpha), false);
        drawX += font.width(statusPrefix);
        if (!layerText.isEmpty()) {
            drawX += gapW;
            mainLayerOdometer.draw(graphics, font, drawX, y + 7, SleekTheme.TEXT_SECONDARY, easedAlpha);
            drawX += mainLayerOdometer.width(font);
        }
        if (!pctText.isEmpty()) {
            drawX += gapW;
            mainPctOdometer.draw(graphics, font, drawX, y + 7, SleekTheme.TEXT_SECONDARY, easedAlpha);
        }

        if (barReveal > 0.03f) {
            int barX = x + 9;
            int barY = y + boxH - 6;
            int barW = Math.max(12, boxW - 18);
            SleekTheme.drawAnimatedProgressBar(graphics, barX, barY, barW, 3,
                    displayProgress, animTime, displayAccentColor, displayChameleonColor, easedAlpha * barReveal);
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
                                                  int baseX, int topY, float dt, float alpha) {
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
            reqChipOdometer.reset();
            reqCountOdometer.reset();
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
        int defaultAccent = SleekConfig.get().chameleonHud ? displayChameleonColor : SleekTheme.ACCENT_CYAN;
        int targetAccent = (celebrating || allComplete) ? SleekTheme.STATUS_GREEN : defaultAccent;
        float colorFactor = 1f - (float) Math.exp(-10f * dt);
        reqDisplayAccent = SleekTheme.lerpColor(reqDisplayAccent, targetAccent, colorFactor);

        int slideInX = Math.round((1f - SleekTheme.easeOutQuint(reqFadeAlpha)) * -8f);
        int x = baseX + slideInX;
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
        String countMain;
        String stackSuffix = "";
        if (celebrating) {
            countMain = "COMPLETED";
        } else {
            countMain = reqTrackedStocked + "/" + reqTrackedNeeded;
            int remToStock = Math.max(0, reqTrackedNeeded - reqTrackedStocked);
            int maxStack = Math.max(1, reqTrackedIcon.getMaxStackSize());
            if (remToStock >= maxStack && maxStack > 1) {
                int stacks = remToStock / maxStack;
                int rem = remToStock % maxStack;
                String stackHint = rem == 0 ? (stacks + "s") : (stacks + "s+" + rem);
                stackSuffix = " (" + stackHint + ")";
            }
        }
        reqChipOdometer.update(progressChip, dt);
        reqCountOdometer.update(countMain, dt);

        int badgeTextW = Math.max(font.width(countMain), reqCountOdometer.width(font)) + font.width(stackSuffix);
        int countBadgeW = badgeTextW + 10;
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

        int chipW = Math.max(font.width(progressChip), reqChipOdometer.width(font)) + 8;
        SleekTheme.fillRounded(graphics, x + boxW - chipW - 8, y + 4, chipW, 11, 3,
                SleekTheme.withAlpha(0x22FFFFFF, alpha));
        reqChipOdometer.draw(graphics, font, x + boxW - chipW - 4, y + 6, SleekTheme.TEXT_SECONDARY, alpha);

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

        int badgeBg = celebrating ? 0x3434D399 : SleekTheme.setAlpha(reqDisplayAccent, 42);
        int badgeFg = celebrating ? SleekTheme.STATUS_GREEN : reqDisplayAccent;
        int badgeX = x + boxW - countBadgeW - 8;
        SleekTheme.fillRounded(graphics, badgeX, rowY, countBadgeW, 13, 3, SleekTheme.withAlpha(badgeBg, rowAlpha));
        reqCountOdometer.draw(graphics, font, badgeX + 5, rowY + 3, badgeFg, rowAlpha);
        if (!stackSuffix.isEmpty()) {
            graphics.text(font, stackSuffix, badgeX + 5 + reqCountOdometer.width(font), rowY + 3,
                    SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, rowAlpha * 0.9f), false);
        }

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
            SleekTheme.drawAnimatedProgressBar(graphics, barX, barY, barW, 3, reqDisplayFrac, animTime,
                    reqDisplayAccent, displayChameleonColor, alpha);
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
            int sheen = SleekTheme.lerpColor(0x1CFFFFFF, accentColor, 0.30f);
            graphics.fill(x + 6, y + 1, x + boxW - 6, y + 2, SleekTheme.withAlpha(sheen, alpha * 0.52f));
        }
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, alpha));
        SleekTheme.fillRounded(graphics, x + 2, y + 5, 2, Math.max(6, boxH - 10), 1,
                SleekTheme.withAlpha(accentColor, alpha * 0.92f));
    }
}