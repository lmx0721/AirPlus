/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.render.wallpaper

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.nio.ByteBuffer
import java.nio.IntBuffer

/**
 * Win32 / GDI 的最小 JNA 封装，仅供 Wallpaper Engine 背景抓帧使用。
 *
 * 抓帧方案：WE 以 `-playInWindow` 把壁纸渲染到独立窗口（WPEOverlappedWallpaper），
 * 优先用 Windows Graphics Capture（[WgcCapturer]）直接读取窗口合成表面（遮挡/离屏都稳定）；
 * 老系统不支持时退回 `PrintWindow(..., PW_RENDERFULLCONTENT)`（依赖 DWM 重定向表面，
 * 窗口被遮挡/移出屏幕后可能抓到灰帧或半更新帧，导致场景类壁纸元素闪烁）。
 */
object Win32 {

    /** PrintWindow 标志：从 DWM 合成表面取完整内容（Win 8.1+），对 D3D 窗口有效。 */
    const val PW_RENDERFULLCONTENT = 0x00000002

    private const val GWL_EXSTYLE = -20
    private const val WS_EX_TOOLWINDOW = 0x00000080
    private const val WS_EX_NOACTIVATE = 0x08000000
    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOZORDER = 0x0004
    private const val SWP_NOACTIVATE = 0x0010
    private const val SWP_FRAMECHANGED = 0x0020

    private const val RRF_RT_REG_SZ = 0x00000002

    /** HWND_BOTTOM 的特殊句柄值；放到 z-order 最底层（桌面之上、其它窗口之下）。 */
    private val HWND_BOTTOM: Pointer = Pointer.createConstant(1L)

    // JNA 3.4.0 没有 @Structure.FieldOrder 注解，统一通过 getFieldOrder() 指定字段顺序
    class RECT : Structure() {
        @JvmField var left = 0
        @JvmField var top = 0
        @JvmField var right = 0
        @JvmField var bottom = 0

        val width: Int get() = right - left
        val height: Int get() = bottom - top

        override fun getFieldOrder(): List<String> = listOf("left", "top", "right", "bottom")
    }

    class POINT : Structure() {
        @JvmField var x = 0
        @JvmField var y = 0

        override fun getFieldOrder(): List<String> = listOf("x", "y")
    }

    class BITMAPINFOHEADER : Structure() {
        @JvmField var biSize = 0
        @JvmField var biWidth = 0
        @JvmField var biHeight = 0
        @JvmField var biPlanes: Short = 0
        @JvmField var biBitCount: Short = 0
        @JvmField var biCompression = 0
        @JvmField var biSizeImage = 0
        @JvmField var biXPelsPerMeter = 0
        @JvmField var biYPelsPerMeter = 0
        @JvmField var biClrUsed = 0
        @JvmField var biClrImportant = 0

        override fun getFieldOrder(): List<String> = listOf(
            "biSize", "biWidth", "biHeight", "biPlanes", "biBitCount", "biCompression",
            "biSizeImage", "biXPelsPerMeter", "biYPelsPerMeter", "biClrUsed", "biClrImportant"
        )
    }

    class BITMAPINFO : Structure() {
        @JvmField var bmiHeader: BITMAPINFOHEADER = BITMAPINFOHEADER()
        @JvmField var bmiColors: IntArray = IntArray(1)

        override fun getFieldOrder(): List<String> = listOf("bmiHeader", "bmiColors")
    }

    interface EnumWindowsProc : Callback {
        fun callback(hwnd: Pointer, lParam: Pointer?): Boolean
    }

    interface User32 : StdCallLibrary {
        fun EnumWindows(callback: EnumWindowsProc, lParam: Pointer?): Boolean
        fun GetWindowTextW(hwnd: Pointer, buffer: CharArray, maxCount: Int): Int
        fun GetClassNameW(hwnd: Pointer, buffer: CharArray, maxCount: Int): Int
        fun IsWindow(hwnd: Pointer): Boolean
        fun IsWindowVisible(hwnd: Pointer): Boolean
        fun IsIconic(hwnd: Pointer): Boolean
        fun GetWindowRect(hwnd: Pointer, rect: RECT): Boolean
        fun GetClientRect(hwnd: Pointer, rect: RECT): Boolean
        fun ClientToScreen(hwnd: Pointer, point: POINT): Boolean
        fun GetCursorPos(point: POINT): Boolean
        fun GetForegroundWindow(): Pointer?
        fun GetWindowThreadProcessId(hwnd: Pointer, processId: IntByReference): Int
        fun GetDC(hwnd: Pointer?): Pointer?
        fun ReleaseDC(hwnd: Pointer?, hdc: Pointer): Int
        fun PrintWindow(hwnd: Pointer, hdc: Pointer, flags: Int): Boolean
        fun SetWindowPos(hwnd: Pointer, after: Pointer?, x: Int, y: Int, cx: Int, cy: Int, flags: Int): Boolean
        fun GetWindowLongW(hwnd: Pointer, index: Int): Int
        fun SetWindowLongW(hwnd: Pointer, index: Int, newLong: Int): Int
        fun PostMessageW(hwnd: Pointer, msg: Int, wParam: Pointer, lParam: Pointer): Boolean
    }

    interface Gdi32 : StdCallLibrary {
        fun CreateCompatibleDC(hdc: Pointer?): Pointer?
        fun CreateCompatibleBitmap(hdc: Pointer, width: Int, height: Int): Pointer?
        fun CreateDIBSection(
            hdc: Pointer?, bmi: BITMAPINFO, usage: Int, bits: PointerByReference, section: Pointer?, offset: Int
        ): Pointer?
        fun SelectObject(hdc: Pointer, obj: Pointer): Pointer?
        fun GetDIBits(hdc: Pointer, hbm: Pointer, start: Int, lines: Int, bits: IntArray, bmi: BITMAPINFO, usage: Int): Int
        fun DeleteObject(obj: Pointer): Boolean
        fun DeleteDC(hdc: Pointer): Boolean
    }

    interface DwmApi : StdCallLibrary {
        fun DwmFlush(): Int
    }

    interface Advapi32 : StdCallLibrary {
        fun RegGetValueW(
            hkey: Pointer, subKey: WString, value: WString?, flags: Int,
            type: IntArray?, data: Pointer?, dataSize: IntByReference
        ): Int
    }

    interface Kernel32 : StdCallLibrary {
        fun GetCurrentProcessId(): Int
    }

    // 运行时是 JNA 3.4.0，只有 loadLibrary（JNA 5 的 Native.load 不存在）
    private val user32: User32 by lazy { Native.loadLibrary("user32", User32::class.java) as User32 }
    private val gdi32: Gdi32 by lazy { Native.loadLibrary("gdi32", Gdi32::class.java) as Gdi32 }
    private val advapi32: Advapi32 by lazy { Native.loadLibrary("advapi32", Advapi32::class.java) as Advapi32 }
    private val kernel32: Kernel32 by lazy { Native.loadLibrary("kernel32", Kernel32::class.java) as Kernel32 }
    private val dwmapi: DwmApi? by lazy {
        try {
            Native.loadLibrary("dwmapi", DwmApi::class.java) as DwmApi
        } catch (_: Throwable) {
            null
        }
    }

    /** 等待下一次 DWM 合成，避免在窗口刚提交新帧前读到半更新画面（场景类壁纸元素闪烁）。 */
    fun dwmFlush() {
        try {
            dwmapi?.DwmFlush()
        } catch (_: Throwable) {
        }
    }

    private val HKEY_CURRENT_USER: Pointer by lazy {
        Pointer(if (Native.POINTER_SIZE == 8) -0x7FFFFFFFL else 0x80000001L)
    }

    private fun windowText(hwnd: Pointer): String {
        val buffer = CharArray(512)
        val length = user32.GetWindowTextW(hwnd, buffer, buffer.size)
        return String(buffer, 0, length.coerceIn(0, buffer.size))
    }

    private fun windowClass(hwnd: Pointer): String {
        val buffer = CharArray(256)
        val length = user32.GetClassNameW(hwnd, buffer, buffer.size)
        return String(buffer, 0, length.coerceIn(0, buffer.size))
    }

    /** 按标题（可选类名）查找顶层窗口；标题必须完全匹配。 */
    fun findWindowByTitle(title: String, className: String? = null): Pointer? {
        var result: Pointer? = null
        val callback = object : EnumWindowsProc {
            override fun callback(hwnd: Pointer, lParam: Pointer?): Boolean {
                if (className != null && windowClass(hwnd) != className) return true
                if (windowText(hwnd) == title) {
                    result = hwnd
                    return false
                }
                return true
            }
        }
        user32.EnumWindows(callback, null)
        return result
    }

    /** 按窗口类名查找顶层窗口。 */
    fun findWindowByClass(className: String): Pointer? {
        var result: Pointer? = null
        val callback = object : EnumWindowsProc {
            override fun callback(hwnd: Pointer, lParam: Pointer?): Boolean {
                if (windowClass(hwnd) == className) {
                    result = hwnd
                    return false
                }
                return true
            }
        }
        user32.EnumWindows(callback, null)
        return result
    }

    fun isWindow(hwnd: Pointer): Boolean = user32.IsWindow(hwnd)

    /** 向窗口投递鼠标消息（后台窗口也会进入窗口过程，用于转发鼠标手势给离屏 WE 窗口）。 */
    fun postMouseMessage(hwnd: Pointer, msg: Int, wParam: Int, lParam: Int) {
        try {
            user32.PostMessageW(
                hwnd, msg,
                Pointer.createConstant(wParam.toLong() and 0xFFFFFFFFL),
                Pointer.createConstant(lParam.toLong() and 0xFFFFFFFFL)
            )
        } catch (_: Throwable) {
        }
    }

    fun getWindowRect(hwnd: Pointer): RECT? {
        val rect = RECT()
        return if (user32.GetWindowRect(hwnd, rect)) rect else null
    }

    /**
     * 把 WE 壁纸窗口移出屏幕并隐藏任务栏按钮。
     *
     * 注意：不能改扩展样式加 WS_EX_TOOLWINDOW / WS_EX_NOACTIVATE——WGC 的 CreateForWindow 会因此返回
     * E_INVALIDARG，或捕获会话直接停止出帧；任务栏按钮改由 ITaskbarList::DeleteTab 移除。
     */
    fun moveOffscreen(hwnd: Pointer) {
        try {
            user32.SetWindowPos(
                hwnd, null, -10000, -10000, 0, 0,
                SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE
            )
        } catch (_: Throwable) {
        }
        hideTaskbarButton(hwnd)
    }

    /** 退回 PrintWindow 方案时再设置隐藏样式（WGC 不能带这些扩展样式）。 */
    fun applyHiddenWindowStyle(hwnd: Pointer) {
        try {
            val exStyle = user32.GetWindowLongW(hwnd, GWL_EXSTYLE)
            user32.SetWindowLongW(hwnd, GWL_EXSTYLE, exStyle or WS_EX_TOOLWINDOW or WS_EX_NOACTIVATE)
            user32.SetWindowPos(
                hwnd, null, -10000, -10000, 0, 0,
                SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE or SWP_FRAMECHANGED
            )
        } catch (_: Throwable) {
        }
    }

    /**
     * 移除窗口的任务栏按钮。
     *
     * 重要：必须在 WGC 捕获项创建成功之后再调用——实测 DeleteTab 会让该窗口的
     * IGraphicsCaptureItemInterop::CreateForWindow 永久返回 E_INVALIDARG（窗口被移出过屏幕不影响，
     * 真正原因是 DeleteTab），导致退回 PrintWindow 后元素闪烁/画面不刷新。
     */
    fun hideTaskbarButton(hwnd: Pointer) {
        val ole = WgcCapturer.ole32 ?: return
        var comHr = -1
        try {
            comHr = ole.CoInitializeEx(null, 0)
            if (comHr < 0) return
            val out = PointerByReference()
            val hr = ole.CoCreateInstance(
                WgcCapturer.guid("56FDF344-FD6D-11D0-958A-006097C9A090"),
                null, 0x17 /* CLSCTX_ALL */,
                WgcCapturer.guid("56FDF342-FD6D-11D0-958A-006097C9A090"),
                out
            )
            if (hr < 0) return
            val list = out.value ?: return
            try {
                WgcCapturer.callInt(list, 3 /* HrInit */)
                WgcCapturer.callInt(list, 5 /* DeleteTab */, hwnd)
            } finally {
                WgcCapturer.release(list)
            }
        } catch (_: Throwable) {
        } finally {
            // CoInitializeEx 返回 S_OK(0) 或 S_FALSE(1) 都需要配对 CoUninitialize
            if (comHr >= 0) {
                try {
                    ole.CoUninitialize()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun isIconic(hwnd: Pointer): Boolean = try {
        user32.IsIconic(hwnd)
    } catch (_: Throwable) {
        false
    }

    /** 本进程（Minecraft）当前可见且未最小化的顶层窗口；用于给 WGC 创建捕获项前垫在它后面。 */
    fun findOwnVisibleWindow(): Pointer? {
        var result: Pointer? = null
        val selfPid = kernel32.GetCurrentProcessId()
        val callback = object : EnumWindowsProc {
            override fun callback(hwnd: Pointer, lParam: Pointer?): Boolean {
                if (!user32.IsWindowVisible(hwnd) || user32.IsIconic(hwnd)) return true
                val pid = IntByReference()
                user32.GetWindowThreadProcessId(hwnd, pid)
                if (pid.value != selfPid) return true
                val rect = RECT()
                if (user32.GetClientRect(hwnd, rect) && rect.right > 200 && rect.bottom > 200) {
                    result = hwnd
                    return false
                }
                return true
            }
        }
        user32.EnumWindows(callback, null)
        return result
    }

    /** 当前前台窗口句柄；不属于本进程（Minecraft）时返回 null。 */
    fun foregroundOwnWindow(): Pointer? {
        return try {
            val fg = user32.GetForegroundWindow() ?: return null
            val pid = IntByReference()
            user32.GetWindowThreadProcessId(fg, pid)
            if (pid.value == kernel32.GetCurrentProcessId()) fg else null
        } catch (_: Throwable) {
            null
        }
    }

    /** 窗口客户区在屏幕坐标系下的矩形。 */
    fun getClientScreenRect(hwnd: Pointer): RECT? {
        return try {
            val rect = RECT()
            if (!user32.GetClientRect(hwnd, rect)) return null
            val topLeft = POINT()
            topLeft.x = rect.left
            topLeft.y = rect.top
            val bottomRight = POINT()
            bottomRight.x = rect.right
            bottomRight.y = rect.bottom
            if (!user32.ClientToScreen(hwnd, topLeft) || !user32.ClientToScreen(hwnd, bottomRight)) return null
            val out = RECT()
            out.left = topLeft.x
            out.top = topLeft.y
            out.right = bottomRight.x
            out.bottom = bottomRight.y
            out
        } catch (_: Throwable) {
            null
        }
    }

    fun cursorPos(): POINT? {
        return try {
            val point = POINT()
            if (user32.GetCursorPos(point)) point else null
        } catch (_: Throwable) {
            null
        }
    }

    /** 把窗口移到指定屏幕坐标并压到 z-order 最底层（位于 Minecraft 窗口之下，不可见）。 */
    fun placeBehind(hwnd: Pointer, x: Int, y: Int) {
        try {
            user32.SetWindowPos(hwnd, HWND_BOTTOM, x, y, 0, 0, SWP_NOSIZE or SWP_NOACTIVATE)
        } catch (_: Throwable) {
        }
    }

    fun parkOffscreen(hwnd: Pointer) {
        try {
            user32.SetWindowPos(hwnd, null, -10000, -10000, 0, 0, SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE)
        } catch (_: Throwable) {
        }
    }

    fun getDesktopDc(): Pointer? = user32.GetDC(null)

    fun releaseDc(hwnd: Pointer?, hdc: Pointer) {
        user32.ReleaseDC(hwnd, hdc)
    }

    fun createCompatibleDc(hdc: Pointer?): Pointer? = gdi32.CreateCompatibleDC(hdc)

    fun createCompatibleBitmap(hdc: Pointer, width: Int, height: Int): Pointer? =
        gdi32.CreateCompatibleBitmap(hdc, width, height)

    fun createDibSection(hdc: Pointer?, bmi: BITMAPINFO, usage: Int, bits: PointerByReference): Pointer? =
        gdi32.CreateDIBSection(hdc, bmi, usage, bits, null, 0)

    fun selectObject(hdc: Pointer, obj: Pointer): Pointer? = gdi32.SelectObject(hdc, obj)

    fun printWindow(hwnd: Pointer, hdc: Pointer, flags: Int): Boolean =
        user32.PrintWindow(hwnd, hdc, flags)

    fun getDIBits(hdc: Pointer, hbm: Pointer, height: Int, bits: IntArray, bmi: BITMAPINFO): Int =
        gdi32.GetDIBits(hdc, hbm, 0, height, bits, bmi, 0)

    fun deleteObject(obj: Pointer): Boolean = gdi32.DeleteObject(obj)

    fun deleteDc(hdc: Pointer): Boolean = gdi32.DeleteDC(hdc)

    /** 读取 HKCU 下的 REG_SZ 字符串，失败返回 null。 */
    fun registryGetString(subKey: String, valueName: String): String? {
        return try {
            val size = IntByReference()
            var code = advapi32.RegGetValueW(
                HKEY_CURRENT_USER, WString(subKey), WString(valueName), RRF_RT_REG_SZ, null, null, size
            )
            if (code != 0 || size.value <= 2) return null
            val memory = Memory(size.value.toLong())
            code = advapi32.RegGetValueW(
                HKEY_CURRENT_USER, WString(subKey), WString(valueName), RRF_RT_REG_SZ, null, memory, size
            )
            if (code != 0) return null
            val bytes = memory.getByteArray(0, size.value)
            val sb = StringBuilder(bytes.size / 2)
            var i = 0
            while (i + 1 < bytes.size) {
                val c = ((bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8)).toChar()
                if (c == '\u0000') break
                sb.append(c)
                i += 2
            }
            sb.toString()
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * 一个 WE 窗口的抓帧器：双缓冲 DIB section（BGRA 32bpp top-down）。
 *
 * 性能：PrintWindow 直接写入 DIB section 的原生内存，不再经过 GetDIBits / IntArray /
 * IntBuffer 多次拷贝；渲染线程拿到的就是直接 ByteBuffer，可直接 glTexSubImage2D 上传。
 * 闪烁：写入槽与就绪槽分离，抓帧线程写新帧时渲染线程仍可安全读取上一帧。
 *
 * 非线程安全（swapAfterPublish 由调用方用帧锁保护），只在抓帧线程调用。
 */
class WindowCapturer {

    private class DibBuffer(val bitmap: Pointer, val bits: Pointer, val bytes: ByteBuffer, val ints: IntBuffer)

    private var memDc: Pointer? = null
    private var oldBitmap: Pointer? = null
    private var writeBuffer: DibBuffer? = null
    private var readyBuffer: DibBuffer? = null

    var width = 0
        private set
    var height = 0
        private set

    /** 当前写入槽的像素视图（capture() 成功后有效）。 */
    val currentInts: IntBuffer? get() = writeBuffer?.ints
    val currentBytes: ByteBuffer? get() = writeBuffer?.bytes

    fun cellSizeMatches(w: Int, h: Int): Boolean = w == width && h == height && memDc != null

    fun ensureSize(w: Int, h: Int): Boolean {
        if (w == width && h == height && memDc != null && writeBuffer != null && readyBuffer != null) return true
        release()
        if (w <= 0 || h <= 0) return false
        val screenDc = Win32.getDesktopDc() ?: return false
        val dc = Win32.createCompatibleDc(screenDc)
        val bmi = Win32.BITMAPINFO()
        bmi.bmiHeader.biSize = bmi.bmiHeader.size()
        bmi.bmiHeader.biWidth = w
        bmi.bmiHeader.biHeight = -h // 负数 = top-down，与 GL 行序一致
        bmi.bmiHeader.biPlanes = 1
        bmi.bmiHeader.biBitCount = 32
        bmi.bmiHeader.biCompression = 0
        val first = createDib(screenDc, w, h, bmi)
        val second = createDib(screenDc, w, h, bmi)
        Win32.releaseDc(null, screenDc)
        if (dc == null || first == null || second == null) {
            if (first != null) try { Win32.deleteObject(first.bitmap) } catch (_: Throwable) {}
            if (second != null) try { Win32.deleteObject(second.bitmap) } catch (_: Throwable) {}
            if (dc != null) try { Win32.deleteDc(dc) } catch (_: Throwable) {}
            return false
        }
        memDc = dc
        oldBitmap = Win32.selectObject(dc, first.bitmap)
        writeBuffer = first
        readyBuffer = second
        width = w
        height = h
        return true
    }

    private fun createDib(screenDc: Pointer, w: Int, h: Int, bmi: Win32.BITMAPINFO): DibBuffer? {
        val bitsRef = PointerByReference()
        val bitmap = Win32.createDibSection(screenDc, bmi, 0, bitsRef) ?: return null
        val bits = bitsRef.value
        if (bits == null) {
            try { Win32.deleteObject(bitmap) } catch (_: Throwable) {}
            return null
        }
        val bytes = bits.getByteBuffer(0, w.toLong() * h.toLong() * 4L)
        val ints = bytes.duplicate().asIntBuffer()
        return DibBuffer(bitmap, bits, bytes, ints)
    }

    /** PrintWindow 抓一帧到当前写入槽；失败返回 false。 */
    fun capture(hwnd: Pointer): Boolean {
        val dc = memDc ?: return false
        if (writeBuffer == null) return false
        return Win32.printWindow(hwnd, dc, Win32.PW_RENDERFULLCONTENT)
    }

    /**
     * 当前写入槽已发布为最新帧：交换写入/就绪槽，并把新的写入槽选入内存 DC。
     * 调用方必须持有帧锁，保证 GL 线程已结束使用旧的写入槽（交换后它成为新的就绪槽）。
     */
    fun swapAfterPublish() {
        val dc = memDc ?: return
        val oldWrite = writeBuffer ?: return
        val oldReady = readyBuffer ?: return
        Win32.selectObject(dc, oldReady.bitmap)
        writeBuffer = oldReady
        readyBuffer = oldWrite
    }

    fun release() {
        val dc = memDc
        val previous = oldBitmap
        if (dc != null && previous != null) {
            try {
                Win32.selectObject(dc, previous)
            } catch (_: Throwable) {
            }
        }
        val first = writeBuffer
        val second = readyBuffer
        if (first != null) {
            try {
                Win32.deleteObject(first.bitmap)
            } catch (_: Throwable) {
            }
        }
        if (second != null) {
            try {
                Win32.deleteObject(second.bitmap)
            } catch (_: Throwable) {
            }
        }
        if (dc != null) {
            try {
                Win32.deleteDc(dc)
            } catch (_: Throwable) {
            }
        }
        memDc = null
        oldBitmap = null
        writeBuffer = null
        readyBuffer = null
        width = 0
        height = 0
    }
}

/**
 * Windows Graphics Capture (WGC) 抓帧器（Win10 1809+ / Win11）。
 *
 * 为什么不用 PrintWindow：PrintWindow(PW_RENDERFULLCONTENT) 读的是 DWM 重定向表面，WE 窗口被 MC 遮挡
 * 或移出屏幕后 DWM 不再可靠地更新该表面（尤其子窗口 WPEDesktopDX11Window 是 DX11 flip 模型），
 * 场景类壁纸会抓到纯灰帧/半更新帧，表现为元素各自闪烁。WGC 直接读取窗口合成表面，遮挡/离屏时依然稳定。
 *
 * 全程使用 JNA 3.4 的原始 vtable 调用（MC 1.8.9 系统类路径自带 JNA 3.4，无法升级/重定位）。
 * 非线程安全，所有方法必须在同一个抓帧线程调用（CoInitializeEx / CoUninitialize 也在此线程）。
 */
class WgcCapturer {

    interface Ole32 : StdCallLibrary {
        fun CoInitializeEx(reserved: Pointer?, coInit: Int): Int
        fun CoUninitialize()
        fun CoCreateInstance(clsid: Pointer, outer: Pointer?, clsContext: Int, iid: Pointer, instance: PointerByReference): Int
    }

    interface Combase : StdCallLibrary {
        fun WindowsCreateString(source: Pointer, length: Int, hstring: PointerByReference): Int
        fun WindowsDeleteString(hstring: Pointer): Int
        fun RoGetActivationFactory(classId: Pointer, iid: Pointer, factory: PointerByReference): Int
    }

    interface D3d11 : StdCallLibrary {
        fun D3D11CreateDevice(
            adapter: Pointer?, driverType: Int, software: Pointer?, flags: Int,
            featureLevels: Pointer?, featureLevelCount: Int, sdkVersion: Int,
            device: PointerByReference, featureLevel: IntByReference, context: PointerByReference
        ): Int

        fun CreateDirect3D11DeviceFromDXGIDevice(dxgiDevice: Pointer, graphicsDevice: PointerByReference): Int
    }

    private var comInitialized = false
    private var device: Pointer? = null
    private var context: Pointer? = null
    private var dxgiDevice: Pointer? = null
    private var rtDevice: Pointer? = null
    private var item: Pointer? = null
    private var pool: Pointer? = null
    private var session: Pointer? = null
    private var staging: Pointer? = null
    private var stagingW = 0
    private var stagingH = 0
    private var stagingFormat = 0

    private var writeBuffer: Memory? = null
    private var writeBytes: ByteBuffer? = null
    private var writeInts: IntBuffer? = null
    private var readyBuffer: Memory? = null
    private var readyBytes: ByteBuffer? = null
    private var readyInts: IntBuffer? = null
    private var rowBuffer = ByteArray(0)

    var width = 0
        private set
    var height = 0
        private set

    /** WGC 捕获项尺寸（物理像素），用于检测窗口尺寸变化。 */
    var itemWidth = 0
        private set
    var itemHeight = 0
        private set

    val currentBytes: ByteBuffer? get() = writeBytes
    val currentInts: IntBuffer? get() = writeInts

    fun open(hwnd: Pointer): Boolean {
        close()
        val ole = ole32 ?: return false
        val com = combase ?: return false
        val d3d = d3d11 ?: return false
        try {
            val hrInit = ole.CoInitializeEx(null, 0) // COINIT_MULTITHREADED
            if (hrInit < 0) return false
            comInitialized = true

            val devRef = PointerByReference()
            val ctxRef = PointerByReference()
            var hr = d3d.D3D11CreateDevice(
                null, 1 /* HARDWARE */, null, 0x20 /* BGRA_SUPPORT */, null, 0, 7 /* SDK_VERSION */,
                devRef, IntByReference(), ctxRef
            )
            if (hr < 0) { close(); return false }
            device = devRef.value
            context = ctxRef.value

            val dxgi = qi(device!!, IID_DXGI_DEVICE) ?: run { close(); return false }
            dxgiDevice = dxgi
            val inspectableRef = PointerByReference()
            hr = d3d.CreateDirect3D11DeviceFromDXGIDevice(dxgi, inspectableRef)
            if (hr < 0) { close(); return false }
            val rt = qi(inspectableRef.value, IID_D3D_DEVICE) ?: run { close(); return false }
            rtDevice = rt

            // GraphicsCaptureItem（激活工厂本身实现 IGraphicsCaptureItemInterop）
            val interopName = hstring("Windows.Graphics.Capture.GraphicsCaptureItem") ?: run { close(); return false }
            val interopRef = PointerByReference()
            hr = com.RoGetActivationFactory(interopName, guid(IID_INTEROP), interopRef)
            com.WindowsDeleteString(interopName)
            if (hr < 0) { close(); return false }
            val interop = interopRef.value
            try {
                val itemOut = Memory(ptrSize)
                hr = callInt(interop, 3 /* CreateForWindow */, hwnd, guid(IID_CAPTURE_ITEM), itemOut)
                if (hr < 0) { close(); return false }
                item = itemOut.getPointer(0)
            } finally {
                release(interop)
            }
            val itemPtr = item ?: run { close(); return false }
            val sizeMem = Memory(8)
            hr = callInt(itemPtr, 7 /* get_Size */, sizeMem)
            if (hr < 0) { close(); return false }
            val w = sizeMem.getInt(0)
            val h = sizeMem.getInt(4)
            if (w <= 0 || h <= 0) { close(); return false }
            itemWidth = w
            itemHeight = h

            // Direct3D11CaptureFramePool（Statics2 才有 CreateFreeThreaded）
            val poolName = hstring("Windows.Graphics.Capture.Direct3D11CaptureFramePool") ?: run { close(); return false }
            val staticsRef = PointerByReference()
            hr = com.RoGetActivationFactory(poolName, guid(IID_FRAME_POOL_STATICS2), staticsRef)
            com.WindowsDeleteString(poolName)
            if (hr < 0) { close(); return false }
            val statics = staticsRef.value
            val poolOut = Memory(ptrSize)
            val sizeValue = (w.toLong() and 0xFFFFFFFFL) or (h.toLong() shl 32) // SizeInt32 按值传递（8 字节）
            try {
                hr = callInt(statics, 6 /* CreateFreeThreaded */, rt, 87 /* B8G8R8A8UIntNormalized */, 2, sizeValue, poolOut)
            } finally {
                release(statics)
            }
            if (hr < 0) { close(); return false }
            pool = poolOut.getPointer(0)

            val poolPtr = pool ?: run { close(); return false }
            val sessionOut = Memory(ptrSize)
            hr = callInt(poolPtr, 10 /* CreateCaptureSession */, itemPtr, sessionOut)
            if (hr < 0) { close(); return false }
            session = sessionOut.getPointer(0)
            val sessionPtr = session ?: run { close(); return false }

            // 不捕获光标、不画黄色捕获边框（Win11）
            val session2 = qi(sessionPtr, IID_SESSION2)
            if (session2 != null) {
                runCatching { callInt(session2, 7 /* put_IsCursorCaptureEnabled */, 0) }
                release(session2)
            }
            val session3 = qi(sessionPtr, IID_SESSION3)
            if (session3 != null) {
                runCatching { callInt(session3, 7 /* put_IsBorderRequired */, 0) }
                release(session3)
            }

            hr = callInt(sessionPtr, 6 /* StartCapture */)
            if (hr < 0) { close(); return false }
            return true
        } catch (_: Throwable) {
            close()
            return false
        }
    }

    /** 轮询最新帧并读回到写入槽；有新帧返回 true。 */
    fun poll(): Boolean {
        val poolPtr = pool ?: return false
        return try {
            var pending: Pointer? = null
            val frameOut = Memory(ptrSize)
            while (true) {
                frameOut.setLong(0, 0L)
                val hr = callInt(poolPtr, 7 /* TryGetNextFrame */, frameOut)
                if (hr < 0) break
                val frame = frameOut.getPointer(0) ?: break
                pending?.let { closeFrame(it) }
                pending = frame
            }
            val frame = pending ?: return false
            try {
                readFrame(frame)
            } finally {
                closeFrame(frame)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun readFrame(frame: Pointer): Boolean {
        val surfOut = Memory(ptrSize)
        var hr = callInt(frame, 6 /* get_Surface */, surfOut)
        if (hr < 0) return false
        val surface = surfOut.getPointer(0) ?: return false
        try {
            val access = qi(surface, IID_DXGI_ACCESS) ?: return false
            val tex: Pointer?
            try {
                val texOut = Memory(ptrSize)
                hr = callInt(access, 3 /* GetInterface */, guid(IID_D3D11_TEXTURE2D), texOut)
                if (hr < 0) return false
                tex = texOut.getPointer(0)
            } finally {
                release(access)
            }
            if (tex == null) return false
            try {
                val desc = Memory(44)
                hr = callInt(tex, 10 /* GetDesc */, desc)
                if (hr < 0) return false
                val tw = desc.getInt(0)
                val th = desc.getInt(4)
                val format = desc.getInt(16)
                if (tw <= 0 || th <= 0 || format != 87) return false
                ensureBuffers(tw, th)
                if (!ensureStaging(tw, th, format)) return false
                val ctx = context ?: return false
                val st = staging ?: return false
                callVoid(ctx, 47 /* CopyResource */, st, tex)
                val mapped = Memory(16)
                hr = callInt(ctx, 14 /* Map */, st, 0, 1 /* READ */, 0, mapped)
                if (hr < 0) return false
                try {
                    val data = mapped.getPointer(0) ?: return false
                    val pitch = mapped.getInt(ptrSize)
                    val rowBytes = tw * 4
                    if (rowBuffer.size < rowBytes) rowBuffer = ByteArray(rowBytes)
                    val target = writeBuffer ?: return false
                    val row = rowBuffer
                    for (y in 0 until th) {
                        data.read(y.toLong() * pitch.toLong(), row, 0, rowBytes)
                        target.write(y.toLong() * rowBytes.toLong(), row, 0, rowBytes)
                    }
                    width = tw
                    height = th
                } finally {
                    callVoid(ctx, 15 /* Unmap */, st, 0)
                }
                return true
            } finally {
                release(tex)
            }
        } finally {
            release(surface)
        }
    }

    private fun ensureBuffers(w: Int, h: Int) {
        if (writeBuffer != null && width == w && height == h) return
        val size = w.toLong() * h.toLong() * 4L
        val first = Memory(size)
        val second = Memory(size)
        writeBuffer = first
        readyBuffer = second
        writeBytes = first.getByteBuffer(0, size)
        writeInts = writeBytes!!.duplicate().asIntBuffer()
        readyBytes = second.getByteBuffer(0, size)
        readyInts = readyBytes!!.duplicate().asIntBuffer()
        width = w
        height = h
    }

    private fun ensureStaging(w: Int, h: Int, format: Int): Boolean {
        if (staging != null && stagingW == w && stagingH == h && stagingFormat == format) return true
        releaseStaging()
        val dev = device ?: return false
        val sd = Memory(44)
        sd.setInt(0, w)
        sd.setInt(4, h)
        sd.setInt(8, 1)        // MipLevels
        sd.setInt(12, 1)       // ArraySize
        sd.setInt(16, format)  // Format
        sd.setInt(20, 1)       // SampleDesc.Count
        sd.setInt(24, 0)       // SampleDesc.Quality
        sd.setInt(28, 3)       // D3D11_USAGE_STAGING
        sd.setInt(32, 0)       // BindFlags
        sd.setInt(36, 0x20000) // CPUAccessFlags = READ
        sd.setInt(40, 0)       // MiscFlags
        val stOut = Memory(ptrSize)
        val hr = callInt(dev, 5 /* CreateTexture2D */, sd, Pointer.NULL, stOut)
        if (hr < 0) return false
        staging = stOut.getPointer(0) ?: return false
        stagingW = w
        stagingH = h
        stagingFormat = format
        return true
    }

    private fun releaseStaging() {
        staging?.let { release(it) }
        staging = null
        stagingW = 0
        stagingH = 0
        stagingFormat = 0
    }

    private fun closeFrame(frame: Pointer) {
        val closable = qi(frame, IID_CLOSABLE)
        if (closable != null) {
            runCatching { callInt(closable, 6 /* Close */) }
            release(closable)
        }
        release(frame)
    }

    /** 写入槽已发布：交换写入/就绪槽（调用方持有帧锁）。 */
    fun swapAfterPublish() {
        val wb = writeBuffer ?: return
        val rb = readyBuffer ?: return
        val wby = writeBytes
        val wint = writeInts
        writeBuffer = rb
        writeBytes = readyBytes
        writeInts = readyInts
        readyBuffer = wb
        readyBytes = wby
        readyInts = wint
    }

    fun close() {
        releaseStaging()
        release(session); session = null
        release(pool); pool = null
        release(item); item = null
        release(rtDevice); rtDevice = null
        release(dxgiDevice); dxgiDevice = null
        release(context); context = null
        release(device); device = null
        writeBuffer = null
        writeBytes = null
        writeInts = null
        readyBuffer = null
        readyBytes = null
        readyInts = null
        width = 0
        height = 0
        itemWidth = 0
        itemHeight = 0
        if (comInitialized) {
            comInitialized = false
            try { ole32?.CoUninitialize() } catch (_: Throwable) {}
        }
    }

    companion object {
        val ptrSize: Long = Native.POINTER_SIZE.toLong()

        const val IID_INTEROP = "3628E81B-3CAC-4C60-B7F4-23CE0E0C3356"
        const val IID_CAPTURE_ITEM = "79C3F95B-31F7-4EC2-A464-632EF5D30760"
        const val IID_FRAME_POOL_STATICS2 = "589B103F-6BBC-5DF5-A991-02E28B3B66D5"
        const val IID_DXGI_DEVICE = "54EC77FA-1377-44E6-8C32-88FD5F44C84C"
        const val IID_D3D_DEVICE = "A37624AB-8D5F-4650-9D3E-9EAE3D9BC670"
        const val IID_D3D11_TEXTURE2D = "6F15AAF2-D208-4E89-9AB4-489535D34F9C"
        const val IID_DXGI_ACCESS = "A9B3D012-3DF2-4EE3-B8D1-8695F457D3C1"
        const val IID_SESSION2 = "2C39AE40-7D2E-5044-804E-8B6799D4CF9E"
        const val IID_SESSION3 = "F2CDD966-22AE-5EA1-9596-3A289344C3BE"
        const val IID_CLOSABLE = "30D5A829-7FA4-4026-83BB-D75BAE844B26"

        val ole32: Ole32? by lazy { load("ole32", Ole32::class.java) as? Ole32 }
        val combase: Combase? by lazy { load("combase", Combase::class.java) as? Combase }
        val d3d11: D3d11? by lazy { load("d3d11", D3d11::class.java) as? D3d11 }

        fun load(name: String, type: Class<*>): Any? = try {
            Native.loadLibrary(name, type)
        } catch (_: Throwable) {
            null
        }

        fun guid(iid: String): Memory {
            val parts = iid.split("-")
            val mem = Memory(16)
            mem.setInt(0, java.lang.Long.parseLong(parts[0], 16).toInt())
            mem.setShort(4, Integer.parseInt(parts[1], 16).toShort())
            mem.setShort(6, Integer.parseInt(parts[2], 16).toShort())
            val tail = parts[3] + parts[4]
            for (i in 0 until 8) {
                mem.setByte((8 + i).toLong(), Integer.parseInt(tail.substring(i * 2, i * 2 + 2), 16).toByte())
            }
            return mem
        }

        fun hstring(value: String): Pointer? {
            val bytes = value.toByteArray(Charsets.UTF_16LE)
            val buf = Memory(bytes.size.toLong() + 2L)
            buf.write(0, bytes, 0, bytes.size)
            val out = PointerByReference()
            val hr = combase?.WindowsCreateString(buf, value.length, out) ?: return null
            if (hr < 0) return null
            return out.value
        }

        fun callInt(obj: Pointer, index: Int, vararg args: Any?): Int {
            val full = arrayOfNulls<Any?>(args.size + 1)
            full[0] = obj
            System.arraycopy(args, 0, full, 1, args.size)
            val slot = obj.getPointer(0).getPointer(index.toLong() * Native.POINTER_SIZE)
            val fn = if (Native.POINTER_SIZE == 8) Function.getFunction(slot)
            else Function.getFunction(slot, Function.ALT_CONVENTION)
            return fn.invokeInt(full)
        }

        fun callVoid(obj: Pointer, index: Int, vararg args: Any?) {
            val full = arrayOfNulls<Any?>(args.size + 1)
            full[0] = obj
            System.arraycopy(args, 0, full, 1, args.size)
            val slot = obj.getPointer(0).getPointer(index.toLong() * Native.POINTER_SIZE)
            val fn = if (Native.POINTER_SIZE == 8) Function.getFunction(slot)
            else Function.getFunction(slot, Function.ALT_CONVENTION)
            fn.invokeVoid(full)
        }

        fun qi(obj: Pointer, iid: String): Pointer? {
            val out = Memory(ptrSize)
            val hr = callInt(obj, 0 /* QueryInterface */, guid(iid), out)
            if (hr < 0) return null
            return out.getPointer(0)
        }

        fun release(obj: Pointer?) {
            if (obj == null) return
            try { callInt(obj, 2 /* Release */) } catch (_: Throwable) {}
        }
    }
}
