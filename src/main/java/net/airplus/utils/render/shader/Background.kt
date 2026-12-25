/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.render.shader

import net.airplus.AirPlus.CLIENT_NAME
import net.airplus.utils.client.MinecraftInstance.Companion.mc
import net.airplus.utils.render.RenderUtils
import net.airplus.utils.render.wallpaper.WallpaperEngine
import net.minecraft.client.gui.Gui
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.GlStateManager.color
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.util.ResourceLocation
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.GL11
import java.awt.Color
import java.io.File
import java.nio.ByteBuffer

sealed class Background(val backgroundFile: File) {
    companion object {
        fun fromFile(backgroundFile: File): Background {
            val background: Background = when (backgroundFile.extension.lowercase()) {
                "png" -> ImageBackground(backgroundFile)
                // GLSL fragment shader as background (resolution / time uniforms provided)
                "frag", "glsl", "shader" -> FragBackground(backgroundFile)
                // Wallpaper Engine 桌面同步背景（文件内容为 "desktop" 或壁纸文件路径）
                "we" -> WallpaperEngineBackground(backgroundFile)
                else -> throw IllegalArgumentException("Invalid background file extension")
            }
            background.initBackground()
            return background
        }
    }

    protected abstract fun initBackground()

    abstract fun drawBackground(width: Int, height: Int)

    /** Releases underlying GL resources; call before replacing this background. */
    open fun dispose() {}
}

private class ImageBackground(backgroundFile: File) : Background(backgroundFile) {

    private val resourceLocation = ResourceLocation("${CLIENT_NAME.lowercase()}/background.png")

    override fun initBackground() {
        try {
            val image = javax.imageio.ImageIO.read(backgroundFile.inputStream())
            mc.textureManager.loadTexture(resourceLocation, DynamicTexture(image))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun drawBackground(width: Int, height: Int) {
        mc.textureManager.bindTexture(resourceLocation)
        color(1f, 1f, 1f, 1f)
        Gui.drawScaledCustomSizeModalRect(0, 0, 0f, 0f, width, height, width, height, width.toFloat(), height.toFloat())
    }

    override fun dispose() {
        // 1080p 背景约 8MB / 4K 约 33MB 显存，替换前必须删除旧纹理
        try {
            mc.textureManager.deleteTexture(resourceLocation)
        } catch (ignored: Exception) {
        }
    }
}

private class FragBackground(backgroundFile: File) : Background(backgroundFile) {

    private var shader: FluxBlobShader? = null

    override fun initBackground() {
        try {
            shader = FluxBlobShader(backgroundFile.readText())
        } catch (e: Exception) {
            e.printStackTrace()
            shader = null
        }
    }

    override fun drawBackground(width: Int, height: Int) {
        val activeShader = shader
        if (activeShader != null && activeShader.isAvailable) {
            activeShader.renderShader(width, height)
        } else {
            // Shader missing or failed to compile -> neutral dark fallback
            net.airplus.utils.render.RenderUtils.drawRect(0F, 0F, width.toFloat(), height.toFloat(), Color(18, 18, 22).rgb)
        }
    }

    override fun dispose() {
        shader?.destroy()
        shader = null
    }
}

/**
 * Wallpaper Engine 桌面同步背景：抓取 WE 窗口帧并上传为动态 GL 纹理。
 * 持久化文件 `userbackground.we` 的内容：`desktop`（跟随当前桌面壁纸）或壁纸文件路径。
 */
class WallpaperEngineBackground(backgroundFile: File) : Background(backgroundFile) {

    private var textureId = 0
    private var textureWidth = 0
    private var textureHeight = 0
    private var uploadedSeq = -1L

    override fun initBackground() {
        val spec = runCatching { backgroundFile.readText(Charsets.UTF_8).trim() }.getOrNull().orEmpty()
        if (spec.isEmpty() || spec.equals("desktop", ignoreCase = true)) {
            WallpaperEngine.start(WallpaperEngine.Mode.FollowDesktop, null)
        } else {
            val file = File(spec)
            if (!file.isFile) throw IllegalStateException("Wallpaper Engine wallpaper not found: $spec")
            WallpaperEngine.start(WallpaperEngine.Mode.Specific, file)
        }
    }

    override fun drawBackground(width: Int, height: Int) {
        // 把当前鼠标位置/按键状态转发给离屏 WE 窗口，让支持鼠标交互的壁纸有反应
        try {
            if (Mouse.isCreated() && mc.displayWidth > 0 && mc.displayHeight > 0) {
                val nx = Mouse.getX() / mc.displayWidth.toFloat()
                val ny = 1f - Mouse.getY() / mc.displayHeight.toFloat()
                WallpaperEngine.updatePointer(nx, ny, Mouse.isButtonDown(0), Mouse.isButtonDown(1))
            }
        } catch (_: Throwable) {
        }
        WallpaperEngine.markDrawn(mc.displayWidth, mc.displayHeight)
        WallpaperEngine.withLatestFrame { pixels, frameWidth, frameHeight, seq ->
            if (seq != uploadedSeq) {
                uploadFrame(pixels, frameWidth, frameHeight)
                uploadedSeq = seq
            }
        }
        if (textureId != 0 && textureWidth > 0 && textureHeight > 0) {
            drawCover(width, height)
        } else {
            // 首帧尚未到达或 WE 不可用时退回深色底，避免白屏
            RenderUtils.drawRect(0f, 0f, width.toFloat(), height.toFloat(), FALLBACK_COLOR)
        }
    }

    private fun uploadFrame(frameBytes: ByteBuffer, width: Int, height: Int) {
        val previousTexture = GL11.glGetInteger(0x8069)
        val created = textureId == 0
        if (created) textureId = GL11.glGenTextures()
        // 直接使用 DIB section 的原生内存（直接 ByteBuffer），省去 Java 侧拷贝
        val buffer = frameBytes.duplicate()
        buffer.clear()
        buffer.limit(width * height * 4)

        GL11.glPushAttrib(GL11.GL_ENABLE_BIT or GL11.GL_TEXTURE_BIT or GL11.GL_COLOR_BUFFER_BIT)
        GL11.glPushMatrix()
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId)
            if (created || width != textureWidth || height != textureHeight) {
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
                // DIB 为 BGRA 32bpp；内部格式用 RGB（忽略 alpha 字节），直接按 BGRA 上传免去逐像素转换
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB, width, height, 0, GL_BGRA, GL11.GL_UNSIGNED_BYTE, buffer)
                textureWidth = width
                textureHeight = height
            } else {
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, width, height, GL_BGRA, GL11.GL_UNSIGNED_BYTE, buffer)
            }
        } finally {
            GL11.glPopMatrix()
            GL11.glPopAttrib()
            // 裸 glBindTexture 后两步法同步 GlStateManager 缓存
            GlStateManager.bindTexture(0)
            GlStateManager.bindTexture(previousTexture)
        }
    }

    /** 按 cover 方式铺满（保持宽高比，多余部分居中裁剪）。 */
    private fun drawCover(targetWidth: Int, targetHeight: Int) {
        val targetAspect = targetWidth.toFloat() / targetHeight
        val frameAspect = textureWidth.toFloat() / textureHeight
        var u0 = 0f
        var v0 = 0f
        var u1 = 1f
        var v1 = 1f
        if (frameAspect > targetAspect) {
            val visible = targetAspect / frameAspect
            val crop = (1f - visible) / 2f
            u0 = crop
            u1 = 1f - crop
        } else if (frameAspect < targetAspect) {
            val visible = frameAspect / targetAspect
            val crop = (1f - visible) / 2f
            v0 = crop
            v1 = 1f - crop
        }

        val previousTexture = GL11.glGetInteger(0x8069)
        GL11.glPushAttrib(
            GL11.GL_ENABLE_BIT or GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT or
                GL11.GL_CURRENT_BIT or GL11.GL_TEXTURE_BIT
        )
        GL11.glPushMatrix()
        try {
            GL11.glDisable(GL11.GL_DEPTH_TEST)
            GL11.glDisable(GL11.GL_BLEND)
            GL11.glDisable(GL11.GL_ALPHA_TEST)
            GL11.glDisable(GL11.GL_CULL_FACE)
            GL11.glDisable(GL11.GL_LIGHTING)
            GL11.glEnable(GL11.GL_TEXTURE_2D)
            GL11.glColor4f(1f, 1f, 1f, 1f)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId)
            GL11.glBegin(GL11.GL_QUADS)
            GL11.glTexCoord2f(u0, v0)
            GL11.glVertex2f(0f, 0f)
            GL11.glTexCoord2f(u1, v0)
            GL11.glVertex2f(targetWidth.toFloat(), 0f)
            GL11.glTexCoord2f(u1, v1)
            GL11.glVertex2f(targetWidth.toFloat(), targetHeight.toFloat())
            GL11.glTexCoord2f(u0, v1)
            GL11.glVertex2f(0f, targetHeight.toFloat())
            GL11.glEnd()
        } finally {
            GL11.glPopMatrix()
            GL11.glPopAttrib()
            GlStateManager.bindTexture(0)
            GlStateManager.bindTexture(previousTexture)
        }
    }

    override fun dispose() {
        WallpaperEngine.stop()
        val id = textureId
        if (id != 0) {
            val previousTexture = GL11.glGetInteger(0x8069)
            GL11.glDeleteTextures(id)
            textureId = 0
            GlStateManager.bindTexture(0)
            GlStateManager.bindTexture(if (previousTexture == id) 0 else previousTexture)
        }
        textureWidth = 0
        textureHeight = 0
        uploadedSeq = -1L
    }

    private companion object {
        const val GL_BGRA = 0x80E1
        const val GL_CLAMP_TO_EDGE = 0x812F
        val FALLBACK_COLOR = Color(18, 18, 22).rgb
    }
}
