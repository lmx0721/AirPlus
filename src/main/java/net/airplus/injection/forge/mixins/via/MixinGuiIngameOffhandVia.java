package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaOffhandHud;
import net.minecraft.client.gui.GuiIngame;
import net.minecraft.client.gui.ScaledResolution;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps the confirmed extra hand visible beside the existing nine-slot hotbar. */
@Mixin(GuiIngame.class)
public abstract class MixinGuiIngameOffhandVia {
    @Inject(method = "renderTooltip", at = @At("TAIL"), require = 1, expect = 1, allow = 1)
    private void airplus$offhandSlot(ScaledResolution resolution, float partialTicks, CallbackInfo callback) {
        // Drawn live on top of the cached hotbar image.
        ViaOffhandHud.render(resolution, true);
    }
}
