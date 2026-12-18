package com.sleek.mixin;

import com.sleek.conformance.TranslationProbeGuard;
import net.minecraft.world.inventory.AnvilMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AnvilMenu.class)
public abstract class AnvilMenuMixin {
    @Inject(method = "createResult", at = @At("HEAD"))
    private void sleek$enterAnvilCreateResult(CallbackInfo ci) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "createResult", at = @At("RETURN"))
    private void sleek$exitAnvilCreateResult(CallbackInfo ci) {
        TranslationProbeGuard.exitScope();
    }

    @Inject(method = "setItemName", at = @At("HEAD"))
    private void sleek$enterAnvilSetItemName(String name, CallbackInfoReturnable<Boolean> cir) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "setItemName", at = @At("RETURN"))
    private void sleek$exitAnvilSetItemName(String name, CallbackInfoReturnable<Boolean> cir) {
        TranslationProbeGuard.exitScope();
    }
}