/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.render

import net.airplus.config.ListValue
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.features.module.modules.client.GuiImage
import net.airplus.ui.client.hud.element.elements.Gif
import net.airplus.utils.render.AnimatedImage
import net.airplus.utils.render.drawWithTessellatorWorldRenderer
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.OpenGlHelper
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.entity.Entity
import net.minecraft.entity.player.EntityPlayer
import org.lwjgl.opengl.GL11
import java.awt.Color
import java.io.File

/**
 * FaceESP —— 在玩家面部位置覆盖一张自定义图片或 GIF（纯客户端视觉，ESP 式可控渲染）：
 *
 * - Image：单个下拉框，扫描客户端数据目录下 gif 文件夹（.gif）与 images 文件夹
 *   （.png/.jpg/.jpeg，与 GuiImage / ModelChanger 图片项共用）合并生成候选，
 *   5s 节流 + 渲染帧重扫，文件消失自动回退「无」；解码走 AnimatedImage 后台线程；
 * - Self / Others：分别控制是否覆盖自己（第三人称可见）与其他玩家；
 * - Width / Height：横竖长度分别独立缩放（%，100 = 0.5 格，即头部大小），互不牵连；
 * - OffsetX / OffsetY / OffsetZ：面部基准位置的独立 XYZ 偏移（格，世界坐标）；
 * - Rotation：绕面部法线的自转角（-180°..180°，正值 = 正面看顺时针）；
 * - Range：渲染距离（格，超出不绘制）；
 * - ThroughWall：隔墙渲染（关闭深度测试，穿墙可见，类似 ESP 的 ThroughWalls）；
 * - HurtEffect：受攻击时变色 + 缩放脉冲动画（红色染色随 hurtTime 衰减，幅度同步衰减）；
 * - Color：平时染色（含 alpha，与源像素 alpha 混合），并按环境亮度调制避免黑暗处突兀。
 *
 * 绘制平面贴在面部：位置取插值眼睛高度，朝向完全跟随该玩家头部视角
 * （插值 rotationYawHead + rotationPitch），沿面部法线前移 0.3 格避免与头部
 * 模型 z-fighting——即"贴在脸上的贴纸"，转头/抬头低头时图片随之旋转。
 *
 * 应用点（mixin 调用，主线程渲染期执行）：
 * - MixinRendererLivingEntity#doRender TAIL：对玩家实体绘制面部覆盖。
 */
object FaceESP : Module("FaceESP", Category.RENDER) {

    private const val PICK_NONE = "无"

    /** hurtTime 从 10 开始衰减，动画系数 = 剩余比例 */
    private const val HURT_TICKS = 10F

    /** 扫描目录：GIF 用 gif 文件夹（与 HUD Gif 组件共用），静态图片用 images 文件夹（与 GuiImage 共用） */
    private val gifDir: File
        get() = Gif.gifDir
    private val imagesFolder: File
        get() = GuiImage.imageFolder

    private val imageExtensions = setOf("gif", "png", "jpg", "jpeg")

    private val selfValue by boolean("Self", true)
    private val othersValue by boolean("Others", true)
    private val widthValue by float("Width", 100F, 10F..300F, "%")
    private val heightValue by float("Height", 100F, 10F..300F, "%")
    private val offsetXValue by float("OffsetX", 0F, -2F..2F)
    private val offsetYValue by float("OffsetY", 0F, -2F..2F)
    private val offsetZValue by float("OffsetZ", 0F, -2F..2F)
    private val rotationValue by float("Rotation", 0F, -180F..180F, "°")
    private val rangeValue by float("Range", 64F, 8F..256F, "m")
    private val throughWallValue by boolean("ThroughWall", false)
    private val hurtEffectValue by boolean("HurtEffect", true)
    private val colorValue by color("Color", Color.WHITE)

    private var files: List<File> = emptyList()
    private var currentPick = PICK_NONE
    private var loadedPick: String? = null
    private var lastScanTime = 0L

    private lateinit var pickValue: ListValue

    init {
        pickValue = choices("Image", arrayOf(PICK_NONE), PICK_NONE)
        pickValue.onChanged {
            currentPick = it
            reloadSource()
        }
    }

    /** 面部覆盖贴图源（静态图片与 GIF 统一走 AnimatedImage 解码） */
    private val image = AnimatedImage()

    /**
     * 在玩家面部绘制跟随其视角旋转的覆盖图。
     * 由 MixinRendererLivingEntity#doRender TAIL 调用（此时矩阵已回到
     * 实体渲染坐标系原点，x/y/z 为相机相对坐标，y = 脚底）。
     */
    fun renderFace(entity: Entity, x: Double, y: Double, z: Double, partialTicks: Float) {
        if (!handleEvents() || entity !is EntityPlayer) return
        val self = mc.thePlayer ?: return
        if (entity === self) {
            if (!selfValue) return
        } else {
            if (!othersValue) return
        }

        // 渲染距离
        val range = rangeValue.coerceIn(8F, 256F)
        if (entity.getDistanceSqToEntity(self) > (range * range).toDouble()) return

        rescanSources()
        image.update()
        val resource = image.resource ?: return
        if (image.imageWidth <= 0 || image.imageHeight <= 0) return

        // 横竖长度独立缩放：0.5 格 × 百分比，宽高互不牵连
        val width = 0.5F * (widthValue.coerceIn(10F, 300F) / 100F)
        val height = 0.5F * (heightValue.coerceIn(10F, 300F) / 100F)
        if (height < 0.05F || width < 0.05F) return

        // 受击效果：hurtTime 10→0 衰减，factor 从 1 收敛到 0
        val hurtFactor = if (hurtEffectValue && entity.hurtTime > 0) entity.hurtTime / HURT_TICKS else 0F

        // 受击缩放脉冲：轻微放大后回落
        val hurtScale = 1F + 0.35F * hurtFactor
        val drawHeight = height * hurtScale
        val drawWidth = width * hurtScale

        // 插值后的头部朝向（转头/俯仰平滑）
        val yawInterp =
            entity.prevRotationYawHead + (entity.rotationYawHead - entity.prevRotationYawHead) * partialTicks
        val pitchInterp =
            entity.prevRotationPitch + (entity.rotationPitch - entity.prevRotationPitch) * partialTicks

        // 染色：平时 = Color × 环境亮度；受击时向红色插值（保留环境亮度调制）
        val base = colorValue
        val brightness = entity.getBrightness(partialTicks)
        val r = (base.red + (255 - base.red) * hurtFactor) / 255F * brightness
        val g = (base.green * (1F - hurtFactor)) / 255F * brightness
        val b = (base.blue * (1F - hurtFactor)) / 255F * brightness
        val a = base.alpha / 255F

        // GL 纪律与 ModelChanger billboard 一致：混合/深度/光照用裸 GL + 真实状态读取
        //（glIsEnabled）保存恢复，不写 GlStateManager 缓存；lightmap 单元摘除必须走
        // GlStateManager 对称调用；当前颜色用两步法写/恢复，防止缓存守卫静默跳过染色。
        val prevDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
        val prevBlend = GL11.glIsEnabled(GL11.GL_BLEND)
        val prevAlpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST)
        val prevLighting = GL11.glIsEnabled(GL11.GL_LIGHTING)

        GlStateManager.pushMatrix()
        // OffsetX/Y/Z：面部基准位置（插值眼睛高度）的独立世界坐标偏移
        GlStateManager.translate(
            x + offsetXValue.toDouble(),
            y + entity.getEyeHeight().toDouble() + offsetYValue,
            z + offsetZValue.toDouble()
        )
        // 面片按局部 +Z 为正面建模：rotate(-θ) 后局部 +Z 精确对齐头部朝向
        // (−sinθ, 0, cosθ)（θ = 插值 headYaw）。注意不能用 vanilla 模型的
        // rotate(180-θ) 约定——那是给「面向 -Z 建模 + scale(-1,-1,1)」的模型用的，
        // 用在这里法线会指向脑后，正面看玩家面片被背面剔除 = 没有脸。
        GlStateManager.rotate(-yawInterp, 0F, 1F, 0F)
        // 再按俯仰角绕局部 X 轴旋转（pitch 正 = 低头，法线随之下倾）
        GlStateManager.rotate(pitchInterp, 1F, 0F, 0F)
        // 沿面部法线前移，避免与头部模型 z-fighting
        GlStateManager.translate(0.0, 0.0, 0.30)
        // Rotation：绕面部法线自转（取负让正值 = 正面看顺时针，与 GUI 旋转直觉一致）
        if (rotationValue != 0F) GlStateManager.rotate(-rotationValue, 0F, 0F, 1F)

        GL11.glDisable(GL11.GL_LIGHTING)
        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit)
        GlStateManager.disableTexture2D()
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit)

        // ThroughWall：关闭深度测试实现隔墙渲染
        if (throughWallValue) GL11.glDisable(GL11.GL_DEPTH_TEST) else GL11.glEnable(GL11.GL_DEPTH_TEST)
        GL11.glEnable(GL11.GL_BLEND)
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
        GL11.glEnable(GL11.GL_ALPHA_TEST)
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F)

        GlStateManager.color(0F, 0F, 0F, 0F)
        GlStateManager.color(r, g, b, a)

        mc.textureManager.bindTexture(resource)
        // 只翻 V（世界 y 向上 vs GUI v 向下）：底边配图片底(v=1)、顶边配图片顶(v=0)，
        // 绕向不变（法线仍朝局部 +Z）
        drawWithTessellatorWorldRenderer {
            begin(7, DefaultVertexFormats.POSITION_TEX)
            pos((-drawWidth / 2).toDouble(), (-drawHeight / 2).toDouble(), 0.0).tex(0.0, 1.0).endVertex()
            pos((drawWidth / 2).toDouble(), (-drawHeight / 2).toDouble(), 0.0).tex(1.0, 1.0).endVertex()
            pos((drawWidth / 2).toDouble(), (drawHeight / 2).toDouble(), 0.0).tex(1.0, 0.0).endVertex()
            pos((-drawWidth / 2).toDouble(), (drawHeight / 2).toDouble(), 0.0).tex(0.0, 0.0).endVertex()
        }

        GlStateManager.color(0F, 0F, 0F, 0F)
        GlStateManager.color(1F, 1F, 1F, 1F)

        if (prevAlpha) GL11.glEnable(GL11.GL_ALPHA_TEST) else GL11.glDisable(GL11.GL_ALPHA_TEST)
        if (prevBlend) GL11.glEnable(GL11.GL_BLEND) else GL11.glDisable(GL11.GL_BLEND)
        if (prevDepth) GL11.glEnable(GL11.GL_DEPTH_TEST) else GL11.glDisable(GL11.GL_DEPTH_TEST)
        if (prevLighting) GL11.glEnable(GL11.GL_LIGHTING)

        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit)
        GlStateManager.enableTexture2D()
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit)
        GlStateManager.popMatrix()
    }

    /** 扫描 gif + images 目录并刷新下拉框（5s 节流）；选择失效自动回退「无」。 */
    private fun rescanSources(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastScanTime < 5000L) return
        lastScanTime = now

        val stills = imagesFolder.walk()
            .filter { it.isFile && it.extension.lowercase() in imageExtensions && !it.extension.equals("gif", true) }
            .sortedBy { it.nameWithoutExtension.lowercase() }
        val gifs = gifDir.walk()
            .filter { it.isFile && it.extension.equals("gif", true) }
            .sortedBy { it.nameWithoutExtension.lowercase() }
        files = (stills + gifs).toList()

        val names = mutableListOf(PICK_NONE).apply { addAll(files.map { it.name }) }
        pickValue.updateValues(names.toTypedArray())

        // 选择失效（config 加载后文件被删）时回退「无」；set 会触发 onChanged 完成重载。
        // currentPick 由 onChanged 跟踪（Value.value 为 protected，不直接读）
        if (currentPick !in names) {
            pickValue.set(PICK_NONE, saveImmediately = false)
        }
        if (currentPick != loadedPick) reloadSource()
    }

    private fun reloadSource() {
        loadedPick = currentPick
        val file = files.firstOrNull { it.name == currentPick }
        if (file != null) image.loadFile(file) else image.close()
    }

    override fun onEnable() {
        // 启用时立即扫描一次目录（不依赖渲染帧的 5s 节流）
        rescanSources(force = true)
    }

    override fun onDisable() {
        image.close()
        loadedPick = null
    }

    override val tag
        get() = currentPick.takeIf { it != PICK_NONE }
}
