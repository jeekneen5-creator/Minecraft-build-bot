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
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Clean, recording-calibrated inward perimeter-spiral excavator.
 *
 * <p>Built directly around real recorded human clearing behavior:
 * <ul>
 *   <li>Continuous W + LMB straight-lane clearing (~93% W hold, minimal A/D nudges)</li>
 *   <li>Steady comfortable downward pitch (~27-40 deg) clearing 2-high layers smoothly with natural drift</li>
 *   <li>Variable bell-curve 90 deg corner turns (5-13 ticks, asymmetric peaks, natural overshoot &amp; settle)</li>
 *   <li>Simple variable corner drop-downs between layers</li>
 *   <li>Full terrain &amp; hazard handling: lava plugging, water blocking/surfacing, cave-hole bridging,
 *       deep drop avoidance, falling gravel/sand clearing, and A* fallback across disconnected pockets</li>
 * </ul>
 * Intentionally varies timing, pitch, overshoot, lane offset, spiral direction, and brief pauses
 * so consecutive passes never look mechanical or identical.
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
        WALK_TO_POINT,
        CORNER_TURN,
        STRAIGHT_LANE,
        DROP_LAYER,
        HAZARD_PATCH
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

    // Variable human-like motion parameters (re-sampled per leg / turn / drop)
    private static long localTick = 0L;
    private static int pauseTicks = 0;
    private static int strafeNudgeTicks = 0;
    private static int strafeNudgeDir = 0; // -1 left (A), +1 right (D)
    private static int blocksBrokenInRun = 0;
    private static int nextPauseAtBlocks = 42;
    private static int nextDriftChangeTick = 0;
    private static float legBasePitch = 32.0f;
    private static float currentTargetPitch = 32.0f;
    private static double laneCrossBias = 0.0;
    private static float yawDriftDeg = 0.0f;
    private static float pitchDriftDeg = 0.0f;
    private static int tickStillCooldown = 0;
    private static int legZeroWorkTicks = 0;
    private static boolean holdingLmb = false;
    private static int toolSwapWaitTicks = 0;
    private static int pendingToolSlot = -1;
    private static int lastSelectedToolSlot = -1;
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
    private static boolean turnHoldW = false;

    // Drop-down state
    private static int dropTargetFloorY = Integer.MIN_VALUE;
    private static int dropTicks = 0;
    private static float dropLookPitch = 78.0f;
    private static boolean dropRaisedPitch = false;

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

        spiralClockwise = RNG.nextBoolean();
        layersCompleted = 0;
        legsCompleted = 0;
        blocksBrokenInRun = 0;
        nextPauseAtBlocks = randomRange(28, 74);
        pauseTicks = randomRange(2, 6);
        strafeNudgeTicks = 0;
        strafeNudgeDir = 0;
        sneakHoldTicks = 0;
        pendingToolSlot = -1;
        toolSwapWaitTicks = 0;
        wrongToolHoldTicks = 0;
        lastSelectedToolSlot = mc.player.getInventory().getSelectedSlot();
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
            pauseTicks = randomRange(3, 8);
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

        // Unexpected screen open (e.g. accidental chest/anvil) — pause gently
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
            if (cachedRemainingDigBlocks <= 0) {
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
                lastSelectedToolSlot = pendingToolSlot;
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

        // If player is in lava right now, immediately try to jump/back out and pause if hurt
        if (player.isInLava()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            mc.options.keyDown.setDown(true);
            mc.options.keyJump.setDown(true);
            pauseWithNotice(mc, "§c[Sleek] Digger paused — player in lava!");
            return;
        }

        // Prune expired skipped positions
        if ((localTick & 31L) == 0L && !skippedUntilTick.isEmpty()) {
            skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        }

        // Anti-stall guard (progress tracked by position OR remaining blocks)
        if (state != State.HAZARD_PATCH && state != State.WALK_TO_POINT
                && localTick - lastProgressTick >= 75L) {
            if (lastProgressPos != null && player.position().distanceToSqr(lastProgressPos) < 0.16) {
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
            case WALK_TO_POINT -> tickWalkToPoint(mc, player, level);
            case CORNER_TURN -> tickCornerTurn(mc, player, level);
            case STRAIGHT_LANE -> tickStraightLane(mc, player, level, cfg);
            case DROP_LAYER -> tickDropLayer(mc, player, level);
            case HAZARD_PATCH -> tickHazardPatch(mc, player, level);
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
                beginLeg(mc, player, level, next);
                return;
            }
        }

        // Otherwise locate highest remaining Y inside bounds
        int topY = findHighestRemainingY(level, b);
        if (topY == Integer.MIN_VALUE) {
            recomputeStats(level, false);
            if (cachedRemainingDigBlocks <= 0) {
                finishDigging(mc);
            } else {
                // Only skipped/unreachable blocks left — clear skips once or walk to one
                if (layerSkipCount++ < 3) {
                    skippedUntilTick.clear();
                    pauseTicks = randomRange(4, 9);
                } else {
                    pauseWithNotice(mc, "§e[Sleek] Digger paused — remaining blocks unreachable");
                }
            }
            return;
        }

        // Build a 2-block-high layer band (matching real recording: feetY + headY cleared together!)
        int bandFloorY = Math.max(b[1], topY - 1);
        int bandTopY = topY;

        // If player is above this band, do a clean corner drop-down first (when directly over solid rock)
        int feetY = player.getBlockY();
        if (feetY > bandFloorY) {
            if (canSafelyDropHere(level, player, bandFloorY)) {
                beginDropLayer(mc, player, bandFloorY);
                return;
            }
            BlockPos dropSpot = findSafeDropSpot(level, player, b, bandTopY, bandFloorY);
            if (dropSpot != null) {
                if (HumanNavigator.navigateTo(level, player, dropSpot)) {
                    walkingForTarget = dropSpot;
                    activeFloorY = bandFloorY;
                    activeTopY = bandTopY;
                    state = State.WALK_TO_POINT;
                    statusText = "TO DROP CORNER";
                    return;
                }
            }
            // Fall back to starting right on player's reachable spot
            bandFloorY = Math.max(b[1], Math.min(bandFloorY, feetY - 1));
        }

        // Occasionally flip CW/CCW across layers so movement isn't robotic
        if (layersCompleted > 0 && RNG.nextDouble() < 0.28) {
            spiralClockwise = !spiralClockwise;
        }
        activeFloorY = bandFloorY;
        activeTopY = bandTopY;
        buildInwardSpiral(b, bandFloorY, bandTopY, player, level, cfg.dig3x3Mode);
        layersCompleted++;
        updateThoughtPreview(b);

        if (laneQueue.isEmpty()) {
            BlockPos fallback = findNearestRemainingBlock(level, b, player.position(), true);
            if (fallback != null) {
                navigateToBlock(mc, player, level, fallback);
            } else {
                pauseWithNotice(mc, "§e[Sleek] Digger paused — no diggable lane found");
            }
            return;
        }

        // Take the first leg with actual work
        while (!laneQueue.isEmpty()) {
            LaneLeg first = laneQueue.pollFirst();
            if (legHasRemainingBlocks(level, b, first)) {
                beginLeg(mc, player, level, first);
                return;
            }
        }
        statusText = "PLANNING LAYER";
    }

    private static void buildInwardSpiral(int[] b, int floorY, int topY, LocalPlayer player, ClientLevel level, boolean use3x3) {
        laneQueue.clear();
        int step = use3x3 ? 3 : 1;
        int minX = b[0];
        int maxX = b[3];
        int minZ = b[2];
        int maxZ = b[5];

        // Choose nearest corner to player (with rare adjacent corner variation)
        int[][] corners = {
                {minX, minZ},
                {maxX, minZ},
                {maxX, maxZ},
                {minX, maxZ}
        };
        int startCorner = 0;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            double d = Math.hypot(player.getX() - (corners[i][0] + 0.5), player.getZ() - (corners[i][1] + 0.5));
            if (d < bestDist) {
                bestDist = d;
                startCorner = i;
            }
        }

        int ring = 0;
        while (minX <= maxX && minZ <= maxZ && ring < 64) {
            int[][] rCorners = {
                    {minX, minZ}, // 0 NW
                    {maxX, minZ}, // 1 NE
                    {maxX, maxZ}, // 2 SE
                    {minX, maxZ}  // 3 SW
            };
            if (minX == maxX && minZ == maxZ) {
                laneQueue.addLast(new LaneLeg(minX, minZ, minX, minZ, 0, 1, floorY, topY));
                break;
            }
            if (minX == maxX) {
                boolean goSouth = player.getZ() <= (minZ + maxZ) * 0.5;
                int sz = goSouth ? minZ : maxZ;
                int ez = goSouth ? maxZ : minZ;
                laneQueue.addLast(new LaneLeg(minX, sz, minX, ez, 0, goSouth ? 1 : -1, floorY, topY));
                break;
            }
            if (minZ == maxZ) {
                boolean goEast = player.getX() <= (minX + maxX) * 0.5;
                int sx = goEast ? minX : maxX;
                int ex = goEast ? maxX : minX;
                laneQueue.addLast(new LaneLeg(sx, minZ, ex, minZ, goEast ? 1 : -1, 0, floorY, topY));
                break;
            }

            int dir = spiralClockwise ? 1 : -1;
            int idx = startCorner % 4;
            for (int e = 0; e < 4; e++) {
                int nextIdx = Math.floorMod(idx + dir, 4);
                int sx = rCorners[idx][0];
                int sz = rCorners[idx][1];
                int ex = rCorners[nextIdx][0];
                int ez = rCorners[nextIdx][1];
                int dx = Integer.signum(ex - sx);
                int dz = Integer.signum(ez - sz);
                if (dx != 0 || dz != 0) {
                    laneQueue.addLast(new LaneLeg(sx, sz, ex, ez, dx, dz, floorY, topY));
                }
                idx = nextIdx;
            }

            minX += step;
            maxX -= step;
            minZ += step;
            maxZ -= step;
            ring++;
        }
    }

    private static void beginLeg(Minecraft mc, LocalPlayer player, ClientLevel level, LaneLeg leg) {
        activeLeg = leg;
        legsCompleted++;
        legZeroWorkTicks = 0;
        caveAirTicks = 0;
        activeTargetPos = findNextBlockOnLeg(level, leg, player);
        updateThoughtPreview(getDigBounds());

        // Per-leg variable human-like pitch & slight lane bias (never identical every leg!)
        legBasePitch = sampleHumanLanePitch(level, leg, player);
        currentTargetPitch = legBasePitch;
        laneCrossBias = (RNG.nextDouble() - 0.5) * 0.24; // subtle ±0.12 block drift off exact centerline
        yawDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.4);
        pitchDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.2);
        nextDriftChangeTick = (int) (localTick + randomRange(14, 42));

        // If we're far from the start of the leg (> 3.2 blocks sideways or far along), walk there first
        double distToStart = Math.hypot(player.getX() - (leg.startX() + 0.5), player.getZ() - (leg.startZ() + 0.5));
        double crossErr = Math.abs(signedCrossTrackError(player.getX(), player.getZ(), leg));
        double along = alongProgress(player.getX(), player.getZ(), leg);
        boolean alignedOnLane = crossErr <= 1.25 && along >= -1.5 && along <= leg.length() + 1.0;

        if (!alignedOnLane && distToStart > 2.6) {
            BlockPos standGoal = findApproachStandPos(level, leg);
            if (standGoal != null && HumanNavigator.navigateTo(level, player, standGoal)) {
                walkingForTarget = activeTargetPos != null ? activeTargetPos : standGoal;
                state = State.WALK_TO_POINT;
                statusText = "WALKING TO LANE";
                releaseLmb(mc);
                releaseMoveKeys(mc);
                return;
            }
        }

        // Smooth variable ~7-tick bell-curve turn toward this leg's cardinal direction if needed
        float targetYaw = leg.cardinalYaw() + yawDriftDeg;
        float yawDiff = Math.abs(Mth.wrapDegrees(targetYaw - player.getYRot()));
        if (yawDiff > 10.0f) {
            boolean keepDigging = holdingLmb && yawDiff < 115.0f && isLiveCrosshairSafeToBreak(mc, player, level);
            boolean keepW = yawDiff < 70.0f && isSafeStepAhead(level, player, leg.dirX(), leg.dirZ());
            startCornerTurn(player, targetYaw, currentTargetPitch, State.STRAIGHT_LANE, keepDigging, keepW);
        } else {
            state = State.STRAIGHT_LANE;
            statusText = "MINING LANE";
        }
    }

    // ---------------- State: CORNER_TURN (variable ~7-tick bell curve + natural overshoot) ----------------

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
        if (r < 0.16) baseDur = randomRange(5, 6);        // snappy flick
        else if (r < 0.78) baseDur = randomRange(6, 9);   // typical human 90° turn
        else baseDur = randomRange(9, 13);                // relaxed/wider turn
        if (mag < 35.0f) baseDur = Math.max(4, baseDur - 2);
        else if (mag > 125.0f) baseDur = Math.min(15, baseDur + 2);
        turnDurationTicks = baseDur;

        // Asymmetric peak timing (matches recorded peak occurring between +1t and +6t)
        turnSkewExp = 0.68 + RNG.nextDouble() * 0.44;

        // Natural overshoot (~62% of turns >= 40°, like recorded 1268° -> 1359° -> 1349°)
        if (mag >= 40.0f && RNG.nextDouble() < 0.62) {
            float sign = Math.signum(turnDeltaYaw);
            float scale = Math.min(1.25f, mag / 90.0f);
            turnOvershootDeg = sign * (float) ((2.2 + RNG.nextDouble() * 7.2) * scale);
            turnSettleTicks = randomRange(2, 5);
        } else if (mag >= 40.0f && RNG.nextDouble() < 0.35) {
            // Occasional slight undershoot then lazy finish
            float sign = Math.signum(turnDeltaYaw);
            turnOvershootDeg = -sign * (float) (1.5 + RNG.nextDouble() * 3.8);
            turnSettleTicks = randomRange(2, 4);
        } else {
            turnOvershootDeg = 0.0f;
            turnSettleTicks = 0;
        }

        state = State.CORNER_TURN;
        statusText = "TURNING";
    }

    private static void tickCornerTurn(Minecraft mc, LocalPlayer player, ClientLevel level) {
        turnElapsedTicks++;

        // Keep LMB held cleanly across corners only when crosshair is safe inside bounds
        if (turnHoldLmb && isLiveCrosshairSafeToBreak(mc, player, level)) {
            pressLmb(mc);
        } else {
            releaseLmb(mc);
        }

        // Light forward momentum on shallow turns if footing is safe (never walk off a ledge mid-turn)
        if (turnHoldW && activeLeg != null && isSafeStepAhead(level, player, activeLeg.dirX(), activeLeg.dirZ())) {
            mc.options.keyUp.setDown(true);
        } else {
            mc.options.keyUp.setDown(false);
        }

        float desiredYaw;
        float desiredPitch;
        if (turnElapsedTicks <= turnDurationTicks) {
            double u = Math.min(1.0, (double) turnElapsedTicks / Math.max(1, turnDurationTicks));
            double t = Math.pow(u, turnSkewExp);
            // Smooth quintic bell curve (zero snap at start/end, brisk peak in middle)
            double s = t * t * t * (10.0 + t * (-15.0 + 6.0 * t));
            float peakTargetYaw = turnDeltaYaw + turnOvershootDeg;
            // Subtle coupled pitch bow (small natural wrist arc during horizontal turn)
            double bow = Math.sin(u * Math.PI) * ((RNG.nextDouble() - 0.5) * 1.6);
            desiredYaw = turnStartYaw + (float) (peakTargetYaw * s);
            desiredPitch = Mth.clamp(turnStartPitch + (float) (turnDeltaPitch * s + bow), -89.0f, 89.0f);
        } else if (turnSettleTicks > 0 && turnElapsedTicks <= turnDurationTicks + turnSettleTicks) {
            double u = (double) (turnElapsedTicks - turnDurationTicks) / Math.max(1, turnSettleTicks);
            double s = u * u * (3.0 - 2.0 * u);
            float fromYaw = turnStartYaw + turnDeltaYaw + turnOvershootDeg;
            desiredYaw = fromYaw + (float) (-turnOvershootDeg * s);
            desiredPitch = Mth.clamp(turnGoalPitch + (float) ((RNG.nextDouble() - 0.5) * 0.25), -89.0f, 89.0f);
        } else {
            state = turnNextState;
            // Variable brief settle or immediate flow straight into digging (matches recording)
            if (RNG.nextDouble() < 0.22) {
                pauseTicks = randomRange(1, 3);
            }
            return;
        }

        HumanLookController.applyQuantizedRotation(player, desiredYaw, desiredPitch);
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

        // Check if we fell below the active floor (into a cave/pit!)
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

        // 1. Scan immediately ahead for LAVA / WATER / HOLES (before stepping or swinging!)
        if (patchCooldownTicks <= 0 && tryStartHazardPatchAhead(mc, player, level, b, activeLeg)) {
            return;
        }

        // 2. Check if this leg is finished (past end coord or no remaining blocks ahead on this leg)
        double along = alongProgress(player.getX(), player.getZ(), activeLeg);
        activeTargetPos = findNextBlockOnLeg(level, activeLeg, player);
        boolean pastEnd = along >= activeLeg.length() - 0.22;
        if ((pastEnd && activeTargetPos == null) || legZeroWorkTicks > 36) {
            finishCurrentLeg(mc, player, level, b);
            return;
        }

        // 3. Occasional natural human micro-break after long continuous W+LMB stretches
        if (cfg.pauseChance > 0.02f && blocksBrokenInRun >= nextPauseAtBlocks) {
            nextPauseAtBlocks = blocksBrokenInRun + randomRange(30, 88);
            releaseLmb(mc);
            if (RNG.nextDouble() < 0.35) {
                releaseMoveKeys(mc);
                pauseTicks = randomRange(6, 22); // brief natural breath / hand adjust
            } else {
                pauseTicks = randomRange(1, 4); // tiny LMB lift without stopping
            }
            return;
        }

        // 4. Slow natural camera drift refresh (keeps ~55% of ticks completely dead still!)
        if (localTick >= nextDriftChangeTick) {
            nextDriftChangeTick = (int) (localTick + randomRange(14, 46));
            yawDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 1.5);
            pitchDriftDeg = (float) ((RNG.nextDouble() - 0.5) * 2.4);
            laneCrossBias = (RNG.nextDouble() - 0.5) * 0.26;
        }

        // 5. Adaptive pitch based on what's actually in front of you (wall vs 1-high vs head-only vs cave air!)
        boolean hasFeetBlk = hasSolidAhead(level, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY);
        boolean hasHeadBlk = activeTopY > activeFloorY
                && hasSolidAhead(level, player, activeLeg.dirX(), activeLeg.dirZ(), activeFloorY + 1);
        float wantedPitch;
        if (!hasFeetBlk && !hasHeadBlk) {
            // Walking across open cave air inside the bounds — lift gaze slightly toward horizon
            caveAirTicks++;
            wantedPitch = Mth.clamp(16.0f + pitchDriftDeg * 1.6f, 9.0f, 25.0f);
        } else {
            caveAirTicks = 0;
            if (hasFeetBlk && !hasHeadBlk) {
                wantedPitch = Mth.clamp(Math.max(legBasePitch, 35.0f) + pitchDriftDeg, 30.0f, 44.0f);
            } else if (!hasFeetBlk) {
                wantedPitch = Mth.clamp(Math.min(legBasePitch, 25.0f) + pitchDriftDeg, 16.0f, 29.0f);
            } else {
                // Both feet + head blocks ahead — hold your steady ~32° seam pitch so one sweep clears both!
                wantedPitch = Mth.clamp(legBasePitch + pitchDriftDeg, 25.0f, 41.0f);
            }
        }
        currentTargetPitch = Mth.lerp(0.18f, currentTargetPitch, wantedPitch);

        // 6. Gentle centerline steering (crossErr > 0 means player is to the RIGHT, so steer LEFT = -yaw / A)
        double crossErr = signedCrossTrackError(player.getX(), player.getZ(), activeLeg) - laneCrossBias;
        float steerYaw = (float) Mth.clamp(-crossErr * 10.0, -9.0, 9.0);
        float desiredYaw = activeLeg.cardinalYaw() + yawDriftDeg + steerYaw;
        float dYaw = Mth.wrapDegrees(desiredYaw - player.getYRot());
        float dPitch = currentTargetPitch - player.getXRot();

        // Keep mouse completely dead-still on most ticks (just like the recording's 55.1% still ticks!)
        boolean bigErr = Math.abs(dYaw) > 2.2f || Math.abs(dPitch) > 2.5f;
        if (tickStillCooldown > 0 && !bigErr) {
            tickStillCooldown--;
        } else if (Math.abs(dYaw) >= 0.16f || Math.abs(dPitch) >= 0.22f) {
            float stepScale = bigErr ? (0.34f + RNG.nextFloat() * 0.22f) : (0.18f + RNG.nextFloat() * 0.22f);
            float nextYaw = player.getYRot() + Mth.clamp(dYaw * stepScale, -6.5f, 6.5f);
            float nextPitch = Mth.clamp(player.getXRot() + Mth.clamp(dPitch * stepScale, -4.5f, 4.5f), -89.0f, 89.0f);
            HumanLookController.applyQuantizedRotation(player, nextYaw, nextPitch);
            if (!bigErr && RNG.nextDouble() < 0.58) {
                tickStillCooldown = randomRange(1, 5);
            }
        }

        // 7. Continuous safe W movement (drop/hole/lava/water checked every tick)
        boolean safeForward = isSafeStepAhead(level, player, activeLeg.dirX(), activeLeg.dirZ());
        boolean ledgeNear = isNearDeepDrop(level, player, activeLeg.dirX(), activeLeg.dirZ());
        if (safeForward) {
            mc.options.keyUp.setDown(true);
            mc.options.keyDown.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(ledgeNear);
            mc.options.keyJump.setDown(player.isInWater() && player.isUnderWater());
            // Rare tiny A/D correction only if far off the lane centerline
            if (strafeNudgeTicks > 0) {
                strafeNudgeTicks--;
                mc.options.keyLeft.setDown(strafeNudgeDir < 0);
                mc.options.keyRight.setDown(strafeNudgeDir > 0);
            } else if (Math.abs(crossErr) > 0.42 && RNG.nextDouble() < 0.25) {
                strafeNudgeDir = crossErr > 0 ? -1 : 1;
                strafeNudgeTicks = randomRange(1, 3);
                mc.options.keyLeft.setDown(strafeNudgeDir < 0);
                mc.options.keyRight.setDown(strafeNudgeDir > 0);
            } else {
                mc.options.keyLeft.setDown(false);
                mc.options.keyRight.setDown(false);
            }
        } else {
            // Stop forward walking safely at cliff/hole/lava/water edge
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
            if (isInsideBounds(b, hp) && needsExcavation(level, hp, hs)) {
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
                    lastSelectedToolSlot = curSlot;
                }
            }
        }

        // 9. Hold LMB continuously whenever crosshair is safe inside bounds (or sweeping air toward next block!)
        boolean safeAttack = isLiveCrosshairSafeToBreak(mc, player, level);
        boolean crossingOpenCave = !hasFeetBlk && !hasHeadBlk && safeForward && activeTargetPos != null;
        if (safeAttack) {
            pressLmb(mc);
            legZeroWorkTicks = 0;
            statusText = caveAirTicks > 4 ? "CROSSING CAVE" : "MINING LANE";
        } else if (mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS) {
            // Brief air gap mid-walk keeps natural continuous hold only if a target sits just ahead
            if (activeTargetPos != null && holdingLmb) {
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
            releaseLmb(mc);
            if (!crossingOpenCave) {
                legZeroWorkTicks++;
            }
        }
    }

    private static void finishCurrentLeg(Minecraft mc, LocalPlayer player, ClientLevel level, int[] b) {
        // Pull next non-empty leg in the inward spiral
        LaneLeg nextLeg = null;
        while (!laneQueue.isEmpty()) {
            LaneLeg cand = laneQueue.pollFirst();
            if (legHasRemainingBlocks(level, b, cand)) {
                nextLeg = cand;
                break;
            }
        }
        if (nextLeg == null) {
            // Layer complete! Optional tiny human beat before looking for next layer / drop
            if (RNG.nextDouble() < 0.45) {
                pauseTicks = randomRange(2, 8);
            }
            activeLeg = null;
            state = State.PLAN_LAYER;
            return;
        }
        // Small varied pause rarely on inner-ring turns
        if (legsCompleted > 0 && (legsCompleted % 4 == 0) && RNG.nextDouble() < 0.25) {
            pauseTicks = randomRange(2, 7);
        }
        beginLeg(mc, player, level, nextLeg);
    }

    // ---------------- State: DROP_LAYER (simple variable corner drop-down) ----------------

    private static void beginDropLayer(Minecraft mc, LocalPlayer player, int targetFloorY) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        dropTargetFloorY = targetFloorY;
        dropTicks = 0;
        dropRaisedPitch = false;
        // Varied downward pitch (matches recording's 52°..90° drop looks — never always exact 90°!)
        dropLookPitch = (float) (58.0 + RNG.nextDouble() * 30.0);
        float targetYaw = player.getYRot() + (float) ((RNG.nextDouble() - 0.5) * 14.0);
        state = State.DROP_LAYER;
        statusText = "DROPPING LAYER";
        startCornerTurn(player, targetYaw, dropLookPitch, State.DROP_LAYER, false, false);
    }

    private static void tickDropLayer(Minecraft mc, LocalPlayer player, ClientLevel level) {
        dropTicks++;
        releaseMoveKeys(mc);

        // Safety abort if lava/water suddenly appears below
        BlockPos below = player.blockPosition().below();
        if (HumanNavigator.isUnsafeFluid(level, below) || HumanNavigator.isAdjacentToLava(level, below)) {
            releaseLmb(mc);
            skippedUntilTick.put(below, localTick + 200L);
            state = State.PLAN_LAYER;
            return;
        }

        // Done dropping once player reaches the target floor!
        if (player.getBlockY() <= dropTargetFloorY && player.onGround()) {
            releaseLmb(mc);
            if (!dropRaisedPitch) {
                dropRaisedPitch = true;
                float liftPitch = (float) (28.0 + RNG.nextDouble() * 10.0);
                float nextYaw = player.getYRot() + (float) ((RNG.nextDouble() - 0.5) * 18.0);
                if (RNG.nextDouble() < 0.35) {
                    pauseTicks = randomRange(1, 5);
                }
                startCornerTurn(player, nextYaw, liftPitch, State.PLAN_LAYER, false, false);
                return;
            }
            state = State.PLAN_LAYER;
            return;
        }

        if (dropTicks > 80) {
            releaseLmb(mc);
            state = State.PLAN_LAYER;
            return;
        }

        // Ensure pitch stays down and hold LMB on block directly underfoot inside bounds
        if (Math.abs(player.getXRot() - dropLookPitch) > 6.0f) {
            HumanLookController.applyQuantizedRotation(player, player.getYRot(), dropLookPitch);
        }

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            int[] b = getDigBounds();
            BlockState hs = level.getBlockState(hp);
            if (b != null && isInsideBounds(b, hp) && needsExcavation(level, hp, hs)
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
                return;
            }
        }
        releaseLmb(mc);
    }

    // ---------------- State: HAZARD_PATCH (Lava, Water, Cave Floor Gaps) ----------------

    private static boolean tryStartHazardPatchAhead(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                    int[] b, LaneLeg leg) {
        if (player.hasInfiniteMaterials()) {
            // Even in creative, don't walk straight into lava
            BlockPos aheadFeet = player.blockPosition().offset(leg.dirX(), 0, leg.dirZ());
            if (HumanNavigator.isUnsafeFluid(level, aheadFeet) || HumanNavigator.isUnsafeFluid(level, aheadFeet.below())) {
                skippedUntilTick.put(aheadFeet, localTick + 160L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }
        }

        Item plugItem = SurvivalSupplyManager.findUsablePlugSolidItem(player, true);
        BlockPos feet = player.blockPosition();

        // Check 1..2 blocks ahead along lane for exposed lava / water / floor hole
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
                // No plug block or unreachable — safely skip this leg!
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
            if (waterPos != null) {
                if (plugItem != null && beginPatch(mc, player, level, PatchKind.WATER, waterPos, plugItem)) {
                    return true;
                }
                releaseLmb(mc);
                releaseMoveKeys(mc);
                skippedUntilTick.put(waterPos, localTick + 200L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }

            // Priority 3: Dry cave hole in the floor directly ahead (bridge it if we have throwaway blocks!)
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
                    // No blocks to bridge: sneak-stop and detour/skip leg cleanly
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
        // Find a solid neighbor face that places a block into targetPos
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
        // Exit early if the hazard/hole is already plugged by a solid block
        if (level.isLoaded(patchHazardPos)) {
            BlockState hzState = level.getBlockState(patchHazardPos);
            if (!hzState.isAir() && !hzState.canBeReplaced()
                    && !HumanNavigator.isUnsafeFluid(level, patchHazardPos)
                    && !HumanNavigator.isWaterFluid(level, patchHazardPos)) {
                finishPatch(mc);
                return;
            }
        }

        // Pull the plug/bridge block into hotbar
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
                pauseTicks = randomRange(2, 5);
                finishPatch(mc);
                return;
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

    // ---------------- State: WALK_TO_POINT ----------------

    private static void tickWalkToPoint(Minecraft mc, LocalPlayer player, ClientLevel level) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        boolean done = HumanNavigator.tick(mc);
        if (!done) return;

        boolean failed = HumanNavigator.didLastWalkFail();
        BlockPos goal = walkingForTarget;
        walkingForTarget = null;
        if (failed && goal != null) {
            skippedUntilTick.put(goal, localTick + randomRange(100, 200));
            stallStrikes++;
        } else {
            stallStrikes = 0;
        }
        pauseTicks = randomRange(1, 4);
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

    // ---------------- Helpers: Targeting, Safety & Variation ----------------

    private static void finishDigging(Minecraft mc) {
        boolean shouldBuild = !diggingStandaloneQuarry && chainToBuild;
        boolean wasQuarry = diggingStandaloneQuarry;
        stop();
        if (shouldBuild) {
            notifyOverlay(mc, "§a[Sleek] Area cleared — starting build!");
            HumanPlacer.start();
        } else if (wasQuarry) {
            notifyOverlay(mc, "§a[Sleek] Quarry cleared!");
        } else {
            notifyOverlay(mc, "§a[Sleek] Build area cleared!");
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
            skippedUntilTick.put(activeTargetPos, localTick + randomRange(80, 160));
            activeTargetPos = null;
        }
        if (stallStrikes >= 4) {
            skippedUntilTick.clear();
            stallStrikes = 0;
            activeLeg = null;
            state = State.PLAN_LAYER;
            pauseTicks = randomRange(4, 9);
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
        // Pick an adjacent passable stand spot around target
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
        // Try standing right on top of target
        if (HumanNavigator.navigateTo(level, player, target.above())) {
            walkingForTarget = target;
            state = State.WALK_TO_POINT;
            statusText = "REPOSITIONING";
            return;
        }
        skippedUntilTick.put(target, localTick + randomRange(100, 180));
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

    private static float sampleHumanLanePitch(ClientLevel level, LaneLeg leg, LocalPlayer player) {
        // Sample comfortably around the user's real recorded distribution (26°–41°, median 31.8°)
        float base = (float) (27.5 + RNG.nextDouble() * 11.0);
        if (leg.topY() <= leg.floorY()) {
            base += (float) (3.0 + RNG.nextDouble() * 4.0);
        }
        return Mth.clamp(base, 25.0f, 42.0f);
    }

    private static boolean legHasRemainingBlocks(ClientLevel level, int[] b, LaneLeg leg) {
        int steps = leg.length();
        for (int i = 0; i <= steps; i++) {
            int x = leg.startX() + leg.dirX() * i;
            int z = leg.startZ() + leg.dirZ() * i;
            for (int y = leg.floorY(); y <= leg.topY(); y++) {
                BlockPos p = new BlockPos(x, y, z);
                if (!isInsideBounds(b, p) || !level.isLoaded(p)) continue;
                if (isSkipped(p)) continue;
                if (needsExcavation(level, p, level.getBlockState(p))) return true;
            }
        }
        return false;
    }

    private static BlockPos findNextBlockOnLeg(ClientLevel level, LaneLeg leg, LocalPlayer player) {
        int steps = leg.length();
        int[] b = getDigBounds();
        if (b == null) return null;
        double along = alongProgress(player.getX(), player.getZ(), leg);
        int startI = Math.max(0, (int) Math.floor(along) - 1);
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

    private static boolean hasSolidAhead(ClientLevel level, LocalPlayer player, int dx, int dz, int y) {
        for (int dist = 1; dist <= 2; dist++) {
            BlockPos p = new BlockPos(player.getBlockX() + dx * dist, y, player.getBlockZ() + dz * dist);
            if (!level.isLoaded(p)) continue;
            if (needsExcavation(level, p, level.getBlockState(p))) return true;
        }
        return false;
    }

    private static boolean isSafeStepAhead(ClientLevel level, LocalPlayer player, int dx, int dz) {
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

    private static boolean isLiveCrosshairSafeToBreak(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        if (!ReachCheck.isLiveHitWithinReach(player, level, bhr, true)) {
            return false;
        }
        BlockPos hp = bhr.getBlockPos();
        int[] b = getDigBounds();
        if (b == null || !isInsideBounds(b, hp)) return false;
        BlockState hs = level.getBlockState(hp);
        if (!needsExcavation(level, hp, hs)) return false;
        if (HumanNavigator.isUnsafeFluid(level, hp) || HumanNavigator.isAdjacentToLava(level, hp)) return false;
        // Never break straight out under our own feet unless we are in DROP_LAYER
        if (state != State.DROP_LAYER && hp.equals(player.blockPosition().below())) return false;
        return true;
    }

    private static boolean canSafelyDropHere(ClientLevel level, LocalPlayer player, int targetFloorY) {
        BlockPos feet = player.blockPosition();
        for (int y = feet.getY() - 1; y >= targetFloorY; y--) {
            BlockPos p = new BlockPos(feet.getX(), y, feet.getZ());
            if (!level.isLoaded(p)) return false;
            if (HumanNavigator.isUnsafeFluid(level, p) || HumanNavigator.isWaterFluid(level, p)
                    || HumanNavigator.isAdjacentToLava(level, p)) {
                return false;
            }
        }
        BlockPos support = new BlockPos(feet.getX(), targetFloorY - 1, feet.getZ());
        return level.isLoaded(support) && !HumanNavigator.isUnsafeFluid(level, support)
                && !HumanNavigator.isPassableBlock(level, support);
    }

    private static BlockPos findSafeDropSpot(ClientLevel level, LocalPlayer player, int[] b, int topY, int floorY) {
        int[][] corners = {{b[0], b[2]}, {b[3], b[2]}, {b[3], b[5]}, {b[0], b[5]}};
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int[] c : corners) {
            BlockPos p = new BlockPos(c[0], topY + 1, c[1]);
            BlockPos below = new BlockPos(c[0], floorY - 1, c[1]);
            if (!level.isLoaded(p) || !level.isLoaded(below)) continue;
            if (HumanNavigator.isUnsafeFluid(level, below) || HumanNavigator.isPassableBlock(level, below)) continue;
            double d = player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
            if (d < bestDist) {
                bestDist = d;
                best = p;
            }
        }
        return best;
    }

    private static BlockPos findApproachStandPos(ClientLevel level, LaneLeg leg) {
        BlockPos p = new BlockPos(leg.startX() - leg.dirX(), leg.floorY(), leg.startZ() - leg.dirZ());
        if (level.isLoaded(p) && HumanNavigator.isPassableBlock(level, p) && !HumanNavigator.isPassableBlock(level, p.below())) {
            return p;
        }
        return new BlockPos(leg.startX(), leg.floorY(), leg.startZ());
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

    private static void updateThoughtPreview(int[] b) {
        thoughtPathTargets.clear();
        if (activeLeg != null) {
            thoughtPathTargets.add(new BlockPos(activeLeg.endX(), activeLeg.floorY(), activeLeg.endZ()));
        }
        int shown = 0;
        for (LaneLeg l : laneQueue) {
            thoughtPathTargets.add(new BlockPos(l.startX(), l.floorY(), l.startZ()));
            if (++shown >= 2) break;
        }
    }

    private static double alongProgress(double px, double pz, LaneLeg leg) {
        return (px - (leg.startX() + 0.5)) * leg.dirX() + (pz - (leg.startZ() + 0.5)) * leg.dirZ();
    }

    private static double signedCrossTrackError(double px, double pz, LaneLeg leg) {
        // Right-hand perpendicular vector (rx, rz) = (-dirZ, dirX):
        // Positive = player is to the RIGHT of desired centerline, needs LEFT steer (-yaw) or A strafe (-1)
        double rx = -leg.dirZ();
        double rz = leg.dirX();
        return (px - (leg.startX() + 0.5)) * rx + (pz - (leg.startZ() + 0.5)) * rz;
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
        if (mc != null && mc.options != null) {
            mc.options.keyAttack.setDown(true);
            holdingLmb = true;
        }
    }

    private static void releaseLmb(Minecraft mc) {
        if (holdingLmb) {
            holdingLmb = false;
            HumanPlacer.releaseAttackKey(mc);
        } else if (mc != null && mc.options != null) {
            mc.options.keyAttack.setDown(false);
        }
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
