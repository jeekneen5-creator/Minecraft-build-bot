package com.sleek.mixin;

import com.sleek.conformance.TranslationProbeGuard;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(TranslatableContents.class)
public abstract class TranslatableContentsMixin {
    @Shadow
    @Final
    private String key;

    @Shadow
    private Language decomposedWith;

    @Inject(
            method = "visit(Lnet/minecraft/network/chat/FormattedText$ContentConsumer;)Ljava/util/Optional;",
            at = @At("HEAD")
    )
    private void sleek$clearCacheBeforeVisitPlain(CallbackInfoReturnable<?> cir) {
        if (TranslationProbeGuard.shouldSuppress(this.key)) {
            this.decomposedWith = null;
        }
    }

    @Inject(
            method = "visit(Lnet/minecraft/network/chat/FormattedText$ContentConsumer;)Ljava/util/Optional;",
            at = @At("RETURN")
    )
    private void sleek$clearCacheAfterVisitPlain(CallbackInfoReturnable<?> cir) {
        if (TranslationProbeGuard.shouldSuppress(this.key)) {
            this.decomposedWith = null;
        }
    }

    @Inject(
            method = "visit(Lnet/minecraft/network/chat/FormattedText$StyledContentConsumer;Lnet/minecraft/network/chat/Style;)Ljava/util/Optional;",
            at = @At("HEAD")
    )
    private void sleek$clearCacheBeforeVisitStyled(CallbackInfoReturnable<?> cir) {
        if (TranslationProbeGuard.shouldSuppress(this.key)) {
            this.decomposedWith = null;
        }
    }

    @Inject(
            method = "visit(Lnet/minecraft/network/chat/FormattedText$StyledContentConsumer;Lnet/minecraft/network/chat/Style;)Ljava/util/Optional;",
            at = @At("RETURN")
    )
    private void sleek$clearCacheAfterVisitStyled(CallbackInfoReturnable<?> cir) {
        if (TranslationProbeGuard.shouldSuppress(this.key)) {
            this.decomposedWith = null;
        }
    }
}