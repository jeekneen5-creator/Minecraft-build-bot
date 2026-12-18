package com.sleek.human;

import net.minecraft.util.Mth;

import java.util.Random;

/**
 * Shared biomechanical timing, 1/f pink-noise flow, ex-Gaussian latency, and session-personality
 * engine used across camera, placement, hotbar, chest, navigation, scaffolding, and clutch controllers.
 *
 * Models real human motor control signatures:
 * - Voss-McCartney 6-octave 1/f pink noise for correlated multi-timescale "flow waves"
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

    // Session motor warmth & gradual fatigue state
    private static float flowWarmth = 0f;     // 0.0 -> 0.09 (brief rhythmic speed-up during bursts)
    private static float fatigueLevel = 0f;   // 0.0 -> 0.26 (gradual slowdown over long sessions)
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
     * Records a completed human motor action (block place, chest click, scaffold step, etc.),
     * gently evolving the 1/f flow wave, motor warmth, and subtle long-session fatigue.
     */
    public static void recordAction(boolean inBurst) {
        nextPinkNoise();
        if (inBurst) {
            flowWarmth = Math.min(0.09f, flowWarmth + 0.014f);
        } else {
            flowWarmth *= 0.65f;
        }
        fatigueLevel = Math.min(0.26f, fatigueLevel + 0.00055f);
    }

    /**
     * Recovers fatigue and resets burst warmth during natural pauses, inspections, or AFK breaks.
     */
    public static void recordRestTicks(int ticks) {
        if (ticks <= 0) return;
        flowWarmth *= (ticks > 15 ? 0.25f : 0.70f);
        float recovery = Math.min(0.26f, ticks / 6000.0f);
        fatigueLevel = Math.max(0.0f, fatigueLevel - recovery);
        if (ticks >= 40) {
            nextPinkNoise();
        }
    }

    public static void resetSessionFatigue() {
        fatigueLevel = 0f;
        flowWarmth = 0f;
    }

    /**
     * Combined human pace multiplier incorporating session personality, 1/f flow wave,
     * motor warmth, and gradual fatigue. Centered around 1.0 (~0.78..1.42).
     */
    public static float getPaceMultiplier() {
        float wave = currentPink * 0.13f;
        return Mth.clamp(1.0f + SESSION_PACE_BIAS + wave + fatigueLevel - flowWarmth, 0.78f, 1.44f);
    }

    /**
     * Samples an ex-Gaussian timing interval (Gaussian motor core + exponential cognitive tail),
     * modulated subtly by the live 1/f pink-noise flow wave.
     */
    public static int exGaussianTicks(double mu, double sigma, double tau, int min, int max) {
        double pace = getPaceMultiplier();
        double u = Math.max(1.0e-6, 1.0 - RNG.nextDouble());
        double expTail = tau > 1.0e-4 ? (-tau * Math.log(u)) : 0.0;
        double sample = (mu * pace) + (RNG.nextGaussian() * sigma) + (expTail * (0.85 + 0.30 * Math.max(0.0, currentPink)));
        return Mth.clamp((int) Math.round(sample), min, max);
    }

    /**
     * Samples a log-normal interval modulated by the live 1/f pink-noise wave.
     */
    public static int pinkLogNormalTicks(double median, double sigma, int min, int max) {
        double modulated = median * getPaceMultiplier();
        double sample = modulated * Math.exp(RNG.nextGaussian() * sigma);
        return Mth.clamp((int) Math.round(sample), min, max);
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
