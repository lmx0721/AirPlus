/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.human

import net.airplus.utils.extensions.fixedSensitivityPitch
import net.airplus.utils.extensions.fixedSensitivityYaw
import java.util.Random
import java.util.SplittableRandom
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Vape v4 LeftClicker 点击引擎的忠实移植（ClickEngine + AutoClickerTimingState +
 * ClickerWorker.runClickCycle），不使用 Vape 原有的按键输入管线 —— 点击落地改为
 * AirPlus 的 KeyBinding.onTick / KeyBinding.pressed。
 *
 * 三种随机化模式（对应 Vape 的 Normal / Extra / Extra+）：
 * - Normal：1000 / cps 恒定延迟（cps 在区间内均匀抽样）。
 * - Extra：Legacy 分相位算法（突发 burst + 快慢相位交替）。
 * - Extra+：AutoClickerTimingState —— CPS 目标漂移 + 疲劳 + 突发 + 微抖 + 停顿。
 */
class VapeAutoClickerTimingState(seed: Long) {
    // 0x9E3779B97F4A7C15 的 Long 二补码（Kotlin 不允许超出 Long 正值域的十六进制字面量）
    private val random = SplittableRandom(mixSeed(seed xor -7046029254386353131L))
    private val timingSalt = mixSeed(randomSeedForSalt())

    private var minimumCps = 1.0
    private var maximumCps = 2.0
    private var currentCps = 0.0
    private var targetCps = 0.0
    private var targetOffset = 0.0
    private var pauseChanceOffset = 0.0
    private var repeatDelayChance = 0.06
    private var initialized = false
    private var nextDriftTimestamp = 0L
    private var nextTargetTimestamp = 0L
    private var fatigue = 0.0
    private var clicksSinceVariation = 0
    private var burstClicksRemaining = 0
    private var lastClickTimestamp = 0L
    private var previousDelayMillis = 0L

    private fun randomSeedForSalt(): Long {
        val random = Random()
        return random.nextLong() + (-3335678366873096957L)
    }

    private fun scheduleTargetChange(now: Long) {
        nextTargetTimestamp = now + randomDuration(now, MIN_TARGET_INTERVAL_MILLIS, MAX_TARGET_INTERVAL_MILLIS)
    }

    private fun scheduleDrift(now: Long) {
        nextDriftTimestamp = now + randomDuration(now, MIN_DRIFT_INTERVAL_MILLIS, MAX_DRIFT_INTERVAL_MILLIS)
    }

    /** 六均匀和近似正态，标准差归一到 1（(sum - 3) * sqrt(6/5) / sqrt(6/5)? —— 逐行对应原实现系数）。 */
    private fun sampleNormalDistribution(): Double {
        var sampleSum = 0.0
        repeat(6) { sampleSum += random.nextDouble() }
        return (sampleSum - 3.0) * 1.22474487139
    }

    private fun initializeTiming(now: Long) {
        scheduleDrift(now)
        scheduleTargetChange(now)
        targetOffset = (random.nextDouble() * 2.0 - 1.0) * 0.75
        targetCps = clamp(midpoint(minimumCps, maximumCps) + targetOffset, minimumCps, maximumCps)
    }

    private fun randomDuration(now: Long, minimumDuration: Long, maximumDuration: Long): Long {
        val timeComponent = (now xor timingSalt) and 0xFFFFL
        val durationRange = (maximumDuration - minimumDuration + 1L).toInt()
        return minimumDuration +
                ((abs(timeComponent.toInt()) + random.nextInt(durationRange)) % durationRange)
    }

    private fun sampleClickNoise(): Double {
        val normalSample = sampleNormalDistribution()
        val variationRoll = random.nextDouble()
        if (variationRoll < 0.12) {
            return (random.nextDouble() - 0.5) * 3.0
        }
        if (variationRoll < 0.17) {
            return normalSample * (1.4 + random.nextDouble() * 0.6)
        }
        return normalSample
    }

    fun configureCpsRange(minimumCps: Int, maximumCps: Int) {
        val rawMinimumCps = max(0, minimumCps).toDouble()
        val rawMaximumCps = max(rawMinimumCps, maximumCps.toDouble())
        var scaledMinimumCps = rawMinimumCps * 1.5
        var scaledMaximumCps = rawMaximumCps * 1.5
        scaledMinimumCps = max(0.5, scaledMinimumCps)
        scaledMaximumCps = max(0.5, scaledMaximumCps)

        this.minimumCps = scaledMinimumCps
        this.maximumCps = max(scaledMinimumCps + 0.1, scaledMaximumCps)
        if (!initialized) {
            targetCps = midpoint(this.minimumCps, this.maximumCps)
            currentCps = clamp(targetCps + sampleNormalDistribution() * 0.25, this.minimumCps, this.maximumCps)
        }
    }

    fun getNextDelayMillis(): Long {
        val now = System.currentTimeMillis()
        if (!initialized) {
            initialized = true
            initializeTiming(now)
            lastClickTimestamp = now
        }

        val idleDuration = if (lastClickTimestamp == 0L) 0L else now - lastClickTimestamp
        if (idleDuration >= IDLE_RESET_THRESHOLD_MILLIS) {
            val recoveryAmount = min(5000L, idleDuration) / 10.0
            fatigue = max(0.0, fatigue - 0.004 * recoveryAmount)
            burstClicksRemaining = if (random.nextDouble() < 0.7) 2 + random.nextInt(4) else 0
            repeatDelayChance = 0.03 + random.nextDouble() * 0.06
            pauseChanceOffset = random.nextDouble() * 0.04
        }

        if (++clicksSinceVariation > 80 + random.nextInt(120)) {
            repeatDelayChance = 0.03 + random.nextDouble() * 0.06
            pauseChanceOffset = random.nextDouble() * 0.04
            clicksSinceVariation = 0
        }

        if (now >= nextDriftTimestamp) {
            val drift = sampleNormalDistribution()
            currentCps += 0.25 * (targetCps - currentCps) + 0.45 * drift
            if (random.nextDouble() < 0.03) {
                currentCps += (random.nextDouble() - 0.5) * 1.2
            }
            currentCps = clamp(currentCps, minimumCps, maximumCps)
            scheduleDrift(now)
        }

        if (now >= nextTargetTimestamp) {
            targetOffset = (random.nextDouble() * 2.0 - 1.0) * 0.75
            targetCps = clamp(midpoint(minimumCps, maximumCps) + targetOffset, minimumCps, maximumCps)
            scheduleTargetChange(now)
        }

        val isBurstClick = burstClicksRemaining > 0
        var effectiveCps = currentCps
        if (isBurstClick) {
            effectiveCps *= 1.0 + 0.05 * (0.4 + 0.8 * random.nextDouble())
            --burstClicksRemaining
        }
        effectiveCps *= 1.0 - min(MAX_FATIGUE, fatigue)
        effectiveCps = clamp(effectiveCps, minimumCps, maximumCps)

        val baseDelay = 1000.0 / effectiveCps
        val timingMultiplier = exp(0.24 * sampleClickNoise())
        val maximumMicroJitter = 35 + (random.nextInt(11) - 5)
        var delayMillis = baseDelay * timingMultiplier + random.nextInt(max(1, maximumMicroJitter) + 1)
        if (isBurstClick) {
            delayMillis += random.nextInt(15)
        }
        if (previousDelayMillis > 0L && random.nextDouble() < repeatDelayChance) {
            delayMillis += previousDelayMillis + random.nextInt(7) - 3L
        }
        if (random.nextDouble() < 0.07) {
            delayMillis *= 0.7 + random.nextDouble() * 0.2
        }
        val pauseChance = min(0.04 + 0.12 * fatigue + pauseChanceOffset, 0.18)
        if (random.nextDouble() < pauseChance) {
            delayMillis += 50 + random.nextInt(101)
        }

        fatigue = min(MAX_FATIGUE, fatigue + 0.015)
        lastClickTimestamp = now
        previousDelayMillis = max(1.0, min(delayMillis, Int.MAX_VALUE.toDouble())).toLong()
        return previousDelayMillis
    }

    private fun midpoint(first: Double, second: Double) = (first + second) * 0.5

    private fun clamp(value: Double, minimum: Double, maximum: Double) = max(minimum, min(maximum, value))

    companion object {
        private const val MIN_DRIFT_INTERVAL_MILLIS = 1200L
        private const val MAX_DRIFT_INTERVAL_MILLIS = 3200L
        private const val MIN_TARGET_INTERVAL_MILLIS = 30000L
        private const val MAX_TARGET_INTERVAL_MILLIS = 90000L
        private const val IDLE_RESET_THRESHOLD_MILLIS = 1200L
        private const val MAX_FATIGUE = 0.4

        private fun mixSeed(seed: Long): Long {
            var s = seed
            s = (s xor s ushr 30) * -4658895280553007687L
            s = (s xor s ushr 27) * -7723592293110705685L
            return s xor s ushr 31
        }
    }
}

/**
 * Vape ClickEngine（左键）的忠实移植：随机化延迟算法 + 点击抖动（jitter）状态。
 * 抖动以「鼠标步」为单位生成（±7 步），每 tick 逐份累积 pending，渲染帧应用
 * 整数部分并清零余量（MathUtil.floor(MathUtil.c(x, 1)) 语义）。
 */
class VapeClickEngine {
    private val random = Random()
    private val timingState = VapeAutoClickerTimingState(Random().nextLong())

    // Legacy（Extra）相位状态
    private var lastClickDelayMillis = 0L
    private var burstActive = false
    private var burstLength = 0
    private var burstClickCount = 0
    private var fastPhaseActive = true
    private var fastPhaseClickCount = 0
    private var configuredFastPhaseLength = 0
    private var slowPhaseLength = 0
    private var slowPhaseClickCount = 0

    // Jitter 状态
    private var pendingYawJitter = 0f
    private var pendingPitchJitter = 0f
    private var remainingJitterSteps = 0.0
    private var jitterStepCount = 0.0
    private var horizontalJitterOffset = 0.0
    private var verticalJitterOffset = 0.0

    /** ClickEngine.calculateNextClickDelay()（index：0 Normal / 1 Extra / 2+ Extra+）。 */
    fun calculateNextClickDelay(minimumCps: Int, maximumCps: Int, randomizationModeIndex: Int): Long {
        val cpsRangeSize = maximumCps - minimumCps
        var selectedCps = if (cpsRangeSize <= 0) minimumCps else random.nextInt(cpsRangeSize) + minimumCps + 1

        if (randomizationModeIndex == 0) {
            lastClickDelayMillis = (1000 / selectedCps).toLong()
            return lastClickDelayMillis
        }
        if (selectedCps == 0) {
            selectedCps = 1
        }
        if (randomizationModeIndex == 1) {
            return calculateLegacyRandomizedDelay(selectedCps)
        }

        timingState.configureCpsRange(minimumCps, maximumCps)
        return timingState.getNextDelayMillis()
    }

    private fun calculateLegacyRandomizedDelay(selectedCps: Int): Long {
        if (!burstActive) {
            lastClickDelayMillis = (1000 / selectedCps).toLong()
            if (random.nextInt(4) == 1) {
                burstActive = true
                burstLength = 1 + random.nextInt(5)
            } else if (random.nextInt(10) != 1 && random.nextInt(10) == 1) {
                burstActive = true
                burstLength = 5 + random.nextInt(10)
            }
        }
        if (burstActive && ++burstClickCount >= burstLength) {
            burstClickCount = 0
            burstActive = false
        }
        if (random.nextInt(48) % (if (fastPhaseActive) 6 else 10) == 0 && !burstActive) {
            lastClickDelayMillis += random.nextInt(45) + 40L
        }
        if (fastPhaseActive) {
            if (++fastPhaseClickCount >= configuredFastPhaseLength) {
                slowPhaseLength = 75 + random.nextInt(125)
                fastPhaseActive = false
                fastPhaseClickCount = 0
            }
            val phaseDelay = if (random.nextInt(5) == 3) 50L else 25L
            return lastClickDelayMillis + phaseDelay
        }
        if (++slowPhaseClickCount >= slowPhaseLength) {
            fastPhaseActive = true
            configuredFastPhaseLength = 7 + random.nextInt(8)
            slowPhaseClickCount = 0
        }
        return lastClickDelayMillis
    }

    /** ClickEngine.generateJitter()：每次点击生成 ±7 鼠标步的抖动位移。 */
    fun generateJitter() {
        val maximumOffset = 7.0f
        horizontalJitterOffset = random.nextDouble() * maximumOffset * 2 - maximumOffset
        verticalJitterOffset = random.nextDouble() * maximumOffset * 2 - maximumOffset
        val jitterSteps = (abs(horizontalJitterOffset) + abs(verticalJitterOffset)) * 0.45
        jitterStepCount = jitterSteps
        remainingJitterSteps = jitterSteps
    }

    /** ClickEngine.updateJitter()：每游戏 tick 把抖动位移平摊到 pending。 */
    fun updateJitter() {
        if (remainingJitterSteps > 0.0) {
            pendingYawJitter += (horizontalJitterOffset / jitterStepCount).toFloat()
            pendingPitchJitter += (verticalJitterOffset / jitterStepCount).toFloat()
            remainingJitterSteps -= 1.0
        } else {
            pendingYawJitter = 0f
            pendingPitchJitter = 0f
        }
    }

    /**
     * ClickEngine.applyJitterRotation()：每帧把 pending 的整数部分作为鼠标步
     * 应用到视角（1 鼠标步 = gcd 度），余量清零。
     *
     * @return 本帧是否应用了旋转（调用方避免无效运算）
     */
    fun applyJitterRotation(player: net.minecraft.client.entity.EntityPlayerSP, gcd: Float): Boolean {
        if (pendingYawJitter == 0f && pendingPitchJitter == 0f) {
            return false
        }
        val yawSteps = pendingYawJitter.toInt()
        val pitchSteps = pendingPitchJitter.toInt()
        pendingYawJitter = 0f
        pendingPitchJitter = 0f
        if (yawSteps == 0 && pitchSteps == 0) {
            return false
        }
        if (yawSteps != 0) player.fixedSensitivityYaw += yawSteps * gcd
        if (pitchSteps != 0) player.fixedSensitivityPitch += pitchSteps * gcd
        return true
    }

    fun reset() {
        burstActive = false
        burstLength = 0
        burstClickCount = 0
        fastPhaseActive = true
        fastPhaseClickCount = 0
        configuredFastPhaseLength = 0
        slowPhaseLength = 0
        slowPhaseClickCount = 0
        lastClickDelayMillis = 0L
        pendingYawJitter = 0f
        pendingPitchJitter = 0f
        remainingJitterSteps = 0.0
        jitterStepCount = 0.0
        horizontalJitterOffset = 0.0
        verticalJitterOffset = 0.0
    }
}
