package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.airplus.via.ViaTerrainSupport;
import net.minecraft.client.entity.EntityPlayerSP;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Keep modern run sprinting when a wall only grazes the resolved movement direction. */
@Mixin(value = EntityPlayerSP.class, priority = 1500)
public abstract class MixinEntityPlayerSPCollisionVia {
    @Redirect(method = "onLivingUpdate", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/entity/EntityPlayerSP;isCollidedHorizontally:Z",
            opcode = Opcodes.GETFIELD), require = 1, expect = 1, allow = 1)
    private boolean airplus$blockingHorizontalCollision(EntityPlayerSP player) {
        if (!player.isCollidedHorizontally) return false;
        if (ViaHooks.nativeModernTerrainPhysics(player)) return !ViaTerrainSupport.minorHorizontalCollision(player);
        if (ViaHooks.usesModernMinorCollision(player)) return !ViaTerrainSupport.minorHorizontalCollision(player);
        return true;
    }
}
