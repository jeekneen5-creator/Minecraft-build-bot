package com.sleek.blueprint;

import com.sleek.SleekClient;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class BlueprintParser {
    private BlueprintParser() {}

    public static Blueprint load(Path path) throws IOException {
        CompoundTag root = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
        String fileName = path.getFileName().toString();
        String lower = fileName.toLowerCase(Locale.ROOT);
        String cleanName = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;

        if (lower.endsWith(".litematic")) {
            return parseLitematic(cleanName, root);
        } else if (lower.endsWith(".schem")) {
            return parseSpongeSchem(cleanName, root);
        } else if (lower.endsWith(".nbt")) {
            return parseVanillaStructureNbt(cleanName, root);
        } else {
            throw new IOException("Unsupported format (use .litematic, Sponge .schem, or Structure .nbt)");
        }
    }

    private static Blueprint parseLitematic(String defaultName, CompoundTag root) {
        CompoundTag metadata = root.getCompoundOrEmpty("Metadata");
        String title = metadata.getStringOr("Name", defaultName);
        if (title.isBlank()) title = defaultName;

        CompoundTag regions = root.getCompoundOrEmpty("Regions");
        Map<BlockPos, BlockState> rawBlocks = new HashMap<>();
        List<String> unknownBlocks = new ArrayList<>();

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        for (String regionName : regions.keySet()) {
            CompoundTag region = regions.getCompoundOrEmpty(regionName);
            CompoundTag posTag = region.getCompoundOrEmpty("Position");
            CompoundTag sizeTag = region.getCompoundOrEmpty("Size");

            int rx = posTag.getIntOr("x", 0);
            int ry = posTag.getIntOr("y", 0);
            int rz = posTag.getIntOr("z", 0);

            int sx = sizeTag.getIntOr("x", 0);
            int sy = sizeTag.getIntOr("y", 0);
            int sz = sizeTag.getIntOr("z", 0);

            int sizeX = Math.abs(sx);
            int sizeY = Math.abs(sy);
            int sizeZ = Math.abs(sz);
            if (sizeX == 0 || sizeY == 0 || sizeZ == 0) continue;

            // Litematica supports negative region sizes
            int baseX = sx < 0 ? rx + sx + 1 : rx;
            int baseY = sy < 0 ? ry + sy + 1 : ry;
            int baseZ = sz < 0 ? rz + sz + 1 : rz;

            ListTag paletteTag = region.getListOrEmpty("BlockStatePalette");
            List<BlockState> palette = new ArrayList<>(paletteTag.size());
            for (int i = 0; i < paletteTag.size(); i++) {
                palette.add(parseLitematicaPaletteEntry(paletteTag.getCompoundOrEmpty(i), unknownBlocks));
            }
            if (palette.isEmpty()) continue;

            long[] states = region.getLongArray("BlockStates").orElse(new long[0]);
            if (states.length == 0) continue;

            int bitsPerEntry = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, palette.size() - 1)));
            long mask = (1L << bitsPerEntry) - 1L;

            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    for (int x = 0; x < sizeX; x++) {
                        long index = ((long) y * sizeZ + z) * sizeX + x;
                        long startBit = index * bitsPerEntry;
                        int startLong = (int) (startBit >>> 6);
                        int bitOffset = (int) (startBit & 63);

                        if (startLong >= states.length) continue;

                        long rawValue;
                        if (bitOffset + bitsPerEntry <= 64) {
                            rawValue = (states[startLong] >>> bitOffset) & mask;
                        } else {
                            int remaining = 64 - bitOffset;
                            long nextWord = (startLong + 1 < states.length) ? states[startLong + 1] : 0L;
                            rawValue = ((states[startLong] >>> bitOffset) | (nextWord << remaining)) & mask;
                        }

                        int paletteIdx = (int) rawValue;
                        if (paletteIdx < 0 || paletteIdx >= palette.size()) continue;

                        BlockState state = palette.get(paletteIdx);
                        if (state.isAir()) continue;

                        int wx = baseX + x;
                        int wy = baseY + y;
                        int wz = baseZ + z;
                        rawBlocks.put(new BlockPos(wx, wy, wz), state);

                        if (wx < minX) minX = wx;
                        if (wy < minY) minY = wy;
                        if (wz < minZ) minZ = wz;
                        if (wx > maxX) maxX = wx;
                        if (wy > maxY) maxY = wy;
                        if (wz > maxZ) maxZ = wz;
                    }
                }
            }
        }

        if (rawBlocks.isEmpty()) {
            return new Blueprint(title, 1, 1, 1, Map.of());
        }

        // Normalize blueprint so minimum corner starts cleanly at (0, 0, 0)
        Map<BlockPos, BlockState> normalized = new HashMap<>(rawBlocks.size());
        for (Map.Entry<BlockPos, BlockState> entry : rawBlocks.entrySet()) {
            BlockPos p = entry.getKey();
            normalized.put(new BlockPos(p.getX() - minX, p.getY() - minY, p.getZ() - minZ), entry.getValue());
        }

        int width = maxX - minX + 1;
        int height = maxY - minY + 1;
        int length = maxZ - minZ + 1;
        if (!unknownBlocks.isEmpty()) {
            SleekClient.LOGGER.warn("Skipped {} unrecognized block ID(s) in '{}': {}",
                    unknownBlocks.size(), title, unknownBlocks.stream().distinct().limit(5).toList());
        }
        SleekClient.debugLog("Loaded .litematic '{}': {}x{}x{} ({} blocks)", title, width, height, length, normalized.size());
        return new Blueprint(title, width, height, length, normalized);
    }

    private static Blueprint parseSpongeSchem(String defaultName, CompoundTag root) {
        // Sponge v3 wraps inside "Schematic"; v2 uses root directly
        CompoundTag schem = root.contains("Schematic") ? root.getCompoundOrEmpty("Schematic") : root;
        CompoundTag meta = schem.getCompoundOrEmpty("Metadata");
        String title = meta.getStringOr("Name", defaultName);
        if (title.isBlank()) title = defaultName;
        int width = Short.toUnsignedInt(schem.getShortOr("Width", (short) 0));
        int height = Short.toUnsignedInt(schem.getShortOr("Height", (short) 0));
        int length = Short.toUnsignedInt(schem.getShortOr("Length", (short) 0));

        CompoundTag blocksContainer = schem.contains("Blocks") ? schem.getCompoundOrEmpty("Blocks") : schem;
        CompoundTag paletteTag = blocksContainer.getCompoundOrEmpty("Palette");
        byte[] blockData = blocksContainer.getByteArray(schem.contains("Blocks") ? "Data" : "BlockData").orElse(new byte[0]);

        List<String> unknownBlocks = new ArrayList<>();
        Map<Integer, BlockState> palette = new HashMap<>();
        for (String stateStr : paletteTag.keySet()) {
            int id = paletteTag.getIntOr(stateStr, -1);
            if (id >= 0) {
                palette.put(id, parseBlockStateString(stateStr, unknownBlocks));
            }
        }

        Map<BlockPos, BlockState> blocks = new HashMap<>();
        int byteIdx = 0;
        long blockIdx = 0L;
        long maxBlocks = Math.min(16_000_000L, (long) width * height * length);

        while (byteIdx < blockData.length && blockIdx < maxBlocks) {
            int value = 0;
            int shift = 0;
            while (byteIdx < blockData.length) {
                int b = blockData[byteIdx++] & 0xFF;
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
                if (shift > 35) break;
            }

            BlockState state = palette.get(value);
            if (state != null && !state.isAir()) {
                long layerSize = (long) width * length;
                int y = (int) (blockIdx / layerSize);
                int rem = (int) (blockIdx % layerSize);
                int z = rem / width;
                int x = rem % width;
                blocks.put(new BlockPos(x, y, z), state);
            }
            blockIdx++;
        }

        if (!unknownBlocks.isEmpty()) {
            SleekClient.LOGGER.warn("Skipped {} unrecognized block ID(s) in '{}': {}",
                    unknownBlocks.size(), title, unknownBlocks.stream().distinct().limit(5).toList());
        }
        SleekClient.debugLog("Loaded .schem '{}': {}x{}x{} ({} blocks)", title, width, height, length, blocks.size());
        return new Blueprint(title, Math.max(1, width), Math.max(1, height), Math.max(1, length), blocks);
    }

    /**
     * Parses Vanilla Minecraft Structure Block (.nbt) files (supporting both single "palette"
     * and multi-variant "palettes", skipping air and minecraft:structure_void, and normalizing to (0,0,0)).
     */
    private static Blueprint parseVanillaStructureNbt(String defaultName, CompoundTag root) {
        String title = defaultName;
        List<String> unknownBlocks = new ArrayList<>();

        ListTag paletteTag = root.getListOrEmpty("palette");
        if (paletteTag.isEmpty() && root.contains("palettes")) {
            ListTag palettes = root.getListOrEmpty("palettes");
            if (!palettes.isEmpty()) {
                paletteTag = palettes.getListOrEmpty(0);
            }
        }
        List<BlockState> palette = new ArrayList<>(paletteTag.size());
        for (int i = 0; i < paletteTag.size(); i++) {
            palette.add(parseLitematicaPaletteEntry(paletteTag.getCompoundOrEmpty(i), unknownBlocks));
        }

        Map<BlockPos, BlockState> rawBlocks = new HashMap<>();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        ListTag blocksTag = root.getListOrEmpty("blocks");
        for (int i = 0; i < blocksTag.size(); i++) {
            CompoundTag entry = blocksTag.getCompoundOrEmpty(i);
            int stateIdx = entry.getIntOr("state", -1);
            if (stateIdx < 0 || stateIdx >= palette.size()) continue;
            BlockState state = palette.get(stateIdx);
            if (state.isAir() || state.is(Blocks.STRUCTURE_VOID)) continue;

            ListTag posTag = entry.getListOrEmpty("pos");
            if (posTag.size() < 3) continue;
            int bx = posTag.getIntOr(0, 0);
            int by = posTag.getIntOr(1, 0);
            int bz = posTag.getIntOr(2, 0);

            rawBlocks.put(new BlockPos(bx, by, bz), state);
            if (bx < minX) minX = bx;
            if (by < minY) minY = by;
            if (bz < minZ) minZ = bz;
            if (bx > maxX) maxX = bx;
            if (by > maxY) maxY = by;
            if (bz > maxZ) maxZ = bz;
        }

        if (rawBlocks.isEmpty()) {
            ListTag sizeTag = root.getListOrEmpty("size");
            int sw = sizeTag.size() >= 3 ? Math.max(1, sizeTag.getIntOr(0, 1)) : 1;
            int sh = sizeTag.size() >= 3 ? Math.max(1, sizeTag.getIntOr(1, 1)) : 1;
            int sl = sizeTag.size() >= 3 ? Math.max(1, sizeTag.getIntOr(2, 1)) : 1;
            return new Blueprint(title, sw, sh, sl, Map.of());
        }

        Map<BlockPos, BlockState> normalized = new HashMap<>(rawBlocks.size());
        for (Map.Entry<BlockPos, BlockState> e : rawBlocks.entrySet()) {
            BlockPos p = e.getKey();
            normalized.put(new BlockPos(p.getX() - minX, p.getY() - minY, p.getZ() - minZ), e.getValue());
        }
        int width = maxX - minX + 1;
        int height = maxY - minY + 1;
        int length = maxZ - minZ + 1;
        if (!unknownBlocks.isEmpty()) {
            SleekClient.LOGGER.warn("Skipped {} unrecognized block ID(s) in '{}': {}",
                    unknownBlocks.size(), title, unknownBlocks.stream().distinct().limit(5).toList());
        }
        SleekClient.debugLog("Loaded structure .nbt '{}': {}x{}x{} ({} blocks)", title, width, height, length, normalized.size());
        return new Blueprint(title, width, height, length, normalized);
    }

    private static BlockState parseLitematicaPaletteEntry(CompoundTag entry, List<String> unknownBlocks) {
        String blockIdStr = entry.getStringOr("Name", "minecraft:air");
        Block block = lookupBlock(blockIdStr, unknownBlocks);
        BlockState state = block.defaultBlockState();
        if (state.isAir()) return state;

        CompoundTag props = entry.getCompoundOrEmpty("Properties");
        for (String key : props.keySet()) {
            String val = props.getStringOr(key, "");
            Property<?> prop = block.getStateDefinition().getProperty(key);
            if (prop != null && !val.isEmpty()) {
                state = applyProperty(state, prop, val);
            }
        }
        return state;
    }

    private static BlockState parseBlockStateString(String spec, List<String> unknownBlocks) {
        int bracket = spec.indexOf('[');
        String blockName = bracket >= 0 ? spec.substring(0, bracket) : spec;
        Block block = lookupBlock(blockName, unknownBlocks);
        BlockState state = block.defaultBlockState();
        if (state.isAir() || bracket < 0 || !spec.endsWith("]")) return state;

        String propsBody = spec.substring(bracket + 1, spec.length() - 1);
        for (String pair : propsBody.split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String key = pair.substring(0, eq).trim();
            String val = pair.substring(eq + 1).trim();
            Property<?> prop = block.getStateDefinition().getProperty(key);
            if (prop != null) {
                state = applyProperty(state, prop, val);
            }
        }
        return state;
    }

    private static Block lookupBlock(String idStr, List<String> unknownBlocks) {
        Identifier id = Identifier.tryParse(idStr);
        if (id == null) {
            if (!idStr.isBlank()) unknownBlocks.add(idStr);
            return Blocks.AIR;
        }
        if (!BuiltInRegistries.BLOCK.containsKey(id)) {
            if (!"minecraft:air".equals(idStr) && !"minecraft:cave_air".equals(idStr)
                    && !"minecraft:void_air".equals(idStr) && !"minecraft:structure_void".equals(idStr)) {
                unknownBlocks.add(idStr);
            }
            return Blocks.AIR;
        }
        return BuiltInRegistries.BLOCK.getValue(id);
    }

    private static <T extends Comparable<T>> BlockState applyProperty(BlockState state, Property<T> prop, String valStr) {
        Optional<T> parsed = prop.getValue(valStr);
        return parsed.map(val -> state.setValue(prop, val)).orElse(state);
    }
}