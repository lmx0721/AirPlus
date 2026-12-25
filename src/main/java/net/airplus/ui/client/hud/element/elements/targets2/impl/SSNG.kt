package net.airplus.ui.client.hud.element.elements.targets2.impl

import net.airplus.features.module.modules.combat.KillAura
import net.airplus.ui.client.hud.element.Border
import net.airplus.ui.client.hud.element.elements.Target2
import net.airplus.ui.client.hud.element.elements.targets2.TargetStyle
import net.airplus.ui.font.Fonts
import net.airplus.utils.GlowUtils
import net.airplus.utils.render.RenderUtils
import net.airplus.utils.render.RenderUtils.RoundedCorners
import net.airplus.utils.render.RoundedUtil
import net.airplus.utils.render.Stencil
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.entity.player.EntityPlayer
import org.lwjgl.opengl.GL11
import java.awt.Color
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.roundToInt

/**
 * SSNG（移植自 SouthsideNextGen TargetHud.java Vanilla 样式）：
 * 圆角面板 + 左侧白色指示条/外发光 + 圆角头像 + 名称（保留格式代码）/Health 文本 + 底部白色血量覆盖条。
 * 原版 197.5x52.5 在 1.8.9 HUD 下偏大，这里按约 0.76 比例缩放为 150x40，字号与位置同步缩放。
 */
class SSNG(inst: Target2) : TargetStyle("SSNG", inst, true) {

    private class BezierValue(private val speed: Float, initial: Float) {
        private var prevValue = initial
        private var scale = 0f
        private var target = initial
        private var startNs = System.nanoTime()

        fun update(newTarget: Float) {
            if (target != newTarget) {
                prevValue = get()
                target = newTarget
                scale = target - prevValue
                startNs = System.nanoTime()
            }
        }

        fun set(value: Float) {
            prevValue = value
            target = value
            scale = 0f
            startNs = System.nanoTime()
        }

        fun get(): Float {
            val elapsed = (System.nanoTime() - startNs) / 1_000_000_000f
            val t = (elapsed * speed).coerceIn(0f, 1f)
            return prevValue + scale * ease(t)
        }

        private fun ease(t0: Float): Float {
            val t = 1f - t0
            val p1 = 0.01f
            val tt = t * t
            val ttt = tt * t
            val q1 = 3f * p1 * ttt - 6f * p1 * tt + 3f * p1 * t
            val q3 = ttt
            return 1f - (q1 + q3)
        }
    }

    private class SsngState {
        val health = BezierValue(3f, 1f)
        val color = BezierValue(10f, 0f)
    }

    private val states = HashMap<EntityPlayer, SsngState>()
    private val fmt = DecimalFormat("0.0", DecimalFormatSymbols(Locale.ENGLISH))

    private val width = 150f
    private val height = 40f
    private val radius = 6f
    private val barWidth = 3f
    private val headSize = 22f
    private val headX = 12f
    private val textX = 44f

    override fun drawTarget(entity: EntityPlayer) {
        val st = states.getOrPut(entity) { SsngState() }
        states.keys.removeAll { it !== entity && (it.isDead || !it.isEntityAlive) }

        val isTarget = entity === KillAura.target
        if (isTarget) {
            st.color.update(1f)
            st.color.set(1f)
        } else {
            st.color.update(0f)
        }
        val colorValue = st.color.get().coerceIn(0f, 1f)
        val whiteAlpha = (150f * colorValue).roundToInt()

        if (isTarget || whiteAlpha > 0) {
            GlowUtils.drawGlow(2.5f, 0f, 1.5f, height, 6, Color(255, 255, 255, if (isTarget) 150 else whiteAlpha))
        }

        RoundedUtil.drawRound(0f, 0f, width, height, radius, Color(34, 35, 38, 191))

        // 左侧白色指示条
        if (isTarget || whiteAlpha > 0) {
            RenderUtils.drawRoundedRect(
                0f, 0f, barWidth, height,
                Color(255, 255, 255, if (isTarget) 255 else whiteAlpha).rgb,
                radius, RoundedCorners.LEFT_ONLY
            )
        }

        // 名称（保留队伍前缀/颜色代码，对应源端 drawTextWithFormatting）与血量文本
        val nameFont = Fonts.mainFontDynamic(28)
        val detailFont = Fonts.mainFontDynamic(22)
        val nameLine = nameFont.visualLineHeight
        val detailLine = detailFont.visualLineHeight
        val lineGap = 2f
        val blockTop = (height - (nameLine + lineGap + detailLine)) / 2f
        val fontColor = getColor(Color.WHITE).rgb
        val name = entity.displayName?.formattedText ?: entity.name
        nameFont.drawString(name, textX, blockTop + 2.75f, fontColor)
        detailFont.drawString(
            "Health: ${fmt.format(entity.health)}",
            textX, blockTop + nameLine + lineGap + 2.75f, fontColor
        )

        // 底部白色血量覆盖条（缓动）
        val rate = (entity.health / entity.maxHealth.coerceAtLeast(1f)).coerceIn(0f, 1f)
        st.health.update(rate)
        val progress = st.health.get().coerceIn(0f, 1f)
        val progressWidth = width * progress
        if (progressWidth > 0.1f) {
            RenderUtils.drawRoundedRect(
                0f, 0f, progressWidth, height,
                getColor(Color(255, 255, 255, 30)).rgb,
                radius,
                if (progress >= 0.999f) RoundedCorners.ALL else RoundedCorners.LEFT_ONLY
            )
        }

        // 圆角头像（在最上层）
        val playerInfo = mc.netHandler.getPlayerInfo(entity.uniqueID)
        if (playerInfo != null) {
            val headY = (height - headSize) / 2f
            try {
                Stencil.write(false)
                GL11.glDisable(GL11.GL_TEXTURE_2D)
                GL11.glEnable(GL11.GL_BLEND)
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
                RenderUtils.fastRoundedRect(headX, headY, headX + headSize, headY + headSize, 5f)
                GL11.glDisable(GL11.GL_BLEND)
                GL11.glEnable(GL11.GL_TEXTURE_2D)
                Stencil.erase(true)
                drawHead(
                    playerInfo.locationSkin,
                    headX.toInt(), headY.toInt(), headSize.toInt(), headSize.toInt(),
                    1f - targetInstance.getFadeProgress()
                )
                Stencil.dispose()
            } catch (e: Exception) {
                Stencil.dispose()
            }
        }
    }

    override fun handleBlur(entity: EntityPlayer) {
        GlStateManager.enableBlend()
        GlStateManager.disableTexture2D()
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0)
        RoundedUtil.drawRound(0f, 0f, width, height, radius, Color.WHITE)
        GlStateManager.enableTexture2D()
        GlStateManager.disableBlend()
    }

    override fun handleShadowCut(entity: EntityPlayer) = handleBlur(entity)

    override fun handleShadow(entity: EntityPlayer) {
        RenderUtils.originalRoundedRect(0f, 0f, width, height, radius, shadowOpaque.rgb)
    }

    override fun getBorder(entity: EntityPlayer?): Border = Border(0f, 0f, width, height)

    override fun cleanup(alive: Set<EntityPlayer>) {
        states.keys.removeAll { it !in alive }
    }
}
