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
        else if (manhattanHop == 3) prob -= 0.42;
        else prob -= 0.62;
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
     * - Strict top-down overhang/cliff clearing above head height
     * - Clean horizontal bench discipline at or above standing feetY before carving sub-floor tiers
     * - Column (x,z) above feetY, directional run-step, and 8x8 spatial sector locality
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
        boolean belowFeet = posY < feetY;
        double heightCost;
        if (posY > bandTop) {
            heightCost = (boundsMaxY - posY) * 1.55;
        } else if (!belowFeet) {
            heightCost = (boundsMaxY - bandTop) * 1.55 + (bandTop - posY) * 0.55;
        } else {
            int belowDepth = feetY - posY;
            heightCost = (boundsMaxY - bandTop) * 1.55
                    + Math.max(0, bandTop - feetY) * 0.55
                    + 11.5
                    + belowDepth * 3.4;
        }

        double score = heightCost + eyeDist * 0.95;
        if (isFeetUnder) score += 28.0;
        if (hasFallingAbove) score -= 0.95;

        if (use3x3) {
            score -= blastYield * 2.85;
            if (spilledBoundary) score += 8.5;
            if (gridAligned3x3) {
                score -= 2.55;
                if (manhattanFromLast == 3) {
                    score -= 1.35;
                }
            }
        }

        if (distFromLast >= 0.0) {
            score += distFromLast * 1.35;
            if (sameColumnXZ && !belowFeet) {
                score -= 0.75;
            } else if (!sameColumnXZ && manhattanFromLast == 1) {
                score -= 2.35;
            } else if (manhattanFromLast <= 2) {
                score -= 1.25;
            }
            if (hasRunStep && sameRunDir && (!belowFeet || !sameColumnXZ)) {
                score -= 1.55;
            }
        }

        if (sameSector8x8) {
            score -= 1.15;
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

    /**
     * Chebyshev ring depth inside the rectangular XZ dig bounds ({@code 0} on the outer perimeter).
     */
    public static int computeRingDepth(int x, int z,
                                       int boundsMinX, int boundsMaxX,
                                       int boundsMinZ, int boundsMaxZ) {
        int dx = Math.min(Math.max(0, x - boundsMinX), Math.max(0, boundsMaxX - x));
        int dz = Math.min(Math.max(0, z - boundsMinZ), Math.max(0, boundsMaxZ - z));
        return Math.min(dx, dz);
    }

    /**
     * Maximum Chebyshev ring depth at the center of the XZ dig bounds.
     */
    public static int computeMaxRingDepth(int boundsMinX, int boundsMaxX,
                                          int boundsMinZ, int boundsMaxZ) {
        int spanX = Math.max(1, boundsMaxX - boundsMinX + 1);
        int spanZ = Math.max(1, boundsMaxZ - boundsMinZ + 1);
        return Math.max(0, (Math.min(spanX, spanZ) - 1) / 2);
    }

    /**
     * Computes concentric circular perimeter-spiral score offset (lower is better) for a single
     * horizontal layer: keeps the miner peeling 2-wide (1x1) or 3-wide (3x3) circular rings around
     * the quarry center either outside-in or inside-out without reversing backward along the loop.
     */
    public static double computeCircularLayerScoreOffset(
            int x, int z,
            int boundsMinX, int boundsMaxX, int boundsMinZ, int boundsMaxZ,
            double anchorX, double anchorZ,
            boolean outsideIn,
            int spiralDir,
            boolean use3x3,
            double distFromLast) {
        int ringDepth = computeRingDepth(x, z, boundsMinX, boundsMaxX, boundsMinZ, boundsMaxZ);
        int maxRingDepth = computeMaxRingDepth(boundsMinX, boundsMaxX, boundsMinZ, boundsMaxZ);
        int stripWidth = use3x3 ? 3 : 2;
        int ringBand = ringDepth / stripWidth;
        int maxRingBand = maxRingDepth / stripWidth;

        double ringCost;
        if (outsideIn) {
            ringCost = ringBand * 5.2 + (ringDepth % stripWidth) * 0.48;
        } else {
            int revBand = Math.max(0, maxRingBand - ringBand);
            int subRev = Math.max(0, (stripWidth - 1) - (ringDepth % stripWidth));
            ringCost = revBand * 5.2 + subRev * 0.48;
        }

        double cx = (boundsMinX + boundsMaxX + 1) * 0.5;
        double cz = (boundsMinZ + boundsMaxZ + 1) * 0.5;
        double arx = anchorX - cx;
        double arz = anchorZ - cz;
        double crx = (x + 0.5) - cx;
        double crz = (z + 0.5) - cz;
        double aLen = Math.hypot(arx, arz);
        double cLen = Math.hypot(crx, crz);

        double angleCost = 0.0;
        if (aLen >= 1.2 && cLen >= 0.8) {
            double cross = arx * crz - arz * crx;
            double dot = arx * crx + arz * crz;
            double rawAngle = Math.atan2(cross, dot); // +pi/2 from North (0,-1) to East (+1,0) = clockwise
            int dir = spiralDir >= 0 ? 1 : -1;
            double forward = rawAngle * dir;
            if (forward < 0.0) {
                forward += Math.PI * 2.0;
            }
            if (distFromLast >= 0.0 && distFromLast <= 1.85 && forward > (Math.PI * 2.0 - 0.42)) {
                // Allow tiny 1-block inner/outer ribbon width cleanup right next to last block
                angleCost = (Math.PI * 2.0 - forward) * 1.4;
            } else if (forward <= Math.PI * 0.75) {
                angleCost = forward * 2.6;
            } else {
                angleCost = Math.min(8.5, 1.95 + (forward - Math.PI * 0.75) * 1.8);
            }
        }
        return ringCost + angleCost;
    }

    public static boolean isWideTurn(double gazeDot) {
        return gazeDot < 0.25;
    }

    /**
     * Computes pre-click visual confirmation delay in ticks so sharp corner turns (> ~75 deg)
     * never snap-click on 0 settle ticks while continuous same-wall LMB sweeps stay zero-gap.
     */
    public static int computeDigSettleTicks(double gazeDot, boolean sweepCarry,
                                            int consecutiveBurst, double buildSpeed, double roll) {
        if (sweepCarry && !isWideTurn(gazeDot)) {
            return 0;
        }
        double clampedSpeed = Math.max(0.10, Math.min(1.0, buildSpeed));
        if (isWideTurn(gazeDot)) {
            return clampedSpeed >= 0.70 ? 2 : 3;
        }
        if (clampedSpeed >= 0.65 && consecutiveBurst >= 2 && roll < 0.30) {
            return 0;
        }
        if (clampedSpeed >= 0.60) {
            return 1;
        }
        return 2;
    }

    /**
     * Scores candidate visible block faces cleanly rather than relying on {@code Direction.values()}
     * enum order: preserves 3x3 blast yield & plane continuity and favors directly-facing walls/floors.
     * {@code horizontalFace} is true for horizontal plane faces (UP/DOWN) and false for vertical wall faces.
     */
    public static double scoreDigFaceSelection(double facingDot,
                                               boolean sameAsLastFace,
                                               boolean horizontalFace,
                                               boolean belowWaist,
                                               boolean use3x3,
                                               int blastYield) {
        double facingClamped = Math.max(0.0, Math.min(1.0, facingDot));
        if (use3x3) {
            double score = blastYield * 4.0 + facingClamped * 1.45;
            if (sameAsLastFace) score += 2.40;
            if (horizontalFace && belowWaist) score += 1.25;
            else if (!horizontalFace && !belowWaist) score += 1.15;
            return score;
        }
        double score = facingClamped * 3.0;
        if (sameAsLastFace) score += 0.85;
        if (horizontalFace && belowWaist) score += 0.55;
        else if (!horizontalFace && !belowWaist) score += 0.75;
        return score;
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
