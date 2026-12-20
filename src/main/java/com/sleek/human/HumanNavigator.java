package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.StationaryGate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Random;
import java.util.Set;

public final class HumanNavigator {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final int MAX_ASTAR_NODES = 3000;
    private static final int MAX_LONG_ASTAR_NODES = 10000;
    private static final long SHORT_ASTAR_BUDGET_NS = 3_500_000L;
    private static final long LONG_ASTAR_BUDGET_NS = 5_500_000L;
    private static final long FLOOD_BUDGET_NS = 5_500_000L;
    private static boolean lastFloodTimedOut = false;
    public static final int MAX_ASTAR_RANGE = 28;
    public static final int MAX_LONG_RANGE = 112;
    private static final VoxelShape CENTER_SURFACE_PROBE = Shapes.box(0.28, 0.0, 0.28, 0.72, 1.05, 0.72);
    private static final VoxelShape FLOOR_QUAD_NW = Shapes.box(0.25, 0.45, 0.25, 0.30, 1.05, 0.30);
    private static final VoxelShape FLOOR_QUAD_SE = Shapes.box(0.70, 0.45, 0.70, 0.75, 1.05, 0.75);
    private static final int[][] CARDINALS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIAGONALS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final BlockPos.MutableBlockPos SCRATCH_POS = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos SCRATCH_LAVA_POS = new BlockPos.MutableBlockPos();
    private static boolean walkToggleSprint = false;
    private static boolean backtrackUsedThisWalk = false;
    private static int backtrackReturnHoldTicks = 0;
    private static int lavaCrouchLingerTicks = 0;
    private static final Map<BlockPos, Integer> doorFailAttempts = new HashMap<>();

    private record AStarNode(BlockPos pos, double fScore) {}
    private record FailedGoal(BlockPos startAtFail, long expireTick) {}
    private record PathResult(List<BlockPos> waypoints, boolean[] gapLanding, boolean horizonPartial) {}

    private static BlockPos finalGoal = null;
    private static List<BlockPos> path = Collections.emptyList();
    private static boolean[] wpGapLanding = new boolean[0];
    private static int pathIndex = 0;
    private static double currentWpStartDist = 0.0;
    private static boolean activeHorizonPath = false;
    private static int horizonReplanAtIndex = Integer.MAX_VALUE;
    private static boolean lastWalkFailed = false;

    private static BlockPos interactingDoorPos = null;
    private static Vec3 interactingDoorAim = null;
    private static int doorAimTicks = 0;
    private static int doorInteractCooldown = 0;

    private static Vec3 progressAnchorPos = null;
    private static Vec3 netAnchorPos = null;
    private static double bestGoalDistSq = Double.MAX_VALUE;
    private static int ticksWithoutProgress = 0;
    private static int ticksWithoutNetProgress = 0;
    private static int ticksOnWaypoint = 0;
    private static int totalWalkTicks = 0;
    private static int maxWalkTicks = 160;
    private static int replanCount = 0;
    private static int softRestartPauseTicks = 0;
    private static float walkPitchTarget = 9.0f;
    private static float walkYawDrift = 0.0f;
    private static float walkPitchDrift = 0.0f;
    private static int walkSteerCoastTicks = 0;
    private static float walkSteerDeadband = 3.2f;
    private static boolean prevPressW = false, prevPressS = false, prevPressA = false, prevPressD = false;
    private static boolean sprintJumpEnabled = true;
    private static int sprintJumpSkipStrides = 0;
    private static int sprintJumpBurstLeft = 3;
    private static int sprintJumpLandDelay = 0;
    private static double arrivalStopRadius = 0.42;
    private static double sprintStopDist = 4.2;
    private static int slipFinalSettleTicks = 0;
    private static boolean iceBrakeKeysHeld = false;
    private static boolean iceBrakeShiftHeld = false;
    private static double lastIceBrakeVelX = 0.0;
    private static double lastIceBrakeVelZ = 0.0;
    private static double lastIceBrakeSpeed = -1.0;
    private static int iceBrakeSuppressTicks = 0;
    private static float smoothSlopePitchBias = 0.0f;
    private static int waterNudgeTicks = 0;
    private static int waterNudgeRestTicks = 0;
    private static boolean waterNudgeW = false, waterNudgeS = false, waterNudgeA = false, waterNudgeD = false;
    private static long currentPathNoiseSeed = 0L;
    private static int navSurfaceAirThreshold = 120;
    private static double[] wpOffsetX = new double[0];
    private static double[] wpOffsetZ = new double[0];
    private static double waterDriftX = 0.0;
    private static double waterDriftZ = 0.0;
    private static int waterDriftTicks = 0;
    private static int jumpCooldown = 0;
    private static int lipHopCountThisWp = 0;
    private static int forwardWalkTicks = 0;
    private static int sprintDelayThreshold = 5;
    private static long navTickClock = 0;
    private static final Map<BlockPos, Long> tempAvoidNodes = new HashMap<>();
    private static final Map<BlockPos, FailedGoal> failedGoals = new HashMap<>();

    private HumanNavigator() {}

    public static boolean navigateTo(ClientLevel level, LocalPlayer player, BlockPos goalFeet) {
        return navigateToInternal(level, player, goalFeet, false);
    }

    /**
     * Walks cleanly to the center of {@code goalFeet} with a tight arrival radius (0.14–0.20 blocks)
     * so directional blocks (chests, stairs, pistons, repeaters) and near-max-reach vantages
     * don't stop half a block short and miss LOS/facing checks.
     */
    public static boolean navigateToPrecise(ClientLevel level, LocalPlayer player, BlockPos goalFeet) {
        return navigateToInternal(level, player, goalFeet, true);
    }

    private static boolean navigateToInternal(ClientLevel level, LocalPlayer player, BlockPos goalFeet, boolean precise) {
        if (goalFeet == null || level == null || player == null) return false;

        BlockPos start = getPlayerFeetPos(player);
        double dist = Math.sqrt(start.distSqr(goalFeet));
        boolean longRange = dist > MAX_ASTAR_RANGE || !level.isLoaded(goalFeet);
        PathResult result = computeNativePath(level, start, goalFeet, false, longRange);
        // If a complex winding short-range walk around a farm/building hit the 3.5ms cap, retry with guided horizon A*
        if ((result == null || result.waypoints().isEmpty()) && !longRange && dist > 6.0) {
            result = computeNativePath(level, start, goalFeet, false, true);
        }
        if (result == null || result.waypoints().isEmpty()) {
            if (longRange) {
                markGoalFailed(start, goalFeet);
            }
            return false;
        }

        lastWalkFailed = false;
        HumanRhythmEngine.driftNavigationParams();
        finalGoal = goalFeet.immutable();
        path = result.waypoints();
        wpGapLanding = result.gapLanding();
        rebuildPathOffsets(level, path);
        activeHorizonPath = result.horizonPartial();
        horizonReplanAtIndex = computeHorizonReplanIndex(path, activeHorizonPath);
        pathIndex = 0;
        currentWpStartDist = !path.isEmpty() ? horizToCurrentCenter(player, path.get(0)) : 0.0;
        replanCount = 0;
        softRestartPauseTicks = 0;
        backtrackUsedThisWalk = false;
        backtrackReturnHoldTicks = 0;
        walkToggleSprint = RNG.nextDouble() < HumanRhythmEngine.getToggleSprintProb();
        interactingDoorPos = null;
        interactingDoorAim = null;
        doorAimTicks = 0;
        doorInteractCooldown = 0;
        lavaCrouchLingerTicks = 0;
        doorFailAttempts.clear();
        walkPitchTarget = 4.5f + (float) HumanRhythmEngine.nextBeta(2.0, 2.2) * 11.0f;
        walkYawDrift = HumanRhythmEngine.getWalkYawBiasDeg();
        walkPitchDrift = HumanRhythmEngine.getWalkPitchBiasDeg();
        smoothSlopePitchBias = 0.0f;
        walkSteerDeadband = 2.4f + (float) HumanRhythmEngine.nextBeta(2.0, 2.0) * 2.4f;
        walkSteerCoastTicks = 0;
        forwardWalkTicks = 0;
        sprintDelayThreshold = HumanRhythmEngine.exGaussianTicks(4.2, 0.9, 1.4, 3, 9);
        sprintJumpEnabled = RNG.nextFloat() < HumanRhythmEngine.getSprintJumpHabit();
        sprintJumpSkipStrides = 0;
        sprintJumpBurstLeft = HumanRhythmEngine.exGaussianTicks(2.8, 0.9, 1.2, 1, 7);
        sprintJumpLandDelay = HumanRhythmEngine.pinkLogNormalTicks(0.95, 0.50, 0, 2);
        arrivalStopRadius = precise
                ? (0.14 + HumanRhythmEngine.nextBeta(2.0, 2.0) * 0.06)
                : (0.34 + HumanRhythmEngine.nextBeta(2.0, 2.0) * 0.22);
        slipFinalSettleTicks = 0;
        sprintStopDist = 3.3 + HumanRhythmEngine.nextBeta(2.0, 2.0) * 1.9;
        int baseBudget = computeWalkBudgetTicks(level, start, path, activeHorizonPath);
        resetWatchdogs(player.position(), goalFeet, baseBudget);
        return true;
    }

    public static void tickClock() {
        navTickClock++;
    }

    public static boolean canAttemptLongRangeWalk(ClientLevel level, BlockPos start, BlockPos goalFeet) {
        if (level == null || start == null || goalFeet == null) return false;
        if (isGoalFailedRecently(start, goalFeet)) return false;
        if (level.isLoaded(goalFeet) && !isNavigableSpot(level, goalFeet)) return false;
        if (start.distSqr(goalFeet) <= MAX_ASTAR_RANGE * MAX_ASTAR_RANGE) {
            return computeAStarPath(level, start, goalFeet) != null;
        }

        Set<BlockPos> startPocket = floodWalkableArea(level, start, 180);
        if (!didLastFloodTimeOut() && startPocket.size() < 180 && !startPocket.contains(goalFeet)) {
            return false;
        }

        if (goalFeet.getY() > start.getY() + 2 && level.isLoaded(goalFeet)) {
            Set<BlockPos> goalBasin = floodReverseReachable(level, goalFeet, 128);
            if (goalBasin.size() < 128 && !goalBasin.contains(start)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isGoalFailedRecently(BlockPos start, BlockPos goalFeet) {
        if (failedGoals.isEmpty()) return false;
        failedGoals.entrySet().removeIf(e -> navTickClock >= e.getValue().expireTick());
        FailedGoal failed = failedGoals.get(goalFeet);
        return failed != null && start.distSqr(failed.startAtFail()) <= 36;
    }

    private static void markGoalFailed(BlockPos start, BlockPos goalFeet) {
        if (start == null || goalFeet == null) return;
        failedGoals.put(goalFeet.immutable(), new FailedGoal(start.immutable(), navTickClock + 300));
    }

    public static void clearFailedGoalMemory() {
        failedGoals.clear();
        tempAvoidNodes.clear();
    }

    public static boolean isMoving() {
        return finalGoal != null;
    }

    public static boolean didLastWalkFail() {
        return lastWalkFailed;
    }

    public static void stop(Minecraft mc) {
        finalGoal = null;
        path = Collections.emptyList();
        wpGapLanding = new boolean[0];
        pathIndex = 0;
        currentWpStartDist = 0.0;
        activeHorizonPath = false;
        horizonReplanAtIndex = Integer.MAX_VALUE;
        ticksWithoutProgress = 0;
        ticksWithoutNetProgress = 0;
        ticksOnWaypoint = 0;
        totalWalkTicks = 0;
        replanCount = 0;
        softRestartPauseTicks = 0;
        backtrackUsedThisWalk = false;
        backtrackReturnHoldTicks = 0;
        interactingDoorPos = null;
        interactingDoorAim = null;
        doorAimTicks = 0;
        doorInteractCooldown = 0;
        progressAnchorPos = null;
        netAnchorPos = null;
        bestGoalDistSq = Double.MAX_VALUE;
        lipHopCountThisWp = 0;
        forwardWalkTicks = 0;
        slipFinalSettleTicks = 0;
        releaseAllKeys(mc);
    }

    /**
     * Clean navigation soft-reset: releases movement keys and prunes expired snag/goal memory
     * while preserving still-active failures so recovery does not immediately retry dead ends.
     */
    public static void softReset(Minecraft mc) {
        tempAvoidNodes.entrySet().removeIf(e -> navTickClock >= e.getValue());
        failedGoals.entrySet().removeIf(e -> navTickClock >= e.getValue().expireTick());
        stop(mc);
        lastWalkFailed = false;
    }

    private static void abortWalk(Minecraft mc) {
        lastWalkFailed = true;
        stop(mc);
    }

    public static void releaseAllKeys(Minecraft mc) {
        prevPressW = false;
        prevPressS = false;
        prevPressA = false;
        prevPressD = false;
        waterNudgeTicks = 0;
        waterNudgeRestTicks = 0;
        iceBrakeKeysHeld = false;
        iceBrakeShiftHeld = false;
        lastIceBrakeVelX = 0.0;
        lastIceBrakeVelZ = 0.0;
        lastIceBrakeSpeed = -1.0;
        iceBrakeSuppressTicks = 0;
        if (mc == null || mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyAttack.setDown(false);
    }

    /**
     * Open-loop human swim nudges against flowing water currents (commits brief 2–5 tick key presses
     * followed by coasting rests instead of closed-loop 20 Hz velocity feedback micro-taps).
     */
    public static void holdStationInWater(Minecraft mc, LocalPlayer player, double anchorX, double anchorZ, double deadzone) {
        if (mc == null || mc.options == null || player == null) return;
        if (!player.isInWater()) {
            waterNudgeTicks = 0;
            waterNudgeRestTicks = 0;
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }
        if (waterNudgeTicks > 0) {
            waterNudgeTicks--;
            mc.options.keyUp.setDown(waterNudgeW);
            mc.options.keyDown.setDown(waterNudgeS);
            mc.options.keyLeft.setDown(waterNudgeA);
            mc.options.keyRight.setDown(waterNudgeD);
            return;
        }
        if (waterNudgeRestTicks > 0) {
            waterNudgeRestTicks--;
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }
        if (--waterDriftTicks <= 0) {
            waterDriftTicks = HumanRhythmEngine.exGaussianTicksUnpaced(15.0, 3.2, 3.8, 10, 26);
            waterDriftX = (RNG.nextDouble() * 2.0 - 1.0) * 0.26;
            waterDriftZ = (RNG.nextDouble() * 2.0 - 1.0) * 0.26;
        }
        double dx = (anchorX + waterDriftX) - player.getX();
        double dz = (anchorZ + waterDriftZ) - player.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= deadzone + 0.16) {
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
        waterNudgeW = fwd > 0.36;
        waterNudgeS = fwd < -0.36;
        waterNudgeA = strafe > 0.36;
        waterNudgeD = strafe < -0.36;
        waterNudgeTicks = HumanRhythmEngine.exGaussianTicks(3.0, 0.8, 1.0, 2, 6);
        waterNudgeRestTicks = HumanRhythmEngine.exGaussianTicks(6.2, 1.6, 2.2, 4, 12);
        mc.options.keyUp.setDown(waterNudgeW);
        mc.options.keyDown.setDown(waterNudgeS);
        mc.options.keyLeft.setDown(waterNudgeA);
        mc.options.keyRight.setDown(waterNudgeD);
    }

    public static boolean tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (finalGoal == null || player == null || level == null) {
            releaseAllKeys(mc);
            return true;
        }

        totalWalkTicks++;
        if (jumpCooldown > 0) jumpCooldown--;
        if (doorInteractCooldown > 0) doorInteractCooldown--;

        if (softRestartPauseTicks > 0) {
            releaseAllKeys(mc);
            if (--softRestartPauseTicks == 0) {
                return performSoftRecalculate(mc, level, player);
            }
            return false;
        }

        double finalHoriz = Math.hypot(finalGoal.getX() + 0.5 - player.getX(), finalGoal.getZ() + 0.5 - player.getZ());
        double finalSurfaceY = getSurfaceY(level, finalGoal);
        double finalDy = Math.abs(finalSurfaceY - player.getY());
        boolean floorWaterlogged = !level.getFluidState(finalGoal.below()).isEmpty()
                && !level.getBlockState(finalGoal.below()).getCollisionShape(level, finalGoal.below()).isEmpty();
        boolean dryGoalWhileWet = !isWaterFluid(level, finalGoal) && !floorWaterlogged && player.isInWater();
        boolean inWater = player.isInWater();
        boolean onSlipperyFloor = !inWater && isStandingOnSlipperyFloor(level, player);
        double curHorizSpeed = Math.hypot(player.getDeltaMovement().x, player.getDeltaMovement().z);
        double effectiveGoalRadius = isWaterFluid(level, finalGoal)
                ? Math.max(0.50, arrivalStopRadius + 0.14)
                : (onSlipperyFloor ? Math.max(arrivalStopRadius, 0.36) : arrivalStopRadius);
        if (!dryGoalWhileWet && finalHoriz < effectiveGoalRadius && finalDy < 0.85) {
            if (onSlipperyFloor && player.onGround() && curHorizSpeed > 0.010 && slipFinalSettleTicks < 36) {
                slipFinalSettleTicks++;
                ticksWithoutProgress = 0;
                ticksOnWaypoint = 0;
                boolean nearLedgeAtGoal = isNearLedgeOrLava(level, getPlayerFeetPos(player))
                        || isNearLedgeOrLava(level, finalGoal);
                applyIceBrakeIfSliding(mc, player, nearLedgeAtGoal, true);
                return false;
            }
            lastWalkFailed = false;
            stop(mc);
            return true;
        }
        if (dryGoalWhileWet && finalHoriz < 0.46 && player.getY() >= finalSurfaceY - 0.12 && !player.isInWater()) {
            lastWalkFailed = false;
            stop(mc);
            return true;
        }

        // Anti-oscillation settle guard on ice/packed ice/blue ice/frosted ice: actively bleed off velocity
        // and accept arrival cleanly once nearly stopped within comfortable reach (or after safety cap).
        if (onSlipperyFloor && pathIndex >= Math.max(0, path.size() - 1) && finalHoriz < 0.80 && finalDy < 0.85) {
            slipFinalSettleTicks++;
            if ((curHorizSpeed <= 0.016 && finalHoriz < 0.62 && slipFinalSettleTicks >= 6)
                    || (curHorizSpeed <= 0.020 && finalHoriz < 0.72 && slipFinalSettleTicks >= 18)
                    || slipFinalSettleTicks >= 34) {
                lastWalkFailed = false;
                stop(mc);
                return true;
            }
        } else {
            slipFinalSettleTicks = 0;
        }

        if (totalWalkTicks > maxWalkTicks && !(onSlipperyFloor && slipFinalSettleTicks > 0 && finalHoriz < 0.85)) {
            abortWalk(mc);
            return true;
        }

        // Track BOTH micro-progress (>0.28b) AND net displacement / goal-closeness (>1.15b)
        // so oscillating back-and-forth on a corner or lip can NEVER dodge stall detection!
        if (progressAnchorPos == null) {
            progressAnchorPos = player.position();
            ticksWithoutProgress = 0;
        } else {
            double dxProg = player.getX() - progressAnchorPos.x;
            double dzProg = player.getZ() - progressAnchorPos.z;
            boolean movedHoriz = (dxProg * dxProg + dzProg * dzProg) > 0.28 * 0.28;
            boolean movedVert = (player.onGround() || inWater) && Math.abs(player.getY() - progressAnchorPos.y) > 0.38;
            if (movedHoriz || movedVert) {
                progressAnchorPos = player.position();
                ticksWithoutProgress = 0;
                lipHopCountThisWp = 0;
            } else {
                ticksWithoutProgress++;
            }
        }

        double curGoalDistSq = player.position().distanceToSqr(finalGoal.getX() + 0.5, finalSurfaceY, finalGoal.getZ() + 0.5);
        if (netAnchorPos == null) {
            netAnchorPos = player.position();
            bestGoalDistSq = curGoalDistSq;
            ticksWithoutNetProgress = 0;
        } else {
            double netDistSq = player.position().distanceToSqr(netAnchorPos);
            boolean movedFar = netDistSq > 1.15 * 1.15;
            boolean closerToGoal = curGoalDistSq < Math.pow(Math.max(0.0, Math.sqrt(bestGoalDistSq) - 0.70), 2);
            if (movedFar || closerToGoal) {
                netAnchorPos = player.position();
                if (curGoalDistSq < bestGoalDistSq) bestGoalDistSq = curGoalDistSq;
                ticksWithoutNetProgress = 0;
            } else {
                ticksWithoutNetProgress++;
            }
        }

// Emergency air-supply safety with per-dive randomized breath threshold & ceiling-escape routing
        if (!player.isUnderWater() && player.getAirSupply() >= 280) {
            navSurfaceAirThreshold = HumanRhythmEngine.exGaussianTicksUnpaced(118.0, 22.0, 24.0, 80, 175);
        }
        if (player.isUnderWater() && player.getAirSupply() < navSurfaceAirThreshold) {
            BlockPos swimFeet = getPlayerFeetPos(player);
            if (!hasOpenSkySwimUp(level, swimFeet)) {
                BlockPos openCol = findOpenWaterSurfaceColumn(level, swimFeet, 8);
                if (openCol != null) {
                    steerDirectSwim(mc, player, openCol.getX() + 0.5, openCol.getZ() + 0.5);
                    boolean headroomClear = isTraversableBlock(level, swimFeet.above(2));
                    mc.options.keyJump.setDown(headroomClear && openCol.getY() >= swimFeet.getY());
                    mc.options.keyShift.setDown(false);
                    mc.options.keySprint.setDown(false);
                    ticksWithoutProgress = 0;
                    return false;
                }
            }
            float targetSurfacePitch = -18.0f + (RNG.nextFloat() * 2.0f - 1.0f) * 3.5f;
            HumanLookController.steerSmooth(player, player.getYRot(), targetSurfacePitch, 4.5f, 5.5f);
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(true);
            mc.options.keyShift.setDown(false);
            mc.options.keySprint.setDown(false);
            ticksWithoutProgress = 0;
            return false;
        }

        if (activeHorizonPath && pathIndex >= horizonReplanAtIndex && finalHoriz > 12.0) {
            if (continueHorizonPath(mc, level, player)) {
                return false;
            }
        }

        if (path.isEmpty() || pathIndex >= path.size()) {
            if (activeHorizonPath && finalHoriz > 1.8) {
                if (continueHorizonPath(mc, level, player)) {
                    return false;
                }
                if (replanCount < 1) {
                    beginSoftRestart(mc, null);
                    return false;
                }
                markGoalFailed(getPlayerFeetPos(player), finalGoal);
                abortWalk(mc);
                return true;
            }
            if (onSlipperyFloor && !dryGoalWhileWet && player.onGround()
                    && finalHoriz < 1.25 && finalDy < 0.85 && curHorizSpeed > 0.010 && slipFinalSettleTicks < 36) {
                slipFinalSettleTicks++;
                ticksWithoutProgress = 0;
                ticksOnWaypoint = 0;
                boolean nearLedgeAtGoal = isNearLedgeOrLava(level, getPlayerFeetPos(player))
                        || isNearLedgeOrLava(level, finalGoal);
                applyIceBrakeIfSliding(mc, player, nearLedgeAtGoal, true);
                return false;
            }
            lastWalkFailed = false;
            stop(mc);
            return true;
        }

        int prevIndex = pathIndex;
        if (backtrackReturnHoldTicks > 0) {
            backtrackReturnHoldTicks--;
            ticksWithoutProgress = 0;
            ticksOnWaypoint = 0;
            if (backtrackReturnHoldTicks == 0 && finalGoal != null && !activeHorizonPath && !inWater) {
                // After a brief human hesitation step-back, re-evaluate weighted route choice from live feet
                BlockPos liveFeet = getPlayerFeetPos(player);
                if (!isNearLedgeOrLava(level, liveFeet) && liveFeet.distSqr(finalGoal) >= 9) {
                    PathResult rethought = computeNativePath(level, liveFeet, finalGoal, false, false);
                    if (rethought != null && !rethought.waypoints().isEmpty()) {
                        path = rethought.waypoints();
                        wpGapLanding = rethought.gapLanding();
                        rebuildPathOffsets(level, path);
                        pathIndex = 0;
                        prevIndex = 0;
                        currentWpStartDist = horizToCurrentCenter(player, path.get(0));
                    }
                }
            }
        } else {
            while (pathIndex < path.size()) {
                BlockPos wp = path.get(pathIndex);
                double ox = pathIndex < wpOffsetX.length ? wpOffsetX[pathIndex] : 0.0;
                double oz = pathIndex < wpOffsetZ.length ? wpOffsetZ[pathIndex] : 0.0;
                double targetX = wp.getX() + 0.5 + ox;
                double targetZ = wp.getZ() + 0.5 + oz;
                double dHoriz = Math.hypot(targetX - player.getX(), targetZ - player.getZ());
                double wpSurfaceY = isClimbableSpot(level, wp) ? wp.getY() : getSurfaceY(level, wp);
                double dY = Math.abs(wpSurfaceY - player.getY());
                boolean wpDryExit = !isWaterFluid(level, wp) && inWater;
                boolean wpClosedDoor = isClosedDoorOrGate(level, wp) || isClosedDoorOrGate(level, wp.above());
                boolean hasNext = pathIndex + 1 < path.size();
                BlockPos nxt = hasNext ? path.get(pathIndex + 1) : null;
                boolean nextGap = hasNext && (pathIndex + 1) < wpGapLanding.length && wpGapLanding[pathIndex + 1];

                double advRadius = (hasNext && nextGap)
                        ? 0.35
                        : (hasNext ? 0.58 : Math.min(onSlipperyFloor ? 0.40 : 0.36, effectiveGoalRadius));
                if (hasNext) {
                    boolean isCorner = false;
                    if (pathIndex > 0) {
                        BlockPos prv = path.get(pathIndex - 1);
                        isCorner = (nxt.getX() - wp.getX()) != (wp.getX() - prv.getX())
                                || (nxt.getZ() - wp.getZ()) != (wp.getZ() - prv.getZ());
                    }
                    boolean yChange = nxt.getY() != wp.getY()
                            || Math.abs(getSurfaceY(level, nxt) - wpSurfaceY) > 0.20;
                    boolean exposedHere = isExposedOrTightTile(level, wp)
                            || isNearLedgeOrLava(level, wp)
                            || isNearLedgeOrLava(level, nxt);
                    if (exposedHere && (isCorner || yChange)) {
                        advRadius = 0.26;
                    } else if (nextGap || wpClosedDoor || isClimbableSpot(level, wp)) {
                        advRadius = 0.32;
                    } else if (yChange || exposedHere) {
                        advRadius = 0.34;
                    } else if (isCorner) {
                        advRadius = 0.62;
                    }
                }

                // While sprint-jumping over flat/continuous ground, player Y rises up to +1.25 above floor.
                // Keep advancing intermediate waypoints horizontally mid-jump so they never get stranded behind the player.
                boolean jumpAirOk = hasNext
                        && !player.onGround()
                        && !inWater
                        && !isWaterFluid(level, wp)
                        && !isClimbableSpot(level, wp)
                        && !nextGap
                        && !isNearLedgeOrLava(level, wp)
                        && player.getY() >= wpSurfaceY - 0.20
                        && player.getY() <= wpSurfaceY + 1.55;
                boolean yOk = dY < 0.85 || jumpAirOk;

                boolean passedSegment = false;
                if (hasNext && yOk && !wpClosedDoor && !wpDryExit && !nextGap
                        && !isClimbableSpot(level, wp) && !isWaterFluid(level, wp)
                        && !isExposedOrTightTile(level, wp) && !isExposedOrTightTile(level, nxt)
                        && !isNearLedgeOrLava(level, wp) && !isNearLedgeOrLava(level, nxt)
                        && Math.abs(getSurfaceY(level, nxt) - wpSurfaceY) <= 0.30
                        && dHoriz < 1.85) {
                    double nxtOx = (pathIndex + 1) < wpOffsetX.length ? wpOffsetX[pathIndex + 1] : 0.0;
                    double nxtOz = (pathIndex + 1) < wpOffsetZ.length ? wpOffsetZ[pathIndex + 1] : 0.0;
                    double sx = (nxt.getX() + 0.5 + nxtOx) - targetX;
                    double sz = (nxt.getZ() + 0.5 + nxtOz) - targetZ;
                    double segLen = Math.hypot(sx, sz);
                    boolean bendOk = true;
                    if (onSlipperyFloor && pathIndex > 0 && segLen > 0.25) {
                        BlockPos prv = path.get(pathIndex - 1);
                        double pvx = targetX - (prv.getX() + 0.5);
                        double pvz = targetZ - (prv.getZ() + 0.5);
                        if (Math.hypot(pvx, pvz) > 0.25) {
                            float prevAng = (float) Math.toDegrees(Math.atan2(pvz, pvx));
                            float nextAng = (float) Math.toDegrees(Math.atan2(sz, sx));
                            bendOk = Math.abs(Mth.wrapDegrees(nextAng - prevAng)) < 40.0f;
                        }
                    }
                    if (bendOk && segLen > 0.25) {
                        double ux = sx / segLen;
                        double uz = sz / segLen;
                        double px = player.getX() - targetX;
                        double pz = player.getZ() - targetZ;
                        double along = px * ux + pz * uz;
                        double lateral = Math.abs(px * uz - pz * ux);
                        if (along > 0.06 && lateral < 0.78) {
                            passedSegment = true;
                        }
                    }
                }

                if (wpClosedDoor) {
                    break; // Do not skip past a closed door/gate until opened
                } else if (!hasNext && onSlipperyFloor && player.onGround() && curHorizSpeed > 0.010 && slipFinalSettleTicks < 36) {
                    break; // Keep the final waypoint active while counter-braking on ice
                } else if (wpDryExit) {
                    if (dHoriz < Math.min(0.48, advRadius + 0.12) && player.getY() >= wpSurfaceY - 0.15) {
                        pathIndex++;
                    } else {
                        break;
                    }
                } else if ((dHoriz < advRadius || passedSegment) && yOk) {
                    pathIndex++;
                } else {
                    break;
                }
            }
        }
        if (pathIndex != prevIndex) {
            // Permitted safe backtrack: occasional brief human hesitation/step-back on open flat dry terrain
            if (!backtrackUsedThisWalk && !inWater && !onSlipperyFloor && player.onGround()
                    && pathIndex >= 2 && pathIndex + 3 < path.size()) {
                BlockPos stepBackWp = path.get(pathIndex - 1);
                BlockPos curAheadWp = path.get(pathIndex);
                boolean safeForBacktrack = stepBackWp.getY() == curAheadWp.getY()
                        && !(pathIndex < wpGapLanding.length && wpGapLanding[pathIndex])
                        && !isClimbableSpot(level, stepBackWp) && !isClimbableSpot(level, curAheadWp)
                        && !isWaterFluid(level, stepBackWp) && !isWaterFluid(level, curAheadWp)
                        && !isClosedDoorOrGate(level, stepBackWp) && !isClosedDoorOrGate(level, curAheadWp)
                        && !isExposedOrTightTile(level, stepBackWp) && !isExposedOrTightTile(level, curAheadWp)
                        && !isNearLedgeOrLava(level, stepBackWp) && !isNearLedgeOrLava(level, curAheadWp);
                if (safeForBacktrack && RNG.nextDouble() < HumanRhythmEngine.getBacktrackProb()) {
                    backtrackUsedThisWalk = true;
                    pathIndex = pathIndex - 1;
                    backtrackReturnHoldTicks = HumanRhythmEngine.exGaussianTicks(4.6, 1.1, 1.6, 3, 9);
                    ticksWithoutProgress = 0;
                    ticksWithoutNetProgress = 0;
                }
            }
            ticksOnWaypoint = 0;
            lipHopCountThisWp = 0;
            currentWpStartDist = (pathIndex < path.size()) ? horizToCurrentCenter(player, path.get(pathIndex)) : 0.0;
        } else {
            ticksOnWaypoint++;
        }

        if (pathIndex >= path.size()) {
            if (activeHorizonPath && finalHoriz > 1.8) {
                if (continueHorizonPath(mc, level, player)) {
                    return false;
                }
                if (replanCount < 1) {
                    beginSoftRestart(mc, null);
                    return false;
                }
                markGoalFailed(getPlayerFeetPos(player), finalGoal);
                abortWalk(mc);
                return true;
            }
            if (onSlipperyFloor && !dryGoalWhileWet && player.onGround()
                    && finalHoriz < 1.25 && finalDy < 0.85 && curHorizSpeed > 0.010 && slipFinalSettleTicks < 36) {
                slipFinalSettleTicks++;
                ticksWithoutProgress = 0;
                ticksOnWaypoint = 0;
                boolean nearLedgeAtGoal = isNearLedgeOrLava(level, getPlayerFeetPos(player))
                        || isNearLedgeOrLava(level, finalGoal);
                applyIceBrakeIfSliding(mc, player, nearLedgeAtGoal, true);
                return false;
            }
            lastWalkFailed = false;
            stop(mc);
            return true;
        }

        BlockPos currentWp = path.get(pathIndex);
        BlockPos nextWpOrNull = (pathIndex + 1 < path.size()) ? path.get(pathIndex + 1) : null;

        // Live safety re-check: abort & replan immediately if lava/hazard flowed into our active waypoint!
        if (isAnyHazardAroundFeet(level, currentWp)
                || (!isNavigableForPath(level, currentWp) && !isClimbableSpot(level, currentWp) && !isClosedDoorOrGate(level, currentWp))) {
            releaseAllKeys(mc);
            if (player.onGround()) mc.options.keyShift.setDown(true);
            if (replanCount < 2) {
                beginSoftRestart(mc, currentWp);
                return false;
            }
            abortWalk(mc);
            return true;
        }

        // Native smooth human interaction for closed wooden doors and fence gates
        BlockPos blockingDoor = findBlockingDoorOrGate(level, player, currentWp, nextWpOrNull);
        if (blockingDoor != null) {
            if (tickDoorInteraction(mc, level, player, blockingDoor)) {
                return false;
            }
        } else {
            interactingDoorPos = null;
            interactingDoorAim = null;
            doorAimTicks = 0;
        }

        int noProgressLimit = inWater ? 42 : (onSlipperyFloor ? 48 : 24);
        int waypointLimit = Math.max(inWater ? 64 : (onSlipperyFloor ? 68 : 38),
                (int) Math.ceil(currentWpStartDist * (onSlipperyFloor ? 18.0 : 14.0)) + (onSlipperyFloor ? 42 : 26));
        int netLimit = inWater ? 82 : (onSlipperyFloor ? 78 : 50);
        if (ticksWithoutProgress >= noProgressLimit
                || ticksOnWaypoint >= waypointLimit
                || ticksWithoutNetProgress >= netLimit) {
            BlockPos snagWp = path.get(pathIndex);
            if (replanCount < 2) {
                beginSoftRestart(mc, snagWp);
                return false;
            }
            if (activeHorizonPath) markGoalFailed(getPlayerFeetPos(player), finalGoal);
            abortWalk(mc);
            return true;
        }

        boolean isGapJump = pathIndex < wpGapLanding.length && wpGapLanding[pathIndex];

        double curOffX = pathIndex < wpOffsetX.length ? wpOffsetX[pathIndex] : 0.0;
        double curOffZ = pathIndex < wpOffsetZ.length ? wpOffsetZ[pathIndex] : 0.0;
        double curTargetX = currentWp.getX() + 0.5 + curOffX;
        double curTargetZ = currentWp.getZ() + 0.5 + curOffZ;
        double rawMoveDx = curTargetX - player.getX();
        double rawMoveDz = curTargetZ - player.getZ();
        double horizToWp = Math.hypot(rawMoveDx, rawMoveDz);

        double lookTargetX = curTargetX;
        double lookTargetZ = curTargetZ;
        double moveTargetX = curTargetX;
        double moveTargetZ = curTargetZ;
        BlockPos playerFeetNow = getPlayerFeetPos(player);
        boolean nearLavaNow = !inWater && (isAdjacentToLava(level, playerFeetNow)
                || isAdjacentToLava(level, currentWp)
                || (nextWpOrNull != null && isAdjacentToLava(level, nextWpOrNull)));
        boolean nearLedgeOrLavaNow = nearLavaNow || (!inWater && (isNearLedgeOrLava(level, playerFeetNow)
                || isNearLedgeOrLava(level, currentWp)
                || (nextWpOrNull != null && isNearLedgeOrLava(level, nextWpOrNull))));

        if (!isGapJump && !nearLedgeOrLavaNow && nextWpOrNull != null && horizToWp > 0.05) {
            // Multi-waypoint corridor lookahead (up to ~3.8b ahead): gaze glides naturally down paths & arcs
            double prevWpX = curTargetX;
            double prevWpZ = curTargetZ;
            BlockPos prevWpPos = currentWp;
            double horizonX = curTargetX;
            double horizonZ = curTargetZ;
            float baseDir = (float) Math.toDegrees(Math.atan2(rawMoveDz, rawMoveDx));
            double cumDist = horizToWp;
            int maxAhead = Math.min(path.size() - 1, pathIndex + 4);
            boolean firstAheadValid = false;
            double firstAheadX = curTargetX;
            double firstAheadZ = curTargetZ;
            float firstBendAngle = 999.0f;

            for (int idx = pathIndex + 1; idx <= maxAhead; idx++) {
                BlockPos aheadWp = path.get(idx);
                boolean aheadGap = idx < wpGapLanding.length && wpGapLanding[idx];
                if (aheadGap || aheadWp.getY() != prevWpPos.getY()
                        || isClimbableSpot(level, prevWpPos) || isClimbableSpot(level, aheadWp)
                        || isWaterFluid(level, prevWpPos) || isWaterFluid(level, aheadWp)
                        || isClosedDoorOrGate(level, prevWpPos) || isClosedDoorOrGate(level, aheadWp)
                        || isExposedOrTightTile(level, prevWpPos) || isExposedOrTightTile(level, aheadWp)
                        || isNearLedgeOrLava(level, aheadWp)) {
                    break;
                }
                double aOffX = idx < wpOffsetX.length ? wpOffsetX[idx] : 0.0;
                double aOffZ = idx < wpOffsetZ.length ? wpOffsetZ[idx] : 0.0;
                double ax = aheadWp.getX() + 0.5 + aOffX;
                double az = aheadWp.getZ() + 0.5 + aOffZ;
                double seg = Math.hypot(ax - prevWpX, az - prevWpZ);
                cumDist += seg;
                if (cumDist > 4.2 && idx > pathIndex + 1) break;

                float segDir = (float) Math.toDegrees(Math.atan2(az - prevWpZ, ax - prevWpX));
                float bend = Math.abs(Mth.wrapDegrees(segDir - baseDir));
                if (idx == pathIndex + 1) {
                    firstAheadX = ax;
                    firstAheadZ = az;
                    firstBendAngle = bend;
                    firstAheadValid = bend < 78.0f;
                }
                if (bend >= 78.0f) break;
                horizonX = ax;
                horizonZ = az;
                prevWpX = ax;
                prevWpZ = az;
                prevWpPos = aheadWp;
            }

            if (horizonX != curTargetX || horizonZ != curTargetZ) {
                double lookBlend = Mth.clamp((3.4 - horizToWp) / 2.6, 0.22, 0.72);
                lookTargetX = Mth.lerp(lookBlend, curTargetX, horizonX);
                lookTargetZ = Mth.lerp(lookBlend, curTargetZ, horizonZ);
            }
            if (firstAheadValid && horizToWp < 1.15 && firstBendAngle < 62.0f) {
                double moveBlend = Mth.clamp((1.15 - horizToWp) / 0.65, 0.0, 0.58) * 0.58;
                moveTargetX = Mth.lerp(moveBlend, curTargetX, firstAheadX);
                moveTargetZ = Mth.lerp(moveBlend, curTargetZ, firstAheadZ);
            }
        }

        double moveDx = moveTargetX - player.getX();
        double moveDz = moveTargetZ - player.getZ();
        double lookDx = lookTargetX - player.getX();
        double lookDz = lookTargetZ - player.getZ();
        boolean climbingNow = isClimbableSpot(level, getPlayerFeetPos(player)) || isClimbableSpot(level, currentWp);
        double wpSurfaceY = isClimbableSpot(level, currentWp) ? currentWp.getY() : getSurfaceY(level, currentWp);

        // Quick recovery if knocked/slipped off an elevated ledge mid-walk so we re-path immediately
        if (player.onGround() && !inWater && !climbingNow && wpSurfaceY - player.getY() > 2.25 && ticksOnWaypoint >= 4) {
            if (replanCount < 2) {
                beginSoftRestart(mc, currentWp);
                return false;
            }
            abortWalk(mc);
            return true;
        }

        // Vertical deadband guard: player reached horizontal center below a high step-up and stopped pressing WASD
        if (!inWater && !climbingNow && horizToWp <= 0.18 && wpSurfaceY > player.getY() + 0.58 && ticksOnWaypoint >= 6) {
            if (replanCount < 2) {
                beginSoftRestart(mc, currentWp);
                return false;
            }
            abortWalk(mc);
            return true;
        }

        // Responsive human steering with session-biased micro-drift and non-absorbing soft bounds
        float gaitWave = HumanRhythmEngine.nextPosturalWave(0.16f);
        float yawBias = HumanRhythmEngine.getWalkYawBiasDeg();
        float pitchBias = HumanRhythmEngine.getWalkPitchBiasDeg();
        walkYawDrift = HumanRhythmEngine.softBoundFloat(
                walkYawDrift + (yawBias - walkYawDrift) * 0.15f + (float) (RNG.nextGaussian() * 0.16) + gaitWave * 0.08f,
                -1.35f, 1.35f);
        walkPitchDrift = HumanRhythmEngine.softBoundFloat(
                walkPitchDrift + (pitchBias - walkPitchDrift) * 0.12f + (float) (RNG.nextGaussian() * 0.20) + gaitWave * 0.22f,
                -2.8f, 2.8f);
        float yawDiff = 0.0f;
        double stopDeadzone = Math.min(0.18, arrivalStopRadius * 0.70);
        double lookDeadzone = Math.min(0.14, stopDeadzone);
        if (horizToWp > lookDeadzone || Math.hypot(lookDx, lookDz) > lookDeadzone) {
            float lookYaw = (float) (Math.toDegrees(Math.atan2(lookDz, lookDx)) - 90.0) + walkYawDrift;
            yawDiff = Mth.wrapDegrees(lookYaw - player.getYRot());
            if (RNG.nextFloat() < 0.032f) {
                walkPitchTarget = inWater
                        ? (-3.5f + (float) HumanRhythmEngine.nextBeta(2.0, 2.0) * 12.0f)
                        : (2.5f + (float) HumanRhythmEngine.nextBeta(2.0, 2.2) * 13.0f);
            }
            // Terrain-slope pitch anticipation: real players lift gaze slightly climbing hills/stairs and dip it descending
            double aheadY = wpSurfaceY;
            if (nextWpOrNull != null && horizToWp < 2.2) {
                aheadY = (wpSurfaceY + getSurfaceY(level, nextWpOrNull)) * 0.5;
            }
            double dyAhead = aheadY - player.getY();
            float slopeTarget = 0.0f;
            if (!climbingNow && !inWater) {
                if (dyAhead > 0.42) {
                    slopeTarget = (float) -HumanRhythmEngine.softBound(dyAhead * 6.5, 2.8, 12.0);
                } else if (dyAhead < -0.45) {
                    slopeTarget = (float) HumanRhythmEngine.softBound(-dyAhead * 7.0, 3.8, 14.5);
                }
            }
            smoothSlopePitchBias = smoothSlopePitchBias * 0.84f + slopeTarget * 0.16f;

            float desiredPitch = HumanRhythmEngine.softBoundFloat(walkPitchTarget + smoothSlopePitchBias + walkPitchDrift, -32.0f, 38.0f);
            if (climbingNow) {
                if (currentWp.getY() > player.getY() + 0.35) desiredPitch = -21.0f + walkPitchDrift;
                else if (currentWp.getY() < player.getY() - 0.35) desiredPitch = 23.0f + walkPitchDrift;
            } else if (inWater) {
                if (currentWp.getY() > player.getY() + 0.6) desiredPitch = -14.0f + walkPitchDrift;
                else if (currentWp.getY() < player.getY() - 0.8 && isWaterFluid(level, currentWp.above())) {
                    desiredPitch = 20.0f + walkPitchDrift;
                }
            }
            boolean needsSteer = !HumanLookController.isActive()
                    && (climbingNow || isGapJump
                    || Math.abs(yawDiff) > walkSteerDeadband
                    || Math.abs(desiredPitch - player.getXRot()) > 9.0f
                    || --walkSteerCoastTicks <= 0);
            if (needsSteer) {
                if (Math.abs(yawDiff) <= walkSteerDeadband * 0.60f) {
                    walkSteerDeadband = 1.3f + (float) HumanRhythmEngine.nextBeta(2.0, 2.0) * 1.6f;
                    // Smooth fluid tracking with brief natural micro-coasts on straightaways
                    walkSteerCoastTicks = nearLedgeOrLavaNow
                            ? HumanRhythmEngine.exGaussianTicks(2.2, 0.6, 0.8, 2, 5)
                            : HumanRhythmEngine.exGaussianTicks(3.8, 1.0, 1.4, 2, 7);
                }
                float smooth = SleekConfig.get().aimSmoothness;
                float paceInv = (float) (1.0 / HumanRhythmEngine.softBound(HumanRhythmEngine.getPaceMultiplier(), 0.80, 1.28));
                float angleFactor = HumanRhythmEngine.softBoundFloat(3.2f + Math.abs(yawDiff) * 0.28f, 3.4f, 19.0f);
                float maxTurn = angleFactor * (1.12f - smooth * 0.34f)
                        * (float) Math.exp(RNG.nextGaussian() * 0.08) * paceInv;
                HumanLookController.steerSmooth(player, lookYaw, desiredPitch, maxTurn, 3.6f);
                yawDiff = Mth.wrapDegrees(lookYaw - player.getYRot());
            }
        }

        boolean pressW = false, pressS = false, pressA = false, pressD = false;
        float relAngle = 0.0f;
        double moveDist = Math.hypot(moveDx, moveDz);
        boolean iceBrakeShift = onSlipperyFloor && nextWpOrNull == null && horizToWp < 1.35;
        if (onSlipperyFloor && player.onGround() && !inWater && !climbingNow) {
            double vx = player.getDeltaMovement().x;
            double vz = player.getDeltaMovement().z;
            double horizSpeed = Math.hypot(vx, vz);
            if (nextWpOrNull == null) {
                double dotToward = vx * rawMoveDx + vz * rawMoveDz;
                boolean onBlueIce = isOnBlueIceFloor(level, player);
                double iceStopDist = horizSpeed * (onBlueIce ? 3.5 : 2.9) + 0.06;
                boolean overshooting = dotToward < 0.0 && horizSpeed > 0.014 && horizToWp < 2.2;
                // Only engage forward approach braking strictly above sneak-creep speed (0.042) with no
                // oversized floor radius so we never stutter brake/push/brake between 0.36 and 0.45 blocks.
                boolean approachingStop = dotToward > 0.0 && horizSpeed > 0.042 && horizToWp <= iceStopDist;
                boolean settlingNearGoal = finalHoriz < effectiveGoalRadius && horizSpeed > 0.008;
                if (overshooting || approachingStop || settlingNearGoal) {
                    if (applyIceBrakeIfSliding(mc, player, nearLedgeOrLavaNow, true)) {
                        if (settlingNearGoal) ticksWithoutProgress = 0;
                        return false;
                    }
                    iceBrakeShift = true;
                }
            } else if (horizToWp < 1.85 && horizSpeed > 0.10) {
                double toNextX = (nextWpOrNull.getX() + 0.5) - curTargetX;
                double toNextZ = (nextWpOrNull.getZ() + 0.5) - curTargetZ;
                if (Math.hypot(toNextX, toNextZ) > 0.25) {
                    float velAng = (float) Math.toDegrees(Math.atan2(vz, vx));
                    float nextAng = (float) Math.toDegrees(Math.atan2(toNextZ, toNextX));
                    if (Math.abs(Mth.wrapDegrees(nextAng - velAng)) > 48.0f) {
                        if (applyIceBrakeIfSliding(mc, player, nearLedgeOrLavaNow, false)) {
                            return false;
                        }
                    }
                }
            }
        }
        if (moveDist > stopDeadzone || horizToWp > stopDeadzone) {
            float moveYaw = (float) (Math.toDegrees(Math.atan2(moveDz, moveDx)) - 90.0);
            relAngle = Mth.wrapDegrees(moveYaw - player.getYRot());
            if (inWater) {
                double relRad = Math.toRadians(relAngle);
                double forwardComp = Math.cos(relRad);
                double strafeComp = -Math.sin(relRad);
                pressW = prevPressW ? (forwardComp > 0.22) : (forwardComp > 0.38);
                pressS = prevPressS ? (forwardComp < -0.34) : (forwardComp < -0.50);
                pressA = prevPressA ? (strafeComp > 0.26) : (strafeComp > 0.44);
                pressD = prevPressD ? (strafeComp < -0.26) : (strafeComp < -0.44);
            } else if ((nearLedgeOrLavaNow && horizToWp > 0.45 && Math.abs(relAngle) > 42.0f)
                    || (isGapJump && Math.abs(relAngle) > 22.0f)) {
                // Pause briefly ONLY on exposed narrow ledges, lava edges, or gap takeoffs
                pressW = false;
                pressS = false;
                pressA = false;
                pressD = false;
            } else if (!nearLedgeOrLavaNow && !(onSlipperyFloor && nextWpOrNull == null)
                    && horizToWp <= 1.30 && Math.abs(relAngle) > 132.0f) {
                pressS = true;
            } else {
                // Continuous corner flow: blend W + A/D strafe instead of halting dead on safe turns
                pressW = prevPressW ? (Math.abs(relAngle) < 84.0f) : (Math.abs(relAngle) < 72.0f);
                boolean allowStrafe = horizToWp <= 1.35 || Math.abs(relAngle) > 34.0f || !pressW;
                pressA = allowStrafe && (prevPressA
                        ? (relAngle < -18.0f && relAngle > -135.0f)
                        : (relAngle < -32.0f && relAngle > -132.0f));
                pressD = allowStrafe && (prevPressD
                        ? (relAngle > 18.0f && relAngle < 135.0f)
                        : (relAngle > 32.0f && relAngle < 132.0f));
                if (onSlipperyFloor && nextWpOrNull == null && Math.abs(relAngle) > 132.0f) {
                    // On final ice creep, allow gentle S backing (shift-damped) instead of stalling at 0
                    pressS = true;
                    pressW = false;
                    pressA = false;
                    pressD = false;
                    iceBrakeShift = true;
                }
                // Clean natural stop-coasting on final approach of a dry walk so we don't overshoot & backstep
                if (!onSlipperyFloor && nextWpOrNull == null && player.onGround()) {
                    double vx = player.getDeltaMovement().x;
                    double vz = player.getDeltaMovement().z;
                    double horizSpeed = Math.hypot(vx, vz);
                    double dotToward = vx * rawMoveDx + vz * rawMoveDz;
                    if (horizToWp < 0.58 && horizSpeed > 0.14 && dotToward > 0.0) {
                        pressW = false;
                        pressS = false;
                        pressA = false;
                        pressD = false;
                    }
                }
            }
        } else if (onSlipperyFloor && nextWpOrNull == null) {
            iceBrakeShift = true;
        }
        prevPressW = pressW;
        prevPressS = pressS;
        prevPressA = pressA;
        prevPressD = pressD;
        if (pressW && !pressS && !pressA && !pressD) {
            forwardWalkTicks++;
        } else {
            forwardWalkTicks = 0;
            sprintDelayThreshold = HumanRhythmEngine.exGaussianTicks(4.2, 0.9, 1.4, 3, 9);
        }

        double remainingDist = computeRemainingPathDist(player);
        boolean pressJump = false;
        boolean pressShift = false;
        boolean approachingDrop = (wpSurfaceY < player.getY() - 0.45)
                || (nextWpOrNull != null && getSurfaceY(level, nextWpOrNull) < wpSurfaceY - 0.45);
        boolean sharpTurnAhead = false;
        double turnLookDist = onSlipperyFloor ? 4.5 : 2.6;
        if (nextWpOrNull != null && horizToWp < turnLookDist) {
            float a1 = (float) Math.toDegrees(Math.atan2(rawMoveDz, rawMoveDx));
            float a2 = (float) Math.toDegrees(Math.atan2(
                    (nextWpOrNull.getZ() + 0.5) - curTargetZ,
                    (nextWpOrNull.getX() + 0.5) - curTargetX));
            sharpTurnAhead = Math.abs(Mth.wrapDegrees(a2 - a1)) > 35.0f;
            if (!sharpTurnAhead && onSlipperyFloor && pathIndex + 2 < path.size()) {
                BlockPos afterNext = path.get(pathIndex + 2);
                double dAfter = Math.hypot((afterNext.getX() + 0.5) - player.getX(), (afterNext.getZ() + 0.5) - player.getZ());
                if (dAfter < turnLookDist + 1.0) {
                    float a3 = (float) Math.toDegrees(Math.atan2(
                            (afterNext.getZ() + 0.5) - (nextWpOrNull.getZ() + 0.5),
                            (afterNext.getX() + 0.5) - (nextWpOrNull.getX() + 0.5)));
                    sharpTurnAhead = Math.abs(Mth.wrapDegrees(a3 - a2)) > 35.0f;
                }
            }
        }
        boolean sprintReady = walkToggleSprint || forwardWalkTicks >= sprintDelayThreshold || player.isSprinting();
        double effSprintStopDist = onSlipperyFloor ? Math.max(sprintStopDist, 6.5) : sprintStopDist;
        boolean safeToSprint = !inWater && !climbingNow
                && !nearLedgeOrLavaNow
                && !approachingDrop
                && !sharpTurnAhead
                && !iceBrakeShift
                && remainingDist > effSprintStopDist
                && player.getFoodData().getFoodLevel() > 6
                && !player.horizontalCollision
                && sprintReady;
        boolean twoBlockGapTakeoff = isGapJump && horizToWp > 1.85;
        boolean pressSprint = (twoBlockGapTakeoff && pressW && Math.abs(relAngle) < 18.0f)
                || (safeToSprint && pressW && !pressA && !pressD && Math.abs(relAngle) < 28.0f);

        if (inWater) {
            boolean wpIsSurfaceWater = isWaterFluid(level, currentWp) && !isWaterFluid(level, currentWp.above());
            boolean wpIsUnderwater = isWaterFluid(level, currentWp) && isWaterFluid(level, currentWp.above());
            boolean wpIsDryBank = !isWaterFluid(level, currentWp);
            BlockPos playerFeetBlock = getPlayerFeetPos(player);
            boolean inFlowingCurrent = isWaterFluid(level, playerFeetBlock) && !level.getFluidState(playerFeetBlock).isSource();

            if (wpIsDryBank && wpSurfaceY > player.getY() + 0.15) {
                pressJump = true;
            } else if (wpSurfaceY > player.getY() + 0.22) {
                pressJump = true;
            } else if (wpIsSurfaceWater) {
                boolean needFloat = player.isUnderWater()
                        || (!player.onGround() && player.getY() < currentWp.getY() + 0.22)
                        || player.horizontalCollision
                        || (inFlowingCurrent && player.onGround() && ticksWithoutProgress > 6);
                pressJump = needFloat;
            } else if (wpIsUnderwater) {
                if (player.getY() < currentWp.getY() - 0.15) {
                    pressJump = true;
                } else if (player.getY() > currentWp.getY() + 0.65 && player.getAirSupply() > 160) {
                    pressShift = true;
                }
            } else if (player.isUnderWater() || player.horizontalCollision) {
                pressJump = true;
            }
        } else if (climbingNow) {
            if (currentWp.getY() > player.getY() - 0.12) {
                pressJump = true;
            } else if (currentWp.getY() < player.getY() - 0.45 && (navTickClock % 6) < 2) {
                pressShift = true;
            }
            pressSprint = false;
        } else {
            boolean anyHorizMoveKey = pressW || pressS || pressA || pressD;
            boolean needsStepUp = wpSurfaceY > player.getY() + 0.58;
            double stepJumpRange = nearLavaNow ? 0.88 : (nearLedgeOrLavaNow ? 0.96 : (player.isSprinting() ? 1.30 : 1.18));
            boolean hasJumpHeadroom = isTraversableBlock(level, getPlayerFeetPos(player).above(2));
            boolean lipRecoveryHop = anyHorizMoveKey && hasJumpHeadroom && lipHopCountThisWp < 3
                    && ((player.horizontalCollision && ticksWithoutProgress >= 4)
                    || (!nearLedgeOrLavaNow && !iceBrakeShift && !onSlipperyFloor && ticksWithoutProgress >= 10 && ticksWithoutProgress % 8 == 2));
            boolean gapTakeoff = isGapJump && anyHorizMoveKey && Math.abs(relAngle) < 22.0f
                    && ((horizToWp <= 1.72 && horizToWp >= 0.85)
                    || (horizToWp <= 2.78 && horizToWp >= 1.82));
            double horizSpeedSq = player.getDeltaMovement().x * player.getDeltaMovement().x
                    + player.getDeltaMovement().z * player.getDeltaMovement().z;
            boolean flatSprintJump = !isGapJump
                    && !nearLedgeOrLavaNow
                    && !approachingDrop
                    && !onSlipperyFloor
                    && sprintJumpEnabled
                    && pressSprint
                    && player.isSprinting()
                    && horizSpeedSq >= 0.19 * 0.19
                    && pressW && !pressA && !pressD
                    && Math.abs(yawDiff) < 12.0f
                    && Math.abs(relAngle) < 16.0f
                    && remainingDist > 7.5
                    && hasClearFlatRunwayAhead(level, player, currentWp, nextWpOrNull, lookTargetX, lookTargetZ);
            boolean allowStepJump = anyHorizMoveKey
                    && needsStepUp
                    && (horizToWp < stepJumpRange || player.horizontalCollision)
                    && (!nearLavaNow || horizSpeedSq <= 0.14 * 0.14);
            if ((gapTakeoff || allowStepJump || lipRecoveryHop)
                    && player.onGround() && jumpCooldown == 0) {
                pressJump = true;
                if (lipRecoveryHop && !allowStepJump && !gapTakeoff) {
                    lipHopCountThisWp++;
                }
                jumpCooldown = HumanRhythmEngine.exGaussianTicks(6.6, 1.0, 1.3, 5, 11);
            } else if (flatSprintJump && player.onGround() && jumpCooldown == 0) {
                if (sprintJumpSkipStrides > 0) {
                    sprintJumpSkipStrides--;
                    jumpCooldown = HumanRhythmEngine.exGaussianTicks(8.8, 1.8, 2.5, 6, 17);
                } else if (sprintJumpLandDelay > 0) {
                    sprintJumpLandDelay--;
                } else {
                    pressJump = true;
                    jumpCooldown = HumanRhythmEngine.exGaussianTicks(9.4, 0.9, 1.1, 8, 14);
                    sprintJumpLandDelay = RNG.nextFloat() < 0.30f ? 0 : HumanRhythmEngine.exGaussianTicks(1.7, 0.55, 0.7, 1, 4); // Varied ground contact between hops
                    if (--sprintJumpBurstLeft <= 0) {
                        sprintJumpBurstLeft = HumanRhythmEngine.exGaussianTicks(2.8, 0.9, 1.3, 1, 7);
                        sprintJumpSkipStrides = HumanRhythmEngine.exGaussianTicks(2.6, 0.9, 1.5, 1, 7); // Organic flat-running rest between bursts
                    }
                }
            }

            // Anti-overshoot when jumping onto a rim block adjacent to lava: release movement once above rim height!
            if (nearLavaNow && !player.onGround() && horizToWp < 0.48 && player.getY() >= wpSurfaceY - 0.08) {
                pressW = false;
                pressS = false;
                pressA = false;
                pressD = false;
                pressSprint = false;
            }

            // Real-time predictive ledge & lava edge-brake: engages vanilla sneak (edge-clipping) before
            // momentum or steering drift can carry the player onto an unplanned >3b drop or hazard!
            boolean isPlannedDropNow = wpSurfaceY < player.getY() - 0.45 && horizToWp < 1.35;
            if (nearLavaNow && player.onGround() && !isGapJump && !needsStepUp && !isPlannedDropNow) {
                pressShift = true;
                pressSprint = false;
                lavaCrouchLingerTicks = HumanRhythmEngine.exGaussianTicks(3.6, 1.1, 1.4, 2, 8);
            } else if (lavaCrouchLingerTicks > 0 && player.onGround() && !isGapJump && !needsStepUp && !isPlannedDropNow) {
                lavaCrouchLingerTicks--;
                pressShift = true;
                pressSprint = false;
            } else {
                lavaCrouchLingerTicks = 0;
            }
            if (player.onGround() && !isGapJump && (nearLedgeOrLavaNow || isPlannedDropNow)) {
                double vx = player.getDeltaMovement().x;
                double vz = player.getDeltaMovement().z;
                double horizSpeed = Math.hypot(vx, vz);

                if (isPlannedDropNow) {
                    // Slow down before stepping off a planned drop if a sheer cliff or lava sits right beyond the landing tile
                    int stepX = Integer.compare(currentWp.getX(), playerFeetNow.getX());
                    int stepZ = Integer.compare(currentWp.getZ(), playerFeetNow.getZ());
                    BlockPos beyondLanding = currentWp.offset(stepX, 0, stepZ);
                    boolean dangerBeyond = (stepX != 0 || stepZ != 0)
                            && (!hasSafeDropFloor(level, beyondLanding, 3) || isAnyHazardAroundFeet(level, beyondLanding));
                    if (dangerBeyond && horizSpeed > 0.13) {
                        pressW = false;
                        pressS = false;
                        pressA = false;
                        pressD = false;
                        pressSprint = false;
                        pressJump = false;
                        pressShift = true;
                    }
                } else if (!needsStepUp) {
                    double dirX = moveDist > 0.05 ? (moveDx / moveDist) : 0.0;
                    double dirZ = moveDist > 0.05 ? (moveDz / moveDist) : 0.0;
                    double leadX = vx * 2.6 + (horizSpeed > 0.04 ? (vx / horizSpeed) * 0.28 : dirX * 0.32);
                    double leadZ = vz * 2.6 + (horizSpeed > 0.04 ? (vz / horizSpeed) * 0.28 : dirZ * 0.32);
                    BlockPos projFeet = new BlockPos(
                            Mth.floor(player.getX() + leadX),
                            Mth.floor(player.getY() + 0.15),
                            Mth.floor(player.getZ() + leadZ));
                    boolean offPlannedPath = !projFeet.equals(playerFeetNow)
                            && !projFeet.equals(currentWp)
                            && (nextWpOrNull == null || !projFeet.equals(nextWpOrNull));
                    if (offPlannedPath && (!hasSafeDropFloor(level, projFeet, 3) || isAnyHazardAroundFeet(level, projFeet))) {
                        pressShift = true;
                        pressSprint = false;
                        pressJump = false;
                        if (vx * (projFeet.getX() + 0.5 - player.getX()) + vz * (projFeet.getZ() + 0.5 - player.getZ()) > 0.01) {
                            pressW = false;
                            pressS = false;
                            pressA = false;
                            pressD = false;
                        }
                    }
                }
            }
        }

        if (iceBrakeShift && !inWater && !climbingNow) {
            pressShift = true;
            pressSprint = false;
        }
        mc.options.keyUp.setDown(pressW);
        mc.options.keyDown.setDown(pressS);
        mc.options.keyLeft.setDown(pressA);
        mc.options.keyRight.setDown(pressD);
        mc.options.keyJump.setDown(pressJump);
        mc.options.keyShift.setDown(pressShift);
        mc.options.keySprint.setDown(pressSprint);

        return false;
    }

    private static int computeHorizonReplanIndex(List<BlockPos> waypoints, boolean horizonPartial) {
        if (!horizonPartial || waypoints == null || waypoints.isEmpty()) return Integer.MAX_VALUE;
        if (waypoints.size() <= 2) return Math.max(0, waypoints.size() - 1);
        return Math.max(1, Math.min(waypoints.size() - 2, (int) Math.round(waypoints.size() * 0.70)));
    }

    private static double computeRemainingPathDist(LocalPlayer player) {
        if (path == null || path.isEmpty() || pathIndex >= path.size()) return 0.0;
        BlockPos first = path.get(pathIndex);
        double sum = Math.hypot((first.getX() + 0.5) - player.getX(), (first.getZ() + 0.5) - player.getZ());
        for (int i = pathIndex; i + 1 < path.size(); i++) {
            BlockPos a = path.get(i);
            BlockPos b = path.get(i + 1);
            sum += Math.hypot(b.getX() - a.getX(), b.getZ() - a.getZ());
        }
        return sum;
    }

    private static boolean hasClearFlatRunwayAhead(ClientLevel level, LocalPlayer player, BlockPos currentWp,
                                                   BlockPos nextWpOrNull, double targetX, double targetZ) {
        double dx = targetX - player.getX();
        double dz = targetZ - player.getZ();
        double len = Math.hypot(dx, dz);
        if (len < 0.5) return false;
        double ux = dx / len;
        double uz = dz / len;

        // If approaching an upcoming bend within the jump distance, confirm next leg stays flat and nearly straight
        if (len < 6.0) {
            if (nextWpOrNull == null || nextWpOrNull.getY() != currentWp.getY()) return false;
            double nx = (nextWpOrNull.getX() + 0.5) - (currentWp.getX() + 0.5);
            double nz = (nextWpOrNull.getZ() + 0.5) - (currentWp.getZ() + 0.5);
            if (Math.hypot(nx, nz) < 0.5) return false;
            float a1 = (float) Math.toDegrees(Math.atan2(dz, dx));
            float a2 = (float) Math.toDegrees(Math.atan2(nz, nx));
            if (Math.abs(Mth.wrapDegrees(a2 - a1)) > 22.0f) return false;
        }

        int baseY = currentWp.getY();
        double baseSurfaceY = getSurfaceY(level, currentWp);
        double sideX = -uz;
        double sideZ = ux;

        for (double dist = 0.5; dist <= 6.0; dist += 0.5) {
            double sx = player.getX() + ux * dist;
            double sz = player.getZ() + uz * dist;
            for (int ox = -1; ox <= 1; ox += 2) {
                for (int oz = -1; oz <= 1; oz += 2) {
                    BlockPos pos = new BlockPos(Mth.floor(sx + ox * 0.42), baseY, Mth.floor(sz + oz * 0.42));
                    if (!level.isLoaded(pos)
                            || !isPathDryWalkableSpot(level, pos)
                            || Math.abs(getSurfaceY(level, pos) - baseSurfaceY) > 0.08
                            || !isTraversableBlock(level, pos.above(2))
                            || isWaterFluid(level, pos)
                            || isClimbableSpot(level, pos)
                            || isHandOpenableDoorOrGate(level.getBlockState(pos))
                            || isHandOpenableDoorOrGate(level.getBlockState(pos.above()))) {
                        return false;
                    }
                }
            }
            for (int side = -1; side <= 1; side += 2) {
                BlockPos margin = new BlockPos(Mth.floor(sx + sideX * side * 0.95), baseY, Mth.floor(sz + sideZ * side * 0.95));
                if (!level.isLoaded(margin) || !hasSafeDropFloor(level, margin, 2)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static int computeWalkBudgetTicks(ClientLevel level, BlockPos start, List<BlockPos> waypoints, boolean horizonPartial) {
        if (waypoints == null || waypoints.isEmpty()) return 120;
        double len = 0.0;
        int waterWps = 0;
        BlockPos prev = start;
        for (BlockPos wp : waypoints) {
            if (prev != null) {
                len += Math.sqrt(prev.distSqr(wp));
            }
            if (isWaterFluid(level, wp)) waterWps++;
            prev = wp;
        }
        int budget = Math.max(95, (int) Math.ceil(len * 18.0) + waypoints.size() * 10 + waterWps * 22 + (horizonPartial ? 320 : 0));
        return Math.min(3600, budget);
    }

    private static boolean continueHorizonPath(Minecraft mc, ClientLevel level, LocalPlayer player) {
        if (finalGoal == null) return false;
        BlockPos liveStart = getPlayerFeetPos(player);
        PathResult cont = computeNativePath(level, liveStart, finalGoal, false, true);
        if (cont == null || cont.waypoints().isEmpty()) return false;
        path = cont.waypoints();
        wpGapLanding = cont.gapLanding();
        rebuildPathOffsets(level, path);
        pathIndex = (path.size() > 1 && path.get(0).equals(liveStart)) ? 1 : 0;
        currentWpStartDist = (pathIndex < path.size()) ? horizToCurrentCenter(player, path.get(pathIndex)) : 0.0;
        activeHorizonPath = cont.horizonPartial();
        horizonReplanAtIndex = computeHorizonReplanIndex(path, activeHorizonPath);
        ticksOnWaypoint = 0;
        ticksWithoutProgress = 0;
        maxWalkTicks = totalWalkTicks + computeWalkBudgetTicks(level, liveStart, path, activeHorizonPath);
        return true;
    }

    private static BlockPos findBlockingDoorOrGate(ClientLevel level, LocalPlayer player, BlockPos currentWp, BlockPos nextWp) {
        BlockPos feet = getPlayerFeetPos(player);
        BlockPos[] checks = {
                feet, feet.above(),
                currentWp, currentWp.above(),
                nextWp, nextWp != null ? nextWp.above() : null
        };
        Vec3 eye = player.getEyePosition();
        for (BlockPos p : checks) {
            if (p == null) continue;
            if (isClosedDoorOrGate(level, p) && eye.distanceToSqr(Vec3.atCenterOf(p)) <= 2.9 * 2.9) {
                return p;
            }
        }
        return null;
    }

    private static boolean tickDoorInteraction(Minecraft mc, ClientLevel level, LocalPlayer player, BlockPos doorPos) {
        if (doorInteractCooldown > 0) {
            releaseAllKeys(mc);
            ticksWithoutProgress = 0;
            ticksOnWaypoint = 0;
            return true;
        }
        if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(doorPos)) <= 2.0 * 2.0) {
            releaseAllKeys(mc);
        }

        if (interactingDoorPos == null || !isSameDoorOrGate(level, interactingDoorPos, doorPos)) {
            interactingDoorPos = doorPos.immutable();
            BlockState st = level.getBlockState(doorPos);
            BlockPos aimBlock = (st.getBlock() instanceof DoorBlock && isClosedDoorOrGate(level, doorPos.above()))
                    ? doorPos.above()
                    : doorPos;
            double aimY = aimBlock.getY() + (st.getBlock() instanceof DoorBlock ? 0.35 + RNG.nextDouble() * 0.25 : 0.45 + RNG.nextDouble() * 0.20);
            interactingDoorAim = new Vec3(
                    aimBlock.getX() + 0.5 + (RNG.nextDouble() - 0.5) * 0.18,
                    aimY,
                    aimBlock.getZ() + 0.5 + (RNG.nextDouble() - 0.5) * 0.18
            );
            doorAimTicks = 0;
            HumanLookController.aimAt(interactingDoorAim);
        } else {
            doorAimTicks++;
            if (doorAimTicks == 16) {
                BlockState st = level.getBlockState(doorPos);
                interactingDoorAim = new Vec3(
                        doorPos.getX() + 0.5,
                        doorPos.getY() + (st.getBlock() instanceof DoorBlock ? 0.55 : 0.50),
                        doorPos.getZ() + 0.5
                );
                HumanLookController.aimAt(interactingDoorAim);
            }
        }

        HumanLookController.tick(player);
        ticksWithoutProgress = 0;
        ticksOnWaypoint = 0;

        int doorAimTimeout = Math.max(24, HumanLookController.getPlannedSwingTicks() + 5);
        boolean doorAimReady = HumanLookController.isFullySettled(2.5f)
                || HumanLookController.isClickWindowReady(2.5f)
                || (!HumanLookController.isSwingInProgress() && doorAimTicks > doorAimTimeout);
        if (doorAimReady) {
            // Avoid accidentally pouring water/lava against a doorframe if the door already opened server-side under lag
            Item held = player.getMainHandItem().getItem();
            if (held == Items.WATER_BUCKET || held == Items.LAVA_BUCKET || held == Items.BUCKET) {
                Inventory inv = player.getInventory();
                int safeSlot = -1;
                for (int s = 0; s < 9; s++) {
                    Item it = inv.getItem(s).getItem();
                    if (it != Items.WATER_BUCKET && it != Items.LAVA_BUCKET && it != Items.BUCKET) {
                        safeSlot = s;
                        break;
                    }
                }
                if (safeSlot >= 0 && inv.getSelectedSlot() != safeSlot) {
                    if (!HumanHotbarController.stepTowardSlot(player, safeSlot)) return true;
                }
            }
            if (mc.hitResult instanceof BlockHitResult bhr
                    && bhr.getType() == HitResult.Type.BLOCK
                    && isSameDoorOrGate(level, doorPos, bhr.getBlockPos())
                    && ReachCheck.isLiveHitWithinReach(player, level, bhr, false)) {
                releaseAllKeys(mc);
                boolean allowDoorFlow = SleekConfig.get().naturalFlowPlacement;
                if (player.isInWater() || StationaryGate.isPlacementReady(player, false, allowDoorFlow)) {
                    HumanPlacer.performLegitUseItemOn(mc, player, bhr, false, false, ClickArbiter.Source.NAVIGATOR);
                    doorInteractCooldown = HumanRhythmEngine.exGaussianTicks(6.4, 1.2, 1.6, 5, 11);
                    interactingDoorPos = null;
                    interactingDoorAim = null;
                    doorAimTicks = 0;
                    return true;
                }
                if (!player.isInWater()) {
                    applyIceBrakeIfSliding(mc, player, false, false);
                }
                return true;
            }
            if (doorAimTicks > 30) {
                int fails = doorFailAttempts.merge(doorPos.immutable(), 1, Integer::sum);
                interactingDoorPos = null;
                interactingDoorAim = null;
                doorAimTicks = 0;
                if (fails >= 2) {
                    tempAvoidNodes.put(doorPos.immutable(), navTickClock + 240);
                    if (replanCount < 2) {
                        beginSoftRestart(mc, doorPos);
                        return true;
                    }
                }
                return false;
            }
        }
        return true;
    }

    /**
     * Generates spatially correlated, session-biased waypoint perturbations in world blocks.
     * Perturbation amplitude and lateral lane preference are drawn per session (and drift in-session),
     * compressed smoothly via tanh softBound so open waypoints vary naturally without touching hazards.
     */
    private static void rebuildPathOffsets(ClientLevel level, List<BlockPos> waypoints) {
        int n = waypoints.size();
        wpOffsetX = new double[n];
        wpOffsetZ = new double[n];
        double perturbScale = HumanRhythmEngine.getWaypointPerturbScale();
        double lateralBias = HumanRhythmEngine.getWaypointLateralBias();
        double prevOx = 0.0;
        double prevOz = 0.0;
        for (int i = 0; i < n; i++) {
            BlockPos wp = waypoints.get(i);
            boolean isEnd = (i == 0 || i == n - 1);
            boolean tight = isEnd
                    || isClimbableSpot(level, wp)
                    || isHandOpenableDoorOrGate(level.getBlockState(wp))
                    || isHandOpenableDoorOrGate(level.getBlockState(wp.above()))
                    || isExposedOrTightTile(level, wp)
                    || isNearLedgeOrLava(level, wp);
            if (tight) {
                wpOffsetX[i] = 0.0;
                wpOffsetZ[i] = 0.0;
                prevOx *= 0.3;
                prevOz *= 0.3;
            } else {
                // Project per-session lateral lane bias perpendicular to local segment heading
                BlockPos prevWp = waypoints.get(i - 1);
                BlockPos nextWp = waypoints.get(i + 1);
                double hx = nextWp.getX() - prevWp.getX();
                double hz = nextWp.getZ() - prevWp.getZ();
                double hLen = Math.hypot(hx, hz);
                double perpX = hLen > 1.0e-3 ? (-hz / hLen) : 1.0;
                double perpZ = hLen > 1.0e-3 ? (hx / hLen) : 0.0;

                double rawX = prevOx * 0.42 + (lateralBias * perpX + RNG.nextGaussian() * perturbScale * 0.65) * 0.58;
                double rawZ = prevOz * 0.42 + (lateralBias * perpZ + RNG.nextGaussian() * perturbScale * 0.65) * 0.58;
                double maxOff = Math.min(0.24, Math.max(0.11, perturbScale * 1.55));
                wpOffsetX[i] = HumanRhythmEngine.softBound(rawX, -maxOff, maxOff);
                wpOffsetZ[i] = HumanRhythmEngine.softBound(rawZ, -maxOff, maxOff);
                prevOx = wpOffsetX[i];
                prevOz = wpOffsetZ[i];
            }
        }
    }

    private static double horizToCurrentCenter(LocalPlayer player, BlockPos wp) {
        return Math.hypot((wp.getX() + 0.5) - player.getX(), (wp.getZ() + 0.5) - player.getZ());
    }

    private static void beginSoftRestart(Minecraft mc, BlockPos snagWp) {
        replanCount++;
        releaseAllKeys(mc);
        tempAvoidNodes.entrySet().removeIf(e -> navTickClock >= e.getValue());
        if (snagWp != null && !snagWp.equals(finalGoal)) {
            tempAvoidNodes.put(snagWp.immutable(), navTickClock + 200);
        }
        interactingDoorPos = null;
        interactingDoorAim = null;
        doorAimTicks = 0;
        ticksWithoutProgress = 0;
        ticksWithoutNetProgress = 0;
        ticksOnWaypoint = 0;
        lipHopCountThisWp = 0;
        slipFinalSettleTicks = 0;
        progressAnchorPos = null;
        netAnchorPos = null;
        softRestartPauseTicks = 3;
        forwardWalkTicks = 0;
        SleekClient.debugLog("[Sleek] Walk stalled — soft-restarting native pathfinding (#{} -> {})",
                replanCount, finalGoal != null ? finalGoal.toShortString() : "none");
    }

    private static boolean performSoftRecalculate(Minecraft mc, ClientLevel level, LocalPlayer player) {
        if (finalGoal == null) return true;
        BlockPos liveStart = getPlayerFeetPos(player);
        double dist = Math.sqrt(liveStart.distSqr(finalGoal));
        boolean longRange = dist > MAX_ASTAR_RANGE || !level.isLoaded(finalGoal);
        boolean avoidDiagonals = (replanCount >= 2);
        PathResult freshRes = computeNativePath(level, liveStart, finalGoal, avoidDiagonals, longRange);
        if ((freshRes == null || freshRes.waypoints().isEmpty()) && avoidDiagonals) {
            freshRes = computeNativePath(level, liveStart, finalGoal, false, longRange);
        }
        if (freshRes != null && !freshRes.waypoints().isEmpty()) {
            path = freshRes.waypoints();
            wpGapLanding = freshRes.gapLanding();
            rebuildPathOffsets(level, path);
            activeHorizonPath = freshRes.horizonPartial();
            horizonReplanAtIndex = computeHorizonReplanIndex(path, activeHorizonPath);
            pathIndex = 0;
            currentWpStartDist = !path.isEmpty() ? horizToCurrentCenter(player, path.get(0)) : 0.0;
            progressAnchorPos = player.position();
            netAnchorPos = player.position();
            bestGoalDistSq = player.position().distanceToSqr(finalGoal.getX() + 0.5, getSurfaceY(level, finalGoal), finalGoal.getZ() + 0.5);
            ticksWithoutProgress = 0;
            ticksWithoutNetProgress = 0;
            ticksOnWaypoint = 0;
            slipFinalSettleTicks = 0;
            maxWalkTicks = totalWalkTicks + computeWalkBudgetTicks(level, liveStart, path, activeHorizonPath);
            return false;
        }

        if (longRange) markGoalFailed(liveStart, finalGoal);
        abortWalk(mc);
        return true;
    }

    private static void resetWatchdogs(Vec3 startPos, BlockPos goal, int maxTicks) {
        progressAnchorPos = startPos;
        netAnchorPos = startPos;
        bestGoalDistSq = goal != null ? startPos.distanceToSqr(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5) : Double.MAX_VALUE;
        ticksWithoutProgress = 0;
        ticksWithoutNetProgress = 0;
        ticksOnWaypoint = 0;
        totalWalkTicks = 0;
        maxWalkTicks = maxTicks;
    }

    public static BlockPos getPlayerFeetPos(LocalPlayer player) {
        if (player.isInWater()) {
            BlockPos low = BlockPos.containing(player.getX(), player.getY() + 0.15, player.getZ());
            if (player.level() instanceof ClientLevel cl
                    && isWaterFluid(cl, low)
                    && cl.getBlockState(low).getCollisionShape(cl, low).isEmpty()) {
                return low;
            }
        }
        BlockPos pos = BlockPos.containing(player.getX(), player.getY() + 0.55, player.getZ());
        if (player.onGround() && player.level() instanceof ClientLevel cl && !hasSolidWalkableFloor(cl, pos)) {
            BlockPos best = pos;
            double bestDistSq = 0.85 * 0.85;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    BlockPos cand = pos.offset(dx, 0, dz);
                    if (hasSolidWalkableFloor(cl, cand) && isPassableBlock(cl, cand.above())) {
                        double cx = cand.getX() + 0.5 - player.getX();
                        double cz = cand.getZ() + 0.5 - player.getZ();
                        double dSq = cx * cx + cz * cz;
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            best = cand;
                        }
                    }
                }
            }
            return best;
        }
        return pos;
    }

    public static double getSurfaceY(ClientLevel level, BlockPos feetPos) {
        BlockState feetState = level.getBlockState(feetPos);
        if (!feetState.isAir() && !isWaterFluid(level, feetPos) && !feetState.is(Blocks.SCAFFOLDING)) {
            VoxelShape feetShape = feetState.getCollisionShape(level, feetPos);
            if (!feetShape.isEmpty()) {
                if (feetShape == Shapes.block()) return feetPos.getY() + 1.0;
                double maxFeetY = feetShape.max(Direction.Axis.Y);
                if (maxFeetY > 0.0 && maxFeetY <= 0.38) {
                    return feetPos.getY() + maxFeetY;
                }
            }
        }
        BlockPos floor = feetPos.below();
        BlockState floorState = level.getBlockState(floor);
        if (floorState.isAir()) return feetPos.getY();
        VoxelShape shape = floorState.getCollisionShape(level, floor);
        if (shape.isEmpty()) return feetPos.getY();
        if (shape == Shapes.block()) return floor.getY() + 1.0;
        VoxelShape center = Shapes.join(shape, CENTER_SURFACE_PROBE, BooleanOp.AND);
        if (!center.isEmpty()) {
            return floor.getY() + center.max(Direction.Axis.Y);
        }
        return floor.getY() + shape.max(Direction.Axis.Y);
    }

    public static List<BlockPos> computeAStarPath(ClientLevel level, BlockPos start, BlockPos goal) {
        return computeAStarPath(level, start, goal, false);
    }

    public static List<BlockPos> computeAStarPath(ClientLevel level, BlockPos start, BlockPos goal, boolean avoidDiagonals) {
        PathResult res = computeNativePath(level, start, goal, avoidDiagonals, false);
        return res != null && !res.horizonPartial() ? res.waypoints() : null;
    }

    /**
     * Weighted multi-candidate route planner: computes a primary safe A* route and, when time budget
     * allows on non-trivial dry walks, explores up to 2 diverse alternate corridors via soft interior
     * discouragement & varied wall-clearance weights, then picks proportionally via Boltzmann weights
     * controlled by per-session drifting route temperature.
     */
    private static PathResult computeNativePath(ClientLevel level, BlockPos start, BlockPos goal,
                                                boolean avoidDiagonals, boolean allowLongHorizon) {
        if (start.equals(goal)) return new PathResult(List.of(goal), new boolean[]{false}, false);
        if (level.isLoaded(goal) && !isNavigableForPath(level, goal) && !isClimbableSpot(level, goal)) {
            return null;
        }
        if (!tempAvoidNodes.isEmpty()) {
            tempAvoidNodes.entrySet().removeIf(e -> navTickClock >= e.getValue());
        }

        final long totalDeadlineNs = System.nanoTime() + (allowLongHorizon ? LONG_ASTAR_BUDGET_NS : SHORT_ASTAR_BUDGET_NS);
        PathResult primary = computeSingleAStarCandidate(
                level, start, goal, avoidDiagonals, allowLongHorizon, Collections.emptySet(), 1.0, totalDeadlineNs);
        if (primary == null || primary.waypoints().isEmpty() || allowLongHorizon || start.distSqr(goal) < 16) {
            return primary;
        }

        List<PathResult> candidates = new ArrayList<>(3);
        candidates.add(primary);
        Set<BlockPos> discouraged = new HashSet<>();
        addInteriorWaypoints(primary.waypoints(), discouraged);

        long now = System.nanoTime();
        if (totalDeadlineNs - now > 1_100_000L && !discouraged.isEmpty()) {
            PathResult alt1 = computeSingleAStarCandidate(
                    level, start, goal, avoidDiagonals, false, discouraged, 1.35, totalDeadlineNs);
            if (alt1 != null && !alt1.waypoints().isEmpty() && !alt1.waypoints().equals(primary.waypoints())) {
                candidates.add(alt1);
                addInteriorWaypoints(alt1.waypoints(), discouraged);
            }
        }
        now = System.nanoTime();
        if (totalDeadlineNs - now > 700_000L && !discouraged.isEmpty()) {
            PathResult alt2 = computeSingleAStarCandidate(
                    level, start, goal, avoidDiagonals, false, discouraged, 0.72, totalDeadlineNs);
            if (alt2 != null && !alt2.waypoints().isEmpty()) {
                boolean dup = false;
                for (PathResult existing : candidates) {
                    if (existing.waypoints().equals(alt2.waypoints())) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) candidates.add(alt2);
            }
        }

        if (candidates.size() == 1) {
            return primary;
        }

        // Boltzmann / softmax weighted route choice using per-session drifting temperature
        double[] costs = new double[candidates.size()];
        double minCost = Double.MAX_VALUE;
        for (int i = 0; i < candidates.size(); i++) {
            costs[i] = evaluateRouteCost(start, candidates.get(i).waypoints());
            if (costs[i] < minCost) minCost = costs[i];
        }
        double temp = Math.max(0.15, HumanRhythmEngine.getRouteWeightTemp() * Math.max(1.0, minCost * 0.14));
        double[] weights = new double[candidates.size()];
        double weightSum = 0.0;
        for (int i = 0; i < candidates.size(); i++) {
            double excess = costs[i] - minCost;
            // Reject wildly expensive detours (> 1.45x optimal) while weighting comparable corridors smoothly
            weights[i] = (costs[i] <= minCost * 1.45) ? Math.exp(-excess / temp) : 0.0;
            weightSum += weights[i];
        }
        if (weightSum <= 1.0e-9) return primary;
        double pick = RNG.nextDouble() * weightSum;
        double acc = 0.0;
        for (int i = 0; i < candidates.size(); i++) {
            acc += weights[i];
            if (pick <= acc) {
                return candidates.get(i);
            }
        }
        return primary;
    }

    private static void addInteriorWaypoints(List<BlockPos> wps, Set<BlockPos> out) {
        int n = wps.size();
        for (int i = 1; i < n - 1; i++) {
            out.add(wps.get(i));
        }
    }

    private static double evaluateRouteCost(BlockPos start, List<BlockPos> wps) {
        double cost = 0.0;
        BlockPos prev = start;
        double prevDx = 0.0, prevDz = 0.0;
        for (int i = 0; i < wps.size(); i++) {
            BlockPos cur = wps.get(i);
            double dx = cur.getX() - prev.getX();
            double dy = cur.getY() - prev.getY();
            double dz = cur.getZ() - prev.getZ();
            double seg = Math.sqrt(dx * dx + dy * dy * 1.6 + dz * dz);
            cost += seg;
            if (i > 0 && seg > 0.1 && Math.hypot(prevDx, prevDz) > 0.1) {
                double dot = (dx * prevDx + dz * prevDz) / (Math.hypot(dx, dz) * Math.hypot(prevDx, prevDz));
                cost += (1.0 - Math.clamp(dot, -1.0, 1.0)) * 0.35;
            }
            prevDx = dx;
            prevDz = dz;
            prev = cur;
        }
        return cost;
    }

    private static PathResult computeSingleAStarCandidate(ClientLevel level, BlockPos start, BlockPos goal,
                                                          boolean avoidDiagonals, boolean allowLongHorizon,
                                                          Set<BlockPos> softDiscourage, double wallWeightMult,
                                                          long deadlineNs) {
        final int maxNodes = allowLongHorizon ? MAX_LONG_ASTAR_NODES : MAX_ASTAR_NODES;
        double startH = heuristic(start, goal);
        final double hWeight = allowLongHorizon ? 1.18 : (startH > 10.0 ? 1.15 : 1.0);
        currentPathNoiseSeed = RNG.nextLong();
        final double noiseAmp = HumanRhythmEngine.getRouteNoiseScale();
        final int maxDistManhattan = allowLongHorizon
                ? Math.min(340, Math.max(90, start.distManhattan(goal) * 2 + 32))
                : MAX_ASTAR_RANGE * 2 + 12;

        PriorityQueue<AStarNode> open = new PriorityQueue<>(Comparator.comparingDouble(AStarNode::fScore));
        Map<BlockPos, Double> gScore = new HashMap<>();
        Map<BlockPos, BlockPos> cameFrom = new HashMap<>();
        Map<BlockPos, Double> wallPenaltyCache = new HashMap<>();
        Set<BlockPos> closed = new HashSet<>();
        gScore.put(start, 0.0);
        open.add(new AStarNode(start, startH * hWeight));

        BlockPos bestHorizonNode = null;
        double bestHorizonScore = Double.MAX_VALUE;

        int[][] cardinals = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int[][] diagonals = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

        int expanded = 0;
        while (!open.isEmpty() && expanded < maxNodes) {
            if ((expanded & 31) == 31 && System.nanoTime() > deadlineNs) {
                break;
            }
            BlockPos cur = open.poll().pos();
            if (!closed.add(cur)) continue;
            expanded++;

            if (cur.equals(goal)) {
                return buildSmoothedResult(level, start, reconstructPath(cameFrom, cur), false);
            }
            if (cur.distManhattan(start) > maxDistManhattan) {
                continue;
            }

            double curG = gScore.getOrDefault(cur, Double.MAX_VALUE);
            if (allowLongHorizon && !cur.equals(start) && level.isLoaded(cur)
                    && isNavigableSpot(level, cur)) {
                double remH = heuristic(cur, goal);
                if (startH - remH >= 3.0) {
                    double score = remH + curG * 0.06;
                    if (score < bestHorizonScore) {
                        bestHorizonScore = score;
                        bestHorizonNode = cur;
                    }
                }
            }

            double curSurfaceY = isClimbableSpot(level, cur) ? cur.getY() : getSurfaceY(level, cur);
            boolean curInWater = isWaterFluid(level, cur);
            boolean curOnClimbable = isClimbableSpot(level, cur);

            if (curOnClimbable) {
                BlockPos climbUp = cur.above();
                if (level.isLoaded(climbUp) && (isClimbableSpot(level, climbUp) || isNavigableForPath(level, climbUp))) {
                    relax(cur, climbUp, curG + 2.0 + cachedWallPenalty(level, wallPenaltyCache, climbUp) * wallWeightMult
                                    + (softDiscourage.contains(climbUp) ? 0.85 : 0.0),
                            goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                }
                BlockPos climbDown = cur.below();
                if (level.isLoaded(climbDown) && (isClimbableSpot(level, climbDown) || isNavigableForPath(level, climbDown))) {
                    relax(cur, climbDown, curG + 1.85 + cachedWallPenalty(level, wallPenaltyCache, climbDown) * wallWeightMult
                                    + (softDiscourage.contains(climbDown) ? 0.85 : 0.0),
                            goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                }
            }

            for (int[] d : cardinals) {
                int dx = d[0], dz = d[1];
                BlockPos flat = cur.offset(dx, 0, dz);
                if (!level.isLoaded(flat)) continue;

                boolean flatClimb = isClimbableSpot(level, flat);
                boolean flatNav = isNavigableForPath(level, flat) || flatClimb;
                boolean flatWet = flatNav && isWaterFluid(level, flat);

                if (flatNav && (curInWater || curOnClimbable || flatWet || flatClimb
                        || getSurfaceY(level, flat) - curSurfaceY <= 1.22)) {
                    relax(cur, flat, curG + 1.0 + doorGateCost(level, flat) + waterStepCost(level, flat)
                                    + cachedWallPenalty(level, wallPenaltyCache, flat) * wallWeightMult
                                    + (softDiscourage.contains(flat) ? 0.85 : 0.0),
                            goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                }

                if (!flatNav || curInWater || curOnClimbable) {
                    BlockPos up = cur.offset(dx, 1, dz);
                    if (level.isLoaded(up)) {
                        boolean upClimb = isClimbableSpot(level, up);
                        boolean upNav = isNavigableForPath(level, up) || upClimb;
                        boolean fromHoney = !curInWater && !curOnClimbable && level.getBlockState(cur.below()).is(Blocks.HONEY_BLOCK);
                        if (!fromHoney && isPathHeadTraversable(level, cur.above(2)) && upNav) {
                            boolean canStepUp = curInWater || curOnClimbable || upClimb
                                    ? (getSurfaceY(level, up) - cur.getY() <= 1.18)
                                    : (getSurfaceY(level, up) - curSurfaceY <= 1.22);
                            if (canStepUp) {
                                double baseUp = curInWater ? 1.85 : 1.55;
                                relax(cur, up, curG + baseUp + doorGateCost(level, up) + waterStepCost(level, up)
                                                + cachedWallPenalty(level, wallPenaltyCache, up) * wallWeightMult
                                                + (softDiscourage.contains(up) ? 0.85 : 0.0),
                                        goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                            }
                        }
                    }
                }

                if (!flatNav && isPathFeetTraversable(level, flat) && isPathHeadTraversable(level, flat.above())) {
                    BlockPos down1 = cur.offset(dx, -1, dz);
                    if (level.isLoaded(down1) && (isNavigableForPath(level, down1) || isClimbableSpot(level, down1))
                            && (isWaterFluid(level, down1) || isClimbableSpot(level, down1) || curSurfaceY - getSurfaceY(level, down1) <= 3.0)) {
                        relax(cur, down1, curG + 1.25 + doorGateCost(level, down1) + waterStepCost(level, down1)
                                        + cachedWallPenalty(level, wallPenaltyCache, down1) * wallWeightMult
                                        + (softDiscourage.contains(down1) ? 0.85 : 0.0),
                                goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                    } else if (level.isLoaded(down1) && isPathFeetTraversable(level, down1)) {
                        BlockPos down2 = cur.offset(dx, -2, dz);
                        if (level.isLoaded(down2) && (isNavigableForPath(level, down2) || isClimbableSpot(level, down2))
                                && (isWaterFluid(level, down2) || isClimbableSpot(level, down2) || curSurfaceY - getSurfaceY(level, down2) <= 3.0)) {
                            relax(cur, down2, curG + 2.1 + doorGateCost(level, down2) + waterStepCost(level, down2)
                                            + cachedWallPenalty(level, wallPenaltyCache, down2) * wallWeightMult
                                            + (softDiscourage.contains(down2) ? 0.85 : 0.0),
                                    goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                        } else if (level.isLoaded(down2) && isPathFeetTraversable(level, down2)) {
                            // Vanilla Minecraft deals 0 fall damage for drops <= 3.0 blocks (or into water),
                            // but heavily prefer stairs/ramps over 3-block drops
                            BlockPos down3 = cur.offset(dx, -3, dz);
                            if (level.isLoaded(down3) && (isNavigableForPath(level, down3) || isClimbableSpot(level, down3))
                                    && (isWaterFluid(level, down3) || isClimbableSpot(level, down3) || curSurfaceY - getSurfaceY(level, down3) <= 3.0)) {
                                relax(cur, down3, curG + 5.0 + doorGateCost(level, down3) + waterStepCost(level, down3)
                                                + cachedWallPenalty(level, wallPenaltyCache, down3) * wallWeightMult
                                                + (softDiscourage.contains(down3) ? 0.85 : 0.0),
                                        goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                            }
                        }
                    }
                }

                // Safe 1-block & straight 2-block jump gaps (never over lava/hazards; penalize deep drops heavily)
                if (!curInWater && !curOnClimbable && !flatNav) {
                    for (int dyJump = 0; dyJump >= -1; dyJump--) {
                        BlockPos jumpDest = cur.offset(dx * 2, dyJump, dz * 2);
                        if (level.isLoaded(jumpDest) && canCrossOneBlockGap(level, cur, dx, dz, dyJump)) {
                            BlockPos midGap = cur.offset(dx, 0, dz);
                            double gapCost = isSafeFallLandingBelow(level, midGap, 12, 3) ? 2.85 : 8.5;
                            relax(cur, jumpDest, curG + gapCost + cachedWallPenalty(level, wallPenaltyCache, jumpDest) * wallWeightMult
                                            + (softDiscourage.contains(jumpDest) ? 0.85 : 0.0),
                                    goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                        }
                    }
                    BlockPos twoGapDest = cur.offset(dx * 3, 0, dz * 3);
                    if (level.isLoaded(twoGapDest) && canCrossTwoBlockGap(level, cur, dx, dz)) {
                        relax(cur, twoGapDest, curG + 5.5 + cachedWallPenalty(level, wallPenaltyCache, twoGapDest) * wallWeightMult
                                        + (softDiscourage.contains(twoGapDest) ? 0.85 : 0.0),
                                goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                    }
                }
            }

            if (curInWater) {
                BlockPos swimUp = cur.above();
                if (level.isLoaded(swimUp) && isDeepSwimSpot(level, swimUp)) {
                    relax(cur, swimUp, curG + 1.5 + waterStepCost(level, swimUp) * 0.4,
                            goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                }
                BlockPos swimDown = cur.below();
                if (level.isLoaded(swimDown) && isDeepSwimSpot(level, swimDown)) {
                    relax(cur, swimDown, curG + 1.8 + waterStepCost(level, swimDown) * 0.6,
                            goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                }
            }

            if (!avoidDiagonals && !curOnClimbable) {
                for (int[] d : diagonals) {
                    int dx = d[0], dz = d[1];
                    BlockPos diag = cur.offset(dx, 0, dz);
                    if (!level.isLoaded(diag)) continue;
                    BlockPos sideA = cur.offset(dx, 0, 0);
                    BlockPos sideB = cur.offset(0, 0, dz);

                    boolean cornersClear = isPathFeetTraversable(level, sideA) && isPathHeadTraversable(level, sideA.above())
                            && isPathFeetTraversable(level, sideB) && isPathHeadTraversable(level, sideB.above())
                            && isDiagonalSafeFromDropsOrLava(level, cur, sideA, sideB);

                    if (cornersClear && isNavigableForPath(level, diag)
                            && !isClosedDoorOrGate(level, diag) && !isClosedDoorOrGate(level, diag.above())
                            && !isAdjacentToLava(level, diag)
                            && (curInWater || isWaterFluid(level, diag) || getSurfaceY(level, diag) - curSurfaceY <= 1.22)) {
                        double exposePenalty = (hasSafeDropFloor(level, sideA, 1) && hasSafeDropFloor(level, sideB, 1)) ? 0.0 : 1.2;
                        relax(cur, diag, curG + 1.4142 + exposePenalty + waterStepCost(level, diag)
                                        + cachedWallPenalty(level, wallPenaltyCache, diag) * wallWeightMult
                                        + (softDiscourage.contains(diag) ? 0.85 : 0.0),
                                goal, hWeight, noiseAmp, gScore, cameFrom, open, closed);
                    }
                }
            }
        }

        if (allowLongHorizon && bestHorizonNode != null) {
            return buildSmoothedResult(level, start, reconstructPath(cameFrom, bestHorizonNode), true);
        }
        return null;
    }

    /**
     * Collapses staircase grid steps on flat dry ground into straight walkable segments
     * (string-pulling) and marks true gap-jump landing nodes explicitly so smoothed diagonal
     * segments are never misclassified as gap jumps.
     */
    private static PathResult buildSmoothedResult(ClientLevel level, BlockPos start, List<BlockPos> rawPath, boolean horizonPartial) {
        if (rawPath == null || rawPath.isEmpty()) {
            return new PathResult(Collections.emptyList(), new boolean[0], horizonPartial);
        }
        boolean[] rawGapLanding = new boolean[rawPath.size()];
        BlockPos prevRaw = start;
        for (int i = 0; i < rawPath.size(); i++) {
            BlockPos node = rawPath.get(i);
            rawGapLanding[i] = (node.getY() <= prevRaw.getY())
                    && (Math.abs(node.getX() - prevRaw.getX()) >= 2 || Math.abs(node.getZ() - prevRaw.getZ()) >= 2);
            prevRaw = node;
        }

        List<BlockPos> smoothed = new ArrayList<>(rawPath.size());
        List<Boolean> smoothedGaps = new ArrayList<>(rawPath.size());
        BlockPos anchor = start;
        int anchorIdx = -1;
        final int n = rawPath.size();

        while (anchorIdx < n - 1) {
            int chosenIdx = anchorIdx + 1;
            if (!rawGapLanding[chosenIdx] && isSmoothableFlatTile(level, anchor)) {
                int baseY = anchor.getY();
                double y0 = getSurfaceY(level, anchor);
                int flatEnd = anchorIdx;
                int limit = Math.min(n - 1, anchorIdx + 18);
                BlockPos prev = anchor;
                for (int k = anchorIdx + 1; k <= limit; k++) {
                    BlockPos node = rawPath.get(k);
                    if (rawGapLanding[k]
                            || node.getY() != baseY
                            || Math.abs(node.getX() - prev.getX()) > 1
                            || Math.abs(node.getZ() - prev.getZ()) > 1
                            || anchor.distSqr(node) > 15 * 15
                            || Math.abs(getSurfaceY(level, node) - y0) > 0.08
                            || !isSmoothableFlatTile(level, node)) {
                        break;
                    }
                    flatEnd = k;
                    prev = node;
                }
                for (int j = flatEnd; j >= anchorIdx + 2; j--) {
                    BlockPos target = rawPath.get(j);
                    if (isClearStraightWalkCorridor(level, anchor, target, baseY, y0)) {
                        chosenIdx = j;
                        break;
                    }
                }
            }
            BlockPos chosen = rawPath.get(chosenIdx);
            smoothed.add(chosen);
            smoothedGaps.add(rawGapLanding[chosenIdx] && chosenIdx == anchorIdx + 1);
            anchor = chosen;
            anchorIdx = chosenIdx;
        }

        boolean[] gapsOut = new boolean[smoothedGaps.size()];
        for (int i = 0; i < smoothedGaps.size(); i++) {
            gapsOut[i] = smoothedGaps.get(i);
        }
        return new PathResult(smoothed, gapsOut, horizonPartial);
    }

    private static boolean isSmoothableFlatTile(ClientLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return false;
        Long avoidUntil = tempAvoidNodes.get(pos);
        if (avoidUntil != null && navTickClock < avoidUntil) return false;
        if (isWaterFluid(level, pos) || isClimbableSpot(level, pos)) return false;
        if (isHandOpenableDoorOrGate(level.getBlockState(pos))
                || isHandOpenableDoorOrGate(level.getBlockState(pos.above()))) {
            return false;
        }
        if (isNearLedgeOrLava(level, pos)) return false;
        return isPathDryWalkableSpot(level, pos);
    }

    private static boolean isClearStraightWalkCorridor(ClientLevel level, BlockPos a, BlockPos b, int baseY, double y0) {
        double ax = a.getX() + 0.5;
        double az = a.getZ() + 0.5;
        double bx = b.getX() + 0.5;
        double bz = b.getZ() + 0.5;
        double dx = bx - ax;
        double dz = bz - az;
        double dist = Math.hypot(dx, dz);
        if (dist < 0.25) return true;

        int steps = Math.max(2, (int) Math.ceil(dist / 0.25));
        for (int s = 1; s < steps; s++) {
            double t = (double) s / steps;
            double sx = ax + dx * t;
            double sz = az + dz * t;
            for (int ox = -1; ox <= 1; ox += 2) {
                for (int oz = -1; oz <= 1; oz += 2) {
                    BlockPos cell = new BlockPos(Mth.floor(sx + ox * 0.34), baseY, Mth.floor(sz + oz * 0.34));
                    if (!isSmoothableFlatTile(level, cell)
                            || Math.abs(getSurfaceY(level, cell) - y0) > 0.08) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Fast bounded BFS over all safely reachable dry, wading, and surface-swimming spots from start
     * (matching A* step/drop/swim rules). Underwater starts also swim upward to the surface.
     */
    public static boolean didLastFloodTimeOut() {
        return lastFloodTimedOut;
    }

    public static Set<BlockPos> floodWalkableArea(ClientLevel level, BlockPos start, int maxNodes) {
        lastFloodTimedOut = false;
        Set<BlockPos> visited = new HashSet<>();
        if (level == null || start == null || maxNodes <= 0) return visited;

        long deadlineNs = System.nanoTime() + FLOOD_BUDGET_NS;
        Queue<BlockPos> queue = new ArrayDeque<>();
        visited.add(start);
        queue.add(start);

        int[][] cardinals = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int[][] diagonals = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

        int expanded = 0;
        while (!queue.isEmpty() && visited.size() < maxNodes) {
            if ((++expanded & 63) == 0 && System.nanoTime() > deadlineNs) {
                lastFloodTimedOut = true;
                break;
            }
            BlockPos cur = queue.poll();
            double curSurfaceY = isClimbableSpot(level, cur) ? cur.getY() : getSurfaceY(level, cur);
            boolean curInWater = isWaterFluid(level, cur);
            boolean curUnderwater = curInWater && isWaterFluid(level, cur.above());
            boolean curClimbable = isClimbableSpot(level, cur);

            if (curInWater) {
                BlockPos swimUp = cur.above();
                if (isDeepSwimSpot(level, swimUp) && visited.add(swimUp)) {
                    queue.add(swimUp);
                }
                BlockPos swimDown = cur.below();
                if (isDeepSwimSpot(level, swimDown) && visited.add(swimDown)) {
                    queue.add(swimDown);
                }
            }
            if (curClimbable) {
                BlockPos climbUp = cur.above();
                if ((isClimbableSpot(level, climbUp) || isSurfaceOrDryForPath(level, climbUp)) && visited.add(climbUp)) {
                    queue.add(climbUp);
                }
                BlockPos climbDown = cur.below();
                if ((isClimbableSpot(level, climbDown) || isSurfaceOrDryForPath(level, climbDown)) && visited.add(climbDown)) {
                    queue.add(climbDown);
                }
            }

            for (int[] d : cardinals) {
                int dx = d[0], dz = d[1];
                BlockPos flat = cur.offset(dx, 0, dz);
                if (!level.isLoaded(flat)) continue;
                boolean flatClimb = isClimbableSpot(level, flat);
                boolean flatOk = flatClimb || (curUnderwater ? isNavigableForPath(level, flat) : isSurfaceOrDryForPath(level, flat));
                boolean flatWet = flatOk && isWaterFluid(level, flat);

                if (flatOk && (curInWater || curClimbable || flatWet || flatClimb || getSurfaceY(level, flat) - curSurfaceY <= 1.22)) {
                    if (visited.add(flat)) queue.add(flat);
                }

                if (!flatOk || curInWater || curClimbable) {
                    BlockPos up = cur.offset(dx, 1, dz);
                    boolean upClimb = level.isLoaded(up) && isClimbableSpot(level, up);
                    boolean upOk = level.isLoaded(up) && (upClimb || (curUnderwater ? isNavigableForPath(level, up) : isSurfaceOrDryForPath(level, up)));
                    boolean fromHoney = !curInWater && !curClimbable && level.getBlockState(cur.below()).is(Blocks.HONEY_BLOCK);
                    if (!fromHoney && isPathHeadTraversable(level, cur.above(2)) && upOk) {
                        boolean canStepUp = curInWater || curClimbable || upClimb
                                ? (getSurfaceY(level, up) - cur.getY() <= 1.18)
                                : (getSurfaceY(level, up) - curSurfaceY <= 1.22);
                        if (canStepUp && visited.add(up)) queue.add(up);
                    }
                }

                if (!flatOk && isPathFeetTraversable(level, flat) && isPathHeadTraversable(level, flat.above())) {
                    BlockPos down1 = cur.offset(dx, -1, dz);
                    if ((isSurfaceOrDryForPath(level, down1) || isClimbableSpot(level, down1))
                            && (isWaterFluid(level, down1) || isClimbableSpot(level, down1) || curSurfaceY - getSurfaceY(level, down1) <= 3.0)) {
                        if (visited.add(down1)) queue.add(down1);
                    } else if (isPathFeetTraversable(level, down1)) {
                        BlockPos down2 = cur.offset(dx, -2, dz);
                        if ((isSurfaceOrDryForPath(level, down2) || isClimbableSpot(level, down2))
                                && (isWaterFluid(level, down2) || isClimbableSpot(level, down2) || curSurfaceY - getSurfaceY(level, down2) <= 3.0)) {
                            if (visited.add(down2)) queue.add(down2);
                        } else if (isPathFeetTraversable(level, down2)) {
                            BlockPos down3 = cur.offset(dx, -3, dz);
                            if ((isSurfaceOrDryForPath(level, down3) || isClimbableSpot(level, down3))
                                    && (isWaterFluid(level, down3) || isClimbableSpot(level, down3) || curSurfaceY - getSurfaceY(level, down3) <= 3.0)) {
                                if (visited.add(down3)) queue.add(down3);
                            }
                        }
                    }
                }

                if (!curInWater && !curClimbable && !flatOk) {
                    for (int dyJump = 0; dyJump >= -1; dyJump--) {
                        BlockPos jumpDest = cur.offset(dx * 2, dyJump, dz * 2);
                        if (!visited.contains(jumpDest) && canCrossOneBlockGap(level, cur, dx, dz, dyJump)) {
                            if (visited.add(jumpDest)) queue.add(jumpDest);
                        }
                    }
                }
            }

            if (!curClimbable) {
                for (int[] d : diagonals) {
                    int dx = d[0], dz = d[1];
                    BlockPos diag = cur.offset(dx, 0, dz);
                    if (visited.contains(diag) || !level.isLoaded(diag)) continue;
                    BlockPos sideA = cur.offset(dx, 0, 0);
                    BlockPos sideB = cur.offset(0, 0, dz);
                    boolean cornersClear = isPathFeetTraversable(level, sideA) && isPathHeadTraversable(level, sideA.above())
                            && isPathFeetTraversable(level, sideB) && isPathHeadTraversable(level, sideB.above())
                            && isDiagonalSafeFromDropsOrLava(level, cur, sideA, sideB);
                    boolean diagOk = curUnderwater ? isNavigableForPath(level, diag) : isSurfaceOrDryForPath(level, diag);
                    if (cornersClear && diagOk
                            && !isClosedDoorOrGate(level, diag) && !isClosedDoorOrGate(level, diag.above())
                            && (curInWater || isWaterFluid(level, diag) || getSurfaceY(level, diag) - curSurfaceY <= 1.22)) {
                        if (visited.add(diag)) queue.add(diag);
                    }
                }
            }
        }
        return visited;
    }

    /**
     * Reverse BFS from {@code target}: collects walkable / shallow-water / surface-swim spots {@code prev}
     * from which a player can legitimately travel in the forward direction ({@code prev -> ... -> target}).
     * Unlike forward {@link #floodWalkableArea}, this never leaks downward off high dry roofs/ledges!
     */
    public static Set<BlockPos> floodReverseReachable(ClientLevel level, BlockPos target, int maxNodes) {
        Set<BlockPos> visited = new HashSet<>();
        if (level == null || target == null || maxNodes <= 0 || !isNavigableSpot(level, target)) return visited;

        long deadlineNs = System.nanoTime() + FLOOD_BUDGET_NS;
        Queue<BlockPos> queue = new ArrayDeque<>();
        visited.add(target);
        queue.add(target);

        int[][] cardinals = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int[][] diagonals = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

        int expanded = 0;
        while (!queue.isEmpty() && visited.size() < maxNodes) {
            if ((++expanded & 63) == 0 && System.nanoTime() > deadlineNs) {
                break;
            }
            BlockPos cur = queue.poll();
            double curSurfaceY = getSurfaceY(level, cur);
            boolean curInWater = isWaterFluid(level, cur);

            if (curInWater) {
                BlockPos belowSwim = cur.below();
                if (!visited.contains(belowSwim) && isDeepSwimSpot(level, belowSwim)) {
                    visited.add(belowSwim);
                    queue.add(belowSwim);
                }
            }
            if (isClimbableSpot(level, cur) || isSurfaceOrDryForPath(level, cur)) {
                BlockPos climbBelow = cur.below();
                if (!visited.contains(climbBelow) && isClimbableSpot(level, climbBelow)) {
                    visited.add(climbBelow);
                    queue.add(climbBelow);
                }
            }
            if (isClimbableSpot(level, cur)) {
                BlockPos climbAbove = cur.above();
                if (!visited.contains(climbAbove) && isClimbableSpot(level, climbAbove)) {
                    visited.add(climbAbove);
                    queue.add(climbAbove);
                }
            }

            for (int[] d : cardinals) {
                int dx = d[0], dz = d[1];
                int px = cur.getX() - dx;
                int pz = cur.getZ() - dz;

                // 1. Flat cardinal move: prev (same Y) -> cur
                BlockPos flatPrev = new BlockPos(px, cur.getY(), pz);
                boolean flatPrevClimb = isClimbableSpot(level, flatPrev);
                boolean flatPrevValid = flatPrevClimb || isSurfaceOrDryForPath(level, flatPrev);
                if (!visited.contains(flatPrev) && flatPrevValid) {
                    boolean prevWet = isWaterFluid(level, flatPrev);
                    if (prevWet || curInWater || flatPrevClimb || isClimbableSpot(level, cur)
                            || curSurfaceY - getSurfaceY(level, flatPrev) <= 1.22) {
                        visited.add(flatPrev);
                        queue.add(flatPrev);
                    }
                }

                // 2. Step-up +1 / water bank-exit move: lowPrev (cur.Y - 1) -> cur
                BlockPos lowPrev = new BlockPos(px, cur.getY() - 1, pz);
                boolean lowPrevClimb = isClimbableSpot(level, lowPrev);
                if (!visited.contains(lowPrev) && (lowPrevClimb || isSurfaceOrDryForPath(level, lowPrev))
                        && isPathHeadTraversable(level, lowPrev.above(2))) {
                    boolean prevWet = isWaterFluid(level, lowPrev);
                    boolean lowPrevDirectBlocked = (!isSurfaceOrDryForPath(level, cur.offset(-dx, 0, -dz)) && !isClimbableSpot(level, cur.offset(-dx, 0, -dz))) || prevWet || lowPrevClimb;
                    boolean fromHoney = !prevWet && !lowPrevClimb && level.getBlockState(lowPrev.below()).is(Blocks.HONEY_BLOCK);
                    boolean canStepUp = !fromHoney && lowPrevDirectBlocked && (prevWet || lowPrevClimb
                            ? (curSurfaceY - lowPrev.getY() <= 1.18)
                            : (curSurfaceY - getSurfaceY(level, lowPrev) <= 1.22));
                    if (canStepUp) {
                        visited.add(lowPrev);
                        queue.add(lowPrev);
                    }
                }

                // 3. Safe drop 1..3 blocks down onto cur: highPrev (cur.Y + 1..3) -> cur
                if (isPathFeetTraversable(level, cur.above()) && isPathHeadTraversable(level, cur.above(2))) {
                    for (int drop = 1; drop <= 3; drop++) {
                        int prevY = cur.getY() + drop;
                        if (!isPathFeetTraversable(level, new BlockPos(cur.getX(), prevY, cur.getZ()))
                                || !isPathHeadTraversable(level, new BlockPos(cur.getX(), prevY + 1, cur.getZ()))) {
                            break;
                        }
                        BlockPos highPrev = new BlockPos(px, prevY, pz);
                        if (visited.contains(highPrev) || !isSurfaceOrDryForPath(level, highPrev)) continue;
                        double dropDist = getSurfaceY(level, highPrev) - curSurfaceY;
                        if (curInWater || dropDist <= 3.0) {
                            visited.add(highPrev);
                            queue.add(highPrev);
                        }
                    }
                }

                // 4. Safe 1-block horizontal jump gap: gapPrev -> cur
                for (int dyJump = 0; dyJump >= -1; dyJump--) {
                    BlockPos gapPrev = cur.offset(-dx * 2, -dyJump, -dz * 2);
                    if (!visited.contains(gapPrev) && canCrossOneBlockGap(level, gapPrev, dx, dz, dyJump)) {
                        visited.add(gapPrev);
                        queue.add(gapPrev);
                    }
                }
            }

            if (!isClimbableSpot(level, cur)) {
                for (int[] d : diagonals) {
                    int dx = d[0], dz = d[1];
                    BlockPos diagPrev = cur.offset(-dx, 0, -dz);
                    if (visited.contains(diagPrev) || !isSurfaceOrDryForPath(level, diagPrev)) continue;
                    BlockPos sideA = diagPrev.offset(dx, 0, 0);
                    BlockPos sideB = diagPrev.offset(0, 0, dz);
                    boolean prevWet = isWaterFluid(level, diagPrev);
                    if (isPathFeetTraversable(level, sideA) && isPathHeadTraversable(level, sideA.above())
                            && isPathFeetTraversable(level, sideB) && isPathHeadTraversable(level, sideB.above())
                            && isDiagonalSafeFromDropsOrLava(level, diagPrev, sideA, sideB)
                            && (prevWet || curInWater || curSurfaceY - getSurfaceY(level, diagPrev) <= 1.22)) {
                        visited.add(diagPrev);
                        queue.add(diagPrev);
                    }
                }
            }
        }
        return visited;
    }

    private static void relax(BlockPos cur, BlockPos next, double tentativeG, BlockPos goal, double hWeight,
                              double noiseAmp, Map<BlockPos, Double> gScore, Map<BlockPos, BlockPos> cameFrom,
                              PriorityQueue<AStarNode> open, Set<BlockPos> closed) {
        if (closed.contains(next)) return;
        // Mild direction-inertia preference favors smooth straight runs over robotic grid zig-zags
        double turnCost = 0.0;
        BlockPos prev = cameFrom.get(cur);
        if (prev != null) {
            int pdx = Integer.compare(cur.getX(), prev.getX());
            int pdz = Integer.compare(cur.getZ(), prev.getZ());
            int ndx = Integer.compare(next.getX(), cur.getX());
            int ndz = Integer.compare(next.getZ(), cur.getZ());
            if ((pdx != 0 || pdz != 0) && (ndx != 0 || ndz != 0) && (pdx != ndx || pdz != ndz)) {
                int dot = pdx * ndx + pdz * ndz;
                turnCost = (dot > 0) ? 0.11 : 0.28;
            }
        }
        // Per-path spatially correlated noise scaled by drifting per-session route noise amplitude
        double variedG = tentativeG + turnCost + tileRouteNoise(next, noiseAmp);
        if (variedG < gScore.getOrDefault(next, Double.MAX_VALUE)) {
            cameFrom.put(next, cur);
            gScore.put(next, variedG);
            open.add(new AStarNode(next, variedG + heuristic(next, goal) * hWeight));
        }
    }

    private static double tileRouteNoise(BlockPos pos, double noiseAmp) {
        long h = currentPathNoiseSeed ^ ((long) (pos.getX() >> 1) * 341873128712L) ^ ((long) (pos.getZ() >> 1) * 132897987541L);
        h = (h ^ (h >>> 30)) * 0xbf58476d1ce4e5b9L;
        h = (h ^ (h >>> 27)) * 0x94d049bb133111ebL;
        h ^= (h >>> 31);
        return ((h & 0xFFFFL) / 65535.0) * noiseAmp;
    }

    private static double doorGateCost(ClientLevel level, BlockPos feet) {
        BlockState feetSt = level.getBlockState(feet);
        BlockState headSt = level.getBlockState(feet.above());
        if (isClosedDoorOrGate(level, feet) || isClosedDoorOrGate(level, feet.above())) {
            return 2.6;
        }
        if (isHandOpenableDoorOrGate(feetSt) || isHandOpenableDoorOrGate(headSt)) {
            return 0.35;
        }
        if (feetSt.is(Blocks.TRIPWIRE) || feetSt.getBlock() instanceof net.minecraft.world.level.block.BasePressurePlateBlock) {
            return 7.5;
        }
        return 0.0;
    }

    private static double cachedWallPenalty(ClientLevel level, Map<BlockPos, Double> cache, BlockPos feet) {
        Double cached = cache.get(feet);
        if (cached != null) return cached;
        double val = wallHugPenalty(level, feet);
        cache.put(feet, val);
        return val;
    }

private static double wallHugPenalty(ClientLevel level, BlockPos feet) {
        double penalty = 0.0;
        Long avoidUntil = tempAvoidNodes.get(feet);
        if (avoidUntil != null && navTickClock < avoidUntil) {
            penalty += 18.0;
        }
        int fx = feet.getX(), fy = feet.getY(), fz = feet.getZ();
        BlockPos.MutableBlockPos m = SCRATCH_POS;

        // Strongly avoid walking directly underneath dripping/falling lava
        m.set(fx, fy + 2, fz);
        if (isUnsafeFluid(level, m)) {
            penalty += 18.0;
        }

        for (int[] c : CARDINALS) {
            int nx = fx + c[0], nz = fz + c[1];
            m.set(nx, fy, nz);
            BlockState st = level.getBlockState(m);

            // Fast common path #1: open air over flat solid full block
            if (st.isAir()) {
                m.set(nx, fy - 1, nz);
                BlockState flr = level.getBlockState(m);
                if (!flr.isAir() && !isHazardousFloor(flr) && !isUnsafeFluid(level, m)
                        && flr.getCollisionShape(level, m) == Shapes.block()) {
                    m.set(nx, fy + 1, nz);
                    if (level.getBlockState(m).isAir()) {
                        continue;
                    }
                }
            } else if (!isSevereHazardBlock(level, m) && !isHazardousSpace(st)
                    && st.getCollisionShape(level, m) == Shapes.block()) {
                // Fast common path #2: normal solid full-block wall
                m.set(nx, fy + 1, nz);
                if (!isSevereHazardBlock(level, m)) {
                    penalty += 0.22;
                    continue;
                }
            }

            m.set(nx, fy, nz);
            boolean feetTrav = st.isAir() || isFeetTraversableBlock(level, m);
            boolean sev = isSevereHazardBlock(level, m);
            if (!sev) {
                m.set(nx, fy + 1, nz);
                sev = isSevereHazardBlock(level, m);
            }
            if (!sev) {
                m.set(nx, fy - 1, nz);
                sev = isSevereHazardBlock(level, m);
            }
            if (!sev && feetTrav) {
                m.set(nx, fy - 2, nz);
                sev = isSevereHazardBlock(level, m);
            }
            if (sev) {
                boolean isLava = isLavaAt(level, m, nx, fy, nz)
                        || isLavaAt(level, m, nx, fy + 1, nz)
                        || isLavaAt(level, m, nx, fy - 1, nz)
                        || (feetTrav && isLavaAt(level, m, nx, fy - 2, nz));
                penalty += isLava ? 28.0 : 12.0;
            } else {
                m.set(nx, fy - 1, nz);
                if (isHazardousSpace(st) || isHazardousFloor(level.getBlockState(m))) {
                    penalty += 5.0;
                } else if (!feetTrav) {
                    penalty += 0.22;
                } else {
                    int depth = safeDropDepth(level, m, nx, fy, nz, 3);
                    if (depth < 0) penalty += 3.5;
                    else if (depth > 1) penalty += 0.85;
                }
            }
        }

        for (int[] dg : DIAGONALS) {
            int nx = fx + dg[0], nz = fz + dg[1];
            m.set(nx, fy, nz);
            BlockState st = level.getBlockState(m);
            if (st.isAir()) {
                m.set(nx, fy - 1, nz);
                BlockState flr = level.getBlockState(m);
                if (!flr.isAir() && !isHazardousFloor(flr) && !isUnsafeFluid(level, m)
                        && flr.getCollisionShape(level, m) == Shapes.block()) {
                    m.set(nx, fy + 1, nz);
                    if (level.getBlockState(m).isAir()) {
                        continue;
                    }
                }
            } else if (!isSevereHazardBlock(level, m) && !isHazardousSpace(st)
                    && st.getCollisionShape(level, m) == Shapes.block()) {
                m.set(nx, fy + 1, nz);
                if (!isSevereHazardBlock(level, m)) {
                    continue;
                }
            }

            m.set(nx, fy, nz);
            boolean sev = isSevereHazardBlock(level, m);
            if (!sev) {
                m.set(nx, fy + 1, nz);
                sev = isSevereHazardBlock(level, m);
            }
            if (!sev) {
                m.set(nx, fy - 1, nz);
                sev = isSevereHazardBlock(level, m);
            }
            if (sev) {
                boolean isLava = isLavaAt(level, m, nx, fy, nz)
                        || isLavaAt(level, m, nx, fy + 1, nz)
                        || isLavaAt(level, m, nx, fy - 1, nz);
                penalty += isLava ? 12.0 : 5.0;
            } else {
                m.set(nx, fy, nz);
                if ((st.isAir() || isFeetTraversableBlock(level, m))
                        && safeDropDepth(level, m, nx, fy, nz, 3) < 0) {
                    penalty += 1.1;
                }
            }
        }
        return penalty;
    }

    private static double waterStepCost(ClientLevel level, BlockPos pos) {
        FluidState fs = level.getFluidState(pos);
        if (fs.isEmpty() || !fs.is(FluidTags.WATER)) return 0.0;
        if (isWaterFluid(level, pos.above())) {
            return hasOpenSkySwimUp(level, pos) ? 4.6 : 10.1;
        }
        if (hasSolidWalkableFloor(level, pos)) {
            return fs.isSource() ? 1.8 : 2.4;
        }
        return 2.8;
    }

    private static List<BlockPos> reconstructPath(Map<BlockPos, BlockPos> cameFrom, BlockPos goal) {
        List<BlockPos> result = new ArrayList<>();
        BlockPos cur = goal;
        while (cameFrom.containsKey(cur)) {
            result.add(cur);
            cur = cameFrom.get(cur);
        }
        Collections.reverse(result);
        return result;
    }

    private static double heuristic(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dy = (b.getY() > a.getY()) ? ((b.getY() - a.getY()) * 1.4) : (a.getY() - b.getY());
        double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static boolean canCrossOneBlockGap(ClientLevel level, BlockPos from, int dx, int dz, int dyDest) {
        if (dyDest != 0 && dyDest != -1) return false;
        if (!isWalkableSpot(level, from) || level.getBlockState(from.below()).is(Blocks.HONEY_BLOCK)) return false;
        BlockPos mid = from.offset(dx, 0, dz);
        if (isSurfaceOrDrySpot(level, mid)) return false;
        if (!isFeetTraversableBlock(level, mid)
                || !isTraversableBlock(level, mid.above())
                || !isTraversableBlock(level, mid.above(2))
                || !isTraversableBlock(level, from.above(2))) {
            return false;
        }
        // Never jump over lava, fire, cactus, magma, or hazards up to 12 blocks down
        if (!hasNoLavaOrHazardBelow(level, mid, 12)) {
            return false;
        }
        BlockPos dest = from.offset(dx * 2, dyDest, dz * 2);
        if (!isWalkableSpot(level, dest) || !isTraversableBlock(level, dest.above(2))
                || isAnyHazardAroundFeet(level, dest) || isAdjacentToLava(level, dest)) {
            return false;
        }
        return getSurfaceY(level, dest) - getSurfaceY(level, from) <= 0.25;
    }

    private static boolean canCrossTwoBlockGap(ClientLevel level, BlockPos from, int dx, int dz) {
        if (!isWalkableSpot(level, from) || level.getBlockState(from.below()).is(Blocks.HONEY_BLOCK)) return false;
        BlockPos runway = from.offset(-dx, 0, -dz);
        if (!isWalkableSpot(level, runway) || level.getBlockState(runway.below()).is(Blocks.HONEY_BLOCK)) return false;
        if (Math.abs(getSurfaceY(level, runway) - getSurfaceY(level, from)) > 0.15) return false;
        BlockPos mid1 = from.offset(dx, 0, dz);
        BlockPos mid2 = from.offset(dx * 2, 0, dz * 2);
        if (isSurfaceOrDrySpot(level, mid1) || isSurfaceOrDrySpot(level, mid2)) return false;
        if (!isTraversableBlock(level, from.above(2))
                || !isFeetTraversableBlock(level, mid1) || !isTraversableBlock(level, mid1.above()) || !isTraversableBlock(level, mid1.above(2))
                || !isFeetTraversableBlock(level, mid2) || !isTraversableBlock(level, mid2.above()) || !isTraversableBlock(level, mid2.above(2))) {
            return false;
        }
        // Only allow 2-block sprint jumps when a miss is non-lethal (safe water pool or <=3b dry floor, zero lava/hazards)
        if (!isSafeFallLandingBelow(level, mid1, 12, 3) || !isSafeFallLandingBelow(level, mid2, 12, 3)) {
            return false;
        }
        BlockPos dest = from.offset(dx * 3, 0, dz * 3);
        if (!isWalkableSpot(level, dest) || !isTraversableBlock(level, dest.above(2))
                || isAnyHazardAroundFeet(level, dest) || isAdjacentToLava(level, dest)) {
            return false;
        }
        return getSurfaceY(level, dest) - getSurfaceY(level, from) <= 0.15;
    }

    private static boolean isDiagonalSafeFromDropsOrLava(ClientLevel level, BlockPos cur, BlockPos sideA, BlockPos sideB) {
        if (isSevereHazardBlock(level, sideA.above()) || isSevereHazardBlock(level, sideB.above())
                || isHazardousFloor(level.getBlockState(sideA.below())) || isHazardousFloor(level.getBlockState(sideB.below()))) {
            return false;
        }
        for (int drop = 0; drop <= 3; drop++) {
            if (isSevereHazardBlock(level, sideA.below(drop)) || isSevereHazardBlock(level, sideB.below(drop))) {
                return false;
            }
        }
        int maxCornerDrop = isWaterFluid(level, cur) ? 3 : 1;
        return hasSafeDropFloor(level, sideA, maxCornerDrop) && hasSafeDropFloor(level, sideB, maxCornerDrop);
    }

    private static boolean hasSafeDropFloor(ClientLevel level, BlockPos colFeet, int maxDrop) {
        for (int drop = 0; drop <= maxDrop; drop++) {
            BlockPos check = colFeet.below(drop);
            if (isSevereHazardBlock(level, check) || isHazardousSpace(level.getBlockState(check))) return false;
            if (isSurfaceOrDrySpot(level, check) || isDeepSwimSpot(level, check)) return true;
            if (!isFeetTraversableBlock(level, check)) return false;
        }
        return false;
    }

    private static boolean hasNoLavaOrHazardBelow(ClientLevel level, BlockPos colFeet, int maxScanDepth) {
        for (int drop = 0; drop <= maxScanDepth; drop++) {
            BlockPos check = colFeet.below(drop);
            BlockState st = level.getBlockState(check);
            if (isSevereHazardBlock(level, check) || isHazardousSpace(st) || isHazardousFloor(st)) {
                return false;
            }
            if (!st.getCollisionShape(level, check).isEmpty()) return true;
            if (isWaterFluid(level, check) && !isDownwardBubbleColumn(st)) return true;
        }
        return true;
    }

    private static boolean isSafeFallLandingBelow(ClientLevel level, BlockPos colFeet, int maxScanDepth, int maxSafeDryDrop) {
        for (int drop = 0; drop <= maxScanDepth; drop++) {
            BlockPos check = colFeet.below(drop);
            BlockState st = level.getBlockState(check);
            if (isSevereHazardBlock(level, check) || isHazardousSpace(st)) return false;
            if (isWaterFluid(level, check) && !isDownwardBubbleColumn(st)
                    && !isHazardousFloor(level.getBlockState(check.below()))) {
                return true;
            }
            if (hasSolidWalkableFloor(level, check) && isFeetTraversableBlock(level, check)) {
                return drop <= maxSafeDryDrop;
            }
            if (!isFeetTraversableBlock(level, check)) return false;
        }
        return false;
    }

    private static int safeDropDepth(ClientLevel level, BlockPos.MutableBlockPos m, int x, int y, int z, int maxDrop) {
        for (int drop = 0; drop <= maxDrop; drop++) {
            int cy = y - drop;
            m.set(x, cy, z);
            BlockState st = level.getBlockState(m);
            if (!st.isAir()) {
                if (isSevereHazardBlock(level, m) || isHazardousSpace(st)) return -1;
                if (isWaterFluid(level, m)) {
                    if (isDownwardBubbleColumn(st)) return -1;
                    m.set(x, cy - 1, z);
                    if (isHazardousFloor(level.getBlockState(m))) return -1;
                    m.set(x, cy + 1, z);
                    return isTraversableBlock(level, m) ? drop : -1;
                }
            }
            m.set(x, cy - 1, z);
            BlockState belowSt = level.getBlockState(m);
            if (st.isAir() && belowSt.isAir()) {
                continue;
            }
            if (!belowSt.isAir() && !isHazardousFloor(belowSt) && !isUnsafeFluid(level, m)
                    && belowSt.getCollisionShape(level, m) == Shapes.block()) {
                m.set(x, cy, z);
                if (st.isAir() || isFeetTraversableBlock(level, m)) {
                    m.set(x, cy + 1, z);
                    if (level.getBlockState(m).isAir() || isPassableBlock(level, m)) {
                        return drop;
                    }
                }
                return -1;
            }
            BlockPos check = new BlockPos(x, cy, z);
            if (isSurfaceOrDrySpot(level, check) || isDeepSwimSpot(level, check)) return drop;
            if (!st.isAir() && !isFeetTraversableBlock(level, check)) return -1;
        }
        return -1;
    }

    private static boolean isNearLedgeOrLava(ClientLevel level, BlockPos pos) {
        if (isAnyHazardAroundFeet(level, pos) || isUnsafeFluid(level, pos.above(2))) return true;
        int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
        BlockPos.MutableBlockPos m = SCRATCH_POS;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int nx = px + dx, nz = pz + dz;
                m.set(nx, py, nz);
                BlockState st = level.getBlockState(m);
                if (st.isAir()) {
                    m.set(nx, py - 1, nz);
                    BlockState flr = level.getBlockState(m);
                    if (!flr.isAir() && !isHazardousFloor(flr) && !isUnsafeFluid(level, m)
                            && flr.getCollisionShape(level, m) == Shapes.block()) {
                        m.set(nx, py + 1, nz);
                        if (level.getBlockState(m).isAir()) continue;
                    }
                } else if (!isSevereHazardBlock(level, m) && !isHazardousSpace(st)
                        && st.getCollisionShape(level, m) == Shapes.block()) {
                    // Normal non-hazardous solid wall is NOT a ledge
                    m.set(nx, py + 1, nz);
                    if (!isSevereHazardBlock(level, m)) continue;
                }

                m.set(nx, py, nz);
                if (isSevereHazardBlock(level, m)) return true;
                m.set(nx, py + 1, nz);
                if (isSevereHazardBlock(level, m)) return true;
                m.set(nx, py - 1, nz);
                if (isSevereHazardBlock(level, m) || isHazardousFloor(level.getBlockState(m))) return true;
                m.set(nx, py, nz);
                if ((st.isAir() || isFeetTraversableBlock(level, m))
                        && safeDropDepth(level, m, nx, py, nz, 3) < 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isExposedOrTightTile(ClientLevel level, BlockPos pos) {
        int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
        BlockPos.MutableBlockPos m = SCRATCH_POS;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                boolean cardinal = (dx == 0 || dz == 0);
                int nx = px + dx, nz = pz + dz;
                m.set(nx, py, nz);
                BlockState st = level.getBlockState(m);
                if (st.isAir()) {
                    m.set(nx, py - 1, nz);
                    BlockState flr = level.getBlockState(m);
                    if (!flr.isAir() && !isHazardousFloor(flr) && !isUnsafeFluid(level, m)
                            && flr.getCollisionShape(level, m) == Shapes.block()) {
                        m.set(nx, py + 1, nz);
                        if (level.getBlockState(m).isAir()) continue;
                    }
                } else if (!cardinal && !isSevereHazardBlock(level, m) && !isHazardousSpace(st)
                        && st.getCollisionShape(level, m) == Shapes.block()) {
                    m.set(nx, py + 1, nz);
                    if (!isSevereHazardBlock(level, m)) continue;
                }

                m.set(nx, py, nz);
                boolean feetTrav = st.isAir() || isFeetTraversableBlock(level, m);
                if (cardinal && !feetTrav) return true;
                if (isSevereHazardBlock(level, m)) return true;
                m.set(nx, py + 1, nz);
                if (isSevereHazardBlock(level, m)) return true;
                m.set(nx, py - 1, nz);
                if (isSevereHazardBlock(level, m) || isHazardousFloor(level.getBlockState(m))) return true;
                if (feetTrav && safeDropDepth(level, m, nx, py, nz, 2) < 0) return true;
            }
        }
        return false;
    }

    private static boolean isLavaAt(ClientLevel level, BlockPos.MutableBlockPos m, int x, int y, int z) {
        m.set(x, y, z);
        if (isUnsafeFluid(level, m)) return true;
        BlockState st = level.getBlockState(m);
        return st.is(Blocks.LAVA) || st.is(Blocks.LAVA_CAULDRON);
    }

    public static boolean isAdjacentToLava(ClientLevel level, BlockPos pos) {
        if (level == null || pos == null) return false;
        int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
        BlockPos.MutableBlockPos m = SCRATCH_LAVA_POS;
        if (isLavaAt(level, m, px, py + 2, pz)) return true;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int nx = px + dx, nz = pz + dz;
                for (int dy = -2; dy <= 1; dy++) {
                    if (isLavaAt(level, m, nx, py + dy, nz)) return true;
                }
            }
        }
        return false;
    }

    private static boolean isSevereHazardBlock(ClientLevel level, BlockPos pos) {
        if (isUnsafeFluid(level, pos)) return true;
        BlockState st = level.getBlockState(pos);
        return st.is(Blocks.LAVA)
                || st.is(Blocks.LAVA_CAULDRON)
                || st.is(Blocks.FIRE)
                || st.is(Blocks.SOUL_FIRE)
                || st.is(Blocks.CACTUS);
    }

    private static boolean isAnyHazardAroundFeet(ClientLevel level, BlockPos pos) {
        return isUnsafeFluid(level, pos)
                || isUnsafeFluid(level, pos.above())
                || isUnsafeFluid(level, pos.below())
                || isHazardousSpace(level.getBlockState(pos))
                || isHazardousSpace(level.getBlockState(pos.above()))
                || isHazardousFloor(level.getBlockState(pos.below()));
    }

    public static boolean hasOpenSkySwimUp(ClientLevel level, BlockPos fromPos) {
        int maxY = Math.min(level.getMaxY() - 1, fromPos.getY() + 24);
        for (int y = fromPos.getY() + 1; y <= maxY; y++) {
            BlockPos p = new BlockPos(fromPos.getX(), y, fromPos.getZ());
            BlockState st = level.getBlockState(p);
            if (isUnsafeFluid(level, p) || isHazardousSpace(st) || isDownwardBubbleColumn(st)) {
                return false;
            }
            if (!st.getCollisionShape(level, p).isEmpty() && !st.is(Blocks.SCAFFOLDING)) {
                return false;
            }
            if (level.getFluidState(p).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public static BlockPos findOpenWaterSurfaceColumn(ClientLevel level, BlockPos startFeet, int maxRadius) {
        if (level == null || startFeet == null) return null;
        if (hasOpenSkySwimUp(level, startFeet)) return startFeet;

        Set<BlockPos> visited = new HashSet<>();
        Queue<BlockPos> queue = new ArrayDeque<>();
        visited.add(startFeet);
        queue.add(startFeet);
        int maxRadSq = maxRadius * maxRadius;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        while (!queue.isEmpty() && visited.size() < 400) {
            BlockPos cur = queue.poll();
            if (!cur.equals(startFeet) && hasOpenSkySwimUp(level, cur)) {
                return cur;
            }
            for (int dy : new int[]{0, 1, -1}) {
                int ny = cur.getY() + dy;
                if (Math.abs(ny - startFeet.getY()) > 4) continue;
                for (int[] d : dirs) {
                    BlockPos nb = new BlockPos(cur.getX() + d[0], ny, cur.getZ() + d[1]);
                    int hdx = nb.getX() - startFeet.getX();
                    int hdz = nb.getZ() - startFeet.getZ();
                    if (hdx * hdx + hdz * hdz > maxRadSq || !level.isLoaded(nb)) continue;
                    if (visited.contains(nb)) continue;
                    if (isTraversableBlock(level, nb) && isTraversableBlock(level, nb.above())) {
                        visited.add(nb);
                        queue.add(nb);
                    }
                }
            }
        }
        return null;
    }

    public static void steerDirectSwim(Minecraft mc, LocalPlayer player, double targetX, double targetZ) {
        if (mc == null || mc.options == null || player == null) return;
        double dx = targetX - player.getX();
        double dz = targetZ - player.getZ();
        if (Math.hypot(dx, dz) < 0.20) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }
        float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        HumanLookController.steerSmooth(player, moveYaw, -10.0f, 12.0f, 5.5f);

        double relRad = Math.toRadians(Mth.wrapDegrees(moveYaw - player.getYRot()));
        double fwd = Math.cos(relRad);
        double strafe = -Math.sin(relRad);
        mc.options.keyUp.setDown(fwd > 0.25);
        mc.options.keyDown.setDown(fwd < -0.35);
        mc.options.keyLeft.setDown(strafe > 0.30);
        mc.options.keyRight.setDown(strafe < -0.30);
    }

    /**
     * Gentle, non-sprinting camera-relative strafe-walk used during continuous strafe-row building.
     * Never modifies look angles, never sprints or jumps, and strictly verifies flat safe walkable
     * footing ahead (no ledges, drops, lava, or hazards) before pressing WASD keys.
     *
     * @return true if actively strafing safely toward the target; false if arrived or footing unsafe
     */
    public static boolean applyStrafeToward(Minecraft mc, LocalPlayer player, ClientLevel level,
                                            double targetX, double targetZ, double stopDist) {
        if (mc == null || mc.options == null || player == null || level == null) return false;
        double dx = targetX - player.getX();
        double dz = targetZ - player.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= Math.max(0.18, stopDist) || !player.onGround() || player.isInWater()) {
            releaseStrafeKeys(mc);
            return false;
        }

        // Probe footing 0.55 blocks ahead in movement direction to guarantee flat, hazard-free floor
        double nx = dx / dist;
        double nz = dz / dist;
        BlockPos curFeet = getPlayerFeetPos(player);
        BlockPos aheadFeet = BlockPos.containing(player.getX() + nx * 0.55, player.getY() + 0.05, player.getZ() + nz * 0.55);
        if (!isWalkableSpot(level, aheadFeet)
                || isAnyHazardAroundFeet(level, aheadFeet)
                || isAdjacentToLava(level, aheadFeet)
                || Math.abs(getSurfaceY(level, aheadFeet) - getSurfaceY(level, curFeet)) > 0.15) {
            releaseStrafeKeys(mc);
            return false;
        }

        float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        double relRad = Math.toRadians(Mth.wrapDegrees(moveYaw - player.getYRot()));
        double fwd = Math.cos(relRad);
        double strafe = -Math.sin(relRad);
        mc.options.keySprint.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyUp.setDown(fwd > 0.30);
        mc.options.keyDown.setDown(fwd < -0.30);
        mc.options.keyLeft.setDown(strafe > 0.30);
        mc.options.keyRight.setDown(strafe < -0.30);
        return true;
    }

    public static void releaseStrafeKeys(Minecraft mc) {
        if (mc == null || mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
    }

    public static boolean isWaterFluid(ClientLevel level, BlockPos pos) {
        FluidState fs = level.getFluidState(pos);
        return !fs.isEmpty() && fs.is(FluidTags.WATER);
    }

    public static boolean isUnsafeFluid(ClientLevel level, BlockPos pos) {
        FluidState fs = level.getFluidState(pos);
        return !fs.isEmpty() && !fs.is(FluidTags.WATER);
    }

    public static boolean isDownwardBubbleColumn(BlockState state) {
        return state.is(Blocks.BUBBLE_COLUMN)
                && state.hasProperty(BubbleColumnBlock.DRAG_DOWN)
                && state.getValue(BubbleColumnBlock.DRAG_DOWN);
    }

    private static boolean hasSolidWalkableFloor(ClientLevel level, BlockPos feetPos) {
        BlockPos floor = feetPos.below();
        BlockState floorState = level.getBlockState(floor);
        if (floorState.isAir() || isHazardousFloor(floorState) || isUnsafeFluid(level, floor)) return false;
        VoxelShape floorShape = floorState.getCollisionShape(level, floor);
        if (floorShape.isEmpty()) return false;
        if (floorShape == Shapes.block()) return true;
        double maxY = floorShape.max(Direction.Axis.Y);
        if (maxY < 0.45 || maxY > 1.05) return false;
        // Reject open trapdoors, ladders, doors, glass panes, iron bars, chains, rods, lanterns, brewing stands:
        // a valid walkable floor supports both diagonal outer-center probes above y=0.45.
        return Shapes.joinIsNotEmpty(floorShape, FLOOR_QUAD_NW, BooleanOp.AND)
                && Shapes.joinIsNotEmpty(floorShape, FLOOR_QUAD_SE, BooleanOp.AND);
    }

    private static boolean hasProtrudingBelowBarrier(ClientLevel level, BlockPos pos) {
        BlockPos below = pos.below();
        BlockState belowState = level.getBlockState(below);
        if (belowState.isAir()) return false;
        VoxelShape belowShape = belowState.getCollisionShape(level, below);
        return !belowShape.isEmpty() && belowShape != Shapes.block() && belowShape.max(Direction.Axis.Y) > 1.05;
    }

    public static double getIceFriction(BlockState state) {
        if (state == null) return 0.0;
        if (state.is(Blocks.BLUE_ICE)) return 0.989;
        if (state.is(Blocks.PACKED_ICE)
                || state.is(Blocks.ICE)
                || state.is(Blocks.FROSTED_ICE)
                || state.getBlock() instanceof IceBlock) {
            return 0.98;
        }
        return 0.0;
    }

    public static boolean isSlipperyBlock(BlockState state) {
        return getIceFriction(state) > 0.0;
    }

    public static boolean isStandingOnSlipperyFloor(ClientLevel level, LocalPlayer player) {
        if (level == null || player == null) return false;
        // Match vanilla Entity.getBlockPosBelowThatAffectsMyMovement() (y - 0.500001) so carpets, rails,
        // snow layers, pressure plates, and bottom slabs sitting over ice/packed ice/blue ice are detected.
        BlockPos affecting = BlockPos.containing(player.getX(), player.getY() - 0.500001, player.getZ());
        if (level.isLoaded(affecting) && isSlipperyBlock(level.getBlockState(affecting))) return true;
        BlockPos under = BlockPos.containing(player.getX(), player.getY() - 0.15, player.getZ());
        if (level.isLoaded(under) && isSlipperyBlock(level.getBlockState(under))) return true;
        return false;
    }

    public static boolean isOnBlueIceFloor(ClientLevel level, LocalPlayer player) {
        if (level == null || player == null) return false;
        BlockPos affecting = BlockPos.containing(player.getX(), player.getY() - 0.500001, player.getZ());
        if (level.isLoaded(affecting) && level.getBlockState(affecting).is(Blocks.BLUE_ICE)) return true;
        BlockPos under = BlockPos.containing(player.getX(), player.getY() - 0.15, player.getZ());
        return level.isLoaded(under) && level.getBlockState(under).is(Blocks.BLUE_ICE);
    }

    public static void releaseIceBrakeKeys(Minecraft mc) {
        lastIceBrakeSpeed = -1.0;
        if (!iceBrakeKeysHeld && !iceBrakeShiftHeld) return;
        boolean clearShift = iceBrakeShiftHeld;
        iceBrakeKeysHeld = false;
        iceBrakeShiftHeld = false;
        prevPressW = false;
        prevPressS = false;
        prevPressA = false;
        prevPressD = false;
        if (mc == null || mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        if (clearShift) mc.options.keyShift.setDown(false);
    }

    /**
     * Sneak-aware vanilla counter-braking for all ice types (ice, packed ice, blue ice, frosted ice).
     * Matches live sneak state (player.isShiftKeyDown()) and detects direction reversals (e.g., from
     * Swift Sneak, Speed potions, or knockback) so it never oscillates in place before placing blocks.
     *
     * @return true if actively holding brake/sneak keys this tick to cancel horizontal sliding
     */
    public static boolean applyIceBrakeIfSliding(Minecraft mc, LocalPlayer player, boolean nearLedge, boolean allowSneak) {
        if (mc == null || mc.options == null || mc.level == null || player == null) {
            iceBrakeSuppressTicks = 0;
            releaseIceBrakeKeys(mc);
            return false;
        }
        if (!player.onGround() || player.isInWater() || !isStandingOnSlipperyFloor(mc.level, player)) {
            iceBrakeSuppressTicks = 0;
            releaseIceBrakeKeys(mc);
            return false;
        }

        Vec3 vel = player.getDeltaMovement();
        double horizSpeed = Math.hypot(vel.x, vel.z);
        if (horizSpeed <= 0.005) {
            iceBrakeSuppressTicks = 0;
            releaseIceBrakeKeys(mc);
            return false;
        }

        // If the previous counter-brake tick flipped velocity direction or failed to reduce speed
        // (e.g. Swift Sneak III, Speed effect, water push, or lag), coast passively to zero instead.
        if (lastIceBrakeSpeed >= 0.0) {
            double sameDirDot = vel.x * lastIceBrakeVelX + vel.z * lastIceBrakeVelZ;
            if (sameDirDot <= 0.0 || horizSpeed >= lastIceBrakeSpeed * 0.98) {
                iceBrakeSuppressTicks = 12;
                releaseIceBrakeKeys(mc);
            }
        }
        if (iceBrakeSuppressTicks > 0) {
            iceBrakeSuppressTicks--;
            lastIceBrakeSpeed = -1.0;
            if (nearLedge) {
                iceBrakeKeysHeld = true;
                iceBrakeShiftHeld = false;
                prevPressW = false;
                prevPressS = false;
                prevPressA = false;
                prevPressD = false;
                mc.options.keyUp.setDown(false);
                mc.options.keyDown.setDown(false);
                mc.options.keyLeft.setDown(false);
                mc.options.keyRight.setDown(false);
                mc.options.keyJump.setDown(false);
                mc.options.keySprint.setDown(false);
                mc.options.keyShift.setDown(true);
                return true;
            }
            releaseIceBrakeKeys(mc);
            return false;
        }

        boolean currentlySneaking = player.isShiftKeyDown();
        boolean wantSneak = nearLedge || (allowSneak && horizSpeed <= 0.042);

        // If transitioning into sneak for gentle precision braking, spend 1 tick entering crouch with
        // no WASD so Minecraft doesn't apply standing-strength thrust to a tiny velocity.
        if (wantSneak && !currentlySneaking && horizSpeed <= 0.036) {
            lastIceBrakeSpeed = -1.0;
            prevPressW = false;
            prevPressS = false;
            prevPressA = false;
            prevPressD = false;
            iceBrakeKeysHeld = true;
            iceBrakeShiftHeld = !nearLedge;
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(true);
            return true;
        }

        // Below safe single-tick thrust threshold, release WASD and let natural ice friction snap to 0.
        double minThrustSpeed = currentlySneaking ? 0.006 : 0.036;
        if (horizSpeed <= minThrustSpeed) {
            lastIceBrakeSpeed = -1.0;
            if (wantSneak && currentlySneaking) {
                prevPressW = false;
                prevPressS = false;
                prevPressA = false;
                prevPressD = false;
                iceBrakeKeysHeld = true;
                iceBrakeShiftHeld = !nearLedge;
                mc.options.keyUp.setDown(false);
                mc.options.keyDown.setDown(false);
                mc.options.keyLeft.setDown(false);
                mc.options.keyRight.setDown(false);
                mc.options.keyJump.setDown(false);
                mc.options.keySprint.setDown(false);
                mc.options.keyShift.setDown(true);
                return nearLedge;
            }
            releaseIceBrakeKeys(mc);
            return false;
        }

        float brakeYaw = (float) (Math.toDegrees(Math.atan2(-vel.z, -vel.x)) - 90.0);
        double relRad = Math.toRadians(Mth.wrapDegrees(brakeYaw - player.getYRot()));
        double fwd = Math.cos(relRad);
        double strafe = -Math.sin(relRad);
        boolean bW = fwd > 0.35;
        boolean bS = fwd < -0.35;
        boolean bA = strafe > 0.35;
        boolean bD = strafe < -0.35;

        prevPressW = bW;
        prevPressS = bS;
        prevPressA = bA;
        prevPressD = bD;
        lastIceBrakeVelX = vel.x;
        lastIceBrakeVelZ = vel.z;
        lastIceBrakeSpeed = horizSpeed;
        iceBrakeKeysHeld = true;
        iceBrakeShiftHeld = wantSneak && !nearLedge;
        mc.options.keyUp.setDown(bW);
        mc.options.keyDown.setDown(bS);
        mc.options.keyLeft.setDown(bA);
        mc.options.keyRight.setDown(bD);
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(wantSneak);
        return true;
    }

    public static boolean isPassableBlock(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return !hasProtrudingBelowBarrier(level, pos);
        if (hasProtrudingBelowBarrier(level, pos)) return false;
        if (!state.getCollisionShape(level, pos).isEmpty() && !state.is(Blocks.SCAFFOLDING)) return false;
        return level.getFluidState(pos).isEmpty() && !isHazardousSpace(state);
    }

    public static boolean isTraversableBlock(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return !hasProtrudingBelowBarrier(level, pos);
        if (hasProtrudingBelowBarrier(level, pos)) return false;
        if (!state.getCollisionShape(level, pos).isEmpty() && !state.is(Blocks.SCAFFOLDING)) return false;
        if (isHazardousSpace(state) || isDownwardBubbleColumn(state)) return false;
        return !isUnsafeFluid(level, pos);
    }

    public static boolean isFeetTraversableBlock(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return !hasProtrudingBelowBarrier(level, pos);
        if (hasProtrudingBelowBarrier(level, pos)) return false;
        if (isHazardousSpace(state) || isDownwardBubbleColumn(state) || isUnsafeFluid(level, pos)) return false;
        if (state.is(Blocks.SCAFFOLDING)) return true;
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) return true;
        if (shape == Shapes.block()) return false;
        return level.getFluidState(pos).isEmpty() && shape.max(Direction.Axis.Y) <= 0.38;
    }

    private static boolean isDryFeetPassableBlock(ClientLevel level, BlockPos pos) {
        return level.getFluidState(pos).isEmpty() && isFeetTraversableBlock(level, pos);
    }

    /**
     * Dry walkable spot: solid non-hazardous floor (full block, slab, or waterlogged solid block)
     * with dry passable/step-over space at feet and clear head space.
     */
    public static boolean isWalkableSpot(ClientLevel level, BlockPos feetPos) {
        return hasSolidWalkableFloor(level, feetPos)
                && isDryFeetPassableBlock(level, feetPos)
                && isPassableBlock(level, feetPos.above());
    }

    /**
     * Shallow wading spot: solid non-hazardous floor with safe water at feet and dry air at head.
     */
    public static boolean isShallowSurfaceWaterSpot(ClientLevel level, BlockPos feetPos) {
        return hasSolidWalkableFloor(level, feetPos)
                && isTraversableBlock(level, feetPos)
                && isWaterFluid(level, feetPos)
                && isPassableBlock(level, feetPos.above());
    }

    /**
     * Surface swimming or shallow wading spot where feet are in water and head is in dry air.
     */
    public static boolean isSurfaceSwimSpot(ClientLevel level, BlockPos feetPos) {
        return isTraversableBlock(level, feetPos)
                && isWaterFluid(level, feetPos)
                && !isHazardousFloor(level.getBlockState(feetPos.below()))
                && isPassableBlock(level, feetPos.above());
    }

    /**
     * Any safe water spot (surface or submerged) where the player can swim.
     */
    public static boolean isDeepSwimSpot(ClientLevel level, BlockPos feetPos) {
        return isTraversableBlock(level, feetPos)
                && isWaterFluid(level, feetPos)
                && !isHazardousFloor(level.getBlockState(feetPos.below()))
                && isTraversableBlock(level, feetPos.above());
    }

    /**
     * Dry walkable OR surface-level water (shallow wading / surface swimming, head in dry air).
     */
    public static boolean isSurfaceOrDrySpot(ClientLevel level, BlockPos feetPos) {
        return isWalkableSpot(level, feetPos) || isSurfaceSwimSpot(level, feetPos);
    }

    /**
     * Any navigable spot for A* (dry ground, shallow wading water, or 3D swimming in water).
     */
    public static boolean isNavigableSpot(ClientLevel level, BlockPos feetPos) {
        return isWalkableSpot(level, feetPos) || isDeepSwimSpot(level, feetPos);
    }

    private static boolean isHandOpenableDoorOrGate(BlockState state) {
        return (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock)
                && RedstonePlacementRules.canOpenByHand(state);
    }

    private static boolean isClosedDoorOrGate(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return isHandOpenableDoorOrGate(state)
                && state.hasProperty(BlockStateProperties.OPEN)
                && !state.getValue(BlockStateProperties.OPEN);
    }

    private static boolean isSameDoorOrGate(ClientLevel level, BlockPos a, BlockPos b) {
        if (a.equals(b)) return true;
        BlockState sa = level.getBlockState(a);
        BlockState sb = level.getBlockState(b);
        return sa.getBlock() instanceof DoorBlock
                && sb.getBlock() == sa.getBlock()
                && a.getX() == b.getX()
                && a.getZ() == b.getZ()
                && Math.abs(a.getY() - b.getY()) <= 1;
    }

    private static boolean isClimbableBlock(BlockState state) {
        return state.getBlock() instanceof LadderBlock || state.getBlock() instanceof VineBlock;
    }

    public static boolean isClimbableSpot(ClientLevel level, BlockPos feetPos) {
        BlockState state = level.getBlockState(feetPos);
        return isClimbableBlock(state)
                && !isHazardousSpace(state)
                && !isUnsafeFluid(level, feetPos)
                && isPathHeadTraversable(level, feetPos.above());
    }

    private static boolean isPathPassable(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (isHandOpenableDoorOrGate(state) && level.getFluidState(pos).isEmpty() && !isHazardousSpace(state)) {
            return true;
        }
        if (!isHandOpenableDoorOrGate(level.getBlockState(pos.below())) && hasProtrudingBelowBarrier(level, pos)) {
            return false;
        }
        if (!state.getCollisionShape(level, pos).isEmpty() && !state.is(Blocks.SCAFFOLDING)) return false;
        return level.getFluidState(pos).isEmpty() && !isHazardousSpace(state);
    }

    private static boolean isPathHeadTraversable(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if ((isHandOpenableDoorOrGate(state) || isClimbableBlock(state))
                && !isHazardousSpace(state) && !isUnsafeFluid(level, pos)) {
            return true;
        }
        if (!isHandOpenableDoorOrGate(level.getBlockState(pos.below())) && hasProtrudingBelowBarrier(level, pos)) {
            return false;
        }
        if (!state.getCollisionShape(level, pos).isEmpty() && !state.is(Blocks.SCAFFOLDING)) return false;
        if (isHazardousSpace(state) || isDownwardBubbleColumn(state)) return false;
        return !isUnsafeFluid(level, pos);
    }

    private static boolean isPathFeetTraversable(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if ((isHandOpenableDoorOrGate(state) || isClimbableBlock(state))
                && !isHazardousSpace(state) && !isUnsafeFluid(level, pos)) {
            return true;
        }
        return isFeetTraversableBlock(level, pos);
    }

    private static boolean isPathDryWalkableSpot(ClientLevel level, BlockPos feetPos) {
        return hasSolidWalkableFloor(level, feetPos)
                && level.getFluidState(feetPos).isEmpty()
                && isPathFeetTraversable(level, feetPos)
                && isPathPassable(level, feetPos.above());
    }

    private static boolean isSurfaceOrDryForPath(ClientLevel level, BlockPos feetPos) {
        return isPathDryWalkableSpot(level, feetPos) || isSurfaceSwimSpot(level, feetPos);
    }

    private static boolean isNavigableForPath(ClientLevel level, BlockPos feetPos) {
        return isPathDryWalkableSpot(level, feetPos) || isDeepSwimSpot(level, feetPos);
    }

    private static boolean isHazardousSpace(BlockState state) {
        return state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.LAVA_CAULDRON)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.COBWEB)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.POINTED_DRIPSTONE)
                || state.is(Blocks.NETHER_PORTAL)
                || state.is(Blocks.END_PORTAL);
    }

    private static boolean isHazardousFloor(BlockState state) {
        return state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.POINTED_DRIPSTONE)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.LAVA)
                || state.is(Blocks.LAVA_CAULDRON);
    }
}