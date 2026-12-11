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
import net.airplus.utils.render.RenderUtils.RoundedCorners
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
import kotlin.math.sin

/**
 * 跨版本选择界面（重构版）。
 *
 * 深色毛玻璃面板 + 自动/原生快捷入口 + 按官方分组（正式版 / 远古版本 / 特殊版本）滚动的版本胶囊。
 * 选中的版本通过 [ViaUi.setGlobal] 写入 config/AirPlus/via.json，并通知服务器列表重新 ping。
 * 版本列表由 ViaVersion 异步加载，加载完成后界面会自动重建，无需手动刷新。
 */
class GuiViaVersions(private val prevGui: GuiScreen) : AbstractScreen() {

    private companion object {
        const val PILL_H = 24f
        const val PILL_GAP = 7f
        const val SECTION_TITLE_H = 22f
        const val SECTION_GAP = 14f
        const val PANEL_RADIUS = 11f
        const val PAD = 20f
        const val HEADER_H = 112f
        const val FOOTER_H = 46f
        const val QUICK_H = 26f

        val ACCENT = 0xFF6E9BFF.toInt()
        val TEXT = 0xFFF2F4F8.toInt()
        val TEXT_SOFT = 0xFFA8B0BF.toInt()
        val TEXT_MUTED = 0xFF707A8B.toInt()
        val OK_GREEN = 0xFF56C08A.toInt()
        val WARN_AMBER = 0xFFE2B04A.toInt()
        val FAIL_RED = 0xFFE06C6C.toInt()

        /** 多人游戏界面按钮上的当前版本文本。 */
        @JvmStatic
        fun currentLabel(): String {
            val choice = ViaSettings.global()
            return when {
                ViaSettings.AUTO.equals(choice, ignoreCase = true) -> "Auto"
                ViaSettings.NATIVE.equals(choice, ignoreCase = true) -> "1.8.9"
                else -> choice
            }
        }
    }

    /** 一个可点击的版本胶囊；x/y/w 由 [layout] 在无滚动状态下算好，绘制/命中时统一减去 scroll。 */
    private class Entry(val choice: String, val label: String, val detail: String) {
        var x = 0f
        var y = 0f
        var w = 0f
    }

    private class Section(val title: String, val entries: MutableList<Entry>) {
        var titleY = 0f
    }

    private var panelX = 0f
    private var panelY = 0f
    private var panelW = 0f
    private var panelH = 0f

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

        panelW = min(540f, width - 36f)
        panelH = min(400f, height - 36f)
        panelX = width / 2f - panelW / 2f
        panelY = height / 2f - panelH / 2f

        contentLeft = panelX + PAD
        // 右侧留出滚动条的位置
        contentRight = panelX + panelW - PAD - 8f
        contentTop = panelY + HEADER_H
        contentBottom = panelY + panelH - FOOTER_H

        backRect = floatArrayOf(panelX + panelW - PAD - 88f, panelY + panelH - 34f, 88f, 24f)
        refreshRect = floatArrayOf(panelX + panelW - PAD - 56f, panelY + 18f, 56f, 22f)

        quickEntries = listOf(
            Entry(ViaSettings.AUTO, "自动选择", "按服务器实际版本自动协商"),
            Entry(ViaSettings.NATIVE, "1.8 原生", "不经过任何版本转换")
        )
        var quickX = contentLeft
        for (entry in quickEntries) {
            entry.w = Fonts.fontRegular30.getStringWidth(entry.label) + 30f
            entry.x = quickX
            entry.y = panelY + 72f
            entry.w = min(entry.w, contentRight - quickX)
            quickX += entry.w + 8f
        }

        lastVersionCount = ViaUi.versionCount()
        rebuild()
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

        // ViaVersion 加载完成后自动补全列表
        if (ViaUi.versionCount() != lastVersionCount) rebuild()

        val dt = RenderUtils.deltaTime.toFloat()
        val hoverStep = if (dt > 0f) (1f - exp(-dt / 55f)).coerceIn(0.1f, 0.6f) else 0.3f
        openAnim += (1f - openAnim) * if (dt > 0f) (1f - exp(-dt / 90f)).coerceIn(0.08f, 0.5f) else 0.25f

        drawBackground(0)
        // 压暗原生背景，让面板成为视觉焦点
        RenderUtils.drawRect(0f, 0f, width.toFloat(), height.toFloat(), 0x64000000)
        drawPanel()

        // 滚动平滑（时间无关的指数逼近）
        if (dt > 0f) {
            val smooth = (1f - exp(-dt / 70f)).coerceIn(0.08f, 0.5f)
            scroll += (scrollTarget - scroll) * smooth
            if (abs(scrollTarget - scroll) < 0.4f) scroll = scrollTarget
        } else {
            scroll = scrollTarget
        }

        val choice = ViaSettings.global()
        val pulse = 0.5f + 0.5f * sin(System.currentTimeMillis() / 620.0).toFloat()

        drawHeader(choice, pulse, mouseX, mouseY, hoverStep)
        hoveredInfo = null
        drawQuickEntries(choice, pulse, mouseX, mouseY, hoverStep)
        drawContent(choice, pulse, mouseX, mouseY, hoverStep)
        drawScrollbar()
        drawFooter(mouseX, mouseY, hoverStep)

        super.drawScreen(mouseX, mouseY, partialTicks)
    }

    // ------------------------------------------------------------------ 面板

    private fun drawPanel() {
        // 毛玻璃：先对面板区域做模糊，再叠半透明深色底；模糊不可用时深色底本身也足够可读
        HudBlur.advanceFrame()
        HudBlur.blur(panelX, panelY, panelX + panelW, panelY + panelH, radius = PANEL_RADIUS)

        RenderUtils.drawRoundedRect(
            panelX - 9f, panelY - 5f, panelX + panelW + 9f, panelY + panelH + 11f,
            fade(0x28000000), PANEL_RADIUS + 7f
        )
        RenderUtils.drawRoundedRect(
            panelX, panelY, panelX + panelW, panelY + panelH, fade(0xD214171D.toInt()), PANEL_RADIUS
        )
        RenderUtils.drawRoundedRect(
            panelX, panelY, panelX + panelW, panelY + panelH * 0.45f,
            fade(0x12FFFFFF), PANEL_RADIUS, RoundedCorners.TOP_ONLY
        )
        RenderUtils.drawRoundedBorder(
            panelX, panelY, panelX + panelW, panelY + panelH, 1f, fade(0x2EFFFFFF), PANEL_RADIUS
        )
    }

    private fun drawHeader(choice: String, pulse: Float, mouseX: Int, mouseY: Int, hoverStep: Float) {
        // 标题左侧的呼吸色条
        RenderUtils.drawRoundedRect(
            panelX + PAD, panelY + 23f, panelX + PAD + 3f, panelY + 43f,
            fade(withAlpha(ACCENT, (150 + 80 * pulse).toInt())), 1.5f
        )
        Fonts.fontSemibold40.drawString("跨版本", panelX + PAD + 13f, panelY + 22f, fade(TEXT))
        Fonts.fontRegular30.drawString(
            "让 1.8.9 客户端连接其他版本服务器", panelX + PAD + 13f, panelY + 47f, fade(TEXT_MUTED)
        )

        // 右上：Via 状态 + 刷新
        val (dotColor, rawStatus) = viaStatus()
        val maxStatusW = refreshRect[0] - 14f - (panelX + PAD + 150f)
        if (maxStatusW >= 70f) {
            val status = fit(rawStatus, Fonts.fontRegular30, maxStatusW)
            val statusW = Fonts.fontRegular30.getStringWidth(status).toFloat()
            val statusX = refreshRect[0] - 12f - statusW
            Fonts.fontRegular30.drawString(status, statusX, panelY + 26f, fade(TEXT_MUTED))
            RenderUtils.drawRoundedRect(
                statusX - 12f, panelY + 29f, statusX - 7f, panelY + 34f, fade(dotColor), 2.5f
            )
        } else {
            // 窄屏只保留状态点，避免文字压到标题
            RenderUtils.drawRoundedRect(
                refreshRect[0] - 18f, panelY + 29f, refreshRect[0] - 13f, panelY + 34f, fade(dotColor), 2.5f
            )
        }

        refreshHover += ((if (hit(refreshRect, mouseX, mouseY)) 1f else 0f) - refreshHover) * hoverStep
        val refreshFill = mix(0x14FFFFFF, 0x26FFFFFF, refreshHover)
        RenderUtils.drawRoundedRect(
            refreshRect[0], refreshRect[1], refreshRect[0] + refreshRect[2], refreshRect[1] + refreshRect[3],
            fade(refreshFill), 6f
        )
        Fonts.fontRegular30.drawCenteredString(
            "刷新", refreshRect[0] + refreshRect[2] / 2f,
            refreshRect[1] + (refreshRect[3] - Fonts.fontRegular30.height) / 2f + 1f,
            fade(mix(TEXT_MUTED, TEXT, refreshHover))
        )
    }

    private fun drawQuickEntries(choice: String, pulse: Float, mouseX: Int, mouseY: Int, hoverStep: Float) {
        for (entry in quickEntries) {
            val hovered = hitEntry(entry, mouseX, mouseY, 0f)
            val hover = animate("q:" + entry.choice, hovered, hoverStep)
            val selected = entry.choice.equals(choice, ignoreCase = true)

            val fill = when {
                selected -> mix(0x18FFFFFF, withAlpha(ACCENT, (46 + 26 * pulse).toInt()), 1f)
                else -> mix(0x12FFFFFF, 0x24FFFFFF, hover)
            }
            val y = entry.y
            RenderUtils.drawRoundedRect(entry.x, y, entry.x + entry.w, y + QUICK_H, fade(fill), 8f)
            if (selected) {
                RenderUtils.drawRoundedBorder(
                    entry.x, y, entry.x + entry.w, y + QUICK_H, 1f,
                    fade(withAlpha(ACCENT, (120 + 70 * pulse).toInt())), 8f
                )
            }
            RenderUtils.drawRoundedRect(
                entry.x + 10f, y + QUICK_H / 2f - 2f, entry.x + 14f, y + QUICK_H / 2f + 2f,
                fade(if (selected) ACCENT else mix(TEXT_MUTED, TEXT_SOFT, hover)), 2f
            )
            Fonts.fontRegular30.drawString(
                entry.label, entry.x + 20f, y + (QUICK_H - Fonts.fontRegular30.height) / 2f + 1f,
                fade(if (selected) TEXT else mix(TEXT_MUTED, TEXT, 0.35f + hover * 0.65f))
            )
            if (hovered) hoveredInfo = "${entry.label} · ${entry.detail}"
        }
    }

    // ------------------------------------------------------------------ 版本列表

    private fun drawContent(choice: String, pulse: Float, mouseX: Int, mouseY: Int, hoverStep: Float) {
        if (sections.isEmpty()) {
            drawEmptyState()
            return
        }

        val inContent = mouseX >= contentLeft && mouseX <= contentRight &&
                mouseY >= contentTop && mouseY <= contentBottom

        GL11.glEnable(GL11.GL_SCISSOR_TEST)
        try {
            RenderUtils.makeScissorBox(
                contentLeft - 4f, contentTop - 3f, contentRight + 10f, contentBottom + 2f
            )

            for (section in sections) {
                val titleY = section.titleY - scroll
                if (titleY + SECTION_TITLE_H < contentTop - 8f || titleY > contentBottom + 8f) continue

                Fonts.fontSemibold35.drawString(section.title, contentLeft, titleY + 2f, fade(TEXT_SOFT))
                val titleW = Fonts.fontSemibold35.getStringWidth(section.title).toFloat()
                val countText = section.entries.size.toString()
                Fonts.fontRegular30.drawString(
                    countText, contentLeft + titleW + 8f, titleY + 5f, fade(TEXT_MUTED)
                )
                val lineX = contentLeft + titleW + 8f + Fonts.fontRegular30.getStringWidth(countText) + 10f
                RenderUtils.drawRect(lineX, titleY + 10f, contentRight, titleY + 11f, fade(0x16FFFFFF))

                for (entry in section.entries) {
                    val drawY = entry.y - scroll
                    if (drawY + PILL_H < contentTop - 4f || drawY > contentBottom + 4f) continue

                    val hovered = inContent && hitEntry(entry, mouseX, mouseY, scroll)
                    val hover = animate(entry.choice, hovered, hoverStep)
                    val selected = entry.choice.equals(choice, ignoreCase = true)
                    drawEntryPill(entry, drawY, hover, selected, pulse)
                    if (hovered) hoveredInfo = "${entry.label} · ${entry.detail}"
                }
            }
        } finally {
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
        }
    }

    private fun drawEntryPill(entry: Entry, drawY: Float, hover: Float, selected: Boolean, pulse: Float) {
        val fill = if (selected) mix(0x18FFFFFF, withAlpha(ACCENT, (44 + 24 * pulse).toInt()), 1f)
        else mix(0x10FFFFFF, 0x24FFFFFF, hover)

        RenderUtils.drawRoundedRect(entry.x, drawY, entry.x + entry.w, drawY + PILL_H, fade(fill), 7f)
        if (selected) {
            RenderUtils.drawRoundedBorder(
                entry.x, drawY, entry.x + entry.w, drawY + PILL_H, 1f,
                fade(withAlpha(ACCENT, (120 + 70 * pulse).toInt())), 7f
            )
            RenderUtils.drawRoundedRect(
                entry.x + 3f, drawY + 7f, entry.x + 5f, drawY + PILL_H - 7f,
                fade(withAlpha(ACCENT, 220)), 1f
            )
        } else if (hover > 0.02f) {
            RenderUtils.drawRoundedBorder(
                entry.x, drawY, entry.x + entry.w, drawY + PILL_H, 1f,
                fade(withAlpha(0xFFFFFF, (26 * hover).toInt())), 7f
            )
        }

        val color = if (selected) TEXT else mix(TEXT_MUTED, TEXT, 0.35f + hover * 0.65f)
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
        val centerX = panelX + panelW / 2f
        mc.fontRendererObj.drawSplitString(
            text, (contentLeft + 10f).toInt(), (contentTop + 30f).toInt(), (contentRight - contentLeft).toInt(),
            fade(color)
        )
        if (status != null) {
            Fonts.fontRegular30.drawCenteredString(
                "仍可使用上方「自动选择 / 1.8 原生」直接进入服务器",
                centerX, contentBottom - 30f, fade(TEXT_MUTED)
            )
        }
    }

    private fun drawScrollbar() {
        if (maxScroll <= 0.01f) return
        val trackX = panelX + panelW - PAD + 1f
        val viewH = contentBottom - contentTop
        val thumbH = max(24f, viewH * viewH / max(contentHeight, 1f))
        val thumbY = contentTop + (viewH - thumbH) * (scroll / maxScroll)

        RenderUtils.drawRoundedRect(trackX, contentTop, trackX + 3f, contentBottom, fade(0x1AFFFFFF), 1.5f)
        RenderUtils.drawRoundedRect(
            trackX, thumbY, trackX + 3f, thumbY + thumbH, fade(withAlpha(ACCENT, 150)), 1.5f
        )
    }

    // ------------------------------------------------------------------ 底栏

    private fun drawFooter(mouseX: Int, mouseY: Int, hoverStep: Float) {
        RenderUtils.drawRect(
            contentLeft, contentBottom + 9f, contentRight, contentBottom + 10f, fade(0x16FFFFFF)
        )

        val textY = backRect[1] + (backRect[3] - Fonts.fontRegular30.height) / 2f + 1f
        val current = "当前版本：" + ViaUi.globalLabel()
        Fonts.fontRegular30.drawString(current, contentLeft + 2f, textY, fade(TEXT_SOFT))

        val hintRight = backRect[0] - 14f
        val hintMaxW = max(hintRight - (contentLeft + 170f), 60f)
        val hint = hoveredInfo ?: "点击切换 · 滚轮浏览 · Esc 返回"
        Fonts.fontRegular30.drawString(
            fit(hint, Fonts.fontRegular30, hintMaxW),
            hintRight - Fonts.fontRegular30.getStringWidth(fit(hint, Fonts.fontRegular30, hintMaxW)),
            textY, fade(if (hoveredInfo != null) TEXT_SOFT else TEXT_MUTED)
        )

        backHover += ((if (hit(backRect, mouseX, mouseY)) 1f else 0f) - backHover) * hoverStep
        RenderUtils.drawRoundedRect(
            backRect[0], backRect[1], backRect[0] + backRect[2], backRect[1] + backRect[3],
            fade(mix(0x18FFFFFF, 0x2EFFFFFF, backHover)), 7f
        )
        RenderUtils.drawRoundedBorder(
            backRect[0], backRect[1], backRect[0] + backRect[2], backRect[1] + backRect[3], 1f,
            fade(withAlpha(0xFFFFFF, (26 + 44 * backHover).toInt())), 7f
        )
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
        ViaUi.setGlobal(choice)
    }

    // ------------------------------------------------------------------ 工具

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
