package com.sleek.conformance;

import com.sleek.config.SleekConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class ReachCheck {
    private static final AABB FULL_CUBE = new AABB(0, 0, 0, 1, 1, 1);

    private ReachCheck() {}

    public static double getPlaceReach(double fallback) {
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        return vp.enforcePerFaceReach ? vp.maxPlaceReach : fallback;
    }

    public static double getBreakReach(double fallback) {
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        return vp.enforcePerFaceReach ? vp.maxBreakReach : fallback;
    }

    public static double getBuildReach(double fallback) {
        return getPlaceReach(fallback);
    }

    public static double closestFaceDist(Vec3 eye, ClientLevel level, BlockPos pos) {
        if (eye == null || pos == null) return 999.0;
        AABB box = FULL_CUBE.move(pos);
        if (level != null && level.isLoaded(pos)) {
            BlockState st = level.getBlockState(pos);
            VoxelShape shape = st.getShape(level, pos);
            if (!shape.isEmpty()) {
                box = shape.bounds().move(pos);
            }
        }
        double cx = Mth.clamp(eye.x, box.minX, box.maxX);
        double cy = Mth.clamp(eye.y, box.minY, box.maxY);
        double cz = Mth.clamp(eye.z, box.minZ, box.maxZ);
        double dx = eye.x - cx, dy = eye.y - cy, dz = eye.z - cz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public static boolean isPointWithinFaceReach(Vec3 eye, Vec3 hitPoint, BlockPos pos,
                                                 BlockState state, ClientLevel level,
                                                 Direction face, double maxReach) {
        if (eye == null || hitPoint == null || pos == null) return false;
        if (eye.distanceToSqr(hitPoint) > maxReach * maxReach) return false;
        AABB localBox = FULL_CUBE;
        if (state != null && level != null && level.isLoaded(pos)) {
            VoxelShape shape = state.getShape(level, pos);
            if (!shape.isEmpty()) localBox = shape.bounds();
        }
        AABB box = localBox.move(pos);
        double cx = (face == Direction.WEST) ? box.minX
                : ((face == Direction.EAST) ? box.maxX : Mth.clamp(eye.x, box.minX, box.maxX));
        double cy = (face == Direction.DOWN) ? box.minY
                : ((face == Direction.UP) ? box.maxY : Mth.clamp(eye.y, box.minY, box.maxY));
        double cz = (face == Direction.NORTH) ? box.minZ
                : ((face == Direction.SOUTH) ? box.maxZ : Mth.clamp(eye.z, box.minZ, box.maxZ));
        double dx = eye.x - cx, dy = eye.y - cy, dz = eye.z - cz;
        return (dx * dx + dy * dy + dz * dz) <= maxReach * maxReach;
    }

    public static boolean isLiveHitWithinReach(LocalPlayer player, ClientLevel level,
                                               BlockHitResult hit, boolean isBreak) {
        if (player == null || hit == null || hit.getType() != HitResult.Type.BLOCK) return false;
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        double maxReach = vp.enforcePerFaceReach
                ? (isBreak ? vp.maxBreakReach : vp.maxPlaceReach)
                : 4.5;
        Vec3 eye = player.getEyePosition();
        BlockPos pos = hit.getBlockPos();
        BlockState state = (level != null && level.isLoaded(pos)) ? level.getBlockState(pos) : null;
        return isPointWithinFaceReach(eye, hit.getLocation(), pos, state, level, hit.getDirection(), maxReach);
    }
}