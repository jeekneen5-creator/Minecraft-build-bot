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
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;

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
 * <p>Follows real recorded human excavation behavior:
 * <ul>
 *   <li>Unbroken shrinking-box inward perimeter spiral going around and around toward the center</li>
 *   <li>Continuous {@code W + LMB} straight-lane mining with dead-still mouse stretches (~55% zero-delta ticks)</li>
 *   <li>Variable 5-13 tick bell-curve 90 deg corner turns with natural overshoot/settle while holding W+LMB
 *       (plus brief corner-hugging A/D strafe just like real recorded turns)</li>
 *   <li>Diagonal floor walk to a varied corner + steep straight-down corner drop-down + mid-fall pitch lift</li>
 *   <li>Cave, hole, lava, water, and falling gravel/sand handling</li>
 *   <li>Unbreakable / server-rejected block recovery: detects failed or snapped-back breaks, immediately moves on
 *       to the next blocks, and returns later to retry before permanently skipping truly unbreakable blocks</li>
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
        BRIDGE_HOLE,
        EXTINGUISH_FIRE,
        PILLAR_UP,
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
        WATER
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
    private static boolean activeLayerSpiralBuilt = false;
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
    private static int cornerWalkDropTopY = Integer.MIN_VALUE;
    private static int cornerWalkTicks = 0;
    private static int cornerWalkStuckTicks = 0;
    private static Vec3 cornerWalkLastPos = null;
    private static double cornerWalkCurve = 0.0;
    private static double cornerWalkSneakDist = 0.72;
    private static double cornerWalkLookDownDist = 2.0;
    private static double cornerWalkTargetOffX = 0.0;
    private static double cornerWalkTargetOffZ = 0.0;
    private static float cornerWalkBasePitch = 21.0f;
    private static float cornerWalkDropPitch = 76.0f;
    private static double cornerWalkLaneBrakeDist = 0.56;
    private static double cornerWalkSprintMinDist = 4.8;
    private static int cornerWalkStillTicks = 0;

    // Per-session personality biases (sampled once per start so sessions don't share identical means)
    private static float sessionPitchBias = 0.0f;
    private static float sessionYawBias = 0.0f;
    private static double sessionPaceScale = 1.0;
    private static double sessionSprintPref = 0.85;

    // Variable human-like motion parameters (re-sampled per leg / turn / drop)
    private static long localTick = 0L;
    private static int pauseTicks = 0;
    private static int strafeNudgeTicks = 0;
    private static int strafeNudgeDir = 0; // -1 left (A), +1 right (D)
    private static int laneRecoverStrafeDir = 0; // hysteresis-latched recovery strafe
    private static int cornerWResumeTicks = 0;   // brief post-corner W settle on open inner rings
    private static int blocksBrokenInRun = 0;
    private static int nextPauseAtBlocks = 60;
    private static int nextLongBreakAtBlocks = 340;
    private static int nextMacroBreakAtBlocks = 1500;
    private static int dumpFreeSlotThreshold = 2;
    private static int pauseMoveReleaseTicks = 0;
    private static int nextDriftChangeTick = 0;
    private static float legBasePitch = 32.0f;
    private static float currentTargetPitch = 32.0f;
    private static double laneCrossBias = 0.0;
    private static double legCornerLead = 0.70;
    private static double legSteerGain = 10.5;
    private static double legStrafeOnErr = 0.40;
    private static double legStrafeOffErr = 0.14;
    private static double legPauseWErr = 0.55;
    private static double legSprintMinDist = 5.0;
    private static int legSprintCaveTrigger = 12;
    private static float yawDriftDeg = 0.0f;
    private static float pitchDriftDeg = 0.0f;
    private static int tickStillCooldown = 0;
    private static int microGlideTicks = 0;
    private static int microGlideAxisMode = 0; // 0=both, 1=yaw-only, 2=pitch-only
    private static int laneGlanceTicks = 0;
    private static int laneGlanceCooldown = 0;
    private static float laneGlanceYawOff = 0.0f;
    private static float laneGlancePitchOff = 0.0f;
    private static int legStuckTicks = 0;
    private static double lastLegAlong = -999.0;
    private static int lastLegBrokenCount = 0;
    private static boolean legStuckNavAttempted = false;
    private static int potholeHopCooldown = 0;
    private static int potholeJumpHoldTicks = 0;
    private static int potholeHopFailCount = 0;
    private static BlockPos potholeLastHopPos = null;
    private static int sprintJumpHoldTicks = 0;
    private static int sprintJumpCooldownTicks = 0;
    private static BlockPos dipAimBlockPos = null;
    private static Vec3 dipAimPoint = null;
    private static BlockPos laneOverrideAimPos = null;
    private static Vec3 laneOverrideAimPoint = null;
    private static boolean holdingLmb = false;
    private static int lmbReengageCooldown = 0;
    private static int lmbAirGraceTicks = 0;
    private static int toolSwapWaitTicks = 0;
    private static int pendingToolSlot = -1;
    private static int wrongToolHoldTicks = 0;
    private static int wrongToolSwapThreshold = 3;
    private static int sneakHoldTicks = 0;
    private static int minSneakHoldTicks = 0;
    private static boolean wasPausedLastTick = false;

    // Variable bell-curve corner turn state
    private static float turnStartYaw = 0f;
    private static float turnStartPitch = 0f;
    private static float turnGoalYaw = 0f;
    private static float turnGoalPitch = 0f;
    private static float turnDeltaYaw = 0f;
    private static float turnDeltaPitch = 0f;
    private static float turnOvershootDeg = 0f;
    private static float turnArcPitchDeg = 0f; // single smooth wrist-arc pitch bow per turn (no per-tick jitter!)
    private static float turnWobbleAmpDeg = 0f;
    private static double turnWobblePhase = 0.0;
    private static int turnDurationTicks = 7;
    private static int turnSettleTicks = 0;
    private static int turnElapsedTicks = 0;
    private static int turnMidPauseAtTick = -1;
    private static int turnMidPauseTicks = 0;
    private static double turnSkewExp = 0.88;
    private static State turnNextState = State.STRAIGHT_LANE;
    private static boolean turnHoldLmb = true;
    private static boolean turnHoldW = true;
    private static int turnCornerStrafeDir = 0; // -1 A (on CW turn), +1 D (on CCW turn)
    private static int turnCornerStrafeDelay = 0;
    private static int turnCornerStrafeTicks = 0;
    private static boolean turnIsSpiralCorner = false;
    private static double turnBrakeThreshold = 0.06;
    private static double turnCoastNoise = 1.0;
    private static boolean turnBrakedOpenCorner = false;
    private static boolean turnHoldShift = false;

    // Drop-down state
    private static int dropTargetFloorY = Integer.MIN_VALUE;
    private static int dropTargetTopY = Integer.MIN_VALUE;
    private static int dropTicks = 0;
    private static float dropLookPitch = 85.5f;
    private static float dropLookYaw = 0.0f;
    private static int dropStartDelayTicks = 0;
    private static boolean dropLiftStarted = false;
    private static int dropCornerX = 0;
    private static int dropCornerZ = 0;
    private static boolean dropLiftMidAir = true;
    private static double dropLiftHeight = 0.55;

    // Hazard patching state (lava / water)
    private static PatchKind activePatchKind = null;
    private static BlockPos patchHazardPos = null;
    private static BlockPos patchAnchorPos = null;
    private static Direction patchAnchorFace = null;
    private static Item patchItem = null;
    private static int patchTicks = 0;
    private static int patchReactTicks = 0;
    private static int patchSlotSettleTicks = 0;
    private static int patchCooldownTicks = 0;
    private static int waterSurfaceTicks = 0;
    private static boolean underwaterSurfacing = false;
    private static int surfaceAirThreshold = 128;
    private static int airPocketThreshold = 80;
    private static int airPocketSlotSettleTicks = 0;
    private static float airPocketAimYaw = 0.0f;
    private static float airPocketAimPitch = -86.0f;
    private static boolean airPocketAimInit = false;
    private static int caveAirTicks = 0;

    // Active water-bucket fire / lava self-extinguish state
    private static BlockPos extinguishWaterPos = null;
    private static boolean extinguishWaterPlaced = false;
    private static int extinguishTicks = 0;
    private static int extinguishScoopDelay = 0;
    private static int extinguishClickCooldown = 0;
    private static int extinguishSlotSettleTicks = 0;
    private static int extinguishSneakTicks = 0;
    private static int extinguishPrevSlot = -1;
    private static int extinguishLavaEscapeTicks = 0;
    private static float extinguishAimPitch = 83.5f;
    private static float extinguishAimYaw = 0.0f;
    private static int extinguishReactTicks = 0;
    private static double extinguishScoopOffX = 0.0;
    private static double extinguishScoopOffY = 0.30;
    private static double extinguishScoopOffZ = 0.0;

    // Cave / pit recovery pillar-up state (jump + look straight down + place solid block underfoot)
    private static int pillarTargetY = Integer.MIN_VALUE;
    private static Item pillarItem = null;
    private static int pillarTicks = 0;
    private static int pillarPlacedCount = 0;
    private static int pillarClickCooldown = 0;
    private static int pillarStuckTicks = 0;
    private static double pillarLastY = 0.0;
    private static int pillarPrevSlot = -1;
    private static float pillarAimPitch = 86.5f;
    private static float pillarAimYaw = 0.0f;
    private static float pillarCeilingPitch = -85.5f;
    private static float pillarCeilingYaw = 0.0f;
    private static double pillarCenterTol = 0.27;
    private static int pillarCenterSettleTicks = 0;
    private static boolean pillarWasAirborne = false;
    private static int pillarJumpPauseTicks = 0;
    private static int pillarBlocksUntilBreath = 4;
    private static double pillarPlaceYOffset = 2.04;
    private static boolean pillarSkipThisJump = false;
    private static int pillarSlotSettleTicks = 0;

    // Health, damage, suffocation, chunk-wait & bag tool swap guards
    private static float lastKnownHealth = -1.0f;
    private static long lastIgnoredFallTick = -1000L;
    private static int damageReactDelayTicks = -1;
    private static float pendingDamageInitialHealth = -1.0f;
    private static int lowHpPauseDelayTicks = -1;
    private static int suffocateReactTicks = -1;
    private static int suffocateSlotSettleTicks = 0;
    private static float suffocateAimYaw = 0.0f;
    private static float suffocateAimPitch = -6.0f;
    private static BlockPos suffocateTargetPos = null;
    private static int chunkWaitTicks = 0;
    private static long lastBagToolSwapTick = -1000L;
    private static int gravelWaitTicks = 0;

    // Human Shift + Turn-Around + Hold-S backward bridging state
    private static int bridgeDirX = 0;
    private static int bridgeDirZ = 0;
    private static int bridgeFloorY = Integer.MIN_VALUE;
    private static Direction bridgeAnchorFace = null;
    private static Item bridgeItem = null;
    private static int bridgeTicks = 0;
    private static int bridgeStuckTicks = 0;
    private static int bridgeClickCooldown = 0;
    private static int bridgeSPauseTicks = 0;
    private static int bridgeLatStrafeDir = 0; // hysteresis-latched lateral strafe during bridging
    private static double bridgeStrafeOnErr = 0.15;
    private static double bridgeStrafeOffErr = 0.05;
    private static int bridgePlacedCount = 0;
    private static Vec3 bridgeLastPos = null;
    private static float bridgeYawOffset = 0.0f;
    private static float bridgePitchTarget = 80.0f;
    private static int bridgePrevSlot = -1;
    private static int bridgeStartPauseTicks = 0;
    private static int bridgeEdgeReactTicks = -1;
    private static int bridgeMouseRestTicks = 0;
    private static int bridgeWrongHitTicks = 0;
    private static int bridgeSlotSettleTicks = 0;
    private static boolean bridgeRetreatingToSafety = false;
    private static boolean bridgeRetreatSuccess = false;
    private static int bridgeRetreatTicks = 0;
    private static BlockPos bridgeRetreatTarget = null;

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
    private static Vec3 retryAimPoint = null;
    private static int retryTicks = 0;
    private static int retryReactTicks = 0;
    private static int retryVerifyBrokenTicks = 0;
    private static int retryVerifyTargetTicks = 6;
    private static int snapbackCheckAgeTicks = 2;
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
        // Called from Netty IO thread — strictly lock-free & thread-safe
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
        activeLayerSpiralBuilt = false;
        activeTargetPos = null;
        walkingForTarget = null;
        thoughtPathTargets.clear();
        skippedUntilTick.clear();
        clearPatchState();
        clearBridgeState();
        clearExtinguishState();
        clearPillarState();
        clearCornerWalkState();
        clearMiningFailureTracking();

        sessionPitchBias = (float) sampleGaussianClamped(0.0, 1.1, -2.2, 2.2);
        sessionYawBias = (float) sampleGaussianClamped(0.0, 0.45, -1.0, 1.0);
        sessionPaceScale = sampleGaussianClamped(1.0, 0.08, 0.84, 1.20);
        sessionSprintPref = 0.65 + RNG.nextDouble() * 0.35;

        spiralClockwise = RNG.nextBoolean();
        layersCompleted = 0;
        legsCompleted = 0;
        blocksBrokenInRun = 0;
        lastLegBrokenCount = 0;
        legStuckTicks = 0;
        legStuckNavAttempted = false;
        potholeHopCooldown = 0;
        potholeJumpHoldTicks = 0;
        potholeHopFailCount = 0;
        potholeLastHopPos = null;
        sprintJumpHoldTicks = 0;
        sprintJumpCooldownTicks = randomRange(8, 18);
        dipAimBlockPos = null;
        dipAimPoint = null;
        laneOverrideAimPos = null;
        laneOverrideAimPoint = null;
        lmbReengageCooldown = 0;
        lmbAirGraceTicks = 0;
        nextPauseAtBlocks = (int) Math.round(randomRange(45, 110) * sessionPaceScale);
        nextLongBreakAtBlocks = (int) Math.round(randomRange(260, 520) * sessionPaceScale);
        nextMacroBreakAtBlocks = (int) Math.round(randomRange(1100, 2200) * sessionPaceScale);
        dumpFreeSlotThreshold = randomRange(1, 3);
        pauseMoveReleaseTicks = 0;
        pauseTicks = HumanRhythmEngine.exGaussianTicks(2.0, 0.8, 0.9, 1, 5);
        strafeNudgeTicks = 0;
        strafeNudgeDir = 0;
        laneRecoverStrafeDir = 0;
        cornerWResumeTicks = 0;
        tickStillCooldown = randomRange(1, 5);
        microGlideTicks = 0;
        microGlideAxisMode = 0;
        laneGlanceTicks = 0;
        laneGlanceCooldown = randomRange(30, 80);
        laneGlanceYawOff = 0.0f;
        laneGlancePitchOff = 0.0f;
        turnArcPitchDeg = 0f;
        turnMidPauseAtTick = -1;
        turnMidPauseTicks = 0;
        turnCornerStrafeDelay = 0;
        turnCoastNoise = 1.0;
        turnBrakedOpenCorner = false;
        turnHoldShift = false;
        sneakHoldTicks = 0;
        minSneakHoldTicks = 0;
        underwaterSurfacing = false;
        waterSurfaceTicks = 0;
        surfaceAirThreshold = randomRange(108, 152);
        airPocketThreshold = randomRange(68, 96);
        airPocketSlotSettleTicks = 0;
        airPocketAimInit = false;
        lastKnownHealth = mc.player.getHealth();
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1.0f;
        lowHpPauseDelayTicks = -1;
        suffocateReactTicks = -1;
        suffocateSlotSettleTicks = 0;
        suffocateTargetPos = null;
        chunkWaitTicks = 0;
        gravelWaitTicks = 0;
        pendingToolSlot = -1;
        toolSwapWaitTicks = 0;
        wrongToolHoldTicks = 0;
        wrongToolSwapThreshold = HumanRhythmEngine.exGaussianTicks(3.0, 1.0, 1.4, 2, 7);
        snapbackCheckAgeTicks = randomRange(2, 4);
        retryVerifyTargetTicks = randomRange(5, 9);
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
        activeFloorY = Integer.MIN_VALUE;
        activeTopY = Integer.MIN_VALUE;
        activeLayerSpiralBuilt = false;
        activeTargetPos = null;
        walkingForTarget = null;
        thoughtPathTargets.clear();
        clearPatchState();
        clearBridgeState();
        clearExtinguishState();
        clearPillarState();
        clearCornerWalkState();
        clearMiningFailureTracking();
        pendingToolSlot = -1;
        toolSwapWaitTicks = 0;
        pauseTicks = 0;
        strafeNudgeTicks = 0;
        strafeNudgeDir = 0;
        laneRecoverStrafeDir = 0;
        cornerWResumeTicks = 0;
        legStuckTicks = 0;
        lastLegBrokenCount = 0;
        legStuckNavAttempted = false;
        potholeHopCooldown = 0;
        potholeJumpHoldTicks = 0;
        potholeHopFailCount = 0;
        potholeLastHopPos = null;
        sprintJumpHoldTicks = 0;
        sprintJumpCooldownTicks = 0;
        dipAimBlockPos = null;
        dipAimPoint = null;
        laneOverrideAimPos = null;
        laneOverrideAimPoint = null;
        lmbReengageCooldown = 0;
        lmbAirGraceTicks = 0;
        pauseMoveReleaseTicks = 0;
        tickStillCooldown = 0;
        microGlideTicks = 0;
        microGlideAxisMode = 0;
        laneGlanceTicks = 0;
        laneGlanceCooldown = 0;
        laneGlanceYawOff = 0.0f;
        laneGlancePitchOff = 0.0f;
        turnArcPitchDeg = 0f;
        turnMidPauseAtTick = -1;
        turnMidPauseTicks = 0;
        turnCornerStrafeDelay = 0;
        turnCoastNoise = 1.0;
        turnBrakedOpenCorner = false;
        turnHoldShift = false;
        sneakHoldTicks = 0;
        minSneakHoldTicks = 0;
        underwaterSurfacing = false;
        waterSurfaceTicks = 0;
        airPocketSlotSettleTicks = 0;
        airPocketAimInit = false;
        lastKnownHealth = -1.0f;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1.0f;
        lowHpPauseDelayTicks = -1;
        suffocateReactTicks = -1;
        suffocateSlotSettleTicks = 0;
        suffocateTargetPos = null;
        chunkWaitTicks = 0;
        gravelWaitTicks = 0;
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

        // Check for server-rejected / snapped-back / unbreakable blocks every tick
        if (checkMiningFailureAndSnapback(mc, player, level)) {
            return;
        }

        // Periodic stats refresh (throttled so large areas stay lag-free)
        if (statsDirty && (localTick - lastStatsScanTick) >= 12L) {
            recomputeStats(level, false);
            if (cachedRemainingDigBlocks < lastRemainingSnapshot) {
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

        // 1. Active suffocation (falling gravel/sand/concrete powder) or trapped inside powder snow / cobweb!
        if (tryHandleSuffocationOrTrappedBlock(mc, player, level)) {
            return;
        }

        // 2. Active fire / lava self-rescue (water-bucket extinguish + obsidianize + scoop, or swim-out + safe pause)
        if (state == State.EXTINGUISH_FIRE) {
            tickExtinguishFire(mc, player, level, cfg);
            return;
        }
        if (tryHandleFireOrLavaEmergency(mc, player, level, cfg)) {
            return;
        }

        // 3. Health & unexpected environmental damage safety guard (respects minHealthHearts, ignoreMinorFallDamage & pearl hits)
        if (checkHealthAndDamageSafety(mc, player, cfg)) {
            return;
        }

        // 4. Smart flooded-cave / aquifer surfacing & downward bubble-column escape
        if (tryHandleUnderwaterSafety(mc, player, level)) {
            return;
        }

        // Periodic auto-eat & bag-full chest dump (never interrupt while bridging, pillaring, patching, or Shift-turning on a ledge!)
        boolean safeForSupplyInterrupt = state != State.BRIDGE_HOLE
                && state != State.PILLAR_UP
                && state != State.HAZARD_PATCH
                && !(state == State.CORNER_TURN && turnHoldShift);
        if (!player.hasInfiniteMaterials() && safeForSupplyInterrupt && localTick >= nextLogisticsCheckTick) {
            nextLogisticsCheckTick = localTick + randomRange(18, 36);
            if (cfg.autoEat && SurvivalSupplyManager.tryStartAutoEat(mc, true)) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                statusText = "EATING";
                return;
            }
            int freeSlots = SurvivalSupplyManager.getFreeBagSlots(player.getInventory());
            boolean preserveBp = chainToBuild || BlueprintManager.hasPlacement();
            if (cfg.autoDumpDigInventory && freeSlots <= dumpFreeSlotThreshold
                    && SurvivalSupplyManager.getTaggedCount() > 0
                    && SurvivalSupplyManager.hasDumpableDigItems(player, preserveBp)
                    && SurvivalSupplyManager.tryStartDigLogistics(mc, true, true, false, preserveBp)) {
                dumpFreeSlotThreshold = randomRange(1, 3);
                releaseLmb(mc);
                releaseMoveKeys(mc);
                statusText = SurvivalSupplyManager.getStatusText();
                return;
            }
        }

        // Tool durability guard:
        // 1. Proactively auto-mend in offhand with XP bottles as soon as our active tool drops into the red!
        // 2. If critically low (<=8 uses) and XP repair isn't available, swap spare tool -> chest logistics -> pause!
        if (!player.hasInfiniteMaterials()) {
            Inventory inv = player.getInventory();
            ItemStack held = inv.getItem(inv.getSelectedSlot());
            boolean safeToMendHere = (state == State.STRAIGHT_LANE || state == State.PLAN_LAYER)
                    && player.onGround() && !player.isInWater();
            float activeRepairThresh = XpBottleRepairController.getActiveThreshold(cfg.xpRepairThreshold);
            if (cfg.autoXpRepair && safeToMendHere
                    && (XpBottleRepairController.needsRepairNow(held, activeRepairThresh) || state == State.PLAN_LAYER)
                    && XpBottleRepairController.tryStartRepairIfNeeded(mc, player, inv.getSelectedSlot())) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                statusText = XpBottleRepairController.isActive()
                        ? XpBottleRepairController.getStatusText()
                        : SurvivalSupplyManager.getStatusText();
                return;
            }
            if (XpBottleRepairController.isToolCriticallyLow(held)) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                if (XpBottleRepairController.tryStartRepairIfNeeded(mc, player, inv.getSelectedSlot())) {
                    statusText = XpBottleRepairController.isActive()
                            ? XpBottleRepairController.getStatusText()
                            : SurvivalSupplyManager.getStatusText();
                    return;
                }
                if (trySwapHealthySpareTool(mc, player, level, held)) {
                    statusText = "SWAPPING TOOL";
                    return;
                }
                if (SurvivalSupplyManager.getTaggedCount() > 0
                        && SurvivalSupplyManager.tryStartDigLogistics(mc, false, true, false,
                                chainToBuild || BlueprintManager.hasPlacement())) {
                    statusText = SurvivalSupplyManager.getStatusText();
                    return;
                }
                pauseWithNotice(mc, "§e[Sleek] Digger paused — tool durability low!");
                return;
            }
        }

        if (lmbReengageCooldown > 0) {
            lmbReengageCooldown--;
        }

        // Handle short/medium/macro natural human breaths & pauses (with staggered key release and ambient head sway on longer breaks!)
        if (pauseTicks > 0) {
            pauseTicks--;
            if (pauseMoveReleaseTicks > 0) {
                pauseMoveReleaseTicks--;
                if (pauseMoveReleaseTicks == 0) {
                    releaseMoveKeys(mc);
                }
            }
            if (sneakHoldTicks > 0) {
                sneakHoldTicks--;
                mc.options.keyShift.setDown(true);
            } else {
                mc.options.keyShift.setDown(false);
                if (pauseTicks >= 10 && player.onGround() && !player.isInWater()) {
                    HumanLookController.tickIdleOrEating(player, pauseTicks >= 45);
                }
            }
            return;
        }
        if (sneakHoldTicks > 0) {
            sneakHoldTicks--;
        }
        if (minSneakHoldTicks > 0) {
            minSneakHoldTicks--;
        }
        if (sprintJumpCooldownTicks > 0) {
            sprintJumpCooldownTicks--;
        }

        // Finish any pending hotbar scroll swap smoothly with a realistic ex-Gaussian post-switch settle beat
        if (pendingToolSlot >= 0) {
            if (turnHoldShift || sneakHoldTicks > 0 || state == State.BRIDGE_HOLE) {
                mc.options.keyShift.setDown(true);
            }
            if (HumanHotbarController.stepTowardSlot(player, pendingToolSlot, false)) {
                pendingToolSlot = -1;
                toolSwapWaitTicks = HumanRhythmEngine.exGaussianTicks(1.8, 0.6, 0.7, 1, 4);
            } else {
                return;
            }
        }
        if (toolSwapWaitTicks > 0) {
            if (turnHoldShift || sneakHoldTicks > 0 || state == State.BRIDGE_HOLE) {
                mc.options.keyShift.setDown(true);
            }
            toolSwapWaitTicks--;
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

        // If we deferred an unbreakable/failed block and have moved on to break other blocks, go back to retry it!
        if ((state == State.STRAIGHT_LANE || state == State.PLAN_LAYER)
                && !deferredRetryQueue.isEmpty()
                && tryStartDeferredRetry(mc, player, level, false)) {
            return;
        }

        // Anti-stall guard (only when genuinely idle/stuck — never while actively mining a hard block or recovering)
        if (holdingLmb && miningBlockPos != null) {
            lastProgressTick = localTick;
        } else if (state != State.HAZARD_PATCH && state != State.BRIDGE_HOLE
                && state != State.EXTINGUISH_FIRE && state != State.PILLAR_UP
                && state != State.WALK_TO_POINT && state != State.WALK_TO_CORNER
                && state != State.RETRY_DEFERRED
                && localTick - lastProgressTick >= 110L) {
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
            case WALK_TO_CORNER -> tickWalkToCorner(mc, player, level, cfg);
            case WALK_TO_POINT -> tickWalkToPoint(mc, player, level, cfg);
            case CORNER_TURN -> tickCornerTurn(mc, player, level);
            case STRAIGHT_LANE -> tickStraightLane(mc, player, level, cfg);
            case DROP_LAYER -> tickDropLayer(mc, player, level, cfg);
            case HAZARD_PATCH -> tickHazardPatch(mc, player, level);
            case BRIDGE_HOLE -> tickBridgeHole(mc, player, level);
            case EXTINGUISH_FIRE -> tickExtinguishFire(mc, player, level, cfg);
            case PILLAR_UP -> tickPillarUp(mc, player, level);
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

        // 1. Drain next non-empty leg if the current layer spiral still has queued legs
        while (!laneQueue.isEmpty()) {
            LaneLeg next = laneQueue.pollFirst();
            if (legHasRemainingBlocks(level, b, next)) {
                beginLeg(mc, player, level, next, false, false);
                return;
            }
        }

        // 2. If any deferred failed-break blocks are waiting, retry them before leaving this band
        if (!deferredRetryQueue.isEmpty() && tryStartDeferredRetry(mc, player, level, true)) {
            return;
        }

        // 3. ONLY after a full layer spiral has actually run & completed, clean up a handful of leftover stragglers
        //    (e.g. pockets across a cave or behind lava). Never hijack before the spiral has even run!
        if (activeLayerSpiralBuilt && activeFloorY != Integer.MIN_VALUE && activeTopY != Integer.MIN_VALUE) {
            int remInBand = countRemainingInBand(level, b, activeFloorY, activeTopY, 15);
            if (remInBand > 0 && remInBand <= 14) {
                BlockPos straggler = findNearestRemainingBlock(level, b, player.position(), true);
                if (straggler != null) {
                    beginRetryOrCleanupBlock(mc, player, level, straggler, false);
                    return;
                }
            }
            // Band done (or many blocks still left — rebuild a fresh spiral below!)
            activeLayerSpiralBuilt = false;
        }

        // 4. Find highest remaining Y inside bounds
        int topY = findHighestRemainingY(level, b);
        if (topY == Integer.MIN_VALUE) {
            if (!deferredRetryQueue.isEmpty() && tryStartDeferredRetry(mc, player, level, true)) {
                return;
            }
            recomputeStats(level, false);
            if (cachedRemainingDigBlocks <= 0) {
                finishDigging(mc);
            } else if (layerSkipCount++ < 3) {
                skippedUntilTick.clear();
                pauseTicks = randomRange(4, 9);
            } else {
                pauseWithNotice(mc, "§e[Sleek] Digger paused — remaining blocks unreachable");
            }
            return;
        }

        // 5. Choose a 2-high horizontal layer band (matching real recording: feetY + headY cleared together!)
        int bandFloorY = Math.max(b[1], topY - 1);
        int bandTopY = topY;
        int feetY = player.getBlockY();

        // Occasionally do a 1-high layer if standing right at topY with solid ground beneath (just like user's Y=107)
        if (feetY == topY && topY > b[1] && layersCompleted > 0 && hasSolidFloorUnderBand(level, b, topY)
                && RNG.nextDouble() < 0.22) {
            bandFloorY = topY;
        }

        // 6. If player is ABOVE bandFloorY, walk diagonally to a safe corner and drop down cleanly!
        if (feetY > bandFloorY) {
            BlockPos dropCorner = pickDropCorner(level, player, b, bandTopY, bandFloorY);
            if (dropCorner != null) {
                double horizDist = Math.hypot(
                        player.getX() - (dropCorner.getX() + 0.5),
                        player.getZ() - (dropCorner.getZ() + 0.5));
                if (horizDist <= 0.30 && Math.abs(player.getBlockY() - dropCorner.getY()) <= 1
                        && canSafelyDropAt(level, dropCorner.getX(), player.getBlockY(), dropCorner.getZ(), bandFloorY)) {
                    beginDropLayer(mc, player, dropCorner.getX(), dropCorner.getZ(), bandFloorY, bandTopY);
                    return;
                }
                startWalkToCorner(mc, player, level, dropCorner, true, bandFloorY, bandTopY);
                return;
            }
            if (canSafelyDropAt(level, player.getBlockX(), feetY, player.getBlockZ(), bandFloorY)) {
                beginDropLayer(mc, player, player.getBlockX(), player.getBlockZ(), bandFloorY, bandTopY);
                return;
            }
            // Last resort: clamp bandFloorY to feetY - 1
            bandFloorY = Math.max(b[1], Math.min(bandFloorY, feetY - 1));
        } else if (feetY < bandFloorY - 1) {
            // Player is below the highest hill/pocket (e.g. cave or pit fall):
            // 1. Try walking cleanly back up via A* ramp
            BlockPos climbCorner = pickDropCorner(level, player, b, bandTopY, bandFloorY);
            if (climbCorner != null && HumanNavigator.navigateToPrecise(level, player, climbCorner)) {
                walkingForTarget = climbCorner;
                cornerWalkGoal = climbCorner;
                cornerWalkShouldDrop = true;
                cornerWalkDropFloorY = bandFloorY;
                cornerWalkDropTopY = bandTopY;
                state = State.WALK_TO_POINT;
                statusText = "CLIMBING UP";
                return;
            }
            // 2. If stuck in a cave/pit with solid junk blocks, humanly pillar straight back up to the active layer!
            if (beginPillarUp(mc, player, level, bandFloorY)) {
                return;
            }
            // 3. Last resort when trapped with no blocks: Ender Pearl escape if enabled and available
            if (cfg.enderPearlEscape && climbCorner != null
                    && EnderPearlEscapeController.tryPlanEscape(mc, player, level, null, false, climbCorner)) {
                statusText = EnderPearlEscapeController.getStatusText();
                return;
            }
            // 4. Otherwise work at player's reachable elevation band
            bandFloorY = Math.max(b[1], feetY);
            bandTopY = Math.min(b[4], Math.max(bandFloorY, feetY + 1));
        }

        // 7. Build and launch the unbroken shrinking-box inward perimeter spiral!
        launchSpiralForBand(mc, player, level, b, bandFloorY, bandTopY,
                pickNearestCornerIndex(b, player.getX(), player.getZ()), cfg.dig3x3Mode, false);
    }

    private static void launchSpiralForBand(Minecraft mc, LocalPlayer player, ClientLevel level,
                                            int[] b, int floorY, int topY,
                                            int startCorner, boolean use3x3, boolean fromDrop) {
        if (layersCompleted > 0 && RNG.nextDouble() < 0.35) {
            spiralClockwise = !spiralClockwise;
        }
        activeFloorY = floorY;
        activeTopY = topY;
        activeLayerSpiralBuilt = true;
        buildContinuousInwardSpiral(b, floorY, topY, startCorner, spiralClockwise, use3x3);
        layersCompleted++;
        updateThoughtPreview();

        LaneLeg first = null;
        while (!laneQueue.isEmpty()) {
            LaneLeg cand = laneQueue.pollFirst();
            if (legHasRemainingBlocks(level, b, cand)) {
                first = cand;
                break;
            }
        }
        if (first == null) {
            activeLayerSpiralBuilt = false;
            BlockPos fallback = findNearestRemainingBlock(level, b, player.position(), false);
            if (fallback != null) {
                navigateToBlock(mc, player, level, fallback);
            } else {
                pauseWithNotice(mc, "§e[Sleek] Digger paused — no diggable lane found");
            }
            return;
        }
        beginLeg(mc, player, level, first, fromDrop, fromDrop);
    }

    /**
     * Unbroken shrinking-box inward perimeter spiral: each leg ends at the corner cell and the
     * next leg begins 1 block forward in the new direction — zero overlapping 4th legs and zero gaps.
     */
    private static void buildContinuousInwardSpiral(int[] b, int floorY, int topY,
                                                    int startCorner, boolean clockwise, boolean use3x3) {
        laneQueue.clear();
        int step = use3x3 ? 3 : 1;
        int x0 = b[0];
        int x1 = b[3];
        int z0 = b[2];
        int z1 = b[5];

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
                    case 0 -> { // NW -> NE (East along z0), shrink z0
                        sx = x0; sz = z0; ex = x1; ez = z0; dx = 1; dz = 0;
                        z0 += step;
                    }
                    case 1 -> { // NE -> SE (South along x1), shrink x1
                        sx = x1; sz = z0; ex = x1; ez = z1; dx = 0; dz = 1;
                        x1 -= step;
                    }
                    case 2 -> { // SE -> SW (West along z1), shrink z1
                        sx = x1; sz = z1; ex = x0; ez = z1; dx = -1; dz = 0;
                        z1 -= step;
                    }
                    default -> { // SW -> NW (North along x0), shrink x0
                        sx = x0; sz = z1; ex = x0; ez = z0; dx = 0; dz = -1;
                        x0 += step;
                    }
                }
                corner = (corner + 1) & 3;
            } else {
                switch (corner) {
                    case 0 -> { // NW -> SW (South along x0), shrink x0
                        sx = x0; sz = z0; ex = x0; ez = z1; dx = 0; dz = 1;
                        x0 += step;
                    }
                    case 3 -> { // SW -> SE (East along z1), shrink z1
                        sx = x0; sz = z1; ex = x1; ez = z1; dx = 1; dz = 0;
                        z1 -= step;
                    }
                    case 2 -> { // SE -> NE (North along x1), shrink x1
                        sx = x1; sz = z1; ex = x1; ez = z0; dx = 0; dz = -1;
                        x1 -= step;
                    }
                    default -> { // NE -> NW (West along z0), shrink z0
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
                                 LaneLeg leg, boolean seamlessFromCorner, boolean fromDrop) {
        activeLeg = leg;
        legsCompleted++;
        legStuckTicks = 0;
        lastLegAlong = alongProgress(player.getX(), player.getZ(), leg);
        lastLegBrokenCount = blocksBrokenInRun;
        legStuckNavAttempted = false;
        potholeHopCooldown = 0;
        potholeJumpHoldTicks = 0;
        potholeHopFailCount = 0;
        potholeLastHopPos = null;
        dipAimBlockPos = null;
        dipAimPoint = null;
        laneOverrideAimPos = null;
        laneOverrideAimPoint = null;
        lmbAirGraceTicks = 0;
        caveAirTicks = 0;
        laneGlanceTicks = 0;
        activeTargetPos = findNextBlockOnLeg(level, leg, player);
        updateThoughtPreview();

        // Re-sample natural human variation per leg (calibrated to real recording distributions!)
        legBasePitch = sampleHumanLanePitch(leg);
        currentTargetPitch = legBasePitch;
        laneCrossBias = sampleGaussianClamped(0.0, 0.08, -0.15, 0.15);
        legCornerLead = sampleGaussianClamped(0.72, 0.07, 0.58, 0.86);
        legSteerGain = sampleGaussianClamped(10.4, 1.1, 8.0, 12.8);
        legStrafeOnErr = sampleGaussianClamped(0.41, 0.038, 0.34, 0.50);
        legStrafeOffErr = sampleGaussianClamped(0.145, 0.022, 0.10, 0.20);
        legPauseWErr = sampleGaussianClamped(0.56, 0.035, 0.48, 0.64);
        legSprintMinDist = sampleGaussianClamped(5.3, 0.65, 4.2, 6.8);
        legSprintCaveTrigger = randomRange(9, 18);
        yawDriftDeg = (float) sampleGaussianClamped(sessionYawBias, 1.15, -3.2, 3.2);
        pitchDriftDeg = (float) sampleGaussianClamped(0.0, 0.95, -2.2, 2.2);
        nextDriftChangeTick = (int) (localTick + HumanRhythmEngine.exGaussianTicks(28.0, 8.0, 10.0, 14, 62));
        laneRecoverStrafeDir = 0;
        microGlideTicks = 0;
        tickStillCooldown = randomRange(1, 5);

        // Verify strict centerline alignment when starting/resuming a leg (never start 1 block sideways and mine from the side!),
        // while keeping smooth 1.45-block continuity when flowing seamlessly around a 90° spiral corner!
        int[] b = getDigBounds();
        double crossErr = Math.abs(signedCrossTrackError(player.getX(), player.getZ(), leg));
        double along = alongProgress(player.getX(), player.getZ(), leg);
        int firstRemainingIdx = findFirstRemainingIndexOnLeg(level, b, leg);
        double maxCross = seamlessFromCorner ? 1.45 : 0.36;
        double maxAlong = seamlessFromCorner
                ? (leg.length() + 1.0)
                : (firstRemainingIdx >= 0 ? (firstRemainingIdx + 0.35) : (leg.length() + 0.5));
        boolean yAligned = seamlessFromCorner || Math.abs(player.getBlockY() - leg.floorY()) <= 1;
        boolean alignedOnLane = yAligned && crossErr <= maxCross && along >= -1.8 && along <= maxAlong;
        if (!alignedOnLane) {
            BlockPos approach = findStandableApproachPos(level, b, leg);
            if (approach != null) {
                boolean shouldDrop = approach.getY() > leg.floorY()
                        && canSafelyDropAt(level, approach.getX(), approach.getY(), approach.getZ(), leg.floorY());
                startWalkToCorner(mc, player, level, approach, shouldDrop, leg.floorY(), leg.topY());
                return;
            } else if (activeTargetPos != null) {
                navigateToBlock(mc, player, level, activeTargetPos);
                return;
            }
        }

        // Smooth variable ~7-tick bell-curve turn toward this leg's cardinal direction —
        // KEEP HOLDING W + LMB RIGHT THROUGH THE CORNER (with brief corner-hugging A/D like recording k=3!)
        float targetYaw = leg.cardinalYaw() + yawDriftDeg;
        float yawDiff = Math.abs(Mth.wrapDegrees(targetYaw - player.getYRot()));
        float pitchDiff = Math.abs(currentTargetPitch - player.getXRot());
        if (yawDiff > 9.0f || pitchDiff > 12.0f) {
            boolean keepDigging = seamlessFromCorner || holdingLmb;
            boolean keepW = isSafeStepAhead(level, player, leg.dirX(), leg.dirZ());
            boolean horizontalSpiralCorner = seamlessFromCorner && !fromDrop;
            startCornerTurn(player, targetYaw, currentTargetPitch, State.STRAIGHT_LANE,
                    keepDigging, keepW, horizontalSpiralCorner);
        } else {
            state = State.STRAIGHT_LANE;
            statusText = "MINING LANE";
        }
    }

    // ---------------- State: WALK_TO_CORNER (smooth diagonal floor walk between layers!) ----------------

    private static void startWalkToCorner(Minecraft mc, LocalPlayer player, ClientLevel level,
                                          BlockPos goal, boolean dropOnArrive, int dropFloor, int dropTop) {
        releaseLmb(mc);
        cornerWalkGoal = goal.immutable();
        cornerWalkShouldDrop = dropOnArrive;
        cornerWalkDropFloorY = dropFloor;
        cornerWalkDropTopY = dropTop;
        cornerWalkTicks = 0;
        cornerWalkStuckTicks = 0;
        cornerWalkLastPos = player.position();
        cornerWalkCurve = sampleGaussianClamped(0.0, 0.36, -0.68, 0.68);
        cornerWalkSneakDist = 0.52 + RNG.nextDouble() * 0.42;
        cornerWalkLookDownDist = 1.45 + RNG.nextDouble() * 1.15;
        double offRange = dropOnArrive ? 0.07 : 0.11;
        cornerWalkTargetOffX = sampleGaussianClamped(0.0, offRange * 0.55, -offRange, offRange);
        cornerWalkTargetOffZ = sampleGaussianClamped(0.0, offRange * 0.55, -offRange, offRange);
        cornerWalkBasePitch = (float) sampleGaussianClamped(21.0 + sessionPitchBias * 0.7, 3.6, 13.5, 29.0);
        cornerWalkDropPitch = (float) sampleGaussianClamped(76.0, 1.35, 73.2, 78.8);
        cornerWalkLaneBrakeDist = sampleGaussianClamped(0.58, 0.09, 0.40, 0.82);
        cornerWalkSprintMinDist = sampleGaussianClamped(5.1, 0.65, 4.2, 6.5);
        cornerWalkStillTicks = randomRange(2, 6);
        walkingForTarget = cornerWalkGoal;
        state = State.WALK_TO_CORNER;
        statusText = dropOnArrive ? "TO DROP CORNER" : "TO LANE START";

        double dx = (goal.getX() + 0.5 + cornerWalkTargetOffX) - player.getX();
        double dz = (goal.getZ() + 0.5 + cornerWalkTargetOffZ) - player.getZ();
        float yawToGoal = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0)
                + (float) sampleGaussianClamped(0.0, 2.2, -5.0, 5.0);
        if (Math.abs(Mth.wrapDegrees(yawToGoal - player.getYRot())) > 15.0f) {
            startCornerTurn(player, yawToGoal, cornerWalkBasePitch, State.WALK_TO_CORNER, false, false, false);
        }
    }

    private static void tickWalkToCorner(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        releaseLmb(mc);
        if (cornerWalkGoal == null) {
            state = State.PLAN_LAYER;
            return;
        }
        cornerWalkTicks++;

        double gx = cornerWalkGoal.getX() + 0.5 + cornerWalkTargetOffX;
        double gz = cornerWalkGoal.getZ() + 0.5 + cornerWalkTargetOffZ;
        double dx = gx - player.getX();
        double dz = gz - player.getZ();
        double dist = Math.hypot(dx, dz);

        // Center cleanly inside the target cell (with natural human off-center offset so we never land on exact 0.5000)
        double arriveTol = cornerWalkShouldDrop ? 0.22 : 0.25;
        if (dist <= arriveTol) {
            releaseMoveKeys(mc);
            BlockPos reached = cornerWalkGoal;
            boolean doDrop = cornerWalkShouldDrop;
            int dropY = cornerWalkDropFloorY;
            int dropTop = cornerWalkDropTopY;
            clearCornerWalkState();
            if (doDrop && player.getBlockY() > dropY) {
                if (canSafelyDropAt(level, reached.getX(), player.getBlockY(), reached.getZ(), dropY)) {
                    pauseTicks = randomRange(2, 5);
                    beginDropLayer(mc, player, reached.getX(), reached.getZ(), dropY, dropTop);
                } else {
                    int[] b = getDigBounds();
                    if (b != null) {
                        launchSpiralForBand(mc, player, level, b, dropY, dropTop,
                                pickNearestCornerIndex(b, player.getX(), player.getZ()), cfg.dig3x3Mode, false);
                    } else {
                        state = State.PLAN_LAYER;
                    }
                }
            } else if (activeLeg != null) {
                pauseTicks = randomRange(1, 4);
                float targetYaw = activeLeg.cardinalYaw() + yawDriftDeg;
                if (Math.abs(Mth.wrapDegrees(targetYaw - player.getYRot())) > 10.0f) {
                    startCornerTurn(player, targetYaw, legBasePitch, State.STRAIGHT_LANE, false, false, false);
                } else {
                    state = State.STRAIGHT_LANE;
                }
            } else {
                state = State.PLAN_LAYER;
            }
            return;
        }

        // Fall back to A* navigator ONLY if straight line is genuinely blocked by walls/holes/lava/height step
        double ndx = dx / dist;
        double ndz = dz / dist;
        boolean straightBlocked = isDirectWalkBlocked(level, player, ndx, ndz)
                || Math.abs(player.getBlockY() - cornerWalkGoal.getY()) > 1
                || cornerWalkTicks > 95
                || cornerWalkStuckTicks > 12;

        if (straightBlocked) {
            BlockPos fallbackGoal = cornerWalkGoal;
            boolean doDrop = cornerWalkShouldDrop;
            int dropY = cornerWalkDropFloorY;
            int dropTop = cornerWalkDropTopY;
            releaseMoveKeys(mc);
            clearCornerWalkState();
            // Always use navigateToPrecise so A* walks onto the exact centerline/corner cell instead of stopping 1.5 blocks sideways!
            boolean navStarted = HumanNavigator.navigateToPrecise(level, player, fallbackGoal);
            if (navStarted) {
                walkingForTarget = fallbackGoal;
                cornerWalkShouldDrop = doDrop;
                cornerWalkDropFloorY = dropY;
                cornerWalkDropTopY = dropTop;
                cornerWalkGoal = fallbackGoal;
                state = State.WALK_TO_POINT;
                statusText = "NAVIGATING";
            } else if (doDrop) {
                // If that corner wasn't reachable, drop right where we stand if safe, or start spiral directly!
                int[] b = getDigBounds();
                if (canSafelyDropAt(level, player.getBlockX(), player.getBlockY(), player.getBlockZ(), dropY)) {
                    beginDropLayer(mc, player, player.getBlockX(), player.getBlockZ(), dropY, dropTop);
                } else if (b != null) {
                    launchSpiralForBand(mc, player, level, b, Math.max(b[1], Math.min(dropY, player.getBlockY() - 1)),
                            dropTop, pickNearestCornerIndex(b, player.getX(), player.getZ()), cfg.dig3x3Mode, false);
                } else {
                    state = State.PLAN_LAYER;
                }
            } else if (activeLeg != null && activeTargetPos != null) {
                navigateToBlock(mc, player, level, activeTargetPos);
            } else {
                state = State.PLAN_LAYER;
            }
            return;
        }

        if (cornerWalkLastPos != null && player.position().distanceToSqr(cornerWalkLastPos) < 0.0020) {
            cornerWalkStuckTicks++;
        } else {
            cornerWalkStuckTicks = 0;
        }
        cornerWalkLastPos = player.position();

        // Natural relaxed gaze toward destination with dead-still mouse rests (no per-tick laser tracking!)
        double curveWeight = Mth.clamp((dist - 1.5) / 3.5, 0.0, 1.0);
        double aimDx = dx + (-dz / Math.max(0.2, dist)) * cornerWalkCurve * curveWeight;
        double aimDz = dz + (dx / Math.max(0.2, dist)) * cornerWalkCurve * curveWeight;
        float desiredYaw = (float) (Math.toDegrees(Math.atan2(aimDz, aimDx)) - 90.0);
        float desiredPitch;
        boolean pitchingForDrop = cornerWalkShouldDrop && dist < cornerWalkLookDownDist;
        if (pitchingForDrop) {
            double f = 1.0 - Mth.clamp((dist - 0.25) / Math.max(0.5, cornerWalkLookDownDist - 0.25), 0.0, 1.0);
            desiredPitch = (float) Mth.lerp(f, cornerWalkBasePitch, cornerWalkDropPitch);
        } else {
            desiredPitch = cornerWalkBasePitch + pitchDriftDeg;
        }

        float dYaw = Mth.wrapDegrees(desiredYaw - player.getYRot());
        float dPitch = desiredPitch - player.getXRot();
        boolean urgentTurn = pitchingForDrop || Math.abs(dYaw) > 9.0f || (dist < 1.2 && Math.abs(dYaw) > 4.2f);
        if (urgentTurn) {
            HumanLookController.steerSmooth(player, desiredYaw, desiredPitch, 8.2f, 5.8f);
            cornerWalkStillTicks = randomRange(3, 8);
        } else if (cornerWalkStillTicks > 0) {
            cornerWalkStillTicks--;
        } else if (Math.abs(dYaw) > 3.8f || Math.abs(dPitch) > 3.5f) {
            HumanLookController.steerSmooth(player, desiredYaw, desiredPitch, 5.2f, 3.6f);
            if (Math.abs(dYaw) < 5.0f) {
                cornerWalkStillTicks = randomRange(4, 11);
            }
        }

        boolean onIce = HumanNavigator.isStandingOnSlipperyFloor(level, player);
        boolean onMagma = isStandingOnOrSteppingOntoMagma(level, player, ndx, ndz);
        double effectiveSneakDist = onIce ? Math.max(cornerWalkSneakDist, 1.35) : cornerWalkSneakDist;

        mc.options.keyUp.setDown(true);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        // Sneak gently on final approach to drop corner or lane start (randomized distance + minimum hold duration!)
        double laneBrakeDist = onIce ? Math.max(cornerWalkLaneBrakeDist, 1.05) : cornerWalkLaneBrakeDist;
        boolean brakeForArrival = cornerWalkShouldDrop ? (dist < effectiveSneakDist) : (dist < laneBrakeDist);
        boolean wantSneak = onMagma || brakeForArrival;
        if (wantSneak && minSneakHoldTicks <= 0) {
            minSneakHoldTicks = randomRange(3, 5);
        }
        boolean holdSneakNow = wantSneak || minSneakHoldTicks > 0;
        boolean canSprintWalk = !holdSneakNow && !onIce && !pitchingForDrop
                && dist > cornerWalkSprintMinDist && Math.abs(dYaw) < 18.0f && player.getFoodData().getFoodLevel() > 6
                && !isDirectWalkBlocked(level, player, ndx * 1.4, ndz * 1.4);
        mc.options.keySprint.setDown(canSprintWalk);
        mc.options.keyShift.setDown(holdSneakNow);

        // Natural occasional sprint-jumping across long open quarry floors!
        if (sprintJumpHoldTicks > 0) {
            sprintJumpHoldTicks--;
        }
        if (canSprintWalk && dist > 6.4 && player.onGround() && !player.isInWater()
                && sprintJumpCooldownTicks <= 0 && sprintJumpHoldTicks <= 0
                && hasClearJumpEnvelope(level, player, ndx * 0.85, ndz * 0.85)
                && !isDirectWalkBlocked(level, player, ndx * 2.2, ndz * 2.2)
                && RNG.nextDouble() < 0.22 * sessionSprintPref) {
            sprintJumpHoldTicks = randomRange(2, 4);
            sprintJumpCooldownTicks = randomRange(13, 24);
        }
        mc.options.keyJump.setDown((player.isInWater() && player.isUnderWater()) || sprintJumpHoldTicks > 0);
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
            if (isHazardousWalkCell(level, p)) return true;
            if (p.equals(player.blockPosition())) continue;
            if (!HumanNavigator.isPassableBlock(level, p) || !HumanNavigator.isPassableBlock(level, p.above())) {
                return true;
            }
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
        cornerWalkDropTopY = Integer.MIN_VALUE;
        cornerWalkTicks = 0;
        cornerWalkStuckTicks = 0;
        cornerWalkLastPos = null;
        cornerWalkCurve = 0.0;
        cornerWalkSneakDist = 0.72;
        cornerWalkLookDownDist = 2.0;
        cornerWalkTargetOffX = 0.0;
        cornerWalkTargetOffZ = 0.0;
        cornerWalkBasePitch = 21.0f;
        cornerWalkDropPitch = 76.0f;
        cornerWalkLaneBrakeDist = 0.56;
        cornerWalkSprintMinDist = 4.8;
        cornerWalkStillTicks = 0;
    }

    // ---------------- State: CORNER_TURN (variable ~7-tick bell curve + overshoot, W+LMB held!) ----------------

    private static void startCornerTurn(LocalPlayer player, float goalYaw, float goalPitch,
                                        State nextState, boolean keepLmb, boolean keepW, boolean isSpiralCorner) {
        turnStartYaw = player.getYRot();
        turnStartPitch = player.getXRot();
        turnGoalYaw = goalYaw;
        turnGoalPitch = Mth.clamp(goalPitch, -89.5f, 89.5f);
        turnDeltaYaw = Mth.wrapDegrees(turnGoalYaw - turnStartYaw);
        turnDeltaPitch = turnGoalPitch - turnStartPitch;
        turnElapsedTicks = 0;
        turnNextState = nextState;
        turnHoldLmb = keepLmb;
        turnHoldW = keepW;

        float mag = Math.abs(turnDeltaYaw);
        // Skewed duration around real recorded 48-turn median (7 ticks, range 5..13)
        int baseDur;
        double r = RNG.nextDouble();
        if (r < 0.18) baseDur = randomRange(5, 6);        // snappy flick
        else if (r < 0.78) baseDur = randomRange(6, 9);   // typical human 90° turn
        else baseDur = randomRange(9, 13);                // relaxed/wider turn
        if (mag < 35.0f && Math.abs(turnDeltaPitch) < 30.0f) baseDur = Math.max(4, baseDur - 2);
        else if (mag > 125.0f) baseDur = Math.min(15, baseDur + 2);
        turnDurationTicks = baseDur;

        // Asymmetric peak timing (matches recorded peak between +1t and +6t)
        turnSkewExp = 0.66 + RNG.nextDouble() * 0.48;

        // Natural overshoot (~62% of turns >= 40°, like recorded 1268° -> 1359° -> 1349°)
        if (mag >= 40.0f && RNG.nextDouble() < 0.62) {
            float sign = Math.signum(turnDeltaYaw);
            float scale = Math.min(1.25f, mag / 90.0f);
            turnOvershootDeg = sign * (float) ((2.0 + RNG.nextDouble() * 7.2) * scale);
            turnSettleTicks = randomRange(2, 5);
        } else if (mag >= 40.0f && RNG.nextDouble() < 0.28) {
            float sign = Math.signum(turnDeltaYaw);
            turnOvershootDeg = -sign * (float) (1.5 + RNG.nextDouble() * 3.5);
            turnSettleTicks = randomRange(2, 4);
        } else {
            turnOvershootDeg = 0.0f;
            turnSettleTicks = 0;
        }

        // Natural wrist-arc pitch bow during horizontal turns (real hand arcs slightly upward -1.5..-5.2 deg
        // 72% of the time on 90 deg mousepad sweeps, matching the recorded -1.3..-6.6 deg pitch lift!)
        if (mag >= 45.0f && Math.abs(turnDeltaPitch) < 25.0f) {
            if (RNG.nextDouble() < 0.72) {
                turnArcPitchDeg = -(float) (1.4 + RNG.nextDouble() * 3.8);
            } else {
                turnArcPitchDeg = (float) (0.5 + RNG.nextDouble() * 1.8);
            }
        } else {
            turnArcPitchDeg = 0.0f;
        }

        // Corner-hugging A/D strafe during 90° spiral turns (matches recorded k=3 W+A on CW corners!)
        // On a CW (+90° right) turn, holding A (-1) keeps sliding into the corner cell while turning!
        // On a CCW (-90° left) turn, holding D (+1) keeps sliding into the corner cell while turning!
        turnIsSpiralCorner = isSpiralCorner;
        turnBrakeThreshold = sampleGaussianClamped(0.08, 0.032, 0.02, 0.16);
        turnCoastNoise = sampleGaussianClamped(1.0, 0.08, 0.82, 1.18);
        turnBrakedOpenCorner = false;
        turnHoldShift = false;
        turnWobbleAmpDeg = (float) ((RNG.nextDouble() * 2.0 - 1.0) * Math.min(2.2, mag * 0.028));
        turnWobblePhase = RNG.nextDouble() * Math.PI * 2.0;
        if (mag >= 135.0f && RNG.nextDouble() < 0.35 && turnDurationTicks >= 8) {
            turnMidPauseAtTick = randomRange(Math.max(3, turnDurationTicks / 3), Math.max(4, (turnDurationTicks * 2) / 3));
            turnMidPauseTicks = randomRange(1, 2);
        } else {
            turnMidPauseAtTick = -1;
            turnMidPauseTicks = 0;
        }
        if (isSpiralCorner && keepW && mag >= 55.0f && RNG.nextDouble() < 0.82) {
            turnCornerStrafeDir = turnDeltaYaw > 0 ? -1 : 1;
            turnCornerStrafeDelay = RNG.nextDouble() < 0.35 ? 1 : 0;
            turnCornerStrafeTicks = randomRange(2, 4);
        } else {
            turnCornerStrafeDir = 0;
            turnCornerStrafeDelay = 0;
            turnCornerStrafeTicks = 0;
        }

        state = State.CORNER_TURN;
        statusText = "TURNING";
    }

    private static void tickCornerTurn(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (turnMidPauseAtTick > 0 && turnElapsedTicks == turnMidPauseAtTick && turnMidPauseTicks > 0) {
            turnMidPauseTicks--;
            if (turnHoldShift) {
                mc.options.keyShift.setDown(true);
            }
            return;
        }
        turnElapsedTicks++;

        // Keep LMB held seamlessly across corners ONLY when crosshair is safe inside our active layer
        if (turnHoldLmb && isLiveCrosshairSafeToBreak(mc, player, level)) {
            pressLmb(mc);
            trackActiveMiningBlock(mc, player, level);
        } else {
            releaseLmb(mc);
        }

        // On outer Ring 1 (solid wall beyond corner), keep W+A/D held right into the wall like the recording.
        // On open inner rings (Ring 2+, where Ring 1 beyond the corner is already air!), release W once coast
        // momentum will carry us onto the new leg's centerline (matching k=- on every inner turn in the recording!)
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

        boolean holdWNow = safeForward;
        boolean holdLeftNow = false;
        boolean holdRightNow = false;

        if (safeForward && turnIsSpiralCorner && activeLeg != null) {
            double turnSign = turnDeltaYaw >= 0.0f ? 1.0 : -1.0; // +1 CW, -1 CCW
            double rx = -activeLeg.dirZ();
            double rz = activeLeg.dirX();
            double signedCross = signedCrossTrackError(player.getX(), player.getZ(), activeLeg);
            double distBeforeCenter = signedCross * turnSign; // >0 approaching center, <0 overshot into outer ring

            Vec3 vel = player.getDeltaMovement();
            double velTowardOvershoot = -(vel.x * rx + vel.z * rz) * turnSign;
            double coastMult = (HumanNavigator.isOnBlueIceFloor(level, player) ? 3.5
                    : (HumanNavigator.isStandingOnSlipperyFloor(level, player) ? 2.9 : 1.45)) * turnCoastNoise;
            double predictedRemaining = distBeforeCenter - Math.max(0.0, velTowardOvershoot) * coastMult;

            int oldDirX = (int) Math.round(-rx * turnSign);
            int oldDirZ = (int) Math.round(-rz * turnSign);
            BlockPos beyondCorner = new BlockPos(
                    activeLeg.startX() - activeLeg.dirX() + oldDirX,
                    activeLeg.floorY(),
                    activeLeg.startZ() - activeLeg.dirZ() + oldDirZ);
            boolean hasOuterWall = level.isLoaded(beyondCorner) && !HumanNavigator.isPassableBlock(level, beyondCorner);
            float yawToNew = Math.abs(Mth.wrapDegrees(activeLeg.cardinalYaw() - player.getYRot()));

            int strafeStart = 1 + turnCornerStrafeDelay;
            int strafeEnd = strafeStart + turnCornerStrafeTicks - 1;
            if (hasOuterWall) {
                // Ring 1 outer wall physically stops overshoot — keep W + brief corner-hugging A/D
                boolean doCornerStrafe = turnCornerStrafeDir != 0
                        && turnElapsedTicks >= strafeStart && turnElapsedTicks <= strafeEnd
                        && distBeforeCenter > 0.05;
                holdLeftNow = doCornerStrafe && turnCornerStrafeDir < 0;
                holdRightNow = doCornerStrafe && turnCornerStrafeDir > 0;
            } else {
                // Open inner-ring corner (no wall behind!) — brake W smoothly so we land dead-center on Ring 2/3/4!
                if (yawToNew > 22.0f) {
                    if (predictedRemaining <= turnBrakeThreshold) {
                        holdWNow = false;
                        turnBrakedOpenCorner = true;
                    } else if (turnCornerStrafeDir != 0 && turnElapsedTicks >= strafeStart
                            && turnElapsedTicks <= strafeEnd && predictedRemaining > 0.24) {
                        holdLeftNow = turnCornerStrafeDir < 0;
                        holdRightNow = turnCornerStrafeDir > 0;
                    }
                } else if (distBeforeCenter < -0.22) {
                    // Already facing down the new lane, but slightly past center into outer ring — pull back in!
                    holdWNow = false;
                    turnBrakedOpenCorner = true;
                    holdLeftNow = turnSign < 0;  // CCW overshoot is to the right -> strafe A (left)
                    holdRightNow = turnSign > 0; // CW overshoot is to the left -> strafe D (right)
                } else if (turnBrakedOpenCorner) {
                    // Keep W gently off until turn finishes so coast settles cleanly like recording k=-!
                    holdWNow = false;
                }
            }
        }

        if (holdWNow || holdLeftNow || holdRightNow) {
            mc.options.keyUp.setDown(holdWNow);
            mc.options.keyDown.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyLeft.setDown(holdLeftNow);
            mc.options.keyRight.setDown(holdRightNow);
        } else {
            mc.options.keyUp.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
        }
        if (turnHoldShift) {
            mc.options.keyShift.setDown(true);
        }

        float desiredYaw;
        float desiredPitch;
        if (turnElapsedTicks <= turnDurationTicks) {
            double u = Math.min(1.0, (double) turnElapsedTicks / Math.max(1, turnDurationTicks));
            double t = Math.pow(u, turnSkewExp);
            double s = t * t * t * (10.0 + t * (-15.0 + 6.0 * t));
            float peakTargetYaw = turnDeltaYaw + turnOvershootDeg;
            // Single smooth forearm wrist-arc bow + subtle organic secondary wobble (breaks pure quintic polynomial signature!)
            double env = Math.sin(u * Math.PI);
            double bow = env * turnArcPitchDeg;
            double wobbleYaw = env * turnWobbleAmpDeg * Math.sin(u * Math.PI * 2.0 + turnWobblePhase);
            double wobblePitch = env * turnWobbleAmpDeg * 0.42 * Math.cos(u * Math.PI * 2.0 + turnWobblePhase);
            desiredYaw = turnStartYaw + (float) (peakTargetYaw * s + wobbleYaw);
            desiredPitch = Mth.clamp(turnStartPitch + (float) (turnDeltaPitch * s + bow + wobblePitch), -89.5f, 89.5f);
        } else if (turnSettleTicks > 0 && turnElapsedTicks <= turnDurationTicks + turnSettleTicks) {
            double u = (double) (turnElapsedTicks - turnDurationTicks) / Math.max(1, turnSettleTicks);
            double s = u * u * (3.0 - 2.0 * u);
            float fromYaw = turnStartYaw + turnDeltaYaw + turnOvershootDeg;
            desiredYaw = fromYaw + (float) (-turnOvershootDeg * s);
            desiredPitch = Mth.clamp(turnGoalPitch + (float) (turnArcPitchDeg * 0.15 * (1.0 - s)), -89.5f, 89.5f);
        } else {
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            if (turnBrakedOpenCorner && turnNextState == State.STRAIGHT_LANE) {
                // Brief natural 1-4 tick W re-engagement beat after open inner-ring corners (matches recording!)
                cornerWResumeTicks = randomRange(1, 4);
            }
            turnBrakedOpenCorner = false;
            boolean keepShift = turnHoldShift && turnNextState == State.BRIDGE_HOLE;
            turnHoldShift = false;
            if (!keepShift) {
                mc.options.keyShift.setDown(false);
            }
            state = turnNextState;
            return;
        }

        HumanLookController.applyQuantizedRotation(player, desiredYaw, desiredPitch, false);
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

        // Wait briefly if the chunk directly ahead hasn't finished streaming in yet (large quarries)
        BlockPos aheadCellCheck = player.blockPosition().offset(activeLeg.dirX(), 0, activeLeg.dirZ());
        if (!level.isLoaded(aheadCellCheck)) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            if (++chunkWaitTicks <= 65) {
                statusText = "WAITING CHUNK";
                return;
            }
            chunkWaitTicks = 0;
            finishCurrentLeg(mc, player, level, b);
            return;
        }
        chunkWaitTicks = 0;

        // Check if we unexpectedly fell deep below the active floor (into a cave/pit): climb/pillar back up!
        if (player.getBlockY() < activeFloorY - 1 && !player.isInWater()) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            if (beginPillarUp(mc, player, level, activeFloorY)) {
                return;
            }
            activeLeg = null;
            activeLayerSpiralBuilt = false;
            laneQueue.clear();
            state = State.PLAN_LAYER;
            return;
        }

        // 1. Check if this leg is finished FIRST so we never try to bridge/patch past the corner or outside bounds!
        double along = alongProgress(player.getX(), player.getZ(), activeLeg);
        int curIdx = Mth.clamp((int) Math.floor(along + 0.5), -1, activeLeg.length());
        activeTargetPos = findNextBlockOnLeg(level, activeLeg, player);
        boolean endColumnClear = !columnHasDiggableBlock(level, b, activeLeg.endX(), activeLeg.endZ(),
                activeLeg.floorY(), activeLeg.topY());
        double remDist = activeLeg.length() - along;

        boolean atTurnWindow = endColumnClear
                && ((remDist <= legCornerLead && activeTargetPos == null) || remDist <= 0.16);
        if (atTurnWindow || (activeTargetPos == null && remDist <= 0.25)) {
            finishCurrentLeg(mc, player, level, b);
            return;
        }

        // 2. Scan immediately ahead for LAVA / WATER / DEEP FLOOR HOLES before stepping or swinging!
        //    (Never skip dist=1 hole/lava checks during patchCooldownTicks so we never walk off a multi-block gap!)
        if (tryStartHazardPatchAhead(mc, player, level, b, activeLeg)) {
            return;
        }

        // Track real forward progress along the lane (require actual movement or broken blocks so flickering LMB can never loop forever!)
        if (along > lastLegAlong + 0.08 || blocksBrokenInRun != lastLegBrokenCount) {
            lastLegAlong = Math.max(lastLegAlong, along);
            lastLegBrokenCount = blocksBrokenInRun;
            legStuckTicks = 0;
            legStuckNavAttempted = false;
        } else {
            legStuckTicks++;
            boolean steadyMiningSameBlock = holdingLmb && miningBlockPos != null
                    && miningTicksOnBlock >= 2 && miningTicksOnBlock <= 165;
            int stuckLimit = steadyMiningSameBlock ? 185 : 75;
            if (legStuckTicks > stuckLimit) {
                legStuckTicks = 0;
                if (!legStuckNavAttempted && activeTargetPos != null && remDist > 1.5) {
                    legStuckNavAttempted = true;
                    releaseLmb(mc);
                    releaseMoveKeys(mc);
                    navigateToBlock(mc, player, level, activeTargetPos);
                    return;
                }
                finishCurrentLeg(mc, player, level, b);
                return;
            }
        }

        // 3. Natural multi-tier human breaks (short breaths + medium 1.2-3.7s rests + occasional 8-21s macro breaks!)
        if (cfg.pauseChance > 0.02f && along > 1.5 && remDist > 1.8 && player.onGround() && !player.isInWater()) {
            double paceMult = HumanRhythmEngine.getPaceMultiplier() * sessionPaceScale;
            if (blocksBrokenInRun >= nextMacroBreakAtBlocks) {
                nextMacroBreakAtBlocks = blocksBrokenInRun + (int) Math.round(randomRange(1100, 2200) / Math.max(0.7, paceMult));
                nextLongBreakAtBlocks = blocksBrokenInRun + (int) Math.round(randomRange(260, 520) / Math.max(0.7, paceMult));
                nextPauseAtBlocks = blocksBrokenInRun + randomRange(50, 120);
                releaseLmb(mc);
                pauseMoveReleaseTicks = randomRange(1, 3);
                pauseTicks = (int) Math.round(randomRange(160, 420) * paceMult);
                HumanRhythmEngine.recordRestTicks(pauseTicks);
                return;
            }
            if (blocksBrokenInRun >= nextLongBreakAtBlocks) {
                nextLongBreakAtBlocks = blocksBrokenInRun + (int) Math.round(randomRange(260, 520) / Math.max(0.7, paceMult));
                nextPauseAtBlocks = blocksBrokenInRun + randomRange(45, 110);
                releaseLmb(mc);
                pauseMoveReleaseTicks = randomRange(1, 2); // stagger W release 1-2 ticks after LMB!
                pauseTicks = (int) Math.round(HumanRhythmEngine.exGaussianTicks(42.0, 11.0, 14.0, 24, 85) * paceMult);
                HumanRhythmEngine.recordRestTicks(pauseTicks);
                return;
            }
            if (blocksBrokenInRun >= nextPauseAtBlocks) {
                nextPauseAtBlocks = blocksBrokenInRun + (int) Math.round(randomRange(45, 110) / Math.max(0.7, paceMult));
                releaseLmb(mc);
                if (RNG.nextDouble() < 0.34) {
                    pauseMoveReleaseTicks = randomRange(1, 2);
                    pauseTicks = HumanRhythmEngine.exGaussianTicks(10.0, 3.0, 4.0, 5, 22);
                } else {
                    pauseTicks = HumanRhythmEngine.exGaussianTicks(2.2, 0.7, 0.9, 1, 5);
                }
                return;
            }
        }

        // 4. Slow natural Gaussian camera drift refresh (keeps ~55% of ticks completely dead-still!)
        if (localTick >= nextDriftChangeTick) {
            nextDriftChangeTick = (int) (localTick + HumanRhythmEngine.exGaussianTicks(26.0, 7.5, 9.5, 14, 58));
            yawDriftDeg = (float) sampleGaussianClamped(sessionYawBias, 1.15, -3.4, 3.4);
            pitchDriftDeg = (float) sampleGaussianClamped(0.0, 0.95, -2.3, 2.3);
            laneCrossBias = sampleGaussianClamped(0.0, 0.065, -0.14, 0.14);
        }

        // 5. Inspect the ACTUAL lane coordinates ahead (check curIdx first so head/feet overhangs right at our face are never skipped!)
        int curClamped = Mth.clamp(curIdx, 0, activeLeg.length());
        int next1 = Math.min(activeLeg.length(), Math.max(0, curIdx + 1));
        int next2 = Math.min(activeLeg.length(), Math.max(0, curIdx + 2));
        BlockPos immediateBlock = findImmediateLaneBlock(level, b, activeLeg, player, curClamped, next1, activeFloorY, activeTopY);
        boolean blockedFeetRightHere = isLaneCellDiggable(level, b, activeLeg, curClamped, activeFloorY)
                || isLaneCellDiggable(level, b, activeLeg, next1, activeFloorY);
        boolean blockedHeadRightHere = activeTopY > activeFloorY
                && (isLaneCellDiggable(level, b, activeLeg, curClamped, activeFloorY + 1)
                || isLaneCellDiggable(level, b, activeLeg, next1, activeFloorY + 1));
        boolean hasFeetNext = blockedFeetRightHere || isLaneCellDiggable(level, b, activeLeg, next2, activeFloorY);
        boolean hasHeadNext = blockedHeadRightHere
                || (activeTopY > activeFloorY && isLaneCellDiggable(level, b, activeLeg, next2, activeFloorY + 1));

        boolean inShallowDip = player.getBlockY() == activeFloorY - 1;
        if (!inShallowDip) {
            potholeHopCooldown = 0;
            potholeHopFailCount = 0;
            potholeLastHopPos = null;
            dipAimBlockPos = null;
            dipAimPoint = null;
        } else if (potholeHopCooldown > 0) {
            potholeHopCooldown--;
        }

        float wantedPitch;
        if (inShallowDip) {
            if (!hasFeetNext && !hasHeadNext) {
                caveAirTicks++;
                wantedPitch = Mth.clamp(6.0f + pitchDriftDeg, -2.0f, 14.0f);
            } else {
                caveAirTicks = 0;
                if (hasHeadNext) {
                    // Standing 1 block lower (eyes at activeFloorY + 0.62): pitch up to break activeFloorY+1 FIRST so we never duck under overhangs!
                    wantedPitch = Mth.clamp(-18.0f + pitchDriftDeg, -27.0f, -8.0f);
                } else {
                    // Only activeFloorY remains ahead: aim level so we mine activeFloorY instead of the forbidden activeFloorY-1 dip wall!
                    wantedPitch = Mth.clamp(4.0f + pitchDriftDeg, -3.0f, 11.0f);
                }
            }
        } else if (!hasFeetNext && !hasHeadNext) {
            caveAirTicks++;
            wantedPitch = Mth.clamp(19.0f + pitchDriftDeg, 13.0f, 26.0f);
        } else {
            caveAirTicks = 0;
            if (hasFeetNext && !hasHeadNext) {
                wantedPitch = Mth.clamp(Math.max(legBasePitch, 35.0f) + pitchDriftDeg, 31.0f, 42.0f);
            } else if (!hasFeetNext) {
                wantedPitch = Mth.clamp(Math.min(legBasePitch, 21.0f) + pitchDriftDeg, 13.0f, 26.0f);
            } else if (cfg.dig3x3Mode && activeTopY > activeFloorY) {
                // In 3x3 pickaxe mode, aim slightly higher at floorY+1 center so the 3x3 blast never cuts out our floor!
                wantedPitch = Mth.clamp(21.5f + pitchDriftDeg, 16.0f, 27.5f);
            } else {
                // Both feet + head blocks ahead — hold steady ~28..36° seam pitch!
                wantedPitch = Mth.clamp(legBasePitch + pitchDriftDeg, 26.5f, 38.0f);
            }
        }

        // Gentle centerline steering with natural deadband & per-leg gain (crossErr > 0 = RIGHT -> steer LEFT)
        double rawCrossErr = signedCrossTrackError(player.getX(), player.getZ(), activeLeg);
        double crossErr = rawCrossErr - laneCrossBias;
        double effectiveCrossErr = Math.abs(crossErr) < 0.08 ? 0.0 : crossErr;
        float steerYaw = (float) Mth.clamp(-effectiveCrossErr * legSteerGain, -11.0, 11.0);
        // Subtle ambient glance ONLY while walking across cleared open air (never interrupts active circle digging!)
        if (!hasFeetNext && !hasHeadNext && !inShallowDip && caveAirTicks > 8 && remDist > 3.5) {
            if (laneGlanceTicks > 0) {
                laneGlanceTicks--;
            } else if (laneGlanceCooldown > 0) {
                laneGlanceCooldown--;
            } else if (RNG.nextDouble() < 0.06) {
                laneGlanceTicks = randomRange(7, 15);
                laneGlanceCooldown = randomRange(45, 110);
                laneGlanceYawOff = (float) sampleGaussianClamped(0.0, 11.0, -24.0, 24.0);
                laneGlancePitchOff = (float) sampleGaussianClamped(-3.0, 5.5, -14.0, 10.0);
            }
        } else {
            laneGlanceTicks = 0;
            if (laneGlanceCooldown > 0) laneGlanceCooldown--;
        }
        float desiredYaw = activeLeg.cardinalYaw() + yawDriftDeg + steerYaw + (laneGlanceTicks > 0 ? laneGlanceYawOff : 0.0f);
        if (laneGlanceTicks > 0) {
            wantedPitch = Mth.clamp(wantedPitch + laneGlancePitchOff, -12.0f, 44.0f);
        }
        boolean forceImmediateAim = false;

        boolean blockedByUnbreakable = isSkippedOrUnbreakableBlockingAhead(level, player, activeLeg);
        boolean reachablePastUnbreakable = blockedByUnbreakable && activeTargetPos != null
                && player.getEyePosition().distanceTo(Vec3.atCenterOf(activeTargetPos)) <= ReachCheck.getPlaceReach(4.2);

        // Check for breakable environmental block hazards directly ahead (fire, cobweb, powder snow, cactus,
        // sweet berry bush, campfire, pointed dripstone) — clear them from safe range BEFORE walking into them!
        BlockPos clearableHazardAhead = findBreakableHazardAhead(level, b, player, activeLeg);

        // Shallow 1-block dip physics check: detect overhead overhangs and real AABB jump-envelope blockers
        // (including adjacent-column shoulder overhangs!) BEFORE trying to walk under them or hop out!
        boolean stepUpBlockAhead = inShallowDip && !HumanNavigator.isPassableBlock(level, aheadCellCheck);
        boolean dipJumpClear = !stepUpBlockAhead
                || hasClearJumpEnvelope(level, player, activeLeg.dirX() * 0.55, activeLeg.dirZ() * 0.55);
        boolean dipNeedCenterForHop = false;
        BlockPos dipBlockingBlock = null;
        boolean pauseWForDipOverhang = false;
        if (inShallowDip) {
            if (activeTopY > activeFloorY && isLaneCellDiggable(level, b, activeLeg, curClamped, activeFloorY + 1)) {
                dipBlockingBlock = new BlockPos(
                        activeLeg.startX() + activeLeg.dirX() * curClamped,
                        activeFloorY + 1,
                        activeLeg.startZ() + activeLeg.dirZ() * curClamped);
                pauseWForDipOverhang = true;
            }
            if (dipBlockingBlock == null && stepUpBlockAhead && !dipJumpClear) {
                if (Math.abs(rawCrossErr) > 0.14 && wouldCenteredLaneJumpBeClear(level, player, activeLeg)) {
                    dipNeedCenterForHop = true;
                } else {
                    dipBlockingBlock = findJumpCeilingBlocker(level, b, player, activeLeg);
                    if (dipBlockingBlock != null) {
                        pauseWForDipOverhang = true;
                    }
                }
            }
            if (dipBlockingBlock == null && activeTopY > activeFloorY
                    && isLaneCellDiggable(level, b, activeLeg, next1, activeFloorY + 1)) {
                BlockPos nextHead = new BlockPos(
                        activeLeg.startX() + activeLeg.dirX() * next1,
                        activeFloorY + 1,
                        activeLeg.startZ() + activeLeg.dirZ() * next1);
                if (distanceToStepFace(player, nextHead, activeLeg.dirX(), activeLeg.dirZ()) <= 0.70) {
                    dipBlockingBlock = nextHead;
                    pauseWForDipOverhang = true;
                }
            }
        }
        if (dipBlockingBlock == null) {
            dipAimBlockPos = null;
            dipAimPoint = null;
        }

        // If drifted off-lane (>0.48 blocks) and the lane cell directly beside us is solid, clear it so strafe can re-enter!
        int sideStepIdx = Mth.clamp(curIdx, 0, activeLeg.length());
        boolean sideFeetSolid = Math.abs(rawCrossErr) > 0.48 && isLaneCellDiggable(level, b, activeLeg, sideStepIdx, activeFloorY);
        boolean sideHeadSolid = Math.abs(rawCrossErr) > 0.48 && activeTopY > activeFloorY
                && isLaneCellDiggable(level, b, activeLeg, sideStepIdx, activeFloorY + 1);

        // If pressed right against our lane's next block (or clearing a hazard / dip overhang / aiming past an unbreakable block)
        // and crosshair isn't hitting a valid target, steer onto an organic off-center point on that block (never exact 0.500 center)!
        BlockPos chosenOverridePos = null;
        if (clearableHazardAhead != null) {
            chosenOverridePos = clearableHazardAhead;
            Vec3 pt = getLaneOverrideAimPoint(chosenOverridePos, 0.16);
            float[] ang = computeAngles(player.getEyePosition(), pt);
            desiredYaw = ang[0];
            wantedPitch = Mth.clamp(ang[1], -60.0f, 68.0f);
            forceImmediateAim = true;
        } else if (dipBlockingBlock != null) {
            if (!dipBlockingBlock.equals(dipAimBlockPos) || dipAimPoint == null) {
                dipAimBlockPos = dipBlockingBlock.immutable();
                dipAimPoint = sampleOffsetBlockPoint(dipBlockingBlock, 0.18);
            }
            Vec3 eye = player.getEyePosition();
            double horiz = Math.hypot(dipAimPoint.x - eye.x, dipAimPoint.z - eye.z);
            float[] ang = computeAngles(eye, dipAimPoint);
            desiredYaw = horiz < 0.10 ? player.getYRot() : ang[0];
            wantedPitch = Mth.clamp(ang[1], -88.5f, 65.0f);
            forceImmediateAim = true;
        } else if (reachablePastUnbreakable && !isLiveCrosshairSafeToBreak(mc, player, level)) {
            chosenOverridePos = activeTargetPos;
            Vec3 pt = getLaneOverrideAimPoint(chosenOverridePos, 0.16);
            float[] ang = computeAngles(player.getEyePosition(), pt);
            desiredYaw = ang[0];
            wantedPitch = Mth.clamp(ang[1], -60.0f, 65.0f);
            forceImmediateAim = true;
        } else if ((sideFeetSolid || sideHeadSolid) && !isLiveCrosshairSafeToBreak(mc, player, level)) {
            int aimY = sideHeadSolid ? (activeFloorY + 1) : activeFloorY;
            BlockPos sideBlk = new BlockPos(
                    activeLeg.startX() + activeLeg.dirX() * sideStepIdx,
                    aimY,
                    activeLeg.startZ() + activeLeg.dirZ() * sideStepIdx);
            if (isInsideBounds(b, sideBlk) && needsExcavation(level, sideBlk, level.getBlockState(sideBlk))) {
                chosenOverridePos = sideBlk;
                Vec3 pt = getLaneOverrideAimPoint(chosenOverridePos, 0.16);
                float[] ang = computeAngles(player.getEyePosition(), pt);
                desiredYaw = ang[0];
                wantedPitch = Mth.clamp(ang[1], 6.0f, 56.0f);
                forceImmediateAim = true;
            }
        } else if (immediateBlock != null && !isLiveCrosshairSafeToBreak(mc, player, level)) {
            chosenOverridePos = immediateBlock;
            Vec3 eye = player.getEyePosition();
            Vec3 tgt = getLaneOverrideAimPoint(chosenOverridePos, 0.16);
            double horiz = Math.hypot(tgt.x - eye.x, tgt.z - eye.z);
            float[] ang = computeAngles(eye, tgt);
            desiredYaw = horiz < 0.10 ? player.getYRot() : ang[0];
            wantedPitch = Mth.clamp(ang[1], -88.5f, 65.0f);
            forceImmediateAim = true;
        }
        if (chosenOverridePos == null) {
            laneOverrideAimPos = null;
            laneOverrideAimPoint = null;
        }
        currentTargetPitch = forceImmediateAim ? wantedPitch : Mth.lerp(0.24f, currentTargetPitch, wantedPitch);

        float dYaw = Mth.wrapDegrees(desiredYaw - player.getYRot());
        float dPitch = currentTargetPitch - player.getXRot();

        // 2-phase human mouse rhythm calibrated to real recording with non-exponential bell-curved steering:
        // smooth 2-5 tick micro-glides interleaved with skewed 1-12 tick dead-still mouse stretches!
        boolean bigErr = forceImmediateAim || Math.abs(dYaw) > 3.2f || Math.abs(dPitch) > 3.2f;
        if (bigErr) {
            float maxPitchStep = (dipBlockingBlock != null && Math.abs(dPitch) > 15.0f) ? 9.5f : 5.6f;
            HumanLookController.steerSmooth(player, desiredYaw, currentTargetPitch, 7.2f, maxPitchStep);
            microGlideTicks = 0;
        } else if (microGlideTicks > 0) {
            microGlideTicks--;
            float targetY = (microGlideAxisMode == 2) ? player.getYRot() : desiredYaw;
            float targetP = (microGlideAxisMode == 1) ? player.getXRot() : currentTargetPitch;
            if (Math.abs(Mth.wrapDegrees(targetY - player.getYRot())) >= 0.08f
                    || Math.abs(targetP - player.getXRot()) >= 0.08f) {
                HumanLookController.steerSmooth(player, targetY, targetP, 2.5f, 1.9f);
            }
            if (microGlideTicks == 0) {
                tickStillCooldown = sampleStillMouseRunTicks();
            }
        } else if (tickStillCooldown > 0) {
            tickStillCooldown--;
        } else if (Math.abs(dYaw) >= 0.28f || Math.abs(dPitch) >= 0.30f) {
            // Wake from dead-still rest into a smooth 2-5 tick micro-glide!
            microGlideTicks = sampleMicroGlideTicks();
            double axRoll = RNG.nextDouble();
            microGlideAxisMode = axRoll < 0.75 ? 0 : (axRoll < 0.85 ? 1 : 2);
            float targetY = (microGlideAxisMode == 2) ? player.getYRot() : desiredYaw;
            float targetP = (microGlideAxisMode == 1) ? player.getXRot() : currentTargetPitch;
            HumanLookController.steerSmooth(player, targetY, targetP, 2.4f, 1.8f);
            microGlideTicks = Math.max(0, microGlideTicks - 1);
            if (microGlideTicks == 0) {
                tickStillCooldown = sampleStillMouseRunTicks();
            }
        }

        // 7. Continuous safe W movement (if blocked by a failed/unbreakable block, mine past it or step around!)
        if (blockedByUnbreakable && !reachablePastUnbreakable) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            if (activeTargetPos != null) {
                navigateToBlock(mc, player, level, activeTargetPos);
            } else {
                finishCurrentLeg(mc, player, level, b);
            }
            return;
        }

        // Check overhead falling gravel/sand/dripstone directly above the step we're about to walk into:
        // ease W briefly while the column collapses so we never walk straight under falling gravel into suffocation!
        boolean overheadGravelCollapse = hasOverheadFallingHazard(level, player, activeLeg);
        if (overheadGravelCollapse) {
            gravelWaitTicks++;
        } else {
            gravelWaitTicks = 0;
        }
        boolean pauseForOverheadGravel = overheadGravelCollapse && gravelWaitTicks <= 12;

        boolean safeForward = clearableHazardAhead == null
                && !blockedByUnbreakable
                && !pauseForOverheadGravel
                && isSafeStepAhead(level, player, activeLeg.dirX(), activeLeg.dirZ());
        boolean ledgeNear = isNearDeepDrop(level, player, activeLeg.dirX(), activeLeg.dirZ());
        boolean magmaFloor = isStandingOnOrSteppingOntoMagma(level, player, activeLeg.dirX(), activeLeg.dirZ());
        // If a step-up out of a 1-block dip is blocked by a non-diggable ceiling (outside bounds / bedrock / unbreakable)
        // OR two real jump attempts from this same spot failed to climb -> NEVER spam jump! Route around cleanly!
        if (stepUpBlockAhead && dipBlockingBlock == null && !dipNeedCenterForHop
                && (!dipJumpClear || potholeHopFailCount >= 2)) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            potholeHopFailCount = 0;
            potholeLastHopPos = null;
            if (!legStuckNavAttempted && activeTargetPos != null) {
                legStuckNavAttempted = true;
                navigateToBlock(mc, player, level, activeTargetPos);
            } else {
                finishCurrentLeg(mc, player, level, b);
            }
            return;
        }

        // Physics-exact, human-paced pothole hop: ONLY press jump when full 0.6x1.8 AABB headroom + landing space are clear,
        // player is actually at the step edge with W active, and cooldown prevents jump-spamming!
        boolean willHoldW = safeForward && !pauseWForDipOverhang && !dipNeedCenterForHop
                && (laneRecoverStrafeDir == 0 ? cornerWResumeTicks <= 0 : Math.abs(rawCrossErr) <= legPauseWErr);
        double gapToStep = stepUpBlockAhead
                ? distanceToStepFace(player, aheadCellCheck, activeLeg.dirX(), activeLeg.dirZ())
                : 99.0;
        boolean hopOutOfPothole = stepUpBlockAhead
                && dipJumpClear
                && dipBlockingBlock == null
                && !pauseWForDipOverhang
                && !dipNeedCenterForHop
                && willHoldW
                && player.onGround()
                && potholeHopCooldown <= 0
                && potholeHopFailCount < 2
                && (player.horizontalCollision || gapToStep <= 0.34);
        if (hopOutOfPothole) {
            potholeHopCooldown = randomRange(6, 10);
            potholeJumpHoldTicks = randomRange(2, 4);
            BlockPos curPos = player.blockPosition();
            if (curPos.equals(potholeLastHopPos)) {
                potholeHopFailCount++;
            } else {
                potholeLastHopPos = curPos.immutable();
                potholeHopFailCount = 1;
            }
        }
        if (potholeJumpHoldTicks > 0) {
            potholeJumpHoldTicks--;
        }
        if (sprintJumpHoldTicks > 0) {
            sprintJumpHoldTicks--;
        }

        if (safeForward) {
            mc.options.keyDown.setDown(false);
            boolean wantSneak = ledgeNear || magmaFloor;
            if (wantSneak && minSneakHoldTicks <= 0) {
                minSneakHoldTicks = randomRange(3, 5);
            }
            boolean holdSneakNow = wantSneak || minSneakHoldTicks > 0;
            boolean sprintEmptyLane = caveAirTicks > legSprintCaveTrigger && remDist > legSprintMinDist
                    && !holdSneakNow && !inShallowDip && !pauseWForDipOverhang && !dipNeedCenterForHop
                    && laneRecoverStrafeDir == 0 && !holdingLmb
                    && player.getFoodData().getFoodLevel() > 6
                    && !HumanNavigator.isStandingOnSlipperyFloor(level, player);
            if (sprintEmptyLane && remDist > 6.6 && player.onGround() && !player.isInWater()
                    && sprintJumpCooldownTicks <= 0 && sprintJumpHoldTicks <= 0
                    && hasClearJumpEnvelope(level, player, activeLeg.dirX() * 0.85, activeLeg.dirZ() * 0.85)
                    && isSafeVectorAhead(level, player, activeLeg.dirX() * 2.0, activeLeg.dirZ() * 2.0)
                    && RNG.nextDouble() < 0.24 * sessionSprintPref) {
                sprintJumpHoldTicks = randomRange(2, 4);
                sprintJumpCooldownTicks = randomRange(12, 22);
            }
            mc.options.keySprint.setDown(sprintEmptyLane);
            mc.options.keyShift.setDown(holdSneakNow);
            mc.options.keyJump.setDown((player.isInWater() && player.isUnderWater())
                    || hopOutOfPothole || potholeJumpHoldTicks > 0 || sprintJumpHoldTicks > 0);

            if (dipNeedCenterForHop) {
                // Shoulder is clipping an adjacent column's overhang while lane centerline is clear -> sidestep cleanly onto center first!
                mc.options.keyUp.setDown(false);
                mc.options.keyLeft.setDown(rawCrossErr > 0.10);
                mc.options.keyRight.setDown(rawCrossErr < -0.10);
            } else if (pauseWForDipOverhang) {
                // Pause forward walk while clearing an activeFloorY+1 overhang from inside the 1-block dip
                mc.options.keyUp.setDown(false);
                mc.options.keyLeft.setDown(false);
                mc.options.keyRight.setDown(false);
            } else {
                // Schmitt-trigger hysteresis on lane-recovery strafe with per-leg thresholds
                if (laneRecoverStrafeDir == 0 && Math.abs(rawCrossErr) > legStrafeOnErr) {
                    laneRecoverStrafeDir = rawCrossErr > 0 ? -1 : 1;
                } else if (laneRecoverStrafeDir != 0) {
                    boolean recentered = (laneRecoverStrafeDir < 0 && rawCrossErr < legStrafeOffErr)
                            || (laneRecoverStrafeDir > 0 && rawCrossErr > -legStrafeOffErr);
                    if (recentered) {
                        laneRecoverStrafeDir = 0;
                    }
                }

                if (laneRecoverStrafeDir != 0) {
                    mc.options.keyLeft.setDown(laneRecoverStrafeDir < 0);
                    mc.options.keyRight.setDown(laneRecoverStrafeDir > 0);
                    mc.options.keyUp.setDown(Math.abs(rawCrossErr) <= legPauseWErr);
                } else {
                    if (cornerWResumeTicks > 0) {
                        cornerWResumeTicks--;
                        mc.options.keyUp.setDown(false);
                    } else {
                        mc.options.keyUp.setDown(true);
                    }
                    if (strafeNudgeTicks > 0) {
                        strafeNudgeTicks--;
                        mc.options.keyLeft.setDown(strafeNudgeDir < 0);
                        mc.options.keyRight.setDown(strafeNudgeDir > 0);
                    } else {
                        mc.options.keyLeft.setDown(false);
                        mc.options.keyRight.setDown(false);
                    }
                }
            }
        } else {
            laneRecoverStrafeDir = 0;
            releaseMoveKeys(mc);
            if (ledgeNear || magmaFloor) {
                mc.options.keyShift.setDown(true);
                sneakHoldTicks = randomRange(3, 6);
                minSneakHoldTicks = sneakHoldTicks;
            }
        }

        // 8. Select best tool cleanly (ignore 1-block fast stray dirt/gravel patches just like a real player!)
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            BlockState hs = level.getBlockState(hp);
            boolean clearingHazard = clearableHazardAhead != null && hp.equals(clearableHazardAhead);
            if (clearingHazard || (isSafeLayerBreakPos(b, hp, hs) && needsExcavation(level, hp, hs))) {
                Inventory inv = player.getInventory();
                boolean fastStrayBlock = !hs.requiresCorrectToolForDrops()
                        && hs.getDestroyProgress(player, level, hp) >= 0.25f
                        && !hasMatchingToolBlockAhead(level, hp, activeLeg, hs);
                if (!fastStrayBlock && !player.hasInfiniteMaterials() && (localTick - lastBagToolSwapTick) >= 24L) {
                    Item bagTool = SurvivalSupplyManager.findBetterToolInBag(level, hp, inv, hs);
                    if (bagTool != null && SurvivalSupplyManager.tryStartBagSwap(mc, bagTool)) {
                        lastBagToolSwapTick = localTick;
                        releaseLmb(mc);
                        releaseMoveKeys(mc);
                        statusText = "FETCHING TOOL";
                        return;
                    }
                }
                int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, hp, inv, hs);
                int curSlot = inv.getSelectedSlot();
                if (!fastStrayBlock && bestSlot != curSlot && !XpBottleRepairController.isToolCriticallyLow(inv.getItem(bestSlot))) {
                    if (!hs.requiresCorrectToolForDrops() && wrongToolHoldTicks < wrongToolSwapThreshold) {
                        wrongToolHoldTicks++;
                    } else {
                        wrongToolHoldTicks = 0;
                        wrongToolSwapThreshold = HumanRhythmEngine.exGaussianTicks(3.0, 1.0, 1.4, 2, 7);
                        releaseLmb(mc);
                        pendingToolSlot = bestSlot;
                        return;
                    }
                } else {
                    wrongToolHoldTicks = 0;
                }
            }
        }

        // 9. Hold LMB continuously whenever crosshair is safe inside our active layer
        //    (avoid initial click on the exact same tick a large >8 deg camera swing just queued, so click matches post-aim raycast!)
        boolean safeAttack = isLiveCrosshairSafeToBreak(mc, player, level)
                || (clearableHazardAhead != null && mc.hitResult instanceof BlockHitResult hbhr
                && hbhr.getType() == HitResult.Type.BLOCK && hbhr.getBlockPos().equals(clearableHazardAhead)
                && ReachCheck.isLiveHitWithinReach(player, level, hbhr, true));
        boolean largeFreshSwing = bigErr && !holdingLmb && (Math.abs(dYaw) > 8.0f || Math.abs(dPitch) > 8.0f);
        boolean crossingOpenCave = !hasFeetNext && !hasHeadNext && safeForward && activeTargetPos != null;
        if (safeAttack && !largeFreshSwing) {
            lmbAirGraceTicks = randomRange(1, 2);
            pressLmb(mc);
            trackActiveMiningBlock(mc, player, level);
            statusText = clearableHazardAhead != null ? "CLEARING HAZARD"
                    : (caveAirTicks > 4 ? "CROSSING CAVE" : "MINING LANE");
        } else if (mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS) {
            if (activeTargetPos != null && holdingLmb && (!crossingOpenCave || lmbAirGraceTicks > 0)) {
                if (crossingOpenCave && lmbAirGraceTicks > 0) lmbAirGraceTicks--;
                pressLmb(mc);
            } else {
                lmbAirGraceTicks = 0;
                releaseLmb(mc);
            }
            if (crossingOpenCave) statusText = "CROSSING CAVE";
        } else {
            lmbAirGraceTicks = 0;
            releaseLmb(mc);
            if (crossingOpenCave) statusText = "CROSSING CAVE";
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
        double distToPrevCorner = prevLeg == null ? 999.0
                : Math.hypot(player.getX() - (prevLeg.endX() + 0.5), player.getZ() - (prevLeg.endZ() + 0.5));
        boolean seamless = !skippedEmptyLeg && prevLeg != null
                && distToPrevCorner <= 1.85
                && Math.abs(nextLeg.startX() - (prevLeg.endX() + nextLeg.dirX())) <= 1
                && Math.abs(nextLeg.startZ() - (prevLeg.endZ() + nextLeg.dirZ())) <= 1;
        beginLeg(mc, player, level, nextLeg, seamless, false);
    }

    // ---------------- State: DROP_LAYER (steep 86-89.5 deg corner drop + mid-fall spiral launch) ----------------

    private static void beginDropLayer(Minecraft mc, LocalPlayer player, int cx, int cz,
                                       int targetFloorY, int targetTopY) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        dropCornerX = cx;
        dropCornerZ = cz;
        dropTargetFloorY = targetFloorY;
        dropTargetTopY = targetTopY;
        dropTicks = 0;
        dropLiftStarted = false;
        // Natural human downward gaze (Gaussian centered at 85.2 deg — guaranteed underfoot when centered)
        dropLookPitch = (float) sampleGaussianClamped(85.2, 1.35, 82.2, 88.2);
        dropLookYaw = player.getYRot() + (float) sampleGaussianClamped(0.0, 9.0, -20.0, 20.0);
        dropStartDelayTicks = HumanRhythmEngine.exGaussianTicks(2.2, 0.7, 0.9, 1, 5);
        dropLiftMidAir = RNG.nextDouble() < 0.52;
        dropLiftHeight = sampleGaussianClamped(0.55, 0.11, 0.34, 0.79);
        state = State.DROP_LAYER;
        statusText = "DROPPING LAYER";
        startCornerTurn(player, dropLookYaw, dropLookPitch, State.DROP_LAYER, false, false, false);
    }

    private static void tickDropLayer(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        dropTicks++;
        releaseMoveKeys(mc);

        BlockPos feet = player.blockPosition();
        BlockPos below = feet.below();

        // Safety abort if visible lava suddenly appears below
        if (HumanNavigator.isUnsafeFluid(level, below) || hasDirectFaceLava(level, below)) {
            releaseLmb(mc);
            skippedUntilTick.put(below, localTick + 200L);
            state = State.PLAN_LAYER;
            return;
        }

        // Done dropping once player reaches (or is falling into the varied lift window of) dropTargetFloorY!
        boolean reachedFloor = (player.getBlockY() <= dropTargetFloorY && player.onGround())
                || (dropLiftMidAir && player.getY() <= dropTargetFloorY + dropLiftHeight && !player.onGround()
                    && player.getDeltaMovement().y < -0.05);
        if (reachedFloor) {
            releaseLmb(mc);
            if (!dropLiftStarted) {
                dropLiftStarted = true;
                if (!dropLiftMidAir && RNG.nextDouble() < 0.65) {
                    pauseTicks = randomRange(2, 5);
                }
                int[] b = getDigBounds();
                if (b != null) {
                    int startCorner = pickNearestCornerIndex(b, dropCornerX + 0.5, dropCornerZ + 0.5);
                    launchSpiralForBand(mc, player, level, b, dropTargetFloorY, dropTargetTopY,
                            startCorner, cfg.dig3x3Mode, true);
                    return;
                }
            }
            state = State.PLAN_LAYER;
            return;
        }

        if (dropTicks > 85) {
            releaseLmb(mc);
            state = State.PLAN_LAYER;
            return;
        }

        // Gentle bell-curve correction only if significantly off downward gaze (no raw geometric lerp!)
        float dPitch = dropLookPitch - player.getXRot();
        if (Math.abs(dPitch) > 3.8f) {
            HumanLookController.steerSmooth(player, dropLookYaw, dropLookPitch, 2.2f, 4.5f);
        }

        if (dropStartDelayTicks > 0) {
            dropStartDelayTicks--;
            return;
        }

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            int[] b = getDigBounds();
            BlockState hs = level.getBlockState(hp);
            if (b != null && isInsideBounds(b, hp) && needsExcavation(level, hp, hs)
                    && hp.getX() == feet.getX() && hp.getZ() == feet.getZ()
                    && hp.getY() >= dropTargetFloorY
                    && !isLavaVisiblyDetectable(level, hp.below())
                    && !hasDirectFaceLava(level, hp.below())) {
                int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, hp, player.getInventory(), hs);
                if (bestSlot != player.getInventory().getSelectedSlot()
                        && !XpBottleRepairController.isToolCriticallyLow(player.getInventory().getItem(bestSlot))) {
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
        retryAimPoint = sampleOffsetBlockPoint(retryTargetPos, 0.20);
        retryTicks = 0;
        retryReactTicks = HumanRhythmEngine.exGaussianTicks(2.2, 0.8, 0.9, 1, 5);
        retryVerifyBrokenTicks = 0;
        retryVerifyTargetTicks = randomRange(5, 9);
        activeTargetPos = retryTargetPos;
        state = State.RETRY_DEFERRED;
        statusText = isRetry ? "RETRYING BLOCK" : "CLEANUP BLOCK";
        double dist = player.getEyePosition().distanceTo(retryAimPoint);
        if (dist > ReachCheck.getPlaceReach(4.2)) {
            navigateToBlock(mc, player, level, retryTargetPos);
        } else {
            HumanLookController.aimAt(retryAimPoint, 0.26 + RNG.nextDouble() * 0.12);
        }
    }

    private static void tickRetryDeferred(Minecraft mc, LocalPlayer player, ClientLevel level) {
        retryTicks++;
        releaseMoveKeys(mc);

        if (retryTargetPos == null || retryTicks > 95 || !level.isLoaded(retryTargetPos)) {
            finishRetry(mc);
            return;
        }

        BlockState st = level.getBlockState(retryTargetPos);
        if (!needsExcavation(level, retryTargetPos, st)) {
            releaseLmb(mc);
            if (++retryVerifyBrokenTicks >= retryVerifyTargetTicks) {
                failedBreakAttempts.remove(retryTargetPos);
                deferredAtBlockCount.remove(retryTargetPos);
                finishRetry(mc);
            }
            return;
        }
        retryVerifyBrokenTicks = 0;

        Vec3 aimPt = retryAimPoint != null ? retryAimPoint : sampleOffsetBlockPoint(retryTargetPos, 0.20);
        double dist = player.getEyePosition().distanceTo(aimPt);
        if (dist > ReachCheck.getPlaceReach(4.3)) {
            releaseLmb(mc);
            navigateToBlock(mc, player, level, retryTargetPos);
            return;
        }

        int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, retryTargetPos, player.getInventory(), st);
        if (bestSlot != player.getInventory().getSelectedSlot()
                && !XpBottleRepairController.isToolCriticallyLow(player.getInventory().getItem(bestSlot))) {
            releaseLmb(mc);
            pendingToolSlot = bestSlot;
            return;
        }

        if (!HumanLookController.isActive()) {
            HumanLookController.aimAt(aimPt, 0.26 + RNG.nextDouble() * 0.12);
        }
        HumanLookController.tick(player);

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(retryTargetPos)
                && ReachCheck.isLiveHitWithinReach(player, level, bhr, true)) {
            if (retryReactTicks > 0) {
                retryReactTicks--;
                return;
            }
            pressLmb(mc);
            trackActiveMiningBlock(mc, player, level);
        } else {
            releaseLmb(mc);
        }
    }

    private static void finishRetry(Minecraft mc) {
        releaseLmb(mc);
        HumanLookController.clear();
        retryTargetPos = null;
        retryAimPoint = null;
        retryTicks = 0;
        retryReactTicks = 0;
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
        // Detector 1: Block broke client-side, then snapped back solid from the server!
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
                if (age >= snapbackCheckAgeTicks && level.isLoaded(p)) {
                    BlockState st = level.getBlockState(p);
                    if (!st.isAir() && !st.canBeReplaced() && needsExcavation(level, p, st)) {
                        it.remove();
                        snapbackCheckAgeTicks = randomRange(2, 4);
                        onBlockBreakFailed(mc, player, level, p);
                        return true;
                    }
                }
            }
        }

        // Detector 2: Currently mining a block and either server restored it OR we've hammered far past break time!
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
                failThreshold = 6;
            } else {
                int estTicks = Math.max(1, (int) Math.ceil(1.0 / prog));
                failThreshold = Math.min(200, Math.max(24, (int) Math.ceil(estTicks * 2.2) + 12));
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
                finishRetry(mc);
            }
            return;
        }

        // First failure: defer it, move straight onto the next block(s), and come back to retry it later!
        deferredRetryQueue.add(pos.immutable());
        deferredAtBlockCount.put(pos.immutable(), blocksBrokenInRun);
        retryGoBackAfterBlocks = randomRange(1, 4);
        skippedUntilTick.put(pos.immutable(), localTick + randomRange(28, 55));

        if (state == State.DROP_LAYER) {
            state = State.PLAN_LAYER;
        } else if (state == State.RETRY_DEFERRED) {
            finishRetry(mc);
        } else if (state == State.STRAIGHT_LANE && activeLeg != null) {
            int[] b = getDigBounds();
            BlockPos nextBlk = findNextBlockOnLeg(level, activeLeg, player);
            if (isSkippedOrUnbreakableBlockingAhead(level, player, activeLeg)) {
                releaseMoveKeys(mc);
                if (nextBlk != null && player.getEyePosition().distanceTo(Vec3.atCenterOf(nextBlk)) <= ReachCheck.getPlaceReach(4.2)) {
                    // Next block past the unbreakable block is already within reach — stay in lane and keep digging!
                    activeTargetPos = nextBlk;
                } else if (nextBlk != null) {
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
        retryAimPoint = null;
        retryReactTicks = 0;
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
        BlockPos step1Cell = feet.offset(leg.dirX(), 0, leg.dirZ());
        boolean step1BlockedSolid = level.isLoaded(step1Cell)
                && !HumanNavigator.isPassableBlock(level, step1Cell);

        for (int dist = 1; dist <= 2; dist++) {
            BlockPos cell = feet.offset(leg.dirX() * dist, 0, leg.dirZ() * dist);
            BlockPos floor = cell.below();
            BlockPos head = cell.above();

            // Never bridge or patch cells past the end of this leg — let the corner turn happen cleanly!
            double cellAlong = alongProgress(cell.getX() + 0.5, cell.getZ() + 0.5, leg);
            if (cellAlong > leg.length() + 0.15) {
                continue;
            }
            boolean cellInBounds = b == null || isInsideBounds(b, cell);

            BlockPos lavaPos = findFirstLavaInColumn(level, cell, floor, head);
            if (lavaPos != null && !isSkipped(lavaPos)) {
                if (SleekConfig.get().autoPlugDigLava && plugItem != null
                        && beginPatch(mc, player, level, PatchKind.LAVA, lavaPos, plugItem)) {
                    return true;
                }
                // If lava is at dist=2 behind a solid stone block at dist=1 that doesn't directly touch lava,
                // keep mining dist=1 first instead of needlessly abandoning the leg!
                if (dist == 2 && step1BlockedSolid && !hasDirectFaceLava(level, step1Cell)
                        && !hasDirectFaceLava(level, step1Cell.above())) {
                    continue;
                }
                releaseLmb(mc);
                releaseMoveKeys(mc);
                skippedUntilTick.put(lavaPos.immutable(), localTick + 220L);
                skippedUntilTick.put(cell.immutable(), localTick + 220L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }

            if (patchCooldownTicks <= 0 && cellInBounds) {
                BlockPos waterPos = HumanNavigator.isWaterFluid(level, cell) ? cell
                        : (HumanNavigator.isWaterFluid(level, head) ? head
                        : (HumanNavigator.isWaterFluid(level, floor) ? floor : null));
                if (waterPos != null && !player.isInWater() && !isSkipped(waterPos)) {
                    if (plugItem != null && beginPatch(mc, player, level, PatchKind.WATER, waterPos, plugItem)) {
                        return true;
                    }
                    // Water at dist=2 behind solid stone at dist=1 -> mine dist=1 first so we have clear LOS to plug it!
                    if (dist == 2 && step1BlockedSolid) {
                        continue;
                    }
                    // Can't plug water (out of blocks or no anchor face) -> mark skipped and wade safely instead of aborting leg!
                    skippedUntilTick.put(waterPos.immutable(), localTick + 200L);
                    continue;
                }
            }

            // Deep floor gap (or hazardous 1-block pit, or a second stepped drop while already in a 1-block dip) directly ahead ->
            // hold Shift, turn around 180 deg, and Shift+S bridge like a real player!
            if (dist == 1 && cellInBounds && !isSkipped(floor)
                    && (isDeepHoleCell(level, cell)
                    || isHazardousFloorDipCell(level, cell)
                    || isStairDropBelowActiveFloor(level, cell))) {
                if (plugItem != null && beginBackwardBridge(mc, player, level, leg, plugItem)) {
                    return true;
                }
                releaseLmb(mc);
                releaseMoveKeys(mc);
                mc.options.keyShift.setDown(true);
                sneakHoldTicks = 5;
                skippedUntilTick.put(floor.immutable(), localTick + 160L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }

            // Non-breakable deadly block directly ahead (TNT, pressure plate, tripwire, portal, lava cauldron) -> detour!
            if (dist == 1 && isDeadlyAvoidBlock(level, cell)) {
                releaseLmb(mc);
                releaseMoveKeys(mc);
                skippedUntilTick.put(cell.immutable(), localTick + 240L);
                finishCurrentLeg(mc, player, level, b);
                return true;
            }
        }
        return false;
    }

    // ---------------- State: BRIDGE_HOLE (Human Shift + Turn-Around + Hold-S Continuous Bridging!) ----------------

    private static boolean isDeepHoleCell(ClientLevel level, BlockPos cellFeet) {
        BlockPos head = cellFeet.above();
        BlockPos floor = cellFeet.below();
        BlockPos below2 = floor.below();
        // Require head-level clearance too: if a block sits at head level over a gap, mine it first before bridging!
        return level.isLoaded(head) && level.isLoaded(cellFeet) && level.isLoaded(floor) && level.isLoaded(below2)
                && HumanNavigator.isPassableBlock(level, head)
                && HumanNavigator.isPassableBlock(level, cellFeet)
                && HumanNavigator.isPassableBlock(level, floor)
                && HumanNavigator.isPassableBlock(level, below2)
                && !HumanNavigator.isUnsafeFluid(level, floor)
                && !HumanNavigator.isWaterFluid(level, floor);
    }

    private static boolean isStairDropBelowActiveFloor(ClientLevel level, BlockPos cellFeet) {
        if (activeFloorY == Integer.MIN_VALUE || cellFeet.getY() > activeFloorY - 1) return false;
        BlockPos head = cellFeet.above();
        BlockPos floor = cellFeet.below();
        return level.isLoaded(head) && level.isLoaded(cellFeet) && level.isLoaded(floor)
                && HumanNavigator.isPassableBlock(level, head)
                && HumanNavigator.isPassableBlock(level, cellFeet)
                && HumanNavigator.isPassableBlock(level, floor)
                && !HumanNavigator.isUnsafeFluid(level, floor)
                && !HumanNavigator.isWaterFluid(level, floor);
    }

    private static boolean isSolidBridgeSupport(ClientLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return false;
        BlockState st = level.getBlockState(pos);
        return !st.isAir() && !st.canBeReplaced() && !st.getCollisionShape(level, pos).isEmpty();
    }

    private static Direction directionFromStep(int dx, int dz) {
        if (dx > 0) return Direction.EAST;
        if (dx < 0) return Direction.WEST;
        if (dz > 0) return Direction.SOUTH;
        return Direction.NORTH;
    }

    private static boolean beginBackwardBridge(Minecraft mc, LocalPlayer player, ClientLevel level,
                                               LaneLeg leg, Item item) {
        BlockPos underFeet = player.blockPosition().below();
        if (!isSolidBridgeSupport(level, underFeet)) {
            return false;
        }
        // Only start a backward bridge when the player is actually aligned with this lane (never from an unrelated side shelf)
        double crossErr = Math.abs(signedCrossTrackError(player.getX(), player.getZ(), leg));
        int alongIdx = (int) Math.floor(alongProgress(player.getX(), player.getZ(), leg) + 0.5);
        BlockPos laneUnder = new BlockPos(
                leg.startX() + alongIdx * leg.dirX(),
                underFeet.getY(),
                leg.startZ() + alongIdx * leg.dirZ());
        if (crossErr > 0.65 || (!underFeet.equals(laneUnder) && !isSolidBridgeSupport(level, laneUnder))) {
            return false;
        }

        releaseLmb(mc);
        releaseMoveKeys(mc);
        mc.options.keyShift.setDown(true);

        bridgeDirX = leg.dirX();
        bridgeDirZ = leg.dirZ();
        bridgeFloorY = underFeet.getY();
        bridgeAnchorFace = directionFromStep(bridgeDirX, bridgeDirZ);
        bridgeItem = item;
        bridgeTicks = 0;
        bridgeStuckTicks = 0;
        bridgeClickCooldown = 0;
        bridgeSPauseTicks = 0;
        bridgeLatStrafeDir = 0;
        bridgeStrafeOnErr = sampleGaussianClamped(0.15, 0.02, 0.11, 0.19);
        bridgeStrafeOffErr = sampleGaussianClamped(0.05, 0.015, 0.025, 0.08);
        bridgePlacedCount = 0;
        bridgeLastPos = player.position();
        bridgeYawOffset = (float) sampleGaussianClamped(0.0, 1.6, -3.8, 3.8);
        bridgePitchTarget = (float) sampleGaussianClamped(79.6, 0.85, 77.4, 81.8);
        bridgePrevSlot = player.getInventory().getSelectedSlot();
        bridgeStartPauseTicks = HumanRhythmEngine.exGaussianTicks(4.0, 1.0, 1.2, 2, 7);
        bridgeEdgeReactTicks = -1;
        bridgeMouseRestTicks = randomRange(5, 12);
        bridgeWrongHitTicks = 0;
        bridgeSlotSettleTicks = 0;
        bridgeRetreatingToSafety = false;
        bridgeRetreatSuccess = false;
        bridgeRetreatTicks = 0;
        bridgeRetreatTarget = null;

        // Turn smoothly ~180° around while holding Shift, looking down near the back edge like a normal person!
        float backYaw = Mth.wrapDegrees(leg.cardinalYaw() + 180.0f) + bridgeYawOffset;
        startCornerTurn(player, backYaw, bridgePitchTarget, State.BRIDGE_HOLE, false, false, false);
        turnHoldShift = true;
        statusText = "BRIDGING HOLE";
        return true;
    }

    private static void beginBridgeSafeRetreat(Minecraft mc, BlockPos safeSupport, boolean success) {
        bridgeRetreatingToSafety = true;
        bridgeRetreatSuccess = success;
        bridgeRetreatTicks = 0;
        bridgeRetreatTarget = safeSupport.immutable();
        mc.options.keyShift.setDown(true);
        mc.options.keyDown.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
    }

    private static BlockPos findNearestSolidSupport(ClientLevel level, BlockPos center, int floorY) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos cand = new BlockPos(center.getX() + dx, floorY, center.getZ() + dz);
                if (isSolidBridgeSupport(level, cand)) {
                    double d = dx * dx + dz * dz;
                    if (d < bestDistSq) {
                        bestDistSq = d;
                        best = cand;
                    }
                }
            }
        }
        return best;
    }

    private static void tickBridgeHole(Minecraft mc, LocalPlayer player, ClientLevel level) {
        bridgeTicks++;
        releaseLmb(mc);
        // ALWAYS hold Shift while bridging so the player can NEVER fall off the ledge!
        mc.options.keyShift.setDown(true);
        mc.options.keySprint.setDown(false);
        mc.options.keyJump.setDown(false);
        statusText = "BRIDGING HOLE";

        if (bridgeClickCooldown > 0) {
            bridgeClickCooldown--;
        }

        // Abort immediately if we already dropped below the bridge elevation or bridge state is invalid
        if (bridgeAnchorFace == null || player.getBlockY() < bridgeFloorY + 1) {
            finishBackwardBridge(mc, player, false);
            return;
        }

        // Safe-retreat phase: step back onto the center of a solid support block while holding Shift BEFORE finishing/aborting!
        if (bridgeRetreatingToSafety) {
            bridgeRetreatTicks++;
            BlockPos underNow = new BlockPos(player.getBlockX(), bridgeFloorY, player.getBlockZ());
            if (bridgeRetreatTarget == null || !isSolidBridgeSupport(level, bridgeRetreatTarget)) {
                BlockPos fallback = isSolidBridgeSupport(level, underNow)
                        ? underNow
                        : findNearestSolidSupport(level, underNow, bridgeFloorY);
                if (fallback == null) {
                    finishBackwardBridge(mc, player, bridgeRetreatSuccess);
                    return;
                }
                bridgeRetreatTarget = fallback.immutable();
            }
            double dx = (bridgeRetreatTarget.getX() + 0.5) - player.getX();
            double dz = (bridgeRetreatTarget.getZ() + 0.5) - player.getZ();
            boolean centeredOnSolid = isSolidBridgeSupport(level, underNow)
                    && Math.abs(dx) <= 0.24 && Math.abs(dz) <= 0.24;
            if (centeredOnSolid || bridgeRetreatTicks >= 24) {
                finishBackwardBridge(mc, player, bridgeRetreatSuccess);
                return;
            }
            double yawRad = Math.toRadians(player.getYRot());
            double fwdX = -Math.sin(yawRad);
            double fwdZ = Math.cos(yawRad);
            double rightX = -Math.cos(yawRad);
            double rightZ = -Math.sin(yawRad);
            double fwdDot = dx * fwdX + dz * fwdZ;
            double rightDot = dx * rightX + dz * rightZ;
            mc.options.keyUp.setDown(fwdDot > 0.05);
            mc.options.keyDown.setDown(fwdDot < -0.05);
            mc.options.keyRight.setDown(rightDot > 0.05);
            mc.options.keyLeft.setDown(rightDot < -0.05);
            return;
        }

        mc.options.keyUp.setDown(false);

        // Lock `support` and `gap` to activeLeg's lane column so drifting slightly sideways can NEVER hijack
        // bridging onto an adjacent side column or confuse support/gap!
        BlockPos underFeet = new BlockPos(player.getBlockX(), bridgeFloorY, player.getBlockZ());
        BlockPos laneUnder = underFeet;
        if (activeLeg != null) {
            int alongIdx = (int) Math.floor(alongProgress(player.getX(), player.getZ(), activeLeg) + 0.5);
            laneUnder = new BlockPos(
                    activeLeg.startX() + alongIdx * bridgeDirX,
                    bridgeFloorY,
                    activeLeg.startZ() + alongIdx * bridgeDirZ);
        }
        BlockPos support;
        BlockPos gap;
        if (isSolidBridgeSupport(level, laneUnder)) {
            support = laneUnder;
            gap = laneUnder.offset(bridgeDirX, 0, bridgeDirZ);
        } else {
            BlockPos laneBehind = laneUnder.offset(-bridgeDirX, 0, -bridgeDirZ);
            if (isSolidBridgeSupport(level, laneBehind)) {
                support = laneBehind;
                gap = laneUnder;
            } else {
                // Off-lane or lost support: retreat cleanly onto the nearest solid block while holding Shift!
                BlockPos safeBack = isSolidBridgeSupport(level, underFeet)
                        ? underFeet
                        : findNearestSolidSupport(level, underFeet, bridgeFloorY);
                if (safeBack != null) {
                    beginBridgeSafeRetreat(mc, safeBack, false);
                } else {
                    finishBackwardBridge(mc, player, false);
                }
                return;
            }
        }

        // Timeout guard — retreat safely onto solid support before aborting!
        if (bridgeTicks > 240) {
            beginBridgeSafeRetreat(mc, support, false);
            return;
        }

        // Abort safely if lava starts flowing into our bridge cell or onto us while bridging!
        if (findFirstLavaInColumn(level, gap.above(), gap, gap.above(2)) != null
                || HumanNavigator.isUnsafeFluid(level, player.blockPosition())) {
            beginBridgeSafeRetreat(mc, support, false);
            return;
        }

        int[] b = getDigBounds();
        boolean gapIsSolid = isSolidBridgeSupport(level, gap);
        BlockPos beyondGap = gap.offset(bridgeDirX, 0, bridgeDirZ);
        boolean moreHoleAhead = isDeepHoleCell(level, beyondGap.above())
                || isHazardousFloorDipCell(level, beyondGap.above())
                || isStairDropBelowActiveFloor(level, beyondGap.above());
        boolean wallAcrossGap = level.isLoaded(gap.above())
                && (!HumanNavigator.isPassableBlock(level, gap.above())
                || (level.isLoaded(gap.above(2)) && !HumanNavigator.isPassableBlock(level, gap.above(2))));
        boolean pastLegEnd = activeLeg != null
                && alongProgress(player.getX(), player.getZ(), activeLeg) >= activeLeg.length() - 0.15;
        boolean gapPastLegEnd = activeLeg != null
                && alongProgress(gap.getX() + 0.5, gap.getZ() + 0.5, activeLeg) > activeLeg.length() + 0.15;
        boolean gapOutsideBounds = b != null && !isInsideBounds(b, gap.above());
        double alongFromSupport = (player.getX() - (support.getX() + 0.5)) * bridgeDirX
                + (player.getZ() - (support.getZ() + 0.5)) * bridgeDirZ;
        double rawCrossErr = activeLeg != null ? signedCrossTrackError(player.getX(), player.getZ(), activeLeg) : 0.0;
        boolean solidlySupported = isSolidBridgeSupport(level, underFeet)
                && Math.abs(rawCrossErr) <= 0.25
                && (gapIsSolid || alongFromSupport <= 0.26);

        // If a solid feet/head block, the leg corner, or quarry boundary blocks backing into `gap`
        // (even when air is underneath `gap`!), retreat cleanly onto solid support if overhanging, then turn around!
        if (wallAcrossGap || gapPastLegEnd || gapOutsideBounds) {
            if (solidlySupported) {
                finishBackwardBridge(mc, player, true);
            } else {
                beginBridgeSafeRetreat(mc, support, true);
            }
            return;
        }

        // Done bridging once the gap ahead is solid AND either there's solid ground after it or we hit the leg end!
        if (gapIsSolid && (!moreHoleAhead || pastLegEnd)) {
            if (solidlySupported) {
                finishBackwardBridge(mc, player, true);
            } else {
                beginBridgeSafeRetreat(mc, support, true);
            }
            return;
        }

        // Make sure we still have bridge blocks (if current stack ran out, pick another solid block!)
        Inventory inv = player.getInventory();
        int slot = bridgeItem != null ? SurvivalSupplyManager.findHotbarItem(inv, bridgeItem) : -1;
        if (slot < 0) {
            Item alt = SurvivalSupplyManager.findUsablePlugSolidItem(player, true);
            if (alt != null) {
                bridgeItem = alt;
                slot = SurvivalSupplyManager.findHotbarItem(inv, bridgeItem);
                if (slot < 0) {
                    // Opening InventoryScreen calls KeyMapping.releaseAll() which releases Shift!
                    // Step onto the center of solid `support` and come to a full stop BEFORE opening the bag!
                    double hSpeedSq = player.getDeltaMovement().x * player.getDeltaMovement().x
                            + player.getDeltaMovement().z * player.getDeltaMovement().z;
                    if (!solidlySupported || hSpeedSq > 0.0004) {
                        double dx = (support.getX() + 0.5) - player.getX();
                        double dz = (support.getZ() + 0.5) - player.getZ();
                        double yawRad = Math.toRadians(player.getYRot());
                        double fwdDot = dx * (-Math.sin(yawRad)) + dz * Math.cos(yawRad);
                        double rightDot = dx * (-Math.cos(yawRad)) + dz * (-Math.sin(yawRad));
                        mc.options.keyUp.setDown(fwdDot > 0.06);
                        mc.options.keyDown.setDown(fwdDot < -0.06);
                        mc.options.keyRight.setDown(rightDot > 0.06);
                        mc.options.keyLeft.setDown(rightDot < -0.06);
                        return;
                    }
                    mc.options.keyUp.setDown(false);
                    mc.options.keyDown.setDown(false);
                    mc.options.keyLeft.setDown(false);
                    mc.options.keyRight.setDown(false);
                    SurvivalSupplyManager.tryStartBagSwap(mc, bridgeItem);
                    return;
                }
            } else {
                // Out of bridge blocks — retreat safely onto solid support while holding Shift, then abort!
                skippedUntilTick.put(gap.immutable(), localTick + 180L);
                beginBridgeSafeRetreat(mc, support, false);
                return;
            }
        }
        if (inv.getSelectedSlot() != slot) {
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            HumanHotbarController.stepTowardSlot(player, slot, false);
            bridgeSlotSettleTicks = randomRange(1, 2);
            return;
        }
        if (bridgeSlotSettleTicks > 0) {
            bridgeSlotSettleTicks--;
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }

        // Track stuckness so an unplaceable overhang can never loop forever
        if (bridgeLastPos != null && player.position().distanceToSqr(bridgeLastPos) < 0.0004) {
            bridgeStuckTicks++;
        } else {
            bridgeStuckTicks = 0;
        }
        bridgeLastPos = player.position();
        if (bridgeStuckTicks > 45) {
            skippedUntilTick.put(gap.immutable(), localTick + 180L);
            beginBridgeSafeRetreat(mc, support, false);
            return;
        }

        // Brief natural human pause right after turning around before starting to walk backward
        if (bridgeStartPauseTicks > 0) {
            bridgeStartPauseTicks--;
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            return;
        }

        // Tight hysteresis-latched A/D lane centering projected onto the player's LIVE right vector
        // so A/D always pushes cleanly toward the 1-block bridge centerline regardless of yaw!
        if (activeLeg != null) {
            if (bridgeLatStrafeDir == 0) {
                if (rawCrossErr > bridgeStrafeOnErr) bridgeLatStrafeDir = 1;
                else if (rawCrossErr < -bridgeStrafeOnErr) bridgeLatStrafeDir = -1;
            } else {
                if ((bridgeLatStrafeDir > 0 && rawCrossErr < bridgeStrafeOffErr)
                        || (bridgeLatStrafeDir < 0 && rawCrossErr > -bridgeStrafeOffErr)) {
                    bridgeLatStrafeDir = 0;
                }
            }
            if (bridgeLatStrafeDir != 0) {
                double laneRx = -activeLeg.dirZ();
                double laneRz = activeLeg.dirX();
                double toCenterX = -rawCrossErr * laneRx;
                double toCenterZ = -rawCrossErr * laneRz;
                double yawRad = Math.toRadians(player.getYRot());
                double playerRightX = -Math.cos(yawRad);
                double playerRightZ = -Math.sin(yawRad);
                double rightDot = toCenterX * playerRightX + toCenterZ * playerRightZ;
                mc.options.keyRight.setDown(rightDot > 0.0);
                mc.options.keyLeft.setDown(rightDot < 0.0);
            } else {
                mc.options.keyLeft.setDown(false);
                mc.options.keyRight.setDown(false);
            }
        } else {
            bridgeLatStrafeDir = 0;
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
        }

        float cardinalBackYaw = activeLeg != null
                ? Mth.wrapDegrees(activeLeg.cardinalYaw() + 180.0f)
                : player.getYRot();
        float backYaw = cardinalBackYaw + bridgeYawOffset;
        boolean yawAlignedForBackup = Math.abs(Mth.wrapDegrees(backYaw - player.getYRot())) <= 16.0f;
        boolean needCenterBeforeBackup = Math.abs(rawCrossErr) > 0.20
                || (bridgeLatStrafeDir != 0 && Math.abs(rawCrossErr) > 0.16);

        // Hold S (walking backward while sneaking!) — pause S while recentering laterally or finishing yaw alignment
        // so the player NEVER walks diagonally off the side edge of a 1-wide bridge!
        if (bridgeSPauseTicks > 0) {
            bridgeSPauseTicks--;
            mc.options.keyDown.setDown(false);
        } else if (!yawAlignedForBackup || needCenterBeforeBackup) {
            mc.options.keyDown.setDown(false);
        } else {
            mc.options.keyDown.setDown(true);
        }

        // Human steady-hand camera while bridging: rest the mouse still between placements, and if overhanging
        // the edge while missing the anchor face (whether hitting top face, cave floor below, air, or a side wall),
        // smoothly guide the crosshair onto an off-center point on support's anchor face!
        boolean hittingAnchorFace = mc.hitResult instanceof BlockHitResult cbhr
                && cbhr.getType() == HitResult.Type.BLOCK
                && cbhr.getBlockPos().equals(support)
                && cbhr.getDirection() == bridgeAnchorFace;
        boolean overhangingEdge = !underFeet.equals(support) || alongFromSupport > 0.36;
        if (!gapIsSolid && overhangingEdge && !hittingAnchorFace && !needCenterBeforeBackup) {
            bridgeWrongHitTicks++;
            if (bridgeWrongHitTicks >= 3) {
                Vec3 facePt = sampleOffsetFacePoint(support, bridgeAnchorFace, 0.14);
                float[] faceAng = computeAngles(player.getEyePosition(), facePt);
                float desiredOffset = Mth.clamp(Mth.wrapDegrees(faceAng[0] - cardinalBackYaw), -4.5f, 4.5f);
                if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                        && bhr.getBlockPos().equals(support) && bhr.getDirection() == Direction.UP) {
                    bridgePitchTarget = Mth.clamp(
                            Math.max(player.getXRot() + (float) (0.9 + RNG.nextDouble() * 0.6), faceAng[1]),
                            75.5f, 83.8f);
                } else {
                    bridgePitchTarget = Mth.clamp(
                            faceAng[1] + (float) ((RNG.nextDouble() - 0.5) * 0.8),
                            74.0f, 83.8f);
                }
                bridgeYawOffset = desiredOffset;
                backYaw = cardinalBackYaw + bridgeYawOffset;
                bridgeMouseRestTicks = 0;
                bridgeWrongHitTicks = 0;
            }
        } else {
            bridgeWrongHitTicks = 0;
        }

        float dYaw = Mth.wrapDegrees(backYaw - player.getYRot());
        float dPitch = bridgePitchTarget - player.getXRot();
        if (Math.abs(dYaw) > 5.5f || Math.abs(dPitch) > 2.0f) {
            HumanLookController.steerSmooth(player, backYaw, Mth.clamp(bridgePitchTarget, 73.5f, 84.0f), 6.2f, 3.8f);
        } else if (bridgeMouseRestTicks > 0) {
            bridgeMouseRestTicks--;
        } else if (Math.abs(dYaw) > 1.6f || Math.abs(dPitch) > 0.8f) {
            HumanLookController.steerSmooth(player, backYaw, Mth.clamp(bridgePitchTarget, 73.5f, 84.0f), 2.4f, 1.8f);
            bridgeMouseRestTicks = randomRange(5, 13);
        }

        // Human reaction delay before clicking when the side face comes into crosshair (always >= 1 tick, never 0-tick!)
        if (!gapIsSolid && bridgeClickCooldown <= 0 && hittingAnchorFace) {
            if (bridgeEdgeReactTicks < 0) {
                bridgeEdgeReactTicks = HumanRhythmEngine.exGaussianTicks(
                        bridgePlacedCount == 0 ? 3.0 : 1.8, 0.7, 0.9, 1, 5);
                if (RNG.nextDouble() < 0.42) {
                    bridgeSPauseTicks = Math.max(bridgeSPauseTicks, randomRange(1, 3));
                }
            }
            if (bridgeEdgeReactTicks > 0) {
                bridgeEdgeReactTicks--;
                return;
            }
            BlockHitResult bhr = (BlockHitResult) mc.hitResult;
            InteractionResult res = HumanPlacer.performLegitUseItemOn(
                    mc, player, bhr, false, true, ClickArbiter.Source.AUTO_DIG);
            if (res.consumesAction()) {
                bridgePlacedCount++;
                bridgeStuckTicks = 0;
                bridgeEdgeReactTicks = -1;
                bridgeClickCooldown = HumanRhythmEngine.exGaussianTicks(3.0, 0.9, 1.0, 2, 6);
                // Natural subtle wrist drift across placements (tight enough to stay centered on a 1-wide bridge!)
                if (RNG.nextDouble() < 0.45) {
                    bridgePitchTarget = Mth.clamp(bridgePitchTarget + (float) ((RNG.nextDouble() - 0.5) * 2.6), 76.5f, 82.2f);
                    bridgeYawOffset = Mth.clamp(bridgeYawOffset + (float) ((RNG.nextDouble() - 0.5) * 2.4), -4.2f, 4.2f);
                }
                if (RNG.nextDouble() < 0.36) {
                    bridgeSPauseTicks = randomRange(1, 3);
                }
                bridgeMouseRestTicks = randomRange(6, 14);
                lastProgressTick = localTick;
            }
        } else {
            bridgeEdgeReactTicks = -1;
        }
    }

    private static void finishBackwardBridge(Minecraft mc, LocalPlayer player, boolean success) {
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyUp.setDown(false);
        // NEVER unsneak immediately on bridge exit — keep Shift held through the turn/replan so we can never slip off!
        mc.options.keyShift.setDown(true);
        HumanLookController.clear();
        int restoreSlot = bridgePrevSlot;
        clearBridgeState();
        patchCooldownTicks = success ? 0 : randomRange(10, 16);
        if (restoreSlot >= 0 && restoreSlot < 9 && player.getInventory().getSelectedSlot() != restoreSlot) {
            pendingToolSlot = restoreSlot;
        }

        if (activeLeg != null) {
            if (!success && mc.level != null) {
                int[] b = getDigBounds();
                if (b != null) {
                    sneakHoldTicks = randomRange(8, 12);
                    minSneakHoldTicks = Math.max(minSneakHoldTicks, sneakHoldTicks);
                    finishCurrentLeg(mc, player, mc.level, b);
                    if (state == State.CORNER_TURN) {
                        turnHoldShift = true;
                    }
                    return;
                }
            }
            // Brief natural beat while holding Shift before smoothly turning ~180° back around
            pauseTicks = randomRange(2, 4);
            sneakHoldTicks = pauseTicks + 8;
            minSneakHoldTicks = Math.max(minSneakHoldTicks, sneakHoldTicks);
            float forwardYaw = activeLeg.cardinalYaw() + yawDriftDeg
                    + (float) sampleGaussianClamped(0.0, 3.0, -6.5, 6.5);
            startCornerTurn(player, forwardYaw, legBasePitch, State.STRAIGHT_LANE, false, false, false);
            turnHoldShift = true;
        } else {
            sneakHoldTicks = randomRange(6, 10);
            minSneakHoldTicks = Math.max(minSneakHoldTicks, sneakHoldTicks);
            state = State.PLAN_LAYER;
        }
    }

    private static void clearBridgeState() {
        bridgeDirX = 0;
        bridgeDirZ = 0;
        bridgeFloorY = Integer.MIN_VALUE;
        bridgeAnchorFace = null;
        bridgeItem = null;
        bridgeTicks = 0;
        bridgeStuckTicks = 0;
        bridgeClickCooldown = 0;
        bridgeSPauseTicks = 0;
        bridgeLatStrafeDir = 0;
        bridgeStrafeOnErr = 0.15;
        bridgeStrafeOffErr = 0.05;
        bridgePlacedCount = 0;
        bridgeLastPos = null;
        bridgeYawOffset = 0.0f;
        bridgePitchTarget = 80.0f;
        bridgePrevSlot = -1;
        bridgeStartPauseTicks = 0;
        bridgeEdgeReactTicks = -1;
        bridgeMouseRestTicks = 0;
        bridgeWrongHitTicks = 0;
        bridgeSlotSettleTicks = 0;
        bridgeRetreatingToSafety = false;
        bridgeRetreatSuccess = false;
        bridgeRetreatTicks = 0;
        bridgeRetreatTarget = null;
    }

    private static Vec3 sampleOffsetFacePoint(BlockPos anchor, Direction clickFace, double spread) {
        double ox = clickFace.getStepX() != 0 ? 0.0 : sampleGaussianClamped(0.0, spread * 0.55, -spread, spread);
        double oy = clickFace.getStepY() != 0 ? 0.0 : sampleGaussianClamped(0.0, spread * 0.55, -spread, spread);
        double oz = clickFace.getStepZ() != 0 ? 0.0 : sampleGaussianClamped(0.0, spread * 0.55, -spread, spread);
        return Vec3.atCenterOf(anchor).add(
                clickFace.getStepX() * 0.5 + ox,
                clickFace.getStepY() * 0.5 + oy,
                clickFace.getStepZ() * 0.5 + oz);
    }

    private static Vec3 sampleOffsetBlockPoint(BlockPos pos, double spread) {
        return Vec3.atCenterOf(pos).add(
                sampleGaussianClamped(0.0, spread * 0.55, -spread, spread),
                sampleGaussianClamped(0.0, spread * 0.55, -spread, spread),
                sampleGaussianClamped(0.0, spread * 0.55, -spread, spread));
    }

    /** Returns a stable per-block organic offset point inside {@code pos} so override aims never lock onto exact 0.5 center. */
    private static Vec3 getLaneOverrideAimPoint(BlockPos pos, double spread) {
        if (pos == null) return Vec3.ZERO;
        if (!pos.equals(laneOverrideAimPos) || laneOverrideAimPoint == null) {
            laneOverrideAimPos = pos.immutable();
            laneOverrideAimPoint = sampleOffsetBlockPoint(laneOverrideAimPos, spread);
        }
        return laneOverrideAimPoint;
    }

    private static boolean beginPatch(Minecraft mc, LocalPlayer player, ClientLevel level,
                                      PatchKind kind, BlockPos targetPos, Item item) {
        Vec3 eye = player.getEyePosition();
        double maxReach = ReachCheck.getPlaceReach(4.2);

        for (Direction d : Direction.values()) {
            BlockPos anchor = targetPos.relative(d);
            if (!level.isLoaded(anchor)) continue;
            BlockState st = level.getBlockState(anchor);
            if (st.isAir() || st.canBeReplaced() || st.getCollisionShape(level, anchor).isEmpty()) continue;
            Direction clickFace = d.getOpposite();
            // Aim at a natural off-center point on the face (never exact 0.500 geometric center!)
            Vec3 hitPt = sampleOffsetFacePoint(anchor, clickFace, 0.22);
            if (eye.distanceTo(hitPt) > maxReach) continue;

            // Verify actual unobstructed line-of-sight to this off-center anchor point (fallback to milder offset if clipped)
            Vec3 dir = hitPt.subtract(eye);
            double len = dir.length();
            if (len < 1e-4) continue;
            Vec3 rayEnd = hitPt.add(dir.scale(0.15 / len));
            BlockHitResult clip = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() != HitResult.Type.BLOCK
                    || !clip.getBlockPos().equals(anchor)
                    || clip.getDirection() != clickFace) {
                hitPt = sampleOffsetFacePoint(anchor, clickFace, 0.08);
                dir = hitPt.subtract(eye);
                len = dir.length();
                if (len < 1e-4) continue;
                rayEnd = hitPt.add(dir.scale(0.15 / len));
                clip = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() != HitResult.Type.BLOCK
                        || !clip.getBlockPos().equals(anchor)
                        || clip.getDirection() != clickFace) {
                    continue;
                }
            }

            releaseLmb(mc);
            releaseMoveKeys(mc);
            activePatchKind = kind;
            patchHazardPos = targetPos.immutable();
            patchAnchorPos = anchor.immutable();
            patchAnchorFace = clickFace;
            patchItem = item;
            patchTicks = 0;
            patchReactTicks = HumanRhythmEngine.exGaussianTicks(2.8, 0.8, 1.0, 2, 6);
            patchSlotSettleTicks = 0;
            state = State.HAZARD_PATCH;
            statusText = switch (kind) {
                case LAVA -> "PLUGGING LAVA";
                case WATER -> "PLUGGING WATER";
            };
            HumanLookController.aimAt(hitPt, 0.25 + RNG.nextDouble() * 0.13);
            return true;
        }
        return false;
    }

    private static void tickHazardPatch(Minecraft mc, LocalPlayer player, ClientLevel level) {
        patchTicks++;
        releaseLmb(mc);
        releaseMoveKeys(mc);

        if (patchHazardPos == null || patchAnchorPos == null || patchAnchorFace == null || patchItem == null
                || patchTicks > 28) {
            // Timed out without placing — mark this spot skipped so we NEVER loop on an occluded spot!
            PatchKind failedKind = activePatchKind;
            if (patchHazardPos != null) {
                skippedUntilTick.put(patchHazardPos.immutable(), localTick + 180L);
            }
            int[] b = getDigBounds();
            finishPatch(mc, true);
            // Only abandon the leg for unpluggable LAVA — for water, return to STRAIGHT_LANE and wade cleanly!
            if (failedKind != PatchKind.WATER && activeLeg != null && b != null) {
                finishCurrentLeg(mc, player, level, b);
            }
            return;
        }
        if (level.isLoaded(patchHazardPos)) {
            BlockState hzState = level.getBlockState(patchHazardPos);
            if (!hzState.isAir() && !hzState.canBeReplaced()
                    && !HumanNavigator.isUnsafeFluid(level, patchHazardPos)
                    && !HumanNavigator.isWaterFluid(level, patchHazardPos)) {
                finishPatch(mc, false);
                return;
            }
        }

        // Turn camera organically even while scrolling to the plug block!
        HumanLookController.tick(player);

        Inventory inv = player.getInventory();
        int slot = SurvivalSupplyManager.findHotbarItem(inv, patchItem);
        if (slot < 0) {
            SurvivalSupplyManager.tryStartBagSwap(mc, patchItem);
            return;
        }
        if (inv.getSelectedSlot() != slot) {
            HumanHotbarController.stepTowardSlot(player, slot, false);
            patchSlotSettleTicks = randomRange(1, 2);
            return;
        }
        if (patchSlotSettleTicks > 0) {
            patchSlotSettleTicks--;
            return;
        }

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(patchAnchorPos)
                && bhr.getDirection() == patchAnchorFace) {
            if (patchReactTicks > 0) {
                patchReactTicks--;
                return;
            }
            InteractionResult res = HumanPlacer.performLegitUseItemOn(
                    mc, player, bhr, false, true, ClickArbiter.Source.AUTO_DIG);
            if (res.consumesAction()) {
                pauseTicks = HumanRhythmEngine.exGaussianTicks(3.2, 1.0, 1.2, 2, 7);
                finishPatch(mc, false);
            }
        }
    }

    private static void finishPatch(Minecraft mc, boolean failed) {
        mc.options.keyShift.setDown(false);
        HumanLookController.clear();
        clearPatchState();
        patchCooldownTicks = failed ? randomRange(12, 20) : randomRange(4, 8);
        state = activeLeg != null ? State.STRAIGHT_LANE : State.PLAN_LAYER;
    }

    private static void clearPatchState() {
        activePatchKind = null;
        patchHazardPos = null;
        patchAnchorPos = null;
        patchAnchorFace = null;
        patchItem = null;
        patchTicks = 0;
        patchReactTicks = 0;
        patchSlotSettleTicks = 0;
    }

    // ---------------- State: WALK_TO_POINT (A* fallback for obstacles/caves/detours) ----------------

    private static void tickWalkToPoint(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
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

        if (cornerWalkShouldDrop && cornerWalkGoal != null) {
            int cx = cornerWalkGoal.getX();
            int cz = cornerWalkGoal.getZ();
            int dropY = cornerWalkDropFloorY;
            int dropTop = cornerWalkDropTopY;
            clearCornerWalkState();
            if (!failed && player.getBlockY() > dropY && canSafelyDropAt(level, cx, player.getBlockY(), cz, dropY)) {
                beginDropLayer(mc, player, cx, cz, dropY, dropTop);
                return;
            }
            if (canSafelyDropAt(level, player.getBlockX(), player.getBlockY(), player.getBlockZ(), dropY)) {
                beginDropLayer(mc, player, player.getBlockX(), player.getBlockZ(), dropY, dropTop);
                return;
            }
            int[] b = getDigBounds();
            if (b != null) {
                launchSpiralForBand(mc, player, level, b, Math.max(b[1], Math.min(dropY, player.getBlockY() - 1)),
                        dropTop, pickNearestCornerIndex(b, player.getX(), player.getZ()), cfg.dig3x3Mode, false);
                return;
            }
        }
        clearCornerWalkState();

        if (retryTargetPos != null) {
            if (failed) {
                finishRetry(mc);
            } else {
                state = State.RETRY_DEFERRED;
                if (retryAimPoint == null) {
                    retryAimPoint = sampleOffsetBlockPoint(retryTargetPos, 0.20);
                }
                retryReactTicks = 1 + RNG.nextInt(4);
                HumanLookController.aimAt(retryAimPoint, 0.26 + RNG.nextDouble() * 0.12);
            }
            return;
        }

        if (activeLeg != null && !failed) {
            float targetYaw = activeLeg.cardinalYaw() + yawDriftDeg;
            if (Math.abs(Mth.wrapDegrees(targetYaw - player.getYRot())) > 12.0f) {
                startCornerTurn(player, targetYaw, legBasePitch, State.STRAIGHT_LANE, false, false, false);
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
        if (stallStrikes >= 3) {
            skippedUntilTick.clear();
            stallStrikes = 0;
            activeLeg = null;
            activeLayerSpiralBuilt = false;
            laneQueue.clear();
            state = State.PLAN_LAYER;
            pauseTicks = randomRange(3, 6);
            return;
        }
        if (activeLeg != null) {
            finishCurrentLeg(mc, player, level, b);
        } else {
            activeLayerSpiralBuilt = false;
            state = State.PLAN_LAYER;
        }
    }

    private static void navigateToBlock(Minecraft mc, LocalPlayer player, ClientLevel level, BlockPos target) {
        // When working an active leg, try standing directly behind the target on the lane centerline FIRST!
        List<Direction> dirs = new ArrayList<>(4);
        if (activeLeg != null) {
            Direction behindLane = directionFromStep(-activeLeg.dirX(), -activeLeg.dirZ());
            dirs.add(behindLane);
        }
        for (Direction d : Direction.Plane.HORIZONTAL) {
            if (!dirs.contains(d)) dirs.add(d);
        }
        for (Direction d : dirs) {
            BlockPos stand = target.relative(d);
            if (!level.isLoaded(stand)) continue;
            if (HumanNavigator.isPassableBlock(level, stand)
                    && HumanNavigator.isPassableBlock(level, stand.above())
                    && !HumanNavigator.isPassableBlock(level, stand.below())
                    && !HumanNavigator.isUnsafeFluid(level, stand)
                    && !HumanNavigator.isUnsafeFluid(level, stand.below())) {
                boolean started = activeLeg != null
                        ? HumanNavigator.navigateToPrecise(level, player, stand)
                        : HumanNavigator.navigateTo(level, player, stand);
                if (started) {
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
        if (retryTargetPos != null && retryTargetPos.equals(target)) {
            finishRetry(mc);
        } else {
            state = activeLeg != null ? State.STRAIGHT_LANE : State.PLAN_LAYER;
        }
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
            return (float) sampleGaussianClamped(36.6 + sessionPitchBias, 1.8, 32.0, 41.2);
        }
        return (float) sampleGaussianClamped(32.2 + sessionPitchBias, 1.9, 27.0, 37.8);
    }

    private static boolean hasMatchingToolBlockAhead(ClientLevel level, BlockPos hp, LaneLeg leg, BlockState hs) {
        if (leg == null) return false;
        for (int step = 1; step <= 2; step++) {
            BlockPos next = hp.offset(leg.dirX() * step, 0, leg.dirZ() * step);
            if (!level.isLoaded(next)) continue;
            BlockState ns = level.getBlockState(next);
            if (ns.is(hs.getBlock())) return true;
        }
        return false;
    }

    /** True only when at least one face of {@code pos} borders open air, water, or a non-occluding block (no X-ray peeking). */
    private static boolean isBlockExposedToOpen(ClientLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return false;
        for (Direction d : Direction.values()) {
            BlockPos n = pos.relative(d);
            if (!level.isLoaded(n)) continue;
            BlockState ns = level.getBlockState(n);
            if (HumanNavigator.isPassableBlock(level, n) || HumanNavigator.isWaterFluid(level, n) || !ns.canOcclude()) {
                return true;
            }
        }
        return false;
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

    /**
     * Picks a safe corner to walk to and drop down, computing the ACTUAL standable surface Y
     * at each corner (never a mid-air coordinate!).
     */
    private static BlockPos pickDropCorner(ClientLevel level, LocalPlayer player, int[] b, int bandTopY, int floorY) {
        int[][] corners = {{b[0], b[2]}, {b[3], b[2]}, {b[3], b[5]}, {b[0], b[5]}};
        int scanMaxY = Math.max(player.getBlockY(), bandTopY) + 1;
        List<BlockPos> safeCorners = new ArrayList<>(4);
        for (int[] c : corners) {
            int surfY = findStandableSurfaceY(level, c[0], c[1], scanMaxY, floorY);
            if (surfY > floorY && canSafelyDropAt(level, c[0], surfY, c[1], floorY)) {
                safeCorners.add(new BlockPos(c[0], surfY, c[1]));
            }
        }
        if (safeCorners.isEmpty()) return null;
        safeCorners.sort((p1, p2) -> Double.compare(
                player.position().distanceToSqr(p1.getX() + 0.5, p1.getY(), p1.getZ() + 0.5),
                player.position().distanceToSqr(p2.getX() + 0.5, p2.getY(), p2.getZ() + 0.5)));
        if (safeCorners.size() >= 2 && RNG.nextDouble() < 0.35) {
            return safeCorners.get(1);
        }
        return safeCorners.get(0);
    }

    private static int findStandableSurfaceY(ClientLevel level, int x, int z, int maxStandY, int minFloorY) {
        for (int y = maxStandY; y >= minFloorY; y--) {
            BlockPos feet = new BlockPos(x, y, z);
            BlockPos below = feet.below();
            if (!level.isLoaded(feet) || !level.isLoaded(below)) continue;
            if (HumanNavigator.isPassableBlock(level, feet)
                    && HumanNavigator.isPassableBlock(level, feet.above())
                    && !HumanNavigator.isPassableBlock(level, below)
                    && !HumanNavigator.isUnsafeFluid(level, below)) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static int findFirstRemainingIndexOnLeg(ClientLevel level, int[] b, LaneLeg leg) {
        if (b == null || leg == null) return -1;
        int steps = leg.length();
        for (int i = 0; i <= steps; i++) {
            int x = leg.startX() + leg.dirX() * i;
            int z = leg.startZ() + leg.dirZ() * i;
            if (columnHasDiggableBlock(level, b, x, z, leg.floorY(), leg.topY())) {
                return i;
            }
        }
        return -1;
    }

    private static BlockPos findStandableApproachPos(ClientLevel level, int[] b, LaneLeg leg) {
        int steps = leg.length();
        int firstIdx = findFirstRemainingIndexOnLeg(level, b, leg);
        if (firstIdx < 0) firstIdx = 0;

        // 1. BEST: Stand directly ON the exact lane centerline immediately behind the first remaining block!
        for (int i = firstIdx - 1; i >= -1; i--) {
            BlockPos onLine = new BlockPos(
                    leg.startX() + leg.dirX() * i,
                    leg.floorY(),
                    leg.startZ() + leg.dirZ() * i);
            if (isStandableFeetPos(level, onLine)) return onLine;
        }

        // 2. NEXT BEST: Any standable cell ON the exact lane centerline itself (never off to the side!)
        for (int i = firstIdx; i <= steps + 1; i++) {
            BlockPos onLine = new BlockPos(
                    leg.startX() + leg.dirX() * i,
                    leg.floorY(),
                    leg.startZ() + leg.dirZ() * i);
            if (isStandableFeetPos(level, onLine)) return onLine;
        }

        // 3. Rooftop directly above the lane centerline (walk on top and drop straight into the lane!)
        int firstX = leg.startX() + leg.dirX() * firstIdx;
        int firstZ = leg.startZ() + leg.dirZ() * firstIdx;
        int surfFirst = findStandableSurfaceY(level, firstX, firstZ, leg.topY() + 2, leg.floorY());
        if (surfFirst != Integer.MIN_VALUE) {
            return new BlockPos(firstX, surfFirst, firstZ);
        }
        int surfStart = findStandableSurfaceY(level, leg.startX(), leg.startZ(), leg.topY() + 2, leg.floorY());
        if (surfStart != Integer.MIN_VALUE) {
            return new BlockPos(leg.startX(), surfStart, leg.startZ());
        }

        // 4. Last resort ONLY if the entire lane has zero open cells and no rooftop: side neighbor of first remaining block
        BlockPos entry = new BlockPos(firstX, leg.floorY(), firstZ);
        for (int dy = 0; dy <= 1; dy++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos adj = entry.offset(d.getStepX(), dy, d.getStepZ());
                if (isStandableFeetPos(level, adj)) return adj;
            }
        }
        return null;
    }

    private static boolean isStandableFeetPos(ClientLevel level, BlockPos feet) {
        return level.isLoaded(feet)
                && level.isLoaded(feet.below())
                && HumanNavigator.isPassableBlock(level, feet)
                && HumanNavigator.isPassableBlock(level, feet.above())
                && !HumanNavigator.isPassableBlock(level, feet.below())
                && !HumanNavigator.isUnsafeFluid(level, feet)
                && !HumanNavigator.isUnsafeFluid(level, feet.below());
    }

    private static boolean hasSolidFloorUnderBand(ClientLevel level, int[] b, int floorY) {
        int cx = (b[0] + b[3]) / 2;
        int cz = (b[2] + b[5]) / 2;
        BlockPos p = new BlockPos(cx, floorY - 1, cz);
        return level.isLoaded(p) && !HumanNavigator.isPassableBlock(level, p);
    }

    private static int countRemainingInBand(ClientLevel level, int[] b, int floorY, int topY, int cap) {
        int count = 0;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int y = topY; y >= floorY; y--) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    mp.set(x, y, z);
                    if (!level.isLoaded(mp) || isSkipped(mp)) continue;
                    if (needsExcavation(level, mp, level.getBlockState(mp))) {
                        if (++count >= cap) return count;
                    }
                }
            }
        }
        return count;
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

    private static boolean isLaneCellDiggable(ClientLevel level, int[] b, LaneLeg leg, int stepIdx, int y) {
        if (stepIdx < 0 || stepIdx > leg.length()) return false;
        BlockPos p = new BlockPos(leg.startX() + leg.dirX() * stepIdx, y, leg.startZ() + leg.dirZ() * stepIdx);
        if (!isInsideBounds(b, p) || !level.isLoaded(p) || isSkipped(p)) return false;
        return needsExcavation(level, p, level.getBlockState(p));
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

    private static BlockPos findImmediateLaneBlock(ClientLevel level, int[] b, LaneLeg leg, LocalPlayer player,
                                                   int curClamped, int next1, int floorY, int topY) {
        int[] indices = (curClamped == next1) ? new int[]{curClamped} : new int[]{curClamped, next1};
        for (int idx : indices) {
            int bx = leg.startX() + leg.dirX() * idx;
            int bz = leg.startZ() + leg.dirZ() * idx;
            if (topY > floorY) {
                BlockPos head = new BlockPos(bx, floorY + 1, bz);
                if (isInsideBounds(b, head) && level.isLoaded(head) && !isSkipped(head)
                        && !permanentlyUnbreakable.contains(head)
                        && needsExcavation(level, head, level.getBlockState(head))) {
                    return head;
                }
            }
            BlockPos feet = new BlockPos(bx, floorY, bz);
            if (isInsideBounds(b, feet) && level.isLoaded(feet) && !isSkipped(feet)
                    && !permanentlyUnbreakable.contains(feet)
                    && needsExcavation(level, feet, level.getBlockState(feet))) {
                return feet;
            }
        }
        // Fallback: if player stepped slightly off-center or into a 1-block dip, target any diggable block right at their face!
        BlockPos ahead = player.blockPosition().offset(leg.dirX(), 0, leg.dirZ());
        for (BlockPos cand : new BlockPos[]{ahead.above(), ahead}) {
            if (!level.isLoaded(cand) || isSkipped(cand) || permanentlyUnbreakable.contains(cand)) continue;
            BlockState st = level.getBlockState(cand);
            if (isSafeLayerBreakPos(b, cand, st) && needsExcavation(level, cand, st)) {
                return cand;
            }
        }
        return null;
    }

    private static boolean hasClearJumpEnvelope(ClientLevel level, LocalPlayer player, double stepDx, double stepDz) {
        AABB box = player.getBoundingBox();
        return level.noCollision(box.move(0.0, 1.05, 0.0))
                && level.noCollision(box.move(stepDx, 1.05, stepDz));
    }

    private static boolean wouldCenteredLaneJumpBeClear(ClientLevel level, LocalPlayer player, LaneLeg leg) {
        double rawCross = signedCrossTrackError(player.getX(), player.getZ(), leg);
        double rx = -leg.dirZ();
        double rz = leg.dirX();
        double shiftX = -rawCross * rx;
        double shiftZ = -rawCross * rz;
        AABB centered = player.getBoundingBox().move(shiftX, 0.0, shiftZ);
        return level.noCollision(centered.move(0.0, 1.05, 0.0))
                && level.noCollision(centered.move(leg.dirX() * 0.55, 1.05, leg.dirZ() * 0.55));
    }

    private static BlockPos findJumpCeilingBlocker(ClientLevel level, int[] b, LocalPlayer player, LaneLeg leg) {
        if (b == null) return null;
        Vec3 eye = player.getEyePosition();
        double maxReach = ReachCheck.getPlaceReach(4.2);
        AABB union = player.getBoundingBox()
                .move(0.0, 1.05, 0.0)
                .expandTowards(leg.dirX() * 0.62, 0.0, leg.dirZ() * 0.62)
                .deflate(1.0E-4);
        int minX = Mth.floor(union.minX);
        int maxX = Mth.floor(union.maxX);
        int minY = Math.max(activeFloorY, Mth.floor(union.minY));
        int maxY = Math.min(activeTopY != Integer.MIN_VALUE ? activeTopY : Mth.floor(union.maxY), Mth.floor(union.maxY));
        int minZ = Mth.floor(union.minZ);
        int maxZ = Mth.floor(union.maxZ);

        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (int y = maxY; y >= minY; y--) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos cand = new BlockPos(x, y, z);
                    if (!level.isLoaded(cand) || isSkipped(cand) || permanentlyUnbreakable.contains(cand)) continue;
                    BlockState st = level.getBlockState(cand);
                    if (st.isAir() || st.canBeReplaced() || st.getCollisionShape(level, cand).isEmpty()) continue;
                    if (!isSafeLayerBreakPos(b, cand, st) || !needsExcavation(level, cand, st)) continue;
                    if (hasDirectFaceLava(level, cand)) continue;
                    double dist = eye.distanceTo(Vec3.atCenterOf(cand));
                    if (dist > maxReach) continue;
                    // Prefer highest Y (clear overhangs top-down) and closest to player's lane centerline
                    double cross = Math.abs(signedCrossTrackError(x + 0.5, z + 0.5, leg));
                    double score = (maxY - y) * 3.0 + cross * 1.5 + dist * 0.35;
                    if (score < bestScore) {
                        bestScore = score;
                        best = cand;
                    }
                }
            }
        }
        return best;
    }

    private static double distanceToStepFace(LocalPlayer player, BlockPos stepPos, int dirX, int dirZ) {
        if (dirX > 0) return stepPos.getX() - (player.getX() + 0.30);
        if (dirX < 0) return (player.getX() - 0.30) - (stepPos.getX() + 1.0);
        if (dirZ > 0) return stepPos.getZ() - (player.getZ() + 0.30);
        return (player.getZ() - 0.30) - (stepPos.getZ() + 1.0);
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
                boolean waterSkipped = (HumanNavigator.isWaterFluid(level, f) && isSkipped(f))
                        || (HumanNavigator.isWaterFluid(level, f.below()) && isSkipped(f.below()));
                if (!waterSkipped) {
                    return false;
                }
            }
            if (isHazardousWalkCell(level, f)) {
                return false;
            }
            if (f.equals(player.blockPosition())) continue;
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

    /**
     * Returns true only when lava is legitimately visible or perceptible in vanilla gameplay:
     * either at least one adjacent face is open/transparent/water, OR it sits atop a 1-block ceiling
     * over passable air (where vanilla spawns dripping lava particles). Sealed subterranean lava
     * completely hidden behind opaque stone is NOT x-ray-peeked until actually exposed!
     */
    private static boolean isLavaVisiblyDetectable(ClientLevel level, BlockPos lavaPos) {
        if (!level.isLoaded(lavaPos) || !HumanNavigator.isUnsafeFluid(level, lavaPos)) return false;
        for (Direction d : Direction.values()) {
            BlockPos n = lavaPos.relative(d);
            if (!level.isLoaded(n)) continue;
            if (HumanNavigator.isUnsafeFluid(level, n)) continue;
            BlockState ns = level.getBlockState(n);
            if (HumanNavigator.isPassableBlock(level, n) || HumanNavigator.isWaterFluid(level, n) || !ns.canOcclude()) {
                return true;
            }
        }
        BlockPos dripCeiling = lavaPos.below();
        BlockPos underCeiling = dripCeiling.below();
        return level.isLoaded(dripCeiling) && level.isLoaded(underCeiling)
                && !HumanNavigator.isPassableBlock(level, dripCeiling)
                && HumanNavigator.isPassableBlock(level, underCeiling);
    }

    private static BlockPos findFirstLavaInColumn(ClientLevel level, BlockPos cell, BlockPos floor, BlockPos head) {
        if (isLavaVisiblyDetectable(level, cell)) return cell;
        if (isLavaVisiblyDetectable(level, head)) return head;
        if (isLavaVisiblyDetectable(level, floor)) return floor;
        BlockPos ceiling = head.above();
        if (isLavaVisiblyDetectable(level, ceiling)) return ceiling;
        for (Direction d : Direction.values()) {
            BlockPos adj = cell.relative(d);
            if (isLavaVisiblyDetectable(level, adj)) return adj;
            BlockPos adjH = head.relative(d);
            if (isLavaVisiblyDetectable(level, adjH)) return adjH;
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
            if (hp.getY() < activeFloorY) return false;
            if (activeTopY != Integer.MIN_VALUE && hp.getY() > activeTopY) {
                if (!(hp.getY() == activeTopY + 1 && hs.getBlock() instanceof FallingBlock)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean hasDirectFaceLava(ClientLevel level, BlockPos pos) {
        if (isLavaVisiblyDetectable(level, pos)) return true;
        for (Direction d : Direction.values()) {
            BlockPos adj = pos.relative(d);
            if (isLavaVisiblyDetectable(level, adj)) {
                return true;
            }
        }
        return false;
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
        if (hasDirectFaceLava(level, hp)) return false;
        if (state != State.DROP_LAYER && hp.equals(player.blockPosition().below())) return false;

        // In 3x3 pickaxe mode, verify the 3x3 blast footprint around hp won't release hidden lava,
        // blast out the floor directly underfoot, or spill outside bounds when spill is disabled!
        SleekConfig cfg = SleekConfig.get();
        if (cfg.dig3x3Mode && state == State.STRAIGHT_LANE && activeLeg != null) {
            if (!is3x3BlastSafe(level, player, b, hp, activeLeg, cfg.dig3x3AllowBoundarySpill)) {
                return false;
            }
        }
        return true;
    }

    private static boolean is3x3BlastSafe(ClientLevel level, LocalPlayer player, int[] b,
                                          BlockPos center, LaneLeg leg, boolean allowSpill) {
        int rx = -leg.dirZ();
        int rz = leg.dirX();
        BlockPos feetFloor = player.blockPosition().below();
        for (int lat = -1; lat <= 1; lat++) {
            for (int dy = -1; dy <= 1; dy++) {
                BlockPos blast = new BlockPos(center.getX() + rx * lat, center.getY() + dy, center.getZ() + rz * lat);
                if (blast.equals(feetFloor)) return false;
                if (!allowSpill && b != null && !isInsideBounds(b, blast)) return false;
                if (!level.isLoaded(blast)) return false;
                if (hasDirectFaceLava(level, blast)) {
                    return false;
                }
                BlockState st = level.getBlockState(blast);
                if ((st.getBlock() instanceof TntBlock || st.hasBlockEntity()) && isBlockExposedToOpen(level, blast)) {
                    return false;
                }
            }
        }
        return true;
    }

    // ---------------- Advanced Non-Mob Survival & Environmental Hazard Handlers ----------------

    private static boolean isHazardousFloorDipCell(ClientLevel level, BlockPos cellFeet) {
        BlockPos head = cellFeet.above();
        BlockPos floor = cellFeet.below();
        BlockPos below2 = floor.below();
        if (!level.isLoaded(head) || !level.isLoaded(cellFeet) || !level.isLoaded(floor) || !level.isLoaded(below2)) return false;
        if (!HumanNavigator.isPassableBlock(level, head)
                || !HumanNavigator.isPassableBlock(level, cellFeet)
                || !HumanNavigator.isPassableBlock(level, floor)) return false;
        BlockState b2 = level.getBlockState(below2);
        return HumanNavigator.isUnsafeFluid(level, below2)
                || b2.is(Blocks.MAGMA_BLOCK)
                || b2.is(Blocks.FIRE) || b2.is(Blocks.SOUL_FIRE)
                || b2.is(Blocks.CAMPFIRE) || b2.is(Blocks.SOUL_CAMPFIRE)
                || b2.is(Blocks.CACTUS) || b2.is(Blocks.POWDER_SNOW)
                || b2.getBlock() instanceof PointedDripstoneBlock
                || b2.is(Blocks.SWEET_BERRY_BUSH) || b2.is(Blocks.WITHER_ROSE);
    }

    private static boolean isDeadlyAvoidBlock(ClientLevel level, BlockPos feetCell) {
        for (BlockPos p : new BlockPos[]{feetCell, feetCell.above(), feetCell.below()}) {
            if (!level.isLoaded(p)) continue;
            BlockState st = level.getBlockState(p);
            if (st.getBlock() instanceof TntBlock
                    || st.getBlock() instanceof BasePressurePlateBlock
                    || st.is(Blocks.TRIPWIRE)
                    || st.is(Blocks.NETHER_PORTAL)
                    || st.is(Blocks.END_PORTAL)
                    || st.is(Blocks.END_GATEWAY)
                    || st.is(Blocks.LAVA_CAULDRON)
                    || HumanNavigator.isDownwardBubbleColumn(st)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHazardousWalkCell(ClientLevel level, BlockPos feetCell) {
        if (isDeadlyAvoidBlock(level, feetCell)) return true;
        BlockState fSt = level.getBlockState(feetCell);
        BlockState hSt = level.getBlockState(feetCell.above());
        BlockState bSt = level.getBlockState(feetCell.below());
        return isSpaceHazardState(fSt) || isSpaceHazardState(hSt) || isFloorHazardState(bSt);
    }

    private static boolean isSpaceHazardState(BlockState st) {
        return st.is(Blocks.FIRE)
                || st.is(Blocks.SOUL_FIRE)
                || st.is(Blocks.POWDER_SNOW)
                || st.is(Blocks.COBWEB)
                || st.is(Blocks.CACTUS)
                || st.is(Blocks.SWEET_BERRY_BUSH)
                || st.is(Blocks.WITHER_ROSE)
                || st.is(Blocks.CAMPFIRE)
                || st.is(Blocks.SOUL_CAMPFIRE)
                || st.getBlock() instanceof PointedDripstoneBlock;
    }

    private static boolean isFloorHazardState(BlockState st) {
        return st.is(Blocks.FIRE)
                || st.is(Blocks.SOUL_FIRE)
                || st.is(Blocks.POWDER_SNOW)
                || st.is(Blocks.CACTUS)
                || st.is(Blocks.CAMPFIRE)
                || st.is(Blocks.SOUL_CAMPFIRE)
                || st.getBlock() instanceof PointedDripstoneBlock;
    }

    private static boolean isStandingOnOrSteppingOntoMagma(ClientLevel level, LocalPlayer player, double dx, double dz) {
        BlockPos curBelow = player.blockPosition().below();
        if (level.isLoaded(curBelow) && level.getBlockState(curBelow).is(Blocks.MAGMA_BLOCK)) {
            return true;
        }
        BlockPos aheadBelow = BlockPos.containing(
                player.getX() + dx * 0.65,
                player.getY() - 0.35,
                player.getZ() + dz * 0.65);
        return level.isLoaded(aheadBelow) && level.getBlockState(aheadBelow).is(Blocks.MAGMA_BLOCK);
    }

    private static BlockPos findBreakableHazardAhead(ClientLevel level, int[] b, LocalPlayer player, LaneLeg leg) {
        BlockPos feet = player.blockPosition();
        double maxReach = ReachCheck.getPlaceReach(3.8);
        Vec3 eye = player.getEyePosition();
        for (int dist = 1; dist <= 2; dist++) {
            BlockPos cell = feet.offset(leg.dirX() * dist, 0, leg.dirZ() * dist);
            for (BlockPos cand : new BlockPos[]{cell, cell.above()}) {
                if (!level.isLoaded(cand) || isSkipped(cand) || permanentlyUnbreakable.contains(cand)) continue;
                BlockState st = level.getBlockState(cand);
                if (!isSpaceHazardState(st)) continue;
                // Only clear fire anywhere directly in our path; clear solid terrain hazards inside bounds!
                boolean isFire = st.is(Blocks.FIRE) || st.is(Blocks.SOUL_FIRE);
                if (!isFire && (b == null || !isInsideBounds(b, cand))) continue;
                if (eye.distanceTo(Vec3.atCenterOf(cand)) <= maxReach) {
                    return cand.immutable();
                }
            }
        }
        return null;
    }

    private static boolean hasOverheadFallingHazard(ClientLevel level, LocalPlayer player, LaneLeg leg) {
        BlockPos ahead = player.blockPosition().offset(leg.dirX(), 0, leg.dirZ());
        int maxDy = player.getXRot() < 26.0f ? 3 : 2;
        for (int dy = 2; dy <= maxDy; dy++) {
            BlockPos above = ahead.above(dy);
            if (!level.isLoaded(above)) continue;
            BlockState st = level.getBlockState(above);
            if (st.getBlock() instanceof FallingBlock && isBlockExposedToOpen(level, above)) {
                BlockPos underneath = above.below();
                if (level.isLoaded(underneath) && HumanNavigator.isPassableBlock(level, underneath)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean tryHandleSuffocationOrTrappedBlock(Minecraft mc, LocalPlayer player, ClientLevel level) {
        BlockPos eyeBlock = BlockPos.containing(player.getX(), player.getEyeY(), player.getZ());
        BlockPos feetBlock = player.blockPosition();
        BlockPos target = null;

        if (level.isLoaded(eyeBlock)) {
            BlockState es = level.getBlockState(eyeBlock);
            boolean suffocating = !es.isAir() && !es.canBeReplaced()
                    && es.getCollisionShape(level, eyeBlock) == Shapes.block()
                    && es.getDestroySpeed(level, eyeBlock) >= 0.0f;
            boolean trappedInEye = es.is(Blocks.POWDER_SNOW) || es.is(Blocks.COBWEB);
            if (suffocating || trappedInEye) {
                target = eyeBlock;
            }
        }
        if (target == null && level.isLoaded(feetBlock)) {
            BlockState fs = level.getBlockState(feetBlock);
            if (fs.is(Blocks.POWDER_SNOW) || fs.is(Blocks.COBWEB)) {
                target = feetBlock;
            }
        }
        if (target == null) {
            suffocateReactTicks = -1;
            suffocateSlotSettleTicks = 0;
            suffocateTargetPos = null;
            return false;
        }

        if (!target.equals(suffocateTargetPos)) {
            suffocateTargetPos = target.immutable();
            suffocateReactTicks = HumanRhythmEngine.exGaussianTicks(4.2, 1.1, 1.4, 3, 8);
            suffocateAimYaw = player.getYRot() + (float) sampleGaussianClamped(0.0, 6.0, -14.0, 14.0);
            suffocateAimPitch = target.equals(eyeBlock)
                    ? (float) sampleGaussianClamped(-6.0, 3.5, -14.0, 3.0)
                    : (float) sampleGaussianClamped(58.0, 4.0, 49.0, 68.0);
        }

        releaseMoveKeys(mc);
        statusText = "ESCAPING BLOCK";
        if (suffocateReactTicks > 0) {
            suffocateReactTicks--;
            return true;
        }

        BlockState ts = level.getBlockState(target);
        Inventory inv = player.getInventory();
        int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, target, inv, ts);
        if (bestSlot != inv.getSelectedSlot() && !XpBottleRepairController.isToolCriticallyLow(inv.getItem(bestSlot))) {
            releaseLmb(mc);
            HumanHotbarController.stepTowardSlot(player, bestSlot, false);
            suffocateSlotSettleTicks = randomRange(1, 2);
            return true;
        }
        if (suffocateSlotSettleTicks > 0) {
            suffocateSlotSettleTicks--;
            return true;
        }

        // Aim smoothly into the suffocating / trapping block FIRST — never click on the same tick as aiming!
        float dYaw = Mth.wrapDegrees(suffocateAimYaw - player.getYRot());
        float dPitch = suffocateAimPitch - player.getXRot();
        if (Math.abs(dPitch) > 3.5f || Math.abs(dYaw) > 5.0f) {
            HumanLookController.steerSmooth(player, suffocateAimYaw, suffocateAimPitch, 5.5f, 12.0f);
            return true;
        }
        pressLmb(mc);
        trackActiveMiningBlock(mc, player, level);
        lastProgressTick = localTick;
        lastKnownHealth = player.getHealth();
        return true;
    }

    private static boolean tryHandleFireOrLavaEmergency(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        boolean inLava = player.isInLava();
        boolean burning = player.isOnFire() && !player.fireImmune() && !player.isInWater();
        if (!inLava && !burning) {
            extinguishLavaEscapeTicks = 0;
            return false;
        }

        // In Overworld with a Water Bucket on hotbar: smoothly splash water to extinguish fire & obsidianize lava!
        boolean canUseWater = !level.dimension().equals(Level.NETHER);
        int waterSlot = canUseWater ? SurvivalSupplyManager.findHotbarItem(player.getInventory(), Items.WATER_BUCKET) : -1;
        if (waterSlot >= 0) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            extinguishPrevSlot = player.getInventory().getSelectedSlot();
            extinguishWaterPos = null;
            extinguishWaterPlaced = false;
            extinguishTicks = 0;
            extinguishScoopDelay = 0;
            extinguishClickCooldown = 0;
            extinguishSlotSettleTicks = 0;
            extinguishSneakTicks = 0;
            extinguishAimPitch = (float) sampleGaussianClamped(83.6, 1.55, 80.2, 87.2);
            extinguishAimYaw = player.getYRot() + (float) sampleGaussianClamped(0.0, 6.5, -15.0, 15.0);
            extinguishReactTicks = HumanRhythmEngine.exGaussianTicks(4.5, 1.2, 1.5, 3, 9);
            extinguishScoopOffX = sampleGaussianClamped(0.0, 0.08, -0.15, 0.15);
            extinguishScoopOffY = sampleGaussianClamped(0.32, 0.055, 0.22, 0.44);
            extinguishScoopOffZ = sampleGaussianClamped(0.0, 0.08, -0.15, 0.15);
            state = State.EXTINGUISH_FIRE;
            statusText = "EXTINGUISHING";
            tickExtinguishFire(mc, player, level, cfg);
            return true;
        }

        // No water bucket available (or in Nether)
        if (inLava) {
            releaseLmb(mc);
            releaseMoveKeys(mc);
            extinguishLavaEscapeTicks++;
            mc.options.keyDown.setDown(true);
            mc.options.keyJump.setDown(true);
            statusText = "ESCAPING LAVA";
            if (!player.getAbilities().invulnerable
                    && (player.getHealth() <= cfg.minHealthHearts * 2.0f + 4.0f || extinguishLavaEscapeTicks >= 16)) {
                pauseWithNotice(mc, "§c[Sleek] Digger paused — player in lava!");
            }
            return true;
        }

        // On fire without water bucket — pause immediately if health is getting low
        if (!player.getAbilities().invulnerable && player.getHealth() <= cfg.minHealthHearts * 2.0f + 2.0f) {
            pauseWithNotice(mc, "§c[Sleek] Digger paused — player on fire!");
            return true;
        }
        return false;
    }

    private static void tickExtinguishFire(Minecraft mc, LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        extinguishTicks++;
        releaseLmb(mc);
        releaseMoveKeys(mc);
        if (extinguishSneakTicks > 0) {
            extinguishSneakTicks--;
            mc.options.keyShift.setDown(true);
        }
        lastKnownHealth = player.getHealth();
        statusText = extinguishWaterPlaced ? "SCOOPING WATER" : "EXTINGUISHING";

        if (extinguishClickCooldown > 0) {
            extinguishClickCooldown--;
        }

        // Safety abort if in lava and critically low HP, or timed out
        if (extinguishTicks > 75 || (player.isInLava() && !player.getAbilities().invulnerable
                && player.getHealth() <= cfg.minHealthHearts * 2.0f)) {
            finishExtinguishFire(mc, player);
            if (player.isInLava()) {
                pauseWithNotice(mc, "§c[Sleek] Digger paused — player in lava!");
            }
            return;
        }

        Inventory inv = player.getInventory();
        if (!extinguishWaterPlaced) {
            // Already extinguished (e.g. walked into water or rain)
            if (!player.isInLava() && (!player.isOnFire() || player.isInWater())) {
                finishExtinguishFire(mc, player);
                return;
            }
            int waterSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.WATER_BUCKET);
            if (waterSlot < 0) {
                finishExtinguishFire(mc, player);
                return;
            }
            if (inv.getSelectedSlot() != waterSlot) {
                HumanHotbarController.stepTowardSlot(player, waterSlot, false);
                extinguishSlotSettleTicks = randomRange(1, 2);
                return;
            }
            if (extinguishSlotSettleTicks > 0) {
                extinguishSlotSettleTicks--;
                return;
            }
            if (player.isInLava()) {
                mc.options.keyJump.setDown(true);
            }
            // Look smoothly downward near feet with organic human bell-curve steering
            float dYaw = Mth.wrapDegrees(extinguishAimYaw - player.getYRot());
            float dPitch = extinguishAimPitch - player.getXRot();
            if (Math.abs(dPitch) > 3.5f || Math.abs(dYaw) > 6.0f) {
                HumanLookController.steerSmooth(player, extinguishAimYaw, extinguishAimPitch, 10.0f, 14.0f);
                return;
            }
            if (extinguishReactTicks > 0) {
                extinguishReactTicks--;
                return;
            }
            if (extinguishClickCooldown <= 0
                    && mc.hitResult instanceof BlockHitResult bhr
                    && bhr.getType() == HitResult.Type.BLOCK
                    && ReachCheck.isLiveHitWithinReach(player, level, bhr, false)) {
                if (RedstonePlacementRules.isInteractiveBlock(level.getBlockState(bhr.getBlockPos()))
                        && !player.isShiftKeyDown()) {
                    extinguishSneakTicks = Math.max(extinguishSneakTicks, randomRange(3, 5));
                    mc.options.keyShift.setDown(true);
                    return;
                }
                InteractionResult res = HumanPlacer.performLegitUseItemOn(
                        mc, player, bhr, true, true, ClickArbiter.Source.AUTO_DIG);
                if (res.consumesAction()) {
                    extinguishWaterPos = bhr.getBlockPos().relative(bhr.getDirection()).immutable();
                    extinguishWaterPlaced = true;
                    extinguishScoopDelay = HumanRhythmEngine.exGaussianTicks(10.5, 2.5, 2.8, 7, 18);
                    extinguishClickCooldown = randomRange(3, 5);
                }
            }
            return;
        }

        // Phase 2: wait brief human beat until extinguished, then scoop the water source back up!
        if (extinguishScoopDelay > 0) {
            extinguishScoopDelay--;
            return;
        }
        int bucketSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.BUCKET);
        if (bucketSlot < 0 || extinguishWaterPos == null || !level.getFluidState(extinguishWaterPos).isSource()) {
            finishExtinguishFire(mc, player);
            return;
        }
        if (inv.getSelectedSlot() != bucketSlot) {
            HumanHotbarController.stepTowardSlot(player, bucketSlot, false);
            extinguishSlotSettleTicks = randomRange(1, 2);
            return;
        }
        if (extinguishSlotSettleTicks > 0) {
            extinguishSlotSettleTicks--;
            return;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 waterCenter = new Vec3(
                extinguishWaterPos.getX() + 0.5 + extinguishScoopOffX,
                extinguishWaterPos.getY() + extinguishScoopOffY,
                extinguishWaterPos.getZ() + 0.5 + extinguishScoopOffZ);
        float[] ang = computeAngles(eye, waterCenter);
        float dYaw = Mth.wrapDegrees(ang[0] - player.getYRot());
        float dPitch = ang[1] - player.getXRot();
        if (Math.abs(dYaw) > 4.0f || Math.abs(dPitch) > 4.0f) {
            HumanLookController.steerSmooth(player, ang[0], ang[1], 9.5f, 9.5f);
            return;
        }
        if (extinguishClickCooldown <= 0) {
            Vec3 look = player.getViewVector(1.0f);
            double reach = ReachCheck.getPlaceReach(4.2);
            BlockHitResult fluidHit = level.clip(new ClipContext(
                    eye, eye.add(look.scale(reach)), ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player));
            if (fluidHit.getType() == HitResult.Type.BLOCK && fluidHit.getBlockPos().equals(extinguishWaterPos)) {
                // If an interactive block sits behind the water source, sneak steadily for 3-5 ticks so RMB scoops water cleanly!
                if (mc.hitResult instanceof BlockHitResult liveBhr && liveBhr.getType() == HitResult.Type.BLOCK
                        && RedstonePlacementRules.isInteractiveBlock(level.getBlockState(liveBhr.getBlockPos()))
                        && !player.isShiftKeyDown()) {
                    extinguishSneakTicks = Math.max(extinguishSneakTicks, randomRange(3, 5));
                    mc.options.keyShift.setDown(true);
                    return;
                }
                InteractionResult res = HumanPlacer.performLegitUseItemOn(
                        mc, player, fluidHit, true, true, ClickArbiter.Source.AUTO_DIG);
                if (res.consumesAction()) {
                    extinguishClickCooldown = randomRange(3, 5);
                    pauseTicks = HumanRhythmEngine.exGaussianTicks(3.0, 0.9, 1.1, 2, 6);
                    finishExtinguishFire(mc, player);
                }
            }
        }
    }

    private static void finishExtinguishFire(Minecraft mc, LocalPlayer player) {
        releaseMoveKeys(mc);
        int restoreSlot = extinguishPrevSlot;
        clearExtinguishState();
        if (restoreSlot >= 0 && restoreSlot < 9 && player.getInventory().getSelectedSlot() != restoreSlot) {
            pendingToolSlot = restoreSlot;
        }
        state = activeLeg != null ? State.STRAIGHT_LANE : State.PLAN_LAYER;
    }

    private static void clearExtinguishState() {
        extinguishWaterPos = null;
        extinguishWaterPlaced = false;
        extinguishTicks = 0;
        extinguishScoopDelay = 0;
        extinguishClickCooldown = 0;
        extinguishSlotSettleTicks = 0;
        extinguishSneakTicks = 0;
        extinguishPrevSlot = -1;
        extinguishLavaEscapeTicks = 0;
        extinguishAimPitch = 83.5f;
        extinguishAimYaw = 0.0f;
        extinguishReactTicks = 0;
        extinguishScoopOffX = 0.0;
        extinguishScoopOffY = 0.30;
        extinguishScoopOffZ = 0.0;
    }

    private static boolean checkHealthAndDamageSafety(Minecraft mc, LocalPlayer player, SleekConfig cfg) {
        float hp = player.getHealth();
        if (player.getAbilities().invulnerable) {
            lastKnownHealth = hp;
            damageReactDelayTicks = -1;
            lowHpPauseDelayTicks = -1;
            return false;
        }

        // Low-health protection: try auto-eat if safe, otherwise pause after brief natural human reaction beat (instant if critical <= 4 HP)
        if (hp < cfg.minHealthHearts * 2.0f) {
            if (cfg.autoEat && !player.isInLava() && !player.isUnderWater()
                    && SurvivalSupplyManager.tryStartAutoEat(mc, true)) {
                lowHpPauseDelayTicks = -1;
                releaseLmb(mc);
                releaseMoveKeys(mc);
                statusText = "EATING";
                lastKnownHealth = hp;
                return true;
            }
            if (hp > 4.0f) {
                if (lowHpPauseDelayTicks < 0) {
                    lowHpPauseDelayTicks = randomRange(2, 5);
                }
                if (lowHpPauseDelayTicks > 0) {
                    lowHpPauseDelayTicks--;
                    lastKnownHealth = hp;
                    return false;
                }
            }
            lowHpPauseDelayTicks = -1;
            pauseWithNotice(mc, "§c[Sleek] Digger paused — low health!");
            lastKnownHealth = hp;
            return true;
        }
        lowHpPauseDelayTicks = -1;

        if (cfg.pauseOnDamage) {
            if (lastKnownHealth > 0.0f && hp < lastKnownHealth - 0.5f && damageReactDelayTicks < 0) {
                pendingDamageInitialHealth = lastKnownHealth;
                damageReactDelayTicks = HumanRhythmEngine.exGaussianTicks(3.2, 0.9, 1.1, 2, 7);
            }
            if (damageReactDelayTicks >= 0) {
                if (--damageReactDelayTicks < 0) {
                    float initialHp = pendingDamageInitialHealth > 0.0f ? pendingDamageInitialHealth : lastKnownHealth;
                    float lostHp = Math.max(0.0f, initialHp - hp);
                    pendingDamageInitialHealth = -1.0f;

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
                            && (localTick - lastIgnoredFallTick) > 140L;
                    boolean pearlHit = EnderPearlEscapeController.tryConsumeExpectedPearlDamage(lostHp, hp, attackerHit);

                    if (minorFall) {
                        lastIgnoredFallTick = localTick;
                    } else if (!pearlHit) {
                        String msg = (src != null && src.is(DamageTypeTags.IS_FALL))
                                ? "§c[Sleek] Digger paused — fall damage!"
                                : "§c[Sleek] Digger paused — unexpected damage!";
                        pauseWithNotice(mc, msg);
                        lastKnownHealth = hp;
                        return true;
                    }
                }
            }
        }
        lastKnownHealth = hp;
        return false;
    }

    private static boolean tryHandleUnderwaterSafety(Minecraft mc, LocalPlayer player, ClientLevel level) {
        BlockPos feet = player.blockPosition();
        boolean inDownBubble = level.isLoaded(feet) && HumanNavigator.isDownwardBubbleColumn(level.getBlockState(feet));

        if (!player.isUnderWater() && player.getAirSupply() >= 280 && !inDownBubble) {
            if (underwaterSurfacing || waterSurfaceTicks > 0) {
                underwaterSurfacing = false;
                waterSurfaceTicks = 0;
                airPocketAimInit = false;
                airPocketSlotSettleTicks = 0;
                mc.options.keyJump.setDown(false);
                surfaceAirThreshold = randomRange(108, 152);
                airPocketThreshold = randomRange(68, 96);
            }
            return false;
        }

        if (!underwaterSurfacing && ((player.isUnderWater() && player.getAirSupply() < surfaceAirThreshold) || inDownBubble)) {
            underwaterSurfacing = true;
            airPocketAimInit = false;
            releaseLmb(mc);
            releaseMoveKeys(mc);
        }
        if (!underwaterSurfacing) {
            return false;
        }

        waterSurfaceTicks++;
        lastProgressTick = localTick;
        statusText = "SURFACING FOR AIR";

        // 1. Open sky/surface directly overhead and not being dragged down by magma bubbles -> swim straight up!
        if (!inDownBubble && HumanNavigator.hasOpenSkySwimUp(level, feet)) {
            releaseLmb(mc);
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(true);
            return true;
        }

        // 2. Ceiling overhead or downward bubble column -> steer toward nearest open water surface / air pocket!
        BlockPos openExit = HumanNavigator.findOpenWaterSurfaceColumn(level, feet, 14);
        if (openExit != null) {
            releaseLmb(mc);
            HumanNavigator.steerDirectSwim(mc, player, openExit.getX() + 0.5, openExit.getZ() + 0.5);
            boolean headroomClear = HumanNavigator.isTraversableBlock(level, feet.above(2));
            mc.options.keyJump.setDown(headroomClear && openExit.getY() >= feet.getY());
            return true;
        }

        // 3. Completely sealed flooded cavern and air getting critical -> mine an emergency ceiling air pocket!
        if (player.getAirSupply() < airPocketThreshold) {
            BlockPos ceiling = feet.above(2);
            if (level.isLoaded(ceiling)) {
                BlockState cs = level.getBlockState(ceiling);
                if (!cs.isAir() && cs.getDestroySpeed(level, ceiling) >= 0.0f
                        && !isLavaVisiblyDetectable(level, ceiling.above())) {
                    releaseMoveKeys(mc);
                    mc.options.keyJump.setDown(true);
                    statusText = "DIGGING AIR POCKET";
                    if (!airPocketAimInit) {
                        airPocketAimInit = true;
                        airPocketAimYaw = player.getYRot() + (float) sampleGaussianClamped(0.0, 5.5, -12.0, 12.0);
                        airPocketAimPitch = (float) sampleGaussianClamped(-85.8, 1.1, -88.5, -83.0);
                    }
                    int bestSlot = HumanPlacer.findBestToolHotbarSlot(level, ceiling, player.getInventory(), cs);
                    if (bestSlot != player.getInventory().getSelectedSlot()
                            && !XpBottleRepairController.isToolCriticallyLow(player.getInventory().getItem(bestSlot))) {
                        releaseLmb(mc);
                        HumanHotbarController.stepTowardSlot(player, bestSlot, false);
                        airPocketSlotSettleTicks = randomRange(1, 2);
                        return true;
                    }
                    if (airPocketSlotSettleTicks > 0) {
                        airPocketSlotSettleTicks--;
                        return true;
                    }
                    float dYaw = Mth.wrapDegrees(airPocketAimYaw - player.getYRot());
                    float dPitch = airPocketAimPitch - player.getXRot();
                    if (Math.abs(dPitch) > 3.5f || Math.abs(dYaw) > 5.0f) {
                        HumanLookController.steerSmooth(player, airPocketAimYaw, airPocketAimPitch, 5.5f, 13.0f);
                        return true;
                    }
                    pressLmb(mc);
                    return true;
                }
            }
        }

        releaseLmb(mc);
        mc.options.keyJump.setDown(true);
        return true;
    }

    private static boolean trySwapHealthySpareTool(Minecraft mc, LocalPlayer player, ClientLevel level, ItemStack lowHeld) {
        Inventory inv = player.getInventory();
        BlockState refState = activeTargetPos != null && level.isLoaded(activeTargetPos)
                ? level.getBlockState(activeTargetPos)
                : Blocks.STONE.defaultBlockState();

        // 1. Check hotbar for another healthy tool effective on refState (or same item type as lowHeld)
        int curSlot = inv.getSelectedSlot();
        int bestHotbar = -1;
        float bestScore = 1.4f;
        for (int i = 0; i < 9; i++) {
            if (i == curSlot) continue;
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || XpBottleRepairController.isToolCriticallyLow(st)) continue;
            if (st.getItem().toString().contains("sword")) continue;
            float spd = st.getItem().getDestroySpeed(st, refState);
            float score = spd + (st.isCorrectToolForDrops(refState) ? 20.0f : 0.0f)
                    + (st.is(lowHeld.getItem()) ? 10.0f : 0.0f);
            if (score > bestScore) {
                bestScore = score;
                bestHotbar = i;
            }
        }
        if (bestHotbar >= 0) {
            pendingToolSlot = bestHotbar;
            return true;
        }

        // 2. Check main inventory bag (slots 9-35) for a healthy replacement tool and swap it onto the hotbar!
        Item bestBagItem = null;
        float bestBagScore = 1.4f;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || XpBottleRepairController.isToolCriticallyLow(st)) continue;
            if (st.getItem().toString().contains("sword")) continue;
            float spd = st.getItem().getDestroySpeed(st, refState);
            float score = spd + (st.isCorrectToolForDrops(refState) ? 20.0f : 0.0f)
                    + (st.is(lowHeld.getItem()) ? 10.0f : 0.0f);
            if (score > bestBagScore && !SurvivalSupplyManager.isHotbarSwapOnCooldown(st.getItem())) {
                bestBagScore = score;
                bestBagItem = st.getItem();
            }
        }
        return bestBagItem != null && SurvivalSupplyManager.tryStartBagSwap(mc, bestBagItem);
    }

    // ---------------- State: PILLAR_UP (Human jump + look down + pillar out of deep cave/pit falls!) ----------------

    private static boolean beginPillarUp(Minecraft mc, LocalPlayer player, ClientLevel level, int targetY) {
        if (targetY <= player.getBlockY() || targetY - player.getBlockY() > 28) return false;
        BlockPos feet = player.blockPosition();
        if (!level.isLoaded(feet.below()) || !isSolidBridgeSupport(level, feet.below())) return false;
        // Verify overhead column isn't blocked by lava or unbreakable bedrock
        int[] b = getDigBounds();
        for (int y = feet.getY() + 2; y <= targetY + 1; y++) {
            BlockPos p = new BlockPos(feet.getX(), y, feet.getZ());
            if (!level.isLoaded(p)) return false;
            if (HumanNavigator.isUnsafeFluid(level, p) || hasDirectFaceLava(level, p)) return false;
            BlockState st = level.getBlockState(p);
            if (!st.isAir() && !st.canBeReplaced()
                    && (st.getDestroySpeed(level, p) < 0.0f || permanentlyUnbreakable.contains(p)
                    || (b != null && !isInsideBounds(b, p)))) {
                return false;
            }
        }
        Item solidItem = SurvivalSupplyManager.findUsablePlugSolidItem(player, true);
        if (solidItem == null) return false;

        releaseLmb(mc);
        releaseMoveKeys(mc);
        pillarTargetY = targetY;
        pillarItem = solidItem;
        pillarTicks = 0;
        pillarPlacedCount = 0;
        pillarClickCooldown = 0;
        pillarStuckTicks = 0;
        pillarLastY = player.getY();
        pillarPrevSlot = player.getInventory().getSelectedSlot();
        pillarAimPitch = (float) sampleGaussianClamped(86.4, 1.05, 84.0, 88.6);
        pillarAimYaw = player.getYRot() + (float) sampleGaussianClamped(0.0, 5.5, -12.0, 12.0);
        pillarCeilingPitch = -(float) sampleGaussianClamped(85.6, 1.15, 83.2, 88.2);
        pillarCeilingYaw = player.getYRot() + (float) sampleGaussianClamped(0.0, 5.5, -12.0, 12.0);
        pillarCenterTol = sampleGaussianClamped(0.27, 0.03, 0.22, 0.34);
        pillarCenterSettleTicks = 0;
        pillarWasAirborne = !player.onGround();
        pillarJumpPauseTicks = HumanRhythmEngine.exGaussianTicks(2.2, 0.7, 0.9, 1, 5);
        pillarBlocksUntilBreath = randomRange(3, 6);
        pillarPlaceYOffset = sampleGaussianClamped(2.09, 0.045, 2.01, 2.22);
        pillarSkipThisJump = false;
        pillarSlotSettleTicks = 0;
        state = State.PILLAR_UP;
        statusText = "PILLARING OUT";
        return true;
    }

    private static void tickPillarUp(Minecraft mc, LocalPlayer player, ClientLevel level) {
        pillarTicks++;
        statusText = "PILLARING OUT";
        if (pillarClickCooldown > 0) {
            pillarClickCooldown--;
        }

        // Done once we reached targetY and landed cleanly!
        if (player.getBlockY() >= pillarTargetY && player.onGround()) {
            finishPillarUp(mc, player, true);
            return;
        }
        if (pillarTicks > 290 || pillarPlacedCount > 28) {
            finishPillarUp(mc, player, false);
            return;
        }

        if (Math.abs(player.getY() - pillarLastY) < 0.04) {
            pillarStuckTicks++;
        } else {
            pillarStuckTicks = 0;
            pillarLastY = player.getY();
        }
        if (pillarStuckTicks > 56) {
            finishPillarUp(mc, player, false);
            return;
        }

        // Center horizontally on the pillar column before jumping so we never slip off (with natural settle + min Shift hold)
        BlockPos feet = player.blockPosition();
        double dx = (feet.getX() + 0.5) - player.getX();
        double dz = (feet.getZ() + 0.5) - player.getZ();
        double offCenter = Math.hypot(dx, dz);
        if (offCenter > pillarCenterTol && player.onGround()) {
            releaseLmb(mc);
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(true);
            if (minSneakHoldTicks <= 0) {
                minSneakHoldTicks = randomRange(3, 5);
            }
            pillarCenterSettleTicks = Math.max(randomRange(1, 3), minSneakHoldTicks);
            float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            double rel = Math.toRadians(Mth.wrapDegrees(moveYaw - player.getYRot()));
            mc.options.keyUp.setDown(Math.cos(rel) > 0.25);
            mc.options.keyDown.setDown(Math.cos(rel) < -0.25);
            mc.options.keyLeft.setDown(-Math.sin(rel) > 0.25);
            mc.options.keyRight.setDown(-Math.sin(rel) < -0.25);
            return;
        }
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        if (pillarCenterSettleTicks > 0) {
            pillarCenterSettleTicks--;
            mc.options.keyShift.setDown(minSneakHoldTicks > 0);
            mc.options.keyJump.setDown(false);
            return;
        }
        mc.options.keyShift.setDown(false);

        // If a low ceiling block is directly above our head, mine it first!
        BlockPos aboveHead = feet.above(2);
        if (level.isLoaded(aboveHead) && !HumanNavigator.isPassableBlock(level, aboveHead)) {
            mc.options.keyJump.setDown(false);
            BlockState cs = level.getBlockState(aboveHead);
            if (isLavaVisiblyDetectable(level, aboveHead.above()) || hasDirectFaceLava(level, aboveHead)) {
                finishPillarUp(mc, player, false);
                return;
            }
            int toolSlot = HumanPlacer.findBestToolHotbarSlot(level, aboveHead, player.getInventory(), cs);
            if (toolSlot != player.getInventory().getSelectedSlot()
                    && !XpBottleRepairController.isToolCriticallyLow(player.getInventory().getItem(toolSlot))) {
                releaseLmb(mc);
                HumanHotbarController.stepTowardSlot(player, toolSlot, false);
                pillarSlotSettleTicks = randomRange(1, 2);
                return;
            }
            if (pillarSlotSettleTicks > 0) {
                pillarSlotSettleTicks--;
                return;
            }
            float dYawC = Mth.wrapDegrees(pillarCeilingYaw - player.getYRot());
            float dPitch = pillarCeilingPitch - player.getXRot();
            if (Math.abs(dPitch) > 3.5f || Math.abs(dYawC) > 5.0f) {
                HumanLookController.steerSmooth(player, pillarCeilingYaw, pillarCeilingPitch, 4.8f, 12.0f);
                return;
            }
            pressLmb(mc);
            trackActiveMiningBlock(mc, player, level);
            pillarStuckTicks = 0;
            return;
        }
        releaseLmb(mc);

        // Make sure pillar solid block is selected
        Inventory inv = player.getInventory();
        int slot = pillarItem != null ? SurvivalSupplyManager.findHotbarItem(inv, pillarItem) : -1;
        if (slot < 0) {
            Item alt = SurvivalSupplyManager.findUsablePlugSolidItem(player, true);
            if (alt == null) {
                finishPillarUp(mc, player, false);
                return;
            }
            pillarItem = alt;
            slot = SurvivalSupplyManager.findHotbarItem(inv, pillarItem);
            if (slot < 0) {
                mc.options.keyJump.setDown(false);
                SurvivalSupplyManager.tryStartBagSwap(mc, pillarItem);
                return;
            }
        }
        if (inv.getSelectedSlot() != slot) {
            mc.options.keyJump.setDown(false);
            HumanHotbarController.stepTowardSlot(player, slot, false);
            pillarSlotSettleTicks = randomRange(1, 2);
            return;
        }
        if (pillarSlotSettleTicks > 0) {
            pillarSlotSettleTicks--;
            mc.options.keyJump.setDown(false);
            return;
        }

        // Look naturally downward with organic yaw drift + bell-curve steering
        float dYawDown = Mth.wrapDegrees(pillarAimYaw - player.getYRot());
        float dPitch = pillarAimPitch - player.getXRot();
        if (Math.abs(dPitch) > 3.2f || Math.abs(dYawDown) > 5.0f) {
            mc.options.keyJump.setDown(false);
            HumanLookController.steerSmooth(player, pillarAimYaw, pillarAimPitch, 4.6f, 12.0f);
            return;
        }

        // Detect landing edge to insert organic 1-4 tick landing gaps (~65% of landings) — eliminates 0-tick bunny-hop chains!
        boolean onGroundNow = player.onGround();
        if (pillarWasAirborne && onGroundNow) {
            pillarWasAirborne = false;
            if (pillarSkipThisJump) {
                pillarSkipThisJump = false;
                pillarJumpPauseTicks = Math.max(pillarJumpPauseTicks, HumanRhythmEngine.exGaussianTicks(2.2, 0.7, 0.9, 1, 5));
            } else if (RNG.nextDouble() < 0.65) {
                pillarJumpPauseTicks = Math.max(pillarJumpPauseTicks, HumanRhythmEngine.exGaussianTicks(1.5, 0.6, 0.8, 1, 4));
            }
        } else if (!onGroundNow) {
            pillarWasAirborne = true;
        }

        // Brief natural human rhythm pause on landing
        if (pillarJumpPauseTicks > 0 && onGroundNow) {
            pillarJumpPauseTicks--;
            mc.options.keyJump.setDown(false);
            return;
        }

        // Hold Space on ascent / takeoff and release naturally on descent so we don't lock Space at 20Hz!
        boolean holdSpaceNow = onGroundNow || player.getDeltaMovement().y >= 0.0;
        mc.options.keyJump.setDown(holdSpaceNow);
        if (!pillarSkipThisJump && !onGroundNow && pillarClickCooldown <= 0
                && mc.hitResult instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getDirection() == Direction.UP
                && bhr.getBlockPos().getX() == feet.getX()
                && bhr.getBlockPos().getZ() == feet.getZ()
                && player.getY() >= bhr.getBlockPos().getY() + pillarPlaceYOffset
                && player.getY() <= bhr.getBlockPos().getY() + 2.45) {
            InteractionResult res = HumanPlacer.performLegitUseItemOn(
                    mc, player, bhr, false, true, ClickArbiter.Source.AUTO_DIG);
            if (res.consumesAction()) {
                pillarPlacedCount++;
                pillarClickCooldown = HumanRhythmEngine.exGaussianTicks(5.2, 1.2, 1.4, 4, 9);
                pillarStuckTicks = 0;
                pillarPlaceYOffset = sampleGaussianClamped(2.09, 0.045, 2.01, 2.22);
                pillarSkipThisJump = pillarPlacedCount >= 2 && RNG.nextDouble() < 0.10;
                if (--pillarBlocksUntilBreath <= 0) {
                    pillarBlocksUntilBreath = randomRange(3, 6);
                    pillarJumpPauseTicks = HumanRhythmEngine.exGaussianTicks(3.2, 1.0, 1.2, 2, 7);
                    pillarAimPitch = Mth.clamp(pillarAimPitch + (float) sampleGaussianClamped(0.0, 0.9, -2.0, 2.0), 84.0f, 88.6f);
                    pillarAimYaw = pillarAimYaw + (float) sampleGaussianClamped(0.0, 2.5, -5.5, 5.5);
                }
                lastProgressTick = localTick;
            }
        }
    }

    private static void finishPillarUp(Minecraft mc, LocalPlayer player, boolean reached) {
        releaseLmb(mc);
        releaseMoveKeys(mc);
        int restoreSlot = pillarPrevSlot;
        clearPillarState();
        if (restoreSlot >= 0 && restoreSlot < 9 && player.getInventory().getSelectedSlot() != restoreSlot) {
            pendingToolSlot = restoreSlot;
        }
        activeLeg = null;
        activeLayerSpiralBuilt = false;
        laneQueue.clear();
        state = State.PLAN_LAYER;
        if (reached) {
            pauseTicks = HumanRhythmEngine.exGaussianTicks(4.2, 1.1, 1.3, 3, 8);
        }
    }

    private static void clearPillarState() {
        pillarTargetY = Integer.MIN_VALUE;
        pillarItem = null;
        pillarTicks = 0;
        pillarPlacedCount = 0;
        pillarClickCooldown = 0;
        pillarStuckTicks = 0;
        pillarLastY = 0.0;
        pillarPrevSlot = -1;
        pillarAimPitch = 86.5f;
        pillarAimYaw = 0.0f;
        pillarCeilingPitch = -85.5f;
        pillarCeilingYaw = 0.0f;
        pillarCenterTol = 0.27;
        pillarCenterSettleTicks = 0;
        pillarWasAirborne = false;
        pillarJumpPauseTicks = 0;
        pillarBlocksUntilBreath = 4;
        pillarPlaceYOffset = 2.04;
        pillarSkipThisJump = false;
        pillarSlotSettleTicks = 0;
    }

    private static boolean canSafelyDropAt(ClientLevel level, int x, int standY, int z, int targetFloorY) {
        for (int y = standY - 1; y >= targetFloorY; y--) {
            BlockPos p = new BlockPos(x, y, z);
            if (!level.isLoaded(p)) return false;
            if (permanentlyUnbreakable.contains(p)) return false;
            boolean exposed = (y == standY - 1) || isBlockExposedToOpen(level, p);
            if (isLavaVisiblyDetectable(level, p) || hasDirectFaceLava(level, p)) {
                return false;
            }
            if (exposed && (HumanNavigator.isWaterFluid(level, p) || isDeadlyAvoidBlock(level, p))) {
                return false;
            }
        }
        BlockPos support = new BlockPos(x, targetFloorY - 1, z);
        if (!level.isLoaded(support)) return false;
        if (isLavaVisiblyDetectable(level, support) || hasDirectFaceLava(level, support)) {
            return false;
        }
        boolean supportExposed = (standY - targetFloorY <= 1) || isBlockExposedToOpen(level, support);
        if (supportExposed && (isFloorHazardState(level.getBlockState(support)) || HumanNavigator.isPassableBlock(level, support))) {
            return false;
        }
        return true;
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
        return new float[]{yaw, Mth.clamp(pitch, -89.5f, 89.5f)};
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
        if (state.is(Blocks.BEDROCK) || state.is(Blocks.BARRIER) || state.is(Blocks.COMMAND_BLOCK)
                || state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_GATEWAY)
                || state.getBlock() instanceof TntBlock) {
            return false;
        }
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
            if (lmbReengageCooldown > 0) return;
            if (!ClickArbiter.tryAcquireClick(ClickArbiter.Source.AUTO_DIG, "digPress")) {
                return;
            }
            HumanLookController.clearPendingCounts();
            if (mc.player != null) {
                RotationFreeze.pin(mc.player.getYRot(), mc.player.getXRot());
            }
            KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyAttack));
            if (mc.player != null) {
                HumanLookController.applyClickMicroRecoil(mc.player);
            }
        }
        mc.options.keyAttack.setDown(true);
        holdingLmb = true;
    }

    private static void releaseLmb(Minecraft mc) {
        if (holdingLmb) {
            holdingLmb = false;
            lmbReengageCooldown = randomRange(1, 2);
            HumanPlacer.releaseAttackKey(mc);
            if (mc != null && mc.player != null) {
                HumanLookController.applyReleaseMicroLift(mc.player);
            }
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

    private static double sampleGaussianClamped(double mean, double stdDev, double min, double max) {
        double v = mean + RNG.nextGaussian() * stdDev;
        return Mth.clamp(v, min, max);
    }

    /** Skewed still-mouse run length matching real recording (p25=1, p50=3, p75=5, p90=8, p95=12). */
    private static int sampleStillMouseRunTicks() {
        double r = RNG.nextDouble();
        if (r < 0.28) return randomRange(1, 2);
        if (r < 0.72) return randomRange(2, 5);
        if (r < 0.92) return randomRange(5, 9);
        return randomRange(9, 13);
    }

    /** Smooth micro-glide burst length matching real recording (p25=2, p50=2, p75=4, p90=7). */
    private static int sampleMicroGlideTicks() {
        double r = RNG.nextDouble();
        if (r < 0.55) return randomRange(2, 3);
        if (r < 0.88) return randomRange(3, 5);
        return randomRange(5, 7);
    }
}
