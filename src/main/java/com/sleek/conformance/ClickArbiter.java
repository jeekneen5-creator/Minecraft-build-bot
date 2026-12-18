package com.sleek.conformance;

import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;

public final class ClickArbiter {
    public enum Source {
        WATER_CLUTCH(0),
        SURVIVAL_SUPPLY(1),
        XP_REPAIR(2),
        SCAFFOLD(3),
        NAVIGATOR(4),
        AUTO_DIG(5),
        HUMAN_PLACER(6),
        MICRO_MISTAKE(7);

        public final int priority;

        Source(int priority) {
            this.priority = priority;
        }
    }

    private static long currentTick = -1L;
    private static boolean clickedThisTick = false;
    private static Source winnerSource = null;
    private static String winnerAction = "";
    private static boolean deferredLastAttempt = false;

    private ClickArbiter() {}

    public static void beginTick(long tick) {
        currentTick = tick;
        clickedThisTick = false;
        winnerSource = null;
        winnerAction = "";
        deferredLastAttempt = false;
    }

    public static boolean tryAcquireClick(Source source, String actionDesc) {
        deferredLastAttempt = false;
        if (!SleekConfig.get().vanillaParity.singleClickArbiter) {
            clickedThisTick = true;
            winnerSource = source;
            winnerAction = actionDesc;
            return true;
        }
        if (clickedThisTick) {
            deferredLastAttempt = true;
            SleekClient.debugLog("[ClickArbiter t={}] DENIED {} ({}) — slot claimed by {} ({})",
                    currentTick, source, actionDesc, winnerSource, winnerAction);
            return false;
        }
        clickedThisTick = true;
        winnerSource = source;
        winnerAction = actionDesc;
        if (SleekConfig.get().vanillaParity.traceMode) {
            SleekClient.LOGGER.info("[ClickArbiter t={}] GRANTED {} ({})", currentTick, source, actionDesc);
        }
        return true;
    }

    public static boolean wasDeferredLastAttempt() {
        return deferredLastAttempt;
    }

    public static boolean hasClickedThisTick() {
        return clickedThisTick;
    }
}