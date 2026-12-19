/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.`fun`

import net.airplus.event.EventState
import net.airplus.event.MotionEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module

/**
 * AutoVL —— 在没有缺陷的反作弊上增加 VL。
 *
 * 启用后在 [time] 个 tick 内反复将发包的 Z 坐标加 2、再减 2（回到原坐标），
 * 制造前后瞬移的假位置包以触发反作弊违规计数。
 */
object AutoVL : Module("AutoVL", Category.FUN, gameDetecting = false) {

    private val time by int("Time", 20, 1..200, "tick")

    private var elapsedTicks = 0
    private var addOffset = true
    private var offset = 0.0

    override fun onEnable() {
        elapsedTicks = 0
        addOffset = true
        offset = 0.0
    }

    val onMotion = handler<MotionEvent> { event ->
        if (event.eventState != EventState.PRE) return@handler

        if (elapsedTicks >= time) {
            state = false
            return@handler
        }

        offset += if (addOffset) 2.0 else -2.0
        addOffset = !addOffset
        event.z += offset
        elapsedTicks++
    }
}
