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
        double ceiling = rm.getErrorCeiling();
        assertTrue(afterError > 0.05f && afterError < ceiling * 1.05,
                "Unexpected post-error slowdown: " + afterError + " (ceiling=" + ceiling + ")");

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
        // Compare against zero-approach baseline because session noise center (IDX_FACE_NOISE_CENTER_B) varies per session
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

    @Test
    void sharedMotorDynamicsHelpersRespectBoundsAndMonotonicity() {
        Random rng = new Random(2026L);
        double warm = 0.0;
        for (int i = 0; i < 50; i++) {
            warm = RhythmMath.stepFlowWarmth(warm, true, 6.5, 0.092, rng);
            assertTrue(warm > 0.0 && warm < 0.092, "Flow warmth must approach ceiling asymptotically: " + warm);
        }
        double cooled = RhythmMath.stepFlowWarmth(warm, false, 6.5, 0.092, rng);
        assertTrue(cooled > 0.0 && cooled < warm, "Non-burst step must cool warmth smoothly");

        double vol = 1.0;
        for (int i = 0; i < 1000; i++) {
            vol = RhythmMath.stepVolatility(vol, 1.0, 0.22, 0.32, 0.14, 0.065, 0.25, 0.0, rng);
            assertTrue(vol >= 0.52 && vol <= 1.72, "Volatility must remain within soft envelope: " + vol);
        }

        double err = RhythmMath.stepPostErrorImpulse(0.0, 0.16, 0.29, rng);
        assertTrue(err > 0.0 && err < 0.29, "Post-error impulse must stay strictly below ceiling: " + err);
        double errDecayed = RhythmMath.stepPostErrorDecay(err, 1.85);
        assertTrue(errDecayed > 0.0 && errDecayed < err, "Post-error decay must shrink without snapping to zero");

        double fat = RhythmMath.stepFatigue(0.0, 0.00055, 0.275);
        assertTrue(fat > 0.0 && fat < 0.275, "Fatigue step must advance smoothly below ceiling");

        float paceFast = RhythmMath.computePaceMultiplier(0.0, 0.0, 0.0, 0.0, 0.09);
        float paceSlow = RhythmMath.computePaceMultiplier(0.0, 0.0, 0.20, 0.15, 0.0);
        assertTrue(paceSlow > paceFast, "Fatigue and post-error slowing must increase pace multiplier");
        assertTrue(paceFast >= 0.74f && paceSlow <= 1.58f, "Pace multiplier must stay soft-bounded");

        float jitterLow = RhythmMath.computeJitterScale(0.9, 0.0);
        float jitterHigh = RhythmMath.computeJitterScale(0.9, 0.25);
        assertTrue(jitterHigh > jitterLow, "Fatigue must widen jitter scale");
        assertTrue(jitterLow >= 0.74f && jitterHigh <= 1.54f, "Jitter scale must stay soft-bounded");
    }

    @Test
    void sharedProbabilityAndPinkSampleHelpersRespectBounds() {
        Random rng = new Random(808L);
        for (int i = 0; i < 500; i++) {
            double s = RhythmMath.computePinkNoiseSample(rng.nextGaussian() * 4.0, rng);
            assertTrue(s > -1.0 && s < 1.0, "Pink sample must remain strictly inside (-1, 1): " + s);
        }

        float recoilCalm = RhythmMath.computeClickRecoilProb(-2.0, +2.0, 0.0);
        float recoilFatigued = RhythmMath.computeClickRecoilProb(+2.0, -2.0, 0.25);
        assertTrue(recoilFatigued > recoilCalm);
        assertTrue(recoilCalm >= 0.22f && recoilFatigued <= 0.62f);

        float orthoCalm = RhythmMath.computeOrthoNudgeProb(-2.0, +2.0, 0.0);
        float orthoFatigued = RhythmMath.computeOrthoNudgeProb(+2.0, -2.0, 0.25);
        assertTrue(orthoFatigued > orthoCalm);
        assertTrue(orthoCalm >= 0.16f && orthoFatigued <= 0.52f);
    }

    @Test
    void all43AnchorsStayFiniteAndWithinBoundsAcrossDrift() {
        assertEquals(43, RhythmMath.NUM_ANCHORS, "Expected unified 43-anchor schema in RhythmMath");
        RhythmMath rm = new RhythmMath(new Random(2027L));
        double[] initial = new double[RhythmMath.NUM_ANCHORS];
        for (int i = 0; i < RhythmMath.NUM_ANCHORS; i++) {
            double v = rm.composeAnchor(i);
            assertTrue(Double.isFinite(v), "Initial anchor " + i + " must be finite");
            if (rm.hasAnchorBound(i)) {
                assertTrue(v > rm.getAnchorLo(i) && v < rm.getAnchorHi(i),
                        "Initial anchor " + i + " out of soft bounds: " + v);
            }
            initial[i] = v;
        }

        for (int step = 0; step < 1500; step++) {
            rm.recordAction(step % 4 != 0);
            rm.driftLookParams();
            rm.driftNavigationParams();
            if (step % 150 == 0) {
                for (int i = 0; i < RhythmMath.NUM_ANCHORS; i++) {
                    double v = rm.composeAnchor(i);
                    assertTrue(Double.isFinite(v), "Anchor " + i + " became non-finite at step " + step);
                    if (rm.hasAnchorBound(i)) {
                        assertTrue(v >= rm.getAnchorLo(i) && v <= rm.getAnchorHi(i),
                                "Anchor " + i + " exceeded soft bounds at step " + step + ": " + v);
                    }
                }
            }
        }

        int driftedCount = 0;
        for (int i = 0; i < RhythmMath.NUM_ANCHORS; i++) {
            if (Math.abs(rm.composeAnchor(i) - initial[i]) > 1.0e-9) {
                driftedCount++;
            }
        }
        assertEquals(RhythmMath.NUM_ANCHORS, driftedCount,
                "Expected all 43 anchors to drift across action/look/navigation updates");
    }

    @Test
    void resetSessionPersonalityRedrawsStateAndPreservesSignCoupling() {
        RhythmMath rm = new RhythmMath(new Random(555L));
        for (int i = 0; i < 40; i++) {
            rm.recordAction(true);
        }
        rm.recordMicroError();
        assertTrue(rm.getFatigueLevel() > 0.0f);
        assertTrue(rm.getPostErrorSlowdown() > 0.0f);

        float domBefore = rm.getDominantDir();
        assertEquals(-Math.signum(domBefore), Math.signum(rm.getRecoilBiasCountsX()), 1e-6f);
        assertTrue(rm.getHandednessMultiplier(domBefore * 10.0f) > rm.getHandednessMultiplier(-domBefore * 10.0f));

        double prevOmega = rm.getHeadSpringOmegaScale();
        double prevWalkPitch = rm.getWalkPitchBiasDeg();
        rm.resetSessionPersonality();

        assertEquals(0.0f, rm.getFatigueLevel(), 1e-7f);
        assertEquals(0.0f, rm.getPostErrorSlowdown(), 1e-7f);
        float domAfter = rm.getDominantDir();
        assertEquals(-Math.signum(domAfter), Math.signum(rm.getRecoilBiasCountsX()), 1e-6f);
        assertTrue(Math.abs(rm.getHeadSpringOmegaScale() - prevOmega) > 1.0e-9
                        || Math.abs(rm.getWalkPitchBiasDeg() - prevWalkPitch) > 1.0e-9,
                "resetSessionPersonality should redraw session anchors");
    }

    @Test
    void faceNoiseCenterBalancesAcrossSessions() {
        RhythmMath rm = new RhythmMath(new Random(2028L));
        int pos = 0;
        int neg = 0;
        for (int i = 0; i < 200; i++) {
            rm.resetSessionPersonality();
            double v = rm.composeAnchor(RhythmMath.IDX_FACE_NOISE_CENTER_B);
            if (v > 0.0) pos++;
            else if (v < 0.0) neg++;
            assertTrue(v >= -0.095 && v <= 0.095, "Face noise center out of symmetric bounds: " + v);
        }
        assertTrue(pos > 60 && neg > 60,
                "Expected balanced positive/negative face noise centers across sessions, got pos=" + pos + ", neg=" + neg);
    }

    @Test
    void latentCoupledErrorAndPauseRatesRespectBoundsAndMonotonicity() {
        float misplaceCalm = RhythmMath.computeMisplaceMistakeProb(-2.0, +2.0, 0.0);
        float misplaceTired = RhythmMath.computeMisplaceMistakeProb(+2.0, -2.0, 0.25);
        assertTrue(misplaceTired > misplaceCalm);
        assertTrue(misplaceCalm >= 0.007f && misplaceTired <= 0.038f);

        float slipNearCalm = RhythmMath.computeHotbarSlipProb(true, -2.0, +2.0, 0.0);
        float slipFarCalm = RhythmMath.computeHotbarSlipProb(false, -2.0, +2.0, 0.0);
        float slipNearTired = RhythmMath.computeHotbarSlipProb(true, +2.0, -2.0, 0.25);
        assertTrue(slipNearCalm > slipFarCalm);
        assertTrue(slipNearTired > slipNearCalm);
        assertTrue(slipFarCalm >= 0.005f && slipNearTired <= 0.035f);

        float scrollCalm = RhythmMath.computeScrollOvershootProb(-2.0, +2.0, 0.0);
        float scrollTired = RhythmMath.computeScrollOvershootProb(+2.0, -2.0, 0.25);
        assertTrue(scrollTired > scrollCalm);
        assertTrue(scrollCalm >= 0.012f && scrollTired <= 0.068f);

        float pauseEnergetic = RhythmMath.computePauseScale(+2.0, +1.5, 0.0);
        float pauseFatigued = RhythmMath.computePauseScale(-2.0, -1.5, 0.25);
        assertTrue(pauseFatigued > pauseEnergetic);
        assertTrue(pauseEnergetic >= 0.72f && pauseFatigued <= 1.55f);
    }

    @Test
    void seededPersonaResetIsDeterministicAcrossAllAnchors() {
        RhythmMath a = new RhythmMath(new Random(111L));
        RhythmMath b = new RhythmMath(new Random(999L));

        a.resetSessionPersonality(424242L);
        b.resetSessionPersonality(424242L);

        assertEquals(a.getDominantDir(), b.getDominantDir(), 1e-6f);
        for (int i = 0; i < RhythmMath.NUM_ANCHORS; i++) {
            assertEquals(a.composeAnchor(i), b.composeAnchor(i), 1e-12,
                    "Anchor " + i + " should match for identical persona seed");
        }
        assertEquals(a.getMisplaceMistakeProb(), b.getMisplaceMistakeProb(), 1e-7f);
        assertEquals(a.getPauseScale(), b.getPauseScale(), 1e-7f);

        b.resetSessionPersonality(424243L);
        boolean anyDiff = false;
        for (int i = 0; i < RhythmMath.NUM_ANCHORS; i++) {
            if (Math.abs(a.composeAnchor(i) - b.composeAnchor(i)) > 1e-9) {
                anyDiff = true;
                break;
            }
        }
        assertTrue(anyDiff, "Different persona seeds must produce distinct anchor profiles");
    }

    @Test
    void shortRestTicksDriftLatentsSafelyWithinBounds() {
        RhythmMath rm = new RhythmMath(new Random(31337L));
        for (int i = 0; i < 60; i++) {
            rm.recordRestTicks(15);
            assertTrue(Float.isFinite(rm.getPauseScale()));
            assertTrue(rm.getPauseScale() >= 0.72f && rm.getPauseScale() <= 1.55f);
            assertTrue(Float.isFinite(rm.getMisplaceMistakeProb()));
            assertTrue(rm.getMisplaceMistakeProb() >= 0.007f && rm.getMisplaceMistakeProb() <= 0.038f);
        }
    }
}
