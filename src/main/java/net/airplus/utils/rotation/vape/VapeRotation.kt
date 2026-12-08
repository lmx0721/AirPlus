/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.rotation.vape

import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationUtils.getFixedAngleDelta
import net.airplus.utils.timing.MSTimer
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Vape v4 SilentAura 旋转引擎的忠实移植（不使用 Vape 原有 RotationManager 管线，
 * 数学逻辑逐行对应）。
 *
 * 三个组成部分：
 * - [AimJitter]：SilentAuraAimJitter —— 瞄准点慢速漂移偏移（pitch/x/z 三轴）。
 * - [KissRotationEngine]：SilentAura 的 Kiss 旋转模式（KissClient Linear 引擎）。
 * - [VapeRotationContext]：PID 旋转模式（Vape 原始旋转引擎）+ Kiss 模式的每 tick 步进。
 *
 * 每个游戏 tick 由 RotationUtils.performAngleChange 调用一次：
 * KillAura 先填好输入（aimYaw / aimPitch / 距离 / 速度特征），再由 [stepVape] 或
 * [stepKiss] 输出本 tick 的旋转增量（度），由 RotationUtils 叠加到 currentRotation。
 */
class AimJitter(private val minValue: Double, private val maxValue: Double) {
    private val random = Random()
    private val retargetTimer = MSTimer()
    private var target = 0.0
    private var current = 0.0

    val currentOffset: Double
        get() = current

    /** SilentAuraAimJitter.update()：低频重抽目标 + 恒速逼近。 */
    fun update() {
        // MathUtil.randomExclusiveUpper(random, 100, 1000) = nextInt(900) + 100
        if (retargetTimer.hasTimePassed((100 + random.nextInt(900)).toLong())) {
            retargetTimer.reset()
            target = minValue + (maxValue - minValue) * random.nextDouble()
        }
        if (target > current) {
            current += 0.01 + MathUtilRandom.range(random, 0.0, 0.05)
            if (current > target) current = target
        } else if (target < current) {
            current -= 0.01 + MathUtilRandom.range(random, 0.0, 0.05)
            if (current < target) current = target
        }
    }

    fun reset() {
        current = 0.0
        target = 0.0
    }
}

private object MathUtilRandom {
    /** MathUtil.randomRange(random, min, max)。 */
    fun range(random: Random, min: Double, max: Double) = min + (max - min) * random.nextDouble()
}

/** MathUtil.wrapAngleTo180 的等价实现。 */
internal fun wrapAngleTo180(value: Float): Float {
    var f = value % 360f
    if (f >= 180f) f -= 360f
    if (f < -180f) f += 360f
    return f
}

internal fun wrapAngleTo180(value: Double): Double {
    var d = value % 360.0
    if (d >= 180.0) d -= 360.0
    if (d < -180.0) d += 360.0
    return d
}

internal fun clamp(value: Float, min: Float, max: Float) = if (value < min) min else if (value > max) max else value

/**
 * KissClient 26.2 自瞄旋转引擎（Linear 模式）的忠实移植（源自 Vape 的
 * KissRotationEngine，后者是对 KissClient 的等价移植）。
 *
 * 数学只有四步：
 * 1. 速度基准（speedOverride > 0 时用 override，否则 30 * 呼吸乘数）；
 * 2. |Δ| > 45° 时全速冲，否则线性减速到 min(base, |Δ| * 0.5 + 4)；
 * 3. copySign(min(|Δ|, step)) 防过冲；
 * 4. 本 tick 增量按鼠标灵敏度 GCD 量化（可叠加 off-grid 抖动打破网格特征）。
 *
 * 人味：双余弦速度呼吸（相位每 tick 前进 0.45~1.15 rad）+ 三角分布 ±0.15°
 * 低频抖动（距离越近幅度越大，3~7 tick 重抽，α=0.25 低通）——抖动加在目标
 * 绝对角上（按 Kiss 原始做法，否则会被 Linear 的 min 吃掉）。
 */
class KissRotationEngine {
    companion object {
        private const val BASE_SPEED = 30.0f
        private const val FAST_ANGLE = 45.0f
        private const val MIN_STEP = 4.0f
        private const val STEP_SCALE = 0.5f
        /** mc45() 的振幅：0.35 * 0.75。 */
        private const val SPEED_AMPLITUDE = 0.35f * 0.75f
        /** mc45() 混入的白噪声比例。 */
        private const val NOISE_MIX = 0.225f
        private const val TWO_PI = 6.2831855f
        /** updateJitter() 的抖动基值（度）。 */
        private const val JITTER_BASE = 0.15f

        /** 非网格抖动系数（0 = 关闭）：每 tick 在 GCD 吸附结果上叠加 ±factor*gcd 随机偏移。 */
        @Volatile
        var offGridJitter = 0.0f
            set(value) {
                field = max(0.0f, min(1.0f, value))
            }

        private fun snapDelta(delta: Float, gcd: Float): Float =
            if (gcd <= 0f || delta == 0f || delta.isNaN() || delta.isInfinite()) delta
            else (delta / gcd).roundToInt() * gcd

        /** gcdJitter：±factor*gcd 的随机偏移，打破「每步都精确落网格」的特征。 */
        private fun gcdJitter(gcd: Float, factor: Double): Float {
            if (factor <= 0.0 || gcd <= 0f || gcd.isNaN() || gcd.isInfinite()) return 0f
            val spread = factor * gcd
            return ((Math.random() * 2.0 - 1.0) * spread).toFloat()
        }
    }

    private val random = Random()
    /** mc45() 相位。 */
    private var phase = 0f
    /** 低通后的抖动偏移（度）。 */
    private var jitterYaw = 0f
    private var jitterPitch = 0f
    /** 抖动幅度倍率（"Kiss jitter" 设置，1.0 = Kiss 原版 0.15° 基值）。 */
    private var jitterScale = 1.0f
    /** 三角分布样本（度）。 */
    private var targetJitterYaw = 0f
    private var targetJitterPitch = 0f
    private var jitterTicks = 0
    private var jitterOwner: Any? = null

    fun setJitterScale(scale: Float) {
        jitterScale = max(0.0f, scale)
    }

    fun reset() {
        phase = 0f
        jitterYaw = 0f
        jitterPitch = 0f
        targetJitterYaw = 0f
        targetJitterPitch = 0f
        jitterTicks = 0
        jitterOwner = null
    }

    /** 换目标时清零抖动状态（Kiss b.java:436-460）。 */
    fun setTarget(target: Any?) {
        if (jitterOwner !== target) {
            jitterOwner = target
            jitterYaw = 0f
            jitterPitch = 0f
            targetJitterYaw = 0f
            targetJitterPitch = 0f
            jitterTicks = 0
        }
    }

    /**
     * 计算本 tick 的旋转增量。
     *
     * @param gcd 当前灵敏度对应的旋转网格（度），替代 Vape 的 SensitivityUtil.gcdDegrees()
     * @return {deltaYaw, deltaPitch}（度，已按 GCD 量化）
     */
    fun compute(
        aimYaw: Float, aimPitch: Float, currentYaw: Float, currentPitch: Float,
        speedOverride: Float, jitterEnabled: Boolean, distance: Double, range: Double, gcd: Float,
    ): FloatArray {
        advancePhase()
        var targetYaw = aimYaw
        var targetPitch = aimPitch
        if (jitterEnabled) {
            advanceJitter(distance, range)
            targetYaw += jitterYaw
            targetPitch = clamp(targetPitch + jitterPitch, -90f, 90f)
        }

        val deltaYaw = wrapAngleTo180(targetYaw - currentYaw)
        val deltaPitch = targetPitch - currentPitch

        // Kiss RotationEngine.apply()：Linear 分支 yaw / pitch 两轴共用同一个 baseStep
        val baseStep = if (speedOverride > 0f) speedOverride else BASE_SPEED * smoothMultiplier(0f)

        val stepYaw = if (abs(deltaYaw) > FAST_ANGLE) baseStep
        else min(baseStep, abs(deltaYaw) * STEP_SCALE + MIN_STEP)
        val stepPitch = if (abs(deltaPitch) > FAST_ANGLE) baseStep
        else min(baseStep, abs(deltaPitch) * STEP_SCALE + MIN_STEP)

        var appliedYaw = Math.copySign(min(abs(deltaYaw), stepYaw), deltaYaw)
        var appliedPitch = Math.copySign(min(abs(deltaPitch), stepPitch), deltaPitch)

        // Kiss b.java:1263-1267 / mv194:586-604 —— 量化对象是本 tick 增量，delta == 0 有特判
        if (gcd > 0f) {
            appliedYaw = snapDelta(appliedYaw, gcd) + gcdJitter(gcd, offGridJitter.toDouble())
            appliedPitch = snapDelta(appliedPitch, gcd) + gcdJitter(gcd, offGridJitter.toDouble())
        }
        return floatArrayOf(appliedYaw, appliedPitch)
    }

    /** Kiss mx337()：每 tick 让 mc45() 的呼吸相位随机前进 0.45~1.15 rad（mod 2π）。 */
    private fun advancePhase() {
        phase = (phase + 0.45f + random.nextFloat() * 0.7f) % TWO_PI
    }

    /**
     * Kiss mc45(float)：1 + 0.2625 * (2v - 1)，其中
     * v = 0.5 + 0.5 * (0.62 cos x + 0.38 cos(2.3x + 0.71)) 再混入 22.5% 白噪声。
     */
    private fun smoothMultiplier(offset: Float): Float {
        val x = phase + offset
        var wave = 0.5f + 0.5f * (0.62f * cos(x).toFloat() + 0.38f * cos(2.3f * x + 0.71f).toFloat())
        wave = wave * (1f - NOISE_MIX) + NOISE_MIX * random.nextFloat()
        return 1f + SPEED_AMPLITUDE * (2f * wave - 1f)
    }

    /**
     * Kiss updateJitter(Entity, double)：三角分布重抽 + 一阶低通。
     * 抖动幅度随距离变化 0.15 * (1 + 0.75 t²)，pitch 缩比 0.65。
     */
    private fun advanceJitter(distance: Double, range: Double) {
        val t = clamp((distance / max(range, 0.001)).toFloat(), 0f, 1f)
        val amplitude = JITTER_BASE * jitterScale * (1f + 0.75f * t * t)
        if (--jitterTicks <= 0) {
            targetJitterYaw = triangle(amplitude)
            targetJitterPitch = triangle(amplitude * 0.65f)
            jitterTicks = 3 + random.nextInt(5)
        }
        targetJitterYaw = clamp(targetJitterYaw, -amplitude, amplitude)
        targetJitterPitch = clamp(targetJitterPitch, -amplitude * 0.65f, amplitude * 0.65f)
        jitterYaw += (targetJitterYaw - jitterYaw) * 0.25f
        jitterPitch += (targetJitterPitch - jitterPitch) * 0.25f
    }

    /** Kiss mc763：两个均匀分布相减得到三角分布，值域 [-amp, amp]。 */
    private fun triangle(amplitude: Float): Float =
        (random.nextFloat() + random.nextFloat() - 1f) * amplitude
}

/**
 * Vape SilentAura 旋转控制器状态的忠实移植。
 *
 * 对应 Vape 的组合：SilentAura（PID 数学）+ SilentAuraRotationController（速度）
 * + AdaptiveRotationController/FixedRotationController（步进器 + pending 鼠标步）。
 * 原管线里的「鼠标步 → gcd 对齐」应用方式被保留：pending 以鼠标步为单位累积，
 * 每 tick 取整数部分乘以 gcd 应用，小数部分保留到下一 tick（亚步进平滑）。
 */
class VapeRotationContext {
    // ---- 每 tick 输入（KillAura 填充） ----
    /** 期望 yaw（瞄准点水平角，SilentAura 的 desiredRotation.getYaw()）。 */
    var aimYaw = 0f
    /** 期望 pitch（SilentAura 的 targetPitch = RotationUtil.h(...)）。 */
    var aimPitch = 0f
    /** 玩家（脚部坐标）到瞄准点的距离（player.i(aimX, aimY, aimZ)）。 */
    var aimDistance = 0.0
    /** 玩家到目标实体坐标的距离（速度函数里的 < 0.8 减速判定）。 */
    var targetDistance = 0.0
    /** 目标水平移动量（|current - previous| 的水平模）。 */
    var horizontalTargetMotion = 0.0
    /** 玩家水平速度。 */
    var playerHorizontalSpeed = 0f
    /** 玩家竖直速度（motionY）。 */
    var playerVerticalMotion = 0.0
    /** 当前是否有界面打开（PID 积分清零条件）。 */
    var screenOpen = false
    /** 准星是否已压在目标上（影响 yaw 比例增益 0.05/0.1）。 */
    var onTarget = false

    // ---- 设置镜像 ----
    var aimSpeed = 7f
    var kissSpeed = 30f
    var kissJitterScale = 1f
    var kissOffGridJitter = 0f

    // ---- PID 状态 ----
    private var yawIntegral = 0f
    private var pitchIntegral = 0f
    private var yawProportionalScale = 1f
    private var yawIntegralScale = 1f
    private var pitchProportionalScale = 1f
    private var pitchIntegralScale = 1f

    // ---- 步进器状态（AdaptiveRotationController，鼠标步单位） ----
    private var pendingYawDelta = 0f
    private var pendingPitchDelta = 0f

    private val kissEngine = KissRotationEngine()

    /** SilentAura.randomizeGainFactors()：换目标时随机化 PID 增益比例。 */
    fun randomizeGainFactors() {
        pitchProportionalScale = (0.85f + Math.random().toFloat() * 0.3f)
        pitchIntegralScale = (0.85f + Math.random().toFloat() * 0.3f)
        yawProportionalScale = (0.8f + Math.random().toFloat() * 0.4f)
        yawIntegralScale = (0.85f + Math.random().toFloat() * 0.3f)
    }

    /** 换目标：重置 PID 积分、随机化增益、清抖动与 pending 步。 */
    fun onTargetChanged(target: Any?) {
        yawIntegral = 0f
        pitchIntegral = 0f
        randomizeGainFactors()
        pendingYawDelta = 0f
        pendingPitchDelta = 0f
        kissEngine.setTarget(target)
    }

    fun resetIntegrals() {
        yawIntegral = 0f
        pitchIntegral = 0f
    }

    fun resetAll() {
        yawIntegral = 0f
        pitchIntegral = 0f
        pendingYawDelta = 0f
        pendingPitchDelta = 0f
        kissEngine.reset()
    }

    /**
     * SilentAuraRotationController.getSpeed()：aimSpeed × 对数正态乘数（clamp 1.4~3.0），
     * 距离 < 0.8 时按距离比例减速。
     */
    private fun controllerSpeed(): Float {
        var uniform1 = Math.random()
        val uniform2 = Math.random()
        if (uniform1 < 1.0e-4) uniform1 = 1.0e-4
        val gaussian = sqrt(-2.0 * ln(uniform1)) * cos(Math.PI * 2 * uniform2)
        var multiplier = exp(0.65 + 0.25 * gaussian)
        multiplier = max(1.4, min(3.0, multiplier))
        var reach = aimSpeed * multiplier
        if (targetDistance < 0.8) {
            reach *= targetDistance / 0.8
        }
        return reach.toFloat()
    }

    /**
     * PID 旋转模式（Vape 原始旋转引擎）的本 tick 步进。
     *
     * @param current 当前托管旋转（上一 tick 应用后的 currentRotation）
     * @param previous 上上 tick 的托管旋转（lastRotations[1]，用于差分速度特征）
     * @return (yawDelta, pitchDelta)（度，gcd 对齐），null = 本 tick 不动
     */
    fun stepVape(current: Rotation, previous: Rotation): Pair<Float, Float>? {
        val gcd = getFixedAngleDelta()
        if (gcd <= 0f) return null
        // mouseScale * 0.15 == gcd（(s*0.6+0.2)^3 * 8 * 0.15 == (s*0.6+0.2)^3 * 1.2）
        val mouseScale = gcd / 0.15f
        val managedYaw = current.yaw
        val managedPitch = current.pitch

        val previousPitchStep = managedPitch - previous.pitch
        var previousYawStep = wrapAngleTo180(managedYaw - previous.yaw)

        val desiredYaw = aimYaw
        var yawError = wrapAngleTo180(desiredYaw - managedYaw)
        var pitchError = wrapAngleTo180(aimPitch - managedPitch)

        val integrationStep = 0.05f
        val yawContinuingInSameDirection = sign(yawError) == sign(previousYawStep)

        val pitchProportionalGain = 0.45f * pitchProportionalScale
        val pitchIntegralGain = 0.91f * pitchIntegralScale
        var yawProportionalGain = (if (onTarget) 0.05f else 0.1f) * yawProportionalScale
        val yawIntegralGain = 0.33f * yawIntegralScale

        if (abs(playerVerticalMotion) > 0.1) {
            pitchError *= (1f + Math.random() * 0.32).toFloat()
        }
        if (yawContinuingInSameDirection && abs(yawError) < 20f) {
            yawProportionalGain *= 2.5f
            // Java 原版：previousYawStep 只在这个分支内原地缩放，
            // 后续 pitch/yaw 两个控制误差都用缩放后的值
            previousYawStep *= (1f + min(horizontalTargetMotion + playerHorizontalSpeed, 0.25).toFloat())
        }

        if (aimDistance < 0.8) {
            val distanceScale = (aimDistance / 0.8).toFloat()
            pitchError *= distanceScale * distanceScale
            yawError *= distanceScale
        }

        val pitchControlError = pitchError - previousPitchStep +
                previousYawStep * integrationStep * (if (Math.random() >= 0.5) -1f else 1f)
        val yawControlError = yawError - previousYawStep

        pitchIntegral += pitchControlError * integrationStep
        yawIntegral += yawControlError * integrationStep

        val pitchAdjustment = pitchProportionalGain * pitchControlError + pitchIntegralGain * pitchIntegral
        var yawAdjustment = yawProportionalGain * yawControlError + yawIntegralGain * yawIntegral

        if (abs(yawError) > 120f) {
            yawIntegral = 0f
            yawAdjustment = 0f
        }
        if (screenOpen) {
            yawIntegral = 0f
            pitchIntegral = 0f
        }

        // SilentAura: rotationController.setTargetRotation(managedYaw + yawError + yawAdjustment/3, managedPitch + pitchAdjustment)
        val targetYaw = managedYaw + yawError + yawAdjustment / 3f
        val targetPitch = managedPitch + pitchAdjustment

        // ---- SilentAuraRotationController / AdaptiveRotationController 步进 ----
        // Vape 的控制器每个游戏 tick 推进 round(50 * sensitivityTimeScale) 次
        //（RotationManager.onTick 补齐 + onPreRenderTick 逐帧推进，sensitivityTimeScale
        // = 1/mouseScale），每次 update()（重抽随机速度、clampStepToRemaining）+
        // applyPendingMovement()（整数步落地，小数保留到下轮）。原移植每 tick 只推进
        // 一次，瞄准速度比 Vape 慢约 50 倍 —— 这里按 tick 合并等价执行。
        var localYaw = managedYaw
        var localPitch = managedPitch
        var totalDeltaYaw = 0f
        var totalDeltaPitch = 0f
        val updateCount = Math.round(50f / mouseScale)
        repeat(updateCount) {
            // updateYaw()：每次调用都重抽一次 getSpeed()
            val stepYaw = controllerSpeed() * 0.25f
            val predictedYaw = localYaw + pendingYawDelta.toInt() * mouseScale * 0.15f
            val remainingYaw = wrapAngleTo180(targetYaw - predictedYaw)
            if ((abs(remainingYaw) / gcd).roundToInt() > 0) {
                val remainingSteps = abs(remainingYaw) / gcd
                pendingYawDelta += if (remainingYaw > 0f) min(stepYaw, remainingSteps) else -min(stepYaw, remainingSteps)
            }

            // updatePitch()：pitch 预测对 -90 有 -89.99 特判；误差同样 wrap 到 180
            val stepPitch = controllerSpeed() * 0.25f
            val basePitch = if (localPitch == -90f) -89.99f else localPitch
            val predictedPitch = basePitch + pendingPitchDelta.toInt() * mouseScale * 0.15f
            val remainingPitch = wrapAngleTo180(targetPitch - predictedPitch)
            if ((abs(remainingPitch) / gcd).roundToInt() > 0) {
                val remainingSteps = abs(remainingPitch) / gcd
                pendingPitchDelta += if (remainingPitch > 0f) min(stepPitch, remainingSteps) else -min(stepPitch, remainingSteps)
            }

            // applyPendingMovement()：整数步应用，小数保留；currentYaw/Pitch 同步累积
            // （等价于原版的 applyMouseDelta），保证下一轮 predicted 用的是推进后的角
            val yawSteps = pendingYawDelta.toInt()
            val pitchSteps = pendingPitchDelta.toInt()
            pendingYawDelta -= yawSteps
            pendingPitchDelta -= pitchSteps
            val dYaw = yawSteps * mouseScale * 0.15f
            val dPitch = pitchSteps * mouseScale * 0.15f
            localYaw += dYaw
            localPitch += dPitch
            totalDeltaYaw += dYaw
            totalDeltaPitch += dPitch
        }
        if (totalDeltaYaw == 0f && totalDeltaPitch == 0f) return null
        return totalDeltaYaw to totalDeltaPitch
    }

    /**
     * Kiss 旋转模式的本 tick 步进（SilentAura.updateAimKiss）。
     * 输出已按 gcd 量化（可含 off-grid 抖动），调用方不得再过 withGCD()。
     */
    fun stepKiss(current: Rotation): Pair<Float, Float> {
        kissEngine.setJitterScale(kissJitterScale)
        KissRotationEngine.offGridJitter = kissOffGridJitter
        val step = kissEngine.compute(
            aimYaw, aimPitch, current.yaw, current.pitch,
            kissSpeed, true, aimDistance, 6.0, getFixedAngleDelta(),
        )
        return step[0] to step[1]
    }
}
