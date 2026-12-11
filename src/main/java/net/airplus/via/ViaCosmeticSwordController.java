package net.airplus.via;

import net.minecraft.entity.player.EntityPlayer;

/**
 * The sword air-use that the controller mixin kept from the server on a 26.3 connection (a sword
 * cannot block there, so the block is a local pose only). There is one player controller, so the
 * state is kept here rather than in it: a client attached to a running game cannot add an interface
 * to the controller class.
 */
public final class ViaCosmeticSwordController {
    private ViaCosmeticSwordController() { }

    /** Owned by the controller mixin (client thread). */
    public static final ViaCosmeticSwordUseState STATE = new ViaCosmeticSwordUseState();

    /** True while this player's item in use is such a local-only sword block. */
    public static boolean isCosmeticSwordUse(EntityPlayer player) {
        if (player == null) return false;
        return STATE.active(player, player.getItemInUse(), ViaHooks.nativeInteractionSessionIdentity(player));
    }
}
