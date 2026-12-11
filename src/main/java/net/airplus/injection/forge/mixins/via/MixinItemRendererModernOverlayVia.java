package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernBlockOverlay;
import net.airplus.via.ViaModernBlockVisuals;
import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.IBakedModel;
import net.minecraft.util.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Honey and other transparent modern states must not inherit a solid proxy's black overlay.
 *  源方块的遮挡判定合并进了 render.MixinItemRenderer 的 @Redirect（同一指令只能有一个 Redirect）。 */
@Mixin(ItemRenderer.class)
public abstract class MixinItemRendererModernOverlayVia {
    @ModifyArg(method="renderOverlays",at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/ItemRenderer;renderBlockInHand(FLnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V"),index=1,require=1,expect=1,allow=1)
    private TextureAtlasSprite airplus$sourceOverlayTexture(TextureAtlasSprite nativeSprite){
        BlockPos source=ViaModernBlockOverlay.source();
        IBakedModel model=source==null?null:ViaModernBlockVisuals.model(source);
        return model==null||model.getParticleTexture()==null?nativeSprite:model.getParticleTexture();
    }
}
