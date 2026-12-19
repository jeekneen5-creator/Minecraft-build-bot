package com.sleek.human.core;

import java.util.Random;

/**
 * Pure, Minecraft-independent biomechanical timing and stochastic sampling primitives shared
 * directly by {@code HumanRhythmEngine}: 3 shared bounded Ornstein–Uhlenbeck latent factors
 * (VITALITY, AROUSAL, STEADINESS) scaled by the true bounded stationary SD (0.890),
 * 65–80% latent / 20–35% residual anchor variance split, additive soft-bounded drift for
 * signed/zero-centered anchors, tanh soft bounds, Marsaglia–Tsang Gamma/Beta samplers,
 * rejection-sampled ex-Gaussian / log-normal / exponential / truncated-Gaussian integer samplers,
 * non-saturating exponential approach dynamics, and Beta(2.2, 3.4) entry-biased approach offset math.
 */
public final class RhythmMath {
    public static final int PINK_OCTAVES = 6;
    public static final int REJECTION_MAX_TRIES = 16;

    public static final int LAT_VITALITY = 0;
    public static final int LAT_AROUSAL = 1;
    public static final int LAT_STEADINESS = 2;
    public static final int NUM_LATENTS = 3;
    public static final double LATENT_BOUND_SD = 2.5;
    public static final double LATENT_BOUNDED_SD = 0.890;

    public static final double ENTRY_BETA_ALPHA_BASE = 2.2;
    public static final double ENTRY_BETA_BETA_BASE = 3.4;

    private static final int IDX_PACE_BIAS = 0;
    private static final int IDX_FACE_NOISE_CENTER_B = 1;
    private static final int IDX_ENTRY_CONC_SCALE = 2;
    private static final int IDX_VOL_MEAN = 3;
    private static final int IDX_OVERSHOOT_BASE = 4;
    private static final int IDX_OVERSHOOT_GROWTH = 5;
    private static final int IDX_HEAD_DAMPING = 6;
    private static final int NUM_ANCHORS = 7;

    private final Random rng;

    private final double dominantDir;
    private final double[] latentTheta = new double[NUM_LATENTS];
    private final double[] rawLatents = new double[NUM_LATENTS];
    private final double[] anchorBases = new double[NUM_ANCHORS];
    private final double[][] anchorLoadings = new double[NUM_ANCHORS][NUM_LATENTS];
    private final double[] residualScales = new double[NUM_ANCHORS];
    private final double[] residualThetas = new double[NUM_ANCHORS];
    private final double[] rawResiduals = new double[NUM_ANCHORS];
    private final boolean[] anchorHasBound = new boolean[NUM_ANCHORS];
    private final double[] anchorLo = new double[NUM_ANCHORS];
    private final double[] anchorHi = new double[NUM_ANCHORS];

    private final double[] pinkRows = new double[PINK_OCTAVES];
    private int pinkCounter = 0;
    private double pinkSum = 0.0;
    private double currentPink = 0.0;

    private double flowWarmth = 0.0;
    private double fatigueLevel = 0.0;
    private double volatilityScale = 1.0;
    private double postErrorSlowdown = 0.0;
    private double posturalPhase;

    public RhythmMath() {
        this(new Random());
    }

    public RhythmMath(Random rng) {
        this.rng = rng;
        this.dominantDir = rng.nextBoolean() ? 1.0 : -1.0;
        this.posturalPhase = rng.nextDouble() * Math.PI * 2.0;

        latentTheta[LAT_VITALITY] = 0.009 + rng.nextDouble() * 0.006;
        latentTheta[LAT_AROUSAL] = 0.015 + rng.nextDouble() * 0.009;
        latentTheta[LAT_STEADINESS] = 0.011 + rng.nextDouble() * 0.008;

        for (int i = 0; i < NUM_LATENTS; i++) {
            rawLatents[i] = rng.nextGaussian();
        }

        initAnchor(IDX_PACE_BIAS, softBound(rng.nextGaussian() * 0.045, -0.10, 0.10),
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.160, 0.025, true, -0.14, 0.14);
        initAnchor(IDX_FACE_NOISE_CENTER_B, softBound(-0.060 + rng.nextGaussian() * 0.012, -0.095, -0.025),
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.085, 0.030, true, -0.11, -0.015);
        initAnchor(IDX_ENTRY_CONC_SCALE, nextLogNormalRaw(rng, 1.0, 0.12),
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_VOL_MEAN, nextLogNormalRaw(rng, 1.0, 0.045),
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.048, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_OVERSHOOT_BASE, softBound(nextLogNormalRaw(rng, 0.060, 0.30), 0.035, 0.095),
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.115, 0.050, true, 0.035, 0.095);
        initAnchor(IDX_OVERSHOOT_GROWTH, softBound(nextLogNormalRaw(rng, 1.30, 0.09), 1.05, 1.45),
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.060, 0.050, true, 1.05, 1.45);
        initAnchor(IDX_HEAD_DAMPING, softBound(0.64 + rng.nextGaussian() * 0.045, 0.54, 0.74),
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{+1, 0}, 0.060, 0.055, true, 0.50, 0.78);

        for (int i = 0; i < PINK_OCTAVES; i++) {
            double v = rng.nextDouble() * 2.0 - 1.0;
            pinkRows[i] = v;
            pinkSum += v;
        }
        currentPink = Math.tanh(pinkSum / PINK_OCTAVES);
        volatilityScale = composeAnchor(IDX_VOL_MEAN);
    }

    private void initAnchor(int idx, double base, int[] latents, int[] fixedSigns,
                            double totalFracSd, double residTheta,
                            boolean hasBound, double lo, double hi) {
        anchorBases[idx] = base;
        residualThetas[idx] = residTheta;
        rawResiduals[idx] = rng.nextGaussian();
        anchorHasBound[idx] = hasBound;
        anchorLo[idx] = lo;
        anchorHi[idx] = hi;

        double[] rawMags = new double[latents.length];
        double magSum = 0.0;
        for (int j = 0; j < latents.length; j++) {
            rawMags[j] = nextLogNormalRaw(rng, 0.7, 0.30);
            magSum += rawMags[j];
        }
        double normSq = 0.0;
        double[] norm = new double[NUM_LATENTS];
        for (int j = 0; j < latents.length; j++) {
            int lat = latents[j];
            double sign = fixedSigns[j] != 0 ? fixedSigns[j] : (rng.nextBoolean() ? 1.0 : -1.0);
            double u = sign * (rawMags[j] / magSum);
            norm[lat] = u;
            normSq += u * u;
        }
        double normL2 = Math.sqrt(Math.max(1.0e-12, normSq));
        double latentVarShare = 0.69 + rng.nextDouble() * 0.08;
        double latentScale = (totalFracSd * Math.sqrt(latentVarShare)) / (normL2 * LATENT_BOUNDED_SD);
        for (int i = 0; i < NUM_LATENTS; i++) {
            anchorLoadings[idx][i] = norm[i] * latentScale;
        }
        residualScales[idx] = (totalFracSd * Math.sqrt(1.0 - latentVarShare)) / LATENT_BOUNDED_SD;
    }

    private double getLatent(int latIdx) {
        return softBound(rawLatents[latIdx], -LATENT_BOUND_SD, LATENT_BOUND_SD);
    }

    private void stepLatents(double dt) {
        for (int i = 0; i < NUM_LATENTS; i++) {
            rawLatents[i] = stepOrnsteinUhlenbeck(rawLatents[i], latentTheta[i], dt, rng);
        }
    }

    private void stepResidual(int idx) {
        rawResiduals[idx] = stepOrnsteinUhlenbeck(rawResiduals[idx], residualThetas[idx], 1.0, rng);
    }

    public double composeAnchor(int idx) {
        double latentSum = anchorLoadings[idx][LAT_VITALITY] * getLatent(LAT_VITALITY)
                + anchorLoadings[idx][LAT_AROUSAL] * getLatent(LAT_AROUSAL)
                + anchorLoadings[idx][LAT_STEADINESS] * getLatent(LAT_STEADINESS);
        double residual = softBound(rawResiduals[idx], -LATENT_BOUND_SD, LATENT_BOUND_SD) * residualScales[idx];
        return composeBoundedAnchor(anchorBases[idx], latentSum, residual,
                anchorHasBound[idx], anchorLo[idx], anchorHi[idx]);
    }

    public double composeSignedAnchorForTest(double base, double lo, double hi, double latentSum, double residual) {
        return composeBoundedAnchor(base, latentSum, residual, true, lo, hi);
    }

    // -------------------------------------------------------------------------
    // Static pure primitives shared directly by HumanRhythmEngine
    // -------------------------------------------------------------------------

    public static double stepOrnsteinUhlenbeck(double current, double theta, double dt, Random rng) {
        double decay = Math.exp(-theta * dt);
        double stepSigma = Math.sqrt(Math.max(0.0, 1.0 - decay * decay));
        return current * decay + rng.nextGaussian() * stepSigma;
    }

    /**
     * Composes an anchor with multiplicative drift for positive scale anchors and additive
     * half-span drift for signed/negative bounded anchors (prevents stalling at 0 or sign flips).
     */
    public static double composeBoundedAnchor(double base, double latentSum, double residual,
                                              boolean hasBound, double lo, double hi) {
        if (hasBound && lo < 0.0) {
            double halfSpan = 0.5 * (hi - lo);
            double val = base + halfSpan * (latentSum + residual);
            return softBound(val, lo, hi);
        }
        double val = base * (1.0 + latentSum) * (1.0 + residual);
        if (hasBound) {
            return softBound(val, lo, hi);
        }
        return val;
    }

    public static double softBound(double x, double lo, double hi) {
        double mid = 0.5 * (lo + hi);
        double half = 0.5 * (hi - lo);
        if (half <= 1.0e-12) return mid;
        return mid + half * Math.tanh((x - mid) / half);
    }

    public static float softBoundFloat(float x, float lo, float hi) {
        return (float) softBound(x, lo, hi);
    }

    public static double nextLogNormalRaw(Random rng, double median, double sigma) {
        return median * Math.exp(rng.nextGaussian() * sigma);
    }

    public static double nextGamma(Random rng, double shape) {
        if (shape <= 0.0) return 0.0;
        if (shape < 1.0) {
            double u = Math.max(1.0e-12, rng.nextDouble());
            return nextGamma(rng, shape + 1.0) * Math.pow(u, 1.0 / shape);
        }
        double d = shape - 1.0 / 3.0;
        double c = 1.0 / Math.sqrt(9.0 * d);
        while (true) {
            double x = rng.nextGaussian();
            double v = 1.0 + c * x;
            if (v <= 0.0) continue;
            v = v * v * v;
            double u = rng.nextDouble();
            if (u < 1.0 - 0.0331 * (x * x) * (x * x)) {
                return d * v;
            }
            if (Math.log(Math.max(1.0e-12, u)) < 0.5 * x * x + d * (1.0 - v + Math.log(v))) {
                return d * v;
            }
        }
    }

    public static double nextBeta(Random rng, double alpha, double beta) {
        double x = nextGamma(rng, alpha);
        double y = nextGamma(rng, beta);
        double sum = x + y;
        return sum > 1.0e-12 ? (x / sum) : (alpha / (alpha + beta));
    }

    public static int sampleExGaussianTicks(Random rng, double muEff, double sigEff, double tauEff, int min, int max) {
        if (max <= min) return min;
        double loEdge = min - 0.5;
        double hiEdge = max + 0.5;
        double sample = Double.NaN;
        for (int attempt = 0; attempt < REJECTION_MAX_TRIES; attempt++) {
            double u = Math.max(1.0e-9, 1.0 - rng.nextDouble());
            double expTail = tauEff > 1.0e-6 ? (-tauEff * Math.log(u)) : 0.0;
            double cand = muEff + rng.nextGaussian() * sigEff + expTail;
            if (cand >= loEdge && cand < hiEdge) {
                sample = cand;
                break;
            }
        }
        if (Double.isNaN(sample)) {
            double u = Math.max(1.0e-9, 1.0 - rng.nextDouble());
            double expTail = tauEff > 1.0e-6 ? (-tauEff * Math.log(u)) : 0.0;
            double cand = muEff + rng.nextGaussian() * sigEff + expTail;
            sample = softBound(cand, min - 0.49, max + 0.49);
        }
        return (int) Math.round(sample);
    }

    public static int sampleLogNormalTicks(Random rng, double medEff, double sigEff, int min, int max) {
        if (max <= min) return min;
        double loEdge = Math.max(0.0, min - 0.5);
        double hiEdge = max + 0.5;
        double sample = Double.NaN;
        for (int attempt = 0; attempt < REJECTION_MAX_TRIES; attempt++) {
            double cand = medEff * Math.exp(rng.nextGaussian() * sigEff);
            if (cand >= loEdge && cand < hiEdge) {
                sample = cand;
                break;
            }
        }
        if (Double.isNaN(sample)) {
            double cand = medEff * Math.exp(rng.nextGaussian() * sigEff);
            sample = softBound(cand, Math.max(0.0, min - 0.49), max + 0.49);
        }
        return (int) Math.round(sample);
    }

    public static int sampleExponentialTicks(Random rng, double mean, int min, int max) {
        if (max <= min) return min;
        double loEdge = Math.max(0.0, min - 0.5);
        double hiEdge = max + 0.5;
        for (int i = 0; i < REJECTION_MAX_TRIES; i++) {
            double u = Math.max(1.0e-9, 1.0 - rng.nextDouble());
            double cand = -mean * Math.log(u);
            if (cand >= loEdge && cand < hiEdge) {
                return (int) Math.round(cand);
            }
        }
        double u = Math.max(1.0e-9, 1.0 - rng.nextDouble());
        double cand = -mean * Math.log(u);
        return (int) Math.round(softBound(cand, Math.max(0.0, min - 0.49), max + 0.49));
    }

    public static long sampleTruncatedGaussianLong(Random rng, double mean, double sigma, long min, long max) {
        if (max <= min) return min;
        double loEdge = min - 0.5;
        double hiEdge = max + 0.5;
        for (int attempt = 0; attempt < REJECTION_MAX_TRIES; attempt++) {
            double cand = mean + rng.nextGaussian() * sigma;
            if (cand >= loEdge && cand < hiEdge) {
                return Math.round(cand);
            }
        }
        double cand = mean + rng.nextGaussian() * sigma;
        return Math.round(softBound(cand, min - 0.49, max + 0.49));
    }

    /**
     * Fitts'-Law approach-biased face hit offset:
     * Beta(2.2 * c, 3.4 * c) entry-side skew + session-biased Gaussian noise, tanh soft-bounded.
     */
    public static double approachBiasedOffset(Random rng, double approachDelta, double halfSpan,
                                              double entryConcScale, double noiseCenterB, double jitterScale) {
        if (halfSpan <= 1.0e-6) return 0.0;
        double entryOffset = 0.0;
        if (Math.abs(approachDelta) > 1.0e-4) {
            double betaDraw = nextBeta(rng, ENTRY_BETA_ALPHA_BASE * entryConcScale, ENTRY_BETA_BETA_BASE * entryConcScale);
            double dir = Math.signum(approachDelta);
            double entryStrength = Math.tanh(Math.abs(approachDelta) * 0.65);
            entryOffset = dir * betaDraw * (halfSpan * 0.60) * entryStrength;
        }
        double spanRatio = Math.min(1.0, halfSpan / 0.28);
        double noiseCenter = noiseCenterB * spanRatio;
        double noiseSigma = 0.34 * jitterScale * halfSpan;
        double noise = noiseCenter + rng.nextGaussian() * noiseSigma;
        return softBound(entryOffset + noise, -halfSpan, halfSpan);
    }

    public static float computePosturalWave(double phase) {
        return (float) (Math.sin(phase) * 0.70 + Math.sin(phase * 2.37 + 0.8) * 0.30);
    }

    /**
     * Evolves burst flow warmth exponentially toward per-session ceiling during bursts,
     * or cools exponentially between bursts (never saturates or snaps to zero).
     */
    public static double stepFlowWarmth(double current, boolean inBurst, double warmUpLength,
                                        double warmUpCeiling, Random rng) {
        if (inBurst) {
            double stepRate = 1.0 - Math.exp(-1.0 / Math.max(1.5, warmUpLength));
            double stochasticMod = 0.72 + nextBeta(rng, 2.5, 2.5) * 0.56;
            double approachFrac = 1.0 - Math.exp(-stepRate * stochasticMod);
            return current + (warmUpCeiling - current) * approachFrac;
        }
        return current * Math.exp(-1.0 / Math.max(1.0, warmUpLength * 0.36));
    }

    /**
     * Updates volatilityScale using draw-dependent soft bounds (tanh compression) so no
     * exact boundary float is ever absorbed or repeated.
     */
    public static double stepVolatility(double current, double volMean, double volLoOffset,
                                        double volHiOffset, double volTheta, double volSigma,
                                        double currentPink, double externalPush, Random rng) {
        double shock = rng.nextGaussian() * volSigma + externalPush;
        double rawVol = current + (volMean - current) * volTheta + shock;
        double shockStretch = Math.abs(shock);
        double dynLo = Math.max(0.52, volMean - volLoOffset - shockStretch * 0.22 + currentPink * 0.018);
        double dynHi = Math.min(1.72, volMean + volHiOffset + shockStretch * 0.26 + currentPink * 0.022);
        if (dynHi <= dynLo + 0.12) {
            dynHi = dynLo + 0.12;
        }
        return softBound(rawVol, dynLo, dynHi);
    }

    /**
     * Applies Rabbitt's post-error slowing impulse via exponential approach toward per-session ceiling.
     */
    public static double stepPostErrorImpulse(double current, double errorMagnitude,
                                              double errorCeiling, Random rng) {
        double impulse = errorMagnitude * Math.exp(rng.nextGaussian() * 0.22);
        double approachFrac = 1.0 - Math.exp(-impulse / Math.max(0.06, errorCeiling));
        return current + (errorCeiling - current) * approachFrac;
    }

    /**
     * Applies one action step of smooth exponential decay to post-error slowing.
     */
    public static double stepPostErrorDecay(double current, double errorDecayActions) {
        return current * Math.exp(-1.0 / Math.max(0.8, errorDecayActions));
    }

    /**
     * Advances session fatigue asymptotically toward the per-session ceiling.
     */
    public static double stepFatigue(double current, double fatigueSlope, double fatigueCeiling) {
        double fatRate = fatigueSlope / Math.max(0.08, fatigueCeiling);
        return current + (fatigueCeiling - current) * (1.0 - Math.exp(-fatRate));
    }

    /**
     * Combined human pace multiplier (location scale only; orthogonal to volatility spread).
     */
    public static float computePaceMultiplier(double paceBias, double currentPink,
                                              double fatigueLevel, double postErrorSlowdown,
                                              double flowWarmth) {
        double wave = currentPink * 0.13;
        return (float) softBound(1.0 + paceBias + wave + fatigueLevel + postErrorSlowdown - flowWarmth, 0.74, 1.58);
    }

    /**
     * Spatial/motor amplitude jitter scale softly widened by gradual fatigue.
     */
    public static float computeJitterScale(double volatilityScale, double fatigueLevel) {
        return (float) softBound(volatilityScale + fatigueLevel * 0.35, 0.74, 1.54);
    }

    /**
     * Converts a 6-octave Voss–McCartney pink sum plus small white component into a softly
     * bounded sample in (-1, 1) with no absorbing clamp.
     */
    public static double computePinkNoiseSample(double pinkSum, Random rng) {
        double white = rng.nextGaussian() * 0.14;
        return Math.tanh((pinkSum / PINK_OCTAVES) * 0.85 + white);
    }

    /**
     * Drifting probability of finger micro-recoil after a click (modulated by arousal, steadiness & fatigue).
     */
    public static float computeClickRecoilProb(double arousal, double steadiness, double fatigueLevel) {
        double raw = 0.38 + 0.08 * arousal - 0.06 * steadiness + fatigueLevel * 0.32;
        return (float) softBound(raw, 0.22, 0.62);
    }

    /**
     * Drifting probability of a ±1 orthogonal wrist nudge on cardinal mouse swipes.
     */
    public static float computeOrthoNudgeProb(double arousal, double steadiness, double fatigueLevel) {
        double raw = 0.31 + 0.06 * arousal - 0.05 * steadiness + fatigueLevel * 0.24;
        return (float) softBound(raw, 0.16, 0.52);
    }

    // -------------------------------------------------------------------------
    // Instance API used by unit tests (now aligned with production constants & non-saturating dynamics)
    // -------------------------------------------------------------------------

    public double nextGamma(double shape) {
        return nextGamma(rng, shape);
    }

    public double nextBeta(double alpha, double beta) {
        return nextBeta(rng, alpha, beta);
    }

    public float nextPinkNoise() {
        pinkCounter++;
        int changed = Integer.numberOfTrailingZeros(pinkCounter);
        if (changed < PINK_OCTAVES) {
            double nextVal = rng.nextDouble() * 2.0 - 1.0;
            pinkSum = pinkSum - pinkRows[changed] + nextVal;
            pinkRows[changed] = nextVal;
        }
        currentPink = computePinkNoiseSample(pinkSum, rng);
        return (float) currentPink;
    }

    public float getCurrentPink() {
        return (float) currentPink;
    }

    public void recordAction(boolean inBurst) {
        stepLatents(1.0);
        for (int i = 0; i < NUM_ANCHORS; i++) {
            stepResidual(i);
        }
        nextPinkNoise();
        flowWarmth = stepFlowWarmth(flowWarmth, inBurst, 6.5, 0.092, rng);
        volatilityScale = stepVolatility(volatilityScale, composeAnchor(IDX_VOL_MEAN),
                0.22, 0.32, 0.14, 0.065, currentPink, 0.0, rng);
        postErrorSlowdown = stepPostErrorDecay(postErrorSlowdown, 1.85);
        fatigueLevel = stepFatigue(fatigueLevel, 0.00055, 0.275);
    }

    public void recordMicroError() {
        flowWarmth *= Math.exp(-1.05);
        postErrorSlowdown = stepPostErrorImpulse(postErrorSlowdown, 0.16, 0.29, rng);
        volatilityScale = stepVolatility(volatilityScale, composeAnchor(IDX_VOL_MEAN),
                0.22, 0.32, 0.14, 0.065, currentPink, 0.07 + nextGamma(2.0) * 0.015, rng);
    }

    public void recordRestTicks(int ticks) {
        if (ticks <= 0) return;
        flowWarmth *= Math.exp(-ticks / 12.0);
        postErrorSlowdown *= Math.exp(-ticks / 18.0);
        fatigueLevel *= Math.exp(-ticks / 5600.0);
        if (ticks >= 40) nextPinkNoise();
    }

    public void resetSessionFatigue() {
        fatigueLevel *= Math.exp(-4.5);
        flowWarmth *= Math.exp(-4.5);
        postErrorSlowdown *= Math.exp(-4.5);
        volatilityScale = composeAnchor(IDX_VOL_MEAN);
    }

    public float getPaceMultiplier() {
        return computePaceMultiplier(composeAnchor(IDX_PACE_BIAS), currentPink,
                fatigueLevel, postErrorSlowdown, flowWarmth);
    }

    public float getPaceBias() {
        return (float) composeAnchor(IDX_PACE_BIAS);
    }

    public float getVolatilityScale() {
        return (float) volatilityScale;
    }

    public float getJitterScale() {
        return computeJitterScale(volatilityScale, fatigueLevel);
    }

    public float getFatigueLevel() {
        return (float) fatigueLevel;
    }

    public float getPostErrorSlowdown() {
        return (float) postErrorSlowdown;
    }

    public double getOvershootBase() {
        return composeAnchor(IDX_OVERSHOOT_BASE);
    }

    public double getOvershootGrowth() {
        return composeAnchor(IDX_OVERSHOOT_GROWTH);
    }

    public double getHeadDampingRatio() {
        return composeAnchor(IDX_HEAD_DAMPING);
    }

    public int exGaussianTicks(double mu, double sigma, double tau, int min, int max) {
        if (max <= min) return min;
        double pace = getPaceMultiplier();
        double vol = getVolatilityScale();
        return sampleExGaussianTicks(rng, mu * pace, Math.max(0.0, sigma * vol), Math.max(0.0, tau * vol), min, max);
    }

    public int exGaussianTicksUnpaced(double mu, double sigma, double tau, int min, int max) {
        if (max <= min) return min;
        double vol = getVolatilityScale();
        return sampleExGaussianTicks(rng, mu, Math.max(0.0, sigma * vol), Math.max(0.0, tau * vol), min, max);
    }

    public int pinkLogNormalTicks(double median, double sigma, int min, int max) {
        if (max <= min) return min;
        double medEff = Math.max(1.0e-4, median * getPaceMultiplier());
        double sigEff = Math.max(1.0e-4, sigma * getVolatilityScale());
        return sampleLogNormalTicks(rng, medEff, sigEff, min, max);
    }

    public long sampleTruncatedGaussianLong(double mean, double sigma, long min, long max) {
        return sampleTruncatedGaussianLong(rng, mean, sigma, min, max);
    }

    public double approachBiasedOffset(double approachDelta, double halfSpan) {
        return approachBiasedOffset(rng, approachDelta, halfSpan,
                composeAnchor(IDX_ENTRY_CONC_SCALE), composeAnchor(IDX_FACE_NOISE_CENTER_B), getJitterScale());
    }

    public float getDominantDir() {
        return (float) dominantDir;
    }
}
