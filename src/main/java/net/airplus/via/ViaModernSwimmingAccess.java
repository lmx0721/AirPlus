package net.airplus.via;

import net.minecraft.entity.player.EntityPlayer;

import java.util.Map;

/**
 * Per-player swimming state; neither a static world cache nor an on-wire legacy metadata flag.
 * Kept beside the player instead of in it: a client attached to a running game cannot add fields or
 * interfaces to the player class. Only players of the client's world have one.
 */
public final class ViaModernSwimmingAccess {
    private ViaModernSwimmingAccess() { }

    // Weak keys compared by identity: 1.8 entities are equal when their entity ids are, so a plain
    // WeakHashMap would hand a respawned player the state of the one before.
    private static final Map<EntityPlayer, State> STATES = new com.google.common.collect.MapMaker().weakKeys().makeMap();

    /** The state of this player, or null for a player of the integrated server's world. */
    public static State of(EntityPlayer player) {
        if (player == null || player.worldObj == null || !player.worldObj.isRemote) return null;
        State state = STATES.get(player);
        if (state == null) STATES.put(player, state = new State());
        return state;
    }

    public static final class State {
        public Object world;
        public boolean managed, swimming, eyeInWater, underwater, slowInput;
        public int pose;
        public float nativeWidth, nativeHeight;
    }
}
