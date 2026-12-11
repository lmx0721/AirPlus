package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernMovementPhysics;
import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps the local native movement cutoff consistent with the selected translated protocol.
 * 归零阈值（0.005 常量）由 {@code entity.MixinEntityLivingBase#packetFix$minimumMotion} 统一改写 ——
 * 同一常量被两个 mixin 的 @ModifyConstant 改写会被判定为冲突并直接中断注入。
 */
@Mixin(EntityLivingBase.class)
public abstract class MixinEntityLivingBaseVia {
    @Inject(method = "onLivingUpdate", at = @At(value = "INVOKE", target = "Ljava/lang/Math;abs(D)D", ordinal = 0),
            require = 1, expect = 1, allow = 1)
    private void airplus$filterModernMotion(CallbackInfo callback) {
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        int movementPhysicsMode = ViaHooks.nativeMovementPhysicsMode(entity);
        if (movementPhysicsMode != ViaModernMovementPhysics.MODERN_HORIZONTAL_VECTOR) return;
        if (ViaModernMovementPhysics.stopHorizontal(entity.motionX, entity.motionZ)) {
            entity.motionX = 0.0D;
            entity.motionZ = 0.0D;
        }
        entity.motionY = ViaModernMovementPhysics.stopVertical(entity.motionY);
    }
}
