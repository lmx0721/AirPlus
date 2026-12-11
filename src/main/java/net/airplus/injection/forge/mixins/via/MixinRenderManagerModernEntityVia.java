package net.airplus.injection.forge.mixins.via;
import net.airplus.via.ViaModernEntityProtocol;
import net.airplus.via.ViaWindChargeRenderer;
import net.airplus.via.ViaModernMobRenderer;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(RenderManager.class)
public abstract class MixinRenderManagerModernEntityVia {
    @Unique private Render airplus$windCharge;
    @Unique private final java.util.Map<String,Render> airplus$modernMobs=new java.util.HashMap<String,Render>();
    @Inject(method="getEntityRenderObject",at=@At("RETURN"),cancellable=true,require=1)
    private void airplus$sourceEntityRenderer(Entity entity,CallbackInfoReturnable<Render> callback){
        ViaModernEntityProtocol.Visual visual=ViaModernEntityProtocol.visual(entity);
        if(visual==null)return;
        if(visual.kind.equals("wind_charge")||visual.kind.equals("breeze_wind_charge")){
            if(airplus$windCharge==null)airplus$windCharge=new ViaWindChargeRenderer((RenderManager)(Object)this);
            callback.setReturnValue(airplus$windCharge);
        }else if(entity instanceof EntityLivingBase){
            if(!airplus$modernMobs.containsKey(visual.kind))airplus$modernMobs.put(visual.kind,ViaModernMobRenderer.create((RenderManager)(Object)this,visual.kind));
            Render renderer=airplus$modernMobs.get(visual.kind);if(renderer!=null)callback.setReturnValue(renderer);
        }
    }
}
