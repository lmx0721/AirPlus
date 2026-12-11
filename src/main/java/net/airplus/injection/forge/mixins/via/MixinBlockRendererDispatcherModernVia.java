package net.airplus.injection.forge.mixins.via;
import net.airplus.via.ViaModernBlockVisuals;
import net.airplus.via.ViaModernBlockRenderCatalog;
import net.airplus.via.ViaModernWorldProtocol;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.client.resources.model.IBakedModel;
import net.minecraft.util.BlockPos;
import net.minecraft.world.IBlockAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(BlockRendererDispatcher.class)
public abstract class MixinBlockRendererDispatcherModernVia {
    /** The native damage path queries BlockModelShapes directly, bypassing getModelFromBlockState. */
    @Inject(method="renderBlockDamage",at=@At("HEAD"),cancellable=true,require=1)
    private void airplus$sourceBlockDamage(IBlockState state,BlockPos pos,TextureAtlasSprite sprite,IBlockAccess world,CallbackInfo callback){
        IBakedModel model=ViaModernBlockVisuals.model(pos);
        if(model!=null){
            IBakedModel damage=new SimpleBakedModel.Builder(model,sprite).makeBakedModel();
            ((BlockRendererDispatcher)(Object)this).getBlockModelRenderer().renderModel(world,damage,state,pos,Tessellator.getInstance().getWorldRenderer());
            callback.cancel();
        }else if(ViaModernBlockRenderCatalog.invisible(ViaModernWorldProtocol.state(pos)))callback.cancel();
    }
    @Inject(method="getModelFromBlockState",at=@At("RETURN"),cancellable=true,require=1)
    private void airplus$sourceBlockModel(IBlockState state,IBlockAccess world,BlockPos pos,CallbackInfoReturnable<IBakedModel> callback){IBakedModel model=ViaModernBlockVisuals.model(pos);if(model!=null)callback.setReturnValue(model);}
    @Inject(method="renderBlock(Lnet/minecraft/block/state/IBlockState;Lnet/minecraft/util/BlockPos;Lnet/minecraft/world/IBlockAccess;Lnet/minecraft/client/renderer/WorldRenderer;)Z",at=@At("HEAD"),cancellable=true,require=1,expect=1,allow=1)
    private void airplus$renderSourceBlock(IBlockState state,BlockPos pos,IBlockAccess world,WorldRenderer buffer,CallbackInfoReturnable<Boolean> callback){
        IBakedModel model=ViaModernBlockVisuals.model(pos);
        if(model!=null)callback.setReturnValue(((BlockRendererDispatcher)(Object)this).getBlockModelRenderer().renderModel(world,model,state,pos,buffer,true));
    }
}
