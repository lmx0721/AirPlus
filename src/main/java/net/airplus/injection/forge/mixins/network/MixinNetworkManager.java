/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.network;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import net.airplus.event.EventManager;
import net.airplus.event.EventState;
import net.airplus.event.PacketEvent;
import net.airplus.utils.client.PPSCounter;
import net.airplus.utils.client.ServerPacketManager;
import net.airplus.via.ViaHooks;
import net.minecraft.network.NettyEncryptingEncoder;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.util.CryptManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.crypto.SecretKey;

@Mixin(NetworkManager.class)
public abstract class MixinNetworkManager {

    @Shadow
    private Channel channel;

    @Shadow
    private boolean isEncrypted;

    /**
     * Cross-version: ties the version chosen for this connection (carried on the calling thread)
     * to the new NetworkManager before its channel is initialized on the Netty thread.
     */
    @ModifyVariable(method = "createNetworkManagerAndConnect", at = @At("STORE"), ordinal = 0)
    private static NetworkManager airplus$bindViaTarget(NetworkManager manager) {
        return ViaHooks.bind(manager);
    }

    /** Cross-version: compression handlers go in after ViaVersion's, which must sit inside them. */
    // MCP 1.8.9 的映射名就是拼写错误的 "setCompressionTreshold"（少一个 h）
    @Inject(method = "setCompressionTreshold", at = @At("RETURN"))
    private void airplus$reorderVia(int threshold, CallbackInfo callback) {
        if (this.channel != null) {
            ViaHooks.afterCompression(this.channel);
        }
    }

    /**
     * Cross-version, 1.6.4 and older: no length prefix on the wire and decryption only once the
     * server asks for it, so encryption is wired up differently (see ViaClient).
     */
    @Inject(method = "enableEncryption", at = @At("HEAD"), cancellable = true)
    private void airplus$legacyEncryption(SecretKey key, CallbackInfo callback) {
        if (this.channel == null || !ViaHooks.legacyEncryption(this.channel)) {
            return;
        }
        callback.cancel();
        this.isEncrypted = true;
        ViaHooks.enableLegacyEncryption(this.channel, CryptManager.createNetCipherInstance(2, key),
                new NettyEncryptingEncoder(CryptManager.createNetCipherInstance(1, key)));
    }

    @Inject(method = "channelRead0", at = @At("HEAD"), cancellable = true)
    private void read(ChannelHandlerContext context, Packet<?> packet, CallbackInfo callback) {
        final PacketEvent event = new PacketEvent(packet, EventState.RECEIVE);
        EventManager.INSTANCE.call(event);

        if (event.isCancelled()) {
            callback.cancel();
            return;
        }

        if (ServerPacketManager.INSTANCE.onPacket(packet)) {
            callback.cancel();
            return;
        }

        PPSCounter.INSTANCE.registerType(PPSCounter.PacketType.RECEIVED);
    }

    @Inject(method = "sendPacket(Lnet/minecraft/network/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void send(Packet<?> packet, CallbackInfo callback) {
        final PacketEvent event = new PacketEvent(packet, EventState.SEND);
        EventManager.INSTANCE.call(event);

        if (event.isCancelled()) {
            callback.cancel();
            return;
        }

        PPSCounter.INSTANCE.registerType(PPSCounter.PacketType.SEND);
    }
}
