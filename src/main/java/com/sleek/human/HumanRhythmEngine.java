package com.sleek.human;

import com.sleek.human.core.RhythmMath;

import java.util.Random;

/**
 * Static facade over a single shared {@link RhythmMath} instance so all controllers and unit tests
 * execute the exact same 43-anchor latent OU, pink-noise, timing, and drift engine.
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
    private static final RhythmMath ENGINE = new RhythmMath(RNG);

    private HumanRhythmEngine() {}

    /** Shared seedable RNG facade so controllers can be deterministically replayed for audits. */
    public static Random getRng() {
        return RNG;
    }

    /** Reseeds the shared RNG facade for deterministic replay or statistical testing. */
    public static void reseed(long seed) {
        RNG.setSeed(seed);
    }

    /**
     * Draws a fresh set of per-session biomechanical anchors, latent OU factors, pink-noise
     * history, and motor states so reconnecting to a new server never reuses the previous
     * session's exact handedness, bow bias, recoil sign, or pacing signature.
     */
    public static synchronized void resetSessionPersonality() {
        ENGINE.resetSessionPersonality();
    }

    /**
     * Applies a persistent per-server/main-account persona seed so handedness, wrist-bow sign,
     * recoil direction, and baseline anchors remain consistent across reconnects.
     */
    public static synchronized void applyPersonaSeed(long personaSeed) {
        ENGINE.resetSessionPersonality(personaSeed);
    }

    // -------------------------------------------------------------------------
    // Core smooth math & statistical samplers (delegated to RhythmMath)
    // -------------------------------------------------------------------------

    public static double softBound(double x, double lo, double hi) {
        return RhythmMath.softBound(x, lo, hi);
    }

    public static float softBoundFloat(float x, float lo, float hi) {
        return RhythmMath.softBoundFloat(x, lo, hi);
    }

    public static double nextGamma(double shape) {
        return ENGINE.nextGamma(shape);
    }

    public static double nextBeta(double alpha, double beta) {
        return ENGINE.nextBeta(alpha, beta);
    }

    public static void driftLookParams() {
        ENGINE.driftLookParams();
    }

    public static void driftNavigationParams() {
        ENGINE.driftNavigationParams();
    }

    // -------------------------------------------------------------------------
    // Pink noise & motor state evolution
    // -------------------------------------------------------------------------

    public static float nextPinkNoise() {
        return ENGINE.nextPinkNoise();
    }

    public static float getCurrentPink() {
        return ENGINE.getCurrentPink();
    }

    public static void recordAction(boolean inBurst) {
        ENGINE.recordAction(inBurst);
    }

    public static void recordMicroError() {
        ENGINE.recordMicroError();
    }

    public static void recordRestTicks(int ticks) {
        ENGINE.recordRestTicks(ticks);
    }

    public static void resetSessionFatigue() {
        ENGINE.resetSessionFatigue();
    }

    public static float getPaceMultiplier() {
        return ENGINE.getPaceMultiplier();
    }

    public static float getVolatilityScale() {
        return ENGINE.getVolatilityScale();
    }

    public static float getJitterScale() {
        return ENGINE.getJitterScale();
    }

    public static float getFatigueLevel() {
        return ENGINE.getFatigueLevel();
    }

    // -------------------------------------------------------------------------
    // Continuity-checked integer timing draws (variance counted strictly once)
    // -------------------------------------------------------------------------

    public static int materialSwitchCostTicks(boolean isComplexBlock) {
        return ENGINE.materialSwitchCostTicks(isComplexBlock);
    }

    public static int layerTransitionBreathTicks() {
        return ENGINE.layerTransitionBreathTicks();
    }

    public static int chunkCompletionBreathTicks() {
        return ENGINE.chunkCompletionBreathTicks();
    }

    public static int hotkeyReachPreDelayTicks(int targetSlot, boolean urgent) {
        return ENGINE.hotkeyReachPreDelayTicks(targetSlot, urgent);
    }

    public static int exGaussianTicks(double mu, double sigma, double tau, int min, int max) {
        return ENGINE.exGaussianTicks(mu, sigma, tau, min, max);
    }

    public static int exGaussianTicksUnpaced(double mu, double sigma, double tau, int min, int max) {
        return ENGINE.exGaussianTicksUnpaced(mu, sigma, tau, min, max);
    }

    public static int pinkLogNormalTicks(double median, double sigma, int min, int max) {
        return ENGINE.pinkLogNormalTicks(median, sigma, min, max);
    }

    public static int exponentialTicks(double mean, int min, int max) {
        return ENGINE.exponentialTicks(mean, min, max);
    }

    public static long sampleTruncatedGaussianLong(double mean, double sigma, long min, long max) {
        return ENGINE.sampleTruncatedGaussianLong(mean, sigma, min, max);
    }

    public static double approachBiasedOffset(double approachDelta, double halfSpan) {
        return ENGINE.approachBiasedOffset(approachDelta, halfSpan);
    }

    public static float nextPosturalWave(float stepRad) {
        return ENGINE.nextPosturalWave(stepRad);
    }

    // -------------------------------------------------------------------------
    // Explicit unit-clean personality & biomechanical accessors
    // -------------------------------------------------------------------------

    public static float getDominantDir() {
        return ENGINE.getDominantDir();
    }

    public static float getHandednessMultiplier(float yawDiff) {
        return ENGINE.getHandednessMultiplier(yawDiff);
    }

    public static float getWristBowRatio() {
        return ENGINE.getWristBowRatio();
    }

    public static float getWristBowBias() {
        return getWristBowRatio();
    }

    public static float getWristBowSteerDeg() {
        return ENGINE.getWristBowSteerDeg();
    }

    public static float getScrollPrefBias() {
        return ENGINE.getScrollPrefBias();
    }

    public static float getSprintJumpHabit() {
        return ENGINE.getSprintJumpHabit();
    }

    public static double getToggleSprintProb() {
        return ENGINE.getToggleSprintProb();
    }

    public static float getRecoilBiasCountsX() {
        return ENGINE.getRecoilBiasCountsX();
    }

    public static float getRecoilBiasX() {
        return getRecoilBiasCountsX();
    }

    public static float getRecoilBiasCountsY() {
        return ENGINE.getRecoilBiasCountsY();
    }

    public static double getHeadDampingRatio() {
        return ENGINE.getHeadDampingRatio();
    }

    public static double getHeadSpringOmegaScale() {
        return ENGINE.getHeadSpringOmegaScale();
    }

    public static double getOvershootBase() {
        return ENGINE.getOvershootBase();
    }

    public static double getOvershootGrowth() {
        return ENGINE.getOvershootGrowth();
    }

    public static float getAimEndBiasYawDeg() {
        return ENGINE.getAimEndBiasYawDeg();
    }

    public static float getAimEndBiasPitchDeg() {
        return ENGINE.getAimEndBiasPitchDeg();
    }

    public static double getWaypointPerturbScale() {
        return ENGINE.getWaypointPerturbScale();
    }

    public static double getWaypointLateralBias() {
        return ENGINE.getWaypointLateralBias();
    }

    public static double getBacktrackProb() {
        return ENGINE.getBacktrackProb();
    }

    public static double getRouteWeightTemp() {
        return ENGINE.getRouteWeightTemp();
    }

    public static double getRouteNoiseScale() {
        return ENGINE.getRouteNoiseScale();
    }

    public static float getWalkYawBiasDeg() {
        return ENGINE.getWalkYawBiasDeg();
    }

    public static float getWalkPitchBiasDeg() {
        return ENGINE.getWalkPitchBiasDeg();
    }

    public static float getClickRecoilProb() {
        return ENGINE.getClickRecoilProb();
    }

    public static float getOrthoNudgeProb() {
        return ENGINE.getOrthoNudgeProb();
    }

    public static float getMisplaceMistakeProb() {
        return ENGINE.getMisplaceMistakeProb();
    }

    public static float getHotbarSlipProb(boolean nearSlot) {
        return ENGINE.getHotbarSlipProb(nearSlot);
    }

    public static float getScrollOvershootProb() {
        return ENGINE.getScrollOvershootProb();
    }

    public static float getPauseScale() {
        return ENGINE.getPauseScale();
    }
}
