package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.Entity;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * A 26.3 server sends velocity as an exact vector; translated to 1.8 it is rounded to 1/8000 and
 * capped. When nothing changed the packet on its way (a module that edits knockback did not), the
 * server's own vector is applied, as the modern client does.
 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNetHandlerPlayClientVelocityVia {
    @Redirect(method = "handleEntityVelocity", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/Entity;setVelocity(DDD)V"), require = 1)
    private void airplus$exactVelocity(Entity entity, double x, double y, double z, S12PacketEntityVelocity packet) {
        double[] exact = ViaHooks.exactVelocity(packet);
        if (exact == null) entity.setVelocity(x, y, z);
        else entity.setVelocity(exact[0], exact[1], exact[2]);
    }
}
