package com.sleek.ui;

import com.sleek.blueprint.Blueprint;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.human.HumanPlacer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Live rotating 3D "3D-Printer" Blueprint Hologram rendered inside an obsidian-glass HUD card.
 * Downsamples large schematics onto an 18x18x18 macro-voxel lattice so even mega-builds render at
 * < 0.2ms/frame while highlighting completed blocks, active-layer scanlines, target pulses, and player position.
 */
public final class SleekHologramCard {
    private static final int MAX_GRID = 18;
    private static final int STATUS_REFRESH_INTERVAL_MS = 180;

    private static final class VoxelNode {
        final float nx, ny, nz;     // Normalized [-0.5 .. +0.5] model space
        final int localY;
        final List<BlockPos> worldPositions = new ArrayList<>(4);
        int baseColor = SleekTheme.ACCENT_CYAN;
        float placedFrac = 0f;      // 0..1 completion
        boolean hasWrong = false;
        boolean hasTarget = false;
        float projX, projY, projDepth, projScale;
    }

    private static Blueprint cachedBp = null;
    private static BlockPos cachedOrigin = null;
    private static net.minecraft.world.level.block.Rotation cachedRot = null;
    private static final List<VoxelNode> voxels = new ArrayList<>();
    private static float normSpan = 1f;
    private static int modelW = 1, modelH = 1, modelL = 1;
    private static long lastStatusRefreshMs = 0L;

    private static float orbitYaw = 0.65f;
    private static float displayLayerY = 0f;
    private static final SleekTheme.OdometerText blocksOdometer = new SleekTheme.OdometerText();
    private static final SleekTheme.OdometerText layerOdometer = new SleekTheme.OdometerText();
    private static ItemStack lastTargetIcon = ItemStack.EMPTY;

    private SleekHologramCard() {}

    public static void reset() {
        cachedBp = null;
        cachedOrigin = null;
        cachedRot = null;
        voxels.clear();
        blocksOdometer.reset();
        layerOdometer.reset();
        lastTargetIcon = ItemStack.EMPTY;
        lastStatusRefreshMs = 0L;
    }

    public static int render(GuiGraphicsExtractor g, Minecraft mc, Font font, int x, int y,
                             int accentColor, int chameleonColor, float animTime, float dt, float alpha) {
        if (alpha <= 0.02f || !BlueprintManager.hasPlacement()) return 0;

        Blueprint bp = BlueprintManager.getActiveBlueprint();
        BlockPos origin = BlueprintManager.getOrigin();
        net.minecraft.world.level.block.Rotation rot = BlueprintManager.getRotation();
        if (bp == null || origin == null || mc.level == null || mc.player == null) return 0;

        if (bp != cachedBp || !origin.equals(cachedOrigin) || rot != cachedRot) {
            rebuildLattice(bp, origin, rot, mc.level);
        }

        long nowMs = System.currentTimeMillis();
        if (nowMs - lastStatusRefreshMs >= STATUS_REFRESH_INTERVAL_MS) {
            lastStatusRefreshMs = nowMs;
            refreshLiveStatus(mc.level);
        }

        orbitYaw = (orbitYaw + dt * 0.52f) % ((float) (Math.PI * 2.0));
        float orbitPitch = 0.44f + 0.055f * (float) Math.sin(animTime * 0.9f);

        int placed = BlueprintManager.getPlacedCount();
        int total = Math.max(1, BlueprintManager.getTotalCount());
        int dispLayer = BlueprintManager.getDisplayLayerNumber();
        int totalLayers = Math.max(1, bp.height());

        blocksOdometer.update(placed + "/" + total, dt);
        layerOdometer.update(dispLayer > 0 ? ("Y " + dispLayer + "/" + totalLayers) : "DONE", dt);

        BlockState tgtState = HumanPlacer.getCurrentTargetState();
        if (tgtState != null && !tgtState.isAir()) {
            ItemStack st = new ItemStack(tgtState.getBlock().asItem());
            if (!st.isEmpty()) lastTargetIcon = st;
        }

        float targetLayerFrac = dispLayer > 0
                ? (dispLayer - 0.5f) / totalLayers - 0.5f
                : 0.5f;
        displayLayerY = SleekTheme.approach(displayLayerY, targetLayerFrac, 8f, dt);

        int cardW = 178;
        int cardH = 74;

        // Obsidian glass card + chameleon rim glow
        SleekTheme.drawShadow(g, x, y, cardW, cardH, 6, 3, alpha * 0.85f);
        SleekTheme.fillRoundedVerticalGradient(g, x, y, cardW, cardH, 6,
                SleekTheme.withAlpha(0xE8111827, alpha),
                SleekTheme.withAlpha(0xE00B0F17, alpha));
        if (cardW > 14) {
            int sheen = SleekTheme.lerpColor(0x20FFFFFF, chameleonColor, 0.35f);
            g.fill(x + 6, y + 1, x + cardW - 6, y + 2, SleekTheme.withAlpha(sheen, alpha * 0.55f));
        }
        int rimCol = SleekTheme.lerpColor(SleekTheme.BORDER_SUBTLE, chameleonColor, 0.28f);
        SleekTheme.drawBorder(g, x, y, cardW, cardH, SleekTheme.withAlpha(rimCol, alpha));
        SleekTheme.fillRounded(g, x + 2, y + 6, 2, cardH - 12, 1,
                SleekTheme.withAlpha(accentColor, alpha * 0.92f));

        // Left 3D viewport box
        int viewX = x + 7;
        int viewY = y + 5;
        int viewW = 68;
        int viewH = 64;
        SleekTheme.fillRounded(g, viewX, viewY, viewW, viewH, 4, SleekTheme.withAlpha(0x96070A11, alpha));
        SleekTheme.drawBorder(g, viewX, viewY, viewW, viewH,
                SleekTheme.withAlpha(SleekTheme.lerpColor(0x24FFFFFF, accentColor, 0.24f), alpha));

        renderHologramViewport(g, mc.player, origin, viewX, viewY, viewW, viewH,
                orbitYaw, orbitPitch, accentColor, chameleonColor, animTime, alpha);

        // Right live telemetry column
        int infoX = viewX + viewW + 8;
        int infoW = x + cardW - infoX - 7;
        g.enableScissor(infoX - 2, y + 2, x + cardW - 3, y + cardH - 2);

        g.text(font, "3D MATRIX", infoX, y + 7, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);

        // Rolling odometer block count
        blocksOdometer.draw(g, font, infoX, y + 18, SleekTheme.TEXT_PRIMARY, alpha);

        // Rolling layer readout
        layerOdometer.draw(g, font, infoX, y + 29, accentColor, alpha);

        // Dimensions + live target icon pill
        String dims = modelW + "x" + modelH + "x" + modelL;
        g.text(font, SleekTheme.trimText(font, dims, Math.max(24, infoW - 22)),
                infoX, y + 43, SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha), false);

        if (!lastTargetIcon.isEmpty()) {
            int iconX = x + cardW - 24;
            int iconY = y + 45;
            SleekTheme.fillRounded(g, iconX - 2, iconY - 2, 20, 20, 4,
                    SleekTheme.withAlpha(SleekTheme.CONTROL_BG, alpha));
            SleekTheme.drawBorder(g, iconX - 2, iconY - 2, 20, 20,
                    SleekTheme.withAlpha(chameleonColor, alpha * 0.55f));
            g.item(lastTargetIcon, iconX, iconY);
        }

        // Bottom active-layer micro-bar
        float layerFrac = totalLayers > 0 ? Mth.clamp((float) Math.max(1, dispLayer) / totalLayers, 0f, 1f) : 1f;
        SleekTheme.drawAnimatedProgressBar(g, infoX, y + cardH - 9, Math.max(20, infoW - 24), 2,
                layerFrac, animTime, accentColor, chameleonColor, alpha * 0.9f);

        g.disableScissor();
        return cardH;
    }

    private static void renderHologramViewport(GuiGraphicsExtractor g, LocalPlayer player, BlockPos origin,
                                               int vx, int vy, int vw, int vh,
                                               float yaw, float pitch, int accentColor, int chameleonColor,
                                               float animTime, float alpha) {
        g.enableScissor(vx + 1, vy + 1, vx + vw - 1, vy + vh - 1);

        float cosY = (float) Math.cos(yaw);
        float sinY = (float) Math.sin(yaw);
        float cosP = (float) Math.cos(pitch);
        float sinP = (float) Math.sin(pitch);

        float hx = (modelW / normSpan) * 0.5f;
        float hy = (modelH / normSpan) * 0.5f;
        float hz = (modelL / normSpan) * 0.5f;

        float cx = vx + vw * 0.5f;
        float cy = vy + vh * 0.5f + 1.5f;
        float scalePx = Math.min(vw, vh) * 0.64f;
        float camDist = 2.45f;

        // 1. Project 8 bounding box corners & draw crisp wireframe prism
        float[][] corners = {
                {-hx, -hy, -hz}, {hx, -hy, -hz}, {hx, -hy, hz}, {-hx, -hy, hz},
                {-hx,  hy, -hz}, {hx,  hy, -hz}, {hx,  hy, hz}, {-hx,  hy, hz}
        };
        int[] px = new int[8];
        int[] py = new int[8];
        for (int i = 0; i < 8; i++) {
            float x = corners[i][0], y = corners[i][1], z = corners[i][2];
            float rx = x * cosY - z * sinY;
            float rz = x * sinY + z * cosY;
            float ry = y * cosP - rz * sinP;
            float fz = y * sinP + rz * cosP;
            float p = camDist / Math.max(0.4f, camDist - fz);
            px[i] = Math.round(cx + rx * scalePx * p);
            py[i] = Math.round(cy - ry * scalePx * p);
        }
        int boxCol = SleekTheme.withAlpha(SleekTheme.lerpColor(0x4094A3B8, accentColor, 0.35f), alpha);
        int[][] edges = {
                {0,1},{1,2},{2,3},{3,0},
                {4,5},{5,6},{6,7},{7,4},
                {0,4},{1,5},{2,6},{3,7}
        };
        for (int[] e : edges) {
            SleekTheme.drawLine(g, px[e[0]], py[e[0]], px[e[1]], py[e[1]], boxCol);
        }

        // 2. Active-layer laser scanline plane
        float scanY = Mth.clamp(displayLayerY * (modelH / normSpan), -hy, hy);
        float[][] scanCorners = {{-hx, scanY, -hz}, {hx, scanY, -hz}, {hx, scanY, hz}, {-hx, scanY, hz}};
        int[] sx = new int[4], sy = new int[4];
        for (int i = 0; i < 4; i++) {
            float x = scanCorners[i][0], y = scanCorners[i][1], z = scanCorners[i][2];
            float rx = x * cosY - z * sinY;
            float rz = x * sinY + z * cosY;
            float ry = y * cosP - rz * sinP;
            float fz = y * sinP + rz * cosP;
            float p = camDist / Math.max(0.4f, camDist - fz);
            sx[i] = Math.round(cx + rx * scalePx * p);
            sy[i] = Math.round(cy - ry * scalePx * p);
        }
        float scanPulse = 0.65f + 0.35f * (float) Math.sin(animTime * 4.5f);
        int laserCol = SleekTheme.withAlpha(chameleonColor, alpha * 0.72f * scanPulse);
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            SleekTheme.drawLine(g, sx[i], sy[i], sx[j], sy[j], laserCol);
        }

        // 3. Project voxels & back-to-front depth sort
        for (int i = 0, n = voxels.size(); i < n; i++) {
            VoxelNode v = voxels.get(i);
            float rx = v.nx * cosY - v.nz * sinY;
            float rz = v.nx * sinY + v.nz * cosY;
            float ry = v.ny * cosP - rz * sinP;
            float fz = v.ny * sinP + rz * cosP;
            float p = camDist / Math.max(0.4f, camDist - fz);
            v.projX = cx + rx * scalePx * p;
            v.projY = cy - ry * scalePx * p;
            v.projDepth = fz;
            v.projScale = p;
        }
        voxels.sort(Comparator.comparingDouble(v -> v.projDepth));

        int dispLayerIdx = Math.max(0, BlueprintManager.getDisplayLayerNumber() - 1);
        int dotBase = Math.max(2, Math.round(scalePx / Math.max(8f, Math.min(18f, normSpan))));

        for (int i = 0, n = voxels.size(); i < n; i++) {
            VoxelNode v = voxels.get(i);
            int ix = Math.round(v.projX);
            int iy = Math.round(v.projY);
            int sz = Math.max(1, Math.round(dotBase * v.projScale));

            if (v.hasTarget) {
                float pulse = 0.6f + 0.4f * (float) Math.sin(animTime * 9.0f);
                g.fill(ix - 2, iy - 2, ix + 3, iy + 3, SleekTheme.withAlpha(0xFFFFFFFF, alpha * pulse));
                continue;
            }
            if (v.hasWrong) {
                g.fill(ix - 1, iy - 1, ix + 2, iy + 2, SleekTheme.withAlpha(SleekTheme.STATUS_AMBER, alpha * 0.9f));
                continue;
            }
            if (v.placedFrac >= 0.45f) {
                int col = SleekTheme.lerpColor(v.baseColor, accentColor, 0.32f);
                int topCol = SleekTheme.lerpColor(col, 0xFFFFFFFF, 0.25f);
                int half = Math.max(1, sz / 2);
                g.fill(ix - half, iy - half, ix + half + 1, iy + half + 1, SleekTheme.withAlpha(col, alpha * 0.92f));
                g.fill(ix - half, iy - half, ix + half + 1, iy - half + 1, SleekTheme.withAlpha(topCol, alpha * 0.95f));
            } else if (v.localY == dispLayerIdx) {
                g.fill(ix, iy, ix + 2, iy + 2, SleekTheme.withAlpha(chameleonColor, alpha * 0.62f));
            } else {
                g.fill(ix, iy, ix + 1, iy + 1, SleekTheme.withAlpha(0x3694A3B8, alpha));
            }
        }

        // 4. Live pulsing player beacon
        float plx = (float) ((player.getX() - origin.getX()) / normSpan - (modelW / normSpan) * 0.5);
        float ply = (float) ((player.getY() - origin.getY()) / normSpan - (modelH / normSpan) * 0.5);
        float plz = (float) ((player.getZ() - origin.getZ()) / normSpan - (modelL / normSpan) * 0.5);
        plx = Mth.clamp(plx, -0.7f, 0.7f);
        ply = Mth.clamp(ply, -0.7f, 0.7f);
        plz = Mth.clamp(plz, -0.7f, 0.7f);
        float rx = plx * cosY - plz * sinY;
        float rz = plx * sinY + plz * cosY;
        float ry = ply * cosP - rz * sinP;
        float fz = ply * sinP + rz * cosP;
        float p = camDist / Math.max(0.4f, camDist - fz);
        int bx = Math.round(cx + rx * scalePx * p);
        int by = Math.round(cy - ry * scalePx * p);
        float bPulse = 0.5f + 0.5f * (float) Math.sin(animTime * 5.2f);
        g.fill(bx - 2, by - 2, bx + 3, by + 3, SleekTheme.withAlpha(accentColor, alpha * 0.55f * bPulse));
        g.fill(bx - 1, by - 1, bx + 2, by + 2, SleekTheme.withAlpha(0xFFFFFFFF, alpha));

        g.disableScissor();
    }

    private static void rebuildLattice(Blueprint bp, BlockPos origin,
                                       net.minecraft.world.level.block.Rotation rot, ClientLevel level) {
        cachedBp = bp;
        cachedOrigin = origin;
        cachedRot = rot;
        voxels.clear();

        modelW = Math.max(1, bp.rotatedWidth(rot));
        modelH = Math.max(1, bp.height());
        modelL = Math.max(1, bp.rotatedLength(rot));
        normSpan = Math.max(1f, Math.max(modelW, Math.max(modelH, modelL)));

        int gx = Math.min(MAX_GRID, modelW);
        int gy = Math.min(MAX_GRID, modelH);
        int gz = Math.min(MAX_GRID, modelL);

        VoxelNode[][][] grid = new VoxelNode[gx][gy][gz];
        List<BlueprintManager.PlacedBlock> blocks = BlueprintManager.getPlacedBlocks();
        for (int i = 0, n = blocks.size(); i < n; i++) {
            BlueprintManager.PlacedBlock pb = blocks.get(i);
            BlockPos wp = pb.worldPos();
            int lx = Mth.clamp(wp.getX() - origin.getX(), 0, modelW - 1);
            int ly = Mth.clamp(wp.getY() - origin.getY(), 0, modelH - 1);
            int lz = Mth.clamp(wp.getZ() - origin.getZ(), 0, modelL - 1);

            int cx = Math.min(gx - 1, (lx * gx) / modelW);
            int cy = Math.min(gy - 1, (ly * gy) / modelH);
            int cz = Math.min(gz - 1, (lz * gz) / modelL);

            VoxelNode node = grid[cx][cy][cz];
            if (node == null) {
                float nx = ((cx + 0.5f) / gx - 0.5f) * (modelW / normSpan);
                float ny = ((cy + 0.5f) / gy - 0.5f) * (modelH / normSpan);
                float nz = ((cz + 0.5f) / gz - 0.5f) * (modelL / normSpan);
                node = new VoxelNode(nx, ny, nz, ly);
                node.baseColor = SleekTheme.deriveChameleonAccent(pb.expectedState(), level, wp, SleekTheme.ACCENT_CYAN);
                grid[cx][cy][cz] = node;
                voxels.add(node);
            }
            node.worldPositions.add(wp);
        }
        refreshLiveStatus(level);
    }

    private static void refreshLiveStatus(ClientLevel level) {
        if (level == null || voxels.isEmpty()) return;
        BlockPos activeTarget = HumanPlacer.getCurrentTargetPos();

        for (int i = 0, n = voxels.size(); i < n; i++) {
            VoxelNode node = voxels.get(i);
            int done = 0;
            int count = node.worldPositions.size();
            boolean wrong = false;
            boolean target = false;

            for (int j = 0; j < count; j++) {
                BlockPos wp = node.worldPositions.get(j);
                if (activeTarget != null && wp.equals(activeTarget)) target = true;
                if (!level.isLoaded(wp)) continue;
                BlockState exp = BlueprintManager.getExpectedState(wp);
                if (exp == null) {
                    done++;
                    continue;
                }
                BlockState act = level.getBlockState(wp);
                if (BlueprintManager.isBlockSatisfied(level, wp, act, exp)) {
                    done++;
                } else if (!act.canBeReplaced()) {
                    wrong = true;
                }
            }
            node.placedFrac = count > 0 ? (float) done / count : 0f;
            node.hasWrong = wrong && done < count;
            node.hasTarget = target;
        }
    }
}
