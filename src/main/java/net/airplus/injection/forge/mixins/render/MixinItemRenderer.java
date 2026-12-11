/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.render;

import net.airplus.features.module.modules.render.FreeCam;
import net.airplus.via.ViaModernBlockOverlay;
import net.airplus.via.ViaOffhandBridge;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.util.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ItemRenderer.class)
public class MixinItemRenderer {

    // 该注入点同时被 via.MixinItemRendererModernOverlayVia 使用；同一指令只能存在一个 @Redirect，
    // 因此把现代方块遮挡判定合并到这里，结果通过 ViaModernBlockOverlay.source() 交给 via 取贴图。
    @Redirect(method = "renderOverlays", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/EntityPlayerSP;isEntityInsideOpaqueBlock()Z"))
    private boolean injectFreeCam(EntityPlayerSP instance) {
        if (ViaOffhandBridge.active()) {
            BlockPos pos = ViaModernBlockOverlay.blockingPosition(instance);
            ViaModernBlockOverlay.source(pos);
            return pos != null;
        }
        ViaModernBlockOverlay.source(null);
        return !FreeCam.INSTANCE.handleEvents() && instance.isEntityInsideOpaqueBlock();
    }
}
