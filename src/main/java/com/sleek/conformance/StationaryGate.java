package com.sleek.conformance;

import com.sleek.config.SleekConfig;
import com.sleek.conformance.core.StationaryMath;
import com.sleek.mixin.LocalPlayerAccessor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

public final class StationaryGate {
    private static double prevX = Double.NaN;
    private static double prevY = Double.NaN;
    private static double prevZ = Double.NaN;
    private static int consecutiveStationaryTicks = 0;

    private StationaryGate() {}

    public static void reset() {
        prevX = Double.NaN;
        prevY = Double.NaN;
        prevZ = Double.NaN;
        consecutiveStationaryTicks = 0;
    }

    public static void tick(LocalPlayer player) {
        if (player == null) {
            reset();
            return;
        }
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        double maxDelta = vp.maxStationaryDelta;
        double sentDelta = getLastSentDelta(player);

        double stepDelta = Double.isNaN(prevX) ? 999.0 : Math.sqrt(
                sq(player.getX() - prevX) + sq(player.getY() - prevY) + sq(player.getZ() - prevZ));
        prevX = player.getX();
        prevY = player.getY();
        prevZ = player.getZ();

        Vec3 vel = player.getDeltaMovement();
        boolean horizStill = (vel.x * vel.x + vel.z * vel.z) <= (maxDelta * maxDelta + 1.0e-8);
        if (!player.isSprinting() && sentDelta <= maxDelta && stepDelta <= maxDelta && horizStill) {
            consecutiveStationaryTicks++;
        } else {
            consecutiveStationaryTicks = 0;
        }
    }

    public static boolean isPlacementReady(LocalPlayer player, boolean allowScaffoldSneakHover) {
        return isPlacementReady(player, allowScaffoldSneakHover, false);
    }

    /**
     * Checks whether the player's motion state is safe and human-like for placing a block.
     * When {@code allowNaturalFlow} is true and natural-flow soft-motion clicks are enabled in config,
     * permits smooth grounded low-speed deceleration (eliminating the robotic 100% dead-stop signature)
     * while still strictly forbidding sprinting, airborne drift, or sudden velocity spikes.
     */
    public static boolean isPlacementReady(LocalPlayer player, boolean allowScaffoldSneakHover, boolean allowNaturalFlow) {
        if (player == null) return false;
        SleekConfig cfg = SleekConfig.get();
        SleekConfig.VanillaParityConfig vp = cfg.vanillaParity;
        if (!vp.stationaryPlacementGate) return true;
        if (player.isSprinting()) return false;

        LocalPlayerAccessor acc = (LocalPlayerAccessor) player;
        double hDelta = Math.hypot(player.getX() - acc.sleek$getLastSentX(), player.getZ() - acc.sleek$getLastSentZ());
        double yDelta = Math.abs(player.getY() - acc.sleek$getLastSentY());
        Vec3 vel = player.getDeltaMovement();

        if (allowScaffoldSneakHover && player.isShiftKeyDown()) {
            return StationaryMath.isScaffoldSneakHoverReady(
                    false, true, player.onGround(), hDelta, yDelta, vel.x, vel.z, vp.maxStationaryDelta);
        }

        if (StationaryMath.isStrictStationaryReady(
                false, getLastSentDelta(player), vp.maxStationaryDelta,
                consecutiveStationaryTicks, vp.minStationaryTicks)) {
            return true;
        }

        if (allowNaturalFlow && cfg.naturalFlowPlacement && vp.allowSoftMotionClicks) {
            return StationaryMath.isNaturalFlowReady(
                    false, player.onGround(), hDelta, yDelta, vel.x, vel.z,
                    0.115, 0.14);
        }
        return false;
    }

    /**
     * Checks whether the player is smoothly walking/strafing on flat ground for continuous row building.
     */
    public static boolean isStrafePlaceReady(LocalPlayer player) {
        if (player == null) return false;
        SleekConfig cfg = SleekConfig.get();
        SleekConfig.VanillaParityConfig vp = cfg.vanillaParity;
        if (!cfg.strafeRowBuilding || !vp.allowSoftMotionClicks) {
            return isPlacementReady(player, false, false);
        }
        if (player.isSprinting() || !player.onGround()) return false;
        LocalPlayerAccessor acc = (LocalPlayerAccessor) player;
        double hDelta = Math.hypot(player.getX() - acc.sleek$getLastSentX(), player.getZ() - acc.sleek$getLastSentZ());
        double yDelta = Math.abs(player.getY() - acc.sleek$getLastSentY());
        Vec3 vel = player.getDeltaMovement();
        return StationaryMath.isNaturalFlowReady(
                false, true, hDelta, yDelta, vel.x, vel.z,
                0.23, 0.25);
    }

    public static double getLastSentDelta(LocalPlayer player) {
        if (player == null) return 999.0;
        LocalPlayerAccessor acc = (LocalPlayerAccessor) player;
        return Math.sqrt(
                sq(player.getX() - acc.sleek$getLastSentX())
                + sq(player.getY() - acc.sleek$getLastSentY())
                + sq(player.getZ() - acc.sleek$getLastSentZ()));
    }

    public static int getConsecutiveStationaryTicks() {
        return consecutiveStationaryTicks;
    }

    private static double sq(double v) {
        return v * v;
    }
}