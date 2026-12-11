package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernBlockRenderCatalog;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.BlockModelRenderer;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.world.IBlockAccess;
import org.spongepowered.asm.mixin.Dynamic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The OptiFine half of MixinBlockModelRendererModernVia. Its targets only exist with OptiFine, so
 * this mixin is applied only then (see OptifineMixinGate): Mixin 0.7 fails a mixin whose target
 * method is missing, whatever "require" says.
 */
@Mixin(BlockModelRenderer.class)
public abstract class MixinBlockModelRendererOptifineVia {
    // OptiFine M5 moves the actual face query out of both vanilla wrappers.
    @Dynamic("OptiFine M5 BlockModelRenderer.renderModelSmooth")
    @Redirect(method="renderModelSmooth",at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;shouldSideBeRendered(Lnet/minecraft/world/IBlockAccess;Lnet/minecraft/util/BlockPos;Lnet/minecraft/util/EnumFacing;)Z"),require=0,expect=0,allow=1)
    private boolean airplus$sourceOptifineAmbientFace(Block block,IBlockAccess world,BlockPos neighbour,EnumFacing direction) {
        return ViaModernBlockRenderCatalog.shouldRenderFace(block,world,neighbour,direction);
    }

    @Dynamic("OptiFine M5 BlockModelRenderer.renderModelFlat")
    @Redirect(method="renderModelFlat",at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;shouldSideBeRendered(Lnet/minecraft/world/IBlockAccess;Lnet/minecraft/util/BlockPos;Lnet/minecraft/util/EnumFacing;)Z"),require=0,expect=0,allow=1)
    private boolean airplus$sourceOptifineFlatFace(Block block,IBlockAccess world,BlockPos neighbour,EnumFacing direction) {
        return ViaModernBlockRenderCatalog.shouldRenderFace(block,world,neighbour,direction);
    }
}
