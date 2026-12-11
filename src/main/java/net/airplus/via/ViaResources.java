package net.airplus.via;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import net.airplus.injection.forge.mixins.accessors.IAccessorMinecraft;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.client.resources.data.IMetadataSerializer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.event.ModelBakeEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.awt.image.BufferedImage;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * What newer versions look and sound like: the models, textures and sounds under
 * {@code assets/airplus} that the cross-version code shows in place of ViaBackwards' stand-ins.
 *
 * <p>The game only finds resources of its own {@code minecraft} domain on the class path, and this
 * client has no mod resource pack (it is started by a tweaker, or attached to a running game). So
 * the {@code airplus} domain is served by a small pack of its own, read from the class path.</p>
 *
 * <p>It is not loaded at startup: several thousand models take seconds to bake, and a player who
 * stays on 1.8 servers never needs them. The pack is added, and resources reloaded once, right
 * before the first connection that is translated to 1.9 or newer is opened.</p>
 */
public final class ViaResources {
    private ViaResources() { }

    public static final String DOMAIN = "airplus";

    private static volatile boolean loaded;
    private static volatile boolean gaveUp;
    private static volatile String problem;
    private static Listeners listeners;

    /** At startup, on the client thread: only what costs nothing. */
    static void install() {
        // A client attached to a running game was not there when the player renderers were made.
        ViaElytraLayer.attachExisting();
    }

    /** True for connections that show anything of the newer versions (offhand, shields, elytra and up). */
    static boolean wantedFor(ProtocolVersion target) {
        return target != null && target.newerThanOrEqualTo(ProtocolVersion.v1_9);
    }

    /** True once the newer versions' models, textures and sounds are in the game. */
    public static boolean loaded() {
        return loaded && !gaveUp;
    }

    /** For the diagnostics: loaded, not needed yet, or why loading failed. */
    static String status() {
        return gaveUp ? "failed: " + problem : loaded ? "loaded" : "not loaded yet (the first 1.9+ connection loads them)";
    }

    /**
     * Loads the resources, once per game. Called from the connection thread before the connection is
     * opened; returns when the client thread has finished reloading (or gave up). A load that failed
     * is not tried again on every connection.
     */
    static void load() {
        if (loaded || gaveUp) return;
        Minecraft minecraft = Minecraft.getMinecraft();
        // The offline tests connect without a game.
        if (minecraft == null) return;
        try {
            if (minecraft.isCallingFromMinecraftThread()) loadNow();
            else minecraft.addScheduledTask(ViaResources::loadNow).get(180, TimeUnit.SECONDS);
        } catch (Throwable t) {
            failedToLoad(t);
        }
    }

    private static synchronized void loadNow() {
        if (loaded || gaveUp) return;
        long started = System.currentTimeMillis();
        Minecraft minecraft = Minecraft.getMinecraft();
        try {
            List<IResourcePack> packs = ((IAccessorMinecraft) minecraft).getDefaultResourcePacks();
            boolean present = false;
            for (IResourcePack pack : packs) present |= pack instanceof Pack;
            if (!present) packs.add(new Pack());
            // Model and texture registration happen on the events of the reload that follows.
            if (listeners == null) {
                listeners = new Listeners();
                net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(listeners);
            }
            ViaModernItemModels.registerModelVariants();
            minecraft.refreshResources();
            if (gaveUp) return;
            loaded = true;
            ViaClient.LOGGER.info("Loaded the resources of newer versions in {} ms", System.currentTimeMillis() - started);
        } catch (Throwable t) {
            failedToLoad(t);
        }
    }

    private static void failedToLoad(Throwable t) {
        gaveUp = true;
        problem = String.valueOf(t);
        ViaClient.LOGGER.error("The resources of newer versions could not be loaded; their blocks, items and sounds keep ViaBackwards' stand-ins", t);
        try {
            // Later reloads (a resource pack change) must not go through the pack that failed.
            Iterator<IResourcePack> packs = ((IAccessorMinecraft) Minecraft.getMinecraft()).getDefaultResourcePacks().iterator();
            while (packs.hasNext()) if (packs.next() instanceof Pack) packs.remove();
        } catch (Throwable ignored) {
            // Nothing more to undo.
        }
    }

    /**
     * The model and texture registration of the newer versions, on the events of a resource reload.
     * Nothing leaves these methods: the game answers an exception during a reload by clearing the
     * player's own resource pack selection.
     */
    public static final class Listeners {
        private final ViaModernBlockVisuals visuals = new ViaModernBlockVisuals();
        private final ViaModernTextureResolver textures = new ViaModernTextureResolver();

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public void stitchFirst(TextureStitchEvent.Pre event) {
            try { if (!gaveUp) textures.stitch(event); } catch (Throwable t) { failedToLoad(t); }
        }

        @SubscribeEvent
        public void stitch(TextureStitchEvent.Pre event) {
            try { if (!gaveUp) visuals.stitch(event); } catch (Throwable t) { failedToLoad(t); }
        }

        @SubscribeEvent
        public void bake(ModelBakeEvent event) {
            try { if (!gaveUp) visuals.bake(event); } catch (Throwable t) { failedToLoad(t); }
        }

        @SubscribeEvent(priority = EventPriority.LOW)
        public void bakeLast(ModelBakeEvent event) {
            try { if (!gaveUp) textures.bake(event); } catch (Throwable t) { failedToLoad(t); }
        }
    }

    /** The {@code airplus} resource domain, read from the class path. */
    private static final class Pack implements IResourcePack {
        private static String path(ResourceLocation location) {
            return "/assets/" + location.getResourceDomain() + "/" + location.getResourcePath();
        }

        @Override
        public InputStream getInputStream(ResourceLocation location) throws IOException {
            InputStream stream = DOMAIN.equals(location.getResourceDomain()) ? ViaResources.class.getResourceAsStream(path(location)) : null;
            if (stream == null) throw new FileNotFoundException(location.toString());
            return stream;
        }

        @Override
        public boolean resourceExists(ResourceLocation location) {
            return DOMAIN.equals(location.getResourceDomain()) && ViaResources.class.getResource(path(location)) != null;
        }

        @Override
        public Set<String> getResourceDomains() {
            return Collections.singleton(DOMAIN);
        }

        @Override
        public <T extends IMetadataSection> T getPackMetadata(IMetadataSerializer serializer, String section) {
            return null;
        }

        @Override
        public BufferedImage getPackImage() {
            return null;
        }

        @Override
        public String getPackName() {
            return "AirPlus newer versions";
        }
    }
}
