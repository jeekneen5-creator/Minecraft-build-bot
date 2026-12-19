package com.sleek.human;

import java.util.Random;

/**
 * Shared biomechanical timing, 1/f pink-noise flow, ex-Gaussian / log-normal latency,
 * stochastic volatility clustering, post-error slowing, and drifting per-session personality
 * engine used across camera, placement, digging, XP repair, hotbar, chest, navigation,
 * scaffolding, and clutch controllers.
 *
 * Units are explicit throughout:
 * - Handedness direction: dimensionless sign in {-1, +1}
 * - Wrist bow ratio: dimensionless arc fraction; wrist bow steer: degrees
 * - Click recoil bias: raw hardware mouse counts (X coupled to -dominantDir)
 * - Face & waypoint spatial biases: world blocks (b)
 * - Timing intervals: integer 50ms client ticks (continuity-checked half-integer rounding)
 */
public final class HumanRhythmEngine {
    private static final Random RNG = new Random();
    private static final int REJECTION_MAX_TRIES = 16;

    // -------------------------------------------------------------------------
    // Per-session drawn anchors (every session draws >24 independent continuous
    // traits; live working values undergo slow bounded OU drift in-session).
    // -------------------------------------------------------------------------
    private static final double SESSION_DOMINANT_DIR = RNG.nextBoolean() ? 1.0 : -1.0; // dimensionless sign {-1, +1}

    private static final double ANCHOR_HANDEDNESS_ASYM = nextLogNormalRaw(0.068, 0.22); // dimensionless speed ratio delta
    private static final double ANCHOR_BOW_RATIO = softBound(RNG.nextGaussian() * 0.11, -0.26, 0.26); // dimensionless ratio
    private static final double ANCHOR_BOW_DEG_PER_UNIT = nextLogNormalRaw(0.14, 0.18); // deg per unit bow ratio
    private static final double ANCHOR_PACE_BIAS = softBound(RNG.nextGaussian() * 0.045, -0.10, 0.10); // dimensionless pace offset
    private static final double ANCHOR_SCROLL_PREF_BIAS = softBound(RNG.nextGaussian() * 0.08, -0.18, 0.18);
    private static final double ANCHOR_SPRINT_JUMP_HABIT = 0.56 + nextBetaRaw(2.4, 2.0) * 0.34; // probability in (0.56, 0.90)
    private static final double ANCHOR_TOGGLE_SPRINT_PROB = 0.22 + nextBetaRaw(1.8, 1.8) * 0.56;

    // Click recoil bias in raw mouse counts: X strictly coupled to -SESSION_DOMINANT_DIR
    private static final double ANCHOR_RECOIL_MAG_X_COUNTS = nextLogNormalRaw(0.24, 0.22); // counts
    private static final double ANCHOR_RECOIL_Y_COUNTS = nextLogNormalRaw(0.26, 0.20);     // counts (+downward)

    // Flow warm-up: per-session ceiling & warm-up length (in actions)
    private static final double ANCHOR_WARMUP_CEILING = nextLogNormalRaw(0.092, 0.18);
    private static final double ANCHOR_WARMUP_LENGTH = nextLogNormalRaw(6.5, 0.28);

    // Post-error slowing: per-session ceiling, error magnitude, and decay length
    private static final double ANCHOR_ERROR_CEILING = nextLogNormalRaw(0.29, 0.18);
    private static final double ANCHOR_ERROR_MAGNITUDE = nextLogNormalRaw(0.16, 0.22);
    private static final double ANCHOR_ERROR_DECAY_ACTIONS = nextLogNormalRaw(1.85, 0.20);

    // Fatigue: per-session slope (drifts within session), ceiling, and rest-recovery tau (ticks)
    private static final double ANCHOR_FATIGUE_SLOPE = nextLogNormalRaw(0.00055, 0.28);
    private static final double ANCHOR_FATIGUE_CEILING = nextLogNormalRaw(0.275, 0.20);
    private static final double ANCHOR_REST_RECOVERY_TAU = nextLogNormalRaw(5600.0, 0.22);

    // Volatility OU: per-session draw-dependent soft bounds, mean, reversion, and shock sigma
    private static final double ANCHOR_VOL_MEAN = nextLogNormalRaw(1.0, 0.045);
    private static final double ANCHOR_VOL_LO_OFFSET = nextLogNormalRaw(0.22, 0.16);
    private static final double ANCHOR_VOL_HI_OFFSET = nextLogNormalRaw(0.32, 0.16);
    private static final double ANCHOR_VOL_THETA = nextLogNormalRaw(0.14, 0.18);
    private static final double ANCHOR_VOL_SIGMA = nextLogNormalRaw(0.065, 0.16);

    // Material switch costs: per-session simple & complex multipliers
    private static final double ANCHOR_SWITCH_SIMPLE_SCALE = nextLogNormalRaw(1.0, 0.18);
    private static final double ANCHOR_SWITCH_COMPLEX_SCALE = nextLogNormalRaw(1.0, 0.20);

    // Head rotation underdamped spring: per-session damping ratio zeta & natural frequency scale
    private static final double ANCHOR_HEAD_DAMPING = softBound(0.64 + RNG.nextGaussian() * 0.045, 0.54, 0.74);
    private static final double ANCHOR_HEAD_OMEGA_SCALE = nextLogNormalRaw(1.0, 0.12);
    private static final double ANCHOR_AIM_END_BIAS_YAW_DEG = -SESSION_DOMINANT_DIR * nextLogNormalRaw(0.09, 0.30);
    private static final double ANCHOR_AIM_END_BIAS_PITCH_DEG = softBound(0.04 + RNG.nextGaussian() * 0.07, -0.18, 0.22);

    // Path selection: per-session waypoint perturbation, lateral bias, backtrack prob, route temperature & noise
    private static final double ANCHOR_WP_PERTURB_SCALE = nextLogNormalRaw(0.135, 0.22); // blocks
    private static final double ANCHOR_WP_LATERAL_BIAS = softBound(SESSION_DOMINANT_DIR * 0.024 + RNG.nextGaussian() * 0.016, -0.065, 0.065); // blocks
    private static final double ANCHOR_BACKTRACK_PROB = nextLogNormalRaw(0.045, 0.28);
    private static final double ANCHOR_ROUTE_TEMP = nextLogNormalRaw(0.38, 0.25);
    private static final double ANCHOR_ROUTE_NOISE_SCALE = nextLogNormalRaw(0.30, 0.20);
    private static final double ANCHOR_WALK_YAW_BIAS_DEG = softBound(SESSION_DOMINANT_DIR * 0.18 + RNG.nextGaussian() * 0.14, -0.55, 0.55);
    private static final double ANCHOR_WALK_PITCH_BIAS_DEG = softBound(0.25 + RNG.nextGaussian() * 0.35, -0.90, 1.40);

    // Approach face offset: entry Beta(2.2, 3.4) concentration drift & noise centre around -0.06b
    private static final double ENTRY_BETA_ALPHA_BASE = 2.2;
    private static final double ENTRY_BETA_BETA_BASE = 3.4; // exact mean = 2.2 / 5.6 = 0.392857
    private static final double ANCHOR_ENTRY_CONC_SCALE = nextLogNormalRaw(1.0, 0.12);
    private static final double ANCHOR_FACE_NOISE_CENTER_B = softBound(-0.06 + RNG.nextGaussian() * 0.012, -0.095, -0.025); // centred on -0.06b

    // Hotkey slot 4 rounding-corrected continuous median (ticks): preserves 34.4%/58.0%/7.6% 0/1/2 mix under Math.round
    private static final double ANCHOR_SLOT4_MEDIAN_TICKS = nextLogNormalRaw(0.6354, 0.06);
    private static final double ANCHOR_SLOT4_SIGMA = nextLogNormalRaw(0.5984, 0.05);
    private static final double ANCHOR_HOME_MEDIAN_TICKS = nextLogNormalRaw(0.340, 0.06);
    private static final double ANCHOR_HOME_SIGMA = nextLogNormalRaw(0.500, 0.05);

    // Job 1: Power-law overshoot anchors (replacing OVERSHOOT_GAIN; 43 anchors total)
    private static final double ANCHOR_OVERSHOOT_BASE = softBound(nextLogNormalRaw(0.060, 0.30), 0.035, 0.095);
    private static final double ANCHOR_OVERSHOOT_GROWTH = softBound(nextLogNormalRaw(1.30, 0.09), 1.05, 1.45);

    // -------------------------------------------------------------------------
    // Job 1: Shared latent factor consolidation (exact 3 slow bounded OU latents
    // + independent per-anchor residual OU; 65-80% latent / 20-35% residual split)
    // -------------------------------------------------------------------------
    private static final int LAT_VITALITY = 0;    // high = faster, fewer errors, tighter aim
    private static final int LAT_AROUSAL = 1;     // high = faster but more variable, larger overshoot, more switching
    private static final int LAT_STEADINESS = 2;  // high = cleaner motor control, less overshoot, less lateral wobble
    private static final int NUM_LATENTS = 3;
    private static final double LATENT_BOUND_SD = 2.5;
    private static final double LATENT_BOUNDED_SD = 0.890; // stationary SD of softBound(N(0,1), -2.5, 2.5)

    // Slow OU reversion rates drawn once per session strictly inside [0.008, 0.025]
    private static final double[] LATENT_THETA = new double[]{
            0.009 + RNG.nextDouble() * 0.006, // VITALITY:   [0.009, 0.015]
            0.015 + RNG.nextDouble() * 0.009, // AROUSAL:    [0.015, 0.024]
            0.011 + RNG.nextDouble() * 0.008  // STEADINESS: [0.011, 0.019]
    };
    private static final double[] rawLatents = new double[]{
            RNG.nextGaussian(),
            RNG.nextGaussian(),
            RNG.nextGaussian()
    };

    // Anchor indices (41 pre-existing anchors + OVERSHOOT_BASE + OVERSHOOT_GROWTH = 43 total)
    private static final int IDX_HANDEDNESS_ASYM = 0;
    private static final int IDX_BOW_RATIO = 1;
    private static final int IDX_BOW_DEG_PER_UNIT = 2;
    private static final int IDX_PACE_BIAS = 3;
    private static final int IDX_SCROLL_PREF_BIAS = 4;
    private static final int IDX_SPRINT_JUMP_HABIT = 5;
    private static final int IDX_TOGGLE_SPRINT_PROB = 6;
    private static final int IDX_RECOIL_MAG_X_COUNTS = 7;
    private static final int IDX_RECOIL_Y_COUNTS = 8;
    private static final int IDX_WARMUP_CEILING = 9;
    private static final int IDX_WARMUP_LENGTH = 10;
    private static final int IDX_ERROR_CEILING = 11;
    private static final int IDX_ERROR_MAGNITUDE = 12;
    private static final int IDX_ERROR_DECAY_ACTIONS = 13;
    private static final int IDX_FATIGUE_SLOPE = 14;
    private static final int IDX_FATIGUE_CEILING = 15;
    private static final int IDX_REST_RECOVERY_TAU = 16;
    private static final int IDX_VOL_MEAN = 17;
    private static final int IDX_VOL_LO_OFFSET = 18;
    private static final int IDX_VOL_HI_OFFSET = 19;
    private static final int IDX_VOL_THETA = 20;
    private static final int IDX_VOL_SIGMA = 21;
    private static final int IDX_SWITCH_SIMPLE_SCALE = 22;
    private static final int IDX_SWITCH_COMPLEX_SCALE = 23;
    private static final int IDX_HEAD_DAMPING = 24;
    private static final int IDX_HEAD_OMEGA_SCALE = 25;
    private static final int IDX_AIM_END_BIAS_YAW_DEG = 26;
    private static final int IDX_AIM_END_BIAS_PITCH_DEG = 27;
    private static final int IDX_WP_PERTURB_SCALE = 28;
    private static final int IDX_WP_LATERAL_BIAS = 29;
    private static final int IDX_BACKTRACK_PROB = 30;
    private static final int IDX_ROUTE_TEMP = 31;
    private static final int IDX_ROUTE_NOISE_SCALE = 32;
    private static final int IDX_WALK_YAW_BIAS_DEG = 33;
    private static final int IDX_WALK_PITCH_BIAS_DEG = 34;
    private static final int IDX_ENTRY_CONC_SCALE = 35;
    private static final int IDX_FACE_NOISE_CENTER_B = 36;
    private static final int IDX_SLOT4_MEDIAN_TICKS = 37;
    private static final int IDX_SLOT4_SIGMA = 38;
    private static final int IDX_HOME_MEDIAN_TICKS = 39;
    private static final int IDX_HOME_SIGMA = 40;
    private static final int IDX_OVERSHOOT_BASE = 41;
    private static final int IDX_OVERSHOOT_GROWTH = 42;
    private static final int NUM_ANCHORS = 43;

    private static final double[] ANCHOR_BASES = new double[NUM_ANCHORS];
    private static final double[][] ANCHOR_NORM_LOADINGS = new double[NUM_ANCHORS][NUM_LATENTS]; // L1-normalized signed loadings
    private static final double[][] ANCHOR_LOADINGS = new double[NUM_ANCHORS][NUM_LATENTS];      // scaled by latent variance share
    private static final double[] RESIDUAL_SCALES = new double[NUM_ANCHORS];
    private static final double[] RESIDUAL_THETAS = new double[NUM_ANCHORS];
    private static final double[] rawResiduals = new double[NUM_ANCHORS];
    private static final boolean[] ANCHOR_HAS_BOUND = new boolean[NUM_ANCHORS];
    private static final double[] ANCHOR_LO = new double[NUM_ANCHORS];
    private static final double[] ANCHOR_HI = new double[NUM_ANCHORS];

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

    // 6-octave Voss-McCartney 1/f pink noise state
    private static final int PINK_OCTAVES = 6;
    private static final double[] PINK_ROWS = new double[PINK_OCTAVES];
    private static int pinkCounter = 0;
    private static double pinkSum = 0.0;
    private static double currentPink = 0.0;

    // Continuous non-saturating dynamical motor states (double precision eliminates float32 boundary repeats)
    private static double flowWarmth = 0.0;
    private static double fatigueLevel = 0.0;
    private static double volatilityScale = ANCHOR_VOL_MEAN;
    private static double postErrorSlowdown = 0.0;
    private static double posturalPhase = RNG.nextDouble() * Math.PI * 2.0;

    static {
        // Initialize every anchor's session base, signed normalized latent loadings, and independent residual OU.
        // Fixed sign rules: 0 = Rademacher(p=0.5), -1 = strictly negative, +1 = strictly positive.
        // Shared per-session sign ties for coupled biomechanical pairs (Job 2 items 7 & 8)
        int bowSteadinessSign = RNG.nextBoolean() ? 1 : -1;
        int recoilArousalSign = RNG.nextBoolean() ? 1 : -1;

        initAnchor(IDX_HANDEDNESS_ASYM, ANCHOR_HANDEDNESS_ASYM,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{0, 0}, 0.085, 0.045, false, 0.0, 0.0);
        // Item 8: BOW_DEG_PER_UNIT carries STEADINESS at full magnitude (1.00); BOW_RATIO loads |0.30|
        // on STEADINESS with the same sign (+0.70 Rademacher on AROUSAL so total magnitude = 1.00).
        initAnchorWeighted(IDX_BOW_RATIO, ANCHOR_BOW_RATIO,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new double[]{0.30, 0.70},
                new int[]{bowSteadinessSign, 0}, 0.140, 0.045, true, -0.32, 0.32);
        initAnchor(IDX_BOW_DEG_PER_UNIT, ANCHOR_BOW_DEG_PER_UNIT,
                new int[]{LAT_STEADINESS}, new int[]{bowSteadinessSign}, 0.085, 0.045, false, 0.0, 0.0);
        initAnchor(IDX_PACE_BIAS, ANCHOR_PACE_BIAS,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.160, 0.025, true, -0.14, 0.14);
        initAnchor(IDX_SCROLL_PREF_BIAS, ANCHOR_SCROLL_PREF_BIAS,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.140, 0.025, true, -0.24, 0.24);
        initAnchor(IDX_SPRINT_JUMP_HABIT, ANCHOR_SPRINT_JUMP_HABIT,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.065, 0.025, true, 0.45, 0.94);
        initAnchor(IDX_TOGGLE_SPRINT_PROB, ANCHOR_TOGGLE_SPRINT_PROB,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.095, 0.025, true, 0.12, 0.88);

        // Item 7: RECOIL_MAG_X_COUNTS and RECOIL_Y_COUNTS share the same per-session AROUSAL sign
        initAnchor(IDX_RECOIL_MAG_X_COUNTS, ANCHOR_RECOIL_MAG_X_COUNTS,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{0, recoilArousalSign}, 0.100, 0.050, false, 0.0, 0.0);
        initAnchor(IDX_RECOIL_Y_COUNTS, ANCHOR_RECOIL_Y_COUNTS,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{0, recoilArousalSign}, 0.100, 0.050, false, 0.0, 0.0);

        initAnchor(IDX_WARMUP_CEILING, ANCHOR_WARMUP_CEILING,
                new int[]{LAT_VITALITY}, new int[]{0}, 0.090, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_WARMUP_LENGTH, ANCHOR_WARMUP_LENGTH,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.105, 0.030, false, 0.0, 0.0);

        initAnchor(IDX_ERROR_CEILING, ANCHOR_ERROR_CEILING,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.090, 0.030, false, 0.0, 0.0);
        // Item 9: ERROR_MAGNITUDE loads strictly positively on AROUSAL (arousal buys speed at cost of accuracy)
        initAnchor(IDX_ERROR_MAGNITUDE, ANCHOR_ERROR_MAGNITUDE,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, +1}, 0.105, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_ERROR_DECAY_ACTIONS, ANCHOR_ERROR_DECAY_ACTIONS,
                new int[]{LAT_VITALITY}, new int[]{0}, 0.090, 0.030, false, 0.0, 0.0);

        // Physically constrained: fatigue parameters load strictly negatively on VITALITY
        initAnchor(IDX_FATIGUE_SLOPE, ANCHOR_FATIGUE_SLOPE,
                new int[]{LAT_VITALITY}, new int[]{-1}, 0.160, 0.025, false, 0.0, 0.0);
        initAnchor(IDX_FATIGUE_CEILING, ANCHOR_FATIGUE_CEILING,
                new int[]{LAT_VITALITY}, new int[]{-1}, 0.090, 0.025, false, 0.0, 0.0);
        initAnchor(IDX_REST_RECOVERY_TAU, ANCHOR_REST_RECOVERY_TAU,
                new int[]{LAT_VITALITY}, new int[]{-1}, 0.095, 0.025, false, 0.0, 0.0);

        initAnchor(IDX_VOL_MEAN, ANCHOR_VOL_MEAN,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.048, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_VOL_LO_OFFSET, ANCHOR_VOL_LO_OFFSET,
                new int[]{LAT_AROUSAL}, new int[]{0}, 0.085, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_VOL_HI_OFFSET, ANCHOR_VOL_HI_OFFSET,
                new int[]{LAT_AROUSAL}, new int[]{0}, 0.085, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_VOL_THETA, ANCHOR_VOL_THETA,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_VOL_SIGMA, ANCHOR_VOL_SIGMA,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0);

        initAnchor(IDX_SWITCH_SIMPLE_SCALE, ANCHOR_SWITCH_SIMPLE_SCALE,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.095, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_SWITCH_COMPLEX_SCALE, ANCHOR_SWITCH_COMPLEX_SCALE,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.095, 0.030, false, 0.0, 0.0);

        // Physically constrained: steadiness increases head damping (reduces overshoot)
        initAnchor(IDX_HEAD_DAMPING, ANCHOR_HEAD_DAMPING,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{+1, 0}, 0.060, 0.055, true, 0.50, 0.78);
        initAnchor(IDX_HEAD_OMEGA_SCALE, ANCHOR_HEAD_OMEGA_SCALE,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.075, 0.050, false, 0.0, 0.0);
        initAnchor(IDX_AIM_END_BIAS_YAW_DEG, ANCHOR_AIM_END_BIAS_YAW_DEG,
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.130, 0.050, true, -0.32, 0.32);
        initAnchor(IDX_AIM_END_BIAS_PITCH_DEG, ANCHOR_AIM_END_BIAS_PITCH_DEG,
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.130, 0.050, true, -0.26, 0.30);

        // Item 6: WP_PERTURB_SCALE loads strictly negatively on STEADINESS (steadier motor control -> less wobble)
        initAnchor(IDX_WP_PERTURB_SCALE, ANCHOR_WP_PERTURB_SCALE,
                new int[]{LAT_STEADINESS, LAT_AROUSAL}, new int[]{-1, 0}, 0.105, 0.055, false, 0.0, 0.0);
        initAnchor(IDX_WP_LATERAL_BIAS, ANCHOR_WP_LATERAL_BIAS,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.140, 0.050, true, -0.085, 0.085);
        initAnchor(IDX_BACKTRACK_PROB, ANCHOR_BACKTRACK_PROB,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.105, 0.055, true, 0.008, 0.12);
        initAnchor(IDX_ROUTE_TEMP, ANCHOR_ROUTE_TEMP,
                new int[]{LAT_AROUSAL, LAT_VITALITY}, new int[]{0, 0}, 0.115, 0.055, false, 0.0, 0.0);
        initAnchor(IDX_ROUTE_NOISE_SCALE, ANCHOR_ROUTE_NOISE_SCALE,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.105, 0.055, false, 0.0, 0.0);
        initAnchor(IDX_WALK_YAW_BIAS_DEG, ANCHOR_WALK_YAW_BIAS_DEG,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.140, 0.050, true, -0.80, 0.80);
        initAnchor(IDX_WALK_PITCH_BIAS_DEG, ANCHOR_WALK_PITCH_BIAS_DEG,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.140, 0.050, true, -1.20, 1.80);

        initAnchor(IDX_ENTRY_CONC_SCALE, ANCHOR_ENTRY_CONC_SCALE,
                new int[]{LAT_STEADINESS, LAT_VITALITY}, new int[]{0, 0}, 0.085, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_FACE_NOISE_CENTER_B, ANCHOR_FACE_NOISE_CENTER_B,
                new int[]{LAT_STEADINESS}, new int[]{0}, 0.085, 0.030, true, -0.11, -0.015);

        initAnchor(IDX_SLOT4_MEDIAN_TICKS, ANCHOR_SLOT4_MEDIAN_TICKS,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.055, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_SLOT4_SIGMA, ANCHOR_SLOT4_SIGMA,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.050, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_HOME_MEDIAN_TICKS, ANCHOR_HOME_MEDIAN_TICKS,
                new int[]{LAT_VITALITY, LAT_AROUSAL}, new int[]{0, 0}, 0.055, 0.030, false, 0.0, 0.0);
        initAnchor(IDX_HOME_SIGMA, ANCHOR_HOME_SIGMA,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{0, 0}, 0.050, 0.030, false, 0.0, 0.0);

        // Job 1 items 2 & 4: OVERSHOOT_BASE and OVERSHOOT_GROWTH both load AROUSAL(+) and STEADINESS(-)
        initAnchor(IDX_OVERSHOOT_BASE, ANCHOR_OVERSHOOT_BASE,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.115, 0.050, true, 0.035, 0.095);
        initAnchor(IDX_OVERSHOOT_GROWTH, ANCHOR_OVERSHOOT_GROWTH,
                new int[]{LAT_AROUSAL, LAT_STEADINESS}, new int[]{+1, -1}, 0.060, 0.050, true, 1.05, 1.45);

        for (int i = 0; i < PINK_OCTAVES; i++) {
            double v = RNG.nextDouble() * 2.0 - 1.0;
            PINK_ROWS[i] = v;
            pinkSum += v;
        }
        currentPink = Math.tanh(pinkSum / PINK_OCTAVES);
    }

    private HumanRhythmEngine() {}

    /**
     * Draws per-session loadings from LogNormal(0.7, 0.30) with Rademacher(p=0.5) signs
     * (unless physically constrained), normalises total loading magnitude to 1.0, and applies
     * the 65-80% latent / 20-35% residual variance split.
     */
    private static void initAnchor(int idx, double base, int[] latents, int[] fixedSigns,
                                   double totalFracSd, double residTheta,
                                   boolean hasBound, double lo, double hi) {
        double[] rawMags = new double[latents.length];
        for (int j = 0; j < latents.length; j++) {
            rawMags[j] = nextLogNormalRaw(0.7, 0.30);
        }
        initAnchorWeighted(idx, base, latents, rawMags, fixedSigns, totalFracSd, residTheta, hasBound, lo, hi);
    }

    /**
     * Normalises raw magnitudes to L1 sum 1.0, applies signed loadings, and derives the exact
     * 65-80% latent / 20-35% residual variance split.
     */
    private static void initAnchorWeighted(int idx, double base, int[] latents, double[] rawMags, int[] fixedSigns,
                                           double totalFracSd, double residTheta,
                                           boolean hasBound, double lo, double hi) {
        ANCHOR_BASES[idx] = base;
        RESIDUAL_THETAS[idx] = residTheta;
        rawResiduals[idx] = RNG.nextGaussian();
        ANCHOR_HAS_BOUND[idx] = hasBound;
        ANCHOR_LO[idx] = lo;
        ANCHOR_HI[idx] = hi;

        double magSum = 0.0;
        for (double m : rawMags) {
            magSum += Math.abs(m);
        }
        double normSq = 0.0;
        for (int j = 0; j < latents.length; j++) {
            int lat = latents[j];
            double sign = fixedSigns[j] != 0 ? fixedSigns[j] : (RNG.nextBoolean() ? 1.0 : -1.0);
            double u = sign * (Math.abs(rawMags[j]) / magSum);
            ANCHOR_NORM_LOADINGS[idx][lat] = u;
            normSq += u * u;
        }
        double normL2 = Math.sqrt(Math.max(1.0e-12, normSq));
        // Target latent variance share strictly inside [0.69, 0.77] (within 65-80% latent / 20-35% residual)
        double latentVarShare = 0.69 + RNG.nextDouble() * 0.08;
        double latentScale = (totalFracSd * Math.sqrt(latentVarShare)) / (normL2 * LATENT_BOUNDED_SD);
        for (int i = 0; i < NUM_LATENTS; i++) {
            ANCHOR_LOADINGS[idx][i] = ANCHOR_NORM_LOADINGS[idx][i] * latentScale;
        }
        RESIDUAL_SCALES[idx] = (totalFracSd * Math.sqrt(1.0 - latentVarShare)) / LATENT_BOUNDED_SD;
    }

    private static double getLatent(int latIdx) {
        return softBound(rawLatents[latIdx], -LATENT_BOUND_SD, LATENT_BOUND_SD);
    }

    private static void stepLatents(double dt) {
        for (int i = 0; i < NUM_LATENTS; i++) {
            double decay = Math.exp(-LATENT_THETA[i] * dt);
            double stepSigma = Math.sqrt(Math.max(0.0, 1.0 - decay * decay));
            rawLatents[i] = rawLatents[i] * decay + RNG.nextGaussian() * stepSigma;
        }
    }

    private static void stepResiduals(int[] indices) {
        for (int idx : indices) {
            double decay = Math.exp(-RESIDUAL_THETAS[idx]);
            double stepSigma = Math.sqrt(Math.max(0.0, 1.0 - decay * decay));
            rawResiduals[idx] = rawResiduals[idx] * decay + RNG.nextGaussian() * stepSigma;
        }
    }

    /**
     * Composes an anchor value from its session base, the three shared bounded OU latents,
     * and its independent residual OU. Positive scale anchors drift multiplicatively;
     * zero-centered or negative bounded anchors drift additively relative to half their bound span
     * so drift never collapses near zero or flips latent sign.
     */
    private static double composeAnchor(int idx) {
        double latentSum = ANCHOR_LOADINGS[idx][LAT_VITALITY] * getLatent(LAT_VITALITY)
                + ANCHOR_LOADINGS[idx][LAT_AROUSAL] * getLatent(LAT_AROUSAL)
                + ANCHOR_LOADINGS[idx][LAT_STEADINESS] * getLatent(LAT_STEADINESS);
        double residual = softBound(rawResiduals[idx], -LATENT_BOUND_SD, LATENT_BOUND_SD) * RESIDUAL_SCALES[idx];
        if (ANCHOR_HAS_BOUND[idx] && ANCHOR_LO[idx] < 0.0) {
            double halfSpan = 0.5 * (ANCHOR_HI[idx] - ANCHOR_LO[idx]);
            double val = ANCHOR_BASES[idx] + halfSpan * (latentSum + residual);
            return softBound(val, ANCHOR_LO[idx], ANCHOR_HI[idx]);
        }
        double val = ANCHOR_BASES[idx] * (1.0 + latentSum) * (1.0 + residual);
        if (ANCHOR_HAS_BOUND[idx]) {
            return softBound(val, ANCHOR_LO[idx], ANCHOR_HI[idx]);
        }
        return val;
    }

    // -------------------------------------------------------------------------
    // Core smooth math & statistical samplers
    // -------------------------------------------------------------------------

    /**
     * Smooth C-infinity hyperbolic-tangent soft bound onto the open interval (lo, hi).
     * Slope is 1 at the midpoint; tails compress asymptotically so no clamp ever absorbs
     * onto repeated exact boundary floats.
     */
    public static double softBound(double x, double lo, double hi) {
        double mid = 0.5 * (lo + hi);
        double half = 0.5 * (hi - lo);
        if (half <= 1.0e-12) return mid;
        return mid + half * Math.tanh((x - mid) / half);
    }

    public static float softBoundFloat(float x, float lo, float hi) {
        return (float) softBound(x, lo, hi);
    }

    private static double nextLogNormalRaw(double median, double sigma) {
        return median * Math.exp(RNG.nextGaussian() * sigma);
    }

    /**
     * Marsaglia-Tsang exact Gamma(shape, scale=1) sampler for any shape > 0.
     */
    public static double nextGamma(double shape) {
        if (shape <= 0.0) return 0.0;
        if (shape < 1.0) {
            double u = Math.max(1.0e-12, RNG.nextDouble());
            return nextGamma(shape + 1.0) * Math.pow(u, 1.0 / shape);
        }
        double d = shape - 1.0 / 3.0;
        double c = 1.0 / Math.sqrt(9.0 * d);
        while (true) {
            double x = RNG.nextGaussian();
            double v = 1.0 + c * x;
            if (v <= 0.0) continue;
            v = v * v * v;
            double u = RNG.nextDouble();
            if (u < 1.0 - 0.0331 * (x * x) * (x * x)) {
                return d * v;
            }
            if (Math.log(Math.max(1.0e-12, u)) < 0.5 * x * x + d * (1.0 - v + Math.log(v))) {
                return d * v;
            }
        }
    }

    private static double nextBetaRaw(double alpha, double beta) {
        double x = nextGamma(alpha);
        double y = nextGamma(beta);
        double sum = x + y;
        return sum > 1.0e-12 ? (x / sum) : (alpha / (alpha + beta));
    }

    /**
     * Exact Beta(alpha, beta) sampler with mean alpha / (alpha + beta).
     */
    public static double nextBeta(double alpha, double beta) {
        return nextBetaRaw(alpha, beta);
    }

    private static void driftActionParams() {
        stepLatents(1.0);
        stepResiduals(ACTION_ANCHOR_INDICES);
    }

    /**
     * Evolves shared latent factors and head-look residual OUs on each saccade/flick so damping,
     * overshoot gain, bow curvature, recoil, and endpoint bias co-vary non-stationarily within session.
     */
    public static void driftLookParams() {
        stepLatents(0.35);
        stepResiduals(LOOK_ANCHOR_INDICES);
    }

    /**
     * Evolves shared latent factors and pathing/locomotion residual OUs on each walk plan/waypoint shift.
     */
    public static void driftNavigationParams() {
        stepLatents(0.35);
        stepResiduals(NAV_ANCHOR_INDICES);
    }

    // -------------------------------------------------------------------------
    // Pink noise & motor state evolution
    // -------------------------------------------------------------------------

    /**
     * Advances the 6-octave Voss-McCartney 1/f pink-noise generator and returns a smoothly
     * bounded value in (-1, 1) with no absorbing clamp.
     */
    public static float nextPinkNoise() {
        pinkCounter++;
        int changed = Integer.numberOfTrailingZeros(pinkCounter);
        if (changed < PINK_OCTAVES) {
            double nextVal = RNG.nextDouble() * 2.0 - 1.0;
            pinkSum = pinkSum - PINK_ROWS[changed] + nextVal;
            PINK_ROWS[changed] = nextVal;
        }
        double white = RNG.nextGaussian() * 0.14;
        double raw = (pinkSum / PINK_OCTAVES) * 0.85 + white;
        currentPink = Math.tanh(raw);
        return (float) currentPink;
    }

    public static float getCurrentPink() {
        return (float) currentPink;
    }

    /**
     * Updates volatilityScale using draw-dependent soft bounds (tanh compression) so no
     * exact boundary float is ever absorbed or repeated.
     */
    private static void evolveVolatility(double externalPush) {
        double volMean = composeAnchor(IDX_VOL_MEAN);
        double volLoOffset = composeAnchor(IDX_VOL_LO_OFFSET);
        double volHiOffset = composeAnchor(IDX_VOL_HI_OFFSET);
        double volTheta = composeAnchor(IDX_VOL_THETA);
        double volSigma = composeAnchor(IDX_VOL_SIGMA);

        double shock = RNG.nextGaussian() * volSigma + externalPush;
        double rawVol = volatilityScale + (volMean - volatilityScale) * volTheta + shock;
        // Draw-dependent soft envelope widens organically with shock magnitude and live pink wave
        double shockStretch = Math.abs(shock);
        double dynLo = Math.max(0.52, volMean - volLoOffset - shockStretch * 0.22 + currentPink * 0.018);
        double dynHi = Math.min(1.72, volMean + volHiOffset + shockStretch * 0.26 + currentPink * 0.022);
        if (dynHi <= dynLo + 0.12) {
            dynHi = dynLo + 0.12;
        }
        volatilityScale = softBound(rawVol, dynLo, dynHi);
    }

    /**
     * Records a completed human motor action (block place, dig, chest click, scaffold step, etc.),
     * evolving shared latents, pink noise, asymptotic burst warmth, draw-dependent volatility,
     * asymptotic post-error decay, and drifting-slope asymptotic fatigue.
     */
    public static void recordAction(boolean inBurst) {
        nextPinkNoise();
        driftActionParams();

        double warmUpLength = composeAnchor(IDX_WARMUP_LENGTH);
        double warmUpCeiling = composeAnchor(IDX_WARMUP_CEILING);
        double errorDecayActions = composeAnchor(IDX_ERROR_DECAY_ACTIONS);
        double fatigueSlope = composeAnchor(IDX_FATIGUE_SLOPE);
        double fatigueCeiling = composeAnchor(IDX_FATIGUE_CEILING);

        // 1. Flow warmth: exponential approach to per-session ceiling (never saturates)
        if (inBurst) {
            double stepRate = 1.0 - Math.exp(-1.0 / Math.max(1.5, warmUpLength));
            double stochasticMod = 0.72 + nextBetaRaw(2.5, 2.5) * 0.56; // centered on 1.0, strictly < 1.28
            double approachFrac = 1.0 - Math.exp(-stepRate * stochasticMod);
            flowWarmth += (warmUpCeiling - flowWarmth) * approachFrac;
        } else {
            double coolRate = Math.exp(-1.0 / Math.max(1.0, warmUpLength * 0.36));
            flowWarmth *= coolRate;
        }

        // 4. Volatility: OU with draw-dependent soft bounds (zero absorbing repeats)
        evolveVolatility(0.0);

        // 2. Post-error slowing: smooth exponential decay (no hard zero snap)
        double errDecay = Math.exp(-1.0 / Math.max(0.8, errorDecayActions));
        postErrorSlowdown *= errDecay;

        // 3. Fatigue: drifting per-session slope with exponential approach to per-session ceiling
        double fatRate = fatigueSlope / Math.max(0.08, fatigueCeiling);
        fatigueLevel += (fatigueCeiling - fatigueLevel) * (1.0 - Math.exp(-fatRate));
    }

    /**
     * Records a small motor slip (hotbar overshoot, misclick, accidental misplace).
     * Triggers Rabbitt's post-error slowing via exponential approach toward per-session ceiling.
     */
    public static void recordMicroError() {
        driftActionParams();
        double errorMagnitude = composeAnchor(IDX_ERROR_MAGNITUDE);
        double errorCeiling = composeAnchor(IDX_ERROR_CEILING);
        flowWarmth *= Math.exp(-1.05);
        double impulse = errorMagnitude * Math.exp(RNG.nextGaussian() * 0.22);
        double approachFrac = 1.0 - Math.exp(-impulse / Math.max(0.06, errorCeiling));
        postErrorSlowdown += (errorCeiling - postErrorSlowdown) * approachFrac;
        evolveVolatility(0.07 + nextGamma(2.0) * 0.015);
    }

    /**
     * Recovers fatigue and resets burst warmth exponentially during natural pauses, inspections,
     * or AFK breaks (no linear saturation or hard zero clamp).
     */
    public static void recordRestTicks(int ticks) {
        if (ticks <= 0) return;
        double restRecoveryTau = composeAnchor(IDX_REST_RECOVERY_TAU);
        flowWarmth *= Math.exp(-ticks / 12.0);
        postErrorSlowdown *= Math.exp(-ticks / 18.0);
        fatigueLevel *= Math.exp(-ticks / Math.max(600.0, restRecoveryTau));
        if (ticks >= 40) {
            nextPinkNoise();
            driftActionParams();
        }
    }

    public static void resetSessionFatigue() {
        // Gentle near-full recovery after a multi-minute AFK break without resetting to an identical 0.0 literal
        fatigueLevel *= Math.exp(-4.5);
        flowWarmth *= Math.exp(-4.5);
        postErrorSlowdown *= Math.exp(-4.5);
        evolveVolatility(0.0);
    }

    /**
     * Combined human pace multiplier (location scale ONLY; orthogonal to volatility spread).
     * Smoothly soft-bounded around ~1.0 without absorbing boundary repeats.
     */
    public static float getPaceMultiplier() {
        double wave = currentPink * 0.13;
        double raw = 1.0 + composeAnchor(IDX_PACE_BIAS) + wave + fatigueLevel + postErrorSlowdown - flowWarmth;
        return (float) softBound(raw, 0.74, 1.58);
    }

    /**
     * Pure heteroscedastic volatility scale (spread multiplier ONLY; orthogonal to pace & fatigue
     * so timing variance is counted strictly once in exGaussianTicks / pinkLogNormalTicks).
     */
    public static float getVolatilityScale() {
        return (float) volatilityScale;
    }

    /**
     * Spatial/motor amplitude jitter scale for crosshair tremor and face scatter, subtly widening
     * with gradual fatigue and soft-bounded without absorbing clamps.
     */
    public static float getJitterScale() {
        double raw = volatilityScale + fatigueLevel * 0.35;
        return (float) softBound(raw, 0.74, 1.54);
    }

    public static float getFatigueLevel() {
        return (float) fatigueLevel;
    }

    // -------------------------------------------------------------------------
    // Continuity-checked integer timing draws (variance counted strictly once)
    // -------------------------------------------------------------------------

    /**
     * Cognitive switching cost (Hick-Hyman reaction beat) scaled by per-session drifting
     * switch-cost parameters.
     */
    public static int materialSwitchCostTicks(boolean isComplexBlock) {
        double scale = isComplexBlock ? composeAnchor(IDX_SWITCH_COMPLEX_SCALE) : composeAnchor(IDX_SWITCH_SIMPLE_SCALE);
        double mu = (isComplexBlock ? 2.4 : 1.1) * scale;
        double sigma = (isComplexBlock ? 0.85 : 0.55) * Math.sqrt(scale);
        double tau = (isComplexBlock ? 1.4 : 0.75) * scale;
        return exGaussianTicks(mu, sigma, tau, 0, isComplexBlock ? 7 : 4);
    }

    /**
     * Natural brief visual-planning breather when advancing up to a new Y-layer.
     */
    public static int layerTransitionBreathTicks() {
        int ticks = exGaussianTicks(7.5, 2.2, 3.4, 4, 20);
        recordRestTicks(ticks);
        return ticks;
    }

    /**
     * Short natural pause when finishing a local build cluster/sector before shifting to the next area.
     */
    public static int chunkCompletionBreathTicks() {
        int ticks = exGaussianTicks(5.2, 1.6, 2.4, 3, 14);
        recordRestTicks(ticks);
        return ticks;
    }

    /**
     * Biomechanical keyboard reach latency for direct hotbar number keys (0-indexed slots 0..8 -> keys 1..9).
     *
     * Rounding-checked discrete quantization (50ms ticks; Math.round bins [k-0.5, k+0.5)):
     * - Home-row slots 0..3: LogNormal(median=0.340t, sigma=0.500) -> P(0)≈0.781, P(1)≈0.219
     * - Slot 4 (key 5): LogNormal(median=0.6354t = 31.8ms, sigma=0.5984) truncated to [0, 2.5)
     *   compensates for half-integer rounding asymmetry so discrete mix matches P(0)=0.348, P(1)=0.586, P(2)=0.066.
     * - Far slots 5..8 (keys 6..9): truncated ex-Gaussian with continuity-checked rounding.
     */
    public static int hotkeyReachPreDelayTicks(int targetSlot, boolean urgent) {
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

    /**
     * Samples a continuity-checked, truncated ex-Gaussian integer tick count.
     * Orthogonal composition (variance counted once):
     * - Location scales once by pace: mu_eff = mu * pace
     * - Spread scales once by vol: sigma_eff = sigma * vol, tau_eff = tau * vol
     * - Rejection sampling onto [min - 0.5, max + 0.5) before Math.round prevents boundary clamp pile-up.
     */
    public static int exGaussianTicks(double mu, double sigma, double tau, int min, int max) {
        if (max <= min) return min;
        double pace = getPaceMultiplier();
        double vol = getVolatilityScale();
        double muEff = mu * pace;
        double sigEff = Math.max(0.0, sigma * vol);
        double tauEff = Math.max(0.0, tau * vol);
        double loEdge = min - 0.5;
        double hiEdge = max + 0.5;

        double sample = Double.NaN;
        for (int attempt = 0; attempt < REJECTION_MAX_TRIES; attempt++) {
            double u = Math.max(1.0e-9, 1.0 - RNG.nextDouble());
            double expTail = tauEff > 1.0e-6 ? (-tauEff * Math.log(u)) : 0.0;
            double cand = muEff + RNG.nextGaussian() * sigEff + expTail;
            if (cand >= loEdge && cand < hiEdge) {
                sample = cand;
                break;
            }
        }
        if (Double.isNaN(sample)) {
            double u = Math.max(1.0e-9, 1.0 - RNG.nextDouble());
            double expTail = tauEff > 1.0e-6 ? (-tauEff * Math.log(u)) : 0.0;
            double cand = muEff + RNG.nextGaussian() * sigEff + expTail;
            sample = softBound(cand, min - 0.49, max + 0.49);
        }
        return (int) Math.round(sample);
    }

    /**
     * Unpaced variant of {@link #exGaussianTicks(double, double, double, int, int)} for callers
     * that have already applied {@link #getPaceMultiplier()} (e.g., Fitts' Law durations) so pace
     * is never squared. Preserves volatility scaling and rejection sampling onto [min - 0.5, max + 0.5).
     */
    public static int exGaussianTicksUnpaced(double mu, double sigma, double tau, int min, int max) {
        if (max <= min) return min;
        double vol = getVolatilityScale();
        double sigEff = Math.max(0.0, sigma * vol);
        double tauEff = Math.max(0.0, tau * vol);
        double loEdge = min - 0.5;
        double hiEdge = max + 0.5;

        double sample = Double.NaN;
        for (int attempt = 0; attempt < REJECTION_MAX_TRIES; attempt++) {
            double u = Math.max(1.0e-9, 1.0 - RNG.nextDouble());
            double expTail = tauEff > 1.0e-6 ? (-tauEff * Math.log(u)) : 0.0;
            double cand = mu + RNG.nextGaussian() * sigEff + expTail;
            if (cand >= loEdge && cand < hiEdge) {
                sample = cand;
                break;
            }
        }
        if (Double.isNaN(sample)) {
            double u = Math.max(1.0e-9, 1.0 - RNG.nextDouble());
            double expTail = tauEff > 1.0e-6 ? (-tauEff * Math.log(u)) : 0.0;
            double cand = mu + RNG.nextGaussian() * sigEff + expTail;
            sample = softBound(cand, min - 0.49, max + 0.49);
        }
        return (int) Math.round(sample);
    }

    /**
     * Samples a continuity-checked, truncated log-normal integer tick count.
     * Orthogonal composition (log-space variance counted once):
     * - Median scales once by pace: m_eff = median * pace
     * - Log-sigma scales once by vol: s_eff = sigma * vol
     * - Rejection sampling onto [min - 0.5, max + 0.5) before Math.round preserves discrete bin probabilities.
     */
    public static int pinkLogNormalTicks(double median, double sigma, int min, int max) {
        if (max <= min) return min;
        double pace = getPaceMultiplier();
        double vol = getVolatilityScale();
        double medEff = Math.max(1.0e-4, median * pace);
        double sigEff = Math.max(1.0e-4, sigma * vol);
        double loEdge = Math.max(0.0, min - 0.5);
        double hiEdge = max + 0.5;

        double sample = Double.NaN;
        for (int attempt = 0; attempt < REJECTION_MAX_TRIES; attempt++) {
            double cand = medEff * Math.exp(RNG.nextGaussian() * sigEff);
            if (cand >= loEdge && cand < hiEdge) {
                sample = cand;
                break;
            }
        }
        if (Double.isNaN(sample)) {
            double cand = medEff * Math.exp(RNG.nextGaussian() * sigEff);
            sample = softBound(cand, Math.max(0.0, min - 0.49), max + 0.49);
        }
        return (int) Math.round(sample);
    }

    /**
     * Rounding-checked truncated Gaussian integer sampler (e.g., for ±1..2 mouse-count micro-recoil)
     * using rejection onto [min - 0.5, max + 0.5) with smooth softBound fallback so counts never
     * pile up unnaturally at clamped endpoints.
     */
    public static long sampleTruncatedGaussianLong(double mean, double sigma, long min, long max) {
        if (max <= min) return min;
        double loEdge = min - 0.5;
        double hiEdge = max + 0.5;
        for (int attempt = 0; attempt < REJECTION_MAX_TRIES; attempt++) {
            double cand = mean + RNG.nextGaussian() * sigma;
            if (cand >= loEdge && cand < hiEdge) {
                return Math.round(cand);
            }
        }
        double cand = mean + RNG.nextGaussian() * sigma;
        return Math.round(softBound(cand, min - 0.49, max + 0.49));
    }

    /**
     * Computes a Fitts'-Law approach-biased face hit offset in (-halfSpan, +halfSpan):
     * - Entry bias: Beta(2.2 * c, 3.4 * c) with exact mean 2.2 / (2.2 + 3.4) = 0.392857 (~0.393),
     *   where concentration c drifts gently in-session while preserving the exact mean.
     * - Noise term: Gaussian centred on the per-session face bias (~ -0.06b, NOT 0 / block center),
     *   scaled smoothly to smaller faces when halfSpan < 0.28b.
     * - Combined result compressed via smooth tanh softBound onto (-halfSpan, +halfSpan).
     */
    public static double approachBiasedOffset(double approachDelta, double halfSpan) {
        if (halfSpan <= 1.0e-6) return 0.0;
        double entryOffset = 0.0;
        if (Math.abs(approachDelta) > 1.0e-4) {
            double entryConcScale = composeAnchor(IDX_ENTRY_CONC_SCALE);
            double alpha = ENTRY_BETA_ALPHA_BASE * entryConcScale;
            double beta = ENTRY_BETA_BETA_BASE * entryConcScale;
            double betaDraw = nextBetaRaw(alpha, beta); // mean = 2.2 / 5.6 = 0.392857
            double dir = Math.signum(approachDelta);
            double entryStrength = Math.tanh(Math.abs(approachDelta) * 0.65);
            entryOffset = dir * betaDraw * (halfSpan * 0.60) * entryStrength;
        }
        // Session-biased noise centred around -0.06b (scales smoothly for sub-block faces)
        double spanRatio = Math.min(1.0, halfSpan / 0.28);
        double noiseCenter = composeAnchor(IDX_FACE_NOISE_CENTER_B) * spanRatio;
        double noiseSigma = 0.34 * getJitterScale() * halfSpan;
        double noise = noiseCenter + RNG.nextGaussian() * noiseSigma;
        return softBound(entryOffset + noise, -halfSpan, halfSpan);
    }

    /**
     * Advances and returns a continuous low-frequency physiological postural wave in (-1, 1).
     */
    public static float nextPosturalWave(float stepRad) {
        posturalPhase += stepRad * (0.85 + RNG.nextDouble() * 0.30);
        if (posturalPhase > Math.PI * 200.0) {
            posturalPhase -= Math.PI * 200.0;
        }
        return (float) (Math.sin(posturalPhase) * 0.70 + Math.sin(posturalPhase * 2.37 + 0.8) * 0.30);
    }

    // -------------------------------------------------------------------------
    // Explicit unit-clean personality & biomechanical accessors
    // -------------------------------------------------------------------------

    /** Dimensionless handedness sign: +1.0 (clockwise/right dominant) or -1.0 (CCW/left dominant). */
    public static float getDominantDir() {
        return (float) SESSION_DOMINANT_DIR;
    }

    /** Dimensionless speed multiplier for a yaw turn of {@code yawDiff} degrees (latent + residual OU). */
    public static float getHandednessMultiplier(float yawDiff) {
        if (Math.abs(yawDiff) < 1.0e-3f) return 1.0f;
        boolean dominant = Math.signum(yawDiff) == (float) SESSION_DOMINANT_DIR;
        double asym = composeAnchor(IDX_HANDEDNESS_ASYM);
        return (float) (dominant ? (1.0 + asym) : (1.0 - asym));
    }

    /** Dimensionless wrist-plane curvature ratio (unitless). */
    public static float getWristBowRatio() {
        return (float) composeAnchor(IDX_BOW_RATIO);
    }

    /** Legacy alias for {@link #getWristBowRatio()} (dimensionless ratio). */
    public static float getWristBowBias() {
        return getWristBowRatio();
    }

    /** Wrist-plane cross-axis deflection in explicit degrees (deg). */
    public static float getWristBowSteerDeg() {
        return (float) (composeAnchor(IDX_BOW_RATIO) * composeAnchor(IDX_BOW_DEG_PER_UNIT));
    }

    public static float getScrollPrefBias() {
        return (float) composeAnchor(IDX_SCROLL_PREF_BIAS);
    }

    public static float getSprintJumpHabit() {
        return (float) composeAnchor(IDX_SPRINT_JUMP_HABIT);
    }

    public static double getToggleSprintProb() {
        return composeAnchor(IDX_TOGGLE_SPRINT_PROB);
    }

    /** Horizontal click recoil bias in raw mouse counts, strictly coupled to -SESSION_DOMINANT_DIR. */
    public static float getRecoilBiasCountsX() {
        return (float) (-SESSION_DOMINANT_DIR * composeAnchor(IDX_RECOIL_MAG_X_COUNTS));
    }

    /** Legacy alias for {@link #getRecoilBiasCountsX()} (raw mouse counts). */
    public static float getRecoilBiasX() {
        return getRecoilBiasCountsX();
    }

    /** Vertical click recoil bias in raw mouse counts (+downward). */
    public static float getRecoilBiasCountsY() {
        return (float) composeAnchor(IDX_RECOIL_Y_COUNTS);
    }

    /** Underdamped head-rotation spring damping ratio zeta (dimensionless, ~0.54..0.74). */
    public static double getHeadDampingRatio() {
        return composeAnchor(IDX_HEAD_DAMPING);
    }

    /** Head-rotation spring natural-frequency scale factor (dimensionless). */
    public static double getHeadSpringOmegaScale() {
        return composeAnchor(IDX_HEAD_OMEGA_SCALE);
    }

    /**
     * Per-session 15 deg proportional overshoot base LogNormal(0.060, 0.30), softBound [0.035, 0.095],
     * modulated positively by AROUSAL and negatively by STEADINESS.
     */
    public static double getOvershootBase() {
        return composeAnchor(IDX_OVERSHOOT_BASE);
    }

    /**
     * Per-session overshoot power-law exponent LogNormal(1.30, 0.09), softBound [1.05, 1.45],
     * modulated positively by AROUSAL and negatively by STEADINESS.
     */
    public static double getOvershootGrowth() {
        return composeAnchor(IDX_OVERSHOOT_GROWTH);
    }

    /** Per-session yaw aim endpoint bias in degrees. */
    public static float getAimEndBiasYawDeg() {
        return (float) composeAnchor(IDX_AIM_END_BIAS_YAW_DEG);
    }

    /** Per-session pitch aim endpoint bias in degrees. */
    public static float getAimEndBiasPitchDeg() {
        return (float) composeAnchor(IDX_AIM_END_BIAS_PITCH_DEG);
    }

    /** Per-session waypoint lateral perturbation scale in blocks. */
    public static double getWaypointPerturbScale() {
        return composeAnchor(IDX_WP_PERTURB_SCALE);
    }

    /** Per-session waypoint lateral lane preference bias in blocks. */
    public static double getWaypointLateralBias() {
        return composeAnchor(IDX_WP_LATERAL_BIAS);
    }

    /** Per-session permitted backtrack probability per eligible open waypoint. */
    public static double getBacktrackProb() {
        return composeAnchor(IDX_BACKTRACK_PROB);
    }

    /** Per-session Boltzmann temperature for weighted route choice. */
    public static double getRouteWeightTemp() {
        return composeAnchor(IDX_ROUTE_TEMP);
    }

    /** Per-session spatial edge-noise amplitude for route diversity. */
    public static double getRouteNoiseScale() {
        return composeAnchor(IDX_ROUTE_NOISE_SCALE);
    }

    /** Per-session walking yaw drift bias in degrees. */
    public static float getWalkYawBiasDeg() {
        return (float) composeAnchor(IDX_WALK_YAW_BIAS_DEG);
    }

    /** Per-session walking pitch drift bias in degrees. */
    public static float getWalkPitchBiasDeg() {
        return (float) composeAnchor(IDX_WALK_PITCH_BIAS_DEG);
    }
}
