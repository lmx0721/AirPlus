package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaOffhandBridge;
import net.airplus.via.ViaOffhandKeyBinding;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MixinMinecraftOffhandVia {
    @Inject(method="runTick", at=@At("HEAD"), require=1, expect=1, allow=1)
    private void airplus$offhandClientTick(CallbackInfo callback) {
        ViaOffhandBridge.tick();
        net.airplus.via.ViaElytraState.tick();
        ViaOffhandKeyBinding.tick();
    }
    @Inject(method="rightClickMouse", at=@At("HEAD"), cancellable=true, require=1, expect=1, allow=1)
    private void airplus$tryModernOffhand(CallbackInfo callback) {
        if (ViaOffhandBridge.rightClick((Minecraft)(Object)this)) callback.cancel();
    }
}
