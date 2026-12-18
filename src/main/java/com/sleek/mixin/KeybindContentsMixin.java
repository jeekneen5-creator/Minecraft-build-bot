package com.sleek.mixin;

import com.sleek.conformance.TranslationProbeGuard;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.KeybindContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(KeybindContents.class)
public abstract class KeybindContentsMixin {
    @Shadow
    @Final
    private String name;

    @Inject(method = "getNestedComponent", at = @At("HEAD"), cancellable = true)
    private void sleek$suppressProbeKeybind(CallbackInfoReturnable<Component> cir) {
        if (TranslationProbeGuard.shouldSuppress(this.name)) {
            cir.setReturnValue(Component.literal(this.name));
        }
    }
}