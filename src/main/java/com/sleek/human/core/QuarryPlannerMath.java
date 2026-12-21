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

    public record SectionSummary(int sx, int sy, int sz, int remainingBlocks, int maxRemainingY, boolean unloaded) {
        public SectionSummary(int sx, int sy, int sz, int remainingBlocks, boolean unloaded) {
            this(sx, sy, sz, remainingBlocks, (sy << 4) + 15, unloaded);
        }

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
     * Serpentine column index across 16x16 chunk columns.
     */
    public static int columnSerpentineIndex(QuarryBounds b, int sx, int sz) {
        int spanX = Math.max(1, b.maxSx() - b.minSx() + 1);
        int dz = sz - b.minSz();
        int dx = sx - b.minSx();
        int colInRow = (dz & 1) == 0 ? dx : (spanX - 1 - dx);
        return dz * spanX + colInRow;
    }

    /**
     * Picks the next 16x16x16 macro section using strict top-down circular layer excavation:
     * finishes the highest remaining horizontal layer across all sections before dropping lower,
     * preferring loaded sections progressing smoothly clockwise/outside-in around the quarry.
     */
    public static SectionSummary selectMacroTargetSection(QuarryBounds b,
                                                        int currentActiveSx,
                                                        int currentActiveSz,
                                                        int playerX, int playerY, int playerZ,
                                                        List<SectionSummary> pendingSections) {
        return selectCircularLayerMacroSection(
                b, playerX, playerY, playerZ,
                playerX + 0.5, playerZ + 0.5,
                true, 1, false, pendingSections);
    }

    /**
     * Selects the next macro section on the highest active Y tier, following the active circular
     * ring (outside-in or inside-out) around the quarry center.
     */
    public static SectionSummary selectCircularLayerMacroSection(QuarryBounds b,
                                                                 int playerX, int playerY, int playerZ,
                                                                 double anchorX, double anchorZ,
                                                                 boolean outsideIn,
                                                                 int spiralDir,
                                                                 boolean use3x3,
                                                                 List<SectionSummary> pendingSections) {
        if (b == null || pendingSections == null || pendingSections.isEmpty()) {
            return null;
        }
        int highestLoadedY = Integer.MIN_VALUE;
        int highestAnySy = Integer.MIN_VALUE;
        for (int i = 0, n = pendingSections.size(); i < n; i++) {
            SectionSummary s = pendingSections.get(i);
            if (!s.hasWorkOrUnknown()) continue;
            if (s.sy() > highestAnySy) highestAnySy = s.sy();
            if (!s.unloaded() && s.remainingBlocks() > 0 && s.maxRemainingY() > highestLoadedY) {
                highestLoadedY = s.maxRemainingY();
            }
        }
        int topTierY = highestLoadedY != Integer.MIN_VALUE ? highestLoadedY : b.sectionMaxY(highestAnySy);
        int topTierSy = topTierY >> 4;

        SectionSummary best = null;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0, n = pendingSections.size(); i < n; i++) {
            SectionSummary s = pendingSections.get(i);
            if (!s.hasWorkOrUnknown()) continue;

            int sMinX = b.sectionMinX(s.sx());
            int sMaxX = b.sectionMaxX(s.sx());
            int sMinZ = b.sectionMinZ(s.sz());
            int sMaxZ = b.sectionMaxZ(s.sz());
            int cx = (sMinX + sMaxX) / 2;
            int cy = Math.max(b.minY(), Math.min(b.maxY(), s.unloaded() ? s.sy() * 16 + 8 : s.maxRemainingY()));
            int cz = (sMinZ + sMaxZ) / 2;

            // Choose representative point inside section for circular perimeter ordering
            int repX = cx;
            int repZ = cz;
            if (outsideIn) {
                int bestRing = Integer.MAX_VALUE;
                int[] xs = {sMinX, cx, sMaxX};
                int[] zs = {sMinZ, cz, sMaxZ};
                for (int px : xs) {
                    for (int pz : zs) {
                        int r = DigPlannerMath.computeRingDepth(px, pz, b.minX(), b.maxX(), b.minZ(), b.maxZ());
                        if (r < bestRing) {
                            bestRing = r;
                            repX = px;
                            repZ = pz;
                        }
                    }
                }
            }

            double layerPenalty;
            if (!s.unloaded() && s.remainingBlocks() > 0) {
                layerPenalty = Math.max(0, topTierY - s.maxRemainingY()) * 65.0;
            } else {
                layerPenalty = Math.max(0, topTierSy - s.sy()) * 90.0 + 35.0;
            }
            double unloadedPenalty = s.unloaded() ? 28.0 : 0.0;
            double dist = Math.sqrt((double) (cx - playerX) * (cx - playerX)
                    + (double) (cy - playerY) * (cy - playerY)
                    + (double) (cz - playerZ) * (cz - playerZ));
            double ringScore = DigPlannerMath.computeCircularLayerScoreOffset(
                    repX, repZ, b.minX(), b.maxX(), b.minZ(), b.maxZ(),
                    anchorX, anchorZ, outsideIn, spiralDir, use3x3, -1.0) * 1.4;

            double total = layerPenalty + unloadedPenalty + dist * 0.45 + ringScore;
            if (best == null || total < bestScore) {
                bestScore = total;
                best = s;
            }
        }
        return best;
    }

    /**
     * Selects the next macro section while skipping temporarily backed-off sections unless every
     * remaining section with work is backed off (preserving deterministic fallback progress).
     */
    public static SectionSummary selectCircularLayerMacroSectionExcluding(
            QuarryBounds b,
            int playerX, int playerY, int playerZ,
            double anchorX, double anchorZ,
            boolean outsideIn,
            int spiralDir,
            boolean use3x3,
            List<SectionSummary> pendingSections,
            Set<SectionCoord> backedOffSections) {
        if (b == null || pendingSections == null || pendingSections.isEmpty()) {
            return null;
        }
        if (backedOffSections != null && !backedOffSections.isEmpty()) {
            List<SectionSummary> filtered = new java.util.ArrayList<>(pendingSections.size());
            for (int i = 0, n = pendingSections.size(); i < n; i++) {
                SectionSummary s = pendingSections.get(i);
                if (!backedOffSections.contains(new SectionCoord(s.sx(), s.sy(), s.sz()))) {
                    filtered.add(s);
                }
            }
            if (!filtered.isEmpty()) {
                SectionSummary picked = selectCircularLayerMacroSection(
                        b, playerX, playerY, playerZ, anchorX, anchorZ, outsideIn, spiralDir, use3x3, filtered);
                if (picked != null) {
                    return picked;
                }
            }
        }
        return selectCircularLayerMacroSection(
                b, playerX, playerY, playerZ, anchorX, anchorZ, outsideIn, spiralDir, use3x3, pendingSections);
    }

    /**
     * Bench-grouped circular-layer macro section selector: treats the entire active 2-3 block
     * working layer {@code [topTierY - benchHeight + 1 .. topTierY]} as one ring-cleared layer so
     * the miner stays on its perimeter ring instead of sprinting across the quarry for a single
     * stray top block, while strictly penalizing deeper cave floors below the active layer.
     */
    public static SectionSummary selectCircularLayerMacroSection(
            QuarryBounds b,
            int playerX, int playerY, int playerZ,
            double anchorX, double anchorZ,
            boolean outsideIn,
            int spiralDir,
            boolean use3x3,
            int benchHeight,
            List<SectionSummary> pendingSections,
            long sessionSalt) {
        if (b == null || pendingSections == null || pendingSections.isEmpty()) {
            return null;
        }
        int highestLoadedY = Integer.MIN_VALUE;
        int highestAnySy = Integer.MIN_VALUE;
        for (int i = 0, n = pendingSections.size(); i < n; i++) {
            SectionSummary s = pendingSections.get(i);
            if (!s.hasWorkOrUnknown()) continue;
            if (s.sy() > highestAnySy) highestAnySy = s.sy();
            if (!s.unloaded() && s.remainingBlocks() > 0 && s.maxRemainingY() > highestLoadedY) {
                highestLoadedY = s.maxRemainingY();
            }
        }
        int topTierY = highestLoadedY != Integer.MIN_VALUE ? highestLoadedY : b.sectionMaxY(highestAnySy);
        int benchFloorY = Math.max(b.minY(), topTierY - Math.max(1, benchHeight) + 1);
        int benchFloorSy = benchFloorY >> 4;

        SectionSummary best = null;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0, n = pendingSections.size(); i < n; i++) {
            SectionSummary s = pendingSections.get(i);
            if (!s.hasWorkOrUnknown()) continue;

            int sMinX = b.sectionMinX(s.sx());
            int sMaxX = b.sectionMaxX(s.sx());
            int sMinZ = b.sectionMinZ(s.sz());
            int sMaxZ = b.sectionMaxZ(s.sz());
            int cx = (sMinX + sMaxX) / 2;
            int cy = Math.max(b.minY(), Math.min(b.maxY(), s.unloaded() ? s.sy() * 16 + 8 : s.maxRemainingY()));
            int cz = (sMinZ + sMaxZ) / 2;

            int repX = cx;
            int repZ = cz;
            if (outsideIn) {
                int bestRing = Integer.MAX_VALUE;
                int[] xs = {sMinX, cx, sMaxX};
                int[] zs = {sMinZ, cz, sMaxZ};
                for (int px : xs) {
                    for (int pz : zs) {
                        int r = DigPlannerMath.computeRingDepth(px, pz, b.minX(), b.maxX(), b.minZ(), b.maxZ());
                        if (r < bestRing) {
                            bestRing = r;
                            repX = px;
                            repZ = pz;
                        }
                    }
                }
            }

            double layerPenalty;
            if (!s.unloaded() && s.remainingBlocks() > 0) {
                int belowBench = Math.max(0, benchFloorY - s.maxRemainingY());
                int withinBenchDrop = Math.max(0, topTierY - s.maxRemainingY());
                layerPenalty = belowBench * 65.0 + withinBenchDrop * 1.2;
            } else {
                layerPenalty = Math.max(0, benchFloorSy - s.sy()) * 90.0 + 35.0;
            }
            double unloadedPenalty = s.unloaded() ? 28.0 : 0.0;
            double dist = Math.sqrt((double) (cx - playerX) * (cx - playerX)
                    + (double) (cy - playerY) * (cy - playerY)
                    + (double) (cz - playerZ) * (cz - playerZ));
            double ringScore = DigPlannerMath.computeCircularLayerScoreOffset(
                    repX, repZ, b.minX(), b.maxX(), b.minZ(), b.maxZ(),
                    anchorX, anchorZ, outsideIn, spiralDir, use3x3, -1.0) * 1.4;
            double organicJitter = (sessionSalt != 0L)
                    ? DigPlannerMath.computeDeterministicBlockJitter(s.sx(), s.sy(), s.sz(), sessionSalt, 1.4)
                    : 0.0;

            double total = layerPenalty + unloadedPenalty + dist * 0.45 + ringScore + organicJitter;
            if (best == null || total < bestScore) {
                bestScore = total;
                best = s;
            }
        }
        return best;
    }

    public static SectionSummary selectCircularLayerMacroSectionExcluding(
            QuarryBounds b,
            int playerX, int playerY, int playerZ,
            double anchorX, double anchorZ,
            boolean outsideIn,
            int spiralDir,
            boolean use3x3,
            int benchHeight,
            List<SectionSummary> pendingSections,
            Set<SectionCoord> backedOffSections,
            long sessionSalt) {
        if (b == null || pendingSections == null || pendingSections.isEmpty()) {
            return null;
        }
        if (backedOffSections != null && !backedOffSections.isEmpty()) {
            List<SectionSummary> filtered = new java.util.ArrayList<>(pendingSections.size());
            for (int i = 0, n = pendingSections.size(); i < n; i++) {
                SectionSummary s = pendingSections.get(i);
                if (!backedOffSections.contains(new SectionCoord(s.sx(), s.sy(), s.sz()))) {
                    filtered.add(s);
                }
            }
            if (!filtered.isEmpty()) {
                SectionSummary picked = selectCircularLayerMacroSection(
                        b, playerX, playerY, playerZ, anchorX, anchorZ,
                        outsideIn, spiralDir, use3x3, benchHeight, filtered, sessionSalt);
                if (picked != null) {
                    return picked;
                }
            }
        }
        return selectCircularLayerMacroSection(
                b, playerX, playerY, playerZ, anchorX, anchorZ,
                outsideIn, spiralDir, use3x3, benchHeight, pendingSections, sessionSalt);
    }

    /**
     * Selects the next 16x16x16 macro section using human top-down bench-tier strip scheduling:
     * groups sections within the active 2-3 block working bench {@code [topTierY - benchHeight + 1 .. topTierY]}
     * so the miner clears coherent boustrophedon strips instead of sprinting across the entire quarry
     * for a single stray block on {@code topTierY}.
     */
    public static SectionSummary selectBenchStripMacroSection(
            QuarryBounds b,
            int playerX, int playerY, int playerZ,
            double anchorX, double anchorZ,
            boolean stripAlongX,
            boolean use3x3,
            int benchHeight,
            List<SectionSummary> pendingSections) {
        return selectBenchStripMacroSection(
                b, playerX, playerY, playerZ, anchorX, anchorZ,
                stripAlongX, use3x3, benchHeight, pendingSections, 0L);
    }

    /**
     * Session-salted macro section selector adding subtle organic tie-breaking jitter ({@code +/-1.8})
     * when {@code sessionSalt != 0L} without ever overriding top-down bench tier penalties.
     */
    public static SectionSummary selectBenchStripMacroSection(
            QuarryBounds b,
            int playerX, int playerY, int playerZ,
            double anchorX, double anchorZ,
            boolean stripAlongX,
            boolean use3x3,
            int benchHeight,
            List<SectionSummary> pendingSections,
            long sessionSalt) {
        if (b == null || pendingSections == null || pendingSections.isEmpty()) {
            return null;
        }
        int highestLoadedY = Integer.MIN_VALUE;
        int highestAnySy = Integer.MIN_VALUE;
        for (int i = 0, n = pendingSections.size(); i < n; i++) {
            SectionSummary s = pendingSections.get(i);
            if (!s.hasWorkOrUnknown()) continue;
            if (s.sy() > highestAnySy) highestAnySy = s.sy();
            if (!s.unloaded() && s.remainingBlocks() > 0 && s.maxRemainingY() > highestLoadedY) {
                highestLoadedY = s.maxRemainingY();
            }
        }
        int topTierY = highestLoadedY != Integer.MIN_VALUE ? highestLoadedY : b.sectionMaxY(highestAnySy);
        int benchFloorY = Math.max(b.minY(), topTierY - Math.max(1, benchHeight) + 1);
        int benchFloorSy = benchFloorY >> 4;

        SectionSummary best = null;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0, n = pendingSections.size(); i < n; i++) {
            SectionSummary s = pendingSections.get(i);
            if (!s.hasWorkOrUnknown()) continue;

            int sMinX = b.sectionMinX(s.sx());
            int sMaxX = b.sectionMaxX(s.sx());
            int sMinZ = b.sectionMinZ(s.sz());
            int sMaxZ = b.sectionMaxZ(s.sz());
            int cx = (sMinX + sMaxX) / 2;
            int cy = Math.max(b.minY(), Math.min(b.maxY(), s.unloaded() ? s.sy() * 16 + 8 : s.maxRemainingY()));
            int cz = (sMinZ + sMaxZ) / 2;

            // Sections inside the active working bench band share zero tier penalty;
            // only deeper benches below benchFloorY incur steep top-down tier cost.
            double tierPenalty;
            if (!s.unloaded() && s.remainingBlocks() > 0) {
                int belowBench = Math.max(0, benchFloorY - s.maxRemainingY());
                int withinBenchDrop = Math.max(0, topTierY - s.maxRemainingY());
                tierPenalty = belowBench * 65.0 + withinBenchDrop * 1.4;
            } else {
                tierPenalty = Math.max(0, benchFloorSy - s.sy()) * 90.0 + 35.0;
            }
            double unloadedPenalty = s.unloaded() ? 28.0 : 0.0;
            double dist = Math.sqrt((double) (cx - playerX) * (cx - playerX)
                    + (double) (cy - playerY) * (cy - playerY)
                    + (double) (cz - playerZ) * (cz - playerZ));
            double stripScore = DigPlannerMath.computeBenchStripScoreOffset(
                    cx, cz, b.minX(), b.maxX(), b.minZ(), b.maxZ(),
                    anchorX, anchorZ, stripAlongX, use3x3, -1.0) * 1.25;
            double organicJitter = (sessionSalt != 0L)
                    ? DigPlannerMath.computeDeterministicBlockJitter(s.sx(), s.sy(), s.sz(), sessionSalt, 1.8)
                    : 0.0;

            double total = tierPenalty + unloadedPenalty + dist * 0.55 + stripScore + organicJitter;
            if (best == null || total < bestScore) {
                bestScore = total;
                best = s;
            }
        }
        return best;
    }

    /**
     * Selects the next bench-strip macro section while skipping temporarily backed-off sections
     * unless every remaining section with work is backed off.
     */
    public static SectionSummary selectBenchStripMacroSectionExcluding(
            QuarryBounds b,
            int playerX, int playerY, int playerZ,
            double anchorX, double anchorZ,
            boolean stripAlongX,
            boolean use3x3,
            int benchHeight,
            List<SectionSummary> pendingSections,
            Set<SectionCoord> backedOffSections) {
        return selectBenchStripMacroSectionExcluding(
                b, playerX, playerY, playerZ, anchorX, anchorZ,
                stripAlongX, use3x3, benchHeight, pendingSections, backedOffSections, 0L);
    }

    public static SectionSummary selectBenchStripMacroSectionExcluding(
            QuarryBounds b,
            int playerX, int playerY, int playerZ,
            double anchorX, double anchorZ,
            boolean stripAlongX,
            boolean use3x3,
            int benchHeight,
            List<SectionSummary> pendingSections,
            Set<SectionCoord> backedOffSections,
            long sessionSalt) {
        if (b == null || pendingSections == null || pendingSections.isEmpty()) {
            return null;
        }
        if (backedOffSections != null && !backedOffSections.isEmpty()) {
            List<SectionSummary> filtered = new java.util.ArrayList<>(pendingSections.size());
            for (int i = 0, n = pendingSections.size(); i < n; i++) {
                SectionSummary s = pendingSections.get(i);
                if (!backedOffSections.contains(new SectionCoord(s.sx(), s.sy(), s.sz()))) {
                    filtered.add(s);
                }
            }
            if (!filtered.isEmpty()) {
                SectionSummary picked = selectBenchStripMacroSection(
                        b, playerX, playerY, playerZ, anchorX, anchorZ,
                        stripAlongX, use3x3, benchHeight, filtered, sessionSalt);
                if (picked != null) {
                    return picked;
                }
            }
        }
        return selectBenchStripMacroSection(
                b, playerX, playerY, playerZ, anchorX, anchorZ,
                stripAlongX, use3x3, benchHeight, pendingSections, sessionSalt);
    }

    /**
     * Pure trigger predicate for stop -> reposition -> restart recovery when navigation repeatedly fails
     * or completes walks without breaking any blocks.
     */
    public static boolean shouldTriggerWalkLoopRecovery(int consecutiveWalkFailures,
                                                        int consecutiveNoDigWalks,
                                                        long ticksSinceLastDigProgress) {
        if (consecutiveWalkFailures >= 2) return true;
        if (consecutiveNoDigWalks >= 3) return true;
        return consecutiveNoDigWalks >= 2 && ticksSinceLastDigProgress >= 180L;
    }

    /**
     * Gentle macro section tie-breaker without blocking circular perimeter sweeps across chunk borders.
     */
    public static double macroColumnAffinityOffset(int blockX, int blockZ, int activeSx, int activeSz) {
        if (activeSx == Integer.MIN_VALUE || activeSz == Integer.MIN_VALUE) return 0.0;
        int sx = blockX >> 4;
        int sz = blockZ >> 4;
        if (sx == activeSx && sz == activeSz) return -0.55;
        if (Math.abs(sx - activeSx) <= 1 && Math.abs(sz - activeSz) <= 1) return -0.15;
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
