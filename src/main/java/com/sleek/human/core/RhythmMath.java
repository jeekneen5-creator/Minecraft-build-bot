package com.sleek.human.core;

import java.util.Random;

/**
 * Pure, Minecraft-independent biomechanical timing engine mirroring {@code HumanRhythmEngine}:
 * 3 shared bounded Ornstein–Uhlenbeck latent factors (VITALITY, AROUSAL, STEADINESS),
 * 65–80% latent / 20–35% residual anchor variance split, additive soft-bounded drift for
 * signed/zero-centered anchors, tanh soft bounds, Marsaglia–Tsang Gamma/Beta samplers,
 * rejection-sampled ex-Gaussian / log-normal / truncated-Gaussian integer samplers,
 * and Beta(2.2, 3.4) entry-biased approach offset math.
 */
public final class RhythmMath {
    private static final int PINK_OCTAVES = 6;
    private static final int REJECTION_MAX_TRIES = 16;

    private static final int LAT_VITALITY = 0;
    private static final int LAT_AROUSAL = 1;
    private static final int LAT_STEADINESS = 2;
    private static final int NUM_LATENTS = 3;
    private static final double[] LATENT_THETA = {0.014, 0.022, 0.018};
    private static final double LATENT_BOUND_SD = 2.6;

    private static final double ENTRY_BETA_ALPHA_BASE = 2.2;
    private static final double ENTRY_BETA_BETA_BASE = 3.4;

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

        for (int i = 0; i < NUM_LATENTS; i++) {
            rawLatents[i] = rng.nextGaussian();
        }

        initAnchor(IDX_PACE_BIAS, (rng.nextDouble() - 0.5) * 0.14,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.160, 0.025, true, -0.14, 0.14);
        initAnchor(IDX_FACE_NOISE_CENTER_B, -0.060 + rng.nextGaussian() * 0.012,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.085, 0.030, true, -0.11, -0.015);
        initAnchor(IDX_ENTRY_CONC_SCALE, 0.85 + rng.nextDouble() * 0.35,
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_VOL_MEAN, 1.0,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.048, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_OVERSHOOT_BASE, 0.055 + rng.nextDouble() * 0.015,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.115, 0.050, true, 0.035, 0.095);
        initAnchor(IDX_OVERSHOOT_GROWTH, 1.18 + rng.nextDouble() * 0.10,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.060, 0.050, true, 1.05, 1.45);
        initAnchor(IDX_HEAD_DAMPING, 0.62 + rng.nextDouble() * 0.08,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{+1, 0}, 0.060, 0.055, true, 0.50, 0.78);

        for (int i = 0; i < PINK_OCTAVES; i++) {
            double v = rng.nextDouble() * 2.0 - 1.0;
            pinkRows[i] = v;
            pinkSum += v;
        }
        currentPink = Math.tanh(pinkSum / PINK_OCTAVES);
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
            rawMags[j] = Math.exp(Math.log(0.7) + rng.nextGaussian() * 0.30);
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
        double latentScale = (totalFracSd * Math.sqrt(latentVarShare)) / (normL2 * LATENT_BOUND_SD);
        for (int i = 0; i < NUM_LATENTS; i++) {
            anchorLoadings[idx][i] = norm[i] * latentScale;
        }
        residualScales[idx] = (totalFracSd * Math.sqrt(1.0 - latentVarShare)) / LATENT_BOUND_SD;
    }

    private double getLatent(int latIdx) {
        return softBound(rawLatents[latIdx], -LATENT_BOUND_SD, LATENT_BOUND_SD);
    }

    private void stepLatents(double dt) {
        for (int i = 0; i < NUM_LATENTS; i++) {
            double decay = Math.exp(-LATENT_THETA[i] * dt);
            double stepSigma = Math.sqrt(Math.max(0.0, 1.0 - decay * decay));
            rawLatents[i] = rawLatents[i] * decay + rng.nextGaussian() * stepSigma;
        }
    }

    private void stepResidual(int idx) {
        double decay = Math.exp(-residualThetas[idx]);
        double stepSigma = Math.sqrt(Math.max(0.0, 1.0 - decay * decay));
        rawResiduals[idx] = rawResiduals[idx] * decay + rng.nextGaussian() * stepSigma;
    }

    /**
     * Composes an anchor with multiplicative drift for positive scale anchors and additive
     * half-span drift for signed/negative bounded anchors (prevents stalling at 0 or sign flips).
     */
    public double composeAnchor(int idx) {
        double latentSum = anchorLoadings[idx][LAT_VITALITY] * getLatent(LAT_VITALITY)
                + anchorLoadings[idx][LAT_AROUSAL] * getLatent(LAT_AROUSAL)
                + anchorLoadings[idx][LAT_STEADINESS] * getLatent(LAT_STEADINESS);
        double residual = softBound(rawResiduals[idx], -LATENT_BOUND_SD, LATENT_BOUND_SD) * residualScales[idx];
        if (anchorHasBound[idx] && anchorLo[idx] < 0.0) {
            double halfSpan = 0.5 * (anchorHi[idx] - anchorLo[idx]);
            double val = anchorBases[idx] + halfSpan * (latentSum + residual);
            return softBound(val, anchorLo[idx], anchorHi[idx]);
        }
        double val = anchorBases[idx] * (1.0 + latentSum) * (1.0 + residual);
        if (anchorHasBound[idx]) {
            return softBound(val, anchorLo[idx], anchorHi[idx]);
        }
        return val;
    }

    public double composeSignedAnchorForTest(double base, double lo, double hi, double latentSum, double residual) {
        double halfSpan = 0.5 * (hi - lo);
        return softBound(base + halfSpan * (latentSum + residual), lo, hi);
    }

    public static double softBound(double x, double lo, double hi) {
        double mid = 0.5 * (lo + hi);
        double half = 0.5 * (hi - lo);
        if (half <= 1.0e-12) return mid;
        return mid + half * Math.tanh((x - mid) / half);
    }

    public double nextGamma(double shape) {
        if (shape <= 0.0) return 0.0;
        if (shape < 1.0) {
            double u = Math.max(1.0e-12, rng.nextDouble());
            return nextGamma(shape + 1.0) * Math.pow(u, 1.0 / shape);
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

    public double nextBeta(double alpha, double beta) {
        double x = nextGamma(alpha);
        double y = nextGamma(beta);
        double sum = x + y;
        return sum > 1.0e-12 ? (x / sum) : (alpha / (alpha + beta));
    }

    public float nextPinkNoise() {
        pinkCounter++;
        int changed = Integer.numberOfTrailingZeros(pinkCounter);
        if (changed < PINK_OCTAVES) {
            double nextVal = rng.nextDouble() * 2.0 - 1.0;
            pinkSum = pinkSum - pinkRows[changed] + nextVal;
            pinkRows[changed] = nextVal;
        }
        double white = rng.nextGaussian() * 0.14;
        currentPink = Math.tanh((pinkSum / PINK_OCTAVES) * 0.85 + white);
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
        if (inBurst) {
            flowWarmth = Math.min(0.09, flowWarmth + 0.014);
        } else {
            flowWarmth *= 0.65;
        }
        double volMean = composeAnchor(IDX_VOL_MEAN);
        volatilityScale = softBound(volatilityScale + (volMean - volatilityScale) * 0.14 + rng.nextGaussian() * 0.065, 0.78, 1.32);
        if (postErrorSlowdown > 0.005) {
            postErrorSlowdown *= 0.56;
        } else {
            postErrorSlowdown = 0.0;
        }
        fatigueLevel = softBound(fatigueLevel + 0.00055, 0.0, 0.28);
    }

    public void recordMicroError() {
        flowWarmth *= 0.35;
        postErrorSlowdown = Math.min(0.28, postErrorSlowdown + 0.12 + rng.nextDouble() * 0.10);
        volatilityScale = softBound(volatilityScale + 0.08, 0.78, 1.32);
    }

    public void recordRestTicks(int ticks) {
        if (ticks <= 0) return;
        flowWarmth *= (ticks > 15 ? 0.25 : 0.70);
        if (ticks >= 12) postErrorSlowdown *= 0.45;
        fatigueLevel = Math.max(0.0, fatigueLevel - Math.min(0.28, ticks / 6000.0));
        if (ticks >= 40) nextPinkNoise();
    }

    public void resetSessionFatigue() {
        fatigueLevel = 0.0;
        flowWarmth = 0.0;
        postErrorSlowdown = 0.0;
        volatilityScale = composeAnchor(IDX_VOL_MEAN);
    }

    public float getPaceMultiplier() {
        double wave = currentPink * 0.13;
        return (float) softBound(1.0 + composeAnchor(IDX_PACE_BIAS) + wave + fatigueLevel + postErrorSlowdown - flowWarmth, 0.78, 1.52);
    }

    public float getPaceBias() {
        return (float) composeAnchor(IDX_PACE_BIAS);
    }

    public float getVolatilityScale() {
        return (float) volatilityScale;
    }

    public float getJitterScale() {
        return (float) softBound(volatilityScale + fatigueLevel * 0.45, 0.78, 1.48);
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
        return sampleExGaussianRejection(mu * pace, Math.max(0.0, sigma * vol), Math.max(0.0, tau * vol), min, max);
    }

    public int exGaussianTicksUnpaced(double mu, double sigma, double tau, int min, int max) {
        if (max <= min) return min;
        double vol = getVolatilityScale();
        return sampleExGaussianRejection(mu, Math.max(0.0, sigma * vol), Math.max(0.0, tau * vol), min, max);
    }

    private int sampleExGaussianRejection(double muEff, double sigEff, double tauEff, int min, int max) {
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

    public int pinkLogNormalTicks(double median, double sigma, int min, int max) {
        if (max <= min) return min;
        double medEff = Math.max(1.0e-4, median * getPaceMultiplier());
        double sigEff = Math.max(1.0e-4, sigma * getVolatilityScale());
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

    public long sampleTruncatedGaussianLong(double mean, double sigma, long min, long max) {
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
     * Fitts'-Law approach-biased face hit offset matching {@code HumanRhythmEngine.approachBiasedOffset}:
     * Beta(2.2 * c, 3.4 * c) entry-side skew + session-biased Gaussian noise, tanh soft-bounded.
     */
    public double approachBiasedOffset(double approachDelta, double halfSpan) {
        if (halfSpan <= 1.0e-6) return 0.0;
        double entryOffset = 0.0;
        if (Math.abs(approachDelta) > 1.0e-4) {
            double entryConcScale = composeAnchor(IDX_ENTRY_CONC_SCALE);
            double betaDraw = nextBeta(ENTRY_BETA_ALPHA_BASE * entryConcScale, ENTRY_BETA_BETA_BASE * entryConcScale);
            double dir = Math.signum(approachDelta);
            double entryStrength = Math.tanh(Math.abs(approachDelta) * 0.65);
            entryOffset = dir * betaDraw * (halfSpan * 0.60) * entryStrength;
        }
        double spanRatio = Math.min(1.0, halfSpan / 0.28);
        double noiseCenter = composeAnchor(IDX_FACE_NOISE_CENTER_B) * spanRatio;
        double noiseSigma = 0.34 * getJitterScale() * halfSpan;
        double noise = noiseCenter + rng.nextGaussian() * noiseSigma;
        return softBound(entryOffset + noise, -halfSpan, halfSpan);
    }

    public float getDominantDir() {
        return (float) dominantDir;
    }
}
