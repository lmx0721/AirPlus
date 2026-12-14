/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.gui;

import net.airplus.ui.client.hud.element.elements.SessionInfo;
import net.airplus.ui.font.Fonts;
import net.airplus.utils.client.ServerUtils;
import net.airplus.utils.render.RenderUtils;
import net.airplus.via.ViaHooks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.multiplayer.GuiConnecting;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.NetworkManager;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiConnecting.class)
@SideOnly(Side.CLIENT)
public abstract class MixinGuiConnecting extends GuiScreen {

    @Shadow private NetworkManager networkManager;

    @Inject(method = "connect", at = @At("HEAD"))
    private void headConnect(final String ip, final int port, CallbackInfo callbackInfo) {
        ServerUtils.INSTANCE.setServerData(new ServerData("", ip + ":" + port, false));
        // Hanabi: reset the SessionInfo play timer on every server connect (HudWindowManager.startTime)
        SessionInfo.setStartTime(System.currentTimeMillis());
        // Cross-version: remember host/port so the connector thread can decide the version.
        ViaHooks.prepare(this, ip, port);
    }

    /** Cross-version: the saved-server constructor reports its ServerData (LAN worlds stay native). */
    @Redirect(method = "<init>(Lnet/minecraft/client/gui/GuiScreen;Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/multiplayer/ServerData;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;setServerData(Lnet/minecraft/client/multiplayer/ServerData;)V"),
            require = 0)
    private void airplus$noteServerForVia(Minecraft mc, ServerData data) {
        mc.setServerData(data);
        ViaHooks.noteServerData(data);
    }

    /**
     * @author CCBlueX
     */
    @Overwrite
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        ScaledResolution scaledResolution = new ScaledResolution(mc);

        drawDefaultBackground();

        RenderUtils.INSTANCE.drawLoadingCircle(scaledResolution.getScaledWidth() / 2f, scaledResolution.getScaledHeight() / 4f + 70);

        String ip = "Unknown";

        final ServerData serverData = mc.getCurrentServerData();
        if (serverData != null) {
            ip = ServerUtils.INSTANCE.hideSensitiveInformation(serverData.serverIP);
        }

        Fonts.fontSemibold40.drawCenteredString("Connecting to", scaledResolution.getScaledWidth() / 2f, scaledResolution.getScaledHeight() / 4f + 110, 0xFFFFFF, true);
        Fonts.fontSemibold35.drawCenteredString(ip, scaledResolution.getScaledWidth() / 2f, scaledResolution.getScaledHeight() / 4f + 120, 0x5281FB, true);

        // 跨版本：显示正在使用的目标版本（或在等 Via 加载 / 探测服务器版本）。
        String viaStage = ViaHooks.loginStage(networkManager);
        if (viaStage == null) viaStage = ViaHooks.connectingStage();
        if (viaStage == null || viaStage.isEmpty()) viaStage = ViaHooks.connectingLine(networkManager != null);
        if (viaStage != null && !viaStage.isEmpty()) {
            Fonts.fontSemibold35.drawCenteredString(viaStage, scaledResolution.getScaledWidth() / 2f, scaledResolution.getScaledHeight() / 4f + 135, 0xAAAAAA, true);
        }

        super.drawScreen(mouseX, mouseY, partialTicks);
    }
}