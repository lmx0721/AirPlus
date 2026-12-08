/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

import net.airplus.event.GameTickEvent
import net.airplus.event.Listenable
import net.airplus.event.TickEndEvent
import net.airplus.event.UpdateEvent
import net.airplus.event.handler
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.extensions.eyes
import net.airplus.utils.extensions.plus
import net.airplus.utils.extensions.rotation
import net.airplus.utils.extensions.times
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.rotation.vape.VapeRotationContext
import net.airplus.utils.timing.TimerUtils
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.init.Blocks
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing
import net.minecraft.util.MovingObjectPosition
import net.minecraft.util.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Vape LegitScaffoldMode 忠实移植：
 * 后退搭路时在方块边缘自动潜行（Eagle 式），带随机站起延迟，不托管旋转与放置。
 */
class LegitScaffoldMode : Listenable, MinecraftInstance, LegitScaffold.ModeLifecycle {

    override val parent: Listenable get() = LegitScaffold

    private var sneakDelayMs = 0L
    private var sneakKeyWasDown = false
    private val standDelayTimer = TimerUtils()
    private val edgeSneakTimer = TimerUtils()

    private val sneakKey get() = mc.gameSettings.keyBindSneak

    // ---- AimHelper：Vape PID 旋转管线 ----
    private val aimHelperContext = VapeRotationContext()
    private var aimHelperActive = false
    private var aimHelperTargetKey: String? = null

    // 使用客户端标准 RotationSettings（与 GodBridge 共享），ApplyServerSide 等全部可见可调
    private val aimHelperSettings get() = LegitScaffold.godBridgeRotationSettings

    override fun onEnable() {
        sneakDelayMs = LegitScaffold.sneakDelay.random().toLong()
    }

    override fun onDisable() {
        stopAimHelper()
    }

    /** 交还旋转：清空 Vape 状态并把目标改回真实视角（管线平滑回归）。 */
    private fun stopAimHelper() {
        if (!aimHelperActive) return
        aimHelperActive = false
        aimHelperTargetKey = null
        aimHelperContext.resetAll()
        aimHelperSettings.vapeContext = null
        aimHelperSettings.modeProvider = null
        mc.thePlayer?.let { RotationUtils.setTargetRotation(it.rotation, aimHelperSettings, 1) }
    }

    /**
     * AimHelper（Legit 模式）：
     * 探边（脚下中心格已悬空、身体仍踩在相邻方块上）时，自动瞄准身体旁支撑块上
     * 「外法线朝向移动方向」的那个侧面 —— 右键贴面放置正好补在移动方向前方。
     *
     * 做法：以脚下中心空气格的四个水平邻块为候选支撑块，目标面 = 朝向中心格的那一面
     * （外法线即移动方向）。瞄准点取该侧面中心，用 [RotationUtils.toRotation] 直接算
     * 旋转（避免手算 pitch 在对角移动时偏陡），再用真实射线校验命中面与外侧空气。
     * 旋转交给 Vape PID 引擎（AimSpeed 可调、GCD 对齐、静默旋转）。
     *
     * yaw 只允许 45° 的整数倍（直行 0/90/180/270°、斜行 45/135° 等），零容差：
     * 精确 yaw 先吸附到最近的 45° 倍数，再把 pitch 重算到「吸附后水平方向与候选侧面的
     * 交点」，保证吸附后射线仍落在支撑块侧面上。
     */
    private fun updateAimHelper() {
        if (!LegitScaffold.aimHelper) {
            return stopAimHelper()
        }

        val player = mc.thePlayer ?: return stopAimHelper()
        val world = mc.theWorld ?: return stopAimHelper()
        if (mc.currentScreen != null || !player.isEntityAlive || !player.onGround) {
            return stopAimHelper()
        }
        if (!LegitScaffold.isValidBlockStack(player.heldItem)) {
            return stopAimHelper()
        }

        // 实际移动方向（输入优先，其次速度）
        val input = player.movementInput
        val yawRad = Math.toRadians(player.rotationYaw.toDouble())
        var moveX = input.moveStrafe * cos(yawRad) - input.moveForward * sin(yawRad)
        var moveZ = input.moveForward * cos(yawRad) + input.moveStrafe * sin(yawRad)
        if (abs(moveX) + abs(moveZ) < 1.0e-4) {
            moveX = player.motionX
            moveZ = player.motionZ
        }
        if (abs(moveX) + abs(moveZ) < 1.0e-4) {
            return stopAimHelper()
        }

        // 只在探边状态辅助：脚下中心格已经是空气，身体靠相邻方块支撑。
        // 此时眼睛刚好在支撑块侧面外侧，射线才可能打到侧面；平地上行走则不干预。
        val footY = floor(player.posY - 0.001).toInt()
        val centerX = floor(player.posX).toInt()
        val centerZ = floor(player.posZ).toInt()
        if (world.getBlockState(BlockPos(centerX, footY, centerZ)).block !== Blocks.air) {
            return stopAimHelper()
        }

        val eyes = player.eyes
        val reach = mc.playerController?.blockReachDistance?.toDouble() ?: 4.5

        // 候选支撑块 = 中心格 3x3 邻域里位于移动方向「身后」的实心块
        // （斜向探角时支撑块可能与中心格成对角）。目标面取朝向移动方向、
        // 且外侧（将要放块的那格）是空气的侧面。
        val candidates = ArrayList<Triple<BlockPos, EnumFacing, Double>>()
        for (dx in -1..1) {
            for (dz in -1..1) {
                if (dx == 0 && dz == 0) continue
                // 支撑块必须在移动方向的另一侧（身后），否则不是脚下的支撑块
                if (dx * moveX + dz * moveZ >= 0.0) continue
                val support = BlockPos(centerX + dx, footY, centerZ + dz)
                if (world.getBlockState(support).block === Blocks.air) continue
                for (face in EnumFacing.values()) {
                    if (face.axis == EnumFacing.Axis.Y) continue
                    val alignment = face.directionVec.x * moveX + face.directionVec.z * moveZ
                    if (alignment <= 1.0e-4) continue
                    if (world.getBlockState(support.offset(face)).block !== Blocks.air) continue
                    candidates.add(Triple(support, face, alignment))
                }
            }
        }
        candidates.sortByDescending { it.third }

        var best: Triple<Rotation, BlockPos, MovingObjectPosition>? = null
        for ((support, face, _) in candidates) {
            // 侧面中心点（只用于算精确 yaw，yaw 随后吸附到 45° 网格）
            val target = Vec3(
                support.x + 0.5 + face.directionVec.x * 0.5,
                support.y + 0.5,
                support.z + 0.5 + face.directionVec.z * 0.5,
            )
            val exact = RotationUtils.toRotation(target, false, player)
            if (exact.yaw.isNaN() || exact.pitch.isNaN() || abs(exact.pitch) > 90f) continue

            // yaw 只能取 45° 的整数倍（零容差）：斜行 45/135°、直行 0/90/180/270°
            val snappedYaw = Math.round(exact.yaw / 45f) * 45f
            val yawRad = Math.toRadians(snappedYaw.toDouble())
            val dirX = -sin(yawRad)
            val dirZ = cos(yawRad)

            // 沿吸附后的水平方向求与候选侧面的交点，pitch 取到该交点，
            // 保证射线仍落在侧面上（斜行时即落在方块竖直棱上）
            val crossX: Double
            val crossZ: Double
            when (face) {
                EnumFacing.EAST, EnumFacing.WEST -> {
                    if (abs(dirX) < 1.0e-6) continue
                    val plane = if (face == EnumFacing.EAST) support.x + 1.0 else support.x.toDouble()
                    val t = (plane - eyes.xCoord) / dirX
                    if (t <= 0.0) continue
                    crossX = plane
                    crossZ = eyes.zCoord + dirZ * t
                    if (crossZ < support.z - 1.0e-3 || crossZ > support.z + 1.0 + 1.0e-3) continue
                }
                EnumFacing.SOUTH, EnumFacing.NORTH -> {
                    if (abs(dirZ) < 1.0e-6) continue
                    val plane = if (face == EnumFacing.SOUTH) support.z + 1.0 else support.z.toDouble()
                    val t = (plane - eyes.zCoord) / dirZ
                    if (t <= 0.0) continue
                    crossZ = plane
                    crossX = eyes.xCoord + dirX * t
                    if (crossX < support.x - 1.0e-3 || crossX > support.x + 1.0 + 1.0e-3) continue
                }
                else -> continue
            }
            val aimPoint = Vec3(crossX, support.y + 0.5, crossZ)
            val pitch = RotationUtils.toRotation(aimPoint, false, player).pitch
            if (pitch.isNaN() || abs(pitch) > 90f) continue
            val rotation = Rotation(snappedYaw, pitch)

            // 射线校验：必须真的命中支撑块的目标侧面，且外侧是空气
            val hit = world.rayTraceBlocks(
                eyes, eyes + RotationUtils.getVectorForRotation(rotation) * reach, false, false, true,
            ) ?: continue
            if (hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) continue
            if (hit.blockPos != support) continue
            if (hit.sideHit.axis == EnumFacing.Axis.Y) continue
            if (hit.sideHit.directionVec.x * moveX + hit.sideHit.directionVec.z * moveZ <= 1.0e-4) continue
            if (world.getBlockState(support.offset(hit.sideHit)).block !== Blocks.air) continue

            best = Triple(rotation, support, hit)
            break
        }

        val (rotation, support, hit) = best ?: return stopAimHelper()

        val key = "${support.x},${support.y},${support.z},${hit.sideHit.ordinal}"
        if (aimHelperTargetKey != key) {
            aimHelperTargetKey = key
            aimHelperContext.onTargetChanged(key)
        }

        aimHelperContext.aimYaw = rotation.yaw
        aimHelperContext.aimPitch = rotation.pitch
        aimHelperContext.aimDistance = player.getDistance(hit.hitVec.xCoord, hit.hitVec.yCoord, hit.hitVec.zCoord)
        aimHelperContext.targetDistance = aimHelperContext.aimDistance
        aimHelperContext.horizontalTargetMotion = 0.0
        aimHelperContext.playerHorizontalSpeed = Math.hypot(player.motionX, player.motionZ).toFloat()
        aimHelperContext.playerVerticalMotion = player.motionY
        aimHelperContext.screenOpen = false
        aimHelperContext.onTarget = false
        aimHelperContext.aimSpeed = LegitScaffold.aimHelperSpeed

        aimHelperSettings.modeProvider = { "Vape" }
        aimHelperSettings.vapeContext = aimHelperContext
        aimHelperActive = true
        RotationUtils.setTargetRotation(rotation, aimHelperSettings, 1)
    }

    private fun shouldScaffold(player: EntityPlayerSP): Boolean {
        if (mc.currentScreen != null) {
            return false
        }
        if (LegitScaffold.requireSneak && !ScaffoldMovement.isPhysicalKeyDown(sneakKey)) {
            return false
        }
        if (!player.isEntityAlive) {
            return false
        }
        if (LegitScaffold.isPitchCheckEnabled() && player.rotationPitch < LegitScaffold.getPitchThreshold()) {
            return false
        }
        return LegitScaffold.canActivate()
    }

    init {
        // AimHelper：Vape PID 自动瞄准（静默旋转）
        handler<GameTickEvent> {
            if (LegitScaffold.mode != "Legit") return@handler
            updateAimHelper()
        }
        // Vape EventPreEntityUpdate（onLivingUpdate 头部，仅本地玩家）→ UpdateEvent
        handler<UpdateEvent> {
            if (LegitScaffold.mode != "Legit") {
                return@handler
            }
            val player = mc.thePlayer ?: return@handler
            if (!shouldScaffold(player)) {
                return@handler
            }
            sneakKeyWasDown = ScaffoldMovement.isPhysicalKeyDown(sneakKey)
            val forwardInput = player.movementInput.moveForward
            val atEdge = forwardInput <= 0f
            var shouldSneak = false
            if (atEdge && player.onGround) {
                val boundingBox = player.entityBoundingBox
                val checkBox = boundingBox.expand(-0.2, 0.0, -0.2)
                    .offset(player.motionX, -1.0, player.motionZ)
                val collisionCount = mc.theWorld.getCollidingBoundingBoxes(player, checkBox).size
                if (collisionCount == 0) {
                    shouldSneak = true
                }
            }
            var skipTimerReset = false
            if (!shouldSneak && !edgeSneakTimer.hasTimeElapsed(sneakDelayMs) && sneakDelayMs > 30L) {
                shouldSneak = true
                skipTimerReset = true
            }
            if (player.onGround) {
                if (shouldSneak) {
                    if (!player.isSneaking) {
                        sneakDelayMs = LegitScaffold.sneakDelay.random().toLong()
                    }
                    ScaffoldMovement.setPressedAndTick(sneakKey, true)
                    standDelayTimer.reset()
                    if (!skipTimerReset) {
                        edgeSneakTimer.reset()
                    }
                } else if (LegitScaffold.requireSneak) {
                    if (!standDelayTimer.hasTimeElapsed(1000L) && forwardInput < 0f) {
                        ScaffoldMovement.setPressedAndTick(sneakKey, false)
                    }
                } else if (!sneakKeyWasDown) {
                    ScaffoldMovement.setPressedAndTick(sneakKey, false)
                }
            }
        }
        // Vape EventPostTick（runTick TAIL）→ TickEndEvent
        handler<TickEndEvent> {
            if (LegitScaffold.mode != "Legit") {
                return@handler
            }
            val player = mc.thePlayer ?: return@handler
            if (!shouldScaffold(player)) {
                return@handler
            }
            ScaffoldMovement.setPressedAndTick(sneakKey, sneakKeyWasDown)
        }
    }
}
