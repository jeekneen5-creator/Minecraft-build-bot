package com.sleek.ui;

import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintLibrary;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.BlueprintParser;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.GlassBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Interactive 3D voxel schematic preview renderer for the Blueprints tab.
 * Culls hidden interior faces, caches parsed blueprints asynchronously, and
 * supports left-drag 360-degree orbiting plus scroll-wheel zooming.
 */
public final class SleekSchematicPreview {

    private record PreviewVoxel(
            float cx, float cy, float cz,
            int colYPos, int colYNeg, int colX, int colZ
    ) {}

    private static final class CachedMesh {
        final String name;
        final int width, height, length;
        final int totalBlocks;
        final float maxDim;
        final PreviewVoxel[] voxels;

        CachedMesh(String name, int width, int height, int length, int totalBlocks, PreviewVoxel[] voxels) {
            this.name = name;
            this.width = width;
            this.height = height;
            this.length = length;
            this.totalBlocks = totalBlocks;
            this.maxDim = Math.max(1f, (float) Math.sqrt(width * width + height * height + length * length));
            this.voxels = voxels;
        }
    }

    private record RenderItem(int index, float sx, float sy, float hPx, float distSq) {}

    private static final Map<Path, CachedMesh> fileMeshCache = new ConcurrentHashMap<>();
    private static final Map<Path, CompletableFuture<CachedMesh>> pendingLoads = new ConcurrentHashMap<>();
    private static final Map<Path, String> loadErrors = new ConcurrentHashMap<>();

    private static Blueprint lastActiveBpRef = null;
    private static CachedMesh activeBpMesh = null;

    private static Path selectedPreviewPath = null;
    private static boolean preferSelectedFile = false;

    private static float yawRad = (float) Math.toRadians(38.0);
    private static float pitchRad = (float) Math.toRadians(24.0);
    private static float zoom = 1.0f;
    private static float targetZoom = 1.0f;
    private static float autoSpinCooldown = 0f;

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
        autoSpinCooldown = 0f;
        requestAsyncLoad(entry.path());
    }

    public static void clearSelectedFileOverride() {
        preferSelectedFile = false;
        selectedPreviewPath = null;
        zoom = 1.0f;
        targetZoom = 1.0f;
    }

    public static void dragOrbit(float dx, float dy) {
        yawRad = Mth.wrapDegrees((float) Math.toDegrees(yawRad) + dx * 0.75f) * ((float) Math.PI / 180f);
        float pitchDeg = (float) Math.toDegrees(pitchRad) + dy * 0.65f;
        pitchRad = (float) Math.toRadians(Mth.clamp(pitchDeg, -68.0f, 75.0f));
        autoSpinCooldown = 3.5f;
    }

    public static void scrollZoom(double scrollDelta) {
        targetZoom = Mth.clamp(targetZoom + (float) scrollDelta * 0.14f, 0.50f, 2.60f);
    }

    public static void resetCamera() {
        yawRad = (float) Math.toRadians(38.0);
        pitchRad = (float) Math.toRadians(24.0);
        targetZoom = 1.0f;
        autoSpinCooldown = 0f;
    }

    private static void requestAsyncLoad(Path path) {
        if (path == null || fileMeshCache.containsKey(path) || pendingLoads.containsKey(path)) return;
        CompletableFuture<CachedMesh> fut = CompletableFuture.supplyAsync(() -> {
            try {
                Blueprint bp = BlueprintParser.load(path);
                CachedMesh mesh = buildMesh(bp);
                fileMeshCache.put(path, mesh);
                loadErrors.remove(path);
                return mesh;
            } catch (Exception e) {
                loadErrors.put(path, e.getMessage() != null ? e.getMessage() : "Failed to parse schematic");
                return null;
            } finally {
                pendingLoads.remove(path);
            }
        });
        pendingLoads.put(path, fut);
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
        SleekTheme.fillRounded(g, x, y, w, h, 6, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));
        SleekTheme.drawBorder(g, x, y, w, h, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, alpha));

        zoom = SleekTheme.approach(zoom, targetZoom, 14f, dt);
        if (autoSpinCooldown > 0f) {
            autoSpinCooldown = Math.max(0f, autoSpinCooldown - dt);
        } else {
            yawRad += dt * 0.42f;
        }

        CachedMesh mesh = resolveCurrentMesh();

        // Top mini header strip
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
            renderMeshContent(g, font, mesh, x, y, w, h, mouseX, mouseY, alpha);
        }
        g.disableScissor();
    }

    private static void renderMeshContent(GuiGraphicsExtractor g, Font font, CachedMesh mesh,
                                          int x, int y, int w, int h, int mouseX, int mouseY, float alpha) {
        String dimBadge = mesh.width + "x" + mesh.height + "x" + mesh.length;
        int badgeW = font.width(dimBadge) + 8;
        SleekTheme.fillRounded(g, x + w - badgeW - 6, y + 6, badgeW, 11, 3,
                SleekTheme.withAlpha(0x2238BDF8, alpha));
        g.text(font, dimBadge, x + w - badgeW - 2, y + 8, SleekTheme.withAlpha(SleekTheme.ACCENT_CYAN, alpha), false);

        // Viewport area for 3D geometry
        int vpTop = y + 20;
        int vpBottom = y + h - 24;
        int vpH = Math.max(24, vpBottom - vpTop);
        int centerX = x + w / 2;
        int centerY = vpTop + vpH / 2;

        float availPx = Math.min(w - 18, vpH - 10);
        float baseScale = (availPx / Math.max(2.2f, mesh.maxDim * 0.96f)) * zoom;

        double cosY = Math.cos(yawRad);
        double sinY = Math.sin(yawRad);
        double cosP = Math.cos(pitchRad);
        double sinP = Math.sin(pitchRad);

        // Unit basis vectors in camera space: (screenX, screenUpY, camZ_toward_viewer)
        float ux = (float) cosY;
        float uy = (float) (-sinY * sinP);
        float uz = (float) (sinY * cosP);

        float vx = 0f;
        float vy = (float) cosP;
        float vz = (float) sinP;

        float wx = (float) (-sinY);
        float wy = (float) (-cosY * sinP);
        float wz = (float) (cosY * cosP);

        float sxSign = uz >= 0f ? 1f : -1f;
        float sySign = vz >= 0f ? 1f : -1f;
        float szSign = wz >= 0f ? 1f : -1f;

        // Precompute unit offsets (multiplied per voxel by hPx) for the 3 visible faces
        // Face X (dx = sxSign), cycling (dy, dz)
        float[] fxDx = new float[4];
        float[] fxDy = new float[4];
        int[] cycA = {1, 1, -1, -1};
        int[] cycB = {1, -1, -1, 1};
        for (int c = 0; c < 4; c++) {
            float dx = sxSign, dy = cycA[c], dz = cycB[c];
            fxDx[c] = dx * ux + dy * vx + dz * wx;
            fxDy[c] = -(dx * uy + dy * vy + dz * wy);
        }
        // Face Y (dy = sySign), cycling (dx, dz)
        float[] fyDx = new float[4];
        float[] fyDy = new float[4];
        int[] cycX = {-1, 1, 1, -1};
        int[] cycZ = {-1, -1, 1, 1};
        for (int c = 0; c < 4; c++) {
            float dx = cycX[c], dy = sySign, dz = cycZ[c];
            fyDx[c] = dx * ux + dy * vx + dz * wx;
            fyDy[c] = -(dx * uy + dy * vy + dz * wy);
        }
        // Face Z (dz = szSign), cycling (dx, dy)
        float[] fzDx = new float[4];
        float[] fzDy = new float[4];
        int[] cycZx = {-1, 1, 1, -1};
        int[] cycZy = {1, 1, -1, -1};
        for (int c = 0; c < 4; c++) {
            float dx = cycZx[c], dy = cycZy[c], dz = szSign;
            fzDx[c] = dx * ux + dy * vx + dz * wx;
            fzDy[c] = -(dx * uy + dy * vy + dz * wy);
        }

        double camDist = Math.max(12.0, mesh.maxDim * 3.1) / zoom;
        PreviewVoxel[] voxels = mesh.voxels;
        List<RenderItem> drawList = new ArrayList<>(voxels.length);

        for (int i = 0; i < voxels.length; i++) {
            PreviewVoxel vox = voxels[i];
            float rx = vox.cx * ux + vox.cy * vx + vox.cz * wx;
            float ry = vox.cx * uy + vox.cy * vy + vox.cz * wy;
            float rz = vox.cx * uz + vox.cy * vz + vox.cz * wz;

            float dzCam = (float) camDist - rz;
            if (dzCam <= 1.2f) continue;
            float persp = (float) (camDist / dzCam);
            float pScale = baseScale * persp;
            float sx = centerX + rx * pScale;
            float sy = centerY - ry * pScale;
            float hPx = 0.525f * pScale;

            if (sx + hPx * 2 < x || sx - hPx * 2 > x + w || sy + hPx * 2 < vpTop || sy - hPx * 2 > vpBottom) {
                continue;
            }
            float distSq = rx * rx + ry * ry + dzCam * dzCam;
            drawList.add(new RenderItem(i, sx, sy, hPx, distSq));
        }

        drawList.sort(Comparator.comparingDouble(RenderItem::distSq).reversed());

        // Draw order between faces on the same cube: vertical face, X face, Z face — wait: any convex projection of 3 faces meeting at front corner does not overlap!
        float[] pxQuad = new float[4];
        float[] pyQuad = new float[4];
        int vpClipTop = vpTop;
        int vpClipBot = vpBottom;

        for (int i = 0, n = drawList.size(); i < n; i++) {
            RenderItem item = drawList.get(i);
            PreviewVoxel vox = voxels[item.index];
            float sx = item.sx;
            float sy = item.sy;
            float hPx = item.hPx;

            int yFaceCol = SleekTheme.withAlpha(sySign >= 0 ? vox.colYPos : vox.colYNeg, alpha);
            int xFaceCol = SleekTheme.withAlpha(vox.colX, alpha);
            int zFaceCol = SleekTheme.withAlpha(vox.colZ, alpha);

            if (hPx < 1.35f) {
                int r = Math.max(1, Math.round(hPx));
                int bx = Math.round(sx);
                int by = Math.round(sy);
                g.fill(bx - r, by - r, bx + r, by + r, xFaceCol);
                if (sySign >= 0 && r >= 1) {
                    g.fill(bx - r, by - r, bx + r, by - r + 1, yFaceCol);
                }
                continue;
            }

            if (Math.abs(uz) > 0.04f) {
                for (int c = 0; c < 4; c++) {
                    pxQuad[c] = sx + fxDx[c] * hPx;
                    pyQuad[c] = sy + fxDy[c] * hPx;
                }
                fillConvexQuad(g, pxQuad, pyQuad, xFaceCol, vpClipTop, vpClipBot);
            }
            if (Math.abs(wz) > 0.04f) {
                for (int c = 0; c < 4; c++) {
                    pxQuad[c] = sx + fzDx[c] * hPx;
                    pyQuad[c] = sy + fzDy[c] * hPx;
                }
                fillConvexQuad(g, pxQuad, pyQuad, zFaceCol, vpClipTop, vpClipBot);
            }
            if (Math.abs(vz) > 0.04f) {
                for (int c = 0; c < 4; c++) {
                    pxQuad[c] = sx + fyDx[c] * hPx;
                    pyQuad[c] = sy + fyDy[c] * hPx;
                }
                fillConvexQuad(g, pxQuad, pyQuad, yFaceCol, vpClipTop, vpClipBot);
            }
        }

        // Bottom info bar
        String nameLabel = SleekTheme.trimText(font, mesh.name, Math.max(40, w - 72));
        String countLabel = mesh.totalBlocks + " blk";
        g.text(font, nameLabel, x + 8, y + h - 20, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        g.text(font, countLabel, x + w - font.width(countLabel) - 8, y + h - 20,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha), false);

        String hintText = SleekTheme.isHovered(mouseX, mouseY, x, y, w, h)
                ? "Drag to orbit  |  Scroll to zoom"
                : "Click schematic to preview  |  Drag to orbit";
        g.text(font, SleekTheme.trimText(font, hintText, w - 16), x + 8, y + h - 10,
                SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha * 0.9f), false);
    }

    private static void fillConvexQuad(GuiGraphicsExtractor g, float[] px, float[] py, int argb,
                                       int clipTop, int clipBottom) {
        float minY = Math.min(Math.min(py[0], py[1]), Math.min(py[2], py[3]));
        float maxY = Math.max(Math.max(py[0], py[1]), Math.max(py[2], py[3]));
        int yStart = Math.max(clipTop, (int) Math.floor(minY));
        int yEnd = Math.min(clipBottom, (int) Math.ceil(maxY));
        if (yEnd <= yStart) return;

        for (int row = yStart; row < yEnd; row++) {
            float sampleY = row + 0.5f;
            float xLeft = Float.MAX_VALUE;
            float xRight = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) & 3;
                float y0 = py[i];
                float y1 = py[j];
                if ((y0 <= sampleY && y1 > sampleY) || (y1 <= sampleY && y0 > sampleY)) {
                    float ix = px[i] + (sampleY - y0) * (px[j] - px[i]) / (y1 - y0);
                    if (ix < xLeft) xLeft = ix;
                    if (ix > xRight) xRight = ix;
                }
            }
            int ix0 = Math.round(xLeft);
            int ix1 = Math.round(xRight);
            if (ix1 <= ix0 && xRight > xLeft - 0.35f) {
                ix1 = ix0 + 1;
            }
            if (ix1 > ix0) {
                g.fill(ix0, row, ix1, row + 1, argb);
            }
        }
    }

    private static CachedMesh buildMesh(Blueprint bp) {
        Map<BlockPos, BlockState> blocks = bp.blocks();
        float halfW = bp.width() * 0.5f;
        float halfH = bp.height() * 0.5f;
        float halfL = bp.length() * 0.5f;

        List<BlockPos> surfacePositions = new ArrayList<>(Math.min(blocks.size(), 4500));
        for (Map.Entry<BlockPos, BlockState> e : blocks.entrySet()) {
            BlockPos pos = e.getKey();
            BlockState state = e.getValue();
            if (state == null || state.isAir()) continue;
            if (!isTransparentVisual(state)
                    && isOpaqueNeighbor(blocks, pos.above())
                    && isOpaqueNeighbor(blocks, pos.below())
                    && isOpaqueNeighbor(blocks, pos.north())
                    && isOpaqueNeighbor(blocks, pos.south())
                    && isOpaqueNeighbor(blocks, pos.east())
                    && isOpaqueNeighbor(blocks, pos.west())) {
                continue;
            }
            surfacePositions.add(pos);
        }

        // Uniform deterministic cap at ~3600 surface voxels for silky 120 FPS preview even on huge mega-builds
        int maxVoxels = 3600;
        int n = surfacePositions.size();
        int step = n > maxVoxels ? Math.max(2, (n + maxVoxels - 1) / maxVoxels) : 1;

        List<PreviewVoxel> list = new ArrayList<>(Math.min(n, maxVoxels));
        for (int i = 0; i < n; i += step) {
            BlockPos pos = surfacePositions.get(i);
            BlockState state = blocks.get(pos);
            int baseRgb = resolveBlockRgb(state);
            int faceAlpha = isTransparentVisual(state) ? 0xB8 : 0xFF;

            float cy = (pos.getY() + 0.5f) - halfH;
            if (state.getBlock() instanceof SlabBlock) {
                cy -= 0.12f;
            }
            float cx = (pos.getX() + 0.5f) - halfW;
            float cz = (pos.getZ() + 0.5f) - halfL;

            int colYPos = (faceAlpha << 24) | shadeRgb(baseRgb, 1.12f);
            int colYNeg = (faceAlpha << 24) | shadeRgb(baseRgb, 0.56f);
            int colX = (faceAlpha << 24) | shadeRgb(baseRgb, 0.88f);
            int colZ = (faceAlpha << 24) | shadeRgb(baseRgb, 0.72f);
            list.add(new PreviewVoxel(cx, cy, cz, colYPos, colYNeg, colX, colZ));
        }

        return new CachedMesh(bp.name(), bp.width(), bp.height(), bp.length(),
                bp.totalBlocks(), list.toArray(new PreviewVoxel[0]));
    }

    private static boolean isOpaqueNeighbor(Map<BlockPos, BlockState> map, BlockPos pos) {
        BlockState nb = map.get(pos);
        return nb != null && !nb.isAir() && !isTransparentVisual(nb) && !(nb.getBlock() instanceof SlabBlock);
    }

    private static boolean isTransparentVisual(BlockState state) {
        var blk = state.getBlock();
        return blk instanceof GlassBlock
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
        if (state.getBlock() instanceof ShulkerBoxBlock shulker) {
            if (shulker.getColor() != null) {
                return shulker.getColor().getMapColor().col;
            }
            return 0x9D6CD9;
        }
        if (state.getBlock() instanceof DoorBlock) return 0xB4834E;

        MapColor mc = state.getBlock().defaultMapColor();
        int rgb = (mc != null && mc != MapColor.NONE) ? mc.col : 0x94A3B8;
        if (rgb == 0) rgb = 0x94A3B8;
        return rgb & 0xFFFFFF;
    }

    private static int shadeRgb(int rgb, float mult) {
        int r = Math.clamp(Math.round(((rgb >> 16) & 0xFF) * mult), 0, 255);
        int g = Math.clamp(Math.round(((rgb >> 8) & 0xFF) * mult), 0, 255);
        int b = Math.clamp(Math.round((rgb & 0xFF) * mult), 0, 255);
        return (r << 16) | (g << 8) | b;
    }
}
