package com.sleek.conformance.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StationaryMathTest {

    @Test
    void strictStationaryRejectsSprintingDriftAndInsufficientTicks() {
        assertTrue(StationaryMath.isStrictStationaryReady(false, 0.001, 0.002, 2, 1));
        assertFalse(StationaryMath.isStrictStationaryReady(true, 0.0, 0.002, 5, 1));
        assertFalse(StationaryMath.isStrictStationaryReady(false, 0.01, 0.002, 5, 1));
        assertFalse(StationaryMath.isStrictStationaryReady(false, 0.0, 0.002, 0, 1));
    }

    @Test
    void scaffoldSneakHoverRequiresShiftZeroHorizontalVelocityAndNoSprint() {
        assertTrue(StationaryMath.isScaffoldSneakHoverReady(false, true, false, 0.0, 0.05, 0.0, 0.0, 0.002));
        assertFalse(StationaryMath.isScaffoldSneakHoverReady(false, false, false, 0.0, 0.05, 0.0, 0.0, 0.002));
        assertFalse(StationaryMath.isScaffoldSneakHoverReady(true, true, false, 0.0, 0.0, 0.0, 0.0, 0.002));
        assertFalse(StationaryMath.isScaffoldSneakHoverReady(false, true, true, 0.0, 0.05, 0.0, 0.0, 0.002));
        assertFalse(StationaryMath.isScaffoldSneakHoverReady(false, true, false, 0.0, 0.0, 0.02, 0.0, 0.002));
    }

    @Test
    void naturalFlowAllowsGroundedSlowWalkOrStrafeAndRejectsSprintOrJump() {
        // Gentle walk / deceleration on flat ground passes natural-flow gate
        assertTrue(StationaryMath.isNaturalFlowReady(false, true, 0.09, 0.0, 0.07, 0.04, 0.14, 0.16));
        // Straight side-strafe at walking pace passes strafe gate
        assertTrue(StationaryMath.isNaturalFlowReady(false, true, 0.20, 0.0, 0.19, 0.02, 0.24, 0.26));

        // Sprinting is always rejected
        assertFalse(StationaryMath.isNaturalFlowReady(true, true, 0.05, 0.0, 0.05, 0.0, 0.24, 0.26));
        // Airborne / mid-jump is rejected
        assertFalse(StationaryMath.isNaturalFlowReady(false, false, 0.05, 0.0, 0.05, 0.0, 0.24, 0.26));
        // Vertical step/drop delta > 0.025 is rejected
        assertFalse(StationaryMath.isNaturalFlowReady(false, true, 0.05, 0.08, 0.05, 0.0, 0.24, 0.26));
        // Speed above ceiling is rejected
        assertFalse(StationaryMath.isNaturalFlowReady(false, true, 0.10, 0.0, 0.28, 0.0, 0.24, 0.26));
    }
}
