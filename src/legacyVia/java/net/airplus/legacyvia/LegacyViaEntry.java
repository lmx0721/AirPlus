package net.airplus.legacyvia;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.connection.UserConnectionImpl;
import com.viaversion.viaversion.protocol.ProtocolPipelineImpl;
import io.netty.channel.Channel;
import net.airplus.viaversion.vialoadingbase.ViaLoadingBase;
import net.airplus.viaversion.vialoadingbase.netty.VLBPipeline;
import net.airplus.viaversion.vialoadingbase.netty.event.CompressionReorderEvent;
import net.airplus.viaversion.viamcp.MCPVLBPipeline;

import java.io.File;

/**
 * Entry point of the legacy Via stack (ViaVersion 4.9.4 from commit 5dfeb558), loaded in an
 * isolated class loader next to the current Via stack. Only 1.12.2 is supported here.
 */
public final class LegacyViaEntry {
    /** Protocol number of 1.12.2. */
    public static final int TARGET_PROTOCOL = 340;

    private LegacyViaEntry() {
    }

    public static synchronized boolean init(File runDirectory) {
        if (ViaLoadingBase.getInstance() != null) {
            return true;
        }
        ViaLoadingBase.ViaLoadingBaseBuilder.create()
                .runDirectory(runDirectory)
                .nativeVersion(47)
                .build();
        ViaLoadingBase base = ViaLoadingBase.getInstance();
        if (base == null) {
            return false;
        }
        ProtocolVersion target = ProtocolVersion.getProtocol(TARGET_PROTOCOL);
        if (target == null) {
            return false;
        }
        base.reload(target);
        return true;
    }

    public static boolean ready() {
        return ViaLoadingBase.getInstance() != null;
    }

    public static void attach(Channel channel) {
        UserConnectionImpl user = new UserConnectionImpl(channel, true);
        new ProtocolPipelineImpl(user);
        channel.pipeline().addLast(new MCPVLBPipeline(user));
    }

    public static void reorderCompression(Channel channel) {
        channel.pipeline().fireUserEventTriggered(new CompressionReorderEvent());
    }

    public static boolean hasPipeline(Channel channel) {
        return channel.pipeline().get(VLBPipeline.VIA_DECODER_HANDLER_NAME) != null;
    }
}
