package com.sleek.human.core;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class LookTrajectoryMathTest {

    @Test
    void wrapDegreesHandlesSeamBoundaryAccurately() {
        assertEquals(-179.5, LookTrajectoryMath.wrapDegreesDouble(180.5), 1e-9);
        assertEquals(179.5, LookTrajectoryMath.wrapDegreesDouble(-180.5), 1e-9);
        assertEquals(-180.0, LookTrajectoryMath.wrapDegreesDouble(180.0), 1e-9);
        assertEquals(0.0, LookTrajectoryMath.wrapDegreesDouble(720.0), 1e-9);
    }

    @Test
    void vanillaSensitivityGcdMatchesMinecraftFormula() {
        double sens = 0.5;
        double f = sens * 0.6 + 0.2;
        double expectedFactor = f * f * f * 8.0;
        assertEquals(expectedFactor, LookTrajectoryMath.vanillaSensitivityFactor(sens), 1e-9);
        assertEquals((float) (expectedFactor * 0.15), LookTrajectoryMath.mouseGcd(sens), 1e-7f);
    }

    @Test
    void powerLawOvershootReducesDampingForLargerFlicks() {
        double zetaSmall = LookTrajectoryMath.overshootToDampingRatio(8.0, 0.06, 1.20, 0.64);
        double zetaMid = LookTrajectoryMath.overshootToDampingRatio(15.0, 0.06, 1.20, 0.64);
        double zetaLarge = LookTrajectoryMath.overshootToDampingRatio(60.0, 0.06, 1.20, 0.64);
        assertEquals(0.64, zetaSmall, 1e-9);
        assertTrue(zetaLarge < zetaMid, "Larger flicks under power-law growth > 1 should yield lower damping ratio (more overshoot)");
        assertTrue(zetaLarge > 0.2 && zetaMid < 1.0);
    }

    @Test
    void rk4UnderdampedSpringOvershootsAndConvergesCleanly() {
        double goalY = 30.0;
        double goalP = -10.0;
        double zeta = LookTrajectoryMath.overshootToDampingRatio(Math.hypot(goalY, goalP), 0.06, 1.20, 0.64);
        double omega = 0.52;
        LookTrajectoryMath.SpringState2D state = new LookTrajectoryMath.SpringState2D(0.0, 0.0, 0.0, 0.0);

        double maxY = Double.NEGATIVE_INFINITY;
        for (int tick = 0; tick < 60; tick++) {
            LookTrajectoryMath.stepSpring2D(state, goalY, goalP, zeta, omega);
            if (state.y > maxY) maxY = state.y;
        }
        assertTrue(maxY > goalY + 0.5, "Underdamped spring should overshoot target slightly, maxY=" + maxY);
        assertEquals(goalY, state.y, 0.05, "Spring must converge cleanly to yaw goal");
        assertEquals(goalP, state.p, 0.05, "Spring must converge cleanly to pitch goal");
    }

    @Test
    void quantizeDeltaCountsRespectsSpeedCeilingAndPitchBounds() {
        Random rng = new Random(77L);
        double degPerCount = LookTrajectoryMath.mouseGcd(0.5);

        LookTrajectoryMath.QuantizedStep capped = LookTrajectoryMath.quantizeDeltaCounts(
                90.0, 0.0, degPerCount, 15.0, 0.0, 0.0, rng);
        double actualStepDeg = Math.hypot(capped.countsX() * degPerCount, capped.countsY() * degPerCount);
        assertTrue(actualStepDeg <= 15.0 + degPerCount * 1.5,
                "Quantized step exceeded speed ceiling: " + actualStepDeg);

        LookTrajectoryMath.QuantizedStep pitchHigh = LookTrajectoryMath.quantizeDeltaCounts(
                0.0, 12.0, degPerCount, 20.0, 0.0, 88.0, rng);
        assertTrue(88.0 + pitchHigh.countsY() * degPerCount <= 90.0 + 1e-9);

        LookTrajectoryMath.QuantizedStep pitchLow = LookTrajectoryMath.quantizeDeltaCounts(
                0.0, -12.0, degPerCount, 20.0, 0.0, -88.0, rng);
        assertTrue(-88.0 + pitchLow.countsY() * degPerCount >= -90.0 - 1e-9);
    }

    @Test
    void extremeFlickOvershootStaysBelowNaturalCeiling() {
        double angularDist = 180.0;
        double zeta = LookTrajectoryMath.overshootToDampingRatio(angularDist, 0.095, 1.45, 0.64);
        double mp = Math.exp(-Math.PI * zeta / Math.sqrt(1.0 - zeta * zeta));
        double peakOvershootDeg = mp * angularDist;
        assertTrue(peakOvershootDeg < LookTrajectoryMath.MAX_NATURAL_OVERSHOOT_DEG,
                "Expected 180 deg worst-case overshoot < 18 deg, got " + peakOvershootDeg);
        assertTrue(peakOvershootDeg > 10.0,
                "Expected large flick to still exhibit natural overshoot, got " + peakOvershootDeg);
    }

    @Test
    void accumulateTickCountsMagNeverCancelsOnSignFlip() {
        double mag = 0.0;
        mag = LookTrajectoryMath.accumulateTickCountsMag(mag, 10L, 0L);
        mag = LookTrajectoryMath.accumulateTickCountsMag(mag, -10L, 0L);
        assertEquals(20.0, mag, 1e-9);
        mag = LookTrajectoryMath.accumulateTickCountsMag(mag, 3L, 4L);
        assertEquals(25.0, mag, 1e-9);
    }

    @Test
    void clampTowardPendingRespectsSignAndMagnitude() {
        assertEquals(3L, LookTrajectoryMath.clampTowardPending(5L, 3L));
        assertEquals(0L, LookTrajectoryMath.clampTowardPending(-2L, 3L));
        assertEquals(-3L, LookTrajectoryMath.clampTowardPending(-5L, -3L));
        assertEquals(0L, LookTrajectoryMath.clampTowardPending(2L, -3L));
        assertEquals(0L, LookTrajectoryMath.clampTowardPending(4L, 0L));
    }

    @Test
    void verticalSweepReceivesSymmetricOrthogonalXNudge() {
        Random rng = new Random(123L);
        double degPerCount = LookTrajectoryMath.mouseGcd(0.5);
        int nudged = 0;
        for (int i = 0; i < 400; i++) {
            LookTrajectoryMath.QuantizedStep step = LookTrajectoryMath.quantizeDeltaCounts(
                    0.0, 10.0 * degPerCount, degPerCount, 20.0, 0.0, 0.0, 0.35, rng);
            if (Math.abs(step.countsX()) == 1L) {
                nudged++;
            } else {
                assertEquals(0L, step.countsX());
            }
        }
        assertTrue(nudged > 90 && nudged < 190,
                "Expected ~35% of pure vertical sweeps to include ±1 X nudge, got " + nudged);
    }

    @Test
    void bowEnvelopeIsContinuousAcrossCorrectiveTransition() {
        double endPrimary = LookTrajectoryMath.computeBowEnvelope(false, 0.98, 1.0, 0.0, 1.0);
        double startCorrective = LookTrajectoryMath.computeBowEnvelope(true, 0.98, 3.5, endPrimary, 3.5);
        assertEquals(endPrimary, startCorrective, 1e-9,
                "Bow envelope must not jump instantaneously when entering corrective phase");
        double midCorrective = LookTrajectoryMath.computeBowEnvelope(true, 1.0, 1.75, endPrimary, 3.5);
        double endCorrective = LookTrajectoryMath.computeBowEnvelope(true, 1.0, 0.0, endPrimary, 3.5);
        assertTrue(midCorrective <= startCorrective && midCorrective >= 0.0);
        assertEquals(0.0, endCorrective, 1e-9);
    }

    @Test
    void bowProgressStartsAndEndsAtZeroWithoutTanhStep() {
        double pStart = LookTrajectoryMath.computeBowProgress(30.0, 30.0);
        double pBeyond = LookTrajectoryMath.computeBowProgress(40.0, 30.0);
        double pMid = LookTrajectoryMath.computeBowProgress(15.0, 30.0);
        double pEnd = LookTrajectoryMath.computeBowProgress(0.0, 30.0);
        assertEquals(0.0, pStart, 1e-9);
        assertEquals(0.0, pBeyond, 1e-9);
        assertEquals(0.5, pMid, 1e-9);
        assertEquals(1.0, pEnd, 1e-9);
        assertEquals(0.0, LookTrajectoryMath.computeBowEnvelope(false, pStart, 30.0, 0.0, 1.0), 1e-9);
        assertEquals(1.0, LookTrajectoryMath.computeBowEnvelope(false, pMid, 15.0, 0.0, 1.0), 1e-9);
        assertEquals(0.0, LookTrajectoryMath.computeBowEnvelope(false, pEnd, 0.0, 0.0, 1.0), 1e-9);
    }

    @Test
    void orthogonalNudgeRespectsWristBowBias() {
        double degPerCount = LookTrajectoryMath.mouseGcd(0.5);
        int posCountPositiveBias = 0;
        int posCountNegativeBias = 0;
        Random rngPos = new Random(555L);
        Random rngNeg = new Random(555L);
        for (int i = 0; i < 600; i++) {
            LookTrajectoryMath.QuantizedStep sp = LookTrajectoryMath.quantizeDeltaCounts(
                    10.0 * degPerCount, 0.0, degPerCount, 20.0, 0.0, 0.0, 0.50, +0.8, rngPos);
            LookTrajectoryMath.QuantizedStep sn = LookTrajectoryMath.quantizeDeltaCounts(
                    10.0 * degPerCount, 0.0, degPerCount, 20.0, 0.0, 0.0, 0.50, -0.8, rngNeg);
            if (sp.countsY() > 0L) posCountPositiveBias++;
            if (sn.countsY() > 0L) posCountNegativeBias++;
        }
        assertTrue(posCountPositiveBias > posCountNegativeBias + 120,
                "Positive orthoNudgeBias should skew +1 nudges higher: pos=" + posCountPositiveBias
                        + ", neg=" + posCountNegativeBias);
    }

    @Test
    void singleCountReleaseReadyClampsPhaseAndGatesProgress() {
        assertFalse(LookTrajectoryMath.isSingleCountReleaseReady(0.20, 0.50));
        assertTrue(LookTrajectoryMath.isSingleCountReleaseReady(0.50, 0.50));
        assertTrue(LookTrajectoryMath.isSingleCountReleaseReady(0.85, 0.50));

        // Phase below 0.05 clamps up to 0.05
        assertFalse(LookTrajectoryMath.isSingleCountReleaseReady(0.04, 0.0));
        assertTrue(LookTrajectoryMath.isSingleCountReleaseReady(0.05, 0.0));

        // Phase above 0.95 clamps down to 0.95
        assertFalse(LookTrajectoryMath.isSingleCountReleaseReady(0.94, 1.2));
        assertTrue(LookTrajectoryMath.isSingleCountReleaseReady(0.95, 1.2));
    }

    @Test
    void verticalAimToleranceIgnoresPolarYawSingularity() {
        // Looking nearly straight down (89 deg), opposite yaws are only ~2 deg apart in 3D space
        float angleDeg = LookTrajectoryMath.angularErrorDegrees(0.0f, 89.0f, 180.0f, 89.0f);
        assertEquals(2.0f, angleDeg, 0.05f);
        assertTrue(LookTrajectoryMath.isWithinAimTolerance(0.0f, 89.0f, 180.0f, 89.0f, 5.0f, 7.5f),
                "Opposite yaw at 89 deg pitch is only 2 deg apart and should pass vertical aim check");
        // Horizon aiming still enforces strict yaw tolerance
        assertFalse(LookTrajectoryMath.isWithinAimTolerance(0.0f, 0.0f, 12.0f, 0.0f, 5.0f, 7.5f));
        assertTrue(LookTrajectoryMath.isWithinAimTolerance(0.0f, 0.0f, 3.0f, 2.0f, 5.0f, 7.5f));
    }

    @Test
    void minJerkPositionIsMonotonicFiniteTimeAndRespectsSkew() {
        assertEquals(0.0, LookTrajectoryMath.minJerkPosition(0.0, 0.90), 1e-9);
        assertEquals(1.0, LookTrajectoryMath.minJerkPosition(1.0, 0.90), 1e-9);
        double prev = 0.0;
        for (int i = 1; i <= 20; i++) {
            double p = LookTrajectoryMath.minJerkPosition(i / 20.0, 0.88);
            assertTrue(p >= prev, "Minimum-jerk curve must be monotonically non-decreasing");
            prev = p;
        }
        // Skew < 1 shifts progress earlier so at tau=0.5 we are past 0.50
        assertTrue(LookTrajectoryMath.minJerkPosition(0.5, 0.82) > 0.55);
        assertEquals(0.5, LookTrajectoryMath.minJerkPosition(0.5, 1.0), 1e-9);
    }

    @Test
    void hermiteQuinticProducesBellVelocityWithoutExponentialTail() {
        double target = 24.0;
        double dur = 8.0;
        double skew = 0.88;
        double[] deltas = new double[8];
        double prev = 0.0;
        int peakIdx = -1;
        double peakDelta = -1.0;
        for (int t = 1; t <= 8; t++) {
            double pos = LookTrajectoryMath.hermiteQuinticPosition(t / dur, skew, 0.0, target, 0.0, dur);
            deltas[t - 1] = pos - prev;
            if (deltas[t - 1] > peakDelta) {
                peakDelta = deltas[t - 1];
                peakIdx = t;
            }
            prev = pos;
        }
        // Must land cleanly at exact target in finite time with zero terminal velocity
        assertEquals(target, prev, 1e-9);
        assertEquals(0.0, LookTrajectoryMath.hermiteQuinticVelocity(1.0, skew, 0.0, target, 0.0, dur), 1e-9);
        // Bell curve: peak occurs in mid-arc (ticks 3..5), NOT on tick 1
        assertTrue(peakIdx >= 3 && peakIdx <= 5, "Expected bell peak at tick 3..5, got tick " + peakIdx);
        assertTrue(deltas[0] < peakDelta * 0.45, "Tick 1 must ramp gently without acceleration cliff");
        assertTrue(deltas[7] < peakDelta * 0.35, "Final tick must decelerate cleanly to rest");
    }

    @Test
    void hermiteQuinticCarriesLiveVelocityAndArrivesAtZeroRest() {
        double pos1WithCarry = LookTrajectoryMath.hermiteQuinticPosition(1.0 / 6.0, 0.90, 0.0, 18.0, 2.5, 6.0);
        double pos1FromRest = LookTrajectoryMath.hermiteQuinticPosition(1.0 / 6.0, 0.90, 0.0, 18.0, 0.0, 6.0);
        assertTrue(pos1WithCarry > pos1FromRest + 0.5,
                "Positive initial velocity carry should smoothly advance tick-1 progress");
        assertEquals(18.0, LookTrajectoryMath.hermiteQuinticPosition(1.0, 0.90, 0.0, 18.0, 2.5, 6.0), 1e-9);
        assertEquals(0.0, LookTrajectoryMath.hermiteQuinticVelocity(1.0, 0.90, 0.0, 18.0, 2.5, 6.0), 1e-9);
    }

    @Test
    void obliqueAxisDesyncCurvesDiagonalSweepsWithoutAffectingCardinalMoves() {
        // Purely horizontal or vertical moves produce zero desync
        LookTrajectoryMath.ObliqueAxisDesync cardinalH =
                LookTrajectoryMath.computeObliqueAxisDesync(24.0, 0.4, 0.8, 0.7, 0.6);
        assertEquals(LookTrajectoryMath.ObliqueAxisDesync.NONE, cardinalH);
        LookTrajectoryMath.ObliqueAxisDesync cardinalV =
                LookTrajectoryMath.computeObliqueAxisDesync(0.3, 18.0, -0.8, -0.7, -0.6);
        assertEquals(LookTrajectoryMath.ObliqueAxisDesync.NONE, cardinalV);

        // Oblique diagonal sweep produces bounded onset lag, reciprocal duration skew, and non-equal mid-arc tau
        LookTrajectoryMath.ObliqueAxisDesync oblique =
                LookTrajectoryMath.computeObliqueAxisDesync(20.0, 18.0, 0.75, 0.80, -0.65);
        assertTrue(oblique.yawLagTicks() > 0.15 && oblique.yawLagTicks() <= 0.45);
        assertEquals(0.0, oblique.pitchLagTicks(), 1e-9);
        assertTrue(oblique.yawDurScale() > 1.0 && oblique.pitchDurScale() < 1.0);
        assertEquals(2.0, oblique.yawDurScale() + oblique.pitchDurScale(), 1e-9);
        assertTrue(oblique.pitchSkewOffset() < 0.0);

        double yawTauMid = LookTrajectoryMath.computeAxisProgress(3.0, 6.0, oblique.yawLagTicks(), oblique.yawDurScale());
        double pitchTauMid = LookTrajectoryMath.computeAxisProgress(3.0, 6.0, oblique.pitchLagTicks(), oblique.pitchDurScale());
        assertTrue(pitchTauMid > yawTauMid + 0.05,
                "Pitch should lead yaw at mid-sweep when yaw has onset lag and longer duration scale");

        // Both axes must complete cleanly and report complete only after the slower/lagging axis finishes
        assertFalse(LookTrajectoryMath.isObliqueSweepComplete(6.0, 6.0, oblique));
        assertTrue(LookTrajectoryMath.isObliqueSweepComplete(8.0, 6.0, oblique));
    }

    @Test
    void subTickReleasePhaseCurvatureAndParallaxTrackingBehaveSmoothly() {
        // Beta-mapped single-count release phase stays bounded in [0.12, 0.86]
        assertEquals(0.12, LookTrajectoryMath.sampleSingleCountReleasePhase(0.0), 1e-9);
        assertEquals(0.86, LookTrajectoryMath.sampleSingleCountReleasePhase(1.0), 1e-9);
        assertEquals(0.49, LookTrajectoryMath.sampleSingleCountReleasePhase(0.5), 1e-9);
        assertEquals(0.49, LookTrajectoryMath.sampleSingleCountReleasePhase(Double.NaN), 1e-9);

        // Sub-tick curvature: zero slope stays flat 1.0; positive slope ramps up; negative slope tapers down
        assertEquals(1.0, LookTrajectoryMath.computeSubTickCurvatureWeight(0.2, 0.0), 1e-9);
        double accelEarly = LookTrajectoryMath.computeSubTickCurvatureWeight(0.15, +0.9);
        double accelLate = LookTrajectoryMath.computeSubTickCurvatureWeight(0.85, +0.9);
        double decelEarly = LookTrajectoryMath.computeSubTickCurvatureWeight(0.15, -0.9);
        double decelLate = LookTrajectoryMath.computeSubTickCurvatureWeight(0.85, -0.9);
        assertTrue(accelLate > accelEarly && accelEarly >= 0.76 && accelLate <= 1.28);
        assertTrue(decelEarly > decelLate && decelLate >= 0.76 && decelEarly <= 1.28);
        assertEquals(1.0, 0.5 * (accelEarly + accelLate), 1e-9,
                "Symmetric progress samples should preserve average rate = 1.0");

        // Parallax counter-tracking: strictly zero inside deadzone, smooth progressive step outside, capped cleanly
        LookTrajectoryMath.ParallaxStep inside =
                LookTrajectoryMath.computeParallaxTrackingStep(0.4, 0.3, 0.85, 4.0, 0.32, 2.8);
        assertEquals(LookTrajectoryMath.ParallaxStep.ZERO, inside);

        LookTrajectoryMath.ParallaxStep gentle =
                LookTrajectoryMath.computeParallaxTrackingStep(1.6, 0.0, 0.85, 4.0, 0.32, 2.8);
        LookTrajectoryMath.ParallaxStep larger =
                LookTrajectoryMath.computeParallaxTrackingStep(3.6, 0.0, 0.85, 4.0, 0.32, 2.8);
        assertTrue(gentle.stepYawDeg() > 0.0 && gentle.stepYawDeg() < 0.45,
                "Small excess past deadzone should produce gentle micro-tracking, got " + gentle.stepYawDeg());
        assertTrue(larger.stepYawDeg() > gentle.stepYawDeg() * 2.5 && larger.stepYawDeg() <= 2.8);
        assertEquals(0.0, larger.stepPitchDeg(), 1e-9);

        LookTrajectoryMath.ParallaxStep capped =
                LookTrajectoryMath.computeParallaxTrackingStep(30.0, 40.0, 0.85, 4.0, 0.50, 2.4);
        assertEquals(2.4, Math.hypot(capped.stepYawDeg(), capped.stepPitchDeg()), 1e-6);
    }

    @Test
    void twoPhaseOvershootAxisIsC1ContinuousAcrossSplitAndDesyncedAxes() {
        double split = 0.72;
        double peak = 26.4;
        double goal = 24.0;
        double dur = 8.0;

        LookTrajectoryMath.OvershootAxisSample start =
                LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(0.0, split, 0.88, peak, goal, 1.2, dur);
        assertEquals(0.0, start.position(), 1e-9);
        assertFalse(start.inCorrectivePhase());

        LookTrajectoryMath.OvershootAxisSample justBefore =
                LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(split - 1e-5, split, 0.88, peak, goal, 1.2, dur);
        LookTrajectoryMath.OvershootAxisSample atSplit =
                LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(split, split, 0.88, peak, goal, 1.2, dur);
        LookTrajectoryMath.OvershootAxisSample justAfter =
                LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(split + 1e-5, split, 0.88, peak, goal, 1.2, dur);
        assertEquals(peak, atSplit.position(), 1e-9);
        assertEquals(0.0, atSplit.velocity(), 1e-9);
        assertTrue(Math.abs(justAfter.position() - justBefore.position()) < 1e-3,
                "Position must remain C0-continuous across primary->corrective split");
        assertTrue(Math.abs(justBefore.velocity()) < 1e-2 && Math.abs(justAfter.velocity()) < 1e-2,
                "Velocity must smoothly reach zero at peak turnaround without a discontinuity");
        assertFalse(justBefore.inCorrectivePhase());
        assertTrue(justAfter.inCorrectivePhase());

        LookTrajectoryMath.OvershootAxisSample end =
                LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(1.0, split, 0.88, peak, goal, 1.2, dur);
        assertEquals(goal, end.position(), 1e-9);
        assertEquals(0.0, end.velocity(), 1e-9);
        assertTrue(end.inCorrectivePhase());

        // Oblique desynced sweep: lagging yaw axis must never teleport when faster pitch crosses split
        LookTrajectoryMath.ObliqueAxisDesync desync =
                LookTrajectoryMath.computeObliqueAxisDesync(24.0, 20.0, 0.90, 0.90, -0.50);
        double prevYaw = 0.0;
        double maxYawStep = 0.0;
        for (int t = 1; t <= 12; t++) {
            double tauY = LookTrajectoryMath.computeAxisProgress(t, dur, desync.yawLagTicks(), desync.yawDurScale());
            LookTrajectoryMath.OvershootAxisSample yS = LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(
                    tauY, split, 0.90, peak, goal, 0.0, dur * desync.yawDurScale());
            double step = Math.abs(yS.position() - prevYaw);
            if (step > maxYawStep) maxYawStep = step;
            prevYaw = yS.position();
        }
        assertEquals(goal, prevYaw, 1e-6);
        assertTrue(maxYawStep < 8.5, "Lagging oblique axis should never spike/teleport across split, maxStep=" + maxYawStep);
    }

    @Test
    void projectLeadCountsWithinCapSlidesSmoothlyInsteadOfDroppingTicks() {
        double gcd = LookTrajectoryMath.mouseGcd(0.5); // ~0.15 deg/count
        double cap = gcd * 10.0;

        // Well inside cap: returns raw counts unchanged
        LookTrajectoryMath.LeadCountStep inside =
                LookTrajectoryMath.projectLeadCountsWithinCap(0.0, 0.0, 4L, 2L, gcd, cap);
        assertEquals(4L, inside.dx());
        assertEquals(2L, inside.dy());

        // Step crosses cap by 2 counts: scales back instead of dropping to zero
        LookTrajectoryMath.LeadCountStep scaled =
                LookTrajectoryMath.projectLeadCountsWithinCap(gcd * 8.0, 0.0, 4L, 1L, gcd, cap);
        assertTrue(scaled.dx() > 0L || scaled.dy() > 0L, "Should scale down smoothly rather than dropping tick");
        assertTrue(scaled.dx() * 4L + scaled.dy() * 1L > 0L, "Projected step must advance in desired direction");
        assertTrue(Math.hypot(gcd * 8.0 + scaled.dx() * gcd, scaled.dy() * gcd) <= cap + 1e-9);

        // Already pinned at +X cap with diagonal (+X, +Y) request: slides tangentially or stops safely inside cap
        LookTrajectoryMath.LeadCountStep zeroed =
                LookTrajectoryMath.projectLeadCountsWithinCap(gcd * 10.0, 0.0, 3L, 0L, gcd, cap);
        assertEquals(LookTrajectoryMath.LeadCountStep.ZERO, zeroed);
    }

    @Test
    void softCapSpeedIsSmoothMonotonicAndNeverHardClips() {
        double knee = 18.0;
        double cap = 26.0;
        // Below knee is identity
        assertEquals(0.0, LookTrajectoryMath.softCapSpeed(0.0, knee, cap), 1e-9);
        assertEquals(12.5, LookTrajectoryMath.softCapSpeed(12.5, knee, cap), 1e-9);
        assertEquals(knee, LookTrajectoryMath.softCapSpeed(knee, knee, cap), 1e-9);

        // Above knee bends smoothly and strictly monotonically toward hard cap
        double a = LookTrajectoryMath.softCapSpeed(22.0, knee, cap);
        double b = LookTrajectoryMath.softCapSpeed(30.0, knee, cap);
        double c = LookTrajectoryMath.softCapSpeed(60.0, knee, cap);
        assertTrue(a > knee && a < b && b < c && c < cap,
                "Expected smooth monotonic curve below cap, got a=" + a + " b=" + b + " c=" + c);
        assertTrue(LookTrajectoryMath.softCapSpeed(26.0, knee, cap) < cap,
                "At hardMaxDeg, tanh soft-knee must still be strictly below hard cap (no flat-top clip)");
    }

    @Test
    void wristEllipseDriftShowsCorrelationAndTemporalPersistence() {
        java.util.Random rng = new java.util.Random(42L);
        double x = 0.0;
        double y = 0.0;
        double prevX = 0.0;
        double sumXY = 0.0;
        double sumXX = 0.0;
        double sumYY = 0.0;
        double sumLagX = 0.0;
        double tilt = Math.PI / 4.0; // +45 deg major axis -> positive X/Y correlation
        int n = 2000;
        for (int i = 0; i < n; i++) {
            LookTrajectoryMath.CorrelatedDriftStep step = LookTrajectoryMath.stepWristEllipseDrift(
                    x, y, 0.65, tilt, 0.60, 0.15, 1.80, rng.nextGaussian(), rng.nextGaussian());
            x = step.x();
            y = step.y();
            assertTrue(Math.hypot(x, y) <= 1.80 + 1e-9, "Correlated drift must stay softly bounded");
            sumXY += x * y;
            sumXX += x * x;
            sumYY += y * y;
            sumLagX += x * prevX;
            prevX = x;
        }
        double corrXY = sumXY / Math.sqrt(sumXX * sumYY);
        double autoLag1 = sumLagX / sumXX;
        assertTrue(corrXY > 0.60, "Tilted wrist ellipse should strongly correlate X and Y, got " + corrXY);
        assertTrue(autoLag1 > 0.45, "OU drift should remain temporally persistent across ticks, got " + autoLag1);
    }
}
