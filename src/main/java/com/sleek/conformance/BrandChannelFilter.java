package com.sleek.conformance;

import com.sleek.SleekClient;
import com.sleek.config.SleekConfig;
import com.sleek.conformance.core.ProbeFilterMath;
import net.minecraft.client.ClientBrandRetriever;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import net.minecraft.resources.Identifier;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public final class BrandChannelFilter {
    public record FilterOutcome(boolean drop, Packet<?> replacement) {
        static final FilterOutcome ALLOW = new FilterOutcome(false, null);
        static final FilterOutcome DROP = new FilterOutcome(true, null);
    }

    private static final class ConnState {
        boolean inConfiguration = false;
        boolean brandSentInPhase = false;
    }

    private static final Map<Connection, ConnState> STATES = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<String> LOGGED_STRIP_ERRORS = ConcurrentHashMap.newKeySet();

    private BrandChannelFilter() {}

    public static void resetForConnection(Connection conn) {
        if (conn == null) return;
        STATES.put(conn, new ConnState());
    }

    public static FilterOutcome filterOutbound(Connection conn, Packet<?> packet) {
        SleekConfig.VanillaParityConfig vp = SleekConfig.get().vanillaParity;
        ConnState state = conn != null ? STATES.computeIfAbsent(conn, k -> new ConnState()) : new ConnState();

        if (packet instanceof ServerboundLoginAcknowledgedPacket) {
            state.inConfiguration = true;
            state.brandSentInPhase = false;
            return FilterOutcome.ALLOW;
        }
        if (packet instanceof ServerboundFinishConfigurationPacket) {
            state.inConfiguration = false;
            return FilterOutcome.ALLOW;
        }

        if (!(packet instanceof ServerboundCustomPayloadPacket(CustomPacketPayload payload))) {
            return FilterOutcome.ALLOW;
        }

        Identifier id = payload.type().id();

        if (id.equals(BrandPayload.TYPE.id())) {
            if (vp.spoofVanillaBrand) {
                if (!state.inConfiguration || state.brandSentInPhase) {
                    if (vp.traceMode) {
                        SleekClient.LOGGER.info("[BrandFilter] Dropped out-of-phase/duplicate brand packet (inConfig={}, alreadySent={})",
                                state.inConfiguration, state.brandSentInPhase);
                    }
                    return FilterOutcome.DROP;
                }
                state.brandSentInPhase = true;
                if (payload instanceof BrandPayload bp && !ClientBrandRetriever.VANILLA_NAME.equals(bp.brand())) {
                    return new FilterOutcome(false, new ServerboundCustomPayloadPacket(new BrandPayload(ClientBrandRetriever.VANILLA_NAME)));
                }
            }
            return FilterOutcome.ALLOW;
        }

        if (!vp.filterRegisterChannels) {
            return FilterOutcome.ALLOW;
        }

        boolean isRegistration = ProbeFilterMath.isRegistrationChannel(id.getNamespace(), id.getPath());

        // In honest Fabric mode (spoofVanillaBrand == false), only strip Sleek's own namespace
        // so standard Fabric API channels stay consistent with the "fabric" client brand.
        if (!vp.spoofVanillaBrand) {
            if (isRegistration) {
                return stripNamespaceFromRegistration(payload, "sleek", vp.traceMode);
            }
            if (ProbeFilterMath.shouldDropCustomPayload(false, id.getNamespace(), id.toString(), null)) {
                if (vp.traceMode) {
                    SleekClient.LOGGER.info("[ChannelFilter] Dropped sleek custom payload {}", id);
                }
                return FilterOutcome.DROP;
            }
            return FilterOutcome.ALLOW;
        }

        List<String> whitelist = vp.registerChannelWhitelist;
        String idStr = id.toString();

        if (isRegistration) {
            if (whitelist == null || whitelist.isEmpty()) {
                if (vp.traceMode) {
                    SleekClient.LOGGER.info("[ChannelFilter] Dropped {} (vanilla empty whitelist)", idStr);
                }
                return FilterOutcome.DROP;
            }
            Packet<?> filtered = filterRegistrationPayload(payload, whitelist);
            if (filtered == null) {
                if (vp.traceMode) {
                    SleekClient.LOGGER.info("[ChannelFilter] Dropped {} (no whitelisted channels)", idStr);
                }
                return FilterOutcome.DROP;
            }
            return new FilterOutcome(false, filtered);
        }

        if (ProbeFilterMath.shouldDropCustomPayload(true, id.getNamespace(), idStr, whitelist)) {
            if (vp.traceMode) {
                SleekClient.LOGGER.info("[ChannelFilter] Dropped non-vanilla custom payload {}", idStr);
            }
            return FilterOutcome.DROP;
        }
        return FilterOutcome.ALLOW;
    }

    private static FilterOutcome stripNamespaceFromRegistration(CustomPacketPayload payload, String blockedNamespace, boolean traceMode) {
        try {
            Method channelsAccessor = payload.getClass().getMethod("channels");
            Object raw = channelsAccessor.invoke(payload);
            if (!(raw instanceof List<?> rawList)) {
                String key = payload.getClass().getName() + ":non-list";
                if (LOGGED_STRIP_ERRORS.add(key)) {
                    SleekClient.LOGGER.warn("[ChannelFilter] Expected List from {}.channels(), got {}; dropping fail-closed.",
                            payload.getClass().getName(), raw == null ? "null" : raw.getClass().getName());
                }
                return FilterOutcome.DROP;
            }
            List<Identifier> kept = new ArrayList<>();
            boolean removedAny = false;
            for (Object item : rawList) {
                if (item instanceof Identifier chan) {
                    if (ProbeFilterMath.shouldKeepRegisteredChannel(chan.toString(), chan.getNamespace(), false, blockedNamespace, null)) {
                        kept.add(chan);
                    } else {
                        removedAny = true;
                    }
                }
            }
            if (!removedAny) return FilterOutcome.ALLOW;
            if (kept.isEmpty()) {
                if (traceMode) {
                    SleekClient.LOGGER.info("[ChannelFilter] Dropped {} (only {} channels)", payload.type().id(), blockedNamespace);
                }
                return FilterOutcome.DROP;
            }
            Constructor<?> ctor = payload.getClass().getDeclaredConstructor(CustomPacketPayload.Type.class, List.class);
            ctor.setAccessible(true);
            CustomPacketPayload rebuilt = (CustomPacketPayload) ctor.newInstance(payload.type(), kept);
            return new FilterOutcome(false, new ServerboundCustomPayloadPacket(rebuilt));
        } catch (Throwable t) {
            String key = payload.getClass().getName() + ":" + t.getClass().getName();
            if (LOGGED_STRIP_ERRORS.add(key)) {
                SleekClient.LOGGER.warn("[ChannelFilter] Failed to strip '{}' from {} ({}); dropping fail-closed.",
                        blockedNamespace, payload.getClass().getName(), t.getMessage());
            }
            return FilterOutcome.DROP;
        }
    }

    private static Packet<?> filterRegistrationPayload(CustomPacketPayload payload, List<String> whitelist) {
        try {
            Method channelsAccessor = payload.getClass().getMethod("channels");
            Object raw = channelsAccessor.invoke(payload);
            if (!(raw instanceof List<?> rawList)) return null;
            List<Identifier> kept = new ArrayList<>();
            for (Object item : rawList) {
                if (item instanceof Identifier chan
                        && ProbeFilterMath.shouldKeepRegisteredChannel(chan.toString(), chan.getNamespace(), true, null, whitelist)) {
                    kept.add(chan);
                }
            }
            if (kept.isEmpty()) return null;
            Constructor<?> ctor = payload.getClass().getDeclaredConstructor(CustomPacketPayload.Type.class, List.class);
            ctor.setAccessible(true);
            CustomPacketPayload rebuilt = (CustomPacketPayload) ctor.newInstance(payload.type(), kept);
            return new ServerboundCustomPayloadPacket(rebuilt);
        } catch (Throwable t) {
            SleekClient.debugLog("[ChannelFilter] Could not reflectively filter RegistrationPayload ({}); dropping.", t.getMessage());
            return null;
        }
    }
}