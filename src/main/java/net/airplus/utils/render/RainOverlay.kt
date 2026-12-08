/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.render

import net.airplus.ui.glass.GlassBlur
import net.airplus.utils.client.ClientUtils
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.render.shader.ShaderSupport
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.util.ResourceLocation
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL20
import java.util.Scanner
import kotlin.math.max
import kotlin.math.min

/**
 * 屏幕雨滴叠加层。
 *
 * 复用 Rain 模糊模式的雨滴场着色器：默认只采样当前场景的清晰快照做折射，
 * 并把没有雨滴的像素输出为透明，因此背景保持清晰，只叠加雨滴与水痕；
 * [Params.blur] 开启时改用 [GlassBlur] 的预模糊纹理作为背景并整屏不透明输出，
 * 效果对标 Client 模块 BlurMode = Rain 的雨窗玻璃。
 */
object RainOverlay : MinecraftInstance {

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
        val blur: Boolean = false,
        val blurStrength: Float = 1F,
    )

    private var program = 0
    private var compileAttempted = false

    private var uniformTexture = -1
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
    private var uniformUseScene = -1
    private var uniformScreenBlur = -1

    private var opened = System.nanoTime()
    private var lastFrameNanos = 0L
    private var lastFrameKey = -1.0
    private var staticPhase = 0.0
    private var flowPhase = 0.0
    private var flowStrength = 0F

    private var snapshotFrameKey = -1.0
    private var snapshotTexture = -1

    // 全屏模糊模式：按帧缓存的预模糊纹理（GlassBlur 每帧开头会被 invalidate）
    private var blurFrameKey = -1.0
    private var blurTexture = -1

    private val projection = BufferUtils.createFloatBuffer(16)
    private val modelView = BufferUtils.createFloatBuffer(16)
    private val viewport = BufferUtils.createIntBuffer(16)
    private val textureBinding = BufferUtils.createIntBuffer(16)

    /** 模块关闭时重置时间轴，下次开启雨滴从头开始。 */
    fun reset() {
        opened = System.nanoTime()
        lastFrameNanos = 0L
        lastFrameKey = -1.0
        staticPhase = 0.0
        flowPhase = 0.0
        flowStrength = 0F
        snapshotFrameKey = -1.0
        snapshotTexture = -1
        blurFrameKey = -1.0
        blurTexture = -1
    }

    /** 每帧绘制一次雨滴叠加层。[frameKey] 用于帧内去重（模块可传 timer 累计值）。 */
    fun render(params: Params, frameKey: Double) {
        if (!ShaderSupport.isSupported) return
        ensureProgram()
        if (program == 0) return

        if (frameKey != lastFrameKey) {
            lastFrameKey = frameKey
            advance(params)
        }
        if (params.blur && blurFrameKey != frameKey) {
            blurFrameKey = frameKey
            blurTexture = GlassBlur.texture(params.blurStrength.coerceIn(0.02f, 1f))
        }
        val useBlur = params.blur && blurTexture > 0 && GL11.glIsTexture(blurTexture)
        if (!useBlur && snapshotFrameKey != frameKey) {
            snapshotFrameKey = frameKey
            snapshotTexture = GlassBlur.captureSnapshot()
        }
        draw(params, useBlur)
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

    private fun draw(params: Params, useBlur: Boolean) {
        val previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
        val previousUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
        viewport.clear()
        GL11.glGetInteger(GL11.GL_VIEWPORT, viewport)
        val width = viewport.get(2)
        val height = viewport.get(3)
        if (width <= 0 || height <= 0) return

        val previousMatrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE)
        projection.clear()
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projection)
        modelView.clear()
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelView)

        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        textureBinding.clear()
        GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D, textureBinding)
        val previousTexture = textureBinding.get(0)

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)
        try {
            GL11.glDisable(GL11.GL_DEPTH_TEST)
            GL11.glDisable(GL11.GL_ALPHA_TEST)
            GL11.glDisable(GL11.GL_CULL_FACE)
            GL11.glDepthMask(false)
            GL11.glEnable(GL11.GL_BLEND)
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
            GL11.glEnable(GL11.GL_TEXTURE_2D)

            GL11.glMatrixMode(GL11.GL_PROJECTION)
            GL11.glLoadIdentity()
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
            GL11.glLoadIdentity()

            val useScene = useBlur || (snapshotTexture > 0 && GL11.glIsTexture(snapshotTexture))
            GL20.glUseProgram(program)
            GL20.glUniform1i(uniformTexture, 0)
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
            GL20.glUniform1f(uniformUseScene, if (useScene) 1F else 0F)
            GL20.glUniform1f(uniformScreenBlur, if (useBlur) 1F else 0F)

            GL11.glBindTexture(GL11.GL_TEXTURE_2D, if (useBlur) blurTexture else if (useScene) snapshotTexture else 0)
            GL11.glBegin(GL11.GL_QUADS)
            GL11.glVertex2f(-1F, -1F)
            GL11.glVertex2f(1F, -1F)
            GL11.glVertex2f(1F, 1F)
            GL11.glVertex2f(-1F, 1F)
            GL11.glEnd()
        } catch (e: Exception) {
            ClientUtils.LOGGER.error("[RainOverlay] draw failed", e)
        } finally {
            GL20.glUseProgram(previousProgram)
            GL11.glPopAttrib()
            GL11.glMatrixMode(GL11.GL_PROJECTION)
            GL11.glLoadMatrix(projection)
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
            GL11.glLoadMatrix(modelView)
            GL11.glMatrixMode(previousMatrixMode)
            // 裸 glBindTexture 不经过 GlStateManager 缓存，用两步法重同步
            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            GlStateManager.bindTexture(0)
            GlStateManager.bindTexture(previousTexture)
            GL13.glActiveTexture(previousUnit)
        }
    }

    private fun ensureProgram() {
        if (compileAttempted) return
        compileAttempted = true
        var vs = 0
        var fs = 0
        try {
            vs = compile(GL20.GL_VERTEX_SHADER, read("rain_glass.vert"))
            fs = compile(GL20.GL_FRAGMENT_SHADER, read("rain_overlay.frag"))
            if (vs == 0 || fs == 0) return
            val id = GL20.glCreateProgram()
            GL20.glAttachShader(id, vs)
            GL20.glAttachShader(id, fs)
            GL20.glLinkProgram(id)
            if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == 0) {
                ClientUtils.LOGGER.error("[RainOverlay] link failed: {}", GL20.glGetProgramInfoLog(id, 2048))
                GL20.glDeleteProgram(id)
                return
            }
            program = id
            uniformTexture = GL20.glGetUniformLocation(id, "Sampler0")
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
            uniformUseScene = GL20.glGetUniformLocation(id, "UseScene")
            uniformScreenBlur = GL20.glGetUniformLocation(id, "ScreenBlur")
        } catch (e: Exception) {
            ClientUtils.LOGGER.error("[RainOverlay] compile failed", e)
        } finally {
            if (vs != 0) GL20.glDeleteShader(vs)
            if (fs != 0) GL20.glDeleteShader(fs)
        }
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GL20.glCreateShader(type)
        GL20.glShaderSource(shader, source)
        GL20.glCompileShader(shader)
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            ClientUtils.LOGGER.error("[RainOverlay] shader compile failed: {}", GL20.glGetShaderInfoLog(shader, 4096))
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
