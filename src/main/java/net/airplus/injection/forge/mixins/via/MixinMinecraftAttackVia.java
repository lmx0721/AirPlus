package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps each vanilla entity click's attack and punch together before the next click or action. */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftAttackVia {
    @Inject(method = "clickMouse", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/PlayerControllerMP;attackEntity(Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/entity/Entity;)V",
            shift = At.Shift.AFTER), require = 1, expect = 1, allow = 1)
    private void airplus$finishNativeEntityClick(CallbackInfo callback) {
        ViaHooks.onNativeAttack(((Minecraft) (Object) this).thePlayer);
    }
}
