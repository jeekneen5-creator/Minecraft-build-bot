package com.sleek.blueprint;

import com.sleek.human.RedstonePlacementRules;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MaterialTracker {

    public record MaterialEntry(
            Item item,
            ItemStack iconStack,
            String displayName,
            int totalRequired,
            int remainingToPlace
    ) {
        public String formatCount(int count) {
            int maxStack = Math.max(1, iconStack.getMaxStackSize());
            if (count < maxStack || maxStack == 1) return String.valueOf(count);
            int stacks = count / maxStack;
            int rem = count % maxStack;
            return rem == 0 ? (stacks + "s") : (stacks + "s + " + rem);
        }
    }

    private static List<MaterialEntry> cachedMaterials = List.of();
    private static long cacheComputedAtMs = 0L;
    private static Blueprint cachedBlueprintRef = null;
    private static boolean cacheDirty = true;

    private MaterialTracker() {}

    public static void invalidateCache() {
        cacheDirty = true;
    }

    public static List<MaterialEntry> computeLiveMaterials() {
        Blueprint bp = BlueprintManager.getActiveBlueprint();
        if (bp == null) return List.of();

        long now = System.currentTimeMillis();
        if (!cacheDirty && cachedBlueprintRef == bp && (now - cacheComputedAtMs) < 250L) {
            return cachedMaterials;
        }

        ClientLevel level = Minecraft.getInstance().level;
        Map<Item, Integer> remainingMap = new HashMap<>();

        if (BlueprintManager.hasPlacement() && level != null) {
            boolean isNether = level.dimension().equals(Level.NETHER);
            for (BlueprintManager.PlacedBlock pb : BlueprintManager.getPlacedBlocks()) {
                if (!level.isLoaded(pb.worldPos())) {
                    BlockState expUnloaded = pb.expectedState();
                    if (RedstonePlacementRules.isWaterSource(expUnloaded)) {
                        if (!isNether) remainingMap.merge(Items.WATER_BUCKET, 1, Integer::sum);
                        continue;
                    }
                    if (RedstonePlacementRules.isLavaSource(expUnloaded)) {
                        remainingMap.merge(Items.LAVA_BUCKET, 1, Integer::sum);
                        continue;
                    }
                    Item uItem = RedstonePlacementRules.getRequiredItem(expUnloaded);
                    if (uItem != Items.AIR) {
                        remainingMap.merge(uItem, RedstonePlacementRules.getRequiredItemCount(expUnloaded), Integer::sum);
                    }
                    if (!isNether && RedstonePlacementRules.isWaterloggedExpected(expUnloaded)) {
                        remainingMap.merge(Items.WATER_BUCKET, 1, Integer::sum);
                    }
                    continue;
                }
                BlockState expected = pb.expectedState();
                BlockState actual = level.getBlockState(pb.worldPos());
                if (BlueprintManager.isSatisfiedByPistonDisplacement(level, pb.worldPos(), actual, expected)) {
                    continue;
                }

                if (RedstonePlacementRules.isWaterSource(expected)) {
                    if (!isNether && !RedstonePlacementRules.isBlockCorrect(actual, expected)) {
                        remainingMap.merge(Items.WATER_BUCKET, 1, Integer::sum);
                    }
                    continue;
                }
                if (RedstonePlacementRules.isLavaSource(expected)) {
                    if (!RedstonePlacementRules.isBlockCorrect(actual, expected)) {
                        remainingMap.merge(Items.LAVA_BUCKET, 1, Integer::sum);
                    }
                    continue;
                }

                Item item = RedstonePlacementRules.getRequiredItem(expected);
                if (item != Items.AIR) {
                    int rem = RedstonePlacementRules.getRemainingItemCount(actual, expected);
                    if (rem > 0) {
                        remainingMap.merge(item, rem, Integer::sum);
                    }
                }

                if (!isNether && RedstonePlacementRules.isWaterloggedExpected(expected)) {
                    boolean isWaterloggedNow = actual.hasProperty(BlockStateProperties.WATERLOGGED)
                            && actual.getValue(BlockStateProperties.WATERLOGGED);
                    if (!isWaterloggedNow) {
                        remainingMap.merge(Items.WATER_BUCKET, 1, Integer::sum);
                    }
                }
            }
        } else {
            remainingMap.putAll(bp.materialCounts());
        }

        List<MaterialEntry> list = new ArrayList<>();
        for (Map.Entry<Item, Integer> req : bp.materialCounts().entrySet()) {
            Item item = req.getKey();
            int total = req.getValue();
            int remaining = remainingMap.getOrDefault(item, 0);
            ItemStack icon = new ItemStack(item);
            list.add(new MaterialEntry(item, icon, icon.getHoverName().getString(), total, remaining));
        }

        cachedMaterials = List.copyOf(list);
        cachedBlueprintRef = bp;
        cacheComputedAtMs = now;
        cacheDirty = false;
        return cachedMaterials;
    }
}