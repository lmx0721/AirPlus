/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.rotation.vape

import net.airplus.utils.client.MinecraftInstance.Companion.mc
import net.airplus.utils.extensions.fixedSensitivityPitch
import net.airplus.utils.extensions.fixedSensitivityYaw
import net.airplus.utils.rotation.RotationUtils.getFixedAngleDelta
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.entity.Entity
import net.minecraft.util.AxisAlignedBB
import net.minecraft.util.MovingObjectPosition
import net.minecraft.util.Vec3
import java.util.Random
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vape v4 AimAssist 三个旋转子模块的忠实移植（不使用 Vape 原有
 * RotationManager / MouseRotationController 管线，旋转数学逐行对应）：
 *
 * - [VapeSimpleAimEngine]：AimAssistRotationSubModule —— Simple 平滑模式（加速度缓冲 + 漂移 drift）。
 * - [VapeAdaptiveAimEngine]：AimAssistTargetingSubModule —— Adaptive 自适应模式（帧率无关的状态机）。
 * - [VapeKissAimEngine]：AimAssistKissSubModule —— Kiss 模式（KissClient AutoAim New/Old 控制器）。
 *
 * Vape 里鼠标步增量最终经 applyTrackedMouseDelta 应用到相机：
 * `cameraYaw += mouseDeltaX * 0.15; cameraPitch -= mouseDeltaY * 0.15`，即
 * 「鼠标步数 × mouseScale × 0.15」度，其中 1 鼠标步 × mouseScale × 0.15 == gcd 度
 * （gcd = (sens*0.6+0.2)^3 * 1.2 == RotationUtils.getFixedAngleDelta()）。
 * 等价落地 = applyMouseDelta（`fixedSensitivityYaw = trackedYaw + yawDelta` 并用相同增量
 * 同步 prevRotation，让渲染相机即时跟随）（pitch 方向：Vape 传入 -pitchDelta
 * 后相机 pitch += pitchDelta * 0.15，即 pending 正值直接加到相机 pitch）。
 *
 * 目标选择不移植（按需求目标实体一律由 Aimbot 现有的目标选择提供）：
 * Vape 的 findBestTarget / targetMode 排序 / Kiss 的 targetMode / range / fov / optimalRange
 * 等均省略；物品白名单（LimitValue / allowedItems / breakBlocksWhitelist）同样不移植。
 */
internal class AimAssistWorkerThread(
    threadName: String,
    private val shouldTick: () -> Boolean,
    private val tick: () -> Unit,
) : Thread(threadName) {

    init {
        isDaemon = true
    }

    /**
     * AimAssistWorkerThread / AimAssistRotationWorkerThread.run()：
     * 1ms 睡眠节奏循环调用 worker tick（仅当模块激活且选中对应模式时）。
     */
    override fun run() {
        while (true) {
            try {
                sleep(1)
                if (!shouldTick()) continue
                tick()
            } catch (ignored: Exception) {
            }
        }
    }
}

/**
 * Vape AimAssist.canAim() 的移植（仅保留"旋转"归属的方块破坏检测；
 * 物品白名单 hasRequiredItem 恒为 true，movementInput 锁 AirPlus 无对应物）。
 */
internal class AimAssistCanAimGate {
    var checkBlockBreak = false
    private var blockBreakCooldown = 0

    fun canAim(): Boolean {
        if (!checkBlockBreak) {
            return true
        }
        val mouseOver = mc.objectMouseOver
        val aimingAtBlock = mouseOver != null && mouseOver.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
        if (aimingAtBlock) {
            blockBreakCooldown = 250
            return false
        }
        if (blockBreakCooldown > 0) {
            --blockBreakCooldown
        }
        return blockBreakCooldown <= 0
    }
}

/** RotationUtil.k(value, min, max)：clamp。 */
private fun clampDouble(value: Double, minValue: Double, maxValue: Double) =
    if (value < minValue) minValue else if (value > maxValue) maxValue else value

/**
 * RotationUtil.C / p / a 共用的水平角公式（与 atan2(dz, dx) - 90 等价的分支写法，
 * 逐行保留原实现的分支结构）。
 */
private fun angleFromDeltas(deltaX: Double, deltaZ: Double): Double = when {
    deltaZ > 0.0 && deltaX > 0.0 -> Math.toDegrees(-atan(deltaX / deltaZ))
    deltaZ > 0.0 && deltaX < 0.0 -> Math.toDegrees(-atan(deltaX / deltaZ))
    deltaZ < 0.0 && deltaX > 0.0 -> -90.0 + Math.toDegrees(atan(deltaZ / deltaX))
    deltaZ < 0.0 && deltaX < 0.0 -> 90.0 + Math.toDegrees(atan(deltaZ / deltaX))
    else -> 0.0
}

/**
 * RotationUtil.T(player, bb, 0, 0, 0)：玩家眼睛位置往目标碰撞箱 clamp 出的最近点
 * （x / z 与玩家坐标重合时 +0.01 修正，与原实现一致）。
 */
private fun closestPointOnBox(playerX: Double, playerEyeY: Double, playerZ: Double, box: AxisAlignedBB): DoubleArray {
    var x = clampDouble(playerX, box.minX, box.maxX)
    val y = clampDouble(playerEyeY, box.minY, box.maxY)
    var z = clampDouble(playerZ, box.minZ, box.maxZ)
    if (x == playerX) {
        x = playerX + 0.01
    }
    if (z == playerZ) {
        z = playerZ + 0.01
    }
    return doubleArrayOf(x, y, z)
}

/** SensitivityUtil.snapAngle：把绝对角度吸附到最近的灵敏度网格上。 */
private fun snapAngle(degrees: Float, gcd: Float): Float =
    if (gcd <= 0f || degrees.isNaN() || degrees.isInfinite()) degrees
    else Math.round(degrees / gcd) * gcd

/** SensitivityUtil.gcdJitter：±factor*gcd 的随机偏移，打破"每步都精确落网格"的特征。 */
private fun gcdJitter(gcd: Float, factor: Double): Float {
    if (factor <= 0.0 || gcd <= 0f || gcd.isNaN() || gcd.isInfinite()) {
        return 0f
    }
    val spread = factor * gcd
    return ((Math.random() * 2.0 - 1.0) * spread).toFloat()
}

/** MathUtil.randomExclusiveUpper(random, min, max) = min + nextInt(max - min)。 */
private fun randomExclusiveUpper(random: Random, minValue: Int, maxValue: Int) =
    random.nextInt(maxValue - minValue) + minValue

/** MathUtil.randomRange(random, min, max)。 */
private fun randomRange(random: Random, minValue: Double, maxValue: Double) =
    minValue + (maxValue - minValue) * random.nextDouble()

/**
 * 等价 Vape PlayerMouseRotationApplier.applyTrackedMouseDelta：按鼠标增量写视角后，
 * 用相同增量同步 prevRotation，让渲染相机像真实鼠标一样即时跟随
 *（Vape 原注释：直接 setLocalPlayerRotation 只改逻辑朝向，相机不会真正跟着转）。
 */
private fun applyMouseDelta(player: EntityPlayerSP, yawDeltaDegrees: Float, pitchDeltaDegrees: Float) {
    val trackedYaw = player.rotationYaw
    val trackedPitch = player.rotationPitch
    player.fixedSensitivityYaw = trackedYaw + yawDeltaDegrees
    player.fixedSensitivityPitch = (trackedPitch + pitchDeltaDegrees).coerceIn(-90f, 90f)
    player.prevRotationYaw += player.rotationYaw - trackedYaw
    player.prevRotationPitch += player.rotationPitch - trackedPitch
}

/** Vape Entity.c()：插值 X = prevPosX + (posX − prevPosX) × partialTicks。 */
private fun lerpedX(entity: Entity): Double =
    entity.prevPosX + (entity.posX - entity.prevPosX) * mc.timer.renderPartialTicks

/** Vape Entity.A()：插值 Y。 */
private fun lerpedY(entity: Entity): Double =
    entity.prevPosY + (entity.posY - entity.prevPosY) * mc.timer.renderPartialTicks

/** Vape Entity.Z()：插值 Z。 */
private fun lerpedZ(entity: Entity): Double =
    entity.prevPosZ + (entity.posZ - entity.prevPosZ) * mc.timer.renderPartialTicks

/**
 * Simple 平滑模式的忠实移植（Vape AimAssistRotationSubModule）。
 *
 * worker 线程以 1ms 节奏调用 [workerTick]（加速度缓冲、漂移、队列化鼠标步），
 * 每帧由 [applyFrame] 把累积的鼠标步数 × gcd 应用到相机（对应 EventPreRenderTick）。
 */
class VapeSimpleAimEngine {
    // ---- 设置镜像（Aimbot 每 tick 同步，范围/默认值照抄 Vape） ----
    var horizontalSpeed = 5f
    var verticalSpeed = 5f
    var aimVertically = false
    var strafeIncrease = false
    var checkBlockBreak = false
    var distance = 5f
    var targetAreaClosest = false
    var requireMouseDown = true
    var alwaysRun = false

    private val canAimGate = AimAssistCanAimGate().apply { checkBlockBreak = false }

    /** Aimbot 每 tick 提供的目标候选（Vape findBestTarget 的替代输入）。 */
    @Volatile
    private var pendingCandidate: Entity? = null

    /** 当前目标（worker 自身的换目标/失效逻辑与 Vape 一致）。 */
    private var target: Entity? = null

    private val random = Random()
    private val sharedRandom = Random()

    private var randomOffsetX = 0
    private var swapTickCounter = 0
    private var pitchBoost = 0f
    private var randomOffsetY = 0
    private var verticalMouseAccumulator = 0f
    private var horizontalVelocity = 0f
    private var prevTargetZ = 0.0
    private var horizontalMouseAccumulator = 0f
    private var prevOnLeft = false
    private var lastAngleDiff = 0.0
    private var prevAbove = false
    private var verticalVelocity = 0f
    private var verticalVelocityBuffer = 0f
    private var retargetCounter = 0
    private var yawBoost = 0f
    private var driftTimer = 0.0
    private var driftY = 0
    private var horizontalVelocityBuffer = 0f
    private var sampleCounter = 0
    private var driftX = 0
    private var targetX = 0.0
    private var targetZ = 0.0
    private var prevTargetX = 0.0

    /** 模块关闭（Vape 子模块 onDisable：清目标 + 重置旋转状态）。 */
    fun onModuleDisabled() {
        target = null
        resetRotationState()
    }

    /** Aimbot 每 tick 喂入目标候选（Aimbot 现有的目标选择）。 */
    fun updateTarget(candidate: Entity?) {
        pendingCandidate = candidate
    }

    private fun canAim(): Boolean {
        canAimGate.checkBlockBreak = checkBlockBreak
        return canAimGate.canAim()
    }

    /** AimAssistRotationSubModule.tick()（worker 线程节奏）。 */
    fun workerTick() {
        val player = mc.thePlayer ?: return
        if (mc.theWorld == null) {
            return
        }
        if (!canAim()) {
            resetRotationState()
            return
        }
        if (target != null && target!!.isDead) {
            target = null
        }
        if (requireMouseDown && !mc.gameSettings.keyBindAttack.isKeyDown) {
            target = null
            resetRotationState()
            return
        }
        if (target != null && (target!!.isDead || player.getDistanceToEntity(target!!) > distance)) {
            resetRotationState()
            target = null
        }
        // Vape：requireMouseDown 按住时每次都换 best target；否则按 retargetCounter > 700 或
        // isValidTarget 失败才换。目标候选由 Aimbot 现有的目标选择提供——Aimbot 仍在选同一实体
        // 视为 isValidTarget 通过；候选换成其他实体即视为失效换目标（候选为 null 时保留旧目标，
        // 与 Vape findBestTarget 返回 null 时保留有效目标的行为一致）。
        if (requireMouseDown && mc.gameSettings.keyBindAttack.isKeyDown && target == null || !requireMouseDown) {
            val candidateTarget = pendingCandidate
            if (!requireMouseDown) {
                ++retargetCounter
                if (retargetCounter > 700 || target == null || candidateTarget != null && candidateTarget !== target) {
                    target = candidateTarget
                    retargetCounter = 0
                }
            } else {
                target = candidateTarget
            }
        }
        if (target != null && (alwaysRun || mc.currentScreen == null)) {
            updateVelocityBuffers()
            applyRotation()
        } else {
            resetRotationState()
        }
    }

    /** AimAssistRotationSubModule.applyRotation()。 */
    private fun applyRotation() {
        val player = mc.thePlayer ?: return
        val currentTarget = target ?: return
        updateDrift()
        // Vape：target.c()/A()/Z() 渲染插值坐标（1.8.9 不加眼高，仅 1.7.10 分支加）
        targetX = lerpedX(currentTarget)
        val targetY = lerpedY(currentTarget)
        targetZ = lerpedZ(currentTarget)
        if (targetAreaClosest) {
            computeTargetOffset(currentTarget)
        }

        val targetMotionX = targetX - prevTargetX
        val targetMotionZ = targetZ - prevTargetZ
        prevTargetX = targetX
        prevTargetZ = targetZ

        val viewYaw = player.rotationYaw
        val predictionFactor = 1.7
        val predictedTargetX = targetX + targetMotionX * predictionFactor
        val predictedTargetZ = targetZ + targetMotionZ * predictionFactor
        // Vape：player.c()/player.Z()（插值玩家坐标）
        val playerLerpedX = lerpedX(player)
        val playerLerpedZ = lerpedZ(player)
        val horizontalAngleDifference =
            horizontalAngleDifference(playerLerpedX, playerLerpedZ, viewYaw, predictedTargetX, predictedTargetZ)
        val targetOnLeft = isTargetOnLeft(playerLerpedX, playerLerpedZ, viewYaw, predictedTargetX, predictedTargetZ)
        val verticalAngleDifference = verticalAngleDifference(player, targetX, targetY, targetZ)
        val targetAbove = verticalAngleDifference < 0
        val verticalDeadZoneDistance = abs(verticalAngleDifference) - 10

        var horizontalForce = 1f
        var verticalForce = 1f
        horizontalForce = (horizontalForce + randomRange(sharedRandom, 0.0, 2.0)).toFloat()
        horizontalForce = (horizontalForce + horizontalAngleDifference / 50.0).toFloat()
        verticalForce = (verticalForce + randomRange(sharedRandom, 0.0, 2.0)).toFloat()
        verticalForce += abs(verticalDeadZoneDistance) / 50f
        if (abs(horizontalAngleDifference - lastAngleDiff) > 6.0) {
            horizontalForce = (horizontalForce + horizontalAngleDifference / 35.0).toFloat()
        }
        val proximityBoost = max(0.0, ((9f - player.getDistanceToEntity(currentTarget)) / 2.5f - 2f).toDouble())
        horizontalForce = (horizontalForce + proximityBoost).toFloat()

        val strafeInput = player.movementInput.moveStrafe
        val strafingAway = if (targetOnLeft) strafeInput < 0f else strafeInput > 0f
        if (strafeIncrease && strafingAway) {
            horizontalForce = (horizontalForce * 1.6).toFloat()
        }
        if (player.getDistanceToEntity(currentTarget) < 0.5f) {
            horizontalForce /= 5f
        }

        var horizontalAcceleration = horizontalForce / 90f * (if (targetOnLeft) -1f else 1f)
        var verticalAcceleration = verticalForce / 90f * (if (targetAbove) 1f else -1f)
        if (horizontalAngleDifference < 5.0) {
            horizontalAcceleration = 0f
            horizontalVelocity *= 0.7f
            val strafingToward = if (targetOnLeft) strafeInput > 0f else strafeInput < 0f
            if (strafingToward) {
                horizontalVelocity *= 0.5f
            }
        }
        if (targetOnLeft != prevOnLeft) {
            horizontalVelocity = -horizontalVelocity
            horizontalVelocityBuffer = -horizontalVelocityBuffer
            horizontalMouseAccumulator = 0f
        }
        if (targetAbove != prevAbove) {
            verticalVelocityBuffer = -verticalVelocityBuffer
            verticalVelocity = -verticalVelocity
            verticalMouseAccumulator = 0f
        }
        if (verticalDeadZoneDistance < 5) {
            verticalAcceleration = 0f
            verticalVelocityBuffer *= 0.7f
        }

        horizontalVelocityBuffer += horizontalAcceleration
        verticalVelocity += verticalAcceleration
        val smoothedHorizontalVelocity = horizontalVelocity
        val smoothedVerticalVelocity = verticalVelocityBuffer
        if (abs(smoothedHorizontalVelocity) > 10f) {
            horizontalVelocityBuffer = 0f
            horizontalVelocity = 0f
            return
        }

        var horizontalAdjustment = smoothedHorizontalVelocity * 0.15f
        if (horizontalAngleDifference <= 9.0) {
            horizontalAdjustment = (horizontalAdjustment / (10.0 - horizontalAngleDifference)).toFloat()
        }
        if (horizontalAdjustment.isNaN()) {
            horizontalVelocityBuffer = 0f
            horizontalVelocity = 0f
            return
        }
        queueHorizontalAdjustment(horizontalAdjustment, player, currentTarget)

        if (aimVertically) {
            val verticalAdjustment = (smoothedVerticalVelocity * 0.15).toFloat()
            if (verticalAdjustment.isNaN()) {
                verticalVelocity = 0f
                verticalVelocityBuffer = 0f
                return
            }
            queueVerticalAdjustment(verticalAdjustment, verticalAngleDifference.toFloat())
        }
        prevAbove = targetAbove
        prevOnLeft = targetOnLeft
        ++sampleCounter
        if (sampleCounter > 10) {
            lastAngleDiff = horizontalAngleDifference
            sampleCounter = 0
        }
    }

    /** AimAssistRotationSubModule.computeTargetOffset()：closest 目标区域只覆盖 targetX / targetZ。 */
    private fun computeTargetOffset(currentTarget: Entity) {
        val player = mc.thePlayer ?: return
        val closestPoint =
            closestPointOnBox(player.posX, player.posY + player.eyeHeight, player.posZ, currentTarget.entityBoundingBox)
        val targetMotionX = currentTarget.posX - currentTarget.prevPosX
        val targetMotionZ = currentTarget.posZ - currentTarget.prevPosZ
        val previousClosestX = closestPoint[0] - targetMotionX
        val previousClosestZ = closestPoint[2] - targetMotionZ
        val partialTicks = mc.timer.renderPartialTicks
        targetX = previousClosestX + (closestPoint[0] - previousClosestX) * partialTicks
        targetZ = previousClosestZ + (closestPoint[2] - previousClosestZ) * partialTicks
    }

    /** AimAssistRotationSubModule.updateDrift()。 */
    private fun updateDrift() {
        driftTimer += 1.0
        if (driftTimer >= (250 + random.nextInt(50)).toDouble()) {
            driftTimer = randomExclusiveUpper(random, -100, -50).toDouble()
            randomOffsetX = randomExclusiveUpper(random, -1, 2)
            randomOffsetY = randomExclusiveUpper(random, -1, 2)
        }
        var horizontalStep = randomOffsetX
        var verticalStep = randomOffsetY
        // 原版两个空 if 分支：仅消耗随机数序列，逐行保留
        if (random.nextInt(10) < 2) {
        }
        if (random.nextInt(10) < 2) {
        }
        if (random.nextInt(10) < 2) {
            horizontalStep = 0
        }
        if (random.nextInt(10) < 2) {
            verticalStep = 0
        }
        if (driftTimer < 0.0) {
            horizontalStep = 0
            verticalStep = 0
        }
        if (random.nextInt(20) == 1) {
            driftX += horizontalStep
            driftY += verticalStep
        }
        if (horizontalMouseAccumulator > 0f && driftX < 0 || horizontalMouseAccumulator < 0f && driftX > 0) {
            driftX = 0
        }
    }

    /** AimAssistRotationSubModule.queueVerticalAdjustment()。 */
    private fun queueVerticalAdjustment(adjustment: Float, angleDifference: Float) {
        if (adjustment != 0f) {
            val adjustment = adjustment * 5f
            var speed = verticalSpeed
            val absoluteAngleDifference = abs(angleDifference)
            if (absoluteAngleDifference <= 10f) {
                yawBoost = speed
            }
            if (yawBoost > 0f) {
                speed -= yawBoost / 3f
                yawBoost -= absoluteAngleDifference / 200f
            }
            verticalMouseAccumulator += speed * adjustment
        } else {
            verticalMouseAccumulator = 0f
        }
    }

    /** AimAssistRotationSubModule.queueHorizontalAdjustment()。 */
    private fun queueHorizontalAdjustment(adjustment: Float, player: EntityPlayerSP, currentTarget: Entity) {
        if (adjustment != 0f) {
            val adjustment = adjustment * 5f
            var speed = horizontalSpeed
            val angleDifference = viewAngleToTarget(player, currentTarget).toFloat()
            if (angleDifference <= 10f) {
                pitchBoost = speed
            }
            if (pitchBoost > 0f) {
                speed -= pitchBoost / 3f
                pitchBoost -= angleDifference / 200f
            }
            horizontalMouseAccumulator += speed * adjustment
        } else {
            horizontalMouseAccumulator = 0f
        }
    }

    /** AimAssistRotationSubModule.updateVelocityBuffers()。 */
    private fun updateVelocityBuffers() {
        ++swapTickCounter
        if (swapTickCounter > 10) {
            verticalVelocityBuffer = verticalVelocity
            horizontalVelocity = horizontalVelocityBuffer
            horizontalVelocityBuffer = 0f
            verticalVelocity = 0f
            swapTickCounter = 0
        }
    }

    /** AimAssistRotationSubModule.resetRotationState()。 */
    private fun resetRotationState() {
        horizontalMouseAccumulator = 0f
        verticalMouseAccumulator = 0f
        randomOffsetX = 0
        randomOffsetY = 0
        driftX = 0
        driftY = 0
    }

    /**
     * AimAssistRotationSubModule.onPreRenderTick()（每帧）：把漂移并进鼠标步累积器，
     * 取整数步 × gcd 应用到相机，小数部分保留到下一帧。
     */
    fun applyFrame(player: EntityPlayerSP, gcd: Float) {
        if (mc.theWorld == null) {
            return
        }
        if (target == null) {
            return
        }
        horizontalMouseAccumulator += driftX
        verticalMouseAccumulator += driftY
        val horizontalMouseSteps = horizontalMouseAccumulator.toInt()
        val verticalMouseSteps = verticalMouseAccumulator.toInt()
        val remainingHorizontalDelta = horizontalMouseAccumulator - horizontalMouseSteps
        val remainingVerticalDelta = verticalMouseAccumulator - verticalMouseSteps
        // applyTrackedMouseDelta(horizontalDelta, -verticalDelta) 等价：
        // yaw += 水平步 * gcd，pitch += 垂直步 * gcd（pending 正值 → 相机 pitch 增加）
        applyMouseDelta(player, horizontalMouseSteps * gcd, verticalMouseSteps * gcd)
        horizontalMouseAccumulator = remainingHorizontalDelta
        verticalMouseAccumulator = remainingVerticalDelta
        driftX = 0
        driftY = 0
    }
}

/**
 * Adaptive 自适应模式的忠实移植（Vape AimAssistTargetingSubModule，含多线程 worker）。
 *
 * worker 线程以 1ms 节奏调用 [workerTick]（updateAim 状态机，输出 pendingYaw / pendingPitch
 * 鼠标步单位），每帧由 [applyFrame] 应用（对应 EventPreRenderTick，含 snap 顶点处理）。
 */
class VapeAdaptiveAimEngine {
    // ---- 设置镜像（Aimbot 每 tick 同步，范围/默认值照抄 Vape） ----
    var horizontalSpeed = 5f
    var verticalSpeed = 5f
    var aimVertically = false
    var strafeIncrease = false
    var checkBlockBreak = false
    var distance = 5f
    var targetAreaClosest = false
    var requireMouseDown = true
    var alwaysRun = false

    private val canAimGate = AimAssistCanAimGate().apply { checkBlockBreak = false }

    private companion object {
        const val SNAP_ENTER_THRESHOLD = 5.0f
        const val SNAP_EXIT_THRESHOLD = 7.0f
        // SNAP_MAX_ANGLE = 20f 在原实现中声明但从未使用，不移植
        const val DEFAULT_DELTA_TIME = 0.016666668f
    }

    /** Aimbot 每 tick 提供的目标候选。 */
    @Volatile
    private var pendingCandidate: Entity? = null

    /** 当前目标。 */
    private var target: Entity? = null

    private val random = Random()

    private var pitchVelocity = 0f
    private var lastYawDiff = 0f
    private var predictedZ = 0.0
    private var pendingPitch = 0f
    private var aimPointInitialized = false
    private var airFactor = 0f
    private var predictionInitialized = false
    private var lastFrameNanos = 0L
    private var lastGroundEyeY = 0.0
    private var lastPlayerPitch = 0f
    private var pitchBias = 0f
    private var pendingYaw = 0f
    private var overshoot = 0f
    private var driftPos = 0f
    private var leadY = 0.0
    private var leadX = 0.0
    private var yawSnapped = false
    private var driftNextNanos = 0L
    private var leadZ = 0.0
    private var pitchFlickTicks = 0f
    private var lastPitchSign = 0f
    private var aimStrength = 0f
    private var aimX = 0.0
    private var driftVelocity = 0f
    private var yawAccel = 0f
    private var predictedY = 0.0
    private var verticalVelocity = 0f
    private var yawBias = 0f
    private var noiseStartNanos = 0L
    private var lastTargetPitch = 0f
    private var lastEyeY = 0.0
    private var driftTarget = 0f
    private var lastYawSign = 0f
    private var driftNoise = 0f
    private var predictedX = 0.0
    private var lastPlayerYaw = 0f
    private var yawFlickTicks = 0f
    private var pitchAccel = 0f
    private var pitchSnapped = false
    private var lastTargetYaw = 0f
    private var yawVelocity = 0f
    private var aimY = 0.0
    private var lastPitchDiff = 0f
    private var initialized = false
    private var aimZ = 0.0

    fun onModuleDisabled() {
        target = null
        reset()
    }

    fun updateTarget(candidate: Entity?) {
        pendingCandidate = candidate
    }

    private fun canAim(): Boolean {
        canAimGate.checkBlockBreak = checkBlockBreak
        return canAimGate.canAim()
    }

    /** AimAssistTargetingSubModule.runTargetLoop()（worker 线程节奏）。 */
    fun workerTick() {
        val player = mc.thePlayer ?: return
        if (mc.theWorld == null) {
            return
        }
        if (!canAim()) {
            reset()
            target = null
            return
        }
        if (target != null && target!!.isDead) {
            target = null
        }
        if (requireMouseDown && !mc.gameSettings.keyBindAttack.isKeyDown) {
            target = null
            reset()
            return
        }
        if (target != null && (target!!.isDead || player.getDistanceToEntity(target!!) > distance)) {
            reset()
            target = null
        }
        // Vape 的 700-tick 重选节流省略：候选由 Aimbot 每 tick 提供，候选实体变化即 reset 并换目标
        //（与 Vape 换目标时的 reset 行为一致；候选为 null 时保留旧目标交给上面的失效检查）。
        val candidateTarget = pendingCandidate
        if (target == null) {
            reset()
            target = candidateTarget
        } else if (candidateTarget != null && candidateTarget !== target) {
            reset()
            target = candidateTarget
        }
        if (target != null && (alwaysRun || mc.currentScreen == null)) {
            updateAim()
        } else {
            target = null
            reset()
        }
    }

    /** AimAssistTargetingSubModule.resolveAimTarget()。 */
    private fun resolveAimTarget(player: EntityPlayerSP, currentTarget: Entity): DoubleArray {
        // Vape：player.A() + player.X()（插值脚部 + 眼高）
        val playerEyeY = lerpedY(player) + player.eyeHeight
        val box = currentTarget.entityBoundingBox
        val targetMinY = box.minY
        val targetMaxY = box.maxY
        val targetHeight = targetMaxY - targetMinY
        val targetCenterY = targetMinY + targetHeight * 0.65
        val airborneOffset = min(0.85, airFactor.toDouble())
        val eyeOffset = 0.1 + airborneOffset
        val eyeAlignedY = max(targetMinY + 0.01, min(targetMaxY - 0.01, playerEyeY - eyeOffset))
        val centerBlend = max(0.0, min(1.0, airborneOffset / 0.55))
        var targetY = eyeAlignedY + (targetCenterY - eyeAlignedY) * centerBlend
        targetY = max(targetMinY + 0.01, min(targetMaxY - 0.01, targetY))
        if (targetAreaClosest) {
            // closest 点 Y 参考保持现状（player 眼位，对应 Vape RotationUtil.T 的眼位语义）
            val closestPoint = closestPointOnBox(player.posX, player.posY + player.eyeHeight, player.posZ, box)
            var closestY = max(targetMinY + 0.01, min(targetMaxY - 0.01, closestPoint[1] - eyeOffset))
            closestY += (targetCenterY - closestY) * centerBlend
            closestY = max(targetMinY + 0.01, min(targetMaxY - 0.01, closestY))
            var resolvedX = closestPoint[0]
            var resolvedY = closestY
            var resolvedZ = closestPoint[2]
            if (predictionInitialized) {
                val smoothingFactor = 0.35
                resolvedX = predictedX + (resolvedX - predictedX) * smoothingFactor
                resolvedY = predictedY + (resolvedY - predictedY) * smoothingFactor
                resolvedZ = predictedZ + (resolvedZ - predictedZ) * smoothingFactor
            }
            predictedX = resolvedX
            predictedY = resolvedY
            predictedZ = resolvedZ
            predictionInitialized = true
            return doubleArrayOf(resolvedX, resolvedY, resolvedZ)
        }
        return doubleArrayOf(lerpedX(currentTarget), targetY, lerpedZ(currentTarget))
    }

    /** AimAssistTargetingSubModule.resolveSnapPoint()。 */
    private fun resolveSnapPoint(player: EntityPlayerSP, currentTarget: Entity): DoubleArray {
        // Vape：player.A() + player.X()（插值脚部 + 眼高）
        val playerEyeY = lerpedY(player) + player.eyeHeight
        val box = currentTarget.entityBoundingBox
        val targetMinY = box.minY
        val targetMaxY = box.maxY
        val targetHeight = targetMaxY - targetMinY
        val targetCenterY = targetMinY + targetHeight * 0.65
        val airborneOffset = min(0.85, airFactor.toDouble())
        val eyeOffset = 0.1 + airborneOffset
        val eyeAlignedY = max(targetMinY + 0.01, min(targetMaxY - 0.01, playerEyeY - eyeOffset))
        val centerBlend = max(0.0, min(1.0, airborneOffset / 0.55))
        var targetY = eyeAlignedY + (targetCenterY - eyeAlignedY) * centerBlend
        targetY = max(targetMinY + 0.01, min(targetMaxY - 0.01, targetY))
        if (targetAreaClosest) {
            // closest 点 Y 参考保持现状（player 眼位，对应 Vape RotationUtil.T 的眼位语义）
            val closestPoint = closestPointOnBox(player.posX, player.posY + player.eyeHeight, player.posZ, box)
            var closestY = max(targetMinY + 0.01, min(targetMaxY - 0.01, closestPoint[1] - eyeOffset))
            closestY += (targetCenterY - closestY) * centerBlend
            closestY = max(targetMinY + 0.01, min(targetMaxY - 0.01, closestY))
            return doubleArrayOf(closestPoint[0], closestY, closestPoint[2])
        }
        return doubleArrayOf(lerpedX(currentTarget), targetY, lerpedZ(currentTarget))
    }

    /** AimAssistTargetingSubModule.updateAim()（旋转数学逐行对应）。 */
    private fun updateAim() {
        val currentTarget = target ?: return
        val player = mc.thePlayer ?: return
        val yawSnapEnabled = horizontalSpeed > 20f
        val pitchSnapEnabled = aimVertically && verticalSpeed > 20f
        var snapYaw = yawSnapEnabled && yawSnapped
        var snapPitch = pitchSnapEnabled && pitchSnapped
        if (currentTarget.isDead) {
            reset()
            return
        }
        val nowNanos = System.nanoTime()
        val deltaTime = if (!initialized || lastFrameNanos == 0L) {
            DEFAULT_DELTA_TIME
        } else {
            max(0.008333334f, min(0.12f, (nowNanos - lastFrameNanos) / 1.0E9f))
        }
        lastFrameNanos = nowNanos

        val resolvedAimPoint = resolveAimTarget(player, currentTarget)
        val resolvedAimX = resolvedAimPoint[0]
        val resolvedAimY = resolvedAimPoint[1]
        val resolvedAimZ = resolvedAimPoint[2]
        val targetMotionX = currentTarget.motionX
        val targetMotionY = currentTarget.motionY
        val targetMotionZ = currentTarget.motionZ
        val relativeMotionX = targetMotionX - player.motionX
        val relativeMotionY = targetMotionY - player.motionY
        val relativeMotionZ = targetMotionZ - player.motionZ
        val targetLeadX = targetMotionX + relativeMotionX * 0.08
        val targetLeadY = targetMotionY + relativeMotionY * 0.1
        val targetLeadZ = targetMotionZ + relativeMotionZ * 0.08
        if (!aimPointInitialized) {
            aimX = resolvedAimX
            aimY = resolvedAimY
            aimZ = resolvedAimZ
            leadX = targetLeadX
            leadY = targetLeadY
            leadZ = targetLeadZ
            aimPointInitialized = true
        }
        val targetHorizontalSpeed = sqrt(targetMotionX * targetMotionX + targetMotionZ * targetMotionZ)
        val relativeHorizontalSpeed = sqrt(relativeMotionX * relativeMotionX + relativeMotionZ * relativeMotionZ)
        val targetDistance = player.getDistanceToEntity(currentTarget).toDouble()
        val baseAimSmoothing = if (targetAreaClosest) 0.3 else 0.28
        val aimSmoothing = max(0.08, min(0.75, baseAimSmoothing + min(0.35, relativeHorizontalSpeed * 0.5)))
        val leadMotionScale = targetHorizontalSpeed + relativeHorizontalSpeed * 0.25
        val leadSmoothing = max(0.12, min(0.68, 0.18 + min(0.42, leadMotionScale * 0.72)))
        val frameScale = max(0.45, min(2.4, deltaTime * 60.0))
        val aimBlend = 1.0 - Math.pow(1.0 - aimSmoothing, frameScale)
        val leadBlend = 1.0 - Math.pow(1.0 - leadSmoothing, frameScale)
        aimX += (resolvedAimX - aimX) * aimBlend
        aimY += (resolvedAimY - aimY) * aimBlend
        aimZ += (resolvedAimZ - aimZ) * aimBlend
        leadX += (targetLeadX - leadX) * leadBlend
        leadY += (targetLeadY - leadY) * leadBlend
        leadZ += (targetLeadZ - leadZ) * leadBlend

        val aimLagX = resolvedAimX - aimX
        val aimLagZ = resolvedAimZ - aimZ
        val horizontalAimLag = sqrt(aimLagX * aimLagX + aimLagZ * aimLagZ)
        val maximumAimLag = 0.3 + targetHorizontalSpeed * 1.3 + relativeHorizontalSpeed * 0.4
        if (horizontalAimLag > maximumAimLag) {
            aimX = resolvedAimX
            aimY = resolvedAimY
            aimZ = resolvedAimZ
            leadX = targetLeadX
            leadY = targetLeadY
            leadZ = targetLeadZ
        }

        var leadAmount = 0.35 + targetDistance * 0.045 + targetHorizontalSpeed * 0.95 +
                min(0.18, relativeHorizontalSpeed * 0.12)
        leadAmount = max(0.1, min(1.05, leadAmount))
        val distanceLeadScale = max(0.0, min(1.0, (targetDistance - 0.8) / 2.5))
        leadAmount *= 0.3 + 0.7 * distanceLeadScale
        leadAmount = max(0.05, leadAmount)
        // Vape：player.c()/Z()/A()+X()（插值玩家坐标）
        val playerX = lerpedX(player)
        val playerZ = lerpedZ(player)
        val playerEyeY = lerpedY(player) + player.eyeHeight
        var measuredVerticalVelocity = 0f
        if (initialized && lastEyeY != 0.0) {
            measuredVerticalVelocity = ((playerEyeY - lastEyeY) / deltaTime).toFloat()
        }
        verticalVelocity += (measuredVerticalVelocity - verticalVelocity) * 0.65f
        lastEyeY = playerEyeY
        if (player.onGround) {
            lastGroundEyeY = playerEyeY
            airFactor *= 0.35f
        } else {
            if (lastGroundEyeY == 0.0) {
                lastGroundEyeY = playerEyeY
            }
            val airborneHeight = max(0.0, playerEyeY - lastGroundEyeY)
            val velocityAirFactor = min(0.7, max(0.0, verticalVelocity.toDouble()) * 0.34).toFloat()
            val heightAirFactor = min(0.82, airborneHeight * 0.58).toFloat()
            airFactor = max(airFactor * 0.92f, max(velocityAirFactor, heightAirFactor))
        }

        var adjustedAimX = aimX
        var adjustedAimZ = aimZ
        val verticalAimDelta = aimY - playerEyeY
        val verticalOffsetScale = max(0.0, min(1.0, abs(verticalAimDelta) / 0.7))
        val verticalLeadAmount = min(leadAmount, 0.7 + targetDistance * 0.04)
        val verticalLeadScale = 0.28 + 0.52 * verticalOffsetScale
        var verticalLead = leadY * verticalLeadAmount * verticalLeadScale
        val verticalLeadLimit = 0.16 + targetDistance * 0.055
        verticalLead = max(-verticalLeadLimit, min(verticalLeadLimit, verticalLead))
        var adjustedAimY = aimY + verticalLead
        if (snapYaw) {
            adjustedAimX = resolvedAimX
            adjustedAimZ = resolvedAimZ
        }
        if (snapPitch) {
            adjustedAimY = resolvedAimY
        }
        val aimDeltaX = adjustedAimX - playerX
        val aimDeltaZ = adjustedAimZ - playerZ
        val aimDeltaY = adjustedAimY - playerEyeY
        val horizontalAimDistance = sqrt(aimDeltaX * aimDeltaX + aimDeltaZ * aimDeltaZ)
        var targetYaw = (Math.toDegrees(atan2(aimDeltaZ, aimDeltaX)) - 90.0).toFloat()
        var targetPitch = (-Math.toDegrees(atan2(aimDeltaY, max(horizontalAimDistance, 1.0E-4)))).toFloat()
        if (initialized) {
            val yawTargetChange = abs(wrapAngleTo180(targetYaw - lastTargetYaw))
            val pitchTargetChange = abs(wrapAngleTo180(targetPitch - lastTargetPitch))
            val abruptChangeThreshold = if (targetAreaClosest) 20f else 12f
            val maximumTargetChange = max(yawTargetChange, pitchTargetChange)
            val abruptChangeFactor = max(0f, min(1f, (maximumTargetChange - abruptChangeThreshold) / 50f))
            overshoot = max(overshoot, abruptChangeFactor)
            if (abruptChangeFactor > 0.3f) {
                aimStrength *= 0.3f
                aimX = resolvedAimX
                aimY = resolvedAimY
                aimZ = resolvedAimZ
            }
            val yawRateScale = 1f + min(2f, yawTargetChange / 60f)
            val pitchRateScale = 1f + min(2f, pitchTargetChange / 60f)
            var maximumYawRate = (120f + (relativeHorizontalSpeed * 700.0).toFloat()) * yawRateScale
            var maximumPitchRate = (95f + (abs(leadY) * 550.0).toFloat()) * pitchRateScale
            val viewYawDifference = abs(wrapAngleTo180(targetYaw - player.rotationYaw))
            val wideTurnScale = smoothStep(10f, 35f, viewYawDifference)
            maximumYawRate *= 1f + wideTurnScale * 1.5f
            maximumYawRate = max(90f, min(1080f, maximumYawRate))
            maximumPitchRate = max(70f, min(500f, maximumPitchRate))
            var yawStep = wrapAngleTo180(targetYaw - lastTargetYaw)
            var pitchStep = wrapAngleTo180(targetPitch - lastTargetPitch)
            if (!snapYaw) {
                yawStep = max(-maximumYawRate * deltaTime, min(maximumYawRate * deltaTime, yawStep))
            }
            if (!snapPitch) {
                pitchStep = max(-maximumPitchRate * deltaTime, min(maximumPitchRate * deltaTime, pitchStep))
            }
            targetYaw = lastTargetYaw + yawStep
            targetPitch = lastTargetPitch + pitchStep
        }
        val overshootDecay = Math.pow(0.02, deltaTime.toDouble()).toFloat()
        overshoot *= overshootDecay
        if (overshoot < 0.01f) {
            overshoot = 0f
        }
        val overshootMultiplier = 1f + 3f * overshoot
        val playerYaw = player.rotationYaw
        val playerPitch = player.rotationPitch
        var yawError = wrapAngleTo180(targetYaw - playerYaw)
        var pitchError = wrapAngleTo180(targetPitch - playerPitch)
        if (!aimVertically) {
            pitchError = 0f
        }
        val absoluteYawError = abs(yawError)
        val absolutePitchError = abs(pitchError)
        val combinedAngleError =
            sqrt(absoluteYawError * absoluteYawError + absolutePitchError * absolutePitchError)
        yawSnapped = shouldSnap(yawSnapEnabled, yawSnapped, absoluteYawError)
        pitchSnapped = shouldSnap(pitchSnapEnabled, pitchSnapped, absolutePitchError)
        snapYaw = yawSnapEnabled && yawSnapped
        snapPitch = pitchSnapEnabled && pitchSnapped
        var desiredAimStrength = 1f - smoothStep(1.5f, 8f, combinedAngleError)
        if (initialized) {
            val yawClosingSpeed = -(absoluteYawError - abs(lastYawDiff)) / deltaTime
            val closingAdjustment = max(-0.3f, min(0.3f, yawClosingSpeed / 20f))
            desiredAimStrength += closingAdjustment
            desiredAimStrength = max(0f, min(1f, desiredAimStrength))
        }
        val aimStrengthBlend = if (desiredAimStrength > aimStrength) {
            max(0.01f, min(0.25f, deltaTime * 3f))
        } else {
            max(0.05f, min(0.8f, deltaTime * 20f))
        }
        aimStrength += (desiredAimStrength - aimStrength) * aimStrengthBlend
        val currentAimStrength = aimStrength

        var smoothedTargetYawRate = 0f
        var smoothedTargetPitchRate = 0f
        var playerYawRate = 0f
        var playerPitchRate = 0f
        if (initialized) {
            val targetYawRate = wrapAngleTo180(targetYaw - lastTargetYaw) / deltaTime
            val targetPitchRate = wrapAngleTo180(targetPitch - lastTargetPitch) / deltaTime
            playerYawRate = wrapAngleTo180(playerYaw - lastPlayerYaw) / deltaTime
            playerPitchRate = wrapAngleTo180(playerPitch - lastPlayerPitch) / deltaTime
            val accelerationBlend = max(0.05f, min(0.45f, deltaTime * 12f))
            yawAccel += (targetYawRate - yawAccel) * accelerationBlend
            pitchAccel += (targetPitchRate - pitchAccel) * accelerationBlend
            smoothedTargetYawRate = yawAccel
            smoothedTargetPitchRate = pitchAccel
        }
        val horizontalSpeed = this.horizontalSpeed * 0.75f
        val verticalSpeed = this.verticalSpeed * 0.75f
        val horizontalSpeedFactor = max(0f, min(1f, (horizontalSpeed - 10f) / 90f))
        val verticalSpeedFactor = max(0f, min(1f, (verticalSpeed - 10f) / 90f))
        if (Math.signum(yawError) != Math.signum(lastYawDiff) && abs(yawError) > 0.1f && abs(lastYawDiff) > 0.1f) {
            yawBias *= 0.3f
        }
        if (Math.signum(pitchError) != Math.signum(lastPitchDiff) && abs(pitchError) > 0.1f && abs(lastPitchDiff) > 0.1f) {
            pitchBias *= 0.3f
        }
        val squaredAimStrength = currentAimStrength * currentAimStrength
        yawBias += yawError * deltaTime * squaredAimStrength * (1f - horizontalSpeedFactor)
        pitchBias += pitchError * deltaTime * squaredAimStrength * (1f - verticalSpeedFactor)
        val biasRetention = 1f - (1f - currentAimStrength) * max(0f, min(0.5f, deltaTime * 5f))
        yawBias *= biasRetention
        pitchBias *= biasRetention
        val yawBiasLimit = 15f * (1f - horizontalSpeedFactor * 0.9f)
        val pitchBiasLimit = 10f * (1f - verticalSpeedFactor * 0.9f)
        yawBias = max(-yawBiasLimit, min(yawBiasLimit, yawBias))
        pitchBias = max(-pitchBiasLimit, min(pitchBiasLimit, pitchBias))

        val yawErrorVelocity = if (initialized) (yawError - lastYawDiff) / deltaTime else 0f
        val pitchErrorVelocity = if (initialized) (pitchError - lastPitchDiff) / deltaTime else 0f
        val velocityBlend = 0.15f
        yawVelocity = yawVelocity * (1f - velocityBlend) + yawErrorVelocity * velocityBlend
        pitchVelocity = pitchVelocity * (1f - velocityBlend) + pitchErrorVelocity * velocityBlend

        val flickThreshold = if (targetAreaClosest) 1.5f else 0.5f
        val yawSign = Math.signum(yawError)
        yawFlickTicks = if (yawSign != lastYawSign && abs(yawError) > flickThreshold) {
            min(yawFlickTicks + 1f, 8f)
        } else {
            max(0f, yawFlickTicks - deltaTime * 3f)
        }
        lastYawSign = yawSign
        val pitchSign = Math.signum(pitchError)
        pitchFlickTicks = if (pitchSign != lastPitchSign && abs(pitchError) > flickThreshold) {
            min(pitchFlickTicks + 1f, 8f)
        } else {
            max(0f, pitchFlickTicks - deltaTime * 3f)
        }
        lastPitchSign = pitchSign
        val yawFlickFactor = max(0f, min(1f, yawFlickTicks / 5f))
        val pitchFlickFactor = max(0f, min(1f, pitchFlickTicks / 5f))

        val limitedHorizontalSpeed = min(horizontalSpeed, 10f)
        val limitedVerticalSpeed = min(verticalSpeed, 10f)
        var horizontalGainInput = (limitedHorizontalSpeed - 1f) / 9f
        var verticalGainInput = (limitedVerticalSpeed - 1f) / 9f
        horizontalGainInput *= horizontalGainInput
        verticalGainInput *= verticalGainInput
        val horizontalGainScale = 0.15f + 0.85f * max(0f, min(1f, horizontalGainInput))
        val verticalGainScale = 0.15f + 0.85f * max(0f, min(1f, verticalGainInput))
        var yawErrorGain = lerp(currentAimStrength, 8f, 2.5f + limitedHorizontalSpeed * 0.15f) * horizontalGainScale
        var pitchErrorGain = lerp(currentAimStrength, 7f, 2.2f + limitedVerticalSpeed * 0.13f) * verticalGainScale
        var yawBiasGain = lerp(currentAimStrength, 0.15f, 0.8f + limitedHorizontalSpeed * 0.04f) * horizontalGainScale
        val pitchBiasGain =
            lerp(currentAimStrength, 0.12f, 0.65f + limitedVerticalSpeed * 0.035f) * verticalGainScale
        var yawVelocityGain = lerp(currentAimStrength, 0.08f, 0.25f) * horizontalGainScale
        var pitchVelocityGain = lerp(currentAimStrength, 0.06f, 0.2f) * verticalGainScale
        val targetYawRateGain = (0.85f + limitedHorizontalSpeed * 0.015f) * horizontalGainScale
        val targetPitchRateGain = (0.82f + limitedVerticalSpeed * 0.013f) * verticalGainScale
        val playerYawCompensation = lerp(currentAimStrength, 0.1f, 0.3f)
        val playerPitchCompensation = lerp(currentAimStrength, 0.08f, 0.25f)
        yawErrorGain *= 1f - 0.6f * yawFlickFactor
        yawVelocityGain *= 1f + 2f * yawFlickFactor
        pitchErrorGain *= 1f - 0.6f * pitchFlickFactor
        pitchVelocityGain *= 1f + 2f * pitchFlickFactor

        var yawRate = yawErrorGain * yawError + yawBiasGain * yawBias + yawVelocityGain * yawVelocity +
                targetYawRateGain * smoothedTargetYawRate - playerYawCompensation * playerYawRate
        var pitchRate = 0f
        if (aimVertically) {
            pitchRate = pitchErrorGain * pitchError + pitchBiasGain * pitchBias +
                    pitchVelocityGain * pitchVelocity + targetPitchRateGain * smoothedTargetPitchRate -
                    playerPitchCompensation * playerPitchRate
        } else {
            pitchBias = 0f
            pitchVelocity = 0f
        }
        if (!snapPitch) {
            pitchRate += computePitchDrift(playerPitch, deltaTime, nowNanos)
        }
        var strafeMultiplier = 1f
        val strafeInput = player.movementInput.moveStrafe
        if (strafeIncrease && abs(strafeInput) > 0.01f) {
            val targetToRight = yawError > 0f
            val strafingAway = targetToRight && strafeInput < 0f || !targetToRight && strafeInput > 0f
            if (strafingAway) {
                strafeMultiplier = 1.15f
            }
        }
        yawRate *= strafeMultiplier

        val wideYawScale = smoothStep(8f, 40f, absoluteYawError)
        val wideTurnMultiplier = 1f + wideYawScale * 2.5f
        val yawBaseLimit = (22f + limitedHorizontalSpeed * 15f) * horizontalGainScale * overshootMultiplier * wideTurnMultiplier
        val pitchBaseLimit = (18f + limitedVerticalSpeed * 13f) * verticalGainScale * overshootMultiplier
        val yawMotionLimit = (abs(smoothedTargetYawRate) * 0.4f + 18f) * (0.35f + horizontalGainScale * 0.65f) * wideTurnMultiplier
        val pitchMotionLimit = (abs(smoothedTargetPitchRate) * 0.38f + 14f) * (0.35f + verticalGainScale * 0.65f)
        val maximumYawOutput = min(400f * overshootMultiplier * wideTurnMultiplier, max(yawBaseLimit, yawMotionLimit))
        val maximumPitchOutput = min(300f * overshootMultiplier, max(pitchBaseLimit, pitchMotionLimit))
        yawRate = max(-maximumYawOutput, min(maximumYawOutput, yawRate))
        pitchRate = max(-maximumPitchOutput, min(maximumPitchOutput, pitchRate))

        val distanceScale = smoothStep(0.5f, 3f, targetDistance.toFloat())
        val wideTurnBaseScale = lerp(wideYawScale, 0.15f, 0.65f)
        val yawDistanceMultiplier = lerp(
            currentAimStrength,
            wideTurnBaseScale + (1f - wideTurnBaseScale) * distanceScale,
            0.4f + 0.6f * distanceScale,
        )
        val pitchDistanceMultiplier = lerp(currentAimStrength, 0.2f + 0.8f * distanceScale, 0.45f + 0.55f * distanceScale)
        yawRate *= yawDistanceMultiplier
        pitchRate *= pitchDistanceMultiplier
        val noiseElapsedSeconds = (nowNanos - noiseStartNanos) / 1.0E9f
        val highFrequencyYawNoise = (sin(noiseElapsedSeconds.toDouble() * 62.83) * 0.4 +
                sin(noiseElapsedSeconds * 47.12) * 0.25 +
                sin(noiseElapsedSeconds * 78.54) * 0.15).toFloat()
        val highFrequencyPitchNoise = (sin(noiseElapsedSeconds.toDouble() * 56.55 + 1.3) * 0.35 +
                sin(noiseElapsedSeconds * 43.98 + 0.7) * 0.2 +
                sin(noiseElapsedSeconds * 72.26 + 2.1) * 0.12).toFloat()
        val mediumFrequencyYawNoise = (sin(noiseElapsedSeconds.toDouble() * 12.57) * 0.8 +
                sin(noiseElapsedSeconds * 7.85) * 0.5).toFloat()
        val mediumFrequencyPitchNoise = (sin(noiseElapsedSeconds.toDouble() * 10.47 + 0.9) * 0.6 +
                sin(noiseElapsedSeconds * 5.65 + 1.8) * 0.4).toFloat()
        val lowFrequencyYawNoise = (sin(noiseElapsedSeconds.toDouble() * 1.26) * 0.3).toFloat()
        val lowFrequencyPitchNoise = (sin(noiseElapsedSeconds.toDouble() * 0.94 + 0.5) * 0.2).toFloat()
        val noiseStrength = 0.15f + 0.85f * currentAimStrength
        val speedNoiseScale = 0.5f + 0.5f * (1f - horizontalGainInput)
        val yawNoise = (highFrequencyYawNoise + mediumFrequencyYawNoise + lowFrequencyYawNoise) *
                noiseStrength * speedNoiseScale * 1.5f
        val pitchNoise = (highFrequencyPitchNoise + mediumFrequencyPitchNoise + lowFrequencyPitchNoise) *
                noiseStrength * speedNoiseScale
        if (!snapYaw) {
            yawRate += yawNoise
        }
        if (aimVertically && !snapPitch) {
            pitchRate += pitchNoise
        }

        val yawFrameDelta = yawRate * deltaTime
        val pitchFrameDelta = pitchRate * deltaTime
        val sensitivity = mc.gameSettings.mouseSensitivity
        val sensitivityBase = sensitivity * 0.6f + 0.2f
        val sensitivityScale = sensitivityBase * sensitivityBase * sensitivityBase * 8f
        val mouseAngleUnit = sensitivityScale * 0.15f
        if (mouseAngleUnit > 1.0E-5f) {
            val yawVelocityUnits = yawFrameDelta / mouseAngleUnit
            val pitchVelocityUnits = pitchFrameDelta / mouseAngleUnit
            val pitchBlendFactor = if (aimVertically) verticalSpeedFactor else 0f
            if (snapYaw) {
                pendingYaw = 0f
            }
            if (snapPitch) {
                pendingPitch = 0f
            }
            if (!snapYaw) {
                if (horizontalSpeedFactor > 0f) {
                    val targetYawUnits = yawError / mouseAngleUnit
                    var yawCorrection = targetYawUnits - pendingYaw
                    val maximumYawCorrection = horizontalSpeed * 2f
                    yawCorrection = max(-maximumYawCorrection, min(maximumYawCorrection, yawCorrection))
                    pendingYaw += yawVelocityUnits * (1f - horizontalSpeedFactor) + yawCorrection * horizontalSpeedFactor
                } else {
                    pendingYaw += yawVelocityUnits
                }
            }
            if (!snapPitch) {
                if (pitchBlendFactor > 0f) {
                    val targetPitchUnits = if (aimVertically) pitchError / mouseAngleUnit else 0f
                    var pitchCorrection = targetPitchUnits - pendingPitch
                    val maximumPitchCorrection = verticalSpeed * 2f
                    pitchCorrection = max(-maximumPitchCorrection, min(maximumPitchCorrection, pitchCorrection))
                    pendingPitch += pitchVelocityUnits * (1f - pitchBlendFactor) + pitchCorrection * pitchBlendFactor
                } else {
                    pendingPitch += pitchVelocityUnits
                }
            }
        }
        if (!initialized) {
            initialized = true
        }
        lastYawDiff = yawError
        lastPitchDiff = pitchError
        lastTargetYaw = targetYaw
        lastTargetPitch = targetPitch
        lastPlayerYaw = playerYaw
        lastPlayerPitch = playerPitch
    }

    /** AimAssistTargetingSubModule.computePitchDrift()：弹簧 + 阻尼的自然漂移（deg/s，输出前限幅）。 */
    private fun computePitchDrift(playerPitch: Float, deltaTime: Float, nowNanos: Long): Float {
        val strength = 0.65f + 0.35f * aimStrength
        if (driftNextNanos == 0L || nowNanos >= driftNextNanos) {
            val randomAmplitude = lerp(strength, 0.05f, 0.15f)
            val pitchCorrection = when {
                playerPitch > 22f -> -0.18f
                playerPitch < -22f -> 0.18f
                else -> 0f
            }
            driftTarget = (random.nextFloat() * 2f - 1f) * randomAmplitude + pitchCorrection
            driftTarget = max(-0.5f, min(0.5f, driftTarget))
            val intervalMillis = 300L + random.nextInt(420).toLong()
            driftNextNanos = nowNanos + intervalMillis * 1000000L
        }
        val springStrength = lerp(strength, 2f, 5f)
        val damping = Math.pow(0.04f.toDouble(), deltaTime.toDouble()).toFloat()
        driftVelocity += (driftTarget - driftPos) * springStrength * deltaTime
        driftVelocity *= damping
        driftPos += driftVelocity * deltaTime
        val positionLimit = lerp(strength, 0.45f, 0.8f)
        if (driftPos > positionLimit) {
            driftPos = positionLimit
            driftVelocity = min(0f, driftVelocity)
        } else if (driftPos < -positionLimit) {
            driftPos = -positionLimit
            driftVelocity = max(0f, driftVelocity)
        }
        driftNoise += (random.nextFloat() * 2f - 1f - driftNoise) * max(0.02f, min(0.18f, deltaTime * 5f))
        val elapsedSeconds = (nowNanos - noiseStartNanos) / 1.0E9f
        val noise = (sin(elapsedSeconds.toDouble() * 8.7 + 0.4) * 0.35 +
                sin(elapsedSeconds * 13.1 + 2.2) * 0.22 +
                sin(elapsedSeconds * 19.6 + 1.1) * 0.12 +
                (driftNoise * 0.3f).toDouble()).toFloat()
        val restoringForce = -driftPos * lerp(strength, 1.4f, 3f)
        val output = driftVelocity * 0.25f + restoringForce + noise * lerp(strength, 0.35f, 0.9f)
        val pitchLimitScale = 1f - 0.85f * smoothStep(72f, 88f, abs(playerPitch))
        val outputLimit = lerp(strength, 0.25f, 0.55f) * pitchLimitScale
        return max(-outputLimit, min(outputLimit, output))
    }

    /** AimAssistTargetingSubModule.shouldSnap()。 */
    private fun shouldSnap(enabled: Boolean, currentlySnapped: Boolean, angleDifference: Float): Boolean {
        if (!enabled) {
            return false
        }
        return if (currentlySnapped) {
            angleDifference <= SNAP_EXIT_THRESHOLD
        } else {
            angleDifference <= SNAP_ENTER_THRESHOLD
        }
    }

    /** AimAssistTargetingSubModule.reset()。 */
    private fun reset() {
        pendingYaw = 0f
        pendingPitch = 0f
        yawSnapped = false
        pitchSnapped = false
        yawBias = 0f
        pitchBias = 0f
        yawVelocity = 0f
        pitchVelocity = 0f
        lastYawDiff = 0f
        lastPitchDiff = 0f
        lastTargetYaw = 0f
        lastTargetPitch = 0f
        yawAccel = 0f
        pitchAccel = 0f
        lastPlayerYaw = 0f
        lastPlayerPitch = 0f
        initialized = false
        lastFrameNanos = 0L
        aimPointInitialized = false
        aimX = 0.0
        aimY = 0.0
        aimZ = 0.0
        leadX = 0.0
        leadY = 0.0
        leadZ = 0.0
        aimStrength = 0f
        yawFlickTicks = 0f
        pitchFlickTicks = 0f
        lastYawSign = 0f
        lastPitchSign = 0f
        overshoot = 0f
        lastEyeY = 0.0
        lastGroundEyeY = 0.0
        verticalVelocity = 0f
        airFactor = 0f
        predictionInitialized = false
        predictedX = 0.0
        predictedY = 0.0
        predictedZ = 0.0
        noiseStartNanos = System.nanoTime()
        driftPos = 0f
        driftVelocity = 0f
        driftTarget = 0f
        driftNoise = 0f
        driftNextNanos = 0L
    }

    /**
     * AimAssistTargetingSubModule.onPreRenderTick()（每帧）：把 pending 鼠标步数 × gcd 应用到
     * 相机；snap 生效时直接把相机拉到 resolveSnapPoint 解析出的绝对角。
     */
    fun applyFrame(player: EntityPlayerSP) {
        if (mc.theWorld == null || target == null) {
            return
        }
        val yawSnapEnabled = horizontalSpeed > 20f
        val pitchSnapEnabled = aimVertically && verticalSpeed > 20f
        val snapYaw = yawSnapEnabled && yawSnapped
        val snapPitch = pitchSnapEnabled && pitchSnapped
        // snap 时 Math.round（整步对齐），否则 (int) 截断（亚步进平滑）
        val yawSteps = if (snapYaw) Math.round(pendingYaw) else pendingYaw.toInt()
        val pitchSteps = if (snapPitch) Math.round(pendingPitch) else pendingPitch.toInt()
        val remainingYaw = if (snapYaw) 0f else pendingYaw - yawSteps
        val remainingPitch = if (snapPitch) 0f else pendingPitch - pitchSteps
        val sensitivity = mc.gameSettings.mouseSensitivity
        val sensitivityBase = sensitivity * 0.6f + 0.2f
        val sensitivityScale = sensitivityBase * sensitivityBase * sensitivityBase * 8f
        val gcd = sensitivityScale * 0.15f
        // Vape：mouseDelta = wrap(target − view) / 0.15（snap 时），等价于把相机直接转到目标角
        var yawDelta = yawSteps * gcd
        var pitchDelta = pitchSteps * gcd
        if (snapYaw || snapPitch) {
            val snapPoint = resolveSnapPoint(player, target!!)
            val deltaX = snapPoint[0] - lerpedX(player)
            val deltaZ = snapPoint[2] - lerpedZ(player)
            val deltaY = snapPoint[1] - (lerpedY(player) + player.eyeHeight)
            val horizontalDistance = sqrt(deltaX * deltaX + deltaZ * deltaZ)
            val targetYaw = (Math.toDegrees(atan2(deltaZ, deltaX)) - 90.0).toFloat()
            val targetPitch = (-Math.toDegrees(atan2(deltaY, max(horizontalDistance, 1.0E-4)))).toFloat()
            if (snapYaw) {
                yawDelta = wrapAngleTo180(targetYaw - player.rotationYaw)
            }
            if (snapPitch) {
                pitchDelta = targetPitch - player.rotationPitch
            }
        }
        applyMouseDelta(player, yawDelta, pitchDelta)
        pendingYaw = remainingYaw
        pendingPitch = remainingPitch
    }
}

/** AimAssistTargetingSubModule.smoothStep()。 */
private fun smoothStep(edgeStart: Float, edgeEnd: Float, value: Float): Float {
    val normalized = max(0f, min(1f, (value - edgeStart) / (edgeEnd - edgeStart)))
    return normalized * normalized * (3f - 2f * normalized)
}

/** AimAssistTargetingSubModule.lerp()。 */
private fun lerp(factor: Float, start: Float, end: Float) = start + factor * (end - start)

/**
 * Kiss 模式的忠实移植（Vape AimAssistKissSubModule，KissClient AutoAim）。
 *
 * - New：目标角速度前馈 + 二阶弹簧（omega² 与 2·omega）积分出 yaw/pitch 角速度与角度，
 *   带 deadzone 与 predict 预判；
 * - Old：角度差 / Smooth 平滑，pitch 侧做距离/速度自适应平滑、EMA 与 deadzone，
 *   并叠加 0.01° 的自然漂移。
 * 两者最后都按鼠标灵敏度 GCD 对齐（offGridJitter 可叠加非网格抖动）再写回玩家朝向。
 *
 * 目标搜索（findTarget / targetMode / range / fov / optimalRange / single 锁定）不移植，
 * 目标实体由 Aimbot 每 tick 提供的 [currentTarget] 充当。
 */
class VapeKissAimEngine {
    private companion object {
        const val MAX_LOST_TICKS = 20
        const val MAX_NEW_LOST_FRAMES = 30
        const val MAX_TARGET_ANG_VEL = 540f
        const val MAX_TARGET_JUMP = 2.0
        const val MAX_FRAME_DT = 0.1
        const val Y_PREDICT_ALPHA = 0.3
        const val NATURAL_OFFSET = 0.01
    }

    // ---- 设置镜像（Aimbot 每 tick 同步，范围/默认值照抄 Vape） ----
    var aimModeNew = true
    var aimX = 0f
    var aimY = 0.85f
    var aimZ = 0f
    var smooth = 20f
    var pitchSmooth = 12f
    var yPredict = 0.6f
    var yEmaAlpha = 0.25f
    var yDeadzone = 0.5f
    var newResponse = 12f
    var newFeedforward = 0.6f
    var newPredict = 1f
    var newDeadzone = 0.1f
    var offGridJitter = 0f
    var requireMouseDown = true
    var alwaysRun = false
    var checkBlockBreak = false

    private val canAimGate = AimAssistCanAimGate().apply { checkBlockBreak = false }

    /** Aimbot 每 tick 提供的目标（Vape findTarget 的替代输入）。 */
    @Volatile
    var currentTarget: Entity? = null

    private var yStateInitialized = false
    private var lastTargetY = 0.0
    private var targetVelocityY = 0.0
    private var smoothedPitchTarget = Float.NaN
    private var targetLostTicks = 0
    private var lastKnownVelocityY = 0.0
    private var curOffYaw = 0.0
    private var curOffPitch = 0.0
    private var tgtOffYaw = 0.0
    private var tgtOffPitch = 0.0
    private var offTimer = 0

    private var newInit = false
    private var newAimTargetObject: Any? = null
    private var lastNewTargetPoint: Vec3? = null
    private var lastNewTargetNanos = 0L
    private var lastNewDesiredNanos = 0L
    private var lastNewDesiredYaw = 0f
    private var lastNewDesiredPitch = 0f
    private var newYaw = 0f
    private var newPitch = 0f
    private var newYawVel = 0f
    private var newPitchVel = 0f
    private var newTargetLostFrames = 0
    private var lastNewFrameNanos = 0L
    private var lastNewFrameDt = 0f

    fun onModuleDisabled() {
        currentTarget = null
        resetState()
    }

    private fun canAim(): Boolean {
        canAimGate.checkBlockBreak = checkBlockBreak
        return canAimGate.canAim()
    }

    /** AimAssistKissSubModule.onPreRenderTick()（每帧，Vape Kiss 无 worker 线程）。 */
    fun frameTick() {
        if (mc.theWorld == null) {
            return
        }
        val player = mc.thePlayer ?: return
        if (!alwaysRun && mc.currentScreen != null) {
            return
        }
        if (!canAim()) {
            resetState()
            return
        }
        val attackDown = mc.gameSettings.keyBindAttack.isKeyDown
        if (requireMouseDown && !attackDown) {
            resetState()
            return
        }

        // 目标实体 = Aimbot 现有的目标选择（每 tick 提供），死亡即视为丢失（对应 findTarget 的死亡过滤）
        val found = currentTarget?.takeIf { !it.isDead }
        if (found == null) {
            if (!aimModeNew) {
                handleTargetLost(player)
            } else {
                handleNewTargetLost()
            }
            return
        }
        targetLostTicks = 0

        val eye = eyePosition(player)
        var targetPoint = getTargetPoint(found)
        val currentYaw = player.rotationYaw
        val currentPitch = player.rotationPitch
        if (aimModeNew) {
            if (newAimTargetObject !== found) {
                newAimTargetObject = found
                lastNewTargetPoint = null
                lastNewDesiredNanos = 0L
            }
            runNewAim(targetPoint, currentYaw, currentPitch)
        } else {
            runOldAim(found, targetPoint, eye, currentYaw, currentPitch)
        }
    }

    private fun eyePosition(player: EntityPlayerSP) = Vec3(player.posX, player.posY + player.eyeHeight, player.posZ)

    /** Kiss getTargetPoint：目标点 = 实体坐标 + Aim X/Y/Z × 碰撞箱宽高。 */
    private fun getTargetPoint(candidate: Entity): Vec3 {
        val height = candidate.height
        val box = candidate.entityBoundingBox
        val width = box.maxX - box.minX
        return Vec3(candidate.posX + aimX * width, candidate.posY + aimY * height, candidate.posZ + aimZ * width)
    }

    // ------------------------------------------------------------------ Old mode

    private fun runOldAim(living: Entity, targetPoint: Vec3, eye: Vec3, currentYaw: Float, currentPitch: Float) {
        val rot = rotationTo(eye, targetPoint)
        val yawDelta = wrapDegrees(rot[0] - currentYaw)
        updateNaturalOffset()
        val targetYaw = currentYaw + ((yawDelta + curOffYaw) / max(smooth.toDouble(), 1.0)).toFloat()
        val targetPitch = computeOptimizedPitch(living, targetPoint, eye, currentPitch)
        applyRotation(targetYaw, targetPitch)
    }

    private fun computeOptimizedPitch(living: Entity, targetPoint: Vec3, eye: Vec3, currentPitch: Float): Float {
        val targetY = targetPoint.yCoord
        if (yStateInitialized) {
            val deltaY = targetY - lastTargetY
            targetVelocityY = targetVelocityY * (1.0 - Y_PREDICT_ALPHA) + deltaY * 20.0 * Y_PREDICT_ALPHA
        } else {
            yStateInitialized = true
        }
        lastTargetY = targetY
        val predictedY = targetY + targetVelocityY * yPredict / 20.0
        val rawPitchTarget = rotationTo(eye, Vec3(targetPoint.xCoord, predictedY, targetPoint.zCoord))[1]
        val dynamicSmooth = computeDynamicPitchSmooth(living)
        val smoothPitch = currentPitch + ((rawPitchTarget - currentPitch) / max(dynamicSmooth, 1.0)).toFloat()
        if (smoothedPitchTarget.isNaN()) {
            smoothedPitchTarget = currentPitch
        }
        val alpha = yEmaAlpha.toDouble()
        smoothedPitchTarget = (smoothedPitchTarget * (1.0 - alpha) + smoothPitch * alpha).toFloat()
        val deadzone = yDeadzone.toDouble()
        val pitchDiff = smoothedPitchTarget - currentPitch
        return if (abs(pitchDiff) < deadzone) currentPitch else smoothedPitchTarget + curOffPitch.toFloat()
    }

    private fun computeDynamicPitchSmooth(living: Entity): Double {
        val base = pitchSmooth.toDouble()
        val player = mc.thePlayer
        val distance = player?.getDistanceToEntity(living)?.toDouble() ?: 0.0
        val distanceFactor = when {
            distance < 5.0 -> 0.8
            distance > 20.0 -> 1.2
            else -> 0.8 + (distance - 5.0) / 15.0 * 0.4
        }
        val absVelY = abs(targetVelocityY)
        val speedFactor = if (absVelY > 1.0) max(0.6, 1.0 - (absVelY - 1.0) * 0.1) else 1.0
        return base * distanceFactor * speedFactor
    }

    private fun updateNaturalOffset() {
        if (--offTimer <= 0) {
            tgtOffYaw = -NATURAL_OFFSET + Math.random() * 2.0 * NATURAL_OFFSET
            tgtOffPitch = -NATURAL_OFFSET + Math.random() * 2.0 * NATURAL_OFFSET
            offTimer = 20 + (Math.random() * 15.0).toInt()
        }
        curOffYaw += (tgtOffYaw - curOffYaw) * 0.1
        curOffPitch += (tgtOffPitch - curOffPitch) * 0.1
    }

    private fun handleTargetLost(player: EntityPlayerSP) {
        if (++targetLostTicks == 1) {
            lastKnownVelocityY = targetVelocityY
            smoothedPitchTarget = player.rotationPitch
        } else if (targetLostTicks > MAX_LOST_TICKS) {
            resetState()
        } else {
            smoothedPitchTarget = smoothedPitchTarget * 0.95f + player.rotationPitch * 0.05f
        }
    }

    // ------------------------------------------------------------------ New mode

    private fun handleNewTargetLost() {
        ++newTargetLostFrames
        lastNewTargetPoint = null
        lastNewDesiredNanos = 0L
        newYawVel *= 0.5f
        newPitchVel *= 0.5f
        if (newTargetLostFrames > MAX_NEW_LOST_FRAMES) {
            newInit = false
        }
    }

    private fun runNewAim(targetPointIn: Vec3, currentYaw: Float, currentPitch: Float) {
        newTargetLostFrames = 0
        var targetPoint = targetPointIn
        val now = System.nanoTime()
        val elapsed = max((now - lastNewFrameNanos) / 1.0E9, 0.0)
        val gapFrame = elapsed > 0.05 && lastNewFrameDt < 0.05f
        lastNewFrameDt = elapsed.toFloat()
        if (gapFrame) {
            newYaw = currentYaw
            newPitch = currentPitch
            newYawVel = 0f
            newPitchVel = 0f
        }
        val dt = if (newInit) (if (gapFrame) 1.0 / 60.0 else min(elapsed, MAX_FRAME_DT)) else 1.0 / 60.0
        lastNewFrameNanos = now
        val eye = eyePosition(mc.thePlayer ?: return)
        val lastPoint = lastNewTargetPoint
        if (lastPoint != null) {
            val targetDt = max((now - lastNewTargetNanos) / 1.0E9, 1.0E-6)
            val vx = (targetPoint.xCoord - lastPoint.xCoord) / targetDt
            val vy = (targetPoint.yCoord - lastPoint.yCoord) / targetDt
            val vz = (targetPoint.zCoord - lastPoint.zCoord) / targetDt
            val predict = newPredict.toDouble()
            if (predict > 0.0 && targetPoint.distanceTo(lastPoint) <= MAX_TARGET_JUMP) {
                targetPoint = Vec3(
                    targetPoint.xCoord + vx * predict * 0.05,
                    targetPoint.yCoord + vy * predict * 0.05,
                    targetPoint.zCoord + vz * predict * 0.05,
                )
            }
        }
        lastNewTargetPoint = targetPoint
        lastNewTargetNanos = now

        val desired = rotationTo(eye, targetPoint)
        if (!newInit) {
            newYaw = currentYaw
            newPitch = currentPitch
            newYawVel = 0f
            newPitchVel = 0f
            newInit = true
            lastNewDesiredYaw = desired[0]
            lastNewDesiredPitch = desired[1]
            lastNewDesiredNanos = now
            return
        }
        var targetAngVelYaw = 0f
        var targetAngVelPitch = 0f
        if (lastNewDesiredNanos != 0L) {
            val desiredDt = max((now - lastNewDesiredNanos) / 1.0E9, 1.0E-6)
            targetAngVelYaw = clamp(wrapDegrees(desired[0] - lastNewDesiredYaw) / desiredDt.toFloat(), -MAX_TARGET_ANG_VEL, MAX_TARGET_ANG_VEL)
            targetAngVelPitch = clamp((desired[1] - lastNewDesiredPitch) / desiredDt.toFloat(), -MAX_TARGET_ANG_VEL, MAX_TARGET_ANG_VEL)
        }
        lastNewDesiredYaw = desired[0]
        lastNewDesiredPitch = desired[1]
        lastNewDesiredNanos = now

        val deadzone = newDeadzone
        var deltaYaw = wrapDegrees(desired[0] - newYaw)
        var deltaPitch = desired[1] - newPitch
        if (abs(deltaYaw) < deadzone) {
            deltaYaw = 0f
        }
        if (abs(deltaPitch) < deadzone) {
            deltaPitch = 0f
        }
        val omega = max(0.5, newResponse.toDouble())
        val omega2 = omega * omega
        val feedforward = newFeedforward
        val feedYaw = targetAngVelYaw * feedforward
        val feedPitch = targetAngVelPitch * feedforward
        val accelYaw = (omega2 * deltaYaw - 2.0 * omega * (newYawVel - feedYaw)).toFloat()
        val accelPitch = (omega2 * deltaPitch - 2.0 * omega * (newPitchVel - feedPitch)).toFloat()
        newYawVel += accelYaw * dt.toFloat()
        newPitchVel += accelPitch * dt.toFloat()
        newYaw = wrapDegrees(newYaw + newYawVel * dt.toFloat())
        newPitch = clamp(newPitch + newPitchVel * dt.toFloat(), -90f, 90f)
        applyRotation(newYaw, newPitch)
    }

    // ------------------------------------------------------------------ helpers

    /** Kiss rotationTo：eye → point 的 yaw/pitch。 */
    private fun rotationTo(from: Vec3, to: Vec3): FloatArray {
        val dx = to.xCoord - from.xCoord
        val dy = to.yCoord - from.yCoord
        val dz = to.zCoord - from.zCoord
        val distXZ = sqrt(dx * dx + dz * dz)
        val yaw = (Math.toDegrees(atan2(dz, dx)) - 90.0).toFloat()
        val pitch = (-Math.toDegrees(atan2(dy, distXZ))).toFloat()
        return floatArrayOf(yaw, pitch)
    }

    /** Kiss applyRotation：GCD 吸附 + 非网格抖动后按鼠标增量写回玩家朝向（同步 prevRotation）。 */
    private fun applyRotation(absoluteYaw: Float, absolutePitch: Float) {
        val player = mc.thePlayer ?: return
        val gcd = getFixedAngleDelta()
        val jitterFactor = offGridJitter.toDouble()
        val snappedYaw = snapAngle(absoluteYaw, gcd) + gcdJitter(gcd, jitterFactor)
        var snappedPitch = snapAngle(absolutePitch, gcd) + gcdJitter(gcd, jitterFactor)
        snappedPitch = clamp(snappedPitch, -90f, 90f)
        // 等价 Vape 的 applyTrackedMouseDelta 路径：按鼠标增量写入并同步上一帧渲染朝向，
        // 相机才会真正跟着转（直接 setLocalPlayerRotation 只改逻辑朝向，看起来"没拽动视角"）
        val yawDelta = wrapDegrees(snappedYaw - player.rotationYaw)
        val pitchDelta = snappedPitch - player.rotationPitch
        applyMouseDelta(player, yawDelta, pitchDelta)
    }

    /** Kiss wrapDegrees。 */
    private fun wrapDegrees(degrees: Float): Float {
        var wrapped = degrees % 360f
        if (wrapped >= 180f) {
            wrapped -= 360f
        }
        if (wrapped < -180f) {
            wrapped += 360f
        }
        return wrapped
    }

    /** Kiss resetState()。 */
    private fun resetState() {
        yStateInitialized = false
        lastTargetY = 0.0
        targetVelocityY = 0.0
        smoothedPitchTarget = Float.NaN
        targetLostTicks = 0
        lastKnownVelocityY = 0.0
        newInit = false
        lastNewTargetPoint = null
        lastNewTargetNanos = 0L
        lastNewDesiredNanos = 0L
        newYawVel = 0f
        newPitchVel = 0f
        newTargetLostFrames = 0
        newAimTargetObject = null
        lastNewFrameNanos = 0L
        lastNewFrameDt = 0f
    }
}

// ------------------------------------------------------------------ Simple/Adaptive 共用的角度工具

/** RotationUtil.C(px, pz, viewYaw, tx, tz)：水平角差的绝对值（0..180）。 */
private fun horizontalAngleDifference(playerX: Double, playerZ: Double, viewYaw: Float, targetX: Double, targetZ: Double): Double {
    val yaw = angleFromDeltas(targetX - playerX, targetZ - playerZ)
    val difference = abs(yaw - viewYaw) % 360.0
    return if (difference > 180.0) 360.0 - difference else difference
}

/** RotationUtil.p(px, pz, viewYaw, tx, tz)：相对水平角 < 0 → 目标在左侧。 */
private fun isTargetOnLeft(playerX: Double, playerZ: Double, viewYaw: Float, targetX: Double, targetZ: Double): Boolean {
    val yaw = angleFromDeltas(targetX - playerX, targetZ - playerZ)
    val relative = wrapAngleTo180((yaw - viewYaw) % 360.0).toInt()
    return relative < 0
}

/** RotationUtil.H(player, x, y, z)：竖直角差（当前 pitch − 所需 pitch，基于脚部 Y，逐行保留）。 */
private fun verticalAngleDifference(player: EntityPlayerSP, targetX: Double, targetY: Double, targetZ: Double): Int {
    val deltaX = targetX - player.posX
    val deltaY = targetY - player.posY
    val deltaZ = targetZ - player.posZ
    val horizontalDistance = sqrt(deltaX * deltaX + deltaZ * deltaZ)
    val requiredPitch = (-(atan2(deltaY, horizontalDistance) * 180.0 / Math.PI)).toFloat()
    return wrapAngleTo180((player.rotationPitch - requiredPitch).toDouble()).toInt()
}

/** RotationUtil.a(player, target)：视角到目标的水平夹角（0..180，int 截断后比较，逐行保留）。 */
private fun viewAngleToTarget(player: EntityPlayerSP, target: Entity): Int {
    val yaw = angleFromDeltas(target.posX - player.posX, target.posZ - player.posZ)
    val difference = (abs(yaw - player.rotationYaw) % 360.0).toInt()
    return if (difference > 180) 360 - difference else difference
}
