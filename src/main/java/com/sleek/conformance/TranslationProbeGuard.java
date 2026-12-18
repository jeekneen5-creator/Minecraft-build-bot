package com.sleek.conformance;

import com.sleek.config.SleekConfig;

import java.util.List;

public final class TranslationProbeGuard {
    private static final ThreadLocal<Integer> SCOPE_DEPTH = ThreadLocal.withInitial(() -> 0);

    private TranslationProbeGuard() {}

    public static void enterScope() {
        SCOPE_DEPTH.set(SCOPE_DEPTH.get() + 1);
    }

    public static void exitScope() {
        int next = SCOPE_DEPTH.get() - 1;
        SCOPE_DEPTH.set(Math.max(0, next));
    }

    public static void resetOnTick() {
        SCOPE_DEPTH.set(0);
    }

    public static boolean isScopeActive() {
        return SCOPE_DEPTH.get() > 0;
    }

    public static boolean shouldSuppress(String key) {
        if (key == null || key.isEmpty() || !isScopeActive()) return false;
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        if (!vp.suppressModTranslationsInProbes) return false;
        List<String> prefixes = vp.suppressedTranslationPrefixes;
        if (prefixes == null) return false;
        for (int i = 0, n = prefixes.size(); i < n; i++) {
            String p = prefixes.get(i);
            if (p != null && !p.isEmpty() && key.startsWith(p)) {
                return true;
            }
        }
        return false;
    }
}