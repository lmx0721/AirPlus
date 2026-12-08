/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

import net.airplus.event.Listenable
import net.airplus.utils.client.ClientUtils
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.timing.TimerUtils
import net.minecraft.client.entity.EntityPlayerSP

/**
 * Vape ScaffoldEdgeSneakHelper 忠实移植。
 * 与 Vape 一致：该助手不自行注册事件，由 GodBridge/TellyBridge 在激活阶段手动调用
 * onPreEntityUpdate / onPostTick（Vape 中 SubModule 未被选中时事件不会派发）。
 */
class ScaffoldEdgeSneakHelper : Listenable, MinecraftInstance {

    private val sneakTimer = TimerUtils()
    private var sneakDelayMs = 0L
    private var sneakKeyWasDown = false
    private var lastSneakState = false

    private val sneakKey get() = mc.gameSettings.keyBindSneak

    fun onEnable() {
        sneakTimer.reset()
        sneakDelayMs = LegitScaffold.sneakDelay.random().toLong()
    }

    fun onPreEntityUpdate() {
        if (mc.currentScreen != null) {
            return
        }
        if (!LegitScaffold.canActivate()) {
            return
        }
        val player = mc.thePlayer ?: return
        if (!player.isEntityAlive) {
            ScaffoldControlClaims.rotation.release(LegitScaffold)
            return
        }
        if (LegitScaffold.isPitchCheckEnabled() && player.rotationPitch < LegitScaffold.getPitchThreshold()) {
            ScaffoldControlClaims.rotation.release(LegitScaffold)
            return
        }
        sneakKeyWasDown = sneakKey.isKeyDown
        var shouldSneak = false
        var forwardInput = 0f
        // Vape 原文：gameSettings.s()（后退键）→ forwardInput += -1；
        // gameSettings.Y()（前进键）→ forwardInput += +1。语义等同 moveForward。
        val backwardKey = mc.gameSettings.keyBindBack
        val forwardKey = mc.gameSettings.keyBindForward
        if (ScaffoldMovement.isPhysicalKeyDown(backwardKey)) {
            forwardInput += -1f
        }
        if (ScaffoldMovement.isPhysicalKeyDown(forwardKey)) {
            forwardInput += 1f
        }
        val notMovingForward = forwardInput <= 0f
        if (notMovingForward && player.onGround) {
            val boundingBox = player.entityBoundingBox
            val checkBox = boundingBox.expand(-0.2, 0.0, -0.2)
                .offset(player.motionX, -1.0, player.motionZ)
            val collisionCount = mc.theWorld.getCollidingBoundingBoxes(player, checkBox).size
            if (collisionCount == 0) {
                shouldSneak = true
                val wasOwned = ScaffoldControlClaims.rotation.isOwnedBy(LegitScaffold)
                ScaffoldControlClaims.rotation.acquire(LegitScaffold)
                if (!wasOwned) {
                    ClientUtils.LOGGER.info(
                        "[TellyBridge][EdgeSneak] acquire claim (edge, sneakTimer=${sneakTimer.getTime()}ms)",
                    )
                }
            }
        }
        if (ScaffoldControlClaims.rotation.isOwnedBy(LegitScaffold) &&
            (forwardInput > 0f || (!shouldSneak && sneakTimer.hasTimeElapsed(500L)))
        ) {
            ClientUtils.LOGGER.info(
                "[TellyBridge][EdgeSneak] release claim (forwardInput=$forwardInput, shouldSneak=$shouldSneak, sneakTimer=${sneakTimer.getTime()}ms)",
            )
            ScaffoldControlClaims.rotation.release(LegitScaffold)
        }
        var skipTimerReset = false
        if (!shouldSneak && !sneakTimer.hasTimeElapsed(sneakDelayMs) && sneakDelayMs > 30L) {
            shouldSneak = true
            skipTimerReset = true
        }
        if (shouldSneak && player.onGround) {
            if (!player.isSneaking) {
                sneakDelayMs = LegitScaffold.sneakDelay.random().toLong()
            }
            ScaffoldMovement.setPressedAndTick(sneakKey, true)
            if (!skipTimerReset) {
                sneakTimer.reset()
            }
        } else if (!sneakKeyWasDown) {
            ScaffoldMovement.setPressedAndTick(sneakKey, false)
        }
        if (shouldSneak != lastSneakState) {
            lastSneakState = shouldSneak
            ClientUtils.LOGGER.info(
                "[TellyBridge][EdgeSneak] sneak=$shouldSneak (onGround=${player.onGround}, claimOwned=${ScaffoldControlClaims.rotation.isOwnedBy(LegitScaffold)})",
            )
        }
    }

    fun onPostTick() {
        if (mc.currentScreen != null) {
            return
        }
        if (!LegitScaffold.canActivate()) {
            return
        }
        val player = mc.thePlayer ?: return
        if (!player.isEntityAlive) {
            return
        }
        if (LegitScaffold.isPitchCheckEnabled() && player.rotationPitch < LegitScaffold.getPitchThreshold()) {
            return
        }
        ScaffoldMovement.setPressedAndTick(sneakKey, sneakKeyWasDown)
    }
}
