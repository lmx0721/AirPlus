/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.combat

import net.airplus.event.AttackEvent
import net.airplus.event.EventState
import net.airplus.event.GameTickEvent
import net.airplus.event.PacketEvent
import net.airplus.event.UpdateEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.utils.extensions.rotation
import net.airplus.utils.timing.MSTimer
import net.minecraft.item.EnumAction
import net.minecraft.item.ItemSword
import net.minecraft.network.play.client.C02PacketUseEntity
import net.minecraft.network.play.client.C03PacketPlayer
import net.minecraft.network.play.client.C07PacketPlayerDigging
import net.minecraft.network.play.client.C07PacketPlayerDigging.Action.RELEASE_USE_ITEM
import net.minecraft.network.play.server.S0BPacketAnimation
import net.minecraft.network.play.server.S19PacketEntityStatus
import net.minecraft.util.MovingObjectPosition
import java.util.ArrayDeque
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.random.Random

/**
 * BlockHit - 挡格模块。
 *
 * 模式：
 * - Simple：原有实现 —— 攻击后用剑挡格几个 tick。
 * - Manual / Predict / Auto / Lag：Vape v4 BlockHit 的忠实移植（数学与状态机逐行对应）：
 *   - Manual：基于点击概率挡格（Blocks/s = CPS × Chance），攻击键按下瞬间起挡，
 *     hurtTime 恢复后松开（依赖 AttackPacketTimingTracker 的期望 hurtTime）。
 *   - Predict：记录挨打间隔，预测下次可受伤时间并提前挡格。
 *   - Auto：Vape AutoClicker 的 Legacy 自动模式 —— 连击计数的概率挡格。
 *   - Lag：挡格释放后缓冲所有发包制造"卡顿"，最大化服务端挡格时长。
 */
object BlockHit : Module("BlockHit", Category.COMBAT) {

    // ===== 模式选择 =====
    private val modeValue = choices("Mode", arrayOf("Simple", "Manual", "Predict", "Auto", "Lag"), "Simple")
    private val mode by modeValue
    private val isSimpleMode
        get() = mode == "Simple"
    private val isVapeMode
        get() = !isSimpleMode

    // ===== Simple（原有设置） =====
    private val range by float("Range", 3F, 1F..6F) { isSimpleMode }
    private val blockTicks by int("BlockTicks", 5, 1..20) { isSimpleMode }

    // ===== Vape 公共设置 =====
    private val requireMouseDownValue = boolean("RequireMouseDown", true) { isVapeMode }
    private val requireMouseDown by requireMouseDownValue
    /** 仅 Lag 模式显示（Vape: mode.addModeDependentValues(lagMode, ignoreManualBlock)，且依赖 requireMouseDown）。 */
    private val ignoreManualBlock by boolean("IgnoreManualBlock", true) { isVapeMode && requireMouseDown && mode == "Lag" }
    /** 仅 Lag 模式显示。 */
    private val targetAngleValue = float("Angle", 90f, 0f..360f) { mode == "Lag" }
    private val targetAngle by targetAngleValue
    private val targetDistanceValue = float("Distance", 5f, 0f..6f) { mode == "Lag" }
    private val targetDistance by targetDistanceValue

    // ===== Manual =====
    private val manualChanceValue = intRange("Chance", 70..90, 0..100) { mode == "Manual" }
    private val manualChance by manualChanceValue

    // ===== Predict =====
    private val maximumHurtTimeValue = int("MaximumHurtTime", 50, 0..500) { mode == "Predict" }
    private val maximumHurtTime by maximumHurtTimeValue
    private val includePing by boolean("IncludePing", true) { mode == "Predict" }
    private val holdAfterValue = int("HoldAfter", 2, 0..10) { mode == "Predict" }
    private val holdAfter by holdAfterValue

    // ===== Lag =====
    private val lagDelayValue = intRange("Delay", 50..100, 0..500) { mode == "Lag" }
    private val lagDelay by lagDelayValue

    // ===== Simple 原有状态 =====
    private var blockCounter = 0
    var isBlocking = false
        private set

    // ===== Vape 状态 =====
    // Manual
    private var manualBlocking = false
    private var manualReleaseTime = 0L
    private var manualAttackPressHandled = false
    // Predict
    private val damageIntervals = LongArray(DAMAGE_INTERVAL_CAPACITY)
    private var damageIntervalCount = 0
    private var nextDamageIntervalIndex = 0
    private var lastDamageTime = 0L
    private var damageObserved = false
    private var predictBlocking = false
    private var holdTimerStarted = false
    private var holdUntil = 0L
    private var lastOwnHurtTime = 0
    // Auto
    private var autoTargetStreak = 1
    // Lag
    private val lagQueuedPackets = ArrayDeque<net.minecraft.network.Packet<*>>()
    private var lagDelayMillis = 50
    private var lagBlockCycleCompleted = false
    private val lagBufferTimer = MSTimer()
    private var lagBlocking = false
    private var lagBufferingPackets = false
    private var flushingQueuedPackets = false

    // ===== AttackPacketTimingTracker（Vape 移植，宿主在 BlockHit 上） =====
    private val hitDelays = ArrayDeque<Long>()
    private var trackerTargetId = -1
    private var trackerLastHitTime = 0L
    private var trackerLastAttackTime = 0L
    private var trackerInitialized = false

    // ==================== 攻击时序追踪器 ====================

    private fun recordAttack(entityId: Int) {
        val world = mc.theWorld ?: return
        val target = world.getEntityByID(entityId) ?: return
        trackerTargetId = entityId
        if (!trackerInitialized) {
            trackerInitialized = true
        }
        val now = System.currentTimeMillis()
        if (target is net.minecraft.entity.EntityLivingBase && target.hurtTime == 0 &&
            now - trackerLastHitTime > 400L
        ) {
            if (now - trackerLastAttackTime > getAverageHitDelay() * 2L) {
                trackerLastHitTime = now
            }
        }
        trackerLastAttackTime = now
    }

    private fun recordHitDelay() {
        if (!trackerInitialized) {
            return
        }
        val delay = System.currentTimeMillis() - trackerLastHitTime
        if (delay >= 500L) {
            return
        }
        hitDelays.add(delay)
        if (hitDelays.size == 20) {
            hitDelays.removeFirst()
        }
    }

    private fun getAverageHitDelay(): Long {
        var totalDelay = 0L
        if (hitDelays.isNotEmpty()) {
            for (delay in hitDelays) {
                totalDelay += delay
            }
            totalDelay /= hitDelays.size
        }
        return totalDelay
    }

    private fun getExpectedHurtTimeTicks(): Int =
        floor(getAverageHitDelay() / 50.0).toInt()

    // ==================== Vape 公共工具 ====================

    private fun isHoldingSword(): Boolean {
        if (mc.currentScreen != null) {
            return false
        }
        return mc.thePlayer?.heldItem?.item is ItemSword
    }

    private fun isUseItemButtonDown(): Boolean =
        mc.gameSettings.keyBindUseItem.isKeyDown

    private fun isAttackButtonDown(): Boolean =
        mc.gameSettings.keyBindAttack.isKeyDown

    private fun playerIsBlocking(): Boolean {
        val player = mc.thePlayer ?: return false
        return player.isUsingItem && player.itemInUse?.itemUseAction == EnumAction.BLOCK
    }

    /**
     * BlockHit.findTarget(angle, distance)：RotationUtil.u + RotationUtil.o 的忠实移植。
     * o 的角度校验用的是「目标视角 → 玩家」的夹角（目标是否看向你），忠实 Vape 原版行为。
     */
    private fun findTarget(angle: Double, distance: Double): net.minecraft.entity.EntityLivingBase? {
        val player = mc.thePlayer ?: return null
        val world = mc.theWorld ?: return null
        val managedYaw = (Rotation_currentRotation() ?: player.rotation).yaw

        var found: net.minecraft.entity.EntityLivingBase? = null
        for (entity in world.loadedEntityList) {
            val elb = entity as? net.minecraft.entity.EntityLivingBase ?: continue
            if (elb.isDead || elb.width <= 0.0f) continue
            if (player.getDistanceToEntity(elb) >= distance) continue
            // isValidTarget(elb, false)：不包含 bot/好友附加校验的宽松目标校验
            if (!net.airplus.utils.attack.EntityUtils.isSelected(elb, false)) continue
            // RotationUtil.N(elb)：视角 yaw 与目标方向 yaw 的夹角（0..180）
            val yawToTarget = Math.toDegrees(
                kotlin.math.atan2(elb.posZ - player.posZ, elb.posX - player.posX)
            ) - 90.0
            val diff = Math.abs(yawToTarget - managedYaw) % 360.0
            val angleDiff = if (diff > 180.0) 360.0 - diff else diff
            if (angleDiff >= angle) continue
            found = elb
            break
        }
        found ?: return null

        // RotationUtil.o(player, target, distance, angle / 2, true)：
        // 距离校验 + 目标视角到玩家方向的夹角校验
        val distanceOk = player.getDistanceToEntity(found) < distance
        if (!distanceOk) return null
        val toPlayerYaw = Math.toDegrees(
            kotlin.math.atan2(player.posZ - found.posZ, player.posX - found.posX)
        ) - 90.0
        val d = Math.abs(toPlayerYaw - found.rotationYaw) % 360.0
        val targetLookingAngle = if (d > 180.0) 360.0 - d else d
        return if (targetLookingAngle < angle / 2.0) found else null
    }

    private fun findDefaultTarget(): net.minecraft.entity.EntityLivingBase? =
        findTarget(90.0, 5.0)

    // ==================== shouldBlock（供 AutoClicker Vape 模拟挡格查询） ====================

    /** Vape LeftClicker.shouldSimulateBlockHit()：当前模式是否应在点击时模拟挡格。 */
    fun shouldSimulateBlockHitForClicker(): Boolean {
        if (!handleEvents()) return false
        return when (mode) {
            "Manual" -> manualShouldBlock()
            "Auto" -> autoShouldBlock()
            else -> false // Predict / Lag 的 shouldBlock() 恒为 false
        }
    }

    private fun manualShouldBlock(): Boolean {
        if (!isHoldingSword()) return false
        if (requireMouseDown && !isUseItemButtonDown()) return false
        return Random.nextInt(manualChance.first, manualChance.last + 1) >= Math.random() * 100.0
    }

    private fun autoShouldBlock(): Boolean = autoShouldBlockSwordUse()

    /**
     * AutoBlockHitMode.shouldBlockSwordUse()：连击计数挡格 —— 每 3 次命中的第 2 次挡格。
     * 注意 streak 状态机在每次调用时推进（忠实原实现）。
     */
    private fun autoShouldBlockSwordUse(): Boolean {
        if (requireMouseDown && !isUseItemButtonDown()) {
            return false
        }
        val player = mc.thePlayer ?: return false
        if (player.heldItem?.item !is ItemSword) return false
        val targetingEntity = mc.objectMouseOver?.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY
        var shouldBlock = true
        if (autoTargetStreak != 1 || !targetingEntity) {
            shouldBlock = false
            val maxTargetStreak = 3
            if (autoTargetStreak >= maxTargetStreak) {
                autoTargetStreak = 0
            }
        }
        autoTargetStreak = if (targetingEntity) ++autoTargetStreak else 1
        return shouldBlock
    }

    // ==================== 模式状态机 ====================

    private fun setManualBlocking(blocking: Boolean) {
        if (manualBlocking != blocking) {
            manualBlocking = blocking
            manualReleaseTime = 0L
            mc.gameSettings.keyBindUseItem.pressed = blocking
        }
    }

    private fun setPredictBlocking(blocking: Boolean) {
        if (predictBlocking == blocking) return
        predictBlocking = blocking
        mc.gameSettings.keyBindUseItem.pressed = blocking
    }

    private fun setLagBlocking(blocking: Boolean) {
        if (lagBlocking != blocking) return
        lagBlocking = blocking
        mc.gameSettings.keyBindUseItem.pressed = blocking
        if (!blocking) {
            mc.gameSettings.keyBindUseItem.pressTime = 0
        }
    }

    // ---- Predict ----

    private fun canPredict(): Boolean {
        if (mc.thePlayer == null || !isHoldingSword()) return false
        if (requireMouseDown && !isUseItemButtonDown()) return false
        return findDefaultTarget() != null
    }

    private fun resetPrediction() {
        damageObserved = false
        holdTimerStarted = false
        holdUntil = 0L
        lastDamageTime = 0L
        damageIntervalCount = 0
        nextDamageIntervalIndex = 0
        setPredictBlocking(false)
    }

    private fun getEarlyWindowMillis(): Long {
        var window = maximumHurtTime.toLong()
        if (includePing) {
            window += getAverageHitDelay()
        }
        return window + TICK_MILLIS
    }

    private fun getEarlyWindowTicks(): Int =
        ceil(getEarlyWindowMillis() / TICK_MILLIS.toDouble()).toInt()

    private fun updateReactiveBlocking(hurtResistantTime: Int) {
        if (hurtResistantTime > DAMAGEABLE_HURT_RESISTANT_TIME) {
            holdTimerStarted = false
            holdUntil = 0L
            setPredictBlocking(hurtResistantTime <= DAMAGEABLE_HURT_RESISTANT_TIME + getEarlyWindowTicks())
            return
        }
        if (predictBlocking) {
            releaseAfterConfiguredHold()
        }
    }

    private fun updatePredictedBlocking(hurtResistantTime: Int) {
        val now = System.currentTimeMillis()
        val expectedDamageTime = lastDamageTime + getAverageDamageInterval()
        val earlyWindow = getEarlyWindowMillis()
        val lateWindow = holdAfter * TICK_MILLIS
        val insidePredictionWindow = now >= expectedDamageTime - earlyWindow &&
                now <= expectedDamageTime + lateWindow
        val canTakeDamageSoon = hurtResistantTime <= DAMAGEABLE_HURT_RESISTANT_TIME + getEarlyWindowTicks()
        setPredictBlocking(insidePredictionWindow && canTakeDamageSoon)
    }

    private fun releaseAfterConfiguredHold() {
        val holdTicks = holdAfter
        if (holdTicks <= 0) {
            setPredictBlocking(false)
            return
        }
        val now = System.currentTimeMillis()
        if (!holdTimerStarted) {
            holdTimerStarted = true
            holdUntil = now + holdTicks * TICK_MILLIS
        }
        if (now >= holdUntil) {
            setPredictBlocking(false)
        }
    }

    private fun recordDamageInterval() {
        val now = System.currentTimeMillis()
        if (lastDamageTime > 0L) {
            val interval = now - lastDamageTime
            if (interval >= MIN_DAMAGE_INTERVAL_MILLIS && interval <= MAX_DAMAGE_INTERVAL_MILLIS) {
                damageIntervals[nextDamageIntervalIndex] = interval
                nextDamageIntervalIndex = (nextDamageIntervalIndex + 1) % DAMAGE_INTERVAL_CAPACITY
                if (damageIntervalCount < DAMAGE_INTERVAL_CAPACITY) {
                    ++damageIntervalCount
                }
            } else {
                damageIntervalCount = 0
                nextDamageIntervalIndex = 0
            }
        }
        lastDamageTime = now
    }

    private fun getAverageDamageInterval(): Long {
        val sampleCount = min(damageIntervalCount, PREDICTION_SAMPLE_COUNT)
        if (sampleCount <= 0) {
            return 0L
        }
        var total = 0L
        for (offset in 0 until sampleCount) {
            var index = nextDamageIntervalIndex - 1 - offset
            if (index < 0) {
                index += DAMAGE_INTERVAL_CAPACITY
            }
            total += damageIntervals[index]
        }
        return total / sampleCount
    }

    private fun hasStableDamagePattern(): Boolean =
        damageIntervalCount >= PREDICTION_SAMPLE_COUNT && lastDamageTime > 0L

    // ---- Lag ----

    private fun isReleaseUseItemPacket(packet: net.minecraft.network.Packet<*>): Boolean =
        packet is C07PacketPlayerDigging && packet.getStatus() === RELEASE_USE_ITEM

    /**
     * 把缓冲队列里的包按序补发。
     * addToSendQueue 仍会经过 NetworkManager mixin 触发 PacketEvent，
     * 因此必须先清空队列并置 flushingQueuedPackets 标记，
     * 让 onPacket 在补发期间直接跳过，否则会无限递归导致 StackOverflowError。
     */
    private fun flushQueuedPackets() {
        if (lagQueuedPackets.isEmpty() || flushingQueuedPackets) return
        val connection = mc.thePlayer?.sendQueue ?: return
        flushingQueuedPackets = true
        try {
            while (lagQueuedPackets.isNotEmpty()) {
                val packet = lagQueuedPackets.removeFirst()
                try {
                    connection.addToSendQueue(packet)
                } catch (_: Exception) {
                    // 玩家断线等场景下补发失败直接丢弃
                }
            }
        } finally {
            flushingQueuedPackets = false
        }
    }

    private fun lagFindTarget(): net.minecraft.entity.EntityLivingBase? =
        findTarget(targetAngle.toDouble(), targetDistance.toDouble())

    // ==================== 生命周期与事件 ====================

    override fun onEnable() {
        blockCounter = 0
        isBlocking = false
        trackerInitialized = false
        hitDelays.clear()
    }

    override fun onDisable() {
        // 松开所有可能被本模块按下的键
        if (manualBlocking || predictBlocking || lagBlocking) {
            mc.gameSettings.keyBindUseItem.pressed = false
            mc.gameSettings.keyBindUseItem.pressTime = 0
        }
        manualBlocking = false
        predictBlocking = false
        lagBlocking = false
        lagBufferingPackets = false
        lagBlockCycleCompleted = false
        lagQueuedPackets.clear()
        blockCounter = 0
        isBlocking = false
        resetPrediction()
    }

    /** Vape isAutoClickerActive() 的等价判断：自动点击 / 杀戮光环激活时手动挡格让位。 */
    private fun isAutoClickerActive(): Boolean =
        AutoClicker.handleEvents() || KillAura.handleEvents()

    val onAttack = handler<AttackEvent> { event ->
        if (isSimpleMode) {
            // ---- Simple 原有逻辑 ----
            val player = mc.thePlayer ?: return@handler
            val target = event.targetEntity ?: return@handler
            if (player.heldItem?.item !is ItemSword) return@handler
            val distSq = player.getDistanceSqToEntity(target)
            if (distSq > (range * range).toDouble()) return@handler
            blockCounter = blockTicks
            startBlocking()
        }
        // ---- Vape：追踪攻击目标（EventPreAttack 等价） ----
        (event.targetEntity as? net.minecraft.entity.EntityLivingBase)?.let {
            trackerTargetId = it.entityId
        }
    }

    val onPacket = handler<PacketEvent>(priority = Byte.MIN_VALUE) { event ->
        when (event.eventType) {
            EventState.SEND -> {
                // flushQueuedPackets 补发期间直接放行，避免递归缓冲/重复入队
                if (flushingQueuedPackets) return@handler
                val packet = event.packet
                // ---- 攻击时序追踪：C02 ATTACK ----
                if (packet is C02PacketUseEntity && packet.getAction() == C02PacketUseEntity.Action.ATTACK) {
                    // C02PacketUseEntity 没有 getEntityId()，通过 getEntityFromWorld 取回（同 Gapple.kt）
                    recordAttack(packet.getEntityFromWorld(mc.theWorld)?.entityId ?: -1)
                }
                if (isSimpleMode) return@handler

                // ---- Lag 模式：释放挡格后缓冲发包 ----
                if (mc.thePlayer == null) return@handler
                // Vape：跳过 C03（玩家位置包不缓冲）
                if (packet is C03PacketPlayer) return@handler
                if (event.isCancelled) return@handler
                if (lagBufferingPackets) {
                    val targetLost = lagFindTarget() == null || !isHoldingSword()
                    if (targetLost || lagBufferTimer.hasTimePassed(lagDelayMillis.toLong())) {
                        flushQueuedPackets()
                        lagBufferingPackets = false
                        lagBlockCycleCompleted = false
                    } else {
                        lagQueuedPackets.add(packet)
                        event.cancelEvent()
                    }
                    return@handler
                }
                if (isReleaseUseItemPacket(packet)) {
                    lagQueuedPackets.add(packet)
                    event.cancelEvent()
                    lagBufferingPackets = true
                    lagDelayMillis = Random.nextInt(lagDelay.first, lagDelay.last + 1)
                    lagBufferTimer.reset()
                }
            }

            EventState.RECEIVE -> {
                val packet = event.packet
                // ---- 攻击时序追踪：目标受击反馈（S19 opcode 2 / S0B type 1） ----
                val damageEntityId = when (packet) {
                    is S19PacketEntityStatus -> if (packet.opCode.toInt() == 2) packet.entityId else -1
                    is S0BPacketAnimation -> if (packet.animationType == 1) packet.entityID else -1
                    else -> -1
                }
                if (damageEntityId != -1 && damageEntityId == trackerTargetId) {
                    recordHitDelay()
                }
            }

            else -> {}
        }
    }

    val onGameTick = handler<GameTickEvent> {
        val player = mc.thePlayer ?: return@handler

        if (isSimpleMode) {
            // ---- Simple 原有逻辑 ----
            if (mc.currentScreen != null) {
                stopBlocking()
                blockCounter = 0
                return@handler
            }
            if (blockCounter > 0) {
                val holdingSword = player.heldItem?.item is ItemSword
                if (!holdingSword) {
                    stopBlocking()
                    blockCounter = 0
                    return@handler
                }
                if (!isBlocking) {
                    startBlocking()
                }
                blockCounter--
            } else {
                stopBlocking()
            }
        }
    }

    val onUpdate = handler<UpdateEvent> {
        val player = mc.thePlayer ?: return@handler
        if (isSimpleMode) return@handler

        // ---- Auto 模式：攻击按住时吞掉手动右键（EventMouseButton 取消的等价实现） ----
        if (mode == "Auto" && isHoldingSword() && requireMouseDown && isAttackButtonDown()) {
            mc.gameSettings.keyBindUseItem.pressTime = 0
        }

        // ---- Manual 模式 ----
        if (mode == "Manual") {
            if (isAutoClickerActive()) return@handler
            // 攻击键点击边缘检测（EventMouseButton 的 tick 级等价实现）
            val attackPressTime = mc.gameSettings.keyBindAttack.pressTime
            if (attackPressTime != 0 && !manualAttackPressHandled) {
                manualAttackPressHandled = true
                if (manualShouldBlock() && !manualBlocking && !playerIsBlocking()) {
                    setManualBlocking(true)
                    manualReleaseTime = System.currentTimeMillis() + 50L
                }
            } else if (attackPressTime == 0) {
                manualAttackPressHandled = false
            }
            val hurtTimeExpired =
                player.hurtTime > getExpectedHurtTimeTicks() + 1
            val releaseTimeReached =
                manualReleaseTime > 0L && System.currentTimeMillis() >= manualReleaseTime
            if (hurtTimeExpired || releaseTimeReached) {
                setManualBlocking(false)
            }
            return@handler
        }

        // ---- Predict 模式 ----
        if (mode == "Predict") {
            // 受击检测（EventLivingUpdate onDamaged 的等价实现：hurtTime 跳升）
            if (player.hurtTime > lastOwnHurtTime) {
                damageObserved = true
                holdTimerStarted = false
                holdUntil = 0L
                recordDamageInterval()
                setPredictBlocking(false)
            }
            lastOwnHurtTime = player.hurtTime

            if (!canPredict()) {
                resetPrediction()
                return@handler
            }
            val hurtResistantTime = player.hurtResistantTime
            if (damageObserved && hasStableDamagePattern()) {
                updatePredictedBlocking(hurtResistantTime)
            } else {
                updateReactiveBlocking(hurtResistantTime)
            }
            return@handler
        }

        // ---- Auto 模式（shouldBlock 查询式，状态推进在 shouldSimulateBlockHitForClicker / 手动点击路径） ----
        if (mode == "Auto") {
            return@handler
        }

        // ---- Lag 模式 ----
        if (mode == "Lag") {
            val target = lagFindTarget()
            if (target != null) {
                var shouldBlock = isHoldingSword()
                if (requireMouseDown && !isUseItemButtonDown()) {
                    shouldBlock = false
                }
                if (player.hurtTime > getExpectedHurtTimeTicks() + 1) {
                    setLagBlocking(false)
                    lagBlockCycleCompleted = false
                    return@handler
                }
                if (shouldBlock) {
                    if (lagBufferingPackets && lagBufferTimer.hasTimePassed((lagDelayMillis - 50).toLong())) {
                        setLagBlocking(true)
                        return@handler
                    }
                    if (!lagBlockCycleCompleted) {
                        if (!lagBlocking) {
                            setLagBlocking(true)
                        } else {
                            setLagBlocking(false)
                            lagBlockCycleCompleted = true
                        }
                    } else if (!lagBlocking && !playerIsBlocking()) {
                        lagBlockCycleCompleted = false
                    }
                } else if (lagBlocking) {
                    setLagBlocking(false)
                    lagBlockCycleCompleted = false
                }
                return@handler
            }
            if (isHoldingSword() && requireMouseDown && ignoreManualBlock &&
                !lagBufferingPackets && isUseItemButtonDown() && playerIsBlocking()
            ) {
                mc.gameSettings.keyBindUseItem.pressed = false
                mc.gameSettings.keyBindUseItem.pressTime = 0
                lagBlocking = false
                lagBlockCycleCompleted = false
                return@handler
            }
            if (player.hurtTime > getExpectedHurtTimeTicks() + 1) {
                setLagBlocking(false)
                lagBlockCycleCompleted = false
                return@handler
            }
            if (lagBlocking) {
                setLagBlocking(false)
                lagBlockCycleCompleted = false
            }
        }
    }

    // ==================== Simple 原有工具 ====================

    private fun startBlocking() {
        if (isBlocking) return
        mc.gameSettings.keyBindUseItem.pressed = true
        isBlocking = true
    }

    private fun stopBlocking() {
        if (!isBlocking) return
        mc.gameSettings.keyBindUseItem.pressed = false
        isBlocking = false
    }

    override val tag
        get() = when {
            isSimpleMode -> if (isBlocking) "${blockCounter}t" else null
            manualBlocking || predictBlocking || lagBlocking -> mode
            lagBufferingPackets -> "$mode buffering"
            else -> mode
        }

    // （原为 companion object：object 声明内不允许 companion，改为对象级常量，语义不变）
    private const val DAMAGEABLE_HURT_RESISTANT_TIME = 10
    private const val DAMAGE_INTERVAL_CAPACITY = 8
    private const val PREDICTION_SAMPLE_COUNT = 3
    private const val MIN_DAMAGE_INTERVAL_MILLIS = 250L
    private const val MAX_DAMAGE_INTERVAL_MILLIS = 1500L
    private const val TICK_MILLIS = 50L
}

/** 局部转发，避免 import 冲突的 currentRotation 读取。 */
private fun Rotation_currentRotation(): net.airplus.utils.rotation.Rotation? =
    net.airplus.utils.rotation.RotationUtils.currentRotation
