package com.sleek.mixin;

import com.sleek.conformance.BrandChannelFilter;
import com.sleek.conformance.ProtocolTrace;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientHandshakePacketListenerImpl.class)
public abstract class ClientHandshakePacketListenerImplMixin {
    @Shadow
    @Final
    private Connection connection;

    @Inject(method = "handleLoginFinished", at = @At("HEAD"))
    private void sleek$beforeLoginFinished(ClientboundLoginFinishedPacket packet, CallbackInfo ci) {
        BrandChannelFilter.resetForConnection(this.connection);
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void sleek$onLoginDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        if (details != null && details.reason() != null) {
            ProtocolTrace.onDisconnect("ClientHandshakePacketListener.onDisconnect: " + details.reason().getString());
        }
    }
}