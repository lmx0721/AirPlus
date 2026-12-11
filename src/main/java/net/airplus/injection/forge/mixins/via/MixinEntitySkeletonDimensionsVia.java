package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaModernEntityDimensions;
import net.minecraft.entity.monster.EntitySkeleton;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Corrects verified 26.3 skeleton sizes without changing their existing models. */
@Mixin(EntitySkeleton.class)
public abstract class MixinEntitySkeletonDimensionsVia {
    // Individual arguments keep the hot-injected target free of Mixin's generated Args class.
    @ModifyArg(method = {"onLivingUpdate", "setSkeletonType"}, index = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/monster/EntitySkeleton;setSize(FF)V"),
            require = 3, expect = 3, allow = 3)
    private float airplus$modernSkeletonWidth(float width) {
        int profile = ViaModernEntityDimensions.skeletonProfile((EntitySkeleton) (Object) this);
        return profile < 0 ? width : ViaModernEntityDimensions.skeletonWidth(profile);
    }

    @ModifyArg(method = {"onLivingUpdate", "setSkeletonType"}, index = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/monster/EntitySkeleton;setSize(FF)V"),
            require = 3, expect = 3, allow = 3)
    private float airplus$modernSkeletonHeight(float height) {
        int profile = ViaModernEntityDimensions.skeletonProfile((EntitySkeleton) (Object) this);
        return profile < 0 ? height : ViaModernEntityDimensions.skeletonHeight(profile);
    }

    // Mixin 0.7.11 permits only RETURN (not TAIL) for constructor injection.
    @Inject(method = "<init>", at = @At("RETURN"), require = 1, expect = 1, allow = 1)
    private void airplus$initializeModernSkeletonSize(CallbackInfo callback) {
        airplus$synchronizeModernSkeletonSize(callback);
    }

    @Inject(method = {"onLivingUpdate", "setSkeletonType"}, at = @At("TAIL"),
            require = 2, expect = 2, allow = 2)
    private void airplus$synchronizeModernSkeletonSize(CallbackInfo callback) {
        EntitySkeleton skeleton = (EntitySkeleton) (Object) this;
        ViaModernEntityDimensions.synchronizeSkeleton(skeleton,
                ViaModernEntityDimensions.skeletonProfile(skeleton));
    }
}
