package com.sleek.conformance.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure, Minecraft-independent filtering rules for {@code BrandChannelFilter}
 * and {@code TranslationProbeGuard}.
 */
public final class ProbeFilterMath {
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

    private ProbeFilterMath() {}

    public static boolean isRegistrationChannel(String namespace, String path) {
        return "minecraft".equals(namespace) && ("register".equals(path) || "unregister".equals(path));
    }

    public static boolean shouldDropCustomPayload(boolean spoofVanilla, String namespace, String fullId, List<String> whitelist) {
        if (!spoofVanilla) {
            return "sleek".equals(namespace);
        }
        if ("minecraft".equals(namespace)) {
            return false;
        }
        return whitelist == null || !whitelist.contains(fullId);
    }

    public static boolean shouldKeepRegisteredChannel(
            String channelId, String namespace, boolean spoofVanilla, String blockedNamespace, List<String> whitelist) {
        if (!spoofVanilla) {
            return blockedNamespace == null || !blockedNamespace.equals(namespace);
        }
        return whitelist != null && whitelist.contains(channelId);
    }

    public static List<String> filterChannelIds(
            List<String> channels, boolean spoofVanilla, String blockedNamespace, List<String> whitelist) {
        if (channels == null || channels.isEmpty()) {
            return List.of();
        }
        List<String> kept = new ArrayList<>();
        for (String id : channels) {
            if (id == null || id.isEmpty()) continue;
            int colon = id.indexOf(':');
            String ns = colon >= 0 ? id.substring(0, colon) : "minecraft";
            if (shouldKeepRegisteredChannel(id, ns, spoofVanilla, blockedNamespace, whitelist)) {
                kept.add(id);
            }
        }
        return kept;
    }

    public static boolean isAlwaysSuppressedPrefix(String key, List<String> customPrefixes) {
        if (key.startsWith("key.sleek.") || key.startsWith("sleek.") || key.startsWith("key.category.sleek.")) {
            return true;
        }
        if (customPrefixes != null) {
            for (int i = 0, n = customPrefixes.size(); i < n; i++) {
                String p = customPrefixes.get(i);
                if (p != null && !p.isEmpty() && key.startsWith(p)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isNonVanillaModKey(String key, Set<String> modIds, Set<String> vanillaKeys) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String prefix : KNOWN_MOD_PREFIXES) {
            if (lower.startsWith(prefix)) return true;
        }

        if (modIds != null) {
            for (String modId : modIds) {
                if (modId == null || modId.isEmpty()) continue;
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
        }

        if (vanillaKeys != null && vanillaKeys.contains(key)) {
            return false;
        }

        for (String vpfx : VANILLA_KEY_PREFIXES) {
            if (key.startsWith(vpfx)) {
                if (vpfx.equals("block.") || vpfx.equals("item.") || vpfx.equals("entity.")
                        || vpfx.equals("biome.") || vpfx.equals("effect.") || vpfx.equals("enchantment.")) {
                    return !key.startsWith(vpfx + "minecraft.");
                }
                return false;
            }
        }
        return vanillaKeys == null;
    }

    public static boolean shouldSuppressTranslationKey(
            String key,
            boolean suppressModTranslations,
            boolean spoofVanillaBrand,
            boolean suppressAllNonVanilla,
            List<String> customPrefixes,
            Set<String> modIds,
            Set<String> vanillaKeys) {
        if (key == null || key.isEmpty() || !suppressModTranslations) return false;
        if (isAlwaysSuppressedPrefix(key, customPrefixes)) {
            return true;
        }
        if (spoofVanillaBrand && suppressAllNonVanilla) {
            return isNonVanillaModKey(key, modIds, vanillaKeys);
        }
        return false;
    }
}
