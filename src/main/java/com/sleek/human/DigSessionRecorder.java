package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.human.core.LookTrajectoryMath;
import com.sleek.human.core.QuarryPlannerMath;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Temporary, strictly passive gameplay recorder for capturing real human excavation sessions.
 *
 * <p>Lets you mark a temporary excavation cuboid (Pos 1 / Pos 2 / 9x9x4 preset / Use Quarry),
 * renders it in 3D via Gizmos, and writes a compact JSONL trace of:
 * <ul>
 *   <li>High-frequency render-frame mouse deltas ({@code type: "f"}) in degrees and integer counts</li>
 *   <li>20 Hz game-tick state & real physical key/button snapshots ({@code type: "t"})</li>
 *   <li>Block-break events ({@code type: "b"}) with timing, tool, position, and remaining area count</li>
 *   <li>Session metadata ({@code type: "meta"}) and summary stats ({@code type: "summary"})</li>
 * </ul>
 * Output directory: {@code <minecraft>/sleek-recordings/dig-<timestamp>.jsonl}.
 * Zero player input modification, zero packet interception, zero mixins.
 */
public final class DigSessionRecorder {
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_TRACKED_VOLUME = 32_768;
    private static final int MAX_TRACKED_BLOCKS = 20_000;
    private static final DateTimeFormatter FILE_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static final GizmoStyle STYLE_AREA_IDLE = GizmoStyle.strokeAndFill(0xDD22D3EE, 2.0f, 0x1622D3EE);
    private static final GizmoStyle STYLE_AREA_REC = GizmoStyle.strokeAndFill(0xEE34D399, 2.4f, 0x1C34D399);
    private static final GizmoStyle STYLE_CORNER_1 = GizmoStyle.strokeAndFill(0xFF38BDF8, 2.2f, 0x3A38BDF8);
    private static final GizmoStyle STYLE_CORNER_2 = GizmoStyle.strokeAndFill(0xFFF59E0B, 2.2f, 0x3AF59E0B);

    // Temp excavation region
    private static BlockPos pos1 = null;
    private static BlockPos pos2 = null;
    private static ResourceKey<Level> areaDimension = null;

    // Tracked solid blocks inside the temp area (only for volumes <= MAX_TRACKED_VOLUME)
    private static final Set<BlockPos> remainingBlocks = new HashSet<>();
    private static final Map<BlockPos, String> initialBlockIds = new HashMap<>();
    private static boolean exactTrackingActive = false;
    private static int initialBlockCount = 0;
    private static int brokenBlockCount = 0;

    // Recording writer & session metrics
    private static boolean recording = false;
    private static BufferedWriter writer = null;
    private static Path currentFile = null;
    private static String lastSavedFileName = null;
    private static String lastStatusNotice = null;
    private static long startNanos = 0L;
    private static long tickCount = 0L;
    private static long frameSampleCount = 0L;
    private static long lmbHeldTicks = 0L;
    private static long movingTicks = 0L;
    private static long totalFramesObserved = 0L;
    private static long stillFramesObserved = 0L;

    // Previous tick/frame state for deltas & break detection
    private static float prevTickYaw = 0f;
    private static float prevTickPitch = 0f;
    private static float prevFrameYaw = 0f;
    private static float prevFramePitch = 0f;
    private static boolean prevFrameStateInit = false;
    private static boolean prevFrameLmb = false;
    private static int prevFrameKeyMask = 0;
    private static BlockPos prevCrosshairBlock = null;
    private static String prevCrosshairBlockId = null;
    private static int flushCounter = 0;
    private static int areaSweepCursor = 0;
    private static final Set<BlockPos> alreadyCountedBreaks = new HashSet<>();

    private DigSessionRecorder() {}

    // ---------------- Public Area Controls ----------------

    public static BlockPos getPos1() {
        return pos1;
    }

    public static BlockPos getPos2() {
        return pos2;
    }

    public static boolean isRecording() {
        return recording;
    }

    public static boolean hasOverlay() {
        return recording || pos1 != null || pos2 != null;
    }

    public static boolean hasBoundsInCurrentDimension(ClientLevel level) {
        return level != null && pos1 != null && pos2 != null
                && areaDimension != null && areaDimension.equals(level.dimension());
    }

    /**
     * Returns {@code [minX, minY, minZ, maxX, maxY, maxZ]} or {@code null} if unset.
     */
    public static int[] getBounds() {
        if (pos1 == null || pos2 == null) return null;
        return new int[]{
                Math.min(pos1.getX(), pos2.getX()),
                Math.min(pos1.getY(), pos2.getY()),
                Math.min(pos1.getZ(), pos2.getZ()),
                Math.max(pos1.getX(), pos2.getX()),
                Math.max(pos1.getY(), pos2.getY()),
                Math.max(pos1.getZ(), pos2.getZ())
        };
    }

    public static void setPos1(BlockPos p, ResourceKey<Level> dim) {
        if (p == null || dim == null) return;
        if (areaDimension != null && !areaDimension.equals(dim)) {
            pos2 = null;
        }
        pos1 = p.immutable();
        areaDimension = dim;
        rescanIfReady();
        notifyOverlay("§b[Rec] Temp area Pos 1: " + pos1.toShortString()
                + (pos2 != null ? " (" + initialBlockCount + " solid)" : ""));
    }

    public static void setPos2(BlockPos p, ResourceKey<Level> dim) {
        if (p == null || dim == null) return;
        if (areaDimension != null && !areaDimension.equals(dim)) {
            pos1 = null;
        }
        pos2 = p.immutable();
        areaDimension = dim;
        rescanIfReady();
        notifyOverlay("§b[Rec] Temp area Pos 2: " + pos2.toShortString()
                + (pos1 != null ? " (" + initialBlockCount + " solid)" : ""));
    }

    private static void rescanIfReady() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null && hasBoundsInCurrentDimension(mc.level)) {
            scanAreaBlocks(mc.level);
        } else {
            resetBlockTracking();
        }
    }

    /**
     * Places a quick temporary excavation pad centered horizontally on the player from feet Y up {@code height - 1}.
     */
    public static void setPresetAroundPlayer(LocalPlayer player, ClientLevel level, int width, int height) {
        if (player == null || level == null) return;
        int w = Math.max(3, Math.min(31, width));
        int h = Math.max(2, Math.min(16, height));
        int half = w / 2;
        BlockPos feet = player.blockPosition();
        pos1 = new BlockPos(feet.getX() - half, feet.getY(), feet.getZ() - half);
        pos2 = new BlockPos(feet.getX() + (w - 1 - half), feet.getY() + h - 1, feet.getZ() + (w - 1 - half));
        areaDimension = level.dimension();
        scanAreaBlocks(level);
        notifyOverlay("§b[Rec] Temp dig area: " + w + "x" + h + "x" + w + " (" + initialBlockCount + " solid blocks)");
    }

    /**
     * Copies the current Quarry Region bounds into the temp recorder area if set.
     */
    public static boolean copyFromQuarry(ClientLevel level) {
        if (level == null || !AutoDigController.hasQuarryInCurrentDimension(level)) return false;
        QuarryPlannerMath.QuarryBounds qb = AutoDigController.getQuarryBoundsObj();
        if (qb == null) return false;
        pos1 = new BlockPos(qb.minX(), qb.minY(), qb.minZ());
        pos2 = new BlockPos(qb.maxX(), qb.maxY(), qb.maxZ());
        areaDimension = level.dimension();
        scanAreaBlocks(level);
        notifyOverlay("§b[Rec] Copied quarry bounds (" + qb.widthX() + "x" + qb.heightY() + "x" + qb.lengthZ() + ")");
        return true;
    }

    /**
     * Copies the active blueprint footprint bounds into the temp recorder area if a schematic is placed.
     */
    public static boolean copyFromBlueprint(ClientLevel level) {
        if (level == null || !BlueprintManager.hasPlacement()) return false;
        BlockPos origin = BlueprintManager.getOrigin();
        int rw = BlueprintManager.getActiveBlueprint().rotatedWidth(BlueprintManager.getRotation());
        int rh = BlueprintManager.getActiveBlueprint().height();
        int rl = BlueprintManager.getActiveBlueprint().rotatedLength(BlueprintManager.getRotation());
        if (origin == null || rw <= 0 || rh <= 0 || rl <= 0) return false;
        pos1 = origin.immutable();
        pos2 = origin.offset(rw - 1, rh - 1, rl - 1);
        areaDimension = level.dimension();
        scanAreaBlocks(level);
        notifyOverlay("§b[Rec] Copied build area (" + rw + "x" + rh + "x" + rl + ")");
        return true;
    }

    public static void clearBounds() {
        if (recording) {
            stopRecording("cleared");
        }
        pos1 = null;
        pos2 = null;
        areaDimension = null;
        resetBlockTracking();
        notifyOverlay("§7[Rec] Cleared temp excavation area");
    }

    public static int getInitialBlockCount() {
        return initialBlockCount;
    }

    public static int getRemainingBlockCount() {
        return exactTrackingActive ? remainingBlocks.size() : Math.max(0, initialBlockCount - brokenBlockCount);
    }

    public static int getBrokenBlockCount() {
        return brokenBlockCount;
    }

    public static long getTickCount() {
        return tickCount;
    }

    public static long getFrameSampleCount() {
        return frameSampleCount;
    }

    public static String getLastSavedFileName() {
        return lastSavedFileName;
    }

    public static String getLastStatusNotice() {
        return lastStatusNotice;
    }

    public static double getElapsedSeconds() {
        if (!recording || startNanos == 0L) return 0.0;
        return Math.max(0.0, (System.nanoTime() - startNanos) / 1_000_000_000.0);
    }

    // ---------------- Recording Lifecycle ----------------

    public static boolean startRecording(Minecraft mc) {
        if (recording) return true;
        if (mc == null || mc.player == null || mc.level == null) {
            lastStatusNotice = "Join a world first";
            return false;
        }
        if (AutoDigController.isRunning() || HumanPlacer.isRunning()) {
            notifyOverlay("§e[Rec] Stop AutoDig / Builder before recording manual play");
            return false;
        }

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;

        // If user hit Record without marking an area yet, drop a sensible 9x4x9 temp pad around them.
        if (!hasBoundsInCurrentDimension(level)) {
            setPresetAroundPlayer(player, level, 9, 4);
        } else {
            scanAreaBlocks(level);
        }

        try {
            Path dir = FabricLoader.getInstance().getGameDir().resolve("sleek-recordings");
            Files.createDirectories(dir);
            String stamp = FILE_TIME_FMT.format(LocalDateTime.now());
            currentFile = dir.resolve("dig-" + stamp + ".jsonl");
            writer = Files.newBufferedWriter(currentFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            lastStatusNotice = "Failed to open recording file";
            SleekClient.LOGGER.warn("[DigRecorder] Failed creating recording file: {}", e.getMessage());
            writer = null;
            currentFile = null;
            return false;
        }

        recording = true;
        startNanos = System.nanoTime();
        tickCount = 0L;
        frameSampleCount = 0L;
        lmbHeldTicks = 0L;
        movingTicks = 0L;
        totalFramesObserved = 0L;
        stillFramesObserved = 0L;
        brokenBlockCount = 0;
        flushCounter = 0;
        areaSweepCursor = 0;
        alreadyCountedBreaks.clear();

        prevTickYaw = player.getYRot();
        prevTickPitch = player.getXRot();
        prevFrameYaw = prevTickYaw;
        prevFramePitch = prevTickPitch;
        prevFrameStateInit = true;
        prevFrameLmb = isKeyOrMouseDown(mc, mc.options.keyAttack);
        prevFrameKeyMask = computeKeyMask(mc);
        prevCrosshairBlock = null;
        prevCrosshairBlockId = null;

        int[] b = getBounds();
        double sens = mc.options != null ? mc.options.sensitivity().get() : 0.5;
        double degPerCount = LookTrajectoryMath.vanillaSensitivityFactor(sens) * 0.15;
        String dimId = level.dimension().identifier().toString();
        String boundsJson = b != null
                ? String.format(Locale.ROOT, "[%d,%d,%d,%d,%d,%d]", b[0], b[1], b[2], b[3], b[4], b[5])
                : "null";
        String sizeJson = b != null
                ? String.format(Locale.ROOT, "[%d,%d,%d]", b[3] - b[0] + 1, b[4] - b[1] + 1, b[5] - b[2] + 1)
                : "null";
        String meta = String.format(Locale.ROOT,
                "{\"type\":\"meta\",\"schema\":%d,\"startedAt\":\"%s\",\"dim\":\"%s\",\"sens\":%.6f,"
                        + "\"degPerCount\":%.8f,\"creative\":%s,\"bounds\":%s,\"size\":%s,"
                        + "\"exactTrack\":%s,\"initialBlocks\":%d,\"playerStart\":[%.3f,%.3f,%.3f,%.3f,%.3f]}",
                SCHEMA_VERSION,
                Instant.now().toString(),
                escapeJson(dimId),
                sens,
                degPerCount,
                player.hasInfiniteMaterials(),
                boundsJson,
                sizeJson,
                exactTrackingActive,
                initialBlockCount,
                player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
        writeLine(meta);
        flushSafe();

        lastStatusNotice = "Recording to " + currentFile.getFileName();
        notifyOverlay("§a[Rec] Recording started — dig the marked area! (" + initialBlockCount + " blocks)");
        return true;
    }

    public static void stopRecording(String reason) {
        if (!recording && writer == null) return;
        double durSec = getElapsedSeconds();
        int rem = getRemainingBlockCount();
        double bps = durSec > 0.05 ? (brokenBlockCount / durSec) : 0.0;
        double lmbFrac = tickCount > 0 ? (double) lmbHeldTicks / tickCount : 0.0;
        double moveFrac = tickCount > 0 ? (double) movingTicks / tickCount : 0.0;
        double stillFrac = totalFramesObserved > 0 ? (double) stillFramesObserved / totalFramesObserved : 0.0;

        String summary = String.format(Locale.ROOT,
                "{\"type\":\"summary\",\"reason\":\"%s\",\"durationSec\":%.3f,\"ticks\":%d,"
                        + "\"frameSamples\":%d,\"framesTotal\":%d,\"blocksBroken\":%d,\"remaining\":%d,"
                        + "\"avgBps\":%.3f,\"lmbFrac\":%.4f,\"moveFrac\":%.4f,\"stillFrameFrac\":%.4f}",
                escapeJson(reason != null ? reason : "manual"),
                durSec,
                tickCount,
                frameSampleCount,
                totalFramesObserved,
                brokenBlockCount,
                rem,
                bps,
                lmbFrac,
                moveFrac,
                stillFrac);
        writeLine(summary);
        flushSafe();

        Path saved = currentFile;
        try {
            if (writer != null) {
                writer.close();
            }
        } catch (IOException ignored) {
        }
        writer = null;
        recording = false;
        prevFrameStateInit = false;
        if (saved != null) {
            lastSavedFileName = saved.getFileName().toString();
            lastStatusNotice = "Saved " + lastSavedFileName + " (" + brokenBlockCount + " blk)";
            notifyOverlay("§a[Rec] Saved sleek-recordings/" + lastSavedFileName
                    + " (" + brokenBlockCount + " blocks, " + String.format(Locale.ROOT, "%.1fs", durSec) + ")");
            SleekClient.LOGGER.info("[DigRecorder] Saved {} ({} blocks, {} ticks, {} frames)",
                    saved.toAbsolutePath(), brokenBlockCount, tickCount, frameSampleCount);
        }
    }

    public static void stopAndResetOnWorldLeave(Minecraft mc) {
        if (recording) {
            stopRecording("world_leave");
        }
        prevFrameStateInit = false;
        prevCrosshairBlock = null;
        prevCrosshairBlockId = null;
    }

    // ---------------- Passive Sampling Hooks ----------------

    /**
     * Called every render frame from {@code LevelRenderEvents.START_MAIN}.
     * Logs a compact frame event only when rotation or button/key state changes.
     */
    public static void onRenderFrame(Minecraft mc) {
        if (!recording || mc == null || mc.player == null || mc.isPaused() || mc.gui.screen() != null) {
            return;
        }
        LocalPlayer player = mc.player;
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        if (!prevFrameStateInit) {
            prevFrameYaw = yaw;
            prevFramePitch = pitch;
            prevFrameLmb = isKeyOrMouseDown(mc, mc.options.keyAttack);
            prevFrameKeyMask = computeKeyMask(mc);
            prevFrameStateInit = true;
            return;
        }

        float dYaw = Mth.wrapDegrees(yaw - prevFrameYaw);
        float dPitch = pitch - prevFramePitch;
        boolean lmb = isKeyOrMouseDown(mc, mc.options.keyAttack);
        int keyMask = computeKeyMask(mc);
        boolean rotChanged = Math.abs(dYaw) > 1.0e-4f || Math.abs(dPitch) > 1.0e-4f;
        boolean inputChanged = lmb != prevFrameLmb || keyMask != prevFrameKeyMask;

        totalFramesObserved++;
        if (!rotChanged) {
            stillFramesObserved++;
        }

        if (rotChanged || inputChanged) {
            double sens = mc.options != null ? mc.options.sensitivity().get() : 0.5;
            double degPerCount = Math.max(1.0e-7, LookTrajectoryMath.vanillaSensitivityFactor(sens) * 0.15);
            long cx = Math.round(dYaw / degPerCount);
            long cy = Math.round(dPitch / degPerCount);
            double ms = (System.nanoTime() - startNanos) / 1_000_000.0;
            String line = String.format(Locale.ROOT,
                    "{\"type\":\"f\",\"t\":%d,\"ms\":%.2f,\"dy\":%.4f,\"dp\":%.4f,\"cx\":%d,\"cy\":%d,\"lmb\":%d,\"k\":%d}",
                    tickCount, ms, dYaw, dPitch, cx, cy, lmb ? 1 : 0, keyMask);
            writeLine(line);
            frameSampleCount++;
        }

        prevFrameYaw = yaw;
        prevFramePitch = pitch;
        prevFrameLmb = lmb;
        prevFrameKeyMask = keyMask;
    }

    /**
     * Called once per game tick from {@code ClientTickEvents.START_CLIENT_TICK}.
     */
    public static void tick(Minecraft mc) {
        if (!recording) return;
        if (mc == null || mc.player == null || mc.level == null) {
            stopRecording("disconnected");
            return;
        }
        if (mc.isPaused()) return;
        if (areaDimension != null && !areaDimension.equals(mc.level.dimension())) {
            stopRecording("dimension_changed");
            return;
        }

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        tickCount++;
        double ms = (System.nanoTime() - startNanos) / 1_000_000.0;

        float yaw = player.getYRot();
        float pitch = player.getXRot();
        float dYaw = Mth.wrapDegrees(yaw - prevTickYaw);
        float dPitch = pitch - prevTickPitch;
        prevTickYaw = yaw;
        prevTickPitch = pitch;

        boolean guiOpen = mc.gui.screen() != null;
        boolean w = !guiOpen && isKeyOrMouseDown(mc, mc.options.keyUp);
        boolean a = !guiOpen && isKeyOrMouseDown(mc, mc.options.keyLeft);
        boolean s = !guiOpen && isKeyOrMouseDown(mc, mc.options.keyDown);
        boolean d = !guiOpen && isKeyOrMouseDown(mc, mc.options.keyRight);
        boolean jump = !guiOpen && isKeyOrMouseDown(mc, mc.options.keyJump);
        boolean sneak = !guiOpen && (isKeyOrMouseDown(mc, mc.options.keyShift) || player.isShiftKeyDown());
        boolean sprint = !guiOpen && (isKeyOrMouseDown(mc, mc.options.keySprint) || player.isSprinting());
        boolean lmb = !guiOpen && isKeyOrMouseDown(mc, mc.options.keyAttack);
        boolean rmb = !guiOpen && isKeyOrMouseDown(mc, mc.options.keyUse);

        if (lmb) lmbHeldTicks++;
        if (w || a || s || d) movingTicks++;

        int slot = player.getInventory().getSelectedSlot();
        ItemStack held = player.getInventory().getItem(slot);
        String itemId = held.isEmpty() ? "empty" : BuiltInRegistries.ITEM.getKey(held.getItem()).getPath();

        // Detect block breaks cleanly (previous crosshair block + 3x3 neighborhood + gradual area sweep)
        detectBreaks(level, player, ms, slot, itemId, lmb);

        // Live crosshair snapshot
        String hitJson = "\"none\"";
        BlockPos liveBlockPos = null;
        String liveBlockId = null;
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos bp = bhr.getBlockPos();
            BlockState st = level.getBlockState(bp);
            String blkId = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
            Direction face = bhr.getDirection();
            Vec3 loc = bhr.getLocation();
            float prog = st.getDestroyProgress(player, level, bp);
            boolean inside = isInsideArea(bp);
            hitJson = String.format(Locale.ROOT,
                    "[%d,%d,%d,\"%s\",%.3f,%.3f,%.3f,\"%s\",%.4f,%d]",
                    bp.getX(), bp.getY(), bp.getZ(),
                    face != null ? face.name() : "UP",
                    loc.x, loc.y, loc.z,
                    escapeJson(blkId),
                    prog,
                    inside ? 1 : 0);
            if (!isClearBlock(level, bp, st)) {
                liveBlockPos = bp.immutable();
                liveBlockId = blkId;
            }
        } else if (mc.hitResult != null && mc.hitResult.getType() != HitResult.Type.MISS) {
            hitJson = "\"ent\"";
        }
        prevCrosshairBlock = liveBlockPos;
        prevCrosshairBlockId = liveBlockId;

        Vec3 vel = player.getDeltaMovement();
        int rem = getRemainingBlockCount();
        int keyBits = (w ? 1 : 0) | (a ? 2 : 0) | (s ? 4 : 0) | (d ? 8 : 0)
                | (jump ? 16 : 0) | (sneak ? 32 : 0) | (sprint ? 64 : 0)
                | (lmb ? 128 : 0) | (rmb ? 256 : 0);

        String tickLine = String.format(Locale.ROOT,
                "{\"type\":\"t\",\"t\":%d,\"ms\":%.2f,\"pos\":[%.3f,%.3f,%.3f],\"vel\":[%.4f,%.4f,%.4f],"
                        + "\"yaw\":%.3f,\"pitch\":%.3f,\"dy\":%.3f,\"dp\":%.3f,"
                        + "\"g\":%d,\"wtr\":%d,\"gui\":%d,\"k\":%d,\"slot\":%d,\"item\":\"%s\","
                        + "\"hit\":%s,\"rem\":%d}",
                tickCount, ms,
                player.getX(), player.getY(), player.getZ(),
                vel.x, vel.y, vel.z,
                yaw, pitch, dYaw, dPitch,
                player.onGround() ? 1 : 0,
                player.isInWater() ? 1 : 0,
                guiOpen ? 1 : 0,
                keyBits,
                slot,
                escapeJson(itemId),
                hitJson,
                rem);
        writeLine(tickLine);

        if (++flushCounter >= 20) {
            flushCounter = 0;
            flushSafe();
        }

        // Auto-stop once the entire marked excavation area is cleared
        if (exactTrackingActive && initialBlockCount > 0 && remainingBlocks.isEmpty()) {
            stopRecording("area_cleared");
        }
    }

    // ---------------- 3D Boundary Rendering ----------------

    public static void emitGizmos(ClientLevel level) {
        if (level == null || !hasOverlay()) return;
        if (areaDimension != null && !areaDimension.equals(level.dimension())) return;

        if (pos1 != null) {
            Gizmos.cuboid(pos1, 0.03f, STYLE_CORNER_1);
        }
        if (pos2 != null) {
            Gizmos.cuboid(pos2, 0.03f, STYLE_CORNER_2);
        }
        int[] b = getBounds();
        if (b != null) {
            AABB box = new AABB(b[0], b[1], b[2], b[3] + 1, b[4] + 1, b[5] + 1);
            if (recording) {
                float pulse = 0.5f + 0.5f * (float) Math.sin(System.nanoTime() / 220_000_000.0);
                int stroke = ((int) ((0.65f + 0.30f * pulse) * 255) << 24) | 0x34D399;
                int fill = ((int) ((0.06f + 0.06f * pulse) * 255) << 24) | 0x34D399;
                Gizmos.cuboid(box, GizmoStyle.strokeAndFill(stroke, 2.4f, fill));
            } else {
                Gizmos.cuboid(box, STYLE_AREA_IDLE);
            }
        }
    }

    // ---------------- Internal Helpers ----------------

    private static void detectBreaks(ClientLevel level, LocalPlayer player, double ms,
                                     int slot, String itemId, boolean lmb) {
        // 1. Check previous crosshair block (fast path for 1x1 & instamine)
        if (prevCrosshairBlock != null && level.isLoaded(prevCrosshairBlock)) {
            BlockState st = level.getBlockState(prevCrosshairBlock);
            if (isClearBlock(level, prevCrosshairBlock, st)) {
                recordBreakEvent(prevCrosshairBlock, prevCrosshairBlockId, ms, slot, itemId, lmb, player);
            }
        }

        // 2. Check 3x3x3 cube around previous crosshair block (catches 3x3 pickaxes & fast sweeps)
        if (exactTrackingActive && prevCrosshairBlock != null) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos adj = prevCrosshairBlock.offset(dx, dy, dz);
                        if (remainingBlocks.contains(adj) && level.isLoaded(adj)) {
                            BlockState st = level.getBlockState(adj);
                            if (isClearBlock(level, adj, st)) {
                                String oldId = initialBlockIds.getOrDefault(adj, "unknown");
                                recordBreakEvent(adj, oldId, ms, slot, itemId, lmb, player);
                            }
                        }
                    }
                }
            }
        }

        // 3. Lightweight incremental sweep over remainingBlocks so even gravity blocks or missed ticks sync accurately
        if (exactTrackingActive && !remainingBlocks.isEmpty()) {
            int budget = Math.min(96, remainingBlocks.size());
            int checked = 0;
            Iterator<BlockPos> it = remainingBlocks.iterator();
            int skip = areaSweepCursor % Math.max(1, remainingBlocks.size());
            for (int i = 0; i < skip && it.hasNext(); i++) {
                it.next();
            }
            while (checked < budget && it.hasNext()) {
                BlockPos bp = it.next();
                checked++;
                if (!level.isLoaded(bp)) continue;
                BlockState st = level.getBlockState(bp);
                if (isClearBlock(level, bp, st)) {
                    it.remove();
                    String oldId = initialBlockIds.getOrDefault(bp, "unknown");
                    if (alreadyCountedBreaks.add(bp)) {
                        brokenBlockCount++;
                        writeBreakLine(bp, oldId, true, ms, slot, itemId, lmb, player);
                    }
                }
            }
            areaSweepCursor = (areaSweepCursor + checked) % Math.max(1, remainingBlocks.size());
        }
    }

    private static void recordBreakEvent(BlockPos pos, String blockId, double ms,
                                         int slot, String itemId, boolean lmb, LocalPlayer player) {
        BlockPos imm = pos.immutable();
        boolean inArea = isInsideArea(imm);
        if (inArea && exactTrackingActive) {
            remainingBlocks.remove(imm);
        }
        if (!alreadyCountedBreaks.add(imm)) return;
        brokenBlockCount++;
        writeBreakLine(imm, blockId != null ? blockId : "unknown", inArea, ms, slot, itemId, lmb, player);
    }

    private static void writeBreakLine(BlockPos pos, String blockId, boolean inArea, double ms,
                                       int slot, String itemId, boolean lmb, LocalPlayer player) {
        String line = String.format(Locale.ROOT,
                "{\"type\":\"b\",\"t\":%d,\"ms\":%.2f,\"pos\":[%d,%d,%d],\"block\":\"%s\",\"inArea\":%d,"
                        + "\"slot\":%d,\"item\":\"%s\",\"lmb\":%d,\"pPos\":[%.3f,%.3f,%.3f],"
                        + "\"yaw\":%.3f,\"pitch\":%.3f,\"broken\":%d,\"rem\":%d}",
                tickCount, ms,
                pos.getX(), pos.getY(), pos.getZ(),
                escapeJson(blockId),
                inArea ? 1 : 0,
                slot,
                escapeJson(itemId),
                lmb ? 1 : 0,
                player.getX(), player.getY(), player.getZ(),
                player.getYRot(), player.getXRot(),
                brokenBlockCount,
                getRemainingBlockCount());
        writeLine(line);
    }

    private static void scanAreaBlocks(ClientLevel level) {
        resetBlockTracking();
        int[] b = getBounds();
        if (level == null || b == null) return;
        long vol = (long) (b[3] - b[0] + 1) * (b[4] - b[1] + 1) * (b[5] - b[2] + 1);
        if (vol > MAX_TRACKED_VOLUME) {
            exactTrackingActive = false;
            initialBlockCount = 0;
            return;
        }
        exactTrackingActive = true;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int y = b[1]; y <= b[4]; y++) {
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    mp.set(x, y, z);
                    if (!level.isLoaded(mp)) continue;
                    BlockState st = level.getBlockState(mp);
                    if (isClearBlock(level, mp, st)) continue;
                    BlockPos imm = mp.immutable();
                    remainingBlocks.add(imm);
                    if (initialBlockIds.size() < MAX_TRACKED_BLOCKS) {
                        initialBlockIds.put(imm, BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath());
                    }
                }
            }
        }
        initialBlockCount = remainingBlocks.size();
    }

    private static void resetBlockTracking() {
        remainingBlocks.clear();
        initialBlockIds.clear();
        alreadyCountedBreaks.clear();
        exactTrackingActive = false;
        initialBlockCount = 0;
        brokenBlockCount = 0;
    }

    private static boolean isInsideArea(BlockPos p) {
        int[] b = getBounds();
        if (b == null || p == null) return false;
        return p.getX() >= b[0] && p.getX() <= b[3]
                && p.getY() >= b[1] && p.getY() <= b[4]
                && p.getZ() >= b[2] && p.getZ() <= b[5];
    }

    private static boolean isClearBlock(ClientLevel level, BlockPos pos, BlockState state) {
        return state == null || state.isAir() || state.canBeReplaced()
                || state.getCollisionShape(level, pos).isEmpty();
    }

    private static int computeKeyMask(Minecraft mc) {
        if (mc == null || mc.options == null) return 0;
        int m = 0;
        if (isKeyOrMouseDown(mc, mc.options.keyUp)) m |= 1;
        if (isKeyOrMouseDown(mc, mc.options.keyLeft)) m |= 2;
        if (isKeyOrMouseDown(mc, mc.options.keyDown)) m |= 4;
        if (isKeyOrMouseDown(mc, mc.options.keyRight)) m |= 8;
        if (isKeyOrMouseDown(mc, mc.options.keyJump)) m |= 16;
        if (isKeyOrMouseDown(mc, mc.options.keyShift)) m |= 32;
        if (isKeyOrMouseDown(mc, mc.options.keySprint)) m |= 64;
        return m;
    }

    private static boolean isKeyOrMouseDown(Minecraft mc, net.minecraft.client.KeyMapping mapping) {
        return ManualInputGuard.isPhysicalKeyOrButtonDown(mc, mapping);
    }

    private static void writeLine(String line) {
        if (writer == null) return;
        try {
            writer.write(line);
            writer.newLine();
        } catch (IOException e) {
            SleekClient.LOGGER.warn("[DigRecorder] Write failed: {}", e.getMessage());
        }
    }

    private static void flushSafe() {
        if (writer == null) return;
        try {
            writer.flush();
        } catch (IOException ignored) {
        }
    }

    private static void notifyOverlay(String msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui != null && mc.gui.hud != null) {
            mc.gui.hud.setOverlayMessage(Component.literal(msg), false);
        }
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
