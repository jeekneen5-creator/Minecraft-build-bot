package com.sleek.conformance.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SafetyGuardMathTest {

    @Test
    void stripFormattingRemovesColorCodesAndNormalizesUnicode() {
        assertEquals("verify your account", SafetyGuardMath.stripFormatting("§c§lverify§r your account"));
        // NFKC folds fullwidth characters commonly used in obfuscated captcha prompts
        assertEquals("captcha", SafetyGuardMath.stripFormatting("ｃａｐｔｃｈａ"));
        assertEquals("", SafetyGuardMath.stripFormatting(null));
    }

    @Test
    void abbreviateStripsFormattingAndReplacesNewlines() {
        assertEquals("hello world", SafetyGuardMath.abbreviate("§ahello\nworld", 20));
        assertEquals("123456789…", SafetyGuardMath.abbreviate("123456789012345", 10));
    }

    @Test
    void promptAndStaffMarkersMatchNormalizedText() {
        assertTrue(SafetyGuardMath.containsPromptKeyword("§ePlease solve the ｃａｐｔｃｈａ in chat"));
        assertTrue(SafetyGuardMath.containsPromptKeyword("You have been frozen by staff"));
        assertFalse(SafetyGuardMath.containsPromptKeyword("Welcome to the survival server!"));

        assertTrue(SafetyGuardMath.containsDirectOrStaffMarker("[Mod] Alex: hey there"));
        assertTrue(SafetyGuardMath.containsDirectOrStaffMarker("Alex whispers to you: check"));
        assertFalse(SafetyGuardMath.containsDirectOrStaffMarker("<Alex> nice build"));
    }

    @Test
    void mentionsNameUsesWordBoundariesAndIgnoresOwnChatAndBroadcasts() {
        assertTrue(SafetyGuardMath.mentionsName("Hey Steve, are you building?", "Steve"));
        assertFalse(SafetyGuardMath.mentionsName("Steve2 joined later", "Steve"));
        assertFalse(SafetyGuardMath.mentionsName("<Steve> Steve checking in", "Steve"));
        assertFalse(SafetyGuardMath.mentionsName("Steve: hello", "Steve"));
        assertFalse(SafetyGuardMath.mentionsName("Steve has made the advancement [Stone Age]", "Steve"));
        assertFalse(SafetyGuardMath.mentionsName("Steve was slain by Zombie", "Steve"));
        assertFalse(SafetyGuardMath.mentionsName("hi Al", "Al"));
    }

    @Test
    void teleportThresholdsFlagRealMovesAndRotationSnapsOnly() {
        assertFalse(SafetyGuardMath.shouldFlagTeleport(0.3, 5.0f, 3.0f));
        assertTrue(SafetyGuardMath.shouldFlagTeleport(0.75, 0.0f, 0.0f));
        assertTrue(SafetyGuardMath.shouldFlagTeleport(0.1, 22.0f, 0.0f));
        assertTrue(SafetyGuardMath.shouldFlagTeleport(0.1, 0.0f, 22.0f));
        assertTrue(SafetyGuardMath.shouldFlagTeleport(Double.NaN, 0.0f, 0.0f));
    }

    @Test
    void pearlTeleportPlausibilityRejectsRotationSnapsAndLongStaffTeleports() {
        assertTrue(SafetyGuardMath.isPlausiblePearlTeleport(18.0, 2.5f, 1.0f));
        assertTrue(SafetyGuardMath.isPlausiblePearlTeleport(96.0, 0.0f, 0.0f));
        assertFalse(SafetyGuardMath.isPlausiblePearlTeleport(18.0, 25.0f, 0.0f));
        assertFalse(SafetyGuardMath.isPlausiblePearlTeleport(18.0, 0.0f, 22.0f));
        assertFalse(SafetyGuardMath.isPlausiblePearlTeleport(120.0, 0.0f, 0.0f));
        assertFalse(SafetyGuardMath.isPlausiblePearlTeleport(0.2, 0.0f, 0.0f));
        assertFalse(SafetyGuardMath.isPlausiblePearlTeleport(Double.POSITIVE_INFINITY, 0.0f, 0.0f));
    }
}
