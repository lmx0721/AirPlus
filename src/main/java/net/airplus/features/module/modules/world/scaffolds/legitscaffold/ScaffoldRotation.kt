/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

import net.airplus.event.GameLoopEvent
import net.airplus.event.GameTickEvent
import net.airplus.event.Listenable
import net.airplus.event.handler
import net.airplus.features.module.modules.render.FreeCam
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.client.MinecraftInstance.Companion.mc as staticMc
import net.airplus.utils.timing.TimerUtils
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.client.gui.GuiScreen
import net.minecraft.util.MathHelper
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Vape v4 旋转托管基础设施的忠实移植（MouseRotationController / FixedRotationController /
 * PointRotationController / RotationManager / PlayerMouseRotationApplier）。
 *
 * 旋转以「鼠标步长」为单位推进，并按 GCD（sens^3 * 1.2 度/步）量化后直接落到真实视角，
 * 驱动时机与 Vape 一致：
 * - [GameTickEvent]（≈ EventPreTick LOWEST）：每 tick 保底 round(50 * sensScale) 次更新；
 * - [GameLoopEvent]（≈ EventPreRenderTick）：按流逝毫秒 * timerSpeed * sensScale 追加更新。
 */
fun applyTrackedMouseDelta(yawDelta: Float, pitchDelta: Float) {
    val player = staticMc.thePlayer ?: return
    val trackedYaw = player.rotationYaw
    val trackedPitch = player.rotationPitch
    player.rotationYaw = trackedYaw + yawDelta * 0.15f
    player.rotationPitch = (trackedPitch - pitchDelta * 0.15f).coerceIn(-90f, 90f)
    player.prevRotationPitch += player.rotationPitch - trackedPitch
    player.prevRotationYaw += player.rotationYaw - trackedYaw
}

open class MouseRotationController : MinecraftInstance {

    var speed = 1f
    var tolerance = 3f
    var retainAfterCompletion = false
    var pendingYawDelta = 0f
    var pendingPitchDelta = 0f

    var complete = false
        private set

    fun setComplete(value: Boolean) {
        complete = value
    }

    open fun updateYaw(): Boolean = true

    open fun updatePitch(): Boolean = true

    open fun update(player: EntityPlayerSP?, screen: GuiScreen?) {
        if (player == null || screen != null) {
            return
        }
        val yawComplete = updateYaw()
        val pitchComplete = updatePitch()
        if (yawComplete && pitchComplete && abs(pendingYawDelta) < 1f && abs(pendingPitchDelta) < 1f) {
            complete = true
        }
    }

    fun applyPendingMovement(screen: GuiScreen?) {
        val yawSteps = pendingYawDelta.toInt()
        val pitchSteps = pendingPitchDelta.toInt()
        val remainingYaw = pendingYawDelta - yawSteps
        val remainingPitch = pendingPitchDelta - pitchSteps
        val mouseScale = ScaffoldRotationManager.mouseScale
        val yawDelta = yawSteps * mouseScale
        val pitchDelta = pitchSteps * mouseScale
        if (!FreeCam.handleEvents() && screen == null) {
            applyTrackedMouseDelta(yawDelta, pitchDelta * -1f)
        }
        pendingYawDelta = remainingYaw
        pendingPitchDelta = remainingPitch
    }

    protected fun getMouseScale() = ScaffoldRotationManager.mouseScale
}

open class FixedRotationController(targetYaw: Float, targetPitch: Float) : MouseRotationController() {
    var targetYaw: Float = targetYaw
        private set
    var targetPitch: Float = targetPitch
        private set
    var clampStepToRemaining = false
    var scaleAxesProportionally = false
    var linearAcceleration = false

    fun setTargetRotation(yaw: Float, pitch: Float) {
        targetYaw = yaw
        targetPitch = pitch
        setComplete(false)
    }

    private fun currentYaw(): Float = mc.thePlayer?.rotationYaw ?: 0f

    private fun currentPitch(): Float = mc.thePlayer?.rotationPitch ?: 0f

    override fun updateYaw(): Boolean {
        if (targetYaw == UNSET_ROTATION) {
            return true
        }
        val mouseScale = getMouseScale()
        val predictedYaw = currentYaw() + pendingYawDelta.toInt() * mouseScale * 0.15f
        val predictedPitch = currentPitch() - (-pendingPitchDelta).toInt() * mouseScale * 0.15f
        val yawError = MathHelper.wrapAngleTo180_double(((targetYaw - predictedYaw) % 360f).toDouble())
        val pitchError = MathHelper.wrapAngleTo180_double(((targetPitch - predictedPitch) % 360f).toDouble())
        val absoluteYawError = abs(yawError)
        if (!isOutsideTolerance(absoluteYawError)) {
            return true
        }
        var step = (speed * 0.25f).toDouble()
        val axisRatio = absoluteYawError / abs(pitchError)
        if (scaleAxesProportionally && axisRatio < 1.0) {
            step *= axisRatio
        }
        step = applyYawAcceleration(step, absoluteYawError)
        pendingYawDelta = addPendingStep(pendingYawDelta, yawError, step)
        return false
    }

    override fun updatePitch(): Boolean {
        if (targetPitch == UNSET_ROTATION) {
            return true
        }
        val rawPitch = currentPitch()
        val currentPitch = if (rawPitch == -90f) -89.99f else rawPitch
        val mouseScale = getMouseScale()
        val predictedYaw = currentYaw() + pendingYawDelta.toInt() * mouseScale * 0.15f
        val predictedPitch = currentPitch - (-pendingPitchDelta).toInt() * mouseScale * 0.15f
        val yawError = MathHelper.wrapAngleTo180_double(((targetYaw - predictedYaw) % 360f).toDouble())
        val pitchError = MathHelper.wrapAngleTo180_double(((targetPitch - predictedPitch) % 360f).toDouble())
        val absolutePitchError = abs(pitchError)
        if (!isOutsideTolerance(absolutePitchError)) {
            return true
        }
        var step = (speed * 0.25f).toDouble()
        val axisRatio = absolutePitchError / abs(yawError)
        if (scaleAxesProportionally && axisRatio < 1.0) {
            step *= axisRatio
        }
        step = applyPitchAcceleration(step, absolutePitchError)
        pendingPitchDelta = addPendingStep(pendingPitchDelta, pitchError, step)
        return false
    }

    protected fun isOutsideTolerance(absoluteError: Double): Boolean {
        val rotationPerStep = (getMouseScale() * 0.15f).toDouble()
        return Math.round(absoluteError / rotationPerStep) > maxOf(Math.round(tolerance / rotationPerStep), 0L)
    }

    protected fun applyYawAcceleration(step: Double, absoluteError: Double): Double {
        if (linearAcceleration) {
            return step + absoluteError * 0.05
        }
        return step
    }

    protected fun applyPitchAcceleration(step: Double, absoluteError: Double): Double {
        if (linearAcceleration) {
            return step + absoluteError * 0.05
        }
        return step
    }

    protected fun addPendingStep(pendingDelta: Float, error: Double, step: Double): Float {
        if (!clampStepToRemaining) {
            return if (error > 0.0) pendingDelta + step.toFloat() else pendingDelta - step.toFloat()
        }
        val remainingSteps = abs(error / (getMouseScale() * 0.15f).toDouble())
        val appliedStep = minOf(step, remainingSteps)
        return if (error > 0.0) pendingDelta + appliedStep.toFloat() else pendingDelta - appliedStep.toFloat()
    }

    companion object {
        const val UNSET_ROTATION = -999f
    }
}

/**
 * Vape PointRotationController：以世界坐标点为目标，每次 update 重算目标旋转。
 * RotationVectorMath.H 语义（yaw: atan2(dx, -dz)，pitch: atan2(dy, 水平距离)），
 * normalizeYaw 且目标落后 >90° 时 pitch 直接取 90°（低头）。
 */
open class PointRotationController(
    protected var targetX: Double,
    protected var targetY: Double,
    protected var targetZ: Double,
) : FixedRotationController(
    staticMc.thePlayer?.rotationYaw ?: 0f,
    staticMc.thePlayer?.rotationPitch ?: 0f,
) {
    private var normalizeYaw = true

    init {
        val (yaw, pitch) = calculateTargetRotation()
        setTargetRotation(yaw, pitch)
    }

    fun setTarget(x: Double, y: Double, z: Double) {
        targetX = x
        targetY = y
        targetZ = z
    }

    protected fun calculateTargetRotation(): Pair<Float, Float> {
        val player = mc.thePlayer ?: return 0f to 0f
        val dx = player.posX - targetX
        val dy = (player.posY + player.getEyeHeight()) - targetY
        val dz = player.posZ - targetZ
        val yaw = atan2(dx, -dz)
        val horizontal = sqrt(dx * dx + dz * dz)
        var pitch = atan2(dy, horizontal)
        if (normalizeYaw && abs(MathHelper.wrapAngleTo180_double(yaw * 180.0 / Math.PI - player.rotationYaw)) > 90.0) {
            pitch = Math.PI / 2
        }
        return (yaw * 180.0 / Math.PI).toFloat() to (pitch * 180.0 / Math.PI).toFloat()
    }

    protected fun updateTargetRotation() {
        val (yaw, pitch) = calculateTargetRotation()
        setTargetRotation(yaw, pitch)
    }

    override fun update(player: EntityPlayerSP?, screen: GuiScreen?) {
        if (player != null && screen == null) {
            updateTargetRotation()
        }
        super.update(player, screen)
    }
}

/**
 * Vape ScaffoldPointRotationController：先重算点位目标与 pitch；
 * 当玩家与放置点的相对位置满足朝向条件后，按方向速度推进 yaw。
 */
class ScaffoldPointRotationController(
    targetX: Double,
    targetY: Double,
    targetZ: Double,
    private val direction: Int,
    private val placementPosition: DoubleArray,
) : PointRotationController(targetX, targetY, targetZ) {

    private var speedInitialized = false

    override fun update(player: EntityPlayerSP?, screen: GuiScreen?) {
        if (screen != null) {
            return
        }
        updateTargetRotation()
        updatePitch()
        val facing = LegitScaffold.getFacingForDirection(direction)
        if (LegitScaffold.isFacingPlacementBehind(facing, placementPosition)) {
            if (!speedInitialized) {
                speed = LegitScaffold.getDirectionRotationSpeed(direction)
                speedInitialized = true
            }
            updateYaw()
        }
    }
}

object ScaffoldRotationManager : Listenable, MinecraftInstance {

    var activeController: MouseRotationController? = null
        private set

    private var controllerUpdateAccumulator = 0.0
    private var controllerUpdatesThisTick = 0
    private val controllerUpdateTimer = TimerUtils()

    val mouseScale: Float
        get() {
            val base = mc.gameSettings.mouseSensitivity * 0.6f + 0.2f
            return base * base * base * 8f
        }

    fun sensitivityTimeScale(): Float {
        val base = mc.gameSettings.mouseSensitivity * 0.6f + 0.2f
        val currentScale = base * base * base * 8f
        val referenceBase = 0.5f
        val referenceScale = referenceBase * referenceBase * referenceBase * 8f
        return referenceScale / currentScale
    }

    fun setController(controller: MouseRotationController) {
        if (activeController === controller) {
            return
        }
        activeController = controller
    }

    fun releaseController(controller: MouseRotationController) {
        val active = activeController ?: return
        if (active === controller) {
            active.retainAfterCompletion = false
            active.setComplete(true)
        }
    }

    fun isControllerUpdating(): Boolean {
        val controller = activeController ?: return false
        return !controller.complete
    }

    private fun resetControllerUpdateState() {
        controllerUpdateAccumulator = 0.0
        controllerUpdatesThisTick = 0
        controllerUpdateTimer.reset()
    }

    private fun advanceControllerUpdates(updateCount: Double) {
        val player = mc.thePlayer
        val screen = mc.currentScreen
        controllerUpdateAccumulator += updateCount
        val wholeUpdates = Math.round(controllerUpdateAccumulator)
        var index = 0
        while (index < wholeUpdates) {
            val controller = activeController ?: break
            try {
                controller.update(player, screen)
                controller.applyPendingMovement(screen)
            } catch (_: Exception) {
            }
            controllerUpdatesThisTick++
            index++
        }
        controllerUpdateAccumulator -= wholeUpdates.toDouble()
    }

    init {
        // Vape EventPreTick(LOWEST)：每 tick 保底 round(50 * sensScale) 次控制器更新。
        // 注意：AirPlus 事件按 priority 降序派发（数值大者先执行），
        // 对应 Vape 的 LOWEST 最先执行语义需使用 Byte.MAX_VALUE。
        handler<GameTickEvent>(priority = Byte.MAX_VALUE) {
            val player = mc.thePlayer
            if (activeController == null || player == null) {
                activeController = null
                resetControllerUpdateState()
                return@handler
            }
            if (activeController!!.complete && !activeController!!.retainAfterCompletion) {
                activeController = null
            }
            if (activeController == null) {
                resetControllerUpdateState()
                return@handler
            }
            controllerUpdateTimer.reset()
            val targetUpdates = Math.round(50f * sensitivityTimeScale()).toDouble()
            val remainingUpdates = maxOf(targetUpdates - controllerUpdatesThisTick, 0.0)
            advanceControllerUpdates(remainingUpdates)
            controllerUpdatesThisTick = 0
        }
        // Vape EventPreRenderTick：按流逝时间追加控制器更新（帧率驱动）
        handler<GameLoopEvent> {
            val player = mc.thePlayer
            if (activeController == null || player == null) {
                activeController = null
                resetControllerUpdateState()
                return@handler
            }
            if (activeController!!.complete && !activeController!!.retainAfterCompletion) {
                activeController = null
            }
            if (activeController == null) {
                resetControllerUpdateState()
                return@handler
            }
            val timerSpeed = mc.timer.timerSpeed.toDouble()
            val elapsedGameMillis = controllerUpdateTimer.getTime().toDouble() * timerSpeed
            controllerUpdateTimer.reset()
            val scaledUpdates = elapsedGameMillis * sensitivityTimeScale()
            advanceControllerUpdates(scaledUpdates)
        }
    }
}
