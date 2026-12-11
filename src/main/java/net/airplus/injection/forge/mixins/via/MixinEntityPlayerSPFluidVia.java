package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernSwimmingState;
import net.minecraft.client.entity.EntityPlayerSP;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = EntityPlayerSP.class, priority = 1500)
public abstract class MixinEntityPlayerSPFluidVia {
    @Redirect(method="onLivingUpdate",at=@At(value="FIELD",target="Lnet/minecraft/client/entity/EntityPlayerSP;onGround:Z",opcode=Opcodes.GETFIELD,ordinal=0),require=1,expect=1,allow=1)
    private boolean airplus$waterDoubleTapGround(EntityPlayerSP player) {
        return ViaModernSwimmingState.doubleTapGround(player);
    }
    @Inject(method="onLivingUpdate",at=@At("HEAD"),require=1,expect=1,allow=1)
    private void airplus$prepareSwimmingInput(CallbackInfo callback) {
        ViaModernSwimmingState.prepareInput((EntityPlayerSP)(Object)this);
    }

    @Redirect(method="onLivingUpdate",at=@At(value="INVOKE",target="Lnet/minecraft/client/entity/EntityPlayerSP;setSprinting(Z)V",ordinal=0),require=1,expect=1,allow=1)
    private void airplus$noLegacySwimSprintTimeout(EntityPlayerSP player,boolean sprinting) {
        // 1.8 ends a sprint after 30 seconds; the newer versions have no such timeout.
        if (ViaModernSwimmingState.slowInput(player) == null) player.setSprinting(sprinting);
    }

    @Redirect(method="onLivingUpdate",at=@At(value="INVOKE",target="Lnet/minecraft/client/entity/EntityPlayerSP;setSprinting(Z)V",ordinal=1),require=1,expect=1,allow=1)
    private void airplus$waterDoubleTapSprint(EntityPlayerSP player,boolean sprinting) {
        if (ViaModernSwimmingState.allowSprintStart(player)) player.setSprinting(sprinting);
    }

    @Redirect(method="onLivingUpdate",at=@At(value="INVOKE",target="Lnet/minecraft/client/entity/EntityPlayerSP;setSprinting(Z)V",ordinal=2),require=1,expect=1,allow=1)
    private void airplus$waterKeySprint(EntityPlayerSP player,boolean sprinting) {
        if (ViaModernSwimmingState.allowSprintStart(player)) player.setSprinting(sprinting);
    }

    @Redirect(method="onLivingUpdate",at=@At(value="INVOKE",target="Lnet/minecraft/client/entity/EntityPlayerSP;setSprinting(Z)V",ordinal=3),require=1,expect=1,allow=1)
    private void airplus$waterSprintStop(EntityPlayerSP player,boolean sprinting) {
        if (!ViaModernSwimmingState.swimming(player) || ViaModernSwimmingState.shouldStopSwimSprinting(player)) player.setSprinting(sprinting);
    }
}
