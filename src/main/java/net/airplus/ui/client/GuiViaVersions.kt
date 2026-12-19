/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.ui.client

import net.airplus.ui.font.Fonts
import net.airplus.ui.font.GameFontRenderer
import net.airplus.utils.render.HudBlur
import net.airplus.utils.render.RenderUtils
import net.airplus.utils.ui.AbstractScreen
import net.airplus.via.ViaClient
import net.airplus.via.ViaSettings
import net.airplus.via.ViaUi
import net.minecraft.client.gui.GuiScreen
import net.minecraft.client.gui.ScaledResolution
import org.lwjgl.input.Keyboard
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.GL11
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * 跨版本选择界面（极简毛玻璃版）。
 *
 * 视觉只由「整屏 blur + 半透明遮罩」构成：没有面板实底、渐变、外阴影，
 * 标题 / 快捷入口 / 版本胶囊 / 底栏直接浮在模糊画面上；所有可点击元素统一 2px 白色描边。
 * 选中的版本通过 [ViaUi.setGlobal] 写入 config/AirPlus/via.json，并通知服务器列表重新 ping。
 * 版本列表由 ViaVersion 异步加载，加载完成后界面会自动重建，无需手动刷新。
 */
class GuiViaVersions @JvmOverloads constructor(
    private val prevGui: GuiScreen,
    private val serverAddress: String? = null
) : AbstractScreen() {

    private companion object {
        const val FOLLOW = "__follow__"
        const val PILL_H = 24f
        const val PILL_GAP = 7f
        const val SECTION_TITLE_H = 23f
        const val SECTION_GAP = 16f
        const val RADIUS = 7f
        const val QUICK_H = 30f
        const val HEADER_TOP = 26f
        const val QUICK_TOP = 82f
        const val CONTENT_TOP = 140f
        const val FOOTER_H = 66f
        const val SIDE_MARGIN = 34f
        const val MAX_CONTENT_W = 640f
        const val BORDER = 2f

        val TEXT = 0xFFF2F4F8.toInt()
        val TEXT_SOFT = 0xFFC6CDD9.toInt()
        val TEXT_MUTED = 0xFF8E97A7.toInt()
        val OK_GREEN = 0xFF6BD6A0.toInt()
        val WARN_AMBER = 0xFFE6B45C.toInt()
        val FAIL_RED = 0xFFE47575.toInt()

        /** 多人游戏界面按钮上的当前版本文本。 */
        @JvmStatic
        fun currentLabel(): String = formatChoice(ViaSettings.global())

        /** 多人游戏界面按钮上的版本文本：选中服务器有单独设置时显示它的版本。 */
        @JvmStatic
        fun labelFor(address: String?): String {
            if (address != null) {
                val own = ViaSettings.override(address)
                if (own != null) return formatChoice(own)
            }
            return currentLabel()
        }

        private fun formatChoice(choice: String): String = when {
            ViaSettings.AUTO.equals(choice, ignoreCase = true) -> "Auto"
            ViaSettings.NATIVE.equals(choice, ignoreCase = true) -> "1.8.9"
            else -> choice
        }
    }

    /** 一个可点击的版本胶囊；x/y/w 由 [rebuild] 在无滚动状态下算好，绘制/命中时统一减去 scroll。 */
    private class Entry(val choice: String, val label: String, val detail: String) {
        var x = 0f
        var y = 0f
        var w = 0f
    }

    private class Section(val title: String, val entries: MutableList<Entry>) {
        var titleY = 0f
    }

    private var contentLeft = 0f
    private var contentRight = 0f
    private var contentTop = 0f
    private var contentBottom = 0f

    private var sections = listOf<Section>()
    private var quickEntries = listOf<Entry>()
    private var backRect = FloatArray(4)
    private var refreshRect = FloatArray(4)

    private var scroll = 0f
    private var scrollTarget = 0f
    private var maxScroll = 0f
    private var contentHeight = 0f

    private var openAnim = 0f
    private var backHover = 0f
    private var refreshHover = 0f
    private val hoverAnims = HashMap<String, Float>()

    private var lastVersionCount = -1
    private var hoveredInfo: String? = null

    override fun initGui() {
        val sr = ScaledResolution(mc)
        width = sr.scaledWidth
        height = sr.scaledHeight
        layout()
        lastVersionCount = ViaUi.versionCount()
        rebuild()
    }

    /** 无卡片布局：内容在模糊背景上居中排布，超宽屏限制最大宽度避免列表散开。 */
    private fun layout() {
        val contentW = min(MAX_CONTENT_W, width - SIDE_MARGIN * 2f)
        contentLeft = width / 2f - contentW / 2f
        contentRight = contentLeft + contentW
        contentTop = CONTENT_TOP
        contentBottom = max(contentTop + 30f, height - FOOTER_H)

        refreshRect = floatArrayOf(contentRight - 62f, HEADER_TOP - 3f, 62f, 26f)
        backRect = floatArrayOf(contentRight - 86f, height - 56f, 86f, 28f)

        quickEntries = if (serverAddress != null) listOf(
            Entry(FOLLOW, "跟随全局", "移除该服务器的单独设置，使用全局版本"),
            Entry(ViaSettings.AUTO, "自动选择", "按服务器实际版本自动协商"),
            Entry(ViaSettings.NATIVE, "1.8 原生", "不经过任何版本转换")
        ) else listOf(
            Entry(ViaSettings.AUTO, "自动选择", "按服务器实际版本自动协商"),
            Entry(ViaSettings.NATIVE, "1.8 原生", "不经过任何版本转换")
        )
        var quickX = contentLeft
        val gap = 10f
        val each = max((contentW - gap * (quickEntries.size - 1)) / quickEntries.size, 92f)
        for (entry in quickEntries) {
            entry.w = min(Fonts.fontRegular30.getStringWidth(entry.label) + 44f, each)
            entry.x = quickX
            entry.y = QUICK_TOP
            quickX += entry.w + gap
        }
    }

    /** 读取 ViaUi 的分组快照并重新排版（版本列表还没加载时 sections 为空，由绘制阶段显示状态）。 */
    private fun rebuild() {
        val groups: Map<String, List<ViaUi.Choice>> = ViaUi.versionGroups()
        sections = groups.entries.mapNotNull { (title, choices) ->
            if (choices.isEmpty()) null
            else Section(title, choices.map { Entry(it.choice, it.label, it.detail) }.toMutableList())
        }

        val innerW = max(contentRight - contentLeft, 40f)
        var cy = contentTop
        for (section in sections) {
            section.titleY = cy
            cy += SECTION_TITLE_H

            var cx = contentLeft
            var firstInRow = true
            for (entry in section.entries) {
                entry.w = min(Fonts.fontRegular30.getStringWidth(entry.label) + 22f, innerW)
                if (!firstInRow && cx + entry.w > contentRight) {
                    cx = contentLeft
                    cy += PILL_H + PILL_GAP
                }
                entry.x = cx
                entry.y = cy
                cx += entry.w + PILL_GAP
                firstInRow = false
            }
            cy += PILL_H + SECTION_GAP
        }

        contentHeight = max(cy - contentTop - SECTION_GAP, 0f)
        maxScroll = max(contentHeight - (contentBottom - contentTop), 0f)
        scroll = scroll.coerceIn(0f, maxScroll)
        scrollTarget = scrollTarget.coerceIn(0f, maxScroll)
        lastVersionCount = ViaUi.versionCount()
    }

    override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
        val sr = ScaledResolution(mc)
        width = sr.scaledWidth
        height = sr.scaledHeight

        // 窗口尺寸变化 / ViaVersion 加载完成后自动重排
        if (ViaUi.versionCount() != lastVersionCount) {
            layout()
            rebuild()
        }

        val dt = RenderUtils.deltaTime.toFloat()
        val hoverStep = if (dt > 0f) (1f - exp(-dt / 55f)).coerceIn(0.1f, 0.6f) else 0.3f
        openAnim += (1f - openAnim) * if (dt > 0f) (1f - exp(-dt / 90f)).coerceIn(0.08f, 0.5f) else 0.25f

        drawBackdrop()

        // 滚动平滑（时间无关的指数逼近）
        if (dt > 0f) {
            val smooth = (1f - exp(-dt / 70f)).coerceIn(0.08f, 0.5f)
            scroll += (scrollTarget - scroll) * smooth
            if (abs(scrollTarget - scroll) < 0.4f) scroll = scrollTarget
        } else {
            scroll = scrollTarget
        }

        val serverChoice = serverAddress?.let { ViaSettings.override(it) }
        val activeChoice = when {
            serverAddress == null -> ViaSettings.global()
            serverChoice != null -> serverChoice
            else -> FOLLOW
        }
        // 列表里高亮实际生效的版本：单独设置为空时高亮全局版本
        val listChoice = if (serverAddress == null) activeChoice else (serverChoice ?: ViaSettings.global())
        hoveredInfo = null
        drawHeader(mouseX, mouseY, hoverStep)
        drawQuickEntries(activeChoice, mouseX, mouseY, hoverStep)
        drawContent(listChoice, mouseX, mouseY, hoverStep)
        drawScrollbar()
        drawFooter(mouseX, mouseY, hoverStep)

        super.drawScreen(mouseX, mouseY, partialTicks)
    }

    // ------------------------------------------------------------------ 背景

    /**
     * 背景：先每帧整屏铺满一次底色（覆盖上一帧残留像素），再做整屏 blur + 半透明遮罩。
     * 不铺满直接 blur 会把上一帧的界面一起模糊进来，滚动/悬停时形成拖影（运动模糊）。
     */
    private fun drawBackdrop() {
        drawBackground(0)
        HudBlur.advanceFrame()
        HudBlur.blur(0f, 0f, width.toFloat(), height.toFloat())
        RenderUtils.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fade(0x590A0C11))
    }

    // ------------------------------------------------------------------ 头部

    private fun drawHeader(mouseX: Int, mouseY: Int, hoverStep: Float) {
        Fonts.fontSemibold40.drawString("跨版本", contentLeft, HEADER_TOP, fade(TEXT))
        val titleW = Fonts.fontSemibold40.getStringWidth("跨版本").toFloat()
        val subtitle = if (serverAddress != null) {
            "服务器 ${serverAddress} 的单独版本 · 全局：${ViaUi.globalLabel()}"
        } else {
            "让 1.8.9 客户端连接其它版本服务器"
        }
        Fonts.fontRegular30.drawString(
            fit(subtitle, Fonts.fontRegular30, contentRight - contentLeft - 70f),
            contentLeft, HEADER_TOP + 27f, fade(TEXT_MUTED)
        )

        // 标题右侧：Via 状态点 + 状态文字（窄屏只保留状态点）
        val (dotColor, rawStatus) = viaStatus()
        val statusX = contentLeft + titleW + 14f
        val statusMaxW = refreshRect[0] - statusX - 16f
        if (statusMaxW >= 76f) {
            RenderUtils.drawRoundedRect(
                statusX, HEADER_TOP + 10f, statusX + 5f, HEADER_TOP + 15f, fade(dotColor), 2.5f
            )
            Fonts.fontRegular30.drawString(
                fit(rawStatus, Fonts.fontRegular30, statusMaxW), statusX + 10f, HEADER_TOP + 8f, fade(TEXT_MUTED)
            )
        }

        refreshHover += ((if (hit(refreshRect, mouseX, mouseY)) 1f else 0f) - refreshHover) * hoverStep
        drawOutlineButton(refreshRect, refreshHover, false)
        Fonts.fontRegular30.drawCenteredString(
            "刷新", refreshRect[0] + refreshRect[2] / 2f,
            refreshRect[1] + (refreshRect[3] - Fonts.fontRegular30.height) / 2f + 1f,
            fade(mix(TEXT_SOFT, TEXT, refreshHover))
        )

        // 标题区与列表之间的细白分隔线
        RenderUtils.drawRect(contentLeft, QUICK_TOP - 16f, contentRight, QUICK_TOP - 15f, fade(0x2AFFFFFF))
    }

    // ------------------------------------------------------------------ 快捷入口

    private fun drawQuickEntries(choice: String, mouseX: Int, mouseY: Int, hoverStep: Float) {
        for (entry in quickEntries) {
            val hovered = hitEntry(entry, mouseX, mouseY, 0f)
            val hover = animate("q:" + entry.choice, hovered, hoverStep)
            val selected = entry.choice.equals(choice, ignoreCase = true)

            drawOutlineButton(floatArrayOf(entry.x, entry.y, entry.w, QUICK_H), hover, selected)

            val cy = entry.y + QUICK_H / 2f
            // 左侧状态点：选中的实心，未选中的描边圆点
            if (selected) {
                RenderUtils.drawRoundedRect(
                    entry.x + 13f, cy - 2.5f, entry.x + 18f, cy + 2.5f, fade(TEXT), 2.5f
                )
            } else {
                RenderUtils.drawRoundedBorder(
                    entry.x + 13f, cy - 3f, entry.x + 19f, cy + 3f, 1f,
                    fade(withAlpha(0xFFFFFF, 120)), 3f
                )
            }
            Fonts.fontRegular30.drawString(
                entry.label, entry.x + 26f, cy - Fonts.fontRegular30.height / 2f + 1f,
                fade(if (selected) TEXT else mix(TEXT_SOFT, TEXT, hover))
            )
            if (hovered) hoveredInfo = "${entry.label} · ${entry.detail}"
        }
    }

    // ------------------------------------------------------------------ 版本列表

    private fun drawContent(choice: String, mouseX: Int, mouseY: Int, hoverStep: Float) {
        if (sections.isEmpty()) {
            drawEmptyState()
            return
        }

        val inContent = mouseX >= contentLeft && mouseX <= contentRight &&
                mouseY >= contentTop && mouseY <= contentBottom

        GL11.glEnable(GL11.GL_SCISSOR_TEST)
        try {
            // 视口裁剪交给 scissor：所有版本（含半出界的）都照常绘制，由裁剪框切边，
            // 不再按坐标提前 continue，避免滚动时胶囊在边界处"突然消失"。
            RenderUtils.makeScissorBox(
                contentLeft - 4f, contentTop - 2f, contentRight + 10f, contentBottom + 2f
            )

            for (section in sections) {
                val titleY = section.titleY - scroll

                Fonts.fontSemibold35.drawString(section.title, contentLeft, titleY + 2f, fade(TEXT_SOFT))
                val titleW = Fonts.fontSemibold35.getStringWidth(section.title).toFloat()
                val countText = section.entries.size.toString()
                Fonts.fontRegular30.drawString(
                    countText, contentLeft + titleW + 8f, titleY + 5f, fade(TEXT_MUTED)
                )
                val lineX = contentLeft + titleW + 8f + Fonts.fontRegular30.getStringWidth(countText) + 10f
                RenderUtils.drawRect(lineX, titleY + 10f, contentRight, titleY + 11f, fade(0x1EFFFFFF))

                for (entry in section.entries) {
                    val drawY = entry.y - scroll

                    val hovered = inContent && hitEntry(entry, mouseX, mouseY, scroll)
                    val hover = animate(entry.choice, hovered, hoverStep)
                    val selected = entry.choice.equals(choice, ignoreCase = true)
                    drawEntryPill(entry, drawY, hover, selected)
                    if (hovered) hoveredInfo = "${entry.label} · ${entry.detail}"
                }
            }
        } finally {
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
        }
    }

    private fun drawEntryPill(entry: Entry, drawY: Float, hover: Float, selected: Boolean) {
        drawOutlineButton(floatArrayOf(entry.x, drawY, entry.w, PILL_H), hover, selected)

        val color = if (selected) TEXT else mix(TEXT_MUTED, TEXT, 0.4f + hover * 0.6f)
        val label = fit(entry.label, Fonts.fontRegular30, entry.w - 20f)
        Fonts.fontRegular30.drawString(
            label, entry.x + 10f, drawY + (PILL_H - Fonts.fontRegular30.height) / 2f + 1f, fade(color)
        )
    }

    private fun drawEmptyState() {
        val status = ViaUi.status()
        val (color, text) = when {
            status == null -> OK_GREEN to "Via 已就绪，但没有可用版本"
            status.contains("加载") -> WARN_AMBER to "正在载入版本列表…"
            else -> FAIL_RED to status
        }
        Fonts.fontRegular30.drawString(text, contentLeft, contentTop + 18f, fade(color))
        if (status != null) {
            Fonts.fontRegular30.drawString(
                "仍可使用上方「自动选择 / 1.8 原生」直接进入服务器",
                contentLeft, contentTop + 42f, fade(TEXT_MUTED)
            )
        }
    }

    private fun drawScrollbar() {
        if (maxScroll <= 0.01f) return
        val trackX = contentRight + 8f
        val viewH = contentBottom - contentTop
        val thumbH = max(24f, viewH * viewH / max(contentHeight, 1f))
        val thumbY = contentTop + (viewH - thumbH) * (scroll / maxScroll)

        RenderUtils.drawRoundedRect(trackX, contentTop, trackX + 3f, contentBottom, fade(0x24FFFFFF), 1.5f)
        RenderUtils.drawRoundedRect(
            trackX, thumbY, trackX + 3f, thumbY + thumbH, fade(withAlpha(0xFFFFFF, 165)), 1.5f
        )
    }

    // ------------------------------------------------------------------ 底栏

    private fun drawFooter(mouseX: Int, mouseY: Int, hoverStep: Float) {
        val footerY = backRect[1]
        RenderUtils.drawRect(contentLeft, footerY - 12f, contentRight, footerY - 11f, fade(0x2AFFFFFF))

        val textY = footerY + (backRect[3] - Fonts.fontRegular30.height) / 2f + 1f
        val currentLabel = if (serverAddress != null) ViaUi.serverLabel(serverAddress) else ViaUi.globalLabel()
        Fonts.fontRegular30.drawString(
            "当前版本：" + currentLabel, contentLeft, textY, fade(TEXT_SOFT)
        )

        val hintRight = backRect[0] - 16f
        val hint = hoveredInfo ?: "点击切换 · 滚轮浏览 · Esc 返回"
        val hintMaxW = max(hintRight - contentLeft - 200f, 60f)
        val hintText = fit(hint, Fonts.fontRegular30, hintMaxW)
        Fonts.fontRegular30.drawString(
            hintText, hintRight - Fonts.fontRegular30.getStringWidth(hintText), textY,
            fade(if (hoveredInfo != null) TEXT_SOFT else TEXT_MUTED)
        )

        backHover += ((if (hit(backRect, mouseX, mouseY)) 1f else 0f) - backHover) * hoverStep
        drawOutlineButton(backRect, backHover, false)
        Fonts.fontRegular30.drawCenteredString(
            "返回", backRect[0] + backRect[2] / 2f,
            backRect[1] + (backRect[3] - Fonts.fontRegular30.height) / 2f + 1f,
            fade(mix(TEXT_SOFT, TEXT, backHover))
        )
    }

    // ------------------------------------------------------------------ 交互

    override fun handleMouseInput() {
        super.handleMouseInput()
        val wheel = Mouse.getEventDWheel()
        if (wheel != 0 && maxScroll > 0f) {
            scrollTarget = (scrollTarget - wheel * 0.32f).coerceIn(0f, maxScroll)
        }
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (mouseButton == 0) {
            if (hit(backRect, mouseX, mouseY)) {
                mc.displayGuiScreen(prevGui)
                return
            }
            if (hit(refreshRect, mouseX, mouseY)) {
                layout()
                rebuild()
                return
            }
            for (entry in quickEntries) {
                if (hitEntry(entry, mouseX, mouseY, 0f)) {
                    choose(entry.choice)
                    return
                }
            }
            if (mouseX in contentLeft.toInt()..contentRight.toInt() &&
                mouseY in contentTop.toInt()..contentBottom.toInt()
            ) {
                for (section in sections) {
                    for (entry in section.entries) {
                        if (hitEntry(entry, mouseX, mouseY, scroll)) {
                            choose(entry.choice)
                            return
                        }
                    }
                }
            }
        }
        super.mouseClicked(mouseX, mouseY, mouseButton)
    }

    override fun keyTyped(typedChar: Char, keyCode: Int) {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            mc.displayGuiScreen(prevGui)
            return
        }
        super.keyTyped(typedChar, keyCode)
    }

    private fun choose(choice: String) {
        val address = serverAddress
        if (address == null) {
            ViaUi.setGlobal(choice)
        } else if (choice == FOLLOW) {
            ViaUi.setOverride(address, null)
        } else {
            ViaUi.setOverride(address, choice)
        }
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 统一的 2px 白色描边按钮：深色半透明底（透出整屏背景模糊，形成更深的毛玻璃按钮），
     * 悬停/选中只提升底色深度与描边亮度。
     */
    private fun drawOutlineButton(rect: FloatArray, hover: Float, selected: Boolean) {
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        val h = rect[3]

        val fill = when {
            selected -> 0x66000000
            else -> mix(0x3D000000, 0x59000000, hover)
        }
        RenderUtils.drawRoundedRect(x, y, x + w, y + h, fade(fill), RADIUS)

        val borderAlpha = if (selected) 235 else (92 + 120 * hover).toInt().coerceIn(0, 255)
        RenderUtils.drawRoundedBorder(
            x, y, x + w, y + h, BORDER, fade(withAlpha(0xFFFFFF, borderAlpha)), RADIUS
        )
    }

    private fun viaStatus(): Pair<Int, String> {
        val status = ViaUi.status()
        return when {
            status == null -> OK_GREEN to "Via 就绪 · ${ViaUi.versionCount()} 个版本"
            status.contains("加载") -> WARN_AMBER to status
            else -> FAIL_RED to (status.ifEmpty { ViaClient.problem() ?: "Via 不可用" })
        }
    }

    private fun hit(rect: FloatArray, mouseX: Int, mouseY: Int) =
        mouseX >= rect[0] && mouseX <= rect[0] + rect[2] && mouseY >= rect[1] && mouseY <= rect[1] + rect[3]

    private fun hitEntry(entry: Entry, mouseX: Int, mouseY: Int, scrollOffset: Float): Boolean {
        val y = entry.y - scrollOffset
        return mouseX >= entry.x && mouseX <= entry.x + entry.w && mouseY >= y && mouseY <= y + PILL_H
    }

    private fun animate(key: String, hovered: Boolean, step: Float): Float {
        val current = hoverAnims[key] ?: 0f
        val next = current + ((if (hovered) 1f else 0f) - current) * step
        hoverAnims[key] = next
        return next
    }

    private fun fit(text: String, font: GameFontRenderer, maxWidth: Float): String {
        if (maxWidth <= 0f || font.getStringWidth(text) <= maxWidth) return text
        var out = text
        while (out.isNotEmpty() && font.getStringWidth("$out...") > maxWidth) out = out.dropLast(1)
        return "$out..."
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0xFFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun mix(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val a = (c1 ushr shift) and 0xFF
            val b = (c2 ushr shift) and 0xFF
            return (a + (b - a) * f).toInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** 打开动画期间整体淡入；[extra] 用于额外的透明度倍率。 */
    private fun fade(color: Int, extra: Float = 1f): Int {
        val a = (((color ushr 24) and 0xFF) * openAnim * extra).toInt().coerceIn(0, 255)
        return (color and 0xFFFFFF) or (a shl 24)
    }
}
