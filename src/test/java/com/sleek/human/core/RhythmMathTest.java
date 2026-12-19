package com.sleek.human.core;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class RhythmMathTest {

    @Test
    void pinkNoiseStaysBoundedAndShowsPositiveLag1Autocorrelation() {
        RhythmMath rm = new RhythmMath(new Random(42L));
        int n = 4000;
        double[] samples = new double[n];
        double mean = 0.0;
        for (int i = 0; i < n; i++) {
            float v = rm.nextPinkNoise();
            assertTrue(v > -1.0f && v < 1.0f, "Soft-bounded pink noise must stay strictly in (-1, 1): " + v);
            samples[i] = v;
            mean += v;
        }
        mean /= n;

        double num = 0.0;
        double den = 0.0;
        for (int i = 0; i < n - 1; i++) {
            double a = samples[i] - mean;
            double b = samples[i + 1] - mean;
            num += a * b;
            den += a * a;
        }
        double lag1Corr = num / den;
        assertTrue(lag1Corr > 0.35, "Expected 1/f pink noise positive lag-1 autocorrelation, got " + lag1Corr);
    }

    @Test
    void signedAnchorDriftNeverStallsAtZeroOrFlipsLatentDirection() {
        RhythmMath rm = new RhythmMath(new Random(123L));
        double lo = -0.14;
        double hi = 0.14;
        double pos = rm.composeSignedAnchorForTest(0.0, lo, hi, +0.15, 0.0);
        double neg = rm.composeSignedAnchorForTest(0.0, lo, hi, -0.15, 0.0);
        assertTrue(pos > 0.01, "Positive latent on zero-centered anchor must shift positively, got " + pos);
        assertTrue(neg < -0.01, "Negative latent on zero-centered anchor must shift negatively, got " + neg);

        // Even with a negative base (like IDX_FACE_NOISE_CENTER_B in [-0.11, -0.015]), positive latent moves upward
        double negBasePos = rm.composeSignedAnchorForTest(-0.06, -0.11, -0.015, +0.20, 0.0);
        double negBaseNeg = rm.composeSignedAnchorForTest(-0.06, -0.11, -0.015, -0.20, 0.0);
        assertTrue(negBasePos > negBaseNeg, "Additive drift must preserve latent sign on negative-base anchors");
    }

    @Test
    void exGaussianScalesPaceLinearlyAndRejectionSamplesBounds() {
        RhythmMath fresh = new RhythmMath(new Random(100L));
        RhythmMath fatigued = new RhythmMath(new Random(100L));
        for (int i = 0; i < 600; i++) {
            fatigued.recordAction(false);
        }
        fatigued.recordMicroError();

        double freshPace = fresh.getPaceMultiplier();
        double fatiguedPace = fatigued.getPaceMultiplier();
        assertTrue(fatiguedPace > freshPace * 1.15,
                "Expected fatigue + micro-error to raise pace multiplier significantly");

        double baseMu = 10.0;
        assertEquals(Math.round(baseMu * freshPace), fresh.exGaussianTicks(baseMu, 0.0, 0.0, 1, 100));
        assertEquals(Math.round(baseMu * fatiguedPace), fatigued.exGaussianTicks(baseMu, 0.0, 0.0, 1, 100));
        assertEquals(10, fatigued.exGaussianTicksUnpaced(baseMu, 0.0, 0.0, 1, 100));

        // Verify strict bounds across wide tail rejection sampling
        for (int i = 0; i < 2000; i++) {
            int s = fresh.exGaussianTicks(4.0, 2.5, 3.0, 2, 10);
            assertTrue(s >= 2 && s <= 10, "exGaussianTicks out of bounds: " + s);
            long g = fresh.sampleTruncatedGaussianLong(0.0, 1.5, -2L, 2L);
            assertTrue(g >= -2L && g <= 2L, "sampleTruncatedGaussianLong out of bounds: " + g);
        }
    }

    @Test
    void postErrorSlowingSpikesThenDecaysAndFatigueRecoversWithRest() {
        RhythmMath rm = new RhythmMath(new Random(7L));
        assertEquals(0.0f, rm.getPostErrorSlowdown(), 1e-6f);

        rm.recordMicroError();
        float afterError = rm.getPostErrorSlowdown();
        assertTrue(afterError > 0.06f && afterError < 0.29f, "Unexpected post-error slowdown: " + afterError);

        for (int i = 0; i < 10; i++) {
            rm.recordAction(true);
        }
        assertTrue(rm.getPostErrorSlowdown() < afterError * 0.05f,
                "Post-error slowdown should decay exponentially over subsequent actions");

        for (int i = 0; i < 300; i++) {
            rm.recordAction(false);
        }
        float builtFatigue = rm.getFatigueLevel();
        assertTrue(builtFatigue > 0.10f, "Fatigue should accumulate over sustained actions");

        rm.recordRestTicks(600);
        assertTrue(rm.getFatigueLevel() < builtFatigue, "Rest ticks should reduce fatigue");

        rm.resetSessionFatigue();
        assertTrue(rm.getFatigueLevel() < builtFatigue * 0.05f && rm.getFatigueLevel() > 0.0f,
                "Fatigue reset should recover exponentially without snapping to literal 0.0: " + rm.getFatigueLevel());
    }

    @Test
    void betaEntryBiasedOffsetSkewsTowardEntrySideAndStaysStrictlyInsideHalfSpan() {
        RhythmMath rm = new RhythmMath(new Random(99L));
        double halfSpan = 0.28;
        double posSum = 0.0;
        double zeroSum = 0.0;
        double negSum = 0.0;
        int n = 2000;
        for (int i = 0; i < n; i++) {
            double p = rm.approachBiasedOffset(+2.0, halfSpan);
            double z = rm.approachBiasedOffset(0.0, halfSpan);
            double q = rm.approachBiasedOffset(-2.0, halfSpan);
            assertTrue(p > -halfSpan && p < halfSpan);
            assertTrue(z > -halfSpan && z < halfSpan);
            assertTrue(q > -halfSpan && q < halfSpan);
            posSum += p;
            zeroSum += z;
            negSum += q;
        }
        double posMean = posSum / n;
        double zeroMean = zeroSum / n;
        double negMean = negSum / n;
        // Compare against zero-approach baseline because session noise center (IDX_FACE_NOISE_CENTER_B) sits near -0.060b
        assertTrue(posMean > zeroMean + 0.03,
                "Positive approach delta should shift mean above baseline: pos=" + posMean + ", zero=" + zeroMean);
        assertTrue(negMean < zeroMean - 0.03,
                "Negative approach delta should shift mean below baseline: neg=" + negMean + ", zero=" + zeroMean);
        assertTrue(posMean - negMean > 0.07,
                "Entry bias separation should be strongly positive: sep=" + (posMean - negMean));
        assertEquals(0.0, rm.approachBiasedOffset(1.0, 0.0), 1e-9);
    }

    @Test
    void sharedConstantsMatchProductionAndExponentialSamplerStaysBounded() {
        assertEquals(2.5, RhythmMath.LATENT_BOUND_SD, 1e-9);
        assertEquals(0.890, RhythmMath.LATENT_BOUNDED_SD, 1e-9);
        Random rng = new Random(314L);
        for (int i = 0; i < 2000; i++) {
            int val = RhythmMath.sampleExponentialTicks(rng, 250.0, 110, 500);
            assertTrue(val >= 110 && val <= 500, "sampleExponentialTicks out of bounds: " + val);
        }
    }
}
