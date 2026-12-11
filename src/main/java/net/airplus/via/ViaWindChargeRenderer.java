package net.airplus.via;

import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

/** Geometry/UVs and counter-rotation from the installed vanilla 26.3 WindChargeModel. */
public final class ViaWindChargeRenderer extends Render<Entity> {
    private static final ResourceLocation TEXTURE=new ResourceLocation("textures/entity/projectiles/wind_charge.png");
    private final ModelRenderer wind,charge;
    public ViaWindChargeRenderer(RenderManager manager) {
        super(manager);
        ModelBase model=new ModelBase(){};model.textureWidth=64;model.textureHeight=32;
        wind=new ModelRenderer(model,15,20);wind.addBox(-4,-1,-4,8,2,8);
        wind.setTextureOffset(0,9).addBox(-3,-2,-3,6,4,6);
        charge=new ModelRenderer(model,0,0);charge.addBox(-2,-2,-2,4,4,4);
    }
    @Override public ResourceLocation getEntityTexture(Entity entity){return TEXTURE;}
    @Override public void doRender(Entity entity,double x,double y,double z,float yaw,float partial) {
        boolean culling=GL11.glIsEnabled(GL11.GL_CULL_FACE),blending=GL11.glIsEnabled(GL11.GL_BLEND);
        int sourceRgb=GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB),destinationRgb=GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int sourceAlpha=GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA),destinationAlpha=GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        GlStateManager.pushMatrix();
        GlStateManager.matrixMode(GL11.GL_TEXTURE);GlStateManager.pushMatrix();GlStateManager.loadIdentity();
        float age=entity.ticksExisted+partial;
        GlStateManager.translate((age*.03F)%1F,0F,0F);GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        try {
            GlStateManager.translate(x,y,z);GlStateManager.color(1,1,1,1);bindTexture(TEXTURE);
            GlStateManager.disableCull();GlStateManager.enableBlend();GlStateManager.tryBlendFuncSeparate(770,771,1,0);
            // setupAnim replaces the baked -PI/4 rest angle; it does not add to it.
            wind.rotateAngleY=age*16F*((float)Math.PI/180F);
            charge.rotateAngleY=-age*16F*((float)Math.PI/180F);
            wind.render(1F/16F);charge.render(1F/16F);
        }finally{
            GlStateManager.tryBlendFuncSeparate(sourceRgb,destinationRgb,sourceAlpha,destinationAlpha);
            if(blending)GlStateManager.enableBlend();else GlStateManager.disableBlend();
            if(culling)GlStateManager.enableCull();else GlStateManager.disableCull();
            GlStateManager.matrixMode(GL11.GL_TEXTURE);GlStateManager.popMatrix();
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);GlStateManager.popMatrix();
        }
    }
}
