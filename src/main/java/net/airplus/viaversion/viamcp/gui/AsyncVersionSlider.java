/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.viaversion.viamcp.gui;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import net.airplus.via.ViaSettings;
import net.airplus.via.ViaVersions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.MathHelper;

import java.util.Collections;
import java.util.List;

/**
 * Version slider for the multiplayer screen. The selectable list is filled asynchronously by the
 * bundled Via stack, so an empty list simply draws the slider disabled until loading finishes.
 */
public class AsyncVersionSlider extends GuiButton {

    private float sliderValue;
    public boolean dragging;

    public AsyncVersionSlider(int buttonId, int x, int y, int widthIn, int heightIn) {
        super(buttonId, x, y, Math.max(widthIn, 110), heightIn, "");
        this.sliderValue = initialValue();
        this.displayString = labelAt(this.sliderValue);
    }

    private static List<ProtocolVersion> values() {
        List<ProtocolVersion> list = ViaVersions.selectable();
        if (list.isEmpty()) {
            return list;
        }
        // Newest first, so dragging right walks versions up.
        java.util.ArrayList<ProtocolVersion> copy = new java.util.ArrayList<>(list);
        Collections.reverse(copy);
        return copy;
    }

    private static float initialValue() {
        String choice = ViaSettings.global();
        List<ProtocolVersion> list = values();
        if (list.isEmpty()) {
            return 1.0F;
        }
        for (int i = 0; i < list.size(); i++) {
            ProtocolVersion version = list.get(i);
            if (version.getName().equalsIgnoreCase(choice)
                    || (ViaSettings.NATIVE.equals(choice) && version.equals(ViaVersions.nativeVersion()))) {
                return list.size() == 1 ? 0.0F : (float) i / (float) (list.size() - 1);
            }
        }
        // AUTO or an unknown choice: park on the client's own version.
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).equals(ViaVersions.nativeVersion())) {
                return list.size() == 1 ? 0.0F : (float) i / (float) (list.size() - 1);
            }
        }
        return 1.0F;
    }

    private static String labelAt(float value) {
        List<ProtocolVersion> list = values();
        if (list.isEmpty()) {
            return "Via";
        }
        int index = (int) (value * (list.size() - 1));
        index = Math.max(0, Math.min(list.size() - 1, index));
        return list.get(index).getName();
    }

    private static ProtocolVersion versionAt(float value) {
        List<ProtocolVersion> list = values();
        if (list.isEmpty()) {
            return null;
        }
        int index = (int) (value * (list.size() - 1));
        index = Math.max(0, Math.min(list.size() - 1, index));
        return list.get(index);
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY) {
        if (values().isEmpty()) {
            this.displayString = "Via";
        } else {
            this.displayString = labelAt(this.sliderValue);
        }
        super.drawButton(mc, mouseX, mouseY);
    }

    /**
     * Returns 0 if the button is disabled, 1 if the mouse is NOT hovering over this button and 2 if it IS hovering over
     * this button.
     */
    @Override
    protected int getHoverState(boolean mouseOver) {
        return 0;
    }

    /**
     * Fired when the mouse button is dragged. Equivalent of MouseListener.mouseDragged(MouseEvent e).
     */
    @Override
    protected void mouseDragged(Minecraft mc, int mouseX, int mouseY) {
        if (!this.visible) {
            return;
        }
        if (this.dragging) {
            this.sliderValue = (float) (mouseX - (this.xPosition + 4)) / (float) (this.width - 8);
            this.sliderValue = MathHelper.clamp_float(this.sliderValue, 0.0F, 1.0F);
            this.displayString = labelAt(this.sliderValue);
        }

        mc.getTextureManager().bindTexture(buttonTextures);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        this.drawTexturedModalRect(this.xPosition + (int) (this.sliderValue * (float) (this.width - 8)), this.yPosition, 0, 66, 4, 20);
        this.drawTexturedModalRect(this.xPosition + (int) (this.sliderValue * (float) (this.width - 8)) + 4, this.yPosition, 196, 66, 4, 20);
    }

    /**
     * Returns true if the mouse has been pressed on this control. Equivalent of MouseListener.mousePressed(MouseEvent
     * e).
     */
    @Override
    public boolean mousePressed(Minecraft mc, int mouseX, int mouseY) {
        if (values().isEmpty()) {
            return false;
        }
        if (super.mousePressed(mc, mouseX, mouseY)) {
            this.sliderValue = (float) (mouseX - (this.xPosition + 4)) / (float) (this.width - 8);
            this.sliderValue = MathHelper.clamp_float(this.sliderValue, 0.0F, 1.0F);
            this.displayString = labelAt(this.sliderValue);
            ProtocolVersion selected = versionAt(this.sliderValue);
            if (selected != null) {
                ViaSettings.setGlobal(selected.equals(ViaVersions.nativeVersion())
                        ? ViaSettings.NATIVE
                        : selected.getName());
            }
            this.dragging = true;
            return true;
        } else {
            return false;
        }
    }

    /**
     * Fired when the mouse button is released. Equivalent of MouseListener.mouseReleased(MouseEvent e).
     */
    @Override
    public void mouseReleased(int mouseX, int mouseY) {
        this.dragging = false;
    }

    public void setVersion(int protocol) {
        List<ProtocolVersion> list = values();
        if (list.isEmpty()) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getVersion() == protocol) {
                this.sliderValue = list.size() == 1 ? 0.0F : (float) i / (float) (list.size() - 1);
                this.displayString = labelAt(this.sliderValue);
                return;
            }
        }
    }
}
