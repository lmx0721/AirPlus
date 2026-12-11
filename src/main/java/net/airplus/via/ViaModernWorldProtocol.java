package net.airplus.via;

import com.viaversion.viabackwards.protocol.v26_3to26_2.Protocol26_3To26_2;
import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.connection.*;
import com.viaversion.viaversion.api.data.entity.EntityTracker;
import com.viaversion.viaversion.api.minecraft.*;
import com.viaversion.viaversion.api.minecraft.chunks.*;
import com.viaversion.viaversion.api.protocol.AbstractProtocol;
import com.viaversion.viaversion.api.protocol.packet.State;
import com.viaversion.viaversion.api.protocol.packet.mapping.*;
import com.viaversion.viaversion.api.protocol.remapper.PacketHandler;
import com.viaversion.viaversion.api.type.*;
import com.viaversion.viaversion.api.type.types.chunk.ChunkType26_1;
import com.viaversion.viaversion.protocols.v26_2to26_3.packet.ClientboundPackets26_3;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.BlockPos;
import net.minecraft.world.World;

/** Original 26.3 block states shared by source visuals and collision geometry. */
public final class ViaModernWorldProtocol {
    private static boolean installed;
    private static final ThreadLocal<Snapshot> RENDER_SOURCE=new ThreadLocal<Snapshot>();
    private ViaModernWorldProtocol() { }
    static void install() throws ReflectiveOperationException {
        if(installed)return;
        Protocol26_3To26_2 protocol=Via.getManager().getProtocolManager().getProtocol(Protocol26_3To26_2.class);
        Field field=AbstractProtocol.class.getDeclaredField("clientboundMappings");field.setAccessible(true);
        PacketMappings mappings=(PacketMappings)field.get(protocol);
        observe(mappings,ClientboundPackets26_3.LEVEL_CHUNK_WITH_LIGHT,wrapper->{
            EntityTracker tracker=wrapper.user().getEntityTracker(Protocol26_3To26_2.class);
            int sections=tracker.currentWorldSectionHeight();
            if(sections<=0)return;
            Type<Chunk> type=new ChunkType26_1(sections,bits(protocol.getMappingData().getBlockStateMappings().size()),bits(tracker.biomesSent()));
            Chunk chunk=wrapper.passthrough(type);
            capture(storage(wrapper.user()),chunk,tracker.currentMinY()>>4);
            invalidate(wrapper.user(),(chunk.getX()<<4)-1,0,(chunk.getZ()<<4)-1,(chunk.getX()<<4)+16,255,(chunk.getZ()<<4)+16);
        });
        observe(mappings,ClientboundPackets26_3.BLOCK_UPDATE,wrapper->{
            BlockPosition pos=wrapper.passthrough(Types.BLOCK_POSITION1_14);
            storage(wrapper.user()).set(pos.x(),pos.y(),pos.z(),wrapper.passthrough(Types.VAR_INT));
            invalidate(wrapper.user(),pos.x()-1,pos.y()-1,pos.z()-1,pos.x()+1,pos.y()+1,pos.z()+1);
        });
        observe(mappings,ClientboundPackets26_3.SECTION_BLOCKS_UPDATE,wrapper->{
            long section=wrapper.passthrough(Types.LONG);
            int x=(int)(section>>42),y=(int)(section<<44>>44),z=(int)(section<<22>>42);
            storage(wrapper.user()).setSection(x,y,z,wrapper.passthrough(Types.VAR_LONG_BLOCK_CHANGE_ARRAY));
            invalidate(wrapper.user(),(x<<4)-1,(y<<4)-1,(z<<4)-1,(x<<4)+16,(y<<4)+16,(z<<4)+16);
        });
        observe(mappings,ClientboundPackets26_3.FORGET_LEVEL_CHUNK,wrapper->{
            ChunkPosition pos=wrapper.passthrough(Types.CHUNK_POSITION);
            storage(wrapper.user()).unload(pos.chunkX(),pos.chunkZ());
        });
        observe(mappings,ClientboundPackets26_3.LOGIN,wrapper->storage(wrapper.user()).clear());
        observe(mappings,ClientboundPackets26_3.RESPAWN,wrapper->storage(wrapper.user()).clear());
        installed=true;
    }
    private static int bits(int count){return 32-Integer.numberOfLeadingZeros(Math.max(1,count-1));}
    /** A changed source state can retain the same legacy proxy, bypassing native render dirtiness. */
    private static void invalidate(final UserConnection user,final int x1,final int y1,final int z1,final int x2,final int y2,final int z2){
        final Minecraft mc=Minecraft.getMinecraft();if(mc==null)return;
        final Storage source=storage(user);final long epoch=source.epoch;
        mc.addScheduledTask(()->{
            ViaSession session=ViaClient.currentSession();
            if(session==null||session.user!=user||source.epoch!=epoch||mc.theWorld==null)return;
            mc.theWorld.markBlockRangeForRenderUpdate(x1,y1,z1,x2,y2,z2);
        });
    }
    /** Shared by every all-air section; never written to. */
    private static final short[] AIR=new short[4096];
    static void capture(Storage storage,Chunk chunk,int minSection){
        ChunkData data=new ChunkData();ChunkSection[] sections=chunk.getSections();
        for(int y=0;y<sections.length;y++)if(sections[y]!=null){
            DataPalette palette=sections[y].palette(PaletteType.BLOCKS);
            // Most sections of a 1.18+ column are nothing but air. They share one array (every
            // write copies a section first), which keeps a wide view distance from holding
            // hundreds of megabytes.
            short[] states;
            if(palette.size()==1&&palette.idByIndex(0)==0)states=AIR;
            else{states=new short[4096];for(int i=0;i<states.length;i++)states[i]=(short)palette.idAt(i);}
            data.sections.put(y+minSection,states);
        }
        storage.replace(chunk.getX(),chunk.getZ(),data);
    }
    private static void observe(PacketMappings mappings,ClientboundPackets26_3 type,PacketHandler observer){
        PacketMapping mapping=mappings.mappedPacket(State.PLAY,type.getId());
        if(mapping==null)throw new IllegalStateException("Missing world mapping "+type);
        PacketHandler original=mapping.handler();
        mapping.setHandler(wrapper->{
            if(ViaNativePlayerState.usesModernCollisionShapes(wrapper.user())){observer.handle(wrapper);wrapper.resetReader();}
            if(original!=null)original.handle(wrapper);
        });
    }
    static Storage storage(UserConnection user){synchronized(user){Storage s=user.get(Storage.class);if(s==null){s=new Storage();user.put(s);}return s;}}
    public static int state(BlockPos pos){
        if(pos==null)return -1;
        Snapshot snapshot=RENDER_SOURCE.get();if(snapshot!=null)return snapshot.get(pos);
        if(!ViaOffhandBridge.active())return -1;
        ViaSession session=ViaClient.currentSession();Storage s=session==null?null:session.user.get(Storage.class);
        return s==null?-1:s.get(pos.getX(),pos.getY(),pos.getZ());
    }
    /** A source-only decoration section may be entirely air after legacy packet translation. */
    public static boolean hasRenderableSection(BlockPos pos){
        if(pos==null)return false;
        Snapshot snapshot=RENDER_SOURCE.get();if(snapshot!=null)return snapshot.hasRenderableSection(pos);
        if(!ViaOffhandBridge.active())return false;
        ViaSession session=ViaClient.currentSession();Storage storage=session==null?null:session.user.get(Storage.class);
        if(storage==null)return false;
        ChunkData chunk=storage.chunks.get(ChunkPosition.chunkKey(pos.getX()>>4,pos.getZ()>>4));
        if(chunk==null)return false;
        short[] section=chunk.sections.get(pos.getY()>>4);if(section==null)return false;
        for(short state:section)if(ViaModernBlockVisuals.hasModel(state&65535))return true;
        return false;
    }
    /** Keep one immutable source view for a complete worker rebuild, including face neighbours. */
    public static void beginRender(BlockPos origin){
        RENDER_SOURCE.remove();
        if(origin==null||!ViaOffhandBridge.active())return;
        ViaSession session=ViaClient.currentSession();Storage source=session==null?null:session.user.get(Storage.class);
        if(source!=null)RENDER_SOURCE.set(source.snapshot(origin));
    }
    public static void endRender(){RENDER_SOURCE.remove();}

    /** Native 1.8 predicts placement/breaking before a modern server acknowledges it.
     * A confirmed source-air cell must not hide that placement, nor may an old source
     * model resurrect a locally removed block while only BLOCK_CHANGED_ACK is received.
     */
    public static Prediction beginPrediction(World world,BlockPos origin){
        if(world==null||origin==null||!world.isRemote||!ViaOffhandBridge.active())return null;
        ViaSession session=ViaClient.currentSession();Storage source=session==null?null:session.user.get(Storage.class);
        return source==null?null:new Prediction(world,origin,source);
    }

    public static void endPrediction(Prediction prediction){
        if(prediction==null)return;
        Minecraft mc=Minecraft.getMinecraft();ViaSession session=ViaClient.currentSession();
        if(mc==null||mc.theWorld!=prediction.world||session==null
                ||session.user.get(Storage.class)!=prediction.source||prediction.source.epoch!=prediction.epoch)return;
        prediction.apply();
    }

    public static final class Prediction {
        final World world;final Storage source;final long epoch;
        final Snapshot sourceSnapshot;
        final BlockPos[] positions=new BlockPos[36];final IBlockState[] nativeStates=new IBlockState[36];
        Prediction(World world,BlockPos origin,Storage source){
            this.world=world;this.source=source;this.sourceSnapshot=source.snapshot(origin);this.epoch=sourceSnapshot.epoch;int i=0;
            // Includes the clicked cell, every adjacent placement face and upper door halves.
            for(int x=-1;x<=1;x++)for(int y=-1;y<=2;y++)for(int z=-1;z<=1;z++){
                BlockPos pos=origin.add(x,y,z);positions[i]=pos;nativeStates[i++]=world.getBlockState(pos);
            }
        }
        void apply(){
            // World callbacks must stay outside the source monitor: packets may arrive during them.
            BlockPos[] changed=new BlockPos[positions.length];
            for(int i=0;i<positions.length;i++){
                if(nativeStates[i]!=world.getBlockState(positions[i]))changed[i]=positions[i];
            }
            boolean[] forgotten=source.forget(sourceSnapshot,changed);
            for(int i=0;i<positions.length;i++)if(forgotten[i])
                world.markBlockRangeForRenderUpdate(positions[i].add(-1,-1,-1),positions[i].add(1,1,1));
        }
    }
    static final class Snapshot {
        final long epoch;
        final java.util.Map<Long,java.util.Map<Integer,short[]>> chunks=new java.util.HashMap<Long,java.util.Map<Integer,short[]>>();
        Snapshot(long epoch){this.epoch=epoch;}
        short[] section(BlockPos pos){
            java.util.Map<Integer,short[]> chunk=chunks.get(ChunkPosition.chunkKey(pos.getX()>>4,pos.getZ()>>4));
            return chunk==null?null:chunk.get(pos.getY()>>4);
        }
        int get(BlockPos pos){
            short[] section=section(pos);if(section==null)return -1;
            int state=section[ChunkSection.index(pos.getX()&15,pos.getY()&15,pos.getZ()&15)]&65535;return state==65535?-1:state;
        }
        boolean hasRenderableSection(BlockPos pos){
            java.util.Map<Integer,short[]> chunk=chunks.get(ChunkPosition.chunkKey(pos.getX()>>4,pos.getZ()>>4));
            short[] section=chunk==null?null:chunk.get(pos.getY()>>4);if(section==null)return false;
            for(short state:section)if(ViaModernBlockVisuals.hasModel(state&65535))return true;return false;
        }
    }
    static final class ChunkData {final ConcurrentHashMap<Integer,short[]> sections=new ConcurrentHashMap<Integer,short[]>();}
    static final class Storage implements StorableObject {
        final ConcurrentHashMap<Long,ChunkData> chunks=new ConcurrentHashMap<Long,ChunkData>();
        volatile long epoch;
        synchronized void clear(){epoch++;chunks.clear();}
        synchronized void unload(int x,int z){chunks.remove(ChunkPosition.chunkKey(x,z));}
        synchronized void replace(int x,int z,ChunkData data){chunks.put(ChunkPosition.chunkKey(x,z),data);}
        int get(int x,int y,int z){ChunkData c=chunks.get(ChunkPosition.chunkKey(x>>4,z>>4));if(c==null)return -1;short[] s=c.sections.get(y>>4);if(s==null)return -1;int state=s[ChunkSection.index(x&15,y&15,z&15)]&65535;return state==65535?-1:state;}
        synchronized Snapshot snapshot(BlockPos origin){
            Snapshot result=new Snapshot(epoch);int cx=origin.getX()>>4,cz=origin.getZ()>>4,sy=origin.getY()>>4;
            for(int x=cx-1;x<=cx+1;x++)for(int z=cz-1;z<=cz+1;z++){
                long key=ChunkPosition.chunkKey(x,z);ChunkData chunk=chunks.get(key);if(chunk==null)continue;
                java.util.Map<Integer,short[]> sections=new java.util.HashMap<Integer,short[]>();
                for(int y=sy-1;y<=sy+1;y++){short[] section=chunk.sections.get(y);if(section!=null)sections.put(y,section);}
                result.chunks.put(key,sections);
            }
            return result;
        }
        synchronized void setSection(int x,int y,int z,BlockChangeRecord[] updates){
            ChunkData chunk=chunks.computeIfAbsent(ChunkPosition.chunkKey(x,z),key->new ChunkData());
            short[] previous=chunk.sections.get(y),section=previous==null?new short[4096]:previous.clone();
            if(previous==null)java.util.Arrays.fill(section,(short)65535);
            for(BlockChangeRecord record:updates){int state=record.getBlockId();if(state>=0&&state<65535)section[ChunkSection.index(record.getSectionX(),record.getSectionY(),record.getSectionZ())]=(short)state;}
            chunk.sections.put(y,section);
        }
        synchronized void set(int x,int y,int z,int state){
            if(state<0||state>=65535)return;
            ChunkData c=chunks.computeIfAbsent(ChunkPosition.chunkKey(x>>4,z>>4),key->new ChunkData());
            short[] section=c.sections.get(y>>4);
            if(section==null){section=new short[4096];java.util.Arrays.fill(section,(short)65535);}else section=section.clone();
            section[ChunkSection.index(x&15,y&15,z&15)]=(short)state;c.sections.put(y>>4,section);
        }
        /** A packet replaces a section token even when it confirms the same numerical state.
         * Batch local changes so our own copy-on-write cannot invalidate the next captured cell.
         */
        synchronized boolean[] forget(Snapshot expected,BlockPos[] positions){
            boolean[] forgotten=new boolean[positions.length];
            if(epoch!=expected.epoch)return forgotten;
            java.util.Map<short[],short[]> replacements=new java.util.IdentityHashMap<short[],short[]>();
            for(int i=0;i<positions.length;i++){
                BlockPos pos=positions[i];if(pos==null)continue;
                short[] captured=expected.section(pos);if(captured==null)continue;
                ChunkData chunk=chunks.get(ChunkPosition.chunkKey(pos.getX()>>4,pos.getZ()>>4));
                if(chunk==null||chunk.sections.get(pos.getY()>>4)!=captured)continue;
                int index=ChunkSection.index(pos.getX()&15,pos.getY()&15,pos.getZ()&15);
                if((captured[index]&65535)==65535)continue;
                short[] section=replacements.get(captured);
                if(section==null){section=captured.clone();replacements.put(captured,section);}
                section[index]=(short)65535;forgotten[i]=true;
            }
            // Publish only finished immutable arrays; existing render snapshots retain the originals.
            for(int i=0;i<positions.length;i++)if(forgotten[i]){
                BlockPos pos=positions[i];
                chunks.get(ChunkPosition.chunkKey(pos.getX()>>4,pos.getZ()>>4)).sections.put(pos.getY()>>4,replacements.get(expected.section(pos)));
            }
            return forgotten;
        }
    }
}
