package net.airplus.via;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.ActiveRenderInfo;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import org.lwjgl.BufferUtils;
import org.lwjgl.util.glu.GLU;

/** Selects the source block for the full-screen obstruction overlay, independent of legacy proxies. */
public final class ViaModernBlockOverlay {
    private static final FloatBuffer POINT=BufferUtils.createFloatBuffer(3);
    private static BlockPos overlaySource;
    public static void source(BlockPos pos){overlaySource=pos;}
    public static BlockPos source(){return overlaySource;}
    // ActiveRenderInfo keeps its matrices private. They are read through reflection (MCP and SRG
    // names) rather than an access transformer: a client attached to a running game cannot change
    // the access of a class that is already loaded.
    private static final IntBuffer VIEWPORT=buffer("VIEWPORT","field_178814_a");
    private static final FloatBuffer MODELVIEW=buffer("MODELVIEW","field_178812_b");
    private static final FloatBuffer PROJECTION=buffer("PROJECTION","field_178813_c");
    private ViaModernBlockOverlay(){}
    @SuppressWarnings("unchecked")
    private static <T> T buffer(String... names){
        try{return (T)net.minecraftforge.fml.relauncher.ReflectionHelper.findField(ActiveRenderInfo.class,names).get(null);}
        catch(Throwable failure){ViaClient.LOGGER.warn("The camera matrices cannot be read; the view-blocked overlay keeps the 1.8 rule",failure);return null;}
    }
    public static BlockPos blockingPosition(EntityPlayerSP player){
        if(player==null||player.noClip||player.isPlayerSleeping()||player.worldObj==null)return null;
        AxisAlignedBB near=nearPlane(player);
        for(int i=0;i<8;i++){
            BlockPos pos=new BlockPos(player.posX+(((i>>0)%2)-0.5F)*player.width*0.8F,
                    player.posY+player.getEyeHeight()+(((i>>1)%2)-0.5F)*0.1F,
                    player.posZ+(((i>>2)%2)-0.5F)*player.width*0.8F);
            boolean nativeValue=player.worldObj.getBlockState(pos).getBlock().isVisuallyOpaque();
            if(ViaModernBlockRenderCatalog.blocksView(ViaModernWorldProtocol.state(pos),pos,near,nativeValue))return pos;
        }
        return null;
    }
    /** ActiveRenderInfo retains the world camera matrices while the hand/overlay matrices are changed. */
    private static AxisAlignedBB nearPlane(EntityPlayerSP player){
        double minX=Double.POSITIVE_INFINITY,minY=minX,minZ=minX,maxX=Double.NEGATIVE_INFINITY,maxY=maxX,maxZ=maxX;
        if(VIEWPORT==null||MODELVIEW==null||PROJECTION==null)return null;
        int vx=VIEWPORT.get(0),vy=VIEWPORT.get(1),vw=VIEWPORT.get(2),vh=VIEWPORT.get(3);
        if(vw<=0||vh<=0)return null;
        for(int i=0;i<4;i++){
            POINT.clear();if(!GLU.gluUnProject(vx+((i&1)==0?0:vw),vy+((i&2)==0?0:vh),0.0F,MODELVIEW,PROJECTION,VIEWPORT,POINT))return null;
            double x=POINT.get(0)+player.posX,y=POINT.get(1)+player.posY,z=POINT.get(2)+player.posZ;
            minX=Math.min(minX,x);minY=Math.min(minY,y);minZ=Math.min(minZ,z);maxX=Math.max(maxX,x);maxY=Math.max(maxY,y);maxZ=Math.max(maxZ,z);
        }
        return new AxisAlignedBB(minX,minY,minZ,maxX,maxY,maxZ);
    }
}
