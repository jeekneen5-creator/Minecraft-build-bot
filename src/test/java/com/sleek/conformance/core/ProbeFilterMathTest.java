package com.sleek.conformance.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ProbeFilterMathTest {

    @Test
    void registrationChannelDetectionMatchesRegisterAndUnregisterOnly() {
        assertTrue(ProbeFilterMath.isRegistrationChannel("minecraft", "register"));
        assertTrue(ProbeFilterMath.isRegistrationChannel("minecraft", "unregister"));
        assertFalse(ProbeFilterMath.isRegistrationChannel("minecraft", "brand"));
        assertFalse(ProbeFilterMath.isRegistrationChannel("fabric", "register"));
    }

    @Test
    void honestFabricModeDropsOnlySleekNamespace() {
        assertTrue(ProbeFilterMath.shouldDropCustomPayload(false, "sleek", "sleek:sync", null));
        assertFalse(ProbeFilterMath.shouldDropCustomPayload(false, "fabric", "fabric:registry", null));
        assertFalse(ProbeFilterMath.shouldDropCustomPayload(false, "minecraft", "minecraft:brand", null));

        List<String> kept = ProbeFilterMath.filterChannelIds(
                List.of("sleek:internal", "fabric:attachment", "sodium:config"),
                false,
                "sleek",
                null);
        assertEquals(List.of("fabric:attachment", "sodium:config"), kept);
    }

    @Test
    void spoofVanillaModeDropsNonVanillaUnlessWhitelisted() {
        assertFalse(ProbeFilterMath.shouldDropCustomPayload(true, "minecraft", "minecraft:brand", List.of()));
        assertTrue(ProbeFilterMath.shouldDropCustomPayload(true, "fabric", "fabric:registry", List.of()));
        assertFalse(ProbeFilterMath.shouldDropCustomPayload(true, "bungee", "bungee:main", List.of("bungee:main")));

        List<String> kept = ProbeFilterMath.filterChannelIds(
                List.of("fabric:registry", "sleek:internal", "custom:ok"),
                true,
                null,
                List.of("custom:ok"));
        assertEquals(List.of("custom:ok"), kept);
        assertTrue(ProbeFilterMath.filterChannelIds(List.of("fabric:registry"), true, null, List.of()).isEmpty());
    }

    @Test
    void translationProbeAlwaysSuppressesSleekAndCustomPrefixes() {
        assertTrue(ProbeFilterMath.shouldSuppressTranslationKey(
                "key.sleek.toggle", true, false, false, List.of(), Set.of(), null));
        assertTrue(ProbeFilterMath.shouldSuppressTranslationKey(
                "sleek.gui.title", true, false, false, List.of(), Set.of(), null));
        assertTrue(ProbeFilterMath.shouldSuppressTranslationKey(
                "custom.secret.key", true, false, false, List.of("custom.secret."), Set.of(), null));
        assertFalse(ProbeFilterMath.shouldSuppressTranslationKey(
                "key.fabric.test", true, false, false, List.of(), Set.of("fabric"), null));
        assertFalse(ProbeFilterMath.shouldSuppressTranslationKey(
                "key.sleek.toggle", false, true, true, List.of(), Set.of("sleek"), null));
    }

    @Test
    void spoofVanillaSuppressesNonVanillaKeysAndRespectsVanillaAllowlist() {
        Set<String> modIds = Set.of("sodium", "mymod");
        Set<String> vanillaKeys = Set.of("block.minecraft.stone", "new.mc263.key");

        assertTrue(ProbeFilterMath.shouldSuppressTranslationKey(
                "options.sodium.fps", true, true, true, List.of(), modIds, vanillaKeys));
        assertTrue(ProbeFilterMath.shouldSuppressTranslationKey(
                "item.mymod.wand", true, true, true, List.of(), modIds, vanillaKeys));
        assertTrue(ProbeFilterMath.shouldSuppressTranslationKey(
                "block.othermod.brick", true, true, true, List.of(), modIds, vanillaKeys));
        assertFalse(ProbeFilterMath.shouldSuppressTranslationKey(
                "block.minecraft.stone", true, true, true, List.of(), modIds, vanillaKeys));
        assertFalse(ProbeFilterMath.shouldSuppressTranslationKey(
                "new.mc263.key", true, true, true, List.of(), modIds, vanillaKeys));
        // When en_us.json could not be loaded (null), unknown keys fail closed
        assertTrue(ProbeFilterMath.shouldSuppressTranslationKey(
                "totally.unknown.key", true, true, true, List.of(), modIds, null));
    }
}
