package com.sleek.human;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;

/**
 * Unified physical hardware input takeover guard shared by HumanPlacer and AutoDigController.
 *
 * Detects physical WASD, Jump, Sneak, Left/Right mouse clicks, AND external physical mouse movement
 * (deviations from HumanLookController's expected rotation) so grabbing the keyboard or mouse
 * immediately yields control without fighting the user's hand.
 */
public final class ManualInputGuard {
    private static boolean expectedLookValid = false;
    private static float expectedYaw = 0f;
    private static float expectedPitch = 0f;
    private static float externalLookAccumDeg = 0f;
    private static long suppressMouseUntilMs = 0L;

    private static volatile boolean windowHandleResolved = false;
    private static volatile Method cachedWindowHandleMethod = null;

    private ManualInputGuard() {}

    public static void reset() {
        expectedLookValid = false;
        externalLookAccumDeg = 0f;
    }

    public static void syncExpectedLook(LocalPlayer player) {
        if (player == null) {
            expectedLookValid = false;
            return;
        }
        expectedYaw = player.getYRot();
        expectedPitch = player.getXRot();
        expectedLookValid = true;
    }

    public static void syncExpectedLook(float yaw, float pitch) {
        expectedYaw = yaw;
        expectedPitch = pitch;
        expectedLookValid = true;
    }

    /**
     * Suppresses physical-mouse drift checks briefly (e.g., on world join, resume, or teleport)
     * so server rotation syncs never false-trigger manual takeover.
     */
    public static void suppressMouseCheckMs(long durationMs) {
        suppressMouseUntilMs = Math.max(suppressMouseUntilMs, System.currentTimeMillis() + Math.max(0L, durationMs));
        expectedLookValid = false;
        externalLookAccumDeg = 0f;
    }

    /**
     * Checks whether the user is physically pressing any movement/action key or physically moving the mouse.
     * Returns a short human-readable reason (e.g., "manual movement", "manual mouse movement") or {@code null}.
     */
    public static String detectManualTakeover(Minecraft mc) {
        if (mc == null || mc.options == null || mc.gui.screen() != null) {
            expectedLookValid = false;
            externalLookAccumDeg = 0f;
            return null;
        }

        if (isPhysicalMovementPressed(mc)) {
            return "manual movement";
        }
        if (isPhysicalKeyOrButtonDown(mc, mc.options.keyJump) || isPhysicalKeyOrButtonDown(mc, mc.options.keyShift)) {
            return "manual jump/sneak";
        }
        if (isPhysicalKeyOrButtonDown(mc, mc.options.keyAttack) || isPhysicalKeyOrButtonDown(mc, mc.options.keyUse)) {
            return "manual click";
        }

        LocalPlayer player = mc.player;
        if (player != null) {
            long now = System.currentTimeMillis();
            if (now < suppressMouseUntilMs || !expectedLookValid) {
                syncExpectedLook(player);
                externalLookAccumDeg = 0f;
            } else {
                float dYaw = Math.abs(Mth.wrapDegrees(player.getYRot() - expectedYaw));
                float dPitch = Math.abs(player.getXRot() - expectedPitch);
                float extDelta = (float) Math.hypot(dYaw, dPitch);
                // Ignore tiny sub-degree float/GCD rounding; accumulate real physical hand motion
                if (extDelta > 0.55f) {
                    externalLookAccumDeg += extDelta;
                    syncExpectedLook(player);
                    if (externalLookAccumDeg >= 3.4f) {
                        externalLookAccumDeg = 0f;
                        return "manual mouse movement";
                    }
                } else {
                    externalLookAccumDeg *= 0.65f;
                    syncExpectedLook(player);
                }
            }
        }
        return null;
    }

    public static boolean isPhysicalMovementPressed(Minecraft mc) {
        if (mc != null && mc.options != null) {
            return isPhysicalKeyOrButtonDown(mc, mc.options.keyUp)
                    || isPhysicalKeyOrButtonDown(mc, mc.options.keyDown)
                    || isPhysicalKeyOrButtonDown(mc, mc.options.keyLeft)
                    || isPhysicalKeyOrButtonDown(mc, mc.options.keyRight);
        }
        return InputConstants.isKeyDown(InputConstants.KEY_W)
                || InputConstants.isKeyDown(InputConstants.KEY_A)
                || InputConstants.isKeyDown(InputConstants.KEY_S)
                || InputConstants.isKeyDown(InputConstants.KEY_D);
    }

    private static boolean isPhysicalKeyOrButtonDown(Minecraft mc, KeyMapping mapping) {
        if (mapping == null) return false;
        InputConstants.Key bound = KeyMappingHelper.getBoundKeyOf(mapping);
        if (bound == null) return false;
        int code = bound.getValue();
        if (code == InputConstants.UNKNOWN.getValue()) return false;
        if (bound.getType() == InputConstants.Type.KEYBOARD) {
            return InputConstants.isKeyDown(code);
        }
        if (bound.getType() == InputConstants.Type.MOUSE) {
            long handle = resolveGlfwWindowHandle(mc);
            if (handle != 0L) {
                try {
                    return GLFW.glfwGetMouseButton(handle, code) == GLFW.GLFW_PRESS;
                } catch (Throwable ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    public static long resolveGlfwWindowHandle(Minecraft mc) {
        try {
            long ctx = GLFW.glfwGetCurrentContext();
            if (ctx != 0L) return ctx;
        } catch (Throwable ignored) {}
        if (mc == null) return 0L;
        try {
            Method getWin = mc.getClass().getMethod("getWindow");
            Object win = getWin.invoke(mc);
            if (win == null) return 0L;
            if (!windowHandleResolved) {
                Method found = null;
                for (String name : new String[]{"handle", "getWindow"}) {
                    try {
                        Method m = win.getClass().getMethod(name);
                        if (m.getReturnType() == long.class) {
                            found = m;
                            break;
                        }
                    } catch (NoSuchMethodException ignored) {}
                }
                cachedWindowHandleMethod = found;
                windowHandleResolved = true;
            }
            if (cachedWindowHandleMethod != null) {
                return (Long) cachedWindowHandleMethod.invoke(win);
            }
        } catch (Throwable ignored) {}
        return 0L;
    }
}
