package com.sleek.mixin;

import com.sleek.conformance.TranslationProbeGuard;
import net.minecraft.client.resources.language.ClientLanguage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLanguage.class)
public abstract class ClientLanguageMixin {
    @Inject(method = "getOrDefault", at = @At("HEAD"), cancellable = true)
    private void sleek$suppressProbeKey(String key, String defaultValue, CallbackInfoReturnable<String> cir) {
        if (TranslationProbeGuard.shouldSuppress(key)) {
            cir.setReturnValue(defaultValue);
        }
    }

    @Inject(method = "has", at = @At("HEAD"), cancellable = true)
    private void sleek$suppressProbeHas(String key, CallbackInfoReturnable<Boolean> cir) {
        if (TranslationProbeGuard.shouldSuppress(key)) {
            cir.setReturnValue(false);
        }
    }
}