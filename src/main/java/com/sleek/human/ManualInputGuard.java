package com.sleek.human;

import com.mojang.blaze3d.platform.InputConstants;
import com.sleek.SleekClient;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Unified physical hardware input takeover guard and platform window/mouse bridge
 * shared by HumanPlacer, AutoDigController, and GuiCursorMotion.
 *
 * Uses zero compile-time GLFW dependencies so it compiles cleanly on Minecraft 26.3+ (SDL3),
 * dynamically dispatching to LWJGL SDL3 ({@code org.lwjgl.sdl.*}) via reflection with
 * graceful fallbacks to Minecraft's {@code MouseHandler}/{@code Window} and legacy GLFW.
 */
public final class ManualInputGuard {
    private static final long SDL_WINDOW_INPUT_FOCUS = 0x0000_0000_0000_0200L;
    private static final int GLFW_FOCUSED = 0x00020001;
    private static final int GLFW_TRUE = 1;
    private static final int GLFW_PRESS = 1;

    private static boolean expectedLookValid = false;
    private static float expectedYaw = 0f;
    private static float expectedPitch = 0f;
    private static float externalLookAccumDeg = 0f;
    private static long lastExternalLookDeltaMs = 0L;
    private static long suppressMouseUntilMs = 0L;

    // Cached reflective platform handles (resolved lazily once per JVM)
    private static volatile boolean platformResolved = false;
    private static volatile Method sdlGetMouseStateBuf = null;
    private static volatile Method sdlWarpMouse = null;
    private static volatile Method sdlGetWindowFlags = null;
    private static volatile Method sdlGetWindowSizeBuf = null;
    private static volatile Method sdlGetWindowSizeArr = null;
    private static volatile Method sdlGetKeyboardFocus = null;

    private static volatile Method glfwGetCurrentContext = null;
    private static volatile Method glfwGetMouseButton = null;
    private static volatile Method glfwGetWindowAttrib = null;
    private static volatile Method glfwGetCursorPos = null;
    private static volatile Method glfwSetCursorPos = null;
    private static volatile Method glfwGetWindowSize = null;

    private static volatile boolean windowHandleResolved = false;
    private static volatile Method cachedWindowHandleMethod = null;

    private static final Set<String> LOGGED_REFLECTION_MISSES = ConcurrentHashMap.newKeySet();

    private static final ThreadLocal<FloatBuffer> TL_X = ThreadLocal.withInitial(
            () -> ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asFloatBuffer());
    private static final ThreadLocal<FloatBuffer> TL_Y = ThreadLocal.withInitial(
            () -> ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asFloatBuffer());
    private static final ThreadLocal<IntBuffer> TL_W = ThreadLocal.withInitial(
            () -> ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer());
    private static final ThreadLocal<IntBuffer> TL_H = ThreadLocal.withInitial(
            () -> ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer());

    private ManualInputGuard() {}

    private static void logReflectionMissOnce(String key, String message, Object... args) {
        if (LOGGED_REFLECTION_MISSES.add(key)) {
            SleekClient.LOGGER.warn("[ManualInputGuard] " + message, args);
        }
    }

    public static void reset() {
        expectedLookValid = false;
        externalLookAccumDeg = 0f;
        lastExternalLookDeltaMs = 0L;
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
     * Advances expected look ONLY by the bot's own applied rotation delta so any concurrent
     * physical mouse movement by the user remains visible to {@link #detectManualTakeover}.
     */
    public static void advanceExpectedLook(LocalPlayer player, float deltaYaw, float deltaPitch) {
        if (player == null) {
            expectedLookValid = false;
            return;
        }
        if (!expectedLookValid) {
            syncExpectedLook(player);
            return;
        }
        expectedYaw = Mth.wrapDegrees(expectedYaw + deltaYaw);
        expectedPitch = Mth.clamp(expectedPitch + deltaPitch, -90.0f, 90.0f);
    }

    /**
     * Suppresses physical-mouse drift checks briefly (e.g., on world join, resume, or teleport)
     * so server rotation syncs never false-trigger manual takeover.
     */
    public static void suppressMouseCheckMs(long durationMs) {
        suppressMouseUntilMs = Math.max(suppressMouseUntilMs, System.currentTimeMillis() + Math.max(0L, durationMs));
        expectedLookValid = false;
        externalLookAccumDeg = 0f;
        lastExternalLookDeltaMs = 0L;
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
            if (now < suppressMouseUntilMs || !expectedLookValid || player.isPassenger()) {
                syncExpectedLook(player);
                externalLookAccumDeg = 0f;
                lastExternalLookDeltaMs = 0L;
            } else {
                if (lastExternalLookDeltaMs > 0L && now - lastExternalLookDeltaMs > 1200L) {
                    externalLookAccumDeg = 0f;
                    lastExternalLookDeltaMs = 0L;
                }
                float dYaw = Math.abs(Mth.wrapDegrees(player.getYRot() - expectedYaw));
                float dPitch = Math.abs(player.getXRot() - expectedPitch);
                float extDelta = (float) Math.hypot(dYaw, dPitch);
                // Ignore tiny sub-degree float/GCD rounding; accumulate real physical hand motion
                if (extDelta > 0.55f) {
                    externalLookAccumDeg += extDelta;
                    lastExternalLookDeltaMs = now;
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
            return isMouseButtonDown(mc, code);
        }
        return false;
    }

    private static boolean isMouseButtonDown(Minecraft mc, int mcButtonCode) {
        ensurePlatformResolved();
        if (sdlGetMouseStateBuf != null) {
            try {
                int buttons = (Integer) sdlGetMouseStateBuf.invoke(null, (FloatBuffer) null, (FloatBuffer) null);
                // MC InputConstants: LEFT=0, RIGHT=1, MIDDLE=2, BTN4=3, BTN5=4
                // SDL3 mouse button mask: LEFT=1<<0, MIDDLE=1<<1, RIGHT=1<<2, X1=1<<3, X2=1<<4
                int mask = switch (mcButtonCode) {
                    case 0 -> 1;
                    case 1 -> 4;
                    case 2 -> 2;
                    default -> (mcButtonCode >= 3 && mcButtonCode < 31) ? (1 << mcButtonCode) : 0;
                };
                if (mask != 0) return (buttons & mask) != 0;
            } catch (Throwable t) {
                logReflectionMissOnce("sdl-mouse-state", "Failed invoking SDL_GetMouseState: {}", t.getMessage());
            }
        }
        if (glfwGetMouseButton != null) {
            long handle = resolveWindowHandle(mc);
            if (handle != 0L) {
                try {
                    return (Integer) glfwGetMouseButton.invoke(null, handle, mcButtonCode) == GLFW_PRESS;
                } catch (Throwable t) {
                    logReflectionMissOnce("glfw-mouse-btn", "Failed invoking glfwGetMouseButton: {}", t.getMessage());
                }
            }
        }
        Object mouseHandler = getMouseHandler(mc);
        if (mouseHandler != null) {
            String methodName = switch (mcButtonCode) {
                case 0 -> "isLeftPressed";
                case 1 -> "isRightPressed";
                case 2 -> "isMiddlePressed";
                default -> null;
            };
            if (methodName != null) {
                try {
                    Method m = mouseHandler.getClass().getMethod(methodName);
                    Object r = m.invoke(mouseHandler);
                    return r instanceof Boolean b && b;
                } catch (NoSuchMethodException ignored) {
                    logReflectionMissOnce("mh-miss:" + methodName, "Missing MouseHandler method {}()", methodName);
                } catch (Throwable t) {
                    logReflectionMissOnce("mh-err:" + methodName, "Failed invoking MouseHandler.{}(): {}", methodName, t.getMessage());
                }
            }
        }
        return false;
    }

    private static Object getMouseHandler(Minecraft mc) {
        if (mc == null) return null;
        try {
            return mc.getClass().getField("mouseHandler").get(mc);
        } catch (Throwable t) {
            logReflectionMissOnce("mc-mouseHandler", "Failed reading Minecraft.mouseHandler: {}", t.getMessage());
            return null;
        }
    }

    public static long resolveGlfwWindowHandle(Minecraft mc) {
        return resolveWindowHandle(mc);
    }

    public static long resolveWindowHandle(Minecraft mc) {
        ensurePlatformResolved();
        if (mc != null) {
            try {
                Method getWin = mc.getClass().getMethod("getWindow");
                Object win = getWin.invoke(mc);
                if (win != null) {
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
                        long h = (Long) cachedWindowHandleMethod.invoke(win);
                        if (h != 0L) return h;
                    }
                }
            } catch (Throwable t) {
                logReflectionMissOnce("win-handle", "Failed resolving window handle via Minecraft.getWindow(): {}", t.getMessage());
            }
        }
        if (sdlGetKeyboardFocus != null) {
            try {
                long focus = (Long) sdlGetKeyboardFocus.invoke(null);
                if (focus != 0L) return focus;
            } catch (Throwable t) {
                logReflectionMissOnce("sdl-kbd-focus", "Failed invoking SDL_GetKeyboardFocus: {}", t.getMessage());
            }
        }
        if (glfwGetCurrentContext != null) {
            try {
                long ctx = (Long) glfwGetCurrentContext.invoke(null);
                if (ctx != 0L) return ctx;
            } catch (Throwable t) {
                logReflectionMissOnce("glfw-ctx", "Failed invoking glfwGetCurrentContext: {}", t.getMessage());
            }
        }
        return 0L;
    }

    public static boolean isWindowFocused(Minecraft mc, long handle) {
        ensurePlatformResolved();
        if (handle != 0L && sdlGetWindowFlags != null) {
            try {
                long flags = ((Number) sdlGetWindowFlags.invoke(null, handle)).longValue();
                return (flags & SDL_WINDOW_INPUT_FOCUS) != 0L;
            } catch (Throwable t) {
                logReflectionMissOnce("sdl-win-flags", "Failed invoking SDL_GetWindowFlags: {}", t.getMessage());
            }
        }
        if (handle != 0L && glfwGetWindowAttrib != null) {
            try {
                return (Integer) glfwGetWindowAttrib.invoke(null, handle, GLFW_FOCUSED) == GLFW_TRUE;
            } catch (Throwable t) {
                logReflectionMissOnce("glfw-win-attrib", "Failed invoking glfwGetWindowAttrib: {}", t.getMessage());
            }
        }
        if (mc != null) {
            try {
                Method m = mc.getClass().getMethod("isWindowActive");
                Object r = m.invoke(mc);
                if (r instanceof Boolean b) return b;
            } catch (Throwable t) {
                logReflectionMissOnce("mc-win-active", "Failed invoking Minecraft.isWindowActive(): {}", t.getMessage());
            }
        }
        return false;
    }

    public static double[] getCursorPos(Minecraft mc, long handle) {
        ensurePlatformResolved();
        if (sdlGetMouseStateBuf != null) {
            try {
                FloatBuffer xb = TL_X.get();
                FloatBuffer yb = TL_Y.get();
                xb.clear();
                yb.clear();
                sdlGetMouseStateBuf.invoke(null, xb, yb);
                return new double[]{xb.get(0), yb.get(0)};
            } catch (Throwable t) {
                logReflectionMissOnce("sdl-cursor-pos", "Failed reading cursor via SDL_GetMouseState: {}", t.getMessage());
            }
        }
        if (handle != 0L && glfwGetCursorPos != null) {
            try {
                double[] xs = new double[1];
                double[] ys = new double[1];
                glfwGetCursorPos.invoke(null, handle, xs, ys);
                return new double[]{xs[0], ys[0]};
            } catch (Throwable t) {
                logReflectionMissOnce("glfw-cursor-pos", "Failed reading cursor via glfwGetCursorPos: {}", t.getMessage());
            }
        }
        Object mouseHandler = getMouseHandler(mc);
        if (mouseHandler != null) {
            try {
                double x = ((Number) mouseHandler.getClass().getMethod("xpos").invoke(mouseHandler)).doubleValue();
                double y = ((Number) mouseHandler.getClass().getMethod("ypos").invoke(mouseHandler)).doubleValue();
                return new double[]{x, y};
            } catch (Throwable t) {
                logReflectionMissOnce("mh-cursor-pos", "Failed reading MouseHandler.xpos/ypos: {}", t.getMessage());
            }
        }
        return null;
    }

    public static int[] getWindowSize(Minecraft mc, long handle) {
        ensurePlatformResolved();
        if (handle != 0L && sdlGetWindowSizeBuf != null) {
            try {
                IntBuffer wb = TL_W.get();
                IntBuffer hb = TL_H.get();
                wb.clear();
                hb.clear();
                sdlGetWindowSizeBuf.invoke(null, handle, wb, hb);
                int w = wb.get(0);
                int h = hb.get(0);
                if (w > 0 && h > 0) return new int[]{w, h};
            } catch (Throwable t) {
                logReflectionMissOnce("sdl-win-size-buf", "Failed invoking SDL_GetWindowSize (Buffer): {}", t.getMessage());
            }
        }
        if (handle != 0L && sdlGetWindowSizeArr != null) {
            try {
                int[] w = new int[1];
                int[] h = new int[1];
                sdlGetWindowSizeArr.invoke(null, handle, w, h);
                if (w[0] > 0 && h[0] > 0) return new int[]{w[0], h[0]};
            } catch (Throwable t) {
                logReflectionMissOnce("sdl-win-size-arr", "Failed invoking SDL_GetWindowSize (array): {}", t.getMessage());
            }
        }
        if (handle != 0L && glfwGetWindowSize != null) {
            try {
                int[] w = new int[1];
                int[] h = new int[1];
                glfwGetWindowSize.invoke(null, handle, w, h);
                if (w[0] > 0 && h[0] > 0) return new int[]{w[0], h[0]};
            } catch (Throwable t) {
                logReflectionMissOnce("glfw-win-size", "Failed invoking glfwGetWindowSize: {}", t.getMessage());
            }
        }
        if (mc != null) {
            try {
                Object win = mc.getClass().getMethod("getWindow").invoke(mc);
                if (win != null) {
                    int w = ((Number) win.getClass().getMethod("getScreenWidth").invoke(win)).intValue();
                    int h = ((Number) win.getClass().getMethod("getScreenHeight").invoke(win)).intValue();
                    if (w > 0 && h > 0) return new int[]{w, h};
                }
            } catch (Throwable t) {
                logReflectionMissOnce("mc-win-size", "Failed reading Window.getScreenWidth/Height: {}", t.getMessage());
            }
        }
        return null;
    }

    public static boolean setCursorPos(Minecraft mc, long handle, double winX, double winY) {
        ensurePlatformResolved();
        if (handle != 0L && sdlWarpMouse != null) {
            try {
                sdlWarpMouse.invoke(null, handle, (float) winX, (float) winY);
                return true;
            } catch (Throwable t) {
                logReflectionMissOnce("sdl-warp-mouse", "Failed invoking SDL_WarpMouseInWindow: {}", t.getMessage());
            }
        }
        if (handle != 0L && glfwSetCursorPos != null) {
            try {
                glfwSetCursorPos.invoke(null, handle, winX, winY);
                return true;
            } catch (Throwable t) {
                logReflectionMissOnce("glfw-set-cursor", "Failed invoking glfwSetCursorPos: {}", t.getMessage());
            }
        }
        return false;
    }

    private static void ensurePlatformResolved() {
        if (platformResolved) return;
        synchronized (ManualInputGuard.class) {
            if (platformResolved) return;
            try {
                Class<?> sdlMouse = Class.forName("org.lwjgl.sdl.SDLMouse");
                sdlGetMouseStateBuf = findMethod(sdlMouse, "SDL_GetMouseState", FloatBuffer.class, FloatBuffer.class);
                sdlWarpMouse = findMethod(sdlMouse, "SDL_WarpMouseInWindow", long.class, float.class, float.class);
            } catch (ClassNotFoundException ignored) {
                // Expected when running on legacy GLFW instead of SDL3
            } catch (Throwable t) {
                logReflectionMissOnce("resolve-sdl-mouse", "Unexpected error resolving org.lwjgl.sdl.SDLMouse: {}", t.getMessage());
            }
            try {
                Class<?> sdlVideo = Class.forName("org.lwjgl.sdl.SDLVideo");
                sdlGetWindowFlags = findMethod(sdlVideo, "SDL_GetWindowFlags", long.class);
                sdlGetWindowSizeBuf = findMethod(sdlVideo, "SDL_GetWindowSize", long.class, IntBuffer.class, IntBuffer.class);
                sdlGetWindowSizeArr = findMethod(sdlVideo, "SDL_GetWindowSize", long.class, int[].class, int[].class);
                sdlGetKeyboardFocus = findMethod(sdlVideo, "SDL_GetKeyboardFocus");
            } catch (ClassNotFoundException ignored) {
                // Expected when running on legacy GLFW instead of SDL3
            } catch (Throwable t) {
                logReflectionMissOnce("resolve-sdl-video", "Unexpected error resolving org.lwjgl.sdl.SDLVideo: {}", t.getMessage());
            }
            try {
                Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW");
                glfwGetCurrentContext = findMethod(glfw, "glfwGetCurrentContext");
                glfwGetMouseButton = findMethod(glfw, "glfwGetMouseButton", long.class, int.class);
                glfwGetWindowAttrib = findMethod(glfw, "glfwGetWindowAttrib", long.class, int.class);
                glfwGetCursorPos = findMethod(glfw, "glfwGetCursorPos", long.class, double[].class, double[].class);
                glfwSetCursorPos = findMethod(glfw, "glfwSetCursorPos", long.class, double.class, double.class);
                glfwGetWindowSize = findMethod(glfw, "glfwGetWindowSize", long.class, int[].class, int[].class);
            } catch (ClassNotFoundException ignored) {
                // Expected when running on SDL3 without legacy GLFW
            } catch (Throwable t) {
                logReflectionMissOnce("resolve-glfw", "Unexpected error resolving org.lwjgl.glfw.GLFW: {}", t.getMessage());
            }
            platformResolved = true;
        }
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>... params) {
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
