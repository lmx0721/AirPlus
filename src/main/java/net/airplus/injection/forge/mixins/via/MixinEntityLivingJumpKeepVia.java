package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 26.3 jumps to the larger of the jump power and the upward speed the player already has
 * (LivingEntity.jumpFromGround: Math.max(jumpPower, movement.y)). 1.8 overwrites it, so holding
 * jump on a slime block, or when knocked upwards, would throw the bounce or the knockback away.
 */
@Mixin(value = EntityLivingBase.class, priority = 1500)
public abstract class MixinEntityLivingJumpKeepVia {
    @Unique private double airplus$upwardBeforeJump;
    @Unique private boolean airplus$keepUpward;

    @Inject(method = "jump", at = @At("HEAD"), require = 1)
    private void airplus$rememberUpward(CallbackInfo callback) {
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        airplus$keepUpward = ViaHooks.nativeModernTerrainPhysics(entity);
        if (airplus$keepUpward) airplus$upwardBeforeJump = entity.motionY;
    }

    @Inject(method = "jump", at = @At("RETURN"), require = 1)
    private void airplus$keepUpward(CallbackInfo callback) {
        if (!airplus$keepUpward) return;
        airplus$keepUpward = false;
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        if (airplus$upwardBeforeJump > entity.motionY) entity.motionY = airplus$upwardBeforeJump;
    }
}
