package net.airplus.via;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/**
 * Blocks of newer versions that a 1.8 client has no block for.
 *
 * <p>Nothing is added to the game's block registry: a client that is attached to a running game
 * cannot register blocks any more, and a registry with one block more than the server's would not
 * pass a Forge server's handshake. Such blocks keep the stand-in ViaBackwards gives them (soul soil
 * arrives as soul sand) and get their own look, shape and movement from the server's original block
 * state, which {@link ViaModernWorldProtocol} keeps per position.</p>
 */
public final class ViaModernBlocks {
    private ViaModernBlocks() { }

    /** Always false: there is no local soul soil block (see the class comment). */
    public static boolean isSoulSoil(Block block) {
        return false;
    }

    public static boolean isSoulSpeedBlock(Block block) {
        return block != null && block == Blocks.soul_sand;
    }

    /** The native state id of a local soul soil block; -1, since there is none. */
    static int soulSoilStateId() {
        return -1;
    }
}
