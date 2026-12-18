package com.sleek.ui;

import com.sleek.survival.SurvivalSupplyManager;
import com.mojang.blaze3d.platform.InputConstants;
import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintLibrary;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.config.SleekSessionStore;
import com.sleek.human.HumanPlacer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class SleekDashboardScreen extends Screen {

    private enum Tab {
        BLUEPRINTS("Blueprints", "Load, position & build schematics"),
        MATERIALS("Block List", "Blocks & items needed for this build"),
        HUMANIZER("Humanizer", "Camera curves, rhythm & quirks"),
        SURVIVAL("Survival", "Scaffolding & chest restocking"),
        SAFETY("Safety", "Main-account guards & HUD");

        final String label;
        final String subtitle;

        Tab(String label, String subtitle) {
            this.label = label;
            this.subtitle = subtitle;
        }
    }

    private record ToggleRow(String id, String title, String desc, Supplier<Boolean> getter, Consumer<Boolean> setter) {}
    private record SliderRow(String id, String title, String desc, float min, float max,
                             Supplier<Float> getter, Consumer<Float> setter,
                             java.util.function.Function<Float, String> formatter) {}

    private final Screen parent;
    private Tab activeTab = Tab.BLUEPRINTS;

    private long lastFrameNanos = System.nanoTime();
    private float openProgress = 0f;
    private final Map<String, Float> toggleAnim = new HashMap<>();

    private SliderRow draggingSlider = null;
    private int draggingSliderX = 0;
    private int draggingSliderW = 1;
    private double blueprintScroll = 0;
    private double humanizerScroll = 0;
    private double survivalScroll = 0;
    private double safetyScroll = 0;

    private int winX, winY, winW, winH;
    private static final int SIDEBAR_W = 136;

    private final List<ClickZone> clickZones = new ArrayList<>();
    private final List<SliderHitbox> sliderHitboxes = new ArrayList<>();

    private record ClickZone(int x, int y, int w, int h, Runnable action) {}
    private record SliderHitbox(int x, int y, int w, int h, SliderRow row) {}

    public SleekDashboardScreen(Screen parent) {
        super(Component.literal("Sleek Client"));
        this.parent = parent;
        BlueprintLibrary.refresh();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        SleekConfig.save();
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        graphics.fill(0, 0, this.width, this.height, SleekTheme.BACKDROP);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        long now = System.nanoTime();
        float dt = Math.min(0.05f, (now - lastFrameNanos) / 1_000_000_000f);
        lastFrameNanos = now;
        openProgress = Math.min(1f, openProgress + dt * 7.5f);

        clickZones.clear();
        sliderHitboxes.clear();

        extractBackground(g, mouseX, mouseY, delta);

        winW = Math.min(548, this.width - 24);
        winH = Math.min(346, this.height - 24);
        winX = (this.width - winW) / 2;
        int slideOffset = Math.round((1f - easeOutCubic(openProgress)) * 12f);
        winY = (this.height - winH) / 2 + slideOffset;

        SleekTheme.fillRounded(g, winX, winY, winW, winH, 7, SleekTheme.WINDOW_BG);
        SleekTheme.drawBorder(g, winX, winY, winW, winH, SleekTheme.BORDER_SUBTLE);
        g.fillGradient(winX + 10, winY, winX + winW - 10, winY + 2, SleekTheme.ACCENT_CYAN, SleekTheme.ACCENT_INDIGO);

        drawSidebar(g, mouseX, mouseY);

        int contentX = winX + SIDEBAR_W + 14;
        int contentY = winY + 14;
        int contentW = winW - SIDEBAR_W - 28;
        int contentH = winH - 28;

        drawHeader(g, contentX, contentY, contentW, mouseX, mouseY);

        int bodyY = contentY + 38;
        int bodyH = contentH - 38;

        switch (activeTab) {
            case BLUEPRINTS -> drawBlueprintsTab(g, contentX, bodyY, contentW, bodyH, mouseX, mouseY);
            case HUMANIZER  -> drawHumanizerTab(g, contentX, bodyY, contentW, bodyH, mouseX, mouseY, dt);
            case SURVIVAL   -> drawSurvivalTab(g, contentX, bodyY, contentW, bodyH, mouseX, mouseY, dt);
            case SAFETY     -> drawSafetyTab(g, contentX, bodyY, contentW, bodyH, mouseX, mouseY, dt);
            case MATERIALS  -> MaterialsPanel.render(g, this.font, contentX, bodyY, contentW, bodyH, mouseX, mouseY,
                    (cx, cy, cw, ch, action) -> clickZones.add(new ClickZone(cx, cy, cw, ch, action)));
        }
    }

    private void drawSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        SleekTheme.fillRounded(g, winX + 1, winY + 2, SIDEBAR_W, winH - 3, 6, SleekTheme.SIDEBAR_BG);
        g.fill(winX + SIDEBAR_W, winY + 2, winX + SIDEBAR_W + 1, winY + winH - 2, SleekTheme.BORDER_SUBTLE);

        int bx = winX + 14;
        int by = winY + 16;
        SleekTheme.fillRounded(g, bx, by + 2, 7, 7, 3, SleekTheme.ACCENT_CYAN);
        g.text(this.font, "SLEEK", bx + 12, by + 1, SleekTheme.TEXT_PRIMARY, false);
        SleekTheme.drawBadge(g, this.font, "CLIENT", bx + 52, by - 1, 0x2638BDF8, SleekTheme.ACCENT_CYAN);
        g.text(this.font, "v1.0  MC 26.3", bx, by + 14, SleekTheme.TEXT_MUTED, false);

        g.fill(winX + 12, by + 29, winX + SIDEBAR_W - 12, by + 30, SleekTheme.BORDER_SUBTLE);

        int navY = by + 40;
        for (Tab tab : Tab.values()) {
            int itemX = winX + 10;
            int itemW = SIDEBAR_W - 20;
            int itemH = 26;
            boolean selected = tab == activeTab;
            boolean hovered = SleekTheme.isHovered(mouseX, mouseY, itemX, navY, itemW, itemH);

            if (selected) {
                SleekTheme.fillRounded(g, itemX, navY, itemW, itemH, 5, 0x2238BDF8);
                SleekTheme.fillRounded(g, itemX, navY + 5, 3, itemH - 10, 1, SleekTheme.ACCENT_CYAN);
            } else if (hovered) {
                SleekTheme.fillRounded(g, itemX, navY, itemW, itemH, 5, 0x14FFFFFF);
            }

            int textColor = selected ? SleekTheme.TEXT_PRIMARY : (hovered ? SleekTheme.TEXT_PRIMARY : SleekTheme.TEXT_SECONDARY);
            g.text(this.font, tab.label, itemX + 11, navY + 9, textColor, false);

            clickZones.add(new ClickZone(itemX, navY, itemW, itemH, () -> activeTab = tab));
            navY += itemH + 5;
        }

        int cardX = winX + 10;
        int cardW = SIDEBAR_W - 20;
        int cardH = 44;
        int cardY = winY + winH - cardH - 12;

        SleekTheme.fillRounded(g, cardX, cardY, cardW, cardH, 5, SleekTheme.CARD_BG);
        SleekTheme.drawBorder(g, cardX, cardY, cardW, cardH, SleekTheme.BORDER_SUBTLE);

        int dotColor = SleekTheme.STATUS_GREEN;
        SleekTheme.fillRounded(g, cardX + 8, cardY + 10, 5, 5, 2, dotColor);
        g.text(this.font, "Navigator", cardX + 17, cardY + 8, SleekTheme.TEXT_PRIMARY, false);
        g.text(this.font, "Built-in A* Engine", cardX + 8, cardY + 24, SleekTheme.STATUS_GREEN, false);
    }

    private void drawHeader(GuiGraphicsExtractor g, int x, int y, int w, int mouseX, int mouseY) {
        g.text(this.font, activeTab.label, x, y + 2, SleekTheme.TEXT_PRIMARY, false);
        g.text(this.font, activeTab.subtitle, x, y + 14, SleekTheme.TEXT_SECONDARY, false);

        int closeSize = 20;
        int closeX = x + w - closeSize;
        boolean closeHover = SleekTheme.isHovered(mouseX, mouseY, closeX, y + 2, closeSize, closeSize);
        SleekTheme.fillRounded(g, closeX, y + 2, closeSize, closeSize, 4, closeHover ? 0x38F87171 : SleekTheme.CARD_BG);
        SleekTheme.drawBorder(g, closeX, y + 2, closeSize, closeSize, SleekTheme.BORDER_SUBTLE);
        g.text(this.font, "x", closeX + 7, y + 7, closeHover ? SleekTheme.STATUS_RED : SleekTheme.TEXT_SECONDARY, false);
        clickZones.add(new ClickZone(closeX, y + 2, closeSize, closeSize, this::onClose));

        g.fill(x, y + 29, x + w, y + 30, SleekTheme.BORDER_SUBTLE);
    }

    private void drawBlueprintsTab(GuiGraphicsExtractor g, int x, int y, int w, int h, int mouseX, int mouseY) {
        // Top Action Bar (responsive widths so buttons never overlap at high GUI scales)
        int btnH = 20;
        boolean compact = w < 350;
        int folderW = compact ? 64 : 78;
        int refreshW = compact ? 48 : 56;
        int hutW = compact ? 70 : 88;
        int gapX = 5;

        drawActionButton(g, x, y, folderW, btnH, compact ? "Folder" : "Open Folder", false, mouseX, mouseY, BlueprintLibrary::openFolder);
        drawActionButton(g, x + folderW + gapX, y, refreshW, btnH, "Refresh", false, mouseX, mouseY, BlueprintLibrary::refresh);
        drawActionButton(g, x + folderW + refreshW + gapX * 2, y, hutW, btnH, compact ? "Test Hut" : "Load Test Hut", false, mouseX, mouseY, BlueprintManager::loadDemoHut);

        BlueprintLibrary.BlueprintEntry selectedFile = BlueprintLibrary.getSelected();
        if (selectedFile != null) {
            int usedLeft = folderW + refreshW + hutW + gapX * 3;
            int loadW = Math.min(110, Math.max(66, w - usedLeft));
            drawActionButton(g, x + w - loadW, y, loadW, btnH, loadW < 86 ? "Load" : "Load & Place", true, mouseX, mouseY,
                    () -> BlueprintManager.loadFromFile(selectedFile.path()));
        }

        int curY = y + btnH + 8;

        // Parse Error Banner (if a schematic failed to load)
        String lastErr = BlueprintManager.getLastError();
        if (lastErr != null && !lastErr.isEmpty()) {
            int errH = 20;
            SleekTheme.fillRounded(g, x, curY, w, errH, 5, 0x28F87171);
            SleekTheme.drawBorder(g, x, curY, w, errH, 0x80F87171);
            g.text(this.font, SleekTheme.trimText(this.font, lastErr, w - 16), x + 8, curY + 6, SleekTheme.STATUS_RED, false);
            curY += errH + 6;
        }

        // Active World Placement Control Card (shown whenever a blueprint is placed!)
        if (BlueprintManager.hasPlacement()) {
            int cardH = 82;
            SleekTheme.fillRounded(g, x, curY, w, cardH, 6, SleekTheme.CARD_BG);
            SleekTheme.drawBorder(g, x, curY, w, cardH, SleekTheme.BORDER_ACCENT);

            String activeName = SleekTheme.trimText(this.font, BlueprintManager.getActiveBlueprint().name(), Math.max(60, w - 140));
            int pct = Math.round(BlueprintManager.getProgress() * 100f);
            String progressLabel = BlueprintManager.getPlacedCount() + " / " + BlueprintManager.getTotalCount() + " (" + pct + "%)";

            g.text(this.font, activeName, x + 10, curY + 8, SleekTheme.TEXT_PRIMARY, false);
            g.text(this.font, progressLabel, x + w - this.font.width(progressLabel) - 10, curY + 8, SleekTheme.ACCENT_CYAN, false);

            // Progress bar
            int barX = x + 10;
            int barY = curY + 21;
            int barW = w - 20;
            SleekTheme.fillRounded(g, barX, barY, barW, 4, 2, SleekTheme.CONTROL_BG);
            int fillW = Math.round(barW * BlueprintManager.getProgress());
            if (fillW > 0) {
                SleekTheme.fillRounded(g, barX, barY, Math.max(4, fillW), 4, 2, SleekTheme.ACCENT_CYAN);
            }

            // Row 1 controls: Move Here | Rotate 90° | Start / Resume / Stop Build | Clear
            int row1Y = curY + 31;
            boolean building = HumanPlacer.isRunning();
            boolean pausedSession = SleekClient.isPaused() && HumanPlacer.isSessionActive();
            String mainBtnLabel = building ? "Stop Building" : (pausedSession ? "Resume Building" : "Start Building");

            drawActionButton(g, x + 10, row1Y, 72, 18, "Place Here", false, mouseX, mouseY, BlueprintManager::placeInFrontOfPlayer);
            drawActionButton(g, x + 86, row1Y, 64, 18, "Rotate 90", false, mouseX, mouseY, BlueprintManager::rotateClockwise);
            drawActionButton(g, x + 154, row1Y, Math.max(68, w - 218), 18,
                    mainBtnLabel, !building, mouseX, mouseY, () -> {
                        if (building) {
                            HumanPlacer.stop();
                        } else if (pausedSession) {
                            SleekClient.setPaused(false);
                            onClose();
                        } else {
                            HumanPlacer.start();
                            onClose(); // Drop straight into the world to watch Sleek build!
                        }
                    });
            drawActionButton(g, x + w - 58, row1Y, 48, 18, "Clear", false, mouseX, mouseY, BlueprintManager::clearPlacement);

            // Row 2 controls: Fine X / Y / Z Nudge
            int row2Y = curY + 55;
            g.text(this.font, "Nudge:", x + 10, row2Y + 5, SleekTheme.TEXT_MUTED, false);
            int nx = x + 52;
            drawActionButton(g, nx, row2Y, 26, 17, "X-", false, mouseX, mouseY, () -> BlueprintManager.nudge(-1, 0, 0));
            drawActionButton(g, nx + 29, row2Y, 26, 17, "X+", false, mouseX, mouseY, () -> BlueprintManager.nudge(1, 0, 0));
            drawActionButton(g, nx + 64, row2Y, 26, 17, "Y-", false, mouseX, mouseY, () -> BlueprintManager.nudge(0, -1, 0));
            drawActionButton(g, nx + 93, row2Y, 26, 17, "Y+", false, mouseX, mouseY, () -> BlueprintManager.nudge(0, 1, 0));
            drawActionButton(g, nx + 128, row2Y, 26, 17, "Z-", false, mouseX, mouseY, () -> BlueprintManager.nudge(0, 0, -1));
            drawActionButton(g, nx + 157, row2Y, 26, 17, "Z+", false, mouseX, mouseY, () -> BlueprintManager.nudge(0, 0, 1));

            int hideBtnW = w >= 330 ? 78 : 50;
            String hideLabel = w >= 330 ? "Save & Hide" : "Hide";
            drawActionButton(g, x + w - hideBtnW - 10, row2Y, hideBtnW, 17, hideLabel, false, mouseX, mouseY,
                    () -> SleekSessionStore.saveAndHideBlueprint(this.minecraft));

            curY += cardH + 8;
        } else if (SleekSessionStore.hasSavedBlueprint(this.minecraft)) {
            SleekSessionStore.WorldSession saved = SleekSessionStore.getSavedSession(this.minecraft);
            if (saved != null) {
                int cardH = 48;
                SleekTheme.fillRounded(g, x, curY, w, cardH, 6, SleekTheme.CARD_BG);
                SleekTheme.drawBorder(g, x, curY, w, cardH, SleekTheme.BORDER_ACCENT);

                String savedName = saved.blueprintName != null ? saved.blueprintName : "Saved Blueprint";
                String coordsLabel = saved.originX + ", " + saved.originY + ", " + saved.originZ;
                String titleText = SleekTheme.trimText(this.font, "Saved Session: " + savedName,
                        Math.max(70, w - this.font.width(coordsLabel) - 26));
                g.text(this.font, titleText, x + 10, curY + 8, SleekTheme.TEXT_PRIMARY, false);
                g.text(this.font, coordsLabel, x + w - this.font.width(coordsLabel) - 10, curY + 8, SleekTheme.ACCENT_CYAN, false);

                int btnY = curY + 24;
                boolean sameDim = SleekSessionStore.isSavedBlueprintInCurrentDimension(this.minecraft);
                if (sameDim) {
                    int discardW = 62;
                    int resumeW = Math.max(96, w - discardW - 26);
                    drawActionButton(g, x + 10, btnY, resumeW, 18, "Resume Saved Session", true, mouseX, mouseY,
                            () -> SleekSessionStore.resumeSavedBlueprint(this.minecraft));
                    drawActionButton(g, x + w - discardW - 10, btnY, discardW, 18, "Discard", false, mouseX, mouseY,
                            () -> SleekSessionStore.discardSavedBlueprint(this.minecraft));
                } else {
                    String shortDim = saved.dimensionId != null ? saved.dimensionId.replace("minecraft:", "") : "other dim";
                    String hint = SleekTheme.trimText(this.font, "Saved in " + shortDim + " (return to resume)", Math.max(80, w - 88));
                    g.text(this.font, hint, x + 10, btnY + 5, SleekTheme.TEXT_MUTED, false);
                    drawActionButton(g, x + w - 72, btnY, 62, 18, "Discard", false, mouseX, mouseY,
                            () -> SleekSessionStore.discardSavedBlueprint(this.minecraft));
                }

                curY += cardH + 8;
            }
        }

        // Blueprint File List
        int listH = Math.max(60, (y + h) - curY);
        SleekTheme.fillRounded(g, x, curY, w, listH, 6, 0x900A0D14);
        SleekTheme.drawBorder(g, x, curY, w, listH, SleekTheme.BORDER_SUBTLE);

        List<BlueprintLibrary.BlueprintEntry> items = BlueprintLibrary.getEntries();
        if (items.isEmpty()) {
            String msg1 = "No .litematic or .schem files in schematics/ yet";
            String msg2 = "Click 'Load Test Hut' above to test Sleek right now!";
            g.text(this.font, msg1, x + (w - this.font.width(msg1)) / 2, curY + listH / 2 - 10, SleekTheme.TEXT_PRIMARY, false);
            g.text(this.font, msg2, x + (w - this.font.width(msg2)) / 2, curY + listH / 2 + 3, SleekTheme.ACCENT_CYAN, false);
            return;
        }

        int rowH = 30;
        int gap = 5;
        int pad = 7;
        int totalContentH = items.size() * (rowH + gap) + pad;
        int maxScroll = Math.max(0, totalContentH - listH);
        blueprintScroll = Math.clamp(blueprintScroll, 0, maxScroll);
        int rightPad = maxScroll > 0 ? (pad + 6) : pad;

        int clipTop = curY + 2;
        int clipBottom = curY + listH - 2;
        g.enableScissor(x + 2, clipTop, x + w - 2, clipBottom);
        int itemY = curY + pad - (int) blueprintScroll;

        for (BlueprintLibrary.BlueprintEntry entry : items) {
            int rowX = x + pad;
            int rowW = w - pad - rightPad;
            boolean isSelected = selectedFile != null && selectedFile.path().equals(entry.path());
            int hitTop = Math.max(itemY, clipTop);
            int hitBottom = Math.min(itemY + rowH, clipBottom);
            boolean visible = hitBottom > hitTop;
            boolean hovered = visible && SleekTheme.isHovered(mouseX, mouseY, rowX, hitTop, rowW, hitBottom - hitTop);

            if (visible) {
                SleekTheme.fillRounded(g, rowX, itemY, rowW, rowH, 5,
                        isSelected ? 0x2638BDF8 : (hovered ? SleekTheme.CARD_HOVER : SleekTheme.CARD_BG));
                SleekTheme.drawBorder(g, rowX, itemY, rowW, rowH,
                        isSelected ? SleekTheme.ACCENT_CYAN : SleekTheme.BORDER_SUBTLE);

                String displayName = SleekTheme.trimText(this.font, entry.name(), Math.max(40, rowW - 86));
                g.text(this.font, displayName, rowX + 10, itemY + 6, SleekTheme.TEXT_PRIMARY, false);
                g.text(this.font, entry.formattedSize(), rowX + 10, itemY + 17, SleekTheme.TEXT_MUTED, false);

                SleekTheme.drawBadge(g, this.font, entry.format(), rowX + rowW - 64, itemY + 8,
                        isSelected ? 0x3538BDF8 : SleekTheme.CONTROL_BG,
                        isSelected ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_SECONDARY);

                clickZones.add(new ClickZone(rowX, hitTop, rowW, hitBottom - hitTop, () -> BlueprintLibrary.setSelected(entry)));
            }
            itemY += rowH + gap;
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 6, curY + 5, listH - 10, blueprintScroll, maxScroll, totalContentH);
    }

    private void drawHumanizerTab(GuiGraphicsExtractor g, int x, int y, int w, int h, int mouseX, int mouseY, float dt) {
        SleekConfig cfg = SleekConfig.get();

        String[] presets = {"Hyper-Realistic", "Chill Survival", "Fast Builder"};
        int pillGap = 6;
        int pillW = (w - pillGap * 2) / 3;
        for (int i = 0; i < presets.length; i++) {
            String p = presets[i];
            int px = x + i * (pillW + pillGap);
            boolean active = p.equals(cfg.preset);
            drawActionButton(g, px, y, pillW, 20, p, active, mouseX, mouseY, () -> cfg.applyPreset(p));
        }

        int curY = y + 26;
        List<SliderRow> sliders = List.of(
                new SliderRow("aim_smooth", "Aim Smoothness", "Curved head turns synced to server",
                        0.15f, 1.0f, () -> cfg.aimSmoothness, v -> { cfg.aimSmoothness = v; cfg.preset = "Custom"; },
                        v -> Math.round(v * 100) + "%"),
                new SliderRow("build_speed", "Build Speed", "Natural click rhythm & burst speed",
                        0.10f, 1.0f, () -> cfg.buildSpeed, v -> { cfg.buildSpeed = v; cfg.preset = "Custom"; },
                        v -> String.format(Locale.US, "%.1f blk/s", 1.0f + v * 4.5f)),
                new SliderRow("aim_jitter", "Face Aim Variance", "Avoid aiming dead-center on blocks",
                        0.0f, 1.0f, () -> cfg.aimJitter, v -> { cfg.aimJitter = v; cfg.preset = "Custom"; },
                        v -> Math.round(v * 100) + "%"),
                new SliderRow("pause_chance", "Thinking Pause Rate", "Occasional natural breather pauses",
                        0.0f, 1.0f, () -> cfg.pauseChance, v -> { cfg.pauseChance = v; cfg.preset = "Custom"; },
                        v -> Math.round(v * 100) + "%")
        );

        List<ToggleRow> toggles = List.of(
                new ToggleRow("layer_by_layer", "Layer-by-Layer Mode", "Finish layer 1 completely before moving to layer 2+",
                        () -> cfg.layerByLayer, v -> { cfg.layerByLayer = v; BlueprintManager.markStatsDirty(); }),
                new ToggleRow("cluster", "Smart Cluster Building", "Finish nearby same-block areas naturally",
                        () -> cfg.clusterBuilding, v -> cfg.clusterBuilding = v),
                new ToggleRow("glance", "Glance at Friends", "Briefly look toward nearby players",
                        () -> cfg.glanceAtPlayers, v -> cfg.glanceAtPlayers = v),
                new ToggleRow("mistakes", "Occasional Micro-Mistakes", "Rare realistic misplace & fix",
                        () -> cfg.microMistakes, v -> cfg.microMistakes = v)
        );

        int totalContentH = sliders.size() * 37 + toggles.size() * 33;
        int listH = Math.max(40, (y + h) - curY);
        int maxScroll = Math.max(0, totalContentH - listH);
        humanizerScroll = Math.clamp(humanizerScroll, 0, maxScroll);
        int cardW = maxScroll > 0 ? (w - 8) : w;
        int clipTop = curY;
        int clipBottom = y + h;

        g.enableScissor(x - 2, clipTop, x + w + 2, clipBottom);
        int drawY = curY - (int) humanizerScroll;
        for (SliderRow row : sliders) {
            if (drawY + 34 > clipTop && drawY < clipBottom) {
                drawSliderCard(g, x, drawY, cardW, row, mouseX, mouseY, clipTop, clipBottom);
            }
            drawY += 37;
        }
        for (ToggleRow row : toggles) {
            if (drawY + 30 > clipTop && drawY < clipBottom) {
                drawToggleCard(g, x, drawY, cardW, row, mouseX, mouseY, dt, clipTop, clipBottom);
            }
            drawY += 33;
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 4, curY + 2, listH - 4, humanizerScroll, maxScroll, totalContentH);
    }

    private void drawSurvivalTab(GuiGraphicsExtractor g, int x, int y, int w, int h, int mouseX, int mouseY, float dt) {
        SleekConfig cfg = SleekConfig.get();
        int curY = y;

        // 1. Supply Chests Control Card
        int cardH = 42;
        SleekTheme.fillRounded(g, x, curY, w, cardH, 6, SleekTheme.CARD_BG);
        SleekTheme.drawBorder(g, x, curY, w, cardH, SleekTheme.BORDER_ACCENT);

        int count = SurvivalSupplyManager.getTaggedCount();
        g.text(this.font, "Supply Chests", x + 10, curY + 6, SleekTheme.TEXT_PRIMARY, false);
        SleekTheme.drawBadge(g, this.font, count + " Tagged", x + w - this.font.width(count + " Tagged") - 20, curY + 4,
                count > 0 ? 0x2634D399 : SleekTheme.CONTROL_BG,
                count > 0 ? SleekTheme.STATUS_GREEN : SleekTheme.TEXT_MUTED);

        int btnY = curY + 21;
        drawActionButton(g, x + 10, btnY, 130, 16, "Scan Nearby (24b)", true, mouseX, mouseY,
                () -> SurvivalSupplyManager.scanNearbyChests(24));
        drawActionButton(g, x + 146, btnY, 108, 16, "Tag Looked-At", false, mouseX, mouseY,
                SurvivalSupplyManager::toggleLookedAtChest);
        drawActionButton(g, x + w - 58, btnY, 48, 16, "Clear", false, mouseX, mouseY,
                SurvivalSupplyManager::clearTaggedChests);

        curY += cardH + 5;

        // 2. Water Sources Control Card (works at ANY distance via native multi-tier A*!)
        SleekTheme.fillRounded(g, x, curY, w, cardH, 6, SleekTheme.CARD_BG);
        SleekTheme.drawBorder(g, x, curY, w, cardH, SleekTheme.BORDER_ACCENT);

        int waterCount = SurvivalSupplyManager.getTaggedWaterCount();
        g.text(this.font, "Water Sources", x + 10, curY + 6, SleekTheme.TEXT_PRIMARY, false);
        SleekTheme.drawBadge(g, this.font, waterCount + " Tagged", x + w - this.font.width(waterCount + " Tagged") - 20, curY + 4,
                waterCount > 0 ? 0x2A06B6D4 : SleekTheme.CONTROL_BG,
                waterCount > 0 ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_MUTED);

        int wBtnY = curY + 21;
        drawActionButton(g, x + 10, wBtnY, 130, 16, "Scan Water (24b)", true, mouseX, mouseY,
                () -> SurvivalSupplyManager.scanNearbyWaterSources(24));
        drawActionButton(g, x + 146, wBtnY, 108, 16, "Tag Looked-At", false, mouseX, mouseY,
                SurvivalSupplyManager::toggleLookedAtWaterSource);
        drawActionButton(g, x + w - 58, wBtnY, 48, 16, "Clear", false, mouseX, mouseY,
                SurvivalSupplyManager::clearTaggedWaterSources);

        curY += cardH + 6;

        List<ToggleRow> toggles = List.of(
                new ToggleRow("scaff", "Use Bamboo Scaffolding", "Climb real scaffolding instead of dirt pillars",
                        () -> cfg.useBambooScaffolding, v -> cfg.useBambooScaffolding = v),
                new ToggleRow("scaff_clean", "Auto-Cleanup Scaffolding", "Break bottom scaffolding & collect drops",
                        () -> cfg.cleanupScaffolding, v -> cfg.cleanupScaffolding = v),
                new ToggleRow("scaff_keep", "Keep Scaff. Until Done", "Leave scaffolding/temp towers up until build finishes",
                        () -> cfg.keepScaffoldingUntilDone, v -> cfg.keepScaffoldingUntilDone = v),
                new ToggleRow("temp_solid", "Temp Solid Support Blocks", "Use Cobblestone & Pickaxe when scaffolding can't support",
                        () -> cfg.useTempSolidBlocks, v -> cfg.useTempSolidBlocks = v),
                new ToggleRow("temp_clean", "Auto-Cleanup Temp Blocks", "Mine back temporary solid blocks & recover drops",
                        () -> cfg.cleanupTempSolidBlocks, v -> cfg.cleanupTempSolidBlocks = v),
                new ToggleRow("restock", "Survival Chest Restocking", "Walk to tagged chests & pull needed blocks",
                        () -> cfg.autoRestockChests, v -> cfg.autoRestockChests = v),
                new ToggleRow("sort", "Auto-Sort Hotbar", "Keep tools, scaffolding, blocks & food tidy",
                        () -> cfg.autoSortHotbar, v -> cfg.autoSortHotbar = v)
        );

        SliderRow threshold = new SliderRow("restock_pct", "Restock Trigger Threshold", "Walk to chests when stack drops below",
                0.05f, 0.50f, () -> cfg.restockThreshold, v -> cfg.restockThreshold = v,
                v -> Math.round(v * 100) + "% stack");

        int totalContentH = toggles.size() * 32 + 37;
        int listH = Math.max(40, (y + h) - curY);
        int maxScroll = Math.max(0, totalContentH - listH);
        survivalScroll = Math.clamp(survivalScroll, 0, maxScroll);
        int cardW = maxScroll > 0 ? (w - 8) : w;

        int clipTop = curY;
        int clipBottom = y + h;
        g.enableScissor(x - 2, clipTop, x + w + 2, clipBottom);
        int drawY = curY - (int) survivalScroll;
        for (ToggleRow row : toggles) {
            if (drawY + 30 > clipTop && drawY < clipBottom) {
                drawToggleCard(g, x, drawY, cardW, row, mouseX, mouseY, dt, clipTop, clipBottom);
            }
            drawY += 32;
        }
        if (drawY + 34 > clipTop && drawY < clipBottom) {
            drawSliderCard(g, x, drawY + 1, cardW, threshold, mouseX, mouseY, clipTop, clipBottom);
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 4, curY + 2, listH - 4, survivalScroll, maxScroll, totalContentH);
    }

    private void drawSafetyTab(GuiGraphicsExtractor g, int x, int y, int w, int h, int mouseX, int mouseY, float dt) {
        SleekConfig cfg = SleekConfig.get();
        int curY = y;

        List<ToggleRow> toggles = List.of(
                new ToggleRow("manual", "Touch WASD = Instant Pause", "Immediately hand control back to you",
                        () -> cfg.pauseOnManualInput, v -> cfg.pauseOnManualInput = v),
                new ToggleRow("eat", "Auto-Eat in Survival", "Eat hotbar food naturally when hungry",
                        () -> cfg.autoEat, v -> cfg.autoEat = v),
                new ToggleRow("dmg", "Pause on Mob / Fall Damage", "Protect your main account automatically",
                        () -> cfg.pauseOnDamage, v -> cfg.pauseOnDamage = v),
                new ToggleRow("minor_fall", "Ignore Minor Fall Scrapes", "Keep building on <=2 heart falls (pauses on hits)",
                        () -> cfg.ignoreMinorFallDamage, v -> cfg.ignoreMinorFallDamage = v),
                new ToggleRow("clutch", "Planned Water Descent", "Deliberately water-drop off high roofs & scoop back up",
                        () -> cfg.waterBucketClutch, v -> cfg.waterBucketClutch = v),
                new ToggleRow("emerg_clutch", "Emergency MLG Clutch", "Auto-reflex water clutch on unplanned falls (off = human)",
                        () -> cfg.emergencyWaterClutch, v -> cfg.emergencyWaterClutch = v),
                new ToggleRow("hud", "Show Minimal Corner HUD", "Display Sleek status pill while playing",
                        () -> cfg.showHud, v -> cfg.showHud = v),
                new ToggleRow("debug_logs", "Verbose Debug Logs", "Write [Sleek] logs (off = vanilla-clean latest.log)",
                        () -> cfg.debugLogs, v -> cfg.debugLogs = v)
        );

        SliderRow minHp = new SliderRow("min_hp", "Emergency Pause Health", "Auto-pause if health drops under",
                2.0f, 9.5f, () -> cfg.minHealthHearts, v -> cfg.minHealthHearts = v,
                v -> String.format(Locale.US, "%.1f Hearts", v));

        int totalContentH = toggles.size() * 34 + 38;
        int maxScroll = Math.max(0, totalContentH - h);
        safetyScroll = Math.clamp(safetyScroll, 0, maxScroll);
        int cardW = maxScroll > 0 ? (w - 8) : w;

        int clipTop = curY;
        int clipBottom = curY + h;
        g.enableScissor(x - 2, clipTop, x + w + 2, clipBottom);
        int drawY = curY - (int) safetyScroll;
        for (ToggleRow row : toggles) {
            if (drawY + 30 > clipTop && drawY < clipBottom) {
                drawToggleCard(g, x, drawY, cardW, row, mouseX, mouseY, dt, clipTop, clipBottom);
            }
            drawY += 34;
        }
        if (drawY + 34 > clipTop && drawY < clipBottom) {
            drawSliderCard(g, x, drawY + 2, cardW, minHp, mouseX, mouseY, clipTop, clipBottom);
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 4, curY + 2, h - 4, safetyScroll, maxScroll, totalContentH);
    }

    private void drawToggleCard(GuiGraphicsExtractor g, int x, int y, int w, ToggleRow row, int mouseX, int mouseY,
                                float dt, int clipTop, int clipBottom) {
        int h = 30;
        int hitTop = Math.max(y, clipTop);
        int hitBottom = Math.min(y + h, clipBottom);
        boolean hovered = hitBottom > hitTop && SleekTheme.isHovered(mouseX, mouseY, x, hitTop, w, hitBottom - hitTop);
        boolean enabled = row.getter().get();

        float cur = toggleAnim.getOrDefault(row.id(), enabled ? 1f : 0f);
        float target = enabled ? 1f : 0f;
        cur += (target - cur) * Math.min(1f, dt * 14f);
        toggleAnim.put(row.id(), cur);

        SleekTheme.drawGlassCard(g, x, y, w, h, hovered);
        g.text(this.font, row.title(), x + 10, y + 6, SleekTheme.TEXT_PRIMARY, false);
        g.text(this.font, row.desc(), x + 10, y + 17, SleekTheme.TEXT_MUTED, false);

        SleekTheme.drawTogglePill(g, x + w - 38, y + 8, enabled, cur);

        if (hitBottom > hitTop) {
            clickZones.add(new ClickZone(x, hitTop, w, hitBottom - hitTop, () -> {
                row.setter().accept(!row.getter().get());
                SleekConfig.save();
            }));
        }
    }

    private void drawSliderCard(GuiGraphicsExtractor g, int x, int y, int w, SliderRow row, int mouseX, int mouseY,
                                int clipTop, int clipBottom) {
        int h = 34;
        int hitTop = Math.max(y, clipTop);
        int hitBottom = Math.min(y + h, clipBottom);
        boolean hovered = (hitBottom > hitTop && SleekTheme.isHovered(mouseX, mouseY, x, hitTop, w, hitBottom - hitTop))
                || (draggingSlider != null && draggingSlider.id().equals(row.id()));
        float rawVal = row.getter().get();
        float norm = (rawVal - row.min()) / (row.max() - row.min());

        SleekTheme.drawGlassCard(g, x, y, w, h, hovered);
        g.text(this.font, row.title(), x + 10, y + 6, SleekTheme.TEXT_PRIMARY, false);

        String formatted = row.formatter().apply(rawVal);
        int valW = this.font.width(formatted);
        g.text(this.font, formatted, x + w - valW - 10, y + 6, SleekTheme.ACCENT_CYAN, false);

        int sliderX = x + 10;
        int sliderY = y + 17;
        int sliderW = w - 20;
        SleekTheme.drawSlider(g, sliderX, sliderY, sliderW, norm, hovered);

        int sTop = Math.max(sliderY - 2, clipTop);
        int sBottom = Math.min(sliderY + 14, clipBottom);
        if (sBottom > sTop) {
            sliderHitboxes.add(new SliderHitbox(sliderX - 4, sTop, sliderW + 8, sBottom - sTop, row));
        }
    }

    private void drawActionButton(GuiGraphicsExtractor g, int x, int y, int w, int h, String label,
                                  boolean accent, int mouseX, int mouseY, Runnable onClick) {
        boolean hovered = SleekTheme.isHovered(mouseX, mouseY, x, y, w, h);
        int bg = accent
                ? (hovered ? 0x4538BDF8 : 0x2E38BDF8)
                : (hovered ? SleekTheme.CARD_HOVER : SleekTheme.CARD_BG);
        int border = accent ? SleekTheme.ACCENT_CYAN : (hovered ? SleekTheme.BORDER_ACCENT : SleekTheme.BORDER_SUBTLE);

        SleekTheme.fillRounded(g, x, y, w, h, 5, bg);
        SleekTheme.drawBorder(g, x, y, w, h, border);

        int textW = this.font.width(label);
        g.text(this.font, label, x + (w - textW) / 2, y + (h - 7) / 2,
                accent ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_PRIMARY, false);

        clickZones.add(new ClickZone(x, y, w, h, onClick));
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            for (SliderHitbox box : sliderHitboxes) {
                if (SleekTheme.isHovered(event.x(), event.y(), box.x(), box.y(), box.w(), box.h())) {
                    draggingSlider = box.row();
                    draggingSliderX = box.x() + 4;
                    draggingSliderW = Math.max(1, box.w() - 8);
                    updateDraggingSlider(event.x());
                    return true;
                }
            }
            for (ClickZone zone : clickZones) {
                if (SleekTheme.isHovered(event.x(), event.y(), zone.x(), zone.y(), zone.w(), zone.h())) {
                    zone.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingSlider != null && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            updateDraggingSlider(event.x());
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingSlider != null) {
            draggingSlider = null;
            SleekConfig.save();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (activeTab == Tab.BLUEPRINTS) {
            blueprintScroll -= scrollY * 22.0;
            return true;
        } else if (activeTab == Tab.HUMANIZER) {
            humanizerScroll -= scrollY * 20.0;
            return true;
        } else if (activeTab == Tab.MATERIALS) {
            MaterialsPanel.scroll(scrollY);
            return true;
        } else if (activeTab == Tab.SURVIVAL) {
            survivalScroll -= scrollY * 20.0;
            return true;
        } else if (activeTab == Tab.SAFETY) {
            safetyScroll -= scrollY * 20.0;
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void updateDraggingSlider(double mouseX) {
        float norm = (float) Math.clamp((mouseX - draggingSliderX) / draggingSliderW, 0.0, 1.0);
        float value = draggingSlider.min() + norm * (draggingSlider.max() - draggingSlider.min());
        draggingSlider.setter().accept(value);
    }

    private static float easeOutCubic(float t) {
        float inv = 1f - t;
        return 1f - inv * inv * inv;
    }
}