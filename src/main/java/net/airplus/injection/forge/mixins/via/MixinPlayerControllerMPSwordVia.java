package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaCosmeticSwordController;
import net.airplus.via.ViaCosmeticSwordUseState;
import net.airplus.via.ViaHooks;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C07PacketPlayerDigging;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Native sword blocking is a local pose on the explicitly selected modern compatibility path. */
@Mixin(PlayerControllerMP.class)
public abstract class MixinPlayerControllerMPSwordVia {
    @Redirect(method = "sendUseItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/network/NetHandlerPlayClient;addToSendQueue(Lnet/minecraft/network/Packet;)V"),
            require = 1, expect = 1, allow = 1)
    private void airplus$swordAirUse(NetHandlerPlayClient handler, Packet<?> packet,
                                   EntityPlayer player, World world, ItemStack stack) {
        ViaCosmeticSwordController.STATE.clear();
        if (packet instanceof C08PacketPlayerBlockPlacement && stack != null && player.getHeldItem() == stack
                && ((C08PacketPlayerBlockPlacement) packet).getPlacedBlockDirection() == 255
                && ((C08PacketPlayerBlockPlacement) packet).getStack() != null
                && ((C08PacketPlayerBlockPlacement) packet).getStack().getItem() == stack.getItem()
                && stack.getItemUseAction() == net.minecraft.item.EnumAction.BLOCK
                && ViaHooks.nativeInteractionSessionIdentity(player) != null) {
            // 1.9+ 服务端没有剑格挡：连使用包都不发，否则 1.8.9 后端仍会真的进入格挡状态
            return;
        }
        if (packet instanceof C08PacketPlayerBlockPlacement && stack != null && player.getHeldItem() == stack
                && ((C08PacketPlayerBlockPlacement) packet).getPlacedBlockDirection() == 255
                && ((C08PacketPlayerBlockPlacement) packet).getStack() != null
                && ((C08PacketPlayerBlockPlacement) packet).getStack().getItem() == stack.getItem()
                && ViaHooks.nativeCosmeticSwordBlock(player, stack)) {
            Object identity = ViaHooks.nativeInteractionSessionIdentity(player);
            if (identity != null) {
                // 26.3 sends USE_ITEM for whatever is in the hand (Minecraft.startUseItem), so the
                // packet goes out as always; a server that gives swords a right-click action needs it.
                // What stays local is the block itself: the server never started a use, so the
                // release that would end it is not sent (see below).
                ViaCosmeticSwordController.STATE.begin(player, stack, identity);
            }
        }
        handler.addToSendQueue(packet);
    }

    @Redirect(method = "onStoppedUsingItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/network/NetHandlerPlayClient;addToSendQueue(Lnet/minecraft/network/Packet;)V"),
            require = 1, expect = 1, allow = 1)
    private void airplus$swordRelease(NetHandlerPlayClient handler, Packet<?> packet, EntityPlayer player) {
        boolean cosmetic = ViaCosmeticSwordController.STATE.finish(player, player.getItemInUse(),
                ViaHooks.nativeInteractionSessionIdentity(player));
        if (cosmetic && packet instanceof C07PacketPlayerDigging
                && ((C07PacketPlayerDigging) packet).getStatus() == C07PacketPlayerDigging.Action.RELEASE_USE_ITEM) return;
        handler.addToSendQueue(packet);
    }
}
