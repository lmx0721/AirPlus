/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.ui.client.hud.element.elements

import net.airplus.features.module.modules.render.SilentHotbarModule
import net.airplus.ui.client.hud.designer.GuiHudDesigner
import net.airplus.ui.client.hud.element.Border
import net.airplus.ui.client.hud.element.Element
import net.airplus.ui.client.hud.element.ElementInfo
import net.airplus.ui.client.hud.element.Side
import net.airplus.ui.font.AWTFontRenderer.Companion.assumeNonVolatile
import net.airplus.ui.font.Fonts
import net.airplus.ui.font.GameFontRenderer
import net.airplus.utils.inventory.ServerHotbar
import net.airplus.utils.inventory.SilentHotbar
import net.airplus.utils.render.HudBlur
import net.airplus.utils.render.RenderUtils.deltaTime
import net.airplus.utils.render.RenderUtils.drawRoundedRect
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.RenderHelper
import net.minecraft.init.Items
import net.minecraft.item.ItemStack
import java.awt.Color
import kotlin.math.max
import kotlin.math.min

/**
 * CustomHUD ServerHand element
 *
 * 显示服务端视角下玩家实际手持的物品（最近一次 C09 / S09 对应的快捷栏槽位），
 * 仅在它和客户端当前渲染的手持物品不一致时出现。
 */
@ElementInfo(name = "ServerHand", single = true)
class ServerHand(
    x: Double = 40.0, y: Double = 40.0, scale: Float = 1F,
    side: Side = Side(Side.Horizontal.LEFT, Side.Vertical.UP),
) : Element("ServerHand", x, y, scale, side) {

    private val fade by boolean("Fade", true)
    private val showName by boolean("ShowName", true)
    private val bgColor by color("BackgroundColor", Color(18, 18, 22, 160))

    private var animAlpha = 0F
    private var displayStack: ItemStack? = null

    private fun valid(stack: ItemStack?): ItemStack? = stack?.takeIf { it.stackSize > 0 }

    private fun sameItem(a: ItemStack?, b: ItemStack?): Boolean {
        if (a == null || b == null) return a == null && b == null
        return a.item === b.item && a.metadata == b.metadata
    }

    override fun drawElement(): Border? {
        val editing = mc.currentScreen is GuiHudDesigner
        val player = mc.thePlayer
        val inWorld = player != null && mc.theWorld != null
        if (!inWorld && !editing) return Border(0F, 0F, 0F, 0F)

        var visible = false
        if (inWorld) {
            val renderedSlot = SilentHotbar.renderSlot(
                SilentHotbarModule.handleEvents() && SilentHotbarModule.keepItemInHandInFirstPerson
            )
            val serverSlot = ServerHotbar.currentSlot
            val renderedStack = valid(player.inventory.getStackInSlot(renderedSlot))
            val serverStack = valid(player.inventory.getStackInSlot(serverSlot))

            if (serverStack != null && !sameItem(renderedStack, serverStack)) {
                displayStack = serverStack
                visible = true
            }
        }

        // 设计器中没有真实差异时展示示例，方便摆放位置
        if (editing && !visible) {
            displayStack = ItemStack(Items.diamond_sword)
            visible = true
        }

        val target = if (visible) 1F else 0F
        if (fade) {
            val step = deltaTime / 1000F * 6F
            animAlpha = if (animAlpha < target) min(target, animAlpha + step) else max(target, animAlpha - step)
            animAlpha = animAlpha.coerceIn(0F, 1F)
        } else {
            animAlpha = target
        }

        if (animAlpha <= 0.001F) return Border(0F, 0F, 0F, 0F)
        val stack = displayStack ?: return Border(0F, 0F, 0F, 0F)
        val alpha = animAlpha

        val font = Fonts.fontSemibold35
        val fontHeight = ((font as? GameFontRenderer)?.height ?: font.FONT_HEIGHT).toFloat()
        val name = stack.displayName
        val textWidth = if (showName) font.getStringWidth(name).toFloat() else 0F
        val padding = 5F
        val iconSize = 16F
        val radius = 5F
        val boxWidth = max(iconSize + padding * 2F, textWidth + padding * 2F)
        val nameY = padding + iconSize + 1F
        val boxHeight = if (showName) nameY + fontHeight + padding else padding + iconSize + padding
        val iconX = (boxWidth - iconSize) / 2F
        val iconY = padding

        assumeNonVolatile {
            HudBlur.blur(
                (scale * (0F + renderX)).toFloat(),
                (scale * (0F + renderY)).toFloat(),
                (scale * (boxWidth + renderX)).toFloat(),
                (scale * (boxHeight + renderY)).toFloat(),
                radius
            ) {
                drawRoundedRect(0F, 0F, boxWidth, boxHeight, -1, radius)
            }

            val bg = bgColor
            val bgArgb = Color(bg.red, bg.green, bg.blue, (bg.alpha * alpha).toInt().coerceIn(0, 255)).rgb
            drawRoundedRect(0F, 0F, boxWidth, boxHeight, bgArgb, radius)

            RenderHelper.enableGUIStandardItemLighting()
            GlStateManager.enableDepth()
            GlStateManager.disableBlend()
            GlStateManager.color(1F, 1F, 1F, alpha)
            mc.renderItem.zLevel = 200F
            mc.renderItem.renderItemAndEffectIntoGUI(stack, iconX.toInt(), iconY.toInt())
            mc.renderItem.zLevel = 0F
            GlStateManager.color(1F, 1F, 1F, 1F)
            RenderHelper.disableStandardItemLighting()
            GlStateManager.enableBlend()

            if (showName) {
                val textColor = Color(255, 255, 255, (255F * alpha).toInt().coerceIn(0, 255)).rgb
                font.drawString(name, (boxWidth - textWidth) / 2F, nameY, textColor, true)
            }
        }

        return Border(0F, 0F, boxWidth, boxHeight)
    }
}
