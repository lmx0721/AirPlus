package net.airplus.features.module.modules.combat

import net.airplus.event.*
import net.airplus.event.handler
import net.airplus.features.module.modules.player.Gapple
import net.airplus.features.module.modules.movement.NoSlow
import net.airplus.utils.attack.CPSCounter
import net.airplus.utils.attack.CooldownHelper
import net.airplus.utils.attack.EntityUtils.isSelected
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.client.PacketUtils.sendPacket
import net.airplus.utils.client.ServerPacketManager
import net.airplus.utils.client.chat
import net.airplus.utils.client.realMotionX
import net.airplus.utils.client.realMotionY
import net.airplus.utils.client.realMotionZ
import net.airplus.utils.extensions.eyes
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.ssng.SSNGClientRayTrace
import net.airplus.utils.ssng.SSNGRotationHelper
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.entity.Entity
import net.minecraft.entity.EntityLivingBase
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.Items
import net.minecraft.network.play.client.C02PacketUseEntity
import net.minecraft.network.play.client.C07PacketPlayerDigging
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement
import net.minecraft.network.play.client.C0APacketAnimation
import net.minecraft.network.play.server.S08PacketPlayerPosLook
import net.minecraft.network.play.server.S12PacketEntityVelocity
import net.minecraft.util.AxisAlignedBB
import net.minecraft.util.Vec3
import java.awt.Color
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Ported from SouthsideNextGen Velocity. Registered as Velocity mode "SSNG".
 */
object VelocitySSNG : Listenable, MinecraftInstance {

    private const val MODE = "SSNG"

    private var gotKB = false
    private var jump = false
    private var coolDownTicks = 0
    private var attack = 0
    private var target: EntityLivingBase? = null
    private var motion: Vec3? = null
    private var kbPacket: S12PacketEntityVelocity? = null
    private var aimSkipTicks = 0
    private var progressActive = false
    private var progressTicks = 0

    private fun active(): Boolean = Velocity.state && Velocity.mode == MODE

    fun onEnabled() {
        progressActive = false
        progressTicks = 0
    }

    fun onDisabled() {
        reset()
        progressActive = false
        progressTicks = 0
    }

    private fun reset() {
        if (gotKB) {
            target = null
            if (!NoSlow.state) {
                ServerPacketManager.reset(false)
            }
            gotKB = false
            attack = 0
            jump = false
            kbPacket = null
            aimSkipTicks = 0
            progressActive = false
            progressTicks = 0
        }
    }

    private val onPacket = handler<PacketEvent>(priority = 0) { event ->
        if (!active()) {
            if (gotKB) reset()
            return@handler
        }

        val packet = event.packet
        val player = mc.thePlayer ?: return@handler

        if (event.eventType == EventState.SEND) {
            if (!event.isCancelled && Velocity.ssngFireballCooldown) {
                val fireCharge = player.heldItem?.item == Items.fire_charge
                    || net.airplus.utils.ssng.SSNGItemUtils.offHandStack(player)?.item == Items.fire_charge
                if (fireCharge && (packet is C08PacketPlayerBlockPlacement || packet is C07PacketPlayerDigging)) {
                    coolDownTicks = 10
                }
            }
            return@handler
        }

        if (event.eventType != EventState.RECEIVE || event.isCancelled) return@handler

        if (packet is S12PacketEntityVelocity && packet.entityID == player.entityId
            && coolDownTicks <= 0 && shouldReduce(packet) && !NoSlow.state
        ) {
            gotKB = true
            kbPacket = packet
            motion = Vec3(packet.realMotionX, packet.realMotionY, packet.realMotionZ)
            if (!ServerPacketManager.deSyncing) {
                ServerPacketManager.setup()
            }
        }

        if (packet is S08PacketPlayerPosLook && gotKB) {
            if (Velocity.ssngDebug) {
                chat("§cFlag Detected")
            }
            coolDownTicks = 2
        }
    }

    private fun shouldReduce(packet: S12PacketEntityVelocity): Boolean {
        if (!KillAura.state || Gapple.state && Gapple.isEating) return false
        val horizontal = sqrt(packet.realMotionX * packet.realMotionX + packet.realMotionZ * packet.realMotionZ)
        return horizontal >= Velocity.ssngTargetMotion
    }

    private val onRotation = handler<RotationUpdateEvent>(priority = -100) {
        if (!active()) {
            if (gotKB) reset()
            return@handler
        }

        val player = mc.thePlayer
        if (player == null) {
            reset()
            return@handler
        }

        if (coolDownTicks > 0) {
            coolDownTicks--
            reset()
            return@handler
        }

        if (gotKB) {
            if (ServerPacketManager.deSyncing) {
                if (Velocity.ssngDebugHud) {
                    progressActive = true
                    progressTicks = ServerPacketManager.deSyncTick
                }

                if (ServerPacketManager.deSyncTick >= 40) {
                    if (Velocity.ssngDebug) {
                        chat("§cTime Out!")
                    }
                    reset()
                }

                if (KillAura.target == null) {
                    reset()
                    if (Velocity.ssngDebug) {
                        chat("§cReset, reason: aura no target.")
                    }
                    return@handler
                }

                if ((ready() || (Velocity.ssngMultiTargetFix && KillAura.targets.size > 1)) && checkAsyncTargets()) {
                    val tick = ServerPacketManager.deSyncTick
                    if (Velocity.ssngTestMode) {
                        ServerPacketManager.releaseUntil({ false }, false)
                    } else {
                        ServerPacketManager.reset(false)
                    }

                    gotKB = false
                    kbPacket = null
                    progressActive = false
                    val strength = sqrt(player.motionX * player.motionX + player.motionZ * player.motionZ)
                    attack = calcAttacks(strength) + 1
                    if (Velocity.ssngDebug) {
                        chat("§bSync, ticks used: $tick calculated attacks: $attack.")
                    }
                }
            } else {
                reset()
                if (Velocity.ssngDebug) {
                    chat("§cReset, reason: not desyncing.")
                }
            }
        }

        if (gotKB && attack > 0) {
            mc.gameSettings.keyBindSprint.pressed = true
        }
    }

    private val onInput = handler<RotationUpdateEvent>(priority = -120) {
        if (!active()) return@handler
        if (coolDownTicks > 0) return@handler

        val player = mc.thePlayer ?: return@handler

        if (gotKB
            && ServerPacketManager.deSyncing
            && ready()
            && KillAura.target != null
            && KillAura.target?.let { inRaycast(it) } == true
            && KillAura.target?.let { minDistance(eyes(), it.entityBoundingBox) <= Velocity.ssngReleaseDistance } == true
        ) {
            val tick = ServerPacketManager.deSyncTick
            val packetToKeep = kbPacket
            if (Velocity.ssngTestMode) {
                ServerPacketManager.releaseUntil({ packet -> packet === packetToKeep }, false)
            } else {
                ServerPacketManager.reset(false)
            }

            gotKB = false
            kbPacket = null
            progressActive = false
            val strength = sqrt(player.motionX * player.motionX + player.motionZ * player.motionZ)
            attack = calcAttacks(strength) + 1
            if (Velocity.ssngDebug) {
                chat("§bSync, ticks used: $tick calculated attacks: $attack.")
            }
        }

        if (attack > 0) {
            val aimTarget = target ?: findTarget()
            target = aimTarget

            if (aimTarget == null || !serverAimValid(aimTarget)) {
                if (++aimSkipTicks > 5) {
                    aimSkipTicks = 0
                    attack--
                }
                return@handler
            }

            aimSkipTicks = 0
            attack--
            if (Velocity.ssngModernCombat) {
                runReduceModern()
            } else {
                runReduce(1)
                jump = true
            }
        }
    }

    private val onMove = handler<MovementInputEvent> { event ->
        if (!active()) return@handler
        val player = mc.thePlayer ?: return@handler

        if (mc.currentScreen == null && (gotKB && ServerPacketManager.deSyncing || attack > 0)) {
            event.originalInput.moveForward = 1f
            event.originalInput.moveStrafe = 0f
            mc.gameSettings.keyBindSprint.pressed = true
        }

        if (attack > 0) {
            jump = false
            event.originalInput.jump = false
        }
    }

    private val onRender2D = handler<Render2DEvent> {
        if (!active()) return@handler
        if (!Velocity.ssngDebugHud || !gotKB || !ServerPacketManager.deSyncing || !progressActive) return@handler

        val sr = ScaledResolution(mc)
        val width = 120f
        val height = 8f
        val x = sr.scaledWidth / 2f - width / 2f
        val y = sr.scaledHeight - 80f
        val progress = (progressTicks / 40f).coerceIn(0f, 1f)

        net.airplus.utils.render.RenderUtils.drawRect(x, y, x + width, y + height, Color(0, 0, 0, 120))
        net.airplus.utils.render.RenderUtils.drawRect(x, y, x + width * progress, y + height, Color(80, 160, 255, 200))
        mc.fontRendererObj.drawStringWithShadow("KB Delay", x, y - 12f, -1)
    }

    private fun eyes(): Vec3 = mc.thePlayer?.eyes ?: Vec3(0.0, 0.0, 0.0)

    private fun inRaycast(entity: EntityLivingBase): Boolean {
        val rotation = RotationUtils.currentRotation ?: RotationUtils.serverRotation
        val range = max(3.0, Velocity.ssngReleaseDistance + 1.0)
        return SSNGClientRayTrace.didHitEntity(rotation.yaw, rotation.pitch, range, entity)
    }

    private fun findTarget(): EntityLivingBase? {
        val auraTarget = KillAura.target ?: return null
        return if (inRaycast(auraTarget)) auraTarget else null
    }

    private fun serverAimValid(entity: EntityLivingBase): Boolean {
        val rotation = RotationUtils.currentRotation ?: RotationUtils.serverRotation
        val range = max(3.0, Velocity.ssngReleaseDistance + 1.0)
        return SSNGClientRayTrace.didHitEntity(rotation.yaw, rotation.pitch, range, entity)
    }

    private fun minDistance(eye: Vec3, box: AxisAlignedBB?): Double {
        if (box == null) return Double.MAX_VALUE
        val x = eye.xCoord.coerceIn(box.minX, box.maxX)
        val y = eye.yCoord.coerceIn(box.minY, box.maxY)
        val z = eye.zCoord.coerceIn(box.minZ, box.maxZ)
        return eye.distanceTo(Vec3(x, y, z))
    }

    private fun checkAsyncTargets(): Boolean {
        val aura = KillAura.target ?: return false
        val player = mc.thePlayer ?: return false
        val eye = player.eyes
        val world = mc.theWorld ?: return false

        for (entity in world.loadedEntityList) {
            if (entity is EntityPlayer && entity !== player && isSelected(entity, true)) {
                val box = entity.entityBoundingBox
                val x = eye.xCoord.coerceIn(box.minX, box.maxX)
                val y = eye.yCoord.coerceIn(box.minY, box.maxY)
                val z = eye.zCoord.coerceIn(box.minZ, box.maxZ)
                val nearest = Vec3(x, y, z)
                if (eye.distanceTo(nearest) <= Velocity.ssngReleaseDistance) {
                    val rotTo = SSNGRotationHelper.calculate(eye, nearest)
                    if (SSNGClientRayTrace.overBox(rotTo.yaw, rotTo.pitch, 3.0, box)) {
                        KillAura.targets.add(entity)
                        KillAura.target = entity
                        RotationUtils.setTargetRotation(rotTo, Velocity.ssngRotationOptions, 2)
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun ready(): Boolean {
        val player = mc.thePlayer ?: return false
        if (player.isUsingItem) return false
        if (!player.isSprinting) return false
        return player.onGround || !Velocity.ssngDelayTillGround
    }

    private fun runReduce(times: Int) {
        val player = mc.thePlayer ?: return

        if (attack == 0 && Velocity.ssngTestMode && !gotKB) {
            if (Velocity.ssngDebug) {
                chat("§bHit complete.")
            }
            ServerPacketManager.reset(false)
        }

        if (times <= 0) {
            target = null
        } else {
            if (target == null) {
                target = findTarget()
            }

            if (target != null) {
                val victim = target!!
                if (player.isSprinting) {
                    sendPacket(C02PacketUseEntity(victim, C02PacketUseEntity.Action.ATTACK))
                    player.motionX *= 0.6
                    player.motionZ *= 0.6
                    player.swingItem()
                    CPSCounter.registerClick(CPSCounter.MouseButton.LEFT)
                    CooldownHelper.resetLastAttackedTicks()
                    if (Velocity.ssngDebug) {
                        chat("§bReduce.")
                    }
                } else {
                    chat("§cnot sprinting.")
                }
                target = null
            } else {
                val auraTarget = KillAura.target
                val dist = if (auraTarget == null) -1.0 else minDistance(eyes(), auraTarget.entityBoundingBox)
                chat("§ctarget is null. dist: $dist")
            }
        }
    }

    private fun runReduceModern() {
        val player = mc.thePlayer ?: return
        if (target == null) {
            target = findTarget()
        }

        val victim = target ?: return

        if (CooldownHelper.getAttackCooldownProgress() < 1.0) {
            attack = 1
        } else {
            sendPacket(C02PacketUseEntity(victim, C02PacketUseEntity.Action.ATTACK))
            sendPacket(C0APacketAnimation())
            player.motionX *= 0.6
            player.motionZ *= 0.6
            CPSCounter.registerClick(CPSCounter.MouseButton.LEFT)
            CooldownHelper.resetLastAttackedTicks()
            if (Velocity.ssngDebug) {
                chat("§b1.9+ Reduced!")
            }
            target = null
        }
    }

    private fun calcAttacks(strengthIn: Double): Int {
        var strength = strengthIn
        if (strength < Velocity.ssngTargetMotion) return -1
        for (i in 0 until 8) {
            strength *= 0.6
            if (strength < Velocity.ssngTargetMotion) return i
        }
        return 8
    }
}
