/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.render.wallpaper

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.jna.Pointer
import net.airplus.file.configs.models.ClientConfiguration
import org.apache.logging.log4j.LogManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.IntBuffer

/**
 * Wallpaper Engine 桌面壁纸同步背景。
 *
 * 实现方式（窗口捕获方案）：
 * 1. 读取 WE 的 config.json 得到当前桌面壁纸（FollowDesktop 模式），或使用用户指定的壁纸；
 * 2. 通过 WE 命令行 `-control openWallpaper ... -playInWindow` 让 WE 把同一张壁纸渲染到独立窗口；
 * 3. 窗口创建后立即移出屏幕（不进任务栏），抓帧线程用 PrintWindow(PW_RENDERFULLCONTENT) 以约 30fps 取帧；
 * 4. 渲染线程通过 [withLatestFrame] 拿到最新帧并上传 GL 纹理。
 *
 * 生命周期：主菜单绘制时由 [markDrawn] 驱动；超过 [IDLE_STOP_MS] 没有绘制（进入游戏等）自动关闭 WE 窗口并退出抓帧线程，
 * 回到菜单后重新拉起；客户端关闭时 [shutdown] 关闭窗口。
 */
object WallpaperEngine {

    private val LOGGER = LogManager.getLogger("AirPlus")

    enum class Mode { FollowDesktop, Specific }

    /** 抓帧质量档位：maxWidth 为抓取分辨率的宽度上限（高度按显示比例换算）。 */
    enum class Quality(val label: String, val maxWidth: Int) {
        LOW("Low", 640),
        MEDIUM("Medium", 960),
        HIGH("High", 1280),
        ULTRA("Ultra", 1920);

        companion object {
            val NAMES: Array<String> = entries.map { it.label }.toTypedArray()

            fun fromName(name: String?): Quality =
                entries.firstOrNull { it.label.equals(name, true) } ?: HIGH
        }
    }

    data class WallpaperEntry(
        val id: String,
        val title: String,
        val type: String,
        val projectFile: File,
        val previewFile: File?
    )

    private const val WINDOW_TITLE = "AirPlusWallpaper"
    private const val WINDOW_CLASS = "WPEOverlappedWallpaper"
    private const val WE_TRAY_CLASS = "WPETrayWindow"
    private const val STEAM_APP_ID = "431960"
    // 场景类壁纸由 WE 按该分辨率实时渲染，抓帧/回读/上传开销与像素数成正比；
    // 具体宽度上限由用户在设置界面选择的 [Quality] 决定（默认 High = 1280）
    private const val MIN_CAPTURE_WIDTH = 320
    private const val IDLE_STOP_MS = 2500L
    private const val LAUNCH_TIMEOUT_MS = 8000L
    private const val DESKTOP_POLL_MS = 500L
    private const val BLACK_RETRY_FRAMES = 90
    // 120fps 目标：单帧采集（PrintWindow 回读）必须小于 8.3ms，否则会错过一个刷新周期掉到 60fps
    private const val CAPTURE_INTERVAL_MS = 8L
    private const val WALLPAPER_SCAN_TTL_MS = 15_000L
    private const val SIZE_RESTART_DEBOUNCE_MS = 350L

    private val stateLock = Any()
    private val frameLock = Any()

    @Volatile
    private var mode: Mode? = null

    @Volatile
    private var specificFile: File? = null

    @Volatile
    private var lastDrawMs = 0L

    @Volatile
    private var desiredWidth = 0

    @Volatile
    private var desiredHeight = 0

    @Volatile
    private var restartRequested = false

    @Volatile
    private var running = false

    // 渲染线程写入、抓帧线程读取的鼠标状态：归一化坐标（0..1，左上原点）+ 按键位（bit0 左键，bit1 右键）
    @Volatile
    private var pointerX = 0.5f

    @Volatile
    private var pointerY = 0.5f

    @Volatile
    private var pointerButtons = 0

    private var captureThread: Thread? = null
    private var shutdownHookRegistered = false

    // 渲染线程共享的最新帧（BGRA 32bpp，直接指向 DIB section 原生内存）
    private var readyBytes: ByteBuffer? = null
    private var readyInts: IntBuffer? = null
    private var readyWidth = 0
    private var readyHeight = 0
    private var readySeq = 0L

    // 壁纸列表 / 桌面预览的后台扫描缓存（避免在渲染线程同步扫盘、解析 JSON 造成卡顿）
    @Volatile
    private var cachedWallpapers: List<WallpaperEntry>? = null
    @Volatile
    private var wallpaperScanAt = 0L
    @Volatile
    private var wallpaperScanRunning = false
    @Volatile
    private var wallpaperListVersion = 0

    @Volatile
    private var cachedDesktopPreview: File? = null
    @Volatile
    private var desktopInfoRefreshAt = 0L
    @Volatile
    private var desktopInfoRunning = false

    private var cachedExe: File? = null
    private var exeResolved = false
    private var cachedLibraries: List<File>? = null
    private var cachedDesktopPath: String? = null

    // ===== 安装与壁纸发现 =====

    fun findWallpaperEngine(): File? {
        if (exeResolved) return cachedExe
        exeResolved = true
        val candidates = ArrayList<File>()
        for (library in steamLibraries()) {
            val dir = File(library, "steamapps${File.separator}common${File.separator}wallpaper_engine")
            candidates += File(dir, "wallpaper64.exe")
            candidates += File(dir, "wallpaper32.exe")
        }
        cachedExe = candidates.firstOrNull { it.name == "wallpaper64.exe" && it.isFile }
            ?: candidates.firstOrNull { it.isFile }
        return cachedExe
    }

    /** 是否已安装 Wallpaper Engine（不要求正在运行）。 */
    fun isInstalled(): Boolean = findWallpaperEngine() != null

    /** 壁纸列表版本号：后台扫描完成后递增，界面据此刷新列表（不会阻塞渲染线程）。 */
    fun wallpaperListVersion(): Int = wallpaperListVersion

    /**
     * 返回缓存的已安装 WE 工坊壁纸列表，并在后台异步刷新扫描结果。
     * 首次调用立即返回空列表（不阻塞界面），扫描完成后 [wallpaperListVersion] 递增。
     */
    fun listWallpapers(): List<WallpaperEntry> {
        refreshWallpapersAsync()
        return cachedWallpapers ?: emptyList()
    }

    private fun refreshWallpapersAsync() {
        val now = System.currentTimeMillis()
        synchronized(stateLock) {
            if (wallpaperScanRunning) return
            if (cachedWallpapers != null && now - wallpaperScanAt < WALLPAPER_SCAN_TTL_MS) return
            wallpaperScanRunning = true
        }
        val thread = Thread({
            try {
                val scanned = scanWallpapers()
                cachedWallpapers = scanned
                wallpaperListVersion++
            } catch (_: Throwable) {
                if (cachedWallpapers == null) cachedWallpapers = emptyList()
            } finally {
                wallpaperScanAt = System.currentTimeMillis()
                synchronized(stateLock) { wallpaperScanRunning = false }
            }
        }, "wallpaper-engine-scan")
        thread.isDaemon = true
        thread.start()
    }

    /** 扫描所有 Steam 库中已安装的 WE 工坊壁纸（阻塞 IO，只在后台线程调用）。 */
    private fun scanWallpapers(): List<WallpaperEntry> {
        val result = LinkedHashMap<String, WallpaperEntry>()
        for (library in steamLibraries()) {
            val content = File(library, "steamapps${File.separator}workshop${File.separator}content${File.separator}$STEAM_APP_ID")
            val dirs = content.listFiles { file -> file.isDirectory } ?: continue
            for (dir in dirs) {
                val project = File(dir, "project.json")
                if (!project.isFile) continue
                try {
                    val json = JsonParser().parse(project.readText(Charsets.UTF_8)).asJsonObject
                    val title = json.get("title")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() } ?: dir.name
                    val type = json.get("type")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase() ?: "unknown"
                    val previewName = json.get("preview")?.takeIf { it.isJsonPrimitive }?.asString
                    val preview = sequenceOf(previewName, "preview.jpg", "preview.gif", "preview.png")
                        .filterNotNull()
                        .map { File(dir, it) }
                        .firstOrNull { it.isFile }
                    result[dir.name] = WallpaperEntry(dir.name, title, type, project, preview)
                } catch (_: Throwable) {
                    // 跳过损坏的 project.json
                }
            }
        }
        return result.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    /** 当前桌面壁纸文件（读取 WE config.json 的 selectedwallpapers）。 */
    fun currentDesktopWallpaper(): File? {
        val cfg = configFile()
        if (cfg == null || !cfg.isFile) {
            return cachedDesktopPath?.let(::File)?.takeIf { it.isFile }
        }
        try {
            val root = JsonParser().parse(cfg.readText(Charsets.UTF_8)).asJsonObject
            for (userKey in orderedUserKeys(root)) {
                val general = root.get(userKey)?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("general")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val selected = general.get("wallpaperconfig")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("selectedwallpapers")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                for ((_, monitor) in selected.entrySet()) {
                    val raw = monitor.takeIf { it.isJsonObject }?.asJsonObject
                        ?.get("file")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                    val path = raw.replace('/', File.separatorChar)
                    val file = resolveWallpaperFile(File(path))
                    if (file != null) {
                        cachedDesktopPath = file.absolutePath
                        return file
                    }
                }
            }
        } catch (_: Throwable) {
            // config.json 正被 WE 写入，回退到上次成功解析的路径
        }
        return cachedDesktopPath?.let(::File)?.takeIf { it.isFile }
    }

    /**
     * 当前桌面壁纸的预览图（WE 配置中的桌面对应壁纸目录下的 preview.*）；没有返回 null。
     * 返回缓存值并在后台异步刷新（读取 WE config.json 不占用渲染线程）。
     */
    fun desktopPreviewFile(): File? {
        refreshDesktopInfoAsync()
        return cachedDesktopPreview
    }

    private fun refreshDesktopInfoAsync() {
        val now = System.currentTimeMillis()
        synchronized(stateLock) {
            if (desktopInfoRunning) return
            if (now - desktopInfoRefreshAt < 1000L) return
            desktopInfoRunning = true
            desktopInfoRefreshAt = now
        }
        val thread = Thread({
            try {
                cachedDesktopPreview = computeDesktopPreviewFile()
            } catch (_: Throwable) {
            } finally {
                synchronized(stateLock) { desktopInfoRunning = false }
            }
        }, "wallpaper-engine-desktop")
        thread.isDaemon = true
        thread.start()
    }

    private fun computeDesktopPreviewFile(): File? {
        val desktop = currentDesktopWallpaper() ?: return null
        val dir = if (desktop.isDirectory) desktop else desktop.absoluteFile.parentFile ?: return null
        val projectFile = if (desktop.isDirectory) File(dir, "project.json") else desktop
        val previewName = try {
            if (projectFile.isFile) {
                JsonParser().parse(projectFile.readText(Charsets.UTF_8)).asJsonObject
                    .get("preview")?.takeIf { it.isJsonPrimitive }?.asString
            } else null
        } catch (_: Throwable) {
            null
        }
        return sequenceOf(previewName, "preview.jpg", "preview.gif", "preview.png")
            .filterNotNull()
            .map { File(dir, it) }
            .firstOrNull { it.isFile }
    }

    /** 把 WE 配置里的路径统一成可用的 project.json（配置里可能存的是壁纸目录）。 */
    private fun resolveWallpaperFile(file: File?): File? {
        if (file == null) return null
        if (file.isDirectory) {
            val project = File(file, "project.json")
            if (project.isFile) return project
        }
        return file.takeIf { it.isFile }
    }

    /** 渲染线程调用：把屏幕归一化坐标与鼠标按键状态传给抓帧线程（转发到离屏 WE 窗口）。 */
    fun updatePointer(normalizedX: Float, normalizedY: Float, left: Boolean, right: Boolean) {
        pointerX = normalizedX.coerceIn(0f, 1f)
        pointerY = normalizedY.coerceIn(0f, 1f)
        pointerButtons = (if (left) 1 else 0) or (if (right) 2 else 0)
    }

    private fun configFile(): File? = findWallpaperEngine()?.parentFile?.let { File(it, "config.json") }

    private fun orderedUserKeys(root: JsonObject): List<String> {
        val keys = ArrayList<String>()
        val userName = System.getProperty("user.name")
        if (!userName.isNullOrBlank() && root.has(userName)) keys += userName
        for (entry in root.entrySet()) {
            if (entry.key !in keys) keys += entry.key
        }
        return keys
    }

    private fun steamLibraries(): List<File> {
        cachedLibraries?.let { return it }
        val libraries = LinkedHashSet<File>()
        val steamPath = Win32.registryGetString("Software\\Valve\\Steam", "SteamPath")
        if (!steamPath.isNullOrBlank()) {
            val steamRoot = File(steamPath)
            if (steamRoot.isDirectory) {
                libraries += steamRoot
                val vdf = File(steamRoot, "steamapps${File.separator}libraryfolders.vdf")
                if (vdf.isFile) {
                    try {
                        val text = vdf.readText(Charsets.UTF_8)
                        Regex("\"path\"\\s+\"([^\"]+)\"").findAll(text).forEach { match ->
                            val path = match.groupValues[1].replace("\\\\", "\\")
                            File(path).takeIf { it.isDirectory }?.let { libraries += it }
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        for (fallback in listOf(
            "C:\\Program Files (x86)\\Steam", "C:\\Program Files\\Steam",
            "D:\\Steam", "D:\\STEAM", "E:\\Steam", "E:\\STEAM", "F:\\Steam"
        )) {
            val dir = File(fallback)
            if (dir.isDirectory) libraries += dir
        }
        val list = libraries.toList()
        if (list.isNotEmpty()) cachedLibraries = list
        return list
    }

    // ===== 对外生命周期 =====

    /** 设置背景模式；实际抓帧由随后的 [markDrawn] 启动（确保已拿到正确的窗口尺寸）。 */
    fun start(mode: Mode, specificFile: File? = null) {
        synchronized(stateLock) {
            this.mode = mode
            this.specificFile = specificFile
            this.lastDrawMs = System.currentTimeMillis()
            this.restartRequested = true
        }
    }

    /** 渲染线程每帧调用：刷新活跃时间、按主窗口尺寸调整抓帧分辨率、必要时拉起抓帧线程。 */
    fun markDrawn(displayWidth: Int, displayHeight: Int) {
        lastDrawMs = System.currentTimeMillis()
        if (mode == null) return
        val target = computeCaptureSize(displayWidth, displayHeight)
        if (target.first != desiredWidth || target.second != desiredHeight) {
            // 只更新期望尺寸，抓帧线程检测到尺寸变化后做防抖重启（拖拽窗口时不反复杀开 WE 窗口）
            desiredWidth = target.first
            desiredHeight = target.second
        }
        ensureThread()
    }

    /** 渲染线程调用：拿到当前最新帧（持锁回调，回调内应只做纹理上传/拷贝，勿做耗时操作）。 */
    fun withLatestFrame(block: (pixels: ByteBuffer, width: Int, height: Int, seq: Long) -> Unit) {
        synchronized(frameLock) {
            val pixels = readyBytes ?: return
            if (readyWidth <= 0 || readyHeight <= 0) return
            block(pixels, readyWidth, readyHeight, readySeq)
        }
    }

    /** 停止抓帧并关闭 WE 壁纸窗口（切换背景/客户端关闭时调用）。 */
    fun stop() {
        synchronized(stateLock) {
            mode = null
            running = false
        }
        val thread = synchronized(stateLock) { captureThread }
        thread?.interrupt()
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(500)
            } catch (_: InterruptedException) {
            }
        }
        runControl("closeWallpaper", "-location", WINDOW_TITLE)
        synchronized(stateLock) {
            if (captureThread === thread) captureThread = null
        }
        synchronized(frameLock) {
            readyBytes = null
            readyInts = null
            readyWidth = 0
            readyHeight = 0
            readySeq++
        }
    }

    /** 客户端退出时调用（stopClient + JVM 关闭钩子）。 */
    fun shutdown() {
        synchronized(stateLock) {
            mode = null
            running = false
        }
        val thread = captureThread
        thread?.interrupt()
        runControl("closeWallpaper", "-location", WINDOW_TITLE)
    }

    fun currentQuality(): Quality = Quality.fromName(ClientConfiguration.wallpaperEngineQuality)

    private fun computeCaptureSize(displayWidth: Int, displayHeight: Int): Pair<Int, Int> {
        val maxWidth = currentQuality().maxWidth
        if (displayWidth <= 0 || displayHeight <= 0) return maxWidth to (maxWidth * 9 / 16)
        val w = displayWidth.coerceIn(MIN_CAPTURE_WIDTH, maxWidth)
        val rawH = (w.toLong() * displayHeight / displayWidth).toInt().coerceAtLeast(240)
        return (w / 2 * 2) to (rawH / 2 * 2)
    }

    private fun ensureThread() {
        if (mode == null) return
        synchronized(stateLock) {
            if (running && captureThread?.isAlive == true) return
            if (!shutdownHookRegistered) {
                shutdownHookRegistered = true
                try {
                    Runtime.getRuntime().addShutdownHook(Thread({ shutdown() }, "wallpaper-engine-shutdown"))
                } catch (_: Throwable) {
                }
            }
            running = true
            val thread = Thread({ captureLoop() }, "wallpaper-engine-capture")
            thread.isDaemon = true
            captureThread = thread
            thread.start()
        }
    }

    // ===== WE 命令行 =====

    private fun runControl(vararg args: String) {
        val exe = findWallpaperEngine() ?: return
        try {
            val command = ArrayList<String>(args.size + 2)
            command += exe.absolutePath
            command += "-control"
            command += args
            val builder = ProcessBuilder(command)
            builder.redirectErrorStream(true)
            try {
                val nullDevice = if (System.getProperty("os.name").lowercase().contains("win")) "NUL" else "/dev/null"
                builder.redirectOutput(File(nullDevice))
            } catch (_: Throwable) {
            }
            val process = builder.start()
            try {
                process.outputStream.close()
            } catch (_: Throwable) {
            }
        } catch (t: Throwable) {
            LOGGER.warn("[WallpaperEngine] control command failed: ${args.joinToString(" ")}", t)
        }
    }

    private fun isWallpaperEngineRunning(): Boolean =
        Win32.findWindowByClass(WE_TRAY_CLASS) != null || Win32.findWindowByClass(WINDOW_CLASS) != null

    private fun launchWallpaper(file: File, width: Int, height: Int) {
        runControl(
            "openWallpaper",
            "-file", file.absolutePath,
            "-playInWindow", WINDOW_TITLE,
            "-width", width.toString(),
            "-height", height.toString(),
            "-borderless"
        )
    }

    /** 关闭壁纸窗口并等待其真正消失，避免紧接着重开时找到旧窗口。 */
    private fun closeWindowBlocking(timeoutMs: Long = 1500L) {
        runControl("closeWallpaper", "-location", WINDOW_TITLE)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (Win32.findWindowByTitle(WINDOW_TITLE, WINDOW_CLASS) == null) return
            Thread.sleep(20)
        }
    }

    /** 把桌面上该壁纸的用户自定义属性应用到窗口副本（不覆盖音量，主菜单显示时需要保留壁纸声音）。 */
    private fun applyWindowProperties(wallpaperFile: File) {
        try {
            val properties = userPropertiesFor(wallpaperFile) ?: return
            if (properties.entrySet().isEmpty()) return
            runControl(
                "applyProperties",
                "-properties", "RAW~(${properties})~END",
                "-location", WINDOW_TITLE
            )
        } catch (_: Throwable) {
        }
    }

    private fun userPropertiesFor(wallpaperFile: File): JsonObject? {
        val cfg = configFile()?.takeIf { it.isFile } ?: return null
        return try {
            val root = JsonParser().parse(cfg.readText(Charsets.UTF_8)).asJsonObject
            val targetDir = wallpaperFile.absoluteFile.parentFile
            val targetPath = wallpaperFile.absolutePath.replace('/', '\\')
            for (userKey in orderedUserKeys(root)) {
                val general = root.get(userKey)?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("general")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val wprops = general.get("wproperties")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                for ((key, value) in wprops.entrySet()) {
                    val keyFile = File(key.replace('/', '\\'))
                    val samePath = keyFile.absolutePath.equals(targetPath, ignoreCase = true)
                    val sameDir = targetDir != null &&
                        keyFile.absoluteFile.parentFile?.absolutePath.equals(targetDir.absolutePath, ignoreCase = true)
                    if (!samePath && !sameDir) continue
                    val perMonitor = value.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val monitor = perMonitor.get("Monitor0")?.takeIf { it.isJsonObject }?.asJsonObject
                        ?: perMonitor.entrySet().firstOrNull()?.value?.takeIf { it.isJsonObject }?.asJsonObject
                        ?: continue
                    val copy = JsonObject()
                    for ((k, v) in monitor.entrySet()) copy.add(k, v)
                    return copy
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    // ===== 抓帧线程 =====

    private fun captureLoop() {
        val capturer = WindowCapturer()
        val wgc = WgcCapturer()
        var useWgc = false
        var wgcRectWidth = 0
        var wgcRectHeight = 0
        var hwnd: Pointer? = null
        var activeKey: String? = null
        var launchStartMs = 0L
        var lastDesktopCheck = 0L
        var desktopFile: File? = null
        var rejectedFrames = 0
        var propertiesApplied = false
        var windowFoundAt = 0L
        var hasContent = false
        var lastPointerX = -1
        var lastPointerY = -1
        var lastButtons = 0
        var flashStreak = 0
        var uniformStreak = 0
        var darkStreak = 0
        var parked = false
        var lastWindowX = Int.MIN_VALUE
        var lastWindowY = Int.MIN_VALUE
        var pendingSizeKey: String? = null
        var pendingSizeSince = 0L

        fun resetWindow(closeBlocking: Boolean) {
            val hadWindow = hwnd != null || activeKey != null
            hwnd = null
            activeKey = null
            launchStartMs = 0L
            rejectedFrames = 0
            propertiesApplied = false
            windowFoundAt = 0L
            hasContent = false
            lastPointerX = -1
            lastPointerY = -1
            lastButtons = 0
            flashStreak = 0
            uniformStreak = 0
            darkStreak = 0
            parked = false
            lastWindowX = Int.MIN_VALUE
            lastWindowY = Int.MIN_VALUE
            pendingSizeKey = null
            pendingSizeSince = 0L
            // 释放 DIB 前先撤销渲染线程持有的引用，避免读取已释放的原生内存
            synchronized(frameLock) {
                readyBytes = null
                readyInts = null
                readyWidth = 0
                readyHeight = 0
                readySeq++
            }
            capturer.release()
            useWgc = false
            wgc.close()
            if (hadWindow) {
                if (closeBlocking) closeWindowBlocking() else runControl("closeWallpaper", "-location", WINDOW_TITLE)
            }
        }

        try {
            while (running) {
                // 帧间隔从本轮起点计时：DwmFlush 的等待时间也算在 33ms 内，
                // 否则每帧 = dwmFlush(≤16ms) + capture + 33ms，实际掉到 20fps 且节奏不稳
                val loopStart = System.currentTimeMillis()
                val now = loopStart
                val currentMode = mode
                if (currentMode == null) break
                if (now - lastDrawMs > IDLE_STOP_MS) break

                // 目标壁纸：跟随桌面时高频检查 config.json，桌面切换壁纸后尽快重启窗口
                val target: File? = if (currentMode == Mode.FollowDesktop) {
                    if (now - lastDesktopCheck >= DESKTOP_POLL_MS || desktopFile == null) {
                        lastDesktopCheck = now
                        desktopFile = currentDesktopWallpaper()
                    }
                    desktopFile
                } else {
                    resolveWallpaperFile(specificFile)
                }

                if (target == null || !target.isFile) {
                    resetWindow(closeBlocking = false)
                    Thread.sleep(500)
                    continue
                }

                val w = if (desiredWidth > 0) desiredWidth else 512
                val h = if (desiredHeight > 0) desiredHeight else 288
                val key = "${target.absolutePath}|${w}x$h"
                if (restartRequested) {
                    restartRequested = false
                    pendingSizeKey = null
                    if (hwnd != null || activeKey != null) {
                        resetWindow(closeBlocking = true)
                    }
                } else if (activeKey != null && activeKey != key) {
                    // 尺寸/目标变化做防抖：拖拽窗口时避免反复杀开 WE 窗口造成卡顿
                    if (pendingSizeKey != key) {
                        pendingSizeKey = key
                        pendingSizeSince = now
                    } else if (now - pendingSizeSince >= SIZE_RESTART_DEBOUNCE_MS) {
                        pendingSizeKey = null
                        resetWindow(closeBlocking = true)
                    }
                } else {
                    pendingSizeKey = null
                }

                if (hwnd == null) {
                    val found = Win32.findWindowByTitle(WINDOW_TITLE, WINDOW_CLASS)
                    if (found != null) {
                        hwnd = found
                        activeKey = key
                        launchStartMs = 0L
                        rejectedFrames = 0
                        windowFoundAt = System.currentTimeMillis()
                        hasContent = false
                        flashStreak = 0
                        uniformStreak = 0
                        darkStreak = 0
                        if (!propertiesApplied) {
                            propertiesApplied = true
                            applyWindowProperties(target)
                        }
                        // 优先用 WGC（遮挡/离屏时依然稳定），失败则退回 PrintWindow。
                        // WGC 的 CreateForWindow 要求窗口此刻在屏幕上（遮挡可以、完全离屏会 E_INVALIDARG），
                        // 所以先把 WE 窗口垫到 MC 窗口后面（被遮挡、不闪现）再创建捕获项。
                        // 注意：创建捕获项前绝不能调用 moveOffscreen/hideTaskbarButton——DeleteTab 会让
                        // CreateForWindow 永久返回 E_INVALIDARG，导致一直退回 PrintWindow（元素闪烁/不刷新）。
                        val host = Win32.findOwnVisibleWindow()
                        val hostClient = if (host != null) Win32.getClientScreenRect(host) else null
                        if (hostClient != null) {
                            Win32.placeBehind(found, hostClient.left, hostClient.top)
                            useWgc = wgc.open(found)
                        } else {
                            useWgc = false
                        }
                        if (useWgc) {
                            val foundRect = Win32.getWindowRect(found)
                            wgcRectWidth = foundRect?.width ?: 0
                            wgcRectHeight = foundRect?.height ?: 0
                            // 任务栏按钮在捕获项创建成功后再移除
                            Win32.hideTaskbarButton(found)
                        } else {
                            Win32.moveOffscreen(found)
                            Win32.applyHiddenWindowStyle(found)
                        }
                    } else {
                        if (!isWallpaperEngineRunning()) {
                            Thread.sleep(1000)
                            continue
                        }
                        if (launchStartMs == 0L) {
                            closeWindowBlocking(400)
                            launchWallpaper(target, w, h)
                            launchStartMs = System.currentTimeMillis()
                            activeKey = key
                        } else if (System.currentTimeMillis() - launchStartMs > LAUNCH_TIMEOUT_MS) {
                            LOGGER.warn("[WallpaperEngine] timed out waiting for wallpaper window")
                            resetWindow(closeBlocking = true)
                            Thread.sleep(1500)
                            continue
                        }
                        // 紧密轮询，窗口一出现就立刻移出屏幕，避免在桌面闪现
                        Thread.sleep(10)
                        continue
                    }
                }

                val window = hwnd ?: continue
                if (!Win32.isWindow(window)) {
                    resetWindow(closeBlocking = false)
                    Thread.sleep(50)
                    continue
                }

                val rect = Win32.getWindowRect(window)
                if (rect == null || rect.width <= 0 || rect.height <= 0) {
                    Thread.sleep(20)
                    continue
                }
                if (useWgc && (rect.width != wgcRectWidth || rect.height != wgcRectHeight)) {
                    // WGC 捕获项尺寸在创建时固定；窗口被 WE 重建/调整尺寸时重开
                    wgc.close()
                    val host = Win32.findOwnVisibleWindow()
                    val hostClient = if (host != null) Win32.getClientScreenRect(host) else null
                    if (hostClient != null) Win32.placeBehind(window, hostClient.left, hostClient.top)
                    useWgc = wgc.open(window)
                    if (useWgc) {
                        wgcRectWidth = rect.width
                        wgcRectHeight = rect.height
                        Win32.hideTaskbarButton(window)
                    } else {
                        Win32.moveOffscreen(window)
                        Win32.applyHiddenWindowStyle(window)
                    }
                }
                if (!useWgc && !capturer.cellSizeMatches(rect.width, rect.height)) {
                    synchronized(frameLock) {
                        readyBytes = null
                        readyInts = null
                        readyWidth = 0
                        readyHeight = 0
                        readySeq++
                    }
                    if (!capturer.ensureSize(rect.width, rect.height)) {
                        Thread.sleep(50)
                        continue
                    }
                }

                // 鼠标手势：WE 交互壁纸依赖系统光标位置，把 WE 窗口放在 Minecraft 客户端区域内并压在
                // z-order 最底层（被 MC 窗口完全遮住，不可见），同时让窗口跟随光标使其始终位于窗口内；
                // MC 不在前台/最小化时把窗口停到屏幕外，避免露出来。
                val winW = rect.width.coerceAtLeast(1)
                val winH = rect.height.coerceAtLeast(1)
                val fgOwn = Win32.foregroundOwnWindow()
                val cursor = Win32.cursorPos()
                var relX = pointerX
                var relY = pointerY
                if (fgOwn == null || Win32.isIconic(fgOwn)) {
                    if (!parked) {
                        Win32.parkOffscreen(window)
                        parked = true
                        lastWindowX = Int.MIN_VALUE
                        lastWindowY = Int.MIN_VALUE
                    }
                } else {
                    parked = false
                    val client = Win32.getClientScreenRect(fgOwn)
                    if (client != null && cursor != null) {
                        var targetX = cursor.x - (pointerX * winW).toInt()
                        var targetY = cursor.y - (pointerY * winH).toInt()
                        targetX = targetX.coerceIn(client.left, maxOf(client.left, client.right - winW))
                        targetY = targetY.coerceIn(client.top, maxOf(client.top, client.bottom - winH))
                        if (targetX != lastWindowX || targetY != lastWindowY) {
                            Win32.placeBehind(window, targetX, targetY)
                            lastWindowX = targetX
                            lastWindowY = targetY
                        }
                        relX = (cursor.x - targetX).toFloat() / winW
                        relY = (cursor.y - targetY).toFloat() / winH
                    }
                }

                // 鼠标消息转发：把主菜单鼠标位置/按键映射到 WE 窗口客户区坐标（光标轮询型壁纸额外靠上方定位生效）
                val px = (relX * (winW - 1)).toInt().coerceIn(0, winW - 1)
                val py = (relY * (winH - 1)).toInt().coerceIn(0, winH - 1)
                val buttons = pointerButtons
                val lParam = ((py and 0xFFFF) shl 16) or (px and 0xFFFF)
                val moveWParam = (if (buttons and 1 != 0) 0x0001 else 0) or (if (buttons and 2 != 0) 0x0002 else 0)
                if (px != lastPointerX || py != lastPointerY) {
                    Win32.postMouseMessage(window, 0x0200, moveWParam, lParam) // WM_MOUSEMOVE
                    lastPointerX = px
                    lastPointerY = py
                }
                val changed = buttons xor lastButtons
                if (changed and 1 != 0) {
                    if (buttons and 1 != 0) Win32.postMouseMessage(window, 0x0201, 0x0001, lParam) // WM_LBUTTONDOWN
                    else Win32.postMouseMessage(window, 0x0202, 0, lParam) // WM_LBUTTONUP
                }
                if (changed and 2 != 0) {
                    if (buttons and 2 != 0) Win32.postMouseMessage(window, 0x0204, 0x0002, lParam) // WM_RBUTTONDOWN
                    else Win32.postMouseMessage(window, 0x0205, 0, lParam) // WM_RBUTTONUP
                }
                if (changed != 0) lastButtons = buttons

                // 取帧：WGC 直接读窗口合成表面（遮挡/离屏也稳定）；不支持时退回 PrintWindow
                val frameStart = System.currentTimeMillis()
                var captured = false
                var capturedInts: IntBuffer? = null
                var capturedBytes: ByteBuffer? = null
                var capturedWidth = 0
                var capturedHeight = 0
                var swapBuffers: (() -> Unit)? = null
                Win32.dwmFlush()
                if (useWgc) {
                    if (wgc.poll()) {
                        captured = true
                        capturedInts = wgc.currentInts
                        capturedBytes = wgc.currentBytes
                        capturedWidth = wgc.width
                        capturedHeight = wgc.height
                        swapBuffers = { wgc.swapAfterPublish() }
                    }
                } else if (capturer.capture(window)) {
                    captured = true
                    capturedInts = capturer.currentInts
                    capturedBytes = capturer.currentBytes
                    capturedWidth = capturer.width
                    capturedHeight = capturer.height
                    swapBuffers = { capturer.swapAfterPublish() }
                }
                var usable = false
                var frameStats: FrameStats? = null
                if (capturedInts != null) {
                    val stats = analyzeFrame(capturedInts)
                    frameStats = stats
                    val elapsed = frameStart - windowFoundAt
                    val uniform = stats.maxBrightness - stats.minBrightness < 24
                    val nearBlack = stats.nonBlackRatio < 0.0025f
                    // WE 加载/重载瞬间会闪一帧高亮度低对比度近灰画面（非纯色，带 logo/渐变），
                    // 已有正常画面时丢弃；但连续多帧都如此（壁纸本身就是明亮/低对比/暗场画面）则放行，
                    // 且放行后不再重置计数，避免亮色/柔光场景壁纸一直按 2 帧丢 1 帧而元素闪烁。
                    val flashLike = stats.avgBrightness > 195 &&
                        stats.maxBrightness - stats.minBrightness < 90 && stats.avgChroma < 14
                    usable = when {
                        nearBlack -> if (hasContent && darkStreak < 2) {
                            darkStreak++
                            false
                        } else true
                        uniform && (hasContent || elapsed < 2500L) -> if (uniformStreak < 2) {
                            uniformStreak++
                            false
                        } else true
                        flashLike && hasContent -> if (flashStreak < 2) {
                            flashStreak++
                            false
                        } else true
                        else -> true
                    }
                    if (usable && !nearBlack && !uniform && !flashLike) {
                        darkStreak = 0
                        uniformStreak = 0
                        flashStreak = 0
                    }
                }
                if (captured && usable) {
                    rejectedFrames = 0
                    if (frameStats != null && frameStats.maxBrightness - frameStats.minBrightness >= 24) hasContent = true
                    synchronized(frameLock) {
                        readyBytes = capturedBytes
                        readyInts = capturedInts
                        readyWidth = capturedWidth
                        readyHeight = capturedHeight
                        readySeq++
                        // 发布后交换写入/就绪槽：新帧留在 ready，旧帧回收给抓帧线程继续写
                        swapBuffers?.invoke()
                    }
                } else if (captured || !useWgc) {
                    // WGC 没有新帧（壁纸帧率低于轮询频率）属于正常，不计入无效帧
                    rejectedFrames++
                    if (rejectedFrames >= BLACK_RETRY_FRAMES) {
                        LOGGER.warn("[WallpaperEngine] captured frames stay invalid, restarting wallpaper window")
                        resetWindow(closeBlocking = true)
                        Thread.sleep(500)
                        continue
                    }
                }

                // 紧贴 dwmFlush 的刷新节拍取帧（高刷屏上 120fps+），仅限制上限避免超高刷屏空转；
                // 最后一两毫秒用 yield 补齐，避免 Windows 睡眠粒度把 120fps 拖回 60fps
                val elapsedFrame = System.currentTimeMillis() - loopStart
                val remaining = CAPTURE_INTERVAL_MS - elapsedFrame
                if (remaining > 2) Thread.sleep(remaining - 1)
                while (System.currentTimeMillis() - loopStart < CAPTURE_INTERVAL_MS) Thread.yield()
            }
        } catch (_: InterruptedException) {
            // 主动停止
        } catch (t: Throwable) {
            LOGGER.error("[WallpaperEngine] capture loop failed", t)
        } finally {
            synchronized(frameLock) {
                readyBytes = null
                readyInts = null
                readyWidth = 0
                readyHeight = 0
                readySeq++
            }
            try {
                capturer.release()
            } catch (_: Throwable) {
            }
            try {
                wgc.close()
            } catch (_: Throwable) {
            }
            if (hwnd != null || activeKey != null) {
                runControl("closeWallpaper", "-location", WINDOW_TITLE)
            }
            synchronized(stateLock) {
                if (captureThread === Thread.currentThread()) {
                    captureThread = null
                    running = false
                }
            }
        }
    }

    private data class FrameStats(
        val nonBlackRatio: Float,
        val minBrightness: Int,
        val maxBrightness: Int,
        val avgBrightness: Int,
        val avgChroma: Int
    )

    /** 抽样统计一帧亮度特征：全黑 / 纯色（WE 加载灰帧）/ 高亮低对比度近灰（加载闪帧）都在调用方过滤。 */
    private fun analyzeFrame(pixels: IntBuffer): FrameStats {
        val size = pixels.capacity()
        if (size == 0) return FrameStats(0f, 0, 0, 0, 0)
        val step = 97
        var samples = 0
        var nonBlack = 0
        var minBrightness = 765
        var maxBrightness = 0
        var totalBrightness = 0L
        var totalChroma = 0L
        var i = 0
        while (i < size) {
            val p = pixels.get(i)
            val r = p and 0xFF
            val g = (p shr 8) and 0xFF
            val b = (p shr 16) and 0xFF
            val brightness = r + g + b
            if (brightness > 24) nonBlack++
            if (brightness < minBrightness) minBrightness = brightness
            if (brightness > maxBrightness) maxBrightness = brightness
            totalBrightness += brightness
            totalChroma += maxOf(r, g, b) - minOf(r, g, b)
            samples++
            i += step
        }
        return FrameStats(
            nonBlackRatio = if (samples == 0) 0f else nonBlack.toFloat() / samples,
            minBrightness = minBrightness,
            maxBrightness = maxBrightness,
            avgBrightness = if (samples == 0) 0 else (totalBrightness / samples).toInt(),
            avgChroma = if (samples == 0) 0 else (totalChroma / samples).toInt()
        )
    }
}
