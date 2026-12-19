package com.sleek.conformance;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.core.ProbeFilterMath;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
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
        boolean checkNonVanilla = vp.spoofVanillaBrand && vp.suppressAllNonVanillaTranslationsInProbes;
        Set<String> modIds = checkNonVanilla ? getLoadedNonVanillaModIds() : null;
        Set<String> vanillaKeys = checkNonVanilla ? getVanillaTranslationKeys() : null;
        return ProbeFilterMath.shouldSuppressTranslationKey(
                key,
                true,
                vp.spoofVanillaBrand,
                vp.suppressAllNonVanillaTranslationsInProbes,
                vp.suppressedTranslationPrefixes,
                modIds,
                vanillaKeys);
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