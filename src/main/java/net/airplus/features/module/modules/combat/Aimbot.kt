/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.combat

import net.airplus.event.EventState
import net.airplus.event.MotionEvent
import net.airplus.event.Render3DEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.features.module.modules.player.Reach
import net.airplus.utils.attack.EntityUtils.isSelected
import net.airplus.utils.extensions.*
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.rotation.RotationUtils.currentRotation
import net.airplus.utils.rotation.RotationUtils.isFaced
import net.airplus.utils.rotation.RotationUtils.performAngleChange
import net.airplus.utils.rotation.RotationUtils.rotationDifference
import net.airplus.utils.rotation.RotationUtils.searchCenter
import net.airplus.utils.rotation.RotationUtils.toRotation
import net.airplus.utils.rotation.vape.AimAssistWorkerThread
import net.airplus.utils.rotation.vape.VapeAdaptiveAimEngine
import net.airplus.utils.rotation.vape.VapeKissAimEngine
import net.airplus.utils.rotation.vape.VapeSimpleAimEngine
import net.airplus.utils.simulation.SimulatedPlayer
import net.airplus.utils.timing.MSTimer
import net.minecraft.entity.Entity
import java.util.*
import kotlin.math.atan

object Aimbot : Module("Aimbot", Category.COMBAT) {

    private val modeValue = choices("Mode", arrayOf("Legacy", "Simple", "Adaptive", "Kiss"), "Legacy")
    private val mode: String by modeValue

    // ---- Vape AimAssist 旋转模式（Simple / Adaptive / Kiss）的模式专属设置 ----
    // 对照 Vape 子模块引用的 AimAssist 公共数值设置（范围/默认值照抄），
    // 未选择对应模式时通过 isSupported 隐藏；Legacy 模式下不显示任何一项。
    // Simple 子模块引用的公共设置（Horizontal/Vertical speed、Aim vertically、
    // Strafe increase、Target area、Distance、Check block break、Require mouse down、
    // Always run）；maxAngle 只被目标选择 isValidTarget 引用，随目标选择不移植。
    private val simpleHorizontalSpeed by float("SimpleHorizontalSpeed", 5f, 1f..10f) { mode == "Simple" }
    private val simpleVerticalSpeed by float("SimpleVerticalSpeed", 5f, 1f..10f) { mode == "Simple" && simpleAimVertically }
    private val simpleAimVertically by boolean("SimpleAimVertically", false) { mode == "Simple" }
    private val simpleStrafeIncrease by boolean("SimpleStrafeIncrease", false) { mode == "Simple" }
    private val simpleTargetArea by choices("SimpleTargetArea", arrayOf("Center", "Closest"), "Center") { mode == "Simple" }
    private val simpleDistance by float("SimpleDistance", 5f, 1f..8f) { mode == "Simple" }
    private val simpleCheckBlockBreak by boolean("SimpleCheckBlockBreak", false) { mode == "Simple" }
    private val simpleRequireMouseDown by boolean("SimpleRequireMouseDown", true) { mode == "Simple" }
    private val simpleAlwaysRun by boolean("SimpleAlwaysRun", false) { mode == "Simple" }

    // Adaptive 子模块引用的同一批公共设置（独立镜像，仅 Adaptive 模式可见）。
    private val adaptiveHorizontalSpeed by float("AdaptiveHorizontalSpeed", 5f, 1f..10f) { mode == "Adaptive" }
    private val adaptiveVerticalSpeed by float("AdaptiveVerticalSpeed", 5f, 1f..10f) { mode == "Adaptive" && adaptiveAimVertically }
    private val adaptiveAimVertically by boolean("AdaptiveAimVertically", false) { mode == "Adaptive" }
    private val adaptiveStrafeIncrease by boolean("AdaptiveStrafeIncrease", false) { mode == "Adaptive" }
    private val adaptiveTargetArea by choices("AdaptiveTargetArea", arrayOf("Center", "Closest"), "Center") { mode == "Adaptive" }
    private val adaptiveDistance by float("AdaptiveDistance", 5f, 1f..8f) { mode == "Adaptive" }
    private val adaptiveCheckBlockBreak by boolean("AdaptiveCheckBlockBreak", false) { mode == "Adaptive" }
    private val adaptiveRequireMouseDown by boolean("AdaptiveRequireMouseDown", true) { mode == "Adaptive" }
    private val adaptiveAlwaysRun by boolean("AdaptiveAlwaysRun", false) { mode == "Adaptive" }

    // Kiss 子模块自带设置（New / Old 两套控制器各自只显示自己的调参项）。
    private val kissAimMode by choices("KissAimMode", arrayOf("New", "Old"), "New") { mode == "Kiss" }
    private val kissAimX by float("KissAimX", 0f, -0.5f..0.5f) { mode == "Kiss" }
    private val kissAimY by float("KissAimY", 0.85f, 0f..1f) { mode == "Kiss" }
    private val kissAimZ by float("KissAimZ", 0f, -0.5f..0.5f) { mode == "Kiss" }
    private val kissSmooth by float("KissSmooth", 20f, 1f..90f) { mode == "Kiss" && kissAimMode == "Old" }
    private val kissPitchSmooth by float("KissPitchSmooth", 12f, 1f..60f) { mode == "Kiss" && kissAimMode == "Old" }
    private val kissYPredict by float("KissYPredict", 0.6f, 0f..1f) { mode == "Kiss" && kissAimMode == "Old" }
    private val kissYEmaAlpha by float("KissYEmaAlpha", 0.25f, 0.05f..1f) { mode == "Kiss" && kissAimMode == "Old" }
    private val kissYDeadzone by float("KissYDeadzone", 0.5f, 0f..3f) { mode == "Kiss" && kissAimMode == "Old" }
    private val kissNewResponse by float("KissNewResponse", 12f, 1f..50f) { mode == "Kiss" && kissAimMode == "New" }
    private val kissNewFeedforward by float("KissNewFeedforward", 0.6f, 0f..1f) { mode == "Kiss" && kissAimMode == "New" }
    private val kissNewPredict by float("KissNewPredict", 1f, 0f..3f) { mode == "Kiss" && kissAimMode == "New" }
    private val kissNewDeadzone by float("KissNewDeadzone", 0.1f, 0f..2f) { mode == "Kiss" && kissAimMode == "New" }
    private val kissOffGridJitter by float("KissOffGridJitter", 0f, 0f..1f) { mode == "Kiss" }
    private val kissRequireMouseDown by boolean("KissRequireMouseDown", true) { mode == "Kiss" }
    private val kissAlwaysRun by boolean("KissAlwaysRun", false) { mode == "Kiss" }
    private val kissCheckBlockBreak by boolean("KissCheckBlockBreak", false) { mode == "Kiss" }

    // ---- Vape AimAssist 旋转引擎（忠实移植见 utils/rotation/vape/AimAssistEngines.kt） ----
    private val simpleEngine = VapeSimpleAimEngine()
    private val adaptiveEngine = VapeAdaptiveAimEngine()
    private val kissEngine = VapeKissAimEngine()

    @Volatile
    private var simpleWorkerStarted = false

    @Volatile
    private var adaptiveWorkerStarted = false

    override fun onEnable() {
        // Vape 子模块 onEnable：为 Simple / Adaptive 各启动一个 1ms 节奏的 worker 线程
        //（Kiss 无 worker，整个流程每帧跑在 Render3DEvent 上）
        if (!simpleWorkerStarted) {
            simpleWorkerStarted = true
            AimAssistWorkerThread("Aimbot-AimAssist-Simple", { handleEvents() && mode == "Simple" }, simpleEngine::workerTick).start()
        }
        if (!adaptiveWorkerStarted) {
            adaptiveWorkerStarted = true
            AimAssistWorkerThread("Aimbot-AimAssist-Adaptive", { handleEvents() && mode == "Adaptive" }, adaptiveEngine::workerTick).start()
        }
    }

    override fun onDisable() {
        // Vape 子模块 onDisable：清空目标并重置旋转状态
        simpleEngine.onModuleDisabled()
        adaptiveEngine.onModuleDisabled()
        kissEngine.onModuleDisabled()
    }

    // ---- Legacy 旋转设置（仅 Legacy 模式显示；Range/FOV 供所有模式的目标搜索使用） ----
    private val range by float("Range", 4.4F, 1F..8F)
    private val horizontalAim by boolean("HorizontalAim", true) { mode == "Legacy" }
    private val verticalAim by boolean("VerticalAim", true) { mode == "Legacy" }
    private val legitimize by boolean("Legitimize", true) { mode == "Legacy" && (horizontalAim || verticalAim) }
    private val maxAngleChange by float("MaxAngleChange", 10f, 1F..180F) { mode == "Legacy" && (horizontalAim || verticalAim) }
    private val inViewMaxAngleChange by float("InViewMaxAngleChange", 35f, 1f..180f) { mode == "Legacy" && (horizontalAim || verticalAim) }
    private val generateSpotBasedOnDistance by boolean(
        "GenerateSpotBasedOnDistance", false
    ) { mode == "Legacy" && (horizontalAim || verticalAim) }
    private val predictClientMovement by int("PredictClientMovement", 2, 0..5) { mode == "Legacy" }
    private val predictEnemyPosition by float("PredictEnemyPosition", 1.5f, -1f..2f) { mode == "Legacy" }

    private val highestBodyPointToTargetValue = choices(
        "HighestBodyPointToTarget", arrayOf("Head", "Body", "Feet"), "Head"
    ) {
        mode == "Legacy" && verticalAim
    }.onChange { _, new ->
        val newPoint = RotationUtils.BodyPoint.fromString(new)
        val lowestPoint = RotationUtils.BodyPoint.fromString(lowestBodyPointToTarget)
        val coercedPoint = RotationUtils.coerceBodyPoint(newPoint, lowestPoint, RotationUtils.BodyPoint.HEAD)
        coercedPoint.displayName
    }

    private val highestBodyPointToTarget: String by highestBodyPointToTargetValue

    private val lowestBodyPointToTargetValue = choices(
        "LowestBodyPointToTarget", arrayOf("Head", "Body", "Feet"), "Feet"
    ) {
        mode == "Legacy" && verticalAim
    }.onChange { _, new ->
        val newPoint = RotationUtils.BodyPoint.fromString(new)
        val highestPoint = RotationUtils.BodyPoint.fromString(highestBodyPointToTarget)
        val coercedPoint = RotationUtils.coerceBodyPoint(newPoint, RotationUtils.BodyPoint.FEET, highestPoint)
        coercedPoint.displayName
    }

    private val lowestBodyPointToTarget: String by lowestBodyPointToTargetValue

    private val horizontalBodySearchRange by floatRange("HorizontalBodySearchRange", 0f..1f, 0f..1f) { mode == "Legacy" && horizontalAim }

    private val minRotationDifference by float("MinRotationDifference", 0f, 0f..2f) { mode == "Legacy" && (verticalAim || horizontalAim) }
    private val minRotationDifferenceResetTiming by choices(
        "MinRotationDifferenceResetTiming", arrayOf("OnStart", "Always"), "OnStart"
    ) { mode == "Legacy" && (verticalAim || horizontalAim) }

    private val fov by float("FOV", 180F, 1F..180F)
    // OnClick 在模式分发之前拦截 onMotion 的目标搜索（所有模式共用），保持全模式可见
    private val lock by boolean("Lock", true) { mode == "Legacy" && (horizontalAim || verticalAim) }
    private val onClick by boolean("OnClick", false) { horizontalAim || verticalAim }
    private val jitter by boolean("Jitter", false) { mode == "Legacy" }
    private val yawJitterMultiplier by float("JitterYawMultiplier", 1f, 0.1f..2.5f) { mode == "Legacy" }
    private val pitchJitterMultiplier by float("JitterPitchMultiplier", 1f, 0.1f..2.5f) { mode == "Legacy" }
    private val center by boolean("Center", false) { mode == "Legacy" }
    private val headLock by boolean("Headlock", false) { mode == "Legacy" && center && lock }
    private val headLockBlockHeight by float("HeadBlockHeight", -1f, -2f..0f) { mode == "Legacy" && headLock && center && lock }
    private val breakBlocks by boolean("BreakBlocks", true) { mode == "Legacy" }

    private val clickTimer = MSTimer()

    val onMotion = handler<MotionEvent> { event ->
        if (event.eventState != EventState.POST) return@handler

        val player = mc.thePlayer ?: return@handler
        val world = mc.theWorld ?: return@handler

        // Clicking delay
        if (mc.gameSettings.keyBindAttack.isKeyDown) clickTimer.reset()

        if (onClick && (clickTimer.hasTimePassed(150) || !mc.gameSettings.keyBindAttack.isKeyDown && AutoClicker.handleEvents())) {
            return@handler
        }

        // Search for the best enemy to target (single pass, no intermediate list;
        // the expensive line-of-sight raytrace is evaluated last)
        var bestEntity: Entity? = null
        var bestDistance = Double.MAX_VALUE

        for (it in world.loadedEntityList) {
            if (!Backtrack.runWithNearestTrackedDistance(it) {
                    isSelected(it, true) && player.getDistanceToEntityBox(it) <= range && rotationDifference(it) <= fov && player.canEntityBeSeen(it)
                }
            ) continue

            val distance = Backtrack.runWithNearestTrackedDistance(it) { player.getDistanceToEntityBox(it) }
            if (distance < bestDistance) {
                bestDistance = distance
                bestEntity = it
            }
        }

        val entity = bestEntity

        when (mode) {
            "Legacy" -> {
                val target = entity ?: return@handler

                // Should it always keep trying to lock on the enemy or just try to assist you?
                if (!lock && isFaced(target, range.toDouble())) return@handler

                val random = Random()

                if (Backtrack.runWithNearestTrackedDistance(target) { !findRotation(target, random) }) return@handler

                // Jitter
                // Some players do jitter on their mouses causing them to shake around. This is trying to simulate this behavior.
                if (jitter) {
                    if (random.nextBoolean()) {
                        player.fixedSensitivityYaw += ((random.nextGaussian() - 0.5f) * yawJitterMultiplier).toFloat()
                    }

                    if (random.nextBoolean()) {
                        player.fixedSensitivityPitch += ((random.nextGaussian() - 0.5f) * pitchJitterMultiplier).toFloat()
                    }
                }
            }
            "Simple" -> {
                syncSimpleEngine()
                simpleEngine.updateTarget(entity)
            }
            "Adaptive" -> {
                syncAdaptiveEngine()
                adaptiveEngine.updateTarget(entity)
            }
            "Kiss" -> {
                syncKissEngine()
                kissEngine.currentTarget = entity
            }
        }
    }

    /**
     * 每帧应用 Vape 模式的相机旋转：
     * - Simple / Adaptive：把 worker 累积的鼠标步数 × gcd 应用到相机（Vape 的 EventPreRenderTick）；
     * - Kiss：整个瞄准流程都在每帧事件里跑（Vape Kiss 子模块无 worker 线程）。
     */
    val onRender3D = handler<Render3DEvent> {
        when (mode) {
            "Simple" -> mc.thePlayer?.let { simpleEngine.applyFrame(it, RotationUtils.getFixedAngleDelta()) }
            "Adaptive" -> mc.thePlayer?.let { adaptiveEngine.applyFrame(it) }
            "Kiss" -> kissEngine.frameTick()
        }
    }

    /** 把 Simple 模式的设置镜像同步进引擎（Vape 子模块直接读父模块设置，等价输入）。 */
    private fun syncSimpleEngine() {
        simpleEngine.horizontalSpeed = simpleHorizontalSpeed
        simpleEngine.verticalSpeed = simpleVerticalSpeed
        simpleEngine.aimVertically = simpleAimVertically
        simpleEngine.strafeIncrease = simpleStrafeIncrease
        simpleEngine.checkBlockBreak = simpleCheckBlockBreak
        simpleEngine.distance = simpleDistance
        simpleEngine.targetAreaClosest = simpleTargetArea == "Closest"
        simpleEngine.requireMouseDown = simpleRequireMouseDown
        simpleEngine.alwaysRun = simpleAlwaysRun
    }

    /** 把 Adaptive 模式的设置镜像同步进引擎。 */
    private fun syncAdaptiveEngine() {
        adaptiveEngine.horizontalSpeed = adaptiveHorizontalSpeed
        adaptiveEngine.verticalSpeed = adaptiveVerticalSpeed
        adaptiveEngine.aimVertically = adaptiveAimVertically
        adaptiveEngine.strafeIncrease = adaptiveStrafeIncrease
        adaptiveEngine.checkBlockBreak = adaptiveCheckBlockBreak
        adaptiveEngine.distance = adaptiveDistance
        adaptiveEngine.targetAreaClosest = adaptiveTargetArea == "Closest"
        adaptiveEngine.requireMouseDown = adaptiveRequireMouseDown
        adaptiveEngine.alwaysRun = adaptiveAlwaysRun
    }

    /** 把 Kiss 模式的设置镜像同步进引擎。 */
    private fun syncKissEngine() {
        kissEngine.aimModeNew = kissAimMode == "New"
        kissEngine.aimX = kissAimX
        kissEngine.aimY = kissAimY
        kissEngine.aimZ = kissAimZ
        kissEngine.smooth = kissSmooth
        kissEngine.pitchSmooth = kissPitchSmooth
        kissEngine.yPredict = kissYPredict
        kissEngine.yEmaAlpha = kissYEmaAlpha
        kissEngine.yDeadzone = kissYDeadzone
        kissEngine.newResponse = kissNewResponse
        kissEngine.newFeedforward = kissNewFeedforward
        kissEngine.newPredict = kissNewPredict
        kissEngine.newDeadzone = kissNewDeadzone
        kissEngine.offGridJitter = kissOffGridJitter
        kissEngine.requireMouseDown = kissRequireMouseDown
        kissEngine.alwaysRun = kissAlwaysRun
        kissEngine.checkBlockBreak = kissCheckBlockBreak
    }

    private fun findRotation(entity: Entity, random: Random): Boolean {
        val player = mc.thePlayer ?: return false

        if (mc.playerController.isHittingBlock && breakBlocks) {
            return false
        }

        val prediction = entity.currPos.subtract(entity.prevPos).times(2 + predictEnemyPosition.toDouble())

        val boundingBox = entity.hitBox.offset(prediction)
        val (currPos, oldPos) = player.currPos to player.prevPos

        val simPlayer = SimulatedPlayer.fromClientPlayer(RotationUtils.modifiedInput)

        simPlayer.rotationYaw = (currentRotation ?: player.rotation).yaw

        repeat(predictClientMovement) {
            simPlayer.tick()
        }

        player.setPosAndPrevPos(simPlayer.pos)

        val playerRotation = player.rotation

        val destinationRotation = if (center) {
            toRotation(boundingBox.center, true)
        } else {
            searchCenter(
                boundingBox,
                generateSpotBasedOnDistance,
                outborder = false,
                predict = true,
                lookRange = range,
                attackRange = if (Reach.handleEvents()) Reach.combatReach else 3f,
                bodyPoints = listOf(highestBodyPointToTarget, lowestBodyPointToTarget),
                horizontalSearch = horizontalBodySearchRange
            )
        }

        if (destinationRotation == null) {
            player.setPosAndPrevPos(currPos, oldPos)
            return false
        }

        // look headLockBlockHeight higher
        if (headLock && center && lock) {
            val distance = player.getDistanceToEntityBox(entity)
            val playerEyeHeight = player.eyeHeight
            val blockHeight = headLockBlockHeight

            // Calculate the pitch offset needed to shift the view one block up
            val pitchOffset = Math.toDegrees(atan((blockHeight + playerEyeHeight) / distance)).toFloat()

            destinationRotation.pitch -= pitchOffset
        }

        // Figure out the best turn speed suitable for the distance and configured turn speed
        val rotationDiff = rotationDifference(playerRotation, destinationRotation)

        // is enemy visible to player on screen. Fov is about to be right with that you can actually see on the screen. Still not 100% accurate, but it is fast check.
        val supposedTurnSpeed = if (rotationDiff < mc.gameSettings.fovSetting) {
            inViewMaxAngleChange
        } else {
            maxAngleChange
        }

        val gaussian = random.nextGaussian()

        val realisticTurnSpeed = rotationDiff * ((supposedTurnSpeed + (gaussian - 0.5)) / 180)

        // Directly access performAngleChange since this module does not use RotationSettings
        val rotation = performAngleChange(
            player.rotation,
            destinationRotation,
            realisticTurnSpeed.toFloat(),
            legitimize = legitimize,
            minRotationDiff = minRotationDifference,
            minRotationDiffResetTiming = minRotationDifferenceResetTiming,
        )

        rotation.toPlayer(player, horizontalAim, verticalAim)

        player.setPosAndPrevPos(currPos, oldPos)

        return true
    }
}