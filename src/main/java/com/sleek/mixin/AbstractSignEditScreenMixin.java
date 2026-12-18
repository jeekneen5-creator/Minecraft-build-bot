package com.sleek.mixin;

import com.sleek.conformance.TranslationProbeGuard;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractSignEditScreen.class)
public abstract class AbstractSignEditScreenMixin {
    @Inject(method = "init", at = @At("HEAD"))
    private void sleek$enterSignInit(CallbackInfo ci) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void sleek$exitSignInit(CallbackInfo ci) {
        TranslationProbeGuard.exitScope();
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void sleek$enterSignRemoved(CallbackInfo ci) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "removed", at = @At("RETURN"))
    private void sleek$exitSignRemoved(CallbackInfo ci) {
        TranslationProbeGuard.exitScope();
    }
}