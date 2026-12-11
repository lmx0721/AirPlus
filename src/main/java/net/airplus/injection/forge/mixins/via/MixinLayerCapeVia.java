package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.layers.LayerCape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A player wearing an elytra shows the wings (which wear the cape's texture), not the cape as well. */
@Mixin(LayerCape.class)
public abstract class MixinLayerCapeVia {
    @Inject(method = "doRenderLayer", at = @At("HEAD"), cancellable = true)
    private void airplus$wingsInsteadOfCape(AbstractClientPlayer player, float limbSwing, float limbSwingAmount, float partialTicks,
                                         float ageInTicks, float netHeadYaw, float headPitch, float scale, CallbackInfo callbackInfo) {
        if (ViaHooks.wearsElytra(player)) callbackInfo.cancel();
    }
}
