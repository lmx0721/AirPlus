package net.airplus.injection.forge.mixins.via;
import net.airplus.via.ViaElytraState;
import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=EntityLivingBase.class,priority=1100)
public abstract class MixinEntityLivingElytraVia {
    @Inject(method="moveEntityWithHeading",at=@At("HEAD"),cancellable=true,require=1)
    private void airplus$fallFlyingTravel(float strafe,float forward,CallbackInfo callback) {
        if (ViaElytraState.travel((EntityLivingBase)(Object)this)) callback.cancel();
    }
    @Inject(method="onUpdate",at=@At("RETURN"),require=1)
    private void airplus$animateElytra(CallbackInfo callback) {
        ViaElytraState.animationTick((EntityLivingBase)(Object)this);
    }
}
