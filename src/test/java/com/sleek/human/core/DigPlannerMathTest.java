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

    @Test
    void vptBreakPaceAndAnticipatoryLeadRampOnlyNearCompletion() {
        assertEquals(DigPlannerMath.BreakPace.INSTAMINE, DigPlannerMath.classifyBreakPace(1.0f));
        assertEquals(DigPlannerMath.BreakPace.INSTAMINE, DigPlannerMath.classifyBreakPace(0.55f));
        assertEquals(DigPlannerMath.BreakPace.FAST, DigPlannerMath.classifyBreakPace(0.18f));
        assertEquals(DigPlannerMath.BreakPace.STANDARD, DigPlannerMath.classifyBreakPace(0.06f));
        assertEquals(DigPlannerMath.BreakPace.SLOW, DigPlannerMath.classifyBreakPace(0.02f));

        // First ~72% of break stays completely steady (0 anticipatory lead), ramping smoothly near break end
        assertEquals(0.0, DigPlannerMath.computeAnticipatoryLeadWeight(0.50, DigPlannerMath.BreakPace.STANDARD), 1e-9);
        assertEquals(0.0, DigPlannerMath.computeAnticipatoryLeadWeight(0.72, DigPlannerMath.BreakPace.STANDARD), 1e-9);
        double leadMid = DigPlannerMath.computeAnticipatoryLeadWeight(0.86, DigPlannerMath.BreakPace.STANDARD);
        double leadEnd = DigPlannerMath.computeAnticipatoryLeadWeight(0.98, DigPlannerMath.BreakPace.STANDARD);
        assertTrue(leadMid > 0.10 && leadMid < leadEnd && leadEnd <= 1.0);
        assertEquals(0.0, DigPlannerMath.computeAnticipatoryLeadWeight(0.95, DigPlannerMath.BreakPace.INSTAMINE), 1e-9);
    }

    @Test
    void vptPursuitParamsProduceMostlyCriticallyDampedGlidesWithRareOvershoot() {
        DigPlannerMath.PursuitSweepParams smallHop = DigPlannerMath.computeVptPursuitParams(
                6.0, true, DigPlannerMath.BreakPace.FAST, 0.70, 0.01, 0.0);
        assertFalse(smallHop.hasOvershoot(), "Small <= 8 deg hops must not overshoot");
        assertTrue(smallHop.zeta() >= 0.90, "Monotonic pursuit glide should be critically/overdamped");

        DigPlannerMath.PursuitSweepParams wideMonotonic = DigPlannerMath.computeVptPursuitParams(
                28.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.50, 0.0);
        assertFalse(wideMonotonic.hasOvershoot(), "90% of wider mining sweeps should remain monotonic");
        assertTrue(wideMonotonic.zeta() >= 0.90);

        DigPlannerMath.PursuitSweepParams wideOvershoot = DigPlannerMath.computeVptPursuitParams(
                28.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.04, 0.0);
        assertTrue(wideOvershoot.hasOvershoot(), "Bottom ~9.9% roll on > 8 deg turn should produce mild overshoot");
        assertTrue(wideOvershoot.zeta() >= 0.65 && wideOvershoot.zeta() <= 0.80);
    }

    @Test
    void vptSweepCarryCurveMatchesEmpiricalAngleBucketsAndHoldFatigue() {
        // Empirical VPT angle buckets on same tool: 0-5° (~97.7%), 15-30° (~91.3%), 50-80° (~76-80%), 120° (low)
        double pSmall = DigPlannerMath.computeVptSweepCarryProbability(
                3.0, 1, 20, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55);
        double pMid = DigPlannerMath.computeVptSweepCarryProbability(
                24.0, 1, 20, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55);
        double pWide = DigPlannerMath.computeVptSweepCarryProbability(
                62.0, 2, 20, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55);
        double pTurnAround = DigPlannerMath.computeVptSweepCarryProbability(
                130.0, 2, 20, 2, true, false, DigPlannerMath.BreakPace.STANDARD, 0.55);
        double pLongHold = DigPlannerMath.computeVptSweepCarryProbability(
                12.0, 1, 320, 18, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55);

        assertTrue(pSmall >= 0.94 && pSmall <= 0.985, "Small angle carry should be ~97%, got " + pSmall);
        assertTrue(pMid >= 0.88 && pMid < pSmall, "Mid angle carry should be ~91%, got " + pMid);
        assertTrue(pWide >= 0.72 && pWide < pMid, "50-80 deg carry should remain high (~78%), got " + pWide);
        assertTrue(pTurnAround < 0.45, "Sharp turnaround should mostly release LMB, got " + pTurnAround);
        assertTrue(pLongHold < pSmall - 0.12, "Long continuous hold past p90 should add gentle release fatigue");
        assertEquals(0.0, DigPlannerMath.computeVptSweepCarryProbability(
                5.0, 1, 10, 1, false, true, DigPlannerMath.BreakPace.FAST, 0.80), 1e-9);
    }

    @Test
    void vptWeibullReleaseGapAndLogNormalStepHoldStayInHumanBounds() {
        java.util.Random rng = new java.util.Random(42L);
        double releaseSum = 0.0;
        double wStepSum = 0.0;
        double strafeSum = 0.0;
        int n = 500;
        for (int i = 0; i < n; i++) {
            int gap = DigPlannerMath.sampleVptReleaseGapTicks(rng, 0.55, 1.0f, false, DigPlannerMath.BreakPace.STANDARD);
            assertTrue(gap >= 2 && gap <= 36);
            releaseSum += gap;

            int wHold = DigPlannerMath.sampleVptStepHoldTicks(rng, true, false, DigPlannerMath.BreakPace.STANDARD);
            assertTrue(wHold >= 3 && wHold <= 13);
            wStepSum += wHold;

            int strafeHold = DigPlannerMath.sampleVptStepHoldTicks(rng, false, true, DigPlannerMath.BreakPace.STANDARD);
            assertTrue(strafeHold >= 3 && strafeHold <= 13);
            strafeSum += strafeHold;
        }
        double meanGap = releaseSum / n;
        double meanW = wStepSum / n;
        double meanStrafe = strafeSum / n;
        assertTrue(meanGap >= 5.0 && meanGap <= 13.0, "Expected realistic Weibull release gap mean, got " + meanGap);
        assertTrue(meanW >= 4.0 && meanW <= 6.2, "Expected VPT Log-Normal W step mean ~4.9 ticks, got " + meanW);
        assertTrue(meanStrafe >= 3.7 && meanStrafe <= 5.8, "Expected VPT Log-Normal strafe mean ~4.6 ticks, got " + meanStrafe);
    }

    @Test
    void benchStripAndPlantedStanceFootworkBehaveLikeHumanMiner() {
        assertEquals(3, DigPlannerMath.computeWorkingBenchHeight(false, 12));
        assertEquals(2, DigPlannerMath.computeWorkingBenchHeight(false, 2));
        assertEquals(3, DigPlannerMath.computeWorkingBenchHeight(true, 10));

        // Boustrophedon parallel strips along X (stripWidth=2):
        // Anchor on strip 0 (z=0..1) at (4.5, 0.5): even strip advances +X; (6,0) beats jumping to strip 2 (6,4)
        // and beats reversing backward to (1,0).
        double forwardSameStrip = DigPlannerMath.computeBenchStripScoreOffset(
                6, 0, 0, 15, 0, 15, 4.5, 0.5, true, false, 2.0);
        double reverseSameStrip = DigPlannerMath.computeBenchStripScoreOffset(
                1, 0, 0, 15, 0, 15, 4.5, 0.5, true, false, 3.5);
        double distantStrip = DigPlannerMath.computeBenchStripScoreOffset(
                6, 4, 0, 15, 0, 15, 4.5, 0.5, true, false, 4.0);
        assertTrue(forwardSameStrip < reverseSameStrip,
                "Even bench strip should sweep +X (" + forwardSameStrip + " vs " + reverseSameStrip + ")");
        assertTrue(forwardSameStrip < distantStrip,
                "Same bench strip must strongly beat jumping across strips");

        // Odd strip 1 (z=2..3) reverses to sweep -X: (2,2) beats (8,2) from anchor (5.5, 2.5)
        double oddReverseSweep = DigPlannerMath.computeBenchStripScoreOffset(
                2, 2, 0, 15, 0, 15, 5.5, 2.5, true, false, 3.5);
        double oddWrongWay = DigPlannerMath.computeBenchStripScoreOffset(
                8, 2, 0, 15, 0, 15, 5.5, 2.5, true, false, 3.0);
        assertTrue(oddReverseSweep < oddWrongWay,
                "Odd bench strip must alternate boustrophedon direction (-X)");

        // Planted stance footwork: at 1.15b from target in STANDARD pace, human stands still (does NOT backpedal!)
        DigPlannerMath.MoveIntent plantedClose = DigPlannerMath.computeVptMiningMoveIntent(
                0.5, 0.5, 0.0f,
                0.5, 1.65,
                false, 0.0, 0.0,
                4.2, 3.3,
                DigPlannerMath.BreakPace.STANDARD,
                false, false, false, false);
        assertFalse(plantedClose.anyKey(), "VPT human miner stands planted at 1.15b instead of backpedaling");

        // Only backpedals if literally nose-crammed (< 0.78b)
        DigPlannerMath.MoveIntent noseCrammed = DigPlannerMath.computeVptMiningMoveIntent(
                0.5, 0.5, 0.0f,
                0.5, 1.10,
                false, 0.0, 0.0,
                4.2, 3.3,
                DigPlannerMath.BreakPace.STANDARD,
                false, false, false, false);
        assertTrue(noseCrammed.backward(), "Nose-crammed (<0.78b) should step back gently");
    }

    @Test
    void preSweepPauseStaysBriefSoBotNeverStaresFrozenAfterAiming() {
        java.util.Random rng = new java.util.Random(99L);
        double sum = 0.0;
        int n = 400;
        for (int i = 0; i < n; i++) {
            int pStd = DigPlannerMath.sampleVptPreSweepPauseTicks(rng, 0.55, 1.0f, false, DigPlannerMath.BreakPace.STANDARD);
            assertTrue(pStd >= 1 && pStd <= 6, "Standard pre-sweep pause must stay in [1,6], got " + pStd);
            sum += pStd;

            int pInsta = DigPlannerMath.sampleVptPreSweepPauseTicks(rng, 0.80, 1.0f, false, DigPlannerMath.BreakPace.INSTAMINE);
            assertTrue(pInsta >= 1 && pInsta <= 2, "Instamine pre-sweep pause must stay in [1,2], got " + pInsta);

            int pSwap = DigPlannerMath.sampleVptPreSweepPauseTicks(rng, 0.55, 1.0f, true, DigPlannerMath.BreakPace.STANDARD);
            assertTrue(pSwap >= 0 && pSwap <= 4, "Tool-swap pre-sweep pause must stay in [0,4], got " + pSwap);
        }
        double mean = sum / n;
        assertTrue(mean >= 1.5 && mean <= 4.8, "Expected brief mean pre-sweep pause ~2.5-4.0t, got " + mean);
    }

    @Test
    void deterministicBlockJitterIsStablePerBlockAndVariedAcrossSessions() {
        double a1 = DigPlannerMath.computeDeterministicBlockJitter(12, 64, -7, 123456789L, 0.45);
        double a2 = DigPlannerMath.computeDeterministicBlockJitter(12, 64, -7, 123456789L, 0.45);
        double otherBlock = DigPlannerMath.computeDeterministicBlockJitter(13, 64, -7, 123456789L, 0.45);
        double otherSalt = DigPlannerMath.computeDeterministicBlockJitter(12, 64, -7, 987654321L, 0.45);

        assertEquals(a1, a2, 1e-12, "Same block + session salt must not flicker across ticks");
        assertTrue(Math.abs(a1) <= 0.45 + 1e-9);
        assertNotEquals(a1, otherBlock, 1e-6);
        assertNotEquals(a1, otherSalt, 1e-6);
    }

    @Test
    void vptFaceHitCoordScattersNaturallyAndRespectsApproachEdge() {
        double lowHash = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, -0.95);
        double highHash = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, 0.95);
        assertTrue(lowHash >= 0.14 && lowHash < 0.35, "Negative hash should scatter away from 0.50 center, got " + lowHash);
        assertTrue(highHash > 0.65 && highHash <= 0.86, "Positive hash should scatter away from 0.50 center, got " + highHash);

        double fromPos = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, +1.0, 0.0);
        double fromNeg = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, -1.0, 0.0);
        assertTrue(fromPos > 0.58 && fromPos < 0.88, "Positive approach should bias toward +entry edge, got " + fromPos);
        assertTrue(fromNeg < 0.42 && fromNeg > 0.12, "Negative approach should bias toward -entry edge, got " + fromNeg);
    }

    @Test
    void benchApproachMoveIntentWalksFaceForwardAndStopsAtReach() {
        // Yaw=0 faces +Z; goal 3.8 blocks ahead -> press W
        DigPlannerMath.MoveIntent walkFwd = DigPlannerMath.computeBenchApproachMoveIntent(
                0.5, 0.5, 0.0f, 0.5, 4.3, 2.4, false, false, false, false);
        assertTrue(walkFwd.forward());
        assertFalse(walkFwd.left() || walkFwd.right() || walkFwd.backward());

        // Goal 3.8 blocks to the left (+X at yaw=0) -> press A
        DigPlannerMath.MoveIntent strafeLeft = DigPlannerMath.computeBenchApproachMoveIntent(
                0.5, 0.5, 0.0f, 4.3, 0.5, 2.4, false, false, false, false);
        assertTrue(strafeLeft.left());
        assertFalse(strafeLeft.forward() || strafeLeft.right());

        // Already inside stopDistance -> stop cleanly
        DigPlannerMath.MoveIntent arrived = DigPlannerMath.computeBenchApproachMoveIntent(
                0.5, 0.5, 0.0f, 0.5, 2.5, 2.4, true, false, false, false);
        assertFalse(arrived.anyKey());
    }

    @Test
    void biometricPursuitParamsReflectHandednessFatigueAndSmoothness() {
        DigPlannerMath.PursuitSweepParams dominantFresh = DigPlannerMath.computeVptPursuitParams(
                26.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.50, 0.0,
                1.08, 1.0, 0.80, 0.0);
        DigPlannerMath.PursuitSweepParams nonDominantFresh = DigPlannerMath.computeVptPursuitParams(
                26.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.50, 0.0,
                0.92, 1.0, 0.80, 0.0);
        DigPlannerMath.PursuitSweepParams fatiguedSmooth = DigPlannerMath.computeVptPursuitParams(
                26.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.50, 0.0,
                1.00, 1.15, 0.95, 0.75);

        assertTrue(dominantFresh.plannedTicks() < nonDominantFresh.plannedTicks(),
                "Dominant sweep direction should finish faster than non-dominant direction");
        assertTrue(fatiguedSmooth.plannedTicks() > dominantFresh.plannedTicks(),
                "Fatigue, slower rhythm, and higher aimSmoothness should lengthen pursuit duration");

        // Fatigue raises overshoot probability on wide turns (> 8 deg)
        DigPlannerMath.PursuitSweepParams freshBorderline = DigPlannerMath.computeVptPursuitParams(
                42.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.145, 0.0,
                1.0, 1.0, 0.80, 0.0);
        DigPlannerMath.PursuitSweepParams fatiguedBorderline = DigPlannerMath.computeVptPursuitParams(
                42.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.145, 0.0,
                1.0, 1.0, 0.80, 0.80);
        assertFalse(freshBorderline.hasOvershoot(), "Fresh turn at roll=0.145 should not overshoot");
        assertTrue(fatiguedBorderline.hasOvershoot(), "Fatigued wide turn at roll=0.145 should trigger gentle overshoot");
    }

    @Test
    void sweepCarryRespondsToFatigueAndHardnessSurprises() {
        double steady = DigPlannerMath.computeVptSweepCarryProbability(
                14.0, 1, 20, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55,
                1.0, 0.0, 1.0);
        double hardJump = DigPlannerMath.computeVptSweepCarryProbability(
                14.0, 1, 20, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55,
                1.0, 0.0, 5.5);
        double softSurprise = DigPlannerMath.computeVptSweepCarryProbability(
                14.0, 1, 20, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55,
                1.0, 0.0, 0.18);
        double fatigued = DigPlannerMath.computeVptSweepCarryProbability(
                14.0, 1, 20, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55,
                1.20, 0.80, 1.0);

        assertTrue(hardJump < steady, "Sudden hard block (e.g. obsidian/deepslate) should lower blind sweep-carry");
        assertTrue(softSurprise < steady, "Sudden soft surprise should gently lower blind sweep-carry");
        assertTrue(fatigued < steady, "Fatigue and sluggish rhythm should slightly increase finger lifts");
        assertTrue(hardJump >= 0.0 && hardJump <= 0.99);
    }

    @Test
    void midBreakStillnessMarkovChainPreservesStationaryMeanAndMultiTickRuns() {
        java.util.Random rng = new java.util.Random(2026L);
        boolean still = true;
        int n = 10000;
        int stillCount = 0;
        int stillRuns = 0;
        int sameStateCount = 0;
        boolean prev = still;
        for (int i = 0; i < n; i++) {
            still = DigPlannerMath.stepMidBreakStillnessState(still, DigPlannerMath.VPT_MID_BREAK_STILL_PROB, rng.nextDouble());
            if (still) {
                stillCount++;
                if (!prev || i == 0) stillRuns++;
            }
            if (i > 0 && still == prev) sameStateCount++;
            prev = still;
        }
        double stillFrac = (double) stillCount / n;
        double meanStillRun = (double) stillCount / Math.max(1, stillRuns);
        double stayFrac = (double) sameStateCount / (n - 1);

        assertEquals(DigPlannerMath.VPT_MID_BREAK_STILL_PROB, stillFrac, 0.03,
                "Markov stillness stationary mean should match VPT 65.7%");
        assertTrue(meanStillRun >= 3.0 && meanStillRun <= 7.0,
                "Stillness should cluster into realistic multi-tick runs, got mean=" + meanStillRun);
        assertTrue(stayFrac > 0.62, "Markov stillness must exhibit temporal persistence, got stayFrac=" + stayFrac);
    }

    @Test
    void projectedFaceLeadClampAndContinuousInstamineLead() {
        double closeClamp = DigPlannerMath.computeMaxFaceLeadDeg(1.4, 0.5);
        double farClamp = DigPlannerMath.computeMaxFaceLeadDeg(4.5, 0.5);
        double narrowClamp = DigPlannerMath.computeMaxFaceLeadDeg(4.0, 0.2);

        assertTrue(closeClamp > farClamp, "Closer blocks subtend larger angular width and allow wider safe lead");
        assertTrue(farClamp > narrowClamp, "Narrower targets must tighten lead clamp");
        assertTrue(closeClamp >= 1.15 && closeClamp <= 4.60);
        assertTrue(narrowClamp >= 1.15 && narrowClamp <= 4.60);

        assertEquals(0.0, DigPlannerMath.computeContinuousLeadWeight(0.5, DigPlannerMath.BreakPace.INSTAMINE, false), 1e-9);
        double instaCarry = DigPlannerMath.computeContinuousLeadWeight(0.5, DigPlannerMath.BreakPace.INSTAMINE, true);
        assertTrue(instaCarry > 0.25 && instaCarry < 0.60,
                "Instamine continuous carry should apply gentle drag-lead, got " + instaCarry);
    }

    @Test
    void postBreakReleaseLagAndStochasticDigSettleStayBounded() {
        java.util.Random rng = new java.util.Random(77L);
        int softLagSum = 0;
        int stdLagSum = 0;
        for (int i = 0; i < 600; i++) {
            assertEquals(0, DigPlannerMath.samplePostBreakReleaseLagTicks(
                    rng, false, DigPlannerMath.BreakPace.INSTAMINE, 0.9, true),
                    "Unsafe crosshair must always release immediately (0 ticks)");
            int softLag = DigPlannerMath.samplePostBreakReleaseLagTicks(
                    rng, true, DigPlannerMath.BreakPace.FAST, 0.6, true);
            int stdLag = DigPlannerMath.samplePostBreakReleaseLagTicks(
                    rng, true, DigPlannerMath.BreakPace.STANDARD, 0.0, false);
            assertTrue(softLag >= 0 && softLag <= 2);
            assertTrue(stdLag >= 0 && stdLag <= 2);
            softLagSum += softLag;
            stdLagSum += stdLag;
        }
        assertTrue(softLagSum > stdLagSum, "Unexpected soft breaks + fatigue should increase 1-2t finger-lift lag");

        // Stochastic VPT dig settle ticks
        assertEquals(0, DigPlannerMath.computeVptDigSettleTicks(0.95, true, false, 3, 0.55, 0.0, 0.99));
        for (double r : new double[]{0.02, 0.25, 0.55, 0.85, 0.98}) {
            int wideSettle = DigPlannerMath.computeVptDigSettleTicks(0.10, false, false, 0, 0.55, 0.3, r);
            int fwdSettle = DigPlannerMath.computeVptDigSettleTicks(0.92, false, false, 1, 0.55, 0.2, r);
            assertTrue(wideSettle >= 1 && wideSettle <= 3, "Wide turn settle must be in [1,3], got " + wideSettle);
            assertTrue(fwdSettle >= 0 && fwdSettle <= 2, "Forward discrete settle must be in [0,2], got " + fwdSettle);
        }
    }

    @Test
    void aimJitterFaceScatterAndFallbackProbeAvoidExactGridPoints() {
        double lowJitter = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, 0.85, 0.05, 0.0);
        double highJitter = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, 0.85, 0.70, 0.0);
        double attemptA = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, 0.25, 0.35, -0.8);
        double attemptB = DigPlannerMath.computeVptFaceHitCoord(0.0, 1.0, 0.0, 0.25, 0.35, +0.8);

        assertTrue(Math.abs(highJitter - 0.5) > Math.abs(lowJitter - 0.5),
                "Higher aimJitter should widen organic face hit scatter");
        assertNotEquals(attemptA, attemptB, 1e-4, "Per-attempt scatter should vary across re-attempts");

        double probe = DigPlannerMath.computeNaturalFallbackProbeCoord(0.70, -0.65, 0.35);
        assertTrue(probe >= -0.88 && probe <= 0.88);
        assertNotEquals(0.70, probe, 0.05, "Fallback probe should nudge away from exact 0.70 grid corner");
    }

    @Test
    void visualConeOrePocketReachAndFootworkHelpersBehaveHumanly() {
        assertEquals(0.0, DigPlannerMath.computeVisualConePenalty(0.85), 1e-9);
        double sidePen = DigPlannerMath.computeVisualConePenalty(0.10);
        double behindPen = DigPlannerMath.computeVisualConePenalty(-0.90);
        assertTrue(sidePen > 0.0 && behindPen > sidePen * 3.0,
                "Targets behind head must incur a much steeper visual-cone cost than side targets");

        double adjOre = DigPlannerMath.computeMaterialPocketBonus(true, true, 1, true);
        double adjStone = DigPlannerMath.computeMaterialPocketBonus(true, false, 1, true);
        double diffTool = DigPlannerMath.computeMaterialPocketBonus(true, true, 1, false);
        assertTrue(adjOre < adjStone && adjStone < 0.0, "Adjacent matching ore vein should be strongly favored");
        assertEquals(0.0, diffTool, 1e-9, "Material pocket cohesion should not override tool changes");

        double closeReach = DigPlannerMath.samplePreferredDigDist(4.2, 0.15);
        double farReach = DigPlannerMath.samplePreferredDigDist(4.2, 0.85);
        assertTrue(closeReach >= 2.5 && farReach <= 3.7 && farReach > closeReach);

        double stopNear = DigPlannerMath.computeBenchApproachStopDist(4.2, 3.0, -1.0);
        double stopFar = DigPlannerMath.computeBenchApproachStopDist(4.2, 3.0, +1.0);
        assertTrue(stopNear < stopFar && stopNear >= 1.25 && stopFar <= 3.85);

        assertFalse(DigPlannerMath.shouldSneakNearLedge(false, true, DigPlannerMath.BreakPace.INSTAMINE));
        assertTrue(DigPlannerMath.shouldSneakNearLedge(true, true, DigPlannerMath.BreakPace.STANDARD));
        assertTrue(DigPlannerMath.shouldSneakNearLedge(true, false, DigPlannerMath.BreakPace.INSTAMINE));
        assertFalse(DigPlannerMath.shouldSneakNearLedge(true, false, DigPlannerMath.BreakPace.STANDARD));

        assertTrue(DigPlannerMath.shouldSprintBenchApproach(5.5, 8.0, true, 0.1, 0.20));
        assertFalse(DigPlannerMath.shouldSprintBenchApproach(3.0, 8.0, true, 0.1, 0.05));
        assertFalse(DigPlannerMath.shouldSprintBenchApproach(5.5, 32.0, true, 0.1, 0.05));
        assertFalse(DigPlannerMath.shouldSprintBenchApproach(5.5, 8.0, false, 0.1, 0.05));
    }

    @Test
    void anisotropicPursuitAndSkewDifferentiateVerticalFromHorizontalSweeps() {
        DigPlannerMath.PursuitSweepParams horiz = DigPlannerMath.computeVptPursuitParams(
                32.0, 0.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.50, 0.0,
                1.0, 1.0, 0.80, 0.0);
        DigPlannerMath.PursuitSweepParams vert = DigPlannerMath.computeVptPursuitParams(
                0.0, 32.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.50, 0.0,
                1.0, 1.0, 0.80, 0.0);

        assertTrue(vert.plannedTicks() > horiz.plannedTicks(),
                "Vertical pitch sweeps should be ~14% slower than equal-magnitude horizontal yaw sweeps");
        assertTrue(vert.zeta() > horiz.zeta(),
                "Vertical pitch sweeps should carry slightly higher damping");
        assertTrue(vert.bowScale() < horiz.bowScale(),
                "Vertical column drops should exhibit less lateral bow than horizontal arcs");

        // Borderline overshoot roll that overshoots horizontally stays monotonic vertically (~18% less pitch overshoot)
        DigPlannerMath.PursuitSweepParams horizEdge = DigPlannerMath.computeVptPursuitParams(
                30.0, 0.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.095, 0.0,
                1.0, 1.0, 0.80, 0.0);
        DigPlannerMath.PursuitSweepParams vertEdge = DigPlannerMath.computeVptPursuitParams(
                0.0, 30.0, true, DigPlannerMath.BreakPace.STANDARD, 0.55, 0.095, 0.0,
                1.0, 1.0, 0.80, 0.0);
        assertTrue(horizEdge.hasOvershoot());
        assertFalse(vertEdge.hasOvershoot());

        double shortSkew = DigPlannerMath.computeDigPursuitSkew(8.0, 0.0, 0.0);
        double wideSkew = DigPlannerMath.computeDigPursuitSkew(54.0, 0.0, 0.0);
        double vertWideSkew = DigPlannerMath.computeDigPursuitSkew(54.0, 1.0, 0.0);
        assertTrue(wideSkew < shortSkew, "Wider turns should skew earlier for longer Fitts deceleration tail");
        assertTrue(vertWideSkew > wideSkew, "Vertical sweeps should be mildly more symmetric");
        assertTrue(wideSkew >= 0.74 && shortSkew <= 1.14);
    }

    @Test
    void logNormalHoldHazardAndSweepAwarePrePauseKeepHoldAndReleaseTimingsAccurate() {
        assertEquals(0.0, DigPlannerMath.computeLogNormalHoldHazard(10, 8, 0.0), 1e-9);
        double shortStepHazard = DigPlannerMath.computeLogNormalHoldHazard(120, 4, 0.0);
        double longStepHazard = DigPlannerMath.computeLogNormalHoldHazard(120, 24, 0.0);
        double fatiguedHazard = DigPlannerMath.computeLogNormalHoldHazard(120, 10, 0.85);
        double freshHazard = DigPlannerMath.computeLogNormalHoldHazard(120, 10, 0.0);

        assertTrue(longStepHazard > shortStepHazard,
                "Integrating survival hazard over longer next-block duration should yield higher release probability");
        assertTrue(fatiguedHazard > freshHazard,
                "Fatigue should shift Log-Normal hold survival downward");

        // 12-arg speed-invariant sweep carry probability
        double carryShortHold = DigPlannerMath.computeVptSweepCarryProbability(
                14.0, 1, 12, 2, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55,
                1.0, 0.0, 1.0, 8);
        double carryLongHoldSlowBlock = DigPlannerMath.computeVptSweepCarryProbability(
                14.0, 1, 180, 10, true, true, DigPlannerMath.BreakPace.STANDARD, 0.55,
                1.0, 0.0, 1.0, 24);
        assertTrue(carryLongHoldSlowBlock < carryShortHold);
        assertTrue(carryLongHoldSlowBlock >= 0.0 && carryShortHold <= 0.985);

        // Sweep-duration-aware pre-sweep pause subtracts actual estimated sweep duration
        java.util.Random r1 = new java.util.Random(314L);
        java.util.Random r2 = new java.util.Random(314L);
        double sumShortSweep = 0.0;
        double sumLongSweep = 0.0;
        for (int i = 0; i < 300; i++) {
            int pShort = DigPlannerMath.sampleVptPreSweepPauseTicks(
                    r1, 0.55, 1.0f, false, DigPlannerMath.BreakPace.STANDARD, 1.0, 1.0, 2.0);
            int pLong = DigPlannerMath.sampleVptPreSweepPauseTicks(
                    r2, 0.55, 1.0f, false, DigPlannerMath.BreakPace.STANDARD, 1.0, 1.0, 10.0);
            assertTrue(pShort >= 1 && pShort <= 7);
            assertTrue(pLong >= 1 && pLong <= 7);
            sumShortSweep += pShort;
            sumLongSweep += pLong;
        }
        assertTrue(sumShortSweep > sumLongSweep,
                "Longer upcoming sweep turns should shrink pre-sweep pause to preserve total Weibull gap");
    }

    @Test
    void breakReactionDelayAndWeberFechnerLeadBehaveStochastically() {
        java.util.Random rng = new java.util.Random(101L);
        int ledSum = 0;
        int surpriseSum = 0;
        for (int i = 0; i < 500; i++) {
            int led = DigPlannerMath.sampleBreakReactionDelayTicks(
                    rng, DigPlannerMath.BreakPace.STANDARD, 12.0, true, false, 0.0);
            int surprise = DigPlannerMath.sampleBreakReactionDelayTicks(
                    rng, DigPlannerMath.BreakPace.STANDARD, 42.0, false, true, 0.70);
            assertTrue(led >= 0 && led <= 2);
            assertTrue(surprise >= 0 && surprise <= 2);
            ledSum += led;
            surpriseSum += surprise;
        }
        assertTrue(surpriseSum > ledSum,
                "Unexpected soft breaks without anticipatory lead should trigger more 1-2t confirmation lag");

        // Weber-Fechner subjective break fraction lags behind on sudden soft block after hard stone
        double perceivedSoftAfterHard = DigPlannerMath.computePerceivedBreakFraction(2, 0.25f, 0.05f, 0.0);
        double perceivedMatched = DigPlannerMath.computePerceivedBreakFraction(2, 0.25f, 0.25f, 0.0);
        assertTrue(perceivedSoftAfterHard < perceivedMatched,
                "Remembered harder stone should make sudden soft block feel less complete early on");

        // Stochastic lead onset + soft radial edge compression + intermittent hesitation
        double earlyOnset = DigPlannerMath.computeStochasticLeadStartFrac(DigPlannerMath.BreakPace.STANDARD, 0.0, -1.5);
        double lateOnset = DigPlannerMath.computeStochasticLeadStartFrac(DigPlannerMath.BreakPace.STANDARD, 0.8, +1.5);
        assertTrue(earlyOnset >= 0.60 && lateOnset <= 0.88 && lateOnset > earlyOnset);

        assertEquals(1.0, DigPlannerMath.computeSoftLeadStepScale(0.5, 3.0), 1e-9);
        double nearEdge = DigPlannerMath.computeSoftLeadStepScale(2.5, 3.0);
        assertTrue(nearEdge > 0.0 && nearEdge < 0.25, "Soft lead scale should smoothly taper near maxFaceLeadDeg");
        assertEquals(0.0, DigPlannerMath.computeSoftLeadStepScale(3.0, 3.0), 1e-9);

        assertTrue(DigPlannerMath.shouldSkipLeadTickIntermittent(0.10, 0.4, 0.05));
        assertFalse(DigPlannerMath.shouldSkipLeadTickIntermittent(0.95, 0.0, 0.50));
    }

    @Test
    void softmaxCandidateSelectionAxisStyleLazyToolAndProbeOrderWorkCleanly() {
        double[] closeTie = {10.0, 10.2, 10.4, 15.0};
        assertEquals(0, DigPlannerMath.sampleSoftmaxCandidateIndex(closeTie, 4, 0.45, 0.01));
        int alt = DigPlannerMath.sampleSoftmaxCandidateIndex(closeTie, 4, 0.45, 0.85);
        assertTrue(alt == 1 || alt == 2, "Close ties within 2.2 score delta should occasionally win softmax");
        // Candidate 3 (delta = 5.0 > 2.2) must never be selected even at roll -> 1.0
        assertNotEquals(3, DigPlannerMath.sampleSoftmaxCandidateIndex(closeTie, 4, 0.80, 0.999));

        double vertPref = DigPlannerMath.computeSessionAxisStyleOffset(true, false, 1, +0.35);
        double horizPref = DigPlannerMath.computeSessionAxisStyleOffset(false, false, 1, +0.35);
        assertTrue(vertPref < 0.0 && horizPref > 0.0);
        assertEquals(0.0, DigPlannerMath.computeSessionAxisStyleOffset(true, true, 1, +0.35), 1e-9);

        // Lazy soft-block tool continuity: only on isolated soft blocks that don't require a specific tool
        assertFalse(DigPlannerMath.shouldKeepCurrentToolForSoftBlock(0.35f, 1.0f, true, false, 0.5, 0.01));
        assertFalse(DigPlannerMath.shouldKeepCurrentToolForSoftBlock(0.35f, 1.0f, false, true, 0.5, 0.01));
        assertFalse(DigPlannerMath.shouldKeepCurrentToolForSoftBlock(0.08f, 1.0f, false, false, 0.5, 0.01));
        assertTrue(DigPlannerMath.shouldKeepCurrentToolForSoftBlock(0.35f, 1.0f, false, false, 0.5, 0.05));

        // Salted fallback probe order is always a valid permutation of {0,1,2,3} and varies across blocks/salts
        int[] p1 = DigPlannerMath.computeFallbackProbeOrder(10, 64, 10, 111L);
        int[] p2 = DigPlannerMath.computeFallbackProbeOrder(10, 64, 10, 111L);
        assertArrayEquals(p1, p2);
        boolean[] seen = new boolean[4];
        for (int v : p1) {
            assertTrue(v >= 0 && v < 4);
            seen[v] = true;
        }
        assertTrue(seen[0] && seen[1] && seen[2] && seen[3]);

        boolean foundDiff = false;
        for (int dx = 1; dx <= 8; dx++) {
            if (!java.util.Arrays.equals(p1, DigPlannerMath.computeFallbackProbeOrder(10 + dx, 64, 10, 111L))) {
                foundDiff = true;
                break;
            }
        }
        assertTrue(foundDiff, "Fallback quadrant probe order should vary across blocks");
    }

    @Test
    void handEyeDesyncOppositeKeyCrossoverPlantedCooldownAndSneakHysteresis() {
        java.util.Random rng = new java.util.Random(55L);
        assertEquals(0, DigPlannerMath.computeHandEyeDesyncTicks(rng, false, 0.5));
        int nonZeroDesync = 0;
        for (int i = 0; i < 200; i++) {
            int d = DigPlannerMath.computeHandEyeDesyncTicks(rng, true, 0.4);
            assertTrue(d >= 0 && d <= 2);
            if (d > 0) nonZeroDesync++;
        }
        assertTrue(nonZeroDesync > 25 && nonZeroDesync < 140);

        // Opposite-key crossover forces 1-tick neutral on reversing axis while preserving orthogonal axis
        DigPlannerMath.KeyTransition flipFB = DigPlannerMath.resolveOppositeKeyCrossover(
                true, false, true, false,
                false, true, true, false);
        assertTrue(flipFB.hadCrossover());
        assertFalse(flipFB.forward());
        assertFalse(flipFB.backward());
        assertTrue(flipFB.left(), "Non-reversing strafe axis should remain uninterrupted during W->S crossover");

        DigPlannerMath.KeyTransition normalMove = DigPlannerMath.resolveOppositeKeyCrossover(
                true, false, false, false,
                true, false, true, false);
        assertFalse(normalMove.hadCrossover());
        assertTrue(normalMove.forward() && normalMove.left());

        // Post-step planted cooldown keeps mining footwork calm on standard blocks, nimble on instamine
        int instaSum = 0;
        int stdSum = 0;
        for (int i = 0; i < 200; i++) {
            int ci = DigPlannerMath.samplePostStepPlantedCooldownTicks(rng, DigPlannerMath.BreakPace.INSTAMINE, 1.0, 0.0);
            int cs = DigPlannerMath.samplePostStepPlantedCooldownTicks(rng, DigPlannerMath.BreakPace.STANDARD, 1.0, 0.3);
            assertTrue(ci >= 0 && ci <= 1);
            assertTrue(cs >= 2 && cs <= 16);
            instaSum += ci;
            stdSum += cs;
        }
        assertTrue(stdSum > instaSum * 4);

        // Ledge sneak hysteresis latches sampled hold ticks and decays smoothly to 0
        int latched = DigPlannerMath.stepLedgeSneakHysteresis(true, 0, 4);
        assertEquals(4, latched);
        assertEquals(3, DigPlannerMath.stepLedgeSneakHysteresis(false, latched, 4));
        assertEquals(0, DigPlannerMath.stepLedgeSneakHysteresis(false, 1, 4));
        assertEquals(0, DigPlannerMath.stepLedgeSneakHysteresis(false, 0, 4));
    }

    @Test
    void markovLeadHesitationRelaxationDriftAndStreakLazyToolBehaveNaturally() {
        // Markov lead hesitation exhibits persistence (higher stay-paused prob than enter-pause prob)
        double roll = 0.25;
        assertTrue(DigPlannerMath.stepLeadHesitationState(true, 0.30, 0.2, roll),
                "Paused state should persist more readily than fresh pause entry");
        assertFalse(DigPlannerMath.stepLeadHesitationState(false, 0.30, 0.2, roll),
                "Active drifting state should resist entering pause at roll=0.25");

        // Wrist relaxation pitch drift stays strictly 0 on short holds (<18t) and gently ramps on long holds
        assertEquals(0.0, DigPlannerMath.computeMiningHoldRelaxationPitchStep(10, 0.5, 0.5), 1e-9);
        double sagFresh = DigPlannerMath.computeMiningHoldRelaxationPitchStep(45, 0.1, 1.0);
        double sagTired = DigPlannerMath.computeMiningHoldRelaxationPitchStep(45, 0.85, 1.0);
        assertTrue(sagFresh > 0.0 && sagTired > sagFresh && sagTired <= 0.018);

        // Streak-aware lazy tool continuity boosts willingness during active LMB sweep streaks
        boolean idleRoll = DigPlannerMath.shouldKeepCurrentToolForSoftBlock(
                0.30f, 1.0f, false, false, 0.2, false, 0, 0.40);
        boolean streakRoll = DigPlannerMath.shouldKeepCurrentToolForSoftBlock(
                0.30f, 1.0f, false, false, 0.2, true, 5, 0.40);
        assertFalse(idleRoll);
        assertTrue(streakRoll, "Active LMB streak should make isolated 1-block soft continuity more likely");

        // Signed hand-eye overlap spans [-1, +2] including parallel -1 eye-lead on tool swaps
        java.util.Random rng = new java.util.Random(4242L);
        assertEquals(0, DigPlannerMath.computeSignedHandEyeOverlapTicks(rng, false, 0.4));
        int leadCount = 0, zeroCount = 0, lagCount = 0;
        for (int i = 0; i < 400; i++) {
            int d = DigPlannerMath.computeSignedHandEyeOverlapTicks(rng, true, 0.25);
            assertTrue(d >= -1 && d <= 2);
            if (d == -1) leadCount++;
            else if (d == 0) zeroCount++;
            else lagCount++;
        }
        assertTrue(leadCount > 40 && zeroCount > 80 && lagCount > 60);
    }

    @Test
    void gazeAlignedFaceSelectionNaturalPullAndUnbiasedAnticipatoryOffsetsWork() {
        // Gaze alignment breaks 45-degree diagonal face ties naturally
        double alignedFace = DigPlannerMath.scoreDigFaceSelection(0.707, false, false, false, false, 1, 0.92, 0.0);
        double offGazeFace = DigPlannerMath.scoreDigFaceSelection(0.707, false, false, false, false, 1, 0.35, 0.0);
        assertTrue(alignedFace > offGazeFace + 0.10);

        double jA = DigPlannerMath.computeFaceTieBreakJitter(12, 64, -8, 2, 12345L);
        double jB = DigPlannerMath.computeFaceTieBreakJitter(12, 64, -8, 5, 12345L);
        assertTrue(Math.abs(jA) <= 0.08 && Math.abs(jB) <= 0.08 && jA != jB);

        // Dynamic natural block pull responds to eye distance and session center bias
        double closePull = DigPlannerMath.computeNaturalBlockPointPull(1.4, 0.85, 0.0);
        double farCenterPull = DigPlannerMath.computeNaturalBlockPointPull(4.0, 1.25, 0.0);
        assertTrue(closePull > farCenterPull && closePull <= 0.34 && farCenterPull >= 0.15);

        // Anticipatory offset order prioritizes active run/gaze direction (-Z) ahead of +X when mining -Z
        int[][] orderNegZ = DigPlannerMath.computeAnticipatoryOffsetOrder(0, -1, 0.0, -1.0, 5, 64, 5, 777L);
        assertEquals(6, orderNegZ.length);
        int idxNegZ = -1, idxPosX = -1;
        for (int i = 0; i < orderNegZ.length; i++) {
            if (orderNegZ[i][0] == 0 && orderNegZ[i][1] == 0 && orderNegZ[i][2] == -1) idxNegZ = i;
            if (orderNegZ[i][0] == 1 && orderNegZ[i][1] == 0 && orderNegZ[i][2] == 0) idxPosX = i;
        }
        assertTrue(idxNegZ >= 0 && idxPosX >= 0 && idxNegZ < idxPosX,
                "Mining along -Z should prioritize -Z neighbor before +X instead of hardcoded enum order");
    }

    @Test
    void diagonalOnsetSymmetricEarlyStopOuFocusDriftAndBoundaryGlancesWork() {
        // Fresh diagonal start staggers secondary key when roll < 0.38; non-idle or cardinal never staggers
        DigPlannerMath.DiagonalOnset staggered = DigPlannerMath.planDiagonalKeyOnset(
                false, false, false, false, true, false, true, false, true, 0.15);
        assertTrue(staggered.w() && !staggered.a() && staggered.delayedKey() == 3);
        DigPlannerMath.DiagonalOnset simultaneous = DigPlannerMath.planDiagonalKeyOnset(
                false, false, false, false, true, false, true, false, true, 0.75);
        assertTrue(simultaneous.w() && simultaneous.a() && simultaneous.delayedKey() == 0);
        DigPlannerMath.DiagonalOnset alreadyMoving = DigPlannerMath.planDiagonalKeyOnset(
                true, false, false, false, true, false, true, false, true, 0.10);
        assertTrue(alreadyMoving.w() && alreadyMoving.a() && alreadyMoving.delayedKey() == 0);

        // Symmetric early stop covers W approach, S backpedal, and A/D strafe overshoot
        assertTrue(DigPlannerMath.shouldStopDigMoveEarly(true, false, false, false, 1.05, 0.0, 1.15, 1.9));
        assertTrue(DigPlannerMath.shouldStopDigMoveEarly(false, true, false, false, 2.05, 0.0, 1.15, 1.9));
        assertTrue(DigPlannerMath.shouldStopDigMoveEarly(false, false, false, true, 2.2, -0.35, 1.15, 1.9));
        assertFalse(DigPlannerMath.shouldStopDigMoveEarly(false, false, false, true, 2.2, +0.45, 1.15, 1.9));

        // OU focus drift moves smoothly toward target rather than jumping instantly
        double drifted = DigPlannerMath.stepFocusEpochDrift(2.4, 3.6, 0.14, 0.0, 0.0, 1.85, 3.85);
        assertTrue(drifted > 2.50 && drifted < 2.70, "Expected gradual OU step toward 3.6, got " + drifted);

        // Ambient glances increase at cognitive boundaries, tough blocks, and fatigue, and drop mid-burst
        double midBurstFresh = DigPlannerMath.computeAmbientGlanceProbability(0.05, 1.0, false, false, true);
        double boundaryTiredTough = DigPlannerMath.computeAmbientGlanceProbability(0.75, 1.15, true, true, false);
        assertTrue(boundaryTiredTough > midBurstFresh * 3.0);
        assertTrue(midBurstFresh >= 0.003 && boundaryTiredTough <= 0.055);
    }

    @Test
    void biometricCouplingOutOfFovEyeBiasAndHumanMicroMistakesWorkCleanly() {
        // Biometric diagonal stagger increases with fatigue and volatility
        double freshStagger = DigPlannerMath.computeDiagonalStaggerProb(0.38, 0.05, 0.85);
        double tiredStagger = DigPlannerMath.computeDiagonalStaggerProb(0.38, 0.85, 1.35);
        assertTrue(tiredStagger > freshStagger && freshStagger >= 0.18 && tiredStagger <= 0.72);
        DigPlannerMath.DiagonalOnset highStagger = DigPlannerMath.planDiagonalKeyOnset(
                false, false, false, false, true, false, false, true, true, 0.60, 0.50);
        assertEquals(4, highStagger.delayedKey());

        // Break-time estimation noise scales with fatigue/volatility; adaptive EMA responds faster to big shifts
        double freshSigma = DigPlannerMath.computeBreakEstBiasSigma(0.05, 0.85);
        double tiredSigma = DigPlannerMath.computeBreakEstBiasSigma(0.85, 1.35);
        assertTrue(tiredSigma > freshSigma && freshSigma >= 0.75 && tiredSigma <= 1.65);

        float emaSmallShift = DigPlannerMath.updateExpectedDestroyProgress(0.10f, 0.12f, 0.1);
        float emaBigShift = DigPlannerMath.updateExpectedDestroyProgress(0.10f, 0.50f, 0.1);
        double alphaSmall = (emaSmallShift - 0.10f) / 0.02f;
        double alphaBig = (emaBigShift - 0.10f) / 0.40f;
        assertTrue(alphaBig > alphaSmall, "Large material shifts should adapt remembered hardness faster");
        assertTrue(DigPlannerMath.isUnexpectedSoftBreak(0.10f, 0.25f, 0.2));
        assertFalse(DigPlannerMath.isUnexpectedSoftBreak(0.10f, 0.15f, 0.2));

        // Out-of-FOV reaction delay stays strictly 0 inside peripheral FOV and activates behind the player
        assertEquals(0, DigPlannerMath.computeOutOfFovReactionDelayTicks(0.5, 0.8, 0.4, 0.01));
        assertEquals(0, DigPlannerMath.computeOutOfFovReactionDelayTicks(-0.05, 0.8, 0.4, 0.01));
        int behindDelay = DigPlannerMath.computeOutOfFovReactionDelayTicks(-0.92, 0.6, 0.5, 0.05);
        assertTrue(behindDelay >= 1 && behindDelay <= 3);
        assertEquals(1.0, DigPlannerMath.computeOutOfFovEndpointScatterScale(85.0), 1e-9);
        assertTrue(DigPlannerMath.computeOutOfFovEndpointScatterScale(175.0) > 1.40);

        // Eye-height face bias pulls slightly upward on low blocks and downward on overhead blocks
        double lowBlockBias = DigPlannerMath.computeEyeElevationFaceBias(65.62, 64.5, 2.0);
        double highBlockBias = DigPlannerMath.computeEyeElevationFaceBias(65.62, 67.5, 2.0);
        assertTrue(lowBlockBias > 0.15 && lowBlockBias <= 0.55);
        assertTrue(highBlockBias < -0.15 && highBlockBias >= -0.55);

        // Dynamic aim readiness tightens for far/thin blocks and relaxes for close full cubes
        float closeTol = DigPlannerMath.computeDynamicAimReadyTolDeg(1.4, 0.46, false);
        float farThinTol = DigPlannerMath.computeDynamicAimReadyTolDeg(4.0, 0.22, false);
        float closeCarryTol = DigPlannerMath.computeDynamicAimReadyTolDeg(1.4, 0.46, true);
        assertTrue(closeTol > farThinTol && farThinTol >= 2.3f && closeCarryTol <= 5.2f);

        // Wrong-tool realization lag and premature slow-block lift
        int realizeLowRoll = DigPlannerMath.computeWrongToolRealizationTicks(true, 0.5, 1.1, 0.01);
        int realizeHighRoll = DigPlannerMath.computeWrongToolRealizationTicks(true, 0.5, 1.1, 0.80);
        assertTrue(realizeLowRoll >= 1 && realizeLowRoll <= 3);
        assertEquals(0, realizeHighRoll);

        assertFalse(DigPlannerMath.shouldPrematurelyLiftSlowBlock(DigPlannerMath.BreakPace.FAST, 0.95, 0.85, 0.5, 0.001));
        assertFalse(DigPlannerMath.shouldPrematurelyLiftSlowBlock(DigPlannerMath.BreakPace.SLOW, 0.80, 0.85, 0.5, 0.001));
        assertTrue(DigPlannerMath.shouldPrematurelyLiftSlowBlock(DigPlannerMath.BreakPace.SLOW, 0.93, 0.88, 0.5, 0.005));

        // Boundary-aligned micro-breaks defer mid-column up to 2 blocks, never at boundaries
        assertTrue(DigPlannerMath.shouldDeferMicroBreakForBoundary(0, false, 0.30));
        assertFalse(DigPlannerMath.shouldDeferMicroBreakForBoundary(0, true, 0.01));
        assertFalse(DigPlannerMath.shouldDeferMicroBreakForBoundary(2, false, 0.01));

        // Post-rest wake-up warm-up ramp decays monotonically back to 1.0 over 5 blocks
        assertEquals(1.0, DigPlannerMath.computePostRestWarmupMultiplier(0, 40), 1e-9);
        double w0 = DigPlannerMath.computePostRestWarmupMultiplier(0, 1200);
        double w2 = DigPlannerMath.computePostRestWarmupMultiplier(2, 1200);
        double w5 = DigPlannerMath.computePostRestWarmupMultiplier(5, 1200);
        assertTrue(w0 > 1.30 && w2 > 1.05 && w0 > w2 && w5 == 1.0);

        // Distance-coupled stillness offset is slightly negative close up and positive further back
        assertTrue(DigPlannerMath.computeDistanceStillnessOffset(1.3) < 0.0);
        assertTrue(DigPlannerMath.computeDistanceStillnessOffset(3.8) > 0.0);
    }

    @Test
    void anticipatoryLeadSpeedMousePadLiftDiagonalReleaseWaterHysteresisAndLogisticsWorkCleanly() {
        // Dynamic anticipatory lead step scales with angular distance, buildSpeed, handedness, and smoothness
        assertEquals(0.0, DigPlannerMath.computeAnticipatoryLeadStepDeg(0.0, 1.0, 30.0, 0.6, 0.8, 1.0, 1.0), 1e-9);
        assertEquals(0.0, DigPlannerMath.computeAnticipatoryLeadStepDeg(0.8, 0.0, 30.0, 0.6, 0.8, 1.0, 1.0), 1e-9);
        double shortSlow = DigPlannerMath.computeAnticipatoryLeadStepDeg(0.6, 0.9, 6.0, 0.30, 0.95, 0.94, 1.15);
        double wideFast = DigPlannerMath.computeAnticipatoryLeadStepDeg(0.6, 0.9, 45.0, 0.90, 0.45, 1.08, 0.90);
        assertTrue(shortSlow > 0.15 && wideFast > shortSlow * 1.4 && wideFast <= 2.35);

        // Mouse-pad lift hesitation stays strictly 0 below 175 deg and activates on large unidirectional sweeps
        assertEquals(0, DigPlannerMath.computeMousePadLiftPauseTicks(160.0, 0.8, 0.01));
        int liftLowRoll = DigPlannerMath.computeMousePadLiftPauseTicks(285.0, 0.5, 0.02);
        int liftHighRoll = DigPlannerMath.computeMousePadLiftPauseTicks(285.0, 0.5, 0.95);
        assertTrue(liftLowRoll >= 1 && liftLowRoll <= 2);
        assertEquals(0, liftHighRoll);

        // Asymmetric 1-2t diagonal release: cardinal never staggers, diagonal respects middle-finger preference & 2t tail
        assertEquals(DigPlannerMath.DiagonalRelease.IMMEDIATE,
                DigPlannerMath.planDiagonalKeyRelease(true, false, false, false, 0.60, 0.3, 0.01, 0.2, 0.05));
        DigPlannerMath.DiagonalRelease keepLong2t = DigPlannerMath.planDiagonalKeyRelease(
                true, false, true, false, 0.50, 0.5, 0.10, 0.30, 0.05);
        assertTrue(keepLong2t.keepW() && !keepLong2t.keepA() && keepLong2t.holdTicks() == 2);
        DigPlannerMath.DiagonalRelease keepLat1t = DigPlannerMath.planDiagonalKeyRelease(
                true, false, false, true, 0.50, 0.1, 0.10, 0.80, 0.70);
        assertTrue(!keepLat1t.keepW() && keepLat1t.keepD() && keepLat1t.holdTicks() == 1);

        // Water-treading hysteresis prevents 1-tick Spacebar fluttering around bobTarget
        DigPlannerMath.WaterTreadDecision pressLow = DigPlannerMath.stepWaterTreadHysteresis(
                false, 0.08, 0.22, false, 0, 3);
        assertTrue(pressLow.jumpDown() && pressLow.nextHoldTicks() == 3);
        // Crossing slightly above bobTarget while holdTicksRemaining > 0 must NOT release immediately
        DigPlannerMath.WaterTreadDecision holdPress = DigPlannerMath.stepWaterTreadHysteresis(
                false, 0.36, 0.22, true, 2, 3);
        assertTrue(holdPress.jumpDown() && holdPress.nextHoldTicks() == 1);
        // Inside neutral deadband [0.13, 0.33] with hold=0 keeps current state without chattering
        DigPlannerMath.WaterTreadDecision deadbandStayDown = DigPlannerMath.stepWaterTreadHysteresis(
                false, 0.25, 0.22, true, 0, 3);
        assertTrue(deadbandStayDown.jumpDown());
        DigPlannerMath.WaterTreadDecision releaseHigh = DigPlannerMath.stepWaterTreadHysteresis(
                false, 0.36, 0.22, true, 0, 4);
        assertFalse(releaseHigh.jumpDown());
        assertEquals(4, releaseHigh.nextHoldTicks());
        // Underwater always presses Space
        DigPlannerMath.WaterTreadDecision underWater = DigPlannerMath.stepWaterTreadHysteresis(
                true, 0.50, 0.22, false, 3, 3);
        assertTrue(underWater.jumpDown());

        // Stochastic stray adoption dwell, organic bag-dump slot threshold, and per-walk handoff thresholds
        assertEquals(2, DigPlannerMath.computeStrayAdoptionMinTicks(1, 0.4, 0.10));
        assertEquals(1, DigPlannerMath.computeStrayAdoptionMinTicks(1, 0.4, 0.85));
        assertEquals(3, DigPlannerMath.computeStrayAdoptionMinTicks(2, 0.6, 0.10));
        assertEquals(2, DigPlannerMath.computeStrayAdoptionMinTicks(2, 0.6, 0.85));

        java.util.Random rng = new java.util.Random(909L);
        boolean[] seenSlots = new boolean[5];
        for (int i = 0; i < 200; i++) {
            int thr = DigPlannerMath.sampleBagDumpFreeSlotThreshold(rng, 0.3);
            assertTrue(thr >= 1 && thr <= 4);
            seenSlots[thr] = true;
            DigPlannerMath.WalkHandoffThresholds wh = DigPlannerMath.sampleWalkHandoffThresholds(rng, 0.3);
            assertTrue(wh.nearGoalDist() >= 1.22 && wh.nearGoalDist() <= 1.88);
            assertTrue(wh.enRouteMinDist() >= 3.10 && wh.enRouteMinDist() <= 4.15);
            assertTrue(wh.prepToolDist() >= 1.95 && wh.prepToolDist() <= 3.15);
            assertTrue(wh.preAimDist() >= 0.48 && wh.preAimDist() <= 0.92);
        }
        assertTrue(seenSlots[1] && seenSlots[2] && seenSlots[3] && seenSlots[4],
                "Bag dump threshold should span 1..4 free slots organically across bouts");
    }

    @Test
    void serverRejectBackoffEscalatesMonotonicallyAndStaysBounded() {
        int s1Low = DigPlannerMath.computeServerRejectBackoffTicks(1, 0.0, 0.0);
        int s1High = DigPlannerMath.computeServerRejectBackoffTicks(1, 1.0, 1.0);
        int s2Low = DigPlannerMath.computeServerRejectBackoffTicks(2, 0.0, 0.0);
        int s2High = DigPlannerMath.computeServerRejectBackoffTicks(2, 1.0, 1.0);
        int s3Low = DigPlannerMath.computeServerRejectBackoffTicks(3, 0.0, 0.0);
        int s3High = DigPlannerMath.computeServerRejectBackoffTicks(5, 1.0, 1.0);

        assertTrue(s1Low >= 8 && s1High <= 16);
        assertTrue(s2Low >= 28 && s2High <= 56);
        assertTrue(s3Low >= 75 && s3High <= 150);
        assertTrue(s1High < s2Low && s2High < s3Low,
                "Backoff tiers should strictly escalate across consecutive rejections");
    }

    @Test
    void adjacentSwapPreDelayVariesNaturallyWithSlotAndFatigue() {
        java.util.Random rng = new java.util.Random(314L);
        boolean[] seenNear = new boolean[3];
        int nearFreshSum = 0;
        int farFatiguedSum = 0;
        for (int i = 0; i < 400; i++) {
            double r = rng.nextDouble();
            int nearFresh = DigPlannerMath.sampleAdjacentSwapPreDelayTicks(1, 0.0, r);
            int farFatigued = DigPlannerMath.sampleAdjacentSwapPreDelayTicks(7, 0.85, r);
            assertTrue(nearFresh >= 0 && nearFresh <= 2);
            assertTrue(farFatigued >= 0 && farFatigued <= 2);
            seenNear[nearFresh] = true;
            nearFreshSum += nearFresh;
            farFatiguedSum += farFatigued;
        }
        assertTrue(seenNear[0] && seenNear[1] && seenNear[2],
                "Adjacent hotbar swaps should span 0..2 ticks instead of firing deterministically at 0");
        assertTrue(farFatiguedSum > nearFreshSum,
                "Far hotbar keys under fatigue should average longer adjacent swap pre-delays");
    }
}
