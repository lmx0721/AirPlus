package net.airplus.injection.forge.mixins.accessors;

import net.minecraft.client.model.ModelPlayer;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@SideOnly(Side.CLIENT)
@Mixin({ModelPlayer.class})
public interface IAccessorModelPlayer {
    /** True for the slim ("Alex") arms, which sit one pixel further in. */
    @Accessor("smallArms")
    boolean getSmallArms();
}
