package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernWorldProtocol;
import net.minecraft.client.renderer.chunk.RenderChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The OptiFine half of MixinRenderChunkModernVia: OptiFine asks its own helper whether a chunk
 * section is empty. The helper only exists with OptiFine, so this mixin is applied only then
 * (see OptifineMixinGate).
 */
@Mixin(RenderChunk.class)
public abstract class MixinRenderChunkOptifineVia {
    // OptiFine M5 replaces the interface query with this private helper.
    @Inject(method="isChunkRegionEmpty()Z",at=@At("RETURN"),cancellable=true,remap=false,require=0)
    private void airplus$sourceOptifineSection(CallbackInfoReturnable<Boolean> callback) {
        if(callback.getReturnValue()&&ViaModernWorldProtocol.hasRenderableSection(((RenderChunk)(Object)this).getPosition()))callback.setReturnValue(false);
    }
}
