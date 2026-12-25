package net.airplus.utils.client

import net.airplus.event.EventManager
import net.airplus.event.EventState
import net.airplus.event.GameTickEvent
import net.airplus.event.Listenable
import net.airplus.event.PacketEvent
import net.airplus.event.TickEndEvent
import net.airplus.event.WorldEvent
import net.airplus.event.handler
import net.airplus.utils.ssng.SSNGMovementUtils
import net.minecraft.network.play.INetHandlerPlayClient
import net.minecraft.network.Packet
import net.minecraft.network.play.server.*
import java.util.concurrent.LinkedBlockingQueue

/**
 * Ported from SouthsideNextGen ServerPacketManager.
 * Buffers delayable incoming packets while de-syncing and releases them on demand.
 */
object ServerPacketManager : Listenable, MinecraftInstance {

    private val KEEP_ALIVE = Any()
    private val EMPTY = Any()

    @Volatile
    var deSyncing = false

    @Volatile
    var releasing = false

    val packets = LinkedBlockingQueue<Any>()

    @Volatile
    var deSyncTick = 0

    private val onTick = handler<GameTickEvent> {
        if (deSyncing) {
            deSyncTick++
        }
    }

    private val onPostTick = handler<TickEndEvent>(priority = 127) {
        if (deSyncing) {
            packets.add(KEEP_ALIVE)
        }
    }

    private val onWorld = handler<WorldEvent> {
        stop()
    }

    fun setup() {
        if (!deSyncing) {
            deSyncing = true
        }
    }

    fun onPacket(packet: Packet<*>): Boolean {
        if (mc.currentScreen?.javaClass?.simpleName == "GuiConnecting") {
            stop()
            return false
        }

        synchronized(packets) {
            if (deSyncing) {
                if (canDelay(packet)) {
                    packets.add(packet)
                    return true
                }
            }
        }

        return false
    }

    private fun canDelay(packet: Packet<*>): Boolean {
        val player = mc.thePlayer

        if (packet is S02PacketChat) return false
        if (packet is S3DPacketDisplayScoreboard) return false
        if (packet is S04PacketEntityEquipment) return false
        if (packet is S45PacketTitle) return false
        if (packet is S13PacketDestroyEntities) return false
        if (packet is S06PacketUpdateHealth) return false
        if (packet is S3BPacketScoreboardObjective) return false
        if (packet is S3CPacketUpdateScore) return false
        if (packet is S29PacketSoundEffect) return false
        if (packet is S19PacketEntityHeadLook) return false
        if (packet is S14PacketEntity || packet is S18PacketEntityTeleport) return false
        if (packet is S1CPacketEntityMetadata && (player == null || packet.entityId != player.entityId)) return false
        if (packet is S00PacketKeepAlive) return false
        if (packet is S19PacketEntityStatus && packet.opCode == 2.toByte()) return false
        if (packet is S12PacketEntityVelocity && (player == null || packet.entityID != player.entityId)) return false
        if (packet is S08PacketPlayerPosLook) return false

        return true
    }

    /** Polls one packet or marker. Runs queued Runnables inline. */
    private fun next(): Any {
        synchronized(packets) {
            while (true) {
                val obj = packets.poll() ?: return EMPTY
                if (obj === KEEP_ALIVE) return KEEP_ALIVE
                if (obj is Runnable) {
                    obj.run()
                    continue
                }
                return obj
            }
        }
    }

    fun reset() = reset(true)

    fun reset(event: Boolean) {
        releasing = true

        try {
            if (mc.netHandler == null) {
                stop()
                return
            }

            while (true) {
                val obj = next()

                if (obj === EMPTY) {
                    deSyncing = false
                    deSyncTick = 0
                    break
                }

                if (obj === KEEP_ALIVE) continue

                val packet = obj as Packet<*>

                if (event) {
                    val packetEvent = PacketEvent(packet, EventState.RECEIVE)
                    EventManager.call(packetEvent)
                    if (packetEvent.isCancelled) continue
                }

                SSNGMovementUtils.onPacketRec(packet)
                process(packet)
            }
        } catch (_: Exception) {
        }

        releasing = false
    }

    fun releaseTick(event: Boolean) {
        if (mc.netHandler == null) {
            stop()
            return
        }

        releasing = true

        try {
            while (true) {
                val obj = next()

                if (obj === EMPTY) {
                    deSyncing = false
                    deSyncTick = 0
                    break
                }

                if (obj === KEEP_ALIVE) {
                    deSyncTick--
                    break
                }

                val packet = obj as Packet<*>

                if (event) {
                    val packetEvent = PacketEvent(packet, EventState.RECEIVE)
                    EventManager.call(packetEvent)
                    if (packetEvent.isCancelled) continue
                }

                SSNGMovementUtils.onPacketRec(packet)
                process(packet)
            }
        } catch (_: Exception) {
        }

        releasing = false
    }

    fun releaseUntil(flag: (Packet<*>) -> Boolean, event: Boolean) {
        if (mc.netHandler == null) {
            stop()
            return
        }

        releasing = true
        var stopRelease = false

        try {
            while (true) {
                val obj = next()

                if (obj === EMPTY) {
                    deSyncTick = 0
                    break
                }

                if (obj === KEEP_ALIVE) {
                    deSyncTick--
                    if (stopRelease) {
                        break
                    }
                    continue
                }

                val packet = obj as Packet<*>

                if (event) {
                    val packetEvent = PacketEvent(packet, EventState.RECEIVE)
                    EventManager.call(packetEvent)
                    if (packetEvent.isCancelled) continue
                }

                SSNGMovementUtils.onPacketRec(packet)
                process(packet)

                if (flag(packet)) {
                    stopRelease = true
                }
            }
        } catch (_: Exception) {
        }

        releasing = false
    }

    fun filteredRelease(flag: (Packet<*>) -> Boolean, event: Boolean) {
        if (mc.netHandler == null) {
            stop()
            return
        }

        releasing = true

        try {
            while (true) {
                val obj = next()

                if (obj === EMPTY) {
                    deSyncing = false
                    deSyncTick = 0
                    break
                }

                if (obj === KEEP_ALIVE) {
                    deSyncTick--
                    continue
                }

                val packet = obj as Packet<*>

                if (!flag(packet)) {
                    if (event) {
                        val packetEvent = PacketEvent(packet, EventState.RECEIVE)
                        EventManager.call(packetEvent)
                        if (packetEvent.isCancelled) continue
                    }

                    SSNGMovementUtils.onPacketRec(packet)
                    process(packet)
                }
            }
        } catch (_: Exception) {
        }

        releasing = false
    }

    fun postTick() {
        if (deSyncing) {
            packets.add(KEEP_ALIVE)
        }
    }

    fun stop() {
        deSyncing = false
        deSyncTick = 0
        packets.clear()
    }

    private fun process(packet: Packet<*>) {
        try {
            applyPacket(packet)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun applyPacket(packet: Packet<*>) {
        (packet as Packet<INetHandlerPlayClient>).processPacket(mc.netHandler)
    }
}
