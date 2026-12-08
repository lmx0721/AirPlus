/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.render

import net.airplus.features.module.modules.client.Client
import net.airplus.ui.glass.GlassBlur
import net.airplus.utils.client.ClientUtils
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.render.shader.ShaderSupport
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.OpenGlHelper
import net.minecraft.client.shader.Framebuffer
import net.minecraft.util.ResourceLocation
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL20
import java.util.Scanner
import kotlin.math.max
import kotlin.math.min

/**
 * Rain Glass（迁移自 NeoRaven RainGlassModule 的 onyx_rain_glass 着色器）。
 *
 * 将「模糊背景」与「清晰场景快照」两张纹理合成一张带雨滴折射 / 雾化玻璃质感的
 * 全屏纹理，供 HUD 模糊（HudBlur）与 ClickGUI 玻璃面板（Draw#blurred）共同采样。
 *
 * - 模糊源：GlassBlur（Dual Kawase 金字塔，与玻璃面板同一套缓存）
 * - 清晰源：GlassBlur.captureSnapshot()（当前 framebuffer 的完整拷贝）
 * - 输出：按主 framebuffer 尺寸新建的离屏纹理，逐帧（timer frameKey）缓存
 *
 * 参数由 [Client.rainParams] 提供，时间相位在本类内部推进（模式首次启用时由
 * [reset] 重新计时）。
 */
object RainGlassShader : MinecraftInstance {

    data class Params(
        val mist: Float,
        val density: Float,
        val delay: Float,
        val amount: Float,
        val speed: Float,
        val scale: Float,
        val refraction: Float,
        val trails: Float,
        val staticDrops: Boolean,
    )

    private var program = 0
    private var uniformTexture0 = -1
    private var uniformTexture2 = -1
    private var uniformResolution = -1
    private var uniformStaticTime = -1
    private var uniformFlowTime = -1
    private var uniformAmount = -1
    private var uniformDensity = -1
    private var uniformRefraction = -1
    private var uniformTrailClear = -1
    private var uniformStaticDrops = -1
    private var uniformDropletScale = -1
    private var uniformFlowStrength = -1
    private var uniformMistStrength = -1

    private var compileAttempted = false
    private var output: Framebuffer? = null

    private var opened = System.nanoTime()
    private var lastFrameNanos = 0L
    private var lastFrameKey = -1.0
    private var staticPhase = 0.0
    private var flowPhase = 0.0
    private var flowStrength = 0F

    private var cachedTexture = -1
    private var cachedStrength = -1F

    private val projection = BufferUtils.createFloatBuffer(16)
    private val modelView = BufferUtils.createFloatBuffer(16)
    private val viewport = BufferUtils.createIntBuffer(16)

    /** BlurMode 切换到 Rain 时重置雨滴时间轴。 */
    fun reset() {
        opened = System.nanoTime()
        lastFrameNanos = 0L
        lastFrameKey = -1.0
        staticPhase = 0.0
        flowPhase = 0.0
        flowStrength = 0F
        cachedTexture = -1
        cachedStrength = -1F
    }

    fun available(): Boolean {
        ensureProgram()
        return program != 0
    }

    /**
     * @param strength 0..1（Dual Kawase 金字塔深度，与 GlassBlur 同义）
     * @return 合成后的全屏纹理，-1 表示不可用
     */
    fun texture(strength: Float): Int {
        if (!ShaderSupport.isSupported || !GlassBlur.available()) return -1
        ensureProgram()
        if (program == 0) return -1

        val params = Client.rainParams
        val timer = mc.timer
        val frameKey = timer.elapsedTicks + timer.elapsedPartialTicks.toDouble()
        if (frameKey != lastFrameKey) {
            lastFrameKey = frameKey
            advance(params)
            cachedStrength = -1F
        }
        if (cachedTexture != -1 && cachedStrength == strength && GL11.glIsTexture(cachedTexture)) {
            return cachedTexture
        }

        // 清晰源必须在模糊金字塔生成前拍（两者都以当前 framebuffer 为源）
        val sharp = GlassBlur.captureSnapshot()
        if (sharp == -1) return -1
        val blur = GlassBlur.texture(strength)
        if (blur == -1) return -1

        val result = composite(blur, sharp, params)
        if (result <= 0) return -1
        cachedTexture = result
        cachedStrength = strength
        return result
    }

    private fun advance(params: Params) {
        val now = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0.0 else min(0.1, max(0.0, (now - lastFrameNanos) / 1.0e9))
        lastFrameNanos = now
        val elapsed = (now - opened) / 1.0e9
        val ramp = if (params.delay <= 0.001F) 1.0 else max(0.0, min(1.0, (elapsed - params.delay) / 1.5))
        flowStrength = (ramp * ramp * (3.0 - 2.0 * ramp)).toFloat()
        staticPhase += dt * params.speed * 0.08
        flowPhase += dt * params.speed * 0.2 * flowStrength
    }

    private fun ensureProgram() {
        if (compileAttempted) return
        compileAttempted = true
        var vs = 0
        var fs = 0
        try {
            vs = compile(GL20.GL_VERTEX_SHADER, read("rain_glass.vert"))
            fs = compile(GL20.GL_FRAGMENT_SHADER, read("rain_glass.frag"))
            if (vs == 0 || fs == 0) return
            val id = GL20.glCreateProgram()
            GL20.glAttachShader(id, vs)
            GL20.glAttachShader(id, fs)
            GL20.glLinkProgram(id)
            if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == 0) {
                ClientUtils.LOGGER.error("[RainGlass] link failed: {}", GL20.glGetProgramInfoLog(id, 2048))
                GL20.glDeleteProgram(id)
                return
            }
            program = id
            uniformTexture0 = GL20.glGetUniformLocation(id, "Sampler0")
            uniformTexture2 = GL20.glGetUniformLocation(id, "Sampler2")
            uniformResolution = GL20.glGetUniformLocation(id, "uResolution")
            uniformStaticTime = GL20.glGetUniformLocation(id, "StaticTime")
            uniformFlowTime = GL20.glGetUniformLocation(id, "FlowTime")
            uniformAmount = GL20.glGetUniformLocation(id, "Amount")
            uniformDensity = GL20.glGetUniformLocation(id, "Density")
            uniformRefraction = GL20.glGetUniformLocation(id, "Refraction")
            uniformTrailClear = GL20.glGetUniformLocation(id, "TrailClear")
            uniformStaticDrops = GL20.glGetUniformLocation(id, "StaticDrops")
            uniformDropletScale = GL20.glGetUniformLocation(id, "DropletScale")
            uniformFlowStrength = GL20.glGetUniformLocation(id, "FlowStrength")
            uniformMistStrength = GL20.glGetUniformLocation(id, "MistStrength")
        } catch (e: Exception) {
            ClientUtils.LOGGER.error("[RainGlass] compile failed", e)
        } finally {
            if (vs != 0) GL20.glDeleteShader(vs)
            if (fs != 0) GL20.glDeleteShader(fs)
        }
    }

    private fun composite(blur: Int, sharp: Int, params: Params): Int {
        val main = mc.framebuffer ?: return -1
        val width = main.framebufferTextureWidth
        val height = main.framebufferTextureHeight
        if (width <= 0 || height <= 0) return -1

        var target = output
        if (target == null || target.framebufferTextureWidth != width || target.framebufferTextureHeight != height) {
            target?.deleteFramebuffer()
            target = Framebuffer(width, height, false)
            target.setFramebufferFilter(GL11.GL_LINEAR)
            output = target
        }

        val previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
        val previousFramebuffer = GL11.glGetInteger(0x8CA6)
        val previousUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
        viewport.clear()
        GL11.glGetInteger(GL11.GL_VIEWPORT, viewport)
        val previousMatrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE)
        projection.clear()
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projection)
        modelView.clear()
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelView)

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        val previousTexture0 = GL11.glGetInteger(0x8069)
        GL13.glActiveTexture(GL13.GL_TEXTURE1)
        val previousTexture1 = GL11.glGetInteger(0x8069)
        try {
            GL11.glDisable(GL11.GL_BLEND)
            GL11.glDisable(GL11.GL_DEPTH_TEST)
            GL11.glDisable(GL11.GL_ALPHA_TEST)
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
            GL11.glDisable(GL11.GL_STENCIL_TEST)
            GL11.glDisable(GL11.GL_CULL_FACE)
            GL11.glDepthMask(false)
            GL11.glColorMask(true, true, true, true)
            GL11.glEnable(GL11.GL_TEXTURE_2D)

            GL11.glMatrixMode(GL11.GL_PROJECTION)
            GL11.glLoadIdentity()
            GL11.glOrtho(0.0, 1.0, 0.0, 1.0, -1.0, 1.0)
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
            GL11.glLoadIdentity()

            GL20.glUseProgram(program)
            GL20.glUniform1i(uniformTexture0, 0)
            GL20.glUniform1i(uniformTexture2, 1)
            GL20.glUniform2f(uniformResolution, width.toFloat(), height.toFloat())
            GL20.glUniform1f(uniformStaticTime, staticPhase.toFloat())
            GL20.glUniform1f(uniformFlowTime, flowPhase.toFloat())
            GL20.glUniform1f(uniformAmount, params.amount)
            GL20.glUniform1f(uniformDensity, params.density)
            GL20.glUniform1f(uniformRefraction, params.refraction)
            GL20.glUniform1f(uniformTrailClear, params.trails)
            GL20.glUniform1f(uniformStaticDrops, if (params.staticDrops) 1F else 0F)
            GL20.glUniform1f(uniformDropletScale, params.scale)
            GL20.glUniform1f(uniformFlowStrength, flowStrength)
            GL20.glUniform1f(uniformMistStrength, params.mist)

            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, target.framebufferObject)
            GL11.glViewport(0, 0, target.framebufferTextureWidth, target.framebufferTextureHeight)
            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, blur)
            GL13.glActiveTexture(GL13.GL_TEXTURE1)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, sharp)

            GL11.glBegin(GL11.GL_QUADS)
            GL13.glMultiTexCoord2f(GL13.GL_TEXTURE0, 0F, 0F); GL11.glVertex2f(0F, 0F)
            GL13.glMultiTexCoord2f(GL13.GL_TEXTURE0, 0F, 1F); GL11.glVertex2f(0F, 1F)
            GL13.glMultiTexCoord2f(GL13.GL_TEXTURE0, 1F, 1F); GL11.glVertex2f(1F, 1F)
            GL13.glMultiTexCoord2f(GL13.GL_TEXTURE0, 1F, 0F); GL11.glVertex2f(1F, 0F)
            GL11.glEnd()
        } catch (e: Exception) {
            ClientUtils.LOGGER.error("[RainGlass] composite failed", e)
            return -1
        } finally {
            GL20.glUseProgram(previousProgram)
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, previousFramebuffer)
            GL11.glPopAttrib()
            GL11.glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3))
            GL11.glMatrixMode(GL11.GL_PROJECTION)
            GL11.glLoadMatrix(projection)
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
            GL11.glLoadMatrix(modelView)
            GL11.glMatrixMode(previousMatrixMode)
            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            GlStateManager.bindTexture(0)
            GlStateManager.bindTexture(previousTexture0)
            GL13.glActiveTexture(GL13.GL_TEXTURE1)
            GlStateManager.bindTexture(0)
            GlStateManager.bindTexture(previousTexture1)
            GL13.glActiveTexture(previousUnit)
        }
        return target.framebufferTexture
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GL20.glCreateShader(type)
        GL20.glShaderSource(shader, source)
        GL20.glCompileShader(shader)
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            ClientUtils.LOGGER.error("[RainGlass] shader compile failed: {}", GL20.glGetShaderInfoLog(shader, 4096))
            GL20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun read(path: String): String {
        val resource = mc.resourceManager.getResource(ResourceLocation("minecraft", "airplus/shader/$path"))
        Scanner(resource.inputStream, "UTF-8").useDelimiter("\\A").use {
            return if (it.hasNext()) it.next() else ""
        }
    }
}
