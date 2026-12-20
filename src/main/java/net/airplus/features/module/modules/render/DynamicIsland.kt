/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.render

import net.airplus.features.module.Module
import net.airplus.features.module.ModuleManager
import net.airplus.features.module.modules.music.MusicHub
import net.airplus.features.module.modules.player.Blink
import net.airplus.via.ViaOffhandBridge
import net.airplus.via.ViaOffhandState
import net.airplus.ui.font.Fonts
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.render.HudBlur
import net.airplus.utils.render.RenderUtils
import net.airplus.utils.render.RenderUtils.drawImage
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Gui
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.client.gui.inventory.GuiChest
import net.minecraft.client.network.NetworkPlayerInfo
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.RenderHelper.disableStandardItemLighting
import net.minecraft.client.renderer.RenderHelper.enableGUIStandardItemLighting
import net.minecraft.inventory.ContainerChest
import net.minecraft.inventory.Slot
import net.minecraft.item.ItemBlock
import net.minecraft.item.ItemStack
import net.minecraft.util.ResourceLocation
import org.lwjgl.input.Keyboard
import org.lwjgl.opengl.GL11.*
import java.awt.Color
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 灵动岛（Dynamic Island）
 *
 * 顶部居中的胶囊 / 面板，四个界面共用同一外壳做弹簧形变，箭头作为共享元素在界面之间移动：
 * - IDLE：代码绘制的 A + 顺时针环绕的拖尾箭头，右侧细线分出上下两行（客户端/玩家、
 *   FPS/延迟/服务器，图标用 Island Opai 样式位图）
 * - SCAFFOLD：箭头飞入进度条右端，随剩余方块减少向左推进（缓动）
 * - NOTIFY：模块开关通知（左侧 Opai 胶囊开关，箭头停靠在滑块中心并随开关左右移动、朝向同步）
 * - TABLIST：按住 TAB 显示其他玩家头像、名字与延迟
 *
 * 背景使用全局 HudBlur 模糊，每个界面独立背景色；外壳形变使用阻尼弹簧。
 */
// 已整体并入 Island 模块（"new" 风格），不再注册为独立模块；设置项已迁移至 Island
object DynamicIsland : MinecraftInstance {

    // ===== 设置：复用 Island 模块的共享设置，仅保留灵动岛专属项 =====
    private val clientName get() = Island.ClientName

    private val showTabList get() = Island.tabListCheck
    private val tabListMaxRows get() = Island.tabListMaxRows

    private val showScaffold get() = Island.isScaffold

    private val notifyCheck get() = Island.ModuleNotify
    private val notifyDuration get() = Island.notifyDuration
    private val notifyMax get() = Island.dynamicNotifyMax

    private val background get() = Island.backgroundColor
    private val accentColor get() = Island.accentColor

    private val blurCheck get() = Island.blurCheck
    private val shadowCheck get() = Island.ShadowCheck
    private val shadowRadius get() = Island.shadowRadiusValue
    private val shadowColor get() = Island.shadowColor

    private val panelRadius get() = Island.panelRadius
    private val topMargin get() = Island.dynamicTopMargin
    private val animSpeed get() = Island.dynamicAnimSpeed
    private val orbitSpeed get() = Island.dynamicOrbitSpeed
    private val trailLength get() = Island.dynamicTrailLength
    private val dotSize get() = Island.dynamicDotSize

    private val customIP get() = Island.customip
    private val ipText get() = Island.ip

    // ===== 界面状态 =====
    private enum class Screen { IDLE, SCAFFOLD, NOTIFY, TABLIST, BLINK, CHEST, GAPPLE, MUSIC }

    private class Notice(
        val moduleName: String,
        val displayName: String,
        var enabled: Boolean,
        var createTime: Long,
        var duration: Long,
        /** 胶囊开关滑块进度：0 = 关（左），1 = 开（右）。箭头跟随它左右移动。 */
        var knobAnim: Float
    ) {
        val slideTime: Long = createTime
    }

    private val notices = ArrayList<Notice>()
    private val prevModuleStates = HashMap<Module, Boolean>()

    private class TrailPoint(val x: Float, val y: Float, val time: Long)

    private var scaffoldModuleRef: Module? = null
    private var scaffold2ModuleRef: Module? = null
    private var scaffoldRefsResolved = false

    private var scaffoldMax = 0
    private var scaffoldWasActive = false
    private var animatedRemain = 1F

    // Blink 面板
    private val blinkModuleRef by lazy { ModuleManager.getModule("Blink") as? Blink }

    // Gapple 面板（进度目标由 Island 的进食进度计算提供）
    private var animatedGapple = 0F

    // 音乐面板进度（平滑跟随播放进度）
    private var animatedMusicProgress = 0F
    // 音乐歌词切换动画状态
    private var lastMusicLyric = ""
    private var lyricChangeTime = 0L

    private var screenWidth = 0

    // 外壳弹簧形变
    private var morphInit = false
    private var animX = 0F
    private var animY = 0F
    private var animW = 100F
    private var animH = 40F
    private var velX = 0F
    private var velY = 0F
    private var velW = 0F
    private var velH = 0F
    private var animRadius = 14F
    private var velRadius = 0F

    // 箭头（共享元素）
    private var arrowInit = false
    private var arrowX = 0F
    private var arrowY = 0F
    private var arrowAngle = 0F
    private var arrowModeKey = ""
    private var arrowTransStart = 0L
    private var arrowFromX = 0F
    private var arrowFromY = 0F
    private var trailPoints = ArrayList<TrailPoint>()

    private var orbitTime = 0F
    private var lastFrameNanos = 0L

    // ===== 常量 =====
    private val IDLE_HEIGHT = 28F
    private val LOGO_TEXT_X = 42F
    private val IDLE_LOGO_CX = 21F
    private val ORBIT_RADIUS = 10F
    private val ORBIT_DEG_PER_SEC = 150F
    private val ARROW_TRAVEL_MS = 260F
    private val SCAFFOLD_W = 176F
    private val SCAFFOLD_H = 40F
    private val BLINK_W = 176F
    private val BLINK_H = 40F
    private val GAPPLE_W = 190F
    private val GAPPLE_H = 40F
    private val MUSIC_W = 200F
    private val MUSIC_H = 40F
    private val CHEST_SLOT = 18F
    private val CHEST_GAP = 2F
    private val CHEST_PADDING = 12F
    private val CHEST_HEADER = 34F
    private val NOTIFY_ROW_H = 28F
    private val NOTIFY_PILL_W = 26F
    private val NOTIFY_PILL_H = 14F
    private val NOTIFY_PILL_MARGIN = 2F
    private val TABLIST_W = 202F
    private val TABLIST_ROW_H = 15F

    // Island Opai 样式位图图标
    private val fpsIcon = ResourceLocation("airplus/watermark_images/fps.png")
    private val pingIcon = ResourceLocation("airplus/watermark_images/ping3.png")
    private val gappleIcon = ResourceLocation("airplus/watermark_images/apple.png")

    private val foreground = Color(226, 230, 240)
    private val muted = Color(150, 156, 170)
    private val notifyArrowColor = Color(26, 29, 36)

    // 状态 / 延迟配色固定，不再暴露为设置
    private val enabledColor = Color(118, 222, 150)
    private val disabledColor = Color(240, 108, 108)
    private val pingGoodColor = Color(212, 216, 226)
    private val pingWarnColor = Color(255, 168, 74)
    private val pingBadColor = Color(244, 92, 92)

    // ===== 绘制入口 =====
    // 不再注册独立事件：仅在 Island 的 "new" 风格下由 Island.renderFrame 调用
    /** 每帧状态更新 + 绘制。由 Island 的 "new" 样式托管调用。 */
    fun renderFrame() {
        if (mc.thePlayer == null || mc.theWorld == null) return

        // 用自定义 TAB 列表替代原版：阻止原版覆盖层弹出（按住检测走 Keyboard）
        if (showTabList) {
            val key = mc.gameSettings.keyBindPlayerList.keyCode
            if (key > 0) mc.gameSettings.keyBindPlayerList.pressed = false
        }

        // 模块开关通知
        if (notifyCheck) {
            for (module in ModuleManager) {
                val prev = prevModuleStates[module]
                if (prev == null) {
                    prevModuleStates[module] = module.state
                    continue
                }
                if (prev != module.state) {
                    prevModuleStates[module] = module.state
                    pushNotice(module)
                }
            }
        }

        // Scaffold 方块基准快照：激活瞬间记录物品栏方块总量
        val active = showScaffold && scaffoldActive()
        if (active && !scaffoldWasActive) {
            scaffoldMax = inventoryBlockCount().coerceAtLeast(1)
            animatedRemain = 1F
        }
        if (!active) scaffoldMax = 0
        scaffoldWasActive = active

        // 开箱面板：静默箱没有 GuiScreen 时从 openContainer 取容器（与 Island 一致）
        val chestContainer = (mc.currentScreen as? GuiChest)?.inventorySlots
            ?: (mc.thePlayer?.openContainer as? ContainerChest)?.takeIf { mc.currentScreen == null }
        val chestSlots = if (chestContainer != null) {
            chestContainer.inventorySlots.filter { it.inventory != mc.thePlayer?.inventory }
        } else emptyList()
        val chestTitle = (chestContainer as? ContainerChest)
            ?.lowerChestInventory?.displayName?.formattedText?.trim().orEmpty()
            .ifEmpty { "Chest" }

        val sr = ScaledResolution(mc)
        screenWidth = sr.scaledWidth

        val nowMs = System.currentTimeMillis()
        val nowNanos = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0.016F
        else ((nowNanos - lastFrameNanos) / 1e9).toFloat().coerceIn(0.001F, 0.05F)
        lastFrameNanos = nowNanos
        orbitTime += dt * orbitSpeed

        notices.removeAll { nowMs - it.createTime > it.duration }
        // 最新的通知排在最上方；箭头始终停在第 0 行胶囊开关上
        val visibleNotices = notices.takeLast(notifyMax).reversed()

        // 胶囊滑块动画（箭头随滑块左右移动）
        val knobEase = 1F - exp(-15F * dt)
        for (n in visibleNotices) {
            n.knobAnim += ((if (n.enabled) 1F else 0F) - n.knobAnim) * knobEase
        }

        val tabDown = showTabList && isTabKeyDown()
        val players = if (tabDown) collectPlayers() else emptyList()
        val scaffoldOn = showScaffold && scaffoldActive()

        // 金苹果进食进度（Island 提供反射计算结果，这里做平滑）
        val gappleTarget = Island.getGappleEatingProgress()
        animatedGapple += (gappleTarget - animatedGapple) * (1F - exp(-10F * dt))
        animatedGapple = animatedGapple.coerceIn(0F, 1F)

        val chestOn = Island.ChestTheme && chestSlots.isNotEmpty()
        val gappleOn = Island.showGappleProgress && animatedGapple > 0.01F
        val blinkOn = Island.blinkPanelCheck && blinkModuleRef?.state == true
        val musicOn = MusicHub.isCurrentlyPlaying &&
            (MusicHub.currentLyricDisplay.isNotEmpty() || MusicHub.currentMusicName != "None")
        val musicProgressTarget = if (musicOn) MusicHub.progress.coerceIn(0F, 1F) else 0F
        animatedMusicProgress += (musicProgressTarget - animatedMusicProgress) * (1F - exp(-10F * dt))
        animatedMusicProgress = animatedMusicProgress.coerceIn(0F, 1F)
        val notifyOn = notifyCheck && visibleNotices.isNotEmpty()

        // 优先级：TAB 列表 > Scaffold > 开箱 > 金苹果 > Blink > 音乐 > 模块开关通知
        val screen = when {
            tabDown && players.isNotEmpty() -> Screen.TABLIST
            scaffoldOn -> Screen.SCAFFOLD
            chestOn -> Screen.CHEST
            gappleOn -> Screen.GAPPLE
            blinkOn -> Screen.BLINK
            musicOn -> Screen.MUSIC
            notifyOn -> Screen.NOTIFY
            else -> Screen.IDLE
        }

        // ---- 目标几何 ----
        val (targetW, targetH) = when (screen) {
            Screen.IDLE -> (LOGO_TEXT_X + idleContentWidth() + 12F) to IDLE_HEIGHT
            Screen.SCAFFOLD -> SCAFFOLD_W to SCAFFOLD_H
            Screen.BLINK -> BLINK_W to BLINK_H
            Screen.GAPPLE -> GAPPLE_W to GAPPLE_H
            Screen.MUSIC -> MUSIC_W to MUSIC_H
            Screen.CHEST -> {
                val rows = (chestSlots.size + 8) / 9
                (9 * CHEST_SLOT + 8 * CHEST_GAP + CHEST_PADDING * 2F) to
                        (CHEST_HEADER + rows * CHEST_SLOT + (rows - 1).coerceAtLeast(0) * CHEST_GAP + CHEST_PADDING)
            }
            Screen.NOTIFY -> max(150F, notifyContentWidth(visibleNotices)) to
                    (visibleNotices.size * NOTIFY_ROW_H + 8F)
            Screen.TABLIST -> TABLIST_W to (24F + players.size.coerceAtMost(tabListMaxRows) * TABLIST_ROW_H + 4F)
        }
        val targetX = (screenWidth - targetW) / 2F
        val targetY = topMargin.toFloat()

        // ---- 进度缓动 ----
        val remainTarget = if (scaffoldMax <= 0) 0F
        else (inventoryBlockCount().toFloat() / scaffoldMax.toFloat()).coerceIn(0F, 1F)
        animatedRemain += (remainTarget - animatedRemain) * (1F - exp(-8F * dt))

        // ---- 外壳弹簧 ----
        updateMorph(targetX, targetY, targetW, targetH, screen, dt)

        // ---- 箭头共享元素 ----
        updateArrow(screen, targetX, targetY, targetW, targetH, visibleNotices, nowMs, dt)

        // ---- 绘制 ----
        glPushMatrix()
        // 与 Island 一致：阴影层 alpha 低，避免残留 alpha test 把阴影整层丢弃
        val prevAlphaTest = glIsEnabled(GL_ALPHA_TEST)
        GlStateManager.enableAlpha()
        GlStateManager.disableAlpha()
        glEnable(GL_BLEND)
        glDisable(GL_TEXTURE_2D)
        GlStateManager.tryBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO)
        glEnable(GL_LINE_SMOOTH)
        glHint(GL_LINE_SMOOTH_HINT, GL_NICEST)

        drawShell(screen)

        // 内容按目标几何布局，由动画中的圆角外壳裁剪（同 Island 思路）
        try {
            Island.EmbeddedStencil.checkSetupFBO(mc.framebuffer)
            Island.EmbeddedStencil.write(false)
            RenderUtils.drawRoundedRect(animX, animY, animX + animW, animY + animH, Color.WHITE.rgb, animRadius)
            Island.EmbeddedStencil.erase(true)
            renderContent(screen, targetX, targetY, targetW, targetH, players, visibleNotices, chestSlots, chestTitle, nowMs)
        } catch (e: Exception) {
            Island.EmbeddedStencil.dispose()
            renderContent(screen, targetX, targetY, targetW, targetH, players, visibleNotices, chestSlots, chestTitle, nowMs)
        } finally {
            Island.EmbeddedStencil.dispose()
        }

        drawArrow(screen)

        glHint(GL_LINE_SMOOTH_HINT, GL_DONT_CARE)
        glDisable(GL_LINE_SMOOTH)
        glEnable(GL_TEXTURE_2D)
        glDisable(GL_BLEND)
        if (prevAlphaTest) {
            GlStateManager.disableAlpha()
            GlStateManager.enableAlpha()
        } else {
            GlStateManager.enableAlpha()
            GlStateManager.disableAlpha()
        }
        glPopMatrix()
    }

    /** Island 禁用时清理动画与通知状态（由 Island.onDisable 调用） */
    fun reset() {
        notices.clear()
        prevModuleStates.clear()
        morphInit = false
        arrowInit = false
        trailPoints.clear()
        scaffoldMax = 0
        scaffoldWasActive = false
        animatedRemain = 1F
        animatedGapple = 0F
        animatedMusicProgress = 0F
        lastMusicLyric = ""
        lyricChangeTime = 0L
        lastFrameNanos = 0L
    }

    // ===== 外壳 =====
    private fun updateMorph(
        targetX: Float, targetY: Float, targetW: Float, targetH: Float,
        screen: Screen, dt: Float
    ) {
        if (!morphInit) {
            animX = targetX
            animY = targetY
            animW = targetW
            animH = targetH
            animRadius = if (screen == Screen.IDLE) targetH / 2F else panelRadius.coerceAtMost(targetH / 2F)
            morphInit = true
            return
        }
        // 逐帧弹簧约以 60fps 为基准，用 dt 归一化保证不同帧率观感一致
        val scale = (dt * 60F).coerceIn(0.2F, 3F)
        val tension = 0.012F * animSpeed * scale
        val friction = (0.16F * scale).coerceIn(0.02F, 0.6F)

        fun step(cur: Float, vel: Float, target: Float): Pair<Float, Float> {
            val newVel = (vel + (target - cur) * tension) * (1F - friction)
            return (cur + newVel) to newVel
        }

        val (nx, vx) = step(animX, velX, targetX); animX = nx; velX = vx
        val (ny, vy) = step(animY, velY, targetY); animY = ny; velY = vy
        val (nw, vw) = step(animW, velW, targetW); animW = nw.coerceAtLeast(1F); velW = vw
        val (nh, vh) = step(animH, velH, targetH); animH = nh.coerceAtLeast(1F); velH = vh

        val radiusTarget = if (screen == Screen.IDLE) targetH / 2F
        else panelRadius.coerceAtMost(targetH / 2F)
        val (nr, vr) = step(animRadius, velRadius, radiusTarget)
        animRadius = nr.coerceIn(0F, animH / 2F)
        velRadius = vr
    }

    private fun drawShell(screen: Screen) {
        val x = animX
        val y = animY
        val w = animW
        val h = animH
        val radius = animRadius
        val bg = background

        try {
            Island.EmbeddedStencil.checkSetupFBO(mc.framebuffer)
            Island.EmbeddedStencil.write(false)
            RenderUtils.drawRoundedRect(x, y, x + w, y + h, Color.WHITE.rgb, radius)
            Island.EmbeddedStencil.erase(false)

            if (shadowCheck) {
                val steps = shadowRadius.toInt().coerceAtLeast(1)
                for (i in steps downTo 1) {
                    val alpha = (shadowColor.alpha * (1F - i.toFloat() / (steps + 1F)))
                        .toInt().coerceIn(1, shadowColor.alpha)
                    RenderUtils.drawRoundedRect(
                        x - i, y - i, x + w + i, y + h + i,
                        Color(shadowColor.red, shadowColor.green, shadowColor.blue, alpha).rgb,
                        radius + i
                    )
                }
            }

            Island.EmbeddedStencil.erase(true)
            if (blurCheck) {
                // 辉光跟随 Client 模块的全局 Glow
                HudBlur.blur(
                    x, y, x + w, y + h, radius,
                    RenderUtils.RoundedCorners.ALL
                )
            }

            RenderUtils.drawRoundedRect(x, y, x + w, y + h, bg.rgb, radius)
            glEnable(GL_BLEND)
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
            RenderUtils.drawRoundedBorderRect(
                x - 0.5F, y - 0.5F, x + w + 0.5F, y + h + 0.5F,
                0.5F,
                Color(0, 0, 0, 0).rgb,
                Color(255, 255, 255, 30).rgb,
                radius + 0.5F
            )
        } catch (e: Exception) {
            Island.EmbeddedStencil.dispose()
            RenderUtils.drawRoundedRect(x, y, x + w, y + h, bg.rgb, radius)
            glEnable(GL_BLEND)
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        } finally {
            Island.EmbeddedStencil.dispose()
        }
    }

    // ===== 内容分发 =====
    private fun renderContent(
        screen: Screen, x: Float, y: Float, w: Float, h: Float,
        players: List<NetworkPlayerInfo>, rows: List<Notice>, chestSlots: List<Slot>,
        chestTitle: String, nowMs: Long
    ) {
        when (screen) {
            Screen.IDLE -> renderIdle(x, y, w, h)
            Screen.SCAFFOLD -> renderScaffold(x, y, w, h)
            Screen.NOTIFY -> renderNotices(x, y, w, h, rows, nowMs)
            Screen.TABLIST -> renderTabList(x, y, w, h, players)
            Screen.BLINK -> renderBlink(x, y, w, h)
            Screen.GAPPLE -> renderGapple(x, y, w, h)
            Screen.CHEST -> renderChest(x, y, w, h, chestSlots, chestTitle)
            Screen.MUSIC -> renderMusic(x, y, w, h, nowMs)
        }
    }

    // ===== 默认界面 =====
    private fun renderIdle(x: Float, y: Float, w: Float, h: Float) {
        val font = Fonts.fontRegular30
        val cy = y + h / 2F

        // 左侧代码绘制的 A + 极淡轨道
        drawCircleOutline(x + IDLE_LOGO_CX, cy, ORBIT_RADIUS, Color(255, 255, 255, 16), 1F)
        drawLetterA(x + IDLE_LOGO_CX, cy, accentColor)

        val textX = x + LOGO_TEXT_X
        val textRight = x + w - 12F

        // 上下两行之间的白色细分隔线
        drawLine(textX, cy, textRight, cy, Color(255, 255, 255, 62), 1F)

        val topCy = y + h * 0.25F
        val bottomCy = y + h * 0.75F
        val topBase = topCy - font.visualLineHeight / 2F + 2.75F
        val bottomBase = bottomCy - font.visualLineHeight / 2F + 2.75F

        // 上半：客户端名 · 玩家名
        val sep = "  ·  "
        val sepW = font.getStringWidth(sep)
        var cx = textX
        font.drawString(clientName, cx, topBase, accentColor.rgb)
        cx += font.getStringWidth(clientName)
        font.drawString(sep, cx, topBase, muted.rgb)
        cx += sepW
        font.drawString(truncateText(mc.session.username, font, 120F), cx, topBase, foreground.rgb)

        // 下半：刷新率 / 延迟（Island Opai 样式位图图标）
        val fps = Minecraft.getDebugFPS()
        val ping = getSafePing()
        val pingCol = pingColor(ping)
        val icon = 10
        val iconY = (bottomCy - icon / 2F).toInt()
        cx = textX

        drawImage(fpsIcon, cx.toInt(), iconY, icon, icon, foreground)
        cx += icon + 4F
        font.drawString("${fps}FPS", cx, bottomBase, foreground.rgb)
        cx += font.getStringWidth("${fps}FPS")
        font.drawString(sep, cx, bottomBase, muted.rgb)
        cx += sepW
        drawImage(pingIcon, cx.toInt(), iconY, icon, icon, pingCol)
        cx += icon + 4F
        val pingText = if (ping < 0) "...ms" else "${ping}ms"
        font.drawString(pingText, cx, bottomBase, pingCol.rgb)
        cx += font.getStringWidth(pingText)
        font.drawString(" to ${serverLabel()}", cx, bottomBase, muted.rgb)
    }

    private fun idleContentWidth(): Float {
        val font = Fonts.fontRegular30
        val sepW = font.getStringWidth("  ·  ")
        val topW = font.getStringWidth(clientName).toFloat() +
                sepW +
                font.getStringWidth(truncateText(mc.session.username, font, 120F))

        // 用占位宽度计算，避免 FPS / 延迟数字每秒变动导致外壳抖动
        val bottomW = 10F + 4F +
                font.getStringWidth("0000FPS") +
                sepW +
                10F + 4F +
                font.getStringWidth("000ms") +
                font.getStringWidth(" to ${serverLabel()}")
        return max(topW, bottomW)
    }

    // ===== Scaffold 界面 =====
    private fun renderScaffold(x: Float, y: Float, w: Float, h: Float) {
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30
        val p = animatedRemain.coerceIn(0F, 1F)

        // 左侧方块瓦片 + 代码绘制立方体
        RenderUtils.drawRoundedRect(x + 6F, y + 6F, x + 30F, y + 30F, Color(255, 255, 255, 22).rgb, 7F)
        drawCube(x + 18F, y + 18F, 13F, accentColor)

        // 方块计数沿用 Island 的逻辑：只统计快捷栏（0..8）的方块
        val count = hotbarBlockCount()
        val textX = x + 36F
        val titleCy = y + 12F
        val detailCy = y + 24F
        titleFont.drawString(
            "Scaffold", textX,
            titleCy - titleFont.visualLineHeight / 2F + 2.75F, accentColor.rgb
        )
        font.drawString(
            "$count blocks left", textX,
            detailCy - font.visualLineHeight / 2F + 2.75F, foreground.rgb
        )

        // 右侧剩余百分比（跟随进度缓动）
        val percentText = "${(p * 100F).toInt()}%"
        font.drawString(
            percentText, x + w - 10F - font.getStringWidth(percentText),
            titleCy - font.visualLineHeight / 2F + 2.75F, muted.rgb
        )

        // 底部进度条：剩余越多越靠右
        val barLeft = x + 8F
        val barRight = x + w - 8F
        val barY = y + h - 6.5F
        val barH = 3F
        val barW = barRight - barLeft
        RenderUtils.drawRoundedRect(barLeft, barY, barRight, barY + barH, Color(255, 255, 255, 28).rgb, barH / 2F)
        if (p > 0.01F) {
            RenderUtils.drawRoundedRect(
                barLeft, barY, barLeft + barW * p, barY + barH,
                accentColor.rgb, barH / 2F
            )
            // 进度端点柔光，强化箭头「插入」的位置感
            drawCircleFilled(barLeft + barW * p, barY + barH / 2F, 3F, fade(accentColor, 0.45F))
        }
    }

    // ===== Blink 界面 =====
    private fun renderBlink(x: Float, y: Float, w: Float, h: Float) {
        val blink = blinkModuleRef ?: return
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30

        // 左侧暂停图标瓦片
        RenderUtils.drawRoundedRect(x + 6F, y + 6F, x + 30F, y + 30F, Color(255, 255, 255, 22).rgb, 7F)
        drawPauseIcon(x + 18F, y + 18F, accentColor)

        val seconds = blink.blinkTime() / 1000F
        val timeText = String.format("%.1fs", seconds)
        val textX = x + 36F
        val titleCy = y + 12F
        val detailCy = y + 24F
        titleFont.drawString(
            "Blink", textX,
            titleCy - titleFont.visualLineHeight / 2F + 2.75F, accentColor.rgb
        )
        font.drawString(
            if (blink.pulseEnabled()) "Pulse" else "Paused", textX,
            detailCy - font.visualLineHeight / 2F + 2.75F, foreground.rgb
        )
        font.drawString(
            timeText, x + w - 10F - font.getStringWidth(timeText),
            titleCy - titleFont.visualLineHeight / 2F + 2.75F, muted.rgb
        )

        // 底部 Pulse 充能进度（未开启 Pulse 时只画轨道）
        val barLeft = x + 8F
        val barRight = x + w - 8F
        val barY = y + h - 6.5F
        val barH = 3F
        RenderUtils.drawRoundedRect(barLeft, barY, barRight, barY + barH, Color(255, 255, 255, 28).rgb, barH / 2F)
        if (blink.pulseEnabled()) {
            val p = blink.pulseProgress().coerceIn(0F, 1F)
            if (p > 0.01F) {
                RenderUtils.drawRoundedRect(
                    barLeft, barY, barLeft + (barRight - barLeft) * p, barY + barH,
                    accentColor.rgb, barH / 2F
                )
            }
        }
    }

    // ===== 金苹果界面 =====
    private fun renderGapple(x: Float, y: Float, w: Float, h: Float) {
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30
        val p = animatedGapple.coerceIn(0F, 1F)

        RenderUtils.drawRoundedRect(x + 6F, y + 6F, x + 30F, y + 30F, Color(255, 255, 255, 22).rgb, 7F)
        // 位图图标依赖纹理，绘制前后显式切换（整体管线默认关闭纹理）
        GlStateManager.enableTexture2D()
        drawImage(gappleIcon, (x + 13F).toInt(), (y + 13F).toInt(), 10, 10, foreground)
        GlStateManager.disableTexture2D()

        val percentText = "${(p * 100F).toInt()}%"
        val textX = x + 36F
        val titleCy = y + 12F
        val detailCy = y + 24F
        titleFont.drawString(
            "Gapple", textX,
            titleCy - titleFont.visualLineHeight / 2F + 2.75F, accentColor.rgb
        )
        font.drawString(
            "Eating", textX,
            detailCy - font.visualLineHeight / 2F + 2.75F, foreground.rgb
        )
        font.drawString(
            percentText, x + w - 10F - font.getStringWidth(percentText),
            titleCy - titleFont.visualLineHeight / 2F + 2.75F, muted.rgb
        )

        // 底部进食进度
        val barLeft = x + 8F
        val barRight = x + w - 8F
        val barY = y + h - 6.5F
        val barH = 3F
        RenderUtils.drawRoundedRect(barLeft, barY, barRight, barY + barH, Color(255, 255, 255, 28).rgb, barH / 2F)
        if (p > 0.01F) {
            RenderUtils.drawRoundedRect(
                barLeft, barY, barLeft + (barRight - barLeft) * p, barY + barH,
                Island.gappleProgressTheme.rgb, barH / 2F
            )
        }
    }

    // ===== 音乐界面 =====
    // 按设计稿：200×40 胶囊，左侧 28×28 小圆角封面，右侧三行（歌名+歌手 / 歌词 / 进度条+白点）
    private fun renderMusic(x: Float, y: Float, w: Float, h: Float, nowMs: Long) {
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30
        val p = animatedMusicProgress.coerceIn(0F, 1F)

        val musicName = MusicHub.currentMusicName.let { if (it == "None" || it == "无") "" else it }
        val lyric = MusicHub.currentLyricDisplay
        val artist = MusicHub.currentArtist
        val displayTitle = musicName.ifEmpty { lyric.ifEmpty { "Music" } }

        // 布局常量（对应设计稿 CSS 变量）
        val padX = 9F
        val padY = 6F
        val coverSize = 28F
        val coverRadius = 5F
        val gap = 8F

        // 左侧方形专辑封面（小圆角，占位底 + 细描边）
        val coverX = x + padX
        val coverY = y + padY
        RenderUtils.drawRoundedRect(
            coverX, coverY, coverX + coverSize, coverY + coverSize,
            Color(accentColor.red, accentColor.green, accentColor.blue, 36).rgb, coverRadius
        )
        val coverTexture = Island.MusicCoverCache.get(MusicHub.currentCoverUrl)
        GlStateManager.enableTexture2D()
        if (coverTexture != null) {
            GlStateManager.color(1F, 1F, 1F, 1F)
            drawImage(coverTexture, coverX, coverY, coverSize.toInt(), coverSize.toInt(), Color.WHITE, coverRadius)
        } else {
            val iconSz = 17
            drawImage(
                ResourceLocation("airplus/watermark_images/music.png"),
                (coverX + (coverSize - iconSz) / 2F).toInt(),
                (coverY + (coverSize - iconSz) / 2F).toInt(),
                iconSz, iconSz, accentColor
            )
        }
        GlStateManager.disableTexture2D()
        GlStateManager.color(1F, 1F, 1F, 1F)
        RenderUtils.drawRoundedBorderRect(
            coverX, coverY, coverX + coverSize, coverY + coverSize,
            0.5F, Color(0, 0, 0, 0).rgb, Color(255, 255, 255, 16).rgb, coverRadius
        )

        // 右侧文本列：与封面等高（28px），歌名贴顶、歌词居中偏下、进度条贴底
        val metaLeft = coverX + coverSize + gap
        val metaRight = x + w - padX
        val metaTop = y + padY
        val metaW = (metaRight - metaLeft).coerceAtLeast(1F)
        val titleCy = metaTop + 5.5F
        val lyricCy = metaTop + 18F
        val barY = metaTop + 25F
        val barH = 3F

        // 歌名（主题色 + 柔光）· 歌手（半透明白，同行）
        val titleBase = titleCy - titleFont.visualLineHeight / 2F + 2.75F
        val nameText = truncateText(displayTitle, titleFont, metaW)
        val nameW = titleFont.getStringWidth(nameText).toFloat()
        drawGlowText(nameText, metaLeft, titleBase, accentColor)
        if (artist.isNotEmpty()) {
            val artistText = truncateText(" · $artist", titleFont, (metaRight - (metaLeft + nameW)).coerceAtLeast(0F))
            if (artistText.isNotEmpty()) {
                titleFont.drawString(artistText, metaLeft + nameW, titleBase, Color(255, 255, 255, 140).rgb)
            }
        }

        // 歌词行：切换时淡入 + 轻微上移（0.45s ease-out）
        if (lyric.isNotEmpty()) {
            if (lyric != lastMusicLyric) {
                lastMusicLyric = lyric
                lyricChangeTime = nowMs
            }
            val t = ((nowMs - lyricChangeTime) / 450F).coerceIn(0F, 1F)
            val eased = easeOutCubic(t)
            val lyricAlpha = (140F * eased).toInt().coerceIn(0, 255)
            val yOff = (1F - eased) * 3F
            font.drawString(
                truncateText(lyric, font, metaW),
                metaLeft, lyricCy - font.visualLineHeight / 2F + 2.75F + yOff,
                Color(255, 255, 255, lyricAlpha).rgb
            )
        } else {
            lastMusicLyric = ""
        }

        // 进度条（位于文本列内，不再是整条胶囊底部）
        val barLeft = metaLeft
        val barRight = metaRight
        val barRadius = barH / 2F
        RenderUtils.drawRoundedRect(barLeft, barY, barRight, barY + barH, Color(255, 255, 255, 41).rgb, barRadius)
        if (p > 0.005F) {
            val fillRight = barLeft + (barRight - barLeft) * p
            // 填充柔光
            RenderUtils.drawRoundedRect(
                barLeft, barY - 1F, fillRight, barY + barH + 1F,
                fade(accentColor, 0.22F).rgb, barRadius + 1F
            )
            RenderUtils.drawRoundedRect(barLeft, barY, fillRight, barY + barH, accentColor.rgb, barRadius)
        }
    }

    /** 带柔光的文字：先铺一圈低透明度主题色偏移字，再画主体 */
    private fun drawGlowText(text: String, x: Float, y: Float, color: Color) {
        if (text.isEmpty()) return
        val font = Fonts.fontSemibold35
        val glow = fade(color, 0.22F).rgb
        font.drawString(text, x - 0.6F, y, glow)
        font.drawString(text, x + 0.6F, y, glow)
        font.drawString(text, x, y - 0.5F, glow)
        font.drawString(text, x, y + 0.5F, glow)
        font.drawString(text, x, y, color.rgb)
    }

    // ===== 开箱界面 =====
    private fun renderChest(x: Float, y: Float, w: Float, h: Float, slots: List<Slot>, title: String) {
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30
        val headerCy = y + 16F
        val filled = slots.count { it.stack != null && it.stack.stackSize > 0 }

        // 左侧图标瓦片 + 手绘箱子图标
        RenderUtils.drawRoundedRect(
            x + CHEST_PADDING, headerCy - 7F, x + CHEST_PADDING + 14F, headerCy + 7F,
            Color(accentColor.red, accentColor.green, accentColor.blue, 40).rgb, 4.5F
        )
        drawChestIcon(x + CHEST_PADDING + 7F, headerCy, accentColor)

        // 右侧数量胶囊
        val pillText = "$filled / ${slots.size}"
        val pillTextW = font.getStringWidth(pillText).toFloat()
        val pillW = pillTextW + 12F
        val pillH = 14F
        val pillX = x + w - CHEST_PADDING - pillW
        val pillY = headerCy - pillH / 2F
        RenderUtils.drawRoundedRect(
            pillX, pillY, pillX + pillW, pillY + pillH,
            Color(accentColor.red, accentColor.green, accentColor.blue, 36).rgb, pillH / 2F
        )
        font.drawString(
            pillText, pillX + 6F,
            pillY + (pillH - font.visualLineHeight) / 2F + 2.2F, accentColor.rgb
        )

        // 标题（容器名）
        val titleX = x + CHEST_PADDING + 20F
        titleFont.drawString(
            truncateText(title, titleFont, (pillX - 8F - titleX).coerceAtLeast(0F)),
            titleX, headerCy - titleFont.visualLineHeight / 2F + 2.75F, foreground.rgb
        )

        // 头部与网格之间的细分隔线
        drawLine(x + CHEST_PADDING, y + 29F, x + w - CHEST_PADDING, y + 29F, Color(255, 255, 255, 22), 1F)

        val startX = x + CHEST_PADDING
        val startY = y + CHEST_HEADER
        slots.indices.forEach { i ->
            val sx = startX + (i % 9) * (CHEST_SLOT + CHEST_GAP)
            val sy = startY + (i / 9) * (CHEST_SLOT + CHEST_GAP)
            val occupied = slots[i].stack?.let { it.stackSize > 0 } == true
            val bg = if (occupied) {
                Color(accentColor.red, accentColor.green, accentColor.blue, 30)
            } else {
                Color(255, 255, 255, 14)
            }
            RenderUtils.drawRoundedRect(sx, sy, sx + CHEST_SLOT, sy + CHEST_SLOT, bg.rgb, 4F)
        }
        enableGUIStandardItemLighting()
        GlStateManager.enableTexture2D()
        try {
            slots.forEachIndexed { i, slot ->
                val stack = slot.stack ?: return@forEachIndexed
                val sx = startX + (i % 9) * (CHEST_SLOT + CHEST_GAP)
                val sy = startY + (i / 9) * (CHEST_SLOT + CHEST_GAP)
                val ix = (sx + 1F).toInt()
                val iy = (sy + 1F).toInt()
                mc.renderItem.renderItemAndEffectIntoGUI(stack, ix, iy)
                mc.renderItem.renderItemOverlays(mc.fontRendererObj, stack, ix, iy)
            }
        } finally {
            disableStandardItemLighting()
            GlStateManager.disableTexture2D()
            GlStateManager.color(1F, 1F, 1F, 1F)
        }
    }

    /** 开箱界面头部的手绘箱子图标 */
    private fun drawChestIcon(cx: Float, cy: Float, color: Color) {
        drawLines(color, 1.1F) {
            glBegin(GL_LINES)
            // 箱盖
            glVertex2f(cx - 4.5F, cy - 4F); glVertex2f(cx + 4.5F, cy - 4F)
            glVertex2f(cx - 4.5F, cy - 4F); glVertex2f(cx - 4.5F, cy - 1F)
            glVertex2f(cx + 4.5F, cy - 4F); glVertex2f(cx + 4.5F, cy - 1F)
            // 箱体
            glVertex2f(cx - 4.5F, cy - 1F); glVertex2f(cx + 4.5F, cy - 1F)
            glVertex2f(cx - 4.5F, cy + 4F); glVertex2f(cx + 4.5F, cy + 4F)
            glVertex2f(cx - 4.5F, cy - 1F); glVertex2f(cx - 4.5F, cy + 4F)
            glVertex2f(cx + 4.5F, cy - 1F); glVertex2f(cx + 4.5F, cy + 4F)
            // 锁扣
            glVertex2f(cx - 1F, cy - 1F); glVertex2f(cx - 1F, cy + 1F)
            glVertex2f(cx + 1F, cy - 1F); glVertex2f(cx + 1F, cy + 1F)
            glVertex2f(cx - 1F, cy + 1F); glVertex2f(cx + 1F, cy + 1F)
            glEnd()
        }
    }

    /** Blink 的暂停图标（两根圆角竖条） */
    private fun drawPauseIcon(cx: Float, cy: Float, color: Color) {
        RenderUtils.drawRoundedRect(cx - 3.5F, cy - 5F, cx - 1.5F, cy + 5F, color.rgb, 1F)
        RenderUtils.drawRoundedRect(cx + 1.5F, cy - 5F, cx + 3.5F, cy + 5F, color.rgb, 1F)
    }

    // ===== 通知界面 =====
    private fun notifyContentWidth(rows: List<Notice>): Float {
        if (rows.isEmpty()) return 150F
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30
        var contentW = 0F
        for (n in rows) {
            val titleW = titleFont.getStringWidth(n.displayName).toFloat()
            val stateW = font.getStringWidth(if (n.enabled) "Enabled" else "Disabled").toFloat()
            contentW = max(contentW, max(titleW, stateW))
        }
        return 10F + NOTIFY_PILL_W + 10F + contentW + 12F
    }

    private fun renderNotices(x: Float, y: Float, w: Float, h: Float, rows: List<Notice>, nowMs: Long) {
        if (rows.isEmpty()) return
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30

        rows.forEachIndexed { index, n ->
            val rowY = y + 4F + index * NOTIFY_ROW_H
            val cy = rowY + NOTIFY_ROW_H / 2F
            val enter = easeOutCubic(((nowMs - n.slideTime) / 220F).coerceIn(0F, 1F))
            val remain = ((n.createTime + n.duration - nowMs).toFloat() / n.duration.toFloat()).coerceIn(0F, 1F)
            val opacity = if (remain < 0.08F) (remain / 0.08F).coerceIn(0F, 1F) else 1F
            val stateCol = if (n.enabled) enabledColor else disabledColor
            val offset = (1F - enter) * 10F

            // 左侧 Island Opai 胶囊开关：滑块 + 圆角轨道，箭头会停靠在滑块中心
            drawTogglePill(x + 10F + offset, cy - NOTIFY_PILL_H / 2F, n.knobAnim, stateCol, opacity)

            val textX = x + 10F + NOTIFY_PILL_W + 10F + offset
            val titleBase = (rowY + 10F) - titleFont.visualLineHeight / 2F + 2.75F
            val stateBase = (rowY + 20F) - font.visualLineHeight / 2F + 2.75F
            titleFont.drawString(n.displayName, textX, titleBase, fade(foreground, opacity).rgb)
            font.drawString(
                if (n.enabled) "Enabled" else "Disabled",
                textX, stateBase, fade(stateCol, opacity).rgb
            )

            // 剩余时间细线（只铺在文字下方）
            val lineY = rowY + NOTIFY_ROW_H - 3.5F
            val lineLeft = textX
            val lineRight = x + w - 10F
            val lineW = (lineRight - lineLeft).coerceAtLeast(1F)
            RenderUtils.drawRoundedRect(lineLeft, lineY, lineRight, lineY + 1.2F, Color(255, 255, 255, 22).rgb, 0.6F)
            if (remain > 0.01F) {
                RenderUtils.drawRoundedRect(
                    lineLeft, lineY, lineLeft + lineW * remain, lineY + 1.2F,
                    fade(accentColor, opacity * 0.9F).rgb, 0.6F
                )
            }
        }
    }

    /** Island Opai 胶囊开关：轨道颜色随滑块平滑过渡，滑块为全圆角。 */
    private fun drawTogglePill(x: Float, y: Float, anim: Float, stateColor: Color, opacity: Float) {
        val t = anim.coerceIn(0F, 1F)
        val track = Color(
            (54 + (stateColor.red - 54) * t).toInt().coerceIn(0, 255),
            (58 + (stateColor.green - 58) * t).toInt().coerceIn(0, 255),
            (68 + (stateColor.blue - 68) * t).toInt().coerceIn(0, 255),
            255,
        )
        val h = NOTIFY_PILL_H
        RenderUtils.drawRoundedRect(x, y, x + NOTIFY_PILL_W, y + h, fade(track, opacity).rgb, h / 2F)

        val knob = h - NOTIFY_PILL_MARGIN * 2F
        val kx = x + knobbyX(t, knob)
        val knobColor = Color(
            (140 + 115 * t).toInt().coerceIn(0, 255),
            (144 + 111 * t).toInt().coerceIn(0, 255),
            (154 + 101 * t).toInt().coerceIn(0, 255),
            255,
        )
        RenderUtils.drawRoundedRect(
            kx, y + NOTIFY_PILL_MARGIN, kx + knob, y + NOTIFY_PILL_MARGIN + knob,
            fade(knobColor, opacity).rgb, knob / 2F
        )
    }

    /** 滑块在胶囊内的水平偏移（含外边距）。 */
    private fun knobbyX(anim: Float, knob: Float): Float =
        NOTIFY_PILL_MARGIN + (NOTIFY_PILL_W - NOTIFY_PILL_MARGIN * 2F - knob) * anim.coerceIn(0F, 1F)

    /** 第 [rowIndex] 行胶囊滑块中心（箭头停靠点）。 */
    private fun notifyKnobCenter(x: Float, y: Float, rowIndex: Int, anim: Float): Pair<Float, Float> {
        val rowY = y + 4F + rowIndex * NOTIFY_ROW_H
        val cy = rowY + NOTIFY_ROW_H / 2F
        val knob = NOTIFY_PILL_H - NOTIFY_PILL_MARGIN * 2F
        val kx = x + 10F + knobbyX(anim, knob)
        return (kx + knob / 2F) to cy
    }

    // ===== TabList 界面 =====
    private fun renderTabList(x: Float, y: Float, w: Float, h: Float, players: List<NetworkPlayerInfo>) {
        val titleFont = Fonts.fontSemibold35
        val font = Fonts.fontRegular30

        // 头部：轨道圆环（箭头环绕）+ 标题 + 人数
        val headerCy = y + 11F
        drawCircleOutline(x + 16F, headerCy, 3.8F, accentColor, 1.2F)
        titleFont.drawString(
            "Players", x + 26F,
            headerCy - titleFont.visualLineHeight / 2F + 2.75F, accentColor.rgb
        )
        val countText = "${players.size}"
        font.drawString(
            countText, x + w - 12F - font.getStringWidth(countText),
            headerCy - font.visualLineHeight / 2F + 2.75F, muted.rgb
        )
        // 标题下方的 action 色细线
        drawLine(x + 10F, y + 21F, x + w - 10F, y + 21F, fade(accentColor, 0.45F), 1F)

        val selfId = mc.thePlayer?.uniqueID
        var rowY = y + 24F
        for (p in players.take(tabListMaxRows)) {
            val rowCy = rowY + TABLIST_ROW_H / 2F
            // 皮肤头像（64x64 皮肤的脸部 8,8 区域 → 10x10）
            mc.textureManager.bindTexture(p.locationSkin)
            GlStateManager.color(1F, 1F, 1F, 1F)
            Gui.drawScaledCustomSizeModalRect(
                (x + 10F).toInt(), (rowY + 2F).toInt(),
                8F, 8F, 8, 8, 10, 10, 64F, 64F
            )

            val nameX = x + 24F
            val pingText = if (p.responseTime < 0) "..." else "${p.responseTime}ms"
            val pingW = font.getStringWidth(pingText)
            val nameRight = x + w - 12F - pingW - 8F
            val isSelf = p.gameProfile.id == selfId
            val baseName = mc.ingameGUI.tabList.getPlayerName(p)
            val name = if (isSelf) "$baseName (You)" else baseName
            font.drawString(
                truncateText(name, font, (nameRight - nameX).coerceAtLeast(0F)),
                nameX, rowCy - font.visualLineHeight / 2F + 2.75F,
                if (isSelf) accentColor.rgb else foreground.rgb
            )
            font.drawString(
                pingText, x + w - 12F - pingW,
                rowCy - font.visualLineHeight / 2F + 2.75F, pingColor(p.responseTime).rgb
            )
            rowY += TABLIST_ROW_H
        }
    }

    // ===== 箭头 =====
    private fun updateArrow(
        screen: Screen, tx: Float, ty: Float, tw: Float, th: Float,
        rows: List<Notice>, nowMs: Long, dt: Float
    ) {
        val orbitAngle = Math.toRadians(45.0) +
                orbitTime.toDouble() * Math.toRadians(ORBIT_DEG_PER_SEC.toDouble())
        val orbitSin = sin(orbitAngle).toFloat()
        val orbitCos = cos(orbitAngle).toFloat()

        var targetX = 0F
        var targetY = 0F
        var steadyAngle = 0F
        var centerX = 0F
        var centerY = 0F
        var radius = ORBIT_RADIUS
        var isOrbit = false

        when (screen) {
            Screen.IDLE -> {
                centerX = tx + IDLE_LOGO_CX
                centerY = ty + th / 2F
                radius = ORBIT_RADIUS
                targetX = centerX + orbitSin * radius
                targetY = centerY - orbitCos * radius
                steadyAngle = orbitAngle.toFloat()
                isOrbit = true
            }
            Screen.SCAFFOLD -> {
                val barLeft = tx + 8F
                val barRight = tx + tw - 8F
                targetX = barLeft + (barRight - barLeft) * animatedRemain.coerceIn(0F, 1F)
                targetY = ty + th - 5F // 底部进度条中心
                steadyAngle = PI.toFloat() // 插入进度条，指向左侧
            }
            Screen.NOTIFY -> {
                // 圆点停在胶囊开关滑块的圆形中心（不做环绕，避免偏离圆心）
                val knobAnim = rows.firstOrNull()?.knobAnim ?: 0F
                val (knobX, knobY) = notifyKnobCenter(tx, ty, 0, knobAnim)
                targetX = knobX
                targetY = knobY
                steadyAngle = 0F
                isOrbit = false
            }
            Screen.TABLIST -> {
                centerX = tx + 16F
                centerY = ty + 13F
                radius = 8F
                targetX = centerX + orbitSin * radius
                targetY = centerY - orbitCos * radius
                steadyAngle = orbitAngle.toFloat()
                isOrbit = true
            }
            Screen.BLINK -> {
                val blink = blinkModuleRef
                if (blink != null && blink.pulseEnabled()) {
                    val barLeft = tx + 8F
                    val barRight = tx + tw - 8F
                    targetX = barLeft + (barRight - barLeft) * blink.pulseProgress().coerceIn(0F, 1F)
                    targetY = ty + th - 5F
                    steadyAngle = PI.toFloat()
                } else {
                    targetX = tx + tw - 16F
                    targetY = ty + 12F
                    steadyAngle = 0F
                }
            }
            Screen.GAPPLE -> {
                val barLeft = tx + 8F
                val barRight = tx + tw - 8F
                targetX = barLeft + (barRight - barLeft) * animatedGapple.coerceIn(0F, 1F)
                targetY = ty + th - 5F
                steadyAngle = PI.toFloat()
            }
            Screen.CHEST -> {
                centerX = tx + CHEST_PADDING + 7F
                centerY = ty + 16F
                radius = 9.5F
                targetX = centerX + orbitSin * radius
                targetY = centerY - orbitCos * radius
                steadyAngle = orbitAngle.toFloat()
                isOrbit = true
            }
            Screen.MUSIC -> {
                // 白色小球停在文本列内进度条的进度端点
                val barLeft = tx + 9F + 28F + 8F
                val barRight = tx + tw - 9F
                targetX = barLeft + (barRight - barLeft) * animatedMusicProgress.coerceIn(0F, 1F)
                targetY = ty + 6F + 25F + 1.5F
                steadyAngle = PI.toFloat()
            }
        }

        this.orbitCenterX = centerX
        this.orbitCenterY = centerY
        this.arrowOrbitRadius = radius
        this.arrowIsOrbit = isOrbit
        this.arrowSteadyAngle = steadyAngle

        val modeKey = screen.name
        if (!arrowInit) {
            arrowInit = true
            arrowX = targetX
            arrowY = targetY
            arrowAngle = steadyAngle
            arrowModeKey = modeKey
            arrowTransStart = nowMs
            arrowTraveling = false
            trailPoints.clear()
            return
        }

        if (arrowModeKey != modeKey) {
            arrowModeKey = modeKey
            arrowFromX = arrowX
            arrowFromY = arrowY
            arrowTransStart = nowMs
            trailPoints.clear()
        }

        val t = ((nowMs - arrowTransStart) / ARROW_TRAVEL_MS).coerceIn(0F, 1F)
        val traveling = t < 1F
        arrowTraveling = traveling
        val eased = easeOutCubic(t)
        val oldX = arrowX
        val oldY = arrowY
        if (traveling) {
            arrowX = arrowFromX + (targetX - arrowFromX) * eased
            arrowY = arrowFromY + (targetY - arrowFromY) * eased
        } else if (screen == Screen.NOTIFY) {
            // 停靠胶囊后仍随滑块平滑左右移动
            val follow = 1F - exp(-22F * dt)
            arrowX += (targetX - arrowX) * follow
            arrowY += (targetY - arrowY) * follow
        } else {
            arrowX = targetX
            arrowY = targetY
        }

        // 朝向：过渡中沿运动方向，稳定后使用解析角（环绕切线 / 进度条向左 / 胶囊滑块方向）
        val desiredAngle = if (traveling) {
            val dx = arrowX - oldX
            val dy = arrowY - oldY
            if (sqrt(dx * dx + dy * dy) > 0.01F) atan2(dy, dx) else arrowAngle
        } else steadyAngle

        // 飞入胶囊后箭头改为深色，保证在白色滑块上清晰可见；音乐界面为白色小球
        arrowColor = when {
            screen == Screen.NOTIFY && !traveling -> notifyArrowColor
            screen == Screen.MUSIC -> Color.WHITE
            else -> accentColor
        }

        var diff = desiredAngle - arrowAngle
        diff = ((diff + PI.toFloat()) % (2F * PI.toFloat()) + 2F * PI.toFloat()) % (2F * PI.toFloat()) - PI.toFloat()
        arrowAngle += diff * (1F - exp(-16F * dt))

        // 拖尾采样：按时间窗口记录圆点轨迹（高帧率下逐帧采样会因轨迹太短而看不到拖尾）
        // 音乐界面的小球在进度条内移动，不绘制拖尾
        if (screen == Screen.MUSIC) {
            trailPoints.clear()
        } else {
            trailPoints.add(TrailPoint(arrowX, arrowY, nowMs))
            val trailWindowMs = (trailLength * 30F).coerceIn(120F, 2000F).toLong()
            while (trailPoints.size > 1 && nowMs - trailPoints[0].time > trailWindowMs) trailPoints.removeAt(0)
            while (trailPoints.size > 240) trailPoints.removeAt(0)
        }
    }

    // 当前帧箭头解析信息（drawArrow 使用）
    private var orbitCenterX = 0F
    private var orbitCenterY = 0F
    private var arrowOrbitRadius = ORBIT_RADIUS
    private var arrowIsOrbit = false
    private var arrowSteadyAngle = 0F
    private var arrowTraveling = false
    private var arrowColor = accentColor

    private fun drawArrow(screen: Screen) {
        val color = arrowColor
        if (trailPoints.size >= 2 && trailPathLength() > 2F) {
            drawTrailRibbon(trailPoints, color)
        }
        // 圆点主体（外发光 + 实心），替代原箭头；尺寸由 Island 的 Dot-Size 控制
        val radius = dotSize * when (screen) {
            Screen.NOTIFY -> 0.75F
            Screen.MUSIC -> 0.875F // 默认 Dot-Size=4 时直径 7px，对应设计稿
            else -> 1F
        }
        if (screen == Screen.MUSIC) {
            // 白色小球 + 主题色光晕，播放时缓慢呼吸
            val breath = if (MusicHub.isCurrentlyPlaying) {
                (sin((System.nanoTime() / 1e9 * (2.0 * PI / 2.8))).toFloat() * 0.5F + 0.5F)
            } else 0F
            drawCircleFilled(arrowX, arrowY, radius * 2.9F, fade(accentColor, 0.14F + 0.10F * breath))
            drawCircleFilled(arrowX, arrowY, radius * 1.9F, fade(accentColor, 0.36F + 0.18F * breath))
            drawCircleFilled(arrowX, arrowY, radius + 0.8F, Color(0, 0, 0, 72))
            drawCircleFilled(arrowX, arrowY, radius, Color.WHITE)
        } else {
            drawDot(arrowX, arrowY, radius, color)
            if (screen == Screen.SCAFFOLD) {
                // 落点在进度条上时补一个柔光点，强化「插入」感
                drawCircleFilled(arrowX, arrowY, dotSize * 0.5F, fade(color, 0.65F))
            }
        }
    }

    /** 拖尾采样点总长度，静止时接近 0，用于跳过退化拖尾 */
    private fun trailPathLength(): Float {
        if (trailPoints.size < 2) return 0F
        var total = 0F
        for (i in 1 until trailPoints.size) {
            val a = trailPoints[i - 1]
            val b = trailPoints[i]
            val dx = b.x - a.x
            val dy = b.y - a.y
            total += sqrt(dx * dx + dy * dy)
        }
        return total
    }

    private fun drawDot(cx: Float, cy: Float, radius: Float, color: Color) {
        drawCircleFilled(cx, cy, radius * 2.1F, fade(color, 0.16F))
        drawCircleFilled(cx, cy, radius, color)
    }

    private fun drawTrailRibbon(points: List<TrailPoint>, color: Color) {
        if (points.size < 2) return
        val r = color.red / 255F
        val g = color.green / 255F
        val b = color.blue / 255F

        glPushMatrix()
        GlStateManager.enableBlend()
        GlStateManager.disableTexture2D()
        GlStateManager.tryBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO)
        val cullEnabled = glIsEnabled(GL_CULL_FACE)
        glDisable(GL_CULL_FACE)

        // 先铺一层更宽的淡光晕，再叠主体，让拖尾在深色背景上更明显
        drawTrailStrip(points, r, g, b, widthScale = 2.2F, alphaScale = 0.22F)
        drawTrailStrip(points, r, g, b, widthScale = 1F, alphaScale = 1F)

        if (cullEnabled) glEnable(GL_CULL_FACE)
        GlStateManager.enableTexture2D()
        GlStateManager.disableBlend()
        resetColorCache()
        glPopMatrix()
    }

    private fun drawTrailStrip(
        points: List<TrailPoint>, r: Float, g: Float, b: Float,
        widthScale: Float, alphaScale: Float
    ) {
        glBegin(GL_TRIANGLE_STRIP)
        for (i in points.indices) {
            val p = points[i]
            val prev = points[max(0, i - 1)]
            val next = points[min(points.size - 1, i + 1)]
            var tx = next.x - prev.x
            var ty = next.y - prev.y
            val len = sqrt(tx * tx + ty * ty).coerceAtLeast(0.0001F)
            tx /= len
            ty /= len
            val nx = -ty
            val ny = tx
            val t = if (points.size <= 1) 1F else i.toFloat() / (points.size - 1F)
            // 拖尾宽度跟随 Dot-Size 缩放，小球变大时拖尾同步变粗
            val halfWidth = (0.3F + 2.0F * t) * widthScale * (dotSize / 4F)
            val taper = Math.pow(t.toDouble(), 1.25).toFloat()
            val alpha = (205F * taper / 255F).coerceIn(0F, 1F) * alphaScale

            glColor4f(r, g, b, alpha)
            glVertex2f(p.x + nx * halfWidth, p.y + ny * halfWidth)
            glColor4f(r, g, b, alpha)
            glVertex2f(p.x - nx * halfWidth, p.y - ny * halfWidth)
        }
        glEnd()
    }

    private fun drawArrowHead(x: Float, y: Float, angle: Float, color: Color, scale: Float = 1F) {
        val dirX = cos(angle)
        val dirY = sin(angle)
        val perpX = -dirY
        val perpY = dirX
        val back = 8F * scale
        val half = 4.5F * scale

        glPushMatrix()
        GlStateManager.enableBlend()
        GlStateManager.disableTexture2D()
        GlStateManager.tryBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO)
        // GUI 正交投影会翻转顶点绕序，不关剔除时三角形会被当作背面剔除（箭头不可见的根因）
        val cullEnabled = glIsEnabled(GL_CULL_FACE)
        glDisable(GL_CULL_FACE)

        // 外层柔光
        drawDart(x, y, dirX, dirY, perpX, perpY, back * 1.5F, half * 1.5F, fade(color, 0.16F))
        // 主体：尾部内凹的燕尾箭头
        drawDart(x, y, dirX, dirY, perpX, perpY, back, half, color)

        if (cullEnabled) glEnable(GL_CULL_FACE)
        GlStateManager.enableTexture2D()
        GlStateManager.disableBlend()
        resetColorCache()
        glPopMatrix()
    }

    private fun drawDart(
        x: Float, y: Float, dirX: Float, dirY: Float, perpX: Float, perpY: Float,
        back: Float, half: Float, color: Color
    ) {
        val notch = back * 0.55F
        GlStateManager.color(color.red / 255F, color.green / 255F, color.blue / 255F, color.alpha / 255F)
        glBegin(GL_TRIANGLE_FAN)
        glVertex2f(x, y)
        glVertex2f(x - dirX * back + perpX * half, y - dirY * back + perpY * half)
        glVertex2f(x - dirX * notch, y - dirY * notch)
        glVertex2f(x - dirX * back - perpX * half, y - dirY * back - perpY * half)
        glEnd()
    }

    // ===== 代码绘制图元 =====
    private fun drawLetterA(cx: Float, cy: Float, color: Color) {
        val h = 7.4F
        val w = 6.1F
        drawLines(color, 2.0F) {
            glBegin(GL_LINES)
            glVertex2f(cx - w, cy + h)
            glVertex2f(cx, cy - h)
            glVertex2f(cx, cy - h)
            glVertex2f(cx + w, cy + h)
            glVertex2f(cx - w * 0.52F, cy + h * 0.22F)
            glVertex2f(cx + w * 0.52F, cy + h * 0.22F)
            glEnd()
        }
    }

    private fun drawCube(cx: Float, cy: Float, size: Float, color: Color) {
        val half = size * 0.5F
        val top = cy - half
        val bottom = cy + half
        val left = cx - half * 0.9F
        val right = cx + half * 0.9F
        val shoulder = cy - half * 0.5F
        val lower = cy + half * 0.5F
        drawLines(color, 1.1F) {
            glBegin(GL_LINES)
            // 顶面菱形
            glVertex2f(cx, top); glVertex2f(right, shoulder)
            glVertex2f(right, shoulder); glVertex2f(cx, cy)
            glVertex2f(cx, cy); glVertex2f(left, shoulder)
            glVertex2f(left, shoulder); glVertex2f(cx, top)
            // 侧棱与中棱
            glVertex2f(left, shoulder); glVertex2f(left, lower)
            glVertex2f(left, lower); glVertex2f(cx, bottom)
            glVertex2f(cx, bottom); glVertex2f(right, lower)
            glVertex2f(right, lower); glVertex2f(right, shoulder)
            glVertex2f(cx, cy); glVertex2f(cx, bottom)
            glEnd()
        }
    }

    private fun drawCircleOutline(cx: Float, cy: Float, radius: Float, color: Color, width: Float) {
        if (radius <= 0F) return
        drawLines(color, width) {
            glBegin(GL_LINE_LOOP)
            for (i in 0 until 24) {
                val a = i / 24.0 * Math.PI * 2.0
                glVertex2f(cx + (cos(a) * radius).toFloat(), cy + (sin(a) * radius).toFloat())
            }
            glEnd()
        }
    }

    private fun drawCircleFilled(cx: Float, cy: Float, radius: Float, color: Color) {
        if (radius <= 0F) return
        glPushMatrix()
        GlStateManager.enableBlend()
        GlStateManager.disableTexture2D()
        GlStateManager.tryBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO)
        GlStateManager.color(color.red / 255F, color.green / 255F, color.blue / 255F, color.alpha / 255F)
        val cullEnabled = glIsEnabled(GL_CULL_FACE)
        glDisable(GL_CULL_FACE)
        glBegin(GL_TRIANGLE_FAN)
        glVertex2f(cx, cy)
        for (i in 0..24) {
            val a = i / 24.0 * Math.PI * 2.0
            glVertex2f(cx + (cos(a) * radius).toFloat(), cy + (sin(a) * radius).toFloat())
        }
        glEnd()
        if (cullEnabled) glEnable(GL_CULL_FACE)
        GlStateManager.enableTexture2D()
        GlStateManager.disableBlend()
        resetColorCache()
        glPopMatrix()
    }

    private inline fun drawLines(color: Color, width: Float, body: () -> Unit) {
        glPushMatrix()
        GlStateManager.enableBlend()
        GlStateManager.disableTexture2D()
        GlStateManager.tryBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO)
        GlStateManager.color(color.red / 255F, color.green / 255F, color.blue / 255F, color.alpha / 255F)
        glEnable(GL_LINE_SMOOTH)
        glHint(GL_LINE_SMOOTH_HINT, GL_NICEST)
        glLineWidth(width)
        body()
        glLineWidth(1F)
        glDisable(GL_LINE_SMOOTH)
        GlStateManager.enableTexture2D()
        GlStateManager.disableBlend()
        resetColorCache()
        glPopMatrix()
    }

    /** 裸 glColor4f 之后同步 GlStateManager 缓存，避免后续守卫式颜色恢复被静默跳过 */
    private fun resetColorCache() {
        GlStateManager.color(0F, 0F, 0F, 0F)
        GlStateManager.color(1F, 1F, 1F, 1F)
    }

    // ===== 工具 =====
    private fun getSafePing(): Int = mc.netHandler?.getPlayerInfo(mc.thePlayer?.uniqueID)?.responseTime ?: 0

    private fun pingColor(ping: Int): Color = when {
        ping < 0 -> muted
        ping > 250 -> pingBadColor
        ping > 120 -> pingWarnColor
        else -> pingGoodColor
    }

    private fun serverLabel(): String = when {
        mc.isSingleplayer -> "singleplayer"
        customIP && ipText.isNotBlank() -> ipText
        else -> mc.currentServerData?.serverIP ?: "multiplayer"
    }

    private fun isTabKeyDown(): Boolean {
        val key = mc.gameSettings.keyBindPlayerList.keyCode
        return key > 0 && Keyboard.isKeyDown(key)
    }

    private fun collectPlayers(): List<NetworkPlayerInfo> {
        val handler = mc.netHandler ?: return emptyList()
        return handler.playerInfoMap
            .filter { it.gameProfile.name != null }
            .sortedBy { it.gameProfile.name.lowercase() }
    }

    private fun scaffoldActive(): Boolean {
        if (!scaffoldRefsResolved) {
            scaffoldModuleRef = ModuleManager.getModule("Scaffold")
            scaffold2ModuleRef = ModuleManager.getModule("Scaffold2")
            scaffoldRefsResolved = true
        }
        return scaffoldModuleRef?.state == true || scaffold2ModuleRef?.state == true
    }

    /** 副手槽位（Via 现代连接）中的方块数量 */
    private fun offhandBlockCount(): Int {
        val player = mc.thePlayer ?: return 0
        if (!ViaOffhandBridge.active()) return 0
        val stack = ViaOffhandState.get(player) ?: return 0
        return if (stack.item is ItemBlock && stack.stackSize > 0) stack.stackSize else 0
    }

    /** 快捷栏（0..8）+ 副手可用方块总数，与 Island 的 Scaffold 计数一致 */
    private fun hotbarBlockCount(): Int = (0..8).sumOf { slot ->
        val stack = mc.thePlayer?.inventory?.getStackInSlot(slot)
        if (stack != null && stack.item is ItemBlock) stack.stackSize else 0
    } + offhandBlockCount()

    private fun inventoryBlockCount(): Int = (0..35).sumOf { slot ->
        val stack = mc.thePlayer?.inventory?.getStackInSlot(slot)
        if (stack != null && stack.item is ItemBlock) stack.stackSize else 0
    } + offhandBlockCount()

    private fun pushNotice(module: Module) {
        val existing = notices.find { it.moduleName == module.name }
        val now = System.currentTimeMillis()
        val duration = notifyDuration.toLong()
        if (existing != null) {
            existing.enabled = module.state
            existing.createTime = now
            existing.duration = duration
            notices.remove(existing)
            notices.add(existing)
        } else {
            // 从开关前的状态滑到新状态：箭头随滑块一起运动
            notices.add(
                Notice(module.name, module.spacedName, module.state, now, duration, if (module.state) 0F else 1F)
            )
        }
        while (notices.size > 6) notices.removeAt(0)
    }

    private fun truncateText(text: String, font: net.airplus.ui.font.GameFontRenderer, maxWidth: Float): String {
        if (maxWidth <= 0F) return ""
        if (font.getStringWidth(text).toFloat() <= maxWidth) return text
        var truncated = text
        while (font.getStringWidth("$truncated\u2026").toFloat() > maxWidth && truncated.isNotEmpty()) {
            truncated = truncated.dropLast(1)
        }
        return if (truncated.isNotEmpty()) "$truncated\u2026" else ""
    }

    private fun fade(color: Color, opacity: Float): Color =
        Color(
            color.red, color.green, color.blue,
            (color.alpha * opacity.coerceIn(0F, 1F)).toInt().coerceIn(0, 255)
        )

    private fun easeOutCubic(t: Float): Float {
        val x = t.coerceIn(0F, 1F)
        return 1F - (1F - x) * (1F - x) * (1F - x)
    }

    private fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, color: Color, width: Float) {
        drawLines(color, width) {
            glBegin(GL_LINES)
            glVertex2f(x1, y1)
            glVertex2f(x2, y2)
            glEnd()
        }
    }
}
