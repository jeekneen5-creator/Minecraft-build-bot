package com.sleek.human.core;

import java.util.Random;

/**
 * Pure, Minecraft-independent camera spring dynamics and quantization shared directly by
 * {@code HumanLookController}: power-law peak overshoot scaling with smooth natural ceiling
 * to damping ratio zeta, 4-substep RK4 2nd-order underdamped head spring, double-precision
 * ±180° yaw unwrapping, vanilla sensitivity GCD, cumulative tick travel tracking, and
 * quantized mouse-count clamping.
 */
public final class LookTrajectoryMath {
    public static final double DEFAULT_ORTHO_NUDGE_PROB = 0.32;
    public static final double MAX_NATURAL_OVERSHOOT_DEG = 18.0;

    public record QuantizedStep(long countsX, long countsY) {}

    public static final class SpringState2D {
        public double y;
        public double vy;
        public double p;
        public double vp;

        public SpringState2D(double y, double vy, double p, double vp) {
            this.y = y;
            this.vy = vy;
            this.p = p;
            this.vp = vp;
        }
    }

    private LookTrajectoryMath() {}

    public static double wrapDegreesDouble(double deg) {
        double d = deg % 360.0;
        if (d >= 180.0) d -= 360.0;
        if (d < -180.0) d += 360.0;
        return d;
    }

    public static double vanillaSensitivityFactor(double sensitivity) {
        double f = sensitivity * 0.6 + 0.2;
        return f * f * f * 8.0;
    }

    public static float mouseGcd(double sensitivity) {
        return (float) (vanillaSensitivityFactor(sensitivity) * 0.15);
    }

    /**
     * Converts power-law peak overshoot scaling to 2nd-order underdamped spring damping ratio zeta.
     * Smoothly caps peak overshoot via tanh toward {@link #MAX_NATURAL_OVERSHOOT_DEG} so extreme
     * 150°–180° flicks during high arousal / low steadiness stay biomechanically realistic (~8–17°
     * instead of 27°–81°).
     */
    public static double overshootToDampingRatio(double angularDist, double overshootBase,
                                                 double overshootGrowth, double sessionZeta) {
        if (angularDist < 10.0) return sessionZeta;
        double rawPeakDeg = angularDist * overshootBase * Math.pow(angularDist / 15.0, overshootGrowth - 1.0);
        double maxNaturalPeakDeg = Math.min(MAX_NATURAL_OVERSHOOT_DEG, angularDist * 0.45);
        double peakDeg = maxNaturalPeakDeg > 1.0e-6
                ? maxNaturalPeakDeg * Math.tanh(rawPeakDeg / maxNaturalPeakDeg)
                : 0.0;
        double mp = Math.min(0.45, Math.max(0.005, peakDeg / angularDist));
        double lnMp = Math.log(mp);
        return Math.abs(lnMp) / Math.sqrt(Math.PI * Math.PI + lnMp * lnMp);
    }

    /**
     * Advances a 2D underdamped spring by one tick using 4-substep RK4 integration.
     */
    public static void stepSpring2D(SpringState2D state, double goalY, double goalP, double zeta, double omega) {
        final int substeps = 4;
        final double h = 1.0 / substeps;
        final double k = omega * omega;
        final double c = 2.0 * zeta * omega;
        for (int s = 0; s < substeps; s++) {
            double y0 = state.y, vy0 = state.vy;
            double p0 = state.p, vp0 = state.vp;

            double ay1 = k * (goalY - y0) - c * vy0;
            double ap1 = k * (goalP - p0) - c * vp0;

            double y1 = y0 + 0.5 * h * vy0, vy1 = vy0 + 0.5 * h * ay1;
            double p1 = p0 + 0.5 * h * vp0, vp1 = vp0 + 0.5 * h * ap1;
            double ay2 = k * (goalY - y1) - c * vy1;
            double ap2 = k * (goalP - p1) - c * vp1;

            double y2 = y0 + 0.5 * h * vy1, vy2 = vy0 + 0.5 * h * ay2;
            double p2 = p0 + 0.5 * h * vp1, vp2 = vp0 + 0.5 * h * ap2;
            double ay3 = k * (goalY - y2) - c * vy2;
            double ap3 = k * (goalP - p2) - c * vp2;

            double y3 = y0 + h * vy2, vy3 = vy0 + h * ay3;
            double p3 = p0 + h * vp2, vp3 = vp0 + h * ap3;
            double ay4 = k * (goalY - y3) - c * vy3;
            double ap4 = k * (goalP - p3) - c * vp3;

            state.y = y0 + (h / 6.0) * (vy0 + 2.0 * vy1 + 2.0 * vy2 + vy3);
            state.vy = vy0 + (h / 6.0) * (ay1 + 2.0 * ay2 + 2.0 * ay3 + ay4);
            state.p = p0 + (h / 6.0) * (vp0 + 2.0 * vp1 + 2.0 * vp2 + vp3);
            state.vp = vp0 + (h / 6.0) * (ap1 + 2.0 * ap2 + 2.0 * ap3 + ap4);
        }
    }

    /**
     * Evaluates a skewed Flash &amp; Hogan minimum-jerk S-curve position in [0, 1] for normalized
     * progress {@code tau} in [0, 1]. Unlike a critically-damped 2nd-order spring, minimum-jerk
     * starts at zero acceleration/velocity, peaks smoothly in mid-arc (shifted by {@code skew}),
     * and reaches exact 1.0 with zero velocity in finite time — eliminating aimbot-like
     * exponential decay tails.
     *
     * @param tau  normalized time in [0, 1]
     * @param skew time-warp exponent in [0.72, 1.28] (&lt; 1 peaks slightly earlier ~38–44%, &gt; 1 later)
     */
    public static double minJerkPosition(double tau, double skew) {
        if (tau <= 0.0) return 0.0;
        if (tau >= 1.0) return 1.0;
        double gamma = Math.max(0.72, Math.min(1.28, skew));
        double u = Math.pow(tau, gamma);
        double u2 = u * u;
        double u3 = u2 * u;
        return u3 * (10.0 + u * (-15.0 + 6.0 * u));
    }

    /**
     * Evaluates a 1D quintic Hermite minimum-jerk curve with live initial velocity carry
     * ({@code startPos -> endPos} over {@code durationTicks}, starting with {@code startVel}
     * deg/tick and ending smoothly at zero velocity and zero acceleration at {@code tau = 1}).
     * Produces C2-continuous bell-shaped human sweeps with zero Tick-1 acceleration cliff and
     * zero asymptotic exponential tail.
     */
    public static double hermiteQuinticPosition(double tau, double skew,
                                                double startPos, double endPos,
                                                double startVelPerTick, double durationTicks) {
        if (tau <= 0.0) return startPos;
        if (tau >= 1.0) return endPos;
        double gamma = Math.max(0.72, Math.min(1.28, skew));
        double u = Math.pow(tau, gamma);
        double d = endPos - startPos;
        double dur = Math.max(1.0, durationTicks);
        // Scale carried velocity safely so extreme opposing/aligned carry never whips past the arc
        double rawV0 = startVelPerTick * dur / gamma;
        double maxCarry = Math.max(1.5, Math.abs(d) * 1.45);
        double v0 = Math.max(-maxCarry, Math.min(maxCarry, rawV0));

        // Quintic polynomial p(u) satisfying p(0)=0, p'(0)=v0, p''(0)=0, p(1)=d, p'(1)=0, p''(1)=0
        double c1 = v0;
        double c3 = 10.0 * d - 6.0 * v0;
        double c4 = -15.0 * d + 8.0 * v0;
        double c5 = 6.0 * d - 3.0 * v0;
        double u2 = u * u;
        double u3 = u2 * u;
        return startPos + c1 * u + c3 * u3 + c4 * u3 * u + c5 * u3 * u2;
    }

    /**
     * Evaluates the instantaneous velocity (deg/tick) of {@link #hermiteQuinticPosition} at
     * normalized time {@code tau} in [0, 1].
     */
    public static double hermiteQuinticVelocity(double tau, double skew,
                                                double startPos, double endPos,
                                                double startVelPerTick, double durationTicks) {
        if (tau <= 0.0) return startVelPerTick;
        if (tau >= 1.0) return 0.0;
        double gamma = Math.max(0.72, Math.min(1.28, skew));
        double u = Math.pow(tau, gamma);
        double d = endPos - startPos;
        double dur = Math.max(1.0, durationTicks);
        double rawV0 = startVelPerTick * dur / gamma;
        double maxCarry = Math.max(1.5, Math.abs(d) * 1.45);
        double v0 = Math.max(-maxCarry, Math.min(maxCarry, rawV0));

        double c1 = v0;
        double c3 = 10.0 * d - 6.0 * v0;
        double c4 = -15.0 * d + 8.0 * v0;
        double c5 = 6.0 * d - 3.0 * v0;
        double u2 = u * u;
        double dpDu = c1 + 3.0 * c3 * u2 + 4.0 * c4 * u2 * u + 5.0 * c5 * u2 * u2;
        double duDt = (gamma * Math.pow(Math.max(1.0e-4, tau), gamma - 1.0)) / dur;
        return dpDu * duDt;
    }

    /**
     * Accumulates total traveled mouse-count magnitude within a tick so opposing sign flips
     * inside the same tick never cancel out and bypass per-tick biomechanical speed ceilings.
     */
    public static double accumulateTickCountsMag(double prevTraveledMag, long countsX, long countsY) {
        return prevTraveledMag + Math.hypot(countsX, countsY);
    }

    public static long clampTowardPending(long step, long pending) {
        if (pending == 0L || step == 0L) return 0L;
        if (pending > 0L) return Math.min(Math.max(0L, step), pending);
        return Math.max(Math.min(0L, step), pending);
    }

    /**
     * Returns true once normalized elapsed tick progress {@code [0, 1]} reaches {@code releasePhase}
     * so single-count micro-adjustments emit smoothly inside the 50ms frame window at high refresh
     * rates instead of clustering at {@code START_CLIENT_TICK}.
     */
    public static boolean isSingleCountReleaseReady(double tickProgress, double releasePhase) {
        double clampedPhase = Math.max(0.05, Math.min(0.95, releasePhase));
        return tickProgress >= clampedPhase;
    }

    /**
     * Computes clamped saccade progress in [0, 1] without tanh compression so the half-sine
     * wrist-bow envelope starts cleanly at 0.0 on tick 1 and reaches 0.0 at target arrival.
     */
    public static double computeBowProgress(double errMag, double plannedDistDeg) {
        double raw = 1.0 - (errMag / Math.max(1.0, plannedDistDeg));
        return Math.max(0.0, Math.min(1.0, raw));
    }

    /**
     * Computes a C0-continuous wrist-bow envelope across the primary -> corrective transition.
     * In the primary phase it follows a smooth half-sine bell; in the corrective phase it decays
     * monotonically from {@code bowEnvAtCorrectiveStart} to zero as remaining error shrinks.
     */
    public static double computeBowEnvelope(boolean correctivePhase, double progress, double errMag,
                                            double bowEnvAtCorrectiveStart, double errMagAtCorrectiveStart) {
        if (!correctivePhase) {
            double p = Math.max(0.0, Math.min(1.0, progress));
            return Math.sin(p * Math.PI);
        }
        double denom = Math.max(0.5, errMagAtCorrectiveStart);
        double frac = Math.max(0.0, Math.min(1.0, errMag / denom));
        return bowEnvAtCorrectiveStart * Math.sin(frac * Math.PI * 0.5);
    }

    /**
     * Quantizes a desired (dYaw, dPitch) rotation into exact integer hardware mouse counts,
     * respecting per-tick biomechanical speed ceilings and clamping final pitch to [-90, 90].
     */
    public static QuantizedStep quantizeDeltaCounts(double dYaw, double dPitch, double degPerCount,
                                                    double maxTickStep, double alreadyQueuedDeg,
                                                    double effPitch, Random rng) {
        return quantizeDeltaCounts(dYaw, dPitch, degPerCount, maxTickStep, alreadyQueuedDeg,
                effPitch, DEFAULT_ORTHO_NUDGE_PROB, rng);
    }

    public static QuantizedStep quantizeDeltaCounts(double dYaw, double dPitch, double degPerCount,
                                                    double maxTickStep, double alreadyQueuedDeg,
                                                    double effPitch, double orthoNudgeProb, Random rng) {
        return quantizeDeltaCounts(dYaw, dPitch, degPerCount, maxTickStep, alreadyQueuedDeg,
                effPitch, orthoNudgeProb, 0.0, rng);
    }

    /**
     * Quantizes a desired (dYaw, dPitch) rotation into exact integer hardware mouse counts.
     * {@code orthoNudgeBias} in [-1, 1] couples the ±1 cross-axis nudge sign to the session's
     * wrist-bow direction instead of a pure coin flip (0.0 = symmetric 50/50).
     */
    public static QuantizedStep quantizeDeltaCounts(double dYaw, double dPitch, double degPerCount,
                                                    double maxTickStep, double alreadyQueuedDeg,
                                                    double effPitch, double orthoNudgeProb,
                                                    double orthoNudgeBias, Random rng) {
        if (degPerCount <= 1.0e-7) return new QuantizedStep(0L, 0L);
        double remainingCap = Math.max(0.0, maxTickStep - alreadyQueuedDeg);
        if (remainingCap <= degPerCount * 0.5) return new QuantizedStep(0L, 0L);

        double mag = Math.hypot(dYaw, dPitch);
        if (mag > remainingCap) {
            double scale = remainingCap / mag;
            dYaw *= scale;
            dPitch *= scale;
        }

        double posProb = 0.5 + 0.35 * Math.max(-1.0, Math.min(1.0, orthoNudgeBias));
        long countsX = Math.round(dYaw / degPerCount);
        long countsY = Math.round(dPitch / degPerCount);
        if (Math.abs(countsX) >= 3L && countsY == 0L && rng.nextDouble() < orthoNudgeProb) {
            long nudge = rng.nextDouble() < posProb ? 1L : -1L;
            double testP = effPitch + nudge * degPerCount;
            if (testP > -89.5 && testP < 89.5) countsY = nudge;
        } else if (Math.abs(countsY) >= 3L && countsX == 0L && rng.nextDouble() < orthoNudgeProb) {
            countsX = rng.nextDouble() < posProb ? 1L : -1L;
        }
        double nextPitch = effPitch + countsY * degPerCount;
        if (nextPitch > 90.0) {
            countsY = (long) Math.floor((90.0 - effPitch) / degPerCount);
        } else if (nextPitch < -90.0) {
            countsY = (long) Math.ceil((-90.0 - effPitch) / degPerCount);
        }
        return new QuantizedStep(countsX, countsY);
    }

    /**
     * Computes the true 3D great-circle angle (in degrees, [0, 180]) between two (yaw, pitch)
     * Minecraft look orientations so steep vertical aiming (±65°..90° pitch) never suffers from
     * Euler yaw instability near the poles.
     */
    public static float angularErrorDegrees(float yawA, float pitchA, float yawB, float pitchB) {
        double radYA = Math.toRadians(yawA), radPA = Math.toRadians(pitchA);
        double radYB = Math.toRadians(yawB), radPB = Math.toRadians(pitchB);
        double cosPA = Math.cos(radPA), cosPB = Math.cos(radPB);
        double ax = -Math.sin(radYA) * cosPA, ay = -Math.sin(radPA), az = Math.cos(radYA) * cosPA;
        double bx = -Math.sin(radYB) * cosPB, by = -Math.sin(radPB), bz = Math.cos(radYB) * cosPB;
        double dot = Math.max(-1.0, Math.min(1.0, ax * bx + ay * by + az * bz));
        return (float) Math.toDegrees(Math.acos(dot));
    }

    /**
     * Checks whether a look orientation is within aim tolerance of the desired (yaw, pitch),
     * automatically switching to 3D great-circle angular error near steep pitches (|pitch| >= 65°).
     */
    public static boolean isWithinAimTolerance(float curYaw, float curPitch,
                                               float targetYaw, float targetPitch,
                                               float yawTolDeg, float pitchTolDeg) {
        float dp = Math.abs(targetPitch - curPitch);
        if (dp >= pitchTolDeg) return false;
        if (Math.abs(targetPitch) >= 65.0f) {
            return angularErrorDegrees(curYaw, curPitch, targetYaw, targetPitch) < Math.max(yawTolDeg, pitchTolDeg * 0.9f);
        }
        double dy = Math.abs(wrapDegreesDouble(targetYaw - curYaw));
        return dy < yawTolDeg;
    }

    /**
     * Anisotropic inter-axis timing parameters for oblique human mouse sweeps.
     * Real human wrist/forearm (yaw) and finger-flexion (pitch) musculature exhibit small
     * onset-phase lags (~6-25ms) and independent duration/skew profiles during diagonal flicks,
     * producing naturally curved trajectories whose yaw/pitch ratio evolves across the sweep.
     */
    public record ObliqueAxisDesync(double yawLagTicks, double pitchLagTicks,
                                    double yawDurScale, double pitchDurScale,
                                    double pitchSkewOffset) {
        public static final ObliqueAxisDesync NONE = new ObliqueAxisDesync(0.0, 0.0, 1.0, 1.0, 0.0);
    }

    /**
     * Computes bounded inter-axis desynchronization scaled smoothly to how oblique a sweep is.
     * Purely horizontal or purely vertical sweeps return {@link ObliqueAxisDesync#NONE}.
     *
     * @param absYawDeg         absolute yaw delta in degrees
     * @param absPitchDeg       absolute pitch delta in degrees
     * @param lagUnitSigned     sampled value in [-1, 1] (sign chooses which axis starts slightly later)
     * @param durSkewUnitSigned sampled value in [-1, 1] (asymmetric duration ratio between yaw and pitch)
     * @param skewUnitSigned    sampled value in [-1, 1] (independent pitch velocity skew offset)
     */
    public static ObliqueAxisDesync computeObliqueAxisDesync(double absYawDeg, double absPitchDeg,
                                                             double lagUnitSigned, double durSkewUnitSigned,
                                                             double skewUnitSigned) {
        double ay = Math.max(0.0, Double.isFinite(absYawDeg) ? absYawDeg : 0.0);
        double ap = Math.max(0.0, Double.isFinite(absPitchDeg) ? absPitchDeg : 0.0);
        double minor = Math.min(ay, ap);
        double major = Math.max(ay, ap);
        if (minor < 1.25 || major < 3.0) {
            return ObliqueAxisDesync.NONE;
        }
        double ratio = minor / major; // (0, 1]
        // Smoothstep ramp so near-cardinal sweeps have minimal desync while diagonal sweeps show natural curvature
        double t = Math.max(0.0, Math.min(1.0, (ratio - 0.12) / 0.55));
        double obliqueWeight = t * t * (3.0 - 2.0 * t);
        if (obliqueWeight <= 1.0e-4) {
            return ObliqueAxisDesync.NONE;
        }

        double lagU = Math.max(-1.0, Math.min(1.0, Double.isFinite(lagUnitSigned) ? lagUnitSigned : 0.0));
        double durU = Math.max(-1.0, Math.min(1.0, Double.isFinite(durSkewUnitSigned) ? durSkewUnitSigned : 0.0));
        double skewU = Math.max(-1.0, Math.min(1.0, Double.isFinite(skewUnitSigned) ? skewUnitSigned : 0.0));

        double maxLag = 0.44 * obliqueWeight;
        double yawLag = lagU > 0.0 ? lagU * maxLag : 0.0;
        double pitchLag = lagU < 0.0 ? (-lagU) * maxLag : 0.0;

        double durDelta = 0.11 * obliqueWeight * durU;
        double yawDurScale = Math.max(0.86, Math.min(1.14, 1.0 + durDelta));
        double pitchDurScale = Math.max(0.86, Math.min(1.14, 1.0 - durDelta));
        double pitchSkewOffset = 0.075 * obliqueWeight * skewU;
        return new ObliqueAxisDesync(yawLag, pitchLag, yawDurScale, pitchDurScale, pitchSkewOffset);
    }

    /**
     * Evaluates normalized progress {@code tau in [0, 1]} for one axis given its onset lag and duration scale.
     */
    public static double computeAxisProgress(double elapsedTicks, double totalDurationTicks,
                                             double lagTicks, double durScale) {
        double dur = Math.max(1.0, totalDurationTicks * Math.max(0.75, Math.min(1.25, durScale)));
        double raw = (elapsedTicks - Math.max(0.0, lagTicks)) / dur;
        return Math.max(0.0, Math.min(1.0, raw));
    }

    /**
     * Returns true once both yaw and pitch have completed their respective desynchronized durations.
     */
    public static boolean isObliqueSweepComplete(double elapsedTicks, double totalDurationTicks,
                                                 ObliqueAxisDesync desync) {
        ObliqueAxisDesync d = desync != null ? desync : ObliqueAxisDesync.NONE;
        double yawTau = computeAxisProgress(elapsedTicks, totalDurationTicks, d.yawLagTicks(), d.yawDurScale());
        double pitchTau = computeAxisProgress(elapsedTicks, totalDurationTicks, d.pitchLagTicks(), d.pitchDurScale());
        return yawTau >= 1.0 && pitchTau >= 1.0;
    }

    /**
     * Maps a Beta-distributed sample in {@code [0, 1]} to a natural single-count frame release phase
     * inside {@code [0.12, 0.86]}, avoiding flat uniform release timing across the 50ms tick window.
     */
    public static double sampleSingleCountReleasePhase(double betaUnit) {
        double u = Double.isFinite(betaUnit) ? Math.max(0.0, Math.min(1.0, betaUnit)) : 0.5;
        return 0.12 + u * 0.74;
    }

    /**
     * Computes a bounded intra-tick velocity slant weight in {@code [0.76, 1.28]} for sub-tick
     * render-frame mouse gliding: on accelerating ticks ({@code accelSlopeNorm > 0}) counts cluster
     * slightly denser toward the second half of the 50ms tick, while on decelerating ticks
     * ({@code accelSlopeNorm < 0}) counts taper gently toward the end of the tick, producing
     * C1-smooth high-refresh-rate cursor velocity across tick boundaries.
     *
     * @param tickProgress   normalized elapsed fraction within the current 50ms tick in {@code [0, 1]}
     * @param accelSlopeNorm normalized tick-to-tick speed trend in {@code [-1, +1]}
     */
    public static double computeSubTickCurvatureWeight(double tickProgress, double accelSlopeNorm) {
        double p = Double.isFinite(tickProgress) ? Math.max(0.0, Math.min(1.0, tickProgress)) : 0.5;
        double slope = Double.isFinite(accelSlopeNorm) ? Math.max(-1.0, Math.min(1.0, accelSlopeNorm)) : 0.0;
        // Centered linear ramp: integral over p in [0, 1] equals 1.0, preserving average rate cleanly
        double centered = (p - 0.5) * 2.0; // [-1, +1]
        double raw = 1.0 + slope * 0.24 * centered;
        return Math.max(0.76, Math.min(1.28, raw));
    }

    /**
     * Result of one smooth vestibulo-ocular / hand-eye parallax counter-tracking step (degrees).
     */
    public record ParallaxStep(double stepYawDeg, double stepPitchDeg) {
        public static final ParallaxStep ZERO = new ParallaxStep(0.0, 0.0);
    }

    /**
     * Computes a continuous, softly lagged human hand-eye parallax counter-tracking step while
     * walking or strafing during an active mining hold. Replaces deadband-then-snap sawtooth
     * corrections with a gentle deadzone + progressive proportional-softstep response that stays
     * smooth across ticks and never pixel-locks the moving 3D point.
     *
     * @param errYawDeg       wrapped yaw error (target - current) in degrees
     * @param errPitchDeg     pitch error (target - current) in degrees
     * @param deadzoneDeg     inner angular deadzone where hand stays relaxed (~0.6-1.2 deg)
     * @param faceSpanDeg     projected angular half-width of the mined block face
     * @param trackingGain    base tracking responsiveness in [0.15, 0.55] (lower when fatigued)
     * @param maxStepDeg      per-tick ceiling in degrees
     */
    public static ParallaxStep computeParallaxTrackingStep(double errYawDeg, double errPitchDeg,
                                                           double deadzoneDeg, double faceSpanDeg,
                                                           double trackingGain, double maxStepDeg) {
        double dy = Double.isFinite(errYawDeg) ? errYawDeg : 0.0;
        double dp = Double.isFinite(errPitchDeg) ? errPitchDeg : 0.0;
        double errMag = Math.hypot(dy, dp);
        double dz = Math.max(0.35, Double.isFinite(deadzoneDeg) ? deadzoneDeg : 0.85);
        if (errMag <= dz) {
            return ParallaxStep.ZERO;
        }
        double span = Math.max(1.2, Double.isFinite(faceSpanDeg) ? faceSpanDeg : 3.0);
        double gain = Math.max(0.14, Math.min(0.55, Double.isFinite(trackingGain) ? trackingGain : 0.30));
        double cap = Math.max(0.4, Double.isFinite(maxStepDeg) ? maxStepDeg : 3.2);

        // Excess error past inner deadzone ramps smoothly so small parallax drifts gently without snapping
        double excess = errMag - dz;
        double urgency = Math.max(0.0, Math.min(1.0, excess / Math.max(1.2, span * 0.95)));
        double smoothUrgency = urgency * urgency * (3.0 - 2.0 * urgency);
        double effGain = gain * (0.45 + 0.85 * smoothUrgency);
        double stepMag = softCapSpeed(excess * effGain, cap * 0.65, cap);
        if (stepMag <= 1.0e-5) {
            return ParallaxStep.ZERO;
        }
        double scale = stepMag / errMag;
        return new ParallaxStep(dy * scale, dp * scale);
    }

    /**
     * Per-axis position/velocity sample for a two-phase minimum-jerk overshoot sweep.
     */
    public record OvershootAxisSample(double position, double velocity, boolean inCorrectivePhase) {}

    /**
     * Evaluates a single axis of a two-phase minimum-jerk overshoot trajectory ({@code 0 -> peak -> goal})
     * using that axis's own normalized progress {@code axisTau in [0, 1]} so oblique yaw/pitch
     * desynchronization ({@link ObliqueAxisDesync}) remains strictly C1-continuous across {@code split}
     * without teleporting the lagging axis when the leading axis crosses {@code split}.
     */
    public static OvershootAxisSample evaluateTwoPhaseOvershootAxis(double axisTau,
                                                                    double split,
                                                                    double primarySkew,
                                                                    double peakVal,
                                                                    double goalVal,
                                                                    double initVel,
                                                                    double axisDur) {
        double tau = Double.isFinite(axisTau) ? Math.max(0.0, Math.min(1.0, axisTau)) : 1.0;
        double s = Double.isFinite(split) ? Math.max(0.45, Math.min(0.88, split)) : 0.72;
        double dur = Math.max(1.0, Double.isFinite(axisDur) ? axisDur : 4.0);
        if (tau <= s) {
            double t1 = Math.min(1.0, tau / s);
            double d1 = Math.max(0.5, dur * s);
            double pos = hermiteQuinticPosition(t1, primarySkew, 0.0, peakVal, initVel, d1);
            double vel = hermiteQuinticVelocity(t1, primarySkew, 0.0, peakVal, initVel, d1);
            return new OvershootAxisSample(pos, vel, false);
        }
        double rem = Math.max(0.08, 1.0 - s);
        double t2 = Math.max(0.0, Math.min(1.0, (tau - s) / rem));
        double d2 = Math.max(0.5, dur * rem);
        double pos = hermiteQuinticPosition(t2, 1.0, peakVal, goalVal, 0.0, d2);
        double vel = hermiteQuinticVelocity(t2, 1.0, peakVal, goalVal, 0.0, d2);
        return new OvershootAxisSample(pos, vel, true);
    }

    /**
     * Quantized integer hardware mouse counts for an anticipatory pre-break lead step.
     */
    public record LeadCountStep(long dx, long dy) {
        public static final LeadCountStep ZERO = new LeadCountStep(0L, 0L);
    }

    /**
     * Projects a quantized pre-break lead step {@code (rawDx, rawDy)} smoothly inside the circular
     * face-lead radius {@code maxCapDeg} instead of silently discarding the entire tick whenever
     * an unclipped step crosses the boundary by a single mouse count. Guarantees every returned
     * non-zero step advances strictly forward along {@code (rawDx, rawDy)} and remains inside {@code maxCapDeg}.
     */
    public static LeadCountStep projectLeadCountsWithinCap(double curOffYawDeg, double curOffPitchDeg,
                                                           long rawDx, long rawDy,
                                                           double gcdDeg, double maxCapDeg) {
        if ((rawDx == 0L && rawDy == 0L) || !Double.isFinite(gcdDeg) || gcdDeg <= 1.0e-6
                || !Double.isFinite(maxCapDeg) || maxCapDeg <= 0.0) {
            return LeadCountStep.ZERO;
        }
        double cy = Double.isFinite(curOffYawDeg) ? curOffYawDeg : 0.0;
        double cp = Double.isFinite(curOffPitchDeg) ? curOffPitchDeg : 0.0;
        if (Math.hypot(cy + rawDx * gcdDeg, cp + rawDy * gcdDeg) <= maxCapDeg) {
            return new LeadCountStep(rawDx, rawDy);
        }
        double[] scales = {0.80, 0.62, 0.45, 0.28};
        for (double s : scales) {
            long sx = Math.round(rawDx * s);
            long sy = Math.round(rawDy * s);
            if ((sx == 0L && sy == 0L) || (sx * rawDx + sy * rawDy <= 0L)) continue;
            if (Math.hypot(cy + sx * gcdDeg, cp + sy * gcdDeg) <= maxCapDeg) {
                return new LeadCountStep(sx, sy);
            }
        }
        // Try single-count tangential slide along the dominant axis inside the face cap
        long signX = Long.signum(rawDx);
        long signY = Long.signum(rawDy);
        boolean preferX = Math.abs(rawDx) >= Math.abs(rawDy);
        long[][] singles = preferX
                ? new long[][]{{signX, signY}, {signX, 0L}, {0L, signY}}
                : new long[][]{{signX, signY}, {0L, signY}, {signX, 0L}};
        for (long[] cand : singles) {
            long cx = cand[0];
            long cyCount = cand[1];
            if ((cx == 0L && cyCount == 0L) || (cx * rawDx + cyCount * rawDy <= 0L)) continue;
            if (Math.hypot(cy + cx * gcdDeg, cp + cyCount * gcdDeg) <= maxCapDeg) {
                return new LeadCountStep(cx, cyCount);
            }
        }
        return LeadCountStep.ZERO;
    }

    /**
     * Smooth C1-continuous soft-knee speed ceiling using a hyperbolic tangent bend from {@code kneeDeg}
     * up to {@code hardMaxDeg}, avoiding flat-top velocity clipping signatures at the cap.
     */
    public static double softCapSpeed(double magDeg, double kneeDeg, double hardMaxDeg) {
        if (!Double.isFinite(magDeg) || magDeg <= 0.0) return 0.0;
        if (!Double.isFinite(hardMaxDeg) || hardMaxDeg <= 0.0) return 0.0;
        double knee = Double.isFinite(kneeDeg) ? Math.max(0.0, Math.min(hardMaxDeg * 0.96, kneeDeg)) : hardMaxDeg * 0.72;
        if (magDeg <= knee) return magDeg;
        double headroom = hardMaxDeg - knee;
        if (headroom <= 1.0e-6) return hardMaxDeg;
        return knee + headroom * Math.tanh((magDeg - knee) / headroom);
    }

    /**
     * Correlated 2D wrist-ellipse Ornstein-Uhlenbeck drift sample.
     */
    public record CorrelatedDriftStep(double x, double y) {}

    /**
     * Advances a temporally persistent 2D Ornstein-Uhlenbeck drift along a tilted wrist-pivot ellipse
     * (major axis oriented at {@code tiltRad}) so horizontal and vertical micro-tremors remain
     * organically coupled and autocorrelated across ticks instead of independent white noise.
     */
    public static CorrelatedDriftStep stepWristEllipseDrift(double prevX, double prevY,
                                                            double persist, double tiltRad,
                                                            double sigmaMajor, double sigmaMinor,
                                                            double maxRadius, double gMajor, double gMinor) {
        double p = Double.isFinite(persist) ? Math.max(0.0, Math.min(0.95, persist)) : 0.60;
        double px = Double.isFinite(prevX) ? prevX : 0.0;
        double py = Double.isFinite(prevY) ? prevY : 0.0;
        double angle = Double.isFinite(tiltRad) ? tiltRad : 0.0;
        double sMaj = Double.isFinite(sigmaMajor) ? Math.max(0.0, sigmaMajor) : 0.0;
        double sMin = Double.isFinite(sigmaMinor) ? Math.max(0.0, sigmaMinor) : 0.0;
        double rMax = Double.isFinite(maxRadius) ? Math.max(0.0, maxRadius) : 1.0;
        double nMaj = (Double.isFinite(gMajor) ? gMajor : 0.0) * sMaj;
        double nMin = (Double.isFinite(gMinor) ? gMinor : 0.0) * sMin;
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        double dx = nMaj * cos - nMin * sin;
        double dy = nMaj * sin + nMin * cos;
        double nx = p * px + dx;
        double ny = p * py + dy;
        double mag = Math.hypot(nx, ny);
        if (rMax > 0.0 && mag > rMax) {
            double softMag = softCapSpeed(mag, rMax * 0.65, rMax);
            double scale = softMag / mag;
            nx *= scale;
            ny *= scale;
        }
        return new CorrelatedDriftStep(nx, ny);
    }
}
