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
}
