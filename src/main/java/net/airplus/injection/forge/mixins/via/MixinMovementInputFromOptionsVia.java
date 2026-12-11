package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.util.MovementInput;
import net.minecraft.util.MovementInputFromOptions;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps current key flags while matching modern crouch-slowdown timing. */
@Mixin(MovementInputFromOptions.class)
public abstract class MixinMovementInputFromOptionsVia extends MovementInput {
    @Unique
    private boolean airplus$previousSneak;

    @Inject(method = "updatePlayerMoveState", at = @At("HEAD"), require = 1)
    private void airplus$rememberPreviousSneak(CallbackInfo callback) {
        airplus$previousSneak = sneak;
    }

    @Redirect(method = "updatePlayerMoveState", at = @At(value = "FIELD",
            target = "Lnet/minecraft/util/MovementInputFromOptions;sneak:Z",
            opcode = Opcodes.GETFIELD, ordinal = 0), require = 1)
    private boolean airplus$modernSneakSlowdown(MovementInputFromOptions input) {
        return ViaHooks.nativeSneakSlowdown((MovementInput) (Object) this, airplus$previousSneak, input.sneak);
    }
}
