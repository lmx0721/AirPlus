/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.render

import net.airplus.event.EventState
import net.airplus.event.PlayerTickEvent
import net.airplus.event.Render3DEvent
import net.airplus.event.WorldEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.utils.render.RavenProjectiles
import java.awt.Color

/**
 * 投掷物飞行特效（由 Projectiles 的 Raven 模式独立而来）：
 * 能量尾迹 / 弹体光晕 / 拖尾火花 / 落地冲击，渲染走 gemini_* 着色器。
 */
object ProjectileFX : Module("ProjectileFX", Category.RENDER, gameDetecting = false) {

    private val fxColor by color("Color", Color(124, 77, 255))
    private val ribbon by boolean("Energy Ribbon", true)
    private val halo by boolean("Projectile Halo", true)
    private val sparks by boolean("Trail Sparks", true)
    private val burst by boolean("Impact Burst", true)
    private val width by float("Ribbon Width", 0.105f, 0.015f..0.5f, "m")
    private val lifetime by float("Trail Lifetime", 1.35f, 0.15f..6f, "s")
    private val detail by int("Trail Detail", 48, 8..160)
    private val haloSize by float("Halo Size", 0.34f, 0.08f..1.5f, "m")
    private val impactSize by float("Impact Size", 1.15f, 0.25f..4f, "m")
    private val range by float("Render Distance", 72f, 12f..192f, "m")
    private val arrows by boolean("Flight Arrows", true)
    private val pearls by boolean("Flight Pearls", true)
    private val thrown by boolean("Flight Throwables", true)
    private val potions by boolean("Flight Potions", true)
    private val fireballs by boolean("Flight Fireballs", true)
    private val hooks by boolean("Fishing Hooks", false)
    private val throughWalls by boolean("Pass Through Walls", false)

    private fun config() = RavenProjectiles.Config(
        color = fxColor.rgb and 0xFFFFFF,
        ribbon = ribbon,
        halo = halo,
        sparks = sparks,
        burst = burst,
        width = width.toDouble(),
        lifetime = lifetime.toDouble(),
        detail = detail,
        haloSize = haloSize.toDouble(),
        impactSize = impactSize.toDouble(),
        range = range.toDouble(),
        arrows = arrows,
        pearls = pearls,
        thrown = thrown,
        potions = potions,
        fireballs = fireballs,
        hooks = hooks,
        throughWalls = throughWalls,
    )

    private val onRender3D = handler<Render3DEvent> {
        RavenProjectiles.render(it.partialTicks, config())
    }

    // 逐 tick 采样投掷物飞行轨迹与落地状态
    private val onTick = handler<PlayerTickEvent> {
        if (it.state == EventState.PRE) {
            RavenProjectiles.tick(config())
        }
    }

    private val onWorld = handler<WorldEvent> {
        RavenProjectiles.reset()
    }

    override fun onDisable() {
        RavenProjectiles.reset()
    }
}
