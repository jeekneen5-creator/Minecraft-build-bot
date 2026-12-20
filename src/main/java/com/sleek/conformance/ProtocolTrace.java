package com.sleek.conformance;

import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;
import com.sleek.human.AutoDigController;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundRenameItemPacket;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.world.phys.BlockHitResult;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class ProtocolTrace {
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC);
    private static final Object LOCK = new Object();
    private static final AtomicLong CLIENT_TICK = new AtomicLong(0L);
    private static final ArrayDeque<TraceEntry> RING = new ArrayDeque<>();

    private static final ConcurrentHashMap<Integer, BlockPos> PENDING_SEQ_POS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<BlockPos, Long> UNCONFIRMED_SUPPORT_EXPIRES = new ConcurrentHashMap<>();

    private static TraceEntry lastOutbound = null;
    private static long disconnectLoggedAtMs = 0L;

    public record TraceEntry(long seqId, long timestampMs, long tick, String dir, String summary, boolean isOutbound) {}
    private static final AtomicLong TRACE_SEQ = new AtomicLong(0L);

    private ProtocolTrace() {}

    public static void tickClock() {
        long t = CLIENT_TICK.incrementAndGet();
        if ((t & 31L) == 0L) {
            if (!UNCONFIRMED_SUPPORT_EXPIRES.isEmpty()) {
                UNCONFIRMED_SUPPORT_EXPIRES.entrySet().removeIf(e -> t >= e.getValue());
            }
            if (PENDING_SEQ_POS.size() > 64) {
                PENDING_SEQ_POS.entrySet().removeIf(e -> !UNCONFIRMED_SUPPORT_EXPIRES.containsKey(e.getValue()));
                if (PENDING_SEQ_POS.size() > 256) {
                    PENDING_SEQ_POS.clear();
                }
            }
        }
    }

    public static long getTick() {
        return CLIENT_TICK.get();
    }

    public static void resetSession() {
        synchronized (LOCK) {
            RING.clear();
            lastOutbound = null;
        }
        PENDING_SEQ_POS.clear();
        UNCONFIRMED_SUPPORT_EXPIRES.clear();
        StaffSafetyGuard.reset();
    }

    public static boolean isUnconfirmedSupport(BlockPos supportPos) {
        if (supportPos == null || !SleekConfig.get().vanillaParity.stationaryPlacementGate) return false;
        Long expire = UNCONFIRMED_SUPPORT_EXPIRES.get(supportPos);
        if (expire == null) return false;
        if (CLIENT_TICK.get() >= expire) {
            UNCONFIRMED_SUPPORT_EXPIRES.remove(supportPos, expire);
            return false;
        }
        return true;
    }

    public static void recordOutbound(Connection conn, Packet<?> packet) {
        long nowMs = System.currentTimeMillis();
        long tick = CLIENT_TICK.get();

        if (packet instanceof ServerboundUseItemOnPacket use) {
            BlockHitResult hr = use.hitResult();
            if (hr != null) {
                BlockPos clickedPos = hr.getBlockPos().immutable();
                BlockPos placedCandidate = clickedPos.relative(hr.getDirection()).immutable();
                PENDING_SEQ_POS.put(use.sequence(), placedCandidate);
                UNCONFIRMED_SUPPORT_EXPIRES.put(placedCandidate, tick + 20L);
                StaffSafetyGuard.recordOwnPlacedPos(clickedPos);
                StaffSafetyGuard.recordOwnPlacedPos(placedCandidate);
                StaffSafetyGuard.recordOwnPlacedPos(placedCandidate.above());
            }
        }

        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        if (!vp.traceMode) return;
        if (!vp.traceMovementPackets && packet instanceof ServerboundMovePlayerPacket) return;

        String summary = summarizePacket(packet);
        TraceEntry entry = new TraceEntry(TRACE_SEQ.incrementAndGet(), nowMs, tick, "OUT", summary, true);
        append(entry, vp.traceRingBufferSize);
        SleekClient.LOGGER.info("[Trace {} t={}] OUT {}", TIME_FMT.format(Instant.ofEpochMilli(nowMs)), tick, summary);
    }

    public static void recordInbound(Connection conn, Packet<?> packet) {
        long nowMs = System.currentTimeMillis();
        long tick = CLIENT_TICK.get();

        if (packet instanceof ClientboundBlockChangedAckPacket ack) {
            int seq = ack.sequence();
            PENDING_SEQ_POS.entrySet().removeIf(e -> {
                if (e.getKey() <= seq) {
                    UNCONFIRMED_SUPPORT_EXPIRES.remove(e.getValue());
                    return true;
                }
                return false;
            });
        } else if (packet instanceof ClientboundBlockUpdatePacket bu) {
            UNCONFIRMED_SUPPORT_EXPIRES.remove(bu.getPos());
            AutoDigController.notifyServerBlockUpdate(bu.getPos(), !bu.getBlockState().isAir() && !bu.getBlockState().canBeReplaced());
        } else if (packet instanceof ClientboundSectionBlocksUpdatePacket sbu) {
            sbu.runUpdates((pos, state) -> {
                UNCONFIRMED_SUPPORT_EXPIRES.remove(pos);
                if (!state.isAir() && !state.canBeReplaced()) {
                    AutoDigController.notifyServerBlockUpdate(pos, true);
                }
            });
        }

        if (packet instanceof ClientboundDisconnectPacket dc) {
            onDisconnect("ClientboundDisconnect: " + dc.reason().getString());
        } else if (packet instanceof ClientboundLoginDisconnectPacket ldc) {
            onDisconnect("ClientboundLoginDisconnect: " + ldc.toString());
        }

        StaffSafetyGuard.onInboundPacket(packet);

        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        if (!vp.traceMode) return;

        String summary = summarizePacket(packet);
        TraceEntry entry = new TraceEntry(TRACE_SEQ.incrementAndGet(), nowMs, tick, "IN ", summary, false);
        append(entry, vp.traceRingBufferSize);
        SleekClient.LOGGER.info("[Trace {} t={}] IN  {}", TIME_FMT.format(Instant.ofEpochMilli(nowMs)), tick, summary);
    }

    public static void onDisconnect(String reason) {
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        long nowMs = System.currentTimeMillis();
        if (!vp.traceMode) return;

        List<TraceEntry> snapshot;
        TraceEntry lastOut;
        synchronized (LOCK) {
            if (nowMs - disconnectLoggedAtMs < 500L) return;
            disconnectLoggedAtMs = nowMs;
            snapshot = new ArrayList<>(RING);
            lastOut = lastOutbound;
        }

        SleekClient.LOGGER.warn("========== [Sleek ProtocolTrace DISCONNECT t={} @ {}] ==========",
                CLIENT_TICK.get(), TIME_FMT.format(Instant.ofEpochMilli(nowMs)));
        SleekClient.LOGGER.warn("Reason: {}", reason);
        SleekClient.LOGGER.warn("Packet immediately preceding kick: {}",
                lastOut != null ? ("t=" + lastOut.tick() + " " + lastOut.summary()) : "<none>");
        for (TraceEntry e : snapshot) {
            String marker = (lastOut != null && e.seqId() == lastOut.seqId()) ? "  <<< PRECEDING KICK" : "";
            SleekClient.LOGGER.warn("  [{} t={}] {} {}{}",
                    TIME_FMT.format(Instant.ofEpochMilli(e.timestampMs())), e.tick(), e.dir(), e.summary(), marker);
        }
        SleekClient.LOGGER.warn("==================================================================");
    }

    private static void append(TraceEntry entry, int maxSize) {
        synchronized (LOCK) {
            if (entry.isOutbound()) lastOutbound = entry;
            RING.addLast(entry);
            while (RING.size() > maxSize) RING.removeFirst();
        }
    }

    private static String summarizePacket(Packet<?> packet) {
        String name = packet.getClass().getSimpleName();
        if (packet instanceof ServerboundMovePlayerPacket mp) {
            return String.format(Locale.US, "%s(hasPos=%s,hasRot=%s,pos=[%.4f,%.4f,%.4f],rot=[%.3f,%.3f],ground=%s)",
                    name, mp.hasPosition(), mp.hasRotation(),
                    mp.getX(0.0), mp.getY(0.0), mp.getZ(0.0),
                    mp.getYRot(0f), mp.getXRot(0f), mp.isOnGround());
        }
        if (packet instanceof ServerboundUseItemOnPacket use) {
            BlockHitResult hr = use.hitResult();
            return String.format(Locale.US, "%s(hand=%s,seq=%d,pos=%s,face=%s,loc=[%.3f,%.3f,%.3f])",
                    name, use.hand(), use.sequence(),
                    hr.getBlockPos().toShortString(), hr.getDirection(),
                    hr.getLocation().x, hr.getLocation().y, hr.getLocation().z);
        }
        if (packet instanceof ServerboundCustomPayloadPacket cp) {
            if (cp.payload() instanceof BrandPayload bp) {
                return name + "(minecraft:brand=\"" + bp.brand() + "\")";
            }
            return name + "(" + cp.payload().type().id() + ")";
        }
        if (packet instanceof ServerboundSignUpdatePacket su) {
            return name + "(pos=" + su.pos().toShortString() + ",lines=" + String.join("|", su.lines()) + ")";
        }
        if (packet instanceof ServerboundRenameItemPacket ri) {
            return name + "(name=\"" + ri.getName() + "\")";
        }
        if (packet instanceof ClientboundBlockChangedAckPacket ack) {
            return name + "(seq=" + ack.sequence() + ")";
        }
        if (packet instanceof ClientboundBlockUpdatePacket bu) {
            return name + "(pos=" + bu.getPos().toShortString() + ",state=" + bu.getBlockState().getBlock() + ")";
        }
        return name;
    }
}