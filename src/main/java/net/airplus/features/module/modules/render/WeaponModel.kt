/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.render

import net.airplus.AirPlus
import net.airplus.event.AttackEvent
import net.airplus.event.EventState
import net.airplus.event.PlayerTickEvent
import net.airplus.event.WorldEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.utils.inventory.SilentHotbar
import net.airplus.utils.render.weaponmodel.BlockDeltaAssetManager
import net.airplus.utils.render.weaponmodel.BlockDeltaPaths
import net.airplus.utils.render.weaponmodel.FirstPersonWeaponRenderer
import net.airplus.utils.render.weaponmodel.PlayerMotionController
import net.airplus.utils.render.weaponmodel.PlayerMotionPose
import net.airplus.utils.render.weaponmodel.ThirdPersonWeaponRenderer
import net.airplus.utils.render.weaponmodel.WeaponAnimationController
import net.minecraft.client.entity.AbstractClientPlayer
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.client.model.ModelBiped
import net.minecraft.client.model.ModelPlayer
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.event.ClickEvent
import net.minecraft.event.HoverEvent
import net.minecraft.item.ItemAxe
import net.minecraft.item.ItemStack
import net.minecraft.item.ItemSword
import net.minecraft.util.ChatComponentText
import net.minecraft.util.ChatStyle
import org.lwjgl.input.Keyboard

/**
 * 第一/第三人称武器模型与动作动画（迁移自 NeoRaven WeaponModelModule）。
 *
 * 移除了外部手部定位与跨版本兼容逻辑；模型资源包从客户端目录下的
 * weapon-model-packs 文件夹加载（找不到资源包时会给出可点击打开的聊天提示）。
 */
object WeaponModel : Module("WeaponModel", Category.RENDER, gameDetecting = false) {

    private val weapon by choices(
        "Weapon",
        arrayOf(
            "w01 重塑", "w02 信条", "w03 北极星", "w04 坠星者", "w05 暗星",
            "w06 黑伤", "w07 龙牙", "w08 怜悯", "w09 黑海", "w10 赤枭",
            "w11 影锋", "w12 黑鹰", "w13 战术匕首", "w14 挽歌", "w15 电锯惊魂",
            "w16 处刑者1阶", "w17 处刑者2阶", "w18 处刑者3阶", "w19 处刑者4阶"
        ),
        "w01 重塑"
    )

    private val firstPerson by boolean("First-person weapon", true)
    private val thirdPersonWeapon by boolean("Third-person weapon", true)
    private val thirdPersonRun by boolean("Third-person movement", true)
    private val selfOnlyRun by boolean("Only animate self", true) { thirdPersonRun }
    private val metallic by boolean("Metallic highlight", true)
    private val enchantGlint by boolean("Enchantment glint", true)
    private val glintStrength by float("Glint strength", 0.85f, 0.1f..1.5f) { enchantGlint }
    private val sheathed by boolean("Sheathed form", true)
    private val playSounds by boolean("Weapon sounds", true)
    private val soundVolume by float("Weapon sound volume", 0.85f, 0f..1.5f) { playSounds }
    private val inspectKey by choices(
        "Inspect weapon key",
        arrayOf("Y", "R", "F", "G", "H", "V", "X", "Z", "None"),
        "Y"
    ) { firstPerson }
    private val weaponScale by float("Weapon scale", 1f, 0.5f..1.8f)
    private val handScale by float("Hand scale", 1f, 0.6f..1.5f) { firstPerson }
    private val animationSpeed by float("Weapon animation speed", 1f, 0.5f..2f)
    private val attackAnimationLimit by int("Attack animation limit", 20, 1..20)
    // 攻击动画播放期间忽略新的攻击请求，保证每一段攻击动画都能完整播完
    private val waitAttackFinish by boolean("Wait for attack animation", true)

    private val INSPECT_LABELS = arrayOf("Y", "R", "F", "G", "H", "V", "X", "Z", "None")
    private val INSPECT_KEYS = intArrayOf(
        Keyboard.KEY_Y, Keyboard.KEY_R, Keyboard.KEY_F, Keyboard.KEY_G,
        Keyboard.KEY_H, Keyboard.KEY_V, Keyboard.KEY_X, Keyboard.KEY_Z, Keyboard.KEY_NONE
    )

    private val animation = WeaponAnimationController()
    private val assets = BlockDeltaAssetManager.getInstance()

    private var lastPlayer: EntityPlayerSP? = null
    private var lastSwing = false
    private var lastSwingTick = 0
    private var lastDirectAttackTick = Int.MIN_VALUE
    private var inspectHeld = false
    private var posedPlayer: AbstractClientPlayer? = null
    private var displayedPose: PlayerMotionPose? = null
    private var missingNoticeShown = false

    private val weaponId: String
        get() = weapon.substring(0, 3)

    private fun speed(): Float = animationSpeed

    /**
     * 当前视角实际渲染的手持物品。
     * 静默切换时 [EntityPlayerSP.heldItem] 会被重定向到服务端槽位，
     * 而客户端第一/第三人称仍按 [SilentHotbar.renderSlot] 的槽位渲染，
     * 因此需要取与对应视角渲染一致的槽位，避免武器模型消失。
     */
    private fun renderedHeldStack(player: AbstractClientPlayer?, thirdPerson: Boolean): ItemStack? {
        if (player == null) return null
        if (player !== mc.thePlayer) return player.heldItem
        val module = SilentHotbarModule
        val keep = module.handleEvents() &&
            if (thirdPerson) module.keepItemInHandInThirdPerson else module.keepItemInHandInFirstPerson
        return player.inventory.getStackInSlot(SilentHotbar.renderSlot(keep))
    }

    private fun replaces(player: AbstractClientPlayer?, thirdPerson: Boolean = false): Boolean =
        state && player != null && player === mc.thePlayer && !player.isSpectator &&
            isMeleeWeapon(renderedHeldStack(player, thirdPerson))

    private fun isMeleeWeapon(stack: ItemStack?): Boolean =
        stack != null && stack.stackSize > 0 && (stack.item is ItemSword || stack.item is ItemAxe)

    private fun updateWeapon(player: EntityPlayerSP): BlockDeltaAssetManager.LoadedWeapon? {
        val id = weaponId
        val holding = (firstPerson && replaces(player, false)) || (thirdPersonWeapon && replaces(player, true))
        val loaded = if (holding) assets.getWeapon(id) else null
        animation.setPreferSheathedForm(sheathed)
        animation.updateHeldWeapon(id, loaded)
        return loaded
    }

    private fun glint(stack: ItemStack?): Float =
        if (enchantGlint && stack != null && stack.hasEffect()) glintStrength else 0f

    private val onTick = handler<PlayerTickEvent> {
        if (it.state != EventState.PRE) return@handler
        val player = mc.thePlayer
        if (lastPlayer !== player) {
            resetMotion()
            lastPlayer = player
        }
        if (player == null || mc.theWorld == null || mc.isGamePaused) return@handler

        checkMissingPacks()
        val loaded = updateWeapon(player)
        val freshSwing = player.isSwingInProgress && (!lastSwing || player.swingProgressInt < lastSwingTick)
        lastSwing = player.isSwingInProgress
        lastSwingTick = player.swingProgressInt
        // Direct hits also start a native swing. Use the swing edge only for swings
        // that did not arrive through the hit listener before this client tick.
        if (loaded != null && freshSwing && player.ticksExisted - 1 > lastDirectAttackTick) {
            animation.triggerAttack(loaded, attackAnimationLimit, waitAttackFinish, speed())
        }

        val key = INSPECT_KEYS[INSPECT_LABELS.indexOf(inspectKey).coerceAtLeast(0)]
        val pressed = key != Keyboard.KEY_NONE && Keyboard.isCreated() && Keyboard.isKeyDown(key)
        if (loaded != null && firstPerson && mc.currentScreen == null && pressed && !inspectHeld) {
            animation.triggerInspect(loaded)
        }
        inspectHeld = pressed
        animation.tickSounds(loaded, playSounds, soundVolume, speed())
        animation.advance(loaded, speed())
    }

    private val onAttack = handler<AttackEvent> {
        val player = mc.thePlayer ?: return@handler
        if (!(firstPerson && replaces(player, false)) && !(thirdPersonWeapon && replaces(player, true))) return@handler
        lastDirectAttackTick = player.ticksExisted
        animation.triggerAttack(updateWeapon(player), attackAnimationLimit, waitAttackFinish, speed())
    }

    private val onWorld = handler<WorldEvent> {
        resetMotion()
    }

    fun canRenderFirstPerson(player: EntityPlayerSP?): Boolean {
        if (!firstPerson || !replaces(player, false)) return false
        val loaded = assets.getWeapon(weaponId) ?: return false
        return loaded.firstPersonModel != null && loaded.handTracks != null
    }

    fun renderFirstPerson(player: EntityPlayerSP?, partialTicks: Float): Boolean {
        if (player == null) return false
        val loaded = updateWeapon(player) ?: return false
        if (loaded.firstPersonModel == null || loaded.handTracks == null) return false
        val pose = animation.evaluateFirstPerson(loaded, speed()) ?: return false
        FirstPersonWeaponRenderer.render(
            player, loaded, pose, animation.getCurrentClip(),
            animation.getCurrentElapsedSeconds() * speed(), metallic,
            glint(renderedHeldStack(player, false)),
            weaponScale, handScale, true, player.getBrightness(partialTicks), partialTicks
        )
        return true
    }

    fun renderPlayerPose(
        model: ModelPlayer, player: AbstractClientPlayer, limbSwing: Float, limbAmount: Float,
        age: Float, yaw: Float, pitch: Float, scale: Float
    ): Boolean {
        if (!state) return false
        val isSelf = player === mc.thePlayer
        val movement = thirdPersonRun && (!selfOnlyRun || isSelf)
        val weaponPose = thirdPersonWeapon && replaces(player, true) && assets.getWeapon(weaponId) != null
        posedPlayer = player
        displayedPose = PlayerMotionController.evaluate(
            player, age - player.ticksExisted, movement, weaponPose,
            if (weaponPose) weaponId else null, animation.getCurrentClip(),
            animation.getCurrentElapsedSeconds(), speed()
        )
        val pose = displayedPose ?: return false
        model.setRotationAngles(limbSwing, limbAmount, age, yaw, pitch, scale, player)
        ThirdPersonWeaponRenderer.drawPose(model, pose, yaw, pitch, scale)
        return true
    }

    fun renderThirdPerson(model: ModelBiped, player: AbstractClientPlayer?, partialTicks: Float): Boolean {
        if (player == null || !thirdPersonWeapon || !replaces(player, true) || player.isInvisible) return false
        val loaded = assets.getWeapon(weaponId) ?: return false
        if (loaded.worldModel == null) return false
        val pose = if (posedPlayer === player) displayedPose else null
        GlStateManager.pushMatrix()
        try {
            ThirdPersonWeaponRenderer.drawWeapon(
                model, pose, loaded, animation.getCurrentClip(),
                animation.getCurrentElapsedSeconds() * speed(), weaponScale,
                metallic, glint(renderedHeldStack(player, true)), player.getBrightness(partialTicks), player.isSneaking
            )
        } finally {
            GlStateManager.popMatrix()
        }
        return true
    }

    override fun onEnable() {
        missingNoticeShown = false
        assets.reloadAll()
        checkMissingPacks()
    }

    /** 资源包缺失时只提示一次（启用时玩家可能还没进世界，进入世界后首个 tick 补提示）。 */
    private fun checkMissingPacks() {
        if (missingNoticeShown) return
        if (BlockDeltaPaths.hasModels()) {
            missingNoticeShown = true
            return
        }
        if (mc.thePlayer == null) return
        missingNoticeShown = true
        notifyMissingPacks()
    }

    /** 没有资源包时在聊天栏给出提示；点击提示可直接打开资源包存放目录。 */
    private fun notifyMissingPacks() {
        val folder = BlockDeltaPaths.modelDirectory().toFile()
        folder.mkdirs()
        val player = mc.thePlayer ?: return
        val message = ChatComponentText(
            "§8[§9§l${AirPlus.CLIENT_NAME}§8]§r §e未找到武器模型资源包，§a点击此处§e打开资源包文件夹。"
        )
        message.setChatStyle(
            ChatStyle()
                .setChatClickEvent(ClickEvent(ClickEvent.Action.OPEN_FILE, folder.absolutePath))
                .setChatHoverEvent(
                    HoverEvent(
                        HoverEvent.Action.SHOW_TEXT,
                        ChatComponentText("§7打开：${folder.absolutePath}")
                    )
                )
        )
        player.addChatMessage(message)
    }

    override fun onDisable() {
        resetMotion()
        assets.reloadAll()
    }

    private fun resetMotion() {
        animation.reset()
        PlayerMotionController.clear()
        posedPlayer = null
        displayedPose = null
        lastSwing = false
        lastDirectAttackTick = Int.MIN_VALUE
        inspectHeld = false
    }
}
