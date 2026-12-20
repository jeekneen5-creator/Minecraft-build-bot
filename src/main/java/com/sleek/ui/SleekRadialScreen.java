package com.sleek.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.human.AutoDigController;
import com.sleek.human.HumanNavigator;
import com.sleek.human.HumanPlacer;
import com.sleek.survival.SurvivalSupplyManager;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Translucent Crosshair Radial Quick-Wheel styled with the active SleekTheme palette.
 * Supports both hold-and-flick (hold G, flick toward slice, release G) and tap-and-click modes.
 */
public class SleekRadialScreen extends Screen {

    private static final int SLICE_COUNT = 6;
    private static final float SLICE_ARC_DEG = 360f / SLICE_COUNT; // 60 deg each
    private static final float SLICE_GAP_DEG = 3.2f;
    private static final float INNER_RADIUS = 33f;
    private static final float OUTER_RADIUS = 94f;
    private static final float HOLD_EXEC_MIN_SEC = 0.16f;

    private record RadialSlice(String label, String hint, ItemStack icon, int accent, Runnable action) {}

    private final KeyMapping triggerKey;
    private final int triggerKeyCode;
    private final boolean triggerIsKeyboard;

    private long lastFrameNanos = System.nanoTime();
    private float openProgress = 0f;
    private float elapsedSec = 0f;
    private boolean keyWasHeld = true;
    private boolean tapClickMode = false;
    private boolean actionExecuted = false;

    private int hoveredSlice = -1;
    private boolean centerHovered = false;
    private final float[] slicePop = new float[SLICE_COUNT];
    private final float[] slicePopVel = new float[SLICE_COUNT];

    public SleekRadialScreen(KeyMapping triggerKey) {
        super(Component.literal("Sleek Quick Wheel"));
        this.triggerKey = triggerKey;
        InputConstants.Key bound = triggerKey != null ? KeyMappingHelper.getBoundKeyOf(triggerKey) : null;
        if (bound != null && bound.getType() == InputConstants.Type.KEYBOARD
                && bound.getValue() != InputConstants.UNKNOWN.getValue()) {
            this.triggerKeyCode = bound.getValue();
            this.triggerIsKeyboard = true;
        } else {
            this.triggerKeyCode = -1;
            this.triggerIsKeyboard = false;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(null);
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        float eased = SleekTheme.easeOutCubic(openProgress);
        graphics.fill(0, 0, this.width, this.height, SleekTheme.setAlpha(0x050810, Math.round(78f * eased)));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.0001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;

        elapsedSec += dt;
        openProgress = Math.min(1f, openProgress + dt * 6.8f);
        float openEase = SleekTheme.easeOutBack(openProgress);
        float alpha = SleekTheme.easeOutCubic(Math.min(1f, openProgress * 1.45f));

        extractBackground(g, mouseX, mouseY, delta);

        // Poll hold-key release (and second-tap close in tap-click mode) via MC 26.3 InputConstants
        if (triggerIsKeyboard && !actionExecuted) {
            boolean down = InputConstants.isKeyDown(triggerKeyCode);
            if (!tapClickMode) {
                if (keyWasHeld && !down) {
                    keyWasHeld = false;
                    if (hoveredSlice >= 0) {
                        RadialSlice[] slices = buildSlices();
                        executeSlice(slices[hoveredSlice]);
                        return;
                    } else if (elapsedSec >= HOLD_EXEC_MIN_SEC) {
                        // Released inside center deadzone after holding -> cancel cleanly
                        onClose();
                        return;
                    } else {
                        // Quick tap -> stay open in tap-and-click mode
                        tapClickMode = true;
                    }
                } else if (down) {
                    keyWasHeld = true;
                }
            } else {
                // In tap-click mode, pressing the trigger key a second time closes the wheel
                if (!keyWasHeld && down) {
                    onClose();
                    return;
                }
                keyWasHeld = down;
            }
        }

        int cx = this.width / 2;
        int cy = this.height / 2;

        // Determine hovered slice from cursor vector
        float dx = mouseX - cx;
        float dy = mouseY - cy;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        int nextHovered = -1;
        boolean nextCenterHover = dist <= (INNER_RADIUS - 3f) * openEase;
        if (dist >= (INNER_RADIUS - 2f) * openEase && dist <= (OUTER_RADIUS + 46f)) {
            // Angle with 0° = top (-90° screen), moving clockwise
            double deg = Math.toDegrees(Math.atan2(dy, dx)) + 90.0;
            if (deg < 0.0) deg += 360.0;
            int idx = (int) Math.floor(((deg + SLICE_ARC_DEG * 0.5) % 360.0) / SLICE_ARC_DEG);
            nextHovered = Math.clamp(idx, 0, SLICE_COUNT - 1);
        }

        if (nextHovered != hoveredSlice) {
            hoveredSlice = nextHovered;
            if (hoveredSlice >= 0 && openProgress > 0.25f) {
                SleekTheme.playHoverSound(this.minecraft);
            }
        }
        if (nextCenterHover != centerHovered) {
            centerHovered = nextCenterHover;
            if (centerHovered && openProgress > 0.35f) {
                SleekTheme.playHoverSound(this.minecraft);
            }
        }

        RadialSlice[] slices = buildSlices();
        boolean liquid = SleekTheme.theme().liquidPhysics;

        // Animate each slice's outward spring pop
        for (int i = 0; i < SLICE_COUNT; i++) {
            float target = (i == hoveredSlice) ? 1f : 0f;
            if (liquid) {
                float force = (target - slicePop[i]) * 360f;
                slicePopVel[i] = (slicePopVel[i] + force * dt) * (float) Math.exp(-17f * dt);
                slicePop[i] += slicePopVel[i] * dt;
                if (Math.abs(target - slicePop[i]) < 0.004f && Math.abs(slicePopVel[i]) < 0.03f) {
                    slicePop[i] = target;
                    slicePopVel[i] = 0f;
                }
            } else {
                slicePop[i] = SleekTheme.approach(slicePop[i], target, 18f, dt);
                slicePopVel[i] = 0f;
            }
        }

        float scale = 0.62f + 0.38f * openEase;
        int winBase = SleekTheme.winBg();
        int cardBase = SleekTheme.cardBg();
        int borderSub = SleekTheme.borderSubtle();
        int primary = SleekTheme.primaryAccent();

        // Draw the 6 annular glass slices
        for (int i = 0; i < SLICE_COUNT; i++) {
            RadialSlice slice = slices[i];
            float pop = Math.clamp(slicePop[i], 0f, 1.35f);
            float popPx = pop * 7.5f;
            float centerDeg = i * SLICE_ARC_DEG - 90f;
            float startDeg = centerDeg - (SLICE_ARC_DEG * 0.5f) + SLICE_GAP_DEG * 0.5f;
            float endDeg = centerDeg + (SLICE_ARC_DEG * 0.5f) - SLICE_GAP_DEG * 0.5f;

            float rIn = (INNER_RADIUS + popPx * 0.55f) * scale;
            float rOut = (OUTER_RADIUS + popPx) * scale;

            int baseFill = SleekTheme.lerpColor(cardBase, SleekTheme.setAlpha(slice.accent(), 92), Math.clamp(pop, 0f, 1f) * 0.72f);
            int fillCol = SleekTheme.withAlpha(baseFill, alpha * 0.94f);
            int rimCol = SleekTheme.withAlpha(
                    SleekTheme.lerpColor(borderSub, slice.accent(), 0.25f + Math.clamp(pop, 0f, 1f) * 0.75f),
                    alpha);
            int innerRimCol = SleekTheme.withAlpha(
                    SleekTheme.lerpColor(borderSub, SleekTheme.lerpColor(slice.accent(), 0xFFFFFFFF, 0.3f), Math.clamp(pop, 0f, 1f) * 0.65f),
                    alpha);

            drawAnnularWedge(g, cx, cy, rIn, rOut, startDeg, endDeg, fillCol, rimCol, innerRimCol, pop > 0.08f ? slice.accent() : 0, pop * alpha);

            // Slice icon & compact label along center ray
            double rad = Math.toRadians(centerDeg);
            float midR = (rIn + rOut) * 0.5f;
            float iconX = cx + (float) Math.cos(rad) * (midR - 3f);
            float iconY = cy + (float) Math.sin(rad) * (midR - 4f);

            float itemScale = (0.94f + 0.16f * Math.clamp(pop, 0f, 1f)) * Math.min(1.08f, scale);
            var pose = g.pose();
            pose.pushMatrix();
            pose.translate(iconX - 8f * itemScale, iconY - 10f * itemScale);
            pose.scale(itemScale, itemScale);
            g.item(slice.icon(), 0, 0);
            pose.popMatrix();

            int labelW = this.font.width(slice.label());
            int labelCol = SleekTheme.lerpColor(SleekTheme.textSecondary(), SleekTheme.textPrimary(), 0.35f + 0.65f * Math.clamp(pop, 0f, 1f));
            int labelX = Math.round(cx + (float) Math.cos(rad) * (midR + 3f)) - labelW / 2;
            int labelY = Math.round(cy + (float) Math.sin(rad) * (midR + 3f)) + 6;
            g.text(this.font, slice.label(), labelX, labelY, SleekTheme.withAlpha(labelCol, alpha), true);
        }

        // Center Hub Circle
        float hubR = (INNER_RADIUS - 3.5f) * scale;
        int hubAccent = hoveredSlice >= 0 ? slices[hoveredSlice].accent() : primary;
        int hubBg = SleekTheme.withAlpha(
                SleekTheme.lerpColor(winBase, SleekTheme.setAlpha(hubAccent, 64), centerHovered ? 0.42f : 0.12f),
                alpha * 0.96f);
        int hubRim = SleekTheme.withAlpha(
                SleekTheme.lerpColor(borderSub, hubAccent, centerHovered ? 0.95f : (hoveredSlice >= 0 ? 0.65f : 0.35f)),
                alpha);
        drawFilledCircle(g, cx, cy, hubR, hubBg, hubRim);

        // Center Hub text
        if (hoveredSlice >= 0) {
            RadialSlice active = slices[hoveredSlice];
            String title = SleekTheme.trimText(this.font, active.label(), Math.round(hubR * 1.75f));
            String hint = SleekTheme.trimText(this.font, active.hint(), Math.round(hubR * 1.85f));
            g.text(this.font, title, cx - this.font.width(title) / 2, cy - 8,
                    SleekTheme.withAlpha(active.accent(), alpha), false);
            g.text(this.font, hint, cx - this.font.width(hint) / 2, cy + 3,
                    SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);
        } else {
            String brand = "SLEEK";
            String sub = centerHovered ? "Open Menu" : (tapClickMode ? "Click Slice" : "Flick & Release");
            g.text(this.font, brand, cx - this.font.width(brand) / 2, cy - 8,
                    SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);
            g.text(this.font, sub, cx - this.font.width(sub) / 2, cy + 3,
                    SleekTheme.withAlpha(centerHovered ? primary : SleekTheme.textMuted(), alpha), false);
        }

        // Bottom subtle hint pill
        String footer = tapClickMode
                ? "Click a slice or center for Dashboard  •  ESC / Right-Click to close"
                : "Release key to run hovered action  •  Click center for Dashboard";
        int fw = this.font.width(footer);
        int fx = cx - fw / 2;
        int fy = Math.min(this.height - 20, Math.round(cy + OUTER_RADIUS + 20));
        SleekTheme.fillRounded(g, fx - 8, fy - 3, fw + 16, 14, 4, SleekTheme.withAlpha(winBase, alpha * 0.80f));
        g.text(this.font, footer, fx, fy, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha * 0.9f), false);
    }

    /**
     * Draws a crisp annular sector (donut slice) using horizontal scanlines inside its bounding box.
     * Pure 2D GuiGraphicsExtractor fills -> zero OpenGL state leakage and 100% MC 26.3 Vulkan-safe.
     */
    private static void drawAnnularWedge(GuiGraphicsExtractor g, int cx, int cy,
                                         float rIn, float rOut, float startDeg, float endDeg,
                                         int fillCol, int outerRimCol, int innerRimCol,
                                         int glowAccent, float glowAlpha) {
        if (rOut <= rIn + 1f) return;
        int minY = Math.round(cy - rOut - 2f);
        int maxY = Math.round(cy + rOut + 2f);
        int minX = Math.round(cx - rOut - 2f);
        int maxX = Math.round(cx + rOut + 2f);

        float rInSq = rIn * rIn;
        float rOutSq = rOut * rOut;
        float rOutRimInSq = (rOut - 2.1f) * (rOut - 2.1f);
        float rInRimOutSq = (rIn + 1.35f) * (rIn + 1.35f);
        float rGlowOutSq = (rOut + 2.8f) * (rOut + 2.8f);

        float normStart = normalizeDeg(startDeg);
        float normEnd = normalizeDeg(endDeg);
        boolean wraps = normEnd < normStart;

        int glowCol = (glowAccent != 0 && glowAlpha > 0.05f)
                ? SleekTheme.setAlpha(glowAccent, Math.round(68f * Math.min(1f, glowAlpha)))
                : 0;

        for (int py = minY; py <= maxY; py++) {
            float dy = (py + 0.5f) - cy;
            float dySq = dy * dy;
            if (dySq > rGlowOutSq) continue;

            int runStart = Integer.MIN_VALUE;
            int runColor = 0;

            for (int px = minX; px <= maxX; px++) {
                float dx = (px + 0.5f) - cx;
                float dSq = dx * dx + dySq;
                int pixelCol = 0;

                if (dSq >= rInSq && dSq <= rGlowOutSq) {
                    float deg = normalizeDeg((float) Math.toDegrees(Math.atan2(dy, dx)));
                    boolean inAngle = wraps
                            ? (deg >= normStart || deg <= normEnd)
                            : (deg >= normStart && deg <= normEnd);
                    if (inAngle) {
                        if (dSq <= rOutSq) {
                            if (dSq >= rOutRimInSq) {
                                pixelCol = outerRimCol;
                            } else if (dSq <= rInRimOutSq) {
                                pixelCol = innerRimCol;
                            } else {
                                pixelCol = fillCol;
                            }
                        } else if (glowCol != 0) {
                            pixelCol = glowCol;
                        }
                    }
                }

                if (pixelCol != runColor) {
                    if (runColor != 0 && runStart != Integer.MIN_VALUE) {
                        g.fill(runStart, py, px, py + 1, runColor);
                    }
                    runStart = pixelCol != 0 ? px : Integer.MIN_VALUE;
                    runColor = pixelCol;
                }
            }
            if (runColor != 0 && runStart != Integer.MIN_VALUE) {
                g.fill(runStart, py, maxX + 1, py + 1, runColor);
            }
        }
    }

    private static void drawFilledCircle(GuiGraphicsExtractor g, int cx, int cy, float radius, int fillCol, int rimCol) {
        if (radius <= 2f) return;
        int yStart = Math.round(cy - radius);
        int yEnd = Math.round(cy + radius);
        float rSq = radius * radius;
        float innerR = Math.max(0f, radius - 1.5f);
        float innerSq = innerR * innerR;
        for (int py = yStart; py <= yEnd; py++) {
            float dy = (py + 0.5f) - cy;
            float outerSpanSq = rSq - dy * dy;
            if (outerSpanSq <= 0f) continue;
            int outerSpan = (int) Math.round(Math.sqrt(outerSpanSq));
            int ox0 = cx - outerSpan;
            int ox1 = cx + outerSpan;
            float innerSpanSq = innerSq - dy * dy;
            if (innerSpanSq > 0f) {
                int innerSpan = (int) Math.round(Math.sqrt(innerSpanSq));
                int ix0 = Math.clamp(cx - innerSpan, ox0, ox1);
                int ix1 = Math.clamp(cx + innerSpan, ox0, ox1);
                if (ix0 > ox0) g.fill(ox0, py, ix0, py + 1, rimCol);
                if (ix1 > ix0) g.fill(ix0, py, ix1, py + 1, fillCol);
                if (ox1 > ix1) g.fill(ix1, py, ox1, py + 1, rimCol);
            } else {
                g.fill(ox0, py, ox1, py + 1, rimCol);
            }
        }
    }

    private static float normalizeDeg(float deg) {
        float m = deg % 360f;
        return m < 0f ? m + 360f : m;
    }

    private RadialSlice[] buildSlices() {
        Minecraft mc = this.minecraft;
        int primary = SleekTheme.primaryAccent();
        int secondary = SleekTheme.secondaryAccent();
        int status = SleekTheme.statusAccent();

        boolean building = HumanPlacer.isSessionActive();
        boolean digging = AutoDigController.isSessionActive();
        boolean anyActive = building || digging;
        boolean paused = SleekClient.isPaused();
        boolean hasPlacement = BlueprintManager.hasPlacement();
        boolean hasLoaded = BlueprintManager.getActiveBlueprint() != null;

        // Slice 0 (Top): Start / Pause / Resume
        RadialSlice topSlice;
        if (anyActive && !paused) {
            topSlice = new RadialSlice("Pause", "Freeze bot", new ItemStack(Items.CLOCK), SleekTheme.STATUS_AMBER, () -> {
                SleekClient.setPaused(true);
                HumanNavigator.stop(mc);
                notifyOverlay("§e[Sleek] Paused via Quick Wheel");
            });
        } else if (anyActive) {
            topSlice = new RadialSlice("Resume", "Continue job", new ItemStack(Items.EMERALD), status, () -> {
                SleekClient.setPaused(false);
                StaffSafetyGuard.reset();
                notifyOverlay("§b[Sleek] Resumed via Quick Wheel");
            });
        } else if (hasPlacement) {
            topSlice = new RadialSlice("Build", "Start placing", new ItemStack(Items.GRASS_BLOCK), status, () -> {
                SleekClient.setPaused(false);
                HumanPlacer.start();
                notifyOverlay("§a[Sleek] Builder Started");
            });
        } else {
            topSlice = new RadialSlice("Blueprints", "Open library", new ItemStack(Items.FILLED_MAP), primary, () -> {
                if (mc != null) {
                    mc.gui.setScreen(new SleekDashboardScreen(null));
                }
            });
        }

        // Slice 1 (Top-Right): Rotate 90°
        RadialSlice rotateSlice = new RadialSlice("Rotate 90°", hasPlacement ? "Spin build" : "No build",
                new ItemStack(Items.COMPASS), primary, () -> {
            if (BlueprintManager.hasPlacement()) {
                BlueprintManager.rotateClockwise();
                notifyOverlay("§b[Sleek] Rotated schematic 90°");
            } else {
                notifyOverlay("§e[Sleek] Place a blueprint first");
            }
        });

        // Slice 2 (Bottom-Right): Scan Supply Chests
        RadialSlice chestSlice = new RadialSlice("Scan Chests", "24b radius", new ItemStack(Items.CHEST), secondary, () -> {
            int found = SurvivalSupplyManager.scanNearbyChests(24);
            notifyOverlay("§a[Sleek] Tagged " + found + " nearby supply chest" + (found == 1 ? "" : "s"));
        });

        // Slice 3 (Bottom): Stop Bot OR Appearance Studio
        RadialSlice bottomSlice;
        if (anyActive) {
            bottomSlice = new RadialSlice("Stop Bot", "Halt session", new ItemStack(Items.BARRIER), SleekTheme.STATUS_RED, () -> {
                HumanPlacer.stop();
                AutoDigController.stop();
                SleekClient.setPaused(false);
                notifyOverlay("§c[Sleek] Stopped active session");
            });
        } else {
            bottomSlice = new RadialSlice("Themes", "Presets & RGB", new ItemStack(Items.AMETHYST_SHARD), primary, () -> {
                if (mc != null) {
                    mc.gui.setScreen(SleekDashboardScreen.openAppearance(null));
                }
            });
        }

        // Slice 4 (Bottom-Left): Auto-Dig / Stop Dig / Toggle 3x3
        RadialSlice digSlice;
        if (digging) {
            digSlice = new RadialSlice("Stop Dig", "End excavation", new ItemStack(Items.IRON_PICKAXE), SleekTheme.STATUS_AMBER, () -> {
                AutoDigController.stop();
                notifyOverlay("§e[Sleek] Auto-Dig stopped");
            });
        } else if (hasPlacement) {
            digSlice = new RadialSlice("Auto-Dig", SleekConfig.get().dig3x3Mode ? "3x3 Excavate" : "1x1 Excavate",
                    new ItemStack(Items.DIAMOND_PICKAXE), SleekTheme.ACCENT_AMBER, () -> {
                SleekClient.setPaused(false);
                AutoDigController.start(false);
                notifyOverlay("§e[Sleek] Auto-Dig started");
            });
        } else if (mc != null && mc.level != null && AutoDigController.hasQuarryInCurrentDimension(mc.level)) {
            digSlice = new RadialSlice("Dig Quarry", SleekConfig.get().dig3x3Mode ? "3x3 Quarry" : "1x1 Quarry",
                    new ItemStack(Items.DIAMOND_PICKAXE), SleekTheme.ACCENT_AMBER, () -> {
                SleekClient.setPaused(false);
                AutoDigController.startQuarry();
                notifyOverlay("§e[Sleek] Quarry excavation started");
            });
        } else {
            boolean is3x3 = SleekConfig.get().dig3x3Mode;
            digSlice = new RadialSlice(is3x3 ? "3x3 Pick" : "1x1 Pick", "Toggle dig",
                    new ItemStack(Items.NETHERITE_PICKAXE), SleekTheme.ACCENT_AMBER, () -> {
                SleekConfig cfg = SleekConfig.get();
                cfg.dig3x3Mode = !cfg.dig3x3Mode;
                SleekConfig.save();
                notifyOverlay("§e[Sleek] Auto-Dig mode: " + (cfg.dig3x3Mode ? "3x3 Pickaxe" : "1x1 Normal"));
            });
        }

        // Slice 5 (Top-Left): Hologram Toggle / Place Here / Test Hut
        RadialSlice holoSlice;
        if (hasPlacement) {
            boolean vis = BlueprintManager.isHologramVisible();
            holoSlice = new RadialSlice(vis ? "Hide Holo" : "Show Holo", "3D overlay",
                    new ItemStack(vis ? Items.ENDER_EYE : Items.GLASS), SleekTheme.ACCENT_TEAL, () -> {
                boolean nowVis = BlueprintManager.toggleHologramVisible();
                notifyOverlay(nowVis ? "§b[Sleek] 3D Hologram Shown" : "§7[Sleek] 3D Hologram Hidden");
            });
        } else if (hasLoaded) {
            holoSlice = new RadialSlice("Place Here", "Set origin", new ItemStack(Items.CRAFTING_TABLE), primary, () -> {
                BlueprintManager.placeInFrontOfPlayer();
                notifyOverlay("§b[Sleek] Blueprint placed ahead");
            });
        } else {
            holoSlice = new RadialSlice("Test Hut", "Quick demo", new ItemStack(Items.OAK_PLANKS), primary, () -> {
                BlueprintManager.loadDemoHut();
                notifyOverlay("§b[Sleek] Loaded Test Hut");
            });
        }

        return new RadialSlice[]{topSlice, rotateSlice, chestSlice, bottomSlice, digSlice, holoSlice};
    }

    private void executeSlice(RadialSlice slice) {
        if (actionExecuted || slice == null) return;
        actionExecuted = true;
        SleekTheme.playClickSound(this.minecraft, 1.15f);
        // Close wheel first unless the action opens another screen
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(null);
        }
        slice.action().run();
    }

    private void notifyOverlay(String msg) {
        if (this.minecraft != null && this.minecraft.player != null) {
            this.minecraft.gui.hud.setOverlayMessage(Component.literal(msg), false);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
            onClose();
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            if (hoveredSlice >= 0) {
                executeSlice(buildSlices()[hoveredSlice]);
                return true;
            }
            if (centerHovered) {
                actionExecuted = true;
                SleekTheme.playClickSound(this.minecraft, 1.05f);
                if (this.minecraft != null) {
                    this.minecraft.gui.setScreen(new SleekDashboardScreen(null));
                }
                return true;
            }
            onClose();
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }
}
