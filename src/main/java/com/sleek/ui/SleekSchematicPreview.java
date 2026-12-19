package com.sleek.ui;

import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintLibrary;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.BlueprintParser;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.MapColor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * High-FPS 3D Minecraft schematic previewer using an orthographic software Z-buffer,
 * authentic 16x16 ResourceManager block & item textures, accurate sub-block geometry
 * (slabs, stairs, redstone dust, repeaters, comparators, torches, hoppers, chests,
 * piston heads, trapdoors, doors, fences, buttons, levers), per-face Minecraft corner
 * ambient occlusion, 3D schematic entity rendering, and 2D greedy rectangle coalescing.
 */
public final class SleekSchematicPreview {

    @FunctionalInterface
    public interface ClickRegistrar {
        void add(String key, int x, int y, int w, int h, Runnable action);
    }

    private static final int FACE_X_POS = 1 << 0;
    private static final int FACE_X_NEG = 1 << 1;
    private static final int FACE_Y_POS = 1 << 2;
    private static final int FACE_Y_NEG = 1 << 3;
    private static final int FACE_Z_POS = 1 << 4;
    private static final int FACE_Z_NEG = 1 << 5;
    private static final int FACE_ALL   = 0x3F;

    // 4-bit AO edge masks per face packed into 24 bits:
    // Bit layout per face (4 bits): bit0 = negU edge, bit1 = posU edge, bit2 = negV edge, bit3 = posV edge
    private static final int AO_SHIFT_Y_POS = 0;
    private static final int AO_SHIFT_Y_NEG = 4;
    private static final int AO_SHIFT_X_POS = 8;
    private static final int AO_SHIFT_X_NEG = 12;
    private static final int AO_SHIFT_Z_POS = 16;
    private static final int AO_SHIFT_Z_NEG = 20;

    private static final class SubBox {
        final float cx, cy, cz;
        final float hx, hy, hz;
        final int colTop, colSide, colFront;
        final SleekTextureSampler.BlockTexPack texPack; // optional block texture pack
        final int[] frontTex;                           // optional single face texture (e.g., item frame item)
        final byte facing;                              // 0=N,1=S,2=W,3=E,4=U,5=D,-1=default
        final byte faceMask;
        final boolean skipOutline;                      // true for thin redstone/torches so outlines never blacken them

        SubBox(float cx, float cy, float cz, float hx, float hy, float hz,
               int colTop, int colSide, int colFront,
               SleekTextureSampler.BlockTexPack texPack, int[] frontTex,
               byte facing, int faceMask, boolean skipOutline) {
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
            this.hx = hx;
            this.hy = hy;
            this.hz = hz;
            this.colTop = colTop;
            this.colSide = colSide;
            this.colFront = colFront;
            this.texPack = texPack;
            this.frontTex = frontTex;
            this.facing = facing;
            this.faceMask = (byte) faceMask;
            this.skipOutline = skipOutline;
        }
    }

    private static final class CachedMesh {
        final String name;
        final int width, height, length;
        final int totalBlocks;
        final int entityCount;
        final float maxDim;
        final float voxelSize;

        final int opaqueCount;
        final float[] opX, opY, opZ;
        final int[] opColYPos, opColYNeg, opColX, opColZ;
        final byte[] opFaceMask;
        final byte[] opFacing;
        final int[] opAoBits;
        final SleekTextureSampler.BlockTexPack[] opTex;

        final int glassCount;
        final float[] glX, glY, glZ;
        final int[] glCol;
        final SleekTextureSampler.BlockTexPack[] glTex;

        final List<SubBox> subBoxes;

        CachedMesh(String name, int width, int height, int length, int totalBlocks, int entityCount, float voxelSize,
                   int opaqueCount, float[] opX, float[] opY, float[] opZ,
                   int[] opColYPos, int[] opColYNeg, int[] opColX, int[] opColZ,
                   byte[] opFaceMask, byte[] opFacing, int[] opAoBits, SleekTextureSampler.BlockTexPack[] opTex,
                   int glassCount, float[] glX, float[] glY, float[] glZ, int[] glCol,
                   SleekTextureSampler.BlockTexPack[] glTex, List<SubBox> subBoxes) {
            this.name = name;
            this.width = width;
            this.height = height;
            this.length = length;
            this.totalBlocks = totalBlocks;
            this.entityCount = entityCount;
            this.voxelSize = voxelSize;
            this.maxDim = Math.max(1f, (float) Math.sqrt(width * width + height * height + length * length));
            this.opaqueCount = opaqueCount;
            this.opX = opX;
            this.opY = opY;
            this.opZ = opZ;
            this.opColYPos = opColYPos;
            this.opColYNeg = opColYNeg;
            this.opColX = opColX;
            this.opColZ = opColZ;
            this.opFaceMask = opFaceMask;
            this.opFacing = opFacing;
            this.opAoBits = opAoBits;
            this.opTex = opTex;
            this.glassCount = glassCount;
            this.glX = glX;
            this.glY = glY;
            this.glZ = glZ;
            this.glCol = glCol;
            this.glTex = glTex;
            this.subBoxes = subBoxes;
        }
    }

    private static final int MAX_CACHED_FILE_MESHES = 10;
    private static final Map<Path, CachedMesh> fileMeshCache = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedDeque<Path> fileMeshOrder = new ConcurrentLinkedDeque<>();
    private static final Map<Path, CompletableFuture<CachedMesh>> pendingLoads = new ConcurrentHashMap<>();
    private static final Map<Path, String> loadErrors = new ConcurrentHashMap<>();

    private static Blueprint lastActiveBpRef = null;
    private static CachedMesh activeBpMesh = null;

    private static Path selectedPreviewPath = null;
    private static boolean preferSelectedFile = false;

    private static float yawDeg = 38.0f;
    private static float targetYawDeg = 38.0f;
    private static float pitchDeg = 26.0f;
    private static float targetPitchDeg = 26.0f;
    private static float zoom = 1.0f;
    private static float targetZoom = 1.0f;

    // Reusable rasterizer buffers (zero per-frame allocations)
    private static int bufW = 0, bufH = 0;
    private static int[] colorBuf = new int[0];
    private static float[] depthBuf = new float[0];
    private static int[] blockIdBuf = new int[0];
    private static byte[] faceBuf = new byte[0];

    private static int[] rectBuf = new int[8192 * 5];
    private static int rectCount = 0;

    private static int[] glassOrder = new int[0];
    private static float[] glassDepths = new float[0];

    // Cache invalidation key so static frames replay in ~0.05ms
    private static CachedMesh lastRenderedMesh = null;
    private static int lastVpW = -1, lastVpH = -1;
    private static float lastYaw = Float.NaN, lastPitch = Float.NaN, lastZoom = Float.NaN;
    private static int lastRenderedSliceY = Integer.MAX_VALUE;

    // Interactive Studio Controls (MRI Y-Layer Scrubber + Turntable + Reset)
    private static boolean turntableEnabled = false;
    private static int sliceMaxLayer = Integer.MAX_VALUE;
    private static CachedMesh lastSliceMesh = null;
    private static boolean hasScrubber = false;
    private static int scrubX = 0, scrubY = 0, scrubW = 0, scrubH = 0;
    private static int scrubMeshHeight = 1;
    private static boolean draggingScrubber = false;
    private static float spinHoverAnim = 0f;
    private static float resetHoverAnim = 0f;
    private static float scrubHoverAnim = 0f;

    private SleekSchematicPreview() {}

    public static void selectFileForPreview(BlueprintLibrary.BlueprintEntry entry) {
        if (entry == null || entry.path() == null) {
            selectedPreviewPath = null;
            preferSelectedFile = false;
            return;
        }
        selectedPreviewPath = entry.path();
        preferSelectedFile = true;
        zoom = 1.0f;
        targetZoom = 1.0f;
        sliceMaxLayer = Integer.MAX_VALUE;
        lastRenderedMesh = null;
        requestAsyncLoad(entry.path());
    }

    public static void clearSelectedFileOverride() {
        preferSelectedFile = false;
        selectedPreviewPath = null;
        zoom = 1.0f;
        targetZoom = 1.0f;
        sliceMaxLayer = Integer.MAX_VALUE;
        lastRenderedMesh = null;
    }

    public static void dragOrbit(float dx, float dy) {
        turntableEnabled = false;
        targetYawDeg = Mth.wrapDegrees(targetYawDeg - dx * 0.85f);
        targetPitchDeg = Mth.clamp(targetPitchDeg + dy * 0.72f, -68.0f, 75.0f);
    }

    public static void scrollZoom(double scrollDelta) {
        targetZoom = Mth.clamp(targetZoom + (float) scrollDelta * 0.16f, 0.55f, 3.60f);
    }

    public static void resetCamera() {
        turntableEnabled = false;
        targetYawDeg = 38.0f;
        targetPitchDeg = 26.0f;
        targetZoom = 1.0f;
        sliceMaxLayer = Integer.MAX_VALUE;
    }

    public static boolean isHoveringScrubber(double mouseX, double mouseY) {
        return hasScrubber && SleekTheme.isHovered(mouseX, mouseY, scrubX - 3, scrubY - 3, scrubW + 6, scrubH + 6);
    }

    public static boolean tryStartScrubberDrag(double mouseX, double mouseY) {
        if (!isHoveringScrubber(mouseX, mouseY)) return false;
        draggingScrubber = true;
        updateScrubberDrag(mouseY);
        return true;
    }

    public static boolean isDraggingScrubber() {
        return draggingScrubber;
    }

    public static void updateScrubberDrag(double mouseY) {
        if (!draggingScrubber || scrubH <= 2 || scrubMeshHeight <= 1) return;
        float frac = (float) Math.clamp((scrubY + scrubH - mouseY) / (double) scrubH, 0.0, 1.0);
        int layer = 1 + Math.round(frac * (scrubMeshHeight - 1));
        sliceMaxLayer = (layer >= scrubMeshHeight) ? Integer.MAX_VALUE : Math.clamp(layer, 1, scrubMeshHeight);
    }

    public static void stopScrubberDrag() {
        draggingScrubber = false;
    }

    private static void requestAsyncLoad(Path path) {
        if (path == null || fileMeshCache.containsKey(path)) return;
        CompletableFuture<CachedMesh> fut = new CompletableFuture<>();
        if (pendingLoads.putIfAbsent(path, fut) != null) return;
        CompletableFuture.runAsync(() -> {
            try {
                Blueprint bp = BlueprintParser.load(path);
                CachedMesh mesh = buildMesh(bp);
                fileMeshCache.put(path, mesh);
                fileMeshOrder.remove(path);
                fileMeshOrder.addLast(path);
                int evictGuard = fileMeshOrder.size() + 4;
                while (fileMeshCache.size() > MAX_CACHED_FILE_MESHES && evictGuard-- > 0) {
                    Path oldest = fileMeshOrder.pollFirst();
                    if (oldest == null) break;
                    if (oldest.equals(selectedPreviewPath) || oldest.equals(path)) {
                        fileMeshOrder.addLast(oldest);
                        continue;
                    }
                    fileMeshCache.remove(oldest);
                }
                loadErrors.remove(path);
                fut.complete(mesh);
            } catch (Exception e) {
                loadErrors.put(path, e.getMessage() != null ? e.getMessage() : "Failed to parse schematic");
                fut.complete(null);
            } finally {
                pendingLoads.remove(path, fut);
            }
        });
    }

    private static CachedMesh resolveCurrentMesh() {
        if (preferSelectedFile && selectedPreviewPath != null) {
            CachedMesh cached = fileMeshCache.get(selectedPreviewPath);
            if (cached != null) return cached;
            requestAsyncLoad(selectedPreviewPath);
            return null;
        }
        Blueprint active = BlueprintManager.getActiveBlueprint();
        if (active != null) {
            if (active != lastActiveBpRef || activeBpMesh == null) {
                lastActiveBpRef = active;
                activeBpMesh = buildMesh(active);
            }
            return activeBpMesh;
        }
        BlueprintLibrary.BlueprintEntry sel = BlueprintLibrary.getSelected();
        if (sel != null) {
            selectedPreviewPath = sel.path();
            preferSelectedFile = true;
            CachedMesh cached = fileMeshCache.get(sel.path());
            if (cached != null) return cached;
            requestAsyncLoad(sel.path());
        }
        return null;
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, float dt, float alpha) {
        render(g, font, x, y, w, h, mouseX, mouseY, dt, alpha, null);
    }

    public static void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h,
                              int mouseX, int mouseY, float dt, float alpha, ClickRegistrar clicks) {
        hasScrubber = false;
        SleekTheme.fillRounded(g, x, y, w, h, 6, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));
        SleekTheme.drawBorder(g, x, y, w, h, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, alpha));
        SleekTheme.drawSpotlightBorder(g, x, y, w, h, mouseX, mouseY, SleekTheme.ACCENT_CYAN, alpha * 0.85f);

        if (turntableEnabled && !draggingScrubber) {
            targetYawDeg = Mth.wrapDegrees(targetYawDeg + dt * 22.0f);
        }

        float yawDiff = Mth.wrapDegrees(targetYawDeg - yawDeg);
        if (Math.abs(yawDiff) < 0.04f) {
            yawDeg = targetYawDeg;
        } else {
            yawDeg = Mth.wrapDegrees(yawDeg + yawDiff * Math.min(1f, dt * 18f));
        }

        if (Math.abs(targetPitchDeg - pitchDeg) < 0.04f) {
            pitchDeg = targetPitchDeg;
        } else {
            pitchDeg = pitchDeg + (targetPitchDeg - pitchDeg) * Math.min(1f, dt * 18f);
        }

        if (Math.abs(targetZoom - zoom) < 0.002f) {
            zoom = targetZoom;
        } else {
            zoom = SleekTheme.approach(zoom, targetZoom, 16f, dt);
        }

        CachedMesh mesh = resolveCurrentMesh();
        if (mesh != lastSliceMesh) {
            lastSliceMesh = mesh;
            sliceMaxLayer = Integer.MAX_VALUE;
        }

        g.enableScissor(x + 2, y + 2, x + w - 2, y + h - 2);
        SleekTheme.drawGlowDot(g, x + 10, y + 10, 4, SleekTheme.ACCENT_CYAN, System.nanoTime() / 1_000_000_000f, alpha);
        g.text(font, "3D PREVIEW", x + 18, y + 8, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);

        if (mesh == null) {
            String msg;
            String sub = "";
            if (preferSelectedFile && selectedPreviewPath != null && loadErrors.containsKey(selectedPreviewPath)) {
                msg = "Preview unavailable";
                sub = SleekTheme.trimText(font, loadErrors.get(selectedPreviewPath), w - 20);
            } else if (preferSelectedFile && selectedPreviewPath != null && pendingLoads.containsKey(selectedPreviewPath)) {
                msg = "Building 3D model...";
                sub = selectedPreviewPath.getFileName().toString();
            } else {
                msg = "Select a schematic";
                sub = "Click any entry or Test Hut";
            }
            String trimMsg = SleekTheme.trimText(font, msg, w - 16);
            String trimSub = SleekTheme.trimText(font, sub, w - 16);
            g.text(font, trimMsg, x + (w - font.width(trimMsg)) / 2, y + h / 2 - 8,
                    SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha), false);
            if (!trimSub.isEmpty()) {
                g.text(font, trimSub, x + (w - font.width(trimSub)) / 2, y + h / 2 + 5,
                        SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);
            }
        } else {
            renderMeshContent(g, font, mesh, x, y, w, h, mouseX, mouseY, dt, alpha, clicks);
        }
        g.disableScissor();
    }

    private static void renderMeshContent(GuiGraphicsExtractor g, Font font, CachedMesh mesh,
                                          int x, int y, int w, int h, int mouseX, int mouseY,
                                          float dt, float alpha, ClickRegistrar clicks) {
        int effectiveSlice = Math.clamp(sliceMaxLayer, 1, Math.max(1, mesh.height));
        boolean isSliced = effectiveSlice < mesh.height;

        String dimBadge = isSliced
                ? ("Y " + effectiveSlice + "/" + mesh.height)
                : (mesh.width + "x" + mesh.height + "x" + mesh.length);
        int badgeW = font.width(dimBadge) + 8;
        int badgeBg = isSliced ? 0x3838BDF8 : 0x2238BDF8;
        SleekTheme.fillRounded(g, x + w - badgeW - 6, y + 6, badgeW, 11, 3,
                SleekTheme.withAlpha(badgeBg, alpha));
        g.text(font, dimBadge, x + w - badgeW - 2, y + 8, SleekTheme.withAlpha(SleekTheme.ACCENT_CYAN, alpha), false);

        boolean showScrubber = mesh.height > 1 && w >= 120 && h >= 92;
        int scrubGutter = showScrubber ? 15 : 0;

        int vpX = x + 6;
        int vpY = y + 21;
        int vpW = Math.max(24, w - 12 - scrubGutter);
        int vpH = Math.max(24, h - 49);

        // Soft studio backdrop panel so dark blocks & shadows read cleanly
        SleekTheme.fillRounded(g, vpX, vpY, vpW, vpH, 4, SleekTheme.withAlpha(0x52111827, alpha));
        g.fill(vpX + 1, vpY + vpH - 1, vpX + vpW - 1, vpY + vpH, SleekTheme.withAlpha(0x1838BDF8, alpha));

        boolean dirty = mesh != lastRenderedMesh
                || vpW != lastVpW || vpH != lastVpH
                || yawDeg != lastYaw || pitchDeg != lastPitch || zoom != lastZoom
                || effectiveSlice != lastRenderedSliceY;

        if (dirty) {
            rasterizeAndCoalesce(mesh, vpW, vpH, effectiveSlice);
            lastRenderedMesh = mesh;
            lastVpW = vpW;
            lastVpH = vpH;
            lastYaw = yawDeg;
            lastPitch = pitchDeg;
            lastZoom = zoom;
            lastRenderedSliceY = effectiveSlice;
        }

        boolean fullAlpha = alpha >= 0.995f;
        int len = rectCount * 5;
        for (int i = 0; i < len; i += 5) {
            int col = fullAlpha ? rectBuf[i + 4] : SleekTheme.withAlpha(rectBuf[i + 4], alpha);
            g.fill(vpX + rectBuf[i], vpY + rectBuf[i + 1], vpX + rectBuf[i + 2], vpY + rectBuf[i + 3], col);
        }

        // Floating translucent studio mini-toolbar (Spin turntable + Reset camera/slice)
        if (vpW >= 88 && vpH >= 48) {
            int tbH = 14;
            int tbY = vpY + vpH - tbH - 4;
            int spinW = 32;
            int resetW = 36;
            int tbX = vpX + 5;

            boolean spinHov = SleekTheme.isHovered(mouseX, mouseY, tbX, tbY, spinW, tbH);
            spinHoverAnim = SleekTheme.approach(spinHoverAnim, spinHov ? 1f : 0f, 16f, dt);
            int spinBg = turntableEnabled
                    ? SleekTheme.lerpColor(0xA616324A, 0xCC1E4566, spinHoverAnim)
                    : SleekTheme.lerpColor(0x9E0B111C, 0xC6162133, spinHoverAnim);
            int spinRim = turntableEnabled
                    ? SleekTheme.ACCENT_CYAN
                    : SleekTheme.lerpColor(0x36FFFFFF, 0x8838BDF8, spinHoverAnim);
            SleekTheme.fillRounded(g, tbX, tbY, spinW, tbH, 3, SleekTheme.withAlpha(spinBg, alpha));
            SleekTheme.drawBorder(g, tbX, tbY, spinW, tbH, SleekTheme.withAlpha(spinRim, alpha));
            int spinTxtCol = turntableEnabled
                    ? SleekTheme.ACCENT_CYAN
                    : SleekTheme.lerpColor(SleekTheme.TEXT_SECONDARY, SleekTheme.TEXT_PRIMARY, spinHoverAnim);
            g.text(font, "SPIN", tbX + (spinW - font.width("SPIN")) / 2, tbY + 3,
                    SleekTheme.withAlpha(spinTxtCol, alpha), false);

            int resetX = tbX + spinW + 4;
            boolean resetHov = SleekTheme.isHovered(mouseX, mouseY, resetX, tbY, resetW, tbH);
            resetHoverAnim = SleekTheme.approach(resetHoverAnim, resetHov ? 1f : 0f, 16f, dt);
            int resetBg = SleekTheme.lerpColor(0x9E0B111C, 0xC6162133, resetHoverAnim);
            int resetRim = SleekTheme.lerpColor(0x36FFFFFF, 0x8838BDF8, resetHoverAnim);
            SleekTheme.fillRounded(g, resetX, tbY, resetW, tbH, 3, SleekTheme.withAlpha(resetBg, alpha));
            SleekTheme.drawBorder(g, resetX, tbY, resetW, tbH, SleekTheme.withAlpha(resetRim, alpha));
            int resetTxtCol = SleekTheme.lerpColor(SleekTheme.TEXT_SECONDARY, SleekTheme.TEXT_PRIMARY, resetHoverAnim);
            g.text(font, "RESET", resetX + (resetW - font.width("RESET")) / 2, tbY + 3,
                    SleekTheme.withAlpha(resetTxtCol, alpha), false);

            if (clicks != null) {
                clicks.add("prev_spin", tbX, tbY, spinW, tbH, () -> turntableEnabled = !turntableEnabled);
                clicks.add("prev_reset", resetX, tbY, resetW, tbH, SleekSchematicPreview::resetCamera);
            }
        }

        // MRI Floor-by-Floor Vertical Y-Layer Scrubber Rail along right edge
        if (showScrubber) {
            int railW = 10;
            int railX = x + w - railW - 6;
            int railY = vpY + 8;
            int railH = Math.max(24, vpH - 16);
            hasScrubber = true;
            scrubX = railX;
            scrubY = railY;
            scrubW = railW;
            scrubH = railH;
            scrubMeshHeight = mesh.height;

            boolean sHov = isHoveringScrubber(mouseX, mouseY) || draggingScrubber;
            scrubHoverAnim = SleekTheme.approach(scrubHoverAnim, sHov ? 1f : 0f, 16f, dt);

            // Subtle Y label above scrubber
            g.text(font, "Y", railX + 2, vpY, SleekTheme.withAlpha(isSliced ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_MUTED, alpha), false);

            // Track
            int trackX = railX + 3;
            SleekTheme.fillRounded(g, trackX, railY, 4, railH, 2, SleekTheme.withAlpha(SleekTheme.CONTROL_BG, alpha));

            float frac = (mesh.height <= 1) ? 1f : (float) (effectiveSlice - 1) / (mesh.height - 1);
            int fillH = Math.max(4, Math.round(railH * frac));
            int fillTop = railY + railH - fillH;
            int fillCol = isSliced ? SleekTheme.ACCENT_CYAN : SleekTheme.lerpColor(0xAA38BDF8, SleekTheme.ACCENT_CYAN, scrubHoverAnim);
            SleekTheme.fillRounded(g, trackX, fillTop, 4, fillH, 2, SleekTheme.withAlpha(fillCol, alpha));

            // Glowing knob
            int knobSize = (sHov || draggingScrubber) ? 10 : 8;
            int knobX = railX + (railW - knobSize) / 2;
            int knobY = Math.clamp(fillTop - knobSize / 2, railY - 2, railY + railH - knobSize + 2);
            if (scrubHoverAnim > 0.05f || isSliced) {
                int haloA = Math.round((isSliced ? 76f : 56f) * Math.max(scrubHoverAnim, isSliced ? 0.65f : 0f) * alpha);
                SleekTheme.fillRounded(g, knobX - 2, knobY - 2, knobSize + 4, knobSize + 4, (knobSize + 4) / 2,
                        SleekTheme.setAlpha(SleekTheme.ACCENT_CYAN, haloA));
            }
            SleekTheme.fillRounded(g, knobX, knobY, knobSize, knobSize, knobSize / 2,
                    SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha));
        }

        String countLabel = mesh.entityCount > 0
                ? (mesh.totalBlocks + " blk · " + mesh.entityCount + " ent")
                : (mesh.totalBlocks + " blk");
        int countW = font.width(countLabel);
        String nameLabel = SleekTheme.trimText(font, mesh.name, Math.max(36, w - countW - 22));
        g.text(font, nameLabel, x + 8, y + h - 22, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        g.text(font, countLabel, x + w - countW - 8, y + h - 22,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha), false);

        String hintText = isSliced
                ? ("MRI Cutaway: Layer " + effectiveSlice + " of " + mesh.height)
                : (SleekTheme.isHovered(mouseX, mouseY, x, y, w, h)
                ? "Drag to orbit  |  Scroll zoom  |  Y-bar slice"
                : "Click schematic to preview  |  Drag to orbit");
        g.text(font, SleekTheme.trimText(font, hintText, w - 16), x + 8, y + h - 11,
                SleekTheme.withAlpha(isSliced ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_MUTED, alpha * 0.92f), false);
    }

    private static void ensureBuffers(int vpW, int vpH) {
        int needed = vpW * vpH;
        if (colorBuf.length < needed) {
            colorBuf = new int[needed];
            depthBuf = new float[needed];
            blockIdBuf = new int[needed];
            faceBuf = new byte[needed];
        }
        bufW = vpW;
        bufH = vpH;
        Arrays.fill(colorBuf, 0, needed, 0);
        Arrays.fill(depthBuf, 0, needed, -Float.MAX_VALUE);
        Arrays.fill(blockIdBuf, 0, needed, 0);
        Arrays.fill(faceBuf, 0, needed, (byte) 0);
    }

    private static void rasterizeAndCoalesce(CachedMesh mesh, int vpW, int vpH, int effectiveSliceY) {
        ensureBuffers(vpW, vpH);
        boolean isSliced = effectiveSliceY < mesh.height;
        float sliceCutWorldY = effectiveSliceY - mesh.height * 0.5f;

        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);
        double cosY = Math.cos(yawRad);
        double sinY = Math.sin(yawRad);
        double cosP = Math.cos(pitchRad);
        double sinP = Math.sin(pitchRad);

        // Orthogonal rotation columns (world +X, +Y, +Z -> screenX, screenUpY, camDepthTowardViewer)
        float ux = (float) cosY, uy = (float) (-sinY * sinP), uz = (float) (sinY * cosP);
        float vx = 0f,           vy = (float) cosP,           vz = (float) sinP;
        float wx = (float) (-sinY), wy = (float) (-cosY * sinP), wz = (float) (cosY * cosP);

        float scale = (Math.min(vpW - 16, vpH - 14) / Math.max(2.2f, mesh.maxDim * 1.06f)) * zoom;
        float halfW = vpW * 0.5f;
        float halfH = vpH * 0.5f;
        float hPx = 0.50f * mesh.voxelSize * scale;

        boolean sxPos = uz >= 0f;
        boolean syPos = vz >= 0f;
        boolean szPos = wz >= 0f;
        float sxSign = sxPos ? 1f : -1f;
        float sySign = syPos ? 1f : -1f;
        float szSign = szPos ? 1f : -1f;
        int reqXBit = sxPos ? FACE_X_POS : FACE_X_NEG;
        int reqYBit = syPos ? FACE_Y_POS : FACE_Y_NEG;
        int reqZBit = szPos ? FACE_Z_POS : FACE_Z_NEG;

        boolean drawX = Math.abs(uz) > 0.045f;
        boolean drawY = Math.abs(vz) > 0.045f;
        boolean drawZ = Math.abs(wz) > 0.045f;

        // Exact depth slope per pixel (orthographic plane equations)
        float xDzDx = drawX ? -(sxSign * ux) / (sxSign * uz) : 0f;
        float xDzDy = drawX ?  (sxSign * uy) / (sxSign * uz) : 0f;
        float yDzDx = drawY ? -(sySign * vx) / (sySign * vz) : 0f;
        float yDzDy = drawY ?  (sySign * vy) / (sySign * vz) : 0f;
        float zDzDx = drawZ ? -(szSign * wx) / (szSign * wz) : 0f;
        float zDzDy = drawZ ?  (szSign * wy) / (szSign * wz) : 0f;

        // Precompute unit face corners ordered so UV (0,0)=corner0, (1,0)=corner1, (1,1)=corner2, (0,1)=corner3
        float[] fxDx = new float[4], fxDy = new float[4];
        float[] fyDx = new float[4], fyDy = new float[4];
        float[] fzDx = new float[4], fzDy = new float[4];

        // X face: c0=(top,-Z), c1=(top,+Z), c2=(bot,+Z), c3=(bot,-Z)  [U: -Z -> +Z, V: +Y -> -Y]
        int[] xY = {1, 1, -1, -1};
        int[] xZ = {-1, 1, 1, -1};
        for (int c = 0; c < 4; c++) {
            float dx = sxSign, dy = xY[c], dz = xZ[c];
            fxDx[c] = dx * ux + dy * vx + dz * wx;
            fxDy[c] = -(dx * uy + dy * vy + dz * wy);
        }
        // Y face: c0=(-X,-Z), c1=(+X,-Z), c2=(+X,+Z), c3=(-X,+Z)      [U: -X -> +X, V: -Z -> +Z]
        int[] yX = {-1, 1, 1, -1};
        int[] yZ = {-1, -1, 1, 1};
        for (int c = 0; c < 4; c++) {
            float dx = yX[c], dy = sySign, dz = yZ[c];
            fyDx[c] = dx * ux + dy * vx + dz * wx;
            fyDy[c] = -(dx * uy + dy * vy + dz * wy);
        }
        // Z face: c0=(-X,top), c1=(+X,top), c2=(+X,bot), c3=(-X,bot)  [U: -X -> +X, V: +Y -> -Y]
        int[] zX = {-1, 1, 1, -1};
        int[] zY = {1, 1, -1, -1};
        for (int c = 0; c < 4; c++) {
            float dx = zX[c], dy = zY[c], dz = szSign;
            fzDx[c] = dx * ux + dy * vx + dz * wx;
            fzDy[c] = -(dx * uy + dy * vy + dz * wy);
        }

        // Exact 2x2 inverse affine UV partial derivatives per face axis (computed once per frame!)
        float xAx = (fxDx[1] - fxDx[0]) * hPx, xAy = (fxDy[1] - fxDy[0]) * hPx;
        float xBx = (fxDx[3] - fxDx[0]) * hPx, xBy = (fxDy[3] - fxDy[0]) * hPx;
        float xDet = xAx * xBy - xAy * xBx;
        float xDuDx = Math.abs(xDet) > 1e-4f ? ( xBy / xDet) : 0f;
        float xDuDy = Math.abs(xDet) > 1e-4f ? (-xBx / xDet) : 0f;
        float xDvDx = Math.abs(xDet) > 1e-4f ? (-xAy / xDet) : 0f;
        float xDvDy = Math.abs(xDet) > 1e-4f ? ( xAx / xDet) : 0f;

        float yAx = (fyDx[1] - fyDx[0]) * hPx, yAy = (fyDy[1] - fyDy[0]) * hPx;
        float yBx = (fyDx[3] - fyDx[0]) * hPx, yBy = (fyDy[3] - fyDy[0]) * hPx;
        float yDet = yAx * yBy - yAy * yBx;
        float yDuDx = Math.abs(yDet) > 1e-4f ? ( yBy / yDet) : 0f;
        float yDuDy = Math.abs(yDet) > 1e-4f ? (-yBx / yDet) : 0f;
        float yDvDx = Math.abs(yDet) > 1e-4f ? (-yAy / yDet) : 0f;
        float yDvDy = Math.abs(yDet) > 1e-4f ? ( yAx / yDet) : 0f;

        float zAx = (fzDx[1] - fzDx[0]) * hPx, zAy = (fzDy[1] - fzDy[0]) * hPx;
        float zBx = (fzDx[3] - fzDx[0]) * hPx, zBy = (fzDy[3] - fzDy[0]) * hPx;
        float zDet = zAx * zBy - zAy * zBx;
        float zDuDx = Math.abs(zDet) > 1e-4f ? ( zBy / zDet) : 0f;
        float zDuDy = Math.abs(zDet) > 1e-4f ? (-zBx / zDet) : 0f;
        float zDvDx = Math.abs(zDet) > 1e-4f ? (-zAy / zDet) : 0f;
        float zDvDy = Math.abs(zDet) > 1e-4f ? ( zAx / zDet) : 0f;

        float[] pxQuad = new float[4];
        float[] pyQuad = new float[4];
        float xCenterZOff = (sxSign * uz) * hPx;
        float yCenterZOff = (sySign * vz) * hPx;
        float zCenterZOff = (szSign * wz) * hPx;
        float xCenterXOff = (sxSign * ux) * hPx, xCenterYOff = -(sxSign * uy) * hPx;
        float yCenterXOff = (sySign * vx) * hPx, yCenterYOff = -(sySign * vy) * hPx;
        float zCenterXOff = (szSign * wx) * hPx, zCenterYOff = -(szSign * wy) * hPx;

        // 1. Opaque full-block voxel pass (real 16x16 textures + soft Minecraft corner AO!)
        int nOp = mesh.opaqueCount;
        float[] opX = mesh.opX, opY = mesh.opY, opZ = mesh.opZ;
        int[] opColYPos = mesh.opColYPos, opColYNeg = mesh.opColYNeg, opColX = mesh.opColX, opColZ = mesh.opColZ;
        byte[] opMask = mesh.opFaceMask;
        byte[] opFacing = mesh.opFacing;
        int[] opAoBits = mesh.opAoBits;
        SleekTextureSampler.BlockTexPack[] opTex = mesh.opTex;

        boolean fastDotMode = hPx < 1.35f;
        boolean useTextures = hPx >= 1.85f && mesh.voxelSize <= 1.01f;
        float yShade = syPos ? 1.05f : 0.62f;
        int aoShiftX = sxPos ? AO_SHIFT_X_POS : AO_SHIFT_X_NEG;
        int aoShiftY = syPos ? AO_SHIFT_Y_POS : AO_SHIFT_Y_NEG;
        int aoShiftZ = szPos ? AO_SHIFT_Z_POS : AO_SHIFT_Z_NEG;

        for (int i = 0; i < nOp; i++) {
            float cx = opX[i], cy = opY[i], cz = opZ[i];
            if (isSliced && cy >= sliceCutWorldY) continue;
            float sx = halfW + (cx * ux + cy * vx + cz * wx) * scale;
            float sy = halfH - (cx * uy + cy * vy + cz * wy) * scale;
            if (sx + hPx * 2 < 0 || sx - hPx * 2 > vpW || sy + hPx * 2 < 0 || sy - hPx * 2 > vpH) continue;

            float sz = (cx * uz + cy * vz + cz * wz) * scale;
            int mask = opMask[i] & 0xFF;
            boolean topCutLayer = isSliced && cy >= (sliceCutWorldY - 1.02f);
            if (topCutLayer) {
                mask |= FACE_Y_POS;
            }
            int blockId = i + 1;
            int yCol = syPos ? opColYPos[i] : opColYNeg[i];
            if (topCutLayer && syPos) {
                yCol = SleekTheme.lerpColor(yCol, SleekTheme.ACCENT_CYAN, 0.16f);
            }

            if (fastDotMode) {
                int r = Math.max(1, Math.round(hPx));
                int x0 = Math.max(0, Math.round(sx) - r);
                int x1 = Math.min(vpW, Math.round(sx) + r + (hPx < 0.7f ? 0 : 1));
                int y0 = Math.max(0, Math.round(sy) - r);
                int y1 = Math.min(vpH, Math.round(sy) + r + (hPx < 0.7f ? 0 : 1));
                int bodyCol = opColX[i];
                for (int py = y0; py < y1; py++) {
                    int rowOff = py * vpW;
                    int col = (syPos && py == y0 && (mask & reqYBit) != 0) ? yCol : bodyCol;
                    for (int px = x0; px < x1; px++) {
                        int idx = rowOff + px;
                        if (sz > depthBuf[idx]) {
                            depthBuf[idx] = sz;
                            colorBuf[idx] = col;
                            blockIdBuf[idx] = blockId;
                            faceBuf[idx] = 1;
                        }
                    }
                }
                continue;
            }

            SleekTextureSampler.BlockTexPack pack = useTextures ? opTex[i] : null;
            byte facing = opFacing[i];
            int aoPack = opAoBits[i];

            if (drawX && (mask & reqXBit) != 0) {
                for (int c = 0; c < 4; c++) {
                    pxQuad[c] = sx + fxDx[c] * hPx;
                    pyQuad[c] = sy + fxDy[c] * hPx;
                }
                int[] tex = pack != null ? selectTexForFace(pack, facing, reqXBit) : null;
                if (tex != null && Math.abs(xDet) > 1e-4f) {
                    rasterizeTexturedQuad(vpW, vpH, pxQuad, pyQuad, tex, 0.89f, blockId, (byte) 1,
                            (aoPack >>> aoShiftX) & 0xF,
                            sx + xCenterXOff, sy + xCenterYOff, sz + xCenterZOff, xDzDx, xDzDy,
                            xDuDx, xDuDy, xDvDx, xDvDy);
                } else {
                    rasterizeQuad(vpW, vpH, pxQuad, pyQuad, opColX[i], blockId, (byte) 1,
                            sx + xCenterXOff, sy + xCenterYOff, sz + xCenterZOff, xDzDx, xDzDy);
                }
            }
            if (drawZ && (mask & reqZBit) != 0) {
                for (int c = 0; c < 4; c++) {
                    pxQuad[c] = sx + fzDx[c] * hPx;
                    pyQuad[c] = sy + fzDy[c] * hPx;
                }
                int[] tex = pack != null ? selectTexForFace(pack, facing, reqZBit) : null;
                if (tex != null && Math.abs(zDet) > 1e-4f) {
                    rasterizeTexturedQuad(vpW, vpH, pxQuad, pyQuad, tex, 0.77f, blockId, (byte) 2,
                            (aoPack >>> aoShiftZ) & 0xF,
                            sx + zCenterXOff, sy + zCenterYOff, sz + zCenterZOff, zDzDx, zDzDy,
                            zDuDx, zDuDy, zDvDx, zDvDy);
                } else {
                    rasterizeQuad(vpW, vpH, pxQuad, pyQuad, opColZ[i], blockId, (byte) 2,
                            sx + zCenterXOff, sy + zCenterYOff, sz + zCenterZOff, zDzDx, zDzDy);
                }
            }
            if (drawY && (mask & reqYBit) != 0) {
                for (int c = 0; c < 4; c++) {
                    pxQuad[c] = sx + fyDx[c] * hPx;
                    pyQuad[c] = sy + fyDy[c] * hPx;
                }
                int[] tex = pack != null ? selectTexForFace(pack, facing, reqYBit) : null;
                if (tex != null && Math.abs(yDet) > 1e-4f) {
                    rasterizeTexturedQuad(vpW, vpH, pxQuad, pyQuad, tex, yShade, blockId, (byte) 3,
                            (aoPack >>> aoShiftY) & 0xF,
                            sx + yCenterXOff, sy + yCenterYOff, sz + yCenterZOff, yDzDx, yDzDy,
                            yDuDx, yDuDy, yDvDx, yDvDy);
                } else {
                    rasterizeQuad(vpW, vpH, pxQuad, pyQuad, yCol, blockId, (byte) 3,
                            sx + yCenterXOff, sy + yCenterYOff, sz + yCenterZOff, yDzDx, yDzDy);
                }
            }
        }

        // 1b. Non-full Minecraft blocks (slabs, stairs, chests, hoppers, repeaters, comparators,
        // redstone dust ribbons, torches, piston heads, doors, trapdoors, fences) + schematic entities
        if (!mesh.subBoxes.isEmpty() && !fastDotMode) {
            int subBaseId = nOp + 1000;
            for (int sIdx = 0; sIdx < mesh.subBoxes.size(); sIdx++) {
                SubBox sb = mesh.subBoxes.get(sIdx);
                if (isSliced && sb.cy >= sliceCutWorldY) continue;
                int idTag = sb.skipOutline ? -(subBaseId + sIdx) : (subBaseId + sIdx);
                rasterizeSubBox(vpW, vpH, sb, idTag, useTextures,
                        halfW, halfH, scale, ux, uy, uz, vx, vy, vz, wx, wy, wz,
                        syPos, sxSign, sySign, szSign,
                        drawX, drawY, drawZ, reqXBit, reqYBit, reqZBit,
                        xDzDx, xDzDy, yDzDx, yDzDy, zDzDx, zDzDy, pxQuad, pyQuad);
            }
        }

        // 2. Crisp 3D silhouette + subtle face crease pass (skips thin redstone/torches so they stay vivid!)
        float edgeDepthThresh = Math.max(0.85f, hPx * 0.90f);
        boolean drawBlockSeams = !useTextures && hPx >= 3.6f;
        for (int py = 1; py < vpH; py++) {
            int rowOff = py * vpW;
            int upRowOff = (py - 1) * vpW;
            for (int px = 1; px < vpW; px++) {
                int idx = rowOff + px;
                int id = blockIdBuf[idx];
                if (id <= 0) continue; // 0 = empty, negative = thin redstone/torch detail (no dark outline)

                int leftIdx = idx - 1;
                int upIdx = upRowOff + px;
                int leftId = blockIdBuf[leftIdx];
                int upId = blockIdBuf[upIdx];

                float d = depthBuf[idx];
                if (leftId == 0 || upId == 0
                        || Math.abs(d - depthBuf[leftIdx]) > edgeDepthThresh
                        || Math.abs(d - depthBuf[upIdx]) > edgeDepthThresh) {
                    colorBuf[idx] = darkenRgb(colorBuf[idx], useTextures ? 0.82f : 0.74f);
                } else if (faceBuf[idx] != faceBuf[leftIdx] || faceBuf[idx] != faceBuf[upIdx]) {
                    colorBuf[idx] = darkenRgb(colorBuf[idx], useTextures ? 0.93f : 0.88f);
                } else if (drawBlockSeams && (leftId != id || upId != id)) {
                    colorBuf[idx] = darkenRgb(colorBuf[idx], 0.92f);
                }
            }
        }

        // 3. Translucent glass / water / ice / leaves overlay pass (sorted back-to-front behind Z-buffer)
        int nGl = mesh.glassCount;
        if (nGl > 0) {
            if (glassOrder.length < nGl) {
                glassOrder = new int[nGl];
                glassDepths = new float[nGl];
            }
            float[] glX = mesh.glX, glY = mesh.glY, glZ = mesh.glZ;
            SleekTextureSampler.BlockTexPack[] glTex = mesh.glTex;
            int visGlass = 0;
            for (int i = 0; i < nGl; i++) {
                if (isSliced && glY[i] >= sliceCutWorldY) continue;
                float sx = halfW + (glX[i] * ux + glY[i] * vx + glZ[i] * wx) * scale;
                float sy = halfH - (glX[i] * uy + glY[i] * vy + glZ[i] * wy) * scale;
                if (sx + hPx * 2 < 0 || sx - hPx * 2 > vpW || sy + hPx * 2 < 0 || sy - hPx * 2 > vpH) continue;
                glassOrder[visGlass] = i;
                glassDepths[i] = (glX[i] * uz + glY[i] * vz + glZ[i] * wz) * scale;
                visGlass++;
            }
            if (visGlass > 1) {
                sortIndicesByDepthAsc(glassOrder, glassDepths, 0, visGlass - 1);
            }
            for (int k = 0; k < visGlass; k++) {
                int i = glassOrder[k];
                float cx = glX[i], cy = glY[i], cz = glZ[i];
                float sx = halfW + (cx * ux + cy * vx + cz * wx) * scale;
                float sy = halfH - (cx * uy + cy * vy + cz * wy) * scale;
                float sz = glassDepths[i];
                int col = mesh.glCol[i];
                SleekTextureSampler.BlockTexPack gPack = useTextures ? glTex[i] : null;

                if (fastDotMode) {
                    int r = Math.max(1, Math.round(hPx));
                    int x0 = Math.max(0, Math.round(sx) - r);
                    int x1 = Math.min(vpW, Math.round(sx) + r + 1);
                    int y0 = Math.max(0, Math.round(sy) - r);
                    int y1 = Math.min(vpH, Math.round(sy) + r + 1);
                    for (int py = y0; py < y1; py++) {
                        int rowOff = py * vpW;
                        for (int px = x0; px < x1; px++) {
                            int idx = rowOff + px;
                            if (sz > depthBuf[idx]) {
                                colorBuf[idx] = blendTranslucent(colorBuf[idx], col, 0.56f);
                                depthBuf[idx] = sz;
                            }
                        }
                    }
                } else {
                    if (drawX) {
                        for (int c = 0; c < 4; c++) {
                            pxQuad[c] = sx + fxDx[c] * hPx;
                            pyQuad[c] = sy + fxDy[c] * hPx;
                        }
                        if (gPack != null && gPack.side != null && Math.abs(xDet) > 1e-4f) {
                            rasterizeTranslucentTexturedQuad(vpW, vpH, pxQuad, pyQuad, gPack.side, 0.90f,
                                    sx + xCenterXOff, sy + xCenterYOff, sz + xCenterZOff, xDzDx, xDzDy,
                                    xDuDx, xDuDy, xDvDx, xDvDy);
                        } else {
                            rasterizeTranslucentQuad(vpW, vpH, pxQuad, pyQuad, shadeRgbFull(col, 0.88f), 0.52f,
                                    sx + xCenterXOff, sy + xCenterYOff, sz + xCenterZOff, xDzDx, xDzDy);
                        }
                    }
                    if (drawZ) {
                        for (int c = 0; c < 4; c++) {
                            pxQuad[c] = sx + fzDx[c] * hPx;
                            pyQuad[c] = sy + fzDy[c] * hPx;
                        }
                        if (gPack != null && gPack.side != null && Math.abs(zDet) > 1e-4f) {
                            rasterizeTranslucentTexturedQuad(vpW, vpH, pxQuad, pyQuad, gPack.side, 0.78f,
                                    sx + zCenterXOff, sy + zCenterYOff, sz + zCenterZOff, zDzDx, zDzDy,
                                    zDuDx, zDuDy, zDvDx, zDvDy);
                        } else {
                            rasterizeTranslucentQuad(vpW, vpH, pxQuad, pyQuad, shadeRgbFull(col, 0.76f), 0.52f,
                                    sx + zCenterXOff, sy + zCenterYOff, sz + zCenterZOff, zDzDx, zDzDy);
                        }
                    }
                    if (drawY) {
                        for (int c = 0; c < 4; c++) {
                            pxQuad[c] = sx + fyDx[c] * hPx;
                            pyQuad[c] = sy + fyDy[c] * hPx;
                        }
                        if (gPack != null && gPack.top != null && Math.abs(yDet) > 1e-4f) {
                            rasterizeTranslucentTexturedQuad(vpW, vpH, pxQuad, pyQuad, gPack.top, 1.04f,
                                    sx + yCenterXOff, sy + yCenterYOff, sz + yCenterZOff, yDzDx, yDzDy,
                                    yDuDx, yDuDy, yDvDx, yDvDy);
                        } else {
                            rasterizeTranslucentQuad(vpW, vpH, pxQuad, pyQuad, shadeRgbFull(col, 1.08f), 0.58f,
                                    sx + yCenterXOff, sy + yCenterYOff, sz + yCenterZOff, yDzDx, yDzDy);
                        }
                    }
                }
            }
        }

        // 4. 2D Greedy Rectangle Merging (reduces framebuffer pixels into minimal crisp fill rects)
        rectCount = 0;
        for (int py = 0; py < vpH; py++) {
            int rowOff = py * vpW;
            for (int px = 0; px < vpW; px++) {
                int col = colorBuf[rowOff + px];
                if (col == 0) continue;

                int rw = 1;
                while (px + rw < vpW && colorBuf[rowOff + px + rw] == col) {
                    rw++;
                }

                int rh = 1;
                outerH:
                while (py + rh < vpH) {
                    int checkRowOff = (py + rh) * vpW + px;
                    for (int k = 0; k < rw; k++) {
                        if (colorBuf[checkRowOff + k] != col) {
                            break outerH;
                        }
                    }
                    rh++;
                }

                for (int dy = 0; dy < rh; dy++) {
                    int clrOff = (py + dy) * vpW + px;
                    for (int k = 0; k < rw; k++) {
                        colorBuf[clrOff + k] = 0;
                    }
                }

                pushRect(px, py, px + rw, py + rh, col);
                px += rw - 1;
            }
        }
    }

    private static void rasterizeSubBox(int vpW, int vpH, SubBox sb, int blockId, boolean useTextures,
                                        float halfW, float halfH, float scale,
                                        float ux, float uy, float uz,
                                        float vx, float vy, float vz,
                                        float wx, float wy, float wz,
                                        boolean syPos, float sxSign, float sySign, float szSign,
                                        boolean drawX, boolean drawY, boolean drawZ,
                                        int reqXBit, int reqYBit, int reqZBit,
                                        float xDzDx, float xDzDy, float yDzDx, float yDzDy,
                                        float zDzDx, float zDzDy, float[] pxQuad, float[] pyQuad) {
        float sx = halfW + (sb.cx * ux + sb.cy * vx + sb.cz * wx) * scale;
        float sy = halfH - (sb.cx * uy + sb.cy * vy + sb.cz * wy) * scale;
        float maxExt = Math.max(sb.hx, Math.max(sb.hy, sb.hz)) * scale * 2.1f;
        if (sx + maxExt < 0 || sx - maxExt > vpW || sy + maxExt < 0 || sy - maxExt > vpH) return;

        float sz = (sb.cx * uz + sb.cy * vz + sb.cz * wz) * scale;
        float hxS = sb.hx * scale, hyS = sb.hy * scale, hzS = sb.hz * scale;
        int mask = sb.faceMask & 0xFF;

        if (drawX && (mask & reqXBit) != 0) {
            int[] xY = {1, 1, -1, -1};
            int[] xZ = {-1, 1, 1, -1};
            for (int c = 0; c < 4; c++) {
                float dx = sxSign * hxS, dy = xY[c] * hyS, dz = xZ[c] * hzS;
                pxQuad[c] = sx + (dx * ux + dy * vx + dz * wx);
                pyQuad[c] = sy - (dx * uy + dy * vy + dz * wy);
            }
            float cxOff = sxSign * hxS * ux, cyOff = -(sxSign * hxS * uy), czOff = sxSign * hxS * uz;
            boolean isFront = isFaceMatchingDir(sb.facing, reqXBit);
            int[] tex = resolveSubBoxFaceTex(sb, useTextures, isFront, reqXBit);
            if (tex != null) {
                rasterizeDynamicTexturedQuad(vpW, vpH, pxQuad, pyQuad, tex, 0.90f, blockId, (byte) 4,
                        sx + cxOff, sy + cyOff, sz + czOff, xDzDx, xDzDy);
            } else {
                rasterizeQuad(vpW, vpH, pxQuad, pyQuad, isFront ? sb.colFront : sb.colSide, blockId, (byte) 4,
                        sx + cxOff, sy + cyOff, sz + czOff, xDzDx, xDzDy);
            }
        }
        if (drawZ && (mask & reqZBit) != 0) {
            int[] zX = {-1, 1, 1, -1};
            int[] zY = {1, 1, -1, -1};
            for (int c = 0; c < 4; c++) {
                float dx = zX[c] * hxS, dy = zY[c] * hyS, dz = szSign * hzS;
                pxQuad[c] = sx + (dx * ux + dy * vx + dz * wx);
                pyQuad[c] = sy - (dx * uy + dy * vy + dz * wy);
            }
            float cxOff = szSign * hzS * wx, cyOff = -(szSign * hzS * wy), czOff = szSign * hzS * wz;
            boolean isFront = isFaceMatchingDir(sb.facing, reqZBit);
            int[] tex = resolveSubBoxFaceTex(sb, useTextures, isFront, reqZBit);
            if (tex != null) {
                rasterizeDynamicTexturedQuad(vpW, vpH, pxQuad, pyQuad, tex, 0.78f, blockId, (byte) 5,
                        sx + cxOff, sy + cyOff, sz + czOff, zDzDx, zDzDy);
            } else {
                int col = isFront ? sb.colFront : darkenRgb(sb.colSide, 0.86f);
                rasterizeQuad(vpW, vpH, pxQuad, pyQuad, col, blockId, (byte) 5,
                        sx + cxOff, sy + cyOff, sz + czOff, zDzDx, zDzDy);
            }
        }
        if (drawY && (mask & reqYBit) != 0) {
            int[] yX = {-1, 1, 1, -1};
            int[] yZ = {-1, -1, 1, 1};
            for (int c = 0; c < 4; c++) {
                float dx = yX[c] * hxS, dy = sySign * hyS, dz = yZ[c] * hzS;
                pxQuad[c] = sx + (dx * ux + dy * vx + dz * wx);
                pyQuad[c] = sy - (dx * uy + dy * vy + dz * wy);
            }
            float cxOff = sySign * hyS * vx, cyOff = -(sySign * hyS * vy), czOff = sySign * hyS * vz;
            boolean isFront = isFaceMatchingDir(sb.facing, reqYBit);
            int[] tex = resolveSubBoxFaceTex(sb, useTextures, isFront, reqYBit);
            if (tex != null) {
                rasterizeDynamicTexturedQuad(vpW, vpH, pxQuad, pyQuad, tex, syPos ? 1.05f : 0.62f, blockId, (byte) 6,
                        sx + cxOff, sy + cyOff, sz + czOff, yDzDx, yDzDy);
            } else {
                int col = syPos ? sb.colTop : darkenRgb(sb.colSide, 0.64f);
                rasterizeQuad(vpW, vpH, pxQuad, pyQuad, col, blockId, (byte) 6,
                        sx + cxOff, sy + cyOff, sz + czOff, yDzDx, yDzDy);
            }
        }
    }

    private static int[] resolveSubBoxFaceTex(SubBox sb, boolean useTextures, boolean isFront, int faceBit) {
        if (!useTextures) return null;
        if (isFront && sb.frontTex != null) return sb.frontTex;
        if (sb.texPack != null) return selectTexForFace(sb.texPack, sb.facing, faceBit);
        return null;
    }

    private static boolean isFaceMatchingDir(byte facing, int faceBit) {
        return switch (facing) {
            case 0 -> faceBit == FACE_Z_NEG;
            case 1 -> faceBit == FACE_Z_POS;
            case 2 -> faceBit == FACE_X_NEG;
            case 3 -> faceBit == FACE_X_POS;
            case 4 -> faceBit == FACE_Y_POS;
            case 5 -> faceBit == FACE_Y_NEG;
            default -> false;
        };
    }

    private static void rasterizeDynamicTexturedQuad(int vpW, int vpH, float[] px, float[] py, int[] tex16,
                                                     float shade, int blockId, byte faceTag,
                                                     float refX, float refY, float refZ, float dzDx, float dzDy) {
        float ax = px[1] - px[0], ay = py[1] - py[0];
        float bx = px[3] - px[0], by = py[3] - py[0];
        float det = ax * by - ay * bx;
        if (Math.abs(det) < 1e-4f) return;
        rasterizeTexturedQuad(vpW, vpH, px, py, tex16, shade, blockId, faceTag, 0,
                refX, refY, refZ, dzDx, dzDy, by / det, -bx / det, -ay / det, ax / det);
    }

    private static int[] selectTexForFace(SleekTextureSampler.BlockTexPack pack, byte facing, int faceBit) {
        if (faceBit == FACE_Y_POS) {
            return facing == 4 ? pack.front : (facing == 5 ? pack.back : pack.top);
        }
        if (faceBit == FACE_Y_NEG) {
            return facing == 5 ? pack.front : (facing == 4 ? pack.back : pack.bottom);
        }
        if (faceBit == FACE_Z_NEG) {
            return facing == 0 ? pack.front : (facing == 1 ? pack.back : pack.side);
        }
        if (faceBit == FACE_Z_POS) {
            return (facing == 1 || facing == -1) ? pack.front : (facing == 0 ? pack.back : pack.side);
        }
        if (faceBit == FACE_X_NEG) {
            return facing == 2 ? pack.front : (facing == 3 ? pack.back : pack.side);
        }
        if (faceBit == FACE_X_POS) {
            return facing == 3 ? pack.front : (facing == 2 ? pack.back : pack.side);
        }
        return pack.side;
    }

    private static void pushRect(int x0, int y0, int x1, int y1, int argb) {
        int base = rectCount * 5;
        if (base + 5 > rectBuf.length) {
            rectBuf = Arrays.copyOf(rectBuf, rectBuf.length * 2);
        }
        rectBuf[base] = x0;
        rectBuf[base + 1] = y0;
        rectBuf[base + 2] = x1;
        rectBuf[base + 3] = y1;
        rectBuf[base + 4] = argb;
        rectCount++;
    }

    private static void rasterizeQuad(int vpW, int vpH, float[] px, float[] py, int argb,
                                      int blockId, byte faceTag,
                                      float refX, float refY, float refZ, float dzDx, float dzDy) {
        float minY = Math.min(Math.min(py[0], py[1]), Math.min(py[2], py[3]));
        float maxY = Math.max(Math.max(py[0], py[1]), Math.max(py[2], py[3]));
        int yStart = Math.max(0, (int) Math.floor(minY));
        int yEnd = Math.min(vpH, (int) Math.ceil(maxY));
        if (yEnd <= yStart) return;

        for (int row = yStart; row < yEnd; row++) {
            float sampleY = row + 0.5f;
            float xLeft = Float.MAX_VALUE;
            float xRight = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) & 3;
                float y0 = py[i], y1 = py[j];
                if ((y0 <= sampleY && y1 > sampleY) || (y1 <= sampleY && y0 > sampleY)) {
                    float ix = px[i] + (sampleY - y0) * (px[j] - px[i]) / (y1 - y0);
                    if (ix < xLeft) xLeft = ix;
                    if (ix > xRight) xRight = ix;
                }
            }
            if (xRight <= xLeft) continue;
            int ix0 = Math.max(0, Math.round(xLeft));
            int ix1 = Math.min(vpW, Math.round(xRight));
            if (ix1 <= ix0) continue;

            int rowOff = row * vpW;
            float rowZ = refZ + (sampleY - refY) * dzDy + ((ix0 + 0.5f) - refX) * dzDx;
            for (int x = ix0; x < ix1; x++) {
                int idx = rowOff + x;
                if (rowZ > depthBuf[idx]) {
                    depthBuf[idx] = rowZ;
                    colorBuf[idx] = argb;
                    blockIdBuf[idx] = blockId;
                    faceBuf[idx] = faceTag;
                }
                rowZ += dzDx;
            }
        }
    }

    private static void rasterizeTexturedQuad(int vpW, int vpH, float[] px, float[] py, int[] tex16,
                                              float shade, int blockId, byte faceTag, int aoEdgeMask,
                                              float refX, float refY, float refZ, float dzDx, float dzDy,
                                              float duDx, float duDy, float dvDx, float dvDy) {
        float minY = Math.min(Math.min(py[0], py[1]), Math.min(py[2], py[3]));
        float maxY = Math.max(Math.max(py[0], py[1]), Math.max(py[2], py[3]));
        int yStart = Math.max(0, (int) Math.floor(minY));
        int yEnd = Math.min(vpH, (int) Math.ceil(maxY));
        if (yEnd <= yStart) return;

        float p0x = px[0], p0y = py[0];
        int baseShadeFixed = Math.round(shade * 256.0f);
        boolean hasAo = aoEdgeMask != 0;
        boolean aoNegU = (aoEdgeMask & 1) != 0;
        boolean aoPosU = (aoEdgeMask & 2) != 0;
        boolean aoNegV = (aoEdgeMask & 4) != 0;
        boolean aoPosV = (aoEdgeMask & 8) != 0;

        for (int row = yStart; row < yEnd; row++) {
            float sampleY = row + 0.5f;
            float xLeft = Float.MAX_VALUE;
            float xRight = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) & 3;
                float y0 = py[i], y1 = py[j];
                if ((y0 <= sampleY && y1 > sampleY) || (y1 <= sampleY && y0 > sampleY)) {
                    float ix = px[i] + (sampleY - y0) * (px[j] - px[i]) / (y1 - y0);
                    if (ix < xLeft) xLeft = ix;
                    if (ix > xRight) xRight = ix;
                }
            }
            if (xRight <= xLeft) continue;
            int ix0 = Math.max(0, Math.round(xLeft));
            int ix1 = Math.min(vpW, Math.round(xRight));
            if (ix1 <= ix0) continue;

            int rowOff = row * vpW;
            float startX = ix0 + 0.5f;
            float rowZ = refZ + (sampleY - refY) * dzDy + (startX - refX) * dzDx;
            float rx = startX - p0x;
            float ry = sampleY - p0y;
            float u = rx * duDx + ry * duDy;
            float v = rx * dvDx + ry * dvDy;

            for (int x = ix0; x < ix1; x++) {
                int idx = rowOff + x;
                if (rowZ > depthBuf[idx]) {
                    int tx = Math.clamp((int) (u * 16.0f), 0, 15);
                    int ty = Math.clamp((int) (v * 16.0f), 0, 15);
                    int texel = tex16[(ty << 4) | tx];
                    int ta = (texel >>> 24) & 0xFF;
                    if (ta >= 28) {
                        int shadeFixed = baseShadeFixed;
                        if (hasAo) {
                            float ao = 1.0f;
                            if (aoNegU && u < 0.30f) ao *= 0.78f + (Math.max(0f, u) / 0.30f) * 0.22f;
                            if (aoPosU && u > 0.70f) ao *= 0.78f + (Math.max(0f, 1.0f - u) / 0.30f) * 0.22f;
                            if (aoNegV && v < 0.30f) ao *= 0.78f + (Math.max(0f, v) / 0.30f) * 0.22f;
                            if (aoPosV && v > 0.70f) ao *= 0.78f + (Math.max(0f, 1.0f - v) / 0.30f) * 0.22f;
                            shadeFixed = Math.round(baseShadeFixed * ao);
                        }
                        int tr = Math.min(255, (((texel >> 16) & 0xFF) * shadeFixed) >> 8);
                        int tg = Math.min(255, (((texel >> 8) & 0xFF) * shadeFixed) >> 8);
                        int tb = Math.min(255, ((texel & 0xFF) * shadeFixed) >> 8);
                        depthBuf[idx] = rowZ;
                        colorBuf[idx] = 0xFF000000 | (tr << 16) | (tg << 8) | tb;
                        blockIdBuf[idx] = blockId;
                        faceBuf[idx] = faceTag;
                    }
                }
                rowZ += dzDx;
                u += duDx;
                v += dvDx;
            }
        }
    }

    private static void rasterizeTranslucentQuad(int vpW, int vpH, float[] px, float[] py, int argb, float blend,
                                                 float refX, float refY, float refZ, float dzDx, float dzDy) {
        float minY = Math.min(Math.min(py[0], py[1]), Math.min(py[2], py[3]));
        float maxY = Math.max(Math.max(py[0], py[1]), Math.max(py[2], py[3]));
        int yStart = Math.max(0, (int) Math.floor(minY));
        int yEnd = Math.min(vpH, (int) Math.ceil(maxY));
        if (yEnd <= yStart) return;

        for (int row = yStart; row < yEnd; row++) {
            float sampleY = row + 0.5f;
            float xLeft = Float.MAX_VALUE;
            float xRight = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) & 3;
                float y0 = py[i], y1 = py[j];
                if ((y0 <= sampleY && y1 > sampleY) || (y1 <= sampleY && y0 > sampleY)) {
                    float ix = px[i] + (sampleY - y0) * (px[j] - px[i]) / (y1 - y0);
                    if (ix < xLeft) xLeft = ix;
                    if (ix > xRight) xRight = ix;
                }
            }
            if (xRight <= xLeft) continue;
            int ix0 = Math.max(0, Math.round(xLeft));
            int ix1 = Math.min(vpW, Math.round(xRight));
            if (ix1 <= ix0) continue;

            int rowOff = row * vpW;
            float rowZ = refZ + (sampleY - refY) * dzDy + ((ix0 + 0.5f) - refX) * dzDx;
            for (int x = ix0; x < ix1; x++) {
                int idx = rowOff + x;
                if (rowZ > depthBuf[idx]) {
                    colorBuf[idx] = blendTranslucent(colorBuf[idx], argb, blend);
                }
                rowZ += dzDx;
            }
        }
    }

    private static void rasterizeTranslucentTexturedQuad(int vpW, int vpH, float[] px, float[] py, int[] tex16,
                                                         float shade,
                                                         float refX, float refY, float refZ, float dzDx, float dzDy,
                                                         float duDx, float duDy, float dvDx, float dvDy) {
        float minY = Math.min(Math.min(py[0], py[1]), Math.min(py[2], py[3]));
        float maxY = Math.max(Math.max(py[0], py[1]), Math.max(py[2], py[3]));
        int yStart = Math.max(0, (int) Math.floor(minY));
        int yEnd = Math.min(vpH, (int) Math.ceil(maxY));
        if (yEnd <= yStart) return;

        float p0x = px[0], p0y = py[0];
        int shadeFixed = Math.round(shade * 256.0f);

        for (int row = yStart; row < yEnd; row++) {
            float sampleY = row + 0.5f;
            float xLeft = Float.MAX_VALUE;
            float xRight = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) & 3;
                float y0 = py[i], y1 = py[j];
                if ((y0 <= sampleY && y1 > sampleY) || (y1 <= sampleY && y0 > sampleY)) {
                    float ix = px[i] + (sampleY - y0) * (px[j] - px[i]) / (y1 - y0);
                    if (ix < xLeft) xLeft = ix;
                    if (ix > xRight) xRight = ix;
                }
            }
            if (xRight <= xLeft) continue;
            int ix0 = Math.max(0, Math.round(xLeft));
            int ix1 = Math.min(vpW, Math.round(xRight));
            if (ix1 <= ix0) continue;

            int rowOff = row * vpW;
            float startX = ix0 + 0.5f;
            float rowZ = refZ + (sampleY - refY) * dzDy + (startX - refX) * dzDx;
            float rx = startX - p0x;
            float ry = sampleY - p0y;
            float u = rx * duDx + ry * duDy;
            float v = rx * dvDx + ry * dvDy;

            for (int x = ix0; x < ix1; x++) {
                int idx = rowOff + x;
                if (rowZ > depthBuf[idx]) {
                    int tx = Math.clamp((int) (u * 16.0f), 0, 15);
                    int ty = Math.clamp((int) (v * 16.0f), 0, 15);
                    int texel = tex16[(ty << 4) | tx];
                    int ta = (texel >>> 24) & 0xFF;
                    if (ta >= 20) {
                        int tr = Math.min(255, (((texel >> 16) & 0xFF) * shadeFixed) >> 8);
                        int tg = Math.min(255, (((texel >> 8) & 0xFF) * shadeFixed) >> 8);
                        int tb = Math.min(255, ((texel & 0xFF) * shadeFixed) >> 8);
                        int shaded = 0xFF000000 | (tr << 16) | (tg << 8) | tb;
                        if (ta >= 235) {
                            colorBuf[idx] = shaded;
                            depthBuf[idx] = rowZ;
                        } else {
                            float blend = Math.clamp(ta / 255.0f, 0.28f, 0.86f);
                            colorBuf[idx] = blendTranslucent(colorBuf[idx], shaded, blend);
                        }
                    }
                }
                rowZ += dzDx;
                u += duDx;
                v += dvDx;
            }
        }
    }

    private static void sortIndicesByDepthAsc(int[] order, float[] depths, int low, int high) {
        if (low >= high) return;
        if (high - low < 16) {
            for (int i = low + 1; i <= high; i++) {
                int key = order[i];
                float kd = depths[key];
                int j = i - 1;
                while (j >= low && depths[order[j]] > kd) {
                    order[j + 1] = order[j];
                    j--;
                }
                order[j + 1] = key;
            }
            return;
        }
        float pivot = depths[order[(low + high) >>> 1]];
        int i = low, j = high;
        while (i <= j) {
            while (depths[order[i]] < pivot) i++;
            while (depths[order[j]] > pivot) j--;
            if (i <= j) {
                int tmp = order[i];
                order[i] = order[j];
                order[j] = tmp;
                i++;
                j--;
            }
        }
        if (low < j) sortIndicesByDepthAsc(order, depths, low, j);
        if (i < high) sortIndicesByDepthAsc(order, depths, i, high);
    }

    private static CachedMesh buildMesh(Blueprint bp) {
        Map<BlockPos, BlockState> blocks = bp.blocks();
        float halfW = bp.width() * 0.5f;
        float halfH = bp.height() * 0.5f;
        float halfL = bp.length() * 0.5f;

        List<BlockPos> opaquePos = new ArrayList<>(Math.min(blocks.size(), 16000));
        List<Byte> opaqueMasks = new ArrayList<>(Math.min(blocks.size(), 16000));
        List<BlockPos> glassPos = new ArrayList<>();
        List<BlockPos> subBlockPos = new ArrayList<>();

        for (Map.Entry<BlockPos, BlockState> e : blocks.entrySet()) {
            BlockPos pos = e.getKey();
            BlockState state = e.getValue();
            if (state == null || state.isAir()) continue;
            if (isTransparentVisual(state)) {
                glassPos.add(pos);
                continue;
            }
            if (!isFullOpaqueCube(state)) {
                subBlockPos.add(pos);
                continue;
            }
            int mask = 0;
            if (!isOpaqueNeighbor(blocks, pos.east()))  mask |= FACE_X_POS;
            if (!isOpaqueNeighbor(blocks, pos.west()))  mask |= FACE_X_NEG;
            if (!isOpaqueNeighbor(blocks, pos.above())) mask |= FACE_Y_POS;
            if (!isOpaqueNeighbor(blocks, pos.below())) mask |= FACE_Y_NEG;
            if (!isOpaqueNeighbor(blocks, pos.south())) mask |= FACE_Z_POS;
            if (!isOpaqueNeighbor(blocks, pos.north())) mask |= FACE_Z_NEG;
            if (mask == 0) continue;

            opaquePos.add(pos);
            opaqueMasks.add((byte) mask);
        }

        List<SubBox> subBoxes = new ArrayList<>(subBlockPos.size() * 2 + bp.entities().size() * 2);
        // Only emit detailed sub-block geometry for reasonable-sized builds (LOD handles mega-builds)
        int totalSurface = opaquePos.size() + glassPos.size() + subBlockPos.size();
        if (totalSurface > 24000) {
            appendEntityBoxes(bp, halfW, halfH, halfL, subBoxes);
            return buildLodMesh(bp, blocks, totalSurface > 75000 ? 3 : 2, subBoxes);
        }

        for (BlockPos pos : subBlockPos) {
            appendSubBlockBoxes(blocks, pos, blocks.get(pos), halfW, halfH, halfL, subBoxes);
        }
        appendEntityBoxes(bp, halfW, halfH, halfL, subBoxes);

        int nOp = opaquePos.size();
        float[] opX = new float[nOp], opY = new float[nOp], opZ = new float[nOp];
        int[] opColYPos = new int[nOp], opColYNeg = new int[nOp], opColX = new int[nOp], opColZ = new int[nOp];
        byte[] opMaskArr = new byte[nOp];
        byte[] opFacingArr = new byte[nOp];
        int[] opAoArr = new int[nOp];
        SleekTextureSampler.BlockTexPack[] opTexArr = new SleekTextureSampler.BlockTexPack[nOp];

        for (int i = 0; i < nOp; i++) {
            BlockPos pos = opaquePos.get(i);
            BlockState state = blocks.get(pos);
            SleekTextureSampler.BlockTexPack pack = SleekTextureSampler.getBlockTextures(state);
            int topRgb = applyVisibilityFloor(averageTileRgb(pack.top, resolveBlockRgb(state)));
            int botRgb = applyVisibilityFloor(averageTileRgb(pack.bottom, topRgb));
            int sideRgb = applyVisibilityFloor(averageTileRgb(pack.side, topRgb));

            opX[i] = (pos.getX() + 0.5f) - halfW;
            opY[i] = (pos.getY() + 0.5f) - halfH;
            opZ[i] = (pos.getZ() + 0.5f) - halfL;
            opColYPos[i] = 0xFF000000 | shadeRgb(topRgb, 1.06f);
            opColYNeg[i] = 0xFF000000 | shadeRgb(botRgb, 0.60f);
            opColX[i]    = 0xFF000000 | shadeRgb(sideRgb, 0.89f);
            opColZ[i]    = 0xFF000000 | shadeRgb(sideRgb, 0.76f);
            opMaskArr[i] = opaqueMasks.get(i);
            opFacingArr[i] = extractFacingCode(state);
            opAoArr[i] = computeFaceAoMask(blocks, pos, opMaskArr[i] & 0xFF);
            opTexArr[i] = pack;
        }

        int nGl = glassPos.size();
        float[] glX = new float[nGl], glY = new float[nGl], glZ = new float[nGl];
        int[] glCol = new int[nGl];
        SleekTextureSampler.BlockTexPack[] glTex = new SleekTextureSampler.BlockTexPack[nGl];
        for (int i = 0; i < nGl; i++) {
            BlockPos pos = glassPos.get(i);
            BlockState state = blocks.get(pos);
            SleekTextureSampler.BlockTexPack pack = SleekTextureSampler.getBlockTextures(state);
            glX[i] = (pos.getX() + 0.5f) - halfW;
            glY[i] = (pos.getY() + 0.5f) - halfH;
            glZ[i] = (pos.getZ() + 0.5f) - halfL;
            glCol[i] = 0xFF000000 | applyVisibilityFloor(averageTileRgb(pack.side, resolveBlockRgb(state)));
            glTex[i] = pack;
        }

        return new CachedMesh(bp.name(), bp.width(), bp.height(), bp.length(), bp.totalBlocks(),
                bp.entities().size(), 1.0f,
                nOp, opX, opY, opZ, opColYPos, opColYNeg, opColX, opColZ, opMaskArr, opFacingArr, opAoArr, opTexArr,
                nGl, glX, glY, glZ, glCol, glTex, subBoxes);
    }

    private static int computeFaceAoMask(Map<BlockPos, BlockState> blocks, BlockPos pos, int faceMask) {
        int packed = 0;
        // Y+ top face: U is -X..+X, V is -Z..+Z
        if ((faceMask & FACE_Y_POS) != 0) {
            BlockPos up = pos.above();
            int m = 0;
            if (isAoOccluder(blocks, up.west()))  m |= 1;
            if (isAoOccluder(blocks, up.east()))  m |= 2;
            if (isAoOccluder(blocks, up.north())) m |= 4;
            if (isAoOccluder(blocks, up.south())) m |= 8;
            packed |= (m << AO_SHIFT_Y_POS);
        }
        // Y- bottom face: U is -X..+X, V is -Z..+Z
        if ((faceMask & FACE_Y_NEG) != 0) {
            BlockPos dn = pos.below();
            int m = 0;
            if (isAoOccluder(blocks, dn.west()))  m |= 1;
            if (isAoOccluder(blocks, dn.east()))  m |= 2;
            if (isAoOccluder(blocks, dn.north())) m |= 4;
            if (isAoOccluder(blocks, dn.south())) m |= 8;
            packed |= (m << AO_SHIFT_Y_NEG);
        }
        // X+ face: U is -Z..+Z, V is +Y..-Y
        if ((faceMask & FACE_X_POS) != 0) {
            BlockPos ea = pos.east();
            int m = 0;
            if (isAoOccluder(blocks, ea.north())) m |= 1;
            if (isAoOccluder(blocks, ea.south())) m |= 2;
            if (isAoOccluder(blocks, ea.above())) m |= 4;
            if (isAoOccluder(blocks, ea.below())) m |= 8;
            packed |= (m << AO_SHIFT_X_POS);
        }
        // X- face: U is -Z..+Z, V is +Y..-Y
        if ((faceMask & FACE_X_NEG) != 0) {
            BlockPos we = pos.west();
            int m = 0;
            if (isAoOccluder(blocks, we.north())) m |= 1;
            if (isAoOccluder(blocks, we.south())) m |= 2;
            if (isAoOccluder(blocks, we.above())) m |= 4;
            if (isAoOccluder(blocks, we.below())) m |= 8;
            packed |= (m << AO_SHIFT_X_NEG);
        }
        // Z+ face: U is -X..+X, V is +Y..-Y
        if ((faceMask & FACE_Z_POS) != 0) {
            BlockPos so = pos.south();
            int m = 0;
            if (isAoOccluder(blocks, so.west()))  m |= 1;
            if (isAoOccluder(blocks, so.east()))  m |= 2;
            if (isAoOccluder(blocks, so.above())) m |= 4;
            if (isAoOccluder(blocks, so.below())) m |= 8;
            packed |= (m << AO_SHIFT_Z_POS);
        }
        // Z- face: U is -X..+X, V is +Y..-Y
        if ((faceMask & FACE_Z_NEG) != 0) {
            BlockPos no = pos.north();
            int m = 0;
            if (isAoOccluder(blocks, no.west()))  m |= 1;
            if (isAoOccluder(blocks, no.east()))  m |= 2;
            if (isAoOccluder(blocks, no.above())) m |= 4;
            if (isAoOccluder(blocks, no.below())) m |= 8;
            packed |= (m << AO_SHIFT_Z_NEG);
        }
        return packed;
    }

    private static boolean isAoOccluder(Map<BlockPos, BlockState> blocks, BlockPos pos) {
        BlockState nb = blocks.get(pos);
        return nb != null && !nb.isAir() && isFullOpaqueCube(nb);
    }

    private static void addBox01(List<SubBox> out, BlockPos pos, float halfW, float halfH, float halfL,
                                 float minX, float minY, float minZ, float maxX, float maxY, float maxZ,
                                 int colTop, int colSide, int colFront,
                                 SleekTextureSampler.BlockTexPack pack, int[] frontTex,
                                 byte facing, int faceMask, boolean skipOutline) {
        float cx = pos.getX() + (minX + maxX) * 0.5f - halfW;
        float cy = pos.getY() + (minY + maxY) * 0.5f - halfH;
        float cz = pos.getZ() + (minZ + maxZ) * 0.5f - halfL;
        float hx = Math.max(0.015f, (maxX - minX) * 0.5f);
        float hy = Math.max(0.012f, (maxY - minY) * 0.5f);
        float hz = Math.max(0.015f, (maxZ - minZ) * 0.5f);
        out.add(new SubBox(cx, cy, cz, hx, hy, hz, colTop, colSide, colFront, pack, frontTex, facing, faceMask, skipOutline));
    }

    private static void appendSubBlockBoxes(Map<BlockPos, BlockState> blocks, BlockPos pos, BlockState state,
                                            float halfW, float halfH, float halfL, List<SubBox> out) {
        var blk = state.getBlock();
        String path = BuiltInRegistries.BLOCK.getKey(blk).getPath();
        byte facing = extractFacingCode(state);

        // 1. Redstone Wire: crisp glowing dust dot + directional arms (ZERO vertical black cubes!)
        if (blk instanceof RedstoneWireBlock) {
            int power = propInt(state, "power", 0);
            int topCol = power > 0 ? 0xFFFF2E1F : 0xFF9E1414;
            int sideCol = power > 0 ? 0xFFC71D12 : 0xFF6B0C0C;
            RedstoneSide n = state.hasProperty(RedstoneWireBlock.NORTH) ? state.getValue(RedstoneWireBlock.NORTH) : RedstoneSide.NONE;
            RedstoneSide s = state.hasProperty(RedstoneWireBlock.SOUTH) ? state.getValue(RedstoneWireBlock.SOUTH) : RedstoneSide.NONE;
            RedstoneSide w = state.hasProperty(RedstoneWireBlock.WEST)  ? state.getValue(RedstoneWireBlock.WEST)  : RedstoneSide.NONE;
            RedstoneSide e = state.hasProperty(RedstoneWireBlock.EAST)  ? state.getValue(RedstoneWireBlock.EAST)  : RedstoneSide.NONE;
            int flatMask = FACE_Y_POS | FACE_Y_NEG;

            // Center dust junction
            addBox01(out, pos, halfW, halfH, halfL, 0.34f, 0.0f, 0.34f, 0.66f, 0.04f, 0.66f,
                    topCol, sideCol, topCol, null, null, (byte) -1, flatMask, true);
            if (n != RedstoneSide.NONE) {
                addBox01(out, pos, halfW, halfH, halfL, 0.40f, 0.0f, 0.0f, 0.60f, 0.04f, 0.36f,
                        topCol, sideCol, topCol, null, null, (byte) -1, flatMask, true);
                if (n == RedstoneSide.UP) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.40f, 0.0f, 0.0f, 0.60f, 1.0f, 0.04f,
                            topCol, topCol, topCol, null, null, (byte) -1, FACE_ALL, true);
                }
            }
            if (s != RedstoneSide.NONE) {
                addBox01(out, pos, halfW, halfH, halfL, 0.40f, 0.0f, 0.64f, 0.60f, 0.04f, 1.0f,
                        topCol, sideCol, topCol, null, null, (byte) -1, flatMask, true);
                if (s == RedstoneSide.UP) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.40f, 0.0f, 0.96f, 0.60f, 1.0f, 1.0f,
                            topCol, topCol, topCol, null, null, (byte) -1, FACE_ALL, true);
                }
            }
            if (w != RedstoneSide.NONE) {
                addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.40f, 0.36f, 0.04f, 0.60f,
                        topCol, sideCol, topCol, null, null, (byte) -1, flatMask, true);
                if (w == RedstoneSide.UP) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.40f, 0.04f, 1.0f, 0.60f,
                            topCol, topCol, topCol, null, null, (byte) -1, FACE_ALL, true);
                }
            }
            if (e != RedstoneSide.NONE) {
                addBox01(out, pos, halfW, halfH, halfL, 0.64f, 0.0f, 0.40f, 1.0f, 0.04f, 0.60f,
                        topCol, sideCol, topCol, null, null, (byte) -1, flatMask, true);
                if (e == RedstoneSide.UP) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.96f, 0.0f, 0.40f, 1.0f, 1.0f, 0.60f,
                            topCol, topCol, topCol, null, null, (byte) -1, FACE_ALL, true);
                }
            }
            return;
        }

        SleekTextureSampler.BlockTexPack pack = SleekTextureSampler.getBlockTextures(state);
        int baseRgb = applyVisibilityFloor(averageTileRgb(pack.top, resolveBlockRgb(state)));
        int colTop = 0xFF000000 | shadeRgb(baseRgb, 1.06f);
        int colSide = 0xFF000000 | shadeRgb(baseRgb, 0.86f);
        int colFront = 0xFF000000 | shadeRgb(baseRgb, 0.94f);

        // 2. Repeaters & Comparators: 2/16-thick smooth-stone plate + facing-oriented redstone torch pegs
        if (blk instanceof RepeaterBlock || blk instanceof ComparatorBlock) {
            boolean powered = propEquals(state, "powered", "true");
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.0f, 1.0f, 0.14f, 1.0f,
                    0xFFB4B4B4, 0xFF8C8C8C, 0xFF9C9C9C, pack, null, facing, FACE_ALL, false);
            int tipCol = powered ? 0xFFFF3824 : 0xFF7A1414;
            int stickCol = 0xFF785738;
            if (blk instanceof ComparatorBlock) {
                addOrientedDiodePeg(out, pos, halfW, halfH, halfL, facing, 0.50f, 0.22f, 0.36f, tipCol, stickCol);
                addOrientedDiodePeg(out, pos, halfW, halfH, halfL, facing, 0.28f, 0.74f, 0.36f, tipCol, stickCol);
                addOrientedDiodePeg(out, pos, halfW, halfH, halfL, facing, 0.72f, 0.74f, 0.36f, tipCol, stickCol);
            } else {
                addOrientedDiodePeg(out, pos, halfW, halfH, halfL, facing, 0.50f, 0.26f, 0.40f, tipCol, stickCol);
                addOrientedDiodePeg(out, pos, halfW, halfH, halfL, facing, 0.50f, 0.72f, 0.40f, tipCol, stickCol);
            }
            return;
        }

        // 3. Torches & Redstone Torches: slim wooden stick + glowing ember tip
        if (blk instanceof BaseTorchBlock || path.contains("torch")) {
            boolean redstone = path.contains("redstone");
            boolean soul = path.contains("soul");
            boolean lit = !propEquals(state, "lit", "false");
            int tipCol = redstone ? (lit ? 0xFFFF2D1F : 0xFF631111) : (soul ? 0xFF38E8F5 : 0xFFFFC940);
            int stickCol = 0xFF7D5A36;
            float ox = 0.5f, oz = 0.5f, y0 = 0.0f, y1 = 0.625f;
            if (path.contains("wall_torch") && facing >= 0 && facing <= 3) {
                y0 = 0.20f;
                y1 = 0.78f;
                if (facing == 0) oz = 0.74f;      // facing north -> mounted on south wall (+Z)
                else if (facing == 1) oz = 0.26f; // facing south -> mounted on north wall (-Z)
                else if (facing == 2) ox = 0.74f; // facing west -> mounted on east wall (+X)
                else ox = 0.26f;                  // facing east -> mounted on west wall (-X)
            }
            addBox01(out, pos, halfW, halfH, halfL, ox - 0.07f, y0, oz - 0.07f, ox + 0.07f, y1 - 0.12f, oz + 0.07f,
                    stickCol, stickCol, stickCol, null, null, (byte) -1, FACE_ALL, true);
            addBox01(out, pos, halfW, halfH, halfL, ox - 0.085f, y1 - 0.12f, oz - 0.085f, ox + 0.085f, y1, oz + 0.085f,
                    tipCol, tipCol, tipCol, null, null, (byte) -1, FACE_ALL, true);
            return;
        }

        // 4a. Extended Piston Base: authentic 12/16 body (front recessed so head shaft attaches cleanly!)
        if (blk instanceof PistonBaseBlock && propEquals(state, "extended", "true")) {
            float x0 = 0f, y0 = 0f, z0 = 0f, x1 = 1f, y1 = 1f, z1 = 1f;
            switch (facing) {
                case 0 -> z0 = 0.25f; // NORTH (-Z)
                case 1 -> z1 = 0.75f; // SOUTH (+Z)
                case 2 -> x0 = 0.25f; // WEST (-X)
                case 3 -> x1 = 0.75f; // EAST (+X)
                case 4 -> y1 = 0.75f; // UP (+Y)
                case 5 -> y0 = 0.25f; // DOWN (-Y)
                default -> {}
            }
            addBox01(out, pos, halfW, halfH, halfL, x0, y0, z0, x1, y1, z1,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }

        // 4b. Piston Head: proper 4/16-thick head plate + 4/16 wooden shaft arm
        if (path.equals("piston_head") || path.equals("moving_piston")) {
            int woodTop = 0xFFC29B61, woodSide = 0xFF9C7B49;
            switch (facing) {
                case 4 -> { // UP
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.75f, 0.0f, 1.0f, 1.0f, 1.0f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
                    addBox01(out, pos, halfW, halfH, halfL, 0.375f, 0.0f, 0.375f, 0.625f, 0.75f, 0.625f, woodTop, woodSide, woodSide, null, null, (byte) -1, FACE_ALL, true);
                }
                case 5 -> { // DOWN
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.0f, 1.0f, 0.25f, 1.0f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
                    addBox01(out, pos, halfW, halfH, halfL, 0.375f, 0.25f, 0.375f, 0.625f, 1.0f, 0.625f, woodTop, woodSide, woodSide, null, null, (byte) -1, FACE_ALL, true);
                }
                case 0 -> { // NORTH (-Z)
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0.25f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
                    addBox01(out, pos, halfW, halfH, halfL, 0.375f, 0.375f, 0.25f, 0.625f, 0.625f, 1.0f, woodTop, woodSide, woodSide, null, null, (byte) -1, FACE_ALL, true);
                }
                case 1 -> { // SOUTH (+Z)
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.75f, 1.0f, 1.0f, 1.0f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
                    addBox01(out, pos, halfW, halfH, halfL, 0.375f, 0.375f, 0.0f, 0.625f, 0.625f, 0.75f, woodTop, woodSide, woodSide, null, null, (byte) -1, FACE_ALL, true);
                }
                case 2 -> { // WEST (-X)
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.0f, 0.25f, 1.0f, 1.0f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
                    addBox01(out, pos, halfW, halfH, halfL, 0.25f, 0.375f, 0.375f, 1.0f, 0.625f, 0.625f, woodTop, woodSide, woodSide, null, null, (byte) -1, FACE_ALL, true);
                }
                default -> { // EAST (+X)
                    addBox01(out, pos, halfW, halfH, halfL, 0.75f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.375f, 0.375f, 0.75f, 0.625f, 0.625f, woodTop, woodSide, woodSide, null, null, (byte) -1, FACE_ALL, true);
                }
            }
            return;
        }

        // 5. Hopper: upper rim + tapered funnel + directional spout
        if (blk instanceof HopperBlock) {
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.625f, 0.0f, 1.0f, 1.0f, 1.0f, colTop, colSide, colFront, pack, null, (byte) -1, FACE_ALL, false);
            addBox01(out, pos, halfW, halfH, halfL, 0.25f, 0.25f, 0.25f, 0.75f, 0.625f, 0.75f, colSide, colSide, colSide, pack, null, (byte) -1, FACE_ALL, false);
            float sx0 = 0.375f, sy0 = 0.0f, sz0 = 0.375f, sx1 = 0.625f, sy1 = 0.25f, sz1 = 0.625f;
            if (facing == 0) { sy0 = 0.25f; sy1 = 0.50f; sz0 = 0.0f; sz1 = 0.25f; }
            else if (facing == 1) { sy0 = 0.25f; sy1 = 0.50f; sz0 = 0.75f; sz1 = 1.0f; }
            else if (facing == 2) { sy0 = 0.25f; sy1 = 0.50f; sx0 = 0.0f; sx1 = 0.25f; }
            else if (facing == 3) { sy0 = 0.25f; sy1 = 0.50f; sx0 = 0.75f; sx1 = 1.0f; }
            addBox01(out, pos, halfW, halfH, halfL, sx0, sy0, sz0, sx1, sy1, sz1, colSide, colSide, colSide, pack, null, (byte) -1, FACE_ALL, true);
            return;
        }

        // 6. Chests / Ender Chests: true 14/16 width & height (joining seamlessly when double)
        if (blk instanceof ChestBlock || state.is(Blocks.ENDER_CHEST)) {
            float minX = 0.0625f, maxX = 0.9375f, minZ = 0.0625f, maxZ = 0.9375f;
            if (blk instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE) && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                Direction conn = ChestBlock.getConnectedDirection(state);
                if (conn == Direction.WEST) minX = 0.0f;
                else if (conn == Direction.EAST) maxX = 1.0f;
                else if (conn == Direction.NORTH) minZ = 0.0f;
                else if (conn == Direction.SOUTH) maxZ = 1.0f;
            }
            addBox01(out, pos, halfW, halfH, halfL, minX, 0.0f, minZ, maxX, 0.875f, maxZ,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }

        // 7. Slabs: true bottom [0..0.5] or top [0.5..1.0]
        if (blk instanceof SlabBlock) {
            SlabType st = state.hasProperty(SlabBlock.TYPE) ? state.getValue(SlabBlock.TYPE) : SlabType.BOTTOM;
            float y0 = (st == SlabType.TOP) ? 0.5f : 0.0f;
            float y1 = (st == SlabType.TOP) ? 1.0f : 0.5f;
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, y0, 0.0f, 1.0f, y1, 1.0f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }

        // 8. Stairs: 2-box authentic L-step shape
        if (blk instanceof StairBlock) {
            boolean top = state.hasProperty(StairBlock.HALF) && state.getValue(StairBlock.HALF) == Half.TOP;
            float baseY0 = top ? 0.5f : 0.0f, baseY1 = top ? 1.0f : 0.5f;
            float stepY0 = top ? 0.0f : 0.5f, stepY1 = top ? 0.5f : 1.0f;
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, baseY0, 0.0f, 1.0f, baseY1, 1.0f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            float sx0 = 0f, sx1 = 1f, sz0 = 0f, sz1 = 1f;
            if (facing == 0) sz1 = 0.5f;      // facing north -> step on north half
            else if (facing == 1) sz0 = 0.5f; // facing south -> step on south half
            else if (facing == 2) sx1 = 0.5f; // facing west -> step on west half
            else sx0 = 0.5f;                  // facing east -> step on east half
            addBox01(out, pos, halfW, halfH, halfL, sx0, stepY0, sz0, sx1, stepY1, sz1,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }

        // 9. Trapdoors: thin 3/16 panel (flat bottom/top or vertical open against wall)
        if (blk instanceof TrapDoorBlock) {
            boolean open = state.hasProperty(BlockStateProperties.OPEN) && state.getValue(BlockStateProperties.OPEN);
            boolean top = state.hasProperty(BlockStateProperties.HALF) && state.getValue(BlockStateProperties.HALF) == Half.TOP;
            if (!open) {
                float y0 = top ? 0.8125f : 0.0f;
                float y1 = top ? 1.0f : 0.1875f;
                addBox01(out, pos, halfW, halfH, halfL, 0.0f, y0, 0.0f, 1.0f, y1, 1.0f,
                        colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            } else {
                float x0 = 0f, x1 = 1f, z0 = 0f, z1 = 1f;
                if (facing == 0) z0 = 0.8125f;
                else if (facing == 1) z1 = 0.1875f;
                else if (facing == 2) x0 = 0.8125f;
                else x1 = 0.1875f;
                addBox01(out, pos, halfW, halfH, halfL, x0, 0.0f, z0, x1, 1.0f, z1,
                        colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            }
            return;
        }

        // 10. Doors: thin 3/16 vertical panel
        if (blk instanceof DoorBlock) {
            float x0 = 0f, x1 = 1f, z0 = 0f, z1 = 1f;
            if (facing == 0) z0 = 0.8125f;
            else if (facing == 1) z1 = 0.1875f;
            else if (facing == 2) x0 = 0.8125f;
            else x1 = 0.1875f;
            addBox01(out, pos, halfW, halfH, halfL, x0, 0.0f, z0, x1, 1.0f, z1,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }

        // 11. Carpets / Pressure Plates / Rails / Snow layers: flat 1/16 plate
        if (blk instanceof CarpetBlock || blk instanceof BasePressurePlateBlock
                || path.endsWith("_rail") || path.equals("rail") || path.equals("snow")) {
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.0f, 1.0f, 0.0625f, 1.0f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
            return;
        }

        // 12. Buttons & Levers: compact tactile switch shapes
        if (blk instanceof ButtonBlock || blk instanceof LeverBlock) {
            AttachFace af = state.hasProperty(BlockStateProperties.ATTACH_FACE)
                    ? state.getValue(BlockStateProperties.ATTACH_FACE) : AttachFace.FLOOR;
            if (af == AttachFace.FLOOR) {
                addBox01(out, pos, halfW, halfH, halfL, 0.31f, 0.0f, 0.37f, 0.69f, 0.14f, 0.63f,
                        colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
                if (blk instanceof LeverBlock) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.44f, 0.14f, 0.44f, 0.56f, 0.56f, 0.56f,
                            0xFF9C7A4C, 0xFF7D5F39, 0xFF8C6C42, null, null, (byte) -1, FACE_ALL, true);
                }
            } else if (af == AttachFace.CEILING) {
                addBox01(out, pos, halfW, halfH, halfL, 0.31f, 0.86f, 0.37f, 0.69f, 1.0f, 0.63f,
                        colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
            } else {
                float x0 = 0.31f, x1 = 0.69f, z0 = 0.31f, z1 = 0.69f;
                if (facing == 0) { z0 = 0.86f; z1 = 1.0f; }
                else if (facing == 1) { z0 = 0.0f; z1 = 0.14f; }
                else if (facing == 2) { x0 = 0.86f; x1 = 1.0f; }
                else { x0 = 0.0f; x1 = 0.14f; }
                addBox01(out, pos, halfW, halfH, halfL, x0, 0.37f, z0, x1, 0.63f, z1,
                        colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
            }
            return;
        }

        // 13. Fences / Walls / Fence Gates / Iron Bars / Chains / Rods
        boolean isWall = path.endsWith("_wall");
        boolean isFence = path.endsWith("_fence");
        if (isFence || isWall || blk instanceof FenceGateBlock
                || path.equals("iron_bars") || path.contains("chain") || path.endsWith("_rod")) {
            float r = isWall ? 0.25f : (isFence ? 0.13f : 0.10f);
            addBox01(out, pos, halfW, halfH, halfL, 0.5f - r, 0.0f, 0.5f - r, 0.5f + r, 1.0f, 0.5f + r,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            if (isFence || isWall) {
                float armR = isWall ? 0.19f : 0.07f;
                float armH = isWall ? 0.82f : 0.88f;
                if (blocks.containsKey(pos.north())) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.5f - armR, 0.20f, 0.0f, 0.5f + armR, armH, 0.5f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
                }
                if (blocks.containsKey(pos.south())) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.5f - armR, 0.20f, 0.5f, 0.5f + armR, armH, 1.0f, colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
                }
                if (blocks.containsKey(pos.west())) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.20f, 0.5f - armR, 0.5f, armH, 0.5f + armR, colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
                }
                if (blocks.containsKey(pos.east())) {
                    addBox01(out, pos, halfW, halfH, halfL, 0.5f, 0.20f, 0.5f - armR, 1.0f, armH, 0.5f + armR, colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
                }
            }
            return;
        }

        // 14. Beds / Enchanting Table / Daylight Detector / Lantern / Skull / Campfire / Cake
        if (path.endsWith("_bed")) {
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.1875f, 0.0f, 1.0f, 0.5625f, 1.0f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }
        if (path.equals("enchanting_table")) {
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.0f, 1.0f, 0.75f, 1.0f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }
        if (path.equals("daylight_detector") || path.equals("campfire") || path.equals("soul_campfire")) {
            addBox01(out, pos, halfW, halfH, halfL, 0.0f, 0.0f, 0.0f, 1.0f, 0.375f, 1.0f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }
        if (path.endsWith("lantern")) {
            addBox01(out, pos, halfW, halfH, halfL, 0.3125f, 0.0f, 0.3125f, 0.6875f, 0.5625f, 0.6875f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
            return;
        }
        if (path.endsWith("_head") || path.endsWith("_skull")) {
            addBox01(out, pos, halfW, halfH, halfL, 0.25f, 0.0f, 0.25f, 0.75f, 0.50f, 0.75f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, false);
            return;
        }
        if (path.contains("sign") || path.contains("banner")) {
            addBox01(out, pos, halfW, halfH, halfL, 0.15f, 0.25f, 0.44f, 0.85f, 0.85f, 0.56f,
                    colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
            return;
        }

        // 15. Generic non-full decor (tripwire hook, flowers, saplings, brewing stand, etc.): tidy compact box
        addBox01(out, pos, halfW, halfH, halfL, 0.22f, 0.0f, 0.22f, 0.78f, 0.58f, 0.78f,
                colTop, colSide, colFront, pack, null, facing, FACE_ALL, true);
    }

    private static void addOrientedDiodePeg(List<SubBox> out, BlockPos pos, float halfW, float halfH, float halfL,
                                            byte facing, float lx, float lz, float height, int tipCol, int stickCol) {
        // Local (lx, lz) is defined for facing SOUTH (+Z = output); rotate onto actual facing
        float rx = lx, rz = lz;
        if (facing == 0) { rx = 1.0f - lx; rz = 1.0f - lz; } // NORTH
        else if (facing == 2) { rx = 1.0f - lz; rz = lx; }   // WEST
        else if (facing == 3) { rx = lz; rz = 1.0f - lx; }   // EAST
        addBox01(out, pos, halfW, halfH, halfL, rx - 0.06f, 0.14f, rz - 0.06f, rx + 0.06f, height, rz + 0.06f,
                tipCol, stickCol, tipCol, null, null, (byte) -1, FACE_ALL, true);
    }

    private static boolean propEquals(BlockState state, String propName, String expectedLower) {
        for (var prop : state.getProperties()) {
            if (prop.getName().equals(propName)) {
                return String.valueOf(state.getValue(prop)).equalsIgnoreCase(expectedLower);
            }
        }
        return false;
    }

    private static int propInt(BlockState state, String propName, int fallback) {
        for (var prop : state.getProperties()) {
            if (prop.getName().equals(propName)) {
                Object v = state.getValue(prop);
                if (v instanceof Integer iv) return iv;
                try {
                    return Integer.parseInt(String.valueOf(v));
                } catch (NumberFormatException ignored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private static CachedMesh buildLodMesh(Blueprint bp, Map<BlockPos, BlockState> blocks, int cell,
                                           List<SubBox> entityBoxes) {
        Map<BlockPos, BlockState> lodCells = new HashMap<>(blocks.size() / (cell * cell));
        for (Map.Entry<BlockPos, BlockState> e : blocks.entrySet()) {
            BlockState st = e.getValue();
            if (st == null || st.isAir()) continue;
            BlockPos p = e.getKey();
            BlockPos cp = new BlockPos(Math.floorDiv(p.getX(), cell), Math.floorDiv(p.getY(), cell), Math.floorDiv(p.getZ(), cell));
            BlockState prev = lodCells.get(cp);
            if (prev == null || (isTransparentVisual(prev) && !isTransparentVisual(st))) {
                lodCells.put(cp, st);
            }
        }

        float halfW = bp.width() * 0.5f;
        float halfH = bp.height() * 0.5f;
        float halfL = bp.length() * 0.5f;

        List<BlockPos> opaquePos = new ArrayList<>(lodCells.size());
        List<Byte> opaqueMasks = new ArrayList<>(lodCells.size());
        List<BlockPos> glassPos = new ArrayList<>();

        for (Map.Entry<BlockPos, BlockState> e : lodCells.entrySet()) {
            BlockPos cp = e.getKey();
            BlockState st = e.getValue();
            if (isTransparentVisual(st)) {
                glassPos.add(cp);
                continue;
            }
            int mask = 0;
            if (!isOpaqueNeighbor(lodCells, cp.east()))  mask |= FACE_X_POS;
            if (!isOpaqueNeighbor(lodCells, cp.west()))  mask |= FACE_X_NEG;
            if (!isOpaqueNeighbor(lodCells, cp.above())) mask |= FACE_Y_POS;
            if (!isOpaqueNeighbor(lodCells, cp.below())) mask |= FACE_Y_NEG;
            if (!isOpaqueNeighbor(lodCells, cp.south())) mask |= FACE_Z_POS;
            if (!isOpaqueNeighbor(lodCells, cp.north())) mask |= FACE_Z_NEG;
            if (mask == 0) continue;
            opaquePos.add(cp);
            opaqueMasks.add((byte) mask);
        }

        int nOp = opaquePos.size();
        float[] opX = new float[nOp], opY = new float[nOp], opZ = new float[nOp];
        int[] opColYPos = new int[nOp], opColYNeg = new int[nOp], opColX = new int[nOp], opColZ = new int[nOp];
        byte[] opMaskArr = new byte[nOp];
        byte[] opFacingArr = new byte[nOp];
        int[] opAoArr = new int[nOp];
        SleekTextureSampler.BlockTexPack[] opTexArr = new SleekTextureSampler.BlockTexPack[nOp];

        for (int i = 0; i < nOp; i++) {
            BlockPos cp = opaquePos.get(i);
            BlockState st = lodCells.get(cp);
            SleekTextureSampler.BlockTexPack pack = SleekTextureSampler.getBlockTextures(st);
            int topRgb = applyVisibilityFloor(averageTileRgb(pack.top, resolveBlockRgb(st)));
            int sideRgb = applyVisibilityFloor(averageTileRgb(pack.side, topRgb));
            opX[i] = (cp.getX() + 0.5f) * cell - halfW;
            opY[i] = (cp.getY() + 0.5f) * cell - halfH;
            opZ[i] = (cp.getZ() + 0.5f) * cell - halfL;
            opColYPos[i] = 0xFF000000 | shadeRgb(topRgb, 1.06f);
            opColYNeg[i] = 0xFF000000 | shadeRgb(sideRgb, 0.58f);
            opColX[i]    = 0xFF000000 | shadeRgb(sideRgb, 0.88f);
            opColZ[i]    = 0xFF000000 | shadeRgb(sideRgb, 0.72f);
            opMaskArr[i] = opaqueMasks.get(i);
            opFacingArr[i] = -1;
            opAoArr[i] = 0;
            opTexArr[i] = pack;
        }

        int nGl = glassPos.size();
        float[] glX = new float[nGl], glY = new float[nGl], glZ = new float[nGl];
        int[] glCol = new int[nGl];
        SleekTextureSampler.BlockTexPack[] glTex = new SleekTextureSampler.BlockTexPack[nGl];
        for (int i = 0; i < nGl; i++) {
            BlockPos cp = glassPos.get(i);
            BlockState st = lodCells.get(cp);
            glX[i] = (cp.getX() + 0.5f) * cell - halfW;
            glY[i] = (cp.getY() + 0.5f) * cell - halfH;
            glZ[i] = (cp.getZ() + 0.5f) * cell - halfL;
            glCol[i] = 0xFF000000 | applyVisibilityFloor(resolveBlockRgb(st));
            glTex[i] = null;
        }

        return new CachedMesh(bp.name(), bp.width(), bp.height(), bp.length(), bp.totalBlocks(),
                bp.entities().size(), (float) cell,
                nOp, opX, opY, opZ, opColYPos, opColYNeg, opColX, opColZ, opMaskArr, opFacingArr, opAoArr, opTexArr,
                nGl, glX, glY, glZ, glCol, glTex, entityBoxes);
    }

    private static void appendEntityBoxes(Blueprint bp, float halfW, float halfH, float halfL, List<SubBox> boxes) {
        List<Blueprint.BlueprintEntity> raw = bp.entities();
        if (raw == null || raw.isEmpty()) return;
        int cap = Math.min(raw.size(), 256);

        for (int i = 0; i < cap; i++) {
            Blueprint.BlueprintEntity e = raw.get(i);
            String id = e.id() != null ? e.id().toLowerCase(Locale.ROOT) : "";
            float ex = (float) e.x() - halfW;
            float ey = (float) e.y() - halfH;
            float ez = (float) e.z() - halfL;
            byte facing = parseFacingName(e.facing());

            if (id.contains("item_frame")) {
                boolean glow = id.contains("glow");
                int frameCol = glow ? 0xFF47D1BF : 0xFFA47543;
                int backCol = glow ? 0xFF1F6E65 : 0xFF6B4826;
                int[] itemTex = SleekTextureSampler.getItemTexture(e.itemId());
                float hx = (facing == 2 || facing == 3) ? 0.05f : 0.36f;
                float hy = (facing == 4 || facing == 5) ? 0.05f : 0.36f;
                float hz = (facing == 0 || facing == 1) ? 0.05f : 0.36f;
                boxes.add(new SubBox(ex, ey, ez, hx, hy, hz, frameCol, backCol, frameCol, null, itemTex, facing, FACE_ALL, true));
            } else if (id.contains("painting")) {
                float hx = (facing == 2 || facing == 3) ? 0.05f : 0.46f;
                float hy = 0.46f;
                float hz = (facing == 0 || facing == 1) ? 0.05f : 0.46f;
                boxes.add(new SubBox(ex, ey, ez, hx, hy, hz, 0xFF8C6239, 0xFF6E4B2A, 0xFFD4AF6A, null, null, facing, FACE_ALL, false));
            } else if (id.contains("armor_stand")) {
                boxes.add(new SubBox(ex, ey + 0.05f, ez, 0.35f, 0.05f, 0.35f, 0xFF9E9E9E, 0xFF7D7D7D, 0xFF8C8C8C, null, null, (byte) -1, FACE_ALL, true));
                boxes.add(new SubBox(ex, ey + 0.85f, ez, 0.24f, 0.52f, 0.14f, 0xFFC8A165, 0xFFA47D47, 0xFFB89056, null, null, (byte) -1, FACE_ALL, false));
                boxes.add(new SubBox(ex, ey + 1.56f, ez, 0.16f, 0.16f, 0.16f, 0xFFD2AE74, 0xFFB38D54, 0xFFC59F64, null, null, (byte) -1, FACE_ALL, false));
            } else if (id.contains("minecart")) {
                boxes.add(new SubBox(ex, ey + 0.32f, ez, 0.46f, 0.28f, 0.38f, 0xFF8B939C, 0xFF616870, 0xFF747C85, null, null, (byte) -1, FACE_ALL, false));
                if (id.contains("chest")) {
                    boxes.add(new SubBox(ex, ey + 0.56f, ez, 0.32f, 0.28f, 0.32f, 0xFFB88746, 0xFF966B33, 0xFFA97B3E, null, null, (byte) -1, FACE_ALL, false));
                } else if (id.contains("hopper")) {
                    boxes.add(new SubBox(ex, ey + 0.54f, ez, 0.32f, 0.24f, 0.32f, 0xFF6B727A, 0xFF4F555C, 0xFF5D646C, null, null, (byte) -1, FACE_ALL, false));
                } else if (id.contains("tnt")) {
                    boxes.add(new SubBox(ex, ey + 0.56f, ez, 0.32f, 0.28f, 0.32f, 0xFFD93B3B, 0xFFC02A2A, 0xFFE8E8E8, null, null, (byte) -1, FACE_ALL, false));
                }
            } else if (id.contains("boat") || id.contains("raft")) {
                boxes.add(new SubBox(ex, ey + 0.22f, ez, 0.58f, 0.20f, 0.42f, 0xFFB48752, 0xFF8C653A, 0xFF9E7444, null, null, (byte) -1, FACE_ALL, false));
            } else if (id.contains("end_crystal")) {
                boxes.add(new SubBox(ex, ey + 0.85f, ez, 0.34f, 0.34f, 0.34f, 0xFFE879F9, 0xFFC026D3, 0xFFF0ABFC, null, null, (byte) -1, FACE_ALL, false));
            } else {
                int bodyCol = resolveEntityRgb(id, e.tintRgb());
                boxes.add(new SubBox(ex, ey + 0.55f, ez, 0.28f, 0.48f, 0.24f,
                        0xFF000000 | shadeRgb(bodyCol, 1.08f),
                        0xFF000000 | shadeRgb(bodyCol, 0.86f),
                        0xFF000000 | bodyCol, null, null, (byte) -1, FACE_ALL, false));
                boxes.add(new SubBox(ex, ey + 1.26f, ez, 0.22f, 0.22f, 0.22f,
                        0xFF000000 | shadeRgb(bodyCol, 1.16f),
                        0xFF000000 | shadeRgb(bodyCol, 0.94f),
                        0xFF000000 | shadeRgb(bodyCol, 1.05f), null, null, (byte) -1, FACE_ALL, false));
            }
        }
    }

    private static boolean isFullOpaqueCube(BlockState state) {
        if (state == null || state.isAir() || isTransparentVisual(state)) return false;
        var blk = state.getBlock();
        if (blk instanceof SlabBlock) {
            return state.hasProperty(SlabBlock.TYPE) && state.getValue(SlabBlock.TYPE) == SlabType.DOUBLE;
        }
        if (blk instanceof PistonBaseBlock && propEquals(state, "extended", "true")) {
            return false;
        }
        if (blk instanceof StairBlock
                || blk instanceof RedstoneWireBlock
                || blk instanceof RepeaterBlock
                || blk instanceof ComparatorBlock
                || blk instanceof BaseTorchBlock
                || blk instanceof HopperBlock
                || blk instanceof ChestBlock
                || state.is(Blocks.ENDER_CHEST)
                || blk instanceof TrapDoorBlock
                || blk instanceof DoorBlock
                || blk instanceof CarpetBlock
                || blk instanceof BasePressurePlateBlock
                || blk instanceof ButtonBlock
                || blk instanceof LeverBlock
                || blk instanceof FenceGateBlock) {
            return false;
        }
        String path = BuiltInRegistries.BLOCK.getKey(blk).getPath();
        return !path.equals("piston_head")
                && !path.equals("moving_piston")
                && !path.endsWith("_fence")
                && !path.endsWith("_wall")
                && !path.equals("iron_bars")
                && !path.endsWith("_rail")
                && !path.equals("rail")
                && !path.equals("snow")
                && !path.endsWith("_bed")
                && !path.equals("enchanting_table")
                && !path.equals("daylight_detector")
                && !path.contains("campfire")
                && !path.endsWith("lantern")
                && !path.endsWith("_head")
                && !path.endsWith("_skull")
                && !path.contains("sign")
                && !path.contains("banner")
                && !path.contains("chain")
                && !path.endsWith("_rod")
                && !path.contains("torch")
                && !path.contains("tripwire")
                && !path.equals("ladder")
                && !path.equals("vine")
                && !path.equals("flower_pot")
                && !path.equals("brewing_stand")
                && !path.equals("cake")
                && !path.equals("anvil")
                && !path.endsWith("_anvil");
    }

    private static int resolveEntityRgb(String id, int tintRgb) {
        if (tintRgb >= 0 && tintRgb <= 0xFFFFFF) return tintRgb;
        if (id.contains("villager") || id.contains("wandering_trader")) return 0x9E6B47;
        if (id.contains("iron_golem")) return 0xD8D4CD;
        if (id.contains("zombie")) return 0x4E7D4A;
        if (id.contains("skeleton")) return 0xCFD3D4;
        if (id.contains("creeper")) return 0x4BB543;
        if (id.contains("sheep")) return 0xE6E6E6;
        if (id.contains("cow")) return 0x5C4033;
        if (id.contains("pig")) return 0xF0A0A4;
        if (id.contains("chicken")) return 0xF5F5F5;
        if (id.contains("allay")) return 0x67E8F9;
        return 0x38BDF8;
    }

    private static byte parseFacingName(String facing) {
        if (facing == null) return -1;
        return switch (facing.toLowerCase(Locale.ROOT)) {
            case "north" -> 0;
            case "south" -> 1;
            case "west" -> 2;
            case "east" -> 3;
            case "up" -> 4;
            case "down" -> 5;
            default -> -1;
        };
    }

    private static byte extractFacingCode(BlockState state) {
        Direction dir = null;
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            dir = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        } else if (state.hasProperty(BlockStateProperties.FACING)) {
            dir = state.getValue(BlockStateProperties.FACING);
        } else if (state.hasProperty(BlockStateProperties.FACING_HOPPER)) {
            dir = state.getValue(BlockStateProperties.FACING_HOPPER);
        }
        if (dir == null) return -1;
        return switch (dir) {
            case NORTH -> 0;
            case SOUTH -> 1;
            case WEST -> 2;
            case EAST -> 3;
            case UP -> 4;
            case DOWN -> 5;
        };
    }

    private static int averageTileRgb(int[] tile, int fallbackRgb) {
        if (tile == null || tile.length < 256) return fallbackRgb;
        long rSum = 0, gSum = 0, bSum = 0, count = 0;
        for (int i = 0; i < 256; i++) {
            int c = tile[i];
            int a = (c >>> 24) & 0xFF;
            if (a < 28) continue;
            rSum += (c >> 16) & 0xFF;
            gSum += (c >> 8) & 0xFF;
            bSum += c & 0xFF;
            count++;
        }
        if (count == 0) return fallbackRgb;
        return ((int) (rSum / count) << 16) | ((int) (gSum / count) << 8) | (int) (bSum / count);
    }

    private static boolean isOpaqueNeighbor(Map<BlockPos, BlockState> map, BlockPos pos) {
        BlockState nb = map.get(pos);
        return nb != null && isFullOpaqueCube(nb);
    }

    private static boolean isTransparentVisual(BlockState state) {
        var blk = state.getBlock();
        return state.is(Blocks.GLASS)
                || state.is(Blocks.GLASS_PANE)
                || blk instanceof StainedGlassBlock
                || blk instanceof StainedGlassPaneBlock
                || blk instanceof IceBlock
                || blk instanceof LeavesBlock
                || state.is(Blocks.WATER)
                || state.is(Blocks.TINTED_GLASS);
    }

    private static int resolveBlockRgb(BlockState state) {
        if (state.is(Blocks.WATER)) return 0x3898EC;
        if (state.is(Blocks.LAVA)) return 0xF97316;
        if (state.is(Blocks.GLASS) || state.is(Blocks.GLASS_PANE)) return 0x99DDFB;
        if (state.is(Blocks.OBSIDIAN) || state.is(Blocks.CRYING_OBSIDIAN)) return 0x4C376E;
        if (state.is(Blocks.REDSTONE_BLOCK) || state.getBlock() instanceof RedstoneWireBlock) return 0xE53935;
        if (state.getBlock() instanceof ChestBlock) return 0xB88746;
        if (state.getBlock() instanceof BarrelBlock) return 0x9C7242;
        if (state.getBlock() instanceof HopperBlock) return 0x6D7885;
        if (state.getBlock() instanceof PistonBaseBlock) return 0x9C8E74;
        if (state.getBlock() instanceof DoorBlock) return 0xB4834E;
        if (state.getBlock() instanceof ShulkerBoxBlock shulker) {
            if (shulker.getColor() != null) {
                return shulker.getColor().getMapColor().col;
            }
            return 0xA66CE8;
        }

        MapColor mc = state.getBlock().defaultMapColor();
        int rgb = (mc != null && mc != MapColor.NONE) ? mc.col : 0x94A3B8;
        if (rgb == 0) rgb = 0x94A3B8;
        return rgb & 0xFFFFFF;
    }

    private static int applyVisibilityFloor(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        if (max < 58) {
            int boost = 58 - max;
            r = Math.min(255, r + boost);
            g = Math.min(255, g + boost);
            b = Math.min(255, b + boost);
        }
        return (r << 16) | (g << 8) | b;
    }

    private static int shadeRgb(int rgb, float mult) {
        int r = Math.clamp(Math.round(((rgb >> 16) & 0xFF) * mult), 0, 255);
        int g = Math.clamp(Math.round(((rgb >> 8) & 0xFF) * mult), 0, 255);
        int b = Math.clamp(Math.round((rgb & 0xFF) * mult), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    private static int shadeRgbFull(int argb, float mult) {
        return (argb & 0xFF000000) | shadeRgb(argb & 0xFFFFFF, mult);
    }

    private static int darkenRgb(int argb, float mult) {
        if (argb == 0) return 0;
        return (argb & 0xFF000000) | shadeRgb(argb & 0xFFFFFF, mult);
    }

    private static int blendTranslucent(int bgArgb, int fgArgb, float t) {
        if (bgArgb == 0) {
            return (0xCC << 24) | (fgArgb & 0xFFFFFF);
        }
        int br = (bgArgb >> 16) & 0xFF, bg = (bgArgb >> 8) & 0xFF, bb = bgArgb & 0xFF;
        int fr = (fgArgb >> 16) & 0xFF, fg = (fgArgb >> 8) & 0xFF, fb = fgArgb & 0xFF;
        int rr = Math.clamp(Math.round(br + (fr - br) * t), 0, 255);
        int rg = Math.clamp(Math.round(bg + (fg - bg) * t), 0, 255);
        int rb = Math.clamp(Math.round(bb + (fb - bb) * t), 0, 255);
        return 0xFF000000 | (rr << 16) | (rg << 8) | rb;
    }
}
