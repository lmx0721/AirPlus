package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernItemUsePhysics;
import net.airplus.via.ViaModernShieldRenderer;
import net.airplus.via.ViaModernWeaponRenderer;
import net.airplus.via.ViaOffhandBridge;
import net.airplus.via.ViaOffhandState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.item.EnumAction;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Renders the server-confirmed offhand using the native item renderer and its use transforms. */
@Mixin(value = ItemRenderer.class, priority = 1500)
public abstract class MixinItemRendererOffhandVia {
    @Shadow private Minecraft mc;
    @Shadow private ItemStack itemToRender;
    @Shadow private float equippedProgress;
    @Shadow private float prevEquippedProgress;
    @Unique private ItemStack airplus$offhandToRender;
    @Unique private float airplus$offhandEquipped;
    @Unique private float airplus$previousOffhandEquipped;
    @Unique private Object airplus$offhandWorld;
    @Unique private AbstractClientPlayer airplus$offhandOwner;

    @Shadow protected abstract void transformFirstPersonItem(float equipProgress, float swingProgress);

    @Shadow protected abstract void performDrinking(AbstractClientPlayer player, float partialTicks);

    @Shadow protected abstract void doBlockTransformations();

    @Shadow protected abstract void doBowTransformations(float partialTicks, AbstractClientPlayer player);

    @Shadow protected abstract void rotateArroundXAndY(float pitch, float yaw);

    @Shadow protected abstract void setLightMapFromPlayer(AbstractClientPlayer player);

    @Shadow protected abstract void rotateWithPlayerRotations(EntityPlayerSP player, float partialTicks);

    /** A shield owns its hand transform; native sword/bow animations must not be accumulated. */
    @Inject(method = "renderItemInFirstPerson", at = @At("HEAD"), cancellable = true,
            require = 1, expect = 1, allow = 1)
    private void airplus$renderUnfairMainShield(float partialTicks, CallbackInfo callback) {
        if (!ViaOffhandBridge.active() || mc == null || mc.thePlayer == null
                || !(ViaModernItemUsePhysics.isShield(itemToRender) || ViaModernWeaponRenderer.handles(itemToRender)
                || !ViaModernWeaponRenderer.shouldRenderHand(mc.thePlayer, false))) return;
        EntityPlayerSP player = mc.thePlayer;
        rotateArroundXAndY(player.prevRotationPitch + (player.rotationPitch - player.prevRotationPitch) * partialTicks,
                player.prevRotationYaw + (player.rotationYaw - player.prevRotationYaw) * partialTicks);
        setLightMapFromPlayer(player);
        rotateWithPlayerRotations(player, partialTicks);
        GlStateManager.enableRescaleNormal();
        GlStateManager.pushMatrix();
        try {
            boolean blocking = !ViaOffhandState.animating(player)
                    && ViaModernShieldRenderer.isActivelyBlocking(player, itemToRender);
            float equip = 1F - (prevEquippedProgress + (equippedProgress - prevEquippedProgress) * partialTicks);
            if (!ViaModernWeaponRenderer.shouldRenderHand(player, false)) {
                // Charging a two-handed weapon in the offhand hides the main-hand item.
            } else if (ViaModernWeaponRenderer.handles(itemToRender)) {
                ViaModernWeaponRenderer.renderFirstPerson(player, itemToRender, false, equip,
                        player.getSwingProgress(partialTicks), partialTicks);
            } else ViaModernShieldRenderer.renderFirstPerson(player, itemToRender, false, blocking, equip,
                    blocking ? 0F : player.getSwingProgress(partialTicks));
        } finally {
            GlStateManager.popMatrix();
            GlStateManager.disableRescaleNormal();
            RenderHelper.disableStandardItemLighting();
        }
        airplus$renderOffhand(partialTicks, callback);
        callback.cancel();
    }

    @Inject(method = "updateEquippedItem", at = @At("HEAD"), require = 1, expect = 1, allow = 1)
    private void airplus$updateOffhandEquip(CallbackInfo callback) {
        airplus$previousOffhandEquipped = airplus$offhandEquipped;
        if (!ViaOffhandBridge.active() || mc == null || mc.thePlayer == null) {
            airplus$offhandToRender = null;
            airplus$offhandEquipped = airplus$previousOffhandEquipped = 0.0F;
            airplus$offhandOwner = null;
            airplus$offhandWorld = null;
            return;
        }
        if (airplus$offhandOwner != mc.thePlayer || airplus$offhandWorld != mc.theWorld) {
            airplus$offhandToRender = null;
            airplus$offhandEquipped = airplus$previousOffhandEquipped = 0.0F;
            airplus$offhandOwner = mc.thePlayer;
            airplus$offhandWorld = mc.theWorld;
        }
        ItemStack stack = ViaOffhandState.get(mc.thePlayer);
        boolean same = airplus$offhandToRender == stack || airplus$offhandToRender != null && stack != null
                && airplus$offhandToRender.isItemEqual(stack)
                && ItemStack.areItemStackTagsEqual(airplus$offhandToRender, stack);
        if (same) airplus$offhandToRender = stack;
        float change = (same ? 1.0F : 0.0F) - airplus$offhandEquipped;
        airplus$offhandEquipped += Math.max(-0.4F, Math.min(0.4F, change));
        if (airplus$offhandEquipped < 0.1F) airplus$offhandToRender = stack;
    }

    // 主手遮挡判定已内联进 item.MixinItemRenderer 的覆盖实现（避免与私有辅助方法的合并命名不确定）。

    @Inject(method = "renderItemInFirstPerson", at = @At("TAIL"), require = 1, expect = 1, allow = 1)
    private void airplus$renderOffhand(float partialTicks, CallbackInfo callback) {
        if (!ViaOffhandBridge.active() || mc == null || mc.thePlayer == null
                || airplus$offhandOwner != mc.thePlayer || airplus$offhandWorld != mc.theWorld
                || mc.gameSettings.thirdPersonView != 0 || mc.thePlayer.isSpectator()
                || !ViaModernWeaponRenderer.shouldRenderHand(mc.thePlayer, true)) return;
        ItemStack stack = airplus$offhandToRender;
        if (stack == null) return;
        ItemStack saved = itemToRender;
        boolean culling = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        GlStateManager.enableRescaleNormal();
        RenderHelper.enableStandardItemLighting();
        GlStateManager.pushMatrix();
        try {
            itemToRender = stack;
            GlStateManager.disableCull();
            float equip = 1.0F - (airplus$previousOffhandEquipped
                    + (airplus$offhandEquipped - airplus$previousOffhandEquipped) * partialTicks);
            boolean using = ViaOffhandState.animating(mc.thePlayer)
                    && ViaOffhandState.get(mc.thePlayer) == stack;
            if (ViaModernItemUsePhysics.isShield(stack)) {
                ViaModernShieldRenderer.renderFirstPerson(mc.thePlayer, stack, true, using, equip,
                        using ? 0F : ViaOffhandState.swingProgress(mc.thePlayer, partialTicks));
                return;
            }
            if (ViaModernWeaponRenderer.handles(stack)) {
                ViaModernWeaponRenderer.renderFirstPerson(mc.thePlayer, stack, true, equip,
                        ViaOffhandState.swingProgress(mc.thePlayer, partialTicks), partialTicks);
                return;
            }
            GlStateManager.scale(-1.0F, 1.0F, 1.0F);
            EnumAction action = ViaModernItemUsePhysics.isShield(stack) ? EnumAction.BLOCK : stack.getItemUseAction();
            if (using && (action == EnumAction.EAT || action == EnumAction.DRINK)) {
                performDrinking(mc.thePlayer, partialTicks);
            }
            transformFirstPersonItem(equip, using ? 0.0F : ViaOffhandState.swingProgress(mc.thePlayer, partialTicks));
            if (using && action == EnumAction.BLOCK) doBlockTransformations();
            else if (using && action == EnumAction.BOW) doBowTransformations(partialTicks, mc.thePlayer);
            ((ItemRenderer) (Object) this).renderItem(mc.thePlayer, stack,
                    ItemCameraTransforms.TransformType.FIRST_PERSON);
        } finally {
            itemToRender = saved;
            GlStateManager.popMatrix();
            if (culling) GlStateManager.enableCull();
            else GlStateManager.disableCull();
            GlStateManager.disableRescaleNormal();
            RenderHelper.disableStandardItemLighting();
        }
    }
}
