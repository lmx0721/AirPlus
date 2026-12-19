/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

import net.airplus.event.GameTickEvent
import net.airplus.event.Listenable
import net.airplus.event.MovementInputEvent
import net.airplus.event.TickEndEvent
import net.airplus.event.UpdateEvent
import net.airplus.event.handler
import net.airplus.utils.client.ClientUtils
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.extensions.eyes
import net.airplus.utils.extensions.isMoving
import net.airplus.utils.extensions.isNearEdge
import net.airplus.utils.extensions.isSideways
import net.airplus.utils.extensions.offset
import net.airplus.utils.extensions.onPlayerRightClick
import net.airplus.utils.extensions.plus
import net.airplus.utils.extensions.rotation
import net.airplus.utils.extensions.times
import net.airplus.utils.extensions.toRadians
import net.airplus.utils.extensions.toDegreesF
import net.airplus.utils.movement.MovementUtils
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.rotation.RotationUtils.getFixedAngleDelta
import net.airplus.utils.rotation.RotationUtils.rotationDifference
import net.airplus.utils.simulation.SimulatedPlayer
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing
import net.minecraft.util.MathHelper
import net.minecraft.util.MovingObjectPosition
import org.lwjgl.input.Mouse
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sin

/**
 * GodBridge 模式 — 经典 Scaffold（Nextgen @Ell1ott 算法）实现思路移植：
 * 模块不代走，玩家自行倒退/斜退走位；模块托管瞄准（移动方向 45° 量化 + 边缘 45° 偏移瞄点）、
 * SimulatedPlayer 自动跳跃与放置。
 *
 * 激活流程（对应 Vape BlatantScaffoldMode 的 activationBlocks）：
 * 启用后先由玩家手动在行进方向上放 [LegitScaffold.godBridgeActivationBlocks] 个方块，
 * 计数完成后模块才开始托管；托管只在按住后退键期间进行，松开立即交还瞄准。
 *
 * 瞄准使用服务端静默旋转（见 [LegitScaffold.applyGodBridgeAim]），真实视角不被转动，
 * 否则移动方向会随视角变化，导致瞄点持续追着视角跑。
 */
class BlatantScaffoldMode : Listenable, MinecraftInstance, LegitScaffold.ModeLifecycle {

    override val parent: Listenable get() = LegitScaffold

    private var isOnRightSide = false
    private var godBridgeTargetRotation: Rotation? = null
    private var blocksPlacedUntilJump = 0
    private var blocksToJump = 4

    // ---- 激活流程 ----
    private var activationPending = true
    private var activationPlacePos: DoubleArray? = null
    private var activationBlocksPlaced = 0
    private var activationDirection = 0

    // 激活阶段（手动放满 ActivationBlocks 之前）的方块边缘自动潜行
    private val edgeSneakHelper = ScaffoldEdgeSneakHelper()
    private var edgeSneakTickActive = false

    private val isManualJumpOptionActive get() = !LegitScaffold.jumpAutomatically

    private val currRotation
        get() = RotationUtils.currentRotation ?: mc.thePlayer.rotation

    override fun onEnable() {
        isOnRightSide = false
        godBridgeTargetRotation = null
        blocksPlacedUntilJump = 0
        blocksToJump = LegitScaffold.blocksToJumpRange.random()
        activationPending = true
        activationPlacePos = null
        activationBlocksPlaced = 0
        activationDirection = 0
        edgeSneakTickActive = false
        edgeSneakHelper.onEnable()
        // GodBridge 走 Legacy 管线（AimHelper/AutoTelly 可能留下别的 modeProvider）
        LegitScaffold.godBridgeRotationSettings.apply {
            modeProvider = null
            speedProvider = null
            vapeContext = null
        }
    }

    override fun onDisable() {
        godBridgeTargetRotation = null
        activationPending = false
        edgeSneakTickActive = false
        val sneakKey = mc.gameSettings.keyBindSneak
        ScaffoldMovement.setKeyPressed(sneakKey, ScaffoldMovement.isPhysicalKeyDown(sneakKey))
        LegitScaffold.releaseGodBridgeAim()
        ScaffoldControlClaims.rotation.release(LegitScaffold)
        LegitScaffold.releaseControls()
    }

    /**
     * 激活计数（Vape BlatantScaffoldMode.updatePlacement 的激活分支）：
     * 在玩家脚下/前方三个候选位置采样，玩家每手动放下一个方块计数 +1，
     * 达到 ActivationBlocks 后返回 false（激活完成）。
     */
    private fun updateActivation(player: EntityPlayerSP): Boolean {
        val blockX = floor(player.posX)
        val blockZ = floor(player.posZ)
        val placementY = LegitScaffold.getPlacementY(player)
        if (!LegitScaffold.isValidBlockStack(player.heldItem)) {
            activationPlacePos = null
            activationBlocksPlaced = 0
            return true
        }
        val currentDirection = LegitScaffold.getCardinalDirection()
        if (activationDirection != 0 && currentDirection != activationDirection) {
            activationPlacePos = null
            activationBlocksPlaced = 0
        }
        activationDirection = currentDirection
        val playerBlock = doubleArrayOf(blockX, placementY, blockZ)
        val oneBlockAhead = LegitScaffold.offsetPosition(playerBlock, 1, activationDirection)
        val twoBlocksAhead = LegitScaffold.offsetPosition(playerBlock, 2, activationDirection)
        if (activationPlacePos == null && player.onGround) {
            activationPlacePos = when {
                LegitScaffold.isAirBlockAt(playerBlock) -> playerBlock
                LegitScaffold.isAirBlockAt(oneBlockAhead) -> oneBlockAhead
                LegitScaffold.isAirBlockAt(twoBlocksAhead) -> twoBlocksAhead
                else -> null
            }
        } else if (activationPlacePos != null) {
            if (activationBlocksPlaced >= LegitScaffold.godBridgeActivationBlocks) {
                activationPlacePos = null
                activationBlocksPlaced = 0
                ClientUtils.LOGGER.info("[GodBridge] activation complete, dir=$activationDirection")
                return false
            }
            if (!LegitScaffold.isAirBlockAt(activationPlacePos!!)) {
                activationBlocksPlaced++
                ClientUtils.LOGGER.info(
                    "[GodBridge] activation block counted: $activationBlocksPlaced/${LegitScaffold.godBridgeActivationBlocks}",
                )
                val nextPlacement = LegitScaffold.offsetPosition(activationPlacePos!!, 1, activationDirection)
                if (LegitScaffold.isAirBlockAt(nextPlacement) &&
                    activationBlocksPlaced < LegitScaffold.godBridgeActivationBlocks
                ) {
                    activationPlacePos = nextPlacement
                } else if (!LegitScaffold.isAirBlockAt(nextPlacement)) {
                    activationPlacePos = null
                    activationBlocksPlaced = 0
                }
            } else if (LegitScaffold.hasPlacementDrifted(
                    activationPlacePos!!, playerBlock, activationDirection,
                    LegitScaffold.godBridgeActivationBlocks.toDouble(), activationBlocksPlaced,
                )
            ) {
                activationPlacePos = null
                activationBlocksPlaced = 0
            }
        }
        return true
    }

    /**
     * 经典 generateGodBridgeRotations（与 Scaffold 的 GodBridge 逐行对齐）：
     * - ApplyServerSide 开启：方向取移动输入方向 +180，直线时按 isOnRightSide 在方块边缘
     *   左右 ±45° 偏移瞄点（服务端静默旋转，真实视角不动）。
     * - ApplyServerSide 关闭：方向取真实视角 yaw，斜向移动时对齐移动反方向，不做 ±45° 偏移
     *   （旋转直接作用于真实视角，移动方向与瞄点天然一致，这是 Scaffold 实测可用的分支）。
     */
    private fun updateGodBridgeRotation(player: EntityPlayerSP) {
        val world = mc.theWorld ?: return

        val serverSide = LegitScaffold.godBridgeRotationSettings.applyServerSide

        val direction = if (serverSide) {
            MovementUtils.direction.toDegreesF() + 180f
        } else {
            MathHelper.wrapAngleTo180_float(player.rotationYaw)
        }

        val movingYaw = round(direction / 45f) * 45f

        val steps45 = arrayListOf(-135f, -45f, 45f, 135f)
        val isMovingStraight = if (serverSide) {
            movingYaw % 90f == 0f
        } else {
            movingYaw in steps45 && player.movementInput.isSideways
        }

        if (!player.isNearEdge(2.5f) || !player.isMoving) {
            if (godBridgeTargetRotation != null) {
                godBridgeTargetRotation = null
                LegitScaffold.releaseGodBridgeAim()
            }
            return
        }

        val rotation = if (isMovingStraight) {
            if (player.onGround) {
                isOnRightSide = floor(player.posX + cos(movingYaw.toRadians()) * 0.5) != floor(player.posX) ||
                    floor(player.posZ + sin(movingYaw.toRadians()) * 0.5) != floor(player.posZ)

                val posInDirection =
                    BlockPos(player.positionVector.offset(EnumFacing.fromAngle(movingYaw.toDouble()), 0.6))

                val isLeaningOffBlock = world.isAirBlock(player.position.down())
                val nextBlockIsAir = world.isAirBlock(posInDirection.down())

                if (isLeaningOffBlock && nextBlockIsAir) {
                    isOnRightSide = !isOnRightSide
                }
            }

            val side = if (serverSide) {
                if (isOnRightSide) 45f else -45f
            } else {
                0f
            }

            Rotation(
                movingYaw + side,
                if (LegitScaffold.useOptimizedPitch) 73.5f else LegitScaffold.customGodPitch,
            )
        } else {
            Rotation(movingYaw, 75.6f)
        }.fixedSensitivity()

        godBridgeTargetRotation = rotation
        LegitScaffold.applyGodBridgeAim(rotation)
    }

    private fun ensureBlockSelected(player: EntityPlayerSP) {
        if (!LegitScaffold.isValidBlockStack(player.heldItem)) {
            val slot = LegitScaffold.findBlockHotbarSlot()
            if (slot != -1 && player.inventory.currentItem != slot) {
                LegitScaffold.selectHotbarSlot(slot)
            }
        }
    }

    /**
     * 放置：用当前生效的瞄准角自己做射线，命中面判定放置 —
     * 有垂直运动时除底面外皆可放置，贴地时仅水平面（避免脚下叠高）。
     * ApplyServerSide 开启时 currentRotation 即静默瞄准角；关闭时真实视角就是瞄准角，
     * 用 "currentRotation ?: player.rotation" 两者都成立。
     */
    private fun updatePlacement(player: EntityPlayerSP) {
        if (!LegitScaffold.godBridgeAutoClick) {
            return
        }
        if (LegitScaffold.godBridgeRequireRightClick && !Mouse.isButtonDown(1)) {
            return
        }
        if (godBridgeTargetRotation == null) {
            return
        }
        val stack = player.heldItem ?: return
        if (!LegitScaffold.isValidBlockStack(stack)) {
            return
        }

        val rotation = currRotation
        val world = mc.theWorld ?: return
        val eyes = player.eyes
        val reach = mc.playerController.blockReachDistance
        val lookVec = RotationUtils.getVectorForRotation(rotation) * reach.toDouble()
        val raycast = world.rayTraceBlocks(eyes, eyes + lookVec, false, false, true) ?: return
        if (raycast.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return
        }

        val side = raycast.sideHit
        val looksAtPlacement = if (abs(player.motionY) > 0.1) {
            side != EnumFacing.DOWN
        } else {
            side.ordinal > 1
        }
        if (!looksAtPlacement) {
            return
        }

        val clicked = player.onPlayerRightClick(raycast.blockPos, side, raycast.hitVec, stack, defer = true)
        if (clicked) {
            player.swingItem()
            if (isManualJumpOptionActive) {
                blocksPlacedUntilJump++
            }
        }
    }

    private fun releaseActivationEdgeSneak() {
        edgeSneakTickActive = false
        val sneakKey = mc.gameSettings.keyBindSneak
        ScaffoldMovement.setKeyPressed(sneakKey, ScaffoldMovement.isPhysicalKeyDown(sneakKey))
        if (ScaffoldControlClaims.rotation.isOwnedBy(LegitScaffold)) {
            ScaffoldControlClaims.rotation.release(LegitScaffold)
        }
    }

    /**
     * 激活阶段只做计数与边缘自动潜行，不做自动点击（Vape 行为）：
     * 自动放置仅在激活完成、真正开始搭路后才生效。
     */
    private val isBackKeyHeld: Boolean
        get() = ScaffoldMovement.isPhysicalKeyDown(mc.gameSettings.keyBindBack)

    init {
        // Vape EventPreTick → GameTickEvent：静默瞄准 + 放置
        handler<GameTickEvent> {
            if (LegitScaffold.mode != "GodBridge") {
                return@handler
            }
            val player = mc.thePlayer ?: return@handler
            if (mc.theWorld == null || mc.playerController == null) {
                return@handler
            }

            // 激活阶段：只计数手动放置的方块，不托管旋转与放置（也不自动点击）；
            // 边缘自动潜行由 UpdateEvent / TickEndEvent 驱动
            if (activationPending) {
                val stillPending = updateActivation(player)
                if (!stillPending) {
                    releaseActivationEdgeSneak()
                }
                activationPending = stillPending
                return@handler
            }

            // 只有按住后退键（真正在搭路）时才托管，松开立刻交还瞄准，
            // 避免搭完后正常游玩时仍不停去“找瞄点”
            if (!isBackKeyHeld) {
                if (godBridgeTargetRotation != null) {
                    godBridgeTargetRotation = null
                    LegitScaffold.releaseGodBridgeAim()
                }
                return@handler
            }

            ensureBlockSelected(player)
            updateGodBridgeRotation(player)
            updatePlacement(player)
        }
        // 激活阶段（放满 ActivationBlocks 之前）：方块边缘自动潜行，避免手动搭路时掉下去
        handler<UpdateEvent> {
            if (LegitScaffold.mode != "GodBridge" || !activationPending) {
                return@handler
            }
            edgeSneakTickActive = true
            edgeSneakHelper.onPreEntityUpdate()
        }
        handler<TickEndEvent> {
            if (LegitScaffold.mode != "GodBridge" || !edgeSneakTickActive) {
                return@handler
            }
            edgeSneakTickActive = false
            edgeSneakHelper.onPostTick()
        }
        // 经典 Scaffold MovementInputEvent：WaitForRotations 潜行门控 + SimulatedPlayer 自动跳跃
        handler<MovementInputEvent> { event ->
            if (LegitScaffold.mode != "GodBridge" || activationPending) {
                return@handler
            }
            // 未按住后退键 = 没在搭路，不干预移动（否则正常游玩会被强制起跳/潜行）
            if (!isBackKeyHeld) {
                return@handler
            }
            val player = mc.thePlayer ?: return@handler
            if (!player.onGround) {
                return@handler
            }

            if (LegitScaffold.waitForRots) {
                godBridgeTargetRotation?.run {
                    event.originalInput.sneak = event.originalInput.sneak ||
                        rotationDifference(this, currRotation) > getFixedAngleDelta()
                }
            }

            // 静默瞄准只改服务端旋转，客户端物理仍按真实视角走 → 用真实输入/真实 yaw 预测，
            // 否则会把移动方向映射到瞄准坐标系，预测出反向位移、每 tick 都误判落地并起跳
            val simPlayer = SimulatedPlayer.fromClientPlayer(event.originalInput)

            simPlayer.rotationYaw = player.rotationYaw

            simPlayer.tick()

            if (!simPlayer.onGround && !isManualJumpOptionActive || blocksPlacedUntilJump > blocksToJump) {
                event.originalInput.jump = true

                blocksPlacedUntilJump = 0

                blocksToJump = LegitScaffold.blocksToJumpRange.random()
            }
        }
    }
}
