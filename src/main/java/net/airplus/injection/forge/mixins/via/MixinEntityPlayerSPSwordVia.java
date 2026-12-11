package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaCosmeticSwordController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Preserves the native sword pose and blocking slowdown on its local-only compatibility path. */
@Mixin(value = EntityPlayerSP.class, priority = 1500)
public abstract class MixinEntityPlayerSPSwordVia {
    @Unique private boolean airplus$cosmeticWalkCaptured;
    @Unique private float airplus$cosmeticWalkStrafe;
    @Unique private float airplus$cosmeticWalkForward;

    @Inject(method = "onLivingUpdate", at = @At("HEAD"), require = 1, expect = 1, allow = 1)
    private void airplus$resetCosmeticWalk(CallbackInfo callback) { airplus$cosmeticWalkCaptured = false; }

    @Inject(method = "onLivingUpdate", at = @At(value = "FIELD",
            target = "Lnet/minecraft/util/MovementInput;moveStrafe:F", opcode = Opcodes.GETFIELD, ordinal = 0),
            require = 1, expect = 1, allow = 1)
    private void airplus$captureCosmeticWalk(CallbackInfo callback) {
        EntityPlayerSP player = (EntityPlayerSP) (Object) this;
        if (!airplus$cosmeticUse(player)) return;
        airplus$cosmeticWalkCaptured = true;
        airplus$cosmeticWalkStrafe = player.movementInput.moveStrafe;
        airplus$cosmeticWalkForward = player.movementInput.moveForward;
        // Native isUsingItem remains true, so native start-sprint checks remain closed this tick.
        player.setSprinting(false);
    }

    @Inject(method = "onLivingUpdate", at = @At(value = "INVOKE",
            target = "Lnet/airplus/via/ViaHooks;localLivingUpdatePreTravel(Lnet/minecraft/client/entity/EntityPlayerSP;)V", remap = false),
            require = 1, expect = 1, allow = 1)
    private void airplus$walkBeforeTravel(CallbackInfo callback) {
        EntityPlayerSP player = (EntityPlayerSP) (Object) this;
        if (!airplus$cosmeticWalkCaptured || !airplus$cosmeticUse(player)) return;
        // Apply native blocking slowdown once to the saved input after LivingUpdateEvent listeners.
        // Do not compound the native .2 cut or preserve a listener's NoSlow-adjusted value.
        player.movementInput.moveStrafe = airplus$cosmeticWalkStrafe * 0.2F;
        player.movementInput.moveForward = airplus$cosmeticWalkForward * 0.2F;
        player.setSprinting(false);
    }

    @Unique
    private static boolean airplus$cosmeticUse(EntityPlayerSP player) {
        return ViaCosmeticSwordController.isCosmeticSwordUse(player);
    }
}
