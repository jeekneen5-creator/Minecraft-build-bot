package com.sleek.human;

import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.RotationFreeze;
import com.sleek.conformance.StationaryGate;
import com.sleek.survival.SurvivalSupplyManager;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * Human-like automatic Mending tool repair using Bottle o' Enchanting (XP bottles) in the
 * player's inventory, holding the damaged tool in the offhand like a real Minecraft player.
 *
 * Flow:
 * 1. Detects a Mending tool low in the red (below configured threshold) when XP bottles are available.
 * 2. Pulls XP bottles from bag to hotbar first if needed.
 * 3. Smoothly selects the damaged tool and presses the real swap-offhand keybind to move it into offhand.
 * 4. Looks down near the player's feet, selects XP bottles, and throws them at an organic human cadence
 *    (pulling extra stacks from the main bag if needed) until the offhand tool reaches ~96-100% full.
 * 5. Lets the final XP orbs absorb, switches back to the reserved tool slot, swaps the repaired tool
 *    cleanly back out of the offhand (restoring any prior offhand item), lifts gaze, and resumes digging.
 */
public final class XpBottleRepairController {
    private static final Random RNG = HumanRhythmEngine.getRng();

    private enum Phase {
        IDLE,
        EQUIP_OFFHAND,
        AIM_DOWN,
        THROW_XP,
        FETCH_XP,
        ABSORB_TAIL,
        UNEQUIP_OFFHAND,
        FINISH
    }

    private static Phase phase = Phase.IDLE;
    private static int repairToolSlot = -1;
    private static int previousSlot = -1;
    private static boolean swappedIntoOffhand = false;
    private static boolean toolInOffhand = false;
    private static boolean swapKeySent = false;
    private static int swapWaitTicks = 0;
    private static int swapRetries = 0;
    private static float targetDurabilityFrac = 0.98f;
    private static int phaseTicks = 0;
    private static int totalTicks = 0;
    private static int actionCooldown = 0;
    private static int burstUntilPause = 7;
    private static int damageAtLastGain = 0;
    private static int bottlesThrownSinceGain = 0;
    private static boolean zeroGainAborted = false;
    private static float liftYaw = 0f;
    private static float liftPitch = 12f;
    private static int finishTicks = 0;
    private static int shiftHoldTicks = 0;
    private static boolean pendingPostThrowDrift = false;
    private static float jitteredRepairThreshold = -1.0f;
    private static int jitteredMinRemUses = 35;
    private static int stopDamageMargin = 4;
    private static int absorbFullExitTicks = 4;
    private static long localTick = 0L;
    private static final Map<Integer, Long> unrepairableSlotUntilTick = new HashMap<>();

    private XpBottleRepairController() {}

    public static void tickClock() {
        localTick++;
    }

    public static boolean isActive() {
        return phase != Phase.IDLE;
    }

    /**
     * Returns the hotbar slot reserved for returning the mended tool from offhand (or -1 if idle).
     * SurvivalSupplyManager avoids placing refilled XP bottles into this slot during repair.
     */
    public static int getProtectedHotbarSlot() {
        return (phase != Phase.IDLE && repairToolSlot >= 0 && repairToolSlot < 9) ? repairToolSlot : -1;
    }

    public static String getStatusText() {
        return switch (phase) {
            case EQUIP_OFFHAND, AIM_DOWN, THROW_XP, FETCH_XP, ABSORB_TAIL, UNEQUIP_OFFHAND, FINISH -> "MENDING TOOL";
            case IDLE -> "IDLE";
        };
    }

    public static void reset(Minecraft mc) {
        if (mc != null && mc.options != null && phase != Phase.IDLE) {
            mc.options.keyShift.setDown(false);
        }
        phase = Phase.IDLE;
        repairToolSlot = -1;
        previousSlot = -1;
        swappedIntoOffhand = false;
        toolInOffhand = false;
        swapKeySent = false;
        swapWaitTicks = 0;
        swapRetries = 0;
        phaseTicks = 0;
        totalTicks = 0;
        actionCooldown = 0;
        burstUntilPause = 7;
        damageAtLastGain = 0;
        bottlesThrownSinceGain = 0;
        zeroGainAborted = false;
        finishTicks = 0;
        shiftHoldTicks = 0;
        pendingPostThrowDrift = false;
        jitteredRepairThreshold = -1.0f;
        jitteredMinRemUses = 28 + RNG.nextInt(17);
        stopDamageMargin = RNG.nextInt(9);
        absorbFullExitTicks = 3 + RNG.nextInt(5);
    }

    public static void clearHistory() {
        unrepairableSlotUntilTick.clear();
    }

    public static boolean hasMending(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        ItemEnchantments ench = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        for (Holder<Enchantment> holder : ench.keySet()) {
            if (holder.is(Enchantments.MENDING)) return true;
        }
        return false;
    }

    public static boolean isToolCriticallyLow(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.isDamageableItem()) return false;
        return (stack.getMaxDamage() - stack.getDamageValue()) <= 8;
    }

    /** Returns the latched per-cycle jittered repair threshold so AutoDigController never clips the upper tail. */
    public static float getActiveThreshold(float baseThreshold) {
        if (jitteredRepairThreshold < 0.0f || Math.abs(jitteredRepairThreshold - baseThreshold) > 0.055f) {
            jitteredRepairThreshold = Mth.clamp(
                    baseThreshold + (float) (RNG.nextGaussian() * 0.015), 0.06f, 0.30f);
            jitteredMinRemUses = 28 + RNG.nextInt(17);
        }
        return jitteredRepairThreshold;
    }

    public static boolean needsRepairNow(ItemStack stack, float thresholdFrac) {
        if (stack == null || stack.isEmpty() || !stack.isDamageableItem()) return false;
        int max = stack.getMaxDamage();
        if (max <= 0) return false;
        int rem = max - stack.getDamageValue();
        double frac = rem / (double) max;
        return frac <= thresholdFrac || rem <= jitteredMinRemUses;
    }

    /**
     * Checks whether the preferred tool slot (or any damaged Mending tool on the hotbar) needs
     * XP bottle repair and initiates an offhand mending cycle if XP bottles are available.
     * Returns {@code true} if repair (or a bag swap to fetch XP bottles) was started.
     */
    public static boolean tryStartRepairIfNeeded(Minecraft mc, LocalPlayer player, int preferredToolSlot) {
        if (mc == null || player == null || phase != Phase.IDLE) return false;
        SleekConfig cfg = SleekConfig.get();
        if (!cfg.autoXpRepair || player.hasInfiniteMaterials()) return false;
        if (!player.onGround() || player.isInWater()) return false;

        Inventory inv = player.getInventory();
        if (!SurvivalSupplyManager.hasItemInInventory(inv, Items.EXPERIENCE_BOTTLE)) return false;

        float activeThreshold = getActiveThreshold(cfg.xpRepairThreshold);

        int slotToFix = -1;
        if (preferredToolSlot >= 0 && preferredToolSlot < 9) {
            ItemStack pref = inv.getItem(preferredToolSlot);
            if (isCandidateRepairTool(preferredToolSlot, pref, activeThreshold)) {
                slotToFix = preferredToolSlot;
            }
        }
        if (slotToFix < 0) {
            for (int i = 0; i < 9; i++) {
                ItemStack st = inv.getItem(i);
                if (isCandidateRepairTool(i, st, activeThreshold)) {
                    slotToFix = i;
                    break;
                }
            }
        }
        if (slotToFix < 0) return false;

        // If XP bottles are only in the main bag, pull a stack onto the hotbar FIRST (before swapping to offhand)
        if (SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE) < 0) {
            return SurvivalSupplyManager.tryStartBagSwap(mc, Items.EXPERIENCE_BOTTLE);
        }

        // Start offhand mending sequence cleanly
        HumanPlacer.releaseAttackKey(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();

        repairToolSlot = slotToFix;
        previousSlot = inv.getSelectedSlot();
        swappedIntoOffhand = false;
        toolInOffhand = false;
        swapKeySent = false;
        swapWaitTicks = 0;
        swapRetries = 0;
        targetDurabilityFrac = 0.92f + RNG.nextFloat() * 0.08f; // 92%..100% natural "full or close enough" stop target
        stopDamageMargin = RNG.nextInt(9);
        absorbFullExitTicks = 3 + RNG.nextInt(5);
        damageAtLastGain = inv.getItem(repairToolSlot).getDamageValue();
        bottlesThrownSinceGain = 0;
        zeroGainAborted = false;
        pendingPostThrowDrift = false;
        burstUntilPause = 4 + RNG.nextInt(8);
        phase = Phase.EQUIP_OFFHAND;
        phaseTicks = 0;
        totalTicks = 0;
        actionCooldown = HumanRhythmEngine.exGaussianTicks(4.0, 1.0, 1.3, 3, 7);
        return true;
    }

    private static boolean isCandidateRepairTool(int slot, ItemStack stack, float threshold) {
        if (stack.isEmpty() || !stack.isDamageableItem() || !stack.has(DataComponents.TOOL)) return false;
        if (!hasMending(stack)) return false;
        Long blockedUntil = unrepairableSlotUntilTick.get(slot);
        if (blockedUntil != null && localTick < blockedUntil) return false;
        return needsRepairNow(stack, threshold);
    }

    private static boolean isMendingToolStack(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.isDamageableItem()
                && stack.has(DataComponents.TOOL) && hasMending(stack);
    }

    public static void tick(Minecraft mc) {
        if (phase == Phase.IDLE) return;
        if (mc == null || mc.player == null || mc.level == null) {
            reset(mc);
            return;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        Inventory inv = player.getInventory();
        phaseTicks++;
        totalTicks++;

        // Always keep movement keys clean while mending (SurvivalSupplyManager drives inventory screen in FETCH_XP)
        if (phase != Phase.FETCH_XP) {
            HumanNavigator.releaseAllKeys(mc);
        }
        if (actionCooldown > 0) {
            actionCooldown--;
        }

        // Safety abort if player fell off a ledge or overall mending cycle took too long —
        // ALWAYS unequip the pickaxe back out of the offhand first so it's never stranded there!
        boolean unsafeAir = !player.onGround() && phase != Phase.UNEQUIP_OFFHAND && phase != Phase.FINISH && phaseTicks > 12;
        boolean hardTimeout = totalTicks > 1400 && phase != Phase.UNEQUIP_OFFHAND && phase != Phase.FINISH;
        if (unsafeAir || hardTimeout) {
            beginUnequipOrFinish(mc, player);
            return;
        }

        switch (phase) {
            case EQUIP_OFFHAND -> tickEquipOffhand(mc, player, inv);
            case AIM_DOWN -> tickAimDown(mc, player, inv);
            case THROW_XP -> tickThrowXp(mc, player, level, inv);
            case FETCH_XP -> tickFetchXp(mc, player, inv);
            case ABSORB_TAIL -> tickAbsorbTail(mc, player);
            case UNEQUIP_OFFHAND -> tickUnequipOffhand(mc, player, inv);
            case FINISH -> tickFinish(mc, player, inv);
            case IDLE -> {}
        }
    }

    private static void tickEquipOffhand(Minecraft mc, LocalPlayer player, Inventory inv) {
        if (repairToolSlot < 0 || repairToolSlot >= 9) {
            beginFinish(mc, player);
            return;
        }

        // Check if our Mending tool has arrived in the offhand
        if (swapKeySent) {
            if (isMendingToolStack(player.getOffhandItem())) {
                toolInOffhand = true;
                swappedIntoOffhand = true;
                damageAtLastGain = player.getOffhandItem().getDamageValue();
                phase = Phase.AIM_DOWN;
                phaseTicks = 0;
                actionCooldown = HumanRhythmEngine.exGaussianTicks(3.6, 0.9, 1.2, 2, 7);
                aimDownAtFeet(player);
                return;
            }
            if (++swapWaitTicks <= 6) {
                return;
            }
            // Key press didn't take effect (e.g. lag or unbound key) — retry once, then bail cleanly
            swapKeySent = false;
            swapWaitTicks = 0;
            if (++swapRetries > 1) {
                unrepairableSlotUntilTick.put(repairToolSlot, localTick + 200L);
                beginFinish(mc, player);
                return;
            }
        }

        if (!isMendingToolStack(inv.getItem(repairToolSlot))) {
            beginFinish(mc, player);
            return;
        }

        if (inv.getSelectedSlot() != repairToolSlot) {
            HumanHotbarController.stepTowardSlot(player, repairToolSlot, false);
            actionCooldown = Math.max(actionCooldown, 2 + RNG.nextInt(3));
            return;
        }
        if (actionCooldown > 0) return;
        if (phaseTicks <= 15 && (!StationaryGate.isPlacementReady(player, false) || HumanLookController.hasPendingCounts())) {
            return;
        }

        if (ClickArbiter.tryAcquireClick(ClickArbiter.Source.XP_REPAIR, "swapOffhandIn")) {
            HumanLookController.clearPendingCounts();
            RotationFreeze.pin(player.getYRot(), player.getXRot());
            KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keySwapOffhand));
            swapKeySent = true;
            swapWaitTicks = 0;
            actionCooldown = HumanRhythmEngine.exGaussianTicks(2.4, 0.6, 0.8, 2, 5);
        }
    }

    private static void tickAimDown(Minecraft mc, LocalPlayer player, Inventory inv) {
        if (!isMendingToolStack(player.getOffhandItem())) {
            beginUnequipOrFinish(mc, player);
            return;
        }

        HumanLookController.tick(player);

        // Simultaneously scroll to XP bottles while pitching gaze downward like a real player
        int xpSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE);
        if (xpSlot < 0) {
            if (SurvivalSupplyManager.hasItemInInventory(inv, Items.EXPERIENCE_BOTTLE)) {
                startFetchXp(mc);
            } else {
                beginUnequipOrFinish(mc, player);
            }
            return;
        }
        if (inv.getSelectedSlot() != xpSlot) {
            HumanHotbarController.stepTowardSlot(player, xpSlot, false);
            actionCooldown = Math.max(actionCooldown, 2 + RNG.nextInt(3));
            return;
        }

        if (actionCooldown > 0) return;

        int aimTimeout = Math.max(24, HumanLookController.getPlannedSwingTicks() + 5);
        if (HumanLookController.isFullySettled(2.8f)
                || player.getXRot() >= 70.0f
                || (!HumanLookController.isSwingInProgress() && phaseTicks > aimTimeout)) {
            phase = Phase.THROW_XP;
            phaseTicks = 0;
            actionCooldown = HumanRhythmEngine.exGaussianTicks(1.8, 0.5, 0.7, 1, 4);
        }
    }

    private static void tickThrowXp(Minecraft mc, LocalPlayer player, ClientLevel level, Inventory inv) {
        ItemStack offhand = player.getOffhandItem();
        if (!isMendingToolStack(offhand)) {
            beginUnequipOrFinish(mc, player);
            return;
        }

        // Track live durability gains directly on the offhand pickaxe!
        int curDamage = offhand.getDamageValue();
        int max = Math.max(1, offhand.getMaxDamage());
        float curFrac = (max - curDamage) / (float) max;
        if (curDamage < damageAtLastGain) {
            damageAtLastGain = curDamage;
            bottlesThrownSinceGain = 0;
        }

        // Done once full or close to full (~92-100%, or within varied damage margin)!
        if (curDamage <= stopDamageMargin || curFrac >= targetDurabilityFrac) {
            startAbsorbTail(mc, false);
            return;
        }

        // Guard against wasting XP if tool isn't gaining durability at all (e.g. Mending disabled or armor soaked 14 straight)
        if (bottlesThrownSinceGain >= 14) {
            startAbsorbTail(mc, true);
            return;
        }

        // Ensure XP bottles are on hotbar; if current stack emptied, pull next stack from bag while keeping tool in offhand!
        int xpSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE);
        if (xpSlot < 0) {
            if (SurvivalSupplyManager.hasItemInInventory(inv, Items.EXPERIENCE_BOTTLE)) {
                startFetchXp(mc);
            } else {
                startAbsorbTail(mc, false);
            }
            return;
        }

        if (inv.getSelectedSlot() != xpSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, xpSlot, false)) return;
            actionCooldown = Math.max(actionCooldown, HumanRhythmEngine.exGaussianTicks(2.0, 0.5, 0.8, 1, 4));
            return;
        }

        // Prevent accidentally opening a chest/crafting table/hopper underfoot while throwing XP bottles,
        // holding Shift for a natural 3-7 tick window instead of 1-tick snap-toggling
        boolean lookingAtInteractive = mc.hitResult instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && RedstonePlacementRules.isInteractiveBlock(level.getBlockState(bhr.getBlockPos()));
        if (lookingAtInteractive) {
            shiftHoldTicks = Math.max(shiftHoldTicks, 3 + RNG.nextInt(5));
        }
        if (shiftHoldTicks > 0) {
            mc.options.keyShift.setDown(true);
            shiftHoldTicks--;
        } else {
            mc.options.keyShift.setDown(false);
        }

        if (actionCooldown > 0) {
            if (pendingPostThrowDrift) {
                pendingPostThrowDrift = false;
                float driftYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 11.0f;
                float driftPitch = Mth.clamp(player.getXRot() + (RNG.nextFloat() * 2f - 1f) * 5.0f, 67.0f, 83.0f);
                HumanLookController.steerSmooth(player, driftYaw, driftPitch, 2.6f, 3.0f);
            } else {
                HumanLookController.tick(player);
            }
            return;
        }

        // Ensure gaze is genuinely pitched downward toward feet before throwing
        if (player.getXRot() < 64.0f) {
            aimDownAtFeet(player);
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

        InteractionResult res = HumanPlacer.performLegitUseItemOn(
                mc, player, null, true, false, ClickArbiter.Source.XP_REPAIR);
        if (res.consumesAction()) {
            bottlesThrownSinceGain++;
            burstUntilPause--;
            HumanRhythmEngine.recordAction(true);
            if (burstUntilPause <= 0) {
                // Natural "check durability bar" micro-pause every 4-11 bottles; defer hand drift to the next tick off the click!
                burstUntilPause = 4 + RNG.nextInt(8);
                actionCooldown = HumanRhythmEngine.exGaussianTicks(9.5, 2.2, 2.8, 6, 16);
                pendingPostThrowDrift = RNG.nextFloat() < 0.68f;
            } else {
                actionCooldown = HumanRhythmEngine.exGaussianTicks(3.1, 0.95, 1.3, 2, 7);
            }
        } else {
            HumanLookController.tick(player);
        }
    }

    private static void startFetchXp(Minecraft mc) {
        shiftHoldTicks = 0;
        if (mc != null && mc.options != null) {
            mc.options.keyShift.setDown(false);
        }
        phase = Phase.FETCH_XP;
        phaseTicks = 0;
        if (!SurvivalSupplyManager.tryStartBagSwap(mc, Items.EXPERIENCE_BOTTLE)) {
            startAbsorbTail(mc, false);
        }
    }

    private static void tickFetchXp(Minecraft mc, LocalPlayer player, Inventory inv) {
        if (SurvivalSupplyManager.isBusy()) {
            SurvivalSupplyManager.tick(mc);
            return;
        }
        int xpSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE);
        if (xpSlot >= 0 && isMendingToolStack(player.getOffhandItem())) {
            phase = Phase.AIM_DOWN;
            phaseTicks = 0;
            aimDownAtFeet(player);
            actionCooldown = HumanRhythmEngine.exGaussianTicks(2.0, 0.5, 0.7, 1, 4);
        } else {
            startAbsorbTail(mc, false);
        }
    }

    private static void startAbsorbTail(Minecraft mc, boolean fromZeroGain) {
        shiftHoldTicks = 0;
        if (mc != null && mc.options != null) {
            mc.options.keyShift.setDown(false);
        }
        zeroGainAborted = fromZeroGain;
        phase = Phase.ABSORB_TAIL;
        phaseTicks = 0;
        actionCooldown = fromZeroGain
                ? HumanRhythmEngine.exGaussianTicks(18.0, 3.0, 4.0, 14, 26)
                : HumanRhythmEngine.exGaussianTicks(10.0, 2.2, 3.0, 6, 16);
    }

    private static void tickAbsorbTail(Minecraft mc, LocalPlayer player) {
        ItemStack offhand = player.getOffhandItem();
        if (isMendingToolStack(offhand)) {
            int curDmg = offhand.getDamageValue();
            if (curDmg < damageAtLastGain) {
                damageAtLastGain = curDmg;
                bottlesThrownSinceGain = 0;
                if (zeroGainAborted) {
                    // Delayed XP orbs landed — keep mending!
                    zeroGainAborted = false;
                    int max = Math.max(1, offhand.getMaxDamage());
                    float curFrac = (max - curDmg) / (float) max;
                    if (curDmg > stopDamageMargin && curFrac < targetDurabilityFrac
                            && SurvivalSupplyManager.hasItemInInventory(player.getInventory(), Items.EXPERIENCE_BOTTLE)) {
                        phase = Phase.AIM_DOWN;
                        phaseTicks = 0;
                        aimDownAtFeet(player);
                        actionCooldown = 2;
                        return;
                    }
                }
            }
            // Fully repaired to 100% — take pickaxe out of offhand after varied visual reaction beat!
            if (curDmg == 0 && phaseTicks >= absorbFullExitTicks) {
                beginUnequipOrFinish(mc, player);
                return;
            }
        }

        HumanLookController.tickIdleOrEating(player, false);
        if (actionCooldown > 0) return;

        if (zeroGainAborted && repairToolSlot >= 0) {
            unrepairableSlotUntilTick.put(repairToolSlot, localTick + 1200L);
        }
        beginUnequipOrFinish(mc, player);
    }

    private static void beginUnequipOrFinish(Minecraft mc, LocalPlayer player) {
        shiftHoldTicks = 0;
        if (mc != null && mc.options != null) {
            mc.options.keyShift.setDown(false);
        }
        if (swappedIntoOffhand && toolInOffhand && repairToolSlot >= 0 && repairToolSlot < 9
                && isMendingToolStack(player.getOffhandItem())) {
            phase = Phase.UNEQUIP_OFFHAND;
            phaseTicks = 0;
            swapKeySent = false;
            swapWaitTicks = 0;
            swapRetries = 0;
            actionCooldown = HumanRhythmEngine.exGaussianTicks(2.0, 0.5, 0.7, 1, 4);
        } else {
            beginFinish(mc, player);
        }
    }

    private static void tickUnequipOffhand(Minecraft mc, LocalPlayer player, Inventory inv) {
        if (repairToolSlot < 0 || repairToolSlot >= 9) {
            beginFinish(mc, player);
            return;
        }

        if (swapKeySent) {
            if (isMendingToolStack(inv.getItem(repairToolSlot)) || !isMendingToolStack(player.getOffhandItem())) {
                toolInOffhand = false;
                swappedIntoOffhand = false;
                beginFinish(mc, player);
                return;
            }
            if (++swapWaitTicks <= 6) {
                return;
            }
            swapKeySent = false;
            swapWaitTicks = 0;
            if (++swapRetries > 2) {
                beginFinish(mc, player);
                return;
            }
        }

        if (inv.getSelectedSlot() != repairToolSlot) {
            HumanHotbarController.stepTowardSlot(player, repairToolSlot, false);
            actionCooldown = Math.max(actionCooldown, 2 + RNG.nextInt(3));
            return;
        }
        if (actionCooldown > 0) return;
        if (phaseTicks <= 15 && (!StationaryGate.isPlacementReady(player, false) || HumanLookController.hasPendingCounts())) {
            return;
        }

        if (ClickArbiter.tryAcquireClick(ClickArbiter.Source.XP_REPAIR, "swapOffhandOut")) {
            HumanLookController.clearPendingCounts();
            RotationFreeze.pin(player.getYRot(), player.getXRot());
            KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keySwapOffhand));
            swapKeySent = true;
            swapWaitTicks = 0;
            actionCooldown = HumanRhythmEngine.exGaussianTicks(2.0, 0.5, 0.7, 1, 4);
        }
    }

    private static void beginFinish(Minecraft mc, LocalPlayer player) {
        shiftHoldTicks = 0;
        if (mc != null && mc.options != null) {
            mc.options.keyShift.setDown(false);
        }
        phase = Phase.FINISH;
        phaseTicks = 0;
        finishTicks = HumanRhythmEngine.exGaussianTicks(6.0, 1.4, 2.0, 4, 12);
        HumanRhythmEngine.recordRestTicks(finishTicks);
        liftYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 16.0f;
        liftPitch = 14.0f + RNG.nextFloat() * 16.0f;
        HumanLookController.clear();
    }

    private static void tickFinish(Minecraft mc, LocalPlayer player, Inventory inv) {
        HumanLookController.steerSmooth(player, liftYaw, liftPitch, 4.8f, 9.0f);
        if (--finishTicks <= 0) {
            int returnSlot = (repairToolSlot >= 0 && repairToolSlot < 9) ? repairToolSlot : previousSlot;
            if (returnSlot >= 0 && returnSlot < 9 && inv.getSelectedSlot() != returnSlot) {
                if (!HumanHotbarController.stepTowardSlot(player, returnSlot, false)) return;
            }
            reset(mc);
        }
    }

    private static void aimDownAtFeet(LocalPlayer player) {
        // Imperfect human downward ground glance (varied angle & distance around feet, never locked cardinal yaw!)
        double angle = Math.toRadians(player.getYRot() + 90.0 + (RNG.nextDouble() * 2.0 - 1.0) * 35.0);
        double dist = 0.22 + RNG.nextDouble() * 0.42;
        double offX = Math.cos(angle) * dist;
        double offZ = Math.sin(angle) * dist;
        Vec3 footTarget = new Vec3(player.getX() + offX, player.getY() + 0.02, player.getZ() + offZ);
        HumanLookController.aimAt(footTarget, 0.26 + RNG.nextDouble() * 0.12);
    }
}
