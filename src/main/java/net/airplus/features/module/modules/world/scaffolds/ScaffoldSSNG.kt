package net.airplus.features.module.modules.world.scaffolds

import net.airplus.config.Configurable
import net.airplus.event.*
import net.airplus.file.FileManager.saveConfig
import net.airplus.file.FileManager.valuesConfig
import net.airplus.ui.client.hud.HUD.addNotification
import net.airplus.ui.client.hud.element.elements.Notification
import net.airplus.utils.block.toVec
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.client.PacketUtils
import net.airplus.utils.client.chat
import net.airplus.utils.extensions.*
import net.airplus.utils.movement.MovementUtils
import net.airplus.utils.rotation.AlwaysRotationSettings
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.ssng.*
import net.airplus.via.ViaOffhandBridge
import net.minecraft.block.Block
import net.minecraft.block.BlockAir
import net.minecraft.block.state.IBlockState
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.item.Item
import net.minecraft.item.ItemBlock
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement
import net.minecraft.network.play.client.C0APacketAnimation
import net.minecraft.util.*
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.cos

object ScaffoldSSNG : Configurable("SSNG"), MinecraftInstance, Listenable {

    override fun handleEvents(): Boolean = Scaffold.handleEvents() && Scaffold.scaffoldStyle == "SSNG"

    private val resetValue = boolean("SSNG Reset", false).onChange { _, _ ->
        try {
            values.forEach { if (it.name != "SSNG Reset") it.resetValue() }
            // 恢复 SSNG 模式的旋转预设
            rotationOptions.strafeValue.changeValue(true)
            rotationOptions.strictValue.changeValue(false)
            rotationOptions.legitimizeValue.changeValue(false)
            rotationOptions.simulateShortStopValue.changeValue(false)
            rotationOptions.keepRotationValue.changeValue(true)
            rotationOptions.showServerRotationValue.changeValue(false)
            rotationOptions.exact = true
        } catch (any: Exception) {
            chat("§cFailed to reset SSNG settings: ${any.message}")
        } finally {
            addNotification(Notification("Scaffold", "Successfully reset SSNG settings"))
            saveConfig(valuesConfig)
        }
        return@onChange false
    }

    private val mode by choices("Mode", arrayOf("Telly", "Snap", "Normal"), "Telly")
    private val alwaysUpdateRot by boolean("Always Update Rotation", false)
    private val placeTick by int("PlaceTick", 1, 1..5) { mode == "Telly" }
    private val rotTick by int("RotationTick", 1, 1..5) { mode == "Telly" }
    private val spoofItem by boolean("Spoof Item", true)
    private val noSwing by boolean("No Swing", false)
    private val eagle by boolean("SSNG Eagle", false)
    private val snap by boolean("Snap", false)
    private val noUptelly by boolean("No Uptelly", true) { mode == "Telly" }
    private val godBridge by boolean("GodBridge", false) { mode == "Normal" }
    private val smoothed by boolean("Heypixel UpTelly", true) { mode == "Telly" }
    private val safeMode by boolean("Safe Mode", false) { (mode == "Telly") && smoothed }
    private val testOnGround by boolean("Test OnGround", false)
    private val fixRotation by boolean("Fix Rotation", true)
    private val randomSlow by boolean("SlowUpTelly", false) { mode == "Telly" }
    private val blockFly by boolean("Block Fly", false)
    private val abuseRotation by boolean("Abuse Rotation", true)
    private val blockSlotMode by choices("Block Slot Mode", arrayOf("Farthest", "Most Blocks"), "Farthest")
    private val jumpMode by choices("Jump Mode", arrayOf("Parkour", "Normal", "None"), "Normal") { mode == "Telly" }
    private val safeDistance by float("Clutch Safe Distance", 4.5f, 1.0f..5.0f)
    private val tellyEagleTick by int("EagleTick", 1, 1..5)
    private val keepEagleSneakTick by int("KeepEagleTick", 1, 1..5)
    private val dbgV by boolean("Debug", false)
    private val duplicateRotPlace by boolean("DuplicateRotPlace", true)
    private val interactItem by boolean("Interact Item Before Place", false)

    private val rotationOptions = AlwaysRotationSettings(this, namePrefix = "SSNG ").apply {
        strafeValue.changeValue(true)
        strictValue.changeValue(false)
        legitimizeValue.changeValue(false)
        simulateShortStopValue.changeValue(false)
        keepRotationValue.changeValue(true)
        showServerRotationValue.changeValue(false)
        exact = true
    }

    private var slot: SlotData? = null
    private var blockSlot: SlotData? = null
    private var startHotbarCount = 1
    private var canPlace = false
    private var blockData: SSNGBlockData? = null
    private var lastBlockData: SSNGBlockData? = null
    private var rotateCount = 0
    private var holdingInput = false
    private var posY = 0.0
    private var lastPlacePosition: BlockPos? = null
    val markPosition: BlockPos?
        get() = lastPlacePosition
    private var tellyJumpTicks = 0
    private var waitingForEagleSneak = false
    private var lastRotation: Rotation? = null
    private var rot: Rotation? = null
    private var boxExpand = 0.15
    var oldSlot = 0
    var placeCount = 0
    var ups = 0
    private var lastPitchDiff = 0.0
    private var lastPlacePitchDiff = 0.0
    private var previousServerPitch = 0f

    fun onEnable() {
        placeCount = 0
        ups = 0
        val player = mc.thePlayer
        if (player != null) {
            if (blockFly) {
                ServerPacketManagerBridge.reset(true)
            }

            boxExpand = SSNGRotationHelper.randomDouble(0.1, 0.2)
            lastRotation = Rotation(player.rotationYaw, player.rotationPitch)
            slot = SlotData(player.inventory.currentItem, SSNGHand.MAIN_HAND)
            oldSlot = player.inventory.currentItem
            blockSlot = null
            startHotbarCount = maxOf(1, getBlockCountHotbar())
            blockData = null
            canPlace = true
            lastPlacePosition = null
            tellyJumpTicks = 0
            waitingForEagleSneak = false
            rot = null
            holdingInput = false
            rotateCount = 0
            lastPitchDiff = 0.0
            lastPlacePitchDiff = 0.0
            previousServerPitch = RotationUtils.serverRotation.pitch
            SSNGClientRayTrace.updateEyePos()
        }
    }

    fun onDisable() {
        val player = mc.thePlayer
        if (player != null) {
            player.inventory.currentItem = slot?.slot ?: oldSlot
            player.inventory.currentItem = oldSlot
            mc.gameSettings.keyBindSneak.pressed = false
            SSNGMovementUtils.resetMove()
            SSNGMovementUtils.clearHoldingInput()
            if (blockFly) {
                ServerPacketManagerBridge.resetIfNeeded()
            }
        }
        RotationUtils.releaseRotation(rotationOptions)
        lastRotation = null
        rot = null
        lastPlacePosition = null
    }

    private val onHeldItem = handler<UpdateHeldItemEvent> { event ->
        if (spoofItem) {
            val player = mc.thePlayer ?: return@handler
            event.item = SSNGItemUtils.getStack(player, oldSlot)
        }
    }

    private val onMoveInput = handler<StrafeEvent> {
        if (blockSlot != null && !blockSlot!!.check()) {
            val player = mc.thePlayer ?: return@handler
            val requiredGroundTicks = if (smoothed && safeMode && !testOnGround) 1 else 0
            if (MovementUtils.groundTicks > requiredGroundTicks
                && !mc.gameSettings.keyBindJump.isKeyDown
                && SSNGMovementUtils.isMoving()
                && mode == "Telly"
            ) {
                when (jumpMode) {
                    "Normal" -> {
                        player.jump()
                        spoofJumpInput()
                    }
                    "Parkour" -> {
                        val yaw = Math.toRadians(player.rotationYaw.toDouble())
                        val forwardX = -sin(yaw)
                        val forwardZ = cos(yaw)
                        val frontPos1 = BlockPos(
                            (player.posX + forwardX).toInt(),
                            (player.posY - 0.1).toInt(),
                            (player.posZ + forwardZ).toInt()
                        )
                        val frontPos2 = BlockPos(
                            (player.posX + forwardX * 2.0).toInt(),
                            (player.posY - 0.1).toInt(),
                            (player.posZ + forwardZ * 2.0).toInt()
                        )
                        if (mc.theWorld.getBlockState(frontPos1).block is BlockAir
                            || mc.theWorld.getBlockState(frontPos2).block is BlockAir
                        ) {
                            player.jump()
                            spoofJumpInput()
                        }
                    }
                }

                if (eagle && mode == "Telly") {
                    waitingForEagleSneak = true
                    tellyJumpTicks = 0
                }
            }
        }
    }

    private fun spoofJumpInput() {
        val player = mc.thePlayer ?: return
        player.movementInput.jump = true
    }

    private fun accepted(priority: Int): Boolean {
        val current = RotationUtils.activeSettings
        return current == null || current === rotationOptions || !current.prioritizeRequest
    }

    private fun getBRot(forceRotation: Boolean): Rotation {
        var rotation = if (blockData != null) {
            SSNGRotationHelper.getClosestToBlockFace(
                blockData!!.pos, blockData!!.facing,
                SSNGRotationHelper.getServerRotation().yaw, SSNGRotationHelper.getServerRotation().pitch
            )
        } else null

        if (rotation == null) {
            val server = SSNGRotationHelper.getServerRotation()
            val player = mc.thePlayer
            rotation = if (SSNGRotationHelper.normalizeYawDiff(player.rotationYaw + 100f, server.yaw)
                < SSNGRotationHelper.normalizeYawDiff(player.rotationYaw - 100f, server.yaw)
            ) {
                Rotation(player.rotationYaw + 100f, server.pitch)
            } else {
                Rotation(player.rotationYaw - 100f, server.pitch)
            }
        }

        if (holdingInput || SSNGMovementUtils.isMoveCancelled) {
            return if (blockData == null) rotation else SSNGRotationHelper.getClosestToBlockFace(
                blockData!!.pos, blockData!!.facing,
                SSNGRotationHelper.getServerRotation().yaw, SSNGRotationHelper.getServerRotation().pitch
            )
        }

        val server = SSNGRotationHelper.getServerRotation()
        val player = mc.thePlayer
        val diff = SSNGRotationHelper.yawDiffDirectly(rotation.yaw, server.yaw)

        if (mode == "Telly") {
            if (mc.gameSettings.keyBindJump.isKeyDown && noUptelly) {
                return rotation
            }

            if (mc.gameSettings.keyBindJump.isKeyDown && randomSlow) {
                ups++
                if (ups % 2 == 0) {
                    return rotation
                }
            }

            if (!smoothed || MovementUtils.airTicks >= rotTick && !safeMode) {
                if (snap && mc.gameSettings.keyBindJump.isKeyDown) {
                    if (lastBlockData == null || MovementUtils.airTicks < rotTick) {
                        return Rotation(player.rotationYaw, 85.0f + Math.random().toFloat())
                    }
                } else if (MovementUtils.airTicks < rotTick) {
                    return Rotation(player.rotationYaw, 85.0f + Math.random().toFloat())
                }
            } else if (MovementUtils.groundTicks > 0) {
                if (!safeMode || testOnGround && !mc.gameSettings.keyBindJump.isKeyDown) {
                    return Rotation(player.rotationYaw, 75.5f)
                }

                when (MovementUtils.groundTicks) {
                    1 -> {
                        if (!forceRotation) {
                            rotation.yaw = server.yaw + SSNGRotationHelper.smooth(diff.toFloat(), (diff / 2.0).toFloat())
                            rotation.pitch = 75.5f
                        } else if (blockData != null) {
                            rotation = SSNGRotationHelper.getClosestToBlockFace(
                                blockData!!.pos, blockData!!.facing,
                                player.rotationYaw, server.pitch
                            )
                        }
                    }
                    2 -> return Rotation(player.rotationYaw, 75.5f)
                }
            } else {
                var smooth = when (MovementUtils.airTicks) {
                    1 -> 80.0f
                    else -> 50.0f
                }
                smooth -= SSNGRotationHelper.randomFloat(0.001f, 0.005f)
                rotation.yaw = server.yaw + SSNGRotationHelper.smooth(diff.toFloat(), smooth)
            }
        }

        val last = lastRotation
        return if (last != null
            && blockData != null
            && SSNGClientRayTrace.didHitBlockFace(
                player, last.yaw, last.pitch, blockData!!.pos, blockData!!.facing, true
            )
        ) {
            last
        } else if (blockData != null
            && !alwaysUpdateRot
            && MovementUtils.airTicks >= rotTick
            && !SSNGClientRayTrace.didHitBlockFace(
                player, rotation.yaw, rotation.pitch, blockData!!.pos, blockData!!.facing, true
            )
            && MovementUtils.airTicks >= rotTick
        ) {
            if (last != null) {
                last.yaw = last.yaw + Math.random().toFloat()
                last
            } else {
                lastRotation = rotation
                rotation
            }
        } else {
            lastRotation = rotation
            rotation
        }
    }

    private val onRotation = handler<RotationUpdateEvent> {
        val player = mc.thePlayer ?: return@handler
        val world = mc.theWorld ?: return@handler

        val pitchNow = RotationUtils.serverRotation.pitch
        lastPitchDiff = abs(pitchNow - previousServerPitch).toDouble()
        previousServerPitch = pitchNow

        RotationUtils.currentRotation?.let { lastRotation = Rotation(it.yaw, it.pitch) }

        blockSlot = null
        val offStack = SSNGItemUtils.offHandStack(player)
        if (SSNGItemUtils.isFullBlock(offStack) && offStack != null && SSNGItemUtils.isValid(offStack.item)) {
            blockSlot = SlotData(45, SSNGHand.OFF_HAND)
        }

        val mainStack = SSNGItemUtils.mainHandStack(player)
        if (blockSlot == null && blockSlotMode != "Most Blocks"
            && SSNGItemUtils.isFullBlock(mainStack) && mainStack != null && SSNGItemUtils.isValid(mainStack.item)
        ) {
            blockSlot = SlotData(player.inventory.currentItem, SSNGHand.MAIN_HAND)
        }

        if (blockSlot == null) {
            val hotbarSlot = getHotbarBlockSlot()
            if (hotbarSlot != -1) {
                blockSlot = SlotData(hotbarSlot, SSNGHand.MAIN_HAND)
            }
        }

        val bs = blockSlot
        if (bs != null && !bs.check()) {
            if (accepted(5)) {
                if (player.onGround) {
                    posY = floor(player.posY - 1.0)
                }

                if (mc.gameSettings.keyBindJump.isKeyDown) {
                    posY = floor(player.posY) - 1.0
                }

                val possible = if (SSNGClientRayTrace.isIgnoredBlock(
                        world.getBlockState(
                            BlockPos(
                                floor(player.posX).toInt(),
                                floor(player.posY).toInt(),
                                floor(player.posZ).toInt()
                            )
                        )
                    )
                ) {
                    getBlockData(
                        BlockPos(
                            floor(player.posX).toInt(),
                            posY.toInt(),
                            floor(player.posZ).toInt()
                        )
                    )
                } else null

                if (possible != null) {
                    blockData = possible
                }

                lastBlockData = possible
                canPlace = when (mode) {
                    "Normal" -> true
                    "Snap" -> doesNotContainBlock(1)
                    else -> {
                        var place = MovementUtils.airTicks >= placeTick
                        if (safeMode && testOnGround && !place && mc.gameSettings.keyBindJump.isKeyDown) {
                            place = MovementUtils.groundTicks == 1
                        }
                        place
                    }
                }

                if (bs.hand == SSNGHand.MAIN_HAND) {
                    player.inventory.currentItem = bs.slot
                }

                val fallingPlayer = SSNGFallingPlayer(player)
                var reachable = true
                fallingPlayer.calculate(1)
                val nextEyePos = fallingPlayer.getEyePos()
                fallingPlayer.calculate(1)
                val placement = getBlockData(
                    BlockPos(
                        floor(player.posX).toInt(),
                        floor(player.posY).toInt() - 1,
                        floor(player.posZ).toInt()
                    )
                )
                var forceRotation = false
                if (placement != null) {
                    if (safeMode && testOnGround && MovementUtils.groundTicks == 1 && mc.gameSettings.keyBindJump.isKeyDown) {
                        forceRotation = true
                    }

                    val center = Vec3(placement.pos.x + 0.5, placement.pos.y + 0.5, placement.pos.z + 0.5)
                    val distance = nextEyePos.distanceTo(center)
                    if (distance >= safeDistance || placement.pos.y > fallingPlayer.getY()) {
                        canPlace = true
                        reachable = false
                        blockData = placement
                        lastBlockData = placement
                    }
                }

                blockData?.let { current ->
                    val box = AxisAlignedBB(
                        current.pos.x.toDouble(), current.pos.y - 1.0, current.pos.z.toDouble(),
                        current.pos.x + 1.0, current.pos.y + 1.0, current.pos.z + 1.0
                    )
                    if (current.pos.y > fallingPlayer.getY() && !boxHasPoint(box, player.posX, player.posY, player.posZ)) {
                        canPlace = true
                        reachable = false
                        posY = floor(player.posY) - 1.0
                        val newData = getBlockData(
                            BlockPos(
                                floor(player.posX).toInt(),
                                floor(posY).toInt(),
                                floor(player.posZ).toInt()
                            )
                        )
                        blockData = newData
                        lastBlockData = newData
                    }
                }

                if (!reachable && rotateCount < 8) {
                    if (dbgV && rotateCount == 1) {
                        chat("§bworking")
                    }
                    holdingInput = true
                    SSNGMovementUtils.cancelMove()
                    SSNGMovementUtils.requestInputHold()
                    rotateCount++
                } else {
                    holdingInput = false
                    rotateCount = 0
                    SSNGMovementUtils.resetMove()
                    SSNGMovementUtils.clearHoldingInput()
                }

                var newRot = getBRot(forceRotation)
                if (duplicateRotPlace) {
                    newRot.pitch -= SSNGRotationHelper.randomFloat(0.001f, 0.003f)
                    newRot.yaw -= SSNGRotationHelper.randomFloat(1.0E-4f, 3.0E-4f)
                    do {
                        newRot.pitch -= SSNGRotationHelper.randomFloat(0.001f, 0.003f)
                    } while (newRot.pitch > 90.0f)
                    if (newRot.pitch < -90.0f) {
                        newRot.pitch = -90.0f
                    }
                }

                if (blockData == null || !SSNGClientRayTrace.didHitBlockFace(
                        newRot, blockData!!.pos, blockData!!.facing, true
                    )
                ) {
                    holdingInput = false
                    rotateCount = 0
                    SSNGMovementUtils.resetMove()
                    SSNGMovementUtils.clearHoldingInput()
                }

                if (fixRotation) {
                    SSNGRotationHelper.fixedSensitivity(newRot)
                }

                rot = newRot
                RotationUtils.setTargetRotation(newRot, rotationOptions, 1)

                if (blockData != null) {
                    if (mc.playerController?.isSpectator == true) {
                        Scaffold.state = false
                    }

                    if (mode != "Telly") {
                        if (waitingForEagleSneak) {
                            tellyJumpTicks++
                            if (tellyJumpTicks == tellyEagleTick && !mc.gameSettings.keyBindSneak.isKeyDown) {
                                mc.gameSettings.keyBindSneak.pressed = true
                            }
                            if (tellyJumpTicks == tellyEagleTick + keepEagleSneakTick) {
                                mc.gameSettings.keyBindSneak.pressed = false
                                waitingForEagleSneak = false
                                tellyJumpTicks = 0
                            }
                        }
                    }
                }
            }
        } else if (holdingInput || SSNGMovementUtils.isMoveCancelled) {
            holdingInput = false
            rotateCount = 0
            SSNGMovementUtils.resetMove()
            SSNGMovementUtils.clearHoldingInput()
        }
    }

    private val onMoveInputSlow = handler<MovementInputEvent> { event ->
        if (mode == "Telly" && eagle) {
            event.originalInput.sneak = placeCount % 4 == 0
        }
    }

    private val onSlow = handler<MovementInputEvent> { event ->
        if (MovementUtils.groundTicks == 1
            && testOnGround && smoothed && !noUptelly && safeMode
            && mc.gameSettings.keyBindJump.isKeyDown
        ) {
            event.originalInput.moveForward *= 0.2f
            event.originalInput.moveStrafe *= 0.2f
        }
    }

    private val onTick = handler<GameTickEvent> {
        SSNGClientRayTrace.updateEyePos()
        val rotation = RotationUtils.currentRotation
        if (abuseRotation && rotation != null) {
            rotationAbuse(30.0f, rotation.yaw)
        }
        place()
    }

    private val onPostTick = handler<TickEndEvent> {
        if (blockFly && net.airplus.utils.client.ServerPacketManager.deSyncTick > 16) {
            net.airplus.utils.client.ServerPacketManager.releaseTick(true)
        }
    }

    private fun place() {
        val data = blockData ?: return
        val player = mc.thePlayer ?: return
        val world = mc.theWorld ?: return
        if (mc.playerController == null) return
        if (!canPlace) return

        val rotation = RotationUtils.currentRotation ?: return
        val hit = SSNGClientRayTrace.getFacedBlock(rotation.yaw, rotation.pitch) ?: return
        if (!SSNGClientRayTrace.didHitBlockFace(player, rotation.yaw, rotation.pitch, data.pos, data.facing, true)) {
            return
        }

        val bs = blockSlot ?: return
        if (bs.hand == SSNGHand.MAIN_HAND) {
            player.inventory.currentItem = bs.slot
        }

        if (duplicateRotPlace && lastPitchDiff > 2.0) {
            val xDiff = abs(lastPitchDiff - lastPlacePitchDiff)
            if (xDiff < 1.0E-4) {
                return
            }
        }

        if (blockFly) {
            val manager = net.airplus.utils.client.ServerPacketManager
            if (!manager.deSyncing) {
                manager.setup()
            }
            if (placeCount == 0 && ViaOffhandBridge.active()) {
                ViaOffhandBridge.swap(player)
            }
        }

        if (interactItem) {
            val held = SSNGItemUtils.mainHandStack(player)
            if (held != null && held.stackSize > 0) {
                PacketUtils.sendPacket(C08PacketPlayerBlockPlacement(held), false)
            }
        }

        val result: Boolean = if (bs.hand == SSNGHand.OFF_HAND) {
            ViaOffhandBridge.useOnBlock(player, hit.blockPos, hit.side, hit.hitVec)
        } else {
            val stack = SSNGItemUtils.getStack(player, bs.slot)
            player.onPlayerRightClick(hit.blockPos, hit.side, hit.hitVec, stack, defer = true)
        }

        if (result) {
            placeCount++
            lastPlacePosition = hit.blockPos.offset(data.facing)
            if (lastPitchDiff > 0.0) {
                lastPlacePitchDiff = lastPitchDiff
            }

            if (noSwing) {
                PacketUtils.sendPacket(C0APacketAnimation(), true)
            } else {
                player.swingItem()
            }
        }
    }

    private fun rotationAbuse(step: Float, targetYaw: Float) {
        val previous = lastRotation ?: return
        val rotation = RotationUtils.currentRotation ?: return
        val change = SSNGRotationHelper.yawDiffDirectly(previous.yaw, targetYaw)
        val times = (abs(change) / step).toInt()
        var currentYaw = previous.yaw
        val held = SSNGItemUtils.mainHandStack(mc.thePlayer)

        for (i in 0 until times) {
            val smooth = SSNGRotationHelper.smooth(change.toFloat(), step)
            currentYaw += smooth
            rotation.yaw = currentYaw
            if (held != null && held.stackSize > 0) {
                PacketUtils.sendPacket(C08PacketPlayerBlockPlacement(held), false)
            }
        }

        rotation.yaw = targetYaw
    }

    fun doesNotContainBlock(down: Int): Boolean {
        val state = SSNGMovementUtils.blockRelativeToPlayer(0.0, -down.toDouble(), 0.0) ?: return true
        return state.block == net.minecraft.init.Blocks.air || state.block.material.isReplaceable
    }

    private fun getHotbarBlockSlot(): Int {
        return if (blockSlotMode == "Most Blocks") {
            getMostBlocksHotbarSlot()
        } else {
            val player = mc.thePlayer ?: return -1
            var slot = -1
            for (i in 0..8) {
                val stack = SSNGItemUtils.getStack(player, i)
                if (SSNGItemUtils.isFullBlock(stack) && stack != null && SSNGItemUtils.isValid(stack.item)) {
                    slot = i
                }
            }
            slot
        }
    }

    private fun getMostBlocksHotbarSlot(): Int {
        val player = mc.thePlayer ?: return -1
        val selectedSlot = player.inventory.currentItem
        var bestSlot = -1
        var bestCount = -1
        val selectedStack = SSNGItemUtils.getStack(player, selectedSlot)
        if (SSNGItemUtils.isFullBlock(selectedStack) && selectedStack != null && SSNGItemUtils.isValid(selectedStack.item)) {
            bestSlot = selectedSlot
            bestCount = selectedStack.stackSize
        }

        for (i in 0..8) {
            val stack = SSNGItemUtils.getStack(player, i)
            if (SSNGItemUtils.isFullBlock(stack) && stack != null && SSNGItemUtils.isValid(stack.item)
                && stack.stackSize > bestCount
            ) {
                bestSlot = i
                bestCount = stack.stackSize
            }
        }
        return bestSlot
    }

    private fun getBlockCountHotbar(): Int {
        val player = mc.thePlayer ?: return 0
        var count = 0
        for (i in 0..8) {
            val stack = SSNGItemUtils.getStack(player, i)
            if (stack != null && stack.stackSize > 0 && stack.item is ItemBlock && SSNGItemUtils.isValid(stack.item)) {
                count += stack.stackSize
            }
        }
        val offhand = SSNGItemUtils.offHandStack(player)
        if (offhand != null && offhand.stackSize > 0 && offhand.item is ItemBlock && SSNGItemUtils.isValid(offhand.item)) {
            count += offhand.stackSize
        }
        return count
    }

    private fun getBlockData(pos: BlockPos): SSNGBlockData? {
        val data = getPos(pos) ?: run {
            val blockPos = getBlockPos() ?: return null
            val direction = getPlaceSide(blockPos) ?: return null
            SSNGBlockData(blockPos, direction)
        }

        val targetState = mc.theWorld.getBlockState(data.pos.offset(data.facing))
        return if (SSNGClientRayTrace.isIgnoredBlock(targetState)) data else null
    }

    private fun getPlaceSide(blockPos: BlockPos): EnumFacing? {
        val player = mc.thePlayer ?: return null
        val list = ArrayList<SSNGBlockData>()
        val pos = BlockPos(
            floor(player.posX).toInt(), floor(player.posY).toInt(), floor(player.posZ).toInt()
        )
        if (isAirBlock(blockPos.east()) && blockPos.east() != pos) {
            list.add(SSNGBlockData(blockPos.east(), EnumFacing.EAST))
        }
        if (isAirBlock(blockPos.north()) && blockPos.north() != pos) {
            list.add(SSNGBlockData(blockPos.north(), EnumFacing.NORTH))
        }
        if (isAirBlock(blockPos.south()) && blockPos.south() != pos) {
            list.add(SSNGBlockData(blockPos.south(), EnumFacing.SOUTH))
        }
        if (isAirBlock(blockPos.west()) && blockPos.west() != pos) {
            list.add(SSNGBlockData(blockPos.west(), EnumFacing.WEST))
        }
        if (list.isEmpty()) return null
        list.sortBy { squaredDistance(it.pos, pos) }
        list.removeAll { !SSNGClientRayTrace.isIgnoredBlock(mc.theWorld.getBlockState(it.pos.offset(it.facing))) }
        return list.firstOrNull()?.facing
    }

    private fun getBlockPos(): BlockPos? {
        val player = mc.thePlayer ?: return null
        val playerPos = BlockPos(
            floor(player.posX).toInt(), floor(player.posY).toInt(), floor(player.posZ).toInt()
        )
        val positions = ArrayList<BlockPos>()
        for ((pos, _) in searchBlocks(5)) {
            if (isPosSolid(pos)) {
                positions.add(pos)
            }
        }
        positions.removeAll { it.y >= playerPos.y }
        if (positions.isEmpty()) return null
        positions.sortBy { squaredDistance(it, playerPos) }
        return positions.firstOrNull()
    }

    private fun squaredDistance(a: BlockPos, b: BlockPos): Double {
        val dx = (a.x - b.x).toDouble()
        val dy = (a.y - b.y).toDouble()
        val dz = (a.z - b.z).toDouble()
        return dx * dx + dy * dy + dz * dz
    }

    private fun isAirBlock(pos: BlockPos): Boolean =
        SSNGClientRayTrace.isIgnoredBlock(mc.theWorld.getBlockState(pos))

    private fun searchBlocks(radius: Int): Map<BlockPos, Block> {
        val blocks = LinkedHashMap<BlockPos, Block>()
        val player = mc.thePlayer ?: return blocks
        val baseX = floor(player.posX).toInt()
        val baseY = floor(player.posY).toInt()
        val baseZ = floor(player.posZ).toInt()
        for (x in radius downTo -radius + 1) {
            for (y in radius downTo -radius + 1) {
                for (z in radius downTo -radius + 1) {
                    val pos = BlockPos(baseX + x, baseY + y, baseZ + z)
                    blocks[pos] = mc.theWorld.getBlockState(pos).block
                }
            }
        }
        return blocks
    }

    private fun getPos(pos: BlockPos): SSNGBlockData? {
        return when {
            isPosSolid(pos.add(-1, 0, 0)) -> SSNGBlockData(pos.add(-1, 0, 0), EnumFacing.EAST)
            isPosSolid(pos.add(1, 0, 0)) -> SSNGBlockData(pos.add(1, 0, 0), EnumFacing.WEST)
            isPosSolid(pos.add(0, 0, 1)) -> SSNGBlockData(pos.add(0, 0, 1), EnumFacing.NORTH)
            isPosSolid(pos.add(0, 0, -1)) -> SSNGBlockData(pos.add(0, 0, -1), EnumFacing.SOUTH)
            isPosSolid(pos.add(0, -1, 0)) -> SSNGBlockData(pos.add(0, -1, 0), EnumFacing.UP)
            else -> null
        }
    }

    private fun isPosSolid(pos: BlockPos): Boolean {
        val state = mc.theWorld.getBlockState(pos)
        val block = state.block
        if (block is net.minecraft.block.BlockTrapDoor
            || block is net.minecraft.block.BlockDoor
            || block is net.minecraft.block.BlockFenceGate
        ) return false

        val excluded = setOf(
            net.minecraft.init.Blocks.anvil,
            net.minecraft.init.Blocks.air,
            net.minecraft.init.Blocks.water,
            net.minecraft.init.Blocks.fire,
            net.minecraft.init.Blocks.lava,
            net.minecraft.init.Blocks.skull,
            net.minecraft.init.Blocks.standing_sign,
            net.minecraft.init.Blocks.wall_sign,
            net.minecraft.init.Blocks.trapped_chest,
            net.minecraft.init.Blocks.chest,
            net.minecraft.init.Blocks.enchanting_table,
            net.minecraft.init.Blocks.ender_chest,
            net.minecraft.init.Blocks.crafting_table,
            net.minecraft.init.Blocks.daylight_detector,
            net.minecraft.init.Blocks.web,
            net.minecraft.init.Blocks.tallgrass,
            net.minecraft.init.Blocks.flower_pot,
            net.minecraft.init.Blocks.torch,
            net.minecraft.init.Blocks.stone_button,
            net.minecraft.init.Blocks.wooden_button,
            net.minecraft.init.Blocks.noteblock
        )
        if (block in excluded) return false
        if (SSNGClientRayTrace.isIgnoredBlock(state)) return false
        return true
    }

    private fun boxHasPoint(box: AxisAlignedBB, x: Double, y: Double, z: Double): Boolean =
        x >= box.minX && x < box.maxX && y >= box.minY && y < box.maxY && z >= box.minZ && z < box.maxZ

    private data class SlotData(val slot: Int, val hand: SSNGHand) {
        fun check(): Boolean {
            val player = mc.thePlayer ?: return false
            return if (hand == SSNGHand.OFF_HAND) {
                val stack = SSNGItemUtils.offHandStack(player)
                stack == null || stack.stackSize <= 0 || stack.item !is ItemBlock
            } else {
                val stack = SSNGItemUtils.getStack(player, slot)
                stack == null || stack.stackSize <= 0 || stack.item !is ItemBlock
            }
        }
    }
}

/** 1.8.9 没有 EnumHand，这里用本地枚举区分主手与 Via 副手。 */
private enum class SSNGHand { MAIN_HAND, OFF_HAND }

/** Small indirection so ScaffoldSSNG can release the shared ServerPacketManager. */
private object ServerPacketManagerBridge {
    fun reset(event: Boolean) {
        net.airplus.utils.client.ServerPacketManager.reset(event)
    }

    fun resetIfNeeded() {
        val manager = net.airplus.utils.client.ServerPacketManager
        if (manager.deSyncing) manager.reset(true)
    }
}
