/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.movement

import net.airplus.event.*
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.features.module.modules.combat.KillAura
import net.airplus.utils.client.BlinkUtils
import net.airplus.utils.client.PacketUtils.sendPacket
import net.airplus.utils.client.chat
import net.airplus.utils.extensions.isMoving
import net.airplus.utils.inventory.InventoryUtils
import net.airplus.utils.inventory.SilentHotbar
import net.airplus.utils.movement.MovementUtils.hasMotion
import net.airplus.utils.rotation.RotationSettings
import net.airplus.utils.timing.TickTimer
import net.airplus.via.ViaOffhandBridge
import net.airplus.via.ViaOffhandState
import net.airplus.viaversion.vialoadingbase.ViaLoadingBase
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.item.*
import net.minecraft.network.handshake.client.C00Handshake
import net.minecraft.network.play.client.*
import net.minecraft.network.play.client.C07PacketPlayerDigging.Action.DROP_ITEM
import net.minecraft.network.play.client.C07PacketPlayerDigging.Action.RELEASE_USE_ITEM
import net.minecraft.network.play.server.S12PacketEntityVelocity
import net.minecraft.network.play.server.S27PacketExplosion
import net.minecraft.network.play.server.S2FPacketSetSlot
import net.minecraft.network.status.client.C00PacketServerQuery
import net.minecraft.network.status.client.C01PacketPing
import net.minecraft.network.status.server.S01PacketPong
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing

object NoSlow : Module("NoSlow", Category.MOVEMENT, gameDetecting = false) {

    val swordMode by choices(
        "SwordMode",
        arrayOf("None", "NCP", "UpdatedNCP", "AAC5", "SwitchItem", "InvalidC08", "Blink", "postplace", "Vision", "Rise", "50%"),
        "None"
    )

    private val reblinkTicks by int("ReblinkTicks", 10, 1..20) { swordMode == "Blink" }

    private val blockForwardMultiplier by float("BlockForwardMultiplier", 1f, 0.2F..1f)
    private val blockStrafeMultiplier by float("BlockStrafeMultiplier", 1f, 0.2F..1f)

    val consumeMode by choices(
        "ConsumeMode",
        arrayOf("None", "UpdatedNCP", "AAC5", "SwitchItem", "InvalidC08", "Intave", "Drop", "Vision", "Rise", "50%", "Offhand", "blink"),
        "None"
    )

    private val offhandWaitTicks by int("OffhandWaitTicks", 1, 0..20) { consumeMode == "Offhand" }

    private val consumeForwardMultiplier by float("ConsumeForwardMultiplier", 1f, 0.2F..1f)
    private val consumeStrafeMultiplier by float("ConsumeStrafeMultiplier", 1f, 0.2F..1f)
    private val consumeFoodOnly by boolean(
        "ConsumeFood",
        true
    ) { consumeForwardMultiplier > 0.2F || consumeStrafeMultiplier > 0.2F }
    private val consumeDrinkOnly by boolean(
        "ConsumeDrink",
        true
    ) { consumeForwardMultiplier > 0.2F || consumeStrafeMultiplier > 0.2F }

    val bowPacket by choices(
        "BowMode",
        arrayOf("None", "UpdatedNCP", "AAC5", "SwitchItem", "InvalidC08", "Vision", "Rise", "50%"),
        "None"
    )

    // Rise（Ported from Rise GrimNoSlow / Grim19NoSlow / Grim30NoSlow）
    val riseMode by choices("Rise-NoSlowMode", arrayOf("Grim", "Grim19", "Grim30"), "Grim") {
        swordMode == "Rise" || consumeMode == "Rise" || bowPacket == "Rise"
    }
    val riseHeypixel by boolean("Rise-Heypixel", false) {
        riseMode == "Grim30" && (swordMode == "Rise" || consumeMode == "Rise" || bowPacket == "Rise")
    }
    val riseOptions = RotationSettings(this) {
        riseMode == "Grim30" && (swordMode == "Rise" || consumeMode == "Rise" || bowPacket == "Rise")
    }

    private val bowForwardMultiplier by float("BowForwardMultiplier", 1f, 0.2F..1f)
    private val bowStrafeMultiplier by float("BowStrafeMultiplier", 1f, 0.2F..1f)

    // Blocks
    val soulSand by boolean("SoulSand", true)
    val liquidPush by boolean("LiquidPush", true)

    private var shouldSwap = false
    private var shouldBlink = true
    private var shouldNoSlow = false

    // 50% 模式：1 tick 减速 + 1 tick 正常速度循环
    private var slow50Tick = 0

    // Offhand 模式：食物已通过 Via 交换到副手使用
    private var offhandSwapped = false
    private var offhandSavedMainItem: Item? = null
    private var offhandSwapSlot = -1
    private var offhandHintTick = -100
    // Offhand 模式（物品原本就在副手）：先切回主手，等待 OffhandWaitTicks 后再切回副手并重新使用
    private var offhandReswapStage = 0
    private var offhandReswapTicks = 0

    // blink 模式（Southside NoSlow）
    private var blinkUsing = false
    private var blinkUseTickCounter = 0
    private var blinkWasSlowdownActive = false
    private var blinkPausePhase = false
    private var blinkPauseTimer = 0

    // 触发 NoSlowRise 对象初始化（注册事件监听）
    private val noSlowRiseListener = NoSlowRise

    private var hasDropped = false

    private val BlinkTimer = TickTimer()

    override fun onDisable() {
        shouldSwap = false
        shouldBlink = true
        BlinkTimer.reset()
        BlinkUtils.unblink()
        slow50Tick = 0
        blinkUsing = false
        blinkUseTickCounter = 0
        blinkWasSlowdownActive = false
        blinkPausePhase = false
        blinkPauseTimer = 0
        if (offhandReswapStage != 0) {
            val player = mc.thePlayer
            if (player != null && offhandAvailable()) {
                ViaOffhandBridge.swapHands(player)
            }
            offhandReswapStage = 0
            offhandReswapTicks = 0
            offhandSwapped = false
            offhandSavedMainItem = null
            offhandSwapSlot = -1
        }
        if (offhandSwapped) {
            val player = mc.thePlayer
            if (player != null && offhandAvailable() &&
                player.inventory.currentItem == offhandSwapSlot &&
                player.heldItem?.item == offhandSavedMainItem
            ) {
                ViaOffhandBridge.swap(player)
            }
            offhandSwapped = false
            offhandSavedMainItem = null
            offhandSwapSlot = -1
        }
    }

    private fun offhandAvailable(): Boolean =
        ViaOffhandBridge.active() &&
            ViaLoadingBase.getInstance().targetVersion.isNewerThanOrEqualTo(ProtocolVersion.v1_9)

    private fun notifyOffhandUnavailable(player: EntityPlayerSP) {
        if (player.ticksExisted - offhandHintTick >= 100) {
            offhandHintTick = player.ticksExisted
            chat("§cNoSlow Offhand 模式需要 Via 1.9+ 连接，已回退正常减速")
        }
    }

    private fun isConsumableStack(stack: ItemStack?): Boolean {
        val item = stack?.item ?: return false
        return (consumeFoodOnly && item is ItemFood) ||
            (consumeDrinkOnly && (item is ItemBucketMilk || item is ItemPotion && !ItemPotion.isSplash(stack.metadata)))
    }

    /** 副手正在通过 Via 使用物品时返回其物品栈（不限定可消耗物品）。 */
    private fun offhandUsingStack(player: EntityPlayerSP): ItemStack? {
        if (!offhandAvailable() || !ViaOffhandState.using(player)) return null
        return ViaOffhandState.get(player)
    }

    /** 副手已在通过 Via 使用可消耗物品时返回其物品栈。 */
    private fun offhandConsumingStack(player: EntityPlayerSP): ItemStack? {
        return offhandUsingStack(player)?.takeIf { isConsumableStack(it) }
    }

    /**
     * Offhand 模式禁止使用物品的时机：
     * - 主手消耗品必须先切换到副手（offhandSwapped 且正在使用副手之前/之后换回之前）才能使用；
     * - 物品原本就在副手：切回主手等待 OffhandWaitTicks 并重新切回副手之前全程禁止使用；
     * - 使用下一个物品前同样要按上述逻辑再切换一次。
     */
    fun isOffhandUseBlocked(): Boolean = isOffhandUseBlocked(mc.thePlayer)

    fun isOffhandUseBlocked(player: EntityPlayerSP?): Boolean {
        if (consumeMode != "Offhand") return false
        player ?: return false
        if (!offhandAvailable()) return false
        if (offhandReswapStage != 0 || offhandSwapped) return true
        return isConsumableStack(player.heldItem)
    }

    private fun stopUseDuringReswap(player: EntityPlayerSP) {
        if (player.isUsingItem) {
            player.clearItemInUse()
            sendPacket(C07PacketPlayerDigging(RELEASE_USE_ITEM, BlockPos.ORIGIN, EnumFacing.DOWN))
        }
    }

    /** 食物模式 Offhand：把正在食用的物品切到副手槽位并用副手使用。 */
    private fun handleOffhandConsume(player: EntityPlayerSP) {
        if (consumeMode != "Offhand") {
            if (offhandReswapStage != 0) {
                if (offhandAvailable()) ViaOffhandBridge.swapHands(player)
                offhandReswapStage = 0
                offhandReswapTicks = 0
            }
            if (offhandSwapped) {
                if (offhandAvailable() && player.inventory.currentItem == offhandSwapSlot &&
                    player.heldItem?.item == offhandSavedMainItem
                ) {
                    ViaOffhandBridge.swap(player)
                }
                offhandSwapped = false
                offhandSavedMainItem = null
                offhandSwapSlot = -1
            }
            return
        }

        if (offhandReswapStage != 0) {
            // 已把副手物品切回主手，等待 OffhandWaitTicks 后再按主手物品的 Offhand 逻辑执行
            if (--offhandReswapTicks > 0) {
                stopUseDuringReswap(player)
                return
            }
            offhandReswapStage = 0
            val held = player.heldItem
            val consumable = held != null && ((consumeFoodOnly && held.item is ItemFood) ||
                (consumeDrinkOnly && (held.item is ItemPotion || held.item is ItemBucketMilk)))
            if (offhandAvailable() && consumable && (player.isUsingItem || mc.gameSettings.keyBindUseItem.isKeyDown)) {
                handleMainHandOffhandConsume(player, allowUseKey = true)
                if (!offhandSwapped && offhandAvailable()) {
                    // swapAndUse 失败时恢复原状
                    ViaOffhandBridge.swapHands(player)
                    offhandSavedMainItem = null
                    offhandSwapSlot = -1
                }
            } else {
                if (offhandAvailable()) ViaOffhandBridge.swapHands(player)
                offhandSwapped = false
                offhandSavedMainItem = null
                offhandSwapSlot = -1
            }
            return
        }

        if (offhandSwapped) {
            if (player.inventory.currentItem != offhandSwapSlot || player.heldItem?.item != offhandSavedMainItem) {
                // 玩家手动切换了主手物品/槽位，不再强行换回；
                // 使用下一个物品前会再按「切到副手再使用」的流程走一次
                offhandSwapped = false
                offhandSavedMainItem = null
                offhandSwapSlot = -1
                return
            }
            // 使用结束（包括吃完后仍按住使用键）立即切回主手，下次使用再切回副手重新触发
            if (!player.isUsingItem) {
                if (offhandAvailable()) ViaOffhandBridge.swap(player)
                offhandSwapped = false
                offhandSavedMainItem = null
                offhandSwapSlot = -1
            }
            return
        }

        // 物品已经在副手并被使用：先切回主手，等待 OffhandWaitTicks 后再切回副手重新使用
        // （服务器重新进入副手使用状态后才会 NoSlow）
        if (offhandConsumingStack(player) != null) {
            val mainItem = player.heldItem?.item
            if (offhandAvailable() && ViaOffhandBridge.swapHands(player)) {
                offhandReswapStage = 1
                offhandReswapTicks = offhandWaitTicks
                offhandSavedMainItem = mainItem
            }
            return
        }

        handleMainHandOffhandConsume(player, allowUseKey = true)
    }

    /** Offhand 模式处理主手消耗品：切到副手并开始使用。 */
    private fun handleMainHandOffhandConsume(player: EntityPlayerSP, allowUseKey: Boolean) {
        val heldItem = player.heldItem ?: return
        val item = heldItem.item
        val consumable = (consumeFoodOnly && item is ItemFood) ||
            (consumeDrinkOnly && (item is ItemPotion || item is ItemBucketMilk))
        if (!consumable) return
        if (!player.isUsingItem && !(allowUseKey && mc.gameSettings.keyBindUseItem.isKeyDown)) return

        if (!offhandAvailable()) {
            notifyOffhandUnavailable(player)
            return
        }

        val oldOffhandItem = ViaOffhandState.get(player)?.item
        val slot = player.inventory.currentItem
        if (ViaOffhandBridge.swapAndUse(player)) {
            offhandSwapped = true
            offhandSavedMainItem = oldOffhandItem
            offhandSwapSlot = slot
        }
    }

    val onMotion = handler<MotionEvent> { event ->
        val player = mc.thePlayer ?: return@handler
        if (event.eventState == EventState.PRE) {
            handleOffhandConsume(player)
        }
        if (offhandSwapped) return@handler
        val heldItem = player.heldItem ?: return@handler
        val isUsingItem = usingItemFunc()
        // 副手正在使用物品时不能再套用主手（剑）的 NoSlow 包，否则会打断副手使用并回弹
        val offhandUsing = offhandAvailable() && ViaOffhandState.using(player)

        if (!hasMotion && !shouldSwap)
            return@handler

        if (isUsingItem || shouldSwap) {
            if (heldItem.item !is ItemSword && heldItem.item !is ItemBow && (consumeFoodOnly && heldItem.item is ItemFood ||
                        consumeDrinkOnly && (heldItem.item is ItemPotion || heldItem.item is ItemBucketMilk))
            ) {
                when (consumeMode.lowercase()) {
                    "aac5" ->
                        sendPacket(C08PacketPlayerBlockPlacement(BlockPos(-1, -1, -1), 255, heldItem, 0f, 0f, 0f))

                    "switchitem" ->
                        if (event.eventState == EventState.PRE) {
                            updateSlot()
                        }

                    "updatedncp" ->
                        if (event.eventState == EventState.PRE && shouldSwap) {
                            updateSlot()
                            sendPacket(C08PacketPlayerBlockPlacement(BlockPos.ORIGIN, 255, heldItem, 0f, 0f, 0f))
                            shouldSwap = false
                        }

                    "invalidc08" -> {
                        if (event.eventState == EventState.PRE) {
                            if (InventoryUtils.hasSpaceInInventory()) {
                                if (player.ticksExisted % 3 == 0)
                                    sendPacket(C08PacketPlayerBlockPlacement(BlockPos(-1, -1, -1), 1, null, 0f, 0f, 0f))
                            }
                        }
                    }

                    "intave" -> {
                        if (event.eventState == EventState.PRE) {
                            sendPacket(C07PacketPlayerDigging(RELEASE_USE_ITEM, BlockPos.ORIGIN, EnumFacing.UP))
                        }
                    }
                }
            }
        }

        if (heldItem.item is ItemBow && (isUsingItem || shouldSwap)) {
            when (bowPacket.lowercase()) {
                "aac5" ->
                    sendPacket(C08PacketPlayerBlockPlacement(BlockPos(-1, -1, -1), 255, heldItem, 0f, 0f, 0f))

                "switchitem" ->
                    if (event.eventState == EventState.PRE) {
                        updateSlot()
                    }

                "updatedncp" ->
                    if (event.eventState == EventState.PRE && shouldSwap) {
                        updateSlot()
                        sendPacket(C08PacketPlayerBlockPlacement(BlockPos.ORIGIN, 255, heldItem, 0f, 0f, 0f))
                        shouldSwap = false
                    }

                "invalidc08" -> {
                    if (event.eventState == EventState.PRE) {
                        if (InventoryUtils.hasSpaceInInventory()) {
                            if (player.ticksExisted % 3 == 0)
                                sendPacket(C08PacketPlayerBlockPlacement(BlockPos(-1, -1, -1), 1, null, 0f, 0f, 0f))
                        }
                    }
                }
            }
        }

        if (heldItem.item is ItemSword && isUsingItem && !offhandUsing) {
            when (swordMode.lowercase()) {
                "ncp" ->
                    when (event.eventState) {
                        EventState.PRE -> sendPacket(
                            C07PacketPlayerDigging(RELEASE_USE_ITEM, BlockPos.ORIGIN, EnumFacing.DOWN)
                        )

                        EventState.POST -> sendPacket(
                            C08PacketPlayerBlockPlacement(
                                BlockPos(-1, -1, -1), 255, heldItem, 0f, 0f, 0f
                            )
                        )

                        else -> return@handler
                    }

                "updatedncp" ->
                    if (event.eventState == EventState.POST) {
                        sendPacket(C08PacketPlayerBlockPlacement(BlockPos.ORIGIN, 255, heldItem, 0f, 0f, 0f))
                    }

                "aac5" ->
                    if (event.eventState == EventState.POST) {
                        sendPacket(
                            C08PacketPlayerBlockPlacement(BlockPos(-1, -1, -1), 255, player.heldItem, 0f, 0f, 0f)
                        )
                    }

                "switchitem" ->
                    if (event.eventState == EventState.PRE) {
                        updateSlot()
                    }

                "invalidc08" -> {
                    if (event.eventState == EventState.PRE) {
                        if (InventoryUtils.hasSpaceInInventory()) {
                            if (player.ticksExisted % 3 == 0)
                                sendPacket(C08PacketPlayerBlockPlacement(BlockPos(-1, -1, -1), 1, null, 0f, 0f, 0f))
                        }
                    }
                }

                "postplace" ->
                    if (event.eventState == EventState.PRE) {
                        sendPacket(C07PacketPlayerDigging(RELEASE_USE_ITEM, BlockPos.ORIGIN, EnumFacing.DOWN))
                    } else {
                        sendPacket(C08PacketPlayerBlockPlacement(BlockPos(-1, -1, -1), 255, heldItem, 0f, 0f, 0f))
                    }
            }
        }
    }

    val onPacket = handler<PacketEvent> { event ->
        val packet = event.packet
        val player = mc.thePlayer ?: return@handler

        if (event.isCancelled || shouldSwap)
            return@handler

        // Offhand 模式：切换到副手/切回副手之前禁止使用物品，主手使用包一律吞掉
        val offhandActuallyUsing = offhandSwapped && ViaOffhandState.using(player)
        if (isOffhandUseBlocked(player) && !offhandActuallyUsing &&
            packet is C08PacketPlayerBlockPlacement && packet.placedBlockDirection == 255
        ) {
            val packetItem = packet.stack?.item
            if (packetItem == null || packetItem == player.heldItem?.item) {
                event.cancelEvent()
                stopUseDuringReswap(player)
                return@handler
            }
        }

        if (consumeMode == "blink" && blinkUsing) {
            BlinkUtils.blink(packet, event)
            return@handler
        }

        // Vision 模式 —— 纯视觉：格挡/进食/拉弓只在本地渲染，相关使用物品包一律取消，
        // 服务器全程无感知。覆盖状态放宽为三种兜底（任一满足即取消）：
        //   1. 客户端正在使用物品（isUsingItem / KillAura 起挡）；
        //   2. 使用键仍按住（起用瞬间的包可能赶在 isUsingItem 置位前发出）；
        //   3. 手持对应物品时 KillAura 的 packet 格挡状态（直发的 C08/C07）。
        val visionHeldItem = player.heldItem?.item
        val useKeyHeld = mc.gameSettings.keyBindUseItem.isKeyDown
        val offhandUsingAny = offhandAvailable() && ViaOffhandState.using(player)

        val visionSword = visionHeldItem is ItemSword && swordMode == "Vision" && !offhandUsingAny && (usingItemFunc() || useKeyHeld)
        val visionConsume = visionHeldItem != null && isConsumable(visionHeldItem) &&
            consumeMode == "Vision" && (player.isUsingItem || useKeyHeld)
        val visionBow = visionHeldItem is ItemBow && bowPacket == "Vision" && (player.isUsingItem || useKeyHeld)

        if (visionSword || visionConsume || visionBow) {
            // 只吞「本次视觉隐藏的那件手持物品」的使用包。Gapple / AutoArmor 等模块会直发
            // C08（stack 是金苹果等，而不是手里的剑），无条件取消会把它们静默掉，
            // 服务端永远收不到使用物品包（表现为完全吃不到苹果）。
            val hidesHeldUse = packet is C08PacketPlayerBlockPlacement &&
                packet.placedBlockDirection == 255 &&
                (packet.stack?.item == null || packet.stack.item == visionHeldItem)

            if (hidesHeldUse ||
                (packet is C07PacketPlayerDigging && packet.status == RELEASE_USE_ITEM)) {
                event.cancelEvent()
                return@handler
            }

            // 剑格挡下 KillAura packet 起挡附带的 C02 交互包：服务端根本没有这次使用，
            // 交互也一并取消，保证视觉模式向服务器零发包
            if (visionSword && KillAura.blockStatus && packet is C02PacketUseEntity &&
                (packet.action == C02PacketUseEntity.Action.INTERACT ||
                        packet.action == C02PacketUseEntity.Action.INTERACT_AT)) {
                event.cancelEvent()
                return@handler
            }
        }

        // Credit: @ManInMyVan
        // TODO: Not sure how to fix random grim simulation flag. (Seem to only happen in Loyisa).
        if (consumeMode == "Drop") {
            if (player.heldItem?.item !is ItemFood || !player.isMoving) {
                shouldNoSlow = false
                return@handler
            }

            val isUsingItem = packet is C08PacketPlayerBlockPlacement && packet.placedBlockDirection == 255

            if (!player.isUsingItem) {
                shouldNoSlow = false
                hasDropped = false
            }

            if (isUsingItem && !hasDropped) {
                sendPacket(C07PacketPlayerDigging(DROP_ITEM, BlockPos.ORIGIN, EnumFacing.DOWN))
                shouldNoSlow = false
                hasDropped = true
            } else if (packet is S2FPacketSetSlot && player.isUsingItem) {
                if (packet.func_149175_c() != 0 || packet.func_149173_d() != SilentHotbar.currentSlot + 36) return@handler

                event.cancelEvent()
                shouldNoSlow = true

                player.itemInUse = packet.func_149174_e()
                if (!player.isUsingItem) player.itemInUseCount = 0
                player.inventory.mainInventory[SilentHotbar.currentSlot] = packet.func_149174_e()
            }
        }

        if (swordMode == "Blink") {
            when (packet) {
                is C00Handshake, is C00PacketServerQuery, is C01PacketPing, is C01PacketChatMessage, is S01PacketPong -> return@handler

                is C07PacketPlayerDigging, is C02PacketUseEntity, is C12PacketUpdateSign, is C19PacketResourcePackStatus -> {
                    BlinkTimer.update()
                    if (shouldBlink && BlinkTimer.hasTimePassed(reblinkTicks) && (BlinkUtils.packetsReceived.isNotEmpty() || BlinkUtils.packets.isNotEmpty())) {
                        BlinkUtils.unblink()
                        BlinkTimer.reset()
                        shouldBlink = false
                    } else if (!BlinkTimer.hasTimePassed(reblinkTicks)) {
                        shouldBlink = true
                    }
                    return@handler
                }

                // Flush on kb
                is S12PacketEntityVelocity -> {
                    if (mc.thePlayer.entityId == packet.entityID) {
                        BlinkUtils.unblink()
                        return@handler
                    }
                }

                // Flush on explosion
                is S27PacketExplosion -> {
                    if (packet.field_149153_g != 0f || packet.field_149152_f != 0f || packet.field_149159_h != 0f) {
                        BlinkUtils.unblink()
                        return@handler
                    }
                }

                is C03PacketPlayer -> {
                    if (swordMode == "Blink") {
                        if (player.isMoving) {
                            if (player.heldItem?.item is ItemSword && usingItemFunc() && !offhandUsingAny) {
                                if (shouldBlink)
                                    BlinkUtils.blink(packet, event)
                            } else {
                                shouldBlink = true
                                BlinkUtils.unblink()
                            }
                        }
                    }
                }
            }
        }

        when (packet) {
            is C08PacketPlayerBlockPlacement -> {
                if (packet.stack?.item != null && player.heldItem?.item != null && packet.stack.item == mc.thePlayer.heldItem?.item) {
                    if ((consumeMode == "UpdatedNCP" && (
                                packet.stack.item is ItemFood ||
                                        packet.stack.item is ItemPotion ||
                                        packet.stack.item is ItemBucketMilk)) ||
                        (bowPacket == "UpdatedNCP" && packet.stack.item is ItemBow)
                    ) {
                        shouldSwap = true
                    }
                }
            }
        }
    }

    val onSlowDown = handler<SlowDownEvent> { event ->
        // Rise 模式：命中时已把减速设为 1f，直接跳过默认乘数逻辑
        if (NoSlowRise.handleSlowDown(event))
            return@handler

        val player = mc.thePlayer
        if (consumeMode != "blink") {
            blinkWasSlowdownActive = false
            blinkPausePhase = false
            blinkPauseTimer = 0
        }
        if (consumeMode == "blink" && player != null && player.isUsingItem &&
            player.heldItem?.item !is ItemBow && isConsumableStack(player.heldItem)
        ) {
            handleBlinkSlowdown(event, player)
            return@handler
        }
        val heldItem = player?.heldItem?.item
        val offhandStack = player?.let { offhandUsingStack(it) }
        val offhandUsing = offhandStack != null
        val offhandConsuming = offhandUsing && isConsumableStack(offhandStack)
        val activeItem = if (offhandUsing) offhandStack.item else heldItem

        val categoryMode = when {
            offhandUsing -> when (activeItem) {
                is ItemFood, is ItemPotion, is ItemBucketMilk -> consumeMode
                is ItemBow -> bowPacket
                is ItemSword -> swordMode
                else -> null
            }
            heldItem is ItemSword -> swordMode
            heldItem is ItemFood || heldItem is ItemPotion || heldItem is ItemBucketMilk -> consumeMode
            heldItem is ItemBow -> bowPacket
            else -> null
        }

        // 50% 模式：1 tick 减速（0.2）+ 1 tick 正常速度（1.0）循环
        if (categoryMode == "50%") {
            val slowed = slow50Tick % 2 == 0
            slow50Tick++
            val multiplier = if (slowed) 0.2F else 1F
            event.forward = multiplier
            event.strafe = multiplier
            return@handler
        }

        if (consumeMode == "Offhand" && player != null) {
            val usingOffhand = offhandSwapped || offhandConsuming
            if (usingOffhand) {
                if (offhandAvailable()) {
                    event.forward = 1f
                    event.strafe = 1f
                } else {
                    notifyOffhandUnavailable(player)
                }
                return@handler
            }
            val consumable = (consumeFoodOnly && heldItem is ItemFood) ||
                (consumeDrinkOnly && (heldItem is ItemPotion || heldItem is ItemBucketMilk))
            if (consumable) {
                if (offhandAvailable()) {
                    event.forward = 1f
                    event.strafe = 1f
                } else {
                    notifyOffhandUnavailable(player)
                }
                return@handler
            }
        }

        if (activeItem !is ItemSword) {
            if (!consumeFoodOnly && activeItem is ItemFood ||
                !consumeDrinkOnly && (activeItem is ItemPotion || activeItem is ItemBucketMilk)
            ) {
                return@handler
            }

            if (consumeMode == "Drop" && !shouldNoSlow)
                return@handler
        }

        event.forward = getMultiplier(activeItem, true)
        event.strafe = getMultiplier(activeItem, false)
    }

    private fun handleBlinkSlowdown(event: SlowDownEvent, player: EntityPlayerSP) {
        val shouldActivate = player.itemInUseDuration % 3 != 0
        if (shouldActivate) {
            if (!blinkWasSlowdownActive) {
                blinkPausePhase = true
                blinkPauseTimer = 0
                blinkWasSlowdownActive = true
                return
            }

            if (blinkPausePhase) {
                blinkPauseTimer--
                if (blinkPauseTimer <= 0) {
                    blinkPausePhase = false
                    event.forward = 1f
                    event.strafe = 1f
                    player.isSprinting = true
                }
                return
            }

            event.forward = 1f
            event.strafe = 1f
            player.isSprinting = true
        } else {
            blinkWasSlowdownActive = false
            blinkPausePhase = false
            blinkPauseTimer = 0
        }
    }

    private fun handleBlinkUse() {
        val player = mc.thePlayer
        if (consumeMode != "blink") {
            if (blinkUsing) {
                blinkUsing = false
                blinkUseTickCounter = 0
                BlinkUtils.unblink()
            }
            return
        }
        if (player == null) return

        val activeItem = player.itemInUse?.item
        val valid = player.isUsingItem && activeItem != null && activeItem !is ItemBow &&
            player.itemInUseDuration > 16
        if (blinkUsing) blinkUseTickCounter++
        if (valid && !blinkUsing) {
            blinkUsing = true
            blinkUseTickCounter = player.itemInUseDuration
        }
        if (blinkUsing && (blinkUseTickCounter >= 32 || !player.isUsingItem)) {
            blinkUsing = false
            blinkUseTickCounter = 0
            BlinkUtils.unblink()
        }
    }

    val onUpdate = handler<UpdateEvent> {
        handleBlinkUse()
    }

    val onWorld = handler<WorldEvent> {
        if (blinkUsing) {
            blinkUsing = false
            blinkUseTickCounter = 0
            BlinkUtils.unblink()
        }
    }

    private fun getMultiplier(item: Item?, isForward: Boolean) = when (item) {
        is ItemFood, is ItemPotion, is ItemBucketMilk -> if (isForward) consumeForwardMultiplier else consumeStrafeMultiplier

        is ItemSword -> if (isForward) blockForwardMultiplier else blockStrafeMultiplier

        is ItemBow -> if (isForward) bowForwardMultiplier else bowStrafeMultiplier

        else -> 0.2F
    }

    private fun isConsumable(item: Item) =
        item is ItemFood || item is ItemBucketMilk || item is ItemPotion && !ItemPotion.isSplash(mc.thePlayer.heldItem.metadata)

    fun isUNCPBlocking() =
        swordMode == "UpdatedNCP" && mc.gameSettings.keyBindUseItem.isKeyDown && (mc.thePlayer.heldItem?.item is ItemSword)

    fun usingItemFunc() =
        mc.thePlayer?.heldItem != null && (mc.thePlayer.isUsingItem || (mc.thePlayer.heldItem?.item is ItemSword && KillAura.blockStatus) || isUNCPBlocking())

    private fun updateSlot() {
        SilentHotbar.selectSlotSilently(this, (SilentHotbar.currentSlot + 1) % 9, immediate = true)
        SilentHotbar.resetSlot(this, true)
    }
}

