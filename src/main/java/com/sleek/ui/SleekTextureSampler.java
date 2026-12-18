package com.sleek.ui;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.MapColor;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads and caches real 16x16 ARGB block, block-entity, entity, and item textures directly
 * from Minecraft's active ResourceManager (supporting Vanilla + active Resource Packs).
 */
public final class SleekTextureSampler {

    public static final class BlockTexPack {
        public final int[] top;
        public final int[] bottom;
        public final int[] front;
        public final int[] side;
        public final int[] back;

        public BlockTexPack(int[] top, int[] bottom, int[] front, int[] side, int[] back) {
            this.top = top;
            this.bottom = bottom;
            this.front = front;
            this.side = side;
            this.back = back;
        }
    }

    private static final int[] MISSING_TILE = new int[0];
    private static final Map<Identifier, int[]> rawPng16Cache = new ConcurrentHashMap<>();
    private static final Map<String, int[]> sheetCropCache = new ConcurrentHashMap<>();
    private static final Map<BlockState, BlockTexPack> stateTexCache = new ConcurrentHashMap<>();
    private static final Map<String, int[]> itemTexCache = new ConcurrentHashMap<>();
    private static final Map<Identifier, JsonObject> modelJsonCache = new ConcurrentHashMap<>();

    private SleekTextureSampler() {}

    public static BlockTexPack getBlockTextures(BlockState state) {
        BlockTexPack cached = stateTexCache.get(state);
        if (cached != null) return cached;
        BlockTexPack resolved = resolveBlockTextures(state);
        stateTexCache.put(state, resolved);
        return resolved;
    }

    public static int[] getItemTexture(String itemIdStr) {
        if (itemIdStr == null || itemIdStr.isBlank()) return null;
        int[] cached = itemTexCache.get(itemIdStr);
        if (cached != null) return cached == MISSING_TILE ? null : cached;
        int[] resolved = resolveItemTexture(itemIdStr);
        itemTexCache.put(itemIdStr, resolved != null ? resolved : MISSING_TILE);
        return resolved;
    }

    public static int[] getTextureByPath(String pathWithOrWithoutNs) {
        Identifier id = parseTexId(pathWithOrWithoutNs);
        return id == null ? null : loadTile16(id);
    }

    private static int[] resolveItemTexture(String itemIdStr) {
        Identifier id = Identifier.tryParse(itemIdStr);
        if (id == null) return null;
        String ns = id.getNamespace();
        String path = id.getPath();

        int[] itemPng = loadTile16(Identifier.fromNamespaceAndPath(ns, "textures/item/" + path + ".png"));
        if (itemPng != null) return itemPng;

        // Many item IDs share names with item sub-models or block textures
        int[] blockPng = loadTile16(Identifier.fromNamespaceAndPath(ns, "textures/block/" + path + ".png"));
        if (blockPng != null) return blockPng;

        // Check block if registered so item frames holding blocks (chest, oak_log, crafting_table) look accurate
        if (BuiltInRegistries.BLOCK.containsKey(id)) {
            BlockState st = BuiltInRegistries.BLOCK.getValue(id).defaultBlockState();
            if (!st.isAir()) {
                return getBlockTextures(st).front;
            }
        }
        return null;
    }

    private static BlockTexPack resolveBlockTextures(BlockState state) {
        Identifier blockKey = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String ns = blockKey.getNamespace();
        String path = blockKey.getPath();

        // 1. Water & Lava fluid sheets
        if (state.is(Blocks.WATER)) {
            int[] w = tintTile(loadTile16(Identifier.withDefaultNamespace("textures/block/water_still.png")), 0x3F76E4);
            if (w == null) w = solidTile(0xD83898EC);
            return uniformPack(w);
        }
        if (state.is(Blocks.LAVA)) {
            int[] l = loadTile16(Identifier.withDefaultNamespace("textures/block/lava_still.png"));
            if (l == null) l = solidTile(0xFFF97316);
            return uniformPack(l);
        }

        // 2. Chests / Trapped Chests / Ender Chests (crop authentic Minecraft chest entity sheet!)
        if (state.getBlock() instanceof ChestBlock || state.is(Blocks.ENDER_CHEST)) {
            String chestTex;
            if (state.is(Blocks.ENDER_CHEST)) {
                chestTex = "textures/entity/chest/ender.png";
            } else if (state.is(Blocks.TRAPPED_CHEST)) {
                chestTex = "textures/entity/chest/trapped.png";
            } else if (path.contains("copper")) {
                chestTex = "textures/entity/chest/copper.png";
            } else {
                chestTex = "textures/entity/chest/normal.png";
            }
            BlockTexPack chestPack = loadChestPack(chestTex);
            if (chestPack != null) return chestPack;
        }

        // 3. Shulker Boxes (load real 64x64 entity shulker sheet)
        if (state.getBlock() instanceof ShulkerBoxBlock shulker) {
            String suffix = shulker.getColor() != null ? "_" + shulker.getColor().getName() : "";
            BlockTexPack shulkerPack = loadShulkerPack("textures/entity/shulker/shulker" + suffix + ".png");
            if (shulkerPack != null) return shulkerPack;
        }

        // 4. Beds (load real bed entity sheet or wool fallback)
        if (path.endsWith("_bed")) {
            String color = path.substring(0, path.length() - 4);
            boolean isHead = state.hasProperty(BlockStateProperties.BED_PART)
                    && state.getValue(BlockStateProperties.BED_PART).name().equals("HEAD");
            BlockTexPack bedPack = loadBedPack(color, isHead);
            if (bedPack != null) return bedPack;
        }

        // 5. Doors (upper vs lower door textures)
        if (path.endsWith("_door")) {
            boolean upper = state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF).name().equals("UPPER");
            int[] doorSide = loadTile16(Identifier.fromNamespaceAndPath(ns,
                    "textures/block/" + path + (upper ? "_top.png" : "_bottom.png")));
            if (doorSide != null) {
                return uniformPack(doorSide);
            }
        }

        // 6. Piston Head (MUST come before mob/player head check so piston_head never loads Steve's face!)
        if (path.equals("piston_head") || path.equals("moving_piston")) {
            boolean sticky = propEquals(state, "type", "sticky");
            int[] face = loadTile16(Identifier.withDefaultNamespace(sticky
                    ? "textures/block/piston_top_sticky.png"
                    : "textures/block/piston_top.png"));
            int[] back = loadTile16(Identifier.withDefaultNamespace("textures/block/piston_top.png"));
            int[] side = loadTile16(Identifier.withDefaultNamespace("textures/block/oak_planks.png"));
            if (face != null) {
                return new BlockTexPack(face, back != null ? back : face, face,
                        side != null ? side : face, back != null ? back : face);
            }
        }

        // 7. Mob & Player Skulls / Heads
        if ((path.endsWith("_head") || path.endsWith("_skull")) && !path.equals("piston_head")) {
            BlockTexPack headPack = loadHeadPack(path);
            if (headPack != null) return headPack;
        }

        // 8. Pistons (base block: sticky/normal front, or piston_inner when extended)
        if (state.getBlock() instanceof PistonBaseBlock) {
            boolean sticky = path.contains("sticky");
            boolean extended = propEquals(state, "extended", "true");
            int[] front = loadTile16(Identifier.withDefaultNamespace(extended
                    ? "textures/block/piston_inner.png"
                    : (sticky ? "textures/block/piston_top_sticky.png" : "textures/block/piston_top.png")));
            int[] back = loadTile16(Identifier.withDefaultNamespace("textures/block/piston_bottom.png"));
            int[] side = loadTile16(Identifier.withDefaultNamespace("textures/block/piston_side.png"));
            if (front != null && side != null) {
                int[] b = back != null ? back : side;
                return new BlockTexPack(side, side, front, side, b);
            }
        }

        // 9. Observers, Dispensers, Droppers, Crafters, Hoppers, Repeaters, Comparators
        if (path.equals("observer")) {
            boolean powered = propEquals(state, "powered", "true");
            int[] front = loadTile16(Identifier.withDefaultNamespace("textures/block/observer_front.png"));
            int[] back = loadTile16(Identifier.withDefaultNamespace(powered
                    ? "textures/block/observer_back_on.png" : "textures/block/observer_back.png"));
            int[] top = loadTile16(Identifier.withDefaultNamespace("textures/block/observer_top.png"));
            int[] side = loadTile16(Identifier.withDefaultNamespace("textures/block/observer_side.png"));
            if (front != null && side != null) {
                return new BlockTexPack(top != null ? top : side, top != null ? top : side,
                        front, side, back != null ? back : side);
            }
        }
        if (path.equals("dispenser") || path.equals("dropper")) {
            int[] front = loadTile16(Identifier.withDefaultNamespace("textures/block/" + path + "_front.png"));
            int[] top = loadTile16(Identifier.withDefaultNamespace("textures/block/furnace_top.png"));
            int[] side = loadTile16(Identifier.withDefaultNamespace("textures/block/furnace_side.png"));
            if (front != null && side != null) {
                return new BlockTexPack(top != null ? top : side, top != null ? top : side,
                        front, side, side);
            }
        }
        if (path.equals("hopper")) {
            int[] top = loadTile16(Identifier.withDefaultNamespace("textures/block/hopper_top.png"));
            int[] out = loadTile16(Identifier.withDefaultNamespace("textures/block/hopper_outside.png"));
            if (out != null) {
                return new BlockTexPack(top != null ? top : out, out, out, out, out);
            }
        }
        if (path.equals("repeater") || path.equals("comparator")) {
            boolean on = propEquals(state, "powered", "true");
            int[] top = loadTile16(Identifier.withDefaultNamespace("textures/block/" + path + (on ? "_on.png" : ".png")));
            int[] stone = loadTile16(Identifier.withDefaultNamespace("textures/block/smooth_stone.png"));
            if (top != null) {
                int[] s = stone != null ? stone : solidTile(0xFF9E9E9E);
                return new BlockTexPack(top, s, s, s, s);
            }
        }
        if (path.equals("target")) {
            int[] top = loadTile16(Identifier.withDefaultNamespace("textures/block/target_top.png"));
            int[] side = loadTile16(Identifier.withDefaultNamespace("textures/block/target_side.png"));
            if (side != null) {
                return new BlockTexPack(top != null ? top : side, top != null ? top : side, side, side, side);
            }
        }

        // 10. Barrels (top/bottom/open/side)
        if (state.getBlock() instanceof BarrelBlock) {
            boolean open = state.hasProperty(BlockStateProperties.OPEN) && state.getValue(BlockStateProperties.OPEN);
            int[] front = loadTile16(Identifier.withDefaultNamespace(open
                    ? "textures/block/barrel_top_open.png" : "textures/block/barrel_top.png"));
            int[] bottom = loadTile16(Identifier.withDefaultNamespace("textures/block/barrel_bottom.png"));
            int[] side = loadTile16(Identifier.withDefaultNamespace("textures/block/barrel_side.png"));
            if (front != null && side != null) {
                return new BlockTexPack(side, side, front, side, bottom != null ? bottom : front);
            }
        }

        // 11. Lit variants for furnace / smoker / blast_furnace / redstone_lamp / campfire
        boolean lit = propEquals(state, "lit", "true");

        // 10. Resolve textures from Minecraft block model JSON (covers 95% of all blocks + stairs + slabs + fences + walls!)
        Map<String, String> modelTextures = new HashMap<>();
        String modelPath = resolveModelPathFromBlockstate(ns, path);
        collectModelTextures(Identifier.fromNamespaceAndPath(ns, modelPath), modelTextures, 0);

        int[] texTop = resolveModelKey(modelTextures, "top", "up", "end", "all", "wool", "texture", "rail", "cross", "plant", "pane", "bars", "fan");
        int[] texBottom = resolveModelKey(modelTextures, "bottom", "down", "end", "all", "wool", "texture", "side", "wall");
        int[] texFront = resolveModelKey(modelTextures, lit ? "front_on" : "front", "front", "north", "all", "side", "wall", "wool", "texture", "cross", "plant", "torch", "lantern", "pane", "bars");
        int[] texSide = resolveModelKey(modelTextures, "side", "wall", "west", "east", "north", "all", "wool", "texture", "plank", "post", "bars", "pane", "cross", "plant", "torch", "lantern");
        int[] texBack = resolveModelKey(modelTextures, "south", "side", "wall", "all", "wool", "texture");

        // Special-case common vanilla overrides / overlays
        if (state.is(Blocks.GRASS_BLOCK)) {
            texTop = tintTile(loadTile16(Identifier.withDefaultNamespace("textures/block/grass_block_top.png")), 0x79C05A);
            texSide = loadTile16(Identifier.withDefaultNamespace("textures/block/grass_block_side.png"));
            texFront = texSide;
            texBack = texSide;
            texBottom = loadTile16(Identifier.withDefaultNamespace("textures/block/dirt.png"));
        } else if (state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)) {
            texSide = loadTile16(Identifier.withDefaultNamespace(state.is(Blocks.SOUL_FIRE)
                    ? "textures/block/soul_fire_0.png" : "textures/block/fire_0.png"));
            texFront = texSide;
            texTop = texSide;
        } else if (path.equals("crafting_table")) {
            texTop = loadTile16(Identifier.withDefaultNamespace("textures/block/crafting_table_top.png"));
            texFront = loadTile16(Identifier.withDefaultNamespace("textures/block/crafting_table_front.png"));
            texSide = loadTile16(Identifier.withDefaultNamespace("textures/block/crafting_table_side.png"));
            texBottom = loadTile16(Identifier.withDefaultNamespace("textures/block/oak_planks.png"));
        } else if (path.equals("bookshelf")) {
            texTop = loadTile16(Identifier.withDefaultNamespace("textures/block/oak_planks.png"));
            texBottom = texTop;
            texSide = loadTile16(Identifier.withDefaultNamespace("textures/block/bookshelf.png"));
            texFront = texSide;
        } else if (path.equals("enchanting_table")) {
            texTop = loadTile16(Identifier.withDefaultNamespace("textures/block/enchanting_table_top.png"));
            texSide = loadTile16(Identifier.withDefaultNamespace("textures/block/enchanting_table_side.png"));
            texFront = texSide;
            texBottom = loadTile16(Identifier.withDefaultNamespace("textures/block/enchanting_table_bottom.png"));
        } else if (path.contains("furnace") || path.equals("smoker")) {
            String baseTex = path;
            if (lit) {
                int[] onFront = loadTile16(Identifier.fromNamespaceAndPath(ns, "textures/block/" + baseTex + "_front_on.png"));
                if (onFront != null) texFront = onFront;
            }
        } else if (path.equals("redstone_lamp") && lit) {
            int[] on = loadTile16(Identifier.withDefaultNamespace("textures/block/redstone_lamp_on.png"));
            if (on != null) texTop = texBottom = texFront = texSide = texBack = on;
        } else if (path.equals("scaffolding")) {
            texTop = loadTile16(Identifier.withDefaultNamespace("textures/block/scaffolding_top.png"));
            texSide = loadTile16(Identifier.withDefaultNamespace("textures/block/scaffolding_side.png"));
            texBottom = loadTile16(Identifier.withDefaultNamespace("textures/block/scaffolding_bottom.png"));
            texFront = texSide;
        }

        // Direct path fallback if JSON lookup missed (common for slabs/stairs/walls/fences/planks)
        if (texTop == null && texSide == null && texFront == null) {
            int[] direct = loadFallbackTextureByName(ns, path);
            texTop = texBottom = texFront = texSide = texBack = direct;
        }

        // Foliage biome tinting (leaves, vines, ferns, short/tall grass, lily pad)
        if (state.getBlock() instanceof LeavesBlock || path.equals("vine") || path.equals("lily_pad")
                || path.equals("short_grass") || path.equals("tall_grass")
                || path.equals("fern") || path.equals("large_fern") || path.equals("sugar_cane")) {
            int tint = resolveFoliageTint(path);
            if (tint != 0xFFFFFF) {
                texTop = tintTile(texTop, tint);
                texBottom = tintTile(texBottom, tint);
                texFront = tintTile(texFront, tint);
                texSide = tintTile(texSide, tint);
                texBack = tintTile(texBack, tint);
            }
        } else if (path.equals("redstone_wire")) {
            int power = propInt(state, "power", 0);
            int tint = power > 0 ? 0xFF2B1F : 0x8F1111;
            int[] dot = loadTile16(Identifier.withDefaultNamespace("textures/block/redstone_dust_dot.png"));
            int[] line = loadTile16(Identifier.withDefaultNamespace("textures/block/redstone_dust_line0.png"));
            int[] combined = new int[256];
            for (int i = 0; i < 256; i++) {
                int c = (dot != null && ((dot[i] >>> 24) & 0xFF) > 20) ? dot[i]
                        : (line != null ? line[i] : 0);
                combined[i] = c;
            }
            int[] wire = tintTile(combined, tint);
            if (wire == null) wire = solidTile(0xFF000000 | tint);
            return uniformPack(wire);
        }

        int[] base = texSide != null ? texSide : (texTop != null ? texTop : (texFront != null ? texFront : fallbackProceduralTile(state)));
        if (texTop == null) texTop = base;
        if (texBottom == null) texBottom = texTop;
        if (texFront == null) texFront = base;
        if (texSide == null) texSide = base;
        if (texBack == null) texBack = texSide;

        return new BlockTexPack(texTop, texBottom, texFront, texSide, texBack);
    }

    private static int resolveFoliageTint(String path) {
        if (path.contains("spruce")) return 0x619961;
        if (path.contains("birch")) return 0x80A755;
        if (path.contains("cherry") || path.contains("azalea") || path.contains("pale_oak")) return 0xFFFFFF;
        return 0x69B44D;
    }

    private static int[] loadFallbackTextureByName(String ns, String path) {
        String[] candidates = {
                path,
                path.replace("_slab", ""),
                path.replace("_stairs", ""),
                path.replace("_wall", ""),
                path.replace("_fence_gate", "_planks"),
                path.replace("_fence", "_planks"),
                path.replace("_button", ""),
                path.replace("_pressure_plate", ""),
                path.replace("_trapdoor", "_trapdoor"),
                path.replace("_pane", ""),
                path + "_top",
                path + "_side",
                path + "_front"
        };
        for (String cand : candidates) {
            int[] t = loadTile16(Identifier.fromNamespaceAndPath(ns, "textures/block/" + cand + ".png"));
            if (t != null) return t;
            t = loadTile16(Identifier.fromNamespaceAndPath(ns, "textures/block/" + cand + "_planks.png"));
            if (t != null) return t;
        }
        // Wood types matching stripped/smooth/brick conventions
        if (path.contains("cobble")) {
            int[] t = loadTile16(Identifier.withDefaultNamespace("textures/block/cobblestone.png"));
            if (t != null) return t;
        }
        if (path.contains("stone_brick")) {
            int[] t = loadTile16(Identifier.withDefaultNamespace("textures/block/stone_bricks.png"));
            if (t != null) return t;
        }
        if (path.contains("quartz")) {
            int[] t = loadTile16(Identifier.withDefaultNamespace("textures/block/quartz_block_side.png"));
            if (t != null) return t;
        }
        if (path.contains("prismarine")) {
            int[] t = loadTile16(Identifier.withDefaultNamespace("textures/block/prismarine.png"));
            if (t != null) return t;
        }
        return null;
    }

    private static String resolveModelPathFromBlockstate(String ns, String blockPath) {
        Identifier bsId = Identifier.fromNamespaceAndPath(ns, "blockstates/" + blockPath + ".json");
        try {
            ResourceManager rm = Minecraft.getInstance().getResourceManager();
            Optional<Resource> opt = rm.getResource(bsId);
            if (opt.isPresent()) {
                try (InputStream is = opt.get().open();
                     InputStreamReader r = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                    JsonObject root = JsonParser.parseReader(r).getAsJsonObject();
                    if (root.has("variants") && root.get("variants").isJsonObject()) {
                        JsonObject vars = root.getAsJsonObject("variants");
                        for (Map.Entry<String, JsonElement> e : vars.entrySet()) {
                            String model = extractModelFromElement(e.getValue());
                            if (model != null) return stripNamespaceModelPrefix(model);
                        }
                    } else if (root.has("multipart") && root.get("multipart").isJsonArray()) {
                        for (JsonElement e : root.getAsJsonArray("multipart")) {
                            if (e.isJsonObject() && e.getAsJsonObject().has("apply")) {
                                String model = extractModelFromElement(e.getAsJsonObject().get("apply"));
                                if (model != null) return stripNamespaceModelPrefix(model);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return "block/" + blockPath;
    }

    private static String extractModelFromElement(JsonElement el) {
        if (el == null) return null;
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("model")) return obj.get("model").getAsString();
        } else if (el.isJsonArray() && !el.getAsJsonArray().isEmpty()) {
            return extractModelFromElement(el.getAsJsonArray().get(0));
        }
        return null;
    }

    private static String stripNamespaceModelPrefix(String modelRef) {
        int colon = modelRef.indexOf(':');
        String p = colon >= 0 ? modelRef.substring(colon + 1) : modelRef;
        return p.startsWith("models/") ? p.substring("models/".length()) : p;
    }

    private static void collectModelTextures(Identifier modelId, Map<String, String> out, int depth) {
        if (depth > 5 || modelId == null) return;
        Identifier resId = Identifier.fromNamespaceAndPath(
                modelId.getNamespace(), "models/" + modelId.getPath() + ".json");
        JsonObject obj = modelJsonCache.computeIfAbsent(resId, id -> {
            try {
                Optional<Resource> opt = Minecraft.getInstance().getResourceManager().getResource(id);
                if (opt.isEmpty()) return new JsonObject();
                try (InputStream is = opt.get().open();
                     InputStreamReader r = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                    return JsonParser.parseReader(r).getAsJsonObject();
                }
            } catch (Exception e) {
                return new JsonObject();
            }
        });
        if (obj.size() == 0) return;

        if (obj.has("parent") && obj.get("parent").isJsonPrimitive()) {
            String parentStr = obj.get("parent").getAsString();
            Identifier pId = Identifier.tryParse(parentStr.contains(":") ? parentStr : "minecraft:" + parentStr);
            if (pId != null) {
                collectModelTextures(pId, out, depth + 1);
            }
        }
        if (obj.has("textures") && obj.get("textures").isJsonObject()) {
            JsonObject texObj = obj.getAsJsonObject("textures");
            for (Map.Entry<String, JsonElement> e : texObj.entrySet()) {
                if (e.getValue().isJsonPrimitive()) {
                    out.put(e.getKey(), e.getValue().getAsString());
                }
            }
        }
    }

    private static int[] resolveModelKey(Map<String, String> texMap, String... keys) {
        for (String key : keys) {
            String val = texMap.get(key);
            int hops = 0;
            while (val != null && val.startsWith("#") && hops++ < 5) {
                val = texMap.get(val.substring(1));
            }
            if (val != null && !val.startsWith("#")) {
                Identifier id = parseTexId(val);
                if (id != null) {
                    int[] loaded = loadTile16(id);
                    if (loaded != null) return loaded;
                }
            }
        }
        return null;
    }

    private static Identifier parseTexId(String texRef) {
        if (texRef == null || texRef.isBlank()) return null;
        String clean = texRef.trim();
        int colon = clean.indexOf(':');
        String ns = colon >= 0 ? clean.substring(0, colon) : "minecraft";
        String path = colon >= 0 ? clean.substring(colon + 1) : clean;
        if (!path.startsWith("textures/")) path = "textures/" + path;
        if (!path.endsWith(".png")) path = path + ".png";
        return Identifier.tryParse(ns + ":" + path);
    }

    private static int[] loadTile16(Identifier id) {
        if (id == null) return null;
        int[] cached = rawPng16Cache.get(id);
        if (cached != null) return cached == MISSING_TILE ? null : cached;

        try {
            Optional<Resource> opt = Minecraft.getInstance().getResourceManager().getResource(id);
            if (opt.isEmpty()) {
                rawPng16Cache.put(id, MISSING_TILE);
                return null;
            }
            try (InputStream is = opt.get().open();
                 NativeImage img = NativeImage.read(is)) {
                int w = img.getWidth();
                int h = img.getHeight();
                if (w <= 0 || h <= 0) {
                    rawPng16Cache.put(id, MISSING_TILE);
                    return null;
                }
                // Crop frame 0 if vertical animated strip (e.g. water_still, lava_still, magma)
                int sampleH = (h > w && (h % w == 0)) ? w : h;
                int[] out = new int[256];
                for (int ty = 0; ty < 16; ty++) {
                    int sy = Math.min(sampleH - 1, (ty * sampleH) / 16 + Math.max(0, sampleH / 32));
                    for (int tx = 0; tx < 16; tx++) {
                        int sx = Math.min(w - 1, (tx * w) / 16 + Math.max(0, w / 32));
                        out[ty * 16 + tx] = img.getPixel(sx, sy);
                    }
                }
                rawPng16Cache.put(id, out);
                return out;
            }
        } catch (Exception ignored) {
            rawPng16Cache.put(id, MISSING_TILE);
            return null;
        }
    }

    private static int[] cropSheetTile(String sheetPath, int u, int v, int rw, int rh) {
        String key = sheetPath + ":" + u + "," + v + "," + rw + "," + rh;
        int[] cached = sheetCropCache.get(key);
        if (cached != null) return cached == MISSING_TILE ? null : cached;

        Identifier id = Identifier.withDefaultNamespace(sheetPath);
        try {
            Optional<Resource> opt = Minecraft.getInstance().getResourceManager().getResource(id);
            if (opt.isEmpty()) {
                sheetCropCache.put(key, MISSING_TILE);
                return null;
            }
            try (InputStream is = opt.get().open();
                 NativeImage img = NativeImage.read(is)) {
                int w = img.getWidth();
                int h = img.getHeight();
                // Scale UV coordinates automatically for HD resource packs (64x64 baseline)
                float sxScale = w / 64.0f;
                float syScale = h / 64.0f;
                int[] out = new int[256];
                for (int ty = 0; ty < 16; ty++) {
                    int sy = Math.clamp(Math.round((v + (ty + 0.5f) * rh / 16.0f) * syScale), 0, h - 1);
                    for (int tx = 0; tx < 16; tx++) {
                        int sx = Math.clamp(Math.round((u + (tx + 0.5f) * rw / 16.0f) * sxScale), 0, w - 1);
                        out[ty * 16 + tx] = img.getPixel(sx, sy);
                    }
                }
                sheetCropCache.put(key, out);
                return out;
            }
        } catch (Exception ignored) {
            sheetCropCache.put(key, MISSING_TILE);
            return null;
        }
    }

    private static int[] flipVertical(int[] src) {
        if (src == null) return null;
        int[] out = new int[256];
        for (int y = 0; y < 16; y++) {
            System.arraycopy(src, (15 - y) * 16, out, y * 16, 16);
        }
        return out;
    }

    private static BlockTexPack loadChestPack(String sheetPath) {
        // MC 1.15+ chest entity atlas stores lid & base sections vertically inverted on the 64x64 sheet
        int[] top = flipVertical(cropSheetTile(sheetPath, 28, 0, 14, 14));
        if (top == null) return null;
        int[] bottom = cropSheetTile(sheetPath, 14, 19, 14, 14);
        int[] sideLid = flipVertical(cropSheetTile(sheetPath, 0, 14, 14, 5));
        int[] sideBody = flipVertical(cropSheetTile(sheetPath, 0, 33, 14, 10));
        int[] side = combineVertical(sideLid, 5, sideBody, 11);

        int[] frontLid = flipVertical(cropSheetTile(sheetPath, 14, 14, 14, 5));
        int[] frontBody = flipVertical(cropSheetTile(sheetPath, 14, 33, 14, 10));
        int[] front = combineVertical(frontLid, 5, frontBody, 11);
        // Crisp Minecraft silver latch on front upper center
        for (int ly = 4; ly <= 7; ly++) {
            front[ly * 16 + 7] = (ly == 4 || ly == 7) ? 0xFF7A7A7A : 0xFFDCDCDC;
            front[ly * 16 + 8] = (ly == 4 || ly == 7) ? 0xFF6B6B6B : 0xFFC2C2C2;
        }
        return new BlockTexPack(top, bottom != null ? bottom : top, front, side, side);
    }

    private static BlockTexPack loadShulkerPack(String sheetPath) {
        int[] top = cropSheetTile(sheetPath, 16, 0, 16, 16);
        if (top == null) return null;
        int[] bottom = cropSheetTile(sheetPath, 32, 28, 16, 16);
        int[] sideLid = cropSheetTile(sheetPath, 0, 16, 16, 12);
        int[] sideBase = cropSheetTile(sheetPath, 0, 44, 16, 8);
        int[] side = combineVertical(sideLid, 10, sideBase, 6);
        return new BlockTexPack(top, bottom != null ? bottom : top, side, side, side);
    }

    private static BlockTexPack loadBedPack(String color, boolean isHead) {
        String sheet = "textures/entity/bed/" + color + ".png";
        int[] top = isHead ? cropSheetTile(sheet, 6, 6, 16, 16) : cropSheetTile(sheet, 6, 28, 16, 16);
        if (top == null) {
            int[] wool = loadTile16(Identifier.withDefaultNamespace("textures/block/" + color + "_wool.png"));
            if (wool == null) return null;
            top = isHead ? solidTile(0xFFEDEDED) : wool;
            int[] plank = loadTile16(Identifier.withDefaultNamespace("textures/block/oak_planks.png"));
            return new BlockTexPack(top, plank != null ? plank : wool, wool, wool, wool);
        }
        int[] side = isHead ? cropSheetTile(sheet, 0, 6, 6, 16) : cropSheetTile(sheet, 0, 28, 6, 16);
        int[] front = isHead ? cropSheetTile(sheet, 6, 0, 16, 6) : cropSheetTile(sheet, 22, 22, 16, 6);
        int[] plank = loadTile16(Identifier.withDefaultNamespace("textures/block/oak_planks.png"));
        return new BlockTexPack(top, plank != null ? plank : top,
                front != null ? front : top, side != null ? side : top, front != null ? front : top);
    }

    private static BlockTexPack loadHeadPack(String path) {
        String sheet;
        if (path.contains("wither")) sheet = "textures/entity/skeleton/wither_skeleton.png";
        else if (path.contains("skeleton")) sheet = "textures/entity/skeleton/skeleton.png";
        else if (path.contains("zombie")) sheet = "textures/entity/zombie/zombie.png";
        else if (path.contains("creeper")) sheet = "textures/entity/creeper/creeper.png";
        else sheet = "textures/entity/player/wide/steve.png";

        int[] front = cropSheetTile(sheet, 8, 8, 8, 8);
        if (front == null) return null;
        int[] top = cropSheetTile(sheet, 8, 0, 8, 8);
        int[] side = cropSheetTile(sheet, 0, 8, 8, 8);
        int[] back = cropSheetTile(sheet, 24, 8, 8, 8);
        return new BlockTexPack(top != null ? top : front, front, front,
                side != null ? side : front, back != null ? back : front);
    }

    private static int[] combineVertical(int[] upper, int upperRows, int[] lower, int lowerRows) {
        int[] out = new int[256];
        for (int y = 0; y < 16; y++) {
            int[] src = (y < upperRows) ? upper : lower;
            int srcY = (y < upperRows)
                    ? (y * 16) / Math.max(1, upperRows)
                    : ((y - upperRows) * 16) / Math.max(1, lowerRows);
            srcY = Math.clamp(srcY, 0, 15);
            if (src != null) {
                System.arraycopy(src, srcY * 16, out, y * 16, 16);
            }
        }
        return out;
    }

    private static BlockTexPack uniformPack(int[] tile) {
        return new BlockTexPack(tile, tile, tile, tile, tile);
    }

    private static int[] tintTile(int[] src, int tintRgb) {
        if (src == null) return null;
        int tr = (tintRgb >> 16) & 0xFF;
        int tg = (tintRgb >> 8) & 0xFF;
        int tb = tintRgb & 0xFF;
        int[] out = new int[256];
        for (int i = 0; i < 256; i++) {
            int c = src[i];
            int a = (c >>> 24) & 0xFF;
            if (a == 0) {
                out[i] = 0;
                continue;
            }
            int r = (((c >> 16) & 0xFF) * tr) / 255;
            int g = (((c >> 8) & 0xFF) * tg) / 255;
            int b = ((c & 0xFF) * tb) / 255;
            out[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return out;
    }

    private static boolean propEquals(BlockState state, String propName, String expectedLower) {
        for (var prop : state.getProperties()) {
            if (prop.getName().equals(propName)) {
                return String.valueOf(state.getValue(prop)).equalsIgnoreCase(expectedLower);
            }
        }
        return false;
    }

    private static int propInt(BlockState state, String propName, int fallback) {
        for (var prop : state.getProperties()) {
            if (prop.getName().equals(propName)) {
                Object v = state.getValue(prop);
                if (v instanceof Integer iv) return iv;
                try {
                    return Integer.parseInt(String.valueOf(v));
                } catch (NumberFormatException ignored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private static int[] solidTile(int argb) {
        int[] out = new int[256];
        java.util.Arrays.fill(out, argb);
        return out;
    }

    private static int[] fallbackProceduralTile(BlockState state) {
        MapColor mc = state.getBlock().defaultMapColor();
        int rgb = (mc != null && mc != MapColor.NONE && mc.col != 0) ? mc.col : 0x94A3B8;
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int[] out = new int[256];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean border = x == 0 || y == 0 || x == 15 || y == 15;
                int hash = ((x * 73856093) ^ (y * 19349663)) & 15;
                float mult = border ? 0.90f : (0.94f + hash / 130.0f);
                int cr = Math.clamp(Math.round(r * mult), 0, 255);
                int cg = Math.clamp(Math.round(g * mult), 0, 255);
                int cb = Math.clamp(Math.round(b * mult), 0, 255);
                out[y * 16 + x] = 0xFF000000 | (cr << 16) | (cg << 8) | cb;
            }
        }
        return out;
    }
}
