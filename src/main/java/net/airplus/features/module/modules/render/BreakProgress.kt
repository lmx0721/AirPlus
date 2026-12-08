/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.render

import net.airplus.event.EventState
import net.airplus.event.PlayerTickEvent
import net.airplus.event.Render3DEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.minecraft.block.Block
import net.minecraft.block.material.Material
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.enchantment.Enchantment
import net.minecraft.enchantment.EnchantmentHelper
import net.minecraft.item.ItemStack
import net.minecraft.potion.Potion
import net.minecraft.util.BlockPos
import net.minecraft.util.MovingObjectPosition
import org.lwjgl.input.Mouse
import java.text.DecimalFormat
import kotlin.math.roundToLong

/**
 * 挖掘进度显示（迁移自 NeoRaven BreakProgressModule）。
 *
 * 在原方块中心上方以 3D 世界文字显示当前破坏进度：
 * - Percentage：百分比（整数）
 * - Seconds：预计剩余秒数
 * - Raw：原始进度（保留两位小数）
 *
 * 圆形模式未迁移；Show BedAura 选项已移除。
 */
object BreakProgress : Module("BreakProgress", Category.RENDER, gameDetecting = false) {

    private val mode by choices("Mode", arrayOf("Percentage", "Seconds", "Raw"), "Percentage")
    private val showManual by boolean("Show Manual", true)
    private val fadeIn by boolean("Fade in", true)

    private val format = DecimalFormat("0.00")

    private var text = ""
    private var progress = 0F
    private var pos: BlockPos? = null

    private val onTick = handler<PlayerTickEvent> {
        if (it.state != EventState.PRE) return@handler
        updateProgress()
    }

    private val onRender3D = handler<Render3DEvent> {
        val worldPos = pos ?: return@handler
        if (progress == 0F) return@handler
        if (mc.thePlayer == null || mc.theWorld == null) return@handler

        val rm = mc.renderManager
        val x = worldPos.x + 0.5 - rm.viewerPosX
        val y = worldPos.y + 0.5 - rm.viewerPosY
        val z = worldPos.z + 0.5 - rm.viewerPosZ

        GlStateManager.pushMatrix()
        GlStateManager.translate(x.toFloat(), y.toFloat(), z.toFloat())
        GlStateManager.rotate(-rm.playerViewY, 0F, 1F, 0F)
        GlStateManager.rotate(rm.playerViewX, 1F, 0F, 0F)
        GlStateManager.scale(-0.02266667f, -0.02266667f, -0.02266667f)
        GlStateManager.depthMask(false)
        GlStateManager.disableDepth()
        GlStateManager.disableAlpha()
        GlStateManager.enableBlend()
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0)

        val width = mc.fontRendererObj.getStringWidth(text) / -2
        val alpha = if (fadeIn) (26 + (240 - 26) * progress).toInt() else 240
        mc.fontRendererObj.drawString(text, width.toFloat(), -3F, (alpha shl 24) or 0xFFFFFF, true)

        GlStateManager.disableBlend()
        GlStateManager.enableAlpha()
        GlStateManager.enableDepth()
        GlStateManager.depthMask(true)
        GlStateManager.color(1F, 1F, 1F, 1F)
        GlStateManager.popMatrix()
    }

    override fun onDisable() = reset()

    private fun updateProgress() {
        val player = mc.thePlayer
        if (player == null || mc.theWorld == null) {
            reset()
            return
        }
        if (player.capabilities.isCreativeMode || !player.capabilities.allowEdit) {
            reset()
            return
        }

        val over = mc.objectMouseOver
        if (!showManual || over == null || over.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK || !Mouse.isButtonDown(0)) {
            reset()
            return
        }

        val damage = mc.playerController.curBlockDamageMP
        if (damage == 0F) {
            reset()
            return
        }

        progress = damage
        pos = over.blockPos
        updateText()
    }

    private fun updateText() {
        text = when (mode) {
            "Seconds" -> {
                val blockPos = pos
                val world = mc.theWorld
                if (blockPos != null && world != null) {
                    val speed = breakSpeed(world.getBlockState(blockPos).block, mc.thePlayer?.heldItem, false)
                    val seconds = if (speed > 0F) ((1F - progress) / speed) / 20.0 else 0.0
                    "${round(seconds, 1)}s"
                } else "0s"
            }
            "Raw" -> format.format(progress)
            else -> "${(100.0 * progress).toInt()}%"
        }
    }

    private fun reset() {
        progress = 0F
        pos = null
        text = ""
    }

    /** 与游戏内挖掘速度一致的方块破坏速度（迁移自 NeoRaven BlockUtils.breakSpeed）。 */
    private fun breakSpeed(block: Block, stack: ItemStack?, ignoreSlowdowns: Boolean): Float {
        val player = mc.thePlayer ?: return 0F
        val world = mc.theWorld ?: return 0F
        val hardness = block.getBlockHardness(world, player.position)
        if (hardness < 0F) return 0F
        val harvest = block.material.isToolNotRequired || (stack != null && stack.canHarvestBlock(block))
        return if (harvest) digSpeed(stack, block, ignoreSlowdowns) / hardness / 30F
        else digSpeed(stack, block, ignoreSlowdowns) / hardness / 100F
    }

    private fun digSpeed(stack: ItemStack?, block: Block, ignoreSlowdowns: Boolean): Float {
        val player = mc.thePlayer ?: return 1F
        var speed = if (stack == null) 1F else stack.item.getStrVsBlock(stack, block)
        val efficiency = if (stack == null) 0 else EnchantmentHelper.getEnchantmentLevel(Enchantment.efficiency.effectId, stack)
        if (speed > 1F && efficiency > 0) {
            speed += (efficiency * efficiency + 1).toFloat()
        }
        if (player.isPotionActive(Potion.digSpeed)) {
            speed *= 1F + (player.getActivePotionEffect(Potion.digSpeed).amplifier + 1) * 0.2F
        }
        if (!ignoreSlowdowns) {
            if (player.isPotionActive(Potion.digSlowdown)) {
                speed *= when (player.getActivePotionEffect(Potion.digSlowdown).amplifier) {
                    0 -> 0.3F
                    1 -> 0.09F
                    2 -> 0.0027F
                    else -> 8.1E-4F
                }
            }
            if (player.isInsideOfMaterial(Material.water) && !EnchantmentHelper.getAquaAffinityModifier(player)) {
                speed /= 5F
            }
            if (!player.onGround) {
                speed /= 5F
            }
        }
        return speed
    }

    private fun round(value: Double, decimals: Int): Double {
        val factor = Math.pow(10.0, decimals.toDouble())
        return (value * factor).roundToLong() / factor
    }
}
