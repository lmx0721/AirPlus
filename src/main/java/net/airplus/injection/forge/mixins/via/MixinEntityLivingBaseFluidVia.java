package net.airplus.injection.forge.mixins.via;

import org.spongepowered.asm.mixin.injection.ModifyArg;
import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernFluidMovement;
import net.airplus.via.ViaModernWaterState;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.enchantment.EnchantmentHelper;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Local translated 26.3 water travel and ladder/vine movement; leaves native travel intact. */
@Mixin(value = EntityLivingBase.class, priority = 900)
public abstract class MixinEntityLivingBaseFluidVia {
    @Shadow protected boolean isJumping;
    @Unique private boolean airplus$modernFluidTravel;
    @Unique private boolean airplus$waterFalling;

    // Legacy moveEntity checks water again from updateFallState after moving into it.
    // Modern Entity.baseTick already sampled the tick's fluid state/current before travel;
    // rescanning here applies a current early and changes swimming/pose during the move.
    @Redirect(method = "updateFallState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/EntityLivingBase;handleWaterMovement()Z"),
            require = 1, expect = 1, allow = 1)
    private boolean airplus$keepPreTravelWaterState(EntityLivingBase entity) {
        return ViaHooks.nativeModernTerrainPhysics(entity) ? entity.isInWater() : entity.handleWaterMovement();
    }

    @Inject(method = "isOnLadder", at = @At("HEAD"), cancellable = true,
            require = 1, expect = 1, allow = 1)
    private void airplus$modernClimbable(CallbackInfoReturnable<Boolean> callback) {
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        if (ViaHooks.nativeModernTerrainPhysics(entity)) callback.setReturnValue(ViaModernWaterState.onClimbable(entity));
    }

    @Inject(method = "moveEntityWithHeading", at = @At("HEAD"), require = 1, expect = 1, allow = 1)
    private void airplus$captureFluidTravel(float strafe, float forward, CallbackInfo callback) {
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        airplus$modernFluidTravel = ViaHooks.nativeModernTerrainPhysics(entity);
        airplus$waterFalling = entity.motionY <= 0.0D;
    }

    @ModifyVariable(method = "moveEntityWithHeading", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/EntityLivingBase;moveFlying(FFF)V", ordinal = 2), index = 5,
            require = 1, expect = 1, allow = 1)
    private float airplus$waterSprintDrag(float original) {
        if (!airplus$modernFluidTravel) return original;
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        return ViaModernFluidMovement.waterDrag(entity.isSprinting(), EnchantmentHelper.getDepthStriderModifier(entity), entity.onGround);
    }

    // The call itself is redirected by MixinEntityLivingBase (strafe event), so only its argument changes here.
    @ModifyArg(method = "moveEntityWithHeading", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/EntityLivingBase;moveFlying(FFF)V", ordinal = 2), index = 2,
            require = 1, expect = 1, allow = 1)
    private float airplus$waterAcceleration(float original) {
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        return airplus$modernFluidTravel ? ViaModernFluidMovement.waterAcceleration(
                entity.getAIMoveSpeed(), EnchantmentHelper.getDepthStriderModifier(entity), entity.onGround) : original;
    }

    // The first .02D is lava gravity; only the second occurrence belongs to water.
    @ModifyConstant(method = "moveEntityWithHeading", constant = @Constant(doubleValue = 0.02D, ordinal = 1),
            require = 1, expect = 1, allow = 1)
    private double airplus$deferWaterGravity(double original) { return airplus$modernFluidTravel ? 0.0D : original; }

    // Native PUTFIELD #11 is immediately after the water drag and water gravity subtraction.
    @Redirect(method = "moveEntityWithHeading", at = @At(value = "FIELD",
            target = "Lnet/minecraft/entity/EntityLivingBase;motionY:D", opcode = Opcodes.PUTFIELD, ordinal = 11),
            require = 1, expect = 1, allow = 1)
    private void airplus$waterGravity(EntityLivingBase entity, double value) {
        entity.motionY = airplus$modernFluidTravel
                ? ViaModernFluidMovement.fallingAfterWaterDrag(value, airplus$waterFalling, entity.isSprinting()) : value;
    }

    // The call itself is redirected by MixinEntityLivingBase (move event), so this runs right after it.
    @Inject(method = "moveEntityWithHeading", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/EntityLivingBase;moveEntity(DDD)V", ordinal = 2, shift = At.Shift.AFTER),
            require = 1, expect = 1, allow = 1)
    private void airplus$waterClimbAfterMove(CallbackInfo callback) {
        EntityLivingBase entity = (EntityLivingBase) (Object) this;
        if (airplus$modernFluidTravel && entity.isCollidedHorizontally && entity.isOnLadder()) entity.motionY = 0.2D;
    }

    @Redirect(method = "moveEntityWithHeading", at = @At(value = "FIELD",
            target = "Lnet/minecraft/entity/EntityLivingBase;isCollidedHorizontally:Z", opcode = Opcodes.GETFIELD, ordinal = 0),
            require = 1, expect = 1, allow = 1)
    private boolean airplus$jumpCanClimb(EntityLivingBase entity) {
        return entity.isCollidedHorizontally || (airplus$modernFluidTravel && isJumping);
    }

    @ModifyConstant(method = "moveEntityWithHeading", constant = @Constant(doubleValue = -0.15D),
            require = 2, expect = 2, allow = 2)
    private double airplus$climbingDownLimit(double original) {
        return airplus$modernFluidTravel ? ViaModernFluidMovement.climbMinimum() : original;
    }

    @Redirect(method = "onLivingUpdate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/EntityLivingBase;isInWater()Z"), require = 1, expect = 1, allow = 1)
    private boolean airplus$shallowWaterJump(EntityLivingBase entity) {
        boolean water = entity.isInWater();
        if (!water || !ViaHooks.nativeModernTerrainPhysics(entity)) return water;
        return ViaModernFluidMovement.liquidJump(entity.onGround, ViaModernWaterState.depth(entity));
    }
}
