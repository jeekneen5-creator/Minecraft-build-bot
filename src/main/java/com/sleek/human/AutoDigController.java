package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.config.SleekSessionStore;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.RotationFreeze;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.conformance.StationaryGate;
import com.sleek.human.core.DigPlannerMath;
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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Human-like schematic & large-scale quarry excavator mirroring HumanPlacer's full cognitive,
 * kinematic, safety, and recovery architecture across two pickaxe modes:
 * - Normal Pickaxe (1x1): column/bench/section excavation with 3-block lookahead chains & best-tool upgrades.
 * - 3x3 Pickaxe: models 3x3 area-break planes perpendicular to the clicked face with explicit boundary-spill
 *   control and automatic 1x1 edge-trim fallback when planes hit bedrock, containers, lava, or borders.
 *
 * Uses sectioned dirty-cached 16x16x16 chunk scanning, unloaded-chunk safety, chest bulk-dump &
 * spare-tool/XP logistics, top-down serpentine macro quarry scheduling, safe lava-pocket plugging,
 * continuous sweep-carry mining, Fitts' Law aiming, and 3-tier adaptive unstuck recovery.
 */
public final class AutoDigController {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final long WALK_PLANNER_BUDGET_NANOS = 6_000_000L;
    private static final long STATS_SCAN_BUDGET_NANOS = 750_000L;
    private static final int AUTO_RESET_COOLDOWN_BLOCKS = 3;
    private static final long MAX_LONG_WALK_SUPPRESS_TICKS = 240L;

    private static final GizmoStyle STYLE_QUARRY_BOUNDS = GizmoStyle.stroke(0xCCF59E0B, 2.0f);
    private static final GizmoStyle STYLE_QUARRY_CORNER = GizmoStyle.strokeAndFill(0xFFF59E0B, 2.0f, 0x33F59E0B);
    private static final GizmoStyle STYLE_MACRO_SECTION = GizmoStyle.stroke(0x9938BDF8, 1.5f);
    private static final GizmoStyle STYLE_QUARRY_TARGET = GizmoStyle.strokeAndFill(0xFF34D399, 2.4f, 0x4234D399);

    private record DigTarget(
            BlockPos pos,
            Direction face,
            Vec3 hitPoint,
            int toolSlot,
            int blastYield,
            boolean effective3x3,
            double score
    ) {}

    private record FaceChoice(
            BlockHitResult hit,
            QuarryPlannerMath.BreakMode mode,
            int yield
    ) {}

    private record SectionStat(int remainingBlocks, int maxRemainingY, boolean unloaded) {}

    private static volatile boolean running = false;
    private static boolean chainToBuild = false;
    private static boolean diggingStandaloneQuarry = false;
    private static String statusText = "IDLE";

    // Server block-break rejection / rollback tracking (populated from Netty IO thread via ProtocolTrace)
    private static final int MAX_PENDING_RESTORES = 128;
    private static final ConcurrentLinkedQueue<BlockPos> pendingServerBlockRestores = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger pendingRestoreQueueCount = new AtomicInteger(0);
    private static final Map<BlockPos, Long> recentlyCompletedDigs = new HashMap<>();
    private static int serverRejectStreak = 0;
    private static long lastServerRejectTick = -1000L;

    // Standalone cuboid quarry bounds (persisted per-world via SleekSessionStore)
    private static BlockPos quarryPos1 = null;
    private static BlockPos quarryPos2 = null;
    private static ResourceKey<Level> quarryDimension = null;

    private static DigTarget activeTarget = null;
    private static BlockPos prevDugPos = null;
    private static BlockPos lastDugPos = null;
    private static Block lastDugBlock = null;
    private static Direction lastDugFace = null;
    private static int lastDugLayerY = Integer.MIN_VALUE;
    private static long lastDugSectorKey = Long.MIN_VALUE;
    private static int activeBenchTopY = Integer.MIN_VALUE;
    private static int activeBenchFloorY = Integer.MIN_VALUE;
    private static boolean stripAlongX = true;
    private static int ringSpiralDir = 1;
    private static boolean tunnelLaneActive = false;
    private static boolean tunnelLaneAlongX = true;
    private static int tunnelLaneDir = 1;
    private static int tunnelLaneCross = 0;
    private static int tunnelLaneCenterY = 0;
    private static long layerLockBypassUntilTick = -100L;
    private static int activeToolSlot = -1;
    private static int pendingToolSwapSlot = -1;
    private static boolean isBreakingActive = false;
    private static boolean sweepCarryAttack = false;
    private static int postBreakReleaseLag = 0;
    private static long lmbHoldStartTick = -1L;
    private static int lmbBlocksInHold = 0;
    private static DigPlannerMath.BreakPace activeBreakPace = DigPlannerMath.BreakPace.STANDARD;
    private static float activeDestroyProgress = 0.08f;
    private static float lastDugDestroyProgress = 0.08f;
    private static float expectedDestroyProgress = 0.08f;
    private static double activeBreakEstBias = 0.0;
    private static double activeLeadStartFrac = DigPlannerMath.VPT_ANTICIPATORY_LEAD_START_FRAC;
    private static boolean activeHadAnticipatoryLead = false;
    private static int pendingSweepReactTicks = 0;
    private static DigTarget pendingSweepReactTarget = null;
    private static int pendingAimDesyncTicks = 0;
    private static double pendingAimDesyncRadius = 0.44;
    private static boolean pendingAimDesyncCarry = false;
    private static boolean pendingEyeLeadSwap = false;
    private static long digAttemptCounter = 1L;
    private static double sessionVerticalBias = 0.0;
    private static boolean pendingBenchDropBreath = false;
    private static long lookMovedAtLocalTick = -1L;
    private static Vec3 activeWaterAnchor = null;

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
    private static double preferredDigDist = 3.25;
    private static double targetPreferredDigDist = 3.25;
    private static float focusPaceMult = 1.0f;
    private static float targetFocusPaceMult = 1.0f;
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

    // Subtle non-destructive human micro-behaviors (occasional ambient glance between mining bouts)
    private static boolean activeActionIsLookOnly = false;
    private static int lookOnlyHoldTicks = 0;
    private static long nextAllowedLookOnlyTick = 320L;
    private static Vec3 microHabitsTargetPt = null;
    private static long digSessionSalt = 0x517CC1B727220A95L;
    private static BlockPos approachGoalPos = null;
    private static int approachTicks = 0;
    private static double approachStopDist = 3.2;
    private static int approachMinHoldTicks = 0;
    private static int slowBlockRegripTargetHash = 0;
    private static int prematureLiftTargetHash = 0;
    private static int wrongToolRealizeTicks = 0;
    private static int wrongToolDesiredSlot = -1;
    private static int deferredMicroBreakBlocks = 0;
    private static int postRestWarmupBlocks = 5;
    private static int lastRestDurationTicks = 0;
    private static int session3x3PhaseX = 1;
    private static int session3x3PhaseZ = 1;
    private static long nextBagToolCheckTick = 0L;
    private static long nextHandoffCheckTick = 0L;
    private static long nextLookaheadCheckTick = 0L;
    private static long nextHazardEntityCheckTick = 0L;
    private static long nextNearbyPlayerCheckTick = 0L;

    // Swimming / breath & water stabilization
    private static int surfaceAirThreshold = 120;
    private static double waterBobTarget = 0.22;
    private static int waterBobTicks = 0;
    private static boolean waterTreadJumpDown = false;
    private static int waterTreadHoldTicks = 0;
    private static double waterStationDeadzone = 0.18;
    private static int bagDumpFreeSlotThreshold = 2;
    private static DigPlannerMath.WalkHandoffThresholds activeWalkHandoff =
            new DigPlannerMath.WalkHandoffThresholds(1.54, 3.55, 2.48, 0.68);

    // Auto-recovery & stall tracking (matches HumanPlacer's 3-tier cascade + soft restart)
    private static long lastProgressTick = 0L;
    private static long lastAutoResetTick = -400L;
    private static long lastSoftRestartTick = -400L;
    private static long lastBlacklistClearTick = -400L;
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
    private static QuarryPlannerMath.QuarryBounds cachedStatsBounds = null;
    private static final Map<QuarryPlannerMath.SectionCoord, SectionStat> sectionStats = new HashMap<>();
    private static final ArrayDeque<QuarryPlannerMath.SectionCoord> dirtySectionsQueue = new ArrayDeque<>();
    private static final Set<QuarryPlannerMath.SectionCoord> dirtySectionsSet = new HashSet<>();
    private static int cachedUnloadedSectionsCount = 0;
    private static int activeMacroSx = Integer.MIN_VALUE;
    private static int activeMacroSy = Integer.MIN_VALUE;
    private static int activeMacroSz = Integer.MIN_VALUE;

    // Safe lava-pocket plugging state
    private static BlockPos pendingLavaPlugPos = null;
    private static BlockPos pendingLavaSupportPos = null;
    private static Direction pendingLavaSupportFace = null;
    private static Vec3 pendingLavaHitPt = null;
    private static Item pendingLavaPlugItem = null;
    private static int lavaPlugAimTicks = 0;
    private static int lavaPlugSettleTicks = 0;
    private static int lavaPlugRequiredSettleTicks = 1;
    private static final Map<BlockPos, Long> badLavaPlugUntilTick = new HashMap<>();

    // Safe cave-floor hole patching state (bridges small dry cave gaps directly ahead on an active ring lane)
    private static BlockPos pendingCavePatchPos = null;
    private static BlockPos pendingCavePatchSupportPos = null;
    private static Direction pendingCavePatchSupportFace = null;
    private static Vec3 pendingCavePatchHitPt = null;
    private static Item pendingCavePatchItem = null;
    private static int cavePatchAimTicks = 0;
    private static int cavePatchSettleTicks = 0;
    private static int cavePatchRequiredSettleTicks = 1;
    private static int activeCavePatchMaxTicks = 26;
    private static final Map<BlockPos, Long> badCavePatchUntilTick = new HashMap<>();

    private static final Map<BlockPos, Long> skippedUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badStandUntilTick = new HashMap<>();
    private static final Map<QuarryPlannerMath.SectionCoord, Long> badMacroSectionUntilTick = new HashMap<>();
    private static BlockPos walkingToSpot = null;
    private static BlockPos walkingForTarget = null;
    private static QuarryPlannerMath.SectionCoord walkingForMacroSection = null;
    private static boolean recoveringWalk = false;
    private static BlockPos justArrivedSpot = null;
    private static long justArrivedSpotUntilTick = -100L;
    private static BlockPos justArrivedForTarget = null;
    private static boolean precisionCenteredCurrentArrival = false;
    private static int consecutiveWalkFailures = 0;
    private static int consecutiveNoDigWalks = 0;
    private static DigTarget peekedNextTarget = null;
    private static boolean digMoveW = false;
    private static boolean digMoveS = false;
    private static boolean digMoveA = false;
    private static boolean digMoveD = false;
    private static boolean digMoveSneak = false;
    private static boolean digMoveSprint = false;
    private static boolean prevKeyW = false;
    private static boolean prevKeyS = false;
    private static boolean prevKeyA = false;
    private static boolean prevKeyD = false;
    private static int digMovePlantedCooldownTicks = 0;
    private static int ledgeSneakHoldTicks = 0;
    private static double digMoveStopMargin = 1.15;
    private static int digMoveHoldTicks = 0;
    private static int staggerReleaseTicks = 0;
    private static boolean staggerW = false;
    private static boolean staggerS = false;
    private static boolean staggerA = false;
    private static boolean staggerD = false;
    private static int pendingOnsetKey = 0;
    private static BlockPos strayCrosshairPos = null;
    private static int strayCrosshairTicks = 0;
    private static int strayCrosshairReqTicks = 1;
    private static int offTargetGraceTicks = 0;
    private static int blockedAimTicks = 0;
    private static int activeTargetRetryCount = 0;
    private static int activeOffTargetReleaseThresh = 4;
    private static int activeOffTargetAbandonThresh = 9;
    private static int activeBlockedAimThresh = 4;
    private static int activeSweepAbortThresh = 18;
    private static int activeMaxAimTicks = 52;
    private static int activeLookOnlyMaxTicks = 24;
    private static int activeApproachMaxTicks = 34;
    private static double activeApproachHeadTurnDeg = 14.0;
    private static int activeLavaPlugMaxTicks = 26;
    private static long stationaryStuckThreshTicks = 160L;
    private static long noProgressStuckThreshTicks = 480L;

    private static void clearTransientDigSubstates() {
        activeBreakEstBias = 0.0;
        activeLeadStartFrac = DigPlannerMath.VPT_ANTICIPATORY_LEAD_START_FRAC;
        activeHadAnticipatoryLead = false;
        pendingSweepReactTicks = 0;
        pendingSweepReactTarget = null;
        pendingAimDesyncTicks = 0;
        pendingAimDesyncRadius = 0.44;
        pendingAimDesyncCarry = false;
        pendingEyeLeadSwap = false;
        wrongToolRealizeTicks = 0;
        wrongToolDesiredSlot = -1;
        pendingOnsetKey = 0;
        digMovePlantedCooldownTicks = 0;
        ledgeSneakHoldTicks = 0;
        prevKeyW = prevKeyS = prevKeyA = prevKeyD = false;
    }

    private static void refreshPerTargetNoiseAndThresholds(ClientLevel level, LocalPlayer player) {
        double fatigue = HumanRhythmEngine.getFatigueLevel();
        double vol = HumanRhythmEngine.getVolatilityScale();
        activeBreakEstBias = RNG.nextGaussian() * DigPlannerMath.computeBreakEstBiasSigma(fatigue, vol);
        activeLeadStartFrac = DigPlannerMath.computeStochasticLeadStartFrac(
                activeBreakPace, fatigue, RNG.nextGaussian());
        activeHadAnticipatoryLead = false;
        activeTargetRetryCount = 0;
        activeOffTargetReleaseThresh = HumanRhythmEngine.exGaussianTicksUnpaced(3.6, 0.7, 0.8, 3, 6);
        activeOffTargetAbandonThresh = Math.max(activeOffTargetReleaseThresh + 4,
                HumanRhythmEngine.exGaussianTicksUnpaced(8.6, 1.1, 1.3, 7, 12));
        activeBlockedAimThresh = HumanRhythmEngine.exGaussianTicksUnpaced(3.6, 0.7, 0.8, 3, 6);
        activeSweepAbortThresh = HumanRhythmEngine.exGaussianTicksUnpaced(17.5, 2.0, 2.5, 14, 24);
        boolean slipperyFloor = HumanNavigator.isStandingOnSlipperyFloor(level, player);
        activeMaxAimTicks = slipperyFloor
                ? HumanRhythmEngine.exGaussianTicksUnpaced(74.0, 5.5, 6.5, 64, 90)
                : HumanRhythmEngine.exGaussianTicksUnpaced(50.0, 4.5, 5.5, 42, 64);
    }

    private static long jitterBackoffTicks(long baseTicks) {
        double mult = 0.82 + RNG.nextDouble() * 0.36;
        return Math.max(15L, Math.round(baseTicks * mult));
    }

    private static Vec3 computeNaturalBlockPoint(BlockPos pos, Vec3 eye) {
        double hx = DigPlannerMath.computeDeterministicBlockJitter(
                pos.getX(), pos.getY(), pos.getZ(), digSessionSalt ^ 0x3141592653589793L, 0.26);
        double hy = DigPlannerMath.computeDeterministicBlockJitter(
                pos.getX(), pos.getY(), pos.getZ(), digSessionSalt ^ 0x2718281828459045L, 0.24);
        double hz = DigPlannerMath.computeDeterministicBlockJitter(
                pos.getX(), pos.getY(), pos.getZ(), digSessionSalt ^ 0x1618033988749895L, 0.26);
        double bx = pos.getX() + 0.5 + hx;
        double by = pos.getY() + 0.5 + hy;
        double bz = pos.getZ() + 0.5 + hz;
        if (eye != null) {
            // Pull gently toward the player-facing side of the block (distance & session-personality coupled)
            double dx = eye.x - bx;
            double dy = eye.y - by;
            double dz = eye.z - bz;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len > 1.0e-4) {
                double pullUnit = DigPlannerMath.computeDeterministicBlockJitter(
                        pos.getX(), pos.getY(), pos.getZ(), digSessionSalt ^ 0x428A2F98D728AE22L, 1.0);
                double centerBias = 1.0 / Math.max(0.65, HumanRhythmEngine.getJitterScale());
                double pull = DigPlannerMath.computeNaturalBlockPointPull(len, centerBias, pullUnit);
                bx = Mth.clamp(bx + (dx / len) * pull, pos.getX() + 0.14, pos.getX() + 0.86);
                by = Mth.clamp(by + (dy / len) * pull, pos.getY() + 0.14, pos.getY() + 0.86);
                bz = Mth.clamp(bz + (dz / len) * pull, pos.getZ() + 0.14, pos.getZ() + 0.86);
            }
        }
        return new Vec3(bx, by, bz);
    }

    private AutoDigController() {}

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
        if (pendingLavaPlugPos != null) return pendingLavaPlugPos;
        return activeTarget != null ? activeTarget.pos() : null;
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
        SleekClient.setPaused(false);
        running = true;
        diggingStandaloneQuarry = standaloneQuarry;
        chainToBuild = !standaloneQuarry && buildAfterwards;
        activeTarget = null;
        prevDugPos = null;
        lastDugPos = null;
        lastDugBlock = null;
        lastDugFace = null;
        lastDugLayerY = Integer.MIN_VALUE;
        lastDugSectorKey = Long.MIN_VALUE;
        activeBenchTopY = Integer.MIN_VALUE;
        activeBenchFloorY = Integer.MIN_VALUE;
        int[] startBounds = getDigBounds();
        if (startBounds != null) {
            int spanX = startBounds[3] - startBounds[0];
            int spanZ = startBounds[5] - startBounds[2];
            stripAlongX = spanX > spanZ || (spanX == spanZ && RNG.nextBoolean());
            LocalPlayer initPlayer = Minecraft.getInstance().player;
            if (initPlayer != null) {
                double cx = (startBounds[0] + startBounds[3] + 1) * 0.5;
                double cz = (startBounds[2] + startBounds[5] + 1) * 0.5;
                double rx = initPlayer.getX() - cx;
                double rz = initPlayer.getZ() - cz;
                Vec3 look = initPlayer.getLookAngle();
                double cross = rx * look.z - rz * look.x;
                ringSpiralDir = Math.abs(cross) > 0.25 ? (cross >= 0.0 ? 1 : -1) : (RNG.nextBoolean() ? 1 : -1);
            } else {
                ringSpiralDir = RNG.nextBoolean() ? 1 : -1;
            }
        } else {
            stripAlongX = RNG.nextBoolean();
            ringSpiralDir = RNG.nextBoolean() ? 1 : -1;
        }
        layerLockBypassUntilTick = -100L;
        thoughtPathTargets.clear();
        thoughtCandidatesScratch.clear();
        activeToolSlot = -1;
        pendingToolSwapSlot = -1;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        activeBreakPace = DigPlannerMath.BreakPace.STANDARD;
        activeDestroyProgress = 0.08f;
        lastDugDestroyProgress = 0.08f;
        lookMovedAtLocalTick = -1L;
        activeWaterAnchor = null;
        cooldownTicks = HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 0.9, 1, 6);
        hotbarSwapDelay = 0;
        aimTicks = 0;
        settleTicks = 0;
        miningTicks = 0;
        consecutiveBurst = 0;
        double initReach = ReachCheck.getBreakReach(4.2);
        preferredDigDist = DigPlannerMath.samplePreferredDigDist(initReach, HumanRhythmEngine.nextBeta(2.2, 2.4));
        targetPreferredDigDist = preferredDigDist;
        focusPaceMult = HumanRhythmEngine.softBoundFloat(0.92f + RNG.nextFloat() * 0.18f, 0.82f, 1.24f);
        targetFocusPaceMult = focusPaceMult;
        blocksUntilFocusShift = HumanLookController.exponentialTicks(55.0, 22, 120);

        float pauseChance = Math.max(0.0f, Math.min(1.0f, SleekConfig.get().pauseChance));
        float pauseScale = HumanRhythmEngine.getPauseScale();
        blocksUntilMicroBreak = pauseChance <= 0.02f
                ? Integer.MAX_VALUE
                : HumanLookController.exponentialTicks(
                        (22.0 / Math.max(0.25, pauseChance * 2.2)) / pauseScale, 12, 55);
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
        microHabitsTargetPt = null;
        digSessionSalt = RNG.nextLong();
        sessionVerticalBias = HumanRhythmEngine.softBound(RNG.nextGaussian() * 0.24, -0.50, 0.50);
        expectedDestroyProgress = 0.08f;
        pendingBenchDropBreath = false;
        stationaryStuckThreshTicks = HumanRhythmEngine.exGaussianTicksUnpaced(158.0, 14.0, 16.0, 138, 198);
        noProgressStuckThreshTicks = HumanRhythmEngine.exGaussianTicksUnpaced(470.0, 28.0, 32.0, 425, 550);
        clearTransientDigSubstates();
        approachGoalPos = null;
        approachTicks = 0;
        approachStopDist = DigPlannerMath.computeBenchApproachStopDist(initReach, preferredDigDist, RNG.nextGaussian());
        approachMinHoldTicks = 0;
        slowBlockRegripTargetHash = 0;
        prematureLiftTargetHash = 0;
        deferredMicroBreakBlocks = 0;
        postRestWarmupBlocks = 5;
        lastRestDurationTicks = 0;
        session3x3PhaseX = diggingStandaloneQuarry ? RNG.nextInt(3) : 1;
        session3x3PhaseZ = diggingStandaloneQuarry ? RNG.nextInt(3) : 1;
        nextBagToolCheckTick = localTick;
        digMoveSneak = false;
        digMoveSprint = false;
        digMoveStopMargin = HumanRhythmEngine.softBound(Math.min(1.48, preferredDigDist * 0.42), 1.04, 1.48);
        staggerReleaseTicks = 0;
        staggerW = staggerS = staggerA = staggerD = false;
        nextHandoffCheckTick = localTick + 1L;
        nextLookaheadCheckTick = localTick + 2L;
        nextHazardEntityCheckTick = localTick + 3L;
        nextNearbyPlayerCheckTick = localTick + 3L;

        surfaceAirThreshold = HumanRhythmEngine.exGaussianTicksUnpaced(118.0, 18.0, 24.0, 80, 195);
        waterBobTicks = 0;
        waterTreadJumpDown = false;
        waterTreadHoldTicks = 0;
        waterStationDeadzone = 0.14 + RNG.nextDouble() * 0.10;
        bagDumpFreeSlotThreshold = DigPlannerMath.sampleBagDumpFreeSlotThreshold(RNG, HumanRhythmEngine.getFatigueLevel());
        activeWalkHandoff = DigPlannerMath.sampleWalkHandoffThresholds(RNG, HumanRhythmEngine.getFatigueLevel());
        strayCrosshairReqTicks = 1;

        skippedUntilTick.clear();
        badStandUntilTick.clear();
        badLavaPlugUntilTick.clear();
        badCavePatchUntilTick.clear();
        badMacroSectionUntilTick.clear();
        pendingServerBlockRestores.clear();
        pendingRestoreQueueCount.set(0);
        recentlyCompletedDigs.clear();
        serverRejectStreak = 0;
        lastServerRejectTick = -1000L;
        tunnelLaneActive = false;
        clearPendingLavaPlug();
        clearPendingCaveFloorPatch();
        walkingToSpot = null;
        walkingForTarget = null;
        walkingForMacroSection = null;
        recoveringWalk = false;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100L;
        justArrivedForTarget = null;
        precisionCenteredCurrentArrival = false;
        consecutiveWalkFailures = 0;
        consecutiveNoDigWalks = 0;
        peekedNextTarget = null;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        offTargetGraceTicks = 0;
        blockedAimTicks = 0;
        activeTargetRetryCount = 0;
        digMoveHoldTicks = 0;
        cachedTotalDigBlocks = 0;
        cachedRemainingDigBlocks = 0;
        statsComputedAtTick = -100L;
        invalidateSectionCache();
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
        lastSoftRestartTick = localTick - 400L;
        lastBlacklistClearTick = localTick - 400L;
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
        diggingStandaloneQuarry = false;
        chainToBuild = false;
        activeTarget = null;
        prevDugPos = null;
        lastDugBlock = null;
        lastDugFace = null;
        lastDugLayerY = Integer.MIN_VALUE;
        lastDugSectorKey = Long.MIN_VALUE;
        activeBenchTopY = Integer.MIN_VALUE;
        activeBenchFloorY = Integer.MIN_VALUE;
        layerLockBypassUntilTick = -100L;
        thoughtPathTargets.clear();
        thoughtCandidatesScratch.clear();
        peekedNextTarget = null;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        offTargetGraceTicks = 0;
        blockedAimTicks = 0;
        activeTargetRetryCount = 0;
        pendingToolSwapSlot = -1;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        activeBreakPace = DigPlannerMath.BreakPace.STANDARD;
        activeDestroyProgress = 0.08f;
        lastDugDestroyProgress = 0.08f;
        expectedDestroyProgress = 0.08f;
        pendingBenchDropBreath = false;
        clearTransientDigSubstates();
        lookMovedAtLocalTick = -1L;
        activeWaterAnchor = null;
        waterTreadJumpDown = false;
        waterTreadHoldTicks = 0;
        strayCrosshairReqTicks = 1;
        pendingServerBlockRestores.clear();
        pendingRestoreQueueCount.set(0);
        recentlyCompletedDigs.clear();
        serverRejectStreak = 0;
        lastServerRejectTick = -1000L;
        tunnelLaneActive = false;
        clearPendingLavaPlug();
        clearPendingCaveFloorPatch();
        deepAfkPauseActive = false;
        deepAfkInitialTicks = 0;
        intentionalRestUntilTick = -100L;
        activeActionIsLookOnly = false;
        lookOnlyHoldTicks = 0;
        microHabitsTargetPt = null;
        approachGoalPos = null;
        approachTicks = 0;
        approachMinHoldTicks = 0;
        slowBlockRegripTargetHash = 0;
        prematureLiftTargetHash = 0;
        deferredMicroBreakBlocks = 0;
        postRestWarmupBlocks = 5;
        lastRestDurationTicks = 0;
        nextBagToolCheckTick = 0L;
        staggerReleaseTicks = 0;
        staggerW = staggerS = staggerA = staggerD = false;
        unexpectedGuiTicks = 0;
        walkingToSpot = null;
        walkingForTarget = null;
        walkingForMacroSection = null;
        recoveringWalk = false;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100L;
        justArrivedForTarget = null;
        precisionCenteredCurrentArrival = false;
        consecutiveWalkFailures = 0;
        consecutiveNoDigWalks = 0;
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
        pendingServerBlockRestores.clear();
        pendingRestoreQueueCount.set(0);
        recentlyCompletedDigs.clear();
        serverRejectStreak = 0;
        lastServerRejectTick = -1000L;
        tunnelLaneActive = false;
        clearPendingLavaPlug();
        clearPendingCaveFloorPatch();
        thoughtPathTargets.clear();
        peekedNextTarget = null;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        offTargetGraceTicks = 0;
        blockedAimTicks = 0;
        activeTargetRetryCount = 0;
        pendingToolSwapSlot = -1;
        layerLockBypassUntilTick = -100L;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        pendingBenchDropBreath = false;
        clearTransientDigSubstates();
        activeWaterAnchor = null;
        waterTreadJumpDown = false;
        waterTreadHoldTicks = 0;
        strayCrosshairReqTicks = 1;
        approachMinHoldTicks = 0;
        staggerReleaseTicks = 0;
        staggerW = staggerS = staggerA = staggerD = false;
        deepAfkPauseActive = false;
        deepAfkInitialTicks = 0;
        intentionalRestUntilTick = -100L;
        activeActionIsLookOnly = false;
        microHabitsTargetPt = null;
        approachGoalPos = null;
        approachTicks = 0;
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
                offTargetGraceTicks = 0;
                blockedAimTicks = 0;
                activeTargetRetryCount = 0;
                isBreakingActive = false;
                sweepCarryAttack = false;
                postBreakReleaseLag = 0;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                clearTransientDigSubstates();
                activeWaterAnchor = null;
                deepAfkPauseActive = false;
                deepAfkInitialTicks = 0;
                intentionalRestUntilTick = -100L;
                activeActionIsLookOnly = false;
                microHabitsTargetPt = null;
                approachGoalPos = null;
                approachTicks = 0;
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            activeActionIsLookOnly = false;
            approachGoalPos = null;
            approachTicks = 0;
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

        if (cfg.pauseOnNearbyPlayer && localTick >= nextNearbyPlayerCheckTick) {
            nextNearbyPlayerCheckTick = localTick + HumanRhythmEngine.exGaussianTicksUnpaced(5.2, 0.9, 1.1, 3, 9);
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            if (player.containerMenu != player.inventoryMenu && !SurvivalSupplyManager.isBusy()) {
                if ((localTick - lastInteractionClickTick) <= 8L) {
                    if (unexpectedGuiTicks == 0) {
                        unexpectedGuiCloseDelay = HumanRhythmEngine.exGaussianTicks(8.0, 1.4, 1.8, 6, 13);
                    }
                    if (++unexpectedGuiTicks >= unexpectedGuiCloseDelay) {
                        player.closeContainer();
                        if (activeTarget != null) {
                            skippedUntilTick.put(activeTarget.pos(), localTick + jitterBackoffTicks(160L));
                            activeTarget = null;
                        }
                        badStandUntilTick.put(HumanNavigator.getPlayerFeetPos(player), localTick + jitterBackoffTicks(180L));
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
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            statusText = SurvivalSupplyManager.getStatusText();
            return;
        }

        // Automatic inventory XP bottle repair check before starting/continuing mining
        if (!isBreakingActive && XpBottleRepairController.tryStartRepairIfNeeded(mc, player, activeToolSlot)) {
            releaseDigMovementKeys(mc);
            activeTarget = null;
            sweepCarryAttack = false;
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            statusText = XpBottleRepairController.isActive()
                    ? XpBottleRepairController.getStatusText()
                    : SurvivalSupplyManager.getStatusText();
            return;
        }

        // Drain server-side block restores (anti-bot/protection rollbacks) and escalate backoff naturally
        if (drainServerBlockRejections(mc, player, level)) {
            return;
        }

        // Natural post-break LMB release lag & continuous VPT sweep-carry:
        // Keep LMB held smoothly ONLY across open air (MISS) or the intended active/react target;
        // immediately release if live crosshair hits an unintended block (prevents START_DESTROY -> ABORT_DESTROY spam)
        // or an entity, out-of-reach, or protected/unsafe block.
        if (postBreakReleaseLag > 0) {
            postBreakReleaseLag--;
            boolean safeHold = (postBreakReleaseLag > 0 || sweepCarryAttack)
                    && isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true);
            if (!safeHold || (mc.hitResult instanceof BlockHitResult && mc.hitResult.getType() == HitResult.Type.BLOCK)) {
                postBreakReleaseLag = 0;
                sweepCarryAttack = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                HumanPlacer.releaseAttackKey(mc);
                HumanLookController.applyReleaseMicroLift(player);
            } else {
                HumanLookController.tickDigReactionCoast(player);
            }
        } else if (sweepCarryAttack && activeTarget != null && isBreakingActive) {
            if (!isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true)) {
                HumanPlacer.releaseAttackKey(mc);
                sweepCarryAttack = false;
                isBreakingActive = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
            } else if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                    && !bhr.getBlockPos().equals(activeTarget.pos())) {
                // Crosshair crossed a different block than activeTarget: release cleanly instead of
                // firing START_DESTROY_BLOCK -> ABORT_DESTROY_BLOCK on an unintended intermediate block.
                HumanPlacer.releaseAttackKey(mc);
                sweepCarryAttack = false;
                isBreakingActive = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
            } else if (mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS) {
                // Sweeping smoothly across open air between blocks: keep LMB held (zero attack packet sent in air)
                if (mc.options != null) {
                    mc.options.keyAttack.setDown(true);
                }
            }
        }

        // Always advance 1-tick diagonal key release & onset staggers BEFORE any early-return branches
        // (pendingSweepReactTicks / cooldownTicks) so staggered diagonal keys never get stuck held!
        tickStaggeredDigKeyRelease(mc);
        tickStaggeredDigKeyOnset(mc);

        // Natural 1-2 tick proprioceptive/visual break-confirmation lag before accelerating into
        // the next continuous LMB sweep-carry arc (eliminates 100% Tick-0 ballistic launch signature).
        if (pendingSweepReactTicks > 0) {
            boolean safeReactHold = isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true);
            boolean targetStillValid = pendingSweepReactTarget != null
                    && level.isLoaded(pendingSweepReactTarget.pos())
                    && needsExcavation(level, pendingSweepReactTarget.pos(), level.getBlockState(pendingSweepReactTarget.pos()));
            if (!safeReactHold || !targetStillValid) {
                pendingSweepReactTicks = 0;
                pendingSweepReactTarget = null;
                sweepCarryAttack = false;
                isBreakingActive = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                HumanPlacer.releaseAttackKey(mc);
            } else if (--pendingSweepReactTicks <= 0) {
                DigTarget launchTarget = pendingSweepReactTarget;
                pendingSweepReactTarget = null;
                if (mc.options != null) {
                    mc.options.keyAttack.setDown(true);
                }
                beginAimAtTarget(mc, player, level, cfg, launchTarget, true);
                updateDigMovement(mc, player, level, cfg);
                return;
            } else {
                // Coast gently with damped pre-break inertia during the confirmation dwell instead of freezing at 0 deg/t
                HumanLookController.tickDigReactionCoast(player);
                if (mc.hitResult instanceof BlockHitResult bhr
                        && bhr.getType() == HitResult.Type.BLOCK
                        && bhr.getBlockPos().equals(pendingSweepReactTarget.pos())) {
                    HumanPlacer.performLegitAttackBlock(mc, player, bhr.getBlockPos(), bhr.getDirection(),
                            false, ClickArbiter.Source.AUTO_DIG);
                } else if (mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS) {
                    if (mc.options != null) {
                        mc.options.keyAttack.setDown(true);
                    }
                } else {
                    // Crosshair rests on an unintended block: lift LMB cleanly to avoid abort spam
                    HumanPlacer.releaseAttackKey(mc);
                }
                return;
            }
        }

        // Drain dirty section scanner smoothly within strict ~0.75ms/tick budget
        stepSectionStatsIfNeeded(level);

        // Chest logistics: dump mined bulk items when bag is nearly full (organic per-bout slot threshold)
        if (!isBreakingActive && !player.hasInfiniteMaterials() && SurvivalSupplyManager.getTaggedCount() > 0) {
            Inventory digInv = player.getInventory();
            int freeSlots = SurvivalSupplyManager.getFreeBagSlots(digInv);
            boolean preserveBp = chainToBuild || BlueprintManager.hasPlacement();
            boolean needDump = cfg.autoDumpDigInventory && freeSlots <= bagDumpFreeSlotThreshold
                    && SurvivalSupplyManager.hasDumpableDigItems(player, preserveBp);
            boolean needFood = cfg.autoEat && SurvivalSupplyManager.needsFoodFromChest(mc);
            if (needDump || needFood) {
                if (SurvivalSupplyManager.tryStartDigLogistics(mc, needDump, true, needFood, preserveBp)) {
                    if (needDump) {
                        bagDumpFreeSlotThreshold = DigPlannerMath.sampleBagDumpFreeSlotThreshold(
                                RNG, HumanRhythmEngine.getFatigueLevel());
                    }
                    HumanPlacer.releaseAttackKey(mc);
                    releaseDigMovementKeys(mc);
                    activeTarget = null;
                    clearPendingLavaPlug();
                    sweepCarryAttack = false;
                    statusText = SurvivalSupplyManager.getStatusText();
                    return;
                }
            }
        }

        // 3-tier adaptive unstuck recovery monitor (matches HumanPlacer)
        if (checkAndRunDigAutoRecovery(mc, player, level)) {
            return;
        }

        // Handle active navigation to next excavation spots (with pre-arrival tool prep,
        // anticipatory gaze, safe early-reach handoff, and full recovery-reposition tracking)
        if (HumanNavigator.isMoving()) {
            if (isBreakingActive || sweepCarryAttack) {
                HumanPlacer.releaseAttackKey(mc);
                isBreakingActive = false;
                sweepCarryAttack = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
            }
            activeWaterAnchor = null;
            digMoveHoldTicks = 0;
            digMoveW = false;
            digMoveS = false;
            digMoveA = false;
            digMoveD = false;

            boolean handoffReady = false;
            if (!recoveringWalk
                    && localTick >= nextHandoffCheckTick
                    && player.onGround()
                    && !player.isInWater()
                    && walkingToSpot != null
                    && !HumanNavigator.isAdjacentToLava(level, HumanNavigator.getPlayerFeetPos(player))) {
                nextHandoffCheckTick = localTick + HumanRhythmEngine.exGaussianTicksUnpaced(2.8, 0.65, 0.75, 2, 6);
                double maxReach = ReachCheck.getBreakReach(4.2);
                double remDist = Math.hypot(walkingToSpot.getX() + 0.5 - player.getX(), walkingToSpot.getZ() + 0.5 - player.getZ());
                boolean nearGoal = remDist <= activeWalkHandoff.nearGoalDist()
                        && Math.abs(walkingToSpot.getY() - player.getY()) <= 0.75;
                boolean enRoute = remDist > activeWalkHandoff.enRouteMinDist();
                if (nearGoal || enRoute) {
                    DigTarget early = findBestVisibleDigTarget(player, level, cfg);
                    BlockPos feetUnder = HumanNavigator.getPlayerFeetPos(player).below();
                    double earlyDist = early != null ? player.getEyePosition().distanceTo(early.hitPoint()) : Double.MAX_VALUE;
                    double handoffDistCap = nearGoal
                            ? Math.min(maxReach - 0.35, preferredDigDist + 0.40)
                            : Math.min(maxReach - 0.50, preferredDigDist + 0.25);
                    if (early != null && !early.pos().equals(feetUnder)
                            && earlyDist <= handoffDistCap
                            && (nearGoal || Math.abs(early.pos().getY() - player.getBlockY()) <= 2)) {
                        HumanNavigator.stop(mc);
                        walkingToSpot = null;
                        walkingForTarget = null;
                        walkingForMacroSection = null;
                        justArrivedSpot = null;
                        justArrivedForTarget = null;
                        consecutiveWalkFailures = 0;
                        cooldownTicks = 0;
                        handoffReady = true;
                    }
                }
            }
            if (!handoffReady) {
                // Pre-arrival hotbar tool preparation & anticipatory gaze on final approach when visible
                if (!recoveringWalk && walkingForTarget != null && walkingToSpot != null
                        && !HumanNavigator.isAdjacentToLava(level, HumanNavigator.getPlayerFeetPos(player))) {
                    double remSq = player.position().distanceToSqr(
                            walkingToSpot.getX() + 0.5, walkingToSpot.getY(), walkingToSpot.getZ() + 0.5);
                    double prepDist = activeWalkHandoff.prepToolDist();
                    double preAimDist = activeWalkHandoff.preAimDist();
                    if (remSq <= prepDist * prepDist && level.isLoaded(walkingForTarget)) {
                        BlockState upcomingState = level.getBlockState(walkingForTarget);
                        if (needsExcavation(level, walkingForTarget, upcomingState)) {
                            int prepSlot = HumanPlacer.findBestToolHotbarSlot(level, walkingForTarget, player.getInventory(), upcomingState);
                            if (prepSlot >= 0 && player.getInventory().getSelectedSlot() != prepSlot) {
                                HumanHotbarController.stepTowardSlot(player, prepSlot, false);
                            }
                            if (!HumanLookController.isActive() && player.onGround()
                                    && remSq <= preAimDist * preAimDist
                                    && Math.abs(walkingToSpot.getY() - player.getY()) <= 0.35) {
                                BlockPos feetUnder = HumanNavigator.getPlayerFeetPos(player).below();
                                FaceChoice preFace = findBestVisibleDigFaceResult(
                                        level, player, player.getEyePosition(), feetUnder, walkingForTarget,
                                        upcomingState, ReachCheck.getBreakReach(4.2), cfg.dig3x3Mode, cfg.dig3x3AllowBoundarySpill);
                                if (preFace != null) {
                                    double rad = RedstonePlacementRules.estimateAimTargetRadius(level, walkingForTarget, preFace.hit().getDirection());
                                    DigPlannerMath.BreakPace prePace = DigPlannerMath.classifyBreakPace(
                                            upcomingState.getDestroyProgress(player, level, walkingForTarget));
                                    HumanLookController.aimAtDigSweep(preFace.hit().getLocation(), rad, false, cfg.buildSpeed, prePace);
                                }
                            }
                        }
                    }
                }
                if (HumanLookController.isActive()) {
                    lookMovedAtLocalTick = localTick;
                    HumanLookController.tick(player);
                }

                statusText = recoveringWalk ? "RECOVERING..." : "WALKING TO DIG";
                boolean done = HumanNavigator.tick(mc);
                if (!done) return;

                boolean wasRecoveringWalk = recoveringWalk;
                BlockPos failedSpotSnap = walkingToSpot;
                BlockPos failedTargetSnap = walkingForTarget;
                QuarryPlannerMath.SectionCoord finishedMacroSec = walkingForMacroSection;
                recoveringWalk = false;
                walkingForMacroSection = null;

                if (wasRecoveringWalk && !HumanNavigator.didLastWalkFail()) {
                    walkingToSpot = null;
                    walkingForTarget = null;
                    justArrivedSpot = null;
                    justArrivedForTarget = null;
                    softRestartDigger(mc, "reposition complete");
                    return;
                }

                if (HumanNavigator.didLastWalkFail()) {
                    if (failedSpotSnap != null) badStandUntilTick.put(failedSpotSnap, localTick + jitterBackoffTicks(220L));
                    if (failedTargetSnap != null) skippedUntilTick.put(failedTargetSnap, localTick + jitterBackoffTicks(110L));
                    if (finishedMacroSec != null) badMacroSectionUntilTick.put(finishedMacroSec, localTick + jitterBackoffTicks(200L));
                    justArrivedForTarget = null;
                    walkingToSpot = null;
                    walkingForTarget = null;
                    if (!wasRecoveringWalk) {
                        consecutiveWalkFailures++;
                        consecutiveNoDigWalks++;
                        if (QuarryPlannerMath.shouldTriggerWalkLoopRecovery(
                                consecutiveWalkFailures, consecutiveNoDigWalks, localTick - lastProgressTick)) {
                            autoRecoverDigger(mc, "repeated walk stalls",
                                    failedTargetSnap, failedSpotSnap, finishedMacroSec);
                            return;
                        }
                    }
                } else {
                    consecutiveWalkFailures = 0;
                    if (walkingForTarget == null) {
                        consecutiveNoDigWalks++;
                    }
                    justArrivedForTarget = walkingForTarget;
                    if (walkingToSpot != null) {
                        if (!walkingToSpot.equals(justArrivedSpot)) {
                            precisionCenteredCurrentArrival = false;
                        }
                        justArrivedSpot = walkingToSpot;
                        justArrivedSpotUntilTick = localTick + jitterBackoffTicks(45L);
                    }
                    walkingToSpot = null;
                    walkingForTarget = null;
                }
                cooldownTicks = Math.max(cooldownTicks, HumanRhythmEngine.exGaussianTicks(2.2, 0.55, 0.70, 1, 4));
                return;
            }
        }

        // Detect block-break completion BEFORE ticking HumanLookController so continuous sweeps start
        // gliding toward the next block on Tick 0 itself (zero wasted frozen tick and zero bogus
        // START_DESTROY_BLOCK -> ABORT_DESTROY_BLOCK hit on an out-of-bounds background floor/wall!).
        if (activeTarget != null && !activeActionIsLookOnly && cooldownTicks == 0 && hotbarSwapDelay == 0) {
            BlockPos curPos = activeTarget.pos();
            BlockState curSt = level.getBlockState(curPos);
            if (!needsExcavation(level, curPos, curSt)) {
                boolean sweptImmediately = handleCompletedDigTarget(mc, player, level, cfg);
                if (HumanLookController.isActive()) {
                    lookMovedAtLocalTick = localTick;
                }
                HumanLookController.tick(player);
                if (sweptImmediately) {
                    updateDigMovement(mc, player, level, cfg);
                }
                return;
            }
        }

        // Tick look trajectory at most once per game tick for everything below
        if (HumanLookController.isActive()) {
            lookMovedAtLocalTick = localTick;
        }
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
                stabilizeWaterAndIceIfNeeded(mc, player, level, true);
                return;
            }
            // Short natural hand-lift pause before starting the next sweep (never frozen staring after aiming)
            stabilizeWaterAndIceIfNeeded(mc, player, level, activeTarget == null);
            if (activeTarget != null) {
                updateDigMovement(mc, player, level, cfg);
            }
            return;
        }

        // Tick smooth authentic hotbar scroll/hotkey reach every tick until tool arrives in hand
        if (pendingToolSwapSlot >= 0) {
            if (HumanHotbarController.stepTowardSlot(player, pendingToolSwapSlot, false)) {
                pendingToolSwapSlot = -1;
                hotbarSwapDelay = Math.max(hotbarSwapDelay,
                        HumanRhythmEngine.exGaussianTicks(0.9 + (1.0 - cfg.buildSpeed) * 0.85, 0.35, 0.45, 0, 3));
            } else {
                stabilizeWaterAndIceIfNeeded(mc, player, level, activeTarget == null);
                updateDigMovement(mc, player, level, cfg);
                return;
            }
        }

        if (hotbarSwapDelay > 0) {
            // True parallel hand-eye overlap: when eyes lead the tool swap by 1 tick (-1), begin slewing
            // smoothly on the final hotbar delay tick while still strictly forbidding clicks until swap finishes.
            if (pendingEyeLeadSwap && hotbarSwapDelay == 1 && activeTarget != null && !HumanLookController.isActive()) {
                pendingEyeLeadSwap = false;
                HumanLookController.aimAtDigSweep(
                        activeTarget.hitPoint(), pendingAimDesyncRadius, false,
                        cfg.buildSpeed, activeBreakPace);
                if (lookMovedAtLocalTick != localTick) {
                    aimTicks++;
                    lookMovedAtLocalTick = localTick;
                    HumanLookController.tick(player);
                }
            }
            hotbarSwapDelay--;
            stabilizeWaterAndIceIfNeeded(mc, player, level, activeTarget == null);
            updateDigMovement(mc, player, level, cfg);
            return;
        }

        if (pendingEyeLeadSwap && activeTarget != null && !HumanLookController.isActive()) {
            pendingEyeLeadSwap = false;
            HumanLookController.aimAtDigSweep(
                    activeTarget.hitPoint(), pendingAimDesyncRadius, false,
                    cfg.buildSpeed, activeBreakPace);
            if (lookMovedAtLocalTick != localTick) {
                aimTicks++;
                lookMovedAtLocalTick = localTick;
                HumanLookController.tick(player);
            }
        }

        // Hand-eye desynchronization: when hotbar swap led the camera sweep by 1-2 ticks, launch sweep cleanly
        if (pendingAimDesyncTicks > 0) {
            if (activeTarget == null) {
                pendingAimDesyncTicks = 0;
            } else if (--pendingAimDesyncTicks <= 0) {
                HumanLookController.aimAtDigSweep(
                        activeTarget.hitPoint(), pendingAimDesyncRadius, pendingAimDesyncCarry,
                        cfg.buildSpeed, activeBreakPace);
                if (lookMovedAtLocalTick != localTick) {
                    aimTicks++;
                    lookMovedAtLocalTick = localTick;
                    HumanLookController.tick(player);
                }
            }
        }

        // Rare natural ambient glance between mining bouts
        if (activeActionIsLookOnly) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            if (++aimTicks > activeLookOnlyMaxTicks) {
                activeActionIsLookOnly = false;
                microHabitsTargetPt = null;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(2.2, 0.6, 0.8, 1, 5);
                return;
            }
            if (HumanLookController.isFullySettled(2.8f) && --lookOnlyHoldTicks <= 0) {
                nextAllowedLookOnlyTick = localTick + HumanRhythmEngine.exponentialTicks(260.0, 120, 520);
                activeActionIsLookOnly = false;
                microHabitsTargetPt = null;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(2.0, 0.5, 0.7, 1, 4);
            }
            return;
        }

        // Continue mining current active target
        if (activeTarget != null) {
            approachGoalPos = null;
            approachTicks = 0;
            clearPendingLavaPlug();
            clearPendingCaveFloorPatch();
            boolean allowIceBrake = !isBreakingActive && !digMoveW && !digMoveS && !digMoveA && !digMoveD;
            stabilizeWaterAndIceIfNeeded(mc, player, level, allowIceBrake);
            tickActiveDigTarget(mc, player, level, cfg);
            return;
        }

        // Safe lava-pocket plugging so large quarries don't leave giant unmined lava/stone pillars
        if (cfg.autoPlugDigLava && tryPlugNearbyExposedLava(mc, player, level, cfg)) {
            approachGoalPos = null;
            approachTicks = 0;
            clearPendingCaveFloorPatch();
            return;
        }

        // Bridge small dry cave floor holes directly ahead on the active ring lane so we keep tunneling around the layer
        if (tryPatchCaveFloorGap(mc, player, level, cfg)) {
            approachGoalPos = null;
            approachTicks = 0;
            return;
        }

        // Select next reachable excavation block (1x1 or 3x3 mode) & refresh Thought-Path Preview
        DigTarget next = findBestVisibleDigTarget(player, level, cfg);
        if (next != null) {
            approachGoalPos = null;
            approachTicks = 0;
            justArrivedForTarget = null;
            justArrivedSpot = null;
            if (beginAimAtTarget(mc, player, level, cfg, next, true)) {
                return;
            }
        } else {
            thoughtPathTargets.clear();
        }

        // Release attack key if nothing is immediately reachable
        if (sweepCarryAttack || isBreakingActive) {
            HumanPlacer.releaseAttackKey(mc);
            sweepCarryAttack = false;
            isBreakingActive = false;
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
        }
        peekedNextTarget = null;

        // Natural face-forward step-up toward nearby bench blocks (1.0–4.6b on flat walkable ground)
        // WITHOUT whipping the camera away into A* pathfinding every 2–3 blocks!
        if (!ScaffoldController.isOnTower() && tryFaceForwardBenchApproach(mc, player, level, cfg)) {
            return;
        }
        approachGoalPos = null;
        approachTicks = 0;
        releaseDigMovementKeys(mc);

        // If a previous A* walk arrived with nothing diggable right there, defer that vantage cleanly
        // (no robotic second "precision re-center" micro-walk onto exact x+0.5, z+0.5!).
        if (justArrivedForTarget != null) {
            BlockPos arriveTargetSnap = justArrivedForTarget;
            BlockPos arriveSpotSnap = justArrivedSpot;
            QuarryPlannerMath.SectionCoord arriveSec = new QuarryPlannerMath.SectionCoord(
                    arriveTargetSnap.getX() >> 4, arriveTargetSnap.getY() >> 4, arriveTargetSnap.getZ() >> 4);
            if (justArrivedSpot != null) {
                badStandUntilTick.put(justArrivedSpot, localTick + jitterBackoffTicks(180L));
            }
            skippedUntilTick.put(arriveTargetSnap, localTick + jitterBackoffTicks(95L));
            justArrivedForTarget = null;
            justArrivedSpot = null;
            consecutiveNoDigWalks++;
            if (QuarryPlannerMath.shouldTriggerWalkLoopRecovery(
                    consecutiveWalkFailures, consecutiveNoDigWalks, localTick - lastProgressTick)) {
                autoRecoverDigger(mc, "arrived at vantage with no diggable block",
                        arriveTargetSnap, arriveSpotSnap, arriveSec);
                return;
            }
        } else if (justArrivedSpot != null) {
            badStandUntilTick.put(justArrivedSpot, localTick + jitterBackoffTicks(140L));
            justArrivedSpot = null;
            if (QuarryPlannerMath.shouldTriggerWalkLoopRecovery(
                    consecutiveWalkFailures, consecutiveNoDigWalks, localTick - lastProgressTick)) {
                autoRecoverDigger(mc, "repeated zero-dig walks", null, null, null);
                return;
            }
        }

        // After exhausting all reachable blocks from an elevated tower, check lower layers in reach before stepping off
        if (ScaffoldController.isOnTower()) {
            if (localTick >= layerLockBypassUntilTick) {
                layerLockBypassUntilTick = localTick + jitterBackoffTicks(35L);
                DigTarget relaxedTowerTarget = findBestVisibleDigTarget(player, level, cfg);
                if (relaxedTowerTarget != null && beginAimAtTarget(mc, player, level, cfg, relaxedTowerTarget, true)) {
                    return;
                }
            }
            if (tryWalkToNextDigSpot(player, level, cfg, false)) {
                ScaffoldController.releaseActiveTower();
                return;
            }
            if (cfg.cleanupTempSolidBlocks || cfg.cleanupScaffolding) {
                ScaffoldController.beginCleanup(mc);
            } else {
                ScaffoldController.beginDescendAndLeave(mc);
            }
            statusText = ScaffoldController.getStatusText();
            return;
        }

        // Walk to next reachable excavation vantage spot (includes section scheduler, waypoint march & high remnants)
        if (tryWalkToNextDigSpot(player, level, cfg, true)) {
            if (!ScaffoldController.isBusy() && !WaterClutchController.isBusy()) {
                statusText = "WALKING TO DIG";
            }
            return;
        }

        // Check if excavation is completely finished — NEVER complete while sections remain dirty or unloaded!
        recomputeDigStats(level, false);
        if (QuarryPlannerMath.isCompletionAllowed(
                cachedRemainingDigBlocks, cachedUnloadedSectionsCount, dirtySectionsSet.size())) {
            // Reclaim temporary quarry towers/pillars before finishing
            BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
            Set<BlockPos> pocketCheck = HumanNavigator.floodWalkableArea(level, feetNow, 260);
            boolean pocketDone = !HumanNavigator.didLastFloodTimeOut() && pocketCheck.size() < 260;
            if (cfg.cleanupTempSolidBlocks && ScaffoldController.hasPendingTempSolidCleanup(level)) {
                if (ScaffoldController.tryStartTempSolidCleanup(mc, pocketCheck, pocketDone)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
            }
            if (cfg.cleanupScaffolding && ScaffoldController.hasPendingCleanupTowers(level)) {
                if (ScaffoldController.tryStartFinalCleanup(mc)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
            }

            boolean shouldBuild = !diggingStandaloneQuarry && chainToBuild;
            boolean wasQuarry = diggingStandaloneQuarry;
            stop();
            if (shouldBuild) {
                mc.gui.hud.setOverlayMessage(Component.literal("§a[Sleek] Area cleared — starting build!"), false);
                HumanPlacer.start();
            } else if (wasQuarry) {
                mc.gui.hud.setOverlayMessage(Component.literal("§a[Sleek] Quarry excavation complete!"), false);
            } else {
                mc.gui.hud.setOverlayMessage(Component.literal("§a[Sleek] Underground area cleared!"), false);
            }
            return;
        }

        if (cachedRemainingDigBlocks <= 0 && !dirtySectionsSet.isEmpty()) {
            statusText = "SCANNING AREA";
            cooldownTicks = 2;
            return;
        }

        if (cachedRemainingDigBlocks <= 0 && cachedUnloadedSectionsCount > 0) {
            if (tryWalkTowardPendingUnloadedSection(player, level)) {
                statusText = "APPROACHING CHUNKS";
                return;
            }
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
        if (EnderPearlEscapeController.tryPlanEscape(mc, player, level, pocket, pocketComplete, getActiveRegionAnchor())) {
            statusText = EnderPearlEscapeController.isBusy()
                    ? EnderPearlEscapeController.getStatusText()
                    : SurvivalSupplyManager.getStatusText();
            return;
        }

        // Otherwise prune/clear temporary backoffs -> soft-restart -> relax layer lock -> report unreachable
        skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badStandUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badLavaPlugUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badMacroSectionUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());

        if ((!skippedUntilTick.isEmpty() || !badStandUntilTick.isEmpty()
                || !badLavaPlugUntilTick.isEmpty() || !badMacroSectionUntilTick.isEmpty())
                && localTick - lastBlacklistClearTick >= 110L) {
            lastBlacklistClearTick = localTick;
            skippedUntilTick.clear();
            badStandUntilTick.clear();
            badLavaPlugUntilTick.clear();
            badMacroSectionUntilTick.clear();
            HumanNavigator.softReset(mc);
            cooldownTicks = HumanRhythmEngine.exGaussianTicks(9.5, 2.2, 3.0, 6, 16);
        } else if (localTick - lastProgressTick >= 120L && localTick - lastSoftRestartTick >= 200L) {
            softRestartDigger(mc, "planner/pathfinding stall");
        } else if (localTick >= layerLockBypassUntilTick) {
            layerLockBypassUntilTick = localTick + jitterBackoffTicks(200L);
            SleekClient.debugLog("[Sleek] Temporarily relaxing top-layer lock to break digger stall");
            statusText = "RECALCULATING...";
            cooldownTicks = HumanRhythmEngine.exGaussianTicks(3.8, 0.9, 1.2, 2, 7);
        } else {
            statusText = "CANT REACH DIG";
            cooldownTicks = HumanRhythmEngine.exGaussianTicks(16.0, 4.0, 5.0, 10, 32);
        }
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

        if (!player.getAbilities().invulnerable && localTick >= nextHazardEntityCheckTick) {
            nextHazardEntityCheckTick = localTick + HumanRhythmEngine.exGaussianTicksUnpaced(5.0, 0.9, 1.0, 3, 8);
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
                    Mob.class,
                    player.getBoundingBox().inflate(4.0),
                    m -> m.isAlive()
                            && ((m instanceof Monster && !(m instanceof NeutralMob))
                                || (m instanceof NeutralMob && (m.isAggressive() || player.getLastHurtByMob() == m)))
                            && m.distanceToSqr(player) <= 3.8 * 3.8
                            && player.hasLineOfSight(m));
            if (!hostiles.isEmpty()) {
                Mob hostile = hostiles.getFirst();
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
        boolean preserveBp = chainToBuild || BlueprintManager.hasPlacement();

        // Survival backpack tool upgrade intelligence (pulls Diamond/Netherite/fast tools from bag!)
        // Throttled with an organic recognition beat so inventory swaps don't fire instantaneously on tick 0 of every block.
        if (!player.hasInfiniteMaterials() && localTick >= nextBagToolCheckTick) {
            Item betterBagTool = SurvivalSupplyManager.findBetterToolInBag(level, next.pos(), inv, targetState);
            if (betterBagTool != null && SurvivalSupplyManager.tryStartBagSwap(mc, betterBagTool)) {
                nextBagToolCheckTick = localTick + HumanRhythmEngine.exGaussianTicksUnpaced(8.0, 2.0, 2.5, 5, 16);
                HumanPlacer.releaseAttackKey(mc);
                releaseDigMovementKeys(mc);
                sweepCarryAttack = false;
                isBreakingActive = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                activeTarget = null;
                statusText = SurvivalSupplyManager.getStatusText();
                return true;
            }
            nextBagToolCheckTick = localTick + HumanRhythmEngine.exGaussianTicksUnpaced(5.0, 1.3, 1.8, 2, 11);
        }

        ItemStack chosenTool = inv.getItem(next.toolSlot());
        if (!player.hasInfiniteMaterials() && XpBottleRepairController.isToolCriticallyLow(chosenTool)) {
            if (XpBottleRepairController.tryStartRepairIfNeeded(mc, player, next.toolSlot())) {
                statusText = XpBottleRepairController.isActive() ? "REPAIRING TOOL" : "FETCHING XP";
                return true;
            }
            if (SurvivalSupplyManager.tryStartDigLogistics(mc, false, true, false, preserveBp)) {
                HumanPlacer.releaseAttackKey(mc);
                releaseDigMovementKeys(mc);
                sweepCarryAttack = false;
                isBreakingActive = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                activeTarget = null;
                statusText = SurvivalSupplyManager.getStatusText();
                return true;
            }
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            sweepCarryAttack = false;
            isBreakingActive = false;
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            statusText = "TOOL LOW — NEED XP";
            cooldownTicks = HumanRhythmEngine.exGaussianTicks(18.0, 4.0, 5.0, 12, 30);
            return true;
        }

        if (!player.hasInfiniteMaterials() && targetState.requiresCorrectToolForDrops()
                && !chosenTool.isCorrectToolForDrops(targetState)
                && SurvivalSupplyManager.getTaggedCount() > 0) {
            if (SurvivalSupplyManager.tryStartDigLogistics(mc, false, true, false, preserveBp)) {
                HumanPlacer.releaseAttackKey(mc);
                releaseDigMovementKeys(mc);
                sweepCarryAttack = false;
                isBreakingActive = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                activeTarget = null;
                statusText = SurvivalSupplyManager.getStatusText();
                return true;
            }
        }

        int curSelectedSlot = inv.getSelectedSlot();
        int effectiveSlot = next.toolSlot();
        boolean toolSwitched = curSelectedSlot != effectiveSlot;
        wrongToolRealizeTicks = 0;
        wrongToolDesiredSlot = -1;

        // Occasional human wrong-tool realization lag (1-3 ticks) on safe non-drop-requiring soft blocks
        // (e.g., hitting surprise dirt/gravel with pickaxe briefly before realizing and swapping to shovel).
        if (cfg.microMistakes && toolSwitched && !targetState.requiresCorrectToolForDrops()
                && !(targetState.is(Blocks.GRASS_BLOCK) || targetState.is(Blocks.MYCELIUM) || targetState.is(Blocks.PODZOL))) {
            ItemStack curStack = inv.getItem(curSelectedSlot);
            boolean curSafe = player.hasInfiniteMaterials() || !XpBottleRepairController.isToolCriticallyLow(curStack);
            float curProg = targetState.getDestroyProgress(player, level, next.pos());
            if (curSafe && curProg >= 0.04f && curProg < 0.80f) {
                int realize = DigPlannerMath.computeWrongToolRealizationTicks(
                        consecutiveBurst >= 2 || sweepCarryAttack,
                        HumanRhythmEngine.getFatigueLevel(),
                        HumanRhythmEngine.getVolatilityScale(),
                        RNG.nextDouble());
                if (realize > 0) {
                    wrongToolRealizeTicks = realize;
                    wrongToolDesiredSlot = effectiveSlot;
                    effectiveSlot = curSelectedSlot;
                    toolSwitched = false;
                }
            }
        }

        int handEyeDesync = 0;
        pendingEyeLeadSwap = false;
        if (toolSwitched) {
            HumanPlacer.releaseAttackKey(mc);
            sweepCarryAttack = false;
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            consecutiveBurst = 0;
            int matSwitchCost = HumanRhythmEngine.materialSwitchCostTicks(false);
            handEyeDesync = DigPlannerMath.computeSignedHandEyeOverlapTicks(RNG, true, HumanRhythmEngine.getFatigueLevel());
            if (HumanHotbarController.stepTowardSlot(player, effectiveSlot, false)) {
                pendingToolSwapSlot = -1;
                int baseSwap = HumanRhythmEngine.exGaussianTicks(0.9 + (1.0 - cfg.buildSpeed) * 0.9, 0.35, 0.45, 0, 3);
                hotbarSwapDelay = Math.min(5, baseSwap + (matSwitchCost >= 3 ? 1 : 0));
            } else {
                pendingToolSwapSlot = effectiveSlot;
                hotbarSwapDelay = 0;
            }
        } else {
            pendingToolSwapSlot = -1;
        }

        activeTarget = next;
        activeToolSlot = effectiveSlot;
        activeDestroyProgress = targetState.getDestroyProgress(player, level, next.pos());
        activeBreakPace = DigPlannerMath.classifyBreakPace(activeDestroyProgress);
        refreshPerTargetNoiseAndThresholds(level, player);
        activeWaterAnchor = player.isInWater() ? player.position() : null;
        aimTicks = 0;
        settleTicks = 0;
        miningTicks = 0;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        offTargetGraceTicks = 0;
        blockedAimTicks = 0;

        Vec3 toNextDir = next.hitPoint().subtract(player.getEyePosition());
        double toNextLen = toNextDir.length();
        double gazeDot = toNextLen > 1.0e-5
                ? Mth.clamp(player.getViewVector(1.0f).dot(toNextDir.scale(1.0 / toNextLen)), -1.0, 1.0)
                : 1.0;

        boolean carryNow = !toolSwitched && sweepCarryAttack && !DigPlannerMath.isWideTurn(gazeDot);
        if (carryNow) {
            isBreakingActive = true;
            requiredSettleTicks = 0;
        } else {
            if (sweepCarryAttack) {
                HumanPlacer.releaseAttackKey(mc);
                sweepCarryAttack = false;
            }
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            isBreakingActive = false;
            requiredSettleTicks = DigPlannerMath.computeVptDigSettleTicks(
                    gazeDot, false, toolSwitched, consecutiveBurst,
                    cfg.buildSpeed, HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble());
        }

        // Cognitive visual-acquisition beat on blind turns (> ~96° behind the player's peripheral FOV)
        // plus rare physical mouse-pad recenter lift after >175° cumulative same-direction yaw turns.
        double fatigueForDelay = HumanRhythmEngine.getFatigueLevel();
        int outOfFovDelay = carryNow
                ? 0
                : DigPlannerMath.computeOutOfFovReactionDelayTicks(
                        gazeDot, fatigueForDelay, cfg.buildSpeed, RNG.nextDouble());
        int mousePadLiftDelay = carryNow
                ? 0
                : DigPlannerMath.computeMousePadLiftPauseTicks(
                        HumanLookController.getCumulativeSameDirYawDeg(), fatigueForDelay, RNG.nextDouble());
        if (mousePadLiftDelay > 0) {
            HumanLookController.resetCumulativeSameDirYaw();
        }
        int totalAimDelay = Math.max(Math.max(handEyeDesync, outOfFovDelay), mousePadLiftDelay);

        double digRadius = RedstonePlacementRules.estimateAimTargetRadius(level, next.pos(), next.face());
        if (totalAimDelay > 0 && !carryNow) {
            pendingAimDesyncTicks = totalAimDelay;
            pendingAimDesyncRadius = digRadius;
            pendingAimDesyncCarry = false;
            pendingEyeLeadSwap = false;
        } else if (handEyeDesync < 0 && !carryNow && (pendingToolSwapSlot >= 0 || hotbarSwapDelay > 1)) {
            // Eyes lead the hotbar swap by 1 tick: hold sweep until final tick of hotbarSwapDelay
            pendingAimDesyncTicks = 0;
            pendingAimDesyncRadius = digRadius;
            pendingAimDesyncCarry = false;
            pendingEyeLeadSwap = true;
        } else {
            pendingAimDesyncTicks = 0;
            pendingEyeLeadSwap = false;
            HumanLookController.aimAtDigSweep(next.hitPoint(), digRadius, carryNow, cfg.buildSpeed, activeBreakPace);
            // Never double-tick HumanLookController within the same game tick
            if (stepFirstTick && lookMovedAtLocalTick != localTick) {
                aimTicks++;
                lookMovedAtLocalTick = localTick;
                HumanLookController.tick(player);
            }
        }
        if (next.effective3x3()) {
            statusText = "DIGGING (3x3)";
        } else {
            statusText = cfg.dig3x3Mode ? "EDGE TRIM (1x1)" : "DIGGING (1x1)";
        }
        return true;
    }

    /**
     * Handles block-break completion BEFORE {@link HumanLookController#tick} runs on the break tick.
     * Returns {@code true} when seamlessly carrying LMB straight into the next block sweep on Tick 0.
     */
    private static boolean handleCompletedDigTarget(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        BlockPos pos = activeTarget.pos();
        boolean was3x3 = activeTarget.effective3x3();
        float completedProg = activeDestroyProgress;
        double fatigueNow = HumanRhythmEngine.getFatigueLevel();
        float refProg = expectedDestroyProgress > 1.0e-4f ? expectedDestroyProgress : lastDugDestroyProgress;
        boolean unexpectedSoftBreak = DigPlannerMath.isUnexpectedSoftBreak(refProg, completedProg, fatigueNow);
        lastDugDestroyProgress = completedProg > 0.0f ? completedProg : lastDugDestroyProgress;
        if (completedProg > 0.0f) {
            expectedDestroyProgress = DigPlannerMath.updateExpectedDestroyProgress(
                    expectedDestroyProgress, completedProg, fatigueNow);
        }
        digAttemptCounter++;
        if (postRestWarmupBlocks < 5) {
            postRestWarmupBlocks++;
        }
        wrongToolRealizeTicks = 0;
        wrongToolDesiredSlot = -1;
        boolean hadLeadOnCompleted = activeHadAnticipatoryLead;
        activeHadAnticipatoryLead = false;
        pendingAimDesyncTicks = 0;
        pendingEyeLeadSwap = false;
        lastDugFace = activeTarget.face();
        prevDugPos = lastDugPos;
        lastDugPos = pos;
        lastDugLayerY = pos.getY();
        lastDugSectorKey = sectorKey(pos);
        lastProgressTick = localTick;
        recentlyCompletedDigs.put(pos.immutable(), localTick);
        if (player != null && activeTarget.face() != null
                && activeTarget.face().getAxis().isHorizontal()) {
            int feetY = HumanNavigator.getPlayerFeetPos(player).getY();
            if (pos.getY() >= feetY && pos.getY() <= feetY + (was3x3 ? 1 : 2)) {
                Direction push = activeTarget.face().getOpposite();
                tunnelLaneActive = true;
                tunnelLaneAlongX = push.getAxis() == Direction.Axis.X;
                tunnelLaneDir = tunnelLaneAlongX ? push.getStepX() : push.getStepZ();
                tunnelLaneCross = tunnelLaneAlongX ? pos.getZ() : pos.getX();
                tunnelLaneCenterY = feetY + 1;
            }
        }
        consecutiveWalkFailures = 0;
        consecutiveNoDigWalks = 0;
        if (lmbHoldStartTick >= 0L) {
            lmbBlocksInHold++;
        }

        activeTarget = null;
        activeTargetRetryCount = 0;
        isBreakingActive = false;
        miningTicks = 0;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        offTargetGraceTicks = 0;
        blockedAimTicks = 0;
        if (ScaffoldController.isOnTower()) {
            ScaffoldController.notifyWorkDoneOnTower();
        }
        BlueprintManager.recordBreakEcho(pos, null);
        if (!diggingStandaloneQuarry && BlueprintManager.hasPlacement()) {
            BlueprintManager.markStatsDirty();
        }
        SurvivalSupplyManager.notifyDigProgressForLogistics();
        markSectionsDirtyAround(pos, was3x3 ? 2 : 1);
        stepSectionStatsIfNeeded(level);

        // Peek next candidate first so micro-break timing can align naturally with cognitive task boundaries
        DigTarget peekNext = findBestVisibleDigTarget(player, level, cfg);
        peekedNextTarget = peekNext;
        boolean atTaskBoundary = peekNext == null
                || peekNext.pos().getY() != pos.getY()
                || peekNext.pos().distManhattan(pos) >= 2
                || peekNext.toolSlot() != player.getInventory().getSelectedSlot();

        // Always advance focus-epoch drift & rest readiness on EVERY completed block (including LMB sweep-carry!)
        boolean sessionRestDue = advanceFocusAndCheckRestDue(player, level, cfg, atTaskBoundary);

        // Empirical OpenAI VPT continuous LMB sweep-carry (85.4% overall; angle curve 0-80° + exact
        // speed-invariant Log-Normal hold survival hazard + rhythm/fatigue & hardness-surprise coupling)
        boolean safeNow = isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true);
        boolean sameTool = peekNext != null && peekNext.toolSlot() == player.getInventory().getSelectedSlot();
        int manhattanHop = peekNext != null ? peekNext.pos().distManhattan(pos) : 99;
        boolean sameBenchOrWall = peekNext != null && (Math.abs(peekNext.pos().getY() - pos.getY()) <= 1
                || (peekNext.pos().getX() == pos.getX() && peekNext.pos().getZ() == pos.getZ()));
        double sweepAngDeg = 180.0;
        float nextYawDiffDeg = 0.0f;
        float nextPitchDiffDeg = 0.0f;
        double hardnessJumpRatio = 1.0;
        int nextEstTicks = 8;
        if (peekNext != null) {
            Vec3 toNext = peekNext.hitPoint().subtract(player.getEyePosition());
            double len = toNext.length();
            if (len > 1.0e-5) {
                double dot = Mth.clamp(player.getViewVector(1.0f).dot(toNext.scale(1.0 / len)), -1.0, 1.0);
                sweepAngDeg = Math.toDegrees(Math.acos(dot));
                double horiz = Math.hypot(toNext.x, toNext.z);
                float tgtYaw = (float) (Math.toDegrees(Math.atan2(toNext.z, toNext.x)) - 90.0);
                float tgtPitch = Mth.clamp((float) (-Math.toDegrees(Math.atan2(toNext.y, horiz))), -90.0f, 90.0f);
                nextYawDiffDeg = Mth.wrapDegrees(tgtYaw - player.getYRot());
                nextPitchDiffDeg = tgtPitch - player.getXRot();
            }
            if (level.isLoaded(peekNext.pos())) {
                float nextProg = level.getBlockState(peekNext.pos()).getDestroyProgress(player, level, peekNext.pos());
                nextEstTicks = DigPlannerMath.estimateBreakTicks(nextProg);
                if (nextProg > 1.0e-4f && completedProg > 1.0e-4f) {
                    // Signed break-duration ratio: >1 = next block is harder, <1 = sudden soft surprise
                    hardnessJumpRatio = Mth.clamp(completedProg / nextProg, 0.05, 20.0);
                }
            }
        }
        int lmbHoldTicks = lmbHoldStartTick >= 0L ? (int) Math.max(0L, localTick - lmbHoldStartTick) : 0;
        double carryProb = DigPlannerMath.computeVptSweepCarryProbability(
                sweepAngDeg, manhattanHop, lmbHoldTicks, lmbBlocksInHold,
                sameTool, sameBenchOrWall, activeBreakPace, cfg.buildSpeed,
                HumanRhythmEngine.getPaceMultiplier(), HumanRhythmEngine.getFatigueLevel(),
                hardnessJumpRatio, nextEstTicks);
        boolean canSweepNext = !sessionRestDue && !pendingBenchDropBreath
                && safeNow && peekNext != null && RNG.nextDouble() < carryProb;

        if (canSweepNext) {
            sweepCarryAttack = true;
            postBreakReleaseLag = 0;
            consecutiveBurst++;
            HumanRhythmEngine.recordAction(true);
            cooldownTicks = 0;
            int reactDelay = DigPlannerMath.sampleBreakReactionDelayTicks(
                    RNG, activeBreakPace, sweepAngDeg, hadLeadOnCompleted,
                    unexpectedSoftBreak, HumanRhythmEngine.getFatigueLevel());
            if (reactDelay > 0) {
                HumanLookController.clearForDigRelease();
                pendingSweepReactTicks = reactDelay;
                pendingSweepReactTarget = peekNext;
                return true;
            }
            // stepFirstTick=false because caller immediately executes HumanLookController.tick(player) on this Tick 0!
            beginAimAtTarget(mc, player, level, cfg, peekNext, false);
            return true;
        }

        // Proactively release LMB right now on Tick 0 BEFORE vanilla handleKeybinds() can hit an
        // out-of-bounds/unsafe block behind the broken block (eliminates START_DESTROY -> ABORT_DESTROY spam).
        sweepCarryAttack = false;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        int releaseLag = DigPlannerMath.samplePostBreakReleaseLagTicks(
                RNG, safeNow, activeBreakPace, HumanRhythmEngine.getFatigueLevel(), unexpectedSoftBreak);
        if (releaseLag <= 0) {
            HumanPlacer.releaseAttackKey(mc);
            HumanLookController.clearForDigRelease();
            HumanLookController.applyReleaseMicroLift(player);
        } else {
            postBreakReleaseLag = releaseLag;
            HumanLookController.clearForDigRelease();
        }

        // Cognitive-boundary & fatigue-coupled natural ambient glance between mining bouts
        if (!sessionRestDue && cfg.microMistakes && peekNext != null && !player.isInWater() && player.onGround()) {
            boolean completedBoundary = peekNext.pos().getY() != pos.getY()
                    || peekNext.pos().distManhattan(pos) >= 2;
            boolean wasToughBlock = activeBreakPace == DigPlannerMath.BreakPace.SLOW;
            double glanceProb = DigPlannerMath.computeAmbientGlanceProbability(
                    HumanRhythmEngine.getFatigueLevel(), HumanRhythmEngine.getPauseScale(),
                    completedBoundary, wasToughBlock, consecutiveBurst >= 3);
            if (localTick >= nextAllowedLookOnlyTick && RNG.nextDouble() < glanceProb) {
                Vec3 glancePt = pickNaturalGlancePoint(mc, player, level, pos);
                if (glancePt != null) {
                    HumanPlacer.releaseAttackKey(mc);
                    releaseDigMovementKeys(mc);
                    activeActionIsLookOnly = true;
                    activeLookOnlyMaxTicks = HumanRhythmEngine.exGaussianTicksUnpaced(23.5, 2.5, 3.0, 18, 32);
                    lookOnlyHoldTicks = HumanRhythmEngine.exGaussianTicks(5.0, 1.4, 2.0, 3, 11);
                    aimTicks = 0;
                    microHabitsTargetPt = glancePt;
                    HumanLookController.aimAt(glancePt);
                    statusText = "INSPECTING DIG";
                    return false;
                }
            }
        }

        boolean toolSwitched = peekNext != null && peekNext.toolSlot() != player.getInventory().getSelectedSlot();
        double estNextSweepTicks = (peekNext != null)
                ? DigPlannerMath.computeVptPursuitParams(
                        nextYawDiffDeg, nextPitchDiffDeg, false, activeBreakPace, cfg.buildSpeed, 0.5, 0.0,
                        HumanRhythmEngine.getHandednessMultiplier(nextYawDiffDeg),
                        HumanRhythmEngine.getPaceMultiplier(), cfg.aimSmoothness,
                        HumanRhythmEngine.getFatigueLevel()).plannedTicks()
                : 5.0;
        scheduleDigCooldown(mc, player, cfg, true, toolSwitched, estNextSweepTicks);
        // Leave activeTarget = null during the brief pre-sweep hand-lift pause so we lift finger -> turn -> click
        // smoothly instead of snapping onto the block and staring dead-still while cooldownTicks counts down.
        return false;
    }

    private static void tickActiveDigTarget(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        BlockPos pos = activeTarget.pos();
        BlockState curState = level.getBlockState(pos);

        // Safety fallback if block broke mid-tick after look update
        if (!needsExcavation(level, pos, curState)) {
            handleCompletedDigTarget(mc, player, level, cfg);
            return;
        }

        // Always re-verify adjacent lava safety on every tick in both 1x1 and 3x3 modes
        if (touchesLava(level, pos)) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            markSectionsDirtyAround(pos, 1);
            skippedUntilTick.put(pos, localTick + jitterBackoffTicks(80L));
            activeTarget = null;
            isBreakingActive = false;
            sweepCarryAttack = false;
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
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
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                if (!XpBottleRepairController.tryStartRepairIfNeeded(mc, player, activeToolSlot)) {
                    SurvivalSupplyManager.tryStartDigLogistics(
                            mc, false, true, false, chainToBuild || BlueprintManager.hasPlacement());
                }
                return;
            }
            if (inv.getSelectedSlot() != activeToolSlot) {
                HumanPlacer.releaseAttackKey(mc);
                isBreakingActive = false;
                sweepCarryAttack = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                if (HumanHotbarController.stepTowardSlot(player, activeToolSlot, false)) {
                    pendingToolSwapSlot = -1;
                    hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(0.9 + (1.0 - cfg.buildSpeed) * 0.9, 0.35, 0.45, 0, 3);
                } else {
                    pendingToolSwapSlot = activeToolSlot;
                    hotbarSwapDelay = 0;
                }
                return;
            }
        }

        // Smooth simultaneous move-while-mining tracking (head spring already ticked above)
        aimTicks++;
        updateDigMovement(mc, player, level, cfg);

        if (aimTicks > activeMaxAimTicks && !isBreakingActive) {
            if (tryInPlaceReAimDigTarget(mc, player, level, cfg, false)) {
                return;
            }
            HumanPlacer.releaseAttackKey(mc);
            skippedUntilTick.put(pos, localTick + jitterBackoffTicks(65L));
            activeTarget = null;
            activeTargetRetryCount = 0;
            sweepCarryAttack = false;
            lmbHoldStartTick = -1L;
            lmbBlocksInHold = 0;
            return;
        }

        // Check live crosshair raycast matches our target within per-face break reach
        if (mc.hitResult instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(pos)
                && ReachCheck.isLiveHitWithinReach(player, level, bhr, true)) {
            strayCrosshairPos = null;
            strayCrosshairTicks = 0;
            offTargetGraceTicks = 0;
            blockedAimTicks = 0;

            // In 3x3 mode, enforce configured boundary-spill policy & full plane safety on the actual hit face
            if (activeTarget.effective3x3()
                    && !is3x3PlaneSafe(level, player, pos, bhr.getDirection(), cfg.dig3x3AllowBoundarySpill)) {
                HumanPlacer.releaseAttackKey(mc);
                skippedUntilTick.put(pos, localTick + jitterBackoffTicks(80L));
                activeTarget = null;
                activeTargetRetryCount = 0;
                isBreakingActive = false;
                sweepCarryAttack = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                return;
            }

            if (!isBreakingActive) {
                boolean onIceAndMoving = HumanNavigator.isStandingOnSlipperyFloor(level, player)
                        && !player.isInWater()
                        && !StationaryGate.isPlacementReady(player, false, true);
                if (onIceAndMoving) {
                    HumanNavigator.applyIceBrakeIfSliding(mc, player, false, true);
                    return;
                }
                HumanNavigator.releaseIceBrakeKeys(mc);

                boolean itemFree = !player.isUsingItem();
                double curAimRadius = RedstonePlacementRules.estimateAimTargetRadius(level, pos, bhr.getDirection());
                double eyeToTargetDist = player.getEyePosition().distanceTo(activeTarget.hitPoint());
                float dynTolDeg = DigPlannerMath.computeDynamicAimReadyTolDeg(
                        eyeToTargetDist, curAimRadius, sweepCarryAttack);
                boolean aimReady = HumanLookController.isDigCrosshairReady(dynTolDeg, sweepCarryAttack)
                        || (!HumanLookController.isSwingInProgress()
                        && !HumanLookController.hasPendingCounts()
                        && aimTicks > Math.max(8, HumanLookController.getPlannedSwingTicks() + 2));
                if (itemFree && aimReady && ++settleTicks >= requiredSettleTicks) {
                    boolean freshClick = !sweepCarryAttack;
                    if (HumanPlacer.performLegitAttackBlock(mc, player, pos, bhr.getDirection(),
                            freshClick, ClickArbiter.Source.AUTO_DIG)) {
                        lastInteractionClickTick = localTick;
                        lastDugBlock = curState.getBlock();
                        activeDestroyProgress = curState.getDestroyProgress(player, level, pos);
                        activeBreakPace = DigPlannerMath.classifyBreakPace(activeDestroyProgress);
                        isBreakingActive = true;
                        miningTicks = 0;
                        if (freshClick) {
                            HumanLookController.applyClickMicroRecoil(player);
                        }
                        if (lmbHoldStartTick < 0L) {
                            lmbHoldStartTick = localTick;
                            lmbBlocksInHold = 1;
                        }
                    }
                }
            } else {
                miningTicks++;
                lastDugBlock = curState.getBlock();
                if (lmbHoldStartTick < 0L) {
                    lmbHoldStartTick = localTick;
                    lmbBlocksInHold = Math.max(1, lmbBlocksInHold);
                }
                // Human wrong-tool realization: after 1-3 ticks on a surprise soft block with the wrong tool,
                // register the slower break speed, lift LMB, and swap cleanly to the optimal tool.
                if (wrongToolRealizeTicks > 0 && wrongToolDesiredSlot >= 0 && miningTicks >= wrongToolRealizeTicks) {
                    int desiredSlot = wrongToolDesiredSlot;
                    wrongToolRealizeTicks = 0;
                    wrongToolDesiredSlot = -1;
                    activeToolSlot = desiredSlot;
                    HumanPlacer.releaseAttackKey(mc);
                    HumanLookController.applyReleaseMicroLift(player);
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                    lmbHoldStartTick = -1L;
                    lmbBlocksInHold = 0;
                    consecutiveBurst = 0;
                    settleTicks = 0;
                    requiredSettleTicks = HumanRhythmEngine.exGaussianTicks(0.9, 0.35, 0.4, 0, 2);
                    if (HumanHotbarController.stepTowardSlot(player, desiredSlot, false)) {
                        pendingToolSwapSlot = -1;
                        hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(0.9 + (1.0 - cfg.buildSpeed) * 0.85, 0.35, 0.45, 0, 3);
                    } else {
                        pendingToolSwapSlot = desiredSlot;
                        hotbarSwapDelay = 0;
                    }
                    return;
                }
                double perceivedBreakFrac = DigPlannerMath.computePerceivedBreakFraction(
                        miningTicks, activeDestroyProgress, expectedDestroyProgress, activeBreakEstBias);
                double breakFrac = activeDestroyProgress > 0.0f
                        ? Mth.clamp((miningTicks + 1) * (double) activeDestroyProgress, 0.0, 1.0)
                        : 0.0;
                Vec3 eyeNow = player.getEyePosition();
                boolean onActiveLaneNow = isOnActiveTunnelLane(player, pos, activeTarget.effective3x3());
                boolean holdStraightTunnelAim = false;
                if (activeTarget.effective3x3() && onActiveLaneNow) {
                    BlockPos aheadPos = tunnelLaneAlongX
                            ? pos.offset(tunnelLaneDir, 0, 0)
                            : pos.offset(0, 0, tunnelLaneDir);
                    if (level.isLoaded(aheadPos) && needsExcavation(level, aheadPos, level.getBlockState(aheadPos))) {
                        holdStraightTunnelAim = true;
                    }
                }
                Vec3 nextLeadPt = null;
                if (!holdStraightTunnelAim) {
                    for (BlockPos leadPos : thoughtPathTargets) {
                        if (!leadPos.equals(pos) && level.isLoaded(leadPos)
                                && needsExcavation(level, leadPos, level.getBlockState(leadPos))
                                && (!onActiveLaneNow || isOnActiveTunnelLane(player, leadPos, false))) {
                            nextLeadPt = computeNaturalBlockPoint(leadPos, eyeNow);
                            break;
                        }
                    }
                    if (nextLeadPt == null && peekedNextTarget != null && !peekedNextTarget.pos().equals(pos)
                            && level.isLoaded(peekedNextTarget.pos())
                            && needsExcavation(level, peekedNextTarget.pos(), level.getBlockState(peekedNextTarget.pos()))
                            && (!onActiveLaneNow || isOnActiveTunnelLane(player, peekedNextTarget.pos(), false))) {
                        nextLeadPt = peekedNextTarget.hitPoint();
                    }
                    if (nextLeadPt == null && !onActiveLaneNow && perceivedBreakFrac >= 0.55) {
                        BlockPos quickLead = findImmediateAnticipatoryLeadPos(level, player, pos);
                        if (quickLead != null) {
                            nextLeadPt = computeNaturalBlockPoint(quickLead, eyeNow);
                        }
                    }
                }
                if (nextLeadPt != null && perceivedBreakFrac > activeLeadStartFrac) {
                    activeHadAnticipatoryLead = true;
                }
                double curRadius = RedstonePlacementRules.estimateAimTargetRadius(level, pos, bhr.getDirection());
                HumanLookController.applyMiningHoldSteadinessAndLead(
                        player, activeTarget.hitPoint(), nextLeadPt, perceivedBreakFrac,
                        activeBreakPace, sweepCarryAttack, curRadius, activeLeadStartFrac, miningTicks);
                // Rare natural finger re-grip on very slow blocks (e.g. obsidian/deepslate) early in the break
                if (cfg.microMistakes && activeBreakPace == DigPlannerMath.BreakPace.SLOW
                        && miningTicks >= 12 && breakFrac < 0.35
                        && slowBlockRegripTargetHash != pos.hashCode()
                        && RNG.nextFloat() < (0.0025f * (1.0f + HumanRhythmEngine.getFatigueLevel()))) {
                    slowBlockRegripTargetHash = pos.hashCode();
                    HumanPlacer.releaseAttackKey(mc);
                    HumanLookController.applyReleaseMicroLift(player);
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                    lmbHoldStartTick = -1L;
                    lmbBlocksInHold = 0;
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(2.2, 0.6, 0.8, 1, 5);
                    return;
                }
                // Rare human premature LMB lift near completion of slow blocks when Weber-Fechner estimate
                // anticipates the pop 1-2 ticks early, followed by an immediate re-click to finish breaking.
                if (cfg.microMistakes && prematureLiftTargetHash != pos.hashCode()
                        && DigPlannerMath.shouldPrematurelyLiftSlowBlock(
                                activeBreakPace, perceivedBreakFrac, breakFrac,
                                HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble())) {
                    prematureLiftTargetHash = pos.hashCode();
                    HumanPlacer.releaseAttackKey(mc);
                    HumanLookController.applyReleaseMicroLift(player);
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                    lmbHoldStartTick = -1L;
                    lmbBlocksInHold = 0;
                    requiredSettleTicks = 0;
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(1.8, 0.45, 0.55, 1, 3);
                    return;
                }
                if (!HumanPlacer.performLegitAttackBlock(mc, player, pos, bhr.getDirection(),
                        false, ClickArbiter.Source.AUTO_DIG)) {
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                    lmbHoldStartTick = -1L;
                    lmbBlocksInHold = 0;
                }
            }

            float prog = curState.getDestroyProgress(player, level, pos);
            activeDestroyProgress = prog;
            int maxMine = prog > 0f ? Math.clamp((int) Math.ceil(2.4f / prog) + 35, 65, 900) : 160;
            if (miningTicks > maxMine) {
                applyServerRejectBackoff(mc, player, level, pos);
                return;
            }
        } else if (isBreakingActive || sweepCarryAttack) {
            if (!isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, true)) {
                // Immediately release LMB if crosshair wandered onto an entity, out-of-reach, or unsafe block
                HumanPlacer.releaseAttackKey(mc);
                isBreakingActive = false;
                sweepCarryAttack = false;
                lmbHoldStartTick = -1L;
                lmbBlocksInHold = 0;
                strayCrosshairPos = null;
                strayCrosshairTicks = 0;
            } else if (miningTicks == 0 && sweepCarryAttack) {
                // Still executing initial sweep-carry arc onto planned block `pos`.
                // If the natural crosshair sweep crosses an adjacent safe active-bench block that uses
                // the same tool, adopt it cleanly instead of fighting the crosshair off and causing
                // START_DESTROY_BLOCK -> ABORT_DESTROY_BLOCK thrashing in server packet logs.
                if (mc.hitResult instanceof BlockHitResult otherBhr
                        && otherBhr.getType() == HitResult.Type.BLOCK
                        && !otherBhr.getBlockPos().equals(pos)
                        && isLiveCrosshairSafeToHoldAttack(mc, player, level, cfg, false)) {
                    BlockPos hitPos = otherBhr.getBlockPos();
                    int hitManh = hitPos.distManhattan(pos);
                    int minAdoptY = Math.max(activeBenchFloorY, HumanNavigator.getPlayerFeetPos(player).getY());
                    if (hitManh <= 2 && hitPos.getY() >= minAdoptY) {
                        if (hitPos.equals(strayCrosshairPos)) {
                            strayCrosshairTicks++;
                        } else {
                            strayCrosshairPos = hitPos.immutable();
                            strayCrosshairTicks = 1;
                            strayCrosshairReqTicks = DigPlannerMath.computeStrayAdoptionMinTicks(
                                    hitManh, HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble());
                        }
                        BlockState hitState = level.getBlockState(hitPos);
                        int hitTool = HumanPlacer.findBestToolHotbarSlot(level, hitPos, inv, hitState);
                        if (strayCrosshairTicks >= strayCrosshairReqTicks && hitTool == inv.getSelectedSlot()) {
                            BlockPos feetUnder = HumanNavigator.getPlayerFeetPos(player).below();
                            boolean singleOk = !hitPos.equals(feetUnder) || !isUnsafeFloorDrop(level, hitPos);
                            boolean strict3x3 = cfg.dig3x3Mode && is3x3PlaneSafe(level, feetUnder, hitPos, otherBhr.getDirection(), false);
                            boolean spill3x3 = cfg.dig3x3Mode && cfg.dig3x3AllowBoundarySpill
                                    && is3x3PlaneSafe(level, feetUnder, hitPos, otherBhr.getDirection(), true);
                            QuarryPlannerMath.BreakMode strayMode = QuarryPlannerMath.decideBreakMode(
                                    cfg.dig3x3Mode, strict3x3, cfg.dig3x3AllowBoundarySpill, spill3x3, singleOk);
                            if (strayMode != QuarryPlannerMath.BreakMode.NONE) {
                                boolean eff3x3 = strayMode == QuarryPlannerMath.BreakMode.BREAK_3X3_IN_BOUNDS
                                        || strayMode == QuarryPlannerMath.BreakMode.BREAK_3X3_SPILL;
                                int yield = eff3x3 ? count3x3BlastYield(level, hitPos, otherBhr.getDirection()) : 1;
                                activeTarget = new DigTarget(hitPos.immutable(), otherBhr.getDirection(),
                                        otherBhr.getLocation(), hitTool, yield, eff3x3, 0.0);
                                activeToolSlot = hitTool;
                                activeDestroyProgress = hitState.getDestroyProgress(player, level, hitPos);
                                activeBreakPace = DigPlannerMath.classifyBreakPace(activeDestroyProgress);
                                refreshPerTargetNoiseAndThresholds(level, player);
                                wrongToolRealizeTicks = 0;
                                wrongToolDesiredSlot = -1;
                                requiredSettleTicks = 0;
                                settleTicks = 0;
                                miningTicks = 0;
                                aimTicks = 0;
                                offTargetGraceTicks = 0;
                                blockedAimTicks = 0;
                                strayCrosshairPos = null;
                                strayCrosshairTicks = 0;
                                statusText = eff3x3 ? "DIGGING (3x3)" : (cfg.dig3x3Mode ? "EDGE TRIM (1x1)" : "DIGGING (1x1)");
                                double rad = RedstonePlacementRules.estimateAimTargetRadius(level, hitPos, otherBhr.getDirection());
                                HumanLookController.aimAtDigSweep(otherBhr.getLocation(), rad, true, cfg.buildSpeed, activeBreakPace);
                                return;
                            }
                        }
                    }
                }
                if (aimTicks > activeSweepAbortThresh) {
                    HumanPlacer.releaseAttackKey(mc);
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                    lmbHoldStartTick = -1L;
                    lmbBlocksInHold = 0;
                    strayCrosshairPos = null;
                    strayCrosshairTicks = 0;
                }
            } else if (miningTicks > 0) {
                // Already actively breaking `pos`: allow an organically varied re-aim grace window instead of
                // resetting break progress on a nearly-broken block from a brief footing shift.
                offTargetGraceTicks++;
                if (offTargetGraceTicks >= activeOffTargetReleaseThresh) {
                    HumanPlacer.releaseAttackKey(mc);
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                    lmbHoldStartTick = -1L;
                    lmbBlocksInHold = 0;
                }
                Vec3 eye = player.getEyePosition();
                BlockPos feetUnder = HumanNavigator.getPlayerFeetPos(player).below();
                double maxReach = ReachCheck.getBreakReach(4.2);
                FaceChoice liveChoice = findBestVisibleDigFaceResult(
                        level, player, eye, feetUnder, pos, curState, maxReach,
                        activeTarget.effective3x3(), cfg.dig3x3AllowBoundarySpill);
                if (liveChoice == null || offTargetGraceTicks >= activeOffTargetAbandonThresh) {
                    if (tryInPlaceReAimDigTarget(mc, player, level, cfg, true)) {
                        return;
                    }
                    HumanPlacer.releaseAttackKey(mc);
                    skippedUntilTick.put(pos, localTick + jitterBackoffTicks(35L));
                    activeTarget = null;
                    activeTargetRetryCount = 0;
                    isBreakingActive = false;
                    sweepCarryAttack = false;
                    lmbHoldStartTick = -1L;
                    lmbBlocksInHold = 0;
                    strayCrosshairPos = null;
                    strayCrosshairTicks = 0;
                    offTargetGraceTicks = 0;
                    blockedAimTicks = 0;
                } else {
                    Vec3 livePt = liveChoice.hit().getLocation();
                    activeTarget = new DigTarget(pos, liveChoice.hit().getDirection(), livePt,
                            activeTarget.toolSlot(), liveChoice.yield(), activeTarget.effective3x3(), activeTarget.score());
                    if (HumanLookController.isActive()) {
                        HumanLookController.updateTargetPoint(livePt);
                    } else {
                        double rad = RedstonePlacementRules.estimateAimTargetRadius(level, pos, liveChoice.hit().getDirection());
                        HumanLookController.aimAtDigSweep(livePt, rad, false, cfg.buildSpeed, activeBreakPace);
                    }
                }
            }
        } else if (!isBreakingActive) {
            // Clear replaceable quarry overgrowth (tall grass, vines, snow layers, moss carpet, kelp)
            // directly obstructing the line of sight instead of abandoning stone behind it!
            if (mc.hitResult instanceof BlockHitResult obsBhr && obsBhr.getType() == HitResult.Type.BLOCK) {
                BlockPos obsPos = obsBhr.getBlockPos();
                BlockState obsState = level.getBlockState(obsPos);
                if (!obsPos.equals(pos)
                        && RedstonePlacementRules.isReplaceableObstacle(level, obsPos, obsState)
                        && ReachCheck.isLiveHitWithinReach(player, level, obsBhr, true)
                        && ++blockedAimTicks >= activeBlockedAimThresh
                        && (player.isInWater() || StationaryGate.isPlacementReady(player, false, true))) {
                    if (HumanPlacer.performLegitAttackBlock(mc, player, obsPos, obsBhr.getDirection(),
                            true, ClickArbiter.Source.AUTO_DIG)) {
                        lastInteractionClickTick = localTick;
                        HumanPlacer.releaseAttackKey(mc);
                        blockedAimTicks = 0;
                        cooldownTicks = HumanRhythmEngine.exGaussianTicks(3.0, 0.75, 0.95, 2, 6);
                    }
                }
            } else {
                blockedAimTicks = 0;
            }
        }
    }

    private static void updateDigMovement(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        if (mc == null || mc.options == null || player == null || level == null) return;
        if (HumanNavigator.isMoving() || activeTarget == null || !player.onGround()
                || player.isInWater() || player.isUsingItem() || mc.gui.screen() != null
                || deepAfkPauseActive || activeActionIsLookOnly) {
            releaseDigMovementKeys(mc);
            return;
        }
        // On packed/blue ice, hold footing steady unless the target is nearly out of reach
        if (HumanNavigator.isStandingOnSlipperyFloor(level, player)) {
            double hDist = Math.hypot(
                    (activeTarget.pos().getX() + 0.5) - player.getX(),
                    (activeTarget.pos().getZ() + 0.5) - player.getZ());
            if (hDist <= ReachCheck.getBreakReach(4.2) * 0.78) {
                releaseDigMovementKeys(mc);
                return;
            }
        }

        boolean nearLedge = isNearQuarryLedge(level, player);
        // Continuous straight-ahead W+LMB walk while carving a 1x1 or 3x3 strip lane
        if (!nearLedge && isOnActiveTunnelLane(player, activeTarget.pos(), activeTarget.effective3x3())) {
            double dxTgt = (activeTarget.pos().getX() + 0.5) - player.getX();
            double dzTgt = (activeTarget.pos().getZ() + 0.5) - player.getZ();
            double hDist = Math.hypot(dxTgt, dzTgt);
            double yawRad = Math.toRadians(player.getYRot());
            double fwdX = -Math.sin(yawRad);
            double fwdZ = Math.cos(yawRad);
            double rightX = -Math.cos(yawRad);
            double rightZ = -Math.sin(yawRad);
            double fwdProj = dxTgt * fwdX + dzTgt * fwdZ;
            double rightProj = dxTgt * rightX + dzTgt * rightZ;
            double laneDx = tunnelLaneAlongX ? tunnelLaneDir : 0.0;
            double laneDz = tunnelLaneAlongX ? 0.0 : tunnelLaneDir;
            double fwdDist = dxTgt * laneDx + dzTgt * laneDz;
            double minWalkDist = activeTarget.effective3x3() ? 1.45 : 1.55;
            if (fwdDist > minWalkDist && hDist > 1.0e-3 && fwdProj > 0.72 * hDist
                    && isSafeDigMoveDirection(level, player, laneDx, laneDz)) {
                digMoveW = true;
                digMoveS = false;
                digMoveA = rightProj < -0.25;
                digMoveD = rightProj > 0.25;
                digMoveSprint = false;
                digMoveSneak = false;
                digMoveHoldTicks = 2;
                digMovePlantedCooldownTicks = 0;
                applyDigMovementKeys(mc);
                return;
            }
        }
        if (digMoveHoldTicks > 0) {
            digMoveHoldTicks--;
            double dxTgt = (activeTarget.pos().getX() + 0.5) - player.getX();
            double dzTgt = (activeTarget.pos().getZ() + 0.5) - player.getZ();
            double horizToTarget = Math.hypot(dxTgt, dzTgt);
            double yawRad = Math.toRadians(player.getYRot());
            double rightX = -Math.cos(yawRad);
            double rightZ = -Math.sin(yawRad);
            double targetRightOffset = dxTgt * rightX + dzTgt * rightZ;
            double comfortBackDist = Math.max(digMoveStopMargin + 0.55, Math.min(2.10, preferredDigDist * 0.62));
            if (DigPlannerMath.shouldStopDigMoveEarly(
                    digMoveW, digMoveS, digMoveA, digMoveD,
                    horizToTarget, targetRightOffset,
                    digMoveStopMargin, comfortBackDist)) {
                digMovePlantedCooldownTicks = DigPlannerMath.samplePostStepPlantedCooldownTicks(
                        RNG, activeBreakPace, HumanRhythmEngine.getPaceMultiplier(), HumanRhythmEngine.getFatigueLevel());
                softReleaseDigMovementKeys(mc);
                return;
            }
            // Re-validate current direction safety every tick so we never grind walls or step off ledges mid-break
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
                digMovePlantedCooldownTicks = DigPlannerMath.samplePostStepPlantedCooldownTicks(
                        RNG, activeBreakPace, HumanRhythmEngine.getPaceMultiplier(), HumanRhythmEngine.getFatigueLevel());
                releaseDigMovementKeys(mc);
                return;
            }
            boolean wantSneak = DigPlannerMath.shouldSneakNearLedge(nearLedge, digMoveW || digMoveA || digMoveD, activeBreakPace);
            ledgeSneakHoldTicks = DigPlannerMath.stepLedgeSneakHysteresis(
                    wantSneak, ledgeSneakHoldTicks, HumanRhythmEngine.exGaussianTicksUnpaced(3.4, 0.9, 1.0, 2, 6));
            digMoveSneak = ledgeSneakHoldTicks > 0;
            digMoveSprint = false;
            applyDigMovementKeys(mc);
            if (digMoveHoldTicks == 0) {
                digMovePlantedCooldownTicks = DigPlannerMath.samplePostStepPlantedCooldownTicks(
                        RNG, activeBreakPace, HumanRhythmEngine.getPaceMultiplier(), HumanRhythmEngine.getFatigueLevel());
            }
            return;
        }

        double maxReach = ReachCheck.getBreakReach(4.2);
        double curHorizDist = Math.hypot(
                (activeTarget.pos().getX() + 0.5) - player.getX(),
                (activeTarget.pos().getZ() + 0.5) - player.getZ());
        // Preserve authentic OpenAI VPT 86% planted-still stance between purposeful micro-steps
        if (digMovePlantedCooldownTicks > 0) {
            digMovePlantedCooldownTicks--;
            boolean urgentReach = curHorizDist > maxReach - 0.35 || curHorizDist < 0.72;
            if (!urgentReach) {
                softReleaseDigMovementKeys(mc);
                boolean wantSneakStill = DigPlannerMath.shouldSneakNearLedge(nearLedge, false, activeBreakPace);
                ledgeSneakHoldTicks = DigPlannerMath.stepLedgeSneakHysteresis(
                        wantSneakStill, ledgeSneakHoldTicks, HumanRhythmEngine.exGaussianTicksUnpaced(3.4, 0.9, 1.0, 2, 6));
                digMoveSneak = ledgeSneakHoldTicks > 0;
                if (!ScaffoldController.isBusy() && !WaterClutchController.isBusy()) {
                    mc.options.keyShift.setDown(digMoveSneak);
                }
                return;
            }
        }

        // Pull upcoming cut direction straight from thought-path preview ONLY if it is a nearby horizontal
        // continuation that actually benefits from stepping/strafing (VPT: 86% planted stance!).
        BlockPos lookaheadPos = (!thoughtPathTargets.isEmpty() && !thoughtPathTargets.getFirst().equals(activeTarget.pos()))
                ? thoughtPathTargets.getFirst()
                : (peekedNextTarget != null ? peekedNextTarget.pos() : null);
        if (lookaheadPos != null && !needsExcavation(level, lookaheadPos, level.getBlockState(lookaheadPos))) {
            peekedNextTarget = null;
            lookaheadPos = null;
        }
        if (lookaheadPos == null && localTick >= nextLookaheadCheckTick) {
            nextLookaheadCheckTick = localTick + HumanRhythmEngine.exGaussianTicksUnpaced(4.2, 0.85, 1.0, 2, 8);
            DigTarget candidate = findBestVisibleDigTarget(player, level, cfg);
            if (candidate != null && !candidate.pos().equals(activeTarget.pos())) {
                peekedNextTarget = candidate;
                lookaheadPos = candidate.pos();
            }
        }

        boolean hasNext = false;
        double nextX = 0.0;
        double nextZ = 0.0;
        if (lookaheadPos != null && !lookaheadPos.equals(activeTarget.pos())) {
            int dyNext = Math.abs(lookaheadPos.getY() - activeTarget.pos().getY());
            int manhNext = lookaheadPos.distManhattan(activeTarget.pos());
            double distNext = Math.hypot((lookaheadPos.getX() + 0.5) - player.getX(), (lookaheadPos.getZ() + 0.5) - player.getZ());
            double comfortNoStrafe = (activeBreakPace == DigPlannerMath.BreakPace.INSTAMINE)
                    ? Math.min(maxReach * 0.68, preferredDigDist * 0.85)
                    : Math.min(maxReach * 0.82, preferredDigDist);
            if (dyNext <= 1 && manhNext <= 3 && distNext > comfortNoStrafe) {
                hasNext = true;
                nextX = lookaheadPos.getX() + 0.5;
                nextZ = lookaheadPos.getZ() + 0.5;
            }
        }

        DigPlannerMath.MoveIntent intent = DigPlannerMath.computeVptMiningMoveIntent(
                player.getX(), player.getZ(), player.getYRot(),
                activeTarget.pos().getX() + 0.5, activeTarget.pos().getZ() + 0.5,
                hasNext, nextX, nextZ,
                maxReach, preferredDigDist,
                activeBreakPace,
                digMoveW, digMoveS, digMoveA, digMoveD);

        if (!intent.anyKey() || !isSafeDigMoveDirection(level, player, intent.probeWorldDx(), intent.probeWorldDz())) {
            softReleaseDigMovementKeys(mc);
            // Even while planted still, cautiously hold Shift with natural release hysteresis near a drop edge
            boolean wantSneakStill = DigPlannerMath.shouldSneakNearLedge(nearLedge, false, activeBreakPace);
            ledgeSneakHoldTicks = DigPlannerMath.stepLedgeSneakHysteresis(
                    wantSneakStill, ledgeSneakHoldTicks, HumanRhythmEngine.exGaussianTicksUnpaced(3.4, 0.9, 1.0, 2, 6));
            digMoveSneak = ledgeSneakHoldTicks > 0;
            if (!ScaffoldController.isBusy() && !WaterClutchController.isBusy()) {
                mc.options.keyShift.setDown(digMoveSneak);
            }
            return;
        }

        digMoveW = intent.forward();
        digMoveS = intent.backward();
        digMoveA = intent.left();
        digMoveD = intent.right();
        digMoveSprint = false;
        boolean wantSneakMove = DigPlannerMath.shouldSneakNearLedge(nearLedge, true, activeBreakPace);
        ledgeSneakHoldTicks = DigPlannerMath.stepLedgeSneakHysteresis(
                wantSneakMove, ledgeSneakHoldTicks, HumanRhythmEngine.exGaussianTicksUnpaced(3.4, 0.9, 1.0, 2, 6));
        digMoveSneak = ledgeSneakHoldTicks > 0;
        digMoveStopMargin = HumanRhythmEngine.softBound(
                Math.min(1.50, preferredDigDist * 0.42) + RNG.nextGaussian() * 0.12, 1.02, 1.54);
        digMoveHoldTicks = DigPlannerMath.sampleVptStepHoldTicks(
                RNG, intent.forward(), intent.left() || intent.right(), activeBreakPace,
                HumanRhythmEngine.getPaceMultiplier());
        applyDigMovementKeys(mc);
    }

    /**
     * Lightweight O(1) immediate-neighbor bench lookup used for anticipatory pre-break camera lead
     * whenever {@code thoughtPathTargets} and {@code peekedNextTarget} are empty or already broken.
     */
    private static BlockPos findImmediateAnticipatoryLeadPos(ClientLevel level, LocalPlayer player, BlockPos curPos) {
        int[] b = getDigBounds();
        if (b == null || level == null || player == null || curPos == null) return null;
        int feetY = HumanNavigator.getPlayerFeetPos(player).getY();
        int minY = Math.max(b[1], Math.max(activeBenchFloorY, feetY));
        boolean hasRunStep = lastDugPos != null && prevDugPos != null
                && lastDugPos.distManhattan(prevDugPos) <= (SleekConfig.get().dig3x3Mode ? 3 : 1);
        int runDx;
        int runDz;
        if (hasRunStep) {
            runDx = Integer.signum(lastDugPos.getX() - prevDugPos.getX());
            runDz = Integer.signum(lastDugPos.getZ() - prevDugPos.getZ());
        } else if (tunnelLaneActive) {
            runDx = tunnelLaneAlongX ? tunnelLaneDir : 0;
            runDz = tunnelLaneAlongX ? 0 : tunnelLaneDir;
        } else {
            double cx = (b[0] + b[3] + 1) * 0.5;
            double cz = (b[2] + b[5] + 1) * 0.5;
            double tx = -ringSpiralDir * ((curPos.getZ() + 0.5) - cz);
            double tz = ringSpiralDir * ((curPos.getX() + 0.5) - cx);
            if (Math.abs(tx) >= Math.abs(tz)) {
                runDx = tx >= 0.0 ? 1 : -1;
                runDz = 0;
            } else {
                runDx = 0;
                runDz = tz >= 0.0 ? 1 : -1;
            }
        }
        Vec3 lookVec = player.getLookAngle();
        int[][] offsets = DigPlannerMath.computeAnticipatoryOffsetOrder(
                runDx, runDz, lookVec.x, lookVec.z,
                curPos.getX(), curPos.getY(), curPos.getZ(), digSessionSalt);
        for (int[] off : offsets) {
            if (off[0] == 0 && off[1] == 0 && off[2] == 0) continue;
            BlockPos cand = curPos.offset(off[0], off[1], off[2]);
            if (cand.getY() < minY || !isInsideBounds(b, cand) || !level.isLoaded(cand)) continue;
            Long skipUntil = skippedUntilTick.get(cand);
            if (skipUntil != null && localTick < skipUntil) continue;
            BlockState st = level.getBlockState(cand);
            if (needsExcavation(level, cand, st) && !touchesLava(level, cand)) {
                return cand;
            }
        }
        return null;
    }

    /**
     * Smooth face-forward bench approach: when the next excavatable bench block sits 1.2–4.6 blocks
     * away on safe flat ground, step forward/strafe directly toward it while keeping the camera
     * facing the active wall instead of whipping the head away into A* pathfinding every 2–3 blocks.
     */
    private static boolean tryFaceForwardBenchApproach(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        if (mc == null || mc.options == null || player == null || level == null) return false;
        if (!player.onGround() || player.isInWater() || player.isUsingItem()
                || HumanNavigator.isMoving() || deepAfkPauseActive || activeActionIsLookOnly
                || mc.gui.screen() != null) {
            return false;
        }
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        if (HumanNavigator.isAdjacentToLava(level, feet)
                || HumanNavigator.isStandingOnSlipperyFloor(level, player)) {
            return false;
        }
        int[] b = getDigBounds();
        if (b == null) return false;

        double reach = ReachCheck.getBreakReach(4.2);
        double maxApproachHoriz = reach + 3.4;
        boolean newlyPickedGoal = false;

        boolean lastInBench = lastDugPos != null && (activeBenchFloorY == Integer.MIN_VALUE
                || (lastDugLayerY >= activeBenchFloorY && lastDugLayerY <= activeBenchTopY));
        double stripAnchorX = lastInBench ? (lastDugPos.getX() + 0.5) : player.getX();
        double stripAnchorZ = lastInBench ? (lastDugPos.getZ() + 0.5) : player.getZ();

        if (approachGoalPos != null) {
            double hDist = Math.hypot(
                    (approachGoalPos.getX() + 0.5) - player.getX(),
                    (approachGoalPos.getZ() + 0.5) - player.getZ());
            Long skipUntil = skippedUntilTick.get(approachGoalPos);
            boolean stillValid = ++approachTicks <= activeApproachMaxTicks
                    && isInsideBounds(b, approachGoalPos)
                    && level.isLoaded(approachGoalPos)
                    && (skipUntil == null || localTick >= skipUntil)
                    && needsExcavation(level, approachGoalPos, level.getBlockState(approachGoalPos))
                    && !touchesLava(level, approachGoalPos)
                    && hDist > approachStopDist
                    && hDist <= maxApproachHoriz + 0.6;
            if (!stillValid) {
                approachGoalPos = null;
                approachTicks = 0;
                approachMinHoldTicks = 0;
            }
        }

        if (approachGoalPos == null) {
            double candStopDist = DigPlannerMath.computeBenchApproachStopDist(reach, preferredDigDist, RNG.nextGaussian());
            int r = (int) Math.ceil(maxApproachHoriz);
            int minX = Math.max(b[0], feet.getX() - r);
            int maxX = Math.min(b[3], feet.getX() + r);
            int minZ = Math.max(b[2], feet.getZ() - r);
            int maxZ = Math.min(b[5], feet.getZ() + r);
            int minY = Math.max(b[1], Math.max(activeBenchFloorY, feet.getY() - 1));
            int maxY = Math.min(b[4], feet.getY() + 3);
            if (minY > maxY) {
                minY = Math.max(b[1], feet.getY() - 1);
            }

            record ApproachGoal(BlockPos pos, double score) {}
            List<ApproachGoal> approachCands = new ArrayList<>(16);
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            for (int y = maxY; y >= minY; y--) {
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        double hDist = Math.hypot((x + 0.5) - player.getX(), (z + 0.5) - player.getZ());
                        if (hDist <= candStopDist + 0.15 || hDist > maxApproachHoriz) continue;
                        mpos.set(x, y, z);
                        if (!level.isLoaded(mpos)) continue;
                        Long skipUntil = skippedUntilTick.get(mpos);
                        if (skipUntil != null && localTick < skipUntil) continue;
                        BlockState st = level.getBlockState(mpos);
                        if (!needsExcavation(level, mpos, st) || touchesLava(level, mpos)) continue;

                        DigPlannerMath.MoveIntent probeIntent = DigPlannerMath.computeBenchApproachMoveIntent(
                                player.getX(), player.getZ(), player.getYRot(),
                                x + 0.5, z + 0.5, candStopDist,
                                digMoveW, digMoveS, digMoveA, digMoveD);
                        if (!probeIntent.anyKey()
                                || !isSafeDigMoveDirection(level, player, probeIntent.probeWorldDx(), probeIntent.probeWorldDz())) {
                            continue;
                        }
                        double stripOff = computeRingScoreOffset(
                                x, z, b,
                                stripAnchorX, stripAnchorZ,
                                cfg.dig3x3Mode, -1.0);
                        double goalJitter = DigPlannerMath.computeDeterministicBlockJitter(
                                x, y, z, digSessionSalt ^ 0xA9E3779B97F4A7C1L, 0.30 * HumanRhythmEngine.getJitterScale());
                        double score = hDist * 1.15 + stripOff * 0.85 + Math.abs(y - (feet.getY() + 1)) * 0.35 + goalJitter;
                        approachCands.add(new ApproachGoal(mpos.immutable(), score));
                    }
                }
            }
            if (approachCands.isEmpty()) {
                return false;
            }
            approachCands.sort(Comparator.comparingDouble(ApproachGoal::score));
            int topApproachK = Math.min(4, approachCands.size());
            double[] topApproachScores = new double[topApproachK];
            for (int i = 0; i < topApproachK; i++) {
                topApproachScores[i] = approachCands.get(i).score();
            }
            int chosenApproachIdx = DigPlannerMath.sampleSoftmaxCandidateIndex(
                    topApproachScores, topApproachK, 0.38 * HumanRhythmEngine.getVolatilityScale(), RNG.nextDouble());
            approachGoalPos = approachCands.get(chosenApproachIdx).pos();
            approachStopDist = candStopDist;
            approachTicks = 1;
            approachMinHoldTicks = 0;
            activeApproachMaxTicks = HumanRhythmEngine.exGaussianTicksUnpaced(33.5, 3.2, 3.8, 27, 44);
            activeApproachHeadTurnDeg = HumanRhythmEngine.softBound(13.5 + RNG.nextGaussian() * 2.4, 9.5, 19.5);
            newlyPickedGoal = true;
        }

        double goalX = approachGoalPos.getX() + 0.5;
        double goalZ = approachGoalPos.getZ() + 0.5;
        double goalHorizDist = Math.hypot(goalX - player.getX(), goalZ - player.getZ());
        DigPlannerMath.MoveIntent intent = DigPlannerMath.computeBenchApproachMoveIntent(
                player.getX(), player.getZ(), player.getYRot(),
                goalX, goalZ, approachStopDist,
                digMoveW, digMoveS, digMoveA, digMoveD);
        if (!intent.anyKey()
                || !isSafeDigMoveDirection(level, player, intent.probeWorldDx(), intent.probeWorldDz())) {
            approachGoalPos = null;
            approachTicks = 0;
            approachMinHoldTicks = 0;
            return false;
        }

        // Smoothly orient head toward the upcoming bench wall using natural distance/personality aim geometry
        Vec3 eye = player.getEyePosition();
        Vec3 rawGoalPt = computeNaturalBlockPoint(approachGoalPos, eye);
        double wallEyeY = Mth.clamp(Mth.lerp(0.28, rawGoalPt.y, eye.y - 0.15),
                approachGoalPos.getY() + 0.14, approachGoalPos.getY() + 0.86);
        Vec3 goalPt = new Vec3(rawGoalPt.x, wallEyeY, rawGoalPt.z);
        Vec3 toGoal = goalPt.subtract(eye);
        double toGoalLen = toGoal.length();
        double angleDeg = 0.0;
        if (toGoalLen > 1.0e-5) {
            double dot = Mth.clamp(player.getLookAngle().dot(toGoal.scale(1.0 / toGoalLen)), -1.0, 1.0);
            angleDeg = Math.toDegrees(Math.acos(dot));
        }
        if ((newlyPickedGoal && angleDeg > activeApproachHeadTurnDeg)
                || (!HumanLookController.isActive() && angleDeg > (activeApproachHeadTurnDeg + 4.5))) {
            HumanLookController.aimAtDigSweep(goalPt, 0.44, false, cfg.buildSpeed, activeBreakPace);
        }

        // Organic micro-hold hysteresis so approach keys never chatter 1-tick on threshold angles
        if (approachMinHoldTicks <= 0 || (!digMoveW && !digMoveS && !digMoveA && !digMoveD)) {
            digMoveW = intent.forward();
            digMoveS = intent.backward();
            digMoveA = intent.left();
            digMoveD = intent.right();
            approachMinHoldTicks = HumanRhythmEngine.exGaussianTicksUnpaced(2.8, 0.7, 0.8, 2, 5);
            boolean flatClear = !isNearQuarryLedge(level, player);
            digMoveSprint = intent.forward() && !intent.backward()
                    && DigPlannerMath.shouldSprintBenchApproach(
                            goalHorizDist, angleDeg, flatClear,
                            HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble());
        } else {
            approachMinHoldTicks--;
            if (goalHorizDist < approachStopDist + 1.0 || isNearQuarryLedge(level, player)) {
                digMoveSprint = false;
            }
        }
        digMoveSneak = false;
        digMoveHoldTicks = 0;
        applyDigMovementKeys(mc);
        statusText = "APPROACHING DIG";
        return true;
    }

    private static boolean isNearQuarryLedge(ClientLevel level, LocalPlayer player) {
        if (level == null || player == null || !player.onGround() || player.isInWater()) return false;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos adj = feet.offset(dx, 0, dz);
                if (!level.isLoaded(adj)) continue;
                BlockState b1 = level.getBlockState(adj.below());
                BlockState b2 = level.getBlockState(adj.below(2));
                if (b1.getCollisionShape(level, adj.below()).isEmpty()
                        && b2.getCollisionShape(level, adj.below(2)).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSafeDigMoveDirection(ClientLevel level, LocalPlayer player, double dirX, double dirZ) {
        if (level == null || player == null) return false;
        BlockPos curFeet = HumanNavigator.getPlayerFeetPos(player);
        for (double probeDist : new double[]{0.48, 0.88}) {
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
            // Require clear walkable body/headroom AND solid same-level footing (no wall grinding, no mid-swing drops)
            if (!HumanNavigator.isPassableBlock(level, probeFeet)
                    || !HumanNavigator.isPassableBlock(level, probeFeet.above())) {
                return false;
            }
            if (HumanNavigator.isUnsafeFluid(level, probeFeet.above())) {
                return false;
            }
            BlockState below = level.getBlockState(probeFeet.below());
            boolean sameLevelSupport = !below.getCollisionShape(level, probeFeet.below()).isEmpty()
                    && !HumanNavigator.isUnsafeFluid(level, probeFeet.below());
            if (!sameLevelSupport) {
                return false;
            }
        }
        return true;
    }

    private static void applyDigMovementKeys(Minecraft mc) {
        if (mc == null || mc.options == null) return;
        staggerReleaseTicks = 0;
        staggerW = staggerS = staggerA = staggerD = false;
        // Preserve an in-flight 1-tick diagonal onset stagger if re-invoked before the delayed key presses
        boolean preservePendingOnset = (pendingOnsetKey == 1 && digMoveW)
                || (pendingOnsetKey == 2 && digMoveS)
                || (pendingOnsetKey == 3 && digMoveA)
                || (pendingOnsetKey == 4 && digMoveD);
        if (!preservePendingOnset) {
            pendingOnsetKey = 0;
        }
        DigPlannerMath.KeyTransition kt = DigPlannerMath.resolveOppositeKeyCrossover(
                prevKeyW, prevKeyS, prevKeyA, prevKeyD,
                digMoveW, digMoveS, digMoveA, digMoveD);
        DigPlannerMath.DiagonalOnset onset;
        if (preservePendingOnset) {
            onset = new DigPlannerMath.DiagonalOnset(
                    pendingOnsetKey == 1 ? false : kt.forward(),
                    pendingOnsetKey == 2 ? false : kt.backward(),
                    pendingOnsetKey == 3 ? false : kt.left(),
                    pendingOnsetKey == 4 ? false : kt.right(),
                    pendingOnsetKey);
        } else {
            double onsetStaggerProb = DigPlannerMath.computeDiagonalStaggerProb(
                    0.38, HumanRhythmEngine.getFatigueLevel(), HumanRhythmEngine.getVolatilityScale());
            double longFirstProb = HumanRhythmEngine.softBound(0.62 - HumanRhythmEngine.getFatigueLevel() * 0.08, 0.48, 0.68);
            onset = DigPlannerMath.planDiagonalKeyOnset(
                    prevKeyW, prevKeyS, prevKeyA, prevKeyD,
                    kt.forward(), kt.backward(), kt.left(), kt.right(),
                    RNG.nextDouble() < longFirstProb, onsetStaggerProb, RNG.nextDouble());
            pendingOnsetKey = onset.delayedKey();
        }
        boolean allowSprint = digMoveSprint && onset.w() && !onset.s() && !digMoveSneak;
        mc.options.keySprint.setDown(allowSprint);
        mc.options.keyJump.setDown(false);
        mc.options.keyUp.setDown(onset.w());
        mc.options.keyDown.setDown(onset.s());
        mc.options.keyLeft.setDown(onset.a());
        mc.options.keyRight.setDown(onset.d());
        prevKeyW = onset.w();
        prevKeyS = onset.s();
        prevKeyA = onset.a();
        prevKeyD = onset.d();
        if (!ScaffoldController.isBusy() && !WaterClutchController.isBusy()) {
            mc.options.keyShift.setDown(digMoveSneak);
        }
    }

    private static void tickStaggeredDigKeyOnset(Minecraft mc) {
        if (pendingOnsetKey == 0) return;
        int delayed = pendingOnsetKey;
        pendingOnsetKey = 0;
        if (mc == null || mc.options == null || HumanNavigator.isMoving()) return;
        if (delayed == 1 && digMoveW && !prevKeyS) {
            mc.options.keyUp.setDown(true);
            prevKeyW = true;
        } else if (delayed == 2 && digMoveS && !prevKeyW) {
            mc.options.keyDown.setDown(true);
            prevKeyS = true;
        } else if (delayed == 3 && digMoveA && !prevKeyD) {
            mc.options.keyLeft.setDown(true);
            prevKeyA = true;
        } else if (delayed == 4 && digMoveD && !prevKeyA) {
            mc.options.keyRight.setDown(true);
            prevKeyD = true;
        }
    }

    private static void softReleaseDigMovementKeys(Minecraft mc) {
        pendingOnsetKey = 0;
        double fatigue = HumanRhythmEngine.getFatigueLevel();
        double releaseStaggerProb = DigPlannerMath.computeDiagonalStaggerProb(
                0.48, fatigue, HumanRhythmEngine.getVolatilityScale());
        DigPlannerMath.DiagonalRelease rel = DigPlannerMath.planDiagonalKeyRelease(
                digMoveW, digMoveS, digMoveA, digMoveD,
                releaseStaggerProb, fatigue,
                RNG.nextDouble(), RNG.nextDouble(), RNG.nextDouble());
        if (rel.holdTicks() > 0 && mc != null && mc.options != null && !HumanNavigator.isMoving()) {
            // Natural asymmetric 1-2 tick diagonal finger-lift stagger
            staggerW = rel.keepW();
            staggerS = rel.keepS();
            staggerA = rel.keepA();
            staggerD = rel.keepD();
            staggerReleaseTicks = rel.holdTicks();
            digMoveW = digMoveS = digMoveA = digMoveD = false;
            digMoveSprint = false;
            digMoveHoldTicks = 0;
            mc.options.keySprint.setDown(false);
            mc.options.keyUp.setDown(staggerW);
            mc.options.keyDown.setDown(staggerS);
            mc.options.keyLeft.setDown(staggerA);
            mc.options.keyRight.setDown(staggerD);
            prevKeyW = staggerW;
            prevKeyS = staggerS;
            prevKeyA = staggerA;
            prevKeyD = staggerD;
            return;
        }
        releaseDigMovementKeys(mc);
    }

    private static void tickStaggeredDigKeyRelease(Minecraft mc) {
        if (staggerReleaseTicks <= 0) return;
        if (--staggerReleaseTicks <= 0) {
            staggerW = staggerS = staggerA = staggerD = false;
            prevKeyW = prevKeyS = prevKeyA = prevKeyD = false;
            if (mc != null && mc.options != null && !HumanNavigator.isMoving()
                    && !digMoveW && !digMoveS && !digMoveA && !digMoveD) {
                HumanNavigator.releaseStrafeKeys(mc);
            }
        }
    }

    private static void releaseDigMovementKeys(Minecraft mc) {
        digMoveW = false;
        digMoveS = false;
        digMoveA = false;
        digMoveD = false;
        digMoveSneak = false;
        digMoveSprint = false;
        digMoveHoldTicks = 0;
        prevKeyW = prevKeyS = prevKeyA = prevKeyD = false;
        ledgeSneakHoldTicks = 0;
        staggerReleaseTicks = 0;
        staggerW = staggerS = staggerA = staggerD = false;
        pendingOnsetKey = 0;
        if (mc == null || mc.options == null || HumanNavigator.isMoving()) return;
        HumanNavigator.releaseStrafeKeys(mc);
        mc.options.keySprint.setDown(false);
        if (!ScaffoldController.isBusy() && !WaterClutchController.isBusy()) {
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
        }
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
        boolean check3x3 = activeTarget != null ? activeTarget.effective3x3() : cfg.dig3x3Mode;
        if (check3x3 && !is3x3PlaneSafe(level, player, hitPos, bhr.getDirection(), cfg.dig3x3AllowBoundarySpill)) {
            return false;
        }
        return true;
    }

    /**
     * Advances focus-epoch drift and micro-break block countdown on every completed block (including
     * continuous LMB sweep-carry streaks), returning {@code true} when a natural pause/rest tier is due
     * so continuous carry naturally lifts LMB for authentic human breaths instead of bypassing rest timers.
     */
    private static boolean advanceFocusAndCheckRestDue(LocalPlayer player, ClientLevel level,
                                                       SleekConfig cfg, boolean atTaskBoundary) {
        double reachNow = ReachCheck.getBreakReach(4.2);
        if (--blocksUntilFocusShift <= 0) {
            blocksUntilFocusShift = HumanLookController.exponentialTicks(55.0, 22, 120);
            targetPreferredDigDist = DigPlannerMath.samplePreferredDigDist(reachNow, HumanRhythmEngine.nextBeta(2.2, 2.4));
            targetFocusPaceMult = HumanRhythmEngine.softBoundFloat((float) Math.exp(RNG.nextGaussian() * 0.12), 0.78f, 1.32f);
        }
        // Smooth OU mean-reverting drift every block (eliminates step-function epoch jumps)
        preferredDigDist = DigPlannerMath.stepFocusEpochDrift(
                preferredDigDist, targetPreferredDigDist, 0.14, 0.035, RNG.nextGaussian(),
                Math.max(1.85, reachNow - 1.95), Math.max(2.35, reachNow - 0.42));
        focusPaceMult = (float) DigPlannerMath.stepFocusEpochDrift(
                focusPaceMult, targetFocusPaceMult, 0.14, 0.015, RNG.nextGaussian(), 0.78, 1.32);
        float pauseChance = Math.max(0.0f, Math.min(1.0f, cfg.pauseChance));
        if (pauseChance <= 0.02f) {
            return false;
        }
        if (blocksUntilMicroBreak > 0 && blocksUntilMicroBreak < Integer.MAX_VALUE) {
            blocksUntilMicroBreak--;
        }
        boolean safeForLongBreak = player != null
                && level != null
                && !player.isInWater()
                && player.onGround()
                && !HumanNavigator.isAdjacentToLava(level, HumanNavigator.getPlayerFeetPos(player));
        if (safeForLongBreak && (localTick >= nextLongAfkTick || localTick >= nextMedPauseTick)) {
            return true;
        }
        if (localTick >= nextShortPauseTick) {
            return true;
        }
        if (blocksUntilMicroBreak <= 0) {
            if (DigPlannerMath.shouldDeferMicroBreakForBoundary(deferredMicroBreakBlocks, atTaskBoundary, RNG.nextDouble())) {
                deferredMicroBreakBlocks++;
                return false;
            }
            deferredMicroBreakBlocks = 0;
            return true;
        }
        return false;
    }

    private static void scheduleDigCooldown(Minecraft mc, LocalPlayer player, SleekConfig cfg,
                                            boolean inFlow, boolean toolSwitched) {
        scheduleDigCooldown(mc, player, cfg, inFlow, toolSwitched, 5.0);
    }

    private static void scheduleDigCooldown(Minecraft mc, LocalPlayer player, SleekConfig cfg,
                                            boolean inFlow, boolean toolSwitched, double estNextSweepTicks) {
        if (inFlow) consecutiveBurst++;
        else consecutiveBurst = 0;
        HumanRhythmEngine.recordAction(inFlow);

        // Apply post-AFK wake-up warm-up ramp over the first 4-5 blocks after medium/long rests
        double warmupMult = DigPlannerMath.computePostRestWarmupMultiplier(postRestWarmupBlocks, lastRestDurationTicks);
        float effFocusPace = (float) Math.min(1.55, focusPaceMult * warmupMult);

        // Split brief pre-sweep hand-lift pause from total VPT Weibull release gap using the actual
        // estimated sweep duration so (pre-sweep pause + sweep) matches VPT Weibull cleanly.
        int delay = DigPlannerMath.sampleVptPreSweepPauseTicks(
                RNG, cfg.buildSpeed, effFocusPace, toolSwitched, activeBreakPace,
                HumanRhythmEngine.getPaceMultiplier(), HumanRhythmEngine.getVolatilityScale(),
                estNextSweepTicks);
        if (pendingBenchDropBreath) {
            pendingBenchDropBreath = false;
            delay += Math.min(18, HumanRhythmEngine.layerTransitionBreathTicks());
        }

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
                lastRestDurationTicks = afkTicks;
                postRestWarmupBlocks = 0;
                deepAfkPauseActive = true;
                deepAfkInitialTicks = delay;
                intentionalBreak = true;
                HumanLookController.resetCumulativeSameDirYaw();
                statusText = multiMinAfk ? "AFK BREAK" : "INSPECTING DIG";
                if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
            } else if (safeForLongBreak && localTick >= nextMedPauseTick) {
                nextMedPauseTick = localTick + HumanLookController.exponentialTicks((4800.0 / rateMult) / pauseScale, 1800, 11000);
                nextShortPauseTick = localTick + HumanLookController.exponentialTicks((1350.0 / rateMult) / pauseScale, 550, 3200);
                consecutiveBurst = 0;
                int medPause = HumanLookController.logNormalTicks(195.0 * pauseScale * (0.65 + 0.45 * pauseChance), 0.40, 85, 420);
                HumanRhythmEngine.recordRestTicks(medPause);
                delay += medPause;
                lastRestDurationTicks = medPause;
                postRestWarmupBlocks = 0;
                intentionalBreak = true;
                HumanLookController.resetCumulativeSameDirYaw();
                statusText = "INSPECTING DIG";
                if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
                if (!HumanLookController.isActive() && player != null && mc != null && mc.level != null) {
                    Vec3 lookPt = pickNaturalGlancePoint(mc, player, mc.level, lastDugPos);
                    if (lookPt != null) {
                        HumanLookController.aimAt(lookPt);
                    }
                }
            } else if (localTick >= nextShortPauseTick) {
                nextShortPauseTick = localTick + HumanLookController.exponentialTicks((1350.0 / rateMult) / pauseScale, 550, 3200);
                int inspect = HumanLookController.logNormalTicks(34.0 * pauseScale * (0.65 + 0.55 * pauseChance), 0.38, 16, 85);
                HumanRhythmEngine.recordRestTicks(inspect);
                delay += inspect;
                consecutiveBurst = 0;
                intentionalBreak = true;
                statusText = "INSPECTING DIG";
                if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
            } else if (blocksUntilMicroBreak <= 0) {
                blocksUntilMicroBreak = HumanLookController.exponentialTicks(
                        (22.0 / rateMult) / pauseScale, 12, 55);
                deferredMicroBreakBlocks = 0;
                int micro = HumanRhythmEngine.exGaussianTicks(5.2 * pauseScale, 1.5, 2.2, 3, 14);
                HumanRhythmEngine.recordRestTicks(micro);
                delay += micro;
                consecutiveBurst = 0;
                intentionalBreak = true;
            } else if (RNG.nextFloat() < pauseChance * 0.045f * pauseScale) {
                int glancePause = HumanRhythmEngine.exGaussianTicks(14.0 * pauseScale, 3.8, 6.5, 7, 38);
                HumanRhythmEngine.recordRestTicks(glancePause);
                delay += glancePause;
                intentionalBreak = true;
                statusText = "INSPECTING DIG";
                if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
            }
        }
        cooldownTicks = delay;
        if (intentionalBreak) {
            intentionalRestUntilTick = localTick + delay + 40L;
        }
    }

    // ---------------- Bounding Box, Quarry Gizmos, 3x3 Geometry & Targeting ----------------

    private static int[] getDigBounds() {
        if (!diggingStandaloneQuarry && BlueprintManager.hasPlacement()) {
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
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && hasQuarryInCurrentDimension(mc.level)) {
            QuarryPlannerMath.QuarryBounds qb = getQuarryBoundsObj();
            if (qb != null) {
                return new int[]{qb.minX(), qb.minY(), qb.minZ(), qb.maxX(), qb.maxY(), qb.maxZ()};
            }
        }
        return null;
    }

    private static QuarryPlannerMath.QuarryBounds getActiveDigBoundsObj(ClientLevel level) {
        int[] b = getDigBounds();
        if (b == null) return null;
        return new QuarryPlannerMath.QuarryBounds(b[0], b[1], b[2], b[3], b[4], b[5]);
    }

    private static BlockPos getActiveRegionAnchor() {
        int[] b = getDigBounds();
        if (b != null) {
            return new BlockPos((b[0] + b[3]) / 2, b[4], (b[2] + b[5]) / 2);
        }
        return BlueprintManager.getOrigin();
    }

    public static void emitQuarryGizmos(ClientLevel level) {
        if (level == null || !hasQuarryInCurrentDimension(level)) return;
        QuarryPlannerMath.QuarryBounds qb = getQuarryBoundsObj();
        if (qb == null) return;

        AABB box = new AABB(qb.minX(), qb.minY(), qb.minZ(), qb.maxX() + 1, qb.maxY() + 1, qb.maxZ() + 1);
        Gizmos.cuboid(box, STYLE_QUARRY_BOUNDS);
        if (quarryPos1 != null) Gizmos.cuboid(quarryPos1, 0.03f, STYLE_QUARRY_CORNER);
        if (quarryPos2 != null) Gizmos.cuboid(quarryPos2, 0.03f, STYLE_QUARRY_CORNER);

        if (isStandaloneQuarryActive()) {
            if (activeMacroSx != Integer.MIN_VALUE && activeMacroSy != Integer.MIN_VALUE && activeMacroSz != Integer.MIN_VALUE) {
                AABB secBox = new AABB(
                        qb.sectionMinX(activeMacroSx), qb.sectionMinY(activeMacroSy), qb.sectionMinZ(activeMacroSz),
                        qb.sectionMaxX(activeMacroSx) + 1, qb.sectionMaxY(activeMacroSy) + 1, qb.sectionMaxZ(activeMacroSz) + 1);
                Gizmos.cuboid(secBox, STYLE_MACRO_SECTION);
            }
            BlockPos tgt = getCurrentTargetPos();
            if (tgt != null) {
                Gizmos.cuboid(tgt, 0.022f, STYLE_QUARRY_TARGET);
                if (SleekConfig.get().diegetic3dFx && !thoughtPathTargets.isEmpty()) {
                    Vec3 prevPt = Vec3.atCenterOf(tgt);
                    for (int i = 0; i < thoughtPathTargets.size(); i++) {
                        BlockPos nxt = thoughtPathTargets.get(i);
                        float fade = 0.72f - i * 0.18f;
                        int boxCol = ((int) (fade * 255) << 24) | 0xF59E0B;
                        int fillCol = ((int) (fade * 0.18f * 255) << 24) | 0xF59E0B;
                        Gizmos.cuboid(nxt, 0.010f, GizmoStyle.strokeAndFill(boxCol, 1.5f, fillCol));
                        Vec3 nxtPt = Vec3.atCenterOf(nxt);
                        int lineCol = ((int) (fade * 0.88f * 255) << 24) | 0x34D399;
                        Gizmos.line(prevPt, nxtPt, lineCol, 1.8f);
                        prevPt = nxtPt;
                    }
                }
            }
        }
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
        if (ScaffoldController.isBlockingPlacedTempSolid(pos)) return false;
        if (SurvivalSupplyManager.isTaggedChestBlock(level, pos) || SurvivalSupplyManager.isSupplyContainer(state)) {
            return false;
        }
        if (!diggingStandaloneQuarry && BlueprintManager.hasPlacement()) {
            BlockState expected = BlueprintManager.getExpectedState(pos);
            if (expected != null && RedstonePlacementRules.isBlockCorrect(level, pos, state, expected)) {
                return false; // Already matches the blueprint block!
            }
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
     * - cross outside the dig bounding box (when {@code allowBoundarySpill} is false),
     * - hit an unbreakable block, container, spawner, temp scaffold, or already-correct blueprint block,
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
                if (cell.equals(feetUnder)) return false;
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

    private static int getCachedTopRemainingY(ClientLevel level, int[] b) {
        if (b == null || sectionStats.isEmpty()) return Integer.MIN_VALUE;
        QuarryPlannerMath.QuarryBounds qb = new QuarryPlannerMath.QuarryBounds(b[0], b[1], b[2], b[3], b[4], b[5]);
        if (level != null && !dirtySectionsQueue.isEmpty()) {
            long quickDeadline = System.nanoTime() + 350_000L;
            while (!dirtySectionsQueue.isEmpty() && System.nanoTime() < quickDeadline) {
                QuarryPlannerMath.SectionCoord sc = dirtySectionsQueue.pollFirst();
                if (sc == null) break;
                dirtySectionsSet.remove(sc);
                SectionStat prev = sectionStats.getOrDefault(sc, new SectionStat(0, Integer.MIN_VALUE, true));
                SectionStat next = scanSingleSection(level, qb, sc);
                sectionStats.put(sc, next);
                cachedRemainingDigBlocks += (next.remainingBlocks() - prev.remainingBlocks());
                if (cachedRemainingDigBlocks < 0) cachedRemainingDigBlocks = 0;
                if (prev.unloaded() != next.unloaded()) {
                    cachedUnloadedSectionsCount += next.unloaded() ? 1 : -1;
                    if (cachedUnloadedSectionsCount < 0) cachedUnloadedSectionsCount = 0;
                }
            }
        }
        int topY = Integer.MIN_VALUE;
        for (Map.Entry<QuarryPlannerMath.SectionCoord, SectionStat> e : sectionStats.entrySet()) {
            SectionStat st = e.getValue();
            if (st.unloaded() || st.remainingBlocks() <= 0) continue;
            if (level != null && !isSectionLoadedForBounds(level, qb, e.getKey())) continue;
            if (st.maxRemainingY() >= b[1] && st.maxRemainingY() <= b[4] && st.maxRemainingY() > topY) {
                topY = st.maxRemainingY();
            }
        }
        return topY;
    }

    private static void syncActiveBenchState(int[] b, int topY, boolean use3x3) {
        if (topY == Integer.MIN_VALUE || b == null) return;
        int benchHeight = DigPlannerMath.computeWorkingBenchHeight(use3x3, b[4] - b[1] + 1);
        if (activeBenchTopY == Integer.MIN_VALUE || topY > activeBenchTopY || topY < activeBenchFloorY) {
            boolean benchDropped = activeBenchTopY != Integer.MIN_VALUE && topY < activeBenchFloorY;
            activeBenchTopY = topY;
            activeBenchFloorY = Math.max(b[1], topY - benchHeight + 1);
            if (benchDropped) {
                layerLockBypassUntilTick = -100L;
                pendingBenchDropBreath = true;
                tunnelLaneActive = false;
                // Keep consistent ring direction down the next layer so corners feel natural
            }
        }
    }

    private static boolean isOreOrSoftPocketBlock(BlockState state) {
        if (state == null) return false;
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return path.endsWith("_ore")
                || path.equals("ancient_debris")
                || path.contains("dirt")
                || path.contains("gravel")
                || path.contains("sand")
                || path.equals("clay")
                || path.equals("mud")
                || path.equals("soul_soil");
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
        boolean allowSpill = cfg.dig3x3AllowBoundarySpill;

        // Release tunnel-lane lock as soon as the current wall edge ends or opens into a wide cave
        // so the miner turns cleanly onto the next ring edge or skips ahead around the cave.
        if (tunnelLaneActive && !hasActiveTunnelLaneWorkAhead(level, player, b, use3x3)) {
            tunnelLaneActive = false;
        }

        int targetTopY = getCachedTopRemainingY(level, b);
        if (targetTopY != Integer.MIN_VALUE) {
            syncActiveBenchState(b, targetTopY, use3x3);
        }
        boolean enforceWorkingBench = localTick >= layerLockBypassUntilTick;
        int benchFloorY = activeBenchFloorY;
        boolean lastInBench = lastDugPos != null && (benchFloorY == Integer.MIN_VALUE
                || (lastDugLayerY >= benchFloorY && lastDugLayerY <= activeBenchTopY));
        double stripAnchorX = lastInBench ? (lastDugPos.getX() + 0.5) : player.getX();
        double stripAnchorZ = lastInBench ? (lastDugPos.getZ() + 0.5) : player.getZ();

        boolean hasRunStep = lastDugPos != null && prevDugPos != null
                && lastDugPos.distManhattan(prevDugPos) <= (use3x3 ? 3 : 1);
        int runDx = hasRunStep ? Integer.signum(lastDugPos.getX() - prevDugPos.getX()) : 0;
        int runDy = hasRunStep ? Integer.signum(lastDugPos.getY() - prevDugPos.getY()) : 0;
        int runDz = hasRunStep ? Integer.signum(lastDugPos.getZ() - prevDugPos.getZ()) : 0;

        DigTarget best = null;
        thoughtCandidatesScratch.clear();

        for (int y = maxY; y >= minY; y--) {
            if (enforceWorkingBench && benchFloorY != Integer.MIN_VALUE && y < benchFloorY) {
                break;
            }
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (isSkipped(pos) || !level.isLoaded(pos)) continue;

                    BlockState state = level.getBlockState(pos);
                    if (!needsExcavation(level, pos, state)) continue;
                    if (touchesLava(level, pos)) continue;
                    if (pos.equals(feetUnder) && isUnsafeFloorDrop(level, pos)) continue;

                    // Prevent falling sand/gravel from collapsing onto the player's own head column
                    BlockState above = level.getBlockState(pos.above());
                    boolean fallingAbove = above.is(Blocks.SAND) || above.is(Blocks.RED_SAND) || above.is(Blocks.GRAVEL);
                    if (fallingAbove && x == feetPos.getX() && z == feetPos.getZ() && y >= feetPos.getY()) {
                        continue;
                    }

                    // Quick center-distance cull
                    double distSq = eye.distanceToSqr(x + 0.5, y + 0.5, z + 0.5);
                    if (distSq > (maxReach + 0.9) * (maxReach + 0.9)) continue;

                    // Evaluate face using unified 3x3 boundary-spill rule + 1x1 edge-trim fallback
                    FaceChoice choice = findBestVisibleDigFaceResult(
                            level, player, eye, feetUnder, pos, state, maxReach, use3x3, allowSpill);
                    if (choice == null) continue;

                    if (targetTopY == Integer.MIN_VALUE || y > targetTopY) {
                        targetTopY = y;
                        syncActiveBenchState(b, targetTopY, use3x3);
                        benchFloorY = activeBenchFloorY;
                    }

                    boolean eff3x3 = choice.mode() == QuarryPlannerMath.BreakMode.BREAK_3X3_IN_BOUNDS
                            || choice.mode() == QuarryPlannerMath.BreakMode.BREAK_3X3_SPILL;
                    boolean spilledBoundary = choice.mode() == QuarryPlannerMath.BreakMode.BREAK_3X3_SPILL;
                    boolean edgeFallback1x1 = use3x3 && choice.mode() == QuarryPlannerMath.BreakMode.BREAK_1X1_FALLBACK;

                    int toolSlot = HumanPlacer.findBestToolHotbarSlot(level, pos, inv, state);
                    // Natural lazy-tool continuity on isolated 1-block soft pockets (dirt/netherrack/sand)
                    // when no specific tool is required for drops and current tool still breaks quickly.
                    int curSlot = inv.getSelectedSlot();
                    if (cfg.microMistakes && toolSlot != curSlot && !state.requiresCorrectToolForDrops()
                            && !(state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.MYCELIUM) || state.is(Blocks.PODZOL))) {
                        float curProg = state.getDestroyProgress(player, level, pos);
                        if (curProg >= 0.20f) {
                            ItemStack curStack = inv.getItem(curSlot);
                            ItemStack bestStack = inv.getItem(toolSlot);
                            float curSpd = curStack.isEmpty() ? 1.0f : curStack.getItem().getDestroySpeed(curStack, state);
                            float bestSpd = bestStack.isEmpty() ? 1.0f : bestStack.getItem().getDestroySpeed(bestStack, state);
                            float estBestProg = curProg * (bestSpd / Math.max(0.5f, curSpd));
                            boolean sameSoftNeighbor = false;
                            for (Direction d : Direction.values()) {
                                BlockPos adj = pos.relative(d);
                                if (isInsideBounds(b, adj) && level.isLoaded(adj)
                                        && level.getBlockState(adj).getBlock() == state.getBlock()) {
                                    sameSoftNeighbor = true;
                                    break;
                                }
                            }
                            double softRoll = (DigPlannerMath.computeDeterministicBlockJitter(
                                    x, y, z, digSessionSalt ^ 0x50F7B10CL, 1.0) + 1.0) * 0.5;
                            if (DigPlannerMath.shouldKeepCurrentToolForSoftBlock(
                                    curProg, estBestProg, false, sameSoftNeighbor,
                                    HumanRhythmEngine.getFatigueLevel(),
                                    isBreakingActive || sweepCarryAttack, lmbBlocksInHold,
                                    softRoll)) {
                                toolSlot = curSlot;
                            }
                        }
                    }
                    int yield = choice.yield();

                    boolean aligned3x3 = false;
                    if (eff3x3) {
                        boolean alignedX = Math.floorMod(x - b[0], 3) == session3x3PhaseX;
                        boolean alignedY = Math.floorMod(y - b[1], 3) == 1;
                        boolean alignedZ = Math.floorMod(z - b[2], 3) == session3x3PhaseZ;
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

                    Vec3 toPt = choice.hit().getLocation().subtract(eye);
                    double len = toPt.length();
                    double dot = (len > 1.0e-5) ? Mth.clamp(gazeDir.dot(toPt.scale(1.0 / len)), -1.0, 1.0) : 1.0;
                    double jitter = DigPlannerMath.computeDeterministicBlockJitter(
                            x, y, z, digSessionSalt, 0.45 * HumanRhythmEngine.getJitterScale());
                    double stripOffset = computeRingScoreOffset(
                            x, z, b,
                            stripAnchorX, stripAnchorZ,
                            use3x3, distFromLast) * 1.25;
                    boolean sameBlockType = lastDugBlock != null && state.getBlock() == lastDugBlock;
                    double fovPenalty = DigPlannerMath.computeVisualConePenalty(dot);
                    double pocketBonus = DigPlannerMath.computeMaterialPocketBonus(
                            sameBlockType, isOreOrSoftPocketBlock(state), manhattanFromLast,
                            toolSlot == inv.getSelectedSlot());
                    double axisStyle = DigPlannerMath.computeSessionAxisStyleOffset(
                            sameColumnXZ, y < feetPos.getY(), manhattanFromLast, sessionVerticalBias);
                    double tunnelBias = 0.0;
                    int relY = y - feetPos.getY();
                    if (use3x3 && eff3x3 && relY == 1) {
                        if (tunnelLaneActive) {
                            int cross = tunnelLaneAlongX ? z : x;
                            int fwd = tunnelLaneDir * ((tunnelLaneAlongX ? x - feetPos.getX() : z - feetPos.getZ()));
                            if (cross == tunnelLaneCross && y == tunnelLaneCenterY && fwd >= 1 && fwd <= 4) {
                                tunnelBias = -14.0;
                            }
                        } else if (dot > 0.85) {
                            tunnelBias = -4.0;
                        }
                    } else if (!use3x3 && relY >= 0 && relY <= 2) {
                        if (tunnelLaneActive) {
                            int cross = tunnelLaneAlongX ? z : x;
                            int fwd = tunnelLaneDir * ((tunnelLaneAlongX ? x - feetPos.getX() : z - feetPos.getZ()));
                            if (cross == tunnelLaneCross && fwd >= 1 && fwd <= 4) {
                                // Clear the nearest 1-wide vertical slice smoothly (top/mid/bot) before stepping forward
                                tunnelBias = -14.0 + fwd * 1.4;
                                if (lastDugPos != null && (tunnelLaneAlongX ? lastDugPos.getZ() : lastDugPos.getX()) == cross
                                        && Math.abs(y - lastDugLayerY) == 1) {
                                    tunnelBias -= 1.8;
                                }
                            }
                        } else if (dot > 0.85) {
                            tunnelBias = -3.5;
                        }
                    }
                    double macroAffinity = QuarryPlannerMath.macroColumnAffinityOffset(x, z, activeMacroSx, activeMacroSz)
                            + stripOffset
                            + fovPenalty
                            + pocketBonus
                            + axisStyle
                            + tunnelBias
                            + (edgeFallback1x1 ? 4.2 : 0.0);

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
                            eff3x3,
                            yield,
                            spilledBoundary,
                            aligned3x3,
                            sameSector8x8,
                            lookaheadChain,
                            macroAffinity,
                            jitter);

                    DigTarget cand = new DigTarget(
                            pos.immutable(), choice.hit().getDirection(), choice.hit().getLocation(),
                            toolSlot, yield, eff3x3, score);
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
            // Boltzmann near-tie choice variability on fresh target selection breaks 100% deterministic argmin
            if (activeTarget == null) {
                int topK = Math.min(4, thoughtCandidatesScratch.size());
                double[] topScores = new double[topK];
                for (int i = 0; i < topK; i++) {
                    topScores[i] = thoughtCandidatesScratch.get(i).score();
                }
                double temp = 0.34 * HumanRhythmEngine.getVolatilityScale();
                int chosenIdx = DigPlannerMath.sampleSoftmaxCandidateIndex(topScores, topK, temp, RNG.nextDouble());
                best = thoughtCandidatesScratch.get(chosenIdx);
            }
            for (int i = 0; i < thoughtCandidatesScratch.size() && thoughtPathTargets.size() < 3; i++) {
                BlockPos candPos = thoughtCandidatesScratch.get(i).pos();
                if (!candPos.equals(best.pos()) && !thoughtPathTargets.contains(candPos)) {
                    thoughtPathTargets.add(candPos);
                }
            }
        }
        return best;
    }

    private static FaceChoice findBestVisibleDigFaceResult(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                           BlockPos feetUnder, BlockPos pos, BlockState state,
                                                           double maxReach, boolean use3x3, boolean allowBoundarySpill) {
        if (!use3x3) {
            BlockHitResult hit = findVisibleDigFace(level, player, eye, pos, state, maxReach, false, false);
            return hit != null ? new FaceChoice(hit, QuarryPlannerMath.BreakMode.BREAK_1X1_FALLBACK, 1) : null;
        }
        BlockHitResult strictHit = findVisibleDigFace(level, player, eye, pos, state, maxReach, true, false);
        if (strictHit != null) {
            return new FaceChoice(strictHit, QuarryPlannerMath.BreakMode.BREAK_3X3_IN_BOUNDS,
                    count3x3BlastYield(level, pos, strictHit.getDirection()));
        }
        if (allowBoundarySpill) {
            BlockHitResult spillHit = findVisibleDigFace(level, player, eye, pos, state, maxReach, true, true);
            if (spillHit != null) {
                return new FaceChoice(spillHit, QuarryPlannerMath.BreakMode.BREAK_3X3_SPILL,
                        count3x3BlastYield(level, pos, spillHit.getDirection()));
            }
        }
        if (!pos.equals(feetUnder) || !isUnsafeFloorDrop(level, pos)) {
            BlockHitResult singleHit = findVisibleDigFace(level, player, eye, pos, state, maxReach, false, false);
            if (singleHit != null) {
                return new FaceChoice(singleHit, QuarryPlannerMath.BreakMode.BREAK_1X1_FALLBACK, 1);
            }
        }
        return null;
    }

    private static boolean tryInPlaceReAimDigTarget(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                    SleekConfig cfg, boolean excludeCurrentFaceFirst) {
        if (activeTarget == null || activeTargetRetryCount >= 1) {
            return false;
        }
        BlockPos pos = activeTarget.pos();
        if (!level.isLoaded(pos)) return false;
        BlockState state = level.getBlockState(pos);
        if (!needsExcavation(level, pos, state)) return false;

        Vec3 eye = player.getEyePosition();
        double maxReach = ReachCheck.getBreakReach(4.2);
        digAttemptCounter++;
        HumanRhythmEngine.recordMicroError();
        Direction excludedFace = excludeCurrentFaceFirst ? activeTarget.face() : null;
        BlockHitResult retryHit = findVisibleDigFace(
                level, player, eye, pos, state, maxReach,
                activeTarget.effective3x3(), cfg.dig3x3AllowBoundarySpill, excludedFace, true);
        if (retryHit == null && excludedFace != null) {
            retryHit = findVisibleDigFace(
                    level, player, eye, pos, state, maxReach,
                    activeTarget.effective3x3(), cfg.dig3x3AllowBoundarySpill, null, true);
        }
        if (retryHit == null) return false;

        int yield = activeTarget.effective3x3() ? count3x3BlastYield(level, pos, retryHit.getDirection()) : 1;
        activeTargetRetryCount++;
        activeTarget = new DigTarget(pos, retryHit.getDirection(), retryHit.getLocation(),
                activeTarget.toolSlot(), yield, activeTarget.effective3x3(), activeTarget.score());
        aimTicks = 0;
        settleTicks = 0;
        blockedAimTicks = 0;
        offTargetGraceTicks = 0;
        Vec3 toRetry = retryHit.getLocation().subtract(eye);
        double retryLen = toRetry.length();
        double retryGazeDot = retryLen > 1.0e-5
                ? Mth.clamp(player.getViewVector(1.0f).dot(toRetry.scale(1.0 / retryLen)), -1.0, 1.0)
                : 1.0;
        requiredSettleTicks = Math.max(1, DigPlannerMath.computeVptDigSettleTicks(
                retryGazeDot, false, false, 0,
                cfg.buildSpeed, HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble()));
        isBreakingActive = false;
        sweepCarryAttack = false;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        HumanPlacer.releaseAttackKey(mc);
        double rad = RedstonePlacementRules.estimateAimTargetRadius(level, pos, retryHit.getDirection());
        HumanLookController.aimAtDigSweep(retryHit.getLocation(), rad, false, cfg.buildSpeed, activeBreakPace);
        return true;
    }

    private static BlockHitResult findVisibleDigFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos pos, BlockState state, double maxReach,
                                                     boolean use3x3, boolean allowBoundarySpill) {
        return findVisibleDigFace(level, player, eye, pos, state, maxReach, use3x3, allowBoundarySpill, null, false);
    }

    private static BlockHitResult findVisibleDigFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos pos, BlockState state, double maxReach,
                                                     boolean use3x3, boolean allowBoundarySpill,
                                                     Direction excludeFace, boolean ignoreApproachBias) {
        VoxelShape shape = state.getShape(level, pos);
        AABB box = shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds();

        // Compute incoming approach direction from last dug block blended with ergonomic eye-height
        // vertical conservation (and live crosshair entry direction when starting a fresh bench/patch).
        double boxCenterX = pos.getX() + (box.minX + box.maxX) * 0.5;
        double boxCenterY = pos.getY() + (box.minY + box.maxY) * 0.5;
        double boxCenterZ = pos.getZ() + (box.minZ + box.maxZ) * 0.5;
        double eyeHorizDist = Math.hypot(boxCenterX - eye.x, boxCenterZ - eye.z);
        double eyeElevBiasY = !ignoreApproachBias
                ? DigPlannerMath.computeEyeElevationFaceBias(eye.y, boxCenterY, eyeHorizDist)
                : 0.0;
        double appX = 0.0;
        double appY = eyeElevBiasY;
        double appZ = 0.0;
        Vec3 lookVec = player.getViewVector(1.0f);
        if (!ignoreApproachBias) {
            if (lastDugPos != null && lastDugPos.distManhattan(pos) <= 4) {
                appX = lastDugPos.getX() - pos.getX();
                appY = (lastDugPos.getY() - pos.getY()) * 0.72 + eyeElevBiasY * 0.45;
                appZ = lastDugPos.getZ() - pos.getZ();
            } else {
                // Blend live crosshair entry direction so fresh targets are entered from the near gaze side
                Vec3 projectedGaze = eye.add(lookVec.scale(Math.max(1.0, Math.min(4.2, eye.distanceTo(new Vec3(boxCenterX, boxCenterY, boxCenterZ))))));
                appX = Mth.clamp((projectedGaze.x - boxCenterX) * 0.45, -0.75, 0.75);
                appY = Mth.clamp((projectedGaze.y - boxCenterY) * 0.30 + eyeElevBiasY * 0.80, -0.75, 0.75);
                appZ = Mth.clamp((projectedGaze.z - boxCenterZ) * 0.45, -0.75, 0.75);
            }
        }
        boolean belowWaist = pos.getY() <= (HumanNavigator.getPlayerFeetPos(player).getY());

        BlockHitResult bestHit = null;
        double bestFaceScore = -Double.MAX_VALUE;

        for (Direction face : Direction.values()) {
            if (face == excludeFace) continue;
            Vec3 faceNormal = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
            Vec3 faceCenter = new Vec3(
                    pos.getX() + (box.minX + box.maxX) * 0.5 + face.getStepX() * (box.maxX - box.minX) * 0.5,
                    pos.getY() + (box.minY + box.maxY) * 0.5 + face.getStepY() * (box.maxY - box.minY) * 0.5,
                    pos.getZ() + (box.minZ + box.maxZ) * 0.5 + face.getStepZ() * (box.maxZ - box.minZ) * 0.5
            );
            Vec3 fromFaceToEye = eye.subtract(faceCenter);
            double eyeDistToFace = fromFaceToEye.length();
            if (eyeDistToFace < 1.0e-5) continue;
            double facingDot = fromFaceToEye.dot(faceNormal) / eyeDistToFace;
            if (facingDot <= 0.02) continue;

            if (use3x3 && !is3x3PlaneSafe(level, player, pos, face, allowBoundarySpill)) continue;

            double cx = (box.minX + box.maxX) * 0.5;
            double cy = (box.minY + box.maxY) * 0.5;
            double cz = (box.minZ + box.maxZ) * 0.5;
            double spanX = Math.max(0.0, (box.maxX - box.minX) * 0.5 - 0.12);
            double spanY = Math.max(0.0, (box.maxY - box.minY) * 0.5 - 0.12);
            double spanZ = Math.max(0.0, (box.maxZ - box.minZ) * 0.5 - 0.12);

            double aimJitterCfg = SleekConfig.get().aimJitter;
            double hashX = DigPlannerMath.computeDeterministicBlockJitter(
                    pos.getX(), pos.getY(), pos.getZ(), digSessionSalt ^ 0x517CC1B727220A95L, 1.0);
            double hashY = DigPlannerMath.computeDeterministicBlockJitter(
                    pos.getX(), pos.getY(), pos.getZ(), digSessionSalt ^ 0x2545F4914F6CDD1DL, 1.0);
            double hashZ = DigPlannerMath.computeDeterministicBlockJitter(
                    pos.getX(), pos.getY(), pos.getZ(), digSessionSalt ^ 0x94D049BB133111EBL, 1.0);
            // Attempt-salted deterministic scatter: pure/reproducible across candidate scans within a tick
            // (zero RNG mutation in scan loops) while shifting freshly on every block completion or re-aim.
            long attemptSalt = digSessionSalt ^ (digAttemptCounter * 0x9E3779B97F4A7C15L);
            double attemptX = DigPlannerMath.computeDeterministicBlockJitter(
                    pos.getX(), pos.getY(), pos.getZ(), attemptSalt ^ 0x6A09E667F3BCC908L, 0.52);
            double attemptY = DigPlannerMath.computeDeterministicBlockJitter(
                    pos.getX(), pos.getY(), pos.getZ(), attemptSalt ^ 0xBB67AE8584CAA73BL, 0.52);
            double attemptZ = DigPlannerMath.computeDeterministicBlockJitter(
                    pos.getX(), pos.getY(), pos.getZ(), attemptSalt ^ 0x3C6EF372FE94F82BL, 0.52);

            double effJitter = ignoreApproachBias ? (aimJitterCfg * 0.65) : aimJitterCfg;
            double biasOx = (face == Direction.EAST) ? box.maxX
                    : (face == Direction.WEST) ? box.minX
                    : DigPlannerMath.computeVptFaceHitCoord(box.minX, box.maxX, appX, hashX, effJitter, attemptX);
            double biasOy = (face == Direction.UP) ? box.maxY
                    : (face == Direction.DOWN) ? box.minY
                    : DigPlannerMath.computeVptFaceHitCoord(box.minY, box.maxY, appY, hashY, effJitter, attemptY);
            double biasOz = (face == Direction.SOUTH) ? box.maxZ
                    : (face == Direction.NORTH) ? box.minZ
                    : DigPlannerMath.computeVptFaceHitCoord(box.minZ, box.maxZ, appZ, hashZ, effJitter, attemptZ);

            // Probe natural approach-biased point first, then center & session-salted unbiased quadrants if occluded
            double[][] quadOffsets = {
                    {-0.64, -0.64}, {0.64, -0.64}, {-0.64, 0.64}, {0.64, 0.64}
            };
            int[] quadOrder = DigPlannerMath.computeFallbackProbeOrder(
                    pos.getX(), pos.getY(), pos.getZ(), digSessionSalt);
            BlockHitResult faceHit = null;
            for (int pIdx = 0; pIdx < 6; pIdx++) {
                double ox, oy, oz;
                if (pIdx == 0) {
                    ox = biasOx;
                    oy = biasOy;
                    oz = biasOz;
                } else {
                    double baseU = (pIdx == 1) ? 0.0 : quadOffsets[quadOrder[pIdx - 2]][0];
                    double baseV = (pIdx == 1) ? 0.0 : quadOffsets[quadOrder[pIdx - 2]][1];
                    double u = (pIdx == 1)
                            ? DigPlannerMath.computeNaturalFallbackProbeCoord(0.0, hashX, aimJitterCfg * 0.5)
                            : DigPlannerMath.computeNaturalFallbackProbeCoord(baseU, hashX, aimJitterCfg);
                    double v = (pIdx == 1)
                            ? DigPlannerMath.computeNaturalFallbackProbeCoord(0.0, hashZ, aimJitterCfg * 0.5)
                            : DigPlannerMath.computeNaturalFallbackProbeCoord(baseV, hashY, aimJitterCfg);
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
                Vec3 toFacePt = faceHit.getLocation().subtract(eye);
                double toFaceLen = toFacePt.length();
                double faceGazeDot = toFaceLen > 1.0e-5
                        ? Mth.clamp(lookVec.dot(toFacePt.scale(1.0 / toFaceLen)), -1.0, 1.0)
                        : 1.0;
                double faceTieJitter = DigPlannerMath.computeFaceTieBreakJitter(
                        pos.getX(), pos.getY(), pos.getZ(), face.ordinal(), digSessionSalt);
                double faceScore = DigPlannerMath.scoreDigFaceSelection(
                        facingDot, face == lastDugFace, face.getAxis() == Direction.Axis.Y,
                        belowWaist, use3x3, yield, faceGazeDot, faceTieJitter);
                if (faceScore > bestFaceScore) {
                    bestFaceScore = faceScore;
                    bestHit = faceHit;
                }
            }
        }
        return bestHit;
    }

    // ---------------- Safe Lava-Pocket Plugging ----------------

    private static void clearPendingLavaPlug() {
        pendingLavaPlugPos = null;
        pendingLavaSupportPos = null;
        pendingLavaSupportFace = null;
        pendingLavaHitPt = null;
        pendingLavaPlugItem = null;
        lavaPlugAimTicks = 0;
        lavaPlugSettleTicks = 0;
        lavaPlugRequiredSettleTicks = 1;
    }

    private static boolean tryPlugNearbyExposedLava(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        if (!cfg.autoPlugDigLava) {
            clearPendingLavaPlug();
            return false;
        }
        int[] b = getDigBounds();
        if (b == null || player.isInWater() || player.isInLava() || !player.onGround()) {
            clearPendingLavaPlug();
            return false;
        }
        if (HumanNavigator.isAdjacentToLava(level, HumanNavigator.getPlayerFeetPos(player))) {
            clearPendingLavaPlug();
            return false;
        }

        // Complete an in-flight plug placement if still valid
        if (pendingLavaPlugPos != null && pendingLavaSupportPos != null
                && pendingLavaSupportFace != null && pendingLavaHitPt != null && pendingLavaPlugItem != null) {
            if (!level.isLoaded(pendingLavaPlugPos)
                    || !HumanNavigator.isUnsafeFluid(level, pendingLavaPlugPos)
                    || !level.getBlockState(pendingLavaSupportPos).isSolid()) {
                markSectionsDirtyAround(pendingLavaPlugPos, 1);
                clearPendingLavaPlug();
                return false;
            }
            lavaPlugAimTicks++;
            if (lavaPlugAimTicks > activeLavaPlugMaxTicks) {
                badLavaPlugUntilTick.put(pendingLavaPlugPos, localTick + jitterBackoffTicks(160L));
                clearPendingLavaPlug();
                return false;
            }
            Inventory inv = player.getInventory();
            int plugSlot = SurvivalSupplyManager.findHotbarItem(inv, pendingLavaPlugItem);
            if (plugSlot < 0) {
                clearPendingLavaPlug();
                return false;
            }
            if (inv.getSelectedSlot() != plugSlot) {
                HumanPlacer.releaseAttackKey(mc);
                HumanHotbarController.stepTowardSlot(player, plugSlot, false);
                statusText = "PLUGGING LAVA";
                return true;
            }

            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            double plugRadius = RedstonePlacementRules.estimateAimTargetRadius(
                    level, pendingLavaSupportPos, pendingLavaSupportFace);
            if (!HumanLookController.isActive()
                    || HumanLookController.getTargetPoint() == null
                    || HumanLookController.getTargetPoint().distanceToSqr(pendingLavaHitPt) > 0.12 * 0.12) {
                HumanLookController.aimAtDigSweep(pendingLavaHitPt, plugRadius, false,
                        cfg.buildSpeed, DigPlannerMath.BreakPace.FAST);
            }
            statusText = "PLUGGING LAVA";

            if (!StationaryGate.isPlacementReady(player, false, true)) {
                HumanNavigator.applyIceBrakeIfSliding(mc, player, false, true);
                return true;
            }
            HumanNavigator.releaseIceBrakeKeys(mc);
            double plugEyeDist = player.getEyePosition().distanceTo(pendingLavaHitPt);
            float lavaTolDeg = DigPlannerMath.computeDynamicAimReadyTolDeg(plugEyeDist, plugRadius, false);
            if (mc.hitResult instanceof BlockHitResult bhr
                    && bhr.getType() == HitResult.Type.BLOCK
                    && bhr.getBlockPos().equals(pendingLavaSupportPos)
                    && bhr.getDirection() == pendingLavaSupportFace
                    && ReachCheck.isLiveHitWithinReach(player, level, bhr, false)
                    && HumanLookController.isDigCrosshairReady(lavaTolDeg)) {
                if (++lavaPlugSettleTicks >= lavaPlugRequiredSettleTicks) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, true, ClickArbiter.Source.AUTO_DIG);
                    if (res != InteractionResult.PASS) {
                        HumanLookController.applyClickMicroRecoil(player);
                        lastInteractionClickTick = localTick;
                        lastProgressTick = localTick;
                        consecutiveWalkFailures = 0;
                        consecutiveNoDigWalks = 0;
                        markSectionsDirtyAround(pendingLavaPlugPos, 1);
                        clearPendingLavaPlug();
                        cooldownTicks = HumanRhythmEngine.exGaussianTicks(2.4, 0.6, 0.8, 1, 5);
                    }
                }
            }
            return true;
        }

        Item plugItem = SurvivalSupplyManager.findUsablePlugSolidItem(player, true);
        if (plugItem == null) {
            return false;
        }
        int hotbarPlug = SurvivalSupplyManager.findHotbarItem(player.getInventory(), plugItem);
        if (hotbarPlug < 0) {
            if (SurvivalSupplyManager.tryStartBagSwap(mc, plugItem)) {
                HumanPlacer.releaseAttackKey(mc);
                releaseDigMovementKeys(mc);
                statusText = SurvivalSupplyManager.getStatusText();
                return true;
            }
            return false;
        }

        Vec3 eye = player.getEyePosition();
        double placeReach = ReachCheck.getPlaceReach(4.2);
        int reachCeil = (int) Math.ceil(placeReach) + 1;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        BlockPos feetAbove = feet.above();

        int minX = Math.max(b[0] - 1, Mth.floor(eye.x) - reachCeil);
        int maxX = Math.min(b[3] + 1, Mth.floor(eye.x) + reachCeil);
        int minY = Math.max(b[1] - 1, Mth.floor(eye.y) - reachCeil);
        int maxY = Math.min(b[4] + 1, Mth.floor(eye.y) + reachCeil);
        int minZ = Math.max(b[2] - 1, Mth.floor(eye.z) - reachCeil);
        int maxZ = Math.min(b[5] + 1, Mth.floor(eye.z) + reachCeil);

        BlockPos bestLava = null;
        BlockPos bestSupport = null;
        Direction bestFace = null;
        Vec3 bestHitPt = null;
        double bestLavaScore = Double.MAX_VALUE;
        Vec3 gazeVec = player.getViewVector(1.0f);

        for (int y = maxY; y >= minY; y--) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos lavaPos = new BlockPos(x, y, z);
                    if (!level.isLoaded(lavaPos)) continue;
                    Long badUntil = badLavaPlugUntilTick.get(lavaPos);
                    if (badUntil != null && localTick < badUntil) continue;
                    if (!level.getFluidState(lavaPos).is(FluidTags.LAVA)) continue;
                    if (lavaPos.equals(feet) || lavaPos.equals(feetAbove)) continue;

                    // Prioritize lava cells adjacent to remaining quarry/excavation work
                    boolean bordersWork = false;
                    for (Direction d : Direction.values()) {
                        BlockPos n = lavaPos.relative(d);
                        if (isInsideBounds(b, n) && level.isLoaded(n)
                                && needsExcavation(level, n, level.getBlockState(n))) {
                            bordersWork = true;
                            break;
                        }
                    }
                    if (!bordersWork) continue;

                    for (Direction supportDir : Direction.values()) {
                        BlockPos support = lavaPos.relative(supportDir);
                        if (!level.isLoaded(support)) continue;
                        BlockState st = level.getBlockState(support);
                        if (st.isAir() || st.canBeReplaced() || RedstonePlacementRules.isInteractiveBlock(st)) continue;
                        if (st.getCollisionShape(level, support).isEmpty()) continue;

                        Direction placeFace = supportDir.getOpposite();
                        double lx = DigPlannerMath.computeDeterministicBlockJitter(support.getX(), support.getY(), support.getZ(), digSessionSalt ^ 0xA5A5L, 1.0);
                        double ly = DigPlannerMath.computeDeterministicBlockJitter(support.getX(), support.getY(), support.getZ(), digSessionSalt ^ 0x5A5AL, 1.0);
                        double lz = DigPlannerMath.computeDeterministicBlockJitter(support.getX(), support.getY(), support.getZ(), digSessionSalt ^ 0x3C3CL, 1.0);
                        double supportHorizDist = Math.hypot((support.getX() + 0.5) - eye.x, (support.getZ() + 0.5) - eye.z);
                        double eyeBiasY = DigPlannerMath.computeEyeElevationFaceBias(eye.y, support.getY() + 0.5, supportHorizDist);
                        double ox = (placeFace == Direction.EAST) ? 0.99
                                : (placeFace == Direction.WEST) ? 0.01
                                : DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, lx, cfg.aimJitter, 0.0);
                        double oy = (placeFace == Direction.UP) ? 0.99
                                : (placeFace == Direction.DOWN) ? 0.01
                                : DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, eyeBiasY, ly, cfg.aimJitter, 0.0);
                        double oz = (placeFace == Direction.SOUTH) ? 0.99
                                : (placeFace == Direction.NORTH) ? 0.01
                                : DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, lz, cfg.aimJitter, 0.0);
                        Vec3 hitPt = new Vec3(support.getX() + ox, support.getY() + oy, support.getZ() + oz);
                        if (!ReachCheck.isPointWithinFaceReach(eye, hitPt, support, st, level, placeFace, placeReach)) {
                            continue;
                        }
                        Vec3 end = hitPt.add(hitPt.subtract(eye).normalize().scale(0.18));
                        BlockHitResult clip = level.clip(new ClipContext(
                                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                        if (clip.getType() == HitResult.Type.BLOCK
                                && clip.getBlockPos().equals(support)
                                && clip.getDirection() == placeFace) {
                            Vec3 toHit = clip.getLocation().subtract(eye);
                            double dist = Math.max(0.25, toHit.length());
                            double gazeDot = Mth.clamp(gazeVec.dot(toHit.scale(1.0 / dist)), -1.0, 1.0);
                            double lavaJitter = DigPlannerMath.computeDeterministicBlockJitter(
                                    lavaPos.getX(), lavaPos.getY(), lavaPos.getZ(), digSessionSalt ^ 0x6D2B79F5L, 0.35);
                            double candScore = dist + (1.0 - gazeDot) * 0.85 + lavaJitter;
                            if (candScore < bestLavaScore) {
                                bestLavaScore = candScore;
                                bestLava = lavaPos.immutable();
                                bestSupport = support.immutable();
                                bestFace = placeFace;
                                bestHitPt = clip.getLocation();
                            }
                        }
                    }
                }
            }
        }

        if (bestLava != null) {
            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            pendingLavaPlugPos = bestLava;
            pendingLavaSupportPos = bestSupport;
            pendingLavaSupportFace = bestFace;
            pendingLavaHitPt = bestHitPt;
            pendingLavaPlugItem = plugItem;
            lavaPlugAimTicks = 0;
            lavaPlugSettleTicks = 0;
            Vec3 toPlug = bestHitPt.subtract(eye);
            double plugLen = toPlug.length();
            double plugGazeDot = plugLen > 1.0e-5
                    ? Mth.clamp(gazeVec.dot(toPlug.scale(1.0 / plugLen)), -1.0, 1.0)
                    : 1.0;
            int plugFovDelay = DigPlannerMath.computeOutOfFovReactionDelayTicks(
                    plugGazeDot, HumanRhythmEngine.getFatigueLevel(), cfg.buildSpeed, RNG.nextDouble());
            lavaPlugRequiredSettleTicks = HumanRhythmEngine.exGaussianTicksUnpaced(1.3, 0.4, 0.5, 1, 3)
                    + Math.min(2, plugFovDelay);
            activeLavaPlugMaxTicks = HumanRhythmEngine.exGaussianTicksUnpaced(25.5, 2.5, 3.0, 21, 34);
            double plugRadius = RedstonePlacementRules.estimateAimTargetRadius(level, bestSupport, bestFace);
            HumanLookController.aimAtDigSweep(bestHitPt, plugRadius, false, cfg.buildSpeed, DigPlannerMath.BreakPace.FAST);
            statusText = "PLUGGING LAVA";
            return true;
        }
        return false;
    }

    // ---------------- Navigation, Macro Scheduling & High-Remnant Climbing ----------------

    private static boolean hasVisibleDigFaceFrom(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                 BlockPos feetUnder, BlockPos pos, BlockState state,
                                                 double maxReach, boolean use3x3, boolean allowBoundarySpill) {
        return findBestVisibleDigFaceResult(level, player, eye, feetUnder, pos, state, maxReach, use3x3, allowBoundarySpill) != null;
    }

    private static boolean tryWalkToNextDigSpot(LocalPlayer player, ClientLevel level, SleekConfig cfg,
                                                boolean allowHighRemnants) {
        int[] b = getDigBounds();
        QuarryPlannerMath.QuarryBounds qb = getActiveDigBoundsObj(level);
        if (b == null || qb == null) return false;

        long deadline = System.nanoTime() + WALK_PLANNER_BUDGET_NANOS;
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        double reach = ReachCheck.getBreakReach(4.2);
        double safeStandReach = Math.max(2.15, reach - 0.12);
        int reachCeil = (int) Math.ceil(reach) + 1;
        boolean use3x3 = cfg.dig3x3Mode;
        boolean allowSpill = cfg.dig3x3AllowBoundarySpill;
        int benchHeight = DigPlannerMath.computeWorkingBenchHeight(use3x3, b[4] - b[1] + 1);

        Set<BlockPos> reachable = HumanNavigator.floodWalkableArea(level, startFeet, 800);
        boolean floodComplete = !HumanNavigator.didLastFloodTimeOut() && reachable.size() < 800;

        // Refresh active macro section (human top-down working bench boustrophedon scheduler)
        ensureSectionCacheInitialized(qb);
        int targetTopY = getCachedTopRemainingY(level, b);
        if (targetTopY != Integer.MIN_VALUE) {
            syncActiveBenchState(b, targetTopY, use3x3);
        }
        int benchFloorY = activeBenchFloorY != Integer.MIN_VALUE
                ? activeBenchFloorY
                : (targetTopY != Integer.MIN_VALUE ? Math.max(b[1], targetTopY - benchHeight + 1) : b[1]);
        boolean lastInBench = lastDugPos != null && (targetTopY == Integer.MIN_VALUE
                || (lastDugLayerY >= benchFloorY && lastDugLayerY <= activeBenchTopY));
        double stripAnchorX = lastInBench ? (lastDugPos.getX() + 0.5) : player.getX();
        double stripAnchorZ = lastInBench ? (lastDugPos.getZ() + 0.5) : player.getZ();

        badStandUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badMacroSectionUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());

        List<QuarryPlannerMath.SectionSummary> pendingAll = buildPendingSectionSummaries(level, qb);
        QuarryPlannerMath.SectionSummary macroTarget = QuarryPlannerMath.selectCircularLayerMacroSectionExcluding(
                qb, startFeet.getX(), startFeet.getY(), startFeet.getZ(),
                stripAnchorX, stripAnchorZ, true, ringSpiralDir, use3x3, benchHeight,
                pendingAll, badMacroSectionUntilTick.keySet(), digSessionSalt);
        if (macroTarget != null) {
            activeMacroSx = macroTarget.sx();
            activeMacroSy = macroTarget.sy();
            activeMacroSz = macroTarget.sz();
        } else {
            activeMacroSx = Integer.MIN_VALUE;
            activeMacroSy = Integer.MIN_VALUE;
            activeMacroSz = Integer.MIN_VALUE;
        }

        List<BlockPos> localSpots = new ArrayList<>();
        for (BlockPos spot : reachable) {
            if (spot.equals(startFeet)) continue;
            if (spot.equals(justArrivedSpot) && localTick < justArrivedSpotUntilTick) continue;
            if (spot.getX() < b[0] - reachCeil || spot.getX() > b[3] + reachCeil) continue;
            if (spot.getZ() < b[2] - reachCeil || spot.getZ() > b[5] + reachCeil) continue;
            if (spot.getY() < b[1] - 4 || spot.getY() > b[4] + 2) continue;
            Long badUntil = badStandUntilTick.get(spot);
            if (badUntil != null && localTick < badUntil) continue;
            if (HumanNavigator.isAdjacentToLava(level, spot)) continue;
            localSpots.add(spot);
        }
        localSpots.sort(Comparator.comparingDouble(s -> startFeet.distSqr(s)));

        boolean enforceWorkingBench = localTick >= layerLockBypassUntilTick && targetTopY != Integer.MIN_VALUE;
        if (tryWalkBenchStripPass(player, level, b, qb, startFeet, reach, safeStandReach, reachCeil,
                use3x3, allowSpill, benchFloorY, targetTopY, enforceWorkingBench, stripAnchorX, stripAnchorZ,
                localSpots, reachable, floodComplete, pendingAll, macroTarget, deadline)) {
            return true;
        }

        // Phase 2b: Before building towers/pillars for elevated top blocks (hills, cliffs, canopy),
        // carve walkable benches cleanly on foot first.
        if (enforceWorkingBench) {
            layerLockBypassUntilTick = localTick + jitterBackoffTicks(45L);
            if (tryWalkBenchStripPass(player, level, b, qb, startFeet, reach, safeStandReach, reachCeil,
                    use3x3, allowSpill, benchFloorY, targetTopY, false, stripAnchorX, stripAnchorZ,
                    localSpots, reachable, floodComplete, pendingAll, macroTarget,
                    System.nanoTime() + (WALK_PLANNER_BUDGET_NANOS / 2))) {
                return true;
            }
        }

        // Phase 3: High/floating remnant scaffold/pillar climb ONLY when no walkable vantage exists
        if (allowHighRemnants
                && tryPlanHighRemnantAccess(player, level, cfg, qb, reachable, floodComplete, safeStandReach, use3x3, allowSpill)) {
            return true;
        }

        // Phase 4: Step-down terrace carving when excavation remains >3 blocks below player without stairs down
        if (tryWalkToTerraceStepDown(player, level, cfg, qb, reachable, safeStandReach, use3x3, allowSpill)) {
            return true;
        }

        return false;
    }

    private static boolean tryWalkBenchStripPass(
            LocalPlayer player, ClientLevel level, int[] b, QuarryPlannerMath.QuarryBounds qb,
            BlockPos startFeet, double reach, double safeStandReach, int reachCeil,
            boolean use3x3, boolean allowSpill, int benchFloorY, int targetTopY, boolean restrictToBench,
            double stripAnchorX, double stripAnchorZ,
            List<BlockPos> localSpots, Set<BlockPos> reachable, boolean floodComplete,
            List<QuarryPlannerMath.SectionSummary> pendingAll,
            QuarryPlannerMath.SectionSummary macroTarget, long deadline) {
        record StandCandidate(BlockPos standSpot, BlockPos targetPos, double targetEyeDist, double score) {}
        List<StandCandidate> reachableCands = new ArrayList<>();

        int aboveFloorSpotsFound = 0;
        for (BlockPos spot : localSpots) {
            if (System.nanoTime() > deadline) break;
            double surfY = HumanNavigator.getSurfaceY(level, spot);
            Vec3 simEye = new Vec3(spot.getX() + 0.5, surfY + 1.62, spot.getZ() + 0.5);
            BlockPos spotFeetUnder = spot.below();

            int minX = Math.max(b[0], spot.getX() - reachCeil);
            int maxX = Math.min(b[3], spot.getX() + reachCeil);
            int minY = restrictToBench ? Math.max(b[1], Math.max(benchFloorY, spot.getY() - 2)) : Math.max(b[1], spot.getY() - 2);
            int maxY = Math.min(b[4], spot.getY() + 5);
            int minZ = Math.max(b[2], spot.getZ() - reachCeil);
            int maxZ = Math.min(b[5], spot.getZ() + reachCeil);
            if (minY > maxY) continue;

            BlockPos bestBlock = null;
            double bestBlockPriority = Double.MAX_VALUE;
            double bestBlockEyeDist = 0.0;
            int coveredCount = 0;
            int aboveFloorCount = 0;

            for (int y = maxY; y >= minY; y--) {
                if (restrictToBench && y < benchFloorY) break;
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (isSkipped(pos) || !level.isLoaded(pos)) continue;
                        BlockState st = level.getBlockState(pos);
                        if (!needsExcavation(level, pos, st) || touchesLava(level, pos)) continue;
                        if (pos.equals(spotFeetUnder) && isUnsafeFloorDrop(level, pos)) continue;
                        if (ReachCheck.closestFaceDist(simEye, level, pos) > safeStandReach) continue;
                        if (!hasVisibleDigFaceFrom(level, player, simEye, spotFeetUnder, pos, st, reach, use3x3, allowSpill)) continue;

                        coveredCount++;
                        if (y >= spot.getY()) aboveFloorCount++;
                        double eyeDist = simEye.distanceTo(Vec3.atCenterOf(pos));
                        double stripPri = computeRingScoreOffset(
                                x, z, b,
                                stripAnchorX, stripAnchorZ,
                                use3x3, -1.0);
                        int belowBenchDrop = Math.max(0, benchFloorY - y);
                        int withinBenchDrop = Math.max(0, targetTopY - y);
                        double blockPri = belowBenchDrop * 16.0 + withinBenchDrop * 0.65 + stripPri + eyeDist * 0.6;
                        if (blockPri < bestBlockPriority) {
                            bestBlockPriority = blockPri;
                            bestBlock = pos;
                            bestBlockEyeDist = eyeDist;
                        }
                    }
                }
            }

            if (bestBlock != null) {
                double walkDist = Math.sqrt(startFeet.distSqr(spot));
                boolean belowFloorOnly = aboveFloorCount == 0;
                double stripOffset = computeRingScoreOffset(
                        bestBlock.getX(), bestBlock.getZ(), b,
                        stripAnchorX, stripAnchorZ,
                        use3x3, -1.0);
                int belowBenchDrop = Math.max(0, benchFloorY - bestBlock.getY());
                int withinBenchDrop = Math.max(0, targetTopY - bestBlock.getY());
                double score = belowBenchDrop * 22.0 + withinBenchDrop * 0.85
                        + stripOffset * 1.45
                        + (belowFloorOnly ? 3.5 : -aboveFloorCount * 0.55)
                        + walkDist * 0.95
                        + Math.abs(spot.getY() - startFeet.getY()) * 1.5
                        + Math.abs(bestBlockEyeDist - preferredDigDist) * 1.0
                        - Math.min(8, coveredCount) * 1.25
                        + QuarryPlannerMath.macroColumnAffinityOffset(
                                bestBlock.getX(), bestBlock.getZ(), activeMacroSx, activeMacroSz);
                if (lastDugPos != null) {
                    score += Math.sqrt(bestBlock.distSqr(lastDugPos)) * 0.35;
                }
                score += DigPlannerMath.computeDeterministicBlockJitter(
                        spot.getX(), spot.getY(), spot.getZ(), digSessionSalt ^ 0x91E10DA5L,
                        0.42 * HumanRhythmEngine.getJitterScale());
                reachableCands.add(new StandCandidate(spot.immutable(), bestBlock.immutable(), bestBlockEyeDist, score));
                if (!belowFloorOnly) aboveFloorSpotsFound++;
                if (reachableCands.size() >= 140 || (reachableCands.size() >= 48 && aboveFloorSpotsFound >= 6)) {
                    break;
                }
            }
        }

        // Phase 2: SectionCache-guided macro fallback (scans loaded sections first so nearby walkable spots
        // beat blind distant waypoints; only dispatches a bounded 56-block waypoint if no closer spot fits).
        List<StandCandidate> fallbackCands = new ArrayList<>();
        QuarryPlannerMath.SectionSummary distantWaypointSec = null;
        if (reachableCands.isEmpty()) {
            List<QuarryPlannerMath.SectionSummary> orderedSections = new ArrayList<>();
            boolean addedNonBackedOff = false;
            if (macroTarget != null && !macroTarget.unloaded()) {
                QuarryPlannerMath.SectionCoord mtCoord = new QuarryPlannerMath.SectionCoord(
                        macroTarget.sx(), macroTarget.sy(), macroTarget.sz());
                Long badSec = badMacroSectionUntilTick.get(mtCoord);
                if (badSec == null || localTick >= badSec) {
                    orderedSections.add(macroTarget);
                    addedNonBackedOff = true;
                }
            }
            for (QuarryPlannerMath.SectionSummary s : pendingAll) {
                if (!s.unloaded() && s.remainingBlocks() > 0 && !s.equals(macroTarget)) {
                    if (!restrictToBench || s.maxRemainingY() >= benchFloorY) {
                        QuarryPlannerMath.SectionCoord sc = new QuarryPlannerMath.SectionCoord(s.sx(), s.sy(), s.sz());
                        Long badSec = badMacroSectionUntilTick.get(sc);
                        if (badSec == null || localTick >= badSec) {
                            orderedSections.add(s);
                            addedNonBackedOff = true;
                        }
                    }
                }
            }
            if (!addedNonBackedOff) {
                if (macroTarget != null && !macroTarget.unloaded()) {
                    orderedSections.add(macroTarget);
                }
                for (QuarryPlannerMath.SectionSummary s : pendingAll) {
                    if (!s.unloaded() && s.remainingBlocks() > 0 && !s.equals(macroTarget)) {
                        if (!restrictToBench || s.maxRemainingY() >= benchFloorY) {
                            orderedSections.add(s);
                        }
                    }
                }
            }

            Set<BlockPos> seenFallback = new HashSet<>();
            long fallbackDeadline = System.nanoTime() + WALK_PLANNER_BUDGET_NANOS;
            for (int sIdx = 0; sIdx < Math.min(8, orderedSections.size()); sIdx++) {
                if (System.nanoTime() > fallbackDeadline || fallbackCands.size() >= 24) break;
                QuarryPlannerMath.SectionSummary sec = orderedSections.get(sIdx);
                if (restrictToBench && sec.maxRemainingY() < benchFloorY) continue;

                double secCx = Mth.clamp(sec.sx() * 16.0 + 8.0, b[0], b[3]);
                double secCz = Mth.clamp(sec.sz() * 16.0 + 8.0, b[2], b[5]);
                double horizToSec = Math.hypot(secCx - startFeet.getX(), secCz - startFeet.getZ());
                if (horizToSec > 56.0) {
                    if (distantWaypointSec == null) {
                        distantWaypointSec = sec;
                    }
                    continue;
                }

                int sMinX = qb.sectionMinX(sec.sx());
                int sMaxX = qb.sectionMaxX(sec.sx());
                int sMinY = restrictToBench ? Math.max(qb.sectionMinY(sec.sy()), benchFloorY) : qb.sectionMinY(sec.sy());
                int sMaxY = qb.sectionMaxY(sec.sy());
                int sMinZ = qb.sectionMinZ(sec.sz());
                int sMaxZ = qb.sectionMaxZ(sec.sz());
                if (sMinY > sMaxY) continue;

                for (int y = sMaxY; y >= sMinY; y--) {
                    if (restrictToBench && y < benchFloorY) break;
                    if (System.nanoTime() > fallbackDeadline || fallbackCands.size() >= 24) break;
                    for (int x = sMinX; x <= sMaxX; x++) {
                        if (System.nanoTime() > fallbackDeadline || fallbackCands.size() >= 24) break;
                        for (int z = sMinZ; z <= sMaxZ; z++) {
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
                                        if (spot.equals(justArrivedSpot) && localTick < justArrivedSpotUntilTick) continue;
                                        Long badUntil = badStandUntilTick.get(spot);
                                        if (badUntil != null && localTick < badUntil) continue;
                                        if (!HumanNavigator.isWalkableSpot(level, spot)) continue;
                                        if (HumanNavigator.isAdjacentToLava(level, spot)) continue;

                                        BlockPos spotFeetUnder = spot.below();
                                        if (pos.equals(spotFeetUnder) && isUnsafeFloorDrop(level, pos)) continue;
                                        double surfY = HumanNavigator.getSurfaceY(level, spot);
                                        Vec3 simEye = new Vec3(spot.getX() + 0.5, surfY + 1.62, spot.getZ() + 0.5);
                                        if (ReachCheck.closestFaceDist(simEye, level, pos) > safeStandReach) continue;
                                        if (!hasVisibleDigFaceFrom(level, player, simEye, spotFeetUnder, pos, st, reach, use3x3, allowSpill)) continue;

                                        seenFallback.add(spot.immutable());
                                        double walkDist = Math.sqrt(startFeet.distSqr(spot));
                                        double blockEyeDist = simEye.distanceTo(Vec3.atCenterOf(pos));
                                        double stripOffset = computeRingScoreOffset(
                                                x, z, b,
                                                stripAnchorX, stripAnchorZ,
                                                use3x3, -1.0);
                                        int belowBenchDrop = Math.max(0, benchFloorY - y);
                                        double score = belowBenchDrop * 20.0 + Math.max(0, targetTopY - y) * 0.8
                                                + stripOffset * 1.45 + walkDist * 1.10 + sIdx * 12.0
                                                + DigPlannerMath.computeDeterministicBlockJitter(
                                                        spot.getX(), spot.getY(), spot.getZ(), digSessionSalt ^ 0x91E10DA5L,
                                                        0.42 * HumanRhythmEngine.getJitterScale());
                                        fallbackCands.add(new StandCandidate(spot.immutable(), pos.immutable(), blockEyeDist, score));
                                        if (fallbackCands.size() >= 24) break;
                                    }
                                    if (fallbackCands.size() >= 24) break;
                                }
                                if (fallbackCands.size() >= 24) break;
                            }
                        }
                    }
                }
            }
        }

        List<StandCandidate> cands = !reachableCands.isEmpty() ? reachableCands : fallbackCands;
        cands.sort(Comparator.comparingDouble(StandCandidate::score));
        // Softmax near-tie vantage selection breaks 100% deterministic argmin spot choice on equivalent benches
        if (cands.size() > 1) {
            int topVantageK = Math.min(4, cands.size());
            double[] topVantageScores = new double[topVantageK];
            for (int i = 0; i < topVantageK; i++) {
                topVantageScores[i] = cands.get(i).score();
            }
            int chosenVantageIdx = DigPlannerMath.sampleSoftmaxCandidateIndex(
                    topVantageScores, topVantageK, 0.42 * HumanRhythmEngine.getVolatilityScale(), RNG.nextDouble());
            if (chosenVantageIdx > 0) {
                StandCandidate chosen = cands.remove(chosenVantageIdx);
                cands.add(0, chosen);
            }
        }
        int attempts = Math.min(10, cands.size());
        for (int i = 0; i < attempts; i++) {
            StandCandidate cand = cands.get(i);
            QuarryPlannerMath.SectionCoord candSec = new QuarryPlannerMath.SectionCoord(
                    cand.targetPos().getX() >> 4, cand.targetPos().getY() >> 4, cand.targetPos().getZ() >> 4);
            double walkHoriz = Math.hypot(cand.standSpot().getX() - startFeet.getX(), cand.standSpot().getZ() - startFeet.getZ());
            if (walkHoriz > 62.0) {
                if (tryWalkBoundedWaypointToward(
                        player, level, cand.standSpot().getX() + 0.5, cand.standSpot().getY(), cand.standSpot().getZ() + 0.5,
                        cand.targetPos(), candSec)) {
                    return true;
                }
            } else {
                double preciseMargin = 0.22 + RNG.nextDouble() * 0.20;
                boolean preciseWalk = cand.targetEyeDist() > safeStandReach - preciseMargin;
                boolean started = preciseWalk
                        ? HumanNavigator.navigateToPrecise(level, player, cand.standSpot())
                        : HumanNavigator.navigateTo(level, player, cand.standSpot());
                if (started) {
                    walkingToSpot = cand.standSpot();
                    walkingForTarget = cand.targetPos();
                    walkingForMacroSection = candSec;
                    activeWalkHandoff = DigPlannerMath.sampleWalkHandoffThresholds(
                            RNG, HumanRhythmEngine.getFatigueLevel());
                    recoveringWalk = false;
                    trackedWalkGoal = walkingToSpot;
                    trackedBestWalkDistSq = player.position().distanceToSqr(
                            walkingToSpot.getX() + 0.5, walkingToSpot.getY(), walkingToSpot.getZ() + 0.5);
                    trackedWalkProgressTick = localTick;
                    trackedWalkSessionStartTick = localTick;
                    return true;
                }
            }
            badStandUntilTick.put(cand.standSpot(), localTick + jitterBackoffTicks(140L));
        }

        if (reachableCands.isEmpty() && fallbackCands.isEmpty() && distantWaypointSec != null) {
            double secCx = Mth.clamp(distantWaypointSec.sx() * 16.0 + 8.0, b[0], b[3]);
            double secCy = Mth.clamp(restrictToBench ? benchFloorY : distantWaypointSec.maxRemainingY(), b[1], b[4]);
            double secCz = Mth.clamp(distantWaypointSec.sz() * 16.0 + 8.0, b[2], b[5]);
            QuarryPlannerMath.SectionCoord secCoord = new QuarryPlannerMath.SectionCoord(
                    distantWaypointSec.sx(), distantWaypointSec.sy(), distantWaypointSec.sz());
            if (tryWalkBoundedWaypointToward(player, level, secCx, secCy, secCz, null, secCoord)) {
                return true;
            }
            badMacroSectionUntilTick.put(secCoord, localTick + jitterBackoffTicks(160L));
        }
        return false;
    }

    private static boolean tryWalkBoundedWaypointToward(LocalPlayer player, ClientLevel level,
                                                        double tx, double ty, double tz,
                                                        BlockPos targetPos,
                                                        QuarryPlannerMath.SectionCoord targetSec) {
        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        double[] wp = QuarryPlannerMath.stepWaypointToward(
                player.getX(), player.getY(), player.getZ(), tx, ty, tz, 56.0);
        int baseX = Mth.floor(wp[0]);
        int baseZ = Mth.floor(wp[2]);
        int baseY = Mth.clamp(Mth.floor(wp[1]), level.getMinY() + 1, level.getMaxY() - 2);

        record WaypointCandidate(BlockPos spot, double distSq) {}
        List<WaypointCandidate> wpCands = new ArrayList<>();
        for (int r = 0; r <= 6; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = baseX + dx;
                    int z = baseZ + dz;
                    for (int dy = 0; Math.abs(dy) <= 10; dy = (dy >= 0 ? -dy - 1 : -dy)) {
                        int y = baseY + dy;
                        if (y < level.getMinY() + 1 || y > level.getMaxY() - 2) continue;
                        BlockPos cand = new BlockPos(x, y, z);
                        if (cand.equals(startFeet) || !level.isLoaded(cand)) continue;
                        if (cand.equals(justArrivedSpot) && localTick < justArrivedSpotUntilTick) continue;
                        Long badUntil = badStandUntilTick.get(cand);
                        if (badUntil != null && localTick < badUntil) continue;
                        if (!HumanNavigator.isWalkableSpot(level, cand) || HumanNavigator.isAdjacentToLava(level, cand)) continue;
                        double dSq = (cand.getX() - baseX) * (cand.getX() - baseX)
                                + (cand.getZ() - baseZ) * (cand.getZ() - baseZ)
                                + dy * dy * 0.35;
                        wpCands.add(new WaypointCandidate(cand.immutable(), dSq));
                    }
                }
            }
            if (wpCands.size() >= 6) break;
        }
        wpCands.sort(Comparator.comparingDouble(WaypointCandidate::distSq));

        int attempts = Math.min(4, wpCands.size());
        for (int i = 0; i < attempts; i++) {
            BlockPos cand = wpCands.get(i).spot();
            boolean longRange = startFeet.distSqr(cand) > HumanNavigator.MAX_ASTAR_RANGE * HumanNavigator.MAX_ASTAR_RANGE;
            if (longRange && !HumanNavigator.canAttemptLongRangeWalk(level, startFeet, cand)) {
                badStandUntilTick.put(cand, localTick + jitterBackoffTicks(140L));
                continue;
            }
            if (HumanNavigator.navigateTo(level, player, cand)) {
                walkingToSpot = cand;
                walkingForTarget = targetPos;
                walkingForMacroSection = targetSec;
                recoveringWalk = false;
                trackedWalkGoal = cand;
                trackedBestWalkDistSq = player.position().distanceToSqr(
                        cand.getX() + 0.5, cand.getY(), cand.getZ() + 0.5);
                trackedWalkProgressTick = localTick;
                trackedWalkSessionStartTick = localTick;
                return true;
            }
            badStandUntilTick.put(cand, localTick + jitterBackoffTicks(140L));
        }
        return false;
    }

    private static boolean tryWalkTowardPendingUnloadedSection(LocalPlayer player, ClientLevel level) {
        QuarryPlannerMath.QuarryBounds qb = getActiveDigBoundsObj(level);
        if (qb == null) return false;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        boolean use3x3 = SleekConfig.get().dig3x3Mode;
        int benchHeight = DigPlannerMath.computeWorkingBenchHeight(use3x3, qb.heightY());
        List<QuarryPlannerMath.SectionSummary> pending = buildPendingSectionSummaries(level, qb);
        QuarryPlannerMath.SectionSummary nextUnloaded = QuarryPlannerMath.selectCircularLayerMacroSectionExcluding(
                qb, feet.getX(), feet.getY(), feet.getZ(),
                player.getX(), player.getZ(), true, ringSpiralDir, use3x3, benchHeight,
                pending, badMacroSectionUntilTick.keySet(), digSessionSalt);
        if (nextUnloaded == null) return false;

        double tx = Mth.clamp(nextUnloaded.sx() * 16.0 + 8.0, qb.minX(), qb.maxX());
        double ty = Mth.clamp(nextUnloaded.sy() * 16.0 + 8.0, qb.minY(), qb.maxY());
        double tz = Mth.clamp(nextUnloaded.sz() * 16.0 + 8.0, qb.minZ(), qb.maxZ());
        QuarryPlannerMath.SectionCoord sc = new QuarryPlannerMath.SectionCoord(
                nextUnloaded.sx(), nextUnloaded.sy(), nextUnloaded.sz());
        if (tryWalkBoundedWaypointToward(player, level, tx, ty, tz, null, sc)) {
            return true;
        }
        badMacroSectionUntilTick.put(sc, localTick + jitterBackoffTicks(160L));
        return false;
    }

    private static boolean tryPlanHighRemnantAccess(LocalPlayer player, ClientLevel level, SleekConfig cfg,
                                                    QuarryPlannerMath.QuarryBounds qb,
                                                    Set<BlockPos> reachable, boolean floodComplete,
                                                    double safeStandReach, boolean use3x3, boolean allowSpill) {
        Minecraft mc = Minecraft.getInstance();
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        List<ScaffoldController.HighTarget> highRemnants = new ArrayList<>();
        BlockState dummySolid = Blocks.STONE.defaultBlockState();

        List<QuarryPlannerMath.SectionSummary> pending = buildPendingSectionSummaries(level, qb);
        for (QuarryPlannerMath.SectionSummary sec : pending) {
            if (sec.unloaded() || sec.remainingBlocks() <= 0) continue;
            if ((sec.sy() << 4) + 15 < feet.getY() + 3) continue;
            int sMinX = qb.sectionMinX(sec.sx());
            int sMaxX = qb.sectionMaxX(sec.sx());
            int sMinY = Math.max(qb.sectionMinY(sec.sy()), feet.getY() + 3);
            int sMaxY = qb.sectionMaxY(sec.sy());
            int sMinZ = qb.sectionMinZ(sec.sz());
            int sMaxZ = qb.sectionMaxZ(sec.sz());
            for (int y = sMaxY; y >= sMinY; y--) {
                for (int x = sMinX; x <= sMaxX; x++) {
                    for (int z = sMinZ; z <= sMaxZ; z++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (isSkipped(pos) || ScaffoldController.isTempTargetBlacklisted(pos) || !level.isLoaded(pos)) continue;
                        BlockState st = level.getBlockState(pos);
                        if (!needsExcavation(level, pos, st) || touchesLava(level, pos)) continue;
                        if (!hasAnyOpenNeighbor(level, pos)) continue;
                        highRemnants.add(new ScaffoldController.HighTarget(pos.immutable(), dummySolid));
                        if (highRemnants.size() >= 24) break;
                    }
                    if (highRemnants.size() >= 24) break;
                }
                if (highRemnants.size() >= 24) break;
            }
            if (highRemnants.size() >= 24) break;
        }
        if (highRemnants.isEmpty()) return false;

        highRemnants.sort(Comparator
                .<ScaffoldController.HighTarget>comparingInt(h -> level.getBlockState(h.worldPos().below()).canBeReplaced() ? 0 : 1)
                .thenComparingDouble(h -> feet.distSqr(h.worldPos())));
        double reach = ReachCheck.getBreakReach(4.2);

        if (cfg.useBambooScaffolding) {
            boolean climbed = ScaffoldController.tryPlanPlatformClimb(player, level, highRemnants, (tPos, exp) -> {
                List<BlockPos> vantages = new ArrayList<>();
                BlockState st = level.getBlockState(tPos);
                if (!level.isLoaded(tPos) || !needsExcavation(level, tPos, st)) return vantages;
                for (int dy = -3; dy <= 1; dy++) {
                    for (int dx = -3; dx <= 3; dx++) {
                        for (int dz = -3; dz <= 3; dz++) {
                            if (dx * dx + dz * dz > 10) continue;
                            BlockPos v = new BlockPos(tPos.getX() + dx, tPos.getY() + dy, tPos.getZ() + dz);
                            if (!level.isLoaded(v) || !HumanNavigator.isWalkableSpot(level, v)) continue;
                            if (HumanNavigator.isAdjacentToLava(level, v)) continue;
                            Vec3 eye = new Vec3(v.getX() + 0.5, v.getY() + 1.62, v.getZ() + 0.5);
                            if (ReachCheck.closestFaceDist(eye, level, tPos) <= safeStandReach
                                    && hasVisibleDigFaceFrom(level, player, eye, v.below(), tPos, st, reach, use3x3, allowSpill)) {
                                vantages.add(v.immutable());
                            }
                        }
                    }
                }
                return vantages;
            }, reachable, floodComplete);
            if (climbed) return true;

            ScaffoldController.EyePlacementValidator digValidator = (eyePos, tPos, exp) -> {
                if (!level.isLoaded(tPos)) return null;
                BlockState st = level.getBlockState(tPos);
                if (!needsExcavation(level, tPos, st) || touchesLava(level, tPos)) return null;
                BlockPos feetUnder = new BlockPos(Mth.floor(eyePos.x), Mth.floor(eyePos.y - 1.62) - 1, Mth.floor(eyePos.z));
                FaceChoice fc = findBestVisibleDigFaceResult(level, player, eyePos, feetUnder, tPos, st, reach, use3x3, allowSpill);
                return fc != null ? fc.hit().getLocation() : null;
            };
            if (ScaffoldController.tryPlanTower(player, level, highRemnants, digValidator, reachable, floodComplete)) {
                return true;
            }
        }

        if (cfg.useTempSolidBlocks) {
            ScaffoldController.EyePlacementValidator tempValidator = (eyePos, tPos, exp) -> {
                if (!level.isLoaded(tPos)) return null;
                BlockState st = level.getBlockState(tPos);
                if (!needsExcavation(level, tPos, st) || touchesLava(level, tPos)) return null;
                BlockPos feetUnder = new BlockPos(Mth.floor(eyePos.x), Mth.floor(eyePos.y - 1.62) - 1, Mth.floor(eyePos.z));
                FaceChoice fc = findBestVisibleDigFaceResult(level, player, eyePos, feetUnder, tPos, st, reach, use3x3, allowSpill);
                return fc != null ? fc.hit().getLocation() : null;
            };
            if (ScaffoldController.tryPlanTempSolidSupport(
                    mc, player, level, highRemnants, List.of(), tempValidator, reachable, floodComplete)) {
                return true;
            }
        }
        return false;
    }

    private static boolean tryWalkToTerraceStepDown(LocalPlayer player, ClientLevel level, SleekConfig cfg,
                                                    QuarryPlannerMath.QuarryBounds qb,
                                                    Set<BlockPos> reachable, double safeStandReach,
                                                    boolean use3x3, boolean allowSpill) {
        if (reachable == null || reachable.isEmpty()) return false;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);

        // Only engage step-down bench carving when remaining quarry work sits below the player
        boolean hasDeepWork = false;
        for (QuarryPlannerMath.SectionSummary sec : buildPendingSectionSummaries(level, qb)) {
            if (!sec.unloaded() && sec.remainingBlocks() > 0 && qb.sectionMinY(sec.sy()) < feet.getY()) {
                hasDeepWork = true;
                break;
            }
        }
        if (!hasDeepWork) return false;

        double reach = ReachCheck.getBreakReach(4.2);
        BlockPos bestStand = null;
        BlockPos bestTarget = null;
        double bestScore = Double.MAX_VALUE;

        for (BlockPos spot : reachable) {
            if (spot.getY() > feet.getY() + 1 || spot.getY() < qb.minY() + 1) continue;
            if (HumanNavigator.isAdjacentToLava(level, spot)) continue;
            Long badUntil = badStandUntilTick.get(spot);
            if (badUntil != null && localTick < badUntil) continue;

            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos terraceStep = spot.relative(dir).below();
                if (!qb.contains(terraceStep.getX(), terraceStep.getY(), terraceStep.getZ())) continue;
                if (isSkipped(terraceStep) || !level.isLoaded(terraceStep)) continue;
                BlockState st = level.getBlockState(terraceStep);
                if (!needsExcavation(level, terraceStep, st) || touchesLava(level, terraceStep)) continue;
                if (isUnsafeFloorDrop(level, terraceStep)) continue;

                // Ensure carving this ledge creates a safe walkable 1-block step-down
                BlockPos stepStand = terraceStep.above();
                if (!HumanNavigator.isPassableBlock(level, stepStand)
                        || !HumanNavigator.isPassableBlock(level, stepStand.above())) {
                    continue;
                }
                double surfY = HumanNavigator.getSurfaceY(level, spot);
                Vec3 simEye = new Vec3(spot.getX() + 0.5, surfY + 1.62, spot.getZ() + 0.5);
                if (ReachCheck.closestFaceDist(simEye, level, terraceStep) > safeStandReach) continue;
                if (!hasVisibleDigFaceFrom(level, player, simEye, spot.below(), terraceStep, st, reach, false, false)) continue;

                double score = Math.sqrt(feet.distSqr(spot)) + (spot.getY() - qb.minY()) * 0.25;
                if (score < bestScore) {
                    bestScore = score;
                    bestStand = spot.immutable();
                    bestTarget = terraceStep.immutable();
                }
            }
        }

        if (bestStand != null) {
            boolean closeStand = feet.distSqr(bestStand) <= 4.5 * 4.5;
            boolean started = closeStand
                    ? HumanNavigator.navigateToPrecise(level, player, bestStand)
                    : HumanNavigator.navigateTo(level, player, bestStand);
            if (started) {
                walkingToSpot = bestStand;
                walkingForTarget = bestTarget;
                walkingForMacroSection = bestTarget != null
                        ? new QuarryPlannerMath.SectionCoord(bestTarget.getX() >> 4, bestTarget.getY() >> 4, bestTarget.getZ() >> 4)
                        : null;
                recoveringWalk = false;
                trackedWalkGoal = bestStand;
                trackedBestWalkDistSq = player.position().distanceToSqr(
                        bestStand.getX() + 0.5, bestStand.getY(), bestStand.getZ() + 0.5);
                trackedWalkProgressTick = localTick;
                trackedWalkSessionStartTick = localTick;
                return true;
            }
        }
        return false;
    }

    // ---------------- Dirty-Cached 16x16x16 Section Scanner ----------------

    public static void invalidateSectionCache() {
        cachedStatsBounds = null;
        sectionStats.clear();
        dirtySectionsQueue.clear();
        dirtySectionsSet.clear();
        cachedUnloadedSectionsCount = 0;
        activeMacroSx = Integer.MIN_VALUE;
        activeMacroSy = Integer.MIN_VALUE;
        activeMacroSz = Integer.MIN_VALUE;
        activeBenchTopY = Integer.MIN_VALUE;
        activeBenchFloorY = Integer.MIN_VALUE;
        layerLockBypassUntilTick = -100L;
    }

    private static void ensureSectionCacheInitialized(QuarryPlannerMath.QuarryBounds qb) {
        if (qb == null) {
            invalidateSectionCache();
            return;
        }
        if (qb.equals(cachedStatsBounds) && !sectionStats.isEmpty()) {
            return;
        }
        cachedStatsBounds = qb;
        sectionStats.clear();
        dirtySectionsQueue.clear();
        dirtySectionsSet.clear();
        cachedTotalDigBlocks = 0;
        cachedRemainingDigBlocks = 0;
        cachedUnloadedSectionsCount = 0;

        // Enqueue top-down, serpentine order so macro progress converges top-to-bottom quickly
        int minSy = qb.minSy(), maxSy = qb.maxSy();
        int minSx = qb.minSx(), maxSx = qb.maxSx();
        int minSz = qb.minSz(), maxSz = qb.maxSz();
        for (int sy = maxSy; sy >= minSy; sy--) {
            for (int sz = minSz; sz <= maxSz; sz++) {
                boolean rev = ((sz - minSz) & 1) == 1;
                for (int i = 0; i <= (maxSx - minSx); i++) {
                    int sx = rev ? (maxSx - i) : (minSx + i);
                    QuarryPlannerMath.SectionCoord sc = new QuarryPlannerMath.SectionCoord(sx, sy, sz);
                    sectionStats.put(sc, new SectionStat(0, Integer.MIN_VALUE, true));
                    cachedUnloadedSectionsCount++;
                    dirtySectionsQueue.addLast(sc);
                    dirtySectionsSet.add(sc);
                }
            }
        }
    }

    private static void markSectionsDirtyAround(BlockPos pos, int blockRadius) {
        if (pos == null || cachedStatsBounds == null) return;
        int minSx = Math.max(cachedStatsBounds.minSx(), (pos.getX() - blockRadius) >> 4);
        int maxSx = Math.min(cachedStatsBounds.maxSx(), (pos.getX() + blockRadius) >> 4);
        int minSy = Math.max(cachedStatsBounds.minSy(), (pos.getY() - blockRadius) >> 4);
        int maxSy = Math.min(cachedStatsBounds.maxSy(), (pos.getY() + blockRadius) >> 4);
        int minSz = Math.max(cachedStatsBounds.minSz(), (pos.getZ() - blockRadius) >> 4);
        int maxSz = Math.min(cachedStatsBounds.maxSz(), (pos.getZ() + blockRadius) >> 4);
        for (int sy = minSy; sy <= maxSy; sy++) {
            for (int sx = minSx; sx <= maxSx; sx++) {
                for (int sz = minSz; sz <= maxSz; sz++) {
                    QuarryPlannerMath.SectionCoord sc = new QuarryPlannerMath.SectionCoord(sx, sy, sz);
                    if (sectionStats.containsKey(sc) && dirtySectionsSet.add(sc)) {
                        dirtySectionsQueue.addFirst(sc);
                    }
                }
            }
        }
    }

    private static boolean isSectionLoadedForBounds(ClientLevel level, QuarryPlannerMath.QuarryBounds qb,
                                                    QuarryPlannerMath.SectionCoord sc) {
        int x0 = qb.sectionMinX(sc.sx());
        int x1 = qb.sectionMaxX(sc.sx());
        int z0 = qb.sectionMinZ(sc.sz());
        int z1 = qb.sectionMaxZ(sc.sz());
        int midY = qb.sectionMinY(sc.sy());
        return level.isLoaded(new BlockPos(x0, midY, z0))
                && level.isLoaded(new BlockPos(x1, midY, z1));
    }

    private static SectionStat scanSingleSection(ClientLevel level, QuarryPlannerMath.QuarryBounds qb,
                                                   QuarryPlannerMath.SectionCoord sc) {
        if (!isSectionLoadedForBounds(level, qb, sc)) {
            return new SectionStat(0, Integer.MIN_VALUE, true);
        }
        int x0 = qb.sectionMinX(sc.sx());
        int x1 = qb.sectionMaxX(sc.sx());
        int y0 = qb.sectionMinY(sc.sy());
        int y1 = qb.sectionMaxY(sc.sy());
        int z0 = qb.sectionMinZ(sc.sz());
        int z1 = qb.sectionMaxZ(sc.sz());
        int rem = 0;
        int maxRemY = Integer.MIN_VALUE;
        for (int y = y1; y >= y0; y--) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.isLoaded(pos)) {
                        return new SectionStat(rem, maxRemY, true);
                    }
                    if (needsExcavation(level, pos, level.getBlockState(pos)) && !touchesLava(level, pos)) {
                        rem++;
                        if (y > maxRemY) maxRemY = y;
                    }
                }
            }
        }
        return new SectionStat(rem, maxRemY, false);
    }

    private static void stepSectionStatsIfNeeded(ClientLevel level) {
        if (level == null) return;
        QuarryPlannerMath.QuarryBounds qb = getActiveDigBoundsObj(level);
        if (qb == null) {
            invalidateSectionCache();
            cachedRemainingDigBlocks = 0;
            return;
        }
        ensureSectionCacheInitialized(qb);

        // Periodically check sections still marked unloaded so they get scanned as soon as the player approaches them.
        // Never flip already-scanned cleared sections back to unloaded if the player later walks out of render distance.
        if ((localTick % 20L == 0L) && !sectionStats.isEmpty()) {
            for (Map.Entry<QuarryPlannerMath.SectionCoord, SectionStat> e : sectionStats.entrySet()) {
                if (!e.getValue().unloaded()) continue;
                QuarryPlannerMath.SectionCoord sc = e.getKey();
                if (isSectionLoadedForBounds(level, qb, sc) && dirtySectionsSet.add(sc)) {
                    dirtySectionsQueue.addLast(sc);
                }
            }
        }

        if (dirtySectionsQueue.isEmpty()) return;

        long deadline = System.nanoTime() + STATS_SCAN_BUDGET_NANOS;
        while (!dirtySectionsQueue.isEmpty() && System.nanoTime() < deadline) {
            QuarryPlannerMath.SectionCoord sc = dirtySectionsQueue.pollFirst();
            if (sc == null) break;
            dirtySectionsSet.remove(sc);

            SectionStat prev = sectionStats.getOrDefault(sc, new SectionStat(0, Integer.MIN_VALUE, true));
            SectionStat next = scanSingleSection(level, qb, sc);
            sectionStats.put(sc, next);

            cachedRemainingDigBlocks += (next.remainingBlocks() - prev.remainingBlocks());
            if (cachedRemainingDigBlocks < 0) cachedRemainingDigBlocks = 0;
            if (prev.unloaded() != next.unloaded()) {
                cachedUnloadedSectionsCount += next.unloaded() ? 1 : -1;
                if (cachedUnloadedSectionsCount < 0) cachedUnloadedSectionsCount = 0;
            }
        }
        if (cachedRemainingDigBlocks > cachedTotalDigBlocks) {
            cachedTotalDigBlocks = cachedRemainingDigBlocks;
        }
        statsComputedAtTick = localTick;
    }

    private static List<QuarryPlannerMath.SectionSummary> buildPendingSectionSummaries(
            ClientLevel level, QuarryPlannerMath.QuarryBounds qb) {
        ensureSectionCacheInitialized(qb);
        List<QuarryPlannerMath.SectionSummary> out = new ArrayList<>();
        for (Map.Entry<QuarryPlannerMath.SectionCoord, SectionStat> e : sectionStats.entrySet()) {
            QuarryPlannerMath.SectionCoord sc = e.getKey();
            SectionStat st = e.getValue();
            boolean dirty = dirtySectionsSet.contains(sc);
            boolean unloaded = st.unloaded() || !isSectionLoadedForBounds(level, qb, sc);
            if (unloaded || dirty || st.remainingBlocks() > 0) {
                int estMaxY = st.maxRemainingY() != Integer.MIN_VALUE ? st.maxRemainingY() : qb.sectionMaxY(sc.sy());
                out.add(new QuarryPlannerMath.SectionSummary(
                        sc.sx(), sc.sy(), sc.sz(), st.remainingBlocks(), estMaxY, unloaded || dirty));
            }
        }
        return out;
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
                    return computeNaturalBlockPoint(cand, player.getEyePosition());
                }
            }
        }
        double ang = Math.toRadians(player.getYRot() + 90.0 + (RNG.nextGaussian() * 28.0));
        double dist = 5.0 + RNG.nextDouble() * 3.5;
        double dy = (RNG.nextDouble() - 0.35) * 1.4;
        return player.getEyePosition().add(Math.cos(ang) * dist, dy, Math.sin(ang) * dist);
    }

    private static void stabilizeWaterAndIceIfNeeded(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                     boolean allowIceBrake) {
        if (mc == null || player == null || level == null) return;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        boolean onScaffold = level.getBlockState(feet).is(Blocks.SCAFFOLDING);
        if (player.isInWater() && !onScaffold) {
            if (activeWaterAnchor == null) {
                activeWaterAnchor = player.position();
                waterStationDeadzone = 0.14 + RNG.nextDouble() * 0.10;
            }
            HumanNavigator.holdStationInWater(mc, player, activeWaterAnchor.x, activeWaterAnchor.z, waterStationDeadzone);
            treadWaterIfFloating(mc, player, level);
        } else {
            activeWaterAnchor = null;
            waterTreadJumpDown = false;
            waterTreadHoldTicks = 0;
            if (!HumanNavigator.isMoving() && !ScaffoldController.isBusy() && !WaterClutchController.isBusy()
                    && mc != null && mc.options != null) {
                mc.options.keyJump.setDown(false);
            }
            if (allowIceBrake && !onScaffold && player.onGround()
                    && !StationaryGate.isPlacementReady(player, false, true)) {
                HumanNavigator.applyIceBrakeIfSliding(mc, player, false, true);
            } else if (allowIceBrake) {
                HumanNavigator.releaseIceBrakeKeys(mc);
            }
        }
    }

    private static void treadWaterIfFloating(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (mc == null || mc.options == null || player == null || level == null) return;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        if (!player.isInWater() || player.onGround() || level.getBlockState(feet).is(Blocks.SCAFFOLDING)) {
            waterTreadJumpDown = false;
            waterTreadHoldTicks = 0;
            if (!HumanNavigator.isMoving() && !ScaffoldController.isBusy() && !WaterClutchController.isBusy()) {
                mc.options.keyJump.setDown(false);
            }
            return;
        }
        if (--waterBobTicks <= 0) {
            waterBobTicks = HumanRhythmEngine.exGaussianTicksUnpaced(11.5, 2.5, 3.0, 7, 20);
            waterBobTarget = 0.10 + RNG.nextDouble() * 0.28;
        }
        int sampledHold = HumanRhythmEngine.exGaussianTicksUnpaced(3.1, 0.7, 0.9, 2, 5);
        DigPlannerMath.WaterTreadDecision decision = DigPlannerMath.stepWaterTreadHysteresis(
                player.isUnderWater(), player.getY() - feet.getY(), waterBobTarget,
                waterTreadJumpDown, waterTreadHoldTicks, sampledHold);
        waterTreadJumpDown = decision.jumpDown();
        waterTreadHoldTicks = decision.nextHoldTicks();
        mc.options.keyJump.setDown(waterTreadJumpDown);
    }

    private static boolean isIntentionalHumanRestActive(LocalPlayer player) {
        if (player == null || recoveringWalk) return false;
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
                 "TOOL LOW — NEED XP", "SURFACING FOR AIR",
                 "DUMPING ITEMS", "WALK TO CHEST", "OPENING CHEST", "RESTOCKING",
                 "PLUGGING LAVA", "SCANNING AREA", "APPROACHING CHUNKS" -> true;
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
            consecutiveNoDigWalks = 0;
            consecutiveWalkFailures = 0;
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
            makingLongWalkProgress = (localTick - trackedWalkProgressTick) < 100L
                    && walkSessionTicks < MAX_LONG_WALK_SUPPRESS_TICKS
                    && goalDistSq > 4.0 * 4.0;
        } else {
            trackedWalkGoal = null;
            trackedBestWalkDistSq = Double.MAX_VALUE;
            trackedWalkProgressTick = localTick;
            trackedWalkSessionStartTick = -1L;
        }

        long minCooldown = consecutiveAutoResets >= 2 ? 260L : (recoveringWalk ? 160L : 100L);
        if (localTick - lastAutoResetTick < minCooldown) {
            return false;
        }

        long stationaryStuckTicks = localTick - stuckAnchorTick;
        long noProgressTicks = localTick - lastProgressTick;
        if (!recoveringWalk && QuarryPlannerMath.shouldTriggerWalkLoopRecovery(
                consecutiveWalkFailures, consecutiveNoDigWalks, noProgressTicks)) {
            autoRecoverDigger(mc, "repeated walk loop in " + statusText);
            return true;
        }
        if (stationaryStuckTicks >= stationaryStuckThreshTicks && !makingLongWalkProgress) {
            autoRecoverDigger(mc, "stationary stall in " + statusText);
            return true;
        }
        if (noProgressTicks >= noProgressStuckThreshTicks) {
            autoRecoverDigger(mc, "no-progress loop in " + statusText);
            return true;
        }
        return false;
    }

    private static void autoRecoverDigger(Minecraft mc, String reason) {
        autoRecoverDigger(mc, reason, null, null, null);
    }

    private static void autoRecoverDigger(Minecraft mc, String reason,
                                          BlockPos extraFailedTarget,
                                          BlockPos extraFailedSpot,
                                          QuarryPlannerMath.SectionCoord extraFailedSection) {
        consecutiveAutoResets++;
        progressBlocksSinceAutoReset = 0;
        lastAutoResetTick = localTick;
        lastSoftRestartTick = localTick;
        stuckAnchorPos = mc != null && mc.player != null ? mc.player.position() : null;
        stuckAnchorTick = localTick;
        intentionalRestUntilTick = -100L;
        trackedWalkGoal = null;
        trackedBestWalkDistSq = Double.MAX_VALUE;
        trackedWalkProgressTick = localTick;
        trackedWalkSessionStartTick = -1L;

        BlockPos stuckPosSnapshot = activeTarget != null ? activeTarget.pos() : null;
        BlockPos walkingTargetSnapshot = walkingForTarget != null ? walkingForTarget : extraFailedTarget;
        BlockPos walkingSpotSnapshot = walkingToSpot != null ? walkingToSpot : extraFailedSpot;
        QuarryPlannerMath.SectionCoord walkingSectionSnapshot =
                walkingForMacroSection != null ? walkingForMacroSection : extraFailedSection;
        SleekClient.debugLog("[Sleek] Auto-recovering digger (attempt #{}, {}) — stop, reposition & restart",
                consecutiveAutoResets, reason);

        HumanPlacer.releaseAttackKey(mc);
        releaseDigMovementKeys(mc);
        activeTarget = null;
        peekedNextTarget = null;
        thoughtPathTargets.clear();
        clearPendingLavaPlug();
        walkingForTarget = null;
        walkingToSpot = null;
        walkingForMacroSection = null;
        recoveringWalk = false;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100L;
        justArrivedForTarget = null;
        approachGoalPos = null;
        approachTicks = 0;
        approachMinHoldTicks = 0;
        precisionCenteredCurrentArrival = false;
        consecutiveWalkFailures = 0;
        consecutiveNoDigWalks = 0;
        pendingToolSwapSlot = -1;
        isBreakingActive = false;
        sweepCarryAttack = false;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        postBreakReleaseLag = 0;
        pendingBenchDropBreath = false;
        clearTransientDigSubstates();
        stationaryStuckThreshTicks = HumanRhythmEngine.exGaussianTicksUnpaced(158.0, 14.0, 16.0, 138, 198);
        noProgressStuckThreshTicks = HumanRhythmEngine.exGaussianTicksUnpaced(470.0, 28.0, 32.0, 425, 550);
        activeLavaPlugMaxTicks = HumanRhythmEngine.exGaussianTicksUnpaced(25.5, 2.5, 3.0, 21, 34);
        activeWaterAnchor = null;
        activeActionIsLookOnly = false;
        microHabitsTargetPt = null;
        aimTicks = 0;
        settleTicks = 0;
        miningTicks = 0;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        offTargetGraceTicks = 0;
        blockedAimTicks = 0;
        activeTargetRetryCount = 0;

        skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badStandUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badLavaPlugUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badMacroSectionUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        if (consecutiveAutoResets >= 3) {
            badStandUntilTick.clear();
            badMacroSectionUntilTick.clear();
        }
        long deferTicks = consecutiveAutoResets >= 2 ? (consecutiveAutoResets >= 3 ? 420L : 240L) : 140L;
        if (stuckPosSnapshot != null) skippedUntilTick.put(stuckPosSnapshot, localTick + deferTicks);
        if (walkingTargetSnapshot != null && !walkingTargetSnapshot.equals(stuckPosSnapshot)) {
            skippedUntilTick.put(walkingTargetSnapshot, localTick + deferTicks);
        }
        if (walkingSpotSnapshot != null) {
            badStandUntilTick.put(walkingSpotSnapshot, localTick + deferTicks);
        }
        if (walkingSectionSnapshot != null && consecutiveAutoResets <= 2) {
            badMacroSectionUntilTick.put(walkingSectionSnapshot, localTick + deferTicks);
        }
        // Temporarily relax strict top-layer lock on recovery (mirrors HumanPlacer's relaxOrderingGuardsUntilTick)
        layerLockBypassUntilTick = localTick + (consecutiveAutoResets >= 2 ? 260L : 140L);

        HumanLookController.resetAll();
        HumanHotbarController.reset();
        HumanNavigator.softReset(mc);
        ScaffoldController.reset(mc);
        WaterClutchController.clearBlacklists();
        EnderPearlEscapeController.clearBlacklists();
        XpBottleRepairController.reset(mc);
        statusText = "RECOVERING...";
        cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.0, 1.0, 1.2, 2, 8);

        BlockPos avoidPos = stuckPosSnapshot != null
                ? stuckPosSnapshot
                : (walkingTargetSnapshot != null ? walkingTargetSnapshot : walkingSpotSnapshot);

        if (mc != null && mc.player != null && mc.level != null) {
            LocalPlayer p = mc.player;
            ClientLevel lvl = mc.level;
            BlockPos feet = HumanNavigator.getPlayerFeetPos(p);
            if (consecutiveAutoResets == 1) {
                if (tryMicroRepositionOutOfStall(p, lvl, avoidPos)) {
                    cooldownTicks = 0;
                }
            } else if (consecutiveAutoResets == 2) {
                BlockPos clearing = findOpenClearingSpot(lvl, feet, 8, avoidPos);
                if (clearing != null && !clearing.equals(feet) && HumanNavigator.navigateTo(lvl, p, clearing)) {
                    walkingToSpot = clearing;
                    walkingForTarget = null;
                    walkingForMacroSection = null;
                    recoveringWalk = true;
                    trackedWalkGoal = clearing;
                    trackedBestWalkDistSq = p.position().distanceToSqr(clearing.getX() + 0.5, clearing.getY(), clearing.getZ() + 0.5);
                    trackedWalkProgressTick = localTick;
                    trackedWalkSessionStartTick = localTick;
                    statusText = "RECOVERING...";
                    cooldownTicks = 0;
                } else if (tryMicroRepositionOutOfStall(p, lvl, avoidPos)) {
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
                    escaped = EnderPearlEscapeController.tryPlanEscape(mc, p, lvl, reach, reachComplete, getActiveRegionAnchor());
                }
                if (escaped) {
                    cooldownTicks = 0;
                } else {
                    BlockPos clearing = findOpenClearingSpot(lvl, feet, 12, avoidPos);
                    if (clearing != null && !clearing.equals(feet) && HumanNavigator.navigateTo(lvl, p, clearing)) {
                        walkingToSpot = clearing;
                        walkingForTarget = null;
                        walkingForMacroSection = null;
                        recoveringWalk = true;
                        trackedWalkGoal = clearing;
                        trackedBestWalkDistSq = p.position().distanceToSqr(clearing.getX() + 0.5, clearing.getY(), clearing.getZ() + 0.5);
                        trackedWalkProgressTick = localTick;
                        trackedWalkSessionStartTick = localTick;
                        statusText = "RECOVERING...";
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

    private static void softRestartDigger(Minecraft mc, String reason) {
        lastSoftRestartTick = localTick;
        SleekClient.debugLog("[Sleek] Soft-restarting digger pathfinding & planner ({}) — recalculating...", reason);
        HumanPlacer.releaseAttackKey(mc);
        releaseDigMovementKeys(mc);
        activeTarget = null;
        peekedNextTarget = null;
        thoughtPathTargets.clear();
        clearPendingLavaPlug();
        walkingForTarget = null;
        walkingToSpot = null;
        walkingForMacroSection = null;
        recoveringWalk = false;
        justArrivedForTarget = null;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100L;
        approachGoalPos = null;
        approachTicks = 0;
        approachMinHoldTicks = 0;
        precisionCenteredCurrentArrival = false;
        consecutiveWalkFailures = 0;
        consecutiveNoDigWalks = 0;
        pendingToolSwapSlot = -1;
        isBreakingActive = false;
        sweepCarryAttack = false;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        postBreakReleaseLag = 0;
        pendingBenchDropBreath = false;
        clearTransientDigSubstates();
        activeWaterAnchor = null;
        activeMacroSx = Integer.MIN_VALUE;
        activeMacroSy = Integer.MIN_VALUE;
        activeMacroSz = Integer.MIN_VALUE;
        aimTicks = 0;
        settleTicks = 0;
        miningTicks = 0;
        strayCrosshairPos = null;
        strayCrosshairTicks = 0;
        offTargetGraceTicks = 0;
        blockedAimTicks = 0;
        activeTargetRetryCount = 0;
        skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badStandUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badLavaPlugUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badMacroSectionUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        HumanLookController.resetAll();
        HumanHotbarController.reset();
        HumanNavigator.softReset(mc);
        ScaffoldController.clearAllStallBlacklists();
        WaterClutchController.clearBlacklists();
        EnderPearlEscapeController.clearBlacklists();
        if (mc != null && mc.level != null) {
            stepSectionStatsIfNeeded(mc.level);
        }
        statusText = "RECALCULATING...";
        cooldownTicks = HumanRhythmEngine.exGaussianTicks(5.8, 1.3, 1.8, 3, 11);
    }

    private static boolean tryMicroRepositionOutOfStall(LocalPlayer player, ClientLevel level, BlockPos avoidPos) {
        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        record MicroSpot(BlockPos pos, double score) {}
        List<MicroSpot> candidates = new ArrayList<>();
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
                    candidates.add(new MicroSpot(cand.immutable(), score));
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(MicroSpot::score));
        int attempts = Math.min(3, candidates.size());
        for (int i = 0; i < attempts; i++) {
            BlockPos best = candidates.get(i).pos();
            if (HumanNavigator.navigateToPrecise(level, player, best)) {
                walkingForTarget = null;
                walkingToSpot = best;
                walkingForMacroSection = null;
                recoveringWalk = true;
                trackedWalkGoal = best;
                trackedBestWalkDistSq = player.position().distanceToSqr(best.getX() + 0.5, best.getY(), best.getZ() + 0.5);
                trackedWalkProgressTick = localTick;
                trackedWalkSessionStartTick = localTick;
                statusText = "RECOVERING...";
                return true;
            }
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
        if (level == null) return false;
        QuarryPlannerMath.QuarryBounds qb = getActiveDigBoundsObj(level);
        if (qb == null) return false;
        stepSectionStatsIfNeeded(level);
        if (cachedRemainingDigBlocks > 0 || cachedUnloadedSectionsCount > 0 || !dirtySectionsSet.isEmpty()) {
            return true;
        }
        return false;
    }

    private static void recomputeDigStats(ClientLevel level, boolean resetTotal) {
        if (level == null) {
            cachedRemainingDigBlocks = 0;
            if (resetTotal) cachedTotalDigBlocks = 0;
            return;
        }
        if (resetTotal) {
            invalidateSectionCache();
            stepSectionStatsIfNeeded(level);
            // Warm up more sections on explicit reset within a tight 4ms cap
            long warmDeadline = System.nanoTime() + 4_000_000L;
            QuarryPlannerMath.QuarryBounds qb = getActiveDigBoundsObj(level);
            if (qb != null) {
                while (!dirtySectionsQueue.isEmpty() && System.nanoTime() < warmDeadline) {
                    QuarryPlannerMath.SectionCoord sc = dirtySectionsQueue.pollFirst();
                    if (sc == null) break;
                    dirtySectionsSet.remove(sc);
                    SectionStat prev = sectionStats.getOrDefault(sc, new SectionStat(0, Integer.MIN_VALUE, true));
                    SectionStat next = scanSingleSection(level, qb, sc);
                    sectionStats.put(sc, next);
                    cachedRemainingDigBlocks += (next.remainingBlocks() - prev.remainingBlocks());
                    if (prev.unloaded() != next.unloaded()) {
                        cachedUnloadedSectionsCount += next.unloaded() ? 1 : -1;
                    }
                }
                if (cachedRemainingDigBlocks < 0) cachedRemainingDigBlocks = 0;
                if (cachedUnloadedSectionsCount < 0) cachedUnloadedSectionsCount = 0;
                cachedTotalDigBlocks = Math.max(cachedRemainingDigBlocks, 0);
            }
        } else {
            stepSectionStatsIfNeeded(level);
        }
        statsComputedAtTick = localTick;
    }

    /**
     * Thread-safe hook invoked by ProtocolTrace on the Netty IO thread when the server sends a
     * non-air block update packet (potential break-cancellation / anti-bot rollback).
     */
    public static void notifyServerBlockUpdate(BlockPos pos, boolean solidOrNonAir) {
        if (!running || !solidOrNonAir || pos == null) return;
        if (pendingRestoreQueueCount.get() >= MAX_PENDING_RESTORES) return;
        pendingRestoreQueueCount.incrementAndGet();
        pendingServerBlockRestores.offer(pos.immutable());
    }

    private static boolean drainServerBlockRejections(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (!recentlyCompletedDigs.isEmpty() && (localTick & 7L) == 0L) {
            recentlyCompletedDigs.entrySet().removeIf(e -> localTick - e.getValue() > 35L);
        }
        if (serverRejectStreak > 0 && localTick - lastServerRejectTick > 300L) {
            serverRejectStreak = Math.max(0, serverRejectStreak - 1);
            lastServerRejectTick = localTick;
        }
        BlockPos rejected = null;
        BlockPos queued;
        while ((queued = pendingServerBlockRestores.poll()) != null) {
            pendingRestoreQueueCount.decrementAndGet();
            Long completedAt = recentlyCompletedDigs.remove(queued);
            boolean activeRejected = activeTarget != null && isBreakingActive
                    && miningTicks >= 6 && queued.equals(activeTarget.pos());
            if ((completedAt != null && localTick - completedAt <= 35L) || activeRejected) {
                rejected = queued;
            }
        }
        if (rejected != null) {
            applyServerRejectBackoff(mc, player, level, rejected);
            return true;
        }
        return false;
    }

    private static void applyServerRejectBackoff(Minecraft mc, LocalPlayer player, ClientLevel level, BlockPos rejectedPos) {
        serverRejectStreak = Math.min(8, serverRejectStreak + 1);
        lastServerRejectTick = localTick;
        HumanPlacer.releaseAttackKey(mc);
        releaseDigMovementKeys(mc);
        HumanRhythmEngine.recordMicroError();
        HumanLookController.clearForDigRelease();
        HumanLookController.resetCumulativeSameDirYaw();
        long skipBase = Math.min(600L, 160L * serverRejectStreak);
        if (rejectedPos != null) {
            skippedUntilTick.put(rejectedPos.immutable(), localTick + jitterBackoffTicks(skipBase));
        }
        activeTarget = null;
        activeTargetRetryCount = 0;
        isBreakingActive = false;
        sweepCarryAttack = false;
        postBreakReleaseLag = 0;
        pendingSweepReactTicks = 0;
        pendingSweepReactTarget = null;
        lmbHoldStartTick = -1L;
        lmbBlocksInHold = 0;
        consecutiveBurst = 0;
        cooldownTicks = Math.max(cooldownTicks, DigPlannerMath.computeServerRejectBackoffTicks(
                serverRejectStreak, HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble()));
        if (serverRejectStreak >= 2 && rejectedPos != null && player != null && level != null
                && !player.isInWater() && player.onGround()) {
            Vec3 glancePt = pickNaturalGlancePoint(mc, player, level, rejectedPos);
            if (glancePt != null) {
                HumanLookController.aimAt(glancePt);
            }
        }
        tunnelLaneActive = false;
        statusText = "BACKOFF (REJECTED)";
    }

    private static double computeRingScoreOffset(int x, int z, int[] b,
                                                 double anchorX, double anchorZ,
                                                 boolean use3x3, double distFromLast) {
        return DigPlannerMath.computeCircularLayerScoreOffset(
                x, z, b[0], b[3], b[2], b[5],
                anchorX, anchorZ, true, ringSpiralDir, use3x3, distFromLast);
    }

    private static boolean hasActiveTunnelLaneWorkAhead(ClientLevel level, LocalPlayer player, int[] b, boolean is3x3) {
        if (!tunnelLaneActive || level == null || player == null || b == null) return false;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        int feetY = feet.getY();
        int minY = is3x3 ? tunnelLaneCenterY : Math.max(b[1], feetY);
        int maxY = is3x3 ? tunnelLaneCenterY : Math.min(b[4], feetY + 2);
        for (int fwd = 1; fwd <= 5; fwd++) {
            int x = tunnelLaneAlongX ? feet.getX() + tunnelLaneDir * fwd : tunnelLaneCross;
            int z = tunnelLaneAlongX ? tunnelLaneCross : feet.getZ() + tunnelLaneDir * fwd;
            if (x < b[0] || x > b[3] || z < b[2] || z > b[5]) break;
            for (int y = minY; y <= maxY; y++) {
                if (y < b[1] || y > b[4]) continue;
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.isLoaded(pos) || isSkipped(pos)) continue;
                BlockState st = level.getBlockState(pos);
                if (needsExcavation(level, pos, st) && !touchesLava(level, pos)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void clearPendingCaveFloorPatch() {
        pendingCavePatchPos = null;
        pendingCavePatchSupportPos = null;
        pendingCavePatchSupportFace = null;
        pendingCavePatchHitPt = null;
        pendingCavePatchItem = null;
        cavePatchAimTicks = 0;
        cavePatchSettleTicks = 0;
        cavePatchRequiredSettleTicks = 1;
    }

    /**
     * Bridges a single dry cave floor hole directly in front of the player while carving a horizontal
     * ring lane so the miner keeps walking straight across minor cave cracks on the active layer.
     * Never fills below the active layer or bridges out into an already-cleared empty area.
     */
    private static boolean tryPatchCaveFloorGap(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        if (!cfg.useTempSolidBlocks || pendingLavaPlugPos != null) {
            clearPendingCaveFloorPatch();
            return false;
        }
        int[] b = getDigBounds();
        if (b == null || activeBenchFloorY == Integer.MIN_VALUE
                || player.isInWater() || player.isInLava() || !player.onGround()
                || HumanNavigator.isStandingOnSlipperyFloor(level, player)) {
            clearPendingCaveFloorPatch();
            return false;
        }
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        if (feet.getY() < activeBenchFloorY || HumanNavigator.isAdjacentToLava(level, feet)) {
            clearPendingCaveFloorPatch();
            return false;
        }

        // Complete an in-flight cave floor patch if still valid
        if (pendingCavePatchPos != null && pendingCavePatchSupportPos != null
                && pendingCavePatchSupportFace != null && pendingCavePatchHitPt != null && pendingCavePatchItem != null) {
            BlockState holeSt = level.isLoaded(pendingCavePatchPos) ? level.getBlockState(pendingCavePatchPos) : null;
            if (holeSt == null || !holeSt.canBeReplaced()
                    || !level.getFluidState(pendingCavePatchPos).isEmpty()
                    || !level.getBlockState(pendingCavePatchSupportPos).isSolid()) {
                markSectionsDirtyAround(pendingCavePatchPos, 1);
                clearPendingCaveFloorPatch();
                return false;
            }
            if (++cavePatchAimTicks > activeCavePatchMaxTicks) {
                badCavePatchUntilTick.put(pendingCavePatchPos, localTick + jitterBackoffTicks(180L));
                clearPendingCaveFloorPatch();
                return false;
            }
            Inventory inv = player.getInventory();
            int patchSlot = SurvivalSupplyManager.findHotbarItem(inv, pendingCavePatchItem);
            if (patchSlot < 0) {
                clearPendingCaveFloorPatch();
                return false;
            }
            if (inv.getSelectedSlot() != patchSlot) {
                HumanPlacer.releaseAttackKey(mc);
                HumanHotbarController.stepTowardSlot(player, patchSlot, false);
                statusText = "BRIDGING CAVE";
                return true;
            }

            HumanPlacer.releaseAttackKey(mc);
            releaseDigMovementKeys(mc);
            double patchRadius = RedstonePlacementRules.estimateAimTargetRadius(
                    level, pendingCavePatchSupportPos, pendingCavePatchSupportFace);
            if (!HumanLookController.isActive()
                    || HumanLookController.getTargetPoint() == null
                    || HumanLookController.getTargetPoint().distanceToSqr(pendingCavePatchHitPt) > 0.12 * 0.12) {
                HumanLookController.aimAtDigSweep(pendingCavePatchHitPt, patchRadius, false,
                        cfg.buildSpeed, DigPlannerMath.BreakPace.FAST);
            }
            statusText = "BRIDGING CAVE";

            if (!StationaryGate.isPlacementReady(player, false, true)) {
                HumanNavigator.applyIceBrakeIfSliding(mc, player, false, true);
                return true;
            }
            HumanNavigator.releaseIceBrakeKeys(mc);
            double eyeDist = player.getEyePosition().distanceTo(pendingCavePatchHitPt);
            float tolDeg = DigPlannerMath.computeDynamicAimReadyTolDeg(eyeDist, patchRadius, false);
            if (mc.hitResult instanceof BlockHitResult bhr
                    && bhr.getType() == HitResult.Type.BLOCK
                    && bhr.getBlockPos().equals(pendingCavePatchSupportPos)
                    && bhr.getDirection() == pendingCavePatchSupportFace
                    && ReachCheck.isLiveHitWithinReach(player, level, bhr, false)
                    && HumanLookController.isDigCrosshairReady(tolDeg)) {
                if (++cavePatchSettleTicks >= cavePatchRequiredSettleTicks) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, true, ClickArbiter.Source.AUTO_DIG);
                    if (res != InteractionResult.PASS) {
                        HumanLookController.applyClickMicroRecoil(player);
                        lastInteractionClickTick = localTick;
                        lastProgressTick = localTick;
                        consecutiveWalkFailures = 0;
                        consecutiveNoDigWalks = 0;
                        markSectionsDirtyAround(pendingCavePatchPos, 1);
                        clearPendingCaveFloorPatch();
                        cooldownTicks = HumanRhythmEngine.exGaussianTicks(2.4, 0.6, 0.8, 1, 5);
                    }
                }
            }
            return true;
        }

        if (!tunnelLaneActive) {
            return false;
        }
        Direction laneDir = tunnelLaneAlongX
                ? (tunnelLaneDir > 0 ? Direction.EAST : Direction.WEST)
                : (tunnelLaneDir > 0 ? Direction.SOUTH : Direction.NORTH);
        BlockPos aheadFeet = feet.relative(laneDir);
        BlockPos holePos = aheadFeet.below();
        if (holePos.getX() < b[0] || holePos.getX() > b[3] || holePos.getZ() < b[2] || holePos.getZ() > b[5]) {
            return false;
        }
        if (holePos.getY() < Math.max(b[1], activeBenchFloorY - 1) || holePos.getY() > b[4]) {
            return false;
        }
        Long badUntil = badCavePatchUntilTick.get(holePos);
        if (badUntil != null && localTick < badUntil) {
            return false;
        }
        if (!level.isLoaded(aheadFeet) || !level.isLoaded(aheadFeet.above()) || !level.isLoaded(holePos)) {
            return false;
        }
        // Only bridge dry cave floor holes directly ahead where walking headroom is open
        if (!HumanNavigator.isPassableBlock(level, aheadFeet)
                || !HumanNavigator.isPassableBlock(level, aheadFeet.above())
                || HumanNavigator.isUnsafeFluid(level, aheadFeet)
                || HumanNavigator.isWaterFluid(level, aheadFeet)
                || HumanNavigator.isAdjacentToLava(level, aheadFeet)) {
            return false;
        }
        BlockState holeState = level.getBlockState(holePos);
        if (!holeState.canBeReplaced() || !level.getFluidState(holePos).isEmpty()) {
            return false;
        }

        // Confirm there is actual solid work on this layer across the gap before placing a bridge block
        boolean hasWorkAcross = false;
        int minWorkY = Math.max(b[1], feet.getY());
        int maxWorkY = Math.min(b[4], feet.getY() + 2);
        for (int step = 1; step <= 5 && !hasWorkAcross; step++) {
            BlockPos col = aheadFeet.relative(laneDir, step);
            if (col.getX() < b[0] || col.getX() > b[3] || col.getZ() < b[2] || col.getZ() > b[5]) break;
            for (int y = minWorkY; y <= maxWorkY; y++) {
                BlockPos check = new BlockPos(col.getX(), y, col.getZ());
                if (!level.isLoaded(check) || isSkipped(check)) continue;
                if (needsExcavation(level, check, level.getBlockState(check)) && !touchesLava(level, check)) {
                    hasWorkAcross = true;
                    break;
                }
            }
        }
        if (!hasWorkAcross) {
            return false;
        }

        Item patchItem = SurvivalSupplyManager.findUsablePlugSolidItem(player, true);
        if (patchItem == null) {
            return false;
        }
        int hotbarSlot = SurvivalSupplyManager.findHotbarItem(player.getInventory(), patchItem);
        if (hotbarSlot < 0) {
            return false;
        }

        // Check all horizontal neighbors bordering the cave floor hole (side walls, far edge, and feet.below())
        // so we pick a genuinely visible face without needing to hang over the ledge.
        Vec3 eye = player.getEyePosition();
        double placeReach = ReachCheck.getPlaceReach(4.2);
        BlockPos bestSupport = null;
        Direction bestPlaceFace = null;
        Vec3 bestHitPt = null;
        for (Direction offsetDir : Direction.Plane.HORIZONTAL) {
            BlockPos support = holePos.relative(offsetDir);
            if (!level.isLoaded(support)) continue;
            BlockState supState = level.getBlockState(support);
            if (supState.isAir() || supState.canBeReplaced()
                    || supState.getCollisionShape(level, support).isEmpty()
                    || RedstonePlacementRules.isInteractiveBlock(supState)) {
                continue;
            }
            Direction placeFace = offsetDir.getOpposite();
            double ox = (placeFace == Direction.EAST) ? 0.99 : (placeFace == Direction.WEST) ? 0.01 : 0.50;
            double oy = 0.55;
            double oz = (placeFace == Direction.SOUTH) ? 0.99 : (placeFace == Direction.NORTH) ? 0.01 : 0.50;
            Vec3 hitPt = new Vec3(support.getX() + ox, support.getY() + oy, support.getZ() + oz);
            if (!ReachCheck.isPointWithinFaceReach(eye, hitPt, support, supState, level, placeFace, placeReach)) {
                continue;
            }
            Vec3 end = hitPt.add(hitPt.subtract(eye).normalize().scale(0.18));
            BlockHitResult clip = level.clip(new ClipContext(
                    eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() == HitResult.Type.BLOCK
                    && clip.getBlockPos().equals(support)
                    && clip.getDirection() == placeFace) {
                bestSupport = support;
                bestPlaceFace = placeFace;
                bestHitPt = clip.getLocation();
                break;
            }
        }
        if (bestSupport == null || bestPlaceFace == null || bestHitPt == null) {
            return false;
        }

        HumanPlacer.releaseAttackKey(mc);
        releaseDigMovementKeys(mc);
        pendingCavePatchPos = holePos.immutable();
        pendingCavePatchSupportPos = bestSupport.immutable();
        pendingCavePatchSupportFace = bestPlaceFace;
        pendingCavePatchHitPt = bestHitPt;
        pendingCavePatchItem = patchItem;
        cavePatchAimTicks = 0;
        cavePatchSettleTicks = 0;
        cavePatchRequiredSettleTicks = HumanRhythmEngine.exGaussianTicksUnpaced(1.3, 0.4, 0.5, 1, 3);
        activeCavePatchMaxTicks = HumanRhythmEngine.exGaussianTicksUnpaced(24.0, 2.5, 3.0, 20, 32);
        double patchRadius = RedstonePlacementRules.estimateAimTargetRadius(level, bestSupport, bestPlaceFace);
        HumanLookController.aimAtDigSweep(bestHitPt, patchRadius, false, cfg.buildSpeed, DigPlannerMath.BreakPace.FAST);
        statusText = "BRIDGING CAVE";
        return true;
    }

    private static boolean isOnActiveTunnelLane(LocalPlayer player, BlockPos pos, boolean is3x3) {
        if (!tunnelLaneActive || player == null || pos == null) return false;
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        int relY = pos.getY() - feet.getY();
        if (is3x3) {
            if (relY != 1 || pos.getY() != tunnelLaneCenterY) return false;
        } else {
            if (relY < 0 || relY > 2) return false;
        }
        int cross = tunnelLaneAlongX ? pos.getZ() : pos.getX();
        int fwd = tunnelLaneDir * ((tunnelLaneAlongX ? pos.getX() - feet.getX() : pos.getZ() - feet.getZ()));
        return cross == tunnelLaneCross && fwd >= 1 && fwd <= 5;
    }
}
