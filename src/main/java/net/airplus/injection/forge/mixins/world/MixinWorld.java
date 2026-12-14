/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.world;

import net.airplus.via.ViaHooks;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(World.class)
public abstract class MixinWorld {
    @Shadow
    public abstract IBlockState getBlockState(BlockPos pos);

    /**
     * 跨版本：高版本服务器上的方块轮廓按「射线当前所在的方块」查询，
     * 记录位置后由 {@code via.MixinWorldModernSelectionVia} 使用原始源方块的判定箱。
     * <p>
     * 1.8.9 的 {@code rayTraceBlocks} 里有两处 {@code getBlockState}：循环前的起点方块预检
     * 与主循环内的逐格查询，两处都各自紧跟 {@code getCollisionBoundingBox}/{@code canCollideCheck}，
     * 因此都要记录位置（只注入一处会让另一处的兜底查询读到过期位置）。
     */
    @Redirect(method = "rayTraceBlocks(Lnet/minecraft/util/Vec3;Lnet/minecraft/util/Vec3;ZZZ)Lnet/minecraft/util/MovingObjectPosition;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getBlockState(Lnet/minecraft/util/BlockPos;)Lnet/minecraft/block/state/IBlockState;"),
            require = 2, expect = 2, allow = 2)
    private IBlockState airplus$noteRayPosition(World world, BlockPos pos) {
        ViaHooks.rayPosition(pos);
        return world.getBlockState(pos);
    }
}
