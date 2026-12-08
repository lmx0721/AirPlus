/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.render;

import net.airplus.features.module.modules.render.WeaponModel;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.model.ModelPlayer;
import net.minecraft.entity.Entity;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelPlayer.class)
@SideOnly(Side.CLIENT)
public abstract class MixinModelPlayerWeapon {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void airplus$drawPose(Entity entity, float limbSwing, float limbAmount, float age,
                                  float yaw, float pitch, float scale, CallbackInfo callback) {
        if (!(entity instanceof AbstractClientPlayer)) return;
        WeaponModel module = WeaponModel.INSTANCE;
        if (module.renderPlayerPose((ModelPlayer) (Object) this, (AbstractClientPlayer) entity,
                limbSwing, limbAmount, age, yaw, pitch, scale)) {
            callback.cancel();
        }
    }
}
