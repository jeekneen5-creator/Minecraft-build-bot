package com.sleek.ui;

import com.sleek.survival.SurvivalSupplyManager;
import com.mojang.blaze3d.platform.InputConstants;
import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintLibrary;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.config.SleekSessionStore;
import com.sleek.human.AutoDigController;
import com.sleek.human.DigSessionRecorder;
import com.sleek.human.HumanPlacer;
import com.sleek.human.core.QuarryPlannerMath;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class SleekDashboardScreen extends Screen {

    private enum Tab {
        BLUEPRINTS("Blueprints", "Load, position & build schematics", SleekTheme.ACCENT_CYAN, Items.FILLED_MAP),
        MATERIALS("Block List", "Blocks & items needed for this build", SleekTheme.ACCENT_EMERALD, Items.CHEST),
        HUMANIZER("Humanizer", "Camera curves, rhythm & quirks", SleekTheme.ACCENT_VIOLET, Items.SPYGLASS),
        SURVIVAL("Survival", "Digging, XP repair & supply chests", SleekTheme.ACCENT_AMBER, Items.DIAMOND_PICKAXE),
        SAFETY("Safety", "Main-account guards & HUD", SleekTheme.ACCENT_ROSE, Items.SHIELD),
        THEME("Appearance", "Presets, custom colors & glass style", SleekTheme.ACCENT_TEAL, Items.AMETHYST_SHARD);

        final String label;
        final String subtitle;
        final int accent;
        final Item iconItem;

        Tab(String label, String subtitle, int accent, Item iconItem) {
            this.label = label;
            this.subtitle = subtitle;
            this.accent = accent;
            this.iconItem = iconItem;
        }
    }

    private record ToggleRow(String id, String title, String desc, Supplier<Boolean> getter, Consumer<Boolean> setter) {}
    private record SliderRow(String id, String title, String desc, float min, float max,
                             Supplier<Float> getter, Consumer<Float> setter,
                             java.util.function.Function<Float, String> formatter) {}

    private static final String BRAND_WORD = "SLEEK";
    private static final float[] TYPE_CLICK_PITCHES = {0.95f, 1.04f, 1.13f, 1.22f, 1.32f};
    private static boolean bootSplashPlayedThisLaunch = false;
    private static Tab lastActiveTab = Tab.BLUEPRINTS;

    private final Screen parent;
    private Tab activeTab = lastActiveTab;
    private int displayTabAccent = lastActiveTab.accent;
    private final ItemStack[] tabIcons;

    private long lastFrameNanos = System.nanoTime();
    private float openProgress = 0f;
    private float animTime = 0f;
    private float tabTransition = 1f;
    private float sidebarIndicatorY = -1f;
    private float sidebarIndicatorVel = 0f;
    private float displayBuildProgress = 0f;

    private boolean playingBootSplash = false;
    private boolean firstRenderFrame = true;
    private boolean bootPrewarmed = false;
    private float bootTime = 0f;
    private int bootTypedLetters = 0;
    private boolean bootPlayedDockSound = false;
    private float currentUiAlpha = 1f;
    private float cachedBrandWordWidth = -1f;

    private final Map<String, Float> toggleAnim = new HashMap<>();
    private final Map<String, Float> toggleVel = new HashMap<>();
    private final Map<String, Float> hoverAnim = new HashMap<>();
    private final Map<String, Boolean> prevHoverState = new HashMap<>();
    private final Map<String, Float> hoverSweep = new HashMap<>();
    private final Map<String, Float> pressRecoil = new HashMap<>();
    private final Map<String, Float> sliderVisual = new HashMap<>();

    private SliderRow draggingSlider = null;
    private int draggingSliderX = 0;
    private int draggingSliderW = 1;

    private boolean draggingPreview = false;
    private boolean hasPreviewBox = false;
    private int previewX, previewY, previewW, previewH;

    private double blueprintScrollTarget = 0, blueprintScroll = 0;
    private double humanizerScrollTarget = 0, humanizerScroll = 0;
    private double survivalScrollTarget = 0, survivalScroll = 0;
    private double safetyScrollTarget = 0, safetyScroll = 0;

    private int winX, winY, winW, winH;
    private static final int SIDEBAR_W = 138;

    private final List<ClickZone> clickZones = new ArrayList<>();
    private final List<SliderHitbox> sliderHitboxes = new ArrayList<>();

    private String lastHoveredClickableKey = null;
    private int lastHoverMouseX = Integer.MIN_VALUE;
    private int lastHoverMouseY = Integer.MIN_VALUE;
    private boolean hoverSoundPrimed = false;

    private record ClickZone(String key, int x, int y, int w, int h, Runnable action) {}
    private record SliderHitbox(int x, int y, int w, int h, SliderRow row) {}

    public SleekDashboardScreen(Screen parent) {
        super(Component.literal("Sleek Client"));
        this.parent = parent;
        Tab[] tabs = Tab.values();
        this.tabIcons = new ItemStack[tabs.length];
        for (int i = 0; i < tabs.length; i++) {
            this.tabIcons[i] = new ItemStack(tabs[i].iconItem);
        }
        this.displayTabAccent = resolveTabAccent(this.activeTab);
        this.displayBuildProgress = AutoDigController.isSessionActive()
                ? AutoDigController.getDigProgress()
                : BlueprintManager.getProgress();
        if (!bootSplashPlayedThisLaunch) {
            bootSplashPlayedThisLaunch = true;
            this.playingBootSplash = true;
            this.bootTime = 0f;
            this.bootTypedLetters = 0;
            this.bootPlayedDockSound = false;
            this.currentUiAlpha = 0f;
        }
        BlueprintLibrary.refresh();
        this.lastFrameNanos = System.nanoTime();
        this.firstRenderFrame = true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        SleekTheme.clearRipples();
        SleekConfig.save();
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private int resolveTabAccent(Tab tab) {
        if (SleekTheme.theme().unifyTabAccents || tab == Tab.BLUEPRINTS || tab == Tab.THEME) {
            return SleekTheme.primaryAccent();
        }
        return tab.accent;
    }

    public static void resetBootSplashForReplay() {
        bootSplashPlayedThisLaunch = false;
    }

    public static SleekDashboardScreen openAppearance(Screen parent) {
        lastActiveTab = Tab.THEME;
        return new SleekDashboardScreen(parent);
    }

    private void switchTab(Tab target) {
        if (target == activeTab) return;
        activeTab = target;
        lastActiveTab = target;
        tabTransition = 0f;
        hoverSoundPrimed = false;
        SleekTheme.playClickSound(this.minecraft, 1.08f);
    }

    private float updateHover(String key, boolean hovered, float dt) {
        float next = SleekTheme.approach(hoverAnim.getOrDefault(key, 0f), hovered ? 1f : 0f, 16f, dt);
        hoverAnim.put(key, next);
        return next;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        float bgAlpha = SleekTheme.easeOutCubic(openProgress);
        graphics.fill(0, 0, this.width, this.height, SleekTheme.withAlpha(SleekTheme.BACKDROP, bgAlpha));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        long now = System.nanoTime();
        float dt;
        if (firstRenderFrame) {
            firstRenderFrame = false;
            dt = 1f / 60f;
        } else {
            dt = Math.min(0.05f, Math.max(0.0001f, (now - lastFrameNanos) / 1_000_000_000f));
        }
        lastFrameNanos = now;

        animTime += dt;
        SleekTheme.tickRipples(dt);
        openProgress = Math.min(1f, openProgress + dt * (playingBootSplash ? 4.8f : 5.2f));
        tabTransition = Math.min(1f, tabTransition + dt * 6.0f);
        float easedOpen = SleekTheme.easeOutQuint(openProgress);
        float tabEase = SleekTheme.easeOutQuint(tabTransition);

        float targetProgress = AutoDigController.isSessionActive()
                ? AutoDigController.getDigProgress()
                : BlueprintManager.getProgress();
        displayBuildProgress = SleekTheme.approach(displayBuildProgress, targetProgress, 9f, dt);
        float accentBlend = 1f - (float) Math.exp(-9.5f * dt);
        displayTabAccent = SleekTheme.lerpColor(displayTabAccent, resolveTabAccent(activeTab), accentBlend);

        clickZones.clear();
        sliderHitboxes.clear();
        hasPreviewBox = false;

        extractBackground(g, mouseX, mouseY, delta);

        int targetMaxW = (activeTab == Tab.BLUEPRINTS || activeTab == Tab.THEME) ? 640 : 556;
        winW = Math.min(targetMaxW, this.width - 20);
        winH = Math.min(358, this.height - 22);
        winX = (this.width - winW) / 2;
        int slideOffset = Math.round((1f - easedOpen) * 14f);
        winY = (this.height - winH) / 2 + slideOffset;

        // Soft floating shadow + customizable obsidian glass window
        int winRad = SleekTheme.windowRadius();
        SleekTheme.drawShadow(g, winX, winY, winW, winH, winRad, 4, easedOpen);
        SleekTheme.fillRoundedVerticalGradient(g, winX, winY, winW, winH, winRad,
                SleekTheme.withAlpha(SleekTheme.winBgTop(), easedOpen),
                SleekTheme.withAlpha(SleekTheme.winBg(), easedOpen));
        SleekTheme.drawBorder(g, winX, winY, winW, winH, SleekTheme.withAlpha(SleekTheme.borderSubtle(), easedOpen));
        int shimmerRight = SleekTheme.lerpColor(displayTabAccent, SleekTheme.secondaryAccent(), 0.58f);
        SleekTheme.drawShimmerBar(g, winX + 12, winY, winW - 24, 2,
                displayTabAccent, shimmerRight, animTime, easedOpen);

        // Compute UI fade-in alpha (0 while blank, typing & gliding; fades in right after SLEEK docks top-left
        // so first-launch tab layout / texture / preview initialization never hitches mid-flight!)
        float uiAlpha = easedOpen;
        if (playingBootSplash) {
            bootTime += dt;
            if (!bootPrewarmed) {
                bootPrewarmed = true;
                cachedBrandWordWidth = this.font.width(BRAND_WORD);
                BlueprintManager.hasPlacement();
                BlueprintManager.getProgress();
                BlueprintManager.getLastError();
                AutoDigController.isSessionActive();
            }
            float fadeStart = 1.98f;
            float fadeDuration = 0.56f;
            float fadeRaw = Math.clamp((bootTime - fadeStart) / fadeDuration, 0f, 1f);
            uiAlpha = easedOpen * SleekTheme.easeOutCubic(fadeRaw);
            if (bootTime >= fadeStart + fadeDuration + 0.05f) {
                playingBootSplash = false;
                uiAlpha = easedOpen;
            }
        }
        currentUiAlpha = uiAlpha;

        if (uiAlpha > 0.015f) {
            // Cursor-reactive architectural drafting backdrop
            SleekTheme.drawDraftingBackdrop(g, winX + SIDEBAR_W + 1, winY + 2,
                    winW - SIDEBAR_W - 2, winH - 4, displayTabAccent, animTime, uiAlpha, mouseX, mouseY);

            drawSidebar(g, mouseX, mouseY, dt, uiAlpha, !playingBootSplash);

            int contentX = winX + SIDEBAR_W + 14;
            int contentY = winY + 14;
            int contentW = winW - SIDEBAR_W - 28;
            int contentH = winH - 28;

            drawHeader(g, contentX, contentY, contentW, mouseX, mouseY, dt, uiAlpha, tabEase);

            int bodyY = contentY + 38;
            int bodyH = contentH - 38;
            int tabOffsetY = Math.round((1f - tabEase) * 8f);
            float bodyAlpha = uiAlpha * SleekTheme.easeOutCubic(Math.min(1f, tabTransition * 1.35f));

            switch (activeTab) {
                case BLUEPRINTS -> drawBlueprintsTab(g, contentX, bodyY + tabOffsetY, contentW, bodyH, mouseX, mouseY, dt, bodyAlpha);
                case HUMANIZER  -> drawHumanizerTab(g, contentX, bodyY + tabOffsetY, contentW, bodyH, mouseX, mouseY, dt, bodyAlpha);
                case SURVIVAL   -> drawSurvivalTab(g, contentX, bodyY + tabOffsetY, contentW, bodyH, mouseX, mouseY, dt, bodyAlpha);
                case SAFETY     -> drawSafetyTab(g, contentX, bodyY + tabOffsetY, contentW, bodyH, mouseX, mouseY, dt, bodyAlpha);
                case MATERIALS  -> MaterialsPanel.render(g, this.font, contentX, bodyY + tabOffsetY, contentW, bodyH,
                        mouseX, mouseY, dt, bodyAlpha, displayTabAccent,
                        (cx, cy, cw, ch, action) -> clickZones.add(new ClickZone("mat:" + cx + ":" + cy, cx, cy, cw, ch, action)));
                case THEME      -> ThemeStudioPanel.render(g, this.font, contentX, bodyY + tabOffsetY, contentW, bodyH,
                        mouseX, mouseY, dt, bodyAlpha, displayTabAccent,
                        (key, cx, cy, cw, ch, action) -> clickZones.add(new ClickZone(key, cx, cy, cw, ch, action)));
            }
        }

        updateHoverClickSound(mouseX, mouseY);

        if (playingBootSplash) {
            drawBootSplashWord(g, easedOpen);
        }
    }

    private void updateHoverClickSound(int mouseX, int mouseY) {
        if (playingBootSplash || currentUiAlpha < 0.7f || draggingSlider != null
                || draggingPreview || SleekSchematicPreview.isDraggingScrubber()
                || ThemeStudioPanel.isDragging()) {
            hoverSoundPrimed = false;
            lastHoveredClickableKey = null;
            lastHoverMouseX = mouseX;
            lastHoverMouseY = mouseY;
            return;
        }

        String hoveredKey = null;
        for (SliderHitbox box : sliderHitboxes) {
            if (SleekTheme.isHovered(mouseX, mouseY, box.x(), box.y(), box.w(), box.h())) {
                hoveredKey = "sld:" + box.row().id();
                break;
            }
        }
        if (hoveredKey == null) {
            for (ClickZone zone : clickZones) {
                if (SleekTheme.isHovered(mouseX, mouseY, zone.x(), zone.y(), zone.w(), zone.h())) {
                    hoveredKey = zone.key();
                    break;
                }
            }
        }
        if (hoveredKey == null && activeTab == Tab.BLUEPRINTS && SleekSchematicPreview.isHoveringScrubber(mouseX, mouseY)) {
            hoveredKey = "prev_scrubber";
        }

        boolean mouseMoved = (mouseX != lastHoverMouseX || mouseY != lastHoverMouseY);
        if (hoverSoundPrimed && mouseMoved && hoveredKey != null && !hoveredKey.equals(lastHoveredClickableKey)) {
            SleekTheme.playHoverSound(this.minecraft);
        }

        lastHoveredClickableKey = hoveredKey;
        lastHoverMouseX = mouseX;
        lastHoverMouseY = mouseY;
        hoverSoundPrimed = true;
    }

    /**
     * Renders the launch-once blank-UI splash: types "SLEEK" center-screen with Minecraft UI click sounds,
     * then slowly glides and shrinks it into the exact top-left sidebar position as the rest of the UI fades in.
     */
    private void drawBootSplashWord(GuiGraphicsExtractor g, float windowAlpha) {
        final float typeStart = 0.24f;
        final float letterStep = 0.125f;
        final float moveStart = 1.12f;
        final float moveDuration = 0.86f;

        // Reveal letters one by one with ascending Minecraft UI click sounds
        int targetLetters = 0;
        if (bootTime >= typeStart) {
            targetLetters = Math.min(BRAND_WORD.length(), 1 + (int) ((bootTime - typeStart) / letterStep));
        }
        while (bootTypedLetters < targetLetters) {
            float pitch = TYPE_CLICK_PITCHES[Math.min(bootTypedLetters, TYPE_CLICK_PITCHES.length - 1)];
            SleekTheme.playClickSound(this.minecraft, pitch);
            bootTypedLetters++;
        }

        if (bootTypedLetters <= 0) return;

        String visible = BRAND_WORD.substring(0, bootTypedLetters);
        float moveRaw = Math.clamp((bootTime - moveStart) / moveDuration, 0f, 1f);
        float moveEase = SleekTheme.easeInOutCubic(moveRaw);

        if (moveRaw >= 1.0f && !bootPlayedDockSound) {
            bootPlayedDockSound = true;
            SleekTheme.playClickSound(this.minecraft, 0.84f);
        }

        float startScale = 3.2f;
        if (cachedBrandWordWidth < 0f) {
            cachedBrandWordWidth = this.font.width(BRAND_WORD);
        }
        float fullWordW = cachedBrandWordWidth;
        float wordH = 8f;

        float startX = winX + (winW - fullWordW * startScale) * 0.5f;
        float startY = winY + (winH - wordH * startScale) * 0.5f;

        // Exact top-left target pixel of "SLEEK" in drawSidebar (bx + 12, by + 2)
        float targetX = winX + 26f;
        float targetY = winY + 17f;

        float curScale = (moveRaw >= 1.0f) ? 1.0f : (startScale + (1.0f - startScale) * moveEase);
        float curX = (moveRaw >= 1.0f) ? targetX : (startX + (targetX - startX) * moveEase);
        float curY = (moveRaw >= 1.0f) ? targetY : (startY + (targetY - startY) * moveEase);

        // Soft ambient cyan halo behind the large centered word that fades out as it glides to top-left
        float glowFade = (1f - moveEase) * windowAlpha * Math.min(1f, bootTypedLetters / 2f);
        int splashAccent = SleekTheme.primaryAccent();
        if (glowFade > 0.02f) {
            int gw = Math.round(fullWordW * curScale + 44f);
            int gh = Math.round(wordH * curScale + 26f);
            int gx = Math.round(curX + (fullWordW * curScale - gw) * 0.5f);
            int gy = Math.round(curY + (wordH * curScale - gh) * 0.5f);
            SleekTheme.fillRounded(g, gx, gy, gw, gh, 14,
                    SleekTheme.setAlpha(splashAccent, Math.round(24f * glowFade)));
        }

        // Blinking accent typewriter cursor that fades out smoothly before movement begins
        float cursorFade = 1f - Math.clamp((bootTime - (moveStart - 0.16f)) / 0.16f, 0f, 1f);
        float cursorBlink = (bootTypedLetters < BRAND_WORD.length())
                ? 1f
                : (0.45f + 0.55f * (float) Math.sin((bootTime - typeStart) * 12f));
        float cursorAlpha = cursorFade * cursorBlink * windowAlpha;

        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(curX, curY);
        pose.scale(curScale, curScale);
        g.text(this.font, visible, 0, 0, SleekTheme.withAlpha(SleekTheme.textPrimary(), windowAlpha), false);
        if (cursorAlpha > 0.02f) {
            int cursorX = this.font.width(visible) + 1;
            g.fill(cursorX, -1, cursorX + 2, 8, SleekTheme.withAlpha(splashAccent, cursorAlpha));
        }
        pose.popMatrix();
    }

    private void drawSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY, float dt, float alpha, boolean drawBrandWord) {
        int sideRad = Math.max(1, SleekTheme.windowRadius() - 1);
        SleekTheme.fillRoundedVerticalGradient(g, winX + 1, winY + 2, SIDEBAR_W, winH - 3, sideRad,
                SleekTheme.withAlpha(SleekTheme.sidebarBgTop(), alpha),
                SleekTheme.withAlpha(SleekTheme.sidebarBg(), alpha));
        g.fill(winX + SIDEBAR_W, winY + 2, winX + SIDEBAR_W + 1, winY + winH - 2,
                SleekTheme.withAlpha(SleekTheme.borderSubtle(), alpha));

        int bx = winX + 14;
        int by = winY + 15;
        SleekTheme.drawGlowDot(g, bx + 1, by + 2, 6, displayTabAccent, animTime, alpha);
        if (drawBrandWord) {
            g.text(this.font, BRAND_WORD, bx + 12, by + 2, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);
        }
        SleekTheme.drawBadge(g, this.font, "CLIENT", bx + 50, by - 1,
                SleekTheme.withAlpha(SleekTheme.setAlpha(displayTabAccent, 42), alpha),
                SleekTheme.withAlpha(displayTabAccent, alpha));
        g.text(this.font, "v1.0  MC 26.3", bx, by + 15, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);

        g.fill(winX + 12, by + 28, winX + SIDEBAR_W - 12, by + 29, SleekTheme.withAlpha(SleekTheme.borderSubtle(), alpha));

        int navStartY = by + 38;
        int itemX = winX + 10;
        int itemW = SIDEBAR_W - 20;
        int itemH = 26;
        int itemStep = itemH + 4;
        int tabRad = SleekTheme.buttonRadius();

        // Liquid-spring gliding active tab pill (stretches vertically along velocity mid-flight)
        float targetIndicatorY = navStartY + activeTab.ordinal() * itemStep;
        if (sidebarIndicatorY < 0f) {
            sidebarIndicatorY = targetIndicatorY;
            sidebarIndicatorVel = 0f;
        } else {
            float springForce = (targetIndicatorY - sidebarIndicatorY) * 320f;
            sidebarIndicatorVel = (sidebarIndicatorVel + springForce * dt) * (float) Math.exp(-19f * dt);
            sidebarIndicatorY += sidebarIndicatorVel * dt;
            if (Math.abs(targetIndicatorY - sidebarIndicatorY) < 0.15f && Math.abs(sidebarIndicatorVel) < 1.5f) {
                sidebarIndicatorY = targetIndicatorY;
                sidebarIndicatorVel = 0f;
            }
        }
        int stretch = SleekTheme.theme().liquidPhysics ? Math.min(9, Math.round(Math.abs(sidebarIndicatorVel) * 0.024f)) : 0;
        int indY = Math.round(sidebarIndicatorY) - (sidebarIndicatorVel < 0 ? 0 : stretch / 2);
        int indH = itemH + stretch;
        SleekTheme.fillRounded(g, itemX, indY, itemW, indH, tabRad,
                SleekTheme.withAlpha(SleekTheme.setAlpha(displayTabAccent, 40), alpha));
        SleekTheme.drawBorder(g, itemX, indY, itemW, indH,
                SleekTheme.withAlpha(SleekTheme.setAlpha(displayTabAccent, 86), alpha));
        SleekTheme.fillRounded(g, itemX, indY + 5, 3, Math.max(8, indH - 10), 1, SleekTheme.withAlpha(displayTabAccent, alpha));

        int navY = navStartY;
        Tab[] allTabs = Tab.values();
        for (int i = 0; i < allTabs.length; i++) {
            Tab tab = allTabs[i];
            int tabAccent = resolveTabAccent(tab);
            boolean selected = tab == activeTab;
            boolean hovered = SleekTheme.isHovered(mouseX, mouseY, itemX, navY, itemW, itemH);
            float hp = updateHover("tab_" + tab.name(), hovered && !selected, dt);

            if (!selected && hp > 0.01f) {
                SleekTheme.fillRounded(g, itemX, navY, itemW, itemH, tabRad,
                        SleekTheme.setAlpha(tabAccent, Math.round(24f * hp * alpha)));
            }
            String zoneKey = "tab:" + tab.name();
            SleekTheme.drawRipples(g, zoneKey, itemX, navY, itemW, itemH, alpha);

            // Crisp floating vanilla Minecraft item icon (gently bobs upward on hover)
            float iconBob = selected
                    ? ((float) Math.sin(animTime * 2.8f) * 0.55f)
                    : (-1.6f * hp);
            var pose = g.pose();
            pose.pushMatrix();
            pose.translate(itemX + 7.5f, navY + 7.0f + iconBob);
            pose.scale(0.75f, 0.75f);
            g.item(tabIcons[i], 0, 0);
            pose.popMatrix();

            int textColor = selected
                    ? SleekTheme.textPrimary()
                    : SleekTheme.lerpColor(SleekTheme.textSecondary(), SleekTheme.textPrimary(), hp);
            int textShift = selected ? 2 : Math.round(hp * 2f);
            g.text(this.font, tab.label, itemX + 24 + textShift, navY + 9,
                    SleekTheme.withAlpha(textColor, alpha), false);

            clickZones.add(new ClickZone(zoneKey, itemX, navY, itemW, itemH, () -> switchTab(tab)));
            navY += itemStep;
        }

        // Bottom sidebar area: Quick Start Guide button
        int guideX = winX + 10;
        int guideW = SIDEBAR_W - 20;
        int guideH = 19;
        int guideY = winY + winH - guideH - 10;
        if (guideY >= navY + 4) {
            drawActionButton(g, "sidebar_intro", guideX, guideY, guideW, guideH, "Quick Start Guide", false,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (this.minecraft != null) {
                            resetBootSplashForReplay();
                            this.minecraft.gui.setScreen(new SleekIntroScreen(null));
                        }
                    });
        }
    }

    private void drawHeader(GuiGraphicsExtractor g, int x, int y, int w, int mouseX, int mouseY,
                            float dt, float alpha, float tabEase) {
        int titleShift = Math.round((1f - tabEase) * 5f);
        g.text(this.font, activeTab.label, x + titleShift, y + 2,
                SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha * tabEase), false);
        g.text(this.font, activeTab.subtitle, x + titleShift, y + 14,
                SleekTheme.withAlpha(SleekTheme.textSecondary(), alpha * tabEase), false);

        int closeSize = 20;
        int closeX = x + w - closeSize;
        boolean closeHover = SleekTheme.isHovered(mouseX, mouseY, closeX, y + 2, closeSize, closeSize);
        float closeHp = updateHover("win_close", closeHover, dt);

        int closeBg = SleekTheme.lerpColor(SleekTheme.cardBg(), 0x48F87171, closeHp);
        int closeBorder = SleekTheme.lerpColor(SleekTheme.borderSubtle(), 0xA0F87171, closeHp);
        SleekTheme.fillRounded(g, closeX, y + 2, closeSize, closeSize, Math.min(4, SleekTheme.buttonRadius()), SleekTheme.withAlpha(closeBg, alpha));
        SleekTheme.drawBorder(g, closeX, y + 2, closeSize, closeSize, SleekTheme.withAlpha(closeBorder, alpha));
        g.text(this.font, "x", closeX + 7, y + 7,
                SleekTheme.withAlpha(SleekTheme.lerpColor(SleekTheme.textSecondary(), SleekTheme.STATUS_RED, closeHp), alpha), false);
        clickZones.add(new ClickZone("win_close", closeX, y + 2, closeSize, closeSize, this::onClose));

        // Subtle keybind chips next to close button
        if (w >= 300) {
            String hintTxt = "Pause";
            int hintW = this.font.width(hintTxt) + 24;
            int hx = closeX - hintW - 8;
            int kw = SleekTheme.drawKeycap(g, this.font, "P", hx, y + 4, alpha * 0.9f);
            g.text(this.font, hintTxt, hx + kw + 4, y + 7, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);

            if (w >= 375) {
                String wheelTxt = "Wheel";
                int wheelW = this.font.width(wheelTxt) + 24;
                int wx = hx - wheelW - 8;
                int wkw = SleekTheme.drawKeycap(g, this.font, "G", wx, y + 4, alpha * 0.9f);
                g.text(this.font, wheelTxt, wx + wkw + 4, y + 7, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);
            }
        }

        g.fill(x, y + 29, x + w, y + 30, SleekTheme.withAlpha(SleekTheme.borderSubtle(), alpha));
    }

    private void drawBlueprintsTab(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                   int mouseX, int mouseY, float dt, float alpha) {
        int btnH = 20;
        boolean compact = w < 350;
        int folderW = compact ? 64 : 78;
        int refreshW = compact ? 48 : 56;
        int hutW = compact ? 70 : 88;
        int gapX = 5;

        drawActionButton(g, "bp_folder", x, y, folderW, btnH, compact ? "Folder" : "Open Folder", false,
                mouseX, mouseY, dt, alpha, BlueprintLibrary::openFolder);
        drawActionButton(g, "bp_refresh", x + folderW + gapX, y, refreshW, btnH, "Refresh", false,
                mouseX, mouseY, dt, alpha, BlueprintLibrary::refresh);
        drawActionButton(g, "bp_hut", x + folderW + refreshW + gapX * 2, y, hutW, btnH, compact ? "Test Hut" : "Load Test Hut", false,
                mouseX, mouseY, dt, alpha, () -> {
                    BlueprintLibrary.setSelected(null);
                    SleekSchematicPreview.clearSelectedFileOverride();
                    BlueprintManager.loadDemoHut();
                });

        BlueprintLibrary.BlueprintEntry selectedFile = BlueprintLibrary.getSelected();
        if (selectedFile != null) {
            int usedLeft = folderW + refreshW + hutW + gapX * 3;
            int loadW = Math.min(110, Math.max(66, w - usedLeft));
            drawActionButton(g, "bp_load", x + w - loadW, y, loadW, btnH, loadW < 86 ? "Load" : "Load & Place", true,
                    mouseX, mouseY, dt, alpha, () -> {
                        SleekSchematicPreview.selectFileForPreview(selectedFile);
                        BlueprintManager.loadFromFile(selectedFile.path());
                    });
        }

        int curY = y + btnH + 8;

        String lastErr = BlueprintManager.getLastError();
        if (lastErr != null && !lastErr.isEmpty()) {
            int errH = 20;
            SleekTheme.fillRounded(g, x, curY, w, errH, 5, SleekTheme.withAlpha(0x28F87171, alpha));
            SleekTheme.drawBorder(g, x, curY, w, errH, SleekTheme.withAlpha(0x80F87171, alpha));
            g.text(this.font, SleekTheme.trimText(this.font, lastErr, w - 16), x + 8, curY + 6,
                    SleekTheme.withAlpha(SleekTheme.STATUS_RED, alpha), false);
            curY += errH + 6;
        }

        if (BlueprintManager.hasPlacement()) {
            int cardH = 84;
            SleekTheme.drawGlassCard(g, x, curY, w, cardH, 0.55f, alpha, mouseX, mouseY, displayTabAccent);

            boolean building = HumanPlacer.isRunning();
            boolean pausedBuild = SleekClient.isPaused() && HumanPlacer.isSessionActive();
            boolean digging = AutoDigController.isRunning();
            boolean pausedDig = SleekClient.isPaused() && AutoDigController.isSessionActive();
            SleekConfig cfg = SleekConfig.get();

            int stateDotCol = (building || digging)
                    ? SleekTheme.STATUS_GREEN
                    : ((pausedBuild || pausedDig) ? SleekTheme.STATUS_AMBER : SleekTheme.ACCENT_CYAN);
            SleekTheme.drawGlowDot(g, x + 11, curY + 10, 5, stateDotCol, animTime, alpha);

            String progressLabel;
            if (AutoDigController.isSessionActive()) {
                int digPct = Math.round(AutoDigController.getDigProgress() * 100f);
                String modeTag = cfg.dig3x3Mode ? "3x3" : "1x1";
                progressLabel = "Dig " + modeTag + ": " + AutoDigController.getRemainingDigBlocks() + " left (" + digPct + "%)";
            } else {
                int pct = Math.round(BlueprintManager.getProgress() * 100f);
                progressLabel = BlueprintManager.getPlacedCount() + " / " + BlueprintManager.getTotalCount() + " (" + pct + "%)";
            }
            String activeName = SleekTheme.trimText(this.font, BlueprintManager.getActiveBlueprint().name(),
                    Math.max(60, w - this.font.width(progressLabel) - 34));

            g.text(this.font, activeName, x + 21, curY + 8, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            g.text(this.font, progressLabel, x + w - this.font.width(progressLabel) - 10, curY + 8,
                    SleekTheme.withAlpha(AutoDigController.isSessionActive() ? SleekTheme.STATUS_GREEN : SleekTheme.ACCENT_CYAN, alpha), false);

            // Animated shimmering progress bar
            SleekTheme.drawAnimatedProgressBar(g, x + 10, curY + 22, w - 20, 4, displayBuildProgress, animTime, alpha);

            // Row 1 controls (Place, Rotate, Dig Area, Start/Stop Building, Clear)
            int row1Y = curY + 32;
            int innerW = w - 20;
            int btnGap = 4;
            int hereW = innerW < 330 ? 46 : 60;
            int rotW = innerW < 330 ? 44 : 56;
            int digW = innerW < 330 ? 58 : 72;
            int clearW = 44;
            int buildW = Math.max(64, innerW - hereW - rotW - digW - clearW - btnGap * 4);

            String digBtnLabel = digging
                    ? "Stop Dig"
                    : (pausedDig ? "Resume Dig" : (cfg.dig3x3Mode ? "Dig 3x3" : "Dig Area"));
            String mainBtnLabel = building
                    ? "Stop Building"
                    : (pausedBuild ? "Resume" : (buildW < 88 ? "Start Build" : "Start Building"));

            int bx = x + 10;
            drawActionButton(g, "bp_here", bx, row1Y, hereW, 18, hereW < 58 ? "Place" : "Place Here", false,
                    mouseX, mouseY, dt, alpha, BlueprintManager::placeInFrontOfPlayer);
            bx += hereW + btnGap;
            drawActionButton(g, "bp_rot", bx, row1Y, rotW, 18, "Rot 90", false,
                    mouseX, mouseY, dt, alpha, BlueprintManager::rotateClockwise);
            bx += rotW + btnGap;
            drawActionButton(g, "bp_dig", bx, row1Y, digW, 18, digBtnLabel, digging,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (digging) {
                            AutoDigController.stop();
                        } else if (pausedDig) {
                            SleekClient.setPaused(false);
                            onClose();
                        } else {
                            AutoDigController.start(false);
                            onClose();
                        }
                    });
            bx += digW + btnGap;
            drawActionButton(g, "bp_start", bx, row1Y, buildW, 18,
                    mainBtnLabel, !building && !digging, mouseX, mouseY, dt, alpha, () -> {
                        if (building) {
                            HumanPlacer.stop();
                        } else if (pausedBuild) {
                            SleekClient.setPaused(false);
                            onClose();
                        } else if (cfg.autoDigBeforeBuild
                                && this.minecraft != null && this.minecraft.level != null
                                && AutoDigController.hasBlocksToDig(this.minecraft.level)) {
                            AutoDigController.start(true);
                            onClose();
                        } else {
                            HumanPlacer.start();
                            onClose();
                        }
                    });
            drawActionButton(g, "bp_clear", x + w - clearW - 10, row1Y, clearW, 18, "Clear", false,
                    mouseX, mouseY, dt, alpha, BlueprintManager::clearPlacement);

            // Row 2 controls: Fine X / Y / Z Nudge + Save & Hide
            int row2Y = curY + 56;
            g.text(this.font, "Nudge:", x + 10, row2Y + 5, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);
            int nx = x + 52;
            drawActionButton(g, "bp_xm", nx, row2Y, 26, 17, "X-", false, mouseX, mouseY, dt, alpha, () -> BlueprintManager.nudge(-1, 0, 0));
            drawActionButton(g, "bp_xp", nx + 29, row2Y, 26, 17, "X+", false, mouseX, mouseY, dt, alpha, () -> BlueprintManager.nudge(1, 0, 0));
            drawActionButton(g, "bp_ym", nx + 64, row2Y, 26, 17, "Y-", false, mouseX, mouseY, dt, alpha, () -> BlueprintManager.nudge(0, -1, 0));
            drawActionButton(g, "bp_yp", nx + 93, row2Y, 26, 17, "Y+", false, mouseX, mouseY, dt, alpha, () -> BlueprintManager.nudge(0, 1, 0));
            drawActionButton(g, "bp_zm", nx + 128, row2Y, 26, 17, "Z-", false, mouseX, mouseY, dt, alpha, () -> BlueprintManager.nudge(0, 0, -1));
            drawActionButton(g, "bp_zp", nx + 157, row2Y, 26, 17, "Z+", false, mouseX, mouseY, dt, alpha, () -> BlueprintManager.nudge(0, 0, 1));

            int hideBtnW = w >= 330 ? 78 : 50;
            String hideLabel = w >= 330 ? "Save & Hide" : "Hide";
            drawActionButton(g, "bp_hide", x + w - hideBtnW - 10, row2Y, hideBtnW, 17, hideLabel, false,
                    mouseX, mouseY, dt, alpha, () -> SleekSessionStore.saveAndHideBlueprint(this.minecraft));

            curY += cardH + 8;
        } else if (SleekSessionStore.hasSavedBlueprint(this.minecraft)) {
            SleekSessionStore.WorldSession saved = SleekSessionStore.getSavedSession(this.minecraft);
            if (saved != null) {
                int cardH = 48;
                SleekTheme.drawGlassCard(g, x, curY, w, cardH, 0.45f, alpha, mouseX, mouseY, displayTabAccent);

                String savedName = saved.blueprintName != null ? saved.blueprintName : "Saved Blueprint";
                String coordsLabel = saved.originX + ", " + saved.originY + ", " + saved.originZ;
                String titleText = SleekTheme.trimText(this.font, "Saved Session: " + savedName,
                        Math.max(70, w - this.font.width(coordsLabel) - 26));
                g.text(this.font, titleText, x + 10, curY + 8, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
                g.text(this.font, coordsLabel, x + w - this.font.width(coordsLabel) - 10, curY + 8,
                        SleekTheme.withAlpha(SleekTheme.ACCENT_CYAN, alpha), false);

                int btnY = curY + 24;
                boolean sameDim = SleekSessionStore.isSavedBlueprintInCurrentDimension(this.minecraft);
                if (sameDim) {
                    int discardW = 62;
                    int resumeW = Math.max(96, w - discardW - 26);
                    drawActionButton(g, "bp_resume_saved", x + 10, btnY, resumeW, 18, "Resume Saved Session", true,
                            mouseX, mouseY, dt, alpha, () -> SleekSessionStore.resumeSavedBlueprint(this.minecraft));
                    drawActionButton(g, "bp_discard_saved", x + w - discardW - 10, btnY, discardW, 18, "Discard", false,
                            mouseX, mouseY, dt, alpha, () -> SleekSessionStore.discardSavedBlueprint(this.minecraft));
                } else {
                    String shortDim = saved.dimensionId != null ? saved.dimensionId.replace("minecraft:", "") : "other dim";
                    String hint = SleekTheme.trimText(this.font, "Saved in " + shortDim + " (return to resume)", Math.max(80, w - 88));
                    g.text(this.font, hint, x + 10, btnY + 5, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);
                    drawActionButton(g, "bp_discard_saved", x + w - 72, btnY, 62, 18, "Discard", false,
                            mouseX, mouseY, dt, alpha, () -> SleekSessionStore.discardSavedBlueprint(this.minecraft));
                }

                curY += cardH + 8;
            }
        }

        // Standalone Quarry Area card (Pos1 / Pos2 / Preset / Dig Quarry / Clear)
        {
            SleekConfig cfg = SleekConfig.get();
            boolean hasQuarry = this.minecraft != null && this.minecraft.level != null
                    && AutoDigController.hasQuarryInCurrentDimension(this.minecraft.level);
            boolean quarryActive = AutoDigController.isStandaloneQuarryActive();
            boolean pausedQuarry = SleekClient.isPaused() && quarryActive;
            boolean runningQuarry = AutoDigController.isRunning() && AutoDigController.isStandaloneQuarryActive();
            int qCardH = 44;
            SleekTheme.drawGlassCard(g, x, curY, w, qCardH, 0.38f, alpha, mouseX, mouseY, displayTabAccent);

            String qTitle = "Quarry Region";
            String qInfo;
            if (hasQuarry) {
                QuarryPlannerMath.QuarryBounds qb = AutoDigController.getQuarryBoundsObj();
                qInfo = qb != null
                        ? (qb.widthX() + "x" + qb.heightY() + "x" + qb.lengthZ()
                        + (quarryActive ? (" • " + AutoDigController.getRemainingDigBlocks() + " left") : ""))
                        : "Ready";
            } else {
                qInfo = "Set Pos1 & Pos2 or Preset";
            }
            g.text(this.font, qTitle, x + 10, curY + 6, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            g.text(this.font, SleekTheme.trimText(this.font, qInfo, Math.max(60, w - this.font.width(qTitle) - 30)),
                    x + w - Math.min(w - this.font.width(qTitle) - 30, this.font.width(qInfo)) - 10, curY + 6,
                    SleekTheme.withAlpha(hasQuarry ? SleekTheme.ACCENT_AMBER : SleekTheme.TEXT_MUTED, alpha), false);

            int qBtnY = curY + 21;
            int qInnerW = w - 20;
            int qGap = 4;
            int posW = qInnerW < 330 ? 38 : 46;
            int preW = qInnerW < 330 ? 54 : 70;
            int clrW = 40;
            int digQW = Math.max(62, qInnerW - posW * 2 - preW - clrW - qGap * 4);
            int qbx = x + 10;

            drawActionButton(g, "q_pos1", qbx, qBtnY, posW, 17, "Pos 1", AutoDigController.getQuarryPos1() != null,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (this.minecraft != null && this.minecraft.player != null && this.minecraft.level != null) {
                            AutoDigController.setQuarryPos1(
                                    this.minecraft.player.blockPosition(), this.minecraft.level.dimension());
                        }
                    });
            qbx += posW + qGap;
            drawActionButton(g, "q_pos2", qbx, qBtnY, posW, 17, "Pos 2", AutoDigController.getQuarryPos2() != null,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (this.minecraft != null && this.minecraft.player != null && this.minecraft.level != null) {
                            AutoDigController.setQuarryPos2(
                                    this.minecraft.player.blockPosition(), this.minecraft.level.dimension());
                        }
                    });
            qbx += posW + qGap;
            String presetLabel = qInnerW < 330 ? (cfg.quarryPresetWidth + "x") : (cfg.quarryPresetWidth + "x" + cfg.quarryPresetWidth);
            drawActionButton(g, "q_preset", qbx, qBtnY, preW, 17, presetLabel, false,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (this.minecraft != null && this.minecraft.player != null && this.minecraft.level != null) {
                            AutoDigController.setQuarryPresetAroundPlayer(
                                    this.minecraft.player, this.minecraft.level,
                                    cfg.quarryPresetWidth, cfg.quarryPresetDepth);
                        }
                    });
            qbx += preW + qGap;
            String digQLabel = runningQuarry ? "Stop" : (pausedQuarry ? "Resume" : (digQW >= 80 ? "Dig Quarry" : "Dig"));
            drawActionButton(g, "q_start", qbx, qBtnY, digQW, 17, digQLabel, hasQuarry && !runningQuarry,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (runningQuarry) {
                            AutoDigController.stop();
                        } else if (pausedQuarry) {
                            SleekClient.setPaused(false);
                            onClose();
                        } else if (hasQuarry) {
                            AutoDigController.startQuarry();
                            onClose();
                        }
                    });
            drawActionButton(g, "q_clear", x + w - clrW - 10, qBtnY, clrW, 17, "Clear", false,
                    mouseX, mouseY, dt, alpha, AutoDigController::clearQuarryBounds);

            curY += qCardH + 6;
        }

        // Temporary passive gameplay recorder card (mark temp dig area & record manual mining)
        {
            boolean hasRecArea = this.minecraft != null && this.minecraft.level != null
                    && DigSessionRecorder.hasBoundsInCurrentDimension(this.minecraft.level);
            boolean isRec = DigSessionRecorder.isRecording();
            int rCardH = 42;
            SleekTheme.fillRounded(g, x, curY, w, rCardH, 6, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));
            SleekTheme.drawBorder(g, x, curY, w, rCardH,
                    SleekTheme.withAlpha(isRec ? SleekTheme.STATUS_GREEN : SleekTheme.BORDER_SUBTLE, alpha));

            String rTitle = isRec ? "Dig Recorder (LIVE)" : "Temp Dig Recorder";
            String rInfo;
            if (isRec) {
                int secs = (int) DigSessionRecorder.getElapsedSeconds();
                rInfo = String.format(Locale.ROOT, "%d:%02d • %d broken • %d left",
                        secs / 60, secs % 60,
                        DigSessionRecorder.getBrokenBlockCount(),
                        DigSessionRecorder.getRemainingBlockCount());
            } else if (hasRecArea) {
                int[] rb = DigSessionRecorder.getBounds();
                rInfo = rb != null
                        ? ((rb[3] - rb[0] + 1) + "x" + (rb[4] - rb[1] + 1) + "x" + (rb[5] - rb[2] + 1)
                        + " • " + DigSessionRecorder.getRemainingBlockCount() + " solid")
                        : "Area ready";
            } else if (DigSessionRecorder.getLastSavedFileName() != null) {
                rInfo = "Saved " + DigSessionRecorder.getLastSavedFileName();
            } else {
                rInfo = "Mark temp area & dig manually";
            }
            g.text(this.font, rTitle, x + 10, curY + 6,
                    SleekTheme.withAlpha(isRec ? SleekTheme.STATUS_GREEN : SleekTheme.TEXT_PRIMARY, alpha), false);
            int rInfoMaxW = Math.max(60, w - this.font.width(rTitle) - 30);
            String rInfoTrim = SleekTheme.trimText(this.font, rInfo, rInfoMaxW);
            g.text(this.font, rInfoTrim, x + w - this.font.width(rInfoTrim) - 10, curY + 6,
                    SleekTheme.withAlpha(isRec ? SleekTheme.STATUS_GREEN : (hasRecArea ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_MUTED), alpha), false);

            int rBtnY = curY + 20;
            int rInnerW = w - 20;
            int rGap = 4;
            int rPosW = rInnerW < 330 ? 38 : 44;
            int rPreW = rInnerW < 330 ? 48 : 56;
            int rClrW = 38;
            int rRecW = Math.max(58, rInnerW - rPosW * 2 - rPreW - rClrW - rGap * 4);
            int rbx = x + 10;

            drawActionButton(g, "rec_p1", rbx, rBtnY, rPosW, 17, "Pos 1", DigSessionRecorder.getPos1() != null,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (this.minecraft != null && this.minecraft.player != null && this.minecraft.level != null) {
                            DigSessionRecorder.setPos1(
                                    this.minecraft.player.blockPosition(), this.minecraft.level.dimension());
                        }
                    });
            rbx += rPosW + rGap;
            drawActionButton(g, "rec_p2", rbx, rBtnY, rPosW, 17, "Pos 2", DigSessionRecorder.getPos2() != null,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (this.minecraft != null && this.minecraft.player != null && this.minecraft.level != null) {
                            DigSessionRecorder.setPos2(
                                    this.minecraft.player.blockPosition(), this.minecraft.level.dimension());
                        }
                    });
            rbx += rPosW + rGap;
            drawActionButton(g, "rec_pre", rbx, rBtnY, rPreW, 17, "9x4x9", false,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (this.minecraft != null && this.minecraft.player != null && this.minecraft.level != null) {
                            DigSessionRecorder.setPresetAroundPlayer(
                                    this.minecraft.player, this.minecraft.level, 9, 4);
                        }
                    });
            rbx += rPreW + rGap;
            String recLabel = isRec ? "Stop Rec" : (rRecW >= 78 ? "Start Rec" : "Rec");
            drawActionButton(g, "rec_toggle", rbx, rBtnY, rRecW, 17, recLabel, !isRec,
                    mouseX, mouseY, dt, alpha, () -> {
                        if (isRec) {
                            DigSessionRecorder.stopRecording("manual");
                        } else if (this.minecraft != null) {
                            if (DigSessionRecorder.startRecording(this.minecraft)) {
                                onClose();
                            }
                        }
                    });
            drawActionButton(g, "rec_clr", x + w - rClrW - 10, rBtnY, rClrW, 17, "Clear", false,
                    mouseX, mouseY, dt, alpha, DigSessionRecorder::clearBounds);

            curY += rCardH + 8;
        }

        // Split bottom area: Schematic File List on the left, live 3D Preview Window on the right
        int areaH = Math.max(40, (y + h) - curY);
        boolean splitPreview = w >= 320;
        int paneGap = splitPreview ? 8 : 0;
        int listW = splitPreview ? Math.round((w - paneGap) * 0.46f) : w;
        int prevW = splitPreview ? (w - listW - paneGap) : 0;

        SleekTheme.fillRounded(g, x, curY, listW, areaH, 6, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));
        SleekTheme.drawBorder(g, x, curY, listW, areaH, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, alpha));

        List<BlueprintLibrary.BlueprintEntry> items = BlueprintLibrary.getEntries();
        if (items.isEmpty()) {
            String msg1 = SleekTheme.trimText(this.font, "No .litematic or .schem files yet", listW - 14);
            String msg2 = SleekTheme.trimText(this.font, "Click 'Load Test Hut' above!", listW - 14);
            g.text(this.font, msg1, x + (listW - this.font.width(msg1)) / 2, curY + areaH / 2 - 10,
                    SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            g.text(this.font, msg2, x + (listW - this.font.width(msg2)) / 2, curY + areaH / 2 + 3,
                    SleekTheme.withAlpha(SleekTheme.ACCENT_CYAN, alpha), false);
        } else {
            int rowH = 30;
            int gap = 5;
            int pad = 7;
            int totalContentH = items.size() * (rowH + gap) + pad;
            int maxScroll = Math.max(0, totalContentH - areaH);
            blueprintScrollTarget = Math.clamp(blueprintScrollTarget, 0.0, maxScroll);
            blueprintScroll = SleekTheme.approachDouble(blueprintScroll, blueprintScrollTarget, 15.0, dt);
            int rightPad = maxScroll > 0 ? (pad + 6) : pad;

            int clipTop = curY + 2;
            int clipBottom = curY + areaH - 2;
            g.enableScissor(x + 2, clipTop, x + listW - 2, clipBottom);
            int itemY = curY + pad - (int) Math.round(blueprintScroll);

            for (BlueprintLibrary.BlueprintEntry entry : items) {
                int rowX = x + pad;
                int rowW = listW - pad - rightPad;
                boolean isSelected = selectedFile != null && selectedFile.path().equals(entry.path());
                int hitTop = Math.max(itemY, clipTop);
                int hitBottom = Math.min(itemY + rowH, clipBottom);
                boolean visible = hitBottom > hitTop;
                boolean hovered = visible && SleekTheme.isHovered(mouseX, mouseY, rowX, hitTop, rowW, hitBottom - hitTop);

                if (visible) {
                    float hp = updateHover("bp_entry_" + entry.name(), hovered, dt);
                    int bg = isSelected
                            ? SleekTheme.lerpColor(0x2838BDF8, 0x3838BDF8, hp)
                            : SleekTheme.lerpColor(SleekTheme.CARD_BG, SleekTheme.CARD_HOVER, hp);
                    int border = isSelected
                            ? SleekTheme.ACCENT_CYAN
                            : SleekTheme.lerpColor(SleekTheme.BORDER_SUBTLE, SleekTheme.BORDER_ACCENT, hp);

                    SleekTheme.fillRounded(g, rowX, itemY, rowW, rowH, 5, SleekTheme.withAlpha(bg, alpha));
                    SleekTheme.drawBorder(g, rowX, itemY, rowW, rowH, SleekTheme.withAlpha(border, alpha));
                    SleekTheme.drawSpotlightBorder(g, rowX, itemY, rowW, rowH, mouseX, mouseY, displayTabAccent, alpha);

                    boolean showFormatBadge = rowW >= 145;
                    int badgeW = showFormatBadge ? (this.font.width(entry.format()) + 10) : 0;
                    String displayName = SleekTheme.trimText(this.font, entry.name(),
                            Math.max(40, rowW - (showFormatBadge ? (badgeW + 22) : 18)));
                    g.text(this.font, displayName, rowX + 9, itemY + 6,
                            SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
                    g.text(this.font, entry.formattedSize(), rowX + 9, itemY + 17,
                            SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);

                    if (showFormatBadge) {
                        SleekTheme.drawBadge(g, this.font, entry.format(), rowX + rowW - badgeW - 7, itemY + 8,
                                SleekTheme.withAlpha(isSelected ? 0x3838BDF8 : SleekTheme.CONTROL_BG, alpha),
                                SleekTheme.withAlpha(isSelected ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_SECONDARY, alpha));
                    }

                    clickZones.add(new ClickZone("bp:" + entry.path(), rowX, hitTop, rowW, hitBottom - hitTop, () -> {
                        BlueprintLibrary.setSelected(entry);
                        SleekSchematicPreview.selectFileForPreview(entry);
                    }));
                }
                itemY += rowH + gap;
            }
            g.disableScissor();
            SleekTheme.drawScrollbar(g, x + listW - 6, curY + 5, areaH - 10, blueprintScroll, maxScroll, totalContentH, displayTabAccent, alpha);
        }

        if (splitPreview && prevW >= 110) {
            previewX = x + listW + paneGap;
            previewY = curY;
            previewW = prevW;
            previewH = areaH;
            hasPreviewBox = true;
            SleekSchematicPreview.render(g, this.font, previewX, previewY, previewW, previewH, mouseX, mouseY, dt, alpha,
                    (k, cx, cy, cw, ch, action) -> clickZones.add(new ClickZone(k, cx, cy, cw, ch, action)));
        }
    }

    private void drawHumanizerTab(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                  int mouseX, int mouseY, float dt, float alpha) {
        SleekConfig cfg = SleekConfig.get();

        String[] presets = {"Hyper-Realistic", "Chill Survival", "Fast Builder"};
        int pillGap = 6;
        int pillW = (w - pillGap * 2) / 3;
        for (int i = 0; i < presets.length; i++) {
            String p = presets[i];
            int px = x + i * (pillW + pillGap);
            boolean active = p.equals(cfg.preset);
            drawActionButton(g, "preset_" + i, px, y, pillW, 20, p, active, mouseX, mouseY, dt, alpha, () -> cfg.applyPreset(p));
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
                new ToggleRow("natural_flow", "Natural Flow Clicking", "Allow soft-motion click windows without dead-stop freezes",
                        () -> cfg.naturalFlowPlacement, v -> cfg.naturalFlowPlacement = v),
                new ToggleRow("strafe_row", "Strafe-Row Building", "Smoothly side-strafe along straight same-material rows",
                        () -> cfg.strafeRowBuilding, v -> cfg.strafeRowBuilding = v),
                new ToggleRow("glance", "Glance at Friends", "Briefly look toward nearby players",
                        () -> cfg.glanceAtPlayers, v -> cfg.glanceAtPlayers = v),
                new ToggleRow("mistakes", "Occasional Micro-Mistakes", "Rare realistic misplace & fix",
                        () -> cfg.microMistakes, v -> cfg.microMistakes = v)
        );

        int scopeH = 66;
        int totalContentH = (scopeH + 6) + sliders.size() * 37 + toggles.size() * 33;
        int listH = Math.max(40, (y + h) - curY);
        int maxScroll = Math.max(0, totalContentH - listH);
        humanizerScrollTarget = Math.clamp(humanizerScrollTarget, 0.0, maxScroll);
        humanizerScroll = SleekTheme.approachDouble(humanizerScroll, humanizerScrollTarget, 15.0, dt);
        int cardW = maxScroll > 0 ? (w - 8) : w;
        int clipTop = curY;
        int clipBottom = y + h;

        g.enableScissor(x - 2, clipTop, x + w + 2, clipBottom);
        int drawY = curY - (int) Math.round(humanizerScroll);

        // Live Humanizer Curve Oscilloscope (morphs in real time as you drag sliders!)
        if (drawY + scopeH > clipTop && drawY < clipBottom) {
            drawHumanizerOscilloscope(g, x, drawY, cardW, scopeH, cfg, mouseX, mouseY, alpha);
        }
        drawY += scopeH + 6;

        for (SliderRow row : sliders) {
            if (drawY + 34 > clipTop && drawY < clipBottom) {
                drawSliderCard(g, x, drawY, cardW, row, mouseX, mouseY, dt, alpha, clipTop, clipBottom);
            }
            drawY += 37;
        }
        for (ToggleRow row : toggles) {
            if (drawY + 30 > clipTop && drawY < clipBottom) {
                drawToggleCard(g, x, drawY, cardW, row, mouseX, mouseY, dt, alpha, clipTop, clipBottom);
            }
            drawY += 33;
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 4, curY + 2, listH - 4, humanizerScroll, maxScroll, totalContentH, displayTabAccent, alpha);
    }

    private void drawHumanizerOscilloscope(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                           SleekConfig cfg, int mouseX, int mouseY, float alpha) {
        SleekTheme.drawGlassCard(g, x, y, w, h, 0.28f, alpha, mouseX, mouseY, displayTabAccent);

        // Header strip inside oscilloscope
        SleekTheme.drawGlowDot(g, x + 9, y + 8, 4, displayTabAccent, animTime, alpha);
        g.text(this.font, "LIVE AIM CURVE", x + 17, y + 6, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);

        int splitX = x + Math.round(w * 0.58f);
        g.text(this.font, "CLICK RHYTHM", splitX + 8, y + 6, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);

        int scopeY = y + 17;
        int scopeH = h - 22;
        int leftX = x + 7;
        int leftW = Math.max(40, splitX - leftX - 4);
        int rightX = splitX + 4;
        int rightW = Math.max(40, (x + w - 7) - rightX);

        // Dark recessed oscilloscope wells
        SleekTheme.fillRounded(g, leftX, scopeY, leftW, scopeH, 4, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));
        SleekTheme.fillRounded(g, rightX, scopeY, rightW, scopeH, 4, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, alpha));

        // Subtle oscilloscope center gridlines
        int gridCol = SleekTheme.withAlpha(0x14FFFFFF, alpha);
        g.fill(leftX + 3, scopeY + scopeH / 2, leftX + leftW - 3, scopeY + scopeH / 2 + 1, gridCol);
        g.fill(leftX + leftW / 2, scopeY + 3, leftX + leftW / 2 + 1, scopeY + scopeH - 3, gridCol);
        g.fill(rightX + 3, scopeY + scopeH - 9, rightX + rightW - 3, scopeY + scopeH - 8, gridCol);

        // Left pane: Cubic Bezier Mouse Aim Arc (live-morphed by aimSmoothness, aimJitter, buildSpeed)
        float ax = leftX + 12f;
        float ay = scopeY + scopeH - 10f;
        float bx = leftX + leftW - 14f;
        float by = scopeY + 11f;

        float smooth = Math.clamp(cfg.aimSmoothness, 0.1f, 1.0f);
        float jitter = Math.clamp(cfg.aimJitter, 0.0f, 1.0f);
        float arch = (scopeH * 0.55f) * (0.15f + smooth * 0.95f);
        float c1x = ax + (bx - ax) * 0.30f;
        float c1y = ay - arch;
        float c2x = ax + (bx - ax) * 0.72f;
        float c2y = by + arch * (0.28f - smooth * 0.45f);

        // Scatter variance halo around target B scaled by aimJitter
        int haloR = Math.max(2, Math.round(2f + jitter * 8f));
        SleekTheme.fillRounded(g, Math.round(bx) - haloR, Math.round(by) - haloR, haloR * 2, haloR * 2, haloR,
                SleekTheme.setAlpha(displayTabAccent, Math.round((26f + jitter * 44f) * alpha)));
        // Target A & B markers
        g.fill(Math.round(ax) - 1, Math.round(ay) - 1, Math.round(ax) + 2, Math.round(ay) + 2,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha));
        g.fill(Math.round(bx) - 1, Math.round(by) - 1, Math.round(bx) + 2, Math.round(by) + 2,
                SleekTheme.withAlpha(SleekTheme.ACCENT_CYAN, alpha));

        int segs = 22;
        int prevX = Math.round(ax);
        int prevY = Math.round(ay);
        int curveCol = SleekTheme.withAlpha(SleekTheme.lerpColor(displayTabAccent, SleekTheme.ACCENT_CYAN, 0.35f), alpha * 0.85f);
        for (int i = 1; i <= segs; i++) {
            float t = (float) i / segs;
            float inv = 1f - t;
            float px = inv * inv * inv * ax + 3f * inv * inv * t * c1x + 3f * inv * t * t * c2x + t * t * t * bx;
            float py = inv * inv * inv * ay + 3f * inv * inv * t * c1y + 3f * inv * t * t * c2y + t * t * t * by;
            float wob = (float) Math.sin(t * 24f + animTime * 7.5f) * jitter * 2.8f * (float) Math.sin(t * Math.PI);
            int ix = Math.clamp(Math.round(px), leftX + 2, leftX + leftW - 3);
            int iy = Math.clamp(Math.round(py + wob), scopeY + 2, scopeY + scopeH - 3);
            SleekTheme.drawLine(g, prevX, prevY, ix, iy, curveCol);
            prevX = ix;
            prevY = iy;
        }

        // Animated traveling aim cursor + comet trail
        float speedRate = 0.45f + cfg.buildSpeed * 1.15f;
        float cursorT = (animTime * speedRate) % 1.25f;
        if (cursorT <= 1.0f) {
            float easedT = SleekTheme.easeInOutCubic(cursorT);
            for (int trail = 4; trail >= 0; trail--) {
                float tt = Math.max(0f, easedT - trail * 0.045f);
                float inv = 1f - tt;
                float px = inv * inv * inv * ax + 3f * inv * inv * tt * c1x + 3f * inv * tt * tt * c2x + tt * tt * tt * bx;
                float py = inv * inv * inv * ay + 3f * inv * inv * tt * c1y + 3f * inv * tt * tt * c2y + tt * tt * tt * by;
                float wob = (float) Math.sin(tt * 24f + animTime * 7.5f) * jitter * 2.8f * (float) Math.sin(tt * Math.PI);
                int ix = Math.clamp(Math.round(px), leftX + 3, leftX + leftW - 4);
                int iy = Math.clamp(Math.round(py + wob), scopeY + 3, scopeY + scopeH - 4);
                if (trail == 0) {
                    SleekTheme.fillRounded(g, ix - 3, iy - 3, 6, 6, 3, SleekTheme.setAlpha(displayTabAccent, Math.round(90f * alpha)));
                    g.fill(ix - 1, iy - 1, ix + 2, iy + 2, SleekTheme.withAlpha(0xFFFFFFFF, alpha));
                } else {
                    int ta = Math.round((140f / (trail + 1)) * alpha);
                    g.fill(ix - 1, iy - 1, ix + 1, iy + 1, SleekTheme.setAlpha(SleekTheme.ACCENT_CYAN, ta));
                }
            }
        }

        // Right pane: Live scrolling click rhythm pulse train (buildSpeed + pauseChance)
        int baseLineY = scopeY + scopeH - 9;
        float clicksPerSec = 1.0f + cfg.buildSpeed * 4.5f;
        float windowSec = 3.2f;
        float pxPerSec = (rightW - 10f) / windowSec;
        float spacingPx = Math.max(7f, pxPerSec / clicksPerSec);
        float scrollOffset = (animTime * pxPerSec) % spacingPx;
        int baseCol = SleekTheme.setAlpha(displayTabAccent, Math.round(90f * alpha));
        g.fill(rightX + 5, baseLineY, rightX + rightW - 5, baseLineY + 1, baseCol);

        int idx = 0;
        for (float rx = rightX + rightW - 6 - scrollOffset; rx >= rightX + 6; rx -= spacingPx) {
            int pulseIdx = (int) Math.floor((animTime * pxPerSec) / spacingPx) - idx;
            // Deterministic hash per pulse to visualize thinking-pause breather gaps
            int hash = Math.abs((pulseIdx * 73856093) ^ (pulseIdx * 19349663)) % 100;
            boolean pausedGap = (hash / 100f) < (cfg.pauseChance * 0.55f);
            if (!pausedGap) {
                float varH = 0.72f + ((hash % 29) / 100f);
                int spikeH = Math.max(6, Math.round((scopeH - 16) * varH));
                int ix = Math.round(rx);
                int topY = baseLineY - spikeH;
                int spikeCol = SleekTheme.lerpColor(displayTabAccent, SleekTheme.ACCENT_CYAN, (hash % 100) / 100f);
                g.fill(ix - 1, topY + 2, ix + 2, baseLineY, SleekTheme.setAlpha(spikeCol, Math.round(52f * alpha)));
                g.fill(ix, topY, ix + 1, baseLineY, SleekTheme.withAlpha(spikeCol, alpha));
                g.fill(ix, topY, ix + 1, topY + 2, SleekTheme.withAlpha(0xFFFFFFFF, alpha * 0.9f));
            }
            idx++;
        }
    }

    private void drawSurvivalTab(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                 int mouseX, int mouseY, float dt, float alpha) {
        SleekConfig cfg = SleekConfig.get();
        int curY = y;

        // 1. Supply Chests Control Card
        int cardH = 42;
        SleekTheme.drawGlassCard(g, x, curY, w, cardH, 0.35f, alpha, mouseX, mouseY, displayTabAccent);

        int count = SurvivalSupplyManager.getTaggedCount();
        g.text(this.font, "Supply Chests", x + 10, curY + 6, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        SleekTheme.drawBadge(g, this.font, count + " Tagged", x + w - this.font.width(count + " Tagged") - 20, curY + 4,
                SleekTheme.withAlpha(count > 0 ? 0x2634D399 : SleekTheme.CONTROL_BG, alpha),
                SleekTheme.withAlpha(count > 0 ? SleekTheme.STATUS_GREEN : SleekTheme.TEXT_MUTED, alpha));

        int btnY = curY + 21;
        drawActionButton(g, "surv_scan_chest", x + 10, btnY, 130, 16, "Scan Nearby (24b)", true,
                mouseX, mouseY, dt, alpha, () -> SurvivalSupplyManager.scanNearbyChests(24));
        drawActionButton(g, "surv_tag_chest", x + 146, btnY, 108, 16, "Tag Looked-At", false,
                mouseX, mouseY, dt, alpha, SurvivalSupplyManager::toggleLookedAtChest);
        drawActionButton(g, "surv_clr_chest", x + w - 58, btnY, 48, 16, "Clear", false,
                mouseX, mouseY, dt, alpha, SurvivalSupplyManager::clearTaggedChests);

        curY += cardH + 5;

        // 2. Water Sources Control Card
        SleekTheme.drawGlassCard(g, x, curY, w, cardH, 0.35f, alpha, mouseX, mouseY, displayTabAccent);

        int waterCount = SurvivalSupplyManager.getTaggedWaterCount();
        g.text(this.font, "Water Sources", x + 10, curY + 6, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        SleekTheme.drawBadge(g, this.font, waterCount + " Tagged", x + w - this.font.width(waterCount + " Tagged") - 20, curY + 4,
                SleekTheme.withAlpha(waterCount > 0 ? 0x2A06B6D4 : SleekTheme.CONTROL_BG, alpha),
                SleekTheme.withAlpha(waterCount > 0 ? SleekTheme.ACCENT_CYAN : SleekTheme.TEXT_MUTED, alpha));

        int wBtnY = curY + 21;
        drawActionButton(g, "surv_scan_water", x + 10, wBtnY, 130, 16, "Scan Water (24b)", true,
                mouseX, mouseY, dt, alpha, () -> SurvivalSupplyManager.scanNearbyWaterSources(24));
        drawActionButton(g, "surv_tag_water", x + 146, wBtnY, 108, 16, "Tag Looked-At", false,
                mouseX, mouseY, dt, alpha, SurvivalSupplyManager::toggleLookedAtWaterSource);
        drawActionButton(g, "surv_clr_water", x + w - 58, wBtnY, 48, 16, "Clear", false,
                mouseX, mouseY, dt, alpha, SurvivalSupplyManager::clearTaggedWaterSources);

        curY += cardH + 6;

        List<ToggleRow> toggles = List.of(
                new ToggleRow("dig_before", "Auto-Dig Before Building", "Excavate underground schematic area first, then build",
                        () -> cfg.autoDigBeforeBuild, v -> cfg.autoDigBeforeBuild = v),
                new ToggleRow("dig_spill", "3x3 Boundary Spill", "Allow 3x3 blast to clear safe blocks outside box borders",
                        () -> cfg.dig3x3AllowBoundarySpill, v -> cfg.dig3x3AllowBoundarySpill = v),
                new ToggleRow("dig_dump", "Auto-Dump Mined Items", "Deposit mined bulk items into tagged chests when bag fills",
                        () -> cfg.autoDumpDigInventory, v -> cfg.autoDumpDigInventory = v),
                new ToggleRow("dig_plug_lava", "Plug Lava Pockets", "Safely seal exposed lava touching unmined quarry blocks",
                        () -> cfg.autoPlugDigLava, v -> cfg.autoPlugDigLava = v),
                new ToggleRow("xp_repair", "Auto XP Bottle Repair", "Mend low-durability tools using inventory XP bottles",
                        () -> cfg.autoXpRepair, v -> cfg.autoXpRepair = v),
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
                        () -> cfg.autoSortHotbar, v -> cfg.autoSortHotbar = v),
                new ToggleRow("gui_glide", "Smooth GUI Cursor Glide", "Visually glide mouse across chest & inventory slots",
                        () -> cfg.guiCursorGlide, v -> cfg.guiCursorGlide = v)
        );

        SliderRow xpThreshold = new SliderRow("xp_repair_pct", "XP Repair Durability", "Throw inventory XP bottles when tool drops below",
                0.08f, 0.65f, () -> cfg.xpRepairThreshold, v -> cfg.xpRepairThreshold = v,
                v -> Math.round(v * 100) + "% left");
        SliderRow threshold = new SliderRow("restock_pct", "Restock Trigger Threshold", "Walk to chests when stack drops below",
                0.05f, 0.50f, () -> cfg.restockThreshold, v -> cfg.restockThreshold = v,
                v -> Math.round(v * 100) + "% stack");

        int digModeCardH = 44;
        int totalContentH = (digModeCardH + 6) + toggles.size() * 32 + 37 * 2;
        int listH = Math.max(40, (y + h) - curY);
        int maxScroll = Math.max(0, totalContentH - listH);
        survivalScrollTarget = Math.clamp(survivalScrollTarget, 0.0, maxScroll);
        survivalScroll = SleekTheme.approachDouble(survivalScroll, survivalScrollTarget, 15.0, dt);
        int cardW = maxScroll > 0 ? (w - 8) : w;

        int clipTop = curY;
        int clipBottom = y + h;
        g.enableScissor(x - 2, clipTop, x + w + 2, clipBottom);
        int drawY = curY - (int) Math.round(survivalScroll);

        // Underground Auto-Digger Pickaxe Mode selector card (Normal 1x1 vs 3x3 Pickaxe)
        if (drawY + digModeCardH > clipTop && drawY < clipBottom) {
            SleekTheme.drawGlassCard(g, x, drawY, cardW, digModeCardH, 0.25f, alpha, mouseX, mouseY, displayTabAccent);
            g.text(this.font, "Auto-Digger Pickaxe Mode", x + 10, drawY + 6,
                    SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            String modeBadge = cfg.dig3x3Mode ? "3x3 AREA" : "1x1 NORMAL";
            SleekTheme.drawBadge(g, this.font, modeBadge, x + cardW - this.font.width(modeBadge) - 18, drawY + 4,
                    SleekTheme.withAlpha(cfg.dig3x3Mode ? 0x2A34D399 : 0x2638BDF8, alpha),
                    SleekTheme.withAlpha(cfg.dig3x3Mode ? SleekTheme.STATUS_GREEN : SleekTheme.ACCENT_CYAN, alpha));

            int modeBtnY = drawY + 21;
            int modeGap = 6;
            int modeBtnW = (cardW - 20 - modeGap) / 2;
            if (modeBtnY + 17 > clipTop && modeBtnY < clipBottom) {
                drawActionButton(g, "dig_mode_1x1", x + 10, modeBtnY, modeBtnW, 17, "Normal Pickaxe (1x1)",
                        !cfg.dig3x3Mode, mouseX, mouseY, dt, alpha, () -> {
                            cfg.dig3x3Mode = false;
                            SleekConfig.save();
                        });
                drawActionButton(g, "dig_mode_3x3", x + 10 + modeBtnW + modeGap, modeBtnY, modeBtnW, 17, "3x3 Pickaxe",
                        cfg.dig3x3Mode, mouseX, mouseY, dt, alpha, () -> {
                            cfg.dig3x3Mode = true;
                            SleekConfig.save();
                        });
            }
        }
        drawY += digModeCardH + 6;

        for (ToggleRow row : toggles) {
            if (drawY + 30 > clipTop && drawY < clipBottom) {
                drawToggleCard(g, x, drawY, cardW, row, mouseX, mouseY, dt, alpha, clipTop, clipBottom);
            }
            drawY += 32;
        }
        if (drawY + 34 > clipTop && drawY < clipBottom) {
            drawSliderCard(g, x, drawY + 1, cardW, xpThreshold, mouseX, mouseY, dt, alpha, clipTop, clipBottom);
        }
        drawY += 37;
        if (drawY + 34 > clipTop && drawY < clipBottom) {
            drawSliderCard(g, x, drawY + 1, cardW, threshold, mouseX, mouseY, dt, alpha, clipTop, clipBottom);
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 4, curY + 2, listH - 4, survivalScroll, maxScroll, totalContentH, displayTabAccent, alpha);
    }

    private void drawSafetyTab(GuiGraphicsExtractor g, int x, int y, int w, int h,
                               int mouseX, int mouseY, float dt, float alpha) {
        SleekConfig cfg = SleekConfig.get();
        int curY = y;

        List<ToggleRow> toggles = List.of(
                new ToggleRow("manual", "Manual Input = Instant Pause", "WASD, mouse look, jump, sneak, or clicks pause instantly",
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
                new ToggleRow("pearl_escape", "Ender Pearl Escape", "Throw an inventory Ender Pearl when trapped with no way out",
                        () -> cfg.enderPearlEscape, v -> cfg.enderPearlEscape = v),
                new ToggleRow("enforce_reach", "Per-Face Reach Cap", "Measure closest clicked block face & live raycast hit",
                        () -> cfg.vanillaParity.enforcePerFaceReach, v -> cfg.vanillaParity.enforcePerFaceReach = v),
                new ToggleRow("strict_reach", "Strict Reach Cap", "Enforce strict max reach (off = use soft reach ceiling)",
                        () -> cfg.vanillaParity.strictReachCap, v -> cfg.vanillaParity.strictReachCap = v),
                new ToggleRow("throttle_scaffold", "Throttle Scaffold Cadence", "Pace tower, bridge & temp clicks to survival intervals",
                        () -> cfg.vanillaParity.throttleScaffoldCadence, v -> cfg.vanillaParity.throttleScaffoldCadence = v),
                new ToggleRow("hud", "Show Minimal Corner HUD", "Display Sleek status pill while playing",
                        () -> cfg.showHud, v -> cfg.showHud = v),
                new ToggleRow("next_block", "Next Block Target Pill", "Show next target block underneath top HUD bar",
                        () -> cfg.showNextBlockHud, v -> cfg.showNextBlockHud = v),
                new ToggleRow("chameleon", "Chameleon Material Tinting", "Smoothly tint HUD glow to active block palette",
                        () -> cfg.chameleonHud, v -> cfg.chameleonHud = v),
                new ToggleRow("diegetic3d", "Diegetic 3D Echoes & Tags", "Placement ripples, next-block chain & chest stock tags",
                        () -> cfg.diegetic3dFx, v -> cfg.diegetic3dFx = v),
                new ToggleRow("debug_logs", "Verbose Debug Logs", "Write [Sleek] logs (off = vanilla-clean latest.log)",
                        () -> cfg.debugLogs, v -> cfg.debugLogs = v)
        );

        List<SliderRow> sliders = List.of(
                new SliderRow("min_hp", "Emergency Pause Health", "Auto-pause if health drops under",
                        2.0f, 9.5f, () -> cfg.minHealthHearts, v -> cfg.minHealthHearts = v,
                        v -> String.format(Locale.US, "%.1f Hearts", v)),
                new SliderRow("max_place_reach", "Strict Place Reach", "Max placement reach when strict cap is enabled",
                        2.5f, 4.5f, () -> (float) cfg.vanillaParity.maxPlaceReach, v -> cfg.vanillaParity.maxPlaceReach = v,
                        v -> String.format(Locale.US, "%.2f b", v)),
                new SliderRow("max_break_reach", "Strict Break Reach", "Max mining reach when strict cap is enabled",
                        2.5f, 4.5f, () -> (float) cfg.vanillaParity.maxBreakReach, v -> cfg.vanillaParity.maxBreakReach = v,
                        v -> String.format(Locale.US, "%.2f b", v)),
                new SliderRow("soft_reach", "Soft Reach Ceiling", "Reach ceiling when strict cap is disabled",
                        3.0f, 4.1f, () -> (float) cfg.vanillaParity.softReachCeiling, v -> cfg.vanillaParity.softReachCeiling = v,
                        v -> String.format(Locale.US, "%.2f b", v))
        );

        int totalContentH = toggles.size() * 34 + sliders.size() * 38 + 34;
        int maxScroll = Math.max(0, totalContentH - h);
        safetyScrollTarget = Math.clamp(safetyScrollTarget, 0.0, maxScroll);
        safetyScroll = SleekTheme.approachDouble(safetyScroll, safetyScrollTarget, 15.0, dt);
        int cardW = maxScroll > 0 ? (w - 8) : w;

        int clipTop = curY;
        int clipBottom = curY + h;
        g.enableScissor(x - 2, clipTop, x + w + 2, clipBottom);
        int drawY = curY - (int) Math.round(safetyScroll);
        for (ToggleRow row : toggles) {
            if (drawY + 30 > clipTop && drawY < clipBottom) {
                drawToggleCard(g, x, drawY, cardW, row, mouseX, mouseY, dt, alpha, clipTop, clipBottom);
            }
            drawY += 34;
        }
        for (SliderRow slider : sliders) {
            if (drawY + 34 > clipTop && drawY < clipBottom) {
                drawSliderCard(g, x, drawY + 2, cardW, slider, mouseX, mouseY, dt, alpha, clipTop, clipBottom);
            }
            drawY += 38;
        }
        if (drawY + 28 > clipTop && drawY < clipBottom) {
            SleekTheme.drawGlassCard(g, x, drawY, cardW, 28, 0.12f, alpha, mouseX, mouseY, displayTabAccent);
            g.text(this.font, "First-Time Onboarding", x + 10, drawY + 5, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
            g.text(this.font, "Replay tutorial & SLEEK launch intro", x + 10, drawY + 15, SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha), false);
            int btnW = 104;
            int btnX = x + cardW - btnW - 6;
            int btnY = drawY + 5;
            if (btnY + 18 > clipTop && btnY < clipBottom) {
                drawActionButton(g, "safety_replay_intro", btnX, btnY, btnW, 18, "Replay Tutorial", true,
                        mouseX, mouseY, dt, alpha, () -> {
                            cfg.hasSeenIntro = false;
                            SleekConfig.save();
                            resetBootSplashForReplay();
                            if (this.minecraft != null) {
                                this.minecraft.gui.setScreen(new SleekIntroScreen(null));
                            }
                        });
            }
        }
        g.disableScissor();
        SleekTheme.drawScrollbar(g, x + w - 4, curY + 2, h - 4, safetyScroll, maxScroll, totalContentH, displayTabAccent, alpha);
    }

    private void drawToggleCard(GuiGraphicsExtractor g, int x, int y, int w, ToggleRow row, int mouseX, int mouseY,
                                float dt, float alpha, int clipTop, int clipBottom) {
        int h = 30;
        int hitTop = Math.max(y, clipTop);
        int hitBottom = Math.min(y + h, clipBottom);
        boolean hovered = hitBottom > hitTop && SleekTheme.isHovered(mouseX, mouseY, x, hitTop, w, hitBottom - hitTop);
        boolean enabled = row.getter().get();

        float hp = updateHover("tgl_" + row.id(), hovered, dt);
        float target = enabled ? 1f : 0f;
        float cur = toggleAnim.getOrDefault(row.id(), target);
        float vel = toggleVel.getOrDefault(row.id(), 0f);
        float force = (target - cur) * 340f;
        vel = (vel + force * dt) * (float) Math.exp(-17.5f * dt);
        cur += vel * dt;
        if (Math.abs(target - cur) < 0.002f && Math.abs(vel) < 0.02f) {
            cur = target;
            vel = 0f;
        }
        toggleAnim.put(row.id(), cur);
        toggleVel.put(row.id(), vel);

        String zoneKey = "tgl:" + row.id();
        SleekTheme.drawGlassCard(g, x, y, w, h, hp, alpha, mouseX, mouseY, displayTabAccent);
        SleekTheme.drawRipples(g, zoneKey, x, y, w, h, alpha);
        g.text(this.font, row.title(), x + 10, y + 6, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);
        g.text(this.font, row.desc(), x + 10, y + 17, SleekTheme.withAlpha(SleekTheme.textMuted(), alpha), false);

        SleekTheme.drawTogglePill(g, x + w - 38, y + 8, enabled, cur, hp, displayTabAccent, alpha, vel);

        if (hitBottom > hitTop) {
            clickZones.add(new ClickZone(zoneKey, x, hitTop, w, hitBottom - hitTop, () -> {
                row.setter().accept(!row.getter().get());
                SleekConfig.save();
            }));
        }
    }

    private void drawSliderCard(GuiGraphicsExtractor g, int x, int y, int w, SliderRow row, int mouseX, int mouseY,
                                float dt, float alpha, int clipTop, int clipBottom) {
        int h = 34;
        int hitTop = Math.max(y, clipTop);
        int hitBottom = Math.min(y + h, clipBottom);
        boolean dragging = draggingSlider != null && draggingSlider.id().equals(row.id());
        boolean hovered = (hitBottom > hitTop && SleekTheme.isHovered(mouseX, mouseY, x, hitTop, w, hitBottom - hitTop))
                || dragging;

        float hp = updateHover("sld_" + row.id(), hovered, dt);
        float rawVal = row.getter().get();
        float targetNorm = Math.clamp((rawVal - row.min()) / (row.max() - row.min()), 0f, 1f);
        float displayNorm = dragging
                ? targetNorm
                : SleekTheme.approach(sliderVisual.getOrDefault(row.id(), targetNorm), targetNorm, 14f, dt);
        sliderVisual.put(row.id(), displayNorm);

        SleekTheme.drawGlassCard(g, x, y, w, h, hp, alpha, mouseX, mouseY, displayTabAccent);
        g.text(this.font, row.title(), x + 10, y + 6, SleekTheme.withAlpha(SleekTheme.textPrimary(), alpha), false);

        String formatted = row.formatter().apply(rawVal);
        int valW = this.font.width(formatted);
        g.text(this.font, formatted, x + w - valW - 10, y + 6, SleekTheme.withAlpha(displayTabAccent, alpha), false);

        int sliderX = x + 10;
        int sliderY = y + 17;
        int sliderW = w - 20;
        SleekTheme.drawSlider(g, sliderX, sliderY, sliderW, displayNorm, hp, dragging, displayTabAccent, alpha);

        int sTop = Math.max(sliderY - 2, clipTop);
        int sBottom = Math.min(sliderY + 14, clipBottom);
        if (sBottom > sTop) {
            sliderHitboxes.add(new SliderHitbox(sliderX - 4, sTop, sliderW + 8, sBottom - sTop, row));
        }
    }

    private void drawActionButton(GuiGraphicsExtractor g, String id, int x, int y, int w, int h, String label,
                                  boolean accent, int mouseX, int mouseY, float dt, float alpha, Runnable onClick) {
        String key = "btn:" + id;
        boolean hovered = SleekTheme.isHovered(mouseX, mouseY, x, y, w, h);
        float hp = updateHover("btn_" + id, hovered, dt);

        // Trigger diagonal specular light sweep when newly hovered
        boolean wasHovered = prevHoverState.getOrDefault(key, false);
        prevHoverState.put(key, hovered);
        float sweep = hoverSweep.getOrDefault(key, 1f);
        if (hovered && !wasHovered) {
            sweep = 0.001f;
        } else if (sweep < 1f) {
            sweep = Math.min(1f, sweep + dt * 2.4f);
        }
        hoverSweep.put(key, sweep);

        // Tactile 1px click press-recoil
        float recoil = SleekTheme.approach(pressRecoil.getOrDefault(key, 0f), 0f, 18f, dt);
        pressRecoil.put(key, recoil);
        int drawY = y + Math.round(recoil * 1.35f);

        int tabAccent = displayTabAccent;
        int bg = accent
                ? SleekTheme.lerpColor(SleekTheme.setAlpha(tabAccent, 46), SleekTheme.setAlpha(tabAccent, 82), hp)
                : SleekTheme.lerpColor(SleekTheme.cardBg(), SleekTheme.cardHover(), hp);
        int border = accent
                ? SleekTheme.lerpColor(tabAccent, SleekTheme.lerpColor(tabAccent, 0xFFFFFFFF, 0.45f), hp)
                : SleekTheme.lerpColor(SleekTheme.borderSubtle(), SleekTheme.setAlpha(tabAccent, 148), hp);

        SleekTheme.fillRounded(g, x, drawY, w, h, SleekTheme.buttonRadius(), SleekTheme.withAlpha(bg, alpha));
        SleekTheme.drawRipples(g, key, x, drawY, w, h, alpha);
        if (sweep > 0.001f && sweep < 0.999f) {
            SleekTheme.drawSpecularSweep(g, x, drawY, w, h, sweep, tabAccent, alpha * (accent ? 1.0f : 0.72f));
        }
        SleekTheme.drawBorder(g, x, drawY, w, h, SleekTheme.withAlpha(border, alpha));
        SleekTheme.drawSpotlightBorder(g, x, drawY, w, h, mouseX, mouseY, tabAccent, alpha * 0.9f);

        int textW = this.font.width(label);
        int textCol = accent
                ? SleekTheme.lerpColor(tabAccent, 0xFFFFFFFF, 0.25f + hp * 0.2f)
                : SleekTheme.lerpColor(SleekTheme.textSecondary(), SleekTheme.textPrimary(), Math.max(0.55f, hp));
        g.text(this.font, label, x + (w - textW) / 2, drawY + (h - 7) / 2, SleekTheme.withAlpha(textCol, alpha), false);

        clickZones.add(new ClickZone(key, x, y, w, h, onClick));
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (currentUiAlpha < 0.7f) {
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            if (activeTab == Tab.THEME && ThemeStudioPanel.mouseClicked(event.x(), event.y())) {
                return true;
            }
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
                    pressRecoil.put(zone.key(), 1f);
                    SleekTheme.spawnRipple(zone.key(), event.x(), event.y(), displayTabAccent);
                    zone.action().run();
                    return true;
                }
            }
            if (activeTab == Tab.BLUEPRINTS && SleekSchematicPreview.tryStartScrubberDrag(event.x(), event.y())) {
                return true;
            }
            if (activeTab == Tab.BLUEPRINTS && hasPreviewBox
                    && SleekTheme.isHovered(event.x(), event.y(), previewX, previewY, previewW, previewH)) {
                draggingPreview = true;
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (activeTab == Tab.THEME && event.button() == InputConstants.MOUSE_BUTTON_LEFT
                && ThemeStudioPanel.mouseDragged(event.x())) {
            return true;
        }
        if (draggingSlider != null && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            updateDraggingSlider(event.x());
            return true;
        }
        if (SleekSchematicPreview.isDraggingScrubber() && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            SleekSchematicPreview.updateScrubberDrag(event.y());
            return true;
        }
        if (draggingPreview && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            SleekSchematicPreview.dragOrbit((float) dx, (float) dy);
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        boolean handled = false;
        if (ThemeStudioPanel.mouseReleased()) {
            handled = true;
        }
        if (draggingSlider != null) {
            draggingSlider = null;
            SleekConfig.save();
            handled = true;
        }
        if (SleekSchematicPreview.isDraggingScrubber()) {
            SleekSchematicPreview.stopScrubberDrag();
            handled = true;
        }
        if (draggingPreview) {
            draggingPreview = false;
            handled = true;
        }
        if (handled) return true;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (activeTab == Tab.BLUEPRINTS) {
            if (hasPreviewBox && SleekTheme.isHovered(mouseX, mouseY, previewX, previewY, previewW, previewH)) {
                SleekSchematicPreview.scrollZoom(scrollY);
                return true;
            }
            blueprintScrollTarget -= scrollY * 26.0;
            return true;
        } else if (activeTab == Tab.HUMANIZER) {
            humanizerScrollTarget -= scrollY * 24.0;
            return true;
        } else if (activeTab == Tab.MATERIALS) {
            MaterialsPanel.scroll(scrollY);
            return true;
        } else if (activeTab == Tab.SURVIVAL) {
            survivalScrollTarget -= scrollY * 24.0;
            return true;
        } else if (activeTab == Tab.SAFETY) {
            safetyScrollTarget -= scrollY * 24.0;
            return true;
        } else if (activeTab == Tab.THEME) {
            ThemeStudioPanel.scroll(scrollY);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void updateDraggingSlider(double mouseX) {
        float norm = (float) Math.clamp((mouseX - draggingSliderX) / draggingSliderW, 0.0, 1.0);
        float value = draggingSlider.min() + norm * (draggingSlider.max() - draggingSlider.min());
        draggingSlider.setter().accept(value);
    }
}