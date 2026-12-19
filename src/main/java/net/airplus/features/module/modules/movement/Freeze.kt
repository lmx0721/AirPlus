/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.movement

import net.airplus.event.EventState
import net.airplus.event.PacketEvent
import net.airplus.event.TickEndEvent
import net.airplus.event.UpdateEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.utils.client.PacketUtils.sendPacket
import net.airplus.utils.extras.StuckUtils
import net.minecraft.init.Items
import net.minecraft.network.play.client.C03PacketPlayer
import net.minecraft.network.play.client.C03PacketPlayer.C04PacketPlayerPosition
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement
import net.minecraft.network.play.server.S08PacketPlayerPosLook

object Freeze : Module("Freeze", Category.MOVEMENT) {
    val isStuck by boolean("Stuck", true)
    private val waterPearlUnfreeze by boolean("WaterPearlUnfreeze", true)

    private var motionX = 0.0
    private var motionY = 0.0
    private var motionZ = 0.0
    private var x = 0.0
    private var y = 0.0
    private var z = 0.0

    // 使用水桶/珍珠时临时解冻的剩余 tick 数（TickEndEvent 扣减，2 代表下一次玩家 tick 完整解冻）
    private var unfreezeTicks = 0
    private var stuckSuspended = false

    private val isUnfrozen: Boolean
        get() = unfreezeTicks > 0

    override fun onEnable() {
        unfreezeTicks = 0
        stuckSuspended = false
        if (isStuck) {
            StuckUtils.stuck()
        } else {
            mc.thePlayer ?: return

            x = mc.thePlayer.posX
            y = mc.thePlayer.posY
            z = mc.thePlayer.posZ
            motionX = mc.thePlayer.motionX
            motionY = mc.thePlayer.motionY
            motionZ = mc.thePlayer.motionZ
        }
    }

    val onUpdate = handler<UpdateEvent> {
        if (!isStuck && !isUnfrozen) {
            mc.thePlayer.motionX = 0.0
            mc.thePlayer.motionY = 0.0
            mc.thePlayer.motionZ = 0.0
            mc.thePlayer.setPositionAndRotation(x, y, z, mc.thePlayer.rotationYaw, mc.thePlayer.rotationPitch)
        }
    }

    private fun isWaterBucketOrPearl(packet: C08PacketPlayerBlockPlacement): Boolean {
        val stack = packet.stack ?: mc.thePlayer?.heldItem ?: return false
        return stack.item === Items.water_bucket || stack.item === Items.ender_pearl
    }

    val onPacket = handler<PacketEvent> { event ->
        val packet = event.packet

        if (event.eventType == EventState.SEND &&
            waterPearlUnfreeze &&
            packet is C08PacketPlayerBlockPlacement &&
            isWaterBucketOrPearl(packet)
        ) {
            unfreezeTicks = 2
            if (isStuck && !stuckSuspended) {
                stuckSuspended = true
                StuckUtils.stopStuck()
            }

            // 在该使用物品包发出前先补一个当前位置包，保证服务端收到这次"解冻 tick"的移动更新
            val player = mc.thePlayer
            if (player != null) {
                sendPacket(
                    C04PacketPlayerPosition(player.posX, player.posY, player.posZ, player.onGround),
                    triggerEvent = false
                )
            }
        }

        if (!isStuck) {
            if (packet is C03PacketPlayer && !isUnfrozen) {
                event.cancelEvent()
            }
            if (packet is S08PacketPlayerPosLook) {
                x = packet.x
                y = packet.y
                z = packet.z
                motionX = 0.0
                motionY = 0.0
                motionZ = 0.0
            }
        }
    }

    val onTickEnd = handler<TickEndEvent> {
        if (unfreezeTicks > 0 && --unfreezeTicks == 0 && stuckSuspended) {
            stuckSuspended = false
            StuckUtils.stuck()
        }
    }

    override fun onDisable() {
        unfreezeTicks = 0
        stuckSuspended = false
        if (isStuck) {
            StuckUtils.stopStuck()
        } else {
            mc.thePlayer.motionX = motionX
            mc.thePlayer.motionY = motionY
            mc.thePlayer.motionZ = motionZ
            mc.thePlayer.setPositionAndRotation(x, y, z, mc.thePlayer.rotationYaw, mc.thePlayer.rotationPitch)
        }
    }
}
