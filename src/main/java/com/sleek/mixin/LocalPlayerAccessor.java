package com.sleek.mixin;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LocalPlayer.class)
public interface LocalPlayerAccessor {
    @Accessor("xLast")
    double sleek$getLastSentX();

    @Accessor("yLast")
    double sleek$getLastSentY();

    @Accessor("zLast")
    double sleek$getLastSentZ();

    @Accessor("yRotLast")
    float sleek$getLastSentYRot();

    @Accessor("xRotLast")
    float sleek$getLastSentXRot();
}