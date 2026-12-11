package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaOffhandBridge;
import net.airplus.via.ViaOffhandInventory;
import net.airplus.via.ViaOffhandState;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.inventory.Container;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** GuiContainer owns item rendering, tooltips, clicks, dragging, and keyboard interaction. */
@Mixin(GuiInventory.class)
public abstract class MixinGuiInventoryOffhandVia extends GuiContainer {

    protected MixinGuiInventoryOffhandVia(Container container) { super(container); }

    @Inject(method = "initGui", at = @At("TAIL"), require = 1, expect = 1, allow = 1)
    private void airplus$attachOffhand(CallbackInfo callback) {
        if (ViaOffhandBridge.active()) ViaOffhandInventory.attach(mc.thePlayer);
    }

    @Inject(method = "drawGuiContainerBackgroundLayer", at = @At("TAIL"), require = 1, expect = 1, allow = 1)
    private void airplus$offhandBackground(float partialTicks, int mouseX, int mouseY, CallbackInfo callback) {
        if (!ViaOffhandBridge.active() || !ViaOffhandInventory.attached(mc.thePlayer)) return;
        GlStateManager.color(1F, 1F, 1F, 1F);
        mc.getTextureManager().bindTexture(inventoryBackground);
        // Copy a native inventory slot from the currently selected resource pack.
        drawTexturedModalRect(guiLeft + ViaOffhandInventory.X - 1, guiTop + ViaOffhandInventory.Y - 1, 7, 83, 18, 18);
        if (ViaOffhandState.get(mc.thePlayer) == null) {
            mc.getTextureManager().bindTexture(ViaOffhandInventory.EMPTY_SLOT);
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
            Gui.drawModalRectWithCustomSizedTexture(guiLeft + ViaOffhandInventory.X, guiTop + ViaOffhandInventory.Y, 0, 0, 16, 16, 16F, 16F);
            GlStateManager.disableBlend();
        }
    }
}
