package net.airplus.via;

import com.viaversion.viabackwards.protocol.v26_3to26_2.Protocol26_3To26_2;
import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.connection.StorableObject;
import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.api.minecraft.entitydata.EntityData;
import com.viaversion.viaversion.api.protocol.AbstractProtocol;
import com.viaversion.viaversion.api.protocol.packet.State;
import com.viaversion.viaversion.api.protocol.packet.mapping.PacketMapping;
import com.viaversion.viaversion.api.protocol.packet.mapping.PacketMappings;
import com.viaversion.viaversion.api.protocol.remapper.PacketHandler;
import com.viaversion.viaversion.api.type.Types;
import com.viaversion.viaversion.protocols.v26_2to26_3.packet.ClientboundPackets26_3;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityFireworkRocket;

/** Preserve source entity identity and rocket attachment before lossy legacy replacements. */
public final class ViaModernEntityProtocol {
    private static boolean installed;
    private ViaModernEntityProtocol() { }
    static void install() throws ReflectiveOperationException {
        if (installed) return;
        Protocol26_3To26_2 protocol = Via.getManager().getProtocolManager().getProtocol(Protocol26_3To26_2.class);
        if (protocol == null) throw new IllegalStateException("Missing 26.3 entity protocol");
        Field field=AbstractProtocol.class.getDeclaredField("clientboundMappings");field.setAccessible(true);
        PacketMappings mappings=(PacketMappings)field.get(protocol);
        observe(mappings, ClientboundPackets26_3.ADD_ENTITY, wrapper -> {
            int id=wrapper.passthrough(Types.VAR_INT);wrapper.passthrough(Types.UUID);
            int type=wrapper.passthrough(Types.VAR_INT);
            String name=protocol.getMappingData().getEntityMappings().identifier(type);
            if(name!=null)storage(wrapper.user()).entities.put(id,new Visual(name.replace("minecraft:","")));
        });
        observe(mappings, ClientboundPackets26_3.SET_ENTITY_DATA, wrapper -> {
            int id=wrapper.passthrough(Types.VAR_INT);
            java.util.List<EntityData> data=wrapper.passthrough(protocol.types().entityDataList());
            Visual visual=storage(wrapper.user()).entities.get(id);
            if(visual!=null && visual.kind.equals("firework_rocket"))for(EntityData entry:data) {
                // Entity has eight base accessors; FireworkRocketEntity's attachment is #9.
                // Via's OptionalVarIntType decodes to nullable Integer, unlike vanilla's
                // OptionalInt. Also consume an empty value so detached rockets stop boosting.
                if(entry.id()==9 && (entry.getValue()==null || entry.getValue() instanceof Integer))
                    visual.attached=entry.getValue()==null ? -1 : (Integer)entry.getValue();
            }
        });
        // Rewind drops both effects because 1.8 has no matching Potion. Preserve their
        // source identities before downgrade; modern clients retain them until REMOVE.
        observe(mappings, ClientboundPackets26_3.UPDATE_MOB_EFFECT, wrapper -> {
            int entity=wrapper.passthrough(Types.VAR_INT), effect=wrapper.passthrough(Types.VAR_INT);
            Storage state=storage(wrapper.user());publishEffect(wrapper.user(),state,state.effect(entity,effect,true));
        });
        observe(mappings, ClientboundPackets26_3.REMOVE_MOB_EFFECT, wrapper -> {
            int entity=wrapper.passthrough(Types.VAR_INT), effect=wrapper.passthrough(Types.VAR_INT);
            Storage state=storage(wrapper.user());publishEffect(wrapper.user(),state,state.effect(entity,effect,false));
        });
        observe(mappings, ClientboundPackets26_3.REMOVE_ENTITIES, wrapper -> {
            for(int id:wrapper.passthrough(Types.VAR_INT_ARRAY_PRIMITIVE)){
                Storage state=storage(wrapper.user());state.entities.remove(id);publishEffect(wrapper.user(),state,state.removeEffects(id));
            }
        });
        observe(mappings, ClientboundPackets26_3.LOGIN, wrapper -> resetEffects(wrapper.user()));
        observe(mappings, ClientboundPackets26_3.RESPAWN, wrapper -> resetEffects(wrapper.user()));
        installed=true;
    }
    private static void observe(PacketMappings mappings,ClientboundPackets26_3 type,PacketHandler observer) {
        PacketMapping mapping=mappings.mappedPacket(State.PLAY,type.getId());
        if(mapping==null)throw new IllegalStateException("Missing entity mapping "+type);
        PacketHandler original=mapping.handler();
        mapping.setHandler(wrapper -> {
            if(ViaNativePlayerState.usesModernCollisionShapes(wrapper.user())){observer.handle(wrapper);wrapper.resetReader();}
            if(original!=null)original.handle(wrapper);
        });
    }
    static Storage storage(UserConnection user){synchronized(user){Storage storage=user.get(Storage.class);if(storage==null){storage=new Storage();user.put(storage);}return storage;}}
    public static Visual visual(Entity entity) {
        if(entity==null || !ViaOffhandBridge.active())return null;
        ViaSession session=ViaClient.currentSession();
        Storage storage=session==null?null:session.user.get(Storage.class);
        return storage==null?null:storage.entities.get(entity.getEntityId());
    }
    public static boolean attachedRocket(Entity entity){Visual v=visual(entity);return v!=null&&v.kind.equals("firework_rocket")&&v.attached>=0;}
    public static boolean tickRocket(EntityFireworkRocket rocket) {
        Visual visual=visual(rocket);
        if(visual==null || !visual.kind.equals("firework_rocket") || visual.attached<0)return false;
        Entity target=rocket.worldObj.getEntityByID(visual.attached);
        if(target==null)return false;
        rocket.onEntityUpdate();
        if(target==Minecraft.getMinecraft().thePlayer && target instanceof EntityPlayerSP && ViaElytraState.flying((EntityPlayerSP)target)) {
            ViaElytraPhysics.Vector boosted=rocketBoost(new ViaElytraPhysics.Vector(target.motionX,target.motionY,target.motionZ),ViaElytraPhysics.look(target.rotationPitch,target.rotationYaw));
            target.motionX=boosted.x;target.motionY=boosted.y;target.motionZ=boosted.z;
        }
        rocket.setPosition(target.posX,target.posY,target.posZ);
        rocket.motionX=target.motionX;rocket.motionY=target.motionY;rocket.motionZ=target.motionZ;
        return true;
    }
    static ViaElytraPhysics.Vector rocketBoost(ViaElytraPhysics.Vector movement,ViaElytraPhysics.Vector look) {
        // Vec3.add evaluates the complete acceleration before adding existing movement.
        return movement.add(look.x*.1D+(look.x*1.5D-movement.x)*.5D,
                look.y*.1D+(look.y*1.5D-movement.y)*.5D,
                look.z*.1D+(look.z*1.5D-movement.z)*.5D);
    }
    private static void resetEffects(UserConnection user) {
        Storage state=storage(user);state.entities.clear();publishEffect(user,state,state.resetEffects());
    }
    private static void publishEffect(final UserConnection user,final Storage state,final EffectUpdate update) {
        if(update==null)return;
        final Minecraft minecraft=Minecraft.getMinecraft();
        // Offline protocol replays explicitly publish queued events with their fake world token.
        if(minecraft==null)return;
        minecraft.addScheduledTask(() -> {
            if(ViaOffhandBridge.connection()!=user || minecraft.theWorld==null || user.get(Storage.class)!=state) {
                state.pendingEffects.remove(update);return;
            }
            state.applyEffect(update,minecraft.theWorld);
        });
    }
    static boolean hasFlightEffect(UserConnection user,int entity,int mask,Object world) {
        Storage state=user.get(Storage.class);
        Integer flags=state==null || state.effectWorld!=world?null:state.flightEffects.get(entity);
        return flags!=null && (flags&mask)!=0;
    }
    static final class EffectUpdate {
        final long epoch;final int entity,mask,kind;final boolean add;
        EffectUpdate(long epoch,int entity,int mask,int kind,boolean add){this.epoch=epoch;this.entity=entity;this.mask=mask;this.kind=kind;this.add=add;}
    }
    static final class Storage implements StorableObject {
        final ConcurrentHashMap<Integer,Visual> entities=new ConcurrentHashMap<Integer,Visual>();
        // Published state belongs to the Minecraft thread, not the protocol event loop.
        final java.util.Map<Integer,Integer> flightEffects=new java.util.HashMap<Integer,Integer>();
        final java.util.concurrent.ConcurrentLinkedQueue<EffectUpdate> pendingEffects=new java.util.concurrent.ConcurrentLinkedQueue<EffectUpdate>();
        private volatile long sourceEpoch;
        private long appliedEpoch=-1;
        private Object effectWorld;
        synchronized EffectUpdate effect(int entity,int effect,boolean add) {
            // Exact built-in 26.3 mob_effect registry: levitation=24, slow_falling=27.
            int mask=effect==24?1:effect==27?2:0;
            return mask==0?null:offer(new EffectUpdate(sourceEpoch,entity,mask,0,add));
        }
        synchronized EffectUpdate removeEffects(int entity){return offer(new EffectUpdate(sourceEpoch,entity,0,1,false));}
        synchronized EffectUpdate resetEffects(){return offer(new EffectUpdate(++sourceEpoch,0,0,2,false));}
        private EffectUpdate offer(EffectUpdate update){pendingEffects.offer(update);return update;}
        /** Only the queued Minecraft callback may publish into movement's effect state. */
        void applyEffect(EffectUpdate update,Object world) {
            pendingEffects.remove(update);
            if(update.epoch<appliedEpoch)return; // A dispatched reset already superseded this world generation.
            if(appliedEpoch!=update.epoch || update.kind==2) {
                flightEffects.clear();effectWorld=null;appliedEpoch=update.epoch;
            }
            if(update.kind==2)return; // Bind only after the native respawn has installed its world.
            if(effectWorld==null)effectWorld=world;
            if(effectWorld!=world)return;
            if(update.kind==1){flightEffects.remove(update.entity);return;}
            Integer old=flightEffects.get(update.entity);int value=old==null?0:old;
            value=update.add?value|update.mask:value&~update.mask;
            if(value==0)flightEffects.remove(update.entity);else flightEffects.put(update.entity,value);
        }
    }
    public static final class Visual {public final String kind;public volatile int attached=-1;Visual(String kind){this.kind=kind;}}
}
