package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernSwimmingAccess;
import net.airplus.via.ViaModernSwimmingState;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityPlayer.class)
public abstract class MixinEntityPlayerSwimmingVia extends EntityLivingBase {
    protected MixinEntityPlayerSwimmingVia(World world) { super(world); }

    @Inject(method="onUpdate",at=@At("HEAD"),require=1,expect=1,allow=1)
    private void airplus$beginSwimmingTick(CallbackInfo callback) { ViaModernSwimmingState.beginTick((EntityPlayer)(Object)this); }

    @Inject(method="onUpdate",at=@At("RETURN"),require=1)
    private void airplus$fitSwimmingPose(CallbackInfo callback) { ViaModernSwimmingState.endTick((EntityPlayer)(Object)this); }

    @Inject(method="moveEntityWithHeading",at=@At("HEAD"),require=1,expect=1,allow=1)
    private void airplus$steerSwimming(float strafe,float forward,CallbackInfo callback) {
        ViaModernSwimmingState.beforeTravel((EntityPlayer)(Object)this,isJumping);
    }

    @Inject(method="getEyeHeight",at=@At("HEAD"),cancellable=true,require=1,expect=1,allow=1)
    private void airplus$swimmingEyeHeight(CallbackInfoReturnable<Float> callback) {
        float eye=ViaModernSwimmingState.eyeHeight((EntityPlayer)(Object)this);
        if (!Float.isNaN(eye)) callback.setReturnValue(eye);
    }
}
