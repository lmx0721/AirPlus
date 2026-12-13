/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 *
 * 世界空间扫描点云（移植自 Oranger01/MCshaders 的 MCshaders-Lidar）。
 */
package net.airplus.utils.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * 世界空间扫描点云（Lidar）。
 * <p>
 * 原版是 1.21.2+ 的 post_effect 管线 + 数据包 carrier，这里改成纯客户端实现：
 * <ul>
 *   <li>扫描相机位姿直接由 CPU 用 uniform 传入（原版靠自定义物品模型把 yaw/pitch 编码到屏幕顶行）；</li>
 *   <li>深度取自主帧缓冲（与 MotionBlur 同一套 glCopyTexSubImage2D 深度拷贝）；</li>
 *   <li>扫描首帧把「沿扫描相机 forward 轴的视距」编码成 16bit 存进一张 RGBA8 快照纹理，
 *       点云 pass 用它做遮挡测试，保证背面/被遮挡表面不出点。</li>
 * </ul>
 * 每帧在世界渲染完成后、手部/ESP/HUD 之前调用（MixinEntityRenderer 的 hand 段），
 * 因此 ESP 与手部保持清晰。合成方式是加色混合（GL_ONE, GL_ONE），等价原版的 In + 点。
 */
public final class LidarRenderer {
    private LidarRenderer() { }

    private static final int GL_FRAMEBUFFER_BINDING = 0x8CA6;

    /** 每帧由模块填写的参数。 */
    public static final class Config {
        /** 0 = 扫描模式（冻结快照 + 扫描线），1 = 镜头模式（实时点云）。 */
        public int mode = 0;
        /** 扫描周期（秒）。 */
        public float cycle = 6f;
        /** 单次扫描线扫过整屏的时长（秒）。 */
        public float sweep = 1f;
        /** 最大扫描深度（格）。 */
        public float maxDepth = 40f;
        /** 世界格子大小（格）。 */
        public float cellSize = 0.5f;
        /** 点半径（像素）。 */
        public float pointRadius = 2.5f;
        /** 扫描线强度。 */
        public float lineStrength = 0.45f;
        /** 淡出起点（占周期的比例）。 */
        public float fadeStart = 0.83f;
        /** 淡出时长（秒）。 */
        public float fadeDuration = 1f;
        /** 扫描时深度比较的遮挡容差（格）。 */
        public float occlusionTolerance = 0.5f;
        /** 远距离深度淡出起点（占最大深度的比例）。 */
        public float depthFadeStart = 0.8f;
        /** 点亮度（0..1）。 */
        public float pointAlpha = 1f;
        /** true = 按原图色相量化到橙/蓝/绿，false = 保留原图颜色。 */
        public boolean palette = true;
        /** 扫描线颜色，也是量化未命中时的默认点色。 */
        public int lineColor = 0xFFFFFF;
        public int lavaColor = 0xFFB340;
        public int waterColor = 0x3380FF;
        public int greenColor = 0x4DD959;
        /** 色相容差。 */
        public float hueTolerance = 0.03f;
        /** 最低饱和度。 */
        public float minSaturation = 0.2f;
    }

    private static final String VERTEX =
            "#version 120\n" +
            "void main() {\n" +
            "  gl_TexCoord[0] = gl_MultiTexCoord0;\n" +
            "  gl_Position = vec4(gl_Vertex.xy, 0.0, 1.0);\n" +
            "}";

    /** 扫描首帧：把「沿相机 forward 轴的视距」编码成 16bit 存进 RG。 */
    private static final String SNAPSHOT_FRAGMENT =
            "#version 120\n" +
            "uniform sampler2D depthTex;\n" +
            "uniform vec2 nearFar;\n" +
            "uniform float maxDepth;\n" +
            "vec4 encode16(float v) {\n" +
            "  float u = floor(clamp(v, 0.0, 1.0) * 65535.0 + 0.5);\n" +
            "  float hi = floor(u / 256.0);\n" +
            "  float lo = u - hi * 256.0;\n" +
            "  return vec4(hi / 255.0, lo / 255.0, 0.0, 1.0);\n" +
            "}\n" +
            "void main() {\n" +
            "  float d = texture2D(depthTex, gl_TexCoord[0].st).r;\n" +
            "  float n = nearFar.x;\n" +
            "  float f = nearFar.y;\n" +
            "  float ndc = d * 2.0 - 1.0;\n" +
            "  float z = (2.0 * n * f) / max((f + n) - ndc * (f - n), 0.0001);\n" +
            "  gl_FragColor = encode16(clamp(z / max(maxDepth, 1.0), 0.0, 1.0));\n" +
            "}";

    /** 点云合成：世界格点 + 扫描时视锥/遮挡判定 + 深度淡出 + 可选色相量化。 */
    private static final String POINTS_FRAGMENT =
            "#version 120\n" +
            "uniform sampler2D colorTex;\n" +
            "uniform sampler2D depthTex;\n" +
            "uniform sampler2D scanDepthTex;\n" +
            "uniform vec2 screenSize;\n" +
            "uniform vec2 nearFar;\n" +
            "uniform float tanHalf;\n" +
            "uniform float aspect;\n" +
            "uniform vec3 camPos;\n" +
            "uniform vec3 camFwd;\n" +
            "uniform vec3 camRight;\n" +
            "uniform vec3 scanPos;\n" +
            "uniform vec3 scanFwd;\n" +
            "uniform vec3 scanRight;\n" +
            "uniform vec3 scanUp;\n" +
            "uniform float scanTanHalf;\n" +
            "uniform float maxDepth;\n" +
            "uniform float cellSize;\n" +
            "uniform float pointRadius;\n" +
            "uniform float progress;\n" +
            "uniform float fade;\n" +
            "uniform float lineStrength;\n" +
            "uniform float lineActive;\n" +
            "uniform float depthFadeStart;\n" +
            "uniform float occlusionTolerance;\n" +
            "uniform float pointAlpha;\n" +
            "uniform float cameraMode;\n" +
            "uniform float paletteMode;\n" +
            "uniform float hueTolerance;\n" +
            "uniform float minSaturation;\n" +
            "uniform vec3 lineColor;\n" +
            "uniform vec3 lavaColor;\n" +
            "uniform vec3 waterColor;\n" +
            "uniform vec3 greenColor;\n" +
            "float decode16(vec4 c) {\n" +
            "  float hi = floor(c.r * 255.0 + 0.5);\n" +
            "  float lo = floor(c.g * 255.0 + 0.5);\n" +
            "  return (hi * 256.0 + lo) / 65535.0;\n" +
            "}\n" +
            "vec2 pixelUv(vec2 px) {\n" +
            "  return (px + 0.5) / screenSize;\n" +
            "}\n" +
            "void main() {\n" +
            "  vec2 uv = gl_TexCoord[0].st;\n" +
            "  bool live = cameraMode > 0.5;\n" +
            "  float line = 0.0;\n" +
            "  if (!live && lineActive > 0.5) {\n" +
            "    line = 1.0 - smoothstep(0.0, 0.0035, abs(uv.y - (1.0 - progress)));\n" +
            "  }\n" +
            "  vec3 col = lineColor * line * lineStrength;\n" +
            "  float d = texture2D(depthTex, uv).r;\n" +
            "  if (d > 0.0 && d < 0.99999) {\n" +
            "    float n = nearFar.x;\n" +
            "    float f = nearFar.y;\n" +
            "    float ndc = d * 2.0 - 1.0;\n" +
            "    float z = (2.0 * n * f) / max((f + n) - ndc * (f - n), 0.0001);\n" +
            "    vec2 ndc2 = uv * 2.0 - 1.0;\n" +
            "    vec3 camUp = cross(camRight, camFwd);\n" +
            "    vec3 wp = camPos + camFwd * z\n" +
            "            + camRight * (ndc2.x * tanHalf * aspect * z)\n" +
            "            + camUp * (ndc2.y * tanHalf * z);\n" +
            "    float cell = max(cellSize, 0.005);\n" +
            "    vec3 ccell = (floor(wp / cell) + 0.5) * cell;\n" +
            "    vec3 delta = ccell - camPos;\n" +
            "    float zc = dot(delta, camFwd);\n" +
            "    if (zc > n) {\n" +
            "      float xc = dot(delta, camRight);\n" +
            "      float yc = dot(delta, camUp);\n" +
            "      vec2 uvC = vec2(0.5 + xc / (2.0 * tanHalf * aspect * zc),\n" +
            "                      0.5 + yc / (2.0 * tanHalf * zc));\n" +
            "      float dpx = length((uv - uvC) * screenSize);\n" +
            "      float radius = max(pointRadius, 0.5);\n" +
            "      float dotMask = 1.0 - smoothstep(radius, radius + 1.0, dpx);\n" +
            "      float sz = 0.0;\n" +
            "      bool visible = false;\n" +
            "      if (live) {\n" +
            "        // live mode: depth is the currently visible surface, dots follow the camera\n" +
            "        sz = zc;\n" +
            "        visible = true;\n" +
            "      } else {\n" +
            "        vec3 sd = wp - scanPos;\n" +
            "        sz = dot(sd, scanFwd);\n" +
            "        bool inScan = false;\n" +
            "        bool visibleAtScan = false;\n" +
            "        float scanRow = 0.0;\n" +
            "        if (sz > n && sz < maxDepth) {\n" +
            "          float sx = dot(sd, scanRight);\n" +
            "          float sy = dot(sd, scanUp);\n" +
            "          vec2 uvScan = vec2(0.5 + sx / (2.0 * scanTanHalf * aspect * sz),\n" +
            "                             0.5 + sy / (2.0 * scanTanHalf * sz));\n" +
            "          inScan = uvScan.x >= -0.002 && uvScan.x <= 1.002 &&\n" +
            "                   uvScan.y >= -0.002 && uvScan.y <= 1.002;\n" +
            "          scanRow = uvScan.y;\n" +
            "          if (inScan && dotMask > 0.0) {\n" +
            "            vec2 basePix = clamp(uvScan, 0.0, 1.0) * screenSize;\n" +
            "            float bestDiff = 1.0e9;\n" +
            "            float zMin3 = 1.0e9;\n" +
            "            float zMax3 = -1.0e9;\n" +
            "            for (int dy = -2; dy <= 2; ++dy) {\n" +
            "              for (int dx = -2; dx <= 2; ++dx) {\n" +
            "                vec2 sp = clamp(basePix + vec2(float(dx), float(dy)), vec2(0.0), screenSize - 1.0);\n" +
            "                float zs = decode16(texture2D(scanDepthTex, pixelUv(sp))) * maxDepth;\n" +
            "                bestDiff = min(bestDiff, abs(sz - zs));\n" +
            "                if (dx >= -1 && dx <= 1 && dy >= -1 && dy <= 1) {\n" +
            "                  zMin3 = min(zMin3, zs);\n" +
            "                  zMax3 = max(zMax3, zs);\n" +
            "                }\n" +
            "              }\n" +
            "            }\n" +
            "            float range3 = max(zMax3 - zMin3, 0.0);\n" +
            "            float tol = max(occlusionTolerance, range3 * 0.75);\n" +
            "            visibleAtScan = bestDiff <= tol;\n" +
            "          }\n" +
            "        }\n" +
            "        visible = inScan && visibleAtScan && progress >= 1.0 - scanRow;\n" +
            "      }\n" +
            "      if (dotMask > 0.0 && visible && fade > 0.0) {\n" +
            "        vec3 src = texture2D(colorTex, uv).rgb;\n" +
            "        vec3 pointColor = src;\n" +
            "        if (paletteMode > 0.5) {\n" +
            "          float mx = max(max(src.r, src.g), src.b);\n" +
            "          float mn = min(min(src.r, src.g), src.b);\n" +
            "          float chroma = mx - mn;\n" +
            "          float sat = mx > 0.0001 ? chroma / mx : 0.0;\n" +
            "          float hue = 0.0;\n" +
            "          if (chroma > 0.0001) {\n" +
            "            if (mx == src.r)      hue = fract((src.g - src.b) / chroma / 6.0);\n" +
            "            else if (mx == src.g) hue = ((src.b - src.r) / chroma + 2.0) / 6.0;\n" +
            "            else                  hue = ((src.r - src.g) / chroma + 4.0) / 6.0;\n" +
            "          }\n" +
            "          float dOrange = abs(fract(hue - 0.0833 + 0.5) - 0.5);\n" +
            "          float dGreen  = abs(fract(hue - 0.2650 + 0.5) - 0.5);\n" +
            "          float dBlue   = abs(fract(hue - 0.6111 + 0.5) - 0.5);\n" +
            "          float dMin = min(min(dOrange, dGreen), dBlue);\n" +
            "          vec3 mapped = lineColor;\n" +
            "          if (dMin == dGreen)       mapped = greenColor;\n" +
            "          else if (dMin == dBlue)   mapped = waterColor;\n" +
            "          else if (dMin == dOrange) mapped = lavaColor;\n" +
            "          float valueFloor = (dMin == dOrange) ? 0.70 : 0.08;\n" +
            "          pointColor = (sat >= minSaturation && mx >= valueFloor && dMin <= hueTolerance)\n" +
            "                  ? mapped : lineColor;\n" +
            "        }\n" +
            "        float edgeStart = maxDepth * clamp(depthFadeStart, 0.01, 0.99);\n" +
            "        float edge = 1.0 - smoothstep(edgeStart, maxDepth + 0.001, sz);\n" +
            "        col += pointColor * dotMask * clamp(edge, 0.0, 1.0) * fade * pointAlpha;\n" +
            "      }\n" +
            "    }\n" +
            "  }\n" +
            "  gl_FragColor = vec4(col, 0.0);\n" +
            "}";

    /** 整屏涂黑：隐藏世界方块与天空，只保留点云。 */
    private static final String MASK_FRAGMENT =
            "#version 120\n" +
            "void main() {\n" +
            "  gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);\n" +
            "}";

    // ── 着色器 ──────────────────────────────────────────────────────────────────────────

    private static final class Program {
        final int id;
        final boolean ok;
        private final Map<String, Integer> uniforms = new HashMap<>();

        Program(String name, String vertex, String fragment) {
            int program = 0;
            boolean linked = false;
            try {
                int vs = compile(name, GL20.GL_VERTEX_SHADER, vertex);
                int fs = compile(name, GL20.GL_FRAGMENT_SHADER, fragment);
                if (vs != 0 && fs != 0) {
                    program = GL20.glCreateProgram();
                    GL20.glAttachShader(program, vs);
                    GL20.glAttachShader(program, fs);
                    GL20.glLinkProgram(program);
                    linked = GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) != 0;
                    if (!linked) {
                        LogManager.getLogger("AirPlus").error("[Lidar] {} link failed: {}", name,
                                GL20.glGetProgramInfoLog(program, 2048));
                    }
                }
                if (vs != 0) GL20.glDeleteShader(vs);
                if (fs != 0) GL20.glDeleteShader(fs);
            } catch (RuntimeException e) {
                LogManager.getLogger("AirPlus").error("[Lidar] {} unavailable", name, e);
            }
            this.id = program;
            this.ok = linked;
        }

        private static int compile(String name, int type, String source) {
            int shader = GL20.glCreateShader(type);
            GL20.glShaderSource(shader, source);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
                LogManager.getLogger("AirPlus").error("[Lidar] {} compile failed: {}", name,
                        GL20.glGetShaderInfoLog(shader, 2048));
                GL20.glDeleteShader(shader);
                return 0;
            }
            return shader;
        }

        int loc(String uniform) {
            Integer cached = uniforms.get(uniform);
            if (cached == null) {
                cached = GL20.glGetUniformLocation(id, uniform);
                uniforms.put(uniform, cached);
            }
            return cached;
        }
    }

    private static Program snapshot, points, mask;
    private static boolean programsLoaded;

    private static void loadPrograms() {
        if (programsLoaded) return;
        programsLoaded = true;
        snapshot = new Program("lidar-snapshot", VERTEX, SNAPSHOT_FRAGMENT);
        points = new Program("lidar-points", VERTEX, POINTS_FRAGMENT);
        mask = new Program("lidar-mask", VERTEX, MASK_FRAGMENT);
    }

    private static boolean programsOk() {
        loadPrograms();
        return snapshot.ok && points.ok && mask.ok;
    }

    // ── GPU 资源 ────────────────────────────────────────────────────────────────────────

    /** 纹理及其外挂 framebuffer（仅拷贝用途的纹理 fbo 为 0）。 */
    private static final class Target {
        int texture, fbo, width, height;

        void delete() {
            if (fbo != 0) OpenGlHelper.glDeleteFramebuffers(fbo);
            if (texture != 0) GL11.glDeleteTextures(texture);
            fbo = texture = 0;
        }
    }

    private static final Target colorTex = new Target(), depthTex = new Target(), scanDepth = new Target();
    private static int builtWidth, builtHeight;
    private static boolean built, depthStencil, initialDepthStencil, depthFormatChecked, failed, warnedUnsupported;

    // ── 扫描状态（原版存在 7×1 persistent 纹理里，这里直接放 CPU）────────────────────────

    private static boolean hasScan, needSnapshot, lastLiveMode;
    private static long scanStartNanos;
    private static float scanCamX, scanCamY, scanCamZ;
    private static float scanFwdX, scanFwdY, scanFwdZ;
    private static float scanRightX, scanRightY, scanRightZ;
    private static float scanTanHalf;
    private static WorldClient lastWorld;

    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);
    private static final FloatBuffer PROJ = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer MODEL = BufferUtils.createFloatBuffer(16);

    private static Minecraft mc() {
        return Minecraft.getMinecraft();
    }

    /** 忘掉当前扫描（模块刚启用 / 切世界 / 分辨率变化）。 */
    public static void reset() {
        hasScan = false;
        needSnapshot = false;
        scanStartNanos = 0;
        lastWorld = null;
    }

    /** 释放全部 GL 对象；可随时在渲染线程调用。 */
    public static void release() {
        colorTex.delete();
        depthTex.delete();
        scanDepth.delete();
        built = false;
        depthFormatChecked = false;
        depthStencil = initialDepthStencil = false;
        warnedUnsupported = false;
        failed = false;
        reset();
    }

    private static boolean supported() {
        if (failed) return false;
        if (!OpenGlHelper.shadersSupported || !OpenGlHelper.isFramebufferEnabled() || mc().getFramebuffer() == null) {
            return false;
        }
        ContextCapabilities caps = GLContext.getCapabilities();
        boolean programs = programsOk();
        if (!caps.OpenGL20 || !programs) {
            if (!warnedUnsupported) {
                warnedUnsupported = true;
                LogManager.getLogger("AirPlus").warn("[Lidar] unsupported: gl20={}, programs={}", caps.OpenGL20, programs);
            }
            return false;
        }
        return true;
    }

    /** 在世界渲染完成后调用（手部/ESP 之前）。 */
    public static void apply(Config config) {
        Minecraft mc = mc();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            reset();
            return;
        }
        if (mc.gameSettings.anaglyph) return;

        Framebuffer main = mc.getFramebuffer();
        if (main == null) return;
        int width = main.framebufferTextureWidth;
        int height = main.framebufferTextureHeight;
        if (width <= 0 || height <= 0) return;
        if (!supported()) return;

        if (mc.theWorld != lastWorld) {
            lastWorld = mc.theWorld;
            hasScan = false;
            needSnapshot = false;
        }

        // ── 本帧真实相机（modelview / projection 此刻仍是世界相机矩阵）──
        readMatrix(GL11.GL_PROJECTION_MATRIX, PROJ);
        readMatrix(GL11.GL_MODELVIEW_MATRIX, MODEL);
        float a = PROJ.get(10);
        float b = PROJ.get(14);
        float near = b / (a - 1f);
        float far = b / (a + 1f);
        if (!(near > 0f) || !(far > near) || Float.isInfinite(far)) {
            near = 0.05f;
            far = mc.gameSettings.renderDistanceChunks * 16f * 2f;
        }
        float tanHalf = 1f / Math.max(PROJ.get(5), 1.0e-4f);

        // 列主序：forward = -(m02, m12, m22)，right = (m00, m10, m20)
        float fx = -MODEL.get(2), fy = -MODEL.get(6), fz = -MODEL.get(10);
        float rx = MODEL.get(0), ry = MODEL.get(4), rz = MODEL.get(8);
        float fl = (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
        if (fl < 1.0e-6f) { fx = 0f; fy = 0f; fz = 1f; fl = 1f; }
        float rl = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rl < 1.0e-6f) { rx = -1f; ry = 0f; rz = 0f; rl = 1f; }
        fx /= fl; fy /= fl; fz /= fl;
        rx /= rl; ry /= rl; rz /= rl;

        float camX = (float) mc.getRenderManager().renderPosX;
        float camY = (float) mc.getRenderManager().renderPosY;
        float camZ = (float) mc.getRenderManager().renderPosZ;

        if (!built || width != builtWidth || height != builtHeight) {
            // 快照纹理会被重建，旧扫描作废
            hasScan = false;
            needSnapshot = false;
        }

        boolean live = config.mode == 1;
        if (live != lastLiveMode) {
            // 模式切换后旧的扫描快照作废
            lastLiveMode = live;
            hasScan = false;
            needSnapshot = false;
        }

        float progress = 1f;
        float fade = 1f;
        if (!live) {
            long now = System.nanoTime();
            float cycle = Math.max(config.cycle, 1f);
            float sweep = Math.max(config.sweep, 0.1f);
            float elapsed = hasScan ? (now - scanStartNanos) / 1.0e9f : Float.MAX_VALUE;
            if (!hasScan || elapsed >= cycle) {
                scanCamX = camX; scanCamY = camY; scanCamZ = camZ;
                scanFwdX = fx; scanFwdY = fy; scanFwdZ = fz;
                scanRightX = rx; scanRightY = ry; scanRightZ = rz;
                scanTanHalf = tanHalf;
                scanStartNanos = now;
                elapsed = 0f;
                hasScan = true;
                needSnapshot = true;
            }

            float fadeStart = Math.min(Math.max(config.fadeStart * cycle, sweep), Math.max(cycle - 0.001f, sweep));
            float fadeEnd = Math.min(cycle, fadeStart + Math.max(config.fadeDuration, 0.001f));
            progress = Math.min(elapsed / sweep, 1f);
            fade = 1f - smoothstep(fadeStart, fadeEnd, elapsed);
        }

        try {
            render(main, width, height, config, near, far, tanHalf,
                    camX, camY, camZ, fx, fy, fz, rx, ry, rz, progress, fade);
        } catch (RuntimeException e) {
            LogManager.getLogger("AirPlus").error("[Lidar] disabled after an error", e);
            release();
            // release() 会把 failed 复位（便于手动重开），异常路径必须重新置位，避免每帧刷错误
            failed = true;
        }
    }

    private static void readMatrix(int which, FloatBuffer buffer) {
        buffer.clear();
        GL11.glGetFloat(which, buffer);
        buffer.rewind();
    }

    private static void render(Framebuffer main, int width, int height, Config c,
                               float near, float far, float tanHalf,
                               float camX, float camY, float camZ,
                               float fx, float fy, float fz, float rx, float ry, float rz,
                               float progress, float fade) {
        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousFramebuffer = GL11.glGetInteger(GL_FRAMEBUFFER_BINDING);
        int previousUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int previousTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        int previousTex1 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        int previousTex2 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            ensureBuilt(main, width, height);

            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDepthMask(false);
            GL11.glColorMask(true, true, true, true);
            GL11.glEnable(GL11.GL_TEXTURE_2D);

            // 1. 拷出主帧缓冲的颜色与深度（此刻尚未渲染手部）。
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, main.framebufferObject);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTex.texture);
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
            if (!copyDepth(width, height)) {
                // 深度格式探测帧：如果这帧本该开始扫描，作废这一轮，下一帧位姿与深度一起重新抓
                if (needSnapshot) {
                    hasScan = false;
                }
                return;
            }

            // 2. 只渲染点：把主帧缓冲（含天空）整屏涂黑；colorTex 的原图颜色仍用于取点色。
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, main.framebufferObject);
            GL11.glViewport(0, 0, width, height);
            GL20.glUseProgram(mask.id);
            quad();

            // 3. 扫描首帧：快照「沿扫描相机 forward 轴」的视距。
            if (needSnapshot) {
                OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, scanDepth.fbo);
                GL11.glViewport(0, 0, width, height);
                GL20.glUseProgram(snapshot.id);
                GL20.glUniform1i(snapshot.loc("depthTex"), 0);
                GL20.glUniform2f(snapshot.loc("nearFar"), near, far);
                GL20.glUniform1f(snapshot.loc("maxDepth"), c.maxDepth);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex.texture);
                quad();
                needSnapshot = false;
            }

            // 4. 点云：加色混合直接画回主帧缓冲。
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, main.framebufferObject);
            GL11.glViewport(0, 0, width, height);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE);
            GL20.glUseProgram(points.id);
            GL20.glUniform1i(points.loc("colorTex"), 0);
            GL20.glUniform1i(points.loc("depthTex"), 1);
            GL20.glUniform1i(points.loc("scanDepthTex"), 2);
            GL20.glUniform2f(points.loc("screenSize"), width, height);
            GL20.glUniform2f(points.loc("nearFar"), near, far);
            GL20.glUniform1f(points.loc("tanHalf"), tanHalf);
            GL20.glUniform1f(points.loc("aspect"), width / (float) height);
            GL20.glUniform3f(points.loc("camPos"), camX, camY, camZ);
            GL20.glUniform3f(points.loc("camFwd"), fx, fy, fz);
            GL20.glUniform3f(points.loc("camRight"), rx, ry, rz);
            GL20.glUniform3f(points.loc("scanPos"), scanCamX, scanCamY, scanCamZ);
            GL20.glUniform3f(points.loc("scanFwd"), scanFwdX, scanFwdY, scanFwdZ);
            GL20.glUniform3f(points.loc("scanRight"), scanRightX, scanRightY, scanRightZ);
            GL20.glUniform3f(points.loc("scanUp"),
                    scanRightY * scanFwdZ - scanRightZ * scanFwdY,
                    scanRightZ * scanFwdX - scanRightX * scanFwdZ,
                    scanRightX * scanFwdY - scanRightY * scanFwdX);
            GL20.glUniform1f(points.loc("scanTanHalf"), scanTanHalf);
            GL20.glUniform1f(points.loc("maxDepth"), c.maxDepth);
            GL20.glUniform1f(points.loc("cellSize"), c.cellSize);
            GL20.glUniform1f(points.loc("pointRadius"), c.pointRadius);
            GL20.glUniform1f(points.loc("progress"), progress);
            GL20.glUniform1f(points.loc("fade"), fade);
            GL20.glUniform1f(points.loc("lineStrength"), c.lineStrength);
            GL20.glUniform1f(points.loc("lineActive"), progress < 1f ? 1f : 0f);
            GL20.glUniform1f(points.loc("depthFadeStart"), c.depthFadeStart);
            GL20.glUniform1f(points.loc("occlusionTolerance"), c.occlusionTolerance);
            GL20.glUniform1f(points.loc("pointAlpha"), c.pointAlpha);
            GL20.glUniform1f(points.loc("cameraMode"), c.mode == 1 ? 1f : 0f);
            GL20.glUniform1f(points.loc("paletteMode"), c.palette ? 1f : 0f);
            GL20.glUniform1f(points.loc("hueTolerance"), c.hueTolerance);
            GL20.glUniform1f(points.loc("minSaturation"), c.minSaturation);
            uniformColor(points.loc("lineColor"), c.lineColor);
            uniformColor(points.loc("lavaColor"), c.lavaColor);
            uniformColor(points.loc("waterColor"), c.waterColor);
            uniformColor(points.loc("greenColor"), c.greenColor);
            bindUnit(0, colorTex.texture);
            bindUnit(1, depthTex.texture);
            bindUnit(2, scanDepth.texture);
            quad();
        } finally {
            GL20.glUseProgram(previousProgram);
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, previousFramebuffer);
            GL11.glPopAttrib();
            GL11.glViewport(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
            // 裸 GL 绑定不经过 GlStateManager 的守卫缓存，必须两步法把缓存拉回一致，
            // 否则后续字形/图标贴图会被静默跳过绑定、采样到深度/快照纹理（整屏方块）。
            resyncTextureCache(0, previousTex0);
            resyncTextureCache(1, previousTex1);
            resyncTextureCache(2, previousTex2);
            GL13.glActiveTexture(previousUnit);
        }
    }

    private static void uniformColor(int location, int color) {
        GL20.glUniform3f(location,
                ((color >> 16) & 0xFF) / 255f,
                ((color >> 8) & 0xFF) / 255f,
                (color & 0xFF) / 255f);
    }

    private static void resyncTextureCache(int unit, int texture) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GlStateManager.bindTexture(0);
        GlStateManager.bindTexture(texture);
    }

    private static void bindUnit(int unit, int texture) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
    }

    private static void quad() {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0); GL11.glVertex2f(-1, -1);
        GL11.glTexCoord2f(1, 0); GL11.glVertex2f(1, -1);
        GL11.glTexCoord2f(1, 1); GL11.glVertex2f(1, 1);
        GL11.glTexCoord2f(0, 1); GL11.glVertex2f(-1, 1);
        GL11.glEnd();
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) return x >= edge1 ? 1f : 0f;
        float t = Math.min(Math.max((x - edge0) / (edge1 - edge0), 0f), 1f);
        return t * t * (3f - 2f * t);
    }

    // ── FBO ────────────────────────────────────────────────────────────────────────────

    private static void ensureBuilt(Framebuffer main, int width, int height) {
        if (built && width == builtWidth && height == builtHeight) return;

        colorTex.delete();
        depthTex.delete();
        scanDepth.delete();

        int previousFramebuffer = GL11.glGetInteger(GL_FRAMEBUFFER_BINDING);
        allocate(colorTex, width, height, GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, GL11.GL_LINEAR, false);
        if (!depthFormatChecked) {
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, main.framebufferObject);
            depthStencil = GL11.glGetInteger(GL11.GL_STENCIL_BITS) > 0;
            initialDepthStencil = depthStencil;
        }
        allocateDepth(width, height);
        // 快照必须 NEAREST：16bit 编码不能插值
        allocate(scanDepth, width, height, GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, GL11.GL_NEAREST, true);
        OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, previousFramebuffer);

        builtWidth = width;
        builtHeight = height;
        built = true;
    }

    private static void allocateDepth(int width, int height) {
        depthTex.delete();
        if (depthStencil) {
            allocate(depthTex, width, height, GL30.GL_DEPTH24_STENCIL8, GL30.GL_DEPTH_STENCIL,
                    GL30.GL_UNSIGNED_INT_24_8, GL11.GL_NEAREST, false);
        } else {
            allocate(depthTex, width, height, GL14.GL_DEPTH_COMPONENT24, GL11.GL_DEPTH_COMPONENT,
                    GL11.GL_UNSIGNED_INT, GL11.GL_NEAREST, false);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex.texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_DEPTH_TEXTURE_MODE, GL11.GL_LUMINANCE);
    }

    /** 把主深度缓冲拷进 {@link #depthTex}；第一个格式被拒时换另一种再试。 */
    private static boolean copyDepth(int width, int height) {
        if (!depthFormatChecked) drainErrors();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex.texture);
        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
        if (depthFormatChecked) return true;
        int error = GL11.glGetError();
        if (error == GL11.GL_NO_ERROR) {
            depthFormatChecked = true;
            return true;
        }
        if (depthStencil == initialDepthStencil) {
            LogManager.getLogger("AirPlus").warn("[Lidar] depth copy refused (GL error {}), trying the other depth format", error);
            depthStencil = !depthStencil;
            allocateDepth(width, height);
            return false;
        }
        throw new IllegalStateException("cannot copy the depth buffer (GL error " + error + ")");
    }

    private static void drainErrors() {
        for (int i = 0; i < 32 && GL11.glGetError() != GL11.GL_NO_ERROR; i++) { }
    }

    private static void allocate(Target target, int width, int height, int internal, int format, int type,
                                 int filter, boolean withFbo) {
        target.width = Math.max(1, width);
        target.height = Math.max(1, height);
        target.texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, target.texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internal, target.width, target.height, 0, format, type,
                (ByteBuffer) null);
        if (withFbo) {
            target.fbo = OpenGlHelper.glGenFramebuffers();
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, target.fbo);
            OpenGlHelper.glFramebufferTexture2D(OpenGlHelper.GL_FRAMEBUFFER, OpenGlHelper.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, target.texture, 0);
            int status = OpenGlHelper.glCheckFramebufferStatus(OpenGlHelper.GL_FRAMEBUFFER);
            if (status != OpenGlHelper.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("lidar framebuffer incomplete: " + status);
            }
        }
    }
}
