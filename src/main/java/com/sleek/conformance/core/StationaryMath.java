package com.sleek.conformance.core;

/**
 * Pure placement motion-gate evaluation supporting both strict zero-drift protocol parity
 * and natural low-speed deceleration / smooth strafe-row building without sprinting or airborne desync.
 */
public final class StationaryMath {
    private StationaryMath() {}

    public static boolean isStrictStationaryReady(boolean sprinting, double lastSentDelta,
                                                  double maxStationaryDelta, int consecutiveStationaryTicks,
                                                  int minStationaryTicks) {
        if (sprinting) return false;
        return lastSentDelta <= maxStationaryDelta && consecutiveStationaryTicks >= minStationaryTicks;
    }

    public static boolean isScaffoldSneakHoverReady(boolean sprinting, boolean shiftDown, boolean onGround,
                                                    double horizSentDelta, double ySentDelta,
                                                    double velX, double velZ, double maxStationaryDelta) {
        if (sprinting || !shiftDown) return false;
        boolean vertOk = !onGround || ySentDelta <= maxStationaryDelta;
        return vertOk && horizSentDelta <= maxStationaryDelta && (velX * velX + velZ * velZ) <= 1.0e-6;
    }

    /**
     * Evaluates whether a player is in a natural, human-like low-speed deceleration or steady
     * walking/strafing state safe for organic placement clicks (never sprinting, grounded, no vertical jump/fall).
     */
    public static boolean isNaturalFlowReady(boolean sprinting, boolean onGround,
                                             double horizSentDelta, double ySentDelta,
                                             double velX, double velZ,
                                             double maxHorizSpeed, double maxHorizSentDelta) {
        if (sprinting || !onGround) return false;
        if (ySentDelta > 0.025) return false;
        double horizSpeed = Math.hypot(velX, velZ);
        return horizSpeed <= maxHorizSpeed && horizSentDelta <= maxHorizSentDelta;
    }
}
