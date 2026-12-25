/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.player.nofallmodes.other

import net.airplus.event.EventState
import net.airplus.event.MotionEvent
import net.airplus.event.MovementInputEvent
import net.airplus.features.module.modules.player.NoFall
import net.airplus.features.module.modules.player.nofallmodes.NoFallMode

object Jump : NoFallMode("jump") {
    private var falling = false
    private var jump = false

    override fun onEnable() {
        falling = false
        jump = false
    }

    override fun onDisable() {
        falling = false
        jump = false
    }

    override fun onTick() {
        val player = mc.thePlayer ?: return
        if (player.fallDistance > NoFall.jumpDistance) {
            falling = true
            jump = false
        } else {
            falling = false
        }
    }

    override fun onMotion(event: MotionEvent) {
        val player = mc.thePlayer ?: return
        if (event.eventState == EventState.PRE && falling && player.onGround) {
            event.y += 1.0
            jump = true
        }
    }

    override fun onMovementInput(event: MovementInputEvent) {
        if (mc.thePlayer != null && jump) {
            event.originalInput.jump = true
            jump = false
        }
    }
}
