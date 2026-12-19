package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;

import java.lang.reflect.Field;
import java.util.Random;

/**
 * Smooth Fitts' Law visual cursor gliding across chest and inventory slots during automated
 * restocking/sorting. Runs at full monitor refresh rate and yields immediately if the user
 * physically moves the mouse or unfocuses the Minecraft window.
 *
 * Delegates native window/cursor calls through {@link ManualInputGuard} so it has zero
 * compile-time GLFW dependency and works natively on Minecraft 26.3 (SDL3).
 */
public final class GuiCursorMotion {
    public enum HoverState {
        ALREADY_HOVERED,
        GLIDE_STARTED,
        UNAVAILABLE
    }

    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final double TREMOR_OMEGA_RAD_PER_SEC = 50.4; // ~8.0 Hz physiological hand tremor
    private static double overshootGuiX = 0.0;
    private static double overshootGuiY = 0.0;
    private static double tremorPhase = 0.0;
    private static long lastRenderNanos = 0L;
    private static boolean loggedReflectionFallback = false;
    private static boolean loggedWarpFallback = false;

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
        lastRenderNanos = 0L;
        lastAimedContainerId = -1;
        lastAimedSlot = -1;
    }

    public static boolean wasUserTakenOver() {
        return userTookOverScreen;
    }

    /**
     * Ensures the cursor has smoothly glided onto {@code slotIndex} before a container click.
     *
     * @return true if a new glide was started and the caller should wait {@code durationTicks} before clicking;
     *         false if gliding is disabled/unavailable or the cursor is already resting on the target slot.
     */
    public static boolean prepareSlotHover(Minecraft mc, AbstractContainerMenu menu, int slotIndex, int durationTicks) {
        return ensureSlotHover(mc, menu, slotIndex, durationTicks) == HoverState.GLIDE_STARTED;
    }

    /**
     * Ensures the cursor has smoothly glided onto {@code slotIndex} before a container click,
     * distinguishing an already-hovered slot from an unavailable glide (unfocused window,
     * user cursor takeover, disabled glide, or unsupported cursor warp).
     */
    public static HoverState ensureSlotHover(Minecraft mc, AbstractContainerMenu menu, int slotIndex, int durationTicks) {
        if (!SleekConfig.get().guiCursorGlide || userTookOverScreen || mc == null || menu == null) {
            return HoverState.UNAVAILABLE;
        }
        if (!(mc.gui.screen() instanceof AbstractContainerScreen<?>)) {
            return HoverState.UNAVAILABLE;
        }
        if (lastAimedContainerId == menu.containerId && lastAimedSlot == slotIndex && !active) {
            return HoverState.ALREADY_HOVERED;
        }
        glideToSlot(mc, menu, slotIndex, durationTicks);
        if (active) {
            return HoverState.GLIDE_STARTED;
        }
        if (lastAimedContainerId == menu.containerId && lastAimedSlot == slotIndex && !userTookOverScreen) {
            return HoverState.ALREADY_HOVERED;
        }
        return HoverState.UNAVAILABLE;
    }

    /**
     * Begins a smooth Fitts' Law minimum-jerk glide with subtle wrist bow toward the given container slot.
     */
    public static void glideToSlot(Minecraft mc, AbstractContainerMenu menu, int slotIndex, int durationTicks) {
        if (!SleekConfig.get().guiCursorGlide || userTookOverScreen) return;
        if (mc == null || menu == null || slotIndex < 0 || slotIndex >= menu.slots.size()) return;
        Screen screen = mc.gui.screen();
        if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) return;

        long handle = ManualInputGuard.resolveWindowHandle(mc);
        if (handle == 0L || !ManualInputGuard.isWindowFocused(mc, handle)) return;

        double[] curWin = ManualInputGuard.getCursorPos(mc, handle);
        if (curWin == null) return;
        double[] scales = computeGuiToWindowScale(mc, handle, screen);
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
        // Realistic soft-bounded off-center landing jitter inside the 16x16 slot square (no flat boundary pile-up)
        double jitterScale = HumanRhythmEngine.getJitterScale();
        double jitterX = HumanRhythmEngine.softBound(RNG.nextGaussian() * 2.0 * jitterScale, -4.6, 4.6);
        double jitterY = HumanRhythmEngine.softBound(RNG.nextGaussian() * 2.0 * jitterScale, -4.6, 4.6);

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

        // Couple wrist bow curvature & sign to the session's dominant hand and wrist bow ratio
        double bowBias = HumanRhythmEngine.getWristBowRatio();
        double bowSign = Math.abs(bowBias) > 0.03
                ? Math.signum(bowBias)
                : (RNG.nextDouble() < 0.65 ? HumanRhythmEngine.getDominantDir() : -HumanRhythmEngine.getDominantDir());
        double bowScale = Math.min(14.0, dist * (0.055 + Math.abs(bowBias) * 0.25 + RNG.nextDouble() * 0.055)) * bowSign;
        bowGuiX = (-dy / dist) * bowScale;
        bowGuiY = (dx / dist) * bowScale;

        // Subtle ballistic micro-overshoot on longer slot sweeps (>100 GUI px) that pulls cleanly back onto slot
        if (dist > 100.0 && RNG.nextFloat() < 0.42f) {
            double overMag = Math.min(7.5, dist * (0.022 + RNG.nextDouble() * 0.026));
            overshootGuiX = (dx / dist) * overMag;
            overshootGuiY = (dy / dist) * overMag;
        } else {
            overshootGuiX = 0.0;
            overshootGuiY = 0.0;
        }
        tremorPhase = RNG.nextDouble() * Math.PI * 2.0;

        double paceMod = HumanRhythmEngine.softBound(HumanRhythmEngine.getPaceMultiplier(), 0.85, 1.25);
        long clampedTicks = Math.max(2L, Math.min(18L, durationTicks));
        startNanos = System.nanoTime();
        lastRenderNanos = startNanos;
        durationNanos = (long) (clampedTicks * 46_000_000.0 * paceMod); // Finish ahead of scheduled click with organic pace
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
        long handle = ManualInputGuard.resolveWindowHandle(mc);
        if (handle == 0L || !ManualInputGuard.isWindowFocused(mc, handle)) {
            active = false;
            return;
        }

        double[] curWin = ManualInputGuard.getCursorPos(mc, handle);
        if (curWin != null && !Double.isNaN(lastSetWinX)
                && Math.hypot(curWin[0] - lastSetWinX, curWin[1] - lastSetWinY) > 28.0) {
            userTookOverScreen = true;
            active = false;
            return;
        }

        double[] scales = computeGuiToWindowScale(mc, handle, screen);
        if (scales == null) {
            active = false;
            return;
        }
        double scaleX = scales[0];
        double scaleY = scales[1];

        long nowNanos = System.nanoTime();
        long elapsed = nowNanos - startNanos;
        double dtSec = lastRenderNanos > 0L
                ? Math.clamp((nowNanos - lastRenderNanos) / 1_000_000_000.0, 0.0, 0.05)
                : 0.0;
        lastRenderNanos = nowNanos;
        double t = Math.max(0.0, Math.min(1.0, (double) elapsed / Math.max(1.0, (double) durationNanos)));
        // 5th-order Minimum-Jerk trajectory + endpoint-vanishing wrist bow + subtle overshoot & velocity tremor
        double minJerk = t * t * t * (10.0 + t * (-15.0 + 6.0 * t));
        double velEnv = 30.0 * t * t * (1.0 - t) * (1.0 - t); // peaks at t=0.5, vanishes at 0 and 1
        double bowEnv = 4.0 * t * (1.0 - t);
        double overEnv = Math.sin(Math.PI * Math.pow(t, 1.35)) * Math.pow(t, 1.2) * (1.0 - t) * 2.2;
        tremorPhase += dtSec * TREMOR_OMEGA_RAD_PER_SEC;
        if (tremorPhase > Math.PI * 200.0) tremorPhase -= Math.PI * 200.0;
        double tremorAmp = Math.min(1.1, velEnv * 0.30 * HumanRhythmEngine.getJitterScale());
        double tremorX = (Math.sin(tremorPhase) * 0.65 + RNG.nextGaussian() * 0.25) * tremorAmp;
        double tremorY = (Math.cos(tremorPhase * 1.37) * 0.65 + RNG.nextGaussian() * 0.25) * tremorAmp;
        double curGuiX = startGuiX + (targetGuiX - startGuiX) * minJerk + bowGuiX * bowEnv + overshootGuiX * overEnv + tremorX;
        double curGuiY = startGuiY + (targetGuiY - startGuiY) * minJerk + bowGuiY * bowEnv + overshootGuiY * overEnv + tremorY;

        double nextWinX = curGuiX * scaleX;
        double nextWinY = curGuiY * scaleY;
        if (!ManualInputGuard.setCursorPos(mc, handle, nextWinX, nextWinY)) {
            if (!loggedWarpFallback) {
                loggedWarpFallback = true;
                SleekClient.LOGGER.warn("[GuiCursorMotion] Native cursor warp unavailable on this platform; container clicks will proceed without OS cursor gliding.");
            }
            active = false;
            return;
        }
        lastSetWinX = nextWinX;
        lastSetWinY = nextWinY;

        if (t >= 1.0) {
            active = false;
        }
    }

    private static double[] computeGuiToWindowScale(Minecraft mc, long handle, Screen screen) {
        if (screen == null || screen.width <= 0 || screen.height <= 0) return null;
        int[] winSize = ManualInputGuard.getWindowSize(mc, handle);
        if (winSize == null || winSize[0] <= 0 || winSize[1] <= 0) return null;
        return new double[]{
                (double) winSize[0] / (double) screen.width,
                (double) winSize[1] / (double) screen.height
        };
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
            } catch (Throwable t) {
                if (!loggedReflectionFallback) {
                    loggedReflectionFallback = true;
                    SleekClient.LOGGER.warn("[GuiCursorMotion] Reflection read for container origin failed ({}); using vanilla layout fallback.", t.getMessage());
                }
            }
        } else if (!loggedReflectionFallback) {
            loggedReflectionFallback = true;
            SleekClient.LOGGER.warn("[GuiCursorMotion] Could not resolve leftPos/topPos on AbstractContainerScreen; using vanilla layout fallback.");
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
