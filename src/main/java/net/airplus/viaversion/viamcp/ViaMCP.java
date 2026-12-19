/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.viaversion.viamcp;

import net.airplus.via.ViaClient;
import net.airplus.via.ViaHooks;
import net.airplus.viaversion.viamcp.gui.AsyncVersionSlider;

import java.io.File;

/**
 * Compatibility facade over the bundled Via stack (ViaVersion / ViaBackwards / ViaRewind /
 * ViaLegacy / ViaAprilFools). The old ViaMCP API is kept so the client's existing checks keep
 * working; the engine below is the new one.
 */
public class ViaMCP {
    public final static int NATIVE_VERSION = 47;
    public static ViaMCP INSTANCE;

    public static void create() {
        create("1.8.9");
    }

    public static void create(String clientVersion) {
        INSTANCE = new ViaMCP(clientVersion);
    }

    /**
     * Whether the bundled ViaVersion has finished loading. Loading is asynchronous (protocol
     * registration and mapping data take a moment); mixins must treat the uninitialized state as
     * native 1.8.
     */
    public static boolean isReady() {
        return ViaClient.ready() || net.airplus.via.LegacyVia.ready();
    }

    private AsyncVersionSlider asyncVersionSlider;

    public ViaMCP() {
        this("1.8.9");
    }

    public ViaMCP(String clientVersion) {
        ViaHooks.start(new File("./config/AirPlus/via"), clientVersion);
    }

    public AsyncVersionSlider getAsyncVersionSlider() {
        return asyncVersionSlider;
    }

    public void initAsyncSlider() {
        this.initAsyncSlider(5, 5, 110, 20);
    }

    public void initAsyncSlider(int x, int y, int width, int height) {
        this.asyncVersionSlider = new AsyncVersionSlider(-1, x, y, Math.max(width, 110), height);
    }
}
