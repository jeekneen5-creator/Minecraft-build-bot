package com.sleek.conformance.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReachGeometryTest {

    @Test
    void distSqToBoxComputesExactOutsideAndInsideDistances() {
        // Unit cube at [0,1]^3; point directly along +X at (3.5, 0.5, 0.5) -> dist = 2.5
        assertEquals(6.25, ReachGeometry.distSqToBox(3.5, 0.5, 0.5, 0, 0, 0, 1, 1, 1), 1e-9);

        // Point inside the cube has 0 distance
        assertEquals(0.0, ReachGeometry.distSqToBox(0.5, 0.5, 0.5, 0, 0, 0, 1, 1, 1), 1e-9);

        // Corner diagonal point (4, 5, 1) -> nearest corner (1, 1, 1), dist = sqrt(3^2 + 4^2) = 5
        assertEquals(25.0, ReachGeometry.distSqToBox(4.0, 5.0, 1.0, 0, 0, 0, 1, 1, 1), 1e-9);
    }

    @Test
    void distSqToBoxFaceDistinguishesNearAndFarFaces() {
        // Eye at (3.0, 0.5, 0.5) looking at cube [0,1]^3:
        // EAST face (x=1) is 2.0 away -> distSq = 4.0
        assertEquals(4.0, ReachGeometry.distSqToBoxFace(
                3.0, 0.5, 0.5, 0, 0, 0, 1, 1, 1, ReachGeometry.Face.EAST), 1e-9);
        // WEST face (x=0) is 3.0 away -> distSq = 9.0
        assertEquals(9.0, ReachGeometry.distSqToBoxFace(
                3.0, 0.5, 0.5, 0, 0, 0, 1, 1, 1, ReachGeometry.Face.WEST), 1e-9);
        // UP face (y=1): nearest point is (1, 1, 0.5) -> dx=2, dy=-0.5 -> distSq = 4.25
        assertEquals(4.25, ReachGeometry.distSqToBoxFace(
                3.0, 0.5, 0.5, 0, 0, 0, 1, 1, 1, ReachGeometry.Face.UP), 1e-9);
    }

    @Test
    void containsHitPointRespectsEpsilonTolerance() {
        assertTrue(ReachGeometry.containsHitPoint(1.0005, 0.5, 0.5, 0, 0, 0, 1, 1, 1, 1e-3));
        assertFalse(ReachGeometry.containsHitPoint(1.01, 0.5, 0.5, 0, 0, 0, 1, 1, 1, 1e-3));
    }
}
