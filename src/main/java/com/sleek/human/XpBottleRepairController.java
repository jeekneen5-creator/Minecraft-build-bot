package com.sleek.human;

import com.sleek.config.SleekConfig;
import com.sleek.conformance.ClickArbiter;
import com.sleek.conformance.StationaryGate;
import com.sleek.survival.SurvivalSupplyManager;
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
 * Human-like automatic Mending tool repair using Bottle o' Enchanting (XP bottles) already in the
 * player's inventory.
 *
 * Flow:
 * 1. Detects a Mending tool below the configured durability threshold (only if XP bottles are in inventory).
 * 2. Pulls XP bottles from bag to hotbar via SurvivalSupplyManager if needed.
 * 3. Smoothly looks down near the player's feet, throws an ex-Gaussian burst of 3-6 XP bottles,
 *    immediately switches back to the damaged tool while XP orbs absorb, and repeats until the tool
 *    reaches a randomized human target durability (~88-98%) or XP bottles run out.
 * 4. Verifies actual durability gain per burst so XP bottles are never wasted on non-mending tools.
 */
public final class XpBottleRepairController {
    private static final Random RNG = HumanRhythmEngine.getRng();

    private enum Phase { IDLE, AIM_DOWN, THROW_BURST, ABSORB_HOLD, FINISH }

    private static Phase phase = Phase.IDLE;
    private static int repairToolSlot = -1;
    private static int previousSlot = -1;
    private static float targetDurabilityFrac = 0.94f;
    private static int phaseTicks = 0;
    private static int actionCooldown = 0;
    private static int bottlesLeftInBurst = 0;
    private static int damageBeforeBurst = 0;
    private static int zeroGainBursts = 0;
    private static float liftYaw = 0f;
    private static float liftPitch = 12f;
    private static int finishTicks = 0;
    private static long localTick = 0L;
    private static final Map<Integer, Long> unrepairableSlotUntilTick = new HashMap<>();

    private XpBottleRepairController() {}

    public static void tickClock() {
        localTick++;
    }

    public static boolean isActive() {
        return phase != Phase.IDLE;
    }

    public static String getStatusText() {
        return switch (phase) {
            case AIM_DOWN, THROW_BURST, ABSORB_HOLD, FINISH -> "REPAIRING TOOL";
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
        phaseTicks = 0;
        actionCooldown = 0;
        bottlesLeftInBurst = 0;
        damageBeforeBurst = 0;
        zeroGainBursts = 0;
        finishTicks = 0;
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

    public static boolean needsRepairNow(ItemStack stack, float thresholdFrac) {
        if (stack == null || stack.isEmpty() || !stack.isDamageableItem()) return false;
        int max = stack.getMaxDamage();
        if (max <= 0) return false;
        int rem = max - stack.getDamageValue();
        double frac = rem / (double) max;
        return frac <= thresholdFrac || rem <= 35;
    }

    /**
     * Checks whether the preferred tool slot (or any damaged Mending tool on the hotbar) needs
     * XP bottle repair and initiates a repair cycle if XP bottles are available in the inventory.
     * Returns {@code true} if repair (or a bag swap to fetch XP bottles) was started.
     */
    public static boolean tryStartRepairIfNeeded(Minecraft mc, LocalPlayer player, int preferredToolSlot) {
        if (mc == null || player == null || phase != Phase.IDLE) return false;
        SleekConfig cfg = SleekConfig.get();
        if (!cfg.autoXpRepair || player.hasInfiniteMaterials()) return false;
        if (!player.onGround() || player.isInWater()) return false;

        Inventory inv = player.getInventory();
        if (!SurvivalSupplyManager.hasItemInInventory(inv, Items.EXPERIENCE_BOTTLE)) return false;

        int slotToFix = -1;
        if (preferredToolSlot >= 0 && preferredToolSlot < 9) {
            ItemStack pref = inv.getItem(preferredToolSlot);
            if (isCandidateRepairTool(preferredToolSlot, pref, cfg.xpRepairThreshold)) {
                slotToFix = preferredToolSlot;
            }
        }
        if (slotToFix < 0) {
            for (int i = 0; i < 9; i++) {
                ItemStack st = inv.getItem(i);
                if (isCandidateRepairTool(i, st, cfg.xpRepairThreshold)) {
                    slotToFix = i;
                    break;
                }
            }
        }
        if (slotToFix < 0) return false;

        // If XP bottles are only in main inventory, pull a stack to hotbar first via SurvivalSupplyManager
        if (SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE) < 0) {
            return SurvivalSupplyManager.tryStartBagSwap(mc, Items.EXPERIENCE_BOTTLE);
        }

        // Start repair sequence cleanly
        HumanPlacer.releaseAttackKey(mc);
        HumanNavigator.stop(mc);
        HumanLookController.clear();

        repairToolSlot = slotToFix;
        previousSlot = inv.getSelectedSlot();
        targetDurabilityFrac = 0.88f + RNG.nextFloat() * 0.10f; // 88%..98% organic stop target
        zeroGainBursts = 0;
        damageBeforeBurst = inv.getItem(repairToolSlot).getDamageValue();
        phase = Phase.AIM_DOWN;
        phaseTicks = 0;
        actionCooldown = HumanRhythmEngine.exGaussianTicks(2.5, 0.7, 1.0, 1, 6);
        aimDownAtFeet(player);
        return true;
    }

    private static boolean isCandidateRepairTool(int slot, ItemStack stack, float threshold) {
        if (stack.isEmpty() || !stack.isDamageableItem() || !stack.has(DataComponents.TOOL)) return false;
        if (!hasMending(stack)) return false;
        Long blockedUntil = unrepairableSlotUntilTick.get(slot);
        if (blockedUntil != null && localTick < blockedUntil) return false;
        return needsRepairNow(stack, threshold);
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

        // Safety abort if player took off into air / fell / timed out
        if (!player.onGround() && phase != Phase.FINISH && phaseTicks > 12) {
            beginFinish(mc, player);
            return;
        }
        if (phaseTicks > 260) {
            beginFinish(mc, player);
            return;
        }

        HumanNavigator.releaseAllKeys(mc);
        if (actionCooldown > 0) {
            actionCooldown--;
        }

        ItemStack toolStack = (repairToolSlot >= 0 && repairToolSlot < 9) ? inv.getItem(repairToolSlot) : ItemStack.EMPTY;
        if (phase != Phase.FINISH && (toolStack.isEmpty() || !toolStack.isDamageableItem())) {
            beginFinish(mc, player);
            return;
        }

        switch (phase) {
            case AIM_DOWN -> tickAimDown(mc, player, inv);
            case THROW_BURST -> tickThrowBurst(mc, player, level, inv, toolStack);
            case ABSORB_HOLD -> tickAbsorbHold(mc, player, inv, toolStack);
            case FINISH -> tickFinish(mc, player, inv);
            case IDLE -> {}
        }
    }

    private static void tickAimDown(Minecraft mc, LocalPlayer player, Inventory inv) {
        HumanLookController.tick(player);
        if (actionCooldown > 0) return;

        int aimTimeout = Math.max(26, HumanLookController.getPlannedSwingTicks() + 5);
        if (HumanLookController.isFullySettled(2.4f)
                || (!HumanLookController.isSwingInProgress() && phaseTicks > aimTimeout)) {
            int xpSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE);
            if (xpSlot < 0) {
                beginFinish(mc, player);
                return;
            }
            ItemStack tool = inv.getItem(repairToolSlot);
            damageBeforeBurst = tool.getDamageValue();
            int missingDur = tool.getDamageValue();
            // Scale burst size naturally with how much durability is missing (3..7 bottles per burst)
            int maxBurst = missingDur > 120 ? 7 : (missingDur > 50 ? 5 : 3);
            bottlesLeftInBurst = Math.min(maxBurst, HumanRhythmEngine.exGaussianTicks(maxBurst - 1.2, 0.9, 1.0, 2, maxBurst));
            phase = Phase.THROW_BURST;
            phaseTicks = 0;
            actionCooldown = HumanRhythmEngine.exGaussianTicks(2.0, 0.6, 0.8, 1, 5);
        }
    }

    private static void tickThrowBurst(Minecraft mc, LocalPlayer player, ClientLevel level, Inventory inv, ItemStack toolStack) {
        int xpSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE);
        if (xpSlot < 0 || bottlesLeftInBurst <= 0) {
            mc.options.keyShift.setDown(false);
            phase = Phase.ABSORB_HOLD;
            phaseTicks = 0;
            actionCooldown = HumanRhythmEngine.exGaussianTicks(22.0, 4.2, 5.5, 16, 36);
            HumanRhythmEngine.recordRestTicks(actionCooldown / 2);
            return;
        }

        if (inv.getSelectedSlot() != xpSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, xpSlot, false)) return;
            actionCooldown = Math.max(actionCooldown, HumanRhythmEngine.exGaussianTicks(2.2, 0.6, 0.9, 1, 5));
            return;
        }

        // Prevent accidentally opening a chest/crafting table/hopper underfoot while throwing XP bottles
        boolean lookingAtInteractive = mc.hitResult instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && RedstonePlacementRules.isInteractiveBlock(level.getBlockState(bhr.getBlockPos()));
        mc.options.keyShift.setDown(lookingAtInteractive);

        if (actionCooldown > 0) {
            HumanLookController.tick(player);
            return;
        }

        // Ensure gaze is genuinely pitched downward before throwing
        if (player.getXRot() < 62.0f) {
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
            bottlesLeftInBurst--;
            HumanRhythmEngine.recordAction(true);
            actionCooldown = HumanRhythmEngine.exGaussianTicks(3.2, 0.85, 1.2, 2, 7);
        } else {
            HumanLookController.tick(player);
        }
    }

    private static void tickAbsorbHold(Minecraft mc, LocalPlayer player, Inventory inv, ItemStack toolStack) {
        mc.options.keyShift.setDown(false);
        // Hold the damaged Mending tool in main hand so incoming XP orbs repair it!
        if (inv.getSelectedSlot() != repairToolSlot) {
            if (!HumanHotbarController.stepTowardSlot(player, repairToolSlot, false)) return;
        }

        // Subtle organic gaze drift while waiting for XP orbs to fly in
        if (phaseTicks == 6 && RNG.nextFloat() < 0.65f) {
            float slightYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 14.0f;
            float slightPitch = Mth.clamp(player.getXRot() - (4.0f + RNG.nextFloat() * 10.0f), 48.0f, 82.0f);
            HumanLookController.steerSmooth(player, slightYaw, slightPitch, 4.0f, 4.5f);
        } else if (phaseTicks == 16 && RNG.nextFloat() < 0.45f) {
            float slightYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 9.0f;
            float slightPitch = Mth.clamp(player.getXRot() - (3.0f + RNG.nextFloat() * 8.0f), 32.0f, 74.0f);
            HumanLookController.steerSmooth(player, slightYaw, slightPitch, 3.2f, 4.0f);
        }

        // Check if repaired early!
        int max = Math.max(1, toolStack.getMaxDamage());
        float curFrac = (max - toolStack.getDamageValue()) / (float) max;
        if (curFrac >= targetDurabilityFrac || toolStack.getDamageValue() <= 6) {
            beginFinish(mc, player);
            return;
        }

        if (actionCooldown > 0) return;

        // Evaluate whether the burst actually mended the tool
        int curDamage = toolStack.getDamageValue();
        if (curDamage >= damageBeforeBurst) {
            zeroGainBursts++;
            if (zeroGainBursts >= 2) {
                // Tool didn't mend (e.g. Mending disabled or armor absorbed everything repeatedly) — stop wasting XP!
                unrepairableSlotUntilTick.put(repairToolSlot, localTick + 1200L);
                beginFinish(mc, player);
                return;
            }
        } else {
            zeroGainBursts = 0;
        }

        // Pull more XP bottles from bag if the hotbar stack ran dry
        int xpSlot = SurvivalSupplyManager.findHotbarItem(inv, Items.EXPERIENCE_BOTTLE);
        if (xpSlot < 0) {
            if (SurvivalSupplyManager.hasItemInInventory(inv, Items.EXPERIENCE_BOTTLE)) {
                beginFinish(mc, player); // Let outer tick trigger SurvivalSupplyManager bag swap cleanly
            } else {
                beginFinish(mc, player);
            }
            return;
        }

        // Continue with next natural burst
        damageBeforeBurst = curDamage;
        int missingDur = curDamage;
        int maxBurst = missingDur > 120 ? 7 : (missingDur > 50 ? 5 : 3);
        bottlesLeftInBurst = Math.min(maxBurst, HumanRhythmEngine.exGaussianTicks(maxBurst - 1.1, 0.9, 1.1, 2, maxBurst));
        phase = Phase.AIM_DOWN;
        phaseTicks = 0;
        aimDownAtFeet(player);
        actionCooldown = HumanRhythmEngine.exGaussianTicks(2.5, 0.7, 1.0, 1, 6);
    }

    private static void beginFinish(Minecraft mc, LocalPlayer player) {
        if (mc != null && mc.options != null) {
            mc.options.keyShift.setDown(false);
        }
        phase = Phase.FINISH;
        phaseTicks = 0;
        finishTicks = HumanRhythmEngine.exGaussianTicks(5.2, 1.2, 1.8, 3, 11);
        HumanRhythmEngine.recordRestTicks(finishTicks);
        liftYaw = player.getYRot() + (RNG.nextFloat() * 2f - 1f) * 14.0f;
        liftPitch = 6.0f + RNG.nextFloat() * 14.0f;
        HumanLookController.clear();
    }

    private static void tickFinish(Minecraft mc, LocalPlayer player, Inventory inv) {
        HumanLookController.steerSmooth(player, liftYaw, liftPitch, 5.5f, 10.5f);
        if (--finishTicks <= 0) {
            if (previousSlot >= 0 && previousSlot < 9 && inv.getSelectedSlot() != previousSlot) {
                if (!HumanHotbarController.stepTowardSlot(player, previousSlot, false)) return;
            }
            reset(mc);
        }
    }

    private static void aimDownAtFeet(LocalPlayer player) {
        double offX = (RNG.nextDouble() * 2.0 - 1.0) * 0.36;
        double offZ = (RNG.nextDouble() * 2.0 - 1.0) * 0.36;
        if (Math.hypot(offX, offZ) < 0.08) {
            offX = Math.copySign(0.14 + RNG.nextDouble() * 0.12, RNG.nextBoolean() ? 1.0 : -1.0);
        }
        Vec3 footTarget = new Vec3(player.getX() + offX, player.getY() + 0.02, player.getZ() + offZ);
        HumanLookController.aimAt(footTarget, 0.38);
    }
}
