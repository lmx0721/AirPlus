/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.render

import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.utils.render.LidarRenderer
import java.awt.Color

/**
 * 世界空间扫描点云（移植自 Oranger01/MCshaders 的 MCshaders-Lidar）。
 *
 * 两种模式：
 *  - Scan（扫描模式）：扫描线扫过之后，表面点固定在世界坐标上、跟着视角一起转；
 *    扫描时被遮挡/背面的表面不出点。每轮扫描结束后保持一段时间再淡出，随后自动开始下一轮。
 *  - Camera（镜头模式）：每帧用当前镜头深度实时生成点云，点跟随视角移动，无扫描线与淡出。
 *
 * 实现在 LidarRenderer：世界渲染完成后、手部/ESP/HUD 之前做一次全屏 pass。世界画面
 * （方块、实体、天空）会被整屏涂黑，只叠加点云；ESP、手部、HUD 保持清晰。
 */
object Lidar : Module("Lidar", Category.RENDER) {

    /**
     * Scan = 扫描模式：扫描线扫过后点固定在世界坐标上，按周期淡出重扫；
     * Camera = 镜头模式：每帧用当前镜头深度实时生成点云，跟随视角移动、无扫描线与淡出。
     */
    private val mode by choices("Mode", arrayOf("Scan", "Camera"), "Scan")

    /** 扫描间隔：两轮扫描之间的周期（秒）。 */
    private val interval by float("Interval", 6f, 1f..30f, "s") { mode == "Scan" }

    /** 扫描线从屏幕顶部扫到底部所需时间（秒）。 */
    private val sweepDuration by float("Scan Duration", 1f, 0.2f..5f, "s") { mode == "Scan" }

    /** 最大扫描深度：超出该距离的表面不参与扫描（格）。 */
    private val maxDepth by float("Max Depth", 40f, 4f..96f, "m")

    /** 世界格子大小：点云按该尺寸的世界网格对齐（格）。 */
    private val cellSize by float("Cell Size", 0.5f, 0.05f..2f, "m")

    /** 点的屏幕半径（像素）。 */
    private val pointRadius by float("Point Radius", 2.5f, 0.5f..8f, "px")

    /** 扫描线强度。 */
    private val lineStrength by float("Line Strength", 0.45f, 0f..1f, null) { mode == "Scan" }

    /** 淡出起点，占整个扫描周期的比例（0.83 ≈ 6 秒周期的第 5 秒）。 */
    private val fadeStart by float("Fade Start", 0.83f, 0f..1f, null) { mode == "Scan" }

    /** 淡出时长（秒）。 */
    private val fadeDuration by float("Fade Duration", 1f, 0.1f..5f, "s") { mode == "Scan" }

    /** 扫描时深度比较的遮挡容差（格）：越大越容易保留被遮挡的面。 */
    private val occlusionTolerance by float("Occlusion Tolerance", 0.5f, 0f..3f, "m") { mode == "Scan" }

    /** 远距离深度淡出起点，占最大深度的比例。 */
    private val depthFadeStart by float("Depth Fade", 0.8f, 0.1f..1f)

    /** 点亮度。 */
    private val pointAlpha by float("Point Alpha", 1f, 0f..1f)

    /** Original = 保留原图颜色；Palette = 量化成橙/蓝/绿。 */
    private val colorMode by choices("Color Mode", arrayOf("Original", "Palette"), "Palette")

    /** 扫描线颜色，也是量化未命中时的默认点色。 */
    private val lineColor by color("Scan Color", Color(255, 255, 255))

    private val lavaColor by color("Lava Color", Color(255, 179, 64)) { colorMode == "Palette" }
    private val waterColor by color("Water Color", Color(51, 128, 255)) { colorMode == "Palette" }
    private val greenColor by color("Green Color", Color(77, 217, 89)) { colorMode == "Palette" }
    private val hueTolerance by float("Hue Tolerance", 0.03f, 0f..0.2f, null) { colorMode == "Palette" }
    private val minSaturation by float("Min Saturation", 0.2f, 0f..1f, null) { colorMode == "Palette" }

    private val config = LidarRenderer.Config()

    override val tag: String?
        get() = if (mode == "Camera") "Live" else "${interval.toInt()}s"

    /** 由 MixinEntityRenderer 在世界渲染完成后调用。 */
    fun render() {
        val c = config
        c.mode = if (mode == "Camera") 1 else 0
        c.cycle = interval
        c.sweep = sweepDuration
        c.maxDepth = maxDepth
        c.cellSize = cellSize
        c.pointRadius = pointRadius
        c.lineStrength = lineStrength
        c.fadeStart = fadeStart
        c.fadeDuration = fadeDuration
        c.occlusionTolerance = occlusionTolerance
        c.depthFadeStart = depthFadeStart
        c.pointAlpha = pointAlpha
        c.palette = colorMode == "Palette"
        c.lineColor = lineColor.rgb and 0xFFFFFF
        c.lavaColor = lavaColor.rgb and 0xFFFFFF
        c.waterColor = waterColor.rgb and 0xFFFFFF
        c.greenColor = greenColor.rgb and 0xFFFFFF
        c.hueTolerance = hueTolerance
        c.minSaturation = minSaturation
        LidarRenderer.apply(c)
    }

    override fun onEnable() {
        LidarRenderer.reset()
    }

    override fun onDisable() {
        LidarRenderer.release()
    }
}
