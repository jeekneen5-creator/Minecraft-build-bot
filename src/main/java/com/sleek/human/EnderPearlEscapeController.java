package com.sleek.human;

import com.sleek.SleekClient;
import com.sleek.blueprint.BlueprintManager;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.StaffSafetyGuard;
import com.sleek.conformance.StationaryGate;
import com.sleek.survival.SurvivalSupplyManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 100% legit, physics-simulated Ender Pearl last-resort unstuck escape controller.
 *
 * Only triggers when the bot is genuinely trapped with NO walkable path, NO scaffolding climb/descent,
 * and NO safe water/drop descent out of its pocket.
 *
 * Flow:
 * 1. Verifies inventory Ender Pearls, safe health margin (>= minHealth + 5.5 HP for the 2.5-heart pearl hit),
 *    and vanilla pearl cooldown. Pulls pearls from main bag to hotbar via SurvivalSupplyManager if needed.
 * 2. Simulates exact vanilla ThrownEnderpearl ballistics (speed 1.5, drag 0.99/0.80, gravity -0.03)
 *    across candidate launch spots in the trapped pocket, validating both landing safety (solid dry floor,
 *    no suffocation, no lava/hazards, no cliff drop) AND angular clearance margin (±2°).
 * 3. Smoothly walks to the launch spot (if needed), selects pearls via HumanHotbarController,
 *    curves gaze via HumanLookController, waits for StationaryGate, and throws using vanilla keyUse.
 * 4. Coordinates with StaffSafetyGuard and damage/position guards so the bot's own pearl teleport and
 *    single 5 HP landing scrape never false-pause the builder or digger.
 */
public final class EnderPearlEscapeController {
    private static final Random RNG = HumanRhythmEngine.getRng();
    private static final double PEARL_SPEED = 1.5;
    private static final double PEARL_GRAVITY = 0.03;
    private static final double PEARL_AIR_DRAG = 0.99;
    private static final double PEARL_WATER_DRAG = 0.80;
    private static final int MAX_SIM_TICKS = 75;
    private static final long PLANNER_BUDGET_NANOS = 4_500_000L;

    private static final float[] SWEEP_PITCHES = {
            -56f, -44f, -33f, -22f, -12f, -3f, 8f, 20f, 34f
    };

    public enum Phase {
        IDLE,
        WALK_TO_LAUNCH,
        SELECT_AND_AIM,
        THROW_PEARL,
        WAIT_TELEPORT,
        FINISH_SETTLE
    }

    private record PearlImpact(
            BlockPos landFeet,
            Vec3 hitLoc,
            Direction hitFace,
            int flightTicks,
            double travelDist
    ) {}

    private record EscapePlan(
            BlockPos launchSpot,
            BlockPos landFeet,
            float yawDeg,
            float pitchDeg,
            double score
    ) {}

    private static Phase phase = Phase.IDLE;
    private static BlockPos launchSpot = null;
    private static BlockPos plannedLanding = null;
    private static float plannedYaw = 0f;
    private static float plannedPitch = 0f;
    private static int pearlSlot = -1;
    private static int previousSlot = -1;
    private static int phaseTicks = 0;
    private static int actionCooldown = 0;
    private static int finishTicks = 0;
    private static float settleLookYaw = 0f;
    private static float settleLookPitch = 8f;
    private static Vec3 launchPosition = null;
    private static int pearlsBeforeThrow = 0;
    private static boolean teleportConfirmed = false;

    private static long localTick = 0L;
    private static long nextAllowedEscapeTick = -1000L;
    private static volatile long expectedPearlEffectUntilMs = 0L;
    private static volatile boolean pearlSelfDamageConsumed = false;

    private static final Map<BlockPos, Long> badLaunchUntilTick = new HashMap<>();

    private EnderPearlEscapeController() {}

    public static void tickClock() {
        localTick++;
    }

    public static boolean isBusy() {
        return phase != Phase.IDLE;
    }

    public static String getStatusText() {
        return switch (phase) {
            case WALK_TO_LAUNCH -> "PEARL POSITIONING";
            case SELECT_AND_AIM, THROW_PEARL -> "PEARL ESCAPE";
            case WAIT_TELEPORT -> "PEARL IN FLIGHT";
            case FINISH_SETTLE -> "PEARL LANDED";
            case IDLE -> "IDLE";
        };
    }

    /**
     * True while our own thrown pearl is in flight or within the brief post-teleport landing window,
     * so local teleport-jump guards do not mistake our own pearl teleport for a server staff teleport.
     */
    public static boolean isExpectedPearlWindowActive() {
        return phase == Phase.WAIT_TELEPORT
                || phase == Phase.FINISH_SETTLE
                || System.currentTimeMillis() <= expectedPearlEffectUntilMs;
    }

    /**
     * Consumes the single expected non-attacker 5 HP (<= 5.5f) pearl impact scrape during our pearl window.
     * Never suppresses mob/player attacks or drops below the user's configured minimum health.
     */
    public static boolean tryConsumeExpectedPearlDamage(float lostHp, float currentHp, boolean hasAttacker) {
        if (hasAttacker || pearlSelfDamageConsumed || !isExpectedPearlWindowActive()) {
            return false;
        }
        SleekConfig cfg = SleekConfig.get();
        if (lostHp > 5.75f || currentHp < cfg.minHealthHearts * 2.0f) {
            return false;
        }
        pearlSelfDamageConsumed = true;
        return true;
    }

    public static void clearBlacklists() {
        badLaunchUntilTick.clear();
    }

    public static void stop(Minecraft mc) {
        if (mc != null && mc.options != null && phase != Phase.IDLE) {
            mc.options.keyShift.setDown(false);
        }
        phase = Phase.IDLE;
        launchSpot = null;
        plannedLanding = null;
        pearlSlot = -1;
        previousSlot = -1;
        phaseTicks = 0;
        actionCooldown = 0;
        finishTicks = 0;
        launchPosition = null;
        pearlsBeforeThrow = 0;
        teleportConfirmed = false;
        if (mc != null) {
            HumanNavigator.stop(mc);
        }
        HumanLookController.clear();
    }

    public static void resetAll(Minecraft mc) {
        stop(mc);
        badLaunchUntilTick.clear();
        expectedPearlEffectUntilMs = 0L;
        pearlSelfDamageConsumed = false;
        nextAllowedEscapeTick = -1000L;
    }

    /**
     * Attempts to plan a last-resort Ender Pearl escape when the player is stuck with no walkable,
     * scaffolding, or water-descent route out.
     *
     * @param focusPos optional target/goal block we ultimately want to get closer to (blueprint/dig/chest)
     * @return {@code true} if a pearl escape (or bag swap to fetch pearls) was initiated
     */
    public static boolean tryPlanEscape(Minecraft mc, LocalPlayer player, ClientLevel level,
                                        Set<BlockPos> playerReachable, boolean reachableComplete,
                                        BlockPos focusPos) {
        if (phase != Phase.IDLE || mc == null || player == null || level == null || mc.gameMode == null) {
            return false;
        }
        SleekConfig cfg = SleekConfig.get();
        if (!cfg.enderPearlEscape) return false;
        if (localTick < nextAllowedEscapeTick) return false;
        if (!player.onGround() && !player.isInWater()) return false;

        // Protect main account health: pearl impact deals 5 HP (2.5 hearts) in survival
        boolean creative = player.getAbilities().invulnerable;
        if (!creative && player.getHealth() < cfg.minHealthHearts * 2.0f + 5.5f) {
            return false;
        }

        Inventory inv = player.getInventory();
        if (!SurvivalSupplyManager.hasItemInInventory(inv, Items.ENDER_PEARL)) {
            return false;
        }

        int hotbarSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.ENDER_PEARL);
        if (hotbarSlot >= 0) {
            ItemStack hotbarPearl = inv.getItem(hotbarSlot);
            if (player.getCooldowns().isOnCooldown(hotbarPearl)) {
                return false;
            }
        }

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        Set<BlockPos> pocket;
        boolean pocketComplete;
        if (playerReachable != null && !playerReachable.isEmpty() && reachableComplete && playerReachable.size() <= 240) {
            pocket = playerReachable;
            pocketComplete = true;
        } else {
            pocket = HumanNavigator.floodWalkableArea(level, startFeet, 220);
            pocketComplete = !HumanNavigator.didLastFloodTimeOut() && pocket.size() < 220;
            if (pocket.isEmpty()) {
                pocket = Set.of(startFeet);
                pocketComplete = true;
            }
        }

        // Choose a meaningful focus direction (explicit target -> blueprint origin -> nearest tagged chest)
        Vec3 goalFocus = resolveGoalFocus(player, focusPos);
        List<BlockPos> launchCandidates = selectLaunchSpots(level, startFeet, pocket, goalFocus);
        if (launchCandidates.isEmpty()) return false;

        int floodLimit = Math.min(240, Math.max(85, pocket.size() + 24));
        long budgetEnd = System.nanoTime() + PLANNER_BUDGET_NANOS;

        Set<BlockPos> knownSmallAreas = new HashSet<>();
        Set<BlockPos> knownBroadAreas = new HashSet<>();
        EscapePlan best = null;

        for (BlockPos candidateLaunch : launchCandidates) {
            if (System.nanoTime() > budgetEnd && best != null) break;
            if (isBadLaunch(candidateLaunch)) continue;

            // Spawn origin matching vanilla ThrowableProjectile (eyeY - 0.1)
            double eyeHeight = player.getEyePosition().y - player.getY();
            Vec3 spawnPos = new Vec3(
                    candidateLaunch.getX() + 0.5,
                    candidateLaunch.getY() + eyeHeight - 0.1,
                    candidateLaunch.getZ() + 0.5
            );
            double walkPenalty = candidateLaunch.equals(startFeet)
                    ? 0.0
                    : Math.sqrt(startFeet.distSqr(candidateLaunch)) * 0.65;

            // Build prioritized yaw list (biased toward goalFocus first, then full 360° in 22.5° steps)
            float baseYaw = goalFocus != null
                    ? (float) (Math.toDegrees(Math.atan2(goalFocus.z - spawnPos.z, goalFocus.x - spawnPos.x)) - 90.0)
                    : player.getYRot();

            for (int sector = 0; sector < 16; sector++) {
                if (System.nanoTime() > budgetEnd && best != null) break;
                // Interleave left/right around baseYaw so goal-facing directions are tested first
                int signedStep = (sector == 0) ? 0 : ((sector % 2 == 1) ? ((sector + 1) / 2) : -(sector / 2));
                float yaw = Mth.wrapDegrees(baseYaw + signedStep * 22.5f);

                for (float pitch : SWEEP_PITCHES) {
                    PearlImpact impact = simulatePearlThrow(level, player, spawnPos, yaw, pitch);
                    if (impact == null) continue;

                    BlockPos landFeet = impact.landFeet();
                    if (pocket.contains(landFeet) || knownSmallAreas.contains(landFeet)) continue;
                    if (playerReachable != null && playerReachable.contains(landFeet)) continue;

                    // Verify landing opens into genuinely broader or goal-reaching terrain disconnected from our trap
                    boolean isBroad = knownBroadAreas.contains(landFeet);
                    int areaSize = isBroad ? floodLimit : 0;
                    if (!isBroad) {
                        Set<BlockPos> landArea = HumanNavigator.floodWalkableArea(level, landFeet, floodLimit);
                        if (landArea.contains(startFeet)) {
                            knownSmallAreas.addAll(landArea);
                            continue;
                        }
                        areaSize = landArea.size();
                        boolean largeEnough = pocketComplete
                                ? (areaSize >= Math.min(floodLimit, Math.max(24, pocket.size() + 10)))
                                : (areaSize >= 36);
                        boolean reachesGoal = goalFocus != null
                                && landFeet.distToCenterSqr(goalFocus.x, goalFocus.y, goalFocus.z)
                                < startFeet.distToCenterSqr(goalFocus.x, goalFocus.y, goalFocus.z) - 9.0;
                        if (!largeEnough && !reachesGoal) {
                            knownSmallAreas.addAll(landArea);
                            continue;
                        }
                        if (areaSize >= 36) {
                            knownBroadAreas.addAll(landArea);
                        }
                    }

                    // Clearance margin verification: confirm ±2.0° yaw/pitch perturbation ALSO lands safely!
                    if (!hasSafeClearanceMargin(level, player, spawnPos, yaw, pitch, pocket)) {
                        continue;
                    }

                    double score = scoreEscape(startFeet, landFeet, impact, areaSize, walkPenalty, goalFocus, pitch);
                    if (best == null || score > best.score()) {
                        best = new EscapePlan(candidateLaunch.immutable(), landFeet.immutable(), yaw, pitch, score);
                    }
                }
            }
        }

        if (best == null) {
            nextAllowedEscapeTick = localTick + 60L;
            return false;
        }

        // Pull Ender Pearls from main inventory to hotbar first if not yet on the hotbar
        if (hotbarSlot < 0) {
            return SurvivalSupplyManager.tryStartBagSwap(mc, Items.ENDER_PEARL);
        }

        HumanPlacer.releaseAttackKey(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();

        previousSlot = inv.getSelectedSlot();
        pearlSlot = hotbarSlot;
        launchSpot = best.launchSpot();
        plannedLanding = best.landFeet();
        plannedYaw = best.yawDeg();
        plannedPitch = best.pitchDeg();
        phaseTicks = 0;
        actionCooldown = HumanRhythmEngine.exGaussianTicks(2.4, 0.65, 0.9, 1, 5);
        finishTicks = 0;
        launchPosition = null;
        pearlsBeforeThrow = SurvivalSupplyManager.countItemInInventory(inv, Items.ENDER_PEARL);
        teleportConfirmed = false;
        pearlSelfDamageConsumed = false;
        badLaunchUntilTick.put(best.launchSpot(), localTick + 500L);

        SleekClient.debugLog("[Sleek] Planning Ender Pearl escape from {} -> {} (yaw={}, pitch={})",
                launchSpot.toShortString(), plannedLanding.toShortString(),
                String.format(java.util.Locale.US, "%.1f", plannedYaw),
                String.format(java.util.Locale.US, "%.1f", plannedPitch));

        if (!launchSpot.equals(startFeet)) {
            if (HumanNavigator.navigateTo(level, player, launchSpot)) {
                phase = Phase.WALK_TO_LAUNCH;
                return true;
            }
            // If walk to optimal spot fails, abort cleanly
            stop(mc);
            nextAllowedEscapeTick = localTick + 45L;
            return false;
        }

        phase = Phase.SELECT_AND_AIM;
        beginAimAtPlannedTrajectory(player);
        return true;
    }

    public static void tick(Minecraft mc) {
        if (phase == Phase.IDLE) return;
        if (mc == null || mc.player == null || mc.level == null || mc.gameMode == null) {
            stop(mc);
            return;
        }

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        Inventory inv = player.getInventory();
        phaseTicks++;

        if (actionCooldown > 0) {
            actionCooldown--;
        }

        switch (phase) {
            case WALK_TO_LAUNCH -> tickWalkToLaunch(mc, player, level);
            case SELECT_AND_AIM -> tickSelectAndAim(mc, player, inv);
            case THROW_PEARL -> tickThrowPearl(mc, player, level, inv);
            case WAIT_TELEPORT -> tickWaitTeleport(mc, player);
            case FINISH_SETTLE -> tickFinishSettle(mc, player, inv);
            case IDLE -> {}
        }
    }

    private static void tickWalkToLaunch(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (launchSpot == null || phaseTicks > 140) {
            stop(mc);
            return;
        }
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
        }
        double distSq = player.position().distanceToSqr(
                launchSpot.getX() + 0.5, launchSpot.getY(), launchSpot.getZ() + 0.5);
        if (distSq > 1.65 * 1.65) {
            badLaunchUntilTick.put(launchSpot, localTick + 400L);
            stop(mc);
            return;
        }

        // Re-verify trajectory from our actual live eye position before throwing
        Vec3 liveSpawn = player.getEyePosition().subtract(0.0, 0.1, 0.0);
        if (simulatePearlThrow(level, player, liveSpawn, plannedYaw, plannedPitch) == null) {
            stop(mc);
            return;
        }

        HumanNavigator.releaseAllKeys(mc);
        phase = Phase.SELECT_AND_AIM;
        phaseTicks = 0;
        actionCooldown = HumanRhythmEngine.exGaussianTicks(2.5, 0.7, 1.0, 1, 6);
        beginAimAtPlannedTrajectory(player);
    }

    private static void tickSelectAndAim(Minecraft mc, LocalPlayer player, Inventory inv) {
        HumanNavigator.releaseAllKeys(mc);
        if (phaseTicks > 65) {
            stop(mc);
            return;
        }

        int slot = SurvivalSupplyManager.findHotbarItem(inv, Items.ENDER_PEARL);
        if (slot < 0) {
            stop(mc);
            return;
        }
        pearlSlot = slot;

        if (inv.getSelectedSlot() != pearlSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, pearlSlot, false)) {
                HumanLookController.tick(player);
                return;
            }
            // Never swap hotbar slot and throw on the same tick
            actionCooldown = Math.max(actionCooldown, HumanRhythmEngine.exGaussianTicks(2.4, 0.65, 0.9, 2, 5));
            HumanLookController.tick(player);
            return;
        }

        HumanLookController.tick(player);
        if (actionCooldown > 0) return;

        float yawErr = Math.abs(Mth.wrapDegrees(plannedYaw - player.getYRot()));
        float pitchErr = Math.abs(plannedPitch - player.getXRot());
        if ((HumanLookController.isFullySettled(2.2f) && yawErr <= 2.4f && pitchErr <= 2.4f)
                || (yawErr <= 1.8f && pitchErr <= 1.8f && !HumanLookController.hasPendingCounts())) {
            phase = Phase.THROW_PEARL;
            phaseTicks = 0;
            actionCooldown = HumanRhythmEngine.exGaussianTicks(1.8, 0.5, 0.7, 1, 4);
        } else if (phaseTicks > 34) {
            // Re-aim gently if curve stalled
            beginAimAtPlannedTrajectory(player);
        }
    }

    private static void tickThrowPearl(Minecraft mc, LocalPlayer player, ClientLevel level, Inventory inv) {
        HumanNavigator.releaseAllKeys(mc);
        if (phaseTicks > 40) {
            stop(mc);
            return;
        }

        int slot = SurvivalSupplyManager.findHotbarItem(inv, Items.ENDER_PEARL);
        if (slot < 0) {
            stop(mc);
            return;
        }
        if (inv.getSelectedSlot() != slot) {
            HumanHotbarController.stepTowardSlot(player, slot, false);
            return;
        }

        ItemStack held = player.getMainHandItem();
        if (!held.is(Items.ENDER_PEARL) || player.getCooldowns().isOnCooldown(held)) {
            return;
        }

        // Prevent accidentally opening a chest/door/trapdoor if our crosshair happens to intersect one
        boolean lookingAtInteractive = mc.hitResult instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && RedstonePlacementRules.isInteractiveBlock(level.getBlockState(bhr.getBlockPos()));
        mc.options.keyShift.setDown(lookingAtInteractive);

        if (actionCooldown > 0) {
            HumanLookController.tick(player);
            return;
        }

        if (lookingAtInteractive && !player.isShiftKeyDown()) {
            HumanLookController.tick(player);
            return;
        }

        if (!StationaryGate.isPlacementReady(player, false) || HumanLookController.hasPendingCounts()) {
            HumanLookController.tick(player);
            return;
        }

        // Final safety check on live aim angles right before click
        float yawErr = Math.abs(Mth.wrapDegrees(plannedYaw - player.getYRot()));
        float pitchErr = Math.abs(plannedPitch - player.getXRot());
        if (yawErr > 3.2f || pitchErr > 3.2f) {
            beginAimAtPlannedTrajectory(player);
            phase = Phase.SELECT_AND_AIM;
            phaseTicks = 0;
            return;
        }

        // Final health safety check right before releasing pearl
        SleekConfig cfg = SleekConfig.get();
        if (!player.getAbilities().invulnerable && player.getHealth() < cfg.minHealthHearts * 2.0f + 5.5f) {
            stop(mc);
            return;
        }

        pearlsBeforeThrow = SurvivalSupplyManager.countItemInInventory(inv, Items.ENDER_PEARL);
        launchPosition = player.position();
        InteractionResult res = HumanPlacer.performLegitUseItemOn(
                mc, player, null, true, false, ClickArbiter.Source.ENDER_PEARL);
        if (res.consumesAction()) {
            mc.options.keyShift.setDown(false);
            HumanRhythmEngine.recordAction(false);
            StaffSafetyGuard.allowExpectedPearlTeleport(5000L, launchPosition);
            expectedPearlEffectUntilMs = System.currentTimeMillis() + 5000L;
            pearlSelfDamageConsumed = false;
            nextAllowedEscapeTick = localTick + HumanRhythmEngine.exponentialTicks(220.0, 160, 340);
            teleportConfirmed = false;
            phase = Phase.WAIT_TELEPORT;
            phaseTicks = 0;
        } else {
            HumanLookController.tick(player);
        }
    }

    private static void tickWaitTeleport(Minecraft mc, LocalPlayer player) {
        HumanNavigator.releaseAllKeys(mc);
        mc.options.keyShift.setDown(false);

        // Detect teleport arrival (player moved >= 2.2 blocks from launch position)
        if (launchPosition != null && player.position().distanceToSqr(launchPosition) >= 2.2 * 2.2) {
            teleportConfirmed = true;
            // Extend brief grace window (900ms) for any 1-tick delayed pearl damage packet
            expectedPearlEffectUntilMs = System.currentTimeMillis() + 900L;
            beginFinishSettle(player);
            return;
        }

        // Subtle human watch-arc gaze drift while waiting for pearl to land
        if (phaseTicks == 8 && RNG.nextFloat() < 0.70f) {
            float slightYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 6.0f;
            float slightPitch = Mth.clamp(player.getXRot() + 4.0f + RNG.nextFloat() * 6.0f, -65.0f, 65.0f);
            HumanLookController.steerSmooth(player, slightYaw, slightPitch, 3.2f, 3.5f);
        } else if (phaseTicks > 12 && HumanLookController.isActive()) {
            HumanLookController.tick(player);
        }

        // If pearl wasn't actually consumed after 14 ticks, abort cleanly
        int pearlsNow = SurvivalSupplyManager.countItemInInventory(player.getInventory(), Items.ENDER_PEARL);
        if (phaseTicks >= 14 && !player.hasInfiniteMaterials() && pearlsNow >= pearlsBeforeThrow) {
            stop(mc);
            return;
        }

        // Timeout after ~4.5s (90 ticks) in case pearl hit void/unloaded chunk or was cancelled by server
        if (phaseTicks > 90) {
            beginFinishSettle(player);
        }
    }

    private static void beginFinishSettle(LocalPlayer player) {
        phase = Phase.FINISH_SETTLE;
        phaseTicks = 0;
        finishTicks = HumanRhythmEngine.exGaussianTicks(8.5, 2.0, 2.8, 5, 16);
        HumanRhythmEngine.recordRestTicks(finishTicks);
        settleLookYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 22.0f;
        settleLookPitch = 4.0f + RNG.nextFloat() * 14.0f;
        HumanLookController.clear();
    }

    private static void tickFinishSettle(Minecraft mc, LocalPlayer player, Inventory inv) {
        HumanNavigator.releaseAllKeys(mc);
        HumanLookController.steerSmooth(player, settleLookYaw, settleLookPitch, 5.5f, 8.5f);
        if (--finishTicks <= 0) {
            if (previousSlot >= 0 && previousSlot < 9 && inv.getSelectedSlot() != previousSlot) {
                if (!HumanHotbarController.stepTowardSlot(player, previousSlot, false)) return;
            }
            if (teleportConfirmed) {
                HumanNavigator.clearFailedGoalMemory();
                WaterClutchController.clearBlacklists();
                ScaffoldController.clearAllStallBlacklists();
            }
            stop(mc);
        }
    }

    private static void beginAimAtPlannedTrajectory(LocalPlayer player) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = directionFromAngles(plannedYaw, plannedPitch);
        Vec3 distantPoint = eye.add(dir.scale(24.0));
        HumanLookController.aimAt(distantPoint, 0.35);
    }

    // ---------------- Ballistics & Safety Simulation ----------------

    private static PearlImpact simulatePearlThrow(ClientLevel level, LocalPlayer player,
                                                  Vec3 spawnPos, float yawDeg, float pitchDeg) {
        Vec3 pos = spawnPos;
        Vec3 vel = directionFromAngles(yawDeg, pitchDeg).scale(PEARL_SPEED);

        for (int t = 1; t <= MAX_SIM_TICKS; t++) {
            Vec3 next = pos.add(vel);
            BlockHitResult hit = level.clip(new ClipContext(
                    pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));

            if (hit.getType() == HitResult.Type.BLOCK) {
                Vec3 hitLoc = hit.getLocation();
                double travelDist = spawnPos.distanceTo(hitLoc);
                if (travelDist < 3.5 || travelDist > 48.0) {
                    return null;
                }
                BlockPos landFeet = resolveSafeLandingFeet(level, hit);
                if (landFeet == null) {
                    return null;
                }
                return new PearlImpact(landFeet, hitLoc, hit.getDirection(), t, travelDist);
            }

            // Advance physics using vanilla ThrowableProjectile integration
            BlockPos midBlock = BlockPos.containing(next);
            if (!level.isLoaded(midBlock) || midBlock.getY() < level.getMinY() + 2) {
                return null;
            }
            boolean inWater = !level.getFluidState(midBlock).isEmpty();
            double drag = inWater ? PEARL_WATER_DRAG : PEARL_AIR_DRAG;
            vel = vel.scale(drag).add(0.0, -PEARL_GRAVITY, 0.0);
            pos = next;
        }
        return null;
    }

    private static BlockPos resolveSafeLandingFeet(ClientLevel level, BlockHitResult hit) {
        BlockPos hitPos = hit.getBlockPos();
        Direction face = hit.getDirection();
        Vec3 hitLoc = hit.getLocation();

        // Reject hitting ceiling undersides — pearling into a ceiling almost always drops you right back or suffocates
        if (face == Direction.DOWN) {
            return null;
        }

        BlockPos rawFeet;
        if (face == Direction.UP) {
            rawFeet = hitPos.above();
        } else {
            // Pull slightly away from impacted side wall along its normal
            Vec3 nudged = hitLoc.add(face.getStepX() * 0.25, 0.05, face.getStepZ() * 0.25);
            rawFeet = BlockPos.containing(nudged);
        }

        // Resolve downward at most 2 blocks onto solid ground (reject mid-air cliff wall hits > 2b drop!)
        BlockPos candidateFeet = null;
        for (int drop = 0; drop <= 2; drop++) {
            BlockPos test = rawFeet.below(drop);
            if (!level.isLoaded(test)) return null;
            if (!isSafeEmptySpace(level, test) || !isSafeEmptySpace(level, test.above())) {
                if (drop == 0) return null;
                break;
            }
            BlockPos floor = test.below();
            BlockState floorState = level.getBlockState(floor);
            if (!level.getFluidState(floor).isEmpty()) {
                return null; // Reject landing on/above water or lava
            }
            VoxelShape floorShape = floorState.getCollisionShape(level, floor);
            if (!floorShape.isEmpty()) {
                if (isHazardousBlock(floorState)) return null;
                if (!HumanNavigator.isWalkableSpot(level, test)) return null;
                candidateFeet = test;
                break;
            }
        }
        if (candidateFeet == null) return null;

        // Extra hazard & lava-proximity checks around landing spot
        if (HumanNavigator.isAdjacentToLava(level, candidateFeet)) return null;
        if (!level.getFluidState(candidateFeet).isEmpty() || !level.getFluidState(candidateFeet.above()).isEmpty()) {
            return null;
        }
        return candidateFeet;
    }

    private static boolean hasSafeClearanceMargin(ClientLevel level, LocalPlayer player,
                                                  Vec3 spawnPos, float yaw, float pitch,
                                                  Set<BlockPos> pocket) {
        float[][] offsets = {
                {2.0f, 0.0f}, {-2.0f, 0.0f}, {0.0f, 2.0f}, {0.0f, -2.0f}
        };
        for (float[] off : offsets) {
            PearlImpact check = simulatePearlThrow(level, player, spawnPos,
                    Mth.wrapDegrees(yaw + off[0]), Mth.clamp(pitch + off[1], -85f, 80f));
            if (check == null || pocket.contains(check.landFeet())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeEmptySpace(ClientLevel level, BlockPos pos) {
        BlockState st = level.getBlockState(pos);
        if (!level.getFluidState(pos).isEmpty()) return false;
        if (isHazardousBlock(st)) return false;
        return HumanNavigator.isPassableBlock(level, pos);
    }

    private static boolean isHazardousBlock(BlockState st) {
        return st.is(Blocks.LAVA)
                || st.is(Blocks.FIRE)
                || st.is(Blocks.SOUL_FIRE)
                || st.is(Blocks.MAGMA_BLOCK)
                || st.is(Blocks.CACTUS)
                || st.is(Blocks.CAMPFIRE)
                || st.is(Blocks.SOUL_CAMPFIRE)
                || st.is(Blocks.POINTED_DRIPSTONE)
                || st.is(Blocks.POWDER_SNOW)
                || st.is(Blocks.SWEET_BERRY_BUSH)
                || st.is(Blocks.WITHER_ROSE)
                || st.is(Blocks.COBWEB)
                || st.is(Blocks.NETHER_PORTAL)
                || st.is(Blocks.END_PORTAL);
    }

    private static List<BlockPos> selectLaunchSpots(ClientLevel level, BlockPos startFeet,
                                                    Set<BlockPos> pocket, Vec3 goalFocus) {
        List<BlockPos> result = new ArrayList<>();
        result.add(startFeet.immutable());

        if (pocket.size() <= 1) return result;

        List<BlockPos> extras = new ArrayList<>();
        for (BlockPos p : pocket) {
            if (p.equals(startFeet) || isBadLaunch(p)) continue;
            if (p.distSqr(startFeet) > 10 * 10) continue;
            extras.add(p);
        }

        // Prefer spots with open sky overhead, higher elevation (rim of pits / roof edges), and closer to goalFocus
        extras.sort(Comparator.comparingDouble(p -> {
            double s = Math.sqrt(p.distSqr(startFeet)) * 0.45;
            if (level.canSeeSky(p.above(2))) s -= 4.0;
            s -= (p.getY() - startFeet.getY()) * 1.4;
            if (goalFocus != null) {
                s += Math.sqrt(p.distToCenterSqr(goalFocus.x, goalFocus.y, goalFocus.z)) * 0.25;
            }
            return s;
        }));

        int added = 0;
        for (BlockPos p : extras) {
            // Keep launch candidates spatially spread out so we test different windows/edges
            boolean tooClose = false;
            for (BlockPos existing : result) {
                if (existing.distSqr(p) < 4) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) continue;
            result.add(p.immutable());
            if (++added >= 6) break;
        }
        return result;
    }

    private static double scoreEscape(BlockPos startFeet, BlockPos landFeet, PearlImpact impact,
                                      int areaSize, double walkPenalty, Vec3 goalFocus, float pitchDeg) {
        double score = 0.0;
        // Strongly reward broad, open landing areas
        score += Math.min(120.0, areaSize * 0.9);
        // Strongly prefer landing cleanly on top faces (Direction.UP) over side-wall clips
        if (impact.hitFace() == Direction.UP) {
            score += 18.0;
        }
        // Prefer reasonable mid-range throws (6..20 blocks) over extreme long bombs
        double dist = impact.travelDist();
        score -= Math.abs(dist - 11.0) * 0.55;
        // Prefer landing closer to blueprint / target / chest goal
        if (goalFocus != null) {
            double startGoal = Math.sqrt(startFeet.distToCenterSqr(goalFocus.x, goalFocus.y, goalFocus.z));
            double landGoal = Math.sqrt(landFeet.distToCenterSqr(goalFocus.x, goalFocus.y, goalFocus.z));
            score += Mth.clamp((startGoal - landGoal) * 1.8, -18.0, 32.0);
        }
        // Slight preference for moderate pitches and minimal walking before throwing
        score -= Math.abs(pitchDeg + 15.0) * 0.08;
        score -= walkPenalty;
        return score;
    }

    private static Vec3 resolveGoalFocus(LocalPlayer player, BlockPos explicitFocus) {
        if (explicitFocus != null) {
            return Vec3.atCenterOf(explicitFocus);
        }
        BlockPos bpOrigin = BlueprintManager.getOrigin();
        if (bpOrigin != null) {
            return Vec3.atCenterOf(bpOrigin);
        }
        return player != null ? player.position() : null;
    }

    private static Vec3 directionFromAngles(float yawDeg, float pitchDeg) {
        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);
        double cosPitch = Math.cos(pitchRad);
        double x = -Math.sin(yawRad) * cosPitch;
        double y = -Math.sin(pitchRad);
        double z = Math.cos(yawRad) * cosPitch;
        return new Vec3(x, y, z).normalize();
    }

    private static boolean isBadLaunch(BlockPos pos) {
        Long until = badLaunchUntilTick.get(pos);
        return until != null && localTick < until;
    }
}
