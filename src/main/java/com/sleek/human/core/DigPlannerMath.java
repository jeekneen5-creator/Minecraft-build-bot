package com.sleek.human.core;

/**
 * Pure, Minecraft-independent excavation scoring, sweep-carry probability, and
 * simultaneous move-while-mining steering math for {@code AutoDigController}.
 */
public final class DigPlannerMath {
    public record MoveIntent(
            boolean forward,
            boolean backward,
            boolean left,
            boolean right,
            double probeWorldDx,
            double probeWorldDz
    ) {
        public static final MoveIntent NONE = new MoveIntent(false, false, false, false, 0.0, 0.0);

        public boolean anyKey() {
            return forward || backward || left || right;
        }
    }

    private DigPlannerMath() {}

    public static double computeSweepSpeedScale(double buildSpeed) {
        double clamped = Math.max(0.10, Math.min(1.0, buildSpeed));
        double norm = (clamped - 0.10) / 0.90;
        return 0.65 + 0.85 * norm;
    }

    /**
     * Adjusts Fitts/spring swing duration for brisk adjacent dig sweeps while keeping
     * full ballistic duration for large turns.
     */
    public static double computeDigSweepPlannedTicks(double angularDistDeg, double basePlannedTicks,
                                                     boolean sweepCarry, double buildSpeed) {
        double speedScale = computeSweepSpeedScale(buildSpeed);
        double floor = sweepCarry ? 1.5 : 2.2;
        if (angularDistDeg <= 28.0) {
            double scaled = basePlannedTicks / (speedScale * (sweepCarry ? 1.45 : 1.18));
            return Math.max(floor, Math.min(10.0, scaled));
        }
        return Math.max(floor, Math.min(26.0, basePlannedTicks / Math.max(0.85, speedScale)));
    }

    /**
     * Single-roll probability that a human keeps LMB pressed and sweeps smoothly onto
     * the next adjacent block without releasing between breaks.
     */
    public static double computeSweepCarryProbability(double buildSpeed, int consecutiveBurst,
                                                      int manhattanHop, boolean sameTool, boolean sameSlice) {
        if (!sameTool || manhattanHop > 4) return 0.0;
        double norm = (Math.max(0.10, Math.min(1.0, buildSpeed)) - 0.10) / 0.90;
        double prob = 0.78 + 0.15 * norm;
        if (manhattanHop <= 2) prob += 0.05;
        if (sameSlice) prob += 0.03;
        if (consecutiveBurst > 14) {
            prob -= Math.min(0.18, (consecutiveBurst - 14) * 0.015);
        }
        return Math.max(0.0, Math.min(0.96, prob));
    }

    /**
     * Computes an organic excavation priority score (lower is better).
     * Balances tall-cliff top-down safety above head height against human column/row
     * sweeping within the reachable working band and gaze-cone continuity.
     */
    public static double scoreDigCandidate(
            int posX, int posY, int posZ,
            int feetY, int boundsMaxY,
            double eyeDist,
            double distFromLast,
            int manhattanFromLast,
            double gazeDot,
            boolean hasRunStep,
            boolean sameRunDir,
            boolean sameColumnXZ,
            boolean isFeetUnder,
            boolean sameToolSlot,
            boolean hasFallingAbove,
            boolean use3x3,
            int blastYield,
            boolean spilledBoundary,
            boolean gridAligned3x3,
            double jitter) {
        return scoreDigCandidate(
                posX, posY, posZ,
                feetY, boundsMaxY,
                eyeDist, distFromLast, manhattanFromLast, gazeDot,
                hasRunStep, sameRunDir, sameColumnXZ, isFeetUnder,
                sameToolSlot, hasFallingAbove, use3x3, blastYield, spilledBoundary, gridAligned3x3,
                false, 0, jitter);
    }

    /**
     * Computes an organic excavation priority score (lower is better), combining:
     * - Top-down cliff safety above head height vs fluid local working-slice clearing
     * - Column (x,z), directional run-step, and 8x8 spatial sector locality
     * - 3-block lookahead chain bonus (mirroring HumanPlacer's cluster chain planner)
     * - Gaze-cone visual priority & 3x3 blast alignment
     */
    public static double scoreDigCandidate(
            int posX, int posY, int posZ,
            int feetY, int boundsMaxY,
            double eyeDist,
            double distFromLast,
            int manhattanFromLast,
            double gazeDot,
            boolean hasRunStep,
            boolean sameRunDir,
            boolean sameColumnXZ,
            boolean isFeetUnder,
            boolean sameToolSlot,
            boolean hasFallingAbove,
            boolean use3x3,
            int blastYield,
            boolean spilledBoundary,
            boolean gridAligned3x3,
            boolean sameSector8x8,
            int lookaheadChain,
            double jitter) {
        int bandTop = Math.min(boundsMaxY, feetY + 3);
        double heightCost;
        if (posY > bandTop) {
            heightCost = (boundsMaxY - posY) * 1.45;
        } else {
            heightCost = (boundsMaxY - bandTop) * 1.45 + (bandTop - posY) * 0.65;
        }

        double score = heightCost + eyeDist * 0.95;
        if (isFeetUnder) score += 16.0;
        if (hasFallingAbove) score -= 0.95;

        if (use3x3) {
            score -= blastYield * 2.85;
            if (spilledBoundary) score += 8.5;
            if (gridAligned3x3) score -= 1.65;
        }

        if (distFromLast >= 0.0) {
            score += distFromLast * 1.35;
            if (sameColumnXZ) {
                score -= 2.55;
            } else if (manhattanFromLast == 1) {
                score -= 2.15;
            } else if (manhattanFromLast <= 2) {
                score -= 1.15;
            }
            if (hasRunStep && sameRunDir) {
                score -= 1.45;
            }
        }

        if (sameSector8x8) {
            score -= 2.10;
        }
        score -= Math.min(4, Math.max(0, lookaheadChain)) * 0.55;

        double clampedDot = Math.max(-1.0, Math.min(1.0, gazeDot));
        score += (1.0 - clampedDot) * 3.10;
        if (sameToolSlot) score -= 1.65;
        score += jitter;
        return score;
    }

    public static double scoreDigCandidate(
            int posX, int posY, int posZ,
            int feetY, int boundsMaxY,
            double eyeDist,
            double distFromLast,
            int manhattanFromLast,
            double gazeDot,
            boolean hasRunStep,
            boolean sameRunDir,
            boolean sameColumnXZ,
            boolean isFeetUnder,
            boolean sameToolSlot,
            boolean hasFallingAbove,
            boolean use3x3,
            int blastYield,
            boolean spilledBoundary,
            boolean gridAligned3x3,
            boolean sameSector8x8,
            int lookaheadChain,
            double macroColumnAffinity,
            double jitter) {
        return scoreDigCandidate(
                posX, posY, posZ,
                feetY, boundsMaxY,
                eyeDist, distFromLast, manhattanFromLast, gazeDot,
                hasRunStep, sameRunDir, sameColumnXZ, isFeetUnder,
                sameToolSlot, hasFallingAbove, use3x3, blastYield, spilledBoundary, gridAligned3x3,
                sameSector8x8, lookaheadChain, jitter) + macroColumnAffinity;
    }

    public static double computeDigDelayBaseMu(double buildSpeed, float focusPaceMult,
                                               int consecutiveBurst, boolean inFlow) {
        double speedClamped = Math.max(0.10, Math.min(1.0, buildSpeed));
        double pace = Math.max(0.75, Math.min(1.40, focusPaceMult));
        double baseMu = (0.35 + (1.0 - speedClamped) * 1.75) * pace;
        if (consecutiveBurst >= 3) baseMu *= 0.72;
        else if (!inFlow) baseMu *= 1.25;
        return baseMu;
    }

    public static MoveIntent computeMoveWhileMiningIntent(
            double playerX, double playerZ, float playerYawDeg,
            double targetX, double targetZ,
            boolean hasNextTarget, double nextX, double nextZ,
            double maxReach,
            boolean prevW, boolean prevS, boolean prevA, boolean prevD) {
        return computeMoveWhileMiningIntent(
                playerX, playerZ, playerYawDeg,
                targetX, targetZ,
                hasNextTarget, nextX, nextZ,
                maxReach, 2.25,
                prevW, prevS, prevA, prevD);
    }

    /**
     * Computes WASD movement intent and a normalized world-space safety probe direction while
     * actively mining/sweeping across a cut, keeping the player near {@code preferredDigDist}
     * (drifted per focus epoch like HumanPlacer's vantage distance) and smoothly strafing along
     * the active row/cut tangent toward the next block.
     */
    public static MoveIntent computeMoveWhileMiningIntent(
            double playerX, double playerZ, float playerYawDeg,
            double targetX, double targetZ,
            boolean hasNextTarget, double nextX, double nextZ,
            double maxReach, double preferredDigDist,
            boolean prevW, boolean prevS, boolean prevA, boolean prevD) {
        double dx = targetX - playerX;
        double dz = targetZ - playerZ;
        double horizDist = Math.hypot(dx, dz);
        if (horizDist < 1.0e-5) {
            return MoveIntent.NONE;
        }

        double rx = dx / horizDist;
        double rz = dz / horizDist;

        double reachUpper = Math.max(1.55, maxReach * 0.78);
        double idealMax = Math.max(1.55, Math.min(reachUpper, preferredDigDist));
        double tooClose = Math.max(0.95, Math.min(1.22, idealMax * 0.54));

        double radialWeight = 0.0;
        if (horizDist < tooClose) {
            radialWeight = -0.95;
        } else if (horizDist > idealMax) {
            radialWeight = Math.min(1.0, 0.45 + (horizDist - idealMax) * 0.85);
        }

        double lateralWeightX = 0.0;
        double lateralWeightZ = 0.0;
        if (hasNextTarget) {
            double nx = nextX - targetX;
            double nz = nextZ - targetZ;
            double nLen = Math.hypot(nx, nz);
            if (nLen > 0.65) {
                double ux = nx / nLen;
                double uz = nz / nLen;
                double radProj = ux * rx + uz * rz;
                double tx = ux - radProj * rx;
                double tz = uz - radProj * rz;
                double tLen = Math.hypot(tx, tz);
                if (tLen > 0.25) {
                    double strafeGain = (horizDist <= idealMax + 0.35) ? 0.84 : 0.46;
                    lateralWeightX = (tx / tLen) * strafeGain;
                    lateralWeightZ = (tz / tLen) * strafeGain;
                }
            }
        }

        double wishX = rx * radialWeight + lateralWeightX;
        double wishZ = rz * radialWeight + lateralWeightZ;
        double wishLen = Math.hypot(wishX, wishZ);
        if (wishLen < 0.22) {
            return MoveIntent.NONE;
        }

        double px = wishX / wishLen;
        double pz = wishZ / wishLen;

        double yawRad = Math.toRadians(playerYawDeg);
        // Minecraft yaw: forward = (-sin(yaw), cos(yaw)), left = (cos(yaw), sin(yaw))
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double leftX = Math.cos(yawRad);
        double leftZ = Math.sin(yawRad);

        double fwdComp = px * fwdX + pz * fwdZ;
        double leftComp = px * leftX + pz * leftZ;

        boolean w = prevW ? (fwdComp > 0.22) : (fwdComp > 0.36);
        boolean s = !w && (prevS ? (fwdComp < -0.22) : (fwdComp < -0.36));
        boolean a = prevA ? (leftComp > 0.22) : (leftComp > 0.36);
        boolean d = !a && (prevD ? (leftComp < -0.22) : (leftComp < -0.36));
        if (!w && !s && !a && !d) {
            return MoveIntent.NONE;
        }
        return new MoveIntent(w, s, a, d, px, pz);
    }
}
