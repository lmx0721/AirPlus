/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.render

import net.airplus.utils.client.ClientUtils.LOGGER
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.render.shader.ShaderSupport
import net.airplus.utils.render.shader.ShaderUtil
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.RenderHelper
import net.minecraft.client.shader.Framebuffer
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL11.*
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL14
import org.lwjgl.opengl.GL20
import java.awt.Color
import kotlin.math.max

/**
 * 迁移自 Tenacity GlowESP 的发光渲染管线。
 *
 * 流程：实体/方块用 chams 着色器写入捕获帧缓冲 -> outline 描边 -> 高斯模糊（或 Kawase 降采样/升采样）
 * -> 合成到主帧缓冲。
 *
 * 性能与稳定性：
 * - 帧缓冲持久复用，仅在窗口尺寸变化时重建；
 * - Shader 与 uniform location 只初始化/查询一次；
 * - 高斯权重按半径缓存，不在每帧分配 FloatBuffer；
 * - 显式保存/恢复 GL 状态（含 GlStateManager 缓存两步法同步），避免外部渲染状态被污染。
 */
object TenacityGlowRenderer : MinecraftInstance {

    private var initialized = false
    private var usable = false

    private var chamsShader: ShaderUtil? = null
    private var outlineShader: ShaderUtil? = null
    private var glowShader: ShaderUtil? = null
    private var kawaseDownShader: ShaderUtil? = null
    private var kawaseUpShader: ShaderUtil? = null

    private var chamsTextureInLoc = -1
    private var chamsColorLoc = -1

    private var outlineTextureInLoc = -1
    private var outlineRadiusLoc = -1
    private var outlineTexelSizeLoc = -1
    private var outlineDirectionLoc = -1

    private var glowTextureInLoc = -1
    private var glowTextureToCheckLoc = -1
    private var glowRadiusLoc = -1
    private var glowTexelSizeLoc = -1
    private var glowDirectionLoc = -1
    private var glowExposureLoc = -1
    private var glowAvoidTextureLoc = -1
    private var glowWeightsLoc = -1

    private var downInTextureLoc = -1
    private var downOffsetLoc = -1
    private var downHalfpixelLoc = -1
    private var downIResolutionLoc = -1

    private var upInTextureLoc = -1
    private var upTextureToCheckLoc = -1
    private var upHalfpixelLoc = -1
    private var upOffsetLoc = -1
    private var upIResolutionLoc = -1
    private var upCheckLoc = -1
    private var upLastPassLoc = -1
    private var upExposureLoc = -1

    private var captureFb: Framebuffer? = null
    private var outlineFb: Framebuffer? = null
    private var glowFb: Framebuffer? = null
    private val kawaseFrames = ArrayList<Framebuffer>(4)
    private var kawaseIterations = -1
    private var fbWidth = -1
    private var fbHeight = -1

    private var weightsRadius = -1
    private val weightsBuffer = BufferUtils.createFloatBuffer(256)

    private var captured = false
    private var savedEntityShadows = false

    private var quadWidth = 0F
    private var quadHeight = 0F

    // ===== 调用方 GL 状态快照 =====
    private var prevActiveTexture = GL13.GL_TEXTURE0
    private var prevUnit0Binding = 0
    private var prevUnit1Binding = 0
    private var prevBlend = false
    private var prevBlendSrc = GL11.GL_SRC_ALPHA
    private var prevBlendDst = GL11.GL_ONE_MINUS_SRC_ALPHA
    private var prevBlendSrcAlpha = GL11.GL_SRC_ALPHA
    private var prevBlendDstAlpha = GL11.GL_ONE_MINUS_SRC_ALPHA
    private var prevAlphaEnabled = false
    private var prevAlphaFunc = GL11.GL_GREATER
    private var prevAlphaRef = 0.1F
    private var prevDepthEnabled = false
    private var prevDepthMask = true
    private var prevCull = false
    private var prevScissorEnabled = false
    private var prevStencilEnabled = false
    private var prevMatrixMode = GL11.GL_MODELVIEW

    private val scissorBuf = BufferUtils.createIntBuffer(16)
    private val colorMaskBuf = BufferUtils.createIntBuffer(16)
    private val currentColorBuf = BufferUtils.createFloatBuffer(16)
    private val alphaRefBuf = BufferUtils.createFloatBuffer(16)
    private val projMatrixBuf = BufferUtils.createFloatBuffer(16)
    private val modelMatrixBuf = BufferUtils.createFloatBuffer(16)

    /** 进入捕获阶段：绑定离屏帧缓冲、切换相机矩阵、启用 chams 着色器 */
    fun beginCapture(partialTicks: Float): Boolean {
        if (captured) abort()
        if (!ensureInitialized()) return false

        val w = mc.displayWidth
        val h = mc.displayHeight
        if (w <= 0 || h <= 0) return false
        ensureFramebuffers(w, h)

        snapshotCallerState()

        // 捕获状态：不混合、开背面剔除、关 alpha test、colorMask/depthMask 全开
        GL11.glDisable(GL11.GL_SCISSOR_TEST)
        GL11.glDisable(GL11.GL_STENCIL_TEST)
        GL11.glDisable(GL11.GL_BLEND)
        GlStateManager.disableBlend()
        GL11.glEnable(GL11.GL_CULL_FACE)
        GlStateManager.enableCull()
        GL11.glDisable(GL11.GL_ALPHA_TEST)
        GlStateManager.disableAlpha()
        GL11.glColorMask(true, true, true, true)
        GL11.glDepthMask(true)
        GL11.glColor4f(1F, 1F, 1F, 1F)
        GlStateManager.color(1F, 1F, 1F, 1F)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)

        savedEntityShadows = mc.gameSettings.entityShadows
        mc.gameSettings.entityShadows = false

        val fb = captureFb!!
        fb.setFramebufferColor(0F, 0F, 0F, 0F)
        fb.framebufferClear()
        fb.bindFramebuffer(true)

        chamsShader!!.init()
        if (chamsTextureInLoc != -1) GL20.glUniform1i(chamsTextureInLoc, 0)
        mc.entityRenderer.setupCameraTransform(partialTicks, 0)

        captured = true
        return true
    }

    /** 设置当前绘制实体/方块的 chams 颜色（与 Tenacity 一致，alpha 固定为 1） */
    fun setColor(color: Color) {
        if (!captured) return
        val loc = chamsColorLoc
        if (loc == -1) return
        // 个别图层可能在渲染后重新打开混合/alpha test，逐实体复位保证 chams 输出干净
        GL11.glDisable(GL11.GL_BLEND)
        GlStateManager.disableBlend()
        GL11.glDisable(GL11.GL_ALPHA_TEST)
        GlStateManager.disableAlpha()
        GL20.glUniform4f(loc, color.red / 255F, color.green / 255F, color.blue / 255F, 1F)
    }

    /** 结束捕获并执行描边 / 模糊 / 合成到主帧缓冲 */
    fun end(
        kawase: Boolean,
        radius: Int,
        iterations: Int,
        offset: Int,
        exposure: Float,
        separate: Boolean,
        fade: Float
    ) {
        if (!captured) return
        captured = false
        chamsShader!!.unload()

        val w = mc.displayWidth
        val h = mc.displayHeight
        val safeRadius = radius.coerceIn(1, 255)
        val safeExposure = exposure * fade

        try {
            leaveCaptureState()

            // outline 描边：先纵向再横向，两次结果叠加到同一个描边帧缓冲
            val outline = outlineFb!!
            clearFramebuffer(outline)
            outline.bindFramebuffer(true)
            GL11.glEnable(GL11.GL_BLEND)
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
            GL11.glEnable(GL11.GL_ALPHA_TEST)
            GL11.glAlphaFunc(GL11.GL_GREATER, 0F)
            GL11.glEnable(GL11.GL_TEXTURE_2D)
            GL11.glColor4f(1F, 1F, 1F, 1F)

            val oShader = outlineShader!!
            oShader.init()
            if (outlineTextureInLoc != -1) GL20.glUniform1i(outlineTextureInLoc, 0)
            val outlineRadius = if (kawase) iterations.toFloat() * 2F else safeRadius.toFloat() / 1.5F
            if (outlineRadiusLoc != -1) GL20.glUniform1f(outlineRadiusLoc, outlineRadius)
            if (outlineTexelSizeLoc != -1) GL20.glUniform2f(outlineTexelSizeLoc, 1F / w, 1F / h)

            bindUnit0Raw(captureFb!!.framebufferTexture)
            if (outlineDirectionLoc != -1) GL20.glUniform2f(outlineDirectionLoc, 0F, 1F)
            drawQuads()
            bindUnit0Raw(captureFb!!.framebufferTexture)
            if (outlineDirectionLoc != -1) GL20.glUniform2f(outlineDirectionLoc, 1F, 0F)
            drawQuads()
            oShader.unload()

            if (kawase) {
                // Kawase Glow：降采样链 -> 升采样链 -> 最后一遍带曝光/独立纹理检测 -> 合成
                val passes = 3 // 与 Tenacity 原实现一致
                ensureKawase(w, h, passes)

                GL14.glBlendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE)
                GL11.glAlphaFunc(GL11.GL_GREATER, 0F)

                renderFbo(kawaseFrames[1], outline.framebufferTexture, kawaseDownShader!!,
                    downInTextureLoc, downOffsetLoc, downHalfpixelLoc, downIResolutionLoc, offset.toFloat())
                for (i in 1 until passes) {
                    renderFbo(kawaseFrames[i + 1], kawaseFrames[i].framebufferTexture, kawaseDownShader!!,
                        downInTextureLoc, downOffsetLoc, downHalfpixelLoc, downIResolutionLoc, offset.toFloat())
                }
                for (i in passes downTo 2) {
                    renderFbo(kawaseFrames[i - 1], kawaseFrames[i].framebufferTexture, kawaseUpShader!!,
                        upInTextureLoc, upOffsetLoc, upHalfpixelLoc, upIResolutionLoc, offset.toFloat())
                }

                // 最终升采样：应用 exposure / 独立纹理剔除
                val lastBuffer = kawaseFrames[0]
                clearFramebuffer(lastBuffer)
                lastBuffer.bindFramebuffer(true)
                val upShader = kawaseUpShader!!
                upShader.init()
                if (upOffsetLoc != -1) GL20.glUniform2f(upOffsetLoc, offset.toFloat(), offset.toFloat())
                if (upInTextureLoc != -1) GL20.glUniform1i(upInTextureLoc, 0)
                if (upCheckLoc != -1) GL20.glUniform1i(upCheckLoc, if (separate) 1 else 0)
                if (upLastPassLoc != -1) GL20.glUniform1f(upLastPassLoc, 1F)
                if (upExposureLoc != -1) GL20.glUniform1f(upExposureLoc, safeExposure)
                if (upTextureToCheckLoc != -1) GL20.glUniform1i(upTextureToCheckLoc, 1)
                if (upHalfpixelLoc != -1) GL20.glUniform2f(upHalfpixelLoc,
                    1F / lastBuffer.framebufferWidth, 1F / lastBuffer.framebufferHeight)
                if (upIResolutionLoc != -1) GL20.glUniform2f(upIResolutionLoc,
                    lastBuffer.framebufferWidth.toFloat(), lastBuffer.framebufferHeight.toFloat())

                bindUnit1Raw(captureFb!!.framebufferTexture)
                bindUnit0Raw(kawaseFrames[1].framebufferTexture)
                drawQuads()
                upShader.unload()

                // 合成到主帧缓冲
                GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
                mc.framebuffer.bindFramebuffer(true)
                GL11.glEnable(GL11.GL_TEXTURE_2D)
                GL11.glColor4f(1F, 1F, 1F, 1F)
                bindUnit0Raw(lastBuffer.framebufferTexture)
                drawQuads()
            } else {
                // 普通 Glow：先横向模糊到 glowFb，再纵向模糊并带曝光直接合成到主帧缓冲
                val glow = glowFb!!
                clearFramebuffer(glow)
                glow.bindFramebuffer(true)
                val gShader = glowShader!!
                gShader.init()
                uploadGlowUniforms(1F, 0F, safeRadius, safeExposure, separate, w, h)
                bindUnit0Raw(outline.framebufferTexture)
                GL14.glBlendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE)
                drawQuads()
                gShader.unload()

                mc.framebuffer.bindFramebuffer(true)
                GL11.glEnable(GL11.GL_TEXTURE_2D)
                GL11.glColor4f(1F, 1F, 1F, 1F)
                gShader.init()
                uploadGlowUniforms(0F, 1F, safeRadius, safeExposure, separate, w, h)
                if (separate) bindUnit1Raw(captureFb!!.framebufferTexture)
                bindUnit0Raw(glow.framebufferTexture)
                GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
                drawQuads()
                gShader.unload()
            }
        } finally {
            finishRestore()
        }
    }

    /** 异常路径：放弃本次发光合成，但仍完整恢复 GL 状态 */
    fun abort() {
        if (!captured) return
        captured = false
        chamsShader?.unload()
        try {
            leaveCaptureState()
        } finally {
            finishRestore()
        }
    }

    private fun ensureInitialized(): Boolean {
        if (initialized) return usable
        initialized = true

        if (!ShaderSupport.isSupported) {
            usable = false
            return false
        }

        try {
            chamsShader = ShaderUtil("chams")
            outlineShader = ShaderUtil("tenacityOutline")
            glowShader = ShaderUtil("glow")
            kawaseDownShader = ShaderUtil("kawaseDownBloom")
            kawaseUpShader = ShaderUtil("kawaseUpGlow")

            chamsShader!!.let {
                chamsTextureInLoc = it.getUniform("textureIn")
                chamsColorLoc = it.getUniform("color")
            }
            outlineShader!!.let {
                outlineTextureInLoc = it.getUniform("textureIn")
                outlineRadiusLoc = it.getUniform("radius")
                outlineTexelSizeLoc = it.getUniform("texelSize")
                outlineDirectionLoc = it.getUniform("direction")
            }
            glowShader!!.let {
                glowTextureInLoc = it.getUniform("textureIn")
                glowTextureToCheckLoc = it.getUniform("textureToCheck")
                glowRadiusLoc = it.getUniform("radius")
                glowTexelSizeLoc = it.getUniform("texelSize")
                glowDirectionLoc = it.getUniform("direction")
                glowExposureLoc = it.getUniform("exposure")
                glowAvoidTextureLoc = it.getUniform("avoidTexture")
                glowWeightsLoc = it.getUniform("weights")
            }
            kawaseDownShader!!.let {
                downInTextureLoc = it.getUniform("inTexture")
                downOffsetLoc = it.getUniform("offset")
                downHalfpixelLoc = it.getUniform("halfpixel")
                downIResolutionLoc = it.getUniform("iResolution")
            }
            kawaseUpShader!!.let {
                upInTextureLoc = it.getUniform("inTexture")
                upTextureToCheckLoc = it.getUniform("textureToCheck")
                upHalfpixelLoc = it.getUniform("halfpixel")
                upOffsetLoc = it.getUniform("offset")
                upIResolutionLoc = it.getUniform("iResolution")
                upCheckLoc = it.getUniform("check")
                upLastPassLoc = it.getUniform("lastPass")
                upExposureLoc = it.getUniform("exposure")
            }
            usable = true
        } catch (t: Throwable) {
            LOGGER.error("[TenacityGlow] Shader initialization failed", t)
            usable = false
        }
        return usable
    }

    private fun ensureFramebuffers(w: Int, h: Int) {
        if (fbWidth == w && fbHeight == h && captureFb != null && outlineFb != null && glowFb != null) return

        releaseFramebuffers()
        fbWidth = w
        fbHeight = h
        captureFb = Framebuffer(w, h, false)
        outlineFb = Framebuffer(w, h, false)
        glowFb = Framebuffer(w, h, false)
    }

    private fun releaseFramebuffers() {
        captureFb?.deleteFramebuffer()
        outlineFb?.deleteFramebuffer()
        glowFb?.deleteFramebuffer()
        captureFb = null
        outlineFb = null
        glowFb = null
        kawaseFrames.forEach { it.deleteFramebuffer() }
        kawaseFrames.clear()
        kawaseIterations = -1
    }

    private fun ensureKawase(w: Int, h: Int, passes: Int) {
        if (kawaseIterations == passes && kawaseFrames.size == passes + 1 &&
            kawaseFrames[0].framebufferWidth == w && kawaseFrames[0].framebufferHeight == h
        ) return

        kawaseFrames.forEach { it.deleteFramebuffer() }
        kawaseFrames.clear()
        kawaseIterations = passes

        kawaseFrames.add(Framebuffer(w, h, false))
        for (i in 1..passes) {
            val fw = max(1, w / (1 shl i))
            val fh = max(1, h / (1 shl i))
            val frame = Framebuffer(fw, fh, false)
            configureLinearMirrored(frame.framebufferTexture)
            kawaseFrames.add(frame)
        }
    }

    private fun configureLinearMirrored(texture: Int) {
        val prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL14.GL_MIRRORED_REPEAT)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL14.GL_MIRRORED_REPEAT)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev)
    }

    private fun clearFramebuffer(fb: Framebuffer) {
        fb.setFramebufferColor(0F, 0F, 0F, 0F)
        fb.framebufferClear()
    }

    private fun snapshotCallerState() {
        prevActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        prevUnit0Binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
        GL13.glActiveTexture(GL13.GL_TEXTURE1)
        prevUnit1Binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)

        prevBlend = GL11.glIsEnabled(GL11.GL_BLEND)
        prevBlendSrc = GL11.glGetInteger(GL11.GL_BLEND_SRC)
        prevBlendDst = GL11.glGetInteger(GL11.GL_BLEND_DST)
        prevBlendSrcAlpha = GL11.glGetInteger(0x80CA)
        prevBlendDstAlpha = GL11.glGetInteger(0x80CB)
        prevAlphaEnabled = GL11.glIsEnabled(GL11.GL_ALPHA_TEST)
        prevAlphaFunc = GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC)
        alphaRefBuf.clear()
        GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF, alphaRefBuf)
        prevAlphaRef = alphaRefBuf.get(0)
        prevDepthEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
        prevDepthMask = GL11.glGetInteger(GL11.GL_DEPTH_WRITEMASK) == GL11.GL_TRUE
        prevCull = GL11.glIsEnabled(GL11.GL_CULL_FACE)
        prevScissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)
        scissorBuf.clear()
        GL11.glGetInteger(GL11.GL_SCISSOR_BOX, scissorBuf)
        prevStencilEnabled = GL11.glIsEnabled(GL11.GL_STENCIL_TEST)

        colorMaskBuf.clear()
        if (!LwjglCompat.snapshotColorMask(colorMaskBuf)) {
            LwjglCompat.fallbackColorMaskAllTrue(colorMaskBuf)
        }
        currentColorBuf.clear()
        GL11.glGetFloat(LwjglCompat.GL_CURRENT_COLOR, currentColorBuf)

        prevMatrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE)
        projMatrixBuf.clear()
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projMatrixBuf)
        modelMatrixBuf.clear()
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelMatrixBuf)
    }

    /** 从相机捕获状态切到 2D GUI 正交矩阵（全屏四边形 pass 用），主帧缓冲绑定留在 finishRestore/合成时处理 */
    private fun leaveCaptureState() {
        mc.gameSettings.entityShadows = savedEntityShadows
        mc.entityRenderer.disableLightmap()
        RenderHelper.disableStandardItemLighting()

        val sr = ScaledResolution(mc)
        quadWidth = sr.scaledWidth_double.toFloat()
        quadHeight = sr.scaledHeight_double.toFloat()

        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glLoadIdentity()
        GL11.glOrtho(0.0, sr.scaledWidth_double, sr.scaledHeight_double.toDouble(), 0.0, 1000.0, 3000.0)
        GL11.glTranslated(0.0, 0.0, -2000.0)
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        GL11.glLoadIdentity()

        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL11.glDisable(GL11.GL_SCISSOR_TEST)
        GL11.glDisable(GL11.GL_STENCIL_TEST)
        GL11.glDisable(GL11.GL_DEPTH_TEST)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GlStateManager.disableCull()
        GL11.glColorMask(true, true, true, true)
        GL11.glDepthMask(true)
        GL11.glColor4f(1F, 1F, 1F, 1F)
    }

    private fun finishRestore() {
        mc.framebuffer.bindFramebuffer(true)
        mc.gameSettings.entityShadows = savedEntityShadows
        mc.entityRenderer.disableLightmap()
        RenderHelper.disableStandardItemLighting()

        // 还原矩阵
        GL11.glMatrixMode(GL11.GL_PROJECTION)
        projMatrixBuf.rewind()
        GL11.glLoadMatrix(projMatrixBuf)
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        modelMatrixBuf.rewind()
        GL11.glLoadMatrix(modelMatrixBuf)
        GL11.glMatrixMode(prevMatrixMode)

        // unit-0 / unit-1 绑定还原（裸 GL + GlStateManager 同步缓存）
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevUnit0Binding)
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0)
        GlStateManager.bindTexture(prevUnit0Binding)

        GL13.glActiveTexture(GL13.GL_TEXTURE1)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevUnit1Binding)
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE1)
        GlStateManager.bindTexture(prevUnit1Binding)

        GlStateManager.setActiveTexture(prevActiveTexture)

        // 当前颜色还原：真实 + GlStateManager.color 缓存同步
        GL11.glColor4f(currentColorBuf[0], currentColorBuf[1], currentColorBuf[2], currentColorBuf[3])
        GlStateManager.color(currentColorBuf[0], currentColorBuf[1], currentColorBuf[2], currentColorBuf[3])

        // colorMask 两步法恢复
        val m0 = colorMaskBuf[0] == GL11.GL_TRUE
        val m1 = colorMaskBuf[1] == GL11.GL_TRUE
        val m2 = colorMaskBuf[2] == GL11.GL_TRUE
        val m3 = colorMaskBuf[3] == GL11.GL_TRUE
        GlStateManager.colorMask(!m0, !m1, !m2, !m3)
        GlStateManager.colorMask(m0, m1, m2, m3)

        // depthMask 两步法恢复
        GlStateManager.depthMask(!prevDepthMask)
        GlStateManager.depthMask(prevDepthMask)

        // blend 因数与开关两步法恢复
        GlStateManager.tryBlendFuncSeparate(GL11.GL_ZERO, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE)
        GlStateManager.tryBlendFuncSeparate(prevBlendSrc, prevBlendDst, prevBlendSrcAlpha, prevBlendDstAlpha)
        if (prevBlend) {
            GlStateManager.disableBlend()
            GlStateManager.enableBlend()
        } else {
            GlStateManager.enableBlend()
            GlStateManager.disableBlend()
        }

        // alpha test
        GL11.glAlphaFunc(prevAlphaFunc, prevAlphaRef)
        GlStateManager.alphaFunc(prevAlphaFunc, prevAlphaRef)
        if (prevAlphaEnabled) {
            GlStateManager.disableAlpha()
            GlStateManager.enableAlpha()
        } else {
            GlStateManager.enableAlpha()
            GlStateManager.disableAlpha()
        }

        // depth test
        if (prevDepthEnabled) {
            GlStateManager.disableDepth()
            GlStateManager.enableDepth()
        } else {
            GlStateManager.enableDepth()
            GlStateManager.disableDepth()
        }

        // cull
        if (prevCull) {
            GlStateManager.disableCull()
            GlStateManager.enableCull()
        } else {
            GlStateManager.enableCull()
            GlStateManager.disableCull()
        }

        // stencil / scissor：无缓存包装，裸还原
        if (prevStencilEnabled) GL11.glEnable(GL11.GL_STENCIL_TEST) else GL11.glDisable(GL11.GL_STENCIL_TEST)
        GL11.glScissor(scissorBuf[0], scissorBuf[1], scissorBuf[2], scissorBuf[3])
        if (prevScissorEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST) else GL11.glDisable(GL11.GL_SCISSOR_TEST)
    }

    private fun bindUnit0Raw(texture: Int) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
    }

    private fun bindUnit1Raw(texture: Int) {
        GL13.glActiveTexture(GL13.GL_TEXTURE1)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
    }

    private fun renderFbo(
        target: Framebuffer,
        sourceTexture: Int,
        shader: ShaderUtil,
        inTextureLoc: Int,
        offsetLoc: Int,
        halfpixelLoc: Int,
        iResolutionLoc: Int,
        offset: Float
    ) {
        clearFramebuffer(target)
        target.bindFramebuffer(true)
        shader.init()
        bindUnit0Raw(sourceTexture)
        GL11.glColor4f(1F, 1F, 1F, 1F)
        if (offsetLoc != -1) GL20.glUniform2f(offsetLoc, offset, offset)
        if (inTextureLoc != -1) GL20.glUniform1i(inTextureLoc, 0)
        if (halfpixelLoc != -1) GL20.glUniform2f(halfpixelLoc,
            1F / target.framebufferWidth, 1F / target.framebufferHeight)
        if (iResolutionLoc != -1) GL20.glUniform2f(iResolutionLoc,
            target.framebufferWidth.toFloat(), target.framebufferHeight.toFloat())
        // kawaseUpGlow 中间 pass 需要 check=0 / lastPass=0
        if (shader === kawaseUpShader) {
            if (upCheckLoc != -1) GL20.glUniform1i(upCheckLoc, 0)
            if (upLastPassLoc != -1) GL20.glUniform1f(upLastPassLoc, 0F)
        }
        drawQuads()
        shader.unload()
    }

    private fun uploadGlowUniforms(
        dirX: Float,
        dirY: Float,
        radius: Int,
        exposure: Float,
        separate: Boolean,
        w: Int,
        h: Int
    ) {
        if (glowTextureInLoc != -1) GL20.glUniform1i(glowTextureInLoc, 0)
        if (glowTextureToCheckLoc != -1) GL20.glUniform1i(glowTextureToCheckLoc, 1)
        if (glowRadiusLoc != -1) GL20.glUniform1f(glowRadiusLoc, radius.toFloat())
        if (glowTexelSizeLoc != -1) GL20.glUniform2f(glowTexelSizeLoc, 1F / w, 1F / h)
        if (glowDirectionLoc != -1) GL20.glUniform2f(glowDirectionLoc, dirX, dirY)
        if (glowExposureLoc != -1) GL20.glUniform1f(glowExposureLoc, exposure)
        if (glowAvoidTextureLoc != -1) GL20.glUniform1i(glowAvoidTextureLoc, if (separate) 1 else 0)
        ensureWeights(radius)
        if (glowWeightsLoc != -1) {
            weightsBuffer.position(0)
            GL20.glUniform1(glowWeightsLoc, weightsBuffer)
        }
    }

    private fun ensureWeights(radius: Int) {
        if (weightsRadius == radius) return
        weightsRadius = radius
        weightsBuffer.position(0)
        for (i in 1..radius) {
            weightsBuffer.put(gaussian(i.toFloat(), radius.toFloat() / 2F))
        }
        while (weightsBuffer.position() < 256) weightsBuffer.put(0F)
        weightsBuffer.flip()
    }

    private fun gaussian(x: Float, sigma: Float): Float {
        val sigmaSq = sigma * sigma
        val factor = 1.0 / Math.sqrt(2.0 * Math.PI * sigmaSq)
        return (factor * Math.exp(-(x * x) / (2.0 * sigmaSq))).toFloat()
    }

    private fun drawQuads() {
        GL11.glBegin(GL11.GL_QUADS)
        GL11.glTexCoord2f(0F, 1F)
        GL11.glVertex2f(0F, 0F)
        GL11.glTexCoord2f(0F, 0F)
        GL11.glVertex2f(0F, quadHeight)
        GL11.glTexCoord2f(1F, 0F)
        GL11.glVertex2f(quadWidth, quadHeight)
        GL11.glTexCoord2f(1F, 1F)
        GL11.glVertex2f(quadWidth, 0F)
        GL11.glEnd()
    }
}
