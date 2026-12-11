/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.clutch

import net.airplus.utils.block.center
import net.airplus.utils.block.state
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.client.MinecraftInstance.Companion.mc
import net.airplus.utils.extensions.eyes
import net.airplus.utils.extensions.plus
import net.airplus.utils.extensions.times
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.rotation.RotationUtils.getVectorForRotation
import net.airplus.utils.simulation.SimulatedPlayer
import net.minecraft.entity.Entity
import net.minecraft.util.AxisAlignedBB
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing
import net.minecraft.util.MathHelper
import net.minecraft.util.MovingObjectPosition
import net.minecraft.util.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 一条已就绪的放置计划：对 [clickPos] 的 [side] 面右键，新方块落在 [resultPos]。
 *
 * @property clickPos 点击对象（必须已存在的实体方块）
 * @property side 点击面
 * @property hitVec 点击点（面中心，用于 C08 的 facing 偏移）
 * @property resultPos 新方块出现位置
 * @property rotation 从「放置生效时刻的预测眼位」看向点击点的视线角
 * @property score 评分，越高越优
 */
data class ClutchPlan(
    val clickPos: BlockPos,
    val side: EnumFacing,
    val hitVec: Vec3,
    val resultPos: BlockPos,
    val rotation: Rotation,
    val score: Double,
)

/**
 * Clutch 支撑点搜索与计划校验。
 *
 * 设计原则（自研，非移植）：
 * - **时间前瞻**：放置不是瞬时的——旋转按速度要花若干 tick、放下的方块再 1 tick 才生效。
 *   对每个候选点先用「当前旋转 → 目标视线」的角差和旋转速度算出放置生效时刻，
 *   再用模拟轨迹表取届时玩家位置，一切判定（层高/距离/碰撞/视线/评分）都以届时位置为基准：
 *   支撑块必须严格在脚下 —— 与脚同层/放到脚上（路径太高）直接放弃并继续往下搜，
 *   沉到脚以下 [MAX_DROP_BELOW_FEET] 格（路径太低）也剔除；
 * - 枚举玩家脚下附近区域内的实体方块，选取「面向届时眼位」的面做 raytrace 验证；
 * - 评分优先「届时轨迹会经过的列」（能接住下落）与近距离；
 * - [isPlanViable] 每游戏 tick 用**剩余**旋转耗时复核计划，任一项失效立即放弃重选。
 */
object ClutchPlanner : MinecraftInstance {

    /** 落点低于届时脚的最大格数：沉得更深的选点视为不可用，直接弃用。 */
    const val MAX_DROP_BELOW_FEET = 3

    /** 搜索半径（水平，格）。 */
    private const val SEARCH_RADIUS = 4

    /** 向下搜索层数的上限（下落越快、旋转越慢，需要往脚下搜得越深）。 */
    private const val MAX_SEARCH_BELOW = 20

    /** 轨迹表长度（覆盖慢旋转的最坏前置 tick 数）。 */
    private const val MAX_LEAD_TICKS = 40

    /** 轨迹采样点：未来某 tick 的玩家位置与动量。 */
    private data class TrajPoint(
        val x: Double, val y: Double, val z: Double,
        val mx: Double, val my: Double, val mz: Double,
    )

    /**
     * 搜索当前最优放置计划。
     *
     * @param strategy "Vertical"（仅脚旁近点，垂直搭块）或 "Horizontal"（允许更远横向路径）
     * @param maxHorizontalDist 策略对应的水平距离上限
     * @param currentRotation 当前已生效旋转（估算旋转耗时用）
     * @param rotationSpeed 每 tick 最大旋转角速度（度），由模块按 RotationSettings 提供
     */
    fun findPlan(
        strategy: String,
        maxHorizontalDist: Double,
        currentRotation: Rotation,
        rotationSpeed: Float,
    ): ClutchPlan? {
        val player = mc.thePlayer ?: return null
        val world = mc.theWorld ?: return null
        val reach = mc.playerController?.blockReachDistance?.toDouble() ?: 4.5

        // 未来轨迹表（index = 未来 tick 数 - 1）
        val table = trajectoryTable()

        val feet = BlockPos(player.posX, player.posY, player.posZ)
        val feetY = feet.y

        // 只搜脚下：支撑块必须严格低于脚（同层/放到脚上在坠落下都接不住，直接放弃再往下找）。
        // 届时最低脚位决定向下搜多深：下落越快、旋转越慢，目标要埋得越深。
        val lowestFutureY = table.minOfOrNull { it.y } ?: player.posY
        val fallExtension = (feetY - floor(lowestFutureY).toInt()).coerceIn(0, MAX_SEARCH_BELOW)
        val dyLow = -(MAX_DROP_BELOW_FEET + fallExtension)
        val dyHigh = -1

        val playerBox = player.entityBoundingBox
        val eyeHeight = player.getEyeHeight()
        var best: ClutchPlan? = null

        for (dx in -SEARCH_RADIUS..SEARCH_RADIUS) {
            for (dz in -SEARCH_RADIUS..SEARCH_RADIUS) {
                for (dy in dyLow..dyHigh) {
                    val clickPos = feet.add(dx, dy, dz)
                    val state = clickPos.state ?: continue

                    // 点击对象必须是有碰撞盒的实体方块（排除液体/火/植物）
                    if (state.block.getCollisionBoundingBox(world, clickPos, state) == null) continue

                    for (side in candidateSides(clickPos)) {
                        val resultPos = clickPos.offset(side)

                        // 目标位必须可放置（空气或可替换）
                        val rs = resultPos.state
                        if (rs != null && !world.isAirBlock(resultPos) && !rs.block.isReplaceable(world, resultPos)) continue

                        val c = clickPos.center
                        val hitVec = Vec3(
                            c.xCoord + side.frontOffsetX * 0.5,
                            c.yCoord + side.frontOffsetY * 0.5,
                            c.zCoord + side.frontOffsetZ * 0.5,
                        )

                        // ---- 时间前瞻：放置生效时刻 = 旋转耗时 + 1 tick 放置延迟 ----
                        // 先用当前眼位粗算视线角估耗时，再用届时眼位精算并校准耗时
                        var rotation = rotationTo(player.eyes, hitVec)
                        var ticksToPlace = ticksToReach(currentRotation, rotation, rotationSpeed)
                        var future = tableAt(table, ticksToPlace)

                        // 用届时眼位重算视线角（这才是真正要用的视角），并再迭代一次校准耗时
                        rotation = rotationTo(Vec3(future.x, future.y + eyeHeight, future.z), hitVec)
                        ticksToPlace = ticksToReach(currentRotation, rotation, rotationSpeed)
                        future = tableAt(table, ticksToPlace)

                        val futureFeetY = floor(future.y).toInt()

                        // 届时层高窗口：支撑块必须在脚下（脚上/更高一律放弃，继续往下找），也不能沉得太深
                        if (resultPos.y >= futureFeetY) continue
                        if (resultPos.y < futureFeetY - MAX_DROP_BELOW_FEET) continue

                        // 粗剔除：届时不允许新块格与玩家碰撞盒重叠（防窒息/挤出）
                        val futureBox = playerBox.offset(
                            future.x - player.posX, future.y - player.posY, future.z - player.posZ,
                        )
                        if (fullBlockBox(resultPos).intersectsWith(futureBox)) continue

                        // 视线必须从届时眼位真实命中该块该面
                        val ray = raytraceFace(Vec3(future.x, future.y + eyeHeight, future.z), rotation, reach) ?: continue
                        if (ray.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) continue
                        if (ray.blockPos != clickPos || ray.sideHit != side) continue

                        val horizontalDist = hypot(
                            resultPos.x + 0.5 - future.x,
                            resultPos.z + 0.5 - future.z,
                        )

                        if (strategy == "Vertical" && horizontalDist > 1.6) continue
                        if (horizontalDist > maxHorizontalDist) continue

                        val score = score(resultPos, futureFeetY, horizontalDist, side, strategy, future)
                        if (best == null || score > best.score) {
                            best = ClutchPlan(clickPos, side, hitVec, resultPos, rotation, score)
                        }
                    }
                }
            }
        }

        return best
    }

    /**
     * 计划每 tick 复核：用**剩余**旋转耗时（角差随旋转推进缩小）预测届时位置，
     * 任一项失效（届时路径太高 / 沉得太深 / 目标位被占 / 面不可见）都返回 false，
     * 由调用方立即放弃并重新规划。
     */
    fun isPlanViable(plan: ClutchPlan, currentRotation: Rotation, rotationSpeed: Float): Boolean {
        val player = mc.thePlayer ?: return false
        val world = mc.theWorld ?: return false
        val reach = mc.playerController?.blockReachDistance?.toDouble() ?: 4.5

        val ticksToPlace = ticksToReach(currentRotation, plan.rotation, rotationSpeed)
        val future = predictPos(player, ticksToPlace)
        val futureFeetY = floor(future.y).toInt()

        // 届时刻块已不在脚下（脚上/更高）或沉得太深：立即放弃重选
        if (plan.resultPos.y >= futureFeetY) return false
        if (plan.resultPos.y < futureFeetY - MAX_DROP_BELOW_FEET) return false

        // 目标位已被占据
        val rs = plan.resultPos.state
        if (rs != null && !world.isAirBlock(plan.resultPos) && !rs.block.isReplaceable(world, plan.resultPos)) return false

        // 届时不允许新块格与玩家碰撞盒重叠
        val futureBox = player.entityBoundingBox.offset(
            future.x - player.posX, future.y - player.posY, future.z - player.posZ,
        )
        if (fullBlockBox(plan.resultPos).intersectsWith(futureBox)) return false

        // 面必须届时可见（届时眼位 + 计划视线）
        val futureEyes = Vec3(future.x, future.y + player.getEyeHeight(), future.z)
        val ray = raytraceFace(futureEyes, plan.rotation, reach) ?: return false
        return ray.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK &&
                ray.blockPos == plan.clickPos && ray.sideHit == plan.side
    }

    /** 按给定旋转做视线 raytrace（放置前的最终验证）。 */
    fun raytraceWithRotation(rotation: Rotation, reach: Double): MovingObjectPosition? {
        val player = mc.thePlayer ?: return null
        return raytraceFace(player.eyes, rotation, reach)
    }

    /**
     * 从**当前眼位**重新对准点击点做 raytrace。
     * 计划视线是按「届时眼位」算的，玩家已经下落一段后仍用旧视线可能偏出目标；
     * 这里按实时眼位补一次瞄准，避免「看起来瞄准了却不放方块」。
     */
    fun raytraceAt(target: Vec3, reach: Double): MovingObjectPosition? {
        val player = mc.thePlayer ?: return null
        val eyes = player.eyes
        return raytraceFace(eyes, rotationTo(eyes, target), reach)
    }

    /** 两旋转的角差（度，hypot(yaw, pitch)）。 */
    fun rotationDiff(a: Rotation, b: Rotation): Float {
        val yawDiff = abs(MathHelper.wrapAngleTo180_float(a.yaw - b.yaw))
        val pitchDiff = abs(a.pitch - b.pitch)
        return hypot(yawDiff, pitchDiff)
    }

    /** 旋转耗时（tick）+ 1 tick 放置延迟。 */
    private fun ticksToReach(current: Rotation, target: Rotation, rotationSpeed: Float): Int =
        ceil(rotationDiff(current, target) / rotationSpeed.coerceAtLeast(1f)).toInt() + 1

    // ------------------------------------------------------------------
    // 轨迹预测
    // ------------------------------------------------------------------

    /**
     * 未来轨迹表：站地面上（走悬崖场景）用 [SimulatedPlayer] 精确模拟（含按键、碰撞、重力）；
     * 空中用抛物线近似（重力 0.08 / 阻尼 0.98、水平衰减 0.91）。
     */
    private fun trajectoryTable(maxTicks: Int = MAX_LEAD_TICKS): List<TrajPoint> {
        val player = mc.thePlayer ?: return emptyList()

        if (player.onGround && player.fallDistance == 0f) {
            val sim = SimulatedPlayer.fromClientPlayer(RotationUtils.modifiedInput)
            val points = ArrayList<TrajPoint>(maxTicks)
            for (i in 0 until maxTicks) {
                sim.tick()
                points.add(TrajPoint(sim.posX, sim.posY, sim.posZ, sim.motionX, sim.motionY, sim.motionZ))
            }
            return points
        }

        val points = ArrayList<TrajPoint>(maxTicks)
        var x = player.posX
        var y = player.posY
        var z = player.posZ
        var mx = player.motionX
        var my = player.motionY
        var mz = player.motionZ
        for (i in 0 until maxTicks) {
            my = (my - 0.08) * 0.98
            mx *= 0.91
            mz *= 0.91
            x += mx
            y += my
            z += mz
            points.add(TrajPoint(x, y, z, mx, my, mz))
        }
        return points
    }

    private fun tableAt(table: List<TrajPoint>, ticks: Int): TrajPoint {
        val player = mc.thePlayer ?: return TrajPoint(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        return table.getOrElse(ticks - 1) { table.lastOrNull() }
            ?: TrajPoint(player.posX, player.posY, player.posZ, player.motionX, player.motionY, player.motionZ)
    }

    /** 单点预测：未来 [ticks] tick 后的玩家位置与动量。 */
    private fun predictPos(player: Entity, ticks: Int): TrajPoint {
        val clamped = ticks.coerceIn(1, MAX_LEAD_TICKS)
        return tableAt(trajectoryTable(clamped), clamped)
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private fun raytraceFace(eyes: Vec3, rotation: Rotation, reach: Double): MovingObjectPosition? {
        val world = mc.theWorld ?: return null
        val dir = getVectorForRotation(rotation)
        val end = eyes + (dir * reach)
        return world.rayTraceBlocks(eyes, end, false, true, false)
    }

    /** 候选面全集为 6 面（面向眼位的主轴面在评分里自然占优，不做前置裁剪）。 */
    private fun candidateSides(@Suppress("UNUSED_PARAMETER") pos: BlockPos): List<EnumFacing> =
        listOf(EnumFacing.EAST, EnumFacing.WEST, EnumFacing.SOUTH, EnumFacing.NORTH, EnumFacing.UP, EnumFacing.DOWN)

    private fun score(
        resultPos: BlockPos,
        futureFeetY: Int,
        horizontalDist: Double,
        side: EnumFacing,
        strategy: String,
        future: TrajPoint,
    ): Double {
        var score = -2.0 * horizontalDist

        // 高度偏好：脚下一层最好（站上去刚好），越深越差
        score += when (futureFeetY - resultPos.y) {
            1 -> 6.0
            2 -> 4.5
            3 -> 2.5
            else -> 0.5
        }

        // 届时轨迹对齐：从放置时刻起，轨迹 XZ 列经过 resultPos → 大加分（能接住）
        if (futureTrackAligns(future, resultPos)) score += 10.0

        // 横向策略：沿届时水平动量方向的落点加分（顺势漂过去）
        if (strategy == "Horizontal") {
            val velLen = hypot(future.mx, future.mz)
            val rx = resultPos.x + 0.5 - future.x
            val rz = resultPos.z + 0.5 - future.z
            val distLen = hypot(rx, rz)
            if (velLen > 0.01 && distLen > 0.01) {
                score += 3.0 * ((rx * future.mx + rz * future.mz) / (distLen * velLen))
            }
        }

        // 顶面放置物理上最稳
        if (side == EnumFacing.UP) score += 2.0

        return score
    }

    /** 从放置生效时刻起，抛物线外推（水平衰减 0.91）：轨迹是否会经过 resultPos 所在列。 */
    private fun futureTrackAligns(future: TrajPoint, resultPos: BlockPos): Boolean {
        var vx = future.mx
        var vz = future.mz
        var fx = future.x
        var fz = future.z

        for (t in 1..10) {
            fx += vx
            fz += vz
            vx *= 0.91
            vz *= 0.91

            if (hypot(fx - (resultPos.x + 0.5), fz - (resultPos.z + 0.5)) <= 1.0) return true
        }
        return false
    }

    private fun fullBlockBox(pos: BlockPos): AxisAlignedBB =
        AxisAlignedBB(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(), (pos.x + 1).toDouble(), (pos.y + 1).toDouble(), (pos.z + 1).toDouble())

    /** 从眼位看向目标点的视线角（MC yaw/pitch 约定）。 */
    private fun rotationTo(eyes: Vec3, target: Vec3): Rotation {
        val dx = target.xCoord - eyes.xCoord
        val dy = target.yCoord - eyes.yCoord
        val dz = target.zCoord - eyes.zCoord
        val h = sqrt(dx * dx + dz * dz)

        val yaw = MathHelper.wrapAngleTo180_float(Math.toDegrees(atan2(-dx, dz)).toFloat())
        val pitch = -Math.toDegrees(atan2(dy, h)).toFloat()

        return Rotation(yaw, pitch)
    }
}
