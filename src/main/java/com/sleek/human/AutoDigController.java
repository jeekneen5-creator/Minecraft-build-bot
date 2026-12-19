package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.conformance.StationaryGate;
import com.sleek.survival.SurvivalSupplyManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Human-like underground schematic site excavator with two pickaxe modes:
 * - Normal Pickaxe (1x1): top-down row/tunnel excavation with directional continuity & best-tool selection.
 * - 3x3 Pickaxe: models 3x3 area-break planes perpendicular to the clicked face, choosing high-yield
 *   3-block grid centers while strictly protecting blocks outside the schematic bounds, marked chests,
 *   bedrock, lava pockets, and the player's own footing.
 *
 * Uses continuous sweep-mining vs release-reaim pacing, live physiological mining micro-drift,
 * Fitts' Law approach-biased face offsets, 1/f pink-noise ex-Gaussian delays, and automatic
 * inventory XP bottle repair for Mending tools.
 */
public final class AutoDigController {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final long WALK_PLANNER_BUDGET_NANOS = 6_000_000L;

    private record DigTarget(
            BlockPos pos,
            Direction face,
            Vec3 hitPoint,
            int toolSlot,
            int blastYield,
            double score
    ) {}

    private static boolean running = false;
    private static boolean chainToBuild = false;
    private static String statusText = "IDLE";

    private static DigTarget activeTarget = null;
    private static BlockPos prevDugPos = null;
    private static BlockPos lastDugPos = null;
    private static int activeToolSlot = -1;
    private static boolean isBreakingActive = false;
    private static boolean sweepCarryAttack = false;
    private static int postBreakReleaseLag = 0;

    private static int cooldownTicks = 0;
    private static int hotbarSwapDelay = 0;
    private static int aimTicks = 0;
    private static int settleTicks = 0;
    private static int requiredSettleTicks = 2;
    private static int miningTicks = 0;
    private static int consecutiveBurst = 0;
    private static int blocksUntilMicroBreak = 12;
    private static long nextShortPauseTick = 800L;
    private static long localTick = 0L;
    private static float lastKnownHealth = -1f;
    private static int damageReactDelayTicks = -1;
    private static float pendingDamageInitialHealth = -1f;
    private static boolean wasPausedLastTick = false;
    private static Vec3 lastObservedPlayerPos = null;
    private static int lastObservedPlayerId = -1;
    private static long lastObservedTimeMs = 0L;

    private static int cachedTotalDigBlocks = 0;
    private static int cachedRemainingDigBlocks = 0;
    private static long statsComputedAtTick = -100L;

    private static final Map<BlockPos, Long> skippedUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badStandUntilTick = new HashMap<>();
    private static BlockPos walkingToSpot = null;
    private static BlockPos walkingForTarget = null;

    private AutoDigController() {}

    public static boolean isRunning() {
        return running && !SleekClient.isPaused();
    }

    public static boolean isSessionActive() {
        return running;
    }

    public static String getStatusText() {
        return statusText;
    }

    public static BlockPos getCurrentTargetPos() {
        return activeTarget != null ? activeTarget.pos() : null;
    }

    public static int getTotalDigBlocks() {
        return cachedTotalDigBlocks;
    }

    public static int getRemainingDigBlocks() {
        return cachedRemainingDigBlocks;
    }

    public static float getDigProgress() {
        if (cachedTotalDigBlocks <= 0) return 1.0f;
        int done = Math.max(0, cachedTotalDigBlocks - cachedRemainingDigBlocks);
        return Mth.clamp((float) done / cachedTotalDigBlocks, 0f, 1f);
    }

    public static void start(boolean buildAfterwards) {
        if (!BlueprintManager.hasPlacement()) return;
        HumanPlacer.stop();
        HumanPlacer.clearLastPauseReason();
        SleekClient.setPaused(false);
        running = true;
        chainToBuild = buildAfterwards;
        activeTarget = null;
        prevDugPos = null;
        lastDugPos = null;
        activeToolSlot = -1;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        cooldownTicks = 3;
        hotbarSwapDelay = 0;
        aimTicks = 0;
        settleTicks = 0;
        miningTicks = 0;
        consecutiveBurst = 0;
        blocksUntilMicroBreak = HumanLookController.exponentialTicks(14.0, 6, 30);
        nextShortPauseTick = localTick + HumanLookController.exponentialTicks(900.0, 380, 2200);
        skippedUntilTick.clear();
        badStandUntilTick.clear();
        walkingToSpot = null;
        walkingForTarget = null;
        cachedTotalDigBlocks = 0;
        cachedRemainingDigBlocks = 0;
        statsComputedAtTick = -100L;
        wasPausedLastTick = false;
        lastObservedPlayerPos = null;
        lastObservedPlayerId = -1;
        lastObservedTimeMs = 0L;
        StaffSafetyGuard.reset();
        HumanNavigator.clearFailedGoalMemory();
        Minecraft mc = Minecraft.getInstance();
        lastKnownHealth = mc.player != null ? mc.player.getHealth() : -1f;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        statusText = SleekConfig.get().dig3x3Mode ? "DIGGING (3x3)" : "DIGGING (1x1)";
        recomputeDigStats(mc.level, true);
    }

    public static void stop() {
        running = false;
        chainToBuild = false;
        activeTarget = null;
        prevDugPos = null;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        walkingToSpot = null;
        walkingForTarget = null;
        lastObservedPlayerPos = null;
        lastObservedPlayerId = -1;
        lastObservedTimeMs = 0L;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        StaffSafetyGuard.reset();
        statusText = "IDLE";
        Minecraft mc = Minecraft.getInstance();
        HumanPlacer.releaseAttackKey(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();
        EnderPearlEscapeController.stop(mc);
        XpBottleRepairController.reset(mc);
    }

    private static void pauseDigWithNotice(Minecraft mc, String message) {
        SleekClient.setPaused(true);
        HumanPlacer.recordPauseReason(message);
        HumanPlacer.releaseAttackKey(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();
        EnderPearlEscapeController.stop(mc);
        XpBottleRepairController.reset(mc);
        activeTarget = null;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        lastObservedPlayerPos = null;
        lastObservedTimeMs = 0L;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        StaffSafetyGuard.clearPendingAlerts();
        StaffSafetyGuard.playPauseAlertSound(mc);
        if (mc != null && mc.gui != null && mc.gui.hud != null && message != null) {
            mc.gui.hud.setOverlayMessage(Component.literal(message), false);
        }
    }

    public static void tick(Minecraft mc) {
        localTick++;
        if (!running) return;

        if (mc == null || mc.player == null || mc.level == null || !BlueprintManager.hasPlacement()) {
            stop();
            return;
        }
        if (mc.isPaused()) return;

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        SleekConfig cfg = SleekConfig.get();

        // Always halt cleanly on death/dying regardless of pauseOnDamage config
        if (!player.isAlive() || player.getHealth() <= 0.0f) {
            stop();
            return;
        }

        // Pause cleanly if global pause or open GUI screen (except while SurvivalSupplyManager bag-swaps XP/tools)
        if (SleekClient.isPaused()) {
            if (!wasPausedLastTick) {
                HumanPlacer.releaseAttackKey(mc);
                HumanNavigator.stop(mc);
                HumanLookController.clear();
                EnderPearlEscapeController.stop(mc);
                XpBottleRepairController.reset(mc);
                activeTarget = null;
                isBreakingActive = false;
                sweepCarryAttack = false;
                postBreakReleaseLag = 0;
                wasPausedLastTick = true;
            }
            lastObservedPlayerPos = null;
            lastObservedTimeMs = 0L;
            damageReactDelayTicks = -1;
            pendingDamageInitialHealth = -1f;
            statusText = "PAUSED";
            lastKnownHealth = player.getHealth();
            return;
        }
        if (wasPausedLastTick) {
            wasPausedLastTick = false;
            HumanPlacer.clearLastPauseReason();
            ManualInputGuard.suppressMouseCheckMs(350L);
        }

        // Main-account health / damage guard (humanized reaction delay unless health is critically low)
        float hp = player.getHealth();
        if (hp < cfg.minHealthHearts * 2.0f) {
            pauseDigWithNotice(mc, "§c[Sleek] Digger paused — low health!");
            return;
        }
        if (cfg.pauseOnDamage) {
            if (lastKnownHealth > 0f && hp < lastKnownHealth - 0.1f) {
                if (hp <= 6.0f) {
                    lastKnownHealth = hp;
                    pauseDigWithNotice(mc, "§c[Sleek] Digger paused — damage taken!");
                    return;
                }
                if (damageReactDelayTicks < 0) {
                    pendingDamageInitialHealth = lastKnownHealth;
                    damageReactDelayTicks = HumanRhythmEngine.exGaussianTicks(3.0, 0.75, 0.9, 2, 6);
                }
            }
            if (damageReactDelayTicks >= 0) {
                HumanLookController.tick(player);
                if (--damageReactDelayTicks < 0) {
                    float initialHp = pendingDamageInitialHealth > 0f ? pendingDamageInitialHealth : lastKnownHealth;
                    float dmg = Math.max(0f, initialHp - hp);
                    pendingDamageInitialHealth = -1f;
                    var dmgSrc = player.getLastDamageSource();
                    boolean hasAttacker = (dmgSrc != null && (dmgSrc.getEntity() != null || dmgSrc.getDirectEntity() != null))
                            || player.getLastHurtByPlayer() != null
                            || player.getLastHurtByMob() != null;
                    boolean minorFall = cfg.ignoreMinorFallDamage && !hasAttacker && dmg <= 4.0f && dmgSrc != null
                            && "fall".equals(dmgSrc.getMsgId());
                    boolean expectedPearlHit = EnderPearlEscapeController.tryConsumeExpectedPearlDamage(dmg, hp, hasAttacker);
                    if (!minorFall && !expectedPearlHit) {
                        lastKnownHealth = hp;
                        pauseDigWithNotice(mc, "§c[Sleek] Digger paused — damage taken!");
                        return;
                    }
                } else {
                    lastKnownHealth = hp;
                    return;
                }
            }
        } else {
            damageReactDelayTicks = -1;
            pendingDamageInitialHealth = -1f;
        }
        lastKnownHealth = hp;

        // Manual WASD / mouse takeover instant-pause guard
        if (cfg.pauseOnManualInput && mc.gui.screen() == null) {
            String manualReason = ManualInputGuard.detectManualTakeover(mc);
            if (manualReason != null) {
                pauseDigWithNotice(mc, "§e[Sleek] Digger paused (" + manualReason + ")");
                return;
            }
        }

        // Staff / server safety guards (server teleports, titles/prompts, unexpected face blocks, nearby players)
        if (cfg.pauseOnTeleport) {
            StaffSafetyGuard.evaluatePendingTeleportSync(player);
            String serverTp = StaffSafetyGuard.consumeTeleportAlert();
            if (serverTp != null) {
                pauseDigWithNotice(mc, serverTp.replace("[Sleek] Paused", "[Sleek] Digger paused"));
                return;
            }
        } else {
            StaffSafetyGuard.evaluatePendingTeleportSync(player);
            StaffSafetyGuard.consumeTeleportAlert();
        }

        if (cfg.pauseOnServerPrompt) {
            String promptNotice = StaffSafetyGuard.consumePromptAlert();
            if (promptNotice != null) {
                pauseDigWithNotice(mc, promptNotice.replace("[Sleek] Paused", "[Sleek] Digger paused"));
                return;
            }
            String obsNotice = StaffSafetyGuard.consumeObstructionAlert();
            if (obsNotice != null) {
                pauseDigWithNotice(mc, obsNotice.replace("[Sleek] Paused", "[Sleek] Digger paused"));
                return;
            }
        } else {
            StaffSafetyGuard.consumePromptAlert();
            StaffSafetyGuard.consumeObstructionAlert();
        }

        if (cfg.pauseOnNearbyPlayer) {
            AbstractClientPlayer nearby = StaffSafetyGuard.findNearbyRealPlayer(mc, cfg.nearbyPlayerPauseRadius);
            if (nearby != null) {
                pauseDigWithNotice(mc, "§e[Sleek] Digger paused — nearby player detected (" + nearby.getName().getString() + ")");
                return;
            }
        }

        // Unexpected local teleport / sudden position jump guard
        Vec3 currentPos = player.position();
        int playerId = player.getId();
        long nowMs = System.currentTimeMillis();
        if (cfg.pauseOnTeleport && !EnderPearlEscapeController.isExpectedPearlWindowActive()
                && lastObservedPlayerPos != null && lastObservedPlayerId == playerId) {
            double dtTicks = Math.max(1.0, (nowMs - lastObservedTimeMs) / 50.0);
            double horizJump = Math.hypot(currentPos.x - lastObservedPlayerPos.x, currentPos.z - lastObservedPlayerPos.z);
            double vertDelta = currentPos.y - lastObservedPlayerPos.y;
            boolean legitFastFall = vertDelta < 0.0 && (!player.onGround() || player.getDeltaMovement().y < -0.35);
            double maxLegitHoriz = Math.max(3.2, 2.2 + dtTicks * 0.65);
            double maxLegitUp = Math.max(2.6, 1.8 + dtTicks * 0.50);
            double maxLegitDown = legitFastFall
                    ? Math.max(16.0, 8.0 + dtTicks * 3.8)
                    : Math.max(6.0, 3.5 + dtTicks * 1.2);
            boolean unexpectedJump = horizJump > maxLegitHoriz
                    || (vertDelta > maxLegitUp)
                    || (-vertDelta > maxLegitDown);
            if (unexpectedJump) {
                pauseDigWithNotice(mc, "§e[Sleek] Digger paused — unexpected teleport / position jump detected!");
                return;
            }
        }
        lastObservedPlayerPos = currentPos;
        lastObservedPlayerId = playerId;
        lastObservedTimeMs = nowMs;

        // Handle active SurvivalSupplyManager tasks (auto-eat / XP bottle bag swap / tool swap)
        if (SurvivalSupplyManager.isBusy()) {
            HumanPlacer.releaseAttackKey(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            SurvivalSupplyManager.tick(mc);
            statusText = SurvivalSupplyManager.getStatusText();
            return;
        }

        // Handle active Ender Pearl unstuck escape
        if (EnderPearlEscapeController.isBusy()) {
            HumanPlacer.releaseAttackKey(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            EnderPearlEscapeController.tick(mc);
            statusText = EnderPearlEscapeController.getStatusText();
            return;
        }

        // Handle active XP bottle Mending repair
        if (XpBottleRepairController.isActive()) {
            HumanPlacer.releaseAttackKey(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            XpBottleRepairController.tick(mc);
            statusText = XpBottleRepairController.getStatusText();
            return;
        }

        // Pause if another GUI screen is open
        if (mc.gui.screen() != null) {
            HumanPlacer.releaseAttackKey(mc);
            isBreakingActive = false;
            return;
        }

        // Auto-eat when hungry
        if (cfg.autoEat && !player.hasInfiniteMaterials() && SurvivalSupplyManager.tryStartAutoEat(mc)) {
            HumanPlacer.releaseAttackKey(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            statusText = "EATING FOOD";
            return;
        }

        // Automatic inventory XP bottle repair check before starting/continuing mining
        if (!isBreakingActive && XpBottleRepairController.tryStartRepairIfNeeded(mc, player, activeToolSlot)) {
            activeTarget = null;
            sweepCarryAttack = false;
            statusText = XpBottleRepairController.isActive()
                    ? XpBottleRepairController.getStatusText()
                    : SurvivalSupplyManager.getStatusText();
            return;
        }

        // Natural post-break LMB release lag & continuous sweep-carry:
        // ALWAYS re-validate the live crosshair target against bounds, excavation rules, ReachCheck,
        // entity safety, and 3x3 blast safety before allowing LMB to remain held.
        if (postBreakReleaseLag > 0) {
            postBreakReleaseLag--;
            boolean safeHold = (postBreakReleaseLag > 0 || sweepCarryAttack)
                    && isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true);
            if (!safeHold) {
                postBreakReleaseLag = 0;
                sweepCarryAttack = false;
                HumanPlacer.releaseAttackKey(mc);
            } else if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                if (!HumanPlacer.performLegitAttackBlock(mc, player, bhr.getBlockPos(), bhr.getDirection(),
                        false, ClickArbiter.Source.AUTO_DIG)) {
                    postBreakReleaseLag = 0;
                    sweepCarryAttack = false;
                }
            }
        } else if (sweepCarryAttack && activeTarget != null && isBreakingActive) {
            if (!isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true)) {
                HumanPlacer.releaseAttackKey(mc);
                sweepCarryAttack = false;
                isBreakingActive = false;
            } else if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                if (!HumanPlacer.performLegitAttackBlock(mc, player, bhr.getBlockPos(), bhr.getDirection(),
                        false, ClickArbiter.Source.AUTO_DIG)) {
                    sweepCarryAttack = false;
                    isBreakingActive = false;
                }
            }
        }

        // Periodically refresh excavation progress stats
        if (localTick - statsComputedAtTick >= 20L) {
            recomputeDigStats(level, false);
        }

        // Handle active navigation to next excavation spot
        if (HumanNavigator.isMoving()) {
            if (isBreakingActive || sweepCarryAttack) {
                HumanPlacer.releaseAttackKey(mc);
                isBreakingActive = false;
                sweepCarryAttack = false;
            }
            statusText = "WALKING TO DIG";
            boolean done = HumanNavigator.tick(mc);
            if (!done) return;
            if (HumanNavigator.didLastWalkFail()) {
                if (walkingToSpot != null) badStandUntilTick.put(walkingToSpot, localTick + 160L);
                if (walkingForTarget != null) skippedUntilTick.put(walkingForTarget, localTick + 90L);
            }
            walkingToSpot = null;
            walkingForTarget = null;
            cooldownTicks = HumanRhythmEngine.exGaussianTicks(2.5, 0.7, 1.0, 1, 6);
            return;
        }

        if (hotbarSwapDelay > 0) {
            hotbarSwapDelay--;
            return;
        }

        if (cooldownTicks > 0) {
            cooldownTicks--;
            if (cooldownTicks > 12 && !HumanLookController.isActive() && RNG.nextFloat() < 0.08f) {
                HumanLookController.tickIdleOrEating(player);
            } else if (HumanLookController.isActive()) {
                HumanLookController.tick(player);
            }
            return;
        }

        // Continue mining current active target
        if (activeTarget != null) {
            tickActiveDigTarget(mc, player, level, cfg);
            return;
        }

        // Select next reachable excavation block (1x1 or 3x3 mode)
        DigTarget next = findBestVisibleDigTarget(player, level, cfg);
        if (next != null) {
            Inventory inv = player.getInventory();
            ItemStack chosenTool = inv.getItem(next.toolSlot());
            if (!player.hasInfiniteMaterials() && XpBottleRepairController.isToolCriticallyLow(chosenTool)) {
                if (XpBottleRepairController.tryStartRepairIfNeeded(mc, player, next.toolSlot())) {
                    statusText = XpBottleRepairController.isActive() ? "REPAIRING TOOL" : "FETCHING XP";
                    return;
                }
                HumanPlacer.releaseAttackKey(mc);
                statusText = "TOOL LOW — NEED XP";
                cooldownTicks = 20;
                return;
            }

            boolean toolSwitched = inv.getSelectedSlot() != next.toolSlot();
            if (toolSwitched) {
                HumanPlacer.releaseAttackKey(mc);
                sweepCarryAttack = false;
                HumanHotbarController.stepTowardSlot(player, next.toolSlot(), false);
                hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(2.4, 0.65, 1.0, 2, 6);
                consecutiveBurst = 0;
            }

            activeTarget = next;
            activeToolSlot = next.toolSlot();
            aimTicks = 0;
            settleTicks = 0;
            miningTicks = 0;

            // Continuous sweep-mining: if already holding LMB from an adjacent block with the same tool,
            // smoothly keep LMB pressed while curving crosshair onto the next block (~55% of adjacent hops)!
            boolean adjacentHop = lastDugPos != null && next.pos().distManhattan(lastDugPos) <= (cfg.dig3x3Mode ? 3 : 2);
            if (!toolSwitched && sweepCarryAttack && adjacentHop && RNG.nextFloat() < 0.58f) {
                isBreakingActive = true;
                requiredSettleTicks = 0;
            } else {
                if (sweepCarryAttack) {
                    HumanPlacer.releaseAttackKey(mc);
                    sweepCarryAttack = false;
                }
                isBreakingActive = false;
                requiredSettleTicks = (consecutiveBurst >= 2 && cfg.buildSpeed > 0.55f)
                        ? HumanRhythmEngine.exGaussianTicks(1.2, 0.45, 0.55, 1, 3)
                        : HumanRhythmEngine.exGaussianTicks(2.2, 0.6, 0.9, 1, 5);
            }

            double digRadius = RedstonePlacementRules.estimateAimTargetRadius(level, next.pos(), next.face());
            HumanLookController.aimAt(next.hitPoint(), digRadius);
            statusText = cfg.dig3x3Mode ? "DIGGING (3x3)" : "DIGGING (1x1)";
            return;
        }

        // Release attack if nothing immediately reachable
        if (sweepCarryAttack || isBreakingActive) {
            HumanPlacer.releaseAttackKey(mc);
            sweepCarryAttack = false;
            isBreakingActive = false;
        }

        // Walk to next reachable excavation vantage spot
        if (tryWalkToNextDigSpot(player, level, cfg)) {
            statusText = "WALKING TO DIG";
            return;
        }

        // Check if excavation is completely finished!
        recomputeDigStats(level, false);
        if (cachedRemainingDigBlocks <= 0) {
            boolean shouldBuild = chainToBuild;
            stop();
            if (shouldBuild) {
                mc.gui.hud.setOverlayMessage(Component.literal("§a[Sleek] Area cleared — starting build!"), false);
                HumanPlacer.start();
            } else {
                mc.gui.hud.setOverlayMessage(Component.literal("§a[Sleek] Underground area cleared!"), false);
            }
            return;
        }

        // Last-resort Ender Pearl escape if trapped in a pit with remaining excavation work
        if (EnderPearlEscapeController.tryPlanEscape(mc, player, level, null, false, BlueprintManager.getOrigin())) {
            statusText = EnderPearlEscapeController.isBusy()
                    ? EnderPearlEscapeController.getStatusText()
                    : SurvivalSupplyManager.getStatusText();
            return;
        }

        // Otherwise clear temporary skip memories gently and retry
        skippedUntilTick.clear();
        badStandUntilTick.clear();
        statusText = "CANT REACH DIG";
        cooldownTicks = HumanRhythmEngine.exGaussianTicks(16.0, 4.0, 5.0, 10, 32);
    }

    private static void tickActiveDigTarget(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        BlockPos pos = activeTarget.pos();
        BlockState curState = level.getBlockState(pos);

        // Did the block break (or get cleared by 3x3 blast)?
        if (!needsExcavation(level, pos, curState)) {
            prevDugPos = lastDugPos;
            lastDugPos = pos;
            activeTarget = null;
            isBreakingActive = false;
            miningTicks = 0;
            BlueprintManager.recordBreakEcho(pos, null);
            BlueprintManager.markStatsDirty();
            recomputeDigStats(level, false);

            // Decide whether to carry LMB smoothly into the next adjacent block (drag-mining)
            // or release with a natural 0-3 tick human finger-lift lag — only if the live crosshair
            // is currently safe (air or another valid, in-reach, safe dig block).
            DigTarget peekNext = findBestVisibleDigTarget(player, level, cfg);
            boolean safeNow = isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true);
            boolean canSweepNext = safeNow
                    && peekNext != null
                    && peekNext.toolSlot() == player.getInventory().getSelectedSlot()
                    && peekNext.pos().distManhattan(pos) <= (cfg.dig3x3Mode ? 3 : 2)
                    && RNG.nextFloat() < 0.56f;

            if (canSweepNext) {
                sweepCarryAttack = true;
                postBreakReleaseLag = 0;
                consecutiveBurst++;
                HumanRhythmEngine.recordAction(true);
                cooldownTicks = 0;
            } else {
                sweepCarryAttack = false;
                int releaseLag = (!safeNow || RNG.nextFloat() < 0.35f)
                        ? 0
                        : HumanRhythmEngine.exGaussianTicks(1.3, 0.5, 0.65, 1, 3);
                if (releaseLag <= 0) {
                    HumanPlacer.releaseAttackKey(mc);
                } else {
                    postBreakReleaseLag = releaseLag;
                }
                scheduleDigCooldown(player, cfg, true);
            }
            return;
        }

        // Verify tool isn't critically low mid-dig
        Inventory inv = player.getInventory();
        if (activeToolSlot >= 0 && activeToolSlot < 9) {
            ItemStack tool = inv.getItem(activeToolSlot);
            if (!player.hasInfiniteMaterials() && XpBottleRepairController.isToolCriticallyLow(tool)) {
                HumanPlacer.releaseAttackKey(mc);
                activeTarget = null;
                isBreakingActive = false;
                sweepCarryAttack = false;
                XpBottleRepairController.tryStartRepairIfNeeded(mc, player, activeToolSlot);
                return;
            }
            if (inv.getSelectedSlot() != activeToolSlot) {
                HumanPlacer.releaseAttackKey(mc);
                isBreakingActive = false;
                sweepCarryAttack = false;
                HumanHotbarController.stepTowardSlot(player, activeToolSlot, false);
                hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(2.2, 0.6, 0.9, 1, 5);
                return;
            }
        }

        // Keep aiming smoothly
        aimTicks++;
        HumanLookController.tick(player);

        if (aimTicks > 55 && !isBreakingActive) {
            HumanPlacer.releaseAttackKey(mc);
            HumanNavigator.releaseIceBrakeKeys(mc);
            skippedUntilTick.put(pos, localTick + 70L);
            activeTarget = null;
            sweepCarryAttack = false;
            return;
        }

        // Check live crosshair raycast matches our target within per-face break reach
        if (mc.hitResult instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(pos)
                && ReachCheck.isLiveHitWithinReach(player, level, bhr, true)) {

            // In 3x3 mode, re-verify the actual hit face won't hit bedrock, chests, blueprint blocks, lava, or unsafe floor
            if (cfg.dig3x3Mode && !is3x3PlaneSafe(level, player, pos, bhr.getDirection(), true)) {
                HumanPlacer.releaseAttackKey(mc);
                HumanNavigator.releaseIceBrakeKeys(mc);
                skippedUntilTick.put(pos, localTick + 80L);
                activeTarget = null;
                isBreakingActive = false;
                sweepCarryAttack = false;
                return;
            }

            if (!isBreakingActive) {
                boolean allowFlow = cfg.naturalFlowPlacement
                        && (cfg.vanillaParity == null || cfg.vanillaParity.allowSoftMotionClicks);
                boolean stationaryReady = player.isInWater() || StationaryGate.isPlacementReady(player, false, allowFlow);
                if (!stationaryReady && !player.isInWater()) {
                    HumanNavigator.applyIceBrakeIfSliding(mc, player, false, true);
                } else {
                    HumanNavigator.releaseIceBrakeKeys(mc);
                }
                boolean aimReady = HumanLookController.isFullySettled(2.6f)
                        || (allowFlow && HumanLookController.isClickWindowReady(2.6f))
                        || (!HumanLookController.isSwingInProgress()
                        && aimTicks > Math.max(14, HumanLookController.getPlannedSwingTicks() + 4));
                if (aimReady && stationaryReady) {
                    if (++settleTicks >= requiredSettleTicks) {
                        if (HumanPlacer.performLegitAttackBlock(mc, player, pos, bhr.getDirection(),
                                true, ClickArbiter.Source.AUTO_DIG)) {
                            isBreakingActive = true;
                            miningTicks = 0;
                        }
                    }
                }
            } else {
                miningTicks++;
                // Subtle physiological hand drift while mining so angles never freeze at 0.000°
                HumanLookController.applyMiningMicroDrift(player, activeTarget.hitPoint());
                if (!HumanPlacer.performLegitAttackBlock(mc, player, pos, bhr.getDirection(),
                        false, ClickArbiter.Source.AUTO_DIG)) {
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                }
            }

            float prog = curState.getDestroyProgress(player, level, pos);
            int maxMine = prog > 0f ? Math.clamp((int) Math.ceil(2.4f / prog) + 35, 65, 900) : 160;
            if (miningTicks > maxMine) {
                HumanPlacer.releaseAttackKey(mc);
                HumanNavigator.releaseIceBrakeKeys(mc);
                skippedUntilTick.put(pos, localTick + 100L);
                activeTarget = null;
                isBreakingActive = false;
                sweepCarryAttack = false;
            }
        } else if (isBreakingActive) {
            if (!isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true)) {
                // Immediately release LMB if crosshair wandered onto an entity, out-of-reach, or unsafe block
                HumanPlacer.releaseAttackKey(mc);
                isBreakingActive = false;
                sweepCarryAttack = false;
            }
            if (miningTicks > 12) {
                // Lost sight of target mid-mine -> re-aim or move on
                HumanPlacer.releaseAttackKey(mc);
                skippedUntilTick.put(pos, localTick + 50L);
                activeTarget = null;
                isBreakingActive = false;
                sweepCarryAttack = false;
            }
        }
    }

    /**
     * Validates that the current live crosshair target is safe to keep LMB held on
     * (either harmless air miss when allowed, or an in-bounds, in-reach, excavatable,
     * non-lava, non-unsafe-floor, 3x3-safe block). Never allows holding LMB across entities
     * or protected blocks.
     */
    private static boolean isLiveCrosshairSafeToHoldAttack(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                           SleekConfig cfg, boolean allowAirMiss) {
        if (mc == null || mc.hitResult == null || player == null || level == null) return false;
        HitResult.Type type = mc.hitResult.getType();
        if (type == HitResult.Type.MISS) {
            return allowAirMiss;
        }
        if (!(mc.hitResult instanceof BlockHitResult bhr) || type != HitResult.Type.BLOCK) {
            return false; // Never hold attack across ENTITY hits
        }
        if (!ReachCheck.isLiveHitWithinReach(player, level, bhr, true)) {
            return false;
        }
        BlockPos hitPos = bhr.getBlockPos();
        int[] b = getDigBounds();
        if (b == null || !isInsideBounds(b, hitPos)) {
            return false;
        }
        BlockState hitState = level.getBlockState(hitPos);
        if (!needsExcavation(level, hitPos, hitState)) {
            return false;
        }
        if (touchesLava(level, hitPos)) {
            return false;
        }
        BlockPos feetUnder = HumanNavigator.getPlayerFeetPos(player).below();
        if (hitPos.equals(feetUnder) && isUnsafeFloorDrop(level, hitPos)) {
            return false;
        }
        if (cfg.dig3x3Mode && !is3x3PlaneSafe(level, player, hitPos, bhr.getDirection(), true)) {
            return false;
        }
        return true;
    }

    private static void scheduleDigCooldown(LocalPlayer player, SleekConfig cfg, boolean inFlow) {
        if (inFlow) consecutiveBurst++;
        else consecutiveBurst = 0;
        HumanRhythmEngine.recordAction(inFlow);

        double baseMu = 1.6 + (1.0 - cfg.buildSpeed) * 4.4;
        if (consecutiveBurst >= 3) baseMu *= 0.78;
        int delay = HumanRhythmEngine.exGaussianTicks(baseMu, Math.max(0.55, baseMu * 0.22), Math.max(0.85, baseMu * 0.34), 1, 18);

        // Occasional natural tunnel-inspection pause or micro-break
        if (localTick >= nextShortPauseTick) {
            nextShortPauseTick = localTick + HumanLookController.exponentialTicks(920.0, 380, 2300);
            int inspect = HumanRhythmEngine.exGaussianTicks(34.0, 9.0, 18.0, 18, 95);
            HumanRhythmEngine.recordRestTicks(inspect);
            delay += inspect;
            consecutiveBurst = 0;
            statusText = "INSPECTING DIG";
        } else if (--blocksUntilMicroBreak <= 0) {
            blocksUntilMicroBreak = HumanLookController.exponentialTicks(14.0, 6, 30);
            int micro = HumanRhythmEngine.exGaussianTicks(6.2, 1.8, 3.0, 3, 18);
            HumanRhythmEngine.recordRestTicks(micro);
            delay += micro;
            consecutiveBurst = 0;
        }
        cooldownTicks = delay;
    }

    // ---------------- Bounding Box, 3x3 Blast Geometry & Targeting ----------------

    private static int[] getDigBounds() {
        Blueprint bp = BlueprintManager.getActiveBlueprint();
        BlockPos origin = BlueprintManager.getOrigin();
        Rotation rot = BlueprintManager.getRotation();
        if (bp == null || origin == null) return null;
        int rw = bp.rotatedWidth(rot);
        int rh = bp.height();
        int rl = bp.rotatedLength(rot);
        return new int[]{
                origin.getX(), origin.getY(), origin.getZ(),
                origin.getX() + rw - 1, origin.getY() + rh - 1, origin.getZ() + rl - 1
        };
    }

    private static boolean isInsideBounds(int[] b, BlockPos p) {
        return p.getX() >= b[0] && p.getX() <= b[3]
                && p.getY() >= b[1] && p.getY() <= b[4]
                && p.getZ() >= b[2] && p.getZ() <= b[5];
    }

    private static boolean needsExcavation(ClientLevel level, BlockPos pos, BlockState state) {
        if (state.isAir() || state.canBeReplaced()) return false;
        if (state.getDestroySpeed(level, pos) < 0.0f) return false; // Bedrock, barriers, end portal frames
        if (state.is(Blocks.SPAWNER) || state.is(Blocks.SCAFFOLDING)) return false;
        if (SurvivalSupplyManager.isTaggedChestBlock(level, pos) || SurvivalSupplyManager.isSupplyContainer(state)) {
            return false;
        }
        BlockState expected = BlueprintManager.getExpectedState(pos);
        if (expected != null && RedstonePlacementRules.isBlockCorrect(level, pos, state, expected)) {
            return false; // Already matches the blueprint block!
        }
        return true;
    }

    private static boolean touchesLava(ClientLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockPos adj = pos.relative(d);
            if (level.isLoaded(adj) && HumanNavigator.isUnsafeFluid(level, adj)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evaluates the 9 blocks in a server 3x3 pickaxe's blast plane perpendicular to {@code face}
     * centered at {@code center}. Returns false if ANY solid block in the 3x3 blast would:
     * - cross outside the schematic dig bounding box (when {@code allowBoundarySpill} is false),
     * - hit an unbreakable block, container, spawner, or already-correct blueprint block,
     * - break into lava, or
     * - remove the floor directly under the player's feet above an unsafe drop.
     */
    private static boolean is3x3PlaneSafe(ClientLevel level, LocalPlayer player, BlockPos center,
                                          Direction face, boolean allowBoundarySpill) {
        return is3x3PlaneSafe(level, HumanNavigator.getPlayerFeetPos(player).below(), center, face, allowBoundarySpill);
    }

    private static boolean is3x3PlaneSafe(ClientLevel level, BlockPos feetUnder, BlockPos center,
                                          Direction face, boolean allowBoundarySpill) {
        int[] b = getDigBounds();
        if (b == null) return false;

        for (int u = -1; u <= 1; u++) {
            for (int v = -1; v <= 1; v++) {
                BlockPos cell = offsetInFacePlane(center, face, u, v);
                if (!level.isLoaded(cell)) return false;
                BlockState st = level.getBlockState(cell);
                if (st.isAir() || st.canBeReplaced()) continue;

                boolean inside = isInsideBounds(b, cell);
                if (!inside && !allowBoundarySpill) return false;
                if (!needsExcavation(level, cell, st)) return false;
                if (touchesLava(level, cell)) return false;
                if (cell.equals(feetUnder) && isUnsafeFloorDrop(level, cell)) return false;
            }
        }
        return true;
    }

    private static int count3x3BlastYield(ClientLevel level, BlockPos center, Direction face) {
        int[] b = getDigBounds();
        if (b == null) return 0;
        int yield = 0;
        for (int u = -1; u <= 1; u++) {
            for (int v = -1; v <= 1; v++) {
                BlockPos cell = offsetInFacePlane(center, face, u, v);
                if (!isInsideBounds(b, cell) || !level.isLoaded(cell)) continue;
                if (needsExcavation(level, cell, level.getBlockState(cell))) {
                    yield++;
                }
            }
        }
        return yield;
    }

    private static BlockPos offsetInFacePlane(BlockPos center, Direction face, int u, int v) {
        return switch (face.getAxis()) {
            case X -> center.offset(0, u, v);
            case Y -> center.offset(u, 0, v);
            case Z -> center.offset(u, v, 0);
        };
    }

    private static boolean isUnsafeFloorDrop(ClientLevel level, BlockPos floorPos) {
        for (int dy = 1; dy <= 3; dy++) {
            BlockPos check = floorPos.below(dy);
            if (!level.isLoaded(check)) return true;
            if (HumanNavigator.isUnsafeFluid(level, check)) return true;
            if (!HumanNavigator.isPassableBlock(level, check)) return false;
        }
        return true; // > 3 block drop beneath floor
    }

    private static boolean isSkipped(BlockPos pos) {
        Long until = skippedUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static DigTarget findBestVisibleDigTarget(LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        int[] b = getDigBounds();
        if (b == null) return null;

        Vec3 eye = player.getEyePosition();
        Vec3 gazeDir = player.getViewVector(1.0f);
        double maxReach = ReachCheck.getBreakReach(4.2);
        int reachCeil = (int) Math.ceil(maxReach) + 1;

        int minX = Math.max(b[0], Mth.floor(eye.x) - reachCeil);
        int maxX = Math.min(b[3], Mth.floor(eye.x) + reachCeil);
        int minY = Math.max(b[1], Mth.floor(eye.y) - reachCeil);
        int maxY = Math.min(b[4], Mth.floor(eye.y) + reachCeil);
        int minZ = Math.max(b[2], Mth.floor(eye.z) - reachCeil);
        int maxZ = Math.min(b[5], Mth.floor(eye.z) + reachCeil);

        BlockPos feetPos = HumanNavigator.getPlayerFeetPos(player);
        BlockPos feetUnder = feetPos.below();
        Inventory inv = player.getInventory();
        boolean use3x3 = cfg.dig3x3Mode;

        boolean hasRunStep = lastDugPos != null && prevDugPos != null
                && lastDugPos.distManhattan(prevDugPos) <= (use3x3 ? 3 : 1);
        int runDx = hasRunStep ? Integer.signum(lastDugPos.getX() - prevDugPos.getX()) : 0;
        int runDy = hasRunStep ? Integer.signum(lastDugPos.getY() - prevDugPos.getY()) : 0;
        int runDz = hasRunStep ? Integer.signum(lastDugPos.getZ() - prevDugPos.getZ()) : 0;

        DigTarget best = null;

        for (int y = maxY; y >= minY; y--) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (isSkipped(pos) || !level.isLoaded(pos)) continue;

                    BlockState state = level.getBlockState(pos);
                    if (!needsExcavation(level, pos, state)) continue;
                    if (touchesLava(level, pos)) continue;
                    if (pos.equals(feetUnder) && isUnsafeFloorDrop(level, pos)) continue;

                    // Quick center-distance cull
                    double distSq = eye.distanceToSqr(x + 0.5, y + 0.5, z + 0.5);
                    if (distSq > (maxReach + 0.9) * (maxReach + 0.9)) continue;

                    // Find the best visible face (in 3x3 mode, strictly prefers in-bounds 3x3 faces first,
                    // falling back to safe natural-terrain edge trim only when needed)
                    BlockHitResult bestFaceHit = findVisibleDigFace(level, player, eye, pos, state, maxReach, use3x3, false);
                    boolean spilledBoundary = false;
                    if (bestFaceHit == null && use3x3) {
                        bestFaceHit = findVisibleDigFace(level, player, eye, pos, state, maxReach, true, true);
                        spilledBoundary = (bestFaceHit != null);
                    }
                    if (bestFaceHit == null) continue;

                    int toolSlot = HumanPlacer.findBestToolHotbarSlot(level, pos, inv, state);
                    int yield = use3x3 ? count3x3BlastYield(level, pos, bestFaceHit.getDirection()) : 1;

                    // Top-down layer excavation: strongly prefer higher Y first so ceiling/walls clear before floor
                    double score = (b[4] - y) * 3.8 + Math.sqrt(distSq) * 1.15;

                    // Never prefer digging directly under our own feet while other blocks on this level exist
                    if (pos.equals(feetUnder)) score += 14.0;

                    if (use3x3) {
                        // Strongly prioritize high-yield 3x3 centers (9 blocks > 6 blocks > 3 blocks > 1 block)
                        score -= yield * 2.85;
                        // Strongly prefer strictly-inside 3x3 blasts before touching underground corner/edge trim
                        if (spilledBoundary) score += 8.5;
                        // Bonus for tidy 3-block stride grid alignment inside the schematic bounds
                        boolean alignedX = Math.floorMod(x - b[0], 3) == 1;
                        boolean alignedY = Math.floorMod(y - b[1], 3) == 1;
                        boolean alignedZ = Math.floorMod(z - b[2], 3) == 1;
                        if ((alignedX ? 1 : 0) + (alignedY ? 1 : 0) + (alignedZ ? 1 : 0) >= 2) {
                            score -= 1.65;
                        }
                    }

                    // Directional tunnel / row run-continuity + localized 6x6 chamber affinity
                    if (lastDugPos != null) {
                        score += Math.sqrt(pos.distSqr(lastDugPos)) * 1.15;
                        if (hasRunStep
                                && Integer.signum(x - lastDugPos.getX()) == runDx
                                && Integer.signum(y - lastDugPos.getY()) == runDy
                                && Integer.signum(z - lastDugPos.getZ()) == runDz) {
                            score -= 1.55;
                        }
                        if (Math.floorDiv(x, 6) == Math.floorDiv(lastDugPos.getX(), 6)
                                && Math.floorDiv(z, 6) == Math.floorDiv(lastDugPos.getZ(), 6)) {
                            score -= 0.95;
                        }
                    }

                    // Gaze-cone visual preference
                    Vec3 toPt = bestFaceHit.getLocation().subtract(eye);
                    double len = toPt.length();
                    if (len > 1.0e-5) {
                        double dot = Mth.clamp(gazeDir.dot(toPt.scale(1.0 / len)), -1.0, 1.0);
                        score += (1.0 - dot) * 1.35;
                    }

                    // Same tool slot continuity
                    if (toolSlot == inv.getSelectedSlot()) score -= 1.4;

                    // Organic tie-jitter so identical blocks don't follow rigid coordinate scans
                    score += (RNG.nextFloat() - 0.5f) * 1.25f * HumanRhythmEngine.getJitterScale();

                    if (best == null || score < best.score()) {
                        best = new DigTarget(pos.immutable(), bestFaceHit.getDirection(), bestFaceHit.getLocation(), toolSlot, yield, score);
                    }
                }
            }
        }
        return best;
    }

    private static BlockHitResult findVisibleDigFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos pos, BlockState state, double maxReach,
                                                     boolean use3x3, boolean allowBoundarySpill) {
        VoxelShape shape = state.getShape(level, pos);
        AABB box = shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds();

        // Compute incoming approach direction from last dug block for Fitts' Law approach-side offset bias
        double appX = lastDugPos != null ? (lastDugPos.getX() - pos.getX()) : 0.0;
        double appY = lastDugPos != null ? (lastDugPos.getY() - pos.getY()) : 0.0;
        double appZ = lastDugPos != null ? (lastDugPos.getZ() - pos.getZ()) : 0.0;

        BlockHitResult bestHit = null;
        int bestYield = -1;

        for (Direction face : Direction.values()) {
            // Skip back-facing surfaces
            Vec3 faceNormal = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
            Vec3 faceCenter = new Vec3(
                    pos.getX() + (box.minX + box.maxX) * 0.5 + face.getStepX() * (box.maxX - box.minX) * 0.5,
                    pos.getY() + (box.minY + box.maxY) * 0.5 + face.getStepY() * (box.maxY - box.minY) * 0.5,
                    pos.getZ() + (box.minZ + box.maxZ) * 0.5 + face.getStepZ() * (box.maxZ - box.minZ) * 0.5
            );
            if (eye.subtract(faceCenter).dot(faceNormal) <= 0.02) continue;

            if (use3x3 && !is3x3PlaneSafe(level, player, pos, face, allowBoundarySpill)) continue;

            double cx = (box.minX + box.maxX) * 0.5;
            double cy = (box.minY + box.maxY) * 0.5;
            double cz = (box.minZ + box.maxZ) * 0.5;
            double spanX = Math.max(0.0, (box.maxX - box.minX) * 0.5 - 0.12);
            double spanY = Math.max(0.0, (box.maxY - box.minY) * 0.5 - 0.12);
            double spanZ = Math.max(0.0, (box.maxZ - box.minZ) * 0.5 - 0.12);

            double biasOx = (face == Direction.EAST) ? box.maxX
                    : (face == Direction.WEST) ? box.minX
                    : HumanRhythmEngine.softBound(cx + HumanRhythmEngine.approachBiasedOffset(appX, Math.min(0.28, spanX)), box.minX + 0.08, box.maxX - 0.08);
            double biasOy = (face == Direction.UP) ? box.maxY
                    : (face == Direction.DOWN) ? box.minY
                    : HumanRhythmEngine.softBound(cy + HumanRhythmEngine.approachBiasedOffset(appY, Math.min(0.28, spanY)), box.minY + 0.08, box.maxY - 0.08);
            double biasOz = (face == Direction.SOUTH) ? box.maxZ
                    : (face == Direction.NORTH) ? box.minZ
                    : HumanRhythmEngine.softBound(cz + HumanRhythmEngine.approachBiasedOffset(appZ, Math.min(0.28, spanZ)), box.minZ + 0.08, box.maxZ - 0.08);

            // Probe natural approach-biased point first, then center & 4 inset corners if partially occluded
            double[][] probes = {
                    {0.0, 0.0},
                    {0.0, 0.0},
                    {-0.7, -0.7}, {0.7, -0.7}, {-0.7, 0.7}, {0.7, 0.7}
            };
            BlockHitResult faceHit = null;
            for (int pIdx = 0; pIdx < probes.length; pIdx++) {
                double ox, oy, oz;
                if (pIdx == 0) {
                    ox = biasOx;
                    oy = biasOy;
                    oz = biasOz;
                } else {
                    double u = probes[pIdx][0];
                    double v = probes[pIdx][1];
                    if (face.getAxis() == Direction.Axis.X) {
                        ox = (face == Direction.EAST) ? box.maxX : box.minX;
                        oy = cy + u * spanY;
                        oz = cz + v * spanZ;
                    } else if (face.getAxis() == Direction.Axis.Y) {
                        ox = cx + u * spanX;
                        oy = (face == Direction.UP) ? box.maxY : box.minY;
                        oz = cz + v * spanZ;
                    } else {
                        ox = cx + u * spanX;
                        oy = cy + v * spanY;
                        oz = (face == Direction.SOUTH) ? box.maxZ : box.minZ;
                    }
                }
                Vec3 pt = new Vec3(pos.getX() + ox, pos.getY() + oy, pos.getZ() + oz);
                if (!ReachCheck.isPointWithinFaceReach(eye, pt, pos, state, level, face, maxReach)) continue;

                Vec3 end = pt.add(pt.subtract(eye).normalize().scale(0.18));
                BlockHitResult clip = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(pos) && clip.getDirection() == face) {
                    faceHit = clip;
                    break;
                }
            }
            if (faceHit != null) {
                int yield = use3x3 ? count3x3BlastYield(level, pos, face) : 1;
                if (yield > bestYield) {
                    bestYield = yield;
                    bestHit = faceHit;
                    if (!use3x3 || yield >= 9) break;
                }
            }
        }
        return bestHit;
    }

    // ---------------- Navigation to Next Excavation Spot ----------------

    private static boolean hasVisibleDigFaceFrom(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                 BlockPos feetUnder, BlockPos pos, BlockState state,
                                                 double maxReach, boolean use3x3) {
        VoxelShape shape = state.getShape(level, pos);
        AABB box = shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds();
        double cx = (box.minX + box.maxX) * 0.5;
        double cy = (box.minY + box.maxY) * 0.5;
        double cz = (box.minZ + box.maxZ) * 0.5;
        double spanX = Math.max(0.0, (box.maxX - box.minX) * 0.5 - 0.14);
        double spanY = Math.max(0.0, (box.maxY - box.minY) * 0.5 - 0.14);
        double spanZ = Math.max(0.0, (box.maxZ - box.minZ) * 0.5 - 0.14);
        double[][] probes = {{0.0, 0.0}, {-0.65, -0.65}, {0.65, 0.65}};

        for (Direction face : Direction.values()) {
            Vec3 faceNormal = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
            Vec3 faceCenter = new Vec3(
                    pos.getX() + cx + face.getStepX() * (box.maxX - box.minX) * 0.5,
                    pos.getY() + cy + face.getStepY() * (box.maxY - box.minY) * 0.5,
                    pos.getZ() + cz + face.getStepZ() * (box.maxZ - box.minZ) * 0.5
            );
            if (eye.subtract(faceCenter).dot(faceNormal) <= 0.02) continue;
            if (use3x3 && !is3x3PlaneSafe(level, feetUnder, pos, face, true)) continue;

            for (double[] uv : probes) {
                double ox, oy, oz;
                if (face.getAxis() == Direction.Axis.X) {
                    ox = (face == Direction.EAST) ? box.maxX : box.minX;
                    oy = cy + uv[0] * spanY;
                    oz = cz + uv[1] * spanZ;
                } else if (face.getAxis() == Direction.Axis.Y) {
                    ox = cx + uv[0] * spanX;
                    oy = (face == Direction.UP) ? box.maxY : box.minY;
                    oz = cz + uv[1] * spanZ;
                } else {
                    ox = cx + uv[0] * spanX;
                    oy = cy + uv[1] * spanY;
                    oz = (face == Direction.SOUTH) ? box.maxZ : box.minZ;
                }
                Vec3 pt = new Vec3(pos.getX() + ox, pos.getY() + oy, pos.getZ() + oz);
                if (!ReachCheck.isPointWithinFaceReach(eye, pt, pos, state, level, face, maxReach)) continue;
                Vec3 end = pt.add(pt.subtract(eye).normalize().scale(0.18));
                BlockHitResult clip = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(pos) && clip.getDirection() == face) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean tryWalkToNextDigSpot(LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        int[] b = getDigBounds();
        if (b == null) return false;

        long deadline = System.nanoTime() + WALK_PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        double reach = ReachCheck.getBreakReach(4.2);
        double safeStandReach = Math.max(2.15, reach - 0.12);
        int reachCeil = (int) Math.ceil(reach) + 1;
        boolean use3x3 = cfg.dig3x3Mode;

        Set<BlockPos> reachable = HumanNavigator.floodWalkableArea(level, startFeet, 800);
        boolean floodComplete = !HumanNavigator.didLastFloodTimeOut() && reachable.size() < 800;

        record StandCandidate(BlockPos standSpot, BlockPos targetPos, double score) {}
        List<StandCandidate> reachableCands = new ArrayList<>();

        // Phase 1: Inverted flood scan — iterate reachable walkable tiles near the dig bounding box first.
        // Eliminates seenSpots poisoning and top-down starvation on large/tall schematics.
        List<BlockPos> localSpots = new ArrayList<>();
        for (BlockPos spot : reachable) {
            if (spot.equals(startFeet)) continue;
            if (spot.getX() < b[0] - reachCeil || spot.getX() > b[3] + reachCeil) continue;
            if (spot.getZ() < b[2] - reachCeil || spot.getZ() > b[5] + reachCeil) continue;
            if (spot.getY() < b[1] - 4 || spot.getY() > b[4] + 2) continue;
            Long badUntil = badStandUntilTick.get(spot);
            if (badUntil != null && localTick < badUntil) continue;
            if (HumanNavigator.isAdjacentToLava(level, spot)) continue;
            localSpots.add(spot);
        }
        localSpots.sort(Comparator.comparingDouble(s -> startFeet.distSqr(s)));

        for (BlockPos spot : localSpots) {
            if (System.nanoTime() > deadline) break;
            Vec3 simEye = new Vec3(spot.getX() + 0.5, spot.getY() + 1.62, spot.getZ() + 0.5);
            BlockPos spotFeetUnder = spot.below();

            int minX = Math.max(b[0], spot.getX() - reachCeil);
            int maxX = Math.min(b[3], spot.getX() + reachCeil);
            int minY = Math.max(b[1], spot.getY() - 2);
            int maxY = Math.min(b[4], spot.getY() + 4);
            int minZ = Math.max(b[2], spot.getZ() - reachCeil);
            int maxZ = Math.min(b[5], spot.getZ() + reachCeil);

            BlockPos bestBlock = null;
            for (int y = maxY; y >= minY && bestBlock == null; y--) {
                for (int x = minX; x <= maxX && bestBlock == null; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (isSkipped(pos) || !level.isLoaded(pos)) continue;
                        BlockState st = level.getBlockState(pos);
                        if (!needsExcavation(level, pos, st) || touchesLava(level, pos)) continue;
                        if (pos.equals(spotFeetUnder) && isUnsafeFloorDrop(level, pos)) continue;
                        if (ReachCheck.closestFaceDist(simEye, level, pos) > safeStandReach) continue;
                        if (!hasVisibleDigFaceFrom(level, player, simEye, spotFeetUnder, pos, st, reach, use3x3)) continue;
                        bestBlock = pos;
                        break;
                    }
                }
            }

            if (bestBlock != null) {
                double walkDist = Math.sqrt(startFeet.distSqr(spot));
                double score = (b[4] - bestBlock.getY()) * 3.0 + walkDist * 1.35;
                if (lastDugPos != null) {
                    score += Math.sqrt(bestBlock.distSqr(lastDugPos)) * 0.45;
                }
                reachableCands.add(new StandCandidate(spot.immutable(), bestBlock.immutable(), score));
                if (reachableCands.size() >= 48) break;
            }
        }

        // Phase 2: Beyond-flood fallback when the player is far from the dig bounds (uses long-range horizon A*)
        List<StandCandidate> fallbackCands = new ArrayList<>();
        if (reachableCands.isEmpty() && !floodComplete) {
            Set<BlockPos> seenFallback = new HashSet<>();
            int anchorY = Mth.clamp(startFeet.getY(), b[1], b[4]);
            List<Integer> yOrder = new ArrayList<>(b[4] - b[1] + 1);
            for (int y = b[4]; y >= b[1]; y--) yOrder.add(y);
            yOrder.sort(Comparator.comparingInt(y -> Math.abs(y - anchorY)));

            long fallbackDeadline = System.nanoTime() + WALK_PLANNER_BUDGET_NANOS;
            for (int y : yOrder) {
                if (System.nanoTime() > fallbackDeadline || fallbackCands.size() >= 32) break;
                for (int x = b[0]; x <= b[3]; x++) {
                    if (System.nanoTime() > fallbackDeadline || fallbackCands.size() >= 32) break;
                    for (int z = b[2]; z <= b[5]; z++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (isSkipped(pos) || !level.isLoaded(pos)) continue;
                        BlockState st = level.getBlockState(pos);
                        if (!needsExcavation(level, pos, st) || touchesLava(level, pos)) continue;
                        if (!hasAnyOpenNeighbor(level, pos)) continue;

                        for (int dy = -4; dy <= 2; dy++) {
                            for (int dx = -3; dx <= 3; dx++) {
                                for (int dz = -3; dz <= 3; dz++) {
                                    if (dx == 0 && dz == 0 && dy == 0) continue;
                                    if (dx * dx + dz * dz > 10) continue;
                                    BlockPos spot = new BlockPos(x + dx, y + dy, z + dz);
                                    if (spot.equals(startFeet) || seenFallback.contains(spot)) continue;
                                    Long badUntil = badStandUntilTick.get(spot);
                                    if (badUntil != null && localTick < badUntil) continue;
                                    if (!HumanNavigator.isWalkableSpot(level, spot)) continue;
                                    if (HumanNavigator.isAdjacentToLava(level, spot)) continue;

                                    BlockPos spotFeetUnder = spot.below();
                                    if (pos.equals(spotFeetUnder) && isUnsafeFloorDrop(level, pos)) continue;
                                    Vec3 simEye = new Vec3(spot.getX() + 0.5, spot.getY() + 1.62, spot.getZ() + 0.5);
                                    if (ReachCheck.closestFaceDist(simEye, level, pos) > safeStandReach) continue;
                                    if (!hasVisibleDigFaceFrom(level, player, simEye, spotFeetUnder, pos, st, reach, use3x3)) continue;

                                    // Only record spot AFTER it passes reach, walkability, and LOS checks!
                                    seenFallback.add(spot.immutable());
                                    double walkDist = Math.sqrt(startFeet.distSqr(spot));
                                    double score = (b[4] - y) * 2.5 + walkDist * 1.4;
                                    fallbackCands.add(new StandCandidate(spot.immutable(), pos.immutable(), score));
                                    if (fallbackCands.size() >= 32) break;
                                }
                                if (fallbackCands.size() >= 32) break;
                            }
                            if (fallbackCands.size() >= 32) break;
                        }
                    }
                }
            }
        }

        List<StandCandidate> cands = !reachableCands.isEmpty() ? reachableCands : fallbackCands;
        cands.sort(Comparator.comparingDouble(StandCandidate::score));
        int attempts = Math.min(10, cands.size());
        for (int i = 0; i < attempts; i++) {
            StandCandidate cand = cands.get(i);
            if (HumanNavigator.navigateToPrecise(level, player, cand.standSpot())) {
                walkingToSpot = cand.standSpot();
                walkingForTarget = cand.targetPos();
                return true;
            }
            badStandUntilTick.put(cand.standSpot(), localTick + 120L);
        }
        return false;
    }

    private static boolean hasAnyOpenNeighbor(ClientLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockPos adj = pos.relative(d);
            if (level.isLoaded(adj) && HumanNavigator.isPassableBlock(level, adj)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasBlocksToDig(ClientLevel level) {
        int[] b = getDigBounds();
        if (b == null || level == null) return false;
        for (int y = b[4]; y >= b[1]; y--) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.isLoaded(pos)) continue;
                    if (needsExcavation(level, pos, level.getBlockState(pos)) && !touchesLava(level, pos)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void recomputeDigStats(ClientLevel level, boolean resetTotal) {
        statsComputedAtTick = localTick;
        int[] b = getDigBounds();
        if (b == null || level == null) {
            cachedRemainingDigBlocks = 0;
            if (resetTotal) cachedTotalDigBlocks = 0;
            return;
        }
        int rem = 0;
        for (int y = b[1]; y <= b[4]; y++) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.isLoaded(pos)) continue;
                    if (needsExcavation(level, pos, level.getBlockState(pos)) && !touchesLava(level, pos)) {
                        rem++;
                    }
                }
            }
        }
        cachedRemainingDigBlocks = rem;
        if (resetTotal || rem > cachedTotalDigBlocks) {
            cachedTotalDigBlocks = rem;
        }
    }
}
