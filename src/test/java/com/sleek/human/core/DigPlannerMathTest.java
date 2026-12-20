package com.sleek.human.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DigPlannerMathTest {

    @Test
    void sweepSpeedScaleClampsAndScalesMonotonically() {
        assertEquals(0.65, DigPlannerMath.computeSweepSpeedScale(0.0), 1e-9);
        assertEquals(0.65, DigPlannerMath.computeSweepSpeedScale(0.10), 1e-9);
        assertEquals(1.50, DigPlannerMath.computeSweepSpeedScale(1.0), 1e-9);
        assertEquals(1.50, DigPlannerMath.computeSweepSpeedScale(1.4), 1e-9);
        double mid = DigPlannerMath.computeSweepSpeedScale(0.55);
        assertEquals(1.075, mid, 1e-9);
        assertTrue(mid > DigPlannerMath.computeSweepSpeedScale(0.30));
        assertTrue(mid < DigPlannerMath.computeSweepSpeedScale(0.85));
    }

    @Test
    void digSweepPlannedTicksAllowsBriskAdjacentCarryAndKeepsBallisticTurns() {
        double fastCarry = DigPlannerMath.computeDigSweepPlannedTicks(12.0, 5.0, true, 0.90);
        double normalCarry = DigPlannerMath.computeDigSweepPlannedTicks(12.0, 5.0, false, 0.55);
        double slowLargeTurn = DigPlannerMath.computeDigSweepPlannedTicks(95.0, 14.0, false, 0.30);

        assertTrue(fastCarry >= 1.5 && fastCarry < 3.5,
                "Fast sweep-carry hop should finish in 1.5-3.5 ticks, got " + fastCarry);
        assertTrue(fastCarry < normalCarry,
                "Sweep-carry with higher buildSpeed should swing faster than cold non-carry");
        assertTrue(slowLargeTurn >= 12.0 && slowLargeTurn <= 26.0,
                "Large turn should preserve ballistic duration, got " + slowLargeTurn);
    }

    @Test
    void sweepCarryProbabilityDisablesOnToolSwitchOrFarHopAndFatiguesOnLongBurst() {
        assertEquals(0.0, DigPlannerMath.computeSweepCarryProbability(0.8, 2, 1, false, true), 1e-9);
        assertEquals(0.0, DigPlannerMath.computeSweepCarryProbability(0.8, 2, 5, true, true), 1e-9);

        double adjacentSameSlice = DigPlannerMath.computeSweepCarryProbability(0.75, 4, 1, true, true);
        double furtherCrossSlice = DigPlannerMath.computeSweepCarryProbability(0.75, 4, 3, true, false);
        double fatiguedBurst = DigPlannerMath.computeSweepCarryProbability(0.75, 24, 1, true, true);

        assertTrue(adjacentSameSlice >= 0.85 && adjacentSameSlice <= 0.96,
                "Expected high continuous sweep-carry probability, got " + adjacentSameSlice);
        assertTrue(adjacentSameSlice > furtherCrossSlice);
        assertTrue(fatiguedBurst < adjacentSameSlice,
                "Long uninterrupted bursts should slightly increase finger release fatigue");
    }

    @Test
    void scoreDigCandidatePrefersColumnContinuityAndProtectsFeetAndHighCliffs() {
        double sameColScore = DigPlannerMath.scoreDigCandidate(
                10, 64, 10,
                64, 70,
                2.5,
                1.0, 1, 0.95,
                true, true, true,
                false, true, false,
                false, 1, false, false, 0.0);

        double offColScore = DigPlannerMath.scoreDigCandidate(
                12, 64, 12,
                64, 70,
                2.5,
                3.0, 4, 0.55,
                true, false, false,
                false, true, false,
                false, 1, false, false, 0.0);

        assertTrue(sameColScore < offColScore,
                "Same-column in-gaze continuation should strongly outrank jumping away");

        double feetUnderScore = DigPlannerMath.scoreDigCandidate(
                10, 63, 10,
                64, 70,
                1.8,
                1.0, 1, 0.85,
                false, false, false,
                true, true, false,
                false, 1, false, false, 0.0);

        assertTrue(feetUnderScore > offColScore,
                "Unsafe floor block directly under feet must receive steep penalty");

        // Above head height (feetY + 3 = 67), higher Y blocks are excavated top-down first
        double topCliffBlock = DigPlannerMath.scoreDigCandidate(
                10, 72, 10,
                64, 74,
                3.8, -1.0, 99, 0.90,
                false, false, false, false, true, false,
                false, 1, false, false, 0.0);
        double lowerOverhangBlock = DigPlannerMath.scoreDigCandidate(
                10, 69, 10,
                64, 74,
                3.8, -1.0, 99, 0.90,
                false, false, false, false, true, false,
                false, 1, false, false, 0.0);
        assertTrue(topCliffBlock < lowerOverhangBlock,
                "High cliff blocks above bandTop should still clear top-down");

        // 3x3 blast mode favors full-yield aligned non-spilling centers
        double clean9xCenter = DigPlannerMath.scoreDigCandidate(
                10, 65, 10,
                64, 70,
                2.6, 3.0, 3, 0.95,
                false, false, false, false, true, false,
                true, 9, false, true, 0.0);
        double lowYieldSpill = DigPlannerMath.scoreDigCandidate(
                10, 65, 10,
                64, 70,
                2.6, 3.0, 3, 0.95,
                false, false, false, false, true, false,
                true, 2, true, false, 0.0);
        assertTrue(clean9xCenter < lowYieldSpill);
    }

    @Test
    void moveWhileMiningHandlesReachDistanceStrafeAndMinecraftYaw() {
        // Yaw = 0 faces +Z, left is +X. Target far ahead at +Z (dist 3.4 > idealMax) -> press W
        DigPlannerMath.MoveIntent stepForward = DigPlannerMath.computeMoveWhileMiningIntent(
                0.5, 0.5, 0.0f,
                0.5, 3.9,
                false, 0.0, 0.0,
                4.2,
                false, false, false, false);
        assertTrue(stepForward.forward());
        assertFalse(stepForward.backward());
        assertTrue(stepForward.probeWorldDz() > 0.9);

        // Too close (< 1.02b ahead at +Z) -> step backward (S)
        DigPlannerMath.MoveIntent stepBack = DigPlannerMath.computeMoveWhileMiningIntent(
                0.5, 0.5, 0.0f,
                0.5, 1.15,
                false, 0.0, 0.0,
                4.2,
                false, false, false, false);
        assertTrue(stepBack.backward());
        assertFalse(stepBack.forward());
        assertTrue(stepBack.probeWorldDz() < -0.9);

        // Ideal distance (~1.8b at +Z), next block sits laterally to the left (+X) -> strafe Left (A)
        DigPlannerMath.MoveIntent strafeLeft = DigPlannerMath.computeMoveWhileMiningIntent(
                0.5, 0.5, 0.0f,
                0.5, 2.3,
                true, 1.5, 2.3,
                4.2,
                false, false, false, false);
        assertTrue(strafeLeft.left());
        assertFalse(strafeLeft.right());
        assertTrue(strafeLeft.probeWorldDx() > 0.9);

        // Yaw = 90 faces -X, left is +Z. Target far at -X -> press W
        DigPlannerMath.MoveIntent yaw90Forward = DigPlannerMath.computeMoveWhileMiningIntent(
                4.0, 0.5, 90.0f,
                0.5, 0.5,
                false, 0.0, 0.0,
                4.2,
                false, false, false, false);
        assertTrue(yaw90Forward.forward());
        assertTrue(yaw90Forward.probeWorldDx() < -0.9);

        // Ideal distance with no lateral continuation -> stand still (NONE)
        DigPlannerMath.MoveIntent holdStill = DigPlannerMath.computeMoveWhileMiningIntent(
                0.5, 0.5, 0.0f,
                0.5, 2.3,
                false, 0.0, 0.0,
                4.2,
                false, false, false, false);
        assertFalse(holdStill.anyKey());
    }

    @Test
    void moveWhileMiningAppliesKeyHysteresisInTransitionBand() {
        // Construct wish vector with fwdComp ~ 0.29 (between 0.22 release and 0.36 press threshold):
        // radialWeight ~ 0.45 at dist = idealMax (~1.87 -> let's pick dist = 2.0 on 4.2 reach -> idealMax=2.30? No, use maxReach=3.0 -> idealMax=2.28).
        // Simpler: at dist = 2.0 with maxReach = 2.0 (idealMax = 1.55), radialWeight = min(1.0, 0.45 + 0.45*0.85) = 0.8325.
        // Instead pick target at +Z dist=2.0 with next target at +X (perpendicular): radial=0 when dist <= idealMax, so pick dist = 2.0 with maxReach=2.4 (idealMax=1.824):
        // radial = 0.45 + (2.0 - 1.824)*0.85 = 0.5996; lateral strafeGain = 0.80 -> fwdComp = 0.5996 / hypot(0.5996, 0.80) = 0.5998.
        // At maxReach = 4.2 (idealMax = 2.30), pick dist = 2.31 (barely > idealMax): radial = 0.4585, lateral = 0.80 -> fwdComp = 0.497.
        // Adjust lateral via slight angle: or test when radial=0.45 and next block is ahead-diagonal (~65 deg to target) so tangent has negative Z or small Z!
        // At dist = 2.0 (yaw=0, player=(0,0), target=(0, 2.0)), maxReach=4.2 -> radial = 0.0, only strafe matters.
        // Rotate yaw to 16 deg while strafing along +X (+1, 0): fwdX = -sin(16) = -0.2756, fwdZ = cos(16) = 0.9613 -> fwdComp = -0.2756 (negative!), or yaw = -16 deg -> fwdX = +0.2756!
        DigPlannerMath.MoveIntent coldNotPressed = DigPlannerMath.computeMoveWhileMiningIntent(
                0.0, 0.0, -16.0f,
                0.0, 2.0,
                true, 1.0, 2.0,
                4.2,
                false, false, false, false);
        assertFalse(coldNotPressed.forward(),
                "fwdComp (~0.276) below 0.36 should not newly press W");

        DigPlannerMath.MoveIntent alreadyHeld = DigPlannerMath.computeMoveWhileMiningIntent(
                0.0, 0.0, -16.0f,
                0.0, 2.0,
                true, 1.0, 2.0,
                4.2,
                true, false, false, false);
        assertTrue(alreadyHeld.forward(),
                "fwdComp (~0.276) above 0.22 hysteresis floor should keep W held smoothly");
    }

    @Test
    void sectorLookaheadFocusPaceAndPreferredDigDistWorkTogether() {
        double withoutChain = DigPlannerMath.scoreDigCandidate(
                10, 64, 10, 64, 70, 2.4,
                2.0, 2, 0.88,
                false, false, false, false, true, false,
                false, 1, false, false,
                false, 0, 0.0);
        double withSectorAndChain = DigPlannerMath.scoreDigCandidate(
                10, 64, 10, 64, 70, 2.4,
                2.0, 2, 0.88,
                false, false, false, false, true, false,
                false, 1, false, false,
                true, 4, 0.0);
        assertEquals(3.35, withoutChain - withSectorAndChain, 1e-6,
                "Expected 1.15 same-8x8-sector reward + 4 * 0.55 lookahead chain bonus");

        double flowMu = DigPlannerMath.computeDigDelayBaseMu(0.60, 1.0f, 4, true);
        double coldSlowMu = DigPlannerMath.computeDigDelayBaseMu(0.20, 1.25f, 0, false);
        assertTrue(flowMu < coldSlowMu, "Flow burst at higher speed should have tighter base delay than cold slow pace");

        // At dist = 2.05 on reach 4.2: tighter preferredDigDist (1.72) encourages stepping in,
        // while looser preferredDigDist (2.35) keeps standing still!
        DigPlannerMath.MoveIntent closePref = DigPlannerMath.computeMoveWhileMiningIntent(
                0.5, 0.5, 0.0f,
                0.5, 2.55,
                false, 0.0, 0.0,
                4.2, 1.72,
                false, false, false, false);
        DigPlannerMath.MoveIntent farPref = DigPlannerMath.computeMoveWhileMiningIntent(
                0.5, 0.5, 0.0f,
                0.5, 2.55,
                false, 0.0, 0.0,
                4.2, 2.35,
                false, false, false, false);
        assertTrue(closePref.forward());
        assertFalse(farPref.anyKey());
    }

    @Test
    void macroColumnAffinityOverloadFavorsActiveChunkColumn() {
        double insideCol = DigPlannerMath.scoreDigCandidate(
                20, 64, 20, 64, 70, 2.4,
                2.0, 2, 0.88,
                false, false, false, false, true, false,
                false, 1, false, false,
                true, 2, QuarryPlannerMath.macroColumnAffinityOffset(20, 20, 1, 1), 0.0);
        double outsideCol = DigPlannerMath.scoreDigCandidate(
                60, 64, 60, 64, 70, 2.4,
                2.0, 2, 0.88,
                false, false, false, false, true, false,
                false, 1, false, false,
                true, 2, QuarryPlannerMath.macroColumnAffinityOffset(60, 60, 1, 1), 0.0);
        assertEquals(-0.55, insideCol - outsideCol, 1e-9,
                "Active 16x16 macro column (20>>4=1, 20>>4=1) should receive gentle tie-breaker bonus without trapping ring sweeps");
    }

    @Test
    void scoreDigCandidatePreventsSelfPotholingBelowStandingFloor() {
        int feetY = 64;
        int boundsMaxY = 72;

        // Adjacent block at standing feet level (y=64) vs block right below lastDugPos (y=63 < feetY).
        // Even with sameColumnXZ + sameRunDir after breaking (10, 64, 10), (10, 63, 10) below floor
        // must NOT beat clearing the neighboring standing-level wall block (11, 64, 10).
        double adjacentBenchBlock = DigPlannerMath.scoreDigCandidate(
                11, 64, 10, feetY, boundsMaxY,
                2.4, 1.0, 1, 0.82,
                true, false, false, false, true, false,
                false, 1, false, false, 0.0);
        double potholeBelowLastDug = DigPlannerMath.scoreDigCandidate(
                10, 63, 10, feetY, boundsMaxY,
                2.1, 1.0, 1, 0.92,
                true, true, true, false, true, false,
                false, 1, false, false, 0.0);

        assertTrue(adjacentBenchBlock < potholeBelowLastDug,
                "Standing-floor bench block (y>=feetY) must outrank digging potholes below feet (adjacent="
                        + adjacentBenchBlock + ", pothole=" + potholeBelowLastDug + ")");

        // Similarly, when trimming below floor level (all blocks < feetY), horizontal adjacent plane work (y=63)
        // must strongly beat diving straight down a vertical well (y=62 sameColumnXZ).
        double horizontalTrim = DigPlannerMath.scoreDigCandidate(
                11, 63, 10, feetY, boundsMaxY,
                2.3, 1.0, 1, 0.85,
                true, true, false, false, true, false,
                false, 1, false, false, 0.0);
        double deeperWell = DigPlannerMath.scoreDigCandidate(
                10, 62, 10, feetY, boundsMaxY,
                2.3, 1.0, 1, 0.85,
                true, true, true, false, true, false,
                false, 1, false, false, 0.0);
        assertTrue(horizontalTrim < deeperWell,
                "Sub-floor trim should sweep horizontally rather than diving straight down columns");
    }

    @Test
    void computeDigSettleTicksNeverSkipsSettleOnWideTurnAndAllowsForwardSweepCarry() {
        assertTrue(DigPlannerMath.isWideTurn(0.10));
        assertTrue(DigPlannerMath.isWideTurn(-0.50));
        assertFalse(DigPlannerMath.isWideTurn(0.60));

        // Forward adjacent sweepCarry keeps 0 gap ticks
        assertEquals(0, DigPlannerMath.computeDigSettleTicks(0.92, true, 4, 0.85, 0.90));

        // Wide turns (> ~75 deg, gazeDot < 0.25) MUST still enforce >= 2 settle ticks even at max speed or carry
        int wideFast = DigPlannerMath.computeDigSettleTicks(0.0, true, 8, 1.0, 0.0);
        int wideModerate = DigPlannerMath.computeDigSettleTicks(-0.25, false, 0, 0.50, 0.0);
        assertTrue(wideFast >= 2, "Wide fast turn must still enforce >=2 visual settle ticks, got " + wideFast);
        assertTrue(wideModerate >= 3, "Slower wide turn should pause >=3 settle ticks, got " + wideModerate);

        // Discrete rapid flow vs regular settle
        assertEquals(0, DigPlannerMath.computeDigSettleTicks(0.85, false, 3, 0.80, 0.10));
        assertEquals(1, DigPlannerMath.computeDigSettleTicks(0.85, false, 3, 0.80, 0.55));
        assertEquals(2, DigPlannerMath.computeDigSettleTicks(0.85, false, 1, 0.45, 0.10));
    }

    @Test
    void scoreDigCandidatePrefersClean3x3CorridorAlignment() {
        // Aligned 3x3 stride along tunnel (manhattanFromLast=3, gridAligned3x3=true) beats offset unaligned center
        double cleanCorridor = DigPlannerMath.scoreDigCandidate(
                13, 65, 10, 64, 72, 2.8,
                3.0, 3, 0.92,
                true, true, false, false, true, false,
                true, 9, false, true, 0.0);
        double offsetShift = DigPlannerMath.scoreDigCandidate(
                12, 65, 11, 64, 72, 2.8,
                3.0, 3, 0.92,
                true, true, false, false, true, false,
                true, 9, false, false, 0.0);
        assertEquals(-3.90, cleanCorridor - offsetShift, 1e-6,
                "Aligned 3x3 corridor stride (2.55 gridAligned + 1.35 stride-3) should gain -3.90 advantage");
    }

    @Test
    void scoreDigFaceSelectionLocks3x3OrientationAndFavorsDirectFaces() {
        // Equal blast yield (9 blocks): horizontal wall face matching lastDugFace keeps 3x3 tunnel plane
        // instead of flipping to UP (horizontalFace=true) on block center
        double continueWall = DigPlannerMath.scoreDigFaceSelection(0.80, true, false, false, true, 9);
        double flipToFloor = DigPlannerMath.scoreDigFaceSelection(0.82, false, true, false, true, 9);
        assertTrue(continueWall > flipToFloor,
                "3x3 mode must preserve active tunnel orientation rather than flipping planes");

        // On below-waist floor blocks in 1x1 mode, direct UP face beats grazing vertical side face
        double topFloor = DigPlannerMath.scoreDigFaceSelection(0.85, false, true, true, false, 1);
        double sideWallOnFloor = DigPlannerMath.scoreDigFaceSelection(0.45, false, false, true, false, 1);
        assertTrue(topFloor > sideWallOnFloor);
    }

    @Test
    void circularLayerRingAndClockwiseTangentScoreSmoothlyOutsideInAndInsideOut() {
        int minX = 0, maxX = 15, minZ = 0, maxZ = 15;
        assertEquals(0, DigPlannerMath.computeRingDepth(0, 7, minX, maxX, minZ, maxZ));
        assertEquals(2, DigPlannerMath.computeRingDepth(2, 13, minX, maxX, minZ, maxZ));
        assertEquals(7, DigPlannerMath.computeMaxRingDepth(minX, maxX, minZ, maxZ));

        // Standing on North outer rim (8.5, 0.5), center=(8.0, 8.0):
        // Block ahead clockwise on North edge (11, 0) must strongly beat inner ring (8, 3) AND backward edge (2, 0).
        double outerAhead = DigPlannerMath.computeCircularLayerScoreOffset(
                11, 0, minX, maxX, minZ, maxZ, 8.5, 0.5, true, 1, false, 3.0);
        double innerRing = DigPlannerMath.computeCircularLayerScoreOffset(
                8, 3, minX, maxX, minZ, maxZ, 8.5, 0.5, true, 1, false, 3.0);
        double outerBehind = DigPlannerMath.computeCircularLayerScoreOffset(
                2, 0, minX, maxX, minZ, maxZ, 8.5, 0.5, true, 1, false, 6.0);
        assertTrue(outerAhead < innerRing,
                "Outside-in ring must prefer outer perimeter (" + outerAhead + ") over inner ring (" + innerRing + ")");
        assertTrue(outerAhead < outerBehind,
                "Clockwise tangent must prefer forward along ring (" + outerAhead + ") over reversing (" + outerBehind + ")");

        // Inside-out layer (outsideIn = false): innermost center block beats outer perimeter block
        double centerTile = DigPlannerMath.computeCircularLayerScoreOffset(
                8, 8, minX, maxX, minZ, maxZ, 7.5, 7.5, false, 1, false, 1.0);
        double outerEdgeTile = DigPlannerMath.computeCircularLayerScoreOffset(
                0, 8, minX, maxX, minZ, maxZ, 7.5, 7.5, false, 1, false, 7.5);
        assertTrue(centerTile < outerEdgeTile,
                "Inside-out ring should expand outward from center (" + centerTile + ") before edge (" + outerEdgeTile + ")");
    }
}


