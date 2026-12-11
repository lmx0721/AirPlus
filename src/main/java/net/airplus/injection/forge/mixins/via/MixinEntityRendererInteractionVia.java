package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Match the verified 26.3 entity pick shape before attacks and either hand consume the hit. */
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRendererInteractionVia {
    @Shadow private Minecraft mc;

    @Redirect(method = "getMouseOver", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/Entity;getCollisionBorderSize()F"),
            require = 1, expect = 1, allow = 1)
    private float airplus$modernEntityPickRadius(Entity entity) {
        float original = entity.getCollisionBorderSize();
        // 1.8's default 0.1 selection padding is gone since 1.9 (Entity.getPickRadius is 0 in 26.3),
        // so it applies on every connection translated to 1.9 or newer.
        // Keep explicit overrides (item frames: 0; pickable fireballs: 1), which already match.
        return original == 0.1F && ViaHooks.usesModernCollisionShapes() ? 0.0F : original;
    }
}
