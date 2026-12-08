/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.render

import net.airplus.event.Render2DEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.features.module.modules.client.Client
import net.airplus.utils.render.RainOverlay

/**
 * 屏幕雨滴特效：启用后像 Client 模块 Rain 模糊模式那样在屏幕上显示雨滴。
 * 默认只叠加雨滴/水痕本身、背景保持清晰；开启 [screenBlur] 后整屏改用
 * 预模糊背景（对标 Client 模块 BlurMode = Rain 的雨窗玻璃）。
 */
object RainDrops : Module("RainDrops", Category.RENDER) {

    private val mist by float("Mist", 0.45f, 0f..1f)
    private val density by float("Density", 0.85f, 0.2f..2.5f)
    private val flowDelay by float("Flow Delay", 1.2f, 0f..5f, "s")
    private val amount by float("Amount", 0.75f, 0.1f..1.5f)
    private val speed by float("Speed", 1f, 0.2f..3f)
    private val dropScale by float("Drop Scale", 1.1f, 0.5f..2.5f)
    private val refraction by float("Refraction", 1.1f, 0f..2.5f)
    private val trails by float("Trails", 0.85f, 0f..1f)
    private val staticDrops by boolean("Static Drops", true)
    // 全屏模糊：背景改为预模糊纹理并整屏不透明输出（强度复用 Client 模块的 BlurStrength）
    private val screenBlur by boolean("Screen Blur", false)

    private var lastFrameKey = -1.0

    private fun params() = RainOverlay.Params(
        mist = mist,
        density = density,
        delay = flowDelay,
        amount = amount,
        speed = speed,
        scale = dropScale,
        refraction = refraction,
        trails = trails,
        staticDrops = staticDrops,
        blur = screenBlur,
        blurStrength = (Client.blurStrength / 25F).coerceIn(0.02F, 1F),
    )

    private fun renderFrame() {
        val timer = mc.timer
        val frameKey = timer.elapsedTicks + timer.elapsedPartialTicks.toDouble()
        if (frameKey == lastFrameKey) return
        lastFrameKey = frameKey
        RainOverlay.render(params(), frameKey)
    }

    // 模糊模式在 HudBlur 预拍快照之后、其余 HUD 元素之前绘制：模糊的是干净的世界画面，
    // HUD 仍叠加在雨窗玻璃之上可读（priority 比 HudBlur 的 MAX_VALUE 低一档）。
    private val onRenderBlur = handler<Render2DEvent>(priority = (Byte.MAX_VALUE - 1).toByte()) {
        if (screenBlur) renderFrame()
    }

    // 非模糊模式：priority = Byte.MIN_VALUE，叠加在所有 HUD 之上，作为镜头雨滴效果
    private val onRenderOverlay = handler<Render2DEvent>(priority = Byte.MIN_VALUE) {
        if (!screenBlur) renderFrame()
    }

    override fun onEnable() {
        lastFrameKey = -1.0
        RainOverlay.reset()
    }

    override fun onDisable() {
        lastFrameKey = -1.0
        RainOverlay.reset()
    }
}
