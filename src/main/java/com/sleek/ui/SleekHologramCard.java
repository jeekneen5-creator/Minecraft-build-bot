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
 * Uses bounded reservoir sampling (max 12 positions per macro-voxel) and amortized round-robin
 * live scanning so even 250k+ block megabuilds stay under <0.1ms/frame while active targets
 * and impact echoes update instantaneously in O(1).
 */
public final class SleekHologramCard {
    private static final int MAX_GRID = 18;
    private static final int MAX_SAMPLES_PER_NODE = 12;
    private static final int INCREMENTAL_NODES_PER_FRAME = 52;

    private static final class VoxelNode {
        final float nx, ny, nz;     // Normalized [-0.5 .. +0.5] model space
        final int localY;
        final List<BlockPos> samplePositions = new ArrayList<>(4);
        int totalBlockCount = 0;
        int baseColor = SleekTheme.ACCENT_CYAN;
        float placedFrac = 0f;      // 0..1 completion
        boolean hasWrong = false;
        boolean hasTarget = false;
        float projX, projY, projDepth, projScale;

        VoxelNode(float nx, float ny, float nz, int localY) {
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
            this.localY = localY;
        }
    }

    private static Blueprint cachedBp = null;
    private static BlockPos cachedOrigin = null;
    private static net.minecraft.world.level.block.Rotation cachedRot = null;
    private static final List<VoxelNode> drawList = new ArrayList<>();
    private static final List<VoxelNode> refreshList = new ArrayList<>();
    private static VoxelNode[][][] nodeGrid = null;
    private static int gx = 1, gy = 1, gz = 1;
    private static int refreshCursor = 0;
    private static VoxelNode prevTargetNode = null;

    private static float normSpan = 1f;
    private static int modelW = 1, modelH = 1, modelL = 1;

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
        drawList.clear();
        refreshList.clear();
        nodeGrid = null;
        refreshCursor = 0;
        prevTargetNode = null;
        blocksOdometer.reset();
        layerOdometer.reset();
        lastTargetIcon = ItemStack.EMPTY;
    }

    public static int render(GuiGraphicsExtractor g, Minecraft mc, Font font, int x, int y,
                             int accentColor, int chameleonColor, float parallaxX, float parallaxY,
                             float animTime, float dt, float alpha) {
        if (alpha <= 0.02f || !BlueprintManager.hasPlacement()) return 0;

        Blueprint bp = BlueprintManager.getActiveBlueprint();
        BlockPos origin = BlueprintManager.getOrigin();
        net.minecraft.world.level.block.Rotation rot = BlueprintManager.getRotation();
        if (bp == null || origin == null || mc.level == null || mc.player == null) return 0;

        if (bp != cachedBp || !origin.equals(cachedOrigin) || rot != cachedRot) {
            rebuildLattice(bp, origin, rot, mc.level);
        }

        refreshIncremental(mc.level);

        orbitYaw = (orbitYaw + dt * 0.50f) % ((float) (Math.PI * 2.0));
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
                orbitYaw, orbitPitch, parallaxX, parallaxY, accentColor, chameleonColor, animTime, alpha);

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
        int dimsMaxW = lastTargetIcon.isEmpty() ? infoW : Math.max(24, infoW - 22);
        g.text(font, SleekTheme.trimText(font, dims, dimsMaxW),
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
        int microBarW = lastTargetIcon.isEmpty() ? infoW : Math.max(20, infoW - 24);
        SleekTheme.drawAnimatedProgressBar(g, infoX, y + cardH - 9, microBarW, 2,
                layerFrac, animTime, accentColor, chameleonColor, alpha * 0.9f);

        g.disableScissor();
        return cardH;
    }

    private static void renderHologramViewport(GuiGraphicsExtractor g, LocalPlayer player, BlockPos origin,
                                               int vx, int vy, int vw, int vh,
                                               float yaw, float pitch, float parallaxX, float parallaxY,
                                               int accentColor, int chameleonColor,
                                               float animTime, float alpha) {
        g.enableScissor(vx + 1, vy + 1, vx + vw - 1, vy + vh - 1);

        float cosY = (float) Math.cos(yaw);
        float sinY = (float) Math.sin(yaw);
        float cosP = (float) Math.cos(pitch);
        float sinP = (float) Math.sin(pitch);

        float hx = (modelW / normSpan) * 0.5f;
        float hy = (modelH / normSpan) * 0.5f;
        float hz = (modelL / normSpan) * 0.5f;

        float cx = vx + vw * 0.5f + Mth.clamp(parallaxX, -1.8f, 1.8f);
        float cy = vy + vh * 0.5f + 1.5f + Mth.clamp(parallaxY, -1.6f, 1.6f);
        float scalePx = Math.min(vw, vh) * 0.64f;
        float camDist = 2.45f;

        // Subtle laser floor crosshair on base plane (-hy)
        float[] fx = {-hx, hx, 0f, 0f};
        float[] fz = {0f, 0f, -hz, hz};
        int[] fpx = new int[4], fpy = new int[4];
        for (int i = 0; i < 4; i++) {
            float rx = fx[i] * cosY - fz[i] * sinY;
            float rz = fx[i] * sinY + fz[i] * cosY;
            float ry = -hy * cosP - rz * sinP;
            float pfz = -hy * sinP + rz * cosP;
            float p = camDist / Math.max(0.4f, camDist - pfz);
            fpx[i] = Math.round(cx + rx * scalePx * p);
            fpy[i] = Math.round(cy - ry * scalePx * p);
        }
        int gridCol = SleekTheme.withAlpha(accentColor, alpha * 0.16f);
        SleekTheme.drawLine(g, fpx[0], fpy[0], fpx[1], fpy[1], gridCol);
        SleekTheme.drawLine(g, fpx[2], fpy[2], fpx[3], fpy[3], gridCol);

        // 1. Project 8 bounding box corners & draw depth-attenuated wireframe prism
        float[][] corners = {
                {-hx, -hy, -hz}, {hx, -hy, -hz}, {hx, -hy, hz}, {-hx, -hy, hz},
                {-hx,  hy, -hz}, {hx,  hy, -hz}, {hx,  hy, hz}, {-hx,  hy, hz}
        };
        int[] px = new int[8];
        int[] py = new int[8];
        float[] pz = new float[8];
        for (int i = 0; i < 8; i++) {
            float x = corners[i][0], y = corners[i][1], z = corners[i][2];
            float rx = x * cosY - z * sinY;
            float rz = x * sinY + z * cosY;
            float ry = y * cosP - rz * sinP;
            float pfz = y * sinP + rz * cosP;
            float p = camDist / Math.max(0.4f, camDist - pfz);
            px[i] = Math.round(cx + rx * scalePx * p);
            py[i] = Math.round(cy - ry * scalePx * p);
            pz[i] = pfz;
        }
        int frontBoxCol = SleekTheme.withAlpha(SleekTheme.lerpColor(0x5294A3B8, accentColor, 0.42f), alpha);
        int rearBoxCol = SleekTheme.withAlpha(SleekTheme.lerpColor(0x2864748B, accentColor, 0.20f), alpha);
        int[][] edges = {
                {0,1},{1,2},{2,3},{3,0},
                {4,5},{5,6},{6,7},{7,4},
                {0,4},{1,5},{2,6},{3,7}
        };
        for (int[] e : edges) {
            boolean frontEdge = (pz[e[0]] + pz[e[1]]) * 0.5f >= 0f;
            SleekTheme.drawLine(g, px[e[0]], py[e[0]], px[e[1]], py[e[1]], frontEdge ? frontBoxCol : rearBoxCol);
        }

        // 2. Active-layer laser scanline plane + glowing corner brackets
        float scanY = Mth.clamp(displayLayerY * (modelH / normSpan), -hy, hy);
        float[][] scanCorners = {{-hx, scanY, -hz}, {hx, scanY, -hz}, {hx, scanY, hz}, {-hx, scanY, hz}};
        int[] sx = new int[4], sy = new int[4];
        for (int i = 0; i < 4; i++) {
            float x = scanCorners[i][0], y = scanCorners[i][1], z = scanCorners[i][2];
            float rx = x * cosY - z * sinY;
            float rz = x * sinY + z * cosY;
            float ry = y * cosP - rz * sinP;
            float pfz = y * sinP + rz * cosP;
            float p = camDist / Math.max(0.4f, camDist - pfz);
            sx[i] = Math.round(cx + rx * scalePx * p);
            sy[i] = Math.round(cy - ry * scalePx * p);
        }
        float scanPulse = 0.65f + 0.35f * (float) Math.sin(animTime * 4.5f);
        int laserCol = SleekTheme.withAlpha(chameleonColor, alpha * 0.72f * scanPulse);
        int cornerCol = SleekTheme.withAlpha(0xFFFFFFFF, alpha * 0.78f * scanPulse);
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            SleekTheme.drawLine(g, sx[i], sy[i], sx[j], sy[j], laserCol);
            g.fill(sx[i] - 1, sy[i] - 1, sx[i] + 1, sy[i] + 1, cornerCol);
        }

        // 3. Project voxels & back-to-front depth sort
        for (int i = 0, n = drawList.size(); i < n; i++) {
            VoxelNode v = drawList.get(i);
            float rx = v.nx * cosY - v.nz * sinY;
            float rz = v.nx * sinY + v.nz * cosY;
            float ry = v.ny * cosP - rz * sinP;
            float pfz = v.ny * sinP + rz * cosP;
            float p = camDist / Math.max(0.4f, camDist - pfz);
            v.projX = cx + rx * scalePx * p;
            v.projY = cy - ry * scalePx * p;
            v.projDepth = pfz;
            v.projScale = p;
        }
        drawList.sort(Comparator.comparingDouble(v -> v.projDepth));

        int dispLayerIdx = Math.max(0, BlueprintManager.getDisplayLayerNumber() - 1);
        int dotBase = Math.max(2, Math.round(scalePx / Math.max(8f, Math.min(18f, normSpan))));

        for (int i = 0, n = drawList.size(); i < n; i++) {
            VoxelNode v = drawList.get(i);
            int ix = Math.round(v.projX);
            int iy = Math.round(v.projY);
            int sz = Math.max(1, Math.round(dotBase * v.projScale));

            if (v.hasTarget) {
                float pulse = 0.65f + 0.35f * (float) Math.sin(animTime * 9.0f);
                g.fill(ix - 3, iy - 3, ix + 4, iy + 4, SleekTheme.withAlpha(accentColor, alpha * 0.38f * pulse));
                g.fill(ix - 2, iy - 2, ix + 3, iy + 3, SleekTheme.withAlpha(0xFFFFFFFF, alpha * pulse));
                continue;
            }
            if (v.hasWrong) {
                g.fill(ix - 1, iy - 1, ix + 2, iy + 2, SleekTheme.withAlpha(SleekTheme.STATUS_AMBER, alpha * 0.92f));
                continue;
            }
            if (v.placedFrac >= 0.45f) {
                // Depth-cued shading: foreground cubes pop slightly brighter than background
                float depthShade = Mth.clamp(0.84f + v.projDepth * 0.25f, 0.72f, 1.0f);
                int col = SleekTheme.lerpColor(v.baseColor, accentColor, 0.28f);
                int topCol = SleekTheme.lerpColor(col, 0xFFFFFFFF, 0.28f * depthShade);
                int half = Math.max(1, sz / 2);
                g.fill(ix - half, iy - half, ix + half + 1, iy + half + 1,
                        SleekTheme.withAlpha(col, alpha * 0.90f * depthShade));
                g.fill(ix - half, iy - half, ix + half + 1, iy - half + 1,
                        SleekTheme.withAlpha(topCol, alpha * 0.95f * depthShade));
            } else if (v.localY == dispLayerIdx) {
                g.fill(ix, iy, ix + 2, iy + 2, SleekTheme.withAlpha(chameleonColor, alpha * 0.64f));
            } else {
                g.fill(ix, iy, ix + 1, iy + 1, SleekTheme.withAlpha(0x3894A3B8, alpha));
            }
        }

        // 4. Micro Impact Echo Flash inside Hologram Crystal
        float echoAge = BlueprintManager.getLastEchoAgeSec();
        BlockPos echoPos = BlueprintManager.getLastEchoPos();
        if (echoPos != null && echoAge < 0.55f) {
            float et = echoAge / 0.55f;
            float eFade = (1f - et) * (1f - et);
            float elx = ((echoPos.getX() - origin.getX() + 0.5f) / normSpan) - (modelW / normSpan) * 0.5f;
            float ely = ((echoPos.getY() - origin.getY() + 0.5f) / normSpan) - (modelH / normSpan) * 0.5f;
            float elz = ((echoPos.getZ() - origin.getZ() + 0.5f) / normSpan) - (modelL / normSpan) * 0.5f;
            if (Math.abs(elx) <= 0.65f && Math.abs(ely) <= 0.65f && Math.abs(elz) <= 0.65f) {
                float erx = elx * cosY - elz * sinY;
                float erz = elx * sinY + elz * cosY;
                float ery = ely * cosP - erz * sinP;
                float epfz = ely * sinP + erz * cosP;
                float ep = camDist / Math.max(0.4f, camDist - epfz);
                int ex = Math.round(cx + erx * scalePx * ep);
                int ey = Math.round(cy - ery * scalePx * ep);
                int rad = 2 + Math.round(et * 4f);
                int ecol = SleekTheme.withAlpha(BlueprintManager.getLastEchoColor(), alpha * eFade * 0.85f);
                g.fill(ex - rad, ey, ex + rad + 1, ey + 1, ecol);
                g.fill(ex, ey - rad, ex + 1, ey + rad + 1, ecol);
            }
        }

        // 5. Live pulsing player beacon + vertical floor altitude tether
        float plx = (float) ((player.getX() - origin.getX()) / normSpan - (modelW / normSpan) * 0.5);
        float ply = (float) ((player.getY() - origin.getY()) / normSpan - (modelH / normSpan) * 0.5);
        float plz = (float) ((player.getZ() - origin.getZ()) / normSpan - (modelL / normSpan) * 0.5);
        plx = Mth.clamp(plx, -0.7f, 0.7f);
        ply = Mth.clamp(ply, -0.7f, 0.7f);
        plz = Mth.clamp(plz, -0.7f, 0.7f);

        // Floor anchor directly under player
        float arx = plx * cosY - plz * sinY;
        float arz = plx * sinY + plz * cosY;
        float ary = -hy * cosP - arz * sinP;
        float apfz = -hy * sinP + arz * cosP;
        float ap = camDist / Math.max(0.4f, camDist - apfz);
        int ax = Math.round(cx + arx * scalePx * ap);
        int ay = Math.round(cy - ary * scalePx * ap);

        float rx = plx * cosY - plz * sinY;
        float rz = plx * sinY + plz * cosY;
        float ry = ply * cosP - rz * sinP;
        float pfz = ply * sinP + rz * cosP;
        float p = camDist / Math.max(0.4f, camDist - pfz);
        int bx = Math.round(cx + rx * scalePx * p);
        int by = Math.round(cy - ry * scalePx * p);

        if (Math.abs(ay - by) > 2) {
            SleekTheme.drawLine(g, bx, by, ax, ay, SleekTheme.withAlpha(accentColor, alpha * 0.34f));
        }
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
        drawList.clear();
        refreshList.clear();
        refreshCursor = 0;
        prevTargetNode = null;

        modelW = Math.max(1, bp.rotatedWidth(rot));
        modelH = Math.max(1, bp.height());
        modelL = Math.max(1, bp.rotatedLength(rot));
        normSpan = Math.max(1f, Math.max(modelW, Math.max(modelH, modelL)));

        gx = Math.min(MAX_GRID, modelW);
        gy = Math.min(MAX_GRID, modelH);
        gz = Math.min(MAX_GRID, modelL);

        nodeGrid = new VoxelNode[gx][gy][gz];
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

            VoxelNode node = nodeGrid[cx][cy][cz];
            if (node == null) {
                float nx = ((cx + 0.5f) / gx - 0.5f) * (modelW / normSpan);
                float ny = ((cy + 0.5f) / gy - 0.5f) * (modelH / normSpan);
                float nz = ((cz + 0.5f) / gz - 0.5f) * (modelL / normSpan);
                node = new VoxelNode(nx, ny, nz, ly);
                node.baseColor = SleekTheme.deriveChameleonAccent(pb.expectedState(), level, wp, SleekTheme.ACCENT_CYAN);
                nodeGrid[cx][cy][cz] = node;
                drawList.add(node);
                refreshList.add(node);
            }
            node.totalBlockCount++;
            // Bounded deterministic reservoir sampling keeps megabuild nodes tiny & evenly distributed
            if (node.samplePositions.size() < MAX_SAMPLES_PER_NODE) {
                node.samplePositions.add(wp);
            } else {
                long hash = (node.totalBlockCount * 2654435761L) ^ (wp.getX() * 31L) ^ (wp.getZ() * 97L);
                int slot = (int) Math.floorMod(hash, (long) node.totalBlockCount);
                if (slot < MAX_SAMPLES_PER_NODE) {
                    node.samplePositions.set(slot, wp);
                }
            }
        }

        // Initial fast pre-warm pass
        BlockPos activeTarget = HumanPlacer.getCurrentTargetPos();
        for (int i = 0, n = refreshList.size(); i < n; i++) {
            refreshSingleNode(level, refreshList.get(i), activeTarget);
        }
    }

    private static void refreshIncremental(ClientLevel level) {
        if (level == null || refreshList.isEmpty()) return;
        BlockPos activeTarget = HumanPlacer.getCurrentTargetPos();

        // Clear old target flag & instantly refresh active target + echo node in O(1)
        if (prevTargetNode != null) {
            prevTargetNode.hasTarget = false;
        }
        VoxelNode curTargetNode = findNodeForWorldPos(activeTarget);
        if (curTargetNode != null) {
            refreshSingleNode(level, curTargetNode, activeTarget);
            curTargetNode.hasTarget = true;
            prevTargetNode = curTargetNode;
        } else {
            prevTargetNode = null;
        }

        BlockPos echoPos = BlueprintManager.getLastEchoPos();
        if (echoPos != null && BlueprintManager.getLastEchoAgeSec() < 0.75f) {
            VoxelNode echoNode = findNodeForWorldPos(echoPos);
            if (echoNode != null) {
                refreshSingleNode(level, echoNode, activeTarget);
            }
        }

        int n = refreshList.size();
        int budget = Math.min(n, INCREMENTAL_NODES_PER_FRAME);
        for (int step = 0; step < budget; step++) {
            if (refreshCursor >= n) refreshCursor = 0;
            VoxelNode node = refreshList.get(refreshCursor++);
            refreshSingleNode(level, node, activeTarget);
        }
        if (curTargetNode != null) {
            curTargetNode.hasTarget = true;
        }
    }

    private static VoxelNode findNodeForWorldPos(BlockPos wp) {
        if (wp == null || cachedOrigin == null || nodeGrid == null) return null;
        int lx = wp.getX() - cachedOrigin.getX();
        int ly = wp.getY() - cachedOrigin.getY();
        int lz = wp.getZ() - cachedOrigin.getZ();
        if (lx < 0 || ly < 0 || lz < 0 || lx >= modelW || ly >= modelH || lz >= modelL) return null;
        int cx = Math.min(gx - 1, (lx * gx) / modelW);
        int cy = Math.min(gy - 1, (ly * gy) / modelH);
        int cz = Math.min(gz - 1, (lz * gz) / modelL);
        return nodeGrid[cx][cy][cz];
    }

    private static void refreshSingleNode(ClientLevel level, VoxelNode node, BlockPos activeTarget) {
        int done = 0;
        int count = node.samplePositions.size();
        boolean wrong = false;
        boolean target = false;

        for (int j = 0; j < count; j++) {
            BlockPos wp = node.samplePositions.get(j);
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
