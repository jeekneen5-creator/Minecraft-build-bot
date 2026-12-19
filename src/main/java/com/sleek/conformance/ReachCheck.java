package com.sleek.conformance;

import com.sleek.config.SleekConfig;
import com.sleek.conformance.core.ReachGeometry;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;

public final class ReachCheck {
    private static final AABB FULL_CUBE = new AABB(0, 0, 0, 1, 1, 1);

    private ReachCheck() {}

    private static double effectiveReach(SleekConfig.VanillaParityConfig vp, double strictCap) {
        if (vp.strictReachCap) return strictCap;
        return Math.max(strictCap, Math.min(4.1, vp.softReachCeiling));
    }

    public static double getPlaceReach(double fallback) {
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        return vp.enforcePerFaceReach ? effectiveReach(vp, vp.maxPlaceReach) : fallback;
    }

    public static double getBreakReach(double fallback) {
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        return vp.enforcePerFaceReach ? effectiveReach(vp, vp.maxBreakReach) : fallback;
    }

    public static double getBuildReach(double fallback) {
        return getPlaceReach(fallback);
    }

    public static double closestFaceDist(Vec3 eye, ClientLevel level, BlockPos pos) {
        if (eye == null || pos == null) return 999.0;
        List<AABB> boxes = null;
        if (level != null && level.isLoaded(pos)) {
            BlockState st = level.getBlockState(pos);
            VoxelShape shape = st.getShape(level, pos);
            if (!shape.isEmpty()) {
                boxes = shape.toAabbs();
            }
        }
        if (boxes == null || boxes.isEmpty()) {
            return Math.sqrt(distSqToBox(eye, FULL_CUBE.move(pos)));
        }
        double bestSq = Double.MAX_VALUE;
        for (int i = 0, n = boxes.size(); i < n; i++) {
            double dSq = distSqToBox(eye, boxes.get(i).move(pos));
            if (dSq < bestSq) bestSq = dSq;
        }
        return Math.sqrt(bestSq);
    }

    public static boolean isPointWithinFaceReach(Vec3 eye, Vec3 hitPoint, BlockPos pos,
                                                 BlockState state, ClientLevel level,
                                                 Direction face, double maxReach) {
        if (eye == null || hitPoint == null || pos == null) return false;
        double maxReachSq = maxReach * maxReach;
        if (eye.distanceToSqr(hitPoint) > maxReachSq) return false;

        List<AABB> boxes = null;
        if (state != null && level != null && level.isLoaded(pos)) {
            VoxelShape shape = state.getShape(level, pos);
            if (!shape.isEmpty()) {
                boxes = shape.toAabbs();
            }
        }
        if (boxes == null || boxes.isEmpty()) {
            return distSqToBoxFace(eye, FULL_CUBE.move(pos), face) <= maxReachSq;
        }

        double matchedBestSq = Double.MAX_VALUE;
        double fallbackBestSq = Double.MAX_VALUE;
        for (int i = 0, n = boxes.size(); i < n; i++) {
            AABB worldBox = boxes.get(i).move(pos);
            double faceDistSq = distSqToBoxFace(eye, worldBox, face);
            if (faceDistSq < fallbackBestSq) fallbackBestSq = faceDistSq;
            if (ReachGeometry.containsHitPoint(hitPoint.x, hitPoint.y, hitPoint.z,
                    worldBox.minX, worldBox.minY, worldBox.minZ,
                    worldBox.maxX, worldBox.maxY, worldBox.maxZ, 1.0e-3)) {
                if (faceDistSq < matchedBestSq) matchedBestSq = faceDistSq;
            }
        }
        double chosenSq = (matchedBestSq < Double.MAX_VALUE) ? matchedBestSq : fallbackBestSq;
        return chosenSq <= maxReachSq;
    }

    private static double distSqToBox(Vec3 eye, AABB box) {
        return ReachGeometry.distSqToBox(eye.x, eye.y, eye.z,
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    private static double distSqToBoxFace(Vec3 eye, AABB box, Direction face) {
        return ReachGeometry.distSqToBoxFace(eye.x, eye.y, eye.z,
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, toGeoFace(face));
    }

    private static ReachGeometry.Face toGeoFace(Direction face) {
        return switch (face) {
            case DOWN -> ReachGeometry.Face.DOWN;
            case UP -> ReachGeometry.Face.UP;
            case NORTH -> ReachGeometry.Face.NORTH;
            case SOUTH -> ReachGeometry.Face.SOUTH;
            case WEST -> ReachGeometry.Face.WEST;
            case EAST -> ReachGeometry.Face.EAST;
        };
    }

    public static boolean isLiveHitWithinReach(LocalPlayer player, ClientLevel level,
                                               BlockHitResult hit, boolean isBreak) {
        if (player == null || hit == null || hit.getType() != HitResult.Type.BLOCK) return false;
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        double maxReach = vp.enforcePerFaceReach
                ? effectiveReach(vp, isBreak ? vp.maxBreakReach : vp.maxPlaceReach)
                : 4.5;
        Vec3 eye = player.getEyePosition();
        BlockPos pos = hit.getBlockPos();
        BlockState state = (level != null && level.isLoaded(pos)) ? level.getBlockState(pos) : null;
        return isPointWithinFaceReach(eye, hit.getLocation(), pos, state, level, hit.getDirection(), maxReach);
    }
}