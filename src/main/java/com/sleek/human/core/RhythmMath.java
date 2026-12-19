package com.sleek.human.core;

import java.util.Random;

/**
 * Pure, Minecraft-independent biomechanical timing, 1/f pink-noise flow, ex-Gaussian / log-normal
 * latency, stochastic volatility clustering, post-error slowing, and full 43-anchor drifting
 * per-session personality engine shared directly by {@code HumanRhythmEngine}:
 * - 3 shared bounded Ornstein–Uhlenbeck latent factors (VITALITY, AROUSAL, STEADINESS)
 *   scaled by the true bounded stationary SD (0.890)
 * - 65–80% latent / 20–35% residual anchor variance split with per-session sign ties
 * - Additive soft-bounded drift for signed/zero-centered anchors
 * - Tanh soft bounds, Marsaglia–Tsang Gamma/Beta samplers, rejection-sampled discrete timers
 * - Non-saturating exponential approach dynamics and Beta(2.2, 3.4) entry-biased face offset math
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
    public static final double ENTRY_BETA_BETA_BASE = 3.4; // exact mean = 2.2 / 5.6 = 0.392857

    // Complete 43-anchor session personality schema
    public static final int IDX_HANDEDNESS_ASYM = 0;
    public static final int IDX_BOW_RATIO = 1;
    public static final int IDX_BOW_DEG_PER_UNIT = 2;
    public static final int IDX_PACE_BIAS = 3;
    public static final int IDX_SCROLL_PREF_BIAS = 4;
    public static final int IDX_SPRINT_JUMP_HABIT = 5;
    public static final int IDX_TOGGLE_SPRINT_PROB = 6;
    public static final int IDX_RECOIL_MAG_X_COUNTS = 7;
    public static final int IDX_RECOIL_Y_COUNTS = 8;
    public static final int IDX_WARMUP_CEILING = 9;
    public static final int IDX_WARMUP_LENGTH = 10;
    public static final int IDX_ERROR_CEILING = 11;
    public static final int IDX_ERROR_MAGNITUDE = 12;
    public static final int IDX_ERROR_DECAY_ACTIONS = 13;
    public static final int IDX_FATIGUE_SLOPE = 14;
    public static final int IDX_FATIGUE_CEILING = 15;
    public static final int IDX_REST_RECOVERY_TAU = 16;
    public static final int IDX_VOL_MEAN = 17;
    public static final int IDX_VOL_LO_OFFSET = 18;
    public static final int IDX_VOL_HI_OFFSET = 19;
    public static final int IDX_VOL_THETA = 20;
    public static final int IDX_VOL_SIGMA = 21;
    public static final int IDX_SWITCH_SIMPLE_SCALE = 22;
    public static final int IDX_SWITCH_COMPLEX_SCALE = 23;
    public static final int IDX_HEAD_DAMPING = 24;
    public static final int IDX_HEAD_OMEGA_SCALE = 25;
    public static final int IDX_AIM_END_BIAS_YAW_DEG = 26;
    public static final int IDX_AIM_END_BIAS_PITCH_DEG = 27;
    public static final int IDX_WP_PERTURB_SCALE = 28;
    public static final int IDX_WP_LATERAL_BIAS = 29;
    public static final int IDX_BACKTRACK_PROB = 30;
    public static final int IDX_ROUTE_TEMP = 31;
    public static final int IDX_ROUTE_NOISE_SCALE = 32;
    public static final int IDX_WALK_YAW_BIAS_DEG = 33;
    public static final int IDX_WALK_PITCH_BIAS_DEG = 34;
    public static final int IDX_ENTRY_CONC_SCALE = 35;
    public static final int IDX_FACE_NOISE_CENTER_B = 36;
    public static final int IDX_SLOT4_MEDIAN_TICKS = 37;
    public static final int IDX_SLOT4_SIGMA = 38;
    public static final int IDX_HOME_MEDIAN_TICKS = 39;
    public static final int IDX_HOME_SIGMA = 40;
    public static final int IDX_OVERSHOOT_BASE = 41;
    public static final int IDX_OVERSHOOT_GROWTH = 42;
    public static final int NUM_ANCHORS = 43;

    private static final int[] ACTION_ANCHOR_INDICES = new int[]{
            IDX_PACE_BIAS, IDX_SCROLL_PREF_BIAS, IDX_SPRINT_JUMP_HABIT, IDX_TOGGLE_SPRINT_PROB,
            IDX_WARMUP_CEILING, IDX_WARMUP_LENGTH,
            IDX_ERROR_CEILING, IDX_ERROR_MAGNITUDE, IDX_ERROR_DECAY_ACTIONS,
            IDX_FATIGUE_SLOPE, IDX_FATIGUE_CEILING, IDX_REST_RECOVERY_TAU,
            IDX_VOL_MEAN, IDX_VOL_LO_OFFSET, IDX_VOL_HI_OFFSET, IDX_VOL_THETA, IDX_VOL_SIGMA,
            IDX_SWITCH_SIMPLE_SCALE, IDX_SWITCH_COMPLEX_SCALE,
            IDX_ENTRY_CONC_SCALE, IDX_FACE_NOISE_CENTER_B,
            IDX_SLOT4_MEDIAN_TICKS, IDX_SLOT4_SIGMA, IDX_HOME_MEDIAN_TICKS, IDX_HOME_SIGMA
    };
    private static final int[] LOOK_ANCHOR_INDICES = new int[]{
            IDX_HANDEDNESS_ASYM, IDX_BOW_RATIO, IDX_BOW_DEG_PER_UNIT,
            IDX_RECOIL_MAG_X_COUNTS, IDX_RECOIL_Y_COUNTS,
            IDX_HEAD_DAMPING, IDX_HEAD_OMEGA_SCALE,
            IDX_AIM_END_BIAS_YAW_DEG, IDX_AIM_END_BIAS_PITCH_DEG,
            IDX_OVERSHOOT_BASE, IDX_OVERSHOOT_GROWTH
    };
    private static final int[] NAV_ANCHOR_INDICES = new int[]{
            IDX_WP_PERTURB_SCALE, IDX_WP_LATERAL_BIAS, IDX_BACKTRACK_PROB,
            IDX_ROUTE_TEMP, IDX_ROUTE_NOISE_SCALE,
            IDX_WALK_YAW_BIAS_DEG, IDX_WALK_PITCH_BIAS_DEG
    };

    private final Random rng;

    private double sessionDominantDir = 1.0; // dimensionless sign {-1, +1}
    private final double[] latentTheta = new double[NUM_LATENTS];
    private final double[] rawLatents = new double[NUM_LATENTS];
    private final double[] anchorBases = new double[NUM_ANCHORS];
    private final double[][] anchorNormLoadings = new double[NUM_ANCHORS][NUM_LATENTS];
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
    private double posturalPhase = 0.0;

    public RhythmMath() {
        this(new Random());
    }

    public RhythmMath(Random rng) {
        this.rng = rng;
        resetSessionPersonality();
    }

    /**
     * Draws a fresh set of all 43 per-session biomechanical anchors, latent OU factors,
     * pink-noise history, and motor states so reconnecting never reuses a prior session signature.
     */
    public synchronized void resetSessionPersonality() {
        resetSessionPersonalityWithDrawRng(this.rng);
    }

    /**
     * Draws a reproducible per-server/main-account biomechanical persona from {@code personaSeed}
     * (keeping handedness, wrist-bow sign, recoil direction, and baseline anchors consistent across
     * reconnects to the same SMP) while leaving the live runtime RNG independent.
     */
    public synchronized void resetSessionPersonality(long personaSeed) {
        resetSessionPersonalityWithDrawRng(new Random(personaSeed));
    }

    private void resetSessionPersonalityWithDrawRng(Random drawRng) {
        sessionDominantDir = drawRng.nextBoolean() ? 1.0 : -1.0;

        latentTheta[LAT_VITALITY] = 0.009 + drawRng.nextDouble() * 0.006;   // [0.009, 0.015]
        latentTheta[LAT_AROUSAL] = 0.015 + drawRng.nextDouble() * 0.009;    // [0.015, 0.024]
        latentTheta[LAT_STEADINESS] = 0.011 + drawRng.nextDouble() * 0.008; // [0.011, 0.019]
        for (int i = 0; i < NUM_LATENTS; i++) {
            rawLatents[i] = drawRng.nextGaussian();
        }

        double handednessAsym = nextLogNormalRaw(drawRng, 0.068, 0.22);
        double bowRatio = softBound(drawRng.nextGaussian() * 0.11, -0.26, 0.26);
        double bowDegPerUnit = nextLogNormalRaw(drawRng, 0.14, 0.18);
        double paceBias = softBound(drawRng.nextGaussian() * 0.045, -0.10, 0.10);
        double scrollPrefBias = softBound(drawRng.nextGaussian() * 0.08, -0.18, 0.18);
        double sprintJumpHabit = 0.56 + nextBeta(drawRng, 2.4, 2.0) * 0.34;
        double toggleSprintProb = 0.22 + nextBeta(drawRng, 1.8, 1.8) * 0.56;

        double recoilMagXCounts = nextLogNormalRaw(drawRng, 0.24, 0.22);
        double recoilYCounts = nextLogNormalRaw(drawRng, 0.26, 0.20);

        double warmUpCeiling = nextLogNormalRaw(drawRng, 0.092, 0.18);
        double warmUpLength = nextLogNormalRaw(drawRng, 6.5, 0.28);

        double errorCeiling = nextLogNormalRaw(drawRng, 0.29, 0.18);
        double errorMagnitude = nextLogNormalRaw(drawRng, 0.16, 0.22);
        double errorDecayActions = nextLogNormalRaw(drawRng, 1.85, 0.20);

        double fatigueSlope = nextLogNormalRaw(drawRng, 0.00055, 0.28);
        double fatigueCeiling = nextLogNormalRaw(drawRng, 0.275, 0.20);
        double restRecoveryTau = nextLogNormalRaw(drawRng, 5600.0, 0.22);

        double volMean = nextLogNormalRaw(drawRng, 1.0, 0.045);
        double volLoOffset = nextLogNormalRaw(drawRng, 0.22, 0.16);
        double volHiOffset = nextLogNormalRaw(drawRng, 0.32, 0.16);
        double volTheta = nextLogNormalRaw(drawRng, 0.14, 0.18);
        double volSigma = nextLogNormalRaw(drawRng, 0.065, 0.16);

        double switchSimpleScale = nextLogNormalRaw(drawRng, 1.0, 0.18);
        double switchComplexScale = nextLogNormalRaw(drawRng, 1.0, 0.20);

        double headDamping = softBound(0.64 + drawRng.nextGaussian() * 0.045, 0.54, 0.74);
        double headOmegaScale = nextLogNormalRaw(drawRng, 1.0, 0.12);
        double aimEndBiasYawDeg = -sessionDominantDir * nextLogNormalRaw(drawRng, 0.09, 0.30);
        double aimEndBiasPitchDeg = softBound(0.04 + drawRng.nextGaussian() * 0.07, -0.18, 0.22);

        double wpPerturbScale = nextLogNormalRaw(drawRng, 0.135, 0.22);
        double wpLateralBias = softBound(sessionDominantDir * 0.024 + drawRng.nextGaussian() * 0.016, -0.065, 0.065);
        double backtrackProb = nextLogNormalRaw(drawRng, 0.045, 0.28);
        double routeTemp = nextLogNormalRaw(drawRng, 0.38, 0.25);
        double routeNoiseScale = nextLogNormalRaw(drawRng, 0.30, 0.20);
        double walkYawBiasDeg = softBound(sessionDominantDir * 0.18 + drawRng.nextGaussian() * 0.14, -0.55, 0.55);
        double walkPitchBiasDeg = softBound(0.25 + drawRng.nextGaussian() * 0.35, -0.90, 1.40);

        double entryConcScale = nextLogNormalRaw(drawRng, 1.0, 0.12);
        double faceNoiseCenterB = softBound(sessionDominantDir * 0.036 + drawRng.nextGaussian() * 0.018, -0.085, 0.085);

        double slot4MedianTicks = nextLogNormalRaw(drawRng, 0.6354, 0.06);
        double slot4Sigma = nextLogNormalRaw(drawRng, 0.5984, 0.05);
        double homeMedianTicks = nextLogNormalRaw(drawRng, 0.340, 0.06);
        double homeSigma = nextLogNormalRaw(drawRng, 0.500, 0.05);

        double overshootBase = softBound(nextLogNormalRaw(drawRng, 0.060, 0.30), 0.035, 0.095);
        double overshootGrowth = softBound(nextLogNormalRaw(drawRng, 1.30, 0.09), 1.05, 1.45);

        // Shared per-session sign ties for coupled biomechanical pairs
        int bowSteadinessSign = drawRng.nextBoolean() ? 1 : -1;
        int recoilArousalSign = drawRng.nextBoolean() ? 1 : -1;

        for (int i = 0; i < NUM_ANCHORS; i++) {
            for (int j = 0; j < NUM_LATENTS; j++) {
                anchorNormLoadings[i][j] = 0.0;
                anchorLoadings[i][j] = 0.0;
            }
        }

        initAnchor(IDX_HANDEDNESS_ASYM, handednessAsym,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{0, 0}, 0.085, 0.045, false, 0.0, 0.0, drawRng);
        initAnchorWeighted(IDX_BOW_RATIO, bowRatio,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new double[]{0.30, 0.70},
                new int[]{bowSteadinessSign, 0}, 0.140, 0.045, true, -0.32, 0.32, drawRng);
        initAnchor(IDX_BOW_DEG_PER_UNIT, bowDegPerUnit,
                new int[]{LAT_STEADINESS}, new int[]{bowSteadinessSign}, 0.085, 0.045, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_PACE_BIAS, paceBias,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.160, 0.025, true, -0.14, 0.14, drawRng);
        initAnchor(IDX_SCROLL_PREF_BIAS, scrollPrefBias,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.140, 0.025, true, -0.24, 0.24, drawRng);
        initAnchor(IDX_SPRINT_JUMP_HABIT, sprintJumpHabit,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.065, 0.025, true, 0.45, 0.94, drawRng);
        initAnchor(IDX_TOGGLE_SPRINT_PROB, toggleSprintProb,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.095, 0.025, true, 0.12, 0.88, drawRng);

        initAnchor(IDX_RECOIL_MAG_X_COUNTS, recoilMagXCounts,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{0, recoilArousalSign}, 0.100, 0.050, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_RECOIL_Y_COUNTS, recoilYCounts,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{0, recoilArousalSign}, 0.100, 0.050, false, 0.0, 0.0, drawRng);

        initAnchor(IDX_WARMUP_CEILING, warmUpCeiling,
                new int[]{LAT_VITALITY}, new int[]{0}, 0.090, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_WARMUP_LENGTH, warmUpLength,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.105, 0.030, false, 0.0, 0.0, drawRng);

        initAnchor(IDX_ERROR_CEILING, errorCeiling,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.090, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_ERROR_MAGNITUDE, errorMagnitude,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, +1}, 0.105, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_ERROR_DECAY_ACTIONS, errorDecayActions,
                new int[]{LAT_VITALITY}, new int[]{0}, 0.090, 0.030, false, 0.0, 0.0, drawRng);

        initAnchor(IDX_FATIGUE_SLOPE, fatigueSlope,
                new int[]{LAT_VITALITY}, new int[]{-1}, 0.160, 0.025, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_FATIGUE_CEILING, fatigueCeiling,
                new int[]{LAT_VITALITY}, new int[]{-1}, 0.090, 0.025, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_REST_RECOVERY_TAU, restRecoveryTau,
                new int[]{LAT_VITALITY}, new int[]{-1}, 0.095, 0.025, false, 0.0, 0.0, drawRng);

        initAnchor(IDX_VOL_MEAN, volMean,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.048, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_VOL_LO_OFFSET, volLoOffset,
                new int[]{LAT_AROUSAL}, new int[]{0}, 0.085, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_VOL_HI_OFFSET, volHiOffset,
                new int[]{LAT_AROUSAL}, new int[]{0}, 0.085, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_VOL_THETA, volTheta,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_VOL_SIGMA, volSigma,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0, drawRng);

        initAnchor(IDX_SWITCH_SIMPLE_SCALE, switchSimpleScale,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.095, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_SWITCH_COMPLEX_SCALE, switchComplexScale,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.095, 0.030, false, 0.0, 0.0, drawRng);

        initAnchor(IDX_HEAD_DAMPING, headDamping,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{+1, 0}, 0.060, 0.055, true, 0.50, 0.78, drawRng);
        initAnchor(IDX_HEAD_OMEGA_SCALE, headOmegaScale,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.075, 0.050, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_AIM_END_BIAS_YAW_DEG, aimEndBiasYawDeg,
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.130, 0.050, true, -0.32, 0.32, drawRng);
        initAnchor(IDX_AIM_END_BIAS_PITCH_DEG, aimEndBiasPitchDeg,
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.130, 0.050, true, -0.26, 0.30, drawRng);

        initAnchor(IDX_WP_PERTURB_SCALE, wpPerturbScale,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{-1, 0}, 0.105, 0.055, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_WP_LATERAL_BIAS, wpLateralBias,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.140, 0.050, true, -0.085, 0.085, drawRng);
        initAnchor(IDX_BACKTRACK_PROB, backtrackProb,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.105, 0.055, true, 0.008, 0.12, drawRng);
        initAnchor(IDX_ROUTE_TEMP, routeTemp,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.115, 0.055, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_ROUTE_NOISE_SCALE, routeNoiseScale,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.105, 0.055, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_WALK_YAW_BIAS_DEG, walkYawBiasDeg,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.140, 0.050, true, -0.80, 0.80, drawRng);
        initAnchor(IDX_WALK_PITCH_BIAS_DEG, walkPitchBiasDeg,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.140, 0.050, true, -1.20, 1.80, drawRng);

        initAnchor(IDX_ENTRY_CONC_SCALE, entryConcScale,
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_FACE_NOISE_CENTER_B, faceNoiseCenterB,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.085, 0.030, true, -0.095, 0.095, drawRng);

        initAnchor(IDX_SLOT4_MEDIAN_TICKS, slot4MedianTicks,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.055, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_SLOT4_SIGMA, slot4Sigma,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.050, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_HOME_MEDIAN_TICKS, homeMedianTicks,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.055, 0.030, false, 0.0, 0.0, drawRng);
        initAnchor(IDX_HOME_SIGMA, homeSigma,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.050, 0.030, false, 0.0, 0.0, drawRng);

        initAnchor(IDX_OVERSHOOT_BASE, overshootBase,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.115, 0.050, true, 0.035, 0.095, drawRng);
        initAnchor(IDX_OVERSHOOT_GROWTH, overshootGrowth,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.060, 0.050, true, 1.05, 1.45, drawRng);

        pinkCounter = 0;
        pinkSum = 0.0;
        for (int i = 0; i < PINK_OCTAVES; i++) {
            double v = drawRng.nextDouble() * 2.0 - 1.0;
            pinkRows[i] = v;
            pinkSum += v;
        }
        currentPink = Math.tanh(pinkSum / PINK_OCTAVES);
        flowWarmth = 0.0;
        fatigueLevel = 0.0;
        volatilityScale = composeAnchor(IDX_VOL_MEAN);
        postErrorSlowdown = 0.0;
        posturalPhase = drawRng.nextDouble() * Math.PI * 2.0;
    }

    private void initAnchor(int idx, double base, int[] latents, int[] fixedSigns,
                            double totalFracSd, double residTheta,
                            boolean hasBound, double lo, double hi) {
        initAnchor(idx, base, latents, fixedSigns, totalFracSd, residTheta, hasBound, lo, hi, rng);
    }

    private void initAnchor(int idx, double base, int[] latents, int[] fixedSigns,
                            double totalFracSd, double residTheta,
                            boolean hasBound, double lo, double hi, Random drawRng) {
        double[] rawMags = new double[latents.length];
        for (int j = 0; j < latents.length; j++) {
            rawMags[j] = nextLogNormalRaw(drawRng, 0.7, 0.30);
        }
        initAnchorWeighted(idx, base, latents, rawMags, fixedSigns, totalFracSd, residTheta, hasBound, lo, hi, drawRng);
    }

    private void initAnchorWeighted(int idx, double base, int[] latents, double[] rawMags, int[] fixedSigns,
                                    double totalFracSd, double residTheta,
                                    boolean hasBound, double lo, double hi, Random drawRng) {
        anchorBases[idx] = base;
        residualThetas[idx] = residTheta;
        rawResiduals[idx] = drawRng.nextGaussian();
        anchorHasBound[idx] = hasBound;
        anchorLo[idx] = lo;
        anchorHi[idx] = hi;

        double magSum = 0.0;
        for (double m : rawMags) {
            magSum += Math.abs(m);
        }
        double normSq = 0.0;
        for (int j = 0; j < latents.length; j++) {
            int lat = latents[j];
            double sign = fixedSigns[j] != 0 ? fixedSigns[j] : (drawRng.nextBoolean() ? 1.0 : -1.0);
            double u = sign * (Math.abs(rawMags[j]) / magSum);
            anchorNormLoadings[idx][lat] = u;
            normSq += u * u;
        }
        double normL2 = Math.sqrt(Math.max(1.0e-12, normSq));
        // Target latent variance share strictly inside [0.69, 0.77] (within 65-80% latent / 20-35% residual)
        double latentVarShare = 0.69 + drawRng.nextDouble() * 0.08;
        double latentScale = (totalFracSd * Math.sqrt(latentVarShare)) / (normL2 * LATENT_BOUNDED_SD);
        for (int i = 0; i < NUM_LATENTS; i++) {
            anchorLoadings[idx][i] = anchorNormLoadings[idx][i] * latentScale;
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

    private void stepResiduals(int[] indices) {
        for (int idx : indices) {
            rawResiduals[idx] = stepOrnsteinUhlenbeck(rawResiduals[idx], residualThetas[idx], 1.0, rng);
        }
    }

    private void evolveVolatility(double externalPush) {
        volatilityScale = stepVolatility(
                volatilityScale,
                composeAnchor(IDX_VOL_MEAN),
                composeAnchor(IDX_VOL_LO_OFFSET),
                composeAnchor(IDX_VOL_HI_OFFSET),
                composeAnchor(IDX_VOL_THETA),
                composeAnchor(IDX_VOL_SIGMA),
                currentPink,
                externalPush,
                rng
        );
    }

    public double composeAnchor(int idx) {
        double latentSum = anchorLoadings[idx][LAT_VITALITY] * getLatent(LAT_VITALITY)
                + anchorLoadings[idx][LAT_AROUSAL] * getLatent(LAT_AROUSAL)
                + anchorLoadings[idx][LAT_STEADINESS] * getLatent(LAT_STEADINESS);
        double residual = softBound(rawResiduals[idx], -LATENT_BOUND_SD, LATENT_BOUND_SD) * residualScales[idx];
        return composeBoundedAnchor(anchorBases[idx], latentSum, residual,
                anchorHasBound[idx], anchorLo[idx], anchorHi[idx]);
    }

    public boolean hasAnchorBound(int idx) {
        return anchorHasBound[idx];
    }

    public double getAnchorLo(int idx) {
        return anchorLo[idx];
    }

    public double getAnchorHi(int idx) {
        return anchorHi[idx];
    }

    public double composeSignedAnchorForTest(double base, double lo, double hi, double latentSum, double residual) {
        return composeBoundedAnchor(base, latentSum, residual, true, lo, hi);
    }

    // -------------------------------------------------------------------------
    // Static pure primitives shared directly across controllers & tests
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

    public static double stepPostErrorImpulse(double current, double errorMagnitude,
                                              double errorCeiling, Random rng) {
        double impulse = errorMagnitude * Math.exp(rng.nextGaussian() * 0.22);
        double approachFrac = 1.0 - Math.exp(-impulse / Math.max(0.06, errorCeiling));
        return current + (errorCeiling - current) * approachFrac;
    }

    public static double stepPostErrorDecay(double current, double errorDecayActions) {
        return current * Math.exp(-1.0 / Math.max(0.8, errorDecayActions));
    }

    public static double stepFatigue(double current, double fatigueSlope, double fatigueCeiling) {
        double fatRate = fatigueSlope / Math.max(0.08, fatigueCeiling);
        return current + (fatigueCeiling - current) * (1.0 - Math.exp(-fatRate));
    }

    public static float computePaceMultiplier(double paceBias, double currentPink,
                                              double fatigueLevel, double postErrorSlowdown,
                                              double flowWarmth) {
        double wave = currentPink * 0.13;
        return (float) softBound(1.0 + paceBias + wave + fatigueLevel + postErrorSlowdown - flowWarmth, 0.74, 1.58);
    }

    public static float computeJitterScale(double volatilityScale, double fatigueLevel) {
        return (float) softBound(volatilityScale + fatigueLevel * 0.35, 0.74, 1.54);
    }

    public static double computePinkNoiseSample(double pinkSum, Random rng) {
        double white = rng.nextGaussian() * 0.14;
        return Math.tanh((pinkSum / PINK_OCTAVES) * 0.85 + white);
    }

    public static float computeClickRecoilProb(double arousal, double steadiness, double fatigueLevel) {
        double raw = 0.38 + 0.08 * arousal - 0.06 * steadiness + fatigueLevel * 0.32;
        return (float) softBound(raw, 0.22, 0.62);
    }

    public static float computeOrthoNudgeProb(double arousal, double steadiness, double fatigueLevel) {
        double raw = 0.31 + 0.06 * arousal - 0.05 * steadiness + fatigueLevel * 0.24;
        return (float) softBound(raw, 0.16, 0.52);
    }

    /**
     * Latent-coupled accidental block-misplace probability (centered ~1.8%, higher when rushed/fatigued or unsteady).
     */
    public static float computeMisplaceMistakeProb(double arousal, double steadiness, double fatigueLevel) {
        double raw = 0.018 + 0.004 * arousal - 0.0045 * steadiness + fatigueLevel * 0.028;
        return (float) softBound(raw, 0.007, 0.038);
    }

    /**
     * Latent-coupled ±1 hotbar hotkey-slip probability (centered ~1.8% near slots, ~1.3% far slots).
     */
    public static float computeHotbarSlipProb(boolean nearSlot, double arousal, double steadiness, double fatigueLevel) {
        double base = nearSlot ? 0.018 : 0.013;
        double raw = base + 0.0035 * arousal - 0.003 * steadiness + fatigueLevel * 0.022;
        return (float) softBound(raw, 0.005, 0.035);
    }

    /**
     * Latent-coupled scroll-wheel 1-notch overshoot probability (centered ~3.2%).
     */
    public static float computeScrollOvershootProb(double arousal, double steadiness, double fatigueLevel) {
        double raw = 0.032 + 0.007 * arousal - 0.006 * steadiness + fatigueLevel * 0.036;
        return (float) softBound(raw, 0.012, 0.068);
    }

    /**
     * Modulates discretionary pause frequency/duration based on latent vitality, arousal, and fatigue
     * (< 1.0 = slightly fewer/shorter breaks when energetic; > 1.0 = more frequent/longer breaks when tired).
     */
    public static float computePauseScale(double vitality, double arousal, double fatigueLevel) {
        double raw = 1.0 - 0.12 * vitality - 0.05 * arousal + fatigueLevel * 0.95;
        return (float) softBound(raw, 0.72, 1.55);
    }

    // -------------------------------------------------------------------------
    // Unified 43-anchor instance API (shared directly by HumanRhythmEngine & tests)
    // -------------------------------------------------------------------------

    public double nextGamma(double shape) {
        return nextGamma(rng, shape);
    }

    public double nextBeta(double alpha, double beta) {
        return nextBeta(rng, alpha, beta);
    }

    public void driftActionParams() {
        stepLatents(1.0);
        stepResiduals(ACTION_ANCHOR_INDICES);
    }

    public void driftLookParams() {
        stepLatents(0.35);
        stepResiduals(LOOK_ANCHOR_INDICES);
    }

    public void driftNavigationParams() {
        stepLatents(0.35);
        stepResiduals(NAV_ANCHOR_INDICES);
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
        nextPinkNoise();
        driftActionParams();
        flowWarmth = stepFlowWarmth(flowWarmth, inBurst,
                composeAnchor(IDX_WARMUP_LENGTH),
                composeAnchor(IDX_WARMUP_CEILING),
                rng);
        evolveVolatility(0.0);
        postErrorSlowdown = stepPostErrorDecay(postErrorSlowdown, composeAnchor(IDX_ERROR_DECAY_ACTIONS));
        fatigueLevel = stepFatigue(fatigueLevel,
                composeAnchor(IDX_FATIGUE_SLOPE),
                composeAnchor(IDX_FATIGUE_CEILING));
    }

    public void recordMicroError() {
        driftActionParams();
        flowWarmth *= Math.exp(-1.05);
        postErrorSlowdown = stepPostErrorImpulse(postErrorSlowdown,
                composeAnchor(IDX_ERROR_MAGNITUDE),
                composeAnchor(IDX_ERROR_CEILING),
                rng);
        evolveVolatility(0.07 + nextGamma(2.0) * 0.015);
    }

    public void recordRestTicks(int ticks) {
        if (ticks <= 0) return;
        double restRecoveryTau = composeAnchor(IDX_REST_RECOVERY_TAU);
        flowWarmth *= Math.exp(-ticks / 12.0);
        postErrorSlowdown *= Math.exp(-ticks / 18.0);
        fatigueLevel *= Math.exp(-ticks / Math.max(600.0, restRecoveryTau));
        if (ticks >= 40) {
            nextPinkNoise();
            driftActionParams();
        } else {
            stepLatents(Math.min(1.0, ticks / 40.0) * 0.35);
        }
    }

    public void resetSessionFatigue() {
        fatigueLevel *= Math.exp(-4.5);
        flowWarmth *= Math.exp(-4.5);
        postErrorSlowdown *= Math.exp(-4.5);
        evolveVolatility(0.0);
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

    public double getErrorCeiling() {
        return composeAnchor(IDX_ERROR_CEILING);
    }

    public int materialSwitchCostTicks(boolean isComplexBlock) {
        double scale = isComplexBlock ? composeAnchor(IDX_SWITCH_COMPLEX_SCALE) : composeAnchor(IDX_SWITCH_SIMPLE_SCALE);
        double mu = (isComplexBlock ? 2.4 : 1.1) * scale;
        double sigma = (isComplexBlock ? 0.85 : 0.55) * Math.sqrt(scale);
        double tau = (isComplexBlock ? 1.4 : 0.75) * scale;
        return exGaussianTicks(mu, sigma, tau, 0, isComplexBlock ? 7 : 4);
    }

    public int layerTransitionBreathTicks() {
        int ticks = exGaussianTicks(7.5, 2.2, 3.4, 4, 20);
        recordRestTicks(ticks);
        return ticks;
    }

    public int chunkCompletionBreathTicks() {
        int ticks = exGaussianTicks(5.2, 1.6, 2.4, 3, 14);
        recordRestTicks(ticks);
        return ticks;
    }

    public int hotkeyReachPreDelayTicks(int targetSlot, boolean urgent) {
        if (urgent || targetSlot < 0 || targetSlot >= 9) return 0;
        if (targetSlot <= 3) {
            return pinkLogNormalTicks(composeAnchor(IDX_HOME_MEDIAN_TICKS), composeAnchor(IDX_HOME_SIGMA), 0, 1);
        }
        if (targetSlot == 4) {
            return pinkLogNormalTicks(composeAnchor(IDX_SLOT4_MEDIAN_TICKS), composeAnchor(IDX_SLOT4_SIGMA), 0, 2);
        }
        double mu = 1.25 + (targetSlot - 5) * 0.28;
        return exGaussianTicks(mu, 0.45, 0.55, 1, 3);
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

    public int exponentialTicks(double mean, int min, int max) {
        return sampleExponentialTicks(rng, mean, min, max);
    }

    public long sampleTruncatedGaussianLong(double mean, double sigma, long min, long max) {
        return sampleTruncatedGaussianLong(rng, mean, sigma, min, max);
    }

    public double approachBiasedOffset(double approachDelta, double halfSpan) {
        return approachBiasedOffset(rng, approachDelta, halfSpan,
                composeAnchor(IDX_ENTRY_CONC_SCALE), composeAnchor(IDX_FACE_NOISE_CENTER_B), getJitterScale());
    }

    public float nextPosturalWave(float stepRad) {
        posturalPhase += stepRad * (0.85 + rng.nextDouble() * 0.30);
        if (posturalPhase > Math.PI * 200.0) {
            posturalPhase -= Math.PI * 200.0;
        }
        return computePosturalWave(posturalPhase);
    }

    public float getDominantDir() {
        return (float) sessionDominantDir;
    }

    public float getHandednessMultiplier(float yawDiff) {
        if (Math.abs(yawDiff) < 1.0e-3f) return 1.0f;
        boolean dominant = Math.signum(yawDiff) == (float) sessionDominantDir;
        double asym = composeAnchor(IDX_HANDEDNESS_ASYM);
        return (float) (dominant ? (1.0 + asym) : (1.0 - asym));
    }

    public float getWristBowRatio() {
        return (float) composeAnchor(IDX_BOW_RATIO);
    }

    public float getWristBowSteerDeg() {
        return (float) (composeAnchor(IDX_BOW_RATIO) * composeAnchor(IDX_BOW_DEG_PER_UNIT));
    }

    public float getScrollPrefBias() {
        return (float) composeAnchor(IDX_SCROLL_PREF_BIAS);
    }

    public float getSprintJumpHabit() {
        return (float) composeAnchor(IDX_SPRINT_JUMP_HABIT);
    }

    public double getToggleSprintProb() {
        return composeAnchor(IDX_TOGGLE_SPRINT_PROB);
    }

    public float getRecoilBiasCountsX() {
        return (float) (-sessionDominantDir * composeAnchor(IDX_RECOIL_MAG_X_COUNTS));
    }

    public float getRecoilBiasCountsY() {
        return (float) composeAnchor(IDX_RECOIL_Y_COUNTS);
    }

    public double getHeadDampingRatio() {
        return composeAnchor(IDX_HEAD_DAMPING);
    }

    public double getHeadSpringOmegaScale() {
        return composeAnchor(IDX_HEAD_OMEGA_SCALE);
    }

    public double getOvershootBase() {
        return composeAnchor(IDX_OVERSHOOT_BASE);
    }

    public double getOvershootGrowth() {
        return composeAnchor(IDX_OVERSHOOT_GROWTH);
    }

    public float getAimEndBiasYawDeg() {
        return (float) composeAnchor(IDX_AIM_END_BIAS_YAW_DEG);
    }

    public float getAimEndBiasPitchDeg() {
        return (float) composeAnchor(IDX_AIM_END_BIAS_PITCH_DEG);
    }

    public double getWaypointPerturbScale() {
        return composeAnchor(IDX_WP_PERTURB_SCALE);
    }

    public double getWaypointLateralBias() {
        return composeAnchor(IDX_WP_LATERAL_BIAS);
    }

    public double getBacktrackProb() {
        return composeAnchor(IDX_BACKTRACK_PROB);
    }

    public double getRouteWeightTemp() {
        return composeAnchor(IDX_ROUTE_TEMP);
    }

    public double getRouteNoiseScale() {
        return composeAnchor(IDX_ROUTE_NOISE_SCALE);
    }

    public float getWalkYawBiasDeg() {
        return (float) composeAnchor(IDX_WALK_YAW_BIAS_DEG);
    }

    public float getWalkPitchBiasDeg() {
        return (float) composeAnchor(IDX_WALK_PITCH_BIAS_DEG);
    }

    public float getClickRecoilProb() {
        return computeClickRecoilProb(getLatent(LAT_AROUSAL), getLatent(LAT_STEADINESS), fatigueLevel);
    }

    public float getOrthoNudgeProb() {
        return computeOrthoNudgeProb(getLatent(LAT_AROUSAL), getLatent(LAT_STEADINESS), fatigueLevel);
    }

    public float getMisplaceMistakeProb() {
        return computeMisplaceMistakeProb(getLatent(LAT_AROUSAL), getLatent(LAT_STEADINESS), fatigueLevel);
    }

    public float getHotbarSlipProb(boolean nearSlot) {
        return computeHotbarSlipProb(nearSlot, getLatent(LAT_AROUSAL), getLatent(LAT_STEADINESS), fatigueLevel);
    }

    public float getScrollOvershootProb() {
        return computeScrollOvershootProb(getLatent(LAT_AROUSAL), getLatent(LAT_STEADINESS), fatigueLevel);
    }

    public float getPauseScale() {
        return computePauseScale(getLatent(LAT_VITALITY), getLatent(LAT_AROUSAL), fatigueLevel);
    }
}
