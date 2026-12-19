/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.inventory

import net.airplus.event.EventState
import net.airplus.event.Listenable
import net.airplus.event.PacketEvent
import net.airplus.event.WorldEvent
import net.airplus.event.handler
import net.airplus.utils.client.MinecraftInstance
import net.minecraft.network.play.client.C09PacketHeldItemChange
import net.minecraft.network.play.server.S09PacketHeldItemChange

/**
 * 跟踪服务端视角下的手持快捷栏槽位：
 * - 客户端发出的 C09（含静默发包 triggerEvent = false 的路径）会更新该槽位；
 * - 服务端下发的 S09 会强制覆盖该槽位；
 * - 切换世界时重新与客户端当前槽位同步。
 */
object ServerHotbar : Listenable, MinecraftInstance {

    private var trackedSlot = 0
    private var hasTracked = false
    private var lastClientSlot = -1

    fun onHeldItemChange(slot: Int) {
        if (slot in 0..8) {
            trackedSlot = slot
            hasTracked = true
        }
    }

    val currentSlot: Int
        get() {
            val player = mc.thePlayer ?: return 0
            val clientSlot = player.inventory.currentItem.coerceIn(0, 8)
            if (!hasTracked) {
                trackedSlot = clientSlot
                lastClientSlot = clientSlot
                hasTracked = true
            } else if (clientSlot != lastClientSlot) {
                // 玩家手动切快捷栏：原版要等下一 tick 的 updateController 才发 C09，
                // 这期间服务端槽位必然跟随客户端，立即同步避免 ServerHand 闪一帧
                lastClientSlot = clientSlot
                if (SilentHotbar.hotbarState == null) trackedSlot = clientSlot
            }
            return trackedSlot.coerceIn(0, 8)
        }

    override fun handleEvents() = mc.thePlayer != null && mc.theWorld != null

    val onPacket = handler<PacketEvent> { event ->
        when (val packet = event.packet) {
            is C09PacketHeldItemChange ->
                if (event.eventType == EventState.SEND) onHeldItemChange(packet.slotId)

            is S09PacketHeldItemChange ->
                if (event.eventType == EventState.RECEIVE) onHeldItemChange(packet.heldItemHotbarIndex)
        }
    }

    val onWorld = handler<WorldEvent> {
        hasTracked = false
        lastClientSlot = -1
    }
}
