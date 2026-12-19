package com.sleek.conformance;

import com.sleek.config.SleekConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Monitors inbound server events that commonly signal moderator intervention, verification prompts,
 * or unexpected world tampering:
 * - Server-forced teleports / small nudges (ClientboundPlayerPositionPacket)
 * - Titles / subtitles / staff actionbar alerts
 * - Direct messages, player-name mentions, captcha / AFK / macro / freeze prompts in chat
 * - Unexpected solid blocks suddenly placed right in front of the player's eyes
 */
public final class StaffSafetyGuard {
    private record PendingSyncCheck(Vec3 prePos, float preYRot, float preXRot, long capturedAtMs) {}

    private static final AtomicReference<String> pendingTeleportNotice = new AtomicReference<>(null);
    private static final AtomicReference<String> pendingPromptNotice = new AtomicReference<>(null);
    private static final AtomicReference<String> pendingObstructionNotice = new AtomicReference<>(null);
    private static final AtomicReference<PendingSyncCheck> pendingSyncCheck = new AtomicReference<>(null);
    private static final ConcurrentHashMap<BlockPos, Long> ownRecentPlacedUntilMs = new ConcurrentHashMap<>();
    private static volatile long lastWorldJoinOrSessionResetMs = 0L;
    private static volatile long expectedPearlTeleportUntilMs = 0L;

    private static final String[] PROMPT_KEYWORDS = {
            "captcha", "verify", "verification", "afk check", "macro check", "bot check",
            "are you there", "are you afk", "you are frozen", "you have been frozen",
            "screenshare", "screen share", "staff check", "mod check", "type the code",
            "enter the code", "solve the captcha", "respond within", "do not log out"
    };

    private static final String[] DM_OR_STAFF_MARKERS = {
            "whispers to you", "-> you]", "-> me]", "[msg]", "[pm]", "[whisper]",
            "[staff]", "[mod]", "[moderator]", "[admin]", "[helper]", "[sr.mod]", "[owner]"
    };

    private StaffSafetyGuard() {}

    public static void reset() {
        pendingTeleportNotice.set(null);
        pendingPromptNotice.set(null);
        pendingObstructionNotice.set(null);
        pendingSyncCheck.set(null);
        ownRecentPlacedUntilMs.clear();
        lastWorldJoinOrSessionResetMs = System.currentTimeMillis();
        expectedPearlTeleportUntilMs = 0L;
    }

    public static void allowExpectedPearlTeleport(long durationMs) {
        expectedPearlTeleportUntilMs = System.currentTimeMillis() + Math.max(0L, durationMs);
    }

    public static void recordOwnPlacedPos(BlockPos pos) {
        if (pos == null) return;
        long now = System.currentTimeMillis();
        ownRecentPlacedUntilMs.put(pos.immutable(), now + 4000L);
        if (ownRecentPlacedUntilMs.size() > 64) {
            ownRecentPlacedUntilMs.entrySet().removeIf(e -> e.getValue() < now);
        }
    }

    public static String consumeTeleportAlert() {
        return pendingTeleportNotice.getAndSet(null);
    }

    public static String consumePromptAlert() {
        return pendingPromptNotice.getAndSet(null);
    }

    public static String consumeObstructionAlert() {
        return pendingObstructionNotice.getAndSet(null);
    }

    /**
     * Evaluates a previously captured server PlayerPosition sync on the client tick AFTER vanilla
     * has applied the packet. Ignores harmless sub-block scaffolding/stair resyncs (< 0.75b and < 22 deg),
     * while still catching real teleports, setbacks, and forced moderator rotation snaps!
     */
    public static void evaluatePendingTeleportSync(LocalPlayer player) {
        PendingSyncCheck chk = pendingSyncCheck.getAndSet(null);
        if (chk == null || player == null) return;
        if (System.currentTimeMillis() - chk.capturedAtMs() > 1500L) return;

        double moved = player.position().distanceTo(chk.prePos());
        float dYaw = Math.abs(net.minecraft.util.Mth.wrapDegrees(player.getYRot() - chk.preYRot()));
        float dPitch = Math.abs(player.getXRot() - chk.preXRot());
        if (moved >= 0.75 || dYaw >= 22.0f || dPitch >= 22.0f) {
            pendingTeleportNotice.compareAndSet(null,
                    String.format(Locale.US, "§e[Sleek] Paused — server teleport/sync (%.1fb)!", moved));
        } else {
            com.sleek.SleekClient.debugLog("[Sleek] Ignored harmless server micro-resync ({}b, dYaw={})",
                    String.format(Locale.US, "%.2f", moved), String.format(Locale.US, "%.1f", dYaw));
        }
    }

    /**
     * Called from ProtocolTrace.recordInbound on the network thread.
     * Uses safe reflection for chat/title packets so it stays resilient across MC 26.3 packet record changes.
     */
    public static void onInboundPacket(Packet<?> packet) {
        if (packet == null) return;
        SleekConfig cfg = SleekConfig.get();
        if (!cfg.pauseOnTeleport && !cfg.pauseOnServerPrompt) return;

        long now = System.currentTimeMillis();
        // Grace window right after joining/resetting session so login teleports & welcome titles never false-trigger
        if (now - lastWorldJoinOrSessionResetMs < 2500L) return;

        String simple = packet.getClass().getSimpleName();

        // 1. Server-forced teleport / position sync (snapshots pre-packet pos/rot on client thread FIFO before vanilla applies it)
        if (cfg.pauseOnTeleport && simple.contains("PlayerPosition")) {
            if (now <= expectedPearlTeleportUntilMs) {
                expectedPearlTeleportUntilMs = 0L;
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> {
                    LocalPlayer p = mc.player;
                    if (p != null) {
                        pendingSyncCheck.compareAndSet(null,
                                new PendingSyncCheck(p.position(), p.getYRot(), p.getXRot(), System.currentTimeMillis()));
                    }
                });
            }
            return;
        }

        // 2. Unexpected solid block placed right in front of the player's face (classic moderator block-check)
        if (cfg.pauseOnServerPrompt && packet instanceof ClientboundBlockUpdatePacket bu) {
            checkUnexpectedFaceBlock(bu, now);
            return;
        }

        if (!cfg.pauseOnServerPrompt) return;

        // 3. Server Title / Subtitle
        if (simple.contains("SetTitleText") || simple.contains("SetSubtitleText")) {
            String text = extractPacketText(packet);
            if (text != null && !text.isBlank()) {
                pendingPromptNotice.compareAndSet(null,
                        "§e[Sleek] Paused — server title alert: " + abbreviate(text, 44));
            }
            return;
        }

        // 4. Actionbar text (only pause on staff/captcha/AFK/freeze keywords so normal SMP HUDs don't false-trigger)
        if (simple.contains("SetActionBarText")) {
            String text = extractPacketText(packet);
            if (text != null && containsPromptKeyword(text)) {
                pendingPromptNotice.compareAndSet(null,
                        "§e[Sleek] Paused — actionbar prompt: " + abbreviate(text, 44));
            }
            return;
        }

        // 5. System / Player / Disguised chat packets
        if (simple.contains("SystemChat") || simple.contains("PlayerChat") || simple.contains("DisguisedChat")) {
            boolean isOverlay = simple.contains("SystemChat") && isOverlayChatPacket(packet);
            String text = extractPacketText(packet);
            if (text == null || text.isBlank()) return;
            if (text.startsWith("[Sleek]")) return;

            if (isOverlay) {
                if (containsPromptKeyword(text)) {
                    pendingPromptNotice.compareAndSet(null,
                            "§e[Sleek] Paused — overlay prompt: " + abbreviate(text, 44));
                }
                return;
            }

            if (containsPromptKeyword(text) || containsDirectOrStaffMarker(text) || mentionsLocalPlayer(text)) {
                pendingPromptNotice.compareAndSet(null,
                        "§e[Sleek] Paused — chat/staff prompt: " + abbreviate(text, 44));
            }
        }
    }

    private static void checkUnexpectedFaceBlock(ClientboundBlockUpdatePacket bu, long now) {
        try {
            BlockPos pos = bu.getPos();
            BlockState newState = bu.getBlockState();
            if (pos == null || newState == null || newState.isAir() || newState.canBeReplaced()) return;
            if (newState.is(Blocks.WATER) || newState.is(Blocks.LAVA) || newState.is(Blocks.SAND)
                    || newState.is(Blocks.GRAVEL) || newState.is(Blocks.SCAFFOLDING)) {
                return;
            }
            Long ownUntil = ownRecentPlacedUntilMs.get(pos);
            if (ownUntil != null && now <= ownUntil) return;

            Minecraft mc = Minecraft.getInstance();
            if (mc == null) return;
            BlockPos immutablePos = pos.immutable();
            mc.execute(() -> {
                try {
                    LocalPlayer player = mc.player;
                    ClientLevel level = mc.level;
                    if (player == null || level == null || !level.isLoaded(immutablePos)) return;

                    // Only flag blocks placed directly at head/eye level within 1.8 blocks of the player's eyes
                    Vec3 eye = player.getEyePosition();
                    Vec3 center = Vec3.atCenterOf(immutablePos);
                    double distSq = eye.distanceToSqr(center);
                    if (distSq > 1.85 * 1.85) return;
                    if (Math.abs(center.y - eye.y) > 0.85) return;

                    // Ignore if it's an expected blueprint block or one of Sleek's own temporary support blocks
                    if (com.sleek.blueprint.BlueprintManager.isOccupiedByBlueprint(immutablePos)) return;
                    if (com.sleek.human.ScaffoldController.isBlockingPlacedTempSolid(immutablePos)) return;

                    // Ignore same-block state updates (e.g., chest lid opening/closing, double-chest updates, redstone ticks)
                    // as well as tagged supply chests or containers currently open/accessed during restocking
                    BlockState existing = level.getBlockState(immutablePos);
                    if (existing.getBlock() == newState.getBlock()) return;
                    if (com.sleek.survival.SurvivalSupplyManager.isTaggedChestBlock(level, immutablePos)) return;
                    if (com.sleek.survival.SurvivalSupplyManager.isSupplyContainer(newState)
                            && (com.sleek.survival.SurvivalSupplyManager.isBusy()
                            || player.containerMenu != player.inventoryMenu)) {
                        return;
                    }

                    // Only trigger if the block was placed in front of where the player is looking
                    Vec3 look = player.getViewVector(1.0f);
                    Vec3 toBlock = center.subtract(eye).normalize();
                    if (look.dot(toBlock) > 0.45) {
                        pendingObstructionNotice.compareAndSet(null,
                                "§e[Sleek] Paused — unexpected block placed in front of you!");
                    }
                } catch (Throwable ignored) {}
            });
        } catch (Throwable ignored) {}
    }

    public static AbstractClientPlayer findNearbyRealPlayer(Minecraft mc, double radius) {
        if (mc == null || mc.level == null || mc.player == null) return null;
        ClientLevel level = mc.level;
        LocalPlayer self = mc.player;
        double maxDistSq = radius * radius;
        var connection = mc.getConnection();
        AbstractClientPlayer nearest = null;
        double bestSq = maxDistSq;

        for (AbstractClientPlayer other : level.players()) {
            if (other == self || !other.isAlive() || other.isSpectator()) continue;
            double dSq = other.distanceToSqr(self);
            if (dSq > bestSq) continue;
            // Filter out fake anticheat NPCs not present in tab list when connection info is available
            if (connection != null) {
                var info = connection.getPlayerInfo(other.getUUID());
                if (info == null) continue;
            }
            bestSq = dSq;
            nearest = other;
        }
        return nearest;
    }

    private static boolean containsPromptKeyword(String text) {
        String lower = stripFormatting(text).toLowerCase(Locale.ROOT);
        for (String kw : PROMPT_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private static boolean containsDirectOrStaffMarker(String text) {
        String lower = stripFormatting(text).toLowerCase(Locale.ROOT);
        for (String m : DM_OR_STAFF_MARKERS) {
            if (lower.contains(m)) return true;
        }
        return false;
    }

    private static boolean mentionsLocalPlayer(String text) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) return false;
            String myName = mc.player.getName().getString();
            if (myName == null || myName.length() < 3) return false;
            String clean = stripFormatting(text).toLowerCase(Locale.ROOT);
            String lowerName = myName.toLowerCase(Locale.ROOT);
            // Avoid matching our own outgoing chat prefix "<MyName> ..."
            if (clean.startsWith("<" + lowerName + ">") || clean.startsWith(lowerName + ":")) {
                return false;
            }
            return clean.contains(lowerName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isOverlayChatPacket(Packet<?> packet) {
        for (String methodName : new String[]{"overlay", "isOverlay"}) {
            try {
                Method m = packet.getClass().getMethod(methodName);
                Object res = m.invoke(packet);
                if (res instanceof Boolean b) return b;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static String extractPacketText(Packet<?> packet) {
        for (String methodName : new String[]{"text", "content", "unsignedContent", "message"}) {
            try {
                Method m = packet.getClass().getMethod(methodName);
                Object val = m.invoke(packet);
                if (val instanceof Component comp) {
                    return comp.getString();
                }
                if (val instanceof String s && !s.isEmpty()) {
                    return s;
                }
            } catch (Throwable ignored) {}
        }
        // Fallback for PlayerChatPacket signed body content
        try {
            Method bodyMethod = packet.getClass().getMethod("body");
            Object body = bodyMethod.invoke(packet);
            if (body != null) {
                Method contentMethod = body.getClass().getMethod("content");
                Object content = contentMethod.invoke(body);
                if (content instanceof String s && !s.isEmpty()) return s;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String stripFormatting(String s) {
        if (s == null) return "";
        return s.replaceAll("§[0-9a-fk-orA-FK-OR]", "").trim();
    }

    private static String abbreviate(String s, int maxLen) {
        String clean = stripFormatting(s).replace('\n', ' ');
        return clean.length() <= maxLen ? clean : (clean.substring(0, maxLen - 1) + "…");
    }
}
