package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.StationaryGate;
import com.sleek.survival.SurvivalSupplyManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SculkSensorBlock;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;

public final class ScaffoldController {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final double EYE_HEIGHT = 1.62;
    private static final int MAX_TOWER_HEIGHT = 64;
    private static final long PLANNER_BUDGET_NANOS = 7_500_000L;

    public enum Phase {
        IDLE,
        WALK_TO_BASE,
        PLACE_BASE,
        STACK_UP,
        ENTER_AND_CLIMB,
        EXTEND_BRIDGE,
        ON_TOWER,
        SUPPORT_ANCHOR,
        STEP_TO_EXIT,
        DESCEND,
        STEP_OFF,
        BREAK_BASE,
        COLLECT_DROPS,
        SHAFT_WALK_RIM,
        SHAFT_POUR_WATER,
        SHAFT_WAIT_WATER,
        SHAFT_STEP_IN,
        SHAFT_NERD_POLE,
        SHAFT_CLIMB_AND_SCOOP,
        SHAFT_EXIT_TOP,
        TEMP_SUPPORT_WALK,
        TEMP_SUPPORT_BUILD,
        TEMP_PILLAR_DESCEND,
        CLEANUP_TEMP_WALK,
        CLEANUP_TEMP_MINE,
        CLEANUP_TEMP_DROPS
    }

    public record HighTarget(BlockPos worldPos, BlockState expectedState) {}

    private record TowerKey(int x, int baseY, int standY, int z) {}

    private record ElevatedTowerGoal(BlockPos beside, int upperExtraNeeded, BlockPos targetPos) {}

    private record PlatformAccessPlan(BlockPos base, BlockPos beside, int standY, BlockPos exitSpot,
                                      BlockPos targetPos, Direction bridgeDir, BlockPos bridgeEnd, double score) {}

    @FunctionalInterface
    public interface EyePlacementValidator {
        Vec3 findPlaceHitFrom(Vec3 eyePos, BlockPos targetPos, BlockState expectedState);
    }

    @FunctionalInterface
    public interface VantageProvider {
        List<BlockPos> getVantagesFor(BlockPos targetPos, BlockState expectedState);
    }

    private static Phase phase = Phase.IDLE;
    private static BlockPos towerBase = null;
    private static BlockPos besideBase = null;
    private static int targetStandY = 0;

    private static boolean supportOnlyMode = false;
    private static boolean releaseAfterStack = false;
    private static BlockPos anchorTargetPos = null;
    private static int supportWaitTicks = 0;
    private static int workDoneOnCurrentTower = 0;

    private static Direction bridgeDir = null;
    private static BlockPos bridgeTargetPos = null;
    private static BlockPos bridgeStandPos = null;

    private static BlockPos escapeExitSpot = null;
    private static boolean selfTileEscape = false;
    private static int selfTileSneakPostTicks = 0;
    private static int selfTilePreSneakTarget = 1;
    private static int dropLookScanTicks = 0;
    private static Vec3 dropLastAimPos = null;
    private static double centerDriftX = 0.0;
    private static double centerDriftZ = 0.0;
    private static int centerDriftTicks = 0;
    private static int centerNudgeTicks = 0;
    private static int centerNudgeRestTicks = 0;
    private static boolean centerNudgeW = false, centerNudgeS = false, centerNudgeA = false, centerNudgeD = false;
    private static boolean steerPrevW = false, steerPrevS = false, steerPrevA = false, steerPrevD = false;
    private static int steerCoastTicks = 0;
    private static float steerDeadband = 8.5f;
    private static double waterBobOffset = 0.14;
    private static int waterBobTicks = 0;
    private static int tempPillarCrouchCooldown = 0;
    private static boolean tempPillarAllowCrouch = false;
    private static boolean breakAfterDescend = false;
    private static boolean reclaimAllMode = false;

    private static boolean shaftMode = false;
    private static BlockPos shaftTargetPos = null;
    private static BlockPos shaftRimSpot = null;
    private static int shaftRimY = 0;
    private static boolean shaftNeedsWater = false;
    private static BlockPos shaftWaterPos = null;
    private static BlockPos shaftWaterWallPos = null;
    private static Direction shaftWaterWallFace = null;
    private static boolean shaftJumpTriggered = false;
    private static int shaftJumpTicks = 0;

    private static final Set<BlockPos> placedTowerBases = new LinkedHashSet<>();
    private static final Map<BlockPos, Long> towerPlacedAtTick = new HashMap<>();

    private static final Map<TowerKey, Long> badTowerUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badColumnBaseUntilTick = new HashMap<>();
    private static final Map<BlockPos, Integer> recentColumnBreakCount = new HashMap<>();
    private static final Map<BlockPos, Long> badTowerTargetUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badAnchorUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badEscapeUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badRoofExitUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badCleanupUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badDescendUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badShaftTargetUntilTick = new HashMap<>();
    private static BlockPos protectedAnchorBase = null;
    private static long protectedAnchorUntilTick = -1000L;
    private static BlockPos lastRoofClimbBase = null;
    private static BlockPos lastRoofClimbExit = null;
    private static BlockPos lastRoofClimbTarget = null;
    private static int workDoneSinceRoofClimb = 0;
    private static boolean preserveTargetBlacklistOnBreak = false;
    private static long localTick = 0;
    private static long lastRegistryScanTick = -1000;

    private static int phaseTicks = 0;
    private static int clickCooldown = 0;
    private static int scaffoldStreakCount = 0;
    private static int nextScaffoldBreathAt = 6;
    private static int settleTicks = 0;
    private static int tempStackSettleTarget = 2;
    private static int baseSneakTicks = 0;
    private static boolean selfTileSneakCommitted = false;
    private static int stackNoHitTicks = 0;
    private static int lastStackTopY = Integer.MIN_VALUE;
    private static int stackStallTicks = 0;
    private static int quietDropTicks = 0;
    private static int breakRetryCount = 0;
    private static int lastRemainingAbove = 0;
    private static int unchangedAboveTicks = 0;
    private static int chainedBreakCount = 0;
    private static boolean aimStarted = false;
    private static BlockPos expectedHitBlock = null;
    private static Direction expectedHitFace = null;

    private static final List<ElevatedTowerGoal> lastElevatedTowerGoals = new ArrayList<>();
    private static final Map<Integer, Integer> itemChaseTicks = new HashMap<>();
    private static int chasingDropEntityId = -1;
    private static String lastPlannerDiag = "none";

    // Temporary solid support blocks (Cobblestone/spare stone + Pickaxe fallback/anchors)
    private static final Map<BlockPos, Item> placedTempSolidBlocks = new LinkedHashMap<>();
    private static final Map<BlockPos, Long> tempSolidPlacedAtTick = new HashMap<>();
    private static final Map<BlockPos, BlockPos> tempSolidOwnerTarget = new HashMap<>();
    private static final Map<BlockPos, Long> badTempTargetUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badTempCleanupUntilTick = new HashMap<>();
    private static final List<BlockPos> tempBuildQueue = new ArrayList<>();
    private static int tempBuildIdx = 0;
    private static Item tempActiveItem = Items.AIR;
    private static boolean tempSupportHandoffToAnchor = false;
    private static boolean tempPillarMode = false;
    private static int tempPillarJumpAttempts = 0;
    private static boolean tempPillarJumpInFlight = false;
    private static BlockPos protectedTempBlockPos = null;
    private static long protectedTempBlockUntilTick = -1000L;
    private static final Map<BlockPos, Long> protectedTempBlocks = new HashMap<>();
    private static final List<BlockPos> pendingTowerTempQueue = new ArrayList<>();
    private static Item pendingTowerTempItem = Items.AIR;
    private static BlockPos pendingTowerTempTarget = null;
    private static BlockPos cleanupTempPos = null;
    private static BlockPos cleanupTempStandSpot = null;
    private static Direction cleanupTempFace = null;
    private static boolean cleanupTempMining = false;
    private static int cleanupTempMineTicks = 0;
    private static Item cleanupTempExpectedDrop = Items.AIR;
    private static boolean pendingTowerTempCleanup = false;

    private ScaffoldController() {}

    public static String getLastPlannerDiag() { return lastPlannerDiag; }

    public static void clearElevatedTowerGoals() { lastElevatedTowerGoals.clear(); }

    private static void recordElevatedTowerGoal(BlockPos beside, int extraNeeded, BlockPos targetPos) {
        if (beside == null || targetPos == null || lastElevatedTowerGoals.size() >= 32) return;
        for (int i = 0; i < lastElevatedTowerGoals.size(); i++) {
            if (lastElevatedTowerGoals.get(i).beside().equals(beside)) return;
        }
        lastElevatedTowerGoals.add(new ElevatedTowerGoal(beside.immutable(), extraNeeded, targetPos.immutable()));
    }

    public static void tickClock() { localTick++; }

    public static void clearBlacklists() {
        badTowerUntilTick.clear();
        badColumnBaseUntilTick.clear();
        recentColumnBreakCount.clear();
        badTowerTargetUntilTick.clear();
        badAnchorUntilTick.clear();
        badEscapeUntilTick.clear();
        badRoofExitUntilTick.clear();
        badCleanupUntilTick.clear();
        badDescendUntilTick.clear();
        badShaftTargetUntilTick.clear();
        badTempTargetUntilTick.clear();
        badTempCleanupUntilTick.clear();
        protectedAnchorBase = null;
        protectedAnchorUntilTick = -1000L;
        protectedTempBlockPos = null;
        protectedTempBlockUntilTick = -1000L;
        protectedTempBlocks.clear();
        lastRoofClimbBase = null;
        lastRoofClimbExit = null;
        lastRoofClimbTarget = null;
        workDoneSinceRoofClimb = 0;
    }

    /**
     * Clears only cleanup retry locks during a soft pathfinding restart, preserving
     * failed-tower, recently-broken-column, and roof-climb/descent anti-loop locks.
     */
    public static void clearNavigationOnlyBlacklists() {
        badCleanupUntilTick.clear();
        badTempCleanupUntilTick.clear();
    }

    /**
     * Called when an actual blueprint block makes forward progress, safely relaxing
     * anti-loop column and roof locks that were held while stalled.
     */
    public static void notifyRoofDescent(ClientLevel level, BlockPos fromRoofFeet) {
        if (level != null && fromRoofFeet != null) {
            for (BlockPos roofSpot : HumanNavigator.floodReverseReachable(level, fromRoofFeet, 160)) {
                badRoofExitUntilTick.put(roofSpot, localTick + 900);
            }
        }
        if (workDoneSinceRoofClimb != 0) return;
        if (lastRoofClimbBase != null) {
            badEscapeUntilTick.put(lastRoofClimbBase.immutable(), localTick + 900);
        }
        if (lastRoofClimbExit != null) {
            badRoofExitUntilTick.put(lastRoofClimbExit.immutable(), localTick + 900);
        }
        if (lastRoofClimbTarget != null) {
            badTowerTargetUntilTick.put(lastRoofClimbTarget.immutable(), localTick + 600);
        }
    }

    public static void notifyBlueprintProgress() {
        workDoneSinceRoofClimb++;
        badTowerUntilTick.clear();
        badColumnBaseUntilTick.clear();
        recentColumnBreakCount.clear();
        badTowerTargetUntilTick.clear();
        badAnchorUntilTick.clear();
        badEscapeUntilTick.clear();
        badRoofExitUntilTick.clear();
        badShaftTargetUntilTick.clear();
        badTempTargetUntilTick.clear();
        badCleanupUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badDescendUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badTempCleanupUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        if (localTick >= protectedAnchorUntilTick) {
            protectedAnchorBase = null;
        }
        if (localTick >= protectedTempBlockUntilTick) {
            protectedTempBlockPos = null;
        }
        protectedTempBlocks.entrySet().removeIf(e -> localTick >= e.getValue());
    }

    public static void clearAllStallBlacklists() {
        badTowerUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badColumnBaseUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badTowerTargetUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badAnchorUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badEscapeUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badRoofExitUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badCleanupUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badDescendUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badShaftTargetUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badTempTargetUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badTempCleanupUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        if (localTick >= protectedAnchorUntilTick) {
            protectedAnchorBase = null;
        }
        if (localTick >= protectedTempBlockUntilTick) {
            protectedTempBlockPos = null;
        }
        protectedTempBlocks.entrySet().removeIf(e -> localTick >= e.getValue());
    }

    public static void clearCleanupBlacklist() {
        badCleanupUntilTick.clear();
        badTempCleanupUntilTick.clear();
    }

    public static void clearPlacedHistory() {
        placedTowerBases.clear();
        towerPlacedAtTick.clear();
        badCleanupUntilTick.clear();
        badDescendUntilTick.clear();
        placedTempSolidBlocks.clear();
        tempSolidPlacedAtTick.clear();
        tempSolidOwnerTarget.clear();
        badTempTargetUntilTick.clear();
        badTempCleanupUntilTick.clear();
        lastRegistryScanTick = -1000;
    }

    public static boolean isOnTempPillar() { return phase == Phase.ON_TOWER && tempPillarMode; }
    public static int getPlacedTempSolidCount() { return placedTempSolidBlocks.size(); }

    public static boolean hasPendingTempSolidCleanup(ClientLevel level) {
        if (level == null || !SleekConfig.get().cleanupTempSolidBlocks) return false;
        purgeCompletedTempSolidBlocks(level);
        return !placedTempSolidBlocks.isEmpty();
    }

    private static boolean isTempCleanupPhase(Phase p) {
        return p == Phase.CLEANUP_TEMP_WALK || p == Phase.CLEANUP_TEMP_MINE || p == Phase.CLEANUP_TEMP_DROPS;
    }

    public static Set<BlockPos> getPlacedTowerBases() { return Collections.unmodifiableSet(placedTowerBases); }

    public static void notifyWorkDoneOnTower() {
        if (phase == Phase.ON_TOWER || phase == Phase.SUPPORT_ANCHOR) workDoneOnCurrentTower++;
    }

    public static int getWorkDoneOnCurrentTower() { return workDoneOnCurrentTower; }

    public static boolean isBusy() {
        return phase != Phase.IDLE && phase != Phase.ON_TOWER && phase != Phase.SUPPORT_ANCHOR;
    }

    public static boolean isOnTower() { return phase == Phase.ON_TOWER; }

    public static boolean isSupportAnchorComplete(ClientLevel level) {
        if (phase != Phase.SUPPORT_ANCHOR || anchorTargetPos == null) return false;
        supportWaitTicks++;
        if (!level.getBlockState(anchorTargetPos).canBeReplaced()) {
            workDoneOnCurrentTower++;
            return true;
        }
        return supportWaitTicks > 180;
    }

    public static BlockPos getSupportAnchorTarget() {
        return (phase == Phase.SUPPORT_ANCHOR || phase == Phase.ON_TOWER) ? anchorTargetPos : null;
    }

    public static boolean ensureAtTop(Minecraft mc) {
        if (phase != Phase.ON_TOWER || towerBase == null || mc.player == null) return false;
        BlockPos standTarget = bridgeStandPos != null ? bridgeStandPos : towerBase;
        double horizDist = Math.hypot((standTarget.getX() + 0.5) - mc.player.getX(),
                (standTarget.getZ() + 0.5) - mc.player.getZ());
        if (mc.player.getY() < targetStandY - 0.18 || horizDist > 0.72) {
            if (tempPillarMode) {
                reset(mc);
                return false;
            }
            HumanLookController.clear();
            HumanNavigator.releaseAllKeys(mc);
            if (bridgeStandPos != null && mc.player.getY() >= targetStandY - 0.18) {
                escapeExitSpot = bridgeStandPos;
                phase = Phase.STEP_TO_EXIT;
            } else {
                phase = Phase.ENTER_AND_CLIMB;
            }
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            return true;
        }
        return false;
    }
    public static boolean hasActiveTower() { return towerBase != null && phase != Phase.IDLE; }
    public static BlockPos getTowerBase() { return towerBase; }
    public static int getTargetStandY() { return targetStandY; }

    public static String getStatusText() {
        return switch (phase) {
            case WALK_TO_BASE -> "WALK TO SCAFFOLD";
            case PLACE_BASE, STACK_UP -> supportOnlyMode ? "BUILDING SUPPORT"
                    : (escapeExitSpot != null ? "ESCAPING TRAP" : "PLACING SCAFFOLD");
            case ENTER_AND_CLIMB -> escapeExitSpot != null ? "CLIMBING OUT" : "CLIMBING SCAFFOLD";
            case EXTEND_BRIDGE -> "BRIDGING SCAFFOLD";
            case ON_TOWER -> tempPillarMode ? "ON TEMP PILLAR" : "ON SCAFFOLD";
            case SUPPORT_ANCHOR -> "ANCHORING FLOAT";
            case STEP_TO_EXIT -> "STEPPING ONTO ROOF";
            case DESCEND -> "DESCENDING";
            case STEP_OFF -> reclaimAllMode ? "WALK TO SCAFFOLD" : (breakAfterDescend ? "WALK TO CLEANUP" : "STEPPING OFF");
            case BREAK_BASE -> reclaimAllMode ? "RECLAIMING SCAFFOLD" : "CLEANING SCAFFOLD";
            case COLLECT_DROPS -> reclaimAllMode ? "COLLECTING SCAFFOLD" : "COLLECTING DROPS";
            case SHAFT_WALK_RIM -> "WALK TO SHAFT";
            case SHAFT_POUR_WATER, SHAFT_WAIT_WATER -> "PREPARING SHAFT";
            case SHAFT_STEP_IN -> "ENTERING SHAFT";
            case SHAFT_NERD_POLE -> "BUILDING IN SHAFT";
            case SHAFT_CLIMB_AND_SCOOP, SHAFT_EXIT_TOP -> "EXITING SHAFT";
            case TEMP_SUPPORT_WALK, TEMP_SUPPORT_BUILD -> tempPillarMode ? "PILLARING TEMP BLOCK" : "PLACING TEMP SUPPORT";
            case TEMP_PILLAR_DESCEND -> "MINING DOWN PILLAR";
            case CLEANUP_TEMP_WALK, CLEANUP_TEMP_MINE -> "CLEANING TEMP BLOCK";
            case CLEANUP_TEMP_DROPS -> "COLLECTING DROPS";
            case IDLE -> "IDLE";
        };
    }

    public static void pause(Minecraft mc) {
        HumanNavigator.releaseAllKeys(mc);
        HumanLookController.clear();
        HumanPlacer.releaseAttackKey(mc);
        aimStarted = false;
        settleTicks = 0;
        tempPillarJumpInFlight = false;
    }

    public static void reset(Minecraft mc) {
        HumanHotbarController.reset();
        phase = Phase.IDLE;
        towerBase = null;
        besideBase = null;
        targetStandY = 0;
        supportOnlyMode = false;
        releaseAfterStack = false;
        anchorTargetPos = null;
        supportWaitTicks = 0;
        workDoneOnCurrentTower = 0;
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        escapeExitSpot = null;
        selfTileEscape = false;
        selfTileSneakCommitted = false;
        breakAfterDescend = false;
        reclaimAllMode = false;
        shaftMode = false;
        shaftTargetPos = null;
        shaftRimSpot = null;
        shaftRimY = 0;
        shaftNeedsWater = false;
        shaftWaterPos = null;
        shaftWaterWallPos = null;
        shaftWaterWallFace = null;
        shaftJumpTriggered = false;
        shaftJumpTicks = 0;
        preserveTargetBlacklistOnBreak = false;
        tempBuildQueue.clear();
        tempBuildIdx = 0;
        tempActiveItem = Items.AIR;
        tempSupportHandoffToAnchor = false;
        tempPillarMode = false;
        tempPillarJumpAttempts = 0;
        tempPillarJumpInFlight = false;
        pendingTowerTempQueue.clear();
        pendingTowerTempItem = Items.AIR;
        pendingTowerTempTarget = null;
        cleanupTempPos = null;
        cleanupTempStandSpot = null;
        cleanupTempFace = null;
        cleanupTempMining = false;
        cleanupTempMineTicks = 0;
        cleanupTempExpectedDrop = Items.AIR;
        pendingTowerTempCleanup = false;
        phaseTicks = 0;
        clickCooldown = 0;
        scaffoldStreakCount = 0;
        nextScaffoldBreathAt = HumanRhythmEngine.exGaussianTicksUnpaced(6.2, 1.0, 1.1, 5, 9);
        settleTicks = 0;
        baseSneakTicks = 0;
        stackNoHitTicks = 0;
        lastStackTopY = Integer.MIN_VALUE;
        stackStallTicks = 0;
        quietDropTicks = 0;
        selfTileSneakPostTicks = 0;
        selfTilePreSneakTarget = 1;
        dropLookScanTicks = 0;
        dropLastAimPos = null;
        centerDriftTicks = 0;
        centerNudgeTicks = 0;
        centerNudgeRestTicks = 0;
        waterBobTicks = 0;
        tempPillarCrouchCooldown = 0;
        breakRetryCount = 0;
        lastRemainingAbove = 0;
        unchangedAboveTicks = 0;
        chainedBreakCount = 0;
        aimStarted = false;
        expectedHitBlock = null;
        expectedHitFace = null;
        lastElevatedTowerGoals.clear();
        itemChaseTicks.clear();
        chasingDropEntityId = -1;
        HumanPlacer.releaseAttackKey(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();
    }

    public static void releaseActiveTower() {
        if (towerBase != null) placedTowerBases.add(towerBase.immutable());
        phase = Phase.IDLE;
        scaffoldStreakCount = 0;
        nextScaffoldBreathAt = HumanRhythmEngine.exGaussianTicksUnpaced(6.2, 1.0, 1.1, 5, 9);
        towerBase = null;
        besideBase = null;
        targetStandY = 0;
        supportOnlyMode = false;
        releaseAfterStack = false;
        anchorTargetPos = null;
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        escapeExitSpot = null;
        selfTileEscape = false;
        selfTileSneakCommitted = false;
        breakAfterDescend = false;
        reclaimAllMode = false;
        shaftMode = false;
        shaftTargetPos = null;
        shaftRimSpot = null;
        shaftRimY = 0;
        shaftNeedsWater = false;
        shaftWaterPos = null;
        shaftWaterWallPos = null;
        shaftWaterWallFace = null;
        shaftJumpTriggered = false;
        shaftJumpTicks = 0;
        preserveTargetBlacklistOnBreak = false;
        tempBuildQueue.clear();
        tempBuildIdx = 0;
        tempActiveItem = Items.AIR;
        tempSupportHandoffToAnchor = false;
        tempPillarMode = false;
        pendingTowerTempCleanup = false;
        phaseTicks = 0;
        chainedBreakCount = 0;
        aimStarted = false;
        settleTicks = 0;
    }

    public static void beginDescendAndLeave(Minecraft mc) {
        if (tempPillarMode && towerBase != null) {
            beginTempPillarDescendOrStepOff(mc);
            return;
        }
        if (towerBase == null) {
            phase = Phase.IDLE;
            return;
        }
        placedTowerBases.add(towerBase.immutable());
        if (workDoneOnCurrentTower == 0) {
            badTowerUntilTick.put(new TowerKey(towerBase.getX(), towerBase.getY(), targetStandY, towerBase.getZ()), localTick + 600);
            badColumnBaseUntilTick.put(towerBase.immutable(), localTick + 450);
            if (anchorTargetPos != null) {
                badTowerTargetUntilTick.put(anchorTargetPos, localTick + 320);
                badAnchorUntilTick.put(anchorTargetPos, localTick + 450);
            }
            preserveTargetBlacklistOnBreak = true;
            SleekClient.debugLog("[Sleek] Descending unused scaffold tower at {} (0 blocks placed from tower)",
                    towerBase.toShortString());
        } else {
            preserveTargetBlacklistOnBreak = false;
        }
        HumanLookController.clear();
        HumanNavigator.releaseAllKeys(mc);
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        releaseAfterStack = false;
        breakAfterDescend = false;
        aimStarted = false;
        settleTicks = 0;
        phaseTicks = 0;
        breakRetryCount = 0;

        LocalPlayer p = mc.player;
        int stopY = getDescentStopY();
        phase = (p != null && p.getY() > stopY + 0.5) ? Phase.DESCEND : Phase.STEP_OFF;
    }

    public static void finishSupportAnchor(Minecraft mc) {
        if (towerBase != null) {
            if (mc != null && mc.level != null && mc.level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
                placedTowerBases.add(towerBase.immutable());
                towerPlacedAtTick.put(towerBase.immutable(), localTick);
            }
            if (workDoneOnCurrentTower == 0) {
                badTowerUntilTick.put(new TowerKey(towerBase.getX(), towerBase.getY(), targetStandY, towerBase.getZ()), localTick + 600);
                badColumnBaseUntilTick.put(towerBase.immutable(), localTick + 450);
                if (anchorTargetPos != null) badAnchorUntilTick.put(anchorTargetPos, localTick + 450);
            }
        }
        if (workDoneOnCurrentTower == 0) {
            protectedTempBlockPos = null;
            protectedTempBlockUntilTick = -1000L;
            protectedTempBlocks.clear();
        }
        reset(mc);
    }

    public static int estimateMinScaffoldingNeeded(ClientLevel level, BlockPos floatPos) {
        if (level == null || floatPos == null) return -1;
        int best = Integer.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int dist = Math.abs(dx) + Math.abs(dz);
                if (dist > 3) continue;
                BlockPos base = findSolidColumnBase(level, floatPos.getX() + dx, floatPos.getY(), floatPos.getZ() + dz);
                if (base == null) continue;
                int h = floatPos.getY() - base.getY();
                if (h < 1 || h > MAX_TOWER_HEIGHT) continue;
                int existingH = Math.max(0, getCurrentTowerTopY(level, base) - base.getY());
                int extra = Math.max(0, h - existingH) + (dist == 0 ? 0 : dist);
                if (extra < best) best = extra;
            }
        }
        return best == Integer.MAX_VALUE ? -1 : best;
    }

    public static boolean tryDescendExistingTower(Minecraft mc, boolean ignoreRecentClimb) {
        return tryDescendExistingTower(mc, ignoreRecentClimb, null, false);
    }

    public static boolean tryDescendExistingTower(Minecraft mc, boolean ignoreRecentClimb,
                                                  Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE) return false;
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) return false;

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        // Also discover any unregistered scaffolding columns right around/under the player (e.g. after reload or bridges)
        for (int dy = -2; dy <= 1; dy++) {
            for (int dx = -6; dx <= 6; dx++) {
                for (int dz = -6; dz <= 6; dz++) {
                    BlockPos p = startFeet.offset(dx, dy, dz);
                    if (!level.getBlockState(p).is(Blocks.SCAFFOLDING)) continue;
                    BlockPos base = p;
                    int steps = 0;
                    while (steps++ < MAX_TOWER_HEIGHT + 4 && level.getBlockState(base.below()).is(Blocks.SCAFFOLDING)) {
                        base = base.below();
                    }
                    if (!BlueprintManager.isBlueprintScaffolding(base)) {
                        placedTowerBases.add(base.immutable());
                    }
                }
            }
        }
        placedTowerBases.removeIf(p -> level.isLoaded(p) && !level.getBlockState(p).is(Blocks.SCAFFOLDING));
        if (placedTowerBases.isEmpty()) return false;

        int[] aStarBudget = {4};
        Set<BlockPos> failedWalk = new HashSet<>();
        record DescendPlan(BlockPos base, BlockPos entryEdge, BlockPos groundBeside, int topY, double score) {}
        DescendPlan best = null;

        for (BlockPos base : placedTowerBases) {
            if (!ignoreRecentClimb && isBadDescend(base)) continue;
            if (!level.getBlockState(base).is(Blocks.SCAFFOLDING)) continue;
            if (base.getY() > startFeet.getY() - 1) continue;

            int topY = getCurrentTowerTopY(level, base);
            if (topY < startFeet.getY() - 1) continue;

            BlockPos groundBeside = findGroundBesideSpot(level, base);
            if (groundBeside == null) continue;
            if (isSpotWalkableBudgeted(level, startFeet, groundBeside, playerReachable, reachableComplete, aStarBudget, failedWalk)) continue;

            // Allow descending directly from standing on top of this scaffolding column (or walking onto it across a scaffold bridge)
            if (topY <= startFeet.getY() + 1) {
                BlockPos topStand = new BlockPos(base.getX(), topY, base.getZ());
                if (HumanNavigator.isPassableBlock(level, topStand)
                        && HumanNavigator.isPassableBlock(level, topStand.above())
                        && isSpotWalkableBudgeted(level, startFeet, topStand, playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                    double dist = Math.sqrt(player.position().distanceToSqr(
                            topStand.getX() + 0.5, topStand.getY(), topStand.getZ() + 0.5));
                    double score = dist - 2.0;
                    if (best == null || score < best.score()) {
                        best = new DescendPlan(base, topStand, groundBeside, topY, score);
                    }
                }
            }

            int minEntryY = Math.max(base.getY() + 1, startFeet.getY() - 1);
            int maxEntryY = Math.min(topY + 1, startFeet.getY() + 1);
            for (int edgeY = maxEntryY; edgeY >= minEntryY; edgeY--) {
                BlockPos shaftAtEdge = new BlockPos(base.getX(), edgeY, base.getZ());
                boolean shaftEntryOk = (edgeY >= topY)
                        ? (HumanNavigator.isPassableBlock(level, shaftAtEdge)
                        && HumanNavigator.isPassableBlock(level, shaftAtEdge.above()))
                        : (level.getBlockState(shaftAtEdge).is(Blocks.SCAFFOLDING)
                        && (level.getBlockState(shaftAtEdge.above()).is(Blocks.SCAFFOLDING)
                        || HumanNavigator.isPassableBlock(level, shaftAtEdge.above())));
                if (!shaftEntryOk) continue;
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    BlockPos entryEdge = shaftAtEdge.relative(d);
                    boolean dry = HumanNavigator.isWalkableSpot(level, entryEdge);
                    boolean shallowWet = !dry && HumanNavigator.isShallowSurfaceWaterSpot(level, entryEdge);
                    if (!dry && !shallowWet) continue;

                    if (isSpotWalkableBudgeted(level, startFeet, entryEdge, playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                        double dist = Math.sqrt(player.position().distanceToSqr(
                                entryEdge.getX() + 0.5, entryEdge.getY(), entryEdge.getZ() + 0.5));
                        double dyPenalty = Math.abs(edgeY - startFeet.getY()) * 1.5;
                        double score = dist + dyPenalty + (shallowWet ? 4.0 : 0.0);
                        if (best == null || score < best.score()) {
                            best = new DescendPlan(base, entryEdge, groundBeside, topY, score);
                        }
                    }
                }
            }
        }

        if (best == null) return false;

        // Prevent immediately bouncing back up the same tower / onto the same unproductive roof!
        badEscapeUntilTick.put(best.base().immutable(), localTick + 240);
        if (workDoneSinceRoofClimb == 0) {
            badEscapeUntilTick.put(best.base().immutable(), localTick + 900);
            if (lastRoofClimbBase != null) {
                badEscapeUntilTick.put(lastRoofClimbBase.immutable(), localTick + 900);
            }
            for (BlockPos roofSpot : HumanNavigator.floodReverseReachable(level, startFeet, 120)) {
                badRoofExitUntilTick.put(roofSpot, localTick + 900);
            }
            if (lastRoofClimbExit != null) {
                badRoofExitUntilTick.put(lastRoofClimbExit.immutable(), localTick + 900);
            }
            if (lastRoofClimbTarget != null) {
                badTowerTargetUntilTick.put(lastRoofClimbTarget.immutable(), localTick + 600);
            }
            SleekClient.debugLog("[Sleek] Descended roof via {} with 0 blocks placed — blacklisting roof climb for 45s",
                    best.base().toShortString());
        }

        towerBase = best.base().immutable();
        besideBase = best.groundBeside();
        targetStandY = best.topY();
        supportOnlyMode = false;
        releaseAfterStack = false;
        anchorTargetPos = null;
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        escapeExitSpot = null;
        selfTileEscape = false;
        breakAfterDescend = false;
        workDoneOnCurrentTower = 1;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        badCleanupUntilTick.clear();

        if (!best.entryEdge().equals(startFeet)) {
            if (!HumanNavigator.navigateTo(level, player, best.entryEdge())) {
                badDescendUntilTick.put(best.base(), localTick + 200);
                reset(mc);
                return false;
            }
        }
        phase = Phase.DESCEND;
        return true;
    }

    private static BlockPos findGroundBesideSpot(ClientLevel level, BlockPos base) {
        BlockPos shallowFallback = null;
        BlockPos swimFallback = null;
        boolean baseInWater = HumanNavigator.isWaterFluid(level, base);
        int maxDy = baseInWater ? 2 : 0;
        for (int dy = 0; dy <= maxDy; dy++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos adj = base.offset(d.getStepX(), dy, d.getStepZ());
                if (level.getBlockState(adj.below()).is(Blocks.SCAFFOLDING)) continue;
                if (dy == 0 && HumanNavigator.isWalkableSpot(level, adj)) return adj;
                if (dy == 0 && shallowFallback == null && HumanNavigator.isShallowSurfaceWaterSpot(level, adj)) {
                    shallowFallback = adj;
                } else if (swimFallback == null && HumanNavigator.isSurfaceSwimSpot(level, adj)) {
                    swimFallback = adj;
                }
            }
        }
        return shallowFallback != null ? shallowFallback : swimFallback;
    }

    private static boolean isBadDescend(BlockPos pos) {
        Long until = badDescendUntilTick.get(pos);
        return until != null && localTick < until;
    }

    public static void beginCleanup(Minecraft mc) {
        if (tempPillarMode && towerBase != null) {
            beginTempPillarDescendOrStepOff(mc);
            return;
        }
        if (towerBase == null) {
            phase = Phase.IDLE;
            return;
        }
        if (workDoneOnCurrentTower == 0) {
            badTowerUntilTick.put(new TowerKey(towerBase.getX(), towerBase.getY(), targetStandY, towerBase.getZ()), localTick + 600);
            badColumnBaseUntilTick.put(towerBase.immutable(), localTick + 450);
            if (anchorTargetPos != null) {
                badTowerTargetUntilTick.put(anchorTargetPos, localTick + 320);
                badAnchorUntilTick.put(anchorTargetPos, localTick + 450);
            }
            preserveTargetBlacklistOnBreak = true;
            SleekClient.debugLog("[Sleek] Cleaning unused scaffold tower at {} (0 blocks placed from tower)",
                    towerBase.toShortString());
        } else {
            preserveTargetBlacklistOnBreak = false;
        }

        HumanLookController.clear();
        HumanNavigator.releaseAllKeys(mc);
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        releaseAfterStack = false;
        breakAfterDescend = true;
        aimStarted = false;
        settleTicks = 0;
        phaseTicks = 0;
        breakRetryCount = 0;
        quietDropTicks = 0;
        chainedBreakCount = 0;
        itemChaseTicks.clear();

        LocalPlayer p = mc.player;
        int stopY = getDescentStopY();
        if (!supportOnlyMode && p != null && p.getY() > stopY + 0.5) {
            phase = Phase.DESCEND;
        } else if (SleekConfig.get().cleanupScaffolding) {
            if (p != null && besideBase != null
                    && p.position().distanceToSqr(besideBase.getX() + 0.5, besideBase.getY(), besideBase.getZ() + 0.5) > 2.2 * 2.2
                    && mc.level != null) {
                if (!HumanNavigator.navigateTo(mc.level, p, besideBase)) {
                    badCleanupUntilTick.put(towerBase, localTick + 200);
                    reset(mc);
                    return;
                }
            }
            phase = Phase.STEP_OFF;
        } else {
            reset(mc);
        }
    }

    public static boolean hasTrackedCleanupTowers(ClientLevel level) {
        if (level == null || !SleekConfig.get().cleanupScaffolding) return false;
        placedTowerBases.removeIf(p -> level.isLoaded(p) && !level.getBlockState(p).is(Blocks.SCAFFOLDING));
        return !placedTowerBases.isEmpty();
    }

    public static boolean hasPendingCleanupTowers(ClientLevel level) {
        if (level == null || !SleekConfig.get().cleanupScaffolding) return false;
        refreshPlacedTowersRegistry(level, false);
        return !placedTowerBases.isEmpty();
    }

    public static boolean hasAnyReclaimableScaffolding(ClientLevel level, LocalPlayer player) {
        if (level == null) return false;
        refreshPlacedTowersRegistry(level, placedTowerBases.isEmpty(), player);
        return !placedTowerBases.isEmpty();
    }

    /**
     * Triggered when out of (or short on) scaffolding: sweeps and breaks EVERY reachable
     * non-blueprint scaffolding tower/bridge in the area and collects all drops continuously.
     */
    public static boolean tryStartReclaimAllScaffolding(Minecraft mc,
                                                        Set<BlockPos> playerReachable,
                                                        boolean reachableComplete) {
        if (phase != Phase.IDLE || mc == null) return false;
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) return false;
        if (!hasInventorySpaceForScaffolding(player.getInventory())) return false;

        refreshPlacedTowersRegistry(level, true, player);
        if (placedTowerBases.isEmpty()) return false;

        badCleanupUntilTick.clear();
        protectedAnchorBase = null;
        protectedAnchorUntilTick = -1000L;
        return startNextReclaimAllTarget(mc, player, level, playerReachable, reachableComplete, 0);
    }

    private static boolean startNextReclaimAllTarget(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                     Set<BlockPos> playerReachable, boolean reachableComplete,
                                                     int chainDepth) {
        if (chainDepth >= 64 || !hasInventorySpaceForScaffolding(player.getInventory())) {
            reclaimAllMode = false;
            return false;
        }
        refreshPlacedTowersRegistry(level, placedTowerBases.isEmpty(), player);
        if (placedTowerBases.isEmpty()) {
            reclaimAllMode = false;
            return false;
        }

        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
        List<BlockPos> sorted = new ArrayList<>(placedTowerBases);
        // Break grounded bottom bases first (collapses whole towers + attached bridges in 1 punch),
        // then lowest Y, then closest to the player.
        sorted.sort(Comparator
                .<BlockPos>comparingInt(p -> !level.getBlockState(p.below()).canBeReplaced() ? 0 : 1)
                .thenComparingInt(BlockPos::getY)
                .thenComparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        // Pass 1: break any reachable scaffolding column the player is NOT standing directly on
        for (BlockPos base : sorted) {
            if (isBadCleanup(base) || !level.getBlockState(base).is(Blocks.SCAFFOLDING)) continue;
            if (base.getX() == playerFeet.getX() && base.getZ() == playerFeet.getZ()) continue;
            if (startBreakSpecificColumn(mc, player, level, base, chainDepth, playerReachable, reachableComplete, true)) {
                return true;
            }
        }

        // Pass 2: if the player is standing on/inside a scaffolding column that still needs breaking, descend & break it
        for (BlockPos base : sorted) {
            if (isBadCleanup(base) || !level.getBlockState(base).is(Blocks.SCAFFOLDING)) continue;
            if (base.getX() != playerFeet.getX() || base.getZ() != playerFeet.getZ()) continue;
            BlockPos beside = findGroundBesideSpot(level, base);
            if (beside == null) continue;

            towerBase = base.immutable();
            besideBase = beside;
            targetStandY = getCurrentTowerTopY(level, base);
            supportOnlyMode = false;
            releaseAfterStack = false;
            anchorTargetPos = null;
            bridgeDir = null;
            bridgeTargetPos = null;
            escapeExitSpot = null;
            selfTileEscape = false;
            breakAfterDescend = true;
            reclaimAllMode = true;
            workDoneOnCurrentTower = 1;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            breakRetryCount = 0;
            quietDropTicks = 0;
            lastRemainingAbove = 0;
            unchangedAboveTicks = 0;
            chainedBreakCount = chainDepth;
            itemChaseTicks.clear();
            phase = (player.getY() > getDescentStopY() + 0.5) ? Phase.DESCEND : Phase.STEP_OFF;
            return true;
        }

        reclaimAllMode = false;
        return false;
    }

    public static boolean tryStartFinalCleanup(Minecraft mc) {
        if (phase != Phase.IDLE || !SleekConfig.get().cleanupScaffolding) return false;
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) return false;

        refreshPlacedTowersRegistry(level, true, player);
        if (placedTowerBases.isEmpty()) return false;

        return startNextReclaimAllTarget(mc, player, level, null, false, 0);
    }

    public static boolean tryReclaimOldestTower(Minecraft mc) {
        return tryReclaimBlockingOrUnusedTower(mc, null);
    }

    public static boolean tryBreakScaffoldingBlockingTargets(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                             List<HighTarget> highTargets, List<HighTarget> floatingTargets,
                                                             Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE || mc == null || player == null || level == null) return false;
        refreshPlacedTowersRegistry(level, true, player);

        List<BlockPos> targets = new ArrayList<>();
        if (highTargets != null) {
            for (int i = 0; i < Math.min(6, highTargets.size()); i++) targets.add(highTargets.get(i).worldPos());
        }
        if (floatingTargets != null) {
            for (int i = 0; i < Math.min(6, floatingTargets.size()); i++) targets.add(floatingTargets.get(i).worldPos());
        }
        if (targets.isEmpty()) return false;

        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
        record ScaffCand(BlockPos pos, double score) {}
        List<ScaffCand> candidates = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();

        for (BlockPos tPos : targets) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dx = -4; dx <= 4; dx++) {
                    for (int dz = -4; dz <= 4; dz++) {
                        int dSq = dx * dx + dz * dz;
                        if (dSq > 18) continue;
                        BlockPos p = tPos.offset(dx, dy, dz);
                        if (!seen.add(p) || !level.isLoaded(p)) continue;
                        if (!level.getBlockState(p).is(Blocks.SCAFFOLDING)) continue;
                        if (BlueprintManager.isBlueprintScaffolding(p)) continue;

                        BlockPos colBase = p;
                        int guard = 0;
                        while (guard++ < 32 && level.getBlockState(colBase.below()).is(Blocks.SCAFFOLDING)) {
                            colBase = colBase.below();
                        }

                        boolean directlyAdjacent = p.distManhattan(tPos) <= 1;
                        double distToTarget = Math.sqrt(dx * dx + dy * dy + dz * dz);
                        double distToPlayer = Math.sqrt(player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5));

                        if (!colBase.equals(p) && !isBadCleanup(colBase)
                                && !(colBase.getX() == playerFeet.getX() && colBase.getZ() == playerFeet.getZ())
                                && seen.add(colBase)
                                && localTick - towerPlacedAtTick.getOrDefault(colBase, -1000L) >= 60L) {
                            candidates.add(new ScaffCand(colBase, (directlyAdjacent ? -22.0 : -8.0) + distToTarget * 2.0 + distToPlayer * 0.2));
                        }

                        if (!isBadCleanup(p)
                                && !(p.getX() == playerFeet.getX() && p.getZ() == playerFeet.getZ())
                                && localTick - towerPlacedAtTick.getOrDefault(p, -1000L) >= 60L) {
                            boolean grounded = !level.getBlockState(p.below()).canBeReplaced() && !level.getBlockState(p.below()).is(Blocks.SCAFFOLDING);
                            double score = (directlyAdjacent ? -16.0 : 0.0) + (grounded ? -6.0 : 2.0) + distToTarget * 2.2 + distToPlayer * 0.25;
                            candidates.add(new ScaffCand(p, score));
                        }
                    }
                }
            }
        }

        if (candidates.isEmpty()) return false;
        candidates.sort(Comparator.comparingDouble(ScaffCand::score));

        for (int i = 0; i < Math.min(10, candidates.size()); i++) {
            BlockPos cand = candidates.get(i).pos();
            if (startBreakSpecificColumn(mc, player, level, cand, 0, playerReachable, reachableComplete, false)) {
                preserveTargetBlacklistOnBreak = false;
                SleekClient.debugLog("[Sleek] Clearing obstacle scaffolding at {} blocking stuck target", cand.toShortString());
                return true;
            }
        }
        return false;
    }

    public static boolean tryReclaimBlockingOrUnusedTower(Minecraft mc, BlockPos focusTarget) {
        if (phase != Phase.IDLE) return false;
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) return false;

        refreshPlacedTowersRegistry(level, focusTarget != null && placedTowerBases.isEmpty());
        if (placedTowerBases.isEmpty()) return false;

        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
        List<BlockPos> candidates = new ArrayList<>(placedTowerBases);

        if (focusTarget != null) {
            List<BlockPos> nearby = new ArrayList<>();
            for (BlockPos base : candidates) {
                if (isBadCleanup(base) || !level.getBlockState(base).is(Blocks.SCAFFOLDING)) continue;
                if (localTick - towerPlacedAtTick.getOrDefault(base, -1000L) < 50L) continue;
                if (base.getX() == playerFeet.getX() && base.getZ() == playerFeet.getZ()) continue;
                int dx = base.getX() - focusTarget.getX();
                int dz = base.getZ() - focusTarget.getZ();
                if (dx * dx + dz * dz <= 36) {
                    nearby.add(base);
                }
            }
            nearby.sort(Comparator.comparingInt(b -> {
                int dx = b.getX() - focusTarget.getX();
                int dz = b.getZ() - focusTarget.getZ();
                return dx * dx + dz * dz;
            }));
            for (BlockPos base : nearby) {
                if (startBreakSpecificColumn(mc, player, level, base, 0)) return true;
            }
        }

        // When keepScaffoldingUntilDone is enabled, skip tearing down unrelated old towers mid-build
        // unless we are running critically low on scaffolding in survival.
boolean lowOnScaff = !player.hasInfiniteMaterials()
                && SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.SCAFFOLDING) < 14;
        boolean skipExterior = SleekConfig.get().keepScaffoldingUntilDone && !lowOnScaff;

        for (int pass = 0; pass < 2; pass++) {
            long minAge = (pass == 0) ? 480L : 220L;
            for (BlockPos base : candidates) {
                boolean insideMachine = BlueprintManager.isInsideBlueprintBounds(base);
                if (skipExterior && !insideMachine) continue;
                long ageNeeded = insideMachine ? 70L : minAge;
                if (isBadCleanup(base) || !level.getBlockState(base).is(Blocks.SCAFFOLDING)) continue;
                if (localTick - towerPlacedAtTick.getOrDefault(base, -1000L) < ageNeeded) continue;
                if (base.getX() == playerFeet.getX() && base.getZ() == playerFeet.getZ()) continue;

                int topY = getCurrentTowerTopY(level, base);
                if (pass == 0 && touchesAdjacentScaffolding(level, base, topY)) continue;

                if (startBreakSpecificColumn(mc, player, level, base, 0)) return true;
            }
        }
        return false;
    }

    public static boolean tryPlanBreakBlockingColumn(Minecraft mc, BlockPos blockingPos) {
        return tryPlanBreakBlockingColumn(mc, blockingPos, false, null, false);
    }

    public static boolean tryPlanBreakBlockingColumn(Minecraft mc, BlockPos blockingPos, boolean allowRecent) {
        return tryPlanBreakBlockingColumn(mc, blockingPos, allowRecent, null, false);
    }

    public static boolean tryPlanBreakBlockingColumn(Minecraft mc, BlockPos blockingPos, boolean allowRecent,
                                                     Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE || blockingPos == null) return false;
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) return false;
        if (!level.getBlockState(blockingPos).is(Blocks.SCAFFOLDING)) return false;

        BlockPos base = blockingPos;
        int guard = 0;
        while (guard++ < 32 && level.getBlockState(base.below()).is(Blocks.SCAFFOLDING)) {
            base = base.below();
        }
        if (isBadCleanup(base)) return false;
        if (!allowRecent) {
            if (base.equals(protectedAnchorBase) && localTick < protectedAnchorUntilTick) return false;
            if (localTick - towerPlacedAtTick.getOrDefault(base, -1000L) < 200L) return false;
        }

        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
        if (base.getX() == playerFeet.getX() && base.getZ() == playerFeet.getZ()) return false;

        boolean started = startBreakSpecificColumn(mc, player, level, base, 0, playerReachable, reachableComplete);
        if (!started && !blockingPos.equals(base) && !isBadCleanup(blockingPos)) {
            started = startBreakSpecificColumn(mc, player, level, blockingPos, 0, playerReachable, reachableComplete);
        }
        if (started) {
            preserveTargetBlacklistOnBreak = (localTick - towerPlacedAtTick.getOrDefault(base, -1000L) < 320L);
            SleekClient.debugLog("[Sleek] Breaking blocking scaffold at {} (blocking blueprint {})",
                    towerBase.toShortString(), blockingPos.toShortString());
        }
        return started;
    }

    private static boolean startBreakSpecificColumn(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                    BlockPos base, int chainDepth) {
        return startBreakSpecificColumn(mc, player, level, base, chainDepth, null, false);
    }

    private static boolean startBreakSpecificColumn(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                    BlockPos base, int chainDepth,
                                                    Set<BlockPos> playerReachable, boolean reachableComplete) {
        return startBreakSpecificColumn(mc, player, level, base, chainDepth, playerReachable, reachableComplete, reclaimAllMode);
    }

    private static boolean startBreakSpecificColumn(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                    BlockPos base, int chainDepth,
                                                    Set<BlockPos> playerReachable, boolean reachableComplete,
                                                    boolean keepReclaimAll) {
        BlockPos beside = findCleanupStandingSpot(level, player, base, playerReachable, reachableComplete);
        if (beside == null) {
            badCleanupUntilTick.put(base, localTick + 200);
            return false;
        }

        towerBase = base.immutable();
        besideBase = beside;
        targetStandY = getCurrentTowerTopY(level, base);
        supportOnlyMode = true;
        releaseAfterStack = false;
        anchorTargetPos = null;
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        escapeExitSpot = null;
        selfTileEscape = false;
        breakAfterDescend = true;
        reclaimAllMode = keepReclaimAll;
        workDoneOnCurrentTower = 1;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        breakRetryCount = 0;
        quietDropTicks = 0;
        lastRemainingAbove = 0;
        unchangedAboveTicks = 0;
        chainedBreakCount = chainDepth;
        itemChaseTicks.clear();

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        if (!beside.equals(startFeet)) {
            if (!HumanNavigator.navigateTo(level, player, beside)) {
                badCleanupUntilTick.put(base, localTick + 200);
                reset(mc);
                reclaimAllMode = keepReclaimAll;
                return false;
            }
        }
        phase = Phase.STEP_OFF;
        return true;
    }

    private static boolean hasClearLineToBlockFromEye(ClientLevel level, LocalPlayer player, Vec3 eye, BlockPos pos) {
        double maxReach = Math.min(ReachCheck.getPlaceReach(4.2), ReachCheck.getBreakReach(4.2));
        Direction[] faces = {sideFacingPlayer(pos, eye), Direction.UP, Direction.DOWN,
                Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        for (Direction f : faces) {
            Vec3 pt = new Vec3(
                    pos.getX() + 0.5 + f.getStepX() * 0.5,
                    pos.getY() + (f.getAxis().isHorizontal() ? 0.45 : (f == Direction.UP ? 1.0 : 0.0)),
                    pos.getZ() + 0.5 + f.getStepZ() * 0.5);
            if (eye.distanceToSqr(pt) > maxReach * maxReach) continue;
            Vec3 rayEnd = pt.add(pt.subtract(eye).normalize().scale(0.08));
            BlockHitResult clip = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(pos)
                    && ReachCheck.isPointWithinFaceReach(eye, clip.getLocation(), pos,
                    level.getBlockState(pos), level, clip.getDirection(), maxReach)) return true;
        }
        return false;
    }

    private static BlockPos findCleanupStandingSpot(ClientLevel level, LocalPlayer player, BlockPos base,
                                                    Set<BlockPos> playerReachable, boolean reachableComplete) {
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        record Spot(BlockPos pos, double dSq) {}
        List<Spot> spots = new ArrayList<>();

        for (int dy = -3; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int hSq = dx * dx + dz * dz;
                    if (hSq < 1 || hSq > 10) continue;
                    BlockPos cand = base.offset(dx, dy, dz);
                    boolean dry = HumanNavigator.isWalkableSpot(level, cand);
                    boolean shallowWet = !dry && HumanNavigator.isShallowSurfaceWaterSpot(level, cand);
                    boolean surfaceSwim = !dry && !shallowWet && HumanNavigator.isSurfaceSwimSpot(level, cand);
                    if (!dry && !shallowWet && !surfaceSwim) continue;
                    if (level.getBlockState(cand.below()).is(Blocks.SCAFFOLDING)
                            || level.getBlockState(cand).is(Blocks.SCAFFOLDING)
                            || level.getBlockState(cand.above()).is(Blocks.SCAFFOLDING)) continue;
                    if (playerReachable != null && reachableComplete && !cand.equals(startFeet) && !playerReachable.contains(cand)) {
                        continue;
                    }
                    double eyeBoost = surfaceSwim ? 0.25 : 0.0;
                    Vec3 eye = new Vec3(cand.getX() + 0.5, cand.getY() + eyeBoost + EYE_HEIGHT, cand.getZ() + 0.5);
                    double cleanupReach = ReachCheck.getBreakReach(4.15);
                    if (ReachCheck.closestFaceDist(eye, level, base) > cleanupReach) continue;
                    if (!hasClearLineToBlockFromEye(level, player, eye, base)) continue;
                    double wetPenalty = dry ? 0.0 : (shallowWet ? 25.0 : 55.0);
                    double distBias = (hSq <= 2 && dy == 0) ? -4.0 : 0.0;
                    double dSq = player.position().distanceToSqr(cand.getX() + 0.5, cand.getY(), cand.getZ() + 0.5)
                            + wetPenalty + distBias;
                    spots.add(new Spot(cand, dSq));
                }
            }
        }
        spots.sort(Comparator.comparingDouble(Spot::dSq));

        for (int i = 0; i < Math.min(8, spots.size()); i++) {
            BlockPos s = spots.get(i).pos();
            if (s.equals(startFeet)) return s;
            if (playerReachable != null && playerReachable.contains(s)) return s;
            if (startFeet.distSqr(s) > HumanNavigator.MAX_ASTAR_RANGE * HumanNavigator.MAX_ASTAR_RANGE
                    && HumanNavigator.canAttemptLongRangeWalk(level, startFeet, s)) return s;
            if (HumanNavigator.computeAStarPath(level, startFeet, s) != null) return s;
        }
        return null;
    }

    private static void refreshPlacedTowersRegistry(ClientLevel level, boolean forceVolumeScan) {
        refreshPlacedTowersRegistry(level, forceVolumeScan, Minecraft.getInstance().player);
    }

    private static void refreshPlacedTowersRegistry(ClientLevel level, boolean forceVolumeScan, LocalPlayer player) {
        placedTowerBases.removeIf(p -> level.isLoaded(p) && !level.getBlockState(p).is(Blocks.SCAFFOLDING));
        if (!forceVolumeScan && (localTick - lastRegistryScanTick) < 60) return;
        lastRegistryScanTick = localTick;

        int worldMinY = level.getMinY();
        int worldMaxY = level.getMaxY() - 1;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        if (BlueprintManager.hasPlacement() && BlueprintManager.getOrigin() != null && BlueprintManager.getActiveBlueprint() != null) {
            BlockPos o = BlueprintManager.getOrigin();
            var bp = BlueprintManager.getActiveBlueprint();
            var rot = BlueprintManager.getRotation();
            int minX = o.getX() - 10, maxX = o.getX() + bp.rotatedWidth(rot) + 10;
            int minY = Math.max(worldMinY, o.getY() - 12), maxY = Math.min(worldMaxY, o.getY() + bp.height() + 8);
            int minZ = o.getZ() - 10, maxZ = o.getZ() + bp.rotatedLength(rot) + 10;
            scanScaffoldingVolume(level, cursor, minX, maxX, minY, maxY, minZ, maxZ);
        }

        if (player != null) {
            BlockPos pf = player.blockPosition();
            scanScaffoldingVolume(level, cursor,
                    pf.getX() - 24, pf.getX() + 24,
                    Math.max(worldMinY, pf.getY() - 14), Math.min(worldMaxY, pf.getY() + 20),
                    pf.getZ() - 24, pf.getZ() + 24);
        }
    }

    private static void scanScaffoldingVolume(ClientLevel level, BlockPos.MutableBlockPos cursor,
                                              int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    cursor.set(x, y, z);
                    if (!level.getBlockState(cursor).is(Blocks.SCAFFOLDING)) continue;
                    cursor.set(x, y - 1, z);
                    if (level.getBlockState(cursor).is(Blocks.SCAFFOLDING)) continue;
                    BlockPos imm = new BlockPos(x, y, z);
                    if (BlueprintManager.isBlueprintScaffolding(imm)) continue;
                    placedTowerBases.add(imm);
                }
            }
        }
    }

    private static boolean isBadCleanup(BlockPos pos) {
        Long until = badCleanupUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static boolean isBadTowerTarget(BlockPos pos) {
        Long until = badTowerTargetUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static boolean touchesAdjacentScaffolding(ClientLevel level, BlockPos base, int topY) {
        int hi = Math.max(base.getY(), topY - 1);
        for (int y = base.getY(); y <= hi; y++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos nb = new BlockPos(base.getX() + d.getStepX(), y, base.getZ() + d.getStepZ());
                if (level.getBlockState(nb).is(Blocks.SCAFFOLDING)) return true;
            }
        }
        return false;
    }

    public static boolean tryPlanFloatingAnchor(LocalPlayer player, ClientLevel level, List<HighTarget> floatingTargets) {
        return tryPlanFloatingAnchor(player, level, floatingTargets, null, false);
    }

    public static boolean tryPlanFloatingAnchor(LocalPlayer player, ClientLevel level, List<HighTarget> floatingTargets,
                                                Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE) return false;
        int availScaffolding = countHotbarScaffolding(player.getInventory());
        int totalScaff = SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.SCAFFOLDING);
        if (availScaffolding <= 0) return false;

        long deadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        int[] aStarBudget = {6};
        Set<BlockPos> failedWalk = new HashSet<>();
        int maxChecks = Math.min(24, floatingTargets.size());

        for (int tallPass = 0; tallPass < 2; tallPass++) {
            boolean highHandoff = (tallPass == 1);
            for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
                boolean allowInterior = (interiorPass == 1);
                for (int i = 0; i < maxChecks; i++) {
                    if (System.nanoTime() > deadline) return false;
                    HighTarget target = floatingTargets.get(i);
                    BlockPos floatPos = target.worldPos();
                    if (isBadAnchor(floatPos)) continue;

                    BlockState expected = target.expectedState();
                    if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)) continue;
                    if (RedstonePlacementRules.wantsTopHalf(expected)) continue;
                    if (RedstonePlacementRules.getRequiredSideSupportDirection(expected) != null) continue;

                    BlockPos groundBase = findSolidColumnBase(level, floatPos.getX(), floatPos.getY(), floatPos.getZ());
                    if (groundBase == null) continue;

                    int heightNeeded = floatPos.getY() - groundBase.getY();
                    if (highHandoff) {
                        if (heightNeeded < 3 || heightNeeded > MAX_TOWER_HEIGHT) continue;
                    } else {
                        if (heightNeeded < 1 || heightNeeded > 2) continue;
                    }

                    int existingH = Math.max(0, getCurrentTowerTopY(level, groundBase) - groundBase.getY());
                    int extraNeeded = Math.max(0, heightNeeded - existingH);
                    if (extraNeeded > availScaffolding) continue;
                    if (highHandoff && extraNeeded + Math.min(heightNeeded, 6) > totalScaff && placedTowerBases.isEmpty()) {
                        continue;
                    }
                    if (!allowInterior && existingH == 0 && touchesAdjacentScaffolding(level, groundBase, floatPos.getY())) continue;

                    if (isBadTower(new TowerKey(floatPos.getX(), groundBase.getY(), floatPos.getY(), floatPos.getZ()))) continue;
                    if (!isSupportColumnClear(level, groundBase, floatPos.getY(), allowInterior, floatPos)) continue;

                    BlockPos beside = findSupportBesideSpot(level, player, groundBase, allowInterior,
                            heightNeeded > 1, playerReachable, reachableComplete);
                    if (beside != null && isSpotWalkableBudgeted(level, startFeet, beside, playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                        commitSupportAnchor(level, player, groundBase, beside, floatPos.getY(), floatPos, highHandoff);
                        return true;
                    }
                    if (beside == null && reachableComplete) {
                        beside = findSupportBesideSpot(level, player, groundBase, allowInterior, heightNeeded > 1, null, false);
                    }
                    if (beside != null && extraNeeded <= totalScaff) {
                        recordElevatedTowerGoal(beside, extraNeeded, floatPos);
                    }
                }
            }
        }
        return false;
    }

    public static boolean tryPlanFloatingBridge(LocalPlayer player, ClientLevel level, List<HighTarget> floatingTargets,
                                                Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE) return false;
        placedTowerBases.removeIf(p -> level.isLoaded(p) && !level.getBlockState(p).is(Blocks.SCAFFOLDING));
        int availScaffolding = countHotbarScaffolding(player.getInventory());
        if (availScaffolding <= 0) return false;

        long deadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        int[] aStarBudget = {4};
        Set<BlockPos> failedAdjSpots = new HashSet<>();
        Set<Long> failedColumns = new HashSet<>();
        int maxChecks = Math.min(24, floatingTargets.size());

        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            failedColumns.clear();
            for (int i = 0; i < maxChecks; i++) {
                if (System.nanoTime() > deadline) return false;
                HighTarget target = floatingTargets.get(i);
                BlockPos floatPos = target.worldPos();
                if (isBadAnchor(floatPos)) continue;

                BlockState expected = target.expectedState();
                if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)) continue;
                if (RedstonePlacementRules.wantsTopHalf(expected)) continue;
                if (RedstonePlacementRules.getRequiredSideSupportDirection(expected) != null) continue;

                BlockPos supportBelow = floatPos.below();
                int standY = floatPos.getY();

                for (int dist = 1; dist <= 3; dist++) {
                    for (Direction dir : Direction.Plane.HORIZONTAL) {
                        if (System.nanoTime() > deadline) return false;
                        BlockPos towerTop = supportBelow.relative(dir.getOpposite(), dist);
                        long colKey = BlockPos.asLong(towerTop.getX(), standY, towerTop.getZ());
                        if (failedColumns.contains(colKey)) continue;

                        BlockPos groundBase = findSolidColumnBase(level, towerTop.getX(), standY, towerTop.getZ());
                        if (groundBase == null) {
                            failedColumns.add(colKey);
                            continue;
                        }

                        int heightNeeded = standY - groundBase.getY();
                        if (heightNeeded < 1 || heightNeeded > MAX_TOWER_HEIGHT) {
                            failedColumns.add(colKey);
                            continue;
                        }
                        int existingH = Math.max(0, getCurrentTowerTopY(level, groundBase) - groundBase.getY());
                        if (!allowInterior && existingH == 0 && touchesAdjacentScaffolding(level, groundBase, standY)) {
                            continue;
                        }
                        if (isBadTower(new TowerKey(towerTop.getX(), groundBase.getY(), standY, towerTop.getZ()))) {
                            failedColumns.add(colKey);
                            continue;
                        }
                        if (!isColumnClearForTower(level, groundBase, standY, allowInterior, floatPos)) {
                            failedColumns.add(colKey);
                            continue;
                        }

                        boolean stripClear = true;
                        int bridgeExtra = 0;
                        for (int s = 1; s <= dist; s++) {
                            BlockPos p = towerTop.relative(dir, s);
                            if (p.equals(floatPos) || BlueprintManager.isOccupiedByBlueprint(p)
                                    || isUnsafeMachineScaffoldCell(level, p)
                                    || (!allowInterior && BlueprintManager.isInsideBlueprintBounds(p))
                                    || !isScaffoldFluidAllowed(level, p)) {
                                stripClear = false;
                                break;
                            }
                            BlockState st = level.getBlockState(p);
                            if (st.is(Blocks.SCAFFOLDING)) continue;
                            if (!st.canBeReplaced()) {
                                stripClear = false;
                                break;
                            }
                            bridgeExtra++;
                        }
                        if (!stripClear) continue;

                        int bridgeTotalExtra = Math.max(0, heightNeeded - existingH) + bridgeExtra;
                        if (bridgeTotalExtra > availScaffolding) continue;

                        Vec3 topEye = new Vec3(towerTop.getX() + 0.5, standY + EYE_HEIGHT, towerTop.getZ() + 0.5);
                        Vec3 upFacePt = new Vec3(supportBelow.getX() + 0.5, supportBelow.getY() + 1.0, supportBelow.getZ() + 0.5);
                        double maxPlaceReach = ReachCheck.getPlaceReach(4.15);
                        if (topEye.distanceToSqr(upFacePt) > maxPlaceReach * maxPlaceReach) continue;
                        if (!RedstonePlacementRules.matchesPlacementRule(
                                level, floatPos, level.getBlockState(supportBelow), expected, Direction.UP, topEye, upFacePt)) continue;

                        Vec3 rayEnd = upFacePt.add(topEye.subtract(upFacePt).normalize().scale(0.05));
                        BlockHitResult clip = level.clip(new ClipContext(
                                topEye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                        if (clip.getType() != HitResult.Type.MISS && !clip.getBlockPos().equals(supportBelow)) continue;

                        BlockPos beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior,
                                playerReachable, reachableComplete);
                        if (beside != null && !failedAdjSpots.contains(beside)
                                && isSpotWalkableBudgeted(level, startFeet, beside, playerReachable, reachableComplete, aStarBudget, failedAdjSpots)) {
                            if (!beside.equals(startFeet) && !HumanNavigator.navigateTo(level, player, beside)) {
                                failedAdjSpots.add(beside);
                                failedColumns.add(colKey);
                                continue;
                            }
                            towerBase = groundBase;
                            besideBase = beside;
                            targetStandY = standY;
                            supportOnlyMode = false;
                            releaseAfterStack = false;
                            anchorTargetPos = floatPos;
                            bridgeDir = dir;
                            bridgeTargetPos = supportBelow;
                            escapeExitSpot = null;
                            selfTileEscape = false;
                            selfTileSneakCommitted = false;
                            breakAfterDescend = false;
                            workDoneOnCurrentTower = 0;
                            phase = Phase.WALK_TO_BASE;
                            phaseTicks = 0;
                            aimStarted = false;
                            settleTicks = 0;
                            baseSneakTicks = 0;
                            stackNoHitTicks = 0;
                            breakRetryCount = 0;
                            return true;
                        }
                        if (beside == null && reachableComplete) {
                            beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior, null, false);
                        }
                        if (beside != null) {
                            recordElevatedTowerGoal(beside, bridgeTotalExtra, floatPos);
                        }
                        failedColumns.add(colKey);
                        continue;
                    }
                }
            }
        }
        return false;
    }

    public static boolean tryPlanSideAnchor(LocalPlayer player, ClientLevel level,
                                            List<HighTarget> supportedTargets, List<HighTarget> floatingTargets) {
        return tryPlanSideAnchor(player, level, supportedTargets, floatingTargets, null, false);
    }

    public static boolean tryPlanSideAnchor(LocalPlayer player, ClientLevel level,
                                            List<HighTarget> supportedTargets, List<HighTarget> floatingTargets,
                                            Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE) return false;
        int availScaffolding = countHotbarScaffolding(player.getInventory());
        if (availScaffolding <= 0) return false;

        long deadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
        int[] aStarBudget = {4};
        Set<BlockPos> failedWalk = new HashSet<>();
        int maxSupported = Math.min(20, supportedTargets.size());
        int maxFloat = Math.min(24, floatingTargets.size());

        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            Set<Long> failedChecks = new HashSet<>();

            for (int i = 0; i < maxSupported; i++) {
                if (System.nanoTime() > deadline) return false;
                HighTarget target = supportedTargets.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadAnchor(tPos)) continue;
                Direction reqDir = RedstonePlacementRules.getRequiredSideSupportDirection(target.expectedState());
                if (reqDir == null) continue;
                if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(reqDir), reqDir.getOpposite(),
                        target.expectedState(), allowInterior, false, playerReachable, reachableComplete,
                        failedChecks, aStarBudget, failedWalk, deadline)) {
                    return true;
                }
            }

            for (int i = 0; i < maxSupported; i++) {
                if (System.nanoTime() > deadline) return false;
                HighTarget target = supportedTargets.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadAnchor(tPos)) continue;
                BlockState expected = target.expectedState();
                if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)
                        || RedstonePlacementRules.getRequiredSideSupportDirection(expected) != null) continue;
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if (System.nanoTime() > deadline) return false;
                    if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(d), d.getOpposite(),
                            expected, allowInterior, false, playerReachable, reachableComplete,
                            failedChecks, aStarBudget, failedWalk, deadline)) {
                        return true;
                    }
                }
            }

            for (int i = 0; i < maxFloat; i++) {
                if (System.nanoTime() > deadline) return false;
                HighTarget target = floatingTargets.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadAnchor(tPos)) continue;
                BlockState expected = target.expectedState();
                if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)) continue;

                Direction reqDir = RedstonePlacementRules.getRequiredSideSupportDirection(expected);
                if (reqDir != null) {
                    if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(reqDir), reqDir.getOpposite(),
                            expected, allowInterior, false, playerReachable, reachableComplete,
                            failedChecks, aStarBudget, failedWalk, deadline)) {
                        return true;
                    }
                    continue;
                }
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if (System.nanoTime() > deadline) return false;
                    if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(d), d.getOpposite(),
                            expected, allowInterior, false, playerReachable, reachableComplete,
                            failedChecks, aStarBudget, failedWalk, deadline)) {
                        return true;
                    }
                }
            }
        }

        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            Set<Long> failedChecks = new HashSet<>();

            for (int i = 0; i < maxSupported; i++) {
                if (System.nanoTime() > deadline) return false;
                HighTarget target = supportedTargets.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadAnchor(tPos)) continue;
                BlockState expected = target.expectedState();
                if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)) continue;

                Direction reqDir = RedstonePlacementRules.getRequiredSideSupportDirection(expected);
                if (reqDir == null
                        && !RedstonePlacementRules.wantsTopHalf(expected)
                        && !RedstonePlacementRules.usesDirectionalPlacement(expected)
                        && !RedstonePlacementRules.needsHorizontalSupport(level, tPos, expected)) continue;

                if (reqDir != null) {
                    if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(reqDir), reqDir.getOpposite(),
                            expected, allowInterior, true, playerReachable, reachableComplete,
                            failedChecks, aStarBudget, failedWalk, deadline)) {
                        return true;
                    }
                } else {
                    for (Direction d : Direction.Plane.HORIZONTAL) {
                        if (System.nanoTime() > deadline) return false;
                        if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(d), d.getOpposite(),
                                expected, allowInterior, true, playerReachable, reachableComplete,
                                failedChecks, aStarBudget, failedWalk, deadline)) {
                            return true;
                        }
                    }
                }
            }

            for (int i = 0; i < maxFloat; i++) {
                if (System.nanoTime() > deadline) return false;
                HighTarget target = floatingTargets.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadAnchor(tPos)) continue;
                BlockState expected = target.expectedState();
                if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)) continue;

                Direction reqDir = RedstonePlacementRules.getRequiredSideSupportDirection(expected);
                if (reqDir != null) {
                    if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(reqDir), reqDir.getOpposite(),
                            expected, allowInterior, true, playerReachable, reachableComplete,
                            failedChecks, aStarBudget, failedWalk, deadline)) {
                        return true;
                    }
                } else {
                    for (Direction d : Direction.Plane.HORIZONTAL) {
                        if (System.nanoTime() > deadline) return false;
                        if (tryCommitSideAnchor(player, level, availScaffolding, tPos, tPos.relative(d), d.getOpposite(),
                                expected, allowInterior, true, playerReachable, reachableComplete,
                                failedChecks, aStarBudget, failedWalk, deadline)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean tryCommitSideAnchor(LocalPlayer player, ClientLevel level, int availScaffolding,
                                               BlockPos tPos, BlockPos anchorPos, Direction clickedFace,
                                               BlockState expected, boolean allowInterior, boolean allowHighHandoff,
                                               Set<BlockPos> playerReachable, boolean reachableComplete,
                                               Set<Long> failedChecks, int[] aStarBudget, Set<BlockPos> failedWalk,
                                               long deadline) {
        long checkKey = anchorPos.asLong() ^ ((long) clickedFace.ordinal() << 56);
        if (failedChecks.contains(checkKey)) return false;

        if ((!allowInterior && BlueprintManager.isOccupiedByBlueprint(anchorPos))
                || !level.getBlockState(anchorPos).canBeReplaced()) {
            failedChecks.add(checkKey);
            return false;
        }

        int desiredTopY = anchorPos.getY() + 1;
        BlockPos groundBase = findSolidColumnBase(level, anchorPos.getX(), desiredTopY, anchorPos.getZ());
        if (groundBase == null) {
            failedChecks.add(checkKey);
            return false;
        }

        int heightNeeded = desiredTopY - groundBase.getY();
        int maxH = allowHighHandoff ? MAX_TOWER_HEIGHT : 5;
        if (heightNeeded < 1 || heightNeeded > maxH) {
            failedChecks.add(checkKey);
            return false;
        }

        int existingH = Math.max(0, getCurrentTowerTopY(level, groundBase) - groundBase.getY());
        if (!allowInterior && existingH == 0 && touchesAdjacentScaffolding(level, groundBase, desiredTopY)) {
            return false;
        }
        int extraNeeded = Math.max(0, heightNeeded - existingH);
        if (extraNeeded > availScaffolding) {
            failedChecks.add(checkKey);
            return false;
        }
        if (allowHighHandoff) {
            int totalScaff = SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.SCAFFOLDING);
            if (extraNeeded + Math.min(heightNeeded, 6) > totalScaff && placedTowerBases.isEmpty()) {
                failedChecks.add(checkKey);
                return false;
            }
        }

        if (isBadTower(new TowerKey(anchorPos.getX(), groundBase.getY(), desiredTopY, anchorPos.getZ()))) {
            failedChecks.add(checkKey);
            return false;
        }
        if (!isSupportColumnClear(level, groundBase, desiredTopY, allowInterior, tPos)) {
            failedChecks.add(checkKey);
            return false;
        }
        if (!allowHighHandoff && !hasGroundClickVantageForSideAnchor(level, player, tPos, anchorPos, groundBase,
                clickedFace, expected, playerReachable, reachableComplete, aStarBudget, failedWalk, deadline)) {
            failedChecks.add(checkKey);
            return false;
        }

        BlockPos beside = findSupportBesideSpot(level, player, groundBase, allowInterior,
                heightNeeded > 1, playerReachable, reachableComplete);
        if (beside != null && isSpotWalkableBudgeted(level, HumanNavigator.getPlayerFeetPos(player), beside,
                playerReachable, reachableComplete, aStarBudget, failedWalk)) {
            if (commitSupportAnchor(level, player, groundBase, beside, desiredTopY, tPos, allowHighHandoff)) {
                return true;
            }
        }
        if (beside == null && reachableComplete) {
            beside = findSupportBesideSpot(level, player, groundBase, allowInterior, heightNeeded > 1, null, false);
        }
        if (beside != null) {
            recordElevatedTowerGoal(beside, extraNeeded, tPos);
        }
        failedChecks.add(checkKey);
        return false;
    }

    private static boolean commitSupportAnchor(ClientLevel level, LocalPlayer player, BlockPos groundBase,
                                               BlockPos beside, int desiredTopY, BlockPos targetPos,
                                               boolean handoffToTowerAfterStack) {
        if (!beside.equals(HumanNavigator.getPlayerFeetPos(player))) {
            if (!HumanNavigator.navigateTo(level, player, beside)) {
                badTowerUntilTick.put(new TowerKey(groundBase.getX(), groundBase.getY(), desiredTopY, groundBase.getZ()), localTick + 300);
                return false;
            }
        }
        towerBase = groundBase;
        besideBase = beside;
        targetStandY = desiredTopY;
        supportOnlyMode = true;
        releaseAfterStack = handoffToTowerAfterStack;
        anchorTargetPos = targetPos;
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        escapeExitSpot = null;
        selfTileEscape = false;
        selfTileSneakCommitted = false;
        breakAfterDescend = false;
        supportWaitTicks = 0;
        workDoneOnCurrentTower = 0;
        phase = Phase.WALK_TO_BASE;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        baseSneakTicks = 0;
        stackNoHitTicks = 0;
        breakRetryCount = 0;
        return true;
    }

    private static boolean hasGroundClickVantageForSideAnchor(ClientLevel level, LocalPlayer player,
                                                              BlockPos tPos, BlockPos anchorPos, BlockPos groundBase,
                                                              Direction clickedFace, BlockState expected,
                                                              Set<BlockPos> playerReachable, boolean reachableComplete,
                                                              int[] aStarBudget, Set<BlockPos> failedWalk, long deadline) {
        boolean topHalf = RedstonePlacementRules.wantsTopHalf(expected);
        boolean bottomHalf = RedstonePlacementRules.wantsBottomHalf(expected);
        double[][] solidFacePts = bottomHalf
                ? new double[][]{{0.07, 0.26}, {0.93, 0.26}}
                : (topHalf
                ? new double[][]{{0.50, 0.935}, {0.07, 0.72}, {0.93, 0.72}}
                : new double[][]{{0.50, 0.935}, {0.07, 0.45}, {0.93, 0.45}});

        AABB lowerColumnBox = anchorPos.getY() > groundBase.getY()
                ? new AABB(anchorPos.getX() + 0.02, groundBase.getY(), anchorPos.getZ() + 0.02,
                        anchorPos.getX() + 0.98, anchorPos.getY() - 0.01, anchorPos.getZ() + 0.98)
                : null;

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);

        for (int dy = -4; dy <= 2; dy++) {
            double approxEyeDy = dy + EYE_HEIGHT - 0.5;
            double dySq = approxEyeDy * approxEyeDy;
            if (dySq > 20.5) continue;

            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int hSq = dx * dx + dz * dz;
                    if (hSq < 1 || hSq > 16 || hSq + dySq > 22.0) continue;
                    if (dx * clickedFace.getStepX() + dz * clickedFace.getStepZ() <= 0) continue;

                    BlockPos cand = anchorPos.offset(dx, dy, dz);
                    if (cand.equals(tPos) || cand.above().equals(tPos) || failedWalk.contains(cand)) continue;
                    boolean inReachSet = cand.equals(startFeet) || (playerReachable != null && playerReachable.contains(cand));
                    if (!inReachSet && playerReachable != null && reachableComplete) continue;
                    if (!HumanNavigator.isSurfaceOrDrySpot(level, cand)) continue;
                    if (System.nanoTime() > deadline) return false;

                    Vec3 eye = new Vec3(cand.getX() + 0.5, cand.getY() + EYE_HEIGHT, cand.getZ() + 0.5);

                    for (double[] fp : solidFacePts) {
                        double ox = (clickedFace == Direction.EAST) ? 0.99 : (clickedFace == Direction.WEST ? 0.01 : fp[0]);
                        double oz = (clickedFace == Direction.SOUTH) ? 0.99 : (clickedFace == Direction.NORTH ? 0.01 : fp[0]);
                        Vec3 facePt = new Vec3(anchorPos.getX() + ox, anchorPos.getY() + fp[1], anchorPos.getZ() + oz);
                        double maxPlaceReach = ReachCheck.getPlaceReach(4.25);
                        if (eye.distanceToSqr(facePt) > maxPlaceReach * maxPlaceReach) continue;

                        if (lowerColumnBox != null && lowerColumnBox.clip(eye, facePt).isPresent()) continue;
                        if (!RedstonePlacementRules.matchesPlacementRule(expected, clickedFace, eye, facePt)) continue;

                        BlockHitResult clip = level.clip(new ClipContext(eye, facePt, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                        if (clip.getType() == HitResult.Type.MISS || clip.getBlockPos().equals(anchorPos)) {
                            if (inReachSet) return true;
                            if (aStarBudget[0] > 0) {
                                aStarBudget[0]--;
                                if (HumanNavigator.computeAStarPath(level, startFeet, cand) != null) return true;
                                failedWalk.add(cand);
                            }
                            break;
                        }
                    }
                }
            }
        }
        return false;
    }

    public static boolean tryPlanTower(LocalPlayer player, ClientLevel level, List<HighTarget> highTargets,
                                       EyePlacementValidator validator) {
        return tryPlanTower(player, level, highTargets, validator, null, false);
    }

    public static boolean tryPlanTower(LocalPlayer player, ClientLevel level, List<HighTarget> highTargets,
                                       EyePlacementValidator validator,
                                       Set<BlockPos> playerReachable, boolean reachableComplete) {
        lastElevatedTowerGoals.clear();
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE) return false;

        placedTowerBases.removeIf(p -> level.isLoaded(p) && !level.getBlockState(p).is(Blocks.SCAFFOLDING));
        int availScaffolding = countHotbarScaffolding(player.getInventory());
        int totalScaffolding = SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.SCAFFOLDING);
        if (availScaffolding <= 0 && placedTowerBases.isEmpty()) return false;

        int[] defaultYOrder = {0, -1, -2, 1, -3, 2, -4};
        int[] upwardLookYOrder = {-2, -3, -4, -1, 0, 1, 2};
        int[] downwardLookYOrder = {1, 2, 0, -1, -2, -3, -4};
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);

        record TowerCandidate(BlockPos base, BlockPos beside, int desiredY, BlockPos targetPos, double score) {}
        TowerCandidate bestDirect = null;
        List<TowerCandidate> unverifiedDirect = new ArrayList<>();
        Set<BlockPos> seenUnverifiedBeside = new HashSet<>();
        Set<BlockPos> seenElevatedBeside = new HashSet<>();
        int validHitCols = 0, noBesideCols = 0, budgetBreaks = 0;

        Map<Long, BlockPos> solidBaseMemo = new HashMap<>();
        int maxChecks = Math.min(32, highTargets.size());
        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            if (allowInterior && bestDirect != null) break;
            long passDeadline = System.nanoTime() + PLANNER_BUDGET_NANOS;

            targetLoop:
            for (int i = 0; i < maxChecks; i++) {
                if (System.nanoTime() > passDeadline) {
                    budgetBreaks++;
                    break targetLoop;
                }
                HighTarget target = highTargets.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadTowerTarget(tPos)) continue;

                boolean needsUpLook = RedstonePlacementRules.requiresUpwardLook6Way(target.expectedState());
                boolean needsDownLook = RedstonePlacementRules.requiresDownwardLook6Way(target.expectedState());
                int[] yOffsetOrder = (needsUpLook || RedstonePlacementRules.isCeilingDependent(target.expectedState()))
                        ? upwardLookYOrder : (needsDownLook ? downwardLookYOrder : defaultYOrder);

                for (int standYOffset : yOffsetOrder) {
                    int desiredY = tPos.getY() + standYOffset;
                    double eyeY = desiredY + EYE_HEIGHT;
                    if (needsUpLook && eyeY > tPos.getY() + 0.95) continue;
                    if (needsDownLook && eyeY < tPos.getY() + 0.05) continue;
                    for (int dx = -3; dx <= 3; dx++) {
                        for (int dz = -3; dz <= 3; dz++) {
                            if (System.nanoTime() > passDeadline) {
                                budgetBreaks++;
                                break targetLoop;
                            }
                            int hSq = dx * dx + dz * dz;
                            if ((hSq < 1 && standYOffset > -2) || hSq > 13) continue;

                            int colX = tPos.getX() + dx;
                            int colZ = tPos.getZ() + dz;
                            Vec3 topEyePre = new Vec3(colX + 0.5, eyeY, colZ + 0.5);
                            if (topEyePre.distanceToSqr(tPos.getX() + 0.5, tPos.getY() + 0.5, tPos.getZ() + 0.5) > 5.15 * 5.15) {
                                continue;
                            }
                            long baseKey = BlockPos.asLong(colX, desiredY, colZ);
                            BlockPos groundBase;
                            if (solidBaseMemo.containsKey(baseKey)) {
                                groundBase = solidBaseMemo.get(baseKey);
                            } else {
                                groundBase = findSolidColumnBase(level, colX, desiredY, colZ);
                                solidBaseMemo.put(baseKey, groundBase);
                            }
                            if (groundBase == null) continue;

                            int heightNeeded = desiredY - groundBase.getY();
                            if (heightNeeded < 1 || heightNeeded > MAX_TOWER_HEIGHT) continue;
                            int existingH = Math.max(0, getCurrentTowerTopY(level, groundBase) - groundBase.getY());
                            int extraNeeded = Math.max(0, heightNeeded - existingH);
                            if (extraNeeded > availScaffolding && extraNeeded > totalScaffolding) continue;
                            if (!allowInterior && existingH == 0 && touchesAdjacentScaffolding(level, groundBase, desiredY)) continue;

                            if (isBadTower(new TowerKey(colX, groundBase.getY(), desiredY, colZ))) continue;
                            if (!isColumnClearForTower(level, groundBase, desiredY, allowInterior, tPos)) continue;
                            if (target.expectedState().getBlock() instanceof TripWireHookBlock
                                    && target.expectedState().hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                                BlockPos frontOfHook = tPos.relative(target.expectedState().getValue(BlockStateProperties.HORIZONTAL_FACING));
                                if (colX == frontOfHook.getX() && colZ == frontOfHook.getZ()
                                        && groundBase.getY() <= tPos.getY() && desiredY > tPos.getY()) {
                                    continue;
                                }
                            }

                            Vec3 topEye = new Vec3(colX + 0.5, desiredY + EYE_HEIGHT, colZ + 0.5);
                            Vec3 hitPoint = validator.findPlaceHitFrom(topEye, tPos, target.expectedState());
                            if (hitPoint == null) continue;

                            AABB futureColumn = new AABB(colX - 0.02, groundBase.getY(), colZ - 0.02,
                                    colX + 1.02, desiredY + 0.02, colZ + 1.02);
                            if (futureColumn.clip(topEye, hitPoint).isPresent()) continue;
                            if (RedstonePlacementRules.mayNeedSneakAt(level, tPos, target.expectedState())
                                    && futureColumn.clip(topEye.subtract(0.0, 0.53, 0.0), hitPoint).isPresent()) {
                                continue;
                            }
                            validHitCols++;

                            boolean needsStack = extraNeeded > 0;
                            BlockPos beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior,
                                    playerReachable, reachableComplete, needsStack);

                            boolean directlyReachable = beside != null
                                    && (beside.equals(startFeet) || (playerReachable != null && playerReachable.contains(beside)));

                            if (directlyReachable) {
                                if (extraNeeded > availScaffolding) continue;
                                double playerDist = Math.sqrt(player.position().distanceToSqr(
                                        beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                                double waterPenalty = (HumanNavigator.isWaterFluid(level, groundBase) ? 4.5 : 0.0)
                                        + (!HumanNavigator.isWalkableSpot(level, beside) ? 3.0 : 0.0);
                                double score = (existingH > 0 ? -18.0 : 0.0)
                                        + extraNeeded * 1.35
                                        + Math.abs(Math.sqrt(hSq) - 1.8) * 1.5
                                        + Math.abs(standYOffset) * 1.15
                                        + (standYOffset > 0 ? 0.9 : 0.0)
                                        + playerDist * 0.4
                                        + waterPenalty
                                        + (BlueprintManager.isInsideBlueprintBounds(groundBase) ? 28.0 : 0.0)
                                        + (allowInterior ? 10.0 : 0.0);
                                if (bestDirect == null || score < bestDirect.score()) {
                                    bestDirect = new TowerCandidate(groundBase, beside, desiredY, tPos, score);
                                }
                            } else {
                                if (beside == null && reachableComplete) {
                                    beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior,
                                            null, false, needsStack);
                                }
                                if (beside == null) {
                                    noBesideCols++;
                                    continue;
                                }

                                if (!reachableComplete && extraNeeded <= availScaffolding
                                        && unverifiedDirect.size() < 64 && seenUnverifiedBeside.add(beside)) {
                                    double playerDist = Math.sqrt(player.position().distanceToSqr(
                                            beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                                    double waterPenalty = (HumanNavigator.isWaterFluid(level, groundBase) ? 4.5 : 0.0)
                                            + (!HumanNavigator.isWalkableSpot(level, beside) ? 3.0 : 0.0);
                                    double yGapPenalty = Math.abs(beside.getY() - startFeet.getY()) * 3.0;
                                    double score = (existingH > 0 ? -18.0 : 0.0)
                                            + extraNeeded * 1.35
                                            + Math.abs(Math.sqrt(hSq) - 1.8) * 1.5
                                            + Math.abs(standYOffset) * 1.15
                                            + playerDist * 0.4
                                            + yGapPenalty
                                            + waterPenalty
                                            + (BlueprintManager.isInsideBlueprintBounds(groundBase) ? 28.0 : 0.0)
                                            + (allowInterior ? 10.0 : 0.0);
                                    unverifiedDirect.add(new TowerCandidate(groundBase, beside, desiredY, tPos, score));
                                }
                                if (extraNeeded <= totalScaffolding && lastElevatedTowerGoals.size() < 32
                                        && seenElevatedBeside.add(beside)) {
                                    lastElevatedTowerGoals.add(new ElevatedTowerGoal(beside.immutable(), extraNeeded, tPos.immutable()));
                                }
                            }
                        }
                    }
                }
                if (bestDirect != null) break;
            }
        }

        if (bestDirect != null) {
            return commitDirectTower(level, player, startFeet, bestDirect.base(), bestDirect.beside(),
                    bestDirect.desiredY(), bestDirect.targetPos());
        }

        if (!unverifiedDirect.isEmpty()) {
            unverifiedDirect.sort(Comparator.comparingDouble(TowerCandidate::score));
            long aStarDeadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
            int[] aStarBudget = {8};
            Set<BlockPos> failedAdjSpots = new HashSet<>();
            for (TowerCandidate cand : unverifiedDirect) {
                if (System.nanoTime() > aStarDeadline || aStarBudget[0] <= 0) break;
                if (failedAdjSpots.contains(cand.beside())) continue;
                if (isSpotWalkableBudgeted(level, startFeet, cand.beside(), playerReachable, reachableComplete, aStarBudget, failedAdjSpots)) {
                    if (commitDirectTower(level, player, startFeet, cand.base(), cand.beside(),
                            cand.desiredY(), cand.targetPos())) {
                        return true;
                    }
                    failedAdjSpots.add(cand.beside());
                }
            }
        }
        lastPlannerDiag = "tower(targets=" + maxChecks + ",validCols=" + validHitCols
                + ",noBeside=" + noBesideCols + ",unverif=" + unverifiedDirect.size()
                + ",elevGoals=" + lastElevatedTowerGoals.size() + ",timeouts=" + budgetBreaks + ")";
        return false;
    }

    private static boolean commitDirectTower(ClientLevel level, LocalPlayer player, BlockPos startFeet,
                                             BlockPos groundBase, BlockPos beside, int desiredY, BlockPos tPos) {
        towerBase = groundBase;
        besideBase = beside;
        targetStandY = desiredY;
        supportOnlyMode = false;
        releaseAfterStack = false;
        anchorTargetPos = tPos;
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        escapeExitSpot = null;
        selfTileEscape = false;
        breakAfterDescend = false;
        workDoneOnCurrentTower = 0;
        phase = Phase.WALK_TO_BASE;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        baseSneakTicks = 0;
        stackNoHitTicks = 0;
        lastStackTopY = Integer.MIN_VALUE;
        stackStallTicks = 0;
        breakRetryCount = 0;

        if (!beside.equals(startFeet)) {
            if (!HumanNavigator.navigateTo(level, player, beside)) {
                reset(Minecraft.getInstance());
                return false;
            }
        }
        return true;
    }

    /**
     * Plans a grounded Bamboo Scaffolding tower up to 5 horizontal blocks away from a high target's
     * standing vantage, then extends a walkable 1–5 block scaffolding bridge straight to that vantage.
     * Solves high overhangs and blocks sitting over redstone, slabs, glass, or machines!
     */
    public static boolean tryPlanTowerBridge(LocalPlayer player, ClientLevel level, List<HighTarget> highTargets,
                                             EyePlacementValidator validator,
                                             Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE || highTargets == null || highTargets.isEmpty()) {
            return false;
        }
        int availScaffolding = countHotbarScaffolding(player.getInventory());
        if (availScaffolding < 2) return false;

        int[] defaultYOrder = {0, -1, -2, 1, -3, 2, -4};
        int[] upwardLookYOrder = {-2, -3, -4, -1, 0, 1, 2};
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        int[] aStarBudget = {6};
        Set<BlockPos> failedWalk = new HashSet<>();

        record BridgePlan(BlockPos base, BlockPos beside, int desiredY, Direction dir,
                          BlockPos bridgeEnd, BlockPos standPos, BlockPos targetPos, double score) {}
        BridgePlan best = null;
        int maxChecks = Math.min(20, highTargets.size());

        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            if (allowInterior && best != null) break;
            long passDeadline = System.nanoTime() + PLANNER_BUDGET_NANOS;

            outer:
            for (int i = 0; i < maxChecks; i++) {
                if (System.nanoTime() > passDeadline) break outer;
                HighTarget target = highTargets.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadTowerTarget(tPos)) continue;

                boolean needsUpLook = RedstonePlacementRules.requiresUpwardLook6Way(target.expectedState());
                int[] yOrder = (needsUpLook || RedstonePlacementRules.isCeilingDependent(target.expectedState()))
                        ? upwardLookYOrder : defaultYOrder;

                for (int standYOffset : yOrder) {
                    int desiredY = tPos.getY() + standYOffset;
                    double eyeY = desiredY + EYE_HEIGHT;
                    if (needsUpLook && eyeY > tPos.getY() + 0.95) continue;

                    for (int dx = -3; dx <= 3; dx++) {
                        for (int dz = -3; dz <= 3; dz++) {
                            if (System.nanoTime() > passDeadline) break outer;
                            int hSq = dx * dx + dz * dz;
                            if ((hSq < 1 && standYOffset > -2) || hSq > 13) continue;

                            BlockPos standPos = new BlockPos(tPos.getX() + dx, desiredY, tPos.getZ() + dz);
                            BlockPos bridgeEnd = standPos.below();
                            if (bridgeEnd.equals(tPos) || standPos.equals(tPos) || standPos.above().equals(tPos)) continue;
                            if (!HumanNavigator.isPassableBlock(level, standPos)
                                    || !HumanNavigator.isPassableBlock(level, standPos.above())) continue;
                            if (isUnsafeMachineScaffoldCell(level, bridgeEnd) || !isScaffoldFluidAllowed(level, bridgeEnd)) continue;
                            if (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(bridgeEnd)
                                    || BlueprintManager.isInsideBlueprintBounds(bridgeEnd))) continue;
                            BlockState endState = level.getBlockState(bridgeEnd);
                            if (!endState.canBeReplaced() && !endState.is(Blocks.SCAFFOLDING)) continue;

                            Vec3 standEye = new Vec3(standPos.getX() + 0.5, eyeY, standPos.getZ() + 0.5);
                            if (standEye.distanceToSqr(tPos.getX() + 0.5, tPos.getY() + 0.5, tPos.getZ() + 0.5) > 5.15 * 5.15) {
                                continue;
                            }
                            Vec3 hitPoint = validator.findPlaceHitFrom(standEye, tPos, target.expectedState());
                            if (hitPoint == null) continue;

                            for (Direction dir : Direction.Plane.HORIZONTAL) {
                                for (int dist = 1; dist <= 5; dist++) {
                                    if (System.nanoTime() > passDeadline) break outer;
                                    BlockPos towerTop = bridgeEnd.relative(dir.getOpposite(), dist);
                                    BlockPos groundBase = findSolidColumnBase(level, towerTop.getX(), desiredY, towerTop.getZ());
                                    if (groundBase == null) continue;
                                    int heightNeeded = desiredY - groundBase.getY();
                                    if (heightNeeded < 1 || heightNeeded > MAX_TOWER_HEIGHT) continue;
                                    int existingH = Math.max(0, getCurrentTowerTopY(level, groundBase) - groundBase.getY());
                                    if (isBadTower(new TowerKey(towerTop.getX(), groundBase.getY(), desiredY, towerTop.getZ()))) continue;
                                    if (!isColumnClearForTower(level, groundBase, desiredY, allowInterior, tPos)) continue;

                                    boolean stripOk = true;
                                    int bridgeExtra = 0;
                                    for (int s = 1; s <= dist; s++) {
                                        BlockPos p = towerTop.relative(dir, s);
                                        if (p.equals(tPos) || isUnsafeMachineScaffoldCell(level, p)
                                                || !isScaffoldFluidAllowed(level, p)
                                                || (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(p)
                                                || BlueprintManager.isInsideBlueprintBounds(p)))
                                                || !HumanNavigator.isPassableBlock(level, p.above())
                                                || !HumanNavigator.isPassableBlock(level, p.above(2))) {
                                            stripOk = false;
                                            break;
                                        }
                                        BlockState st = level.getBlockState(p);
                                        if (st.is(Blocks.SCAFFOLDING)) continue;
                                        if (!st.canBeReplaced()) {
                                            stripOk = false;
                                            break;
                                        }
                                        bridgeExtra++;
                                    }
                                    if (!stripOk) continue;

                                    int totalExtra = Math.max(0, heightNeeded - existingH) + bridgeExtra;
                                    if (totalExtra > availScaffolding) continue;

                                    AABB colBox = new AABB(towerTop.getX() - 0.02, groundBase.getY(), towerTop.getZ() - 0.02,
                                            towerTop.getX() + 1.02, desiredY + 0.02, towerTop.getZ() + 1.02);
                                    if (colBox.clip(standEye, hitPoint).isPresent()) continue;
                                    AABB beamBox = new AABB(
                                            Math.min(towerTop.getX(), bridgeEnd.getX()) - 0.02, bridgeEnd.getY(),
                                            Math.min(towerTop.getZ(), bridgeEnd.getZ()) - 0.02,
                                            Math.max(towerTop.getX(), bridgeEnd.getX()) + 1.02, bridgeEnd.getY() + 1.02,
                                            Math.max(towerTop.getZ(), bridgeEnd.getZ()) + 1.02);
                                    if (beamBox.clip(standEye, hitPoint).isPresent()) continue;

                                    BlockPos beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior,
                                            playerReachable, reachableComplete, Math.max(0, heightNeeded - existingH) > 0);
                                    if (beside == null || !isSpotWalkableBudgeted(level, startFeet, beside,
                                            playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                                        continue;
                                    }

                                    double playerDist = Math.sqrt(player.position().distanceToSqr(
                                            beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                                    double score = totalExtra * 1.6 + dist * 2.4 + playerDist * 0.4
                                            + (BlueprintManager.isInsideBlueprintBounds(groundBase) ? 24.0 : 0.0)
                                            + (allowInterior ? 10.0 : 0.0)
                                            + (existingH > 0 ? -12.0 : 0.0);
                                    if (best == null || score < best.score()) {
                                        best = new BridgePlan(groundBase, beside, desiredY, dir, bridgeEnd, standPos, tPos, score);
                                    }
                                    break;
                                }
                            }
                        }
                    }
                }
                if (best != null) break outer;
            }
        }

        if (best == null) return false;
        if (!best.beside().equals(startFeet) && !HumanNavigator.navigateTo(level, player, best.beside())) {
            badTowerUntilTick.put(new TowerKey(best.base().getX(), best.base().getY(), best.desiredY(), best.base().getZ()), localTick + 300);
            return false;
        }
        towerBase = best.base().immutable();
        besideBase = best.beside().immutable();
        targetStandY = best.desiredY();
        supportOnlyMode = false;
        releaseAfterStack = false;
        anchorTargetPos = best.targetPos().immutable();
        bridgeDir = best.dir();
        bridgeTargetPos = best.bridgeEnd().immutable();
        bridgeStandPos = best.standPos().immutable();
        escapeExitSpot = best.standPos().immutable();
        selfTileEscape = false;
        selfTileSneakCommitted = false;
        breakAfterDescend = false;
        workDoneOnCurrentTower = 0;
        phase = Phase.WALK_TO_BASE;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        baseSneakTicks = 0;
        stackNoHitTicks = 0;
        lastStackTopY = Integer.MIN_VALUE;
        stackStallTicks = 0;
        breakRetryCount = 0;
        SleekClient.debugLog("[Sleek] Planned walkable scaffold bridge {} -> {} (len={}) for {}",
                towerBase.toShortString(), bridgeStandPos.toShortString(),
                Math.abs(best.bridgeEnd().getX() - towerBase.getX()) + Math.abs(best.bridgeEnd().getZ() - towerBase.getZ()),
                anchorTargetPos.toShortString());
        return true;
    }

    public static boolean tryPlanElevatedTowerClimb(LocalPlayer player, ClientLevel level,
                                                    Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE || lastElevatedTowerGoals.isEmpty()) {
            return false;
        }

        refreshPlacedTowersRegistry(level, false);
        int availHotbar = countHotbarScaffolding(player.getInventory());
        int totalScaff = SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.SCAFFOLDING);
        if (availHotbar <= 0 && placedTowerBases.isEmpty()) return false;

        long deadline = System.nanoTime() + 10_000_000L;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> alreadyFlooded = new HashSet<>();
        Set<BlockPos> failedBeside = new HashSet<>();

        List<ElevatedTowerGoal> frontierGoals = new ArrayList<>(lastElevatedTowerGoals);
        frontierGoals.sort(Comparator.comparingInt(ElevatedTowerGoal::upperExtraNeeded));

        for (int hop = 0; hop < 3 && !frontierGoals.isEmpty(); hop++) {
            if (System.nanoTime() > deadline) break;
            List<PlatformAccessPlan> candidates = new ArrayList<>();
            int maxGoals = Math.min(8, frontierGoals.size());

            for (int g = 0; g < maxGoals; g++) {
                if (System.nanoTime() > deadline) break;
                ElevatedTowerGoal goal = frontierGoals.get(g);
                if (alreadyFlooded.contains(goal.beside()) || isBadRoofExit(goal.beside())) continue;

                Set<BlockPos> platform = HumanNavigator.floodReverseReachable(level, goal.beside(), 480);
                alreadyFlooded.addAll(platform);
                if (platform.isEmpty() || platform.contains(startFeet)) continue;

                collectPlatformAccessCandidates(player, level, platform, goal.beside(), goal.targetPos(),
                        goal.upperExtraNeeded(), availHotbar, totalScaff, playerReachable, reachableComplete,
                        deadline, candidates);
                if (candidates.stream().anyMatch(c -> c.beside().equals(startFeet)
                        || (playerReachable != null && playerReachable.contains(c.beside())))) {
                    break;
                }
            }

            if (candidates.isEmpty()) break;

            candidates.sort(Comparator
                    .<PlatformAccessPlan>comparingInt(c -> (c.beside().equals(startFeet)
                            || (playerReachable != null && playerReachable.contains(c.beside()))) ? 0 : 1)
                    .thenComparingInt(c -> Math.abs(c.beside().getY() - startFeet.getY()))
                    .thenComparingDouble(PlatformAccessPlan::score));

            int[] aStarBudget = {6};
            List<ElevatedTowerGoal> nextHopGoals = new ArrayList<>();
            Set<BlockPos> seenNextHop = new HashSet<>();
            for (PlatformAccessPlan cand : candidates) {
                if (failedBeside.contains(cand.beside())) continue;
                if (isSpotWalkableBudgeted(level, startFeet, cand.beside(), playerReachable, reachableComplete, aStarBudget, failedBeside)) {
                    if (commitPlatformAccessPlan(player, level, startFeet, cand, false)) {
                        SleekClient.debugLog("[Sleek] Planned multi-story climb (hop={}) via {} -> exit {}",
                                hop, cand.base().toShortString(), cand.exitSpot().toShortString());
                        return true;
                    }
                    failedBeside.add(cand.beside());
                    continue;
                }
                if (hop < 2 && nextHopGoals.size() < 8 && !alreadyFlooded.contains(cand.beside())
                        && seenNextHop.add(cand.beside())) {
                    int hopCost = Math.max(0, cand.standY() - cand.base().getY());
                    nextHopGoals.add(new ElevatedTowerGoal(cand.beside().immutable(), hopCost, cand.targetPos()));
                }
            }
            frontierGoals = nextHopGoals;
        }
        return false;
    }

    private static void collectPlatformAccessCandidates(LocalPlayer player, ClientLevel level,
                                                        Set<BlockPos> platform, BlockPos platformFocus,
                                                        BlockPos targetPos, int reserveScaffAfterClimb,
                                                        int availHotbar, int totalScaff,
                                                        Set<BlockPos> playerReachable, boolean reachableComplete,
                                                        long deadline, List<PlatformAccessPlan> candidates) {
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        boolean foundDirectAccess = false;

        for (BlockPos existingBase : placedTowerBases) {
            if (System.nanoTime() > deadline) break;
            if (isBadEscape(existingBase) || !level.getBlockState(existingBase).is(Blocks.SCAFFOLDING)) continue;
            int topY = getCurrentTowerTopY(level, existingBase);

            for (Direction d : Direction.Plane.HORIZONTAL) {
                int ex = existingBase.getX() + d.getStepX();
                int ez = existingBase.getZ() + d.getStepZ();
                for (int dy = -1; dy <= 4; dy++) {
                    int edgeY = topY + dy;
                    BlockPos edgeSpot = new BlockPos(ex, edgeY, ez);
                    if (!platform.contains(edgeSpot) || isBadRoofExit(edgeSpot)) continue;

                    int desiredStandY = Math.max(topY, edgeY);
                    if (desiredStandY - edgeY > 1) continue;
                    int heightNeeded = desiredStandY - existingBase.getY();
                    if (heightNeeded < 1 || heightNeeded > MAX_TOWER_HEIGHT) continue;
                    int extraNeeded = Math.max(0, desiredStandY - topY);
                    if (extraNeeded > availHotbar || extraNeeded + reserveScaffAfterClimb > totalScaff) continue;
                    if (isBadTower(new TowerKey(existingBase.getX(), existingBase.getY(), desiredStandY, existingBase.getZ()))) continue;
                    if (!isColumnClearForTower(level, existingBase, desiredStandY, true, targetPos)) continue;

                    BlockPos beside = findAdjacentSpotCandidate(level, player, existingBase, true,
                            playerReachable, reachableComplete, extraNeeded > 0);
                    if (beside == null) continue;

                    boolean inReach = beside.equals(startFeet) || (playerReachable != null && playerReachable.contains(beside));
                    if (inReach) foundDirectAccess = true;
                    double distToBase = Math.sqrt(player.position().distanceToSqr(
                            beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                    double roofWalkDist = Math.sqrt(edgeSpot.distSqr(platformFocus));
                    double reachBonus = inReach ? -5.0 : (4.0 + Math.abs(beside.getY() - startFeet.getY()) * 2.5);
                    double lavaExitPenalty = HumanNavigator.isAdjacentToLava(level, edgeSpot) ? 45.0 : 0.0;
                    double score = -12.0 + extraNeeded * 2.2 + distToBase + roofWalkDist * 0.5 + reachBonus + lavaExitPenalty;
                    candidates.add(new PlatformAccessPlan(existingBase, beside, desiredStandY, edgeSpot, targetPos, null, null, score));
                    break;
                }
            }
        }

        for (int pass = 0; pass < 2; pass++) {
            boolean allowInterior = (pass == 1);
            if (allowInterior && foundDirectAccess) break;
            long passDeadline = System.nanoTime() + PLANNER_BUDGET_NANOS;

            for (BlockPos edgeSpot : platform) {
                if (System.nanoTime() > passDeadline) break;
                if (isBadRoofExit(edgeSpot)) continue;
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    BlockPos towerTopAir = edgeSpot.relative(d);
                    if (platform.contains(towerTopAir)) continue;

                    for (int standDy : new int[]{0, 1, -1}) {
                        int desiredStandY = edgeSpot.getY() + standDy;
                        if (standDy == 1 && !HumanNavigator.isTraversableBlock(level, edgeSpot.above(2))) continue;
                        if (standDy == -1 && !HumanNavigator.isPassableBlock(level, new BlockPos(towerTopAir.getX(), desiredStandY + 2, towerTopAir.getZ()))) continue;

                        BlockPos groundBase = findSolidColumnBase(level, towerTopAir.getX(), desiredStandY, towerTopAir.getZ());
                        if (groundBase != null && !isBadEscape(groundBase)) {
                            int heightNeeded = desiredStandY - groundBase.getY();
                            if (heightNeeded >= 1 && heightNeeded <= MAX_TOWER_HEIGHT) {
                                int existingH = Math.max(0, getCurrentTowerTopY(level, groundBase) - groundBase.getY());
                                int extraNeeded = Math.max(0, heightNeeded - existingH);
                                if (extraNeeded <= availHotbar && extraNeeded + reserveScaffAfterClimb <= totalScaff
                                        && !isBadTower(new TowerKey(towerTopAir.getX(), groundBase.getY(), desiredStandY, towerTopAir.getZ()))
                                        && isColumnClearForTower(level, groundBase, desiredStandY, allowInterior, targetPos)) {
                                    BlockPos beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior,
                                            playerReachable, reachableComplete, extraNeeded > 0);
                                    if (beside != null) {
                                        boolean inReach = beside.equals(startFeet) || (playerReachable != null && playerReachable.contains(beside));
                                        if (inReach) foundDirectAccess = true;
                                        double distToBase = Math.sqrt(player.position().distanceToSqr(
                                                beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                                        double roofWalkDist = Math.sqrt(edgeSpot.distSqr(platformFocus));
                                        double reachBonus = inReach ? -4.0 : (4.0 + Math.abs(beside.getY() - startFeet.getY()) * 2.5);
                                        double waterPenalty = (HumanNavigator.isWaterFluid(level, groundBase) ? 4.5 : 0.0)
                                                + (!HumanNavigator.isWalkableSpot(level, beside) ? 3.0 : 0.0);
                                        double lavaExitPenalty = HumanNavigator.isAdjacentToLava(level, edgeSpot) ? 45.0 : 0.0;
                                        double insideBoundsPenalty = BlueprintManager.isInsideBlueprintBounds(groundBase) ? 28.0 : 0.0;
                                        double score = extraNeeded * 2.2 + distToBase + roofWalkDist * 0.55 + reachBonus + waterPenalty + lavaExitPenalty + insideBoundsPenalty
                                                + (standDy != 0 ? 1.8 : 0.0)
                                                + (allowInterior ? 8.0 : 0.0) + (existingH > 0 ? -8.0 : 0.0);
                                        candidates.add(new PlatformAccessPlan(groundBase, beside, desiredStandY, edgeSpot, targetPos, null, null, score));
                                        break;
                                    }
                                }
                            }
                        }

                        // Overhang fallback: place grounded tower 2–4 blocks clear of the overhang & bridge horizontally to edgeSpot!
                        if (standDy == 0 && availHotbar >= 3) {
                            BlockPos bridgeEnd = new BlockPos(towerTopAir.getX(), desiredStandY - 1, towerTopAir.getZ());
                            Direction towardEdge = d.getOpposite();
                            for (int dist = 2; dist <= 4; dist++) {
                                BlockPos farTopAir = edgeSpot.relative(d, dist);
                                BlockPos farBase = findSolidColumnBase(level, farTopAir.getX(), desiredStandY, farTopAir.getZ());
                                if (farBase == null || isBadEscape(farBase)) continue;
                                int fh = desiredStandY - farBase.getY();
                                if (fh < 1 || fh > MAX_TOWER_HEIGHT) continue;
                                int fExisting = Math.max(0, getCurrentTowerTopY(level, farBase) - farBase.getY());
                                if (isBadTower(new TowerKey(farTopAir.getX(), farBase.getY(), desiredStandY, farTopAir.getZ()))) continue;
                                if (!isColumnClearForTower(level, farBase, desiredStandY, allowInterior, targetPos)) continue;

                                boolean stripOk = true;
                                int bExtra = 0;
                                BlockPos farTopBlock = new BlockPos(farTopAir.getX(), desiredStandY - 1, farTopAir.getZ());
                                for (int s = 1; s < dist; s++) {
                                    BlockPos bp = farTopBlock.relative(towardEdge, s);
                                    if (isUnsafeMachineScaffoldCell(level, bp) || !isScaffoldFluidAllowed(level, bp)
                                            || (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(bp) || BlueprintManager.isInsideBlueprintBounds(bp)))
                                            || !HumanNavigator.isPassableBlock(level, bp.above())
                                            || !HumanNavigator.isPassableBlock(level, bp.above(2))) {
                                        stripOk = false;
                                        break;
                                    }
                                    BlockState bst = level.getBlockState(bp);
                                    if (bst.is(Blocks.SCAFFOLDING)) continue;
                                    if (!bst.canBeReplaced()) { stripOk = false; break; }
                                    bExtra++;
                                }
                                if (!stripOk) continue;
                                int totExtra = Math.max(0, fh - fExisting) + bExtra;
                                if (totExtra > availHotbar || totExtra + reserveScaffAfterClimb > totalScaff) continue;

                                BlockPos beside = findAdjacentSpotCandidate(level, player, farBase, allowInterior,
                                        playerReachable, reachableComplete, Math.max(0, fh - fExisting) > 0);
                                if (beside == null) continue;
                                boolean inReach = beside.equals(startFeet) || (playerReachable != null && playerReachable.contains(beside));
                                if (inReach) foundDirectAccess = true;
                                double distToBase = Math.sqrt(player.position().distanceToSqr(
                                        beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                                double roofWalkDist = Math.sqrt(edgeSpot.distSqr(platformFocus));
                                double reachBonus = inReach ? -3.0 : (4.0 + Math.abs(beside.getY() - startFeet.getY()) * 2.5);
                                double score = totExtra * 2.3 + dist * 3.5 + distToBase + roofWalkDist * 0.55 + reachBonus
                                        + (allowInterior ? 8.0 : 0.0) + (fExisting > 0 ? -8.0 : 0.0);
                                candidates.add(new PlatformAccessPlan(farBase, beside, desiredStandY, edgeSpot,
                                        targetPos, towardEdge, bridgeEnd.immutable(), score));
                                break;
                            }
                        }
                    }
                }
            }
        }
    }

    private static boolean commitPlatformAccessPlan(LocalPlayer player, ClientLevel level, BlockPos startFeet,
                                                    PlatformAccessPlan best, boolean forShaft) {
        towerBase = best.base();
        besideBase = best.beside();
        targetStandY = best.standY();
        escapeExitSpot = best.exitSpot();
        selfTileEscape = false;
        supportOnlyMode = false;
        releaseAfterStack = false;
        shaftMode = forShaft;
        anchorTargetPos = best.targetPos();
        bridgeDir = best.bridgeDir();
        bridgeTargetPos = best.bridgeEnd();
        bridgeStandPos = null;
        breakAfterDescend = false;
        workDoneOnCurrentTower = 1;
        phase = Phase.WALK_TO_BASE;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        baseSneakTicks = 0;
        stackNoHitTicks = 0;
        lastStackTopY = Integer.MIN_VALUE;
        stackStallTicks = 0;
        breakRetryCount = 0;

        if (!best.beside().equals(startFeet)) {
            if (!HumanNavigator.navigateTo(level, player, best.beside())) {
                badEscapeUntilTick.put(best.base(), localTick + 400);
                reset(Minecraft.getInstance());
                return false;
            }
        }
        return true;
    }

    public static boolean tryPlanPlatformClimb(LocalPlayer player, ClientLevel level,
                                               List<HighTarget> highTargets, VantageProvider vantageProvider) {
        return tryPlanPlatformClimb(player, level, highTargets, vantageProvider, null, false);
    }

    public static boolean tryPlanPlatformClimb(LocalPlayer player, ClientLevel level,
                                               List<HighTarget> highTargets, VantageProvider vantageProvider,
                                               Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE) return false;

        placedTowerBases.removeIf(p -> level.isLoaded(p) && !level.getBlockState(p).is(Blocks.SCAFFOLDING));
        int availScaffolding = countHotbarScaffolding(player.getInventory());
        if (availScaffolding <= 0 && placedTowerBases.isEmpty()) return false;

        long deadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> alreadyFloodedVantages = new HashSet<>();
        List<PlatformAccessPlan> candidates = new ArrayList<>();

        int maxTargets = Math.min(16, highTargets.size());
        for (int i = 0; i < maxTargets; i++) {
            if (System.nanoTime() > deadline) break;
            HighTarget target = highTargets.get(i);
            if (isBadTowerTarget(target.worldPos())) continue;
            List<BlockPos> vantages = vantageProvider.getVantagesFor(target.worldPos(), target.expectedState());
            if (vantages == null || vantages.isEmpty()) continue;

            for (int v = 0; v < Math.min(5, vantages.size()); v++) {
                if (System.nanoTime() > deadline) break;
                BlockPos upperVantage = vantages.get(v);
                if (alreadyFloodedVantages.contains(upperVantage) || isBadRoofExit(upperVantage)) continue;

                Set<BlockPos> platform = HumanNavigator.floodReverseReachable(level, upperVantage, 480);
                alreadyFloodedVantages.addAll(platform);
                if (platform.contains(startFeet)) continue;

                collectPlatformAccessCandidates(player, level, platform, upperVantage, target.worldPos(), 0,
                        availScaffolding, availScaffolding, playerReachable, reachableComplete, deadline, candidates);
                if (candidates.stream().anyMatch(c -> c.beside().equals(startFeet)
                        || (playerReachable != null && playerReachable.contains(c.beside())))) {
                    break;
                }
            }
            if (!candidates.isEmpty() && candidates.stream().anyMatch(c -> c.beside().equals(startFeet)
                    || (playerReachable != null && playerReachable.contains(c.beside())))) {
                break;
            }
        }

        if (candidates.isEmpty()) return false;

        candidates.sort(Comparator.comparingDouble(PlatformAccessPlan::score));
        PlatformAccessPlan best = null;
        Set<BlockPos> failedBeside = new HashSet<>();
        int[] aStarBudget = {6};
        for (PlatformAccessPlan cand : candidates) {
            if (failedBeside.contains(cand.beside())) continue;
            if (isSpotWalkableBudgeted(level, startFeet, cand.beside(), playerReachable, reachableComplete, aStarBudget, failedBeside)) {
                best = cand;
                break;
            }
        }
        if (best == null) return false;

        return commitPlatformAccessPlan(player, level, startFeet, best, false);
    }

    public static boolean tryPlanEscapeClimb(LocalPlayer player, ClientLevel level) {
        return tryPlanEscapeClimb(player, level, null, false);
    }

    public static boolean tryPlanEscapeClimb(LocalPlayer player, ClientLevel level,
                                             Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useBambooScaffolding || phase != Phase.IDLE) return false;
        int availScaffolding = countHotbarScaffolding(player.getInventory());
        if (availScaffolding <= 0) return false;

        long deadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> pocket;
        if (playerReachable != null && !playerReachable.isEmpty()) {
            pocket = playerReachable;
        } else {
            pocket = HumanNavigator.floodWalkableArea(level, startFeet, 100);
            if (pocket.size() >= 100) return false;
        }

        record EscapePlan(BlockPos base, BlockPos beside, int standY, BlockPos exitSpot,
                          boolean selfTile, Direction bDir, BlockPos bTarget, double score) {}
        EscapePlan best = null;
        Set<BlockPos> smallOutsideRegions = new HashSet<>();
        Set<BlockPos> largeOutsideRegions = new HashSet<>();
        int maxClimb = Math.min(8, availScaffolding);

        for (int pass = 0; pass < 2; pass++) {
            boolean allowInterior = (pass == 1);
            if (allowInterior && best != null) break;
            for (BlockPos candBase : pocket) {
                if (System.nanoTime() > deadline) break;
                if (isBadEscape(candBase) || (!allowInterior && BlueprintManager.isOccupiedByBlueprint(candBase))) continue;
                if (!isValidScaffoldFloor(level, candBase.below())) continue;

                BlockPos beside = findPocketBesideSpot(level, player, candBase, pocket);
                boolean selfOnly = (beside == null && pocket.size() == 1 && candBase.equals(startFeet));
                if (beside == null && !selfOnly) continue;

                // Option A: vertical climb out (1..maxClimb)
                int limitH = selfOnly ? Math.min(6, availScaffolding) : maxClimb;
                for (int h = 1; h <= limitH; h++) {
                    int topY = candBase.getY() + h;
                    if (!isColumnClearForTower(level, candBase, topY, allowInterior, null)) break;

                    for (int dy : new int[]{0, -1, 1}) {
                        int ey = topY + dy;
                        if (dy == 1 && !HumanNavigator.isPassableBlock(level, new BlockPos(candBase.getX(), topY + 2, candBase.getZ()))) continue;
                        for (Direction d : Direction.Plane.HORIZONTAL) {
                            BlockPos exitSpot = new BlockPos(candBase.getX() + d.getStepX(), ey, candBase.getZ() + d.getStepZ());
                            if (pocket.contains(exitSpot) || smallOutsideRegions.contains(exitSpot)) continue;
                            if (!HumanNavigator.isWalkableSpot(level, exitSpot)) continue;
                            if (dy == -1 && !HumanNavigator.isPassableBlock(level, exitSpot.above(2))) continue;

                            if (!largeOutsideRegions.contains(exitSpot)) {
                                Set<BlockPos> outSet = HumanNavigator.floodWalkableArea(level, exitSpot, 110);
                                if (outSet.size() <= pocket.size()) {
                                    smallOutsideRegions.addAll(outSet);
                                    continue;
                                }
                                largeOutsideRegions.addAll(outSet);
                            }

                            double dist = Math.sqrt(player.position().distanceToSqr(candBase.getX() + 0.5, candBase.getY(), candBase.getZ() + 0.5));
                            double score = h * 3.0 + dist + (dy == 1 ? 1.5 : 0.0) + (allowInterior ? 4.0 : 0.0);
                            if (best == null || score < best.score()) {
                                best = new EscapePlan(candBase, selfOnly ? candBase : beside, topY, exitSpot, selfOnly, null, null, score);
                            }
                        }
                    }
                }

                // Option B: horizontal scaffolding escape bridge (when ceiling is low / open side chasm)
                if (!selfOnly && availScaffolding >= 2) {
                    int topY = candBase.getY() + 1;
                    if (isColumnClearForTower(level, candBase, topY, allowInterior, null)) {
                        for (Direction d : Direction.Plane.HORIZONTAL) {
                            boolean stripClear = true;
                            for (int dist = 1; dist <= 4 && stripClear; dist++) {
                                if (1 + dist > availScaffolding) break;
                                BlockPos stepBlock = candBase.relative(d, dist);
                                if ((!allowInterior && BlueprintManager.isOccupiedByBlueprint(stepBlock))
                                        || !isScaffoldFluidAllowed(level, stepBlock)
                                        || (!level.getBlockState(stepBlock).canBeReplaced() && !level.getBlockState(stepBlock).is(Blocks.SCAFFOLDING))
                                        || !HumanNavigator.isPassableBlock(level, stepBlock.above())
                                        || !HumanNavigator.isPassableBlock(level, stepBlock.above(2))) {
                                    stripClear = false;
                                    break;
                                }
                                BlockPos landingBridgeTop = stepBlock.above();
                                for (int dy : new int[]{0, -1, 1}) {
                                    BlockPos exitSpot = landingBridgeTop.relative(d).offset(0, dy, 0);
                                    if (pocket.contains(exitSpot) || smallOutsideRegions.contains(exitSpot)) continue;
                                    if (!HumanNavigator.isWalkableSpot(level, exitSpot)) continue;
                                    if (dy == 1 && !HumanNavigator.isPassableBlock(level, landingBridgeTop.above(2))) continue;
                                    if (dy == -1 && !HumanNavigator.isPassableBlock(level, exitSpot.above(2))) continue;

                                    if (!largeOutsideRegions.contains(exitSpot)) {
                                        Set<BlockPos> outSet = HumanNavigator.floodWalkableArea(level, exitSpot, 110);
                                        if (outSet.size() <= pocket.size()) {
                                            smallOutsideRegions.addAll(outSet);
                                            continue;
                                        }
                                        largeOutsideRegions.addAll(outSet);
                                    }

                                    double walkDist = Math.sqrt(player.position().distanceToSqr(candBase.getX() + 0.5, candBase.getY(), candBase.getZ() + 0.5));
                                    double score = (1 + dist) * 3.2 + 2.5 + walkDist + (allowInterior ? 4.0 : 0.0);
                                    if (best == null || score < best.score()) {
                                        best = new EscapePlan(candBase, beside, topY, exitSpot, false, d, stepBlock, score);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (best == null) return false;

        towerBase = best.base();
        besideBase = best.beside();
        targetStandY = best.standY();
        escapeExitSpot = best.exitSpot();
        selfTileEscape = best.selfTile();
        selfTileSneakCommitted = false;
        supportOnlyMode = false;
        releaseAfterStack = false;
        anchorTargetPos = null;
        bridgeDir = best.bDir();
        bridgeTargetPos = best.bTarget();
        breakAfterDescend = false;
        workDoneOnCurrentTower = 1;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        stackNoHitTicks = 0;
        breakRetryCount = 0;

        if (best.selfTile()) {
            phase = Phase.PLACE_BASE;
        } else {
            phase = Phase.WALK_TO_BASE;
            if (!best.beside().equals(startFeet) && !HumanNavigator.navigateTo(level, player, best.beside())) {
                reset(Minecraft.getInstance());
                return false;
            }
        }
        return true;
    }

    public static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        boolean needsTowerBase = !shaftMode && phase != Phase.TEMP_SUPPORT_WALK && phase != Phase.TEMP_SUPPORT_BUILD
                && !isTempCleanupPhase(phase);
        if (player == null || level == null || mc.gameMode == null || (needsTowerBase && towerBase == null)) return;
        if (phase == Phase.IDLE || phase == Phase.ON_TOWER || phase == Phase.SUPPORT_ANCHOR) return;

        phaseTicks++;
        if (clickCooldown > 0) clickCooldown--;

        switch (phase) {
            case WALK_TO_BASE -> tickWalkToBase(mc, player);
            case PLACE_BASE -> tickPlaceBase(mc, player, level);
            case STACK_UP -> tickStackUp(mc, player, level);
            case ENTER_AND_CLIMB -> tickEnterAndClimb(mc, player, level);
            case EXTEND_BRIDGE -> tickExtendBridge(mc, player, level);
            case STEP_TO_EXIT -> tickStepToExit(mc, player, level);
            case DESCEND -> tickDescend(mc, player, level);
            case STEP_OFF -> tickStepOff(mc, player, level);
            case BREAK_BASE -> tickBreakBase(mc, player, level);
            case COLLECT_DROPS -> tickCollectDrops(mc, player, level);
            case SHAFT_WALK_RIM -> tickShaftWalkRim(mc, player, level);
            case SHAFT_POUR_WATER -> tickShaftPourWater(mc, player, level);
            case SHAFT_WAIT_WATER -> tickShaftWaitWater(mc, player, level);
            case SHAFT_STEP_IN -> tickShaftStepIn(mc, player, level);
            case SHAFT_NERD_POLE -> tickShaftNerdPole(mc, player, level);
            case SHAFT_CLIMB_AND_SCOOP -> tickShaftClimbAndScoop(mc, player, level);
            case SHAFT_EXIT_TOP -> tickShaftExitTop(mc, player, level);
            case TEMP_SUPPORT_WALK -> tickTempSupportWalk(mc, player, level);
            case TEMP_SUPPORT_BUILD -> tickTempSupportBuild(mc, player, level);
            case TEMP_PILLAR_DESCEND -> tickTempPillarDescend(mc, player, level);
            case CLEANUP_TEMP_WALK -> tickCleanupTempWalk(mc, player, level);
            case CLEANUP_TEMP_MINE -> tickCleanupTempMine(mc, player, level);
            case CLEANUP_TEMP_DROPS -> tickCleanupTempDrops(mc, player, level);
            default -> {}
        }
    }

    private static void tickWalkToBase(Minecraft mc, LocalPlayer player) {
        boolean walkFailed = false;
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
            walkFailed = HumanNavigator.didLastWalkFail();
        }
        double bx = besideBase.getX() + 0.5;
        double bz = besideBase.getZ() + 0.5;
        double horizDist = Math.hypot(bx - player.getX(), bz - player.getZ());
        double distSq = player.position().distanceToSqr(bx, besideBase.getY(), bz);
        if ((walkFailed && distSq > 1.8 * 1.8) || (distSq > 2.4 * 2.4 && phaseTicks > 20)) {
            badTowerUntilTick.put(new TowerKey(towerBase.getX(), towerBase.getY(), targetStandY, towerBase.getZ()), localTick + 400);
            if (anchorTargetPos != null) {
                badTowerTargetUntilTick.put(anchorTargetPos, localTick + 300);
                badAnchorUntilTick.put(anchorTargetPos, localTick + 300);
            }
            reset(mc);
            return;
        }
        double arrivalRadius = player.isInWater() ? 0.58 : 0.34;
        if (horizDist > arrivalRadius && phaseTicks < 35) {
            steerHorizontallyToward(mc, player, bx, bz, 0.22);
            boolean waterHop = player.isInWater()
                    && (player.isUnderWater() || besideBase.getY() > player.getY() + 0.15 || player.horizontalCollision);
            mc.options.keyJump.setDown(waterHop);
            mc.options.keyShift.setDown(false);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        phase = Phase.PLACE_BASE;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        baseSneakTicks = 0;
        stackNoHitTicks = 0;
    }

    private static void tickPlaceBase(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
            placedTowerBases.add(towerBase.immutable());
            towerPlacedAtTick.put(towerBase.immutable(), localTick);
            mc.options.keyShift.setDown(false);
            selfTileSneakCommitted = false;
            HumanLookController.clear();
            phase = Phase.STACK_UP;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            baseSneakTicks = 0;
            lastStackTopY = getCurrentTowerTopY(level, towerBase);
            stackStallTicks = 0;
            clickCooldown = scaffoldPacedCooldown(false);
            return;
        }

        int slot = findScaffoldingHotbarSlot(player.getInventory());
        if (slot < 0 || phaseTicks > 65) {
            badTowerUntilTick.put(new TowerKey(towerBase.getX(), towerBase.getY(), targetStandY, towerBase.getZ()), localTick + 400);
            if (anchorTargetPos != null) {
                badTowerTargetUntilTick.put(anchorTargetPos, localTick + 300);
                badAnchorUntilTick.put(anchorTargetPos, localTick + 300);
            }
            reset(mc);
            return;
        }
        if (player.getInventory().getSelectedSlot() != slot) {
            if (!HumanHotbarController.stepTowardSlot(player, slot)) {
                clickCooldown = Math.max(clickCooldown, 1);
                return;
            }
            clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
        }

        BlockPos floorPos = towerBase.below();
        if (!isValidScaffoldFloor(level, floorPos)) {
            badTowerUntilTick.put(new TowerKey(towerBase.getX(), towerBase.getY(), targetStandY, towerBase.getZ()), localTick + 400);
            reset(mc);
            return;
        }

        BlockState floorState = level.getBlockState(floorPos);
        boolean needsSneak = RedstonePlacementRules.isInteractiveBlock(floorState);
        boolean inWater = player.isInWater();

        boolean blockingTowerSpace = !selfTileEscape && besideBase != null
                && Math.abs(player.getX() - (towerBase.getX() + 0.5)) < 0.78
                && Math.abs(player.getZ() - (towerBase.getZ() + 0.5)) < 0.78
                && player.getY() < towerBase.getY() + 1.0 && player.getY() + 1.8 > towerBase.getY();

        if (blockingTowerSpace && !inWater) {
            HumanLookController.clear();
            aimStarted = false;
            settleTicks = 0;
            steerHorizontallyToward(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5, 0.22);
            mc.options.keyShift.setDown(false);
            return;
        }

        HumanNavigator.releaseAllKeys(mc);
        if (inWater && !selfTileEscape && besideBase != null) {
            HumanNavigator.holdStationInWater(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5,
                    blockingTowerSpace ? 0.05 : 0.16);
        }
        boolean holdShift = needsSneak && (!inWater || player.onGround());
        if (holdShift && !inWater) {
            mc.options.keyShift.setDown(true);
        }
        treadWaterIfFloating(mc, player);

        if (!aimStarted) {
            double topY = floorState.getShape(level, floorPos).isEmpty()
                    ? 1.0 : Math.min(1.0, floorState.getShape(level, floorPos).max(Direction.Axis.Y));
            Vec3 aim = new Vec3(
                    floorPos.getX() + 0.5 + (RNG.nextDouble() - 0.5) * 0.2,
                    floorPos.getY() + topY,
                    floorPos.getZ() + 0.5 + (RNG.nextDouble() - 0.5) * 0.2
            );
            expectedHitBlock = floorPos;
            expectedHitFace = Direction.UP;
            HumanLookController.aimAt(aim);
            aimStarted = true;
            settleTicks = 0;
            stackNoHitTicks = 0;
        }

        HumanLookController.tick(player);
        baseSneakTicks = player.isShiftKeyDown() ? (baseSneakTicks + 1) : 0;
        if (clickCooldown > 0 || blockingTowerSpace) return;

        if (isScaffoldLookReady(player)) {
            BlockHitResult bhr = getMatchingHit(mc, expectedHitBlock, expectedHitFace);
            if (bhr != null && isValidScaffoldFloor(level, bhr.getBlockPos())) {
                stackNoHitTicks = 0;
                if (holdShift) {
                    mc.options.keyShift.setDown(true);
                    if (baseSneakTicks < 2) return;
                }
                int neededSettle = inWater ? 1 : 2;
                boolean stationaryReady = inWater || StationaryGate.isPlacementReady(player, holdShift);
                if (!stationaryReady && !inWater) {
                    HumanNavigator.applyIceBrakeIfSliding(mc, player, holdShift, true);
                } else {
                    HumanNavigator.releaseIceBrakeKeys(mc);
                }
                if (stationaryReady && ++settleTicks >= neededSettle) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(true);
                        settleTicks = 0;
                    }
                }
            } else if (++stackNoHitTicks >= 10) {
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                HumanLookController.clear();
            }
        }
    }

    private static int scaffoldClickDelay() {
        return scaffoldPacedCooldown(true);
    }

    /**
     * Humanized scaffold/tower/temp-block click pacing that honors SleekConfig.VanillaParityConfig
     * scaffold cadence throttling and modulates timing through HumanRhythmEngine (1/f pink noise,
     * ex-Gaussian right tails, and occasional tiny breath beats during sustained tower stacking).
     */
    private static int scaffoldPacedCooldown(boolean isPlacement) {
        SleekConfig cfg = SleekConfig.get();
        SleekConfig.VanillaParityConfig vp = cfg.vanillaParity;
        double speedScale = 0.85 + (1.0 - cfg.buildSpeed) * 0.55;

        if (!isPlacement) {
            HumanRhythmEngine.recordAction(false);
            return HumanRhythmEngine.exGaussianTicks(3.6, 0.85, 1.3, 2, 10);
        }

        HumanRhythmEngine.recordAction(true);
        // Tall scaffolding towers (> 8b above base) naturally induce slight extra height-composure caution
        double heightCaution = 0.0;
        if (towerBase != null && targetStandY - towerBase.getY() > 8) {
            heightCaution = Math.min(1.4, (targetStandY - towerBase.getY() - 8) * 0.08);
        }
        int baseTicks;
        if (vp != null && vp.throttleScaffoldCadence) {
            int minT = Math.max(2, vp.minScaffoldClickDelayTicks);
            int maxT = Math.max(minT, vp.maxScaffoldClickDelayTicks);
            double span = Math.max(1.0, maxT - minT);
            double mu = (minT + span * 0.38 + heightCaution) * speedScale;
            double sigma = Math.max(0.75, span * 0.22);
            double tau = Math.max(1.1, span * 0.36);
            baseTicks = HumanRhythmEngine.exGaussianTicks(mu, sigma, tau, minT, maxT + 6);
        } else {
            double mu = 3.4 + (1.0 - cfg.buildSpeed) * 3.8 + heightCaution;
            baseTicks = HumanRhythmEngine.exGaussianTicks(mu, 0.95, 1.5, 3, 14);
        }

        // Occasional micro-breath / visual height-check beat every 5..8 consecutive placements
        if (++scaffoldStreakCount >= nextScaffoldBreathAt) {
            scaffoldStreakCount = 0;
            nextScaffoldBreathAt = HumanRhythmEngine.exGaussianTicksUnpaced(6.2, 1.0, 1.1, 5, 9);
            int breath = HumanRhythmEngine.exGaussianTicks(2.6 + heightCaution * 0.5, 0.9, 1.4, 1, 8);
            HumanRhythmEngine.recordRestTicks(breath);
            baseTicks += breath;
        }
        return baseTicks;
    }

    private static int scaffoldHotbarSwapCooldown() {
        return HumanRhythmEngine.exGaussianTicks(2.4, 0.65, 0.9, 2, 6);
    }

    private static void tickStackUp(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!level.isLoaded(towerBase) || !level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
            reset(mc);
            return;
        }
        int currentTop = getCurrentTowerTopY(level, towerBase);
        if (currentTop > lastStackTopY) {
            lastStackTopY = currentTop;
            stackStallTicks = 0;
            selfTileSneakCommitted = false;
        } else {
            stackStallTicks++;
        }
        if (currentTop >= targetStandY) {
            HumanLookController.clear();
            placedTowerBases.add(towerBase.immutable());
            towerPlacedAtTick.put(towerBase.immutable(), localTick);
            if (releaseAfterStack) {
                protectedAnchorBase = towerBase.immutable();
                protectedAnchorUntilTick = localTick + 240L;
                reset(mc);
                return;
            }
            phase = supportOnlyMode ? Phase.SUPPORT_ANCHOR : Phase.ENTER_AND_CLIMB;
            phaseTicks = 0;
            supportWaitTicks = 0;
            aimStarted = false;
            return;
        }

        int slot = findScaffoldingHotbarSlot(player.getInventory());
        int maxStackTicks = Math.max(280, (targetStandY - towerBase.getY()) * 16 + 100);
        if (slot < 0 || stackStallTicks > 85 || phaseTicks > maxStackTicks) {
            if (releaseAfterStack) {
                badTowerUntilTick.put(new TowerKey(towerBase.getX(), towerBase.getY(), targetStandY, towerBase.getZ()), localTick + 600);
                badColumnBaseUntilTick.put(towerBase.immutable(), localTick + 500);
                if (anchorTargetPos != null) badAnchorUntilTick.put(anchorTargetPos, localTick + 450);
                reset(mc);
                return;
            }
            if (!supportOnlyMode && bridgeDir == null && currentTop > towerBase.getY()) {
                targetStandY = currentTop;
                phase = Phase.ENTER_AND_CLIMB;
                phaseTicks = 0;
            } else {
                finishSupportAnchor(mc);
            }
            return;
        }
        if (player.getInventory().getSelectedSlot() != slot) {
            if (!HumanHotbarController.stepTowardSlot(player, slot)) {
                clickCooldown = Math.max(clickCooldown, 1);
                return;
            }
            clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
        }
        mc.options.keyShift.setDown(false);

        boolean inWater = player.isInWater();
        if (selfTileEscape) {
            double cx = towerBase.getX() + 0.5;
            double cz = towerBase.getZ() + 0.5;
            holdCenterCameraRelative(mc, player, cx, cz, 0.08);
            if (!selfTileSneakCommitted && (player.getY() < currentTop - 0.08 || !player.onGround())) {
                HumanLookController.clear();
                aimStarted = false;
                settleTicks = 0;
                baseSneakTicks = 0;
                mc.options.keyShift.setDown(false);
                mc.options.keyJump.setDown(true);
                return;
            }
            if (selfTileSneakCommitted && player.getY() < currentTop - 0.45) {
                selfTileSneakCommitted = false;
                baseSneakTicks = 0;
                mc.options.keyShift.setDown(false);
                mc.options.keyJump.setDown(true);
                return;
            }
            mc.options.keyJump.setDown(false);
            BlockPos topBlock = new BlockPos(towerBase.getX(), currentTop - 1, towerBase.getZ());
            if (!aimStarted) {
                expectedHitBlock = topBlock;
                expectedHitFace = Direction.UP;
                HumanLookController.aimAt(new Vec3(cx + (RNG.nextDouble() - 0.5) * 0.14, currentTop, cz + (RNG.nextDouble() - 0.5) * 0.14));
                aimStarted = true;
                settleTicks = 0;
                stackNoHitTicks = 0;
                selfTileSneakCommitted = false;
            }
            if (selfTileSneakPostTicks > 0) {
                if (player.getY() < currentTop - 0.30) {
                    selfTileSneakPostTicks = 0;
                    selfTileSneakCommitted = false;
                    mc.options.keyShift.setDown(false);
                } else {
                    mc.options.keyShift.setDown(true);
                    selfTileSneakPostTicks--;
                    return;
                }
            }
            HumanLookController.tick(player);
            if (isScaffoldLookReady(player)) {
                BlockHitResult bhr = getMatchingHit(mc, topBlock, Direction.UP);
                if (bhr != null && level.getBlockState(topBlock).is(Blocks.SCAFFOLDING)) {
                    stackNoHitTicks = 0;
                    if (clickCooldown > 0) {
                        mc.options.keyShift.setDown(false);
                        baseSneakTicks = 0;
                        return;
                    }
                    mc.options.keyShift.setDown(true);
                    selfTileSneakCommitted = true;
                    baseSneakTicks = player.isShiftKeyDown() ? (baseSneakTicks + 1) : 0;
                    if (baseSneakTicks < selfTilePreSneakTarget) return;
                    if (!StationaryGate.isPlacementReady(player, true)) return;
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        selfTileSneakPostTicks = HumanRhythmEngine.exGaussianTicks(1.7, 0.55, 0.7, 1, 4); // Varied crouch linger past click
                        selfTilePreSneakTarget = HumanRhythmEngine.exGaussianTicks(1.3, 0.4, 0.45, 1, 3);
                        baseSneakTicks = 0;
                        clickCooldown = scaffoldPacedCooldown(true);
                        settleTicks = 0;
                    }
                } else {
                    mc.options.keyShift.setDown(false);
                    selfTileSneakCommitted = false;
                    selfTileSneakPostTicks = 0;
                    baseSneakTicks = 0;
                    if (++stackNoHitTicks >= 10) {
                        aimStarted = false;
                        settleTicks = 0;
                        stackNoHitTicks = 0;
                        HumanLookController.clear();
                    }
                }
            } else {
                mc.options.keyShift.setDown(false);
                selfTileSneakCommitted = false;
                selfTileSneakPostTicks = 0;
                baseSneakTicks = 0;
            }
            return;
        }
        double towerHoriz = Math.hypot((towerBase.getX() + 0.5) - player.getX(), (towerBase.getZ() + 0.5) - player.getZ());
        boolean tooCloseToTower = towerHoriz < 0.82 && besideBase != null;
        if (tooCloseToTower && !inWater) {
            HumanLookController.clear();
            aimStarted = false;
            settleTicks = 0;
            stackNoHitTicks = 0;
            steerHorizontallyToward(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5, 0.22);
            mc.options.keyJump.setDown(false);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        if (inWater && besideBase != null) {
            HumanNavigator.holdStationInWater(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5,
                    tooCloseToTower ? 0.06 : 0.16);
        }
        treadWaterIfFloating(mc, player);

        if (!aimStarted) {
            BlockHitResult verifiedSide = null;
            int maxScanY = Math.min(currentTop - 1, Math.max(towerBase.getY() + 2,
                    besideBase != null ? besideBase.getY() + 2 : towerBase.getY() + 2));
            for (int sy = towerBase.getY(); sy <= maxScanY && verifiedSide == null; sy++) {
                BlockPos candStack = new BlockPos(towerBase.getX(), sy, towerBase.getZ());
                if (level.getBlockState(candStack).is(Blocks.SCAFFOLDING)) {
                    verifiedSide = findClearSideFaceForStack(level, player, candStack);
                }
            }
            if (verifiedSide != null) {
                expectedHitBlock = verifiedSide.getBlockPos();
                expectedHitFace = verifiedSide.getDirection();
                HumanLookController.aimAt(verifiedSide.getLocation());
                aimStarted = true;
                settleTicks = 0;
                stackNoHitTicks = 0;
            } else if (besideBase != null) {
                if (inWater) {
                    HumanNavigator.holdStationInWater(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5, 0.10);
                } else {
                    steerHorizontallyToward(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5, 0.16);
                }
                treadWaterIfFloating(mc, player);
                return;
            }
        }

        HumanLookController.tick(player);
        if (clickCooldown > 0 || tooCloseToTower) return;

        if (isScaffoldLookReady(player)) {
            BlockHitResult bhr = getMatchingHit(mc, expectedHitBlock, expectedHitFace);
            if (bhr != null && level.getBlockState(bhr.getBlockPos()).is(Blocks.SCAFFOLDING)) {
                stackNoHitTicks = 0;
                int neededSettle = inWater ? 1 : 2;
                boolean stationaryReady = inWater || StationaryGate.isPlacementReady(player, false);
                if (!stationaryReady && !inWater) {
                    HumanNavigator.applyIceBrakeIfSliding(mc, player, false, true);
                } else {
                    HumanNavigator.releaseIceBrakeKeys(mc);
                }
                if (stationaryReady && ++settleTicks >= neededSettle) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(true);
                        settleTicks = 0;
                    }
                }
            } else if (++stackNoHitTicks >= 10) {
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                HumanLookController.clear();
            }
        }
    }

    private static BlockHitResult findClearSideFaceForStack(ClientLevel level, LocalPlayer player, BlockPos base) {
        Vec3 eye = player.getEyePosition();
        double maxPlaceReach = ReachCheck.getPlaceReach(4.25);
        Direction primary = sideFacingPlayer(base, eye);
        Direction[] faces = {primary, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        double[] heights = {0.42, 0.28, 0.58, 0.16, 0.74};

        for (Direction f : faces) {
            Vec3 faceCenter = new Vec3(base.getX() + 0.5 + f.getStepX() * 0.5, base.getY() + 0.45, base.getZ() + 0.5 + f.getStepZ() * 0.5);
            Vec3 toEye = eye.subtract(faceCenter);
            if (toEye.x * f.getStepX() + toEye.z * f.getStepZ() <= 0.12) continue;

            for (double h : heights) {
                Vec3 pt = new Vec3(base.getX() + 0.5 + f.getStepX() * 0.5, base.getY() + h, base.getZ() + 0.5 + f.getStepZ() * 0.5);
                if (eye.distanceToSqr(pt) > maxPlaceReach * maxPlaceReach) continue;
                Vec3 rayEnd = pt.add(pt.subtract(eye).normalize().scale(0.18));
                BlockHitResult clip = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(base) && clip.getDirection() == f
                        && ReachCheck.isPointWithinFaceReach(eye, clip.getLocation(), base,
                        level.getBlockState(base), level, f, maxPlaceReach)) {
                    return clip;
                }
            }
        }
        return null;
    }

    private static void tickEnterAndClimb(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!level.isLoaded(towerBase) || !level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
            reset(mc);
            return;
        }
        if (phaseTicks > 380) {
            beginDescendAndLeave(mc);
            return;
        }
        double targetX = towerBase.getX() + 0.5;
        double targetZ = towerBase.getZ() + 0.5;
        double horizDist = Math.hypot(targetX - player.getX(), targetZ - player.getZ());

        double topCenterRadius = phaseTicks > 90 ? 0.42 : 0.24;
        boolean onTop = player.onGround()
                || (player.isInWater() && player.getY() >= targetStandY - 0.25 && Math.abs(player.getDeltaMovement().y) < 0.22);
        if (player.getY() >= targetStandY - 0.08 && horizDist < topCenterRadius && onTop) {
            HumanNavigator.releaseAllKeys(mc);
            if (!pendingTowerTempQueue.isEmpty() && pendingTowerTempItem != Items.AIR) {
                tempBuildQueue.clear();
                tempBuildQueue.addAll(pendingTowerTempQueue);
                tempBuildIdx = 0;
                tempActiveItem = pendingTowerTempItem;
                tempSupportHandoffToAnchor = false;
                tempPillarMode = false;
                besideBase = new BlockPos(towerBase.getX(), targetStandY, towerBase.getZ());
                anchorTargetPos = pendingTowerTempTarget;
                pendingTowerTempQueue.clear();
                pendingTowerTempItem = Items.AIR;
                pendingTowerTempTarget = null;
                phase = Phase.TEMP_SUPPORT_BUILD;
                phaseTicks = 0;
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                return;
            }
            if (pendingTowerTempCleanup && cleanupTempPos != null) {
                pendingTowerTempCleanup = false;
                phase = Phase.CLEANUP_TEMP_MINE;
                phaseTicks = 0;
                aimStarted = false;
                settleTicks = 0;
                cleanupTempMining = false;
                cleanupTempMineTicks = 0;
                return;
            }
            if (bridgeDir != null && bridgeTargetPos != null) {
                phase = Phase.EXTEND_BRIDGE;
                phaseTicks = 0;
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
            } else if (escapeExitSpot != null) {
                phase = Phase.STEP_TO_EXIT;
                phaseTicks = 0;
            } else if (bridgeStandPos != null) {
                escapeExitSpot = bridgeStandPos;
                phase = Phase.STEP_TO_EXIT;
                phaseTicks = 0;
            } else {
                phase = Phase.ON_TOWER;
                phaseTicks = 0;
            }
            return;
        }

        steerHorizontallyToward(mc, player, targetX, targetZ, 0.14);
        boolean insideColumn = horizDist < 0.55;
        boolean needClimb = player.getY() < targetStandY - 0.05;
        boolean needEntryHop = player.getY() < towerBase.getY() - 0.1 && horizDist < 1.45
                && (player.onGround() || player.isInWater());
        boolean waterAssist = player.isInWater()
                && (player.isUnderWater() || player.horizontalCollision
                || (!player.onGround() && player.getDeltaMovement().y < -0.02));
        mc.options.keyJump.setDown((insideColumn && needClimb) || needEntryHop || waterAssist);
        mc.options.keyShift.setDown(false);
    }

    private static void tickExtendBridge(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (bridgeDir == null || bridgeTargetPos == null) {
            phase = Phase.ON_TOWER;
            phaseTicks = 0;
            return;
        }
        if (level.getBlockState(bridgeTargetPos).is(Blocks.SCAFFOLDING)) {
            HumanLookController.clear();
            HumanNavigator.releaseAllKeys(mc);
            bridgeDir = null;
            bridgeTargetPos = null;
            phase = (escapeExitSpot != null) ? Phase.STEP_TO_EXIT : Phase.ON_TOWER;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            return;
        }
        if (player.getY() < targetStandY - 0.25) {
            HumanLookController.clear();
            HumanNavigator.releaseAllKeys(mc);
            phase = Phase.ENTER_AND_CLIMB;
            phaseTicks = 0;
            return;
        }

        int slot = findScaffoldingHotbarSlot(player.getInventory());
        if (slot < 0 || phaseTicks > 165) {
            if (SleekConfig.get().keepScaffoldingUntilDone && slot >= 0) {
                beginDescendAndLeave(mc);
            } else {
                beginCleanup(mc);
            }
            return;
        }
        if (player.getInventory().getSelectedSlot() != slot) {
            if (!HumanHotbarController.stepTowardSlot(player, slot)) {
                clickCooldown = Math.max(clickCooldown, 1);
                return;
            }
            clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
        }

        BlockPos towerTop = new BlockPos(towerBase.getX(), targetStandY - 1, towerBase.getZ());
        if (!level.getBlockState(towerTop).is(Blocks.SCAFFOLDING)) {
            beginDescendAndLeave(mc);
            return;
        }

        double cx = towerTop.getX() + 0.5;
        double cz = towerTop.getZ() + 0.5;
        if (Math.hypot(cx - player.getX(), cz - player.getZ()) > 0.18) {
            HumanLookController.clear();
            aimStarted = false;
            settleTicks = 0;
            steerHorizontallyToward(mc, player, cx, cz, 0.12);
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
            return;
        }

        HumanNavigator.releaseAllKeys(mc);
        mc.options.keyShift.setDown(false);

        if (!aimStarted) {
            double offset = 0.34 + RNG.nextDouble() * 0.05;
            double aimX, aimZ;
            if (bridgeDir.getAxis() == Direction.Axis.X) {
                aimX = towerTop.getX() + 0.5 + bridgeDir.getStepX() * offset;
                aimZ = Mth.clamp(player.getZ(), towerTop.getZ() + 0.14, towerTop.getZ() + 0.86);
            } else {
                aimX = Mth.clamp(player.getX(), towerTop.getX() + 0.14, towerTop.getX() + 0.86);
                aimZ = towerTop.getZ() + 0.5 + bridgeDir.getStepZ() * offset;
            }
            expectedHitBlock = towerTop;
            expectedHitFace = Direction.UP;
            HumanLookController.aimAt(new Vec3(aimX, towerTop.getY() + 1.0, aimZ));
            aimStarted = true;
            settleTicks = 0;
            stackNoHitTicks = 0;
        }

        HumanLookController.tick(player);
        if (clickCooldown > 0) return;

        if (HumanLookController.isFullySettled()) {
            BlockHitResult bhr = getMatchingHit(mc, towerTop, Direction.UP);
            if (bhr != null && level.getBlockState(bhr.getBlockPos()).is(Blocks.SCAFFOLDING)
                    && player.getDirection() == bridgeDir) {
                stackNoHitTicks = 0;
                if (StationaryGate.isPlacementReady(player, true) && ++settleTicks >= 2) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(true);
                        settleTicks = 0;
                    }
                }
            } else if (++stackNoHitTicks >= 10) {
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                HumanLookController.clear();
            }
        }
    }

    private static void tickStepToExit(Minecraft mc, LocalPlayer player, ClientLevel level) {
        int maxTicks = bridgeStandPos != null ? 130 : 90;
        if (escapeExitSpot == null || phaseTicks > maxTicks) {
            if (bridgeStandPos != null) {
                beginDescendAndLeave(mc);
                return;
            }
            if (towerBase != null) badEscapeUntilTick.put(towerBase, localTick + 400);
            HumanNavigator.releaseAllKeys(mc);
            reset(mc);
            return;
        }
        if (bridgeStandPos != null && player.getY() < targetStandY - 0.65) {
            HumanNavigator.releaseAllKeys(mc);
            phase = Phase.ENTER_AND_CLIMB;
            phaseTicks = 0;
            return;
        }
        double ex = escapeExitSpot.getX() + 0.5;
        double ez = escapeExitSpot.getZ() + 0.5;
        double horizDist = Math.hypot(ex - player.getX(), ez - player.getZ());
        double exitSurfaceY = bridgeStandPos != null ? escapeExitSpot.getY() : HumanNavigator.getSurfaceY(level, escapeExitSpot);

        if (bridgeStandPos != null) {
            if (horizDist < 0.30 && Math.abs(player.getY() - exitSurfaceY) < 0.45 && player.onGround()) {
                HumanNavigator.releaseAllKeys(mc);
                escapeExitSpot = null;
                phase = Phase.ON_TOWER;
                phaseTicks = 0;
                return;
            }
            steerHorizontallyToward(mc, player, ex, ez, 0.12);
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
            return;
        }

        boolean exitNearLava = HumanNavigator.isAdjacentToLava(level, escapeExitSpot);
        double stopRad = exitNearLava ? 0.28 : 0.42;
        if (horizDist < stopRad && Math.abs(player.getY() - exitSurfaceY) < 0.75 && player.onGround()) {
            HumanNavigator.releaseAllKeys(mc);
            if (towerBase != null && level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
                placedTowerBases.add(towerBase.immutable());
                badDescendUntilTick.put(towerBase.immutable(), localTick + 180);
                lastRoofClimbBase = towerBase.immutable();
                lastRoofClimbExit = escapeExitSpot.immutable();
                lastRoofClimbTarget = anchorTargetPos != null ? anchorTargetPos.immutable() : null;
                workDoneSinceRoofClimb = 0;
            }
            if (shaftMode && shaftRimSpot != null) {
                if (!shaftRimSpot.equals(HumanNavigator.getPlayerFeetPos(player))
                        && !HumanNavigator.navigateTo(level, player, shaftRimSpot)) {
                    badRoofExitUntilTick.put(shaftRimSpot.immutable(), localTick + 200);
                    reset(mc);
                    return;
                }
                towerBase = null;
                besideBase = null;
                escapeExitSpot = null;
                phase = Phase.SHAFT_WALK_RIM;
                phaseTicks = 0;
                aimStarted = false;
                settleTicks = 0;
                return;
            }
            reset(mc);
            return;
        }
        steerHorizontallyToward(mc, player, ex, ez, 0.14);
        boolean jumpUp = exitSurfaceY > player.getY() + 0.45 && horizDist < 1.35 && player.onGround();
        boolean overScaff = level.getBlockState(player.blockPosition()).is(Blocks.SCAFFOLDING)
                || level.getBlockState(player.blockPosition().below()).is(Blocks.SCAFFOLDING);
        mc.options.keyJump.setDown(jumpUp);
        mc.options.keyShift.setDown(!overScaff && exitNearLava && !jumpUp && player.onGround());
    }

    private static BlockPos findPocketBesideSpot(ClientLevel level, LocalPlayer player, BlockPos base, Set<BlockPos> pocket) {
        BlockState floorState = level.getBlockState(base.below());
        double eyeH = RedstonePlacementRules.isInteractiveBlock(floorState) ? (EYE_HEIGHT - 0.35) : EYE_HEIGHT;
        double topY = floorState.getShape(level, base.below()).isEmpty()
                ? 1.0 : Math.min(1.0, floorState.getShape(level, base.below()).max(Direction.Axis.Y));
        Vec3 floorTop = new Vec3(base.getX() + 0.5, base.below().getY() + topY, base.getZ() + 0.5);

        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos adj = base.relative(d);
            if (!pocket.contains(adj) || !HumanNavigator.isWalkableSpot(level, adj)) continue;
            Vec3 eye = new Vec3(adj.getX() + 0.5, adj.getY() + eyeH, adj.getZ() + 0.5);
            BlockHitResult clip = level.clip(new ClipContext(eye, floorTop.add(floorTop.subtract(eye).normalize().scale(0.15)),
                    ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(base.below())) return adj;
        }
        return null;
    }

    private static boolean isBadEscape(BlockPos pos) {
        Long until = badEscapeUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static boolean isBadRoofExit(BlockPos pos) {
        Long until = badRoofExitUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static boolean isBadShaftTarget(BlockPos pos) {
        Long until = badShaftTargetUntilTick.get(pos);
        return until != null && localTick < until;
    }

    public static boolean tryPlanShaftAccess(LocalPlayer player, ClientLevel level, List<HighTarget> highTargets,
                                               Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE || highTargets == null || highTargets.isEmpty()) return false;

        long deadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        Inventory inv = player.getInventory();
        int[] aStarBudget = {6};
        Set<BlockPos> failedWalk = new HashSet<>();

        int availHotbarScaff = countHotbarScaffolding(inv);
        int totalScaff = SurvivalSupplyManager.countItemInInventory(inv, Items.SCAFFOLDING);
        boolean hasWaterInInv = SurvivalSupplyManager.hasItemInInventory(inv, Items.WATER_BUCKET);
        boolean isNether = level.dimension().equals(Level.NETHER);

        int maxChecks = Math.min(12, highTargets.size());
        int diagBad = 0, diagPass = 0, diagType = 0, diagFloor = 0, diagItem = 0;
        int diagBlockedAbove = 0, diagWater = 0, diagRim = 0, diagPour = 0, diagClimb = 0;
        Set<BlockPos> checkedRimPlatforms = new HashSet<>();

        shaftLoop:
        for (int i = 0; i < maxChecks; i++) {
            if (System.nanoTime() > deadline) break shaftLoop;
            HighTarget target = highTargets.get(i);
            BlockPos tPos = target.worldPos();
            if (isBadShaftTarget(tPos)) {
                diagBad++;
                continue;
            }
            if (!HumanNavigator.isPassableBlock(level, tPos)) {
                diagPass++;
                continue;
            }

            BlockState expected = target.expectedState();
            BlockState belowState = level.getBlockState(tPos.below());
            Vec3 nerdEye = new Vec3(tPos.getX() + 0.5, tPos.getY() + 1.05 + EYE_HEIGHT, tPos.getZ() + 0.5);
            Vec3 nerdAim = new Vec3(tPos.getX() + 0.5, tPos.getY(), tPos.getZ() + 0.5);
            if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)
                    || expected.getCollisionShape(level, tPos).isEmpty()
                    || RedstonePlacementRules.wantsTopHalf(expected)
                    || RedstonePlacementRules.getRequiredSideSupportDirection(expected) != null
                    || !RedstonePlacementRules.canBlockSurviveAt(level, tPos, expected)
                    || !RedstonePlacementRules.matchesPlacementRule(level, tPos, belowState, expected, Direction.UP, nerdEye, nerdAim)) {
                diagType++;
                continue;
            }
            if (belowState.canBeReplaced()
                    || RedstonePlacementRules.isFragileOrDependent(belowState)
                    || (!belowState.isFaceSturdy(level, tPos.below(), Direction.UP)
                    && !Block.isFaceFull(belowState.getCollisionShape(level, tPos.below()), Direction.UP))) {
                diagFloor++;
                continue;
            }
            Item neededItem = RedstonePlacementRules.getRequiredItem(expected);
            if (neededItem == Items.AIR || !SurvivalSupplyManager.hasItemInInventory(inv, neededItem)) {
                diagItem++;
                continue;
            }

            boolean hadOpenCol = false;
            for (int y = tPos.getY() + 1; y <= tPos.getY() + 14; y++) {
                if (System.nanoTime() > deadline) break shaftLoop;
                BlockPos colAtY = new BlockPos(tPos.getX(), y, tPos.getZ());
                if (!HumanNavigator.isPassableBlock(level, colAtY)
                        || !HumanNavigator.isPassableBlock(level, colAtY.above())) {
                    if (!hadOpenCol) diagBlockedAbove++;
                    break;
                }
                hadOpenCol = true;
                int drop = y - tPos.getY();
                boolean needsWater = drop >= 4;
                if (needsWater && (isNether || !hasWaterInInv || !areAllWallsWatertight(level, tPos, y - 1))) {
                    diagWater++;
                    continue;
                }

                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if (System.nanoTime() > deadline) break shaftLoop;
                    BlockPos rimSpot = new BlockPos(tPos.getX() + d.getStepX(), y, tPos.getZ() + d.getStepZ());
                    if (isBadRoofExit(rimSpot) || !HumanNavigator.isWalkableSpot(level, rimSpot)) {
                        diagRim++;
                        continue;
                    }

                    BlockPos pourWallPos = null;
                    Direction pourWallFace = null;
                    if (needsWater) {
                        BlockPos waterCell = new BlockPos(tPos.getX(), y - 1, tPos.getZ());
                        Vec3 rimEye = new Vec3(rimSpot.getX() + 0.5, rimSpot.getY() + EYE_HEIGHT, rimSpot.getZ() + 0.5);
                        Direction[] wallOrder = {d.getOpposite(), d.getClockWise(), d.getCounterClockWise(), d};
                        for (Direction wd : wallOrder) {
                            BlockPos wPos = waterCell.relative(wd);
                            BlockState wState = level.getBlockState(wPos);
                            if (wState.canBeReplaced()
                                    || RedstonePlacementRules.isInteractiveBlock(wState)
                                    || wState.getBlock() instanceof LiquidBlockContainer) {
                                continue;
                            }
                            Direction wFace = wd.getOpposite();
                            Vec3 hitPt = new Vec3(
                                    waterCell.getX() + 0.5 + wd.getStepX() * 0.49,
                                    waterCell.getY() + 0.5,
                                    waterCell.getZ() + 0.5 + wd.getStepZ() * 0.49
                            );
                            double maxPourReach = ReachCheck.getPlaceReach(4.15);
                            if (rimEye.distanceToSqr(hitPt) > maxPourReach * maxPourReach) continue;
                            Vec3 rayEnd = hitPt.add(hitPt.subtract(rimEye).normalize().scale(0.18));
                            BlockHitResult clip = level.clip(new ClipContext(
                                    rimEye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                            if (clip.getType() == HitResult.Type.BLOCK
                                    && clip.getBlockPos().equals(wPos)
                                    && clip.getDirection() == wFace) {
                                pourWallPos = wPos.immutable();
                                pourWallFace = wFace;
                                break;
                            }
                        }
                        if (pourWallPos == null) {
                            diagPour++;
                            continue;
                        }
                    }

                    boolean directWalk = rimSpot.equals(startFeet)
                            || isSpotWalkableBudgeted(level, startFeet, rimSpot, playerReachable, reachableComplete, aStarBudget, failedWalk);
                    PlatformAccessPlan climbPlan = null;
                    if (!directWalk && SleekConfig.get().useBambooScaffolding
                            && (availHotbarScaff > 0 || !placedTowerBases.isEmpty())
                            && !checkedRimPlatforms.contains(rimSpot)) {
                        refreshPlacedTowersRegistry(level, false);
                        Set<BlockPos> rimPlatform = HumanNavigator.floodReverseReachable(level, rimSpot, 768);
                        if (!rimPlatform.isEmpty() && !rimPlatform.contains(startFeet)) {
                            List<PlatformAccessPlan> cands = new ArrayList<>();
                            collectPlatformAccessCandidates(player, level, rimPlatform, rimSpot, tPos, 0,
                                    availHotbarScaff, totalScaff, playerReachable, reachableComplete, deadline, cands);
                            cands.sort(Comparator.comparingDouble(PlatformAccessPlan::score));
                            Set<BlockPos> failedBeside = new HashSet<>();
                            int[] towerAStarBudget = {6};
                            for (PlatformAccessPlan cand : cands) {
                                if (failedBeside.contains(cand.beside())) continue;
                                if (isSpotWalkableBudgeted(level, startFeet, cand.beside(),
                                        playerReachable, reachableComplete, towerAStarBudget, failedBeside)) {
                                    climbPlan = cand;
                                    break;
                                }
                            }
                            if (climbPlan == null) {
                                checkedRimPlatforms.addAll(rimPlatform);
                            }
                        } else {
                            checkedRimPlatforms.add(rimSpot);
                        }
                    }

                    if (!directWalk && climbPlan == null) {
                        diagClimb++;
                        continue;
                    }

                    Minecraft mc = Minecraft.getInstance();
                    if (SurvivalSupplyManager.findHotbarItem(inv, neededItem) < 0) {
                        if (SurvivalSupplyManager.tryStartBagSwap(mc, neededItem)) return true;
                        continue;
                    }
                    if (needsWater && SurvivalSupplyManager.findHotbarItem(inv, Items.WATER_BUCKET) < 0) {
                        if (SurvivalSupplyManager.tryStartBagSwap(mc, Items.WATER_BUCKET)) return true;
                        continue;
                    }

                    shaftTargetPos = tPos.immutable();
                    shaftRimSpot = rimSpot.immutable();
                    shaftRimY = y;
                    shaftNeedsWater = needsWater;
                    shaftWaterPos = needsWater ? new BlockPos(tPos.getX(), y - 1, tPos.getZ()) : null;
                    shaftWaterWallPos = pourWallPos;
                    shaftWaterWallFace = pourWallFace;
                    shaftJumpTriggered = false;
                    shaftJumpTicks = 0;

                    if (directWalk) {
                        shaftMode = true;
                        towerBase = null;
                        besideBase = null;
                        escapeExitSpot = null;
                        phase = Phase.SHAFT_WALK_RIM;
                        phaseTicks = 0;
                        aimStarted = false;
                        settleTicks = 0;
                        if (!rimSpot.equals(startFeet) && !HumanNavigator.navigateTo(level, player, rimSpot)) {
                            badShaftTargetUntilTick.put(tPos.immutable(), localTick + 240);
                            reset(mc);
                            continue;
                        }
                        return true;
                    } else if (commitPlatformAccessPlan(player, level, startFeet, climbPlan, true)) {
                        return true;
                    }
                }
            }
        }
        if (maxChecks > 0) {
            int pipe = lastPlannerDiag.indexOf("|shaft(");
            String baseDiag = (pipe >= 0) ? lastPlannerDiag.substring(0, pipe) : lastPlannerDiag;
            lastPlannerDiag = baseDiag + "|shaft(n=" + maxChecks
                    + ",bad=" + diagBad + ",pass=" + diagPass + ",type=" + diagType
                    + ",flr=" + diagFloor + ",itm=" + diagItem + ",blk=" + diagBlockedAbove
                    + ",wat=" + diagWater + ",rim=" + diagRim + ",pour=" + diagPour
                    + ",clm=" + diagClimb + ")";
        }
        return false;
    }

    private static boolean areAllWallsWatertight(ClientLevel level, BlockPos bottomPos, int topWallY) {
        for (int yy = bottomPos.getY(); yy <= topWallY; yy++) {
            BlockPos p = new BlockPos(bottomPos.getX(), yy, bottomPos.getZ());
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos wPos = p.relative(d);
                BlockState wState = level.getBlockState(wPos);
                if (wState.canBeReplaced() || RedstonePlacementRules.isFragileOrDependent(wState)) {
                    return false;
                }
                VoxelShape shape = wState.getCollisionShape(level, wPos);
                if (shape.isEmpty() || shape.max(Direction.Axis.Y) < 0.99) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void tickShaftWalkRim(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (shaftRimSpot == null || shaftTargetPos == null) {
            reset(mc);
            return;
        }
        boolean walkFailed = false;
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
            walkFailed = HumanNavigator.didLastWalkFail();
        }
        double rx = shaftRimSpot.getX() + 0.5;
        double rz = shaftRimSpot.getZ() + 0.5;
        double horiz = Math.hypot(rx - player.getX(), rz - player.getZ());
        if ((walkFailed && horiz > 1.6) || phaseTicks > 90) {
            badShaftTargetUntilTick.put(shaftTargetPos, localTick + 320);
            reset(mc);
            return;
        }
        if (horiz > 0.30 || Math.abs(player.getY() - shaftRimY) > 0.35 || !player.onGround()) {
            steerHorizontallyToward(mc, player, rx, rz, 0.16);
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        HumanLookController.clear();
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        if (shaftNeedsWater && shaftWaterPos != null && shaftWaterWallPos != null) {
            phase = Phase.SHAFT_POUR_WATER;
        } else {
            shaftWaterPos = null;
            phase = Phase.SHAFT_STEP_IN;
        }
    }

    private static void tickShaftPourWater(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (shaftWaterPos == null || shaftWaterWallPos == null || shaftWaterWallFace == null || shaftRimSpot == null) {
            reset(mc);
            return;
        }
        if (level.getBlockState(shaftWaterPos).is(Blocks.WATER) && level.getFluidState(shaftWaterPos).isSource()) {
            HumanLookController.clear();
            phase = Phase.SHAFT_WAIT_WATER;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            return;
        }
        Inventory inv = player.getInventory();
        int waterSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.WATER_BUCKET);
        if (waterSlot < 0 || phaseTicks > 75) {
            if (shaftTargetPos != null) badShaftTargetUntilTick.put(shaftTargetPos, localTick + 320);
            reset(mc);
            return;
        }
        if (inv.getSelectedSlot() != waterSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, waterSlot)) {
                clickCooldown = Math.max(clickCooldown, 1);
                return;
            }
            clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
        }

        HumanNavigator.releaseAllKeys(mc);
        mc.options.keyShift.setDown(false);

        if (!aimStarted) {
            Direction opp = shaftWaterWallFace;
            Vec3 aimPt = new Vec3(
                    shaftWaterWallPos.getX() + 0.5 + opp.getStepX() * 0.5,
                    shaftWaterWallPos.getY() + 0.5,
                    shaftWaterWallPos.getZ() + 0.5 + opp.getStepZ() * 0.5
            );
            expectedHitBlock = shaftWaterWallPos;
            expectedHitFace = opp;
            HumanLookController.aimAt(aimPt);
            aimStarted = true;
            settleTicks = 0;
            stackNoHitTicks = 0;
        }

        HumanLookController.tick(player);
        if (clickCooldown > 0) return;

        if (isScaffoldLookReady(player)) {
            BlockHitResult bhr = getMatchingHit(mc, expectedHitBlock, expectedHitFace);
            if (bhr != null) {
                stackNoHitTicks = 0;
                if (StationaryGate.isPlacementReady(player, false) && ++settleTicks >= 2) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, true, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(false);
                        settleTicks = 0;
                    }
                }
            } else if (++stackNoHitTicks >= 10) {
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                HumanLookController.clear();
            }
        }
    }

    private static void tickShaftWaitWater(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (shaftTargetPos == null || shaftWaterPos == null) {
            reset(mc);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        if (HumanNavigator.isWaterFluid(level, shaftTargetPos)) {
            phase = Phase.SHAFT_STEP_IN;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            return;
        }
        if (phaseTicks > 130) {
            badShaftTargetUntilTick.put(shaftTargetPos, localTick + 320);
            phase = Phase.SHAFT_CLIMB_AND_SCOOP;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
        }
    }

    private static void tickShaftStepIn(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (shaftTargetPos == null) {
            reset(mc);
            return;
        }
        if (phaseTicks > 120) {
            if (shaftWaterPos != null) {
                phase = Phase.SHAFT_CLIMB_AND_SCOOP;
                phaseTicks = 0;
                aimStarted = false;
                settleTicks = 0;
            } else {
                badShaftTargetUntilTick.put(shaftTargetPos, localTick + 240);
                reset(mc);
            }
            return;
        }

        double cx = shaftTargetPos.getX() + 0.5;
        double cz = shaftTargetPos.getZ() + 0.5;
        double horiz = Math.hypot(cx - player.getX(), cz - player.getZ());

        if (horiz < 0.30 && player.getY() <= shaftTargetPos.getY() + 0.40) {
            HumanNavigator.releaseAllKeys(mc);
            HumanLookController.clear();
            phase = Phase.SHAFT_NERD_POLE;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            shaftJumpTriggered = false;
            shaftJumpTicks = 0;
            return;
        }

        steerHorizontallyToward(mc, player, cx, cz, 0.08);
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(shaftNeedsWater && horiz < 0.30 && player.isInWater() && player.getY() > shaftTargetPos.getY() + 0.5);
    }

    private static void tickShaftNerdPole(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (shaftTargetPos == null) {
            reset(mc);
            return;
        }
        Inventory inv = player.getInventory();
        int rimFloorCap = (shaftWaterPos != null) ? (shaftWaterPos.getY() - 1) : (shaftRimY - 1);
        int maxAllowedY = Math.min(rimFloorCap,
                SleekConfig.get().layerByLayer ? HumanPlacer.getActiveLayerYForShaft(player, level) : Integer.MAX_VALUE);

        if (!level.getBlockState(shaftTargetPos).canBeReplaced()) {
            HumanPlacer.notifyBlueprintWorkExternal();
            BlockPos nextAbove = shaftTargetPos.above();
            BlockState nextExpected = BlueprintManager.getExpectedState(nextAbove);
            Vec3 nextEye = new Vec3(nextAbove.getX() + 0.5, nextAbove.getY() + 1.05 + EYE_HEIGHT, nextAbove.getZ() + 0.5);
            Vec3 nextAim = new Vec3(nextAbove.getX() + 0.5, nextAbove.getY(), nextAbove.getZ() + 0.5);
            if (nextAbove.getY() <= maxAllowedY
                    && nextExpected != null
                    && level.getBlockState(nextAbove).canBeReplaced()
                    && !RedstonePlacementRules.isBlockCorrect(level, nextAbove, level.getBlockState(nextAbove), nextExpected)
                    && RedstonePlacementRules.canSurviveWithoutSupport(nextExpected)
                    && !nextExpected.getCollisionShape(level, nextAbove).isEmpty()
                    && !RedstonePlacementRules.wantsTopHalf(nextExpected)
                    && RedstonePlacementRules.getRequiredSideSupportDirection(nextExpected) == null
                    && RedstonePlacementRules.matchesPlacementRule(
                            level, nextAbove, level.getBlockState(shaftTargetPos), nextExpected, Direction.UP, nextEye, nextAim)
                    && !BlueprintManager.wouldSealUnfilledWater(level, nextAbove)) {
                Item nextItem = RedstonePlacementRules.getRequiredItem(nextExpected);
                if (nextItem != Items.AIR && SurvivalSupplyManager.findHotbarItem(inv, nextItem) >= 0) {
                    shaftTargetPos = nextAbove.immutable();
                    phaseTicks = 0;
                    aimStarted = false;
                    settleTicks = 0;
                    shaftJumpTriggered = false;
                    shaftJumpTicks = 0;
                    return;
                }
            }
            HumanNavigator.releaseAllKeys(mc);
            HumanLookController.clear();
            phase = (shaftWaterPos != null) ? Phase.SHAFT_CLIMB_AND_SCOOP : Phase.SHAFT_EXIT_TOP;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            return;
        }

        BlockState expected = BlueprintManager.getExpectedState(shaftTargetPos);
        Item neededItem = expected != null ? RedstonePlacementRules.getRequiredItem(expected) : Items.AIR;
        int itemSlot = neededItem != Items.AIR ? SurvivalSupplyManager.findHotbarItem(inv, neededItem) : -1;
        if (itemSlot < 0 || phaseTicks > 140) {
            if (phaseTicks > 140) badShaftTargetUntilTick.put(shaftTargetPos, localTick + 240);
            HumanNavigator.releaseAllKeys(mc);
            HumanLookController.clear();
            phase = (shaftWaterPos != null) ? Phase.SHAFT_CLIMB_AND_SCOOP : Phase.SHAFT_EXIT_TOP;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            return;
        }

        if (inv.getSelectedSlot() != itemSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, itemSlot)) {
                clickCooldown = Math.max(clickCooldown, 1);
                return;
            }
            clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
        }

        double cx = shaftTargetPos.getX() + 0.5;
        double cz = shaftTargetPos.getZ() + 0.5;
        holdCenterCameraRelative(mc, player, cx, cz, 0.08);
        mc.options.keyShift.setDown(false);

        BlockPos supportBelow = shaftTargetPos.below();
        if (!aimStarted) {
            Vec3 aim = new Vec3(
                    cx + (RNG.nextDouble() - 0.5) * 0.14,
                    shaftTargetPos.getY(),
                    cz + (RNG.nextDouble() - 0.5) * 0.14
            );
            expectedHitBlock = supportBelow;
            expectedHitFace = Direction.UP;
            HumanLookController.aimAtForJump(aim, 0.85);
            aimStarted = true;
            settleTicks = 0;
            stackNoHitTicks = 0;
        }

        HumanLookController.tick(player);

        if (shaftNeedsWater && (player.isInWater() || HumanNavigator.isWaterFluid(level, shaftTargetPos))) {
            boolean aimReady = HumanLookController.isAirborneTrackingReady();
            boolean shouldSwimUp = player.getY() < shaftTargetPos.getY() + 1.50;
            mc.options.keyJump.setDown(aimReady && shouldSwimUp);

            if (clickCooldown <= 0 && aimReady
                    && player.getY() >= shaftTargetPos.getY() + 1.02
                    && player.getY() <= shaftTargetPos.getY() + 2.45) {
                BlockHitResult bhr = getMatchingHit(mc, supportBelow, Direction.UP);
                if (bhr != null) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(true);
                    }
                } else if (++stackNoHitTicks >= 12) {
                    aimStarted = false;
                    stackNoHitTicks = 0;
                }
            }
            return;
        }

        if (!shaftJumpTriggered) {
            mc.options.keyJump.setDown(false);
            if (player.onGround()
                    && HumanLookController.isFullySettled()
                    && Math.hypot(cx - player.getX(), cz - player.getZ()) < 0.24) {
                mc.options.keyJump.setDown(true);
                shaftJumpTriggered = true;
                shaftJumpTicks = 0;
            }
        } else {
            mc.options.keyJump.setDown(false);
            shaftJumpTicks++;
            if (player.onGround() && shaftJumpTicks >= 5) {
                shaftJumpTriggered = false;
                return;
            }
            if (clickCooldown <= 0
                    && !player.onGround()
                    && player.getY() >= shaftTargetPos.getY() + 1.02
                    && HumanLookController.isAirborneTrackingReady()) {
                BlockHitResult bhr = getMatchingHit(mc, supportBelow, Direction.UP);
                if (bhr != null) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(true);
                    }
                }
            }
        }
    }

    private static void tickShaftClimbAndScoop(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (shaftRimSpot == null || shaftWaterPos == null) {
            reset(mc);
            return;
        }
        double rx = shaftRimSpot.getX() + 0.5;
        double rz = shaftRimSpot.getZ() + 0.5;
        double horizToRim = Math.hypot(rx - player.getX(), rz - player.getZ());
        boolean onRim = player.onGround() && player.getY() >= shaftRimY - 0.25 && horizToRim < 0.48;

        if (!onRim) {
            if (phaseTicks > 240) {
                reset(mc);
                return;
            }
            aimStarted = false;
            settleTicks = 0;
            if (player.getY() < shaftRimY - 0.35) {
                steerHorizontallyToward(mc, player, shaftWaterPos.getX() + 0.5, shaftWaterPos.getZ() + 0.5, 0.08);
            } else {
                steerHorizontallyToward(mc, player, rx, rz, 0.14);
            }
            mc.options.keyJump.setDown(player.isInWater() || player.getY() < shaftRimY - 0.05 || player.horizontalCollision);
            mc.options.keyShift.setDown(false);
            return;
        }

        HumanNavigator.releaseAllKeys(mc);
        mc.options.keyShift.setDown(false);

        if (!level.getFluidState(shaftWaterPos).isSource()) {
            if (settleTicks == 0) settleTicks = 1;
            else reset(mc);
            return;
        }

        Inventory inv = player.getInventory();
        int emptySlot = SurvivalSupplyManager.findHotbarItem(inv, Items.BUCKET);
        if (emptySlot < 0 || phaseTicks > 280) {
            reset(mc);
            return;
        }
        if (inv.getSelectedSlot() != emptySlot) {
            if (!HumanHotbarController.stepTowardSlot(player, emptySlot)) {
                clickCooldown = Math.max(clickCooldown, 1);
                return;
            }
            clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
        }

        if (!aimStarted) {
            Vec3 aim = new Vec3(
                    shaftWaterPos.getX() + 0.5 + (RNG.nextDouble() - 0.5) * 0.16,
                    shaftWaterPos.getY() + 0.45,
                    shaftWaterPos.getZ() + 0.5 + (RNG.nextDouble() - 0.5) * 0.16
            );
            HumanLookController.aimAt(aim);
            aimStarted = true;
            settleTicks = 0;
        }

        HumanLookController.tick(player);
        if (clickCooldown > 0) return;

        if (isScaffoldLookReady(player)) {
            Vec3 eye = player.getEyePosition();
            Vec3 lookVec = player.getViewVector(1.0f);
            double scoopReach = ReachCheck.getPlaceReach(4.4);
            BlockHitResult fluidHit = level.clip(new ClipContext(
                    eye, eye.add(lookVec.scale(scoopReach)), ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player
            ));
            if (fluidHit.getType() == HitResult.Type.BLOCK
                    && fluidHit.getBlockPos().equals(shaftWaterPos)
                    && ReachCheck.isPointWithinFaceReach(eye, fluidHit.getLocation(), shaftWaterPos,
                    level.getBlockState(shaftWaterPos), level, fluidHit.getDirection(), scoopReach)) {
                if (StationaryGate.isPlacementReady(player, false) && ++settleTicks >= 2) {
                    BlockHitResult solidHit = (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) ? bhr : null;
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, solidHit, true, true, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(false);
                        settleTicks = 0;
                    }
                }
            }
        }
    }

    private static void tickShaftExitTop(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (shaftRimSpot == null) {
            reset(mc);
            return;
        }
        double rx = shaftRimSpot.getX() + 0.5;
        double rz = shaftRimSpot.getZ() + 0.5;
        double horiz = Math.hypot(rx - player.getX(), rz - player.getZ());
        if (horiz < 0.45 && Math.abs(player.getY() - shaftRimY) < 0.35 && player.onGround()) {
            HumanNavigator.releaseAllKeys(mc);
            reset(mc);
            return;
        }
        if (player.getY() < shaftRimY - 1.15 || phaseTicks > 70) {
            HumanNavigator.releaseAllKeys(mc);
            reset(mc);
            return;
        }
        steerHorizontallyToward(mc, player, rx, rz, 0.14);
        mc.options.keyJump.setDown(player.getY() < shaftRimY - 0.12 && player.onGround());
        mc.options.keyShift.setDown(false);
    }

    private static void holdCenterCameraRelative(Minecraft mc, LocalPlayer player, double tx, double tz, double deadzone) {
        if (mc == null || mc.options == null || player == null) return;
        if (centerNudgeTicks > 0) {
            centerNudgeTicks--;
            mc.options.keyUp.setDown(centerNudgeW);
            mc.options.keyDown.setDown(centerNudgeS);
            mc.options.keyLeft.setDown(centerNudgeA);
            mc.options.keyRight.setDown(centerNudgeD);
            return;
        }
        if (centerNudgeRestTicks > 0) {
            centerNudgeRestTicks--;
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }
        if (--centerDriftTicks <= 0) {
            centerDriftTicks = HumanRhythmEngine.exGaussianTicksUnpaced(14.0, 3.0, 3.5, 9, 24);
            centerDriftX = (RNG.nextDouble() * 2.0 - 1.0) * 0.15;
            centerDriftZ = (RNG.nextDouble() * 2.0 - 1.0) * 0.15;
        }
        double dx = (tx + centerDriftX) - player.getX();
        double dz = (tz + centerDriftZ) - player.getZ();
        double dist = Math.hypot(dx, dz);
        double relaxedDeadzone = Math.max(deadzone + 0.08, 0.18);
        if (dist <= relaxedDeadzone) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }
        float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        double relRad = Math.toRadians(Mth.wrapDegrees(moveYaw - player.getYRot()));
        double fwd = Math.cos(relRad);
        double strafe = -Math.sin(relRad);
        centerNudgeW = fwd > 0.36;
        centerNudgeS = fwd < -0.36;
        centerNudgeA = strafe > 0.36;
        centerNudgeD = strafe < -0.36;
        centerNudgeTicks = HumanRhythmEngine.exGaussianTicks(2.6, 0.65, 0.85, 2, 5);
        centerNudgeRestTicks = HumanRhythmEngine.exGaussianTicks(4.8, 1.3, 1.8, 3, 10);
        mc.options.keyUp.setDown(centerNudgeW);
        mc.options.keyDown.setDown(centerNudgeS);
        mc.options.keyLeft.setDown(centerNudgeA);
        mc.options.keyRight.setDown(centerNudgeD);
    }

    private static void tickDescend(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!level.isLoaded(towerBase) || !level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
            reset(mc);
            return;
        }
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
            if (HumanNavigator.didLastWalkFail()) {
                badDescendUntilTick.put(towerBase, localTick + 250);
                reset(mc);
                return;
            }
            phaseTicks = 0;
        }
        if (phaseTicks > 360) {
            HumanNavigator.releaseAllKeys(mc);
            if (breakAfterDescend) {
                phase = Phase.STEP_OFF;
                phaseTicks = 0;
            } else {
                badDescendUntilTick.put(towerBase, localTick + 250);
                reset(mc);
            }
            return;
        }
        double targetX = towerBase.getX() + 0.5;
        double targetZ = towerBase.getZ() + 0.5;
        double horizDist = Math.hypot(targetX - player.getX(), targetZ - player.getZ());

        int stopY = getDescentStopY();
        if (player.getY() <= stopY + 0.12) {
            HumanNavigator.releaseAllKeys(mc);
            if (besideBase != null) {
                phase = Phase.STEP_OFF;
                phaseTicks = 0;
            } else {
                reset(mc);
            }
            return;
        }
        steerHorizontallyToward(mc, player, targetX, targetZ, 0.10);
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(horizDist < 0.19);
    }

    private static void tickStepOff(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
            placedTowerBases.remove(towerBase);
            HumanNavigator.releaseAllKeys(mc);
            if (!breakAfterDescend) {
                reset(mc);
                return;
            }
            lastRemainingAbove = countScaffoldingAbove(level, towerBase);
            unchangedAboveTicks = 0;
            phase = Phase.COLLECT_DROPS;
            phaseTicks = 0;
            quietDropTicks = 0;
            return;
        }
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
            if (HumanNavigator.didLastWalkFail()) {
                if (breakAfterDescend) {
                    badCleanupUntilTick.put(towerBase, localTick + 250);
                    reset(mc);
                    return;
                } else if (player.position().distanceToSqr(besideBase.getX() + 0.5, besideBase.getY(), besideBase.getZ() + 0.5) > 2.0 * 2.0) {
                    placedTowerBases.add(towerBase.immutable());
                    reset(mc);
                    return;
                }
            }
            phaseTicks = 0;
        }
        double tx = besideBase.getX() + 0.5;
        double tz = besideBase.getZ() + 0.5;
        double stepOffRadius = player.isInWater() ? 0.58 : 0.42;
        if (Math.hypot(tx - player.getX(), tz - player.getZ()) < stepOffRadius || phaseTicks > 55) {
            HumanNavigator.releaseAllKeys(mc);
            if (!breakAfterDescend) {
                placedTowerBases.add(towerBase.immutable());
                reset(mc);
                return;
            }
            phase = Phase.BREAK_BASE;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            stackNoHitTicks = 0;
            return;
        }
        steerHorizontallyToward(mc, player, tx, tz, 0.18);
        boolean waterHop = player.isInWater()
                && (player.isUnderWater() || besideBase.getY() > player.getY() + 0.15 || player.horizontalCollision);
        mc.options.keyJump.setDown(waterHop);
        mc.options.keyShift.setDown(false);
    }

    private static void tickBreakBase(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
            BlockPos brokenBase = towerBase.immutable();
            placedTowerBases.remove(brokenBase);
            towerPlacedAtTick.remove(brokenBase);
            if (brokenBase.equals(protectedAnchorBase)) {
                protectedAnchorBase = null;
                protectedAnchorUntilTick = -1000L;
            }
            int breaks = recentColumnBreakCount.merge(brokenBase, 1, Integer::sum);
            long colCooldown = preserveTargetBlacklistOnBreak
                    ? Math.min(1800L, 500L * breaks)
                    : Math.min(1200L, 260L * breaks);
            badColumnBaseUntilTick.put(brokenBase, localTick + colCooldown);
            clearBlacklistsNear(brokenBase, preserveTargetBlacklistOnBreak);
            preserveTargetBlacklistOnBreak = false;
            HumanPlacer.releaseAttackKey(mc);
            mc.options.keyShift.setDown(false);
            HumanLookController.clear();
            lastRemainingAbove = countScaffoldingAbove(level, towerBase);
            unchangedAboveTicks = 0;
            phase = Phase.COLLECT_DROPS;
            phaseTicks = 0;
            quietDropTicks = 0;
            itemChaseTicks.clear();
            return;
        }

        int prevSlot = player.getInventory().getSelectedSlot();
        if (!selectSafeBreakingSlot(player)) {
            clickCooldown = Math.max(clickCooldown, 1);
            return;
        }
        if (player.getInventory().getSelectedSlot() != prevSlot) {
            clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
        }
        boolean inWater = player.isInWater();
        HumanNavigator.releaseAllKeys(mc);
        if (breakRetryCount > 0 && !inWater) mc.options.keyShift.setDown(true);
        if (inWater && besideBase != null) {
            HumanNavigator.holdStationInWater(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5, 0.18);
        }
        treadWaterIfFloating(mc, player);

        if (!aimStarted) {
            Vec3 aimPoint = findClearPointOnBlock(level, player, towerBase);
            if (aimPoint == null) {
                Direction side = sideFacingPlayer(towerBase, player.getEyePosition());
                double fallbackY = (breakRetryCount % 2 == 1) ? 0.93 : 0.30;
                aimPoint = new Vec3(towerBase.getX() + 0.5 + side.getStepX() * 0.5,
                        towerBase.getY() + fallbackY, towerBase.getZ() + 0.5 + side.getStepZ() * 0.5);
            }
            expectedHitBlock = towerBase;
            expectedHitFace = null;
            HumanLookController.aimAt(aimPoint);
            aimStarted = true;
            settleTicks = 0;
            stackNoHitTicks = 0;
        }

        HumanLookController.tick(player);

        if (clickCooldown <= 0 && isScaffoldLookReady(player)) {
            BlockHitResult bhr = getMatchingHit(mc, towerBase, null, true);
            if (bhr != null && level.getBlockState(bhr.getBlockPos()).is(Blocks.SCAFFOLDING)) {
                stackNoHitTicks = 0;
                int neededSettle = inWater ? 1 : 2;
                boolean stationaryReady = inWater || StationaryGate.isPlacementReady(player, false);
                if (stationaryReady && ++settleTicks >= neededSettle) {
                    if (HumanPlacer.performLegitAttackBlock(mc, player, bhr.getBlockPos(), bhr.getDirection(), true, ClickArbiter.Source.SCAFFOLD)) {
                        clickCooldown = scaffoldPacedCooldown(false);
                        settleTicks = 0;
                    }
                }
                return;
            } else if (++stackNoHitTicks >= 8) {
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                HumanLookController.clear();
            }
        }

        int maxBreakTicks = inWater ? 48 : 26;
        if (phaseTicks > maxBreakTicks) {
            HumanPlacer.releaseAttackKey(mc);
            mc.options.keyShift.setDown(false);
            HumanLookController.clear();
            breakRetryCount++;

            if (breakRetryCount <= 3) {
                BlockPos alt = findAlternativeBesideSpot(level, player, towerBase, besideBase);
                if (alt != null) besideBase = alt;
                phase = Phase.STEP_OFF;
                phaseTicks = 0;
                aimStarted = false;
            } else {
                badCleanupUntilTick.put(towerBase, localTick + 250);
                lastRemainingAbove = countScaffoldingAbove(level, towerBase);
                unchangedAboveTicks = 0;
                phase = Phase.COLLECT_DROPS;
                phaseTicks = 0;
                quietDropTicks = 0;
            }
        }
    }

    private static void tickCollectDrops(Minecraft mc, LocalPlayer player, ClientLevel level) {
        int maxCollectTicks = reclaimAllMode ? 420 : 280;
        if (phaseTicks > maxCollectTicks || !hasInventorySpaceForScaffolding(player.getInventory())) {
            if (reclaimAllMode && hasInventorySpaceForScaffolding(player.getInventory())
                    && startNextReclaimAllTarget(mc, player, level, null, false, chainedBreakCount + 1)) {
                return;
            }
            reset(mc);
            return;
        }

        int nowAbove = countScaffoldingAbove(level, towerBase);
        if (nowAbove < lastRemainingAbove) {
            lastRemainingAbove = nowAbove;
            unchangedAboveTicks = 0;
        } else if (nowAbove > 0) {
            unchangedAboveTicks++;
        } else {
            lastRemainingAbove = 0;
            unchangedAboveTicks = 0;
        }

        boolean columnStillFalling = (nowAbove > 0 && unchangedAboveTicks < 14);

        AABB searchBox = new AABB(
                towerBase.getX() - 9.0, towerBase.getY() - 5.0, towerBase.getZ() - 9.0,
                towerBase.getX() + 10.0, towerBase.getY() + MAX_TOWER_HEIGHT + 4.0, towerBase.getZ() + 10.0
        );

        // Wait calmly for falling scaffolding to land before walking/looking for drops
        List<ItemEntity> allScaff = level.getEntitiesOfClass(ItemEntity.class, searchBox,
                e -> e.isAlive() && e.getItem().is(Items.SCAFFOLDING));
        boolean anyFalling = false;
        for (int i = 0; i < allScaff.size(); i++) {
            ItemEntity it = allScaff.get(i);
            if (!it.onGround() && !it.isInWater() && it.getY() <= player.getY() + 16.0) {
                anyFalling = true;
                break;
            }
        }
        if ((columnStillFalling || anyFalling) && phaseTicks < 45) {
            HumanNavigator.stop(mc);
            HumanNavigator.releaseAllKeys(mc);
            if (phaseTicks <= 1) {
                HumanLookController.aimAt(new Vec3(towerBase.getX() + 0.5,
                        Math.max(player.getY() + 0.4, towerBase.getY() + 0.5), towerBase.getZ() + 0.5));
            }
            HumanLookController.tick(player);
            return;
        }

        int maxChase = reclaimAllMode ? 65 : 42;
        List<ItemEntity> drops = new ArrayList<>();
        for (int i = 0; i < allScaff.size(); i++) {
            ItemEntity e = allScaff.get(i);
            if (!e.onGround() && !e.isInWater()) continue;
            // Ignore drops stranded high up on roofs/ledges so we never jump off trying to grab them
            if (e.getY() > player.getY() + 2.6 || e.getY() < player.getY() - 5.0) continue;
            if (itemChaseTicks.getOrDefault(e.getId(), 0) >= maxChase) continue;
            if (e.distanceToSqr(player) <= 3.5 * 3.5 || hasDropLineOfSight(level, player, e)) {
                drops.add(e);
            }
        }

        if (drops.isEmpty()) {
            HumanNavigator.stop(mc);
            chasingDropEntityId = -1;
            if (phaseTicks < 16 && nowAbove == 0
                    && hasSafeWalkStepTo(level, player, towerBase.getX() + 0.5, towerBase.getZ() + 0.5)) {
                steerHorizontallyToward(mc, player, towerBase.getX() + 0.5, towerBase.getZ() + 0.5, 0.40);
                return;
            }
            HumanNavigator.releaseAllKeys(mc);
            if (!columnStillFalling && ++quietDropTicks >= 8) {
                int maxChain = reclaimAllMode ? 64 : 8;
                if (nowAbove > 0 && breakAfterDescend && chainedBreakCount < maxChain) {
                    BlockPos broken = towerBase;
                    int nextChain = chainedBreakCount + 1;
                    List<BlockPos> supportingBases = findConnectedSupportingBases(level, player, broken);
                    for (BlockPos supportBase : supportingBases) {
                        placedTowerBases.add(supportBase.immutable());
                        if (startBreakSpecificColumn(mc, player, level, supportBase, nextChain, null, false, reclaimAllMode)) {
                            return;
                        }
                    }
                }
                if (reclaimAllMode
                        && startNextReclaimAllTarget(mc, player, level, null, false, chainedBreakCount + 1)) {
                    return;
                }
                reset(mc);
            }
            return;
        }

        if (phaseTicks <= 1) {
            dropLookScanTicks = HumanRhythmEngine.exGaussianTicks(4.0, 0.9, 1.1, 3, 8);
            dropLastAimPos = null;
        }
        quietDropTicks = 0;

        // Lock onto one settled drop at a time so the camera doesn't whip back and forth
        ItemEntity chosen = null;
        if (chasingDropEntityId >= 0) {
            for (int i = 0; i < drops.size(); i++) {
                if (drops.get(i).getId() == chasingDropEntityId) {
                    chosen = drops.get(i);
                    break;
                }
            }
        }
        if (chosen == null) {
            drops.sort(Comparator.comparingDouble(e -> e.distanceToSqr(player)));
            chosen = drops.getFirst();
            chasingDropEntityId = chosen.getId();
            dropLastAimPos = null;
        }

        if (dropLookScanTicks > 0) {
            dropLookScanTicks--;
            HumanNavigator.releaseAllKeys(mc);
            if (dropLastAimPos == null) {
                dropLastAimPos = chosen.position().add(0.0, 0.20, 0.0);
                HumanLookController.aimAt(dropLastAimPos);
            }
            HumanLookController.tick(player);
            return;
        }
        itemChaseTicks.merge(chosen.getId(), 1, Integer::sum);

        double horizDist = Math.hypot(chosen.getX() - player.getX(), chosen.getZ() - player.getZ());
        double dy = chosen.getY() - player.getY();
        boolean needsNav = horizDist > 1.75 || dy > 0.45 || dy < -0.55
                || !hasSafeWalkStepTo(level, player, chosen.getX(), chosen.getZ());

        if (needsNav) {
            if (!HumanNavigator.isMoving()) {
                BlockPos walkableGoal = findClosestWalkableNear(level, chosen.blockPosition());
                if (walkableGoal != null
                        && walkableGoal.distSqr(HumanNavigator.getPlayerFeetPos(player)) <= 12 * 12
                        && HumanNavigator.navigateTo(level, player, walkableGoal)) {
                    HumanNavigator.tick(mc);
                    return;
                }
                itemChaseTicks.put(chosen.getId(), maxChase);
                chasingDropEntityId = -1;
                HumanNavigator.releaseAllKeys(mc);
                return;
            }
            if (!HumanNavigator.tick(mc)) return;
            if (HumanNavigator.didLastWalkFail()) {
                itemChaseTicks.put(chosen.getId(), maxChase);
                chasingDropEntityId = -1;
                return;
            }
        } else if (HumanNavigator.isMoving()) {
            HumanNavigator.stop(mc);
        }

        HumanLookController.clear();
        if (hasSafeWalkStepTo(level, player, chosen.getX(), chosen.getZ())) {
            steerHorizontallyToward(mc, player, chosen.getX(), chosen.getZ(), 0.28);
            boolean waterSwim = player.isInWater()
                    && (player.isUnderWater() || chosen.getY() >= player.getY() - 0.15 || player.horizontalCollision);
            mc.options.keyJump.setDown(waterSwim);
            mc.options.keyShift.setDown(false);
        } else {
            itemChaseTicks.put(chosen.getId(), maxChase);
            chasingDropEntityId = -1;
            HumanNavigator.releaseAllKeys(mc);
        }
    }

    private static int countScaffoldingAbove(ClientLevel level, BlockPos base) {
        if (base == null) return 0;
        int count = 0;
        for (int y = base.getY(); y <= base.getY() + MAX_TOWER_HEIGHT + 2; y++) {
            if (level.getBlockState(new BlockPos(base.getX(), y, base.getZ())).is(Blocks.SCAFFOLDING)) {
                count++;
            }
        }
        return count;
    }

    private static List<BlockPos> findConnectedSupportingBases(ClientLevel level, LocalPlayer player, BlockPos brokenBase) {
        BlockPos seed = null;
        for (int y = brokenBase.getY(); y <= brokenBase.getY() + MAX_TOWER_HEIGHT + 2; y++) {
            BlockPos p = new BlockPos(brokenBase.getX(), y, brokenBase.getZ());
            if (level.getBlockState(p).is(Blocks.SCAFFOLDING)) {
                seed = p;
                break;
            }
        }
        if (seed == null) return List.of();

        Set<BlockPos> visited = new HashSet<>();
        Queue<BlockPos> queue = new ArrayDeque<>();
        List<BlockPos> bases = new ArrayList<>();
        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);

        visited.add(seed);
        queue.add(seed);

        while (!queue.isEmpty() && visited.size() < 80) {
            BlockPos cur = queue.poll();
            BlockState below = level.getBlockState(cur.below());
            if (!below.is(Blocks.SCAFFOLDING)
                    && !below.canBeReplaced()
                    && !BlueprintManager.isBlueprintScaffolding(cur)
                    && !isBadCleanup(cur)
                    && !(cur.getX() == playerFeet.getX() && cur.getZ() == playerFeet.getZ())) {
                bases.add(cur);
            }
            for (Direction d : Direction.values()) {
                BlockPos nb = cur.relative(d);
                if (visited.contains(nb)) continue;
                if (!level.getBlockState(nb).is(Blocks.SCAFFOLDING)) continue;
                visited.add(nb);
                queue.add(nb);
            }
        }

        bases.sort(Comparator.comparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));
        return bases;
    }

    private static boolean isBadTower(TowerKey key) {
        Long until = badTowerUntilTick.get(key);
        if (until != null && localTick < until) return true;
        Long colUntil = badColumnBaseUntilTick.get(new BlockPos(key.x(), key.baseY(), key.z()));
        return colUntil != null && localTick < colUntil;
    }

    private static boolean isBadAnchor(BlockPos pos) {
        Long until = badAnchorUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static boolean hasInventorySpaceForScaffolding(Inventory inv) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || (st.is(Items.SCAFFOLDING) && st.getCount() < st.getMaxStackSize())) return true;
        }
        return false;
    }

    private static boolean selectSafeBreakingSlot(LocalPlayer player) {
        Inventory inv = player.getInventory();
        if (!inv.getItem(inv.getSelectedSlot()).getItem().toString().contains("sword")) return true;
        int scaffSlot = findScaffoldingHotbarSlot(inv);
        if (scaffSlot >= 0) {
            return HumanHotbarController.stepTowardSlot(player, scaffSlot);
        }
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || !st.getItem().toString().contains("sword")) {
                return HumanHotbarController.stepTowardSlot(player, i);
            }
        }
        return true;
    }

    private static Vec3 findClearPointOnBlock(ClientLevel level, LocalPlayer player, BlockPos pos) {
        Vec3 eye = player.getEyePosition();
        Direction[] faces = {sideFacingPlayer(pos, eye), Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        double[][] pts = {{0.50, 0.30}, {0.50, 0.93}, {0.07, 0.35}, {0.93, 0.35}, {0.50, 0.50}, {0.07, 0.70}};

        for (Direction f : faces) {
            for (double[] p : pts) {
                double ox = (f == Direction.EAST) ? 1.0 : (f == Direction.WEST ? 0.0 : p[0]);
                double oz = (f == Direction.SOUTH) ? 1.0 : (f == Direction.NORTH ? 0.0 : p[0]);
                Vec3 pt = new Vec3(pos.getX() + ox, pos.getY() + p[1], pos.getZ() + oz);
                Vec3 rayEnd = pt.add(pt.subtract(eye).normalize().scale(0.06));
                BlockHitResult clip = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(pos)) return pt;
            }
        }
        return null;
    }

    private static void clearBlacklistsNear(BlockPos center, boolean preserveFailedTargets) {
        if (center == null) return;
        int cx = center.getX();
        int cz = center.getZ();
        badTowerUntilTick.entrySet().removeIf(e -> {
            if (e.getKey().x() == cx && e.getKey().z() == cz) return false;
            int dx = e.getKey().x() - cx;
            int dz = e.getKey().z() - cz;
            return dx * dx + dz * dz <= 36;
        });
        if (preserveFailedTargets) return;
        badTowerTargetUntilTick.entrySet().removeIf(e -> {
            int dx = e.getKey().getX() - cx;
            int dz = e.getKey().getZ() - cz;
            return dx * dx + dz * dz <= 36;
        });
        badAnchorUntilTick.entrySet().removeIf(e -> {
            int dx = e.getKey().getX() - cx;
            int dz = e.getKey().getZ() - cz;
            return dx * dx + dz * dz <= 36;
        });
    }

    private static BlockPos findAlternativeBesideSpot(ClientLevel level, LocalPlayer player, BlockPos base, BlockPos avoid) {
        BlockPos shallowFallback = null;
        BlockPos swimFallback = null;
        int maxDy = HumanNavigator.isWaterFluid(level, base) ? 2 : 0;
        for (int dy = 0; dy <= maxDy; dy++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos adj = base.offset(d.getStepX(), dy, d.getStepZ());
                if (adj.equals(avoid)) continue;
                boolean dry = dy == 0 && HumanNavigator.isWalkableSpot(level, adj);
                boolean shallowWet = !dry && dy == 0 && HumanNavigator.isShallowSurfaceWaterSpot(level, adj);
                boolean surfaceSwim = !dry && !shallowWet && HumanNavigator.isSurfaceSwimSpot(level, adj);
                if (!dry && !shallowWet && !surfaceSwim) continue;
                if (level.getBlockState(adj).is(Blocks.SCAFFOLDING)
                        || level.getBlockState(adj.above()).is(Blocks.SCAFFOLDING)
                        || level.getBlockState(adj.below()).is(Blocks.SCAFFOLDING)) continue;
                if (dry) return adj;
                if (shallowWet && shallowFallback == null) shallowFallback = adj;
                else if (surfaceSwim && swimFallback == null) swimFallback = adj;
            }
        }
        return shallowFallback != null ? shallowFallback : swimFallback;
    }

    private static BlockPos findClosestWalkableNear(ClientLevel level, BlockPos target) {
        if (HumanNavigator.isSurfaceOrDrySpot(level, target)) return target;
        BlockPos wetFallback = null;
        for (int dy = 0; dy >= -1; dy--) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos cand = target.offset(d.getStepX(), dy, d.getStepZ());
                if (HumanNavigator.isWalkableSpot(level, cand)) return cand;
                if (wetFallback == null && HumanNavigator.isSurfaceSwimSpot(level, cand)) wetFallback = cand;
            }
        }
        return wetFallback;
    }

    private static boolean hasSafeWalkStepTo(ClientLevel level, LocalPlayer player, double targetX, double targetZ) {
        if (player == null || level == null) return false;
        double dx = targetX - player.getX();
        double dz = targetZ - player.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= 0.35) return true;
        int feetY = Mth.floor(player.getY() + 0.25);
        int steps = Math.max(1, Math.min(4, (int) Math.ceil(dist / 0.55)));
        for (int s = 1; s <= steps; s++) {
            double t = (double) s / steps;
            BlockPos cell = new BlockPos(Mth.floor(player.getX() + dx * t), feetY, Mth.floor(player.getZ() + dz * t));
            if (HumanNavigator.isAdjacentToLava(level, cell)) return false;
            boolean ok = HumanNavigator.isWalkableSpot(level, cell)
                    || HumanNavigator.isWalkableSpot(level, cell.below())
                    || HumanNavigator.isSurfaceSwimSpot(level, cell);
            if (!ok) return false;
        }
        return true;
    }

    private static void steerHorizontallyToward(Minecraft mc, LocalPlayer player, double tx, double tz, double stopRadius) {
        double dx = tx - player.getX();
        double dz = tz - player.getZ();
        if (Math.hypot(dx, dz) <= stopRadius) {
            steerPrevW = false;
            steerPrevS = false;
            steerPrevA = false;
            steerPrevD = false;
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }

        float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float yawDiff = Mth.wrapDegrees(moveYaw - player.getYRot());
        // Discrete deadband steering instead of every-tick proportional yaw tracking
        if (Math.abs(yawDiff) > steerDeadband || --steerCoastTicks <= 0) {
            if (Math.abs(yawDiff) <= steerDeadband * 0.6f) {
                steerDeadband = 7.0f + RNG.nextFloat() * 6.0f;
                steerCoastTicks = HumanRhythmEngine.exGaussianTicksUnpaced(7.0, 2.0, 2.4, 4, 14);
            }
            float maxStep = 7.5f + RNG.nextFloat() * 5.5f;
            HumanLookController.steerSmooth(player, moveYaw, player.getXRot(), maxStep, 2.5f);
        }

        double relRad = Math.toRadians(Mth.wrapDegrees(moveYaw - player.getYRot()));
        double fwd = Math.cos(relRad);
        double strafe = -Math.sin(relRad);
        steerPrevW = steerPrevW ? (fwd > 0.20) : (fwd > 0.38);
        steerPrevS = steerPrevS ? (fwd < -0.24) : (fwd < -0.44);
        steerPrevA = steerPrevA ? (strafe > 0.22) : (strafe > 0.40);
        steerPrevD = steerPrevD ? (strafe < -0.22) : (strafe < -0.40);
        mc.options.keyUp.setDown(steerPrevW);
        mc.options.keyDown.setDown(steerPrevS);
        mc.options.keyLeft.setDown(steerPrevA);
        mc.options.keyRight.setDown(steerPrevD);
    }

    private static BlockPos findSolidColumnBase(ClientLevel level, int x, int desiredStandY, int z) {
        for (int y = desiredStandY - 1; y >= desiredStandY - MAX_TOWER_HEIGHT; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            if (!state.canBeReplaced() && !state.is(Blocks.SCAFFOLDING)) {
                return isValidScaffoldFloor(level, pos) ? pos.above() : null;
            }
        }
        return null;
    }

    private static boolean isScaffoldFluidAllowed(ClientLevel level, BlockPos pos) {
        return !HumanNavigator.isUnsafeFluid(level, pos)
                && !level.getBlockState(pos).is(Blocks.BUBBLE_COLUMN);
    }

    private static void treadWaterIfFloating(Minecraft mc, LocalPlayer player) {
        if (!player.isInWater()) return;
        if (player.onGround() && !player.isUnderWater()) return;
        if (--waterBobTicks <= 0) {
            waterBobTicks = HumanRhythmEngine.exGaussianTicksUnpaced(10.5, 2.4, 2.8, 7, 18);
            waterBobOffset = 0.04 + RNG.nextDouble() * 0.28;
        }
        double targetY = besideBase != null ? (besideBase.getY() + waterBobOffset) : (player.getY() + (waterBobOffset - 0.14));
        boolean shouldRise = player.isUnderWater()
                || player.getY() < targetY
                || (player.getDeltaMovement().y < -0.025 && player.getY() < targetY + 0.22);
        mc.options.keyJump.setDown(shouldRise);
    }

    private static boolean isScaffoldLookReady(LocalPlayer player) {
        return (player.isInWater() || !player.onGround())
                ? HumanLookController.isAirborneTrackingReady()
                : HumanLookController.isFullySettled();
    }

    private static int getDescentStopY() {
        if (towerBase == null) return 0;
        if (besideBase != null
                && besideBase.getY() > towerBase.getY()
                && besideBase.getY() <= targetStandY
                && Math.abs(besideBase.getX() - towerBase.getX()) + Math.abs(besideBase.getZ() - towerBase.getZ()) == 1) {
            return besideBase.getY();
        }
        return towerBase.getY();
    }

    private static boolean isUnsafeMachineScaffoldCell(ClientLevel level, BlockPos p) {
        if (BlueprintManager.isPlannedUnfilledFluidOrHazard(level, p) || BlueprintManager.isInFrontOfBlueprintPiston(p)) {
            return true;
        }
        BlockState st = level.getBlockState(p);
        if (st.is(Blocks.TRIPWIRE) || st.is(Blocks.PISTON_HEAD) || st.is(Blocks.MOVING_PISTON)
                || st.getBlock() instanceof net.minecraft.world.level.block.BasePressurePlateBlock
                || st.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock) {
            return true;
        }
        for (Direction d : Direction.values()) {
            BlockState nb = level.getBlockState(p.relative(d));
            if (nb.getBlock() instanceof PistonBaseBlock
                    && nb.hasProperty(BlockStateProperties.FACING)
                    && nb.getValue(BlockStateProperties.FACING) == d.getOpposite()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidScaffoldFloor(ClientLevel level, BlockPos floorPos) {
        BlockState state = level.getBlockState(floorPos);
        if (state.isAir() || state.canBeReplaced() || state.is(Blocks.SCAFFOLDING)) return false;
        if (state.getBlock() instanceof ObserverBlock
                || state.getBlock() instanceof SculkSensorBlock
                || state.getBlock() instanceof TntBlock
                || state.getBlock() instanceof PistonBaseBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.DispenserBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.DropperBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.HopperBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.RepeaterBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.ComparatorBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.RedstoneWireBlock
                || state.getBlock() instanceof TripWireHookBlock) {
            return false;
        }
        if (state.is(Blocks.RESPAWN_ANCHOR) || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.SLIME_BLOCK) || state.is(Blocks.HONEY_BLOCK)
                || state.is(Blocks.PISTON_HEAD) || state.is(Blocks.MOVING_PISTON)) {
            return false;
        }
        if (!state.isFaceSturdy(level, floorPos, Direction.UP)) return false;
        if (!isScaffoldFluidAllowed(level, floorPos.above())) return false;
        if (isUnsafeMachineScaffoldCell(level, floorPos.above())) return false;
        return ScaffoldingBlock.getDistance(level, floorPos.above()) == 0;
    }

    private static boolean isSupportColumnClear(ClientLevel level, BlockPos base, int anchorY,
                                                boolean allowInterior, BlockPos avoidTargetPos) {
        for (int y = base.getY(); y < anchorY; y++) {
            BlockPos p = new BlockPos(base.getX(), y, base.getZ());
            if (avoidTargetPos != null && p.equals(avoidTargetPos)) return false;
            if (isUnsafeMachineScaffoldCell(level, p)) return false;
            if (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(p) || BlueprintManager.isInsideBlueprintBounds(p))) {
                return false;
            }
            if (!isScaffoldFluidAllowed(level, p)) return false;
            BlockState st = level.getBlockState(p);
            if (!st.canBeReplaced() && !st.is(Blocks.SCAFFOLDING)) return false;
        }
        return true;
    }

    private static boolean isColumnClearForTower(ClientLevel level, BlockPos base, int desiredStandY,
                                                 boolean allowInterior, BlockPos avoidTargetPos) {
        for (int y = base.getY(); y <= desiredStandY + 1; y++) {
            BlockPos p = new BlockPos(base.getX(), y, base.getZ());
            if (avoidTargetPos != null && p.equals(avoidTargetPos)) return false;

            BlockState st = level.getBlockState(p);
            if (y < desiredStandY) {
                if (isUnsafeMachineScaffoldCell(level, p)) return false;
                if (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(p) || BlueprintManager.isInsideBlueprintBounds(p))) {
                    return false;
                }
                if (!isScaffoldFluidAllowed(level, p)) return false;
                if (!st.canBeReplaced() && !st.is(Blocks.SCAFFOLDING)) return false;
            } else {
                if (BlueprintManager.isPlannedUnfilledFluidOrHazard(level, p)) return false;
                if (st.is(Blocks.SCAFFOLDING) || !HumanNavigator.isPassableBlock(level, p)) return false;
            }
        }
        return true;
    }

    private static boolean isSpotWalkableBudgeted(ClientLevel level, BlockPos startFeet, BlockPos goal,
                                                  Set<BlockPos> playerReachable, boolean reachableComplete,
                                                  int[] aStarBudget, Set<BlockPos> failedWalk) {
        if (goal.equals(startFeet)) return true;
        if (failedWalk.contains(goal)) return false;
        if (playerReachable != null) {
            if (playerReachable.contains(goal)) return true;
            if (reachableComplete) {
                failedWalk.add(goal);
                return false;
            }
        }
        if (startFeet.distSqr(goal) > HumanNavigator.MAX_ASTAR_RANGE * HumanNavigator.MAX_ASTAR_RANGE) {
            return HumanNavigator.canAttemptLongRangeWalk(level, startFeet, goal);
        }
        if (aStarBudget[0] <= 0) return false;
        aStarBudget[0]--;
        if (HumanNavigator.computeAStarPath(level, startFeet, goal) != null) return true;
        failedWalk.add(goal);
        failedWalk.addAll(HumanNavigator.floodReverseReachable(level, goal, 90));
        return false;
    }

    private static boolean canSeeBaseSideForStack(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                  BlockPos base, boolean baseExists) {
        Direction primary = sideFacingPlayer(base, eye);
        Direction[] faces = {primary, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        double[] heights = {0.42, 0.28, 0.58, 0.16, 0.74};

        for (Direction f : faces) {
            Vec3 faceCenter = new Vec3(base.getX() + 0.5 + f.getStepX() * 0.5, base.getY() + 0.45, base.getZ() + 0.5 + f.getStepZ() * 0.5);
            Vec3 toEye = eye.subtract(faceCenter);
            if (toEye.x * f.getStepX() + toEye.z * f.getStepZ() <= 0.12) continue;

            for (double h : heights) {
                Vec3 pt = new Vec3(base.getX() + 0.5 + f.getStepX() * 0.5, base.getY() + h, base.getZ() + 0.5 + f.getStepZ() * 0.5);
                double maxStackReach = ReachCheck.getPlaceReach(4.15);
                if (eye.distanceToSqr(pt) > maxStackReach * maxStackReach) continue;

                // Vanilla ScaffoldingBlock.getShape() is hollow when the player isn't holding Scaffolding,
                // but becomes a full 1x1x1 cube once tickStackUp equips Scaffolding! Clip just short of
                // the face so existing towers aren't falsely rejected during planning while holding other blocks.
                Vec3 rayDir = pt.subtract(eye).normalize();
                Vec3 stopBefore = pt.subtract(rayDir.scale(0.02));
                BlockHitResult clip = level.clip(new ClipContext(eye, stopBefore, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() == HitResult.Type.MISS || clip.getBlockPos().equals(base)) {
                    if (!hitsOtherScaffoldingCube(level, eye, stopBefore, base)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hitsOtherScaffoldingCube(ClientLevel level, Vec3 from, Vec3 to, BlockPos ignoreBase) {
        int minX = Mth.floor(Math.min(from.x, to.x));
        int maxX = Mth.floor(Math.max(from.x, to.x));
        int minY = Mth.floor(Math.min(from.y, to.y));
        int maxY = Mth.floor(Math.max(from.y, to.y));
        int minZ = Mth.floor(Math.min(from.z, to.z));
        int maxZ = Mth.floor(Math.max(from.z, to.z));
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (p.equals(ignoreBase)) continue;
                    if (level.getBlockState(p).is(Blocks.SCAFFOLDING)) {
                        AABB box = new AABB(p);
                        if (box.contains(from) || box.clip(from, to).isPresent()) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static BlockPos findSupportBesideSpot(ClientLevel level, LocalPlayer player, BlockPos base,
                                                  boolean allowInterior, boolean needsStack,
                                                  Set<BlockPos> playerReachable, boolean reachableComplete) {
        boolean baseExists = level.getBlockState(base).is(Blocks.SCAFFOLDING);
        BlockState floorState = level.getBlockState(base.below());
        double placeEyeH = (!baseExists && RedstonePlacementRules.isInteractiveBlock(floorState))
                ? (EYE_HEIGHT - 0.35) : EYE_HEIGHT;
        double topY = floorState.getShape(level, base.below()).isEmpty()
                ? 1.0 : Math.min(1.0, floorState.getShape(level, base.below()).max(Direction.Axis.Y));
        Vec3 floorTop = new Vec3(base.getX() + 0.5, base.below().getY() + topY, base.getZ() + 0.5);
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);

        boolean baseInWater = HumanNavigator.isWaterFluid(level, base);
        int[][] offsets = baseInWater
                ? new int[][]{
                        {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1},
                        {1, -1, 0}, {-1, -1, 0}, {0, -1, 1}, {0, -1, -1},
                        {1, 1, 0}, {-1, 1, 0}, {0, 1, 1}, {0, 1, -1},
                        {1, 2, 0}, {-1, 2, 0}, {0, 2, 1}, {0, 2, -1},
                        {1, 0, 1}, {1, 0, -1}, {-1, 0, 1}, {-1, 0, -1},
                        {2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2}
                }
                : new int[][]{
                        {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1},
                        {1, -1, 0}, {-1, -1, 0}, {0, -1, 1}, {0, -1, -1},
                        {1, 1, 0}, {-1, 1, 0}, {0, 1, 1}, {0, 1, -1},
                        {1, 0, 1}, {1, 0, -1}, {-1, 0, 1}, {-1, 0, -1},
                        {2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2}
                };

        BlockPos reachableShallowFallback = null;
        BlockPos reachableSwimFallback = null;
        BlockPos unverifiedDryFallback = null;
        BlockPos unverifiedShallowFallback = null;
        BlockPos unverifiedSwimFallback = null;
        for (int[] off : offsets) {
            BlockPos adj = base.offset(off[0], off[1], off[2]);
            boolean dry = HumanNavigator.isWalkableSpot(level, adj);
            boolean shallowWet = !dry && HumanNavigator.isShallowSurfaceWaterSpot(level, adj);
            boolean surfaceSwim = !dry && !shallowWet && HumanNavigator.isSurfaceSwimSpot(level, adj);
            if (!dry && !shallowWet && !surfaceSwim) continue;
            if (level.getBlockState(adj.below()).is(Blocks.SCAFFOLDING)
                    || level.getBlockState(adj).is(Blocks.SCAFFOLDING)
                    || level.getBlockState(adj.above()).is(Blocks.SCAFFOLDING)) continue;
            if (BlueprintManager.isPlannedUnfilledFluidOrHazard(level, adj)) continue;
            if (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(adj) || BlueprintManager.isInsideBlueprintBounds(adj))) continue;
            if (playerReachable != null && reachableComplete && !adj.equals(startFeet) && !playerReachable.contains(adj)) {
                continue;
            }

            double swimEyeBoost = surfaceSwim ? 0.25 : 0.0;
            if (!baseExists) {
                Vec3 placeEye = new Vec3(adj.getX() + 0.5, adj.getY() + swimEyeBoost + placeEyeH, adj.getZ() + 0.5);
                if (placeEye.y <= floorTop.y + 0.05 || placeEye.distanceToSqr(floorTop) > 4.1 * 4.1) continue;
                BlockHitResult clip = level.clip(new ClipContext(
                        placeEye, floorTop.add(floorTop.subtract(placeEye).normalize().scale(0.15)),
                        ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() != HitResult.Type.BLOCK
                        || !clip.getBlockPos().equals(base.below())
                        || clip.getDirection() != Direction.UP) continue;
            }

            if (needsStack || baseExists) {
                Vec3 stackEye = new Vec3(adj.getX() + 0.5, adj.getY() + swimEyeBoost + EYE_HEIGHT, adj.getZ() + 0.5);
                if (!canSeeBaseSideForStack(level, player, stackEye, base, baseExists)) continue;
            }

            boolean inReach = adj.equals(startFeet) || (playerReachable != null && playerReachable.contains(adj));
            if (inReach) {
                if (dry) return adj;
                if (shallowWet && reachableShallowFallback == null) reachableShallowFallback = adj;
                else if (surfaceSwim && reachableSwimFallback == null) reachableSwimFallback = adj;
            } else if (dry) {
                if (unverifiedDryFallback == null) unverifiedDryFallback = adj;
            } else if (shallowWet) {
                if (unverifiedShallowFallback == null) unverifiedShallowFallback = adj;
            } else {
                if (unverifiedSwimFallback == null) unverifiedSwimFallback = adj;
            }
        }
        if (reachableShallowFallback != null) return reachableShallowFallback;
        if (reachableSwimFallback != null) return reachableSwimFallback;
        if (unverifiedDryFallback != null) return unverifiedDryFallback;
        return unverifiedShallowFallback != null ? unverifiedShallowFallback : unverifiedSwimFallback;
    }

    private static BlockPos findAdjacentSpotCandidate(ClientLevel level, LocalPlayer player, BlockPos base, boolean allowInterior,
                                                      Set<BlockPos> playerReachable, boolean reachableComplete) {
        return findAdjacentSpotCandidate(level, player, base, allowInterior, playerReachable, reachableComplete, true);
    }

    private static BlockPos findAdjacentSpotCandidate(ClientLevel level, LocalPlayer player, BlockPos base, boolean allowInterior,
                                                      Set<BlockPos> playerReachable, boolean reachableComplete, boolean needsStack) {
        boolean baseExists = level.getBlockState(base).is(Blocks.SCAFFOLDING);
        BlockState floorState = level.getBlockState(base.below());
        double eyeH = (!baseExists && RedstonePlacementRules.isInteractiveBlock(floorState)) ? (EYE_HEIGHT - 0.35) : EYE_HEIGHT;
        double topY = floorState.getShape(level, base.below()).isEmpty()
                ? 1.0 : Math.min(1.0, floorState.getShape(level, base.below()).max(Direction.Axis.Y));
        Vec3 floorTop = new Vec3(base.getX() + 0.5, base.below().getY() + topY, base.getZ() + 0.5);
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);

        BlockPos reachableShallowFallback = null;
        BlockPos reachableSwimFallback = null;
        BlockPos unverifiedDryFallback = null;
        BlockPos unverifiedShallowFallback = null;
        BlockPos unverifiedSwimFallback = null;
        int[] dyOrder = HumanNavigator.isWaterFluid(level, base)
                ? new int[]{0, 1, -1, 2}
                : new int[]{0, 1, -1};
        for (int dy : dyOrder) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos adj = base.offset(d.getStepX(), dy, d.getStepZ());
                boolean dry = HumanNavigator.isWalkableSpot(level, adj);
                boolean shallowWet = !dry && HumanNavigator.isShallowSurfaceWaterSpot(level, adj);
                boolean surfaceSwim = !dry && !shallowWet && HumanNavigator.isSurfaceSwimSpot(level, adj);
                if (!dry && !shallowWet && !surfaceSwim) continue;
                if (level.getBlockState(adj).is(Blocks.SCAFFOLDING)
                        || level.getBlockState(adj.above()).is(Blocks.SCAFFOLDING)
                        || level.getBlockState(adj.below()).is(Blocks.SCAFFOLDING)) continue;
                if (dy == -1 && !HumanNavigator.isTraversableBlock(level, adj.above(2))) continue;
                if (BlueprintManager.isPlannedUnfilledFluidOrHazard(level, adj)) continue;
                if (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(adj) || BlueprintManager.isInsideBlueprintBounds(adj))) continue;
                if (playerReachable != null && reachableComplete && !adj.equals(startFeet) && !playerReachable.contains(adj)) {
                    continue;
                }

                double swimEyeBoost = surfaceSwim ? 0.25 : 0.0;
                Vec3 eye = new Vec3(adj.getX() + 0.5, adj.getY() + swimEyeBoost + eyeH, adj.getZ() + 0.5);
                if (baseExists) {
                    if (needsStack) {
                        Vec3 stackEye = new Vec3(adj.getX() + 0.5, adj.getY() + swimEyeBoost + EYE_HEIGHT, adj.getZ() + 0.5);
                        if (!canSeeBaseSideForStack(level, player, stackEye, base, true)) continue;
                    }
                } else {
                    if (eye.y <= floorTop.y + 0.05 || eye.distanceToSqr(floorTop) > 4.1 * 4.1) continue;
                    BlockHitResult clip = level.clip(new ClipContext(eye, floorTop.add(floorTop.subtract(eye).normalize().scale(0.15)),
                            ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                    if (clip.getType() != HitResult.Type.BLOCK
                            || !clip.getBlockPos().equals(base.below())
                            || clip.getDirection() != Direction.UP) continue;
                    if (needsStack) {
                        Vec3 stackEye = new Vec3(adj.getX() + 0.5, adj.getY() + swimEyeBoost + EYE_HEIGHT, adj.getZ() + 0.5);
                        if (!canSeeBaseSideForStack(level, player, stackEye, base, false)) continue;
                    }
                }

                boolean inReach = adj.equals(startFeet) || (playerReachable != null && playerReachable.contains(adj));
                if (inReach) {
                    if (dry) return adj;
                    if (shallowWet && reachableShallowFallback == null) reachableShallowFallback = adj;
                    else if (surfaceSwim && reachableSwimFallback == null) reachableSwimFallback = adj;
                } else if (dry) {
                    if (unverifiedDryFallback == null) unverifiedDryFallback = adj;
                } else if (shallowWet) {
                    if (unverifiedShallowFallback == null) unverifiedShallowFallback = adj;
                } else {
                    if (unverifiedSwimFallback == null) unverifiedSwimFallback = adj;
                }
            }
        }
        if (reachableShallowFallback != null) return reachableShallowFallback;
        if (reachableSwimFallback != null) return reachableSwimFallback;
        if (unverifiedDryFallback != null) return unverifiedDryFallback;
        return unverifiedShallowFallback != null ? unverifiedShallowFallback : unverifiedSwimFallback;
    }

    private static int getCurrentTowerTopY(ClientLevel level, BlockPos base) {
        int y = base.getY();
        while (y < base.getY() + MAX_TOWER_HEIGHT + 2
                && level.getBlockState(new BlockPos(base.getX(), y, base.getZ())).is(Blocks.SCAFFOLDING)) {
            y++;
        }
        return y;
    }

    private static Direction sideFacingPlayer(BlockPos blockPos, Vec3 eye) {
        double dx = eye.x - (blockPos.getX() + 0.5);
        double dz = eye.z - (blockPos.getZ() + 0.5);
        if (Math.abs(dx) > Math.abs(dz)) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private static BlockHitResult getMatchingHit(Minecraft mc, BlockPos pos, Direction requiredFace) {
        return getMatchingHit(mc, pos, requiredFace, false);
    }

    private static BlockHitResult getMatchingHit(Minecraft mc, BlockPos pos, Direction requiredFace, boolean isBreak) {
        HitResult hr = mc.hitResult;
        if (hr instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            if (bhr.getBlockPos().equals(pos) && (requiredFace == null || bhr.getDirection() == requiredFace)) {
                if (mc.player != null && mc.level != null
                        && !ReachCheck.isLiveHitWithinReach(mc.player, mc.level, bhr, isBreak)) {
                    return null;
                }
                return bhr;
            }
        }
        return null;
    }

    private static int findScaffoldingHotbarSlot(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.SCAFFOLDING)) return i;
        }
        return -1;
    }

    private static int countHotbarScaffolding(Inventory inv) {
        int total = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.SCAFFOLDING)) total += st.getCount();
        }
        return total;
    }

    // ==================== TEMPORARY SOLID SUPPORT BLOCKS (COBBLESTONE + PICKAXE) ====================

    public static boolean tryPlanTempSolidSupport(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                  List<HighTarget> supportedTargets, List<HighTarget> floatingTargets,
                                                  EyePlacementValidator validator,
                                                  Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (!SleekConfig.get().useTempSolidBlocks || phase != Phase.IDLE) return false;
        if (mc == null || player == null || level == null) return false;
        if ((supportedTargets == null || supportedTargets.isEmpty()) && (floatingTargets == null || floatingTargets.isEmpty())) {
            return false;
        }

        Item tempItem = SurvivalSupplyManager.findUsableTempSolidItem(player, level, true);
        if (tempItem == null) return false;

        Inventory inv = player.getInventory();
        int hotbarSlot = SurvivalSupplyManager.findHotbarItem(inv, tempItem);
        if (hotbarSlot < 0) {
            if (SurvivalSupplyManager.tryStartBagSwap(mc, tempItem)) {
                return true;
            }
            return false;
        }
        int availTemp = Math.max(0, inv.getItem(hotbarSlot).getCount());
        if (availTemp <= 0) return false;

        long deadline = System.nanoTime() + PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        int[] aStarBudget = {6};
        Set<BlockPos> failedWalk = new HashSet<>();
        List<HighTarget> combined = new ArrayList<>();
        if (supportedTargets != null) combined.addAll(supportedTargets);
        if (floatingTargets != null) combined.addAll(floatingTargets);

        // Part 1: Temporary solid anchor (1–3 block ceiling/side arches + decoupled build & place vantages)
        int availScaff = SleekConfig.get().useBambooScaffolding ? countHotbarScaffolding(inv) : 0;
        BlockState solidMock = Block.byItem(tempItem).defaultBlockState();
        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            for (int i = 0, lim = Math.min(24, combined.size()); i < lim; i++) {
                if (System.nanoTime() > deadline) return false;
                HighTarget target = combined.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadTempTarget(tPos)) continue;
                BlockState expected = target.expectedState();
                if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)) continue;

                List<Direction> dirs = buildPreferredTempAnchorDirs(expected);
                for (Direction d : dirs) {
                    if (System.nanoTime() > deadline) return false;
                    BlockPos anchorPos = tPos.relative(d);
                    List<List<BlockPos>> chains = findTempAnchorChains(
                            level, player, anchorPos, tPos, allowInterior, Math.min(3, availTemp));
                    if (chains.isEmpty()) continue;

                    Direction clickedFace = d.getOpposite();
                    for (List<BlockPos> chain : chains) {
                        if (System.nanoTime() > deadline) return false;
                        if (chain.size() == 1) {
                            BlockPos sameSpot = findStandSpotForTempAnchor(
                                    level, player, anchorPos, tPos, clickedFace, expected, solidMock,
                                    allowInterior, playerReachable, reachableComplete, aStarBudget, failedWalk, deadline);
                            if (sameSpot != null) {
                                commitTempQueueBuild(level, player, sameSpot, chain, tempItem, tPos, true, false);
                                return true;
                            }
                        }
                        if (!hasAnyPlaceVantageForAnchor(level, player, anchorPos, tPos, clickedFace, expected, solidMock,
                                chain, allowInterior, availScaff, playerReachable, reachableComplete, aStarBudget, failedWalk, deadline)) {
                            continue;
                        }
                        BlockPos buildSpot = findTempBuildStandSpot(level, player, chain.getFirst(),
                                allowInterior, playerReachable, reachableComplete, aStarBudget, failedWalk);
                        if (buildSpot != null) {
                            commitTempQueueBuild(level, player, buildSpot, chain, tempItem, tPos, false, false);
                            return true;
                        }
                    }
                }
            }
        }

        // Part 2: Short 1–2 block temp bridge/step (plus optional bridge -> anchor combo)
        if (availTemp >= 1) {
            for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
                boolean allowInterior = (interiorPass == 1);
                for (int i = 0, lim = Math.min(18, combined.size()); i < lim; i++) {
                    if (System.nanoTime() > deadline) return false;
                    HighTarget target = combined.get(i);
                    BlockPos tPos = target.worldPos();
                    if (isBadTempTarget(tPos)) continue;
                    BlockState expected = target.expectedState();

                    if (tryCommitShortTempBridgeForTarget(
                            level, player, tPos, expected, validator, tempItem, availTemp,
                            allowInterior, playerReachable, reachableComplete, aStarBudget, failedWalk, deadline)) {
                        return true;
                    }
                }
            }
        }

        // Part 3: Temp solid pillar (1–18 blocks high) — always runs as fallback even when carrying bamboo scaffolding!
        if (availTemp >= 1) {
            int maxPillar = Math.min(18, availTemp);
            int[] defaultPillarY = {0, -1, 1, -2, -3, -4, 2};
            int[] upwardPillarY = {-2, -3, -4, -1, 0, 1, 2};
            for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
                boolean allowInterior = (interiorPass == 1);
                for (int i = 0, lim = Math.min(20, combined.size()); i < lim; i++) {
                    if (System.nanoTime() > deadline) return false;
                    HighTarget target = combined.get(i);
                    BlockPos tPos = target.worldPos();
                    if (isBadTempTarget(tPos)) continue;
                    if (!RedstonePlacementRules.canSurviveWithoutSupport(target.expectedState())) continue;

                    int[] yOrder = (RedstonePlacementRules.requiresUpwardLook6Way(target.expectedState())
                            || RedstonePlacementRules.isCeilingDependent(target.expectedState()))
                            ? upwardPillarY : defaultPillarY;
                    for (int yOff : yOrder) {
                        int desiredY = tPos.getY() + yOff;
                        for (int dx = -3; dx <= 3; dx++) {
                            for (int dz = -3; dz <= 3; dz++) {
                                if (System.nanoTime() > deadline) return false;
                                int hSq = dx * dx + dz * dz;
                                if ((hSq < 1 && yOff > -2) || hSq > 13) continue;
                                int cx = tPos.getX() + dx;
                                int cz = tPos.getZ() + dz;
                                BlockPos base = findValidTempPillarBase(level, cx, desiredY, cz);
                                if (base == null) continue;
                                int heightNeeded = desiredY - base.getY();
                                if (heightNeeded < 1 || heightNeeded > maxPillar) continue;
                                if (!isColumnClearForTempPillar(level, base, desiredY, allowInterior, tPos)) continue;

                                Vec3 topEye = new Vec3(cx + 0.5, desiredY + EYE_HEIGHT, cz + 0.5);
                                Vec3 hitPt = validator.findPlaceHitFrom(topEye, tPos, target.expectedState());
                                if (hitPt == null) continue;
                                AABB pillarBox = new AABB(cx - 0.02, base.getY(), cz - 0.02,
                                        cx + 1.02, desiredY + 0.02, cz + 1.02);
                                if (pillarBox.clip(topEye, hitPt).isPresent()) continue;

                                if (!isSpotWalkableBudgeted(level, startFeet, base, playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                                    continue;
                                }

                                List<BlockPos> pillarBlocks = new ArrayList<>(heightNeeded);
                                for (int py = base.getY(); py < desiredY; py++) {
                                    pillarBlocks.add(new BlockPos(cx, py, cz));
                                }
                                towerBase = base.immutable();
                                targetStandY = desiredY;
                                commitTempQueueBuild(level, player, base, pillarBlocks, tempItem, tPos, false, true);
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    public static boolean tryPlanScaffoldThenTempAnchor(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                        List<HighTarget> supportedTargets, List<HighTarget> floatingTargets,
                                                        Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE || mc == null || player == null || level == null) return false;
        if (!SleekConfig.get().useBambooScaffolding || !SleekConfig.get().useTempSolidBlocks) return false;

        Item tempItem = SurvivalSupplyManager.findUsableTempSolidItem(player, level, true);
        if (tempItem == null) {
            setScaffoldTempDiag("noTempItem");
            return false;
        }

        Inventory inv = player.getInventory();
        int availScaff = countHotbarScaffolding(inv);
        if (availScaff <= 0 && placedTowerBases.isEmpty()) {
            setScaffoldTempDiag("noScaff");
            return false;
        }

        int hotbarTempSlot = SurvivalSupplyManager.findHotbarItem(inv, tempItem);
        if (hotbarTempSlot < 0) {
            return SurvivalSupplyManager.tryStartBagSwap(mc, tempItem);
        }
        int availTemp = Math.max(0, inv.getItem(hotbarTempSlot).getCount());
        if (availTemp <= 0) return false;

        List<HighTarget> combined = new ArrayList<>();
        if (supportedTargets != null) combined.addAll(supportedTargets);
        if (floatingTargets != null) combined.addAll(floatingTargets);
        if (combined.isEmpty()) return false;

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        BlockState solidMock = Block.byItem(tempItem).defaultBlockState();
        int dStep2 = 0, dChains = 0, dHits = 0, dBeside = 0, dTimeouts = 0;
        int[] s2Diag = new int[5];

        record ScaffTempPlan(BlockPos base, BlockPos beside, int buildY, BlockPos targetPos,
                             List<BlockPos> commitChain, int extraNeeded, double score) {}
        ScaffTempPlan directBest = null;
        List<ScaffTempPlan> unverifiedPlans = new ArrayList<>();
        Set<BlockPos> seenUnverifiedBeside = new HashSet<>();
        Map<Long, BlockPos> solidBaseMemo = new HashMap<>();

        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            if (allowInterior && directBest != null) break;
            long passDeadline = System.nanoTime() + (allowInterior ? 10_000_000L : 5_500_000L);

            passLoop:
            for (int i = 0, lim = Math.min(18, combined.size()); i < lim; i++) {
                if (System.nanoTime() > passDeadline) { dTimeouts++; break passLoop; }
                HighTarget target = combined.get(i);
                BlockPos tPos = target.worldPos();
                if (isBadTempTarget(tPos) || isBadAnchor(tPos)) continue;
                BlockState expected = target.expectedState();
                if (!RedstonePlacementRules.canSurviveWithoutSupport(expected)) continue;

                List<Direction> anchorDirs = buildPreferredTempAnchorDirs(expected);
                for (Direction ad : anchorDirs) {
                    if (System.nanoTime() > passDeadline) { dTimeouts++; break passLoop; }
                    BlockPos anchorPos = tPos.relative(ad);
                    List<List<BlockPos>> chains = findTempAnchorChains(
                            level, player, anchorPos, tPos, true, Math.min(3, availTemp));
                    if (chains.isEmpty()) continue;
                    dChains += chains.size();

                    Direction clickedFaceFromAnchor = ad.getOpposite();
                    List<BlockPos> step2Cols = findStep2TowerColumnsForAnchor(
                            level, player, tPos, anchorPos, clickedFaceFromAnchor, expected, solidMock,
                            availScaff, allowInterior, passDeadline, s2Diag);
                    if (step2Cols.isEmpty()) continue;
                    dStep2 += step2Cols.size();

                    for (List<BlockPos> chain : chains) {
                        BlockPos firstBlock = chain.getFirst();
                        for (int bOff : new int[]{-1, 0, -2, 1, -3, 2}) {
                            int buildY = firstBlock.getY() + bOff;
                            for (int dx = -4; dx <= 4; dx++) {
                                for (int dz = -4; dz <= 4; dz++) {
                                    if (System.nanoTime() > passDeadline) { dTimeouts++; break passLoop; }
                                    int hSq = dx * dx + dz * dz;
                                    if (hSq < 1 || hSq > 17) continue;
                                    int bx = firstBlock.getX() + dx;
                                    int bz = firstBlock.getZ() + dz;

                                    Vec3 bEye = new Vec3(bx + 0.5, buildY + EYE_HEIGHT, bz + 0.5);
                                    if (bEye.distanceToSqr(firstBlock.getX() + 0.5, firstBlock.getY() + 0.5, firstBlock.getZ() + 0.5) > 5.0 * 5.0) {
                                        continue;
                                    }

                                    boolean hasCompatibleStep2 = false;
                                    for (int s2 = 0; s2 < step2Cols.size(); s2++) {
                                        BlockPos sc = step2Cols.get(s2);
                                        if (sc.getX() != bx || sc.getZ() != bz || buildY == sc.getY()) {
                                            hasCompatibleStep2 = true;
                                            break;
                                        }
                                    }
                                    if (!hasCompatibleStep2) continue;

                                    long baseKey = BlockPos.asLong(bx, buildY, bz);
                                    BlockPos bGroundBase;
                                    if (solidBaseMemo.containsKey(baseKey)) {
                                        bGroundBase = solidBaseMemo.get(baseKey);
                                    } else {
                                        bGroundBase = findSolidColumnBase(level, bx, buildY, bz);
                                        solidBaseMemo.put(baseKey, bGroundBase);
                                    }
                                    if (bGroundBase == null) continue;
                                    int heightNeeded = buildY - bGroundBase.getY();
                                    if (heightNeeded < 1 || heightNeeded > MAX_TOWER_HEIGHT) continue;
                                    int existingH = Math.max(0, getCurrentTowerTopY(level, bGroundBase) - bGroundBase.getY());
                                    int extraNeeded = Math.max(0, heightNeeded - existingH);
                                    if (extraNeeded > availScaff) continue;
                                    if (isBadTower(new TowerKey(bx, bGroundBase.getY(), buildY, bz))) continue;
                                    if (!isColumnClearForTowerAllowingBlueprintAir(level, bGroundBase, buildY, allowInterior, tPos)) continue;

                                    boolean overlapsChain = false;
                                    for (BlockPos cp : chain) {
                                        if (cp.getX() == bx && cp.getZ() == bz && cp.getY() >= bGroundBase.getY() && cp.getY() <= buildY + 1) {
                                            overlapsChain = true;
                                            break;
                                        }
                                    }
                                    if (overlapsChain) continue;

                                    BlockHitResult firstHit = findTempPlaceClickHit(level, player, firstBlock, bEye);
                                    if (firstHit == null) continue;
                                    AABB bColBox = new AABB(bx - 0.02, bGroundBase.getY(), bz - 0.02,
                                            bx + 1.02, buildY + 0.02, bz + 1.02);
                                    if (bColBox.clip(bEye, firstHit.getLocation()).isPresent()) continue;

                                    int commitLen = 1;
                                    while (commitLen < chain.size()
                                            && canClickVirtualTempFace(level, player, bEye, chain.get(commitLen - 1), chain.get(commitLen), bColBox)) {
                                        commitLen++;
                                    }
                                    List<BlockPos> commitChain = List.copyOf(chain.subList(0, commitLen));
                                    dHits++;

                                    BlockPos beside = findAdjacentSpotCandidate(level, player, bGroundBase, allowInterior,
                                            playerReachable, reachableComplete, extraNeeded > 0);
                                    if (beside == null && reachableComplete) {
                                        beside = findAdjacentSpotCandidate(level, player, bGroundBase, allowInterior,
                                                null, false, extraNeeded > 0);
                                    }
                                    if (beside == null) continue;
                                    dBeside++;

                                    double pDist = Math.sqrt(player.position().distanceToSqr(
                                            beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                                    double score = extraNeeded * 1.2 + pDist * 0.45
                                            + (commitChain.size() == chain.size() ? -14.0 : 0.0)
                                            + Math.abs(beside.getY() - startFeet.getY()) * 6.0
                                            + (allowInterior ? 8.0 : 0.0)
                                            + (existingH > 0 ? -10.0 : 0.0);

                                    boolean directlyReachable = beside.equals(startFeet)
                                            || (playerReachable != null && playerReachable.contains(beside));
                                    if (directlyReachable) {
                                        if (directBest == null || score < directBest.score()) {
                                            directBest = new ScaffTempPlan(bGroundBase.immutable(), beside.immutable(),
                                                    buildY, tPos.immutable(), commitChain, extraNeeded, score);
                                        }
                                    } else if (unverifiedPlans.size() < 48 && seenUnverifiedBeside.add(beside)) {
                                        unverifiedPlans.add(new ScaffTempPlan(bGroundBase.immutable(), beside.immutable(),
                                                buildY, tPos.immutable(), commitChain, extraNeeded, score));
                                    }
                                }
                            }
                        }
                        if (directBest != null) break passLoop;
                    }
                }
            }
        }

        ScaffTempPlan chosen = directBest;
        BlockPos topUnverifiedBeside = null;
        if (chosen == null && !unverifiedPlans.isEmpty()) {
            unverifiedPlans.sort(Comparator.comparingDouble(ScaffTempPlan::score));
            topUnverifiedBeside = unverifiedPlans.getFirst().beside();
            int[] aStarBudget = {8};
            Set<BlockPos> failedWalk = new HashSet<>();
            long verifyDeadline = System.nanoTime() + 8_000_000L;
            for (ScaffTempPlan cand : unverifiedPlans) {
                if (System.nanoTime() <= verifyDeadline && aStarBudget[0] > 0 && !failedWalk.contains(cand.beside())) {
                    if (isSpotWalkableBudgeted(level, startFeet, cand.beside(),
                            playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                        chosen = cand;
                        break;
                    }
                }
                recordElevatedTowerGoal(cand.beside(), cand.extraNeeded(), cand.targetPos());
            }
        }

        if (chosen != null) {
            if (!chosen.beside().equals(startFeet) && !HumanNavigator.navigateTo(level, player, chosen.beside())) {
                badTowerUntilTick.put(new TowerKey(chosen.base().getX(), chosen.base().getY(), chosen.buildY(), chosen.base().getZ()), localTick + 240);
            } else {
                towerBase = chosen.base();
                besideBase = chosen.beside();
                targetStandY = chosen.buildY();
                supportOnlyMode = false;
                releaseAfterStack = false;
                anchorTargetPos = chosen.targetPos();
                bridgeDir = null;
                bridgeTargetPos = null;
                bridgeStandPos = null;
                escapeExitSpot = null;
                selfTileEscape = false;
                selfTileSneakCommitted = false;
                breakAfterDescend = false;
                workDoneOnCurrentTower = 1;
                pendingTowerTempQueue.clear();
                pendingTowerTempQueue.addAll(chosen.commitChain());
                pendingTowerTempItem = tempItem;
                pendingTowerTempTarget = chosen.targetPos();
                phase = Phase.WALK_TO_BASE;
                phaseTicks = 0;
                aimStarted = false;
                settleTicks = 0;
                baseSneakTicks = 0;
                stackNoHitTicks = 0;
                lastStackTopY = Integer.MIN_VALUE;
                stackStallTicks = 0;
                breakRetryCount = 0;
                SleekClient.debugLog("[Sleek] Planned Scaffold+TempAnchor at tower {} (buildY={}) -> chain={} -> target {}",
                        chosen.base().toShortString(), chosen.buildY(), chosen.commitChain(), chosen.targetPos().toShortString());
                return true;
            }
        }

        setScaffoldTempDiag("item=" + tempItem + ",avail=" + availTemp
                + ",s2=" + dStep2 + "(nb=" + s2Diag[0] + ",hf=" + s2Diag[1]
                + ",cc=" + s2Diag[2] + ",nc=" + s2Diag[3] + ",cb=" + s2Diag[4]
                + "),ch=" + dChains + ",bh=" + dHits
                + ",bs=" + dBeside + ",unv=" + unverifiedPlans.size()
                + ",top=" + (topUnverifiedBeside != null ? topUnverifiedBeside.toShortString() : "none")
                + ",eg=" + lastElevatedTowerGoals.size() + ",to=" + dTimeouts);
        return false;
    }

    private static void setScaffoldTempDiag(String msg) {
        int idx = lastPlannerDiag.indexOf("|scaffTemp(");
        String base = idx >= 0 ? lastPlannerDiag.substring(0, idx) : lastPlannerDiag;
        lastPlannerDiag = base + "|scaffTemp(" + msg + ")";
    }

    private static List<BlockPos> findStep2TowerColumnsForAnchor(ClientLevel level, LocalPlayer player, BlockPos tPos,
                                                                 BlockPos anchorPos, Direction clickedFaceFromAnchor,
                                                                 BlockState expected, BlockState solidMock,
                                                                 int availScaff, boolean allowInterior, long deadline,
                                                                 int[] diag) {
        List<BlockPos> cols = new ArrayList<>(6);
        boolean needsUpLook = RedstonePlacementRules.requiresUpwardLook6Way(expected);
        boolean needsDownLook = RedstonePlacementRules.requiresDownwardLook6Way(expected);
        int[] yOffs = needsDownLook ? new int[]{1, 2, 0, -1, -2, -3, -4} : new int[]{-2, -3, -4, -1, 0, 1, 2};
        for (int yOff : yOffs) {
            int pY = tPos.getY() + yOff;
            double approxEyeY = pY + EYE_HEIGHT;
            if (needsUpLook && approxEyeY > anchorPos.getY() + 0.95) continue;
            if (needsDownLook && approxEyeY < anchorPos.getY() + 0.05) continue;
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (System.nanoTime() > deadline) return cols;
                    int hSq = dx * dx + dz * dz;
                    if ((hSq < 1 && yOff > -2) || hSq > 13) continue;
                    int px = tPos.getX() + dx;
                    int pz = tPos.getZ() + dz;
                    if (px == anchorPos.getX() && pz == anchorPos.getZ() && pY >= anchorPos.getY() - 1) continue;
                    double ex = px + 0.5 - (anchorPos.getX() + 0.5);
                    double ey = approxEyeY - (anchorPos.getY() + 0.5);
                    double ez = pz + 0.5 - (anchorPos.getZ() + 0.5);
                    if (ex * ex + ey * ey + ez * ez > 5.15 * 5.15) continue;

                    BlockPos directSpot = new BlockPos(px, pY, pz);
                    boolean walkableHere = HumanNavigator.isWalkableSpot(level, directSpot);
                    BlockPos pBase = walkableHere ? directSpot : findSolidColumnBase(level, px, pY, pz);
                    if (pBase == null) { diag[0]++; continue; }

                    int heightNeeded = pY - pBase.getY();
                    if (heightNeeded < 0 || heightNeeded > MAX_TOWER_HEIGHT) { diag[1]++; continue; }
                    if (heightNeeded > 0) {
                        int existingH = Math.max(0, getCurrentTowerTopY(level, pBase) - pBase.getY());
                        if (Math.max(0, heightNeeded - existingH) > availScaff) { diag[1]++; continue; }
                        if (isBadTower(new TowerKey(px, pBase.getY(), pY, pz))) { diag[1]++; continue; }
                        if (!isColumnClearForTowerAllowingBlueprintAir(level, pBase, pY, allowInterior, tPos)) {
                            diag[2]++;
                            continue;
                        }
                    }

                    double standSurfY = walkableHere ? HumanNavigator.getSurfaceY(level, directSpot) : pY;
                    Vec3 pEye = new Vec3(px + 0.5, standSurfY + EYE_HEIGHT, pz + 0.5);
                    if (!canClickAnchorFaceFromEye(level, player, pEye, anchorPos, tPos,
                            clickedFaceFromAnchor, expected, solidMock)) {
                        diag[3]++;
                        continue;
                    }
                    if (heightNeeded > 0) {
                        Vec3 facePt = new Vec3(
                                anchorPos.getX() + 0.5 + clickedFaceFromAnchor.getStepX() * 0.5,
                                anchorPos.getY() + 0.5 + clickedFaceFromAnchor.getStepY() * 0.5,
                                anchorPos.getZ() + 0.5 + clickedFaceFromAnchor.getStepZ() * 0.5);
                        AABB pColBox = new AABB(px - 0.02, pBase.getY(), pz - 0.02,
                                px + 1.02, pY + 0.02, pz + 1.02);
                        if (pColBox.clip(pEye, facePt).isPresent()) { diag[4]++; continue; }
                    }
                    cols.add(new BlockPos(px, pY, pz));
                    if (cols.size() >= 6) return cols;
                }
            }
        }
        return cols;
    }

    private static boolean isColumnClearForTowerAllowingBlueprintAir(ClientLevel level, BlockPos base, int desiredStandY,
                                                                     boolean allowInterior, BlockPos avoidTargetPos) {
        for (int y = base.getY(); y <= desiredStandY + 1; y++) {
            BlockPos p = new BlockPos(base.getX(), y, base.getZ());
            if (avoidTargetPos != null && p.equals(avoidTargetPos)) return false;
            BlockState st = level.getBlockState(p);
            if (y < desiredStandY) {
                if (isUnsafeMachineScaffoldCell(level, p)) return false;
                if (!allowInterior && (BlueprintManager.isOccupiedByBlueprint(p) || BlueprintManager.isInsideBlueprintBounds(p))) {
                    return false;
                }
                if (!isScaffoldFluidAllowed(level, p)) return false;
                if (!st.canBeReplaced() && !st.is(Blocks.SCAFFOLDING)) return false;
            } else {
                if (BlueprintManager.isPlannedUnfilledFluidOrHazard(level, p)) return false;
                if (st.is(Blocks.SCAFFOLDING) || !HumanNavigator.isPassableBlock(level, p)) return false;
            }
        }
        return true;
    }

    private static boolean canClickVirtualTempFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                   BlockPos virtualSupPos, BlockPos nextBlockPos, AABB colBox) {
        int dx = nextBlockPos.getX() - virtualSupPos.getX();
        int dy = nextBlockPos.getY() - virtualSupPos.getY();
        int dz = nextBlockPos.getZ() - virtualSupPos.getZ();
        Direction dToNext = null;
        for (Direction d : Direction.values()) {
            if (d.getStepX() == dx && d.getStepY() == dy && d.getStepZ() == dz) {
                dToNext = d;
                break;
            }
        }
        if (dToNext == null) return false;
        Vec3 pt = new Vec3(
                virtualSupPos.getX() + 0.5 + dToNext.getStepX() * 0.5,
                virtualSupPos.getY() + 0.5 + dToNext.getStepY() * 0.5,
                virtualSupPos.getZ() + 0.5 + dToNext.getStepZ() * 0.5);
        double maxPlaceReach = ReachCheck.getPlaceReach(4.25);
        if (eye.distanceToSqr(pt) > maxPlaceReach * maxPlaceReach) return false;
        Vec3 toEye = eye.subtract(pt);
        if (toEye.x * dToNext.getStepX() + toEye.y * dToNext.getStepY() + toEye.z * dToNext.getStepZ() <= 0.04) {
            return false;
        }
        if (colBox != null && colBox.clip(eye, pt).isPresent()) return false;
        BlockHitResult clip = level.clip(new ClipContext(eye, pt, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        return clip.getType() == HitResult.Type.MISS || clip.getBlockPos().equals(virtualSupPos);
    }

    public static boolean tryPlanClearBlockingTempSolid(Minecraft mc, BlockPos blockingPos,
                                                        Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE || mc == null || mc.player == null || mc.level == null || blockingPos == null) {
            return false;
        }
        BlockPos pos = blockingPos.immutable();
        if (!placedTempSolidBlocks.containsKey(pos)) return false;
        if (isProtectedTempBlock(pos)) return false;
        return startBreakSingleTempSolid(mc, mc.player, mc.level, pos, playerReachable, reachableComplete);
    }

    public static boolean tryReclaimBlockingOrUnusedTempSolid(Minecraft mc, BlockPos focusTarget) {
        if (phase != Phase.IDLE || mc == null || mc.player == null || mc.level == null) return false;
        if (!SleekConfig.get().cleanupTempSolidBlocks) return false;
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        purgeCompletedTempSolidBlocks(level);
        if (placedTempSolidBlocks.isEmpty()) return false;

        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
        List<BlockPos> candidates = new ArrayList<>(placedTempSolidBlocks.keySet());
        candidates.sort(Comparator.<BlockPos>comparingInt(BlockPos::getY).reversed()
                .thenComparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        boolean lowOnTemp = !player.hasInfiniteMaterials()
                && SurvivalSupplyManager.findUsableTempSolidItem(player, level, true) == null;
        boolean keepUntilDone = SleekConfig.get().keepScaffoldingUntilDone && !lowOnTemp;

        for (BlockPos pos : candidates) {
            if (isBadTempCleanup(pos)) continue;
            if (pos.equals(playerFeet.below())) continue;
            if (isProtectedTempBlock(pos)) continue;
            if (localTick - tempSolidPlacedAtTick.getOrDefault(pos, -1000L) < 160L) continue;
            if (focusTarget != null && pos.distManhattan(focusTarget) <= 1) continue;
            if (keepUntilDone && (focusTarget == null || pos.distManhattan(focusTarget) > 4)) continue;
            if (startBreakSingleTempSolid(mc, player, level, pos, null, false)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Immediately breaks temporary solid blocks whose owner blueprint target has already been placed!
     * Mines right from the current tower if in reach, or walks/towers up to clean them cleanly.
     */
    public static boolean tryCleanupFinishedTempBlocks(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                       Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (mc == null || player == null || level == null || !SleekConfig.get().cleanupTempSolidBlocks) return false;
        if (isOnTempPillar() || (phase != Phase.IDLE && phase != Phase.ON_TOWER)) return false;
        purgeCompletedTempSolidBlocks(level);
        if (placedTempSolidBlocks.isEmpty()) return false;

        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
        List<BlockPos> finished = new ArrayList<>();
        for (BlockPos pos : placedTempSolidBlocks.keySet()) {
            if (isBadTempCleanup(pos) || pos.equals(playerFeet.below())) continue;
            BlockPos owner = tempSolidOwnerTarget.get(pos);
            if (owner == null || !level.isLoaded(owner)) continue;
            BlockState ownerExp = BlueprintManager.getExpectedState(owner);
            if (ownerExp == null || BlueprintManager.isBlockSatisfied(level, owner, level.getBlockState(owner), ownerExp)) {
                protectedTempBlocks.remove(pos);
                if (pos.equals(protectedTempBlockPos)) {
                    protectedTempBlockPos = null;
                    protectedTempBlockUntilTick = -1000L;
                }
                finished.add(pos);
            }
        }
        if (finished.isEmpty()) return false;

        finished.sort(Comparator.<BlockPos>comparingInt(BlockPos::getY).reversed()
                .thenComparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        if (phase == Phase.ON_TOWER && towerBase != null) {
            Vec3 eye = player.getEyePosition();
            for (BlockPos pos : finished) {
                if (!level.isLoaded(pos)) continue;
                BlockState state = level.getBlockState(pos);
                if (state.canBeReplaced()) continue;
                double maxBreakReach = ReachCheck.getBreakReach(4.15);
                if (ReachCheck.closestFaceDist(eye, level, pos) > maxBreakReach) continue;
                if (!hasClearLineToBlockFromEye(level, player, eye, pos)) continue;
                if (!player.hasInfiniteMaterials()) {
                    Item bagTool = SurvivalSupplyManager.findBetterToolInBag(level, pos, player.getInventory(), state);
                    if (bagTool != null && SurvivalSupplyManager.tryStartBagSwap(mc, bagTool)) {
                        return true;
                    }
                }
                cleanupTempPos = pos.immutable();
                cleanupTempStandSpot = playerFeet.immutable();
                cleanupTempFace = null;
                cleanupTempMining = false;
                cleanupTempMineTicks = 0;
                cleanupTempExpectedDrop = placedTempSolidBlocks.getOrDefault(pos, state.getBlock().asItem());
                phase = Phase.CLEANUP_TEMP_MINE;
                phaseTicks = 0;
                aimStarted = false;
                settleTicks = 0;
                return true;
            }
            return false;
        }

        for (BlockPos pos : finished) {
            if (startBreakSingleTempSolid(mc, player, level, pos, playerReachable, reachableComplete)) {
                return true;
            }
        }
        return false;
    }

    public static boolean tryStartTempSolidCleanup(Minecraft mc) {
        return tryStartTempSolidCleanup(mc, null, false);
    }

    public static boolean tryStartTempSolidCleanup(Minecraft mc,
                                                   Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE || mc == null || mc.player == null || mc.level == null) return false;
        if (!SleekConfig.get().cleanupTempSolidBlocks) return false;
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        purgeCompletedTempSolidBlocks(level);
        if (placedTempSolidBlocks.isEmpty()) return false;

        BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
        List<BlockPos> candidates = new ArrayList<>(placedTempSolidBlocks.keySet());
        candidates.sort(Comparator.<BlockPos>comparingInt(BlockPos::getY).reversed()
                .thenComparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        for (BlockPos pos : candidates) {
            if (isBadTempCleanup(pos)) continue;
            if (pos.equals(playerFeet.below())) continue;
            if (startBreakSingleTempSolid(mc, player, level, pos, playerReachable, reachableComplete)) {
                return true;
            }
        }
        BlockPos underFeet = playerFeet.below();
        if (placedTempSolidBlocks.containsKey(underFeet) && !isBadTempCleanup(underFeet)) {
            return startBreakSingleTempSolid(mc, player, level, underFeet, playerReachable, reachableComplete);
        }
        return false;
    }

    public static boolean isBlockingPlacedTempSolid(BlockPos pos) {
        return pos != null && placedTempSolidBlocks.containsKey(pos);
    }

    private static void purgeCompletedTempSolidBlocks(ClientLevel level) {
        placedTempSolidBlocks.entrySet().removeIf(entry -> {
            BlockPos p = entry.getKey();
            if (!level.isLoaded(p)) return false;
            BlockState actual = level.getBlockState(p);
            if (actual.canBeReplaced()) {
                tempSolidOwnerTarget.remove(p);
                return true;
            }
            if (BlueprintManager.isOccupiedByBlueprint(p)) {
                BlockState exp = BlueprintManager.getExpectedState(p);
                if (exp != null && BlueprintManager.isBlockSatisfied(level, p, actual, exp)) {
                    tempSolidOwnerTarget.remove(p);
                    return true;
                }
            }
            return false;
        });
    }

    private static boolean canPlaceTempSolidAt(ClientLevel level, LocalPlayer player, BlockPos pos,
                                               boolean allowInterior, BlockPos avoidTarget) {
        if (pos == null || (avoidTarget != null && pos.equals(avoidTarget))) return false;
        if (!level.isLoaded(pos) || pos.getY() < level.getMinY() || pos.getY() >= level.getMaxY()) return false;
        if (!allowInterior && BlueprintManager.isOccupiedByBlueprint(pos)) return false;
        if (HumanNavigator.isUnsafeFluid(level, pos) || level.getBlockState(pos).is(Blocks.BUBBLE_COLUMN)) return false;
        if (!level.getBlockState(pos).canBeReplaced()) return false;
        return !player.getBoundingBox().intersects(new AABB(pos));
    }

    public static boolean isProtectedTempBlock(BlockPos pos) {
        if (pos == null) return false;
        if (pos.equals(protectedTempBlockPos) && localTick < protectedTempBlockUntilTick) return true;
        Long until = protectedTempBlocks.get(pos);
        return until != null && localTick < until;
    }

    private static List<Direction> buildPreferredTempAnchorDirs(BlockState expected) {
        List<Direction> dirs = new ArrayList<>(6);
        Direction reqSide = RedstonePlacementRules.getRequiredSideSupportDirection(expected);
        if (reqSide != null) dirs.add(reqSide);
        Block b = expected.getBlock();
        if (expected.hasProperty(BlockStateProperties.FACING)) {
            Direction facing = expected.getValue(BlockStateProperties.FACING);
            if (b instanceof ObserverBlock) {
                if (!dirs.contains(facing)) dirs.add(facing);
            } else {
                Direction behind = facing.getOpposite();
                if (!dirs.contains(behind)) dirs.add(behind);
            }
        }
        if (!dirs.contains(Direction.DOWN)) dirs.add(Direction.DOWN);
        for (Direction d : Direction.Plane.HORIZONTAL) if (!dirs.contains(d)) dirs.add(d);
        if (!dirs.contains(Direction.UP)) dirs.add(Direction.UP);
        return dirs;
    }

    private static boolean hasAnySolidNeighbor(ClientLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockState st = level.getBlockState(pos.relative(d));
            if (!st.canBeReplaced() && !st.is(Blocks.SCAFFOLDING)) return true;
        }
        return false;
    }

    private static BlockHitResult findTempPlaceClickHit(ClientLevel level, LocalPlayer player, BlockPos targetAirPos, Vec3 eye) {
        Direction[] dirs = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        double[][] faceOffsets = {{0.5, 0.5}, {0.26, 0.5}, {0.74, 0.5}, {0.5, 0.26}, {0.5, 0.74}};
        for (Direction d : dirs) {
            BlockPos sup = targetAirPos.relative(d);
            BlockState supState = level.getBlockState(sup);
            if (supState.canBeReplaced() || supState.is(Blocks.SCAFFOLDING)) continue;
            Direction clickFace = d.getOpposite();
            Vec3 checkEye = RedstonePlacementRules.isInteractiveBlock(supState) ? eye.subtract(0.0, 0.35, 0.0) : eye;
            for (double[] uv : faceOffsets) {
                double ox = clickFace == Direction.EAST ? 1.0 : (clickFace == Direction.WEST ? 0.0 : uv[0]);
                double oy = clickFace == Direction.UP ? 1.0 : (clickFace == Direction.DOWN ? 0.0 : uv[1]);
                double oz = clickFace == Direction.SOUTH ? 1.0 : (clickFace == Direction.NORTH ? 0.0 : (clickFace.getAxis() == Direction.Axis.Y ? uv[1] : uv[0]));
                Vec3 hitPt = new Vec3(sup.getX() + ox, sup.getY() + oy, sup.getZ() + oz);
                double maxPlaceReach = ReachCheck.getPlaceReach(4.25);
                if (checkEye.distanceToSqr(hitPt) > maxPlaceReach * maxPlaceReach) continue;
                Vec3 toEye = checkEye.subtract(hitPt);
                if (toEye.x * clickFace.getStepX() + toEye.y * clickFace.getStepY() + toEye.z * clickFace.getStepZ() <= 0.04) {
                    continue;
                }
                Vec3 end = hitPt.add(hitPt.subtract(checkEye).normalize().scale(0.14));
                BlockHitResult clip = level.clip(new ClipContext(checkEye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(sup) && clip.getDirection() == clickFace
                        && ReachCheck.isPointWithinFaceReach(checkEye, clip.getLocation(), sup, supState, level, clickFace, maxPlaceReach)) {
                    return clip;
                }
            }
        }
        return null;
    }

    private static boolean canClickAnchorFaceFromEye(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos anchorPos, BlockPos targetPos,
                                                     Direction clickedFaceFromAnchor, BlockState expectedTarget,
                                                     BlockState solidMock) {
        return canClickAnchorFaceFromEye(level, player, eye, anchorPos, targetPos,
                clickedFaceFromAnchor, expectedTarget, solidMock, null);
    }

    private static boolean canClickAnchorFaceFromEye(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos anchorPos, BlockPos targetPos,
                                                     Direction clickedFaceFromAnchor, BlockState expectedTarget,
                                                     BlockState solidMock, List<BlockPos> chainBlockers) {
        boolean tryCrouch = RedstonePlacementRules.uses6WayLook(expectedTarget)
                && !(expectedTarget.getBlock() instanceof net.minecraft.world.level.block.ChestBlock);
        boolean isVert = clickedFaceFromAnchor.getAxis() == Direction.Axis.Y;
        double[][] vertPts = {
                {0.5, 0.5}, {0.88, 0.5}, {0.12, 0.5}, {0.5, 0.88}, {0.5, 0.12},
                {0.24, 0.24}, {0.76, 0.76}, {0.24, 0.76}, {0.76, 0.24}
        };
        double[] horizYs = RedstonePlacementRules.wantsTopHalf(expectedTarget)
                ? new double[]{0.78, 0.90}
                : (RedstonePlacementRules.wantsBottomHalf(expectedTarget)
                ? new double[]{0.22, 0.12}
                : new double[]{0.5, 0.88, 0.18});
        double[] horizUs = {0.5, 0.22, 0.78};

        for (int ePass = 0; ePass < (tryCrouch ? 2 : 1); ePass++) {
            Vec3 testEye = (ePass == 1) ? eye.subtract(0.0, 0.35, 0.0) : eye;
            if (isVert) {
                double oy = clickedFaceFromAnchor == Direction.UP ? 1.0 : 0.0;
                for (double[] p : vertPts) {
                    Vec3 facePt = new Vec3(anchorPos.getX() + p[0], anchorPos.getY() + oy, anchorPos.getZ() + p[1]);
                    if (isAnchorPointValid(level, player, testEye, facePt, anchorPos, targetPos,
                            clickedFaceFromAnchor, expectedTarget, solidMock, chainBlockers)) {
                        return true;
                    }
                }
            } else {
                for (double yFrac : horizYs) {
                    for (double u : horizUs) {
                        double ox = clickedFaceFromAnchor == Direction.EAST ? 1.0 : (clickedFaceFromAnchor == Direction.WEST ? 0.0 : u);
                        double oz = clickedFaceFromAnchor == Direction.SOUTH ? 1.0 : (clickedFaceFromAnchor == Direction.NORTH ? 0.0 : u);
                        Vec3 facePt = new Vec3(anchorPos.getX() + ox, anchorPos.getY() + yFrac, anchorPos.getZ() + oz);
                        if (isAnchorPointValid(level, player, testEye, facePt, anchorPos, targetPos,
                                clickedFaceFromAnchor, expectedTarget, solidMock, chainBlockers)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean isAnchorPointValid(ClientLevel level, LocalPlayer player, Vec3 testEye, Vec3 facePt,
                                              BlockPos anchorPos, BlockPos targetPos, Direction clickedFaceFromAnchor,
                                              BlockState expectedTarget, BlockState solidMock, List<BlockPos> chainBlockers) {
        double maxPlaceReach = ReachCheck.getPlaceReach(4.25);
        if (testEye.distanceToSqr(facePt) > maxPlaceReach * maxPlaceReach) return false;
        Vec3 toEye = testEye.subtract(facePt);
        if (toEye.x * clickedFaceFromAnchor.getStepX() + toEye.y * clickedFaceFromAnchor.getStepY()
                + toEye.z * clickedFaceFromAnchor.getStepZ() <= 0.04) {
            return false;
        }
        if (!RedstonePlacementRules.matchesPlacementRule(level, targetPos, solidMock, expectedTarget,
                clickedFaceFromAnchor, testEye, facePt)) {
            return false;
        }
        if (chainBlockers != null && chainBlockers.size() > 1) {
            for (int ci = 0; ci < chainBlockers.size() - 1; ci++) {
                BlockPos cp = chainBlockers.get(ci);
                if (!cp.equals(anchorPos) && new AABB(cp).clip(testEye, facePt).isPresent()) {
                    return false;
                }
            }
        }
        BlockHitResult clip = level.clip(new ClipContext(testEye, facePt,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        return clip.getType() == HitResult.Type.MISS || clip.getBlockPos().equals(anchorPos);
    }

    private static List<List<BlockPos>> findTempAnchorChains(ClientLevel level, LocalPlayer player,
                                                             BlockPos anchorPos, BlockPos avoidTarget,
                                                             boolean allowInterior, int maxBlocks) {
        if (maxBlocks <= 0 || !canPlaceTempSolidAt(level, player, anchorPos, allowInterior, avoidTarget)
                || isUnsafeMachineScaffoldCell(level, anchorPos)) {
            return List.of();
        }
        if (hasAnySolidNeighbor(level, anchorPos)) {
            return List.of(List.of(anchorPos.immutable()));
        }
        List<List<BlockPos>> chains = new ArrayList<>();
        Direction[] stepOrder = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        if (maxBlocks >= 2) {
            for (Direction d : stepOrder) {
                BlockPos step1 = anchorPos.relative(d);
                if (step1.equals(avoidTarget) || isUnsafeMachineScaffoldCell(level, step1)
                        || !canPlaceTempSolidAt(level, player, step1, allowInterior, avoidTarget)) continue;
                if (hasAnySolidNeighbor(level, step1)) {
                    chains.add(List.of(step1.immutable(), anchorPos.immutable()));
                }
            }
            if (!chains.isEmpty()) return chains;
        }
        if (maxBlocks >= 3) {
            Direction[] archDownOrder = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos step2 = anchorPos.relative(d);
                if (step2.equals(avoidTarget) || isUnsafeMachineScaffoldCell(level, step2)
                        || !canPlaceTempSolidAt(level, player, step2, allowInterior, avoidTarget)) continue;
                for (Direction d2 : archDownOrder) {
                    BlockPos step1 = step2.relative(d2);
                    if (step1.equals(avoidTarget) || step1.equals(anchorPos) || isUnsafeMachineScaffoldCell(level, step1)
                            || !canPlaceTempSolidAt(level, player, step1, allowInterior, avoidTarget)) continue;
                    if (hasAnySolidNeighbor(level, step1)) {
                        chains.add(List.of(step1.immutable(), step2.immutable(), anchorPos.immutable()));
                        if (chains.size() >= 6) return chains;
                    }
                }
            }
        }
        return chains;
    }

    private static boolean hasAnyPlaceVantageForAnchor(ClientLevel level, LocalPlayer player, BlockPos anchorPos,
                                                       BlockPos targetPos, Direction clickedFaceFromAnchor,
                                                       BlockState expectedTarget, BlockState solidMock,
                                                       List<BlockPos> chain, boolean allowInterior, int availScaff,
                                                       Set<BlockPos> playerReachable, boolean reachableComplete,
                                                       int[] aStarBudget, Set<BlockPos> failedWalk, long deadline) {
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        List<BlockPos> candidates = new ArrayList<>();
        for (int dy = -4; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int hSq = dx * dx + dz * dz;
                    if (hSq > 12 || (hSq == 0 && dy > -2)) continue;
                    BlockPos s = targetPos.offset(dx, dy, dz);
                    if (s.equals(targetPos) || s.above().equals(targetPos)) continue;
                    if (chain.contains(s) || chain.contains(s.above())) continue;
                    if (!HumanNavigator.isWalkableSpot(level, s) && !HumanNavigator.isShallowSurfaceWaterSpot(level, s)) continue;
                    candidates.add(s);
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(s -> s.distSqr(startFeet)));
        for (BlockPos s : candidates) {
            if (System.nanoTime() > deadline) return false;
            if (failedWalk.contains(s)) continue;
            double surfY = HumanNavigator.getSurfaceY(level, s);
            Vec3 eye = new Vec3(s.getX() + 0.5, surfY + EYE_HEIGHT, s.getZ() + 0.5);
            if (!canClickAnchorFaceFromEye(level, player, eye, anchorPos, targetPos,
                    clickedFaceFromAnchor, expectedTarget, solidMock, chain)) {
                continue;
            }
            if (isSpotWalkableBudgeted(level, startFeet, s, playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                return true;
            }
        }
        if (SleekConfig.get().useBambooScaffolding && (availScaff > 0 || !placedTowerBases.isEmpty())) {
            List<BlockPos> step2Cols = findStep2TowerColumnsForAnchor(level, player, targetPos, anchorPos,
                    clickedFaceFromAnchor, expectedTarget, solidMock, availScaff, allowInterior, deadline, new int[5]);
            return !step2Cols.isEmpty();
        }
        return false;
    }

    private static BlockPos findStandSpotForTempAnchor(ClientLevel level, LocalPlayer player, BlockPos anchorPos, BlockPos targetPos,
                                                       Direction clickedFaceFromAnchor, BlockState expectedTarget, BlockState solidMock,
                                                       boolean allowInterior, Set<BlockPos> playerReachable, boolean reachableComplete,
                                                       int[] aStarBudget, Set<BlockPos> failedWalk, long deadline) {
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        List<BlockPos> standCandidates = new ArrayList<>();
        for (int dy = -4; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (dx * dx + dz * dz > 12) continue;
                    BlockPos s = targetPos.offset(dx, dy, dz);
                    if (s.equals(anchorPos) || s.equals(anchorPos.below())) continue;
                    if (!HumanNavigator.isWalkableSpot(level, s) && !HumanNavigator.isShallowSurfaceWaterSpot(level, s)) continue;
                    if (!allowInterior && BlueprintManager.isOccupiedByBlueprint(s)) continue;
                    standCandidates.add(s);
                }
            }
        }
        standCandidates.sort(Comparator.comparingDouble(s -> s.distSqr(startFeet)));

        for (BlockPos s : standCandidates) {
            if (System.nanoTime() > deadline) return null;
            if (failedWalk.contains(s)) continue;
            double surfY = HumanNavigator.getSurfaceY(level, s);
            Vec3 eye = new Vec3(s.getX() + 0.5, surfY + EYE_HEIGHT, s.getZ() + 0.5);
            if (findTempPlaceClickHit(level, player, anchorPos, eye) == null) continue;
            if (!canClickAnchorFaceFromEye(level, player, eye, anchorPos, targetPos,
                    clickedFaceFromAnchor, expectedTarget, solidMock)) {
                continue;
            }
            if (isSpotWalkableBudgeted(level, startFeet, s, playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                return s;
            }
        }
        return null;
    }

    private static boolean tryCommitShortTempBridgeForTarget(ClientLevel level, LocalPlayer player, BlockPos tPos,
                                                             BlockState expected, EyePlacementValidator validator,
                                                             Item tempItem, int availTemp, boolean allowInterior,
                                                             Set<BlockPos> playerReachable, boolean reachableComplete,
                                                             int[] aStarBudget, Set<BlockPos> failedWalk, long deadline) {
        int maxLen = Math.min(3, availTemp);
        BlockState solidMock = Block.byItem(tempItem).defaultBlockState();
        boolean canAnchorAfter = availTemp >= 2 && RedstonePlacementRules.canSurviveWithoutSupport(expected);
        List<Direction> anchorDirs = canAnchorAfter ? buildPreferredTempAnchorDirs(expected) : List.of();
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);

        record BridgeCand(List<BlockPos> chain, double score) {}
        List<BridgeCand> cands = new ArrayList<>();

        for (int pass = 0; pass < (canAnchorAfter ? 2 : 1); pass++) {
            boolean needExtraAnchor = (pass == 1);
            cands.clear();

            for (int dy = -3; dy <= 2; dy++) {
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        if (System.nanoTime() > deadline) return false;
                        if (dx * dx + dz * dz > 12 || (dx == 0 && dy == 0 && dz == 0)) continue;
                        BlockPos candStand = tPos.offset(dx, dy, dz);
                        BlockPos floorPos = candStand.below();
                        if (candStand.equals(tPos) || floorPos.equals(tPos)) continue;
                        if (level.getBlockState(candStand).is(Blocks.SCAFFOLDING)
                                || level.getBlockState(candStand.above()).is(Blocks.SCAFFOLDING)
                                || !HumanNavigator.isPassableBlock(level, candStand)
                                || !HumanNavigator.isPassableBlock(level, candStand.above())) continue;
                        if (!allowInterior && BlueprintManager.isOccupiedByBlueprint(floorPos)) continue;
                        if (!canPlaceTempSolidAt(level, player, floorPos, allowInterior, tPos)) continue;

                        Vec3 standEye = new Vec3(candStand.getX() + 0.5, candStand.getY() + EYE_HEIGHT, candStand.getZ() + 0.5);
                        if (!needExtraAnchor) {
                            if (validator.findPlaceHitFrom(standEye, tPos, expected) == null) continue;
                        } else {
                            boolean anchorReachableFromStand = false;
                            for (Direction ad : anchorDirs) {
                                BlockPos anchorPos = tPos.relative(ad);
                                if (anchorPos.equals(candStand) || anchorPos.equals(candStand.above()) || anchorPos.equals(floorPos)) {
                                    continue;
                                }
                                if (!canPlaceTempSolidAt(level, player, anchorPos, allowInterior, tPos)) continue;
                                if (!hasAnySolidNeighbor(level, anchorPos) && anchorPos.distManhattan(floorPos) > 1) continue;
                                if (findTempPlaceClickHit(level, player, anchorPos, standEye) == null
                                        && anchorPos.distManhattan(floorPos) > 1) continue;
                                if (canClickAnchorFaceFromEye(level, player, standEye, anchorPos, tPos,
                                        ad.getOpposite(), expected, solidMock)) {
                                    anchorReachableFromStand = true;
                                    break;
                                }
                            }
                            if (!anchorReachableFromStand) continue;
                        }

                        List<BlockPos> chain = null;
                        BlockPos under = floorPos.below();
                        if (!level.getBlockState(under).canBeReplaced() && !level.getBlockState(under).is(Blocks.SCAFFOLDING)) {
                            chain = List.of(floorPos);
                        } else {
                            for (Direction stepDir : Direction.Plane.HORIZONTAL) {
                                BlockPos anchorSide = floorPos.relative(stepDir);
                                BlockState sideSt = level.getBlockState(anchorSide);
                                if (!sideSt.canBeReplaced() && !sideSt.is(Blocks.SCAFFOLDING)) {
                                    chain = List.of(floorPos);
                                    break;
                                }
                            }
                            if (chain == null && maxLen >= 2) {
                                for (Direction stepDir : Direction.Plane.HORIZONTAL) {
                                    BlockPos anchorSide = floorPos.relative(stepDir);
                                    if (!canPlaceTempSolidAt(level, player, anchorSide, allowInterior, tPos)) continue;
                                    for (Direction d2 : Direction.Plane.HORIZONTAL) {
                                        BlockPos step2 = anchorSide.relative(d2);
                                        BlockState s2 = level.getBlockState(step2);
                                        if (!s2.canBeReplaced() && !s2.is(Blocks.SCAFFOLDING)) {
                                            chain = List.of(anchorSide, floorPos);
                                            break;
                                        }
                                    }
                                    if (chain != null) break;
                                }
                            }
                        }
                        if (chain != null && (!needExtraAnchor || chain.size() + 1 <= availTemp)) {
                            double dist = Math.sqrt(candStand.distSqr(startFeet));
                            cands.add(new BridgeCand(chain, chain.size() * 6.0 + dist + (needExtraAnchor ? 4.0 : 0.0)));
                        }
                    }
                }
            }

            cands.sort(Comparator.comparingDouble(BridgeCand::score));
            for (int i = 0; i < Math.min(14, cands.size()); i++) {
                if (System.nanoTime() > deadline) return false;
                List<BlockPos> chain = cands.get(i).chain();
                BlockPos buildSpot = findTempBuildStandSpot(level, player, chain.getFirst(),
                        allowInterior, playerReachable, reachableComplete, aStarBudget, failedWalk);
                if (buildSpot != null) {
                    commitTempQueueBuild(level, player, buildSpot, chain, tempItem, tPos, false, false);
                    return true;
                }
            }
        }
        return false;
    }

    private static BlockPos findTempBuildStandSpot(ClientLevel level, LocalPlayer player, BlockPos firstBlock,
                                                   boolean allowInterior, Set<BlockPos> playerReachable, boolean reachableComplete,
                                                   int[] aStarBudget, Set<BlockPos> failedWalk) {
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        record BuildSpot(BlockPos pos, double dSq) {}
        List<BuildSpot> candidates = new ArrayList<>();
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (dx * dx + dz * dz > 10) continue;
                    BlockPos s = firstBlock.offset(dx, dy, dz);
                    if (s.equals(firstBlock) || s.equals(firstBlock.above())) continue;
                    if (!HumanNavigator.isWalkableSpot(level, s) && !HumanNavigator.isShallowSurfaceWaterSpot(level, s)) continue;
                    if (!allowInterior && BlueprintManager.isOccupiedByBlueprint(s)) continue;
                    double surfY = HumanNavigator.getSurfaceY(level, s);
                    Vec3 eye = new Vec3(s.getX() + 0.5, surfY + EYE_HEIGHT, s.getZ() + 0.5);
                    if (findTempPlaceClickHit(level, player, firstBlock, eye) != null) {
                        candidates.add(new BuildSpot(s, s.distSqr(startFeet)));
                    }
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(BuildSpot::dSq));
        for (int i = 0; i < Math.min(8, candidates.size()); i++) {
            BlockPos s = candidates.get(i).pos();
            if (isSpotWalkableBudgeted(level, startFeet, s, playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                return s;
            }
        }
        return null;
    }

    private static BlockPos findValidTempPillarBase(ClientLevel level, int x, int desiredY, int z) {
        for (int y = desiredY - 1; y >= desiredY - 12; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState st = level.getBlockState(pos);
            if (!st.canBeReplaced() && !st.is(Blocks.SCAFFOLDING)) {
                if (st.is(Blocks.LAVA) || st.is(Blocks.MAGMA_BLOCK) || st.is(Blocks.POWDER_SNOW)
                        || st.getBlock() instanceof ObserverBlock || st.getBlock() instanceof TntBlock) {
                    return null;
                }
                return st.isFaceSturdy(level, pos, Direction.UP) ? pos.above() : null;
            }
        }
        return null;
    }

    private static boolean isColumnClearForTempPillar(ClientLevel level, BlockPos base, int desiredY,
                                                       boolean allowInterior, BlockPos avoidTarget) {
        for (int y = base.getY(); y <= desiredY + 1; y++) {
            BlockPos p = new BlockPos(base.getX(), y, base.getZ());
            if (p.equals(avoidTarget)) return false;
            if (!allowInterior && BlueprintManager.isOccupiedByBlueprint(p)) return false;
            if (HumanNavigator.isUnsafeFluid(level, p)) return false;
            BlockState st = level.getBlockState(p);
            if (y < desiredY) {
                if (!st.canBeReplaced()) return false;
            } else if (!HumanNavigator.isPassableBlock(level, p)) {
                return false;
            }
        }
        return true;
    }

    private static void commitTempQueueBuild(ClientLevel level, LocalPlayer player, BlockPos standSpot,
                                             List<BlockPos> queue, Item item, BlockPos targetPos,
                                             boolean handoffToAnchor, boolean pillarMode) {
        tempBuildQueue.clear();
        for (BlockPos p : queue) tempBuildQueue.add(p.immutable());
        tempBuildIdx = 0;
        tempActiveItem = item;
        tempSupportHandoffToAnchor = handoffToAnchor;
        tempPillarMode = pillarMode;
        tempPillarJumpAttempts = 0;
        tempPillarJumpInFlight = false;
        if (!pillarMode) towerBase = null;
        bridgeStandPos = null;
        besideBase = standSpot.immutable();
        anchorTargetPos = targetPos.immutable();
        workDoneOnCurrentTower = 0;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        stackNoHitTicks = 0;
        if (!standSpot.equals(HumanNavigator.getPlayerFeetPos(player))) {
            HumanNavigator.navigateTo(level, player, standSpot);
        }
        phase = Phase.TEMP_SUPPORT_WALK;
    }

    private static void tickTempSupportWalk(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (besideBase == null || tempBuildQueue.isEmpty() || phaseTicks > 180) {
            if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 260);
            reset(mc);
            return;
        }
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
            if (HumanNavigator.didLastWalkFail() && player.position().distanceToSqr(besideBase.getX() + 0.5, besideBase.getY(), besideBase.getZ() + 0.5) > 2.2 * 2.2) {
                if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 260);
                reset(mc);
                return;
            }
        }
        double bx = besideBase.getX() + 0.5;
        double bz = besideBase.getZ() + 0.5;
        if (Math.hypot(bx - player.getX(), bz - player.getZ()) > 0.45 && phaseTicks < 45) {
            steerHorizontallyToward(mc, player, bx, bz, 0.22);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        phase = Phase.TEMP_SUPPORT_BUILD;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        stackNoHitTicks = 0;
    }

    private static void tickTempSupportBuild(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (tempBuildQueue.isEmpty() || tempActiveItem == Items.AIR || phaseTicks > 200) {
            if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 240);
            reset(mc);
            return;
        }

        while (tempBuildIdx < tempBuildQueue.size()) {
            BlockPos check = tempBuildQueue.get(tempBuildIdx);
            if (!level.getBlockState(check).canBeReplaced()) {
                if (!BlueprintManager.isOccupiedByBlueprint(check) || !RedstonePlacementRules.isBlockCorrect(level, check, level.getBlockState(check), BlueprintManager.getExpectedState(check))) {
                    BlockPos immCheck = check.immutable();
                    placedTempSolidBlocks.put(immCheck, tempActiveItem);
                    tempSolidPlacedAtTick.put(immCheck, localTick);
                    if (anchorTargetPos != null) {
                        tempSolidOwnerTarget.put(immCheck, anchorTargetPos.immutable());
                    }
                }
                tempBuildIdx++;
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                tempPillarJumpAttempts = 0;
                tempPillarJumpInFlight = false;
            } else {
                break;
            }
        }

        if (tempBuildIdx >= tempBuildQueue.size()) {
            BlockPos lastPlaced = tempBuildQueue.getLast().immutable();
            long protectUntil = localTick + 700L;
            protectedTempBlockPos = lastPlaced;
            protectedTempBlockUntilTick = protectUntil;
            for (BlockPos qp : tempBuildQueue) {
                protectedTempBlocks.put(qp.immutable(), protectUntil);
            }
            HumanNavigator.releaseAllKeys(mc);
            HumanLookController.clear();
            if (tempPillarMode) {
                phase = Phase.ON_TOWER;
                phaseTicks = 0;
                return;
            }
            if (tempSupportHandoffToAnchor) {
                supportWaitTicks = 0;
                phase = Phase.SUPPORT_ANCHOR;
                phaseTicks = 0;
                return;
            }
            if (towerBase != null && level.getBlockState(towerBase).is(Blocks.SCAFFOLDING)) {
                workDoneOnCurrentTower = 1;
                placedTowerBases.add(towerBase.immutable());
                towerPlacedAtTick.put(towerBase.immutable(), localTick);
                supportOnlyMode = false;
                phase = Phase.ON_TOWER;
                phaseTicks = 0;
                return;
            }
            reset(mc);
            return;
        }

        BlockPos curTarget = tempBuildQueue.get(tempBuildIdx);
        Inventory inv = player.getInventory();
        int slot = SurvivalSupplyManager.findHotbarItem(inv, tempActiveItem);
        if (slot < 0) {
            if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 240);
            reset(mc);
            return;
        }
        if (inv.getSelectedSlot() != slot) {
            if (HumanHotbarController.stepTowardSlot(player, slot)) {
                clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
            }
            return;
        }

        if (tempPillarMode && towerBase != null) {
            if (!HumanNavigator.isPassableBlock(level, curTarget) || !HumanNavigator.isPassableBlock(level, curTarget.above())) {
                if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 480);
                reset(mc);
                return;
            }
            double cx = towerBase.getX() + 0.5;
            double cz = towerBase.getZ() + 0.5;
            double horizOffset = Math.hypot(cx - player.getX(), cz - player.getZ());
            if (player.onGround() && horizOffset > 0.20) {
                steerHorizontallyToward(mc, player, cx, cz, 0.12);
                mc.options.keyJump.setDown(false);
                tempPillarJumpInFlight = false;
                return;
            }
            if (player.onGround() && tempPillarJumpInFlight) {
                tempPillarJumpInFlight = false;
                if (tempPillarJumpAttempts >= 3) {
                    if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 600);
                    reset(mc);
                    return;
                }
                aimStarted = false;
            }
            if (!player.onGround() && horizOffset > 0.15) {
                steerHorizontallyToward(mc, player, cx, cz, 0.10);
            } else {
                HumanNavigator.releaseAllKeys(mc);
            }
            BlockPos sup = curTarget.below();
            BlockState supSt = level.getBlockState(sup);
            boolean needSneak = RedstonePlacementRules.isInteractiveBlock(supSt);
            if (!aimStarted) {
                double topY = supSt.getShape(level, sup).isEmpty() ? 1.0 : Math.min(1.0, supSt.getShape(level, sup).max(Direction.Axis.Y));
                Vec3 aim = new Vec3(cx + (RNG.nextDouble() - 0.5) * 0.08, sup.getY() + topY, cz + (RNG.nextDouble() - 0.5) * 0.08);
                expectedHitBlock = sup;
                expectedHitFace = Direction.UP;
                HumanLookController.aimAtForJump(aim, needSneak ? 0.55 : 0.85);
                aimStarted = true;
                settleTicks = 0;
            }
            HumanLookController.tick(player);
            mc.options.keyShift.setDown(needSneak && !player.onGround());
            if (player.onGround() && clickCooldown <= 1 && HumanLookController.isFullySettled(2.2f)) {
                mc.options.keyJump.setDown(true);
                tempPillarJumpInFlight = true;
                tempPillarJumpAttempts++;
            } else {
                mc.options.keyJump.setDown(false);
            }
            if (clickCooldown <= 0 && !player.onGround() && player.getY() >= curTarget.getY() + 1.01
                    && HumanLookController.isAirborneTrackingReady()) {
                BlockHitResult bhr = getMatchingHit(mc, sup, Direction.UP);
                if (bhr != null) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(true);
                    }
                }
            }
            return;
        }

        boolean standingOnTower = towerBase != null
                && (level.getBlockState(player.blockPosition()).is(Blocks.SCAFFOLDING)
                || level.getBlockState(player.blockPosition().below()).is(Blocks.SCAFFOLDING));
        if (!standingOnTower && player.getBoundingBox().inflate(0.02).intersects(new AABB(curTarget))) {
            if (besideBase != null && !besideBase.equals(curTarget) && !besideBase.above().equals(curTarget)) {
                steerHorizontallyToward(mc, player, besideBase.getX() + 0.5, besideBase.getZ() + 0.5, 0.18);
                return;
            }
            BlockPos stepAway = findTempBuildStandSpot(level, player, curTarget, true,
                    null, false, new int[]{3}, new HashSet<>());
            if (stepAway != null && !stepAway.equals(curTarget) && !stepAway.above().equals(curTarget)
                    && HumanNavigator.navigateToPrecise(level, player, stepAway)) {
                besideBase = stepAway.immutable();
                phase = Phase.TEMP_SUPPORT_WALK;
                phaseTicks = 0;
                aimStarted = false;
                return;
            }
            if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 200);
            reset(mc);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);

        if (!aimStarted) {
            BlockHitResult hit = findTempPlaceClickHit(level, player, curTarget, player.getEyePosition());
            if (hit == null) {
                if (!standingOnTower && !tempPillarMode) {
                    BlockPos closerStand = findTempBuildStandSpot(level, player, curTarget, true,
                            null, false, new int[]{3}, new HashSet<>());
                    if (closerStand != null && !closerStand.equals(HumanNavigator.getPlayerFeetPos(player))
                            && HumanNavigator.navigateTo(level, player, closerStand)) {
                        besideBase = closerStand.immutable();
                        phase = Phase.TEMP_SUPPORT_WALK;
                        phaseTicks = 0;
                        aimStarted = false;
                        return;
                    }
                }
                if (anchorTargetPos != null) badTempTargetUntilTick.put(anchorTargetPos, localTick + 240);
                if (standingOnTower && towerBase != null) {
                    workDoneOnCurrentTower = 1;
                    beginDescendAndLeave(mc);
                } else {
                    reset(mc);
                }
                return;
            }
            expectedHitBlock = hit.getBlockPos();
            expectedHitFace = hit.getDirection();
            HumanLookController.aimAt(hit.getLocation());
            aimStarted = true;
            settleTicks = 0;
            tempStackSettleTarget = HumanRhythmEngine.exGaussianTicks(2.1, 0.55, 0.75, 1, 4);
            stackNoHitTicks = 0;
        }

        HumanLookController.tick(player);
        boolean needSneak = expectedHitBlock != null && RedstonePlacementRules.isInteractiveBlock(level.getBlockState(expectedHitBlock));
        mc.options.keyShift.setDown(needSneak);
        if (clickCooldown > 0) return;

        if (isScaffoldLookReady(player)) {
            BlockHitResult bhr = getMatchingHit(mc, expectedHitBlock, expectedHitFace);
            if (bhr != null) {
                stackNoHitTicks = 0;
                boolean stationaryReady = player.isInWater() || StationaryGate.isPlacementReady(player, standingOnTower || needSneak);
                if (stationaryReady && ++settleTicks >= tempStackSettleTarget) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SCAFFOLD);
                    if (res.consumesAction()) {
                        clickCooldown = scaffoldPacedCooldown(true);
                        settleTicks = 0;
                        tempStackSettleTarget = HumanRhythmEngine.exGaussianTicks(2.1, 0.55, 0.75, 1, 4);
                    }
                }
            } else if (++stackNoHitTicks >= 10) {
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                HumanLookController.clear();
            }
        }
    }

    private static void beginTempPillarDescendOrStepOff(Minecraft mc) {
        if (towerBase == null || mc == null || mc.level == null) {
            reset(mc);
            return;
        }
        ClientLevel level = mc.level;
        BlockPos exitRoof = findStepOffSpotForTempPillar(level, towerBase, targetStandY);
        if (exitRoof != null) {
            tempPillarMode = false;
            escapeExitSpot = exitRoof;
            phase = Phase.STEP_TO_EXIT;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            return;
        }
        phase = Phase.TEMP_PILLAR_DESCEND;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        cleanupTempMining = false;
        cleanupTempMineTicks = 0;
    }

    private static BlockPos findStepOffSpotForTempPillar(ClientLevel level, BlockPos base, int standY) {
        for (int dy = 0; dy >= -2; dy--) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos adj = new BlockPos(base.getX() + d.getStepX(), standY + dy, base.getZ() + d.getStepZ());
                if (HumanNavigator.isWalkableSpot(level, adj)
                        && !placedTempSolidBlocks.containsKey(adj.below())) {
                    return adj;
                }
            }
        }
        return null;
    }

    private static void tickTempPillarDescend(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (towerBase == null || phaseTicks > 600) {
            reset(mc);
            return;
        }
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        BlockPos under = feet.below();
        if (feet.getY() <= towerBase.getY() || !placedTempSolidBlocks.containsKey(under)) {
            HumanPlacer.releaseAttackKey(mc);
            HumanNavigator.releaseAllKeys(mc);
            HumanLookController.clear();
            reset(mc);
            return;
        }
        double cx = under.getX() + 0.5;
        double cz = under.getZ() + 0.5;
        if (Math.hypot(cx - player.getX(), cz - player.getZ()) > 0.24) {
            steerHorizontallyToward(mc, player, cx, cz, 0.12);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        BlockState underState = level.getBlockState(under);
        if (underState.canBeReplaced()) {
            placedTempSolidBlocks.remove(under);
            tempSolidPlacedAtTick.remove(under);
            cleanupTempMining = false;
            cleanupTempMineTicks = 0;
            aimStarted = false;
            clickCooldown = HumanRhythmEngine.exGaussianTicks(4.6, 1.2, 2.8, 3, 15);
            tempPillarCrouchCooldown = HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 1.0, 2, 6);
            tempPillarAllowCrouch = RNG.nextFloat() < 0.55f;
            return;
        }
        Inventory inv = player.getInventory();
        if (!player.hasInfiniteMaterials()) {
            Item bagTool = SurvivalSupplyManager.findBetterToolInBag(level, under, inv, underState);
            if (bagTool != null) {
                HumanPlacer.releaseAttackKey(mc);
                cleanupTempMining = false;
                aimStarted = false;
                if (SurvivalSupplyManager.tryStartBagSwap(mc, bagTool)) return;
            }
        }
        int toolSlot = HumanPlacer.findBestToolHotbarSlot(level, under, inv, underState);
        if (!player.hasInfiniteMaterials()) {
            ItemStack chosenTool = inv.getItem(toolSlot);
            if (chosenTool.isDamageableItem() && chosenTool.getMaxDamage() - chosenTool.getDamageValue() <= 5) {
                HumanPlacer.releaseAttackKey(mc);
                cleanupTempMining = false;
                reset(mc);
                return;
            }
        }
        if (inv.getSelectedSlot() != toolSlot) {
            if (HumanHotbarController.stepTowardSlot(player, toolSlot)) {
                clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
            }
            return;
        }
        if (clickCooldown > 0) {
            // Natural varied safety-crouch dwell between mined blocks
            mc.options.keyShift.setDown(tempPillarAllowCrouch && clickCooldown >= tempPillarCrouchCooldown);
            return;
        }
        mc.options.keyShift.setDown(false);
        if (!aimStarted) {
            // Slightly off-center downward angle (~81-88 deg) instead of identical dead-center 90 deg pillar mining
            double ox = (RNG.nextDouble() - 0.5) * 0.36;
            double oz = (RNG.nextDouble() - 0.5) * 0.36;
            if (Math.hypot(ox, oz) < 0.08) {
                ox = Math.copySign(0.12 + RNG.nextDouble() * 0.08, ox >= 0 ? 1.0 : -1.0);
            }
            Vec3 downPt = new Vec3(cx + ox, under.getY() + 1.0, cz + oz);
            HumanLookController.aimAt(downPt);
            aimStarted = true;
            settleTicks = 0;
        }
        HumanLookController.tick(player);
        if (!player.onGround()) {
            HumanPlacer.releaseAttackKey(mc);
            cleanupTempMining = false;
            return;
        }
        if (HumanLookController.isFullySettled()) {
            BlockHitResult bhr = getMatchingHit(mc, under, Direction.UP, true);
            if (bhr != null) {
                if (!cleanupTempMining && !StationaryGate.isPlacementReady(player, false)) {
                    return;
                }
                if (HumanPlacer.performLegitAttackBlock(mc, player, under, Direction.UP, !cleanupTempMining, ClickArbiter.Source.SCAFFOLD)) {
                    cleanupTempMining = true;
                }
                if (++cleanupTempMineTicks > 240) {
                    HumanPlacer.releaseAttackKey(mc);
                    reset(mc);
                }
            } else {
                HumanPlacer.releaseAttackKey(mc);
                cleanupTempMining = false;
            }
        }
    }

    private static boolean startBreakSingleTempSolid(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                     BlockPos pos, Set<BlockPos> playerReachable, boolean reachableComplete) {
        BlockState state = level.getBlockState(pos);
        if (state.canBeReplaced()) {
            placedTempSolidBlocks.remove(pos);
            tempSolidPlacedAtTick.remove(pos);
            return false;
        }
        if (!player.hasInfiniteMaterials()) {
            Item bagTool = SurvivalSupplyManager.findBetterToolInBag(level, pos, player.getInventory(), state);
            if (bagTool != null && SurvivalSupplyManager.tryStartBagSwap(mc, bagTool)) {
                return true;
            }
        }
        BlockPos standSpot = findTempBreakStandSpot(level, player, pos, playerReachable, reachableComplete);
        if (standSpot == null) {
            if (SleekConfig.get().useBambooScaffolding
                    && tryPlanTowerToBreakTempBlock(mc, player, level, pos, state, playerReachable, reachableComplete)) {
                return true;
            }
            badTempCleanupUntilTick.put(pos, localTick + 200);
            return false;
        }
        towerBase = null;
        pendingTowerTempCleanup = false;
        cleanupTempPos = pos.immutable();
        cleanupTempStandSpot = standSpot.immutable();
        cleanupTempFace = null;
        cleanupTempMining = false;
        cleanupTempMineTicks = 0;
        cleanupTempExpectedDrop = placedTempSolidBlocks.getOrDefault(pos, state.getBlock().asItem());
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        if (!standSpot.equals(HumanNavigator.getPlayerFeetPos(player))) {
            HumanNavigator.navigateTo(level, player, standSpot);
        }
        phase = Phase.CLEANUP_TEMP_WALK;
        return true;
    }

    private static boolean tryPlanTowerToBreakTempBlock(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                        BlockPos targetPos, BlockState state,
                                                        Set<BlockPos> playerReachable, boolean reachableComplete) {
        int availScaff = countHotbarScaffolding(player.getInventory());
        if (availScaff <= 0) {
            if (SurvivalSupplyManager.tryStartScaffoldingRefill(mc, 64)) return true;
            if (placedTowerBases.isEmpty()) return false;
        }

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        record CleanupTowerCand(BlockPos base, BlockPos beside, int desiredY, int extraNeeded, double score) {}
        CleanupTowerCand directBest = null;
        List<CleanupTowerCand> unverified = new ArrayList<>();
        Set<BlockPos> seenBeside = new HashSet<>();
        Map<Long, BlockPos> baseMemo = new HashMap<>();

        for (int interiorPass = 0; interiorPass < 2; interiorPass++) {
            boolean allowInterior = (interiorPass == 1);
            if (allowInterior && directBest != null) break;
            long passDeadline = System.nanoTime() + 5_000_000L;

            passLoop:
            for (int yOff : new int[]{-1, 0, -2, 1, -3, 2}) {
                int desiredY = targetPos.getY() + yOff;
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        if (System.nanoTime() > passDeadline) break passLoop;
                        int hSq = dx * dx + dz * dz;
                        if ((hSq < 1 && yOff > -2) || hSq > 13) continue;
                        int colX = targetPos.getX() + dx;
                        int colZ = targetPos.getZ() + dz;
                        Vec3 topEye = new Vec3(colX + 0.5, desiredY + EYE_HEIGHT, colZ + 0.5);
                        double maxBreakReach = ReachCheck.getBreakReach(4.20);
                        if (ReachCheck.closestFaceDist(topEye, level, targetPos) > maxBreakReach) {
                            continue;
                        }
                        long key = BlockPos.asLong(colX, desiredY, colZ);
                        BlockPos groundBase;
                        if (baseMemo.containsKey(key)) {
                            groundBase = baseMemo.get(key);
                        } else {
                            groundBase = findSolidColumnBase(level, colX, desiredY, colZ);
                            baseMemo.put(key, groundBase);
                        }
                        if (groundBase == null) continue;
                        int heightNeeded = desiredY - groundBase.getY();
                        if (heightNeeded < 1 || heightNeeded > MAX_TOWER_HEIGHT) continue;
                        int existingH = Math.max(0, getCurrentTowerTopY(level, groundBase) - groundBase.getY());
                        int extraNeeded = Math.max(0, heightNeeded - existingH);
                        if (extraNeeded > availScaff) continue;
                        if (isBadTower(new TowerKey(colX, groundBase.getY(), desiredY, colZ))) continue;
                        if (!isColumnClearForTower(level, groundBase, desiredY, allowInterior, targetPos)) continue;
                        if (!hasClearLineToBlockFromEye(level, player, topEye, targetPos)) continue;
                        AABB colBox = new AABB(colX - 0.02, groundBase.getY(), colZ - 0.02,
                                colX + 1.02, desiredY + 0.02, colZ + 1.02);
                        if (colBox.clip(topEye, Vec3.atCenterOf(targetPos)).isPresent()) continue;

                        BlockPos beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior,
                                playerReachable, reachableComplete, extraNeeded > 0);
                        if (beside == null && reachableComplete) {
                            beside = findAdjacentSpotCandidate(level, player, groundBase, allowInterior,
                                    null, false, extraNeeded > 0);
                        }
                        if (beside == null) continue;

                        double pDist = Math.sqrt(player.position().distanceToSqr(
                                beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5));
                        double score = extraNeeded * 1.2 + pDist * 0.4 + Math.abs(beside.getY() - startFeet.getY()) * 6.0
                                + (existingH > 0 ? -16.0 : 0.0) + (allowInterior ? 8.0 : 0.0);
                        boolean inReach = beside.equals(startFeet) || (playerReachable != null && playerReachable.contains(beside));
                        if (inReach) {
                            if (directBest == null || score < directBest.score()) {
                                directBest = new CleanupTowerCand(groundBase.immutable(), beside.immutable(), desiredY, extraNeeded, score);
                            }
                        } else if (unverified.size() < 24 && seenBeside.add(beside)) {
                            unverified.add(new CleanupTowerCand(groundBase.immutable(), beside.immutable(), desiredY, extraNeeded, score));
                        }
                    }
                }
            }
        }

        CleanupTowerCand chosen = directBest;
        if (chosen == null && !unverified.isEmpty()) {
            unverified.sort(Comparator.comparingDouble(CleanupTowerCand::score));
            int[] aStarBudget = {6};
            Set<BlockPos> failedWalk = new HashSet<>();
            for (CleanupTowerCand cand : unverified) {
                if (aStarBudget[0] > 0 && !failedWalk.contains(cand.beside())
                        && isSpotWalkableBudgeted(level, startFeet, cand.beside(),
                        playerReachable, reachableComplete, aStarBudget, failedWalk)) {
                    chosen = cand;
                    break;
                }
                recordElevatedTowerGoal(cand.beside(), cand.extraNeeded(), targetPos);
            }
        }
        if (chosen == null) return false;

        if (!chosen.beside().equals(startFeet) && !HumanNavigator.navigateTo(level, player, chosen.beside())) {
            badTowerUntilTick.put(new TowerKey(chosen.base().getX(), chosen.base().getY(), chosen.desiredY(), chosen.base().getZ()), localTick + 240);
            return false;
        }
        towerBase = chosen.base();
        besideBase = chosen.beside();
        targetStandY = chosen.desiredY();
        supportOnlyMode = false;
        releaseAfterStack = false;
        anchorTargetPos = null;
        bridgeDir = null;
        bridgeTargetPos = null;
        bridgeStandPos = null;
        escapeExitSpot = null;
        selfTileEscape = false;
        selfTileSneakCommitted = false;
        breakAfterDescend = false;
        workDoneOnCurrentTower = 1;
        pendingTowerTempCleanup = true;
        cleanupTempPos = targetPos.immutable();
        cleanupTempStandSpot = new BlockPos(chosen.base().getX(), chosen.desiredY(), chosen.base().getZ());
        cleanupTempFace = null;
        cleanupTempMining = false;
        cleanupTempMineTicks = 0;
        cleanupTempExpectedDrop = placedTempSolidBlocks.getOrDefault(targetPos, state.getBlock().asItem());
        phase = Phase.WALK_TO_BASE;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        baseSneakTicks = 0;
        stackNoHitTicks = 0;
        lastStackTopY = Integer.MIN_VALUE;
        stackStallTicks = 0;
        breakRetryCount = 0;
        SleekClient.debugLog("[Sleek] Planned cleanup scaffold tower at {} (Y={}) to mine high temp block {}",
                chosen.base().toShortString(), chosen.desiredY(), targetPos.toShortString());
        return true;
    }

    private static BlockPos findTempBreakStandSpot(ClientLevel level, LocalPlayer player, BlockPos targetPos,
                                                   Set<BlockPos> playerReachable, boolean reachableComplete) {
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        record BreakSpot(BlockPos pos, double dSq) {}
        List<BreakSpot> spots = new ArrayList<>();
        for (int dy = -3; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (dx * dx + dz * dz > 11) continue;
                    BlockPos s = targetPos.offset(dx, dy, dz);
                    if (s.equals(targetPos) || s.below().equals(targetPos)) continue;
                    if (!HumanNavigator.isWalkableSpot(level, s) && !HumanNavigator.isShallowSurfaceWaterSpot(level, s)
                            && !HumanNavigator.isSurfaceSwimSpot(level, s)) {
                        continue;
                    }
                    if (playerReachable != null && reachableComplete && !s.equals(startFeet) && !playerReachable.contains(s)) {
                        continue;
                    }
                    Vec3 eye = new Vec3(s.getX() + 0.5, s.getY() + EYE_HEIGHT, s.getZ() + 0.5);
                    double maxBreakReach = ReachCheck.getBreakReach(4.15);
                    if (ReachCheck.closestFaceDist(eye, level, targetPos) > maxBreakReach) {
                        continue;
                    }
                    if (!hasClearLineToBlockFromEye(level, player, eye, targetPos)) {
                        continue;
                    }
                    double bias = (playerReachable != null && playerReachable.contains(s)) ? -200.0 : 0.0;
                    spots.add(new BreakSpot(s, s.distSqr(startFeet) + bias));
                }
            }
        }
        spots.sort(Comparator.comparingDouble(BreakSpot::dSq));
        int[] aStarBudget = {5};
        Set<BlockPos> failed = new HashSet<>();
        for (int i = 0; i < Math.min(8, spots.size()); i++) {
            BlockPos s = spots.get(i).pos();
            if (isSpotWalkableBudgeted(level, startFeet, s, playerReachable, reachableComplete, aStarBudget, failed)) {
                return s;
            }
        }
        return null;
    }

    private static void tickCleanupTempWalk(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (cleanupTempPos == null || cleanupTempStandSpot == null || phaseTicks > 180) {
            if (cleanupTempPos != null) badTempCleanupUntilTick.put(cleanupTempPos, localTick + 200);
            reset(mc);
            return;
        }
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
            if (HumanNavigator.didLastWalkFail()
                    && player.position().distanceToSqr(cleanupTempStandSpot.getX() + 0.5, cleanupTempStandSpot.getY(), cleanupTempStandSpot.getZ() + 0.5) > 2.2 * 2.2) {
                badTempCleanupUntilTick.put(cleanupTempPos, localTick + 220);
                reset(mc);
                return;
            }
        }
        HumanNavigator.releaseAllKeys(mc);
        phase = Phase.CLEANUP_TEMP_MINE;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        cleanupTempMining = false;
        cleanupTempMineTicks = 0;
    }

    private static void tickCleanupTempMine(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (cleanupTempPos == null) {
            reset(mc);
            return;
        }
        boolean onTower = towerBase != null && level.getBlockState(towerBase).is(Blocks.SCAFFOLDING);
        if (onTower && player.getY() < targetStandY - 0.35) {
            HumanPlacer.releaseAttackKey(mc);
            pendingTowerTempCleanup = true;
            phase = Phase.ENTER_AND_CLIMB;
            phaseTicks = 0;
            aimStarted = false;
            return;
        }
        BlockState state = level.getBlockState(cleanupTempPos);
        if (state.canBeReplaced()) {
            HumanPlacer.releaseAttackKey(mc);
            placedTempSolidBlocks.remove(cleanupTempPos);
            tempSolidPlacedAtTick.remove(cleanupTempPos);
            tempSolidOwnerTarget.remove(cleanupTempPos);
            HumanLookController.clear();
            if (onTower) {
                boolean buildComplete = BlueprintManager.getTotalCount() > 0
                        && BlueprintManager.getPlacedCount() >= BlueprintManager.getTotalCount();
                Vec3 eye = player.getEyePosition();
                BlockPos nextInReach = null;
                double maxBreakReach = ReachCheck.getBreakReach(4.15);
                double bestDist = maxBreakReach * maxBreakReach;
                for (BlockPos cand : placedTempSolidBlocks.keySet()) {
                    if (!level.isLoaded(cand) || level.getBlockState(cand).canBeReplaced()) continue;
                    if (!buildComplete && isProtectedTempBlock(cand)) continue;
                    double faceDist = ReachCheck.closestFaceDist(eye, level, cand);
                    double dSq = faceDist * faceDist;
                    if (dSq <= bestDist && hasClearLineToBlockFromEye(level, player, eye, cand)) {
                        bestDist = dSq;
                        nextInReach = cand;
                    }
                }
                if (nextInReach != null) {
                    cleanupTempPos = nextInReach.immutable();
                    cleanupTempFace = null;
                    cleanupTempMining = false;
                    cleanupTempMineTicks = 0;
                    cleanupTempExpectedDrop = placedTempSolidBlocks.getOrDefault(nextInReach, level.getBlockState(nextInReach).getBlock().asItem());
                    phaseTicks = 0;
                    aimStarted = false;
                    settleTicks = 0;
                    return;
                }
                cleanupTempPos = null;
                workDoneOnCurrentTower = 1;
                if (BlueprintManager.isInsideBlueprintBounds(towerBase) || !SleekConfig.get().keepScaffoldingUntilDone) {
                    beginCleanup(mc);
                } else {
                    beginDescendAndLeave(mc);
                }
                return;
            }
            phase = Phase.CLEANUP_TEMP_DROPS;
            phaseTicks = 0;
            quietDropTicks = 0;
            itemChaseTicks.clear();
            return;
        }

        Inventory inv = player.getInventory();
        if (!player.hasInfiniteMaterials()) {
            Item bagTool = SurvivalSupplyManager.findBetterToolInBag(level, cleanupTempPos, inv, state);
            if (bagTool != null) {
                HumanPlacer.releaseAttackKey(mc);
                cleanupTempMining = false;
                aimStarted = false;
                if (SurvivalSupplyManager.tryStartBagSwap(mc, bagTool)) return;
            }
        }
        int toolSlot = HumanPlacer.findBestToolHotbarSlot(level, cleanupTempPos, inv, state);
        if (!player.hasInfiniteMaterials()) {
            ItemStack chosenTool = inv.getItem(toolSlot);
            if (chosenTool.isDamageableItem() && chosenTool.getMaxDamage() - chosenTool.getDamageValue() <= 5) {
                HumanPlacer.releaseAttackKey(mc);
                cleanupTempMining = false;
                if (onTower) beginDescendAndLeave(mc);
                else reset(mc);
                return;
            }
        }
        if (inv.getSelectedSlot() != toolSlot) {
            if (HumanHotbarController.stepTowardSlot(player, toolSlot)) {
                clickCooldown = Math.max(clickCooldown, scaffoldHotbarSwapCooldown());
            }
            return;
        }

        HumanNavigator.releaseAllKeys(mc);
        treadWaterIfFloating(mc, player);
        if (!aimStarted) {
            Vec3 aimPt = findClearPointOnBlock(level, player, cleanupTempPos);
            if (aimPt == null) {
                Direction s = sideFacingPlayer(cleanupTempPos, player.getEyePosition());
                aimPt = new Vec3(cleanupTempPos.getX() + 0.5 + s.getStepX() * 0.5,
                        cleanupTempPos.getY() + 0.5, cleanupTempPos.getZ() + 0.5 + s.getStepZ() * 0.5);
            }
            HumanLookController.aimAt(aimPt);
            aimStarted = true;
            settleTicks = 0;
        }

        HumanLookController.tick(player);
        if (clickCooldown <= 0 && isScaffoldLookReady(player)) {
            BlockHitResult bhr = getMatchingHit(mc, cleanupTempPos, null, true);
            if (bhr != null) {
                stackNoHitTicks = 0;
                if (!cleanupTempMining) {
                    boolean stationaryReady = player.isInWater() || StationaryGate.isPlacementReady(player, onTower);
                    if (stationaryReady && ++settleTicks >= (player.isInWater() ? 1 : 2)) {
                        if (HumanPlacer.performLegitAttackBlock(mc, player, cleanupTempPos, bhr.getDirection(), true, ClickArbiter.Source.SCAFFOLD)) {
                            cleanupTempFace = bhr.getDirection();
                            cleanupTempMining = true;
                            cleanupTempMineTicks = 0;
                        }
                    }
                } else {
                    cleanupTempMineTicks++;
                    HumanPlacer.performLegitAttackBlock(mc, player, cleanupTempPos,
                            cleanupTempFace != null ? cleanupTempFace : bhr.getDirection(), false, ClickArbiter.Source.SCAFFOLD);
                }
                float progress = state.getDestroyProgress(player, level, cleanupTempPos);
                int maxMine = progress > 0f ? Math.clamp((int) Math.ceil(2.2f / progress) + 40, 80, 480) : 160;
                if (cleanupTempMineTicks > maxMine) {
                    HumanPlacer.releaseAttackKey(mc);
                    badTempCleanupUntilTick.put(cleanupTempPos, localTick + 240);
                    cleanupTempPos = null;
                    if (onTower) beginDescendAndLeave(mc);
                    else reset(mc);
                }
                return;
            } else if (++stackNoHitTicks >= 10) {
                aimStarted = false;
                settleTicks = 0;
                stackNoHitTicks = 0;
                HumanLookController.clear();
            }
        }
        if (phaseTicks > 260) {
            HumanPlacer.releaseAttackKey(mc);
            badTempCleanupUntilTick.put(cleanupTempPos, localTick + 240);
            cleanupTempPos = null;
            if (onTower) beginDescendAndLeave(mc);
            else reset(mc);
        }
    }

    private static boolean hasInventorySpaceForItem(Inventory inv, Item item) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || (item != Items.AIR && st.is(item) && st.getCount() < st.getMaxStackSize())) return true;
        }
        return false;
    }

    private static void tickCleanupTempDrops(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (cleanupTempPos == null || phaseTicks > 100
                || !hasInventorySpaceForItem(player.getInventory(), cleanupTempExpectedDrop)) {
            HumanNavigator.stop(mc);
            reset(mc);
            return;
        }
        AABB box = new AABB(cleanupTempPos).inflate(5.0, 3.0, 5.0);
        Item targetDrop = cleanupTempExpectedDrop;
        List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, box,
                e -> e.isAlive() && (targetDrop == Items.AIR || e.getItem().is(targetDrop))
                        && itemChaseTicks.getOrDefault(e.getId(), 0) < 30
                        && (e.distanceToSqr(player) <= 3.0 * 3.0 || hasDropLineOfSight(level, player, e)));
        if (drops.isEmpty()) {
            HumanNavigator.stop(mc);
            if (phaseTicks < 10) {
                steerHorizontallyToward(mc, player, cleanupTempPos.getX() + 0.5, cleanupTempPos.getZ() + 0.5, 0.35);
                return;
            }
            HumanNavigator.releaseAllKeys(mc);
            if (++quietDropTicks >= 6) {
                reset(mc);
            }
            return;
        }
        if (phaseTicks <= 1) {
            dropLookScanTicks = HumanRhythmEngine.exGaussianTicks(3.2, 0.85, 1.0, 2, 7);
            dropLastAimPos = null;
        }
        drops.removeIf(e -> (!e.onGround() && !e.isInWater()) || e.getY() > player.getY() + 2.6 || e.getY() < player.getY() - 5.0);
        if (drops.isEmpty()) {
            HumanNavigator.stop(mc);
            HumanNavigator.releaseAllKeys(mc);
            if (++quietDropTicks >= 8) reset(mc);
            return;
        }
        quietDropTicks = 0;

        ItemEntity chosen = null;
        if (chasingDropEntityId >= 0) {
            for (int i = 0; i < drops.size(); i++) {
                if (drops.get(i).getId() == chasingDropEntityId) {
                    chosen = drops.get(i);
                    break;
                }
            }
        }
        if (chosen == null) {
            drops.sort(Comparator.comparingDouble(e -> e.distanceToSqr(player)));
            chosen = drops.getFirst();
            chasingDropEntityId = chosen.getId();
            dropLastAimPos = null;
        }

        if (dropLookScanTicks > 0) {
            dropLookScanTicks--;
            HumanNavigator.releaseAllKeys(mc);
            if (dropLastAimPos == null) {
                dropLastAimPos = chosen.position().add(0.0, 0.20, 0.0);
                HumanLookController.aimAt(dropLastAimPos);
            }
            HumanLookController.tick(player);
            return;
        }
        itemChaseTicks.merge(chosen.getId(), 1, Integer::sum);

        double horizDist = Math.hypot(chosen.getX() - player.getX(), chosen.getZ() - player.getZ());
        double dy = chosen.getY() - player.getY();
        boolean needsNav = horizDist > 1.75 || dy > 0.45 || dy < -0.55
                || !hasSafeWalkStepTo(level, player, chosen.getX(), chosen.getZ());
        if (needsNav) {
            if (!HumanNavigator.isMoving()) {
                BlockPos goal = findClosestWalkableNear(level, chosen.blockPosition());
                if (goal != null
                        && goal.distSqr(HumanNavigator.getPlayerFeetPos(player)) <= 12 * 12
                        && HumanNavigator.navigateTo(level, player, goal)) {
                    HumanNavigator.tick(mc);
                    return;
                }
                itemChaseTicks.put(chosen.getId(), 999);
                chasingDropEntityId = -1;
                HumanNavigator.releaseAllKeys(mc);
                return;
            }
            if (!HumanNavigator.tick(mc)) return;
            if (HumanNavigator.didLastWalkFail()) {
                itemChaseTicks.put(chosen.getId(), 999);
                chasingDropEntityId = -1;
                return;
            }
        } else if (HumanNavigator.isMoving()) {
            HumanNavigator.stop(mc);
        }

        HumanLookController.clear();
        if (hasSafeWalkStepTo(level, player, chosen.getX(), chosen.getZ())) {
            steerHorizontallyToward(mc, player, chosen.getX(), chosen.getZ(), 0.28);
            mc.options.keyJump.setDown(player.isInWater());
            mc.options.keyShift.setDown(false);
        } else {
            itemChaseTicks.put(chosen.getId(), 999);
            chasingDropEntityId = -1;
            HumanNavigator.releaseAllKeys(mc);
        }
    }

    private static boolean hasDropLineOfSight(ClientLevel level, LocalPlayer player, ItemEntity drop) {
        Vec3 eye = player.getEyePosition();
        Vec3 target = drop.position().add(0.0, 0.22, 0.0);
        double dist = eye.distanceTo(target);
        if (dist <= 2.4) return true;
        BlockHitResult clip = level.clip(new ClipContext(
                eye, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        return clip.getType() == HitResult.Type.MISS
                || clip.getLocation().distanceTo(eye) >= dist - 0.55;
    }

    public static boolean isTempTargetBlacklisted(BlockPos pos) {
        return isBadTempTarget(pos) || isBadTowerTarget(pos);
    }

    private static boolean isBadTempTarget(BlockPos pos) {
        Long until = badTempTargetUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static boolean isBadTempCleanup(BlockPos pos) {
        Long until = badTempCleanupUntilTick.get(pos);
        return until != null && localTick < until;
    }
}