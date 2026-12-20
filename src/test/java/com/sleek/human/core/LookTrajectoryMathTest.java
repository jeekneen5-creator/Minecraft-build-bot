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
}

