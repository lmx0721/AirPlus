/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.gui;

import kotlin.collections.CollectionsKt;
import net.airplus.features.special.BungeeCordSpoof;
import net.airplus.file.FileManager;
import net.airplus.lang.LanguageKt;
import net.airplus.ui.client.GuiClientFixes;
import net.airplus.ui.client.GuiViaVersions;
import net.airplus.ui.client.altmanager.GuiAltManager;
import net.airplus.ui.client.tools.GuiTools;
import net.airplus.viaversion.viamcp.ViaMCP;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiMultiplayer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;

@Mixin(value = GuiMultiplayer.class, priority = 1001)
public abstract class MixinGuiMultiplayer extends MixinGuiScreen {

    private GuiButton bungeeCordSpoofButton;
    private GuiButton versionButton;

    @Shadow
    private ServerData selectedServer;

    @Inject(method = "initGui", at = @At("RETURN"))
    private void initGui(CallbackInfo callbackInfo) {
        // Detect ViaForge button
        GuiButton button = CollectionsKt.firstOrNull(buttonList, b -> b.displayString.equals("ViaForge"));

        int increase = 0;
        int yPosition = 8;

        if (button != null) {
            increase += 105;
            yPosition = Math.min(button.yPosition, 10);
        }

        buttonList.add(new GuiButton(997, 5 + increase, yPosition, 45, 20, "Fixes"));
        buttonList.add(bungeeCordSpoofButton = new GuiButton(998, 55 + increase, yPosition, 98, 20, "BungeeCord Spoof: " + (BungeeCordSpoof.INSTANCE.getEnabled() ? "On" : "Off")));
        buttonList.add(new GuiButton(996, width - 120, yPosition, 62, 20, LanguageKt.translationMenu("altManager")));
        buttonList.add(new GuiButton(999, width - 52, yPosition, 46, 20, "Tools"));

        // Cross-version selection: a button opening the version list (within 160..270 keeps clear of BungeeCord Spoof)
        if (ViaMCP.INSTANCE != null) {
            String address = selectedServer != null ? selectedServer.serverIP : null;
            buttonList.add(versionButton = new GuiButton(995, 160, yPosition, 110, 20, "Version: " + GuiViaVersions.labelFor(address)));
        }
    }

    @Inject(method = "drawScreen", at = @At("HEAD"))
    private void drawScreenHead(int mouseX, int mouseY, float partialTicks, CallbackInfo callbackInfo) {
        if (versionButton != null) {
            String address = selectedServer != null ? selectedServer.serverIP : null;
            versionButton.displayString = "Version: " + GuiViaVersions.labelFor(address);
        }
    }

    @Inject(method = "actionPerformed", at = @At("HEAD"))
    private void actionPerformed(GuiButton button, CallbackInfo callbackInfo) throws IOException {
        switch (button.id) {
            case 996:
                mc.displayGuiScreen(new GuiAltManager((GuiScreen) (Object) this));
                break;
            case 997:
                mc.displayGuiScreen(new GuiClientFixes((GuiScreen) (Object) this));
                break;
            case 998:
                BungeeCordSpoof.INSTANCE.setEnabled(!BungeeCordSpoof.INSTANCE.getEnabled());
                bungeeCordSpoofButton.displayString = "BungeeCord Spoof: " + (BungeeCordSpoof.INSTANCE.getEnabled() ? "On" : "Off");
                FileManager.INSTANCE.getValuesConfig().saveConfig();
                break;
            case 999:
                mc.displayGuiScreen(new GuiTools((GuiScreen) (Object) this));
                break;
            case 995:
                mc.displayGuiScreen(new GuiViaVersions((GuiScreen) (Object) this,
                        selectedServer != null ? selectedServer.serverIP : null));
                break;
        }
    }
}
