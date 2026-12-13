package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernItemUsePhysics;
import net.airplus.via.ViaOffhandState;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemBow;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Restores only the native use state missing from identified modern substitute items. */
@Mixin(PlayerControllerMP.class)
public abstract class MixinPlayerControllerMPItemUseVia {
    @Redirect(method = "onPlayerRightClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/item/ItemStack;onItemUse(Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/world/World;Lnet/minecraft/util/BlockPos;Lnet/minecraft/util/EnumFacing;FFF)Z"),
            require = 2, expect = 2, allow = 2)
    private boolean airplus$shieldIsNotBannerPlacement(ItemStack stack, EntityPlayer player, World world,
                                                   BlockPos pos, EnumFacing side, float x, float y, float z) {
        // Leave the preceding block activation and use-on packet intact. Returning PASS
        // lets Minecraft reach its ordinary air-use fallback, as a real shield does.
        if (ViaHooks.nativeInteractionSessionIdentity(player) != null && ViaModernItemUsePhysics.isShield(stack)) return false;
        return stack.onItemUse(player, world, pos, side, x, y, z);
    }

    @Redirect(method = "sendUseItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/item/ItemStack;useItemRightClick(Lnet/minecraft/world/World;Lnet/minecraft/entity/player/EntityPlayer;)Lnet/minecraft/item/ItemStack;"),
            require = 1, expect = 1, allow = 1)
    private ItemStack airplus$modernUseState(ItemStack stack, World world, EntityPlayer player) {
        if (player.getHeldItem() == stack && ViaHooks.nativeInteractionSessionIdentity(player) != null) {
            // 1.9+ 没有剑格挡：不进入本地使用状态（否则会出现格挡姿态、0.2 减速和格挡音效）
            if (stack.getItemUseAction() == net.minecraft.item.EnumAction.BLOCK) return stack;
            // Rewind represents a shield with a banner, which otherwise sends USE_ITEM but
            // never sets the native player's item-in-use flag or applies any walking slowdown.
            if (ViaModernItemUsePhysics.isShield(stack) || ViaModernItemUsePhysics.isSpear(stack)) {
                player.setItemInUse(stack, 72000);
                return stack;
            }
            if (ViaModernItemUsePhysics.isCrossbow(stack)) {
                if (!ViaModernItemUsePhysics.isChargedCrossbow(stack)
                        && (player.capabilities.isCreativeMode || player.inventory.hasItem(Items.arrow)
                        || ViaModernItemUsePhysics.isHeldProjectile(ViaOffhandState.get(player), true))) {
                    player.setItemInUse(stack, 72000);
                }
                // Do not call the replacement bow: a charged crossbow fires on this use,
                // and charging must never invoke the bow's arrow-loose callback locally.
                return stack;
            }
            if (stack.getItem() instanceof ItemBow
                    && ViaModernItemUsePhysics.isHeldProjectile(ViaOffhandState.get(player), false)) {
                // The old bow only searches the 36 native inventory slots. The modern server
                // uses the real offhand ammunition; start its local draw without moving ammo.
                player.setItemInUse(stack, stack.getMaxItemUseDuration());
                return stack;
            }
        }
        return stack.useItemRightClick(world, player);
    }
}
