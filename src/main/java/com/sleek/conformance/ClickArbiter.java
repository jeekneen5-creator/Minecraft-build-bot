package com.sleek.conformance;

import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;

public final class ClickArbiter {
    public enum Source {
        WATER_CLUTCH(0),
        SURVIVAL_SUPPLY(1),
        ENDER_PEARL(2),
        XP_REPAIR(3),
        SCAFFOLD(4),
        NAVIGATOR(5),
        AUTO_DIG(6),
        HUMAN_PLACER(7),
        MICRO_MISTAKE(8);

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
            if (source != null && winnerSource != null && source.priority < winnerSource.priority) {
                SleekClient.LOGGER.warn("[ClickArbiter t={}] PRIORITY INVERSION: {} (p={}) deferred behind {} (p={}) ({} vs {})",
                        currentTick, source, source.priority, winnerSource, winnerSource.priority, actionDesc, winnerAction);
            } else {
                SleekClient.debugLog("[ClickArbiter t={}] DENIED {} ({}) — slot claimed by {} ({})",
                        currentTick, source, actionDesc, winnerSource, winnerAction);
            }
            return false;
        }
        clickedThisTick = true;
        winnerSource = source;
        winnerAction = actionDesc;
        if (SleekConfig.get().vanillaParity.traceMode) {
            SleekClient.LOGGER.info("[ClickArbiter t={}] GRANTED {} (p={}) ({})",
                    currentTick, source, source != null ? source.priority : -1, actionDesc);
        }
        return true;
    }

    public static boolean hasHigherPriorityThanWinner(Source source) {
        if (!clickedThisTick || winnerSource == null || source == null) return true;
        return source.priority < winnerSource.priority;
    }

    public static Source getWinnerSource() {
        return winnerSource;
    }

    public static boolean wasDeferredLastAttempt() {
        return deferredLastAttempt;
    }

    public static boolean hasClickedThisTick() {
        return clickedThisTick;
    }
}