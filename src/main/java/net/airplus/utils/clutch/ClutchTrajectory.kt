/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.clutch

import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.client.MinecraftInstance.Companion.mc
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.simulation.SimulatedPlayer
import kotlin.math.max

/**
 * 掉落轨迹预测结果。
 *
 * @property willFallIntoVoid 模拟轨迹穿过世界底部（y < 0）——按掉虚空处理
 * @property safeLanding 模拟中进入水/岩浆等缓降流体，坠落无危险
 * @property fallHeight 危险下落格数：轨迹最高点 - 落点（未落地则取最低到达点）
 * @property landingY 落点 Y（掉虚空 / 时限内未落地为 null）
 */
data class ClutchTrajectory(
    val willFallIntoVoid: Boolean,
    val safeLanding: Boolean,
    val fallHeight: Double,
    val landingY: Double?,
)

/**
 * Clutch 触发判定：用 [SimulatedPlayer] 完整模拟玩家未来移动轨迹（含当前按键输入与动量），
 * 判定「总下落格数」与「是否掉虚空」两种触发条件。
 */
object ClutchTrajectoryEvaluator : MinecraftInstance {

    /** 空中模拟上限（覆盖虚空下落的前瞻窗口）。 */
    private const val MAX_AIR_SIM_TICKS = 100

    /** 地面悬崖前瞻模拟上限（走路摔悬崖的提前检测）。 */
    private const val MAX_GROUND_SIM_TICKS = 25

    fun evaluate(): ClutchTrajectory? {
        val player = mc.thePlayer ?: return null
        if (player.isRiding) return null

        val sim = SimulatedPlayer.fromClientPlayer(RotationUtils.modifiedInput)
        val maxTicks = if (player.onGround && player.fallDistance == 0f) MAX_GROUND_SIM_TICKS else MAX_AIR_SIM_TICKS

        var apexY = sim.posY
        var bottomY = sim.posY
        var landingY: Double? = null

        for (i in 0 until maxTicks) {
            sim.tick()

            if (sim.posY > apexY) apexY = sim.posY
            if (sim.posY < bottomY) bottomY = sim.posY

            // 水中 / 岩浆中缓降，无坠落危险
            if (sim.inWater || sim.isInLava()) {
                return ClutchTrajectory(false, true, 0.0, sim.posY)
            }

            // 世界底部以下 = 虚空
            if (sim.posY < 0.0) {
                return ClutchTrajectory(true, false, apexY - bottomY, null)
            }

            if (sim.onGround) {
                landingY = sim.posY
                break
            }
        }

        // 总下落格数 = 已累计坠落 + 模拟出的未来下落
        val futureFall = if (landingY != null) apexY - landingY else apexY - bottomY
        val fallHeight = futureFall + max(0.0, player.fallDistance.toDouble())
        return ClutchTrajectory(false, false, fallHeight, landingY)
    }
}
