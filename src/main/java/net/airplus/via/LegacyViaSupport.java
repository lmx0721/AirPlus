package net.airplus.via;

import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;

/** Runtime helpers for the isolated legacy Via stack, whose own jar is not remapped. */
public final class LegacyViaSupport {
    private LegacyViaSupport() { }

    public static boolean isSword() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return false;
        }
        ItemStack held = mc.thePlayer.getCurrentEquippedItem();
        return held != null && held.getItem() instanceof ItemSword;
    }
}
