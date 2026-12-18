package com.sleek.human;

import com.sleek.config.SleekConfig;
import com.sleek.conformance.RotationFreeze;
import com.sleek.mixin.LocalPlayerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.Random;

public final class HumanLookController {
    private static final Random RNG = new Random();

    private static Vec3 targetPoint = null;
    private static float startYaw, startPitch;
    private static float targetYaw, targetPitch;
    private static float plannedDeltaYaw = 0f;
    private static float arcYawBow = 0f;
    private static float arcPitchBow = 0f;
    private static float overshootYaw = 0f;
    private static float overshootPitch = 0f;
    private static float endBiasYaw = 0f;
    private static float endBiasPitch = 0f;
    private static int submoveDwellTicks = 0;
    private static boolean submoveActive = false;
    private static int submoveElapsed = 0;
    private static int submoveTotal = 0;
    private static float submoveStartYaw = 0f;
    private static float submoveStartPitch = 0f;
    private static float submoveBowYaw = 0f;
    private static float submoveBowPitch = 0f;
    private static float[] posCurve = new float[41];
    private static float[] lateralWave = new float[41];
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
    private static float blendCarryYaw = 0f;
    private static float blendCarryPitch = 0f;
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
    private static long tickTotalCountsX = 0L;
    private static long tickTotalCountsY = 0L;
    private static double carryX = 0.0;
    private static double carryY = 0.0;
    private static long lastFrameNanos = 0L;
    private static long tickStartNanos = 0L;
    private static int idleGazeCooldown = 12;
    private static float idleYawTarget = 0f;
    private static float idlePitchTarget = 0f;
    private static boolean idleLookActive = false;
    private static int idleLookTicks = 0;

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

    private static void aimAtWithPreJumpOffset(Vec3 worldPoint, double eyeBoostY, double targetRadiusBlocks) {
        if (RotationFreeze.isPinned() || worldPoint == null) return;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) return;

        preAimEyeOffsetY = eyeBoostY;
        Vec3 eye = effectiveAimEye(player);
        float[] angles = computeAngles(eye, worldPoint);

        startYaw = player.getYRot();
        startPitch = player.getXRot();
        targetPoint = worldPoint;
        targetYaw = angles[0];
        targetPitch = angles[1];

        float yawDiff = Mth.wrapDegrees(targetYaw - startYaw);
        plannedDeltaYaw = yawDiff;
        float pitchDiff = targetPitch - startPitch;
        float angularDist = (float) Math.hypot(yawDiff, pitchDiff);

        // True Fitts' Law projected angular width W = 2*atan(r / d) in degrees
        double linearDist = Math.max(0.65, eye.distanceTo(worldPoint));
        double clampedRadius = Math.clamp(targetRadiusBlocks, 0.08, 0.55);
        double angularWidthDeg = Math.clamp(2.0 * Math.toDegrees(Math.atan(clampedRadius / linearDist)), 2.2, 26.0);
        double indexOfDifficulty = Math.log1p(angularDist / angularWidthDeg) / Math.log(2.0);

        // Nonlinear Fitts + linear duration model with per-session handedness asymmetry & 1/f flow pace
        float smoothness = SleekConfig.get().aimSmoothness;
        float paceMult = HumanRhythmEngine.getPaceMultiplier();
        float handedMult = (Math.signum(yawDiff) == HumanRhythmEngine.getDominantDir()) ? 1.07f : 0.93f;
        float baseDegPerTick = Mth.lerp(smoothness, 24.0f, 8.5f) * handedMult / paceMult;
        float speedVariance = 0.66f + RNG.nextFloat() * 0.66f;
        double fittsTicks = (1.85 + 2.65 * indexOfDifficulty) * Math.sqrt(paceMult);
        double linTicks = angularDist / Math.max(2.0f, baseDegPerTick * speedVariance);
        float blend = 0.34f + RNG.nextFloat() * 0.36f;
        int duration = Math.max(4, Math.min(34, (int) Math.round(Mth.lerp(blend, linTicks, fittsTicks)) + 1 + RNG.nextInt(4)));

        // Organic curved mouse arc projected across a handedness-biased wrist-plane angle
        float bowBias = HumanRhythmEngine.getWristBowBias();
        if (angularDist > 10f) {
            float bowMag = ((RNG.nextFloat() * 2f - 1f) + bowBias) * Math.min(5.2f, angularDist * 0.085f);
            float perpYaw = -pitchDiff / Math.max(1f, angularDist);
            float perpPitch = yawDiff / Math.max(1f, angularDist);
            float planeMix = 0.35f + RNG.nextFloat() * 0.65f;
            arcPitchBow = bowMag * (planeMix * 0.85f + (1f - planeMix) * perpPitch);
            arcYawBow = bowMag * (1f - planeMix) * perpYaw * 0.75f;
        } else if (Math.abs(yawDiff) > 2.5f && Math.abs(pitchDiff) < 0.4f) {
            arcPitchBow = ((RNG.nextFloat() * 2f - 1f) + bowBias * 0.5f) * 0.72f;
            arcYawBow = 0f;
        } else {
            arcPitchBow = 0f;
            arcYawBow = 0f;
        }

        // Mix single flick, Meyer overlapping undershoot (mode 1), discrete dwell + 2nd corrective submovement
        // (undershoot or overshoot), and 2-stroke mousepad lift (mode 3)
        int swingMode = 0;
        int profileMode = 0;
        submoveDwellTicks = 0;
        submoveActive = false;
        submoveElapsed = 0;
        submoveTotal = 0;
        submoveBowYaw = 0f;
        submoveBowPitch = 0f;
        boolean tightTarget = angularWidthDeg < 7.5;
        if (angularDist > 78f && duration >= 10 && RNG.nextFloat() < 0.46f) {
            swingMode = 3; // 2-stroke mousepad lift + second swipe
            profileMode = 3;
            duration = Math.min(38, duration + 2 + RNG.nextInt(4));
        } else if (angularDist > 15f && duration >= 6) {
            float roll = RNG.nextFloat();
            float underProb = tightTarget ? 0.42f : 0.32f;
            float overProb = tightTarget ? 0.68f : 0.62f;
            if (roll < underProb) {
                swingMode = 1; // undershoot (overlapping OR discrete dwell + corrective flick)
            } else if (roll < overProb) {
                swingMode = 2; // off-axis overshoot -> brief dwell -> corrective pullback
            }
        }

        if (swingMode == 2) {
            float overshootScale = (tightTarget ? 0.026f : 0.032f) + RNG.nextFloat() * 0.052f;
            float orthoNoise = (RNG.nextFloat() * 2f - 1f) * (tightTarget ? 0.85f : 1.15f);
            float maxOvYaw = Math.abs(yawDiff) > 165f ? 2.0f : 4.4f;
            overshootYaw = Mth.clamp(yawDiff * overshootScale + orthoNoise * 0.6f, -maxOvYaw, maxOvYaw);
            overshootPitch = Mth.clamp(pitchDiff * overshootScale + orthoNoise, -2.8f, 2.8f);
            submoveDwellTicks = HumanRhythmEngine.exGaussianTicks(1.5, 0.5, 0.8, 1, 4);
            submoveTotal = 3 + RNG.nextInt(4);
            submoveBowYaw = (RNG.nextFloat() * 2f - 1f) * 0.38f;
            submoveBowPitch = ((RNG.nextFloat() * 2f - 1f) + bowBias * 0.4f) * 0.42f;
        } else if (swingMode == 1) {
            if (duration >= 7 && RNG.nextFloat() < 0.45f) {
                // Smooth Meyer overlapping submovement baked right into the velocity profile (zero pause)
                profileMode = 1;
                overshootYaw = 0f;
                overshootPitch = 0f;
            } else {
                float underScale = -(0.045f + RNG.nextFloat() * 0.055f);
                float orthoNoise = (RNG.nextFloat() * 2f - 1f) * 0.90f;
                overshootYaw = Mth.clamp(yawDiff * underScale + orthoNoise * 0.5f, -4.2f, 4.2f);
                overshootPitch = Mth.clamp(pitchDiff * underScale + orthoNoise, -2.4f, 2.4f);
                submoveDwellTicks = HumanRhythmEngine.exGaussianTicks(1.5, 0.5, 0.8, 1, 4);
                submoveTotal = 3 + RNG.nextInt(4);
                submoveBowYaw = (RNG.nextFloat() * 2f - 1f) * 0.34f;
                submoveBowPitch = ((RNG.nextFloat() * 2f - 1f) + bowBias * 0.4f) * 0.38f;
            }
        } else {
            overshootYaw = 0f;
            overshootPitch = 0f;
        }

        buildOrganicProfile(duration, profileMode);
        // Bake realistic ballistic endpoint scatter scaled by angular target width (tighter on small blocks)
        float scatterCap = (float) Math.clamp(angularWidthDeg * 0.048, 0.14, 0.44);
        if (angularDist > 8f) {
            endBiasYaw = (RNG.nextFloat() * 2f - 1f) * scatterCap;
            endBiasPitch = (RNG.nextFloat() * 2f - 1f) * (scatterCap * 0.85f);
        } else {
            endBiasYaw = 0f;
            endBiasPitch = 0f;
        }
        // Preserve smooth angular-velocity continuity when transitioning from walking steer into block aim
        if (SleekConfig.get().vanillaParity.unwrapYawTurns && Math.hypot(lastTickDeltaYaw, lastTickDeltaPitch) > 0.6f) {
            blendCarryYaw = Mth.clamp(lastTickDeltaYaw * 0.42f, -3.5f, 3.5f);
            blendCarryPitch = Mth.clamp(lastTickDeltaPitch * 0.38f, -2.2f, 2.2f);
        } else {
            blendCarryYaw = 0f;
            blendCarryPitch = 0f;
        }
        ouYaw *= 0.35f;
        ouPitch *= 0.35f;
        ouYawVel *= 0.25f;
        ouPitchVel *= 0.25f;
        ouDecay = 0.40f + RNG.nextFloat() * 0.26f;
        ouRestore = 0.20f + RNG.nextFloat() * 0.24f;
        holdTwitchCooldown = HumanRhythmEngine.exGaussianTicks(7.0, 2.5, 3.0, 4, 18);

        totalTicks = duration;
        elapsedTicks = 0;
        active = true;
    }

    public static void clear() {
        active = false;
        targetPoint = null;
        preAimEyeOffsetY = 0.0;
        idleLookActive = false;
        idleLookTicks = 0;
        submoveActive = false;
        submoveDwellTicks = 0;
        submoveTotal = 0;
        submoveElapsed = 0;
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
        }
        pendingCountsX += countsX;
        pendingCountsY += countsY;
        tickTotalCountsX += countsX;
        tickTotalCountsY += countsY;
        lastFrameNanos = now;
    }

    private static double wrapDegreesDouble(double deg) {
        double d = deg % 360.0;
        if (d >= 180.0) d -= 360.0;
        if (d < -180.0) d += 360.0;
        return d;
    }

    public static void applyClickMicroRecoil(LocalPlayer player) {
        if (player == null || active || RotationFreeze.isPinned() || RNG.nextFloat() >= 0.40f) return;
        long dx = Math.clamp(Math.round(RNG.nextGaussian() * 0.92 + HumanRhythmEngine.getRecoilBiasX()), -2L, 2L);
        long dy = Math.clamp(Math.round(RNG.nextGaussian() * 0.82 + 0.28), -2L, 2L);
        if (dx == 0L && dy == 0L) return;
        queueExactMouseCounts(player, dx, dy);
    }

    /**
     * Gentle physiological 1-2 mouse-count hand drift while continuously holding left-click on a block,
     * softly pulled back toward {@code anchorPoint} so the crosshair never freezes at 0.000° for 10+ ticks
     * and never wanders off the block face.
     */
    public static void applyMiningMicroDrift(LocalPlayer player, Vec3 anchorPoint) {
        if (player == null || anchorPoint == null || active || RotationFreeze.isPinned()) return;
        if (RNG.nextFloat() > 0.30f * HumanRhythmEngine.getJitterScale()) return;
        float[] ideal = computeAngles(player.getEyePosition(), anchorPoint);
        float errYaw = Mth.wrapDegrees(ideal[0] - player.getYRot());
        float errPitch = ideal[1] - player.getXRot();
        float gcd = getMouseGcd();
        float wave = HumanRhythmEngine.nextPosturalWave(0.18f);
        double wantX = (errYaw * 0.18 + (RNG.nextGaussian() * 0.65 + wave * 0.35) * gcd) / Math.max(1.0e-4f, gcd);
        double wantY = (errPitch * 0.18 + (RNG.nextGaussian() * 0.58 + wave * 0.28) * gcd) / Math.max(1.0e-4f, gcd);
        long dx = Math.clamp(Math.round(wantX), -2L, 2L);
        long dy = Math.clamp(Math.round(wantY), -2L, 2L);
        if (dx == 0L && dy == 0L) return;
        queueExactMouseCounts(player, dx, dy);
    }

    public static void resetAll() {
        clear();
        pendingCountsX = 0L;
        pendingCountsY = 0L;
        tickTotalCountsX = 0L;
        tickTotalCountsY = 0L;
        carryX = 0.0;
        carryY = 0.0;
        lastFlushedCountsMag = 0L;
        lastTickDeltaYaw = 0f;
        lastTickDeltaPitch = 0f;
        blendCarryYaw = 0f;
        blendCarryPitch = 0f;
        subTickRateNoise = 0f;
        lastFrameNanos = 0L;
        tickStartNanos = 0L;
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
        steerSmoothInternal(player, ideal[0], ideal[1], maxYawStep, maxPitchStep);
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
        float norm = Mth.clamp(dist / Math.max(8.0f, maxYawStep * 2.4f), 0.12f, 1.0f);
        float frac = (0.18f + 0.34f * (float) Math.sin(norm * Math.PI * 0.5)) * (0.82f + RNG.nextFloat() * 0.36f);
        float stepY = Mth.clamp(dy * frac, -maxYawStep, maxYawStep);
        float stepP = Mth.clamp(dp * frac, -maxPitchStep, maxPitchStep);

        // Coupled orthogonal wrist jitter prevents pure 0-delta pitch or 0-delta yaw lines
        if (Math.abs(stepY) > 0.7f && Math.abs(stepP) < 0.15f) {
            stepP += (float) (RNG.nextGaussian() * 0.22 + HumanRhythmEngine.getWristBowBias() * 0.14f);
        } else if (Math.abs(stepP) > 0.7f && Math.abs(stepY) < 0.15f) {
            stepY += (float) (RNG.nextGaussian() * 0.24);
        }
        applyQuantizedRotation(player, player.getYRot() + stepY, Mth.clamp(player.getXRot() + stepP, -90.0f, 90.0f));
    }

    public static int logNormalTicks(double median, double sigma, int min, int max) {
        double sample = median * Math.exp(RNG.nextGaussian() * sigma);
        return Math.clamp((int) Math.round(sample), min, max);
    }

    public static int exponentialTicks(double mean, int min, int max) {
        double u = Math.max(1.0e-6, 1.0 - RNG.nextDouble());
        return Math.clamp((int) Math.round(-mean * Math.log(u)), min, max);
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
            steerSmoothInternal(player, idleYawTarget, Mth.clamp(idlePitchTarget, -75.0f, 75.0f), 4.8f, 3.4f);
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
                holdTwitchCooldown = 7 + RNG.nextInt(16);
                long jx = Math.clamp(Math.round(RNG.nextGaussian() * 0.85), -2L, 2L);
                long jy = Math.clamp(Math.round(RNG.nextGaussian() * 0.70), -2L, 2L);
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
            idleYawTarget = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 34.0f;
            idlePitchTarget = Mth.clamp(-4.0f + RNG.nextFloat() * 16.0f, -65.0f, 65.0f);
            idleLookTicks = HumanRhythmEngine.exGaussianTicks(13.0, 3.0, 4.0, 9, 26);
        } else if (gazeRoll < 0.42f && !player.isUsingItem()) {
            // Subtle brief downward glance (checking footing / build base)
            idleYawTarget = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 14.0f;
            idlePitchTarget = Mth.clamp(22.0f + RNG.nextFloat() * 18.0f, -65.0f, 65.0f);
            idleLookTicks = HumanRhythmEngine.exGaussianTicks(10.0, 2.5, 3.0, 7, 20);
        } else {
            boolean wideFidget = RNG.nextFloat() < 0.28f;
            float yawSpan = wideFidget ? 38.0f : 18.0f;
            float pitchSpan = wideFidget ? 16.5f : 8.5f;
            idleYawTarget = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * yawSpan;
            idlePitchTarget = Mth.clamp(player.getXRot() + (RNG.nextFloat() * 2f - 1f) * pitchSpan, -65.0f, 65.0f);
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
        if (elapsedTicks < totalTicks || submoveDwellTicks > 0 || (submoveActive && submoveElapsed < submoveTotal)) return false;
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
        float dy = Math.abs(Mth.wrapDegrees(ideal[0] + endBiasYaw - mc.player.getYRot()));
        float dp = Math.abs(Mth.clamp(ideal[1] + endBiasPitch, -90.0f, 90.0f) - mc.player.getXRot());
        float tol = Math.max(baseToleranceDeg, getMouseGcd() * 1.15f + 0.2f);
        return dy < tol && dp < tol;
    }

    /**
     * Allows true mid-deceleration clicks on the penultimate swing tick when live rotation
     * (already flushed at START_CLIENT_TICK before handleKeybinds) is squarely on target,
     * while tick totalTicks carries genuine follow-through counts into the next tick.
     */
    public static boolean isClickWindowReady(float maxTolDeg) {
        if (SleekConfig.get().vanillaParity.freezeRotationOnClick) {
            return isFrozenSettled(maxTolDeg);
        }
        Minecraft mc = Minecraft.getInstance();
        if (!active || targetPoint == null || mc.player == null) return false;
        if (submoveDwellTicks > 0 || (submoveActive && submoveElapsed < Math.max(1, submoveTotal - 1))) return false;
        if (!submoveActive && elapsedTicks < Math.max(1, totalTicks - 1)) return false;
        if (lastFlushedCountsMag > 10L) return false;

        float[] ideal = computeAngles(effectiveAimEye(mc.player), targetPoint);
        float dy = Math.abs(Mth.wrapDegrees(ideal[0] + endBiasYaw - mc.player.getYRot()));
        float dp = Math.abs(Mth.clamp(ideal[1] + endBiasPitch, -90.0f, 90.0f) - mc.player.getXRot());
        return dy < maxTolDeg && dp < maxTolDeg;
    }

    /**
     * Smoothly tracks target point across 3–7 organic ticks when the player's eye shifts
     * (e.g. pressing Shift to sneak on scaffolding right before clicking).
     */
    public static void fastPitchTrack(Vec3 target) {
        if (RotationFreeze.isPinned()) return;
        Minecraft mc = Minecraft.getInstance();
        if (!active || mc.player == null || target == null) {
            aimAt(target);
            return;
        }
        targetPoint = target;
        startYaw = mc.player.getYRot();
        startPitch = mc.player.getXRot();
        float[] ideal = computeAngles(effectiveAimEye(mc.player), target);
        targetYaw = ideal[0];
        targetPitch = ideal[1];
        float yawDiff = Mth.wrapDegrees(targetYaw - startYaw);
        plannedDeltaYaw = yawDiff;
        float pitchDiff = targetPitch - startPitch;
        float angularDist = (float) Math.hypot(yawDiff, pitchDiff);
        int duration = Math.max(3, Math.min(7,
                Math.round(angularDist / (5.2f + RNG.nextFloat() * 3.8f)) + 1 + RNG.nextInt(3)));
        totalTicks = duration;
        elapsedTicks = 0;
        submoveActive = false;
        submoveDwellTicks = 0;
        submoveTotal = 0;
        submoveElapsed = 0;
        overshootYaw = 0f;
        overshootPitch = 0f;
        endBiasYaw = 0f;
        endBiasPitch = 0f;
        arcYawBow = 0f;
        arcPitchBow = (angularDist > 2.0f) ? (RNG.nextFloat() * 2f - 1f) * Math.min(1.6f, angularDist * 0.08f) : 0f;
        buildOrganicProfile(duration, 0);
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
        if (elapsedTicks < totalTicks) return false;

        float[] ideal = computeAngles(effectiveAimEye(mc.player), targetPoint);
        float dy = Math.abs(Mth.wrapDegrees(ideal[0] - mc.player.getYRot()));
        float dp = Math.abs(ideal[1] - mc.player.getXRot());
        return dy < 5.0f && dp < 7.5f;
    }

    /**
     * Called once at the very start of START_CLIENT_TICK (before HumanPlacer runs) so any final 0..2
     * leftover mouse counts from the previous 50ms frame-glide settle cleanly before raycasts & clicks.
     */
    public static boolean flushPendingFrameStep(LocalPlayer player) {
        Minecraft mc = Minecraft.getInstance();
        if (RotationFreeze.isPinned()) {
            clearPendingCounts();
            lastFrameNanos = System.nanoTime();
            return false;
        }
        boolean turned = false;
        lastFlushedCountsMag = Math.abs(pendingCountsX) + Math.abs(pendingCountsY);
        double sensCube8 = getVanillaSensitivityFactor();
        double degPerCount = sensCube8 * 0.15;
        lastTickDeltaYaw = (float) (tickTotalCountsX * degPerCount);
        lastTickDeltaPitch = (float) (tickTotalCountsY * degPerCount);
        if (player != null && (mc == null || mc.gui.screen() == null)
                && (pendingCountsX != 0L || pendingCountsY != 0L)) {
            player.turn(pendingCountsX * sensCube8, pendingCountsY * sensCube8);
            turned = true;
        }
        pendingCountsX = 0L;
        pendingCountsY = 0L;
        tickTotalCountsX = 0L;
        tickTotalCountsY = 0L;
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

        // Remaining-tick proportional glide eliminates both mid-tick flat stalls (finishing early)
        // and tick-boundary flush bursts while preserving subtle AR(1) USB polling variance.
        double remainingNanos = Math.max(2_000_000.0, (tickStartNanos + TICK_NANOS) - now);
        subTickRateNoise = Mth.clamp(subTickRateNoise * 0.72f + (float) (RNG.nextGaussian() * 0.055), -0.14f, 0.14f);
        double rateMod = (Math.abs(pendingCountsX) + Math.abs(pendingCountsY) >= 4)
                ? (1.0 + subTickRateNoise)
                : 1.0;
        double stepFrac = Math.clamp((dtNanos / remainingNanos) * rateMod, 0.0, 1.0);
        carryX += pendingCountsX * stepFrac;
        carryY += pendingCountsY * stepFrac;

        long stepX = clampTowardPending((long) carryX, pendingCountsX);
        long stepY = clampTowardPending((long) carryY, pendingCountsY);

        if (stepX != 0L || stepY != 0L) {
            carryX -= stepX;
            carryY -= stepY;
            pendingCountsX -= stepX;
            pendingCountsY -= stepY;
            double sensCube8 = getVanillaSensitivityFactor();
            mc.player.turn(stepX * sensCube8, stepY * sensCube8);
        }
    }

    private static long clampTowardPending(long step, long pending) {
        if (pending == 0L || step == 0L) return 0L;
        if (pending > 0L) return Math.min(Math.max(0L, step), pending);
        return Math.max(Math.min(0L, step), pending);
    }

    public static void tick(LocalPlayer player) {
        if (!active || targetPoint == null || RotationFreeze.isPinned()) return;

        float[] live = computeAngles(effectiveAimEye(player), targetPoint);
        targetYaw = live[0] + endBiasYaw;
        targetPitch = Mth.clamp(live[1] + endBiasPitch, -90.0f, 90.0f);

        if (elapsedTicks < totalTicks) {
            elapsedTicks++;
            int idx = Math.min(elapsedTicks, posCurve.length - 1);
            float t = Math.clamp((float) elapsedTicks / totalTicks, 0f, 1f);
            float eased = posCurve[idx];
            float bowY = lateralWave[idx] * arcPitchBow;
            float bowX = lateralWave[idx] * arcYawBow;

            // Primary ballistic saccade lands at (target + overshoot/undershoot offset) when 2-submovement is active
            // Unwrap continuously around plannedDeltaYaw so turns near ±180° NEVER flip sign mid-swing!
            float primaryYaw = targetYaw + overshootYaw;
            float primaryPitch = Mth.clamp(targetPitch + overshootPitch, -90.0f, 90.0f);
            float liveDrift = Mth.wrapDegrees(primaryYaw - (startYaw + plannedDeltaYaw));
            float deltaYaw = plannedDeltaYaw + Mth.clamp(liveDrift, -35.0f, 35.0f);
            float deltaPitch = primaryPitch - startPitch;
            float prevEased = posCurve[Math.max(0, idx - 1)];
            float instAngVel = (float) Math.hypot(deltaYaw, deltaPitch) * Math.max(0f, eased - prevEased);
            // Signal-dependent motor noise (Harris & Wolpert): faster flick velocity produces slightly wider tremor
            float velNoiseBoost = Mth.clamp(0.55f + instAngVel * 0.065f, 0.55f, 1.65f);
            float tremorScale = (Math.hypot(deltaYaw, deltaPitch) > 4.5f) ? Math.max(0f, 1f - t * 1.12f) : 0f;

            ouYawVel = ouYawVel * ouDecay + (float) (RNG.nextGaussian() * 0.19 * velNoiseBoost) - ouYaw * ouRestore;
            ouPitchVel = ouPitchVel * ouDecay + (float) (RNG.nextGaussian() * 0.15 * velNoiseBoost) - ouPitch * ouRestore;
            ouYaw = Mth.clamp(ouYaw + ouYawVel, -0.78f, 0.78f);
            ouPitch = Mth.clamp(ouPitch + ouPitchVel, -0.58f, 0.58f);

            // Continuous low-frequency postural sway + decaying walk-blend velocity carry on ticks 1..2
            float postural = HumanRhythmEngine.nextPosturalWave(0.24f) * 0.16f * tremorScale;
            float carryFade = elapsedTicks <= 2 ? (1f - (elapsedTicks - 1) * 0.55f) * (1f - t) : 0f;
            float nextYaw = startYaw + deltaYaw * eased + bowX + (ouYaw + postural) * tremorScale + blendCarryYaw * carryFade;
            float nextPitch = Mth.clamp(startPitch + deltaPitch * eased + bowY + (ouPitch + postural * 0.7f) * tremorScale + blendCarryPitch * carryFade,
                    -90.0f, 90.0f);

            applyQuantizedRotation(player, nextYaw, nextPitch);
            if (elapsedTicks >= totalTicks && submoveTotal > 0) {
                submoveActive = true;
                submoveElapsed = 0;
                double degPerCount = getVanillaSensitivityFactor() * 0.15;
                submoveStartYaw = (float) (player.getYRot() + pendingCountsX * degPerCount);
                submoveStartPitch = (float) Math.clamp(player.getXRot() + pendingCountsY * degPerCount, -90.0, 90.0);
            }
        } else if (submoveDwellTicks > 0) {
            // Brief visual-feedback dwell between primary saccade and corrective submovement
            submoveDwellTicks--;
            if (submoveDwellTicks == 0) {
                double degPerCount = getVanillaSensitivityFactor() * 0.15;
                submoveStartYaw = (float) (player.getYRot() + pendingCountsX * degPerCount);
                submoveStartPitch = (float) Math.clamp(player.getXRot() + pendingCountsY * degPerCount, -90.0, 90.0);
            }
        } else if (submoveActive && submoveElapsed < submoveTotal) {
            // Distinct 2nd minimum-jerk corrective submovement with gentle lateral wrist bow & signal-dependent tremor
            submoveElapsed++;
            float s = Math.clamp((float) submoveElapsed / Math.max(1, submoveTotal), 0f, 1f);
            float minJerk = s * s * s * (10f + s * (-15f + 6f * s));
            float bowEnv = 4.0f * s * (1.0f - s);
            float dy = Mth.wrapDegrees(targetYaw - submoveStartYaw);
            float dp = targetPitch - submoveStartPitch;
            float subDist = (float) Math.hypot(dy, dp);
            float sdn = subDist > 0.6f ? (0.045f * subDist * bowEnv * HumanRhythmEngine.getJitterScale()) : 0f;
            float jitterYaw = sdn > 0f ? (float) (RNG.nextGaussian() * sdn) : 0f;
            float jitterPitch = sdn > 0f ? (float) (RNG.nextGaussian() * sdn * 0.85f) : 0f;
            float nextYaw = submoveStartYaw + dy * minJerk + submoveBowYaw * bowEnv + jitterYaw;
            float nextPitch = Mth.clamp(submoveStartPitch + dp * minJerk + submoveBowPitch * bowEnv + jitterPitch, -90.0f, 90.0f);
            applyQuantizedRotation(player, nextYaw, nextPitch);
            if (submoveElapsed >= submoveTotal) {
                submoveActive = false;
                overshootYaw = 0f;
                overshootPitch = 0f;
                submoveBowYaw = 0f;
                submoveBowPitch = 0f;
            }
        } else {
            // Soft S-curve micro-tracking + irregular physiological drift around baked face offset
            float dy = Mth.wrapDegrees(targetYaw - player.getYRot());
            float dp = targetPitch - player.getXRot();
            float gcd = getMouseGcd();
            if (Math.abs(dy) >= gcd * 0.65f || Math.abs(dp) >= gcd * 0.65f) {
                float maxStep = (!player.onGround() || player.isInWater()) ? 9.5f : 3.8f;
                steerSmoothInternal(player, targetYaw, targetPitch, maxStep, maxStep * 0.85f);
            } else if (!player.isUsingItem() && Math.hypot(dy, dp) < gcd * 0.90f) {
                if (holdTwitchCooldown > 0) {
                    holdTwitchCooldown--;
                } else {
                    holdTwitchCooldown = exponentialTicks(11.0, 4, 28);
                    long jx = Math.clamp(Math.round(RNG.nextGaussian() * 0.80), -2L, 2L);
                    long jy = Math.clamp(Math.round(RNG.nextGaussian() * 0.70), -2L, 2L);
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
        double sensCube8 = getVanillaSensitivityFactor();
        return (float) (sensCube8 * 0.15);
    }

    private static double getVanillaSensitivityFactor() {
        Minecraft mc = Minecraft.getInstance();
        double sens = (mc != null && mc.options != null) ? mc.options.sensitivity().get() : 0.5;
        double f = sens * 0.6 + 0.2;
        return f * f * f * 8.0;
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

        // Global per-tick biomechanical speed ceiling (makes single-tick camera snaps mathematically impossible!)
        double maxTickStep = urgent
                ? Mth.lerp(SleekConfig.get().aimSmoothness, 28.0f, 22.0f)
                : Mth.lerp(SleekConfig.get().aimSmoothness, 26.0f, 15.5f);
        double alreadyQueuedDeg = Math.hypot(tickTotalCountsX, tickTotalCountsY) * degPerCount;
        double remainingCap = Math.max(0.0, maxTickStep - alreadyQueuedDeg);
        if (remainingCap <= degPerCount * 0.5) return;
        double mag = Math.hypot(dYaw, dPitch);
        if (mag > remainingCap) {
            double scale = remainingCap / mag;
            dYaw *= scale;
            dPitch *= scale;
        }

        long countsX = Math.round(dYaw / degPerCount);
        long countsY = Math.round(dPitch / degPerCount);
        // Occasional ±1 orthogonal count on horizontal swipes eliminates 0-delta pitch ruler artifacts
        if (Math.abs(countsX) >= 3L && countsY == 0L && RNG.nextFloat() < 0.32f) {
            long nudge = RNG.nextBoolean() ? 1L : -1L;
            double testP = effPitch + nudge * degPerCount;
            if (testP > -89.5 && testP < 89.5) countsY = nudge;
        }
        if (countsX == 0L && countsY == 0L) return;

        long now = System.nanoTime();
        if (pendingCountsX == 0L && pendingCountsY == 0L) {
            tickStartNanos = now;
        }
        pendingCountsX += countsX;
        pendingCountsY += countsY;
        tickTotalCountsX += countsX;
        tickTotalCountsY += countsY;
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

    private static void buildOrganicProfile(int duration, int swingMode) {
        int n = Math.min(duration, posCurve.length - 1);
        posCurve[0] = 0f;
        lateralWave[0] = 0f;
        if (n <= 0) return;

        // Randomly select among 3 distinct biomechanical velocity families (Sigma-Lognormal, Minimum-Jerk, Beta-Bell)
        int curveFamily = RNG.nextInt(3);
        float peakT = 0.24f + RNG.nextFloat() * 0.24f;
        float riseExp = 0.68f + RNG.nextFloat() * 0.55f;
        float fallExp = 1.35f + RNG.nextFloat() * 0.95f;
        double logMu = -0.85 + RNG.nextDouble() * 0.50;
        double logSigma = 0.48 + RNG.nextDouble() * 0.28;

        float[] rawVel = new float[n + 1];
        float sum = 0f;
        int pauseIdx = (n >= 7 && RNG.nextFloat() < 0.22f) ? (2 + RNG.nextInt(Math.max(1, n - 4))) : -1;
        float arNoise = 0f;

        for (int i = 1; i <= n; i++) {
            float s = (i - 0.5f) / n;
            float env;
            if (curveFamily == 0) {
                // Plamondon Sigma-Lognormal velocity impulse (fast launch, skewed long settle)
                double st = Math.max(0.03, s);
                double z = (Math.log(st) - logMu) / logSigma;
                env = (float) (Math.exp(-0.5 * z * z) / st);
            } else if (curveFamily == 1) {
                // 5th-order Minimum-Jerk derivative 30*s^2*(1-s)^2
                float rem = 1f - s;
                env = 30f * s * s * rem * rem;
            } else {
                // Asymmetric variable-skew beta bell
                env = (s < peakT)
                        ? (float) Math.pow(Math.max(0.02f, s / peakT), riseExp)
                        : (float) Math.pow(Math.max(0.02f, (1f - s) / Math.max(0.06f, 1f - peakT)), fallExp);
            }
            // Colored AR(1) multiplicative motor noise (less white-noise signature than i.i.d. uniform)
            arNoise = arNoise * 0.45f + (float) (RNG.nextGaussian() * 0.18);
            float v = Math.max(0.03f, env * Mth.clamp(1.0f + arNoise, 0.52f, 1.55f));
            if (i == pauseIdx) {
                v *= 0.22f + RNG.nextFloat() * 0.30f; // subtle mid-drag hesitation
            }
            rawVel[i] = v;
            sum += v;
        }
        // Cap single-tick velocity spikes so narrow curves stay silky smooth
        float velCap = (sum / Math.max(1, n)) * 2.4f;
        sum = 0f;
        for (int i = 1; i <= n; i++) {
            if (rawVel[i] > velCap) rawVel[i] = velCap;
            sum += rawVel[i];
        }

        if (swingMode == 3 && n >= 10) {
            // Two-stroke mousepad lift: stroke 1 (52-72%), 2-4 tick lift plateau, stroke 2 finishes cleanly
            int liftLen = 2 + RNG.nextInt(3);
            int stroke1End = Math.max(4, Math.min(n - liftLen - 3, Math.round(n * (0.42f + RNG.nextFloat() * 0.16f))));
            int liftEnd = stroke1End + liftLen;
            float stroke1Frac = 0.52f + RNG.nextFloat() * 0.20f;
            float s1Sum = 0f;
            for (int i = 1; i <= stroke1End; i++) {
                float u = (i - 0.5f) / stroke1End;
                rawVel[i] = Math.max(0.04f, (float) (Math.pow(u, 0.75) * Math.pow(1f - u, 1.35)) * (0.75f + RNG.nextFloat() * 0.50f));
                s1Sum += rawVel[i];
            }
            float s2Sum = 0f;
            int stroke2Len = n - liftEnd;
            for (int i = liftEnd + 1; i <= n; i++) {
                float u = (i - liftEnd - 0.5f) / Math.max(1, stroke2Len);
                rawVel[i] = Math.max(0.04f, (float) (Math.pow(u, 0.80) * Math.pow(1f - u, 1.45)) * (0.75f + RNG.nextFloat() * 0.50f));
                s2Sum += rawVel[i];
            }
            float acc = 0f;
            for (int i = 1; i <= n; i++) {
                if (i <= stroke1End) {
                    acc += (rawVel[i] / Math.max(1e-4f, s1Sum)) * stroke1Frac;
                } else if (i > liftEnd) {
                    acc += (rawVel[i] / Math.max(1e-4f, s2Sum)) * (1f - stroke1Frac);
                }
                posCurve[i] = Math.min(1f, acc);
            }
        } else if (swingMode == 1 && n >= 6) {
            // Undershoot + mini wrist-correction: primary swing stops at 0.89..0.95 around split, then finishes
            int split = Math.max(3, Math.min(n - 2, Math.round(n * (0.64f + RNG.nextFloat() * 0.14f))));
            float primaryTarget = 0.89f + RNG.nextFloat() * 0.06f;
            float primarySum = 0f;
            for (int i = 1; i <= split; i++) primarySum += rawVel[i];
            float tailSum = 0f;
            for (int i = split + 1; i <= n; i++) tailSum += rawVel[i];
            float acc = 0f;
            for (int i = 1; i <= n; i++) {
                if (i <= split) {
                    acc += (rawVel[i] / Math.max(1e-4f, primarySum)) * primaryTarget;
                } else {
                    acc += (rawVel[i] / Math.max(1e-4f, tailSum)) * (1f - primaryTarget);
                }
                posCurve[i] = Math.min(1f, acc);
            }
        } else {
            float acc = 0f;
            for (int i = 1; i <= n; i++) {
                acc += rawVel[i] / Math.max(1e-4f, sum);
                posCurve[i] = Math.min(1f, acc);
            }
        }
        posCurve[n] = 1f;

        // Asymmetric lateral wrist bow with subtle jitter (vanishes cleanly at endpoints)
        float bowA = 0.75f + RNG.nextFloat() * 0.75f;
        float bowB = 1.05f + RNG.nextFloat() * 1.15f;
        float bowPeak = 0f;
        float[] tmpBow = new float[n + 1];
        float jitterWalk = 0f;
        for (int i = 1; i < n; i++) {
            float s = (float) i / n;
            jitterWalk = jitterWalk * 0.55f + (RNG.nextFloat() * 2f - 1f) * 0.22f;
            float base = (float) (Math.pow(s, bowA) * Math.pow(1f - s, bowB));
            float val = Math.max(0f, base * (1f + jitterWalk));
            tmpBow[i] = val;
            if (val > bowPeak) bowPeak = val;
        }
        for (int i = 1; i < n; i++) {
            lateralWave[i] = bowPeak > 1e-4f ? (tmpBow[i] / bowPeak) : 0f;
        }
        lateralWave[n] = 0f;
    }
}