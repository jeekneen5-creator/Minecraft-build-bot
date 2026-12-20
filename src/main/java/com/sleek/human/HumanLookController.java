package com.sleek.human;

import com.sleek.config.SleekConfig;
import com.sleek.conformance.RotationFreeze;
import com.sleek.human.core.DigPlannerMath;
import com.sleek.human.core.LookTrajectoryMath;
import com.sleek.human.core.RhythmMath;
import com.sleek.mixin.LocalPlayerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.Random;

public final class HumanLookController {
    private static final Random RNG = HumanRhythmEngine.getRng();

    private static Vec3 targetPoint = null;
    private static float startYaw, startPitch;
    private static float targetYaw, targetPitch;
    private static float plannedDeltaYaw = 0f;
    private static float plannedDeltaPitch = 0f;
    private static float plannedDistDeg = 0f;
    private static float arcYawBow = 0f;
    private static float arcPitchBow = 0f;
    private static float endBiasYaw = 0f;
    private static float endBiasPitch = 0f;

    // 2nd-order underdamped head-rotation spring state (unwrapped yaw relative to startYaw)
    private static double springOffsetYaw = 0.0;
    private static double springOffsetPitch = 0.0;
    private static double springVelYaw = 0.0;
    private static double springVelPitch = 0.0;
    private static double springZeta = 0.64;
    private static double springOmega = 0.42;
    private static double springCorrectZeta = 0.92;
    private static double springCorrectOmega = 0.56;
    private static boolean springPassedTarget = false;
    private static boolean springCorrectivePhase = false;
    private static int springCorrectDwellTicks = 0;
    private static boolean springSettled = false;
    private static double lastPrimaryBowEnv = 0.0;
    private static double bowEnvAtCorrectiveStart = 0.0;
    private static double errMagAtCorrectiveStart = 1.0;
    private static int minSpringTicks = 4;
    private static int maxSpringTicks = 32;
    private static boolean digPursuitMode = false;
    private static boolean digPursuitOvershoot = false;
    private static double digPursuitDuration = 5.0;
    private static double digPursuitSkew = 0.92;
    private static double digPursuitPitchSkew = 0.92;
    private static LookTrajectoryMath.ObliqueAxisDesync digPursuitAxisDesync = LookTrajectoryMath.ObliqueAxisDesync.NONE;
    private static double digPursuitInitVelYaw = 0.0;
    private static double digPursuitInitVelPitch = 0.0;
    private static double digPursuitOvershootFrac = 0.0;
    private static double digPursuitPrimarySplit = 0.72;
    private static double digPursuitOvershootCurlYaw = 0.0;
    private static double digPursuitOvershootCurlPitch = 0.0;
    private static int digPursuitOvershootDwellPending = 0;
    private static int digPursuitDwellUsed = 0;
    private static double digPursuitTargetRadius = 0.44;
    private static double digPursuitReadyTau = 0.80;
    private static double digPursuitReadyVel = 1.15;
    private static double releaseInertiaVelYaw = 0.0;
    private static double releaseInertiaVelPitch = 0.0;
    private static boolean miningHoldStillState = true;
    private static boolean miningLeadPaused = false;
    private static double miningLeadActiveCapDeg = 0.0;
    private static double miningRelaxPitchAccumDeg = 0.0;
    private static double miningRelaxPhaseRad = RNG.nextDouble() * Math.PI * 2.0;
    private static double cumulativeSameDirYawDeg = 0.0;
    private static int lastYawSweepSign = 0;

    private static float ouYaw = 0f;
    private static float ouPitch = 0f;
    private static float ouYawVel = 0f;
    private static float ouPitchVel = 0f;
    private static float ouDecay = 0.52f;
    private static float ouRestore = 0.32f;
    private static int holdTwitchCooldown = 7;
    private static long lastFlushedCountsMag = 0L;
    private static float lastTickDeltaYaw = 0f;
    private static float lastTickDeltaPitch = 0f;
    private static double prevTickSpeedDeg = 0.0;
    private static double tickAccelSlopeNorm = 0.0;
    private static float subTickRateNoise = 0f;

    private static int totalTicks = 0;
    private static int elapsedTicks = 0;
    private static boolean active = false;
    private static double preAimEyeOffsetY = 0.0;

    // Smooth per-frame hardware-mouse-count accumulator (runs every render frame at full monitor FPS,
    // matching real MouseHandler.turnPlayer() while keeping every tick's total delta exact integer counts!)
    private static final double TICK_NANOS = 50_000_000.0;
    private static long pendingCountsX = 0L;
    private static long pendingCountsY = 0L;
    private static long appliedCountsX = 0L;
    private static long appliedCountsY = 0L;
    private static long tickTotalCountsX = 0L;
    private static long tickTotalCountsY = 0L;
    private static double tickTraveledCountsMag = 0.0;
    private static double carryX = 0.0;
    private static double carryY = 0.0;
    private static long lastFrameNanos = 0L;
    private static long tickStartNanos = 0L;
    private static double singleCountReleasePhase = 0.5;
    private static double wristOuX = 0.0;
    private static double wristOuY = 0.0;
    private static double degreeOuX = 0.0;
    private static double degreeOuY = 0.0;
    private static double tickSpeedCapMult = 1.0;
    private static int idleGazeCooldown = 12;
    private static float idleYawTarget = 0f;
    private static float idlePitchTarget = 0f;
    private static boolean idleLookActive = false;
    private static int idleLookTicks = 0;
    private static boolean deferredClickRecoilPending = false;
    private static int deferredRecoilDelayTicks = 0;
    private static boolean deferredReleaseLiftPending = false;

    private HumanLookController() {}

    public static void aimAt(Vec3 worldPoint) {
        aimAtWithPreJumpOffset(worldPoint, 0.0, 0.44);
    }

    /**
     * Aims at {@code worldPoint} using true Fitts' Law projected angular width for a target of radius
     * {@code targetRadiusBlocks} (small/thin blocks like levers, buttons, panes, and repeaters get
     * naturally higher precision and gentler terminal deceleration than full cube faces).
     */
    public static void aimAt(Vec3 worldPoint, double targetRadiusBlocks) {
        aimAtWithPreJumpOffset(worldPoint, 0.0, targetRadiusBlocks);
    }

    /**
     * Smoothly pre-aims at {@code worldPoint} using the expected jump-apex eye height while standing on the ground,
     * then transitions seamlessly to live eye tracking once airborne — just like a real player jump-placing.
     */
    public static void aimAtForJump(Vec3 worldPoint, double apexEyeBoost) {
        aimAtWithPreJumpOffset(worldPoint, Math.max(0.0, apexEyeBoost), 0.44);
    }

    public static void aimAtForJump(Vec3 worldPoint, double apexEyeBoost, double targetRadiusBlocks) {
        aimAtWithPreJumpOffset(worldPoint, Math.max(0.0, apexEyeBoost), targetRadiusBlocks);
    }

    /**
     * VPT-calibrated smooth pursuit sweep aiming tailored for area excavation: ~90% critically/overdamped
     * monotonic glides with live momentum carry on continuous LMB sweeps, plus natural ~10% mild overshoot
     * on wider turns (&gt;8 deg). Does not alter {@link #aimAt} building saccades.
     */
    public static void aimAtDigSweep(Vec3 worldPoint, double targetRadiusBlocks, boolean sweepCarry, double buildSpeed) {
        aimAtDigSweep(worldPoint, targetRadiusBlocks, sweepCarry, buildSpeed, DigPlannerMath.BreakPace.STANDARD);
    }

    public static void aimAtDigSweep(Vec3 worldPoint, double targetRadiusBlocks, boolean sweepCarry,
                                     double buildSpeed, DigPlannerMath.BreakPace pace) {
        aimAtInternal(worldPoint, 0.0, targetRadiusBlocks, true, sweepCarry, buildSpeed,
                pace != null ? pace : DigPlannerMath.BreakPace.STANDARD);
    }

    private static void aimAtWithPreJumpOffset(Vec3 worldPoint, double eyeBoostY, double targetRadiusBlocks) {
        aimAtInternal(worldPoint, eyeBoostY, targetRadiusBlocks, false, false, 0.55, DigPlannerMath.BreakPace.STANDARD);
    }

    private static void aimAtInternal(Vec3 worldPoint, double eyeBoostY, double targetRadiusBlocks,
                                      boolean digSweep, boolean sweepCarry, double buildSpeed,
                                      DigPlannerMath.BreakPace digPace) {
        if (RotationFreeze.isPinned() || worldPoint == null) return;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) return;

        // Capture prior pursuit velocity before re-anchoring so continuous LMB sweeps glide without dead stops
        double prevSpringVelYaw = active ? springVelYaw : 0.0;
        double prevSpringVelPitch = active ? springVelPitch : 0.0;

        HumanRhythmEngine.driftLookParams();
        preAimEyeOffsetY = eyeBoostY;
        Vec3 eye = effectiveAimEye(player);
        float[] angles = computeAngles(eye, worldPoint);

        startYaw = player.getYRot();
        startPitch = player.getXRot();
        targetPoint = worldPoint;

        // Session-biased ballistic endpoint error (centred on per-session bias, NOT block center)
        double linearDist = Math.max(0.65, eye.distanceTo(worldPoint));
        double clampedRadius = HumanRhythmEngine.softBound(targetRadiusBlocks, 0.08, 0.55);
        double angularWidthDeg = HumanRhythmEngine.softBound(2.0 * Math.toDegrees(Math.atan(clampedRadius / linearDist)), 2.2, 26.0);
        float rawYawDiff = Mth.wrapDegrees(angles[0] - startYaw);
        float rawPitchDiff = angles[1] - startPitch;
        float rawDist = (float) Math.hypot(rawYawDiff, rawPitchDiff);

        double fovScatterMult = digSweep ? DigPlannerMath.computeOutOfFovEndpointScatterScale(rawDist) : 1.0;
        double jitterScale = 0.85 + 0.30 * SleekConfig.get().aimJitter;
        double faceMaxSafe = Math.max(0.25, Math.min(1.65, angularWidthDeg * 0.28));
        double scatterCap = HumanRhythmEngine.softBound(
                angularWidthDeg * 0.13 * fovScatterMult * jitterScale, 0.25, faceMaxSafe);
        double endScale = Math.tanh(rawDist / 9.0);
        endBiasYaw = (float) HumanRhythmEngine.softBound(
                HumanRhythmEngine.getAimEndBiasYawDeg() + RNG.nextGaussian() * scatterCap * 0.48 * endScale,
                -scatterCap, scatterCap);
        endBiasPitch = (float) HumanRhythmEngine.softBound(
                HumanRhythmEngine.getAimEndBiasPitchDeg() + RNG.nextGaussian() * scatterCap * 0.40 * endScale,
                -scatterCap * 0.90, scatterCap * 0.90);

        targetYaw = angles[0] + endBiasYaw;
        targetPitch = Mth.clamp(angles[1] + endBiasPitch, -90.0f, 90.0f);

        float yawDiff = Mth.wrapDegrees(targetYaw - startYaw);
        float pitchDiff = targetPitch - startPitch;
        float angularDist = (float) Math.hypot(yawDiff, pitchDiff);
        plannedDeltaYaw = yawDiff;
        plannedDeltaPitch = pitchDiff;
        plannedDistDeg = angularDist;

        double plannedTicksCont;
        int plannedTicks;
        double bowScale = 1.0;

        if (digSweep) {
            // OpenAI VPT human mining pursuit dynamics: minimum-jerk Hermite quintic bell curve
            // (~90% monotonic zero-tail glide peaking at ticks +3..+4, ~10% subtle 2-component overshoot >8 deg),
            // coupled to per-session handedness, pink-noise pace, fatigue, and aimSmoothness.
            float smoothness = SleekConfig.get().aimSmoothness;
            float handedMult = HumanRhythmEngine.getHandednessMultiplier(yawDiff);
            float rhythmPace = HumanRhythmEngine.getPaceMultiplier();
            float fatigue = HumanRhythmEngine.getFatigueLevel();
            double vertRatio = angularDist > 1.0e-4f
                    ? Math.max(0.0, Math.min(1.0, Math.abs(pitchDiff) / angularDist))
                    : 0.0;
            DigPlannerMath.PursuitSweepParams pursuit = DigPlannerMath.computeVptPursuitParams(
                    yawDiff, pitchDiff, sweepCarry, digPace, buildSpeed, RNG.nextDouble(), RNG.nextGaussian(),
                    handedMult, rhythmPace, smoothness, fatigue);
            digPursuitMode = true;
            digPursuitOvershoot = pursuit.hasOvershoot();
            digPursuitTargetRadius = clampedRadius;
            if (Math.abs(yawDiff) >= 6.0f) {
                int yawSign = yawDiff > 0.0f ? 1 : -1;
                if (yawSign == lastYawSweepSign) {
                    cumulativeSameDirYawDeg += Math.abs(yawDiff);
                } else {
                    cumulativeSameDirYawDeg = Math.abs(yawDiff);
                    lastYawSweepSign = yawSign;
                }
            }
            digPursuitReadyTau = HumanRhythmEngine.softBound(0.80 + RNG.nextGaussian() * 0.045, 0.70, 0.90);
            digPursuitReadyVel = HumanRhythmEngine.softBound(1.15 + RNG.nextGaussian() * 0.16, 0.85, 1.55);
            releaseInertiaVelYaw = 0.0;
            releaseInertiaVelPitch = 0.0;
            // After wide fast sweeps, humans take 1-2 micro-settling ticks before locking completely still
            double postSweepStillProb = Math.max(0.32, 0.82 - Math.min(0.45, angularDist * 0.011));
            miningHoldStillState = RNG.nextDouble() < postSweepStillProb;
            plannedTicksCont = pursuit.plannedTicks();
            plannedTicks = Math.max(2, (int) Math.round(plannedTicksCont));
            digPursuitDuration = Math.max(sweepCarry ? 2.0 : 2.6, plannedTicksCont);
            // Amplitude- and axis-coupled asymmetry + anisotropic inter-axis phase/duration desync
            digPursuitSkew = DigPlannerMath.computeDigPursuitSkew(angularDist, vertRatio, RNG.nextGaussian());
            digPursuitAxisDesync = LookTrajectoryMath.computeObliqueAxisDesync(
                    Math.abs(yawDiff), Math.abs(pitchDiff),
                    RNG.nextDouble() * 2.0 - 1.0,
                    RNG.nextDouble() * 2.0 - 1.0,
                    RNG.nextDouble() * 2.0 - 1.0);
            digPursuitPitchSkew = HumanRhythmEngine.softBound(
                    digPursuitSkew + digPursuitAxisDesync.pitchSkewOffset(), 0.72, 1.12);
            miningLeadPaused = false;
            miningLeadActiveCapDeg = 0.0;
            miningRelaxPitchAccumDeg = 0.0;
            digPursuitOvershootFrac = digPursuitOvershoot
                    ? HumanRhythmEngine.softBound(0.045 + RNG.nextDouble() * 0.065 + fatigue * 0.015, 0.035, 0.13)
                    : 0.0;
            digPursuitPrimarySplit = HumanRhythmEngine.softBound(0.68 + RNG.nextDouble() * 0.08, 0.64, 0.78);
            if (digPursuitOvershoot && angularDist > 1.0f) {
                // Subtle cross-axis wrist curl at overshoot peak so reversals aren't strictly colinear
                double perpY = -pitchDiff / angularDist;
                double perpP = yawDiff / angularDist;
                double curlAmp = (HumanRhythmEngine.getWristBowRatio() * 0.55 + RNG.nextGaussian() * 0.45)
                        * HumanRhythmEngine.softBound(angularDist * 0.025, 0.20, 1.35);
                digPursuitOvershootCurlYaw = perpY * curlAmp;
                digPursuitOvershootCurlPitch = perpP * curlAmp * 0.80;
                digPursuitOvershootDwellPending = (angularDist >= 18.0f && RNG.nextFloat() < (0.38f + fatigue * 0.20f)) ? 1 : 0;
            } else {
                digPursuitOvershootCurlYaw = 0.0;
                digPursuitOvershootCurlPitch = 0.0;
                digPursuitOvershootDwellPending = 0;
            }
            digPursuitDwellUsed = 0;
            springZeta = pursuit.zeta();
            springOmega = HumanRhythmEngine.softBound(
                    pursuit.omega() * (0.94 + 0.12 * HumanRhythmEngine.getHeadSpringOmegaScale()), 0.24, 1.42);
            springCorrectZeta = HumanRhythmEngine.softBound(0.94 + RNG.nextGaussian() * 0.025, 0.88, 0.99);
            springCorrectOmega = HumanRhythmEngine.softBound(springOmega * (1.18 + RNG.nextGaussian() * 0.06), 0.36, 1.44);
            bowScale = pursuit.bowScale();
        } else {
            digPursuitMode = false;
            digPursuitOvershoot = false;
            digPursuitAxisDesync = LookTrajectoryMath.ObliqueAxisDesync.NONE;
            digPursuitPitchSkew = 0.92;
            miningLeadPaused = false;
            miningLeadActiveCapDeg = 0.0;
            miningRelaxPitchAccumDeg = 0.0;

            // True Fitts' Law Index of Difficulty -> target settling time -> spring natural frequency omega_n
            double indexOfDifficulty = Math.log1p(angularDist / angularWidthDeg) / Math.log(2.0);
            float smoothness = SleekConfig.get().aimSmoothness;
            float paceMult = HumanRhythmEngine.getPaceMultiplier();
            float handedMult = HumanRhythmEngine.getHandednessMultiplier(yawDiff);
            float baseDegPerTick = Mth.lerp(smoothness, 24.0f, 8.8f) * handedMult / paceMult;
            double speedVar = Math.exp(RNG.nextGaussian() * 0.15);
            double fittsTicks = (2.1 + 2.55 * indexOfDifficulty) * Math.sqrt(paceMult);
            double linTicks = angularDist / Math.max(2.2, baseDegPerTick * speedVar);
            double blend = 0.36 + HumanRhythmEngine.nextBeta(2.2, 2.2) * 0.32;
            plannedTicksCont = HumanRhythmEngine.softBound(Mth.lerp(blend, linTicks, fittsTicks), 4.5, 30.0);
            plannedTicks = (int) Math.round(plannedTicksCont);

            // Power-law peak overshoot scaling with smooth tanh natural cap via LookTrajectoryMath
            double sessionZeta = HumanRhythmEngine.getHeadDampingRatio();
            springZeta = LookTrajectoryMath.overshootToDampingRatio(
                    angularDist,
                    HumanRhythmEngine.getOvershootBase(),
                    HumanRhythmEngine.getOvershootGrowth(),
                    sessionZeta);

            // Peak time of underdamped step response is t_p = pi / (omega_n * sqrt(1 - zeta^2)).
            // Scale omega_n so primary saccade peaks near ~0.68 of plannedTicks and corrective return finishes cleanly.
            double dampedFactor = Math.sqrt(Math.max(0.08, 1.0 - springZeta * springZeta));
            double targetPeakTicks = Math.max(2.8, plannedTicksCont * (0.62 + HumanRhythmEngine.nextBeta(2.0, 2.0) * 0.14));
            double omegaRaw = (Math.PI / (targetPeakTicks * dampedFactor)) * HumanRhythmEngine.getHeadSpringOmegaScale();
            springOmega = HumanRhythmEngine.softBound(omegaRaw, 0.20, 1.15);
            springCorrectZeta = HumanRhythmEngine.softBound(0.90 + (sessionZeta - 0.64) * 0.35 + RNG.nextGaussian() * 0.035, 0.84, 0.99);
            springCorrectOmega = HumanRhythmEngine.softBound(springOmega * (1.28 + RNG.nextGaussian() * 0.08), 0.34, 1.35);
        }

        // Organic wrist-plane lateral arc using explicit dimensionless bow ratio
        float bowRatio = HumanRhythmEngine.getWristBowRatio();
        if (angularDist > 9.0f) {
            float bowMag = ((float) (RNG.nextGaussian() * 0.45) + bowRatio)
                    * (float) HumanRhythmEngine.softBound(angularDist * 0.075, 0.4, 4.8)
                    * (float) bowScale;
            float perpYaw = -pitchDiff / Math.max(1f, angularDist);
            float perpPitch = yawDiff / Math.max(1f, angularDist);
            float planeMix = (float) (0.35 + HumanRhythmEngine.nextBeta(2.0, 2.0) * 0.55);
            arcPitchBow = bowMag * (planeMix * 0.85f + (1f - planeMix) * perpPitch);
            arcYawBow = bowMag * (1f - planeMix) * perpYaw * 0.72f;
        } else if (Math.abs(yawDiff) > 2.5f && Math.abs(pitchDiff) < 0.4f) {
            arcPitchBow = ((float) (RNG.nextGaussian() * 0.40) + bowRatio * 0.5f) * 0.65f * (float) bowScale;
            arcYawBow = 0f;
        } else {
            arcPitchBow = 0f;
            arcYawBow = 0f;
        }

        // Initialize spring position at 0 and preserve smooth momentum during continuous dig sweeps or walks
        springOffsetYaw = 0.0;
        springOffsetPitch = 0.0;
        if (digSweep && sweepCarry) {
            double srcVy = Math.hypot(prevSpringVelYaw, prevSpringVelPitch) > 0.30 ? prevSpringVelYaw : lastTickDeltaYaw;
            double srcVp = Math.hypot(prevSpringVelYaw, prevSpringVelPitch) > 0.30 ? prevSpringVelPitch : lastTickDeltaPitch;
            double srcMag = Math.hypot(srcVy, srcVp);
            if (srcMag > 0.20 && angularDist > 0.5f) {
                double alignDot = (srcVy * yawDiff + srcVp * pitchDiff) / (srcMag * angularDist);
                double carryFactor = alignDot >= 0.0 ? (0.62 + 0.24 * alignDot) : 0.20;
                springVelYaw = HumanRhythmEngine.softBound(srcVy * carryFactor, -7.2, 7.2);
                springVelPitch = HumanRhythmEngine.softBound(srcVp * carryFactor, -5.2, 5.2);
            } else {
                springVelYaw = 0.0;
                springVelPitch = 0.0;
            }
            digPursuitInitVelYaw = springVelYaw;
            digPursuitInitVelPitch = springVelPitch;
        } else if (digSweep) {
            double srcMag = Math.hypot(lastTickDeltaYaw, lastTickDeltaPitch);
            if (srcMag > 0.35 && angularDist > 1.0f) {
                double alignDot = (lastTickDeltaYaw * yawDiff + lastTickDeltaPitch * pitchDiff) / (srcMag * angularDist);
                double carryFactor = alignDot >= 0.0 ? (0.35 + 0.20 * alignDot) : 0.12;
                springVelYaw = HumanRhythmEngine.softBound(lastTickDeltaYaw * carryFactor, -4.0, 4.0);
                springVelPitch = HumanRhythmEngine.softBound(lastTickDeltaPitch * carryFactor, -2.8, 2.8);
            } else {
                springVelYaw = 0.0;
                springVelPitch = 0.0;
            }
            digPursuitInitVelYaw = springVelYaw;
            digPursuitInitVelPitch = springVelPitch;
        } else if (SleekConfig.get().vanillaParity.unwrapYawTurns && Math.hypot(lastTickDeltaYaw, lastTickDeltaPitch) > 0.6f) {
            springVelYaw = HumanRhythmEngine.softBound(lastTickDeltaYaw * 0.52, -4.5, 4.5);
            springVelPitch = HumanRhythmEngine.softBound(lastTickDeltaPitch * 0.46, -2.8, 2.8);
            digPursuitInitVelYaw = 0.0;
            digPursuitInitVelPitch = 0.0;
        } else {
            springVelYaw = 0.0;
            springVelPitch = 0.0;
            digPursuitInitVelYaw = 0.0;
            digPursuitInitVelPitch = 0.0;
        }

        springPassedTarget = false;
        springCorrectivePhase = false;
        springCorrectDwellTicks = 0;
        springSettled = false;
        lastPrimaryBowEnv = 0.0;
        bowEnvAtCorrectiveStart = 0.0;
        errMagAtCorrectiveStart = 1.0;

        ouYaw *= 0.35f;
        ouPitch *= 0.35f;
        ouYawVel *= 0.25f;
        ouPitchVel *= 0.25f;
        ouDecay = HumanRhythmEngine.softBoundFloat(0.52f + (float) (RNG.nextGaussian() * 0.07), 0.36f, 0.68f);
        ouRestore = HumanRhythmEngine.softBoundFloat(0.32f + (float) (RNG.nextGaussian() * 0.06), 0.18f, 0.46f);
        holdTwitchCooldown = HumanRhythmEngine.exGaussianTicks(7.0, 2.5, 3.0, 4, 18);

        minSpringTicks = digSweep
                ? Math.max(sweepCarry ? 1 : 2, Math.min(6, (int) Math.round(plannedTicksCont * (sweepCarry ? 0.35 : 0.45))))
                : Math.max(4, Math.min(10, (int) Math.round(plannedTicksCont * 0.48)));
        maxSpringTicks = Math.max(minSpringTicks + 6, Math.min(36, plannedTicks + 10));
        totalTicks = plannedTicks;
        elapsedTicks = 0;
        active = true;
    }

    public static void clear() {
        active = false;
        targetPoint = null;
        preAimEyeOffsetY = 0.0;
        idleLookActive = false;
        idleLookTicks = 0;
        springSettled = false;
        springPassedTarget = false;
        springCorrectivePhase = false;
        springCorrectDwellTicks = 0;
        lastPrimaryBowEnv = 0.0;
        bowEnvAtCorrectiveStart = 0.0;
        errMagAtCorrectiveStart = 1.0;
        springVelYaw = 0.0;
        springVelPitch = 0.0;
        digPursuitMode = false;
        digPursuitOvershoot = false;
        digPursuitDuration = 5.0;
        digPursuitSkew = 0.92;
        digPursuitPitchSkew = 0.92;
        digPursuitAxisDesync = LookTrajectoryMath.ObliqueAxisDesync.NONE;
        digPursuitInitVelYaw = 0.0;
        digPursuitInitVelPitch = 0.0;
        digPursuitOvershootFrac = 0.0;
        digPursuitOvershootCurlYaw = 0.0;
        digPursuitOvershootCurlPitch = 0.0;
        digPursuitOvershootDwellPending = 0;
        digPursuitDwellUsed = 0;
        digPursuitTargetRadius = 0.44;
        digPursuitReadyTau = 0.80;
        digPursuitReadyVel = 1.15;
        releaseInertiaVelYaw = 0.0;
        releaseInertiaVelPitch = 0.0;
        miningHoldStillState = true;
        miningLeadPaused = false;
        miningLeadActiveCapDeg = 0.0;
        miningRelaxPitchAccumDeg = 0.0;
    }

    /**
     * Clears active dig look tracking upon block-break LMB release while preserving a brief
     * snapshot of any active anticipatory lead velocity so {@link #applyReleaseMicroLift} can
     * emit natural 1-tick damped inertial follow-through instead of stopping dead on Tick 0.
     */
    public static void clearForDigRelease() {
        double snapVy = Math.hypot(springVelYaw, springVelPitch) > 0.15 ? springVelYaw : lastTickDeltaYaw * 0.65;
        double snapVp = Math.hypot(springVelYaw, springVelPitch) > 0.15 ? springVelPitch : lastTickDeltaPitch * 0.65;
        clear();
        releaseInertiaVelYaw = HumanRhythmEngine.softBound(snapVy, -3.5, 3.5);
        releaseInertiaVelPitch = HumanRhythmEngine.softBound(snapVp, -2.8, 2.8);
    }

    /**
     * Emits gentle damped inertial camera coasting (1–2 mouse counts decaying each tick) during a
     * brief break-confirmation or post-break release lag whenever the hand had active pre-break
     * lead velocity, eliminating synthetic 0.00°/tick dead stops between lead and next sweep.
     */
    public static void tickDigReactionCoast(LocalPlayer player) {
        if (player == null || active || RotationFreeze.isPinned()) return;
        double velMag = Math.hypot(releaseInertiaVelYaw, releaseInertiaVelPitch);
        if (velMag <= 0.14) {
            releaseInertiaVelYaw = 0.0;
            releaseInertiaVelPitch = 0.0;
            return;
        }
        releaseInertiaVelYaw *= 0.56;
        releaseInertiaVelPitch *= 0.56;
        if (pendingCountsX != 0L || pendingCountsY != 0L) return;
        double gcd = Math.max(1.0e-4, getMouseGcd());
        LookTrajectoryMath.CorrelatedDriftStep coastDrift = stepDegreeWristDrift(0.045, 0.025);
        long dx = Math.clamp(Math.round((releaseInertiaVelYaw + coastDrift.x()) / gcd), -2L, 2L);
        long dy = Math.clamp(Math.round((releaseInertiaVelPitch + coastDrift.y()) / gcd), -2L, 2L);
        if (dx != 0L || dy != 0L) {
            queueExactMouseCounts(player, dx, dy);
        }
    }

    private static LookTrajectoryMath.CorrelatedDriftStep stepDegreeWristDrift(double sigmaMajorDeg, double sigmaMinorDeg) {
        double tiltRad = Math.atan(HumanRhythmEngine.getWristBowRatio() * 2.2);
        LookTrajectoryMath.CorrelatedDriftStep next = LookTrajectoryMath.stepWristEllipseDrift(
                degreeOuX, degreeOuY, 0.62, tiltRad, 0.72, 0.34, 1.85,
                RNG.nextGaussian(), RNG.nextGaussian());
        degreeOuX = next.x();
        degreeOuY = next.y();
        return new LookTrajectoryMath.CorrelatedDriftStep(next.x() * sigmaMajorDeg, next.y() * sigmaMinorDeg);
    }

    public static double getCumulativeSameDirYawDeg() {
        return cumulativeSameDirYawDeg;
    }

    public static void resetCumulativeSameDirYaw() {
        cumulativeSameDirYawDeg = 0.0;
        lastYawSweepSign = 0;
    }

    /**
     * Subtle 1–2 hardware-count finger micro-deflection after clicking (~38% of clicks),
     * matching natural mouse-button press recoil so crosshairs don't freeze synthetically on click coords.
     */
    public static boolean hasPendingCounts() {
        return pendingCountsX != 0L || pendingCountsY != 0L;
    }

    public static void clearPendingCounts() {
        pendingCountsX = 0L;
        pendingCountsY = 0L;
        tickTotalCountsX = 0L;
        tickTotalCountsY = 0L;
        tickTraveledCountsMag = 0.0;
        carryX = 0.0;
        carryY = 0.0;
        lastFlushedCountsMag = 0L;
    }

    private static void queueExactMouseCounts(LocalPlayer player, long countsX, long countsY) {
        if (player == null || RotationFreeze.isPinned()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui.screen() != null) return;
        double sensCube8 = getVanillaSensitivityFactor();
        double degPerCount = sensCube8 * 0.15;
        if (degPerCount <= 1.0e-7) return;
        double effPitch = (double) player.getXRot() + pendingCountsY * degPerCount;
        double nextPitch = effPitch + countsY * degPerCount;
        if (nextPitch > 90.0) {
            countsY = (long) Math.floor((90.0 - effPitch) / degPerCount);
        } else if (nextPitch < -90.0) {
            countsY = (long) Math.ceil((-90.0 - effPitch) / degPerCount);
        }
        if (countsX == 0L && countsY == 0L) return;
        long now = System.nanoTime();
        if (pendingCountsX == 0L && pendingCountsY == 0L) {
            tickStartNanos = now;
            singleCountReleasePhase = LookTrajectoryMath.sampleSingleCountReleasePhase(HumanRhythmEngine.nextBeta(2.2, 2.2));
        }
        pendingCountsX += countsX;
        pendingCountsY += countsY;
        tickTotalCountsX += countsX;
        tickTotalCountsY += countsY;
        tickTraveledCountsMag = LookTrajectoryMath.accumulateTickCountsMag(tickTraveledCountsMag, countsX, countsY);
        double queuedSpeedDeg = tickTraveledCountsMag * degPerCount;
        tickAccelSlopeNorm = Math.max(-1.0, Math.min(1.0, (queuedSpeedDeg - prevTickSpeedDeg) / Math.max(2.5, Math.max(queuedSpeedDeg, prevTickSpeedDeg))));
        lastFrameNanos = now;
    }

    private static double wrapDegreesDouble(double deg) {
        return LookTrajectoryMath.wrapDegreesDouble(deg);
    }

    private static boolean isBlockedByActiveSaccade() {
        if (!active || springSettled) return false;
        if (!digPursuitMode) return true;
        return elapsedTicks < Math.max(1, (int) (digPursuitDuration * 0.65));
    }

    public static void applyClickMicroRecoil(LocalPlayer player) {
        if (player == null || isBlockedByActiveSaccade()) return;
        if (RotationFreeze.isPinned()) {
            // Avoid a deterministic 100% T+1 twitch fingerprint after every frozen click tick
            if (RNG.nextFloat() < 0.35f) return;
            deferredClickRecoilPending = true;
            deferredRecoilDelayTicks = (RNG.nextDouble() < 0.34) ? 2 : 1;
            return;
        }
        if (RNG.nextFloat() >= HumanRhythmEngine.getClickRecoilProb()) return;
        applyClickMicroRecoilNow(player);
    }

    /**
     * Gentle finger-lift micro-deflection when releasing LMB after finishing a block break
     * (~24% of releases, 0-1 count slightly upward/lateral), distinct from click-press recoil.
     */
    public static void applyReleaseMicroLift(LocalPlayer player) {
        if (player == null || (active && !springSettled)) return;
        if (RotationFreeze.isPinned()) {
            deferredReleaseLiftPending = true;
            return;
        }
        boolean hasInertia = Math.hypot(releaseInertiaVelYaw, releaseInertiaVelPitch) > 0.25;
        float prob = hasInertia
                ? Math.min(0.85f, HumanRhythmEngine.getClickRecoilProb() * 0.62f + 0.42f)
                : HumanRhythmEngine.getClickRecoilProb() * 0.62f;
        if (RNG.nextFloat() >= prob) {
            releaseInertiaVelYaw = 0.0;
            releaseInertiaVelPitch = 0.0;
            return;
        }
        applyReleaseMicroLiftNow(player);
    }

    /**
     * Executes click micro-recoil or release-lift deferred from a tick where RotationFreeze pinned the camera.
     * Called once at the start of the next tick right after flushPendingFrameStep.
     */
    public static void applyDeferredClickRecoil(LocalPlayer player) {
        if (player == null || RotationFreeze.isPinned()) return;
        boolean firePress = false;
        if (deferredClickRecoilPending) {
            if (deferredRecoilDelayTicks > 1) {
                deferredRecoilDelayTicks--;
            } else {
                firePress = true;
                deferredClickRecoilPending = false;
                deferredRecoilDelayTicks = 0;
            }
        }
        boolean lift = deferredReleaseLiftPending;
        deferredReleaseLiftPending = false;
        if (firePress && !isBlockedByActiveSaccade() && RNG.nextFloat() < HumanRhythmEngine.getClickRecoilProb()) {
            applyClickMicroRecoilNow(player);
        } else if (lift && (!active || springSettled) && RNG.nextFloat() < HumanRhythmEngine.getClickRecoilProb() * 0.62f) {
            applyReleaseMicroLiftNow(player);
        }
        if (!deferredClickRecoilPending) {
            releaseInertiaVelYaw = 0.0;
            releaseInertiaVelPitch = 0.0;
        }
    }

    private static void applyClickMicroRecoilNow(LocalPlayer player) {
        // Session-biased recoil in explicit mouse counts (X coupled to -SESSION_DOMINANT_DIR)
        long dx = HumanRhythmEngine.sampleTruncatedGaussianLong(HumanRhythmEngine.getRecoilBiasCountsX(), 0.92, -2L, 2L);
        long dy = HumanRhythmEngine.sampleTruncatedGaussianLong(HumanRhythmEngine.getRecoilBiasCountsY(), 0.82, -2L, 2L);
        if (dx == 0L && dy == 0L) return;
        queueExactMouseCounts(player, dx, dy);
    }

    private static void applyReleaseMicroLiftNow(LocalPlayer player) {
        // Finger lift exerts lighter, slightly upward-biased (-Y pitch counts) micro-deflection,
        // blended with brief damped inertial coasting if the hand was actively leading pre-break.
        double gcd = Math.max(1.0e-4, getMouseGcd());
        double coastX = HumanRhythmEngine.softBound((releaseInertiaVelYaw * 0.30) / gcd, -1.6, 1.6);
        double coastY = HumanRhythmEngine.softBound((releaseInertiaVelPitch * 0.30) / gcd, -1.4, 1.4);
        releaseInertiaVelYaw = 0.0;
        releaseInertiaVelPitch = 0.0;
        long dx = HumanRhythmEngine.sampleTruncatedGaussianLong(
                HumanRhythmEngine.getRecoilBiasCountsX() * 0.35 + coastX, 0.58, -2L, 2L);
        long dy = HumanRhythmEngine.sampleTruncatedGaussianLong(
                -0.28 + HumanRhythmEngine.getRecoilBiasCountsY() * 0.20 + coastY, 0.55, -2L, 2L);
        if (dx == 0L && dy == 0L) return;
        queueExactMouseCounts(player, dx, dy);
    }

    public static boolean isSwingInProgress() {
        return active && !springSettled && elapsedTicks < maxSpringTicks;
    }

    public static int getPlannedSwingTicks() {
        return Math.max(totalTicks, minSpringTicks);
    }

    /**
     * VPT-calibrated mid-break hand steadiness + anticipatory pre-break camera lead while continuously
     * holding left-click on a block:
     * <ul>
     *   <li>First ~72% of break: holds completely steady on ~65.7% of ticks (matching VPT human miners)
     *       with ultra-subtle 1-count postural micro-sway on the remaining ticks, tightly clamped inside the face.</li>
     *   <li>Final ~28% of break (when {@code nextTargetPoint != null}): gently drifts 1-3 counts toward the
     *       upcoming block while staying strictly within the current block face so progress never resets
     *       (matching VPT's 91.7% direction-aligned pre-break lead).</li>
     * </ul>
     */
    public static void applyMiningHoldSteadinessAndLead(LocalPlayer player, Vec3 anchorPoint, Vec3 nextTargetPoint,
                                                        double breakProgressFrac, DigPlannerMath.BreakPace pace) {
        applyMiningHoldSteadinessAndLead(player, anchorPoint, nextTargetPoint, breakProgressFrac,
                pace, false, digPursuitTargetRadius);
    }

    public static void applyMiningHoldSteadinessAndLead(LocalPlayer player, Vec3 anchorPoint, Vec3 nextTargetPoint,
                                                        double breakProgressFrac, DigPlannerMath.BreakPace pace,
                                                        boolean sweepCarry, double targetRadiusBlocks) {
        DigPlannerMath.BreakPace effPace = pace != null ? pace : DigPlannerMath.BreakPace.STANDARD;
        double defaultStart = (effPace == DigPlannerMath.BreakPace.SLOW) ? 0.78 : DigPlannerMath.VPT_ANTICIPATORY_LEAD_START_FRAC;
        applyMiningHoldSteadinessAndLead(player, anchorPoint, nextTargetPoint, breakProgressFrac,
                effPace, sweepCarry, targetRadiusBlocks, defaultStart);
    }

    public static void applyMiningHoldSteadinessAndLead(LocalPlayer player, Vec3 anchorPoint, Vec3 nextTargetPoint,
                                                        double breakProgressFrac, DigPlannerMath.BreakPace pace,
                                                        boolean sweepCarry, double targetRadiusBlocks,
                                                        double leadStartFrac) {
        applyMiningHoldSteadinessAndLead(player, anchorPoint, nextTargetPoint, breakProgressFrac,
                pace, sweepCarry, targetRadiusBlocks, leadStartFrac, 0);
    }

    public static void applyMiningHoldSteadinessAndLead(LocalPlayer player, Vec3 anchorPoint, Vec3 nextTargetPoint,
                                                        double breakProgressFrac, DigPlannerMath.BreakPace pace,
                                                        boolean sweepCarry, double targetRadiusBlocks,
                                                        double leadStartFrac, int ticksOnBlock) {
        if (player == null || anchorPoint == null || (active && !springSettled) || RotationFreeze.isPinned()) return;

        Vec3 eye = player.getEyePosition();
        float[] anchorIdeal = computeAngles(eye, anchorPoint);
        float biasYaw = active ? endBiasYaw : HumanRhythmEngine.getAimEndBiasYawDeg();
        float biasPitch = active ? endBiasPitch : HumanRhythmEngine.getAimEndBiasPitchDeg();
        float anchorYaw = anchorIdeal[0] + biasYaw;
        float anchorPitch = Mth.clamp(anchorIdeal[1] + biasPitch, -90.0f, 90.0f);
        float gcd = Math.max(1.0e-4f, getMouseGcd());

        double eyeDist = Math.max(0.75, eye.distanceTo(anchorPoint));
        double maxFaceLeadDeg = Math.max(gcd * 3.0,
                DigPlannerMath.computeMaxFaceLeadDeg(eyeDist, targetRadiusBlocks));

        DigPlannerMath.BreakPace effPace = pace != null ? pace : DigPlannerMath.BreakPace.STANDARD;
        double leadWeight = DigPlannerMath.computeContinuousLeadWeight(breakProgressFrac, effPace, sweepCarry, leadStartFrac);
        boolean activelyLeading = leadWeight > 0.02 && nextTargetPoint != null;
        // Inform tick()'s post-settle anchor tracking that deliberate pre-break lead is active so it
        // does not yank the crosshair back toward anchorPoint during the final ~28% of a break.
        miningLeadActiveCapDeg = activelyLeading ? maxFaceLeadDeg : 0.0;
        if (!activelyLeading) {
            miningLeadPaused = false;
        }
        if (pendingCountsX != 0L || pendingCountsY != 0L) return;

        double curOffYaw = wrapDegreesDouble((double) player.getYRot() - anchorYaw);
        double curOffPitch = (double) player.getXRot() - anchorPitch;
        double curOffAnchorDeg = Math.hypot(curOffYaw, curOffPitch);

        if (activelyLeading) {
            // 2-state Markov lead hesitation produces organic human micro-pulses (move 2-4t, hold 1-2t)
            miningLeadPaused = DigPlannerMath.stepLeadHesitationState(
                    miningLeadPaused, leadWeight, HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble());
            if (miningLeadPaused) {
                springVelYaw *= 0.45;
                springVelPitch *= 0.45;
                miningHoldStillState = true;
                return;
            }
            float[] nextIdeal = computeAngles(eye, nextTargetPoint);
            float toNextYaw = Mth.wrapDegrees(nextIdeal[0] - player.getYRot());
            float toNextPitch = nextIdeal[1] - player.getXRot();
            double toNextMag = Math.hypot(toNextYaw, toNextPitch);
            double edgeScale = DigPlannerMath.computeSoftLeadStepScale(curOffAnchorDeg, maxFaceLeadDeg);
            if (toNextMag > 2.0 && edgeScale > 0.04) {
                // Smooth pre-break drift across the current block face toward the next block,
                // coupled to angular distance, speed/smoothness, handedness, and 1/f pace,
                // and projected smoothly inside maxFaceLeadDeg instead of silently dropping ticks.
                SleekConfig cfg = SleekConfig.get();
                double baseStepDeg = DigPlannerMath.computeAnticipatoryLeadStepDeg(
                        leadWeight, edgeScale, toNextMag,
                        cfg.buildSpeed, cfg.aimSmoothness,
                        HumanRhythmEngine.getHandednessMultiplier(toNextYaw),
                        HumanRhythmEngine.getPaceMultiplier());
                double stepDeg = baseStepDeg * Math.exp(RNG.nextGaussian() * 0.24);
                double ux = toNextYaw / toNextMag;
                double uy = toNextPitch / toNextMag;
                LookTrajectoryMath.CorrelatedDriftStep leadDrift = stepDegreeWristDrift(0.085, 0.048);
                double leadStepXDeg = ux * stepDeg + leadDrift.x();
                double leadStepYDeg = uy * stepDeg + leadDrift.y();
                double rawLeadMagDeg = Math.hypot(leadStepXDeg, leadStepYDeg);
                double maxLeadDeg = Math.max(gcd * 3.5, 0.34 * Math.exp(RNG.nextGaussian() * 0.24));
                double softLeadMagDeg = LookTrajectoryMath.softCapSpeed(rawLeadMagDeg, maxLeadDeg * 0.58, maxLeadDeg * 1.18);
                if (rawLeadMagDeg > 1.0e-6 && softLeadMagDeg < rawLeadMagDeg) {
                    double leadScale = softLeadMagDeg / rawLeadMagDeg;
                    leadStepXDeg *= leadScale;
                    leadStepYDeg *= leadScale;
                }
                long dx = Math.round(leadStepXDeg / gcd);
                long dy = Math.round(leadStepYDeg / gcd);
                LookTrajectoryMath.LeadCountStep proj = LookTrajectoryMath.projectLeadCountsWithinCap(
                        curOffYaw, curOffPitch, dx, dy, gcd, maxFaceLeadDeg * 0.85);
                if (proj.dx() != 0L || proj.dy() != 0L) {
                    queueExactMouseCounts(player, proj.dx(), proj.dy());
                    springVelYaw = proj.dx() * (double) gcd;
                    springVelPitch = proj.dy() * (double) gcd;
                    miningHoldStillState = false;
                    return;
                }
            }
        }

        // Ultra-subtle downward wrist-relaxation sag accumulator on prolonged slow-block holds (>= 18 ticks)
        double fatigue = HumanRhythmEngine.getFatigueLevel();
        if (ticksOnBlock >= 18) {
            miningRelaxPhaseRad += 0.24 * (0.82 + RNG.nextDouble() * 0.36);
            if (miningRelaxPhaseRad > Math.PI * 200.0) {
                miningRelaxPhaseRad -= Math.PI * 200.0;
            }
            miningRelaxPitchAccumDeg += DigPlannerMath.computeMiningHoldRelaxationPitchStep(
                    ticksOnBlock, fatigue, miningRelaxPhaseRad);
            miningRelaxPitchAccumDeg = Math.min(miningRelaxPitchAccumDeg, gcd * 1.4);
        } else {
            miningRelaxPitchAccumDeg = 0.0;
        }

        // Mid-break steadiness: 2-state Markov dwell matching VPT's 65.7% stationary stillness fraction
        // with realistic 3-10 tick still runs punctuated by 1-3 tick postural micro-adjustments,
        // coupled gently to standing eye distance (further stance = smaller angular tremor).
        double distStillOff = DigPlannerMath.computeDistanceStillnessOffset(eyeDist);
        double stillProb = Math.max(0.50, Math.min(0.82,
                (DigPlannerMath.VPT_MID_BREAK_STILL_PROB - fatigue * 0.04 + distStillOff)
                        / Math.max(0.75, HumanRhythmEngine.getJitterScale())));
        miningHoldStillState = DigPlannerMath.stepMidBreakStillnessState(
                miningHoldStillState, stillProb, RNG.nextDouble());
        if (miningHoldStillState) return;

        float wave = HumanRhythmEngine.nextPosturalWave(0.18f);
        // Temporally persistent, tilted 2D wrist-ellipse OU tremor (coupled X/Y instead of independent Gaussians)
        double wristTiltRad = Math.atan(HumanRhythmEngine.getWristBowRatio() * 2.2);
        LookTrajectoryMath.CorrelatedDriftStep corr = LookTrajectoryMath.stepWristEllipseDrift(
                wristOuX, wristOuY, 0.64, wristTiltRad, 0.56, 0.30, 1.35,
                RNG.nextGaussian(), RNG.nextGaussian());
        wristOuX = corr.x();
        wristOuY = corr.y();
        // Subtle restoring bias toward anchor + gentle wrist-relaxation pitch sag + rare +/-2 count recenter
        double restoreX = -curOffYaw * 0.18 / gcd;
        double restoreY = -curOffPitch * 0.18 / gcd;
        double relaxY = miningRelaxPitchAccumDeg / gcd;
        double wantX = (wave * 0.30 + HumanRhythmEngine.getRecoilBiasCountsX() * 0.12 + restoreX * 0.34) + corr.x();
        double wantY = (wave * 0.22 + HumanRhythmEngine.getRecoilBiasCountsY() * 0.10 + restoreY * 0.34 + relaxY * 0.44) + corr.y();
        long maxCount = (curOffAnchorDeg > gcd * 2.2 && RNG.nextDouble() < 0.12) ? 2L : 1L;
        long dx = Math.clamp(Math.round(wantX), -maxCount, maxCount);
        long dy = Math.clamp(Math.round(wantY), -maxCount, maxCount);
        if (dx == 0L && dy == 0L) return;
        double candYaw = (double) player.getYRot() + dx * (double) gcd;
        double candPitch = Math.clamp((double) player.getXRot() + dy * (double) gcd, -90.0, 90.0);
        double maxDrift = Math.max(gcd * 2.5, Math.min(1.65, maxFaceLeadDeg * 0.62));
        if (Math.hypot(wrapDegreesDouble(anchorYaw - candYaw), anchorPitch - candPitch) <= maxDrift) {
            queueExactMouseCounts(player, dx, dy);
            if (dy > 0L) {
                miningRelaxPitchAccumDeg = Math.max(0.0, miningRelaxPitchAccumDeg - dy * (double) gcd);
            }
        }
    }

    /**
     * Gentle physiological hand steadiness while holding left-click on a block (backward-compatible entry point).
     */
    public static void applyMiningMicroDrift(LocalPlayer player, Vec3 anchorPoint) {
        applyMiningHoldSteadinessAndLead(player, anchorPoint, null, 0.0, DigPlannerMath.BreakPace.STANDARD);
    }

    public static void resetAll() {
        clear();
        pendingCountsX = 0L;
        pendingCountsY = 0L;
        appliedCountsX = 0L;
        appliedCountsY = 0L;
        tickTotalCountsX = 0L;
        tickTotalCountsY = 0L;
        tickTraveledCountsMag = 0.0;
        carryX = 0.0;
        carryY = 0.0;
        lastFlushedCountsMag = 0L;
        lastTickDeltaYaw = 0f;
        lastTickDeltaPitch = 0f;
        prevTickSpeedDeg = 0.0;
        tickAccelSlopeNorm = 0.0;
        subTickRateNoise = 0f;
        lastFrameNanos = 0L;
        tickStartNanos = 0L;
        singleCountReleasePhase = 0.5;
        wristOuX = 0.0;
        wristOuY = 0.0;
        degreeOuX = 0.0;
        degreeOuY = 0.0;
        tickSpeedCapMult = 1.0;
        deferredClickRecoilPending = false;
        deferredRecoilDelayTicks = 0;
        deferredReleaseLiftPending = false;
        miningRelaxPhaseRad = RNG.nextDouble() * Math.PI * 2.0;
        cumulativeSameDirYawDeg = 0.0;
        lastYawSweepSign = 0;
    }

    /**
     * Gentle anticipatory head-eye drift toward an upcoming point (e.g., next build block or cluster)
     * during brief pauses or walking arrival without interrupting an active target flick.
     */
    public static void nudgeGazeToward(LocalPlayer player, Vec3 upcomingPoint, float maxYawStep, float maxPitchStep) {
        if (player == null || upcomingPoint == null || active || RotationFreeze.isPinned()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui.screen() != null) return;
        float[] ideal = computeAngles(player.getEyePosition(), upcomingPoint);
        steerSmoothInternal(player, ideal[0] + HumanRhythmEngine.getAimEndBiasYawDeg(),
                ideal[1] + HumanRhythmEngine.getAimEndBiasPitchDeg(), maxYawStep, maxPitchStep);
    }

    /**
     * Non-exponential bell-curved steering impulse with natural cross-axis wrist drift
     * (replaces geometric dy * gain lerps across Navigator, Scaffold, Clutch, and idle gaze).
     */
    public static void steerSmooth(LocalPlayer player, float desiredYaw, float desiredPitch,
                                   float maxYawStep, float maxPitchStep) {
        if (RotationFreeze.isPinned()) return;
        if (active) clear();
        steerSmoothInternal(player, desiredYaw, desiredPitch, maxYawStep, maxPitchStep);
    }

    private static void steerSmoothInternal(LocalPlayer player, float desiredYaw, float desiredPitch,
                                            float maxYawStep, float maxPitchStep) {
        if (player == null || RotationFreeze.isPinned()) return;
        float dy = Mth.wrapDegrees(desiredYaw - player.getYRot());
        float dp = Mth.clamp(desiredPitch, -90.0f, 90.0f) - player.getXRot();
        float dist = (float) Math.hypot(dy, dp);
        if (dist < getMouseGcd() * 0.5f) return;

        // S-curve velocity profile: brisk mid-arc, soft launch/arrival (breaks constant-ratio exponential tails)
        double norm = Mth.clamp(dist / Math.max(8.0, maxYawStep * 2.4), 0.10, 1.0);
        double frac = (0.18 + 0.34 * Math.sin(norm * Math.PI * 0.5)) * Math.exp(RNG.nextGaussian() * 0.14);
        double rawStepY = dy * frac;
        double rawStepP = dp * frac;
        // Soft radial L2 ceiling with per-tick envelope jitter eliminates flat-top runs (e.g. constant +/-2.794 deg)
        double rawMag = Math.hypot(rawStepY, rawStepP);
        double baseCap = Math.max(0.6, Math.hypot(maxYawStep * 0.85, maxPitchStep * 0.55));
        double jitteredCap = Math.max(0.5, baseCap * Math.exp(RNG.nextGaussian() * 0.15));
        double softMag = LookTrajectoryMath.softCapSpeed(rawMag, jitteredCap * 0.66, jitteredCap * 1.18);
        if (rawMag > 1.0e-5 && softMag < rawMag) {
            double sc = softMag / rawMag;
            rawStepY *= sc;
            rawStepP *= sc;
        }
        float stepY = (float) rawStepY;
        float stepP = (float) rawStepP;

        // Coupled tilted wrist-ellipse drift so steering never produces zero-variance straight lines
        LookTrajectoryMath.CorrelatedDriftStep steerDrift = stepDegreeWristDrift(0.065, 0.036);
        stepY += (float) steerDrift.x();
        stepP += (float) steerDrift.y();
        if (Math.abs(stepY) > 0.7f && Math.abs(stepP) < 0.15f) {
            stepP += (float) (RNG.nextGaussian() * 0.16 + HumanRhythmEngine.getWristBowSteerDeg());
        } else if (Math.abs(stepP) > 0.7f && Math.abs(stepY) < 0.15f) {
            stepY += (float) (RNG.nextGaussian() * 0.18 + HumanRhythmEngine.getWristBowSteerDeg() * 0.75f);
        }
        applyQuantizedRotation(player, player.getYRot() + stepY, Mth.clamp(player.getXRot() + stepP, -90.0f, 90.0f));
    }

    public static int logNormalTicks(double median, double sigma, int min, int max) {
        return RhythmMath.sampleLogNormalTicks(RNG, median, sigma, min, max);
    }

    public static int exponentialTicks(double mean, int min, int max) {
        return RhythmMath.sampleExponentialTicks(RNG, mean, min, max);
    }

    public static void tickIdleOrEating(LocalPlayer player) {
        tickIdleOrEating(player, false);
    }

    /**
     * Subtle physiological gaze sway and occasional ambient head checks while idle,
     * eating, or pausing. When {@code deepAfk} is true, stops fidgeting hands-off-mouse.
     */
    public static void tickIdleOrEating(LocalPlayer player, boolean deepAfk) {
        if (player == null || active || deepAfk || RotationFreeze.isPinned()) return;
        if (idleLookActive) {
            float dy = Mth.wrapDegrees(idleYawTarget - player.getYRot());
            float dp = idlePitchTarget - player.getXRot();
            steerSmoothInternal(player, idleYawTarget, HumanRhythmEngine.softBoundFloat(idlePitchTarget, -75.0f, 75.0f), 4.8f, 3.4f);
            if (--idleLookTicks <= 0 || (Math.abs(dy) < 0.9f && Math.abs(dp) < 0.9f)) {
                idleLookActive = false;
                idleGazeCooldown = exponentialTicks(18.0, 8, 52);
            }
            return;
        }
        if (idleGazeCooldown > 0) {
            idleGazeCooldown--;
            if (holdTwitchCooldown > 0) {
                holdTwitchCooldown--;
            } else if (!player.isUsingItem()) {
                holdTwitchCooldown = HumanRhythmEngine.exGaussianTicks(12.0, 3.0, 4.0, 6, 24);
                long jx = HumanRhythmEngine.sampleTruncatedGaussianLong(HumanRhythmEngine.getRecoilBiasCountsX() * 0.35, 0.85, -2L, 2L);
                long jy = HumanRhythmEngine.sampleTruncatedGaussianLong(HumanRhythmEngine.getRecoilBiasCountsY() * 0.25, 0.70, -2L, 2L);
                if (jx != 0L || jy != 0L) {
                    queueExactMouseCounts(player, jx, jy);
                }
            }
            return;
        }
        // Periodic ambient glance while waiting or eating: mix horizon scan, hotbar/downward check, and curiosity turn
        float gazeRoll = RNG.nextFloat();
        if (gazeRoll < 0.24f) {
            // Brief natural horizon-level check
            idleYawTarget = player.getYRot() + HumanRhythmEngine.getAimEndBiasYawDeg() + (float) (RNG.nextGaussian() * 18.0);
            idlePitchTarget = HumanRhythmEngine.softBoundFloat(4.0f + HumanRhythmEngine.getAimEndBiasPitchDeg() + (float) (RNG.nextGaussian() * 6.0), -65.0f, 65.0f);
            idleLookTicks = HumanRhythmEngine.exGaussianTicks(13.0, 3.0, 4.0, 9, 26);
        } else if (gazeRoll < 0.42f && !player.isUsingItem()) {
            // Subtle brief downward glance (checking footing / build base)
            idleYawTarget = player.getYRot() + HumanRhythmEngine.getAimEndBiasYawDeg() + (float) (RNG.nextGaussian() * 7.5);
            idlePitchTarget = HumanRhythmEngine.softBoundFloat(31.0f + HumanRhythmEngine.getAimEndBiasPitchDeg() + (float) (RNG.nextGaussian() * 6.5), -65.0f, 65.0f);
            idleLookTicks = HumanRhythmEngine.exGaussianTicks(10.0, 2.5, 3.0, 7, 20);
        } else {
            boolean wideFidget = RNG.nextFloat() < 0.28f;
            float yawSigma = wideFidget ? 19.0f : 9.5f;
            float pitchSigma = wideFidget ? 8.0f : 4.2f;
            idleYawTarget = player.getYRot() + HumanRhythmEngine.getAimEndBiasYawDeg() + (float) (RNG.nextGaussian() * yawSigma);
            idlePitchTarget = HumanRhythmEngine.softBoundFloat(player.getXRot() + HumanRhythmEngine.getAimEndBiasPitchDeg() + (float) (RNG.nextGaussian() * pitchSigma), -65.0f, 65.0f);
            idleLookTicks = wideFidget
                    ? HumanRhythmEngine.exGaussianTicks(16.0, 3.5, 4.5, 11, 30)
                    : HumanRhythmEngine.exGaussianTicks(11.0, 2.5, 3.0, 7, 22);
        }
        idleLookActive = true;
    }

    private static Vec3 effectiveAimEye(LocalPlayer player) {
        Vec3 eye = player.getEyePosition();
        if (preAimEyeOffsetY > 0.0) {
            if (player.onGround()) {
                return eye.add(0.0, preAimEyeOffsetY, 0.0);
            }
            double vy = player.getDeltaMovement().y;
            if (vy > 0.0) {
                return eye.add(0.0, vy * 0.65, 0.0);
            }
        }
        return eye;
    }

    public static Vec3 getTargetPoint() {
        return targetPoint;
    }

    /**
     * Smoothly updates the live look target point (e.g., as player footing shifts slightly
     * during excavation) without resetting the active head spring or trajectory state.
     */
    public static void updateTargetPoint(Vec3 newTargetPoint) {
        if (!active || targetPoint == null || newTargetPoint == null || RotationFreeze.isPinned()) return;
        if (newTargetPoint.distanceToSqr(targetPoint) > 0.03 * 0.03) {
            targetPoint = newTargetPoint;
        }
    }

    public static boolean isActive() {
        return active;
    }

    /**
     * Strictly true ONLY after the full mouse trajectory has arrived AND crosshair is tightly on target.
     */
    public static boolean isFrozenSettled() {
        return isFrozenSettled(1.35f);
    }

    public static boolean isFrozenSettled(float baseToleranceDeg) {
        return isFullySettled(baseToleranceDeg);
    }

    public static boolean isFullySettled() {
        return isFullySettled(1.35f);
    }

    public static boolean isFullySettled(float baseToleranceDeg) {
        Minecraft mc = Minecraft.getInstance();
        if (!active || targetPoint == null || mc.player == null) return false;
        if (!springSettled) return false;
        if (SleekConfig.get().vanillaParity.freezeRotationOnClick) {
            if (pendingCountsX != 0L || pendingCountsY != 0L
                    || tickTotalCountsX != 0L || tickTotalCountsY != 0L
                    || lastFlushedCountsMag != 0L) {
                return false;
            }
            LocalPlayerAccessor acc = (LocalPlayerAccessor) mc.player;
            if (Math.abs(Mth.wrapDegrees(mc.player.getYRot() - acc.sleek$getLastSentYRot())) > 1.0e-3f
                    || Math.abs(mc.player.getXRot() - acc.sleek$getLastSentXRot()) > 1.0e-3f) {
                return false;
            }
        } else if (Math.abs(pendingCountsX) > 2L || Math.abs(pendingCountsY) > 2L) {
            return false;
        }

        float[] ideal = computeAngles(effectiveAimEye(mc.player), targetPoint);
        float tgtYaw = ideal[0] + endBiasYaw;
        float tgtPitch = Mth.clamp(ideal[1] + endBiasPitch, -90.0f, 90.0f);
        float tol = Math.max(baseToleranceDeg, getMouseGcd() * 1.15f + 0.2f);
        return LookTrajectoryMath.isWithinAimTolerance(mc.player.getYRot(), mc.player.getXRot(), tgtYaw, tgtPitch, tol, tol);
    }

    /**
     * Allows true mid-deceleration clicks on the final corrective deceleration ticks when live rotation
     * is squarely on target.
     */
    public static boolean isClickWindowReady(float maxTolDeg) {
        SleekConfig cfg = SleekConfig.get();
        boolean freezeRot = cfg.vanillaParity != null && cfg.vanillaParity.freezeRotationOnClick;
        boolean allowSoftFlow = cfg.naturalFlowPlacement
                && cfg.vanillaParity != null
                && cfg.vanillaParity.allowSoftMotionClicks;
        if (freezeRot && !allowSoftFlow) {
            return isFrozenSettled(maxTolDeg);
        }
        Minecraft mc = Minecraft.getInstance();
        if (!active || targetPoint == null || mc.player == null) return false;
        if (pendingCountsX != 0L || pendingCountsY != 0L) return false;
        long maxLastCounts = allowSoftFlow ? 2L : 6L;
        if (lastFlushedCountsMag > maxLastCounts) return false;
        if (!springSettled && (!springCorrectivePhase || springCorrectDwellTicks > 0 || elapsedTicks < minSpringTicks)) {
            return false;
        }
        if (freezeRot) {
            LocalPlayerAccessor acc = (LocalPlayerAccessor) mc.player;
            float maxSentDrift = Math.min(1.25f, Math.max(0.35f, getMouseGcd() * 2.5f + 0.15f));
            if (Math.abs(Mth.wrapDegrees(mc.player.getYRot() - acc.sleek$getLastSentYRot())) > maxSentDrift
                    || Math.abs(mc.player.getXRot() - acc.sleek$getLastSentXRot()) > maxSentDrift) {
                return false;
            }
        }

        float[] ideal = computeAngles(effectiveAimEye(mc.player), targetPoint);
        float tgtYaw = ideal[0] + endBiasYaw;
        float tgtPitch = Mth.clamp(ideal[1] + endBiasPitch, -90.0f, 90.0f);
        float effTol = allowSoftFlow
                ? Math.min(maxTolDeg, Math.max(1.25f, getMouseGcd() * 1.5f + 0.35f))
                : maxTolDeg;
        return LookTrajectoryMath.isWithinAimTolerance(mc.player.getYRot(), mc.player.getXRot(), tgtYaw, tgtPitch, effTol, effTol);
    }

    /**
     * Responsive mining readiness check:
     * <ul>
     *   <li>When {@code sweepCarry} is true (LMB already held continuously, zero {@code RotationFreeze} click chop):
     *       returns ready as soon as the crosshair smoothly reaches the target face tolerance.</li>
     *   <li>When {@code sweepCarry} is false (fresh discrete LMB press): waits for deceleration &lt;= 1 queued
     *       mouse count so initial clicks never chop an active camera swing.</li>
     * </ul>
     */
    public static boolean isDigCrosshairReady(float maxTolDeg) {
        return isDigCrosshairReady(maxTolDeg, false);
    }

    public static boolean isDigCrosshairReady(float maxTolDeg, boolean sweepCarry) {
        Minecraft mc = Minecraft.getInstance();
        if (!active || targetPoint == null || mc.player == null || RotationFreeze.isPinned()) return false;
        if (!sweepCarry) {
            if (!springSettled && elapsedTicks < minSpringTicks) return false;
            double velMag = Math.hypot(springVelYaw, springVelPitch);
            SleekConfig cfg = SleekConfig.get();
            boolean freezeRot = cfg.vanillaParity == null || cfg.vanillaParity.freezeRotationOnClick;
            double tau = 0.0;
            if (digPursuitMode) {
                double effEl = Math.max(0.0, elapsedTicks - digPursuitDwellUsed);
                double dur = Math.max(1.0, digPursuitDuration);
                LookTrajectoryMath.ObliqueAxisDesync desync = digPursuitAxisDesync;
                double yTau = LookTrajectoryMath.computeAxisProgress(effEl, dur, desync.yawLagTicks(), desync.yawDurScale());
                double pTau = LookTrajectoryMath.computeAxisProgress(effEl, dur, desync.pitchLagTicks(), desync.pitchDurScale());
                tau = Math.min(yTau, pTau);
            }
            boolean decelPhase = springCorrectivePhase || (digPursuitMode && tau >= digPursuitReadyTau);
            if (freezeRot) {
                if (!springSettled && (!decelPhase || velMag > digPursuitReadyVel)) {
                    return false;
                }
                if (Math.abs(pendingCountsX) + Math.abs(pendingCountsY) > 1L) {
                    return false;
                }
            } else if (!springSettled && velMag > (digPursuitReadyVel * 1.9) && !decelPhase) {
                return false;
            }
        }
        float[] ideal = computeAngles(effectiveAimEye(mc.player), targetPoint);
        float tgtYaw = ideal[0] + endBiasYaw;
        float tgtPitch = Mth.clamp(ideal[1] + endBiasPitch, -90.0f, 90.0f);
        float tol = Math.max(maxTolDeg, getMouseGcd() * 1.5f + 0.5f);
        return LookTrajectoryMath.isWithinAimTolerance(mc.player.getYRot(), mc.player.getXRot(), tgtYaw, tgtPitch, tol, tol);
    }

    /**
     * Smoothly tracks target point across a brisk damped spring transition when the player's eye shifts
     * (e.g. pressing Shift to sneak on scaffolding right before clicking).
     */
    public static void fastPitchTrack(Vec3 target) {
        if (RotationFreeze.isPinned()) return;
        Minecraft mc = Minecraft.getInstance();
        if (!active || mc.player == null || target == null) {
            aimAt(target);
            return;
        }
        HumanRhythmEngine.driftLookParams();
        targetPoint = target;
        startYaw = mc.player.getYRot();
        startPitch = mc.player.getXRot();
        float[] ideal = computeAngles(effectiveAimEye(mc.player), target);
        endBiasYaw = HumanRhythmEngine.getAimEndBiasYawDeg() * 0.65f;
        endBiasPitch = HumanRhythmEngine.getAimEndBiasPitchDeg() * 0.65f;
        targetYaw = ideal[0] + endBiasYaw;
        targetPitch = Mth.clamp(ideal[1] + endBiasPitch, -90.0f, 90.0f);
        float yawDiff = Mth.wrapDegrees(targetYaw - startYaw);
        float pitchDiff = targetPitch - startPitch;
        float angularDist = (float) Math.hypot(yawDiff, pitchDiff);
        plannedDeltaYaw = yawDiff;
        plannedDeltaPitch = pitchDiff;
        plannedDistDeg = angularDist;

        springOffsetYaw = 0.0;
        springOffsetPitch = 0.0;
        springVelYaw = 0.0;
        springVelPitch = 0.0;
        springZeta = HumanRhythmEngine.softBound(HumanRhythmEngine.getHeadDampingRatio() + 0.14, 0.72, 0.88);
        springOmega = HumanRhythmEngine.softBound(0.75 * HumanRhythmEngine.getHeadSpringOmegaScale(), 0.55, 1.15);
        springCorrectZeta = 0.94;
        springCorrectOmega = springOmega * 1.18;
        springPassedTarget = false;
        springCorrectivePhase = false;
        springCorrectDwellTicks = 0;
        springSettled = false;
        digPursuitMode = false;
        digPursuitOvershoot = false;
        digPursuitAxisDesync = LookTrajectoryMath.ObliqueAxisDesync.NONE;
        digPursuitPitchSkew = 0.92;
        miningLeadPaused = false;
        miningLeadActiveCapDeg = 0.0;
        lastPrimaryBowEnv = 0.0;
        bowEnvAtCorrectiveStart = 0.0;
        errMagAtCorrectiveStart = 1.0;

        int duration = Math.max(3, Math.min(7,
                (int) Math.round(angularDist / (5.2 + HumanRhythmEngine.nextBeta(2.0, 2.0) * 3.8)) + 2));
        minSpringTicks = 3;
        maxSpringTicks = duration + 4;
        totalTicks = duration;
        elapsedTicks = 0;
        arcYawBow = 0f;
        arcPitchBow = (angularDist > 2.0f)
                ? (float) ((RNG.nextGaussian() * 0.45 + HumanRhythmEngine.getWristBowRatio()) * HumanRhythmEngine.softBound(angularDist * 0.07, 0.2, 1.4))
                : 0f;
        ouYaw = 0f;
        ouPitch = 0f;
        ouYawVel = 0f;
        ouPitchVel = 0f;
    }

    /**
     * True after the initial human flick completes when the player's eye is actively moving vertically
     * (mid-jump or treading water), so live micro-tracking counts don't block a valid crosshair hit.
     */
    public static boolean isAirborneTrackingReady() {
        Minecraft mc = Minecraft.getInstance();
        if (!active || targetPoint == null || mc.player == null) return false;
        if (!springSettled && elapsedTicks < totalTicks) return false;

        float[] ideal = computeAngles(effectiveAimEye(mc.player), targetPoint);
        return LookTrajectoryMath.isWithinAimTolerance(mc.player.getYRot(), mc.player.getXRot(), ideal[0], ideal[1], 5.0f, 7.5f);
    }

    /**
     * Called once at the very start of START_CLIENT_TICK (before HumanPlacer runs) so any final 0..2
     * leftover mouse counts from the previous 50ms frame-glide settle cleanly before raycasts & clicks.
     */
    public static boolean flushPendingFrameStep(LocalPlayer player) {
        Minecraft mc = Minecraft.getInstance();
        double sensCube8 = getVanillaSensitivityFactor();
        double degPerCount = sensCube8 * 0.15;
        if (RotationFreeze.isPinned()) {
            clearPendingCounts();
            lastTickDeltaYaw = (float) (appliedCountsX * degPerCount);
            lastTickDeltaPitch = (float) (appliedCountsY * degPerCount);
            prevTickSpeedDeg = Math.hypot(lastTickDeltaYaw, lastTickDeltaPitch);
            appliedCountsX = 0L;
            appliedCountsY = 0L;
            tickAccelSlopeNorm = 0.0;
            lastFrameNanos = System.nanoTime();
            return false;
        }
        boolean turned = false;
        double pendingL2 = Math.hypot(pendingCountsX, pendingCountsY);
        tickSpeedCapMult = Math.clamp(Math.exp(RNG.nextGaussian() * 0.13), 0.78, 1.30);
        if (player != null && (mc == null || mc.gui.screen() == null) && pendingL2 > 0.0) {
            double rawMaxTickDeg = Mth.lerp(SleekConfig.get().aimSmoothness, 26.0f, 15.5f) * tickSpeedCapMult;
            double pendingDeg = pendingL2 * degPerCount;
            double maxTickDeg = LookTrajectoryMath.softCapSpeed(pendingDeg, rawMaxTickDeg * 0.72, rawMaxTickDeg);
            double maxFlushCounts = degPerCount > 1.0e-7
                    ? Math.max(8.0, maxTickDeg / degPerCount)
                    : pendingL2;
            long flushedX = pendingCountsX;
            long flushedY = pendingCountsY;
            if (pendingL2 > maxFlushCounts) {
                double scale = maxFlushCounts / pendingL2;
                flushedX = Math.round(pendingCountsX * scale);
                flushedY = Math.round(pendingCountsY * scale);
                if (flushedX == 0L && flushedY == 0L) {
                    if (Math.abs(pendingCountsX) >= Math.abs(pendingCountsY)) {
                        flushedX = Long.signum(pendingCountsX);
                    } else {
                        flushedY = Long.signum(pendingCountsY);
                    }
                }
                flushedX = clampTowardPending(flushedX, pendingCountsX);
                flushedY = clampTowardPending(flushedY, pendingCountsY);
            }
            lastFlushedCountsMag = Math.abs(flushedX) + Math.abs(flushedY);
            player.turn(flushedX * sensCube8, flushedY * sensCube8);
            ManualInputGuard.advanceExpectedLook(player, (float) (flushedX * degPerCount), (float) (flushedY * degPerCount));
            appliedCountsX += flushedX;
            appliedCountsY += flushedY;
            pendingCountsX -= flushedX;
            pendingCountsY -= flushedY;
            turned = true;
        } else {
            lastFlushedCountsMag = 0L;
            pendingCountsX = 0L;
            pendingCountsY = 0L;
        }
        // Record true velocity strictly from counts actually applied via player.turn() this tick
        lastTickDeltaYaw = (float) (appliedCountsX * degPerCount);
        lastTickDeltaPitch = (float) (appliedCountsY * degPerCount);
        prevTickSpeedDeg = Math.hypot(lastTickDeltaYaw, lastTickDeltaPitch);
        appliedCountsX = 0L;
        appliedCountsY = 0L;
        tickAccelSlopeNorm = 0.0;
        tickTotalCountsX = pendingCountsX;
        tickTotalCountsY = pendingCountsY;
        tickTraveledCountsMag = Math.hypot(pendingCountsX, pendingCountsY);
        carryX = 0.0;
        carryY = 0.0;
        long now = System.nanoTime();
        lastFrameNanos = now;
        tickStartNanos = now;
        return turned;
    }

    /**
     * Called on every render frame (LevelRenderEvents.START_MAIN) to glide queued mouse counts smoothly
     * through vanilla player.turn() at full monitor refresh rate (60/144/240+ FPS) — zero 20 FPS stutter!
     */
    public static void onRenderFrame(Minecraft mc) {
        if (mc == null || mc.player == null || mc.isPaused() || mc.gui.screen() != null) return;
        if (RotationFreeze.isPinned()) {
            clearPendingCounts();
            lastFrameNanos = System.nanoTime();
            return;
        }
        if (pendingCountsX == 0L && pendingCountsY == 0L) {
            lastFrameNanos = System.nanoTime();
            return;
        }

        long now = System.nanoTime();
        if (lastFrameNanos == 0L) lastFrameNanos = now;
        if (tickStartNanos == 0L) tickStartNanos = lastFrameNanos;
        double dtNanos = Math.clamp((double) (now - lastFrameNanos), 0.0, TICK_NANOS);
        lastFrameNanos = now;
        if (dtNanos <= 0.0) return;

        // Avoid dumping an entire queued tick burst on one frame after a lag hitch or minimize
        double elapsedInTickNanos = Math.max(0.0, (double) (now - tickStartNanos));
        double tickProgress = Math.clamp(elapsedInTickNanos / TICK_NANOS, 0.0, 1.0);
        double maxFrameStepFrac = dtNanos < TICK_NANOS * 0.90 ? 0.55 : 0.75;
        double remainingNanos = Math.max(2_000_000.0, TICK_NANOS - Math.min(elapsedInTickNanos, TICK_NANOS));
        subTickRateNoise = HumanRhythmEngine.softBoundFloat(
                subTickRateNoise * 0.72f + (float) (RNG.nextGaussian() * 0.055), -0.16f, 0.16f);
        long pendingAbs = Math.abs(pendingCountsX) + Math.abs(pendingCountsY);
        double curveWeight = (pendingAbs >= 3L)
                ? LookTrajectoryMath.computeSubTickCurvatureWeight(tickProgress, tickAccelSlopeNorm)
                : 1.0;
        double rateMod = (pendingAbs >= 4L)
                ? ((1.0 + subTickRateNoise) * curveWeight)
                : curveWeight;
        long stepX;
        long stepY;
        if (pendingAbs == 1L) {
            if (!LookTrajectoryMath.isSingleCountReleaseReady(tickProgress, singleCountReleasePhase)) {
                return;
            }
            carryX = 0.0;
            carryY = 0.0;
            stepX = pendingCountsX;
            stepY = pendingCountsY;
        } else {
            double stepFrac = Math.clamp((dtNanos / remainingNanos) * rateMod, 0.0, maxFrameStepFrac);
            carryX += pendingCountsX * stepFrac;
            carryY += pendingCountsY * stepFrac;
            stepX = clampTowardPending((long) carryX, pendingCountsX);
            stepY = clampTowardPending((long) carryY, pendingCountsY);
        }

        if (stepX != 0L || stepY != 0L) {
            carryX -= stepX;
            carryY -= stepY;
            pendingCountsX -= stepX;
            pendingCountsY -= stepY;
            double sensCube8 = getVanillaSensitivityFactor();
            double degPerCount = sensCube8 * 0.15;
            mc.player.turn(stepX * sensCube8, stepY * sensCube8);
            ManualInputGuard.advanceExpectedLook(mc.player, (float) (stepX * degPerCount), (float) (stepY * degPerCount));
            appliedCountsX += stepX;
            appliedCountsY += stepY;
        }
    }

    private static long clampTowardPending(long step, long pending) {
        return LookTrajectoryMath.clampTowardPending(step, pending);
    }

    /**
     * Advances the 2D underdamped head-rotation spring (damping zeta drawn per session, drifting)
     * using {@link LookTrajectoryMath#stepSpring2D} (4-substep RK4 integration).
     */
    private static void stepUnderdampedSpring(double goalRelYaw, double goalRelPitch, double zeta, double omega) {
        LookTrajectoryMath.SpringState2D state = new LookTrajectoryMath.SpringState2D(
                springOffsetYaw, springVelYaw, springOffsetPitch, springVelPitch);
        LookTrajectoryMath.stepSpring2D(state, goalRelYaw, goalRelPitch, zeta, omega);
        springOffsetYaw = state.y;
        springVelYaw = state.vy;
        springOffsetPitch = state.p;
        springVelPitch = state.vp;
    }

    public static void tick(LocalPlayer player) {
        if (!active || targetPoint == null || RotationFreeze.isPinned()) return;

        float[] live = computeAngles(effectiveAimEye(player), targetPoint);
        targetYaw = live[0] + endBiasYaw;
        targetPitch = Mth.clamp(live[1] + endBiasPitch, -90.0f, 90.0f);

        if (!springSettled) {
            elapsedTicks++;

            // Unwrap live target relative to startYaw around plannedDeltaYaw so ±180° turns never flip
            float liveDrift = Mth.wrapDegrees(targetYaw - (startYaw + plannedDeltaYaw));
            double goalRelYaw = plannedDeltaYaw + HumanRhythmEngine.softBound(liveDrift, -35.0, 35.0);
            double goalRelPitch = targetPitch - startPitch;

            if (digPursuitMode) {
                // True Flash & Hogan minimum-jerk Hermite quintic bell curve for mining sweeps with
                // anisotropic yaw/pitch phase & duration desynchronization on oblique flicks,
                // cross-axis overshoot curl + turnaround dwell, and organic postural landing.
                double dur = Math.max(1.5, digPursuitDuration);
                double effElapsed = Math.max(0.0, elapsedTicks - digPursuitDwellUsed);
                LookTrajectoryMath.ObliqueAxisDesync desync = digPursuitAxisDesync;
                double yawDur = Math.max(1.0, dur * desync.yawDurScale());
                double pitchDur = Math.max(1.0, dur * desync.pitchDurScale());
                double tauYaw = LookTrajectoryMath.computeAxisProgress(effElapsed, dur, desync.yawLagTicks(), desync.yawDurScale());
                double tauPitch = LookTrajectoryMath.computeAxisProgress(effElapsed, dur, desync.pitchLagTicks(), desync.pitchDurScale());
                double avgTau = 0.5 * (tauYaw + tauPitch);
                double bowEnv;
                if (digPursuitOvershoot && digPursuitOvershootFrac > 1.0e-3) {
                    double split = digPursuitPrimarySplit;
                    double peakYaw = goalRelYaw * (1.0 + digPursuitOvershootFrac) + digPursuitOvershootCurlYaw;
                    double peakPitch = goalRelPitch * (1.0 + digPursuitOvershootFrac) + digPursuitOvershootCurlPitch;
                    if (avgTau > split && digPursuitOvershootDwellPending > 0) {
                        // Brief 1-tick visual-feedback pause near peak overshoot: hold elapsed time steady
                        // so neither desynchronized axis ever teleports or discontinuities across split.
                        digPursuitOvershootDwellPending--;
                        digPursuitDwellUsed++;
                        springCorrectivePhase = true;
                        springVelYaw *= 0.25;
                        springVelPitch *= 0.25;
                        bowEnv = lastPrimaryBowEnv;
                        effElapsed = Math.max(0.0, elapsedTicks - digPursuitDwellUsed);
                        tauYaw = LookTrajectoryMath.computeAxisProgress(effElapsed, dur, desync.yawLagTicks(), desync.yawDurScale());
                        tauPitch = LookTrajectoryMath.computeAxisProgress(effElapsed, dur, desync.pitchLagTicks(), desync.pitchDurScale());
                        avgTau = 0.5 * (tauYaw + tauPitch);
                    } else {
                        // Strictly C1-continuous per-axis two-phase evaluation (each axis crosses split on its own tau)
                        LookTrajectoryMath.OvershootAxisSample ySample = LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(
                                tauYaw, split, digPursuitSkew, peakYaw, goalRelYaw, digPursuitInitVelYaw, yawDur);
                        LookTrajectoryMath.OvershootAxisSample pSample = LookTrajectoryMath.evaluateTwoPhaseOvershootAxis(
                                tauPitch, split, digPursuitPitchSkew, peakPitch, goalRelPitch, digPursuitInitVelPitch, pitchDur);
                        springOffsetYaw = ySample.position();
                        springVelYaw = ySample.velocity();
                        springOffsetPitch = pSample.position();
                        springVelPitch = pSample.velocity();
                        if (ySample.inCorrectivePhase() || pSample.inCorrectivePhase()) {
                            springCorrectivePhase = true;
                        }
                        if (avgTau <= split) {
                            bowEnv = Math.sin((avgTau / split) * Math.PI);
                            lastPrimaryBowEnv = bowEnv;
                        } else {
                            double remSplit = Math.max(0.08, 1.0 - split);
                            double t2Avg = Math.max(0.0, Math.min(1.0, (avgTau - split) / remSplit));
                            bowEnv = lastPrimaryBowEnv * (1.0 - LookTrajectoryMath.minJerkPosition(t2Avg, 1.0));
                        }
                    }
                } else {
                    springOffsetYaw = LookTrajectoryMath.hermiteQuinticPosition(
                            tauYaw, digPursuitSkew, 0.0, goalRelYaw, digPursuitInitVelYaw, yawDur);
                    springOffsetPitch = LookTrajectoryMath.hermiteQuinticPosition(
                            tauPitch, digPursuitPitchSkew, 0.0, goalRelPitch, digPursuitInitVelPitch, pitchDur);
                    springVelYaw = LookTrajectoryMath.hermiteQuinticVelocity(
                            tauYaw, digPursuitSkew, 0.0, goalRelYaw, digPursuitInitVelYaw, yawDur);
                    springVelPitch = LookTrajectoryMath.hermiteQuinticVelocity(
                            tauPitch, digPursuitPitchSkew, 0.0, goalRelPitch, digPursuitInitVelPitch, pitchDur);
                    bowEnv = Math.sin(avgTau * Math.PI);
                }

                double velMag = Math.hypot(springVelYaw, springVelPitch);
                double bowX = arcYawBow * bowEnv;
                double bowY = arcPitchBow * bowEnv;

                // Signal-dependent motor noise coupled to aimJitter with soft terminal postural floor so landing
                // never snaps mathematically dead-exact to (targetYaw, targetPitch) on tick ceil(dur).
                double jitterMult = 0.65 + 0.70 * SleekConfig.get().aimJitter;
                double tremorEnv = (plannedDistDeg > 1.5f)
                        ? (0.11 + 0.56 * Math.sin(avgTau * Math.PI))
                        : (0.07 * Math.sin(avgTau * Math.PI));
                double velNoiseBoost = HumanRhythmEngine.softBound(0.45 + velMag * 0.055, 0.45, 1.45);
                double sweepTiltRad = Math.atan(HumanRhythmEngine.getWristBowRatio() * 2.2);
                LookTrajectoryMath.CorrelatedDriftStep ouDrive = LookTrajectoryMath.stepWristEllipseDrift(
                        0.0, 0.0, 0.0, sweepTiltRad,
                        0.15 * velNoiseBoost * jitterMult,
                        0.09 * velNoiseBoost * jitterMult,
                        0.55, RNG.nextGaussian(), RNG.nextGaussian());
                ouYawVel = ouYawVel * ouDecay + (float) ouDrive.x() - ouYaw * ouRestore;
                ouPitchVel = ouPitchVel * ouDecay + (float) ouDrive.y() - ouPitch * ouRestore;
                ouYaw = HumanRhythmEngine.softBoundFloat(ouYaw + ouYawVel, -0.68f, 0.68f);
                ouPitch = HumanRhythmEngine.softBoundFloat(ouPitch + ouPitchVel, -0.52f, 0.52f);

                float postural = HumanRhythmEngine.nextPosturalWave(0.20f) * 0.14f * (float) tremorEnv;
                float nextYaw = (float) (startYaw + springOffsetYaw + bowX + (ouYaw + postural) * tremorEnv);
                float nextPitch = Mth.clamp((float) (startPitch + springOffsetPitch + bowY + (ouPitch + postural * 0.7f) * tremorEnv),
                        -90.0f, 90.0f);

                applyQuantizedRotation(player, nextYaw, nextPitch);

                boolean bothComplete = LookTrajectoryMath.isObliqueSweepComplete(effElapsed, dur, desync);
                if (bothComplete || elapsedTicks >= maxSpringTicks) {
                    springSettled = true;
                    springVelYaw *= 0.20;
                    springVelPitch *= 0.20;
                }
            } else {
                if (springCorrectDwellTicks > 0) {
                    // Brief visual-feedback dwell at peak 1-2 deg overshoot before corrective pullback
                    springCorrectDwellTicks--;
                    springVelYaw *= 0.35;
                    springVelPitch *= 0.35;
                } else {
                    double activeZeta = springCorrectivePhase ? springCorrectZeta : springZeta;
                    double activeOmega = springCorrectivePhase ? springCorrectOmega : springOmega;
                    stepUnderdampedSpring(goalRelYaw, goalRelPitch, activeZeta, activeOmega);

                    // Detect crossing target along primary saccade axis -> transition at peak overshoot to corrective phase
                    if (!springCorrectivePhase && plannedDistDeg >= 6.0f) {
                        double ux = plannedDeltaYaw / Math.max(1.0e-4, plannedDistDeg);
                        double uz = plannedDeltaPitch / Math.max(1.0e-4, plannedDistDeg);
                        double alongErr = (springOffsetYaw - goalRelYaw) * ux + (springOffsetPitch - goalRelPitch) * uz;
                        double alongVel = springVelYaw * ux + springVelPitch * uz;
                        if (alongErr > 0.25) {
                            springPassedTarget = true;
                        }
                        if (springPassedTarget && alongVel <= 0.0) {
                            springCorrectivePhase = true;
                            bowEnvAtCorrectiveStart = lastPrimaryBowEnv;
                            errMagAtCorrectiveStart = Math.max(0.5, Math.hypot(goalRelYaw - springOffsetYaw, goalRelPitch - springOffsetPitch));
                            springCorrectDwellTicks = (plannedDistDeg >= 16.0f && RNG.nextFloat() < 0.55f)
                                    ? HumanRhythmEngine.pinkLogNormalTicks(0.75, 0.45, 0, 2)
                                    : 0;
                        }
                    }
                }

                double errYaw = goalRelYaw - springOffsetYaw;
                double errPitch = goalRelPitch - springOffsetPitch;
                double errMag = Math.hypot(errYaw, errPitch);
                double velMag = Math.hypot(springVelYaw, springVelPitch);

                // C0-continuous bell-shaped wrist bow that starts at zero and transitions smoothly across peak overshoot
                double progress = LookTrajectoryMath.computeBowProgress(errMag, plannedDistDeg);
                double bowEnv = LookTrajectoryMath.computeBowEnvelope(
                        springCorrectivePhase, progress, errMag, bowEnvAtCorrectiveStart, errMagAtCorrectiveStart);
                if (!springCorrectivePhase) {
                    lastPrimaryBowEnv = bowEnv;
                }
                double bowX = arcYawBow * bowEnv;
                double bowY = arcPitchBow * bowEnv;

                // Signal-dependent motor noise (Harris & Wolpert) + non-absorbing soft-bounded OU tremor
                double velNoiseBoost = HumanRhythmEngine.softBound(0.55 + velMag * 0.065, 0.52, 1.72);
                double tremorScale = (plannedDistDeg > 4.5f)
                        ? Math.min(1.0, (errMag + velMag * 0.35) / Math.max(2.5, plannedDistDeg * 0.40))
                        : 0.0;
                double sweepTiltRad = Math.atan(HumanRhythmEngine.getWristBowRatio() * 2.2);
                LookTrajectoryMath.CorrelatedDriftStep springDrive = LookTrajectoryMath.stepWristEllipseDrift(
                        0.0, 0.0, 0.0, sweepTiltRad,
                        0.17 * velNoiseBoost,
                        0.10 * velNoiseBoost,
                        0.62, RNG.nextGaussian(), RNG.nextGaussian());
                ouYawVel = ouYawVel * ouDecay + (float) springDrive.x() - ouYaw * ouRestore;
                ouPitchVel = ouPitchVel * ouDecay + (float) springDrive.y() - ouPitch * ouRestore;
                ouYaw = HumanRhythmEngine.softBoundFloat(ouYaw + ouYawVel, -0.78f, 0.78f);
                ouPitch = HumanRhythmEngine.softBoundFloat(ouPitch + ouPitchVel, -0.58f, 0.58f);

                float postural = HumanRhythmEngine.nextPosturalWave(0.24f) * 0.14f * (float) tremorScale;
                float nextYaw = (float) (startYaw + springOffsetYaw + bowX + (ouYaw + postural) * tremorScale);
                float nextPitch = Mth.clamp((float) (startPitch + springOffsetPitch + bowY + (ouPitch + postural * 0.7f) * tremorScale),
                        -90.0f, 90.0f);

                applyQuantizedRotation(player, nextYaw, nextPitch);

                double gcd = getMouseGcd();
                double settleTol = Math.max(0.32, gcd * 1.45);
                boolean reachedGoal = errMag < settleTol && velMag < 0.38
                        && (springCorrectivePhase || plannedDistDeg < 10.0f || elapsedTicks >= totalTicks);
                if ((elapsedTicks >= minSpringTicks && reachedGoal) || elapsedTicks >= maxSpringTicks) {
                    springSettled = true;
                }
            }
        } else {
            // Soft S-curve micro-tracking + session-biased physiological hold drift
            float dy = Mth.wrapDegrees(targetYaw - player.getYRot());
            float dp = targetPitch - player.getXRot();
            float gcd = getMouseGcd();
            boolean movingHoriz = Math.hypot(player.getDeltaMovement().x, player.getDeltaMovement().z) > 0.065;
            if (digPursuitMode) {
                // During active mining hold, NEVER pixel-lock a moving 3D point every tick while stepping:
                // scale face-width re-center threshold to projected angular block width so far/thin faces stay
                // locked on-block while close faces allow natural VPT steadiness & anticipatory lead.
                double errMag = Math.hypot(dy, dp);
                double eyeDist = Math.max(0.75, effectiveAimEye(player).distanceTo(targetPoint));
                double faceSpanDeg = DigPlannerMath.computeMaxFaceLeadDeg(eyeDist, digPursuitTargetRadius);
                double trackThresh = (!player.onGround() || player.isInWater())
                        ? Math.min(2.4, faceSpanDeg * 0.78)
                        : (movingHoriz ? Math.max(3.0, Math.min(5.8, faceSpanDeg * 1.42))
                                : Math.max(2.2, Math.min(4.4, faceSpanDeg * 1.08)));
                if (miningLeadActiveCapDeg > 0.0) {
                    trackThresh = Math.max(trackThresh, miningLeadActiveCapDeg + Math.max(0.45, gcd * 2.0));
                }
                if (errMag >= trackThresh) {
                    float baseMaxStep = (!player.onGround() || player.isInWater()) ? 7.5f : (movingHoriz ? 4.4f : 2.8f);
                    float maxStep = baseMaxStep * (float) Math.exp(RNG.nextGaussian() * 0.12);
                    steerSmoothInternal(player, targetYaw, targetPitch, maxStep, maxStep * 0.85f);
                } else if (movingHoriz && player.onGround() && !player.isInWater() && miningLeadActiveCapDeg <= 0.0) {
                    // Continuous smooth vestibulo-ocular parallax counter-tracking while walking/strafing
                    // mid-break, eliminating sawtooth drift-to-deadband-then-snap velocity spikes.
                    double fatigue = HumanRhythmEngine.getFatigueLevel();
                    double parallaxGain = HumanRhythmEngine.softBound(
                            (0.32 - fatigue * 0.07) * Math.exp(RNG.nextGaussian() * 0.12), 0.16, 0.44);
                    double innerDeadzone = Math.max(gcd * 2.5, Math.min(1.15, faceSpanDeg * 0.28));
                    double parallaxMaxStep = 2.8 * Math.exp(RNG.nextGaussian() * 0.14);
                    LookTrajectoryMath.ParallaxStep pStep = LookTrajectoryMath.computeParallaxTrackingStep(
                            dy, dp, innerDeadzone, faceSpanDeg, parallaxGain, parallaxMaxStep);
                    if (Math.abs(pStep.stepYawDeg()) >= gcd * 0.55 || Math.abs(pStep.stepPitchDeg()) >= gcd * 0.55) {
                        LookTrajectoryMath.CorrelatedDriftStep parallaxDrift = stepDegreeWristDrift(0.055, 0.032);
                        applyQuantizedRotation(player,
                                (float) (player.getYRot() + pStep.stepYawDeg() + parallaxDrift.x()),
                                Mth.clamp((float) (player.getXRot() + pStep.stepPitchDeg() + parallaxDrift.y()), -90.0f, 90.0f));
                    }
                }
            } else if (Math.abs(dy) >= gcd * 0.65f || Math.abs(dp) >= gcd * 0.65f) {
                float baseMaxStep = (!player.onGround() || player.isInWater()) ? 9.5f : (movingHoriz ? 7.8f : 4.2f);
                float maxStep = baseMaxStep * (float) Math.exp(RNG.nextGaussian() * 0.12);
                steerSmoothInternal(player, targetYaw, targetPitch, maxStep, maxStep * 0.85f);
            } else if (!player.isUsingItem() && Math.hypot(dy, dp) < gcd * 0.90f) {
                if (holdTwitchCooldown > 0) {
                    holdTwitchCooldown--;
                } else {
                    holdTwitchCooldown = exponentialTicks(11.0, 4, 28);
                    long jx = HumanRhythmEngine.sampleTruncatedGaussianLong(HumanRhythmEngine.getRecoilBiasCountsX() * 0.30, 0.80, -2L, 2L);
                    long jy = HumanRhythmEngine.sampleTruncatedGaussianLong(HumanRhythmEngine.getRecoilBiasCountsY() * 0.25, 0.70, -2L, 2L);
                    if (jx != 0L || jy != 0L) {
                        double candYaw = (double) player.getYRot() + jx * (double) gcd;
                        double candPitch = Math.clamp((double) player.getXRot() + jy * (double) gcd, -90.0, 90.0);
                        double maxHoldDrift = Math.max(gcd * 1.45, 0.60);
                        if (Math.abs(wrapDegreesDouble(targetYaw - candYaw)) <= maxHoldDrift
                                && Math.abs(targetPitch - candPitch) <= maxHoldDrift) {
                            queueExactMouseCounts(player, jx, jy);
                        }
                    }
                }
            }
        }
    }

    /**
     * Computes vanilla Minecraft's exact mouse-sensitivity GCD step (degrees per raw hardware mouse count).
     */
    public static float getMouseGcd() {
        Minecraft mc = Minecraft.getInstance();
        double sens = (mc != null && mc.options != null) ? mc.options.sensitivity().get() : 0.5;
        return LookTrajectoryMath.mouseGcd(sens);
    }

    private static double getVanillaSensitivityFactor() {
        Minecraft mc = Minecraft.getInstance();
        double sens = (mc != null && mc.options != null) ? mc.options.sensitivity().get() : 0.5;
        return LookTrajectoryMath.vanillaSensitivityFactor(sens);
    }

    /**
     * Queues exact integer hardware mouse counts to glide smoothly across every render frame during
     * this 50ms tick via Minecraft's native Entity.turn(), accumulating cleanly if called more than once.
     */
    public static void applyQuantizedRotation(LocalPlayer player, float desiredYaw, float desiredPitch) {
        applyQuantizedRotation(player, desiredYaw, desiredPitch, false);
    }

    public static void applyQuantizedRotation(LocalPlayer player, float desiredYaw, float desiredPitch, boolean urgent) {
        if (player == null || RotationFreeze.isPinned()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui.screen() != null) return;
        double sensCube8 = getVanillaSensitivityFactor();
        double degPerCount = sensCube8 * 0.15;
        if (degPerCount <= 1.0e-7) return;

        // Compute wrapped deltas in double precision so unbounded session |yRot| never introduces float32 GCD drift
        double effYaw = (double) player.getYRot() + pendingCountsX * degPerCount;
        double effPitch = Math.clamp((double) player.getXRot() + pendingCountsY * degPerCount, -90.0, 90.0);

        double dYaw = wrapDegreesDouble((double) desiredYaw - effYaw);
        double clampedTargetPitch = Math.clamp((double) desiredPitch, -90.0, 90.0);
        double dPitch = clampedTargetPitch - effPitch;

        // Global per-tick biomechanical speed ceiling with C1 tanh soft-knee (never flat-top clips)
        // using cumulative traveled magnitude (never cancels on sign flips).
        double hardMaxTickStep = (urgent
                ? Mth.lerp(SleekConfig.get().aimSmoothness, 28.0f, 22.0f)
                : Mth.lerp(SleekConfig.get().aimSmoothness, 26.0f, 15.5f)) * tickSpeedCapMult;
        double alreadyTraveledDeg = tickTraveledCountsMag * degPerCount;
        double desiredTotalDeg = alreadyTraveledDeg + Math.hypot(dYaw, dPitch);
        double maxTickStep = LookTrajectoryMath.softCapSpeed(
                desiredTotalDeg, hardMaxTickStep * 0.72, hardMaxTickStep);
        // Disable synthetic i.i.d. ±1 cross-axis orthoNudge in live packets; natural cross-axis
        // curvature now comes strictly from the temporally correlated 2D wrist-ellipse OU drift.
        LookTrajectoryMath.QuantizedStep step = LookTrajectoryMath.quantizeDeltaCounts(
                dYaw, dPitch, degPerCount, maxTickStep, alreadyTraveledDeg,
                effPitch, 0.0, 0.0, RNG);
        long countsX = step.countsX();
        long countsY = step.countsY();
        if (countsX == 0L && countsY == 0L) return;

        long now = System.nanoTime();
        if (pendingCountsX == 0L && pendingCountsY == 0L) {
            tickStartNanos = now;
            singleCountReleasePhase = LookTrajectoryMath.sampleSingleCountReleasePhase(HumanRhythmEngine.nextBeta(2.2, 2.2));
        }
        pendingCountsX += countsX;
        pendingCountsY += countsY;
        tickTotalCountsX += countsX;
        tickTotalCountsY += countsY;
        tickTraveledCountsMag = LookTrajectoryMath.accumulateTickCountsMag(tickTraveledCountsMag, countsX, countsY);
        double queuedSpeedDeg = tickTraveledCountsMag * degPerCount;
        tickAccelSlopeNorm = Math.max(-1.0, Math.min(1.0, (queuedSpeedDeg - prevTickSpeedDeg) / Math.max(2.5, Math.max(queuedSpeedDeg, prevTickSpeedDeg))));
        lastFrameNanos = now;
    }

    private static float[] computeAngles(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
        return new float[]{yaw, Mth.clamp(pitch, -90.0f, 90.0f)};
    }
}