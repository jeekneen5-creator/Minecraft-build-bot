package com.sleek.human;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.Random;

/**
 * Humanizes hotbar slot selection so item/tool switching mixes realistic mouse-wheel
 * scrolling across adjacent slots, occasional ±1 number-key overshoots + quick
 * corrections, and natural direct hotbar key presses.
 */
public final class HumanHotbarController {
    private static final Random RNG = new Random();

    private static int activeGoalSlot = -1;
    private static int scrollDir = 0;
    private static int stepCooldownTicks = 0;
    private static boolean overshootPending = false;
    private static int overshootHoldTicks = 0;

    private HumanHotbarController() {}

    public static void reset() {
        activeGoalSlot = -1;
        scrollDir = 0;
        stepCooldownTicks = 0;
        overshootPending = false;
        overshootHoldTicks = 0;
    }

    public static boolean stepTowardSlot(LocalPlayer player, int targetSlot) {
        return stepTowardSlot(player, targetSlot, false);
    }

    /**
     * Advances toward {@code targetSlot}. Returns {@code true} once the player holds
     * {@code targetSlot} cleanly; {@code false} while still scrolling or recovering from a brief overshoot.
     */
    public static boolean stepTowardSlot(LocalPlayer player, int targetSlot, boolean urgent) {
        if (player == null || targetSlot < 0 || targetSlot >= 9) return false;
        Inventory inv = player.getInventory();
        int cur = inv.getSelectedSlot();

        if (urgent) {
            if (cur != targetSlot) {
                inv.setSelectedSlot(targetSlot);
            }
            reset();
            return true;
        }

        if (cur == targetSlot && (!overshootPending || overshootHoldTicks <= 0)) {
            reset();
            return true;
        }

        if (targetSlot != activeGoalSlot) {
            reset();
            activeGoalSlot = targetSlot;

            int linear = targetSlot - cur;
            int wrapDist = linear > 4 ? linear - 9 : (linear < -4 ? linear + 9 : linear);
            int absDist = Math.abs(wrapDist);

            // Occasional harmless ±1 number-key slip followed by natural correction (mostly on hotkey-reachable slots)
            float slipChance = targetSlot <= 4 ? 0.075f : 0.045f;
            if (RNG.nextFloat() < slipChance) {
                int delta = RNG.nextBoolean() ? 1 : -1;
                int adj = Math.clamp(targetSlot + delta, 0, 8);
                if (adj == targetSlot || adj == cur) {
                    adj = Math.clamp(targetSlot - delta, 0, 8);
                }
                if (adj != targetSlot && adj != cur && isSafeTempPreviewSlot(inv.getItem(adj))) {
                    inv.setSelectedSlot(adj);
                    overshootPending = true;
                    overshootHoldTicks = HumanLookController.logNormalTicks(3.0, 0.35, 2, 6);
                    return false;
                }
            }

            // Realistic per-slot habit: slots 0..4 favor direct hotkeys (~78%), slots 5..8 favor mouse wheel (~68%)
            float scrollPref = (targetSlot >= 5) ? 0.68f : 0.22f;
            if (absDist >= 2 && RNG.nextFloat() < scrollPref) {
                scrollDir = Integer.signum(wrapDist);
                int notches = (absDist >= 3 && RNG.nextFloat() < 0.34f) ? 2 : 1;
                int next = Math.floorMod(cur + scrollDir * notches, 9);
                inv.setSelectedSlot(next);
                if (next == targetSlot) {
                    reset();
                    return true;
                }
                float rGap = RNG.nextFloat();
                stepCooldownTicks = rGap < 0.45f ? 0 : (rGap < 0.82f ? 1 : 2);
                return false;
            }

            // Direct hotkey switch (or 1-slot scroll nudge)
            inv.setSelectedSlot(targetSlot);
            reset();
            return true;
        }

        if (overshootPending) {
            if (overshootHoldTicks > 0) {
                overshootHoldTicks--;
                return false;
            }
            inv.setSelectedSlot(targetSlot);
            reset();
            return true;
        }

        if (stepCooldownTicks > 0) {
            stepCooldownTicks--;
            return false;
        }

        int linear = targetSlot - cur;
        int wrapDist = linear > 4 ? linear - 9 : (linear < -4 ? linear + 9 : linear);
        int absRem = Math.abs(wrapDist);
        int dir = scrollDir != 0 ? scrollDir : Integer.signum(wrapDist);
        scrollDir = dir;
        int notches = (absRem >= 2 && RNG.nextFloat() < 0.34f) ? Math.min(2, absRem) : 1;
        int next = Math.floorMod(cur + dir * notches, 9);
        inv.setSelectedSlot(next);
        if (next == targetSlot) {
            reset();
            return true;
        }
        float rGap = RNG.nextFloat();
        stepCooldownTicks = rGap < 0.45f ? 0 : (rGap < 0.82f ? 1 : 2);
        return false;
    }

    private static boolean isSafeTempPreviewSlot(ItemStack stack) {
        if (stack.isEmpty()) return true;
        Item item = stack.getItem();
        return item != Items.LAVA_BUCKET
                && item != Items.FLINT_AND_STEEL
                && item != Items.TNT
                && item != Items.ENDER_PEARL
                && item != Items.CHORUS_FRUIT
                && item != Items.FIRE_CHARGE
                && item != Items.POTION
                && item != Items.SPLASH_POTION
                && item != Items.LINGERING_POTION;
    }
}
