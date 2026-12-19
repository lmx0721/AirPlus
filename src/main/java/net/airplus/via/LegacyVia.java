package net.airplus.via;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.NetworkManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Second, legacy Via stack: the Via stack of commit 5dfeb558 (ViaVersion 4.9.4 + ViaLoadingBase),
 * used only when translating to 1.12.2. Every other version keeps using the current Via stack
 * ({@link ViaClient}).
 *
 * <p>The two stacks share package names but not classes, so the legacy stack lives in its own
 * child-first class loader over jars bundled as resources in this mod. Only the Netty
 * {@link Channel} crosses the boundary, and nothing in this class links to a ViaVersion type of
 * either stack.</p>
 */
public final class LegacyVia {
    private LegacyVia() {
    }

    private static final Logger LOGGER = LogManager.getLogger("AirPlus/Via");

    /** The protocol number this stack translates to. */
    public static final int TARGET_PROTOCOL = 340;

    private static final AttributeKey<Boolean> LEGACY_KEY = AttributeKey.valueOf("airplus_legacy_via");

    private static final String ENTRY_CLASS = "net.airplus.legacyvia.LegacyViaEntry";
    private static final String RESOURCE_LEGACY = "airplus/legacyvia/legacy-via.dat";
    private static final String RESOURCE_VIA = "airplus/legacyvia/ViaVersion-4.9.4.dat";
    private static final String RESOURCE_BACKWARDS = "airplus/legacyvia/ViaBackwards-4.9.3.dat";
    private static final String RESOURCE_REWIND = "airplus/legacyvia/ViaRewind-3.0.7.dat";
    private static final String RESOURCE_YAML = "airplus/legacyvia/ViaSnakeYaml-1.30.dat";

    private static final CountDownLatch DONE = new CountDownLatch(1);
    private static volatile boolean started;
    private static volatile boolean ready;
    private static volatile String problem;

    private static Method initMethod;
    private static Method attachMethod;
    private static Method reorderMethod;

    /** Starts loading the legacy stack in the background; does nothing the second time. */
    public static synchronized void start(final File configFolder) {
        if (started) {
            return;
        }
        started = true;
        Thread thread = new Thread(() -> load(configFolder), "AirPlus-ViaLegacy-Init");
        thread.setDaemon(true);
        thread.start();
    }

    private static void load(File configFolder) {
        long startedAt = System.currentTimeMillis();
        try {
            File libDir = new File(configFolder, "jars");
            if (!libDir.isDirectory() && !libDir.mkdirs()) {
                throw new IllegalStateException("Cannot create " + libDir);
            }
            File legacyJar = extract(RESOURCE_LEGACY, new File(libDir, "legacy-via.jar"));
            File viaJar = extract(RESOURCE_VIA, new File(libDir, "ViaVersion-4.9.4-SNAPSHOT.jar"));
            File backwardsJar = extract(RESOURCE_BACKWARDS, new File(libDir, "ViaBackwards-4.9.3-SNAPSHOT.jar"));
            File rewindJar = extract(RESOURCE_REWIND, new File(libDir, "ViaRewind-3.0.7-SNAPSHOT.jar"));
            File yamlJar = extract(RESOURCE_YAML, new File(libDir, "ViaSnakeYaml-1.30.jar"));

            URL[] urls = new URL[]{
                    legacyJar.toURI().toURL(),
                    viaJar.toURI().toURL(),
                    backwardsJar.toURI().toURL(),
                    rewindJar.toURI().toURL(),
                    yamlJar.toURI().toURL()
            };
            ClassLoader loader = new IsolatingClassLoader(urls, LegacyVia.class.getClassLoader());
            Class<?> entry = Class.forName(ENTRY_CLASS, true, loader);
            initMethod = entry.getMethod("init", File.class);
            attachMethod = entry.getMethod("attach", Channel.class);
            reorderMethod = entry.getMethod("reorderCompression", Channel.class);
            Object ok = initMethod.invoke(null, configFolder);
            if (!Boolean.TRUE.equals(ok)) {
                throw new IllegalStateException("Legacy Via did not initialize");
            }
            ready = true;
            LOGGER.info("Legacy Via (1.12.2) ready in {} ms", System.currentTimeMillis() - startedAt);
        } catch (Throwable t) {
            problem = "旧版 Via 加载失败：" + t;
            LOGGER.error("Legacy Via (1.12.2) failed to load; 1.12.2 will fall back to the current Via stack", t);
        } finally {
            DONE.countDown();
        }
    }

    private static File extract(String resource, File target) throws Exception {
        ClassLoader loader = LegacyVia.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled resource " + resource);
            }
            try (OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
        }
        return target;
    }

    /** True once the legacy stack is initialized. */
    public static boolean ready() {
        return ready;
    }

    public static String problem() {
        return problem;
    }

    /** Waits for loading to finish; true when it is ready. */
    public static boolean await(long millis) {
        if (!started) {
            return false;
        }
        try {
            DONE.await(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ready;
    }

    /** True when this connection's pipeline belongs to the legacy stack. */
    public static boolean isLegacyChannel(Channel channel) {
        if (channel == null) {
            return false;
        }
        Boolean value = channel.attr(LEGACY_KEY).get();
        return value != null && value;
    }

    /** Attaches the legacy Via pipeline to this connection, marking it as legacy. */
    static boolean attach(Channel channel) {
        if (!ready || channel == null) {
            return false;
        }
        try {
            attachMethod.invoke(null, channel);
            channel.attr(LEGACY_KEY).set(Boolean.TRUE);
            return true;
        } catch (Throwable t) {
            LOGGER.error("Could not attach the legacy Via pipeline to 1.12.2", t);
            return false;
        }
    }

    /** Reorders the legacy Via handlers after compression is enabled; false when not a legacy channel. */
    static boolean afterCompression(Channel channel) {
        if (!isLegacyChannel(channel) || !ready) {
            return false;
        }
        try {
            reorderMethod.invoke(null, channel);
            return true;
        } catch (Throwable t) {
            LOGGER.error("Could not reorder the legacy Via pipeline after compression", t);
            return false;
        }
    }

    /** The target version of the connection in play, when that connection uses the legacy stack. */
    public static ProtocolVersion currentTarget() {
        try {
            return isLegacyChannel(currentChannel()) ? ProtocolVersion.v1_12_2 : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Channel currentChannel() {
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            NetHandlerPlayClient handler = minecraft == null ? null : minecraft.getNetHandler();
            if (handler == null) {
                return null;
            }
            NetworkManager manager = handler.getNetworkManager();
            return manager == null ? null : manager.channel();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Child-first loader for the legacy Via classes/resources; everything else (Netty, Log4j,
     * the client, the current Via stack) comes from the parent. Without this the legacy classes
     * would collide with the current ViaVersion 5 classes and the old ViaLoadingBase shims.
     */
    private static final class IsolatingClassLoader extends URLClassLoader {
        IsolatingClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        private static boolean childFirst(String name) {
            return name.startsWith("com.viaversion.")
                    || name.startsWith("net.airplus.viaversion.")
                    || name.startsWith("net.airplus.legacyvia.");
        }

        private static boolean viaResource(String name) {
            return name.startsWith("com/viaversion/")
                    || name.startsWith("assets/viaversion/")
                    || name.startsWith("assets/viabackwards/")
                    || name.startsWith("assets/viarewind/")
                    || name.startsWith("net/airplus/viaversion/")
                    || name.startsWith("net/airplus/legacyvia/");
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> result = findLoadedClass(name);
                if (result == null) {
                    if (childFirst(name)) {
                        try {
                            result = findClass(name);
                        } catch (ClassNotFoundException ignored) {
                            // Fall back to the parent.
                        }
                    }
                    if (result == null) {
                        result = super.loadClass(name, resolve);
                    }
                }
                if (resolve) {
                    resolveClass(result);
                }
                return result;
            }
        }

        @Override
        public URL getResource(String name) {
            if (viaResource(name)) {
                URL url = findResource(name);
                if (url != null) {
                    return url;
                }
            }
            return super.getResource(name);
        }

        @Override
        public java.util.Enumeration<URL> getResources(String name) throws java.io.IOException {
            if (viaResource(name)) {
                java.util.List<URL> own = new java.util.ArrayList<>();
                java.util.Enumeration<URL> found = findResources(name);
                while (found.hasMoreElements()) {
                    own.add(found.nextElement());
                }
                if (!own.isEmpty()) {
                    return java.util.Collections.enumeration(own);
                }
            }
            return super.getResources(name);
        }
    }
}
