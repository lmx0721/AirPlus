package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.client.entity.EntityPlayerSP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adapts native movement serialization to the selected modern protocol, without changing physics. */
@Mixin(EntityPlayerSP.class)
public abstract class MixinEntityPlayerSPVia {
    @Inject(method = "onUpdateWalkingPlayer", at = @At("HEAD"))
    private void airplus$sendNativeInput(CallbackInfo callback) {
        ViaHooks.onNativePlayerTick((EntityPlayerSP) (Object) this);
    }

    @ModifyConstant(method = "onUpdateWalkingPlayer", constant = @Constant(intValue = 20), require = 1)
    private int airplus$modernPositionReminder(int original) {
        return ViaHooks.nativeReminderTicks(original);
    }

    @ModifyConstant(method = "onUpdateWalkingPlayer", constant = @Constant(doubleValue = 9.0E-4D), require = 1)
    private double airplus$modernPositionThreshold(double original) {
        return ViaHooks.nativePositionThreshold(original);
    }
}
