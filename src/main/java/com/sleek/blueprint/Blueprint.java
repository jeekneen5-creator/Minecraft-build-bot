package com.sleek.blueprint;

import com.sleek.human.RedstonePlacementRules;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class Blueprint {
    public record BlueprintEntity(
            String id,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String facing,
            String itemId,
            int tintRgb
    ) {}

    private final String name;
    private final int width;
    private final int height;
    private final int length;
    private final Map<BlockPos, BlockState> blocks;
    private final List<BlueprintEntity> entities;
    private final Map<Item, Integer> materialCounts;

    public Blueprint(String name, int width, int height, int length, Map<BlockPos, BlockState> blocks) {
        this(name, width, height, length, blocks, List.of());
    }

    public Blueprint(String name, int width, int height, int length,
                     Map<BlockPos, BlockState> blocks, List<BlueprintEntity> entities) {
        this.name = name;
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.length = Math.max(1, length);
        this.blocks = Collections.unmodifiableMap(blocks);
        this.entities = entities == null ? List.of() : List.copyOf(entities);

        Map<Item, Integer> counts = new LinkedHashMap<>();
        for (BlockState state : blocks.values()) {
            if (RedstonePlacementRules.shouldSkipSecondaryPart(state)) continue;
            Item item = RedstonePlacementRules.getRequiredItem(state);
            if (item != Items.AIR) {
                int amt = RedstonePlacementRules.getRequiredItemCount(state);
                counts.merge(item, amt, Integer::sum);
            }
            if (RedstonePlacementRules.isWaterloggedExpected(state)) {
                counts.merge(Items.WATER_BUCKET, 1, Integer::sum);
            }
        }
        this.materialCounts = Collections.unmodifiableMap(counts);
    }

    public String name() { return name; }
    public int width() { return width; }
    public int height() { return height; }
    public int length() { return length; }
    public Map<BlockPos, BlockState> blocks() { return blocks; }
    public List<BlueprintEntity> entities() { return entities; }
    public Map<Item, Integer> materialCounts() { return materialCounts; }
    public int totalBlocks() { return blocks.size(); }

    public int rotatedWidth(Rotation rotation) {
        return (rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90) ? length : width;
    }

    public int rotatedLength(Rotation rotation) {
        return (rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90) ? width : length;
    }

    public BlockPos transformPos(BlockPos localPos, BlockPos origin, Rotation rotation) {
        int x = localPos.getX();
        int y = localPos.getY();
        int z = localPos.getZ();
        return switch (rotation) {
            case NONE -> origin.offset(x, y, z);
            case CLOCKWISE_90 -> origin.offset(length - 1 - z, y, x);
            case CLOCKWISE_180 -> origin.offset(width - 1 - x, y, length - 1 - z);
            case COUNTERCLOCKWISE_90 -> origin.offset(z, y, width - 1 - x);
        };
    }

    public BlockState transformState(BlockState state, Rotation rotation) {
        return rotation == Rotation.NONE ? state : state.rotate(rotation);
    }

    /**
     * Built-in small survival test structure (5x4x5 oak & cobble hut) so you can
     * test Sleek's 3D preview & humanized builder immediately!
     */
    public static Blueprint createDemoHut() {
        Map<BlockPos, BlockState> map = new HashMap<>();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState log = Blocks.OAK_LOG.defaultBlockState();
        BlockState glass = Blocks.GLASS.defaultBlockState();
        BlockState slab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        BlockState northStair = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.SOUTH)
                .setValue(StairBlock.HALF, Half.BOTTOM);
        BlockState southStair = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.NORTH)
                .setValue(StairBlock.HALF, Half.BOTTOM);

        // Layer 0: Foundation + corner logs + doorway at (2, 0, 0)
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                boolean edge = x == 0 || x == 4 || z == 0 || z == 4;
                boolean corner = (x == 0 || x == 4) && (z == 0 || z == 4);
                if (!edge) continue;
                if (x == 2 && z == 0) continue; // Doorway
                map.put(new BlockPos(x, 0, z), corner ? log : cobble);
            }
        }
        // Layer 1 & 2: Walls + windows + corner pillars
        for (int y = 1; y <= 2; y++) {
            for (int x = 0; x < 5; x++) {
                for (int z = 0; z < 5; z++) {
                    boolean edge = x == 0 || x == 4 || z == 0 || z == 4;
                    boolean corner = (x == 0 || x == 4) && (z == 0 || z == 4);
                    if (!edge) continue;
                    if (x == 2 && z == 0 && y == 1) continue; // Doorway upper
                    if (corner) {
                        map.put(new BlockPos(x, y, z), log);
                    } else if (y == 1 && (x == 2 || z == 2)) {
                        map.put(new BlockPos(x, y, z), glass);
                    } else {
                        map.put(new BlockPos(x, y, z), planks);
                    }
                }
            }
        }
        // Layer 3: Pitched stair & slab roof
        for (int x = 0; x < 5; x++) {
            map.put(new BlockPos(x, 3, 0), northStair);
            map.put(new BlockPos(x, 3, 4), southStair);
            for (int z = 1; z <= 3; z++) {
                map.put(new BlockPos(x, 3, z), slab);
            }
        }
        return new Blueprint("Sleek Test Hut (5x4x5)", 5, 4, 5, map);
    }
}