/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.render

import net.airplus.utils.client.ClientUtils
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.render.shader.ShaderSupport
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.OpenGlHelper
import net.minecraft.entity.Entity
import net.minecraft.entity.item.EntityEnderPearl
import net.minecraft.entity.item.EntityExpBottle
import net.minecraft.entity.projectile.EntityArrow
import net.minecraft.entity.projectile.EntityEgg
import net.minecraft.entity.projectile.EntityFireball
import net.minecraft.entity.projectile.EntityFishHook
import net.minecraft.entity.projectile.EntityPotion
import net.minecraft.entity.projectile.EntitySnowball
import net.minecraft.util.ResourceLocation
import net.minecraft.util.Vec3
import net.minecraft.world.World
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL20
import java.util.ArrayDeque
import java.util.IdentityHashMap
import java.util.Scanner
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 投掷物飞行特效（迁移自 NeoRaven ProjectileEffectsModule / ProjectileEffectsRenderer）。
 *
 * 对飞行中的投掷物绘制能量尾迹（先宽后窄两层 ribbon）、拖尾火花与弹体光晕；
 * 投掷物落地/消失时在落点播放冲击环 + 光晕。渲染走 gemini_* 着色器程序，
 * 顶点色与 UV 由固定管线立即模式提供（与 NeoRaven 一致）。
 *
 * 所有与模块设置相关的开关/数值通过 [Config] 传入，本类只负责状态跟踪与绘制。
 */
object RavenProjectiles : MinecraftInstance {

    private const val IMPACT_SECONDS = 0.75

    /** 模块设置快照。 */
    class Config(
        val color: Int,
        val ribbon: Boolean,
        val halo: Boolean,
        val sparks: Boolean,
        val burst: Boolean,
        val width: Double,
        val lifetime: Double,
        val detail: Int,
        val haloSize: Double,
        val impactSize: Double,
        val range: Double,
        val arrows: Boolean,
        val pearls: Boolean,
        val thrown: Boolean,
        val potions: Boolean,
        val fireballs: Boolean,
        val hooks: Boolean,
        val throughWalls: Boolean,
    )

    private class Point(val position: Vec3, val time: Double)

    private class Track {
        val points = ArrayDeque<Point>()
        var flying = true
    }

    private val tracks = IdentityHashMap<Entity, Track>()
    private val impacts = ArrayList<Point>()

    private var world: World? = null

    // ===== shaders（首次渲染时才编译，避免类加载期无 GL 上下文） =====
    private var ribbon: GeminiProgram? = null
    private var flare: GeminiProgram? = null
    private var marker: GeminiProgram? = null

    private val modelView = BufferUtils.createFloatBuffer(16)
    private lateinit var camera: Vec3
    private lateinit var right: Vec3
    private lateinit var up: Vec3
    private lateinit var look: Vec3

    fun reset() {
        tracks.clear()
        impacts.clear()
        world = null
    }

    /** 每游戏 tick 调用：采样折线点、推进落地状态、老化尾迹。 */
    fun tick(config: Config) {
        val current = mc.theWorld
        if (world !== current) {
            reset()
            world = current
        }
        val player = mc.thePlayer ?: return
        if (current == null) return

        val now = current.totalWorldTime / 20.0
        val maxDistanceSq = config.range * config.range

        for (entity in current.loadedEntityList) {
            if (!includes(entity, config) || entity.isDead || entity.getDistanceSqToEntity(player) > maxDistanceSq) continue
            val pos = entity.positionVector
            if (entity.ticksExisted > 1 &&
                entity.getDistanceSq(entity.lastTickPosX, entity.lastTickPosY, entity.lastTickPosZ) < 1.0e-8
            ) continue

            val track = tracks.getOrPut(entity) { Track() }
            val last = track.points.peekLast()
            if (last == null || last.position.squareDistanceTo(pos) > 0.0004) {
                track.flying = true
                track.points.addLast(Point(pos, now))
            }
        }

        val entries = tracks.entries.iterator()
        while (entries.hasNext()) {
            val entry = entries.next()
            val entity = entry.key
            val track = entry.value
            if (!includes(entity, config) || entity.getDistanceSqToEntity(player) > maxDistanceSq) {
                entries.remove()
                continue
            }
            val last = track.points.peekLast()
            val removed = entity.isDead || current.getEntityByID(entity.entityId) !== entity
            // 箭矢插入方块后会继续留在世界里。
            val stopped = entity is EntityArrow && last != null && now - last.time >= 0.09
            if (track.flying && (removed || stopped)) {
                track.flying = false
                if (config.burst && track.points.size >= 2) {
                    impacts.add(Point(entity.positionVector, now))
                }
            }
            while (track.points.isNotEmpty() &&
                (now - track.points.peekFirst().time > config.lifetime || track.points.size > config.detail)
            ) {
                track.points.removeFirst()
            }
            if (track.points.isEmpty()) entries.remove()
        }

        impacts.removeAll { point -> now - point.time > IMPACT_SECONDS || !config.burst }
    }

    /** 每帧调用（Render3DEvent）：绘制尾迹、火花、光晕与落地冲击。 */
    fun render(partialTicks: Float, config: Config) {
        val current = world
        if (current == null || current !== mc.theWorld || (tracks.isEmpty() && impacts.isEmpty())) return
        if (!ShaderSupport.isSupported) return

        val now = (current.totalWorldTime + partialTicks) / 20.0
        val rgb = config.color and 0xFFFFFF
        val state = WorldState(config.throughWalls)
        try {
            begin()
            for (entry in tracks.entries) {
                val track = entry.value
                val entity = entry.key
                val head = if (track.flying) position(entity, partialTicks) else null
                trail(track.points, head, entity.entityId, rgb, now, config.lifetime,
                    if (config.ribbon) config.width else 0.0, config.sparks)
                if (head != null && config.halo) {
                    val speed = sqrt(entity.motionX * entity.motionX + entity.motionY * entity.motionY + entity.motionZ * entity.motionZ)
                    flare(head, config.haloSize * (1 + minOf(speed, 2.0) * 0.22), rgb, 0.6875, now)
                }
            }
            for (impact in impacts) {
                val progress = minOf(1.0, (now - impact.time) / IMPACT_SECONDS)
                val alpha = (1 - progress) * (1 - progress)
                impact(impact.position, config.impactSize * (1.2 - alpha), rgb, alpha, now)
            }
        } finally {
            state.close()
            GlStateManager.color(1F, 1F, 1F, 1F)
        }
    }

    private fun includes(entity: Entity, config: Config): Boolean = when (entity) {
        is EntityArrow -> config.arrows
        is EntityEnderPearl -> config.pearls
        is EntityPotion -> config.potions
        is EntitySnowball, is EntityEgg, is EntityExpBottle -> config.thrown
        is EntityFireball -> config.fireballs
        is EntityFishHook -> config.hooks
        else -> false
    }

    private fun begin() {
        if (ribbon == null) {
            ribbon = GeminiProgram("gemini_trajectory_ribbon")
            flare = GeminiProgram("gemini_projectile_flare")
            marker = GeminiProgram("gemini_trajectory_landing")
        }
        val manager = mc.renderManager
        camera = Vec3(manager.viewerPosX, manager.viewerPosY, manager.viewerPosZ)
        modelView.clear()
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelView)
        right = Vec3(modelView.get(0).toDouble(), modelView.get(4).toDouble(), modelView.get(8).toDouble()).normalize()
        up = Vec3(modelView.get(1).toDouble(), modelView.get(5).toDouble(), modelView.get(9).toDouble()).normalize()
        look = right.crossProduct(up)
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE)
    }

    private fun trail(
        points: ArrayDeque<Point>, head: Vec3?, id: Int, rgb: Int, now: Double,
        lifetime: Double, width: Double, sparks: Boolean,
    ) {
        val count = points.size
        if (count < 2) return
        val ribbonProgram = ribbon
        if (width > 0 && ribbonProgram != null && ribbonProgram.valid) {
            ribbonProgram.use()
            strip(points, head, rgb, now, lifetime, width * 3.65, 0.297)
            strip(points, head, rgb, now, lifetime, width, 1.0)
        }
        if (sparks) {
            var index = 0
            for (point in points) {
                if (index % 6 == Math.floorMod(id, 6) && index < count - 1) {
                    val flicker = 0.65 + 0.35 * sin(now * 12 + index * 2.17)
                    flare(point.position, 0.095 * flicker, rgb,
                        opacity(point, now, lifetime, index, count), now + index)
                }
                index++
            }
        }
    }

    private fun opacity(point: Point, now: Double, lifetime: Double, index: Int, count: Int): Double =
        maxOf(0.0, 1 - (now - point.time) / lifetime) * (index + 1) / count * 0.88

    private fun strip(
        points: ArrayDeque<Point>, head: Vec3?, rgb: Int, now: Double, lifetime: Double,
        width: Double, intensity: Double,
    ) {
        val count = points.size
        var index = 0
        var previous: Vec3? = null
        var previousAlpha = 0.0
        val phase = (now * 0.55) % 4096
        GL11.glBegin(GL11.GL_QUADS)
        for (point in points) {
            val current = (if (head != null && index == count - 1) head else point.position).subtract(camera)
            val alpha = opacity(point, now, lifetime, index, count) * intensity
            if (previous != null && previous.squareDistanceTo(current) > 1.0e-10) {
                var side = current.subtract(previous).crossProduct(look).normalize()
                if (side.lengthVector() < 0.001) side = right
                val t0 = (index - 1.0) / (count - 1)
                val t1 = index.toDouble() / (count - 1)
                val w0 = width * (0.22 + 0.78 * t0)
                val w1 = width * (0.22 + 0.78 * t1)
                color(rgb, previousAlpha)
                edge(previous, side, -w0, t0 * 5 - phase, -1.0)
                edge(previous, side, w0, t0 * 5 - phase, 1.0)
                color(rgb, alpha)
                edge(current, side, w1, t1 * 5 - phase, 1.0)
                edge(current, side, -w1, t1 * 5 - phase, -1.0)
            }
            previous = current
            previousAlpha = alpha
            index++
        }
        GL11.glEnd()
    }

    private fun edge(center: Vec3, side: Vec3, width: Double, u: Double, v: Double) {
        GL11.glTexCoord2d(u, v)
        GL11.glVertex3d(
            center.xCoord + side.xCoord * width,
            center.yCoord + side.yCoord * width,
            center.zCoord + side.zCoord * width
        )
    }

    private fun flare(position: Vec3, size: Double, rgb: Int, alpha: Double, time: Double) {
        billboard(flare, position, size, rgb, alpha, time, 0.0)
    }

    private fun impact(position: Vec3, size: Double, rgb: Int, alpha: Double, time: Double) {
        billboard(marker, position, size, rgb, alpha, time, 2.0)
        flare(position, size * 0.72, rgb, alpha * 0.75, time)
    }

    private fun billboard(
        shader: GeminiProgram?, position: Vec3, size: Double, rgb: Int,
        alpha: Double, time: Double, style: Double,
    ) {
        if (shader == null || !shader.valid || alpha <= 0) return
        val center = position.subtract(camera)
        val c = cos(time * 0.28) * size
        val s = sin(time * 0.28) * size
        val horizontal = combine(c, s)
        val vertical = combine(-s, c)
        val bottom = center.subtract(vertical)
        val top = center.add(vertical)
        shader.use()
        color(rgb, alpha)
        GL11.glBegin(GL11.GL_QUADS)
        edge(bottom, horizontal, -1.0, style, 0.0)
        edge(top, horizontal, -1.0, style, 1.0)
        edge(top, horizontal, 1.0, style + 0.999, 1.0)
        edge(bottom, horizontal, 1.0, style + 0.999, 0.0)
        GL11.glEnd()
    }

    private fun combine(x: Double, y: Double): Vec3 = Vec3(
        right.xCoord * x + up.xCoord * y,
        right.yCoord * x + up.yCoord * y,
        right.zCoord * x + up.zCoord * y
    )

    private fun color(rgb: Int, opacity: Double) {
        GL11.glColor4d(
            (rgb shr 16 and 255) / 255.0,
            (rgb shr 8 and 255) / 255.0,
            (rgb and 255) / 255.0,
            maxOf(0.0, minOf(1.0, opacity))
        )
    }

    private fun position(entity: Entity, partial: Float): Vec3 = Vec3(
        entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partial,
        entity.lastTickPosY + (entity.posY - entity.lastTickPosY) * partial,
        entity.lastTickPosZ + (entity.posZ - entity.lastTickPosZ) * partial
    )

    /** 保存/恢复世界渲染期被本特效修改的原始 GL 状态。 */
    private class WorldState(throughWalls: Boolean) {
        private val active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
        private val program = if (OpenGlHelper.shadersSupported) GL11.glGetInteger(0x8B8D) else 0
        private val matrix = GL11.glGetInteger(GL11.GL_MATRIX_MODE)

        init {
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
            GL11.glPushMatrix()
            GL20.glUseProgram(0)
            OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit)
            GL11.glDisable(GL11.GL_TEXTURE_2D)
            OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit)
            GL11.glDisable(GL11.GL_TEXTURE_2D)
            GL11.glDisable(GL11.GL_LIGHTING)
            GL11.glDisable(GL11.GL_FOG)
            GL11.glDisable(GL11.GL_ALPHA_TEST)
            GL11.glDisable(GL11.GL_CULL_FACE)
            GL11.glEnable(GL11.GL_BLEND)
            OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO)
            GL11.glDepthMask(false)
            if (throughWalls) GL11.glDisable(GL11.GL_DEPTH_TEST) else GL11.glEnable(GL11.GL_DEPTH_TEST)
            GL11.glShadeModel(GL11.GL_SMOOTH)
            GL11.glEnable(GL11.GL_LINE_SMOOTH)
        }

        fun close() {
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
            GL11.glPopMatrix()
            GL11.glPopAttrib()
            if (OpenGlHelper.shadersSupported) GL20.glUseProgram(program)
            GlStateManager.setActiveTexture(active)
            GL11.glMatrixMode(matrix)
        }
    }

    /** 单 gel 资源着色器程序（固定 gemini_projectile.vert 顶点着色器）。 */
    private class GeminiProgram(fragment: String) {
        var id = 0
            private set
        val valid get() = id != 0

        init {
            var vs = 0
            var fs = 0
            try {
                vs = compile(GL20.GL_VERTEX_SHADER, read("gemini/gemini_projectile.vert"))
                fs = compile(GL20.GL_FRAGMENT_SHADER, read("gemini/$fragment.frag"))
                if (vs != 0 && fs != 0) {
                    val program = GL20.glCreateProgram()
                    GL20.glAttachShader(program, vs)
                    GL20.glAttachShader(program, fs)
                    GL20.glLinkProgram(program)
                    if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) != 0) {
                        id = program
                    } else {
                        ClientUtils.LOGGER.error("[RavenProjectiles] link failed: {}", GL20.glGetProgramInfoLog(program, 2048))
                        GL20.glDeleteProgram(program)
                    }
                }
            } catch (e: Exception) {
                ClientUtils.LOGGER.error("[RavenProjectiles] shader load failed: {}", fragment, e)
            } finally {
                if (vs != 0) GL20.glDeleteShader(vs)
                if (fs != 0) GL20.glDeleteShader(fs)
            }
        }

        fun use() {
            if (id != 0) GL20.glUseProgram(id)
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GL20.glCreateShader(type)
            GL20.glShaderSource(shader, source)
            GL20.glCompileShader(shader)
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
                ClientUtils.LOGGER.error("[RavenProjectiles] compile failed: {}", GL20.glGetShaderInfoLog(shader, 2048))
                GL20.glDeleteShader(shader)
                return 0
            }
            return shader
        }
    }

    private fun read(path: String): String {
        val resource = mc.resourceManager.getResource(ResourceLocation("minecraft", "airplus/shader/$path"))
        Scanner(resource.inputStream, "UTF-8").useDelimiter("\\A").use {
            return if (it.hasNext()) it.next() else ""
        }
    }
}
