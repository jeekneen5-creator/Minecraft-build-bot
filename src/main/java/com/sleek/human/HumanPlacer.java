package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ProtocolTrace;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.RotationFreeze;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.conformance.StationaryGate;
import com.sleek.survival.SurvivalSupplyManager;
import com.sleek.ui.SleekDashboardScreen;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.HangingSignItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

public final class HumanPlacer {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final double BUILD_REACH = 4.25;
    private static final double MAX_CLICK_REACH = 4.45;
    private static final double EYE_HEIGHT = 1.62;
    private static final double CROUCH_EYE_DROP = 0.35;
    private static final double SCAFFOLD_SNEAK_EYE_DROP = CROUCH_EYE_DROP + 0.18;
    private static final double JUMP_EYE_BOOST = 0.86;
    private static final long WALK_PLANNER_BUDGET_NANOS = 7_500_000L;
    private static final long FALLBACK_TICK_BUDGET_NANOS = 9_000_000L;
    private static final int REACHABLE_FLOOD_LIMIT = 1200;
    private static int fallbackCursor = 0;
    private static final AABB FULL_CUBE = new AABB(0, 0, 0, 1, 1, 1);
    private static final double[][] HORIZ_FACE_PTS = {
            {0.50, 0.50}, {0.50, 0.82}, {0.50, 0.93}, {0.50, 0.24}, {0.50, 0.12},
            {0.22, 0.84}, {0.78, 0.84}, {0.22, 0.28}, {0.78, 0.28}
    };
    private static final double[][] VERT_FACE_PTS = {
            {0.50, 0.50}, {0.22, 0.50}, {0.78, 0.50}, {0.50, 0.22}, {0.50, 0.78},
            {0.12, 0.50}, {0.88, 0.50}, {0.50, 0.12}, {0.50, 0.88},
            {0.18, 0.18}, {0.82, 0.82}, {0.18, 0.82}, {0.82, 0.18}
    };
    private static final double[][] THIN_FACE_PTS = {
            {0.50, 0.50}, {0.50, 0.24}, {0.50, 0.76}, {0.24, 0.50}, {0.76, 0.50}
    };
    private static final double[] FLUID_HORIZ_HEIGHTS = {0.50, 0.78, 0.25};
    private static final double[][] SLAB_OFFSETS = {
            {0.50, 0.50}, {0.28, 0.28}, {0.72, 0.72}, {0.28, 0.72}, {0.72, 0.28}
    };
    private static final Direction[] ORDER_TOP_HALF = {
            Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN
    };
    private static final Direction[] ORDER_BOTTOM_HALF = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP
    };

    private enum ActionKind { PLACE, PLACE_WATER, PLACE_LAVA, WATERLOG, CONFIGURE, BREAK_WRONG }

    private record ActionCandidate(
            ActionKind kind,
            BlockPos targetPos,
            BlockState desiredState,
            BlockPos clickedBlockPos,
            Direction clickedFace,
            Vec3 hitPoint,
            Item neededItem,
            boolean needsJump,
            boolean needsSneak,
            double score
    ) {}

    private record SupportHit(BlockPos clickedPos, Direction face, Vec3 hitVec, boolean needsJump, boolean needsSneak) {}

    private record VantageTargetKey(BlockPos vantage, BlockPos target) {}

    private record PendingPlacementCheck(BlockPos pos, BlockState stateBefore, ActionKind kind, long checkAtTick) {}

    private static boolean running = false;
    private static String statusText = "IDLE";
    private static String lastPauseReason = "";
    private static ActionCandidate activeAction = null;
    private static final List<BlockPos> thoughtPathTargets = new ArrayList<>(4);
    private static final List<ActionCandidate> thoughtCandidatesScratch = new ArrayList<>(24);
    private static int activeHotbarSlot = -1;
    private static BlockPos prevPlacedPos = null;
    private static BlockPos lastPlacedPos = null;
    private static Item lastPlacedItem = null;
    private static int lastPlacedLayerY = Integer.MIN_VALUE;
    private static long lastPlacedSectorKey = Long.MIN_VALUE;

    private static BlockPos walkingForTarget = null;
    private static BlockPos walkingToSpot = null;
    private static BlockPos justArrivedForTarget = null;
    private static BlockPos justArrivedSpot = null;
    private static long justArrivedSpotUntilTick = -100;
    private static boolean precisionCenteredCurrentArrival = false;
    private static BlockPos pendingSelfOverhangStepSpot = null;
    private static BlockPos pendingSelfBlockEvacTarget = null;
    private static BlockPos lastAttemptedTargetPos = null;
    private static int activeActionRetryCount = 0;
    private static Vec3 activeWaterAnchor = null;
    private static Direction strafeRowDir = null;
    private static boolean strafeRowWalking = false;
    private static int strafeRowStreak = 0;

    private static int cooldownTicks = 0;
    private static int hotbarSwapDelay = 0;
    private static int aimTicks = 0;
    private static int blockedAimTicks = 0;
    private static int lostLosGraceTicks = 0;
    private static int clickNoOpCount = 0;
    private static int settleTicks = 0;
    private static int requiredSettleTicks = 3;
    private static int miningTicks = 0;
    private static boolean isBreakingActive = false;
    private static int sneakHeldTicks = 0;
    private static int postSneakHoldTicks = 0;
    private static int requiredSneakPreTicks = 2;
    private static long lastInteractionClickTick = -100;
    private static long expectSignGuiUntilTick = -100;
    private static boolean closingSignGui = false;
    private static int unexpectedGuiTicks = 0;
    private static int unexpectedGuiCloseDelay = 8;
    private static int consecutiveBurst = 0;
    private static int blocksUntilMicroBreak = 10;
    private static int blocksUntilFocusShift = 48;
    private static boolean wasPausedLastTick = false;
    private static double preferredVantageDist = 2.35;
    private static final Map<BlockPos, Long> pendingConfirmUntilTick = new HashMap<>();
    private static float focusPaceMult = 1.0f;
    private static long sessionBuildTicks = 0;
    private static long nextShortPauseTick = 700;
    private static long nextMedPauseTick = 3000;
    private static long nextLongAfkTick = 12000;
    private static boolean attackKeyHeldBySleek = false;
    private static BlockPos delayedMisplacePos = null;
    private static long delayedMisplaceNoticeTick = -1;
    private static BlockPos pendingOrientCheckPos = null;
    private static BlockState pendingOrientExpected = null;
    private static boolean activeActionIsLookOnly = false;
    private static int lookOnlyHoldTicks = 0;
    private static long nextAllowedLookOnlyTick = 180;
    private static boolean activeActionIsChangeMind = false;
    private static int changeMindAbortTicks = 0;
    private static long nextAllowedChangeMindTick = 240;
    private static boolean activeActionIsWrongTap = false;
    private static long nextAllowedWrongTapTick = 500;
    private static boolean deepAfkPauseActive = false;
    private static int deepAfkInitialTicks = 0;
    private static int damageReactDelayTicks = -1;
    private static float pendingDamageInitialHealth = -1f;
    private static int hazardReactDelayTicks = -1;
    private static String pendingHazardPauseMessage = null;
    private static long lastIgnoredFallTick = -1000L;
    private static Vec3 lastObservedPlayerPos = null;
    private static int lastObservedPlayerId = -1;
    private static long lastObservedTimeMs = 0L;
    private static int surfaceAirThreshold = 120;
    private static boolean pendingConfigOvershoot = false;
    private static long nextAllowedConfigOvershootTick = 300;
    private static double waterBobTarget = 0.22;
    private static int waterBobTicks = 0;
    private static boolean jumpTriggered = false;
    private static int jumpAirTicks = 0;
    private static int jumpAttempts = 0;
    private static int consecutiveWalkFailures = 0;
    private static long lastProgressTick = 0;
    private static long lastSoftRestartTick = -200;
    private static long lastBlacklistClearTick = -200;
    private static Vec3 stuckAnchorPos = null;
    private static long stuckAnchorTick = 0;
    private static long lastAutoResetTick = -400;
    private static int consecutiveAutoResets = 0;
    private static int progressBlocksSinceAutoReset = 0;
    private static int lastPlacedCountSnapshot = -1;
    private static long intentionalRestUntilTick = -100;
    private static BlockPos trackedWalkGoal = null;
    private static double trackedBestWalkDistSq = Double.MAX_VALUE;
    private static long trackedWalkProgressTick = 0;
    private static long trackedWalkSessionStartTick = -1;
    private static final int AUTO_RESET_COOLDOWN_BLOCKS = 3;
    private static final long MAX_LONG_WALK_SUPPRESS_TICKS = 300L;
    private static float lastKnownHealth = -1f;
    private static long lastDiagLogTick = -200;

    private static BlockPos cachedReachableFeet = null;
    private static long cachedReachableTick = -100;
    private static Set<BlockPos> cachedReachable = null;
    private static boolean cachedReachableComplete = false;

    private static int cachedActiveLayerY = Integer.MAX_VALUE;
    private static int cachedLowestAnyItemLayerY = Integer.MAX_VALUE;
    private static int cachedLowestWithItemLayerY = Integer.MAX_VALUE;
    private static long cachedActiveLayerTick = -100;
    private static long relaxOrderingGuardsUntilTick = -100;

    private static final Map<BlockPos, Long> skippedUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badVantageUntilTick = new HashMap<>();
    private static final Map<VantageTargetKey, Long> badVantageForTargetUntilTick = new HashMap<>();
    private static final Map<BlockPos, Integer> badVantageFailCount = new HashMap<>();
    private static final Map<BlockPos, Long> unwalkableUntilTick = new HashMap<>();
    private static final Map<BlockPos, Integer> breakCountByPos = new HashMap<>();
    private static final Map<BlockPos, Integer> configureClicksByPos = new HashMap<>();
    private static final Map<BlockPos, Integer> noEffectPlaceCount = new HashMap<>();
    private static final List<PendingPlacementCheck> pendingPlacementChecks = new ArrayList<>();
    private static int waterRefillFailStreak = 0;
    private static long waterRefillFailBackoffUntilTick = -100;
    private static BlockPos accidentalMisplacePos = null;
    private static boolean activeActionIsMistake = false;
    private static boolean activeActionIsMissSwing = false;
    private static boolean activeActionIsOrientMistake = false;
    private static long nextAllowedMistakeTick = 400;
    private static long nextAllowedMissSwingTick = 320;
    private static long nextAllowedOrientMistakeTick = 500;
    private static long localTick = 0;

    private HumanPlacer() {}

    public static void start() {
        if (!BlueprintManager.hasPlacement()) return;
        if (AutoDigController.isSessionActive()) {
            AutoDigController.stop();
        }
        running = true;
        lastPauseReason = "";
        SleekClient.setPaused(false);
        StaffSafetyGuard.reset();
        activeAction = null;
        activeHotbarSlot = -1;
        prevPlacedPos = null;
        lastPlacedLayerY = Integer.MIN_VALUE;
        lastPlacedSectorKey = Long.MIN_VALUE;
        walkingForTarget = null;
        walkingToSpot = null;
        justArrivedForTarget = null;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100;
        precisionCenteredCurrentArrival = false;
        pendingSelfOverhangStepSpot = null;
        pendingSelfBlockEvacTarget = null;
        lastAttemptedTargetPos = null;
        activeActionRetryCount = 0;
        activeWaterAnchor = null;
        cachedActiveLayerY = Integer.MAX_VALUE;
        cachedLowestAnyItemLayerY = Integer.MAX_VALUE;
        cachedLowestWithItemLayerY = Integer.MAX_VALUE;
        relaxOrderingGuardsUntilTick = -100;
        accidentalMisplacePos = null;
        lastObservedPlayerPos = null;
        lastObservedPlayerId = -1;
        lastObservedTimeMs = 0L;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        postSneakHoldTicks = 0;
        activeActionIsMistake = false;
        activeActionIsMissSwing = false;
        activeActionIsOrientMistake = false;
        nextAllowedMistakeTick = localTick + HumanRhythmEngine.exponentialTicks(550.0, 320, 950);
        nextAllowedMissSwingTick = localTick + HumanRhythmEngine.exponentialTicks(400.0, 220, 760);
        nextAllowedOrientMistakeTick = localTick + HumanRhythmEngine.exponentialTicks(620.0, 360, 1100);
        skippedUntilTick.clear();
        badVantageUntilTick.clear();
        badVantageForTargetUntilTick.clear();
        badVantageFailCount.clear();
        unwalkableUntilTick.clear();
        breakCountByPos.clear();
        configureClicksByPos.clear();
        noEffectPlaceCount.clear();
        pendingPlacementChecks.clear();
        waterRefillFailStreak = 0;
        waterRefillFailBackoffUntilTick = -100;
        invalidateReachableCache();
        HumanNavigator.clearFailedGoalMemory();
        ScaffoldController.clearBlacklists();
        WaterClutchController.clearBlacklists();
        cooldownTicks = 3;
        aimTicks = 0;
        blockedAimTicks = 0;
        lostLosGraceTicks = 0;
        clickNoOpCount = 0;
        settleTicks = 0;
        miningTicks = 0;
        isBreakingActive = false;
        sneakHeldTicks = 0;
        lastInteractionClickTick = -100;
        expectSignGuiUntilTick = -100;
        closingSignGui = false;
        unexpectedGuiTicks = 0;
        jumpTriggered = false;
        jumpAirTicks = 0;
        jumpAttempts = 0;
        consecutiveWalkFailures = 0;
        lastProgressTick = localTick;
        lastSoftRestartTick = localTick - 200;
        lastBlacklistClearTick = localTick - 200;
        stuckAnchorPos = null;
        stuckAnchorTick = localTick;
        lastAutoResetTick = localTick - 400;
        consecutiveAutoResets = 0;
        progressBlocksSinceAutoReset = 0;
        lastPlacedCountSnapshot = BlueprintManager.getPlacedCount();
        intentionalRestUntilTick = -100;
        trackedWalkGoal = null;
        trackedBestWalkDistSq = Double.MAX_VALUE;
        trackedWalkProgressTick = localTick;
        trackedWalkSessionStartTick = -1;
        consecutiveBurst = 0;
        pendingConfirmUntilTick.clear();
        wasPausedLastTick = false;
        preferredVantageDist = 1.90 + RNG.nextDouble() * 1.35;
        blocksUntilMicroBreak = HumanLookController.exponentialTicks(12.0, 5, 28);
        blocksUntilFocusShift = HumanLookController.exponentialTicks(55.0, 22, 120);
        focusPaceMult = 0.90f + RNG.nextFloat() * 0.25f;
        sessionBuildTicks = 0;
        nextShortPauseTick = localTick + HumanLookController.exponentialTicks(950.0, 360, 2400);
        nextMedPauseTick = localTick + HumanLookController.exponentialTicks(3800.0, 1400, 9600);
        nextLongAfkTick = localTick + HumanLookController.exponentialTicks(15000.0, 6000, 32000);
        delayedMisplacePos = null;
        delayedMisplaceNoticeTick = -1;
        pendingOrientCheckPos = null;
        pendingOrientExpected = null;
        activeActionIsLookOnly = false;
        lookOnlyHoldTicks = 0;
        nextAllowedLookOnlyTick = localTick + HumanRhythmEngine.exponentialTicks(250.0, 120, 520);
        activeActionIsChangeMind = false;
        changeMindAbortTicks = 0;
        nextAllowedChangeMindTick = localTick + HumanRhythmEngine.exponentialTicks(330.0, 170, 680);
        activeActionIsWrongTap = false;
        nextAllowedWrongTapTick = localTick + HumanRhythmEngine.exponentialTicks(670.0, 360, 1280);
        deepAfkPauseActive = false;
        deepAfkInitialTicks = 0;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        hazardReactDelayTicks = -1;
        pendingHazardPauseMessage = null;
        lastObservedPlayerPos = null;
        surfaceAirThreshold = HumanRhythmEngine.exGaussianTicks(118.0, 18.0, 24.0, 80, 195);
        postSneakHoldTicks = 0;
        pendingConfigOvershoot = false;
        nextAllowedConfigOvershootTick = localTick + HumanRhythmEngine.exponentialTicks(410.0, 220, 760);
        statusText = "SCANNING";
        Minecraft mc = Minecraft.getInstance();
        lastKnownHealth = mc.player != null ? mc.player.getHealth() : -1f;
    }

    public static void stop() {
        running = false;
        activeAction = null;
        activeHotbarSlot = -1;
        prevPlacedPos = null;
        walkingForTarget = null;
        walkingToSpot = null;
        justArrivedForTarget = null;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100;
        activeWaterAnchor = null;
        cachedActiveLayerY = Integer.MAX_VALUE;
        cachedLowestAnyItemLayerY = Integer.MAX_VALUE;
        cachedLowestWithItemLayerY = Integer.MAX_VALUE;
        accidentalMisplacePos = null;
        delayedMisplacePos = null;
        delayedMisplaceNoticeTick = -1;
        pendingOrientCheckPos = null;
        pendingOrientExpected = null;
        activeActionIsLookOnly = false;
        lookOnlyHoldTicks = 0;
        activeActionIsChangeMind = false;
        changeMindAbortTicks = 0;
        activeActionIsWrongTap = false;
        deepAfkPauseActive = false;
        deepAfkInitialTicks = 0;
        lastObservedPlayerPos = null;
        lastObservedPlayerId = -1;
        lastObservedTimeMs = 0L;
        damageReactDelayTicks = -1;
        pendingDamageInitialHealth = -1f;
        postSneakHoldTicks = 0;
        activeActionIsMistake = false;
        activeActionIsMissSwing = false;
        activeActionIsOrientMistake = false;
        jumpTriggered = false;
        jumpAirTicks = 0;
        jumpAttempts = 0;
        consecutiveWalkFailures = 0;
        stuckAnchorPos = null;
        trackedWalkGoal = null;
        trackedBestWalkDistSq = Double.MAX_VALUE;
        trackedWalkSessionStartTick = -1;
        consecutiveAutoResets = 0;
        progressBlocksSinceAutoReset = 0;
        lastPlacedCountSnapshot = -1;
        intentionalRestUntilTick = -100;
        isBreakingActive = false;
        expectSignGuiUntilTick = -100;
        closingSignGui = false;
        unexpectedGuiTicks = 0;
        pendingSelfOverhangStepSpot = null;
        pendingSelfBlockEvacTarget = null;
        lastAttemptedTargetPos = null;
        noEffectPlaceCount.clear();
        pendingPlacementChecks.clear();
        waterRefillFailStreak = 0;
        waterRefillFailBackoffUntilTick = -100;
        invalidateReachableCache();
        pendingConfirmUntilTick.clear();
        wasPausedLastTick = false;
        strafeRowDir = null;
        strafeRowWalking = false;
        strafeRowStreak = 0;
        Minecraft mc = Minecraft.getInstance();
        releaseAttackKey(mc);
        HumanNavigator.releaseStrafeKeys(mc);
        if (mc != null && mc.options != null) {
            mc.options.keyUse.setDown(false);
        }
        HumanLookController.resetAll();
        HumanHotbarController.reset();
        HumanNavigator.clearFailedGoalMemory();
        HumanNavigator.stop(mc);
        ScaffoldController.reset(mc);
        WaterClutchController.stop(mc);
        EnderPearlEscapeController.stop(mc);
        SurvivalSupplyManager.stop(mc);
        XpBottleRepairController.reset(mc);
        statusText = "IDLE";
    }

    private static void invalidateReachableCache() {
        cachedReachableFeet = null;
        cachedReachable = null;
        cachedReachableComplete = false;
        cachedReachableTick = -100;
        cachedActiveLayerTick = -100;
        fallbackCursor = 0;
    }

    public static int getActiveLayerYOrDefault(int fallbackY) {
        if (!running || !SleekConfig.get().layerByLayer || cachedActiveLayerY == Integer.MAX_VALUE) {
            return fallbackY;
        }
        return cachedActiveLayerY;
    }

    public static int getActiveLayerYForShaft(LocalPlayer player, ClientLevel level) {
        if (player == null || level == null) return Integer.MAX_VALUE;
        return computeActiveLayerY(player, level);
    }

    public static void notifyBlueprintWorkExternal() {
        lastProgressTick = localTick;
        consecutiveWalkFailures = 0;
        ScaffoldController.notifyBlueprintProgress();
        invalidateReachableCache();
        BlueprintManager.markStatsDirty();
    }

    private static boolean isOrderingGuardRelaxed() {
        return localTick < relaxOrderingGuardsUntilTick;
    }

    private static boolean isBlockedByOrderingGuard(ClientLevel level, BlockPos pos, Inventory inv) {
        return !isOrderingGuardRelaxed() && BlueprintManager.wouldEncloseUnplacedDryBlock(level, pos, inv);
    }

    private static int computeActiveLayerY(LocalPlayer player, ClientLevel level) {
        if (!SleekConfig.get().layerByLayer || !BlueprintManager.hasPlacement()) {
            cachedActiveLayerY = Integer.MAX_VALUE;
            cachedLowestAnyItemLayerY = Integer.MAX_VALUE;
            cachedLowestWithItemLayerY = Integer.MAX_VALUE;
            cachedActiveLayerTick = localTick;
            return Integer.MAX_VALUE;
        }
        if (localTick - cachedActiveLayerTick < 10) {
            return cachedActiveLayerY;
        }

        List<BlueprintManager.PlacedBlock> placedBlocks = BlueprintManager.getPlacedBlocks();
        Inventory inv = player.getInventory();
        int lowestWithItemY = Integer.MAX_VALUE;
        int lowestAnyItemY = Integer.MAX_VALUE;

        for (int i = 0, n = placedBlocks.size(); i < n; i++) {
            BlueprintManager.PlacedBlock pb = placedBlocks.get(i);
            BlockPos worldPos = pb.worldPos();
            if (!level.isLoaded(worldPos)) continue;
            int y = worldPos.getY();
            if (y >= lowestWithItemY && y >= lowestAnyItemY) continue;

            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(worldPos);
            if (BlueprintManager.isBlockSatisfied(level, worldPos, actual, expected)) continue;

            if (RedstonePlacementRules.needsRightClickConfig(actual, expected)) {
                if (y < lowestWithItemY) lowestWithItemY = y;
                if (y < lowestAnyItemY) lowestAnyItemY = y;
                continue;
            }
            if (RedstonePlacementRules.needsWaterlogging(level, worldPos, actual, expected)) {
                if (!level.dimension().equals(Level.NETHER) && BlueprintManager.isWaterReadyToPlace(level, worldPos)) {
                    if (y < lowestAnyItemY) lowestAnyItemY = y;
                    if (SurvivalSupplyManager.hasSpendableWaterBucket(player, level) && y < lowestWithItemY) {
                        lowestWithItemY = y;
                    }
                }
                continue;
            }
            if (RedstonePlacementRules.isWaterSource(expected)) {
                if (!actual.canBeReplaced()) {
                    if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                        if (y < lowestWithItemY) lowestWithItemY = y;
                        if (y < lowestAnyItemY) lowestAnyItemY = y;
                    } else if (actual.is(Blocks.SCAFFOLDING) && !BlueprintManager.isBlueprintScaffolding(worldPos)
                            && !level.dimension().equals(Level.NETHER)
                            && BlueprintManager.isWaterReadyToPlace(level, worldPos)) {
                        if (y < lowestAnyItemY) lowestAnyItemY = y;
                        if (SurvivalSupplyManager.hasSpendableWaterBucket(player, level) && y < lowestWithItemY) {
                            lowestWithItemY = y;
                        }
                    }
                    continue;
                }
                if (!level.dimension().equals(Level.NETHER) && BlueprintManager.isWaterReadyToPlace(level, worldPos)) {
                    if (y < lowestAnyItemY) lowestAnyItemY = y;
                    if (SurvivalSupplyManager.hasSpendableWaterBucket(player, level) && y < lowestWithItemY) {
                        lowestWithItemY = y;
                    }
                }
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                if (!actual.canBeReplaced()) {
                    if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                        if (y < lowestWithItemY) lowestWithItemY = y;
                        if (y < lowestAnyItemY) lowestAnyItemY = y;
                    } else if (actual.is(Blocks.SCAFFOLDING) && !BlueprintManager.isBlueprintScaffolding(worldPos)
                            && BlueprintManager.isLavaReadyToPlace(level, worldPos)) {
                        if (y < lowestAnyItemY) lowestAnyItemY = y;
                        if (SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET) && y < lowestWithItemY) {
                            lowestWithItemY = y;
                        }
                    }
                    continue;
                }
                if (BlueprintManager.isLavaReadyToPlace(level, worldPos)) {
                    if (y < lowestAnyItemY) lowestAnyItemY = y;
                    if (SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET) && y < lowestWithItemY) {
                        lowestWithItemY = y;
                    }
                }
                continue;
            }

            boolean secondSlab = RedstonePlacementRules.needsSecondSlab(actual, expected)
                    || RedstonePlacementRules.needsStackAdd(actual, expected)
                    || RedstonePlacementRules.needsMultifaceAdd(actual, expected);
            if (!secondSlab && !actual.canBeReplaced()) {
                if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                    if (y < lowestWithItemY) lowestWithItemY = y;
                    if (y < lowestAnyItemY) lowestAnyItemY = y;
                } else if (actual.is(Blocks.SCAFFOLDING) && !BlueprintManager.isBlueprintScaffolding(worldPos)
                        && !BlueprintManager.wouldSealUnfilledWater(level, worldPos)
                        && !isBlockedByOrderingGuard(level, worldPos, inv)
                        && (!RedstonePlacementRules.isCeilingDependent(expected) || RedstonePlacementRules.canBlockSurviveAt(level, worldPos, expected))) {
                    Item neededItem = RedstonePlacementRules.getRequiredItem(expected);
                    if (neededItem != Items.AIR) {
                        if (y < lowestAnyItemY) lowestAnyItemY = y;
                        if (SurvivalSupplyManager.hasItemInInventory(inv, neededItem) && y < lowestWithItemY) {
                            lowestWithItemY = y;
                        }
                    }
                }
                continue;
            }

            if (!secondSlab && (BlueprintManager.wouldSealUnfilledWater(level, worldPos)
                    || isBlockedByOrderingGuard(level, worldPos, inv)
                    || (RedstonePlacementRules.isCeilingDependent(expected) && !RedstonePlacementRules.canBlockSurviveAt(level, worldPos, expected))
                    || !RedstonePlacementRules.canBlockSurviveAt(level, worldPos, expected))) {
                continue;
            }
            Item neededItem = RedstonePlacementRules.getRequiredItem(expected);
            if (neededItem == Items.AIR) continue;
            if (y < lowestAnyItemY) lowestAnyItemY = y;
            if (SurvivalSupplyManager.hasItemInInventory(inv, neededItem) && y < lowestWithItemY) {
                lowestWithItemY = y;
            }
        }

        cachedLowestAnyItemLayerY = lowestAnyItemY;
        cachedLowestWithItemLayerY = lowestWithItemY;
        cachedActiveLayerY = Math.min(lowestWithItemY, lowestAnyItemY);
        cachedActiveLayerTick = localTick;
        return cachedActiveLayerY;
    }

    private static Set<BlockPos> getOrComputeReachable(ClientLevel level, BlockPos feetNow) {
        if (cachedReachable != null
                && feetNow.equals(cachedReachableFeet)
                && (localTick - cachedReachableTick) < 25) {
            return cachedReachable;
        }
        cachedReachable = HumanNavigator.floodWalkableArea(level, feetNow, REACHABLE_FLOOD_LIMIT);
        cachedReachableComplete = !HumanNavigator.didLastFloodTimeOut() && cachedReachable.size() < REACHABLE_FLOOD_LIMIT;
        cachedReachableFeet = feetNow.immutable();
        cachedReachableTick = localTick;
        return cachedReachable;
    }

    public static boolean isRunning() { return running && !SleekClient.isPaused(); }
    public static boolean isSessionActive() { return running; }

    public static String getStatusText() {
        if (SleekClient.isPaused()) return "PAUSED";
        if (WaterClutchController.isBusy()) return WaterClutchController.getStatusText();
        if (EnderPearlEscapeController.isBusy()) return EnderPearlEscapeController.getStatusText();
        if (XpBottleRepairController.isActive()) return XpBottleRepairController.getStatusText();
        if (SurvivalSupplyManager.isBusy()) return SurvivalSupplyManager.getStatusText();
        if (ScaffoldController.isBusy()) return ScaffoldController.getStatusText();
        return statusText;
    }

    public static String getLastPauseReason() {
        return lastPauseReason;
    }

    public static void clearLastPauseReason() {
        lastPauseReason = "";
    }

    public static void recordPauseReason(String message) {
        String clean = message == null ? "" : message.replaceAll("§.", "").trim();
        String shortReason = clean
                .replaceFirst("^\\[Sleek\\]\\s*", "")
                .replaceFirst("(?i)^(?:Builder\\s+|Digger\\s+|Emergency\\s+)?Paused\\s*(?:[—\\-:]\\s*)?", "")
                .replaceAll("^\\(|\\)$", "")
                .replaceFirst("!$", "")
                .trim();
        lastPauseReason = shortReason;
        if (!clean.isEmpty()) {
            SleekClient.LOGGER.info("{}", clean);
        }
    }

    public static BlockPos getCurrentTargetPos() {
        return activeAction != null ? activeAction.targetPos() : null;
    }

    public static BlockState getCurrentTargetState() {
        if (activeAction != null && activeAction.desiredState() != null && !activeAction.desiredState().isAir()) {
            return activeAction.desiredState();
        }
        if (walkingForTarget != null) {
            BlockState exp = BlueprintManager.getExpectedState(walkingForTarget);
            if (exp != null && !exp.isAir()) return exp;
        }
        if (lastPlacedPos != null) {
            BlockState exp = BlueprintManager.getExpectedState(lastPlacedPos);
            if (exp != null && !exp.isAir()) return exp;
        }
        return null;
    }

    public record NextBlockDisplay(BlockPos pos, BlockState state, String mode) {}

    public static NextBlockDisplay getNextBlockTargetDisplay() {
        if (activeAction != null && activeAction.desiredState() != null && !activeAction.desiredState().isAir()) {
            String mode = switch (activeAction.kind()) {
                case BREAK_WRONG -> "MINING";
                case CONFIGURE -> "TUNING";
                case WATERLOG, PLACE_WATER -> "WATER";
                case PLACE_LAVA -> "LAVA";
                default -> "BUILDING";
            };
            return new NextBlockDisplay(activeAction.targetPos(), activeAction.desiredState(), mode);
        }
        if (walkingForTarget != null) {
            BlockState exp = BlueprintManager.getExpectedState(walkingForTarget);
            if (exp != null && !exp.isAir()) {
                return new NextBlockDisplay(walkingForTarget, exp, "WALKING");
            }
        }
        if (!thoughtPathTargets.isEmpty()) {
            BlockPos nextPos = thoughtPathTargets.getFirst();
            BlockState exp = BlueprintManager.getExpectedState(nextPos);
            if (exp != null && !exp.isAir()) {
                return new NextBlockDisplay(nextPos, exp, "QUEUED");
            }
        }
        if (AutoDigController.isSessionActive()) {
            Minecraft mc = Minecraft.getInstance();
            BlockPos digPos = AutoDigController.getCurrentTargetPos();
            if (digPos != null && mc != null && mc.level != null) {
                BlockState cur = mc.level.getBlockState(digPos);
                if (!cur.isAir()) {
                    return new NextBlockDisplay(digPos, cur, "MINING");
                }
            }
            BlockPos walkDigPos = AutoDigController.getWalkingForTargetPos();
            if (walkDigPos != null && mc != null && mc.level != null) {
                BlockState cur = mc.level.getBlockState(walkDigPos);
                if (!cur.isAir()) {
                    return new NextBlockDisplay(walkDigPos, cur, "WALKING");
                }
            }
        }
        return null;
    }

    public static List<BlockPos> getThoughtPathTargets() {
        if (AutoDigController.isSessionActive()) {
            return AutoDigController.getThoughtPathTargets();
        }
        return thoughtPathTargets.isEmpty() ? List.of() : List.copyOf(thoughtPathTargets);
    }

    public static void notifyInteractionClick() { lastInteractionClickTick = localTick; }

    public static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || mc.gameMode == null || mc.isPaused()) return;

        // Release synthetic keyAttack hold at tick boundary; active mining re-asserts it below
        if (attackKeyHeldBySleek) {
            mc.options.keyAttack.setDown(false);
            attackKeyHeldBySleek = false;
        }

        sneakHeldTicks = player.isShiftKeyDown() ? (sneakHeldTicks + 1) : 0;

        if (!running) {
            SurvivalSupplyManager.tick(mc);
            return;
        }
        localTick++;
        sessionBuildTicks++;
        ScaffoldController.tickClock();
        WaterClutchController.tickClock();

        // Always halt cleanly on death/dying regardless of pauseOnDamage config
        if (!player.isAlive() || player.getHealth() <= 0.0f) {
            stop();
            return;
        }

        if (SleekClient.isPaused()) {
            wasPausedLastTick = true;
            clearActiveAim(mc);
            HumanNavigator.stop(mc);
            ScaffoldController.pause(mc);
            WaterClutchController.stop(mc);
            EnderPearlEscapeController.stop(mc);
            SurvivalSupplyManager.stop(mc);
            XpBottleRepairController.reset(mc);
            walkingForTarget = null;
            walkingToSpot = null;
            lastObservedPlayerPos = null;
            lastObservedTimeMs = 0L;
            lastKnownHealth = player.getHealth();
            SurvivalSupplyManager.tickPassiveMemory(mc);
            return;
        }

        if (wasPausedLastTick) {
            wasPausedLastTick = false;
            lastPauseReason = "";
            ManualInputGuard.suppressMouseCheckMs(350L);
            BlueprintManager.recomputeStats();
            invalidateReachableCache();
            cooldownTicks = Math.max(cooldownTicks, HumanLookController.logNormalTicks(8.0, 0.35, 5, 16));
        }

        if (mc.gui.screen() instanceof SleekDashboardScreen) {
            HumanNavigator.releaseAllKeys(mc);
            lastObservedPlayerPos = player.position();
            lastObservedPlayerId = player.getId();
            lastObservedTimeMs = System.currentTimeMillis();
            lastKnownHealth = player.getHealth();
            return;
        }

        SleekConfig cfg = SleekConfig.get();

        if (cfg.pauseOnManualInput) {
            String manualReason = ManualInputGuard.detectManualTakeover(mc);
            if (manualReason != null) {
                pauseWithNotice(mc, "§e[Sleek] Paused (" + manualReason + ")");
                return;
            }
        }

        if (WaterClutchController.isBusy() || WaterClutchController.checkEmergencyFall(mc)) {
            if (activeAction != null) clearActiveAim(mc);
            if (ScaffoldController.hasActiveTower() || ScaffoldController.isBusy()) {
                ScaffoldController.reset(mc);
            }
            walkingForTarget = null;
            walkingToSpot = null;
            justArrivedForTarget = null;
            statusText = WaterClutchController.getStatusText();
            WaterClutchController.tick(mc);
            lastKnownHealth = player.getHealth();
            // Keep position synced during planned/emergency descents so landing doesn't look like a teleport
            lastObservedPlayerPos = player.position();
            lastObservedPlayerId = player.getId();
            lastObservedTimeMs = System.currentTimeMillis();
            return;
        }

        // Server-forced teleport, staff/captcha/AFK prompt, face-obstruction, and nearby-player safety guards
        if (cfg.pauseOnTeleport) {
            StaffSafetyGuard.evaluatePendingTeleportSync(player);
            String serverTp = StaffSafetyGuard.consumeTeleportAlert();
            if (serverTp != null) {
                lastObservedPlayerPos = player.position();
                lastObservedPlayerId = player.getId();
                lastObservedTimeMs = System.currentTimeMillis();
                pauseWithNotice(mc, serverTp);
                return;
            }
        } else {
            StaffSafetyGuard.evaluatePendingTeleportSync(player);
            StaffSafetyGuard.consumeTeleportAlert();
        }
        if (cfg.pauseOnServerPrompt) {
            String promptNotice = StaffSafetyGuard.consumePromptAlert();
            if (promptNotice != null) {
                pauseWithNotice(mc, promptNotice);
                return;
            }
            String obsNotice = StaffSafetyGuard.consumeObstructionAlert();
            if (obsNotice != null) {
                pauseWithNotice(mc, obsNotice);
                return;
            }
        } else {
            StaffSafetyGuard.consumePromptAlert();
            StaffSafetyGuard.consumeObstructionAlert();
        }
        if (cfg.pauseOnNearbyPlayer && (localTick % 5 == 0)) {
            AbstractClientPlayer nearby = StaffSafetyGuard.findNearbyRealPlayer(mc, cfg.nearbyPlayerPauseRadius);
            if (nearby != null) {
                pauseWithNotice(mc, "§e[Sleek] Builder paused — nearby player detected (" + nearby.getName().getString() + ")");
                return;
            }
        }

        // Same-dimension sudden teleport / position-jump safety guard: catches small moderator nudges (3+ blocks)
        // while still distinguishing legitimate fast falling, brief lag hitches, respawns, pauses, and clutch drops.
        Vec3 livePos = player.position();
        long nowMs = System.currentTimeMillis();
        int curPlayerId = player.getId();
        if (cfg.pauseOnTeleport && !EnderPearlEscapeController.isExpectedPearlWindowActive()
                && lastObservedPlayerPos != null && lastObservedPlayerId == curPlayerId) {
            long dtMs = Math.max(50L, nowMs - lastObservedTimeMs);
            double dtTicks = Math.min(20.0, dtMs / 50.0);
            double dx = livePos.x - lastObservedPlayerPos.x;
            double dy = livePos.y - lastObservedPlayerPos.y;
            double dz = livePos.z - lastObservedPlayerPos.z;
            double horizDist = Math.hypot(dx, dz);

            double maxLegitHoriz = Math.max(3.2, 2.2 + dtTicks * 0.65);
            boolean legitFastFall = dy < 0.0 && (player.getDeltaMovement().y < -0.45 || player.fallDistance > 2.0);
            double maxLegitUp = Math.max(2.6, 1.8 + dtTicks * 0.50);
            double maxLegitDown = legitFastFall
                    ? Math.max(16.0, 8.0 + dtTicks * 3.8)
                    : Math.max(6.0, 3.5 + dtTicks * 1.2);

            if (horizDist > maxLegitHoriz || dy > maxLegitUp || -dy > maxLegitDown) {
                lastObservedPlayerPos = livePos;
                lastObservedPlayerId = curPlayerId;
                lastObservedTimeMs = nowMs;
                pauseWithNotice(mc, "§e[Sleek] Builder paused — unexpected teleport / position jump detected!");
                return;
            }
        }
        lastObservedPlayerPos = livePos;
        lastObservedPlayerId = curPlayerId;
        lastObservedTimeMs = nowMs;

        if (SurvivalSupplyManager.consumeChestTamperingAlert()) {
            pauseWithNotice(mc, "§e[Sleek] Builder paused — a tagged supply chest was removed!");
            return;
        }
        if (delayedMisplacePos != null && accidentalMisplacePos == null && localTick >= delayedMisplaceNoticeTick) {
            accidentalMisplacePos = delayedMisplacePos;
            delayedMisplacePos = null;
        }
        if (pendingOrientCheckPos != null) {
            BlockState actualPost = level.getBlockState(pendingOrientCheckPos);
            if (!actualPost.canBeReplaced()
                    && !RedstonePlacementRules.isBlockCorrect(level, pendingOrientCheckPos, actualPost, pendingOrientExpected)) {
                accidentalMisplacePos = pendingOrientCheckPos;
            }
            pendingOrientCheckPos = null;
            pendingOrientExpected = null;
        }

        float hp = player.getHealth();
        if (cfg.pauseOnDamage) {
            if (hazardReactDelayTicks >= 0) {
                HumanLookController.tick(player);
                if (--hazardReactDelayTicks < 0) {
                    String msg = pendingHazardPauseMessage != null
                            ? pendingHazardPauseMessage
                            : "§c[Sleek] Emergency Pause — Hazard Detected!";
                    pendingHazardPauseMessage = null;
                    pauseWithNotice(mc, msg);
                }
                lastKnownHealth = hp;
                return;
            }
            boolean inFireOrLava = player.isInLava() || (player.isOnFire() && !player.fireImmune());
            if (inFireOrLava || hp < cfg.minHealthHearts * 2.0f) {
                damageReactDelayTicks = -1;
                pendingDamageInitialHealth = -1f;
                String msg = inFireOrLava
                        ? "§c[Sleek] Emergency Pause — Fire / Lava Hazard!"
                        : "§c[Sleek] Emergency Pause — Low Health!";
                // Keep emergency pause instant when health is already critically low (<= 3 hearts)
                if (hp <= 6.0f) {
                    pauseWithNotice(mc, msg);
                } else {
                    pendingHazardPauseMessage = msg;
                    hazardReactDelayTicks = HumanRhythmEngine.exGaussianTicks(2.0, 0.5, 0.6, 1, 3);
                }
                lastKnownHealth = hp;
                return;
            }
            if (!player.getAbilities().invulnerable && (localTick % 5 == 0)) {
                var creepers = level.getEntitiesOfClass(
                        net.minecraft.world.entity.monster.Creeper.class,
                        player.getBoundingBox().inflate(7.5),
                        c -> c.isAlive() && (c.distanceToSqr(player) <= 5.5 * 5.5
                                || ((c.isIgnited() || c.getSwellDir() > 0) && c.distanceToSqr(player) <= 7.5 * 7.5)));
                if (!creepers.isEmpty()) {
                    var creeper = creepers.getFirst();
                    boolean urgentFuse = creeper.isIgnited() || creeper.getSwellDir() > 0;
                    if (cfg.glanceAtPlayers && player.hasLineOfSight(creeper)) {
                        HumanLookController.aimAt(creeper.getEyePosition());
                        pendingHazardPauseMessage = "§c[Sleek] Emergency Pause — Creeper Nearby!";
                        hazardReactDelayTicks = urgentFuse
                                ? HumanRhythmEngine.exGaussianTicks(1.5, 0.4, 0.5, 1, 2)
                                : HumanRhythmEngine.exGaussianTicks(2.8, 0.7, 0.9, 2, 5);
                    } else {
                        pauseWithNotice(mc, "§c[Sleek] Emergency Pause — Creeper Nearby!");
                    }
                    lastKnownHealth = hp;
                    return;
                }
                var hostiles = level.getEntitiesOfClass(
                        net.minecraft.world.entity.monster.Monster.class,
                        player.getBoundingBox().inflate(4.0),
                        m -> m.isAlive()
                                && !(m instanceof net.minecraft.world.entity.NeutralMob)
                                && m.distanceToSqr(player) <= 3.8 * 3.8
                                && player.hasLineOfSight(m));
                if (!hostiles.isEmpty()) {
                    var hostile = hostiles.getFirst();
                    if (cfg.glanceAtPlayers) {
                        HumanLookController.aimAt(hostile.getEyePosition());
                        pendingHazardPauseMessage = "§c[Sleek] Emergency Pause — Hostile Mob Nearby!";
                        hazardReactDelayTicks = HumanRhythmEngine.exGaussianTicks(2.6, 0.65, 0.8, 2, 5);
                    } else {
                        pauseWithNotice(mc, "§c[Sleek] Emergency Pause — Hostile Mob Nearby!");
                    }
                    lastKnownHealth = hp;
                    return;
                }
            }
            if (lastKnownHealth > 0 && hp < lastKnownHealth - 0.5f && damageReactDelayTicks < 0) {
                pendingDamageInitialHealth = lastKnownHealth;
                damageReactDelayTicks = HumanRhythmEngine.exGaussianTicks(3.0, 0.75, 0.9, 2, 6); // 100-300ms human hit reaction latency & packet sync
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
                    boolean isMinorIsolatedFall = cfg.ignoreMinorFallDamage
                            && !attackerHit
                            && src != null
                            && src.is(DamageTypeTags.IS_FALL)
                            && lostHp <= 4.5f
                            && hp >= cfg.minHealthHearts * 2.0f + 1.0f
                            && (localTick - lastIgnoredFallTick) > 160L;

                    boolean isExpectedPearlHit = EnderPearlEscapeController.tryConsumeExpectedPearlDamage(
                            lostHp, hp, attackerHit);

                    if (isMinorIsolatedFall || isExpectedPearlHit) {
                        if (isMinorIsolatedFall) {
                            lastIgnoredFallTick = localTick;
                            SleekClient.debugLog("[Sleek] Ignored minor fall scrape (-{} HP, now {} HP)",
                                    String.format(Locale.US, "%.1f", lostHp), String.format(Locale.US, "%.1f", hp));
                        } else {
                            SleekClient.debugLog("[Sleek] Ignored own Ender Pearl landing damage (-{} HP, now {} HP)",
                                    String.format(Locale.US, "%.1f", lostHp), String.format(Locale.US, "%.1f", hp));
                        }
                        if (HumanNavigator.isMoving()) {
                            HumanNavigator.softReset(mc);
                            walkingForTarget = null;
                            walkingToSpot = null;
                            justArrivedForTarget = null;
                        }
                    } else {
                        if (attackerHit) {
                            tryGlanceAtNearbyFriend(mc);
                        }
                        String notice = attackerHit
                                ? "§c[Sleek] Emergency Pause — Player / Mob Attack!"
                                : (src != null && src.is(DamageTypeTags.IS_FALL)
                                    ? "§c[Sleek] Emergency Pause — Fall Damage!"
                                    : "§c[Sleek] Emergency Pause — Damage / Health Drop!");
                        pauseWithNotice(mc, notice);
                        lastKnownHealth = hp;
                        return;
                    }
                }
            }
        }
        lastKnownHealth = hp;

        // Survival drowning guard with per-dive randomized breath threshold
        if (!player.isUnderWater() && player.getAirSupply() >= 280) {
            surfaceAirThreshold = HumanRhythmEngine.exGaussianTicksUnpaced(118.0, 22.0, 24.0, 80, 175);
        }
        if (player.isUnderWater() && player.getAirSupply() < surfaceAirThreshold) {
            if (activeAction != null) clearActiveAim(mc);
            if (ScaffoldController.hasActiveTower() || ScaffoldController.isBusy()) {
                ScaffoldController.reset(mc);
            }
            walkingForTarget = null;
            walkingToSpot = null;
            justArrivedForTarget = null;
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

        // Handle Sign GUI right away (even across higher server ping) before supply tasks run,
        // so placing a Sign or Hanging Sign never leaves AbstractSignEditScreen stuck open.
        if (mc.gui.screen() instanceof AbstractSignEditScreen
                && (closingSignGui || localTick <= expectSignGuiUntilTick || (localTick - lastInteractionClickTick) <= 80)) {
            HumanNavigator.releaseAllKeys(mc);
            closingSignGui = true;
            if (unexpectedGuiTicks == 0) {
                float r = RNG.nextFloat();
                if (r < 0.48f) {
                    unexpectedGuiCloseDelay = HumanRhythmEngine.exGaussianTicks(9.0, 1.5, 1.8, 7, 14);
                } else if (r < 0.84f) {
                    unexpectedGuiCloseDelay = HumanRhythmEngine.exGaussianTicks(18.0, 3.0, 3.6, 13, 28);
                } else {
                    unexpectedGuiCloseDelay = HumanRhythmEngine.exGaussianTicks(35.0, 6.0, 7.5, 26, 56);
                }
            }
            if (++unexpectedGuiTicks >= unexpectedGuiCloseDelay) {
                mc.gui.screen().onClose();
                closingSignGui = false;
                expectSignGuiUntilTick = -100;
                unexpectedGuiTicks = 0;
                consecutiveBurst = 0;
                cooldownTicks = HumanRhythmEngine.exGaussianTicks(7.0, 2.2, 3.2, 4, 20);
            }
            return;
        }
        closingSignGui = false;

        if (SurvivalSupplyManager.isBusy()) {
            statusText = SurvivalSupplyManager.getStatusText();
            SurvivalSupplyManager.tick(mc);
            return;
        }

        if (EnderPearlEscapeController.isBusy()) {
            if (activeAction != null) clearActiveAim(mc);
            if (ScaffoldController.hasActiveTower() || ScaffoldController.isBusy()) {
                ScaffoldController.reset(mc);
            }
            walkingForTarget = null;
            walkingToSpot = null;
            justArrivedForTarget = null;
            EnderPearlEscapeController.tick(mc);
            statusText = EnderPearlEscapeController.getStatusText();
            invalidateReachableCache();
            return;
        }

        if (XpBottleRepairController.isActive()) {
            if (activeAction != null) clearActiveAim(mc);
            XpBottleRepairController.tick(mc);
            statusText = XpBottleRepairController.getStatusText();
            return;
        }

        if (mc.gui.screen() != null) {
            HumanNavigator.releaseAllKeys(mc);
            if (player.containerMenu != player.inventoryMenu && !SurvivalSupplyManager.isBusy()) {
                if ((localTick - lastInteractionClickTick) <= 8) {
                    if (unexpectedGuiTicks == 0) unexpectedGuiCloseDelay = HumanRhythmEngine.exGaussianTicks(8.0, 1.4, 1.8, 6, 13);
                    if (++unexpectedGuiTicks >= unexpectedGuiCloseDelay) {
                        player.closeContainer();
                        if (activeAction != null) {
                            skippedUntilTick.put(activeAction.targetPos(), localTick + 160);
                            clearActiveAim(mc);
                        }
                        badVantageUntilTick.put(HumanNavigator.getPlayerFeetPos(player), localTick + 180);
                        unexpectedGuiTicks = 0;
                        cooldownTicks = HumanRhythmEngine.exGaussianTicks(5.0, 1.0, 1.3, 4, 9);
                    }
                } else {
                    // External/server-opened menu (not caused by our click): leave open and pause for the user!
                    unexpectedGuiTicks = 0;
                    pauseWithNotice(mc, "§e[Sleek] Builder paused — external menu opened!");
                }
            } else {
                unexpectedGuiTicks = 0;
            }
            return;
        }
        unexpectedGuiTicks = 0;

        if (activeAction == null && !ScaffoldController.isBusy()) {
            boolean onTower = ScaffoldController.isOnTower();
            if (SurvivalSupplyManager.tryStartAutoEat(mc, !onTower)) {
                statusText = SurvivalSupplyManager.getStatusText();
                return;
            }
            if (onTower && SurvivalSupplyManager.needsFoodFromChest(mc)) {
                ScaffoldController.beginDescendAndLeave(mc);
                statusText = ScaffoldController.getStatusText();
                return;
            }
            if (!onTower && !isBreakingActive && !HumanNavigator.isMoving()
                    && XpBottleRepairController.tryStartRepairIfNeeded(mc, player, activeHotbarSlot)) {
                statusText = XpBottleRepairController.isActive()
                        ? XpBottleRepairController.getStatusText()
                        : SurvivalSupplyManager.getStatusText();
                return;
            }
        }

        if (tickVerifyPendingPlacements(mc, player, level)) {
            return;
        }

        if (checkAndRunAutoRecovery(mc, player, level)) {
            return;
        }

        if (ScaffoldController.isBusy()) {
            statusText = ScaffoldController.getStatusText();
            ScaffoldController.tick(mc);
            invalidateReachableCache();
            return;
        }
        if (activeAction == null && ScaffoldController.ensureAtTop(mc)) {
            statusText = ScaffoldController.getStatusText();
            return;
        }
        if (activeAction == null && ScaffoldController.isSupportAnchorComplete(level)) {
            ScaffoldController.finishSupportAnchor(mc);
            invalidateReachableCache();
            return;
        }

        if (HumanNavigator.isMoving()) {
            statusText = "WALKING";
            if (!HumanNavigator.tick(mc)) {
                // Pre-arrival hotbar preparation + anticipatory gaze during final ~2.2b of safe flat walking
                if (walkingForTarget != null && walkingToSpot != null
                        && !HumanNavigator.isAdjacentToLava(level, HumanNavigator.getPlayerFeetPos(player))) {
                    double remSq = player.position().distanceToSqr(
                            walkingToSpot.getX() + 0.5, walkingToSpot.getY(), walkingToSpot.getZ() + 0.5);
                    if (remSq <= 2.3 * 2.3) {
                        BlockState upcomingExpected = BlueprintManager.getExpectedState(walkingForTarget);
                        if (upcomingExpected != null) {
                            Item upcomingItem = RedstonePlacementRules.getRequiredItem(upcomingExpected);
                            if (upcomingItem != Items.AIR) {
                                int prepSlot = SurvivalSupplyManager.findHotbarItem(player.getInventory(), upcomingItem);
                                if (prepSlot >= 0 && player.getInventory().getSelectedSlot() != prepSlot) {
                                    HumanHotbarController.stepTowardSlot(player, prepSlot, false);
                                }
                            }
                        }
                    }
                    if (!HumanLookController.isActive() && remSq <= 1.35 * 1.35) {
                        HumanLookController.aimAt(Vec3.atCenterOf(walkingForTarget), 0.42);
                    }
                }
                if (HumanLookController.isActive()) {
                    HumanLookController.tick(player);
                }
                return;
            }

            if (HumanNavigator.didLastWalkFail()) {
                if (walkingToSpot != null) badVantageUntilTick.put(walkingToSpot, localTick + 240);
                if (walkingForTarget != null) skippedUntilTick.put(walkingForTarget, localTick + 90);
                justArrivedForTarget = null;
                invalidateReachableCache();
                if (++consecutiveWalkFailures >= 2) {
                    SleekClient.debugLog("[Sleek] Soft-resetting navigation after repeated walk stalls");
                    HumanNavigator.softReset(mc);
                    consecutiveWalkFailures = 0;
                }
            } else {
                consecutiveWalkFailures = 0;
                justArrivedForTarget = walkingForTarget;
                if (walkingToSpot != null) {
                    if (!walkingToSpot.equals(justArrivedSpot)) {
                        precisionCenteredCurrentArrival = false;
                    }
                    justArrivedSpot = walkingToSpot;
                    justArrivedSpotUntilTick = localTick + 45;
                }
            }
            boolean wasAdmireWalk = walkingForTarget == null && walkingToSpot == null && cooldownTicks > 20;
            walkingForTarget = null;
            walkingToSpot = null;
            cooldownTicks = Math.max(cooldownTicks, HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 0.9, 2, 5));
            if (wasAdmireWalk && lastPlacedPos != null) {
                HumanLookController.aimAt(Vec3.atCenterOf(lastPlacedPos).add(0.0, 0.8 + RNG.nextDouble() * 1.4, 0.0));
                statusText = "INSPECTING";
            }
            consecutiveBurst = 0;
            return;
        }

        HumanLookController.tick(player);

        // Decoupled post-click sneak linger (releases crouch cleanly once countdown finishes)
        if (activeAction == null && postSneakHoldTicks > 0) {
            postSneakHoldTicks--;
            boolean keepSneak = postSneakHoldTicks > 0 && !isStandingOnScaffolding(level, player);
            mc.options.keyShift.setDown(keepSneak);
            if (isStandingOnScaffolding(level, player)) {
                postSneakHoldTicks = 0;
                mc.options.keyJump.setDown(false);
            }
        }
        if (cooldownTicks > 0) {
            boolean wasIntentionalRest = deepAfkPauseActive || localTick < intentionalRestUntilTick;
            cooldownTicks--;
            boolean handsOffAfk = deepAfkPauseActive
                    && (deepAfkInitialTicks - cooldownTicks) > 320
                    && cooldownTicks > 65;
            if (cooldownTicks == 0) {
                deepAfkPauseActive = false;
                deepAfkInitialTicks = 0;
                intentionalRestUntilTick = -100;
                // Only reset stall timers when finishing an intentional human rest/AFK break —
                // NEVER on short retry/error/walk-to-water cooldowns, or auto-recovery can never fire!
                if (wasIntentionalRest) {
                    stuckAnchorPos = player.position();
                    stuckAnchorTick = localTick;
                    lastProgressTick = localTick;
                }
            }
            if (!HumanLookController.isActive() && !player.isUsingItem()) {
                HumanLookController.tickIdleOrEating(player, handsOffAfk);
            }
            if (activeWaterAnchor != null && player.isInWater()) {
                HumanNavigator.holdStationInWater(mc, player, activeWaterAnchor.x, activeWaterAnchor.z, 0.16);
            }
            treadWaterIfFloating(mc, player, level);
            return;
        }
        if (activeAction != null && activeHotbarSlot >= 0
                && player.getInventory().getSelectedSlot() != activeHotbarSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, activeHotbarSlot)) {
                if (activeWaterAnchor != null && player.isInWater()) {
                    HumanNavigator.holdStationInWater(mc, player, activeWaterAnchor.x, activeWaterAnchor.z, 0.16);
                }
                treadWaterIfFloating(mc, player, level);
                return;
            }
        }
        if (hotbarSwapDelay > 0) {
            hotbarSwapDelay--;
            if (activeWaterAnchor != null && player.isInWater()) {
                HumanNavigator.holdStationInWater(mc, player, activeWaterAnchor.x, activeWaterAnchor.z, 0.16);
            }
            treadWaterIfFloating(mc, player, level);
            return;
        }

        if (activeAction != null) {
            if (activeActionIsChangeMind) {
                if (++aimTicks >= changeMindAbortTicks) {
                    nextAllowedChangeMindTick = localTick + HumanRhythmEngine.exponentialTicks(300.0, 140, 640);
                    clearActiveAim(mc);
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.2, 1.1, 1.6, 2, 10);
                }
                return;
            }
            if (activeActionIsWrongTap) {
                if (++aimTicks > 24) {
                    clearActiveAim(mc);
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.8, 1.2, 1.8, 3, 11);
                    return;
                }
                if (HumanLookController.isFullySettled(2.4f)) {
                    BlockHitResult tapHit = getStrictCrosshairMatch(mc, activeAction);
                    if (tapHit != null
                            && isSafeMistakeBlock(level.getBlockState(tapHit.getBlockPos()))
                            && (player.isInWater() || StationaryGate.isPlacementReady(player, false))
                            && ClickArbiter.tryAcquireClick(ClickArbiter.Source.MICRO_MISTAKE, "wrongTap")) {
                        // Brief 1-tick accidental left-click tap (not held, zero block break)
                        HumanLookController.clearPendingCounts();
                        RotationFreeze.pin(player.getYRot(), player.getXRot());
                        lastInteractionClickTick = localTick;
                        KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyAttack));
                    }
                    nextAllowedWrongTapTick = localTick + HumanRhythmEngine.exponentialTicks(900.0, 480, 1750);
                    clearActiveAim(mc);
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(6.8, 1.6, 2.4, 4, 15);
                }
                return;
            }
            if (activeActionIsLookOnly) {
                if (++aimTicks > 24) {
                    clearActiveAim(mc);
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.0, 1.0, 1.5, 2, 9);
                    return;
                }
                if (HumanLookController.isFullySettled(2.6f)) {
                    if (--lookOnlyHoldTicks <= 0) {
                        nextAllowedLookOnlyTick = localTick + HumanRhythmEngine.exponentialTicks(240.0, 110, 500);
                        clearActiveAim(mc);
                        cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.4, 1.2, 1.8, 2, 10);
                    }
                }
                return;
            }
            if (activeActionIsMissSwing) {
                if (++aimTicks > 22) {
                    clearActiveAim(mc);
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.8, 1.2, 1.8, 3, 11);
                    return;
                }
                if (HumanLookController.isFullySettled(2.4f)) {
                    if ((mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS)
                            && ClickArbiter.tryAcquireClick(ClickArbiter.Source.MICRO_MISTAKE, "missSwing")) {
                        // Queue vanilla keyAttack -> Minecraft.handleKeybinds() executes startAttack() on MISS natively!
                        HumanLookController.clearPendingCounts();
                        RotationFreeze.pin(player.getYRot(), player.getXRot());
                        lastInteractionClickTick = localTick;
                        KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyAttack));
                    }
                    nextAllowedMissSwingTick = localTick + HumanRhythmEngine.exponentialTicks(640.0, 320, 1280);
                    clearActiveAim(mc);
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(6.6, 1.6, 2.4, 4, 15);
                }
                return;
            }

            BlockState currentWorld = level.getBlockState(activeAction.targetPos());

            if (activeAction.kind() == ActionKind.BREAK_WRONG) {
                if (currentWorld.canBeReplaced() || BlueprintManager.isBlockSatisfied(level, activeAction.targetPos(), currentWorld, activeAction.desiredState())) {
                    ScaffoldController.notifyWorkDoneOnTower();
                    if (activeAction.targetPos().equals(accidentalMisplacePos)) {
                        accidentalMisplacePos = null;
                    } else {
                        int breaks = breakCountByPos.merge(activeAction.targetPos(), 1, Integer::sum);
                        if (breaks >= 2) {
                            badVantageUntilTick.put(HumanNavigator.getPlayerFeetPos(player), localTick + 400);
                            skippedUntilTick.put(activeAction.targetPos(), localTick + 120);
                            SleekClient.debugLog("[Sleek] Avoided repeat break loop on {} — moving to better angle",
                                    activeAction.targetPos().toShortString());
                        }
                    }
                    BlockPos brokenPos = activeAction.targetPos();
                    clearActiveAim(mc);
                    lastProgressTick = localTick;
                    consecutiveWalkFailures = 0;
                    ScaffoldController.notifyBlueprintProgress();
                    SurvivalSupplyManager.notifyBuildProgress();
                    invalidateReachableCache();
                    BlueprintManager.recordBreakEcho(brokenPos, currentWorld);
                    BlueprintManager.markStatsDirty();
                    cooldownTicks = HumanRhythmEngine.exGaussianTicks(5.0, 1.0, 1.3, 4, 9);
                    return;
                }
                tickBreakWrongBlock(mc, player);
                return;
            }

            if (BlueprintManager.isBlockSatisfied(level, activeAction.targetPos(), currentWorld, activeAction.desiredState())) {
                if (activeAction.kind() == ActionKind.CONFIGURE && pendingConfigOvershoot) {
                    // Natural tuning overshoot: 1 extra accidental click past target, then notice & fix cleanly!
                    if (HumanLookController.isFullySettled(2.5f)
                            && (player.isInWater() || StationaryGate.isPlacementReady(player, false))) {
                        BlockHitResult hit = getStrictCrosshairMatch(mc, activeAction);
                        if (hit != null) {
                            InteractionResult ovRes = performLegitUseItemOn(
                                    mc, player, hit, false, false, ClickArbiter.Source.MICRO_MISTAKE);
                            if (ovRes.consumesAction()) {
                                configureClicksByPos.merge(activeAction.targetPos(), 1, Integer::sum);
                                pendingConfigOvershoot = false;
                                nextAllowedConfigOvershootTick = localTick + HumanRhythmEngine.exponentialTicks(980.0, 620, 1650);
                                HumanRhythmEngine.recordMicroError();
                                cooldownTicks = HumanRhythmEngine.exGaussianTicks(7.5, 1.8, 2.5, 5, 16);
                                return;
                            }
                        }
                    }
                }
                pendingConfigOvershoot = false;
                breakCountByPos.remove(activeAction.targetPos());
                configureClicksByPos.remove(activeAction.targetPos());
                lastProgressTick = localTick;
                consecutiveWalkFailures = 0;
                ScaffoldController.notifyBlueprintProgress();
                SurvivalSupplyManager.notifyBuildProgress();
                clearActiveAim(mc);
                return;
            }

            aimTicks++;
            boolean onScaffold = isStandingOnScaffolding(level, player);
            boolean inWater = player.isInWater() && !onScaffold;
            boolean allowNaturalFlow = cfg.naturalFlowPlacement
                    && (cfg.vanillaParity == null || cfg.vanillaParity.allowSoftMotionClicks);

            boolean wantsStrafeRow = cfg.strafeRowBuilding
                    && allowNaturalFlow
                    && !onScaffold
                    && !inWater
                    && !activeAction.needsJump()
                    && !activeAction.needsSneak()
                    && strafeRowDir != null
                    && isSimpleFlowCube(activeAction)
                    && lastPlacedPos != null
                    && activeAction.neededItem() == lastPlacedItem
                    && isStepInDirection(lastPlacedPos, activeAction.targetPos(), strafeRowDir)
                    && player.getEyePosition().distanceToSqr(activeAction.hitPoint()) <= 14.5;

            if (inWater) {
                if (strafeRowWalking) {
                    HumanNavigator.releaseStrafeKeys(mc);
                    strafeRowWalking = false;
                }
                if (activeWaterAnchor == null) activeWaterAnchor = player.position();
                HumanNavigator.holdStationInWater(mc, player, activeWaterAnchor.x, activeWaterAnchor.z, 0.16);
                treadWaterIfFloating(mc, player, level);
                if (!activeAction.needsSneak()) mc.options.keyShift.setDown(false);
            } else {
                if (activeAction.needsSneak() && !onScaffold) {
                    mc.options.keyShift.setDown(true);
                } else if (!onScaffold) {
                    postSneakHoldTicks = 0;
                    mc.options.keyShift.setDown(false);
                }
                if (wantsStrafeRow) {
                    double targetX = player.getX() + strafeRowDir.getStepX() * 1.1;
                    double targetZ = player.getZ() + strafeRowDir.getStepZ() * 1.1;
                    strafeRowWalking = HumanNavigator.applyStrafeToward(mc, player, level, targetX, targetZ, 0.20);
                } else if (strafeRowWalking) {
                    HumanNavigator.releaseStrafeKeys(mc);
                    strafeRowWalking = false;
                }
                if (!onScaffold && !activeAction.needsJump() && !strafeRowWalking) {
                    boolean allowSneakBrake = activeAction.needsSneak()
                            || !(activeAction.desiredState().getBlock() instanceof ChestBlock);
                    if (!StationaryGate.isPlacementReady(player, false, allowNaturalFlow)) {
                        HumanNavigator.applyIceBrakeIfSliding(mc, player, activeAction.needsSneak(), allowSneakBrake);
                    } else {
                        HumanNavigator.releaseIceBrakeKeys(mc);
                    }
                }

                if (activeAction.needsJump() && !onScaffold) {
                    boolean readyToLaunch = (jumpAttempts == 0)
                            ? HumanLookController.isFullySettled()
                            : HumanLookController.isAirborneTrackingReady();
                    if (jumpTriggered && !player.onGround()) {
                        jumpAirTicks++;
                        mc.options.keyJump.setDown(false);
                    } else if (jumpTriggered && player.onGround() && jumpAirTicks >= 4) {
                        // Landed after a missed jump-place: retry once cleanly, then fall back to walking/scaffolding
                        mc.options.keyJump.setDown(false);
                        if (jumpAttempts < 2) {
                            jumpTriggered = false;
                            jumpAirTicks = 0;
                            settleTicks = 0;
                        } else {
                            badVantageUntilTick.put(HumanNavigator.getPlayerFeetPos(player), localTick + 240);
                            skippedUntilTick.put(activeAction.targetPos(), localTick + 65);
                            clearActiveAim(mc);
                            if (!ScaffoldController.isOnTower()) {
                            Set<BlockPos> reach = getOrComputeReachable(level, HumanNavigator.getPlayerFeetPos(player));
                            tryWalkToBestBlueprintSpot(player, level, cfg, reach, cachedReachableComplete);
                        }
                            return;
                        }
                    } else if (!jumpTriggered && player.onGround() && readyToLaunch) {
                        mc.options.keyJump.setDown(true);
                        jumpTriggered = true;
                        jumpAttempts++;
                        jumpAirTicks = 0;
                    } else {
                        mc.options.keyJump.setDown(false);
                    }
                } else if (!onScaffold) {
                    mc.options.keyJump.setDown(false);
                }
            }

            boolean waitingForJumpTakeoff = activeAction.needsJump() && !onScaffold && !inWater && player.onGround();
            boolean scaffoldSneakTransition = onScaffold && activeAction.needsSneak() && sneakHeldTicks > 0;
            boolean aimReady = !waitingForJumpTakeoff
                    && (((activeAction.needsJump() && !player.onGround()) || inWater || scaffoldSneakTransition)
                    ? HumanLookController.isAirborneTrackingReady()
                    : ((requiredSettleTicks == 0 || (allowNaturalFlow && requiredSettleTicks <= 1))
                    ? HumanLookController.isClickWindowReady(2.2f)
                    : HumanLookController.isFullySettled()));

            if (aimReady) {
                // Uses strictly synchronized mc.hitResult (refreshed via gameRenderer.pick(1.0F) after flush)
                BlockHitResult liveCrosshair = getStrictCrosshairMatch(mc, activeAction);
                if (liveCrosshair != null) {
                    lostLosGraceTicks = 0;
                    blockedAimTicks = 0;
                    if (onScaffold && activeAction.needsSneak()) {
                        // Never hover-sneak (Shift+Space) on Bamboo Scaffolding: causes GrimAC GroundSpoof!
                        // Abandon this scaffolding angle so the planner uses a non-sneak face or solid temp vantage.
                        mc.options.keyShift.setDown(false);
                        mc.options.keyJump.setDown(false);
                        markBadVantageForTarget(HumanNavigator.getPlayerFeetPos(player), activeAction.targetPos(), 160);
                        clearActiveAim(mc);
                        return;
                    } else {
                        if (inWater && activeAction.needsSneak()) {
                            mc.options.keyShift.setDown(true);
                        }
                        if (activeAction.needsSneak() && sneakHeldTicks < requiredSneakPreTicks) return;
                        if (!activeAction.needsSneak()
                                && activeAction.kind() == ActionKind.PLACE
                                && activeAction.desiredState().getBlock() instanceof ChestBlock
                                && player.isShiftKeyDown()) {
                            postSneakHoldTicks = 0;
                            mc.options.keyShift.setDown(false);
                            if (aimTicks < 10) return;
                            badVantageUntilTick.put(HumanNavigator.getPlayerFeetPos(player), localTick + 240);
                            skippedUntilTick.put(activeAction.targetPos(), localTick + 50);
                            clearActiveAim(mc);
                            if (!ScaffoldController.isOnTower()) {
                                Set<BlockPos> reach = getOrComputeReachable(level, HumanNavigator.getPlayerFeetPos(player));
                                tryWalkToBestBlueprintSpot(player, level, cfg, reach, cachedReachableComplete);
                            }
                            return;
                        }
                    }

                    boolean isPartnerChestMerge = activeAction.kind() == ActionKind.PLACE
                            && RedstonePlacementRules.isPartnerChestSideMerge(level, activeAction.targetPos(),
                            activeAction.desiredState(), liveCrosshair.getBlockPos(),
                            liveCrosshair.getDirection(), activeAction.needsSneak());

                    boolean liveHalfMismatch = false;
                    if (activeAction.kind() == ActionKind.PLACE
                            && !RedstonePlacementRules.needsSecondSlab(currentWorld, activeAction.desiredState())
                            && liveCrosshair.getDirection().getAxis().isHorizontal()) {
                        double fracY = liveCrosshair.getLocation().y - liveCrosshair.getBlockPos().getY();
                        if (RedstonePlacementRules.wantsTopHalf(activeAction.desiredState()) && fracY <= 0.5) liveHalfMismatch = true;
                        else if (RedstonePlacementRules.wantsBottomHalf(activeAction.desiredState()) && fracY >= 0.5) liveHalfMismatch = true;
                    }

                    boolean liveHingeMismatch = activeAction.kind() == ActionKind.PLACE
                            && !RedstonePlacementRules.matchesDoorHinge(level, activeAction.targetPos(),
                            activeAction.desiredState(), liveCrosshair.getLocation());

                    if (activeAction.kind() == ActionKind.PLACE
                            && !activeActionIsOrientMistake
                            && !RedstonePlacementRules.needsSecondSlab(currentWorld, activeAction.desiredState())
                            && !isPartnerChestMerge
                            && (liveHalfMismatch || liveHingeMismatch
                            || !RedstonePlacementRules.willLivePlayerPlaceCorrectly(player, activeAction.desiredState(), liveCrosshair.getDirection()))) {
                        if (aimTicks < 14 && activeAction.needsSneak() && !onScaffold && !player.isCrouching()) return;
                        if (activeAction.needsJump() && !player.onGround()) return;
                        if (tryInPlaceReAimAction(mc, player, level, activeAction, true)) {
                            return;
                        }
                        markBadVantageForTarget(HumanNavigator.getPlayerFeetPos(player), activeAction.targetPos(), 180);
                        skippedUntilTick.put(activeAction.targetPos(), localTick + 45);
                        clearActiveAim(mc);
                        if (!ScaffoldController.isOnTower()) {
                            Set<BlockPos> reach = getOrComputeReachable(level, HumanNavigator.getPlayerFeetPos(player));
                            tryWalkToBestBlueprintSpot(player, level, cfg, reach, cachedReachableComplete);
                        }
                        return;
                    }

                    if (!(onScaffold && activeAction.needsSneak())) {
                        settleTicks++;
                    }
                    int neededSettle = (onScaffold && activeAction.needsSneak())
                            ? requiredSettleTicks : ((activeAction.needsJump() || inWater) ? 1 : requiredSettleTicks);

                    if (settleTicks >= neededSettle) {
                        boolean moveReady = activeAction.needsJump() || inWater
                                || (strafeRowWalking
                                ? StationaryGate.isStrafePlaceReady(player)
                                : StationaryGate.isPlacementReady(player, onScaffold, allowNaturalFlow));
                        if (!moveReady) {
                            if (strafeRowWalking) {
                                HumanNavigator.releaseStrafeKeys(mc);
                                strafeRowWalking = false;
                            }
                            if (!onScaffold) {
                                boolean allowSneakBrake = activeAction.needsSneak()
                                        || !(activeAction.desiredState().getBlock() instanceof ChestBlock);
                                HumanNavigator.applyIceBrakeIfSliding(mc, player, activeAction.needsSneak(), allowSneakBrake);
                            }
                            return;
                        }
                        HumanNavigator.releaseIceBrakeKeys(mc);
                        if (ProtocolTrace.isUnconfirmedSupport(activeAction.clickedBlockPos())) {
                            return;
                        }
                        // Live pre-click self-intersection guard: catches crouching/bobbing/coasting drift,
                        // second-slab merges underfoot, and open-state doors/gates/trapdoors that vanilla places closed!
                        if (activeAction.kind() == ActionKind.PLACE
                                && wouldPlacementIntersectPlayer(level, player, activeAction.targetPos(), currentWorld, activeAction.desiredState())) {
                            BlockPos blockedPos = activeAction.targetPos().immutable();
                            postSneakHoldTicks = 0;
                            mc.options.keyShift.setDown(false);
                            clearActiveAim(mc);
                            if (!ScaffoldController.isOnTower() && tryEvacuateSelfFromTarget(mc, player, level, blockedPos)) {
                                return;
                            }
                            markBadVantageForTarget(HumanNavigator.getPlayerFeetPos(player), blockedPos, 160);
                            skippedUntilTick.put(blockedPos, localTick + 45);
                            return;
                        }
                        if (!executeLegitClick(mc, player, activeAction, liveCrosshair)) {
                            if (hotbarSwapDelay > 0 || ClickArbiter.wasDeferredLastAttempt()) return;
                            if (++clickNoOpCount >= 3) {
                                if (tryInPlaceReAimAction(mc, player, level, activeAction, true)) {
                                    return;
                                }
                                markBadVantageForTarget(HumanNavigator.getPlayerFeetPos(player), activeAction.targetPos(), 160);
                                skippedUntilTick.put(activeAction.targetPos(), localTick + 50);
                                clearActiveAim(mc);
                            } else {
                                cooldownTicks = HumanRhythmEngine.exGaussianTicks(3.8, 0.9, 1.2, 2, 7);
                            }
                            return;
                        }
                        int confirmTicks = computePingConfirmTicks(mc, player);
                        lastAttemptedTargetPos = activeAction.targetPos().immutable();
                        if (activeAction.kind() != ActionKind.CONFIGURE) {
                            pendingConfirmUntilTick.put(activeAction.targetPos().immutable(), localTick + confirmTicks);
                            if (!activeActionIsMistake && !activeActionIsOrientMistake) {
                                pendingPlacementChecks.add(new PendingPlacementCheck(
                                        activeAction.targetPos().immutable(),
                                        currentWorld,
                                        activeAction.kind(),
                                        localTick + Math.min(26, Math.max(5, confirmTicks + 2))
                                ));
                            }
                        } else {
                            lastProgressTick = localTick;
                            consecutiveWalkFailures = 0;
                        }
                        clickNoOpCount = 0;
                        // Defer ScaffoldController/SurvivalSupplyManager progress resets until world change is confirmed
                        // (tickVerifyPendingPlacements), so rejected/no-op clicks don't wipe chest or scaffold backoffs.
                        invalidateReachableCache();
                        if (activeAction.needsSneak()) {
                            if (onScaffold) {
                                // Keep shift held 1 tick so vanilla handleKeybinds() processes queued keyUse while sneaking
                                postSneakHoldTicks = 1;
                            } else {
                                // Wide skewed linger: allows holding Shift continuously across multiple adjacent sneak blocks
                                postSneakHoldTicks = RNG.nextFloat() < 0.24f
                                        ? HumanRhythmEngine.exGaussianTicks(19.0, 3.8, 4.6, 13, 32)
                                        : HumanRhythmEngine.exGaussianTicks(6.5, 2.2, 2.8, 3, 15);
                            }
                        }
                        if (activeAction.kind() == ActionKind.CONFIGURE) {
                            int clicks = configureClicksByPos.merge(activeAction.targetPos(), 1, Integer::sum);
                            int maxClicks = (activeAction.desiredState().getBlock() instanceof NoteBlock) ? 32 : 8;
                            BlueprintManager.recordPlacementEcho(activeAction.targetPos(), activeAction.desiredState());
                            BlueprintManager.markStatsDirty();
                            if (clicks >= maxClicks) {
                                SleekClient.debugLog("[Sleek] Skipping un-configurable block at {} after {} clicks",
                                        activeAction.targetPos().toShortString(), clicks);
                                skippedUntilTick.put(activeAction.targetPos(), localTick + 400);
                                configureClicksByPos.remove(activeAction.targetPos());
                                clearActiveAim(mc);
                                cooldownTicks = 4;
                                return;
                            }
                            aimTicks = 0;
                            settleTicks = 0;
                            requiredSettleTicks = HumanRhythmEngine.exGaussianTicks(2.6, 0.65, 0.8, 2, 5);
                            cooldownTicks = HumanRhythmEngine.exGaussianTicks(4.6, 0.9, 1.2, 4, 8);
                            return;
                        }

                        if (activeActionIsMistake) {
                            BlockPos strayAt = activeAction.targetPos();
                            activeActionIsMistake = false;
                            nextAllowedMistakeTick = localTick + HumanRhythmEngine.exponentialTicks(860.0, 520, 1480);
                            clearActiveAim(mc);
                            if (delayedMisplacePos == null && RNG.nextFloat() < 0.45f) {
                                // Notice & clean up a stray misclick 3–75s later (mix of short & longer delayed discoveries)
                                long deferTicks = RNG.nextFloat() < 0.35f
                                        ? HumanRhythmEngine.exponentialTicks(880.0, 380, 1750)
                                        : HumanRhythmEngine.exponentialTicks(130.0, 60, 260);
                                delayedMisplacePos = strayAt;
                                delayedMisplaceNoticeTick = localTick + deferTicks;
                                cooldownTicks = HumanRhythmEngine.exGaussianTicks(5.8, 1.4, 1.8, 4, 11);
                            } else {
                                accidentalMisplacePos = strayAt;
                                cooldownTicks = HumanRhythmEngine.exGaussianTicks(13.5, 2.6, 3.4, 9, 23);
                            }
                            return;
                        }
                        if (activeActionIsOrientMistake) {
                            // Verify post-handleKeybinds() state on next tick instead of pre-tick state
                            pendingOrientCheckPos = activeAction.targetPos().immutable();
                            pendingOrientExpected = activeAction.desiredState();
                            activeActionIsOrientMistake = false;
                            nextAllowedOrientMistakeTick = localTick + HumanRhythmEngine.exponentialTicks(980.0, 620, 1650);
                            clearActiveAim(mc);
                            cooldownTicks = HumanRhythmEngine.exGaussianTicks(12.2, 2.2, 2.8, 9, 20);
                            return;
                        }

                        Item placedItem = activeAction.neededItem();
                        BlockState placedState = activeAction.desiredState();
                        BlockPos placedAt = activeAction.targetPos();
                        boolean sameMaterial = placedItem == lastPlacedItem;
                        boolean adjacentBlock = lastPlacedPos != null && placedAt.distManhattan(lastPlacedPos) <= 2;
                        boolean advancedLayer = lastPlacedLayerY != Integer.MIN_VALUE && placedAt.getY() > lastPlacedLayerY;
                        long sectorKey = (((long) (placedAt.getX() >> 3)) << 32) ^ ((placedAt.getZ() >> 3) & 0xFFFFFFFFL);
                        boolean switchedSector = lastPlacedSectorKey != Long.MIN_VALUE && sectorKey != lastPlacedSectorKey;

                        Direction stepDir = cardinalStepDirection(lastPlacedPos, placedAt);
                        boolean continuingRow = sameMaterial && stepDir != null && placedState.getBlock() != null
                                && RedstonePlacementRules.getBuildPhasePriority(placedState) <= 2;
                        if (continuingRow && stepDir == strafeRowDir) {
                            strafeRowStreak++;
                        } else if (continuingRow && prevPlacedPos != null && cardinalStepDirection(prevPlacedPos, lastPlacedPos) == stepDir) {
                            strafeRowDir = stepDir;
                            strafeRowStreak = 2;
                        } else {
                            strafeRowDir = null;
                            strafeRowStreak = 0;
                        }

                        prevPlacedPos = lastPlacedPos;
                        lastPlacedPos = placedAt;
                        lastPlacedItem = placedItem;
                        lastPlacedLayerY = placedAt.getY();
                        lastPlacedSectorKey = sectorKey;
                        clearActiveAim(mc);
                        HumanLookController.applyClickMicroRecoil(player);
                        BlueprintManager.recordPlacementEcho(placedAt, placedState);
                        BlueprintManager.markStatsDirty();

                        if (cfg.microMistakes && !onScaffold && accidentalMisplacePos == null
                                && localTick >= nextAllowedMistakeTick
                                && RNG.nextFloat() < HumanRhythmEngine.getMisplaceMistakeProb()
                                && tryQueueSafeMicroMistake(player, level, placedAt, placedState, placedItem)) {
                            strafeRowDir = null;
                            strafeRowStreak = 0;
                            HumanRhythmEngine.recordMicroError();
                            return;
                        }

                        scheduleOrganicHumanDelay(mc, cfg, sameMaterial && adjacentBlock);
                        if (cfg.strafeRowBuilding && allowNaturalFlow && strafeRowDir != null
                                && strafeRowStreak >= 2 && strafeRowStreak <= 8
                                && !deepAfkPauseActive && cooldownTicks <= 12) {
                            cooldownTicks = Math.min(cooldownTicks, HumanRhythmEngine.exGaussianTicks(3.2, 0.9, 1.0, 2, 7));
                        } else if (strafeRowStreak > 8) {
                            strafeRowStreak = 0;
                            strafeRowDir = null;
                        }
                        // Add cognitive transition breathers for new Y-layers, new 8x8 build sectors, or material switches
                        if (cooldownTicks < 18) {
                            if (advancedLayer) {
                                consecutiveBurst = 0;
                                cooldownTicks += HumanRhythmEngine.layerTransitionBreathTicks();
                            } else if (switchedSector) {
                                consecutiveBurst = 0;
                                cooldownTicks += HumanRhythmEngine.chunkCompletionBreathTicks();
                            } else if (!sameMaterial) {
                                boolean complex = RedstonePlacementRules.getBuildPhasePriority(placedState) >= 3;
                                cooldownTicks += HumanRhythmEngine.materialSwitchCostTicks(complex);
                            }
                        }
                    }
                    return;
                } else {
                    if (onScaffold || inWater) {
                        mc.options.keyShift.setDown(false);
                        if (onScaffold) mc.options.keyJump.setDown(false);
                    }

                    boolean waitingForCrouch = activeAction.needsSneak() && !onScaffold && !player.isCrouching() && aimTicks < 12;
                    if (!activeAction.needsJump() && !waitingForCrouch && ++blockedAimTicks >= 10) {
                        if (activeActionIsMistake) {
                            activeActionIsMistake = false;
                            clearActiveAim(mc);
                            return;
                        }
                        HitResult hr = mc.hitResult;
                        if (hr instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                            BlockPos obsPos = bhr.getBlockPos();
                            BlockState obsState = level.getBlockState(obsPos);
                            if (!obsPos.equals(activeAction.clickedBlockPos())
                                    && RedstonePlacementRules.isReplaceableObstacle(level, obsPos, obsState)
                                    && ReachCheck.isLiveHitWithinReach(player, level, bhr, true)
                                    && (inWater || StationaryGate.isPlacementReady(player, onScaffold))) {
                                performLegitAttackBlock(mc, player, obsPos, bhr.getDirection(), true, ClickArbiter.Source.HUMAN_PLACER);
                                blockedAimTicks = 0;
                                cooldownTicks = HumanRhythmEngine.exGaussianTicks(3.6, 0.85, 1.0, 3, 7);
                                return;
                            }
                            if (!obsPos.equals(activeAction.clickedBlockPos())
                                    && obsState.is(Blocks.SCAFFOLDING)
                                    && !BlueprintManager.isBlueprintScaffolding(obsPos)
                                    && !ScaffoldController.isOnTower()) {
                                clearActiveAim(mc);
                                Set<BlockPos> reach = getOrComputeReachable(level, HumanNavigator.getPlayerFeetPos(player));
                                if (ScaffoldController.tryPlanBreakBlockingColumn(mc, obsPos, true, reach, cachedReachableComplete)) {
                                    statusText = ScaffoldController.getStatusText();
                                    return;
                                }
                            }
                        }
                        if (tryInPlaceReAimAction(mc, player, level, activeAction, true)) {
                            return;
                        }
                        markBadVantageForTarget(HumanNavigator.getPlayerFeetPos(player), activeAction.targetPos(), 160);
                        skippedUntilTick.put(activeAction.targetPos(), localTick + 40);
                        clearActiveAim(mc);
                        if (!ScaffoldController.isOnTower()) {
                            Set<BlockPos> reach = getOrComputeReachable(level, HumanNavigator.getPlayerFeetPos(player));
                            tryWalkToBestBlueprintSpot(player, level, cfg, reach, cachedReachableComplete);
                        }
                        return;
                    }
                }
            } else if (onScaffold || inWater) {
                mc.options.keyShift.setDown(false);
                if (onScaffold) mc.options.keyJump.setDown(false);
            }

            int maxAimTicks = HumanNavigator.isStandingOnSlipperyFloor(level, player) ? 80 : 52;
            if (aimTicks > maxAimTicks) {
                if (activeActionIsMistake) {
                    activeActionIsMistake = false;
                    clearActiveAim(mc);
                    return;
                }
                if (tryInPlaceReAimAction(mc, player, level, activeAction, false)) {
                    return;
                }
                markBadVantageForTarget(HumanNavigator.getPlayerFeetPos(player), activeAction.targetPos(), 160);
                skippedUntilTick.put(activeAction.targetPos(), localTick + 50);
                clearActiveAim(mc);
                if (!ScaffoldController.isOnTower()) {
                    Set<BlockPos> reach = getOrComputeReachable(level, HumanNavigator.getPlayerFeetPos(player));
                    tryWalkToBestBlueprintSpot(player, level, cfg, reach, cachedReachableComplete);
                }
            }
            return;
        }

        if (SurvivalSupplyManager.getReservedClutchWaterBuckets(player, level) > 0
                && !ScaffoldController.isOnTower()
                && SurvivalSupplyManager.findHotbarItem(player.getInventory(), Items.WATER_BUCKET) < 0
                && SurvivalSupplyManager.hasItemInInventory(player.getInventory(), Items.WATER_BUCKET)) {
            if (SurvivalSupplyManager.tryStartBagSwap(mc, Items.WATER_BUCKET)) {
                statusText = SurvivalSupplyManager.getStatusText();
                return;
            }
        }

        if (cfg.layerByLayer && BlueprintManager.hasPlacement()) {
            computeActiveLayerY(player, level);
            if (cachedLowestAnyItemLayerY < cachedLowestWithItemLayerY && !ScaffoldController.isOnTower()) {
                if (BlueprintManager.hasRemainingWaterWork(level)
                        && !SurvivalSupplyManager.hasSpendableWaterBucket(player, level)
                        && SurvivalSupplyManager.hasItemInInventory(player.getInventory(), Items.BUCKET)
                        && SurvivalSupplyManager.tryStartWaterRefill(mc)) {
                    statusText = SurvivalSupplyManager.getStatusText();
                    return;
                }
                if (cfg.autoRestockChests && SurvivalSupplyManager.getTaggedCount() > 0
                        && SurvivalSupplyManager.tryStartRestock(mc)) {
                    statusText = SurvivalSupplyManager.getStatusText();
                    return;
                }
            }
        }

        if (cfg.cleanupTempSolidBlocks && !ScaffoldController.isOnTempPillar()
                && ScaffoldController.hasPendingTempSolidCleanup(level)) {
            BlockPos feetTmp = HumanNavigator.getPlayerFeetPos(player);
            Set<BlockPos> reachTmp = getOrComputeReachable(level, feetTmp);
            if (ScaffoldController.tryCleanupFinishedTempBlocks(mc, player, level, reachTmp, cachedReachableComplete)) {
                statusText = ScaffoldController.getStatusText();
                return;
            }
        }

        ActionCandidate nextAction = findVisibleReachableAction(player, level, cfg);
        if (nextAction != null) {
            justArrivedForTarget = null;
            justArrivedSpot = null;
            Inventory inv = player.getInventory();
            boolean standingScaffold = isStandingOnScaffolding(level, player);

            // Mid-swing change-of-mind hesitation (~4.5%): pivot partway then re-target cleanly without clicking
            if (cfg.microMistakes && !standingScaffold && !player.isInWater()
                    && nextAction.kind() == ActionKind.PLACE
                    && !nextAction.needsJump() && !nextAction.needsSneak()
                    && localTick >= nextAllowedChangeMindTick && RNG.nextFloat() < 0.045f) {
                Vec3 decoyPt = pickNaturalGlancePoint(mc, player, level, nextAction);
                activeAction = new ActionCandidate(ActionKind.PLACE, nextAction.targetPos(), nextAction.desiredState(),
                        nextAction.clickedBlockPos(), nextAction.clickedFace(), decoyPt, Items.AIR, false, false, -50.0);
                activeHotbarSlot = -1;
                activeActionIsChangeMind = true;
                changeMindAbortTicks = HumanRhythmEngine.exGaussianTicks(4.4, 1.2, 1.8, 3, 10);
                aimTicks = 0;
                statusText = "BUILDING";
                HumanLookController.aimAt(decoyPt);
                return;
            }

            // Rare harmless wrong-button left-click tap on an adjacent safe solid block (~0.6%)
            if (cfg.microMistakes && !standingScaffold && !player.isInWater()
                    && nextAction.kind() == ActionKind.PLACE
                    && !nextAction.needsJump() && !nextAction.needsSneak()
                    && localTick >= nextAllowedWrongTapTick && RNG.nextFloat() < 0.006f
                    && isSafeMistakeBlock(level.getBlockState(nextAction.clickedBlockPos()))) {
                activeAction = new ActionCandidate(ActionKind.PLACE, nextAction.targetPos(), nextAction.desiredState(),
                        nextAction.clickedBlockPos(), nextAction.clickedFace(), nextAction.hitPoint(),
                        Items.AIR, false, false, -50.0);
                activeHotbarSlot = -1;
                activeActionIsWrongTap = true;
                aimTicks = 0;
                statusText = "BUILDING";
                HumanLookController.aimAt(nextAction.hitPoint());
                return;
            }

            // Non-clicking glance false-start (~5.5%): look briefly at a real nearby block, friend, or horizon point
            // Safe even while crouching on solid ground (never clicks or releases sneak keys)
            if (cfg.microMistakes && !standingScaffold && !player.isInWater()
                    && nextAction.kind() == ActionKind.PLACE
                    && !nextAction.needsJump()
                    && localTick >= nextAllowedLookOnlyTick && RNG.nextFloat() < 0.055f) {
                Vec3 glancePt = pickNaturalGlancePoint(mc, player, level, nextAction);
                activeAction = new ActionCandidate(ActionKind.PLACE, nextAction.targetPos(), nextAction.desiredState(),
                        nextAction.clickedBlockPos(), nextAction.clickedFace(), glancePt, Items.AIR, false, false, -50.0);
                activeHotbarSlot = -1;
                activeActionIsLookOnly = true;
                lookOnlyHoldTicks = HumanRhythmEngine.exGaussianTicks(3.6, 1.0, 1.6, 2, 9);
                aimTicks = 0;
                settleTicks = 0;
                statusText = "INSPECTING";
                HumanLookController.aimAt(glancePt);
                return;
            }

            // Rare harmless empty-air miss-swing near a block edge before placing cleanly
            if (cfg.microMistakes && !standingScaffold && !player.isInWater()
                    && nextAction.kind() == ActionKind.PLACE
                    && !nextAction.needsJump() && !nextAction.needsSneak()
                    && localTick >= nextAllowedMissSwingTick && RNG.nextFloat() < 0.009f) {
                Vec3 missPt = findOffEdgeAirPoint(level, player, nextAction.clickedBlockPos(), nextAction.clickedFace());
                if (missPt != null) {
                    activeAction = new ActionCandidate(ActionKind.PLACE, nextAction.targetPos(), nextAction.desiredState(),
                            nextAction.clickedBlockPos(), nextAction.clickedFace(), missPt, Items.AIR, false, false, -50.0);
                    activeHotbarSlot = -1;
                    activeActionIsMissSwing = true;
                    aimTicks = 0;
                    settleTicks = 0;
                    requiredSettleTicks = 1;
                    statusText = "BUILDING";
                    HumanLookController.aimAt(missPt);
                    return;
                }
            }

            // Rare harmless stair/slab accidental half-flip (auto-detected & fixed cleanly afterward)
            activeActionIsOrientMistake = false;
            if (cfg.microMistakes && !standingScaffold && !player.isInWater()
                    && nextAction.kind() == ActionKind.PLACE
                    && !nextAction.needsJump() && !nextAction.needsSneak()
                    && nextAction.clickedFace().getAxis().isHorizontal()
                    && localTick >= nextAllowedOrientMistakeTick && RNG.nextFloat() < 0.024f
                    && (nextAction.desiredState().getBlock() instanceof StairBlock
                    || (nextAction.desiredState().getBlock() instanceof SlabBlock
                    && !RedstonePlacementRules.needsSecondSlab(level.getBlockState(nextAction.targetPos()), nextAction.desiredState())))
                    && !RedstonePlacementRules.isFragileOrDependent(nextAction.desiredState())
                    && !BlueprintManager.wouldSealUnfilledWater(level, nextAction.targetPos())) {
                double wrongY = nextAction.clickedBlockPos().getY()
                        + (RedstonePlacementRules.wantsTopHalf(nextAction.desiredState())
                        ? (0.16 + RNG.nextDouble() * 0.16)
                        : (0.68 + RNG.nextDouble() * 0.16));
                Vec3 shifted = new Vec3(nextAction.hitPoint().x, wrongY, nextAction.hitPoint().z);
                Vec3 eyePos = player.getEyePosition();
                BlockHitResult testClip = level.clip(new ClipContext(
                        eyePos, shifted.add(shifted.subtract(eyePos).normalize().scale(0.12)),
                        ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (testClip.getType() == HitResult.Type.BLOCK
                        && testClip.getBlockPos().equals(nextAction.clickedBlockPos())
                        && testClip.getDirection() == nextAction.clickedFace()) {
                    nextAction = new ActionCandidate(nextAction.kind(), nextAction.targetPos(), nextAction.desiredState(),
                            nextAction.clickedBlockPos(), nextAction.clickedFace(), testClip.getLocation(),
                            nextAction.neededItem(), false, false, nextAction.score());
                    activeActionIsOrientMistake = true;
                }
            }

            if (nextAction.kind() == ActionKind.PLACE
                    || nextAction.kind() == ActionKind.PLACE_WATER
                    || nextAction.kind() == ActionKind.PLACE_LAVA
                    || nextAction.kind() == ActionKind.WATERLOG) {
                boolean isWaterAction = nextAction.kind() == ActionKind.PLACE_WATER || nextAction.kind() == ActionKind.WATERLOG;
                boolean reserveClutch = SurvivalSupplyManager.getReservedClutchWaterBuckets(player, level) > 0;
                int slot = isWaterAction
                        ? SurvivalSupplyManager.findSpendableHotbarWaterBucket(inv, reserveClutch)
                        : SurvivalSupplyManager.findHotbarItem(inv, nextAction.neededItem());
                if (slot < 0) {
                    if (SurvivalSupplyManager.tryStartBagSwap(mc, nextAction.neededItem())) {
                        statusText = SurvivalSupplyManager.getStatusText();
                    } else if (SurvivalSupplyManager.isHotbarSwapOnCooldown(nextAction.neededItem())) {
                        statusText = "SORTING HOTBAR";
                        cooldownTicks = 4;
                    } else if (SurvivalSupplyManager.hasEmptyHotbarSlot(inv)) {
                        skippedUntilTick.put(nextAction.targetPos(), localTick + 30);
                        statusText = "SORTING HOTBAR";
                        cooldownTicks = 6;
                    } else {
                        skippedUntilTick.put(nextAction.targetPos(), localTick + 40);
                        statusText = "FREE A HOTBAR SLOT";
                        cooldownTicks = 12;
                    }
                    return;
                }
                if (inv.getSelectedSlot() != slot) {
                    HumanHotbarController.stepTowardSlot(player, slot);
                    hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(2.6, 0.75, 1.2, 2, 7);
                    consecutiveBurst = 0;
                    HumanRhythmEngine.recordAction(false);
                }
                activeHotbarSlot = slot;
                if (nextAction.kind() == ActionKind.WATERLOG) statusText = "WATERLOGGING";
                else if (nextAction.kind() == ActionKind.PLACE_WATER) statusText = "POURING WATER";
                else if (nextAction.kind() == ActionKind.PLACE_LAVA) statusText = "POURING LAVA";
                else statusText = ScaffoldController.isOnTower() ? "BUILDING (HIGH)" : "BUILDING";
            } else if (nextAction.kind() == ActionKind.BREAK_WRONG) {
                BlockState wrongState = level.getBlockState(nextAction.targetPos());
                if (!player.hasInfiniteMaterials()) {
                    if (needsSilkTouchToRecover(wrongState)
                            && !hasSilkTouch(inv.getItem(findBestToolHotbarSlot(level, nextAction.targetPos(), inv, wrongState)))) {
                        Item silkBagTool = findSilkTouchItemInBag(inv);
                        if (silkBagTool != null && SurvivalSupplyManager.tryStartBagSwap(mc, silkBagTool)) {
                            statusText = SurvivalSupplyManager.getStatusText();
                            return;
                        }
                    }
                    Item betterBagTool = SurvivalSupplyManager.findBetterToolInBag(level, nextAction.targetPos(), inv, wrongState);
                    if (betterBagTool != null && SurvivalSupplyManager.tryStartBagSwap(mc, betterBagTool)) {
                        statusText = SurvivalSupplyManager.getStatusText();
                        return;
                    }
                }
                int toolSlot = findBestToolHotbarSlot(level, nextAction.targetPos(), inv, wrongState);
                if (toolSlot >= 0 && inv.getSelectedSlot() != toolSlot) {
                    HumanHotbarController.stepTowardSlot(player, toolSlot);
                    hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(2.3, 0.65, 1.0, 2, 6);
                }
                activeHotbarSlot = toolSlot;
                statusText = "FIXING WRONG BLOCK";
            } else {
                activeHotbarSlot = -1;
                statusText = "TUNING REDSTONE";
                Block cfgBlk = nextAction.desiredState().getBlock();
                pendingConfigOvershoot = cfg.microMistakes
                        && localTick >= nextAllowedConfigOvershootTick
                        && (cfgBlk instanceof NoteBlock || cfgBlk instanceof RepeaterBlock || cfgBlk instanceof ComparatorBlock)
                        && RNG.nextFloat() < 0.09f;
            }

            activeAction = nextAction;
            activeActionRetryCount = 0;
            activeWaterAnchor = player.isInWater() ? player.position() : null;
            aimTicks = 0;
            blockedAimTicks = 0;
            lostLosGraceTicks = 0;
            clickNoOpCount = 0;
            settleTicks = 0;
            miningTicks = 0;
            isBreakingActive = false;
            jumpTriggered = false;
            jumpAirTicks = 0;
            jumpAttempts = 0;
            boolean onScaffNow = isStandingOnScaffolding(level, player);
            requiredSneakPreTicks = onScaffNow
                    ? HumanRhythmEngine.exGaussianTicks(1.3, 0.4, 0.45, 1, 3)
                    : HumanRhythmEngine.exGaussianTicks(2.4, 0.6, 0.85, 2, 5);
            Vec3 toHitDir = nextAction.hitPoint().subtract(player.getEyePosition());
            double toHitLen = toHitDir.length();
            double gazeDot = toHitLen > 1.0e-5
                    ? Mth.clamp(player.getViewVector(1.0f).dot(toHitDir.scale(1.0 / toHitLen)), -1.0, 1.0)
                    : 1.0;
            boolean wideTurn = gazeDot < 0.25; // > ~75 deg turn warrants an extra visual-confirmation beat
            boolean fastFlowClick = !onScaffNow && !wideTurn && !nextAction.needsJump() && !nextAction.needsSneak()
                    && consecutiveBurst >= 2 && cfg.buildSpeed > 0.45f && RNG.nextFloat() < 0.28f;
            if (fastFlowClick) {
                requiredSettleTicks = 0;
            } else if (consecutiveBurst >= 2 && cfg.buildSpeed > 0.6f && !wideTurn) {
                requiredSettleTicks = HumanRhythmEngine.exGaussianTicks(1.3, 0.45, 0.55, 1, 3);
            } else {
                requiredSettleTicks = HumanRhythmEngine.exGaussianTicks(wideTurn ? 2.9 : 2.3, 0.65, 0.95, 2, 6);
            }
            double aimRadius = RedstonePlacementRules.estimateAimTargetRadius(
                    level, nextAction.clickedBlockPos(), nextAction.clickedFace());
            if (nextAction.needsJump()) {
                HumanLookController.aimAtForJump(nextAction.hitPoint(), JUMP_EYE_BOOST, aimRadius);
            } else {
                HumanLookController.aimAt(nextAction.hitPoint(), aimRadius);
            }
            return;
        }

        if (justArrivedForTarget != null) {
            if (!precisionCenteredCurrentArrival && justArrivedSpot != null
                    && !ScaffoldController.isOnTower() && !player.isInWater()) {
                double offCenter = Math.hypot(
                        player.getX() - (justArrivedSpot.getX() + 0.5),
                        player.getZ() - (justArrivedSpot.getZ() + 0.5));
                double dySurf = Math.abs(player.getY() - HumanNavigator.getSurfaceY(level, justArrivedSpot));
                double recenterMin = HumanNavigator.isStandingOnSlipperyFloor(level, player) ? 0.42 : 0.17;
                if (offCenter > recenterMin && offCenter < 1.35 && dySurf < 0.85
                        && HumanNavigator.isWalkableSpot(level, justArrivedSpot)
                        && HumanNavigator.navigateToPrecise(level, player, justArrivedSpot)) {
                    precisionCenteredCurrentArrival = true;
                    walkingForTarget = justArrivedForTarget;
                    walkingToSpot = justArrivedSpot;
                    justArrivedForTarget = null;
                    statusText = "WALKING";
                    return;
                }
            }
            markBadVantageForTarget(justArrivedSpot, justArrivedForTarget, 180);
            if (justArrivedSpot != null) {
                justArrivedSpotUntilTick = Math.max(justArrivedSpotUntilTick, localTick + 85);
            }
            skippedUntilTick.put(justArrivedForTarget, localTick + 80);
            justArrivedForTarget = null;
        }

        if (pendingSelfOverhangStepSpot != null && !ScaffoldController.isOnTower() && !player.isInWater()) {
            BlockPos stepSpot = pendingSelfOverhangStepSpot;
            pendingSelfOverhangStepSpot = null;
            double offCenter = Math.hypot(
                    player.getX() - (stepSpot.getX() + 0.5),
                    player.getZ() - (stepSpot.getZ() + 0.5));
            double recenterMin = HumanNavigator.isStandingOnSlipperyFloor(level, player) ? 0.42 : 0.16;
            if (offCenter > recenterMin && HumanNavigator.isWalkableSpot(level, stepSpot)
                    && HumanNavigator.navigateToPrecise(level, player, stepSpot)) {
                walkingForTarget = null;
                walkingToSpot = stepSpot;
                precisionCenteredCurrentArrival = true;
                statusText = "WALKING";
                return;
            }
        }

        if (pendingSelfBlockEvacTarget != null && !ScaffoldController.isOnTower()) {
            BlockPos evacTarget = pendingSelfBlockEvacTarget;
            pendingSelfBlockEvacTarget = null;
            if (tryEvacuateSelfFromTarget(mc, player, level, evacTarget)) {
                return;
            }
        }

        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> playerReachable = getOrComputeReachable(level, feetNow);
        boolean reachableComplete = cachedReachableComplete;

        if (ScaffoldController.isOnTower()) {
            if (tryWalkToBestBlueprintSpot(player, level, cfg, playerReachable, reachableComplete)) {
                ScaffoldController.releaseActiveTower();
                return;
            }
            // When keepScaffoldingUntilDone is enabled, leave towers up until the build finishes
            // unless we are running critically low on scaffolding.
            boolean lowOnScaff = !player.hasInfiniteMaterials()
                    && SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.SCAFFOLDING) < 14;
            boolean insideMachine = BlueprintManager.isInsideBlueprintBounds(ScaffoldController.getTowerBase());
            if (cfg.cleanupScaffolding && (!cfg.keepScaffoldingUntilDone || lowOnScaff || insideMachine)
                    && (ScaffoldController.getWorkDoneOnCurrentTower() == 0 || insideMachine)) {
                ScaffoldController.beginCleanup(mc);
            } else {
                ScaffoldController.beginDescendAndLeave(mc);
            }
            statusText = ScaffoldController.getStatusText();
            return;
        }

        if (BlueprintManager.getPlacedCount() >= BlueprintManager.getTotalCount() && BlueprintManager.getTotalCount() > 0) {
            if (cfg.cleanupTempSolidBlocks && ScaffoldController.hasPendingTempSolidCleanup(level)) {
                if (ScaffoldController.tryStartTempSolidCleanup(mc, playerReachable, reachableComplete)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (cfg.useBambooScaffolding
                        && ScaffoldController.tryPlanElevatedTowerClimb(player, level, playerReachable, reachableComplete)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (ScaffoldController.tryDescendExistingTower(mc, true, playerReachable, reachableComplete)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (WaterClutchController.tryPlanWaterDescent(mc, player, level, playerReachable, reachableComplete)) {
                    ScaffoldController.clearCleanupBlacklist();
                    statusText = WaterClutchController.isBusy()
                            ? WaterClutchController.getStatusText()
                            : SurvivalSupplyManager.getStatusText();
                    return;
                }
            }
            if (cfg.cleanupScaffolding && ScaffoldController.hasPendingCleanupTowers(level)) {
                if (ScaffoldController.tryStartFinalCleanup(mc)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (ScaffoldController.tryDescendExistingTower(mc, true, playerReachable, reachableComplete)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (WaterClutchController.tryPlanWaterDescent(mc, player, level, playerReachable, reachableComplete)) {
                    ScaffoldController.clearCleanupBlacklist();
                    statusText = WaterClutchController.isBusy()
                            ? WaterClutchController.getStatusText()
                            : SurvivalSupplyManager.getStatusText();
                    return;
                }
                if (cfg.useBambooScaffolding && ScaffoldController.tryPlanEscapeClimb(player, level, playerReachable, reachableComplete)) {
                    ScaffoldController.clearCleanupBlacklist();
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (EnderPearlEscapeController.tryPlanEscape(mc, player, level, playerReachable, reachableComplete, BlueprintManager.getOrigin())) {
                    ScaffoldController.clearCleanupBlacklist();
                    statusText = EnderPearlEscapeController.isBusy()
                            ? EnderPearlEscapeController.getStatusText()
                            : SurvivalSupplyManager.getStatusText();
                    return;
                }
                SleekClient.debugLog("[Sleek] Final scaffolding cleanup complete ({} unreachable scaffolding left)",
                        ScaffoldController.getPlacedTowerBases().size());
            }
            statusText = "COMPLETE!";
            stop();
            com.sleek.ui.SleekHud.triggerBuildCompleteCelebration();
            mc.gui.hud.setOverlayMessage(Component.literal("§a[Sleek] Blueprint Complete!"), false);
            return;
        }

        long fallbackBudgetEnd = System.nanoTime() + FALLBACK_TICK_BUDGET_NANOS;

        if (fallbackCursor <= 0) {
            if (tryWalkToBestBlueprintSpot(player, level, cfg, playerReachable, reachableComplete)) {
                fallbackCursor = 0;
                return;
            }
            if (cfg.layerByLayer && cfg.autoRestockChests && SurvivalSupplyManager.getTaggedCount() > 0
                    && SurvivalSupplyManager.hasActionableActiveLayerRestock(player, level)
                    && SurvivalSupplyManager.tryStartRestock(mc)) {
                statusText = SurvivalSupplyManager.getStatusText();
                fallbackCursor = 0;
                return;
            }
            if (tryClearBlockingTemporaryScaffolding(mc, player, level, false, playerReachable, reachableComplete)) {
                fallbackCursor = 0;
                statusText = ScaffoldController.getStatusText();
                return;
            }
            if (System.nanoTime() > fallbackBudgetEnd) {
                fallbackCursor = 1;
                return;
            }
        }

        List<ScaffoldController.HighTarget> highTargets = collectUnplacedReadyTargets(player, level, true);
        if (fallbackCursor <= 1) {
            if (!highTargets.isEmpty() && cfg.useBambooScaffolding) {
                if (pullScaffoldingIfInBag(mc, player)) {
                    fallbackCursor = 0;
                    return;
                }
                ScaffoldController.EyePlacementValidator towerValidator = (eyePos, tPos, expected) -> {
                    BlockState act = level.getBlockState(tPos);
                    SupportHit hit;
                    if (RedstonePlacementRules.needsWaterlogging(level, tPos, act, expected)) {
                        hit = findVisibleSelfFace(level, player, eyePos, tPos);
                        if (hit != null && RedstonePlacementRules.isInteractiveBlock(act)
                                && findVisibleSelfFace(level, player, eyePos.subtract(0, SCAFFOLD_SNEAK_EYE_DROP, 0), tPos) == null) {
                            hit = null;
                        }
                    } else if (RedstonePlacementRules.isWaterSource(expected) || RedstonePlacementRules.isLavaSource(expected)) {
                        hit = findVisibleFluidPourFace(level, player, eyePos, tPos, 0f, false, true,
                                RedstonePlacementRules.isLavaSource(expected));
                    } else if (RedstonePlacementRules.needsSecondSlab(act, expected)) {
                        hit = findDoubleSlabFace(level, player, eyePos, tPos, act, 0f);
                    } else if (RedstonePlacementRules.needsRightClickConfig(act, expected)
                            || RedstonePlacementRules.needsStackAdd(act, expected)
                            || (!act.canBeReplaced() && !RedstonePlacementRules.needsMultifaceAdd(act, expected))) {
                        hit = findVisibleSelfFace(level, player, eyePos, tPos);
                    } else {
                        hit = findVisibleSupportFace(level, player, eyePos, tPos, expected, 0f, false, false, true);
                    }
                    return hit != null ? hit.hitVec() : null;
                };
                boolean planned = ScaffoldController.tryPlanTower(player, level, highTargets,
                        towerValidator, playerReachable, reachableComplete);
                if (!planned) {
                    planned = ScaffoldController.tryPlanTowerBridge(player, level, highTargets,
                            towerValidator, playerReachable, reachableComplete);
                }
                if (planned) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }

                if (System.nanoTime() > fallbackBudgetEnd) {
                    fallbackCursor = 2;
                    return;
                }
            }
        }

        if (fallbackCursor <= 2) {
            if (!highTargets.isEmpty() && cfg.useBambooScaffolding) {
                boolean climbedToRoof = ScaffoldController.tryPlanPlatformClimb(player, level, highTargets,
                        (tPos, expected) -> {
                            BlockState act = level.getBlockState(tPos);
                            ActionKind kind;
                            if (RedstonePlacementRules.needsWaterlogging(level, tPos, act, expected)) kind = ActionKind.WATERLOG;
                            else if (RedstonePlacementRules.isWaterSource(expected)) kind = ActionKind.PLACE_WATER;
                            else if (RedstonePlacementRules.isLavaSource(expected)) kind = ActionKind.PLACE_LAVA;
                            else if (RedstonePlacementRules.needsRightClickConfig(act, expected)) kind = ActionKind.CONFIGURE;
                            else if (!act.canBeReplaced() && !RedstonePlacementRules.needsSecondSlab(act, expected)
                                    && !RedstonePlacementRules.needsStackAdd(act, expected)
                                    && !RedstonePlacementRules.needsMultifaceAdd(act, expected)) kind = ActionKind.BREAK_WRONG;
                            else kind = ActionKind.PLACE;
                            return findStandingVantages(level, player, tPos, expected, act, kind, null, 6);
                        }, playerReachable, reachableComplete);
                if (climbedToRoof) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }

                if (ScaffoldController.tryPlanElevatedTowerClimb(player, level, playerReachable, reachableComplete)) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (System.nanoTime() > fallbackBudgetEnd) {
                    fallbackCursor = 3;
                    return;
                }
            }
        }

        if (highTargets.isEmpty()) {
            ScaffoldController.clearElevatedTowerGoals();
        }
        List<ScaffoldController.HighTarget> floatingTargets = collectUnplacedReadyTargets(player, level, false);

        if (fallbackCursor <= 3) {
            if ((!highTargets.isEmpty() || !floatingTargets.isEmpty()) && cfg.useBambooScaffolding) {
                if (pullScaffoldingIfInBag(mc, player)) {
                    fallbackCursor = 0;
                    return;
                }
                if (ScaffoldController.tryPlanSideAnchor(player, level, highTargets, floatingTargets,
                        playerReachable, reachableComplete)) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
            }

            if (!floatingTargets.isEmpty() && cfg.useBambooScaffolding) {
                if (pullScaffoldingIfInBag(mc, player)) {
                    fallbackCursor = 0;
                    return;
                }
                if (ScaffoldController.tryPlanFloatingAnchor(player, level, floatingTargets,
                        playerReachable, reachableComplete)) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (ScaffoldController.tryPlanFloatingBridge(player, level, floatingTargets,
                        playerReachable, reachableComplete)) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
                if (ScaffoldController.tryPlanElevatedTowerClimb(player, level, playerReachable, reachableComplete)) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
            }
            if (System.nanoTime() > fallbackBudgetEnd) {
                fallbackCursor = 4;
                return;
            }
        }

        if (fallbackCursor <= 4) {
            if (!highTargets.isEmpty()
                    && ScaffoldController.tryPlanShaftAccess(player, level, highTargets, playerReachable, reachableComplete)) {
                fallbackCursor = 0;
                statusText = ScaffoldController.isBusy() ? ScaffoldController.getStatusText() : SurvivalSupplyManager.getStatusText();
                return;
            }

            if (cfg.useTempSolidBlocks && (!highTargets.isEmpty() || !floatingTargets.isEmpty())) {
                boolean tempPlanned = ScaffoldController.tryPlanTempSolidSupport(mc, player, level,
                        highTargets, floatingTargets,
                        (eyePos, tPos, expected) -> {
                            BlockState act = level.getBlockState(tPos);
                            SupportHit hit;
                            if (RedstonePlacementRules.needsWaterlogging(level, tPos, act, expected)) {
                                hit = findVisibleSelfFace(level, player, eyePos, tPos);
                            } else if (RedstonePlacementRules.isWaterSource(expected) || RedstonePlacementRules.isLavaSource(expected)) {
                                hit = findVisibleFluidPourFace(level, player, eyePos, tPos, 0f, false, false,
                                        RedstonePlacementRules.isLavaSource(expected));
                            } else if (RedstonePlacementRules.needsSecondSlab(act, expected)) {
                                hit = findDoubleSlabFace(level, player, eyePos, tPos, act, 0f);
                            } else if (RedstonePlacementRules.needsRightClickConfig(act, expected) || !act.canBeReplaced()) {
                                hit = findVisibleSelfFace(level, player, eyePos, tPos);
                            } else {
                                hit = findVisibleSupportFace(level, player, eyePos, tPos, expected, 0f, false, false, false);
                            }
                            return hit != null ? hit.hitVec() : null;
                        }, playerReachable, reachableComplete);
                if (tempPlanned) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.isBusy() ? ScaffoldController.getStatusText() : SurvivalSupplyManager.getStatusText();
                    return;
                }
                if (ScaffoldController.tryPlanScaffoldThenTempAnchor(mc, player, level,
                        highTargets, floatingTargets, playerReachable, reachableComplete)) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.isBusy() ? ScaffoldController.getStatusText() : SurvivalSupplyManager.getStatusText();
                    return;
                }
                if (cfg.useBambooScaffolding
                        && ScaffoldController.tryPlanElevatedTowerClimb(player, level, playerReachable, reachableComplete)) {
                    fallbackCursor = 0;
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
            }
            if (System.nanoTime() > fallbackBudgetEnd) {
                fallbackCursor = 5;
                return;
            }
        }

        fallbackCursor = 0;

        if (tryClearBlockingTemporaryScaffolding(mc, player, level, true, playerReachable, reachableComplete)) {
            statusText = ScaffoldController.getStatusText();
            return;
        }

        if ((!highTargets.isEmpty() || !floatingTargets.isEmpty())
                && ScaffoldController.tryBreakScaffoldingBlockingTargets(
                        mc, player, level, highTargets, floatingTargets, playerReachable, reachableComplete)) {
            statusText = ScaffoldController.getStatusText();
            return;
        }

        if (cfg.useBambooScaffolding
                && (!highTargets.isEmpty() || !floatingTargets.isEmpty())) {
            int totalScaffNow = SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.SCAFFOLDING);
            BlockPos focusTarget = !highTargets.isEmpty() ? highTargets.getFirst().worldPos()
                    : floatingTargets.getFirst().worldPos();
            int minNeeded = ScaffoldController.estimateMinScaffoldingNeeded(level, focusTarget);
            boolean outOrShortOnScaff = !player.hasInfiniteMaterials()
                    && (totalScaffNow == 0 || (minNeeded > 0 && totalScaffNow < minNeeded));

            if (outOrShortOnScaff && ScaffoldController.hasAnyReclaimableScaffolding(level, player)) {
                if (ScaffoldController.tryStartReclaimAllScaffolding(mc, playerReachable, reachableComplete)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
            } else if (ScaffoldController.hasPendingCleanupTowers(level)) {
                if (ScaffoldController.tryReclaimBlockingOrUnusedTower(mc, focusTarget)) {
                    statusText = ScaffoldController.getStatusText();
                    return;
                }
            }
        }
        if (cfg.cleanupTempSolidBlocks
                && (!highTargets.isEmpty() || !floatingTargets.isEmpty())
                && ScaffoldController.hasPendingTempSolidCleanup(level)) {
            BlockPos focusTarget = !highTargets.isEmpty() ? highTargets.getFirst().worldPos()
                    : floatingTargets.getFirst().worldPos();
            if (ScaffoldController.tryReclaimBlockingOrUnusedTempSolid(mc, focusTarget)) {
                statusText = ScaffoldController.getStatusText();
                return;
            }
        }

        if (ScaffoldController.tryDescendExistingTower(mc, false, playerReachable, reachableComplete)) {
            statusText = ScaffoldController.getStatusText();
            return;
        }
        if (WaterClutchController.tryPlanWaterDescent(mc, player, level, playerReachable, reachableComplete)) {
            ScaffoldController.notifyRoofDescent(level, feetNow);
            statusText = WaterClutchController.isBusy()
                    ? WaterClutchController.getStatusText()
                    : SurvivalSupplyManager.getStatusText();
            return;
        }
        if (cfg.useBambooScaffolding) {
            if (pullScaffoldingIfInBag(mc, player)) return;
            if (ScaffoldController.tryPlanEscapeClimb(player, level, playerReachable, reachableComplete)) {
                statusText = ScaffoldController.getStatusText();
                return;
            }
        }

        if (localTick >= waterRefillFailBackoffUntilTick
                && BlueprintManager.hasRemainingWaterWork(level)
                && !SurvivalSupplyManager.hasSpendableWaterBucket(player, level)
                && SurvivalSupplyManager.hasItemInInventory(player.getInventory(), Items.BUCKET)) {
            if (SurvivalSupplyManager.tryStartWaterRefill(mc)) {
                waterRefillFailStreak = 0;
                statusText = SurvivalSupplyManager.getStatusText();
                return;
            }
            waterRefillFailStreak++;
            if (waterRefillFailStreak <= 1
                    && SurvivalSupplyManager.isWaterRefillOnCooldown()
                    && SurvivalSupplyManager.getTaggedWaterCount() > 0
                    && !SurvivalSupplyManager.hasAllTaggedWaterBlacklisted()) {
                statusText = "WALK TO WATER";
                cooldownTicks = 6;
                return;
            }
            // Back off cleanly when tagged water is unreachable/blocked so chest restock, escape, and recovery still run!
            waterRefillFailBackoffUntilTick = localTick + Math.min(240L, 45L * waterRefillFailStreak);
        }

        if (SurvivalSupplyManager.tryStartRestock(mc)) {
            statusText = SurvivalSupplyManager.getStatusText();
            return;
        }

        // Last resort: if completely trapped with no walkable, scaffolding, water-descent, or restock path out,
        // use an inventory Ender Pearl to escape to open ground!
        BlockPos pearlFocus = !highTargets.isEmpty()
                ? highTargets.getFirst().worldPos()
                : (!floatingTargets.isEmpty() ? floatingTargets.getFirst().worldPos() : BlueprintManager.getOrigin());
        if (EnderPearlEscapeController.tryPlanEscape(mc, player, level, playerReachable, reachableComplete, pearlFocus)) {
            statusText = EnderPearlEscapeController.isBusy()
                    ? EnderPearlEscapeController.getStatusText()
                    : SurvivalSupplyManager.getStatusText();
            return;
        }

        skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badVantageUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badVantageForTargetUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        unwalkableUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());

        if ((!skippedUntilTick.isEmpty() || !badVantageUntilTick.isEmpty()
                || !badVantageForTargetUntilTick.isEmpty() || !unwalkableUntilTick.isEmpty())
                && localTick - lastBlacklistClearTick >= 110) {
            lastBlacklistClearTick = localTick;
            skippedUntilTick.clear();
            badVantageUntilTick.clear();
            badVantageForTargetUntilTick.clear();
            badVantageFailCount.clear();
            unwalkableUntilTick.clear();
            invalidateReachableCache();
            HumanNavigator.softReset(mc);
            cooldownTicks = 10;
        } else if (localTick - lastProgressTick >= 120 && localTick - lastSoftRestartTick >= 200) {
            softRestartBuilder(mc, "planner/pathfinding stall");
        } else {
            String diag = computeExactStallDiagnostic(player, level);
            if ("WAITING".equals(diag) && !isOrderingGuardRelaxed()) {
                relaxOrderingGuardsUntilTick = localTick + 200;
                cachedActiveLayerTick = -100;
                invalidateReachableCache();
                SleekClient.debugLog("[Sleek] Ordering/layer deadlock detected — temporarily relaxing enclosure guards to resume building");
                statusText = "RECALCULATING...";
                cooldownTicks = 4;
            } else {
                statusText = diag;
                cooldownTicks = HumanLookController.logNormalTicks(28.0, 0.25, 18, 48);
            }
        }
    }

    private static boolean isWaitingOrPausedStatus(String status) {
        if (status == null) return false;
        return status.startsWith("NEED:")
                || status.startsWith("BAG FULL")
                || status.startsWith("CANT REACH:")
                || status.startsWith("FLOATING:")
                || status.equals("COMPLETE!")
                || status.equals("IDLE")
                || status.equals("FREE A HOTBAR SLOT")
                || status.equals("SURFACING FOR AIR")
                || status.equals("EATING FOOD")
                || status.equals("INSPECTING")
                || status.equals("AFK BREAK")
                || status.equals("PAUSED");
    }

    private static boolean isIntentionalHumanRestActive(LocalPlayer player) {
        if (deepAfkPauseActive || player.isUsingItem() || activeActionIsLookOnly) {
            return true;
        }
        if (cooldownTicks > 0 && localTick < intentionalRestUntilTick) {
            return true;
        }
        if (walkingForTarget == null && walkingToSpot == null && cooldownTicks > 20 && HumanNavigator.isMoving()) {
            return true; // Step-back admire walk during a medium inspect pause
        }
        return false;
    }

    private static boolean checkAndRunAutoRecovery(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (BlueprintManager.getTotalCount() == 0) {
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            return false;
        }
        if (isIntentionalHumanRestActive(player)) {
            // Preserve legitimate inspecting, admire-walking, micro-break, and AFK pauses
            // without tripping stall timers or counting rest duration as dead time.
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            lastProgressTick = localTick;
            trackedWalkGoal = null;
            trackedBestWalkDistSq = Double.MAX_VALUE;
            trackedWalkProgressTick = localTick;
            trackedWalkSessionStartTick = -1;
            return false;
        }
        int curPlaced = BlueprintManager.getPlacedCount();
        if (curPlaced >= BlueprintManager.getTotalCount()) {
            return false;
        }
        boolean placedAdvanced = curPlaced > lastPlacedCountSnapshot;
        boolean placedChanged = curPlaced != lastPlacedCountSnapshot;
        if (placedAdvanced) {
            if (lastPlacedCountSnapshot >= 0) {
                progressBlocksSinceAutoReset += (curPlaced - lastPlacedCountSnapshot);
            }
            lastPlacedCountSnapshot = curPlaced;
            if (progressBlocksSinceAutoReset >= AUTO_RESET_COOLDOWN_BLOCKS) {
                consecutiveAutoResets = 0;
                progressBlocksSinceAutoReset = 0;
            }
        } else if (placedChanged) {
            lastPlacedCountSnapshot = curPlaced;
        }
        if (placedChanged || (localTick - lastProgressTick) <= 10) {
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            trackedWalkGoal = null;
            trackedBestWalkDistSq = Double.MAX_VALUE;
            trackedWalkProgressTick = localTick;
            trackedWalkSessionStartTick = -1;
            return false;
        }
        if (isWaitingOrPausedStatus(statusText)) {
            stuckAnchorPos = player.position();
            stuckAnchorTick = localTick;
            lastProgressTick = localTick;
            trackedWalkSessionStartTick = -1;
            return false;
        }

        Vec3 pos = player.position();
        if (stuckAnchorPos == null || pos.distanceToSqr(stuckAnchorPos) > 1.8 * 1.8) {
            stuckAnchorPos = pos;
            stuckAnchorTick = localTick;
        }

        boolean makingLongWalkProgress = false;
        if (HumanNavigator.isMoving() && walkingToSpot != null) {
            if (trackedWalkSessionStartTick < 0) {
                trackedWalkSessionStartTick = localTick;
            }
            double goalDistSq = pos.distanceToSqr(
                    walkingToSpot.getX() + 0.5, walkingToSpot.getY(), walkingToSpot.getZ() + 0.5);
            if (!walkingToSpot.equals(trackedWalkGoal)) {
                // Keep trackedWalkProgressTick when switching goals so oscillating between two
                // distant spots cannot suppress stall recovery indefinitely.
                trackedWalkGoal = walkingToSpot;
                trackedBestWalkDistSq = goalDistSq;
                if (trackedWalkProgressTick <= 0) {
                    trackedWalkProgressTick = localTick;
                }
            } else if (goalDistSq < Math.pow(Math.max(0.0, Math.sqrt(trackedBestWalkDistSq) - 0.85), 2)) {
                trackedBestWalkDistSq = goalDistSq;
                trackedWalkProgressTick = localTick;
            }
            long walkSessionTicks = localTick - trackedWalkSessionStartTick;
            makingLongWalkProgress = (localTick - trackedWalkProgressTick) < 120
                    && walkSessionTicks < MAX_LONG_WALK_SUPPRESS_TICKS
                    && goalDistSq > 4.0 * 4.0;
        } else {
            trackedWalkGoal = null;
            trackedBestWalkDistSq = Double.MAX_VALUE;
            trackedWalkProgressTick = localTick;
            trackedWalkSessionStartTick = -1;
        }

        long minCooldown = consecutiveAutoResets >= 2 ? 260L : 160L;
        if (localTick - lastAutoResetTick < minCooldown) {
            return false;
        }

        long stationaryStuckTicks = localTick - stuckAnchorTick;
        long noProgressTicks = localTick - lastProgressTick;
        if (stationaryStuckTicks >= 180L && !makingLongWalkProgress) {
            autoRecoverBuilder(mc, "stationary stall in " + statusText);
            return true;
        }
        if (noProgressTicks >= 500L) {
            autoRecoverBuilder(mc, "no-progress loop in " + statusText);
            return true;
        }
        return false;
    }

    private static void autoRecoverBuilder(Minecraft mc, String reason) {
        consecutiveAutoResets++;
        progressBlocksSinceAutoReset = 0;
        lastAutoResetTick = localTick;
        lastSoftRestartTick = localTick;
        stuckAnchorPos = mc.player != null ? mc.player.position() : null;
        stuckAnchorTick = localTick;
        intentionalRestUntilTick = -100;
        trackedWalkGoal = null;
        trackedBestWalkDistSq = Double.MAX_VALUE;
        trackedWalkProgressTick = localTick;
        trackedWalkSessionStartTick = -1;
        BlockPos walkingTargetSnapshot = walkingForTarget;
        BlockPos walkingSpotSnapshot = walkingToSpot;
        SleekClient.debugLog("[Sleek] Auto-recovering builder (attempt #{}, {}) — performing full clean reset",
                consecutiveAutoResets, reason);

        clearActiveAim(mc);
        activeHotbarSlot = -1;
        prevPlacedPos = null;
        lastPlacedLayerY = Integer.MIN_VALUE;
        lastPlacedSectorKey = Long.MIN_VALUE;
        walkingForTarget = null;
        walkingToSpot = null;
        justArrivedForTarget = null;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100;
        precisionCenteredCurrentArrival = false;
        pendingSelfOverhangStepSpot = null;
        pendingSelfBlockEvacTarget = null;
        cachedActiveLayerY = Integer.MAX_VALUE;
        cachedLowestAnyItemLayerY = Integer.MAX_VALUE;
        cachedLowestWithItemLayerY = Integer.MAX_VALUE;
        postSneakHoldTicks = 0;
        aimTicks = 0;
        blockedAimTicks = 0;
        lostLosGraceTicks = 0;
        clickNoOpCount = 0;
        settleTicks = 0;
        miningTicks = 0;
        isBreakingActive = false;
        jumpTriggered = false;
        jumpAirTicks = 0;
        jumpAttempts = 0;
        consecutiveWalkFailures = 0;
        BlockPos stuckPosSnapshot = lastAttemptedTargetPos;
        List<BlockPos> chronicFailingTargets = new ArrayList<>();
        if (consecutiveAutoResets >= 2) {
            for (var e : noEffectPlaceCount.entrySet()) {
                if (e.getValue() >= 2) {
                    chronicFailingTargets.add(e.getKey());
                }
            }
        }
        // Prune only expired backoffs so early recoveries remember the cell/vantage that stalled.
        skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badVantageUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badVantageForTargetUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        unwalkableUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        if (consecutiveAutoResets >= 3) {
            badVantageUntilTick.clear();
            badVantageForTargetUntilTick.clear();
            badVantageFailCount.clear();
            unwalkableUntilTick.clear();
        }
        breakCountByPos.clear();
        configureClicksByPos.clear();
        pendingConfirmUntilTick.clear();
        pendingPlacementChecks.clear();
        waterRefillFailStreak = 0;
        waterRefillFailBackoffUntilTick = -100;
        if (consecutiveAutoResets >= 2) {
            relaxOrderingGuardsUntilTick = localTick + 260;
            // Selectively defer chronically failing or walk-stalled target(s) instead of looping forever.
            long deferTicks = consecutiveAutoResets >= 3 ? 600L : 260L;
            if (stuckPosSnapshot != null) {
                skippedUntilTick.put(stuckPosSnapshot, localTick + deferTicks);
            }
            if (walkingTargetSnapshot != null && !walkingTargetSnapshot.equals(stuckPosSnapshot)) {
                skippedUntilTick.put(walkingTargetSnapshot, localTick + deferTicks);
            }
            if (walkingSpotSnapshot != null && consecutiveAutoResets == 2) {
                badVantageUntilTick.put(walkingSpotSnapshot, localTick + deferTicks);
            }
            for (int i = 0; i < chronicFailingTargets.size(); i++) {
                skippedUntilTick.put(chronicFailingTargets.get(i), localTick + deferTicks);
            }
        } else {
            if (walkingSpotSnapshot != null) {
                badVantageUntilTick.put(walkingSpotSnapshot, localTick + 160L);
            }
            if (walkingTargetSnapshot != null) {
                skippedUntilTick.put(walkingTargetSnapshot, localTick + 140L);
            }
            noEffectPlaceCount.clear();
        }
        invalidateReachableCache();
        releaseAttackKey(mc);
        if (mc != null && mc.options != null) {
            mc.options.keyUse.setDown(false);
        }
        HumanLookController.resetAll();
        HumanHotbarController.reset();
        HumanNavigator.softReset(mc);
        ScaffoldController.reset(mc);
        WaterClutchController.clearBlacklists();
        EnderPearlEscapeController.clearBlacklists();
        XpBottleRepairController.reset(mc);
        SurvivalSupplyManager.clearWaterRefillBackoff();
        BlueprintManager.recomputeStats();
        MaterialTracker.invalidateCache();
        statusText = "RECOVERING...";
        cooldownTicks = 4;

        // Multi-Tier Adaptive Spatial Unstuck Cascade: actively break geometric / self-box / ledge deadlocks!
        if (mc != null && mc.player != null && mc.level != null) {
            LocalPlayer p = mc.player;
            ClientLevel lvl = mc.level;
            BlockPos feet = HumanNavigator.getPlayerFeetPos(p);
            if (consecutiveAutoResets == 1) {
                // Tier 1: Step off the current tile / block edge / self-target into the most open neighbor
                if (tryMicroRepositionOutOfStall(mc, p, lvl, stuckPosSnapshot)) {
                    cooldownTicks = 0;
                }
            } else if (consecutiveAutoResets == 2) {
                // Tier 2: Navigate to the nearest open 3x3 clearing so pathfinding restarts from an unobstructed hub
                BlockPos clearing = findOpenClearingSpot(lvl, feet, 8, stuckPosSnapshot);
                if (clearing != null && !clearing.equals(feet) && HumanNavigator.navigateTo(lvl, p, clearing)) {
                    walkingToSpot = clearing;
                    walkingForTarget = null;
                    statusText = "RECOVERING...";
                    cooldownTicks = 0;
                } else if (tryMicroRepositionOutOfStall(mc, p, lvl, stuckPosSnapshot)) {
                    cooldownTicks = 0;
                }
            } else {
                // Tier 3+: Full Spatial Escape Cascade (water descent -> escape climb -> ender pearl -> open clearing)
                Set<BlockPos> reach = getOrComputeReachable(lvl, feet);
                boolean escaped = WaterClutchController.tryPlanWaterDescent(mc, p, lvl, reach, cachedReachableComplete);
                if (!escaped && SleekConfig.get().useBambooScaffolding) {
                    escaped = ScaffoldController.tryPlanEscapeClimb(p, lvl, reach, cachedReachableComplete);
                }
                if (!escaped) {
                    escaped = EnderPearlEscapeController.tryPlanEscape(mc, p, lvl, reach, cachedReachableComplete, BlueprintManager.getOrigin());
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
                    ? "§e[Sleek] Deep stall — running spatial escape & skipping blocked cell..."
                    : (consecutiveAutoResets == 2
                    ? "§e[Sleek] Still stuck — repositioning & relaxing guards..."
                    : "§e[Sleek] Stuck detected — repositioning & auto-resuming...");
            mc.gui.hud.setOverlayMessage(Component.literal(msg), false);
        }
    }

    private static void softRestartBuilder(Minecraft mc, String reason) {
        lastSoftRestartTick = localTick;
        SleekClient.debugLog("[Sleek] Soft-restarting pathfinding & planner ({}) — recalculating...", reason);
        clearActiveAim(mc);
        activeHotbarSlot = -1;
        prevPlacedPos = null;
        lastPlacedLayerY = Integer.MIN_VALUE;
        lastPlacedSectorKey = Long.MIN_VALUE;
        walkingForTarget = null;
        walkingToSpot = null;
        justArrivedForTarget = null;
        justArrivedSpot = null;
        justArrivedSpotUntilTick = -100;
        precisionCenteredCurrentArrival = false;
        pendingSelfOverhangStepSpot = null;
        pendingSelfBlockEvacTarget = null;
        cachedActiveLayerY = Integer.MAX_VALUE;
        cachedLowestAnyItemLayerY = Integer.MAX_VALUE;
        cachedLowestWithItemLayerY = Integer.MAX_VALUE;
        postSneakHoldTicks = 0;
        jumpTriggered = false;
        jumpAirTicks = 0;
        jumpAttempts = 0;
        consecutiveWalkFailures = 0;
        skippedUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badVantageUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        badVantageForTargetUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        unwalkableUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());
        breakCountByPos.clear();
        configureClicksByPos.clear();
        pendingConfirmUntilTick.clear();
        pendingPlacementChecks.clear();
        waterRefillFailStreak = 0;
        waterRefillFailBackoffUntilTick = -100;
        invalidateReachableCache();
        releaseAttackKey(mc);
        HumanLookController.resetAll();
        HumanHotbarController.reset();
        HumanNavigator.softReset(mc);
        ScaffoldController.clearAllStallBlacklists();
        WaterClutchController.clearBlacklists();
        EnderPearlEscapeController.clearBlacklists();
        SurvivalSupplyManager.clearWaterRefillBackoff();
        BlueprintManager.recomputeStats();
        MaterialTracker.invalidateCache();
        statusText = "RECALCULATING...";
        cooldownTicks = 6;
    }

    private static boolean tryClearBlockingTemporaryScaffolding(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                                boolean allowRecent, Set<BlockPos> playerReachable,
                                                                boolean reachableComplete) {
        List<BlueprintManager.PlacedBlock> placedBlocks = BlueprintManager.getPlacedBlocks();
        if (placedBlocks.isEmpty()) return false;

        Inventory inv = player.getInventory();
        int maxLayerY = computeActiveLayerY(player, level);
        List<BlockPos> blockedPositions = new ArrayList<>();
        for (int i = 0, n = placedBlocks.size(); i < n; i++) {
            BlueprintManager.PlacedBlock pb = placedBlocks.get(i);
            BlockPos worldPos = pb.worldPos();
            if (worldPos.getY() > maxLayerY) continue;
            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(worldPos);
            boolean isScaffBlock = actual.is(Blocks.SCAFFOLDING) && !BlueprintManager.isBlueprintScaffolding(worldPos);
            boolean isTempSolidBlock = ScaffoldController.isBlockingPlacedTempSolid(worldPos);
            if (!isScaffBlock && !isTempSolidBlock) continue;
            if (BlueprintManager.isBlockSatisfied(level, worldPos, actual, expected)) continue;

            if (RedstonePlacementRules.isWaterSource(expected)) {
                if (!BlueprintManager.isWaterReadyToPlace(level, worldPos)
                        || !SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) continue;
            } else if (RedstonePlacementRules.isLavaSource(expected)) {
                if (!BlueprintManager.isLavaReadyToPlace(level, worldPos)
                        || !SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET)) continue;
            } else {
                if (BlueprintManager.wouldSealUnfilledWater(level, worldPos)
                        || isBlockedByOrderingGuard(level, worldPos, inv)) continue;
                Item needed = RedstonePlacementRules.getRequiredItem(expected);
                if (needed == Items.AIR || !SurvivalSupplyManager.hasItemInInventory(inv, needed)) continue;
            }
            blockedPositions.add(worldPos);
        }

        if (blockedPositions.isEmpty()) return false;
        blockedPositions.sort(Comparator.comparingInt((BlockPos p) -> p.getY())
                .thenComparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        for (BlockPos blockingPos : blockedPositions) {
            if (ScaffoldController.isBlockingPlacedTempSolid(blockingPos)
                    && ScaffoldController.tryPlanClearBlockingTempSolid(mc, blockingPos, playerReachable, reachableComplete)) {
                return true;
            }
            if (ScaffoldController.tryPlanBreakBlockingColumn(mc, blockingPos, allowRecent, playerReachable, reachableComplete)) {
                return true;
            }
        }
        return false;
    }

    private static boolean pullScaffoldingIfInBag(Minecraft mc, LocalPlayer player) {
        if (SurvivalSupplyManager.tryStartScaffoldingRefill(mc, 64)) {
            statusText = SurvivalSupplyManager.getStatusText();
            return true;
        }
        return false;
    }

    private static boolean isStandingOnScaffolding(ClientLevel level, LocalPlayer player) {
        if (ScaffoldController.isOnTower() && !ScaffoldController.isOnTempPillar()) return true;
        BlockPos feet = player.blockPosition();
        return level.getBlockState(feet).is(Blocks.SCAFFOLDING)
                || level.getBlockState(feet.below()).is(Blocks.SCAFFOLDING);
    }

    private static void tickBreakWrongBlock(Minecraft mc, LocalPlayer player) {
        aimTicks++;
        boolean inWater = player.isInWater() && (mc.level == null || !isStandingOnScaffolding(mc.level, player));
        if (inWater) {
            if (activeWaterAnchor == null) activeWaterAnchor = player.position();
            HumanNavigator.holdStationInWater(mc, player, activeWaterAnchor.x, activeWaterAnchor.z, 0.16);
            treadWaterIfFloating(mc, player, mc.level);
        }
        if (activeHotbarSlot >= 0 && player.getInventory().getSelectedSlot() != activeHotbarSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, activeHotbarSlot)) {
                return;
            }
            hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 0.9, 2, 5);
            return;
        }

        if (!player.hasInfiniteMaterials()) {
            ItemStack held = player.getMainHandItem();
            if (held.isDamageableItem() && held.getMaxDamage() - held.getDamageValue() <= 5) {
                releaseAttackKey(mc);
                isBreakingActive = false;
                clearActiveAim(mc);
                pauseWithNotice(mc, "§c[Sleek] Tool nearly broken — paused to protect gear!");
                return;
            }
        }
        boolean lookReady = (inWater || !player.onGround())
                ? HumanLookController.isAirborneTrackingReady()
                : HumanLookController.isFullySettled();
        if (lookReady) {
            HitResult hr = mc.hitResult;
            if (hr instanceof BlockHitResult bhr
                    && bhr.getType() == HitResult.Type.BLOCK
                    && bhr.getBlockPos().equals(activeAction.targetPos())
                    && ReachCheck.isLiveHitWithinReach(player, mc.level, bhr, true)) {
                if (mc.crosshairPickEntity != null) {
                    releaseAttackKey(mc);
                    isBreakingActive = false;
                    return;
                }
                BlockState targetActual = mc.level != null ? mc.level.getBlockState(bhr.getBlockPos()) : Blocks.AIR.defaultBlockState();
                if (targetActual.is(Blocks.PISTON_HEAD) || targetActual.is(Blocks.MOVING_PISTON)) {
                    releaseAttackKey(mc);
                    isBreakingActive = false;
                    skippedUntilTick.put(activeAction.targetPos(), localTick + 80);
                    clearActiveAim(mc);
                    return;
                }
                if (mc.level != null && !player.hasInfiniteMaterials()
                        && targetActual.getDestroySpeed(mc.level, bhr.getBlockPos()) < 0.0f) {
                    pauseWithNotice(mc, "§e[Sleek] Builder paused — unbreakable block placed on blueprint!");
                    return;
                }
                boolean instantBreak = mc.level != null && (targetActual.getDestroySpeed(mc.level, bhr.getBlockPos()) == 0.0f
                        || RedstonePlacementRules.isReplaceableObstacle(mc.level, bhr.getBlockPos(), targetActual));
                if (!isBreakingActive) {
                    int neededSettle = inWater ? 1 : 2;
                    boolean stationaryReady = inWater || StationaryGate.isPlacementReady(player, false);
                    if (!stationaryReady && !inWater) {
                        HumanNavigator.applyIceBrakeIfSliding(mc, player, false, true);
                    } else {
                        HumanNavigator.releaseIceBrakeKeys(mc);
                    }
                    if (stationaryReady && ++settleTicks >= neededSettle) {
                        if (performLegitAttackBlock(mc, player, bhr.getBlockPos(), bhr.getDirection(), true, ClickArbiter.Source.HUMAN_PLACER)) {
                            isBreakingActive = true;
                            miningTicks = 0;
                        }
                    }
                } else {
                    miningTicks++;
                    // Subtle physiological hand drift while holding left-click prevents frozen 0.000° traces
                    HumanLookController.applyMiningMicroDrift(player, activeAction.hitPoint());
                    // Route both normal and instantBreak continuation through continueDestroyBlock (respects vanilla destroyDelay)
                    performLegitAttackBlock(mc, player, bhr.getBlockPos(), bhr.getDirection(), false, ClickArbiter.Source.HUMAN_PLACER);
                }
                float progressPerTick = mc.level != null
                        ? targetActual.getDestroyProgress(player, mc.level, bhr.getBlockPos()) : 0.05f;
                int maxMineTicks = instantBreak ? 24
                        : (progressPerTick > 0f ? Math.clamp((int) Math.ceil(2.2f / progressPerTick) + 40, 80, 1200) : 200);
                if (miningTicks > maxMineTicks) {
                    skippedUntilTick.put(activeAction.targetPos(), localTick + 120);
                    clearActiveAim(mc);
                }
                return;
            }
        }

        if (isBreakingActive) {
            releaseAttackKey(mc);
            isBreakingActive = false;
        }
        if (aimTicks > 40 && !isBreakingActive) {
            skippedUntilTick.put(activeAction.targetPos(), localTick + 80);
            clearActiveAim(mc);
        }
    }

    private static String computeExactStallDiagnostic(LocalPlayer player, ClientLevel level) {
        List<BlueprintManager.PlacedBlock> placedBlocks = BlueprintManager.getPlacedBlocks();
        if (placedBlocks.isEmpty()) return "IDLE";

        record DiagEntry(BlockPos pos, BlockState expected, BlockState actual, boolean supported) {}

        Inventory inv = player.getInventory();
        int maxLayerY = computeActiveLayerY(player, level);
        Item missingItem = null;
        List<DiagEntry> supportedBlocked = new ArrayList<>();
        List<DiagEntry> floatingBlocked = new ArrayList<>();

        for (int i = 0, n = placedBlocks.size(); i < n; i++) {
            BlueprintManager.PlacedBlock pb = placedBlocks.get(i);
            BlockPos worldPos = pb.worldPos();
            if (worldPos.getY() > maxLayerY) continue;
            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(worldPos);
            if (BlueprintManager.isBlockSatisfied(level, worldPos, actual, expected)) continue;

            if (RedstonePlacementRules.needsWaterlogging(level, worldPos, actual, expected)
                    || RedstonePlacementRules.isWaterSource(expected)) {
                if (!SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    if (missingItem == null) missingItem = Items.WATER_BUCKET;
                    continue;
                }
                if (BlueprintManager.isWaterReadyToPlace(level, worldPos)) {
                    supportedBlocked.add(new DiagEntry(worldPos, expected, actual, true));
                }
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                if (!SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET)) {
                    if (missingItem == null) missingItem = Items.LAVA_BUCKET;
                    continue;
                }
                if (BlueprintManager.isLavaReadyToPlace(level, worldPos)) {
                    supportedBlocked.add(new DiagEntry(worldPos, expected, actual, true));
                }
                continue;
            }

            if (actual.canBeReplaced()) {
                if (BlueprintManager.wouldSealUnfilledWater(level, worldPos)
                        || isBlockedByOrderingGuard(level, worldPos, inv)) continue;
                if (!RedstonePlacementRules.canBlockSurviveAt(level, worldPos, expected)) continue;
            }

            Item needed = RedstonePlacementRules.getRequiredItem(expected);
            boolean hasItem = (needed == Items.AIR) || SurvivalSupplyManager.hasItemInInventory(inv, needed);
            if (!hasItem && actual.canBeReplaced()) {
                if (missingItem == null) missingItem = needed;
                continue;
            }

            boolean supported = hasAnySolidNeighbor(level, worldPos) || !actual.canBeReplaced();
            if (supported) supportedBlocked.add(new DiagEntry(worldPos, expected, actual, true));
            else floatingBlocked.add(new DiagEntry(worldPos, expected, actual, false));
        }

        List<DiagEntry> reportList = !supportedBlocked.isEmpty() ? supportedBlocked : floatingBlocked;
        reportList.sort(Comparator.comparingInt(d -> d.pos().getY()));

        int totalScaff = SurvivalSupplyManager.countItemInInventory(inv, Items.SCAFFOLDING);
        if (!reportList.isEmpty()) {
            DiagEntry first = reportList.getFirst();
            String firstName = new ItemStack(RedstonePlacementRules.getRequiredItem(first.expected())).getHoverName().getString();
            int minScaffNeeded = SleekConfig.get().useBambooScaffolding
                    ? ScaffoldController.estimateMinScaffoldingNeeded(level, first.pos()) : -1;

            if (localTick - lastDiagLogTick > 100) {
                lastDiagLogTick = localTick;
                int limit = Math.min(3, reportList.size());
                int waterBuckets = SurvivalSupplyManager.countItemInInventory(inv, Items.WATER_BUCKET);
                int reservedClutch = SurvivalSupplyManager.getReservedClutchWaterBuckets(player, level);
                String missingDesc = missingItem == null ? "none" : new ItemStack(missingItem).getHoverName().getString();
                if (missingItem == Items.WATER_BUCKET && waterBuckets > 0 && reservedClutch > 0) {
                    missingDesc += " (" + reservedClutch + " reserved for clutch)";
                }
                BlockPos diagFeet = HumanNavigator.getPlayerFeetPos(player);
                String belowName = level.getBlockState(diagFeet.below()).getBlock().getName().getString();
                SleekClient.debugLog("[Sleek] Stall Summary: {} supported-blocked, {} floating, missingItem={}, useScaff={}, scaffolding={} (hotbar={}, need ~{}), waterBuckets={}, feet={} (on {}), reachable={}(complete={}), planner=[{}]",
                        supportedBlocked.size(), floatingBlocked.size(),
                        missingDesc,
                        SleekConfig.get().useBambooScaffolding, totalScaff,
                        SurvivalSupplyManager.findHotbarItem(inv, Items.SCAFFOLDING) >= 0 ? inv.getItem(SurvivalSupplyManager.findHotbarItem(inv, Items.SCAFFOLDING)).getCount() : 0,
                        minScaffNeeded,
                        waterBuckets,
                        diagFeet.toShortString(), belowName,
                        cachedReachable != null ? cachedReachable.size() : 0, cachedReachableComplete,
                        ScaffoldController.getLastPlannerDiag());
                for (int i = 0; i < limit; i++) {
                    DiagEntry d = reportList.get(i);
                    String name = new ItemStack(RedstonePlacementRules.getRequiredItem(d.expected())).getHoverName().getString();
                    StringBuilder nb = new StringBuilder();
                    for (Direction dir : Direction.values()) {
                        BlockState ns = level.getBlockState(d.pos().relative(dir));
                        if (!ns.isAir()) nb.append(dir.getName()).append("=").append(ns.getBlock().getName().getString()).append(" ");
                    }
                    SleekClient.debugLog("[Sleek]   #{} {} at {} | expected={} | actual={} | neighbors=[{}]",
                            i + 1, name, d.pos().toShortString(), d.expected(), d.actual(), nb.toString().trim());
                }
            }

            if (SleekConfig.get().useBambooScaffolding
                    && (totalScaff == 0 || (minScaffNeeded > 0 && totalScaff < minScaffNeeded))) {
                return minScaffNeeded > 0
                        ? ("NEED: Scaffolding (" + totalScaff + "/" + minScaffNeeded + ")")
                        : "NEED: Scaffolding";
            }
            return (first.supported() ? "CANT REACH: " : "FLOATING: ") + firstName;
        }

        if (missingItem != null) {
            String itemName = new ItemStack(missingItem).getHoverName().getString();
            return SurvivalSupplyManager.wasRestockBlockedByFullBag()
                    ? ("BAG FULL — NEED: " + itemName)
                    : ("NEED: " + itemName);
        }

        // Fallback scan across ALL layers & deferred blocks so we never hide a real missing item behind "WAITING"
        for (int i = 0, n = placedBlocks.size(); i < n; i++) {
            BlueprintManager.PlacedBlock pb = placedBlocks.get(i);
            BlockPos worldPos = pb.worldPos();
            if (!level.isLoaded(worldPos)) continue;
            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(worldPos);
            if (BlueprintManager.isBlockSatisfied(level, worldPos, actual, expected)) continue;

            if (RedstonePlacementRules.needsWaterlogging(level, worldPos, actual, expected)
                    || RedstonePlacementRules.isWaterSource(expected)) {
                if (!level.dimension().equals(Level.NETHER) && !SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    missingItem = Items.WATER_BUCKET;
                    break;
                }
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                if (!SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET)) {
                    missingItem = Items.LAVA_BUCKET;
                    break;
                }
                continue;
            }
            Item needed = RedstonePlacementRules.getRequiredItem(expected);
            if (needed != Items.AIR && actual.canBeReplaced() && !SurvivalSupplyManager.hasItemInInventory(inv, needed)) {
                missingItem = needed;
                break;
            }
        }
        if (missingItem != null) {
            String itemName = new ItemStack(missingItem).getHoverName().getString();
            return SurvivalSupplyManager.wasRestockBlockedByFullBag()
                    ? ("BAG FULL — NEED: " + itemName)
                    : ("NEED: " + itemName);
        }
        return "WAITING";
    }

    private static boolean canSafelyBreakWrongBlock(ClientLevel level, BlockPos pos, BlockState actual) {
        if (actual.canBeReplaced() || actual.is(Blocks.SCAFFOLDING)) return false;
        if (ScaffoldController.isProtectedTempBlock(pos)) return false;
        if (BlueprintManager.isDisplacedBlockRestingAt(level, pos)) return false;
        // Breaking a Piston Head destroys the attached Piston behind it!
        if (actual.is(Blocks.PISTON_HEAD) || actual.is(Blocks.MOVING_PISTON)) return false;
        if (SurvivalSupplyManager.isTaggedChestBlock(level, pos)) return false;
        if (SurvivalSupplyManager.isSupplyContainer(actual)) {
            BlockState expectedAtPos = BlueprintManager.getExpectedState(pos);
            if (expectedAtPos == null || expectedAtPos.getBlock() != actual.getBlock()) {
                return false;
            }
        }
        return actual.getDestroySpeed(level, pos) >= 0.0f;
    }

    public static int findBestToolHotbarSlot(ClientLevel level, BlockPos pos, Inventory inv, BlockState state) {
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness == 0.0f) {
            for (int i = 0; i < 9; i++) {
                if (inv.getItem(i).isEmpty()) return i;
            }
            for (int i = 0; i < 9; i++) {
                ItemStack st = inv.getItem(i);
                if (!st.has(DataComponents.TOOL) && !st.getItem().toString().contains("sword")) return i;
            }
        }

        boolean wantsSilkTouch = needsSilkTouchToRecover(state);
        int bestSlot = inv.getSelectedSlot();
        float bestScore = -1f;

        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (st.getItem().toString().contains("sword")) continue;
            if (st.isDamageableItem() && st.getMaxDamage() - st.getDamageValue() <= 4) continue;

            float spd = st.isEmpty() ? 1.0f : st.getItem().getDestroySpeed(st, state);
            float score = spd + (st.isCorrectToolForDrops(state) ? 20.0f : 0.0f);
            if (wantsSilkTouch && hasSilkTouch(st)) score += 100.0f;
            else if (spd <= 1.0f && st.has(DataComponents.TOOL)) score -= 0.4f;

            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private static boolean hasSilkTouch(ItemStack stack) {
        if (stack.isEmpty()) return false;
        ItemEnchantments ench = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        for (Holder<Enchantment> holder : ench.keySet()) {
            if (holder.is(Enchantments.SILK_TOUCH)) return true;
        }
        return false;
    }

    private static boolean needsSilkTouchToRecover(BlockState state) {
        String id = state.getBlock().toString();
        return id.contains("glass") || id.contains("ice") || id.contains("glowstone")
                || id.contains("sea_lantern") || id.contains("bookshelf") || id.contains("ender_chest")
                || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.MYCELIUM) || state.is(Blocks.PODZOL);
    }

    private static boolean isSafeMistakeBlock(BlockState state) {
        if (state.isAir() || needsSilkTouchToRecover(state)) return false;
        if (RedstonePlacementRules.isInteractiveBlock(state) || RedstonePlacementRules.isFragileOrDependent(state)) return false;
        if (state.hasProperty(BlockStateProperties.FACING)
                || state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                || state.hasProperty(BlockStateProperties.FACING_HOPPER)
                || state.hasProperty(BlockStateProperties.ORIENTATION)
                || state.hasProperty(SlabBlock.TYPE)
                || state.hasProperty(BlockStateProperties.HALF)) return false;
        String id = state.getBlock().toString();
        return id.contains("planks") || id.contains("cobblestone") || id.contains("stone_bricks")
                || id.contains("stone") || id.contains("andesite") || id.contains("granite")
                || id.contains("diorite") || id.contains("tuff") || id.contains("deepslate")
                || id.contains("wool") || id.contains("concrete") || id.contains("terracotta")
                || id.contains("dirt") || id.contains("oak_log") || id.contains("spruce_log")
                || id.contains("birch_log") || id.contains("bricks");
    }

    private static boolean tryQueueSafeMicroMistake(LocalPlayer player, ClientLevel level,
                                                    BlockPos placedPos, BlockState placedState, Item placedItem) {
        if (!isSafeMistakeBlock(placedState)) return false;
        Inventory inv = player.getInventory();
        int slot = SurvivalSupplyManager.findHotbarItem(inv, placedItem);
        if (slot < 0 || inv.getItem(slot).getCount() < 2) return false;

        Vec3 eye = player.getEyePosition();
        Direction[] dirs = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        for (Direction d : dirs) {
            BlockPos cand = placedPos.relative(d);
            if (SleekConfig.get().layerByLayer && cand.getY() > cachedActiveLayerY) continue;
            if (BlueprintManager.isOccupiedByBlueprint(cand) || !level.getBlockState(cand).canBeReplaced()) continue;
            if (player.getBoundingBox().intersects(new AABB(cand))) continue;

            SupportHit hit = findVisibleSupportFace(level, player, eye, cand, placedState, 0.25f, false, false);
            if (hit != null && !hit.needsSneak() && !hit.needsJump()) {
                HumanHotbarController.stepTowardSlot(player, slot);
                activeHotbarSlot = slot;
                activeAction = new ActionCandidate(ActionKind.PLACE, cand, placedState,
                        hit.clickedPos(), hit.face(), hit.hitVec(), placedItem, false, false, -100.0);
                activeActionIsMistake = true;
                aimTicks = 0;
                settleTicks = 0;
                requiredSettleTicks = 1;
                cooldownTicks = 2;
                HumanLookController.aimAt(hit.hitVec());
                return true;
            }
        }
        return false;
    }

    private static List<ScaffoldController.HighTarget> collectUnplacedReadyTargets(LocalPlayer player, ClientLevel level, boolean requireNeighbor) {
        List<BlueprintManager.PlacedBlock> placedBlocks = BlueprintManager.getPlacedBlocks();
        if (placedBlocks.isEmpty()) return List.of();

        Inventory inv = player.getInventory();
        int maxLayerY = computeActiveLayerY(player, level);
        record Entry(BlockPos pos, BlockState expected, double score) {}
        List<Entry> list = new ArrayList<>();

        for (int i = 0, n = placedBlocks.size(); i < n; i++) {
            BlueprintManager.PlacedBlock pb = placedBlocks.get(i);
            BlockPos worldPos = pb.worldPos();
            if (worldPos.getY() > maxLayerY) continue;
            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(worldPos);
            if (BlueprintManager.isBlockSatisfied(level, worldPos, actual, expected)) continue;

            if (RedstonePlacementRules.needsWaterlogging(level, worldPos, actual, expected)) {
                if (requireNeighbor && BlueprintManager.isWaterReadyToPlace(level, worldPos)
                        && SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    double dist = Math.sqrt(player.position().distanceToSqr(worldPos.getX() + 0.5, worldPos.getY(), worldPos.getZ() + 0.5));
                    list.add(new Entry(worldPos, expected, worldPos.getY() * 8.0 + dist + 4.0));
                }
                continue;
            }

            if (RedstonePlacementRules.isWaterSource(expected)) {
                if (requireNeighbor && actual.canBeReplaced() && hasAnyFluidPourNeighbor(level, worldPos, false)
                        && BlueprintManager.isWaterReadyToPlace(level, worldPos)
                        && SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    double dist = Math.sqrt(player.position().distanceToSqr(worldPos.getX() + 0.5, worldPos.getY(), worldPos.getZ() + 0.5));
                    list.add(new Entry(worldPos, expected, worldPos.getY() * 8.0 + dist + 4.0));
                }
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                if (requireNeighbor && actual.canBeReplaced() && hasAnyFluidPourNeighbor(level, worldPos, true)
                        && BlueprintManager.isLavaReadyToPlace(level, worldPos)
                        && SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET)) {
                    double dist = Math.sqrt(player.position().distanceToSqr(worldPos.getX() + 0.5, worldPos.getY(), worldPos.getZ() + 0.5));
                    list.add(new Entry(worldPos, expected, worldPos.getY() * 8.0 + dist + 4.5));
                }
                continue;
            }

            boolean secondSlab = RedstonePlacementRules.needsSecondSlab(actual, expected)
                    || RedstonePlacementRules.needsStackAdd(actual, expected)
                    || RedstonePlacementRules.needsMultifaceAdd(actual, expected);
            if (!actual.canBeReplaced()) {
                if (requireNeighbor) {
                    if (secondSlab) {
                        Item neededItem = RedstonePlacementRules.getRequiredItem(expected);
                        if (neededItem != Items.AIR && SurvivalSupplyManager.hasItemInInventory(inv, neededItem)) {
                            double dist = Math.sqrt(player.position().distanceToSqr(worldPos.getX() + 0.5, worldPos.getY(), worldPos.getZ() + 0.5));
                            list.add(new Entry(worldPos, expected, worldPos.getY() * 8.0 + dist - 4.0));
                        }
                    } else if (RedstonePlacementRules.needsRightClickConfig(actual, expected)
                            || canSafelyBreakWrongBlock(level, worldPos, actual)) {
                        double dist = Math.sqrt(player.position().distanceToSqr(worldPos.getX() + 0.5, worldPos.getY(), worldPos.getZ() + 0.5));
                        list.add(new Entry(worldPos, expected, worldPos.getY() * 8.0 + dist));
                    }
                }
                continue;
            }
            if (BlueprintManager.wouldSealUnfilledWater(level, worldPos)
                    || isBlockedByOrderingGuard(level, worldPos, inv)) continue;

            boolean hasNb = RedstonePlacementRules.hasValidPlacementSupport(level, worldPos, expected);
            if (requireNeighbor && !hasNb) continue;
            if (!requireNeighbor && hasNb) continue;
            if (!RedstonePlacementRules.canBlockSurviveAt(level, worldPos, expected)) continue;

            Item needed = RedstonePlacementRules.getRequiredItem(expected);
            if (needed == Items.AIR || !SurvivalSupplyManager.hasItemInInventory(inv, needed)) continue;

            double dist = Math.sqrt(player.position().distanceToSqr(worldPos.getX() + 0.5, worldPos.getY(), worldPos.getZ() + 0.5));
            double orderBias = requireNeighbor
                    ? (BlueprintManager.getBuildOrderBias(worldPos) + BlueprintManager.getEnclosingPenalty(level, worldPos, inv))
                    : (-BlueprintManager.getBuildOrderBias(worldPos) * 0.35);
            list.add(new Entry(worldPos, expected, worldPos.getY() * 8.0 + dist + orderBias));
        }

        list.sort(Comparator.comparingDouble(Entry::score));
        List<ScaffoldController.HighTarget> out = new ArrayList<>(list.size());
        for (int i = 0, n = list.size(); i < n; i++) {
            Entry en = list.get(i);
            out.add(new ScaffoldController.HighTarget(en.pos(), en.expected()));
        }
        return out;
    }

    private static BlockHitResult getStrictCrosshairMatch(Minecraft mc, ActionCandidate a) {
        HitResult hr = mc.hitResult;
        if (hr instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(a.clickedBlockPos())) {
            boolean isBreak = a.kind() == ActionKind.BREAK_WRONG;
            if (mc.player != null && mc.level != null
                    && !ReachCheck.isLiveHitWithinReach(mc.player, mc.level, bhr, isBreak)) {
                return null;
            }
            if (a.kind() == ActionKind.CONFIGURE || a.kind() == ActionKind.BREAK_WRONG || a.kind() == ActionKind.WATERLOG) {
                return bhr;
            }
            if (a.clickedFace() == bhr.getDirection()
                    && bhr.getLocation().distanceToSqr(a.hitPoint()) <= 0.62 * 0.62) {
                return bhr;
            }
        }
        return null;
    }

    private static boolean executeLegitClick(Minecraft mc, LocalPlayer player, ActionCandidate a, BlockHitResult realCrosshairHit) {
        if (mc.gameMode == null) return false;
        boolean usesHotbarItem = a.kind() == ActionKind.PLACE
                || a.kind() == ActionKind.PLACE_WATER
                || a.kind() == ActionKind.PLACE_LAVA
                || a.kind() == ActionKind.WATERLOG;
        if (usesHotbarItem && activeHotbarSlot >= 0) {
            Inventory inv = player.getInventory();
            if (inv.getSelectedSlot() != activeHotbarSlot) {
                HumanHotbarController.stepTowardSlot(player, activeHotbarSlot);
                hotbarSwapDelay = HumanRhythmEngine.exGaussianTicks(2.4, 0.65, 0.95, 2, 6);
                return false;
            }
        }

        boolean bucketFallback = a.kind() == ActionKind.PLACE_WATER
                || a.kind() == ActionKind.PLACE_LAVA
                || a.kind() == ActionKind.WATERLOG;
        ClickArbiter.Source src = (activeActionIsMistake || activeActionIsOrientMistake)
                ? ClickArbiter.Source.MICRO_MISTAKE
                : ClickArbiter.Source.HUMAN_PLACER;
        InteractionResult result = performLegitUseItemOn(mc, player, realCrosshairHit, bucketFallback, false, src);
        return result.consumesAction();
    }

    /**
     * Drives vanilla {@code mc.options.keyUse} natively so {@code Minecraft.handleKeybinds()}
     * executes {@code startUseItem()} at exact vanilla tick order with native {@code pick(1.0F)},
     * {@code rightClickDelay}, {@code swing}, and {@code itemUsed} handling.
     *
     * Note: Because this runs during {@code START_CLIENT_TICK}, {@code InteractionResult.SUCCESS}
     * indicates the key click was queued for vanilla tick handling rather than confirmed server-side;
     * callers verify actual block state changes asynchronously.
     */
    public static InteractionResult performLegitUseItemOn(Minecraft mc, LocalPlayer player, BlockHitResult hit,
                                                          boolean fallbackUseItem, boolean skipInteractiveUseOn) {
        return performLegitUseItemOn(mc, player, hit, fallbackUseItem, skipInteractiveUseOn, ClickArbiter.Source.HUMAN_PLACER);
    }

    public static InteractionResult performLegitUseItemOn(Minecraft mc, LocalPlayer player, BlockHitResult hit,
                                                          boolean fallbackUseItem, boolean skipInteractiveUseOn,
                                                          ClickArbiter.Source source) {
        if (mc == null || mc.options == null || player == null) return InteractionResult.PASS;
        if (hit != null && hit.getType() == HitResult.Type.BLOCK && mc.level != null) {
            if (!ReachCheck.isLiveHitWithinReach(player, mc.level, hit, false)) {
                return InteractionResult.PASS;
            }
            // Vanilla startUseItem() consumes mc.hitResult rather than the passed hit, so guard both
            if (!fallbackUseItem && mc.hitResult instanceof BlockHitResult liveHit
                    && liveHit.getType() == HitResult.Type.BLOCK
                    && !ReachCheck.isLiveHitWithinReach(player, mc.level, liveHit, false)) {
                return InteractionResult.PASS;
            }
        }
        ItemStack handStack = player.getMainHandItem();
        if (skipInteractiveUseOn && mc.level != null && !player.isShiftKeyDown()
                && mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && RedstonePlacementRules.isInteractiveBlock(mc.level.getBlockState(bhr.getBlockPos()))) {
            return InteractionResult.PASS;
        }
        String actionDesc = (hit != null)
                ? ("useOn:" + hit.getBlockPos().toShortString())
                : (fallbackUseItem ? "useItem" : "use");
        if (!ClickArbiter.tryAcquireClick(source != null ? source : ClickArbiter.Source.HUMAN_PLACER, actionDesc)) {
            return InteractionResult.PASS;
        }
        // Freeze rotation on click tick and drop any un-flushed mouse counts so packets match crosshair raycast
        HumanLookController.clearPendingCounts();
        RotationFreeze.pin(player.getYRot(), player.getXRot());
        lastInteractionClickTick = localTick;
        if (Block.byItem(handStack.getItem()) instanceof SignBlock || handStack.getItem() instanceof HangingSignItem) {
            expectSignGuiUntilTick = localTick + 100;
        }
        KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyUse));
        return InteractionResult.SUCCESS;
    }

    public static void releaseAttackKey(Minecraft mc) {
        if (mc != null && mc.options != null) {
            mc.options.keyAttack.setDown(false);
        }
        attackKeyHeldBySleek = false;
    }

    /**
     * Drives vanilla {@code mc.options.keyAttack} natively so {@code Minecraft.handleKeybinds()}
     * executes {@code startAttack()} / {@code continueAttack()} with authentic vanilla
     * {@code missTime}, {@code destroyDelay}, swing animations, and packet ordering.
     */
    public static boolean performLegitAttackBlock(Minecraft mc, LocalPlayer player, BlockPos pos, Direction face, boolean initialHit) {
        return performLegitAttackBlock(mc, player, pos, face, initialHit, ClickArbiter.Source.HUMAN_PLACER);
    }

    public static boolean performLegitAttackBlock(Minecraft mc, LocalPlayer player, BlockPos pos, Direction face,
                                                  boolean initialHit, ClickArbiter.Source source) {
        if (mc == null || mc.options == null || player == null || pos == null || face == null) return false;
        if (mc.level != null && mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK
                && !ReachCheck.isLiveHitWithinReach(player, mc.level, bhr, true)) {
            releaseAttackKey(mc);
            return false;
        }
        if (initialHit) {
            if (!ClickArbiter.tryAcquireClick(source != null ? source : ClickArbiter.Source.HUMAN_PLACER,
                    "attack:" + pos.toShortString())) {
                return false;
            }
            HumanLookController.clearPendingCounts();
            RotationFreeze.pin(player.getYRot(), player.getXRot());
            KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyAttack));
        }
        mc.options.keyAttack.setDown(true);
        attackKeyHeldBySleek = true;
        return true;
    }

    private static void scheduleOrganicHumanDelay(Minecraft mc, SleekConfig cfg, boolean inFlow) {
        if (inFlow) consecutiveBurst++;
        else consecutiveBurst = 0;

        HumanRhythmEngine.recordAction(inFlow);

        if (--blocksUntilFocusShift <= 0) {
            blocksUntilFocusShift = HumanLookController.exponentialTicks(55.0, 22, 120);
            preferredVantageDist = 1.85 + RNG.nextDouble() * 1.40;
            // Focus-shift pace fluctuation only; session fatigue & 1/f pace are applied once inside exGaussianTicks
            focusPaceMult = HumanRhythmEngine.softBoundFloat((float) Math.exp(RNG.nextGaussian() * 0.13), 0.78f, 1.38f);
        }

        double baseMu = (1.9 + (1.0 - cfg.buildSpeed) * 5.6) * focusPaceMult;
        if (consecutiveBurst >= 2) baseMu *= 0.74;
        else if (!inFlow) baseMu *= 1.24;
        double sigma = Math.max(0.65, baseMu * 0.20);
        double tau = Math.max(0.95, baseMu * (inFlow ? 0.28 : 0.42));
        int delay = HumanRhythmEngine.exGaussianTicks(baseMu, sigma, tau, 2, 26);

        // True memoryless exponential session breaks (decoupled from fixed uniform windows)
        // Never trigger long/medium AFK pauses while perched on scaffolding.
        boolean onScaffoldNow = mc != null && mc.level != null && mc.player != null
                && isStandingOnScaffolding(mc.level, mc.player);
        boolean intentionalBreak = false;
        float pauseScale = HumanRhythmEngine.getPauseScale();
        if (!onScaffoldNow && localTick >= nextLongAfkTick) {
            nextLongAfkTick = localTick + HumanLookController.exponentialTicks(15000.0 / pauseScale, 6000, 32000);
            nextMedPauseTick = localTick + HumanLookController.exponentialTicks(3800.0 / pauseScale, 1400, 9600);
            nextShortPauseTick = localTick + HumanLookController.exponentialTicks(950.0 / pauseScale, 360, 2400);
            sessionBuildTicks = 0;
            consecutiveBurst = 0;
            boolean multiMinAfk = RNG.nextFloat() < 0.35f;
            int afkTicks = multiMinAfk
                    ? HumanLookController.logNormalTicks(3400.0 * pauseScale, 0.35, 1800, 5600)
                    : HumanLookController.logNormalTicks(1450.0 * pauseScale, 0.38, 700, 3000);
            if (multiMinAfk) HumanRhythmEngine.resetSessionFatigue();
            else HumanRhythmEngine.recordRestTicks(afkTicks);
            delay += afkTicks;
            deepAfkPauseActive = true;
            deepAfkInitialTicks = delay;
            intentionalBreak = true;
            statusText = multiMinAfk ? "AFK BREAK" : "INSPECTING";
            if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
        } else if (!onScaffoldNow && localTick >= nextMedPauseTick) {
            nextMedPauseTick = localTick + HumanLookController.exponentialTicks(3800.0 / pauseScale, 1400, 9600);
            nextShortPauseTick = localTick + HumanLookController.exponentialTicks(950.0 / pauseScale, 360, 2400);
            consecutiveBurst = 0;
            int medPause = HumanLookController.logNormalTicks(210.0 * pauseScale, 0.42, 95, 480);
            HumanRhythmEngine.recordRestTicks(medPause);
            delay += medPause;
            intentionalBreak = true;
            statusText = "INSPECTING";
            if (mc != null && mc.player != null && mc.level != null
                    && !mc.player.isInWater()
                    && !ScaffoldController.isBusy() && RNG.nextFloat() < 0.40f) {
                tryWalkStepBackAdmire(mc.player, mc.level);
            }
            if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
            if (!HumanLookController.isActive() && mc != null && mc.player != null) {
                double ang = Math.toRadians(mc.player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 80.0f + 90.0f);
                Vec3 lookPt = mc.player.getEyePosition().add(
                        Math.cos(ang) * 5.5, (RNG.nextDouble() - 0.30) * 2.8, Math.sin(ang) * 5.5);
                HumanLookController.aimAt(lookPt);
            }
        } else if (localTick >= nextShortPauseTick) {
            nextShortPauseTick = localTick + HumanLookController.exponentialTicks(950.0 / pauseScale, 360, 2400);
            consecutiveBurst = 0;
            int shortPause = HumanLookController.logNormalTicks(55.0 * pauseScale, 0.42, 24, 130);
            HumanRhythmEngine.recordRestTicks(shortPause);
            delay += shortPause;
            intentionalBreak = true;
            statusText = "INSPECTING";
            if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
        } else if (--blocksUntilMicroBreak <= 0) {
            blocksUntilMicroBreak = HumanLookController.exponentialTicks(12.0 / pauseScale, 5, 28);
            consecutiveBurst = 0;
            int microBreak = HumanRhythmEngine.exGaussianTicks(7.5 * pauseScale, 2.2, 3.8, 4, 22);
            HumanRhythmEngine.recordRestTicks(microBreak);
            delay += microBreak;
            intentionalBreak = true;
        } else if (RNG.nextFloat() < cfg.pauseChance * 0.045f * pauseScale) {
            int glancePause = HumanRhythmEngine.exGaussianTicks(16.0 * pauseScale, 4.5, 8.5, 9, 46);
            HumanRhythmEngine.recordRestTicks(glancePause);
            delay += glancePause;
            intentionalBreak = true;
            statusText = "INSPECTING";
            if (cfg.glanceAtPlayers) tryGlanceAtNearbyFriend(mc);
        }
        cooldownTicks = delay;
        if (intentionalBreak) {
            intentionalRestUntilTick = localTick + delay + 40L;
        }
    }

    private static ActionCandidate findVisibleReachableAction(LocalPlayer player, ClientLevel level, SleekConfig cfg) {
        Vec3 eye = player.getEyePosition();

        if (accidentalMisplacePos != null) {
            BlockState stray = level.getBlockState(accidentalMisplacePos);
            if (stray.canBeReplaced() || !canSafelyBreakWrongBlock(level, accidentalMisplacePos, stray)) {
                accidentalMisplacePos = null;
            } else {
                SupportHit breakHit = findVisibleSelfFace(level, player, eye, accidentalMisplacePos);
                if (breakHit != null) {
                    return new ActionCandidate(ActionKind.BREAK_WRONG, accidentalMisplacePos, Blocks.AIR.defaultBlockState(),
                            accidentalMisplacePos, breakHit.face(), breakHit.hitVec(), Items.AIR, false, false, -500.0);
                }
            }
        }

        if (!BlueprintManager.hasPlacement()) return null;

        pendingSelfOverhangStepSpot = null;
        pendingSelfBlockEvacTarget = null;
        BlockPos feetNowForOverhang = HumanNavigator.getPlayerFeetPos(player);
        boolean onScaffold = isStandingOnScaffolding(level, player);
        boolean applySneakDrop = !player.isCrouching() && !onScaffold;
        boolean checkScaffoldSneak = onScaffold && !player.isCrouching();
        Inventory inv = player.getInventory();
        int currentSlot = inv.getSelectedSlot();
        boolean hasHeadroom = HumanNavigator.isTraversableBlock(level, HumanNavigator.getPlayerFeetPos(player).above(2));
        boolean allowJump = player.onGround() && !onScaffold && !player.isInWater() && hasHeadroom;
        double activeReach = Math.max(ReachCheck.getPlaceReach(BUILD_REACH), ReachCheck.getBreakReach(BUILD_REACH));
        double maxDistSq = (activeReach + 0.5) * (activeReach + 0.5);
        int maxLayerY = computeActiveLayerY(player, level);
        Vec3 gazeDir = player.getViewVector(1.0f);
        boolean hasRunStep = lastPlacedPos != null && prevPlacedPos != null
                && lastPlacedPos.distManhattan(prevPlacedPos) == 1;
        int runDx = hasRunStep ? (lastPlacedPos.getX() - prevPlacedPos.getX()) : 0;
        int runDy = hasRunStep ? (lastPlacedPos.getY() - prevPlacedPos.getY()) : 0;
        int runDz = hasRunStep ? (lastPlacedPos.getZ() - prevPlacedPos.getZ()) : 0;
        ActionCandidate[] best = {null};
        thoughtCandidatesScratch.clear();

        BlueprintManager.forEachBlockNear(eye, activeReach + 0.5, pb -> {
            BlockPos worldPos = pb.worldPos();
            if (worldPos.getY() > maxLayerY || !level.isLoaded(worldPos)) return;
            BlockState expected = pb.expectedState();
            if (isTemporarilySkipped(worldPos) || isPendingConfirm(worldPos)) return;

            double distSq = eye.distanceToSqr(worldPos.getX() + 0.5, worldPos.getY() + 0.5, worldPos.getZ() + 0.5);
            if (distSq > maxDistSq) return;

            BlockState actual = level.getBlockState(worldPos);
            if (BlueprintManager.isBlockSatisfied(level, worldPos, actual, expected)) return;

            if (RedstonePlacementRules.needsRightClickConfig(actual, expected)) {
                SupportHit tuneHit = findVisibleSelfFace(level, player, eye, worldPos);
                if (tuneHit != null) {
                    double score = worldPos.getY() * 4.5 + Math.sqrt(distSq) - 4.0;
                    if (best[0] == null || score < best[0].score()) {
                        best[0] = new ActionCandidate(ActionKind.CONFIGURE, worldPos, expected,
                                worldPos, tuneHit.face(), tuneHit.hitVec(), Items.AIR, false, false, score);
                    }
                }
                return;
            }

            if (RedstonePlacementRules.needsWaterlogging(level, worldPos, actual, expected)) {
                if (BlueprintManager.isWaterReadyToPlace(level, worldPos)
                        && SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    boolean interactive = RedstonePlacementRules.isInteractiveBlock(actual);
                    SupportHit waterHit = interactive
                            ? findVisibleFluidPourFace(level, player, eye, worldPos, cfg.aimJitter, applySneakDrop, checkScaffoldSneak, false)
                            : findVisibleSelfFace(level, player, eye, worldPos);
                    if (waterHit != null) {
                        int wbSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.WATER_BUCKET);
                        double score = worldPos.getY() * 4.5 + Math.sqrt(distSq) + 5.0
                                + (wbSlot == currentSlot ? -3.0 : (wbSlot >= 0 ? -1.0 : 1.0));
                        if (best[0] == null || score < best[0].score()) {
                            best[0] = new ActionCandidate(ActionKind.WATERLOG, worldPos, expected,
                                    waterHit.clickedPos(), waterHit.face(), waterHit.hitVec(), Items.WATER_BUCKET,
                                    false, waterHit.needsSneak(), score);
                        }
                    }
                }
                return;
            }

            if (RedstonePlacementRules.isWaterSource(expected)) {
                if (!actual.canBeReplaced()) {
                    if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                        SupportHit breakHit = findVisibleSelfFace(level, player, eye, worldPos);
                        if (breakHit != null) {
                            double score = worldPos.getY() * 4.5 + Math.sqrt(distSq) - 1.5;
                            if (best[0] == null || score < best[0].score()) {
                                best[0] = new ActionCandidate(ActionKind.BREAK_WRONG, worldPos, expected,
                                        worldPos, breakHit.face(), breakHit.hitVec(), Items.AIR, false, false, score);
                            }
                        }
                    }
                    return;
                }
                if (BlueprintManager.isWaterReadyToPlace(level, worldPos)
                        && SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    SupportHit pourHit = findVisibleFluidPourFace(level, player, eye, worldPos, cfg.aimJitter, applySneakDrop, checkScaffoldSneak, false);
                    if (pourHit != null) {
                        int wbSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.WATER_BUCKET);
                        double score = worldPos.getY() * 4.5 + BlueprintManager.getBuildOrderBias(worldPos)
                                + Math.sqrt(distSq)
                                + (wbSlot == currentSlot ? -3.0 : (wbSlot >= 0 ? -1.0 : 1.0));
                        if (best[0] == null || score < best[0].score()) {
                            best[0] = new ActionCandidate(ActionKind.PLACE_WATER, worldPos, expected,
                                    pourHit.clickedPos(), pourHit.face(), pourHit.hitVec(), Items.WATER_BUCKET,
                                    false, pourHit.needsSneak(), score);
                        }
                    }
                }
                return;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                if (!actual.canBeReplaced()) {
                    if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                        SupportHit breakHit = findVisibleSelfFace(level, player, eye, worldPos);
                        if (breakHit != null) {
                            double score = worldPos.getY() * 4.5 + Math.sqrt(distSq) - 1.5;
                            if (best[0] == null || score < best[0].score()) {
                                best[0] = new ActionCandidate(ActionKind.BREAK_WRONG, worldPos, expected,
                                        worldPos, breakHit.face(), breakHit.hitVec(), Items.AIR, false, false, score);
                            }
                        }
                    }
                    return;
                }
                if (!player.getBoundingBox().inflate(0.38).intersects(new AABB(worldPos))
                        && BlueprintManager.isLavaReadyToPlace(level, worldPos)
                        && SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET)) {
                    SupportHit pourHit = findVisibleFluidPourFace(level, player, eye, worldPos, cfg.aimJitter, applySneakDrop, checkScaffoldSneak, true);
                    if (pourHit != null) {
                        int lbSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.LAVA_BUCKET);
                        double score = worldPos.getY() * 4.5 + BlueprintManager.getBuildOrderBias(worldPos)
                                + Math.sqrt(distSq)
                                + (lbSlot == currentSlot ? -3.0 : (lbSlot >= 0 ? -1.0 : 1.0));
                        if (best[0] == null || score < best[0].score()) {
                            best[0] = new ActionCandidate(ActionKind.PLACE_LAVA, worldPos, expected,
                                    pourHit.clickedPos(), pourHit.face(), pourHit.hitVec(), Items.LAVA_BUCKET,
                                    false, pourHit.needsSneak(), score);
                        }
                    }
                }
                return;
            }

            boolean secondSlab = RedstonePlacementRules.needsSecondSlab(actual, expected);
            boolean stackAdd = !secondSlab && RedstonePlacementRules.needsStackAdd(actual, expected);
            boolean multifaceAdd = !secondSlab && !stackAdd && RedstonePlacementRules.needsMultifaceAdd(actual, expected);

            if (!secondSlab && !stackAdd && !multifaceAdd && !actual.canBeReplaced()) {
                if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                    SupportHit breakHit = findVisibleSelfFace(level, player, eye, worldPos);
                    if (breakHit != null) {
                        double score = worldPos.getY() * 4.5 + Math.sqrt(distSq) - 1.5;
                        if (best[0] == null || score < best[0].score()) {
                            best[0] = new ActionCandidate(ActionKind.BREAK_WRONG, worldPos, expected,
                                    worldPos, breakHit.face(), breakHit.hitVec(), Items.AIR, false, false, score);
                        }
                    }
                }
                return;
            }

            if (!secondSlab && (BlueprintManager.wouldSealUnfilledWater(level, worldPos)
                    || isBlockedByOrderingGuard(level, worldPos, inv))) return;
            if (!secondSlab && !RedstonePlacementRules.canBlockSurviveAt(level, worldPos, expected)) return;
            if (wouldPlacementIntersectPlayer(level, player, worldPos, actual, expected)) {
                Item blockedItem = RedstonePlacementRules.getRequiredItem(expected);
                if (blockedItem != Items.AIR && SurvivalSupplyManager.hasItemInInventory(inv, blockedItem)) {
                    boolean feetOrHeadInTarget = feetNowForOverhang.equals(worldPos)
                            || feetNowForOverhang.above().equals(worldPos)
                            || (expected.getBlock() instanceof DoorBlock && feetNowForOverhang.equals(worldPos.above()));
                    if (!feetOrHeadInTarget && pendingSelfOverhangStepSpot == null) {
                        // Slightly overhanging the block edge — re-center onto our current tile cleanly
                        pendingSelfOverhangStepSpot = feetNowForOverhang.immutable();
                    } else if (pendingSelfBlockEvacTarget == null) {
                        // Actually standing inside/on this target block (including bottom slab needing double slab,
                        // open gate/door/trapdoor, or full cube) — actively step aside to an adjacent reach tile!
                        pendingSelfBlockEvacTarget = worldPos.immutable();
                    }
                }
                return;
            }
            if (!secondSlab && !stackAdd && hasBlockingEntityInCollision(level, player, worldPos, expected)) {
                return;
            }
            if (!secondSlab && !stackAdd
                    && expected.hasProperty(BlockStateProperties.BED_PART)
                    && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                AABB headBox = new AABB(worldPos.relative(expected.getValue(BlockStateProperties.HORIZONTAL_FACING)));
                if (!level.getEntities(player, headBox, e -> !e.isSpectator() && e.isPickable()).isEmpty()) {
                    return;
                }
            }

            double selfTrapPenalty = 0.0;
            if (!onScaffold && !ScaffoldController.isOnTempPillar()
                    && !secondSlab && !stackAdd && !expected.getCollisionShape(level, worldPos).isEmpty()) {
                BlockPos bpOrigin = BlueprintManager.getOrigin();
                BlockPos playerFeet = HumanNavigator.getPlayerFeetPos(player);
                if (bpOrigin != null && playerFeet.getY() >= bpOrigin.getY() + 2 && worldPos.distManhattan(playerFeet) <= 3) {
                    int trapImpact = evaluateSelfTrapRisk(level, playerFeet, worldPos);
                    if (trapImpact >= 2) return;
                    else if (trapImpact == 1) selfTrapPenalty = 14.0;
                }
            }

            Item neededItem = RedstonePlacementRules.getRequiredItem(expected);
            if (neededItem == Items.AIR || !SurvivalSupplyManager.hasItemInInventory(inv, neededItem)) return;

            boolean crouchedFor6Way = player.isCrouching() && !onScaffold && RedstonePlacementRules.uses6WayLook(expected);
            Vec3 supportEye = crouchedFor6Way ? eye.add(0, CROUCH_EYE_DROP, 0) : eye;
            boolean supportSneakDrop = applySneakDrop || crouchedFor6Way;
            SupportHit support = stackAdd
                    ? findVisibleSelfFace(level, player, eye, worldPos)
                    : (secondSlab
                    ? findDoubleSlabFace(level, player, eye, worldPos, actual, cfg.aimJitter)
                    : findVisibleSupportFace(level, player, supportEye, worldPos, expected, cfg.aimJitter, allowJump, supportSneakDrop, checkScaffoldSneak));
            if (support == null) {
                if (!secondSlab && RedstonePlacementRules.isReplaceableObstacle(level, worldPos, actual)) {
                    SupportHit clearObs = findVisibleSelfFace(level, player, eye, worldPos);
                    if (clearObs != null) {
                        double obsScore = worldPos.getY() * 4.5 + Math.sqrt(distSq) - 1.5;
                        if (best[0] == null || obsScore < best[0].score()) {
                            best[0] = new ActionCandidate(ActionKind.BREAK_WRONG, worldPos, expected,
                                    worldPos, clearObs.face(), clearObs.hitVec(), Items.AIR, false, false, obsScore);
                        }
                    }
                }
                return;
            }
            if (support.needsJump() && !secondSlab && !expected.getCollisionShape(level, worldPos).isEmpty()
                    && player.getBoundingBox().move(0.0, 1.25, 0.0).intersects(new AABB(worldPos))) {
                return;
            }

            int hotbarSlot = SurvivalSupplyManager.findHotbarItem(inv, neededItem);
            double score = worldPos.getY() * 4.5
                    + BlueprintManager.getBuildOrderBias(worldPos)
                    + (secondSlab ? 0.0 : BlueprintManager.getEnclosingPenalty(level, worldPos, inv))
                    + selfTrapPenalty
                    + (support.needsJump() ? 2.8 : 0.0)
                    + (secondSlab ? -5.5 : 0.0);
            BlockPos anchorGoal = ScaffoldController.getSupportAnchorTarget();
            if (anchorGoal != null && anchorGoal.equals(worldPos)) score -= 15.0;
            if (onScaffold && support.needsSneak()) score += 2.2;
            score += (cfg.clusterBuilding && lastPlacedPos != null)
                    ? Math.sqrt(worldPos.distSqr(lastPlacedPos)) * 1.9
                    : Math.sqrt(distSq);
            // Localized 8x8 spatial chunking: finish one local section/room/pillar before hopping elsewhere
            if (cfg.clusterBuilding && lastPlacedPos != null) {
                int sdx = Math.abs((worldPos.getX() >> 3) - (lastPlacedPos.getX() >> 3));
                int sdz = Math.abs((worldPos.getZ() >> 3) - (lastPlacedPos.getZ() >> 3));
                if (sdx == 0 && sdz == 0) {
                    score -= 2.6;
                } else if (sdx <= 1 && sdz <= 1) {
                    score -= 0.9;
                }
            }
            // Directional wall/row run-continuity: real players sweep straight lines/rows instead of zig-zagging
            if (cfg.clusterBuilding && hasRunStep
                    && (worldPos.getX() - lastPlacedPos.getX()) == runDx
                    && (worldPos.getY() - lastPlacedPos.getY()) == runDy
                    && (worldPos.getZ() - lastPlacedPos.getZ()) == runDz) {
                score -= 1.45;
            }
            // Gaze-cone visual preference: naturally finish blocks inside current field of view before spinning around
            Vec3 toTarget = support.hitVec().subtract(eye);
            double toLen = toTarget.length();
            if (toLen > 1.0e-5) {
                double dot = Mth.clamp(gazeDir.dot(toTarget.scale(1.0 / toLen)), -1.0, 1.0);
                score += (1.0 - dot) * 1.15;
            }
            // 3-block lookahead cluster chain bonus: prefer blocks that connect smoothly into 3+ queued blocks we already carry
            int lookaheadChain = 0;
            BlockPos[] adjLookahead = {
                    worldPos.north(), worldPos.south(), worldPos.east(), worldPos.west(), worldPos.above()
            };
            for (BlockPos nb : adjLookahead) {
                if (nb.getY() > maxLayerY) continue;
                BlockState nbExp = BlueprintManager.getExpectedState(nb);
                if (nbExp == null || nbExp.isAir()) continue;
                BlockState nbAct = level.getBlockState(nb);
                if (BlueprintManager.isBlockSatisfied(level, nb, nbAct, nbExp)) continue;
                Item nbItem = RedstonePlacementRules.getRequiredItem(nbExp);
                if (nbItem != Items.AIR && SurvivalSupplyManager.hasItemInInventory(inv, nbItem)) {
                    lookaheadChain++;
                    if (nbItem == neededItem) lookaheadChain++;
                    if (lookaheadChain >= 4) break;
                }
            }
            score -= Math.min(4, lookaheadChain) * 0.55;

            if (hotbarSlot == currentSlot) {
                score -= 3.5;
                if (neededItem == lastPlacedItem) score -= 0.45;
            } else if (hotbarSlot >= 0) {
                score -= 1.8;
            } else {
                score += 1.2;
            }
            // Subtle tie-jitter between equally safe adjacent blocks breaks grid-like print patterns
            score += (RNG.nextFloat() - 0.5f) * 1.10f;

            ActionCandidate cand = new ActionCandidate(ActionKind.PLACE, worldPos, expected,
                    support.clickedPos(), support.face(), support.hitVec(),
                    neededItem, support.needsJump(), support.needsSneak(), score);
            if (thoughtCandidatesScratch.size() < 24) {
                thoughtCandidatesScratch.add(cand);
            }
            if (best[0] == null || score < best[0].score()) {
                best[0] = cand;
            }
        });
        thoughtPathTargets.clear();
        if (best[0] != null && !thoughtCandidatesScratch.isEmpty()) {
            thoughtCandidatesScratch.sort(Comparator.comparingDouble(ActionCandidate::score));
            BlockPos chosen = best[0].targetPos();
            for (int i = 0, n = thoughtCandidatesScratch.size(); i < n && thoughtPathTargets.size() < 3; i++) {
                BlockPos tp = thoughtCandidatesScratch.get(i).targetPos();
                if (!tp.equals(chosen) && !thoughtPathTargets.contains(tp)) {
                    thoughtPathTargets.add(tp);
                }
            }
        }
        return best[0];
    }

    private static boolean tryWalkToBestBlueprintSpot(LocalPlayer player, ClientLevel level, SleekConfig cfg,
                                                      Set<BlockPos> playerReachable, boolean reachableComplete) {
        List<BlueprintManager.PlacedBlock> placedBlocks = BlueprintManager.getPlacedBlocks();
        if (placedBlocks.isEmpty()) return false;

        long deadline = System.nanoTime() + WALK_PLANNER_BUDGET_NANOS;
        Inventory inv = player.getInventory();
        int currentSlot = inv.getSelectedSlot();
        Vec3 playerPos = player.position();

        record TargetEntry(BlockPos pos, BlockState expected, BlockState actual, ActionKind kind, double score) {}
        List<TargetEntry> targets = new ArrayList<>();
        int maxLayerY = computeActiveLayerY(player, level);

        for (int i = 0, n = placedBlocks.size(); i < n; i++) {
            BlueprintManager.PlacedBlock pb = placedBlocks.get(i);
            BlockPos worldPos = pb.worldPos();
            if (worldPos.getY() > maxLayerY) continue;
            BlockState expected = pb.expectedState();
            if (isTemporarilySkipped(worldPos)) continue;

            BlockState actual = level.getBlockState(worldPos);
            if (BlueprintManager.isBlockSatisfied(level, worldPos, actual, expected)) continue;

            double dist = Math.sqrt(playerPos.distanceToSqr(worldPos.getX() + 0.5, worldPos.getY(), worldPos.getZ() + 0.5));

            if (RedstonePlacementRules.needsRightClickConfig(actual, expected)) {
                targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.CONFIGURE, worldPos.getY() * 6.5 + dist - 3.0));
                continue;
            }
            if (RedstonePlacementRules.needsWaterlogging(level, worldPos, actual, expected)) {
                if (BlueprintManager.isWaterReadyToPlace(level, worldPos)
                        && SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.WATERLOG, worldPos.getY() * 6.5 + dist + 5.0));
                }
                continue;
            }
            if (RedstonePlacementRules.isWaterSource(expected)) {
                if (!actual.canBeReplaced()) {
                    if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                        targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.BREAK_WRONG, worldPos.getY() * 6.5 + dist - 1.5));
                    }
                    continue;
                }
                if (BlueprintManager.isWaterReadyToPlace(level, worldPos)
                        && hasAnyFluidPourNeighbor(level, worldPos, false)
                        && SurvivalSupplyManager.hasSpendableWaterBucket(player, level)) {
                    targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.PLACE_WATER,
                            worldPos.getY() * 6.5 + dist + BlueprintManager.getBuildOrderBias(worldPos)));
                }
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                if (!actual.canBeReplaced()) {
                    if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                        targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.BREAK_WRONG, worldPos.getY() * 6.5 + dist - 1.5));
                    }
                    continue;
                }
                if (BlueprintManager.isLavaReadyToPlace(level, worldPos)
                        && hasAnyFluidPourNeighbor(level, worldPos, true)
                        && SurvivalSupplyManager.hasItemInInventory(inv, Items.LAVA_BUCKET)) {
                    targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.PLACE_LAVA,
                            worldPos.getY() * 6.5 + dist + BlueprintManager.getBuildOrderBias(worldPos)));
                }
                continue;
            }

            boolean secondSlab = RedstonePlacementRules.needsSecondSlab(actual, expected)
                    || RedstonePlacementRules.needsStackAdd(actual, expected)
                    || RedstonePlacementRules.needsMultifaceAdd(actual, expected);
            if (!secondSlab && !actual.canBeReplaced()) {
                if (canSafelyBreakWrongBlock(level, worldPos, actual)) {
                    targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.BREAK_WRONG, worldPos.getY() * 6.5 + dist - 1.5));
                }
                continue;
            }

            if (!secondSlab && (BlueprintManager.wouldSealUnfilledWater(level, worldPos)
                    || isBlockedByOrderingGuard(level, worldPos, inv))) continue;
            Item neededItem = RedstonePlacementRules.getRequiredItem(expected);
            if (neededItem == Items.AIR || !SurvivalSupplyManager.hasItemInInventory(inv, neededItem)) continue;
            if (!secondSlab && !RedstonePlacementRules.hasValidPlacementSupport(level, worldPos, expected)) continue;
            if (!secondSlab && !RedstonePlacementRules.canBlockSurviveAt(level, worldPos, expected)) continue;

            int hotbarSlot = SurvivalSupplyManager.findHotbarItem(inv, neededItem);
            double score = worldPos.getY() * 6.5 + dist
                    + BlueprintManager.getBuildOrderBias(worldPos)
                    + (secondSlab ? 0.0 : BlueprintManager.getEnclosingPenalty(level, worldPos, inv))
                    + (secondSlab ? -5.5 : 0.0);
            BlockPos anchorGoal = ScaffoldController.getSupportAnchorTarget();
            if (anchorGoal != null && anchorGoal.equals(worldPos)) score -= 15.0;
            if (cfg.clusterBuilding && lastPlacedPos != null) {
                int sdx = Math.abs((worldPos.getX() >> 3) - (lastPlacedPos.getX() >> 3));
                int sdz = Math.abs((worldPos.getZ() >> 3) - (lastPlacedPos.getZ() >> 3));
                if (sdx == 0 && sdz == 0) {
                    score -= 3.8;
                } else if (sdx <= 1 && sdz <= 1) {
                    score -= 1.2;
                }
            }
            if (cfg.clusterBuilding && hotbarSlot == currentSlot) score -= 2.5;
            else if (hotbarSlot >= 0) score -= 1.0;

            targets.add(new TargetEntry(worldPos, expected, actual, ActionKind.PLACE, score));
        }

        targets.sort(Comparator.comparingDouble(TargetEntry::score));

        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        unwalkableUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());

        record WalkChoice(BlockPos spot, BlockPos targetPos, BlockState expected, double targetDist, double comboScore, boolean far) {}
        List<WalkChoice> rankedChoices = new ArrayList<>();
        Set<BlockPos> seenSpots = new HashSet<>();
        int checks = Math.min(80, targets.size());
        int clusterSample = Math.min(20, targets.size());

        for (int i = 0; i < checks; i++) {
            if (System.nanoTime() > deadline) break;
            if (rankedChoices.size() >= 6 && i >= 12) break;
            TargetEntry t = targets.get(i);
            List<BlockPos> vantages = findStandingVantages(level, player, t.pos(), t.expected(), t.actual(), t.kind(),
                    playerReachable, reachableComplete, 4);
            for (int v = 0; v < vantages.size(); v++) {
                if (System.nanoTime() > deadline) break;
                BlockPos spot = vantages.get(v);
                if (spot.equals(feetNow) || isBadVantageForTarget(spot, t.pos()) || isUnwalkableSpot(spot) || !seenSpots.add(spot)) continue;
                if (spot.equals(justArrivedSpot) && localTick < justArrivedSpotUntilTick) continue;
                if (playerReachable != null && !playerReachable.contains(spot) && reachableComplete) continue;

                // Score standing spots by how many upcoming blocks (3+ lookahead) are reachable from that single vantage
                double sx = spot.getX() + 0.5;
                double sy = spot.getY() + 1.62;
                double sz = spot.getZ() + 0.5;
                int coveredCount = 0;
                double activePlaceReach = ReachCheck.getPlaceReach(BUILD_REACH);
                double reachSqMax = (activePlaceReach - 0.15) * (activePlaceReach - 0.15);
                for (int k = 0; k < clusterSample; k++) {
                    BlockPos kp = targets.get(k).pos();
                    double dx = (kp.getX() + 0.5) - sx;
                    double dy = (kp.getY() + 0.5) - sy;
                    double dz = (kp.getZ() + 0.5) - sz;
                    if (dx * dx + dy * dy + dz * dz <= reachSqMax) {
                        coveredCount++;
                    }
                }
                double targetDist = Math.sqrt(
                        Math.pow((t.pos().getX() + 0.5) - sx, 2)
                        + Math.pow((t.pos().getY() + 0.5) - sy, 2)
                        + Math.pow((t.pos().getZ() + 0.5) - sz, 2));
                double walkDist = Math.sqrt(feetNow.distSqr(spot));
                double comboScore = t.score() + walkDist * 0.45 - Math.min(6, coveredCount) * 2.15 + v * 0.45;
                boolean far = feetNow.distSqr(spot) > HumanNavigator.MAX_ASTAR_RANGE * HumanNavigator.MAX_ASTAR_RANGE;
                rankedChoices.add(new WalkChoice(spot, t.pos(), t.expected(), targetDist, comboScore, far));
            }
        }

        rankedChoices.sort(Comparator.comparingDouble(WalkChoice::comboScore));
        int aStarBudget = 6;
        int longRangeBudget = 2;
        double preciseDistThreshold = ReachCheck.getPlaceReach(BUILD_REACH) - 0.65;

        for (int i = 0; i < rankedChoices.size(); i++) {
            if (System.nanoTime() > deadline) break;
            WalkChoice choice = rankedChoices.get(i);
            BlockPos spot = choice.spot();
            boolean preciseWalk = (choice.expected() != null && (choice.expected().getBlock() instanceof ChestBlock
                    || RedstonePlacementRules.usesDirectionalPlacement(choice.expected())))
                    || choice.targetDist() > preciseDistThreshold;

            if (playerReachable != null && playerReachable.contains(spot)) {
                boolean started = preciseWalk
                        ? HumanNavigator.navigateToPrecise(level, player, spot)
                        : HumanNavigator.navigateTo(level, player, spot);
                if (started) {
                    walkingForTarget = choice.targetPos();
                    walkingToSpot = spot;
                    statusText = "WALKING";
                    return true;
                }
                unwalkableUntilTick.put(spot, localTick + 80);
                continue;
            }

            if (choice.far()) {
                if (longRangeBudget <= 0) continue;
                longRangeBudget--;
            } else {
                if (aStarBudget <= 0) continue;
                aStarBudget--;
            }

            boolean started = preciseWalk
                    ? HumanNavigator.navigateToPrecise(level, player, spot)
                    : HumanNavigator.navigateTo(level, player, spot);
            if (started) {
                walkingForTarget = choice.targetPos();
                walkingToSpot = spot;
                statusText = "WALKING";
                return true;
            }
            unwalkableUntilTick.put(spot, localTick + 80);
        }
        return false;
    }

    private static List<BlockPos> findStandingVantages(ClientLevel level, LocalPlayer player, BlockPos targetPos,
                                                       BlockState expected, BlockState actual, ActionKind kind,
                                                       Set<BlockPos> onlyIfInSet, int maxNeeded) {
        return findStandingVantages(level, player, targetPos, expected, actual, kind, onlyIfInSet, onlyIfInSet != null, maxNeeded);
    }

    private static List<BlockPos> findStandingVantages(ClientLevel level, LocalPlayer player, BlockPos targetPos,
                                                       BlockState expected, BlockState actual, ActionKind kind,
                                                       Set<BlockPos> playerReachable, boolean filterOnlyReachable, int maxNeeded) {
        record RawSpot(BlockPos pos, double cheapScore, double eyeBoost, int heightAboveBase) {}
        List<RawSpot> raw = new ArrayList<>();
        boolean secondSlab = kind == ActionKind.PLACE && RedstonePlacementRules.needsSecondSlab(actual, expected);
        boolean stackAdd = kind == ActionKind.PLACE && !secondSlab && RedstonePlacementRules.needsStackAdd(actual, expected);
        boolean selfTarget = kind == ActionKind.CONFIGURE || kind == ActionKind.BREAK_WRONG || kind == ActionKind.WATERLOG || stackAdd;
        boolean waterPour = kind == ActionKind.PLACE_WATER;
        boolean lavaPour = kind == ActionKind.PLACE_LAVA;
        BlockPos bpOrigin = BlueprintManager.getOrigin();
        double plannedReach = (kind == ActionKind.BREAK_WRONG)
                ? ReachCheck.getBreakReach(BUILD_REACH)
                : ReachCheck.getPlaceReach(BUILD_REACH);
        double maxGeomReachSq = (plannedReach + 0.9) * (plannedReach + 0.9);
        Vec3 targetCenter = Vec3.atCenterOf(targetPos);
        Direction prefStandDir = (kind == ActionKind.PLACE && !selfTarget && !secondSlab)
                ? RedstonePlacementRules.getPreferredStandingDirection(level, targetPos, expected)
                : null;

        for (int dy = -5; dy <= 3; dy++) {
            double approxEyeDy = dy + EYE_HEIGHT - 0.5;
            double dySq = approxEyeDy * approxEyeDy;
            if (dySq > maxGeomReachSq) continue;
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int horizSq = dx * dx + dz * dz;
                    if (horizSq > 18) continue;
                    if (horizSq == 0 && dy > -2 && !(dy == 1 && (selfTarget || secondSlab))) continue;

                    BlockPos candidateFeet = targetPos.offset(dx, dy, dz);
                    if (filterOnlyReachable && playerReachable != null && !playerReachable.contains(candidateFeet)) continue;
                    if (WaterClutchController.wasJustStrandedPocket(candidateFeet)) continue;
                    if (isBadVantageForTarget(candidateFeet, targetPos) || isUnwalkableSpot(candidateFeet)) continue;
                    if (candidateFeet.equals(justArrivedSpot) && localTick < justArrivedSpotUntilTick) continue;
                    if (!selfTarget && (candidateFeet.equals(targetPos) || candidateFeet.above().equals(targetPos))) {
                        continue;
                    }
                    if (lavaPour && Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && candidateFeet.getY() < targetPos.getY()) {
                        continue;
                    }
                    boolean drySpot = HumanNavigator.isWalkableSpot(level, candidateFeet);
                    boolean shallowWater = !drySpot && HumanNavigator.isShallowSurfaceWaterSpot(level, candidateFeet);
                    boolean surfaceSwim = !drySpot && !shallowWater && HumanNavigator.isSurfaceSwimSpot(level, candidateFeet);
                    if (!drySpot && !shallowWater && !surfaceSwim) continue;

                    double surfY = drySpot ? HumanNavigator.getSurfaceY(level, candidateFeet) : candidateFeet.getY();
                    if (kind == ActionKind.PLACE
                            && wouldStandSpotIntersectPlacement(level, candidateFeet, surfY, targetPos, actual, expected)) {
                        continue;
                    }
                    double eyeBoost = surfaceSwim ? 0.30 : 0.0;
                    double approxEyeY = surfY + eyeBoost + EYE_HEIGHT;
                    double geomSq = targetCenter.distanceToSqr(candidateFeet.getX() + 0.5, approxEyeY, candidateFeet.getZ() + 0.5);
                    if (geomSq > maxGeomReachSq) continue;

                    double distToPlayer = Math.sqrt(player.position().distanceToSqr(
                            candidateFeet.getX() + 0.5, surfY, candidateFeet.getZ() + 0.5));
                    double reachBias = (playerReachable != null && !playerReachable.contains(candidateFeet)) ? 45.0 : 0.0;
                    double facingBias = 0.0;
                    if (prefStandDir != null) {
                        int along = dx * prefStandDir.getStepX() + dz * prefStandDir.getStepZ();
                        int perp = Math.abs(dx * prefStandDir.getStepZ() + dz * prefStandDir.getStepX());
                        if (along > 0 && along >= perp) {
                            facingBias = -12.0;
                        } else if (along > 0) {
                            facingBias = -4.0;
                        } else if (along == 0) {
                            facingBias = 6.0;
                        } else {
                            facingBias = 24.0;
                        }
                    }
                    double comfortPenalty = Math.abs(Math.sqrt(horizSq) - preferredVantageDist) * 0.55;
                    if (HumanNavigator.isAdjacentToLava(level, candidateFeet)) {
                        comfortPenalty += 32.0;
                    }
                    if (lavaPour && horizSq <= 2 && dy <= 0) {
                        comfortPenalty += 18.0;
                    }
                    if (shallowWater) {
                        comfortPenalty += level.getFluidState(candidateFeet).isSource() ? 5.5 : 9.5;
                    } else if (surfaceSwim) {
                        comfortPenalty += 14.0;
                    }
                    int heightAboveBase = bpOrigin != null ? (candidateFeet.getY() - bpOrigin.getY()) : 0;
                    raw.add(new RawSpot(candidateFeet, distToPlayer + comfortPenalty + reachBias + facingBias, surfY - candidateFeet.getY() + eyeBoost, heightAboveBase));
                }
            }
        }
        if (raw.isEmpty()) return List.of();
        raw.sort(Comparator.comparingDouble(RawSpot::cheapScore));

        record Spot(BlockPos pos, double score) {}
        List<Spot> verified = new ArrayList<>(maxNeeded);
        int raycastCap = Math.min(96, raw.size());

        for (int i = 0; i < raycastCap && verified.size() < maxNeeded; i++) {
            RawSpot rs = raw.get(i);
            BlockPos candidateFeet = rs.pos();
            boolean inWaterVantage = HumanNavigator.isWaterFluid(level, candidateFeet);
            boolean onScaffoldVantage = level.getBlockState(candidateFeet.below()).is(Blocks.SCAFFOLDING)
                    || level.getBlockState(candidateFeet).is(Blocks.SCAFFOLDING);
            Vec3 candidateEye = new Vec3(candidateFeet.getX() + 0.5, candidateFeet.getY() + rs.eyeBoost() + EYE_HEIGHT, candidateFeet.getZ() + 0.5);

            SupportHit hit;
            if (selfTarget) {
                if (kind == ActionKind.WATERLOG && RedstonePlacementRules.isInteractiveBlock(actual) && onScaffoldVantage) {
                    continue;
                }
                Vec3 testEye = (kind == ActionKind.WATERLOG && RedstonePlacementRules.isInteractiveBlock(actual))
                        ? candidateEye.subtract(0, CROUCH_EYE_DROP, 0) : candidateEye;
                hit = findVisibleSelfFace(level, player, testEye, targetPos);
            } else if (waterPour || lavaPour) {
                hit = findVisibleFluidPourFace(level, player, candidateEye, targetPos, 0f, true, onScaffoldVantage, lavaPour);
            } else if (secondSlab) {
                hit = findDoubleSlabFace(level, player, candidateEye, targetPos, actual, 0f);
            } else {
                boolean canJumpHere = !inWaterVantage && !onScaffoldVantage
                        && HumanNavigator.isTraversableBlock(level, candidateFeet.above(2));
                hit = findVisibleSupportFace(level, player, candidateEye, targetPos, expected, 0f, canJumpHere, true, onScaffoldVantage);
            }
            if (hit == null) continue;

            double extra = hit.needsJump() ? 3.5 : 0.0;
            if (rs.heightAboveBase() >= 2) {
                extra += rs.heightAboveBase() * 2.4;
            }
            if (rs.heightAboveBase() >= 3 && countSafeWalkExits(level, candidateFeet, null) <= 1) {
                extra += 9.5;
            }
            verified.add(new Spot(candidateFeet, rs.cheapScore() + extra));
        }

        verified.sort(Comparator.comparingDouble(Spot::score));
        List<BlockPos> out = new ArrayList<>(verified.size());
        for (int i = 0; i < verified.size(); i++) out.add(verified.get(i).pos());
        return out;
    }

    /**
     * Rejects rays that thread through the hollow interior of an intervening Bamboo Scaffolding block
     * (whose vanilla OUTLINE shape opens up when not holding Scaffolding) or graze a TripWire (String)
     * hitbox by less than 0.06 blocks so live crosshairs don't hit scaffolding legs or string instead.
     */
    private static boolean hasClearRayPastThinAndScaffoldObstacles(ClientLevel level, Vec3 from, Vec3 to,
                                                                   BlockPos clickedPos, boolean checkTripwireMargin) {
        Vec3 delta = to.subtract(from);
        double len = delta.length();
        if (len <= 0.05) return true;
        Vec3 toShort = to.subtract(delta.scale(0.03 / len));

        int minX = Mth.floor(Math.min(from.x, toShort.x) - 0.08);
        int maxX = Mth.floor(Math.max(from.x, toShort.x) + 0.08);
        int minY = Mth.floor(Math.min(from.y, toShort.y) - 0.08);
        int maxY = Mth.floor(Math.max(from.y, toShort.y) + 0.08);
        int minZ = Mth.floor(Math.min(from.z, toShort.z) - 0.08);
        int maxZ = Mth.floor(Math.max(from.z, toShort.z) + 0.08);

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (x == clickedPos.getX() && y == clickedPos.getY() && z == clickedPos.getZ()) continue;
                    cursor.set(x, y, z);
                    BlockState st = level.getBlockState(cursor);
                    if (st.isAir()) continue;
                    if (st.is(Blocks.SCAFFOLDING)) {
                        AABB scaffBox = new AABB(x, y, z, x + 1.0, y + 1.0, z + 1.0);
                        if (scaffBox.contains(from) || scaffBox.clip(from, toShort).isPresent()) {
                            return false;
                        }
                    } else if (checkTripwireMargin && st.is(Blocks.TRIPWIRE)) {
                        VoxelShape wireShape = st.getShape(level, cursor);
                        if (!wireShape.isEmpty()) {
                            AABB wireBox = wireShape.bounds().move(x, y, z).inflate(0.02);
                            if (wireBox.contains(from) || wireBox.clip(from, toShort).isPresent()) {
                                return false;
                            }
                        }
                    }
                }
            }
        }
        return true;
    }

    private static SupportHit findVisibleSelfFace(ClientLevel level, LocalPlayer player, Vec3 eye, BlockPos blockPos) {
        BlockState state = level.getBlockState(blockPos);
        VoxelShape shape = state.getShape(level, blockPos);
        AABB box = shape.isEmpty() ? new AABB(blockPos) : shape.bounds().move(blockPos);

        double maxSelfReach = Math.min(ReachCheck.getPlaceReach(MAX_CLICK_REACH), ReachCheck.getBreakReach(MAX_CLICK_REACH));
        Vec3 center = box.getCenter();
        if (eye.distanceToSqr(center) <= maxSelfReach * maxSelfReach) {
            Vec3 end = center.add(center.subtract(eye).normalize().scale(0.25));
            BlockHitResult clip = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(blockPos)
                    && ReachCheck.isPointWithinFaceReach(eye, clip.getLocation(), blockPos, state, level, clip.getDirection(), maxSelfReach)
                    && hasClearRayPastThinAndScaffoldObstacles(level, eye, clip.getLocation(), blockPos, false)) {
                return new SupportHit(blockPos, clip.getDirection(), clip.getLocation(), false, false);
            }
        }

        double cx = center.x, cy = center.y, cz = center.z;
        Vec3[] facePoints = {
                new Vec3(cx, box.maxY, cz),
                new Vec3(cx - 0.30, box.maxY, cz), new Vec3(cx + 0.30, box.maxY, cz),
                new Vec3(cx, box.maxY, cz - 0.30), new Vec3(cx, box.maxY, cz + 0.30),
                new Vec3(cx, box.minY, cz),
                new Vec3(box.minX, cy, cz), new Vec3(box.maxX, cy, cz),
                new Vec3(cx, cy, box.minZ), new Vec3(cx, cy, box.maxZ)
        };
        for (Vec3 pt : facePoints) {
            if (eye.distanceToSqr(pt) > maxSelfReach * maxSelfReach) continue;
            Vec3 end = pt.add(pt.subtract(eye).normalize().scale(0.18));
            BlockHitResult clip = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(blockPos)
                    && ReachCheck.isPointWithinFaceReach(eye, clip.getLocation(), blockPos, state, level, clip.getDirection(), maxSelfReach)
                    && hasClearRayPastThinAndScaffoldObstacles(level, eye, clip.getLocation(), blockPos, false)) {
                return new SupportHit(blockPos, clip.getDirection(), clip.getLocation(), false, false);
            }
        }
        return null;
    }

    private static SupportHit findVisibleFluidPourFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                       BlockPos targetPos, float jitterAmount, boolean applySneakDrop, boolean isLava) {
        return findVisibleFluidPourFace(level, player, eye, targetPos, jitterAmount, applySneakDrop, false, isLava);
    }

    private static SupportHit findVisibleFluidPourFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                       BlockPos targetPos, float jitterAmount, boolean applySneakDrop,
                                                       boolean checkScaffoldSneak, boolean isLava) {
        Direction[] order = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        SupportHit sneakFallback = null;

        for (Direction neighborDir : order) {
            BlockPos supportPos = targetPos.relative(neighborDir);
            BlockState supportState = level.getBlockState(supportPos);
            if (!RedstonePlacementRules.canSupportFluidPour(supportState, isLava)) continue;

            Direction clickedFace = neighborDir.getOpposite();
            boolean sneak = RedstonePlacementRules.needsSneakToPourFluid(supportState, isLava);
            Vec3 testEye = (sneak && applySneakDrop) ? eye.subtract(0, CROUCH_EYE_DROP, 0) : eye;

            VoxelShape supShape = supportState.getShape(level, supportPos);
            AABB localBox = supShape.isEmpty() ? FULL_CUBE : supShape.bounds();

            Vec3 faceCenter = computeShapeFacePoint(supportPos, localBox, clickedFace, false, false, 0f, 0.5);
            if (faceCenter == null) continue;
            Vec3 toEye = testEye.subtract(faceCenter);
            if (toEye.x * clickedFace.getStepX() + toEye.y * clickedFace.getStepY() + toEye.z * clickedFace.getStepZ() <= 0.04) {
                continue;
            }

            boolean isVertFace = clickedFace == Direction.UP || clickedFace == Direction.DOWN;
            int attempts = isVertFace ? VERT_FACE_PTS.length : FLUID_HORIZ_HEIGHTS.length;

            double maxPlaceReach = ReachCheck.getPlaceReach(MAX_CLICK_REACH);
            for (int attempt = 0; attempt < attempts; attempt++) {
                float j = (attempt == 0) ? jitterAmount : 0.0f;
                Vec3 aimPoint = isVertFace
                        ? computeVerticalFacePoint(supportPos, localBox, clickedFace, VERT_FACE_PTS[attempt][0], VERT_FACE_PTS[attempt][1], j)
                        : computeShapeFacePoint(supportPos, localBox, clickedFace, false, false, j, FLUID_HORIZ_HEIGHTS[attempt]);
                if (aimPoint == null || testEye.distanceToSqr(aimPoint) > maxPlaceReach * maxPlaceReach) continue;

                Vec3 rayEnd = aimPoint.add(aimPoint.subtract(testEye).normalize().scale(0.36));
                BlockHitResult clip = level.clip(new ClipContext(testEye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() == HitResult.Type.BLOCK
                        && clip.getBlockPos().equals(supportPos)
                        && clip.getDirection() == clickedFace
                        && ReachCheck.isPointWithinFaceReach(testEye, clip.getLocation(), supportPos, supportState, level, clickedFace, maxPlaceReach)
                        && hasClearRayPastThinAndScaffoldObstacles(level, testEye, clip.getLocation(), supportPos, true)) {
                    if (sneak && checkScaffoldSneak) {
                        // Never hover-sneak on Bamboo Scaffolding (avoids GrimAC GroundSpoof)
                        continue;
                    }
                    SupportHit found = new SupportHit(supportPos, clickedFace, clip.getLocation(), false, sneak);
                    if (!sneak) return found;
                    if (sneakFallback == null) sneakFallback = found;
                    break;
                }
            }
        }
        return sneakFallback;
    }

    private static boolean hasAnyFluidPourNeighbor(ClientLevel level, BlockPos targetPos, boolean isLava) {
        for (Direction d : Direction.values()) {
            if (RedstonePlacementRules.canSupportFluidPour(level.getBlockState(targetPos.relative(d)), isLava)) return true;
        }
        return false;
    }

    private static SupportHit findDoubleSlabFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                 BlockPos slabPos, BlockState actualSlab, float jitterAmount) {
        Direction innerFace = (actualSlab.getValue(SlabBlock.TYPE) == SlabType.BOTTOM) ? Direction.UP : Direction.DOWN;
        VoxelShape shape = actualSlab.getShape(level, slabPos);
        AABB box = shape.isEmpty() ? FULL_CUBE.move(slabPos) : shape.bounds().move(slabPos);
        double innerY = (innerFace == Direction.UP) ? box.maxY : box.minY;
        double spread = 0.14 * Math.clamp(jitterAmount, 0f, 1f);

        for (int i = 0; i < SLAB_OFFSETS.length; i++) {
            double jx = (i == 0) ? (RNG.nextDouble() * 2.0 - 1.0) * spread : 0.0;
            double jz = (i == 0) ? (RNG.nextDouble() * 2.0 - 1.0) * spread : 0.0;
            double fracX = Mth.clamp(SLAB_OFFSETS[i][0] + jx, 0.14, 0.86);
            double fracZ = Mth.clamp(SLAB_OFFSETS[i][1] + jz, 0.14, 0.86);
            Vec3 aimPoint = new Vec3(
                    Mth.lerp(fracX, box.minX, box.maxX),
                    innerY,
                    Mth.lerp(fracZ, box.minZ, box.maxZ)
            );
            double maxPlaceReach = ReachCheck.getPlaceReach(MAX_CLICK_REACH);
            if (eye.distanceToSqr(aimPoint) > maxPlaceReach * maxPlaceReach) continue;
            Vec3 rayEnd = aimPoint.add(aimPoint.subtract(eye).normalize().scale(0.25));
            BlockHitResult clip = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() == HitResult.Type.BLOCK && clip.getBlockPos().equals(slabPos) && clip.getDirection() == innerFace
                    && ReachCheck.isPointWithinFaceReach(eye, clip.getLocation(), slabPos, actualSlab, level, innerFace, maxPlaceReach)
                    && hasClearRayPastThinAndScaffoldObstacles(level, eye, clip.getLocation(), slabPos, false)) {
                return new SupportHit(slabPos, innerFace, clip.getLocation(), false, false);
            }
        }
        // Fallback: merge into double slab by clicking the opposite half of an adjacent block's horizontal face
        SlabType neededHalf = (actualSlab.getValue(SlabBlock.TYPE) == SlabType.BOTTOM) ? SlabType.TOP : SlabType.BOTTOM;
        BlockState halfWantedState = actualSlab.setValue(SlabBlock.TYPE, neededHalf);
        return findVisibleSupportFace(level, player, eye, slabPos, halfWantedState, jitterAmount, false, true, false);
    }

    private static SupportHit findVisibleSupportFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos targetPos, BlockState expected,
                                                     float jitterAmount, boolean allowJumpCheck, boolean applySneakDrop) {
        return findVisibleSupportFace(level, player, eye, targetPos, expected, jitterAmount, allowJumpCheck, applySneakDrop, false);
    }

    private static SupportHit findVisibleSupportFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos targetPos, BlockState expected,
                                                     float jitterAmount, boolean allowJumpCheck, boolean applySneakDrop,
                                                     boolean checkScaffoldSneak) {
        return findVisibleSupportFace(level, player, eye, targetPos, expected,
                jitterAmount, allowJumpCheck, applySneakDrop, checkScaffoldSneak, null, null);
    }

    private static SupportHit findVisibleSupportFace(ClientLevel level, LocalPlayer player, Vec3 eye,
                                                     BlockPos targetPos, BlockState expected,
                                                     float jitterAmount, boolean allowJumpCheck, boolean applySneakDrop,
                                                     boolean checkScaffoldSneak,
                                                     BlockPos excludeSupportPos, Direction excludeFace) {
        // Keep inset ChestBlock faces away from fragile outer edges on live jittered clicks
        if (expected.getBlock() instanceof ChestBlock && jitterAmount > 0.35f) {
            jitterAmount = 0.35f;
        }
        boolean wantsTopHalf = RedstonePlacementRules.wantsTopHalf(expected);
        boolean wantsBottomHalf = RedstonePlacementRules.wantsBottomHalf(expected);
        boolean prefersCeiling = wantsTopHalf || RedstonePlacementRules.requiresUpwardLook6Way(expected);

        Direction[] baseOrder = prefersCeiling ? ORDER_TOP_HALF : ORDER_BOTTOM_HALF;

        Direction[] order = baseOrder;
        if (expected.getBlock() instanceof ChestBlock
                && expected.hasProperty(BlockStateProperties.CHEST_TYPE)
                && expected.getValue(BlockStateProperties.CHEST_TYPE) != ChestType.SINGLE) {
            Direction partnerDir = ChestBlock.getConnectedDirection(expected);
            Direction[] reordered = new Direction[6];
            reordered[0] = partnerDir;
            int idx = 1;
            for (Direction d : baseOrder) {
                if (d != partnerDir) reordered[idx++] = d;
            }
            order = reordered;
        }

        boolean allowAngleCrouch = applySneakDrop && !checkScaffoldSneak
                && RedstonePlacementRules.uses6WayLook(expected)
                && !(expected.getBlock() instanceof ChestBlock);
        for (int mode = 0; mode < 3; mode++) {
            if (mode == 1 && !allowAngleCrouch) continue;
            if (mode == 2 && !allowJumpCheck) continue;
            boolean angleCrouch = (mode == 1);
            boolean jumping = (mode == 2);
            Vec3 baseEye = jumping ? eye.add(0, JUMP_EYE_BOOST, 0) : eye;
            SupportHit sneakFallback = null;
            SupportHit thinFallback = null;

            for (Direction neighborDir : order) {
                BlockPos supportPos = targetPos.relative(neighborDir);
                BlockState supportState = level.getBlockState(supportPos);
                if (supportState.canBeReplaced()) continue;

                Direction clickedFace = neighborDir.getOpposite();
                if (excludeSupportPos != null && excludeSupportPos.equals(supportPos)
                        && (excludeFace == null || excludeFace == clickedFace)) {
                    continue;
                }
                if (jumping && clickedFace != Direction.UP) continue;
                if (!RedstonePlacementRules.isMissingMultifaceFace(level.getBlockState(targetPos), expected, clickedFace)) {
                    continue;
                }

                boolean baseSneak = RedstonePlacementRules.needsSneakToPlace(
                        level, targetPos, supportPos, supportState, clickedFace, expected);
                if (angleCrouch && baseSneak) continue;
                boolean sneak = angleCrouch || baseSneak;
                boolean forcedChestCrouch = !sneak && expected.getBlock() instanceof ChestBlock
                        && player != null && player.isCrouching() && !player.isShiftKeyDown();
                if (!RedstonePlacementRules.isValidChestPlacement(
                        level, targetPos, expected, supportPos, clickedFace, sneak || forcedChestCrouch)) {
                    continue;
                }
                boolean partnerChestMerge = RedstonePlacementRules.isPartnerChestSideMerge(
                        level, targetPos, expected, supportPos, clickedFace, sneak);

                Vec3 testEye = (sneak && applySneakDrop)
                        ? baseEye.subtract(0, CROUCH_EYE_DROP, 0) : baseEye;

                VoxelShape supShape = supportState.getShape(level, supportPos);
                AABB localBox = supShape.isEmpty() ? FULL_CUBE : supShape.bounds();
                boolean isThinFace = isThinFaceBox(localBox, clickedFace);

                Vec3 faceCenter = computeShapeFacePoint(supportPos, localBox, clickedFace, wantsTopHalf, wantsBottomHalf, 0f, 0.5);
                if (faceCenter == null) continue;
                Vec3 toEye = testEye.subtract(faceCenter);
                double faceMinClearance = jumping ? 0.14 : 0.04;
                if (toEye.x * clickedFace.getStepX() + toEye.y * clickedFace.getStepY() + toEye.z * clickedFace.getStepZ() <= faceMinClearance) {
                    continue;
                }

                boolean isHorizScaffold = supportState.is(Blocks.SCAFFOLDING) && clickedFace.getAxis().isHorizontal();
                boolean isVertFace = clickedFace == Direction.UP || clickedFace == Direction.DOWN;
                int attempts = isThinFace ? THIN_FACE_PTS.length : (isHorizScaffold ? 3 : (isVertFace ? VERT_FACE_PTS.length : HORIZ_FACE_PTS.length));

                for (int attempt = 0; attempt < attempts; attempt++) {
                    float j = (attempt == 0 && !isThinFace) ? jitterAmount : 0.0f;
                    Vec3 aimPoint;
                    if (isThinFace) {
                        aimPoint = isVertFace
                                ? computeVerticalFacePoint(supportPos, localBox, clickedFace, THIN_FACE_PTS[attempt][0], THIN_FACE_PTS[attempt][1], 0f)
                                : computeShapeFacePoint(supportPos, localBox, clickedFace, wantsTopHalf, wantsBottomHalf, 0f,
                                        THIN_FACE_PTS[attempt][0], THIN_FACE_PTS[attempt][1]);
                    } else if (isHorizScaffold) {
                        aimPoint = computeScaffoldingSidePoint(supportPos, clickedFace, wantsTopHalf, wantsBottomHalf, attempt);
                    } else if (isVertFace) {
                        aimPoint = computeVerticalFacePoint(supportPos, localBox, clickedFace, VERT_FACE_PTS[attempt][0], VERT_FACE_PTS[attempt][1], j);
                    } else {
                        aimPoint = computeShapeFacePoint(supportPos, localBox, clickedFace, wantsTopHalf, wantsBottomHalf, j,
                                HORIZ_FACE_PTS[attempt][0], HORIZ_FACE_PTS[attempt][1]);
                    }
                    double maxPlaceReach = ReachCheck.getPlaceReach(MAX_CLICK_REACH);
                    if (aimPoint == null || testEye.distanceToSqr(aimPoint) > maxPlaceReach * maxPlaceReach) continue;

                    if (!partnerChestMerge && !RedstonePlacementRules.matchesPlacementRule(
                            level, targetPos, supportState, expected, clickedFace, testEye, aimPoint)) {
                        continue;
                    }

                    Vec3 rayEnd = aimPoint.add(aimPoint.subtract(testEye).normalize().scale(0.36));
                    BlockHitResult clip = level.clip(new ClipContext(testEye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                    if (clip.getType() == HitResult.Type.BLOCK
                            && clip.getBlockPos().equals(supportPos)
                            && clip.getDirection() == clickedFace
                            && ReachCheck.isPointWithinFaceReach(testEye, clip.getLocation(), supportPos, supportState, level, clickedFace, maxPlaceReach)) {
                        if (clickedFace.getAxis().isHorizontal()) {
                            double hitFracY = clip.getLocation().y - supportPos.getY();
                            if (wantsTopHalf && hitFracY <= 0.505) continue;
                            if (wantsBottomHalf && hitFracY >= 0.495) continue;
                        }
                        if (!hasClearRayPastThinAndScaffoldObstacles(level, testEye, clip.getLocation(), supportPos, true)) {
                            continue;
                        }
                        if (sneak && checkScaffoldSneak) {
                            // Never hover-sneak on Bamboo Scaffolding (avoids GrimAC GroundSpoof)
                            continue;
                        }
                        // On tiny faces (Redstone Torch, End Rod, Chain, Pane), aim straight through dead-center/sampled face!
                        Vec3 finalHitVec = isThinFace ? aimPoint : clip.getLocation();
                        SupportHit found = new SupportHit(supportPos, clickedFace, finalHitVec, jumping, sneak);
                        if (isThinFace) {
                            if (thinFallback == null) thinFallback = found;
                            break;
                        }
                        if (!sneak || partnerChestMerge) return found;
                        if (sneakFallback == null) sneakFallback = found;
                        break;
                    }
                }
            }
            if (sneakFallback != null) return sneakFallback;
            if (thinFallback != null) return thinFallback;
        }
        return null;
    }

    private static boolean isThinFaceBox(AABB box, Direction face) {
        double wx = box.maxX - box.minX;
        double wy = box.maxY - box.minY;
        double wz = box.maxZ - box.minZ;
        return switch (face.getAxis()) {
            case Y -> wx <= 0.26 || wz <= 0.26;
            case X -> wy <= 0.26 || wz <= 0.26;
            case Z -> wx <= 0.26 || wy <= 0.26;
        };
    }

    private static double safeFaceCoord(double min, double max, double frac, double jitterAmt) {
        return safeFaceCoord(min, max, frac, jitterAmt, 0.0);
    }

    private static double safeFaceCoord(double min, double max, double frac, double jitterAmt, double approachDelta) {
        double span = max - min;
        if (span <= 0.0) return min;
        // Deterministic zero-jitter path for vantage planning, tower validators, and fallback retries
        if (jitterAmt <= 0.001) {
            double safeMargin = (span <= 0.26) ? Math.min(0.015, span * 0.20) : Math.min(0.06, span * 0.18);
            return Mth.clamp(Mth.lerp(frac, min, max), min + safeMargin, max - safeMargin);
        }
        if (span <= 0.26) {
            double thinOffset = HumanRhythmEngine.softBound(RNG.nextGaussian() * span * 0.08, -span * 0.28, span * 0.28);
            double thinMargin = Math.min(0.01, span * 0.15);
            return Mth.clamp((min + max) * 0.5 + thinOffset, min + thinMargin, max - thinMargin);
        }
        double margin = Math.min(0.045, span * 0.16);
        double j = Math.clamp(jitterAmt, 0.12f, 1.0f);
        double halfSpan = Math.min((0.30 * j + 0.06) * HumanRhythmEngine.getJitterScale(), span * 0.38);
        double offset = HumanRhythmEngine.approachBiasedOffset(approachDelta, halfSpan);
        return Mth.clamp(Mth.lerp(frac, min, max) + offset, min + margin, max - margin);
    }

    private static Vec3 computeShapeFacePoint(BlockPos supportPos, AABB box, Direction face,
                                              boolean topHalf, boolean bottomHalf, float jitterAmt, double horizYFrac) {
        return computeShapeFacePoint(supportPos, box, face, topHalf, bottomHalf, jitterAmt, 0.5, horizYFrac);
    }

    private static Vec3 computeShapeFacePoint(BlockPos supportPos, AABB box, Direction face,
                                              boolean topHalf, boolean bottomHalf, float jitterAmt,
                                              double horizUFrac, double horizYFrac) {
        double approachX = 0.0, approachZ = 0.0;
        if (jitterAmt > 0.0f && !topHalf && !bottomHalf && lastPlacedPos != null
                && lastPlacedPos.distManhattan(supportPos) <= 3) {
            approachX = lastPlacedPos.getX() - supportPos.getX();
            approachZ = lastPlacedPos.getZ() - supportPos.getZ();
        }
        double ox = switch (face) {
            case EAST -> box.maxX;
            case WEST -> box.minX;
            default -> safeFaceCoord(box.minX, box.maxX, Mth.clamp(horizUFrac, 0.12, 0.88), jitterAmt, approachX);
        };
        double oz = switch (face) {
            case SOUTH -> box.maxZ;
            case NORTH -> box.minZ;
            default -> safeFaceCoord(box.minZ, box.maxZ, Mth.clamp(horizUFrac, 0.12, 0.88), jitterAmt, approachZ);
        };
        double oy;
        if (face == Direction.UP) {
            oy = box.maxY;
        } else if (face == Direction.DOWN) {
            oy = box.minY;
        } else if (topHalf) {
            if (box.maxY <= 0.52) return null;
            double lo = Math.max(0.55, box.minY + 0.04);
            double hi = Math.max(lo, box.maxY - 0.04);
            double spread = Math.min(0.056 * Math.clamp(jitterAmt, 0f, 1f), (hi - lo) * 0.25);
            double jy = (RNG.nextDouble() * 2.0 - 1.0) * spread;
            oy = Mth.clamp(Mth.lerp(Mth.clamp(horizYFrac, 0.15, 0.90), lo, hi) + jy, lo, hi);
        } else if (bottomHalf) {
            if (box.minY >= 0.48) return null;
            double lo = box.minY + 0.04;
            double hi = Math.max(lo, Math.min(0.45, box.maxY - 0.04));
            double spread = Math.min(0.056 * Math.clamp(jitterAmt, 0f, 1f), (hi - lo) * 0.25);
            double jy = (RNG.nextDouble() * 2.0 - 1.0) * spread;
            oy = Mth.clamp(Mth.lerp(Mth.clamp(horizYFrac, 0.15, 0.90), lo, hi) + jy, lo, hi);
        } else {
            double approachY = (lastPlacedPos != null && lastPlacedPos.distManhattan(supportPos) <= 3)
                    ? (lastPlacedPos.getY() - supportPos.getY()) : 0.0;
            oy = safeFaceCoord(box.minY, box.maxY, horizYFrac, jitterAmt, approachY);
        }

        return new Vec3(supportPos.getX() + ox, supportPos.getY() + oy, supportPos.getZ() + oz);
    }

    private static Vec3 computeVerticalFacePoint(BlockPos supportPos, AABB box, Direction face,
                                                 double fracX, double fracZ, float jitterAmt) {
        double ax = 0.0, az = 0.0;
        if (jitterAmt > 0.0f && lastPlacedPos != null && lastPlacedPos.distManhattan(supportPos) <= 3) {
            ax = lastPlacedPos.getX() - supportPos.getX();
            az = lastPlacedPos.getZ() - supportPos.getZ();
        }
        double ox = safeFaceCoord(box.minX, box.maxX, Mth.clamp(fracX, 0.12, 0.88), jitterAmt, ax);
        double oz = safeFaceCoord(box.minZ, box.maxZ, Mth.clamp(fracZ, 0.12, 0.88), jitterAmt, az);
        double oy = (face == Direction.UP) ? box.maxY : box.minY;
        return new Vec3(supportPos.getX() + ox, supportPos.getY() + oy, supportPos.getZ() + oz);
    }

    private static Vec3 computeScaffoldingSidePoint(BlockPos supportPos, Direction face,
                                                    boolean topHalf, boolean bottomHalf, int attempt) {
        double edgePos;
        double oy;
        double jitterEdge = (RNG.nextDouble() * 2.0 - 1.0) * 0.035;
        double jitterY = (RNG.nextDouble() * 2.0 - 1.0) * 0.04;
        if (bottomHalf) {
            if (attempt == 2) return null;
            edgePos = Mth.clamp(((attempt == 0) ? 0.075 : 0.925) + jitterEdge * 0.5, 0.04, 0.96);
            oy = Mth.clamp(0.26 + jitterY, 0.14, 0.40);
        } else if (topHalf) {
            edgePos = switch (attempt) {
                case 0 -> Mth.clamp(0.50 + jitterEdge * 3.0, 0.28, 0.72);
                case 1 -> Mth.clamp(0.075 + jitterEdge * 0.5, 0.04, 0.11);
                default -> Mth.clamp(0.925 + jitterEdge * 0.5, 0.89, 0.96);
            };
            oy = (attempt == 0) ? Mth.clamp(0.93 + jitterY * 0.5, 0.89, 0.965) : Mth.clamp(0.72 + jitterY, 0.60, 0.84);
        } else {
            edgePos = switch (attempt) {
                case 0 -> Mth.clamp(0.50 + jitterEdge * 3.0, 0.28, 0.72);
                case 1 -> Mth.clamp(0.075 + jitterEdge * 0.5, 0.04, 0.11);
                default -> Mth.clamp(0.925 + jitterEdge * 0.5, 0.89, 0.96);
            };
            oy = (attempt == 0) ? Mth.clamp(0.93 + jitterY * 0.5, 0.89, 0.965) : Mth.clamp(0.45 + jitterY * 1.5, 0.28, 0.65);
        }

        double ox = (face == Direction.EAST) ? 1.0 : (face == Direction.WEST ? 0.0 : edgePos);
        double oz = (face == Direction.SOUTH) ? 1.0 : (face == Direction.NORTH ? 0.0 : edgePos);
        return new Vec3(supportPos.getX() + ox, supportPos.getY() + oy, supportPos.getZ() + oz);
    }

    private static boolean hasAnySolidNeighbor(ClientLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (!level.getBlockState(pos.relative(d)).canBeReplaced()) return true;
        }
        return false;
    }

    private static boolean isTemporarilySkipped(BlockPos pos) {
        Long until = skippedUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static boolean isPendingConfirm(BlockPos pos) {
        Long until = pendingConfirmUntilTick.get(pos);
        if (until == null) return false;
        if (localTick >= until) {
            pendingConfirmUntilTick.remove(pos);
            return false;
        }
        return true;
    }

    private static int computePingConfirmTicks(Minecraft mc, LocalPlayer player) {
        int pingMs = 60;
        if (mc != null && mc.getConnection() != null && player != null) {
            var info = mc.getConnection().getPlayerInfo(player.getUUID());
            if (info != null && info.getLatency() > 0) {
                pingMs = info.getLatency();
            }
        }
        return Math.clamp(pingMs / 35 + 4, 5, 24);
    }

    private static Item findSilkTouchItemInBag(Inventory inv) {
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && hasSilkTouch(st)) return st.getItem();
        }
        return null;
    }

    private static boolean isBadVantage(BlockPos pos) {
        Long until = badVantageUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static void markBadVantageForTarget(BlockPos vantage, BlockPos target, long durationTicks) {
        if (vantage == null) return;
        BlockPos v = vantage.immutable();
        if (target != null) {
            badVantageForTargetUntilTick.put(new VantageTargetKey(v, target.immutable()), localTick + durationTicks);
            int fails = badVantageFailCount.merge(v, 1, Integer::sum);
            if (fails >= 3) {
                badVantageUntilTick.put(v, localTick + Math.min(durationTicks, 180));
                badVantageFailCount.remove(v);
            }
        } else {
            badVantageUntilTick.put(v, localTick + durationTicks);
        }
    }

    private static boolean isBadVantageForTarget(BlockPos vantage, BlockPos target) {
        if (isBadVantage(vantage)) return true;
        if (target == null) return false;
        Long until = badVantageForTargetUntilTick.get(new VantageTargetKey(vantage, target));
        return until != null && localTick < until;
    }

    /**
     * Computes the true collision shape vanilla BlockItem.place() tests against entities — including
     * double-slab full cubes, stack-add layers, and the CLOSED initial state of Doors, FenceGates,
     * and TrapDoors even when the schematic saved them with OPEN=true!
     */
    private static VoxelShape getVanillaInitialCollisionShape(ClientLevel level, BlockPos worldPos,
                                                              BlockState actual, BlockState expected) {
        if (RedstonePlacementRules.needsSecondSlab(actual, expected)) {
            return Shapes.block();
        }
        BlockState placedState = expected;
        if (expected.hasProperty(BlockStateProperties.OPEN)
                && expected.getValue(BlockStateProperties.OPEN)
                && (expected.getBlock() instanceof FenceGateBlock
                || expected.getBlock() instanceof TrapDoorBlock
                || expected.getBlock() instanceof DoorBlock)) {
            placedState = expected.setValue(BlockStateProperties.OPEN, false);
        }
        VoxelShape shape = placedState.getCollisionShape(level, worldPos);
        if (shape.isEmpty() && placedState != expected) {
            shape = expected.getCollisionShape(level, worldPos);
        }
        return shape;
    }

    /**
     * Universal self-intersection guard: true if placing {@code expected} at {@code worldPos} would
     * collide with the player's bounding box (inflated by a 0.02 safety margin against edge graze,
     * crouch drift, 2-block-tall Doors, Bed head cells, second-slab merges, and closed-on-place gates).
     */
    private static boolean wouldPlacementIntersectPlayer(ClientLevel level, LocalPlayer player,
                                                         BlockPos worldPos, BlockState actual, BlockState expected) {
        return wouldBoxIntersectPlacement(level, worldPos, actual, expected, player.getBoundingBox().inflate(0.02));
    }

    private static boolean wouldStandSpotIntersectPlacement(ClientLevel level, BlockPos standFeet, double surfY,
                                                            BlockPos worldPos, BlockState actual, BlockState expected) {
        double cx = standFeet.getX() + 0.5;
        double cz = standFeet.getZ() + 0.5;
        AABB standBox = new AABB(cx - 0.32, surfY + 0.01, cz - 0.32, cx + 0.32, surfY + 1.82, cz + 0.32);
        return wouldBoxIntersectPlacement(level, worldPos, actual, expected, standBox);
    }

    private static boolean wouldBoxIntersectPlacement(ClientLevel level, BlockPos worldPos,
                                                      BlockState actual, BlockState expected, AABB box) {
        VoxelShape shape = getVanillaInitialCollisionShape(level, worldPos, actual, expected);
        if (!shape.isEmpty()) {
            List<AABB> aabbs = shape.toAabbs();
            for (int i = 0, n = aabbs.size(); i < n; i++) {
                if (box.intersects(aabbs.get(i).move(worldPos))) return true;
            }
        }
        // 2-block-tall Doors also place an upper half at worldPos.above()
        if (expected.getBlock() instanceof DoorBlock
                && expected.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && expected.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER) {
            BlockPos upperPos = worldPos.above();
            BlockState upperState = expected.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
            if (upperState.hasProperty(BlockStateProperties.OPEN)) {
                upperState = upperState.setValue(BlockStateProperties.OPEN, false);
            }
            VoxelShape upperShape = upperState.getCollisionShape(level, upperPos);
            if (!upperShape.isEmpty()) {
                List<AABB> aabbs = upperShape.toAabbs();
                for (int i = 0, n = aabbs.size(); i < n; i++) {
                    if (box.intersects(aabbs.get(i).move(upperPos))) return true;
                }
            }
        }
        // Beds also place a solid head block in the facing direction
        if (expected.hasProperty(BlockStateProperties.BED_PART)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            AABB headBox = new AABB(worldPos.relative(expected.getValue(BlockStateProperties.HORIZONTAL_FACING)));
            if (box.intersects(headBox)) return true;
        }
        return false;
    }

    /**
     * Post-click outcome verifier: verifies whether queued right-clicks actually mutated the world.
     * Prevents ghost-click / crouch-loop stalls where vanilla rejects a placement (e.g. player hitbox
     * graze, entity in cell, server lag/protection) while the bot keeps clicking the same block forever.
     */
    private static boolean tickVerifyPendingPlacements(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (pendingPlacementChecks.isEmpty()) return false;
        boolean triggeredEvac = false;
        for (int i = pendingPlacementChecks.size() - 1; i >= 0; i--) {
            PendingPlacementCheck chk = pendingPlacementChecks.get(i);
            if (!level.isLoaded(chk.pos())) {
                pendingPlacementChecks.remove(i);
                continue;
            }
            BlockState nowState = level.getBlockState(chk.pos());
            BlockState expected = BlueprintManager.getExpectedState(chk.pos());
            boolean changed = !nowState.equals(chk.stateBefore())
                    || (expected != null && BlueprintManager.isBlockSatisfied(level, chk.pos(), nowState, expected));
            if (changed) {
                pendingPlacementChecks.remove(i);
                noEffectPlaceCount.remove(chk.pos());
                lastProgressTick = localTick;
                consecutiveWalkFailures = 0;
                ScaffoldController.notifyWorkDoneOnTower();
                ScaffoldController.notifyBlueprintProgress();
                SurvivalSupplyManager.notifyBuildProgress();
                continue;
            }
            if (localTick < chk.checkAtTick()) continue;

            // Click produced ZERO world change after server confirmation window!
            pendingPlacementChecks.remove(i);
            int fails = noEffectPlaceCount.merge(chk.pos(), 1, Integer::sum);
            BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
            SleekClient.debugLog("[Sleek] No-effect placement #{} at {} from {}",
                    fails, chk.pos().toShortString(), feet.toShortString());

            double distToTarget = Math.sqrt(player.position().distanceToSqr(
                    chk.pos().getX() + 0.5, chk.pos().getY() + 0.5, chk.pos().getZ() + 0.5));
            if (fails == 1 && distToTarget <= 1.65 && !ScaffoldController.isOnTower() && !HumanNavigator.isMoving()) {
                // Attempt 1 when standing very close: actively back off to a clean adjacent reach tile!
                if (activeAction != null && activeAction.targetPos().equals(chk.pos())) {
                    clearActiveAim(mc);
                }
                if (tryEvacuateSelfFromTarget(mc, player, level, chk.pos())) {
                    triggeredEvac = true;
                }
            } else if (fails == 2) {
                // Attempt 2: ban this vantage for this target and briefly cool off so we try a different angle
                markBadVantageForTarget(feet, chk.pos(), 220);
                skippedUntilTick.put(chk.pos(), localTick + 45);
                if (activeAction != null && activeAction.targetPos().equals(chk.pos())) {
                    clearActiveAim(mc);
                }
            } else if (fails >= 3) {
                // Attempt 3+: exponential backoff so one stubborn/protected block never freezes the entire build!
                long backoff = Math.min(800L, 120L * (fails - 1));
                markBadVantageForTarget(feet, chk.pos(), 300);
                skippedUntilTick.put(chk.pos(), localTick + backoff);
                if (activeAction != null && activeAction.targetPos().equals(chk.pos())) {
                    clearActiveAim(mc);
                }
            }
        }
        return triggeredEvac;
    }

    /**
     * Actively steps the player off/away from {@code blockedTarget} to the best nearby safe tile
     * that does NOT intersect {@code blockedTarget} and ideally keeps it within placement reach.
     */
    private static boolean tryEvacuateSelfFromTarget(Minecraft mc, LocalPlayer player, ClientLevel level, BlockPos blockedTarget) {
        if (blockedTarget == null || player == null || level == null) return false;
        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        BlockState actual = level.getBlockState(blockedTarget);
        BlockState expected = BlueprintManager.getExpectedState(blockedTarget);
        double placeReach = ReachCheck.getPlaceReach(BUILD_REACH);

        BlockPos bestSpot = null;
        double bestScore = Double.MAX_VALUE;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    BlockPos cand = feetNow.offset(dx, dy, dz);
                    if (cand.equals(blockedTarget) || cand.above().equals(blockedTarget)) continue;
                    if (isUnwalkableSpot(cand)) continue;
                    boolean dry = HumanNavigator.isWalkableSpot(level, cand);
                    boolean wet = !dry && HumanNavigator.isShallowSurfaceWaterSpot(level, cand);
                    if (!dry && !wet) continue;
                    if (HumanNavigator.isAdjacentToLava(level, cand)) continue;

                    double surfY = dry ? HumanNavigator.getSurfaceY(level, cand) : cand.getY();
                    if (expected != null && wouldStandSpotIntersectPlacement(level, cand, surfY, blockedTarget, actual, expected)) {
                        continue;
                    }
                    double eyeDist = Math.sqrt(
                            Math.pow((blockedTarget.getX() + 0.5) - (cand.getX() + 0.5), 2)
                            + Math.pow((blockedTarget.getY() + 0.5) - (surfY + EYE_HEIGHT), 2)
                            + Math.pow((blockedTarget.getZ() + 0.5) - (cand.getZ() + 0.5), 2));
                    double stepDist = Math.sqrt(feetNow.distSqr(cand));
                    int exits = countSafeWalkExits(level, cand, null);
                    // Prefer 1-2 block steps that stay right inside placement reach and have good walk exits
                    double reachPenalty = (eyeDist > placeReach - 0.15) ? 18.0 : 0.0;
                    double closePenalty = (eyeDist < 1.15) ? 6.0 : 0.0;
                    double score = stepDist * 1.4 + reachPenalty + closePenalty - Math.min(4, exits) * 1.2 + (wet ? 8.0 : 0.0);
                    if (score < bestScore) {
                        bestScore = score;
                        bestSpot = cand.immutable();
                    }
                }
            }
        }
        if (bestSpot == null) return false;
        if (HumanNavigator.navigateToPrecise(level, player, bestSpot)) {
            walkingForTarget = blockedTarget.immutable();
            walkingToSpot = bestSpot;
            precisionCenteredCurrentArrival = true;
            statusText = "STEPPING BACK";
            SleekClient.debugLog("[Sleek] Self-evacuating from {} -> {}", blockedTarget.toShortString(), bestSpot.toShortString());
            return true;
        }
        return false;
    }

    /**
     * Tier-1 micro-reposition: steps 1-2 blocks off a tight ledge/edge/corner onto the most open adjacent tile.
     */
    private static boolean tryMicroRepositionOutOfStall(Minecraft mc, LocalPlayer player, ClientLevel level, BlockPos avoidPos) {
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

    /**
     * Tier-2/3 clearing finder: locates the nearest walkable tile with maximum open surrounding
     * neighborhood (up to 3x3 free) inside the player's reachable flood to break local geometry deadlocks.
     */
    private static BlockPos findOpenClearingSpot(ClientLevel level, BlockPos origin, int radius, BlockPos avoidPos) {
        Set<BlockPos> reachable = getOrComputeReachable(level, origin);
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

    private static boolean intersectsExpectedCollision(ClientLevel level, BlockPos worldPos, BlockState expected, AABB box) {
        VoxelShape shape = expected.getCollisionShape(level, worldPos);
        if (shape.isEmpty()) return false;
        List<AABB> aabbs = shape.toAabbs();
        for (int i = 0, n = aabbs.size(); i < n; i++) {
            if (box.intersects(aabbs.get(i).move(worldPos))) return true;
        }
        return false;
    }

    private static boolean hasBlockingEntityInCollision(ClientLevel level, LocalPlayer player, BlockPos worldPos, BlockState expected) {
        VoxelShape shape = getVanillaInitialCollisionShape(level, worldPos, level.getBlockState(worldPos), expected);
        if (shape.isEmpty()) return false;
        List<AABB> aabbs = shape.toAabbs();
        for (int i = 0, n = aabbs.size(); i < n; i++) {
            AABB moved = aabbs.get(i).move(worldPos);
            if (!level.getEntities(player, moved, e -> !e.isSpectator() && e.isPickable()).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Before abandoning an active placement and walking away, tries up to 2 deterministic zero-jitter
     * re-aims from the player's live exact eye position — first preferring an alternate visible support
     * face (e.g., partner chest side instead of floor), then falling back to a clean face-center aim.
     */
    private static boolean tryInPlaceReAimAction(Minecraft mc, LocalPlayer player, ClientLevel level,
                                                 ActionCandidate failed, boolean excludeFailedFaceFirst) {
        if (failed == null || activeActionRetryCount >= 2 || activeActionIsMistake || activeActionIsOrientMistake) {
            return false;
        }
        BlockPos targetPos = failed.targetPos();
        BlockState expected = failed.desiredState();
        BlockState actual = level.getBlockState(targetPos);
        Vec3 eye = player.getEyePosition();
        boolean onScaffold = isStandingOnScaffolding(level, player);
        boolean applySneakDrop = !player.isCrouching() && !onScaffold;
        boolean checkScaffoldSneak = onScaffold && !player.isCrouching();
        boolean hasHeadroom = HumanNavigator.isTraversableBlock(level, HumanNavigator.getPlayerFeetPos(player).above(2));
        boolean allowJump = player.onGround() && !onScaffold && !player.isInWater() && hasHeadroom;

        SupportHit retryHit = null;
        if (failed.kind() == ActionKind.PLACE) {
            boolean secondSlab = RedstonePlacementRules.needsSecondSlab(actual, expected);
            boolean stackAdd = !secondSlab && RedstonePlacementRules.needsStackAdd(actual, expected);
            if (stackAdd) {
                retryHit = findVisibleSelfFace(level, player, eye, targetPos);
            } else if (secondSlab) {
                retryHit = findDoubleSlabFace(level, player, eye, targetPos, actual, 0f);
            } else {
                boolean crouchedFor6Way = player.isCrouching() && !onScaffold && RedstonePlacementRules.uses6WayLook(expected);
                Vec3 supportEye = crouchedFor6Way ? eye.add(0, CROUCH_EYE_DROP, 0) : eye;
                boolean supportSneakDrop = applySneakDrop || crouchedFor6Way;
                if (excludeFailedFaceFirst && activeActionRetryCount == 0) {
                    retryHit = findVisibleSupportFace(level, player, supportEye, targetPos, expected,
                            0f, allowJump, supportSneakDrop, checkScaffoldSneak,
                            failed.clickedBlockPos(), failed.clickedFace());
                }
                if (retryHit == null) {
                    retryHit = findVisibleSupportFace(level, player, supportEye, targetPos, expected,
                            0f, allowJump, supportSneakDrop, checkScaffoldSneak);
                }
            }
        } else if (failed.kind() == ActionKind.PLACE_WATER || failed.kind() == ActionKind.PLACE_LAVA) {
            retryHit = findVisibleFluidPourFace(level, player, eye, targetPos, 0f,
                    applySneakDrop, checkScaffoldSneak, failed.kind() == ActionKind.PLACE_LAVA);
        } else if (failed.kind() == ActionKind.WATERLOG) {
            retryHit = RedstonePlacementRules.isInteractiveBlock(actual)
                    ? findVisibleFluidPourFace(level, player, eye, targetPos, 0f, applySneakDrop, checkScaffoldSneak, false)
                    : findVisibleSelfFace(level, player, eye, targetPos);
        } else if (failed.kind() == ActionKind.CONFIGURE) {
            retryHit = findVisibleSelfFace(level, player, eye, targetPos);
        }

        if (retryHit == null) return false;

        activeActionRetryCount++;
        activeAction = new ActionCandidate(
                failed.kind(), targetPos, expected,
                retryHit.clickedPos(), retryHit.face(), retryHit.hitVec(),
                failed.neededItem(), retryHit.needsJump(), retryHit.needsSneak(), failed.score());
        aimTicks = 0;
        blockedAimTicks = 0;
        lostLosGraceTicks = 0;
        clickNoOpCount = 0;
        settleTicks = 0;
        requiredSettleTicks = 1;
        jumpTriggered = false;
        jumpAirTicks = 0;
        jumpAttempts = 0;
        double aimRadius = RedstonePlacementRules.estimateAimTargetRadius(level, retryHit.clickedPos(), retryHit.face());
        if (retryHit.needsJump()) {
            HumanLookController.aimAtForJump(retryHit.hitVec(), JUMP_EYE_BOOST, aimRadius);
        } else {
            HumanLookController.aimAt(retryHit.hitVec(), aimRadius);
        }
        return true;
    }

    private static boolean isUnwalkableSpot(BlockPos pos) {
        Long until = unwalkableUntilTick.get(pos);
        return until != null && localTick < until;
    }

    private static void clearActiveAim(Minecraft mc) {
        boolean hadWaterAnchor = activeWaterAnchor != null;
        activeAction = null;
        activeActionRetryCount = 0;
        activeWaterAnchor = null;
        activeActionIsMistake = false;
        activeActionIsMissSwing = false;
        activeActionIsOrientMistake = false;
        activeActionIsLookOnly = false;
        lookOnlyHoldTicks = 0;
        activeActionIsChangeMind = false;
        changeMindAbortTicks = 0;
        activeActionIsWrongTap = false;
        activeHotbarSlot = -1;
        aimTicks = 0;
        blockedAimTicks = 0;
        lostLosGraceTicks = 0;
        clickNoOpCount = 0;
        settleTicks = 0;
        miningTicks = 0;
        isBreakingActive = false;
        jumpTriggered = false;
        jumpAirTicks = 0;
        jumpAttempts = 0;
        releaseAttackKey(mc);
        if (strafeRowWalking) {
            HumanNavigator.releaseStrafeKeys(mc);
            strafeRowWalking = false;
        }
        if (hadWaterAnchor) {
            HumanNavigator.releaseAllKeys(mc);
        } else if (mc != null && mc.options != null) {
            HumanNavigator.releaseIceBrakeKeys(mc);
            mc.options.keyJump.setDown(false);
            if (postSneakHoldTicks <= 0) {
                mc.options.keyShift.setDown(false);
            }
        }
        HumanLookController.clear();
    }

    private static boolean isSimpleFlowCube(ActionCandidate action) {
        if (action == null || action.kind() != ActionKind.PLACE) return false;
        BlockState state = action.desiredState();
        if (state == null || state.getBlock() instanceof ChestBlock || state.getBlock() instanceof NoteBlock) {
            return false;
        }
        return RedstonePlacementRules.getBuildPhasePriority(state) <= 2;
    }

    private static Direction cardinalStepDirection(BlockPos from, BlockPos to) {
        if (from == null || to == null || from.getY() != to.getY()) return null;
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        if (dx == 1 && dz == 0) return Direction.EAST;
        if (dx == -1 && dz == 0) return Direction.WEST;
        if (dx == 0 && dz == 1) return Direction.SOUTH;
        if (dx == 0 && dz == -1) return Direction.NORTH;
        return null;
    }

    private static boolean isStepInDirection(BlockPos from, BlockPos to, Direction dir) {
        return dir != null && cardinalStepDirection(from, to) == dir;
    }

    private static Vec3 findOffEdgeAirPoint(ClientLevel level, LocalPlayer player, BlockPos clickedPos, Direction face) {
        Vec3 eye = player.getEyePosition();
        Vec3 center = Vec3.atCenterOf(clickedPos).add(face.getStepX() * 0.45, face.getStepY() * 0.45, face.getStepZ() * 0.45);
        for (int tries = 0; tries < 6; tries++) {
            double rx = (face.getAxis() == Direction.Axis.X) ? 0.0 : (RNG.nextBoolean() ? 1 : -1) * (0.62 + RNG.nextDouble() * 0.22);
            double ry = (face.getAxis() == Direction.Axis.Y) ? 0.0 : (RNG.nextBoolean() ? 1 : -1) * (0.62 + RNG.nextDouble() * 0.22);
            double rz = (face.getAxis() == Direction.Axis.Z) ? 0.0 : (RNG.nextBoolean() ? 1 : -1) * (0.62 + RNG.nextDouble() * 0.22);
            Vec3 cand = center.add(rx, ry, rz);
            double maxMissReach = ReachCheck.getPlaceReach(BUILD_REACH);
            if (eye.distanceToSqr(cand) > maxMissReach * maxMissReach) continue;
            Vec3 rayEnd = eye.add(cand.subtract(eye).normalize().scale(maxMissReach));
            HitResult hr = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (hr.getType() == HitResult.Type.MISS) {
                return cand;
            }
        }
        return null;
    }

    private static void tryWalkStepBackAdmire(LocalPlayer player, ClientLevel level) {
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> reach = getOrComputeReachable(level, feet);
        if (reach == null || reach.isEmpty()) return;
        BlockPos bestSpot = null;
        double bestScore = -1.0;
        for (BlockPos cand : reach) {
            double dSq = cand.distSqr(feet);
            if (dSq < 9.0 || dSq > 42.0) continue; // 3–6.5 blocks away
            if (!HumanNavigator.isWalkableSpot(level, cand)) continue;
            double score = RNG.nextDouble() * 10.0 - Math.abs(Math.sqrt(dSq) - 4.5);
            if (score > bestScore) {
                bestScore = score;
                bestSpot = cand;
            }
        }
        if (bestSpot != null) {
            HumanNavigator.navigateTo(level, player, bestSpot);
        }
    }

    private static Vec3 pickNaturalGlancePoint(Minecraft mc, LocalPlayer player, ClientLevel level, ActionCandidate nextAction) {
        // Occasionally glance at a real visible nearby player (never fake NPCs/spectators)
        if (SleekConfig.get().glanceAtPlayers && RNG.nextFloat() < 0.22f) {
            AbstractClientPlayer friend = StaffSafetyGuard.findNearbyRealPlayer(mc, 10.0);
            if (friend != null && !friend.isInvisible() && player.hasLineOfSight(friend)) {
                return friend.getEyePosition();
            }
        }
        // Prefer glancing at an actual nearby solid block face around the build target
        if (RNG.nextFloat() < 0.68f) {
            BlockPos base = nextAction.targetPos();
            for (int attempt = 0; attempt < 8; attempt++) {
                int ox = RNG.nextInt(7) - 3;
                int oy = RNG.nextInt(4) - 1;
                int oz = RNG.nextInt(7) - 3;
                if (ox == 0 && oy == 0 && oz == 0) continue;
                BlockPos cand = base.offset(ox, oy, oz);
                if (!level.isLoaded(cand)) continue;
                BlockState st = level.getBlockState(cand);
                if (!st.isAir() && !st.canBeReplaced()) {
                    return Vec3.atCenterOf(cand);
                }
            }
        }
        // Fallback: natural horizon scan relative to current player facing direction
        double ang = Math.toRadians(player.getYRot() + 90.0 + (RNG.nextGaussian() * 28.0));
        double dist = 5.0 + RNG.nextDouble() * 3.5;
        double dy = (RNG.nextDouble() - 0.35) * 1.4;
        return player.getEyePosition().add(Math.cos(ang) * dist, dy, Math.sin(ang) * dist);
    }

    private static void tryGlanceAtNearbyFriend(Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) return;
        AbstractClientPlayer nearest = StaffSafetyGuard.findNearbyRealPlayer(mc, 7.0);
        if (nearest != null && !nearest.isInvisible() && mc.player.hasLineOfSight(nearest)) {
            HumanLookController.aimAt(nearest.getEyePosition());
        }
    }

    public static boolean isPhysicalMovementPressed(Minecraft mc) {
        return ManualInputGuard.isPhysicalMovementPressed(mc);
    }

    private static int evaluateSelfTrapRisk(ClientLevel level, BlockPos feet, BlockPos hypotheticalSolid) {
        int before = countSafeWalkExits(level, feet, null);
        if (before <= 0) return 0;
        int after = countSafeWalkExits(level, feet, hypotheticalSolid);
        if (after == 0) return 2;
        if (after < before && after == 1) return 1;
        return 0;
    }

    private static void treadWaterIfFloating(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (mc == null || mc.options == null || player == null || level == null) return;
        if (!player.isInWater() || player.onGround() || isStandingOnScaffolding(level, player)) return;
        if (--waterBobTicks <= 0) {
            waterBobTicks = HumanRhythmEngine.exGaussianTicksUnpaced(10.5, 2.4, 2.8, 7, 18);
            waterBobTarget = 0.08 + RNG.nextDouble() * 0.30;
        }
        BlockPos feet = HumanNavigator.getPlayerFeetPos(player);
        boolean shouldFloat = player.isUnderWater() || player.getY() < feet.getY() + waterBobTarget;
        mc.options.keyJump.setDown(shouldFloat);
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

    private static void pauseWithNotice(Minecraft mc, String message) {
        hazardReactDelayTicks = -1;
        pendingHazardPauseMessage = null;
        SleekClient.setPaused(true);
        recordPauseReason(message);
        clearActiveAim(mc);
        strafeRowDir = null;
        strafeRowWalking = false;
        strafeRowStreak = 0;
        HumanNavigator.releaseStrafeKeys(mc);
        HumanNavigator.stop(mc);
        ScaffoldController.pause(mc);
        WaterClutchController.stop(mc);
        EnderPearlEscapeController.stop(mc);
        SurvivalSupplyManager.stop(mc);
        walkingForTarget = null;
        walkingToSpot = null;
        lastObservedPlayerPos = null;
        lastObservedTimeMs = 0L;
        StaffSafetyGuard.clearPendingAlerts();
        StaffSafetyGuard.playPauseAlertSound(mc);
        if (mc != null && mc.gui != null && mc.gui.hud != null && message != null) {
            mc.gui.hud.setOverlayMessage(Component.literal(message), false);
        }
    }
}