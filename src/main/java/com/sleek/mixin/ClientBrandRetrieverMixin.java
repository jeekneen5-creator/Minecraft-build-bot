package com.sleek.mixin;

import com.sleek.config.SleekConfig;
import net.minecraft.client.ClientBrandRetriever;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ClientBrandRetriever.class, priority = 2000)
public abstract class ClientBrandRetrieverMixin {
    @Inject(method = "getClientModName", at = @At("RETURN"), cancellable = true)
    private static void sleek$forceVanillaBrand(CallbackInfoReturnable<String> cir) {
        if (SleekConfig.get().vanillaParity.spoofVanillaBrand) {
            cir.setReturnValue(ClientBrandRetriever.VANILLA_NAME);
        }
    }
}