package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernBlockVisuals;
import net.airplus.via.ViaModernBlockRenderCatalog;
import net.airplus.via.ViaModernSpecialBlockVisuals;
import net.airplus.via.ViaModernWorldProtocol;
import java.util.Iterator;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumWorldBlockLayer;
import net.minecraft.world.IBlockAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets source geometry reach the dispatcher when ViaBackwards used an air proxy. */
@Mixin(RenderChunk.class)
public abstract class MixinRenderChunkModernVia {
    @Unique private BlockPos airplus$sourceRenderPosition;
    @Unique private int airplus$sourceRenderState=-1;

    // Both vanilla/Forge's MutableBlockPos and OptiFine's BlockPosM use this iterator.
    // Capturing here avoids depending on their different chunk-cache types or locals.
    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Ljava/util/Iterator;next()Ljava/lang/Object;",remap=false),
            require=1,expect=1,allow=1)
    private Object airplus$captureSourceRenderPosition(Iterator<?> iterator) {
        Object next=iterator.next();
        airplus$sourceRenderPosition=next instanceof BlockPos?(BlockPos)next:null;
        airplus$sourceRenderState=ViaModernWorldProtocol.state(airplus$sourceRenderPosition);
        return next;
    }

    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;getRenderType()I"),
            require=1,expect=1,allow=1)
    private int airplus$renderSourceAirProxy(Block block) {
        return ViaModernBlockVisuals.renderType(block,airplus$sourceRenderPosition);
    }

    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/world/IBlockAccess;extendedLevelsInChunkCache()Z"),require=0,allow=1)
    private boolean airplus$sourceSectionIsNotEmpty(IBlockAccess cache) {
        return cache.extendedLevelsInChunkCache()&&!ViaModernWorldProtocol.hasRenderableSection(((RenderChunk)(Object)this).getPosition());
    }

    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;isOpaqueCube()Z"),require=1,expect=1,allow=1)
    private boolean airplus$sourceChunkOcclusion(Block block) {
        return ViaModernBlockRenderCatalog.opaque(airplus$sourceRenderState,block.isOpaqueCube());
    }

    // Forge admits each layer through canRenderInLayer, while vanilla/OptiFine query getBlockLayer.
    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;canRenderInLayer(Lnet/minecraft/util/EnumWorldBlockLayer;)Z",remap=false),require=0,allow=1)
    private boolean airplus$sourceForgeLayer(Block block,EnumWorldBlockLayer layer) {
        if(!ViaModernBlockVisuals.hasModel(airplus$sourceRenderState))return block.canRenderInLayer(layer);
        return layer==ViaModernBlockRenderCatalog.renderLayer(airplus$sourceRenderState,block.getBlockLayer());
    }

    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;getBlockLayer()Lnet/minecraft/util/EnumWorldBlockLayer;"),require=0,allow=1)
    private EnumWorldBlockLayer airplus$sourceNativeLayer(Block block) {
        return ViaModernBlockVisuals.hasModel(airplus$sourceRenderState)?ViaModernBlockRenderCatalog.renderLayer(airplus$sourceRenderState,block.getBlockLayer()):block.getBlockLayer();
    }

    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;hasTileEntity(Lnet/minecraft/block/state/IBlockState;)Z",remap=false),require=0,allow=1)
    private boolean airplus$sourceForgeTileRenderer(Block block,IBlockState state) {
        return !ViaModernSpecialBlockVisuals.replacesNativeRenderer(airplus$sourceRenderState)&&block.hasTileEntity(state);
    }

    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;hasTileEntity()Z"),require=0,allow=1)
    private boolean airplus$sourceNativeTileRenderer(Block block) {
        return !ViaModernSpecialBlockVisuals.replacesNativeRenderer(airplus$sourceRenderState)&&block.hasTileEntity();
    }

    // OptiFine M5 replaces both native/Forge calls with its reflection bridge.
    @Redirect(method="rebuildChunk(FFFLnet/minecraft/client/renderer/chunk/ChunkCompileTaskGenerator;)V",
            at=@At(value="INVOKE",target="Lnet/optifine/reflect/ReflectorForge;blockHasTileEntity(Lnet/minecraft/block/state/IBlockState;)Z",remap=false),require=0,allow=1)
    private boolean airplus$sourceOptifineTileRenderer(IBlockState state) {
        return !ViaModernSpecialBlockVisuals.replacesNativeRenderer(airplus$sourceRenderState)&&state.getBlock().hasTileEntity(state);
    }
}
