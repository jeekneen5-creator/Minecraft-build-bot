package com.sleek.human.core;

import java.util.List;
import java.util.Set;

/**
 * Pure, Minecraft-independent macro quarry planning, chunk-section bookkeeping,
 * 3x3-vs-1x1 fallback decisions, and inventory bulk-dump classification math.
 */
public final class QuarryPlannerMath {

    public record SectionCoord(int sx, int sy, int sz) {
        public static SectionCoord fromBlock(int x, int y, int z) {
            return new SectionCoord(x >> 4, y >> 4, z >> 4);
        }

        public long pack() {
            return ((long) (sx & 0x3FFFFF) << 42)
                    | ((long) (sz & 0x3FFFFF) << 20)
                    | (long) (sy & 0xFFFFF);
        }

        public int centerBlockX() {
            return (sx << 4) + 8;
        }

        public int centerBlockY() {
            return (sy << 4) + 8;
        }

        public int centerBlockZ() {
            return (sz << 4) + 8;
        }
    }

    public record QuarryBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public static QuarryBounds of(int x1, int y1, int z1, int x2, int y2, int z2) {
            return new QuarryBounds(
                    Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                    Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2)
            );
        }

        public static QuarryBounds aroundPlayer(int px, int py, int pz,
                                                int widthXZ, int depthDown,
                                                int worldMinY, int worldMaxY) {
            int clampedW = Math.max(3, Math.min(512, widthXZ));
            int halfLow = clampedW / 2;
            int halfHigh = clampedW - 1 - halfLow;
            int topY = Math.min(worldMaxY, py + 1);
            int safeFloor = Math.min(topY, worldMinY + 5);
            int botY = Math.max(safeFloor, topY - Math.max(1, depthDown) + 1);
            return new QuarryBounds(
                    px - halfLow, botY, pz - halfLow,
                    px + halfHigh, topY, pz + halfHigh
            );
        }

        public boolean contains(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

        public int widthX() {
            return maxX - minX + 1;
        }

        public int heightY() {
            return maxY - minY + 1;
        }

        public int lengthZ() {
            return maxZ - minZ + 1;
        }

        public long volume() {
            return (long) widthX() * heightY() * lengthZ();
        }

        public int minSx() { return minX >> 4; }
        public int maxSx() { return maxX >> 4; }
        public int minSy() { return minY >> 4; }
        public int maxSy() { return maxY >> 4; }
        public int minSz() { return minZ >> 4; }
        public int maxSz() { return maxZ >> 4; }

        public int sectionMinX(int sx) { return Math.max(minX, sx << 4); }
        public int sectionMaxX(int sx) { return Math.min(maxX, (sx << 4) + 15); }
        public int sectionMinY(int sy) { return Math.max(minY, sy << 4); }
        public int sectionMaxY(int sy) { return Math.min(maxY, (sy << 4) + 15); }
        public int sectionMinZ(int sz) { return Math.max(minZ, sz << 4); }
        public int sectionMaxZ(int sz) { return Math.min(maxZ, (sz << 4) + 15); }

        public int sectionCount() {
            return (maxSx() - minSx() + 1)
                    * (maxSy() - minSy() + 1)
                    * (maxSz() - minSz() + 1);
        }
    }

    public enum BreakMode {
        NONE,
        BREAK_3X3_IN_BOUNDS,
        BREAK_3X3_SPILL,
        BREAK_1X1_FALLBACK
    }

    public record SectionSummary(int sx, int sy, int sz, int remainingBlocks, boolean unloaded) {
        public boolean hasWorkOrUnknown() {
            return unloaded || remainingBlocks > 0;
        }
    }

    public record InvSlotDigest(
            int slot,
            boolean empty,
            boolean protectedGearOrUtility,
            boolean isFood,
            boolean isXpBottle,
            boolean isPlugSolid,
            boolean isBlueprintNeeded,
            int stackCount,
            int maxStackSize
    ) {}

    private QuarryPlannerMath() {}

    /**
     * Authoritative 3x3-vs-1x1 block break selection rule.
     * Enforces {@code allowBoundarySpill} identically across target search, active break ticking,
     * and live sweep-carry validation, and trims blocked 3x3 edges cleanly with 1x1 fallback.
     */
    public static BreakMode decideBreakMode(boolean dig3x3Mode,
                                            boolean strict3x3InBoundsOk,
                                            boolean allowBoundarySpill,
                                            boolean spill3x3Ok,
                                            boolean single1x1Ok) {
        if (!dig3x3Mode) {
            return single1x1Ok ? BreakMode.BREAK_1X1_FALLBACK : BreakMode.NONE;
        }
        if (strict3x3InBoundsOk) {
            return BreakMode.BREAK_3X3_IN_BOUNDS;
        }
        if (allowBoundarySpill && spill3x3Ok) {
            return BreakMode.BREAK_3X3_SPILL;
        }
        if (single1x1Ok) {
            return BreakMode.BREAK_1X1_FALLBACK;
        }
        return BreakMode.NONE;
    }

    /**
     * Only permits declaring excavation finished once every overlapping section has been scanned,
     * none remain unloaded, and known remaining blocks == 0.
     */
    public static boolean isCompletionAllowed(int knownRemaining, int unloadedSections, int dirtySections) {
        return knownRemaining <= 0 && unloadedSections == 0 && dirtySections == 0;
    }

    /**
     * Serpentine column index across 16x16 chunk columns so massive quarries strip-mine orderly
     * rows without zig-zagging across the pit.
     */
    public static int columnSerpentineIndex(QuarryBounds b, int sx, int sz) {
        int spanX = Math.max(1, b.maxSx() - b.minSx() + 1);
        int dz = sz - b.minSz();
        int dx = sx - b.minSx();
        int colInRow = (dz & 1) == 0 ? dx : (spanX - 1 - dx);
        return dz * spanX + colInRow;
    }

    /**
     * Picks the next 16x16x16 section to excavate or walk toward:
     * 1. Continues top-down inside the active (currentActiveSx, currentActiveSz) column if any
     *    section there still has blocks or is unloaded.
     * 2. Otherwise chooses the highest-bench, serpentine-contiguous section closest to the player,
     *    preferring loaded sections over unloaded ones at equal tier so the miner doesn't bypass
     *    visible stone unnecessarily.
     */
    public static SectionSummary selectMacroTargetSection(QuarryBounds b,
                                                        int currentActiveSx,
                                                        int currentActiveSz,
                                                        int playerX, int playerY, int playerZ,
                                                        List<SectionSummary> pendingSections) {
        if (b == null || pendingSections == null || pendingSections.isEmpty()) {
            return null;
        }
        boolean hasCurrentCol = currentActiveSx >= b.minSx() && currentActiveSx <= b.maxSx()
                && currentActiveSz >= b.minSz() && currentActiveSz <= b.maxSz();
        int currentSerpIdx = hasCurrentCol ? columnSerpentineIndex(b, currentActiveSx, currentActiveSz) : -1;

        SectionSummary bestActiveCol = null;
        double bestActiveScore = Double.MAX_VALUE;

        SectionSummary bestGlobal = null;
        double bestGlobalScore = Double.MAX_VALUE;

        for (int i = 0, n = pendingSections.size(); i < n; i++) {
            SectionSummary s = pendingSections.get(i);
            if (!s.hasWorkOrUnknown()) continue;

            int cx = Math.max(b.minX(), Math.min(b.maxX(), s.sx() * 16 + 8));
            int cy = Math.max(b.minY(), Math.min(b.maxY(), s.sy() * 16 + 8));
            int cz = Math.max(b.minZ(), Math.min(b.maxZ(), s.sz() * 16 + 8));
            double dist = Math.sqrt((double) (cx - playerX) * (cx - playerX)
                    + (double) (cy - playerY) * (cy - playerY)
                    + (double) (cz - playerZ) * (cz - playerZ));
            double benchPenalty = (b.maxSy() - s.sy()) * 42.0;
            double unloadedPenalty = s.unloaded() ? 22.0 : 0.0;

            if (hasCurrentCol && s.sx() == currentActiveSx && s.sz() == currentActiveSz) {
                double activeScore = benchPenalty + unloadedPenalty + dist * 0.45;
                if (bestActiveCol == null || activeScore < bestActiveScore) {
                    bestActiveScore = activeScore;
                    bestActiveCol = s;
                }
            }

            double serpPenalty = 0.0;
            if (currentSerpIdx >= 0) {
                int serpIdx = columnSerpentineIndex(b, s.sx(), s.sz());
                int forwardDelta = serpIdx - currentSerpIdx;
                serpPenalty = forwardDelta >= 0 ? Math.min(48.0, forwardDelta * 4.5) : 56.0 + Math.min(30.0, -forwardDelta * 2.0);
            }
            double globalScore = benchPenalty + unloadedPenalty + dist * 0.65 + serpPenalty;
            if (bestGlobal == null || globalScore < bestGlobalScore) {
                bestGlobalScore = globalScore;
                bestGlobal = s;
            }
        }
        return bestActiveCol != null ? bestActiveCol : bestGlobal;
    }

    /**
     * Local candidate score adjustment keeping adjacent block picking inside the active
     * 16x16 macro column until that bench slice clears.
     */
    public static double macroColumnAffinityOffset(int blockX, int blockZ, int activeSx, int activeSz) {
        if (activeSx == Integer.MIN_VALUE || activeSz == Integer.MIN_VALUE) return 0.0;
        int sx = blockX >> 4;
        int sz = blockZ >> 4;
        if (sx == activeSx && sz == activeSz) return -2.6;
        if (Math.abs(sx - activeSx) <= 1 && Math.abs(sz - activeSz) <= 1) return -0.7;
        return 0.0;
    }

    /**
     * Computes a bounded progressive waypoint toward a distant target section so navigation
     * marches smoothly beyond the local A* horizon without overflowing or failing immediately.
     */
    public static double[] stepWaypointToward(double px, double py, double pz,
                                              double tx, double ty, double tz,
                                              double maxHopBlocks) {
        double dx = tx - px;
        double dz = tz - pz;
        double horiz = Math.hypot(dx, dz);
        double clampedHop = Math.max(8.0, maxHopBlocks);
        if (horiz <= clampedHop || horiz < 1.0e-5) {
            return new double[]{tx, ty, tz};
        }
        double ratio = clampedHop / horiz;
        return new double[]{
                px + dx * ratio,
                py + (ty - py) * ratio,
                pz + dz * ratio
        };
    }

    /**
     * Picks the reserved plug/scaffold solid stack slot (preferring hotbar 0..8) when
     * retaining 1 solid stack for lava plugging or temp stepping.
     */
    public static int findKeepPlugSolidSlot(List<InvSlotDigest> slots) {
        if (slots == null) return -1;
        int bestHotbar = -1;
        int bestBag = -1;
        for (int i = 0, n = slots.size(); i < n; i++) {
            InvSlotDigest d = slots.get(i);
            if (d.empty() || !d.isPlugSolid() || d.protectedGearOrUtility()) continue;
            if (d.slot() < 9) {
                if (bestHotbar < 0) bestHotbar = d.slot();
            } else if (bestBag < 0) {
                bestBag = d.slot();
            }
        }
        return bestHotbar >= 0 ? bestHotbar : bestBag;
    }

    /**
     * Selects the best inventory slot to deposit into a storage chest while digging,
     * preserving gear/tools, food, XP bottles, water/pearls/scaffolding, blueprint materials,
     * and an optional reserved stack of cobble/dirt for lava plugging.
     *
     * @return slot index (0..35) to deposit, or {@code -1} if nothing safe is eligible.
     */
    public static int selectNextDumpSlot(List<InvSlotDigest> slots,
                                         boolean keepOnePlugSolidStack,
                                         Set<Integer> blockedSlots) {
        if (slots == null || slots.isEmpty()) return -1;
        int reservedPlugSlot = keepOnePlugSolidStack ? findKeepPlugSolidSlot(slots) : -1;

        int bestSlot = -1;
        int bestScore = Integer.MAX_VALUE;
        for (int i = 0, n = slots.size(); i < n; i++) {
            InvSlotDigest d = slots.get(i);
            if (d.empty()) continue;
            if (blockedSlots != null && blockedSlots.contains(d.slot())) continue;
            if (d.slot() == reservedPlugSlot) continue;
            if (d.protectedGearOrUtility() || d.isFood() || d.isXpBottle() || d.isBlueprintNeeded()) continue;

            // Deposit main bag slots (9..35) long before touching hotbar slots,
            // and clear full 64-stacks first to free bag capacity quickly.
            int hotbarPenalty = (d.slot() < 9) ? 1000 : 0;
            int stackBonus = -(d.stackCount() * 2);
            int score = hotbarPenalty + stackBonus + d.slot();
            if (score < bestScore) {
                bestScore = score;
                bestSlot = d.slot();
            }
        }
        return bestSlot;
    }

    public static boolean shouldTriggerBagDump(List<InvSlotDigest> slots,
                                               int freeSlots,
                                               int minFreeThreshold,
                                               boolean keepOnePlugSolidStack,
                                               Set<Integer> blockedSlots) {
        if (freeSlots > minFreeThreshold) return false;
        return selectNextDumpSlot(slots, keepOnePlugSolidStack, blockedSlots) >= 0;
    }
}
