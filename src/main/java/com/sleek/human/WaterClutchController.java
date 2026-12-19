package com.sleek.human;

import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.ReachCheck;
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
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 100% legit, human-like Water Bucket Clutch & High-Ledge Safe Water Descent controller.
 * - Uses real GCD-quantized downward camera tracking, real POV raycasts, and HumanPlacer.performLegitUseItemOn().
 * - Places water ~1.8-2.8 blocks before landing (ping-tolerant, like a real survival player!)
 *   and cleanly scoops the water back up a few ticks after landing.
 * - Never intentionally clutches onto delicate redstone circuits (3x3 clear check).
 */
public final class WaterClutchController {
    private static final Random RNG = HumanRhythmEngine.getRng();

    public enum Phase {
        IDLE,
        WALK_TO_JUMP,
        LEAP_OFF,
        FALL_CLUTCH,
        SCOOP_WATER,
        FINISH_PAUSE
    }

    private static Phase phase = Phase.IDLE;
    private static BlockPos jumpLedgeSpot = null;
    private static BlockPos targetLandingGround = null;
    private static BlockPos placedWaterPos = null;
    private static int bucketSlot = -1;
    private static int previousSlot = -1;
    private static int phaseTicks = 0;
    private static int scoopDelayTicks = 0;
    private static int finishTicks = 0;
    private static int clickCooldown = 0;
    private static boolean waterPlaced = false;
    private static boolean isPlannedDescent = false;
    private static boolean needsWaterClutch = true;
    private static double aimOffsetX = 0.0;
    private static double aimOffsetZ = 0.0;
    private static float postLandLiftPitch = 28.0f;
    private static float postLandLiftYaw = 0.0f;
    private static int emergReactDelayTicks = 0;
    private static boolean skippedCurrentFall = false;
    private static double dropPourLeadOffset = 0.0;
    private static double nextEmergTriggerDist = 2.85;
    private static double nextEmergTriggerVel = -0.37;
    private static boolean scoopAimStarted = false;
    private static boolean clutchPrevW = false, clutchPrevS = false, clutchPrevA = false, clutchPrevD = false;

    private static final Map<BlockPos, Long> badJumpUntilTick = new HashMap<>();
    private static final java.util.Set<BlockPos> lastStrandedPocket = new java.util.HashSet<>();
    private static long lastStrandedPocketUntilTick = -1000L;
    private static long localTick = 0;
    private WaterClutchController() {}

    public static void tickClock() {
        localTick++;
    }

    public static void clearBlacklists() {
        badJumpUntilTick.clear();
        lastStrandedPocket.clear();
        lastStrandedPocketUntilTick = -1000L;
    }

    public static boolean wasJustStrandedPocket(BlockPos pos) {
        return pos != null && localTick < lastStrandedPocketUntilTick && lastStrandedPocket.contains(pos);
    }

    public static boolean isBusy() {
        return phase != Phase.IDLE;
    }

    public static String getStatusText() {
        return switch (phase) {
            case WALK_TO_JUMP -> "WALK TO DROP";
            case LEAP_OFF -> "DROPPING SAFELY";
            case FALL_CLUTCH -> needsWaterClutch ? "WATER CLUTCH" : "DROPPING SAFELY";
            case SCOOP_WATER, FINISH_PAUSE -> "PICKING UP WATER";
            case IDLE -> "IDLE";
        };
    }

    public static void stop(Minecraft mc) {
        phase = Phase.IDLE;
        jumpLedgeSpot = null;
        targetLandingGround = null;
        placedWaterPos = null;
        bucketSlot = -1;
        previousSlot = -1;
        phaseTicks = 0;
        scoopDelayTicks = 0;
        finishTicks = 0;
        clickCooldown = 0;
        waterPlaced = false;
        isPlannedDescent = false;
        needsWaterClutch = true;
        scoopAimStarted = false;
        skippedCurrentFall = false;
        emergReactDelayTicks = 0;
        clearClutchWasd(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();
    }

    /**
     * Emergency fall-saving reflex: checks every tick while building (BEFORE fall impact!)
     * and engages a smooth human downward flick + water clutch if accidentally falling > 2.8 blocks.
     */
    public static boolean checkEmergencyFall(Minecraft mc) {
        if (phase != Phase.IDLE) return true;
        if (!SleekConfig.get().emergencyWaterClutch) return false;

        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || mc.gameMode == null) return false;
        if (player.getAbilities().invulnerable || player.isInWater() || player.onGround()) {
            skippedCurrentFall = false;
            return false;
        }
        if (skippedCurrentFall || level.dimension().equals(Level.NETHER)) return false;

        // Organic reaction threshold variance for unplanned emergency falls
        if (player.fallDistance < nextEmergTriggerDist || player.getDeltaMovement().y > nextEmergTriggerVel) return false;

        int slot = findHotbarItem(player.getInventory(), Items.WATER_BUCKET);
        if (slot < 0) return false;

        BlockPos landing = findLandingBlockBelow(level, player);
        if (landing == null) return false;

        // Only clutch if total expected fall distance will actually cause fall damage (> 3.0b);
        // occasionally let minor 1-heart scrapes (<= 4.8b) land naturally when healthy rather than 100% superhero reflexes
        double distLeft = Math.max(0.0, player.getY() - (landing.getY() + 1.0));
        double totalDrop = player.fallDistance + distLeft;
        if (totalDrop <= 3.15) return false;
        if (totalDrop <= 4.8 && player.getHealth() >= 14.0f && RNG.nextFloat() < 0.28f) {
            skippedCurrentFall = true;
            nextEmergTriggerDist = 2.7 + RNG.nextDouble() * 1.0;
            return false;
        }
        if (totalDrop <= 10.0 && player.getHealth() >= 16.0f && RNG.nextFloat() < 0.16f) {
            skippedCurrentFall = true;
            nextEmergTriggerDist = 2.8 + RNG.nextDouble() * 1.1;
            return false;
        }

        // Engage emergency clutch with brief human surprise reaction variance!
        HumanNavigator.stop(mc);
        HumanLookController.clear();
        previousSlot = player.getInventory().getSelectedSlot();
        bucketSlot = slot;
        HumanHotbarController.stepTowardSlot(player, bucketSlot, true);
        jumpLedgeSpot = null;
        targetLandingGround = landing;
        placedWaterPos = null;
        waterPlaced = false;
        isPlannedDescent = false;
        needsWaterClutch = true;
        phase = Phase.FALL_CLUTCH;
        phaseTicks = 0;
        clickCooldown = 0;
        emergReactDelayTicks = distLeft > 5.0
                ? HumanRhythmEngine.exGaussianTicks(3.6, 0.7, 0.9, 3, 6)
                : HumanRhythmEngine.exGaussianTicks(1.3, 0.4, 0.5, 1, 3);
        nextEmergTriggerDist = 2.6 + RNG.nextDouble() * 1.15;
        nextEmergTriggerVel = -0.34 - RNG.nextDouble() * 0.16;
        resetDropAimOffsets();
        return true;
    }

    /**
     * Planned high-ledge safe descent: when stranded above broader, redstone-free ground
     * (like a roof or floating dirt platform), walks to the edge, steps off toward the clear landing spot,
     * smoothly water-clutches right before impact, and immediately scoops the water back up!
     */
    public static boolean tryPlanWaterDescent(Minecraft mc, LocalPlayer player, ClientLevel level) {
        return tryPlanWaterDescent(mc, player, level, null, false);
    }

    public static boolean tryPlanWaterDescent(Minecraft mc, LocalPlayer player, ClientLevel level,
                                              Set<BlockPos> playerReachable, boolean reachableComplete) {
        if (phase != Phase.IDLE) return false;

        Inventory inv = player.getInventory();
        boolean creative = player.getAbilities().invulnerable;
        boolean clutchAllowed = SleekConfig.get().waterBucketClutch && !creative && !level.dimension().equals(Level.NETHER);
        int hotbarWater = clutchAllowed ? findHotbarItem(inv, Items.WATER_BUCKET) : -1;
        boolean hasWaterAnywhere = clutchAllowed && (hotbarWater >= 0 || SurvivalSupplyManager.hasItemInInventory(inv, Items.WATER_BUCKET));

        BlockPos startFeet = HumanNavigator.getPlayerFeetPos(player);
        if (wasJustStrandedPocket(startFeet)) return false;

        BlockPos bpOrigin = com.sleek.blueprint.BlueprintManager.getOrigin();
        boolean aboveBlueprintBase = bpOrigin != null && startFeet.getY() > bpOrigin.getY() + 1;
        boolean largeElevatedDeck = false;
        Set<BlockPos> pocket;
        if (playerReachable != null && !playerReachable.isEmpty() && reachableComplete && playerReachable.size() < 220) {
            pocket = playerReachable;
        } else if (aboveBlueprintBase) {
            pocket = HumanNavigator.floodWalkableArea(level, startFeet, 220);
            if (pocket.isEmpty()) return false;
            largeElevatedDeck = true;
        } else if (playerReachable != null && !playerReachable.isEmpty()) {
            return false;
        } else {
            pocket = HumanNavigator.floodWalkableArea(level, startFeet, 220);
            if (HumanNavigator.didLastFloodTimeOut() || pocket.size() >= 220) return false;
        }
        int floodLimit = largeElevatedDeck ? 120 : Math.min(240, Math.max(95, pocket.size() + 12));

        record JumpPlan(BlockPos ledgeSpot, BlockPos landingGround, boolean needsWater, double score) {}
        JumpPlan best = null;
        Set<BlockPos> knownSmallLandings = new java.util.HashSet<>();
        Set<BlockPos> knownBroadLandings = new java.util.HashSet<>();

        for (BlockPos ledgeSpot : pocket) {
            if (isBadJump(ledgeSpot)) continue;

            for (Direction d : Direction.Plane.HORIZONTAL) {
                // Check landing 1 or 2 blocks out from the ledge edge
                for (int reachOut = 1; reachOut <= 2; reachOut++) {
                    BlockPos dropStart = ledgeSpot.relative(d, reachOut);

                    // Ensure clear stepping/jumping headroom off the edge & clear drop column
                    boolean clearHead = reachOut == 1 || HumanNavigator.isPassableBlock(level, ledgeSpot.above(2));
                    for (int s = 1; s <= reachOut && clearHead; s++) {
                        BlockPos step = ledgeSpot.relative(d, s);
                        if (!HumanNavigator.isPassableBlock(level, step)
                                || !HumanNavigator.isPassableBlock(level, step.above())
                                || (reachOut == 2 && !HumanNavigator.isPassableBlock(level, step.above(2)))) {
                            clearHead = false;
                        }
                    }
                    if (!clearHead) continue;

                    BlockPos landingGround = findSafeDropGround(level, dropStart, ledgeSpot.getY());
                    if (landingGround == null) continue;

                    boolean waterPoolLanding = level.getBlockState(landingGround).is(Blocks.WATER);
                    int dropHeight = waterPoolLanding
                            ? (ledgeSpot.getY() - landingGround.getY())
                            : (ledgeSpot.getY() - (landingGround.getY() + 1));
                    boolean safeShortDrop = !waterPoolLanding && (dropHeight >= 1 && (creative ? dropHeight <= 64 : dropHeight <= 3));
                    boolean safeWaterPool = waterPoolLanding && (dropHeight >= 1 && dropHeight <= 64);
                    boolean waterDrop = !waterPoolLanding && !creative && (dropHeight >= 4 && dropHeight <= 64);
                    if (!safeShortDrop && !safeWaterPool && !waterDrop) continue;
                    if (waterDrop) {
                        if (!hasWaterAnywhere) continue;
                        if (!isCleanClutchLandingBlock(level, landingGround)) continue;
                    }

                    BlockPos landFeet = waterPoolLanding ? landingGround : landingGround.above();
                    if (largeElevatedDeck && landFeet.getY() >= startFeet.getY() - 2) continue;
                    if (pocket.contains(landFeet) || (playerReachable != null && playerReachable.contains(landFeet))
                            || knownSmallLandings.contains(landFeet)) continue;
                    if (waterDrop && !isRedstoneFreeLandingZone(level, landFeet)) continue;

                    // Verify landing leads to genuinely broader, disconnected ground (never jump if you can walk right back up!)
                    if (!knownBroadLandings.contains(landFeet)) {
                        Set<BlockPos> lowerAreaSet = HumanNavigator.floodWalkableArea(level, landFeet, floodLimit);
                        boolean tooSmall = largeElevatedDeck
                                ? (lowerAreaSet.size() < 40)
                                : (lowerAreaSet.size() < floodLimit && lowerAreaSet.size() <= pocket.size() + 4);
                        if (lowerAreaSet.contains(startFeet) || tooSmall) {
                            knownSmallLandings.addAll(lowerAreaSet);
                            continue;
                        }
                        knownBroadLandings.addAll(lowerAreaSet);
                    }

                    double dist = Math.sqrt(player.position().distanceToSqr(ledgeSpot.getX() + 0.5, ledgeSpot.getY(), ledgeSpot.getZ() + 0.5));
                    double score = dist + reachOut * 0.8 + dropHeight * 0.25
                            + (safeShortDrop ? -8.0 : (safeWaterPool ? -5.0 : 0.0));
                    if (best == null || score < best.score()) {
                        best = new JumpPlan(ledgeSpot, landingGround, waterDrop, score);
                    }
                }
            }
        }

        if (best == null) return false;

        if (best.needsWater() && hotbarWater < 0) {
            return SurvivalSupplyManager.tryStartBagSwap(mc, Items.WATER_BUCKET);
        }

        lastStrandedPocket.clear();
        lastStrandedPocket.addAll(pocket);
        lastStrandedPocketUntilTick = localTick + 900L;
        badJumpUntilTick.put(best.ledgeSpot(), localTick + 900L);

        previousSlot = inv.getSelectedSlot();
        bucketSlot = best.needsWater() ? hotbarWater : -1;
        jumpLedgeSpot = best.ledgeSpot();
        targetLandingGround = best.landingGround();
        placedWaterPos = null;
        waterPlaced = false;
        isPlannedDescent = true;
        needsWaterClutch = best.needsWater();
        phase = Phase.WALK_TO_JUMP;
        phaseTicks = 0;
        clickCooldown = 0;
        scoopDelayTicks = 0;
        finishTicks = 0;
        resetDropAimOffsets();

        if (!best.ledgeSpot().equals(startFeet)) {
            if (!HumanNavigator.navigateTo(level, player, best.ledgeSpot())) {
                stop(mc);
                return false;
            }
        }
        return true;
    }

    public static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (phase == Phase.IDLE || player == null || level == null || mc.gameMode == null) {
            return;
        }

        phaseTicks++;
        if (clickCooldown > 0) clickCooldown--;

        switch (phase) {
            case WALK_TO_JUMP -> tickWalkToJump(mc, player);
            case LEAP_OFF -> tickLeapOff(mc, player, level);
            case FALL_CLUTCH -> tickFallClutch(mc, player, level);
            case SCOOP_WATER -> tickScoopWater(mc, player, level);
            case FINISH_PAUSE -> tickFinishPause(mc, player);
            default -> {}
        }
    }

    private static void tickWalkToJump(Minecraft mc, LocalPlayer player) {
        if (jumpLedgeSpot == null || targetLandingGround == null) {
            stop(mc);
            return;
        }
        boolean walkFailed = false;
        if (HumanNavigator.isMoving()) {
            if (!HumanNavigator.tick(mc)) return;
            walkFailed = HumanNavigator.didLastWalkFail();
        }
        double lx = jumpLedgeSpot.getX() + 0.5;
        double lz = jumpLedgeSpot.getZ() + 0.5;
        double distSq = player.position().distanceToSqr(lx, jumpLedgeSpot.getY(), lz);
        if (distSq > 2.2 * 2.2 && (walkFailed || phaseTicks > 20)) {
            badJumpUntilTick.put(jumpLedgeSpot, localTick + 400);
            stop(mc);
            return;
        }
        // Switch to Water Bucket right before stepping off (only when a water clutch is needed!)
        if (needsWaterClutch) {
            int slot = findHotbarItem(player.getInventory(), Items.WATER_BUCKET);
            if (slot < 0) {
                stop(mc);
                return;
            }
            bucketSlot = slot;
            HumanHotbarController.stepTowardSlot(player, bucketSlot, false);
        }
        HumanNavigator.releaseAllKeys(mc);
        phase = Phase.LEAP_OFF;
        phaseTicks = 0;
    }

    private static void tickLeapOff(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (targetLandingGround == null || phaseTicks > 55) {
            if (jumpLedgeSpot != null) badJumpUntilTick.put(jumpLedgeSpot, localTick + 400);
            stop(mc);
            return;
        }

        // The instant we are airborne and heading down, transition seamlessly into FALL_CLUTCH on this same tick!
        if (!player.onGround() && player.getDeltaMovement().y < -0.08) {
            phase = Phase.FALL_CLUTCH;
            phaseTicks = 0;
            tickFallClutch(mc, player, level);
            return;
        }

        if (needsWaterClutch && bucketSlot >= 0) {
            HumanHotbarController.stepTowardSlot(player, bucketSlot, true);
        }

        double tx = targetLandingGround.getX() + 0.5;
        double tz = targetLandingGround.getZ() + 0.5;
        double dx = tx - player.getX();
        double dz = tz - player.getZ();

        // Pre-aim progressively downward as we step off the ledge so impact never needs a sudden snap
        float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float targetLeapPitch = HumanRhythmEngine.softBoundFloat(65.5f + (float) (RNG.nextGaussian() * 2.8), 58.0f, 73.5f);
        float yawSpeed = HumanRhythmEngine.softBoundFloat(13.2f + (float) (RNG.nextGaussian() * 1.6), 9.5f, 17.5f);
        float pitchSpeed = HumanRhythmEngine.softBoundFloat(15.0f + (float) (RNG.nextGaussian() * 1.8), 11.0f, 19.5f);
        HumanLookController.steerSmooth(player, moveYaw, targetLeapPitch, yawSpeed, pitchSpeed);

        float relAngle = Mth.wrapDegrees(moveYaw - player.getYRot());
        double relRad = Math.toRadians(relAngle);
        double fwd = Math.cos(relRad);
        double strafe = -Math.sin(relRad);
        boolean jumpNeeded = jumpLedgeSpot != null
                && HumanNavigator.isPassableBlock(level, jumpLedgeSpot.above(2))
                && Math.hypot(tx - (jumpLedgeSpot.getX() + 0.5), tz - (jumpLedgeSpot.getZ() + 0.5)) > 1.45
                && Math.hypot(player.getX() - (jumpLedgeSpot.getX() + 0.5), player.getZ() - (jumpLedgeSpot.getZ() + 0.5)) > 0.32
                && player.onGround();
        applyClutchWasd(mc, fwd, strafe);
        mc.options.keyJump.setDown(jumpNeeded);
        mc.options.keyShift.setDown(false);
    }

    private static void tickFallClutch(Minecraft mc, LocalPlayer player, ClientLevel level) {
        if (phaseTicks > 120) {
            stop(mc);
            return;
        }

        if (!needsWaterClutch) {
            if (player.onGround() || player.isInWater()) {
                HumanNavigator.releaseAllKeys(mc);
                stop(mc);
                return;
            }
            if (targetLandingGround != null) {
                double tx = targetLandingGround.getX() + 0.5;
                double tz = targetLandingGround.getZ() + 0.5;
                double dx = tx - player.getX();
                double dz = tz - player.getZ();
                if (dx * dx + dz * dz > 0.18 * 0.18) {
                    float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
                    double relRad = Math.toRadians(Mth.wrapDegrees(moveYaw - player.getYRot()));
                    applyClutchWasd(mc, Math.cos(relRad), -Math.sin(relRad));
                } else {
                    clearClutchWasd(mc);
                    HumanNavigator.releaseAllKeys(mc);
                }
            }
            return;
        }

        // Live-update landing block beneath us:
        // - Emergency falls always track straight underneath.
        // - Planned descents keep steering toward the verified clear landing spot unless a surface
        //   directly beneath our feet is imminently close (< 2.4b) and we drifted off course.
        BlockPos liveBelow = findLandingBlockBelow(level, player);
        if (liveBelow != null) {
            if (!isPlannedDescent || targetLandingGround == null) {
                targetLandingGround = liveBelow;
            } else {
                double distToPlanned = Math.hypot(player.getX() - (targetLandingGround.getX() + 0.5),
                        player.getZ() - (targetLandingGround.getZ() + 0.5));
                double liveHeightLeft = player.getY() - (liveBelow.getY() + 1.0);
                if (distToPlanned > 1.25 && liveHeightLeft <= 2.4) {
                    targetLandingGround = liveBelow;
                }
            }
        }

        // Detect water placed on previous tick via world fluid state (avoids false positives on rejected pours)
        if (!waterPlaced && placedWaterPos != null && level.getFluidState(placedWaterPos).isSource()) {
            waterPlaced = true;
        }

        // Keep water bucket selected; track whether bucket was ALREADY held at tick start to avoid 0-tick swap+pour
        boolean bucketHeldAtTickStart = !waterPlaced && player.getMainHandItem().is(Items.WATER_BUCKET);
        int wSlot = findHotbarItem(player.getInventory(), Items.WATER_BUCKET);
        if (!waterPlaced && wSlot >= 0) {
            bucketSlot = wSlot;
            HumanHotbarController.stepTowardSlot(player, bucketSlot, true);
        }

        // Already landed or touched water?
        if (waterPlaced) {
            if (placedWaterPos == null) {
                placedWaterPos = findNearbySourceWater(level, player.blockPosition());
            }
            if (player.onGround() || player.isInWater()) {
                clearClutchWasd(mc);
                HumanNavigator.releaseAllKeys(mc);
                phase = Phase.SCOOP_WATER;
                phaseTicks = 0;
                scoopAimStarted = false;
                scoopDelayTicks = HumanRhythmEngine.exGaussianTicks(7.5, 2.2, 4.8, 4, 24);
                HumanRhythmEngine.recordRestTicks(scoopDelayTicks);
                return;
            }
        } else if (player.isInWater()) {
            // Fell into natural/existing water before pouring our clutch bucket — don't steal lake water!
            HumanNavigator.releaseAllKeys(mc);
            finishAndRestoreSlot(player);
            return;
        }

        if (player.onGround() && !waterPlaced) {
            // Re-check placedWaterPos once on landing in case confirmation arrived on the same tick
            if (placedWaterPos != null && level.getFluidState(placedWaterPos).isSource()) {
                waterPlaced = true;
                clearClutchWasd(mc);
                HumanNavigator.releaseAllKeys(mc);
                phase = Phase.SCOOP_WATER;
                phaseTicks = 0;
                scoopAimStarted = false;
                scoopDelayTicks = HumanRhythmEngine.exGaussianTicks(7.5, 2.2, 4.8, 4, 24);
                HumanRhythmEngine.recordRestTicks(scoopDelayTicks);
                return;
            }
            // Landed without needing/completing placement
            HumanNavigator.releaseAllKeys(mc);
            finishAndRestoreSlot(player);
            return;
        }

        // Gently guide XZ over the target landing block (or placed water block) while airborne
        BlockPos steerGround = (waterPlaced && placedWaterPos != null) ? placedWaterPos.below() : targetLandingGround;
        if (steerGround != null) {
            double heightLeft = Math.max(0.5, player.getY() - (steerGround.getY() + 1.0));
            if (!isPlannedDescent && phaseTicks <= emergReactDelayTicks && heightLeft > 3.5) {
                return; // Human reaction beat before snapping gaze downward on surprise falls
            }
            aimOffsetX = Mth.clamp(aimOffsetX + (RNG.nextDouble() - 0.5) * 0.04, -0.25, 0.25);
            aimOffsetZ = Mth.clamp(aimOffsetZ + (RNG.nextDouble() - 0.5) * 0.04, -0.25, 0.25);
            double tx = steerGround.getX() + 0.5 + aimOffsetX;
            double tz = steerGround.getZ() + 0.5 + aimOffsetZ;
            double dx = (steerGround.getX() + 0.5) - player.getX();
            double dz = (steerGround.getZ() + 0.5) - player.getZ();
            double horiz = Math.hypot(dx, dz);

            if (horiz > 0.22) {
                float moveYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
                float rel = Mth.wrapDegrees(moveYaw - player.getYRot());
                double rad = Math.toRadians(rel);
                applyClutchWasd(mc, Math.cos(rad), -Math.sin(rad));
            } else {
                clearClutchWasd(mc);
                HumanNavigator.releaseAllKeys(mc);
            }
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);

            // Evaluate pour BEFORE queuing any rotation on this tick so RotationFreeze never conflicts with pending mouse counts
            // and never allow 0-tick hotbar swap + pour on the same tick.
            double downSpeed = Math.max(0.0, -player.getDeltaMovement().y);
            double triggerHeight = Math.min(3.75, 2.75 + dropPourLeadOffset + downSpeed * (0.80 + dropPourLeadOffset * 0.35));
            boolean canPourThisTick = bucketHeldAtTickStart;
            if (!waterPlaced && canPourThisTick && clickCooldown <= 0 && wSlot >= 0 && heightLeft <= triggerHeight) {
                if (mc.hitResult instanceof BlockHitResult povHit
                        && povHit.getType() == HitResult.Type.BLOCK
                        && povHit.getDirection() == Direction.UP
                        && ReachCheck.isLiveHitWithinReach(player, level, povHit, false)) {
                    BlockPos hitPos = povHit.getBlockPos();
                    boolean yMatchesLanding = !isPlannedDescent || hitPos.getY() <= steerGround.getY() + 1;
                    if (yMatchesLanding && Math.hypot((hitPos.getX() + 0.5) - player.getX(), (hitPos.getZ() + 0.5) - player.getZ()) <= 1.35) {
                        InteractionResult res = HumanPlacer.performLegitUseItemOn(
                                mc, player, povHit, true, true, ClickArbiter.Source.WATER_CLUTCH);
                        if (res.consumesAction()) {
                            placedWaterPos = hitPos.above();
                            HumanRhythmEngine.recordAction(false);
                            clickCooldown = HumanRhythmEngine.exGaussianTicks(2.8, 0.55, 0.85, 2, 6);
                            return;
                        }
                    }
                }
            }

            // Aim smoothly downward onto an off-center point of the landing surface (only on non-click ticks)
            Vec3 eye = player.getEyePosition();
            Vec3 aimTarget = new Vec3(tx, steerGround.getY() + 1.0, tz);
            float[] ideal = computeAngles(eye, aimTarget);

            // Smooth urgency-scaled S-curve flick (avoids linear exponential proportional-gain tails while staying landing-safe)
            float urgency = (float) Mth.clamp((4.3 - heightLeft) / 2.7, 0.0, 1.0);
            float sUrgency = urgency * urgency * (3.0f - 2.0f * urgency);
            float dYaw = Mth.wrapDegrees(ideal[0] - player.getYRot());
            float dPitch = ideal[1] - player.getXRot();

            float pitchNorm = Mth.clamp(Math.abs(dPitch) / 48.0f, 0.0f, 1.0f);
            float yawNorm = Mth.clamp(Math.abs(dYaw) / 36.0f, 0.0f, 1.0f);
            float sPitchBell = 0.24f + 0.76f * (pitchNorm * (2.0f - pitchNorm));
            float sYawBell = 0.26f + 0.74f * (yawNorm * (2.0f - yawNorm));

            float maxPitchStep = (14.0f + sUrgency * 11.0f) * (0.86f + RNG.nextFloat() * 0.24f);
            float maxYawStep = (13.0f + sUrgency * 9.0f) * (0.86f + RNG.nextFloat() * 0.24f);

            float pitchFrac = (0.34f + sUrgency * 0.40f) * sPitchBell * (0.88f + RNG.nextFloat() * 0.24f);
            float yawFrac = (0.30f + sUrgency * 0.24f) * sYawBell * (0.88f + RNG.nextFloat() * 0.24f);

            float stepPitch = Mth.clamp(dPitch * pitchFrac, -maxPitchStep, maxPitchStep);
            // Subtle natural cross-axis wrist arc coupled to vertical dive velocity (dimensionless ratio)
            float wristCrossYaw = Math.abs(stepPitch) * HumanRhythmEngine.getWristBowRatio() * 0.14f;
            float stepYaw = Mth.clamp(dYaw * yawFrac + wristCrossYaw, -maxYawStep, maxYawStep);

            float nextYaw = player.getYRot() + stepYaw;
            float nextPitch = Mth.clamp(player.getXRot() + stepPitch, -90.0f, 90.0f);

            // Always interpolate via smooth render-frame mouse counts (zero 1-packet teleport snaps)
            HumanLookController.applyQuantizedRotation(player, nextYaw, nextPitch, true);
        }
    }

    private static void tickScoopWater(Minecraft mc, LocalPlayer player, ClientLevel level) {
        HumanNavigator.releaseAllKeys(mc);

        // Prefer the original bucket slot, or any empty bucket in the hotbar
        Inventory inv = player.getInventory();
        int emptySlot = (bucketSlot >= 0 && bucketSlot < 9 && inv.getItem(bucketSlot).is(Items.BUCKET))
                ? bucketSlot
                : findHotbarItem(inv, Items.BUCKET);
        if (emptySlot < 0 || phaseTicks > 45) {
            finishAndRestoreSlot(player);
            return;
        }
        // Never swap hotbar slot and scoop on the same tick
        if (inv.getSelectedSlot() != emptySlot) {
            HumanHotbarController.stepTowardSlot(player, emptySlot, false);
            return;
        }

        // Locate the source water block we placed
        if (placedWaterPos == null || !level.getFluidState(placedWaterPos).isSource()) {
            placedWaterPos = findNearbySourceWater(level, player.blockPosition());
        }
        if (placedWaterPos == null) {
            finishAndRestoreSlot(player);
            return;
        }

        // Aim onto the water source using the full multi-family HumanLookController trajectory (no proportional gain)
        Vec3 eye = player.getEyePosition();
        if (!scoopAimStarted) {
            Vec3 waterCenter = new Vec3(
                    placedWaterPos.getX() + 0.5 + (RNG.nextDouble() - 0.5) * 0.20,
                    placedWaterPos.getY() + 0.35,
                    placedWaterPos.getZ() + 0.5 + (RNG.nextDouble() - 0.5) * 0.20);
            HumanLookController.aimAt(waterCenter, 0.36);
            scoopAimStarted = true;
        }

        if (scoopDelayTicks > 0) {
            HumanLookController.tick(player);
            scoopDelayTicks--;
            return;
        }
        if (clickCooldown > 0) {
            HumanLookController.tick(player);
            return;
        }

        // Only scoop once aim has settled and movement is stationary (or floating in water), without queuing rotation on click tick
        boolean lookReady = (player.isInWater() || !player.onGround())
                ? HumanLookController.isAirborneTrackingReady()
                : HumanLookController.isFullySettled(2.5f);
        boolean stationaryReady = player.isInWater() || StationaryGate.isPlacementReady(player, false);
        if (lookReady && stationaryReady) {
            Vec3 lookVec = player.getViewVector(1.0f);
            double scoopReach = ReachCheck.getPlaceReach(4.5);
            BlockHitResult fluidHit = level.clip(new ClipContext(
                    eye, eye.add(lookVec.scale(scoopReach)), ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player
            ));
            if (fluidHit.getType() == HitResult.Type.BLOCK
                    && fluidHit.getBlockPos().equals(placedWaterPos)
                    && ReachCheck.isPointWithinFaceReach(eye, fluidHit.getLocation(), placedWaterPos,
                    level.getBlockState(placedWaterPos), level, fluidHit.getDirection(), scoopReach)) {
                InteractionResult res = HumanPlacer.performLegitUseItemOn(
                        mc, player, fluidHit, true, true, ClickArbiter.Source.WATER_CLUTCH);
                if (res.consumesAction()) {
                    HumanRhythmEngine.recordAction(false);
                    clickCooldown = HumanRhythmEngine.exGaussianTicks(4.6, 1.0, 1.6, 3, 10);
                    return;
                }
            }
        }
        HumanLookController.tick(player);
    }

    private static void tickFinishPause(Minecraft mc, LocalPlayer player) {
        HumanNavigator.releaseAllKeys(mc);
        // Curved lift with subtle natural yaw drift (never 0-yaw pitch-only linear lerp)
        HumanLookController.steerSmooth(player, postLandLiftYaw, postLandLiftPitch, 5.5f, 11.5f);
        if (--finishTicks <= 0) {
            if (previousSlot >= 0 && previousSlot < 9 && player.getInventory().getSelectedSlot() != previousSlot) {
                if (!HumanHotbarController.stepTowardSlot(player, previousSlot, false)) return;
            }
            stop(mc);
        }
    }

    private static void finishAndRestoreSlot(LocalPlayer player) {
        phase = Phase.FINISH_PAUSE;
        finishTicks = HumanRhythmEngine.exGaussianTicks(5.6, 1.3, 2.2, 4, 13);
        HumanRhythmEngine.recordRestTicks(finishTicks);
        postLandLiftPitch = 4.0f + RNG.nextFloat() * 19.0f;
        postLandLiftYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 18.0f;
    }

    private static void resetDropAimOffsets() {
        // Off-center aim distribution (avoids identical dead-center ~89.5° clicks on every landing)
        double rX = (RNG.nextDouble() - 0.5) * 0.44;
        double rZ = (RNG.nextDouble() - 0.5) * 0.44;
        if (Math.hypot(rX, rZ) < 0.08) {
            rX = Math.copySign(0.11 + RNG.nextDouble() * 0.10, rX >= 0 ? 1.0 : -1.0);
        }
        aimOffsetX = Mth.clamp(rX, -0.24, 0.24);
        aimOffsetZ = Mth.clamp(rZ, -0.24, 0.24);
        dropPourLeadOffset = (RNG.nextDouble() - 0.35) * 0.45;
        scoopAimStarted = false;
        clutchPrevW = false;
        clutchPrevS = false;
        clutchPrevA = false;
        clutchPrevD = false;
    }

    private static void applyClutchWasd(Minecraft mc, double fwd, double strafe) {
        clutchPrevW = clutchPrevW ? (fwd > 0.20) : (fwd > 0.38);
        clutchPrevS = clutchPrevS ? (fwd < -0.24) : (fwd < -0.44);
        clutchPrevA = clutchPrevA ? (strafe > 0.22) : (strafe > 0.40);
        clutchPrevD = clutchPrevD ? (strafe < -0.22) : (strafe < -0.40);
        mc.options.keyUp.setDown(clutchPrevW);
        mc.options.keyDown.setDown(clutchPrevS);
        mc.options.keyLeft.setDown(clutchPrevA);
        mc.options.keyRight.setDown(clutchPrevD);
    }

    private static void clearClutchWasd(Minecraft mc) {
        clutchPrevW = false;
        clutchPrevS = false;
        clutchPrevA = false;
        clutchPrevD = false;
    }

    // ---------------- Helpers ----------------

    private static BlockPos findLandingBlockBelow(ClientLevel level, LocalPlayer player) {
        int x = Mth.floor(player.getX());
        int z = Mth.floor(player.getZ());
        int startY = Mth.floor(player.getY() - 0.1);
        int minY = Math.max(level.getMinY(), startY - 64);
        for (int y = startY; y >= minY; y--) {
            BlockPos p = new BlockPos(x, y, z);
            if (!level.isLoaded(p)) return null;
            if (!level.getFluidState(p).isEmpty()) return null; // Already falling into water/lava
            VoxelShape shape = level.getBlockState(p).getCollisionShape(level, p);
            if (!shape.isEmpty()) {
                return p;
            }
        }
        return null;
    }

    private static BlockPos findSafeDropGround(ClientLevel level, BlockPos dropStart, int ledgeY) {
        for (int y = ledgeY - 1; y >= ledgeY - 65; y--) {
            BlockPos p = new BlockPos(dropStart.getX(), y, dropStart.getZ());
            BlockState st = level.getBlockState(p);
            if (!level.getFluidState(p).isEmpty()) {
                if (st.is(Blocks.WATER) && !HumanNavigator.isDownwardBubbleColumn(st)
                        && (HumanNavigator.isShallowSurfaceWaterSpot(level, p) || HumanNavigator.isSurfaceSwimSpot(level, p))) {
                    return p;
                }
                return null;
            }
            VoxelShape shape = st.getCollisionShape(level, p);
            if (!shape.isEmpty()) {
                if (st.is(Blocks.MAGMA_BLOCK) || st.is(Blocks.CACTUS) || st.is(Blocks.CAMPFIRE)
                        || st.is(Blocks.SOUL_CAMPFIRE) || st.is(Blocks.POINTED_DRIPSTONE) || st.is(Blocks.POWDER_SNOW)) {
                    return null;
                }
                if (!HumanNavigator.isWalkableSpot(level, p.above())) return null;
                return p;
            }
            if (!HumanNavigator.isPassableBlock(level, p)) return null;
        }
        return null;
    }

    private static boolean isCleanClutchLandingBlock(ClientLevel level, BlockPos p) {
        BlockState st = level.getBlockState(p);
        VoxelShape shape = st.getCollisionShape(level, p);
        if (shape.isEmpty() || shape.max(Direction.Axis.Y) < 0.85) return false;
        if (st.hasProperty(BlockStateProperties.WATERLOGGED)) return false;
        return !RedstonePlacementRules.isInteractiveBlock(st);
    }

    /**
     * Ensures no delicate redstone components (dust, repeaters, comparators, torches, rails, buttons, levers, carpets)
     * sit within a 5x5 around the landing spot so even under server lag, brief water placement NEVER washes anything away!
     */
    private static boolean isRedstoneFreeLandingZone(ClientLevel level, BlockPos landFeet) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos p = landFeet.offset(dx, dy, dz);
                    BlockState st = level.getBlockState(p);
                    if (st.isAir() || st.is(Blocks.SCAFFOLDING)) continue;
                    if (RedstonePlacementRules.isWaterWashable(st)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static BlockPos findNearbySourceWater(ClientLevel level, BlockPos center) {
        for (int dy = 0; dy >= -1; dy--) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos p = center.offset(dx, dy, dz);
                    if (level.getFluidState(p).isSource()) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    private static int findHotbarItem(Inventory inv, net.minecraft.world.item.Item item) {
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) return i;
        }
        return -1;
    }

    private static float[] computeAngles(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
        return new float[]{yaw, Mth.clamp(pitch, -90.0f, 90.0f)};
    }

    private static boolean isBadJump(BlockPos pos) {
        Long until = badJumpUntilTick.get(pos);
        return until != null && localTick < until;
    }
}
