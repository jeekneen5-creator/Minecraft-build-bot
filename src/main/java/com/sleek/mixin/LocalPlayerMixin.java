package com.sleek.mixin;

import com.sleek.conformance.RotationFreeze;
import com.sleek.conformance.TranslationProbeGuard;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    @Inject(method = "sendPosition", at = @At("HEAD"))
    private void sleek$beforeSendPosition(CallbackInfo ci) {
        RotationFreeze.enforceOnSendPosition((LocalPlayer) (Object) this);
    }

    @Inject(method = "sendPosition", at = @At("RETURN"))
    private void sleek$afterSendPosition(CallbackInfo ci) {
        RotationFreeze.onSendPositionDone();
    }

    @Inject(method = "openTextEdit", at = @At("HEAD"))
    private void sleek$beforeOpenSignEdit(CallbackInfo ci) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "openTextEdit", at = @At("RETURN"))
    private void sleek$afterOpenSignEdit(CallbackInfo ci) {
        TranslationProbeGuard.exitScope();
    }
}