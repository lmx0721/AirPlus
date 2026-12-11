package net.airplus.via;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

/**
 * The confirmed extra hand beside the vanilla nine-slot hotbar (drawn from
 * {@code MixinGuiIngameOffhandVia} at the end of {@code renderTooltip}).
 * <p>
 * Split into the frame and the item so the HUD cache can keep the frame in the cached hotbar
 * layer and draw a glinting or bouncing item live on top of it.
 */
public final class ViaOffhandHud {
    private ViaOffhandHud() { }

    private static final ResourceLocation BACKGROUND = new ResourceLocation("minecraft:textures/gui/sprites/hud/hotbar_offhand_left.png");

    /** The item shown in the extra slot, or null when the slot is not drawn at all. */
    public static ItemStack visibleStack() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (!ViaOffhandBridge.active() || minecraft.thePlayer == null || minecraft.gameSettings.hideGUI
                || minecraft.thePlayer.isSpectator()
                || minecraft.getRenderViewEntity() != minecraft.thePlayer) return null;
        return ViaOffhandState.get(minecraft.thePlayer);
    }

    /** Frame and, when {@code withItem}, the item: exactly what the slot always drew. */
    public static void render(ScaledResolution resolution, boolean withItem) {
        ItemStack stack = visibleStack();
        if (stack == null) return;
        Minecraft minecraft = Minecraft.getMinecraft();
        int x = resolution.getScaledWidth() / 2 - 120;
        int y = resolution.getScaledHeight() - 23;
        RenderItem renderer = minecraft.getRenderItem();
        float savedZ = renderer.zLevel;
        try {
            GlStateManager.color(1F, 1F, 1F, 1F);
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
            minecraft.getTextureManager().bindTexture(BACKGROUND);
            Gui.drawModalRectWithCustomSizedTexture(x, y, 0, 0, 29, 24, 29F, 24F);
            if (withItem) {
                GlStateManager.enableRescaleNormal();
                RenderHelper.enableGUIStandardItemLighting();
                renderer.zLevel = 200.0F;
                renderer.renderItemAndEffectIntoGUI(stack, x + 3, y + 3);
                renderer.renderItemOverlays(minecraft.fontRendererObj, stack, x + 3, y + 3);
            }
        } finally {
            renderer.zLevel = savedZ;
            RenderHelper.disableStandardItemLighting();
            GlStateManager.disableRescaleNormal();
            GlStateManager.disableBlend();
        }
    }

    /** Only the item, in the same state the full slot draws it with (over a cached frame). */
    public static void renderItem(ScaledResolution resolution) {
        ItemStack stack = visibleStack();
        if (stack == null) return;
        Minecraft minecraft = Minecraft.getMinecraft();
        int x = resolution.getScaledWidth() / 2 - 120;
        int y = resolution.getScaledHeight() - 23;
        RenderItem renderer = minecraft.getRenderItem();
        float savedZ = renderer.zLevel;
        try {
            GlStateManager.color(1F, 1F, 1F, 1F);
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
            GlStateManager.enableRescaleNormal();
            RenderHelper.enableGUIStandardItemLighting();
            renderer.zLevel = 200.0F;
            renderer.renderItemAndEffectIntoGUI(stack, x + 3, y + 3);
            renderer.renderItemOverlays(minecraft.fontRendererObj, stack, x + 3, y + 3);
        } finally {
            renderer.zLevel = savedZ;
            RenderHelper.disableStandardItemLighting();
            GlStateManager.disableRescaleNormal();
            GlStateManager.disableBlend();
        }
    }
}
