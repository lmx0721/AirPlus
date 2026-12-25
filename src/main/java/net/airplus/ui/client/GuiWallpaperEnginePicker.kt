/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 *
 * Wallpaper Engine 壁纸选择器：第一项为“跟随桌面壁纸”，其余为已安装的 WE 工坊壁纸，
 * 点击立即应用并返回 Menu Settings。背景与毛玻璃面板风格与 GuiShaderPicker 一致。
 */
package net.airplus.ui.client

import kotlinx.coroutines.launch
import net.airplus.ui.client.mainmenu.MainMenuStyles
import net.airplus.ui.font.Fonts
import net.airplus.ui.font.GameFontRenderer
import net.airplus.utils.kotlin.SharedScopes
import net.airplus.utils.render.HudBlur
import net.airplus.utils.render.RenderUtils
import net.airplus.utils.render.wallpaper.WallpaperEngine
import net.airplus.utils.ui.AbstractScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.util.ResourceLocation
import org.lwjgl.input.Mouse
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class GuiWallpaperEnginePicker : AbstractScreen() {

    private data class Card(val x: Float, val y: Float, val w: Float, val h: Float, val index: Int)

    private class PreviewState {
        var requested = false
        var resource: ResourceLocation? = null
        var failed = false
    }

    private var panelX = 0f
    private var panelY = 0f
    private var panelW = 0f
    private var panelH = 0f
    private var contentY0 = 0f
    private var contentY1 = 0f

    private var entries: List<WallpaperEngine.WallpaperEntry> = emptyList()
    private var cards: List<Card> = emptyList()
    private var backRect = FloatArray(4)

    private var scroll = 0f
    private var scrollTarget = 0f
    private var maxScroll = 0f
    private var backHover = 0f

    private var installed = false
    private var desktopSpec: String? = null
    private var desktopTitle: String = "Sync with current desktop wallpaper"

    private val previews = HashMap<String, PreviewState>()
    private var closed = false

    // 毛玻璃配色（与 Menu Settings / GuiShaderPicker 一致）
    private val glassFill = Color(255, 255, 255, 85)
    private val glassBorder = Color(255, 255, 255, 120)
    private val textDark = Color(35, 35, 40)
    private val labelDark = Color(35, 35, 40, 190)
    private val accent = Color(30, 110, 210, 240)

    private val cardW = 160f
    private val cardH = 112f
    private val previewH = 90f
    private val gapX = 10f
    private val gapY = 10f
    private val cols = 3

    override fun initGui() {
        val sr = ScaledResolution(mc)
        width = sr.scaledWidth
        height = sr.scaledHeight

        installed = WallpaperEngine.isInstalled()
        entries = if (installed) WallpaperEngine.listWallpapers() else emptyList()
        desktopSpec = MainMenuStyles.currentWallpaperEngineSpec()
        resolveDesktopTitle()

        val titleFont = Fonts.fontFluxTitle
        val itemCount = entries.size + 1 // 第 0 项为 Follow Desktop
        val rows = ceil(itemCount / cols.toDouble()).toInt()

        panelW = cols * cardW + (cols - 1) * gapX + 40f
        panelH = min(height - 30f, 470f)
        panelX = width / 2f - panelW / 2f
        panelY = height / 2f - panelH / 2f

        contentY0 = panelY + 32f + titleFont.height
        contentY1 = panelY + panelH - 44f
        val contentH = max(contentY1 - contentY0, cardH)
        maxScroll = max(rows * cardH + (rows - 1) * gapY - contentH, 0f)

        val gridX0 = panelX + 20f
        cards = (0 until itemCount).map { index ->
            val r = index / cols
            val c = index % cols
            Card(
                gridX0 + c * (cardW + gapX),
                contentY0 + r * (cardH + gapY),
                cardW, cardH, index
            )
        }

        val btnY = panelY + panelH - 34f
        backRect = floatArrayOf(panelX + 20f, btnY, 100f, 22f)
    }

    private fun resolveDesktopTitle() {
        val desktop = WallpaperEngine.currentDesktopWallpaper() ?: return
        val dir = desktop.absoluteFile.parentFile ?: return
        val match = entries.firstOrNull { it.projectFile.absoluteFile.parentFile?.absolutePath.equals(dir.absolutePath, ignoreCase = true) }
        desktopTitle = match?.title ?: desktop.name
    }

    override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
        val sr = ScaledResolution(mc)
        width = sr.scaledWidth
        height = sr.scaledHeight

        HudBlur.advanceFrame()
        MainMenuStyles.drawMenuBackground(width, height, 0)
        HudBlur.blur(0f, 0f, width.toFloat(), height.toFloat())

        RenderUtils.drawRoundedRect(panelX, panelY, panelX + panelW, panelY + panelH, glassFill.rgb, 6f)
        RenderUtils.drawRoundedBorderRect(
            panelX, panelY, panelX + panelW, panelY + panelH,
            1f, glassBorder.rgb, glassBorder.rgb, 6f
        )

        val titleFont = Fonts.fontFluxTitle
        val labelFont = Fonts.fontFluxRoboto
        val btnFont = Fonts.fontFluxSans

        titleFont.drawString("Wallpaper Engine", panelX + 20f, panelY + 16f, textDark.rgb)
        val countText = if (installed) "${entries.size} wallpapers" else "Not installed"
        labelFont.drawString(
            countText,
            panelX + panelW - 20f - labelFont.getStringWidth(countText),
            panelY + 20f + titleFont.height - labelFont.height,
            labelDark.rgb
        )

        if (!installed) {
            val hint = "Wallpaper Engine was not found on this computer."
            btnFont.drawCenteredString(hint, panelX + panelW / 2f, panelY + panelH / 2f - 10f, textDark.rgb, false)
            btnFont.drawCenteredString(
                "Install and run Wallpaper Engine, then reopen this menu.",
                panelX + panelW / 2f, panelY + panelH / 2f + 6f, labelDark.rgb, false
            )
            drawBackButton(mouseX, mouseY, btnFont)
            super.drawScreen(mouseX, mouseY, partialTicks)
            return
        }

        scroll += (scrollTarget - scroll) * min(RenderUtils.deltaTime * 0.35f, 1f)
        scrollTarget = scrollTarget.coerceIn(0f, maxScroll)
        scroll = scroll.coerceIn(0f, maxScroll)

        val currentIsDesktop = desktopSpec.isNullOrEmpty() || desktopSpec.equals("desktop", ignoreCase = true)
        val currentFile = if (currentIsDesktop) null else desktopSpec?.let { File(it) }

        val rowH = cardH + gapY
        val firstRow = floor(scroll / rowH).toInt().coerceAtLeast(0)
        val lastRow = ceil((scroll + (contentY1 - contentY0)) / rowH).toInt()

        for (card in cards) {
            val row = card.index / cols
            if (row < firstRow || row > lastRow) continue
            val x = card.x
            val y = card.y - scroll
            if (y + card.h <= contentY0 || y >= contentY1) continue

            val hovered = mouseX >= x && mouseX <= x + card.w && mouseY >= y && mouseY <= y + card.h
            val selected = if (card.index == 0) {
                currentIsDesktop
            } else {
                val entry = entries.getOrNull(card.index - 1)
                entry != null && currentFile != null &&
                    entry.projectFile.absoluteFile.parentFile?.absolutePath.equals(
                        currentFile.absoluteFile.parentFile?.absolutePath, ignoreCase = true
                    )
            }

            if (card.index == 0) {
                drawDesktopCard(x, y, card.w, card.h, hovered, selected, btnFont, labelFont)
            } else {
                val entry = entries.getOrNull(card.index - 1) ?: continue
                drawWallpaperCard(entry, x, y, card.w, card.h, hovered, selected, btnFont, labelFont)
            }
        }

        val hint = "Click to apply  ·  Scroll to browse  ·  Esc to back"
        btnFont.drawCenteredString(hint, panelX + panelW / 2f, contentY1 + 14f, textDark.rgb, false)

        drawBackButton(mouseX, mouseY, btnFont)
        super.drawScreen(mouseX, mouseY, partialTicks)
    }

    private fun drawDesktopCard(
        x: Float, y: Float, w: Float, h: Float, hovered: Boolean, selected: Boolean,
        btnFont: GameFontRenderer, labelFont: GameFontRenderer
    ) {
        RenderUtils.drawRoundedRect(x, y, x + w, y + previewH, Color(24, 28, 40).rgb, 3f)
        if (hovered) RenderUtils.drawRoundedRect(x, y, x + w, y + previewH, Color(255, 255, 255, 28).rgb, 3f)
        btnFont.drawCenteredString("Follow Desktop", x + w / 2f, y + previewH / 2f - 12f, 0xFFFFFF, false)
        var subtitle = desktopTitle
        while (subtitle.isNotEmpty() && labelFont.getStringWidth(subtitle) > w - 16f) subtitle = subtitle.dropLast(1)
        labelFont.drawCenteredString(subtitle, x + w / 2f, y + previewH / 2f + 6f, Color(200, 210, 230).rgb, false)
        drawCardFrameAndTitle(x, y, w, h, hovered, selected, "Sync with desktop", btnFont)
    }

    private fun drawWallpaperCard(
        entry: WallpaperEngine.WallpaperEntry, x: Float, y: Float, w: Float, h: Float,
        hovered: Boolean, selected: Boolean, btnFont: GameFontRenderer, labelFont: GameFontRenderer
    ) {
        val state = requestPreview(entry)
        val resource = state.resource
        if (resource != null) {
            RenderUtils.drawImage(resource, x, y, w.toInt(), previewH.toInt())
        } else {
            RenderUtils.drawRoundedRect(x, y, x + w, y + previewH, Color(24, 26, 32).rgb, 3f)
            if (hovered) RenderUtils.drawRoundedRect(x, y, x + w, y + previewH, Color(255, 255, 255, 24).rgb, 3f)
            val placeholder = if (state.failed) entry.type else "Loading..."
            btnFont.drawCenteredString(placeholder, x + w / 2f, y + previewH / 2f - btnFont.height / 2f, Color(170, 175, 185).rgb, false)
        }
        if (hovered) {
            RenderUtils.drawRect(x, y, x + w, y + previewH, Color(255, 255, 255, 20).rgb)
        }
        // 类型角标
        val badge = entry.type
        val badgeW = labelFont.getStringWidth(badge) + 8f
        RenderUtils.drawRoundedRect(x + w - badgeW - 4f, y + 4f, x + w - 4f, y + 4f + labelFont.height + 4f, Color(0, 0, 0, 150).rgb, 2f)
        labelFont.drawString(badge, x + w - badgeW, y + 6f, 0xFFFFFF)

        drawCardFrameAndTitle(x, y, w, h, hovered, selected, entry.title, btnFont)
    }

    private fun drawCardFrameAndTitle(
        x: Float, y: Float, w: Float, h: Float, hovered: Boolean, selected: Boolean,
        title: String, btnFont: GameFontRenderer
    ) {
        // 底部标题条
        RenderUtils.drawRect(x, y + previewH, x + w, y + h, Color(20, 22, 28, 190).rgb)
        var label = title
        while (label.isNotEmpty() && btnFont.getStringWidth(label) > w - 10f) label = label.dropLast(1)
        btnFont.drawString(label, x + 5f, y + previewH + (h - previewH) / 2f - btnFont.height / 2f, Color(245, 245, 248).rgb)

        val borderColor = when {
            selected -> accent.rgb
            hovered -> Color(255, 255, 255, 170).rgb
            else -> Color(255, 255, 255, 70).rgb
        }
        RenderUtils.drawRoundedBorderRect(x, y, x + w, y + h, 1f, borderColor, borderColor, 4f)
    }

    private fun drawBackButton(mouseX: Int, mouseY: Int, btnFont: GameFontRenderer) {
        backHover += ((if (isHoveringRect(mouseX, mouseY, backRect)) 1f else 0f) - backHover) * 0.2f
        RenderUtils.drawRoundedRect(backRect[0], backRect[1], backRect[0] + backRect[2], backRect[1] + backRect[3], Color(35, 35, 40, 200).rgb, 2f)
        RenderUtils.drawRoundedRect(backRect[0], backRect[1], backRect[0] + backRect[2], backRect[1] + backRect[3], Color(255, 255, 255, (30 * backHover).toInt()).rgb, 2f)
        btnFont.drawCenteredString("Back", backRect[0] + backRect[2] / 2f, backRect[1] + backRect[3] / 2f - btnFont.height / 2f, 0xFFFFFF, false)
    }

    private fun requestPreview(entry: WallpaperEngine.WallpaperEntry): PreviewState {
        val state = previews.getOrPut(entry.id) { PreviewState() }
        if (state.requested) return state
        state.requested = true
        val previewFile = entry.previewFile
        if (previewFile == null || !previewFile.isFile) {
            state.failed = true
            return state
        }
        SharedScopes.IO.launch {
            val image = decodePreview(previewFile)
            if (image == null) {
                state.failed = true
                return@launch
            }
            Minecraft.getMinecraft().addScheduledTask {
                if (closed || state.resource != null) return@addScheduledTask
                try {
                    val resource = ResourceLocation("airplus/we_preview_${entry.id}.png")
                    mc.textureManager.loadTexture(resource, DynamicTexture(image))
                    state.resource = resource
                } catch (_: Throwable) {
                    state.failed = true
                }
            }
        }
        return state
    }

    private fun decodePreview(file: File): BufferedImage? {
        return try {
            val source = ImageIO.read(file) ?: return null
            val targetW = 320
            val targetH = 180
            val scale = max(targetW.toFloat() / source.width, targetH.toFloat() / source.height)
            val scaledW = max((source.width * scale).toInt(), 1)
            val scaledH = max((source.height * scale).toInt(), 1)
            val output = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB)
            val graphics = output.createGraphics()
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            graphics.drawImage(source, (targetW - scaledW) / 2, (targetH - scaledH) / 2, scaledW, scaledH, null)
            graphics.dispose()
            output
        } catch (_: Throwable) {
            null
        }
    }

    override fun handleMouseInput() {
        super.handleMouseInput()
        val dWheel = Mouse.getEventDWheel()
        if (dWheel != 0 && maxScroll > 0f) {
            scrollTarget = (scrollTarget - dWheel * 0.3f).coerceIn(0f, maxScroll)
        }
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (mouseButton != 0) {
            super.mouseClicked(mouseX, mouseY, mouseButton)
            return
        }
        if (isHoveringRect(mouseX, mouseY, backRect)) {
            backToSettings()
            return
        }
        if (!installed) {
            super.mouseClicked(mouseX, mouseY, mouseButton)
            return
        }
        if (mouseX >= panelX && mouseX <= panelX + panelW && mouseY >= contentY0 && mouseY <= contentY1) {
            for (card in cards) {
                val y = card.y - scroll
                if (mouseX >= card.x && mouseX <= card.x + card.w && mouseY >= y && mouseY <= y + card.h) {
                    if (card.index == 0) {
                        MainMenuStyles.applyWallpaperEngine(WallpaperEngine.Mode.FollowDesktop)
                    } else {
                        val entry = entries.getOrNull(card.index - 1) ?: continue
                        MainMenuStyles.applyWallpaperEngine(WallpaperEngine.Mode.Specific, entry.projectFile)
                    }
                    backToSettings()
                    return
                }
            }
        }
        super.mouseClicked(mouseX, mouseY, mouseButton)
    }

    override fun keyTyped(typedChar: Char, keyCode: Int) {
        if (keyCode == 1) {
            backToSettings()
            return
        }
        super.keyTyped(typedChar, keyCode)
    }

    override fun onGuiClosed() {
        closed = true
        for (state in previews.values) {
            val resource = state.resource ?: continue
            try {
                mc.textureManager.deleteTexture(resource)
            } catch (_: Throwable) {
            }
        }
        previews.clear()
        super.onGuiClosed()
    }

    private fun backToSettings() {
        mc.displayGuiScreen(GuiMainMenuSettings() as net.minecraft.client.gui.GuiScreen)
    }

    private fun isHoveringRect(mouseX: Int, mouseY: Int, rect: FloatArray): Boolean =
        mouseX >= rect[0] && mouseX <= rect[0] + rect[2] && mouseY >= rect[1] && mouseY <= rect[1] + rect[3]
}
