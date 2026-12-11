package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernItemUsePhysics;
import net.airplus.via.ViaModernWeaponRenderer;
import net.airplus.via.ViaOffhandBridge;
import net.airplus.via.ViaOffhandState;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.model.ModelPlayer;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = RenderPlayer.class, priority = 1500)
public abstract class MixinRenderPlayerOffhandVia {
    @Inject(method = "setModelVisibilities", at = @At("RETURN"), require = 1, expect = 1, allow = 1)
    private void airplus$leftHeldPose(AbstractClientPlayer player, CallbackInfo callback) {
        if (!ViaOffhandBridge.active()) return;
        ModelPlayer model = ((RenderPlayer) (Object) this).getMainModel();
        ItemStack stack = ViaOffhandState.get(player);
        if (ViaOffhandState.using(player) || ViaModernWeaponRenderer.handles(player.getHeldItem())
                || ViaModernWeaponRenderer.handles(stack)) {
            // The native setup otherwise applies the offhand's use timer to the main-hand item.
            model.heldItemRight = player.getHeldItem() == null ? 0 : 1;
            model.aimedBow = false;
        }
        model.heldItemLeft = stack == null ? 0 : ViaOffhandState.using(player)
                && ViaModernItemUsePhysics.isShield(stack) ? 3 : 1;
    }
}
