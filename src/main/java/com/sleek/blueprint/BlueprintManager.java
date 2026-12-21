package com.sleek.blueprint;

import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;
import com.sleek.config.SleekSessionStore;
import com.sleek.human.AutoDigController;
import com.sleek.human.DigSessionRecorder;
import com.sleek.human.HumanPlacer;
import com.sleek.human.RedstonePlacementRules;
import com.sleek.human.ScaffoldController;
import com.sleek.survival.SurvivalSupplyManager;
import com.sleek.ui.SleekTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class BlueprintManager {
    public record PlacedBlock(BlockPos worldPos, BlockState expectedState) {}
    private enum GizmoKind { MISSING, WRONG, WATER, LAVA }
    private record GizmoBlock(BlockPos pos, GizmoKind kind) {}
    private record TowerOutline(BlockPos base, int topY) {}
    private record PlacementEcho(BlockPos pos, long createdNanos, int accentColor, boolean isBreak) {}

    private static final List<PlacementEcho> placementEchoes = new ArrayList<>(14);
    private static BlockPos lastEchoPos = null;
    private static long lastEchoNanos = 0L;
    private static int lastEchoColor = 0xFF34D399;

    private static final GizmoStyle STYLE_CHEST = GizmoStyle.strokeAndFill(0xCC34D399, 1.8f, 0x1E34D399);
    private static final GizmoStyle STYLE_WATER_TAG = GizmoStyle.strokeAndFill(0xCC06B6D4, 1.8f, 0x2606B6D4);
    private static final GizmoStyle STYLE_BOUNDS = GizmoStyle.stroke(0xCC38BDF8, 2.2f);
    private static final GizmoStyle STYLE_TOWER = GizmoStyle.strokeAndFill(0x88FBBF24, 1.4f, 0x14FBBF24);
    private static final GizmoStyle STYLE_TOWER_ACTIVE = GizmoStyle.strokeAndFill(0xBBFBBF24, 1.8f, 0x1AFBBF24);
    private static final GizmoStyle STYLE_TARGET = GizmoStyle.strokeAndFill(0xFF34D399, 2.5f, 0x4534D399);
    private static final GizmoStyle STYLE_LAVA = GizmoStyle.strokeAndFill(0xDDF97316, 1.8f, 0x34F97316);
    private static final GizmoStyle STYLE_WATER = GizmoStyle.strokeAndFill(0xDD0EA5E9, 1.8f, 0x340EA5E9);
    private static final GizmoStyle STYLE_WRONG = GizmoStyle.strokeAndFill(0xDDFBBF24, 1.8f, 0x26FBBF24);
    private static final GizmoStyle STYLE_MISSING = GizmoStyle.strokeAndFill(0x8838BDF8, 1.4f, 0x1A38BDF8);

    private static Blueprint activeBlueprint = null;
    private static Path activeBlueprintPath = null;
    private static boolean activeIsDemoHut = false;
    private static BlockPos origin = null;
    private static Rotation rotation = Rotation.NONE;
    private static ResourceKey<Level> placementDimension = null;
    private static String lastError = "";

    private static final Set<BlockPos> occupiedWorldPositions = ConcurrentHashMap.newKeySet();
    private static final Map<BlockPos, BlockState> expectedByPos = new HashMap<>();
    private static final Map<BlockPos, Double> buildOrderBiasByPos = new HashMap<>();
    private static final Map<BlockPos, Integer> horizBlueprintNeighborsByPos = new HashMap<>();
    private static final Map<BlockPos, List<BlockPos>> tripwireRequiredHooksByPos = new HashMap<>();
    private static final Map<Integer, List<PlacedBlock>> blocksByLayerY = new HashMap<>();
    private static final Set<BlockPos> waterTargetPositions = new HashSet<>();
    private static final Map<BlockPos, Set<BlockPos>> waterContainmentByPos = new HashMap<>();
    private static final Set<BlockPos> lavaTargetPositions = new HashSet<>();
    private static final List<BlockPos> blueprintPistons = new ArrayList<>();
    private static final Map<BlockPos, Set<BlockPos>> lavaContainmentByPos = new HashMap<>();
    private static final Map<Long, List<PlacedBlock>> blocksBySection = new HashMap<>();
    private static List<PlacedBlock> cachedWorldBlocks = List.of();
    private static List<GizmoBlock> cachedGizmos = List.of();
    private static List<TowerOutline> cachedTowerOutlines = List.of();

    private static int placedCount = 0;
    private static int wrongCount = 0;
    private static int totalCount = 0;
    private static int lowestIncompleteLayerY = Integer.MAX_VALUE;
    private static boolean statsDirty = false;
    private static int ticksSinceStats = 0;
    private static int gizmoTickCounter = 0;
    private static boolean hologramVisible = true;

    private BlueprintManager() {}

    public static boolean isHologramVisible() {
        return hologramVisible;
    }

    public static boolean toggleHologramVisible() {
        hologramVisible = !hologramVisible;
        return hologramVisible;
    }

    public static boolean loadFromFile(Path path) {
        try {
            Blueprint bp = BlueprintParser.load(path);
            activeBlueprint = bp;
            activeBlueprintPath = path.toAbsolutePath();
            activeIsDemoHut = false;
            lastError = "";
            placeInFrontOfPlayer();
            return true;
        } catch (Exception e) {
            lastError = "Failed to load: " + e.getMessage();
            SleekClient.LOGGER.error("Failed to parse blueprint {}", path, e);
            return false;
        }
    }

    public static void loadDemoHut() {
        activeBlueprint = Blueprint.createDemoHut();
        activeBlueprintPath = null;
        activeIsDemoHut = true;
        lastError = "";
        placeInFrontOfPlayer();
    }

    public static boolean restoreSavedPlacement(Path path, boolean isDemo, BlockPos savedOrigin,
                                                Rotation savedRot, ResourceKey<Level> savedDim) {
        try {
            Blueprint bp = isDemo ? Blueprint.createDemoHut() : BlueprintParser.load(path);
            activeBlueprint = bp;
            activeBlueprintPath = isDemo ? null : path.toAbsolutePath();
            activeIsDemoHut = isDemo;
            origin = savedOrigin.immutable();
            rotation = savedRot != null ? savedRot : Rotation.NONE;
            placementDimension = savedDim;
            lastError = "";
            rebuildOccupiedCache();
            recomputeStats();
            return true;
        } catch (Exception e) {
            lastError = "Could not restore saved blueprint: " + e.getMessage();
            SleekClient.LOGGER.warn("Could not restore saved blueprint {}: {}", path, e.getMessage());
            return false;
        }
    }

    public static Path getActiveBlueprintPath() { return activeBlueprintPath; }
    public static boolean isDemoHutActive() { return activeIsDemoHut; }
    public static ResourceKey<Level> getPlacementDimension() { return placementDimension; }

    public static void placeInFrontOfPlayer() {
        Minecraft mc = Minecraft.getInstance();
        if (activeBlueprint == null || mc.player == null) return;

        Direction facing = mc.player.getDirection();
        BlockPos feet = mc.player.blockPosition();
        int dist = 2;
        int rw = activeBlueprint.rotatedWidth(rotation);
        int rl = activeBlueprint.rotatedLength(rotation);

        origin = switch (facing) {
            case NORTH -> feet.offset(-rw / 2, 0, -rl - dist);
            case SOUTH -> feet.offset(-rw / 2, 0, dist);
            case EAST  -> feet.offset(dist, 0, -rl / 2);
            case WEST  -> feet.offset(-rw - dist, 0, -rl / 2);
            default    -> feet.offset(dist, 0, dist);
        };
        placementDimension = mc.level != null ? mc.level.dimension() : null;
        rebuildOccupiedCache();
        recomputeStats();
        SleekSessionStore.saveCurrentWorld();
    }

    public static void rotateClockwise() {
        rotation = rotation.getRotated(Rotation.CLOCKWISE_90);
        rebuildOccupiedCache();
        recomputeStats();
        SleekSessionStore.saveCurrentWorld();
    }

    public static void nudge(int dx, int dy, int dz) {
        if (origin != null) {
            origin = origin.offset(dx, dy, dz);
            rebuildOccupiedCache();
            recomputeStats();
            SleekSessionStore.saveCurrentWorld();
        }
    }

    public static void clearPlacement() {
        clearPlacement(true);
    }

    public static void clearPlacement(boolean persistClear) {
        HumanPlacer.stop();
        AutoDigController.stop();
        ScaffoldController.clearPlacedHistory();
        activeBlueprint = null;
        activeBlueprintPath = null;
        activeIsDemoHut = false;
        origin = null;
        placementDimension = null;
        occupiedWorldPositions.clear();
        expectedByPos.clear();
        buildOrderBiasByPos.clear();
        horizBlueprintNeighborsByPos.clear();
        tripwireRequiredHooksByPos.clear();
        blocksByLayerY.clear();
        waterTargetPositions.clear();
        waterContainmentByPos.clear();
        lavaTargetPositions.clear();
        lavaContainmentByPos.clear();
        blueprintPistons.clear();
        blocksBySection.clear();
        cachedWorldBlocks = List.of();
        cachedGizmos = List.of();
        cachedTowerOutlines = List.of();
        placementEchoes.clear();
        lastEchoPos = null;
        lastEchoNanos = 0L;
        MaterialTracker.invalidateCache();
        placedCount = 0;
        wrongCount = 0;
        totalCount = 0;
        statsDirty = false;
        ticksSinceStats = 0;
        if (persistClear) {
            SleekSessionStore.discardSavedBlueprint(Minecraft.getInstance());
        }
    }

    public static List<PlacedBlock> getPlacedBlocks() {
        return hasPlacement() ? cachedWorldBlocks : List.of();
    }

    /**
     * Fast 8x8x8 spatial lookup so nearby placement & gizmo checks avoid scanning the entire blueprint.
     */
    public static void forEachBlockNear(Vec3 center, double radius, Consumer<PlacedBlock> action) {
        if (!hasPlacement() || blocksBySection.isEmpty()) return;
        int minSX = Mth.floor(center.x - radius) >> 3;
        int maxSX = Mth.floor(center.x + radius) >> 3;
        int minSY = Mth.floor(center.y - radius) >> 3;
        int maxSY = Mth.floor(center.y + radius) >> 3;
        int minSZ = Mth.floor(center.z - radius) >> 3;
        int maxSZ = Mth.floor(center.z + radius) >> 3;

        for (int sy = minSY; sy <= maxSY; sy++) {
            for (int sx = minSX; sx <= maxSX; sx++) {
                for (int sz = minSZ; sz <= maxSZ; sz++) {
                    List<PlacedBlock> bucket = blocksBySection.get(BlockPos.asLong(sx, sy, sz));
                    if (bucket == null) continue;
                    for (int i = 0, n = bucket.size(); i < n; i++) {
                        action.accept(bucket.get(i));
                    }
                }
            }
        }
    }

    public static boolean hasAnyPlacement() {
        return activeBlueprint != null && origin != null;
    }

    public static boolean hasPlacement() {
        if (activeBlueprint == null || origin == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (placementDimension != null && mc.level != null && !placementDimension.equals(mc.level.dimension())) {
            return false;
        }
        return true;
    }

    public static boolean isOccupiedByBlueprint(BlockPos worldPos) {
        return hasPlacement() && occupiedWorldPositions.contains(worldPos);
    }

    public static boolean isInsideBlueprintBounds(BlockPos worldPos) {
        if (!hasPlacement() || origin == null || activeBlueprint == null || worldPos == null) return false;
        int rw = activeBlueprint.rotatedWidth(rotation);
        int rh = activeBlueprint.height();
        int rl = activeBlueprint.rotatedLength(rotation);
        return worldPos.getX() >= origin.getX() && worldPos.getX() < origin.getX() + rw
                && worldPos.getY() >= origin.getY() && worldPos.getY() < origin.getY() + rh
                && worldPos.getZ() >= origin.getZ() && worldPos.getZ() < origin.getZ() + rl;
    }

    public static boolean isPlannedFluidOrTripwire(BlockPos worldPos) {
        if (!hasPlacement() || worldPos == null) return false;
        if (waterTargetPositions.contains(worldPos) || lavaTargetPositions.contains(worldPos)) return true;
        BlockState expected = expectedByPos.get(worldPos);
        return expected != null && expected.is(Blocks.TRIPWIRE);
    }

    public static boolean isPlannedUnfilledFluidOrHazard(ClientLevel level, BlockPos worldPos) {
        if (!hasPlacement() || worldPos == null) return false;
        if (lavaTargetPositions.contains(worldPos)) return true;
        if (waterTargetPositions.contains(worldPos)) {
            return level == null || level.getFluidState(worldPos).isEmpty();
        }
        BlockState expected = expectedByPos.get(worldPos);
        return expected != null && expected.is(Blocks.TRIPWIRE);
    }

    public static boolean isInFrontOfBlueprintPiston(BlockPos worldPos) {
        if (!hasPlacement() || worldPos == null) return false;
        for (Direction d : Direction.values()) {
            BlockState nbExp = expectedByPos.get(worldPos.relative(d));
            if (nbExp != null
                    && nbExp.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock
                    && nbExp.hasProperty(BlockStateProperties.FACING)
                    && nbExp.getValue(BlockStateProperties.FACING) == d.getOpposite()) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the blueprint block at {@code pos} is either placed correctly in-place OR was legitimately
     * pushed/pulled by a contraption piston into an adjacent cell (preventing duplicate placements).
     */
    public static boolean isBlockSatisfied(ClientLevel level, BlockPos pos, BlockState actual, BlockState expected) {
        return RedstonePlacementRules.isBlockCorrect(level, pos, actual, expected)
                || isSatisfiedByPistonDisplacement(level, pos, actual, expected);
    }

    public static boolean isSatisfiedByPistonDisplacement(ClientLevel level, BlockPos pos,
                                                          BlockState actual, BlockState expected) {
        if (!hasPlacement() || level == null || pos == null || expected == null || blueprintPistons.isEmpty()) {
            return false;
        }
        if (!actual.isAir() && !actual.is(Blocks.PISTON_HEAD) && !actual.is(Blocks.MOVING_PISTON)) {
            return false;
        }
        if (!isPushableExpectedBlock(expected)) return false;

        for (Direction moveDir : Direction.values()) {
            if (!hasExcessDisplacedCopy(level, pos, expected, moveDir)) continue;
            if (hasPistonForceAlong(level, pos, moveDir)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the block currently sitting at {@code dest} is a pushable blueprint block that a piston
     * shifted here from an adjacent cell — tells HumanPlacer NOT to break it as a "wrong block".
     */
    public static boolean isDisplacedBlockRestingAt(ClientLevel level, BlockPos dest) {
        if (!hasPlacement() || level == null || dest == null || blueprintPistons.isEmpty() || !level.isLoaded(dest)) {
            return false;
        }
        BlockState destActual = level.getBlockState(dest);
        if (destActual.canBeReplaced() || !isPushableExpectedBlock(destActual)) return false;
        BlockState destExpected = expectedByPos.get(dest);
        if (destExpected != null && RedstonePlacementRules.isDryBlockCorrect(destActual, destExpected)) {
            return false;
        }

        for (Direction moveDir : Direction.values()) {
            Direction backDir = moveDir.getOpposite();
            for (int step = 1; step <= 12; step++) {
                BlockPos orig = dest.relative(backDir, step);
                if (!level.isLoaded(orig)) break;
                BlockState origExp = expectedByPos.get(orig);
                if (origExp == null || !RedstonePlacementRules.isDryBlockCorrect(destActual, origExp)) {
                    break;
                }
                BlockState origAct = level.getBlockState(orig);
                if (origAct.isAir() || origAct.is(Blocks.PISTON_HEAD) || origAct.is(Blocks.MOVING_PISTON)) {
                    if (hasPistonForceAlong(level, orig, moveDir)) {
                        return true;
                    }
                    break;
                }
                if (!RedstonePlacementRules.isDryBlockCorrect(origAct, origExp)) {
                    break;
                }
            }
        }
        return false;
    }

    private static boolean isPushableExpectedBlock(BlockState state) {
        if (state == null || state.isAir()
                || RedstonePlacementRules.isWaterSource(state)
                || RedstonePlacementRules.isLavaSource(state)
                || state.getBlock() instanceof net.minecraft.world.level.block.BaseEntityBlock) {
            return false;
        }
        net.minecraft.world.level.material.PushReaction pr = state.getPistonPushReaction();
        return pr == net.minecraft.world.level.material.PushReaction.PUSH_PULL
                || pr == net.minecraft.world.level.material.PushReaction.PUSH;
    }

    private static boolean hasExcessDisplacedCopy(ClientLevel level, BlockPos origPos,
                                                  BlockState expected, Direction moveDir) {
        for (int step = 1; step <= 12; step++) {
            BlockPos cur = origPos.relative(moveDir, step);
            if (!level.isLoaded(cur)) return false;
            BlockState curAct = level.getBlockState(cur);
            if (!RedstonePlacementRules.isDryBlockCorrect(curAct, expected)) {
                return false;
            }
            BlockState curExp = expectedByPos.get(cur);
            if (curExp == null || curExp.getBlock() != expected.getBlock()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPistonForceAlong(ClientLevel level, BlockPos pos, Direction moveDir) {
        Direction backDir = moveDir.getOpposite();
        // 1. Direct push line behind pos
        for (int back = 1; back <= 12; back++) {
            BlockPos p = pos.relative(backDir, back);
            if (!level.isLoaded(p)) break;
            if (isPistonFacing(level, p, moveDir, false)) return true;
            if (back >= 2 && level.getBlockState(p).isAir() && expectedByPos.get(p) == null) break;
        }
        // 2. Direct sticky-piston pull line in front of pos
        for (int fwd = 2; fwd <= 12; fwd++) {
            BlockPos p = pos.relative(moveDir, fwd);
            if (!level.isLoaded(p)) break;
            if (isPistonFacing(level, p, backDir, true)) return true;
            if (level.getBlockState(p).isAir() && expectedByPos.get(p) == null) break;
        }
        // 3. Slime / Honey block side-attached push or pull
        if (isStickyAttached(level, pos) || isStickyAttached(level, pos.relative(moveDir))) {
            for (int i = 0, n = blueprintPistons.size(); i < n; i++) {
                BlockPos pp = blueprintPistons.get(i);
                if (pp.distManhattan(pos) > 12) continue;
                if (isPistonFacing(level, pp, moveDir, false) || isPistonFacing(level, pp, backDir, true)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isPistonFacing(ClientLevel level, BlockPos p, Direction facing, boolean stickyOnly) {
        BlockState act = level.getBlockState(p);
        if (act.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock
                && (!stickyOnly || act.is(Blocks.STICKY_PISTON))
                && act.hasProperty(BlockStateProperties.FACING)
                && act.getValue(BlockStateProperties.FACING) == facing) {
            return true;
        }
        BlockState exp = expectedByPos.get(p);
        return exp != null
                && exp.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock
                && (!stickyOnly || exp.is(Blocks.STICKY_PISTON))
                && exp.hasProperty(BlockStateProperties.FACING)
                && exp.getValue(BlockStateProperties.FACING) == facing;
    }

    private static boolean isStickyAttached(ClientLevel level, BlockPos pos) {
        if (isSlimeOrHoney(level, pos)) return true;
        for (Direction d : Direction.values()) {
            if (isSlimeOrHoney(level, pos.relative(d))) return true;
        }
        return false;
    }

    private static boolean isSlimeOrHoney(ClientLevel level, BlockPos pos) {
        BlockState act = level.isLoaded(pos) ? level.getBlockState(pos) : null;
        if (act != null && (act.is(Blocks.SLIME_BLOCK) || act.is(Blocks.HONEY_BLOCK))) return true;
        BlockState exp = expectedByPos.get(pos);
        return exp != null && (exp.is(Blocks.SLIME_BLOCK) || exp.is(Blocks.HONEY_BLOCK));
    }

    private static boolean isLivePistonPowerSource(BlockState st) {
        if (st == null) return false;
        return st.is(Blocks.REDSTONE_BLOCK)
                || st.getBlock() instanceof net.minecraft.world.level.block.RedstoneTorchBlock
                || st.getBlock() instanceof net.minecraft.world.level.block.RedstoneWallTorchBlock
                || st.getBlock() instanceof net.minecraft.world.level.block.ObserverBlock
                || st.getBlock() instanceof net.minecraft.world.level.block.LeverBlock
                || st.getBlock() instanceof net.minecraft.world.level.block.ButtonBlock;
    }

    private static boolean isWaitingForPistonBeforePower(ClientLevel level, BlockPos powerPos, Inventory inv) {
        if (blueprintPistons.isEmpty()) return false;
        BlockState selfExp = expectedByPos.get(powerPos);
        if (!isLivePistonPowerSource(selfExp)) return false;
        boolean strictLayerMode = SleekConfig.get().layerByLayer;

        for (Direction d : Direction.values()) {
            BlockPos nb = powerPos.relative(d);
            BlockState nbExp = expectedByPos.get(nb);
            if (nbExp == null || nb.getY() > powerPos.getY()) continue;
            boolean isPistonOrFront = nbExp.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock
                    || isInFrontOfBlueprintPiston(nb);
            if (!isPistonOrFront) continue;
            if (isBlockSatisfied(level, nb, level.getBlockState(nb), nbExp)) continue;
            BlockState nbActual = level.getBlockState(nb);
            if (!nbActual.canBeReplaced()) continue;
            if (!RedstonePlacementRules.canBlockSurviveAt(level, nb, nbExp)) continue;

            // Never deadlock if powerPos is nb's only possible neighbor support
            boolean hasOtherNeighbor = false;
            for (Direction nd : Direction.values()) {
                BlockPos n2 = nb.relative(nd);
                if (!n2.equals(powerPos) && (expectedByPos.containsKey(n2) || !level.getBlockState(n2).canBeReplaced())) {
                    hasOtherNeighbor = true;
                    break;
                }
            }
            if (!hasOtherNeighbor) continue;
            Item item = RedstonePlacementRules.getRequiredItem(nbExp);
            if (item == Items.AIR) continue;
            if (!strictLayerMode && inv != null && !SurvivalSupplyManager.hasItemInInventory(inv, item)) {
                continue;
            }
            return true;
        }
        return false;
    }

    public static boolean isBlueprintScaffolding(BlockPos worldPos) {
        if (!hasPlacement()) return false;
        BlockState expected = expectedByPos.get(worldPos);
        return expected != null && expected.is(Blocks.SCAFFOLDING);
    }

    public static BlockState getExpectedState(BlockPos worldPos) {
        return hasPlacement() ? expectedByPos.get(worldPos) : null;
    }

    public static double getBuildOrderBias(BlockPos worldPos) {
        return buildOrderBiasByPos.getOrDefault(worldPos, 0.0);
    }

    public static boolean isWaterReadyToPlace(ClientLevel level, BlockPos waterPos) {
        if (!hasPlacement() || level == null || !level.isLoaded(waterPos) || level.dimension().equals(Level.NETHER)) return false;
        BlockState expected = expectedByPos.get(waterPos);
        if (expected == null || !RedstonePlacementRules.needsWaterBucket(expected)) return false;

        if (RedstonePlacementRules.isWaterloggedExpected(expected)) {
            BlockState actualSelf = level.getBlockState(waterPos);
            if (!RedstonePlacementRules.needsWaterlogging(level, waterPos, actualSelf, expected)) {
                return false;
            }
        }

        if (SleekConfig.get().layerByLayer) {
            LocalPlayer player = Minecraft.getInstance().player;
            if (hasPendingDryBlocksOnLayer(level, waterPos.getY(), player != null ? player.getInventory() : null)) {
                return false;
            }
        }

        Set<BlockPos> containment = waterContainmentByPos.get(waterPos);
        if (containment == null || containment.isEmpty()) return true;

        for (BlockPos reqPos : containment) {
            if (!level.isLoaded(reqPos)) return false;
            BlockState reqExpected = expectedByPos.get(reqPos);
            if (reqExpected == null) continue;
            BlockState reqActual = level.getBlockState(reqPos);
            if (!RedstonePlacementRules.isDryBlockCorrect(reqActual, reqExpected)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isLavaReadyToPlace(ClientLevel level, BlockPos lavaPos) {
        if (!hasPlacement() || level == null || !level.isLoaded(lavaPos)) return false;
        if (!level.getFluidState(lavaPos).isEmpty()) return false; // Never pour lava directly into standing/flowing water
        BlockState expected = expectedByPos.get(lavaPos);
        if (expected == null || !RedstonePlacementRules.isLavaSource(expected)) return false;

        if (SleekConfig.get().layerByLayer) {
            LocalPlayer player = Minecraft.getInstance().player;
            if (hasPendingDryBlocksOnLayer(level, lavaPos.getY(), player != null ? player.getInventory() : null)) {
                return false;
            }
        }

        // Pour vertical lava columns bottom-up so upper lava sources don't cascade over empty cells below
        BlockPos below = lavaPos.below();
        BlockState belowExpected = expectedByPos.get(below);
        if (belowExpected != null && RedstonePlacementRules.isLavaSource(belowExpected)) {
            if (!level.isLoaded(below)
                    || !RedstonePlacementRules.isBlockCorrect(level, below, level.getBlockState(below), belowExpected)) {
                return false;
            }
        }

        Set<BlockPos> containment = lavaContainmentByPos.get(lavaPos);
        if (containment == null || containment.isEmpty()) return true;

        for (BlockPos reqPos : containment) {
            if (!level.isLoaded(reqPos)) return false;
            BlockState reqExpected = expectedByPos.get(reqPos);
            if (reqExpected == null) continue;
            BlockState reqActual = level.getBlockState(reqPos);
            if (RedstonePlacementRules.isWaterloggedExpected(reqExpected)
                    && (reqPos.getY() < lavaPos.getY() || reqPos.distManhattan(lavaPos) <= 1)) {
                if (!RedstonePlacementRules.isBlockCorrect(level, reqPos, reqActual, reqExpected)) {
                    return false;
                }
            } else if (!RedstonePlacementRules.isDryBlockCorrect(reqActual, reqExpected)) {
                return false;
            }
        }
        return true;
    }

    /**
     * True while the given layer Y still has dry (non-fluid) blocks to place/fix before fluids
     * or waterlogging on that same layer should run so everything on the layer encases the fluid.
     */
    public static boolean hasPendingDryBlocksOnLayer(ClientLevel level, int layerY, Inventory inv) {
        if (!hasPlacement() || level == null) return false;
        List<PlacedBlock> layerBlocks = blocksByLayerY.get(layerY);
        if (layerBlocks == null || layerBlocks.isEmpty()) return false;

        boolean strictLayerMode = SleekConfig.get().layerByLayer;
        for (int i = 0, n = layerBlocks.size(); i < n; i++) {
            PlacedBlock pb = layerBlocks.get(i);
            BlockPos pos = pb.worldPos();
            if (!level.isLoaded(pos)) continue;
            BlockState expected = pb.expectedState();
            if (RedstonePlacementRules.isWaterSource(expected) || RedstonePlacementRules.isLavaSource(expected)) {
                continue;
            }
            BlockState actual = level.getBlockState(pos);
            if (RedstonePlacementRules.isDryBlockCorrect(actual, expected)
                    || isSatisfiedByPistonDisplacement(level, pos, actual, expected)) continue;

            boolean needsConfig = RedstonePlacementRules.needsRightClickConfig(actual, expected);
            boolean secondSlab = RedstonePlacementRules.needsSecondSlab(actual, expected);
            if (!actual.canBeReplaced() && !needsConfig && !secondSlab) {
                if (actual.is(Blocks.SCAFFOLDING) && !isBlueprintScaffolding(pos)) {
                    if (wouldSealUnfilledWater(level, pos)) continue;
                } else if (SurvivalSupplyManager.isTaggedChestBlock(level, pos)
                        || actual.is(Blocks.PISTON_HEAD)
                        || actual.is(Blocks.MOVING_PISTON)
                        || isDisplacedBlockRestingAt(level, pos)
                        || actual.getDestroySpeed(level, pos) < 0.0f) {
                    continue;
                } else {
                    return true;
                }
            } else if (actual.canBeReplaced()) {
                if (wouldSealUnfilledWater(level, pos)) continue;
                if (RedstonePlacementRules.isCeilingDependent(expected)) {
                    BlockState aboveExpected = expectedByPos.get(pos.above());
                    if (aboveExpected != null && !RedstonePlacementRules.isDryBlockCorrect(level.getBlockState(pos.above()), aboveExpected)) {
                        continue;
                    }
                }
                if (!RedstonePlacementRules.canBlockSurviveAt(level, pos, expected)) continue;
            }

            if (needsConfig || secondSlab) return true;
            Item needed = RedstonePlacementRules.getRequiredItem(expected);
            if (needed == Items.AIR) continue;
            if (strictLayerMode || inv == null || SurvivalSupplyManager.hasItemInInventory(inv, needed)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Dry (non-fluid) items still incomplete on the active building layer (or lowest incomplete layer).
     */
    public static Set<Item> getImmediateLayerDryItems(LocalPlayer player, ClientLevel level) {
        return collectLayerItems(player, level, true);
    }

    /**
     * All items (dry + fluids) still incomplete on the active building layer (or lowest incomplete layer).
     */
    public static Set<Item> getActiveLayerItems(LocalPlayer player, ClientLevel level) {
        return collectLayerItems(player, level, false);
    }

    /**
     * Returns the Y coordinate of the active building layer (or Integer.MAX_VALUE if none).
     */
    public static int getActiveLayerY(LocalPlayer player, ClientLevel level) {
        if (!hasPlacement() || level == null) return Integer.MAX_VALUE;
        int activeY = player != null ? HumanPlacer.getActiveLayerYForShaft(player, level) : Integer.MAX_VALUE;
        return (activeY != Integer.MAX_VALUE) ? activeY : lowestIncompleteLayerY;
    }

    /**
     * Exact remaining item counts required strictly for the active building layer (dry blocks + fluids).
     * Never includes future layers so survival restocking only pulls what the current layer needs.
     */
    public static Map<Item, Integer> getActiveLayerRemainingCounts(LocalPlayer player, ClientLevel level) {
        Map<Item, Integer> counts = new HashMap<>();
        if (!hasPlacement() || level == null) return counts;
        int targetY = getActiveLayerY(player, level);
        if (targetY == Integer.MAX_VALUE) return counts;

        List<PlacedBlock> layerBlocks = blocksByLayerY.get(targetY);
        if (layerBlocks == null || layerBlocks.isEmpty()) return counts;

        boolean isNether = level.dimension().equals(Level.NETHER);
        for (int i = 0, n = layerBlocks.size(); i < n; i++) {
            PlacedBlock pb = layerBlocks.get(i);
            BlockPos pos = pb.worldPos();
            BlockState expected = pb.expectedState();
            if (!level.isLoaded(pos)) {
                if (RedstonePlacementRules.isWaterSource(expected)) {
                    if (!isNether) counts.merge(Items.WATER_BUCKET, 1, Integer::sum);
                    continue;
                }
                if (RedstonePlacementRules.isLavaSource(expected)) {
                    counts.merge(Items.LAVA_BUCKET, 1, Integer::sum);
                    continue;
                }
                Item uItem = RedstonePlacementRules.getRequiredItem(expected);
                if (uItem != Items.AIR) {
                    counts.merge(uItem, RedstonePlacementRules.getRequiredItemCount(expected), Integer::sum);
                }
                if (!isNether && RedstonePlacementRules.isWaterloggedExpected(expected)) {
                    counts.merge(Items.WATER_BUCKET, 1, Integer::sum);
                }
                continue;
            }

            BlockState actual = level.getBlockState(pos);
            if (isBlockSatisfied(level, pos, actual, expected)) continue;

            if (RedstonePlacementRules.isWaterSource(expected)) {
                if (!isNether) counts.merge(Items.WATER_BUCKET, 1, Integer::sum);
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                counts.merge(Items.LAVA_BUCKET, 1, Integer::sum);
                continue;
            }
            Item item = RedstonePlacementRules.getRequiredItem(expected);
            if (item != Items.AIR) {
                int rem = RedstonePlacementRules.getRemainingItemCount(actual, expected);
                if (rem > 0) {
                    counts.merge(item, rem, Integer::sum);
                }
            }
            if (!isNether && RedstonePlacementRules.isWaterloggedExpected(expected)) {
                boolean isWaterloggedNow = actual.hasProperty(BlockStateProperties.WATERLOGGED)
                        && actual.getValue(BlockStateProperties.WATERLOGGED);
                if (!isWaterloggedNow) {
                    counts.merge(Items.WATER_BUCKET, 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    /**
     * Collects required items for up to {@code maxBlocks} nearest upcoming incomplete blocks
     * strictly on the active layer for multi-block lookahead restocking.
     */
    public static Set<Item> getUpcomingLookaheadItems(LocalPlayer player, ClientLevel level, int maxBlocks) {
        Set<Item> items = new HashSet<>();
        if (!hasPlacement() || level == null || maxBlocks <= 0) return items;

        int targetY = getActiveLayerY(player, level);
        BlockPos refPos = player != null ? player.blockPosition() : origin;
        if (refPos == null) refPos = BlockPos.ZERO;

        List<PlacedBlock> candidates = new ArrayList<>(Math.max(16, maxBlocks * 3));
        List<PlacedBlock> primaryLayer = targetY != Integer.MAX_VALUE ? blocksByLayerY.get(targetY) : null;
        if (primaryLayer != null && !primaryLayer.isEmpty()) {
            candidates.addAll(primaryLayer);
        } else {
            candidates.addAll(cachedWorldBlocks);
        }

        final BlockPos anchor = refPos;
        candidates.sort((a, b) -> {
            int yCmp = Integer.compare(a.worldPos().getY(), b.worldPos().getY());
            if (yCmp != 0) return yCmp;
            return Double.compare(a.worldPos().distSqr(anchor), b.worldPos().distSqr(anchor));
        });

        int found = 0;
        for (int i = 0, n = candidates.size(); i < n && found < maxBlocks; i++) {
            PlacedBlock pb = candidates.get(i);
            BlockPos pos = pb.worldPos();
            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(pos);
            if (isBlockSatisfied(level, pos, actual, expected)) continue;

            found++;
            if (RedstonePlacementRules.isWaterSource(expected) || RedstonePlacementRules.needsWaterlogging(level, pos, actual, expected)) {
                if (!level.dimension().equals(Level.NETHER)) items.add(Items.WATER_BUCKET);
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                items.add(Items.LAVA_BUCKET);
                continue;
            }
            Item needed = RedstonePlacementRules.getRequiredItem(expected);
            if (needed != Items.AIR) items.add(needed);
        }
        return items;
    }

    private static Set<Item> collectLayerItems(LocalPlayer player, ClientLevel level, boolean dryOnly) {
        Set<Item> items = new HashSet<>();
        if (!hasPlacement() || level == null) return items;
        int activeY = player != null ? HumanPlacer.getActiveLayerYForShaft(player, level) : Integer.MAX_VALUE;
        int targetY = (activeY != Integer.MAX_VALUE) ? activeY : lowestIncompleteLayerY;
        if (targetY == Integer.MAX_VALUE) return items;

        List<PlacedBlock> layerBlocks = blocksByLayerY.get(targetY);
        if (layerBlocks == null || layerBlocks.isEmpty()) return items;

        for (int i = 0, n = layerBlocks.size(); i < n; i++) {
            PlacedBlock pb = layerBlocks.get(i);
            BlockPos pos = pb.worldPos();
            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(pos);
            if (isBlockSatisfied(level, pos, actual, expected)) continue;

            if (RedstonePlacementRules.isWaterSource(expected)) {
                if (!dryOnly && !level.dimension().equals(Level.NETHER)) items.add(Items.WATER_BUCKET);
                continue;
            }
            if (RedstonePlacementRules.isLavaSource(expected)) {
                if (!dryOnly) items.add(Items.LAVA_BUCKET);
                continue;
            }
            if (RedstonePlacementRules.needsWaterlogging(level, pos, actual, expected)) {
                if (!dryOnly && !level.dimension().equals(Level.NETHER)) items.add(Items.WATER_BUCKET);
                continue;
            }
            if (actual.canBeReplaced() && wouldSealUnfilledWater(level, pos)) {
                continue;
            }
            Item needed = RedstonePlacementRules.getRequiredItem(expected);
            if (needed != Items.AIR) items.add(needed);
        }
        return items;
    }

    /**
     * True if placing a TripWire (String) at {@code pos} should wait until connected / adjacent
     * TripWireHook(s) on the same Y layer are placed first, so the tall unattached string hitbox
     * never sits in front of the hook's support wall and blocks hook placement.
     */
    public static boolean isWaitingForTripwireHook(ClientLevel level, BlockPos pos, Inventory inv) {
        if (!hasPlacement() || level == null) return false;
        List<BlockPos> hooks = tripwireRequiredHooksByPos.get(pos);
        if (hooks == null || hooks.isEmpty()) return false;
        boolean strictLayerMode = SleekConfig.get().layerByLayer;

        for (int i = 0, n = hooks.size(); i < n; i++) {
            BlockPos hookPos = hooks.get(i);
            BlockState hookExpected = expectedByPos.get(hookPos);
            if (hookExpected == null || !(hookExpected.getBlock() instanceof TripWireHookBlock)
                    || !hookExpected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                continue;
            }
            if (RedstonePlacementRules.isBlockCorrect(level, hookPos, level.getBlockState(hookPos), hookExpected)) {
                continue;
            }
            Direction hookFacing = hookExpected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            BlockPos wallPos = hookPos.relative(hookFacing.getOpposite());
            boolean wallReady = RedstonePlacementRules.canBlockSurviveAt(level, hookPos, hookExpected);
            BlockState wallExpected = expectedByPos.get(wallPos);
            boolean wallInBlueprint = wallExpected != null
                    && !RedstonePlacementRules.isWaterSource(wallExpected)
                    && !RedstonePlacementRules.isLavaSource(wallExpected);
            if (!wallReady && !wallInBlueprint) continue;

            if (!strictLayerMode && inv != null) {
                if (!SurvivalSupplyManager.hasItemInInventory(inv, Items.TRIPWIRE_HOOK)) continue;
                if (!wallReady && wallExpected != null) {
                    Item wallItem = RedstonePlacementRules.getRequiredItem(wallExpected);
                    if (wallItem != Items.AIR && !SurvivalSupplyManager.hasItemInInventory(inv, wallItem)) continue;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * True if placing wallPos would seal the 4th (final) horizontal wall around an unplaced dry block
     * on the same Y layer that can already be placed without wallPos (preventing 1x1 encased gaps),
     * or would place string / a block directly in front of an unplaced TripWireHook.
     */
    private static boolean isWaitingForTntTriggerNeighbors(ClientLevel level, BlockPos tntPos, Inventory inv) {
        BlockState selfExp = expectedByPos.get(tntPos);
        if (selfExp == null || !selfExp.is(Blocks.TNT)) return false;
        boolean strictLayerMode = SleekConfig.get().layerByLayer;
        for (Direction d : Direction.values()) {
            if (d == Direction.UP) continue;
            BlockPos nb = tntPos.relative(d);
            BlockState nbExp = expectedByPos.get(nb);
            if (nbExp == null) continue;
            if (nbExp.is(Blocks.REDSTONE_BLOCK)
                    || nbExp.getBlock() instanceof net.minecraft.world.level.block.ObserverBlock
                    || nbExp.getBlock() instanceof net.minecraft.world.level.block.RedstoneWireBlock
                    || nbExp.getBlock() instanceof net.minecraft.world.level.block.DiodeBlock
                    || nbExp.getBlock() instanceof net.minecraft.world.level.block.BaseTorchBlock
                    || nbExp.getBlock() instanceof net.minecraft.world.level.block.LeverBlock
                    || nbExp.getBlock() instanceof net.minecraft.world.level.block.ButtonBlock) {
                if (nb.getY() > tntPos.getY()) continue;
                if (RedstonePlacementRules.isBlockCorrect(level, nb, level.getBlockState(nb), nbExp)) continue;
                boolean hasOtherNeighbor = false;
                for (Direction nd : Direction.values()) {
                    BlockPos n2 = nb.relative(nd);
                    if (!n2.equals(tntPos) && (expectedByPos.containsKey(n2) || !level.getBlockState(n2).canBeReplaced())) {
                        hasOtherNeighbor = true;
                        break;
                    }
                }
                if (!hasOtherNeighbor) continue;
                Item item = RedstonePlacementRules.getRequiredItem(nbExp);
                if (!strictLayerMode && inv != null && item != Items.AIR && !SurvivalSupplyManager.hasItemInInventory(inv, item)) {
                    continue;
                }
                return true;
            }
        }
        return false;
    }

    private static boolean isWaitingForRailRampBlock(ClientLevel level, BlockPos railPos, Inventory inv) {
        BlockState exp = expectedByPos.get(railPos);
        if (exp == null || !(exp.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock)) return false;
        net.minecraft.world.level.block.state.properties.RailShape shape = null;
        if (exp.hasProperty(BlockStateProperties.RAIL_SHAPE_STRAIGHT)) {
            shape = exp.getValue(BlockStateProperties.RAIL_SHAPE_STRAIGHT);
        } else if (exp.hasProperty(BlockStateProperties.RAIL_SHAPE)) {
            shape = exp.getValue(BlockStateProperties.RAIL_SHAPE);
        }
        if (shape == null) return false;
        Direction rampDir = switch (shape) {
            case ASCENDING_NORTH -> Direction.NORTH;
            case ASCENDING_SOUTH -> Direction.SOUTH;
            case ASCENDING_EAST -> Direction.EAST;
            case ASCENDING_WEST -> Direction.WEST;
            default -> null;
        };
        if (rampDir == null) return false;
        BlockPos rampPos = railPos.relative(rampDir);
        if (!level.isLoaded(rampPos) || !level.getBlockState(rampPos).canBeReplaced()) return false;
        BlockState rampExp = expectedByPos.get(rampPos);
        if (rampExp == null) return false;
        Item rampItem = RedstonePlacementRules.getRequiredItem(rampExp);
        return SleekConfig.get().layerByLayer || inv == null || rampItem == Items.AIR
                || SurvivalSupplyManager.hasItemInInventory(inv, rampItem);
    }

    public static boolean wouldEncloseUnplacedDryBlock(ClientLevel level, BlockPos wallPos, Inventory inv) {
        if (!hasPlacement() || level == null) return false;
        if (isWaitingForTripwireHook(level, wallPos, inv)) return true;
        if (isWaitingForTntTriggerNeighbors(level, wallPos, inv)) return true;
        if (isWaitingForPistonBeforePower(level, wallPos, inv)) return true;
        if (isWaitingForRailRampBlock(level, wallPos, inv)) return true;
        boolean strictLayerMode = SleekConfig.get().layerByLayer;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos adj = wallPos.relative(d);
            BlockState adjExpected = expectedByPos.get(adj);
            if (adjExpected == null) continue;
            if (RedstonePlacementRules.isWaterSource(adjExpected) || RedstonePlacementRules.isLavaSource(adjExpected)) {
                continue;
            }
            BlockState adjActual = level.getBlockState(adj);
            if (!adjActual.canBeReplaced() || RedstonePlacementRules.isDryBlockCorrect(adjActual, adjExpected)
                    || isSatisfiedByPistonDisplacement(level, adj, adjActual, adjExpected)) {
                continue;
            }
            // Note: DO NOT skip protecting adj solely because wouldSealUnfilledWater(level, adj) is true
            // (e.g. stacked waterlogged Oak Leaves on Y=14 waiting for Y=13 water): sealing the 4th wall
            // around adj creates an unreachable 1x1 cavity! Still skip if adj can't survive yet (unless
            // wait: if adj's support below is expected dry block, protect? canBlockSurviveAt guards floating leaves).
            if (!RedstonePlacementRules.canBlockSurviveAt(level, adj, adjExpected)) {
                continue;
            }
            if (RedstonePlacementRules.getRequiredSideSupportDirection(adjExpected) == d.getOpposite()) {
                continue;
            }
            Item adjItem = RedstonePlacementRules.getRequiredItem(adjExpected);
            if (adjItem == Items.AIR) continue;
            if (!strictLayerMode && inv != null && !SurvivalSupplyManager.hasItemInInventory(inv, adjItem)) {
                continue;
            }
            if (adjExpected.getBlock() instanceof TripWireHookBlock
                    && adjExpected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    && adjExpected.getValue(BlockStateProperties.HORIZONTAL_FACING) == d.getOpposite()) {
                return true;
            }
            int otherWalls = 0;
            for (Direction od : Direction.Plane.HORIZONTAL) {
                if (od == d.getOpposite()) continue;
                if (!level.getBlockState(adj.relative(od)).canBeReplaced()) {
                    otherWalls++;
                }
            }
            if (otherWalls == 3) {
                // Break 1x2 cavity mutual deadlock: if wallPos ITSELF has 3 other solid walls (facing adj as
                // its only opening), compare BlockPos deterministically so at least one cell stays unblocked!
                int wallPosOtherWalls = 0;
                for (Direction wd : Direction.Plane.HORIZONTAL) {
                    if (wd == d) continue;
                    if (!level.getBlockState(wallPos.relative(wd)).canBeReplaced()) {
                        wallPosOtherWalls++;
                    }
                }
                if (wallPosOtherWalls >= 3 && wallPos.compareTo(adj) <= 0) {
                    continue;
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Score penalty when placing wallPos adds a 2nd/3rd wall around an interior/pocket dry block
     * on the same Y that already has support without wallPos, encouraging interior blocks to go first.
     */
    public static double getEnclosingPenalty(ClientLevel level, BlockPos wallPos, Inventory inv) {
        if (!hasPlacement() || level == null) return 0.0;
        double maxPenalty = 0.0;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos adj = wallPos.relative(d);
            BlockState adjExpected = expectedByPos.get(adj);
            if (adjExpected == null) continue;
            if (RedstonePlacementRules.isWaterSource(adjExpected) || RedstonePlacementRules.isLavaSource(adjExpected)) {
                continue;
            }
            BlockState adjActual = level.getBlockState(adj);
            if (!adjActual.canBeReplaced() || RedstonePlacementRules.isDryBlockCorrect(adjActual, adjExpected)) {
                continue;
            }
            if (wouldSealUnfilledWater(level, adj) || !RedstonePlacementRules.canBlockSurviveAt(level, adj, adjExpected)) {
                continue;
            }
            if (RedstonePlacementRules.getRequiredSideSupportDirection(adjExpected) == d.getOpposite()) {
                continue;
            }
            Item adjItem = RedstonePlacementRules.getRequiredItem(adjExpected);
            if (adjItem == Items.AIR) continue;
            if (inv != null && !SurvivalSupplyManager.hasItemInInventory(inv, adjItem) && !SleekConfig.get().layerByLayer) {
                continue;
            }
            int otherWalls = 0;
            for (Direction od : Direction.Plane.HORIZONTAL) {
                if (od == d.getOpposite()) continue;
                if (!level.getBlockState(adj.relative(od)).canBeReplaced()) {
                    otherWalls++;
                }
            }
            boolean hasOtherSupport = otherWalls > 0
                    || !level.getBlockState(adj.below()).canBeReplaced()
                    || !level.getBlockState(adj.above()).canBeReplaced();
            if (!hasOtherSupport) continue;

            int bpNeighbors = horizBlueprintNeighborsByPos.getOrDefault(adj, 0);
            if (otherWalls >= 2) {
                maxPenalty = Math.max(maxPenalty, 30.0);
            } else if (bpNeighbors >= 3) {
                maxPenalty = Math.max(maxPenalty, 18.0);
            }
        }
        return maxPenalty;
    }

    public static boolean wouldSealUnfilledWater(ClientLevel level, BlockPos candidatePos) {
        if (!hasPlacement() || level == null) return false;
        BlockPos below = candidatePos.below();
        boolean checkWaterBelow = !level.dimension().equals(Level.NETHER) && waterTargetPositions.contains(below);
        boolean checkLavaBelow = lavaTargetPositions.contains(below);
        if (checkWaterBelow || checkLavaBelow) {
            BlockState expectedBelow = expectedByPos.get(below);
            if (expectedBelow != null && !RedstonePlacementRules.isCeilingDependent(expectedBelow)) {
                BlockState actualBelow = level.getBlockState(below);
                if (!RedstonePlacementRules.isBlockCorrect(level, below, actualBelow, expectedBelow)) {
                    return true;
                }
            }
        }
        return isUnfinishedEnclosedShaftBelow(level, candidatePos);
    }

    private static boolean isUnfinishedEnclosedShaftBelow(ClientLevel level, BlockPos capPos) {
        boolean isNether = level.dimension().equals(Level.NETHER);
        for (int depth = 1; depth <= 10; depth++) {
            BlockPos p = capPos.below(depth);
            boolean allFourSolid = true;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (level.getBlockState(p.relative(d)).canBeReplaced()) {
                    allFourSolid = false;
                    break;
                }
            }
            if (!allFourSolid) break;

            BlockState actual = level.getBlockState(p);
            BlockState expected = expectedByPos.get(p);
            if (expected != null && !RedstonePlacementRules.isCeilingDependent(expected)) {
                boolean waterSkippedInNether = isNether && RedstonePlacementRules.isWaterSource(expected);
                if (!waterSkippedInNether && !RedstonePlacementRules.isBlockCorrect(level, p, actual, expected)) {
                    return true;
                }
            }
            if (!actual.canBeReplaced()) break;
        }
        return false;
    }

    public static boolean hasRemainingWaterWork(ClientLevel level) {
        if (!hasPlacement() || level == null || waterTargetPositions.isEmpty()) return false;
        if (level.dimension().equals(Level.NETHER)) return false;
        for (BlockPos pos : waterTargetPositions) {
            if (!level.isLoaded(pos)) continue;
            BlockState expected = expectedByPos.get(pos);
            if (expected == null) continue;
            if (!RedstonePlacementRules.isBlockCorrect(level, pos, level.getBlockState(pos), expected)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasRemainingLavaWork(ClientLevel level) {
        if (!hasPlacement() || level == null || lavaTargetPositions.isEmpty()) return false;
        for (BlockPos pos : lavaTargetPositions) {
            if (!level.isLoaded(pos)) continue;
            BlockState expected = expectedByPos.get(pos);
            if (expected == null) continue;
            if (!RedstonePlacementRules.isBlockCorrect(level, pos, level.getBlockState(pos), expected)) {
                return true;
            }
        }
        return false;
    }

    public static Blueprint getActiveBlueprint() { return activeBlueprint; }
    public static BlockPos getOrigin() { return origin; }
    public static Rotation getRotation() { return rotation; }
    public static String getLastError() { return lastError; }
    public static int getPlacedCount() { return placedCount; }
    public static int getWrongCount() { return wrongCount; }
    public static int getTotalCount() { return totalCount; }
    public static int getLowestIncompleteLayerY() { return lowestIncompleteLayerY; }

    /**
     * Returns the 1-based layer number currently being worked on (1..height), or 0 if complete/no placement.
     */
    public static int getDisplayLayerNumber() {
        if (!hasPlacement() || origin == null || activeBlueprint == null) return 0;
        int targetY = HumanPlacer.getActiveLayerYOrDefault(lowestIncompleteLayerY);
        if (targetY == Integer.MAX_VALUE) return 0;
        return Mth.clamp((targetY - origin.getY()) + 1, 1, Math.max(1, activeBlueprint.height()));
    }

    public static float getProgress() {
        return totalCount <= 0 ? 0f : (float) placedCount / totalCount;
    }

    /**
     * Marks stats dirty after a block placement/break without forcing a full-schematic scan on every click.
     * Immediately recomputes when near completion so "Blueprint Complete!" still triggers instantaneously.
     */
    public static void markStatsDirty() {
        statsDirty = true;
        MaterialTracker.invalidateCache();
        if (totalCount > 0 && placedCount >= totalCount - 8) {
            recomputeStats();
        }
    }

    private static void rebuildOccupiedCache() {
        occupiedWorldPositions.clear();
        expectedByPos.clear();
        buildOrderBiasByPos.clear();
        horizBlueprintNeighborsByPos.clear();
        tripwireRequiredHooksByPos.clear();
        blocksByLayerY.clear();
        waterTargetPositions.clear();
        waterContainmentByPos.clear();
        lavaTargetPositions.clear();
        lavaContainmentByPos.clear();
        blueprintPistons.clear();
        blocksBySection.clear();
        cachedWorldBlocks = List.of();
        cachedGizmos = List.of();
        cachedTowerOutlines = List.of();
        placementEchoes.clear();
        MaterialTracker.invalidateCache();
        if (!hasPlacement()) return;

        Map<BlockPos, BlockState> worldMap = new HashMap<>(activeBlueprint.blocks().size());
        Set<BlockPos> allPlannedWaterPos = new HashSet<>();
        Set<BlockPos> allPlannedLavaPos = new HashSet<>();
        List<PlacedBlock> placedList = new ArrayList<>(activeBlueprint.blocks().size());
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;

        for (Map.Entry<BlockPos, BlockState> e : activeBlueprint.blocks().entrySet()) {
            BlockPos wp = activeBlueprint.transformPos(e.getKey(), origin, rotation);
            BlockState ws = activeBlueprint.transformState(e.getValue(), rotation);
            occupiedWorldPositions.add(wp);

            if (ws.is(Blocks.WATER) || ws.is(Blocks.BUBBLE_COLUMN) || RedstonePlacementRules.isWaterloggedExpected(ws)) {
                allPlannedWaterPos.add(wp);
            }
            if (ws.is(Blocks.LAVA)) {
                allPlannedLavaPos.add(wp);
            }

            if (!RedstonePlacementRules.shouldSkipSecondaryPart(ws)) {
                worldMap.put(wp, ws);
                expectedByPos.put(wp, ws);
                PlacedBlock pb = new PlacedBlock(wp, ws);
                placedList.add(pb);
                blocksByLayerY.computeIfAbsent(wp.getY(), k -> new ArrayList<>()).add(pb);
                long secKey = BlockPos.asLong(wp.getX() >> 3, wp.getY() >> 3, wp.getZ() >> 3);
                blocksBySection.computeIfAbsent(secKey, k -> new ArrayList<>()).add(pb);

                if (RedstonePlacementRules.needsWaterBucket(ws)) {
                    waterTargetPositions.add(wp);
                }
                if (RedstonePlacementRules.isLavaSource(ws)) {
                    lavaTargetPositions.add(wp);
                }
                if (ws.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock) {
                    blueprintPistons.add(wp);
                }
                if (wp.getX() < minX) minX = wp.getX();
                if (wp.getX() > maxX) maxX = wp.getX();
                if (wp.getZ() < minZ) minZ = wp.getZ();
                if (wp.getZ() > maxZ) maxZ = wp.getZ();
            }
        }
        cachedWorldBlocks = List.copyOf(placedList);

        for (BlockPos waterPos : waterTargetPositions) {
            waterContainmentByPos.put(waterPos, buildFluidContainment(worldMap, allPlannedWaterPos, waterPos, false));
        }
        for (BlockPos lavaPos : lavaTargetPositions) {
            lavaContainmentByPos.put(lavaPos, buildFluidContainment(worldMap, allPlannedLavaPos, lavaPos, true));
        }

        Set<BlockPos> dependedUpon = new HashSet<>();
        for (Map.Entry<BlockPos, BlockState> e : worldMap.entrySet()) {
            BlockPos pos = e.getKey();
            BlockState st = e.getValue();

            if (RedstonePlacementRules.isFragileOrDependent(st)) {
                if (st.hasProperty(BlockStateProperties.ATTACH_FACE)) {
                    AttachFace face = st.getValue(BlockStateProperties.ATTACH_FACE);
                    if (face == AttachFace.FLOOR) dependedUpon.add(pos.below());
                    else if (face == AttachFace.CEILING) dependedUpon.add(pos.above());
                    else if (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                        dependedUpon.add(pos.relative(st.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite()));
                    }
                } else if (st.hasProperty(BlockStateProperties.HANGING)) {
                    dependedUpon.add(st.getValue(BlockStateProperties.HANGING) ? pos.above() : pos.below());
                } else if (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                        && (st.getBlock() instanceof net.minecraft.world.level.block.WallTorchBlock
                        || st.getBlock() instanceof net.minecraft.world.level.block.RedstoneWallTorchBlock
                        || st.getBlock() instanceof net.minecraft.world.level.block.LadderBlock
                        || st.getBlock() instanceof TripWireHookBlock
                        || st.getBlock() instanceof WallSignBlock
                        || st.getBlock() instanceof WallBannerBlock)) {
                    dependedUpon.add(pos.relative(st.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite()));
                } else {
                    dependedUpon.add(pos.below());
                }
            }

            if (RedstonePlacementRules.requiresSideOrCeilingFaceForLook(st)) {
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    BlockPos hNb = pos.relative(d);
                    BlockState nbSt = worldMap.get(hNb);
                    if (nbSt != null && !RedstonePlacementRules.isWaterSource(nbSt)
                            && !RedstonePlacementRules.isLavaSource(nbSt)
                            && !RedstonePlacementRules.isFragileOrDependent(nbSt)) {
                        dependedUpon.add(hNb);
                    }
                }
            }

            if (st.getBlock() instanceof TripWireHookBlock && st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                Direction hookFacing = st.getValue(BlockStateProperties.HORIZONTAL_FACING);
                for (int step = 1; step <= 42; step++) {
                    BlockPos cur = pos.relative(hookFacing, step);
                    BlockState curState = worldMap.get(cur);
                    if (curState != null && curState.is(Blocks.TRIPWIRE)) {
                        List<BlockPos> req = tripwireRequiredHooksByPos.computeIfAbsent(cur, k -> new ArrayList<>());
                        if (!req.contains(pos)) req.add(pos);
                    } else {
                        break;
                    }
                }
                BlockPos front = pos.relative(hookFacing);
                BlockPos[] nearStrings = {
                        front.relative(hookFacing.getClockWise()),
                        front.relative(hookFacing.getCounterClockWise()),
                        pos.relative(hookFacing.getClockWise()),
                        pos.relative(hookFacing.getCounterClockWise())
                };
                for (BlockPos ns : nearStrings) {
                    BlockState nsState = worldMap.get(ns);
                    if (nsState != null && nsState.is(Blocks.TRIPWIRE)) {
                        List<BlockPos> req = tripwireRequiredHooksByPos.computeIfAbsent(ns, k -> new ArrayList<>());
                        if (!req.contains(pos)) req.add(pos);
                    }
                }
            }

            if (st.getBlock() instanceof HopperBlock && st.hasProperty(BlockStateProperties.FACING_HOPPER)) {
                Direction hopperDir = st.getValue(BlockStateProperties.FACING_HOPPER);
                if (hopperDir.getAxis().isHorizontal()) {
                    dependedUpon.add(pos.relative(hopperDir));
                }
            }
        }

        for (Map.Entry<BlockPos, BlockState> e : worldMap.entrySet()) {
            BlockPos pos = e.getKey();
            BlockState st = e.getValue();
            double bias = 0.0;

            int edgeDist = Math.min(
                    Math.min(pos.getX() - minX, maxX - pos.getX()),
                    Math.min(pos.getZ() - minZ, maxZ - pos.getZ())
            );
            bias -= Math.min(4, edgeDist) * 1.4;

            int horizNeighbors = 0;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (worldMap.containsKey(pos.relative(d))) horizNeighbors++;
            }
            horizBlueprintNeighborsByPos.put(pos, horizNeighbors);
            if (horizNeighbors >= 3) {
                bias -= 4.2;
                if (horizNeighbors == 4 && !RedstonePlacementRules.isLavaSource(st) && !RedstonePlacementRules.isWaterSource(st)) {
                    bias -= 12.0;
                }
                if (worldMap.containsKey(pos.above())) {
                    bias -= 1.6;
                }
            }

            // Architectural & redstone topological phasing: structural skeleton -> shapes -> conductors -> mechanisms -> fragile/triggers
            int buildPhase = RedstonePlacementRules.getBuildPhasePriority(st);
            if (buildPhase == 0) {
                bias -= 1.8;
                // Load-bearing structural pillars / columns (blocks supporting upper structure) go in early
                if (worldMap.containsKey(pos.above()) && worldMap.containsKey(pos.below())) {
                    bias -= 1.4;
                }
            } else if (buildPhase == 2) {
                bias += 1.6;
            } else if (buildPhase == 3) {
                bias += 2.8;
            } else if (buildPhase == 4) {
                bias += 4.2;
            }

            if (dependedUpon.contains(pos)) bias -= 3.2;
            if (RedstonePlacementRules.isFragileOrDependent(st)) bias += 1.4;
            if (RedstonePlacementRules.requiresSideOrCeilingFaceForLook(st)) bias += 1.5;
            if (st.getBlock() instanceof TripWireHookBlock) bias -= 2.8;
            if (st.is(Blocks.TRIPWIRE)) bias += 4.5;
            if (st.is(Blocks.TNT)) bias += 12.0;
            if (isLivePistonPowerSource(st)) {
                for (Direction d : Direction.values()) {
                    BlockState nb = worldMap.get(pos.relative(d));
                    if (nb != null && nb.getBlock() instanceof net.minecraft.world.level.block.piston.PistonBaseBlock) {
                        bias += 8.0;
                        break;
                    }
                }
            }

            if (st.getBlock() instanceof ChestBlock
                    && st.hasProperty(BlockStateProperties.CHEST_TYPE)
                    && st.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.LEFT) {
                bias -= 1.2;
            }

            if (RedstonePlacementRules.isWaterSource(st)) {
                bias += 6.5;
                if (((pos.getX() + pos.getZ()) & 1) == 0) bias -= 1.2;
            }
            if (RedstonePlacementRules.isLavaSource(st)) bias += 7.5;

            buildOrderBiasByPos.put(pos, bias);
        }
    }

    private static Set<BlockPos> buildFluidContainment(Map<BlockPos, BlockState> worldMap, Set<BlockPos> allPlannedFluidPos,
                                                       BlockPos fluidPos, boolean isLava) {
        Set<BlockPos> basin = new HashSet<>();
        Queue<BlockPos> queue = new ArrayDeque<>();
        basin.add(fluidPos);
        queue.add(fluidPos);

        while (!queue.isEmpty() && basin.size() < 160) {
            BlockPos cur = queue.poll();
            BlockPos down = cur.below();
            if (allPlannedFluidPos.contains(down) && basin.add(down)) {
                queue.add(down);
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos nb = cur.relative(d);
                if (nb.getY() <= fluidPos.getY()
                        && Math.abs(nb.getX() - fluidPos.getX()) <= 12
                        && Math.abs(nb.getZ() - fluidPos.getZ()) <= 12
                        && allPlannedFluidPos.contains(nb)
                        && basin.add(nb)) {
                    queue.add(nb);
                }
            }
        }

        Set<BlockPos> containment = new HashSet<>();
        for (BlockPos fluidCell : basin) {
            BlockPos floor = fluidCell.below();
            BlockState floorState = worldMap.get(floor);
            if (floorState != null && !isAnyFluidSource(floorState)
                    && !RedstonePlacementRules.isCeilingDependent(floorState) && !floor.equals(fluidPos)) {
                containment.add(floor);
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos wall = fluidCell.relative(d);
                BlockState wallState = worldMap.get(wall);
                if (wallState != null && !isAnyFluidSource(wallState)
                        && !RedstonePlacementRules.isCeilingDependent(wallState) && !wall.equals(fluidPos)) {
                    containment.add(wall);
                }
            }
        }

        for (int dy = -2; dy <= 0; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos near = fluidPos.offset(dx, dy, dz);
                    if (near.equals(fluidPos)) continue;
                    BlockState nearState = worldMap.get(near);
                    if (nearState != null && !isAnyFluidSource(nearState)
                            && !RedstonePlacementRules.isCeilingDependent(nearState)) {
                        containment.add(near);
                    }
                }
            }
        }
        return containment;
    }

    private static boolean isAnyFluidSource(BlockState state) {
        return RedstonePlacementRules.isWaterSource(state) || RedstonePlacementRules.isLavaSource(state);
    }

    public static void tickStats() {
        if (!hasPlacement()) {
            cachedGizmos = List.of();
            return;
        }
        ticksSinceStats++;
        if (++gizmoTickCounter >= 10) {
            gizmoTickCounter = 0;
            refreshGizmoCache();
        }
        if ((statsDirty && ticksSinceStats >= 20) || ticksSinceStats >= 80) {
            recomputeStats();
        }
    }

    public static void recomputeStats() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (!hasPlacement() || level == null) return;

        int placed = 0;
        int wrong = 0;
        int minIncompleteY = Integer.MAX_VALUE;
        List<PlacedBlock> blocks = cachedWorldBlocks;
        boolean isNether = level.dimension().equals(Level.NETHER);

        for (int i = 0, n = blocks.size(); i < n; i++) {
            PlacedBlock pb = blocks.get(i);
            if (!level.isLoaded(pb.worldPos())) continue;
            BlockState expected = pb.expectedState();
            BlockState actual = level.getBlockState(pb.worldPos());
            boolean correct;
            if (isNether && RedstonePlacementRules.isWaterSource(expected)) {
                correct = true;
            } else if (isNether && RedstonePlacementRules.isWaterloggedExpected(expected)) {
                correct = RedstonePlacementRules.isDryBlockCorrect(actual, expected);
            } else {
                correct = isBlockSatisfied(level, pb.worldPos(), actual, expected);
            }
            if (correct) {
                placed++;
            } else {
                int by = pb.worldPos().getY();
                if (by < minIncompleteY) minIncompleteY = by;
                if (!actual.canBeReplaced()
                        && !RedstonePlacementRules.needsWaterlogging(level, pb.worldPos(), actual, expected)
                        && !RedstonePlacementRules.needsRightClickConfig(actual, expected)
                        && !RedstonePlacementRules.needsSecondSlab(actual, expected)) {
                    wrong++;
                }
            }
        }
        placedCount = placed;
        wrongCount = wrong;
        totalCount = blocks.size();
        lowestIncompleteLayerY = minIncompleteY;
        statsDirty = false;
        ticksSinceStats = 0;
        MaterialTracker.invalidateCache();
        refreshGizmoCache();
    }

    private static void refreshGizmoCache() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (!hasPlacement() || level == null || mc.player == null) {
            cachedGizmos = List.of();
            return;
        }

        Vec3 eye = mc.player.getEyePosition();
        int maxRenderY = SleekConfig.get().layerByLayer
                ? HumanPlacer.getActiveLayerYOrDefault(lowestIncompleteLayerY)
                : Integer.MAX_VALUE;
        record RenderBlock(BlockPos pos, double distSq, GizmoKind kind) {}
        List<RenderBlock> toRender = new ArrayList<>();

        forEachBlockNear(eye, 18.0, pb -> {
            BlockPos worldPos = pb.worldPos();
            if (worldPos.getY() > maxRenderY) return;
            double dSq = eye.distanceToSqr(worldPos.getX() + 0.5, worldPos.getY() + 0.5, worldPos.getZ() + 0.5);
            if (dSq > 18.0 * 18.0) return;

            BlockState actual = level.getBlockState(worldPos);
            BlockState expected = pb.expectedState();
            if (level.dimension().equals(Level.NETHER)) {
                if (RedstonePlacementRules.isWaterSource(expected)) return;
                if (RedstonePlacementRules.isWaterloggedExpected(expected)
                        && RedstonePlacementRules.isDryBlockCorrect(actual, expected)) return;
            }
            if (isBlockSatisfied(level, worldPos, actual, expected)) return;
            GizmoKind kind;
            if (RedstonePlacementRules.isLavaSource(expected)) {
                kind = GizmoKind.LAVA;
            } else if (RedstonePlacementRules.isWaterSource(expected)
                    || RedstonePlacementRules.needsWaterlogging(level, worldPos, actual, expected)) {
                kind = GizmoKind.WATER;
            } else if (!actual.canBeReplaced()
                    && !RedstonePlacementRules.needsRightClickConfig(actual, expected)
                    && !RedstonePlacementRules.needsSecondSlab(actual, expected)) {
                kind = GizmoKind.WRONG;
            } else {
                kind = GizmoKind.MISSING;
            }
            toRender.add(new RenderBlock(worldPos, dSq, kind));
        });

        toRender.sort(Comparator.comparingDouble(RenderBlock::distSq));
        int limit = Math.min(120, toRender.size());
        List<GizmoBlock> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            RenderBlock rb = toRender.get(i);
            out.add(new GizmoBlock(rb.pos(), rb.kind()));
        }
        cachedGizmos = out;

        List<TowerOutline> towers = new ArrayList<>();
        for (BlockPos base : ScaffoldController.getPlacedTowerBases()) {
            if (mc.player.blockPosition().distSqr(base) > 48 * 48) continue;
            if (!level.getBlockState(base).is(Blocks.SCAFFOLDING)) continue;
            int topY = base.getY();
            while (topY < base.getY() + 20 && level.getBlockState(new BlockPos(base.getX(), topY, base.getZ())).is(Blocks.SCAFFOLDING)) {
                topY++;
            }
            towers.add(new TowerOutline(base, Math.max(base.getY() + 1, topY)));
        }
        cachedTowerOutlines = towers;
    }

    public static void recordPlacementEcho(BlockPos worldPos, BlockState placedState) {
        if (worldPos == null || !SleekConfig.get().diegetic3dFx) return;
        Minecraft mc = Minecraft.getInstance();
        int col = SleekTheme.deriveChameleonAccent(placedState, mc.level, worldPos, 0xFF34D399);
        long now = System.nanoTime();
        BlockPos imm = worldPos.immutable();
        placementEchoes.add(new PlacementEcho(imm, now, col, false));
        lastEchoPos = imm;
        lastEchoNanos = now;
        lastEchoColor = col;
        while (placementEchoes.size() > 14) {
            placementEchoes.remove(0);
        }
    }

    public static void recordBreakEcho(BlockPos worldPos, BlockState brokenState) {
        if (worldPos == null || !SleekConfig.get().diegetic3dFx) return;
        Minecraft mc = Minecraft.getInstance();
        int col = brokenState != null && !brokenState.isAir()
                ? SleekTheme.lerpColor(SleekTheme.deriveChameleonAccent(brokenState, mc.level, worldPos, 0xFFF59E0B), 0xFFF59E0B, 0.55f)
                : 0xFFF59E0B;
        long now = System.nanoTime();
        BlockPos imm = worldPos.immutable();
        placementEchoes.add(new PlacementEcho(imm, now, col, true));
        lastEchoPos = imm;
        lastEchoNanos = now;
        lastEchoColor = col;
        while (placementEchoes.size() > 14) {
            placementEchoes.remove(0);
        }
    }

    public static BlockPos getLastEchoPos() {
        return lastEchoPos;
    }

    public static int getLastEchoColor() {
        return lastEchoColor;
    }

    public static float getLastEchoAgeSec() {
        if (lastEchoPos == null || lastEchoNanos <= 0L) return 999f;
        return Math.max(0f, (System.nanoTime() - lastEchoNanos) / 1_000_000_000.0f);
    }

    public static void emitGizmos() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) return;

        boolean fxEnabled = SleekConfig.get().diegetic3dFx;
        long nowNanos = System.nanoTime();
        double timeSec = nowNanos / 1_000_000_000.0;

        try {
            for (BlockPos chestPos : SurvivalSupplyManager.getTaggedChests()) {
                double distSq = mc.player.blockPosition().distSqr(chestPos);
                if (distSq <= 32 * 32) {
                    Gizmos.cuboid(chestPos, 0.012f, STYLE_CHEST);
                    if (fxEnabled && distSq <= 22 * 22 && (hasPlacement() || SurvivalSupplyManager.isBusy())) {
                        SurvivalSupplyManager.ChestTagInfo tag = SurvivalSupplyManager.getChestTagInfo(level, mc.player, chestPos);
                        if (tag != null) {
                            double bob = Math.sin(timeSec * 2.4 + chestPos.getX() * 0.7 + chestPos.getZ() * 0.4) * 0.03;
                            // Slight alternating horizontal stagger prevents stacked chests from colliding tags
                            int parity = (chestPos.getX() + chestPos.getY() + chestPos.getZ()) & 1;
                            double armOffsetX = (parity == 0 ? 0.16 : -0.16);
                            Vec3 anchorBase = Vec3.atCenterOf(chestPos).add(0.0, 0.50, 0.0);
                            Vec3 elbow = anchorBase.add(0.0, tag.activeTarget() ? 0.44 : 0.34, 0.0);
                            Vec3 tagBase = elbow.add(armOffsetX, (tag.activeTarget() ? 0.34 : 0.28) + bob, 0.0);

                            int lineCol = SleekTheme.withAlpha(tag.color(), tag.activeTarget() ? 0.90f : 0.56f);
                            float width = tag.activeTarget() ? 2.2f : 1.4f;
                            Gizmos.line(anchorBase, elbow, lineCol, width);
                            Gizmos.line(elbow, tagBase.add(0.0, -0.09, 0.0), lineCol, width);
                            if (tag.activeTarget()) {
                                float activePulse = 0.5f + 0.5f * (float) Math.sin(timeSec * 5.0);
                                Gizmos.cuboid(chestPos, 0.036f + activePulse * 0.035f,
                                        GizmoStyle.stroke(SleekTheme.withAlpha(tag.color(), 0.75f), 2.0f));
                            }
                            Gizmos.billboardText(tag.label(), tagBase,
                                    TextGizmo.Style.forColorAndCentered(tag.color()).withScale(tag.activeTarget() ? 0.135f : 0.105f))
                                    .setAlwaysOnTop();
                        }
                    }
                }
            }

            for (BlockPos waterPos : SurvivalSupplyManager.getTaggedWaterSources()) {
                if (mc.player.blockPosition().distSqr(waterPos) <= 48 * 48) {
                    Gizmos.cuboid(waterPos, 0.012f, STYLE_WATER_TAG);
                }
            }

            // 3D Placement Impact Echoes (expanding cyan/material ripple) & Break Dissolve Echoes (contracting amber ring)
            if (fxEnabled && !placementEchoes.isEmpty()) {
                for (int i = placementEchoes.size() - 1; i >= 0; i--) {
                    PlacementEcho echo = placementEchoes.get(i);
                    float duration = echo.isBreak() ? 420_000_000.0f : 580_000_000.0f;
                    float t = (nowNanos - echo.createdNanos()) / duration;
                    if (t >= 1.0f || t < 0f) {
                        placementEchoes.remove(i);
                        continue;
                    }
                    float eased = SleekTheme.easeOutCubic(t);
                    float fade = (1.0f - t) * (1.0f - t);
                    if (echo.isBreak()) {
                        float inflate = 0.18f * (1.0f - eased) + 0.01f;
                        int strokeCol = SleekTheme.withAlpha(echo.accentColor(), fade * 0.88f);
                        int fillCol = SleekTheme.withAlpha(echo.accentColor(), fade * 0.20f);
                        Gizmos.cuboid(echo.pos(), inflate, GizmoStyle.strokeAndFill(strokeCol, 1.8f, fillCol));
                        Vec3 c = Vec3.atCenterOf(echo.pos());
                        double span = 0.14 + eased * 0.36;
                        int sparkCol = SleekTheme.withAlpha(0xFFFDE68A, fade * 0.72f);
                        Gizmos.line(c.add(-span * 0.4, 0, 0), c.add(span * 0.4, 0, 0), sparkCol, 1.4f);
                        Gizmos.line(c.add(0, -span * 0.4, 0), c.add(0, span * 0.4, 0), sparkCol, 1.4f);
                    } else {
                        float inflate = 0.015f + eased * 0.24f;
                        int strokeCol = SleekTheme.withAlpha(echo.accentColor(), fade * 0.92f);
                        int fillCol = SleekTheme.withAlpha(echo.accentColor(), fade * 0.24f);
                        Gizmos.cuboid(echo.pos(), inflate, GizmoStyle.strokeAndFill(strokeCol, 2.0f * (1f - t * 0.5f), fillCol));
                        Vec3 c = Vec3.atCenterOf(echo.pos());
                        Gizmos.line(c.add(0, 0.45, 0), c.add(0, 0.45 + eased * 0.55, 0),
                                SleekTheme.withAlpha(0xFFFFFFFF, fade * 0.65f), 1.6f);
                    }
                }
            }

            AutoDigController.emitQuarryGizmos(level);
            DigSessionRecorder.emitGizmos(level);

            if (!hasPlacement() || !hologramVisible) return;

            int rw = activeBlueprint.rotatedWidth(rotation);
            int rh = activeBlueprint.height();
            int rl = activeBlueprint.rotatedLength(rotation);

            AABB bounds = new AABB(
                    origin.getX(), origin.getY(), origin.getZ(),
                    origin.getX() + rw, origin.getY() + rh, origin.getZ() + rl
            );
            Gizmos.cuboid(bounds, STYLE_BOUNDS);

            for (TowerOutline t : cachedTowerOutlines) {
                BlockPos base = t.base();
                AABB towerBox = new AABB(base.getX(), base.getY(), base.getZ(), base.getX() + 1, t.topY(), base.getZ() + 1);
                Gizmos.cuboid(towerBox, STYLE_TOWER);
            }
            if (ScaffoldController.hasActiveTower() && ScaffoldController.getTowerBase() != null) {
                BlockPos base = ScaffoldController.getTowerBase();
                int topY = Math.max(base.getY() + 1, ScaffoldController.getTargetStandY());
                AABB towerBox = new AABB(base.getX(), base.getY(), base.getZ(), base.getX() + 1, topY, base.getZ() + 1);
                Gizmos.cuboid(towerBox, STYLE_TOWER_ACTIVE);
            }

            boolean digActive = AutoDigController.isRunning();
            BlockPos activeTarget = digActive ? AutoDigController.getCurrentTargetPos() : HumanPlacer.getCurrentTargetPos();
            List<GizmoBlock> gizmos = cachedGizmos;
            for (int i = 0, n = gizmos.size(); i < n; i++) {
                GizmoBlock rb = gizmos.get(i);
                if (rb.pos().equals(activeTarget)) {
                    Gizmos.cuboid(rb.pos(), 0.015f, STYLE_TARGET);
                } else if (rb.kind() == GizmoKind.LAVA) {
                    Gizmos.cuboid(rb.pos(), 0.01f, STYLE_LAVA);
                } else if (rb.kind() == GizmoKind.WATER) {
                    Gizmos.cuboid(rb.pos(), 0.01f, STYLE_WATER);
                } else if (rb.kind() == GizmoKind.WRONG) {
                    Gizmos.cuboid(rb.pos(), 0.01f, STYLE_WRONG);
                } else {
                    Gizmos.cuboid(rb.pos(), 0.005f, STYLE_MISSING);
                }
            }

            // Thought-Path Preview: chameleon-matched energy thread & ghost frames linking next upcoming blocks
            if (fxEnabled && activeTarget != null && (HumanPlacer.isRunning() || digActive)) {
                List<BlockPos> chain = digActive ? AutoDigController.getThoughtPathTargets() : HumanPlacer.getThoughtPathTargets();
                if (!chain.isEmpty()) {
                    BlockState rootState = digActive ? level.getBlockState(activeTarget) : HumanPlacer.getCurrentTargetState();
                    int baseCol = SleekTheme.deriveChameleonAccent(rootState, level, activeTarget, digActive ? 0xFFF59E0B : 0xFF38BDF8);
                    int threadCol = SleekTheme.lerpColor(0xFF34D399, baseCol, 0.45f);
                    Vec3 prevPt = Vec3.atCenterOf(activeTarget);
                    for (int i = 0; i < chain.size(); i++) {
                        BlockPos nxt = chain.get(i);
                        float stepFade = 0.70f - i * 0.18f;
                        int boxCol = SleekTheme.withAlpha(baseCol, stepFade);
                        int fillCol = SleekTheme.withAlpha(baseCol, stepFade * 0.16f);
                        Gizmos.cuboid(nxt, 0.008f, GizmoStyle.strokeAndFill(boxCol, 1.5f, fillCol));
                        Vec3 nxtPt = Vec3.atCenterOf(nxt);
                        Gizmos.line(prevPt, nxtPt, SleekTheme.withAlpha(threadCol, stepFade * 0.88f), 1.8f);
                        prevPt = nxtPt;
                    }
                }
            }
        } catch (IllegalStateException ignored) {
        }
    }
}