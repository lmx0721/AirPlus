/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.viaversion.vialoadingbase;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import net.airplus.via.ViaClient;
import net.airplus.via.ViaSettings;
import net.airplus.via.ViaVersions;
import net.airplus.viaversion.vialoadingbase.model.ComparableProtocolVersion;

import java.util.Collections;
import java.util.List;

/**
 * Compatibility shim: the rest of the client asks for the current target version here.
 * The actual protocol work is done by the bundled Via stack (see {@link ViaClient}).
 */
public class ViaLoadingBase {

    private static final ViaLoadingBase INSTANCE = new ViaLoadingBase();

    public static ViaLoadingBase getInstance() {
        return INSTANCE;
    }

    /** Every version a 1.8 client can reach, newest first. Empty until ViaVersion has loaded. */
    public static List<ProtocolVersion> getProtocols() {
        return ViaVersions.selectable();
    }

    /**
     * The version the current connection is translated to; plain 1.8 (never null) when there is
     * no translated connection. Callers therefore never need to null-check, and a plain 1.8
     * comparison behaves exactly like the old native fallback.
     */
    public ComparableProtocolVersion getTargetVersion() {
        // 1.12.2 is handled by the legacy Via stack (see LegacyVia); ViaClient.currentTarget()
        // reports it on legacy connections, and the current Via stack everywhere else.
        ProtocolVersion target = ViaClient.currentTarget();
        if (target == null) {
            target = ViaVersions.nativeVersion();
        }
        return new ComparableProtocolVersion(target, indexOf(target));
    }

    /** The client's own protocol number (47 for 1.8.x). */
    public static int getNativeVersion() {
        return ViaVersions.nativeVersion().getVersion();
    }

    public static ComparableProtocolVersion fromProtocolVersion(final ProtocolVersion protocolVersion) {
        return protocolVersion == null ? null : new ComparableProtocolVersion(protocolVersion, indexOf(protocolVersion));
    }

    public static ComparableProtocolVersion fromProtocolId(final int protocolId) {
        for (ProtocolVersion version : ViaVersions.selectable()) {
            if (version.getVersion() == protocolId) {
                return new ComparableProtocolVersion(version, indexOf(version));
            }
        }
        return null;
    }

    /** A choice from the version slider: stored as the global Via setting and used on next connect. */
    public void reload(final ProtocolVersion protocolVersion) {
        if (protocolVersion == null) {
            return;
        }
        ViaSettings.setGlobal(protocolVersion.equals(ViaVersions.nativeVersion())
                ? ViaSettings.NATIVE
                : protocolVersion.getName());
    }

    private static int indexOf(final ProtocolVersion version) {
        if (version == null) {
            return 0;
        }
        List<ProtocolVersion> protocols = ViaVersions.selectable();
        if (protocols.isEmpty()) {
            return 0;
        }
        int index = protocols.indexOf(version);
        return index < 0 ? 0 : index;
    }

    /** Kept for source compatibility with the old builder-based call sites. */
    public static List<ProtocolVersion> protocolsOrEmpty() {
        return Collections.unmodifiableList(ViaVersions.selectable());
    }
}
