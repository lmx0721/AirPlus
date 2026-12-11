package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernWorldProtocol;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Captures the view at interaction time, which the old C08 format cannot carry. */
@Mixin(PlayerControllerMP.class)
public abstract class MixinPlayerControllerMPVia {
    @Unique private ViaModernWorldProtocol.Prediction airplus$blockPrediction;
    @Inject(method = "sendUseItem", at = @At("HEAD"))
    private void airplus$captureUseItemRotation(EntityPlayer player, World world, ItemStack item,
                                             CallbackInfoReturnable<Boolean> callback) {
        ViaHooks.onNativeUseItem(player);
    }

    @Inject(method = "onPlayerRightClick", at = @At("HEAD"))
    private void airplus$captureBlockUseRotation(EntityPlayerSP player, WorldClient world, ItemStack item,
                                              BlockPos pos, EnumFacing face, Vec3 hit,
                                              CallbackInfoReturnable<Boolean> callback) {
        ViaHooks.onNativeUseItem(player);
        airplus$blockPrediction=ViaModernWorldProtocol.beginPrediction(world,pos);
    }

    @Inject(method="onPlayerRightClick",at=@At("RETURN"),require=1)
    private void airplus$finishBlockPrediction(EntityPlayerSP player,WorldClient world,ItemStack item,
                                            BlockPos pos,EnumFacing face,Vec3 hit,CallbackInfoReturnable<Boolean> callback){
        ViaModernWorldProtocol.endPrediction(airplus$blockPrediction);airplus$blockPrediction=null;
    }

    @Inject(method="onPlayerDestroyBlock",at=@At("HEAD"),require=1)
    private void airplus$beginDestroyPrediction(BlockPos pos,EnumFacing face,CallbackInfoReturnable<Boolean> callback){
        airplus$blockPrediction=ViaModernWorldProtocol.beginPrediction(Minecraft.getMinecraft().theWorld,pos);
    }

    @Inject(method="onPlayerDestroyBlock",at=@At("RETURN"),require=1)
    private void airplus$finishDestroyPrediction(BlockPos pos,EnumFacing face,CallbackInfoReturnable<Boolean> callback){
        ViaModernWorldProtocol.endPrediction(airplus$blockPrediction);airplus$blockPrediction=null;
    }
}
