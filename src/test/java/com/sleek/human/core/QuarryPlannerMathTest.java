package com.sleek.human.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class QuarryPlannerMathTest {

    @Test
    void quarryBoundsNormalizesCoordinatesAndAroundPlayerClampsSafeFloor() {
        QuarryPlannerMath.QuarryBounds norm = QuarryPlannerMath.QuarryBounds.of(30, 80, 40, -10, 50, 12);
        assertEquals(-10, norm.minX());
        assertEquals(50, norm.minY());
        assertEquals(12, norm.minZ());
        assertEquals(30, norm.maxX());
        assertEquals(80, norm.maxY());
        assertEquals(40, norm.maxZ());
        assertEquals(41 * 31 * 29L, norm.volume());

        QuarryPlannerMath.QuarryBounds deep = QuarryPlannerMath.QuarryBounds.aroundPlayer(
                100, -40, 200, 64, 50, -64, 319);
        assertEquals(64, deep.widthX());
        assertEquals(-59, deep.minY(), "Quarry floor must stay at or above worldMinY + 5 bedrock buffer");
        assertEquals(-39, deep.maxY());
        assertTrue(deep.contains(100, -45, 200));
        assertFalse(deep.contains(100, -60, 200));
    }

    @Test
    void decideBreakModeEnforcesBoundarySpillAndProvides1x1EdgeTrimFallback() {
        // Strict 3x3 enabled, spill disabled -> use strict 3x3 when clean, fall back to 1x1 when blocked
        assertEquals(QuarryPlannerMath.BreakMode.BREAK_3X3_IN_BOUNDS,
                QuarryPlannerMath.decideBreakMode(true, true, false, true, true));
        assertEquals(QuarryPlannerMath.BreakMode.BREAK_1X1_FALLBACK,
                QuarryPlannerMath.decideBreakMode(true, false, false, true, true),
                "When boundary spill is disabled and 3x3 spills out of bounds, must fall back to 1x1 instead of spilling");

        // Boundary spill explicitly enabled -> allow 3x3 spill; if still blocked (bedrock/chest/lava), trim with 1x1
        assertEquals(QuarryPlannerMath.BreakMode.BREAK_3X3_SPILL,
                QuarryPlannerMath.decideBreakMode(true, false, true, true, true));
        assertEquals(QuarryPlannerMath.BreakMode.BREAK_1X1_FALLBACK,
                QuarryPlannerMath.decideBreakMode(true, false, true, false, true));

        // 1x1 mode never returns 3x3
        assertEquals(QuarryPlannerMath.BreakMode.BREAK_1X1_FALLBACK,
                QuarryPlannerMath.decideBreakMode(false, true, true, true, true));
        assertEquals(QuarryPlannerMath.BreakMode.NONE,
                QuarryPlannerMath.decideBreakMode(true, false, false, false, false));
    }

    @Test
    void completionGuardBlocksWhileUnloadedOrDirtySectionsExist() {
        assertFalse(QuarryPlannerMath.isCompletionAllowed(0, 1, 0),
                "Must never declare completion while any section is unloaded");
        assertFalse(QuarryPlannerMath.isCompletionAllowed(0, 0, 2),
                "Must never declare completion while dirty sections remain unscanned");
        assertFalse(QuarryPlannerMath.isCompletionAllowed(5, 0, 0));
        assertTrue(QuarryPlannerMath.isCompletionAllowed(0, 0, 0));
    }

    @Test
    void circularTopLayerMacroSchedulerFinishesTopLayersAroundPerimeterBeforeDeepening() {
        QuarryPlannerMath.QuarryBounds b = QuarryPlannerMath.QuarryBounds.of(0, 0, 0, 47, 63, 47);
        // Row dz=0 scans sx=0,1,2 left-to-right; row dz=1 scans sx=2,1,0 right-to-left
        assertEquals(0, QuarryPlannerMath.columnSerpentineIndex(b, 0, 0));
        assertEquals(1, QuarryPlannerMath.columnSerpentineIndex(b, 1, 0));
        assertEquals(2, QuarryPlannerMath.columnSerpentineIndex(b, 2, 0));
        assertEquals(3, QuarryPlannerMath.columnSerpentineIndex(b, 2, 1));
        assertEquals(4, QuarryPlannerMath.columnSerpentineIndex(b, 1, 1));
        assertEquals(5, QuarryPlannerMath.columnSerpentineIndex(b, 0, 1));

        List<QuarryPlannerMath.SectionSummary> pending = List.of(
                new QuarryPlannerMath.SectionSummary(0, 1, 0, 400, 31, false),
                new QuarryPlannerMath.SectionSummary(0, 3, 0, 300, 62, false),
                new QuarryPlannerMath.SectionSummary(1, 3, 0, 500, 63, false),
                new QuarryPlannerMath.SectionSummary(2, 3, 1, 200, 63, true)
        );
        // Highest loaded layer (Y=63 in (1,3,0)) must finish BEFORE deeper Y=62 or Y=31 shafts
        QuarryPlannerMath.SectionSummary chosen = QuarryPlannerMath.selectCircularLayerMacroSection(
                b, 8, 63, 8, 8.5, 8.5, true, 1, false, pending);
        assertNotNull(chosen);
        assertEquals(1, chosen.sx());
        assertEquals(3, chosen.sy());
        assertEquals(0, chosen.sz());

        // Even when column (0,0) already has deeper blocks at sy=1 right beneath player,
        // neighbor (2,3,2) on upper bench sy=3 must clear BEFORE drilling straight down into (0,1,0)
        List<QuarryPlannerMath.SectionSummary> afterTopNearPlayer = List.of(
                new QuarryPlannerMath.SectionSummary(0, 1, 0, 400, 31, false),
                new QuarryPlannerMath.SectionSummary(2, 3, 2, 180, 63, false),
                new QuarryPlannerMath.SectionSummary(1, 3, 1, 0, 63, true)
        );
        QuarryPlannerMath.SectionSummary finishTopLayerFirst = QuarryPlannerMath.selectMacroTargetSection(
                b, 0, 0, 8, 32, 8, afterTopNearPlayer);
        assertNotNull(finishTopLayerFirst);
        assertEquals(3, finishTopLayerFirst.sy());
        assertFalse(finishTopLayerFirst.unloaded());
    }

    @Test
    void progressiveWaypointClampsLongDistanceHops() {
        double[] hop = QuarryPlannerMath.stepWaypointToward(0.0, 64.0, 0.0, 300.0, 40.0, 400.0, 80.0);
        assertEquals(80.0, Math.hypot(hop[0], hop[2]), 1e-6);
        assertEquals(48.0, hop[0], 1e-6);
        assertEquals(64.0, hop[2], 1e-6);

        double[] direct = QuarryPlannerMath.stepWaypointToward(10.0, 64.0, 10.0, 20.0, 60.0, 25.0, 80.0);
        assertArrayEquals(new double[]{20.0, 60.0, 25.0}, direct, 1e-6);
    }

    @Test
    void dumpClassifierProtectsToolsFoodXpPlugStackAndSelectsMainBagFirst() {
        List<QuarryPlannerMath.InvSlotDigest> inv = List.of(
                new QuarryPlannerMath.InvSlotDigest(0, false, true, false, false, false, false, 1, 1),   // Pickaxe
                new QuarryPlannerMath.InvSlotDigest(1, false, false, true, false, false, false, 32, 64), // Steak
                new QuarryPlannerMath.InvSlotDigest(2, false, false, false, false, true, false, 64, 64), // Hotbar Cobble (keep 1 plug stack)
                new QuarryPlannerMath.InvSlotDigest(8, false, false, false, true, false, false, 40, 64), // XP bottles
                new QuarryPlannerMath.InvSlotDigest(9, false, false, false, false, true, false, 64, 64), // Bag Cobble -> dump!
                new QuarryPlannerMath.InvSlotDigest(10, false, false, false, false, false, true, 64, 64), // Needed blueprint block
                new QuarryPlannerMath.InvSlotDigest(11, false, false, false, false, false, false, 12, 64) // Bag Raw Iron / Granite
        );

        assertFalse(QuarryPlannerMath.shouldTriggerBagDump(inv, 5, 2, true, Set.of()));
        assertTrue(QuarryPlannerMath.shouldTriggerBagDump(inv, 2, 2, true, Set.of()));

        int firstDump = QuarryPlannerMath.selectNextDumpSlot(inv, true, Set.of());
        assertEquals(9, firstDump, "Largest non-reserved main-bag stack (slot 9) should dump first");

        int secondDump = QuarryPlannerMath.selectNextDumpSlot(inv, true, Set.of(9));
        assertEquals(11, secondDump, "Slot 11 should dump next while keeping tools/food/xp/blueprint/hotbar plug stack");

        int noMoreDump = QuarryPlannerMath.selectNextDumpSlot(inv, true, Set.of(9, 11));
        assertEquals(-1, noMoreDump, "Slot 2 hotbar cobble is reserved as plug stack when keepOnePlugSolidStack=true");

        int dumpHotbarCobbleWhenNoPlugKeep = QuarryPlannerMath.selectNextDumpSlot(inv, false, Set.of(9, 11));
        assertEquals(2, dumpHotbarCobbleWhenNoPlugKeep);
    }

    @Test
    void sectionBackoffExclusionSkipsStalledSectionsAndWalkLoopRecoveryTriggersCleanly() {
        QuarryPlannerMath.QuarryBounds b = QuarryPlannerMath.QuarryBounds.of(0, 0, 0, 31, 63, 31);
        List<QuarryPlannerMath.SectionSummary> pending = List.of(
                new QuarryPlannerMath.SectionSummary(0, 3, 0, 120, 63, false),
                new QuarryPlannerMath.SectionSummary(1, 3, 0, 140, 63, false)
        );
        QuarryPlannerMath.SectionSummary normal = QuarryPlannerMath.selectCircularLayerMacroSectionExcluding(
                b, 2, 63, 2, 2.5, 2.5, true, 1, false, pending,
                Set.of(new QuarryPlannerMath.SectionCoord(0, 3, 0)));
        assertNotNull(normal);
        assertEquals(1, normal.sx(), "Backed-off section (0,3,0) must be skipped while (1,3,0) is available");

        QuarryPlannerMath.SectionSummary fallbackWhenAllBackedOff = QuarryPlannerMath.selectCircularLayerMacroSectionExcluding(
                b, 2, 63, 2, 2.5, 2.5, true, 1, false, pending,
                Set.of(new QuarryPlannerMath.SectionCoord(0, 3, 0), new QuarryPlannerMath.SectionCoord(1, 3, 0)));
        assertNotNull(fallbackWhenAllBackedOff, "Must fall back gracefully when all pending sections are backed off");

        assertFalse(QuarryPlannerMath.shouldTriggerWalkLoopRecovery(1, 1, 60L));
        assertTrue(QuarryPlannerMath.shouldTriggerWalkLoopRecovery(2, 1, 40L));
        assertTrue(QuarryPlannerMath.shouldTriggerWalkLoopRecovery(0, 3, 40L));
        assertTrue(QuarryPlannerMath.shouldTriggerWalkLoopRecovery(0, 2, 200L));
    }

    @Test
    void benchStripMacroSchedulerGroupsActiveBenchAndRespectsBackoff() {
        QuarryPlannerMath.QuarryBounds b = QuarryPlannerMath.QuarryBounds.of(0, 0, 0, 47, 63, 47);
        // Active 3-high bench covers Y=61..63. Nearby section (0,3,0) at maxRemainingY=62 sits inside the
        // active bench, so it should beat sprinting 45 blocks away to (2,3,2) just for a single stray Y=63 block,
        // while STILL clearing the bench before dropping into deep section (0,1,0) at Y=31!
        List<QuarryPlannerMath.SectionSummary> pending = List.of(
                new QuarryPlannerMath.SectionSummary(0, 1, 0, 500, 31, false),
                new QuarryPlannerMath.SectionSummary(0, 3, 0, 320, 62, false),
                new QuarryPlannerMath.SectionSummary(2, 3, 2, 40, 63, false)
        );
        QuarryPlannerMath.SectionSummary picked = QuarryPlannerMath.selectBenchStripMacroSection(
                b, 4, 62, 4, 4.5, 4.5, true, false, 3, pending);
        assertNotNull(picked);
        assertEquals(0, picked.sx(), "Nearby section inside active 3-high bench should clear before distant stray top block");
        assertEquals(3, picked.sy());
        assertEquals(0, picked.sz());

        // When (0,3,0) is backed off, scheduler skips it cleanly to the other upper-bench section (2,3,2)
        QuarryPlannerMath.SectionSummary backedOff = QuarryPlannerMath.selectBenchStripMacroSectionExcluding(
                b, 4, 62, 4, 4.5, 4.5, true, false, 3, pending,
                Set.of(new QuarryPlannerMath.SectionCoord(0, 3, 0)));
        assertNotNull(backedOff);
        assertEquals(2, backedOff.sx());
        assertEquals(3, backedOff.sy());
        assertEquals(2, backedOff.sz());
    }

    @Test
    void sessionSaltedBenchMacroSchedulerBreaksSymmetricTiesWithoutViolatingTopDownBenches() {
        QuarryPlannerMath.QuarryBounds b = QuarryPlannerMath.QuarryBounds.of(0, 0, 0, 47, 63, 47);
        // Symmetric pair (0,3,1) [cx=7] and (2,3,1) [cx=39] equidistant from player at (23,62,23) (exact midpoint of 0..47),
        // plus a deeper section (1,1,1)
        List<QuarryPlannerMath.SectionSummary> pending = List.of(
                new QuarryPlannerMath.SectionSummary(1, 1, 1, 600, 31, false),
                new QuarryPlannerMath.SectionSummary(0, 3, 1, 300, 62, false),
                new QuarryPlannerMath.SectionSummary(2, 3, 1, 300, 62, false)
        );

        boolean pickedZero = false;
        boolean pickedTwo = false;
        for (long salt = 1L; salt <= 64L; salt++) {
            QuarryPlannerMath.SectionSummary chosen = QuarryPlannerMath.selectBenchStripMacroSection(
                    b, 23, 62, 23, 23.5, 23.5, false, false, 3, pending, salt);
            assertNotNull(chosen);
            assertEquals(3, chosen.sy(), "Salted organic jitter must never override top-down bench tier priority");
            if (chosen.sx() == 0) pickedZero = true;
            if (chosen.sx() == 2) pickedTwo = true;
        }
        assertTrue(pickedZero && pickedTwo,
                "Different session salts should organically vary symmetric macro section ties");
    }
}
