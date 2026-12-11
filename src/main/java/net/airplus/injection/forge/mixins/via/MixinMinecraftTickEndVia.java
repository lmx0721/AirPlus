package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 1.21.2+ servers are told when a client tick ends; that follows the real tick, not a second timer. */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftTickEndVia {
    @Inject(method = "runTick", at = @At("RETURN"))
    private void airplus$finishViaClientTick(CallbackInfo callbackInfo) {
        ViaHooks.onClientTickEnd();
    }
}
