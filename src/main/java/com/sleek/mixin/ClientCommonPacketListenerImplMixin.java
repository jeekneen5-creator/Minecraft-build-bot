package com.sleek.mixin;

import com.sleek.conformance.ProtocolTrace;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.DisconnectionDetails;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientCommonPacketListenerImplMixin {
    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void sleek$onCommonDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        if (details != null && details.reason() != null) {
            ProtocolTrace.onDisconnect("ClientCommonPacketListener.onDisconnect: " + details.reason().getString());
        }
    }
}