package com.sleek.conformance.core;

/**
 * Pure, Minecraft-independent 3D AABB & per-face Euclidean reach geometry.
 */
public final class ReachGeometry {
    public enum Face {
        DOWN(0, -1, 0),
        UP(0, 1, 0),
        NORTH(0, 0, -1),
        SOUTH(0, 0, 1),
        WEST(-1, 0, 0),
        EAST(1, 0, 0);

        public final int stepX;
        public final int stepY;
        public final int stepZ;

        Face(int stepX, int stepY, int stepZ) {
            this.stepX = stepX;
            this.stepY = stepY;
            this.stepZ = stepZ;
        }
    }

    private ReachGeometry() {}

    public static double distSqToBox(double eyeX, double eyeY, double eyeZ,
                                     double minX, double minY, double minZ,
                                     double maxX, double maxY, double maxZ) {
        double cx = clamp(eyeX, minX, maxX);
        double cy = clamp(eyeY, minY, maxY);
        double cz = clamp(eyeZ, minZ, maxZ);
        double dx = eyeX - cx;
        double dy = eyeY - cy;
        double dz = eyeZ - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    public static double distSqToBoxFace(double eyeX, double eyeY, double eyeZ,
                                         double minX, double minY, double minZ,
                                         double maxX, double maxY, double maxZ,
                                         Face face) {
        double cx = (face == Face.WEST) ? minX
                : ((face == Face.EAST) ? maxX : clamp(eyeX, minX, maxX));
        double cy = (face == Face.DOWN) ? minY
                : ((face == Face.UP) ? maxY : clamp(eyeY, minY, maxY));
        double cz = (face == Face.NORTH) ? minZ
                : ((face == Face.SOUTH) ? maxZ : clamp(eyeZ, minZ, maxZ));
        double dx = eyeX - cx;
        double dy = eyeY - cy;
        double dz = eyeZ - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    public static boolean containsHitPoint(double hitX, double hitY, double hitZ,
                                           double minX, double minY, double minZ,
                                           double maxX, double maxY, double maxZ,
                                           double eps) {
        return hitX >= minX - eps && hitX <= maxX + eps
                && hitY >= minY - eps && hitY <= maxY + eps
                && hitZ >= minZ - eps && hitZ <= maxZ + eps;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
