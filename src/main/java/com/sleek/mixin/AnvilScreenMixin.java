package com.sleek.mixin;

import com.sleek.conformance.TranslationProbeGuard;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AnvilScreen.class)
public abstract class AnvilScreenMixin {
    @Inject(method = "subInit", at = @At("HEAD"))
    private void sleek$enterAnvilSubInit(CallbackInfo ci) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "subInit", at = @At("RETURN"))
    private void sleek$exitAnvilSubInit(CallbackInfo ci) {
        TranslationProbeGuard.exitScope();
    }

    @Inject(method = "slotChanged", at = @At("HEAD"))
    private void sleek$enterAnvilSlotChanged(AbstractContainerMenu menu, int slot, ItemStack stack, CallbackInfo ci) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "slotChanged", at = @At("RETURN"))
    private void sleek$exitAnvilSlotChanged(AbstractContainerMenu menu, int slot, ItemStack stack, CallbackInfo ci) {
        TranslationProbeGuard.exitScope();
    }

    @Inject(method = "onNameChanged", at = @At("HEAD"))
    private void sleek$enterAnvilNameChanged(String name, CallbackInfo ci) {
        TranslationProbeGuard.enterScope();
    }

    @Inject(method = "onNameChanged", at = @At("RETURN"))
    private void sleek$exitAnvilNameChanged(String name, CallbackInfo ci) {
        TranslationProbeGuard.exitScope();
    }
}