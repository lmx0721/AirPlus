/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.`fun`

import net.airplus.event.Render3DEvent
import net.airplus.event.UpdateEvent
import net.airplus.event.WorldEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.minecraft.block.state.IBlockState
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.OpenGlHelper
import net.minecraft.client.renderer.Tessellator
import net.minecraft.client.renderer.texture.TextureMap
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.init.Blocks
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing
import net.minecraft.util.MathHelper
import net.minecraft.world.IBlockAccess
import net.minecraft.world.World
import net.minecraft.world.WorldType
import net.minecraft.world.biome.BiomeGenBase
import org.lwjgl.opengl.GL11.*

/**
 * HeypixelVIP8
 *
 * 把角色走过的脚下方块按顺序"替换"为铁块 → 钻石块 → 金块（循环）。
 * 只在渲染层叠加方块模型：世界里的方块状态、碰撞、放置/破坏逻辑完全不参与，
 * 原方块仍按原样存在于服务端与世界数据中，相当于给它们套了一层金块外壳。
 *
 * 记录顺序即方块出现顺序，超过 [maxBlocks] 后从最早记录的方块开始移除。
 */
object HeypixelVIP8 : Module("HeypixelVIP8", Category.FUN) {

    private val maxBlocks by int("MaxBlocks", 64, 1..512, "Blocks")

    // 依次循环使用的三种"外壳"方块
    private val shells = arrayOf(
        Blocks.iron_block.defaultState,
        Blocks.diamond_block.defaultState,
        Blocks.gold_block.defaultState
    )

    // 索引 0 = 最早记录的方块
    private val trail = ArrayDeque<ShellBlock>()

    private var nextShell = 0

    val onUpdate = handler<UpdateEvent> {
        val world = mc.theWorld ?: return@handler
        val player = mc.thePlayer ?: return@handler

        // 已不存在的方块不再显示（纯渲染状态，不影响世界）
        trail.removeAll { world.isAirBlock(it.pos) }

        // 脚下方块：偏移 0.2 格，站在整块与半砖上都能落到正确的方块坐标
        val pos = BlockPos(
            MathHelper.floor_double(player.posX),
            MathHelper.floor_double(player.posY - 0.2),
            MathHelper.floor_double(player.posZ)
        )

        val state = world.getBlockState(pos)
        if (state.block.material.isSolid && trail.none { it.pos == pos }) {
            trail.addLast(ShellBlock(pos, shells[nextShell]))
            nextShell = (nextShell + 1) % shells.size

            while (trail.size > maxBlocks) trail.removeFirst()
        }
    }

    val onRender3D = handler<Render3DEvent> {
        val world = mc.theWorld ?: return@handler
        if (trail.isEmpty()) return@handler

        val dispatcher = mc.blockRendererDispatcher
        val tessellator = Tessellator.getInstance()
        val worldRenderer = tessellator.worldRenderer
        val access = ShellAccess(world)

        GlStateManager.pushMatrix()
        try {
            // 与 vanilla solid pass 对齐的状态：方块图集 + 光照贴图，无混合、开 alpha test
            GlStateManager.enableTexture2D()
            GlStateManager.disableLighting()
            GlStateManager.disableBlend()
            GlStateManager.enableAlpha()
            GlStateManager.alphaFunc(GL_GREATER, 0.1F)
            GlStateManager.enableCull()
            GlStateManager.enableDepth()
            GlStateManager.depthMask(true)
            GlStateManager.shadeModel(GL_SMOOTH)
            GlStateManager.color(1F, 1F, 1F, 1F)

            // 两步法修正 GlStateManager 的绑定缓存后再绑图集，保证一定真实绑定
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit)
            GlStateManager.bindTexture(0)
            mc.renderEngine.bindTexture(TextureMap.locationBlocksTexture)
            glTexEnvi(GL_TEXTURE_ENV, GL_TEXTURE_ENV_MODE, GL_MODULATE)

            mc.entityRenderer.enableLightmap()

            // 与最新一圈方块共面：负偏移把外壳拉到原方块面前，避免深度打架
            GlStateManager.enablePolygonOffset()
            GlStateManager.doPolygonOffset(-1F, -1F)

            worldRenderer.begin(GL_QUADS, DefaultVertexFormats.BLOCK)
            worldRenderer.setTranslation(
                -mc.renderManager.viewerPosX,
                -mc.renderManager.viewerPosY,
                -mc.renderManager.viewerPosZ
            )

            for (block in trail) {
                access.target = block.pos
                access.state = block.state
                dispatcher.renderBlock(block.state, block.pos, access, worldRenderer)
            }

            worldRenderer.setTranslation(0.0, 0.0, 0.0)
            tessellator.draw()
        } finally {
            worldRenderer.setTranslation(0.0, 0.0, 0.0)
            GlStateManager.disablePolygonOffset()
            mc.entityRenderer.disableLightmap()
            GlStateManager.color(1F, 1F, 1F, 1F)
            GlStateManager.popMatrix()
        }
    }

    val onWorld = handler<WorldEvent> {
        clear()
    }

    override fun onDisable() {
        clear()
    }

    private fun clear() {
        trail.clear()
        nextShell = 0
    }

    private class ShellBlock(val pos: BlockPos, val state: IBlockState)

    /**
     * 只对目标方块位置"说谎"的 IBlockAccess：让方块模型在计算遮挡/AO 时
     * 认为目标位置就是外壳方块，其它位置仍读取真实世界（不改变任何逻辑数据）。
     */
    private class ShellAccess(private val world: World) : IBlockAccess {

        var target: BlockPos? = null
        var state: IBlockState? = null

        override fun getTileEntity(pos: BlockPos): TileEntity? = world.getTileEntity(pos)

        override fun getCombinedLight(pos: BlockPos, lightValue: Int): Int = world.getCombinedLight(pos, lightValue)

        override fun getBlockState(pos: BlockPos): IBlockState =
            if (pos == target) state!! else world.getBlockState(pos)

        override fun isAirBlock(pos: BlockPos): Boolean = getBlockState(pos).block.isAir(this, pos)

        override fun getBiomeGenForCoords(pos: BlockPos): BiomeGenBase = world.getBiomeGenForCoords(pos)

        override fun extendedLevelsInChunkCache(): Boolean = false

        override fun getStrongPower(pos: BlockPos, direction: EnumFacing): Int = world.getStrongPower(pos, direction)

        override fun getWorldType(): WorldType = world.worldType

        override fun isSideSolid(pos: BlockPos, side: EnumFacing, defaultValue: Boolean): Boolean =
            world.isSideSolid(pos, side, defaultValue)
    }
}
