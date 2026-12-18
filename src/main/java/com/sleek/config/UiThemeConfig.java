package com.sleek.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deep UI Theme Studio configuration with 12 distinct built-in presets and independent
 * per-preset saved customization. Editing colors or style settings while on a preset saves
 * directly to that preset's slot so switching away and back always restores your exact tweaks.
 */
public final class UiThemeConfig {
    public static final String DEFAULT_PRESET_ID = "copper_workshop";

    public static final int CORNER_SHARP = 0;
    public static final int CORNER_SLEEK = 1;
    public static final int CORNER_PILL  = 2;

    public static final int PATTERN_DOTS       = 0;
    public static final int PATTERN_CROSSHAIRS = 1;
    public static final int PATTERN_CAD_LINES  = 2;
    public static final int PATTERN_CLEAN      = 3;

    public static final class UiThemeProfile {
        // 7 customizable RGB hex colors (0x00RRGGBB) — defaults match Copper Workshop
        public int primaryAccent   = 0xEA7B46;
        public int secondaryAccent = 0x38B2AC;
        public int statusAccent    = 0x4FD1C5;
        public int windowBg        = 0x140E0C;
        public int sidebarBg       = 0x1B1310;
        public int borderColor     = 0xFBD38D;
        public int textColor       = 0xFFF7ED;

        // Visual surface & animation settings
        public float windowOpacity     = 0.95f; // 0.55 .. 1.00
        public float cardContrast      = 1.04f; // 0.35 .. 1.40
        public int cornerStyle         = CORNER_SHARP;
        public int backdropPattern     = PATTERN_CAD_LINES;
        public float gridIntensity     = 0.58f; // 0.00 .. 1.00
        public float spotlightStrength = 0.88f; // 0.00 .. 1.00
        public float shimmerSpeed      = 0.85f; // 0.00 .. 2.00

        // Per-preset behavior & juice toggles
        public boolean unifyTabAccents  = true;  // true = full preset color cohesion (Copper Workshop default)
        public boolean themeHudOverride = true;  // true = apply preset colors to top HUD over Chameleon tinting
        public boolean liquidPhysics    = true;  // spring-stretch sidebar pill, squishy toggle knobs, elastic sliders
        public boolean clickRipples     = true;  // pixel-origin click ripple waves inside controls
        public boolean hoverSounds      = true;  // subtle light Minecraft click sound on hover

        public UiThemeProfile() {}

        public UiThemeProfile(int primaryAccent, int secondaryAccent, int statusAccent,
                              int windowBg, int sidebarBg, int borderColor, int textColor,
                              float windowOpacity, float cardContrast, int cornerStyle,
                              int backdropPattern, float gridIntensity, float spotlightStrength,
                              float shimmerSpeed, boolean unifyTabAccents, boolean themeHudOverride,
                              boolean liquidPhysics, boolean clickRipples, boolean hoverSounds) {
            this.primaryAccent = primaryAccent & 0x00FFFFFF;
            this.secondaryAccent = secondaryAccent & 0x00FFFFFF;
            this.statusAccent = statusAccent & 0x00FFFFFF;
            this.windowBg = windowBg & 0x00FFFFFF;
            this.sidebarBg = sidebarBg & 0x00FFFFFF;
            this.borderColor = borderColor & 0x00FFFFFF;
            this.textColor = textColor & 0x00FFFFFF;
            this.windowOpacity = windowOpacity;
            this.cardContrast = cardContrast;
            this.cornerStyle = cornerStyle;
            this.backdropPattern = backdropPattern;
            this.gridIntensity = gridIntensity;
            this.spotlightStrength = spotlightStrength;
            this.shimmerSpeed = shimmerSpeed;
            this.unifyTabAccents = unifyTabAccents;
            this.themeHudOverride = themeHudOverride;
            this.liquidPhysics = liquidPhysics;
            this.clickRipples = clickRipples;
            this.hoverSounds = hoverSounds;
        }

        public UiThemeProfile copy() {
            return new UiThemeProfile(
                    primaryAccent, secondaryAccent, statusAccent,
                    windowBg, sidebarBg, borderColor, textColor,
                    windowOpacity, cardContrast, cornerStyle,
                    backdropPattern, gridIntensity, spotlightStrength,
                    shimmerSpeed, unifyTabAccents, themeHudOverride,
                    liquidPhysics, clickRipples, hoverSounds
            );
        }

        public void clamp() {
            this.primaryAccent &= 0x00FFFFFF;
            this.secondaryAccent &= 0x00FFFFFF;
            this.statusAccent &= 0x00FFFFFF;
            this.windowBg &= 0x00FFFFFF;
            this.sidebarBg &= 0x00FFFFFF;
            this.borderColor &= 0x00FFFFFF;
            this.textColor &= 0x00FFFFFF;
            this.windowOpacity = Math.clamp(Float.isFinite(this.windowOpacity) ? this.windowOpacity : 0.94f, 0.55f, 1.00f);
            this.cardContrast = Math.clamp(Float.isFinite(this.cardContrast) ? this.cardContrast : 1.00f, 0.35f, 1.40f);
            this.cornerStyle = Math.clamp(this.cornerStyle, CORNER_SHARP, CORNER_PILL);
            this.backdropPattern = Math.clamp(this.backdropPattern, PATTERN_DOTS, PATTERN_CLEAN);
            this.gridIntensity = Math.clamp(Float.isFinite(this.gridIntensity) ? this.gridIntensity : 0.55f, 0.0f, 1.0f);
            this.spotlightStrength = Math.clamp(Float.isFinite(this.spotlightStrength) ? this.spotlightStrength : 0.90f, 0.0f, 1.0f);
            this.shimmerSpeed = Math.clamp(Float.isFinite(this.shimmerSpeed) ? this.shimmerSpeed : 1.00f, 0.0f, 2.0f);
        }

        public boolean matches(UiThemeProfile other) {
            if (other == null) return false;
            return primaryAccent == other.primaryAccent
                    && secondaryAccent == other.secondaryAccent
                    && statusAccent == other.statusAccent
                    && windowBg == other.windowBg
                    && sidebarBg == other.sidebarBg
                    && borderColor == other.borderColor
                    && textColor == other.textColor
                    && Math.abs(windowOpacity - other.windowOpacity) < 0.005f
                    && Math.abs(cardContrast - other.cardContrast) < 0.005f
                    && cornerStyle == other.cornerStyle
                    && backdropPattern == other.backdropPattern
                    && Math.abs(gridIntensity - other.gridIntensity) < 0.005f
                    && Math.abs(spotlightStrength - other.spotlightStrength) < 0.005f
                    && Math.abs(shimmerSpeed - other.shimmerSpeed) < 0.005f
                    && unifyTabAccents == other.unifyTabAccents
                    && themeHudOverride == other.themeHudOverride
                    && liquidPhysics == other.liquidPhysics
                    && clickRipples == other.clickRipples
                    && hoverSounds == other.hoverSounds;
        }
    }

    public record PresetDefinition(String id, String name, String tagline, UiThemeProfile factory) {}

    public static final List<PresetDefinition> PRESETS = List.of(
            // 1. Warm bronze & oxidized copper workshop CAD (new true default!)
            new PresetDefinition(
                    DEFAULT_PRESET_ID, "Copper Workshop", "Bronze & oxidized patina",
                    new UiThemeProfile(
                            0xEA7B46, 0x38B2AC, 0x4FD1C5,
                            0x140E0C, 0x1B1310, 0xFBD38D, 0xFFF7ED,
                            0.95f, 1.04f, CORNER_SHARP, PATTERN_CAD_LINES,
                            0.58f, 0.88f, 0.85f,
                            true, true, true, true, true)),

            // 2. Velvet violet + vivid amethyst crosshairs
            new PresetDefinition(
                    "midnight_amethyst", "Midnight Amethyst", "Velvet violet crosshairs",
                    new UiThemeProfile(
                            0xC084FC, 0xEC4899, 0x34D399,
                            0x100B1C, 0x150F24, 0xE9D5FF, 0xFAF5FF,
                            0.93f, 1.08f, CORNER_SLEEK, PATTERN_CROSSHAIRS,
                            0.65f, 1.00f, 1.15f,
                            true, true, true, true, true)),

            // 3. Sharp CAD terminal with phosphor emerald & blueprint grid lines
            new PresetDefinition(
                    "emerald_terminal", "Emerald Terminal", "Sharp phosphor CAD grid",
                    new UiThemeProfile(
                            0x10B981, 0x22D3EE, 0x4ADE80,
                            0x07120E, 0x091813, 0x6EE7B7, 0xECFDF5,
                            0.96f, 0.92f, CORNER_SHARP, PATTERN_CAD_LINES,
                            0.62f, 0.95f, 1.25f,
                            true, true, true, true, true)),

            // 4. Volcanic dark slate + fiery redstone ruby & ember gold
            new PresetDefinition(
                    "crimson_redstone", "Crimson Redstone", "Volcanic slate & ruby",
                    new UiThemeProfile(
                            0xF43F5E, 0xF97316, 0xFB7185,
                            0x140A0D, 0x1A0D12, 0xFECDD3, 0xFFF1F2,
                            0.94f, 1.05f, CORNER_SLEEK, PATTERN_CROSSHAIRS,
                            0.60f, 1.00f, 1.20f,
                            true, true, true, true, true)),

            // 5. Warm dark espresso obsidian + molten solar gold
            new PresetDefinition(
                    "solar_obsidian", "Solar Obsidian", "Espresso & molten gold",
                    new UiThemeProfile(
                            0xF59E0B, 0xEF4444, 0xFBBF24,
                            0x130F0A, 0x1A140D, 0xFDE68A, 0xFFFBEB,
                            0.95f, 1.05f, CORNER_SLEEK, PATTERN_DOTS,
                            0.55f, 0.92f, 0.95f,
                            true, true, true, true, true)),

            // 6. Airy frosted glacial slate-blue + soft pill curves
            new PresetDefinition(
                    "arctic_frost", "Arctic Frost", "Translucent ice & pills",
                    new UiThemeProfile(
                            0x7DD3FC, 0xE0F2FE, 0x5EEAD4,
                            0x0E1824, 0x132030, 0xBAE6FD, 0xF0F9FF,
                            0.82f, 1.15f, CORNER_PILL, PATTERN_DOTS,
                            0.50f, 1.00f, 0.85f,
                            true, true, true, true, true)),

            // 7. Pitch-black synthwave with neon magenta + electric cyan
            new PresetDefinition(
                    "cyber_neon", "Cyber Neon", "Synthwave magenta & cyan",
                    new UiThemeProfile(
                            0xFF2E97, 0x00F0FF, 0x39FF14,
                            0x07060F, 0x0B0917, 0xFF77C8, 0xFDF2F8,
                            0.96f, 1.12f, CORNER_SHARP, PATTERN_CAD_LINES,
                            0.72f, 1.00f, 1.55f,
                            true, true, true, true, true)),

            // 8. Soft deep plum glass + cherry blossom rose
            new PresetDefinition(
                    "sakura_glass", "Sakura Glass", "Plum velvet & blossom",
                    new UiThemeProfile(
                            0xF472B6, 0xFDA4AF, 0x86EFAC,
                            0x170E18, 0x1E1320, 0xFBCFE8, 0xFDF2F8,
                            0.88f, 1.10f, CORNER_PILL, PATTERN_DOTS,
                            0.52f, 0.95f, 0.90f,
                            true, true, true, true, true)),

            // 9. Deep ocean abyss + bioluminescent aqua
            new PresetDefinition(
                    "oceanic_abyss", "Oceanic Abyss", "Deep navy & aqua glow",
                    new UiThemeProfile(
                            0x14B8A6, 0x0EA5E9, 0x2DD4BF,
                            0x06121A, 0x081823, 0x99F6E4, 0xF0FDFA,
                            0.91f, 1.02f, CORNER_SLEEK, PATTERN_DOTS,
                            0.58f, 0.92f, 1.05f,
                            true, true, true, true, true)),

            // 10. Minimal carbon-black & silver monochrome
            new PresetDefinition(
                    "stealth_mono", "Stealth Mono", "Matte carbon & silver",
                    new UiThemeProfile(
                            0xE2E8F0, 0x94A3B8, 0xCBD5E1,
                            0x0A0A0C, 0x101014, 0xFFFFFF, 0xF8FAFC,
                            0.97f, 0.85f, CORNER_SHARP, PATTERN_CLEAN,
                            0.00f, 0.72f, 0.65f,
                            true, true, true, true, true)),

            // 11. Northern lights emerald + sky violet
            new PresetDefinition(
                    "aurora_borealis", "Aurora Borealis", "Polar teal & violet",
                    new UiThemeProfile(
                            0x2DD4BF, 0xA78BFA, 0x34D399,
                            0x081018, 0x0C1622, 0xA5F3FC, 0xECFEFF,
                            0.89f, 1.08f, CORNER_PILL, PATTERN_CROSSHAIRS,
                            0.60f, 1.00f, 1.30f,
                            true, true, true, true, true)),

            // 12. Classic obsidian glass & cyan (legacy ID kept for saved configs)
            new PresetDefinition(
                    "sleek_default", "Obsidian Cyan", "Obsidian glass & cyan",
                    new UiThemeProfile(
                            0x38BDF8, 0x6366F1, 0x34D399,
                            0x0B0F17, 0x0E131E, 0xFFFFFF, 0xF8FAFC,
                            0.94f, 1.00f, CORNER_SLEEK, PATTERN_DOTS,
                            0.55f, 0.90f, 1.00f,
                            false, false, true, true, true))
    );

    private static final Map<String, PresetDefinition> PRESET_BY_ID = new LinkedHashMap<>();

    static {
        for (PresetDefinition def : PRESETS) {
            PRESET_BY_ID.put(def.id(), def);
        }
    }

    private UiThemeConfig() {}

    public static PresetDefinition getPresetDefinition(String id) {
        if (id != null && PRESET_BY_ID.containsKey(id)) {
            return PRESET_BY_ID.get(id);
        }
        return PRESET_BY_ID.get(DEFAULT_PRESET_ID);
    }

    public static UiThemeProfile createFactoryProfile(String id) {
        return getPresetDefinition(id).factory().copy();
    }

    public static String cornerStyleLabel(int style) {
        return switch (style) {
            case CORNER_SHARP -> "Sharp CAD";
            case CORNER_PILL -> "Soft Pill";
            default -> "Sleek";
        };
    }

    public static String backdropPatternLabel(int pattern) {
        return switch (pattern) {
            case PATTERN_CROSSHAIRS -> "Crosshairs";
            case PATTERN_CAD_LINES -> "CAD Lines";
            case PATTERN_CLEAN -> "Clean";
            default -> "Dot Grid";
        };
    }
}
