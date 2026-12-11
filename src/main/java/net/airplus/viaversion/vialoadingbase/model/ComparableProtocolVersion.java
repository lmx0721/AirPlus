/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.viaversion.vialoadingbase.model;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;

/**
 * Compatibility shim over the new Via stack: a version plus its index in the selectable list,
 * with the comparison helpers the rest of the client already uses.
 */
public class ComparableProtocolVersion {
    private final ProtocolVersion version;
    private final int index;

    public ComparableProtocolVersion(final ProtocolVersion version, final int index) {
        this.version = version;
        this.index = index;
    }

    public ProtocolVersion getProtocolVersion() {
        return version;
    }

    public int getVersion() {
        return version.getVersion();
    }

    public String getName() {
        return version.getName();
    }

    public int getIndex() {
        return index;
    }

    public boolean isNewerThan(final ProtocolVersion other) {
        return other != null && version.getVersion() > other.getVersion();
    }

    public boolean isNewerThanOrEqualTo(final ProtocolVersion other) {
        return other != null && version.getVersion() >= other.getVersion();
    }

    public boolean isOlderThan(final ProtocolVersion other) {
        return other != null && version.getVersion() < other.getVersion();
    }

    public boolean isOlderThanOrEqualTo(final ProtocolVersion other) {
        return other != null && version.getVersion() <= other.getVersion();
    }

    public boolean isEqualTo(final ProtocolVersion other) {
        return other != null && version.getVersion() == other.getVersion();
    }

    @Override
    public String toString() {
        return getName();
    }
}
