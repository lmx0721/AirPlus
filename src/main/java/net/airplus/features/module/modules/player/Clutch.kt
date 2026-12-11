/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.player

import net.airplus.event.EventState
import net.airplus.event.GameTickEvent
import net.airplus.event.MovementInputEvent
import net.airplus.event.PacketEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.ui.client.hud.HUD.addNotification
import net.airplus.ui.client.hud.element.elements.Notification
import net.airplus.utils.client.MinecraftInstance.Companion.mc
import net.airplus.utils.client.PacketUtils.sendPacket
import net.airplus.utils.clutch.ClutchPlanner
import net.airplus.utils.clutch.ClutchPlan
import net.airplus.utils.clutch.ClutchTrajectoryEvaluator
import net.airplus.utils.extensions.onPlayerRightClick
import net.airplus.utils.human.VapeClickEngine
import net.airplus.utils.inventory.SilentHotbar
import net.airplus.utils.inventory.hotBarSlot
import net.airplus.utils.inventory.inventorySlot
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationSettings
import net.airplus.utils.rotation.RotationUtils
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.client.settings.KeyBinding
import net.minecraft.item.ItemBlock
import net.minecraft.item.ItemStack
import net.minecraft.network.play.client.C0APacketAnimation
import net.minecraft.network.play.server.S08PacketPlayerPosLook
import net.minecraft.util.BlockPos
import net.minecraft.util.MovingObjectPosition
import net.minecraftforge.event.ForgeEventFactory
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Clutch —— 坠落自救（完全自研重写）。
 *
 * 工作流程：
 * 1. 触发（是否开始工作）：每 tick 用 [ClutchTrajectoryEvaluator] 模拟未来轨迹，
 *    「总下落格数 ≥ MaxFallBlocks」与「掉虚空」两种条件分别可开关；
 * 2. 规划：[ClutchPlanner] 在脚下附近搜索可放置支撑面，垂直（脚旁搭块）与横向（远距支撑）
 *    两种策略；计划每 tick 全量复核，落点沉到脚以下超过 [ClutchPlanner.MAX_DROP_BELOW_FEET]
 *    格等不可用情况立即放弃重选；
 * 3. 旋转：朝计划面 setTargetRotation，Silent（服务端 spoof）/ Real（真实视角）可配；
 * 4. 放置：Instant（raytrace 命中即放）/ Aligned（旋转到位才放），槽位切换 Spoof / Client / Off；
 * 5. 移动接管：Off / Freeze（冻结输入）/ Assist（朝计划落点漂移）。
 */
object Clutch : Module("Clutch", Category.PLAYER) {

    // ---- 触发 ----
    private val fallTrigger by boolean("FallTrigger", true)
    private val maxFallBlocks by int("MaxFallBlocks", 8, 2..40) { fallTrigger }
    private val voidTrigger by boolean("VoidTrigger", true)

    // ---- 策略 ----
    private val strategy by choices("Strategy", arrayOf("Both", "Vertical", "Horizontal"), "Both")

    // ---- 旋转 ----
    private val rotationMode by choices("RotationMode", arrayOf("Silent", "Real"), "Silent")
    private val rotationOptions = RotationSettings(this)

    // ---- 放置 ----
    private val switchMode by choices("Switch", arrayOf("Spoof", "Client", "Off"), "Spoof")
    private val placeMode by choices("PlaceMode", arrayOf("Instant", "Aligned"), "Instant")
    private val swing by boolean("Swing", true)

    // ---- 点击插入（两次放置之间插入鼠标点击，节奏与 AutoClicker 的 Vape 模式同一套引擎）----
    private val cpsCheck by boolean("CPS", true)
    private val cpsRange by intRange("CPS-Range", 8..12, 2..20) { cpsCheck }
    private val cpsRandomization by choices("CPS-Randomization", arrayOf("Normal", "Extra", "Extra+"), "Extra+") { cpsCheck }

    // ---- 移动接管 ----
    private val moveMode by choices("MoveMode", arrayOf("Off", "Freeze", "Assist"), "Off")

    /** Aligned 模式的到位阈值（度）。 */
    private val alignThreshold = 5f

    /** 放弃后重触发冷却 tick 数（防抖）。 */
    private val retriggerCooldown = 20

    /** 无可用计划容忍 tick 数（超过即放弃）。 */
    private val noPlanGiveUpTicks = 40

    // ---- 运行状态 ----
    private var engaged = false
    private var plan: ClutchPlan? = null
    private var noPlanTicks = 0
    private var cooldown = 0

    // CPS 点击引擎（Vape AutoClicker 节奏）
    private val clickEngine = VapeClickEngine()
    private var nextClickAt = 0L

    override val tag
        get() = strategy

    val onGameTick = handler<GameTickEvent> {
        val player = mc.thePlayer ?: return@handler
        if (mc.theWorld == null) return@handler

        if (!engaged) {
            if (cooldown > 0) {
                cooldown--
                return@handler
            }
            if (!shouldEngage()) return@handler
            engaged = true
            noPlanTicks = 0
            addNotification(Notification(name, "Clutch engaged"))
        }

        // ---- 完成判定：已站稳且不再危险 ----
        if (player.onGround && !stillInDanger()) {
            finish("Landed safely")
            return@handler
        }

        // ---- 方块来源校验 ----
        val stack = currentClutchStack(player)
        if (stack == null) {
            giveUp()
            return@handler
        }

        // ---- 计划校验 / 重规划（时间前瞻：旋转耗时 + 1 tick 放置延迟）----
        val currRot = RotationUtils.currentRotation ?: RotationUtils.serverRotation
        val rotSpeed = max(rotationOptions.horizontalSpeed, rotationOptions.verticalSpeed).coerceAtLeast(1f)

        var currentPlan = plan
        if (currentPlan != null && !ClutchPlanner.isPlanViable(currentPlan, currRot, rotSpeed)) {
            currentPlan = null // 及时放弃不可用选点（届时不达标的路径直接弃用）
        }
        if (currentPlan == null) {
            currentPlan = when (strategy) {
                "Vertical" -> ClutchPlanner.findPlan("Vertical", 1.6, currRot, rotSpeed)
                "Horizontal" -> ClutchPlanner.findPlan("Horizontal", 4.5, currRot, rotSpeed)
                else -> ClutchPlanner.findPlan("Vertical", 1.6, currRot, rotSpeed)
                    ?: ClutchPlanner.findPlan("Horizontal", 4.5, currRot, rotSpeed)
            }
            noPlanTicks = if (currentPlan == null) noPlanTicks + 1 else 0
        }
        plan = currentPlan
        val activePlan = currentPlan ?: run {
            if (noPlanTicks >= noPlanGiveUpTicks) giveUp()
            return@handler
        }

        // ---- 槽位准备 ----
        prepareSlot(player)

        // ---- 旋转 ----
        syncRotationSettings()
        RotationUtils.setTargetRotation(
            activePlan.rotation, rotationOptions,
            if (rotationOptions.keepRotation) rotationOptions.resetTicks else 1
        )

        // ---- 放置 ----
        val reach = mc.playerController?.blockReachDistance?.toDouble() ?: 4.5

        // 视线验证必须用**计划视线**：currRot 是上一 tick 的旋转，静默旋转下常常还没到位，
        // 拿它 raytrace 就会「已经瞄准了却不放方块」。计划视线偏了时按当前眼位重新对准点击点。
        var ray = ClutchPlanner.raytraceWithRotation(activePlan.rotation, reach)
        if (!isPlannedHit(ray, activePlan)) {
            ray = ClutchPlanner.raytraceAt(activePlan.hitVec, reach)
        }
        val aligned = placeMode == "Instant" ||
                ClutchPlanner.rotationDiff(RotationUtils.serverRotation, activePlan.rotation) <= alignThreshold

        var placed = false
        if (aligned && isPlannedHit(ray, activePlan) && place(activePlan, stack)) {
            plan = null // 本块已放，下一 tick 重新规划
            placed = true
        }

        // ---- CPS：两次放置之间插入鼠标点击 ----
        tickCpsClicks(placedThisTick = placed)
    }

    private fun isPlannedHit(ray: MovingObjectPosition?, plan: ClutchPlan): Boolean =
        ray != null &&
                ray.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK &&
                ray.blockPos == plan.clickPos &&
                ray.sideHit == plan.side

    /**
     * 放置之间的插入点击：点击节奏直接复用 AutoClicker 的 Vape 引擎
     * （Normal / Extra / Extra+ 三套随机化），每游戏 tick 到点则补一次左键点击。
     */
    private fun tickCpsClicks(placedThisTick: Boolean) {
        if (!cpsCheck) return
        if (placedThisTick) return // 正在放方块的这个 tick 不插点击
        val player = mc.thePlayer ?: return
        if (player.isUsingItem) return
        // 准星正压在支撑块上时不点（避免把要踩的方块挖掉）
        val mouse = mc.objectMouseOver
        if (mouse?.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK && mouse.blockPos == plan?.clickPos) return

        val now = System.currentTimeMillis()
        if (nextClickAt == 0L) {
            nextClickAt = now + nextClickDelay()
            return
        }
        if (now < nextClickAt) return

        KeyBinding.onTick(mc.gameSettings.keyBindAttack.keyCode)
        nextClickAt = now + nextClickDelay()
    }

    private fun nextClickDelay(): Long {
        val index = when (cpsRandomization) {
            "Normal" -> 0
            "Extra" -> 1
            else -> 2
        }
        return clickEngine.calculateNextClickDelay(cpsRange.first, cpsRange.last, index)
            .coerceAtLeast(15L)
    }

    /** 触发判定：预测轨迹命中「下落过深」或「掉虚空」。 */
    private fun shouldEngage(): Boolean {
        val player = mc.thePlayer ?: return false

        // 方块可用性前置：没方块救不了，不激活
        when (switchMode) {
            "Off" -> {
                val held = player.hotBarSlot(player.inventory.currentItem).stack
                if (!isClutchStack(held)) return false
            }
            else -> if (findClutchSlot() == null) return false
        }

        val traj = ClutchTrajectoryEvaluator.evaluate() ?: return false
        if (traj.safeLanding) return false

        val fallHit = fallTrigger && traj.fallHeight >= maxFallBlocks
        val voidHit = voidTrigger && traj.willFallIntoVoid
        return fallHit || voidHit
    }

    /** 落地后重评估触发条件：仍满足则继续救援（走悬崖场景），否则视为完成。 */
    private fun stillInDanger(): Boolean {
        val traj = ClutchTrajectoryEvaluator.evaluate() ?: return false
        if (traj.safeLanding) return false
        val fallHit = fallTrigger && traj.fallHeight >= maxFallBlocks
        val voidHit = voidTrigger && traj.willFallIntoVoid
        return fallHit || voidHit
    }

    /** 当前用于放置的方块 stack（Spoof/Client 模式下为切换后的槽）。 */
    private fun currentClutchStack(player: EntityPlayerSP): ItemStack? {
        return when (switchMode) {
            "Off" -> player.hotBarSlot(player.inventory.currentItem).stack?.takeIf { isClutchStack(it) }
            else -> findClutchSlot()?.let { player.hotBarSlot(it).stack }
        }
    }

    /** 热栏（含 spoof 槽）里找可用 clutch 方块槽位。 */
    private fun findClutchSlot(): Int? {
        val player = mc.thePlayer ?: return null

        val current = player.hotBarSlot(SilentHotbar.currentSlot).stack
        if (isClutchStack(current)) return SilentHotbar.currentSlot

        for (i in 36..44) {
            val stack = player.inventorySlot(i).stack ?: continue
            if (isClutchStack(stack)) return i - 36
        }
        return null
    }

    /** 可用作 clutch 的方块：有碰撞盒的 ItemBlock。 */
    private fun isClutchStack(stack: ItemStack?): Boolean {
        if (stack == null || stack.stackSize <= 0) return false
        val itemBlock = stack.item as? ItemBlock ?: return false
        val block = itemBlock.block
        return block.getCollisionBoundingBox(mc.theWorld, BlockPos.ORIGIN, block.defaultState) != null
    }

    /** 按切换模式准备手持方块。 */
    private fun prepareSlot(player: EntityPlayerSP) {
        if (switchMode == "Off") return

        val slot = findClutchSlot() ?: return
        when (switchMode) {
            "Spoof" -> {
                if (SilentHotbar.currentSlot != slot || !SilentHotbar.isSlotModified(this)) {
                    SilentHotbar.selectSlotSilently(this, slot, resetManually = true)
                }
            }
            "Client" -> {
                // 直接改槽；后续 syncCurrentPlayItem 会自动发 C09
                if (player.inventory.currentItem != slot) {
                    player.inventory.currentItem = slot
                }
            }
        }
    }

    /** RotationMode ↔ RotationSettings.ApplyServerSide 同步。 */
    private fun syncRotationSettings() {
        val wantSilent = rotationMode == "Silent"
        if (rotationOptions.applyServerSideValue.isActive() != wantSilent) {
            rotationOptions.applyServerSideValue.set(wantSilent, false)
        }
    }

    /** 对计划面右键放置（成功返回 true）。 */
    private fun place(plan: ClutchPlan, stack: ItemStack): Boolean {
        val player = mc.thePlayer ?: return false

        val prevSize = stack.stackSize
        val clicked = player.onPlayerRightClick(plan.clickPos, plan.side, plan.hitVec, stack)
        if (!clicked) return false

        if (swing) player.swingItem() else sendPacket(C0APacketAnimation())

        if (stack.stackSize <= 0) {
            player.inventory.mainInventory[SilentHotbar.currentSlot] = null
            ForgeEventFactory.onPlayerDestroyItem(player, stack)
        } else if (stack.stackSize != prevSize || mc.playerController?.isInCreativeMode == true) {
            mc.entityRenderer?.itemRenderer?.resetEquippedProgress()
        }

        return true
    }

    /** 移动接管：Freeze 冻结输入 / Assist 朝计划落点漂移。 */
    val onMovementInput = handler<MovementInputEvent> {
        if (!engaged) return@handler
        val player = mc.thePlayer ?: return@handler

        when (moveMode) {
            "Freeze" -> with(it.originalInput) {
                moveForward = 0f
                moveStrafe = 0f
                jump = false
            }

            "Assist" -> {
                val target = plan?.resultPos ?: return@handler
                val dx = target.x + 0.5 - player.posX
                val dz = target.z + 0.5 - player.posZ
                if (dx * dx + dz * dz < 0.04) return@handler // 已在落点列上，别乱动

                val yawRad = Math.toRadians(player.rotationYaw.toDouble())
                val forward = dx * -sin(yawRad) + dz * cos(yawRad)
                val strafe = dx * cos(yawRad) + dz * sin(yawRad)

                with(it.originalInput) {
                    moveForward = forward.coerceIn(-1.0, 1.0).toFloat()
                    moveStrafe = strafe.coerceIn(-1.0, 1.0).toFloat()
                    jump = false
                }
            }
        }
    }

    /** 服务器拉回（rubberband）：立即放弃当前计划重新规划。 */
    val onPacket = handler<PacketEvent> {
        if (!engaged) return@handler
        if (it.eventType != EventState.RECEIVE) return@handler
        if (it.packet is S08PacketPlayerPosLook) {
            plan = null
        }
    }

    private fun finish(message: String) {
        engaged = false
        plan = null
        noPlanTicks = 0
        resetCps()
        SilentHotbar.resetSlot(this)
        addNotification(Notification(name, message))
    }

    private fun giveUp() {
        engaged = false
        plan = null
        noPlanTicks = 0
        cooldown = retriggerCooldown
        resetCps()
        SilentHotbar.resetSlot(this)
    }

    override fun onDisable() {
        engaged = false
        plan = null
        noPlanTicks = 0
        resetCps()
        SilentHotbar.resetSlot(this)
    }

    private fun resetCps() {
        clickEngine.reset()
        nextClickAt = 0L
    }
}
