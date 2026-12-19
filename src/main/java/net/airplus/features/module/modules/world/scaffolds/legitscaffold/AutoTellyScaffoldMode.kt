/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

import net.airplus.event.EventState
import net.airplus.event.GameLoopEvent
import net.airplus.event.GameTickEvent
import net.airplus.event.Listenable
import net.airplus.event.MovementInputEvent
import net.airplus.event.PacketEvent
import net.airplus.event.PostSprintUpdateEvent
import net.airplus.event.Render2DEvent
import net.airplus.event.Render3DEvent
import net.airplus.event.TickEndEvent
import net.airplus.event.WorldEvent
import net.airplus.event.handler
import net.airplus.features.module.Module
import net.airplus.features.module.ModuleManager
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.extensions.deferredPlacementCount
import net.airplus.utils.extensions.onPlayerRightClick
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationUtils
import net.minecraft.block.BlockSign
import net.minecraft.block.state.IBlockState
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.init.Blocks
import net.minecraft.item.ItemBlock
import net.minecraft.item.ItemStack
import net.minecraft.network.play.client.C02PacketUseEntity
import net.minecraft.network.play.client.C07PacketPlayerDigging
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement
import net.minecraft.network.play.client.C0BPacketEntityAction
import net.minecraft.network.play.server.S08PacketPlayerPosLook
import net.minecraft.network.play.server.S23PacketBlockChange
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing
import net.minecraft.util.MovingObjectPosition
import net.minecraft.util.Vec3
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.GL11
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * AutoLegitTelly 脚本的 Kotlin 移植：潜行低头对准边缘 → 准星变绿后按住右键并松开潜行激活，
 * 之后由脚本托管跳跃/后退/转向，逐块向下自动放置方块延长直线搭路。
 *
 * 事件映射（Vape 脚本 → AirPlus）：
 * onPreUpdate → GameTickEvent；onPostPlayerInput → MovementInputEvent；
 * onRenderTick → GameLoopEvent；onRenderWorld → Render3DEvent；drawActivatePrompt → Render2DEvent；
 * onPacketSent/onPacketReceived → PacketEvent；onWorldJoin → WorldEvent。
 */
class AutoTellyScaffoldMode : Listenable, MinecraftInstance, LegitScaffold.ModeLifecycle {

    override val parent: Listenable get() = LegitScaffold

    // ==================== 常量（照抄脚本） ====================

    private val yawCurve = floatArrayOf(
        91.68f, 98.88f, 78.94f, 37.45f, 1.61f, -21.69f, -33.98f,
        -35.80f, -34.64f, -33.85f, -33.06f, -31.55f, -29.26f, -26.65f,
        -24.19f, -21.07f, -18.84f, -17.06f, -8.87f, 2.61f, 41.94f,
    )
    private val pitchCurve = floatArrayOf(
        64.31f, 59.95f, 60.57f, 61.46f, 60.64f, 58.89f, 56.91f,
        56.63f, 58.65f, 61.63f, 64.20f, 66.74f, 68.69f, 70.64f,
        73.01f, 75.37f, 77.46f, 78.56f, 78.90f, 77.22f, 72.25f,
    )
    private val forwardCurve = floatArrayOf(
        1f, 1f, 0f, 0f, -1f, -1f, -1f,
        -1f, -1f, -1f, -1f, -1f, -1f, -1f,
        -1f, -1f, -1f, -1f, -1f, -1f, 1f,
    )
    private val strafeCurve = floatArrayOf(
        -1f, -1f, -1f, -1f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, -1f, -1f, -1f, -1f,
    )

    private val faceHitOffsets = doubleArrayOf(0.5, 0.25, 0.75, 0.15, 0.85)
    private val extendedFaceHitOffsets = doubleArrayOf(0.5, 0.25, 0.75, 0.15, 0.85, 0.35, 0.65, 0.05, 0.95)
    private val allowedPlaceFaces = intArrayOf(2, 3, 4, 5, 1)

    private val replaceableBlocks = arrayOf(
        "air", "water", "flowing_water", "lava", "flowing_lava", "fire", "tallgrass",
        "deadbush", "snow_layer", "double_plant", "vine",
    )
    private val experimentalReplaceableBlocks = arrayOf(
        "sapling", "yellow_flower", "red_flower", "brown_mushroom", "red_mushroom",
        "wheat", "carrots", "potatoes", "nether_wart", "reeds",
    )
    private val unplaceableExact = arrayOf(
        "snow_layer", "web", "sapling", "daylight_detector", "beacon", "banner",
        "end_portal_frame", "end_portal", "lever", "stone_button", "wooden_button",
        "skull", "cactus", "double_plant", "waterlily", "carpet", "tripwire_hook",
        "tallgrass", "yellow_flower", "red_flower", "flower_pot", "sign", "ladder",
        "torch", "redstone_torch", "unlit_redstone_torch", "gravel", "clay", "sand",
        "soul_sand", "chest", "trapped_chest", "ender_chest", "furnace", "lit_furnace",
        "jukebox", "enchanting_table", "dropper", "dispenser", "hopper", "anvil",
        "noteblock", "crafting_table", "mob_spawner", "brewing_stand", "bed",
    )
    private val unplaceableContains = arrayOf(
        "stairs", "slab", "fence", "pane", "rail", "door", "torch", "pumpkin",
        "flower", "sapling", "banner", "button", "skull", "web", "carpet",
        "cactus", "sign", "mushroom",
    )
    private val interactableTypes = arrayOf(
        "BlockTrapDoor", "BlockDoor", "BlockContainer", "BlockJukebox", "BlockFenceGate",
        "BlockChest", "BlockEnderChest", "BlockEnchantmentTable", "BlockBrewingStand",
        "BlockBed", "BlockDropper", "BlockDispenser", "BlockHopper", "BlockAnvil",
        "BlockNote", "BlockWorkhorse", "BlockWorkbench", "BlockFurnace", "BlockBeacon",
        "BlockMobSpawner", "BlockDaylightDetector", "BlockCommandBlock", "BlockStandingSign",
        "BlockWallSign", "BlockSkull",
    )

    private val sensitivityQuantum = 0.03404715
    private val yawNudgePattern = intArrayOf(0, 1, -1, 2, -2)
    private val activationAcrossMin = 0.38
    private val activationAcrossMax = 0.65
    private val activationHeightMin = 0.25
    private val activationHeightMax = 0.75
    private val activationYawTolerance = 2.0f

    // ==================== 状态 ====================

    private var armed = false
    private var running = false
    private var activatePromptAt = 0L
    private var promptBrokeAt = 0L
    private var promptAlpha = 0f
    private var promptFadeLastAt = 0L
    private var promptFadeRgb = 0xFF5555
    private var hitboxLastPos: IntArray? = null
    private var hitboxLastFace = -1
    private var activationMovementHeld = false
    private var antiSwayTapUsed = false
    private val cancelledGhostBlocks = HashSet<String>()
    private var tellyAutoPlaceWindow = false
    private var autoPlaceDebugActive = false
    private var safeWalkStateCaptured = false
    private var safeWalkWasEnabled = false

    private var setupTick = 0
    private var cyclePhase = 19
    private var baseYaw = 0f
    private var travelX = 0
    private var travelZ = 0
    private var antiSwayLane = 0.0
    private var antiSwayYawOffset = 0f
    private var bridgeLaneBlock = 0
    private var bridgeStartProgress = 0
    private var latestStraightPlacedPos: IntArray? = null
    private var firstTellyPlacementPending = false
    private var adaptiveAimValid = false
    private var adaptiveAimYaw = 0f
    private var adaptiveAimPitch = 0f
    private var adaptiveAimUpdatedAt = 0L
    private var takeoverDetectionAt = 0L
    private var takeoverCameraValid = false
    private var takeoverCameraYaw = 0f
    private var takeoverCameraPitch = 0f
    private var takeoverAccumulated = 0f
    private var takeoverLastFrameAt = 0L
    private var freezeLastTickAt = 0L

    private var ignoreForwardUntilRelease = false
    private var ignoreBackUntilRelease = false
    private var ignoreLeftUntilRelease = false
    private var ignoreRightUntilRelease = false
    private var ignoreJumpUntilRelease = false
    private var ignoreSneakUntilRelease = false
    private var ignoreSprintUntilRelease = false

    private var rotationActive = false
    private var rotationStartedAt = 0L
    private var rotationDuration = 50L
    private var rotationStartYaw = 0f
    private var rotationStartPitch = 0f
    private var rotationTargetYaw = 0f
    private var rotationTargetPitch = 0f
    private var scriptedRotationYaw = 0f
    private var scriptedRotationPitch = 0f
    private var rotationStepCounter = 0

    // 脚本自身按键状态（用于识别“玩家手动按键”）
    private var holdForward = false
    private var holdBack = false
    private var holdLeft = false
    private var holdRight = false
    private var holdJump = false
    private var holdSprint = false

    // 自动放置状态
    private var currentClientTick = Int.MIN_VALUE
    private var placementEvaluationTick = Int.MIN_VALUE
    private var lastPlacementAttemptTick = Int.MIN_VALUE
    private var lastSuccessfulPlaceTick = Int.MIN_VALUE
    private var forceSuppressTick = Int.MIN_VALUE
    private var totalC08Counter = 0L
    private var c08CounterAtTickBoundary = 0L
    private var hasLastSentServerPos = false
    private var lastSentServerPosX = 0.0
    private var lastSentServerPosY = 0.0
    private var lastSentServerPosZ = 0.0
    private var cachedCandidate: PlacementCandidate? = null
    private var cachedCandidateTick = Int.MIN_VALUE
    private var cachedCandidateYaw = Float.NaN
    private var cachedCandidatePitch = Float.NaN
    private var candidateResolvedThisTick = false
    private var lastPlacedPos: IntArray? = null
    private var lastSupportPos: IntArray? = null
    private var lastSupportFace = -1
    private var cachedBelowTargets: List<IntArray>? = null
    private var cachedBelowTargetsTick = Int.MIN_VALUE
    private val rejectedTargets = HashMap<String, Int>()
    private var forcedModeCheck = 0
    private var useSuppressed = false
    private var silentPitchActive = false
    private var silentPitch = 0f
    private var placingViaModule = false
    private var manualC08InWindow = false
    @Volatile
    private var pendingSilentRotationRelease = false

    private val silentRotationSettings get() = LegitScaffold.autoTellyRotationSettings.apply {
        modeProvider = { "Simple" }
        speedProvider = { 180f }
    }

    private val sneakKey get() = mc.gameSettings.keyBindSneak
    private val forwardKey get() = mc.gameSettings.keyBindForward
    private val backKey get() = mc.gameSettings.keyBindBack
    private val leftKey get() = mc.gameSettings.keyBindLeft
    private val rightKey get() = mc.gameSettings.keyBindRight
    private val jumpKey get() = mc.gameSettings.keyBindJump
    private val sprintKey get() = mc.gameSettings.keyBindSprint
    private val useKey get() = mc.gameSettings.keyBindUseItem
    private val attackKey get() = mc.gameSettings.keyBindAttack
    private val dropKeyBinding get() = mc.gameSettings.keyBindDrop

    private data class RayHit(val supportPos: IntArray, val face: Int, val hitVec: Vec3)

    private data class PlacementCandidate(
        val pitch: Float,
        val supportPos: IntArray,
        val face: Int,
        val hitVec: Vec3,
        val placedPos: IntArray,
    )

    private fun now() = System.currentTimeMillis()

    // ==================== 生命周期 ====================

    override fun onEnable() {
        ScaffoldMovement.setKeyPressed(attackKey, false)
        resetControllerState()
        armAutomation()
    }

    override fun onDisable() {
        stopAutomation(false)
        resetControllerState()
        requestSilentRotationRelease()
        restoreUseToPhysicalState()
        ScaffoldMovement.setKeyPressed(attackKey, false)
        releaseExperimentalPlacementClaim()
        ScaffoldControlClaims.rotation.release(LegitScaffold)
        // 还原 AutoTelly 专用静默旋转设置（不影响 GodBridge/AimHelper 的可见旋转设置）
        LegitScaffold.autoTellyRotationSettings.modeProvider = null
        LegitScaffold.autoTellyRotationSettings.speedProvider = null
    }

    private fun armAutomation() {
        armed = true
        running = false
        activatePromptAt = 0L
        promptBrokeAt = 0L
        setupTick = 0
        cyclePhase = 19
        rotationActive = false
        activationMovementHeld = false
    }

    private fun beginAutomation() {
        val player = mc.thePlayer ?: return
        if (!isHoldingBlock(player) || !isActivationYawAligned(player.rotationYaw)) {
            return
        }
        disableSafeWalkForRun()
        // 激活允许 ±2° 的瞄准误差，但整条 telly 曲线都相对 baseYaw 计算：
        // 直接把误差带进 baseYaw 会让桥整体偏转，瞄准面中间偏一侧时容易走出桥面。
        // 这里吸附到最近的标准对角线，保证无论瞄在激活框哪一侧，起桥方向都一致。
        baseYaw = nearestDiagonalYaw(player.rotationYaw)
        calculateTravelDirection(baseYaw)
        antiSwayYawOffset = 0f
        antiSwayTapUsed = false
        cancelledGhostBlocks.clear()
        initializeStraightBridgeLane(player)
        // 防漂移车道对齐桥面方块中心：激活时可以站在方块任意位置（含偏一侧），
        // 若把初始站位当作车道目标，后续摆动会把玩家带出 1 格宽的桥面。
        antiSwayLane = bridgeLaneBlock + 0.5
        firstTellyPlacementPending = false
        adaptiveAimValid = false
        adaptiveAimUpdatedAt = 0L
        setupTick = 0
        cyclePhase = 19
        armed = false
        running = true
        freezeLastTickAt = now()
        activationMovementHeld = false
        tellyAutoPlaceWindow = true
        scriptedRotationYaw = baseYaw
        scriptedRotationPitch = player.rotationPitch
        takeoverDetectionAt = 0L
        takeoverCameraValid = false
        clearInitialMovementHolds()
        resetControllerState()
        if (!ScaffoldControlClaims.rotation.acquire(LegitScaffold)) {
            stopAutomation(true)
            return
        }
        ScaffoldMovement.setKeyPressed(attackKey, false)
        applyMovement(null, -1f, -1f, false, false)
        setRotationTarget(baseYaw, 74.52f, 50L)
        applyUse(true)
    }

    private fun stopAutomation(turnOffButton: Boolean) {
        armed = false
        running = false
        setupTick = 0
        cyclePhase = 19
        rotationActive = false
        activationMovementHeld = false
        tellyAutoPlaceWindow = false
        autoPlaceDebugActive = false
        antiSwayYawOffset = 0f
        antiSwayTapUsed = false
        firstTellyPlacementPending = false
        latestStraightPlacedPos = null
        adaptiveAimValid = false
        adaptiveAimUpdatedAt = 0L
        scriptedRotationYaw = 0f
        scriptedRotationPitch = 0f
        takeoverDetectionAt = 0L
        takeoverCameraValid = false
        takeoverCameraYaw = 0f
        takeoverCameraPitch = 0f
        takeoverAccumulated = 0f
        takeoverLastFrameAt = 0L

        cancelledGhostBlocks.clear()
        clearInitialMovementHolds()
        resetControllerState()
        requestSilentRotationRelease()
        mc.thePlayer?.let { player ->
            player.movementInput.moveForward = 0f
            player.movementInput.moveStrafe = 0f
            player.movementInput.jump = false
            player.setSprinting(false)
        }
        releaseMovementKeys()
        restorePhysicalUse()
        ScaffoldMovement.setKeyPressed(attackKey, Mouse.isButtonDown(0))

        restoreSafeWalkState()
        freezeLastTickAt = 0L
        armed = true
        activatePromptAt = 0L
        promptBrokeAt = 0L
        ScaffoldControlClaims.rotation.release(LegitScaffold)
        // 与脚本一致：停止后始终重新 arm（模块关闭时由 handleEvents 屏蔽）
        armed = true
    }

    /**
     * 停止搭路时释放 AutoTelly 的静默旋转接管。
     * 之前只把 silentPitchActive 置 false，没有通知 RotationUtils；
     * 残留的 activeSettings/currentRotation 会让之后普通移动发包继续携带旧旋转。
     * S08 在 Netty 线程回调 stopAutomation，因此非主线程时延后到下一 tick 处理。
     */
    private fun requestSilentRotationRelease() {
        if (mc.isCallingFromMinecraftThread) {
            pendingSilentRotationRelease = false
            RotationUtils.releaseRotation(LegitScaffold.autoTellyRotationSettings)
        } else {
            pendingSilentRotationRelease = true
        }
    }

    // ==================== 事件 ====================

    init {
        handler<GameTickEvent> {
            if (LegitScaffold.mode != "AutoTelly") return@handler
            if (pendingSilentRotationRelease) requestSilentRotationRelease()
            onPreUpdate()
        }
        handler<MovementInputEvent> { event ->
            if (LegitScaffold.mode != "AutoTelly") return@handler
            onPostPlayerInput(event)
        }
        // 原脚本 onPostPlayerInput 在 vanilla 冲刺判定之后才 setSprinting。
        // AirPlus 的 MovementInputEvent 在判定之前触发，向后移动时 setSprinting(true)
        // 会被原版「moveForward < 0.8 即取消冲刺」立刻覆盖，导致无法冲刺起跳、
        // 跳跃距离不足而掉下桥。此处在冲刺判定之后补一次，保证起跳带冲刺加速。
        handler<PostSprintUpdateEvent> {
            if (LegitScaffold.mode != "AutoTelly" || !running) return@handler
            mc.thePlayer?.setSprinting(holdSprint)
        }
        handler<GameLoopEvent> {
            if (LegitScaffold.mode != "AutoTelly") return@handler
            updateActivatePromptFade()
            if (running) {
                if (detectManualCameraTakeover()) return@handler
                applySmoothedRotation()
                autoPlaceOnRenderTick()
            }
        }
        handler<Render2DEvent> {
            if (LegitScaffold.mode != "AutoTelly") return@handler
            drawActivatePrompt()
        }
        handler<Render3DEvent> {
            if (LegitScaffold.mode != "AutoTelly") return@handler
            onRenderWorld()
        }
        handler<TickEndEvent> {
            if (LegitScaffold.mode != "AutoTelly") return@handler
            autoPlaceOnPostMotion()
        }
        handler<WorldEvent> {
            if (LegitScaffold.mode != "AutoTelly") return@handler
            if (running || armed) stopAutomation(false)
        }
        handler<PacketEvent> { event ->
            if (LegitScaffold.mode != "AutoTelly") return@handler
            when (event.eventType) {
                EventState.SEND -> onPacketSent(event)
                EventState.RECEIVE -> onPacketReceived(event)
                else -> {}
            }
        }
    }

    // ==================== 每 tick（onPreUpdate） ====================

    private fun onPreUpdate() {
        val player = mc.thePlayer ?: return
        if (mc.theWorld == null) return

        enforceSafeWalkDisabledForRun()
        if (running) {
            applySmoothedRotation()
            ScaffoldMovement.setKeyPressed(attackKey, false)
            if (ScaffoldControlClaims.rotation.isClaimedByOther(LegitScaffold)) {
                stopAutomation(true)
                return
            }
        }

        if (armed && !running) updateActivationPrompt()

        if (!running) return

        val freezeNow = now()
        if (freezeLastTickAt != 0L && freezeNow - freezeLastTickAt > 300L) {
            stopAutomation(true)
            return
        }
        freezeLastTickAt = freezeNow

        if (!player.isEntityAlive || player.fallDistance > 7f) {
            stopAutomation(true)
            return
        }
        handleAutoSwap(player)
        if (!isHoldingBlock(player)) {
            stopAutomation(true)
            return
        }
        if (firstTellyPlacementPending) updateAdaptivePlacementAim(player)

        autoPlaceOnPreUpdate()
        if (firstTellyPlacementPending) updateAdaptivePlacementAim(player)

        applySilentPitchForPacket()
        checkManualMovementInterrupt()
    }

    private fun activationPitch() = 75f

    private fun handleAutoSwap(player: EntityPlayerSP) {
        if (!LegitScaffold.autoSwap) return
        val threshold = 5
        val held = player.heldItem
        val heldCount = if (held != null && isUsableBlockStack(held)) held.stackSize else 0
        if (heldCount > threshold) return
        var bestSlot = -1
        var bestSize = heldCount
        for (slot in 0..8) {
            if (slot == player.inventory.currentItem) continue
            val stack = player.inventory.getStackInSlot(slot) ?: continue
            if (!isUsableBlockStack(stack)) continue
            if (stack.stackSize > bestSize) {
                bestSize = stack.stackSize
                bestSlot = slot
            }
        }
        if (bestSlot != -1) player.inventory.currentItem = bestSlot
    }

    private fun activationPromptReady() = activatePromptAt != 0L && now() - activatePromptAt >= 1000L

    private fun activationSuppressUse() = activatePromptAt != 0L && now() - activatePromptAt >= 850L

    private fun updateActivationPrompt() {
        val player = mc.thePlayer ?: return
        if (mc.currentScreen != null) {
            clearActivationPrompt()
            return
        }

        setActivationMovementHold(activationPromptReady() && Mouse.isButtonDown(1))

        val lookingDown = player.rotationPitch >= activationPitch()
        val atEdge = lookingDown && isLookingAtEdge(player)

        if (player.isSneaking && atEdge) {
            if (activatePromptAt == 0L) activatePromptAt = now()
            promptBrokeAt = 0L
            if (activationSuppressUse()) ScaffoldMovement.setKeyPressed(useKey, false)
            if (activationPromptReady() && Mouse.isButtonDown(1)) {
                disableSafeWalkForRun()
                enforceSafeWalkDisabledForRun()
            } else if (safeWalkStateCaptured) {
                restoreSafeWalkState()
            }
            return
        }

        if (activatePromptAt == 0L) return

        if (!activationPromptReady()) {
            clearActivationPrompt()
            return
        }

        if (promptBrokeAt == 0L) {
            rememberActivationPromptColor()
            promptBrokeAt = now()
        }
        ScaffoldMovement.setKeyPressed(useKey, false)

        if (!player.isSneaking && Mouse.isButtonDown(1) && isActivationYawAligned(player.rotationYaw)) {
            rememberActivationPromptColor()
            activatePromptAt = 0L
            promptBrokeAt = 0L
            beginAutomation()
            if (!running) ScaffoldMovement.setKeyPressed(useKey, false)
            return
        }

        if (now() - promptBrokeAt > 300L) {
            clearActivationPrompt()
        }
    }

    private fun clearActivationPrompt() {
        rememberActivationPromptColor()
        if (activationSuppressUse()) ScaffoldMovement.setKeyPressed(useKey, false)
        activatePromptAt = 0L
        promptBrokeAt = 0L
        setActivationMovementHold(false)
        if (!running) restoreSafeWalkState()
    }

    private fun rememberActivationPromptColor() {
        if (activatePromptAt != 0L) {
            promptFadeRgb = if (activationPromptReady()) 0x55FF55 else 0xFF5555
        }
    }

    private fun isLookingAtEdge(player: EntityPlayerSP): Boolean {
        if (!isActivationYawAligned(player.rotationYaw)) return false
        val hit = rayCast(player.rotationYaw, player.rotationPitch, 4.5) ?: return false
        val face = hit.face
        if (face < 2) return false
        val localHit = Vec3(
            hit.hitVec.xCoord - hit.supportPos[0],
            hit.hitVec.yCoord - hit.supportPos[1],
            hit.hitVec.zCoord - hit.supportPos[2],
        )
        if (!isInActivationFaceCenter(face, localHit)) return false

        val travel = travelDirectionFromYaw(player.rotationYaw)
        val travelFace = if (travel[0] > 0) 5 else if (travel[0] < 0) 4 else if (travel[1] > 0) 3 else 2
        if (face != travelFace) return false

        val pos = hit.supportPos
        if (!isPlayerOnActivationBlock(player, pos)) return false
        val aheadX = pos[0] + travel[0]
        val aheadZ = pos[2] + travel[1]
        if (!isReplaceableName(blockNameAt(aheadX, pos[1] + 1, aheadZ), false)) return false

        val playerPos = player.positionVector
        val lipDistance = when (face) {
            5 -> (pos[0] + 1) - playerPos.xCoord
            4 -> playerPos.xCoord - pos[0]
            3 -> (pos[2] + 1) - playerPos.zCoord
            else -> playerPos.zCoord - pos[2]
        }
        return lipDistance <= 0.65
    }

    private fun travelDirectionFromYaw(yaw: Float): IntArray {
        val radians = Math.toRadians(yaw.toDouble())
        val rawX = Math.sin(radians) - Math.cos(radians)
        val rawZ = -Math.cos(radians) - Math.sin(radians)
        return if (abs(rawX) >= abs(rawZ)) intArrayOf(if (rawX >= 0.0) 1 else -1, 0)
        else intArrayOf(0, if (rawZ >= 0.0) 1 else -1)
    }

    private fun nearestDiagonalYaw(yaw: Float): Float = Math.round((yaw - 45f) / 90f) * 90f + 45f

    private fun isActivationYawAligned(yaw: Float): Boolean {
        return abs(wrapAngle(yaw - nearestDiagonalYaw(yaw))) <= activationYawTolerance
    }

    private fun isPlayerOnActivationBlock(player: EntityPlayerSP, pos: IntArray): Boolean {
        if (pos[1] != floor(player.posY - 0.01).toInt()) return false
        val centerX = pos[0] + 0.5
        val centerZ = pos[2] + 0.5
        return abs(player.posX - centerX) <= 0.85 && abs(player.posZ - centerZ) <= 0.85
    }

    private fun isInActivationFaceCenter(face: Int, localHit: Vec3): Boolean {
        var acrossFace = if (face == 4 || face == 5) localHit.zCoord else localHit.xCoord
        if (face == 3 || face == 4) acrossFace = 1.0 - acrossFace
        return acrossFace >= activationAcrossMin && acrossFace <= activationAcrossMax &&
            localHit.yCoord >= activationHeightMin && localHit.yCoord <= activationHeightMax
    }

    // ==================== 提示渲染 ====================

    private fun updateActivatePromptFade() {
        val show = armed && !running && activatePromptAt != 0L
        if (show) rememberActivationPromptColor()
        val current = now()
        val elapsed = if (promptFadeLastAt == 0L) 0L else min(100L, current - promptFadeLastAt)
        promptFadeLastAt = current
        val step = elapsed / 200f
        promptAlpha += if (show) step else -step
        promptAlpha = promptAlpha.coerceIn(0f, 1f)
    }

    private fun drawActivatePrompt() {
        if (promptAlpha < 0.05f) return
        val resolution = ScaledResolution(mc)
        val text = "Activate?"
        val alpha = (promptAlpha * 255f).toInt().coerceAtLeast(16)
        val color = (alpha shl 24) or (promptFadeRgb and 0xFFFFFF)
        val width = mc.fontRendererObj.getStringWidth(text)
        val x = resolution.scaledWidth / 2f - width / 2f
        val y = resolution.scaledHeight / 2f + 10f
        mc.fontRendererObj.drawStringWithShadow(text, x, y, color)
    }

    private fun onRenderWorld() {
        if (!LegitScaffold.showActivationHitbox) return
        if (!armed || running) return
        if (promptAlpha < 0.05f) return

        if (activatePromptAt != 0L) {
            val hit = rayCast(mc.thePlayer?.rotationYaw ?: 0f, mc.thePlayer?.rotationPitch ?: 0f, 4.5)
            if (hit != null && hit.face >= 2) {
                hitboxLastPos = hit.supportPos
                hitboxLastFace = hit.face
            }
        }
        val pos = hitboxLastPos ?: return
        if (hitboxLastFace < 2) return
        drawActivationFaceRegion(pos, hitboxLastFace)
    }

    private fun drawActivationFaceRegion(pos: IntArray, face: Int) {
        val camX = mc.renderManager.viewerPosX
        val camY = mc.renderManager.viewerPosY
        val camZ = mc.renderManager.viewerPosZ
        val yMin = pos[1] + activationHeightMin
        val yMax = pos[1] + activationHeightMax
        val x1: Double
        val x2: Double
        val z1: Double
        val z2: Double
        when (face) {
            5 -> {
                x1 = pos[0] + 1.005; x2 = x1
                z1 = pos[2] + activationAcrossMin; z2 = pos[2] + activationAcrossMax
            }
            4 -> {
                x1 = pos[0] - 0.005; x2 = x1
                z1 = pos[2] + (1.0 - activationAcrossMax); z2 = pos[2] + (1.0 - activationAcrossMin)
            }
            3 -> {
                z1 = pos[2] + 1.005; z2 = z1
                x1 = pos[0] + (1.0 - activationAcrossMax); x2 = pos[0] + (1.0 - activationAcrossMin)
            }
            else -> {
                z1 = pos[2] - 0.005; z2 = z1
                x1 = pos[0] + activationAcrossMin; x2 = pos[0] + activationAcrossMax
            }
        }
        val r = (promptFadeRgb shr 16) and 0xFF
        val g = (promptFadeRgb shr 8) and 0xFF
        val b = promptFadeRgb and 0xFF
        val fillAlpha = (60f * promptAlpha).toInt().coerceAtLeast(4)
        val lineAlpha = (220f * promptAlpha).toInt().coerceAtLeast(16)

        GL11.glPushMatrix()
        GL11.glEnable(GL11.GL_BLEND)
        GL11.glDisable(GL11.GL_TEXTURE_2D)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GL11.glDisable(GL11.GL_DEPTH_TEST)
        GL11.glDepthMask(false)
        GL11.glTranslated(-camX, -camY, -camZ)

        GL11.glColor4f(r / 255f, g / 255f, b / 255f, fillAlpha / 255f)
        GL11.glBegin(GL11.GL_QUADS)
        GL11.glVertex3d(x1, yMin, z1)
        GL11.glVertex3d(x2, yMin, z2)
        GL11.glVertex3d(x2, yMax, z2)
        GL11.glVertex3d(x1, yMax, z1)
        GL11.glEnd()

        GL11.glLineWidth(2f)
        GL11.glColor4f(r / 255f, g / 255f, b / 255f, lineAlpha / 255f)
        GL11.glBegin(GL11.GL_LINE_LOOP)
        GL11.glVertex3d(x1, yMin, z1)
        GL11.glVertex3d(x2, yMin, z2)
        GL11.glVertex3d(x2, yMax, z2)
        GL11.glVertex3d(x1, yMax, z1)
        GL11.glEnd()
        GL11.glLineWidth(1f)

        GL11.glDepthMask(true)
        GL11.glEnable(GL11.GL_DEPTH_TEST)
        GL11.glEnable(GL11.GL_CULL_FACE)
        GL11.glEnable(GL11.GL_TEXTURE_2D)
        GL11.glDisable(GL11.GL_BLEND)
        GL11.glColor4f(1f, 1f, 1f, 1f)
        GL11.glPopMatrix()
    }

    // ==================== 移动 / 旋转 ====================

    private fun onPostPlayerInput(event: MovementInputEvent) {
        if (!running) return
        suppressSneakInput()
        enforceSafeWalkDisabledForRun()

        if (setupTick >= 0) {
            if (setupTick < 12) {
                val setupJump = setupTick >= 6
                applyMovement(event, -1f, -1f, setupJump, false)
                applyUse(true)
                if (setupTick == 11) {
                    setRotationTarget(baseYaw + yawCurve[19], pitchCurve[19], 50L)
                } else {
                    setRotationTarget(baseYaw, 74.52f, 50L)
                }
                setupTick++
                return
            }

            setupTick = -1
            takeoverDetectionAt = now() + 125L
            val takeoverPlayer = mc.thePlayer
            takeoverCameraValid = takeoverPlayer != null
            takeoverAccumulated = 0f
            takeoverLastFrameAt = now()
            if (takeoverPlayer != null) {
                takeoverCameraYaw = takeoverPlayer.rotationYaw
                takeoverCameraPitch = takeoverPlayer.rotationPitch
            }
            captureInitialMovementHolds()
            cyclePhase = 19
            firstTellyPlacementPending = true
            adaptiveAimValid = false
            clearCachedCandidate()
            updateAdaptivePlacementAim(mc.thePlayer)
        }

        val phase = cyclePhase
        val strafe = strafeCurve[phase]
        val sprinting = phase == 0 || phase == 1
        val jumping = phase in 1..19
        val use = phase >= 7

        applyMovement(event, forwardCurve[phase], strafe, jumping, sprinting)
        applyUse(use)

        val nextPhase = (phase + 1) % yawCurve.size
        setRotationTarget(baseYaw + yawCurve[nextPhase], pitchCurve[nextPhase], 50L)
        cyclePhase = nextPhase
    }

    private fun applyMovement(
        event: MovementInputEvent?,
        forward: Float,
        strafe: Float,
        jumping: Boolean,
        sprinting: Boolean,
    ) {
        val correctedStrafe = if (running) applyAntiSwayCorrection(forward, strafe) else {
            antiSwayYawOffset = 0f
            strafe
        }
        holdForward = forward > 0.03f
        holdBack = forward < -0.03f
        holdLeft = correctedStrafe > 0.5f
        holdRight = correctedStrafe < -0.5f
        holdJump = jumping
        holdSprint = sprinting

        if (event != null) {
            event.originalInput.moveForward = forward
            event.originalInput.moveStrafe = correctedStrafe
            event.originalInput.jump = jumping
            event.originalInput.sneak = false
        }
        val player = mc.thePlayer
        if (player != null) {
            player.movementInput.moveForward = forward
            player.movementInput.moveStrafe = correctedStrafe
            player.movementInput.jump = jumping
            player.movementInput.sneak = false
            player.setSprinting(sprinting)
        }
    }

    private fun suppressSneakInput() {
        ScaffoldMovement.setKeyPressed(sneakKey, false)
        mc.thePlayer?.movementInput?.sneak = false
    }

    private fun applyUse(pressed: Boolean) {
        autoPlaceDebugActive = pressed
        tellyAutoPlaceWindow = pressed
        ScaffoldMovement.setKeyPressed(useKey, pressed)
    }

    private fun restorePhysicalUse() {
        tellyAutoPlaceWindow = false
        autoPlaceDebugActive = false
        ScaffoldMovement.setKeyPressed(useKey, Mouse.isButtonDown(1))
    }

    private fun releaseMovementKeys() {
        restorePhysicalKey(forwardKey)
        restorePhysicalKey(backKey)
        restorePhysicalKey(leftKey)
        restorePhysicalKey(rightKey)
        restorePhysicalKey(jumpKey)
        restorePhysicalKey(sneakKey)
        restorePhysicalKey(sprintKey)
        holdForward = false
        holdBack = false
        holdLeft = false
        holdRight = false
        holdJump = false
        holdSprint = false
    }

    private fun restorePhysicalKey(key: net.minecraft.client.settings.KeyBinding) {
        ScaffoldMovement.setKeyPressed(key, ScaffoldMovement.isPhysicalKeyDown(key))
    }

    private fun calculateTravelDirection(yaw: Float) {
        val radians = Math.toRadians(yaw.toDouble())
        val rawX = Math.sin(radians) - Math.cos(radians)
        val rawZ = -Math.cos(radians) - Math.sin(radians)
        if (abs(rawX) >= abs(rawZ)) {
            travelX = if (rawX >= 0.0) 1 else -1
            travelZ = 0
        } else {
            travelX = 0
            travelZ = if (rawZ >= 0.0) 1 else -1
        }
    }

    private fun initializeStraightBridgeLane(player: EntityPlayerSP) {
        val startX = floor(player.posX).toInt()
        val startY = floor(player.posY).toInt() - 1
        val startZ = floor(player.posZ).toInt()
        bridgeLaneBlock = if (travelX != 0) startZ else startX
        bridgeStartProgress = startX * travelX + startZ * travelZ

        val hit = rayCast(player.rotationYaw, player.rotationPitch, 4.5)
        if (hit != null) {
            val hitPos = hit.supportPos
            val hitLane = if (travelX != 0) hitPos[2] else hitPos[0]
            val hitProgress = straightProgress(hitPos)
            if (hitLane == bridgeLaneBlock &&
                abs(hitPos[0] - startX) <= 2 && abs(hitPos[2] - startZ) <= 2 &&
                hitProgress < bridgeStartProgress
            ) {
                bridgeStartProgress = hitProgress
            }
        }
        latestStraightPlacedPos = intArrayOf(startX, startY, startZ)
    }

    private fun straightProgress(position: IntArray): Int =
        position[0] * travelX + position[2] * travelZ

    private fun isStraightTellyTarget(position: IntArray?): Boolean {
        if (!running || position == null) return true
        val lane = if (travelX != 0) position[2] else position[0]
        if (lane != bridgeLaneBlock) return false
        return straightProgress(position) >= bridgeStartProgress
    }

    private fun updateAdaptivePlacementAim(player: EntityPlayerSP?) {
        if (!firstTellyPlacementPending || player == null) return
        val candidate = cachedCandidate
        if (candidate != null && isStraightTellyTarget(candidate.placedPos)) {
            setAdaptiveAimToPoint(player, candidate.hitVec)
            return
        }
        val support = latestStraightPlacedPos ?: lastPlacedPos
        if (support == null || !isStraightTellyTarget(support)) return
        val face = if (travelX > 0) 5 else if (travelX < 0) 4 else if (travelZ > 0) 3 else 2
        val nextTarget = offsetPos(support, face)
        if (!isStraightTellyTarget(nextTarget) || !isReplaceable(nextTarget[0], nextTarget[1], nextTarget[2])) return
        setAdaptiveAimToPoint(player, getSupportFaceHitVec(support, face, 0.5, 0.5))
    }

    private fun setAdaptiveAimToPoint(player: EntityPlayerSP, point: Vec3) {
        val eyeX = player.posX
        val eyeY = player.posY + player.getEyeHeight()
        val eyeZ = player.posZ
        val dx = point.xCoord - eyeX
        val dy = point.yCoord - eyeY
        val dz = point.zCoord - eyeZ
        val horizontal = sqrt(dx * dx + dz * dz)
        if (horizontal < 1.0E-5 && abs(dy) < 1.0E-5) return
        adaptiveAimYaw = (Math.toDegrees(Math.atan2(dz, dx)) - 90.0).toFloat()
        adaptiveAimPitch = (-Math.toDegrees(Math.atan2(dy, horizontal))).toFloat().coerceIn(-89f, 89f)
        adaptiveAimUpdatedAt = now()
        adaptiveAimValid = true
    }

    private fun applyAntiSwayCorrection(forward: Float, recordedStrafe: Float): Float {
        val player = mc.thePlayer ?: return recordedStrafe
        val lanePosition = if (travelX != 0) player.posZ else player.posX
        val laneVelocity = if (travelX != 0) player.motionZ else player.motionX
        val error = antiSwayLane - lanePosition

        if (abs(error) < 0.015 && abs(laneVelocity) < 0.008) {
            antiSwayTapUsed = false
            antiSwayYawOffset *= 0.65f
            if (abs(antiSwayYawOffset) < 0.03f) antiSwayYawOffset = 0f
            return recordedStrafe
        }

        var desiredLaneVelocity = error * 0.42 - laneVelocity * 0.78
        desiredLaneVelocity = desiredLaneVelocity.coerceIn(-0.16, 0.16)
        val velocityCorrection = desiredLaneVelocity - laneVelocity

        val radians = Math.toRadians(player.rotationYaw.toDouble())
        val sin = Math.sin(radians)
        val cos = Math.cos(radians)
        val yawLaneDerivative = if (travelX != 0) -forward * sin + recordedStrafe * cos
        else -forward * cos - recordedStrafe * sin
        var desiredYawOffset = 0.0
        if (abs(yawLaneDerivative) >= 0.12) {
            desiredYawOffset = Math.toDegrees(velocityCorrection * 0.55 / yawLaneDerivative)
        }
        desiredYawOffset = desiredYawOffset.coerceIn(-2.25, 2.25)
        antiSwayYawOffset = antiSwayYawOffset * 0.60f + (desiredYawOffset * 0.40).toFloat()

        val strafeLaneAxis = if (travelX != 0) sin else cos
        val tapHelps = abs(strafeLaneAxis) >= 0.20 && velocityCorrection * strafeLaneAxis > 0.0
        if (tapHelps && !antiSwayTapUsed && abs(velocityCorrection) >= 0.03 && recordedStrafe < 0.5f) {
            antiSwayTapUsed = true
            return recordedStrafe + 1f
        }
        return recordedStrafe
    }

    private fun setRotationTarget(targetYaw: Float, targetPitch: Float, duration: Long) {
        val player = mc.thePlayer ?: return
        applySmoothedRotation()
        rotationStartYaw = player.rotationYaw
        rotationStartPitch = player.rotationPitch
        var correctedTargetYaw = targetYaw
        var correctedTargetPitch = targetPitch
        val adaptivePlacementTarget = running && tellyAutoPlaceWindow && firstTellyPlacementPending &&
            adaptiveAimValid && now() - adaptiveAimUpdatedAt <= 125L
        if (adaptivePlacementTarget) {
            correctedTargetYaw = adaptiveAimYaw
            correctedTargetPitch = adaptiveAimPitch
        } else if (running) {
            correctedTargetYaw += antiSwayYawOffset
        }

        rotationStepCounter++
        correctedTargetYaw += (sensitivityQuantum * yawNudgePattern[rotationStepCounter % 5]).toFloat()

        rotationTargetYaw = rotationStartYaw + wrapAngle(correctedTargetYaw - rotationStartYaw)
        rotationTargetPitch = correctedTargetPitch.coerceIn(-90f, 90f)
        rotationStartedAt = now()
        rotationDuration = max(1L, duration)
        rotationActive = true
    }

    private fun applySmoothedRotation() {
        if (!rotationActive) return
        val player = mc.thePlayer ?: return
        var progress = (now() - rotationStartedAt).toDouble() / rotationDuration.toDouble()
        progress = progress.coerceIn(0.0, 1.0)
        val desiredYaw = rotationStartYaw + (rotationTargetYaw - rotationStartYaw) * progress.toFloat()
        val desiredPitch = rotationStartPitch + (rotationTargetPitch - rotationStartPitch) * progress.toFloat()
        scriptedRotationYaw = quantizeFrom(rotationStartYaw, desiredYaw)
        scriptedRotationPitch = quantizeFrom(rotationStartPitch, desiredPitch).coerceIn(-90f, 90f)
        setPlayerRotation(scriptedRotationYaw, scriptedRotationPitch)
        if (progress >= 1.0) rotationActive = false
    }

    private fun setPlayerRotation(yaw: Float, pitch: Float) {
        val player = mc.thePlayer ?: return
        val prevYaw = player.rotationYaw
        val prevPitch = player.rotationPitch
        player.rotationYaw = yaw
        player.rotationPitch = pitch
        player.prevRotationYaw += player.rotationYaw - prevYaw
        player.prevRotationPitch += player.rotationPitch - prevPitch
    }

    private fun quantizeFrom(origin: Float, value: Float): Float {
        val steps = Math.round((value - origin) / sensitivityQuantum)
        return (origin + steps * sensitivityQuantum).toFloat()
    }

    private fun applySilentPitchForPacket() {
        val player = mc.thePlayer ?: return
        if (silentPitchActive && !manualC08InWindow) {
            silentPitch = sanitizePitch(silentPitch, player.rotationPitch)
            val yaw = if (running) scriptedRotationYaw else player.rotationYaw
            RotationUtils.setTargetRotation(Rotation(yaw, silentPitch), silentRotationSettings)
        }
    }

    private fun detectManualCameraTakeover(): Boolean {
        if (!running || setupTick >= 0 || now() < takeoverDetectionAt) return false
        val player = mc.thePlayer ?: return false
        val current = now()
        val expectedYaw = scriptedRotationYaw
        val expectedPitch = scriptedRotationPitch
        if (!takeoverCameraValid) {
            takeoverCameraValid = true
            takeoverCameraYaw = player.rotationYaw
            takeoverCameraPitch = player.rotationPitch
            takeoverAccumulated = 0f
            takeoverLastFrameAt = current
            return false
        }

        val yawInput = abs(wrapAngle(player.rotationYaw - expectedYaw)).toDouble()
        val pitchInput = abs(player.rotationPitch - expectedPitch).toDouble()
        val noiseFloor = sensitivityQuantum * 0.45
        val elapsed = max(0L, current - takeoverLastFrameAt)
        takeoverLastFrameAt = current
        takeoverAccumulated -= (elapsed * 0.045).toFloat()
        if (takeoverAccumulated < 0f) takeoverAccumulated = 0f
        if (yawInput > noiseFloor || pitchInput > noiseFloor) {
            takeoverAccumulated += (yawInput + pitchInput).toFloat()
        }
        takeoverCameraYaw = player.rotationYaw
        takeoverCameraPitch = player.rotationPitch
        if (takeoverAccumulated >= 25f) {
            stopAutomation(true)
            return true
        }
        return false
    }

    private fun checkManualMovementInterrupt() {
        if (setupTick >= 0 || mc.currentScreen != null) return
        val manual = isPhysicalKeyDown(forwardKey) && !holdForward ||
            isPhysicalKeyDown(backKey) && !holdBack ||
            isPhysicalKeyDown(leftKey) && !holdLeft ||
            isPhysicalKeyDown(rightKey) && !holdRight ||
            isPhysicalKeyDown(jumpKey) && !holdJump ||
            isPhysicalKeyDown(sneakKey) ||
            isPhysicalKeyDown(sprintKey) && !holdSprint
        if (manual && !isInitialMovementHold()) {
            stopAutomation(true)
        }
    }

    private fun isPhysicalKeyDown(key: net.minecraft.client.settings.KeyBinding) =
        ScaffoldMovement.isPhysicalKeyDown(key)

    private fun setActivationMovementHold(hold: Boolean) {
        if (hold) {
            activationMovementHeld = true
            ScaffoldMovement.setKeyPressed(backKey, true)
            ScaffoldMovement.setKeyPressed(rightKey, true)
            return
        }
        if (!activationMovementHeld) return
        activationMovementHeld = false
        ScaffoldMovement.setKeyPressed(backKey, ScaffoldMovement.isPhysicalKeyDown(backKey))
        ScaffoldMovement.setKeyPressed(rightKey, ScaffoldMovement.isPhysicalKeyDown(rightKey))
    }

    private fun captureInitialMovementHolds() {
        ignoreForwardUntilRelease = ScaffoldMovement.isPhysicalKeyDown(forwardKey)
        ignoreBackUntilRelease = ScaffoldMovement.isPhysicalKeyDown(backKey)
        ignoreLeftUntilRelease = ScaffoldMovement.isPhysicalKeyDown(leftKey)
        ignoreRightUntilRelease = ScaffoldMovement.isPhysicalKeyDown(rightKey)
        ignoreJumpUntilRelease = ScaffoldMovement.isPhysicalKeyDown(jumpKey)
        ignoreSneakUntilRelease = ScaffoldMovement.isPhysicalKeyDown(sneakKey)
        ignoreSprintUntilRelease = ScaffoldMovement.isPhysicalKeyDown(sprintKey)
    }

    private fun isInitialMovementHold(): Boolean {
        if (ignoreForwardUntilRelease && !isPhysicalKeyDown(forwardKey)) ignoreForwardUntilRelease = false
        if (ignoreBackUntilRelease && !isPhysicalKeyDown(backKey)) ignoreBackUntilRelease = false
        if (ignoreLeftUntilRelease && !isPhysicalKeyDown(leftKey)) ignoreLeftUntilRelease = false
        if (ignoreRightUntilRelease && !isPhysicalKeyDown(rightKey)) ignoreRightUntilRelease = false
        if (ignoreJumpUntilRelease && !isPhysicalKeyDown(jumpKey)) ignoreJumpUntilRelease = false
        if (ignoreSneakUntilRelease && !isPhysicalKeyDown(sneakKey)) ignoreSneakUntilRelease = false
        if (ignoreSprintUntilRelease && !isPhysicalKeyDown(sprintKey)) ignoreSprintUntilRelease = false
        return ignoreForwardUntilRelease || ignoreBackUntilRelease || ignoreLeftUntilRelease ||
            ignoreRightUntilRelease || ignoreJumpUntilRelease || ignoreSneakUntilRelease ||
            ignoreSprintUntilRelease
    }

    private fun clearInitialMovementHolds() {
        ignoreForwardUntilRelease = false
        ignoreBackUntilRelease = false
        ignoreLeftUntilRelease = false
        ignoreRightUntilRelease = false
        ignoreJumpUntilRelease = false
        ignoreSneakUntilRelease = false
        ignoreSprintUntilRelease = false
    }

    // ==================== SafeWalk ====================

    private fun safeWalkModule(): Module? = ModuleManager["SafeWalk"]

    private fun disableSafeWalkForRun() {
        if (safeWalkStateCaptured) {
            enforceSafeWalkDisabledForRun()
            return
        }
        if (!LegitScaffold.disableSafeWalk) return
        val module = safeWalkModule() ?: return
        safeWalkWasEnabled = module.state
        safeWalkStateCaptured = true
        if (safeWalkWasEnabled) module.state = false
    }

    private fun enforceSafeWalkDisabledForRun() {
        if (!safeWalkStateCaptured) return
        val module = safeWalkModule() ?: return
        if (module.state) module.state = false
    }

    private fun restoreSafeWalkState() {
        if (!safeWalkStateCaptured) return
        val restoreEnabled = safeWalkWasEnabled
        safeWalkStateCaptured = false
        val module = safeWalkModule() ?: return
        if (restoreEnabled && !module.state) module.state = true
        if (!restoreEnabled && module.state) module.state = false
    }

    // ==================== 数据包 ====================

    private fun onPacketSent(event: PacketEvent) {
        val packet = event.packet
        if (isDropProtected() && packet is C07PacketPlayerDigging) {
            val status = packet.status?.name ?: ""
            if (status.contains("DROP")) {
                event.cancelEvent()
                return
            }
        }
        if (!running) return
        if (packet is C02PacketUseEntity && packet.action == C02PacketUseEntity.Action.ATTACK) {
            event.cancelEvent()
            return
        }
        if (packet is C07PacketPlayerDigging) {
            val status = packet.status?.name ?: ""
            if (status == "START_DESTROY_BLOCK") {
                event.cancelEvent()
                return
            }
        }
        if (packet is C0BPacketEntityAction && packet.action == C0BPacketEntityAction.Action.START_SNEAKING) {
            event.cancelEvent()
            return
        }

        if (packet is net.minecraft.network.play.client.C03PacketPlayer && packet.isMoving) {
            hasLastSentServerPos = true
            lastSentServerPosX = packet.x
            lastSentServerPosY = packet.y
            lastSentServerPosZ = packet.z
        }

        var placedTarget: IntArray? = null
        if (packet is C08PacketPlayerBlockPlacement) {
            val direction = packet.placedBlockDirection
            val pos = packet.position
            if (direction != 255 && pos != null) {
                placedTarget = offsetPos(intArrayOf(pos.x, pos.y, pos.z), direction)
                if (!isStraightTellyTarget(placedTarget)) {
                    placedTarget?.let { cancelledGhostBlocks.add(posKey(it)) }
                    event.cancelEvent()
                    return
                }
            }
        }

        val allowed = autoPlaceOnPacketSent(event)
        if (!allowed) {
            event.cancelEvent()
            return
        }
        if (placedTarget != null) {
            cancelledGhostBlocks.remove(posKey(placedTarget))
            latestStraightPlacedPos = placedTarget.copyOf()
            if (firstTellyPlacementPending && setupTick < 0) {
                firstTellyPlacementPending = false
                adaptiveAimValid = false
                adaptiveAimUpdatedAt = 0L
            }
        }
    }

    /** 对应脚本 autoPlaceOnPacketSent：统计/放行实际 C08，抑制空右键。 */
    private fun autoPlaceOnPacketSent(event: PacketEvent): Boolean {
        val packet = event.packet as? C08PacketPlayerBlockPlacement ?: return true
        val stack = packet.stack
        if (stack == null || stack.item !is ItemBlock) return true
        if (!placingViaModule && running) manualC08InWindow = true

        val direction = packet.placedBlockDirection
        if (direction == 255) {
            if (shouldCancelAutoPlaceUseItem()) {
                suppressUse()
                return false
            }
            return true
        }

        totalC08Counter++
        return true
    }

    private fun shouldSuppressManualClicksThisTick(): Boolean {
        if (mc.thePlayer == null || mc.currentScreen != null) return false
        return lastSuccessfulPlaceTick == currentClientTick || forceSuppressTick == currentClientTick
    }

    private fun shouldCancelAutoPlaceUseItem(): Boolean {
        if (mc.thePlayer == null || mc.currentScreen != null) return false
        if (shouldSuppressManualClicksThisTick()) return true
        return useSuppressed && silentPitchActive
    }

    private fun onPacketReceived(event: PacketEvent) {
        val packet = event.packet
        if (running && packet is S08PacketPlayerPosLook) {
            stopAutomation(true)
            return
        }
        if (packet is S23PacketBlockChange && cancelledGhostBlocks.isNotEmpty()) {
            val pos = packet.blockPosition
            if (pos != null) cancelledGhostBlocks.remove(posKey(intArrayOf(pos.x, pos.y, pos.z)))
        }
    }

    private fun isActivationInProgress() = armed && !running && activatePromptAt != 0L

    private fun isDropProtected() = running || isActivationInProgress()

    private fun releaseExperimentalPlacementClaim() {
        // 脚本使用 bridge 仲裁；AirPlus 中自动放置由本模式独占，无需额外释放。
    }

    // ==================== 自动放置：tick 管理 ====================

    private fun resetControllerState() {
        currentClientTick = Int.MIN_VALUE
        placementEvaluationTick = Int.MIN_VALUE
        lastPlacementAttemptTick = Int.MIN_VALUE
        lastSuccessfulPlaceTick = Int.MIN_VALUE
        forceSuppressTick = Int.MIN_VALUE
        totalC08Counter = 0L
        c08CounterAtTickBoundary = 0L
        hasLastSentServerPos = false
        clearCachedCandidate()
        lastPlacedPos = null
        lastSupportPos = null
        lastSupportFace = -1
        cachedBelowTargets = null
        cachedBelowTargetsTick = Int.MIN_VALUE
        rejectedTargets.clear()
        forcedModeCheck = 0
        useSuppressed = false
        silentPitchActive = false
        placingViaModule = false
        manualC08InWindow = false
    }

    private fun autoPlaceOnPreUpdate() {
        val player = mc.thePlayer ?: return
        syncPlacementTick(player)
        if (placementEvaluationTick != currentClientTick) {
            placementEvaluationTick = currentClientTick
            processAutoPlaceTick(player)
        }
    }

    private fun syncPlacementTick(player: EntityPlayerSP) {
        // 脚本 placementTick()：Timer 开启时用 client.time()/50，否则 ticksExisted
        val tick = if (ModuleManager["Timer"]?.state == true) {
            (System.currentTimeMillis() / 50L).toInt()
        } else {
            player.ticksExisted
        }
        if (tick == currentClientTick) return
        currentClientTick = tick
        placingViaModule = false
        candidateResolvedThisTick = false
        silentPitchActive = false
    }

    private fun autoPlaceOnPostMotion() {
        c08CounterAtTickBoundary = totalC08Counter
        manualC08InWindow = false
    }

    private fun autoPlaceOnRenderTick() {
        val player = mc.thePlayer ?: return
        if (!isAutoPlaceActiveWindow(player)) return
        val held = player.heldItem ?: return
        if (!isUsableBlockStack(held)) return
        if (silentPitchActive) return
        val basePitch = sanitizePitch(player.rotationPitch, player.rotationPitch)
        val candidate = resolveCandidateWithOffCursorSilentPitch(player, player.rotationYaw, basePitch, held)
        if (candidate != null) {
            silentPitch = sanitizePitch(candidate.pitch, basePitch)
            silentPitchActive = true
            suppressUse()
        }
    }

    private fun isAutoPlaceActiveWindow(player: EntityPlayerSP): Boolean {
        if (mc.currentScreen != null) return false
        if (!tellyAutoPlaceWindow) return false
        return isUsableBlockStack(player.heldItem)
    }

    private fun isUsableBlockStack(stack: ItemStack?): Boolean {
        if (stack == null || stack.item !is ItemBlock || stack.stackSize <= 0) return false
        val name = itemName(stack)
        for (bad in unplaceableExact) if (name == bad) return false
        for (bad in unplaceableContains) if (name.contains(bad)) return false
        return true
    }

    private fun itemName(stack: ItemStack): String =
        stack.item.unlocalizedName.removePrefix("tile.").removePrefix("item.").lowercase()

    private fun isBlockBelowPlayerReplaceable(player: EntityPlayerSP): Boolean =
        isReplaceable(floor(player.posX).toInt(), floor(player.posY).toInt() - 1, floor(player.posZ).toInt())

    private fun placedInCurrentWindow(): Boolean = totalC08Counter > c08CounterAtTickBoundary

    private fun claimExperimentalPlacementTick(): Boolean = true

    private fun processAutoPlaceTick(player: EntityPlayerSP) {
        pruneRejectedTargets()

        val last = lastPlacedPos
        if (last != null && !isSupportAvailable(last[0], last[1], last[2])) {
            lastPlacedPos = null
            lastSupportPos = null
            lastSupportFace = -1
        }

        if (!isAutoPlaceActiveWindow(player)) {
            clearCachedCandidate()
            if (useSuppressed) restoreUseToPhysicalState()
            return
        }

        val held = player.heldItem
        if (!isUsableBlockStack(held)) {
            clearCachedCandidate()
            if (useSuppressed) restoreUseToPhysicalState()
            return
        }

        if (!isBlockBelowPlayerReplaceable(player)) {
            clearCachedCandidate()
            if (useSuppressed) restoreUseToPhysicalState()
            return
        }

        val yaw = player.rotationYaw
        val basePitch = sanitizePitch(player.rotationPitch, player.rotationPitch)
        val candidate = resolveCandidateWithOffCursorSilentPitch(player, yaw, basePitch, held)
        if (candidate != null) {
            silentPitch = sanitizePitch(candidate.pitch, basePitch)
            silentPitchActive = true
            suppressUse()
        } else if (useSuppressed && !placedInCurrentWindow() && lastPlacementAttemptTick != currentClientTick) {
            restoreUseToPhysicalState()
        }

        if (placedInCurrentWindow() || lastPlacementAttemptTick == currentClientTick) {
            suppressUse()
            return
        }

        if (candidate == null) {
            clearCachedCandidate()
            return
        }

        if (!claimExperimentalPlacementTick()) {
            clearCachedCandidate()
            return
        }

        lastPlacementAttemptTick = currentClientTick

        if (attemptPlacement(player, candidate, held)) return
        if (placedInCurrentWindow()) return

        val retryYaw = player.rotationYaw
        val retryPitch = player.rotationPitch
        clearCachedCandidate()
        val retryCandidate = findBelowPlacement(player, retryYaw, retryPitch, held, now() + 4L)
        cacheCandidate(retryCandidate, retryYaw, retryPitch)
        if (retryCandidate != null) {
            silentPitch = sanitizePitch(retryCandidate.pitch, retryPitch)
            silentPitchActive = true
            attemptPlacement(player, retryCandidate, held)
        }
    }

    private fun attemptPlacement(player: EntityPlayerSP, candidate: PlacementCandidate, held: ItemStack): Boolean {
        val placedPos = candidate.placedPos
        val supportPos = candidate.supportPos
        val face = candidate.face
        if (face <= 0) return false
        if (!isStraightTellyTarget(placedPos)) return false
        if (!isBlockBelowPlayerReplaceable(player)) return false
        if (!isUsableBlockStack(player.heldItem)) return false
        if (placedInCurrentWindow()) return false

        val placementPitch = sanitizePitch(candidate.pitch, player.rotationPitch)
        val prePlaceHit = resolveVerifiedHit(player.rotationYaw, placementPitch, supportPos, face, placedPos)
            ?: return false

        if (cancelledGhostBlocks.contains(posKey(supportPos))) return false
        if (!isReplaceable(placedPos[0], placedPos[1], placedPos[2])) return false
        if (!isSupportAvailable(supportPos[0], supportPos[1], supportPos[2])) return false
        if (doesPlacementIntersectPlayer(player, placedPos)) return false

        val counterBefore = totalC08Counter
        val deferredBefore = deferredPlacementCount()
        placingViaModule = true
        val placed = player.onPlayerRightClick(
            BlockPos(supportPos[0], supportPos[1], supportPos[2]),
            EnumFacing.getFront(face),
            prePlaceHit.hitVec,
            player.heldItem,
            defer = true,
        )
        val queued = deferredPlacementCount() > deferredBefore
        if (!queued) placingViaModule = false
        val packetSent = totalC08Counter > counterBefore || queued

        if (!placed && !packetSent) return false
        if (!packetSent) {
            markRejectedTarget(placedPos)
            return false
        }

        lastPlacedPos = placedPos.copyOf()
        lastSupportPos = supportPos.copyOf()
        lastSupportFace = face
        lastSuccessfulPlaceTick = currentClientTick
        forceSuppressTick = currentClientTick
        player.swingItem()
        return true
    }

    private fun resolveVerifiedHit(
        yaw: Float,
        pitch: Float,
        expectedSupport: IntArray,
        expectedFace: Int,
        expectedPlaced: IntArray,
    ): RayHit? {
        val traced = rayCast(yaw, pitch, reach()) ?: return null
        if (!posEquals(traced.supportPos, expectedSupport) || traced.face != expectedFace) return null
        if (!posEquals(offsetPos(traced.supportPos, traced.face), expectedPlaced)) return null
        return traced
    }

    private fun resolveCandidateWithOffCursorSilentPitch(
        player: EntityPlayerSP,
        yaw: Float,
        basePitch: Float,
        heldStack: ItemStack,
    ): PlacementCandidate? {
        val safeBasePitch = sanitizePitch(basePitch, player.rotationPitch)
        val previousCandidate = cachedCandidate
        val baseCandidate = resolveCandidateForCurrentTick(player, yaw, safeBasePitch, heldStack)
        if (baseCandidate == null) {
            if (previousCandidate != null) {
                val previousBlockPitch = getBlockDerivedSilentPitch(player, previousCandidate, safeBasePitch)
                val recovered = resolveCandidateForCurrentTick(player, yaw, previousBlockPitch, heldStack)
                if (recovered != null) return recovered
                cacheCandidate(previousCandidate, yaw, safeBasePitch)
                return previousCandidate
            }
            return null
        }
        if (isPlacementLookAligned(yaw, safeBasePitch, baseCandidate.supportPos, baseCandidate.face, baseCandidate.placedPos)) {
            return baseCandidate
        }
        val blockPitch = getBlockDerivedSilentPitch(player, baseCandidate, safeBasePitch)
        if (isPlacementLookAligned(yaw, blockPitch, baseCandidate.supportPos, baseCandidate.face, baseCandidate.placedPos)) {
            return PlacementCandidate(blockPitch, baseCandidate.supportPos, baseCandidate.face, baseCandidate.hitVec, baseCandidate.placedPos)
        }
        val corrected = resolveCandidateForCurrentTick(player, yaw, blockPitch, heldStack)
        if (corrected != null && posEquals(baseCandidate.placedPos, corrected.placedPos)) {
            return corrected
        }
        cacheCandidate(baseCandidate, yaw, safeBasePitch)
        return baseCandidate
    }

    private fun resolveCandidateForCurrentTick(
        player: EntityPlayerSP,
        yaw: Float,
        pitch: Float,
        heldStack: ItemStack,
    ): PlacementCandidate? {
        val safePitch = sanitizePitch(pitch, player.rotationPitch)
        if (hasCachedCandidateForCurrentTick(yaw, safePitch)) return cachedCandidate
        val candidate = findBelowPlacement(player, yaw, safePitch, heldStack, now() + 8L)
        cacheCandidate(candidate, yaw, safePitch)
        return candidate
    }

    private fun getBlockDerivedSilentPitch(
        player: EntityPlayerSP,
        candidate: PlacementCandidate,
        fallbackPitch: Float,
    ): Float {
        val derived = computePitchToHitVec(player, candidate.hitVec)
        return sanitizePitch(derived ?: candidate.pitch, fallbackPitch)
    }

    private fun cacheCandidate(candidate: PlacementCandidate?, yaw: Float, pitch: Float) {
        cachedCandidate = candidate
        cachedCandidateTick = currentClientTick
        cachedCandidateYaw = yaw
        cachedCandidatePitch = pitch
        candidateResolvedThisTick = candidate != null
    }

    private fun hasCachedCandidateForCurrentTick(yaw: Float, pitch: Float): Boolean {
        if (cachedCandidateTick != currentClientTick || !candidateResolvedThisTick || cachedCandidate == null) return false
        if (cachedCandidateYaw.isNaN() || cachedCandidatePitch.isNaN()) return false
        return abs(wrapAngle(yaw - cachedCandidateYaw)) <= 0.75f && abs(pitch - cachedCandidatePitch) <= 0.75f
    }

    private fun clearCachedCandidate() {
        cachedCandidate = null
        cachedCandidateTick = Int.MIN_VALUE
        cachedCandidateYaw = Float.NaN
        cachedCandidatePitch = Float.NaN
        candidateResolvedThisTick = false
    }

    private fun findBelowPlacement(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs) return null
        val cursorRayCandidate = findDirectCursorRayPlacement(player, yaw, currentPitch, heldStack)
        if (cursorRayCandidate != null) return cursorRayCandidate

        val modeCheck = getConditionModeCheck(player)
        forcedModeCheck = modeCheck
        var result: PlacementCandidate? = null
        if (modeCheck == 1) {
            val straightGroundException = isStraightPreviousTickCenterOnGroundSupport(player)
            val straightCenterBelowAir = isStraightCenterBelowAir(player)
            val tryPreviousVisibleFirst = straightGroundException || !isCursorDirectedAtBlock(yaw, currentPitch) ||
                isNearStraightSupportEdge(player) || straightCenterBelowAir

            if (straightCenterBelowAir) {
                result = findBelowPlayerAirborneFallback(player, yaw, currentPitch, heldStack, max(deadlineMs, now() + 4L))
            }
            if (result == null && tryPreviousVisibleFirst) {
                result = findStraightPreviousVisibleFaceFallback(player, yaw, currentPitch, heldStack, deadlineMs)
            }
            if (result == null && straightGroundException) {
                result = findStraightGroundExceptionCandidate(player, yaw, currentPitch, heldStack, deadlineMs)
            }
            if (result == null) {
                result = findStraightLegacyLaneFallback(player, yaw, currentPitch, heldStack, deadlineMs)
            }
            if (result == null && !tryPreviousVisibleFirst) {
                result = findStraightPreviousVisibleFaceFallback(player, yaw, currentPitch, heldStack, deadlineMs)
            }
            if (result == null) {
                result = findPreviousBlockAirborneFallback(player, yaw, currentPitch, heldStack, max(deadlineMs, now() + 4L))
            }
        } else {
            val diagonalDeadline = max(deadlineMs, now() + 10L)
            result = findBelowPlacementForSupport(player, yaw, currentPitch, heldStack, null, -1, diagonalDeadline)
            if (result == null) {
                result = findBelowPlayerAirborneFallback(player, yaw, currentPitch, heldStack, diagonalDeadline)
            }
            if (result == null) {
                result = findNearestSupportToBelowPlayerFallback(player, yaw, currentPitch, heldStack, diagonalDeadline)
            }
            if (result == null) {
                result = findLegacyBelowPlacement(player, yaw, currentPitch, heldStack, diagonalDeadline)
            }
        }
        forcedModeCheck = 0
        return result
    }

    private fun findDirectCursorRayPlacement(
        player: EntityPlayerSP,
        yaw: Float,
        pitch: Float,
        heldStack: ItemStack,
    ): PlacementCandidate? {
        if (!isUsableBlockStack(heldStack)) return null
        val traced = rayCast(yaw, pitch, reach()) ?: return null
        val supportPos = traced.supportPos
        val face = traced.face
        if (face == 0) return null
        val targetPos = offsetPos(supportPos, face)
        if (!isPlacementTargetAvailable(player, targetPos)) return null
        if (!isSupportAvailable(supportPos[0], supportPos[1], supportPos[2])) return null
        if (shouldRejectStraightSideSwitch(player, targetPos, face)) return null
        val tracedPitch = pitch.coerceIn(-89f, 89f)
        return PlacementCandidate(tracedPitch, supportPos, face, traced.hitVec, targetPos)
    }

    private fun findStraightGroundExceptionCandidate(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        val previousForcedMode = forcedModeCheck
        forcedModeCheck = 2
        var candidate = findBelowPlacementForSupport(player, yaw, currentPitch, heldStack, null, -1, deadlineMs)
        if (candidate == null) {
            candidate = findBelowPlayerAirborneFallback(player, yaw, currentPitch, heldStack, max(deadlineMs, now() + 4L))
        }
        if (candidate == null) {
            candidate = findNearestSupportToBelowPlayerFallback(player, yaw, currentPitch, heldStack, max(deadlineMs, now() + 4L))
        }
        forcedModeCheck = previousForcedMode
        return candidate
    }

    private fun findPreviousBlockAirborneFallback(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (!hasValidLastSupportFace(player) || now() >= deadlineMs) return null
        val support = lastSupportPos ?: return null
        val exactTarget = offsetPos(support, lastSupportFace)
        if (!isPlacementTargetAvailable(player, exactTarget)) return null
        val diagonal = isDiagonalMovementContext(player)
        return findPitchPlacementForTarget(
            player, yaw, currentPitch, exactTarget, heldStack, support, lastSupportFace,
            deadlineMs, false, diagonal,
        )
    }

    private fun findStraightLegacyLaneFallback(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs) return null
        val currentY = getCurrentBelowTargetY(player)
        val strictY = getStrictBelowTargetY(player)
        val previousY = getPreviousBelowTargetY(player)
        val upwardY = if (isStraightAscendingContext(player)) currentY + 1 else Int.MIN_VALUE

        val laneTargets = ArrayList<IntArray>()
        addBelowTarget(player, laneTargets, getCursorStartTargetAtY(player, yaw, currentPitch, currentY))
        addBelowTarget(player, laneTargets, getCursorPlacedTargetFromRay(yaw, currentPitch, currentY))
        addBelowTarget(player, laneTargets, getCursorTargetAtY(player, yaw, currentPitch, currentY))
        if (strictY != currentY) {
            addBelowTarget(player, laneTargets, getCursorStartTargetAtY(player, yaw, currentPitch, strictY))
            addBelowTarget(player, laneTargets, getCursorPlacedTargetFromRay(yaw, currentPitch, strictY))
            addBelowTarget(player, laneTargets, getCursorTargetAtY(player, yaw, currentPitch, strictY))
        }
        if (previousY != currentY && previousY != strictY) {
            addBelowTarget(player, laneTargets, getCursorStartTargetAtY(player, yaw, currentPitch, previousY))
            addBelowTarget(player, laneTargets, getCursorPlacedTargetFromRay(yaw, currentPitch, previousY))
            addBelowTarget(player, laneTargets, getCursorTargetAtY(player, yaw, currentPitch, previousY))
        }
        if (upwardY != Int.MIN_VALUE && upwardY != currentY && upwardY != strictY && upwardY != previousY) {
            addBelowTarget(player, laneTargets, getCursorStartTargetAtY(player, yaw, currentPitch, upwardY))
            addBelowTarget(player, laneTargets, getCursorPlacedTargetFromRay(yaw, currentPitch, upwardY))
            addBelowTarget(player, laneTargets, getCursorTargetAtY(player, yaw, currentPitch, upwardY))
        }

        for (targetPos in laneTargets) {
            if (now() >= deadlineMs) return null
            if (!isStraightLaneTargetAvailable(player, targetPos, currentY, strictY, previousY, upwardY)) continue
            val candidate = findLegacyPitchPlacementForTarget(player, yaw, currentPitch, targetPos, heldStack, null, deadlineMs)
            if (candidate != null) return candidate
        }
        return null
    }

    private fun isCursorDirectedAtBlock(yaw: Float, pitch: Float): Boolean = rayCast(yaw, pitch, reach()) != null

    private fun isStraightCenterBelowAir(player: EntityPlayerSP): Boolean =
        isReplaceableName(blockNameAt(floor(player.posX).toInt(), getCurrentBelowTargetY(player), floor(player.posZ).toInt()), true)

    private fun isStraightPreviousTickCenterOnGroundSupport(player: EntityPlayerSP): Boolean =
        !isReplaceableName(
            blockNameAt(floor(player.lastTickPosX).toInt(), floor(player.lastTickPosY).toInt() - 1, floor(player.lastTickPosZ).toInt()),
            true,
        )

    private fun isNearStraightSupportEdge(player: EntityPlayerSP): Boolean {
        val support = lastSupportPos ?: return false
        if (lastSupportFace < 2) return false
        val localX = player.posX - support[0]
        val localZ = player.posZ - support[2]
        if (isPastStraightSupportEdgeThreshold(lastSupportFace, localX, localZ)) return true
        if (player.motionX * player.motionX + player.motionZ * player.motionZ < 1.0E-4) return false
        if (!isMovingTowardStraightSupportEdge(lastSupportFace, player.motionX, player.motionZ)) return false
        return isPastStraightSupportEdgeThreshold(lastSupportFace, localX + player.motionX * 1.45, localZ + player.motionZ * 1.45)
    }

    private fun isPastStraightSupportEdgeThreshold(supportFace: Int, localX: Double, localZ: Double): Boolean = when (supportFace) {
        5 -> localX >= 0.52
        4 -> localX <= 0.48
        3 -> localZ >= 0.52
        2 -> localZ <= 0.48
        else -> false
    }

    private fun isMovingTowardStraightSupportEdge(supportFace: Int, motionX: Double, motionZ: Double): Boolean = when (supportFace) {
        5 -> motionX > 0.0
        4 -> motionX < 0.0
        3 -> motionZ > 0.0
        2 -> motionZ < 0.0
        else -> false
    }

    private fun findStraightPreviousVisibleFaceFallback(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs || !hasValidLastSupportFace(player)) return null
        if (lastSupportFace <= 0) return null
        val support = lastSupportPos ?: return null
        val targetPos = offsetPos(support, lastSupportFace)
        if (!isPlacementTargetAvailable(player, targetPos)) return null
        return findPitchPlacementForTarget(
            player, yaw, currentPitch, targetPos, heldStack, support, lastSupportFace,
            deadlineMs, true, true,
        )
    }

    private fun getBelowPlayerFallbackEndpoints(
        player: EntityPlayerSP,
        yaw: Float,
        pitch: Float,
        targetY: Int,
    ): List<IntArray> {
        val endpoints = ArrayList<IntArray>()
        if (!isDiagonalMovementContext(player)) {
            if (!player.onGround) {
                addBelowTargetIfUnique(player, endpoints, getFeetBelowTargetAtY(player, targetY))
                addBelowTargetIfUnique(player, endpoints, getMotionBelowTargetAtY(player, targetY, 1.0))
                addBelowTargetIfUnique(player, endpoints, getMotionBelowTargetAtY(player, targetY, 1.7))
            }
            addBelowTargetIfUnique(player, endpoints, getCursorStartTargetAtY(player, yaw, pitch, targetY))
            addBelowTargetIfUnique(player, endpoints, getCursorPlacedTargetFromRay(yaw, pitch, targetY))
            addBelowTargetIfUnique(player, endpoints, getCursorTargetAtY(player, yaw, pitch, targetY))
            return endpoints
        }
        addBelowTargetIfUnique(player, endpoints, getMotionBelowTargetAtY(player, targetY, 1.0))
        addBelowTargetIfUnique(player, endpoints, getMotionBelowTargetAtY(player, targetY, 1.7))
        return endpoints
    }

    private fun findBelowPlayerAirborneFallback(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs) return null
        val playerBelowY = getCurrentBelowTargetY(player)
        val diagonal = isDiagonalMovementContext(player)
        val allowNonCursorTarget = diagonal || !player.onGround
        val fallbackTargets = ArrayList<IntArray>()
        for (endpoint in getBelowPlayerFallbackEndpoints(player, yaw, currentPitch, playerBelowY)) {
            addBelowTarget(player, fallbackTargets, endpoint)
        }
        for (targetPos in fallbackTargets) {
            if (now() >= deadlineMs) return null
            if (!isPlacementTargetAvailable(player, targetPos)) continue
            val candidate = findPitchPlacementForTarget(
                player, yaw, currentPitch, targetPos, heldStack, null, -1, deadlineMs, false, allowNonCursorTarget,
            )
            if (candidate != null) return candidate
        }
        return null
    }

    private fun findNearestSupportToBelowPlayerFallback(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs) return null
        val targetY = getCurrentBelowTargetY(player)
        val belowPlayer = getFeetBelowTargetAtY(player, targetY)
        if (belowPlayer == null || hasDirectSupportNeighbor(belowPlayer)) return null

        val searchOrigin = getPathStartTowardBelowPlayer(player, targetY, belowPlayer)
        val nearestStart = findNearestSupportedReplaceableTarget(player, searchOrigin, belowPlayer, targetY, deadlineMs) ?: return null
        val requiredPath = rasterizeHorizontalLineAtY(nearestStart, belowPlayer, targetY, 64)
        for (i in requiredPath.indices.reversed()) {
            if (now() >= deadlineMs) return null
            val pathPos = requiredPath[i]
            if (!isPlacementTargetAvailable(player, pathPos)) continue
            val candidate = findPitchPlacementForTarget(
                player, yaw, currentPitch, pathPos, heldStack, null, -1, deadlineMs, false, true,
            )
            if (candidate != null) return candidate
        }
        return null
    }

    private fun findNearestSupportedReplaceableTarget(
        player: EntityPlayerSP,
        origin: IntArray?,
        belowPlayer: IntArray?,
        targetY: Int,
        deadlineMs: Long,
    ): IntArray? {
        if (origin == null || belowPlayer == null || now() >= deadlineMs) return null
        for (radius in 0..3) {
            var bestAtRadius: IntArray? = null
            var bestScore = Double.POSITIVE_INFINITY
            for (dx in -radius..radius) {
                val dzAbs = radius - abs(dx)
                val positive = intArrayOf(origin[0] + dx, targetY, origin[2] + dzAbs)
                if (isPlacementTargetAvailable(player, positive) && hasDirectSupportNeighbor(positive)) {
                    val score = scoreAirPathStartCandidate(positive, belowPlayer, origin)
                    if (score < bestScore) {
                        bestScore = score
                        bestAtRadius = positive
                    }
                }
                if (dzAbs == 0) continue
                val negative = intArrayOf(origin[0] + dx, targetY, origin[2] - dzAbs)
                if (isPlacementTargetAvailable(player, negative) && hasDirectSupportNeighbor(negative)) {
                    val score = scoreAirPathStartCandidate(negative, belowPlayer, origin)
                    if (score < bestScore) {
                        bestScore = score
                        bestAtRadius = negative
                    }
                }
            }
            if (bestAtRadius != null) return bestAtRadius
        }
        return null
    }

    private fun scoreAirPathStartCandidate(candidate: IntArray, belowPlayer: IntArray, origin: IntArray): Double {
        val sampleY = candidate[1] + 0.5
        val goalDistSq = distSq(
            candidate[0] + 0.5, sampleY, candidate[2] + 0.5,
            belowPlayer[0] + 0.5, sampleY, belowPlayer[2] + 0.5,
        )
        val originDistSq = distSq(
            candidate[0] + 0.5, sampleY, candidate[2] + 0.5,
            origin[0] + 0.5, sampleY, origin[2] + 0.5,
        )
        return goalDistSq * 4.0 + originDistSq
    }

    private fun getPathStartTowardBelowPlayer(player: EntityPlayerSP, targetY: Int, fallback: IntArray): IntArray {
        var pathStart = lastPlacedPos
        if (pathStart == null || pathStart[1] != targetY) pathStart = null
        if (pathStart == null) pathStart = getMotionBelowTargetAtY(player, targetY, 1.7)
        if (pathStart == null) pathStart = getMotionBelowTargetAtY(player, targetY, 1.0)
        return pathStart ?: fallback
    }

    private fun hasValidLastPlacedPos(player: EntityPlayerSP): Boolean {
        val last = lastPlacedPos ?: return false
        return isWithinReach(player, last) && isSupportAvailable(last[0], last[1], last[2]) &&
            !isInteractable(last[0], last[1], last[2])
    }

    private fun hasValidLastSupportFace(player: EntityPlayerSP): Boolean {
        val support = lastSupportPos ?: return false
        if (lastSupportFace < 0) return false
        return isWithinReach(player, support) && isSupportAvailable(support[0], support[1], support[2]) &&
            !isInteractable(support[0], support[1], support[2])
    }

    private fun findLegacyBelowPlacement(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs || !isUsableBlockStack(heldStack)) return null
        if (isDiagonalMovementContext(player)) {
            val diagonalCandidate = findLegacyDiagonalPlacement(player, yaw, currentPitch, heldStack, deadlineMs)
            if (diagonalCandidate != null) return diagonalCandidate
        }
        if (hasValidLastPlacedPos(player)) {
            val preferred = findLegacyBelowPlacementForSupport(player, yaw, currentPitch, heldStack, lastPlacedPos, deadlineMs)
            if (preferred != null) return preferred
        }
        return findLegacyBelowPlacementForSupport(player, yaw, currentPitch, heldStack, null, deadlineMs)
    }

    private fun findLegacyDiagonalPlacement(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs) return null
        val diagonalTargets = ArrayList<IntArray>()
        val currentY = getCurrentBelowTargetY(player)
        val strictY = getStrictBelowTargetY(player)
        for (endpoint in getBelowPlayerFallbackEndpoints(player, yaw, currentPitch, currentY)) {
            addBelowTarget(player, diagonalTargets, endpoint)
        }
        if (strictY != currentY) {
            for (endpoint in getBelowPlayerFallbackEndpoints(player, yaw, currentPitch, strictY)) {
                addBelowTarget(player, diagonalTargets, endpoint)
            }
        }
        if (diagonalTargets.isEmpty()) return null
        val preferredSupportPos = if (hasValidLastPlacedPos(player)) lastPlacedPos else null
        for (targetPos in diagonalTargets) {
            if (now() >= deadlineMs) return null
            if (!isPlacementTargetAvailable(player, targetPos)) continue
            val candidate = findLegacyPitchPlacementForTarget(player, yaw, currentPitch, targetPos, heldStack, preferredSupportPos, deadlineMs)
            if (candidate != null) return candidate
        }
        if (preferredSupportPos == null) return null
        for (targetPos in diagonalTargets) {
            if (now() >= deadlineMs) return null
            if (!isPlacementTargetAvailable(player, targetPos)) continue
            val candidate = findLegacyPitchPlacementForTarget(player, yaw, currentPitch, targetPos, heldStack, null, deadlineMs)
            if (candidate != null) return candidate
        }
        return null
    }

    private fun findLegacyBelowPlacementForSupport(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        preferredSupportPos: IntArray?,
        deadlineMs: Long,
    ): PlacementCandidate? {
        for (targetPos in getMessageStyleBelowTargets(player)) {
            if (now() >= deadlineMs) return null
            if (!isPlacementTargetAvailable(player, targetPos)) continue
            val candidate = findLegacyPitchPlacementForTarget(player, yaw, currentPitch, targetPos, heldStack, preferredSupportPos, deadlineMs)
            if (candidate != null) return candidate
        }
        return null
    }

    private fun findLegacyPitchPlacementForTarget(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        targetPos: IntArray,
        heldStack: ItemStack,
        preferredSupportPos: IntArray?,
        deadlineMs: Long,
    ): PlacementCandidate? {
        val clampedBasePitch = currentPitch.coerceIn(40f, 89f)
        val direct = tryLegacyPitch(yaw, clampedBasePitch, targetPos, preferredSupportPos, deadlineMs)
        if (direct != null) return direct
        for (offset in 1..49) {
            if (now() >= deadlineMs) return null
            val up = clampedBasePitch + offset
            if (up <= 89f) {
                val candidate = tryLegacyPitch(yaw, up, targetPos, preferredSupportPos, deadlineMs)
                if (candidate != null) return candidate
            }
            val down = clampedBasePitch - offset
            if (down >= 40f) {
                val candidate = tryLegacyPitch(yaw, down, targetPos, preferredSupportPos, deadlineMs)
                if (candidate != null) return candidate
            }
        }
        return null
    }

    private fun tryLegacyPitch(
        yaw: Float,
        pitch: Float,
        targetPos: IntArray,
        preferredSupportPos: IntArray?,
        deadlineMs: Long,
    ): PlacementCandidate? {
        if (now() >= deadlineMs) return null
        val traced = rayCast(yaw, pitch, reach()) ?: return null
        val supportPos = traced.supportPos
        val face = traced.face
        if (preferredSupportPos != null && !posEquals(supportPos, preferredSupportPos)) return null
        if (face == 0) return null
        if (isReplaceable(supportPos[0], supportPos[1], supportPos[2]) ||
            isInteractable(supportPos[0], supportPos[1], supportPos[2])
        ) return null
        val placedPos = offsetPos(supportPos, face)
        if (!posEquals(placedPos, targetPos)) return null
        return PlacementCandidate(min(pitch, 89f), supportPos, face, traced.hitVec, placedPos)
    }

    private fun getMessageStyleBelowTargets(player: EntityPlayerSP): List<IntArray> {
        val offsets = doubleArrayOf(0.0, 0.29, -0.29)
        val maxY = floor(player.posY).toInt() - 1
        val minY = floor(player.posY).toInt() - 2
        val targets = ArrayList<IntArray>()
        for (targetY in maxY downTo minY) {
            for (xOffset in offsets) {
                for (zOffset in offsets) {
                    targets.add(intArrayOf(floor(player.posX + xOffset).toInt(), targetY, floor(player.posZ + zOffset).toInt()))
                }
            }
        }
        return targets
    }

    private fun findBelowPlacementForSupport(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        heldStack: ItemStack,
        preferredSupportPos: IntArray?,
        preferredSupportFace: Int,
        deadlineMs: Long,
    ): PlacementCandidate? {
        val diagonal = isDiagonalMovementContext(player)
        for (targetPos in getBelowTargets(player, yaw, currentPitch)) {
            if (now() >= deadlineMs) return null
            if (!isPlacementTargetAvailable(player, targetPos)) continue
            if (!isStrictOneBelowPlayer(player, targetPos)) continue
            val candidate = findPitchPlacementForTarget(
                player, yaw, currentPitch, targetPos, heldStack, preferredSupportPos, preferredSupportFace,
                deadlineMs, false, diagonal,
            )
            if (candidate != null) return candidate
        }
        return null
    }

    private fun isWithinReach(player: EntityPlayerSP, pos: IntArray): Boolean {
        val eyes = getEyes(player)
        val cx = pos[0].toDouble().coerceAtLeast(min(eyes.xCoord, pos[0] + 1.0))
        val cy = pos[1].toDouble().coerceAtLeast(min(eyes.yCoord, pos[1] + 1.0))
        val cz = pos[2].toDouble().coerceAtLeast(min(eyes.zCoord, pos[2] + 1.0))
        val dx = eyes.xCoord - cx
        val dy = eyes.yCoord - cy
        val dz = eyes.zCoord - cz
        return dx * dx + dy * dy + dz * dz <= reach() * reach()
    }

    private fun findPitchPlacementForTarget(
        player: EntityPlayerSP,
        yaw: Float,
        currentPitch: Float,
        targetPos: IntArray?,
        heldStack: ItemStack,
        preferredSupportPos: IntArray?,
        preferredSupportFace: Int,
        deadlineMs: Long,
        requireLookAlignment: Boolean,
        allowNonCursorTarget: Boolean,
    ): PlacementCandidate? {
        if (now() >= deadlineMs || targetPos == null) return null
        val effectiveAllowNonCursorTarget = allowNonCursorTarget || shouldAllowPlayerOneNonCursorTarget(player, targetPos)
        if (!effectiveAllowNonCursorTarget && !isCursorOrBelowPlayerTarget(player, targetPos, yaw, currentPitch)) return null
        if (!isPlacementTargetAvailable(player, targetPos)) return null

        var bestCandidate: PlacementCandidate? = null
        var bestScore = Double.POSITIVE_INFINITY
        for (placeFace in getAllowedPlaceFacesForContext(player, yaw)) {
            if (now() >= deadlineMs) break
            if (shouldRejectStraightSideSwitch(player, targetPos, placeFace)) continue
            val supportPos = offsetPos(targetPos, opposite(placeFace))
            if (preferredSupportPos != null && !posEquals(supportPos, preferredSupportPos)) continue
            if (preferredSupportFace >= 0 && placeFace != preferredSupportFace) continue
            if (!isSupportAvailable(supportPos[0], supportPos[1], supportPos[2])) continue
            if (!isWithinReach(player, supportPos)) continue

            val hitOffsets = extendedFaceHitOffsets
            for (primaryOffset in hitOffsets) {
                for (secondaryOffset in hitOffsets) {
                    if (now() >= deadlineMs) break
                    val hitVec = getSupportFaceHitVec(supportPos, placeFace, primaryOffset, secondaryOffset)
                    val candidate = buildPlacementCandidateForHitVec(
                        player, yaw, targetPos, supportPos, placeFace, hitVec, requireLookAlignment, effectiveAllowNonCursorTarget,
                    ) ?: continue
                    val candidateScore = scorePlacementCandidate(player, currentPitch, candidate.pitch, placeFace, primaryOffset, secondaryOffset)
                    if (candidateScore < bestScore) {
                        bestScore = candidateScore
                        bestCandidate = candidate
                    }
                }
            }
        }
        if (bestCandidate == null && preferredSupportPos != null && preferredSupportFace >= 0) {
            return findRayAlignedPitchCandidate(yaw, currentPitch, targetPos, preferredSupportPos, preferredSupportFace, deadlineMs)
        }
        return bestCandidate
    }

    private fun findRayAlignedPitchCandidate(
        yaw: Float,
        currentPitch: Float,
        targetPos: IntArray,
        supportPos: IntArray,
        placeFace: Int,
        deadlineMs: Long,
    ): PlacementCandidate? {
        val clampedBasePitch = currentPitch.coerceIn(40f, 89f)
        for (offset in 0..49) {
            if (now() >= deadlineMs) return null
            val upPitch = clampedBasePitch + offset
            if (upPitch <= 89f) {
                val candidate = tryRayAlignedPitch(yaw, upPitch, targetPos, supportPos, placeFace)
                if (candidate != null) return candidate
            }
            if (offset == 0) continue
            val downPitch = clampedBasePitch - offset
            if (downPitch >= 40f) {
                val candidate = tryRayAlignedPitch(yaw, downPitch, targetPos, supportPos, placeFace)
                if (candidate != null) return candidate
            }
        }
        return null
    }

    private fun tryRayAlignedPitch(
        yaw: Float,
        pitch: Float,
        targetPos: IntArray,
        supportPos: IntArray,
        placeFace: Int,
    ): PlacementCandidate? {
        val traced = rayCast(yaw, pitch, reach()) ?: return null
        if (!posEquals(traced.supportPos, supportPos) || traced.face != placeFace) return null
        val tracedPlaced = offsetPos(traced.supportPos, traced.face)
        if (!posEquals(tracedPlaced, targetPos)) return null
        return PlacementCandidate(pitch, traced.supportPos, traced.face, traced.hitVec, tracedPlaced)
    }

    private fun scorePlacementCandidate(
        player: EntityPlayerSP,
        currentPitch: Float,
        candidatePitchValue: Float,
        placeFace: Int,
        primaryOffset: Double,
        secondaryOffset: Double,
    ): Double {
        val pitchPenalty = abs(wrapAngle(candidatePitchValue - currentPitch)).toDouble()
        val centerPenalty = abs(primaryOffset - 0.5) + abs(secondaryOffset - 0.5)
        val facePenalty = if (placeFace == 1) 0.0 else 0.35
        val straightSidePenalty = getStraightSideSwitchPenalty(player, placeFace)
        return pitchPenalty + centerPenalty * 2.0 + facePenalty + straightSidePenalty
    }

    private fun getStraightSideSwitchPenalty(player: EntityPlayerSP, placeFace: Int): Double {
        if (getConditionModeCheck(player) != 1) return 0.0
        if (lastSupportFace < 2) return 0.0
        if (placeFace == lastSupportFace) return 0.0
        return 0.8
    }

    private fun shouldRejectStraightSideSwitch(player: EntityPlayerSP, targetPos: IntArray?, placeFace: Int): Boolean {
        if (targetPos == null || getConditionModeCheck(player) != 1) return false
        if (placeFace < 2) return false
        if (lastSupportFace < 2) return false
        if (placeFace == lastSupportFace) return false
        if (isNearStraightSupportEdge(player)) return false
        val laneSupportPos = offsetPos(targetPos, opposite(lastSupportFace))
        return isSupportAvailable(laneSupportPos[0], laneSupportPos[1], laneSupportPos[2]) && isWithinReach(player, laneSupportPos)
    }

    private fun buildPlacementCandidateForHitVec(
        player: EntityPlayerSP,
        yaw: Float,
        targetPos: IntArray,
        supportPos: IntArray,
        placeFace: Int,
        hitVec: Vec3,
        requireLookAlignment: Boolean,
        allowNonCursorTarget: Boolean,
    ): PlacementCandidate? {
        val offsetTarget = offsetPos(supportPos, placeFace)
        if (!posEquals(offsetTarget, targetPos)) return null
        if (!isStrictOneBelowPlayer(player, offsetTarget)) return null
        val pitch = computePitchToHitVec(player, hitVec) ?: return null
        if (!isPlacementLookAligned(yaw, pitch, supportPos, placeFace, targetPos)) return null
        if (!(allowNonCursorTarget || isDiagonalMovementContext(player) || isSupportFaceVisible(player, supportPos, placeFace, hitVec))) return null
        return PlacementCandidate(pitch, supportPos, placeFace, hitVec, offsetTarget)
    }

    private fun getAllowedPlaceFacesForContext(player: EntityPlayerSP, yaw: Float): IntArray {
        if (getConditionModeCheck(player) != 1) return allowedPlaceFaces
        val forward = getStraightForwardFacing(player, yaw)
        return intArrayOf(rotateY(forward), rotateYCCW(forward), forward, opposite(forward), 1)
    }

    private fun isPlacementLookAligned(
        yaw: Float,
        pitch: Float,
        supportPos: IntArray?,
        placeFace: Int,
        targetPos: IntArray?,
    ): Boolean {
        if (supportPos == null || placeFace < 0 || targetPos == null) return false
        val traced = rayCast(yaw, pitch, reach()) ?: return false
        if (!posEquals(traced.supportPos, supportPos) || traced.face != placeFace) return false
        return posEquals(offsetPos(traced.supportPos, traced.face), targetPos)
    }

    private fun isSupportFaceVisible(player: EntityPlayerSP, supportPos: IntArray, placeFace: Int, hitVec: Vec3): Boolean {
        val eyes = getEyes(player)
        val dx = hitVec.xCoord - eyes.xCoord
        val dy = hitVec.yCoord - eyes.yCoord
        val dz = hitVec.zCoord - eyes.zCoord
        val distance = sqrt(dx * dx + dy * dy + dz * dz)
        if (distance < 1.0E-4) return false
        val traceYaw = (Math.toDegrees(Math.atan2(dz, dx)) - 90.0).toFloat()
        val tracePitch = (-Math.toDegrees(Math.atan2(dy, sqrt(dx * dx + dz * dz)))).toFloat()
        val traced = rayCast(traceYaw, tracePitch, distance + 0.5) ?: return false
        return posEquals(traced.supportPos, supportPos) && traced.face == placeFace
    }

    private fun getSupportFaceHitVec(supportPos: IntArray, placeFace: Int, primaryOffset: Double, secondaryOffset: Double): Vec3 {
        val primary = primaryOffset.coerceIn(0.001, 0.999)
        val secondary = secondaryOffset.coerceIn(0.001, 0.999)
        return when (placeFace) {
            2 -> Vec3(supportPos[0] + primary, supportPos[1] + secondary, supportPos[2] + 0.001)
            3 -> Vec3(supportPos[0] + primary, supportPos[1] + secondary, supportPos[2] + 0.999)
            5 -> Vec3(supportPos[0] + 0.999, supportPos[1] + primary, supportPos[2] + secondary)
            4 -> Vec3(supportPos[0] + 0.001, supportPos[1] + primary, supportPos[2] + secondary)
            0 -> Vec3(supportPos[0] + primary, supportPos[1] + 0.001, supportPos[2] + secondary)
            else -> Vec3(supportPos[0] + primary, supportPos[1] + 0.999, supportPos[2] + secondary)
        }
    }

    private fun computePitchToHitVec(player: EntityPlayerSP, hitVec: Vec3): Float? {
        val eyes = getEyes(player)
        val dx = hitVec.xCoord - eyes.xCoord
        val dz = hitVec.zCoord - eyes.zCoord
        val horizontal = sqrt(dx * dx + dz * dz)
        val dy = hitVec.yCoord - eyes.yCoord
        val pitch = (-Math.toDegrees(Math.atan2(dy, horizontal))).toFloat()
        return pitch.coerceIn(-89f, 89f)
    }

    private fun getBelowTargets(player: EntityPlayerSP, yaw: Float, pitch: Float): List<IntArray> {
        if (cachedBelowTargetsTick == currentClientTick && cachedBelowTargets != null) return cachedBelowTargets!!
        val belowTargets = ArrayList<IntArray>()
        val diagonal = isDiagonalMovementContext(player)
        if (!diagonal) {
            val currentY = getCurrentBelowTargetY(player)
            addBelowTarget(player, belowTargets, getCursorStartTargetAtY(player, yaw, pitch, currentY))
            if (belowTargets.isEmpty()) {
                val strictY = getStrictBelowTargetY(player)
                if (strictY != currentY) addBelowTarget(player, belowTargets, getCursorStartTargetAtY(player, yaw, pitch, strictY))
            }
            if (belowTargets.isEmpty()) addBelowTarget(player, belowTargets, getCursorPlacedTargetFromRay(yaw, pitch, currentY))
            if (belowTargets.isEmpty()) {
                val strictY = getStrictBelowTargetY(player)
                if (strictY != currentY) addBelowTarget(player, belowTargets, getCursorPlacedTargetFromRay(yaw, pitch, strictY))
            }
            if (belowTargets.isEmpty()) addBelowTarget(player, belowTargets, getCursorTargetAtY(player, yaw, pitch, currentY))
        } else {
            val currentY = getCurrentBelowTargetY(player)
            addBelowTarget(player, belowTargets, getMotionBelowTargetAtY(player, currentY, 1.0))
            addBelowTarget(player, belowTargets, getMotionBelowTargetAtY(player, currentY, 1.7))
            for (endpoint in getBelowPlayerFallbackEndpoints(player, yaw, pitch, currentY)) {
                addBelowTarget(player, belowTargets, endpoint)
            }
        }
        cachedBelowTargets = belowTargets
        cachedBelowTargetsTick = currentClientTick
        return belowTargets
    }

    private fun isCursorOrBelowPlayerTarget(player: EntityPlayerSP, targetPos: IntArray?, yaw: Float, pitch: Float): Boolean {
        if (targetPos == null) return false
        if (!isDiagonalMovementContext(player)) {
            val currentY = getCurrentBelowTargetY(player)
            if (posEquals(getCursorStartTargetAtY(player, yaw, pitch, currentY), targetPos)) return true
            if (posEquals(getCursorPlacedTargetFromRay(yaw, pitch, currentY), targetPos)) return true
            val strictY = getStrictBelowTargetY(player)
            if (strictY != currentY) {
                if (posEquals(getCursorStartTargetAtY(player, yaw, pitch, strictY), targetPos)) return true
                if (posEquals(getCursorPlacedTargetFromRay(yaw, pitch, strictY), targetPos)) return true
            }
            if (isCursorInsideTargetAtY(player, targetPos, yaw, pitch, currentY)) return true
            return posEquals(getCursorTargetAtY(player, yaw, pitch, currentY), targetPos)
        }
        val strictY = getStrictBelowTargetY(player)
        if (isBelowPlayerTargetAtY(player, targetPos, strictY, yaw, pitch)) return true
        return isBelowPlayerTargetAtY(player, targetPos, getCurrentBelowTargetY(player), yaw, pitch)
    }

    private fun isBelowPlayerTargetAtY(player: EntityPlayerSP, targetPos: IntArray, targetY: Int, yaw: Float, pitch: Float): Boolean {
        for (candidate in getBelowPlayerFallbackEndpoints(player, yaw, pitch, targetY)) {
            if (posEquals(targetPos, candidate)) return true
        }
        return false
    }

    private fun getFeetBelowTargetAtY(player: EntityPlayerSP, targetY: Int): IntArray =
        intArrayOf(floor(player.posX).toInt(), targetY, floor(player.posZ).toInt())

    private fun shouldAllowPlayerOneNonCursorTarget(player: EntityPlayerSP, targetPos: IntArray?): Boolean {
        if (targetPos == null) return false
        if (isDiagonalMovementContext(player) || player.onGround) return false
        if (!isPlayerHitboxFullyInsideSingleBlockColumn(player)) return false
        if (!hasValidLastSupportFace(player)) return false
        if (lastSupportFace == 0) return false
        val support = lastSupportPos ?: return false
        val continuationTarget = offsetPos(support, lastSupportFace)
        if (!posEquals(targetPos, continuationTarget)) return false
        val targetY = targetPos[1]
        val currentY = getCurrentBelowTargetY(player)
        val strictY = getStrictBelowTargetY(player)
        if (targetY != currentY && targetY != strictY) return false
        val feetBelow = getFeetBelowTargetAtY(player, targetY)
        val horizontalDistance = abs(targetPos[0] - feetBelow[0]) + abs(targetPos[2] - feetBelow[2])
        return horizontalDistance <= 1
    }

    private fun isPlayerHitboxFullyInsideSingleBlockColumn(player: EntityPlayerSP): Boolean {
        val half = player.width / 2.0
        val minX = floor(player.posX - half + 1.0E-4).toInt()
        val maxX = floor(player.posX + half - 1.0E-4).toInt()
        if (minX != maxX) return false
        val minZ = floor(player.posZ - half + 1.0E-4).toInt()
        val maxZ = floor(player.posZ + half - 1.0E-4).toInt()
        return minZ == maxZ
    }

    private fun getMotionBelowTargetAtY(player: EntityPlayerSP, targetY: Int, multiplier: Double): IntArray =
        intArrayOf(
            floor(player.posX + player.motionX * multiplier).toInt(),
            targetY,
            floor(player.posZ + player.motionZ * multiplier).toInt(),
        )

    private fun hasDirectSupportNeighbor(targetPos: IntArray): Boolean {
        for (placeFace in allowedPlaceFaces) {
            val supportPos = offsetPos(targetPos, opposite(placeFace))
            if (isSupportAvailable(supportPos[0], supportPos[1], supportPos[2])) return true
        }
        return false
    }

    private fun addBelowTargetIfUnique(player: EntityPlayerSP, targets: MutableList<IntArray>, candidate: IntArray?) {
        if (candidate == null) return
        if (!isStrictOneBelowPlayer(player, candidate)) return
        for (existing in targets) if (posEquals(existing, candidate)) return
        targets.add(candidate)
    }

    private fun addBelowTarget(player: EntityPlayerSP, targets: MutableList<IntArray>, candidate: IntArray?) =
        addBelowTargetIfUnique(player, targets, candidate)

    private fun rasterizeHorizontalLineAtY(start: IntArray, end: IntArray, y: Int, maxSteps: Int): List<IntArray> {
        val line = ArrayList<IntArray>()
        var x0 = start[0]
        var z0 = start[2]
        val x1 = end[0]
        val z1 = end[2]
        val dx = abs(x1 - x0)
        val dz = abs(z1 - z0)
        val sx = x1.compareTo(x0)
        val sz = z1.compareTo(z0)
        var movedX = 0
        var movedZ = 0
        for (steps in 0 until maxSteps) {
            line.add(intArrayOf(x0, y, z0))
            if ((x0 == x1 && z0 == z1) || (movedX >= dx && movedZ >= dz)) break
            if (movedX >= dx) {
                z0 += sz
                movedZ++
            } else if (movedZ >= dz) {
                x0 += sx
                movedX++
            } else if ((1 + 2 * movedX) * dz < (1 + 2 * movedZ) * dx) {
                x0 += sx
                movedX++
            } else {
                z0 += sz
                movedZ++
            }
        }
        return line
    }

    private fun getDetectedModeCheck(player: EntityPlayerSP): Int {
        val forwardInput = abs(player.movementInput.moveForward)
        val strafeInput = abs(player.movementInput.moveStrafe)
        if (forwardInput >= 0.08f || strafeInput >= 0.08f) {
            return if (forwardInput >= 0.08f && strafeInput >= 0.08f) 1 else 2
        }
        val direction = getMotionDirectionComponents(player) ?: return 1
        val angleDeg = Math.toDegrees(Math.atan2(direction[1], direction[0]))
        val norm90 = (angleDeg % 90.0 + 90.0) % 90.0
        return if (abs(norm90 - 45.0) <= 18.0) 2 else 1
    }

    private fun getMotionDirectionComponents(player: EntityPlayerSP): DoubleArray? {
        var dirX = player.posX - player.lastTickPosX
        var dirZ = player.posZ - player.lastTickPosZ
        var speedSq = dirX * dirX + dirZ * dirZ
        if (speedSq < 1.0E-4) {
            dirX = player.motionX
            dirZ = player.motionZ
            speedSq = dirX * dirX + dirZ * dirZ
        }
        if (speedSq < 1.0E-4) return null
        return doubleArrayOf(dirX, dirZ)
    }

    private fun getInputDirectionComponents(referenceYaw: Float): DoubleArray? {
        val forwardInput = mc.thePlayer?.movementInput?.moveForward ?: 0f
        val strafeInput = mc.thePlayer?.movementInput?.moveStrafe ?: 0f
        if (abs(forwardInput) < 0.08f && abs(strafeInput) < 0.08f) return null
        val yawRadians = Math.toRadians(referenceYaw.toDouble())
        val sinYaw = Math.sin(yawRadians)
        val cosYaw = Math.cos(yawRadians)
        val dirX = forwardInput * -sinYaw + strafeInput * cosYaw
        val dirZ = forwardInput * cosYaw - strafeInput * sinYaw
        if (dirX * dirX + dirZ * dirZ < 1.0E-4) return null
        return doubleArrayOf(dirX, dirZ)
    }

    private fun getStraightForwardFacing(player: EntityPlayerSP, fallbackYaw: Float): Int {
        var direction = getInputDirectionComponents(fallbackYaw)
        if (direction == null) direction = getMotionDirectionComponents(player)
        if (direction == null) return facingFromYaw(fallbackYaw)
        val directionYaw = (Math.toDegrees(Math.atan2(direction[1], direction[0])) - 90.0).toFloat()
        return facingFromYaw(directionYaw)
    }

    private fun getConditionModeCheck(player: EntityPlayerSP): Int =
        if (forcedModeCheck != 0) forcedModeCheck else getDetectedModeCheck(player)

    private fun isDiagonalMovementContext(player: EntityPlayerSP): Boolean = getConditionModeCheck(player) == 2

    private fun getCursorPlacedTargetFromRay(yaw: Float, pitch: Float, targetY: Int): IntArray? {
        val traced = rayCast(yaw, pitch, reach()) ?: return null
        val offsetTarget = offsetPos(traced.supportPos, traced.face)
        if (offsetTarget[1] != targetY) return null
        return offsetTarget
    }

    private fun getCursorStartTargetAtY(player: EntityPlayerSP, fallbackYaw: Float, fallbackPitch: Float, targetY: Int): IntArray? {
        val cursorPoint = getCursorIntersectionAtY(player, targetY) ?: return null
        val lookVec = getCursorLookVec(player) ?: return null
        val startX = cursorPoint.xCoord - lookVec.xCoord * 0.03
        val startZ = cursorPoint.zCoord - lookVec.zCoord * 0.03
        return intArrayOf(floor(startX).toInt(), targetY, floor(startZ).toInt())
    }

    private fun getCursorTargetAtY(player: EntityPlayerSP, fallbackYaw: Float, fallbackPitch: Float, targetY: Int): IntArray? {
        val cursorPoint = getCursorIntersectionAtY(player, targetY) ?: return null
        return intArrayOf(floor(cursorPoint.xCoord).toInt(), targetY, floor(cursorPoint.zCoord).toInt())
    }

    private fun getCursorIntersectionAtY(player: EntityPlayerSP, targetY: Int): Vec3? {
        val eyes = getEyes(player)
        val lookVec = getCursorLookVec(player) ?: return null
        if (abs(lookVec.yCoord) < 1.0E-4) return null
        val t = (targetY - eyes.yCoord) / lookVec.yCoord
        if (t <= 0.0) return null
        return Vec3(eyes.xCoord + lookVec.xCoord * t, targetY + 0.5, eyes.zCoord + lookVec.zCoord * t)
    }

    private fun getCursorLookVec(player: EntityPlayerSP): Vec3? {
        // 脚本使用 render.getRotations()（相机旋转），不使用静默旋转
        return getLookVec(player.rotationYaw, player.rotationPitch)
    }

    private fun getLookVec(yaw: Float, pitch: Float): Vec3 {
        val yawRad = Math.toRadians(yaw.toDouble())
        val pitchRad = Math.toRadians(pitch.toDouble())
        val cosPitch = Math.cos(pitchRad)
        return Vec3(-Math.sin(yawRad) * cosPitch, -Math.sin(pitchRad), Math.cos(yawRad) * cosPitch)
    }

    private fun isCursorInsideTargetAtY(player: EntityPlayerSP, targetPos: IntArray?, yaw: Float, pitch: Float, targetY: Int): Boolean {
        if (targetPos == null || targetPos[1] != targetY) return false
        val cursorPoint = getCursorIntersectionAtY(player, targetY) ?: return false
        val x = cursorPoint.xCoord
        val z = cursorPoint.zCoord
        return x >= targetPos[0] - 1.0E-6 && x <= targetPos[0] + 1.0 + 1.0E-6 &&
            z >= targetPos[2] - 1.0E-6 && z <= targetPos[2] + 1.0 + 1.0E-6
    }

    private fun isPlacementTargetAvailable(player: EntityPlayerSP, pos: IntArray?): Boolean =
        isBasePlacementTargetAvailable(player, pos) && isStrictOneBelowPlayer(player, pos!!)

    private fun isStraightLaneTargetAvailable(
        player: EntityPlayerSP,
        pos: IntArray,
        currentY: Int,
        strictY: Int,
        previousY: Int,
        upwardY: Int,
    ): Boolean {
        if (!isBasePlacementTargetAvailable(player, pos)) return false
        val targetY = pos[1]
        if (targetY == currentY || targetY == strictY) return true
        if (previousY != Int.MIN_VALUE && targetY == previousY) return true
        return upwardY != Int.MIN_VALUE && targetY == upwardY
    }

    private fun isBasePlacementTargetAvailable(player: EntityPlayerSP, pos: IntArray?): Boolean {
        if (pos == null) return false
        return isStraightTellyTarget(pos) && !isRejectedTarget(pos) &&
            !doesPlacementIntersectPlayer(player, pos) && isReplaceable(pos[0], pos[1], pos[2])
    }

    private fun doesPlacementIntersectPlayer(player: EntityPlayerSP, placePos: IntArray?): Boolean {
        if (placePos == null) return false
        if (isInsideAnyPlayerPositionCell(player, placePos)) return true

        val half = player.width / 2.0
        val height = player.height.toDouble()
        if (boxIntersectsBlock(
                player.posX - half, player.posY, player.posZ - half,
                player.posX + half, player.posY + height, player.posZ + half, placePos,
            )
        ) return true
        if (isBlockPosInsideBounds(
                placePos,
                player.posX - half, player.posY, player.posZ - half,
                player.posX + half, player.posY + height, player.posZ + half,
            )
        ) return true

        if (!shouldUseHistoricalPlayerCollisionChecks(player, placePos)) return false

        if (player.lastTickPosX != player.posX || player.lastTickPosY != player.posY || player.lastTickPosZ != player.posZ) {
            if (boxIntersectsBlock(
                    player.lastTickPosX - half, player.lastTickPosY, player.lastTickPosZ - half,
                    player.lastTickPosX + half, player.lastTickPosY + height, player.lastTickPosZ + half, placePos,
                )
            ) return true
            if (isBlockPosInsideBounds(
                    placePos,
                    player.lastTickPosX - half, player.lastTickPosY, player.lastTickPosZ - half,
                    player.lastTickPosX + half, player.lastTickPosY + height, player.lastTickPosZ + half,
                )
            ) return true
        }
        if (hasLastSentServerPos &&
            (lastSentServerPosX != player.posX || lastSentServerPosY != player.posY || lastSentServerPosZ != player.posZ)
        ) {
            if (boxIntersectsBlock(
                    lastSentServerPosX - half, lastSentServerPosY, lastSentServerPosZ - half,
                    lastSentServerPosX + half, lastSentServerPosY + height, lastSentServerPosZ + half, placePos,
                )
            ) return true
            if (isBlockPosInsideBounds(
                    placePos,
                    lastSentServerPosX - half, lastSentServerPosY, lastSentServerPosZ - half,
                    lastSentServerPosX + half, lastSentServerPosY + height, lastSentServerPosZ + half,
                )
            ) return true
        }
        return false
    }

    private fun boxIntersectsBlock(
        minX: Double, minY: Double, minZ: Double,
        maxX: Double, maxY: Double, maxZ: Double,
        pos: IntArray,
    ): Boolean = maxX > pos[0] && minX < pos[0] + 1.0 && maxY > pos[1] && minY < pos[1] + 1.0 &&
        maxZ > pos[2] && minZ < pos[2] + 1.0

    private fun isBlockPosInsideBounds(
        pos: IntArray,
        minX: Double, minY: Double, minZ: Double,
        maxX: Double, maxY: Double, maxZ: Double,
    ): Boolean {
        val bMinX = floor(minX + 1.0E-4).toInt()
        val bMaxX = floor(maxX - 1.0E-4).toInt()
        if (pos[0] < bMinX || pos[0] > bMaxX) return false
        val bMinZ = floor(minZ + 1.0E-4).toInt()
        val bMaxZ = floor(maxZ - 1.0E-4).toInt()
        if (pos[2] < bMinZ || pos[2] > bMaxZ) return false
        val bMinY = floor(minY + 1.0E-4).toInt()
        val bMaxY = floor(maxY - 1.0E-4).toInt()
        return pos[1] in bMinY..bMaxY
    }

    private fun isInsideAnyPlayerPositionCell(player: EntityPlayerSP, placePos: IntArray): Boolean {
        if (isInsidePlayerPositionCell(placePos, player.posX, player.posY, player.posZ)) return true
        if (!shouldUseHistoricalPlayerCollisionChecks(player, placePos)) return false
        if (isInsidePlayerPositionCell(placePos, player.lastTickPosX, player.lastTickPosY, player.lastTickPosZ)) return true
        return hasLastSentServerPos && isInsidePlayerPositionCell(placePos, lastSentServerPosX, lastSentServerPosY, lastSentServerPosZ)
    }

    private fun shouldUseHistoricalPlayerCollisionChecks(player: EntityPlayerSP, placePos: IntArray?): Boolean {
        if (!player.onGround) return false
        if (placePos == null) return true
        return placePos[1] > getCurrentBelowTargetY(player)
    }

    private fun isInsidePlayerPositionCell(placePos: IntArray, x: Double, y: Double, z: Double): Boolean {
        val playerX = floor(x).toInt()
        val playerY = floor(y).toInt()
        val playerZ = floor(z).toInt()
        return placePos[0] == playerX && placePos[2] == playerZ && (placePos[1] == playerY || placePos[1] == playerY + 1)
    }

    private fun isStrictOneBelowPlayer(player: EntityPlayerSP, pos: IntArray?): Boolean {
        if (pos == null) return false
        val targetY = pos[1]
        val currentY = getCurrentBelowTargetY(player)
        if (targetY == currentY) return true
        if (targetY == getStrictBelowTargetY(player)) return true
        val previousY = getPreviousBelowTargetY(player)
        if (previousY != Int.MIN_VALUE && targetY == previousY) return true
        return isStraightAscendingContext(player) && targetY == currentY + 1
    }

    private fun getStableBelowReferenceY(player: EntityPlayerSP): Double {
        var referenceY = player.posY
        if (!player.onGround && player.motionY > -0.12 && player.motionY <= 0.0) {
            referenceY = max(referenceY, player.lastTickPosY)
        }
        return referenceY
    }

    private fun getStrictBelowTargetY(player: EntityPlayerSP): Int {
        if (isDiagonalMovementContext(player)) return getCurrentBelowTargetY(player)
        var projectedY = getStableBelowReferenceY(player)
        if (!player.onGround && player.motionY < -0.12) {
            projectedY = player.posY + player.motionY * 0.75
        }
        return floor(projectedY).toInt() - 1
    }

    private fun getCurrentBelowTargetY(player: EntityPlayerSP): Int =
        floor(getStableBelowReferenceY(player)).toInt() - 1

    private fun getPreviousBelowTargetY(player: EntityPlayerSP): Int =
        floor(player.lastTickPosY).toInt() - 1

    private fun isStraightAscendingContext(player: EntityPlayerSP): Boolean {
        if (getConditionModeCheck(player) != 1) return false
        return player.motionY > 0.0 || player.posY > player.lastTickPosY + 1.0E-4
    }

    private fun isSupportAvailable(x: Int, y: Int, z: Int): Boolean {
        if (isInteractable(x, y, z)) return false
        return !isReplaceable(x, y, z)
    }

    private fun isRejectedTarget(pos: IntArray): Boolean {
        val rejectedAtTick = rejectedTargets[posKey(pos)] ?: return false
        return currentClientTick - rejectedAtTick <= 4
    }

    private fun markRejectedTarget(pos: IntArray?) {
        if (pos == null) return
        rejectedTargets[posKey(pos)] = currentClientTick
    }

    private fun pruneRejectedTargets() {
        if (rejectedTargets.isEmpty()) return
        val iterator = rejectedTargets.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (currentClientTick - entry.value > 4) {
                iterator.remove()
                continue
            }
            val parts = entry.key.split(",")
            if (!isReplaceable(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())) {
                iterator.remove()
            }
        }
    }

    private fun rayCast(yaw: Float, pitch: Float, reach: Double): RayHit? {
        val world = mc.theWorld ?: return null
        val player = mc.thePlayer ?: return null
        val eyes = getEyes(player)
        val dir = RotationUtils.getVectorForRotation(Rotation(yaw, pitch))
        val end = Vec3(eyes.xCoord + dir.xCoord * reach, eyes.yCoord + dir.yCoord * reach, eyes.zCoord + dir.zCoord * reach)
        val traced = world.rayTraceBlocks(eyes, end, false, true, false) ?: return null
        if (traced.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return null
        val face = traced.sideHit.index
        if (face < 0 || face == 0) return null
        val supportPos = intArrayOf(traced.blockPos.x, traced.blockPos.y, traced.blockPos.z)
        return RayHit(supportPos, face, traced.hitVec)
    }

    private fun getEyes(player: EntityPlayerSP): Vec3 = Vec3(player.posX, player.posY + player.getEyeHeight(), player.posZ)

    private fun blockNameAt(x: Int, y: Int, z: Int): String {
        val world = mc.theWorld ?: return "air"
        val block = world.getBlockState(BlockPos(x, y, z)).block
        return block.unlocalizedName.removePrefix("tile.").lowercase()
    }

    private fun isReplaceable(x: Int, y: Int, z: Int): Boolean = isReplaceableName(blockNameAt(x, y, z), false)

    private fun isReplaceableName(name: String, airOnly: Boolean): Boolean {
        if (airOnly) return name == "air"
        for (replaceable in replaceableBlocks) if (name == replaceable) return true
        for (replaceable in experimentalReplaceableBlocks) if (name == replaceable) return true
        return false
    }

    private fun isInteractable(x: Int, y: Int, z: Int): Boolean {
        val world = mc.theWorld ?: return false
        val block: net.minecraft.block.Block = world.getBlockState(BlockPos(x, y, z)).block
        if (block is net.minecraft.block.ITileEntityProvider) return true
        val typeName = block.javaClass.simpleName
        return interactableTypes.contains(typeName)
    }

    private fun isBlockSign(block: net.minecraft.block.Block): Boolean = block is BlockSign

    private fun reach(): Double = if (mc.thePlayer?.capabilities?.isCreativeMode == true) 5.0 else 4.5

    private fun isHoldingBlock(player: EntityPlayerSP): Boolean = player.heldItem?.item is ItemBlock

    private fun suppressUse() {
        ScaffoldMovement.setKeyPressed(useKey, false)
        useSuppressed = true
    }

    private fun restoreUseToPhysicalState() {
        val target = if (running) tellyAutoPlaceWindow else Mouse.isButtonDown(1)
        ScaffoldMovement.setKeyPressed(useKey, target)
        useSuppressed = false
    }

    private fun sanitizePitch(pitch: Float, fallbackPitch: Float): Float {
        val safeFallback = (if (fallbackPitch.isNaN()) 0f else fallbackPitch).coerceIn(-90f, 90f)
        if (pitch.isNaN() || pitch.isInfinite()) return safeFallback
        return pitch.coerceIn(-90f, 90f)
    }

    private fun wrapAngle(angle: Float): Float {
        var value = angle % 360f
        if (value >= 180f) value -= 360f
        if (value < -180f) value += 360f
        return value
    }

    private fun distSq(x1: Double, y1: Double, z1: Double, x2: Double, y2: Double, z2: Double): Double {
        val dx = x1 - x2
        val dy = y1 - y2
        val dz = z1 - z2
        return dx * dx + dy * dy + dz * dz
    }

    private fun posEquals(a: IntArray?, b: IntArray?): Boolean =
        a != null && b != null && a[0] == b[0] && a[1] == b[1] && a[2] == b[2]

    private fun posKey(pos: IntArray): String = "${pos[0]},${pos[1]},${pos[2]}"

    private fun offsetPos(pos: IntArray, face: Int): IntArray = when (face) {
        0 -> intArrayOf(pos[0], pos[1] - 1, pos[2])
        1 -> intArrayOf(pos[0], pos[1] + 1, pos[2])
        2 -> intArrayOf(pos[0], pos[1], pos[2] - 1)
        3 -> intArrayOf(pos[0], pos[1], pos[2] + 1)
        4 -> intArrayOf(pos[0] - 1, pos[1], pos[2])
        else -> intArrayOf(pos[0] + 1, pos[1], pos[2])
    }

    private fun opposite(face: Int): Int = when (face) {
        0 -> 1
        1 -> 0
        2 -> 3
        3 -> 2
        4 -> 5
        else -> 4
    }

    private fun rotateY(face: Int): Int = when (face) {
        2 -> 5
        5 -> 3
        3 -> 4
        4 -> 2
        else -> face
    }

    private fun rotateYCCW(face: Int): Int = when (face) {
        2 -> 4
        4 -> 3
        3 -> 5
        5 -> 2
        else -> face
    }

    private fun facingFromYaw(yaw: Float): Int {
        val index = floor(yaw / 90.0 + 0.5).toInt() and 3
        return when (index) {
            0 -> 3
            1 -> 4
            2 -> 2
            else -> 5
        }
    }

    private val sameYaw: Float
        get() = mc.thePlayer?.rotationYaw ?: 0f

    private val samePitch: Float
        get() = mc.thePlayer?.rotationPitch ?: 0f
}

