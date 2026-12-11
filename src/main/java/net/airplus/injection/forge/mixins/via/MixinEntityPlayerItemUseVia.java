package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernItemUsePhysics;
import net.airplus.via.ViaOffhandState;
import net.airplus.via.ViaOffhandBridge;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBow;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps a modern consumable active until its actual server completion notification. */
@Mixin(EntityPlayer.class)
public abstract class MixinEntityPlayerItemUseVia {
    @Shadow protected abstract void onItemUseFinish();
    @Shadow private ItemStack itemInUse;

    @Inject(method = "setItemInUse", at = @At("HEAD"), require = 1, expect = 1, allow = 1)
    private void airplus$modernSpearUseSound(ItemStack stack, int duration, CallbackInfo callback) {
        EntityPlayer player = (EntityPlayer) (Object) this;
        if (!player.isUsingItem() && itemInUse != stack)
            ViaHooks.localUseSound(player, stack);
    }

    @Inject(method = "onUpdate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/player/InventoryPlayer;getCurrentItem()Lnet/minecraft/item/ItemStack;", ordinal = 0),
            require = 1, expect = 1, allow = 1)
    private void airplus$keepModernUseOnSlotUpdate(CallbackInfo callback) {
        EntityPlayer player = (EntityPlayer) (Object) this;
        if (!airplus$modernUseTarget(player)
                || ViaHooks.nativeCosmeticSwordBlock(player, player.getItemInUse())) return;
        ItemStack held = ViaOffhandState.using(player)
                ? ViaOffhandState.get(player) : player.inventory.getCurrentItem();
        if (ViaModernItemUsePhysics.sameSourceItem(player.getItemInUse(), held)) {
            // Only replace the reference; retain the real remaining count. Modern's
            // updatingUsingItem performs precisely this same-item (not same-stack) rebind.
            itemInUse = held;
        }
    }

    @Redirect(method = "onUpdate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/player/EntityPlayer;onItemUseFinish()V", ordinal = 0),
            require = 1, expect = 1, allow = 1)
    private void airplus$awaitServerUseCompletion(EntityPlayer player) {
        // This is only the legacy <=0 timer fallback, not handleStatusUpdate(9), the
        // server-side completion call, explicit release, inventory replacement or death.
        if (airplus$modernUseTarget(player)
                && ViaModernItemUsePhysics.awaitsServerCompletion(player.getItemInUse())) return;
        onItemUseFinish();
    }

    @Redirect(method = "stopUsingItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/item/ItemStack;onPlayerStoppedUsing(Lnet/minecraft/world/World;Lnet/minecraft/entity/player/EntityPlayer;I)V"),
            require = 1, expect = 1, allow = 1)
    private void airplus$modernCrossbowRelease(ItemStack stack, World world, EntityPlayer player, int remaining) {
        // The real RELEASE_USE_ITEM packet was already sent by PlayerControllerMP.
        // Offhand actions never invoke a native start callback and remain server-owned.
        // In particular old bow release consumes main-inventory ammo and damages the
        // confirmed offhand stack even in a remote world. The native clear still follows.
        if (ViaOffhandState.using(player) && ViaOffhandBridge.active()
                || airplus$modernUseTarget(player) && (ViaModernItemUsePhysics.isCrossbow(stack)
                    || ViaModernItemUsePhysics.isSpear(stack))) return;
        // Match the main-hand bow start path: modern prioritizes the confirmed offhand
        // arrow, while the old callback would consume native inventory ammo instead.
        if (player.getHeldItem() == stack && ViaHooks.nativeInteractionSessionIdentity(player) != null
                && stack.getItem() instanceof ItemBow
                && ViaModernItemUsePhysics.isHeldProjectile(ViaOffhandState.get(player), false)) return;
        stack.onPlayerStoppedUsing(world, player, remaining);
    }

    @Unique
    private static boolean airplus$modernUseTarget(EntityPlayer player) {
        return ViaHooks.nativeInteractionSessionIdentity(player) != null
                || ViaOffhandState.using(player) && ViaOffhandBridge.active();
    }
}
