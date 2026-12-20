package com.sleek.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class SleekConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("SleekClient");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance()
            .getConfigDir()
            .resolve("sleek-client.json");

    private static SleekConfig instance = new SleekConfig();

    // --- Humanizer Settings ---
    public String preset = "Hyper-Realistic";
    public float aimSmoothness = 0.80f;      // 0.15 (snappy) -> 1.0 (very smooth curved)
    public float buildSpeed = 0.55f;         // 0.10 (chill)  -> 1.0 (fast survival)
    public float aimJitter = 0.35f;          // Natural randomness on target block face
    public float pauseChance = 0.25f;        // Occasional 1-3s thinking pauses
    public boolean clusterBuilding = true;   // Group nearby same-material blocks instead of layer-printing
    public boolean layerByLayer = false;     // Finish layer 1 completely before starting layer 2, etc.
    public boolean glanceAtPlayers = true;   // Briefly glance at nearby friends
    public boolean microMistakes = true;     // Rare intentional misplace -> break -> fix
    public boolean naturalFlowPlacement = true; // Allow mid-deceleration & soft-motion clicks instead of 100% dead-stop freezes
    public boolean strafeRowBuilding = true; // Smoothly strafe & hold-click along straight flat same-material rows
    public boolean guiCursorGlide = true;    // Glide cursor smoothly across chest & inventory slots with Fitts' Law curves
    public boolean persistPersonaPerServer = true; // Keep consistent handedness & biomechanics across reconnects to the same server

    // --- Survival & Chests ---
    public boolean useBambooScaffolding = true;
    public boolean cleanupScaffolding = true;
    public boolean keepScaffoldingUntilDone = true; // Leave towers standing until build completes (less repetitive)
    public boolean useTempSolidBlocks = true;       // Solid temp blocks (Cobblestone + Pickaxe) fallback/anchors
    public boolean cleanupTempSolidBlocks = true;   // Mine back temp solid blocks cleanly after use
    public boolean autoRestockChests = true;
    public boolean autoSortHotbar = true;
    public float restockThreshold = 0.20f;   // Restock when stack drops below 20%
    public boolean dig3x3Mode = false;       // false = Normal 1x1 pickaxe, true = Server 3x3 area pickaxe
    public boolean dig3x3AllowBoundarySpill = false; // Allow 3x3 blast to extend 1 block outside quarry/blueprint bounds
    public boolean autoDigBeforeBuild = false; // Automatically excavate underground blueprint area before building
    public boolean autoDumpDigInventory = true; // Walk to tagged chests to deposit mined blocks & restock spare tools/XP
    public boolean autoPlugDigLava = true;     // Safely plug exposed adjacent lava pockets with cobble/junk blocks
    public int quarryPresetWidth = 64;         // Default width for quick standalone quarry preset (blocks)
    public int quarryPresetDepth = 32;         // Default depth for quick standalone quarry preset (blocks)
    public boolean autoXpRepair = true;      // Auto-repair low-durability Mending tools with inventory XP bottles
    public float xpRepairThreshold = 0.22f;  // Trigger XP bottle repair below 22% tool durability

    // --- Main Account Safety & HUD ---
    public boolean pauseOnManualInput = true; // Touch WASD = instant pause
    public boolean autoEat = true;
    public boolean pauseOnDamage = true;
    public boolean pauseOnTeleport = true;         // Pause on server-forced teleports or sudden position nudges
    public boolean pauseOnServerPrompt = true;     // Pause on DMs, mentions, titles, captcha/AFK/staff checks
    public boolean pauseOnNearbyPlayer = false;    // Optional pause when another player enters radius
    public double nearbyPlayerPauseRadius = 18.0;  // Radius (blocks) for pauseOnNearbyPlayer
    public boolean ignoreMinorFallDamage = true;  // Ignore tiny <=2 heart fall scrapes (always pause for mobs/players)
    public boolean waterBucketClutch = true;       // Planned safe ledge/roof descents using a water bucket
    public boolean emergencyWaterClutch = false;   // Unplanned mid-air emergency MLG reflex (off = more human)
    public boolean enderPearlEscape = true;        // Last-resort Ender Pearl escape when trapped with no other way out
    public float minHealthHearts = 6.0f;           // Pause if health drops below 6 hearts
    public boolean showHud = true;
    public boolean showBlockRequirementsHud = false; // Step-by-step on-screen HUD tab for chest material requirements
    public boolean showNextBlockHud = true; // Compact next block target card underneath the top SLEEK bar
    public boolean chameleonHud = true;     // Tint HUD accents smoothly to the active block material
    public boolean diegetic3dFx = true;     // 3D placement impact echoes, thought-path & chest tags
    public boolean debugLogs = false;        // Keep latest.log vanilla-clean unless debugging
    public boolean hasSeenIntro = false;     // Plays animated welcome & setup guide on first world join

    // --- UI Theme Studio (Per-Preset Saved Customizations) ---
    public String activeUiPreset = UiThemeConfig.DEFAULT_PRESET_ID;
    public int uiThemeDefaultVersion = 0;
    public Map<String, UiThemeConfig.UiThemeProfile> uiPresets = new LinkedHashMap<>();

    // --- Vanilla Conformance / Protocol Parity ---
    public VanillaParityConfig vanillaParity = new VanillaParityConfig();

    public static final class VanillaParityConfig {
        // Commit 1: Protocol Trace Mode
        public boolean traceMode = false;               // Log inbound & outbound packets with timestamp & client tick
        public boolean traceMovementPackets = true;     // Include ServerboundMovePlayerPacket when traceMode is enabled
        public int traceRingBufferSize = 128;           // Recent packet ring buffer dumped when disconnected/kicked

        // Commit 2: Single-Click Arbiter (MultiPlace / Timer)
        public boolean singleClickArbiter = true;       // Cap KeyMapping.click to <= 1/tick across all controllers

        // Commit 3: Rotation Freeze (RotationPlace)
        public boolean freezeRotationOnClick = true;    // Pin yaw/pitch & stop frame glide across click -> sendPosition()
        public boolean allowSoftMotionClicks = true;    // Permit penultimate-tick decel clicks & smooth walk/strafe placing while still pinning click-tick rotation

        // Commit 4: Stationary Placement Gate (PositionPlace / FabricatedPlace)
        public boolean stationaryPlacementGate = true;  // Require pos delta <= maxStationaryDelta for >= minStationaryTicks
        public double maxStationaryDelta = 1.0e-4;      // Max Euclidean drift from LocalPlayer last-sent position (blocks)
        public int minStationaryTicks = 1;              // Consecutive stationary ticks required before placement click

        // Commit 5: Per-Face Reach Cap (FarPlace)
        public boolean enforcePerFaceReach = true;      // Measure closest point on clicked block face + live hit point
        public boolean strictReachCap = true;           // true = enforce maxPlaceReach/maxBreakReach strictly (default 3.0b); false = allow softReachCeiling (up to 4.1b)
        public double maxPlaceReach = 3.0;              // Strict place/interact reach cap (blocks)
        public double maxBreakReach = 3.0;              // Strict break reach cap (blocks)
        public double softReachCeiling = 3.8;           // Natural soft reach ceiling when strictReachCap is false (blocks, clamped 3.0..4.1)

        // Commit 6: ±180° Yaw Unwrap + Walk-Blend Continuity
        public boolean unwrapYawTurns = true;           // Continuous yaw unwrapping + per-tick speed cap + walk-blend tick

        // Commit 7: Brand & Plugin Channel Filter
        // Default false = honest "fabric" brand (avoids vanilla-vs-Fabric probe contradiction on modern SMPs).
        // When set to true, forces "vanilla" brand, drops non-whitelisted channels, AND suppresses all non-vanilla translation keys.
        public boolean spoofVanillaBrand = false;
        public boolean filterRegisterChannels = true;   // Drop sleek channels (or all non-whitelisted when spoofVanillaBrand=true)
        public List<String> registerChannelWhitelist = new ArrayList<>(); // Empty default = 0 plugin channels when spoofing vanilla

        // Commit 8: Sign, Anvil & Book Translation Suppression (MC-265322)
        public boolean suppressModTranslationsInProbes = true; // Suppress mod keys in Sign/Anvil/Book probe paths
        public boolean suppressAllNonVanillaTranslationsInProbes = true; // When spoofVanillaBrand=true, hide ALL mod/Fabric keys
        public List<String> suppressedTranslationPrefixes = new ArrayList<>(List.of("key.sleek.", "sleek.", "key.category.sleek."));

        // Commit 9: Scaffold Pacing
        public boolean throttleScaffoldCadence = true;  // Pace tower/bridge/temp clicks to human survival intervals
        public int minScaffoldClickDelayTicks = 6;      // Minimum ticks between scaffold placements (~3.3 blk/s peak)
        public int maxScaffoldClickDelayTicks = 10;     // Upper median ticks between scaffold placements

        public void clamp() {
            this.traceRingBufferSize = Math.clamp(this.traceRingBufferSize, 16, 1024);
            this.maxStationaryDelta = Math.clamp(Double.isFinite(this.maxStationaryDelta) ? this.maxStationaryDelta : 1.0e-4, 1.0e-6, 0.05);
            this.minStationaryTicks = Math.clamp(this.minStationaryTicks, 1, 5);
            this.maxPlaceReach = Math.clamp(Double.isFinite(this.maxPlaceReach) ? this.maxPlaceReach : 3.0, 2.5, 4.5);
            this.maxBreakReach = Math.clamp(Double.isFinite(this.maxBreakReach) ? this.maxBreakReach : 3.0, 2.5, 4.5);
            this.softReachCeiling = Math.clamp(Double.isFinite(this.softReachCeiling) ? this.softReachCeiling : 3.8, 3.0, 4.1);
            if (this.registerChannelWhitelist == null) this.registerChannelWhitelist = new ArrayList<>();
            if (this.suppressedTranslationPrefixes == null) {
                this.suppressedTranslationPrefixes = new ArrayList<>(List.of("key.sleek.", "sleek.", "key.category.sleek."));
            } else if (!this.suppressedTranslationPrefixes.contains("key.category.sleek.")) {
                this.suppressedTranslationPrefixes.add("key.category.sleek.");
            }
            this.minScaffoldClickDelayTicks = Math.clamp(this.minScaffoldClickDelayTicks, 2, 40);
            this.maxScaffoldClickDelayTicks = Math.clamp(this.maxScaffoldClickDelayTicks, this.minScaffoldClickDelayTicks, 60);
        }
    }

    public static SleekConfig get() {
        return instance;
    }

    public static void load() {
        if (Files.exists(CONFIG_PATH)) {
            try {
                String json = Files.readString(CONFIG_PATH);
                SleekConfig loaded = GSON.fromJson(json, SleekConfig.class);
                if (loaded != null) {
                    instance = loaded;
                }
            } catch (Exception e) {
                LOGGER.error("Failed to load Sleek Client config, using defaults.", e);
            }
        }
        instance.clampValues();
        save();
    }

    private void clampValues() {
        this.aimSmoothness = Math.clamp(Float.isFinite(this.aimSmoothness) ? this.aimSmoothness : 0.80f, 0.15f, 1.0f);
        this.buildSpeed = Math.clamp(Float.isFinite(this.buildSpeed) ? this.buildSpeed : 0.55f, 0.10f, 1.0f);
        this.aimJitter = Math.clamp(Float.isFinite(this.aimJitter) ? this.aimJitter : 0.35f, 0.0f, 1.0f);
        this.pauseChance = Math.clamp(Float.isFinite(this.pauseChance) ? this.pauseChance : 0.25f, 0.0f, 1.0f);
        this.restockThreshold = Math.clamp(Float.isFinite(this.restockThreshold) ? this.restockThreshold : 0.20f, 0.05f, 0.50f);
        this.xpRepairThreshold = Math.clamp(Float.isFinite(this.xpRepairThreshold) ? this.xpRepairThreshold : 0.22f, 0.08f, 0.65f);
        this.quarryPresetWidth = Math.clamp(this.quarryPresetWidth, 8, 256);
        this.quarryPresetDepth = Math.clamp(this.quarryPresetDepth, 4, 256);
        this.minHealthHearts = Math.clamp(Float.isFinite(this.minHealthHearts) ? this.minHealthHearts : 6.0f, 2.0f, 9.5f);
        this.nearbyPlayerPauseRadius = Math.clamp(Double.isFinite(this.nearbyPlayerPauseRadius) ? this.nearbyPlayerPauseRadius : 18.0, 4.0, 64.0);
        if (this.preset == null || this.preset.isBlank()) this.preset = "Hyper-Realistic";
        if (this.activeUiPreset == null || this.activeUiPreset.isBlank()) {
            this.activeUiPreset = UiThemeConfig.DEFAULT_PRESET_ID;
        }
        if (this.uiThemeDefaultVersion < 2) {
            if ("sleek_default".equals(this.activeUiPreset)) {
                this.activeUiPreset = UiThemeConfig.DEFAULT_PRESET_ID;
            }
            this.uiThemeDefaultVersion = 2;
        }
        this.activeUiPreset = UiThemeConfig.getPresetDefinition(this.activeUiPreset).id();
        if (this.uiPresets == null) {
            this.uiPresets = new LinkedHashMap<>();
        }
        for (UiThemeConfig.PresetDefinition def : UiThemeConfig.PRESETS) {
            UiThemeConfig.UiThemeProfile prof = this.uiPresets.get(def.id());
            if (prof == null) {
                prof = def.factory().copy();
                this.uiPresets.put(def.id(), prof);
            } else {
                prof.clamp();
            }
        }
        if (this.vanillaParity == null) this.vanillaParity = new VanillaParityConfig();
        this.vanillaParity.clamp();
    }

    public static UiThemeConfig.UiThemeProfile getActiveTheme() {
        SleekConfig cfg = get();
        return cfg.getThemeForPreset(cfg.activeUiPreset);
    }

    public UiThemeConfig.UiThemeProfile getThemeForPreset(String presetId) {
        String validId = UiThemeConfig.getPresetDefinition(presetId).id();
        if (this.uiPresets == null) {
            this.uiPresets = new LinkedHashMap<>();
        }
        UiThemeConfig.UiThemeProfile prof = this.uiPresets.get(validId);
        if (prof == null) {
            prof = UiThemeConfig.createFactoryProfile(validId);
            this.uiPresets.put(validId, prof);
        }
        return prof;
    }

    public void selectUiPreset(String presetId) {
        this.activeUiPreset = UiThemeConfig.getPresetDefinition(presetId).id();
        getThemeForPreset(this.activeUiPreset);
        save();
    }

    public void resetActiveThemeToDefault() {
        String validId = UiThemeConfig.getPresetDefinition(this.activeUiPreset).id();
        if (this.uiPresets == null) {
            this.uiPresets = new LinkedHashMap<>();
        }
        this.uiPresets.put(validId, UiThemeConfig.createFactoryProfile(validId));
        save();
    }

    public void resetAllThemesToDefault() {
        this.uiPresets = new LinkedHashMap<>();
        for (UiThemeConfig.PresetDefinition def : UiThemeConfig.PRESETS) {
            this.uiPresets.put(def.id(), def.factory().copy());
        }
        this.activeUiPreset = UiThemeConfig.DEFAULT_PRESET_ID;
        save();
    }

    public boolean isPresetModified(String presetId) {
        UiThemeConfig.PresetDefinition def = UiThemeConfig.getPresetDefinition(presetId);
        UiThemeConfig.UiThemeProfile cur = getThemeForPreset(def.id());
        return !cur.matches(def.factory());
    }

    public static void save() {
        String payload = GSON.toJson(instance);
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Path tmp = CONFIG_PATH.resolveSibling("sleek-client.json.tmp");
            Files.writeString(tmp, payload);
            Files.move(tmp, CONFIG_PATH, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            try {
                Files.writeString(CONFIG_PATH, payload);
            } catch (IOException inner) {
                LOGGER.error("Failed to save Sleek Client config.", inner);
            }
        }
    }

    public void applyPreset(String presetName) {
        this.preset = presetName;
        switch (presetName) {
            case "Hyper-Realistic" -> {
                this.aimSmoothness = 0.85f;
                this.buildSpeed = 0.48f;
                this.aimJitter = 0.42f;
                this.pauseChance = 0.32f;
                this.clusterBuilding = true;
                this.glanceAtPlayers = true;
                this.microMistakes = true;
                this.naturalFlowPlacement = true;
                this.strafeRowBuilding = true;
                this.guiCursorGlide = true;
            }
            case "Chill Survival" -> {
                this.aimSmoothness = 0.72f;
                this.buildSpeed = 0.65f;
                this.aimJitter = 0.28f;
                this.pauseChance = 0.18f;
                this.clusterBuilding = true;
                this.glanceAtPlayers = true;
                this.microMistakes = true;
                this.naturalFlowPlacement = true;
                this.strafeRowBuilding = true;
                this.guiCursorGlide = true;
            }
            case "Fast Builder" -> {
                this.aimSmoothness = 0.45f;
                this.buildSpeed = 0.92f;
                this.aimJitter = 0.15f;
                this.pauseChance = 0.05f;
                this.clusterBuilding = true;
                this.glanceAtPlayers = false;
                this.microMistakes = false;
                this.naturalFlowPlacement = true;
                this.strafeRowBuilding = true;
                this.guiCursorGlide = false;
            }
        }
        save();
    }
}