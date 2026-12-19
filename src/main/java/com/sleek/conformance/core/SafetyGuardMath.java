package com.sleek.conformance.core;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure, Minecraft-independent matching and threshold logic for {@code StaffSafetyGuard}.
 */
public final class SafetyGuardMath {
    public static final double TELEPORT_MIN_MOVE_BLOCKS = 0.75;
    public static final float TELEPORT_MIN_ROT_DEG = 22.0f;
    public static final double PEARL_MIN_MOVE_BLOCKS = 0.5;
    public static final double PEARL_MAX_MOVE_BLOCKS = 96.0;

    private static final String[] PROMPT_KEYWORDS = {
            "captcha", "verify your", "verify you", "verify that", "/verify", "verification",
            "afk check", "macro check", "bot check",
            "are you there", "are you afk", "you are frozen", "you have been frozen",
            "screenshare", "screen share", "staff check", "mod check", "type the code",
            "enter the code", "solve the captcha", "respond within", "do not log out"
    };

    private static final String[] DM_OR_STAFF_MARKERS = {
            "whispers to you", "-> you]", "-> me]", "[msg]", "[pm]", "[whisper]",
            "[staff]", "[mod]", "[moderator]", "[admin]", "[helper]", "[sr.mod]", "[owner]"
    };

    private static final String[] BENIGN_BROADCAST_PATTERNS = {
            "has made the advancement", "has completed the challenge", "has reached the goal",
            "welcome back", "welcome to ", "joined the game", "left the game",
            "was slain by", "was shot by", "was blown up by", "was killed by",
            "fell from a high place", "hit the ground too hard", "drowned", "tried to swim in lava",
            "burned to death", "went up in flames", "starved to death", "suffocated in a wall",
            "discovered the floor was lava", "experienced kinetic energy", "froze to death",
            "withered away", "fell out of the world", "voted for the server", "is now sleeping"
    };

    private static volatile String cachedMentionNameLower = null;
    private static volatile Pattern cachedMentionPattern = null;

    private SafetyGuardMath() {}

    public static String stripFormatting(String s) {
        if (s == null) return "";
        String plain = s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
        return Normalizer.normalize(plain, Normalizer.Form.NFKC).trim();
    }

    public static String abbreviate(String s, int maxLen) {
        String clean = stripFormatting(s).replace('\n', ' ');
        if (maxLen <= 1) return clean.length() <= maxLen ? clean : "…";
        return clean.length() <= maxLen ? clean : (clean.substring(0, maxLen - 1) + "…");
    }

    public static boolean containsPromptKeyword(String text) {
        String lower = stripFormatting(text).toLowerCase(Locale.ROOT);
        for (String kw : PROMPT_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    public static boolean containsDirectOrStaffMarker(String text) {
        String lower = stripFormatting(text).toLowerCase(Locale.ROOT);
        for (String m : DM_OR_STAFF_MARKERS) {
            if (lower.contains(m)) return true;
        }
        return false;
    }

    public static boolean isBenignBroadcast(String lowerClean) {
        if (lowerClean == null || lowerClean.isEmpty()) return false;
        for (String p : BENIGN_BROADCAST_PATTERNS) {
            if (lowerClean.contains(p)) return true;
        }
        return false;
    }

    public static boolean mentionsName(String text, String playerName) {
        if (text == null || text.isEmpty() || playerName == null || playerName.length() < 3) {
            return false;
        }
        String clean = stripFormatting(text).toLowerCase(Locale.ROOT);
        String lowerName = playerName.toLowerCase(Locale.ROOT);
        if (clean.startsWith("<" + lowerName + ">") || clean.startsWith(lowerName + ":")) {
            return false;
        }
        if (isBenignBroadcast(clean)) {
            return false;
        }
        Pattern pattern = cachedMentionPattern;
        if (pattern == null || !lowerName.equals(cachedMentionNameLower)) {
            pattern = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(lowerName) + "(?![a-z0-9_])");
            cachedMentionNameLower = lowerName;
            cachedMentionPattern = pattern;
        }
        return pattern.matcher(clean).find();
    }

    public static boolean shouldFlagTeleport(double moved, float dYaw, float dPitch) {
        if (!Double.isFinite(moved) || !Float.isFinite(dYaw) || !Float.isFinite(dPitch)) {
            return true;
        }
        return moved >= TELEPORT_MIN_MOVE_BLOCKS
                || dYaw >= TELEPORT_MIN_ROT_DEG
                || dPitch >= TELEPORT_MIN_ROT_DEG;
    }

    /**
     * Checks whether a server position sync during an expected ender pearl window looks like
     * a genuine pearl landing rather than a moderator {@code /tp} or rotation snap.
     */
    public static boolean isPlausiblePearlTeleport(double moved, float dYaw, float dPitch) {
        if (!Double.isFinite(moved) || !Float.isFinite(dYaw) || !Float.isFinite(dPitch)) {
            return false;
        }
        if (dYaw >= TELEPORT_MIN_ROT_DEG || dPitch >= TELEPORT_MIN_ROT_DEG) {
            return false;
        }
        return moved >= PEARL_MIN_MOVE_BLOCKS && moved <= PEARL_MAX_MOVE_BLOCKS;
    }
}
