/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

import net.airplus.event.EventState
import net.airplus.event.GameTickEvent
import net.airplus.event.Listenable
import net.airplus.event.PlayerTickEvent
import net.airplus.event.handler
import net.airplus.utils.client.ClientUtils
import net.airplus.utils.client.MinecraftInstance
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.client.settings.KeyBinding
import net.minecraft.entity.Entity
import org.lwjgl.input.Keyboard
import org.lwjgl.input.Mouse
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Vape MovementInputHelper / KeyBindingHelper 的 1.8.9 忠实移植。
 * KeyBinding 语义已用 javap 对照 minecraft-mapped.jar 验证：
 * - setKeyBindState(code, state)：写 pressed 字段；
 * - onTick(code)：对匹配按键 pressTime++；
 * - unpressKey()（private）：pressTime = 0 且 pressed = false。
 */
object ScaffoldMovement : Listenable, MinecraftInstance {

    /**
     * Vape ClientSettings.isPhysicalKeyDown：键盘键位读 Keyboard，
     * 鼠标键位（1.8.9 中为负 keycode，-99=右键 -100=左键 -98=中键）读 Mouse。
     */
    fun isPhysicalKeyDown(key: KeyBinding): Boolean {
        val code = key.keyCode
        return when {
            code > 0 -> Keyboard.isKeyDown(code)
            code < 0 -> code > -100 && Mouse.isButtonDown(100 + code)
            else -> false
        }
    }

    fun setPressedAndTick(key: KeyBinding, pressed: Boolean) {
        KeyBinding.setKeyBindState(key.keyCode, pressed)
        KeyBinding.onTick(key.keyCode)
    }

    fun setKeyPressed(key: KeyBinding, pressed: Boolean) {
        if (pressed) {
            KeyBinding.setKeyBindState(key.keyCode, true)
            KeyBinding.onTick(key.keyCode)
        } else {
            // vanilla unpressKey 语义
            key.pressTime = 0
            key.pressed = false
        }
    }

    fun synchronizeKeyState(key: KeyBinding, pressed: Boolean) {
        if (pressed) {
            if (!key.isKeyDown) {
                setKeyPressed(key, true)
            }
        } else if (key.isKeyDown || key.pressTime > 0) {
            setKeyPressed(key, false)
        }
    }

    fun releaseMovementKeys() {
        val settings = mc.gameSettings
        setKeyPressed(settings.keyBindLeft, false)
        setKeyPressed(settings.keyBindRight, false)
        setKeyPressed(settings.keyBindForward, false)
        setKeyPressed(settings.keyBindBack, false)
    }

    fun releaseAllInput(includeSprint: Boolean = true) {
        val settings = mc.gameSettings
        setKeyPressed(settings.keyBindLeft, false)
        setKeyPressed(settings.keyBindRight, false)
        setKeyPressed(settings.keyBindForward, false)
        setKeyPressed(settings.keyBindBack, false)
        if (includeSprint) {
            setKeyPressed(settings.keyBindSprint, false)
        }
        setKeyPressed(settings.keyBindSneak, false)
        setKeyPressed(settings.keyBindJump, false)
    }

    fun restorePhysicalInput(includeSprint: Boolean = true) {
        val settings = mc.gameSettings
        setKeyPressed(settings.keyBindLeft, isPhysicalKeyDown(settings.keyBindLeft))
        setKeyPressed(settings.keyBindRight, isPhysicalKeyDown(settings.keyBindRight))
        setKeyPressed(settings.keyBindForward, isPhysicalKeyDown(settings.keyBindForward))
        setKeyPressed(settings.keyBindBack, isPhysicalKeyDown(settings.keyBindBack))
        if (includeSprint) {
            setKeyPressed(settings.keyBindSprint, isPhysicalKeyDown(settings.keyBindSprint))
        }
        setKeyPressed(settings.keyBindSneak, isPhysicalKeyDown(settings.keyBindSneak))
        setKeyPressed(settings.keyBindJump, isPhysicalKeyDown(settings.keyBindJump))
    }

    fun getMovementStep(entity: Entity, keyBinding: KeyBinding): Double {
        var step = 0.2
        if (entity.isSneaking && entity.onGround) {
            step = 0.06
        } else if (entity.isSprinting && keyBinding === mc.gameSettings.keyBindForward) {
            step = 0.3
        }
        if (!entity.onGround) {
            step *= 0.02
        }
        return step
    }

    fun calculateMovementVector(player: EntityPlayerSP, heading: Double, keyBinding: KeyBinding): DoubleArray {
        val step = getMovementStep(player, keyBinding)
        val radians = Math.toRadians(heading)
        return doubleArrayOf(step * -Math.sin(radians), step * Math.cos(radians))
    }

    fun distanceToTargetAfterMove(
        entity: Entity, currentPosition: DoubleArray,
        movementDelta: DoubleArray, targetOffsetX: Double, targetOffsetZ: Double,
    ): Double {
        val targetX = entity.posX + targetOffsetX
        val targetZ = entity.posZ + targetOffsetZ
        val candidateX = currentPosition[0] + movementDelta[0]
        val candidateZ = currentPosition[1] + movementDelta[1]
        val dx = targetX - candidateX
        val dz = targetZ - candidateZ
        return sqrt(dx * dx + dz * dz)
    }

    private fun hasSupportingCollision(player: EntityPlayerSP, projectedPosition: DoubleArray): Boolean {
        val originalX = player.posX
        val originalZ = player.posZ
        player.posX = projectedPosition[0]
        player.posZ = projectedPosition[1]
        val bounds = player.entityBoundingBox
        val supportBounds = bounds.expand(-0.15, 0.0, -0.15)
            .offset(player.motionX, -1.0, player.motionZ)
        val supported = mc.theWorld.getCollidingBoundingBoxes(player, supportBounds).isNotEmpty()
        player.posX = originalX
        player.posZ = originalZ
        return supported
    }

    fun applyMovementToward(
        targetOffsetX: Double, targetOffsetZ: Double,
        excludedKeys: List<KeyBinding>, requireSupportedMovement: Boolean,
    ) {
        val player = mc.thePlayer ?: return
        var movementYaw = player.rotationYaw % 360f
        if (movementYaw < 0f) movementYaw += 360f
        val candidateHeadings = mutableListOf(
            movementYaw.toDouble(), (movementYaw + 90.0) % 360.0,
            (movementYaw + 180.0) % 360.0, (movementYaw + 270.0) % 360.0,
        )
        val candidateKeys = mutableListOf(
            mc.gameSettings.keyBindForward,
            mc.gameSettings.keyBindRight,
            mc.gameSettings.keyBindBack,
            mc.gameSettings.keyBindLeft,
        )
        val selectedKeys = ArrayList<Boolean>()
        for (excludedKey in excludedKeys) {
            val index = candidateKeys.indexOf(excludedKey)
            if (index >= 0) {
                candidateHeadings.removeAt(index)
                candidateKeys.removeAt(index)
            }
        }

        var projectedPosition = doubleArrayOf(player.posX + player.motionX, player.posZ + player.motionZ)
        var bestDistance = distanceToTargetAfterMove(
            player, projectedPosition, doubleArrayOf(0.0, 0.0), targetOffsetX, targetOffsetZ,
        )
        for (index in candidateHeadings.indices) {
            val movementDelta = calculateMovementVector(player, candidateHeadings[index], candidateKeys[index])
            val candidateDistance = distanceToTargetAfterMove(
                player, projectedPosition, movementDelta, targetOffsetX, targetOffsetZ,
            )
            if (candidateDistance < bestDistance) {
                selectedKeys.add(true)
                projectedPosition = doubleArrayOf(
                    projectedPosition[0] + movementDelta[0],
                    projectedPosition[1] + movementDelta[1],
                )
                bestDistance = candidateDistance
            } else {
                selectedKeys.add(false)
            }
        }

        if (requireSupportedMovement && !hasSupportingCollision(player, projectedPosition)) {
            for (index in selectedKeys.indices) {
                selectedKeys[index] = false
            }
        }

        for (index in selectedKeys.indices) {
            val key = candidateKeys[index]
            val shouldPress = selectedKeys[index]
            if (shouldPress && !key.isKeyDown) {
                setKeyPressed(key, true)
            } else if (!shouldPress && key.isKeyDown) {
                setKeyPressed(key, false)
            }
        }
    }
}

/**
 * Vape PlayerMovementTask + TargetPositionMovementTask 忠实移植。
 */
abstract class PlayerMovementTask : MinecraftInstance {
    var remainingX = 0.0
    var remainingZ = 0.0
    private var targetReached = false
    private var completed = false
    @JvmField protected var restoreInputOnCompletion = true
    @JvmField protected var completionTolerance = 0.2
    @JvmField protected var waitForGroundAfterArrival = false
    private val excludedKeys = ArrayList<KeyBinding>()
    @JvmField protected var sneakNearTarget = false
    @JvmField protected var requireSupportedMovement = false
    @JvmField protected var ignoreX = false
    @JvmField protected var ignoreZ = false

    fun setRestoreInputOnCompletion(restoreInput: Boolean) {
        restoreInputOnCompletion = restoreInput
    }

    fun setWaitForGroundAfterArrival(waitForGround: Boolean) {
        waitForGroundAfterArrival = waitForGround
    }

    fun setCompletionTolerance(tolerance: Double) {
        completionTolerance = tolerance
    }

    fun setSneakNearTarget(sneakNearTarget: Boolean) {
        this.sneakNearTarget = sneakNearTarget
    }

    fun setRequireSupportedMovement(requireSupportedMovement: Boolean) {
        this.requireSupportedMovement = requireSupportedMovement
    }

    fun setIgnoreX(ignoreX: Boolean) {
        this.ignoreX = ignoreX
    }

    fun setIgnoreZ(ignoreZ: Boolean) {
        this.ignoreZ = ignoreZ
    }

    fun shouldRestoreInputOnCompletion(): Boolean = restoreInputOnCompletion

    fun isCompleted(): Boolean = completed

    fun setCompleted(completed: Boolean) {
        this.completed = completed
    }

    fun updateCompletion() {
        if (mc.currentScreen != null) {
            return
        }
        val player = mc.thePlayer ?: return
        val reachedTarget = hasReachedTarget()
        if (reachedTarget) {
            if (!targetReached) {
                targetReached = true
            }
            setCompleted(true)
            return
        }
        if (targetReached && (!waitForGroundAfterArrival || player.onGround)) {
            setCompleted(true)
        }
    }

    fun applyMovementInput() {
        if (mc.thePlayer == null || mc.theWorld == null) {
            return
        }
        if (remainingX != 0.0 || remainingZ != 0.0) {
            val sneakKey = mc.gameSettings.keyBindSneak
            if (sneakNearTarget && abs(remainingX) < 2.0 && abs(remainingZ) < 2.0) {
                ScaffoldMovement.setKeyPressed(sneakKey, true)
            } else {
                ScaffoldMovement.setKeyPressed(sneakKey, ScaffoldMovement.isPhysicalKeyDown(sneakKey))
            }
            ScaffoldMovement.applyMovementToward(
                remainingX, remainingZ, excludedKeys, requireSupportedMovement,
            )
        }
    }

    abstract fun hasReachedTarget(): Boolean
}

class TargetPositionMovementTask(
    var targetX: Double,
    var targetZ: Double,
) : PlayerMovementTask() {

    override fun hasReachedTarget(): Boolean {
        val player = mc.thePlayer ?: return true
        remainingX = if (ignoreX) 0.0 else targetX - player.posX
        remainingZ = if (ignoreZ) 0.0 else targetZ - player.posZ
        if (sneakNearTarget) {
            return abs(remainingX) <= 0.1 && abs(remainingZ) <= 0.1
        }
        return abs(remainingX) <= completionTolerance && abs(remainingZ) <= completionTolerance
    }
}

/**
 * Vape PlayerMovementTaskManager 忠实移植：
 * PlayerTickEvent(PRE) 完成度检查（≈ EventPreLocalPlayerTick HIGH，Vape 中 HIGH 晚于
 * NORMAL 执行；AirPlus 数值越小越晚执行，故取 Byte.MIN_VALUE），
 * GameTickEvent 施加移动输入（≈ EventPreTick）。
 */
object ScaffoldMovementTasks : Listenable, MinecraftInstance {

    var activeTask: PlayerMovementTask? = null
        private set

    fun submit(task: PlayerMovementTask) {
        ClientUtils.LOGGER.info("[ScaffoldMovementTasks] submit ${task.javaClass.simpleName}")
        activeTask = task
    }

    fun cancel(task: PlayerMovementTask) {
        val active = activeTask
        if (active != null && active === task) {
            active.setCompleted(true)
        }
    }

    init {
        handler<PlayerTickEvent>(priority = Byte.MIN_VALUE) { event ->
            if (event.state != EventState.PRE) {
                return@handler
            }
            val task = activeTask ?: return@handler
            task.updateCompletion()
            if (task.isCompleted()) {
                ClientUtils.LOGGER.info(
                    "[ScaffoldMovementTasks] task completed (${task.javaClass.simpleName}) remaining=(${task.remainingX}, ${task.remainingZ})",
                )
                if (task.shouldRestoreInputOnCompletion()) {
                    ScaffoldMovement.restorePhysicalInput()
                } else {
                    ScaffoldMovement.releaseMovementKeys()
                }
                activeTask = null
            }
        }
        handler<GameTickEvent> {
            val task = activeTask
            if (task != null && mc.thePlayer != null) {
                try {
                    task.applyMovementInput()
                } catch (_: NullPointerException) {
                }
            }
        }
    }
}
