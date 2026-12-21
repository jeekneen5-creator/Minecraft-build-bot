package com.sleek;

import com.sleek.human.HumanNavigator;
import com.sleek.survival.SurvivalSupplyManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import com.mojang.blaze3d.platform.InputConstants;
import com.sleek.blueprint.BlueprintLibrary;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.blueprint.MaterialTracker;
import com.sleek.config.SleekConfig;
import com.sleek.config.SleekSessionStore;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ProtocolTrace;
import com.sleek.conformance.RotationFreeze;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.conformance.StationaryGate;
import com.sleek.conformance.TranslationProbeGuard;
import com.sleek.human.AutoDigController;
import com.sleek.human.DigSessionRecorder;
import com.sleek.human.EnderPearlEscapeController;
import com.sleek.human.GuiCursorMotion;
import com.sleek.human.HumanLookController;
import com.sleek.human.HumanPlacer;
import com.sleek.human.HumanRhythmEngine;
import com.sleek.human.ManualInputGuard;
import com.sleek.human.WaterClutchController;
import com.sleek.human.XpBottleRepairController;
import com.sleek.ui.SleekDashboardScreen;
import com.sleek.ui.SleekHud;
import com.sleek.ui.SleekIntroScreen;
import com.sleek.ui.SleekRadialScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import com.sleek.human.ScaffoldController;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SleekClient implements ClientModInitializer {
    public static final String MOD_ID = "sleek";
    public static final Logger LOGGER = LoggerFactory.getLogger("SleekClient");

    private static KeyMapping openMenuKey;
    private static KeyMapping panicStopKey;
    private static KeyMapping radialMenuKey;
    private static boolean paused = false;
    private static ResourceKey<Level> lastDimension = null;
    private static String activeWorldKey = null;
    private static int introDelayTicks = -1;
    private static boolean introShownThisSession = false;

    @Override
    public void onInitializeClient() {
        SleekConfig.load();
        SleekSessionStore.load();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if (activeWorldKey != null && client.level != null) {
                SleekSessionStore.saveCurrentWorld();
                SleekSessionStore.flushSync();
            }
            HumanPlacer.stop();
            AutoDigController.stop();
            DigSessionRecorder.stopAndResetOnWorldLeave(client);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (activeWorldKey != null) {
                SleekSessionStore.saveCurrentWorld();
            }
            HumanPlacer.stop();
            AutoDigController.stop();
            DigSessionRecorder.stopAndResetOnWorldLeave(client);
            WaterClutchController.stop(client);
            WaterClutchController.clearBlacklists();
            EnderPearlEscapeController.resetAll(client);
            XpBottleRepairController.reset(client);
            XpBottleRepairController.clearHistory();
            HumanNavigator.clearFailedGoalMemory();
            HumanLookController.resetAll();
            GuiCursorMotion.reset();
            ManualInputGuard.reset();
            RotationFreeze.reset();
            StationaryGate.reset();
            StaffSafetyGuard.reset();
            ProtocolTrace.resetSession();
            if (client.options != null) {
                client.options.keyUse.setDown(false);
            }
            BlueprintManager.clearPlacement(false);
            MaterialTracker.invalidateCache();
            ScaffoldController.clearPlacedHistory();
            SurvivalSupplyManager.clearAllDimensions();
            SurvivalSupplyManager.resetSessionPersonality();
            HumanRhythmEngine.resetSessionPersonality();
            paused = false;
            lastDimension = null;
            activeWorldKey = null;
            introDelayTicks = -1;
            SleekHud.resetAnimation();
        });
        BlueprintLibrary.refresh();

        // Register Keybinds
        KeyMapping.Category sleekCategory = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(MOD_ID, "main")
        );

        openMenuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.sleek.open_menu",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_RSHIFT,
                sleekCategory
        ));

        panicStopKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.sleek.panic_stop",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_P,
                sleekCategory
        ));

        radialMenuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.sleek.radial_menu",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_G,
                sleekCategory
        ));

        // Register minimal corner HUD
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.HOTBAR,
                Identifier.fromNamespaceAndPath(MOD_ID, "hud"),
                SleekHud::extract
        );

        // Per-frame smooth mouse gliding (camera + container GUI cursor) at full monitor FPS
        LevelRenderEvents.START_MAIN.register(context -> {
            Minecraft mcInst = net.minecraft.client.Minecraft.getInstance();
            HumanLookController.onRenderFrame(mcInst);
            GuiCursorMotion.onRenderFrame(mcInst);
            DigSessionRecorder.onRenderFrame(mcInst);
        });

        // Register native 26.3 3D Blueprint Gizmos preview
        LevelRenderEvents.BEFORE_GIZMOS.register(context -> BlueprintManager.emitGizmos());

        // Main client tick loop — runs in START_CLIENT_TICK (BEFORE gameMode.tick, pick, level.tickEntities,
        // and LocalPlayer.sendChanges) so all clicks, rotations, hotbar swaps, and key presses match vanilla
        // Minecraft's exact client packet order with zero Post/BadPackets anomalies!
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            TranslationProbeGuard.resetOnTick();
            ProtocolTrace.tickClock();
            ClickArbiter.beginTick(ProtocolTrace.getTick());
            RotationFreeze.beginTick(client.player);

            if (client.player != null && !client.isPaused()) {
                boolean flushed = HumanLookController.flushPendingFrameStep(client.player);
                HumanLookController.applyDeferredClickRecoil(client.player);
                if ((flushed || HumanPlacer.isSessionActive() || AutoDigController.isSessionActive()
                        || XpBottleRepairController.isActive()
                        || EnderPearlEscapeController.isBusy()) && client.level != null) {
                    refreshCrosshairHitResult(client);
                }
                StationaryGate.tick(client.player);
                HumanNavigator.tickClock();
                SurvivalSupplyManager.tickClock();
                EnderPearlEscapeController.tickClock();
                XpBottleRepairController.tickClock();
            } else {
                StationaryGate.reset();
            }
            // Safety guard: immediately halt building if the player switches dimensions (e.g. Nether portal)
            if (client.level != null) {
                if (client.player != null) {
                    String worldKey = SleekSessionStore.getWorldKey(client);
                    if (worldKey != null && !worldKey.equals(activeWorldKey)) {
                        activeWorldKey = worldKey;
                        SleekSessionStore.onWorldJoined(client);
                    }
                }
                ResourceKey<Level> dim = client.level.dimension();
                if (lastDimension != null && !lastDimension.equals(dim)) {
                    if (activeWorldKey != null) {
                        SleekSessionStore.saveCurrentWorld();
                    }
                    HumanLookController.resetAll();
                    GuiCursorMotion.reset();
                    ManualInputGuard.suppressMouseCheckMs(1200L);
                    HumanNavigator.clearFailedGoalMemory();
                    RotationFreeze.reset();
                    StationaryGate.reset();
                    StaffSafetyGuard.reset();
                    ScaffoldController.clearPlacedHistory();
                    WaterClutchController.stop(client);
                    WaterClutchController.clearBlacklists();
                    EnderPearlEscapeController.resetAll(client);
                    SurvivalSupplyManager.stop(client);
                    XpBottleRepairController.reset(client);
                    MaterialTracker.invalidateCache();
                    boolean wasActive = HumanPlacer.isSessionActive() || AutoDigController.isSessionActive();
                    DigSessionRecorder.stopAndResetOnWorldLeave(client);
                    if (wasActive) {
                        HumanPlacer.stop();
                        AutoDigController.stop();
                        paused = false;
                        if (client.player != null) {
                            client.gui.hud.setOverlayMessage(
                                    Component.literal("§e[Sleek] Stopped (dimension changed)"),
                                    false
                            );
                        }
                    }
                    if (!BlueprintManager.hasAnyPlacement()
                            && SleekSessionStore.hasSavedBlueprint(client)
                            && SleekSessionStore.isSavedBlueprintInCurrentDimension(client)) {
                        SleekSessionStore.onWorldJoined(client);
                    }
                }
                if (client.player != null && !client.isPaused()
                        && !introShownThisSession && !SleekConfig.get().hasSeenIntro) {
                    if (client.gui.screen() instanceof SleekIntroScreen) {
                        introShownThisSession = true;
                        introDelayTicks = -1;
                    } else if (client.gui.screen() == null) {
                        if (introDelayTicks < 0) {
                            introDelayTicks = 28;
                        } else if (--introDelayTicks == 0) {
                            introShownThisSession = true;
                            introDelayTicks = -1;
                            client.gui.setScreen(new SleekIntroScreen(null));
                        }
                    }
                }
                lastDimension = dim;
            } else {
                lastDimension = null;
                activeWorldKey = null;
                introDelayTicks = -1;
            }

            while (openMenuKey.consumeClick()) {
                if (client.gui.screen() instanceof SleekDashboardScreen) {
                    client.gui.setScreen(null);
                } else if (client.gui.screen() instanceof SleekIntroScreen) {
                    SleekConfig cfg = SleekConfig.get();
                    if (!cfg.hasSeenIntro) {
                        cfg.hasSeenIntro = true;
                        SleekConfig.save();
                    }
                    client.gui.setScreen(new SleekDashboardScreen(null));
                } else {
                    client.gui.setScreen(new SleekDashboardScreen(client.gui.screen()));
                }
            }

            while (panicStopKey.consumeClick()) {
                boolean activeSession = HumanPlacer.isSessionActive() || AutoDigController.isSessionActive();
                if (!activeSession && !paused) {
                    HumanNavigator.stop(client);
                    continue;
                }
                paused = !paused;
                if (paused) {
                    HumanNavigator.stop(client);
                    GuiCursorMotion.reset();
                } else {
                    StaffSafetyGuard.clearPendingAlerts();
                    ManualInputGuard.suppressMouseCheckMs(400L);
                }
                if (client.player != null) {
                    String role = AutoDigController.isSessionActive() ? "Digger" : "Builder";
                    client.gui.hud.setOverlayMessage(
                            Component.literal(paused ? "§e[Sleek] " + role + " Paused" : "§b[Sleek] " + role + " Resumed"),
                            false
                    );
                }
            }

            while (radialMenuKey.consumeClick()) {
                if (client.player != null && !client.isPaused()) {
                    if (client.gui.screen() instanceof SleekRadialScreen) {
                        client.gui.setScreen(null);
                    } else if (client.gui.screen() == null) {
                        client.gui.setScreen(new SleekRadialScreen(radialMenuKey));
                    }
                }
            }

            BlueprintManager.tickStats();
            HumanPlacer.tick(client);
            AutoDigController.tick(client);
            DigSessionRecorder.tick(client);
        });

        debugLog("Initialized client modules (native A* pathfinder ready)");
    }

    private static void refreshCrosshairHitResult(Minecraft client) {
        if (client.player == null || client.level == null) return;
        double blockRange = client.player.blockInteractionRange();
        double entityRange = client.player.entityInteractionRange();
        double maxRange = Math.max(blockRange, entityRange);
        HitResult blockHit = client.player.pick(maxRange, 1.0F, false);
        Vec3 eye = client.player.getEyePosition(1.0F);
        double bestDistSq = blockHit.getType() != HitResult.Type.MISS
                ? blockHit.getLocation().distanceToSqr(eye)
                : entityRange * entityRange;
        Vec3 view = client.player.getViewVector(1.0F);
        Vec3 end = eye.add(view.scale(maxRange));
        AABB box = client.player.getBoundingBox().expandTowards(view.scale(maxRange)).inflate(1.0);
        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                client.player, eye, end, box, e -> !e.isSpectator() && e.isPickable(), bestDistSq);
        if (entityHit != null && entityHit.getLocation().distanceToSqr(eye) <= entityRange * entityRange) {
            client.hitResult = entityHit;
            client.crosshairPickEntity = entityHit.getEntity();
        } else {
            client.hitResult = (blockHit.getType() == HitResult.Type.MISS
                    || blockHit.getLocation().distanceToSqr(eye) <= blockRange * blockRange)
                    ? blockHit
                    : client.player.pick(blockRange, 1.0F, false);
            client.crosshairPickEntity = null;
        }
    }

    public static void debugLog(String message, Object... args) {
        if (SleekConfig.get().debugLogs) {
            LOGGER.info(message, args);
        }
    }

    public static boolean isPaused() {
        return paused;
    }

    public static void setPaused(boolean value) {
        paused = value;
    }
}