package com.sleek.human;

import com.sleek.config.SleekConfig;
import com.sleek.human.core.DigPlannerMath;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.Random;

/**
 * Humanizes hotbar slot selection with session-consistent mouse-wheel vs hotkey habits,
 * realistic scroll-wheel momentum & deceleration, occasional ±1 key/scroll overshoots with
 * ex-Gaussian correction beats, and finger-reach latency for far hotbar keys.
 */
public final class HumanHotbarController {
    private static final Random RNG = HumanRhythmEngine.getRng();

    private static int activeGoalSlot = -1;
    private static int scrollDir = 0;
    private static int stepCooldownTicks = 0;
    private static int scrollStepsTaken = 0;
    private static boolean overshootPending = false;
    private static int overshootHoldTicks = 0;
    private static boolean directHotkeyPending = false;
    private static int hotkeyPreDelayTicks = 0;

    private HumanHotbarController() {}

    public static void reset() {
        activeGoalSlot = -1;
        scrollDir = 0;
        stepCooldownTicks = 0;
        scrollStepsTaken = 0;
        overshootPending = false;
        overshootHoldTicks = 0;
        directHotkeyPending = false;
        hotkeyPreDelayTicks = 0;
    }

    public static boolean stepTowardSlot(LocalPlayer player, int targetSlot) {
        return stepTowardSlot(player, targetSlot, false);
    }

    /**
     * Advances toward {@code targetSlot}. Returns {@code true} once the player holds
     * {@code targetSlot} cleanly; {@code false} while still reaching, scrolling, or recovering from a brief overshoot.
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
            // Humans rarely wrap around 8<->0 unless wrapping saves at least 2 scroll notches
            int chosenDist = (Math.abs(linear) <= 5 && Math.abs(linear) - Math.abs(wrapDist) <= 1) ? linear : wrapDist;
            int absDist = Math.abs(chosenDist);

            // Occasional harmless ±1 number-key slip followed by natural ex-Gaussian visual recovery
            // (gated by SleekConfig.microMistakes and modulated by arousal/steadiness/fatigue latents)
            float slipChance = HumanRhythmEngine.getHotbarSlipProb(targetSlot <= 4);
            if (SleekConfig.get().microMistakes && RNG.nextFloat() < slipChance) {
                int delta = RNG.nextBoolean() ? 1 : -1;
                int adj = Math.clamp(targetSlot + delta, 0, 8);
                if (adj == targetSlot || adj == cur) {
                    adj = Math.clamp(targetSlot - delta, 0, 8);
                }
                if (adj != targetSlot && adj != cur && isSafeTempPreviewSlot(inv.getItem(adj))) {
                    inv.setSelectedSlot(adj);
                    overshootPending = true;
                    overshootHoldTicks = HumanRhythmEngine.exGaussianTicks(2.4, 0.7, 1.1, 2, 6);
                    HumanRhythmEngine.recordMicroError();
                    return false;
                }
            }

            // Session-consistent mouse-wheel vs hotkey habit (far slots 5..8 strongly favor scroll wheel)
            float baseScrollPref = (targetSlot >= 6) ? 0.76f : (targetSlot == 5 ? 0.56f : 0.22f);
            float scrollPref = Mth.clamp(baseScrollPref + HumanRhythmEngine.getScrollPrefBias(), 0.08f, 0.90f);
            if (absDist >= 2 && RNG.nextFloat() < scrollPref) {
                scrollDir = Integer.signum(chosenDist);
                // Wheel flick momentum: initial flick is brisk (often 2 notches on 3+ slot spans)
                int notches = (absDist >= 3 && RNG.nextFloat() < 0.44f) ? 2 : 1;
                int next = Math.floorMod(cur + scrollDir * notches, 9);
                inv.setSelectedSlot(next);
                scrollStepsTaken = 1;
                if (next == targetSlot) {
                    reset();
                    return true;
                }
                stepCooldownTicks = computeScrollNotchGap(absDist - notches, true);
                return false;
            }

            // Direct hotkey switch with authentic finger-reach pre-delay (including organic 0-2t adjacent variance)
            int preDelay = (absDist == 1)
                    ? DigPlannerMath.sampleAdjacentSwapPreDelayTicks(
                            targetSlot, HumanRhythmEngine.getFatigueLevel(), RNG.nextDouble())
                    : HumanRhythmEngine.hotkeyReachPreDelayTicks(targetSlot, false);
            if (preDelay > 0) {
                directHotkeyPending = true;
                hotkeyPreDelayTicks = preDelay;
                return false;
            }
            inv.setSelectedSlot(targetSlot);
            reset();
            return true;
        }

        if (directHotkeyPending) {
            if (--hotkeyPreDelayTicks > 0) {
                return false;
            }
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
        int dir = scrollDir != 0 ? scrollDir : Integer.signum(wrapDist);
        int absRem = dir > 0 ? Math.floorMod(targetSlot - cur, 9) : Math.floorMod(cur - targetSlot, 9);
        int wrapAbs = Math.abs(wrapDist);
        if (wrapAbs > 0 && wrapAbs + 2 < absRem) {
            dir = Integer.signum(wrapDist);
            absRem = wrapAbs;
        }
        scrollDir = dir;

        // Decelerate as we near the goal slot; occasionally overshoot by 1 notch on a brisk scroll and roll 1 back
        boolean briskMulti = absRem >= 3 && scrollStepsTaken <= 1 && RNG.nextFloat() < 0.36f;
        int notches = briskMulti ? 2 : 1;
        int next = Math.floorMod(cur + dir * notches, 9);

        if (SleekConfig.get().microMistakes && absRem == 1 && scrollStepsTaken >= 2
                && RNG.nextFloat() < HumanRhythmEngine.getScrollOvershootProb()) {
            int overSlot = Math.floorMod(targetSlot + dir, 9);
            if (overSlot != cur && isSafeTempPreviewSlot(inv.getItem(overSlot))) {
                inv.setSelectedSlot(overSlot);
                overshootPending = true;
                overshootHoldTicks = HumanRhythmEngine.exGaussianTicks(2.0, 0.6, 0.9, 1, 5);
                HumanRhythmEngine.recordMicroError();
                return false;
            }
        }

        inv.setSelectedSlot(next);
        scrollStepsTaken++;
        if (next == targetSlot) {
            reset();
            return true;
        }
        stepCooldownTicks = computeScrollNotchGap(Math.max(1, absRem - notches), false);
        return false;
    }

    private static int computeScrollNotchGap(int remainingSlots, boolean firstFlick) {
        // Initial wheel flicks are crisp (0-1 ticks), final approach slows slightly as finger brakes on target
        if (firstFlick && remainingSlots >= 2) {
            return RNG.nextFloat() < 0.58f ? 0 : 1;
        }
        if (remainingSlots <= 1) {
            return HumanRhythmEngine.exGaussianTicks(1.0, 0.45, 0.55, 0, 3);
        }
        return HumanRhythmEngine.exGaussianTicks(0.7, 0.4, 0.45, 0, 2);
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
