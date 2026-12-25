package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernBlockSelection;
import net.airplus.features.module.modules.misc.GhostHand;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.*;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keep native voxel traversal, but test the original source block's outline. */
@Mixin(World.class)
public abstract class MixinWorldModernSelectionVia {
    @Inject(method="rayTraceBlocks(Lnet/minecraft/util/Vec3;Lnet/minecraft/util/Vec3;ZZZ)Lnet/minecraft/util/MovingObjectPosition;",at=@At("HEAD"),require=1,expect=1,allow=1)
    private void airplus$beginSourceRay(Vec3 from,Vec3 to,boolean liquids,boolean ignoreEmpty,boolean lastMiss,CallbackInfoReturnable<MovingObjectPosition> callback){ViaModernBlockSelection.beginRay((World)(Object)this,from,to);}
    @Inject(method="rayTraceBlocks(Lnet/minecraft/util/Vec3;Lnet/minecraft/util/Vec3;ZZZ)Lnet/minecraft/util/MovingObjectPosition;",at=@At("RETURN"),require=1)
    private void airplus$endSourceRay(Vec3 from,Vec3 to,boolean liquids,boolean ignoreEmpty,boolean lastMiss,CallbackInfoReturnable<MovingObjectPosition> callback){ViaModernBlockSelection.endRay();}
    @Redirect(method="rayTraceBlocks(Lnet/minecraft/util/Vec3;Lnet/minecraft/util/Vec3;ZZZ)Lnet/minecraft/util/MovingObjectPosition;",at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;canCollideCheck(Lnet/minecraft/block/state/IBlockState;Z)Z"),require=2,expect=2,allow=2)
    private boolean airplus$sourceRayEnabled(Block block,IBlockState state,boolean liquids){
        AxisAlignedBB[] boxes=ViaModernBlockSelection.boxes((World)(Object)this,ViaModernBlockSelection.rayPosition());
        if(boxes!=null){
            // 高版本射线检测绕过了 Block.isCollidable，GhostHand 需要在这里跳过被穿透方块
            if(GhostHand.INSTANCE.shouldBypassCollision(Block.getIdFromBlock(block)))return false;
            return boxes.length!=0;
        }
        return block.canCollideCheck(state,liquids);
    }
    @Redirect(method="rayTraceBlocks(Lnet/minecraft/util/Vec3;Lnet/minecraft/util/Vec3;ZZZ)Lnet/minecraft/util/MovingObjectPosition;",at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;getCollisionBoundingBox(Lnet/minecraft/world/World;Lnet/minecraft/util/BlockPos;Lnet/minecraft/block/state/IBlockState;)Lnet/minecraft/util/AxisAlignedBB;"),require=2,expect=2,allow=2)
    private AxisAlignedBB airplus$sourceRayBounds(Block block,World world,BlockPos pos,IBlockState state){AxisAlignedBB[] boxes=ViaModernBlockSelection.boxes(world,pos);return boxes==null?block.getCollisionBoundingBox(world,pos,state):ViaModernBlockSelection.bounds(boxes);}
    @Redirect(method="rayTraceBlocks(Lnet/minecraft/util/Vec3;Lnet/minecraft/util/Vec3;ZZZ)Lnet/minecraft/util/MovingObjectPosition;",at=@At(value="INVOKE",target="Lnet/minecraft/block/Block;collisionRayTrace(Lnet/minecraft/world/World;Lnet/minecraft/util/BlockPos;Lnet/minecraft/util/Vec3;Lnet/minecraft/util/Vec3;)Lnet/minecraft/util/MovingObjectPosition;"),require=2,expect=2,allow=2)
    private MovingObjectPosition airplus$sourceRayClip(Block block,World world,BlockPos pos,Vec3 from,Vec3 to){AxisAlignedBB[] boxes=ViaModernBlockSelection.boxes(world,pos);return boxes==null?block.collisionRayTrace(world,pos,from,to):ViaModernBlockSelection.clipRay(world,boxes,pos,from,to);}
}
