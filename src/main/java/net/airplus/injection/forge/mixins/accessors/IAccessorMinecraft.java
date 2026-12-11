package net.airplus.injection.forge.mixins.accessors;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Timer;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@SideOnly(Side.CLIENT)
@Mixin({Minecraft.class})
public interface IAccessorMinecraft {
    @Accessor
    Logger getLogger();

    @Accessor("timer")
    Timer getTimer();

    @Accessor("rightClickDelayTimer")
    int getRightClickDelayTimer();

    @Accessor("rightClickDelayTimer")
    void setRightClickDelayTimer(int integer);

    @Accessor("fullscreen")
    void setFullscreenFlag(boolean fullscreen);

    @Accessor("tempDisplayWidth")
    int getTempDisplayWidth();

    @Accessor("tempDisplayHeight")
    int getTempDisplayHeight();

    /** The packs every resource reload starts from (the game itself, then anything added here). */
    @Accessor("defaultResourcePacks")
    java.util.List<net.minecraft.client.resources.IResourcePack> getDefaultResourcePacks();

    @Invoker("updateFramebufferSize")
    void invokeUpdateFramebufferSize();
}
