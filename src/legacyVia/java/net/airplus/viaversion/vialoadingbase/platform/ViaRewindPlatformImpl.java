/*
 * This file is part of ViaLoadingBase - https://github.com/FlorianMichael/ViaLoadingBase
 * Copyright (C) 2022-2023 FlorianMichael/EnZaXD and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.airplus.viaversion.vialoadingbase.platform;

import com.viaversion.viarewind.api.ViaRewindPlatform;
import net.airplus.viaversion.vialoadingbase.ViaLoadingBase;

import java.io.File;
import java.lang.reflect.Method;
import java.util.logging.Logger;

public class ViaRewindPlatformImpl implements ViaRewindPlatform {
    private final Method isSwordMethod;

    public ViaRewindPlatformImpl(final File directory) {
        // This jar is loaded in isolation and is not remapped, so Minecraft references must go
        // through the remapped main jar instead of being linked here (MCP names fail at runtime).
        this.isSwordMethod = resolveIsSword();
        this.init(new File(directory, "viarewind.yml"));
    }

    private static Method resolveIsSword() {
        try {
            return Class.forName("net.airplus.via.LegacyViaSupport").getMethod("isSword");
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public boolean isSword() {
        Method method = this.isSwordMethod;
        if (method == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(method.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public Logger getLogger() {
        return ViaLoadingBase.LOGGER;
    }
}
