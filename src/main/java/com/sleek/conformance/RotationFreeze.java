package com.sleek.conformance;

import com.sleek.config.SleekConfig;
import net.minecraft.client.player.LocalPlayer;

public final class RotationFreeze {
    private static boolean pinned = false;
    private static float pinnedYaw = 0f;
    private static float pinnedPitch = 0f;

    private RotationFreeze() {}

    public static void beginTick(LocalPlayer player) {
        pinned = false;
    }

    public static void pin(float yaw, float pitch) {
        if (!SleekConfig.get().vanillaParity.freezeRotationOnClick) return;
        pinned = true;
        pinnedYaw = yaw;
        pinnedPitch = pitch;
    }

    public static boolean isPinned() {
        return pinned && SleekConfig.get().vanillaParity.freezeRotationOnClick;
    }

    public static float getPinnedYaw() {
        return pinnedYaw;
    }

    public static float getPinnedPitch() {
        return pinnedPitch;
    }

    public static void enforceOnSendPosition(LocalPlayer player) {
        if (!isPinned() || player == null) return;
        player.setYRot(pinnedYaw);
        player.setXRot(pinnedPitch);
    }

    public static void onSendPositionDone() {
        pinned = false;
    }

    public static void reset() {
        pinned = false;
    }
}