package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.RotationFreeze;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.human.core.DigPlannerMath;
import com.sleek.survival.SurvivalSupplyManager;
import com.sleek.ui.SleekDashboardScreen;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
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
 * Human-like underground schematic site excavator mirroring HumanPlacer's full cognitive,
 * kinematic, safety, and recovery architecture across two pickaxe modes:
 * - Normal Pickaxe (1x1): column/row/8x8-sector excavation with 3-block lookahead chains & best-tool upgrades.
 * - 3x3 Pickaxe: models 3x3 area-break planes perpendicular to the clicked face while strictly protecting
 *   bounds, containers, bedrock, lava pockets, and the player's footing.
 *
 * Uses continuous sweep-carry mining + simultaneous safe WASD movement, brisk Fitts' Law sweep aiming,
 * focus-epoch vantage drift, exponential multi-tier rest pauses, subtle non-destructive human micro-habits,
 * full Creeper/hostile/fire/water-clutch/drowning guards, and 3-tier adaptive unstuck recovery.
 */
public final class AutoDigController {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final long WALK_PLANNER_BUDGET_NANOS = 6_000_000L;
    private static final int AUTO_RESET_COOLDOWN_BLOCKS = 3;
    private static final long MAX_LONG_WALK_SUPPRESS_TICKS = 300L;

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
    private static int lastDugLayerY = Integer.MIN_VALUE;
    private static long lastDugSectorKey = Long.MIN_VALUE;
    private static int activeToolSlot = -1;
    private static boolean isBreakingActive = false;
    private static boolean sweepCarryAttack = false;
    private static int postBreakReleaseLag = 0;

    private static final List<BlockPos> thoughtPathTargets = new ArrayList<>(4);
    private static final List<DigTarget> thoughtCandidatesScratch = new ArrayList<>(24);

    private static int cooldownTicks = 0;
    private static int hotbarSwapDelay = 0;
    private static int aimTicks = 0;
    private static int settleTicks = 0;
    private static int requiredSettleTicks = 2;
    private static int miningTicks = 0;
    private static int consecutiveBurst = 0;
    private static int blocksUntilMicroBreak = 24;
    private static int blocksUntilFocusShift = 55;
    private static double preferredDigDist = 1.95;
    private static float focusPaceMult = 1.0f;
    private static long nextShortPauseTick = 1200L;
    private static long nextMedPauseTick = 4800L;
    private static long nextLongAfkTick = 18000L;
    private static boolean deepAfkPauseActive = false;
    private static int deepAfkInitialTicks = 0;
    private static long intentionalRestUntilTick = -100L;
    private static long localTick = 0L;
    private static long lastInteractionClickTick = -100L;
    private static int unexpectedGuiTicks = 0;
    private static int unexpectedGuiCloseDelay = 8;

    private static float lastKnownHealth = -1f;
    private static int damageReactDelayTicks = -1;
    private static float pendingDamageInitialHealth = -1f;
    private static int hazardReactDelayTicks = -1;
    private static String pendingHazardPauseMessage = null;
    private static long lastIgnoredFallTick = -1000L;
    private static boolean wasPausedLastTick = false;
    private static Vec3 lastObservedPlayerPos = null;
    private static int lastObservedPlayerId = -1;
    private static long lastObservedTimeMs = 0L;

    // Subtle non-destructive human micro-behaviors (look-only inspect, change-of-mind pivot, off-edge air whiff)
    private static boolean activeActionIsLookOnly = false;
    private static int lookOnlyHoldTicks = 0;
    private static long nextAllowedLookOnlyTick = 320L;
    private static boolean activeActionIsChangeMind = false;
    private static int changeMindAbortTicks = 0;
    private static long nextAllowedChangeMindTick = 420L;
    private static boolean activeActionIsMissSwing = false;
    private static long nextAllowedMissSwingTick = 640L;
    private static Vec3 microHabitsTargetPt = null;

    // Swimming / breath & water stabilization
    private static int surfaceAirThreshold = 120;
    private static double waterBobTarget = 0.22;
    private static int waterBobTicks = 0;

    // Auto-recovery & stall tracking (matches HumanPlacer's 3-tier cascade)
    private static long lastProgressTick = 0L;
    private static long lastAutoResetTick = -400L;
    private static int consecutiveAutoResets = 0;
    private static int progressBlocksSinceAutoReset = 0;
    private static int lastRemainingSnapshot = -1;
    private static Vec3 stuckAnchorPos = null;
    private static long stuckAnchorTick = 0L;
    private static BlockPos trackedWalkGoal = null;
    private static double trackedBestWalkDistSq = Double.MAX_VALUE;
    private static long trackedWalkProgressTick = 0L;
    private static long trackedWalkSessionStartTick = -1L;

    private static int cachedTotalDigBlocks = 0;
    private static int cachedRemainingDigBlocks = 0;
    private static long statsComputedAtTick = -100L;

    private static final Map<BlockPos, Long> skippedUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badStandUntilTick = new HashMap<>();
    private static BlockPos walkingToSpot = null;
    private static BlockPos walkingForTarget = null;
    private static DigTarget peekedNextTarget = null;
    private static boolean digMoveW = false;
    private static boolean digMoveS = false;
    private static boolean digMoveA = false;
    private static boolean digMoveD = false;
    private static int digMoveHoldTicks = 0;
    private static BlockPos strayCrosshairPos = null;
    private static int strayCrosshairTicks = 0;

    private AutoDigController() {}

    public static boolean isRunning() {
        return running && !SleekClient.isPaused();
    }

    public static boolean isSessionActive() {
        return running;
    }

    public static String getStatusText() {
        if (SleekClient.isPaused()) return "PAUSED";
        if (WaterClutchController.isBusy()) return WaterClutchController.getStatusText();
        if (EnderPearlEscapeController.isBusy()) return EnderPearlEscapeController.getStatusText();
        if (XpBottleRepairController.isActive()) return XpBottleRepairController.getStatusText();
        if (SurvivalSupplyManager.isBusy()) return SurvivalSupplyManager.getStatusText();
        if (ScaffoldController.isBusy()) return ScaffoldController.getStatusText();
        return statusText;
    }

    public static BlockPos getCurrentTargetPos() {
        return activeTarget != null ? activeTarget.pos() : null;
    }

    public static List<BlockPos> getThoughtPathTargets() {
        return thoughtPathTargets.isEmpty() ? List.of() : List.copyOf(thoughtPathTargets);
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
        lastDugLayerY = Integer.MIN_VALUE;
        lastDugSectorKey = Long.MIN_VALUE;
        thoughtPathTargets.clear();
        thoughtCandidatesScratch.clear();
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
        preferredDigDist = 1.70 + RNG.nextDouble() * 0.70;
        focusPaceMult = HumanRhythmEngine.softBoundFloat(0.92f + RNG.nextFloat() * 0.18f, 0.82f, 1.24f);
        blocksUntilFocusShift = HumanLookController.exponentialTicks(55.0, 22, 120);

        float pauseChance = Math.max(0.0f, Math.min(1.0f, SleekConfig.get().pauseChance));
        float pauseScale = HumanRhythmEngine.getPauseScale();
        blocksUntilMicroBreak = pauseChance <= 0.02f
                ? Integer.MAX_VALUE
                : Math.max(22, (int) Math.round(HumanLookController.exponentialTicks(
                        (42.0 / Math.max(0.25, pauseChance * 2.5)) / pauseScale, 18, 95)));
        nextShortPauseTick = pauseChance <= 0.02f
                ? Long.MAX_VALUE
                : localTick + HumanLookController.exponentialTicks(
                        (1350.0 / Math.max(0.25, pauseChance * 2.2)) / pauseScale, 550, 3200);
        nextMedPauseTick = pauseChance <= 0.02f
                ? Long.MAX_VALUE
                : localTick + HumanLookController.exponentialTicks(
                        (4800.0 / Math.max(0.25, pauseChance * 2.2)) / pauseScale, 1800, 11000);
        nextLongAfkTick = pauseChance <= 0.02f
                ? Long.MAX_VALUE
                : localTick + HumanLookController.exponentialTicks(
                        (18000.0 / Math.max(0.25, pauseChance * 2.2)) / pauseScale, 7500, 36000);

        deepAfkPauseActive = false;
        deepAfkInitialTicks = 0;
        intentionalRestUntilTick = -100L;
        lastInteractionClickTick = -100L;
        unexpectedGuiTicks = 0;

        activeActionIsLookOnly = false;
        lookOnlyHoldTicks = 0;
        nextAllowedLookOnlyTick = localTick + HumanRhythmEngine.exponentialTicks(320.0, 160, 680);
        activeActionIsChangeMind = false;
        changeMindAbortTicks = 0;
        nextAllowedChangeMindTick = localTick + HumanRhythmEngine.exponentialTicks(420.0, 220, 860);
        activeActionIsMissSwing = false;
        nextAllowedMissSwingTick = localTick + HumanRhythmEngine.exponentialTicks(640.0, 340, 1300);
        microHabitsTargetPt = null;

        surfaceAirThreshold = HumanRhythmEngine.exGaussianTicksUnpaced(118.0, 18.0, 24.0, 80, 195);
        waterBobTicks = 0;

        skippedUntilTick.clear();
        badStandUntilTick.clear();
        walkingToSpot = null;
        walkingForTarget = null;
        peekedNextTarget = null;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        digMoveHoldTicks = 0;
        cachedTotalDigBlocks = 0;
        cachedRemainingDigBlocks = 0;
        statsComputedAtTick = -100L;
        wasPausedLastTick = false;
        lastObservedPlayerPos = null;
        lastObservedPlayerId = -1;
        lastObservedTimeMs = 0L;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        hazardReactDelayTicks = -1;
        pendingHazardPauseMessage = null;
        lastProgressTick = localTick;
        lastAutoResetTick = localTick - 400L;
        consecutiveAutoResets = 0;
        progressBlocksSinceAutoReset = 0;
        lastRemainingSnapshot = -1;
        stuckAnchorPos = null;
        stuckAnchorTick = localTick;
        trackedWalkGoal = null;
        trackedBestWalkDistSq = Double.MAX_VALUE;
        trackedWalkProgressTick = localTick;
        trackedWalkSessionStartTick = -1L;

        StaffSafetyGuard.reset();
        HumanNavigator.clearFailedGoalMemory();
        ScaffoldController.clearBlacklists();
        WaterClutchController.clearBlacklists();
        Minecraft mc = Minecraft.getInstance();
        lastKnownHealth = mc.player != null ? mc.player.getHealth() : -1f;
        statusText = SleekConfig.get().dig3x3Mode ? "DIGGING (3x3)" : "DIGGING (1x1)";
        recomputeDigStats(mc.level, true);
        lastRemainingSnapshot = cachedRemainingDigBlocks;
    }

    public static void stop() {
        running = false;
        chainToBuild = false;
        activeTarget = null;
        prevDugPos = null;
        lastDugLayerY = Integer.MIN_VALUE;
        lastDugSectorKey = Long.MIN_VALUE;
        thoughtPathTargets.clear();
        thoughtCandidatesScratch.clear();
        peekedNextTarget = null;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        deepAfkPauseActive = false;
        deepAfkInitialTicks = 0;
        intentionalRestUntilTick = -100L;
        activeActionIsLookOnly = false;
        lookOnlyHoldTicks = 0;
        activeActionIsChangeMind = false;
        changeMindAbortTicks = 0;
        activeActionIsMissSwing = false;
        microHabitsTargetPt = null;
        unexpectedGuiTicks = 0;
        walkingToSpot = null;
        walkingForTarget = null;
        lastObservedPlayerPos = null;
        lastObservedPlayerId = -1;
        lastObservedTimeMs = 0L;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        hazardReactDelayTicks = -1;
        pendingHazardPauseMessage = null;
        stuckAnchorPos = null;
        trackedWalkGoal = null;
        trackedBestWalkDistSq = Double.MAX_VALUE;
        trackedWalkSessionStartTick = -1L;
        StaffSafetyGuard.reset();
        statusText = "IDLE";
        Minecraft mc = Minecraft.getInstance();
        HumanPlacer.releaseAttackKey(mc);
        releaseDigMovementKeys(mc);
        HumanNavigator.stop(mc);
        HumanLookController.resetAll();
        HumanHotbarController.reset();
        ScaffoldController.reset(mc);
        WaterClutchController.stop(mc);
        EnderPearlEscapeController.stop(mc);
        XpBottleRepairController.reset(mc);
    }

    private static void pauseDigWithNotice(Minecraft mc, String message) {
        hazardReactDelayTicks = -1;
        pendingHazardPauseMessage = null;
        SleekClient.setPaused(true);
        HumanPlacer.recordPauseReason(message);
        HumanPlacer.releaseAttackKey(mc);
        releaseDigMovementKeys(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();
        ScaffoldController.pause(mc);
        WaterClutchController.stop(mc);
        EnderPearlEscapeController.stop(mc);
        XpBottleRepairController.reset(mc);
        activeTarget = null;
        thoughtPathTargets.clear();
        peekedNextTarget = null;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        deepAfkPauseActive = false;
        deepAfkInitialTicks = 0;
        intentionalRestUntilTick = -100L;
        activeActionIsLookOnly = false;
        activeActionIsChangeMind = false;
        activeActionIsMissSwing = false;
        microHabitsTargetPt = null;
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
        if (!running) return;

        if (mc == null || mc.player == null || mc.level == null || !BlueprintManager.hasPlacement()) {
            stop();
            return;
        }
        if (mc.isPaused()) return;

        localTick++;
        ScaffoldController.tickClock();
        WaterClutchController.tickClock();
        EnderPearlEscapeController.tickClock();

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        SleekConfig cfg = SleekConfig.get();

        // Always halt cleanly on death/dying regardless of pauseOnDamage config
        if (!player.isAlive() || player.getHealth() <= 0.0f) {
            stop();
            return;
        }

        // Pause cleanly if global pause is active
        if (SleekClient.isPaused()) {
            if (!wasPausedLastTick) {
                HumanPlacer.releaseAttackKey(mc);
                releaseDigMovementKeys(mc);
                HumanNavigator.stop(mc);
                HumanLookController.clear();
                ScaffoldController.pause(mc);
                WaterClutchController.stop(mc);
                EnderPearlEscapeController.stop(mc);
                XpBottleRepairController.reset(mc);
                activeTarget = null;
                thoughtPathTargets.clear();
                peekedNextTarget = null;
                strayCrosshairPos = null;
                strayCrosshairTicks = 0;
                isBreakingActive = false;
                sweepCarryAttack = false;
                postBreakReleaseLag = 0;
                deepAfkPauseActive = false;
                deepAfkInitialTicks = 0;
                intentionalRestUntilTick = -100L;
                activeActionIsLookOnly = false;
                activeActionIsChangeMind = false;
                activeActionIsMissSwing = false;
                microHabitsTargetPt = null;
                wasPausedLastTick = true;
            }
            lastObservedPlayerPos = null;
            lastObservedTimeMs = 0L;
            damageReactDelayTicks = -1;
            pendingDamageInitialHealth = -1f;
            hazardReactDelayTicks = -1;
            pendingHazardPauseMessage = null;
            lastKnownHealth = player.getHealth();
            return;
        }
        if (wasPausedLastTick) {
            wasPausedLastTick = false;
            HumanPlacer.clearLastPauseReason();
            ManualInputGuard.suppressMouseCheckMs(350L);
            recomputeDigStats(level, false);
            cooldownTicks = Math.max(cooldownTicks, HumanLookController.logNormalTicks(6.0, 0.35, 3, 12));
        }

        // Keep Sleek settings dashboard responsive without triggering false movement/teleport pauses
        if (mc.gui.screen() instanceof SleekDashboardScreen) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            HumanNavigator.releaseAllKeys(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            lastObservedPlayerPos = player.position();
            lastObservedPlayerId = player.getId();
            lastObservedTimeMs = System.currentTimeMillis();
            lastKnownHealth = player.getHealth();
            return;
        }

        // Manual WASD / mouse takeover instant-pause guard
        if (cfg.pauseOnManualInput && mc.gui.screen() == null) {
            String manualReason = ManualInputGuard.detectManualTakeover(mc);
            if (manualReason != null) {
                pauseDigWithNotice(mc, "§e[Sleek] Digger paused (" + manualReason + ")");
                return;
            }
        }

        // Emergency water bucket fall clutch (high priority, same as HumanPlacer)
        if (WaterClutchController.isBusy() || WaterClutchController.checkEmergencyFall(mc)) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            if (ScaffoldController.hasActiveTower() || ScaffoldController.isBusy()) {
                ScaffoldController.reset(mc);
            }
            activeTarget = null;
            isBreakingActive = false;
            sweepCarryAttack = false;
            activeActionIsLookOnly = false;
            activeActionIsChangeMind = false;
            activeActionIsMissSwing = false;
            walkingToSpot = null;
            walkingForTarget = null;
            statusText = WaterClutchController.getStatusText();
            WaterClutchController.tick(mc);
            lastKnownHealth = player.getHealth();
            lastObservedPlayerPos = player.position();
            lastObservedPlayerId = player.getId();
            lastObservedTimeMs = System.currentTimeMillis();
            return;
        }

        // Staff / server safety guards (server teleports, titles/prompts, unexpected face blocks, nearby players)
        if (cfg.pauseOnTeleport) {
            StaffSafetyGuard.evaluatePendingTeleportSync(player);
            String serverTp = StaffSafetyGuard.consumeTeleportAlert();
            if (serverTp != null) {
                lastObservedPlayerPos = player.position();
                lastObservedPlayerId = player.getId();
                lastObservedTimeMs = System.currentTimeMillis();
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

        if (cfg.pauseOnNearbyPlayer && (localTick % 5L == 0L)) {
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
            long dtMs = Math.max(50L, nowMs - lastObservedTimeMs);
            double dtTicks = Math.min(20.0, dtMs / 50.0);
            double horizJump = Math.hypot(currentPos.x - lastObservedPlayerPos.x, currentPos.z - lastObservedPlayerPos.z);
            double vertDelta = currentPos.y - lastObservedPlayerPos.y;
            boolean legitFastFall = vertDelta < 0.0 && (player.getDeltaMovement().y < -0.45 || player.fallDistance > 2.0);
            double maxLegitHoriz = Math.max(3.2, 2.2 + dtTicks * 0.65);
            double maxLegitUp = Math.max(2.6, 1.8 + dtTicks * 0.50);
            double maxLegitDown = legitFastFall
                    ? Math.max(16.0, 8.0 + dtTicks * 3.8)
                    : Math.max(6.0, 3.5 + dtTicks * 1.2);
            if (horizJump > maxLegitHoriz || vertDelta > maxLegitUp || -vertDelta > maxLegitDown) {
                lastObservedPlayerPos = currentPos;
                lastObservedPlayerId = playerId;
                lastObservedTimeMs = nowMs;
                pauseDigWithNotice(mc, "§e[Sleek] Digger paused — unexpected teleport / position jump detected!");
                return;
            }
        }
        lastObservedPlayerPos = currentPos;
        lastObservedPlayerId = playerId;
        lastObservedTimeMs = nowMs;

        if (SurvivalSupplyManager.consumeChestTamperingAlert()) {
            pauseDigWithNotice(mc, "§e[Sleek] Digger paused — a tagged supply chest was removed!");
            return;
        }

        // Comprehensive fire/lava, Creeper, hostile mob, low health & human reaction-latency damage guard
        if (handleSafetyAndHazards(mc, player, level, cfg)) {
            return;
        }

        // Survival drowning guard with per-dive randomized breath threshold
        if (!player.isUnderWater() && player.getAirSupply() >= 280) {
            surfaceAirThreshold = HumanRhythmEngine.exGaussianTicksUnpaced(118.0, 22.0, 24.0, 80, 175);
        }
        if (player.isUnderWater() && player.getAirSupply() < surfaceAirThreshold) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            activeTarget = null;
            isBreakingActive = false;
            sweepCarryAttack = false;
            walkingForTarget = null;
            walkingToSpot = null;
            if (HumanNavigator.isMoving()) HumanNavigator.stop(mc);
            HumanNavigator.releaseAllKeys(mc);
            BlockPos swimFeet = HumanNavigator.getPlayerFeetPos(player);
            if (!HumanNavigator.hasOpenSkySwimUp(level, swimFeet)) {
                BlockPos openExit = HumanNavigator.findOpenWaterSurfaceColumn(level, swimFeet, 8);
                if (openExit != null) {
                    HumanNavigator.steerDirectSwim(mc, player, openExit.getX() + 0.5, openExit.getZ() + 0.5);
                    boolean headroomClear = HumanNavigator.isTraversableBlock(level, swimFeet.above(2));
                    mc.options.keyJump.setDown(headroomClear && openExit.getY() >= swimFeet.getY());
                    statusText = "SURFACING FOR AIR";
                    return;
                }
            }
            mc.options.keyJump.setDown(true);
            statusText = "SURFACING FOR AIR";
            return;
        }

        // Handle active SurvivalSupplyManager tasks (auto-eat / XP bottle bag swap / better tool bag swap)
        if (SurvivalSupplyManager.isBusy()) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            SurvivalSupplyManager.tick(mc);
            statusText = SurvivalSupplyManager.getStatusText();
            return;
        }

        // Handle active Ender Pearl unstuck escape
        if (EnderPearlEscapeController.isBusy()) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            if (ScaffoldController.hasActiveTower() || ScaffoldController.isBusy()) {
                ScaffoldController.reset(mc);
            }
            activeTarget = null;
            walkingToSpot = null;
            walkingForTarget = null;
            isBreakingActive = false;
            sweepCarryAttack = false;
            EnderPearlEscapeController.tick(mc);
            statusText = EnderPearlEscapeController.getStatusText();
            return;
        }

        // Handle active scaffold escape climbs out of deep excavation pits
        if (ScaffoldController.isBusy()) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            activeTarget = null;
            isBreakingActive = false;
            sweepCarryAttack = false;
            ScaffoldController.tick(mc);
            statusText = ScaffoldController.getStatusText();
            return;
        }

        // Handle active XP bottle Mending repair
        if (XpBottleRepairController.isActive()) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            XpBottleRepairController.tick(mc);
            statusText = XpBottleRepairController.getStatusText();
            return;
        }

        // Handle open GUI screens cleanly (close accidental container clicks or pause on external menus)
        if (mc.gui.screen() != null) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            HumanNavigator.releaseAllKeys(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            if (player.containerMenu != player.inventoryMenu && !SurvivalSupplyManager.isBusy()) {
                if ((localTick - lastInteractionClickTick) <= 8L) {
                    if (unexpectedGuiTicks == 0) {
                        unexpectedGuiCloseDelay = HumanRhythmEngine.exGaussianTicks(8.0, 1.4, 1.8, 6, 13);
                    }
                    if (++unexpectedGuiTicks >= unexpectedGuiCloseDelay) {
                        player.closeContainer();
                        if (activeTarget != null) {
                            skippedUntilTick.put(activeTarget.pos(), localTick + 160L);
                            activeTarget = null;
                        }
                        badStandUntilTick.put(HumanNavigator.getPlayerFeetPos(player), localTick + 180L);
                        unexpectedGuiTicks = 0;
                        cooldownTicks = HumanRhythmEngine.exGaussianTicks(5.0, 1.0, 1.3, 4, 9);
                    }
                } else {
                    unexpectedGuiTicks = 0;
                    pauseDigWithNotice(mc, "§e[Sleek] Digger paused — external menu opened!");
                }
            } else {
                unexpectedGuiTicks = 0;
            }
            return;
        }
        unexpectedGuiTicks = 0;

        // Auto-eat when hungry
        if (cfg.autoEat && !player.hasInfiniteMaterials() && SurvivalSupplyManager.tryStartAutoEat(mc, true)) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            isBreakingActive = false;
            sweepCarryAttack = false;
            statusText = SurvivalSupplyManager.getStatusText();
            return;
        }

        // Automatic inventory XP bottle repair check before starting/continuing mining
        if (!isBreakingActive && XpBottleRepairController.tryStartRepairIfNeeded(mc, player, activeToolSlot)) {
            releaseDigMovementKeys(mc);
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

        // 3-tier adaptive unstuck recovery monitor (matches HumanPlacer)
        if (checkAndRunDigAutoRecovery(mc, player, level)) {
            return;
        }

        // Handle active navigation to next excavation spots (with pre-arrival tool prep,
        // anticipatory gaze, and seamless early-reach handoff)
        if (HumanNavigator.isMoving()) {
            if (isBreakingActive || sweepCarryAttack) {
                HumanPlacer.releaseAttackKey(mc);
                isBreakingActive = false;
                sweepCarryAttack = false;
            }
            digMoveHoldTicks = 0;
            digMoveW = false;
            digMoveS = false;
            digMoveA = false;
            digMoveD = false;

            boolean handoffReady = false;
            if ((localTick % 2L == 0L) && player.onGround() && !player.isInWater() && walkingToSpot != null) {
                double maxReach = ReachCheck.getBreakReach(4.2);
                double remDist = Math.hypot(walkingToSpot.getX() + 0.5 - player.getX(), walkingToSpot.getZ() + 0.5 - player.getZ());
                if (remDist <= 2.4 && Math.abs(walkingToSpot.getY() - player.getY()) <= 0.85) {
                    DigTarget early = findBestVisibleDigTarget(player, level, cfg);
                    if (early != null && player.getEyePosition().distanceTo(early.hitPoint()) <= maxReach - 0.28) {
                        HumanNavigator.stop(mc);
                        walkingToSpot = null;
                        walkingForTarget = null;
                        cooldownTicks = 0;
                        lastProgressTick = localTick;
                        handoffReady = true;
                    }
                }
            }
            if (!handoffReady) {
                // Pre-arrival hotbar tool preparation & anticipatory gaze during final approach
                if (walkingForTarget != null && walkingToSpot != null
                        && !HumanNavigator.isAdjacentToLava(level, HumanNavigator.getPlayerFeetPos(player))) {
                    double remSq = player.position().distanceToSqr(
                            walkingToSpot.getX() + 0.5, walkingToSpot.getY(), walkingToSpot.getZ() + 0.5);
                    if (remSq <= 2.6 * 2.6 && level.isLoaded(walkingForTarget)) {
                        BlockState upcomingState = level.getBlockState(walkingForTarget);
                        if (needsExcavation(level, walkingForTarget, upcomingState)) {
                            int prepSlot = HumanPlacer.findBestToolHotbarSlot(level, walkingForTarget, player.getInventory(), upcomingState);
                            if (prepSlot >= 0 && player.getInventory().getSelectedSlot() != prepSlot) {
                                HumanHotbarController.stepTowardSlot(player, prepSlot, false);
                            }
                        }
                    }
                    if (!HumanLookController.isActive() && remSq <= 1.55 * 1.55) {
                        HumanLookController.aimAtDigSweep(Vec3.atCenterOf(walkingForTarget), 0.44, false, cfg.buildSpeed);
                    }
                }
                if (HumanLookController.isActive()) {
                    HumanLookController.tick(player);
                }

                boolean isAdmireWalk = walkingForTarget == null && walkingToSpot == null && cooldownTicks > 20;
                statusText = isAdmireWalk ? "INSPECTING DIG" : "WALKING TO DIG";
                boolean done = HumanNavigator.tick(mc);
                if (!done) return;
                if (HumanNavigator.didLastWalkFail()) {
                    if (walkingToSpot != null) badStandUntilTick.put(walkingToSpot, localTick + 180L);
                    if (walkingForTarget != null) skippedUntilTick.put(walkingForTarget, localTick + 95L);
                }
                walkingToSpot = null;
                walkingForTarget = null;
                lastProgressTick = localTick;
                cooldownTicks = Math.max(cooldownTicks, HumanRhythmEngine.exGaussianTicks(2.2, 0.55, 0.70, 1, 4));
                if (isAdmireWalk && lastDugPos != null) {
                    HumanLookController.aimAt(Vec3.atCenterOf(lastDugPos).add(0.0, 0.4 + RNG.nextDouble() * 0.9, 0.0));
                }
                return;
            }
        }

        // Tick look spring once per game tick for everything below
        HumanLookController.tick(player);

        if (cooldownTicks > 0) {
            boolean wasIntentionalRest = deepAfkPauseActive || localTick < intentionalRestUntilTick;
            cooldownTicks--;
            boolean handsOffAfk = deepAfkPauseActive
                    && (deepAfkInitialTicks - cooldownTicks) > 320
                    && cooldownTicks > 65;
            if (cooldownTicks == 0) {
                deepAfkPauseActive = false;
                deepAfkInitialTicks = 0;
                intentionalRestUntilTick = -100L;
                if (wasIntentionalRest) {
                    stuckAnchorPos = player.position();
                    stuckAnchorTick = localTick;
                    lastProgressTick = localTick;
                }
            }
            if (wasIntentionalRest || "INSPECTING DIG".equals(statusText) || "AFK BREAK".equals(statusText)) {
                releaseDigMovementKeys(mc);
                if (!HumanLookController.isActive() && !player.isUsingItem()) {
                    HumanLookController.tickIdleOrEating(player, handsOffAfk);
                }
                treadWaterIfFloating(mc, player, level);
                return;
            }
            // During brief finger micro-breaks, keep active target moving/stabilized smoothly
            treadWaterIfFloating(mc, player, level);
            if (activeTarget != null) {
                updateDigMovement(mc, player, level, cfg);
                return;
            }
        }

        if (hotbarSwapDelay > 0) {
            hotbarSwapDelay--;
            treadWaterIfFloating(mc, player, level);
            updateDigMovement(mc, player, level, cfg);
            return;
        }

        // Subtle non-destructive human micro-behaviors (mid-swing pivot, look-only scan, empty-air whiff)
        if (activeActionIsChangeMind) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            if (++aimTicks >= changeMindAbortTicks) {
                nextAllowedChangeMindTick = localTick + HumanRhythmEngine.exponentialTicks(340.0, 160, 680);
                activeActionIsChangeMind = false;
                activeTarget = null;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(3.8, 1.0, 1.4, 2, 8);
            }
            return;
        }
        if (activeActionIsLookOnly) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            if (++aimTicks > 24) {
                activeActionIsLookOnly = false;
                microHabitsTargetPt = null;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(3.6, 0.9, 1.3, 2, 8);
                return;
            }
            if (HumanLookController.isFullySettled(2.8f) && --lookOnlyHoldTicks <= 0) {
                nextAllowedLookOnlyTick = localTick + HumanRhythmEngine.exponentialTicks(260.0, 120, 520);
                activeActionIsLookOnly = false;
                microHabitsTargetPt = null;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(3.8, 1.0, 1.5, 2, 9);
            }
            return;
        }
        if (activeActionIsMissSwing) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            if (++aimTicks > 22) {
                activeActionIsMissSwing = false;
                microHabitsTargetPt = null;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.0, 1.0, 1.5, 2, 9);
                return;
            }
            if (HumanLookController.isFullySettled(2.5f)) {
                if ((mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS)
                        && ClickArbiter.tryAcquireClick(ClickArbiter.Source.MICRO_MISTAKE, "digMissSwing")) {
                    HumanLookController.clearPendingCounts();
                    RotationFreeze.pin(player.getYRot(), player.getXRot());
                    lastInteractionClickTick = localTick;
                    KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyAttack));
                    HumanRhythmEngine.recordMicroError();
                }
                nextAllowedMissSwingTick = localTick + HumanRhythmEngine.exponentialTicks(640.0, 320, 1280);
                activeActionIsMissSwing = false;
                microHabitsTargetPt = null;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(5.2, 1.4, 2.0, 3, 12);
            }
            return;
        }

        // Continue mining current active target
        if (activeTarget != null) {
            treadWaterIfFloating(mc, player, level);
            tickActiveDigTarget(mc, player, level, cfg);
            return;
        }

        // Select next reachable excavation block (1x1 or 3x3 mode) & refresh Thought-Path Preview
        DigTarget next = findBestVisibleDigTarget(player, level, cfg);
        if (next != null) {
            if (beginAimAtTarget(mc, player, level, cfg, next, false)) {
                return;
            }
        } else {
            thoughtPathTargets.clear();
        }

        // Release attack & dig-strafe keys if nothing immediately reachable
        if (sweepCarryAttack || isBreakingActive) {
            HumanPlacer.releaseAttackKey(mc);
            sweepCarryAttack = false;
            isBreakingActive = false;
        }
        releaseDigMovementKeys(mc);
        peekedNextTarget = null;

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

        // Multi-tier pit escape when stranded with remaining excavation work (water drop -> scaffold climb -> pearl)
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> pocket = HumanNavigator.floodWalkableArea(level, startFeet, 220);
        boolean pocketComplete = !HumanNavigator.didLastFloodTimeOut() && pocket.size() < 220;
        if (WaterClutchController.tryPlanWaterDescent(mc, player, level, pocket, pocketComplete)) {
            statusText = WaterClutchController.getStatusText();
            return;
        }
        if (cfg.useBambooScaffolding && ScaffoldController.tryPlanEscapeClimb(player, level, pocket, pocketComplete)) {
            statusText = ScaffoldController.getStatusText();
            return;
        }
        if (EnderPearlEscapeController.tryPlanEscape(mc, player, level, pocket, pocketComplete, BlueprintManager.getOrigin())) {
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

    private static boolean handleSafetyAndHazards(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        float hp = player.getHealth();
        if (!cfg.pauseOnDamage) {
            damageReactDelayTicks = -1;
            pendingDamageInitialHealth = -1f;
            hazardReactDelayTicks = -1;
            pendingHazardPauseMessage = null;
            if (hp < cfg.minHealthHearts * 2.0f) {
                pauseDigWithNotice(mc, "§c[Sleek] Digger paused — low health!");
                lastKnownHealth = hp;
                return true;
            }
            lastKnownHealth = hp;
            return false;
        }

        if (hazardReactDelayTicks >= 0) {
            HumanLookController.tick(player);
            if (--hazardReactDelayTicks < 0) {
                String msg = pendingHazardPauseMessage != null
                        ? pendingHazardPauseMessage
                        : "§c[Sleek] Emergency Pause — Hazard Detected!";
                pendingHazardPauseMessage = null;
                pauseDigWithNotice(mc, msg);
            }
            lastKnownHealth = hp;
            return true;
        }

        boolean inFireOrLava = player.isInLava() || (player.isOnFire() && !player.fireImmune());
        if (inFireOrLava || hp < cfg.minHealthHearts * 2.0f) {
            damageReactDelayTicks = -1;
            pendingDamageInitialHealth = -1f;
            String msg = inFireOrLava
                    ? "§c[Sleek] Digger paused — Fire / Lava Hazard!"
                    : "§c[Sleek] Digger paused — Low Health!";
            if (hp <= 6.0f) {
                pauseDigWithNotice(mc, msg);
            } else {
                pendingHazardPauseMessage = msg;
                hazardReactDelayTicks = HumanRhythmEngine.exGaussianTicks(2.0, 0.5, 0.6, 1, 3);
            }
            lastKnownHealth = hp;
            return true;
        }

        if (!player.getAbilities().invulnerable && (localTick % 5L == 0L)) {
            var creepers = level.getEntitiesOfClass(
                    Creeper.class,
                    player.getBoundingBox().inflate(7.5),
                    c -> c.isAlive() && (c.distanceToSqr(player) <= 5.5 * 5.5
                            || ((c.isIgnited() || c.getSwellDir() > 0) && c.distanceToSqr(player) <= 7.5 * 7.5)));
            if (!creepers.isEmpty()) {
                Creeper creeper = creepers.getFirst();
                boolean urgentFuse = creeper.isIgnited() || creeper.getSwellDir() > 0;
                if (cfg.glanceAtPlayers && player.hasLineOfSight(creeper)) {
                    HumanLookController.aimAt(creeper.getEyePosition());
                    pendingHazardPauseMessage = "§c[Sleek] Digger paused — Creeper Nearby!";
                    hazardReactDelayTicks = urgentFuse
                            ? HumanRhythmEngine.exGaussianTicks(1.5, 0.4, 0.5, 1, 2)
                            : HumanRhythmEngine.exGaussianTicks(2.8, 0.7, 0.9, 2, 5);
                } else {
                    pauseDigWithNotice(mc, "§c[Sleek] Digger paused — Creeper Nearby!");
                }
                lastKnownHealth = hp;
                return true;
            }
            var hostiles = level.getEntitiesOfClass(
                    Monster.class,
                    player.getBoundingBox().inflate(4.0),
                    m -> m.isAlive()
                            && !(m instanceof NeutralMob)
                            && m.distanceToSqr(player) <= 3.8 * 3.8
                            && player.hasLineOfSight(m));
            if (!hostiles.isEmpty()) {
                Monster hostile = hostiles.getFirst();
                if (cfg.glanceAtPlayers) {
                    HumanLookController.aimAt(hostile.getEyePosition());
                    pendingHazardPauseMessage = "§c[Sleek] Digger paused — Hostile Mob Nearby!";
                    hazardReactDelayTicks = HumanRhythmEngine.exGaussianTicks(2.6, 0.65, 0.8, 2, 5);
                } else {
                    pauseDigWithNotice(mc, "§c[Sleek] Digger paused — Hostile Mob Nearby!");
                }
                lastKnownHealth = hp;
                return true;
            }
        }

        if (lastKnownHealth > 0f && hp < lastKnownHealth - 0.5f && damageReactDelayTicks < 0) {
            if (hp <= 6.0f) {
                lastKnownHealth = hp;
                pauseDigWithNotice(mc, "§c[Sleek] Digger paused — critical damage taken!");
                return true;
            }
            pendingDamageInitialHealth = lastKnownHealth;
            damageReactDelayTicks = HumanRhythmEngine.exGaussianTicks(3.0, 0.75, 0.9, 2, 6);
            DamageSource earlySrc = player.getLastDamageSource();
            boolean earlyAttacker = (earlySrc != null && (earlySrc.getEntity() != null
                    || earlySrc.getDirectEntity() != null
                    || earlySrc.is(DamageTypeTags.IS_PLAYER_ATTACK)))
                    || player.getLastHurtByPlayer() != null
                    || player.getLastHurtByMob() != null;
            if (earlyAttacker) {
                tryGlanceAtNearbyFriend(mc);
            }
        }
        if (damageReactDelayTicks >= 0) {
            HumanLookController.tick(player);
            if (--damageReactDelayTicks < 0) {
                float initialHp = pendingDamageInitialHealth > 0f ? pendingDamageInitialHealth : lastKnownHealth;
                float lostHp = Math.max(0f, initialHp - hp);
                pendingDamageInitialHealth = -1f;
                DamageSource src = player.getLastDamageSource();
                boolean attackerHit = (src != null && (src.getEntity() != null
                        || src.getDirectEntity() != null
                        || src.is(DamageTypeTags.IS_PLAYER_ATTACK)))
                        || player.getLastHurtByPlayer() != null
                        || player.getLastHurtByMob() != null;
                boolean minorFall = cfg.ignoreMinorFallDamage
                        && !attackerHit
                        && src != null
                        && src.is(DamageTypeTags.IS_FALL)
                        && lostHp <= 4.5f
                        && hp >= cfg.minHealthHearts * 2.0f + 1.0f
                        && (localTick - lastIgnoredFallTick) > 160L;
                boolean expectedPearlHit = EnderPearlEscapeController.tryConsumeExpectedPearlDamage(lostHp, hp, attackerHit);
                if (minorFall || expectedPearlHit) {
                    if (minorFall) lastIgnoredFallTick = localTick;
                    if (HumanNavigator.isMoving()) {
                        HumanNavigator.softReset(mc);
                        walkingToSpot = null;
                        walkingForTarget = null;
                    }
                } else {
                    if (attackerHit) tryGlanceAtNearbyFriend(mc);
                    String notice = attackerHit
                            ? "§c[Sleek] Digger paused — Player / Mob Attack!"
                            : (src != null && src.is(DamageTypeTags.IS_FALL)
                                ? "§c[Sleek] Digger paused — Fall Damage!"
                                : "§c[Sleek] Digger paused — damage taken!");
                    lastKnownHealth = hp;
                    pauseDigWithNotice(mc, notice);
                    return true;
                }
            } else {
                lastKnownHealth = hp;
                return true;
            }
        }

        lastKnownHealth = hp;
        return false;
    }

    private static boolean beginAimAtTarget(Minecraft mc, LocalPlayer player, ClientLevel level,
                                             SleekConfig cfg, DigTarget next, boolean stepFirstTick) {
        Inventory inv = player.getInventory();
        BlockState targetState = level.getBlockState(next.pos());

        // Survival backpack tool upgrade intelligence (pulls Diamond/Netherite/fast tools from bag!)
        if (!player.hasInfiniteMaterials()) {
            Item betterBagTool = SurvivalSupplyManager.findBetterToolInBag(level, next.pos(), inv, targetState);
            if (betterBagTool != null && SurvivalSupplyManager.tryStartBagSwap(mc, betterBagTool)) {
                HumanPlacer.releaseAttackKey(mc);
                releaseDigMovementKeys(mc);
                sweepCarryAttack = false;
                isBreakingActive = false;
                activeTarget = null;
                statusText = SurvivalSupplyManager.getStatusText();
                return true;
            }
        }

        ItemStack chosenTool = inv.getItem(next.toolSlot());
        if (!player.hasInfiniteMaterials() && XpBottleRepairController.isToolCriticallyLow(chosenTool)) {
            if (XpBottleRepairController.tryStartRepairIfNeeded(mc, player, next.toolSlot())) {
                statusText = XpBottleRepairController.isActive() ? "REPAIRING TOOL" : "FETCHING XP";
                return true;
            }
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            statusText = "TOOL LOW — NEED XP";
            cooldownTicks = 20;
            return true;
        }

        boolean toolSwitched = inv.getSelectedSlot() != next.toolSlot();
        if (toolSwitched) {
            HumanPlacer.releaseAttackKey(mc);
            sweepCarryAttack = false;
            HumanHotbarController.stepTowardSlot(player, next.toolSlot(), false);
            hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(1.5 + (1.0 - cfg.buildSpeed) * 1.4, 0.45, 0.65, 1, 4);
            consecutiveBurst = 0;
        }

        activeTarget = next;
        activeToolSlot = next.toolSlot();
        aimTicks = 0;
        settleTicks = 0;
        miningTicks = 0;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;

        boolean carryNow = !toolSwitched && sweepCarryAttack;
        if (carryNow) {
            isBreakingActive = true;
            requiredSettleTicks = 0;
        } else {
            if (sweepCarryAttack) {
                HumanPlacer.releaseAttackKey(mc);
                sweepCarryAttack = false;
            }
            isBreakingActive = false;
            requiredSettleTicks = (consecutiveBurst >= 1 || cfg.buildSpeed >= 0.65f)
                    ? 0
                    : HumanRhythmEngine.exGaussianTicks(0.9, 0.35, 0.4, 0, 2);
        }

        double digRadius = RedstonePlacementRules.estimateAimTargetRadius(level, next.pos(), next.face());
        HumanLookController.aimAtDigSweep(next.hitPoint(), digRadius, carryNow, cfg.buildSpeed);
        if (stepFirstTick) {
            aimTicks++;
            HumanLookController.tick(player);
        }
        statusText = cfg.dig3x3Mode ? "DIGGING (3x3)" : "DIGGING (1x1)";
        return true;
    }

    private static void tickActiveDigTarget(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        BlockPos pos = activeTarget.pos();
        BlockState curState = level.getBlockState(pos);

        // Did the block break (or get cleared by 3x3 blast)?
        if (!needsExcavation(level, pos, curState)) {
            int prevLayer = lastDugLayerY;
            long prevSector = lastDugSectorKey;
            long curSector = sectorKey(pos);
            prevDugPos = lastDugPos;
            lastDugPos = pos;
            lastDugLayerY = pos.getY();
            lastDugSectorKey = curSector;
            lastProgressTick = localTick;

            activeTarget = null;
            isBreakingActive = false;
            miningTicks = 0;
            strayCrosshairPos = null;
            strayCrosshairTicks = 0;
            BlueprintManager.recordBreakEcho(pos, null);
            BlueprintManager.markStatsDirty();
            recomputeDigStats(level, false);

            // Evaluate continuous sweep-carry (single authoritative probability roll) and immediately
            // begin sweeping/aiming toward the next block with zero dead-air staring ticks!
            DigTarget peekNext = findBestVisibleDigTarget(player, level, cfg);
            peekedNextTarget = peekNext;
            boolean safeNow = isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true);
            boolean sameTool = peekNext != null && peekNext.toolSlot() == player.getInventory().getSelectedSlot();
            int manhattanHop = peekNext != null ? peekNext.pos().distManhattan(pos) : 99;
            boolean sameSlice = peekNext != null && (peekNext.pos().getY() == pos.getY()
                    || (peekNext.pos().getX() == pos.getX() && peekNext.pos().getZ() == pos.getZ()));
            double carryProb = DigPlannerMath.computeSweepCarryProbability(
                    cfg.buildSpeed, consecutiveBurst, manhattanHop, sameTool, sameSlice);
            boolean canSweepNext = safeNow && peekNext != null && RNG.nextDouble() < carryProb;

            if (canSweepNext) {
                sweepCarryAttack = true;
                postBreakReleaseLag = 0;
                consecutiveBurst++;
                HumanRhythmEngine.recordAction(true);
                cooldownTicks = 0;
                beginAimAtTarget(mc, player, level, cfg, peekNext, true);
                updateDigMovement(mc, player, level, cfg);
                return;
            }

            sweepCarryAttack = false;
            int releaseLag = (!safeNow || RNG.nextFloat() < 0.72f) ? 0 : 1;
            if (releaseLag <= 0) {
                HumanPlacer.releaseAttackKey(mc);
                HumanLookController.applyClickMicroRecoil(player);
            } else {
                postBreakReleaseLag = releaseLag;
            }

            // Occasional subtle, strictly non-destructive human micro-behaviors between sweeps
            if (cfg.microMistakes && peekNext != null && !player.isInWater() && player.onGround()) {
                if (localTick >= nextAllowedLookOnlyTick && RNG.nextFloat() < 0.020f) {
                    Vec3 glancePt = pickNaturalGlancePoint(mc, player, level, pos);
                    if (glancePt != null) {
                        HumanPlacer.releaseAttackKey(mc);
                        releaseDigMovementKeys(mc);
                        activeActionIsLookOnly = true;
                        lookOnlyHoldTicks = HumanRhythmEngine.exGaussianTicks(5.0, 1.4, 2.0, 3, 12);
                        aimTicks = 0;
                        microHabitsTargetPt = glancePt;
                        HumanLookController.aimAt(glancePt);
                        statusText = "INSPECTING DIG";
                        return;
                    }
                } else if (localTick >= nextAllowedChangeMindTick && RNG.nextFloat() < 0.015f) {
                    activeActionIsChangeMind = true;
                    changeMindAbortTicks = HumanRhythmEngine.exGaussianTicks(3.5, 0.8, 1.0, 2, 7);
                    beginAimAtTarget(mc, player, level, cfg, peekNext, true);
                    return;
                } else if (localTick >= nextAllowedMissSwingTick && RNG.nextFloat() < 0.008f) {
                    Vec3 airPt = findOffEdgeAirPoint(level, player, peekNext.pos(), peekNext.face());
                    if (airPt != null) {
                        HumanPlacer.releaseAttackKey(mc);
                        releaseDigMovementKeys(mc);
                        activeActionIsMissSwing = true;
                        aimTicks = 0;
                        microHabitsTargetPt = airPt;
                        HumanLookController.aimAt(airPt, 0.35);
                        return;
                    }
                }
            }

            scheduleDigCooldown(mc, player, cfg, true);

            // Natural cognitive transition breathers across layers, 8x8 sectors, or hotbar tools
            boolean switchedSector = prevSector != Long.MIN_VALUE && curSector != prevSector;
            boolean advancedLayer = prevLayer != Integer.MIN_VALUE && pos.getY() != prevLayer;
            boolean toolSwitched = peekNext != null && peekNext.toolSlot() != player.getInventory().getSelectedSlot();
            if (advancedLayer || switchedSector || toolSwitched) {
                double breathScale = Math.max(0.28, 1.25 - cfg.buildSpeed * 0.95);
                if (advancedLayer) {
                    cooldownTicks += Math.max(1, (int) Math.round(HumanRhythmEngine.exGaussianTicks(5.5, 1.4, 2.0, 2, 12) * breathScale));
                } else if (switchedSector) {
                    cooldownTicks += Math.max(1, (int) Math.round(HumanRhythmEngine.exGaussianTicks(3.4, 1.0, 1.4, 1, 8) * breathScale));
                } else {
                    cooldownTicks += Math.max(1, (int) Math.round(HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 1.0, 1, 6) * breathScale));
                }
            }

            if (!"INSPECTING DIG".equals(statusText) && !"AFK BREAK".equals(statusText) && peekNext != null) {
                beginAimAtTarget(mc, player, level, cfg, peekNext, true);
                updateDigMovement(mc, player, level, cfg);
            }
            return;
        }

        // Verify tool isn't critically low mid-dig
        Inventory inv = player.getInventory();
        if (activeToolSlot >= 0 && activeToolSlot < 9) {
            ItemStack tool = inv.getItem(activeToolSlot);
            if (!player.hasInfiniteMaterials() && XpBottleRepairController.isToolCriticallyLow(tool)) {
                HumanPlacer.releaseAttackKey(mc);
                releaseDigMovementKeys(mc);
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
                hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(1.5 + (1.0 - cfg.buildSpeed) * 1.4, 0.45, 0.65, 1, 4);
                return;
            }
        }

        // Smooth simultaneous move-while-mining tracking (head spring already ticked above)
        aimTicks++;
        updateDigMovement(mc, player, level, cfg);

        if (aimTicks > 45 && !isBreakingActive) {
            HumanPlacer.releaseAttackKey(mc);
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
            strayCrosshairPos = null;
            strayCrosshairTicks = 0;

            // In 3x3 mode, re-verify the actual hit face won't hit bedrock, chests, blueprint blocks, lava, or unsafe floor
            if (cfg.dig3x3Mode && !is3x3PlaneSafe(level, player, pos, bhr.getDirection(), true)) {
                HumanPlacer.releaseAttackKey(mc);
                skippedUntilTick.put(pos, localTick + 80L);
                activeTarget = null;
                isBreakingActive = false;
                sweepCarryAttack = false;
                return;
            }

            if (!isBreakingActive) {
                boolean itemFree = !player.isUsingItem();
                boolean aimReady = HumanLookController.isDigCrosshairReady(3.5f)
                        || (!HumanLookController.isSwingInProgress()
                        && aimTicks > Math.max(8, HumanLookController.getPlannedSwingTicks() + 2));
                if (itemFree && aimReady && ++settleTicks >= requiredSettleTicks) {
                    if (HumanPlacer.performLegitAttackBlock(mc, player, pos, bhr.getDirection(),
                            true, ClickArbiter.Source.AUTO_DIG)) {
                        lastInteractionClickTick = localTick;
                        isBreakingActive = true;
                        miningTicks = 0;
                    }
                }
            } else {
                miningTicks++;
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
                strayCrosshairPos = null;
                strayCrosshairTicks = 0;
            } else if (mc.hitResult instanceof BlockHitResult otherBhr
                    && otherBhr.getType() == HitResult.Type.BLOCK
                    && !otherBhr.getBlockPos().equals(pos)
                    && isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, false)) {
                // Crosshair is holding on another valid diggable foreground block while sweeping -> promote it cleanly
                BlockPos hitPos = otherBhr.getBlockPos();
                if (hitPos.equals(strayCrosshairPos)) {
                    strayCrosshairTicks++;
                } else {
                    strayCrosshairPos = hitPos.immutable();
                    strayCrosshairTicks = 1;
                }
                BlockState hitState = level.getBlockState(hitPos);
                int hitTool = HumanPlacer.findBestToolHotbarSlot(level, hitPos, inv, hitState);
                if (strayCrosshairTicks >= 2 && hitTool == inv.getSelectedSlot()) {
                    int yield = cfg.dig3x3Mode ? count3x3BlastYield(level, hitPos, otherBhr.getDirection()) : 1;
                    activeTarget = new DigTarget(hitPos.immutable(), otherBhr.getDirection(),
                            otherBhr.getLocation(), hitTool, yield, 0.0);
                    activeToolSlot = hitTool;
                    miningTicks = 0;
                    aimTicks = 0;
                    strayCrosshairPos = null;
                    strayCrosshairTicks = 0;
                    double rad = RedstonePlacementRules.estimateAimTargetRadius(level, hitPos, otherBhr.getDirection());
                    HumanLookController.aimAtDigSweep(otherBhr.getLocation(), rad, true, cfg.buildSpeed);
                    return;
                }
            } else if (miningTicks > 10 || (sweepCarryAttack && aimTicks > 22)) {
                // Lost sight of target mid-mine or swept past it -> re-select cleanly
                HumanPlacer.releaseAttackKey(mc);
                skippedUntilTick.put(pos, localTick + 40L);
                activeTarget = null;
                isBreakingActive = false;
                sweepCarryAttack = false;
                strayCrosshairPos = null;
                strayCrosshairTicks = 0;
            }
        }
    }

    private static void updateDigMovement(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        if (mc == null || mc.options == null || player == null || level == null) return;
        if (HumanNavigator.isMoving() || activeTarget == null || !player.onGround()
                || player.isInWater() || player.isUsingItem() || mc.gui.screen() != null
                || deepAfkPauseActive || activeActionIsLookOnly || activeActionIsChangeMind || activeActionIsMissSwing) {
            releaseDigMovementKeys(mc);
            return;
        }

        if (digMoveHoldTicks > 0) {
            digMoveHoldTicks--;
            // Re-validate current direction safety every tick so we never step onto a cliff or near lava
            double dirX = digMoveW ? -Math.sin(Math.toRadians(player.getYRot())) : (digMoveS ? Math.sin(Math.toRadians(player.getYRot())) : 0.0);
            double dirZ = digMoveW ? Math.cos(Math.toRadians(player.getYRot())) : (digMoveS ? -Math.cos(Math.toRadians(player.getYRot())) : 0.0);
            if (digMoveA) {
                dirX += Math.cos(Math.toRadians(player.getYRot()));
                dirZ += Math.sin(Math.toRadians(player.getYRot()));
            } else if (digMoveD) {
                dirX -= Math.cos(Math.toRadians(player.getYRot()));
                dirZ -= Math.sin(Math.toRadians(player.getYRot()));
            }
            double len = Math.hypot(dirX, dirZ);
            if (len > 1.0e-4 && !isSafeDigMoveDirection(level, player, dirX / len, dirZ / len)) {
                releaseDigMovementKeys(mc);
                return;
            }
            applyDigMovementKeys(mc);
            return;
        }

        // Pull upcoming cut direction straight from thought-path preview if available
        BlockPos lookaheadPos = (!thoughtPathTargets.isEmpty() && !thoughtPathTargets.getFirst().equals(activeTarget.pos()))
                ? thoughtPathTargets.getFirst()
                : (peekedNextTarget != null ? peekedNextTarget.pos() : null);
        if (lookaheadPos != null && !needsExcavation(level, lookaheadPos, level.getBlockState(lookaheadPos))) {
            peekedNextTarget = null;
            lookaheadPos = null;
        }
        if (lookaheadPos == null && (localTick % 4L == 0L)) {
            DigTarget candidate = findBestVisibleDigTarget(player, level, cfg);
            if (candidate != null && !candidate.pos().equals(activeTarget.pos())) {
                peekedNextTarget = candidate;
                lookaheadPos = candidate.pos();
            }
        }

        boolean hasNext = lookaheadPos != null && !lookaheadPos.equals(activeTarget.pos());
        double nextX = hasNext ? lookaheadPos.getX() + 0.5 : 0.0;
        double nextZ = hasNext ? lookaheadPos.getZ() + 0.5 : 0.0;
        double maxReach = ReachCheck.getBreakReach(4.2);

        DigPlannerMath.MoveIntent intent = DigPlannerMath.computeMoveWhileMiningIntent(
                player.getX(), player.getZ(), player.getYRot(),
                activeTarget.pos().getX() + 0.5, activeTarget.pos().getZ() + 0.5,
                hasNext, nextX, nextZ,
                maxReach, preferredDigDist,
                digMoveW, digMoveS, digMoveA, digMoveD);

        if (!intent.anyKey() || !isSafeDigMoveDirection(level, player, intent.probeWorldDx(), intent.probeWorldDz())) {
            releaseDigMovementKeys(mc);
            return;
        }

        digMoveW = intent.forward();
        digMoveS = intent.backward();
        digMoveA = intent.left();
        digMoveD = intent.right();
        digMoveHoldTicks = HumanRhythmEngine.exGaussianTicks(4.2, 1.0, 1.2, 3, 7);
        applyDigMovementKeys(mc);
    }

    private static boolean isSafeDigMoveDirection(ClientLevel level, LocalPlayer player, double dirX, double dirZ) {
        if (level == null || player == null) return false;
        BlockPos curFeet = HumanNavigator.getPlayerFeetPos(player);
        for (double probeDist : new double[]{0.55, 0.98}) {
            BlockPos probeFeet = BlockPos.containing(
                    player.getX() + dirX * probeDist,
                    player.getY() + 0.10,
                    player.getZ() + dirZ * probeDist);
            if (!level.isLoaded(probeFeet)) return false;
            if (HumanNavigator.isUnsafeFluid(level, probeFeet)
                    || HumanNavigator.isWaterFluid(level, probeFeet)
                    || HumanNavigator.isAdjacentToLava(level, probeFeet)) {
                return false;
            }
            if (probeFeet.equals(curFeet)) continue;
            BlockState below = level.getBlockState(probeFeet.below());
            boolean sameLevelSupport = !below.getCollisionShape(level, probeFeet.below()).isEmpty()
                    && !HumanNavigator.isUnsafeFluid(level, probeFeet.below());
            boolean safeStepDown = HumanNavigator.isWalkableSpot(level, probeFeet.below())
                    && !HumanNavigator.isAdjacentToLava(level, probeFeet.below());
            if (!sameLevelSupport && !safeStepDown) {
                return false;
            }
        }
        return true;
    }

    private static void applyDigMovementKeys(Minecraft mc) {
        if (mc == null || mc.options == null) return;
        mc.options.keySprint.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyUp.setDown(digMoveW);
        mc.options.keyDown.setDown(digMoveS);
        mc.options.keyLeft.setDown(digMoveA);
        mc.options.keyRight.setDown(digMoveD);
    }

    private static void releaseDigMovementKeys(Minecraft mc) {
        digMoveW = false;
        digMoveS = false;
        digMoveA = false;
        digMoveD = false;
        digMoveHoldTicks = 0;
        if (mc == null || mc.options == null || HumanNavigator.isMoving()) return;
        HumanNavigator.releaseStrafeKeys(mc);
        mc.options.keySprint.setDown(false);
        HumanNavigator.releaseIceBrakeKeys(mc);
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

    private static void scheduleDigCooldown(Minecraft mc, LocalPlayer player, SleekConfig cfg, boolean inFlow) {
        if (inFlow) consecutiveBurst++;
        else consecutiveBurst = 0;
        HumanRhythmEngine.recordAction(inFlow);

        // Focus-epoch drift: subtly shifts standing comfort distance and digging cadence every ~55 blocks
        if (--blocksUntilFocusShift <= 0) {
            blocksUntilFocusShift = HumanLookController.exponentialTicks(55.0, 22, 120);
            preferredDigDist = 1.68 + RNG.nextDouble() * 0.72;
            focusPaceMult = HumanRhythmEngine.softBoundFloat((float) Math.exp(RNG.nextGaussian() * 0.12), 0.78f, 1.32f);
        }

        double baseMu = DigPlannerMath.computeDigDelayBaseMu(cfg.buildSpeed, focusPaceMult, consecutiveBurst, inFlow);
        int delay = (cfg.buildSpeed >= 0.75f && inFlow && consecutiveBurst >= 2)
                ? 0
                : HumanRhythmEngine.exGaussianTicks(baseMu, Math.max(0.25, baseMu * 0.22), Math.max(0.35, baseMu * 0.30), 0, 6);

        // Multi-tier memoryless exponential session breaks scaled by pauseChance
        // Never take medium/long AFK pauses underwater or perched near lava/mid-air
        float pauseChance = Math.max(0.0f, Math.min(1.0f, cfg.pauseChance));
        boolean intentionalBreak = false;
        if (pauseChance > 0.02f) {
            float pauseScale = HumanRhythmEngine.getPauseScale();
            boolean safeForLongBreak = player != null
                    && mc != null && mc.level != null
                    && !player.isInWater()
                    && player.onGround()
                    && !HumanNavigator.isAdjacentToLava(mc.level, HumanNavigator.getPlayerFeetPos(player));
            double rateMult = Math.max(0.25, pauseChance * 2.2);

            if (safeForLongBreak && localTick >= nextLongAfkTick) {
                nextLongAfkTick = localTick + HumanLookController.exponentialTicks((18000.0 / rateMult) / pauseScale, 7500, 36000);
                nextMedPauseTick = localTick + HumanLookController.exponentialTicks((4800.0 / rateMult) / pauseScale, 1800, 11000);
                nextShortPauseTick = localTick + HumanLookController.exponentialTicks((1350.0 / rateMult) / pauseScale, 550, 3200);
                consecutiveBurst = 0;
                boolean multiMinAfk = RNG.nextFloat() < 0.32f;
                int afkTicks = multiMinAfk
                        ? HumanLookController.logNormalTicks(3000.0 * pauseScale, 0.35, 1600, 5200)
                        : HumanLookController.logNormalTicks(1250.0 * pauseScale, 0.38, 600, 2600);
                if (multiMinAfk) HumanRhythmEngine.resetSessionFatigue();
                else HumanRhythmEngine.recordRestTicks(afkTicks);
                delay += afkTicks;
                deepAfkPauseActive = true;
                deepAfkInitialTicks = delay;
                intentionalBreak = true;
                statusText = multiMinAfk ? "AFK BREAK" : "INSPECTING DIG";
                if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
            } else if (safeForLongBreak && localTick >= nextMedPauseTick) {
                nextMedPauseTick = localTick + HumanLookController.exponentialTicks((4800.0 / rateMult) / pauseScale, 1800, 11000);
                nextShortPauseTick = localTick + HumanLookController.exponentialTicks((1350.0 / rateMult) / pauseScale, 550, 3200);
                consecutiveBurst = 0;
                int medPause = HumanLookController.logNormalTicks(195.0 * pauseScale * (0.65 + 0.45 * pauseChance), 0.40, 85, 420);
                HumanRhythmEngine.recordRestTicks(medPause);
                delay += medPause;
                intentionalBreak = true;
                statusText = "INSPECTING DIG";
                if (mc != null && player != null && mc.level != null && RNG.nextFloat() < 0.38f) {
                    tryWalkStepBackAdmireDig(player, mc.level);
                }
                if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
                if (!HumanLookController.isActive() && player != null) {
                    double ang = Math.toRadians(player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 75.0f + 90.0f);
                    Vec3 lookPt = player.getEyePosition().add(Math.cos(ang) * 5.0, (RNG.nextDouble() - 0.30) * 2.2, Math.sin(ang) * 5.0);
                    HumanLookController.aimAt(lookPt);
                }
            } else if (localTick >= nextShortPauseTick) {
                nextShortPauseTick = localTick + HumanLookController.exponentialTicks((1350.0 / rateMult) / pauseScale, 550, 3200);
                int inspect = HumanLookController.logNormalTicks(28.0 * pauseScale * (0.65 + 0.55 * pauseChance), 0.35, 14, 72);
                HumanRhythmEngine.recordRestTicks(inspect);
                delay += inspect;
                consecutiveBurst = 0;
                intentionalBreak = true;
                statusText = "INSPECTING DIG";
                if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
            } else if (--blocksUntilMicroBreak <= 0) {
                blocksUntilMicroBreak = Math.max(22, (int) Math.round(HumanLookController.exponentialTicks(
                        (42.0 / Math.max(0.25, pauseChance * 2.5)) / pauseScale, 18, 95)));
                int micro = HumanRhythmEngine.exGaussianTicks(3.6 * pauseScale, 1.0, 1.5, 2, 10);
                HumanRhythmEngine.recordRestTicks(micro);
                delay += micro;
                consecutiveBurst = 0;
                intentionalBreak = true;
            }
        }
        cooldownTicks = delay;
        if (intentionalBreak) {
            intentionalRestUntilTick = localTick + delay + 40L;
        }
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
        if (b == null) {
            thoughtPathTargets.clear();
            return null;
        }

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
        thoughtCandidatesScratch.clear();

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

                    boolean aligned3x3 = false;
                    if (use3x3) {
                        boolean alignedX = Math.floorMod(x - b[0], 3) == 1;
                        boolean alignedY = Math.floorMod(y - b[1], 3) == 1;
                        boolean alignedZ = Math.floorMod(z - b[2], 3) == 1;
                        aligned3x3 = ((alignedX ? 1 : 0) + (alignedY ? 1 : 0) + (alignedZ ? 1 : 0) >= 2);
                    }

                    double distFromLast = lastDugPos != null ? Math.sqrt(pos.distSqr(lastDugPos)) : -1.0;
                    int manhattanFromLast = lastDugPos != null ? pos.distManhattan(lastDugPos) : 99;
                    boolean sameRunDir = lastDugPos != null && hasRunStep
                            && Integer.signum(x - lastDugPos.getX()) == runDx
                            && Integer.signum(y - lastDugPos.getY()) == runDy
                            && Integer.signum(z - lastDugPos.getZ()) == runDz;
                    boolean sameColumnXZ = lastDugPos != null && x == lastDugPos.getX() && z == lastDugPos.getZ();
                    boolean sameSector8x8 = lastDugSectorKey != Long.MIN_VALUE && sectorKey(pos) == lastDugSectorKey;
                    int lookaheadChain = countDigLookaheadChain(level, b, pos, toolSlot, inv);

                    BlockState above = level.getBlockState(pos.above());
                    boolean fallingAbove = above.is(Blocks.SAND) || above.is(Blocks.RED_SAND) || above.is(Blocks.GRAVEL);

                    Vec3 toPt = bestFaceHit.getLocation().subtract(eye);
                    double len = toPt.length();
                    double dot = (len > 1.0e-5) ? Mth.clamp(gazeDir.dot(toPt.scale(1.0 / len)), -1.0, 1.0) : 1.0;
                    double jitter = (RNG.nextFloat() - 0.5f) * 0.85f * HumanRhythmEngine.getJitterScale();

                    double score = DigPlannerMath.scoreDigCandidate(
                            x, y, z,
                            feetPos.getY(), b[4],
                            Math.sqrt(distSq),
                            distFromLast,
                            manhattanFromLast,
                            dot,
                            hasRunStep,
                            sameRunDir,
                            sameColumnXZ,
                            pos.equals(feetUnder),
                            toolSlot == inv.getSelectedSlot(),
                            fallingAbove,
                            use3x3,
                            yield,
                            spilledBoundary,
                            aligned3x3,
                            sameSector8x8,
                            lookaheadChain,
                            jitter);

                    DigTarget cand = new DigTarget(pos.immutable(), bestFaceHit.getDirection(), bestFaceHit.getLocation(), toolSlot, yield, score);
                    thoughtCandidatesScratch.add(cand);
                    if (best == null || score < best.score()) {
                        best = cand;
                    }
                }
            }
        }

        thoughtPathTargets.clear();
        if (best != null && thoughtCandidatesScratch.size() > 1) {
            thoughtCandidatesScratch.sort(Comparator.comparingDouble(DigTarget::score));
            for (int i = 0; i < thoughtCandidatesScratch.size() && thoughtPathTargets.size() < 3; i++) {
                BlockPos candPos = thoughtCandidatesScratch.get(i).pos();
                if (!candPos.equals(best.pos()) && !thoughtPathTargets.contains(candPos)) {
                    thoughtPathTargets.add(candPos);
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

        // Phase 1: Cluster-coverage inverted flood scan — favors spots covering dense excavation
        // pockets in the current 8x8 sector at natural focus-epoch vantage distance.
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
            double bestBlockEyeDist = 0.0;
            int coveredCount = 0;

            for (int y = maxY; y >= minY; y--) {
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (isSkipped(pos) || !level.isLoaded(pos)) continue;
                        BlockState st = level.getBlockState(pos);
                        if (!needsExcavation(level, pos, st) || touchesLava(level, pos)) continue;
                        if (pos.equals(spotFeetUnder) && isUnsafeFloorDrop(level, pos)) continue;
                        if (ReachCheck.closestFaceDist(simEye, level, pos) > safeStandReach) continue;
                        if (!hasVisibleDigFaceFrom(level, player, simEye, spotFeetUnder, pos, st, reach, use3x3)) continue;
                        coveredCount++;
                        if (bestBlock == null) {
                            bestBlock = pos;
                            bestBlockEyeDist = simEye.distanceTo(Vec3.atCenterOf(pos));
                        }
                        if (coveredCount >= 8) break;
                    }
                    if (coveredCount >= 8) break;
                }
                if (coveredCount >= 8) break;
            }

            if (bestBlock != null) {
                double walkDist = Math.sqrt(startFeet.distSqr(spot));
                double score = (b[4] - bestBlock.getY()) * 2.8
                        + walkDist * 1.25
                        + Math.abs(bestBlockEyeDist - preferredDigDist) * 1.45
                        - Math.min(8, coveredCount) * 2.15;
                if (lastDugPos != null) {
                    score += Math.sqrt(bestBlock.distSqr(lastDugPos)) * 0.45;
                }
                if (lastDugSectorKey != Long.MIN_VALUE && sectorKey(bestBlock) == lastDugSectorKey) {
                    score -= 1.85;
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
            if (HumanNavigator.navigateTo(level, player, cand.standSpot())) {
                walkingToSpot = cand.standSpot();
                walkingForTarget = cand.targetPos();
                trackedWalkGoal = walkingToSpot;
                trackedBestWalkDistSq = player.position().distanceToSqr(
                        walkingToSpot.getX() + 0.5, walkingToSpot.getY(), walkingToSpot.getZ() + 0.5);
                trackedWalkProgressTick = localTick;
                trackedWalkSessionStartTick = localTick;
                return true;
            }
            badStandUntilTick.put(cand.standSpot(), localTick + 120L);
        }
        return false;
    }

    private static long sectorKey(BlockPos pos) {
        return (((long) (pos.getX() >> 3)) << 32) | ((pos.getZ() >> 3) & 0xFFFFFFFFL);
    }

    private static int countDigLookaheadChain(ClientLevel level, int[] b, BlockPos center, int toolSlot, Inventory inv) {
        int chain = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    int nx = center.getX() + dx;
                    int ny = center.getY() + dy;
                    int nz = center.getZ() + dz;
                    if (nx < b[0] || nx > b[3] || ny < b[1] || ny > b[4] || nz < b[2] || nz > b[5]) continue;
                    BlockPos nbr = new BlockPos(nx, ny, nz);
                    if (isSkipped(nbr) || !level.isLoaded(nbr)) continue;
                    BlockState nst = level.getBlockState(nbr);
                    if (!needsExcavation(level, nbr, nst) || touchesLava(level, nbr)) continue;
                    if (!hasAnyOpenNeighbor(level, nbr)) continue;
                    int nbrTool = HumanPlacer.findBestToolHotbarSlot(level, nbr, inv, nst);
                    chain += (nbrTool == toolSlot ? 2 : 1);
                    if (chain >= 4) return 4;
                }
            }
        }
        return chain;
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

    // ---------------- Human Habits, Water Stabilization & 3-Tier Auto-Recovery ----------------

    private static void tryGlanceAtNearbyFriend(Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) return;
        AbstractClientPlayer nearest = StaffSafetyGuard.findNearbyRealPlayer(mc, 7.0);
        if (nearest != null && !nearest.isInvisible() && mc.player.hasLineOfSight(nearest)) {
            HumanLookController.aimAt(nearest.getEyePosition());
        }
    }

    private static Vec3 pickNaturalGlancePoint(Minecraft mc, LocalPlayer player, ClientLevel level, BlockPos focusPos) {
        if (SleekConfig.get().glanceAtPlayers && RNG.nextFloat() < 0.22f) {
            AbstractClientPlayer friend = StaffSafetyGuard.findNearbyRealPlayer(mc, 10.0);
            if (friend != null && !friend.isInvisible() && player.hasLineOfSight(friend)) {
                return friend.getEyePosition();
            }
        }
        if (focusPos != null && RNG.nextFloat() < 0.65f) {
            for (int attempt = 0; attempt < 8; attempt++) {
                int ox = RNG.nextInt(7) - 3;
                int oy = RNG.nextInt(4) - 1;
                int oz = RNG.nextInt(7) - 3;
                if (ox == 0 && oy == 0 && oz == 0) continue;
                BlockPos cand = focusPos.offset(ox, oy, oz);
                if (!level.isLoaded(cand)) continue;
                BlockState st = level.getBlockState(cand);
                if (!st.isAir() && !st.canBeReplaced()) {
                    return Vec3.atCenterOf(cand);
                }
            }
        }
        double ang = Math.toRadians(player.getYRot() + 90.0 + (RNG.nextGaussian() * 28.0));
        double dist = 5.0 + RNG.nextDouble() * 3.5;
        double dy = (RNG.nextDouble() - 0.35) * 1.4;
        return player.getEyePosition().add(Math.cos(ang) * dist, dy, Math.sin(ang) * dist);
    }

    private static Vec3 findOffEdgeAirPoint(ClientLevel level, LocalPlayer player, BlockPos blockPos, Direction face) {
        if (level == null || player == null || blockPos == null || face == null) return null;
        Vec3 eye = player.getEyePosition();
        Vec3 center = Vec3.atCenterOf(blockPos).add(face.getStepX() * 0.45, face.getStepY() * 0.45, face.getStepZ() * 0.45);
        double maxMissReach = ReachCheck.getBreakReach(4.2);
        for (int tries = 0; tries < 6; tries++) {
            double rx = (face.getAxis() == Direction.Axis.X) ? 0.0 : (RNG.nextBoolean() ? 1 : -1) * (0.62 + RNG.nextDouble() * 0.22);
            double ry = (face.getAxis() == Direction.Axis.Y) ? 0.0 : (RNG.nextBoolean() ? 1 : -1) * (0.62 + RNG.nextDouble() * 0.22);
            double rz = (face.getAxis() == Direction.Axis.Z) ? 0.0 : (RNG.nextBoolean() ? 1 : -1) * (0.62 + RNG.nextDouble() * 0.22);
            Vec3 cand = center.add(rx, ry, rz);
            if (eye.distanceToSqr(cand) > maxMissReach * maxMissReach) continue;
            Vec3 rayEnd = eye.add(cand.subtract(eye).normalize().scale(maxMissReach));
            HitResult hr = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (hr.getType() == HitResult.Type.MISS) {
                return cand;
            }
        }
        return null;
    }

    private static void tryWalkStepBackAdmireDig(LocalPlayer player, ClientLevel level) {
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> reach = HumanNavigator.floodWalkableArea(level, feet, 160);
        if (reach == null || reach.isEmpty()) return;
        BlockPos bestSpot = null;
        double bestScore = -1.0;
        for (BlockPos cand : reach) {
            double dSq = cand.distSqr(feet);
            if (dSq < 6.0 || dSq > 32.0) continue;
            if (!HumanNavigator.isWalkableSpot(level, cand) || HumanNavigator.isAdjacentToLava(level, cand)) continue;
            double score = RNG.nextDouble() * 8.0 - Math.abs(Math.sqrt(dSq) - 3.6);
            if (score > bestScore) {
                bestScore = score;
                bestSpot = cand.immutable();
            }
        }
        if (bestSpot != null) {
            HumanNavigator.navigateTo(level, player, bestSpot);
        }
    }

    private static void treadWaterIfFloating(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (mc == null || mc.options == null || player == null || level == null) return;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        if (!player.isInWater() || player.onGround() || level.getBlockState(feet).is(Blocks.SCAFFOLDING)) return;
        if (--waterBobTicks <= 0) {
            waterBobTicks = HumanRhythmEngine.exGaussianTicksUnpaced(10.5, 2.4, 2.8, 7, 18);
            waterBobTarget = 0.08 + RNG.nextDouble() * 0.30;
        }
        boolean shouldFloat = player.isUnderWater() || player.getY() < feet.getY() + waterBobTarget;
        mc.options.keyJump.setDown(shouldFloat);
    }

    private static boolean isIntentionalHumanRestActive(LocalPlayer player) {
        if (player == null) return false;
        if (deepAfkPauseActive || localTick < intentionalRestUntilTick) {
            return true;
        }
        if ("INSPECTING DIG".equals(statusText) || "AFK BREAK".equals(statusText)) {
            return true;
        }
        return walkingForTarget == null && walkingToSpot == null && cooldownTicks > 20 && HumanNavigator.isMoving();
    }

    private static boolean isWaitingOrPausedStatus(String status) {
        if (status == null) return false;
        return switch (status) {
            case "PAUSED", "INSPECTING DIG", "AFK BREAK",
                 "REPAIRING TOOL", "FETCHING XP", "XP REPAIR", "EATING FOOD",
                 "TOOL LOW — NEED XP", "SURFACING FOR AIR" -> true;
            default -> false;
        };
    }

    private static boolean checkAndRunDigAutoRecovery(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (cachedTotalDigBlocks <= 0 || cachedRemainingDigBlocks <= 0) {
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            return false;
        }
        if (isIntentionalHumanRestActive(player)) {
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            lastProgressTick = localTick;
            trackedWalkGoal = null;
            trackedBestWalkDistSq = Double.MAX_VALUE;
            trackedWalkProgressTick = localTick;
            trackedWalkSessionStartTick = -1L;
            return false;
        }
        if (lastRemainingSnapshot < 0) {
            lastRemainingSnapshot = cachedRemainingDigBlocks;
        }
        boolean progressed = cachedRemainingDigBlocks < lastRemainingSnapshot;
        boolean snapshotChanged = cachedRemainingDigBlocks != lastRemainingSnapshot;
        if (progressed) {
            progressBlocksSinceAutoReset += (lastRemainingSnapshot - cachedRemainingDigBlocks);
            lastRemainingSnapshot = cachedRemainingDigBlocks;
            lastProgressTick = localTick;
            if (progressBlocksSinceAutoReset >= AUTO_RESET_COOLDOWN_BLOCKS) {
                consecutiveAutoResets = 0;
                progressBlocksSinceAutoReset = 0;
            }
        } else if (snapshotChanged) {
            lastRemainingSnapshot = cachedRemainingDigBlocks;
        }
        if (snapshotChanged || (localTick - lastProgressTick) <= 10L) {
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            trackedWalkGoal = null;
            trackedBestWalkDistSq = Double.MAX_VALUE;
            trackedWalkProgressTick = localTick;
            trackedWalkSessionStartTick = -1L;
            return false;
        }
        if (isWaitingOrPausedStatus(statusText)) {
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            lastProgressTick = localTick;
            trackedWalkSessionStartTick = -1L;
            return false;
        }

        Vec3 pos = player.position();
        if (stuckAnchorPos == null || pos.distanceToSqr(stuckAnchorPos) > 1.8 * 1.8) {
            stuckAnchorPos = pos;
            stuckAnchorTick = localTick;
        }

        boolean makingLongWalkProgress = false;
        if (HumanNavigator.isMoving() && walkingToSpot != null) {
            if (trackedWalkSessionStartTick < 0L) {
                trackedWalkSessionStartTick = localTick;
            }
            double goalDistSq = pos.distanceToSqr(
                    walkingToSpot.getX() + 0.5, walkingToSpot.getY(), walkingToSpot.getZ() + 0.5);
            if (!walkingToSpot.equals(trackedWalkGoal)) {
                trackedWalkGoal = walkingToSpot;
                trackedBestWalkDistSq = goalDistSq;
                if (trackedWalkProgressTick <= 0L) trackedWalkProgressTick = localTick;
            } else if (goalDistSq < Math.pow(Math.max(0.0, Math.sqrt(trackedBestWalkDistSq) - 0.85), 2)) {
                trackedBestWalkDistSq = goalDistSq;
                trackedWalkProgressTick = localTick;
            }
            long walkSessionTicks = localTick - trackedWalkSessionStartTick;
            makingLongWalkProgress = (localTick - trackedWalkProgressTick) < 120L
                    && walkSessionTicks < MAX_LONG_WALK_SUPPRESS_TICKS
                    && goalDistSq > 4.0 * 4.0;
        } else {
            trackedWalkGoal = null;
            trackedBestWalkDistSq = Double.MAX_VALUE;
            trackedWalkProgressTick = localTick;
            trackedWalkSessionStartTick = -1L;
        }

        long minCooldown = consecutiveAutoResets >= 2 ? 260L : 160L;
        if (localTick - lastAutoResetTick < minCooldown) {
            return false;
        }

        long stationaryStuckTicks = localTick - stuckAnchorTick;
        long noProgressTicks = localTick - lastProgressTick;
        if (stationaryStuckTicks >= 180L && !makingLongWalkProgress) {
            autoRecoverDigger(mc, "stationary stall in " + statusText);
            return true;
        }
        if (noProgressTicks >= 480L) {
            autoRecoverDigger(mc, "no-progress loop in " + statusText);
            return true;
        }
        return false;
    }

    private static void autoRecoverDigger(Minecraft mc, String reason) {
        consecutiveAutoResets++;
        progressBlocksSinceAutoReset = 0;
        lastAutoResetTick = localTick;
        stuckAnchorPos = mc != null && mc.player != null ? mc.player.position() : null;
        stuckAnchorTick = localTick;
        intentionalRestUntilTick = -100L;
        trackedWalkGoal = null;
        trackedBestWalkDistSq = Double.MAX_VALUE;
        trackedWalkProgressTick = localTick;
        trackedWalkSessionStartTick = -1L;

        BlockPos stuckPosSnapshot = activeTarget != null ? activeTarget.pos() : null;
        BlockPos walkingTargetSnapshot = walkingForTarget;
        BlockPos walkingSpotSnapshot = walkingToSpot;
        SleekClient.debugLog("[Sleek] Auto-recovering digger (attempt #{}, {}) — running spatial reset",
                consecutiveAutoResets, reason);

        HumanPlacer.releaseAttackKey(mc);
        releaseDigMovementKeys(mc);
        activeTarget = null;
        peekedNextTarget = null;
        thoughtPathTargets.clear();
        walkingForTarget = null;
        walkingToSpot = null;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        activeActionIsLookOnly = false;
        activeActionIsChangeMind = false;
        activeActionIsMissSwing = false;
        microHabitsTargetPt = null;
        aimTicks = 0;
        settleTicks = 0;
        miningTicks = 0;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;

        skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badStandUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        if (consecutiveAutoResets >= 3) {
            badStandUntilTick.clear();
        }
        long deferTicks = consecutiveAutoResets >= 2 ? (consecutiveAutoResets >= 3 ? 420L : 220L) : 120L;
        if (stuckPosSnapshot != null) skippedUntilTick.put(stuckPosSnapshot, localTick + deferTicks);
        if (walkingTargetSnapshot != null && !walkingTargetSnapshot.equals(stuckPosSnapshot)) {
            skippedUntilTick.put(walkingTargetSnapshot, localTick + deferTicks);
        }
        if (walkingSpotSnapshot != null) {
            badStandUntilTick.put(walkingSpotSnapshot, localTick + deferTicks);
        }

        HumanLookController.resetAll();
        HumanHotbarController.reset();
        HumanNavigator.softReset(mc);
        ScaffoldController.reset(mc);
        WaterClutchController.clearBlacklists();
        EnderPearlEscapeController.clearBlacklists();
        XpBottleRepairController.reset(mc);
        statusText = "RECOVERING...";
        cooldownTicks = 4;

        if (mc != null && mc.player != null && mc.level != null) {
            LocalPlayer p = mc.player;
            ClientLevel lvl = mc.level;
            BlockPos feet = HumanNavigator.getPlayerFeetPos(p);
            if (consecutiveAutoResets == 1) {
                if (tryMicroRepositionOutOfStall(p, lvl, stuckPosSnapshot)) {
                    cooldownTicks = 0;
                }
            } else if (consecutiveAutoResets == 2) {
                BlockPos clearing = findOpenClearingSpot(lvl, feet, 8, stuckPosSnapshot);
                if (clearing != null && !clearing.equals(feet) && HumanNavigator.navigateTo(lvl, p, clearing)) {
                    walkingToSpot = clearing;
                    walkingForTarget = null;
                    statusText = "RECOVERING...";
                    cooldownTicks = 0;
                } else if (tryMicroRepositionOutOfStall(p, lvl, stuckPosSnapshot)) {
                    cooldownTicks = 0;
                }
            } else {
                Set<BlockPos> reach = HumanNavigator.floodWalkableArea(lvl, feet, 220);
                boolean reachComplete = !HumanNavigator.didLastFloodTimeOut() && reach.size() < 220;
                boolean escaped = WaterClutchController.tryPlanWaterDescent(mc, p, lvl, reach, reachComplete);
                if (!escaped && SleekConfig.get().useBambooScaffolding) {
                    escaped = ScaffoldController.tryPlanEscapeClimb(p, lvl, reach, reachComplete);
                }
                if (!escaped) {
                    escaped = EnderPearlEscapeController.tryPlanEscape(mc, p, lvl, reach, reachComplete, BlueprintManager.getOrigin());
                }
                if (escaped) {
                    cooldownTicks = 0;
                } else {
                    BlockPos clearing = findOpenClearingSpot(lvl, feet, 12, stuckPosSnapshot);
                    if (clearing != null && !clearing.equals(feet) && HumanNavigator.navigateTo(lvl, p, clearing)) {
                        walkingToSpot = clearing;
                        walkingForTarget = null;
                        cooldownTicks = 0;
                    }
                }
            }
        }

        if (mc != null && mc.gui != null && mc.gui.hud != null && consecutiveAutoResets <= 3) {
            String msg = consecutiveAutoResets >= 3
                    ? "§e[Sleek] Deep dig stall — running spatial escape & skipping blocked cell..."
                    : (consecutiveAutoResets == 2
                    ? "§e[Sleek] Still stuck digging — repositioning to open ground..."
                    : "§e[Sleek] Dig stall detected — repositioning & auto-resuming...");
            mc.gui.hud.setOverlayMessage(Component.literal(msg), false);
        }
    }

    private static boolean tryMicroRepositionOutOfStall(LocalPlayer player, ClientLevel level, BlockPos avoidPos) {
        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    BlockPos cand = feetNow.offset(dx, dy, dz);
                    if (avoidPos != null && (cand.equals(avoidPos) || cand.above().equals(avoidPos))) continue;
                    if (!HumanNavigator.isWalkableSpot(level, cand) || HumanNavigator.isAdjacentToLava(level, cand)) continue;
                    int exits = countSafeWalkExits(level, cand, null);
                    double avoidBonus = (avoidPos != null) ? -Math.min(3.5, Math.sqrt(cand.distSqr(avoidPos))) * 1.5 : 0.0;
                    double score = Math.sqrt(feetNow.distSqr(cand)) - exits * 2.5 + avoidBonus;
                    if (score < bestScore) {
                        bestScore = score;
                        best = cand.immutable();
                    }
                }
            }
        }
        if (best != null && HumanNavigator.navigateToPrecise(level, player, best)) {
            walkingForTarget = null;
            walkingToSpot = best;
            statusText = "RECOVERING...";
            return true;
        }
        return false;
    }

    private static BlockPos findOpenClearingSpot(ClientLevel level, BlockPos origin, int radius, BlockPos avoidPos) {
        Set<BlockPos> reachable = HumanNavigator.floodWalkableArea(level, origin, 260);
        if (reachable == null || reachable.isEmpty()) return null;
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        int rSq = radius * radius;
        for (BlockPos cand : reachable) {
            if (cand.equals(origin)) continue;
            int dx = cand.getX() - origin.getX();
            int dz = cand.getZ() - origin.getZ();
            if (dx * dx + dz * dz > rSq) continue;
            if (avoidPos != null && cand.distManhattan(avoidPos) <= 1) continue;
            if (!HumanNavigator.isWalkableSpot(level, cand) || HumanNavigator.isAdjacentToLava(level, cand)) continue;
            int openNeighbors = 0;
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (ox == 0 && oz == 0) continue;
                    if (HumanNavigator.isWalkableSpot(level, cand.offset(ox, 0, oz))) {
                        openNeighbors++;
                    }
                }
            }
            if (openNeighbors < 3) continue;
            double dist = Math.sqrt(origin.distSqr(cand));
            double score = Math.abs(dist - 3.5) * 1.1 - openNeighbors * 2.2;
            if (score < bestScore) {
                bestScore = score;
                best = cand.immutable();
            }
        }
        return best;
    }

    private static int countSafeWalkExits(ClientLevel level, BlockPos feet, BlockPos blockedPos) {
        int exits = 0;
        double curSurfaceY = HumanNavigator.getSurfaceY(level, feet);
        boolean curInWater = HumanNavigator.isWaterFluid(level, feet);
        int[][] cardinals = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : cardinals) {
            int dx = d[0], dz = d[1];
            BlockPos flat = feet.offset(dx, 0, dz);
            boolean flatPass = !flat.equals(blockedPos) && HumanNavigator.isTraversableBlock(level, flat);
            boolean flatHeadPass = !flat.above().equals(blockedPos) && HumanNavigator.isTraversableBlock(level, flat.above());
            if (flatPass && flatHeadPass && HumanNavigator.isSurfaceOrDrySpot(level, flat)
                    && (curInWater || HumanNavigator.isWaterFluid(level, flat)
                    || HumanNavigator.getSurfaceY(level, flat) - curSurfaceY <= 1.22)) {
                exits++;
                continue;
            }
            BlockPos up = feet.offset(dx, 1, dz);
            if (!feet.above(2).equals(blockedPos) && HumanNavigator.isTraversableBlock(level, feet.above(2))
                    && !up.equals(blockedPos) && !up.above().equals(blockedPos)
                    && HumanNavigator.isSurfaceOrDrySpot(level, up)
                    && (curInWater
                    ? (HumanNavigator.getSurfaceY(level, up) - feet.getY() <= 1.15)
                    : (HumanNavigator.getSurfaceY(level, up) - curSurfaceY <= 1.22))) {
                exits++;
                continue;
            }
            if (flatPass && flatHeadPass) {
                for (int drop = 1; drop <= 3; drop++) {
                    BlockPos down = feet.offset(dx, -drop, dz);
                    if (down.equals(blockedPos)) break;
                    if (HumanNavigator.isSurfaceOrDrySpot(level, down)
                            && (HumanNavigator.isWaterFluid(level, down)
                            || curSurfaceY - HumanNavigator.getSurfaceY(level, down) <= 3.0)) {
                        exits++;
                        break;
                    }
                    if (!HumanNavigator.isTraversableBlock(level, down)) break;
                }
            }
        }
        return exits;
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
