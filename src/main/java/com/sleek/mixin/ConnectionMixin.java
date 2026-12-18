package com.sleek.mixin;

import com.sleek.conformance.BrandChannelFilter;
import com.sleek.conformance.ProtocolTrace;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public abstract class ConnectionMixin {
    @Shadow
    @Final
    private PacketFlow receiving;

    @Shadow
    private void doSendPacket(Packet<?> packet, ChannelFutureListener listener, boolean flush) {}

    @Unique
    private static final ThreadLocal<Boolean> SLEEK_BYPASS_SEND = ThreadLocal.withInitial(() -> false);

    @Inject(method = "doSendPacket", at = @At("HEAD"), cancellable = true)
    private void sleek$onSendPacket(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
        if (this.receiving != PacketFlow.CLIENTBOUND) return;
        if (SLEEK_BYPASS_SEND.get()) {
            ProtocolTrace.recordOutbound((Connection) (Object) this, packet);
            return;
        }

        BrandChannelFilter.FilterOutcome outcome = BrandChannelFilter.filterOutbound((Connection) (Object) this, packet);
        if (outcome.drop()) {
            ci.cancel();
            return;
        }
        if (outcome.replacement() != null) {
            SLEEK_BYPASS_SEND.set(true);
            try {
                this.doSendPacket(outcome.replacement(), listener, flush);
            } finally {
                SLEEK_BYPASS_SEND.set(false);
            }
            ci.cancel();
            return;
        }
        ProtocolTrace.recordOutbound((Connection) (Object) this, packet);
    }

    @Inject(
            method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD")
    )
    private void sleek$onReceivePacket(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        if (this.receiving != PacketFlow.CLIENTBOUND) return;
        ProtocolTrace.recordInbound((Connection) (Object) this, packet);
    }

    @Inject(method = "disconnect(Lnet/minecraft/network/DisconnectionDetails;)V", at = @At("HEAD"))
    private void sleek$onDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        if (this.receiving != PacketFlow.CLIENTBOUND) return;
        if (details != null && details.reason() != null) {
            ProtocolTrace.onDisconnect("Connection.disconnect: " + details.reason().getString());
        }
    }
}