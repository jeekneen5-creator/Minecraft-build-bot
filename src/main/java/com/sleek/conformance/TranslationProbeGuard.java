package com.sleek.conformance;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Protects against MC-265322-style server translation & keybind probes across Sign, Anvil, Book,
 * Lectern, CommandBlock, and Jigsaw text-echo screens.
 *
 * - Always suppresses Sleek's own translation/keybind keys ("key.sleek.", "sleek.", "key.category.sleek.").
 * - When {@code spoofVanillaBrand} is enabled alongside {@code suppressAllNonVanillaTranslationsInProbes},
 *   also suppresses ALL loaded Fabric/mod translation & keybind keys so a client claiming "vanilla"
 *   cannot contradict its brand by resolving Fabric Loader, Fabric API, Sodium, Iris, or ModMenu keys.
 */
public final class TranslationProbeGuard {
    private static final ThreadLocal<Integer> SCOPE_DEPTH = ThreadLocal.withInitial(() -> 0);

    private static volatile Set<String> cachedModIds = null;
    private static volatile Set<String> cachedVanillaKeys = null;
    private static volatile boolean vanillaKeysLoadAttempted = false;

    private static final String[] KNOWN_MOD_PREFIXES = {
            "fabric.", "fabric-", "modmenu.", "sodium.", "iris.", "lithium.", "ferritecore.",
            "entityculling.", "immediatelyfast.", "cloth-config", "text.autoconfig.",
            "text.cloth-config.", "key.fabric", "key.modmenu", "key.iris", "key.sodium",
            "key.category.fabric", "key.category.modmenu", "key.category.iris", "key.category.sodium",
            "category.fabric", "category.modmenu", "category.iris", "category.sodium",
            "options.iris.", "options.sodium.", "gui.modmenu."
    };

    private static final String[] VANILLA_KEY_PREFIXES = {
            "advancements.", "attribute.", "biome.minecraft.", "block.minecraft.", "book.",
            "build.", "chat.", "color.", "commands.", "compliance.", "connect.", "container.",
            "controls.", "createWorld.", "death.", "debug.", "demo.", "dialog.", "difficulty.",
            "disconnect.", "effect.minecraft.", "enchantment.minecraft.", "entity.minecraft.",
            "filled_map.", "flat_world_preset.", "gameMode.", "gamerule.", "generator.", "gui.",
            "instrument.", "inventory.", "item.minecraft.", "itemGroup.", "jigsaw_block.",
            "jukebox_song.", "lanServer.", "language.", "mco.", "menu.", "merchant.", "mount.",
            "multiplayer.", "narrator.", "options.", "pack.", "painting.", "parsing.", "potion.",
            "realms.", "recipe.", "record.", "resourcePack.", "screenshot.", "selectServer.",
            "selectWorld.", "sign.", "sleep.", "soundCategory.", "spectatorMenu.", "stat.",
            "structure_block.", "subtitles.", "telemetry.", "test_block.", "tile.", "title.",
            "translation.", "trim_material.", "trim_pattern.", "upgrade.", "worldgen.",
            "addServer.", "argument.", "biome.", "block.", "effect.", "enchantment.", "entity.",
            "item.", "key.attack", "key.back", "key.chat", "key.command", "key.drop", "key.forward",
            "key.fullscreen", "key.hotbar.", "key.inventory", "key.jump", "key.left",
            "key.loadToolbarActivator", "key.mouse.", "key.pickItem", "key.playerlist",
            "key.quickActions", "key.right", "key.saveToolbarActivator", "key.screenshot",
            "key.smoothCamera", "key.sneak", "key.socialInteractions", "key.spectatorHotbar",
            "key.spectatorOutlines", "key.sprint", "key.swapOffhand", "key.togglePerspective",
            "key.use", "key.advancements", "key.categories.gameplay", "key.categories.inventory",
            "key.categories.creative", "key.categories.movement", "key.categories.misc",
            "key.categories.multiplayer", "key.categories.ui", "key.keyboard.", "key.category.minecraft."
    };

    private TranslationProbeGuard() {}

    public static void enterScope() {
        SCOPE_DEPTH.set(SCOPE_DEPTH.get() + 1);
    }

    public static void exitScope() {
        int next = SCOPE_DEPTH.get() - 1;
        SCOPE_DEPTH.set(Math.max(0, next));
    }

    public static void resetOnTick() {
        SCOPE_DEPTH.set(0);
    }

    public static boolean isScopeActive() {
        if (SCOPE_DEPTH.get() > 0) return true;
        return isTextEchoScreenOpen();
    }

    private static boolean isTextEchoScreenOpen() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.gui == null) return false;
            Screen screen = mc.gui.screen();
            if (screen == null) return false;
            String name = screen.getClass().getSimpleName();
            return name.contains("Sign")
                    || name.contains("Anvil")
                    || name.contains("Book")
                    || name.contains("Lectern")
                    || name.contains("CommandBlock")
                    || name.contains("Jigsaw")
                    || name.contains("StructureBlock");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean shouldSuppress(String key) {
        if (key == null || key.isEmpty() || !isScopeActive()) return false;
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        if (!vp.suppressModTranslationsInProbes) return false;

        // Always suppress Sleek's own prefixes and user-configured prefixes
        if (key.startsWith("key.sleek.") || key.startsWith("sleek.") || key.startsWith("key.category.sleek.")) {
            return true;
        }
        List<String> prefixes = vp.suppressedTranslationPrefixes;
        if (prefixes != null) {
            for (int i = 0, n = prefixes.size(); i < n; i++) {
                String p = prefixes.get(i);
                if (p != null && !p.isEmpty() && key.startsWith(p)) {
                    return true;
                }
            }
        }

        // When claiming "vanilla" brand, suppress ALL non-vanilla Fabric/mod keys so probes cannot prove brand spoofing
        if (vp.spoofVanillaBrand && vp.suppressAllNonVanillaTranslationsInProbes) {
            return isNonVanillaModKey(key);
        }
        return false;
    }

    private static boolean isNonVanillaModKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String prefix : KNOWN_MOD_PREFIXES) {
            if (lower.startsWith(prefix)) return true;
        }

        // Check dynamically against every loaded non-vanilla Fabric mod ID
        Set<String> modIds = getLoadedNonVanillaModIds();
        for (String modId : modIds) {
            if (lower.startsWith(modId + ".")
                    || lower.startsWith("key." + modId + ".")
                    || lower.startsWith("key.category." + modId + ".")
                    || lower.startsWith("category." + modId + ".")
                    || lower.startsWith("block." + modId + ".")
                    || lower.startsWith("item." + modId + ".")
                    || lower.startsWith("entity." + modId + ".")
                    || lower.startsWith("biome." + modId + ".")
                    || lower.startsWith("effect." + modId + ".")
                    || lower.startsWith("enchantment." + modId + ".")
                    || lower.startsWith("screen." + modId + ".")
                    || lower.startsWith("gui." + modId + ".")
                    || lower.startsWith("options." + modId + ".")
                    || lower.startsWith("text." + modId + ".")
                    || lower.startsWith("config." + modId + ".")
                    || lower.contains("." + modId + ".")) {
                return true;
            }
        }

        // Allow genuine vanilla keys present in the installed client's en_us.json (covers new MC 26.3+ keys)
        Set<String> vanillaKeys = getVanillaTranslationKeys();
        if (vanillaKeys != null && vanillaKeys.contains(key)) {
            return false;
        }

        // Fall back to prefix matching (or suppress unknown keys when vanilla en_us.json could not be loaded)
        for (String vpfx : VANILLA_KEY_PREFIXES) {
            if (key.startsWith(vpfx)) {
                // Double-check namespace for dotted vanilla prefixes like block.<modid>. or item.<modid>.
                if (vpfx.equals("block.") || vpfx.equals("item.") || vpfx.equals("entity.")
                        || vpfx.equals("biome.") || vpfx.equals("effect.") || vpfx.equals("enchantment.")) {
                    return !key.startsWith(vpfx + "minecraft.");
                }
                return false;
            }
        }
        return vanillaKeys == null;
    }

    private static Set<String> getVanillaTranslationKeys() {
        Set<String> keys = cachedVanillaKeys;
        if (keys != null) return keys;
        if (vanillaKeysLoadAttempted) return null;
        synchronized (TranslationProbeGuard.class) {
            if (cachedVanillaKeys != null) return cachedVanillaKeys;
            if (vanillaKeysLoadAttempted) return null;
            vanillaKeysLoadAttempted = true;
            try (InputStream in = Minecraft.class.getResourceAsStream("/assets/minecraft/lang/en_us.json")) {
                if (in == null) {
                    SleekClient.debugLog("[TranslationProbeGuard] Could not locate vanilla en_us.json; using prefix fallback.");
                    return null;
                }
                try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    JsonElement parsed = JsonParser.parseReader(reader);
                    if (parsed != null && parsed.isJsonObject()) {
                        JsonObject obj = parsed.getAsJsonObject();
                        Set<String> collected = new HashSet<>(obj.size());
                        for (String k : obj.keySet()) {
                            collected.add(k);
                        }
                        Set<String> unmodifiable = Collections.unmodifiableSet(collected);
                        cachedVanillaKeys = unmodifiable;
                        return unmodifiable;
                    }
                }
            } catch (Throwable t) {
                SleekClient.debugLog("[TranslationProbeGuard] Failed reading vanilla en_us.json ({}); using prefix fallback.", t.getMessage());
            }
            return null;
        }
    }

    private static Set<String> getLoadedNonVanillaModIds() {
        Set<String> ids = cachedModIds;
        if (ids != null) return ids;
        Set<String> collected = new HashSet<>();
        try {
            for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
                String id = mod.getMetadata().getId();
                if (id != null && !id.isEmpty()
                        && !"minecraft".equals(id)
                        && !"java".equals(id)) {
                    collected.add(id.toLowerCase(Locale.ROOT));
                }
            }
        } catch (Throwable ignored) {}
        Set<String> unmodifiable = Collections.unmodifiableSet(collected);
        cachedModIds = unmodifiable;
        return unmodifiable;
    }
}