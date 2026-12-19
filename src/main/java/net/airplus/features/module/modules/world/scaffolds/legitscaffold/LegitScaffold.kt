/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

import net.airplus.event.GameTickEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.features.module.modules.render.FreeLook
import net.airplus.utils.extensions.rotation
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationSettings
import net.airplus.utils.rotation.RotationUtils
import net.minecraft.block.Block
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.init.Blocks
import net.minecraft.item.Item
import net.minecraft.item.ItemBlock
import net.minecraft.item.ItemStack
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Vape v4 Scaffold 模块忠实移植（父类 Scaffold，黑/白名单按用户要求裁剪为仅黑名单）。
 * 三模式：Legit（边缘自动潜行）/ GodBridge（BlatantScaffoldMode）/ AutoTelly（AutoLegitTelly 脚本移植）。
 */
object LegitScaffold : Module("LegitScaffold", Category.WORLD) {

    val mode by choices("Mode", arrayOf("Legit", "GodBridge", "AutoTelly"), "Legit")

    // ---- 父类设置 ----
    private val pitchCheckToggle by boolean("PitchCheck", false)
    private val pitchValue by float("Pitch", 45f, 0f..90f) { pitchCheckToggle }
    private val blacklistToggle by boolean("Blacklist", true)

    // ---- Legit 模式设置 ----
    internal val requireSneak by boolean("RequireSneak", false) { mode == "Legit" }
    internal val sneakDelay by intRange("SneakDelay", 100..200, 0..500) { mode == "Legit" }
    internal val aimHelper by boolean("AimHelper", false) { mode == "Legit" }
    internal val aimHelperSpeed by float("AimHelperSpeed", 7f, 1f..10f) { mode == "Legit" && aimHelper }

    // ---- AutoTelly 模式设置（AutoLegitTelly 脚本按钮） ----
    internal val autoSwap by boolean("AutoSwap", true) { mode == "AutoTelly" }
    internal val disableSafeWalk by boolean("DisableSafeWalk", true) { mode == "AutoTelly" }
    internal val showActivationHitbox by boolean("ShowActivationHitbox", false) { mode == "AutoTelly" }

    // ---- GodBridge 模式设置（经典实现） ----
    internal val godBridgeActivationBlocks by int("ActivationBlocks", 2, 1..4) { mode == "GodBridge" }
    internal val waitForRots by boolean("WaitForRotations", false) { mode == "GodBridge" }
    internal val useOptimizedPitch by boolean("UseOptimizedPitch", false) { mode == "GodBridge" }
    internal val customGodPitch by float("GodBridgePitch", 73.5f, 0f..90f) { mode == "GodBridge" && !useOptimizedPitch }
    internal val jumpAutomatically by boolean("JumpAutomatically", true) { mode == "GodBridge" }
    internal val blocksToJumpRange by intRange("BlocksToJumpRange", 4..4, 1..8) { mode == "GodBridge" && !jumpAutomatically }
    internal val godBridgeAutoClick by boolean("AutoClick", true) { mode == "GodBridge" }
    internal val godBridgeRequireRightClick by boolean("RequireRightClick", false) { mode == "GodBridge" && godBridgeAutoClick }

    // ---- Vape 默认方块黑名单（1.8.9 方块映射） ----
    private val blacklistBlocks: Set<Block> = setOf(
        Blocks.dispenser, Blocks.noteblock, Blocks.web, Blocks.tnt, Blocks.mob_spawner,
        Blocks.enchanting_table, Blocks.oak_fence, Blocks.jukebox, Blocks.melon_block,
        Blocks.command_block, Blocks.anvil, Blocks.glass_pane, Blocks.stained_glass_pane,
        Blocks.iron_bars, Blocks.ice, Blocks.packed_ice, Blocks.redstone_block,
        Blocks.gold_ore, Blocks.iron_ore, Blocks.coal_ore, Blocks.lapis_ore,
        Blocks.redstone_ore, Blocks.acacia_stairs, Blocks.wooden_pressure_plate,
        Blocks.stone_pressure_plate, Blocks.beacon, Blocks.sapling, Blocks.golden_rail,
        Blocks.detector_rail, Blocks.tallgrass, Blocks.deadbush, Blocks.yellow_flower,
        Blocks.red_flower, Blocks.red_mushroom, Blocks.brown_mushroom, Blocks.ladder,
        Blocks.rail, Blocks.trapdoor, Blocks.waterlily, Blocks.tripwire_hook,
        Blocks.carpet, Blocks.snow_layer, Blocks.trapped_chest, Blocks.daylight_detector,
        Blocks.hopper, Blocks.chest, Blocks.torch, Blocks.lever, Blocks.redstone_torch,
        Blocks.wooden_button, Blocks.stone_button, Blocks.cactus,
    )

    // ---- 模式实例与生命周期 ----
    private val legitMode = LegitScaffoldMode()
    private val blatantMode = BlatantScaffoldMode()
    private val autoTellyMode = AutoTellyScaffoldMode()
    private var lastSelectedMode: String? = null

    // ---- 共享旋转设置（GodBridge / Legit 模式 AimHelper 使用同一套客户端标准 RotationSettings） ----
    /**
     * 与 Scaffold 的 GodBridge 对齐：ApplyServerSide 打开 = 静默旋转（只改服务端 C03），
     * 关闭 = 直接转真实视角。用户实测 Scaffold 关闭该项时 GodBridge 才正常，故默认关闭，
     * 需要静默旋转时可自行打开。AlwaysRotationSettings 隐藏设置后 isActive() 恒为 false
     * （会被误判成 ApplyServerSide=false），所以这里用可见的 RotationSettings。
     *
     * Legit 模式的 AimHelper 直接复用这一组设置（Rotations / ApplyServerSide / 转头速度等
     * 全部可见可调），不再使用隐藏的恒静默设置，避免同模块出现两组同名 RotationSettings。
     */
    internal val godBridgeRotationSettings = RotationSettings(this, applyServerSideDefault = false)

    // ---- AutoTelly 专用静默旋转（隐藏、恒服务端，避免写回真实视角） ----
    /**
     * RotationSettings 的设置项被 hide/exclude 后 isActive() 恒为 false，
     * 会被当成 ApplyServerSide=false 而写回真实视角；AutoTelly 依赖真正的静默旋转，
     * 因此单独覆写为恒 true。
     */
    internal val autoTellyRotationSettings = object : RotationSettings(this) {
        override val rotationsValue = super.rotationsValue.apply { excludeWithState(true) }
        override val rotationsActive: Boolean = true
        override val applyServerSide: Boolean get() = true
    }.apply { values.forEach { it.hide().exclude() } }

    private fun modeInstance(name: String): ModeLifecycle? = when (name) {
        "Legit" -> legitMode
        "GodBridge" -> blatantMode
        "AutoTelly" -> autoTellyMode
        else -> null
    }

    init {
        // Vape rotationClaim.setPriority(this, 6)：Clutch 以 60 抢占
        ScaffoldControlClaims.rotation.setPriority(this, 6)
        handler<GameTickEvent>(always = true) {
            if (lastSelectedMode != mode) {
                val previous = lastSelectedMode
                lastSelectedMode = mode
                if (state) {
                    previous?.let { modeInstance(it)?.onDisable() }
                    modeInstance(mode)?.onEnable()
                }
            }
        }
    }

    override fun onEnable() {
        lastSelectedMode = mode
        modeInstance(mode)?.onEnable()
    }

    override fun onDisable() {
        ScaffoldControlClaims.rotation.release(this)
        modeInstance(mode)?.onDisable()
        // 释放可能残留的静默旋转接管，避免关闭搭路后普通移动仍携带旧旋转。
        RotationUtils.releaseRotation(godBridgeRotationSettings)
        RotationUtils.releaseRotation(autoTellyRotationSettings)
    }

    internal interface ModeLifecycle {
        fun onEnable()
        fun onDisable()
    }

    // ==================== 父类 Scaffold 辅助方法 ====================

    internal fun isBlacklisted(stack: ItemStack): Boolean {
        if (!blacklistToggle) {
            return false
        }
        val block = (stack.item as? ItemBlock)?.block ?: return false
        return block in blacklistBlocks
    }

    internal fun isValidBlockStack(stack: ItemStack?): Boolean {
        if (stack == null || stack.item !is ItemBlock) {
            return false
        }
        return !isBlacklisted(stack)
    }

    internal fun isUsableBlockStack(stack: ItemStack?): Boolean = isValidBlockStack(stack)

    internal fun isAirBlockAt(position: DoubleArray): Boolean =
        isAirBlockAt(position[0], position[1], position[2])

    internal fun isAirBlockAt(x: Double, y: Double, z: Double): Boolean {
        val world = mc.theWorld ?: return false
        return world.getBlockState(BlockPos(x, y, z)).block === Blocks.air
    }

    internal fun offsetPosition(position: DoubleArray, distance: Int, direction: Int): DoubleArray {
        var x = position[0]
        val y = position[1]
        var z = position[2]
        when (direction) {
            1 -> { x += distance; z += distance }
            2 -> { x -= distance; z += distance }
            3 -> { x -= distance; z -= distance }
            4 -> { x += distance; z -= distance }
            6 -> x += distance
            8 -> x -= distance
            7 -> z += distance
            5 -> z -= distance
        }
        return doubleArrayOf(x, y, z)
    }

    internal fun getPlacementY(player: EntityPlayerSP): Double {
        val playerY = player.posY
        val truncated = playerY.toInt().toDouble()
        return if (abs(playerY - truncated) == 0.5) floor(playerY) else floor(playerY - 1.0)
    }

    internal fun getCardinalDirection(): Int {
        val yaw = (currentYawNormalized() + 180.0) % 360.0
        return when {
            yaw > 315.0 || yaw <= 45.0 -> 7
            yaw > 45.0 && yaw <= 135.0 -> 8
            yaw > 135.0 && yaw <= 225.0 -> 5
            yaw > 225.0 && yaw <= 315.0 -> 6
            else -> 0
        }
    }

    internal fun getFacingForDirection(direction: Int): EnumFacing? = when (direction) {
        5 -> EnumFacing.getFront(3)
        6 -> EnumFacing.getFront(4)
        7 -> EnumFacing.getFront(2)
        8 -> EnumFacing.getFront(5)
        else -> null
    }

    /**
     * Vape RotationUtil.p：玩家身后方块（pos - motion）与放置点的轴向比较。
     */
    internal fun isFacingPlacementBehind(facing: EnumFacing?, placementPosition: DoubleArray): Boolean {
        val player = mc.thePlayer ?: return false
        val behindX = floor(player.posX - player.motionX)
        val behindZ = floor(player.posZ - player.motionZ)
        val coordX = floor(placementPosition[0])
        val coordZ = floor(placementPosition[2])
        return when (facing?.name?.lowercase()) {
            "north" -> behindZ > coordZ
            "south" -> behindZ < coordZ
            "west" -> behindX > coordX
            "east" -> behindX < coordX
            else -> false
        }
    }

    internal fun angularDistance(firstAngle: Double, secondAngle: Double): Double {
        val directDistance = abs(firstAngle - secondAngle)
        val wrappedDistance = abs(360.0 - firstAngle + secondAngle)
        return if (directDistance <= wrappedDistance) directDistance else wrappedDistance
    }

    internal fun computeRotationSpeed(rotation: FloatArray, divisor: Int): Float =
        (2.0 + angularDistance(currentYawNormalized().toDouble(), rotation[0].toDouble()) / divisor)
            .coerceAtMost(12.0).toFloat()

    internal fun computeRotationSpeed(rotation: FloatArray): Float =
        (2.0 + angularDistance(currentYawNormalized().toDouble(), rotation[0].toDouble()) / 8.0)
            .coerceAtMost(12.0).toFloat()

    internal fun getDirectionRotationSpeed(direction: Int): Float {
        val targetYaw = when (direction) {
            6 -> 90.0
            8 -> 270.0
            7 -> 0.0
            5 -> 180.0
            else -> currentYawNormalized().toDouble()
        }
        return (2.0 + angularDistance(currentYawNormalized().toDouble(), targetYaw) / 8.0)
            .coerceAtMost(12.0).toFloat()
    }

    internal fun hasPlacementDrifted(
        placementPosition: DoubleArray, playerPosition: DoubleArray,
        direction: Int, activationDistance: Double, blocksPlaced: Int,
    ): Boolean {
        val perpendicularAxisIndex = if (direction % 2 == 0) 2 else 0
        if (direction > 4 && placementPosition[perpendicularAxisIndex] != playerPosition[perpendicularAxisIndex]) {
            return true
        }
        if ((direction < 5 && abs(placementPosition[0] - playerPosition[0]) >= 4.0) ||
            abs(placementPosition[2] - playerPosition[2]) >= 4.0
        ) {
            return true
        }
        if (placementPosition[1] != playerPosition[1]) {
            return true
        }
        val activationOrigin = offsetPosition(placementPosition, -blocksPlaced, direction)
        val dx = activationOrigin[0] - playerPosition[0]
        val dy = activationOrigin[1] - playerPosition[1]
        val dz = activationOrigin[2] - playerPosition[2]
        return sqrt(dx * dx + dy * dy + dz * dz) > activationDistance + 2.0
    }

    internal fun findBlockHotbarSlot(): Int {
        val player = mc.thePlayer ?: return -1
        for (slot in 0 until 9) {
            val stack = player.inventory.mainInventory[slot] ?: continue
            if (isValidBlockStack(stack)) {
                return slot
            }
        }
        return -1
    }

    internal fun findMatchingHotbarSlot(player: EntityPlayerSP, targetStack: ItemStack): Int {
        for (slot in 0 until 9) {
            val hotbarStack = player.inventory.mainInventory[slot] ?: continue
            if (hotbarStack.item === targetStack.item) {
                return slot
            }
        }
        return -1
    }

    internal fun selectHotbarSlot(slot: Int) {
        mc.thePlayer?.inventory?.currentItem = slot
    }

    internal fun countBlocks(inventorySection: Int, exactCount: Boolean = false): Int {
        val player = mc.thePlayer ?: return 0
        val creativeMode = player.capabilities.isCreativeMode
        var blockCount = 0
        if (inventorySection == 0) {
            val stack = player.heldItem
            if (isUsableBlockStack(stack)) {
                blockCount += if (creativeMode && !exactCount) 64 else stack.stackSize
            }
        } else {
            val firstSlot = if (inventorySection == 1) 36 else 9
            for (slot in firstSlot..44) {
                val stack = player.inventoryContainer.getSlot(slot)?.stack ?: continue
                if (isUsableBlockStack(stack)) {
                    blockCount += if (creativeMode && !exactCount) 64 else stack.stackSize
                }
            }
        }
        return blockCount
    }

    internal fun updatePlacementHistory(placementHistory: MutableList<Int>): MutableList<Int> {
        placementHistory.add(0, abs(mc.mouseHelper.deltaX))
        placementHistory.add(0, abs(mc.mouseHelper.deltaY))
        if (placementHistory.size > 6) {
            var i = 6
            while (i < placementHistory.size) {
                placementHistory.removeAt(i)
                i++
            }
        }
        return placementHistory
    }

    internal fun sumPlacementHistory(placementHistory: List<Int>): Int {
        if (isFreeLookActive()) {
            return 0
        }
        return placementHistory.sum()
    }
    internal fun applyFixedRotation(rotation: FloatArray, speed: Float) {
        if (rotationController is PointRotationController) {
            releaseRotation()
        }
        if (rotationController == null) {
            val controller = FixedRotationController(rotation[0], rotation[1])
            controller.speed = speed.coerceIn(2f, 12f)
            controller.clampStepToRemaining = true
            controller.tolerance = 0.5f
            controller.linearAcceleration = true
            controller.retainAfterCompletion = true
            rotationController = controller
            ScaffoldRotationManager.setController(controller)
        } else {
            rotationController!!.speed = speed.coerceIn(2f, 12f)
            rotationController!!.setTargetRotation(rotation[0], rotation[1])
        }
    }

    internal fun applyPointRotation(target: DoubleArray, speed: Float, direction: Int, placementPosition: DoubleArray) {
        if (rotationController !is PointRotationController) {
            releaseRotation()
        }
        if (rotationController == null) {
            val controller = ScaffoldPointRotationController(
                target[0], target[1], target[2], direction, placementPosition,
            )
            controller.speed = speed.coerceIn(2f, 12f)
            controller.clampStepToRemaining = true
            controller.tolerance = 0f
            controller.retainAfterCompletion = true
            controller.linearAcceleration = true
            rotationController = controller
            ScaffoldRotationManager.setController(controller)
        } else {
            rotationController!!.speed = speed.coerceIn(2f, 12f)
            (rotationController as PointRotationController).setTarget(target[0], target[1], target[2])
        }
    }

    internal fun releaseRotation() {
        val controller = rotationController ?: return
        controller.retainAfterCompletion = false
        controller.setComplete(true)
        ScaffoldRotationManager.releaseController(controller)
        rotationController = null
    }

    /**
     * GodBridge 瞄准：ApplyServerSide 开启时只改服务端（C03）旋转、真实视角不动；
     * 关闭时直接转真实视角（与 Scaffold 的 GodBridge 行为一致）。
     */
    internal fun applyGodBridgeAim(rotation: Rotation) {
        RotationUtils.setTargetRotation(rotation, godBridgeRotationSettings)
    }

    /**
     * 交还 GodBridge 旋转：目标改为真实视角，管线会平滑回到玩家当前朝向。
     */
    internal fun releaseGodBridgeAim() {
        val player = mc.thePlayer ?: return
        RotationUtils.setTargetRotation(player.rotation, godBridgeRotationSettings, 1)
    }

    internal fun cancelMovementTask() {
        val task = ScaffoldMovementTasks.activeTask ?: return
        ScaffoldMovementTasks.cancel(task)
    }

    internal fun releaseControls() {
        releaseRotation()
        cancelMovementTask()
        ScaffoldMovement.releaseAllInput()
        ScaffoldMovement.restorePhysicalInput()
    }

    /**
     * Vape computeElevatedPlacementPoint：放置点上方 1 格 + 横向随机偏移。
     */
    internal fun computeElevatedPlacementPoint(
        position: DoubleArray, lateralOffset: Double, direction: Int,
    ): DoubleArray {
        var x = position[0]
        val y = position[1]
        var z = position[2]
        val randomOffset = 0.45 + Math.random() * 0.2
        when (direction) {
            6 -> { x += randomOffset; z += 0.5 - lateralOffset }
            8 -> { x += 1.0 - randomOffset; z += 0.5 + lateralOffset }
            7 -> { x += 0.5 + lateralOffset; z += randomOffset }
            5 -> { x += 0.5 - lateralOffset; z += 1.0 - randomOffset }
        }
        return doubleArrayOf(x, y + 1.0, z)
    }

    /**
     * Vape computePlacementAimPoint：放置点中心 + 横向/纵向偏移。
     */
    internal fun computePlacementAimPoint(
        position: DoubleArray, lateralOffset: Double, verticalOffset: Double, direction: Int,
    ): DoubleArray {
        var x = position[0]
        val y = position[1] + 0.5 + verticalOffset
        var z = position[2]
        when (direction) {
            6 -> { x += 1.0; z += 0.5 - lateralOffset }
            8 -> { x += 0.0; z += 0.5 + lateralOffset }
            7 -> { x += 0.5 + lateralOffset; z += 1.0 }
            5 -> { x += 0.5 - lateralOffset; z += 0.0 }
        }
        return doubleArrayOf(x, y, z)
    }

    private var rotationController: FixedRotationController? = null

    internal fun rotationControllerOrNull(): FixedRotationController? = rotationController

    internal fun setRotationController(controller: FixedRotationController?) {
        rotationController = controller
    }

    internal fun currentYawNormalized(): Float {
        val player = mc.thePlayer ?: return 0f
        val yaw = player.rotationYaw % 360f
        return if (yaw < 0f) 360f + yaw else yaw
    }

    internal fun isPitchCheckEnabled(): Boolean = pitchCheckToggle

    internal fun getPitchThreshold(): Float = pitchValue

    internal fun canActivate(): Boolean = true

    /**
     * Vape FreeLookHudModule.isActive() 的桥接（AirPlus 用 FreeLook 模块启用状态）。
     */
    internal fun isFreeLookActive(): Boolean = FreeLook.handleEvents()
}
