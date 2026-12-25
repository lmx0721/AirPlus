/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.ui.client

import kotlinx.coroutines.launch
import net.airplus.AirPlus
import net.airplus.file.FileManager
import net.airplus.file.FileManager.valuesConfig
import net.airplus.file.configs.models.ClientConfiguration
import net.airplus.ui.client.mainmenu.MainMenuStyles
import net.airplus.ui.font.Fonts
import net.airplus.ui.font.GameFontRenderer
import net.airplus.utils.kotlin.SharedScopes
import net.airplus.utils.render.HudBlur
import net.airplus.utils.render.RenderUtils
import net.airplus.utils.render.drawWithTessellatorWorldRenderer
import net.airplus.utils.render.shader.MenuShaderBackground
import net.airplus.utils.render.wallpaper.WallpaperEngine
import net.airplus.utils.ui.AbstractScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.Tessellator
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.util.ResourceLocation
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.GL11
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * 主菜单设置界面（重新设计）：
 * - 背景保持原始画面不做全屏处理；面板与卡片为「背景模糊 + 高级深色」玻璃质感
 * - 主界面：上方三大背景分类（图片 / Shader / Wallpaper Engine），下方主菜单布局选择
 * - 进入主界面使用放大动画；点击分类以横向翻转动画切换到分类选择页
 * - 分类选择页：平滑滚动 + 预览按 cover 裁剪在卡片内；选中卡片放大并带外围白色柔光
 */
class GuiMainMenuSettings : AbstractScreen() {

    private enum class Category(val title: String) {
        IMAGES("Images"),
        SHADERS("Shaders"),
        WALLPAPER("Wallpaper Engine")
    }

    private data class ShaderItem(val label: String, val configIndex: Int, val shaderPos: Int?)

    private data class WeItem(val followDesktop: Boolean, val entry: WallpaperEngine.WallpaperEntry?)

    private data class CardHit(val x: Float, val y: Float, val w: Float, val h: Float, val index: Int)

    private class PreviewState {
        var requested = false
        var resource: ResourceLocation? = null
        var failed = false
    }

    // ===== 布局几何 =====
    private var panelX = 0f
    private var panelY = 0f
    private var panelW = 0f
    private var panelH = 0f
    private var headerTitleY = 0f
    private var mainCatLabelY = 0f
    private var mainLayoutLabelY = 0f
    private var contentX0 = 0f
    private var contentX1 = 0f
    private var contentY0 = 0f
    private var contentY1 = 0f

    private val categoryRects = List(3) { FloatArray(4) }
    private val qualityRects = List(WallpaperEngine.Quality.entries.size) { FloatArray(4) }
    private var qualityRowY = 0f
    private var qualityRowH = 20f
    private var styleRects = List(MainMenuStyles.STYLES.size) { FloatArray(4) }
    private val backRect = FloatArray(4)
    private val applyRect = FloatArray(4)
    private val customRect = FloatArray(4)

    private var cards: List<CardHit> = emptyList()
    private var gridCols = 3
    private var cardW = 0f
    private var previewH = 0f
    private var cardH = 0f
    private var cardGap = 12f
    private var cardGapY = 12f

    // ===== 数据 =====
    private val imageCount: Int get() = MainMenuStyles.BACKGROUND_IMAGE_NAMES.size - 1
    private val shaderItems: List<ShaderItem> by lazy {
        listOf(ShaderItem("Flux", 0, null)) +
            MainMenuStyles.MENU_SHADERS.mapIndexed { pos, name ->
                ShaderItem(MenuShaderBackground.displayName(name), MainMenuStyles.shaderBackgroundConfigIndex(pos), pos)
            }
    }
    private var weItems: List<WeItem> = emptyList()
    private var weInstalled = false
    private var weListVersion = -1
    private var desktopPreviewFile: File? = null

    private val ninaResource: ResourceLocation by lazy {
        val pos = MainMenuStyles.BACKGROUND_IMAGE_NAMES.indexOf("Nina")
        if (pos > 0) MainMenuStyles.BACKGROUND_IMAGES[pos - 1] else MainMenuStyles.BACKGROUND_IMAGES[0]
    }

    // ===== 状态 =====
    private var selectedStyle = MainMenuStyles.STYLE_FLUX
    private var openProgress = 0f
    private var flip = 0f            // 0 = 主界面，1 = 分类选择页（中间值表示翻转动画）
    private var flipTarget = 0f
    private var category: Category? = null

    private var scroll = 0f
    private var scrollTarget = 0f
    private var maxScroll = 0f

    // ===== 悬停 / 选中动画 =====
    private val catHovers = FloatArray(3)
    private val qualityHovers = FloatArray(WallpaperEngine.Quality.entries.size)
    private val styleHovers = FloatArray(MainMenuStyles.STYLES.size)
    private val hoverAnims = HashMap<Int, Float>()
    private val selectAnims = HashMap<Int, Float>()
    private var backHover = 0f
    private var applyHover = 0f
    private var customHover = 0f

    // ===== 异步预览贴图 =====
    private val previews = HashMap<String, PreviewState>()
    private var closed = false

    // ===== 配色 =====
    private val accent = Color(72, 132, 224, 235)
    private val textPrimary = Color(245, 247, 252)
    private val textSoft = Color(186, 193, 208)
    private val textMuted = Color(150, 158, 175)

    override fun initGui() {
        selectedStyle = MainMenuStyles.normalize(ClientConfiguration.mainMenuStyle)
        weInstalled = WallpaperEngine.isInstalled()
        rebuildWeItems()
        desktopPreviewFile = WallpaperEngine.desktopPreviewFile()

        openProgress = 0f
        flip = 0f
        flipTarget = 0f
        category = null
        scroll = 0f
        scrollTarget = 0f
        hoverAnims.clear()
        selectAnims.clear()
        updateLayout()
    }

    /** 构建 Wallpaper Engine 列表（读取缓存，后台扫描完成后由 [syncWallpaperEngineData] 重建）。 */
    private fun rebuildWeItems() {
        val entries = if (weInstalled) WallpaperEngine.listWallpapers() else emptyList()
        weItems = if (weInstalled) {
            listOf(WeItem(true, null)) + entries.map { WeItem(false, it) }
        } else emptyList()
        weListVersion = WallpaperEngine.wallpaperListVersion()
    }

    /** 渲染线程每帧调用：只在缓存值变化时更新（不在渲染线程做磁盘 IO）。 */
    private fun syncWallpaperEngineData() {
        if (WallpaperEngine.wallpaperListVersion() != weListVersion) {
            rebuildWeItems()
            updateLayout()
        }
        val latestDesktopPreview = WallpaperEngine.desktopPreviewFile()
        if (latestDesktopPreview?.absolutePath != desktopPreviewFile?.absolutePath) {
            desktopPreviewFile = latestDesktopPreview
            val old = previews.remove("desktop")
            old?.resource?.let { resource ->
                try {
                    mc.textureManager.deleteTexture(resource)
                } catch (_: Throwable) {
                }
            }
        }
    }

    // ================================================================ 布局

    private fun updateLayout() {
        val sr = ScaledResolution(mc)
        width = sr.scaledWidth
        height = sr.scaledHeight

        panelW = min(width - 24f, 680f).coerceAtLeast(280f)
        panelH = min(height - 12f, 360f).coerceAtLeast(200f)
        panelX = (width - panelW) / 2f
        panelY = (height - panelH) / 2f

        val titleFont = Fonts.fontFluxTitle
        val labelFont = Fonts.fontFluxRoboto
        val titleH = titleFont.height.toFloat()
        val labelH = labelFont.height.toFloat()

        val innerX = panelX + 20f
        val innerW = panelW - 40f
        val btnY = panelY + panelH - 36f
        backRect[0] = innerX; backRect[1] = btnY; backRect[2] = 92f; backRect[3] = 24f
        applyRect[0] = innerX + innerW - 92f; applyRect[1] = btnY; applyRect[2] = 92f; applyRect[3] = 24f
        customRect[0] = innerX + innerW - 82f; customRect[1] = panelY + 11f; customRect[2] = 82f; customRect[3] = 20f
        headerTitleY = panelY + 14f
        contentX0 = innerX
        contentX1 = innerX + innerW
        val baseContentY0 = panelY + 14f + titleH + 8f
        if (category == Category.WALLPAPER && weInstalled) {
            qualityRowH = 20f
            qualityRowY = baseContentY0 + 2f
            val btnFont = Fonts.fontFluxSans
            val labelW = labelFont.getStringWidth("Quality") + 12f
            val textW = WallpaperEngine.Quality.entries.maxOf { quality ->
                btnFont.getStringWidth("${quality.label} ${quality.maxWidth}")
            }
            val btnW = textW.coerceAtLeast(40) + 18f
            val gap = 6f
            WallpaperEngine.Quality.entries.forEachIndexed { i, _ ->
                val r = qualityRects[i]
                r[0] = contentX0 + labelW + i * (btnW + gap)
                r[1] = qualityRowY
                r[2] = btnW
                r[3] = qualityRowH
            }
            contentY0 = qualityRowY + qualityRowH + 10f
        } else {
            contentY0 = baseContentY0
        }
        contentY1 = btnY - 10f

        // 主界面：上三大分类 + 下布局
        val stylePerRow = 5
        val styleRows = (MainMenuStyles.STYLES.size + stylePerRow - 1) / stylePerRow
        val styleGap = if (panelH < 300f) 4f else 6f
        val styleH = if (panelH < 300f) 17f else 20f
        val styleW = (innerW - (stylePerRow - 1) * 6f) / stylePerRow
        val styleBlockH = styleRows * styleH + (styleRows - 1) * styleGap

        mainCatLabelY = panelY + 14f + titleH + 10f
        val catY = mainCatLabelY + labelH + 5f
        val catGap = 12f
        val catW = (innerW - 2 * catGap) / 3f
        val maxCatH = (btnY - 8f) - (catY + 12f + labelH + 5f + styleBlockH)
        val desiredCatH = catW * 9f / 16f
        val catH = min(desiredCatH, maxOf(maxCatH, 50f))
        for (i in 0 until 3) {
            categoryRects[i][0] = innerX + i * (catW + catGap)
            categoryRects[i][1] = catY
            categoryRects[i][2] = catW
            categoryRects[i][3] = catH
        }
        mainLayoutLabelY = catY + catH + 12f
        val styleY = mainLayoutLabelY + labelH + 5f
        if (styleRects.size != MainMenuStyles.STYLES.size) {
            styleRects = List(MainMenuStyles.STYLES.size) { FloatArray(4) }
        }
        MainMenuStyles.STYLES.forEachIndexed { i, _ ->
            val r = i / stylePerRow
            val c = i % stylePerRow
            val rect = styleRects[i]
            rect[0] = innerX + c * (styleW + 6f)
            rect[1] = styleY + r * (styleH + styleGap)
            rect[2] = styleW
            rect[3] = styleH
        }

        rebuildCards()
    }

    private fun rebuildCards() {
        val cat = category
        if (cat == null || flip < 0.5f && flipTarget <= 0.5f) {
            cards = emptyList()
            maxScroll = 0f
            return
        }
        val count = itemCount(cat)
        val availW = contentX1 - contentX0
        gridCols = if (availW >= 560f) 3 else 2
        cardGap = if (gridCols == 3) 12f else 10f
        cardW = (availW - cardGap * (gridCols - 1)) / gridCols
        if (cat == Category.SHADERS) {
            // Shader 只显示「编号 + 名字」的紧凑列表项，不提供预览框
            previewH = 0f
            cardGapY = 8f
            cardH = 24f
        } else {
            previewH = cardW * 9f / 16f
            cardGapY = cardGap
            cardH = previewH + 24f
        }
        val rows = ceil(count / gridCols.toDouble()).toInt().coerceAtLeast(1)
        val totalH = rows * cardH + (rows - 1) * cardGapY
        maxScroll = max(0f, totalH - (contentY1 - contentY0))
        scrollTarget = scrollTarget.coerceIn(0f, maxScroll)
        scroll = scroll.coerceIn(0f, maxScroll)
        cards = (0 until count).map { i ->
            val r = i / gridCols
            val c = i % gridCols
            CardHit(
                contentX0 + c * (cardW + cardGap),
                contentY0 + r * (cardH + cardGapY),
                cardW, cardH, i
            )
        }
    }

    private fun itemCount(cat: Category): Int = when (cat) {
        Category.IMAGES -> imageCount
        Category.SHADERS -> shaderItems.size
        Category.WALLPAPER -> weItems.size
    }

    private fun imageIndexAt(pos: Int): Int = pos + 1

    // ================================================================ 渲染主循环

    override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
        val scaled = ScaledResolution(mc)
        if (panelW <= 0f || scaled.scaledWidth != width || scaled.scaledHeight != height) updateLayout()
        syncWallpaperEngineData()

        // 背景单独应用模糊（参考 Client 分类的 Better 模糊管线）：先绘制主菜单背景，再做一次全屏 Better 模糊，
        // 后续面板/卡片直接叠加在模糊背景上（UI 本身保持清晰）
        HudBlur.advanceFrame()
        MainMenuStyles.drawMenuBackground(width, height, 0)
        HudBlur.blur(0f, 0f, width.toFloat(), height.toFloat(), mode = "Better", glow = false)

        val dt = RenderUtils.deltaTime.toFloat().coerceIn(0f, 200f)
        if (openProgress < 1f) openProgress = min(1f, openProgress + dt / 280f)
        val oldFlip = flip
        when {
            flip < flipTarget -> flip = min(flipTarget, flip + dt / 260f)
            flip > flipTarget -> flip = max(flipTarget, flip - dt / 260f)
        }
        if (oldFlip < 0.5f && flip >= 0.5f) onCategoryShown()

        // 分类页滚动平滑动画
        if (flip >= 0.5f) {
            val k = 1f - exp(-dt / 75f)
            scroll += (scrollTarget - scroll) * k
            scroll = scroll.coerceIn(0f, maxScroll)
        }

        val ease = 1f - (1f - openProgress) * (1f - openProgress) * (1f - openProgress)
        val openScale = 0.90f + 0.10f * ease
        val flipAngle = flip * PI.toFloat()
        val flipScaleX = abs(cos(flipAngle))
        val sx = openScale * flipScaleX
        val sy = openScale
        val settled = openProgress >= 0.999f && (flip <= 0.0001f || flip >= 0.9999f)
        val showCategory = flip >= 0.5f

        GlStateManager.pushMatrix()
        try {
            // 整体围绕屏幕中心缩放：进入时放大入场，切换分类时横向翻转
            GlStateManager.translate(width / 2f, height / 2f, 0f)
            GlStateManager.scale(sx, sy, 1f)
            GlStateManager.translate(-width / 2f, -height / 2f, 0f)

            drawPanel(settled)
            if (showCategory) {
                drawCategoryPage(mouseX, mouseY, settled, sx, sy)
            } else {
                drawMainPage(mouseX, mouseY, settled)
            }
        } finally {
            GlStateManager.popMatrix()
        }

        super.drawScreen(mouseX, mouseY, partialTicks)
    }

    private fun drawPanel(settled: Boolean) {
        RenderUtils.drawRoundedRect(
            panelX, panelY, panelX + panelW, panelY + panelH,
            Color(15, 17, 24, if (settled) 118 else 208).rgb, 12f
        )
        RenderUtils.drawRoundedBorder(
            panelX, panelY, panelX + panelW, panelY + panelH,
            1.2f, Color(255, 255, 255, if (settled) 58 else 38).rgb, 12f
        )
    }

    // ================================================================ 主界面

    private fun drawMainPage(mouseX: Int, mouseY: Int, settled: Boolean) {
        val titleFont = Fonts.fontFluxTitle
        val labelFont = Fonts.fontFluxRoboto
        val btnFont = Fonts.fontFluxSans
        val dt = RenderUtils.deltaTime.toFloat().coerceIn(0f, 200f)
        val hoverK = 1f - exp(-dt / 90f)

        titleFont.drawString("Menu Settings", panelX + 22f, headerTitleY, textPrimary.rgb)
        labelFont.drawString("Background", panelX + 22f, mainCatLabelY, textSoft.rgb)

        val activeCat = activeCategory()
        val categories = Category.values()
        for (i in categories.indices) {
            val cat = categories[i]
            val r = categoryRects[i]
            val hovered = isHoveringRect(mouseX, mouseY, r[0], r[1], r[2], r[3])
            catHovers[i] += ((if (hovered) 1f else 0f) - catHovers[i]) * hoverK
            val hover = catHovers[i]
            val scale = 1f + 0.025f * hover
            val cx = r[0] + r[2] / 2f
            val cy = r[1] + r[3] / 2f

            RenderUtils.drawRoundedRect(
                r[0], r[1], r[0] + r[2], r[1] + r[3],
                Color(11, 13, 19, if (settled) 150 else 220).rgb, 8f
            )

            GlStateManager.pushMatrix()
            try {
                if (hover > 0.001f) {
                    GlStateManager.translate(cx, cy, 0f)
                    GlStateManager.scale(scale, scale, 1f)
                    GlStateManager.translate(-cx, -cy, 0f)
                }
                drawCategoryPreview(cat, r, hover, settled)
                // 底部文字加深色渐变，保证标题可读
                drawVerticalGradient(
                    r[0] + 2f, r[1] + r[3] - 40f, r[0] + r[2] - 2f, r[1] + r[3] - 2f,
                    Color(0, 0, 0, 0), Color(0, 0, 0, 215)
                )
                btnFont.drawString(fitText(btnFont, cat.title, r[2] - 20f), r[0] + 10f, r[1] + r[3] - 31f, textPrimary.rgb)
                val sub = categorySubtitle(cat)
                labelFont.drawString(fitText(labelFont, sub, r[2] - 20f), r[0] + 10f, r[1] + r[3] - 14f, Color(205, 211, 224).rgb)

                val active = cat == activeCat
                if (active) {
                    val badgeW = labelFont.getStringWidth("Active") + 12f
                    val bx = r[0] + r[2] - badgeW - 8f
                    RenderUtils.drawRoundedRect(bx, r[1] + 8f, bx + badgeW, r[1] + 8f + labelFont.height + 5f, Color(255, 255, 255, 62).rgb, 6f)
                    labelFont.drawString("Active", bx + 6f, r[1] + 10f, textPrimary.rgb)
                }

                val borderColor = when {
                    active -> Color(255, 255, 255, 215).rgb
                    hovered -> Color(255, 255, 255, 135).rgb
                    else -> Color(255, 255, 255, 46).rgb
                }
                RenderUtils.drawRoundedBorder(r[0], r[1], r[0] + r[2], r[1] + r[3], if (active) 1.6f else 1f, borderColor, 8f)
            } finally {
                GlStateManager.popMatrix()
            }
        }

        labelFont.drawString("Menu Layout", panelX + 22f, mainLayoutLabelY, textSoft.rgb)
        MainMenuStyles.STYLES.forEachIndexed { i, style ->
            val r = styleRects[i]
            val hovered = isHoveringRect(mouseX, mouseY, r[0], r[1], r[2], r[3])
            styleHovers[i] += ((if (hovered) 1f else 0f) - styleHovers[i]) * hoverK
            val hover = styleHovers[i]
            val selected = style == selectedStyle
            val base = if (selected) accent.rgb else Color(27, 30, 41, if (settled) 200 else 230).rgb
            RenderUtils.drawRoundedRect(r[0], r[1], r[0] + r[2], r[1] + r[3], base, 4f)
            if (hover > 0.02f && !selected) {
                RenderUtils.drawRoundedRect(r[0], r[1], r[0] + r[2], r[1] + r[3], Color(255, 255, 255, (42 * hover).toInt()).rgb, 4f)
            }
            val border = if (selected) Color(255, 255, 255, 175).rgb else Color(255, 255, 255, (30 + 45 * hover).toInt()).rgb
            RenderUtils.drawRoundedBorder(r[0], r[1], r[0] + r[2], r[1] + r[3], 1f, border, 4f)
            btnFont.drawCenteredString(
                MainMenuStyles.displayName(style),
                r[0] + r[2] / 2f,
                r[1] + r[3] / 2f - btnFont.height / 2f,
                if (selected) Color(255, 255, 255).rgb else Color(210, 215, 227).rgb,
                false
            )
        }

        backHover += ((if (isHoveringRect(mouseX, mouseY, backRect[0], backRect[1], backRect[2], backRect[3])) 1f else 0f) - backHover) * hoverK
        applyHover += ((if (isHoveringRect(mouseX, mouseY, applyRect[0], applyRect[1], applyRect[2], applyRect[3])) 1f else 0f) - applyHover) * hoverK
        drawFooterButton(backRect, "Back", backHover, false, btnFont)
        drawFooterButton(applyRect, "Apply", applyHover, true, btnFont)
    }

    private fun categorySubtitle(cat: Category): String = when (cat) {
        Category.IMAGES -> "$imageCount built-in images"
        Category.SHADERS -> "${shaderItems.size} presets"
        Category.WALLPAPER -> when {
            !weInstalled -> "Not installed"
            weItems.size <= 1 -> "Sync with desktop"
            else -> "Desktop + ${weItems.size - 1} wallpapers"
        }
    }

    private fun drawCategoryPreview(cat: Category, r: FloatArray, hover: Float, settled: Boolean) {
        val inset = 3f
        val px = r[0] + inset
        val py = r[1] + inset
        val pw = r[2] - inset * 2
        val ph = r[3] - inset * 2
        when (cat) {
            Category.IMAGES -> drawCoverTexture(ninaResource, 16f / 9f, px, py, pw, ph, 1f + 0.03f * hover)
            Category.SHADERS -> {
                // Shader 背景不需要预览，使用静态深色占位
                RenderUtils.drawRoundedRect(px, py, px + pw, py + ph, Color(11, 13, 20, 255).rgb, 5f)
            }
            Category.WALLPAPER -> {
                val state = requestPreview("desktop", desktopPreviewFile)
                val resource = state.resource
                if (resource != null) {
                    drawCoverTexture(resource, 16f / 9f, px, py, pw, ph, 1f + 0.03f * hover)
                } else {
                    // 没有桌面壁纸（或尚未加载到预览）使用纯黑背景
                    RenderUtils.drawRoundedRect(px, py, px + pw, py + ph, Color(0, 0, 0, 255).rgb, 5f)
                }
            }
        }
    }

    // ================================================================ 分类选择页

    private fun drawCategoryPage(mouseX: Int, mouseY: Int, settled: Boolean, sx: Float, sy: Float) {
        val cat = category ?: return
        val titleFont = Fonts.fontFluxTitle
        val labelFont = Fonts.fontFluxRoboto
        val btnFont = Fonts.fontFluxSans
        val dt = RenderUtils.deltaTime.toFloat().coerceIn(0f, 200f)
        val hoverK = 1f - exp(-dt / 90f)

        titleFont.drawString(cat.title, panelX + 22f, headerTitleY, textPrimary.rgb)
        val titleH = titleFont.height.toFloat()
        val countText = when (cat) {
            Category.IMAGES -> "$imageCount images"
            Category.SHADERS -> "${shaderItems.size} shaders"
            Category.WALLPAPER -> when {
                !weInstalled -> "Not installed"
                weItems.size <= 1 -> "Follow desktop"
                else -> "${weItems.size - 1} wallpapers"
            }
        }
        val rightLimit = if (cat == Category.IMAGES) customRect[0] - 10f else panelX + panelW - 20f
        labelFont.drawString(
            countText,
            rightLimit - labelFont.getStringWidth(countText),
            headerTitleY + titleH - labelFont.height,
            textMuted.rgb
        )

        if (cat == Category.WALLPAPER && weInstalled) {
            drawQualitySelector(mouseX, mouseY, hoverK)
        }

        if (cat == Category.IMAGES) {
            val hovered = isHoveringRect(mouseX, mouseY, customRect[0], customRect[1], customRect[2], customRect[3])
            customHover += ((if (hovered) 1f else 0f) - customHover) * hoverK
            val customActive = AirPlus.background != null && !MainMenuStyles.isWallpaperEngineActive()
            val base = if (customActive) accent.rgb else Color(27, 30, 41, 220).rgb
            RenderUtils.drawRoundedRect(customRect[0], customRect[1], customRect[0] + customRect[2], customRect[1] + customRect[3], base, 5f)
            if (customHover > 0.02f) {
                RenderUtils.drawRoundedRect(
                    customRect[0], customRect[1], customRect[0] + customRect[2], customRect[1] + customRect[3],
                    Color(255, 255, 255, (42 * customHover).toInt()).rgb, 5f
                )
            }
            RenderUtils.drawRoundedBorder(
                customRect[0], customRect[1], customRect[0] + customRect[2], customRect[1] + customRect[3],
                1f, Color(255, 255, 255, 65).rgb, 5f
            )
            btnFont.drawCenteredString(
                "Custom",
                customRect[0] + customRect[2] / 2f,
                customRect[1] + customRect[3] / 2f - btnFont.height / 2f,
                textPrimary.rgb,
                false
            )
        }

        if (cat == Category.WALLPAPER && !weInstalled) {
            val cy = (contentY0 + contentY1) / 2f
            btnFont.drawCenteredString(
                "Wallpaper Engine was not found on this computer.",
                panelX + panelW / 2f, cy - 10f, textPrimary.rgb, false
            )
            labelFont.drawCenteredString(
                "Install and run Wallpaper Engine, then reopen this menu.",
                panelX + panelW / 2f, cy + 8f, textMuted.rgb, false
            )
        } else {
            drawSelectionCards(cat, mouseX, mouseY, settled, sx, sy, dt, hoverK)
        }

        val hint = "Click to apply  ·  Scroll to browse  ·  Esc / Back to flip"
        btnFont.drawCenteredString(
            hint, panelX + panelW / 2f, contentY1 + 12f, Color(205, 211, 224).rgb, false
        )
        backHover += ((if (isHoveringRect(mouseX, mouseY, backRect[0], backRect[1], backRect[2], backRect[3])) 1f else 0f) - backHover) * hoverK
        drawFooterButton(backRect, "Back", backHover, false, btnFont)
    }

    private fun drawQualitySelector(mouseX: Int, mouseY: Int, hoverK: Float) {
        val labelFont = Fonts.fontFluxRoboto
        val btnFont = Fonts.fontFluxSans
        labelFont.drawString(
            "Quality",
            contentX0,
            qualityRowY + (qualityRowH - labelFont.height) / 2f,
            textSoft.rgb
        )
        val current = WallpaperEngine.currentQuality()
        WallpaperEngine.Quality.entries.forEachIndexed { i, quality ->
            val r = qualityRects[i]
            val hovered = isHoveringRect(mouseX, mouseY, r[0], r[1], r[2], r[3])
            qualityHovers[i] += ((if (hovered) 1f else 0f) - qualityHovers[i]) * hoverK
            val hover = qualityHovers[i]
            val selected = quality == current
            val base = if (selected) accent.rgb else Color(27, 30, 41, 200).rgb
            RenderUtils.drawRoundedRect(r[0], r[1], r[0] + r[2], r[1] + r[3], base, 4f)
            if (hover > 0.02f && !selected) {
                RenderUtils.drawRoundedRect(
                    r[0], r[1], r[0] + r[2], r[1] + r[3],
                    Color(255, 255, 255, (42 * hover).toInt()).rgb, 4f
                )
            }
            val border = if (selected) {
                Color(255, 255, 255, 175).rgb
            } else {
                Color(255, 255, 255, (30 + 45 * hover).toInt()).rgb
            }
            RenderUtils.drawRoundedBorder(r[0], r[1], r[0] + r[2], r[1] + r[3], 1f, border, 4f)
            btnFont.drawCenteredString(
                "${quality.label} ${quality.maxWidth}",
                r[0] + r[2] / 2f,
                r[1] + r[3] / 2f - btnFont.height / 2f,
                if (selected) Color(255, 255, 255).rgb else Color(210, 215, 227).rgb,
                false
            )
        }
    }

    private fun drawSelectionCards(
        cat: Category, mouseX: Int, mouseY: Int, settled: Boolean, sx: Float, sy: Float,
        dt: Float, hoverK: Float
    ) {
        val visible = cards.filter { c ->
            val y = c.y - scroll
            y + c.h > contentY0 && y < contentY1
        }
        if (visible.isEmpty()) return

        // 选中态上下文只算一次
        val currentBgIndex = MainMenuStyles.backgroundImageIndex(ClientConfiguration.customMenuBackgroundImageIndex)
        val weActive = MainMenuStyles.isWallpaperEngineActive()
        val weSpec = if (cat == Category.WALLPAPER && weActive) MainMenuStyles.currentWallpaperEngineSpec() else null
        val weFollowSelected = weActive && (weSpec.isNullOrEmpty() || weSpec.equals("desktop", ignoreCase = true))
        val weSelectedDir = if (weActive && !weSpec.isNullOrEmpty() && !weSpec.equals("desktop", ignoreCase = true)) {
            File(weSpec).absoluteFile.parentFile?.absolutePath
        } else null

        // 内容区域裁剪（跟随整体翻转/放大变换）
        val factor = ScaledResolution(mc).scaleFactor
        val cx = width / 2f
        val cy = height / 2f
        val scX = cx + (contentX0 - cx) * sx
        val scY = cy + (contentY0 - cy) * sy
        val scW = (contentX1 - contentX0) * sx
        val scH = (contentY1 - contentY0) * sy
        GL11.glEnable(GL11.GL_SCISSOR_TEST)
        GL11.glScissor(
            (scX * factor).toInt(),
            (mc.displayHeight - (scY + scH) * factor).toInt(),
            (scW * factor).toInt().coerceAtLeast(1),
            (scH * factor).toInt().coerceAtLeast(1)
        )
        try {
            val selectedFlags = HashMap<Int, Boolean>()
            for (c in visible) {
                val selected = when (cat) {
                    Category.IMAGES -> imageIndexAt(c.index) == currentBgIndex
                    Category.SHADERS -> shaderItems.getOrNull(c.index)?.let { item ->
                        currentBgIndex == item.configIndex && (item.shaderPos != null || AirPlus.background == null)
                    } == true
                    Category.WALLPAPER -> weItems.getOrNull(c.index)?.let { item ->
                        if (item.followDesktop) weFollowSelected else {
                            val dir = weSelectedDir ?: return@let false
                            item.entry?.projectFile?.absoluteFile?.parentFile?.absolutePath?.equals(dir, ignoreCase = true) == true
                        }
                    } == true
                }
                selectedFlags[c.index] = selected
            }
            // 选中的卡片最后绘制，放大后盖在相邻卡片之上
            val ordered = visible.sortedBy { if (selectedFlags[it.index] == true) 1 else 0 }
            for (c in ordered) {
                drawSelectionCard(cat, c, mouseX, mouseY, settled, dt, selectedFlags[c.index] == true)
            }
        } finally {
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
        }
    }

    private fun drawSelectionCard(
        cat: Category, card: CardHit, mouseX: Int, mouseY: Int, settled: Boolean,
        dt: Float, selected: Boolean
    ) {
        val y = card.y - scroll
        val hovered = mouseY in contentY0.toInt()..contentY1.toInt() &&
            mouseX >= card.x && mouseX <= card.x + card.w && mouseY >= y && mouseY <= y + card.h
        val selA = updateAnim(selectAnims, card.index, if (selected) 1f else 0f, dt)
        val hovA = updateAnim(hoverAnims, card.index, if (hovered) 1f else 0f, dt)
        if (cat == Category.SHADERS) {
            drawShaderItemCard(card, y, selected, selA, hovA)
            return
        }
        val scale = 1f + 0.06f * selA + 0.02f * hovA
        val cx = card.x + card.w / 2f
        val cy = y + card.h / 2f

        // 选中卡片：底部绘制白色方形并做柔化（多层扩展近似模糊），形成外围白色高亮
        if (selA > 0.01f) {
            val sw = card.w * scale
            val sh = card.h * scale
            drawBlurredWhiteSquare(cx - sw / 2f, cy - sh / 2f, sw, sh, 10f, selA)
        }

        GlStateManager.pushMatrix()
        try {
            if (scale != 1f) {
                GlStateManager.translate(cx, cy, 0f)
                GlStateManager.scale(scale, scale, 1f)
                GlStateManager.translate(-cx, -cy, 0f)
            }
            // 卡片深色底（若已铺模糊背景则保持半透明让模糊透出）
            RenderUtils.drawRoundedRect(
                card.x, y, card.x + card.w, y + card.h,
                Color(16, 18, 26, if (settled) 160 else 220).rgb, 7f
            )

            val inset = 3f
            val px = card.x + inset
            val py = y + inset
            val pw = card.w - inset * 2
            val ph = previewH - inset
            val zoom = 1f + 0.05f * hovA + 0.04f * selA
            when (cat) {
                Category.IMAGES -> {
                    val imageIndex = imageIndexAt(card.index)
                    val resource = MainMenuStyles.BACKGROUND_IMAGES.getOrNull(imageIndex - 1)
                    if (resource != null) {
                        drawCoverTexture(resource, 16f / 9f, px, py, pw, ph, zoom)
                    }
                }
                Category.SHADERS -> {
                    // Shader 背景不提供预览，使用静态深色占位
                    RenderUtils.drawRect(px, py, px + pw, py + ph, Color(11, 13, 20, 255).rgb)
                }
                Category.WALLPAPER -> {
                    val item = weItems.getOrNull(card.index)
                    val file = if (item?.followDesktop == true) desktopPreviewFile else item?.entry?.previewFile
                    val key = if (item?.followDesktop == true) "desktop" else "we:${item?.entry?.id ?: card.index}"
                    val state = requestPreview(key, file)
                    val resource = state.resource
                    if (resource != null) {
                        drawCoverTexture(resource, 16f / 9f, px, py, pw, ph, zoom)
                    } else {
                        RenderUtils.drawRect(px, py, px + pw, py + ph, Color(0, 0, 0, 255).rgb)
                    }
                    val badge = item?.entry?.type
                    if (!badge.isNullOrBlank()) {
                        val labelFont = Fonts.fontFluxRoboto
                        val badgeW = labelFont.getStringWidth(badge) + 8f
                        RenderUtils.drawRoundedRect(
                            px + pw - badgeW - 4f, py + 4f, px + pw - 4f, py + 4f + labelFont.height + 4f,
                            Color(0, 0, 0, 150).rgb, 3f
                        )
                        labelFont.drawString(badge, px + pw - badgeW, py + 6f, textPrimary.rgb)
                    }
                }
            }

            // 标题区
            val btnFont = Fonts.fontFluxSans
            val title = when (cat) {
                Category.IMAGES -> MainMenuStyles.BACKGROUND_IMAGE_NAMES.getOrNull(imageIndexAt(card.index)) ?: ""
                Category.SHADERS -> shaderItems.getOrNull(card.index)?.label ?: ""
                Category.WALLPAPER -> when {
                    weItems.getOrNull(card.index)?.followDesktop == true -> "Follow Desktop"
                    else -> weItems.getOrNull(card.index)?.entry?.title ?: ""
                }
            }
            val titleColor = if (selected) Color(255, 255, 255).rgb else Color(224, 228, 238).rgb
            btnFont.drawString(
                fitText(btnFont, title, card.w - 16f),
                card.x + 8f,
                y + previewH + (24f - btnFont.height) / 2f,
                titleColor
            )

            val borderColor = when {
                selected -> Color(255, 255, 255, 235).rgb
                hovered -> Color(255, 255, 255, 150).rgb
                else -> Color(255, 255, 255, 46).rgb
            }
            RenderUtils.drawRoundedBorder(
                card.x, y, card.x + card.w, y + card.h,
                if (selected) 1.6f else 1f, borderColor, 7f
            )
        } finally {
            GlStateManager.popMatrix()
        }
    }

    /** Shader 选择项：仅显示「编号 + 名字」的紧凑条目（无预览框）。 */
    private fun drawShaderItemCard(card: CardHit, y: Float, selected: Boolean, selA: Float, hovA: Float) {
        val sel = selA.coerceIn(0f, 1f)
        val hov = hovA.coerceIn(0f, 1f)
        val x = card.x
        val w = card.w
        val h = card.h

        RenderUtils.drawRoundedRect(x, y, x + w, y + h, Color(24, 27, 36, 215).rgb, 5f)
        if (sel > 0.01f) {
            RenderUtils.drawRoundedRect(
                x, y, x + w, y + h,
                Color(accent.red, accent.green, accent.blue, (accent.alpha * sel).toInt()).rgb, 5f
            )
        }
        if (hov > 0.01f && sel < 0.99f) {
            RenderUtils.drawRoundedRect(
                x, y, x + w, y + h,
                Color(255, 255, 255, (46 * hov * (1 - sel)).toInt()).rgb, 5f
            )
        }
        val border = if (sel > 0.01f) {
            lerpColor(Color(255, 255, 255, 46).rgb, Color(255, 255, 255, 225).rgb, sel)
        } else {
            Color(255, 255, 255, (36 + 100 * hov).toInt().coerceIn(0, 255)).rgb
        }
        RenderUtils.drawRoundedBorder(x, y, x + w, y + h, if (selected) 1.4f else 1f, border, 5f)

        val font = Fonts.fontFluxSans
        val cy = y + (h - font.height) / 2f
        val number = (card.index + 1).toString().padStart(2, '0')
        val numColor = if (selected) Color(255, 255, 255, 225).rgb else Color(124, 170, 240).rgb
        val nameColor = lerpColor(Color(212, 217, 229).rgb, Color(255, 255, 255).rgb, sel)
        font.drawString(number, x + 8f, cy, numColor)
        val nameX = x + 8f + font.getStringWidth(number) + 7f
        val name = shaderItems.getOrNull(card.index)?.label.orEmpty()
        font.drawString(fitText(font, name, x + w - 8f - nameX), nameX, cy, nameColor)
    }

    private fun lerpColor(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val a = ((from ushr 24 and 0xFF) + ((to ushr 24 and 0xFF) - (from ushr 24 and 0xFF)) * k).toInt()
        val r = ((from ushr 16 and 0xFF) + ((to ushr 16 and 0xFF) - (from ushr 16 and 0xFF)) * k).toInt()
        val g = ((from ushr 8 and 0xFF) + ((to ushr 8 and 0xFF) - (from ushr 8 and 0xFF)) * k).toInt()
        val b = ((from and 0xFF) + ((to and 0xFF) - (from and 0xFF)) * k).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** 选中卡片外围白色高亮：白色方形 + 多层扩展叠加模拟模糊光晕。 */
    private fun drawBlurredWhiteSquare(x: Float, y: Float, w: Float, h: Float, radius: Float, strength: Float) {
        if (strength <= 0.01f) return
        val layers = 8
        val maxExpand = 13f
        for (i in layers downTo 1) {
            val f = i / layers.toFloat()
            val expand = maxExpand * f
            val alpha = (strength * 26f * (1f - f * 0.72f)).toInt().coerceIn(0, 255)
            if (alpha > 0) {
                RenderUtils.drawRoundedRect(
                    x - expand, y - expand, x + w + expand, y + h + expand,
                    Color(255, 255, 255, alpha).rgb, radius + expand
                )
            }
        }
        // 贴近卡片的亮边
        RenderUtils.drawRoundedRect(
            x - 2f, y - 2f, x + w + 2f, y + h + 2f,
            Color(255, 255, 255, (strength * 44f).toInt().coerceIn(0, 255)).rgb, radius + 2f
        )
    }

    // ================================================================ 预览绘制

    /** 按 cover 方式将纹理裁剪填充到矩形内（支持 UV 缩放模拟卡片内放大并裁剪）。 */
    private fun drawCoverTexture(
        texture: ResourceLocation, srcAspect: Float,
        x: Float, y: Float, w: Float, h: Float, zoom: Float, color: Color = Color.WHITE
    ) {
        if (w <= 0f || h <= 0f) return
        val targetAspect = w / h
        var u0 = 0f
        var v0 = 0f
        var u1 = 1f
        var v1 = 1f
        if (srcAspect > targetAspect) {
            val visible = targetAspect / srcAspect
            val crop = (1f - visible) / 2f
            u0 = crop
            u1 = 1f - crop
        } else if (srcAspect < targetAspect) {
            val visible = srcAspect / targetAspect
            val crop = (1f - visible) / 2f
            v0 = crop
            v1 = 1f - crop
        }
        if (zoom > 1.0001f) {
            val cu = (u0 + u1) / 2f
            val cv = (v0 + v1) / 2f
            val hu = (u1 - u0) / (2f * zoom)
            val hv = (v1 - v0) / (2f * zoom)
            u0 = cu - hu
            u1 = cu + hu
            v0 = cv - hv
            v1 = cv + hv
        }

        GlStateManager.pushMatrix()
        GlStateManager.disableDepth()
        GlStateManager.enableBlend()
        GlStateManager.depthMask(false)
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO)
        GlStateManager.color(color.red / 255f, color.green / 255f, color.blue / 255f, color.alpha / 255f)
        mc.textureManager.bindTexture(texture)
        try {
            drawWithTessellatorWorldRenderer {
                begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX)
                pos(x.toDouble(), (y + h).toDouble(), 0.0).tex(u0.toDouble(), v1.toDouble()).endVertex()
                pos((x + w).toDouble(), (y + h).toDouble(), 0.0).tex(u1.toDouble(), v1.toDouble()).endVertex()
                pos((x + w).toDouble(), y.toDouble(), 0.0).tex(u1.toDouble(), v0.toDouble()).endVertex()
                pos(x.toDouble(), y.toDouble(), 0.0).tex(u0.toDouble(), v0.toDouble()).endVertex()
            }
        } finally {
            GlStateManager.color(1f, 1f, 1f, 1f)
            GlStateManager.depthMask(true)
            GlStateManager.enableDepth()
            GlStateManager.disableBlend()
            GlStateManager.popMatrix()
        }
    }

    private fun drawVerticalGradient(x1: Float, y1: Float, x2: Float, y2: Float, top: Color, bottom: Color) {
        GlStateManager.pushMatrix()
        GlStateManager.disableTexture2D()
        GlStateManager.enableBlend()
        GlStateManager.disableAlpha()
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO)
        GlStateManager.shadeModel(GL11.GL_SMOOTH)
        val tessellator = Tessellator.getInstance()
        val buffer = tessellator.worldRenderer
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR)
        val ta = top.alpha / 255f
        val tr = top.red / 255f
        val tg = top.green / 255f
        val tb = top.blue / 255f
        val ba = bottom.alpha / 255f
        val br = bottom.red / 255f
        val bg = bottom.green / 255f
        val bb = bottom.blue / 255f
        buffer.pos(x2.toDouble(), y1.toDouble(), 0.0).color(tr, tg, tb, ta).endVertex()
        buffer.pos(x1.toDouble(), y1.toDouble(), 0.0).color(tr, tg, tb, ta).endVertex()
        buffer.pos(x1.toDouble(), y2.toDouble(), 0.0).color(br, bg, bb, ba).endVertex()
        buffer.pos(x2.toDouble(), y2.toDouble(), 0.0).color(br, bg, bb, ba).endVertex()
        tessellator.draw()
        GlStateManager.shadeModel(GL11.GL_FLAT)
        GlStateManager.disableBlend()
        GlStateManager.enableAlpha()
        GlStateManager.enableTexture2D()
        GlStateManager.popMatrix()
    }

    // ================================================================ 预览异步加载

    private fun requestPreview(key: String, file: File?): PreviewState {
        val state = previews.getOrPut(key) { PreviewState() }
        if (state.requested) return state
        state.requested = true
        if (file == null || !file.isFile) {
            state.failed = true
            return state
        }
        SharedScopes.IO.launch {
            val image = decodePreview(file)
            Minecraft.getMinecraft().addScheduledTask {
                if (closed || state.resource != null) return@addScheduledTask
                if (image == null) {
                    state.failed = true
                    return@addScheduledTask
                }
                try {
                    val resource = ResourceLocation("airplus/ms_preview_${Integer.toHexString(key.hashCode())}.png")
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

    // ================================================================ 交互

    private fun activeCategory(): Category? {
        val idx = MainMenuStyles.backgroundImageIndex(ClientConfiguration.customMenuBackgroundImageIndex)
        return when {
            MainMenuStyles.isWallpaperEngineActive() -> Category.WALLPAPER
            MainMenuStyles.isShaderBackground(idx) -> Category.SHADERS
            idx in 1 until MainMenuStyles.BACKGROUND_IMAGE_NAMES.size -> Category.IMAGES
            idx == 0 && AirPlus.background == null -> Category.SHADERS
            else -> null
        }
    }

    private fun onCategoryShown() {
        scroll = 0f
        scrollTarget = 0f
        hoverAnims.clear()
        selectAnims.clear()
        updateLayout()
        scrollTarget = scrollTarget.coerceIn(0f, maxScroll)
    }

    private fun updateAnim(map: HashMap<Int, Float>, index: Int, target: Float, dt: Float): Float {
        val cur = map[index] ?: 0f
        val k = 1f - exp(-dt / 90f)
        val next = cur + (target - cur) * k
        map[index] = next
        return next
    }

    private fun drawFooterButton(
        rect: FloatArray, label: String, anim: Float, primary: Boolean, font: GameFontRenderer
    ) {
        val base = if (primary) accent.rgb else Color(27, 30, 41, 220).rgb
        RenderUtils.drawRoundedRect(rect[0], rect[1], rect[0] + rect[2], rect[1] + rect[3], base, 6f)
        if (anim > 0.01f) {
            RenderUtils.drawRoundedRect(
                rect[0], rect[1], rect[0] + rect[2], rect[1] + rect[3],
                Color(255, 255, 255, (42 * anim).toInt()).rgb, 6f
            )
        }
        val border = if (primary) Color(255, 255, 255, 95).rgb else Color(255, 255, 255, (45 + 50 * anim).toInt()).rgb
        RenderUtils.drawRoundedBorder(rect[0], rect[1], rect[0] + rect[2], rect[1] + rect[3], 1f, border, 6f)
        font.drawCenteredString(label, rect[0] + rect[2] / 2f, rect[1] + rect[3] / 2f - font.height / 2f, textPrimary.rgb, false)
    }

    override fun handleMouseInput() {
        super.handleMouseInput()
        val dWheel = Mouse.getEventDWheel()
        if (dWheel != 0 && flip >= 0.5f) {
            val amount = if (abs(dWheel) >= 120) dWheel / 120f else dWheel.toFloat()
            scrollTarget = (scrollTarget - amount * 46f).coerceIn(0f, maxScroll)
        }
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        updateLayout()
        if (openProgress < 0.9f) {
            super.mouseClicked(mouseX, mouseY, mouseButton)
            return
        }
        if (flip > 0.001f && flip < 0.999f) {
            super.mouseClicked(mouseX, mouseY, mouseButton)
            return
        }
        val showCategory = flip >= 0.5f
        if (!showCategory) {
            if (mouseButton == 0) {
                val categories = Category.values()
                for (i in categories.indices) {
                    val r = categoryRects[i]
                    if (isHoveringRect(mouseX, mouseY, r[0], r[1], r[2], r[3])) {
                        category = categories[i]
                        flipTarget = 1f
                        scroll = 0f
                        scrollTarget = 0f
                        hoverAnims.clear()
                        selectAnims.clear()
                        updateLayout()
                        return
                    }
                }
                MainMenuStyles.STYLES.forEachIndexed { i, style ->
                    val r = styleRects[i]
                    if (isHoveringRect(mouseX, mouseY, r[0], r[1], r[2], r[3])) {
                        selectedStyle = style
                        return
                    }
                }
                if (isHoveringRect(mouseX, mouseY, backRect[0], backRect[1], backRect[2], backRect[3])) {
                    backToMenu()
                    return
                }
                if (isHoveringRect(mouseX, mouseY, applyRect[0], applyRect[1], applyRect[2], applyRect[3])) {
                    ClientConfiguration.mainMenuStyle = selectedStyle
                    FileManager.saveConfig(valuesConfig)
                    mc.displayGuiScreen(MainMenuStyles.createScreen(selectedStyle) as net.minecraft.client.gui.GuiScreen)
                    return
                }
            }
        } else {
            val cat = category
            if (isHoveringRect(mouseX, mouseY, backRect[0], backRect[1], backRect[2], backRect[3])) {
                flipTarget = 0f
                return
            }
            if (cat == Category.IMAGES && isHoveringRect(mouseX, mouseY, customRect[0], customRect[1], customRect[2], customRect[3])) {
                when (mouseButton) {
                    0 -> MainMenuStyles.pickCustomBackground()
                    1 -> MainMenuStyles.resetCustomBackground()
                }
                return
            }
            if (mouseButton == 0 && cat == Category.WALLPAPER && weInstalled) {
                WallpaperEngine.Quality.entries.forEachIndexed { i, quality ->
                    val r = qualityRects[i]
                    if (isHoveringRect(mouseX, mouseY, r[0], r[1], r[2], r[3])) {
                        ClientConfiguration.wallpaperEngineQuality = quality.label
                        return
                    }
                }
            }
            if (mouseButton == 0 && cat != null && mouseX in contentX0.toInt()..contentX1.toInt() &&
                mouseY in contentY0.toInt()..contentY1.toInt()
            ) {
                for (card in cards) {
                    val y = card.y - scroll
                    if (mouseX >= card.x && mouseX <= card.x + card.w && mouseY >= y && mouseY <= y + card.h) {
                        applyCard(cat, card.index)
                        return
                    }
                }
            }
        }
        super.mouseClicked(mouseX, mouseY, mouseButton)
    }

    private fun applyCard(cat: Category, index: Int) {
        when (cat) {
            Category.IMAGES -> MainMenuStyles.applyBuiltInBackground(imageIndexAt(index))
            Category.SHADERS -> shaderItems.getOrNull(index)?.let {
                MainMenuStyles.applyBuiltInBackground(it.configIndex)
            }
            Category.WALLPAPER -> if (weInstalled) {
                weItems.getOrNull(index)?.let { item ->
                    if (item.followDesktop) {
                        MainMenuStyles.applyWallpaperEngine(WallpaperEngine.Mode.FollowDesktop)
                    } else {
                        item.entry?.let { entry ->
                            MainMenuStyles.applyWallpaperEngine(WallpaperEngine.Mode.Specific, entry.projectFile)
                        }
                    }
                }
            }
        }
    }

    override fun keyTyped(typedChar: Char, keyCode: Int) {
        if (keyCode == 1) {
            if (flipTarget > 0.5f || flip >= 0.5f) {
                flipTarget = 0f
            } else {
                backToMenu()
            }
            return
        }
        super.keyTyped(typedChar, keyCode)
    }

    private fun backToMenu() {
        mc.displayGuiScreen(MainMenuStyles.createScreen(ClientConfiguration.mainMenuStyle) as net.minecraft.client.gui.GuiScreen)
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

    // ================================================================ 工具

    private fun isHoveringRect(mouseX: Int, mouseY: Int, x: Float, y: Float, w: Float, h: Float): Boolean =
        mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h

    private fun fitText(font: GameFontRenderer, text: String, maxWidth: Float): String {
        if (font.getStringWidth(text) <= maxWidth) return text
        var t = text
        while (t.length > 1 && font.getStringWidth("$t...") > maxWidth) t = t.dropLast(1)
        return "$t..."
    }
}
