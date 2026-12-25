package net.airplus.via;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.viaversion.viabackwards.protocol.v1_20to1_19_4.Protocol1_20To1_19_4;
import com.viaversion.viabackwards.protocol.v26_3to26_2.Protocol26_3To26_2;
import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.connection.*;
import com.viaversion.viaversion.api.data.entity.EntityTracker;
import com.viaversion.viaversion.api.minecraft.*;
import com.viaversion.viaversion.api.minecraft.chunks.*;
import com.viaversion.viaversion.api.protocol.AbstractProtocol;
import com.viaversion.viaversion.api.protocol.packet.ClientboundPacketType;
import com.viaversion.viaversion.api.protocol.packet.State;
import com.viaversion.viaversion.api.protocol.packet.mapping.*;
import com.viaversion.viaversion.api.protocol.remapper.PacketHandler;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.api.type.*;
import com.viaversion.viaversion.api.type.types.chunk.ChunkType1_18;
import com.viaversion.viaversion.api.type.types.chunk.ChunkType26_1;
import com.viaversion.viaversion.protocols.v1_19_3to1_19_4.packet.ClientboundPackets1_19_4;
import com.viaversion.viaversion.protocols.v26_2to26_3.packet.ClientboundPackets26_3;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.BlockPos;
import net.minecraft.world.World;

/** Original 26.3 block states shared by source visuals and collision geometry. */
public final class ViaModernWorldProtocol {
    private static boolean installed;
    private static final ThreadLocal<Snapshot> RENDER_SOURCE=new ThreadLocal<Snapshot>();
    private static volatile int[] stateMap120;
    private ViaModernWorldProtocol() { }
    static void install() throws ReflectiveOperationException {
        if(installed)return;
        install263();
        install120();
        installed=true;
    }
    private static void install263() throws ReflectiveOperationException {
        Protocol26_3To26_2 protocol=Via.getManager().getProtocolManager().getProtocol(Protocol26_3To26_2.class);
        PacketMappings mappings=mappings(protocol);
        Predicate<UserConnection> gate=ViaNativePlayerState::usesModernCollisionShapes;
        observe(protocol,mappings,ClientboundPackets26_3.LEVEL_CHUNK_WITH_LIGHT,gate,wrapper->{
            EntityTracker tracker=wrapper.user().getEntityTracker(Protocol26_3To26_2.class);
            int sections=tracker.currentWorldSectionHeight();
            if(sections<=0)return;
            Type<Chunk> type=new ChunkType26_1(sections,bits(protocol.getMappingData().getBlockStateMappings().size()),bits(tracker.biomesSent()));
            Chunk chunk=wrapper.passthrough(type);
            capture(storage(wrapper.user()),chunk,tracker.currentMinY()>>4,null);
            invalidate(wrapper.user(),(chunk.getX()<<4)-1,0,(chunk.getZ()<<4)-1,(chunk.getX()<<4)+16,255,(chunk.getZ()<<4)+16);
        });
        observe(protocol,mappings,ClientboundPackets26_3.BLOCK_UPDATE,gate,wrapper->{
            BlockPosition pos=wrapper.passthrough(Types.BLOCK_POSITION1_14);
            storage(wrapper.user()).set(pos.x(),pos.y(),pos.z(),wrapper.passthrough(Types.VAR_INT));
            invalidate(wrapper.user(),pos.x()-1,pos.y()-1,pos.z()-1,pos.x()+1,pos.y()+1,pos.z()+1);
        });
        observe(protocol,mappings,ClientboundPackets26_3.SECTION_BLOCKS_UPDATE,gate,wrapper->{
            long section=wrapper.passthrough(Types.LONG);
            int x=(int)(section>>42),y=(int)(section<<44>>44),z=(int)(section<<22>>42);
            storage(wrapper.user()).setSection(x,y,z,wrapper.passthrough(Types.VAR_LONG_BLOCK_CHANGE_ARRAY),null);
            invalidate(wrapper.user(),(x<<4)-1,(y<<4)-1,(z<<4)-1,(x<<4)+16,(y<<4)+16,(z<<4)+16);
        });
        observe(protocol,mappings,ClientboundPackets26_3.FORGET_LEVEL_CHUNK,gate,wrapper->{
            ChunkPosition pos=wrapper.passthrough(Types.CHUNK_POSITION);
            storage(wrapper.user()).unload(pos.chunkX(),pos.chunkZ());
        });
        observe(protocol,mappings,ClientboundPackets26_3.LOGIN,gate,wrapper->storage(wrapper.user()).clear());
        observe(protocol,mappings,ClientboundPackets26_3.RESPAWN,gate,wrapper->storage(wrapper.user()).clear());
    }
    /** 1.20/1.20.1 (protocol 763) speaks the same chunk and block update shapes as 1.19.4. */
    private static void install120() {
        try {
            Protocol1_20To1_19_4 protocol=Via.getManager().getProtocolManager().getProtocol(Protocol1_20To1_19_4.class);
            if(protocol==null)return;
            PacketMappings mappings=mappings(protocol);
            // 真 1.20.x 服务端登录后必发 SET_SIMULATION_DISTANCE；ViaVersion 把旧后端翻成 1.20.1 时
            // 不会补发这个包，用它区分真 1.20.x 后端与 1.20.1 代理+旧后端（见 ViaNativePlayerState）。
            observe(protocol,mappings,ClientboundPackets1_19_4.SET_SIMULATION_DISTANCE,
                    ViaModernWorldProtocol::is120Connection,wrapper->ViaNativePlayerState.markReal120Backend(wrapper.user()));
            int[] map=stateMap120();
            if(map==null){ViaClient.LOGGER.error("Missing 1.20 state map; 1.20 keeps ViaBackwards' block stand-ins");return;}
            Predicate<UserConnection> gate=ViaModernWorldProtocol::is120Connection;
            observe(protocol,mappings,ClientboundPackets1_19_4.LEVEL_CHUNK_WITH_LIGHT,gate,wrapper->{
                EntityTracker tracker=wrapper.user().getEntityTracker(Protocol1_20To1_19_4.class);
                if(tracker==null)return;
                int sections=tracker.currentWorldSectionHeight();
                if(sections<=0)return;
                Type<Chunk> type=new ChunkType1_18(sections,bits(protocol.getMappingData().getBlockStateMappings().size()),bits(tracker.biomesSent()));
                Chunk chunk=wrapper.passthrough(type);
                int minSection=tracker.currentMinY()>>4;
                capture(storage(wrapper.user()),chunk,minSection,map);
                int minY=minSection<<4,maxY=((minSection+sections)<<4)-1;
                invalidate(wrapper.user(),(chunk.getX()<<4)-1,minY,(chunk.getZ()<<4)-1,(chunk.getX()<<4)+16,maxY,(chunk.getZ()<<4)+16);
            });
            observe(protocol,mappings,ClientboundPackets1_19_4.BLOCK_UPDATE,gate,wrapper->{
                BlockPosition pos=wrapper.passthrough(Types.BLOCK_POSITION1_14);
                storage(wrapper.user()).set(pos.x(),pos.y(),pos.z(),mapState(map,wrapper.passthrough(Types.VAR_INT)));
                invalidate(wrapper.user(),pos.x()-1,pos.y()-1,pos.z()-1,pos.x()+1,pos.y()+1,pos.z()+1);
            });
            observe(protocol,mappings,ClientboundPackets1_19_4.SECTION_BLOCKS_UPDATE,gate,wrapper->{
                long section=wrapper.passthrough(Types.LONG);
                int x=(int)(section>>42),y=(int)(section<<44>>44),z=(int)(section<<22>>42);
                storage(wrapper.user()).setSection(x,y,z,wrapper.passthrough(Types.VAR_LONG_BLOCK_CHANGE_ARRAY),map);
                invalidate(wrapper.user(),(x<<4)-1,(y<<4)-1,(z<<4)-1,(x<<4)+16,(y<<4)+16,(z<<4)+16);
            });
            observe(protocol,mappings,ClientboundPackets1_19_4.FORGET_LEVEL_CHUNK,gate,wrapper->{
                // 1.20/1.20.1 still sends two ints; Types.CHUNK_POSITION is the 1.20.2+ long form and
                // would leave a ChunkPosition value in the wrapper that lower protocols cannot read.
                int x=wrapper.passthrough(Types.INT);
                int z=wrapper.passthrough(Types.INT);
                storage(wrapper.user()).unload(x,z);
            });
            observe(protocol,mappings,ClientboundPackets1_19_4.LOGIN,gate,wrapper->storage(wrapper.user()).clear());
            observe(protocol,mappings,ClientboundPackets1_19_4.RESPAWN,gate,wrapper->storage(wrapper.user()).clear());
        } catch (Throwable failure) {
            ViaClient.LOGGER.error("Modern world visuals for 1.20 could not be installed", failure);
        }
    }
    private static boolean is120Connection(UserConnection connection) {
        ProtocolVersion target=connection==null?null:connection.getProtocolInfo().serverProtocolVersion();
        return ViaNativePlayerState.usesModernCollisionShapes(connection)
                && target!=null && target.getVersion()==ProtocolVersion.v1_20.getVersion();
    }
    private static PacketMappings mappings(AbstractProtocol<?, ?, ?, ?> protocol) throws ReflectiveOperationException {
        Field field=AbstractProtocol.class.getDeclaredField("clientboundMappings");field.setAccessible(true);
        return (PacketMappings)field.get(protocol);
    }
    /** 1.20/1.20.1 source state ids mapped to their canonical 26.3 state ids. */
    private static int[] stateMap120() {
        int[] map=stateMap120;if(map!=null)return map;
        try(InputStream in=ViaModernWorldProtocol.class.getResourceAsStream("/assets/airplus/via/state-map-1.20.json")){
            if(in==null)return null;
            JsonArray array=new JsonParser().parse(new InputStreamReader(in,StandardCharsets.UTF_8)).getAsJsonArray();
            int[] loaded=new int[array.size()];for(int i=0;i<loaded.length;i++)loaded[i]=array.get(i).getAsInt();
            stateMap120=loaded;return loaded;
        } catch (Exception failure) {
            ViaClient.LOGGER.error("Could not load the 1.20 block state map", failure);return null;
        }
    }
    private static int mapState(int[] map,int state) {
        if(state<0)return -1;
        if(map==null)return state<65535?state:-1;
        return state<map.length?map[state]:-1;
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
    static void capture(Storage storage,Chunk chunk,int minSection,int[] map){
        ChunkData data=new ChunkData();ChunkSection[] sections=chunk.getSections();
        for(int y=0;y<sections.length;y++)if(sections[y]!=null){
            DataPalette palette=sections[y].palette(PaletteType.BLOCKS);
            // Most sections of a 1.18+ column are nothing but air. They share one array (every
            // write copies a section first), which keeps a wide view distance from holding
            // hundreds of megabytes.
            short[] states;
            int single=palette.size()==1?mapState(map,palette.idByIndex(0)):Integer.MIN_VALUE;
            if(single==0)states=AIR;
            else if(single!=Integer.MIN_VALUE){states=new short[4096];Arrays.fill(states,(short)(single<0?65535:single));}
            else{states=new short[4096];for(int i=0;i<states.length;i++){int state=mapState(map,palette.idAt(i));states[i]=(short)(state<0?65535:state);}}
            data.sections.put(y+minSection,states);
        }
        storage.replace(chunk.getX(),chunk.getZ(),data);
    }
    private static void observe(AbstractProtocol<?, ?, ?, ?> protocol,PacketMappings mappings,ClientboundPacketType type,
                                Predicate<UserConnection> gate,PacketHandler observer){
        PacketMapping mapping=mappings.mappedPacket(State.PLAY,type.getId());
        if(mapping==null){
            // Not every protocol explicitly maps packets it leaves alone (e.g. chunk unload).
            protocol.registerClientbound(State.PLAY,type,wrapper->{});
            mapping=mappings.mappedPacket(State.PLAY,type.getId());
        }
        if(mapping==null)throw new IllegalStateException("Missing world mapping "+type);
        PacketHandler original=mapping.handler();
        mapping.setHandler(wrapper->{
            if(gate.test(wrapper.user())){observer.handle(wrapper);wrapper.resetReader();}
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
        synchronized void setSection(int x,int y,int z,BlockChangeRecord[] updates,int[] map){
            ChunkData chunk=chunks.computeIfAbsent(ChunkPosition.chunkKey(x,z),key->new ChunkData());
            short[] previous=chunk.sections.get(y),section=previous==null?new short[4096]:previous.clone();
            if(previous==null)Arrays.fill(section,(short)65535);
            for(BlockChangeRecord record:updates){
                int state=mapState(map,record.getBlockId());
                section[ChunkSection.index(record.getSectionX(),record.getSectionY(),record.getSectionZ())]=(short)(state<0?65535:state);
            }
            chunk.sections.put(y,section);
        }
        synchronized void set(int x,int y,int z,int state){
            if(state>=65535)return;
            if(state<0)state=65535;
            ChunkData c=chunks.computeIfAbsent(ChunkPosition.chunkKey(x>>4,z>>4),key->new ChunkData());
            short[] section=c.sections.get(y>>4);
            if(section==null){section=new short[4096];Arrays.fill(section,(short)65535);}else section=section.clone();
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
