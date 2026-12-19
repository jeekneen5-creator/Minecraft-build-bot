package com.sleek.human;

import com.sleek.config.SleekConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.util.Random;

/**
 * Smooth Fitts' Law visual cursor gliding across chest and inventory slots during automated
 * restocking/sorting. Runs at full monitor refresh rate and yields immediately if the user
 * physically moves the mouse or unfocuses the Minecraft window.
 */
public final class GuiCursorMotion {
    private static final Random RNG = new Random();

    private static boolean active = false;
    private static boolean userTookOverScreen = false;
    private static double startGuiX = 0.0;
    private static double startGuiY = 0.0;
    private static double targetGuiX = 0.0;
    private static double targetGuiY = 0.0;
    private static double bowGuiX = 0.0;
    private static double bowGuiY = 0.0;
    private static double lastSetWinX = Double.NaN;
    private static double lastSetWinY = Double.NaN;
    private static long startNanos = 0L;
    private static long durationNanos = 120_000_000L;
    private static int lastAimedContainerId = -1;
    private static int lastAimedSlot = -1;

    private static volatile boolean screenOriginFieldsResolved = false;
    private static volatile Field cachedLeftPosField = null;
    private static volatile Field cachedTopPosField = null;

    private GuiCursorMotion() {}

    public static void reset() {
        active = false;
        userTookOverScreen = false;
        lastSetWinX = Double.NaN;
        lastSetWinY = Double.NaN;
        lastAimedContainerId = -1;
        lastAimedSlot = -1;
    }

    /**
     * Ensures the cursor has smoothly glided onto {@code slotIndex} before a container click.
     *
     * @return true if a new glide was started and the caller should wait {@code durationTicks} before clicking;
     *         false if gliding is disabled/unavailable or the cursor is already resting on the target slot.
     */
    public static boolean prepareSlotHover(Minecraft mc, AbstractContainerMenu menu, int slotIndex, int durationTicks) {
        if (!SleekConfig.get().guiCursorGlide || userTookOverScreen || mc == null || menu == null) {
            return false;
        }
        if (!(mc.gui.screen() instanceof AbstractContainerScreen<?>)) {
            return false;
        }
        if (lastAimedContainerId == menu.containerId && lastAimedSlot == slotIndex && !active) {
            return false;
        }
        glideToSlot(mc, menu, slotIndex, durationTicks);
        return active;
    }

    /**
     * Begins a smooth Fitts' Law minimum-jerk glide with subtle wrist bow toward the given container slot.
     */
    public static void glideToSlot(Minecraft mc, AbstractContainerMenu menu, int slotIndex, int durationTicks) {
        if (!SleekConfig.get().guiCursorGlide || userTookOverScreen) return;
        if (mc == null || menu == null || slotIndex < 0 || slotIndex >= menu.slots.size()) return;
        Screen screen = mc.gui.screen();
        if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) return;

        long handle = ManualInputGuard.resolveGlfwWindowHandle(mc);
        if (handle == 0L || !isWindowFocused(handle)) return;

        double[] curWin = readCursorPos(handle);
        if (curWin == null) return;
        double[] scales = computeGuiToWindowScale(handle, screen);
        if (scales == null) return;
        double scaleX = scales[0];
        double scaleY = scales[1];

        // If user physically moved the cursor away since our last glide frame, yield immediately
        if (!Double.isNaN(lastSetWinX) && Math.hypot(curWin[0] - lastSetWinX, curWin[1] - lastSetWinY) > 28.0) {
            userTookOverScreen = true;
            active = false;
            return;
        }

        int[] origin = resolveContainerOrigin(containerScreen, menu);
        Slot slot = menu.slots.get(slotIndex);
        // Realistic off-center landing jitter inside the 16x16 slot square
        double jitterX = (RNG.nextGaussian() * 2.1);
        double jitterY = (RNG.nextGaussian() * 2.1);
        jitterX = Math.max(-4.5, Math.min(4.5, jitterX));
        jitterY = Math.max(-4.5, Math.min(4.5, jitterY));

        startGuiX = curWin[0] / scaleX;
        startGuiY = curWin[1] / scaleY;
        targetGuiX = origin[0] + slot.x + 8.0 + jitterX;
        targetGuiY = origin[1] + slot.y + 8.0 + jitterY;

        double dx = targetGuiX - startGuiX;
        double dy = targetGuiY - startGuiY;
        double dist = Math.hypot(dx, dy);
        lastAimedContainerId = menu.containerId;
        lastAimedSlot = slotIndex;
        if (dist < 2.0) {
            active = false;
            return;
        }

        double bowScale = Math.min(14.0, dist * (0.06 + RNG.nextDouble() * 0.08))
                * (RNG.nextBoolean() ? 1.0 : -1.0);
        bowGuiX = (-dy / dist) * bowScale;
        bowGuiY = (dx / dist) * bowScale;

        long clampedTicks = Math.max(2L, Math.min(18L, durationTicks));
        startNanos = System.nanoTime();
        durationNanos = clampedTicks * 46_000_000L; // Finish slightly ahead of the scheduled click
        lastSetWinX = curWin[0];
        lastSetWinY = curWin[1];
        active = true;
    }

    /**
     * Advances the smooth GUI cursor glide on every render frame while a container screen is open.
     */
    public static void onRenderFrame(Minecraft mc) {
        if (!active || !SleekConfig.get().guiCursorGlide) return;
        if (mc == null || mc.isPaused()) {
            active = false;
            return;
        }
        Screen screen = mc.gui.screen();
        if (!(screen instanceof AbstractContainerScreen<?>)) {
            reset();
            return;
        }
        long handle = ManualInputGuard.resolveGlfwWindowHandle(mc);
        if (handle == 0L || !isWindowFocused(handle)) {
            active = false;
            return;
        }

        double[] curWin = readCursorPos(handle);
        if (curWin != null && !Double.isNaN(lastSetWinX)
                && Math.hypot(curWin[0] - lastSetWinX, curWin[1] - lastSetWinY) > 28.0) {
            userTookOverScreen = true;
            active = false;
            return;
        }

        double[] scales = computeGuiToWindowScale(handle, screen);
        if (scales == null) {
            active = false;
            return;
        }
        double scaleX = scales[0];
        double scaleY = scales[1];

        long elapsed = System.nanoTime() - startNanos;
        double t = Math.max(0.0, Math.min(1.0, (double) elapsed / Math.max(1.0, (double) durationNanos)));
        // 5th-order Minimum-Jerk trajectory + endpoint-vanishing wrist bow
        double minJerk = t * t * t * (10.0 + t * (-15.0 + 6.0 * t));
        double bowEnv = 4.0 * t * (1.0 - t);
        double curGuiX = startGuiX + (targetGuiX - startGuiX) * minJerk + bowGuiX * bowEnv;
        double curGuiY = startGuiY + (targetGuiY - startGuiY) * minJerk + bowGuiY * bowEnv;

        double nextWinX = curGuiX * scaleX;
        double nextWinY = curGuiY * scaleY;
        try {
            GLFW.glfwSetCursorPos(handle, nextWinX, nextWinY);
            lastSetWinX = nextWinX;
            lastSetWinY = nextWinY;
        } catch (Throwable ignored) {
            active = false;
            return;
        }

        if (t >= 1.0) {
            active = false;
        }
    }

    private static boolean isWindowFocused(long handle) {
        try {
            return GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static double[] readCursorPos(long handle) {
        try {
            double[] xs = new double[1];
            double[] ys = new double[1];
            GLFW.glfwGetCursorPos(handle, xs, ys);
            return new double[]{xs[0], ys[0]};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static double[] computeGuiToWindowScale(long handle, Screen screen) {
        if (screen == null || screen.width <= 0 || screen.height <= 0) return null;
        try {
            int[] winW = new int[1];
            int[] winH = new int[1];
            GLFW.glfwGetWindowSize(handle, winW, winH);
            if (winW[0] <= 0 || winH[0] <= 0) return null;
            return new double[]{
                    (double) winW[0] / (double) screen.width,
                    (double) winH[0] / (double) screen.height
            };
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int[] resolveContainerOrigin(AbstractContainerScreen<?> screen, AbstractContainerMenu menu) {
        if (!screenOriginFieldsResolved) {
            Field leftF = null;
            Field topF = null;
            Class<?> c = AbstractContainerScreen.class;
            for (String name : new String[]{"leftPos", "field_2776"}) {
                try {
                    leftF = c.getDeclaredField(name);
                    leftF.setAccessible(true);
                    break;
                } catch (NoSuchFieldException ignored) {}
            }
            for (String name : new String[]{"topPos", "field_2800"}) {
                try {
                    topF = c.getDeclaredField(name);
                    topF.setAccessible(true);
                    break;
                } catch (NoSuchFieldException ignored) {}
            }
            cachedLeftPosField = leftF;
            cachedTopPosField = topF;
            screenOriginFieldsResolved = true;
        }
        if (cachedLeftPosField != null && cachedTopPosField != null) {
            try {
                return new int[]{cachedLeftPosField.getInt(screen), cachedTopPosField.getInt(screen)};
            } catch (Throwable ignored) {}
        }
        // Vanilla standard layout fallback (176px wide; 166px for player inventory, 114 + rows*18 for chest)
        int imgW = 176;
        int imgH;
        if (screen instanceof InventoryScreen) {
            imgH = 166;
        } else {
            int chestSlots = Math.max(0, menu.slots.size() - 36);
            int rows = Math.max(1, Math.min(6, (chestSlots + 8) / 9));
            imgH = 114 + rows * 18;
        }
        return new int[]{(screen.width - imgW) / 2, (screen.height - imgH) / 2};
    }
}
