package com.sleek.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.sleek.config.SleekConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Animated first-launch onboarding screen shown when first entering a world with Sleek Client.
 * Covers core controls, getting started with schematics, recommended survival loadout,
 * and the required Lunar Client FPS limiter settings.
 */
public class SleekIntroScreen extends Screen {
    private static final int TOTAL_SLIDES = 4;

    private record ClickZone(String key, int x, int y, int w, int h, Runnable action) {}

    private final ItemStack iconCompass     = new ItemStack(Items.COMPASS);
    private final ItemStack iconPaper       = new ItemStack(Items.PAPER);
    private final ItemStack iconPlanks      = new ItemStack(Items.OAK_PLANKS);
    private final ItemStack iconRedstone    = new ItemStack(Items.REDSTONE);
    private final ItemStack iconScaffolding = new ItemStack(Items.SCAFFOLDING);
    private final ItemStack iconPickaxe     = new ItemStack(Items.IRON_PICKAXE);
    private final ItemStack iconChest       = new ItemStack(Items.CHEST);
    private final ItemStack iconWater       = new ItemStack(Items.WATER_BUCKET);
    private final ItemStack iconFood        = new ItemStack(Items.COOKED_BEEF);
    private final ItemStack iconClock       = new ItemStack(Items.CLOCK);

    private final Screen parent;
    private final boolean lunarDetected;

    private int currentSlide = 0;
    private int slideDirection = 1;
    private float openProgress = 0f;
    private float slideTime = 0f;
    private float animTime = 0f;
    private long lastFrameNanos = System.nanoTime();

    private final float[] dotWidths = {18f, 6f, 6f, 6f};
    private final Map<String, Float> hoverAnim = new HashMap<>();
    private final List<ClickZone> clickZones = new ArrayList<>();

    private String lastHoveredClickableKey = null;
    private int lastHoverMouseX = Integer.MIN_VALUE;
    private int lastHoverMouseY = Integer.MIN_VALUE;
    private boolean hoverSoundPrimed = false;

    public SleekIntroScreen(Screen parent) {
        super(Component.literal("Welcome to Sleek Client"));
        this.parent = parent;
        this.lunarDetected = detectLunarClient();
    }

    private static boolean detectLunarClient() {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            if (loader.isModLoaded("lunar") || loader.isModLoaded("lunarclient") || loader.isModLoaded("ichor")) {
                return true;
            }
            String cp = System.getProperty("java.class.path", "").toLowerCase(Locale.ROOT);
            String gameDir = loader.getGameDir().toAbsolutePath().toString().toLowerCase(Locale.ROOT);
            return cp.contains("lunar") || cp.contains("ichor") || gameDir.contains(".lunarclient");
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void markSeen() {
        SleekConfig cfg = SleekConfig.get();
        if (!cfg.hasSeenIntro) {
            cfg.hasSeenIntro = true;
            SleekConfig.save();
        }
    }

    @Override
    public void onClose() {
        markSeen();
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private void openDashboardAndFinish() {
        markSeen();
        if (this.minecraft != null) {
            if (this.parent instanceof SleekDashboardScreen) {
                this.minecraft.gui.setScreen(this.parent);
            } else {
                this.minecraft.gui.setScreen(new SleekDashboardScreen(null));
            }
        }
    }

    private void goToSlide(int target) {
        int clamped = Math.clamp(target, 0, TOTAL_SLIDES - 1);
        if (clamped == currentSlide) return;
        slideDirection = clamped > currentSlide ? 1 : -1;
        currentSlide = clamped;
        slideTime = 0f;
        hoverSoundPrimed = false;
        SleekTheme.playClickSound(this.minecraft, slideDirection > 0 ? 1.08f : 0.94f);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        float bgAlpha = SleekTheme.easeOutCubic(openProgress);
        graphics.fill(0, 0, this.width, this.height, SleekTheme.withAlpha(SleekTheme.BACKDROP, bgAlpha));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0.0001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;

        animTime += dt;
        slideTime += dt;
        openProgress = Math.min(1f, openProgress + dt * 3.2f);
        float easedOpen = SleekTheme.easeOutQuint(openProgress);

        clickZones.clear();
        extractBackground(g, mouseX, mouseY, delta);

        int winW = Math.min(488, this.width - 24);
        int winH = Math.min(312, this.height - 24);
        int winX = (this.width - winW) / 2;
        int slideUp = Math.round((1f - easedOpen) * 18f);
        int winY = (this.height - winH) / 2 + slideUp;

        // Soft floating shadow + customizable obsidian glass container
        int winRad = SleekTheme.windowRadius();
        int primary = SleekTheme.primaryAccent();
        int secondary = SleekTheme.secondaryAccent();
        SleekTheme.drawShadow(g, winX, winY, winW, winH, winRad, 4, easedOpen);
        SleekTheme.fillRoundedVerticalGradient(g, winX, winY, winW, winH, winRad,
                SleekTheme.withAlpha(SleekTheme.winBgTop(), easedOpen),
                SleekTheme.withAlpha(SleekTheme.winBg(), easedOpen));
        SleekTheme.drawBorder(g, winX, winY, winW, winH, SleekTheme.withAlpha(SleekTheme.borderSubtle(), easedOpen));
        SleekTheme.drawDraftingBackdrop(g, winX + 2, winY + 2, winW - 4, winH - 4, primary, animTime, easedOpen, mouseX, mouseY);
        SleekTheme.drawShimmerBar(g, winX + 12, winY, winW - 24, 2, primary, secondary, animTime, easedOpen);

        // Header bar
        int headerY = winY + 12;
        SleekTheme.drawGlowDot(g, winX + 16, headerY + 4, 6, primary, animTime, easedOpen);
        g.text(this.font, "SLEEK", winX + 27, headerY + 3, SleekTheme.withAlpha(SleekTheme.textPrimary(), easedOpen), false);
        int badgeX = winX + 27 + this.font.width("SLEEK") + 6;
        SleekTheme.drawBadge(g, this.font, "QUICK START", badgeX, headerY,
                SleekTheme.withAlpha(SleekTheme.setAlpha(primary, 40), easedOpen), SleekTheme.withAlpha(primary, easedOpen));

        // Step counter & Skip button
        String stepText = "Step " + (currentSlide + 1) + " of " + TOTAL_SLIDES;
        int skipW = 42;
        int skipX = winX + winW - skipW - 14;
        int stepX = skipX - this.font.width(stepText) - 10;
        g.text(this.font, stepText, stepX, headerY + 3, SleekTheme.withAlpha(SleekTheme.textMuted(), easedOpen), false);
        drawButton(g, "intro_skip", skipX, headerY - 2, skipW, 17, "Skip", false, mouseX, mouseY, dt, easedOpen, this::onClose);

        // Header divider
        int bodyTop = winY + 36;
        g.fill(winX + 14, bodyTop - 3, winX + winW - 14, bodyTop - 2, SleekTheme.withAlpha(SleekTheme.borderSubtle(), easedOpen));

        // Body viewport (clipped for crisp horizontal slide transitions)
        int footerH = 38;
        int bodyX = winX + 16;
        int bodyW = winW - 32;
        int bodyH = winH - 36 - footerH - 4;

        float slideEase = SleekTheme.easeOutQuint(Math.min(1f, slideTime * 3.1f));
        int slideOffsetX = Math.round((1f - slideEase) * 24f * slideDirection);
        float contentAlpha = easedOpen * SleekTheme.easeOutCubic(Math.min(1f, slideTime * 4.2f));

        g.enableScissor(winX + 4, bodyTop, winX + winW - 4, bodyTop + bodyH);
        int sx = bodyX + slideOffsetX;
        switch (currentSlide) {
            case 0 -> drawWelcomeSlide(g, sx, bodyTop + 4, bodyW, bodyH - 8, contentAlpha);
            case 1 -> drawBasicsSlide(g, sx, bodyTop + 4, bodyW, bodyH - 8, contentAlpha);
            case 2 -> drawLoadoutSlide(g, sx, bodyTop + 4, bodyW, bodyH - 8, contentAlpha);
            case 3 -> drawLunarSlide(g, sx, bodyTop + 4, bodyW, bodyH - 8, contentAlpha);
            default -> {}
        }
        g.disableScissor();

        // Footer divider + navigation controls
        int footerY = winY + winH - footerH;
        g.fill(winX + 14, footerY, winX + winW - 14, footerY + 1, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, easedOpen));
        drawFooter(g, winX + 16, footerY + 10, winW - 32, mouseX, mouseY, dt, easedOpen);
        updateHoverClickSound(mouseX, mouseY);
    }

    private void updateHoverClickSound(int mouseX, int mouseY) {
        if (openProgress < 0.75f) {
            hoverSoundPrimed = false;
            lastHoveredClickableKey = null;
            lastHoverMouseX = mouseX;
            lastHoverMouseY = mouseY;
            return;
        }

        String hoveredKey = null;
        for (ClickZone zone : clickZones) {
            if (SleekTheme.isHovered(mouseX, mouseY, zone.x(), zone.y(), zone.w(), zone.h())) {
                hoveredKey = zone.key();
                break;
            }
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

    private float staggerAlpha(int index, float baseAlpha) {
        float local = Math.clamp((slideTime - index * 0.065f) * 3.8f, 0f, 1f);
        return baseAlpha * SleekTheme.easeOutCubic(local);
    }

    private int staggerOffsetY(int index) {
        float local = Math.clamp((slideTime - index * 0.065f) * 3.4f, 0f, 1f);
        return Math.round((1f - SleekTheme.easeOutQuint(local)) * 10f);
    }

    // ---------------- Slide 1: Animated Welcome ----------------

    private void drawWelcomeSlide(GuiGraphicsExtractor g, int x, int y, int w, int h, float alpha) {
        // Animated layered emblem with gentle pulse & bob
        float a0 = staggerAlpha(0, alpha);
        int cx = x + w / 2;
        int emblemY = y + 8 + staggerOffsetY(0);
        int bob = (int) Math.round(Math.sin(animTime * 2.6f) * 2.0);
        float ringPulse = 0.5f + 0.5f * (float) Math.sin(animTime * 2.4f);

        int outerSize = 44 + Math.round(ringPulse * 4f);
        SleekTheme.fillRounded(g, cx - outerSize / 2, emblemY + 2 - (outerSize - 44) / 2,
                outerSize, outerSize, 12, SleekTheme.setAlpha(SleekTheme.ACCENT_CYAN, Math.round(22f * a0)));
        SleekTheme.fillRoundedVerticalGradient(g, cx - 19, emblemY + 5, 38, 38, 10,
                SleekTheme.withAlpha(0xE817253B, a0), SleekTheme.withAlpha(0xEE0F172A, a0));
        SleekTheme.drawBorder(g, cx - 19, emblemY + 5, 38, 38, SleekTheme.withAlpha(SleekTheme.ACCENT_CYAN, a0 * 0.85f));
        g.item(iconCompass, cx - 8, emblemY + 16 + bob);

        // Title + Subtitle
        float a1 = staggerAlpha(1, alpha);
        int titleY = emblemY + 52 + staggerOffsetY(1);
        String title = "Welcome to Sleek Client";
        g.text(this.font, title, cx - this.font.width(title) / 2, titleY,
                SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, a1), false);

        String sub = "Human-like survival schematic builder with built-in A* pathfinding";
        String trimmedSub = SleekTheme.trimText(this.font, sub, w - 12);
        g.text(this.font, trimmedSub, cx - this.font.width(trimmedSub) / 2, titleY + 13,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, a1), false);

        // Keycap quick-reference bar
        float a2 = staggerAlpha(2, alpha);
        int keyRowY = titleY + 32 + staggerOffsetY(2);
        String k1 = "RSHIFT", l1 = " Menu";
        String k2 = "P",      l2 = " Pause";
        String k3 = "WASD",   l3 = " Take Over";
        int totalKeyW = (this.font.width(k1) + 10 + this.font.width(l1))
                + (this.font.width(k2) + 10 + this.font.width(l2))
                + (this.font.width(k3) + 10 + this.font.width(l3)) + 28;
        int kx = cx - totalKeyW / 2;

        int kw1 = SleekTheme.drawKeycap(g, this.font, k1, kx, keyRowY, a2);
        g.text(this.font, l1, kx + kw1 + 2, keyRowY + 3, SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, a2), false);
        kx += kw1 + this.font.width(l1) + 14;

        int kw2 = SleekTheme.drawKeycap(g, this.font, k2, kx, keyRowY, a2);
        g.text(this.font, l2, kx + kw2 + 2, keyRowY + 3, SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, a2), false);
        kx += kw2 + this.font.width(l2) + 14;

        int kw3 = SleekTheme.drawKeycap(g, this.font, k3, kx, keyRowY, a2);
        g.text(this.font, l3, kx + kw3 + 2, keyRowY + 3, SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, a2), false);

        // 3 Feature highlight pills at bottom
        int cardGap = 8;
        int cardW = (w - cardGap * 2) / 3;
        int cardY = Math.min(y + h - 58, keyRowY + 28);
        int cardH = Math.max(46, Math.min(58, (y + h) - cardY - 2));

        drawMiniFeatureCard(g, x, cardY + staggerOffsetY(3), cardW, cardH,
                "Natural Curves", "Smooth mouse arcs & human click rhythm", SleekTheme.ACCENT_CYAN, staggerAlpha(3, alpha));
        drawMiniFeatureCard(g, x + cardW + cardGap, cardY + staggerOffsetY(4), cardW, cardH,
                "Smart Survival", "Scaffolding, water drops & chest restock", SleekTheme.STATUS_GREEN, staggerAlpha(4, alpha));
        drawMiniFeatureCard(g, x + (cardW + cardGap) * 2, cardY + staggerOffsetY(5), cardW, cardH,
                "Session Save", "Pause anytime & resume after relogging", SleekTheme.ACCENT_INDIGO, staggerAlpha(5, alpha));
    }

    private void drawMiniFeatureCard(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                     String title, String body, int accent, float alpha) {
        if (alpha <= 0.02f) return;
        SleekTheme.drawGlassCard(g, x, y, w, h, 0.25f, alpha);
        SleekTheme.fillRounded(g, x + 8, y + 7, 16, 2, 1, SleekTheme.withAlpha(accent, alpha));
        g.text(this.font, SleekTheme.trimText(this.font, title, w - 16), x + 8, y + 13,
                SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);
        SleekTheme.drawWrappedText(g, this.font, body, x + 8, y + 25, w - 16, 10,
                SleekTheme.withAlpha(SleekTheme.TEXT_MUTED, alpha));
    }

    // ---------------- Slide 2: The Basics ----------------

    private void drawBasicsSlide(GuiGraphicsExtractor g, int x, int y, int w, int h, float alpha) {
        float a0 = staggerAlpha(0, alpha);
        int hy = y + staggerOffsetY(0);
        g.text(this.font, "The Basics: Starting Your First Build", x, hy,
                SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, a0), false);
        g.text(this.font, "Everything you need to go from schematic file to finished survival build.",
                x, hy + 12, SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, a0), false);

        int cardStartY = y + 28;
        int gap = 7;
        int cardH = Math.max(50, Math.min(60, (h - 32 - gap * 2) / 3));

        drawStepCard(g, x, cardStartY + staggerOffsetY(1), w, cardH, 1, iconPaper,
                "Load a Schematic (.litematic or .schem)",
                "Press RSHIFT -> Open Folder to drop schematics into schematics/, or click 'Load Test Hut' to try Sleek immediately.",
                SleekTheme.ACCENT_CYAN, staggerAlpha(1, alpha));

        drawStepCard(g, x, cardStartY + (cardH + gap) + staggerOffsetY(2), w, cardH, 2, iconPlanks,
                "Align the 3D Blueprint Hologram",
                "Use Place Here, Rotate 90, and X / Y / Z Nudge in Blueprints. Check the Block List tab to see every item required.",
                SleekTheme.ACCENT_INDIGO, staggerAlpha(2, alpha));

        drawStepCard(g, x, cardStartY + (cardH + gap) * 2 + staggerOffsetY(3), w, cardH, 3, iconRedstone,
                "Build Hands-Free & Pause Anytime",
                "Click Start Building. Touch WASD or press P at any moment to pause cleanly—your placement & tagged chests auto-save.",
                SleekTheme.STATUS_GREEN, staggerAlpha(3, alpha));
    }

    private void drawStepCard(GuiGraphicsExtractor g, int x, int y, int w, int h, int stepNum,
                              ItemStack icon, String title, String desc, int accent, float alpha) {
        if (alpha <= 0.02f) return;
        SleekTheme.drawGlassCard(g, x, y, w, h, 0.2f, alpha);
        SleekTheme.fillRounded(g, x + 2, y + 8, 2, h - 16, 1, SleekTheme.withAlpha(accent, alpha));

        // Icon box
        int iconBoxY = y + (h - 26) / 2;
        SleekTheme.fillRounded(g, x + 10, iconBoxY, 26, 26, 5, SleekTheme.withAlpha(SleekTheme.CONTROL_BG, alpha));
        SleekTheme.drawBorder(g, x + 10, iconBoxY, 26, 26, SleekTheme.withAlpha(accent, alpha * 0.55f));
        g.item(icon, x + 15, iconBoxY + 5);

        int tx = x + 44;
        String numBadge = "0" + stepNum;
        SleekTheme.drawBadge(g, this.font, numBadge, tx, y + 7,
                SleekTheme.setAlpha(accent, Math.round(44f * alpha)), SleekTheme.withAlpha(accent, alpha));
        int titleX = tx + this.font.width(numBadge) + 15;
        g.text(this.font, SleekTheme.trimText(this.font, title, (x + w - 10) - titleX),
                titleX, y + 10, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);

        SleekTheme.drawWrappedText(g, this.font, desc, tx, y + 24, w - 54, 10,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha));
    }

    // ---------------- Slide 3: What to Use & Bring ----------------

    private void drawLoadoutSlide(GuiGraphicsExtractor g, int x, int y, int w, int h, float alpha) {
        float a0 = staggerAlpha(0, alpha);
        int hy = y + staggerOffsetY(0);
        g.text(this.font, "What to Bring & Recommended Setup", x, hy,
                SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, a0), false);
        g.text(this.font, "Keep these in your inventory & dashboard settings for smooth survival builds.",
                x, hy + 12, SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, a0), false);

        int gridY = y + 28;
        int gapX = 8;
        int gapY = 8;
        int cellW = (w - gapX) / 2;
        int cellH = Math.max(76, Math.min(92, (h - 32 - gapY) / 2));

        drawLoadoutCard(g, x, gridY + staggerOffsetY(1), cellW, cellH, iconScaffolding, null,
                "Bamboo Scaffolding",
                "Bring a stack for tall structures. Sleek climbs towers, bridges out, and cleans them up automatically.",
                SleekTheme.STATUS_GREEN, staggerAlpha(1, alpha));

        drawLoadoutCard(g, x + cellW + gapX, gridY + staggerOffsetY(2), cellW, cellH, iconPickaxe, null,
                "Cobble + Pickaxe",
                "Keep spare cobblestone & a pickaxe for temp solid supports when scaffolding can't anchor a block.",
                SleekTheme.ACCENT_CYAN, staggerAlpha(2, alpha));

        drawLoadoutCard(g, x, gridY + cellH + gapY + staggerOffsetY(3), cellW, cellH, iconChest, iconWater,
                "Chests & Water Bucket",
                "In Survival tab, scan nearby chests & a 2x2 water pool. Keep a water bucket for safe roof descents.",
                SleekTheme.ACCENT_INDIGO, staggerAlpha(3, alpha));

        drawLoadoutCard(g, x + cellW + gapX, gridY + cellH + gapY + staggerOffsetY(4), cellW, cellH, iconFood, null,
                "Hotbar Food & Presets",
                "Keep food on your hotbar for Auto-Eat. Start on Hyper-Realistic or Chill Survival in Humanizer.",
                SleekTheme.STATUS_AMBER, staggerAlpha(4, alpha));
    }

    private void drawLoadoutCard(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                 ItemStack icon1, ItemStack icon2, String title, String desc, int accent, float alpha) {
        if (alpha <= 0.02f) return;
        SleekTheme.drawGlassCard(g, x, y, w, h, 0.2f, alpha);
        int iconAreaW = icon2 != null ? 42 : 24;
        SleekTheme.fillRounded(g, x + 8, y + 8, iconAreaW, 22, 4, SleekTheme.withAlpha(SleekTheme.CONTROL_BG, alpha));
        SleekTheme.drawBorder(g, x + 8, y + 8, iconAreaW, 22, SleekTheme.withAlpha(accent, alpha * 0.5f));
        g.item(icon1, x + 12, y + 11);
        if (icon2 != null) {
            g.item(icon2, x + 30, y + 11);
        }

        int tx = x + 14 + iconAreaW;
        g.text(this.font, SleekTheme.trimText(this.font, title, (x + w - 8) - tx),
                tx, y + 15, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);

        SleekTheme.drawWrappedText(g, this.font, desc, x + 10, y + 36, w - 20, 10,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha));
    }

    // ---------------- Slide 4: Lunar Client FPS Guide ----------------

    private void drawLunarSlide(GuiGraphicsExtractor g, int x, int y, int w, int h, float alpha) {
        // Highlighted top banner
        float a0 = staggerAlpha(0, alpha);
        int bannerY = y + staggerOffsetY(0);
        int bannerH = 44;
        SleekTheme.fillRoundedVerticalGradient(g, x, bannerY, w, bannerH, 6,
                SleekTheme.withAlpha(0x30FBBF24, a0), SleekTheme.withAlpha(0x16FBBF24, a0));
        SleekTheme.drawBorder(g, x, bannerY, w, bannerH, SleekTheme.withAlpha(0xAAFBBD24, a0));

        SleekTheme.fillRounded(g, x + 10, bannerY + 9, 26, 26, 5, SleekTheme.withAlpha(SleekTheme.CONTROL_BG, a0));
        g.item(iconClock, x + 15, bannerY + 14);

        g.text(this.font, "Lunar Client FPS Settings", x + 44, bannerY + 9,
                SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, a0), false);
        String badgeLabel = lunarDetected ? "LUNAR DETECTED" : "IF USING LUNAR";
        int badgeBg = lunarDetected ? 0x3834D399 : 0x34FBBF24;
        int badgeTxt = lunarDetected ? SleekTheme.STATUS_GREEN : SleekTheme.STATUS_AMBER;
        SleekTheme.drawBadge(g, this.font, badgeLabel, x + w - this.font.width(badgeLabel) - 20, bannerY + 7,
                SleekTheme.withAlpha(badgeBg, a0), SleekTheme.withAlpha(badgeTxt, a0));

        g.text(this.font, SleekTheme.trimText(this.font,
                        "Prevents AFK FPS drops from stuttering Sleek's camera & block timing.", w - 54),
                x + 44, bannerY + 23, SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, a0), false);

        // Setting Row 1: Turn ON Limit FPS when Unfocused (switch to Minimised)
        int rowH = 46;
        int row1BaseY = y + bannerH + 9;
        drawLunarSettingCard(g, x, row1BaseY + staggerOffsetY(1), w, rowH, true,
                "Limit FPS when Unfocused  ->  ON (Minimised)",
                "Turn ON 'Limit FPS when Unfocused' and switch it to 'Limit FPS when Minimised' so FPS stays full while building.",
                staggerAlpha(1, alpha));

        // Setting Row 2: Turn OFF Limit FPS when AFK
        int row2BaseY = row1BaseY + rowH + 8;
        drawLunarSettingCard(g, x, row2BaseY + staggerOffsetY(2), w, rowH, false,
                "Limit FPS when AFK  ->  OFF",
                "Turn OFF 'Limit FPS when AFK'—otherwise Lunar throttles your game while Sleek builds hands-free.",
                staggerAlpha(2, alpha));

        // Path hint footer
        float a3 = staggerAlpha(3, alpha);
        int hintY = row2BaseY + rowH + 8 + staggerOffsetY(3);
        if (hintY + 24 <= y + h + 8) {
            SleekTheme.fillRounded(g, x, hintY, w, 24, 5, SleekTheme.withAlpha(SleekTheme.SURFACE_INSET, a3));
            SleekTheme.drawBorder(g, x, hintY, w, 24, SleekTheme.withAlpha(SleekTheme.BORDER_SUBTLE, a3));
            String pathHint = "Path: Lunar Menu (RSHIFT)  ->  Settings  ->  Performance  ->  FPS Limiter";
            g.text(this.font, SleekTheme.trimText(this.font, pathHint, w - 16),
                    x + 9, hintY + 8, SleekTheme.withAlpha(SleekTheme.ACCENT_CYAN, a3), false);
        }
    }

    private void drawLunarSettingCard(GuiGraphicsExtractor g, int x, int y, int w, int h, boolean turnOn,
                                      String title, String desc, float alpha) {
        if (alpha <= 0.02f) return;
        int accent = turnOn ? SleekTheme.STATUS_GREEN : SleekTheme.STATUS_RED;
        SleekTheme.drawGlassCard(g, x, y, w, h, 0.2f, alpha);
        SleekTheme.fillRounded(g, x + 2, y + 7, 2, h - 14, 1, SleekTheme.withAlpha(accent, alpha));

        String tag = turnOn ? "TURN ON" : "TURN OFF";
        SleekTheme.drawBadge(g, this.font, tag, x + 10, y + 7,
                SleekTheme.setAlpha(accent, Math.round(48f * alpha)), SleekTheme.withAlpha(accent, alpha));
        int tx = x + 16 + this.font.width(tag) + 10;
        g.text(this.font, SleekTheme.trimText(this.font, title, (x + w - 48) - tx),
                tx, y + 10, SleekTheme.withAlpha(SleekTheme.TEXT_PRIMARY, alpha), false);

        // Visual toggle indicator pill on right
        SleekTheme.drawTogglePill(g, x + w - 38, y + 8, turnOn, turnOn ? 1f : 0f, 0f, alpha);

        SleekTheme.drawWrappedText(g, this.font, desc, x + 10, y + 23, w - 20, 10,
                SleekTheme.withAlpha(SleekTheme.TEXT_SECONDARY, alpha));
    }

    // ---------------- Footer & Buttons ----------------

    private void drawFooter(GuiGraphicsExtractor g, int x, int y, int w, int mouseX, int mouseY, float dt, float alpha) {
        // Animated expanding stepper dots
        int dotX = x;
        int dotY = y + 7;
        for (int i = 0; i < TOTAL_SLIDES; i++) {
            boolean active = i == currentSlide;
            float targetW = active ? 20f : 6f;
            dotWidths[i] = SleekTheme.approach(dotWidths[i], targetW, 13f, dt);
            int dw = Math.max(5, Math.round(dotWidths[i]));
            boolean dotHover = SleekTheme.isHovered(mouseX, mouseY, dotX - 2, dotY - 4, dw + 4, 14);
            int dotCol = active
                    ? SleekTheme.ACCENT_CYAN
                    : (dotHover ? SleekTheme.TEXT_SECONDARY : SleekTheme.CONTROL_BG);
            SleekTheme.fillRounded(g, dotX, dotY, dw, 5, 2, SleekTheme.withAlpha(dotCol, alpha));
            int slideIdx = i;
            clickZones.add(new ClickZone("dot:" + slideIdx, dotX - 2, dotY - 4, dw + 4, 14, () -> goToSlide(slideIdx)));
            dotX += dw + 6;
        }

        // Right navigation buttons
        int btnH = 20;
        if (currentSlide < TOTAL_SLIDES - 1) {
            int nextW = 78;
            int nextX = x + w - nextW;
            drawButton(g, "intro_next", nextX, y, nextW, btnH, "Next  >", true, mouseX, mouseY, dt, alpha,
                    () -> goToSlide(currentSlide + 1));
            if (currentSlide > 0) {
                int backW = 60;
                drawButton(g, "intro_back", nextX - backW - 6, y, backW, btnH, "< Back", false, mouseX, mouseY, dt, alpha,
                        () -> goToSlide(currentSlide - 1));
            }
        } else {
            boolean replaying = this.parent instanceof SleekDashboardScreen;
            int openW = replaying ? 98 : 108;
            int playW = 84;
            int backW = 58;
            int openX = x + w - openW;
            int playX = openX - playW - 6;
            int backX = replaying ? (openX - backW - 6) : (playX - backW - 6);

            drawButton(g, "intro_open_dash", openX, y, openW, btnH, replaying ? "Back to Menu" : "Finish & Open", true, mouseX, mouseY, dt, alpha,
                    () -> {
                        SleekTheme.playClickSound(this.minecraft, 1.15f);
                        openDashboardAndFinish();
                    });
            if (!replaying) {
                drawButton(g, "intro_play", playX, y, playW, btnH, "Start Playing", false, mouseX, mouseY, dt, alpha,
                        () -> {
                            SleekTheme.playClickSound(this.minecraft, 1.0f);
                            onClose();
                        });
            }
            drawButton(g, "intro_back", backX, y, backW, btnH, "< Back", false, mouseX, mouseY, dt, alpha,
                    () -> goToSlide(currentSlide - 1));
        }
    }

    private void drawButton(GuiGraphicsExtractor g, String id, int x, int y, int w, int h, String label,
                            boolean accent, int mouseX, int mouseY, float dt, float alpha, Runnable onClick) {
        boolean hovered = SleekTheme.isHovered(mouseX, mouseY, x, y, w, h);
        float hp = SleekTheme.approach(hoverAnim.getOrDefault(id, 0f), hovered ? 1f : 0f, 16f, dt);
        hoverAnim.put(id, hp);

        int bg = accent
                ? SleekTheme.lerpColor(0x3038BDF8, 0x5238BDF8, hp)
                : SleekTheme.lerpColor(SleekTheme.CARD_BG, SleekTheme.CARD_HOVER, hp);
        int border = accent
                ? SleekTheme.lerpColor(SleekTheme.ACCENT_CYAN, 0xFF7DD3FC, hp)
                : SleekTheme.lerpColor(SleekTheme.BORDER_SUBTLE, SleekTheme.BORDER_ACCENT, hp);

        SleekTheme.fillRounded(g, x, y, w, h, 5, SleekTheme.withAlpha(bg, alpha));
        SleekTheme.drawBorder(g, x, y, w, h, SleekTheme.withAlpha(border, alpha));
        SleekTheme.drawSpotlightBorder(g, x, y, w, h, mouseX, mouseY, SleekTheme.ACCENT_CYAN, alpha);

        int textCol = accent ? SleekTheme.ACCENT_CYAN : SleekTheme.lerpColor(SleekTheme.TEXT_SECONDARY, SleekTheme.TEXT_PRIMARY, hp);
        g.text(this.font, label, x + (w - this.font.width(label)) / 2, y + (h - 7) / 2,
                SleekTheme.withAlpha(textCol, alpha), false);

        clickZones.add(new ClickZone("btn:" + id, x, y, w, h, onClick));
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            for (ClickZone zone : clickZones) {
                if (SleekTheme.isHovered(event.x(), event.y(), zone.x(), zone.y(), zone.w(), zone.h())) {
                    zone.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }
}
