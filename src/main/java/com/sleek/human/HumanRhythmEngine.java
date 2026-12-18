package com.sleek.human;

import net.minecraft.util.Mth;

import java.util.Random;

/**
 * Shared biomechanical timing, 1/f pink-noise flow, ex-Gaussian latency, stochastic volatility
 * clustering, post-error slowing, and session-personality engine used across camera, placement,
 * digging, XP repair, hotbar, chest, navigation, scaffolding, and clutch controllers.
 *
 * Models real human motor control signatures:
 * - Voss-McCartney 6-octave 1/f pink noise for correlated multi-timescale "flow waves"
 * - Ornstein-Uhlenbeck heteroscedastic volatility clustering (tight vs loose timing stretches)
 * - Rabbitt's post-error slowing after overshoots, misclicks, or wrong-block fixes
 * - Ex-Gaussian (Gaussian core + exponential attention tail) timing distributions
 * - Gradual session fatigue that recovers naturally during inspect / AFK breaks
 * - Consistent per-launch player personality traits (handedness, wrist arc, hotbar & sprint habits)
 */
public final class HumanRhythmEngine {
    private static final Random RNG = new Random();

    // Per-launch consistent human personality profile
    private static final float SESSION_DOMINANT_DIR = RNG.nextBoolean() ? 1.0f : -1.0f;
    private static final float SESSION_BOW_BIAS = (RNG.nextFloat() - 0.5f) * 0.44f;
    private static final float SESSION_PACE_BIAS = (RNG.nextFloat() - 0.5f) * 0.14f;
    private static final float SESSION_SCROLL_PREF_BIAS = (RNG.nextFloat() - 0.5f) * 0.24f;
    private static final float SESSION_SPRINT_JUMP_HABIT = 0.62f + RNG.nextFloat() * 0.28f;
    private static final float SESSION_RECOIL_BIAS_X = -SESSION_DOMINANT_DIR * (0.14f + RNG.nextFloat() * 0.24f);

    // 6-octave Voss-McCartney 1/f pink noise state
    private static final int PINK_OCTAVES = 6;
    private static final float[] PINK_ROWS = new float[PINK_OCTAVES];
    private static int pinkCounter = 0;
    private static float pinkSum = 0f;
    private static float currentPink = 0f;

    // Session motor warmth, gradual fatigue, heteroscedastic volatility & post-error slowing
    private static float flowWarmth = 0f;        // 0.0 -> 0.09 (brief rhythmic speed-up during bursts)
    private static float fatigueLevel = 0f;      // 0.0 -> 0.26 (gradual slowdown over long sessions)
    private static float volatilityScale = 1.0f; // 0.78 -> 1.32 (clustered variance regimes)
    private static float postErrorSlowdown = 0f; // 0.0 -> 0.28 (Rabbitt's post-error slowing)
    private static double posturalPhase = RNG.nextDouble() * Math.PI * 2.0;

    static {
        for (int i = 0; i < PINK_OCTAVES; i++) {
            float v = RNG.nextFloat() * 2f - 1f;
            PINK_ROWS[i] = v;
            pinkSum += v;
        }
        currentPink = pinkSum / PINK_OCTAVES;
    }

    private HumanRhythmEngine() {}

    /**
     * Advances the 6-octave Voss-McCartney 1/f pink-noise generator and returns a value in [-1, 1].
     */
    public static float nextPinkNoise() {
        pinkCounter++;
        int changed = Integer.numberOfTrailingZeros(pinkCounter);
        if (changed < PINK_OCTAVES) {
            float nextVal = RNG.nextFloat() * 2f - 1f;
            pinkSum = pinkSum - PINK_ROWS[changed] + nextVal;
            PINK_ROWS[changed] = nextVal;
        }
        float white = (RNG.nextFloat() * 2f - 1f) * 0.35f;
        currentPink = Mth.clamp((pinkSum / PINK_OCTAVES) * 0.85f + white * 0.25f, -1.0f, 1.0f);
        return currentPink;
    }

    public static float getCurrentPink() {
        return currentPink;
    }

    /**
     * Records a completed human motor action (block place, dig, chest click, scaffold step, etc.),
     * gently evolving the 1/f flow wave, volatility regime, motor warmth, post-error decay, and fatigue.
     */
    public static void recordAction(boolean inBurst) {
        nextPinkNoise();
        if (inBurst) {
            flowWarmth = Math.min(0.09f, flowWarmth + 0.014f);
        } else {
            flowWarmth *= 0.65f;
        }
        // Smooth mean-reverting Ornstein-Uhlenbeck volatility clustering
        float volShock = (float) (RNG.nextGaussian() * 0.065);
        volatilityScale = Mth.clamp(volatilityScale + (1.0f - volatilityScale) * 0.14f + volShock, 0.78f, 1.32f);
        // Rabbitt's post-error slowing decays across the next 2-3 normal actions
        if (postErrorSlowdown > 0.005f) {
            postErrorSlowdown *= 0.56f;
        } else {
            postErrorSlowdown = 0f;
        }
        fatigueLevel = Math.min(0.26f, fatigueLevel + 0.00055f);
    }

    /**
     * Records a small motor slip (hotbar overshoot, misclick, accidental misplace, config overshoot).
     * Triggers authentic Rabbitt's post-error slowing on the next 1-3 actions.
     */
    public static void recordMicroError() {
        flowWarmth *= 0.35f;
        postErrorSlowdown = Math.min(0.28f, postErrorSlowdown + 0.12f + RNG.nextFloat() * 0.10f);
        volatilityScale = Mth.clamp(volatilityScale + 0.08f, 0.78f, 1.32f);
    }

    /**
     * Recovers fatigue and resets burst warmth during natural pauses, inspections, or AFK breaks.
     */
    public static void recordRestTicks(int ticks) {
        if (ticks <= 0) return;
        flowWarmth *= (ticks > 15 ? 0.25f : 0.70f);
        if (ticks >= 12) {
            postErrorSlowdown *= 0.45f;
        }
        float recovery = Math.min(0.26f, ticks / 6000.0f);
        fatigueLevel = Math.max(0.0f, fatigueLevel - recovery);
        if (ticks >= 40) {
            nextPinkNoise();
        }
    }

    public static void resetSessionFatigue() {
        fatigueLevel = 0f;
        flowWarmth = 0f;
        postErrorSlowdown = 0f;
        volatilityScale = 1.0f;
    }

    /**
     * Combined human pace multiplier incorporating session personality, 1/f flow wave,
     * motor warmth, post-error slowing, and gradual fatigue. Centered around 1.0 (~0.78..1.52).
     */
    public static float getPaceMultiplier() {
        float wave = currentPink * 0.13f;
        return Mth.clamp(1.0f + SESSION_PACE_BIAS + wave + fatigueLevel + postErrorSlowdown - flowWarmth, 0.78f, 1.52f);
    }

    /**
     * Current clustered motor jitter/variance scale (~0.78..1.48) for non-stationary realism,
     * subtly widening as gradual session fatigue builds and tightening again after rests.
     */
    public static float getJitterScale() {
        return Mth.clamp(volatilityScale + fatigueLevel * 0.45f, 0.78f, 1.48f);
    }

    public static float getFatigueLevel() {
        return fatigueLevel;
    }

    /**
     * Cognitive switching cost (Hick-Hyman reaction beat) when transitioning between different
     * block materials or shifting to orientation-sensitive redstone / decorative blocks.
     */
    public static int materialSwitchCostTicks(boolean isComplexBlock) {
        double mu = isComplexBlock ? 2.4 : 1.1;
        double sigma = isComplexBlock ? 0.85 : 0.55;
        double tau = isComplexBlock ? 1.4 : 0.75;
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
     * Home-row keys 1..4 are near WASD (0-1 tick), whereas reaching 5..9 takes 1-3 ticks.
     */
    public static int hotkeyReachPreDelayTicks(int targetSlot, boolean urgent) {
        if (urgent || targetSlot < 0 || targetSlot >= 9) return 0;
        if (targetSlot <= 3) {
            return RNG.nextFloat() < 0.22f ? 1 : 0;
        }
        if (targetSlot == 4) {
            return RNG.nextFloat() < 0.58f ? 1 : (RNG.nextFloat() < 0.18f ? 2 : 0);
        }
        // Slots 5..8 (keys 6..9) require lifting index finger far right from D
        double mu = 1.25 + (targetSlot - 5) * 0.28;
        return exGaussianTicks(mu, 0.45, 0.55, 1, 3);
    }

    /**
     * Samples an ex-Gaussian timing interval (Gaussian motor core + exponential cognitive tail),
     * modulated by the live 1/f pink-noise flow wave and stochastic volatility regime.
     */
    public static int exGaussianTicks(double mu, double sigma, double tau, int min, int max) {
        double pace = getPaceMultiplier();
        double vol = getJitterScale();
        double u = Math.max(1.0e-6, 1.0 - RNG.nextDouble());
        double expTail = tau > 1.0e-4 ? (-tau * vol * Math.log(u)) : 0.0;
        double sample = (mu * pace)
                + (RNG.nextGaussian() * sigma * vol)
                + (expTail * (0.85 + 0.30 * Math.max(0.0, currentPink)));
        return Mth.clamp((int) Math.round(sample), min, max);
    }

    /**
     * Samples a log-normal interval modulated by the live 1/f pink-noise wave and volatility regime.
     */
    public static int pinkLogNormalTicks(double median, double sigma, int min, int max) {
        double modulated = median * getPaceMultiplier();
        double sample = modulated * Math.exp(RNG.nextGaussian() * sigma * getJitterScale());
        return Mth.clamp((int) Math.round(sample), min, max);
    }

    /**
     * Computes a Fitts'-Law approach-biased face hit offset in [-halfSpan, +halfSpan]:
     * real mice tend to stop slightly early on the entry side of a target block face rather than
     * sampling a flat uniform square.
     */
    public static double approachBiasedOffset(double approachDelta, double halfSpan) {
        double bias = Mth.clamp(approachDelta * 0.22, -halfSpan * 0.45, halfSpan * 0.45);
        // Triangular/Gaussian core centered slightly toward entry side
        double noise = (RNG.nextGaussian() * 0.42 * getJitterScale()) * halfSpan;
        return Mth.clamp(bias + noise, -halfSpan, halfSpan);
    }

    /**
     * Advances and returns a continuous low-frequency physiological postural wave in [-1, 1]
     * (models subtle 0.4-0.9 Hz breathing/wrist drift without resetting between targets).
     */
    public static float nextPosturalWave(float stepRad) {
        posturalPhase += stepRad * (0.85 + RNG.nextDouble() * 0.30);
        if (posturalPhase > Math.PI * 200.0) {
            posturalPhase -= Math.PI * 200.0;
        }
        return (float) (Math.sin(posturalPhase) * 0.70 + Math.sin(posturalPhase * 2.37 + 0.8) * 0.30);
    }

    public static float getDominantDir() {
        return SESSION_DOMINANT_DIR;
    }

    public static float getWristBowBias() {
        return SESSION_BOW_BIAS;
    }

    public static float getScrollPrefBias() {
        return SESSION_SCROLL_PREF_BIAS;
    }

    public static float getSprintJumpHabit() {
        return SESSION_SPRINT_JUMP_HABIT;
    }

    public static float getRecoilBiasX() {
        return SESSION_RECOIL_BIAS_X;
    }
}
