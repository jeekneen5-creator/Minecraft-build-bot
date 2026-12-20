package com.sleek.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.human.AutoDigController;
import com.sleek.human.HumanRhythmEngine;
import com.sleek.survival.SurvivalSupplyManager;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Persists per-world / per-server build sessions (active blueprint path, origin, rotation,
 * dimension, and tagged supply chests & water sources) to {@code config/sleek-session.json}
 * so players can pause, play normally, relog, and resume cleanly later.
 */
public final class SleekSessionStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path SESSION_PATH = FabricLoader.getInstance()
            .getConfigDir()
            .resolve("sleek-session.json");

    public static final class WorldSession {
        public String blueprintPath = null;
        public boolean isDemoHut = false;
        public String blueprintName = null;
        public String dimensionId = null;
        public Integer originX = null;
        public Integer originY = null;
        public Integer originZ = null;
        public String rotation = "NONE";
        public boolean hiddenByUser = false;
        public Long personaSeed = null;
        public Map<String, List<int[]>> taggedChestsByDim = new HashMap<>();
        public Map<String, List<int[]>> taggedWaterByDim = new HashMap<>();
        public Map<String, Map<String, Map<String, Integer>>> chestMemoryByDim = new HashMap<>();
        public Integer quarryMinX = null;
        public Integer quarryMinY = null;
        public Integer quarryMinZ = null;
        public Integer quarryMaxX = null;
        public Integer quarryMaxY = null;
        public Integer quarryMaxZ = null;
        public String quarryDimensionId = null;
    }

    private static final class StoreRoot {
        public Map<String, WorldSession> worlds = new HashMap<>();
    }

    private static StoreRoot root = new StoreRoot();
    private static boolean suppressSave = false;
    private static String lastKnownWorldKey = null;

    private SleekSessionStore() {}

    public static void load() {
        if (!Files.exists(SESSION_PATH)) return;
        try {
            String json = Files.readString(SESSION_PATH);
            StoreRoot parsed = GSON.fromJson(json, StoreRoot.class);
            if (parsed != null && parsed.worlds != null) {
                root = parsed;
            }
        } catch (Exception e) {
            SleekClient.LOGGER.warn("Could not read sleek-session.json: {}", e.getMessage());
        }
    }

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SleekSessionIO");
        t.setDaemon(true);
        return t;
    });

    private static void writeDisk() {
        String payload = GSON.toJson(root);
        IO_EXECUTOR.submit(() -> writePayloadToDisk(payload));
    }

    public static void flushSync() {
        try {
            String payload = GSON.toJson(root);
            IO_EXECUTOR.submit(() -> writePayloadToDisk(payload)).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    private static void writePayloadToDisk(String payload) {
        try {
            Files.createDirectories(SESSION_PATH.getParent());
            Path tmp = SESSION_PATH.resolveSibling("sleek-session.json.tmp");
            Files.writeString(tmp, payload);
            Files.move(tmp, SESSION_PATH, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            try {
                Files.writeString(SESSION_PATH, payload);
            } catch (Exception inner) {
                SleekClient.LOGGER.warn("Could not save sleek-session.json: {}", inner.getMessage());
            }
        }
    }

    public static String getWorldKey(Minecraft mc) {
        if (mc == null) return null;
        ServerData server = mc.getCurrentServer();
        if (server != null && server.ip != null && !server.ip.isBlank()) {
            lastKnownWorldKey = "mp:" + server.ip.toLowerCase(Locale.ROOT).trim();
            return lastKnownWorldKey;
        }
        IntegratedServer sp = mc.getSingleplayerServer();
        if (sp != null) {
            try {
                Path worldDir = sp.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
                if (worldDir.getFileName() != null) {
                    lastKnownWorldKey = "sp:" + worldDir.getFileName().toString().trim();
                    return lastKnownWorldKey;
                }
            } catch (Exception ignored) {
            }
            if (sp.getWorldData() != null && sp.getWorldData().getLevelName() != null) {
                lastKnownWorldKey = "sp:" + sp.getWorldData().getLevelName().trim();
                return lastKnownWorldKey;
            }
        }
        return null;
    }

    public static WorldSession getSavedSession(Minecraft mc) {
        String key = getWorldKey(mc);
        return key != null ? root.worlds.get(key) : null;
    }

    public static boolean hasSavedBlueprint(Minecraft mc) {
        WorldSession s = getSavedSession(mc);
        if (s == null || s.originX == null || s.originY == null || s.originZ == null) return false;
        if (s.isDemoHut) return true;
        if (s.blueprintPath == null || s.blueprintPath.isBlank()) return false;
        try {
            return Files.exists(Path.of(s.blueprintPath));
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isSavedBlueprintInCurrentDimension(Minecraft mc) {
        WorldSession s = getSavedSession(mc);
        if (s == null || mc == null || mc.level == null) return false;
        if (s.dimensionId == null || s.dimensionId.isBlank()) return true;
        return s.dimensionId.equals(mc.level.dimension().identifier().toString());
    }

    public static void saveCurrentWorld() {
        if (suppressSave) return;
        Minecraft mc = Minecraft.getInstance();
        String key = getWorldKey(mc);
        if (key == null) key = lastKnownWorldKey;
        if (key == null) return;

        WorldSession s = root.worlds.computeIfAbsent(key, k -> new WorldSession());
        if (BlueprintManager.hasAnyPlacement() && BlueprintManager.getOrigin() != null) {
            BlockPos o = BlueprintManager.getOrigin();
            s.isDemoHut = BlueprintManager.isDemoHutActive();
            Path p = BlueprintManager.getActiveBlueprintPath();
            s.blueprintPath = p != null ? p.toAbsolutePath().toString() : null;
            s.blueprintName = BlueprintManager.getActiveBlueprint() != null
                    ? BlueprintManager.getActiveBlueprint().name()
                    : "Blueprint";
            ResourceKey<Level> dim = BlueprintManager.getPlacementDimension();
            s.dimensionId = dim != null ? dim.identifier().toString() : null;
            s.originX = o.getX();
            s.originY = o.getY();
            s.originZ = o.getZ();
            s.rotation = BlueprintManager.getRotation().name();
            s.hiddenByUser = false;
        }

        s.taggedChestsByDim = encodeDimPosMap(SurvivalSupplyManager.exportTaggedChestsByDim());
        s.taggedWaterByDim = encodeDimPosMap(SurvivalSupplyManager.exportTaggedWaterByDim());
        s.chestMemoryByDim = encodeChestMemory(SurvivalSupplyManager.exportChestMemoryByDim());
        if (AutoDigController.hasQuarryBounds()) {
            BlockPos q1 = AutoDigController.getQuarryPos1();
            BlockPos q2 = AutoDigController.getQuarryPos2();
            ResourceKey<Level> qDim = AutoDigController.getQuarryDimension();
            if (q1 != null && q2 != null) {
                s.quarryMinX = Math.min(q1.getX(), q2.getX());
                s.quarryMinY = Math.min(q1.getY(), q2.getY());
                s.quarryMinZ = Math.min(q1.getZ(), q2.getZ());
                s.quarryMaxX = Math.max(q1.getX(), q2.getX());
                s.quarryMaxY = Math.max(q1.getY(), q2.getY());
                s.quarryMaxZ = Math.max(q1.getZ(), q2.getZ());
                s.quarryDimensionId = qDim != null ? qDim.identifier().toString() : null;
            }
        } else {
            s.quarryMinX = null;
            s.quarryMinY = null;
            s.quarryMinZ = null;
            s.quarryMaxX = null;
            s.quarryMaxY = null;
            s.quarryMaxZ = null;
            s.quarryDimensionId = null;
        }
        writeDisk();
    }

    public static void saveAndHideBlueprint(Minecraft mc) {
        saveCurrentWorld();
        WorldSession s = getSavedSession(mc);
        if (s != null) {
            s.hiddenByUser = true;
            writeDisk();
        }
        BlueprintManager.clearPlacement(false);
    }

    public static void discardSavedBlueprint(Minecraft mc) {
        WorldSession s = getSavedSession(mc);
        if (s == null) return;
        s.blueprintPath = null;
        s.isDemoHut = false;
        s.blueprintName = null;
        s.dimensionId = null;
        s.originX = null;
        s.originY = null;
        s.originZ = null;
        s.rotation = "NONE";
        s.hiddenByUser = false;
        writeDisk();
    }

    /**
     * Automatically restores saved chest/water tags and (when not explicitly hidden by the user
     * and in the matching dimension) the ghost blueprint preview on world join — NEVER auto-starts
     * walking or building.
     */
    public static void onWorldJoined(Minecraft mc) {
        if (mc == null || mc.level == null) return;
        String key = getWorldKey(mc);
        WorldSession s = key != null ? root.worlds.get(key) : null;
        if (SleekConfig.get().persistPersonaPerServer && key != null) {
            if (s == null) {
                s = new WorldSession();
                root.worlds.put(key, s);
            }
            if (s.personaSeed == null) {
                s.personaSeed = new java.security.SecureRandom().nextLong();
                writeDisk();
            }
            HumanRhythmEngine.applyPersonaSeed(s.personaSeed);
        }
        if (s == null) return;

        suppressSave = true;
        try {
            Map<ResourceKey<Level>, Set<BlockPos>> chests = decodeDimPosMap(s.taggedChestsByDim);
            Map<ResourceKey<Level>, Set<BlockPos>> water = decodeDimPosMap(s.taggedWaterByDim);
            SurvivalSupplyManager.importSavedTags(chests, water);
            SurvivalSupplyManager.importSavedChestMemory(decodeChestMemory(s.chestMemoryByDim));

            if (s.quarryMinX != null && s.quarryMinY != null && s.quarryMinZ != null
                    && s.quarryMaxX != null && s.quarryMaxY != null && s.quarryMaxZ != null) {
                ResourceKey<Level> qDim = mc.level.dimension();
                if (s.quarryDimensionId != null) {
                    Identifier qid = Identifier.tryParse(s.quarryDimensionId);
                    if (qid != null) {
                        qDim = ResourceKey.create(Registries.DIMENSION, qid);
                    }
                }
                AutoDigController.restoreSavedQuarryBounds(
                        new BlockPos(s.quarryMinX, s.quarryMinY, s.quarryMinZ),
                        new BlockPos(s.quarryMaxX, s.quarryMaxY, s.quarryMaxZ),
                        qDim);
            } else {
                AutoDigController.restoreSavedQuarryBounds(null, null, null);
            }

            if (!s.hiddenByUser && !BlueprintManager.hasAnyPlacement() && hasSavedBlueprint(mc)
                    && isSavedBlueprintInCurrentDimension(mc)) {
                if (resumeSavedBlueprintInternal(mc, s) && mc.player != null) {
                    mc.gui.hud.setOverlayMessage(
                            Component.literal("§b[Sleek] Restored saved session (" + s.blueprintName + ") — paused"),
                            false
                    );
                }
            }
        } finally {
            suppressSave = false;
        }
    }

    public static boolean resumeSavedBlueprint(Minecraft mc) {
        WorldSession s = getSavedSession(mc);
        if (s == null || !hasSavedBlueprint(mc) || !isSavedBlueprintInCurrentDimension(mc)) return false;
        suppressSave = true;
        boolean ok;
        try {
            ok = resumeSavedBlueprintInternal(mc, s);
        } finally {
            suppressSave = false;
        }
        if (ok) {
            s.hiddenByUser = false;
            writeDisk();
        }
        return ok;
    }

    private static boolean resumeSavedBlueprintInternal(Minecraft mc, WorldSession s) {
        BlockPos origin = new BlockPos(s.originX, s.originY, s.originZ);
        Rotation rot = Rotation.NONE;
        if (s.rotation != null) {
            try {
                rot = Rotation.valueOf(s.rotation);
            } catch (IllegalArgumentException ignored) {
            }
        }
        ResourceKey<Level> dim = mc != null && mc.level != null ? mc.level.dimension() : Level.OVERWORLD;
        if (s.dimensionId != null) {
            Identifier id = Identifier.tryParse(s.dimensionId);
            if (id != null) {
                dim = ResourceKey.create(Registries.DIMENSION, id);
            }
        }
        Path path = (!s.isDemoHut && s.blueprintPath != null) ? Path.of(s.blueprintPath) : null;
        return BlueprintManager.restoreSavedPlacement(path, s.isDemoHut, origin, rot, dim);
    }

    private static Map<String, List<int[]>> encodeDimPosMap(Map<ResourceKey<Level>, Set<BlockPos>> src) {
        Map<String, List<int[]>> out = new HashMap<>();
        if (src == null) return out;
        for (var e : src.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) continue;
            List<int[]> coords = new ArrayList<>(e.getValue().size());
            for (BlockPos p : e.getValue()) {
                coords.add(new int[]{p.getX(), p.getY(), p.getZ()});
            }
            out.put(e.getKey().identifier().toString(), coords);
        }
        return out;
    }

    private static Map<ResourceKey<Level>, Set<BlockPos>> decodeDimPosMap(Map<String, List<int[]>> src) {
        Map<ResourceKey<Level>, Set<BlockPos>> out = new HashMap<>();
        if (src == null) return out;
        for (var e : src.entrySet()) {
            Identifier id = Identifier.tryParse(e.getKey());
            if (id == null || e.getValue() == null) continue;
            ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, id);
            Set<BlockPos> set = new LinkedHashSet<>();
            for (int[] c : e.getValue()) {
                if (c != null && c.length >= 3) {
                    set.add(new BlockPos(c[0], c[1], c[2]));
                }
            }
            if (!set.isEmpty()) out.put(key, set);
        }
        return out;
    }

    private static Map<String, Map<String, Map<String, Integer>>> encodeChestMemory(
            Map<ResourceKey<Level>, Map<BlockPos, Map<Item, Integer>>> src) {
        Map<String, Map<String, Map<String, Integer>>> out = new HashMap<>();
        if (src == null) return out;
        for (var dimEntry : src.entrySet()) {
            if (dimEntry.getKey() == null || dimEntry.getValue() == null || dimEntry.getValue().isEmpty()) continue;
            Map<String, Map<String, Integer>> chestsOut = new HashMap<>();
            for (var chestEntry : dimEntry.getValue().entrySet()) {
                BlockPos pos = chestEntry.getKey();
                Map<Item, Integer> items = chestEntry.getValue();
                if (pos == null || items == null) continue;
                Map<String, Integer> itemsOut = new HashMap<>();
                for (var itemEntry : items.entrySet()) {
                    Item item = itemEntry.getKey();
                    Integer count = itemEntry.getValue();
                    if (item == null || item == Items.AIR || count == null || count <= 0) continue;
                    Identifier itemId = BuiltInRegistries.ITEM.getKey(item);
                    itemsOut.put(itemId.toString(), count);
                }
                chestsOut.put(pos.getX() + "," + pos.getY() + "," + pos.getZ(), itemsOut);
            }
            if (!chestsOut.isEmpty()) {
                out.put(dimEntry.getKey().identifier().toString(), chestsOut);
            }
        }
        return out;
    }

    private static Map<ResourceKey<Level>, Map<BlockPos, Map<Item, Integer>>> decodeChestMemory(
            Map<String, Map<String, Map<String, Integer>>> src) {
        Map<ResourceKey<Level>, Map<BlockPos, Map<Item, Integer>>> out = new HashMap<>();
        if (src == null) return out;
        for (var dimEntry : src.entrySet()) {
            Identifier dimId = Identifier.tryParse(dimEntry.getKey());
            if (dimId == null || dimEntry.getValue() == null) continue;
            ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, dimId);
            Map<BlockPos, Map<Item, Integer>> dimMap = new HashMap<>();
            for (var chestEntry : dimEntry.getValue().entrySet()) {
                String[] parts = chestEntry.getKey().split(",");
                if (parts.length != 3 || chestEntry.getValue() == null) continue;
                BlockPos pos;
                try {
                    pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                Map<Item, Integer> itemMap = new HashMap<>();
                for (var itemEntry : chestEntry.getValue().entrySet()) {
                    Identifier itemId = Identifier.tryParse(itemEntry.getKey());
                    Integer count = itemEntry.getValue();
                    if (itemId == null || count == null || count <= 0 || !BuiltInRegistries.ITEM.containsKey(itemId)) continue;
                    Item item = BuiltInRegistries.ITEM.getValue(itemId);
                    if (item != Items.AIR) {
                        itemMap.put(item, count);
                    }
                }
                dimMap.put(pos, itemMap);
            }
            if (!dimMap.isEmpty()) {
                out.put(dimKey, dimMap);
            }
        }
        return out;
    }
}