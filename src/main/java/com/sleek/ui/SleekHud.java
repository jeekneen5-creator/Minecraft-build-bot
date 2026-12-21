package com.sleek.ui;

import com.sleek.SleekClient;
import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import com.sleek.config.SleekConfig;
import com.sleek.human.AutoDigController;
import com.sleek.human.DigSessionRecorder;
import com.sleek.human.HumanPlacer;
import com.sleek.survival.SurvivalSupplyManager;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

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

    // Mechanical rolling odometer readouts
    private static final SleekTheme.OdometerText mainLayerOdometer = new SleekTheme.OdometerText();
    private static final SleekTheme.OdometerText mainPctOdometer = new SleekTheme.OdometerText();
    private static final SleekTheme.OdometerText reqChipOdometer = new SleekTheme.OdometerText();
    private static final SleekTheme.OdometerText reqCountOdometer = new SleekTheme.OdometerText();

    // Next Block Target pill state
    private static float nextBlockFadeAlpha = 0f;
    private static float nextBlockDisplayW = 0f;
    private static int nextBlockDisplayAccent = SleekTheme.ACCENT_CYAN;
    private static HumanPlacer.NextBlockDisplay lastNextBlock = null;
    private static float nextBlockHoldTimer = 0f;
    private static Block lastNextBlockType = null;
    private static float nextBlockPopAnim = 1f;
    private static float chameleonRippleAnim = 1f;

    // On-screen Block List Requirements tracker state
    private static Blueprint reqLastBlueprint = null;
    private static Item reqTrackedItem = null;
    private static ItemStack reqTrackedIcon = ItemStack.EMPTY;
    private static String reqTrackedName = "";
    private static int reqTrackedNeeded = 0;
    private static int reqTrackedStocked = 0;
    private static float reqCompletedTimer = 0f;
    private static float reqCelebrateShimmer = 1f;
    private static float reqFadeAlpha = 0f;
    private static float reqItemSlide = 1f;
    private static float reqDisplayFrac = 0f;
    private static float reqDisplayW = 0f;
    private static float reqDisplayH = 0f;
    private static int reqDisplayAccent = SleekTheme.ACCENT_CYAN;

    // 100% Build-Complete celebration state (bloom + floating pixel sparks)
    private static final class HudSpark {
        float x, y, vx, vy, age, life;
        int color, size;
    }

    private static final List<HudSpark> completionSparks = new ArrayList<>();
    private static final Random SPARK_RNG = new Random();
    private static float buildCompleteTimer = 0f;
    private static float buildCompleteSweep = 1f;

    private SleekHud() {}

    public static void triggerBuildCompleteCelebration() {
        buildCompleteTimer = 3.4f;
        buildCompleteSweep = 0f;
        completionSparks.clear();

        int boxW = Math.max(145, Math.round(displayBoxW));
        int boxH = Math.max(26, Math.round(displayBoxH));
        int cStatus = SleekTheme.statusAccent();
        int cPrimary = SleekTheme.primaryAccent();
        int cGold = 0xFFFDE68A;
        int[] palette = {cStatus, cPrimary, cGold, 0xFFFFFFFF};

        for (int i = 0; i < 18; i++) {
            HudSpark s = new HudSpark();
            s.x = 12f + SPARK_RNG.nextFloat() * Math.max(24f, boxW - 4f);
            s.y = 10f + SPARK_RNG.nextFloat() * boxH;
            s.vx = (SPARK_RNG.nextFloat() - 0.5f) * 46f;
            s.vy = -14f - SPARK_RNG.nextFloat() * 34f;
            s.age = 0f;
            s.life = 1.15f + SPARK_RNG.nextFloat() * 1.15f;
            s.color = palette[i % palette.length];
            s.size = (i % 3 == 0) ? 3 : 2;
            completionSparks.add(s);
        }

        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getSoundManager() != null) {
                mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.18f, 0.30f));
            }
        } catch (Throwable ignored) {
        }
    }

    public static void resetAnimation() {
        fadeAlpha = 0f;
        nextBlockFadeAlpha = 0f;
        nextBlockDisplayW = 0f;
        nextBlockDisplayAccent = SleekTheme.primaryAccent();
        lastNextBlock = null;
        nextBlockHoldTimer = 0f;
        lastNextBlockType = null;
        nextBlockPopAnim = 1f;
        chameleonRippleAnim = 1f;
        displayBoxW = 0f;
        displayBoxH = 0f;
        displayProgress = 0f;
        barReveal = 0f;
        displayAccentColor = SleekTheme.primaryAccent();
        displayChameleonColor = SleekTheme.secondaryAccent();
        buildCompleteTimer = 0f;
        buildCompleteSweep = 1f;
        completionSparks.clear();
        mainLayerOdometer.reset();
        mainPctOdometer.reset();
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
        reqCelebrateShimmer = 1f;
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
        boolean showNext = cfg.showHud && cfg.showNextBlockHud && (hasBp || AutoDigController.isSessionActive());
        boolean showReq = cfg.showBlockRequirementsHud && hasBp;
        boolean showRec = DigSessionRecorder.hasOverlay();

        if (mc.player == null || mc.gui.hud.isHidden() || (!showMain && !showReq && !showNext && !showRec)) {
            fadeAlpha = 0f;
            nextBlockFadeAlpha = 0f;
            reqFadeAlpha = 0f;
            lastFrameNanos = System.nanoTime();
            return;
        }
        if (mc.gui.screen() instanceof SleekDashboardScreen || mc.gui.screen() instanceof SleekIntroScreen) {
            fadeAlpha = 0f;
            nextBlockFadeAlpha = 0f;
            reqFadeAlpha = 0f;
            lastFrameNanos = System.nanoTime();
            return;
        }

        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.0001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;
        animTime += dt;

        // Rock-solid fixed origin (no head-shake parallax / rattle)
        int baseX = 10;
        int baseY = 10;

        Font font = mc.font;
        int nextTopY = baseY;

        if (showMain) {
            fadeAlpha = SleekTheme.approach(fadeAlpha, 1f, 9f, dt);
            float easedAlpha = SleekTheme.easeOutCubic(fadeAlpha);
            if (easedAlpha > 0.01f) {
                int mainH = renderMainStatusPill(graphics, mc, font, hasBp, baseX, baseY, dt, easedAlpha);
                nextTopY = baseY + mainH + 6;
            }
        } else {
            fadeAlpha = 0f;
        }

        if (showNext) {
            HumanPlacer.NextBlockDisplay liveNext = HumanPlacer.getNextBlockTargetDisplay();
            if (liveNext != null) {
                lastNextBlock = liveNext;
                nextBlockHoldTimer = 0.55f;
            } else if (nextBlockHoldTimer > 0f) {
                nextBlockHoldTimer = Math.max(0f, nextBlockHoldTimer - dt);
                if (nextBlockHoldTimer <= 0f) {
                    lastNextBlock = null;
                }
            }
            boolean visibleTarget = lastNextBlock != null;
            nextBlockFadeAlpha = SleekTheme.approach(nextBlockFadeAlpha, visibleTarget ? 1f : 0f, 10f, dt);
            float nextAlpha = SleekTheme.easeOutCubic(nextBlockFadeAlpha);
            if (nextAlpha > 0.01f && lastNextBlock != null) {
                int nextH = renderNextBlockPill(graphics, mc, font, lastNextBlock, baseX, nextTopY, dt, nextAlpha);
                if (nextH > 0) {
                    nextTopY += nextH + 6;
                }
            }
        } else {
            nextBlockFadeAlpha = 0f;
            lastNextBlock = null;
            nextBlockHoldTimer = 0f;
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

        if (showRec) {
            boolean isRec = DigSessionRecorder.isRecording();
            String recText;
            if (isRec) {
                int secs = (int) DigSessionRecorder.getElapsedSeconds();
                recText = String.format(java.util.Locale.ROOT, "REC %d:%02d  •  %d blk  •  %d left",
                        secs / 60, secs % 60,
                        DigSessionRecorder.getBrokenBlockCount(),
                        DigSessionRecorder.getRemainingBlockCount());
            } else {
                int[] rb = DigSessionRecorder.getBounds();
                recText = rb != null
                        ? ("TEMP DIG  " + (rb[3] - rb[0] + 1) + "x" + (rb[4] - rb[1] + 1) + "x" + (rb[5] - rb[2] + 1)
                        + "  •  " + DigSessionRecorder.getRemainingBlockCount() + " solid")
                        : "TEMP DIG  Set Pos 1 & Pos 2";
            }
            int accent = isRec ? SleekTheme.STATUS_GREEN : SleekTheme.ACCENT_CYAN;
            int pillW = font.width(recText) + 18;
            int pillH = 16;
            SleekTheme.fillRounded(graphics, baseX, nextTopY, pillW, pillH, 4,
                    SleekTheme.withAlpha(SleekTheme.winBg(), 0.90f));
            SleekTheme.drawBorder(graphics, baseX, nextTopY, pillW, pillH,
                    SleekTheme.withAlpha(accent, isRec ? 0.90f : 0.65f));
            graphics.fill(baseX + 6, nextTopY + 6, baseX + 10, nextTopY + 10,
                    SleekTheme.withAlpha(accent, 0.95f));
            graphics.text(font, recText, baseX + 14, nextTopY + 4,
                    SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, 0.96f), false);
            nextTopY += pillH + 6;
        }

        tickAndRenderCompletionSparks(graphics, dt);
    }

    private static void tickAndRenderCompletionSparks(GuiGraphicsExtractor g, float dt) {
        if (buildCompleteTimer > 0f) {
            buildCompleteTimer = Math.max(0f, buildCompleteTimer - dt);
            buildCompleteSweep = Math.min(1f, buildCompleteSweep + dt * 1.15f);
        }
        if (completionSparks.isEmpty()) return;
        Iterator<HudSpark> it = completionSparks.iterator();
        while (it.hasNext()) {
            HudSpark s = it.next();
            s.age += dt;
            if (s.age >= s.life) {
                it.remove();
                continue;
            }
            s.x += s.vx * dt;
            s.y += s.vy * dt;
            s.vx *= (float) Math.exp(-1.8f * dt);
            s.vy = (s.vy + 22f * dt) * (float) Math.exp(-0.9f * dt);
            float t = s.age / s.life;
            float fade = (1f - t) * (1f - t);
            int px = Math.round(s.x);
            int py = Math.round(s.y);
            int glowA = Math.round(62f * fade);
            if (glowA > 2) {
                g.fill(px - 1, py - 1, px + s.size + 1, py + s.size + 1, SleekTheme.setAlpha(s.color, glowA));
            }
            g.fill(px, py, px + s.size, py + s.size, SleekTheme.setAlpha(s.color, Math.round(235f * fade)));
        }
    }

    private static int renderNextBlockPill(GuiGraphicsExtractor graphics, Minecraft mc, Font font,
                                           HumanPlacer.NextBlockDisplay target, int baseX, int topY,
                                           float dt, float alpha) {
        BlockState state = target.state();
        if (state == null || state.isAir()) return 0;

        Block curBlock = state.getBlock();
        if (curBlock != lastNextBlockType) {
            if (lastNextBlockType != null) {
                nextBlockPopAnim = 0f;
                chameleonRippleAnim = 0f;
            }
            lastNextBlockType = curBlock;
        }
        nextBlockPopAnim = Math.min(1f, nextBlockPopAnim + dt * 3.2f);
        chameleonRippleAnim = Math.min(1f, chameleonRippleAnim + dt * 1.95f);

        ItemStack iconStack;
        String blockName;
        if (state.is(Blocks.WATER)) {
            iconStack = new ItemStack(Items.WATER_BUCKET);
            blockName = "Water Source";
        } else if (state.is(Blocks.LAVA)) {
            iconStack = new ItemStack(Items.LAVA_BUCKET);
            blockName = "Lava Source";
        } else {
            Item asItem = curBlock.asItem();
            iconStack = asItem != Items.AIR ? new ItemStack(asItem) : ItemStack.EMPTY;
            blockName = curBlock.getName().getString();
        }

        boolean useChameleon = SleekConfig.get().chameleonHud && !SleekTheme.theme().themeHudOverride;
        int blockTint = mc.level != null
                ? SleekTheme.deriveChameleonAccent(state, mc.level, target.pos(), displayAccentColor)
                : displayAccentColor;
        int targetAccent = "MINING".equals(target.mode())
                ? SleekTheme.STATUS_AMBER
                : (useChameleon ? blockTint : SleekTheme.primaryAccent());
        float colorFactor = 1f - (float) Math.exp(-10f * dt);
        nextBlockDisplayAccent = SleekTheme.lerpColor(nextBlockDisplayAccent, targetAccent, colorFactor);

        String tagLabel = "NEXT";
        String trimmedName = SleekTheme.trimText(font, blockName, 128);
        String coordText = target.pos() != null
                ? (target.pos().getX() + "," + target.pos().getY() + "," + target.pos().getZ())
                : "";
        int tagW = font.width(tagLabel);
        int nameW = font.width(trimmedName);
        int coordW = coordText.isEmpty() ? 0 : font.width(coordText) + 8;

        int iconSpace = iconStack.isEmpty() ? 0 : 18;
        float targetW = Math.max(152f, Math.min(278f, 18 + tagW + 8 + iconSpace + nameW + 10 + coordW + 10));
        int boxH = 24;
        if (nextBlockDisplayW <= 1f) {
            nextBlockDisplayW = targetW;
        } else {
            nextBlockDisplayW = SleekTheme.approach(nextBlockDisplayW, targetW, 14f, dt);
        }
        int boxW = Math.round(nextBlockDisplayW);
        int x = baseX + Math.round((1f - SleekTheme.easeOutQuint(nextBlockFadeAlpha)) * -8f);
        int y = topY;

        drawRequirementShell(graphics, x, y, boxW, boxH, nextBlockDisplayAccent, alpha);
        if (chameleonRippleAnim < 0.99f) {
            drawChameleonBorderRipple(graphics, x, y, boxW, boxH, chameleonRippleAnim, nextBlockDisplayAccent, alpha);
        }
        graphics.enableScissor(x + 4, y + 1, x + boxW - 3, y + boxH - 1);

        SleekTheme.drawGlowDot(graphics, x + 10, y + 9, 5, nextBlockDisplayAccent, animTime, alpha);
        int drawX = x + 19;
        graphics.text(font, tagLabel, drawX, y + 8, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);
        drawX += tagW + 5;
        graphics.fill(drawX, y + 6, drawX + 1, y + 18, SleekTheme.withAlpha(SleekTheme.borderHighlight(), alpha));
        drawX += 5;

        if (!iconStack.isEmpty()) {
            if (nextBlockPopAnim < 0.99f) {
                float popWave = (float) Math.sin(nextBlockPopAnim * Math.PI) * (1f - nextBlockPopAnim * 0.4f);
                float popScale = 1.0f + 0.30f * popWave;
                var pose = graphics.pose();
                pose.pushMatrix();
                pose.translate(drawX + 8f, y + 12f);
                pose.scale(popScale, popScale);
                graphics.item(iconStack, -8, -8);
                pose.popMatrix();
            } else {
                graphics.item(iconStack, drawX, y + 4);
            }
            drawX += 19;
        }

        int maxNameAvail = Math.max(40, (x + boxW - coordW - 10) - drawX);
        String fitName = SleekTheme.trimText(font, trimmedName, maxNameAvail);
        graphics.text(font, fitName, drawX, y + 8, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);

        if (!coordText.isEmpty() && boxW - (drawX - x + font.width(fitName)) >= coordW + 8) {
            SleekTheme.fillRounded(graphics, x + boxW - coordW - 6, y + 6, coordW, 12, Math.min(3, SleekTheme.cardRadius()),
                    SleekTheme.withAlpha(SleekTheme.setAlpha(nextBlockDisplayAccent, 36), alpha));
            graphics.text(font, coordText, x + boxW - coordW - 2, y + 8,
                    SleekTheme.withAlpha(SleekTheme.textSecondary(), alpha * 0.92f), false);
        }

        graphics.disableScissor();
        return boxH;
    }

    private static void drawChameleonBorderRipple(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                                  float progress, int accentColor, float alpha) {
        if (w <= 12 || progress <= 0.005f || progress >= 0.995f) return;
        float fade = (float) Math.sin(progress * Math.PI);
        int bandHalf = Math.max(14, w / 5);
        int center = x + Math.round(progress * w);
        int bright = SleekTheme.lerpColor(accentColor, 0xFFFFFFFF, 0.55f);
        int x0 = Math.max(x + 2, center - bandHalf);
        int x1 = Math.min(x + w - 2, center + bandHalf);
        if (x1 > x0) {
            int outerCol = SleekTheme.setAlpha(accentColor, Math.round(170f * fade * alpha));
            g.fill(x0, y, x1, y + 1, outerCol);
            g.fill(x0, y + h - 1, x1, y + h, outerCol);
        }
        int cx0 = Math.max(x + 2, center - bandHalf / 3);
        int cx1 = Math.min(x + w - 2, center + bandHalf / 3);
        if (cx1 > cx0) {
            int coreCol = SleekTheme.setAlpha(bright, Math.round(230f * fade * alpha));
            g.fill(cx0, y, cx1, y + 1, coreCol);
            g.fill(cx0, y + h - 1, cx1, y + h, coreCol);
        }
        SleekTheme.drawSpecularSweep(g, x, y, w, h, progress, accentColor, alpha * 0.55f);
    }

    private static int resolveChameleonTarget(Minecraft mc, int fallback) {
        SleekConfig cfg = SleekConfig.get();
        if (!cfg.chameleonHud || SleekTheme.theme().themeHudOverride || mc.level == null) return fallback;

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
        barReveal = SleekTheme.approach(barReveal, (hasBp || diggingSession) ? 1f : 0f, 11f, dt);
        int pct = Math.round(rawProgress * 100f);

        String layerTag = "";
        if (hasBp && !diggingSession && SleekConfig.get().layerByLayer) {
            int layerNum = BlueprintManager.getDisplayLayerNumber();
            int totalLayers = BlueprintManager.getActiveBlueprint().height();
            if (layerNum > 0 && totalLayers > 0) {
                layerTag = "L" + layerNum + "/" + totalLayers;
            }
        }

        int themePrimary = SleekTheme.primaryAccent();
        int themeSecondary = SleekTheme.secondaryAccent();
        int themeStatus = SleekTheme.statusAccent();

        String statusPrefix;
        String layerText = "";
        String pctText = "";
        int baseStatusAccent;
        if (buildCompleteTimer > 0f && !HumanPlacer.isRunning() && !AutoDigController.isRunning()) {
            statusPrefix = "COMPLETE!";
            pctText = "100%";
            baseStatusAccent = themeStatus;
        } else if (SleekClient.isPaused()) {
            String pauseReason = HumanPlacer.getLastPauseReason();
            statusPrefix = (pauseReason == null || pauseReason.isEmpty())
                    ? "PAUSED  [P]"
                    : ("PAUSED: " + SleekTheme.trimText(font, pauseReason, 170) + "  [P]");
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
            baseStatusAccent = stalled ? SleekTheme.STATUS_AMBER : themeStatus;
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
            baseStatusAccent = stalled ? SleekTheme.STATUS_AMBER : themeStatus;
        } else if (hasBp) {
            String bpName = SleekTheme.trimText(font, BlueprintManager.getActiveBlueprint().name(), 95);
            statusPrefix = bpName;
            layerText = layerTag;
            pctText = pct + "%";
            baseStatusAccent = themePrimary;
        } else {
            statusPrefix = "IDLE  [RSHIFT]";
            baseStatusAccent = themeStatus;
        }

        mainLayerOdometer.update(layerText, dt);
        mainPctOdometer.update(pctText, dt);

        boolean useChameleon = SleekConfig.get().chameleonHud && !SleekTheme.theme().themeHudOverride && buildCompleteTimer <= 0f;
        int rawChameleon = resolveChameleonTarget(mc, baseStatusAccent);
        int targetAccent = (useChameleon && baseStatusAccent != SleekTheme.STATUS_AMBER)
                ? SleekTheme.lerpColor(baseStatusAccent, rawChameleon, 0.58f)
                : baseStatusAccent;
        int targetChameleon = useChameleon ? rawChameleon : themeSecondary;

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
        float targetBoxH = (hasBp || diggingSession) ? 29f : 23f;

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
        int hudRad = Math.min(7, SleekTheme.cardRadius() + 1);

        if (buildCompleteTimer > 0f) {
            float glowStrength = Math.min(1f, buildCompleteTimer / 1.4f);
            float pulse = 0.72f + 0.28f * (float) Math.sin(animTime * 8f);
            SleekTheme.fillRounded(graphics, x - 3, y - 3, boxW + 6, boxH + 6, hudRad + 2,
                    SleekTheme.setAlpha(themeStatus, Math.round(54f * glowStrength * pulse * easedAlpha)));
        }

        SleekTheme.drawShadow(graphics, x, y, boxW, boxH, hudRad, 3, easedAlpha * 0.85f);
        SleekTheme.fillRoundedVerticalGradient(graphics, x, y, boxW, boxH, hudRad,
                SleekTheme.withAlpha(SleekTheme.winBgTop(), easedAlpha),
                SleekTheme.withAlpha(SleekTheme.winBg(), easedAlpha));
        if (boxW > 14) {
            int sheenCol = SleekTheme.lerpColor(0x1CFFFFFF, displayChameleonColor, 0.34f);
            graphics.fill(x + 6, y + 1, x + boxW - 6, y + 2, SleekTheme.withAlpha(sheenCol, easedAlpha * 0.55f));
        }
        int rimCol = buildCompleteTimer > 0f
                ? SleekTheme.lerpColor(SleekTheme.borderSubtle(), themeStatus, 0.82f)
                : SleekTheme.lerpColor(SleekTheme.borderSubtle(), displayChameleonColor, 0.28f);
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.withAlpha(rimCol, easedAlpha));
        if (buildCompleteSweep < 0.99f) {
            SleekTheme.drawSpecularSweep(graphics, x, y, boxW, boxH, buildCompleteSweep, themeStatus, easedAlpha * 1.15f);
        }
        if (chameleonRippleAnim < 0.99f && useChameleon) {
            drawChameleonBorderRipple(graphics, x, y, boxW, boxH, chameleonRippleAnim, displayChameleonColor, easedAlpha * 0.72f);
        }

        SleekTheme.fillRounded(graphics, x + 2, y + 5, 2, Math.max(6, boxH - 10), 1,
                SleekTheme.withAlpha(displayAccentColor, easedAlpha * 0.92f));

        graphics.enableScissor(x + 4, y + 1, x + boxW - 3, y + boxH - 1);

        SleekTheme.drawGlowDot(graphics, x + 10, y + 9, 5, displayAccentColor, animTime, easedAlpha);

        int textX = x + 19;
        graphics.text(font, title, textX, y + 7, SleekTheme.withAlpha(SleekTheme.textPrimary(), easedAlpha), false);
        graphics.fill(textX + titleW + 5, y + 6, textX + titleW + 6, y + 16,
                SleekTheme.withAlpha(SleekTheme.borderHighlight(), easedAlpha));
        int drawX = textX + titleW + 10;
        int statusCol = buildCompleteTimer > 0f ? themeStatus : SleekTheme.textSecondary();
        graphics.text(font, statusPrefix, drawX, y + 7,
                SleekTheme.withAlpha(statusCol, easedAlpha), false);
        drawX += font.width(statusPrefix);
        if (!layerText.isEmpty()) {
            drawX += gapW;
            mainLayerOdometer.draw(graphics, font, drawX, y + 7, SleekTheme.textSecondary(), easedAlpha);
            drawX += mainLayerOdometer.width(font);
        }
        if (!pctText.isEmpty()) {
            drawX += gapW;
            mainPctOdometer.draw(graphics, font, drawX, y + 7, statusCol, easedAlpha);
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
                reqCelebrateShimmer = 0f;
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
        boolean useChameleon = SleekConfig.get().chameleonHud && !SleekTheme.theme().themeHudOverride;
        int defaultAccent = useChameleon ? displayChameleonColor : SleekTheme.primaryAccent();
        int targetAccent = (celebrating || allComplete) ? SleekTheme.statusAccent() : defaultAccent;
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
        if (celebrating) {
            reqCelebrateShimmer = Math.min(1f, reqCelebrateShimmer + dt * 1.45f);
            if (reqCelebrateShimmer < 0.99f) {
                SleekTheme.drawSpecularSweep(graphics, x, y, boxW, boxH, reqCelebrateShimmer, SleekTheme.STATUS_GREEN, alpha * 1.15f);
            }
        }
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
        int rad = Math.min(7, SleekTheme.cardRadius() + 1);
        SleekTheme.drawShadow(graphics, x, y, boxW, boxH, rad, 3, alpha * 0.85f);
        SleekTheme.fillRoundedVerticalGradient(graphics, x, y, boxW, boxH, rad,
                SleekTheme.withAlpha(SleekTheme.winBgTop(), alpha),
                SleekTheme.withAlpha(SleekTheme.winBg(), alpha));
        if (boxW > 14) {
            int sheen = SleekTheme.lerpColor(0x1CFFFFFF, accentColor, 0.30f);
            graphics.fill(x + 6, y + 1, x + boxW - 6, y + 2, SleekTheme.withAlpha(sheen, alpha * 0.52f));
        }
        SleekTheme.drawBorder(graphics, x, y, boxW, boxH, SleekTheme.withAlpha(SleekTheme.borderSubtle(), alpha));
        SleekTheme.fillRounded(graphics, x + 2, y + 5, 2, Math.max(6, boxH - 10), 1,
                SleekTheme.withAlpha(accentColor, alpha * 0.92f));
    }
}