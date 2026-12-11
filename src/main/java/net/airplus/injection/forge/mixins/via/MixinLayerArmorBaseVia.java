package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaElytraState;
import net.airplus.via.ViaModernArmorModels;
import net.minecraft.client.renderer.entity.layers.LayerArmorBase;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Modern equipment visuals retain the native armor geometry, Forge hook, and enchantment pass. */
@Mixin(LayerArmorBase.class)
public abstract class MixinLayerArmorBaseVia {
    // This overload is added by Forge and is not present in the vanilla SRG method mappings.
    // OptiFine invokes Forge's hook through Reflector rather than a direct INVOKESTATIC.
    // Select the completed resource so both forms keep their native hook/cache behavior.
    @Inject(method = "getArmorResource(Lnet/minecraft/entity/Entity;Lnet/minecraft/item/ItemStack;ILjava/lang/String;)Lnet/minecraft/util/ResourceLocation;",
            at = @At("RETURN"), cancellable = true, remap = false, require = 1)
    private void airplus$modernArmorTexture(Entity entity, ItemStack stack, int layer, String type,
                                         CallbackInfoReturnable<ResourceLocation> callback) {
        ResourceLocation original = callback.getReturnValue();
        if (original == null) return;
        String ordinary = original.toString();
        String chosen = ViaModernArmorModels.texturePath(stack, layer, type, ordinary);
        if (!ordinary.equals(chosen)) callback.setReturnValue(new ResourceLocation(chosen));
    }

    @Inject(method = "renderLayer", at = @At("HEAD"), cancellable = true, require = 1)
    private void airplus$elytraHasItsOwnLayer(EntityLivingBase entity, float limbSwing,
                                          float limbSwingAmount, float partialTicks, float age,
                                          float yaw, float pitch, float scale, int armorSlot,
                                          CallbackInfo callback) {
        if (armorSlot == 3 && ViaElytraState.isElytra(entity.getCurrentArmor(2))) callback.cancel();
    }
}
