package net.airplus.via;

import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;

import java.lang.ref.WeakReference;

/**
 * The supporting-block state of the local player; never shared between worlds or player instances.
 * Kept beside the entity instead of in it: a client attached to a running game cannot add fields or
 * interfaces to the entity class. Only the local player moves by the newer versions' terrain rules,
 * so every other entity has no state here.
 */
public final class ViaTerrainSupportAccess {
    private ViaTerrainSupportAccess() { }

    private static WeakReference<Entity> owner = new WeakReference<Entity>(null);
    private static State state = new State();

    /** The state of this entity, or null when it is not the local player (client thread). */
    public static State of(Entity entity) {
        if (!(entity instanceof EntityPlayerSP)) return null;
        if (owner.get() != entity) {
            owner = new WeakReference<Entity>(entity);
            state = new State();
        }
        return state;
    }

    public static final class State {
        public boolean initialized;
        public boolean hasSupport;
        public boolean onGroundNoBlocks;
        public boolean minorHorizontalCollision;
        public Object world;
        public double trackedX;
        public double trackedY;
        public double trackedZ;
        public int x;
        public int y;
        public int z;
    }
}
