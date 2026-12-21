package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.config.SleekSessionStore;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.human.core.QuarryPlannerMath;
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
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Clean, recording-calibrated inward perimeter-spiral excavator.
 *
 * <p>Models natural continuous human excavation:
 * <ul>
 *   <li>Unbroken shrinking-box inward perimeter spiral (each leg starts 1 block past the previous corner)</li>
 *   <li>Continuous {@code W + LMB} straight-lane mining with steady dead-still mouse stretches (~55% still ticks)</li>
 *   <li>Fluid 90 deg bell-curve corner turns (5-13 ticks, asymmetric peaks, natural overshoot/settle) while holding W+LMB</li>
 *   <li>Diagonal floor walk to a varied corner + straight-down (82-89 deg) corner drop-down with mid-fall pitch recovery</li>
 *   <li>Terrain &amp; hazard handling: lava plugging, water blocking/surfacing, cave-air crossing, hole bridging,
 *       deep-drop safety, and falling gravel/sand handling</li>
 *   <li>Unbreakable / server-rejected block recovery: detects failed or snapped-back breaks, immediately moves on to
 *       the next block(s), and loops back later to retry before marking truly unbreakable blocks</li>
 * </ul>
 */
public final class AutoDigController {
    private static final Random RNG = new Random();

    private static final GizmoStyle STYLE_QUARRY_BOUNDS = GizmoStyle.stroke(0xCCF59E0B, 2.0f);
    private static final GizmoStyle STYLE_QUARRY_CORNER = GizmoStyle.strokeAndFill(0xFFF59E0B, 2.0f, 0x33F59E0B);
    private static final GizmoStyle STYLE_ACTIVE_TARGET = GizmoStyle.strokeAndFill(0xFF34D399, 2.2f, 0x3834D399);
    private static final GizmoStyle STYLE_NEXT_LANE = GizmoStyle.stroke(0x9938BDF8, 1.5f);

    private enum State {
        IDLE,
        PLAN_LAYER,
        WALK_TO_CORNER,
        WALK_TO_POINT,
        CORNER_TURN,
        STRAIGHT_LANE,
        DROP_LAYER,
        HAZARD_PATCH,
        RETRY_DEFERRED
    }

    private record LaneLeg(int startX, int startZ, int endX, int endZ, int dirX, int dirZ, int floorY, int topY) {
        int length() {
            return Math.abs(endX - startX) + Math.abs(endZ - startZ);
        }

        float cardinalYaw() {
            if (dirX > 0) return -90.0f;
            if (dirX < 0) return 90.0f;
            if (dirZ > 0) return 0.0f;
            return 180.0f;
        }
    }

    private enum PatchKind {
        LAVA,
        WATER,
        HOLE
    }

    // ---------------- Session & Bounds State ----------------
    private static volatile boolean running = false;
    private static boolean chainToBuild = false;
    private static boolean diggingStandaloneQuarry = false;
    private static String statusText = "IDLE";

    private static BlockPos quarryPos1 = null;
    private static BlockPos quarryPos2 = null;
    private static ResourceKey<Level> quarryDimension = null;

    // Lightweight block stats cache
    private static volatile boolean statsDirty = true;
    private static int cachedTotalDigBlocks = 0;
    private static int cachedRemainingDigBlocks = 0;
    private static long lastStatsScanTick = -100L;

    // ---------------- Spiral State Machine ----------------
    private static State state = State.IDLE;
    private static final Deque<LaneLeg> laneQueue = new ArrayDeque<>();
    private static LaneLeg activeLeg = null;
    private static int activeFloorY = Integer.MIN_VALUE;
    private static int activeTopY = Integer.MIN_VALUE;
    private static boolean spiralClockwise = true;
    private static int layersCompleted = 0;
    private static int legsCompleted = 0;
    private static BlockPos activeTargetPos = null;
    private static BlockPos walkingForTarget = null;
    private static final List<BlockPos> thoughtPathTargets = new ArrayList<>(4);

    // Direct diagonal corner walk state (between layers)
    private static BlockPos cornerWalkGoal = null;
    private static boolean cornerWalkShouldDrop = false;
    private static int cornerWalkDropFloorY = Integer.MIN_VALUE;
    private static int cornerWalkTicks = 0;
    private static int cornerWalkStuckTicks = 0;
    private static Vec3 cornerWalkLastPos = null;

    // Variable human-like motion parameters (re-sampled per leg / turn / drop)
    private static long localTick = 0L;
    private static int pauseTicks = 0;
    private static int strafeNudgeTicks = 0;
    private static int strafeNudgeDir = 0; // -1 left (A), +1 right (D)
    private static int blocksBrokenInRun = 0;
    private static int nextPauseAtBlocks = 55;
    private static int nextDriftChangeTick = 0;
    private static float legBasePitch = 32.0f;
    private static float currentTargetPitch = 32.0f;
    private static double laneCrossBias = 0.0;
    private static double legCornerLead = 0.80;
    private static float yawDriftDeg = 0.0f;
    private static float pitchDriftDeg = 0.0f;
    private static int tickStillCooldown = 0;
    private static int legZeroWorkTicks = 0;
    private static boolean holdingLmb = false;
    private static int toolSwapWaitTicks = 0;
    private static int pendingToolSlot = -1;
    private static int wrongToolHoldTicks = 0;
    private static int sneakHoldTicks = 0;
    private static boolean wasPausedLastTick = false;

    // Variable bell-curve corner turn state
    private static float turnStartYaw = 0f;
    private static float turnStartPitch = 0f;
    private static float turnGoalYaw = 0f;
    private static float turnGoalPitch = 0f;
    private static float turnDeltaYaw = 0f;
    private static float turnDeltaPitch = 0f;
    private static float turnOvershootDeg = 0f;
    private static int turnDurationTicks = 7;
    private static int turnSettleTicks = 0;
    private static int turnElapsedTicks = 0;
    private static double turnSkewExp = 0.88;
    private static State turnNextState = State.STRAIGHT_LANE;
    private static boolean turnHoldLmb = true;
    private static boolean turnHoldW = true;
    private static int turnStrafeHint = 0; // occasional brief A/D tap like recorded k=3

    // Drop-down state
    private static int dropTargetFloorY = Integer.MIN_VALUE;
    private static int dropTicks = 0;
    private static float dropLookPitch = 85.0f;
    private static boolean dropLiftStarted = false;
    private static int dropCornerX = 0;
    private static int dropCornerZ = 0;
    private static boolean dropLiftMidAir = true;

    // Hazard patching state (lava / water / cave floor gaps)
    private static PatchKind activePatchKind = null;
    private static BlockPos patchHazardPos = null;
    private static BlockPos patchAnchorPos = null;
    private static Direction patchAnchorFace = null;
    private static Item patchItem = null;
    private static int patchTicks = 0;
    private static int patchCooldownTicks = 0;
    private static int waterSurfaceTicks = 0;
    private static int caveAirTicks = 0;

    // Unbreakable / failed-break detection + move-on-and-retry-later state
    private static BlockPos miningBlockPos = null;
    private static int miningTicksOnBlock = 0;
    private static long miningStartedMs = 0L;
    private static final Map<BlockPos, Long> recentlyBrokenByBot = new HashMap<>();
    private static final ConcurrentHashMap<BlockPos, Long> serverRestoredBlocksMs = new ConcurrentHashMap<>();
    private static final LinkedHashSet<BlockPos> deferredRetryQueue = new LinkedHashSet<>();
    private static final Map<BlockPos, Integer> failedBreakAttempts = new HashMap<>();
    private static final Map<BlockPos, Integer> deferredAtBlockCount = new HashMap<>();
    private static final Set<BlockPos> permanentlyUnbreakable = new HashSet<>();
    private static BlockPos retryTargetPos = null;
    private static int retryTicks = 0;
    private static int retryVerifyBrokenTicks = 0;
    private static int retryGoBackAfterBlocks = 2;

    // Skip & stall recovery
    private static final Map<BlockPos, Long> skippedUntilTick = new HashMap<>();
    private static Vec3 lastProgressPos = null;
    private static int lastRemainingSnapshot = -1;
    private static long lastProgressTick = 0L;
    private static int stallStrikes = 0;
    private static long nextNearbyPlayerCheckTick = 0L;
    private static long nextLogisticsCheckTick = 0L;
    private static Vec3 lastObservedPlayerPos = null;
    private static int lastObservedPlayerId = -1;
    private static long lastObservedTimeMs = 0L;
    private static long layerSkipCount = 0L;

    private AutoDigController() {}

    // ---------------- Public API (preserved for UI / BlueprintManager / SessionStore) ----------------

    public static boolean isRunning() {
        return running && !SleekClient.isPaused();
    }

    public static boolean isSessionActive() {
        return running;
    }

    public static boolean isStandaloneQuarryActive() {
        return running && diggingStandaloneQuarry;
    }

    public static boolean hasQuarryBounds() {
        return quarryPos1 != null && quarryPos2 != null;
    }

    public static boolean hasQuarryInCurrentDimension(ClientLevel level) {
        if (!hasQuarryBounds() || level == null) return false;
        return quarryDimension == null || quarryDimension.equals(level.dimension());
    }

    public static BlockPos getQuarryPos1() {
        return quarryPos1;
    }

    public static BlockPos getQuarryPos2() {
        return quarryPos2;
    }

    public static ResourceKey<Level> getQuarryDimension() {
        return quarryDimension;
    }

    public static QuarryPlannerMath.QuarryBounds getQuarryBoundsObj() {
        if (!hasQuarryBounds()) return null;
        return QuarryPlannerMath.QuarryBounds.of(
                quarryPos1.getX(), quarryPos1.getY(), quarryPos1.getZ(),
                quarryPos2.getX(), quarryPos2.getY(), quarryPos2.getZ());
    }

    public static void restoreSavedQuarryBounds(BlockPos p1, BlockPos p2, ResourceKey<Level> dim) {
        if (p1 == null || p2 == null) {
            quarryPos1 = null;
            quarryPos2 = null;
            quarryDimension = null;
        } else {
            quarryPos1 = p1.immutable();
            quarryPos2 = p2.immutable();
            quarryDimension = dim;
        }
        invalidateSectionCache();
    }

    public static void setQuarryPos1(BlockPos pos, ResourceKey<Level> dim) {
        if (pos == null) return;
        if (quarryDimension != null && dim != null && !quarryDimension.equals(dim)) {
            quarryPos2 = null;
        }
        quarryPos1 = pos.immutable();
        quarryDimension = dim;
        invalidateSectionCache();
        SleekSessionStore.saveCurrentWorld();
    }

    public static void setQuarryPos2(BlockPos pos, ResourceKey<Level> dim) {
        if (pos == null) return;
        if (quarryDimension != null && dim != null && !quarryDimension.equals(dim)) {
            quarryPos1 = null;
        }
        quarryPos2 = pos.immutable();
        quarryDimension = dim;
        invalidateSectionCache();
        SleekSessionStore.saveCurrentWorld();
    }

    public static void setQuarryPresetAroundPlayer(LocalPlayer player, ClientLevel level, int widthXZ, int depthDown) {
        if (player == null || level == null) return;
        QuarryPlannerMath.QuarryBounds qb = QuarryPlannerMath.QuarryBounds.aroundPlayer(
                player.getBlockX(), player.getBlockY(), player.getBlockZ(),
                widthXZ, depthDown, level.getMinY(), level.getMaxY() - 1);
        quarryPos1 = new BlockPos(qb.minX(), qb.minY(), qb.minZ());
        quarryPos2 = new BlockPos(qb.maxX(), qb.maxY(), qb.maxZ());
        quarryDimension = level.dimension();
        invalidateSectionCache();
        SleekSessionStore.saveCurrentWorld();
    }

    public static void clearQuarryBounds() {
        quarryPos1 = null;
        quarryPos2 = null;
        quarryDimension = null;
        if (running && diggingStandaloneQuarry) {
            stop();
        }
        invalidateSectionCache();
        SleekSessionStore.saveCurrentWorld();
    }

    public static boolean hasDigRegion(ClientLevel level) {
        return BlueprintManager.hasPlacement() || hasQuarryInCurrentDimension(level);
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
        if (patchHazardPos != null) return patchHazardPos;
        if (retryTargetPos != null) return retryTargetPos;
        return activeTargetPos;
    }

    public static BlockPos getWalkingForTargetPos() {
        return walkingForTarget;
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

    public static void invalidateSectionCache() {
        statsDirty = true;
    }

    public static void notifyServerBlockUpdate(BlockPos pos, boolean solidOrNonAir) {
        // Called from Netty IO thread — keep strictly lock-free and thread-safe
        statsDirty = true;
        if (running && solidOrNonAir && pos != null) {
            serverRestoredBlocksMs.put(pos.immutable(), System.currentTimeMillis());
        }
    }

    public static boolean hasBlocksToDig(ClientLevel level) {
        int[] b = getDigBounds();
        if (level == null || b == null) return false;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int y = b[4]; y >= b[1]; y--) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    mp.set(x, y, z);
                    if (!level.isLoaded(mp)) continue;
                    if (needsExcavation(level, mp, level.getBlockState(mp))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static void startQuarry() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !hasQuarryInCurrentDimension(mc.level)) return;
        startInternal(true, false);
    }

    public static void start(boolean buildAfterwards) {
        Minecraft mc = Minecraft.getInstance();
        if (!BlueprintManager.hasPlacement()) {
            if (!buildAfterwards && mc.level != null && hasQuarryInCurrentDimension(mc.level)) {
                startQuarry();
            }
            return;
        }
        startInternal(false, buildAfterwards);
    }

    private static void startInternal(boolean standaloneQuarry, boolean buildAfterwards) {
        HumanPlacer.stop();
        HumanPlacer.clearLastPauseReason();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        running = true;
        diggingStandaloneQuarry = standaloneQuarry;
        chainToBuild = !standaloneQuarry && buildAfterwards;
        SleekClient.setPaused(false);
        ManualInputGuard.suppressMouseCheckMs(550L);
        HumanLookController.resetAll();
        HumanNavigator.stop(mc);
        ScaffoldController.reset(mc);
        WaterClutchController.stop(mc);
        EnderPearlEscapeController.stop(mc);
        XpBottleRepairController.reset(mc);

        laneQueue.clear();
        activeLeg = null;
        activeFloorY = Integer.MIN_VALUE;
        activeTopY = Integer.MIN_VALUE;
        activeTargetPos = null;
        walkingForTarget = null;
        thoughtPathTargets.clear();
        skippedUntilTick.clear();
        clearPatchState();
        clearCornerWalkState();
        clearMiningFailureTracking();

        spiralClockwise = RNG.nextBoolean();
        layersCompleted = 0;
        legsCompleted = 0;
        blocksBrokenInRun = 0;
        nextPauseAtBlocks = randomRange(42, 96);
        pauseTicks = randomRange(1, 4);
        strafeNudgeTicks = 0;
        strafeNudgeDir = 0;
        sneakHoldTicks = 0;
        pendingToolSlot = -1;
        toolSwapWaitTicks = 0;
        wrongToolHoldTicks = 0;
        holdingLmb = false;
        wasPausedLastTick = false;
        stallStrikes = 0;
        layerSkipCount = 0L;
        lastProgressPos = mc.player.position();
        lastProgressTick = localTick;
        lastObservedPlayerPos = mc.player.position();
        lastObservedPlayerId = mc.player.getId();
        lastObservedTimeMs = System.currentTimeMillis();
        state = State.PLAN_LAYER;
        statusText = standaloneQuarry ? "STARTING QUARRY" : "STARTING DIG";

        recomputeStats(mc.level, true);
        lastRemainingSnapshot = cachedRemainingDigBlocks;
        if (cachedRemainingDigBlocks <= 0) {
            stop();
            notifyOverlay(mc, "§a[Sleek] Area is already clear!");
            if (chainToBuild) {
                HumanPlacer.start();
            }
        }
    }

    public static void stop() {
        Minecraft mc = Minecraft.getInstance();
        running = false;
        chainToBuild = false;
        diggingStandaloneQuarry = false;
        state = State.IDLE;
        statusText = "IDLE";
        laneQueue.clear();
        activeLeg = null;
        activeTargetPos = null;
        walkingForTarget = null;
        thoughtPathTargets.clear();
        clearPatchState();
        clearCornerWalkState();
        clearMiningFailureTracking();
        pendingToolSlot = -1;
        toolSwapWaitTicks = 0;
        pauseTicks = 0;
        strafeNudgeTicks = 0;
        sneakHoldTicks = 0;
        holdingLmb = false;
        lastObservedPlayerPos = null;
        lastObservedTimeMs = 0L;
        if (mc != null) {
            releaseMoveKeys(mc);
            releaseLmb(mc);
            HumanNavigator.stop(mc);
            ScaffoldController.reset(mc);
            WaterClutchController.stop(mc);
            EnderPearlEscapeController.stop(mc);
            XpBottleRepairController.reset(mc);
            HumanLookController.clear();
        }
    }

    public static void emitQuarryGizmos(ClientLevel level) {
        if (level == null || !hasQuarryInCurrentDimension(level)) return;
        QuarryPlannerMath.QuarryBounds qb = getQuarryBoundsObj();
        if (qb == null) return;

        AABB box = new AABB(qb.minX(), qb.minY(), qb.minZ(), qb.maxX() + 1, qb.maxY() + 1, qb.maxZ() + 1);
        Gizmos.cuboid(box, STYLE_QUARRY_BOUNDS);
        if (quarryPos1 != null) Gizmos.cuboid(quarryPos1, 0.03f, STYLE_QUARRY_CORNER);
        if (quarryPos2 != null) Gizmos.cuboid(quarryPos2, 0.03f, STYLE_QUARRY_CORNER);

        if (running && activeTargetPos != null) {
            Gizmos.cuboid(activeTargetPos, 0.02f, STYLE_ACTIVE_TARGET);
        }
        if (running && activeLeg != null) {
            Vec3 a = new Vec3(activeLeg.startX() + 0.5, activeLeg.floorY() + 0.15, activeLeg.startZ() + 0.5);
            Vec3 b = new Vec3(activeLeg.endX() + 0.5, activeLeg.floorY() + 0.15, activeLeg.endZ() + 0.5);
            Gizmos.line(a, b, 0xCC38BDF8, 2.0f);
        }
        for (int i = 0; i < thoughtPathTargets.size(); i++) {
            Gizmos.cuboid(thoughtPathTargets.get(i), 0.01f, STYLE_NEXT_LANE);
        }
    }

    // ---------------- Main Tick Loop ----------------

    public static void tick(Minecraft mc) {
        if (!running) return;
        boolean regionValid = mc != null && mc.player != null && mc.level != null
                && (diggingStandaloneQuarry ? hasQuarryInCurrentDimension(mc.level) : BlueprintManager.hasPlacement());
        if (!regionValid) {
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

        if (!player.isAlive() || player.getHealth() <= 0.0f) {
            stop();
            return;
        }

        // Global pause
        if (SleekClient.isPaused()) {
            if (!wasPausedLastTick) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                HumanNavigator.stop(mc);
                HumanLookController.clear();
                wasPausedLastTick = true;
            }
            lastObservedPlayerPos = null;
            return;
        }
        if (wasPausedLastTick) {
            wasPausedLastTick = false;
            ManualInputGuard.suppressMouseCheckMs(350L);
            statsDirty = true;
            pauseTicks = randomRange(2, 6);
            lastProgressTick = localTick;
        }

        // Keep Sleek dashboard responsive while open
        if (mc.gui.screen() instanceof SleekDashboardScreen) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            lastObservedPlayerPos = player.position();
            lastObservedPlayerId = player.getId();
            lastObservedTimeMs = System.currentTimeMillis();
            return;
        }

        // Pause immediately on manual input
        if (cfg.pauseOnManualInput && mc.gui.screen() == null) {
            String manualReason = ManualInputGuard.detectManualTakeover(mc);
            if (manualReason != null) {
                pauseWithNotice(mc, "§e[Sleek] Digger paused (" + manualReason + ")");
                return;
            }
        }

        // Unexpected screen open
        if (mc.gui.screen() != null) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            return;
        }

        // Water clutch (fall safety)
        if (WaterClutchController.isBusy() || WaterClutchController.checkEmergencyFall(mc)) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            statusText = WaterClutchController.getStatusText();
            WaterClutchController.tick(mc);
            return;
        }

        // Teleport / prompt / nearby-player safety guards
        if (checkSafetyGuards(mc, player, cfg)) {
            return;
        }

        // Active delegated controllers (repair / supply / scaffold / pearl)
        if (tickDelegatedControllers(mc, player, level, cfg)) {
            return;
        }

        // Check for server-rejected / snapped-back blocks every tick
        if (checkMiningFailureAndSnapback(mc, player, level)) {
            return;
        }

        // Periodic stats refresh (throttled so large areas stay lag-free)
        if (statsDirty && (localTick - lastStatsScanTick) >= 12L) {
            recomputeStats(level, false);
            if (cachedRemainingDigBlocks < lastRemainingSnapshot) {
                int gained = lastRemainingSnapshot - cachedRemainingDigBlocks;
                blocksBrokenInRun += gained;
                lastRemainingSnapshot = cachedRemainingDigBlocks;
                lastProgressTick = localTick;
                lastProgressPos = player.position();
                stallStrikes = 0;
                SurvivalSupplyManager.notifyDigProgressForLogistics();
                BlueprintManager.markStatsDirty();
            }
            if (cachedRemainingDigBlocks <= 0 && deferredRetryQueue.isEmpty()) {
                finishDigging(mc);
                return;
            }
        }

        // Keep breathing if submerged in cave water
        if (player.isUnderWater() && player.getAirSupply() < 110) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            mc.options.keyJump.setDown(true);
            waterSurfaceTicks++;
            statusText = "SURFACING";
            return;
        } else if (waterSurfaceTicks > 0) {
            waterSurfaceTicks = 0;
            mc.options.keyJump.setDown(false);
        }

        // Periodic auto-eat & bag-full chest dump
        if (!player.hasInfiniteMaterials() && localTick >= nextLogisticsCheckTick) {
            nextLogisticsCheckTick = localTick + randomRange(18, 36);
            if (cfg.autoEat && SurvivalSupplyManager.tryStartAutoEat(mc, true)) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                statusText = "EATING";
                return;
            }
            int freeSlots = SurvivalSupplyManager.getFreeBagSlots(player.getInventory());
            boolean preserveBp = chainToBuild || BlueprintManager.hasPlacement();
            if (cfg.autoDumpDigInventory && freeSlots <= 2
                    && SurvivalSupplyManager.getTaggedCount() > 0
                    && SurvivalSupplyManager.hasDumpableDigItems(player, preserveBp)
                    && SurvivalSupplyManager.tryStartDigLogistics(mc, true, true, false, preserveBp)) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                statusText = SurvivalSupplyManager.getStatusText();
                return;
            }
        }

        // Tool durability guard
        if (!player.hasInfiniteMaterials()) {
            Inventory inv = player.getInventory();
            ItemStack held = inv.getItem(inv.getSelectedSlot());
            if (XpBottleRepairController.isToolCriticallyLow(held)) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                if (!XpBottleRepairController.tryStartRepairIfNeeded(mc, player, inv.getSelectedSlot())) {
                    if (SurvivalSupplyManager.getTaggedCount() > 0
                            && SurvivalSupplyManager.tryStartDigLogistics(mc, false, true, false,
                                    chainToBuild || BlueprintManager.hasPlacement())) {
                        statusText = SurvivalSupplyManager.getStatusText();
                        return;
                    }
                    pauseWithNotice(mc, "§e[Sleek] Digger paused — tool durability low!");
                } else {
                    statusText = "REPAIRING TOOL";
                }
                return;
            }
        }

        // Handle short natural human breaths / pauses
        if (pauseTicks > 0) {
            pauseTicks--;
            if (sneakHoldTicks > 0) {
                sneakHoldTicks--;
                mc.options.keyShift.setDown(true);
            } else {
                mc.options.keyShift.setDown(false);
            }
            return;
        }
        if (sneakHoldTicks > 0) {
            sneakHoldTicks--;
        }

        // Finish any pending hotbar scroll swap smoothly
        if (pendingToolSlot >= 0) {
            if (HumanHotbarController.stepTowardSlot(player, pendingToolSlot, false)) {
                pendingToolSlot = -1;
                toolSwapWaitTicks = randomRange(0, 2);
            } else {
                return;
            }
        }
        if (toolSwapWaitTicks > 0) {
            toolSwapWaitTicks--;
            return;
        }

        // If player is in lava right now, immediately try to jump/back out and pause
        if (player.isInLava()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            mc.options.keyDown.setDown(true);
            mc.options.keyJump.setDown(true);
            pauseWithNotice(mc, "§c[Sleek] Digger paused — player in lava!");
            return;
        }

        // Prune expired skipped positions & stale server-restored markers
        if ((localTick & 31L) == 0L) {
            if (!skippedUntilTick.isEmpty()) {
                skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
            }
            long nowMs = System.currentTimeMillis();
            serverRestoredBlocksMs.entrySet().removeIf(e -> (nowMs - e.getValue()) > 5000L);
            recentlyBrokenByBot.entrySet().removeIf(e -> (localTick - e.getValue()) > 35L);
        }

        // If we previously deferred an unbreakable/failed block and have moved on to break other blocks,
        // go back and retry it cleanly!
        if ((state == State.STRAIGHT_LANE || state == State.PLAN_LAYER)
                && !deferredRetryQueue.isEmpty()
                && tryStartDeferredRetry(mc, player, level, false)) {
            return;
        }

        // Anti-stall guard (progress tracked by position OR remaining blocks)
        if (state != State.HAZARD_PATCH && state != State.WALK_TO_POINT
                && state != State.WALK_TO_CORNER && state != State.RETRY_DEFERRED
                && localTick - lastProgressTick >= 85L) {
            if (lastProgressPos != null && player.position().distanceToSqr(lastProgressPos) < 0.14) {
                handleStall(mc, player, level);
                return;
            }
            lastProgressPos = player.position();
            lastProgressTick = localTick;
        }

        if (patchCooldownTicks > 0) {
            patchCooldownTicks--;
        }

        switch (state) {
            case PLAN_LAYER -> tickPlanLayer(mc, player, level, cfg);
            case WALK_TO_CORNER -> tickWalkToCorner(mc, player, level);
            case WALK_TO_POINT -> tickWalkToPoint(mc, player, level);
            case CORNER_TURN -> tickCornerTurn(mc, player, level);
            case STRAIGHT_LANE -> tickStraightLane(mc, player, level, cfg);
            case DROP_LAYER -> tickDropLayer(mc, player, level, cfg);
            case HAZARD_PATCH -> tickHazardPatch(mc, player, level);
            case RETRY_DEFERRED -> tickRetryDeferred(mc, player, level);
            default -> state = State.PLAN_LAYER;
        }
    }

    // ---------------- State: PLAN_LAYER ----------------

    private static void tickPlanLayer(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        int[] b = getDigBounds();
        if (b == null) {
            stop();
            return;
        }

        // Drain next non-empty leg if current layer still has queued legs
        while (!laneQueue.isEmpty()) {
            LaneLeg next = laneQueue.pollFirst();
            if (legHasRemainingBlocks(level, b, next)) {
                beginLeg(mc, player, level, next, false);
                return;
            }
        }

        // If any deferred failed-break blocks are waiting on the current band, retry them before dropping!
        if (!deferredRetryQueue.isEmpty() && tryStartDeferredRetry(mc, player, level, true)) {
            return;
        }

        // Check if current band still has any isolated remaining blocks (e.g. cave pockets / behind obstacles)
        if (activeFloorY != Integer.MIN_VALUE && activeTopY != Integer.MIN_VALUE) {
            BlockPos straggler = findNearestRemainingBlock(level, b, player.position(), true);
            if (straggler != null) {
                // Build a short 1-block cleanup leg or walk straight to it
                if (player.position().distanceToSqr(straggler.getX() + 0.5, player.getY(), straggler.getZ() + 0.5) <= 3.2 * 3.2) {
                    beginRetryOrCleanupBlock(mc, player, level, straggler, false);
                } else {
                    navigateToBlock(mc, player, level, straggler);
                }
                return;
            }
        }

        // Locate highest remaining Y inside bounds
        int topY = findHighestRemainingY(level, b);
        if (topY == Integer.MIN_VALUE) {
            if (!deferredRetryQueue.isEmpty() && tryStartDeferredRetry(mc, player, level, true)) {
                return;
            }
            recomputeStats(level, false);
            if (cachedRemainingDigBlocks <= 0) {
                finishDigging(mc);
            } else {
                if (layerSkipCount++ < 3) {
                    skippedUntilTick.clear();
                    pauseTicks = randomRange(4, 9);
                } else {
                    pauseWithNotice(mc, "§e[Sleek] Digger paused — remaining blocks unreachable");
                }
            }
            return;
        }

        // 2-high layer band (matching real recording: feetY + headY cleared together),
        // or 1-high if only 1 Y remains at the bottom (or rare natural variation like user's Y=107!)
        int bandFloorY = Math.max(b[1], topY - 1);
        int bandTopY = topY;
        int feetY = player.getBlockY();

        // If player is ALREADY standing at topY (1-high layer like user's Y=107 when stepping down 1 block)
        if (feetY == topY && topY > b[1] && hasSolidFloorUnderBand(level, b, topY)) {
            // Keep 2-high unless we are specifically standing right at topY with solid ground beneath
            if (layersCompleted > 0 && RNG.nextDouble() < 0.22) {
                bandFloorY = topY;
            }
        }

        // If player is ABOVE this band, walk diagonally to a safe corner and drop down cleanly!
        if (feetY > bandFloorY) {
            BlockPos dropCorner = pickDropCorner(level, player, b, feetY, bandFloorY);
            if (dropCorner != null) {
                double horizDist = Math.hypot(
                        player.getX() - (dropCorner.getX() + 0.5),
                        player.getZ() - (dropCorner.getZ() + 0.5));
                if (horizDist <= 0.55 && canSafelyDropAt(level, dropCorner.getX(), feetY, dropCorner.getZ(), bandFloorY)) {
                    activeFloorY = bandFloorY;
                    activeTopY = bandTopY;
                    beginDropLayer(mc, player, dropCorner.getX(), dropCorner.getZ(), bandFloorY);
                    return;
                }
                // Walk straight diagonally across the flat cleared floor to the drop corner (just like recording t=2012..2038!)
                activeFloorY = bandFloorY;
                activeTopY = bandTopY;
                startWalkToCorner(mc, player, level, dropCorner, true, bandFloorY);
                return;
            }
            // Fallback: drop right where we stand if safe
            if (canSafelyDropAt(level, player.getBlockX(), feetY, player.getBlockZ(), bandFloorY)) {
                activeFloorY = bandFloorY;
                activeTopY = bandTopY;
                beginDropLayer(mc, player, player.getBlockX(), player.getBlockZ(), bandFloorY);
                return;
            }
            bandFloorY = Math.max(b[1], Math.min(bandFloorY, feetY - 1));
        }

        // Occasionally flip CW/CCW across layers so movement isn't robotic
        if (layersCompleted > 0 && RNG.nextDouble() < 0.35) {
            spiralClockwise = !spiralClockwise;
        }
        activeFloorY = bandFloorY;
        activeTopY = bandTopY;
        int startCorner = pickNearestCornerIndex(b, player.getX(), player.getZ());
        buildContinuousInwardSpiral(b, bandFloorY, bandTopY, startCorner, spiralClockwise, cfg.dig3x3Mode);
        layersCompleted++;
        updateThoughtPreview();

        if (laneQueue.isEmpty()) {
            BlockPos fallback = findNearestRemainingBlock(level, b, player.position(), false);
            if (fallback != null) {
                navigateToBlock(mc, player, level, fallback);
            } else {
                pauseWithNotice(mc, "§e[Sleek] Digger paused — no diggable lane found");
            }
            return;
        }

        while (!laneQueue.isEmpty()) {
            LaneLeg first = laneQueue.pollFirst();
            if (legHasRemainingBlocks(level, b, first)) {
                beginLeg(mc, player, level, first, false);
                return;
            }
        }
        statusText = "PLANNING LAYER";
    }

    /**
     * Builds a TRUE unbroken shrinking-box inward perimeter spiral where each leg ends at the corner
     * and the next leg starts 1 block forward in the new direction — zero overlapping 4th legs,
     * zero gaps, zero A* jumps between rings!
     */
    private static void buildContinuousInwardSpiral(int[] b, int floorY, int topY,
                                                    int startCorner, boolean clockwise, boolean use3x3) {
        laneQueue.clear();
        int step = use3x3 ? 3 : 1;
        int x0 = b[0];
        int x1 = b[3];
        int z0 = b[2];
        int z1 = b[5];

        // For 3x3 area pickaxes, inset 1 block when region >= 3 wide so we don't mine outside bounds
        if (use3x3) {
            if (x1 - x0 >= 2) { x0++; x1--; }
            if (z1 - z0 >= 2) { z0++; z1--; }
        }

        // Corner indices: 0=NW(x0,z0), 1=NE(x1,z0), 2=SE(x1,z1), 3=SW(x0,z1)
        int corner = Math.floorMod(startCorner, 4);
        int guard = 0;
        while (x0 <= x1 && z0 <= z1 && guard++ < 256) {
            int sx, sz, ex, ez, dx, dz;
            if (clockwise) {
                switch (corner) {
                    case 0 -> { // NW -> NE (East along z0), then shrink z0
                        sx = x0; sz = z0; ex = x1; ez = z0; dx = 1; dz = 0;
                        z0 += step;
                    }
                    case 1 -> { // NE -> SE (South along x1), then shrink x1
                        sx = x1; sz = z0; ex = x1; ez = z1; dx = 0; dz = 1;
                        x1 -= step;
                    }
                    case 2 -> { // SE -> SW (West along z1), then shrink z1
                        sx = x1; sz = z1; ex = x0; ez = z1; dx = -1; dz = 0;
                        z1 -= step;
                    }
                    default -> { // SW -> NW (North along x0), then shrink x0
                        sx = x0; sz = z1; ex = x0; ez = z0; dx = 0; dz = -1;
                        x0 += step;
                    }
                }
                corner = (corner + 1) & 3;
            } else {
                switch (corner) {
                    case 0 -> { // NW -> SW (South along x0), then shrink x0
                        sx = x0; sz = z0; ex = x0; ez = z1; dx = 0; dz = 1;
                        x0 += step;
                    }
                    case 3 -> { // SW -> SE (East along z1), then shrink z1
                        sx = x0; sz = z1; ex = x1; ez = z1; dx = 1; dz = 0;
                        z1 -= step;
                    }
                    case 2 -> { // SE -> NE (North along x1), then shrink x1
                        sx = x1; sz = z1; ex = x1; ez = z0; dx = 0; dz = -1;
                        x1 -= step;
                    }
                    default -> { // NE -> NW (West along z0), then shrink z0
                        sx = x1; sz = z0; ex = x0; ez = z0; dx = -1; dz = 0;
                        z0 += step;
                    }
                }
                corner = Math.floorMod(corner - 1, 4);
            }
            laneQueue.addLast(new LaneLeg(sx, sz, ex, ez, dx, dz, floorY, topY));
        }
    }

    private static void beginLeg(Minecraft mc, LocalPlayer player, ClientLevel level,
                                 LaneLeg leg, boolean seamlessFromPrevCorner) {
        activeLeg = leg;
        legsCompleted++;
        legZeroWorkTicks = 0;
        caveAirTicks = 0;
        activeTargetPos = findNextBlockOnLeg(level, leg, player);
        updateThoughtPreview();

        // Re-sample natural human variation per leg (never mechanical or identical)
        legBasePitch = sampleHumanLanePitch(leg);
        currentTargetPitch = legBasePitch;
        laneCrossBias = (RNG.nextDouble() - 0.5) * 0.24; // subtle ±0.12 block drift off centerline
        legCornerLead = 0.58 + RNG.nextDouble() * 0.42;  // natural variation in when we lean into corners
        yawDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.6);
        pitchDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.4);
        nextDriftChangeTick = (int) (localTick + randomRange(16, 48));

        // Only walk to lane start when NOT seamlessly flowing from the previous spiral corner
        if (!seamlessFromPrevCorner) {
            double crossErr = Math.abs(signedCrossTrackError(player.getX(), player.getZ(), leg));
            double along = alongProgress(player.getX(), player.getZ(), leg);
            boolean alignedOnLane = crossErr <= 1.35 && along >= -1.8 && along <= leg.length() + 1.0;
            if (!alignedOnLane) {
                BlockPos approach = new BlockPos(leg.startX(), leg.floorY(), leg.startZ());
                startWalkToCorner(mc, player, level, approach, false, leg.floorY());
                return;
            }
        }

        // Smooth variable ~7-tick bell-curve turn toward this leg's cardinal direction —
        // KEEP HOLDING W + LMB RIGHT THROUGH THE CORNER just like the recording!
        float targetYaw = leg.cardinalYaw() + yawDriftDeg;
        float yawDiff = Math.abs(Mth.wrapDegrees(targetYaw - player.getYRot()));
        if (yawDiff > 9.0f) {
            boolean keepDigging = seamlessFromPrevCorner || holdingLmb;
            boolean keepW = isSafeStepAhead(level, player, leg.dirX(), leg.dirZ());
            startCornerTurn(player, targetYaw, currentTargetPitch, State.STRAIGHT_LANE, keepDigging, keepW);
        } else {
            state = State.STRAIGHT_LANE;
            statusText = "MINING LANE";
        }
    }

    // ---------------- State: WALK_TO_CORNER (smooth diagonal floor walk between layers!) ----------------

    private static void startWalkToCorner(Minecraft mc, LocalPlayer player, ClientLevel level,
                                          BlockPos goal, boolean dropOnArrive, int dropFloor) {
        releaseLmb(mc);
        cornerWalkGoal = goal.immutable();
        cornerWalkShouldDrop = dropOnArrive;
        cornerWalkDropFloorY = dropFloor;
        cornerWalkTicks = 0;
        cornerWalkStuckTicks = 0;
        cornerWalkLastPos = player.position();
        walkingForTarget = cornerWalkGoal;
        state = State.WALK_TO_CORNER;
        statusText = dropOnArrive ? "TO DROP CORNER" : "TO LANE START";

        // Smooth quick turn toward corner before walking straight across the cleared floor
        double dx = (goal.getX() + 0.5) - player.getX();
        double dz = (goal.getZ() + 0.5) - player.getZ();
        float yawToGoal = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float walkPitch = (float) (24.0 + RNG.nextDouble() * 10.0);
        if (Math.abs(Mth.wrapDegrees(yawToGoal - player.getYRot())) > 16.0f) {
            startCornerTurn(player, yawToGoal, walkPitch, State.WALK_TO_CORNER, false, false);
        }
    }

    private static void tickWalkToCorner(Minecraft mc, LocalPlayer player, ClientLevel level) {
        releaseLmb(mc);
        if (cornerWalkGoal == null) {
            state = State.PLAN_LAYER;
            return;
        }
        cornerWalkTicks++;

        double gx = cornerWalkGoal.getX() + 0.5;
        double gz = cornerWalkGoal.getZ() + 0.5;
        double dx = gx - player.getX();
        double dz = gz - player.getZ();
        double dist = Math.hypot(dx, dz);

        // Arrived at corner!
        if (dist <= 0.45) {
            releaseMoveKeys(mc);
            BlockPos reached = cornerWalkGoal;
            boolean doDrop = cornerWalkShouldDrop;
            int dropY = cornerWalkDropFloorY;
            clearCornerWalkState();
            if (doDrop && player.getBlockY() > dropY) {
                if (canSafelyDropAt(level, reached.getX(), player.getBlockY(), reached.getZ(), dropY)) {
                    beginDropLayer(mc, player, reached.getX(), reached.getZ(), dropY);
                } else {
                    state = State.PLAN_LAYER;
                }
            } else if (activeLeg != null) {
                float targetYaw = activeLeg.cardinalYaw() + yawDriftDeg;
                if (Math.abs(Mth.wrapDegrees(targetYaw - player.getYRot())) > 10.0f) {
                    startCornerTurn(player, targetYaw, legBasePitch, State.STRAIGHT_LANE, false, false);
                } else {
                    state = State.STRAIGHT_LANE;
                }
            } else {
                state = State.PLAN_LAYER;
            }
            return;
        }

        // Check if path ahead is blocked by a solid wall, hole, lava, or water -> fallback to A* navigator!
        double ndx = dx / dist;
        double ndz = dz / dist;
        boolean straightBlocked = isDirectWalkBlocked(level, player, ndx, ndz)
                || cornerWalkTicks > 95
                || cornerWalkStuckTicks > 12;

        if (straightBlocked) {
            BlockPos fallbackGoal = cornerWalkGoal;
            boolean doDrop = cornerWalkShouldDrop;
            int dropY = cornerWalkDropFloorY;
            releaseMoveKeys(mc);
            clearCornerWalkState();
            if (HumanNavigator.navigateTo(level, player, fallbackGoal)) {
                walkingForTarget = fallbackGoal;
                cornerWalkShouldDrop = doDrop;
                cornerWalkDropFloorY = dropY;
                cornerWalkGoal = fallbackGoal;
                state = State.WALK_TO_POINT;
                statusText = "NAVIGATING";
            } else {
                state = State.PLAN_LAYER;
            }
            return;
        }

        // Track stuckness
        if (cornerWalkLastPos != null && player.position().distanceToSqr(cornerWalkLastPos) < 0.0025) {
            cornerWalkStuckTicks++;
        } else {
            cornerWalkStuckTicks = 0;
        }
        cornerWalkLastPos = player.position();

        // Smooth human gaze toward corner (and start pitching down smoothly over the last 2.2 blocks if dropping,
        // just like the recording t=2030..2044!)
        float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float desiredPitch;
        if (cornerWalkShouldDrop && dist < 2.2) {
            double f = 1.0 - Mth.clamp((dist - 0.45) / 1.75, 0.0, 1.0);
            desiredPitch = (float) Mth.lerp(f, 28.0, 74.0);
        } else {
            desiredPitch = (float) (25.0 + pitchDriftDeg);
        }

        float dYaw = Mth.wrapDegrees(desiredYaw - player.getYRot());
        float dPitch = desiredPitch - player.getXRot();
        // Keep mouse dead-still during mid-walk straight stretches (matches t=2022..2027 dy=0, dp=0!)
        if (Math.abs(dYaw) > 3.0f || Math.abs(dPitch) > 3.0f) {
            float nextYaw = player.getYRot() + Mth.clamp(dYaw * 0.35f, -9.0f, 9.0f);
            float nextPitch = Mth.clamp(player.getXRot() + Mth.clamp(dPitch * 0.32f, -6.0f, 6.0f), -89.0f, 89.0f);
            HumanLookController.applyQuantizedRotation(player, nextYaw, nextPitch, false);
        }

        mc.options.keyUp.setDown(true);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(dist < 0.85 && cornerWalkShouldDrop);
        mc.options.keyJump.setDown(player.isInWater() && player.isUnderWater());
    }

    private static boolean isDirectWalkBlocked(ClientLevel level, LocalPlayer player, double ndx, double ndz) {
        for (double probe : new double[]{0.55, 1.05}) {
            BlockPos p = BlockPos.containing(
                    player.getX() + ndx * probe,
                    player.getY() + 0.1,
                    player.getZ() + ndz * probe);
            if (!level.isLoaded(p)) return true;
            if (HumanNavigator.isUnsafeFluid(level, p) || HumanNavigator.isUnsafeFluid(level, p.below())) return true;
            if (!player.isInWater() && HumanNavigator.isWaterFluid(level, p)) return true;
            if (p.equals(player.blockPosition())) continue;
            // Blocked by wall at feet or head
            if (!HumanNavigator.isPassableBlock(level, p) || !HumanNavigator.isPassableBlock(level, p.above())) {
                return true;
            }
            // Blocked by a >= 2 block drop hole
            if (HumanNavigator.isPassableBlock(level, p.below()) && HumanNavigator.isPassableBlock(level, p.below(2))) {
                return true;
            }
        }
        return false;
    }

    private static void clearCornerWalkState() {
        cornerWalkGoal = null;
        cornerWalkShouldDrop = false;
        cornerWalkDropFloorY = Integer.MIN_VALUE;
        cornerWalkTicks = 0;
        cornerWalkStuckTicks = 0;
        cornerWalkLastPos = null;
    }

    // ---------------- State: CORNER_TURN (variable ~7-tick bell curve + overshoot, W+LMB held!) ----------------

    private static void startCornerTurn(LocalPlayer player, float goalYaw, float goalPitch,
                                        State nextState, boolean keepLmb, boolean keepW) {
        turnStartYaw = player.getYRot();
        turnStartPitch = player.getXRot();
        turnGoalYaw = goalYaw;
        turnGoalPitch = Mth.clamp(goalPitch, -89.0f, 89.0f);
        turnDeltaYaw = Mth.wrapDegrees(turnGoalYaw - turnStartYaw);
        turnDeltaPitch = turnGoalPitch - turnStartPitch;
        turnElapsedTicks = 0;
        turnNextState = nextState;
        turnHoldLmb = keepLmb;
        turnHoldW = keepW;

        float mag = Math.abs(turnDeltaYaw);
        // Skewed duration around user's real 48-turn median (7 ticks, range 5..13)
        int baseDur;
        double r = RNG.nextDouble();
        if (r < 0.18) baseDur = randomRange(5, 6);        // snappy flick
        else if (r < 0.78) baseDur = randomRange(6, 9);   // typical human 90° turn
        else baseDur = randomRange(9, 13);                // wider relaxed turn
        if (mag < 35.0f && Math.abs(turnDeltaPitch) < 30.0f) baseDur = Math.max(4, baseDur - 2);
        else if (mag > 125.0f) baseDur = Math.min(15, baseDur + 2);
        turnDurationTicks = baseDur;

        // Asymmetric peak timing (matches recorded peak between +1t and +6t)
        turnSkewExp = 0.66 + RNG.nextDouble() * 0.48;

        // Natural overshoot (~62% of turns >= 40°, like recorded 1268° -> 1359° -> 1349°)
        if (mag >= 40.0f && RNG.nextDouble() < 0.62) {
            float sign = Math.signum(turnDeltaYaw);
            float scale = Math.min(1.25f, mag / 90.0f);
            turnOvershootDeg = sign * (float) ((2.0 + RNG.nextDouble() * 7.5) * scale);
            turnSettleTicks = randomRange(2, 5);
        } else if (mag >= 40.0f && RNG.nextDouble() < 0.30) {
            float sign = Math.signum(turnDeltaYaw);
            turnOvershootDeg = -sign * (float) (1.5 + RNG.nextDouble() * 3.8);
            turnSettleTicks = randomRange(2, 4);
        } else {
            turnOvershootDeg = 0.0f;
            turnSettleTicks = 0;
        }

        // Occasional brief A/D corner-hugging tap (~22% of 90° corners, like recorded k=3!)
        if (keepW && mag >= 60.0f && RNG.nextDouble() < 0.22) {
            turnStrafeHint = turnDeltaYaw > 0 ? -1 : 1;
        } else {
            turnStrafeHint = 0;
        }

        state = State.CORNER_TURN;
        statusText = "TURNING";
    }

    private static void tickCornerTurn(Minecraft mc, LocalPlayer player, ClientLevel level) {
        turnElapsedTicks++;

        // Keep LMB held seamlessly across corners whenever crosshair is on a safe target inside our layer!
        // (Strictly NEVER digs below activeFloorY!)
        if (turnHoldLmb && isLiveCrosshairSafeToBreak(mc, player, level)) {
            pressLmb(mc);
        } else {
            releaseLmb(mc);
        }

        // Keep W held right through the corner (just like recording k=1 on every corner!) as long as footing is safe
        boolean safeForward = false;
        if (turnHoldW) {
            double rad = Math.toRadians(player.getYRot());
            double fx = -Math.sin(rad);
            double fz = Math.cos(rad);
            safeForward = isSafeVectorAhead(level, player, fx, fz);
            if (safeForward && activeLeg != null) {
                safeForward = isSafeStepAhead(level, player, activeLeg.dirX(), activeLeg.dirZ());
            }
        }
        if (safeForward) {
            mc.options.keyUp.setDown(true);
            mc.options.keyDown.setDown(false);
            mc.options.keySprint.setDown(false);
            boolean briefStrafe = turnStrafeHint != 0 && turnElapsedTicks >= 2 && turnElapsedTicks <= 4;
            mc.options.keyLeft.setDown(briefStrafe && turnStrafeHint < 0);
            mc.options.keyRight.setDown(briefStrafe && turnStrafeHint > 0);
        } else {
            mc.options.keyUp.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
        }

        float desiredYaw;
        float desiredPitch;
        if (turnElapsedTicks <= turnDurationTicks) {
            double u = Math.min(1.0, (double) turnElapsedTicks / Math.max(1, turnDurationTicks));
            double t = Math.pow(u, turnSkewExp);
            // Smooth quintic bell curve (zero snap at start/end, brisk peak in middle)
            double s = t * t * t * (10.0 + t * (-15.0 + 6.0 * t));
            float peakTargetYaw = turnDeltaYaw + turnOvershootDeg;
            double bow = Math.sin(u * Math.PI) * ((RNG.nextDouble() - 0.5) * 1.4);
            desiredYaw = turnStartYaw + (float) (peakTargetYaw * s);
            desiredPitch = Mth.clamp(turnStartPitch + (float) (turnDeltaPitch * s + bow), -89.0f, 89.0f);
        } else if (turnSettleTicks > 0 && turnElapsedTicks <= turnDurationTicks + turnSettleTicks) {
            double u = (double) (turnElapsedTicks - turnDurationTicks) / Math.max(1, turnSettleTicks);
            double s = u * u * (3.0 - 2.0 * u);
            float fromYaw = turnStartYaw + turnDeltaYaw + turnOvershootDeg;
            desiredYaw = fromYaw + (float) (-turnOvershootDeg * s);
            desiredPitch = Mth.clamp(turnGoalPitch + (float) ((RNG.nextDouble() - 0.5) * 0.25), -89.0f, 89.0f);
        } else {
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            state = turnNextState;
            // Flow straight into STRAIGHT_LANE with zero pause (matches real recording!)
            return;
        }

        // urgent=true lets the bell curve hit realistic 15-26 deg/tick peak speeds smoothly across render frames
        HumanLookController.applyQuantizedRotation(player, desiredYaw, desiredPitch, true);
    }

    // ---------------- State: STRAIGHT_LANE (Continuous W + LMB like real recording) ----------------

    private static void tickStraightLane(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        if (activeLeg == null) {
            state = State.PLAN_LAYER;
            return;
        }

        int[] b = getDigBounds();
        if (b == null) {
            stop();
            return;
        }

        // Check if we unexpectedly fell below the active floor (into a cave/pit)
        if (player.getBlockY() < activeFloorY - 1 && !player.isInWater()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            BlockPos recoveryTarget = findNearestRemainingBlock(level, b, player.position(), false);
            if (recoveryTarget != null) {
                navigateToBlock(mc, player, level, recoveryTarget);
                return;
            }
            state = State.PLAN_LAYER;
            return;
        }

        // 1. Scan immediately ahead for LAVA / WATER / DEEP FLOOR HOLES before stepping or swinging
        if (patchCooldownTicks <= 0 && tryStartHazardPatchAhead(mc, player, level, b, activeLeg)) {
            return;
        }

        // 2. Check if this leg is finished -> flow SEAMLESSLY into the next corner turn while holding W+LMB!
        double along = alongProgress(player.getX(), player.getZ(), activeLeg);
        activeTargetPos = findNextBlockOnLeg(level, activeLeg, player);
        boolean endColumnClear = !columnHasDiggableBlock(level, b, activeLeg.endX(), activeLeg.endZ(),
                activeLeg.floorY(), activeLeg.topY());
        boolean atTurnWindow = (along >= activeLeg.length() - legCornerLead && endColumnClear && activeTargetPos == null)
                || (along >= activeLeg.length() - 0.12 && endColumnClear);
        if (atTurnWindow || (activeTargetPos == null && along >= activeLeg.length() - 0.35) || legZeroWorkTicks > 50) {
            finishCurrentLeg(mc, player, level, b);
            return;
        }

        // 3. Rare natural micro-breath only after long continuous stretches (never mid-corner)
        if (cfg.pauseChance > 0.02f && blocksBrokenInRun >= nextPauseAtBlocks
                && along > 1.2 && along < activeLeg.length() - 1.5) {
            nextPauseAtBlocks = blocksBrokenInRun + randomRange(45, 110);
            releaseLmb(mc);
            if (RNG.nextDouble() < 0.30) {
                releaseMoveKeys(mc);
                pauseTicks = randomRange(5, 16);
            } else {
                pauseTicks = randomRange(1, 3);
            }
            return;
        }

        // 4. Slow natural camera drift refresh (keeps ~55% of ticks completely dead-still!)
        if (localTick >= nextDriftChangeTick) {
            nextDriftChangeTick = (int) (localTick + randomRange(16, 48));
            yawDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.5);
            pitchDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 2.0);
            laneCrossBias = (RNG.nextDouble() - 0.5) * 0.24;
        }

        // 5. Smart adaptive pitch (holds your steady ~32 deg seam pitch on walls; lifts over open air;
        //    gently corrects if pressed against a block while crosshair is hitting floor or missing it!)
        boolean hasFeetNext = hasSolidAtDist(level, b, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY, 1)
                || hasSolidAtDist(level, b, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY, 2);
        boolean hasHeadNext = activeTopY > activeFloorY
                && (hasSolidAtDist(level, b, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY + 1, 1)
                || hasSolidAtDist(level, b, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY + 1, 2));

        boolean blockedFeetRightHere = hasSolidAtDist(level, b, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY, 1);
        boolean blockedHeadRightHere = activeTopY > activeFloorY
                && hasSolidAtDist(level, b, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY + 1, 1);

        float wantedPitch;
        if (!hasFeetNext && !hasHeadNext) {
            caveAirTicks++;
            wantedPitch = Mth.clamp(20.0f + pitchDriftDeg, 14.0f, 27.0f);
        } else {
            caveAirTicks = 0;
            if (hasFeetNext && !hasHeadNext) {
                wantedPitch = Mth.clamp(Math.max(legBasePitch, 35.0f) + pitchDriftDeg, 31.0f, 42.0f);
            } else if (!hasFeetNext) {
                wantedPitch = Mth.clamp(Math.min(legBasePitch, 22.0f) + pitchDriftDeg, 14.0f, 27.0f);
            } else {
                // Both feet + head blocks ahead — hold steady 28..36 deg seam pitch so one sweep clears both!
                wantedPitch = Mth.clamp(legBasePitch + pitchDriftDeg, 26.5f, 38.5f);
            }
        }

        // If pressed right against a block directly ahead and crosshair is hitting floor (< activeFloorY)
        // or missing our immediate obstacle, gently bias pitch directly onto that blocking block!
        if ((blockedFeetRightHere || blockedHeadRightHere) && !isLiveCrosshairSafeToBreak(mc, player, level)) {
            int aimY = blockedHeadRightHere ? (activeFloorY + 1) : activeFloorY;
            BlockPos immediate = new BlockPos(
                    player.getBlockX() + activeLeg.dirX(),
                    aimY,
                    player.getBlockZ() + activeLeg.dirZ());
            if (isInsideBounds(b, immediate) && needsExcavation(level, immediate, level.getBlockState(immediate))) {
                float[] ang = computeAngles(player.getEyePosition(), Vec3.atCenterOf(immediate));
                wantedPitch = Mth.clamp(ang[1], 8.0f, 52.0f);
            }
        }
        currentTargetPitch = Mth.lerp(0.22f, currentTargetPitch, wantedPitch);

        // 6. Gentle centerline steering (crossErr > 0 = player is RIGHT of center -> steer LEFT = -yaw / A)
        double crossErr = signedCrossTrackError(player.getX(), player.getZ(), activeLeg) - laneCrossBias;
        float steerYaw = (float) Mth.clamp(-crossErr * 9.5, -8.5, 8.5);
        float desiredYaw = activeLeg.cardinalYaw() + yawDriftDeg + steerYaw;
        float dYaw = Mth.wrapDegrees(desiredYaw - player.getYRot());
        float dPitch = currentTargetPitch - player.getXRot();

        // Keep mouse completely dead-still on most straightaway ticks (matches recording's 55.1% zero-delta ticks!)
        boolean bigErr = Math.abs(dYaw) > 2.4f || Math.abs(dPitch) > 2.6f;
        if (tickStillCooldown > 0 && !bigErr) {
            tickStillCooldown--;
        } else if (Math.abs(dYaw) >= 0.22f || Math.abs(dPitch) >= 0.28f) {
            float stepScale = bigErr ? (0.36f + RNG.nextFloat() * 0.22f) : (0.16f + RNG.nextFloat() * 0.20f);
            float nextYaw = player.getYRot() + Mth.clamp(dYaw * stepScale, -6.5f, 6.5f);
            float nextPitch = Mth.clamp(player.getXRot() + Mth.clamp(dPitch * stepScale, -4.5f, 4.5f), -89.0f, 89.0f);
            HumanLookController.applyQuantizedRotation(player, nextYaw, nextPitch, false);
            if (!bigErr && RNG.nextDouble() < 0.65) {
                tickStillCooldown = randomRange(2, 8);
            }
        }

        // 7. Continuous safe W movement (drop/hole/lava/water checked every tick)
        boolean blockedByUnbreakableAhead = isSkippedOrUnbreakableBlockingAhead(level, player, activeLeg);
        if (blockedByUnbreakableAhead) {
            // An unbreakable/failed block is physically blocking our lane — detour around it onto the next block!
            releaseLmb(mc);
            releaseMoveKeys(mc);
            if (activeTargetPos != null) {
                navigateToBlock(mc, player, level, activeTargetPos);
            } else {
                finishCurrentLeg(mc, player, level, b);
            }
            return;
        }

        boolean safeForward = isSafeStepAhead(level, player, activeLeg.dirX(), activeLeg.dirZ());
        boolean ledgeNear = isNearDeepDrop(level, player, activeLeg.dirX(), activeLeg.dirZ());
        if (safeForward) {
            mc.options.keyUp.setDown(true);
            mc.options.keyDown.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(ledgeNear);
            mc.options.keyJump.setDown(player.isInWater() && player.isUnderWater());
            // Rare tiny A/D correction only if noticeably off-lane
            if (strafeNudgeTicks > 0) {
                strafeNudgeTicks--;
                mc.options.keyLeft.setDown(strafeNudgeDir < 0);
                mc.options.keyRight.setDown(strafeNudgeDir > 0);
            } else if (Math.abs(crossErr) > 0.44 && RNG.nextDouble() < 0.22) {
                strafeNudgeDir = crossErr > 0 ? -1 : 1;
                strafeNudgeTicks = randomRange(1, 3);
                mc.options.keyLeft.setDown(strafeNudgeDir < 0);
                mc.options.keyRight.setDown(strafeNudgeDir > 0);
            } else {
                mc.options.keyLeft.setDown(false);
                mc.options.keyRight.setDown(false);
            }
        } else {
            releaseMoveKeys(mc);
            if (ledgeNear) {
                mc.options.keyShift.setDown(true);
                sneakHoldTicks = 4;
            }
        }

        // 8. Select best tool cleanly (with slight human delay on isolated soft pockets)
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            BlockState hs = level.getBlockState(hp);
            if (isSafeLayerBreakPos(b, hp, hs) && needsExcavation(level, hp, hs)) {
                int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, hp, player.getInventory(), hs);
                int curSlot = player.getInventory().getSelectedSlot();
                if (bestSlot != curSlot) {
                    if (!hs.requiresCorrectToolForDrops() && wrongToolHoldTicks < 2) {
                        wrongToolHoldTicks++;
                    } else {
                        wrongToolHoldTicks = 0;
                        releaseLmb(mc);
                        pendingToolSlot = bestSlot;
                        return;
                    }
                } else {
                    wrongToolHoldTicks = 0;
                }
            }
        }

        // 9. Hold LMB continuously whenever crosshair is safe inside our active layer!
        boolean safeAttack = isLiveCrosshairSafeToBreak(mc, player, level);
        boolean crossingOpenCave = !hasFeetNext && !hasHeadNext && safeForward && activeTargetPos != null;
        if (safeAttack) {
            pressLmb(mc);
            trackActiveMiningBlock(mc, player, level);
            legZeroWorkTicks = 0;
            statusText = caveAirTicks > 4 ? "CROSSING CAVE" : "MINING LANE";
        } else if (mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS) {
            if (activeTargetPos != null && holdingLmb && !crossingOpenCave) {
                pressLmb(mc);
            } else {
                releaseLmb(mc);
            }
            if (!crossingOpenCave) {
                legZeroWorkTicks++;
            } else {
                statusText = "CROSSING CAVE";
            }
        } else {
            // Crosshair is on floor below activeFloorY, out-of-bounds, skipped/unbreakable, or lava -> release LMB!
            releaseLmb(mc);
            if (!crossingOpenCave) {
                legZeroWorkTicks++;
            } else {
                statusText = "CROSSING CAVE";
            }
        }
    }

    private static void finishCurrentLeg(Minecraft mc, LocalPlayer player, ClientLevel level, int[] b) {
        LaneLeg prevLeg = activeLeg;
        LaneLeg nextLeg = null;
        boolean skippedEmptyLeg = false;
        while (!laneQueue.isEmpty()) {
            LaneLeg cand = laneQueue.pollFirst();
            if (legHasRemainingBlocks(level, b, cand)) {
                nextLeg = cand;
                break;
            }
            skippedEmptyLeg = true;
        }
        if (nextLeg == null) {
            activeLeg = null;
            state = State.PLAN_LAYER;
            return;
        }
        // Seamless corner flow if this leg immediately follows the previous corner!
        boolean seamless = !skippedEmptyLeg && prevLeg != null
                && Math.abs(nextLeg.startX() - (prevLeg.endX() + nextLeg.dirX())) <= 1
                && Math.abs(nextLeg.startZ() - (prevLeg.endZ() + nextLeg.dirZ())) <= 1;
        beginLeg(mc, player, level, nextLeg, seamless);
    }

    // ---------------- State: DROP_LAYER (straight-down 82-89 deg corner drop + fluid recovery) ----------------

    private static void beginDropLayer(Minecraft mc, LocalPlayer player, int cx, int cz, int targetFloorY) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        dropCornerX = cx;
        dropCornerZ = cz;
        dropTargetFloorY = targetFloorY;
        dropTicks = 0;
        dropLiftStarted = false;
        // Steep reliable downward pitch (82..89 deg — matches recording's 83..90 deg drops so ray ALWAYS hits underfoot!)
        dropLookPitch = (float) (82.5 + RNG.nextDouble() * 6.5);
        dropLiftMidAir = RNG.nextDouble() < 0.72;
        float targetYaw = player.getYRot() + (float) ((RNG.nextDouble() - 0.5) * 14.0);
        state = State.DROP_LAYER;
        statusText = "DROPPING LAYER";
        startCornerTurn(player, targetYaw, dropLookPitch, State.DROP_LAYER, false, false);
    }

    private static void tickDropLayer(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        dropTicks++;
        releaseMoveKeys(mc);

        BlockPos feet = player.blockPosition();
        BlockPos below = feet.below();

        // Safety abort if lava/water suddenly appears below
        if (HumanNavigator.isUnsafeFluid(level, below) || HumanNavigator.isAdjacentToLava(level, below)) {
            releaseLmb(mc);
            skippedUntilTick.put(below, localTick + 200L);
            state = State.PLAN_LAYER;
            return;
        }

        // Done dropping once player reaches (or is falling into the last half-block of) dropTargetFloorY!
        boolean reachedFloor = (player.getBlockY() <= dropTargetFloorY && player.onGround())
                || (dropLiftMidAir && player.getY() <= dropTargetFloorY + 0.65 && !player.onGround()
                    && player.getDeltaMovement().y < -0.05);
        if (reachedFloor) {
            releaseLmb(mc);
            if (!dropLiftStarted) {
                dropLiftStarted = true;
                int[] b = getDigBounds();
                if (b != null) {
                    // Immediately build next layer's spiral from THIS corner and swing yaw+pitch together
                    // just like the recording (t=2049..2055)!
                    if (layersCompleted > 0 && RNG.nextDouble() < 0.35) {
                        spiralClockwise = !spiralClockwise;
                    }
                    int startCorner = pickNearestCornerIndex(b, dropCornerX + 0.5, dropCornerZ + 0.5);
                    buildContinuousInwardSpiral(b, activeFloorY, activeTopY, startCorner, spiralClockwise, cfg.dig3x3Mode);
                    layersCompleted++;
                    updateThoughtPreview();
                    LaneLeg firstLeg = null;
                    while (!laneQueue.isEmpty()) {
                        LaneLeg cand = laneQueue.pollFirst();
                        if (legHasRemainingBlocks(level, b, cand)) {
                            firstLeg = cand;
                            break;
                        }
                    }
                    if (firstLeg != null) {
                        activeLeg = firstLeg;
                        legsCompleted++;
                        legZeroWorkTicks = 0;
                        legBasePitch = sampleHumanLanePitch(firstLeg);
                        currentTargetPitch = legBasePitch;
                        laneCrossBias = (RNG.nextDouble() - 0.5) * 0.24;
                        legCornerLead = 0.58 + RNG.nextDouble() * 0.42;
                        yawDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.6);
                        pitchDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.4);
                        startCornerTurn(player, firstLeg.cardinalYaw() + yawDriftDeg, legBasePitch,
                                State.STRAIGHT_LANE, true, true);
                        return;
                    }
                }
                float liftPitch = (float) (28.0 + RNG.nextDouble() * 9.0);
                startCornerTurn(player, player.getYRot(), liftPitch, State.PLAN_LAYER, false, false);
                return;
            }
            state = State.PLAN_LAYER;
            return;
        }

        if (dropTicks > 85) {
            releaseLmb(mc);
            state = State.PLAN_LAYER;
            return;
        }

        // Keep gaze aimed squarely at the block directly underfoot
        if (Math.abs(player.getXRot() - dropLookPitch) > 3.5f) {
            HumanLookController.applyQuantizedRotation(player, player.getYRot(), dropLookPitch, true);
        }

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            int[] b = getDigBounds();
            BlockState hs = level.getBlockState(hp);
            if (b != null && isInsideBounds(b, hp) && needsExcavation(level, hp, hs)
                    && hp.getX() == feet.getX() && hp.getZ() == feet.getZ()
                    && hp.getY() >= dropTargetFloorY
                    && !HumanNavigator.isUnsafeFluid(level, hp.below())
                    && !HumanNavigator.isAdjacentToLava(level, hp.below())) {
                int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, hp, player.getInventory(), hs);
                if (bestSlot != player.getInventory().getSelectedSlot()) {
                    releaseLmb(mc);
                    pendingToolSlot = bestSlot;
                    return;
                }
                pressLmb(mc);
                trackActiveMiningBlock(mc, player, level);
                return;
            }
        }
        releaseLmb(mc);
    }

    // ---------------- State: RETRY_DEFERRED (Go back to failed / unbreakable block!) ----------------

    private static boolean tryStartDeferredRetry(Minecraft mc, LocalPlayer player, ClientLevel level, boolean forceNow) {
        if (deferredRetryQueue.isEmpty()) return false;
        int[] b = getDigBounds();
        if (b == null) return false;

        Iterator<BlockPos> it = deferredRetryQueue.iterator();
        while (it.hasNext()) {
            BlockPos cand = it.next();
            if (!isInsideBounds(b, cand) || permanentlyUnbreakable.contains(cand)) {
                it.remove();
                continue;
            }
            if (!level.isLoaded(cand)) continue;
            BlockState st = level.getBlockState(cand);
            if (!needsExcavation(level, cand, st)) {
                // Already broken (e.g. lag finally caught up!)
                it.remove();
                failedBreakAttempts.remove(cand);
                deferredAtBlockCount.remove(cand);
                continue;
            }
            int atCount = deferredAtBlockCount.getOrDefault(cand, 0);
            boolean brokeOtherBlocks = (blocksBrokenInRun - atCount) >= retryGoBackAfterBlocks;
            boolean cooldownDone = !isSkipped(cand);
            if (!forceNow && !(brokeOtherBlocks && cooldownDone)) {
                continue;
            }
            it.remove();
            beginRetryOrCleanupBlock(mc, player, level, cand, true);
            return true;
        }
        return false;
    }

    private static void beginRetryOrCleanupBlock(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                 BlockPos target, boolean isRetry) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        retryTargetPos = target.immutable();
        retryTicks = 0;
        retryVerifyBrokenTicks = 0;
        activeTargetPos = retryTargetPos;
        state = State.RETRY_DEFERRED;
        statusText = isRetry ? "RETRYING BLOCK" : "CLEANUP BLOCK";
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(retryTargetPos));
        if (dist > ReachCheck.getPlaceReach(4.2)) {
            navigateToBlock(mc, player, level, retryTargetPos);
            // Keep retryTargetPos so WALK_TO_POINT returns straight into RETRY_DEFERRED
        } else {
            HumanLookController.aimAt(Vec3.atCenterOf(retryTargetPos), 0.36);
        }
    }

    private static void tickRetryDeferred(Minecraft mc, LocalPlayer player, ClientLevel level) {
        retryTicks++;
        releaseMoveKeys(mc);

        if (retryTargetPos == null || retryTicks > 90) {
            finishRetry(mc, false);
            return;
        }
        if (!level.isLoaded(retryTargetPos)) {
            finishRetry(mc, false);
            return;
        }

        BlockState st = level.getBlockState(retryTargetPos);
        if (!needsExcavation(level, retryTargetPos, st)) {
            // Confirm it stays broken for a few ticks (doesn't snap back from server!)
            releaseLmb(mc);
            if (++retryVerifyBrokenTicks >= 6) {
                failedBreakAttempts.remove(retryTargetPos);
                deferredAtBlockCount.remove(retryTargetPos);
                finishRetry(mc, true);
            }
            return;
        }
        retryVerifyBrokenTicks = 0;

        // If out of reach, walk closer
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(retryTargetPos));
        if (dist > ReachCheck.getPlaceReach(4.3)) {
            releaseLmb(mc);
            navigateToBlock(mc, player, level, retryTargetPos);
            return;
        }

        // Select best tool for this block
        int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, retryTargetPos, player.getInventory(), st);
        if (bestSlot != player.getInventory().getSelectedSlot()) {
            releaseLmb(mc);
            pendingToolSlot = bestSlot;
            return;
        }

        // Aim smoothly at the retry block
        if (!HumanLookController.isActive()) {
            HumanLookController.aimAt(Vec3.atCenterOf(retryTargetPos), 0.36);
        }
        HumanLookController.tick(player);

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(retryTargetPos)
                && ReachCheck.isLiveHitWithinReach(player, level, bhr, true)) {
            pressLmb(mc);
            trackActiveMiningBlock(mc, player, level);
        } else {
            releaseLmb(mc);
        }
    }

    private static void finishRetry(Minecraft mc, boolean succeeded) {
        releaseLmb(mc);
        HumanLookController.clear();
        retryTargetPos = null;
        retryTicks = 0;
        retryVerifyBrokenTicks = 0;
        state = activeLeg != null ? State.STRAIGHT_LANE : State.PLAN_LAYER;
    }

    // ---------------- Unbreakable / Failed-Break Detection ----------------

    private static void trackActiveMiningBlock(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return;
        }
        BlockPos hp = bhr.getBlockPos();
        if (!hp.equals(miningBlockPos)) {
            // Did the previous block just become air/broken? Track it for snapback detection!
            if (miningBlockPos != null && level.isLoaded(miningBlockPos)) {
                BlockState prevSt = level.getBlockState(miningBlockPos);
                if (prevSt.isAir() || prevSt.canBeReplaced()) {
                    recentlyBrokenByBot.put(miningBlockPos.immutable(), localTick);
                    blocksBrokenInRun++;
                }
            }
            miningBlockPos = hp.immutable();
            miningTicksOnBlock = 1;
            miningStartedMs = System.currentTimeMillis();
        } else {
            miningTicksOnBlock++;
        }
    }

    private static boolean checkMiningFailureAndSnapback(Minecraft mc, LocalPlayer player, ClientLevel level) {
        // Detector 1: A block we JUST broke snapped back to solid (server cancelled / ghost block!)
        if (!recentlyBrokenByBot.isEmpty()) {
            Iterator<Map.Entry<BlockPos, Long>> it = recentlyBrokenByBot.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<BlockPos, Long> e = it.next();
                BlockPos p = e.getKey();
                long age = localTick - e.getValue();
                if (age > 24L) {
                    it.remove();
                    continue;
                }
                if (age >= 2L && level.isLoaded(p)) {
                    BlockState st = level.getBlockState(p);
                    if (!st.isAir() && !st.canBeReplaced() && needsExcavation(level, p, st)) {
                        it.remove();
                        onBlockBreakFailed(mc, player, level, p);
                        return true;
                    }
                }
            }
        }

        // Detector 2: Currently mining a block and either server restored it OR we've hammered it far past expected break time!
        if (holdingLmb && miningBlockPos != null && level.isLoaded(miningBlockPos)) {
            BlockState st = level.getBlockState(miningBlockPos);
            if (st.isAir() || st.canBeReplaced()) {
                recentlyBrokenByBot.put(miningBlockPos.immutable(), localTick);
                blocksBrokenInRun++;
                miningBlockPos = null;
                miningTicksOnBlock = 0;
                return false;
            }
            Long restoredMs = serverRestoredBlocksMs.get(miningBlockPos);
            if (restoredMs != null && restoredMs >= miningStartedMs + 150L && miningTicksOnBlock >= 8) {
                serverRestoredBlocksMs.remove(miningBlockPos);
                BlockPos failed = miningBlockPos;
                onBlockBreakFailed(mc, player, level, failed);
                return true;
            }
            float prog = st.getDestroyProgress(player, level, miningBlockPos);
            int failThreshold;
            if (prog <= 0.0f) {
                failThreshold = 6; // Unbreakable (0 destroy progress)
            } else {
                int estTicks = Math.max(1, (int) Math.ceil(1.0 / prog));
                failThreshold = Math.min(200, Math.max(22, (int) Math.ceil(estTicks * 2.2) + 12));
            }
            if (miningTicksOnBlock >= failThreshold) {
                BlockPos failed = miningBlockPos;
                onBlockBreakFailed(mc, player, level, failed);
                return true;
            }
        }
        return false;
    }

    private static void onBlockBreakFailed(Minecraft mc, LocalPlayer player, ClientLevel level, BlockPos pos) {
        releaseLmb(mc);
        miningBlockPos = null;
        miningTicksOnBlock = 0;

        int attempts = failedBreakAttempts.getOrDefault(pos, 0) + 1;
        failedBreakAttempts.put(pos.immutable(), attempts);

        if (attempts >= 2) {
            // Already moved on, came back, and retried — still unbreakable! Skip permanently for this session.
            permanentlyUnbreakable.add(pos.immutable());
            deferredRetryQueue.remove(pos);
            deferredAtBlockCount.remove(pos);
            statsDirty = true;
            if (state == State.RETRY_DEFERRED && pos.equals(retryTargetPos)) {
                finishRetry(mc, false);
            }
            return;
        }

        // First failure: defer this block, immediately move onto the next block(s), then come back to retry it!
        deferredRetryQueue.add(pos.immutable());
        deferredAtBlockCount.put(pos.immutable(), blocksBrokenInRun);
        retryGoBackAfterBlocks = randomRange(1, 3);
        skippedUntilTick.put(pos.immutable(), localTick + randomRange(28, 55));

        if (state == State.DROP_LAYER) {
            state = State.PLAN_LAYER;
        } else if (state == State.RETRY_DEFERRED) {
            finishRetry(mc, false);
        } else if (state == State.STRAIGHT_LANE && activeLeg != null) {
            // If this unbreakable block is directly blocking our forward path, step around onto the next block!
            int[] b = getDigBounds();
            BlockPos nextBlk = findNextBlockOnLeg(level, activeLeg, player);
            if (isSkippedOrUnbreakableBlockingAhead(level, player, activeLeg)) {
                releaseMoveKeys(mc);
                if (nextBlk != null) {
                    navigateToBlock(mc, player, level, nextBlk);
                } else if (b != null) {
                    finishCurrentLeg(mc, player, level, b);
                }
            }
        }
    }

    private static void clearMiningFailureTracking() {
        miningBlockPos = null;
        miningTicksOnBlock = 0;
        miningStartedMs = 0L;
        recentlyBrokenByBot.clear();
        serverRestoredBlocksMs.clear();
        deferredRetryQueue.clear();
        failedBreakAttempts.clear();
        deferredAtBlockCount.clear();
        permanentlyUnbreakable.clear();
        retryTargetPos = null;
        retryTicks = 0;
        retryVerifyBrokenTicks = 0;
    }

    // ---------------- State: HAZARD_PATCH (Lava, Water, Cave Floor Gaps) ----------------

    private static boolean tryStartHazardPatchAhead(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                    int[] b, LaneLeg leg) {
        if (player.hasInfiniteMaterials()) {
            BlockPos aheadFeet = player.blockPosition().offset(leg.dirX(), 0, leg.dirZ());
            if (HumanNavigator.isUnsafeFluid(level, aheadFeet) || HumanNavigator.isUnsafeFluid(level, aheadFeet.below())) {
                skippedUntilTick.put(aheadFeet, localTick + 160L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }
        }

        Item plugItem = SurvivalSupplyManager.findUsablePlugSolidItem(player, true);
        BlockPos feet = player.blockPosition();

        for (int dist = 1; dist <= 2; dist++) {
            BlockPos cell = feet.offset(leg.dirX() * dist, 0, leg.dirZ() * dist);
            BlockPos floor = cell.below();
            BlockPos head = cell.above();

            // Priority 1: Lava in wall, floor, or adjacent to next block
            BlockPos lavaPos = findFirstLavaInColumn(level, cell, floor, head);
            if (lavaPos != null) {
                if (plugItem != null && beginPatch(mc, player, level, PatchKind.LAVA, lavaPos, plugItem)) {
                    return true;
                }
                releaseLmb(mc);
                releaseMoveKeys(mc);
                skippedUntilTick.put(cell, localTick + 220L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }

            // Priority 2: Water pocket ahead in the wall/floor
            BlockPos waterPos = HumanNavigator.isWaterFluid(level, cell) ? cell
                    : (HumanNavigator.isWaterFluid(level, head) ? head
                    : (HumanNavigator.isWaterFluid(level, floor) ? floor : null));
            if (waterPos != null && !player.isInWater()) {
                if (plugItem != null && beginPatch(mc, player, level, PatchKind.WATER, waterPos, plugItem)) {
                    return true;
                }
                releaseLmb(mc);
                releaseMoveKeys(mc);
                skippedUntilTick.put(waterPos, localTick + 200L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }

            // Priority 3: Deep dry cave hole in floor directly ahead -> bridge it!
            if (dist == 1 && level.isLoaded(floor)
                    && HumanNavigator.isPassableBlock(level, floor)
                    && !HumanNavigator.isUnsafeFluid(level, floor)
                    && !HumanNavigator.isWaterFluid(level, floor)) {
                BlockPos below2 = floor.below();
                boolean deepHole = level.isLoaded(below2) && HumanNavigator.isPassableBlock(level, below2);
                if (deepHole) {
                    if (plugItem != null && beginPatch(mc, player, level, PatchKind.HOLE, floor, plugItem)) {
                        return true;
                    }
                    releaseLmb(mc);
                    releaseMoveKeys(mc);
                    mc.options.keyShift.setDown(true);
                    sneakHoldTicks = 5;
                    skippedUntilTick.put(floor, localTick + 160L);
                    finishCurrentLeg(mc, player, level, b);
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean beginPatch(Minecraft mc, LocalPlayer player, ClientLevel level,
                                      PatchKind kind, BlockPos targetPos, Item item) {
        for (Direction d : Direction.values()) {
            BlockPos anchor = targetPos.relative(d);
            if (!level.isLoaded(anchor)) continue;
            BlockState st = level.getBlockState(anchor);
            if (st.isAir() || st.canBeReplaced() || st.getCollisionShape(level, anchor).isEmpty()) continue;
            Direction clickFace = d.getOpposite();
            Vec3 hitPt = Vec3.atCenterOf(anchor).add(
                    clickFace.getStepX() * 0.5, clickFace.getStepY() * 0.5, clickFace.getStepZ() * 0.5);
            if (player.getEyePosition().distanceTo(hitPt) > ReachCheck.getPlaceReach(4.2)) continue;

            releaseLmb(mc);
            releaseMoveKeys(mc);
            activePatchKind = kind;
            patchHazardPos = targetPos.immutable();
            patchAnchorPos = anchor.immutable();
            patchAnchorFace = clickFace;
            patchItem = item;
            patchTicks = 0;
            state = State.HAZARD_PATCH;
            statusText = switch (kind) {
                case LAVA -> "PLUGGING LAVA";
                case WATER -> "PLUGGING WATER";
                case HOLE -> "BRIDGING HOLE";
            };
            HumanLookController.aimAt(hitPt, 0.38);
            return true;
        }
        return false;
    }

    private static void tickHazardPatch(Minecraft mc, LocalPlayer player, ClientLevel level) {
        patchTicks++;
        releaseLmb(mc);
        releaseMoveKeys(mc);
        if (activePatchKind == PatchKind.HOLE) {
            mc.options.keyShift.setDown(true);
        }

        if (patchHazardPos == null || patchAnchorPos == null || patchAnchorFace == null || patchItem == null
                || patchTicks > 26) {
            finishPatch(mc);
            return;
        }
        if (level.isLoaded(patchHazardPos)) {
            BlockState hzState = level.getBlockState(patchHazardPos);
            if (!hzState.isAir() && !hzState.canBeReplaced()
                    && !HumanNavigator.isUnsafeFluid(level, patchHazardPos)
                    && !HumanNavigator.isWaterFluid(level, patchHazardPos)) {
                finishPatch(mc);
                return;
            }
        }

        Inventory inv = player.getInventory();
        int slot = SurvivalSupplyManager.findHotbarItem(inv, patchItem);
        if (slot < 0) {
            SurvivalSupplyManager.tryStartBagSwap(mc, patchItem);
            return;
        }
        if (inv.getSelectedSlot() != slot) {
            HumanHotbarController.stepTowardSlot(player, slot, false);
            return;
        }

        HumanLookController.tick(player);

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(patchAnchorPos)
                && bhr.getDirection() == patchAnchorFace) {
            InteractionResult res = HumanPlacer.performLegitUseItemOn(
                    mc, player, bhr, false, true, ClickArbiter.Source.AUTO_DIG);
            if (res.consumesAction()) {
                pauseTicks = randomRange(1, 4);
                finishPatch(mc);
            }
        }
    }

    private static void finishPatch(Minecraft mc) {
        mc.options.keyShift.setDown(false);
        HumanLookController.clear();
        clearPatchState();
        patchCooldownTicks = randomRange(3, 7);
        state = activeLeg != null ? State.STRAIGHT_LANE : State.PLAN_LAYER;
    }

    private static void clearPatchState() {
        activePatchKind = null;
        patchHazardPos = null;
        patchAnchorPos = null;
        patchAnchorFace = null;
        patchItem = null;
        patchTicks = 0;
    }

    // ---------------- State: WALK_TO_POINT (A* fallback for obstacles/caves/detours) ----------------

    private static void tickWalkToPoint(Minecraft mc, LocalPlayer player, ClientLevel level) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        boolean done = HumanNavigator.tick(mc);
        if (!done) return;

        boolean failed = HumanNavigator.didLastWalkFail();
        BlockPos goal = walkingForTarget;
        walkingForTarget = null;
        if (failed && goal != null) {
            skippedUntilTick.put(goal, localTick + randomRange(80, 160));
            stallStrikes++;
        } else {
            stallStrikes = 0;
        }

        // If we navigated to a drop corner, proceed straight into DROP_LAYER
        if (cornerWalkShouldDrop && cornerWalkGoal != null && !failed) {
            int cx = cornerWalkGoal.getX();
            int cz = cornerWalkGoal.getZ();
            int dropY = cornerWalkDropFloorY;
            clearCornerWalkState();
            if (player.getBlockY() > dropY && canSafelyDropAt(level, cx, player.getBlockY(), cz, dropY)) {
                beginDropLayer(mc, player, cx, cz, dropY);
                return;
            }
        }
        clearCornerWalkState();

        // If we navigated to retry a deferred block, resume RETRY_DEFERRED
        if (retryTargetPos != null) {
            if (failed) {
                finishRetry(mc, false);
            } else {
                state = State.RETRY_DEFERRED;
                HumanLookController.aimAt(Vec3.atCenterOf(retryTargetPos), 0.36);
            }
            return;
        }

        if (activeLeg != null && !failed) {
            float targetYaw = activeLeg.cardinalYaw() + yawDriftDeg;
            if (Math.abs(Mth.wrapDegrees(targetYaw - player.getYRot())) > 12.0f) {
                startCornerTurn(player, targetYaw, legBasePitch, State.STRAIGHT_LANE, false, false);
            } else {
                state = State.STRAIGHT_LANE;
            }
        } else {
            state = State.PLAN_LAYER;
        }
    }

    // ---------------- Helpers: Targeting, Safety & Geometry ----------------

    private static void finishDigging(Minecraft mc) {
        boolean shouldBuild = !diggingStandaloneQuarry && chainToBuild;
        boolean wasQuarry = diggingStandaloneQuarry;
        int unbreakableCount = permanentlyUnbreakable.size();
        stop();
        String suffix = unbreakableCount > 0 ? " (" + unbreakableCount + " unbreakable skipped)" : "";
        if (shouldBuild) {
            notifyOverlay(mc, "§a[Sleek] Area cleared" + suffix + " — starting build!");
            HumanPlacer.start();
        } else if (wasQuarry) {
            notifyOverlay(mc, "§a[Sleek] Quarry cleared" + suffix + "!");
        } else {
            notifyOverlay(mc, "§a[Sleek] Build area cleared" + suffix + "!");
        }
    }

    private static void handleStall(Minecraft mc, LocalPlayer player, ClientLevel level) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        stallStrikes++;
        lastProgressTick = localTick;
        lastProgressPos = player.position();

        int[] b = getDigBounds();
        if (b == null) {
            stop();
            return;
        }
        if (activeTargetPos != null) {
            skippedUntilTick.put(activeTargetPos, localTick + randomRange(60, 120));
            activeTargetPos = null;
        }
        if (stallStrikes >= 4) {
            skippedUntilTick.clear();
            stallStrikes = 0;
            activeLeg = null;
            state = State.PLAN_LAYER;
            pauseTicks = randomRange(3, 7);
            return;
        }
        BlockPos next = findNearestRemainingBlock(level, b, player.position(), false);
        if (next != null) {
            navigateToBlock(mc, player, level, next);
        } else {
            state = State.PLAN_LAYER;
        }
    }

    private static void navigateToBlock(Minecraft mc, LocalPlayer player, ClientLevel level, BlockPos target) {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos stand = target.relative(d);
            if (!level.isLoaded(stand)) continue;
            if (HumanNavigator.isPassableBlock(level, stand)
                    && HumanNavigator.isPassableBlock(level, stand.above())
                    && !HumanNavigator.isPassableBlock(level, stand.below())
                    && !HumanNavigator.isUnsafeFluid(level, stand)
                    && !HumanNavigator.isUnsafeFluid(level, stand.below())) {
                if (HumanNavigator.navigateTo(level, player, stand)) {
                    walkingForTarget = target;
                    state = State.WALK_TO_POINT;
                    statusText = "REPOSITIONING";
                    releaseLmb(mc);
                    releaseMoveKeys(mc);
                    return;
                }
            }
        }
        if (HumanNavigator.navigateTo(level, player, target.above())) {
            walkingForTarget = target;
            state = State.WALK_TO_POINT;
            statusText = "REPOSITIONING";
            return;
        }
        skippedUntilTick.put(target, localTick + randomRange(80, 160));
        state = State.PLAN_LAYER;
    }

    private static boolean tickDelegatedControllers(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        if (XpBottleRepairController.isActive()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            statusText = XpBottleRepairController.getStatusText();
            XpBottleRepairController.tick(mc);
            return true;
        }
        if (SurvivalSupplyManager.isBusy()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            statusText = SurvivalSupplyManager.getStatusText();
            SurvivalSupplyManager.tick(mc);
            return true;
        }
        if (EnderPearlEscapeController.isBusy()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            statusText = EnderPearlEscapeController.getStatusText();
            EnderPearlEscapeController.tick(mc);
            return true;
        }
        if (ScaffoldController.isBusy()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            statusText = ScaffoldController.getStatusText();
            ScaffoldController.tick(mc);
            return true;
        }
        return false;
    }

    private static boolean checkSafetyGuards(Minecraft mc, LocalPlayer player, SleekConfig cfg) {
        if (cfg.pauseOnTeleport) {
            StaffSafetyGuard.evaluatePendingTeleportSync(player);
            String serverTp = StaffSafetyGuard.consumeTeleportAlert();
            if (serverTp != null) {
                lastObservedPlayerPos = player.position();
                pauseWithNotice(mc, serverTp.replace("[Sleek] Paused", "[Sleek] Digger paused"));
                return true;
            }
        } else {
            StaffSafetyGuard.evaluatePendingTeleportSync(player);
            StaffSafetyGuard.consumeTeleportAlert();
        }

        if (cfg.pauseOnServerPrompt) {
            String promptNotice = StaffSafetyGuard.consumePromptAlert();
            if (promptNotice != null) {
                pauseWithNotice(mc, promptNotice.replace("[Sleek] Paused", "[Sleek] Digger paused"));
                return true;
            }
            String obsNotice = StaffSafetyGuard.consumeObstructionAlert();
            if (obsNotice != null) {
                pauseWithNotice(mc, obsNotice.replace("[Sleek] Paused", "[Sleek] Digger paused"));
                return true;
            }
        } else {
            StaffSafetyGuard.consumePromptAlert();
            StaffSafetyGuard.consumeObstructionAlert();
        }

        if (cfg.pauseOnNearbyPlayer && localTick >= nextNearbyPlayerCheckTick) {
            nextNearbyPlayerCheckTick = localTick + randomRange(6, 12);
            AbstractClientPlayer nearby = StaffSafetyGuard.findNearbyRealPlayer(mc, cfg.nearbyPlayerPauseRadius);
            if (nearby != null) {
                pauseWithNotice(mc, "§e[Sleek] Digger paused — nearby player (" + nearby.getName().getString() + ")");
                return true;
            }
        }

        Vec3 curPos = player.position();
        int pid = player.getId();
        long nowMs = System.currentTimeMillis();
        if (cfg.pauseOnTeleport && lastObservedPlayerPos != null && lastObservedPlayerId == pid) {
            double dtTicks = Math.min(20.0, Math.max(50L, nowMs - lastObservedTimeMs) / 50.0);
            double horizJump = Math.hypot(curPos.x - lastObservedPlayerPos.x, curPos.z - lastObservedPlayerPos.z);
            double vertDelta = curPos.y - lastObservedPlayerPos.y;
            if (horizJump > Math.max(3.5, 2.2 + dtTicks * 0.65) || vertDelta > Math.max(2.8, 1.8 + dtTicks * 0.50)) {
                lastObservedPlayerPos = curPos;
                pauseWithNotice(mc, "§e[Sleek] Digger paused — unexpected teleport detected!");
                return true;
            }
        }
        lastObservedPlayerPos = curPos;
        lastObservedPlayerId = pid;
        lastObservedTimeMs = nowMs;
        return false;
    }

    private static float sampleHumanLanePitch(LaneLeg leg) {
        if (leg.topY() <= leg.floorY()) {
            // 1-high layer (like user's Y=107: 33..40 deg)
            return Mth.clamp((float) (33.5 + RNG.nextDouble() * 6.5), 32.0f, 41.0f);
        }
        // 2-high layer seam pitch (like user's Y=108/109 & Y=105/106: 28..36 deg)
        return Mth.clamp((float) (28.5 + RNG.nextDouble() * 7.5), 27.0f, 37.5f);
    }

    private static int pickNearestCornerIndex(int[] b, double px, double pz) {
        int[][] corners = {{b[0], b[2]}, {b[3], b[2]}, {b[3], b[5]}, {b[0], b[5]}};
        int best = 0;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            double d = Math.hypot(px - (corners[i][0] + 0.5), pz - (corners[i][1] + 0.5));
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    private static BlockPos pickDropCorner(ClientLevel level, LocalPlayer player, int[] b, int standY, int floorY) {
        int[][] corners = {{b[0], b[2]}, {b[3], b[2]}, {b[3], b[5]}, {b[0], b[5]}};
        List<BlockPos> safeCorners = new ArrayList<>(4);
        for (int[] c : corners) {
            if (canSafelyDropAt(level, c[0], standY, c[1], floorY)) {
                safeCorners.add(new BlockPos(c[0], standY, c[1]));
            }
        }
        if (safeCorners.isEmpty()) return null;
        safeCorners.sort((p1, p2) -> Double.compare(
                player.position().distanceToSqr(p1.getX() + 0.5, standY, p1.getZ() + 0.5),
                player.position().distanceToSqr(p2.getX() + 0.5, standY, p2.getZ() + 0.5)));
        // Prefer nearest safe corner ~65% of the time, occasionally pick an adjacent corner for human variety!
        if (safeCorners.size() >= 2 && RNG.nextDouble() < 0.35) {
            return safeCorners.get(1);
        }
        return safeCorners.get(0);
    }

    private static boolean hasSolidFloorUnderBand(ClientLevel level, int[] b, int floorY) {
        int cx = (b[0] + b[3]) / 2;
        int cz = (b[2] + b[5]) / 2;
        BlockPos p = new BlockPos(cx, floorY - 1, cz);
        return level.isLoaded(p) && !HumanNavigator.isPassableBlock(level, p);
    }

    private static boolean legHasRemainingBlocks(ClientLevel level, int[] b, LaneLeg leg) {
        int steps = leg.length();
        for (int i = 0; i <= steps; i++) {
            int x = leg.startX() + leg.dirX() * i;
            int z = leg.startZ() + leg.dirZ() * i;
            if (columnHasDiggableBlock(level, b, x, z, leg.floorY(), leg.topY())) {
                return true;
            }
        }
        return false;
    }

    private static boolean columnHasDiggableBlock(ClientLevel level, int[] b, int x, int z, int floorY, int topY) {
        for (int y = floorY; y <= topY; y++) {
            BlockPos p = new BlockPos(x, y, z);
            if (!isInsideBounds(b, p) || !level.isLoaded(p) || isSkipped(p)) continue;
            if (needsExcavation(level, p, level.getBlockState(p))) return true;
        }
        return false;
    }

    private static BlockPos findNextBlockOnLeg(ClientLevel level, LaneLeg leg, LocalPlayer player) {
        int steps = leg.length();
        int[] b = getDigBounds();
        if (b == null) return null;
        double along = alongProgress(player.getX(), player.getZ(), leg);
        int startI = Math.max(0, (int) Math.floor(along));
        for (int i = startI; i <= steps; i++) {
            int x = leg.startX() + leg.dirX() * i;
            int z = leg.startZ() + leg.dirZ() * i;
            for (int y = leg.topY(); y >= leg.floorY(); y--) {
                BlockPos p = new BlockPos(x, y, z);
                if (!isInsideBounds(b, p) || !level.isLoaded(p) || isSkipped(p)) continue;
                if (needsExcavation(level, p, level.getBlockState(p))) return p;
            }
        }
        return null;
    }

    private static boolean hasSolidAtDist(ClientLevel level, int[] b, LocalPlayer player,
                                          int dx, int dz, int y, int dist) {
        BlockPos p = new BlockPos(player.getBlockX() + dx * dist, y, player.getBlockZ() + dz * dist);
        if (!isInsideBounds(b, p) || !level.isLoaded(p) || isSkipped(p)) return false;
        return needsExcavation(level, p, level.getBlockState(p));
    }

    private static boolean isSkippedOrUnbreakableBlockingAhead(ClientLevel level, LocalPlayer player, LaneLeg leg) {
        BlockPos feetAhead = player.blockPosition().offset(leg.dirX(), 0, leg.dirZ());
        BlockPos headAhead = feetAhead.above();
        return isSolidSkippedOrUnbreakable(level, feetAhead) || isSolidSkippedOrUnbreakable(level, headAhead);
    }

    private static boolean isSolidSkippedOrUnbreakable(ClientLevel level, BlockPos p) {
        if (!level.isLoaded(p)) return false;
        if (!isSkipped(p) && !permanentlyUnbreakable.contains(p)) return false;
        BlockState st = level.getBlockState(p);
        return !st.isAir() && !st.canBeReplaced() && !st.getCollisionShape(level, p).isEmpty();
    }

    private static boolean isSafeStepAhead(ClientLevel level, LocalPlayer player, int dx, int dz) {
        return isSafeVectorAhead(level, player, dx, dz);
    }

    private static boolean isSafeVectorAhead(ClientLevel level, LocalPlayer player, double dx, double dz) {
        for (double probe : new double[]{0.45, 0.88}) {
            BlockPos f = BlockPos.containing(
                    player.getX() + dx * probe,
                    player.getY() + 0.1,
                    player.getZ() + dz * probe);
            if (!level.isLoaded(f)) return false;
            if (HumanNavigator.isUnsafeFluid(level, f) || HumanNavigator.isUnsafeFluid(level, f.above())
                    || HumanNavigator.isUnsafeFluid(level, f.below())) {
                return false;
            }
            if (!player.isInWater() && (HumanNavigator.isWaterFluid(level, f) || HumanNavigator.isWaterFluid(level, f.below()))) {
                return false;
            }
            if (f.equals(player.blockPosition())) continue;
            // Allow walking straight into a breakable block on our lane; block only deep drops (>= 2 air)
            if (HumanNavigator.isPassableBlock(level, f) && HumanNavigator.isPassableBlock(level, f.below())
                    && HumanNavigator.isPassableBlock(level, f.below(2))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNearDeepDrop(ClientLevel level, LocalPlayer player, int dx, int dz) {
        BlockPos ahead = player.blockPosition().offset(dx, 0, dz);
        return level.isLoaded(ahead.below()) && HumanNavigator.isPassableBlock(level, ahead.below())
                && level.isLoaded(ahead.below(2)) && HumanNavigator.isPassableBlock(level, ahead.below(2));
    }

    private static BlockPos findFirstLavaInColumn(ClientLevel level, BlockPos cell, BlockPos floor, BlockPos head) {
        if (HumanNavigator.isUnsafeFluid(level, cell)) return cell;
        if (HumanNavigator.isUnsafeFluid(level, head)) return head;
        if (HumanNavigator.isUnsafeFluid(level, floor)) return floor;
        if (HumanNavigator.isAdjacentToLava(level, cell)) {
            for (Direction d : Direction.values()) {
                BlockPos adj = cell.relative(d);
                if (HumanNavigator.isUnsafeFluid(level, adj)) return adj;
            }
        }
        return null;
    }

    private static boolean isSafeLayerBreakPos(int[] b, BlockPos hp, BlockState hs) {
        if (b == null || !isInsideBounds(b, hp)) return false;
        if (state == State.DROP_LAYER) {
            return hp.getY() >= dropTargetFloorY;
        }
        if (state == State.RETRY_DEFERRED) {
            return hp.equals(retryTargetPos);
        }
        if (activeFloorY != Integer.MIN_VALUE) {
            // CRITICAL: NEVER dig into the floor below activeFloorY while walking a layer!
            if (hp.getY() < activeFloorY) return false;
            if (activeTopY != Integer.MIN_VALUE && hp.getY() > activeTopY) {
                // Only allow 1 block above activeTopY if it's falling gravel/sand dropping into our face
                if (!(hp.getY() == activeTopY + 1 && hs.getBlock() instanceof FallingBlock)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isLiveCrosshairSafeToBreak(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        if (!ReachCheck.isLiveHitWithinReach(player, level, bhr, true)) {
            return false;
        }
        BlockPos hp = bhr.getBlockPos();
        int[] b = getDigBounds();
        BlockState hs = level.getBlockState(hp);
        if (!isSafeLayerBreakPos(b, hp, hs)) return false;
        if (isSkipped(hp) || permanentlyUnbreakable.contains(hp)) return false;
        if (!needsExcavation(level, hp, hs)) return false;
        if (HumanNavigator.isUnsafeFluid(level, hp) || HumanNavigator.isAdjacentToLava(level, hp)) return false;
        if (state != State.DROP_LAYER && hp.equals(player.blockPosition().below())) return false;
        return true;
    }

    private static boolean canSafelyDropAt(ClientLevel level, int x, int standY, int z, int targetFloorY) {
        for (int y = standY - 1; y >= targetFloorY; y--) {
            BlockPos p = new BlockPos(x, y, z);
            if (!level.isLoaded(p)) return false;
            if (permanentlyUnbreakable.contains(p)) return false;
            if (HumanNavigator.isUnsafeFluid(level, p) || HumanNavigator.isWaterFluid(level, p)
                    || HumanNavigator.isAdjacentToLava(level, p)) {
                return false;
            }
        }
        BlockPos support = new BlockPos(x, targetFloorY - 1, z);
        return level.isLoaded(support) && !HumanNavigator.isUnsafeFluid(level, support)
                && !HumanNavigator.isAdjacentToLava(level, support)
                && !HumanNavigator.isPassableBlock(level, support);
    }

    private static int findHighestRemainingY(ClientLevel level, int[] b) {
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int y = b[4]; y >= b[1]; y--) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    mp.set(x, y, z);
                    if (!level.isLoaded(mp) || isSkipped(mp)) continue;
                    if (needsExcavation(level, mp, level.getBlockState(mp))) {
                        return y;
                    }
                }
            }
        }
        return Integer.MIN_VALUE;
    }

    private static BlockPos findNearestRemainingBlock(ClientLevel level, int[] b, Vec3 from, boolean topBandOnly) {
        int minY = topBandOnly && activeFloorY != Integer.MIN_VALUE ? Math.max(b[1], activeFloorY) : b[1];
        int maxY = topBandOnly && activeTopY != Integer.MIN_VALUE ? Math.min(b[4], activeTopY) : b[4];
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int y = maxY; y >= minY; y--) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    mp.set(x, y, z);
                    if (!level.isLoaded(mp) || isSkipped(mp)) continue;
                    if (!needsExcavation(level, mp, level.getBlockState(mp))) continue;
                    double d = from.distanceToSqr(x + 0.5, y + 0.5, z + 0.5);
                    if (d < bestDist) {
                        bestDist = d;
                        best = mp.immutable();
                    }
                }
            }
        }
        return best;
    }

    private static void updateThoughtPreview() {
        thoughtPathTargets.clear();
        if (activeLeg != null) {
            thoughtPathTargets.add(new BlockPos(activeLeg.endX(), activeLeg.floorY(), activeLeg.endZ()));
        }
        int shown = 0;
        for (LaneLeg l : laneQueue) {
            thoughtPathTargets.add(new BlockPos(l.endX(), l.floorY(), l.endZ()));
            if (++shown >= 2) break;
        }
    }

    private static double alongProgress(double px, double pz, LaneLeg leg) {
        return (px - (leg.startX() + 0.5)) * leg.dirX() + (pz - (leg.startZ() + 0.5)) * leg.dirZ();
    }

    private static double signedCrossTrackError(double px, double pz, LaneLeg leg) {
        // Right-hand perpendicular vector (rx, rz) = (-dirZ, dirX):
        // Positive = player is to the RIGHT of desired centerline -> steer LEFT (-yaw) or A strafe (-1)
        double rx = -leg.dirZ();
        double rz = leg.dirX();
        return (px - (leg.startX() + 0.5)) * rx + (pz - (leg.startZ() + 0.5)) * rz;
    }

    private static float[] computeAngles(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
        return new float[]{yaw, Mth.clamp(pitch, -89.0f, 89.0f)};
    }

    private static int[] getDigBounds() {
        if (!diggingStandaloneQuarry && BlueprintManager.hasPlacement()) {
            Blueprint bp = BlueprintManager.getActiveBlueprint();
            BlockPos origin = BlueprintManager.getOrigin();
            Rotation rot = BlueprintManager.getRotation();
            if (bp == null || origin == null) return null;
            int rw = bp.rotatedWidth(rot);
            int rh = bp.height();
            int rl = bp.rotatedLength(rot);
            return new int[]{origin.getX(), origin.getY(), origin.getZ(),
                    origin.getX() + rw - 1, origin.getY() + rh - 1, origin.getZ() + rl - 1};
        }
        QuarryPlannerMath.QuarryBounds qb = getQuarryBoundsObj();
        if (qb == null) return null;
        return new int[]{qb.minX(), qb.minY(), qb.minZ(), qb.maxX(), qb.maxY(), qb.maxZ()};
    }

    private static boolean isInsideBounds(int[] b, BlockPos p) {
        return p.getX() >= b[0] && p.getX() <= b[3]
                && p.getY() >= b[1] && p.getY() <= b[4]
                && p.getZ() >= b[2] && p.getZ() <= b[5];
    }

    private static boolean needsExcavation(ClientLevel level, BlockPos pos, BlockState state) {
        if (state == null || state.isAir() || state.canBeReplaced()) return false;
        if (permanentlyUnbreakable.contains(pos)) return false;
        if (state.is(Blocks.BEDROCK) || state.is(Blocks.BARRIER) || state.is(Blocks.COMMAND_BLOCK)) return false;
        if (state.getDestroySpeed(level, pos) < 0.0f) return false;
        if (state.hasBlockEntity()) return false;
        return true;
    }

    private static boolean isSkipped(BlockPos pos) {
        Long until = skippedUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static void recomputeStats(ClientLevel level, boolean resetTotal) {
        statsDirty = false;
        lastStatsScanTick = localTick;
        int[] b = getDigBounds();
        if (level == null || b == null) {
            cachedRemainingDigBlocks = 0;
            if (resetTotal) cachedTotalDigBlocks = 0;
            return;
        }
        int rem = 0;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int y = b[1]; y <= b[4]; y++) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    mp.set(x, y, z);
                    if (!level.isLoaded(mp)) continue;
                    if (needsExcavation(level, mp, level.getBlockState(mp))) {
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

    private static void pressLmb(Minecraft mc) {
        if (mc == null || mc.options == null) return;
        if (!holdingLmb) {
            // Rising edge: send one real keyAttack click so vanilla startAttack() fires cleanly
            if (ClickArbiter.tryAcquireClick(ClickArbiter.Source.AUTO_DIG, "digPress")) {
                KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyAttack));
            }
        }
        mc.options.keyAttack.setDown(true);
        holdingLmb = true;
    }

    private static void releaseLmb(Minecraft mc) {
        if (holdingLmb) {
            holdingLmb = false;
            HumanPlacer.releaseAttackKey(mc);
        } else if (mc != null && mc.options != null) {
            mc.options.keyAttack.setDown(false);
        }
        miningBlockPos = null;
        miningTicksOnBlock = 0;
    }

    private static void releaseMoveKeys(Minecraft mc) {
        if (mc == null || mc.options == null || HumanNavigator.isMoving()) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(false);
    }

    private static void pauseWithNotice(Minecraft mc, String message) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        HumanNavigator.stop(mc);
        SleekClient.setPaused(true);
        notifyOverlay(mc, message);
    }

    private static void notifyOverlay(Minecraft mc, String msg) {
        if (mc != null && mc.gui != null && mc.gui.hud != null) {
            mc.gui.hud.setOverlayMessage(Component.literal(msg), false);
        }
    }

    private static int randomRange(int min, int maxInclusive) {
        if (maxInclusive <= min) return min;
        return min + RNG.nextInt(maxInclusive - min + 1);
    }
}
