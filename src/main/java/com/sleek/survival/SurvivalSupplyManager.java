package com.sleek.survival;

import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import com.sleek.config.SleekConfig;
import com.sleek.config.SleekSessionStore;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
import com.sleek.conformance.StationaryGate;
import com.sleek.human.GuiCursorMotion;
import com.sleek.human.HumanHotbarController;
import com.sleek.human.HumanLookController;
import com.sleek.human.HumanNavigator;
import com.sleek.human.HumanPlacer;
import com.sleek.human.HumanRhythmEngine;
import com.sleek.human.RedstonePlacementRules;
import com.sleek.human.XpBottleRepairController;
import com.sleek.human.core.QuarryPlannerMath;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

public final class SurvivalSupplyManager {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final double REACH = 4.25;
    private static final double EYE_HEIGHT = 1.62;
    private static final Item[] SAFE_TEMP_SOLID_ITEMS = {
            Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.MOSSY_COBBLESTONE,
            Items.STONE, Items.SMOOTH_STONE, Items.DEEPSLATE, Items.STONE_BRICKS,
            Items.NETHERRACK, Items.TUFF, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
            Items.BLACKSTONE, Items.BASALT, Items.SANDSTONE, Items.RED_SANDSTONE,
            Items.NETHER_BRICKS, Items.END_STONE, Items.TERRACOTTA,
            Items.DIRT, Items.COARSE_DIRT, Items.ROOTED_DIRT, Items.MOSS_BLOCK, Items.MUD,
            Items.OAK_PLANKS, Items.SPRUCE_PLANKS, Items.BIRCH_PLANKS, Items.JUNGLE_PLANKS,
            Items.ACACIA_PLANKS, Items.DARK_OAK_PLANKS, Items.MANGROVE_PLANKS,
            Items.CHERRY_PLANKS, Items.BAMBOO_PLANKS
    };

    public enum Phase {
        IDLE,
        SORTING_HOTBAR,
        EATING,
        WALK_TO_CHEST,
        OPEN_CHEST,
        LOOT_CHEST,
        CLOSE_CHEST,
        WALK_TO_WATER,
        SCOOP_REFILL_WATER
    }

    private enum ToolKind { PICKAXE, AXE, SHOVEL }
    private enum TripPurpose { BUILD_RESTOCK, DIG_LOGISTICS }

    private static final Map<ResourceKey<Level>, Set<BlockPos>> taggedChestsByDim = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Map<BlockPos, Map<Item, Integer>>> chestMemoryByDim = new HashMap<>();
    private static final Map<ResourceKey<Level>, Set<BlockPos>> taggedWaterSourcesByDim = new ConcurrentHashMap<>();
    private static final Set<BlockPos> checkedThisTrip = new HashSet<>();
    private static final Set<Item> withdrawnItemsThisTrip = new HashSet<>();
    private static final Set<Item> depositedItemsThisTrip = new HashSet<>();
    private static final Set<ToolKind> withdrawnToolsThisTrip = EnumSet.noneOf(ToolKind.class);
    private static final Map<BlockPos, Long> badChestUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> fullDumpChestsUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> badWaterSourceUntilTick = new HashMap<>();
    private static final Map<BlockPos, Long> chestRevisitCooldownUntil = new HashMap<>();
    private static final Map<BlockPos, Long> chestMemorySavedAtTick = new HashMap<>();
    private static final Set<Integer> lootBlockedDepositSlots = new HashSet<>();
    private static long lastChestMemoryPurgeTick = -400;
    private static long noExtraWaterChestRetryUntilTick = -400;
    private static long emptyRestockBackoffUntilTick = -400;
    private static long emptyDigLogisticsBackoffUntilTick = -400;
    private static long lastDigLogisticsAttemptTick = -400;
    private static TripPurpose tripPurpose = TripPurpose.BUILD_RESTOCK;
    private static boolean digTripWantsDump = false;
    private static int lastRestockLayerY = Integer.MAX_VALUE;
    private static int chestsOpenedThisTrip = 0;
    private static boolean tookAnythingFromCurrentChest = false;
    private static boolean lastRestockBlockedByFullBag = false;
    private static int passiveMenuContainerId = -1;
    private static BlockPos passiveOpenChestPos = null;
    private static boolean passiveChestMemoryDirty = false;
    private static int cursorSwapPlayerMenuSlot = -1;
    private static int cursorSwapChestMenuSlot = -1;

    private static Phase phase = Phase.IDLE;
    private static BlockPos targetChest = null;
    private static BlockPos standSpot = null;
    private static int phaseTicks = 0;
    private static int actionCooldown = 0;
    private static boolean chestMisclickDoneThisTrip = false;
    private static int lastClickedMenuSlot = -1;
    private static Item lastClickedMenuItem = Items.AIR;
    private static int sameItemClickStreak = 0;
    private static final Set<BlockPos> sessionMemorizedChests = new HashSet<>();
    private static boolean sortAbortedCheck = false;
    private static boolean sortWasIntentionalAbort = false;
    private static boolean pendingPickupAll = false;
    private static int pickupAllSlot = -1;
    private static int tidyBagFromSlot = -1;
    private static int tidyBagToSlot = -1;
    private static int tidyStage = 0;
    private static boolean useManualPickupSwap = false;
    private static int dragSlipEmptySlot = -1;
    private static boolean chestTamperingDetected = false;
    private static int settleTicks = 0;
    private static boolean aimStarted = false;
    private static int chestOpenAttemptIndex = 0;
    private static float sessionDragSwapProb = RNG.nextBoolean() ? 0.78f : 0.22f;

    public static void resetSessionPersonality() {
        sessionDragSwapProb = RNG.nextBoolean() ? 0.78f : 0.22f;
    }
    private static int lootNoChangeTicks = 0;
    private static long lootPrevFingerprint = 0L;
    private static long cachedTagRefreshMs = 0L;
    private static final Map<BlockPos, ChestTagInfo> cachedChestTags = new HashMap<>();

    // Stationary hotbar sort state (0=open inv, 1=swap, 2=close inv, 3=select slot)
        private static int pendingSwapBagSlot = -1;
    private static int pendingSwapHotbarSlot = -1;
    private static int sortStage = 0;
    private static int mergeStage = 0;
    private static Item expectedSwappedInItem = null;
    private static Item displacedBySwapItem = null;
    private static final Map<Item, Long> bagSwapCooldownUntil = new HashMap<>();

    // Auto-eat state
    private static int eatingSlot = -1;
    private static int previousSlotBeforeEat = -1;
    private static boolean eatingLookAwayStarted = false;
    private static int eatingLookAwayTicks = 0;
    private static int eatDoneHoldTicks = 0;
    private static int eatFinishWaitTicks = 0;
    private static boolean eatFinishing = false;
    private static int jitteredEatThresholdNormal = -1;
    private static int jitteredEatThresholdHarsh = -1;

    // Infinite water refill state
    private static BlockPos targetWaterSource = null;
    private static int refillBucketSlot = -1;
    private static int waterBucketsBeforeRefill = 0;
    private static long lastWaterRefillAttemptTick = -200;

    private static long lastRestockAttemptTick = -200;
    private static long lastRestockNoPathTick = -400;
    private static BlockPos lastRestockNoPathPos = null;
    private static long localTick = 0;

    private SurvivalSupplyManager() {}

    private static Set<BlockPos> currentTaggedChests() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return Collections.emptySet();
        return taggedChestsByDim.computeIfAbsent(mc.level.dimension(), k -> new CopyOnWriteArraySet<>());
    }

    private static Map<BlockPos, Map<Item, Integer>> currentChestMemory() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return Collections.emptyMap();
        return chestMemoryByDim.computeIfAbsent(mc.level.dimension(), k -> new HashMap<>());
    }

    private static Set<BlockPos> currentTaggedWaterSources() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return Collections.emptySet();
        return taggedWaterSourcesByDim.computeIfAbsent(mc.level.dimension(), k -> new CopyOnWriteArraySet<>());
    }

    // ---------------- Tagged Water Source API ----------------

    public static Set<BlockPos> getTaggedWaterSources() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return Collections.emptySet();
        Set<BlockPos> set = taggedWaterSourcesByDim.get(mc.level.dimension());
        return set == null ? Collections.emptySet() : Collections.unmodifiableSet(set);
    }

    public static int getTaggedWaterCount() {
        return getTaggedWaterSources().size();
    }

    public static void clearTaggedWaterSources() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            taggedWaterSourcesByDim.clear();
            return;
        }
        taggedWaterSourcesByDim.remove(mc.level.dimension());
        SleekSessionStore.saveCurrentWorld();
    }

    public static int scanNearbyWaterSources(int radius) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) return 0;

        Set<BlockPos> tagged = currentTaggedWaterSources();
        BlockPos center = player.blockPosition();
        int added = 0;

        for (int dy = -8; dy <= 8; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dz * dz > radius * radius) continue;
                    BlockPos p = center.offset(dx, dy, dz);
                    if (!isInfiniteWaterSource(level, p)) continue;
                    if (isNearAnyPos(tagged, p, 4)) continue; // 1 clean tag per pool!
                    if (tagged.add(p.immutable())) {
                        added++;
                    }
                }
            }
        }
        mc.gui.hud.setOverlayMessage(
                Component.literal("§b[Sleek] " + tagged.size() + " water source(s) tagged (+" + added + " new)"),
                false
        );
        SleekSessionStore.saveCurrentWorld();
        return added;
    }

    public static boolean toggleLookedAtWaterSource() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) return false;

        Vec3 eye = player.getEyePosition();
        Vec3 rayEnd = eye.add(player.getViewVector(1.0f).scale(5.5));
        BlockHitResult hit = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player));
        if (hit.getType() != HitResult.Type.BLOCK) return false;

        BlockPos pos = hit.getBlockPos().immutable();
        if (!level.getBlockState(pos).is(Blocks.WATER) || !level.getFluidState(pos).isSource()) {
            return false;
        }

        Set<BlockPos> tagged = currentTaggedWaterSources();
        // If looking near an already-tagged water pool, untag it cleanly
        BlockPos existing = findNearPos(tagged, pos, 2);
        if (existing != null) {
            tagged.remove(existing);
            SleekSessionStore.saveCurrentWorld();
            mc.gui.hud.setOverlayMessage(Component.literal("§e[Sleek] Water source untagged"), false);
            return true;
        }

        tagged.add(pos);
        SleekSessionStore.saveCurrentWorld();
        boolean infinite = isInfiniteWaterSource(level, pos);
        mc.gui.hud.setOverlayMessage(
                Component.literal(infinite
                        ? "§b[Sleek] Infinite water source tagged!"
                        : "§e[Sleek] Water source tagged (2x2 recommended for infinite refill)"),
                false
        );
        return true;
    }

    private static boolean isNearAnyPos(Set<BlockPos> set, BlockPos target, int maxDist) {
        return findNearPos(set, target, maxDist) != null;
    }

    private static BlockPos findNearPos(Set<BlockPos> set, BlockPos target, int maxDist) {
        int maxSq = maxDist * maxDist;
        for (BlockPos p : set) {
            if (p.distSqr(target) <= maxSq) return p;
        }
        return null;
    }

    private static boolean isInfiniteWaterSource(ClientLevel level, BlockPos p) {
        if (BlueprintManager.isOccupiedByBlueprint(p)) return false;
        if (!level.getBlockState(p).is(Blocks.WATER) || !level.getFluidState(p).isSource()) return false;
        if (!level.getBlockState(p.above()).isAir()) return false;
        BlockState below = level.getBlockState(p.below());
        if (below.canBeReplaced() && !level.getFluidState(p.below()).isSource()) return false;
        int adjSources = 0;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos nb = p.relative(d);
            if (!BlueprintManager.isOccupiedByBlueprint(nb)
                    && level.getBlockState(nb).is(Blocks.WATER)
                    && level.getFluidState(nb).isSource()) {
                adjSources++;
            }
        }
        return adjSources >= 2;
    }

    // ---------------- Supply Chest Tagging API ----------------

    public static boolean isTaggedChestBlock(ClientLevel level, BlockPos pos) {
        if (level == null || pos == null) return false;
        Set<BlockPos> set = taggedChestsByDim.get(level.dimension());
        if (set == null || set.isEmpty()) return false;
        BlockState st = level.getBlockState(pos);
        return isSupplyContainer(st) && set.contains(canonicalChestPos(level, pos, st));
    }

    public static boolean isHotbarSwapOnCooldown(Item item) {
        return item != null && localTick < bagSwapCooldownUntil.getOrDefault(item, 0L);
    }

    public static boolean hasAnyActiveLayerShortage(LocalPlayer player, ClientLevel level, int minScaffNeeded) {
        if (player == null || level == null) return false;
        Inventory inv = player.getInventory();
        for (Item item : BlueprintManager.getActiveLayerItems(player, level)) {
            if (item == Items.WATER_BUCKET) {
                if (!hasSpendableWaterBucket(player, level)) return true;
            } else if (!hasItemInInventory(inv, item)) {
                return true;
            }
        }
        return SleekConfig.get().useBambooScaffolding
                && minScaffNeeded > 0
                && countItemInInventory(inv, Items.SCAFFOLDING) < minScaffNeeded;
    }

    /**
     * Called by HumanPlacer whenever a blueprint block is placed, broken, or configured so
     * restock backoff clears immediately once building resumes.
     */
    public static void notifyBuildProgress() {
        emptyRestockBackoffUntilTick = -400;
        chestRevisitCooldownUntil.clear();
        lastRestockNoPathPos = null;
    }

    /**
     * True when the active building layer lacks an item (or spendable water / essential tools) AND
     * at least one reachable/unblocked supply chest is off cooldown and either unchecked or known to hold it.
     */
    public static boolean hasActionableActiveLayerRestock(LocalPlayer player, ClientLevel level) {
        if (player == null || level == null || !SleekConfig.get().autoRestockChests) return false;
        if (localTick < emptyRestockBackoffUntilTick || localTick - lastRestockAttemptTick < 80) return false;
        Set<BlockPos> tagged = currentTaggedChests();
        if (tagged.isEmpty()) return false;

        Inventory inv = player.getInventory();
        Map<Item, Integer> needed = buildShoppingList(player, false);
        Set<ToolKind> missingTools = player.hasInfiniteMaterials() ? EnumSet.noneOf(ToolKind.class) : getMissingUtilityTools(inv);
        if (needed.isEmpty() && missingTools.isEmpty()) return false;

        boolean hasRoomOrSwap = countEmptyBagSlots(inv) >= 1
                || canTopUpAnyItem(inv, needed, false)
                || canSwapForAnyNeeded(inv, level, player, needed, false, !missingTools.isEmpty());
        if (!hasRoomOrSwap) return false;

        Map<BlockPos, Map<Item, Integer>> mem = currentChestMemory();
        for (BlockPos chestPos : tagged) {
            if (localTick < badChestUntilTick.getOrDefault(chestPos, 0L)) continue;
            if (localTick < chestRevisitCooldownUntil.getOrDefault(chestPos, 0L)) continue;
            if (level.isLoaded(chestPos)
                    && (!isSupplyContainer(level.getBlockState(chestPos)) || isContainerInteractBlocked(level, chestPos))) {
                continue;
            }
            Map<Item, Integer> contents = mem.get(chestPos);
            if (contents == null) return true;
            if (containsAnyNeeded(contents, needed, false, missingTools)) return true;
        }
        return false;
    }

    public static Set<BlockPos> getTaggedChests() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return Collections.emptySet();
        Set<BlockPos> set = taggedChestsByDim.get(mc.level.dimension());
        return set == null ? Collections.emptySet() : Collections.unmodifiableSet(set);
    }

    public static int getTaggedCount() {
        return getTaggedChests().size();
    }

    public static boolean wasRestockBlockedByFullBag() {
        return lastRestockBlockedByFullBag;
    }

    public static void clearTaggedChests() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            clearAllDimensions();
            return;
        }
        ResourceKey<Level> dim = mc.level.dimension();
        taggedChestsByDim.remove(dim);
        chestMemoryByDim.remove(dim);
        checkedThisTrip.clear();
        withdrawnItemsThisTrip.clear();
        depositedItemsThisTrip.clear();
        withdrawnToolsThisTrip.clear();
        badChestUntilTick.clear();
        fullDumpChestsUntilTick.clear();
        chestRevisitCooldownUntil.clear();
        chestMemorySavedAtTick.clear();
        lootBlockedDepositSlots.clear();
        noExtraWaterChestRetryUntilTick = -400;
        emptyRestockBackoffUntilTick = -400;
        emptyDigLogisticsBackoffUntilTick = -400;
        lastDigLogisticsAttemptTick = -400;
        tripPurpose = TripPurpose.BUILD_RESTOCK;
        digTripWantsDump = false;
        chestsOpenedThisTrip = 0;
        SleekSessionStore.saveCurrentWorld();
    }

    public static Map<ResourceKey<Level>, Set<BlockPos>> exportTaggedChestsByDim() {
        return taggedChestsByDim;
    }

    public static Map<ResourceKey<Level>, Set<BlockPos>> exportTaggedWaterByDim() {
        return taggedWaterSourcesByDim;
    }

    public static Map<ResourceKey<Level>, Map<BlockPos, Map<Item, Integer>>> exportChestMemoryByDim() {
        return chestMemoryByDim;
    }

    public static void importSavedChestMemory(Map<ResourceKey<Level>, Map<BlockPos, Map<Item, Integer>>> savedMemory) {
        if (savedMemory == null) return;
        for (var dimEntry : savedMemory.entrySet()) {
            Map<BlockPos, Map<Item, Integer>> dst = chestMemoryByDim.computeIfAbsent(dimEntry.getKey(), k -> new HashMap<>());
            for (var chestEntry : dimEntry.getValue().entrySet()) {
                dst.put(chestEntry.getKey().immutable(), new HashMap<>(chestEntry.getValue()));
                chestMemorySavedAtTick.put(chestEntry.getKey().immutable(), localTick);
            }
        }
    }

    public static boolean isWaterRefillOnCooldown() {
        return localTick - lastWaterRefillAttemptTick < 25;
    }

    public static boolean hasAllTaggedWaterBlacklisted() {
        Set<BlockPos> tagged = currentTaggedWaterSources();
        if (tagged.isEmpty()) return true;
        for (BlockPos p : tagged) {
            Long until = badWaterSourceUntilTick.get(p);
            if (until == null || localTick >= until) {
                return false;
            }
        }
        return true;
    }

    public static void clearWaterRefillBackoff() {
        badWaterSourceUntilTick.clear();
        lastWaterRefillAttemptTick = -400;
    }

    public static void importSavedTags(Map<ResourceKey<Level>, Set<BlockPos>> savedChests,
                                       Map<ResourceKey<Level>, Set<BlockPos>> savedWater) {
        if (savedChests != null) {
            for (var e : savedChests.entrySet()) {
                taggedChestsByDim.computeIfAbsent(e.getKey(), k -> new CopyOnWriteArraySet<>()).addAll(e.getValue());
            }
        }
        if (savedWater != null) {
            for (var e : savedWater.entrySet()) {
                taggedWaterSourcesByDim.computeIfAbsent(e.getKey(), k -> new CopyOnWriteArraySet<>()).addAll(e.getValue());
            }
        }
    }

    public static void clearAllDimensions() {
        taggedChestsByDim.clear();
        chestMemoryByDim.clear();
        taggedWaterSourcesByDim.clear();
        checkedThisTrip.clear();
        withdrawnItemsThisTrip.clear();
        depositedItemsThisTrip.clear();
        withdrawnToolsThisTrip.clear();
        badChestUntilTick.clear();
        fullDumpChestsUntilTick.clear();
        badWaterSourceUntilTick.clear();
        chestRevisitCooldownUntil.clear();
        chestMemorySavedAtTick.clear();
        sessionMemorizedChests.clear();
        lastClickedMenuItem = Items.AIR;
        sameItemClickStreak = 0;
        lootBlockedDepositSlots.clear();
        noExtraWaterChestRetryUntilTick = -400;
        emptyRestockBackoffUntilTick = -400;
        emptyDigLogisticsBackoffUntilTick = -400;
        lastDigLogisticsAttemptTick = -400;
        tripPurpose = TripPurpose.BUILD_RESTOCK;
        digTripWantsDump = false;
        lastRestockLayerY = Integer.MAX_VALUE;
        chestsOpenedThisTrip = 0;
        tookAnythingFromCurrentChest = false;
        cachedTagRefreshMs = 0L;
        cachedChestTags.clear();
        bagSwapCooldownUntil.clear();
        stop(Minecraft.getInstance());
    }

    public static int scanNearbyChests(int radius) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) return 0;

        Set<BlockPos> taggedChests = currentTaggedChests();
        Map<BlockPos, Map<Item, Integer>> chestMemory = currentChestMemory();
        BlockPos center = player.blockPosition();
        int added = 0;

        for (int dy = -8; dy <= 8; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dz * dz > radius * radius) continue;
                    BlockPos p = center.offset(dx, dy, dz);
                    if (BlueprintManager.isOccupiedByBlueprint(p)) continue;
                    BlockState st = level.getBlockState(p);
                    if (!isSupplyContainer(st)) continue;

                    BlockPos partner = getDoubleChestPartner(level, p);
                    if (partner != null && BlueprintManager.isOccupiedByBlueprint(partner)) continue;

                    BlockPos canonical = canonicalChestPos(level, p, st).immutable();
                    if (partner != null) {
                        BlockPos alias = canonical.equals(p) ? partner : p;
                        taggedChests.remove(alias);
                        chestMemory.remove(alias);
                        badChestUntilTick.remove(alias);
                    }
                    if (taggedChests.add(canonical)) {
                        added++;
                    }
                }
            }
        }
        mc.gui.hud.setOverlayMessage(
                Component.literal("§b[Sleek] " + taggedChests.size() + " supply chest(s) tagged (+" + added + " new)"),
                false
        );
        SleekSessionStore.saveCurrentWorld();
        return added;
    }

    public static boolean toggleLookedAtChest() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) return false;

        BlockPos pos = null;
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            pos = bhr.getBlockPos();
        }
        if (pos == null || !isSupplyContainer(level.getBlockState(pos))) {
            // Passthrough for ItemFrames / entities mounted in front of chest faces
            Vec3 eye = player.getEyePosition();
            Vec3 rayEnd = eye.add(player.getViewVector(1.0f).scale(5.5));
            BlockHitResult clip = level.clip(new ClipContext(eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            if (clip.getType() == HitResult.Type.BLOCK) {
                pos = clip.getBlockPos();
            }
        }
        if (pos == null) return false;
        BlockState st = level.getBlockState(pos);
        if (!isSupplyContainer(st)) return false;

        Set<BlockPos> taggedChests = currentTaggedChests();
        Map<BlockPos, Map<Item, Integer>> chestMemory = currentChestMemory();
        BlockPos canonical = canonicalChestPos(level, pos, st).immutable();
        BlockPos partner = getDoubleChestPartner(level, pos);
        BlockPos alias = partner != null ? (canonical.equals(pos) ? partner : pos) : null;
        boolean added;
        if (taggedChests.contains(canonical) || (alias != null && taggedChests.contains(alias))) {
            taggedChests.remove(canonical);
            chestMemory.remove(canonical);
            badChestUntilTick.remove(canonical);
            if (alias != null) {
                taggedChests.remove(alias);
                chestMemory.remove(alias);
                badChestUntilTick.remove(alias);
            }
            added = false;
        } else {
            if (alias != null) {
                taggedChests.remove(alias);
                chestMemory.remove(alias);
            }
            taggedChests.add(canonical);
            badChestUntilTick.remove(canonical);
            added = true;
        }
        mc.gui.hud.setOverlayMessage(
                Component.literal(added ? "§a[Sleek] Supply chest tagged!" : "§e[Sleek] Supply chest untagged"),
                false
        );
        SleekSessionStore.saveCurrentWorld();
        return true;
    }

    // ---------------- State & Stationary Inventory API ----------------

    public static boolean isBusy() {
        return phase != Phase.IDLE;
    }

    public static String getStatusText() {
        return switch (phase) {
            case SORTING_HOTBAR -> "SORTING HOTBAR";
            case EATING -> "EATING FOOD";
            case WALK_TO_CHEST -> "WALK TO CHEST";
            case OPEN_CHEST -> "OPENING CHEST";
            case LOOT_CHEST, CLOSE_CHEST -> tripPurpose == TripPurpose.DIG_LOGISTICS ? "DUMPING ITEMS" : "RESTOCKING";
            case WALK_TO_WATER -> "WALK TO WATER";
            case SCOOP_REFILL_WATER -> "REFILLING BUCKET";
            case IDLE -> "IDLE";
        };
    }

    public static boolean consumeChestTamperingAlert() {
        if (!chestTamperingDetected) return false;
        chestTamperingDetected = false;
        return true;
    }

    public static void stop(Minecraft mc) {
        stop(mc, true);
    }

    public static void stop(Minecraft mc, boolean closeContainer) {
        boolean wasActive = (phase != Phase.IDLE);
        if (wasActive && mc != null && mc.options != null) {
            if (phase == Phase.EATING) {
                mc.options.keyUse.setDown(false);
            }
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
        }
        if (closeContainer && wasActive && mc != null && mc.player != null
                && (mc.player.containerMenu != mc.player.inventoryMenu || mc.gui.screen() instanceof InventoryScreen)) {
            mc.player.closeContainer();
        }
        GuiCursorMotion.reset();
        boolean wasChestTrip = (phase == Phase.WALK_TO_CHEST || phase == Phase.OPEN_CHEST
                || phase == Phase.LOOT_CHEST || phase == Phase.CLOSE_CHEST);
        if (wasChestTrip) {
            if (tripPurpose == TripPurpose.DIG_LOGISTICS) {
                lastDigLogisticsAttemptTick = localTick;
                if (withdrawnItemsThisTrip.isEmpty() && withdrawnToolsThisTrip.isEmpty() && depositedItemsThisTrip.isEmpty()) {
                    emptyDigLogisticsBackoffUntilTick = localTick + 240;
                }
            } else {
                lastRestockAttemptTick = localTick;
                if (withdrawnItemsThisTrip.isEmpty() && withdrawnToolsThisTrip.isEmpty()) {
                    emptyRestockBackoffUntilTick = localTick + 240;
                }
            }
        }
        phase = Phase.IDLE;
        tripPurpose = TripPurpose.BUILD_RESTOCK;
        digTripWantsDump = false;
        targetChest = null;
        standSpot = null;
        cursorSwapPlayerMenuSlot = -1;
        cursorSwapChestMenuSlot = -1;
        chestOpenAttemptIndex = 0;
        tookAnythingFromCurrentChest = false;
        lootNoChangeTicks = 0;
        lootPrevFingerprint = 0L;
        phaseTicks = 0;
        actionCooldown = 0;
        chestMisclickDoneThisTrip = false;
        lastClickedMenuSlot = -1;
        sortAbortedCheck = false;
        pendingPickupAll = false;
        pickupAllSlot = -1;
        tidyBagFromSlot = -1;
        tidyBagToSlot = -1;
        tidyStage = 0;
        useManualPickupSwap = false;
        dragSlipEmptySlot = -1;
        settleTicks = 0;
        aimStarted = false;
        pendingSwapBagSlot = -1;
        pendingSwapHotbarSlot = -1;
        sortStage = 0;
        mergeStage = 0;
        expectedSwappedInItem = null;
        displacedBySwapItem = null;
        eatingSlot = -1;
        eatingLookAwayStarted = false;
        eatingLookAwayTicks = 0;
        eatDoneHoldTicks = 0;
        eatFinishWaitTicks = 0;
        eatFinishing = false;
        targetWaterSource = null;
        refillBucketSlot = -1;
        HumanNavigator.stop(mc);
        HumanLookController.clear();
    }

    public static boolean hasItemInInventory(Inventory inv, Item item) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) return true;
        }
        return false;
    }

    public static int countItemInInventory(Inventory inv, Item item) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) total += st.getCount();
        }
        return total;
    }

    /**
     * Counts how many of {@code item} are currently remembered inside all marked supply storage
     * (chests, double chests, barrels, and shulker boxes) in the active dimension.
     */
    public static int countItemInMarkedStorage(Item item) {
        if (item == null || item == Items.AIR) return 0;
        Set<BlockPos> tagged = currentTaggedChests();
        if (tagged.isEmpty()) return 0;
        Map<BlockPos, Map<Item, Integer>> mem = currentChestMemory();
        int total = 0;
        for (BlockPos pos : tagged) {
            Map<Item, Integer> contents = mem.get(pos);
            if (contents != null) {
                total += contents.getOrDefault(item, 0);
            }
        }
        return total;
    }

    public static int getMarkedStorageCount() {
        return currentTaggedChests().size();
    }

    private static boolean canChestsSupplyExtraWater(ClientLevel level) {
        if (level == null || !SleekConfig.get().autoRestockChests) return false;
        Set<BlockPos> tagged = currentTaggedChests();
        if (tagged.isEmpty() || localTick < noExtraWaterChestRetryUntilTick) return false;
        Map<BlockPos, Map<Item, Integer>> mem = currentChestMemory();
        for (BlockPos pos : tagged) {
            if (localTick < badChestUntilTick.getOrDefault(pos, 0L)) continue;
            Map<Item, Integer> contents = mem.get(pos);
            if (contents == null) return true;
            if (contents.getOrDefault(Items.WATER_BUCKET, 0) > 0) return true;
            if (contents.getOrDefault(Items.BUCKET, 0) > 0) return true;
        }
        return false;
    }

    /**
     * When Water Bucket Clutch is enabled in Survival, reserves 1 filled Water Bucket strictly for
     * emergency fall clutching so building/waterlogging never consumes your last clutch bucket
     * (unless only 1 bucket exists and no refillable empty bucket or chest reserve can be obtained).
     */
    public static int getReservedClutchWaterBuckets(LocalPlayer player, ClientLevel level) {
        if (player == null || level == null) return 0;
        if (!SleekConfig.get().waterBucketClutch) return 0;
        if (player.getAbilities().invulnerable || level.dimension().equals(Level.NETHER)) return 0;
        Inventory inv = player.getInventory();
        int filled = countItemInInventory(inv, Items.WATER_BUCKET);
        if (filled == 1 && BlueprintManager.hasRemainingWaterWork(level)) {
            if (!hasItemInInventory(inv, Items.BUCKET) && !canChestsSupplyExtraWater(level)) {
                return 0;
            }
        }
        return 1;
    }

    public static boolean hasSpendableWaterBucket(LocalPlayer player, ClientLevel level) {
        if (player == null || level == null) return false;
        int filled = countItemInInventory(player.getInventory(), Items.WATER_BUCKET);
        return filled > getReservedClutchWaterBuckets(player, level);
    }

    private static int countHotbarItem(Inventory inv, Item item) {
        int count = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) count++;
        }
        return count;
    }

    /**
     * Picks a hotbar Water Bucket to pour while leaving the first hotbar Water Bucket slot untouched
     * for clutching when 2+ filled Water Buckets are on the hotbar (or triggers a 2nd-bucket bag swap
     * when a spare filled bucket sits in the main inventory).
     */
    public static int findSpendableHotbarWaterBucket(Inventory inv, boolean reserveClutchSlot) {
        int first = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.WATER_BUCKET)) {
                if (first < 0) {
                    first = i;
                    if (!reserveClutchSlot) return i;
                } else {
                    return i; // Prefer spending the 2nd hotbar water bucket so the 1st stays in the clutch slot!
                }
            }
        }
        if (first >= 0 && reserveClutchSlot
                && findMainBagItem(inv, Items.WATER_BUCKET) >= 9
                && !isHotbarSwapOnCooldown(Items.WATER_BUCKET)
                && pickSafeHotbarSlot(inv, false, Items.WATER_BUCKET) >= 0) {
            return -1;
        }
        return first;
    }

    public static int findHotbarItem(Inventory inv, Item item) {
        int selected = inv.getSelectedSlot();
        ItemStack held = inv.getItem(selected);
        if (!held.isEmpty() && held.is(item)) return selected;

        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) return i;
        }
        return -1;
    }

    /**
     * Stops the player completely still, waits a realistic human inventory pause,
     * swaps the exact needed item from main bag -> hotbar, then holds a short beat before resuming.
     */
    public static boolean hasEmptyHotbarSlot(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).isEmpty()) return true;
        }
        return false;
    }

    public static boolean tryStartBagSwap(Minecraft mc, Item item) {
        if (phase != Phase.IDLE) return false;
        LocalPlayer player = mc.player;
        if (player == null || mc.gameMode == null || player.containerMenu != player.inventoryMenu) return false;

        Inventory inv = player.getInventory();
        if (!hasEmptyHotbarSlot(inv) && localTick < bagSwapCooldownUntil.getOrDefault(item, 0L)) return false;
        boolean swapSecondWater = item == Items.WATER_BUCKET
                && mc.level != null
                && getReservedClutchWaterBuckets(player, mc.level) > 0
                && countHotbarItem(inv, Items.WATER_BUCKET) == 1
                && findMainBagItem(inv, Items.WATER_BUCKET) >= 9;
        if (findHotbarItem(inv, item) >= 0 && !swapSecondWater) return false;

        int bagSlot = (item == Items.BUCKET) ? findScoopableMainBagBucketSlot(inv) : findMainBagItem(inv, item);
        if (bagSlot < 9) return false;

        int targetHotbar = pickSafeHotbarSlot(inv, item == Items.SCAFFOLDING, item);
        if (targetHotbar < 0) return false;
        if (swapSecondWater && inv.getItem(targetHotbar).is(Items.WATER_BUCKET)) return false;

        // Come to a complete standstill before touching inventory!
        HumanNavigator.stop(mc);
        HumanLookController.clear();

        ItemStack displaced = inv.getItem(targetHotbar);
        expectedSwappedInItem = item;
        displacedBySwapItem = displaced.isEmpty() ? null : displaced.getItem();
        pendingSwapBagSlot = bagSlot;
        pendingSwapHotbarSlot = targetHotbar;
        sortStage = 0;
        phase = Phase.SORTING_HOTBAR;
        phaseTicks = 0;
        actionCooldown = HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 0.9, 2, 5); // Brief stop beat before hitting E to open inventory
        return true;
    }

    /**
     * Ensures the hotbar holds enough Bamboo Scaffolding (pulling a larger stack from the main bag
     * into the existing scaffolding slot or a safe hotbar slot when the hotbar stack runs low).
     */
    public static boolean tryStartScaffoldingRefill(Minecraft mc, int minDesired) {
        if (phase != Phase.IDLE) return false;
        if (localTick < bagSwapCooldownUntil.getOrDefault(Items.SCAFFOLDING, 0L)) return false;
        LocalPlayer player = mc.player;
        if (player == null || mc.gameMode == null || player.containerMenu != player.inventoryMenu) return false;

        Inventory inv = player.getInventory();
        int hotbarTotal = 0;
        int smallestHotbarSlot = -1;
        int smallestHotbarCount = Integer.MAX_VALUE;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.SCAFFOLDING)) {
                hotbarTotal += st.getCount();
                if (st.getCount() < smallestHotbarCount) {
                    smallestHotbarCount = st.getCount();
                    smallestHotbarSlot = i;
                }
            }
        }
        if (hotbarTotal >= minDesired) return false;

        int bestBagSlot = -1;
        int bestBagCount = 0;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.SCAFFOLDING) && st.getCount() > bestBagCount) {
                bestBagCount = st.getCount();
                bestBagSlot = i;
            }
        }
        if (bestBagSlot < 9) return false;

        int targetHotbar;
        if (smallestHotbarSlot >= 0 && (bestBagCount > smallestHotbarCount
                || (smallestHotbarCount < 64 && bestBagCount + smallestHotbarCount <= 64))) {
            targetHotbar = smallestHotbarSlot;
        } else if (smallestHotbarSlot < 0) {
            targetHotbar = pickSafeHotbarSlot(inv, true, Items.SCAFFOLDING);
        } else {
            // Pull a 2nd scaffolding stack ONLY into an empty or unused slot so we never ping-pong active build blocks!
            targetHotbar = pickEmptyOrUnusedHotbarSlot(inv, mc.level, player);
        }
        if (targetHotbar < 0) return false;

        HumanNavigator.stop(mc);
        HumanLookController.clear();

        ItemStack displaced = inv.getItem(targetHotbar);
        expectedSwappedInItem = Items.SCAFFOLDING;
        displacedBySwapItem = displaced.isEmpty() ? null : displaced.getItem();
        pendingSwapBagSlot = bestBagSlot;
        pendingSwapHotbarSlot = targetHotbar;
        sortStage = 0;
        phase = Phase.SORTING_HOTBAR;
        phaseTicks = 0;
        actionCooldown = HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 0.9, 2, 5);
        return true;
    }

    public static boolean tryStartAutoEat(Minecraft mc) {
        return tryStartAutoEat(mc, true);
    }

    public static boolean tryStartAutoEat(Minecraft mc, boolean allowChestRestock) {
        if (phase != Phase.IDLE || !SleekConfig.get().autoEat) return false;
        LocalPlayer player = mc.player;
        if (player == null || player.getAbilities().invulnerable) return false;

        int food = player.getFoodData().getFoodLevel();
        boolean harshEnv = mc.level != null && (mc.level.dimension().equals(Level.NETHER)
                || mc.level.getDifficulty() == net.minecraft.world.Difficulty.HARD);
        if (jitteredEatThresholdNormal < 0) {
            jitteredEatThresholdNormal = Math.clamp(15 + (int) Math.round(RNG.nextGaussian() * 0.9), 13, 16);
        }
        if (jitteredEatThresholdHarsh < 0) {
            jitteredEatThresholdHarsh = Math.clamp(17 + (int) Math.round(RNG.nextGaussian() * 0.7), 16, 18);
        }
        int foodThreshold = harshEnv ? jitteredEatThresholdHarsh : jitteredEatThresholdNormal;
        boolean lowFood = food <= foodThreshold || (food <= 17 && player.getHealth() < player.getMaxHealth() - 1.5f);
        if (!lowFood) return false;

        Inventory inv = player.getInventory();
        int hotbarFood = findHotbarFood(inv);
        if (hotbarFood < 0) {
            // If food is in main bag, stop completely still and pull it to hotbar first!
            Item bagFoodItem = findMainBagFoodItem(inv);
            if (bagFoodItem != null) {
                return tryStartBagSwap(mc, bagFoodItem);
            }
            // Out of food completely -> only walk to supply chests if caller says we're safely on ground
            return allowChestRestock && tryStartRestock(mc);
        }

        previousSlotBeforeEat = inv.getSelectedSlot();
        eatingSlot = hotbarFood;
        eatingLookAwayStarted = false;
        eatingLookAwayTicks = 0;
        eatDoneHoldTicks = 0;
        eatFinishWaitTicks = 0;
        eatFinishing = false;
        HumanHotbarController.stepTowardSlot(player, hotbarFood);
        actionCooldown = HumanRhythmEngine.exGaussianTicks(2.8, 0.8, 1.0, 2, 6);
        HumanNavigator.stop(mc);
        HumanLookController.clear();
        phase = Phase.EATING;
        phaseTicks = 0;
        return true;
    }

    /**
     * True when the player is hungry, has zero safe food in their entire inventory,
     * and has tagged chests available to restock food from (used to safely descend scaffolding first).
     */
    public static boolean needsFoodFromChest(Minecraft mc) {
        if (phase != Phase.IDLE || !SleekConfig.get().autoEat || !SleekConfig.get().autoRestockChests) return false;
        if (currentTaggedChests().isEmpty()) return false;
        LocalPlayer player = mc.player;
        if (player == null || player.getAbilities().invulnerable) return false;

        int food = player.getFoodData().getFoodLevel();
        boolean lowFood = food <= 15 || (food <= 17 && player.getHealth() < player.getMaxHealth() - 1.5f);
        if (!lowFood) return false;

        Inventory inv = player.getInventory();
        return findHotbarFood(inv) < 0 && findMainBagFoodItem(inv) == null;
    }

    /**
     * When holding an empty Bucket and the blueprint still needs water/waterlogging:
     * 1. First checks ALL tagged water sources (works at ANY distance via native long-range A*!).
     * 2. Falls back to scanning nearby (22b) for a regenerating infinite water source and auto-tags it
     *    so Sleek remembers its location forever even as you build far away!
     */
    private static int findScoopableHotbarBucketSlot(Inventory inv) {
        int emptyBag = countEmptyBagSlots(inv);
        int stacked = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.BUCKET)) {
                if (st.getCount() == 1) return i;
                if (stacked < 0 && emptyBag >= 1) stacked = i;
            }
        }
        return stacked;
    }

    private static int findScoopableMainBagBucketSlot(Inventory inv) {
        int emptyBag = countEmptyBagSlots(inv);
        int stacked = -1;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.BUCKET)) {
                if (st.getCount() == 1) return i;
                if (stacked < 0 && emptyBag >= 1) stacked = i;
            }
        }
        return stacked;
    }

    public static boolean tryStartWaterRefill(Minecraft mc) {
        if (phase != Phase.IDLE) return false;
        if (localTick - lastWaterRefillAttemptTick < 25) return false;

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || level.dimension().equals(Level.NETHER)) return false;

        Inventory inv = player.getInventory();
        int emptySlot = findScoopableHotbarBucketSlot(inv);
        if (emptySlot < 0) {
            if (findScoopableMainBagBucketSlot(inv) >= 9) {
                return tryStartBagSwap(mc, Items.BUCKET);
            }
            return false;
        }

        lastWaterRefillAttemptTick = localTick;
        BlockPos[] poolAndStand = findBestTaggedWaterSource(level, player);
        if (poolAndStand == null) {
            poolAndStand = findNearbyInfiniteWaterSource(level, player);
            if (poolAndStand != null) {
                // Auto-remember & persist this infinite water pool across relogs!
                Set<BlockPos> tagged = currentTaggedWaterSources();
                if (!isNearAnyPos(tagged, poolAndStand[0], 4)) {
                    tagged.add(poolAndStand[0].immutable());
                    SleekSessionStore.saveCurrentWorld();
                }
            }
        }
        if (poolAndStand == null) return false;

        targetWaterSource = poolAndStand[0];
        standSpot = poolAndStand[1];
        refillBucketSlot = emptySlot;
        waterBucketsBeforeRefill = countItemInInventory(inv, Items.WATER_BUCKET);
        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        if (!standSpot.equals(feetNow)) {
            if (!HumanNavigator.navigateToPrecise(level, player, standSpot)) {
                badWaterSourceUntilTick.put(targetWaterSource.immutable(), localTick + 220);
                stop(mc);
                return false;
            }
        }
        phase = Phase.WALK_TO_WATER;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        return true;
    }

    public static boolean tryStartRestock(Minecraft mc) {
        if (phase != Phase.IDLE || !SleekConfig.get().autoRestockChests) return false;
        if (currentTaggedChests().isEmpty()) return false;

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) return false;

        int activeLayerY = BlueprintManager.getActiveLayerY(player, level);
        if (activeLayerY != lastRestockLayerY) {
            lastRestockLayerY = activeLayerY;
            emptyRestockBackoffUntilTick = -400;
            chestRevisitCooldownUntil.clear();
            lastRestockNoPathPos = null;
        }
        if (localTick < emptyRestockBackoffUntilTick) return false;
        if (localTick - lastRestockAttemptTick < 80) return false;

        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        if (lastRestockNoPathPos != null && feetNow.distSqr(lastRestockNoPathPos) <= 2 && localTick - lastRestockNoPathTick < 80) {
            return false;
        }

        checkedThisTrip.clear();
        withdrawnItemsThisTrip.clear();
        depositedItemsThisTrip.clear();
        withdrawnToolsThisTrip.clear();
        lootBlockedDepositSlots.clear();
        tripPurpose = TripPurpose.BUILD_RESTOCK;
        digTripWantsDump = false;
        chestsOpenedThisTrip = 0;
        tookAnythingFromCurrentChest = false;
        MaterialTracker.invalidateCache();
        Inventory inv = player.getInventory();
        Map<Item, Integer> shoppingList = buildShoppingList(player, false);
        boolean wantsFood = needsFoodRestock(player);
        Set<ToolKind> missingTools = player.hasInfiniteMaterials() ? EnumSet.noneOf(ToolKind.class) : getMissingUtilityTools(inv);
        if (shoppingList.isEmpty() && !wantsFood && missingTools.isEmpty()) {
            lastRestockBlockedByFullBag = false;
            return false;
        }
        boolean hasRoomOrSwap = countEmptyBagSlots(inv) >= 1
                || canTopUpAnyItem(inv, shoppingList, wantsFood)
                || canSwapForAnyNeeded(inv, level, player, shoppingList, wantsFood, !missingTools.isEmpty());
        if (!hasRoomOrSwap) {
            lastRestockBlockedByFullBag = true;
            lastRestockAttemptTick = localTick;
            return false;
        }
        lastRestockBlockedByFullBag = false;

        if (pickNextChestAndWalk(level, player, shoppingList, wantsFood, missingTools)) {
            lastRestockAttemptTick = localTick;
            lastRestockNoPathPos = null;
            return true;
        }
        if (shoppingList.getOrDefault(Items.WATER_BUCKET, 0) > 0
                && countItemInInventory(inv, Items.WATER_BUCKET) <= 1) {
            noExtraWaterChestRetryUntilTick = localTick + 240;
        }
        lastRestockAttemptTick = localTick;
        emptyRestockBackoffUntilTick = localTick + 200;
        lastRestockNoPathTick = localTick;
        lastRestockNoPathPos = feetNow.immutable();
        return false;
    }

    public static int getFreeBagSlots(Inventory inv) {
        return inv == null ? 0 : countEmptyBagSlots(inv);
    }

    public static boolean hasDumpableDigItems(LocalPlayer player, boolean preserveBlueprintItems) {
        if (player == null) return false;
        return selectNextDigDumpSlot(player.getInventory(), preserveBlueprintItems, Collections.emptySet()) >= 0;
    }

    public static void notifyDigProgressForLogistics() {
        emptyDigLogisticsBackoffUntilTick = -400;
    }

    /**
     * Initiates a chest logistics trip while Auto-Digging:
     * - Deposits mined bulk items into tagged chests when bag is nearly full ({@code needDump}).
     * - Pulls replacement pickaxes/shovels/axes, XP bottles for Mending tools, food, or lava-plug blocks.
     */
    public static boolean tryStartDigLogistics(Minecraft mc, boolean needDump, boolean needToolsOrXp,
                                               boolean needFood, boolean preserveBlueprintItems) {
        if (mc == null || phase != Phase.IDLE) return false;
        if (currentTaggedChests().isEmpty()) return false;
        SleekConfig cfg = SleekConfig.get();
        boolean doDump = needDump && cfg.autoDumpDigInventory;
        boolean doRestock = (needToolsOrXp || needFood) && cfg.autoRestockChests;
        if (!doDump && !doRestock) return false;

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) return false;
        if (localTick < emptyDigLogisticsBackoffUntilTick || (localTick - lastDigLogisticsAttemptTick) < 80) {
            return false;
        }
        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        if (lastRestockNoPathPos != null && feetNow.distSqr(lastRestockNoPathPos) <= 2
                && (localTick - lastRestockNoPathTick) < 80) {
            return false;
        }

        Inventory inv = player.getInventory();
        boolean dumpReady = doDump && selectNextDigDumpSlot(inv, preserveBlueprintItems, Collections.emptySet()) >= 0;
        Map<Item, Integer> digNeeds = buildDigShoppingList(player);
        Set<ToolKind> toolNeeds = player.hasInfiniteMaterials() ? EnumSet.noneOf(ToolKind.class) : getNeededDigUtilityTools(inv);
        boolean wantsFood = needsFoodRestock(player);
        if (!dumpReady && digNeeds.isEmpty() && toolNeeds.isEmpty() && !wantsFood) {
            return false;
        }

        checkedThisTrip.clear();
        withdrawnItemsThisTrip.clear();
        depositedItemsThisTrip.clear();
        withdrawnToolsThisTrip.clear();
        lootBlockedDepositSlots.clear();
        chestsOpenedThisTrip = 0;
        tookAnythingFromCurrentChest = false;
        tripPurpose = TripPurpose.DIG_LOGISTICS;
        digTripWantsDump = dumpReady;

        if (pickNextChestForDigLogistics(level, player, digNeeds, wantsFood, toolNeeds, preserveBlueprintItems)) {
            lastDigLogisticsAttemptTick = localTick;
            lastRestockNoPathPos = null;
            return true;
        }
        lastDigLogisticsAttemptTick = localTick;
        emptyDigLogisticsBackoffUntilTick = localTick + 200;
        lastRestockNoPathTick = localTick;
        lastRestockNoPathPos = feetNow.immutable();
        tripPurpose = TripPurpose.BUILD_RESTOCK;
        digTripWantsDump = false;
        return false;
    }

    // ---------------- Main Tick Loop ----------------

    public static void tickClock() {
        localTick++;
    }

    public static void tickPassiveMemory(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return;
        LocalPlayer player = mc.player;
        if (player.containerMenu != player.inventoryMenu) {
            recordPassiveOpenChestIfNearby(mc, player);
            return;
        }
        if (passiveChestMemoryDirty) {
            passiveChestMemoryDirty = false;
            SleekSessionStore.saveCurrentWorld();
        }
        passiveMenuContainerId = -1;
        passiveOpenChestPos = null;
    }

    public static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || mc.gameMode == null) return;

        if (phase == Phase.IDLE) {
            tickPassiveMemory(mc);
            return;
        }

        if (phase == Phase.IDLE) return;

        if (GuiCursorMotion.wasUserTakenOver()
                && SleekConfig.get().pauseOnManualInput
                && (phase == Phase.SORTING_HOTBAR || phase == Phase.LOOT_CHEST || phase == Phase.CLOSE_CHEST)) {
            yieldToManualCursorTakeover(mc);
            return;
        }

        // Guarantee ZERO movement keys while sorting hotbar!
        if (phase == Phase.SORTING_HOTBAR) {
            tickSortingHotbar(mc, player);
            return;
        }

        phaseTicks++;
        if (actionCooldown > 0) {
            actionCooldown--;
            return;
        }

        switch (phase) {
            case EATING -> tickEating(mc, player);
            case WALK_TO_CHEST -> tickWalkToChest(mc, player);
            case OPEN_CHEST -> tickOpenChest(mc, player, level);
            case LOOT_CHEST -> tickLootChest(mc, player, level);
            case CLOSE_CHEST -> tickCloseChest(mc, player, level);
            case WALK_TO_WATER -> tickWalkToWater(mc, player);
            case SCOOP_REFILL_WATER -> tickScoopRefillWater(mc, player, level);
            default -> {}
        }
    }

    /**
     * Stands 100% still (zero WASD, zero jumping, zero head rotation) and performs an authentic
     * vanilla inventory swap: open InventoryScreen -> pause -> ContainerInput.SWAP -> pause ->
     * player.closeContainer() (sends ServerboundContainerClosePacket(0)) -> pause -> select slot.
     */
    private static void tickSortingHotbar(Minecraft mc, LocalPlayer player) {
        HumanNavigator.releaseAllKeys(mc);
        phaseTicks++;
        if (phaseTicks > 120) {
            if (expectedSwappedInItem != null) {
                bagSwapCooldownUntil.put(expectedSwappedInItem, localTick + 60);
            }
            // Never batch PICKUP + ContainerClose in the same tick: route cleanly through stage 2!
            if (player.containerMenu == player.inventoryMenu
                    && mc.gui.screen() instanceof InventoryScreen
                    && !player.containerMenu.getCarried().isEmpty()
                    && phaseTicks <= 135) {
                sortStage = 2;
                actionCooldown = 0;
            } else {
                if (player.containerMenu == player.inventoryMenu && mc.gui.screen() instanceof InventoryScreen) {
                    player.closeContainer();
                    GuiCursorMotion.reset();
                }
                stop(mc);
                return;
            }
        }

        // Strict zero-drift, non-sprinting, StationaryGate guard before opening InventoryScreen or sending containerId=0 clicks
        Vec3 vel = player.getDeltaMovement();
        double maxDelta = Math.max(SleekConfig.get().vanillaParity.maxStationaryDelta, 1.0e-4);
        boolean driftingOrUnstable = !player.onGround()
                || player.isSprinting()
                || (vel.x * vel.x + vel.z * vel.z) > 1.0e-6
                || StationaryGate.getLastSentDelta(player) > maxDelta
                || StationaryGate.getConsecutiveStationaryTicks() < 1;
        if (sortStage == 0 && driftingOrUnstable) {
            if (phaseTicks > 40) {
                if (expectedSwappedInItem != null) {
                    bagSwapCooldownUntil.put(expectedSwappedInItem, localTick + 40);
                }
                stop(mc);
            }
            return;
        }
        if ((sortStage == 1 || sortStage == 4) && !player.hasInfiniteMaterials()) {
            if (player.containerMenu != player.inventoryMenu || !(mc.gui.screen() instanceof InventoryScreen)) {
                if (expectedSwappedInItem != null) {
                    bagSwapCooldownUntil.put(expectedSwappedInItem, localTick + 40);
                }
                stop(mc);
                return;
            }
            if (driftingOrUnstable) {
                if (phaseTicks > 65) {
                    player.closeContainer();
                    GuiCursorMotion.reset();
                    stop(mc);
                }
                return;
            }
        }

        if (actionCooldown > 0) {
            actionCooldown--;
            return;
        }

        switch (sortStage) {
            case 0 -> {
                HumanLookController.resetAll();
                if (!player.hasInfiniteMaterials()) {
                    if (player.containerMenu != player.inventoryMenu) {
                        stop(mc);
                        return;
                    }
                    if (mc.gui.screen() == null) {
                        mc.gui.setScreen(new InventoryScreen(player));
                    }
                    if (!(mc.gui.screen() instanceof InventoryScreen)) {
                        stop(mc);
                        return;
                    }
                }
                lastClickedMenuSlot = -1;
                tidyBagFromSlot = -1;
                tidyBagToSlot = -1;
                tidyStage = 0;
                useManualPickupSwap = !player.hasInfiniteMaterials() && RNG.nextFloat() < sessionDragSwapProb;
                dragSlipEmptySlot = -1;
                sortWasIntentionalAbort = false;
                sortAbortedCheck = SleekConfig.get().microMistakes && !player.hasInfiniteMaterials() && RNG.nextFloat() < 0.08f;
                if (useManualPickupSwap && !sortAbortedCheck && SleekConfig.get().microMistakes && RNG.nextFloat() < 0.08f) {
                    Inventory invNow = player.getInventory();
                    for (int offset : new int[]{1, -1, 9, -9}) {
                        int cand = pendingSwapBagSlot + offset;
                        if (cand >= 9 && cand < 36 && cand != pendingSwapBagSlot && invNow.getItem(cand).isEmpty()) {
                            dragSlipEmptySlot = cand;
                            break;
                        }
                    }
                }
                if (!sortAbortedCheck && !player.hasInfiniteMaterials() && RNG.nextFloat() < 0.22f) {
                    findUnrelatedBagTidyPair(player.getInventory(), pendingSwapBagSlot);
                }
                sortStage = 1;
                actionCooldown = fittsUiDelayTicks(player.inventoryMenu, Math.max(0, pendingSwapBagSlot), 0.24f);
            }
            case 1 -> {
                if (sortAbortedCheck) {
                    sortAbortedCheck = false;
                    sortWasIntentionalAbort = true;
                    sortStage = 2;
                    actionCooldown = humanUiDelayTicks(8, 15, 0.35f, 16, 24); // Opened inventory, scanned, closed cleanly
                    return;
                }
                if (pendingSwapBagSlot >= 9 && pendingSwapBagSlot < 36
                        && pendingSwapHotbarSlot >= 0 && pendingSwapHotbarSlot < 9) {
                    Inventory inv = player.getInventory();
                    ItemStack fromBag = inv.getItem(pendingSwapBagSlot);
                    ItemStack fromHotbar = inv.getItem(pendingSwapHotbarSlot);
                    boolean mergeScaffolding = fromBag.is(Items.SCAFFOLDING)
                            && fromHotbar.is(Items.SCAFFOLDING)
                            && fromHotbar.getCount() < fromHotbar.getMaxStackSize();
                    if (player.hasInfiniteMaterials()) {
                        if (mergeScaffolding) {
                            if (mergeStage == 0) {
                                int total = fromBag.getCount() + fromHotbar.getCount();
                                int putHotbar = Math.min(fromHotbar.getMaxStackSize(), total);
                                ItemStack newHotbar = fromHotbar.copyWithCount(putHotbar);
                                inv.setItem(pendingSwapHotbarSlot, newHotbar);
                                mc.gameMode.handleCreativeModeItemAdd(newHotbar, 36 + pendingSwapHotbarSlot);
                                mergeStage = 1;
                                actionCooldown = humanUiDelayTicks(3, 6, 0.18f, 8, 13);
                                return;
                            } else {
                                int total = fromBag.getCount() + fromHotbar.getCount();
                                int putHotbar = Math.min(fromHotbar.getMaxStackSize(), total);
                                int remBag = total - putHotbar;
                                ItemStack newBag = remBag > 0 ? fromBag.copyWithCount(remBag) : ItemStack.EMPTY;
                                inv.setItem(pendingSwapBagSlot, newBag);
                                mc.gameMode.handleCreativeModeItemAdd(newBag, pendingSwapBagSlot);
                                mergeStage = 0;
                            }
                        } else {
                            if (mergeStage == 0) {
                                ItemStack copyBag = fromBag.copy();
                                inv.setItem(pendingSwapHotbarSlot, copyBag);
                                inv.setItem(pendingSwapBagSlot, fromHotbar.copy());
                                mc.gameMode.handleCreativeModeItemAdd(copyBag, 36 + pendingSwapHotbarSlot);
                                mergeStage = 1;
                                actionCooldown = humanUiDelayTicks(3, 6, 0.18f, 8, 13);
                                return;
                            } else {
                                ItemStack bagStackNow = inv.getItem(pendingSwapBagSlot).copy();
                                mc.gameMode.handleCreativeModeItemAdd(bagStackNow, pendingSwapBagSlot);
                                mergeStage = 0;
                            }
                        }
                    } else if (isSafeForInventoryClick(mc, player, true)) {
                        if (mergeScaffolding) {
                            if (mergeStage == 0) {
                                if (!player.containerMenu.getCarried().isEmpty()) {
                                    sortStage = 2;
                                    actionCooldown = humanUiDelayTicks(3, 6, 0.15f, 8, 13);
                                    return;
                                }
                                if (!ensureCursorHovered(mc, player.inventoryMenu, pendingSwapBagSlot, 0.18f)) return;
                                if (!tryAcquireContainerClick("inv-merge-pickup")) { actionCooldown = 1; return; }
                                mc.gameMode.handleContainerInput(
                                        player.inventoryMenu.containerId, pendingSwapBagSlot, 0, ContainerInput.PICKUP, player);
                                mergeStage = 1;
                                actionCooldown = postClickDelayTicks(player.inventoryMenu, pendingSwapBagSlot, 0.18f);
                                return;
                            } else if (mergeStage == 1) {
                                int hotbarMenuSlot = 36 + pendingSwapHotbarSlot;
                                if (!ensureCursorHovered(mc, player.inventoryMenu, hotbarMenuSlot, 0.18f)) return;
                                if (!tryAcquireContainerClick("inv-merge-place")) { actionCooldown = 1; return; }
                                mc.gameMode.handleContainerInput(
                                        player.inventoryMenu.containerId, hotbarMenuSlot, 0, ContainerInput.PICKUP, player);
                                if (!player.containerMenu.getCarried().isEmpty()) {
                                    mergeStage = 2;
                                    actionCooldown = postClickDelayTicks(player.inventoryMenu, hotbarMenuSlot, 0.18f);
                                    return;
                                }
                                mergeStage = 0;
                            } else {
                                if (!player.containerMenu.getCarried().isEmpty()) {
                                    if (!ensureCursorHovered(mc, player.inventoryMenu, pendingSwapBagSlot, 0.16f)) return;
                                    if (!tryAcquireContainerClick("inv-merge-return")) { actionCooldown = 1; return; }
                                    mc.gameMode.handleContainerInput(
                                            player.inventoryMenu.containerId, pendingSwapBagSlot, 0, ContainerInput.PICKUP, player);
                                }
                                mergeStage = 0;
                            }
                        } else if (useManualPickupSwap) {
                            // Authentic mouse-drag swap (PICKUP bag -> PICKUP hotbar -> PICKUP displaced back),
                            // occasionally including a harmless 1-slot drag slip & instant recovery!
                            if (mergeStage == 0) {
                                if (!player.containerMenu.getCarried().isEmpty()) {
                                    sortStage = 2;
                                    actionCooldown = humanUiDelayTicks(3, 6, 0.15f, 8, 13);
                                    return;
                                }
                                if (!ensureCursorHovered(mc, player.inventoryMenu, pendingSwapBagSlot, 0.20f)) return;
                                if (!tryAcquireContainerClick("inv-swap-pickup")) { actionCooldown = 1; return; }
                                mc.gameMode.handleContainerInput(
                                        player.inventoryMenu.containerId, pendingSwapBagSlot, 0, ContainerInput.PICKUP, player);
                                if (dragSlipEmptySlot >= 9 && dragSlipEmptySlot < 36
                                        && player.getInventory().getItem(dragSlipEmptySlot).isEmpty()) {
                                    mergeStage = 10; // Accidental drop into neighbor empty slot before correcting
                                    actionCooldown = postClickDelayTicks(player.inventoryMenu, pendingSwapBagSlot, 0.15f);
                                } else {
                                    mergeStage = 1;
                                    actionCooldown = postClickDelayTicks(player.inventoryMenu, pendingSwapBagSlot, 0.20f);
                                }
                                return;
                            } else if (mergeStage == 10) {
                                if (!player.containerMenu.getCarried().isEmpty()
                                        && player.getInventory().getItem(dragSlipEmptySlot).isEmpty()) {
                                    if (!ensureCursorHovered(mc, player.inventoryMenu, dragSlipEmptySlot, 0.15f)) return;
                                    if (!tryAcquireContainerClick("inv-swap-slip-drop")) { actionCooldown = 1; return; }
                                    mc.gameMode.handleContainerInput(
                                            player.inventoryMenu.containerId, dragSlipEmptySlot, 0, ContainerInput.PICKUP, player);
                                    mergeStage = 11;
                                    actionCooldown = humanUiDelayTicks(4, 8, 0.25f, 9, 13); // Notice wrong slot
                                    return;
                                }
                                mergeStage = 1;
                                actionCooldown = fittsUiDelayTicks(player.inventoryMenu, 36 + pendingSwapHotbarSlot, 0.18f);
                                return;
                            } else if (mergeStage == 11) {
                                if (!ensureCursorHovered(mc, player.inventoryMenu, dragSlipEmptySlot, 0.20f)) return;
                                if (!tryAcquireContainerClick("inv-swap-slip-pickup")) { actionCooldown = 1; return; }
                                mc.gameMode.handleContainerInput(
                                        player.inventoryMenu.containerId, dragSlipEmptySlot, 0, ContainerInput.PICKUP, player);
                                dragSlipEmptySlot = -1;
                                mergeStage = 1;
                                actionCooldown = postClickDelayTicks(player.inventoryMenu, 36 + pendingSwapHotbarSlot, 0.20f);
                                return;
                            } else if (mergeStage == 1) {
                                int hotbarMenuSlot = 36 + pendingSwapHotbarSlot;
                                if (!ensureCursorHovered(mc, player.inventoryMenu, hotbarMenuSlot, 0.18f)) return;
                                if (!tryAcquireContainerClick("inv-swap-place")) { actionCooldown = 1; return; }
                                mc.gameMode.handleContainerInput(
                                        player.inventoryMenu.containerId, hotbarMenuSlot, 0, ContainerInput.PICKUP, player);
                                if (!player.containerMenu.getCarried().isEmpty()) {
                                    mergeStage = 2;
                                    actionCooldown = postClickDelayTicks(player.inventoryMenu, hotbarMenuSlot, 0.18f);
                                    return;
                                }
                                mergeStage = 0;
                            } else {
                                if (!player.containerMenu.getCarried().isEmpty()) {
                                    if (!ensureCursorHovered(mc, player.inventoryMenu, pendingSwapBagSlot, 0.16f)) return;
                                    if (!tryAcquireContainerClick("inv-swap-return")) { actionCooldown = 1; return; }
                                    mc.gameMode.handleContainerInput(
                                            player.inventoryMenu.containerId, pendingSwapBagSlot, 0, ContainerInput.PICKUP, player);
                                }
                                mergeStage = 0;
                            }
                        } else {
                            if (!swapBagToHotbar(mc, player, pendingSwapBagSlot, pendingSwapHotbarSlot)) {
                                return;
                            }
                        }
                    }
                }
                mergeStage = 0;
                if (tidyBagFromSlot >= 9 && tidyBagToSlot >= 9
                        && player.containerMenu == player.inventoryMenu
                        && player.containerMenu.getCarried().isEmpty()) {
                    sortStage = 4;
                    tidyStage = 0;
                    actionCooldown = fittsUiDelayTicks(player.inventoryMenu, tidyBagFromSlot, 0.22f);
                } else {
                    sortStage = 2;
                    // Natural pause/check inside inventory before closing (~18% longer visual glance)
                    actionCooldown = humanUiDelayTicks(4, 8, 0.28f, 10, 19);
                }
            }
            case 4 -> {
                // Occasional organic unrelated stack merge in main bag while inventory is open
                if (isSafeForInventoryClick(mc, player, true)) {
                    if (tidyStage == 0) {
                        if (!player.containerMenu.getCarried().isEmpty()
                                || player.getInventory().getItem(tidyBagFromSlot).isEmpty()) {
                            sortStage = 2;
                            actionCooldown = humanUiDelayTicks(3, 6, 0.20f, 8, 14);
                            return;
                        }
                        if (!ensureCursorHovered(mc, player.inventoryMenu, tidyBagFromSlot, 0.18f)) return;
                        if (!tryAcquireContainerClick("inv-tidy-pickup")) { actionCooldown = 1; return; }
                        mc.gameMode.handleContainerInput(
                                player.inventoryMenu.containerId, tidyBagFromSlot, 0, ContainerInput.PICKUP, player);
                        tidyStage = 1;
                        actionCooldown = postClickDelayTicks(player.inventoryMenu, tidyBagFromSlot, 0.18f);
                        return;
                    } else if (tidyStage == 1) {
                        if (!ensureCursorHovered(mc, player.inventoryMenu, tidyBagToSlot, 0.16f)) return;
                        if (!tryAcquireContainerClick("inv-tidy-place")) { actionCooldown = 1; return; }
                        mc.gameMode.handleContainerInput(
                                player.inventoryMenu.containerId, tidyBagToSlot, 0, ContainerInput.PICKUP, player);
                        if (!player.containerMenu.getCarried().isEmpty()) {
                            tidyStage = 2;
                            actionCooldown = postClickDelayTicks(player.inventoryMenu, tidyBagToSlot, 0.16f);
                            return;
                        }
                    } else if (!player.containerMenu.getCarried().isEmpty()) {
                        if (!ensureCursorHovered(mc, player.inventoryMenu, tidyBagFromSlot, 0.15f)) return;
                        if (!tryAcquireContainerClick("inv-tidy-return")) { actionCooldown = 1; return; }
                        mc.gameMode.handleContainerInput(
                                player.inventoryMenu.containerId, tidyBagFromSlot, 0, ContainerInput.PICKUP, player);
                    }
                }
                tidyBagFromSlot = -1;
                tidyBagToSlot = -1;
                tidyStage = 0;
                sortStage = 2;
                actionCooldown = humanUiDelayTicks(4, 8, 0.25f, 9, 17);
            }
            case 2 -> {
                if (!player.hasInfiniteMaterials() && isSafeForInventoryClick(mc, player, true)
                        && !player.containerMenu.getCarried().isEmpty()) {
                    int putBack = (pendingSwapBagSlot >= 9 && pendingSwapBagSlot < 36
                            && player.getInventory().getItem(pendingSwapBagSlot).isEmpty())
                            ? pendingSwapBagSlot
                            : findEmptyPlayerMenuSlot(player.inventoryMenu, player.getInventory(), player.containerMenu.getCarried());
                    if (putBack >= 0) {
                        if (!ensureCursorHovered(mc, player.inventoryMenu, putBack, 0.10f)) return;
                        if (!tryAcquireContainerClick("inv-close-putback")) { actionCooldown = 1; return; }
                        mc.gameMode.handleContainerInput(player.inventoryMenu.containerId, putBack, 0, ContainerInput.PICKUP, player);
                        actionCooldown = postClickDelayTicks(player.inventoryMenu, putBack, 0.10f);
                        return;
                    }
                }
                // Sends ServerboundContainerClosePacket(0) and closes InventoryScreen cleanly!
                if ((!player.hasInfiniteMaterials() && mc.gui.screen() instanceof InventoryScreen)
                        || (player.hasInfiniteMaterials() && mc.gui.screen() != null)) {
                    player.closeContainer();
                    GuiCursorMotion.reset();
                }
                sortStage = 3;
                actionCooldown = humanUiDelayTicks(3, 6, 0.22f, 8, 15); // Brief beat after closing inventory before selecting slot
            }
            default -> {
                if (!sortWasIntentionalAbort && pendingSwapHotbarSlot >= 0 && pendingSwapHotbarSlot < 9) {
                    if (player.getInventory().getSelectedSlot() != pendingSwapHotbarSlot && phaseTicks < 110) {
                        if (!HumanHotbarController.stepTowardSlot(player, pendingSwapHotbarSlot)) {
                            return;
                        }
                    }
                    if (expectedSwappedInItem != null
                            && !player.getInventory().getItem(pendingSwapHotbarSlot).is(expectedSwappedInItem)) {
                        SleekClient.debugLog("[Sleek] Hotbar swap did not land {} in slot {} (got {})",
                                expectedSwappedInItem, pendingSwapHotbarSlot,
                                player.getInventory().getItem(pendingSwapHotbarSlot).getItem());
                        bagSwapCooldownUntil.put(expectedSwappedInItem, localTick + 40);
                    } else if (displacedBySwapItem != null && displacedBySwapItem != expectedSwappedInItem) {
                        bagSwapCooldownUntil.put(displacedBySwapItem, localTick + 25);
                    }
                }
                phase = Phase.IDLE;
                pendingSwapBagSlot = -1;
                pendingSwapHotbarSlot = -1;
                sortStage = 0;
                mergeStage = 0;
                sortWasIntentionalAbort = false;
                expectedSwappedInItem = null;
                displacedBySwapItem = null;
            }
        }
    }

    private static void tickEating(Minecraft mc, LocalPlayer player) {
        HumanNavigator.releaseAllKeys(mc);
        boolean doneEating = eatingSlot < 0 || !isSafeFood(player.getInventory().getItem(eatingSlot))
                || player.getFoodData().getFoodLevel() >= 19 || phaseTicks > 75;
        if (doneEating || eatFinishing) {
            if (!eatFinishing) {
                eatFinishing = true;
                // Natural human 1-4 tick RMB hold overshoot after the bite finishes, then 1-3 tick release beat before swapping back
                eatDoneHoldTicks = (eatingSlot >= 0 && isSafeFood(player.getInventory().getItem(eatingSlot))
                        && player.getFoodData().getFoodLevel() >= 19)
                        ? HumanRhythmEngine.exGaussianTicks(2.0, 0.7, 0.9, 1, 5)
                        : 0;
                eatFinishWaitTicks = HumanRhythmEngine.exGaussianTicks(2.0, 0.6, 0.8, 1, 4);
            }
            if (eatDoneHoldTicks > 0) {
                eatDoneHoldTicks--;
                mc.options.keyUse.setDown(true);
                HumanLookController.tickIdleOrEating(player);
                return;
            }
            mc.options.keyUse.setDown(false);
            HumanLookController.clear();
            if (eatFinishWaitTicks > 0) {
                eatFinishWaitTicks--;
                return;
            }
            if (previousSlotBeforeEat >= 0 && previousSlotBeforeEat < 9
                    && player.getInventory().getSelectedSlot() != previousSlotBeforeEat) {
                if (!HumanHotbarController.stepTowardSlot(player, previousSlotBeforeEat)) return;
            }
            phase = Phase.IDLE;
            eatingSlot = -1;
            eatingLookAwayStarted = false;
            eatingLookAwayTicks = 0;
            eatDoneHoldTicks = 0;
            eatFinishWaitTicks = 0;
            eatFinishing = false;
            jitteredEatThresholdNormal = -1;
            jitteredEatThresholdHarsh = -1;
            return;
        }

        if (player.getInventory().getSelectedSlot() != eatingSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, eatingSlot)) return;
            actionCooldown = Math.max(actionCooldown, HumanRhythmEngine.exGaussianTicks(1.8, 0.5, 0.7, 1, 4));
            return;
        }

        if (actionCooldown > 0) {
            actionCooldown--;
            mc.options.keyUse.setDown(false);
            HumanLookController.tickIdleOrEating(player);
            return;
        }

        // If crosshair is pointing at a chest, lever, repeater, door, etc., smoothly glance slightly away
        // before pressing right-click; otherwise keep subtle natural head sway while eating!
        if (!player.isUsingItem() && mc.level != null && isLookingAtInteractiveBlock(mc, mc.level)) {
            mc.options.keyUse.setDown(false);
            if (!eatingLookAwayStarted) {
                double yawRad = Math.toRadians(player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 24.0);
                double hx = -Math.sin(yawRad);
                double hz = Math.cos(yawRad);
                Vec3 safePoint = player.getEyePosition().add(hx * (3.0 + RNG.nextDouble() * 1.5),
                        1.1 + RNG.nextDouble() * 1.6, hz * (3.0 + RNG.nextDouble() * 1.5));
                HumanLookController.aimAt(safePoint);
                eatingLookAwayStarted = true;
                eatingLookAwayTicks = 0;
            }
            HumanLookController.tick(player);
            if (++eatingLookAwayTicks < 16) {
                return;
            }
        } else {
            if (eatingLookAwayStarted) {
                HumanLookController.clear();
                eatingLookAwayStarted = false;
            }
            HumanLookController.tickIdleOrEating(player);
        }

        mc.options.keyUse.setDown(true);
    }

    private static boolean isLookingAtInteractiveBlock(Minecraft mc, ClientLevel level) {
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockState st = level.getBlockState(bhr.getBlockPos());
            return RedstonePlacementRules.isInteractiveBlock(st);
        }
        return false;
    }

    private static double minEyeDistSqToChest(ClientLevel level, Vec3 eye, BlockPos chestPos) {
        double best = eye.distanceToSqr(Vec3.atCenterOf(chestPos));
        if (level != null) {
            BlockPos partner = getDoubleChestPartner(level, chestPos);
            if (partner != null) {
                best = Math.min(best, eye.distanceToSqr(Vec3.atCenterOf(partner)));
            }
        }
        return best;
    }

    private static void tickWalkToChest(Minecraft mc, LocalPlayer player) {
        if (targetChest == null || standSpot == null || mc.level == null) {
            stop(mc);
            return;
        }
        if (HumanNavigator.isMoving()) {
            // Refine distant unloaded chest stand spot once chunks load nearby
            if ((standSpot.equals(targetChest) || standSpot.equals(targetChest.above()))
                    && mc.level.isLoaded(targetChest)
                    && player.position().distanceToSqr(Vec3.atCenterOf(targetChest)) <= 14.0 * 14.0) {
                BlockPos refined = findStandingSpotForChest(mc.level, player, targetChest);
                if (refined != null && !refined.equals(standSpot)) {
                    standSpot = refined;
                    HumanNavigator.navigateToPrecise(mc.level, player, standSpot);
                }
            }
            if (!HumanNavigator.tick(mc)) return;
        }
        if (mc.level.isLoaded(targetChest)
                && (!isSupplyContainer(mc.level.getBlockState(targetChest))
                || isContainerInteractBlocked(mc.level, targetChest))) {
            badChestUntilTick.put(targetChest, localTick + 240);
            markChestChecked(targetChest, false);
            if (!pickNextChestForCurrentTrip(mc.level, player)) {
                stop(mc);
            }
            return;
        }
        double dSq = minEyeDistSqToChest(mc.level, player.getEyePosition(), targetChest);
        boolean hasLos = mc.level.isLoaded(targetChest) && findVisibleChestPoint(mc.level, player, targetChest) != null;
        double chestReach = ReachCheck.getPlaceReach(REACH);
        if (!hasLos || dSq > (chestReach + 0.15) * (chestReach + 0.15)) {
            if (!HumanNavigator.didLastWalkFail() && mc.level.isLoaded(targetChest)) {
                BlockPos refined = findStandingSpotForChest(mc.level, player, targetChest);
                double offCenter = Math.hypot((standSpot.getX() + 0.5) - player.getX(),
                        (standSpot.getZ() + 0.5) - player.getZ());
                double recenterMin = HumanNavigator.isStandingOnSlipperyFloor(mc.level, player) ? 0.42 : 0.22;
                boolean shouldRecenterSame = refined != null && refined.equals(standSpot) && offCenter > recenterMin && phaseTicks < 24;
                if (refined != null && (!refined.equals(standSpot) || shouldRecenterSame)
                        && HumanNavigator.navigateToPrecise(mc.level, player, refined)) {
                    standSpot = refined;
                    return;
                }
            }
            markChestChecked(targetChest, false);
            if (!pickNextChestForCurrentTrip(mc.level, player)) {
                stop(mc);
            }
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        phase = Phase.OPEN_CHEST;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
        chestOpenAttemptIndex = 0;
    }

    private static void tickOpenChest(Minecraft mc, LocalPlayer player, ClientLevel level) {
        HumanNavigator.releaseAllKeys(mc);
        if (player.isInWater() && standSpot != null) {
            HumanNavigator.holdStationInWater(mc, player, standSpot.getX() + 0.5, standSpot.getZ() + 0.5, 0.18);
            if (!player.onGround() && (player.isUnderWater() || player.getY() < standSpot.getY() + 0.12)) {
                mc.options.keyJump.setDown(true);
            }
        }
        if (player.containerMenu != player.inventoryMenu) {
            HumanLookController.clear();
            phase = Phase.LOOT_CHEST;
            phaseTicks = 0;
            chestsOpenedThisTrip++;
            tookAnythingFromCurrentChest = false;
            HumanLookController.resetAll();
            lootNoChangeTicks = 0;
            lootPrevFingerprint = 0L;
            chestMisclickDoneThisTrip = false;
            pendingPickupAll = false;
            pickupAllSlot = -1;
            lastClickedMenuSlot = -1;
            lastClickedMenuItem = Items.AIR;
            sameItemClickStreak = 0;
            actionCooldown = chestOpenScanTicks(player.containerMenu, player.getInventory(), targetChest);
            return;
        }

        boolean blocked = targetChest == null || !isSupplyContainer(level.getBlockState(targetChest))
                || isContainerInteractBlocked(level, targetChest);
        if (blocked || phaseTicks > 85 || chestOpenAttemptIndex >= 5) {
            if (targetChest != null) {
                SleekClient.debugLog("[Sleek] Skipping {} supply chest at {} — trying next chest",
                        blocked ? "blocked" : "unresponsive", targetChest.toShortString());
                badChestUntilTick.put(targetChest, localTick + 240);
                markChestChecked(targetChest, false);
            }
            if (!pickNextChestForCurrentTrip(level, player)) {
                stop(mc);
            }
            return;
        }

        mc.options.keyShift.setDown(false);
        if (!player.isInWater() && !StationaryGate.isPlacementReady(player, false)) {
            HumanNavigator.applyIceBrakeIfSliding(mc, player, false, false);
        }

        if (!aimStarted || !HumanLookController.isActive()) {
            Vec3 aim = findVisibleChestPoint(level, player, targetChest, chestOpenAttemptIndex);
            if (aim == null) {
                badChestUntilTick.put(targetChest, localTick + 240);
                markChestChecked(targetChest, false);
                if (!pickNextChestForCurrentTrip(level, player)) {
                    stop(mc);
                }
                return;
            }
            HumanLookController.aimAt(aim, 0.42);
            aimStarted = true;
            settleTicks = 0;
        }

        // Check readiness BEFORE ticking HumanLookController so hold-twitch doesn't queue counts on click tick
        boolean lookReady = (player.isInWater() || !player.onGround())
                ? HumanLookController.isAirborneTrackingReady()
                : HumanLookController.isFullySettled(2.5f);
        if (lookReady) {
            if (mc.hitResult instanceof BlockHitResult bhr
                    && bhr.getType() == HitResult.Type.BLOCK
                    && isSameChest(level, bhr.getBlockPos(), targetChest)
                    && ReachCheck.isLiveHitWithinReach(player, level, bhr, false)) {
                int neededSettle = player.isInWater() ? 1 : 2;
                boolean stationaryReady = player.isInWater() || StationaryGate.isPlacementReady(player, false);
                if (!stationaryReady && !player.isInWater()) {
                    HumanNavigator.applyIceBrakeIfSliding(mc, player, false, false);
                }
                if (stationaryReady && !player.isShiftKeyDown() && ++settleTicks >= neededSettle) {
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, bhr, false, false, ClickArbiter.Source.SURVIVAL_SUPPLY);
                    if (res.consumesAction()) {
                        actionCooldown = 8;
                        settleTicks = 0;
                        chestOpenAttemptIndex++;
                        aimStarted = false;
                        return;
                    }
                }
            } else if (++settleTicks >= 5) {
                chestOpenAttemptIndex++;
                aimStarted = false;
                HumanLookController.clear();
                settleTicks = 0;
            }
        }
        HumanLookController.tick(player);
    }

    private static void tickLootChest(Minecraft mc, LocalPlayer player, ClientLevel level) {
        HumanNavigator.releaseAllKeys(mc);
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == player.inventoryMenu || mc.gui.screen() == null) {
            if (targetChest != null) {
                badChestUntilTick.put(targetChest, localTick + 200);
                markChestChecked(targetChest, tookAnythingFromCurrentChest);
            }
            stop(mc);
            return;
        }

        updateChestMemory(targetChest, menu, player.getInventory());

        // Never emit container clicks while nudged by water/mobs/players, airborne, or sprinting (GrimAC InventoryA-E)
        if (!isSafeForInventoryClick(mc, player, false)) {
            if (phaseTicks > 24 && menu.getCarried().isEmpty()) {
                markChestChecked(targetChest, tookAnythingFromCurrentChest);
                phase = Phase.CLOSE_CHEST;
                phaseTicks = 0;
                actionCooldown = humanUiDelayTicks(3, 6, 0.15f, 7, 12);
            } else if (phaseTicks > 40) {
                markChestChecked(targetChest, tookAnythingFromCurrentChest);
                phase = Phase.CLOSE_CHEST;
                phaseTicks = 0;
                actionCooldown = 2;
            }
            return;
        }

        MaterialTracker.invalidateCache();
        Inventory inv = player.getInventory();
        long fp = computeMenuFingerprint(menu);
        if (fp == lootPrevFingerprint) {
            lootNoChangeTicks++;
        } else {
            lootPrevFingerprint = fp;
            lootNoChangeTicks = 0;
        }
        if (phaseTicks > 140 || (lootNoChangeTicks > 28 && menu.getCarried().isEmpty())) {
            markChestChecked(targetChest, tookAnythingFromCurrentChest);
            phase = Phase.CLOSE_CHEST;
            phaseTicks = 0;
            actionCooldown = humanUiDelayTicks(5, 9, 0.25f, 11, 20);
            return;
        }

        // Complete any in-progress double-click gather or 3-step cursor swap before inspecting slots again
        if (!menu.getCarried().isEmpty()) {
            ItemStack carried = menu.getCarried();
            if (pendingPickupAll && pickupAllSlot >= 0 && pickupAllSlot < menu.slots.size()) {
                int gatherSlot = pickupAllSlot;
                if (!ensureCursorHovered(mc, menu, gatherSlot, 0.12f)) return;
                if (!tryAcquireContainerClick("chest-pickup-all")) { actionCooldown = 1; return; }
                pendingPickupAll = false;
                pickupAllSlot = -1;
                mc.gameMode.handleContainerInput(menu.containerId, gatherSlot, 0, ContainerInput.PICKUP_ALL, player);
                actionCooldown = postClickDelayTicks(menu, Math.max(0, cursorSwapPlayerMenuSlot), 0.16f);
                return;
            }
            pendingPickupAll = false;
            pickupAllSlot = -1;
            if (cursorSwapPlayerMenuSlot >= 0 && cursorSwapPlayerMenuSlot < menu.slots.size()) {
                Slot ps = menu.slots.get(cursorSwapPlayerMenuSlot);
                if (ps.container == inv && ps.mayPlace(carried)) {
                    int clickedSlot = cursorSwapPlayerMenuSlot;
                    if (!ensureCursorHovered(mc, menu, clickedSlot, 0.20f)) return;
                    if (!tryAcquireContainerClick("chest-swap-player-place")) { actionCooldown = 1; return; }
                    mc.gameMode.handleContainerInput(menu.containerId, clickedSlot, 0, ContainerInput.PICKUP, player);
                    cursorSwapPlayerMenuSlot = -1;
                    actionCooldown = postClickDelayTicks(menu, clickedSlot, 0.20f);
                    return;
                }
                cursorSwapPlayerMenuSlot = -1;
            }
            if (cursorSwapChestMenuSlot >= 0 && cursorSwapChestMenuSlot < menu.slots.size()) {
                Slot cs = menu.slots.get(cursorSwapChestMenuSlot);
                if (cs.mayPlace(carried)) {
                    int clickedSlot = cursorSwapChestMenuSlot;
                    if (!ensureCursorHovered(mc, menu, clickedSlot, 0.20f)) return;
                    if (!tryAcquireContainerClick("chest-swap-chest-place")) { actionCooldown = 1; return; }
                    mc.gameMode.handleContainerInput(menu.containerId, clickedSlot, 0, ContainerInput.PICKUP, player);
                    cursorSwapChestMenuSlot = -1;
                    actionCooldown = postClickDelayTicks(menu, clickedSlot, 0.20f);
                    return;
                }
                cursorSwapChestMenuSlot = -1;
            }
            int returnSlot = findEmptyContainerSlot(menu, inv, carried);
            if (returnSlot < 0) returnSlot = findEmptyPlayerMenuSlot(menu, inv, carried);
            if (returnSlot >= 0) {
                if (!ensureCursorHovered(mc, menu, returnSlot, 0.15f)) return;
                if (!tryAcquireContainerClick("chest-carried-return")) { actionCooldown = 1; return; }
                mc.gameMode.handleContainerInput(menu.containerId, returnSlot, 0, ContainerInput.PICKUP, player);
                actionCooldown = postClickDelayTicks(menu, returnSlot, 0.15f);
                return;
            }
            markChestChecked(targetChest, tookAnythingFromCurrentChest);
            phase = Phase.CLOSE_CHEST;
            phaseTicks = 0;
            actionCooldown = humanUiDelayTicks(4, 7, 0.15f, 9, 15);
            return;
        }

        // Occasional harmless empty-slot chest click / brief hesitation when microMistakes enabled
        if (SleekConfig.get().microMistakes && !chestMisclickDoneThisTrip && RNG.nextFloat() < 0.045f) {
            int emptyChestSlot = -1;
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot s = menu.slots.get(i);
                if (s.container != inv && s.getItem().isEmpty()) {
                    emptyChestSlot = i;
                    if (RNG.nextFloat() < 0.35f) break;
                }
            }
            if (emptyChestSlot >= 0) {
                if (!ensureCursorHovered(mc, menu, emptyChestSlot, 0.45f)) return;
                if (!tryAcquireContainerClick("chest-empty-misclick")) { actionCooldown = 1; return; }
                chestMisclickDoneThisTrip = true;
                mc.gameMode.handleContainerInput(menu.containerId, emptyChestSlot, 0, ContainerInput.PICKUP, player);
                actionCooldown = postClickDelayTicks(menu, emptyChestSlot, 0.45f);
                return;
            }
        }

        // Dig-mode: first deposit mined bulk items cleanly into chest slots before pulling XP/tools
        if (tripPurpose == TripPurpose.DIG_LOGISTICS && digTripWantsDump) {
            int dumpSlot = findNextFitDigDumpSlot(menu, inv, BlueprintManager.hasPlacement());
            if (dumpSlot >= 0) {
                int depositMenuSlot = findMenuSlotForPlayerInv(menu, inv, dumpSlot);
                if (depositMenuSlot >= 0) {
                    if (!ensureCursorHovered(mc, menu, depositMenuSlot, 0.24f)) return;
                    if (!tryAcquireContainerClick("chest-dig-dump")) { actionCooldown = 1; return; }
                    Item dumpItem = inv.getItem(dumpSlot).getItem();
                    depositedItemsThisTrip.add(dumpItem);
                    tookAnythingFromCurrentChest = true;
                    mc.gameMode.handleContainerInput(menu.containerId, depositMenuSlot, 0, ContainerInput.QUICK_MOVE, player);
                    actionCooldown = postClickDelayTicks(menu, depositMenuSlot, 0.24f);
                    return;
                }
            } else if (targetChest != null
                    && selectNextDigDumpSlot(inv, BlueprintManager.hasPlacement(), lootBlockedDepositSlots) >= 0) {
                // Chest has zero room left for any remaining mined stacks -> remember full chest briefly & move on
                fullDumpChestsUntilTick.put(targetChest.immutable(), localTick + 300L);
            }
        }

        int freeSlots = countEmptyBagSlots(inv);
        Map<Item, Integer> needed = tripPurpose == TripPurpose.DIG_LOGISTICS
                ? (SleekConfig.get().autoRestockChests ? buildDigShoppingList(player) : Collections.emptyMap())
                : buildShoppingList(player, freeSlots >= 1);
        boolean wantsFood = SleekConfig.get().autoRestockChests && needsFoodRestock(player);
        Set<ToolKind> missingTools = player.hasInfiniteMaterials()
                ? EnumSet.noneOf(ToolKind.class)
                : (tripPurpose == TripPurpose.DIG_LOGISTICS
                        ? (SleekConfig.get().autoRestockChests ? getNeededDigUtilityTools(inv) : EnumSet.noneOf(ToolKind.class))
                        : getMissingUtilityTools(inv));

        if (!needed.isEmpty() || wantsFood || !missingTools.isEmpty()) {
            Set<Item> immediateDry = tripPurpose == TripPurpose.DIG_LOGISTICS
                    ? Collections.emptySet() : BlueprintManager.getImmediateLayerDryItems(player, level);
            Set<Item> activeLayer = tripPurpose == TripPurpose.DIG_LOGISTICS
                    ? Collections.emptySet() : BlueprintManager.getActiveLayerItems(player, level);
            Set<Item> lookahead = tripPurpose == TripPurpose.DIG_LOGISTICS
                    ? Collections.emptySet() : BlueprintManager.getUpcomingLookaheadItems(player, level, 8);
            boolean hasAnyFoodInInv = hasAnySafeFoodInInventory(inv);
            int scaffHave = countItemInInventory(inv, Items.SCAFFOLDING);

            // Find the single highest-tier functional tool in this chest for each missing utility tool kind
            Map<ToolKind, Integer> bestToolSlotByKind = new HashMap<>();
            Map<ToolKind, Float> bestToolScoreByKind = new HashMap<>();
            if (!missingTools.isEmpty()) {
                for (int i = 0; i < menu.slots.size(); i++) {
                    Slot s = menu.slots.get(i);
                    if (s.container == inv) continue;
                    ItemStack st = s.getItem();
                    ToolKind kind = classifyUtilityTool(st.getItem());
                    if (kind == null || !missingTools.contains(kind)) continue;
                    if (!isFunctionalUtilityTool(st, kind)) continue;
                    float score = scoreUtilityTool(st);
                    if (score > bestToolScoreByKind.getOrDefault(kind, -1.0f)) {
                        bestToolScoreByKind.put(kind, score);
                        bestToolSlotByKind.put(kind, i);
                    }
                }
            }

            int bestFitSlot = -1;
            int bestFitPrio = Integer.MAX_VALUE;
            double bestFitDistPx = Double.MAX_VALUE;
            int bestSwapSlot = -1;
            int bestSwapDepositInv = -1;
            int bestSwapPrio = Integer.MAX_VALUE;
            double refX = (lastClickedMenuSlot >= 0 && lastClickedMenuSlot < menu.slots.size())
                    ? menu.slots.get(lastClickedMenuSlot).x : 8.0;
            double refY = (lastClickedMenuSlot >= 0 && lastClickedMenuSlot < menu.slots.size())
                    ? menu.slots.get(lastClickedMenuSlot).y : 18.0;

            int totalSlots = menu.slots.size();
            for (int i = 0; i < totalSlots; i++) {
                Slot slot = menu.slots.get(i);
                if (slot.container == inv) continue;
                ItemStack stack = slot.getItem();
                if (stack.isEmpty()) continue;

                Item stackItem = stack.getItem();
                ToolKind toolKind = classifyUtilityTool(stackItem);
                boolean takeForTool = toolKind != null && Integer.valueOf(i).equals(bestToolSlotByKind.get(toolKind));
                boolean takeForBuild = needed.getOrDefault(stackItem, 0) > 0;
                boolean takeForFood = wantsFood && isSafeFood(stack);
                if (!takeForBuild && !takeForFood && !takeForTool) continue;

                boolean missingType = takeForBuild && !hasItemInInventory(inv, stackItem);
                boolean waterNeededForActive = activeLayer.contains(Items.WATER_BUCKET)
                        && (stackItem == Items.WATER_BUCKET || stackItem == Items.BUCKET);
                boolean inLookahead = takeForBuild && lookahead.contains(stackItem);
                boolean immediate = takeForBuild && (immediateDry.contains(stackItem) || waterNeededForActive);
                boolean onActiveLayer = takeForBuild && (activeLayer.contains(stackItem)
                        || (stackItem == Items.SCAFFOLDING && scaffHave < 32));

                int prio;
                if (missingType && (immediate || inLookahead)) prio = 0;
                else if (takeForTool || (missingType && onActiveLayer)) prio = 1;
                else if (missingType || (takeForFood && !hasAnyFoodInInv)) prio = 2;
                else if (immediate || onActiveLayer || inLookahead) prio = 3;
                else prio = 4;

                if (canFitItem(inv, stack, freeSlots)) {
                    double distPx = Math.hypot(slot.x - refX, slot.y - refY) + RNG.nextDouble() * 14.0;
                    if (prio < bestFitPrio || (prio == bestFitPrio && distPx < bestFitDistPx)) {
                        bestFitPrio = prio;
                        bestFitDistPx = distPx;
                        bestFitSlot = i;
                    }
                } else if (prio < bestSwapPrio) {
                    int depositInv = findBestDepositInvSlotFor(inv, level, player, stackItem,
                            takeForFood && !takeForBuild && !takeForTool, takeForTool);
                    if (depositInv >= 0) {
                        ItemStack depositStack = inv.getItem(depositInv);
                        int emptyChestSlot = findEmptyContainerSlot(menu, inv, depositStack);
                        if (emptyChestSlot >= 0 || slot.mayPlace(depositStack)) {
                            bestSwapPrio = prio;
                            bestSwapSlot = i;
                            bestSwapDepositInv = depositInv;
                        }
                    }
                }
            }

            if (bestFitSlot >= 0) {
                if (!ensureCursorHovered(mc, menu, bestFitSlot, 0.26f)) return;
                if (!tryAcquireContainerClick("chest-take-item")) { actionCooldown = 1; return; }
                ItemStack fitStack = menu.slots.get(bestFitSlot).getItem();
                Item takenItem = fitStack.getItem();
                int reqCount = needed.getOrDefault(takenItem, 0);
                withdrawnItemsThisTrip.add(takenItem);
                ToolKind takenTool = classifyUtilityTool(takenItem);
                if (takenTool != null && missingTools.contains(takenTool)) {
                    withdrawnToolsThisTrip.add(takenTool);
                }
                tookAnythingFromCurrentChest = true;
                // Mix occasional right-click half-stack split (button=1) into an empty bag slot with normal shift-clicks
                if (freeSlots >= 1 && fitStack.getCount() >= 8 && reqCount > 0
                        && reqCount < fitStack.getCount() * 0.60 && RNG.nextFloat() < 0.22f) {
                    int emptyBagMenu = findEmptyPlayerMenuSlot(menu, inv, fitStack);
                    if (emptyBagMenu >= 0) {
                        cursorSwapPlayerMenuSlot = emptyBagMenu;
                        cursorSwapChestMenuSlot = -1;
                        mc.gameMode.handleContainerInput(menu.containerId, bestFitSlot, 1, ContainerInput.PICKUP, player);
                        actionCooldown = postClickDelayTicks(menu, bestFitSlot, 0.22f);
                        return;
                    }
                }
                // Mix double-click stack gather (PICKUP -> PICKUP_ALL) when multiple partial stacks exist in chest
                if (freeSlots >= 1 && fitStack.getCount() < fitStack.getMaxStackSize() && RNG.nextFloat() < 0.22f) {
                    int matchingPartials = 0;
                    for (int s = 0; s < menu.slots.size(); s++) {
                        Slot sl = menu.slots.get(s);
                        if (sl.container != inv && sl.getItem().is(takenItem) && sl.getItem().getCount() < sl.getItem().getMaxStackSize()) {
                            matchingPartials++;
                        }
                    }
                    int emptyBagMenu = matchingPartials >= 2 ? findEmptyPlayerMenuSlot(menu, inv, fitStack) : -1;
                    if (emptyBagMenu >= 0) {
                        cursorSwapPlayerMenuSlot = emptyBagMenu;
                        cursorSwapChestMenuSlot = -1;
                        pendingPickupAll = true;
                        pickupAllSlot = bestFitSlot;
                        mc.gameMode.handleContainerInput(menu.containerId, bestFitSlot, 0, ContainerInput.PICKUP, player);
                        actionCooldown = humanUiDelayTicks(2, 4, 0.08f, 5, 7);
                        return;
                    }
                }
                mc.gameMode.handleContainerInput(menu.containerId, bestFitSlot, 0, ContainerInput.QUICK_MOVE, player);
                // Distance-scaled Fitts' Law chest click pacing (far cross-chest slots take longer than adjacent ones)
                actionCooldown = postClickDelayTicks(menu, bestFitSlot, 0.26f);
                return;
            }

            if (bestSwapSlot >= 0 && bestSwapDepositInv >= 0) {
                int depositMenuSlot = findMenuSlotForPlayerInv(menu, inv, bestSwapDepositInv);
                if (depositMenuSlot >= 0) {
                    ItemStack depositStack = inv.getItem(bestSwapDepositInv);
                    Item depositItem = depositStack.getItem();
                    Item takeItem = menu.slots.get(bestSwapSlot).getItem().getItem();
                    int emptyChestSlot = findEmptyContainerSlot(menu, inv, depositStack);
                    if (emptyChestSlot >= 0) {
                        if (!ensureCursorHovered(mc, menu, depositMenuSlot, 0.24f)) return;
                        if (!tryAcquireContainerClick("chest-deposit-quick")) { actionCooldown = 1; return; }
                        depositedItemsThisTrip.add(depositItem);
                        lootBlockedDepositSlots.add(bestSwapDepositInv);
                        mc.gameMode.handleContainerInput(menu.containerId, depositMenuSlot, 0, ContainerInput.QUICK_MOVE, player);
                        actionCooldown = postClickDelayTicks(menu, depositMenuSlot, 0.24f);
                        return;
                    } else if (menu.slots.get(bestSwapSlot).mayPlace(depositStack)) {
                        if (!ensureCursorHovered(mc, menu, bestSwapSlot, 0.22f)) return;
                        if (!tryAcquireContainerClick("chest-swap-pickup")) { actionCooldown = 1; return; }
                        depositedItemsThisTrip.add(depositItem);
                        withdrawnItemsThisTrip.add(takeItem);
                        ToolKind takenTool = classifyUtilityTool(takeItem);
                        if (takenTool != null && missingTools.contains(takenTool)) {
                            withdrawnToolsThisTrip.add(takenTool);
                        }
                        tookAnythingFromCurrentChest = true;
                        cursorSwapPlayerMenuSlot = depositMenuSlot;
                        cursorSwapChestMenuSlot = bestSwapSlot;
                        mc.gameMode.handleContainerInput(menu.containerId, bestSwapSlot, 0, ContainerInput.PICKUP, player);
                        actionCooldown = postClickDelayTicks(menu, bestSwapSlot, 0.22f);
                        return;
                    }
                }
            }
        }

        markChestChecked(targetChest, tookAnythingFromCurrentChest);
        phase = Phase.CLOSE_CHEST;
        phaseTicks = 0;
        actionCooldown = humanUiDelayTicks(5, 9, 0.25f, 12, 22);
    }

    private static void tickCloseChest(Minecraft mc, LocalPlayer player, ClientLevel level) {
        HumanNavigator.releaseAllKeys(mc);
        if (player.containerMenu != player.inventoryMenu) {
            if (!player.containerMenu.getCarried().isEmpty() && isSafeForInventoryClick(mc, player, false)) {
                ItemStack carried = player.containerMenu.getCarried();
                int putSlot = findEmptyContainerSlot(player.containerMenu, player.getInventory(), carried);
                if (putSlot < 0) putSlot = findEmptyPlayerMenuSlot(player.containerMenu, player.getInventory(), carried);
                if (putSlot >= 0) {
                    if (!ensureCursorHovered(mc, player.containerMenu, putSlot, 0.15f)) return;
                    if (!tryAcquireContainerClick("chest-close-putback")) { actionCooldown = 1; return; }
                    mc.gameMode.handleContainerInput(player.containerMenu.containerId, putSlot, 0, ContainerInput.PICKUP, player);
                    actionCooldown = postClickDelayTicks(player.containerMenu, putSlot, 0.15f);
                    return;
                }
            }
            cursorSwapPlayerMenuSlot = -1;
            cursorSwapChestMenuSlot = -1;
            player.closeContainer();
            GuiCursorMotion.reset();
            SleekSessionStore.saveCurrentWorld();
            actionCooldown = humanUiDelayTicks(4, 8, 0.22f, 10, 18);
            return;
        }

        Inventory inv = player.getInventory();
        int maxChestsThisTrip = Math.max(4, Math.min(8, currentTaggedChests().size()));
        if (tripPurpose == TripPurpose.DIG_LOGISTICS) {
            if (chestsOpenedThisTrip < maxChestsThisTrip && pickNextChestForCurrentTrip(level, player)) {
                return;
            }
            lastDigLogisticsAttemptTick = localTick;
            if (withdrawnItemsThisTrip.isEmpty() && withdrawnToolsThisTrip.isEmpty() && depositedItemsThisTrip.isEmpty()) {
                emptyDigLogisticsBackoffUntilTick = localTick + 260;
            }
            tripPurpose = TripPurpose.BUILD_RESTOCK;
            digTripWantsDump = false;
            phase = Phase.IDLE;
            targetChest = null;
            standSpot = null;
            tookAnythingFromCurrentChest = false;
            actionCooldown = humanUiDelayTicks(3, 6, 0.16f, 8, 14);
            HumanRhythmEngine.recordRestTicks(actionCooldown / 2);
            if (Math.abs(player.getXRot()) > 26.0f) {
                float naturalYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 8.0f;
                float naturalPitch = 4.0f + RNG.nextFloat() * 14.0f;
                HumanLookController.steerSmooth(player, naturalYaw, naturalPitch, 5.5f, 8.5f);
            }
            return;
        }
        Map<Item, Integer> stillNeeded = buildShoppingList(player, false);
        boolean stillWantsFood = needsFoodRestock(player);
        Set<ToolKind> stillMissingTools = player.hasInfiniteMaterials() ? EnumSet.noneOf(ToolKind.class) : getMissingUtilityTools(inv);
        if (chestsOpenedThisTrip < maxChestsThisTrip
                && (!stillNeeded.isEmpty() || stillWantsFood || !stillMissingTools.isEmpty())
                && (countEmptyBagSlots(inv) >= 1
                || canTopUpAnyItem(inv, stillNeeded, stillWantsFood)
                || canSwapForAnyNeeded(inv, level, player, stillNeeded, stillWantsFood, !stillMissingTools.isEmpty()))) {
            if (pickNextChestAndWalk(level, player, stillNeeded, stillWantsFood, stillMissingTools)) {
                return;
            }
        }

        if (stillNeeded.getOrDefault(Items.WATER_BUCKET, 0) > 0
                && countItemInInventory(inv, Items.WATER_BUCKET) <= 1) {
            noExtraWaterChestRetryUntilTick = localTick + 240;
        }

        // Always set post-trip cooldown when returning to IDLE; apply strong backoff if nothing was gained
        lastRestockAttemptTick = localTick;
        if (withdrawnItemsThisTrip.isEmpty() && withdrawnToolsThisTrip.isEmpty()) {
            emptyRestockBackoffUntilTick = localTick + 260;
        }

        phase = Phase.IDLE;
        targetChest = null;
        standSpot = null;
        tookAnythingFromCurrentChest = false;
        actionCooldown = humanUiDelayTicks(3, 6, 0.16f, 8, 14);
        HumanRhythmEngine.recordRestTicks(actionCooldown / 2);
        // Gentle horizon gaze re-orientation after looking down/up at chest hinges
        if (Math.abs(player.getXRot()) > 26.0f) {
            float naturalYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 8.0f;
            float naturalPitch = 4.0f + RNG.nextFloat() * 14.0f;
            HumanLookController.steerSmooth(player, naturalYaw, naturalPitch, 5.5f, 8.5f);
        }
    }

    private static boolean lastMoveUsedGlide = false;
    private static int lastUnavailableDelayedContainerId = -1;
    private static int lastUnavailableDelayedSlot = -1;

    private static void yieldToManualCursorTakeover(Minecraft mc) {
        lastMoveUsedGlide = false;
        lastUnavailableDelayedContainerId = -1;
        lastUnavailableDelayedSlot = -1;
        stop(mc, false);
        com.sleek.SleekClient.setPaused(true);
        if (mc != null && mc.player != null && mc.gui != null && mc.gui.hud != null) {
            mc.gui.hud.setOverlayMessage(
                    Component.literal("§e[Sleek] Paused (manual mouse movement)"),
                    false
            );
        }
    }

    private static boolean ensureCursorHovered(Minecraft mc, AbstractContainerMenu menu, int targetSlot, float pauseChance) {
        if (!SleekConfig.get().guiCursorGlide) {
            lastMoveUsedGlide = false;
            lastUnavailableDelayedContainerId = -1;
            lastUnavailableDelayedSlot = -1;
            return true;
        }
        if (GuiCursorMotion.wasUserTakenOver()) {
            lastMoveUsedGlide = false;
            lastUnavailableDelayedContainerId = -1;
            lastUnavailableDelayedSlot = -1;
            if (SleekConfig.get().pauseOnManualInput) {
                yieldToManualCursorTakeover(mc);
            }
            return false;
        }
        int moveTicks = computeFittsMoveTicks(menu, targetSlot, pauseChance, false);
        GuiCursorMotion.HoverState state = GuiCursorMotion.ensureSlotHover(mc, menu, targetSlot, moveTicks);
        if (GuiCursorMotion.wasUserTakenOver()) {
            lastMoveUsedGlide = false;
            lastUnavailableDelayedContainerId = -1;
            lastUnavailableDelayedSlot = -1;
            if (SleekConfig.get().pauseOnManualInput) {
                yieldToManualCursorTakeover(mc);
            }
            return false;
        }
        if (state == GuiCursorMotion.HoverState.GLIDE_STARTED) {
            lastMoveUsedGlide = true;
            lastUnavailableDelayedContainerId = -1;
            lastUnavailableDelayedSlot = -1;
            actionCooldown = Math.max(2, moveTicks);
            return false;
        }
        if (state == GuiCursorMotion.HoverState.UNAVAILABLE) {
            lastMoveUsedGlide = false;
            int cid = (menu != null) ? menu.containerId : -1;
            if (lastUnavailableDelayedContainerId != cid || lastUnavailableDelayedSlot != targetSlot) {
                lastUnavailableDelayedContainerId = cid;
                lastUnavailableDelayedSlot = targetSlot;
                actionCooldown = Math.max(2, moveTicks);
                return false;
            }
            lastUnavailableDelayedContainerId = -1;
            lastUnavailableDelayedSlot = -1;
            return true;
        }
        lastUnavailableDelayedContainerId = -1;
        lastUnavailableDelayedSlot = -1;
        lastMoveUsedGlide = true;
        return true;
    }

    private static int postClickDelayTicks(AbstractContainerMenu menu, int targetSlot, float pauseChance) {
        lastUnavailableDelayedContainerId = -1;
        lastUnavailableDelayedSlot = -1;
        if (!SleekConfig.get().guiCursorGlide || !lastMoveUsedGlide) {
            lastMoveUsedGlide = false;
            return fittsUiDelayTicks(menu, targetSlot, pauseChance);
        }
        lastMoveUsedGlide = false;
        commitFittsSlotTracking(menu, targetSlot);
        return humanUiDelayTicks(2, 4, pauseChance * 0.45f, 5, 9);
    }

    private static boolean commitFittsSlotTracking(AbstractContainerMenu menu, int targetSlot) {
        Item clickedItem = Items.AIR;
        if (menu != null && targetSlot >= 0 && targetSlot < menu.slots.size()) {
            clickedItem = menu.slots.get(targetSlot).getItem().getItem();
            lastClickedMenuSlot = targetSlot;
        }
        boolean sameItem = clickedItem != Items.AIR && clickedItem == lastClickedMenuItem;
        if (sameItem) {
            sameItemClickStreak = Math.min(5, sameItemClickStreak + 1);
        } else {
            sameItemClickStreak = 0;
            lastClickedMenuItem = clickedItem;
        }
        HumanRhythmEngine.recordAction(sameItem);
        return sameItem;
    }

    private static int fittsUiDelayTicks(AbstractContainerMenu menu, int targetSlot, float pauseChance) {
        return computeFittsMoveTicks(menu, targetSlot, pauseChance, true);
    }

    private static int computeFittsMoveTicks(AbstractContainerMenu menu, int targetSlot, float pauseChance, boolean commitTracking) {
        double distPx = 36.0;
        Item clickedItem = Items.AIR;
        boolean crossedPanels = false;
        if (menu != null && targetSlot >= 0 && targetSlot < menu.slots.size()) {
            Slot dst = menu.slots.get(targetSlot);
            clickedItem = dst.getItem().getItem();
            double x1 = 88.0;
            double y1 = 88.0;
            if (lastClickedMenuSlot >= 0 && lastClickedMenuSlot < menu.slots.size()) {
                Slot src = menu.slots.get(lastClickedMenuSlot);
                x1 = src.x;
                y1 = src.y;
                crossedPanels = src.container != dst.container;
            }
            distPx = Math.hypot(dst.x - x1, dst.y - y1);
            if (commitTracking) lastClickedMenuSlot = targetSlot;
        }
        // Consecutive stacks of the same item get natural rhythmic speedup; switching items adds a subtle scan beat
        boolean sameItem = clickedItem != Items.AIR && clickedItem == lastClickedMenuItem;
        int effStreak = sameItem ? Math.min(5, sameItemClickStreak + 1) : 0;
        if (commitTracking) {
            if (sameItem) {
                sameItemClickStreak = effStreak;
            } else {
                sameItemClickStreak = 0;
                lastClickedMenuItem = clickedItem;
            }
            HumanRhythmEngine.recordAction(sameItem);
        }

        // Fitts' Law: base motor time scales logarithmically with pixel distance across GUI slots,
        // with a realistic visual re-acquisition beat when shifting between chest grid and player inventory
        double indexOfDifficulty = Math.log1p(distPx / 18.0) / Math.log(2.0);
        double streakMult = sameItem ? Math.max(0.76, 1.0 - effStreak * 0.065) : 1.08;
        if (crossedPanels) streakMult *= 1.14;
        int fastMin = Math.max(3, (int) Math.round((2.4 + indexOfDifficulty * 2.25) * streakMult));
        int fastMax = fastMin + 2 + (distPx > 90.0 ? 2 : 1);
        float effPause = sameItem ? (pauseChance * 0.55f) : (crossedPanels ? Math.min(0.65f, pauseChance + 0.08f) : pauseChance);
        return humanUiDelayTicks(fastMin, fastMax, effPause, fastMax + 3, fastMax + 11);
    }

    private static int humanUiDelayTicks(int fastMin, int fastMax, float pauseChance, int pauseMin, int pauseMax) {
        float speedScale = 1.22f - SleekConfig.get().buildSpeed * 0.48f;
        float r = RNG.nextFloat();
        if (r < pauseChance * 0.25f) {
            return HumanRhythmEngine.exGaussianTicks((pauseMax + 2) * speedScale, 2.2, 3.8, pauseMin, pauseMax + 14);
        }
        if (r < pauseChance) {
            double mid = ((pauseMin + pauseMax) * 0.5) * speedScale;
            return HumanRhythmEngine.exGaussianTicks(mid, 1.8, 2.6, Math.max(2, pauseMin - 1), pauseMax + 6);
        }
        double median = ((fastMin + fastMax) * 0.5) * speedScale;
        return HumanRhythmEngine.exGaussianTicks(median, 1.1, 1.4, Math.max(2, fastMin), fastMax + 5);
    }

    private static int chestOpenScanTicks() {
        return chestOpenScanTicks(null, null, null);
    }

    /**
     * Hick-Hyman visual search model for opening a chest: fuller chests take longer to visually scan,
     * while chests already visited this session are recognized ~30% faster from spatial memory.
     */
    private static int chestOpenScanTicks(AbstractContainerMenu menu, Inventory inv, BlockPos chestPos) {
        int occupied = 12;
        if (menu != null && inv != null) {
            int count = 0;
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot sl = menu.slots.get(i);
                if (sl.container != inv && !sl.getItem().isEmpty()) {
                    count++;
                }
            }
            occupied = count;
        }
        boolean familiar = chestPos != null && sessionMemorizedChests.contains(chestPos);
        if (chestPos != null) {
            sessionMemorizedChests.add(chestPos.immutable());
        }
        double hickBits = Math.log1p(occupied) / Math.log(2.0); // 0..5.8 bits
        double baseMu = (6.2 + hickBits * 1.45) * (familiar ? 0.72 : 1.0);
        return HumanRhythmEngine.exGaussianTicks(baseMu, 2.1, 3.2, familiar ? 6 : 8, 30);
    }

    private static void tickWalkToWater(Minecraft mc, LocalPlayer player) {
        if (targetWaterSource == null || standSpot == null || mc.level == null) {
            stop(mc);
            return;
        }
        boolean walkFailed = false;
        if (HumanNavigator.isMoving()) {
            // If we walked from far away toward a water source whose chunk just loaded, refine to exact dry edge spot!
            if (standSpot.equals(targetWaterSource.above())
                    && mc.level.isLoaded(targetWaterSource)
                    && player.position().distanceToSqr(Vec3.atCenterOf(targetWaterSource)) <= 14.0 * 14.0) {
                BlockPos refined = findStandingSpotForWater(mc.level, player, targetWaterSource);
                if (refined != null) {
                    standSpot = refined;
                    HumanNavigator.navigateToPrecise(mc.level, player, standSpot);
                }
            }
            if (!HumanNavigator.tick(mc)) return;
            walkFailed = HumanNavigator.didLastWalkFail();
        }
        double waterReach = ReachCheck.getPlaceReach(REACH);
        double faceDist = ReachCheck.closestFaceDist(player.getEyePosition(), mc.level, targetWaterSource);
        if (faceDist > waterReach - 0.10) {
            // Arrived slightly outside scoop reach (or near distant target) -> refine exact edge spot once more
            BlockPos refined = mc.level.isLoaded(targetWaterSource)
                    ? findStandingSpotForWater(mc.level, player, targetWaterSource) : null;
            if (refined != null && (!refined.equals(standSpot) || !HumanNavigator.getPlayerFeetPos(player).equals(refined))
                    && HumanNavigator.navigateToPrecise(mc.level, player, refined)) {
                standSpot = refined;
                return;
            }
            badWaterSourceUntilTick.put(targetWaterSource.immutable(), localTick + 220);
            stop(mc);
            return;
        }
        HumanNavigator.releaseAllKeys(mc);
        phase = Phase.SCOOP_REFILL_WATER;
        phaseTicks = 0;
        aimStarted = false;
        settleTicks = 0;
    }

    private static void tickScoopRefillWater(Minecraft mc, LocalPlayer player, ClientLevel level) {
        HumanNavigator.releaseAllKeys(mc);
        if (player.isInWater() && standSpot != null) {
            HumanNavigator.holdStationInWater(mc, player, standSpot.getX() + 0.5, standSpot.getZ() + 0.5, 0.18);
            if (!player.onGround() && (player.isUnderWater() || player.getY() < standSpot.getY() + 0.12)) {
                mc.options.keyJump.setDown(true);
            }
        } else if (!StationaryGate.isPlacementReady(player, false)) {
            HumanNavigator.applyIceBrakeIfSliding(mc, player, false, false);
        }
        if (targetWaterSource == null || !level.getFluidState(targetWaterSource).isSource() || phaseTicks > 90) {
            if (targetWaterSource != null) {
                badWaterSourceUntilTick.put(targetWaterSource.immutable(), localTick + 220);
            }
            stop(mc);
            return;
        }

        Inventory inv = player.getInventory();
        int nowFilledTop = countItemInInventory(inv, Items.WATER_BUCKET);
        int desiredWaterTop = getDesiredWaterBucketsTotal(player, level);
        if (nowFilledTop > waterBucketsBeforeRefill) {
            int nextEmpty = (nowFilledTop < desiredWaterTop) ? findScoopableHotbarBucketSlot(inv) : -1;
            if (nextEmpty >= 0) {
                refillBucketSlot = nextEmpty;
                waterBucketsBeforeRefill = nowFilledTop;
                phaseTicks = 0;
            } else {
                phase = Phase.IDLE;
                targetWaterSource = null;
                standSpot = null;
                refillBucketSlot = -1;
                lastRestockAttemptTick = localTick - 80;
                HumanLookController.clear();
                return;
            }
        }

        int emptySlot = findScoopableHotbarBucketSlot(inv);
        if (refillBucketSlot >= 0 && refillBucketSlot < 9) {
            ItemStack cur = inv.getItem(refillBucketSlot);
            if (cur.is(Items.BUCKET) && (cur.getCount() == 1 || countEmptyBagSlots(inv) >= 1)) {
                emptySlot = refillBucketSlot;
            }
        }
        if (emptySlot < 0) {
            stop(mc);
            return;
        }
        if (inv.getSelectedSlot() != emptySlot) {
            if (HumanHotbarController.stepTowardSlot(player, emptySlot)) {
                actionCooldown = HumanRhythmEngine.exGaussianTicks(2.6, 0.7, 0.9, 2, 5);
            }
            return;
        }

        if (!aimStarted || !HumanLookController.isActive()) {
            double jitter = aimStarted ? 0.12 : 0.20;
            Vec3 aim = new Vec3(
                    targetWaterSource.getX() + 0.5 + (RNG.nextDouble() - 0.5) * jitter,
                    targetWaterSource.getY() + 0.80,
                    targetWaterSource.getZ() + 0.5 + (RNG.nextDouble() - 0.5) * jitter
            );
            HumanLookController.aimAt(aim);
            aimStarted = true;
            settleTicks = 0;
        }

        // Check look readiness BEFORE ticking HumanLookController so hold-twitch doesn't queue counts on click tick
        boolean lookReady = (player.isInWater() || !player.onGround())
                ? HumanLookController.isAirborneTrackingReady()
                : HumanLookController.isFullySettled(2.5f);
        if (lookReady) {
            Vec3 eye = player.getEyePosition();
            Vec3 lookVec = player.getViewVector(1.0f);
            double scoopReach = ReachCheck.getPlaceReach(4.4);
            BlockHitResult fluidHit = level.clip(new ClipContext(
                    eye, eye.add(lookVec.scale(scoopReach)), ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player
            ));
            BlockPos hitPos = fluidHit.getType() == HitResult.Type.BLOCK ? fluidHit.getBlockPos() : null;
            boolean validPoolSource = hitPos != null
                    && level.getFluidState(hitPos).isSource()
                    && (hitPos.equals(targetWaterSource)
                        || (hitPos.distManhattan(targetWaterSource) <= 2 && isInfiniteWaterSource(level, hitPos)))
                    && ReachCheck.isPointWithinFaceReach(eye, fluidHit.getLocation(), hitPos,
                    level.getBlockState(hitPos), level, fluidHit.getDirection(), scoopReach);
            if (validPoolSource) {
                int neededSettle = player.isInWater() ? 1 : 2;
                boolean stationaryReady = player.isInWater() || StationaryGate.isPlacementReady(player, false);
                if (!stationaryReady && !player.isInWater()) {
                    HumanNavigator.applyIceBrakeIfSliding(mc, player, false, false);
                }
                if (stationaryReady && ++settleTicks >= neededSettle) {
                    // Pass fluidHit (already reach-verified) instead of mc.hitResult, which hits the
                    // solid pool floor/wall behind the water and often exceeds strict 3.0-block reach.
                    InteractionResult res = HumanPlacer.performLegitUseItemOn(
                            mc, player, fluidHit, true, true, ClickArbiter.Source.SURVIVAL_SUPPLY);
                    if (res.consumesAction()) {
                        settleTicks = 0;
                        actionCooldown = HumanRhythmEngine.exGaussianTicks(4.8, 1.0, 1.3, 4, 9);
                        return;
                    }
                }
                return;
            } else {
                // If we ended up outside reach, step closer instead of endlessly re-aiming
                if (ReachCheck.closestFaceDist(eye, level, targetWaterSource) > scoopReach - 0.05) {
                    BlockPos refined = findStandingSpotForWater(level, player, targetWaterSource);
                    if (refined != null && HumanNavigator.navigateToPrecise(level, player, refined)) {
                        standSpot = refined;
                        phase = Phase.WALK_TO_WATER;
                        phaseTicks = 0;
                        aimStarted = false;
                        settleTicks = 0;
                        return;
                    }
                }
                HumanLookController.clear();
                settleTicks = 0;
            }
        }
        HumanLookController.tick(player);
    }

    private static BlockPos[] findBestTaggedWaterSource(ClientLevel level, LocalPlayer player) {
        Set<BlockPos> tagged = currentTaggedWaterSources();
        if (tagged.isEmpty()) return null;
        badWaterSourceUntilTick.entrySet().removeIf(e -> localTick >= e.getValue());

        List<BlockPos> sorted = new ArrayList<>(tagged);
        sorted.sort(Comparator.comparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        for (BlockPos waterPos : sorted) {
            if (BlueprintManager.isOccupiedByBlueprint(waterPos)) continue;
            Long blockedUntil = badWaterSourceUntilTick.get(waterPos);
            if (blockedUntil != null && localTick < blockedUntil) continue;
            if (level.isLoaded(waterPos)) {
                if (!level.getBlockState(waterPos).is(Blocks.WATER) || !level.getFluidState(waterPos).isSource()) {
                    continue;
                }
                BlockPos stand = findStandingSpotForWater(level, player, waterPos);
                if (stand != null) {
                    return new BlockPos[]{waterPos, stand};
                }
                badWaterSourceUntilTick.put(waterPos.immutable(), localTick + 160);
            } else {
                // Distant unloaded water source: horizon A* navigates toward it and refines exact edge once loaded!
                return new BlockPos[]{waterPos, waterPos.above()};
            }
        }
        return null;
    }

    private static BlockPos findStandingSpotForWater(ClientLevel level, LocalPlayer player, BlockPos waterPos) {
        BlockPos origin = HumanNavigator.getPlayerFeetPos(player);
        record Spot(BlockPos pos, double dSq) {}
        List<Spot> spots = new ArrayList<>();

        for (int dy = -1; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int hSq = dx * dx + dz * dz;
                    if (hSq < 1 || hSq > 9) continue;
                    BlockPos stand = waterPos.offset(dx, dy, dz);
                    boolean dry = HumanNavigator.isWalkableSpot(level, stand);
                    boolean shallowWet = !dry && HumanNavigator.isShallowSurfaceWaterSpot(level, stand);
                    if (!dry && !shallowWet) continue;

                    Vec3 eye = new Vec3(stand.getX() + 0.5, stand.getY() + EYE_HEIGHT, stand.getZ() + 0.5);
                    Vec3 center = new Vec3(waterPos.getX() + 0.5, waterPos.getY() + 0.80, waterPos.getZ() + 0.5);
                    double fullWaterReach = Math.min(3.85, ReachCheck.getPlaceReach(3.85));
                    double safeWaterReach = Math.max(2.0, fullWaterReach - 0.15);
                    if (eye.distanceToSqr(center) > safeWaterReach * safeWaterReach) continue;

                    BlockHitResult clip = level.clip(new ClipContext(
                            eye, center.add(center.subtract(eye).normalize().scale(0.15)),
                            ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player
                    ));
                    if (clip.getType() != HitResult.Type.BLOCK || !clip.getBlockPos().equals(waterPos)) continue;
                    if (!ReachCheck.isPointWithinFaceReach(eye, clip.getLocation(), waterPos,
                            level.getBlockState(waterPos), level, clip.getDirection(), fullWaterReach)) {
                        continue;
                    }

                    double dSq = player.position().distanceToSqr(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5)
                            + (shallowWet ? 25.0 : 0.0);
                    spots.add(new Spot(stand, dSq));
                }
            }
        }
        spots.sort(Comparator.comparingDouble(Spot::dSq));

        for (int i = 0; i < Math.min(6, spots.size()); i++) {
            BlockPos stand = spots.get(i).pos();
            if (stand.equals(origin)) return stand;
            if (origin.distSqr(stand) > HumanNavigator.MAX_ASTAR_RANGE * HumanNavigator.MAX_ASTAR_RANGE) {
                if (HumanNavigator.canAttemptLongRangeWalk(level, origin, stand)) return stand;
                continue;
            }
            if (HumanNavigator.computeAStarPath(level, origin, stand) != null) {
                return stand;
            }
        }
        return null;
    }

    private static BlockPos[] findNearbyInfiniteWaterSource(ClientLevel level, LocalPlayer player) {
        BlockPos origin = HumanNavigator.getPlayerFeetPos(player);
        record WaterCand(BlockPos waterPos, double dSq) {}
        List<WaterCand> candidates = new ArrayList<>();

        int radius = 22;
        for (int dy = -6; dy <= 5; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dz * dz > radius * radius) continue;
                    BlockPos p = origin.offset(dx, dy, dz);
                    Long blockedUntil = badWaterSourceUntilTick.get(p);
                    if (blockedUntil != null && localTick < blockedUntil) continue;
                    if (!isInfiniteWaterSource(level, p)) continue;

                    double dSq = player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
                    candidates.add(new WaterCand(p, dSq));
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(WaterCand::dSq));

        // Limit attempts per spatial cluster so one fenced/blocked pond cannot starve all candidates
        Map<BlockPos, Integer> clusterTries = new HashMap<>();
        int tested = 0;
        for (int i = 0; i < candidates.size() && tested < 48; i++) {
            BlockPos waterPos = candidates.get(i).waterPos();
            BlockPos cluster = new BlockPos(waterPos.getX() >> 2, waterPos.getY() >> 2, waterPos.getZ() >> 2);
            int tries = clusterTries.getOrDefault(cluster, 0);
            if (tries >= 3) continue;
            clusterTries.put(cluster, tries + 1);
            tested++;
            BlockPos stand = findStandingSpotForWater(level, player, waterPos);
            if (stand != null) {
                return new BlockPos[]{waterPos, stand};
            }
        }
        return null;
    }

    // ---------------- Planning & Helpers ----------------

    private static boolean needsFoodRestock(LocalPlayer player) {
        if (!SleekConfig.get().autoEat) return false;
        int totalFood = 0;
        Inventory inv = player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (isSafeFood(st)) totalFood += st.getCount();
        }
        return totalFood < 16;
    }

    private static int getDesiredWaterBucketsTotal(LocalPlayer player, ClientLevel level) {
        int remainingWater = 0;
        if (player != null && level != null && BlueprintManager.hasPlacement()) {
            remainingWater = BlueprintManager.getActiveLayerRemainingCounts(player, level)
                    .getOrDefault(Items.WATER_BUCKET, 0);
        }
        int clutchReserve = (player != null && level != null && SleekConfig.get().waterBucketClutch
                && !player.getAbilities().invulnerable && !level.dimension().equals(Level.NETHER)) ? 1 : 0;
        return Math.min(4, remainingWater + clutchReserve);
    }

    private static ToolKind classifyUtilityTool(Item item) {
        if (item == null || item == Items.AIR) return null;
        String id = item.toString();
        if (id.endsWith("_pickaxe") || id.endsWith(":pickaxe")) return ToolKind.PICKAXE;
        if (id.endsWith("_axe") || id.endsWith(":axe")) return ToolKind.AXE;
        if (id.endsWith("_shovel") || id.endsWith(":shovel")) return ToolKind.SHOVEL;
        return null;
    }

    private static boolean isFunctionalUtilityTool(ItemStack st, ToolKind kind) {
        if (st == null || st.isEmpty()) return false;
        if (classifyUtilityTool(st.getItem()) != kind) return false;
        return !st.isDamageableItem() || (st.getMaxDamage() - st.getDamageValue() > 8);
    }

    private static Set<ToolKind> getMissingUtilityTools(Inventory inv) {
        EnumSet<ToolKind> missing = EnumSet.of(ToolKind.PICKAXE, ToolKind.AXE, ToolKind.SHOVEL);
        missing.removeAll(withdrawnToolsThisTrip);
        if (inv == null || missing.isEmpty()) return missing;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            ToolKind kind = classifyUtilityTool(st.getItem());
            if (kind != null && missing.contains(kind) && isFunctionalUtilityTool(st, kind)) {
                missing.remove(kind);
                if (missing.isEmpty()) break;
            }
        }
        return missing;
    }

    private static float scoreUtilityTool(ItemStack st) {
        String id = st.getItem().toString();
        float tier = 1.0f;
        if (id.contains("netherite")) tier = 60.0f;
        else if (id.contains("diamond")) tier = 50.0f;
        else if (id.contains("iron")) tier = 35.0f;
        else if (id.contains("stone")) tier = 20.0f;
        else if (id.contains("golden")) tier = 15.0f;
        else if (id.contains("wooden")) tier = 10.0f;
        if (st.isEnchanted()) tier += 12.0f;
        if (st.isDamageableItem() && st.getMaxDamage() > 0) {
            float durFrac = (st.getMaxDamage() - st.getDamageValue()) / (float) st.getMaxDamage();
            tier += durFrac * 8.0f;
        }
        return tier;
    }

    private static void markChestChecked(BlockPos chestPos, boolean tookSomething) {
        if (chestPos == null) return;
        checkedThisTrip.add(chestPos);
        chestRevisitCooldownUntil.put(chestPos.immutable(), localTick + (tookSomething ? 100L : 240L));
    }

    private static boolean hasAnySafeFoodInInventory(Inventory inv) {
        for (int i = 0; i < 36; i++) {
            if (isSafeFood(inv.getItem(i))) return true;
        }
        return false;
    }

    private static long computeMenuFingerprint(AbstractContainerMenu menu) {
        long h = 0x9E3779B97F4A7C15L;
        ItemStack carried = menu.getCarried();
        if (!carried.isEmpty()) {
            h = (h * 31L) ^ ((long) Item.getId(carried.getItem()) << 16) ^ carried.getCount();
        }
        for (int i = 0, n = menu.slots.size(); i < n; i++) {
            ItemStack st = menu.slots.get(i).getItem();
            if (!st.isEmpty()) {
                h = (h * 31L) ^ ((long) i << 32) ^ ((long) Item.getId(st.getItem()) << 8) ^ st.getCount();
            }
        }
        return h;
    }

    /**
     * Builds a layer-scoped shopping list containing ONLY items needed for the current active layer,
     * plus essential survival utilities (scaffolding, water/empty buckets, temp solid blocks).
     * Essential tools (pickaxe, axe, shovel) and food are handled alongside this list.
     */
    private static Map<Item, Integer> buildShoppingList(LocalPlayer player, boolean bulkWhileOpen) {
        Map<Item, Integer> shopping = new HashMap<>();
        Inventory inv = player.getInventory();
        Map<Item, Integer> owned = countAllInventoryItems(inv);

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        int clutchBuffer = (level != null && SleekConfig.get().waterBucketClutch
                && !player.getAbilities().invulnerable && !level.dimension().equals(Level.NETHER)) ? 1 : 0;
        boolean creative = player.hasInfiniteMaterials();

        int freeSlots = countEmptyBagSlots(inv);
        Map<Item, Integer> activeLayerCounts = level != null
                ? BlueprintManager.getActiveLayerRemainingCounts(player, level)
                : Collections.emptyMap();
        Set<ToolKind> missingTools = creative ? EnumSet.noneOf(ToolKind.class) : getMissingUtilityTools(inv);

        int missingActiveTypes = 0;
        for (Map.Entry<Item, Integer> entry : activeLayerCounts.entrySet()) {
            if (entry.getValue() <= 0) continue;
            Item item = entry.getKey();
            if (depositedItemsThisTrip.contains(item)) continue;
            int rawHave = owned.getOrDefault(item, 0);
            int have = (item == Items.WATER_BUCKET) ? Math.max(0, rawHave - clutchBuffer) : rawHave;
            if (have == 0) missingActiveTypes++;
        }

        boolean canRefillWaterLocally = !creative
                && level != null
                && !level.dimension().equals(Level.NETHER)
                && owned.getOrDefault(Items.BUCKET, 0) > 0
                && !currentTaggedWaterSources().isEmpty();

        int waterRemaining = 0;
        for (Map.Entry<Item, Integer> entry : activeLayerCounts.entrySet()) {
            Item item = entry.getKey();
            int layerRemaining = entry.getValue();
            if (layerRemaining <= 0) continue;
            if (item == Items.WATER_BUCKET) {
                waterRemaining = layerRemaining;
                if (canRefillWaterLocally) continue;
            }
            if (depositedItemsThisTrip.contains(item)) continue;
            int rawHave = owned.getOrDefault(item, 0);
            int have = (item == Items.WATER_BUCKET) ? Math.max(0, rawHave - clutchBuffer) : rawHave;
            int maxStack = Math.max(1, new ItemStack(item).getMaxStackSize());
            int minComfortable = Math.max(1, Math.round(maxStack * SleekConfig.get().restockThreshold));

            int desiredTarget;
            if (creative) {
                desiredTarget = 1;
            } else if (maxStack == 1) {
                if (item == Items.WATER_BUCKET) {
                    desiredTarget = Math.min(layerRemaining, bulkWhileOpen ? 3 : 2);
                } else {
                    int otherMissing = Math.max(0, missingActiveTypes - (have == 0 ? 1 : 0)) + missingTools.size();
                    int usableSlots = Math.max(1, have + Math.max(0, freeSlots - otherMissing));
                    if (item == Items.LAVA_BUCKET) {
                        desiredTarget = Math.min(layerRemaining, Math.min(bulkWhileOpen ? 6 : 4, usableSlots));
                    } else {
                        int batchCap = bulkWhileOpen ? 10 : 6;
                        desiredTarget = Math.min(layerRemaining, Math.min(batchCap, usableSlots));
                    }
                }
            } else if (bulkWhileOpen) {
                desiredTarget = Math.min(layerRemaining, maxStack * 3);
            } else {
                // Request everything the active layer needs (up to 3 stacks) whenever below threshold or empty
                desiredTarget = Math.min(layerRemaining, maxStack * 3);
            }

            boolean belowTrigger = (have == 0)
                    || (bulkWhileOpen && have < desiredTarget)
                    || (!bulkWhileOpen && have < Math.min(desiredTarget, minComfortable));
            if (have < desiredTarget && belowTrigger) {
                shopping.put(item, creative ? 1 : (desiredTarget - have));
            }
        }

        // Keep 1 clutch water bucket if enabled (non-Nether) even when the active layer has no water blocks
        if (!creative && level != null && !level.dimension().equals(Level.NETHER)
                && clutchBuffer > 0 && owned.getOrDefault(Items.WATER_BUCKET, 0) == 0
                && !canRefillWaterLocally && !depositedItemsThisTrip.contains(Items.WATER_BUCKET)) {
            shopping.merge(Items.WATER_BUCKET, 1, Integer::sum);
        }

        // Request empty Buckets when active-layer Water Work or clutch needs more buckets than owned
        if (!creative && level != null && !level.dimension().equals(Level.NETHER)
                && (waterRemaining > 0 || (clutchBuffer > 0 && owned.getOrDefault(Items.WATER_BUCKET, 0) == 0))
                && !depositedItemsThisTrip.contains(Items.BUCKET)) {
            int rawWater = owned.getOrDefault(Items.WATER_BUCKET, 0);
            int rawEmpty = owned.getOrDefault(Items.BUCKET, 0);
            int desiredBucketsTotal = Math.min(3, waterRemaining + clutchBuffer);
            if (rawWater + rawEmpty < desiredBucketsTotal) {
                shopping.put(Items.BUCKET, desiredBucketsTotal - (rawWater + rawEmpty));
            }
        }

        // Always keep Scaffolding stocked when bamboo scaffolding is enabled
        if (SleekConfig.get().useBambooScaffolding && !depositedItemsThisTrip.contains(Items.SCAFFOLDING)) {
            int scaffHave = owned.getOrDefault(Items.SCAFFOLDING, 0);
            int minScaff = creative ? 1 : 32;
            if (scaffHave < minScaff) {
                shopping.put(Items.SCAFFOLDING, creative ? 1 : (64 - scaffHave));
            }
        }

        // Keep 1 small stack of temp solid blocks if enabled and none usable in bag
        if (SleekConfig.get().useTempSolidBlocks && !creative && level != null
                && findUsableTempSolidItem(player, level, true) == null) {
            Map<BlockPos, Map<Item, Integer>> mem = currentChestMemory();
            boolean pickedTemp = false;
            for (Map<Item, Integer> contents : mem.values()) {
                for (Item tempCand : SAFE_TEMP_SOLID_ITEMS) {
                    if (contents.getOrDefault(tempCand, 0) > 0 && !depositedItemsThisTrip.contains(tempCand)) {
                        BlockState st = Block.byItem(tempCand).defaultBlockState();
                        if (!SleekConfig.get().cleanupTempSolidBlocks || hasFunctionalToolForBlock(inv, st, true)) {
                            shopping.put(tempCand, Math.min(32, contents.getOrDefault(tempCand, 0)));
                            pickedTemp = true;
                            break;
                        }
                    }
                }
                if (pickedTemp) break;
            }
        }

        return shopping;
    }

    private static boolean canSwapForAnyNeeded(Inventory inv, ClientLevel level, LocalPlayer player,
                                               Map<Item, Integer> needed, boolean wantsFood, boolean wantsTool) {
        for (Item item : needed.keySet()) {
            if (findBestDepositInvSlotFor(inv, level, player, item, false, false) >= 0) return true;
        }
        if (wantsTool && findBestDepositInvSlotFor(inv, level, player, Items.DIAMOND_PICKAXE, false, true) >= 0) {
            return true;
        }
        if (wantsFood && findBestDepositInvSlotFor(inv, level, player, Items.BREAD, true, false) >= 0) {
            return true;
        }
        return false;
    }

    public static boolean hasFunctionalToolForBlock(Inventory inv, BlockState state, boolean allowBag) {
        if (inv == null || state == null) return false;
        if (!state.requiresCorrectToolForDrops()) return true;
        int limit = allowBag ? 36 : 9;
        for (int i = 0; i < limit; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            if (st.isCorrectToolForDrops(state)
                    && (!st.isDamageableItem() || st.getMaxDamage() - st.getDamageValue() > 4)) {
                return true;
            }
        }
        return false;
    }

    public static Item findBestToolItemForState(Inventory inv, BlockState state, boolean allowBag) {
        if (inv == null || state == null) return null;
        int limit = allowBag ? 36 : 9;
        Item bestItem = null;
        float bestSpeed = 1.4f;
        for (int i = 0; i < limit; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || st.getItem().toString().contains("sword")) continue;
            if (st.isDamageableItem() && st.getMaxDamage() - st.getDamageValue() <= 4) continue;
            float spd = st.getItem().getDestroySpeed(st, state);
            if (state.requiresCorrectToolForDrops() && !st.isCorrectToolForDrops(state)) continue;
            if (spd > bestSpeed) {
                bestSpeed = spd;
                bestItem = st.getItem();
            }
        }
        return bestItem;
    }

    /**
     * Returns a tool from the main inventory (slots 9–35) if it mines {@code state} meaningfully
     * faster (or is the required drop tool) compared to anything currently on the hotbar (slots 0–8).
     */
    public static Item findBetterToolInBag(ClientLevel level, BlockPos pos, Inventory inv, BlockState state) {
        if (inv == null || state == null) return null;
        if (level != null && pos != null && state.getDestroySpeed(level, pos) == 0.0f) return null;

        float bestHotbarScore = 1.0f;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || st.getItem().toString().contains("sword")) continue;
            if (st.isDamageableItem() && st.getMaxDamage() - st.getDamageValue() <= 4) continue;
            float spd = st.getItem().getDestroySpeed(st, state);
            float score = spd + (st.isCorrectToolForDrops(state) ? 20.0f : 0.0f);
            if (score > bestHotbarScore) bestHotbarScore = score;
        }

        Item bestBagItem = null;
        float bestBagScore = bestHotbarScore + 0.5f;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || st.getItem().toString().contains("sword")) continue;
            if (st.isDamageableItem() && st.getMaxDamage() - st.getDamageValue() <= 4) continue;
            float spd = st.getItem().getDestroySpeed(st, state);
            boolean correctTool = st.isCorrectToolForDrops(state);
            if (!correctTool && spd <= 1.5f) continue;
            float score = spd + (correctTool ? 20.0f : 0.0f);
            if (score > bestBagScore && !isHotbarSwapOnCooldown(st.getItem())) {
                bestBagScore = score;
                bestBagItem = st.getItem();
            }
        }
        return bestBagItem;
    }

    public static Item findUsableTempSolidItem(LocalPlayer player, ClientLevel level, boolean allowBag) {
        if (player == null || !SleekConfig.get().useTempSolidBlocks) return null;
        Inventory inv = player.getInventory();
        boolean creative = player.hasInfiniteMaterials();
        boolean needBreakTool = !creative && SleekConfig.get().cleanupTempSolidBlocks;
        Map<Item, Integer> owned = countAllInventoryItems(inv);
        Map<Item, Integer> remaining = new HashMap<>();
        for (MaterialTracker.MaterialEntry entry : MaterialTracker.computeLiveMaterials()) {
            if (entry.remainingToPlace() > 0) {
                remaining.merge(entry.item(), entry.remainingToPlace(), Integer::sum);
            }
        }

        // Pass 0: unused spare blocks | Pass 1: surplus beyond remaining | Pass 2: borrow blocks when auto-cleanup recovers them
        int maxPasses = needBreakTool ? 3 : 2;
        Item singleFallback = null;
        for (int pass = 0; pass < maxPasses; pass++) {
            for (Item cand : SAFE_TEMP_SOLID_ITEMS) {
                if (!allowBag && findHotbarItem(inv, cand) < 0) continue;
                int have = owned.getOrDefault(cand, 0);
                if (have <= 0) continue;
                int rem = remaining.getOrDefault(cand, 0);
                if (!creative) {
                    if (pass == 0 && rem > 0) continue;
                    if (pass == 1 && have <= rem + 1) continue;
                    if (pass == 2 && have < 2) continue;
                }
                BlockState st = Block.byItem(cand).defaultBlockState();
                if (needBreakTool && !hasFunctionalToolForBlock(inv, st, true)) continue;
                if (creative || have >= 3) return cand;
                if (singleFallback == null) singleFallback = cand;
            }
            if (singleFallback != null) return singleFallback;
        }
        return null;
    }

    public static int countTempSolidItems(Inventory inv, Item tempItem) {
        if (inv == null || tempItem == null || tempItem == Items.AIR) return 0;
        return countItemInInventory(inv, tempItem);
    }

    private static int findKeepWaterSlot(Inventory inv, ClientLevel level) {
        boolean needKeepWater = SleekConfig.get().waterBucketClutch
                || (level != null && BlueprintManager.hasRemainingWaterWork(level));
        if (!needKeepWater) return -1;
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).is(Items.WATER_BUCKET)) return i;
        }
        return -1;
    }

    private static int findKeepScaffoldingSlot(Inventory inv) {
        if (!SleekConfig.get().useBambooScaffolding) return -1;
        int best = -1;
        int bestCount = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(Items.SCAFFOLDING) && st.getCount() > bestCount) {
                bestCount = st.getCount();
                best = i;
            }
        }
        return best;
    }

    private static int findKeepFoodSlot(Inventory inv) {
        if (!SleekConfig.get().autoEat) return -1;
        int best = -1;
        int bestCount = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (isSafeFood(st) && st.getCount() > bestCount) {
                bestCount = st.getCount();
                best = i;
            }
        }
        return best;
    }

    private static boolean isToolOrWeaponGear(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (stack.has(DataComponents.TOOL)
                || stack.has(DataComponents.WEAPON)
                || stack.has(DataComponents.EQUIPPABLE)) {
            return true;
        }
        if (stack.isEnchanted()
                || stack.getItem() instanceof BundleItem
                || !stack.getItem().canFitInsideContainerItems()
                || Block.byItem(stack.getItem()) instanceof ShulkerBoxBlock) {
            return true;
        }
        String id = stack.getItem().toString();
        return id.contains("sword") || id.contains("pickaxe") || id.contains("axe")
                || id.contains("shovel") || id.contains("hoe") || id.contains("bow")
                || id.contains("crossbow") || id.contains("trident") || id.contains("mace")
                || id.contains("shears") || id.contains("totem") || id.contains("shield")
                || id.contains("flint_and_steel") || id.contains("ender_pearl")
                || id.contains("firework_rocket") || id.contains("elytra")
                || id.contains("spyglass") || id.contains("brush") || id.contains("fishing_rod");
    }

    private static int findBestDepositInvSlotFor(Inventory inv, ClientLevel level, LocalPlayer player,
                                                 Item wantedItem, boolean isFoodWant, boolean isToolWant) {
        int keepWaterSlot = findKeepWaterSlot(inv, level);
        int keepScaffSlot = findKeepScaffoldingSlot(inv);
        int keepFoodSlot = findKeepFoodSlot(inv);

        boolean haveWanted = !isFoodWant && !isToolWant && hasItemInInventory(inv, wantedItem);
        Set<Item> immediateDry = BlueprintManager.getImmediateLayerDryItems(player, level);
        Set<Item> activeLayer = BlueprintManager.getActiveLayerItems(player, level);
        boolean dryPending = !immediateDry.isEmpty();

        int wantedUrgency;
        if (isToolWant) wantedUrgency = 4;
        else if (!isFoodWant && !haveWanted && immediateDry.contains(wantedItem)) wantedUrgency = 5;
        else if (!isFoodWant && !haveWanted && activeLayer.contains(wantedItem)) wantedUrgency = 4;
        else if (isFoodWant) wantedUrgency = hasAnySafeFoodInInventory(inv) ? 3 : 4;
        else if (!haveWanted) wantedUrgency = 2; // missing utility/block: only displace finished/non-active leftovers
        else wantedUrgency = 1; // top-up of item already carried only replaces Tier 0 unused items

        Map<Item, Integer> remainingMap = new HashMap<>();
        for (MaterialTracker.MaterialEntry e : MaterialTracker.computeLiveMaterials()) {
            remainingMap.put(e.item(), e.remainingToPlace());
        }
        Map<Item, Integer> invSlotCounts = new HashMap<>();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) invSlotCounts.merge(st.getItem(), 1, Integer::sum);
        }

        boolean keepOneEmptyBucket = level != null && BlueprintManager.hasRemainingWaterWork(level)
                && !hasSpendableWaterBucket(player, level) && wantedItem != Items.WATER_BUCKET;

        int bestSlot = -1;
        int bestTier = Integer.MAX_VALUE;
        int bestSecondary = Integer.MAX_VALUE;

        for (int i = 0; i < 36; i++) {
            if (i == keepWaterSlot || i == keepScaffSlot || i == keepFoodSlot) continue;
            if (lootBlockedDepositSlots.contains(i)) continue;
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || st.is(wantedItem)) continue;
            Item item = st.getItem();
            if (withdrawnItemsThisTrip.contains(item) && (activeLayer.contains(item) || wantedUrgency < 5)) continue;
            if (isToolOrWeaponGear(st)) continue;

            int slotDupes = invSlotCounts.getOrDefault(item, 0);
            if (item == Items.BUCKET && keepOneEmptyBucket && slotDupes <= 1) continue;

            int remaining = remainingMap.getOrDefault(item, 0);
            int tier;
            if (remaining <= 0 && !item.equals(Items.WATER_BUCKET) && !item.equals(Items.SCAFFOLDING)) {
                tier = 0;
            } else if (!activeLayer.contains(item) && !item.equals(Items.WATER_BUCKET) && !item.equals(Items.SCAFFOLDING)) {
                tier = 1;
            } else if (slotDupes >= 2) {
                tier = 2;
            } else if (activeLayer.contains(item) && !immediateDry.contains(item) && dryPending) {
                tier = 3;
            } else {
                tier = 5;
            }

            if (tier >= wantedUrgency) continue;

            // Prefer bag slots (9..35) before hotbar (0..8), unstackables / smaller stacks first within same tier
            int hotbarPenalty = (i < 9) ? 100 : 0;
            int unstackableBonus = (st.getMaxStackSize() == 1) ? 0 : st.getCount();
            int secondary = hotbarPenalty + unstackableBonus;
            if (tier < bestTier || (tier == bestTier && secondary < bestSecondary)) {
                bestTier = tier;
                bestSecondary = secondary;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private static int findEmptyContainerSlot(AbstractContainerMenu menu, Inventory inv, ItemStack candidate) {
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container != inv && s.getItem().isEmpty() && (candidate.isEmpty() || s.mayPlace(candidate))) {
                return i;
            }
        }
        return -1;
    }

    private static int findEmptyPlayerMenuSlot(AbstractContainerMenu menu, Inventory inv, ItemStack candidate) {
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container == inv && s.getItem().isEmpty() && (candidate.isEmpty() || s.mayPlace(candidate))) {
                return i;
            }
        }
        return -1;
    }

    private static int findMenuSlotForPlayerInv(AbstractContainerMenu menu, Inventory inv, int invIndex) {
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container == inv && s.getContainerSlot() == invIndex) return i;
        }
        return -1;
    }

    private static boolean canFitItem(Inventory inv, ItemStack candidate, int freeSlots) {
        if (freeSlots >= 1) return true;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && ItemStack.isSameItemSameComponents(st, candidate) && st.getCount() < st.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private static boolean canTopUpAnyItem(Inventory inv, Map<Item, Integer> needed, boolean wantsFood) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || st.getCount() >= st.getMaxStackSize()) continue;
            if (needed.getOrDefault(st.getItem(), 0) > 0) return true;
            if (wantsFood && isSafeFood(st)) return true;
        }
        return false;
    }

    private static boolean pickNextChestAndWalk(ClientLevel level, LocalPlayer player,
                                                Map<Item, Integer> needed, boolean wantsFood,
                                                Set<ToolKind> missingTools) {
        Set<BlockPos> taggedChests = currentTaggedChests();
        Map<BlockPos, Map<Item, Integer>> chestMemory = currentChestMemory();

        List<BlockPos> candidates = new ArrayList<>();
        List<BlockPos> staleMemoryCandidates = new ArrayList<>();
        for (BlockPos pos : taggedChests) {
            if (checkedThisTrip.contains(pos)) continue;
            Long badUntil = badChestUntilTick.get(pos);
            if (badUntil != null) {
                if (localTick < badUntil) continue;
                badChestUntilTick.remove(pos);
            }
            Long revisitUntil = chestRevisitCooldownUntil.get(pos);
            if (revisitUntil != null) {
                if (localTick < revisitUntil) continue;
                chestRevisitCooldownUntil.remove(pos);
            }
            if (level.isLoaded(pos)) {
                if (!isSupplyContainer(level.getBlockState(pos))) {
                    if (chestMemory.containsKey(pos)) {
                        chestMemory.remove(pos);
                        chestTamperingDetected = true;
                    }
                    continue;
                }
                if (isContainerInteractBlocked(level, pos)) continue;
            }

            Map<Item, Integer> mem = chestMemory.get(pos);
            if (mem != null && !containsAnyNeeded(mem, needed, wantsFood, missingTools)) {
                staleMemoryCandidates.add(pos);
                continue;
            }

            candidates.add(pos);
        }
        // Re-verify previously-remembered chests after 45s (900 ticks) only if completely stalled on a missing item
        if (candidates.isEmpty() && !staleMemoryCandidates.isEmpty()
                && localTick - lastChestMemoryPurgeTick >= 900) {
            lastChestMemoryPurgeTick = localTick;
            candidates.addAll(staleMemoryCandidates);
            SleekClient.debugLog("[Sleek] Re-checking {} remembered supply chest(s) for restocked items", candidates.size());
        }
        if (candidates.isEmpty()) return false;

        candidates.sort(Comparator
                .comparingInt((BlockPos p) -> chestMemory.containsKey(p) ? 0 : 1)
                .thenComparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        // Only vary chest order between two chests with the SAME memory status (never skip a known chest for an unknown one)
        if (candidates.size() >= 2
                && chestMemory.containsKey(candidates.get(0)) == chestMemory.containsKey(candidates.get(1))
                && RNG.nextFloat() < 0.22f) {
            BlockPos alt = candidates.get(1);
            candidates.set(1, candidates.get(0));
            candidates.set(0, alt);
        }

        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        for (BlockPos chestPos : candidates) {
            BlockPos spot = level.isLoaded(chestPos)
                    ? findStandingSpotForChest(level, player, chestPos)
                    : chestPos.above();
            if (spot == null) continue;

            if (!spot.equals(feetNow)) {
                if (!HumanNavigator.navigateToPrecise(level, player, spot)) continue;
            }

            targetChest = chestPos;
            standSpot = spot;
            cursorSwapPlayerMenuSlot = -1;
            cursorSwapChestMenuSlot = -1;
            phase = Phase.WALK_TO_CHEST;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            chestOpenAttemptIndex = 0;
            return true;
        }
        targetChest = null;
        standSpot = null;
        phase = Phase.IDLE;
        return false;
    }

    public static Item findUsablePlugSolidItem(LocalPlayer player, boolean allowBag) {
        if (player == null) return null;
        Inventory inv = player.getInventory();
        for (Item cand : SAFE_TEMP_SOLID_ITEMS) {
            if (!allowBag && findHotbarItem(inv, cand) < 0) continue;
            if (hasItemInInventory(inv, cand)) return cand;
        }
        return null;
    }

    private static boolean isSafePlugSolidItem(Item item) {
        for (Item cand : SAFE_TEMP_SOLID_ITEMS) {
            if (cand == item) return true;
        }
        return false;
    }

    private static Set<ToolKind> getNeededDigUtilityTools(Inventory inv) {
        EnumSet<ToolKind> needed = EnumSet.of(ToolKind.PICKAXE, ToolKind.SHOVEL, ToolKind.AXE);
        needed.removeAll(withdrawnToolsThisTrip);
        if (inv == null || needed.isEmpty()) return needed;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            ToolKind kind = classifyUtilityTool(st.getItem());
            if (kind != null && needed.contains(kind)
                    && isFunctionalUtilityTool(st, kind)
                    && !XpBottleRepairController.isToolCriticallyLow(st)) {
                needed.remove(kind);
                if (needed.isEmpty()) break;
            }
        }
        return needed;
    }

    private static boolean hasDamagedMendingTool(Inventory inv) {
        if (inv == null) return false;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isDamageableItem() && st.isDamaged() && XpBottleRepairController.hasMending(st)) {
                return true;
            }
        }
        return false;
    }

    private static Map<Item, Integer> buildDigShoppingList(LocalPlayer player) {
        Map<Item, Integer> shopping = new HashMap<>();
        if (player == null || player.hasInfiniteMaterials()) return shopping;
        Inventory inv = player.getInventory();
        SleekConfig cfg = SleekConfig.get();
        if (cfg.autoXpRepair && !depositedItemsThisTrip.contains(Items.EXPERIENCE_BOTTLE)) {
            int xpHave = countItemInInventory(inv, Items.EXPERIENCE_BOTTLE);
            boolean urgentXp = hasDamagedMendingTool(inv);
            if ((urgentXp && xpHave < 32) || xpHave < 8) {
                shopping.put(Items.EXPERIENCE_BOTTLE, Math.max(1, 64 - xpHave));
            }
        }
        if (cfg.autoPlugDigLava && findUsablePlugSolidItem(player, true) == null) {
            for (Item cand : SAFE_TEMP_SOLID_ITEMS) {
                if (!depositedItemsThisTrip.contains(cand) && countItemInMarkedStorage(cand) > 0) {
                    shopping.put(cand, 32);
                    break;
                }
            }
        }
        return shopping;
    }

    private static int selectNextDigDumpSlot(Inventory inv, boolean preserveBlueprintItems, Set<Integer> blocked) {
        if (inv == null) return -1;
        SleekConfig cfg = SleekConfig.get();
        int keepFoodSlot = findKeepFoodSlot(inv);
        Set<Item> bpNeeded = Collections.emptySet();
        if (preserveBlueprintItems && BlueprintManager.hasPlacement()) {
            bpNeeded = new HashSet<>();
            for (MaterialTracker.MaterialEntry e : MaterialTracker.computeLiveMaterials()) {
                if (e.remainingToPlace() > 0) bpNeeded.add(e.item());
            }
        }
        List<QuarryPlannerMath.InvSlotDigest> digests = new ArrayList<>(36);
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) {
                digests.add(new QuarryPlannerMath.InvSlotDigest(i, true, false, false, false, false, false, 0, 64));
                continue;
            }
            Item item = st.getItem();
            boolean protectedGear = isProtectedNonFood(st) || withdrawnItemsThisTrip.contains(item);
            boolean isFood = (i == keepFoodSlot) || isSafeFood(st);
            boolean isXp = item == Items.EXPERIENCE_BOTTLE;
            boolean isPlug = isSafePlugSolidItem(item);
            boolean isBp = bpNeeded.contains(item);
            digests.add(new QuarryPlannerMath.InvSlotDigest(
                    i, false, protectedGear, isFood, isXp, isPlug, isBp, st.getCount(), st.getMaxStackSize()));
        }
        boolean keepPlug = cfg.autoPlugDigLava || cfg.useTempSolidBlocks;
        return QuarryPlannerMath.selectNextDumpSlot(digests, keepPlug, blocked);
    }

    private static boolean canChestAcceptStack(AbstractContainerMenu menu, Inventory inv, ItemStack candidate) {
        if (menu == null || candidate == null || candidate.isEmpty()) return false;
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container == inv) continue;
            if (!s.mayPlace(candidate)) continue;
            ItemStack existing = s.getItem();
            if (existing.isEmpty()) return true;
            if (ItemStack.isSameItemSameComponents(existing, candidate)
                    && existing.getCount() < Math.min(existing.getMaxStackSize(), s.getMaxStackSize(candidate))) {
                return true;
            }
        }
        return false;
    }

    private static int findNextFitDigDumpSlot(AbstractContainerMenu menu, Inventory inv, boolean preserveBlueprintItems) {
        Set<Integer> localSkip = new HashSet<>(lootBlockedDepositSlots);
        for (int tries = 0; tries < 36; tries++) {
            int slot = selectNextDigDumpSlot(inv, preserveBlueprintItems, localSkip);
            if (slot < 0) return -1;
            if (canChestAcceptStack(menu, inv, inv.getItem(slot))) {
                return slot;
            }
            localSkip.add(slot);
        }
        return -1;
    }

    private static boolean pickNextChestForCurrentTrip(ClientLevel level, LocalPlayer player) {
        if (player == null || level == null) return false;
        if (tripPurpose == TripPurpose.DIG_LOGISTICS) {
            Inventory inv = player.getInventory();
            boolean wantDump = digTripWantsDump && selectNextDigDumpSlot(inv, BlueprintManager.hasPlacement(), Collections.emptySet()) >= 0;
            Map<Item, Integer> digNeeds = SleekConfig.get().autoRestockChests ? buildDigShoppingList(player) : Collections.emptyMap();
            boolean wantsFood = SleekConfig.get().autoRestockChests && needsFoodRestock(player);
            Set<ToolKind> toolNeeds = (player.hasInfiniteMaterials() || !SleekConfig.get().autoRestockChests)
                    ? EnumSet.noneOf(ToolKind.class)
                    : getNeededDigUtilityTools(inv);
            if (!wantDump && digNeeds.isEmpty() && !wantsFood && toolNeeds.isEmpty()) {
                return false;
            }
            if (!wantDump && countEmptyBagSlots(inv) < 1 && !canTopUpAnyItem(inv, digNeeds, wantsFood)
                    && !canSwapForAnyNeeded(inv, level, player, digNeeds, wantsFood, !toolNeeds.isEmpty())) {
                return false;
            }
            return pickNextChestForDigLogistics(level, player, digNeeds, wantsFood, toolNeeds, BlueprintManager.hasPlacement());
        }
        return pickNextChestAndWalk(level, player, buildShoppingList(player, false), needsFoodRestock(player),
                player.hasInfiniteMaterials() ? EnumSet.noneOf(ToolKind.class) : getMissingUtilityTools(player.getInventory()));
    }

    private static boolean pickNextChestForDigLogistics(ClientLevel level, LocalPlayer player,
                                                        Map<Item, Integer> needed, boolean wantsFood,
                                                        Set<ToolKind> missingTools, boolean preserveBlueprintItems) {
        Set<BlockPos> taggedChests = currentTaggedChests();
        Map<BlockPos, Map<Item, Integer>> chestMemory = currentChestMemory();
        Inventory inv = player.getInventory();
        boolean stillDump = digTripWantsDump
                && selectNextDigDumpSlot(inv, preserveBlueprintItems, Collections.emptySet()) >= 0;

        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos pos : taggedChests) {
            if (checkedThisTrip.contains(pos)) continue;
            Long badUntil = badChestUntilTick.get(pos);
            if (badUntil != null) {
                if (localTick < badUntil) continue;
                badChestUntilTick.remove(pos);
            }
            Long revisitUntil = chestRevisitCooldownUntil.get(pos);
            if (revisitUntil != null) {
                if (localTick < revisitUntil) continue;
                chestRevisitCooldownUntil.remove(pos);
            }
            if (level.isLoaded(pos)) {
                if (!isSupplyContainer(level.getBlockState(pos))) {
                    if (chestMemory.containsKey(pos)) {
                        chestMemory.remove(pos);
                        chestTamperingDetected = true;
                    }
                    continue;
                }
                if (isContainerInteractBlocked(level, pos)) continue;
            }

            boolean fullForDump = localTick < fullDumpChestsUntilTick.getOrDefault(pos, -400L);
            Map<Item, Integer> mem = chestMemory.get(pos);
            boolean hasWanted = mem == null || containsAnyNeeded(mem, needed, wantsFood, missingTools);
            if ((!stillDump || fullForDump) && !hasWanted) {
                continue;
            }
            candidates.add(pos);
        }
        if (candidates.isEmpty()) return false;

        candidates.sort(Comparator
                .comparingInt((BlockPos p) -> {
                    Map<Item, Integer> mem = chestMemory.get(p);
                    if (!stillDump && mem != null && containsAnyNeeded(mem, needed, wantsFood, missingTools)) return 0;
                    if (stillDump && localTick >= fullDumpChestsUntilTick.getOrDefault(p, -400L)) return 0;
                    return 1;
                })
                .thenComparingDouble(p -> player.position().distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)));

        BlockPos feetNow = HumanNavigator.getPlayerFeetPos(player);
        for (BlockPos chestPos : candidates) {
            BlockPos spot = level.isLoaded(chestPos)
                    ? findStandingSpotForChest(level, player, chestPos)
                    : chestPos.above();
            if (spot == null) continue;
            if (!spot.equals(feetNow)) {
                if (!HumanNavigator.navigateToPrecise(level, player, spot)) continue;
            }
            targetChest = chestPos;
            standSpot = spot;
            cursorSwapPlayerMenuSlot = -1;
            cursorSwapChestMenuSlot = -1;
            phase = Phase.WALK_TO_CHEST;
            phaseTicks = 0;
            aimStarted = false;
            settleTicks = 0;
            chestOpenAttemptIndex = 0;
            return true;
        }
        targetChest = null;
        standSpot = null;
        phase = Phase.IDLE;
        return false;
    }

    private static BlockPos findStandingSpotForChest(ClientLevel level, LocalPlayer player, BlockPos chestPos) {
        record Spot(BlockPos pos, double dSq) {}
        List<Spot> spots = new ArrayList<>();

        BlockPos partner = getDoubleChestPartner(level, chestPos);
        Vec3 targetCenter = partner != null
                ? Vec3.atCenterOf(chestPos).add(Vec3.atCenterOf(partner)).scale(0.5)
                : Vec3.atCenterOf(chestPos);

        for (int dy = -3; dy <= 2; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    BlockPos feet = chestPos.offset(dx, dy, dz);
                    if (feet.equals(chestPos) || feet.equals(partner)) continue;
                    boolean dry = HumanNavigator.isWalkableSpot(level, feet);
                    boolean shallowWet = !dry && HumanNavigator.isShallowSurfaceWaterSpot(level, feet);
                    if (!dry && !shallowWet) continue;

                    Vec3 eye = new Vec3(feet.getX() + 0.5, feet.getY() + EYE_HEIGHT, feet.getZ() + 0.5);
                    double maxChestReach = ReachCheck.getPlaceReach(REACH);
                    boolean inReachSelf = ReachCheck.closestFaceDist(eye, level, chestPos) <= maxChestReach;
                    boolean inReachPartner = partner != null && ReachCheck.closestFaceDist(eye, level, partner) <= maxChestReach;
                    if (!inReachSelf && !inReachPartner) continue;

                    if (findVisibleChestPointFromEye(level, player, eye, chestPos, 0) == null) continue;
                    double dSq = eye.distanceToSqr(targetCenter) * 1.5
                            + player.position().distanceToSqr(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5) * 0.2
                            + (shallowWet ? 25.0 : 0.0);
                    spots.add(new Spot(feet, dSq));
                }
            }
        }
        spots.sort(Comparator.comparingDouble(Spot::dSq));

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        for (int i = 0; i < Math.min(8, spots.size()); i++) {
            BlockPos s = spots.get(i).pos();
            if (s.equals(startFeet)) return s;
            if (startFeet.distSqr(s) > HumanNavigator.MAX_ASTAR_RANGE * HumanNavigator.MAX_ASTAR_RANGE) {
                if (HumanNavigator.canAttemptLongRangeWalk(level, startFeet, s)) return s;
                continue;
            }
            if (HumanNavigator.computeAStarPath(level, startFeet, s) != null) {
                return s;
            }
        }
        // Fallback when a winding 10–28b farm path hits short A*'s 3.5ms cap: let navigateTo's horizon A* walk around!
        if (!spots.isEmpty() && startFeet.distSqr(chestPos) > 10 * 10) {
            BlockPos bestSpot = spots.get(0).pos();
            if (HumanNavigator.canAttemptLongRangeWalk(level, startFeet, bestSpot)) {
                return bestSpot;
            }
        }
        return null;
    }

    private static boolean isContainerInteractBlocked(ClientLevel level, BlockPos chestPos) {
        if (level == null || chestPos == null || !level.isLoaded(chestPos)) return false;
        BlockState st = level.getBlockState(chestPos);
        if (st.getBlock() instanceof ChestBlock) {
            if (ChestBlock.isChestBlockedAt(level, chestPos)) return true;
            BlockPos partner = getDoubleChestPartner(level, chestPos);
            if (partner != null && ChestBlock.isChestBlockedAt(level, partner)) return true;
        } else if (st.getBlock() instanceof ShulkerBoxBlock) {
            if (level.getBlockEntity(chestPos) instanceof ShulkerBoxBlockEntity sb
                    && sb.getAnimationStatus() == ShulkerBoxBlockEntity.AnimationStatus.CLOSED
                    && st.hasProperty(ShulkerBoxBlock.FACING)) {
                Direction facing = st.getValue(ShulkerBoxBlock.FACING);
                AABB lid = Shulker.getProgressDeltaAabb(1.0F, facing, 0.0F, 0.5F, Vec3.atBottomCenterOf(chestPos))
                        .deflate(1.0E-6D);
                if (!level.noCollision(lid)) return true;
            }
        }
        return false;
    }

    private static BlockPos getDoubleChestPartner(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)) {
            ChestType type = state.getValue(ChestBlock.TYPE);
            if (type != ChestType.SINGLE) {
                BlockPos other = pos.relative(ChestBlock.getConnectedDirection(state));
                if (level.getBlockState(other).getBlock() instanceof ChestBlock) {
                    return other;
                }
            }
        }
        return null;
    }

    private static Vec3 findVisibleChestPoint(ClientLevel level, LocalPlayer player, BlockPos chestPos) {
        return findVisibleChestPointFromEye(level, player, player.getEyePosition(), chestPos, 0);
    }

    private static Vec3 findVisibleChestPoint(ClientLevel level, LocalPlayer player, BlockPos chestPos, int attemptIndex) {
        return findVisibleChestPointFromEye(level, player, player.getEyePosition(), chestPos, attemptIndex);
    }

    private static Vec3 findVisibleChestPointFromEye(ClientLevel level, LocalPlayer player, Vec3 eye, BlockPos chestPos, int attemptIndex) {
        BlockPos partner = getDoubleChestPartner(level, chestPos);
        BlockPos[] halves = partner != null ? new BlockPos[]{chestPos, partner} : new BlockPos[]{chestPos};
        List<Vec3> valid = new ArrayList<>();

        for (BlockPos half : halves) {
            BlockState st = level.getBlockState(half);
            if (!isSupplyContainer(st)) continue;
            var shape = st.getShape(level, half);
            var box = shape.isEmpty() ? new AABB(half) : shape.bounds().move(half);
            Vec3 center = box.getCenter();
            Vec3[] candidates = {
                    center,
                    new Vec3(center.x, box.maxY, center.z),
                    new Vec3(box.minX, center.y, center.z),
                    new Vec3(box.maxX, center.y, center.z),
                    new Vec3(center.x, center.y, box.minZ),
                    new Vec3(center.x, center.y, box.maxZ),
                    new Vec3(center.x - 0.24, box.maxY, center.z),
                    new Vec3(center.x + 0.24, box.maxY, center.z),
                    new Vec3(center.x, box.maxY, center.z - 0.24),
                    new Vec3(center.x, box.maxY, center.z + 0.24),
                    new Vec3(center.x, box.minY, center.z)
            };
            double maxChestReach = ReachCheck.getPlaceReach(REACH);
            for (Vec3 pt : candidates) {
                if (eye.distanceToSqr(pt) > maxChestReach * maxChestReach) continue;
                Vec3 end = pt.add(pt.subtract(eye).normalize().scale(0.16));
                BlockHitResult clip = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (clip.getType() != HitResult.Type.BLOCK || !isSameChest(level, clip.getBlockPos(), chestPos)) continue;
                Vec3 hitLoc = clip.getLocation();
                if (!ReachCheck.isPointWithinFaceReach(eye, hitLoc, clip.getBlockPos(),
                        level.getBlockState(clip.getBlockPos()), level, clip.getDirection(), maxChestReach)) {
                    continue;
                }
                EntityHitResult entityBlock = ProjectileUtil.getEntityHitResult(
                        player, eye, hitLoc, new AABB(eye, hitLoc).inflate(0.25),
                        e -> !e.isSpectator() && e.isPickable(), eye.distanceToSqr(hitLoc));
                if (entityBlock == null) {
                    valid.add(hitLoc);
                }
            }
        }
        if (valid.isEmpty()) return null;
        return valid.get(Math.floorMod(attemptIndex, valid.size()));
    }

    private static void updateChestMemory(BlockPos chestPos, AbstractContainerMenu menu, Inventory playerInv) {
        if (chestPos == null) return;
        Map<Item, Integer> contents = new HashMap<>();
        for (Slot slot : menu.slots) {
            if (slot.container == playerInv) continue;
            ItemStack st = slot.getItem();
            if (!st.isEmpty()) {
                contents.merge(st.getItem(), st.getCount(), Integer::sum);
            }
        }
        currentChestMemory().put(chestPos, contents);
        chestMemorySavedAtTick.put(chestPos.immutable(), localTick);
        cachedTagRefreshMs = 0L;
        cachedChestTags.remove(chestPos);
        if (phase == Phase.IDLE) {
            passiveChestMemoryDirty = true;
        }
    }

    private static void findUnrelatedBagTidyPair(Inventory inv, int excludedSlot) {
        for (int a = 9; a < 36; a++) {
            if (a == excludedSlot) continue;
            ItemStack sa = inv.getItem(a);
            if (sa.isEmpty() || !sa.isStackable() || sa.getCount() >= sa.getMaxStackSize()) continue;
            for (int b = a + 1; b < 36; b++) {
                if (b == excludedSlot) continue;
                ItemStack sb = inv.getItem(b);
                if (!sb.isEmpty() && ItemStack.isSameItemSameComponents(sa, sb)
                        && sb.getCount() < sb.getMaxStackSize()) {
                    tidyBagFromSlot = b;
                    tidyBagToSlot = a;
                    return;
                }
            }
        }
    }

    private static void recordPassiveOpenChestIfNearby(Minecraft mc, LocalPlayer player) {
        if (!(player.containerMenu instanceof ChestMenu || player.containerMenu instanceof ShulkerBoxMenu)) {
            return;
        }
        Set<BlockPos> taggedChests = currentTaggedChests();
        if (taggedChests.isEmpty()) return;

        int menuId = player.containerMenu.containerId;
        if (menuId == passiveMenuContainerId && passiveOpenChestPos != null && taggedChests.contains(passiveOpenChestPos)) {
            updateChestMemory(passiveOpenChestPos, player.containerMenu, player.getInventory());
            passiveChestMemoryDirty = true;
            return;
        }

        // First prefer the exact chest the player is aiming at so dense chest walls never cross-contaminate
        if (mc.level != null && mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hitPos = bhr.getBlockPos();
            BlockState hitState = mc.level.getBlockState(hitPos);
            if (isSupplyContainer(hitState)) {
                BlockPos canonical = canonicalChestPos(mc.level, hitPos, hitState);
                if (taggedChests.contains(canonical)) {
                    passiveMenuContainerId = menuId;
                    passiveOpenChestPos = canonical;
                    updateChestMemory(canonical, player.containerMenu, player.getInventory());
                    return;
                }
            }
        }

        // Fallback: closest tagged chest within reach AND roughly in front of the player's gaze
        BlockPos closest = null;
        double bestDistSq = 5.0 * 5.0;
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1.0f).normalize();
        for (BlockPos pos : taggedChests) {
            Vec3 toChest = Vec3.atCenterOf(pos).subtract(eye);
            double dSq = toChest.lengthSqr();
            if (dSq <= bestDistSq && dSq > 0.01 && toChest.normalize().dot(look) >= 0.72) {
                bestDistSq = dSq;
                closest = pos;
            }
        }
        if (closest != null) {
            passiveMenuContainerId = menuId;
            passiveOpenChestPos = closest;
            updateChestMemory(closest, player.containerMenu, player.getInventory());
        }
    }

    public record ChestTagInfo(String label, int color, boolean activeTarget) {}

    public static ChestTagInfo getChestTagInfo(ClientLevel level, LocalPlayer player, BlockPos chestPos) {
        if (level == null || chestPos == null) return null;
        boolean isActive = targetChest != null && targetChest.equals(chestPos)
                && (phase == Phase.WALK_TO_CHEST || phase == Phase.OPEN_CHEST || phase == Phase.LOOT_CHEST);

        long nowMs = System.currentTimeMillis();
        if (nowMs - cachedTagRefreshMs >= 220L) {
            cachedTagRefreshMs = nowMs;
            cachedChestTags.clear();
            Map<BlockPos, Map<Item, Integer>> memMap = currentChestMemory();
            if (!memMap.isEmpty()) {
                Map<Item, Integer> needed = player != null ? buildShoppingList(player, false) : Map.of();
                boolean wantsFood = player != null && needsFoodRestock(player);
                Set<ToolKind> missingTools = (player != null && !player.hasInfiniteMaterials())
                        ? getMissingUtilityTools(player.getInventory())
                        : EnumSet.noneOf(ToolKind.class);
                for (Map.Entry<BlockPos, Map<Item, Integer>> entry : memMap.entrySet()) {
                    Map<Item, Integer> mem = entry.getValue();
                    int matchedNeeded = 0;
                    int totalStored = 0;
                    for (Map.Entry<Item, Integer> itemEntry : mem.entrySet()) {
                        int stock = itemEntry.getValue();
                        if (stock <= 0) continue;
                        totalStored += stock;
                        int req = needed.getOrDefault(itemEntry.getKey(), 0);
                        if (req > 0) {
                            matchedNeeded += Math.min(stock, req);
                        } else if (wantsFood && isSafeFood(new ItemStack(itemEntry.getKey()))) {
                            matchedNeeded += stock;
                        } else if (!missingTools.isEmpty()) {
                            ToolKind tk = classifyUtilityTool(itemEntry.getKey());
                            if (tk != null && missingTools.contains(tk)) {
                                matchedNeeded += 1;
                            }
                        }
                    }
                    ChestTagInfo baseTag;
                    if (matchedNeeded > 0) {
                        baseTag = new ChestTagInfo("+" + matchedNeeded + " NEEDED", 0xEE34D399, false);
                    } else if (totalStored > 0) {
                        baseTag = new ChestTagInfo(totalStored + " STORED", 0xBB94A3B8, false);
                    } else {
                        baseTag = new ChestTagInfo("EMPTY", 0x9964748B, false);
                    }
                    cachedChestTags.put(entry.getKey(), baseTag);
                }
            }
        }

        ChestTagInfo cached = cachedChestTags.get(chestPos);
        if (cached == null) {
            Map<Item, Integer> mem = currentChestMemory().get(chestPos);
            if (mem == null) {
                return new ChestTagInfo("CHEST · UNSCANNED", isActive ? 0xFF38BDF8 : 0xCC94A3B8, isActive);
            }
            return new ChestTagInfo("EMPTY", isActive ? 0xFF38BDF8 : 0x9964748B, isActive);
        }
        if (isActive && !cached.activeTarget()) {
            int activeCol = cached.label().startsWith("+") ? 0xFF34D399 : 0xFF38BDF8;
            return new ChestTagInfo(cached.label(), activeCol, true);
        }
        return cached;
    }

    private static boolean containsAnyNeeded(Map<Item, Integer> chestContents, Map<Item, Integer> needed,
                                             boolean wantsFood, Set<ToolKind> missingTools) {
        for (Item item : needed.keySet()) {
            if (chestContents.getOrDefault(item, 0) > 0) return true;
        }
        if (wantsFood) {
            for (Item item : chestContents.keySet()) {
                if (chestContents.getOrDefault(item, 0) > 0 && isSafeFood(new ItemStack(item))) return true;
            }
        }
        if (missingTools != null && !missingTools.isEmpty()) {
            for (Map.Entry<Item, Integer> e : chestContents.entrySet()) {
                if (e.getValue() <= 0) continue;
                ToolKind kind = classifyUtilityTool(e.getKey());
                if (kind != null && missingTools.contains(kind)) return true;
            }
        }
        return false;
    }

    private static boolean isSafeForInventoryClick(Minecraft mc, LocalPlayer player, boolean requireInventoryScreen) {
        if (mc == null || player == null || mc.gameMode == null) return false;
        if (requireInventoryScreen) {
            if (player.containerMenu != player.inventoryMenu || !(mc.gui.screen() instanceof InventoryScreen)) {
                return false;
            }
        } else {
            if (player.containerMenu == player.inventoryMenu || mc.gui.screen() == null) {
                return false;
            }
        }
        if (player.isSprinting() || !player.onGround()) return false;
        Vec3 vel = player.getDeltaMovement();
        if ((vel.x * vel.x + vel.z * vel.z) > 1.0e-6) return false;
        double maxDelta = Math.max(SleekConfig.get().vanillaParity.maxStationaryDelta, 1.0e-4);
        if (StationaryGate.getLastSentDelta(player) > maxDelta) return false;
        return StationaryGate.getConsecutiveStationaryTicks() >= 1;
    }

    private static boolean tryAcquireContainerClick(String actionDesc) {
        return ClickArbiter.tryAcquireClick(ClickArbiter.Source.SURVIVAL_SUPPLY, actionDesc);
    }

    private static boolean swapBagToHotbar(Minecraft mc, LocalPlayer player, int mainBagSlot, int hotbarSlot) {
        if (!isSafeForInventoryClick(mc, player, true)) return true;
        if (!ensureCursorHovered(mc, player.inventoryMenu, mainBagSlot, 0.18f)) return false;
        if (!tryAcquireContainerClick("inv-hotkey-swap")) {
            actionCooldown = 1;
            return false;
        }
        mc.gameMode.handleContainerInput(
                player.inventoryMenu.containerId,
                mainBagSlot,
                hotbarSlot,
                ContainerInput.SWAP,
                player
        );
        return true;
    }

    private static int findHotbarFood(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            if (isSafeFood(inv.getItem(i))) return i;
        }
        return -1;
    }

    private static Item findMainBagFoodItem(Inventory inv) {
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (isSafeFood(st)) return st.getItem();
        }
        return null;
    }

    private static int pickEmptyOrUnusedHotbarSlot(Inventory inv, ClientLevel level, LocalPlayer player) {
        int[] order = SleekConfig.get().autoSortHotbar
                ? new int[]{3, 4, 5, 6, 7, 2, 1, 0, 8}
                : new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8};
        for (int s : order) {
            if (inv.getItem(s).isEmpty()) return s;
        }
        Set<Item> neededItems = new HashSet<>();
        for (MaterialTracker.MaterialEntry e : MaterialTracker.computeLiveMaterials()) {
            if (e.remainingToPlace() > 0) neededItems.add(e.item());
        }
        Set<Item> activeItems = (level != null && player != null)
                ? BlueprintManager.getActiveLayerItems(player, level) : Set.of();
        for (int s : order) {
            ItemStack st = inv.getItem(s);
            if (!isProtectedItem(st) && !neededItems.contains(st.getItem()) && !activeItems.contains(st.getItem())) {
                return s;
            }
        }
        return -1;
    }

    private static int pickSafeHotbarSlot(Inventory inv, boolean forScaffolding, Item wantedItem) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        int keepWaterHotbar = -1;
        if (SleekConfig.get().waterBucketClutch || (level != null && BlueprintManager.hasRemainingWaterWork(level))) {
            for (int i = 0; i < 9; i++) {
                if (inv.getItem(i).is(Items.WATER_BUCKET)) {
                    keepWaterHotbar = i;
                    break;
                }
            }
        }
        int keepScaffHotbar = -1;
        int hotbarScaffTotal = 0;
        if (SleekConfig.get().useBambooScaffolding) {
            int bestScaffCount = 0;
            for (int i = 0; i < 9; i++) {
                ItemStack st = inv.getItem(i);
                if (!st.isEmpty() && st.is(Items.SCAFFOLDING)) {
                    hotbarScaffTotal += st.getCount();
                    if (st.getCount() > bestScaffCount) {
                        bestScaffCount = st.getCount();
                        keepScaffHotbar = i;
                    }
                }
            }
        }

        int keepRepairHotbar = XpBottleRepairController.getProtectedHotbarSlot();

        if (forScaffolding && SleekConfig.get().autoSortHotbar && !isProtectedItem(inv.getItem(2))
                && 2 != keepWaterHotbar && 2 != keepScaffHotbar && 2 != keepRepairHotbar) {
            return 2;
        }
        int[] order = SleekConfig.get().autoSortHotbar
                ? new int[]{3, 4, 5, 6, 7, 2, 1, 0, 8}
                : new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8};

        for (int s : order) {
            if (s != keepRepairHotbar && inv.getItem(s).isEmpty()) return s;
        }

        Set<Item> neededItems = new HashSet<>();
        for (MaterialTracker.MaterialEntry e : MaterialTracker.computeLiveMaterials()) {
            if (e.remainingToPlace() > 0) neededItems.add(e.item());
        }
        Set<Item> activeItems = (level != null && mc != null && mc.player != null)
                ? BlueprintManager.getActiveLayerItems(mc.player, level) : Set.of();

        for (int s : order) {
            if (s == keepRepairHotbar) continue;
            ItemStack st = inv.getItem(s);
            if (!isProtectedItem(st) && !neededItems.contains(st.getItem())) {
                return s;
            }
        }
        for (int s : order) {
            if (s == keepRepairHotbar) continue;
            ItemStack st = inv.getItem(s);
            if (!isProtectedItem(st) && !activeItems.contains(st.getItem()) && s != inv.getSelectedSlot()) {
                return s;
            }
        }
        for (int s : order) {
            if (s != keepRepairHotbar && !isProtectedItem(inv.getItem(s)) && s != inv.getSelectedSlot()) {
                return s;
            }
        }
        for (int s : order) {
            if (s != keepRepairHotbar && !isProtectedItem(inv.getItem(s))) return s;
        }

        // All hotbar slots hold "protected" items: swap duplicates, buckets, or extra gear into the main bag
        // while keeping at least 1 Water Bucket and 1 stack of Scaffolding (and keeping extra scaffolding if <32 total).
        for (int s : order) {
            if (s == keepWaterHotbar || s == keepScaffHotbar || s == keepRepairHotbar) continue;
            ItemStack st = inv.getItem(s);
            if (st.is(Items.SCAFFOLDING) && hotbarScaffTotal < 32) continue;
            if (!isToolOrWeaponGear(st) && !isSafeFood(st) && !st.is(wantedItem)) {
                return s;
            }
        }
        for (int s : order) {
            if (s == keepWaterHotbar || s == keepScaffHotbar) continue;
            ItemStack st = inv.getItem(s);
            String id = st.getItem().toString();
            if (!id.contains("pickaxe") && !id.contains("totem") && !isSafeFood(st)) {
                return s;
            }
        }
        for (int s : order) {
            if (s != keepWaterHotbar && s != keepScaffHotbar && s != inv.getSelectedSlot()) {
                return s;
            }
        }
        for (int s : order) {
            if (s != keepWaterHotbar && s != keepScaffHotbar) {
                return s;
            }
        }
        return -1;
    }

    private static boolean isProtectedItem(ItemStack stack) {
        if (stack.isEmpty()) return false;
        return isSafeFood(stack) || isProtectedNonFood(stack);
    }

    private static boolean isProtectedNonFood(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (stack.is(Items.SCAFFOLDING) && SleekConfig.get().useBambooScaffolding) return true;
        Minecraft mc = Minecraft.getInstance();
        boolean needsWater = mc != null && mc.level != null && BlueprintManager.hasRemainingWaterWork(mc.level);
        boolean needsLava = mc != null && mc.level != null && BlueprintManager.hasRemainingLavaWork(mc.level);
        if (stack.is(Items.WATER_BUCKET) && (SleekConfig.get().waterBucketClutch || needsWater)) return true;
        if (stack.is(Items.ENDER_PEARL) && SleekConfig.get().enderPearlEscape) return true;
        if (stack.is(Items.EXPERIENCE_BOTTLE) && SleekConfig.get().autoXpRepair) return true;
        if (stack.is(Items.LAVA_BUCKET) && needsLava) return true;
        if (stack.is(Items.BUCKET) && (needsWater || needsLava)) return true;
        return isToolOrWeaponGear(stack);
    }

    private static boolean isSafeFood(ItemStack stack) {
        if (stack.isEmpty() || !stack.has(DataComponents.FOOD)) return false;
        return !stack.is(Items.ROTTEN_FLESH)
                && !stack.is(Items.SPIDER_EYE)
                && !stack.is(Items.PUFFERFISH)
                && !stack.is(Items.POISONOUS_POTATO)
                && !stack.is(Items.CHORUS_FRUIT)
                && !stack.is(Items.SUSPICIOUS_STEW)
                && !stack.is(Items.CHICKEN)
                && !stack.is(Items.GOLDEN_APPLE)
                && !stack.is(Items.ENCHANTED_GOLDEN_APPLE);
    }

    private static int findMainBagItem(Inventory inv, Item item) {
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) return i;
        }
        return -1;
    }

    private static Map<Item, Integer> countAllInventoryItems(Inventory inv) {
        Map<Item, Integer> map = new HashMap<>();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) map.merge(st.getItem(), st.getCount(), Integer::sum);
        }
        return map;
    }

    private static int countEmptyBagSlots(Inventory inv) {
        int empty = 0;
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).isEmpty()) empty++;
        }
        return empty;
    }

    public static boolean isSupplyContainer(BlockState state) {
        Block b = state.getBlock();
        return b instanceof ChestBlock || b instanceof BarrelBlock || b instanceof ShulkerBoxBlock;
    }

    private static BlockPos canonicalChestPos(ClientLevel level, BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)) {
            ChestType type = state.getValue(ChestBlock.TYPE);
            if (type != ChestType.SINGLE) {
                BlockPos other = pos.relative(ChestBlock.getConnectedDirection(state));
                if (level.getBlockState(other).getBlock() instanceof ChestBlock) {
                    return pos.compareTo(other) <= 0 ? pos : other;
                }
            }
        }
        return pos;
    }

    private static boolean isSameChest(ClientLevel level, BlockPos a, BlockPos b) {
        if (a.equals(b)) return true;
        BlockState sa = level.getBlockState(a);
        BlockState sb = level.getBlockState(b);
        return isSupplyContainer(sa) && isSupplyContainer(sb)
                && canonicalChestPos(level, a, sa).equals(canonicalChestPos(level, b, sb));
    }
}