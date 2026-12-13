package com.watchgallery.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.renderscript.Allocation
import android.renderscript.Element
import android.renderscript.RenderScript
import android.renderscript.ScriptIntrinsicBlur
import android.view.PixelCopy
import android.view.Window
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.coroutines.resume
import java.util.concurrent.Executors

/**
 * 模糊背景（毛玻璃）—— 与 f-x 同一套思路：**抓一张静态图，糊好，之后每次只画这张图**。
 *
 * 为什么不实时模糊：
 *  - 手表 GPU 弱，整屏 RenderEffect 每帧都要离屏渲染 + 卷积，滚动抽屉时必掉帧；
 *  - Android 11（API 30）及以下根本没有 `RenderEffect`，实时模糊做不出来；
 *  - 用户是单指操作，抽屉静止时背景本来就不该变，「静态刷新」不会穿帮。
 *
 * 刷新时机（与 f-x 一致）：
 *  1. 抽屉手指按下（还没开始移动）→ 抓一帧，此时抽屉还在屏幕外，拍到的是干净底层；
 *  2. 抽屉滑动松手后 100ms → 再抓一帧，把落位后的画面固化下来；
 *  3. 抓图 / 模糊期间不重复受理，来新请求只记一个 pending，做完再补一帧。
 *
 * 【两条独立通道】历史 bug：设置/最近删除与看图抽屉共用一张全局图，从最近删除进看图时
 * 看图抓走了当前大图并发布到全局，退出后设置/最近删除的背景就变成了那张大图。现在按
 * [Channel] 分存：gallery（设置 + 最近删除 + 更新页）与 viewer（看图/编辑抽屉）各有各的
 * 图、代次、抓图状态与「抽屉遮挡」门，彼此完全隔离，互不覆盖。
 *
 * 拍到的画面里难免带上界面浮层（保存按钮、把手），但一律会缩到 1/[DOWNSCALE] 再重度模糊，
 * 只剩大色块；而且抽屉面板本身会盖住底部那块，所以看不出残影。
 */
object BlurBackdrop {

    /** 背景通道：gallery = 相册/设置/最近删除；viewer = 看图/编辑。各自抓图、各自渲染。 */
    enum class Channel { GALLERY, VIEWER, SETTINGS }

    /** 截图的缩小倍数：越小越快、越糊。手表 400px 屏 → 133px 小图。 */
    private const val DOWNSCALE = 3

    /** 模糊半径（作用在缩小后的图上），上限 25（ScriptIntrinsicBlur 的硬限制）。 */
    private const val RADIUS = 22f

    /** 每条通道各自的状态：糊好的图、代次、抓图状态、遮挡门等，彻底隔离。 */
    private class Slot {
        var image by mutableStateOf<ImageBitmap?>(null)
            private set
        var generation by mutableIntStateOf(0)
            private set
        var refreshing = false
        var pending = false
        var covered = false
        /** 背景内容变了但此刻被抽屉盖着、抓不到干净帧：记一笔，露出后立刻补抓。 */
        var dirty = false
        var pendingRefresh: Runnable? = null
        var lastWindow: java.lang.ref.WeakReference<Window>? = null
        fun publish(img: ImageBitmap) { image = img; generation++ }
    }

    private val slots = mapOf(
        Channel.GALLERY to Slot(),
        Channel.VIEWER to Slot(),
        // 设置界面自己那张：二级菜单拿它做毛玻璃底（糊的是一级菜单，不是相册）
        Channel.SETTINGS to Slot()
    )
    private fun slot(c: Channel) = slots.getValue(c)

    /** 取某条通道当前的糊图（供 BlurBand 读取）。 */
    fun imageOf(c: Channel): ImageBitmap? = slot(c).image

    /** 取某条通道的代次（调试/动画用）。 */
    fun generationOf(c: Channel): Int = slot(c).generation

    /** 兼容旧调用：默认仍指 gallery 通道那张（更新页 / 诊断用）。 */
    val image: ImageBitmap? get() = imageOf(Channel.GALLERY)

    /** 是否有任一通道正在抓图（诊断用，不影响界面）。 */
    var lastError: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "backdrop-blur").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    private var rs: RenderScript? = null

    /**
     * 抓当前窗口的一帧并糊掉。
     *
     * 必须在抽屉**还没盖上来**的时候调用：PixelCopy 拍的是窗口已合成的那一帧，
     * 抽屉一旦入画就会被一起糊进背景（残影）。
     */
    fun capture(window: Window, channel: Channel = Channel.GALLERY) {
        val s = slot(channel)
        // 抽屉在画面上（或正在滑进来/滑出去）→ 这一帧一定不干净，直接丢掉
        if (s.covered) return
        if (s.refreshing) {
            s.pending = true
            return
        }
        val decor = window.decorView
        val w = decor.width
        val h = decor.height
        if (w <= 0 || h <= 0) return

        val bw = (w / DOWNSCALE).coerceAtLeast(1)
        val bh = (h / DOWNSCALE).coerceAtLeast(1)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // ⚠️ PixelCopy 要求**目标位图与 srcRect 尺寸严格一致**，不等就直接回调
            // ERROR_DESTINATION_INVALID —— 以前这里传的是缩小 3 倍的位图 + 全屏 srcRect，
            // 于是每一帧都被系统拒收、图永远是 null，界面上只是一层深灰纯色（「没有毛玻璃」）。
            // 现在按全尺寸接帧，缩放在后台线程做。
            val full = runCatching {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            }.getOrNull()
            if (full == null) {
                s.refreshing = false
                return
            }
            s.refreshing = true
            s.lastWindow = java.lang.ref.WeakReference(window)
            val posted = runCatching {
                PixelCopy.request(
                    window,
                    Rect(0, 0, w, h),
                    full,
                    { result ->
                        if (result == PixelCopy.SUCCESS) {
                            blurAndPublish(full, channel, bw, bh)
                        } else {
                            full.recycle()
                            finish(BitmapFailure("PixelCopy result=$result"), channel)
                        }
                    },
                    Handler(Looper.getMainLooper())
                )
            }
            if (posted.isFailure) {
                full.recycle()
                finish(BitmapFailure(posted.exceptionOrNull()?.message ?: "PixelCopy 失败"), channel)
            }
        } else {
            // API 24/25 没有 PixelCopy：直接让 DecorView 画到软件位图（在主线程，几十毫秒）。
            // 这里可以一开始就画到缩小图上，canvas 自己带缩放。
            val bitmap = runCatching {
                Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            }.getOrNull()
            if (bitmap == null) {
                s.refreshing = false
                return
            }
            s.refreshing = true
            s.lastWindow = java.lang.ref.WeakReference(window)
            val ok = runCatching {
                val canvas = android.graphics.Canvas(bitmap)
                canvas.scale(1f / DOWNSCALE, 1f / DOWNSCALE)
                decor.draw(canvas)
            }.isSuccess
            if (ok) blurAndPublish(bitmap, channel) else finish(BitmapFailure("draw 失败"), channel)
        }
    }

    /**
     * 开关「抽屉可见」这道门。关（true）时同时撤销排队的刷新。
     *
     * 打开抽屉、拖动中、抽屉停在任意一档 —— 都要关门；
     * 抽屉滑出屏幕之后才开（false），这时拍到的才是干净底层。
     */
    fun setCovered(value: Boolean, channel: Channel = Channel.GALLERY) {
        val s = slot(channel)
        s.covered = value
        if (value) {
            s.pendingRefresh?.let { main.removeCallbacks(it) }
            s.pendingRefresh = null
        } else if (s.dirty) {
            // 抽屉刚收起、画面重新干净：把之前欠下的那帧补上。
            // 必须清标记再抓，且延迟一点等抽屉动画位移结束，避免抓到残留面板。
            s.dirty = false
            s.lastWindow?.get()?.let { refreshSoon(it, 120, channel) }
        }
    }

    /**
     * 「底层画面变了，背景要刷新」的通用入口。
     *
     * 与 [refreshSoon] 的区别：本方法不要求调用方保证当前画面干净——
     *  - 若该通道此刻没被抽屉盖住：立即（短延时）抓一帧；
     *  - 若正被抽屉盖着（覆盖不了干净帧）：只记一个 [dirty]，等抽屉收起时
     *    [setCovered] 会自动补抓。这样设置里改排序/显示方式、看图里旋转/回原
     *    这类「抽屉还开着但底层已变」的操作，也能在抽屉收起后立刻看到新背景。
     */
    fun requestRefresh(channel: Channel = Channel.GALLERY) {
        val s = slot(channel)
        if (s.covered) {
            s.dirty = true
            return
        }
        s.lastWindow?.get()?.let { refreshSoon(it, 100, channel) }
    }

    /** 延时刷新。同一通道、同一时刻只保留最后一个请求，避免连拖时排一长串抓图。 */
    fun refreshSoon(window: Window, delayMs: Long = 100L, channel: Channel = Channel.GALLERY) {
        val s = slot(channel)
        s.pendingRefresh?.let { main.removeCallbacks(it) }
        val ref = java.lang.ref.WeakReference(window)
        val task = Runnable {
            s.pendingRefresh = null
            ref.get()?.let { capture(it, channel) }
        }
        s.pendingRefresh = task
        main.postDelayed(task, delayMs)
    }

    /**
     * 后台线程：先缩到 [DOWNSCALE] 分之一（渲染分辨率足够，糊完只剩色块），再糊、再发布。
     * [targetW]/[targetH] 为 0 表示传进来的已经是缩小图（旧 API 那条路径）。
     */
    private fun blurAndPublish(source: Bitmap, channel: Channel, targetW: Int = 0, targetH: Int = 0) {
        worker.execute {
            val small = if (targetW > 0 && targetH > 0 &&
                (source.width != targetW || source.height != targetH)
            ) runCatching { Bitmap.createScaledBitmap(source, targetW, targetH, true) }
                .getOrDefault(source) else source
            val out = runCatching { renderScriptBlur(small) }
                .getOrElse { runCatching { stackBlur(small, 10) }.getOrElse { small } }
            val img = runCatching { out.asImageBitmap() }.getOrNull()
            if (small !== source) runCatching { source.recycle() }
            main.post {
                if (img != null) {
                    slot(channel).publish(img)
                    lastError = null
                }
                finish(null, channel)
            }
        }
    }

    private fun finish(error: BitmapFailure?, channel: Channel) {
        if (error != null) lastError = error.message
        val s = slot(channel)
        s.refreshing = false
        if (s.pending) {
            s.pending = false
            val win = s.lastWindow?.get()
            if (win != null) main.postDelayed({ capture(win, channel) }, 40)
        }
    }

    private class BitmapFailure(message: String) : Exception(message)

    /** RenderScript 高斯模糊：Android 11 及以下唯一稳定可用的硬件模糊通道。 */
    @Suppress("DEPRECATION")
    private fun renderScriptBlur(bitmap: Bitmap): Bitmap {
        val context = appContext ?: throw BitmapFailure("no context")
        val script = rs ?: RenderScript.create(context).also { rs = it }
        val input = Allocation.createFromBitmap(script, bitmap)
        val output = Allocation.createTyped(script, input.type)
        val blur = ScriptIntrinsicBlur.create(script, Element.U8_4(script))
        blur.setRadius(RADIUS.coerceIn(0.1f, 25f))
        blur.setInput(input)
        blur.forEach(output)
        output.copyTo(bitmap)
        input.destroy()
        output.destroy()
        blur.destroy()
        return bitmap
    }

    /**
     * 纯 Kotlin 的盒式模糊兜底：极少数设备没有可用的 RenderScript 驱动，
     * 或 RenderScript 初始化抛异常时用。小图上三次盒模糊已经足够柔。
     */
    private fun stackBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val r = radius.coerceAtLeast(1)
        repeat(3) {
            boxBlurPass(pixels, w, h, r)
            boxBlurPass(pixels, w, h, r)
        }
        src.setPixels(pixels, 0, w, 0, 0, w, h)
        return src
    }

    private fun boxBlurPass(pixels: IntArray, w: Int, h: Int, radius: Int) {
        val tmp = IntArray(pixels.size)
        // 横向
        for (y in 0 until h) {
            var sumR = 0; var sumG = 0; var sumB = 0
            val base = y * w
            for (i in -radius..radius) {
                val x = i.coerceIn(0, w - 1)
                val c = pixels[base + x]
                sumR += (c shr 16) and 0xFF
                sumG += (c shr 8) and 0xFF
                sumB += c and 0xFF
            }
            val div = radius * 2 + 1
            for (x in 0 until w) {
                tmp[base + x] = (0xFF shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                val outX = (x - radius).coerceIn(0, w - 1)
                val inX = (x + radius + 1).coerceIn(0, w - 1)
                val co = pixels[base + outX]
                val ci = pixels[base + inX]
                sumR += ((ci shr 16) and 0xFF) - ((co shr 16) and 0xFF)
                sumG += ((ci shr 8) and 0xFF) - ((co shr 8) and 0xFF)
                sumB += (ci and 0xFF) - (co and 0xFF)
            }
        }
        // 纵向
        for (x in 0 until w) {
            var sumR = 0; var sumG = 0; var sumB = 0
            for (i in -radius..radius) {
                val y = i.coerceIn(0, h - 1)
                val c = tmp[y * w + x]
                sumR += (c shr 16) and 0xFF
                sumG += (c shr 8) and 0xFF
                sumB += c and 0xFF
            }
            val div = radius * 2 + 1
            for (y in 0 until h) {
                pixels[y * w + x] = (0xFF shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                val outY = (y - radius).coerceIn(0, h - 1)
                val inY = (y + radius + 1).coerceIn(0, h - 1)
                val co = tmp[outY * w + x]
                val ci = tmp[inY * w + x]
                sumR += ((ci shr 16) and 0xFF) - ((co shr 16) and 0xFF)
                sumG += ((ci shr 8) and 0xFF) - ((co shr 8) and 0xFF)
                sumB += (ci and 0xFF) - (co and 0xFF)
            }
        }
    }

    /**
     * 合成一张「与屏幕完全等价」的图再模糊：黑底 + 按图片**实际显示的矩形**把图放进去。
     *
     * 编辑页不能直接糊原图：原图会按自己的比例铺满，而上层图片是按「圆内最大矩形」
     * 居中显示的，两者大小/位置对不上，抽屉背景里的画面就像另外一张图。
     * 按屏幕坐标合成后，糊出来的背景与上面的图片严丝合缝，抽屉滑到哪儿都对得齐。
     *
     * @param dst 图片在屏幕上的矩形（px，整屏坐标系）
     */
    suspend fun blurScreenAsync(
        src: Bitmap,
        screenW: Int,
        screenH: Int,
        dst: android.graphics.RectF
    ): ImageBitmap? = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        worker.execute {
            val out = runCatching {
                val w = (screenW / DOWNSCALE).coerceAtLeast(16)
                val h = (screenH / DOWNSCALE).coerceAtLeast(16)
                val composed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(composed)
                canvas.drawColor(android.graphics.Color.BLACK)
                val k = w.toFloat() / screenW.coerceAtLeast(1).toFloat()
                canvas.drawBitmap(
                    src,
                    null,
                    android.graphics.RectF(dst.left * k, dst.top * k, dst.right * k, dst.bottom * k),
                    android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                )
                val blurred = runCatching { renderScriptBlur(composed) }
                    .getOrElse { runCatching { stackBlur(composed, 8) }.getOrElse { composed } }
                blurred.asImageBitmap()
            }.getOrNull()
            cont.resume(out)
        }
    }

    /**
     * 按「当前照片 + 旋转角」重合成一张糊背景并直接发布到指定通道，**绕开抓屏门**。
     *
     * 用途：大图抽屉里点「旋转 / 回原」时抽屉是展开的（covered=true），capture 会被拒，
     * 但背景里的那张图必须立刻跟着转。这里不抓屏，直接用 Coil 解码这张照片的小图，
     * 按 ContentScale.Fit + 旋转角算它在屏幕上的矩形，复用 [blurScreenAsync] 合成再发布。
     * 因为是异步生成、结果直接写 image，抽屉面板不会被糊进去。
     *
     * @param rotationDeg 顺时针旋转角（0/90/180/270）
     */
    fun refreshViewerWithRotation(
        context: Context,
        uri: Uri,
        screenW: Int,
        screenH: Int,
        rotationDeg: Float
    ) {
        val app = appContext ?: context.applicationContext
        // 后台解码 + 合成 + 模糊，结果直接写 image（不经抓屏，不受 covered 门限制）
        worker.execute {
            runCatching {
                // BitmapFactory 两步法：先读边界，按屏幕尺寸算采样率，避免大图 OOM
                val target = screenW.coerceAtLeast(64)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                app.contentResolver.openInputStream(uri)?.use {
                    android.graphics.BitmapFactory.decodeStream(it, null, bounds)
                }
                var sample = 1
                val side = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                while (side / (sample * 2) >= target) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val raw = app.contentResolver.openInputStream(uri)?.use {
                    android.graphics.BitmapFactory.decodeStream(it, null, opts)
                } ?: return@runCatching null
                blurRotatedSync(raw, screenW, screenH, rotationDeg)
            }.getOrNull()?.let { img ->
                main.post { slot(Channel.VIEWER).publish(img) }
            }
        }
    }

    /**
     * 把源图按「ContentScale.Fit + 旋转角」铺到整屏黑底再模糊。
     * 旋转用 Matrix 围绕图片中心做，和查看大图的 rotationZ（TransformOrigin 0.5,0.5）一致。
     */
    private fun blurRotatedSync(
        src: Bitmap,
        screenW: Int,
        screenH: Int,
        rotationDeg: Float
    ): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
        val w = (screenW / DOWNSCALE).coerceAtLeast(16)
        val h = (screenH / DOWNSCALE).coerceAtLeast(16)
        val composed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(composed)
        canvas.drawColor(android.graphics.Color.BLACK)
        val quarter = ((rotationDeg % 360f) + 360f) % 360f

        // 1) 先把源图按旋转角旋正（围绕中心），得到朝向正确的图
        val rot = android.graphics.Matrix().apply {
            setRotate(quarter, src.width / 2f, src.height / 2f)
        }
        val oriented = Bitmap.createBitmap(src, 0, 0, src.width, src.height, rot, true)
        // 2) 再把朝向正确的图按 Fit 居中画到小尺寸合成图（等价 ContentScale.Fit）
        val k = w.toFloat() / screenW.coerceAtLeast(1).toFloat()
        val fit = minOf(
            screenW.toFloat() / oriented.width.coerceAtLeast(1),
            screenH.toFloat() / oriented.height.coerceAtLeast(1)
        )
        val dw = oriented.width * fit * k
        val dh = oriented.height * fit * k
        val dst = android.graphics.RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
        canvas.drawBitmap(
            oriented, null, dst,
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        )
        val blurred = runCatching { renderScriptBlur(composed) }
            .getOrElse { runCatching { stackBlur(composed, 8) }.getOrElse { composed } }
        blurred.asImageBitmap()
    }.getOrNull()

    /** 由 App 启动时注入 applicationContext（避免每张图都问一遍）。 */
    var appContext: Context? = null
        internal set
}

/**
 * 抽屉背板 —— **固定铺在屏幕底层的静态模糊图**，不跟抽屉一起移动。
 *
 * 和 f-x 一样的分层：底层永远是那张糊好的整屏图，抽屉面板（透明玻璃）从下往上滑，
 * 滑到哪儿就把哪一块背景「揭开」。所以拖动时背景里的色块是钉死的，只有覆盖范围在变，
 * 观感是「玻璃板在图片上移动」，而不是「一张背景图跟着面板一起升起来」。
 *
 * 实现上不做布局高度抖动：整屏画一次，用 [clipPath] 只保留底部 [heightPx] 那一段，
 * 图本身按整屏尺寸、底边对齐，因此可见区域的像素坐标恒定不动。
 *
 * @param heightPx 抽屉当前露出的高度（px），0 表示完全不显示。
 *        用 lambda 而不是 Float：抽屉位移每帧都在变，如果在组合阶段读它，
 *        整棵子树（设置列表 / 工具行）都会跟着每帧重组；放进绘制阶段读，
 *        就只会让这块 Canvas 重绘。
 * @param image 用哪张糊好的图；为 null 时按 [channel] 取对应通道那张（gallery=相册/设置，viewer=看图）
 * @param channel 取哪条通道的糊图；看图抽屉传 [BlurBackdrop.Channel.VIEWER] 与相册隔离
 * @param cornerRadiusPx 顶部圆角，与抽屉面板保持一致，否则圆角外会漏出底图
 */
@Composable
fun BlurBand(
    heightPx: () -> Float,
    modifier: Modifier = Modifier,
    image: ImageBitmap? = null,
    dim: Float = 0.35f,
    cornerRadiusPx: Float = 0f,
    fallback: androidx.compose.ui.graphics.Color? = null,
    /** 背景色覆盖：传它则整块背板铺纯色（关闭模糊时用）；为 null 走模糊图/兜底色。
     *  与 [dim] 互不冲突——纯色模式跳过模糊图，也跳过压暗。 */
    solidColor: androidx.compose.ui.graphics.Color? = null,
    channel: BlurBackdrop.Channel = BlurBackdrop.Channel.GALLERY
) {
    val scrim = MaterialTheme.colorScheme.background.copy(alpha = dim)
    val fallbackColor = fallback ?: MaterialTheme.colorScheme.background
    val bandImage = image ?: BlurBackdrop.imageOf(channel)

    Canvas(modifier.fillMaxSize()) {
        val h = heightPx().coerceAtLeast(0f)
        if (h < 1f) return@Canvas
        val top = size.height - h
        val clip = Path().apply {
            addRoundRect(
                RoundRect(
                    left = 0f,
                    top = top,
                    right = size.width,
                    bottom = size.height,
                    topLeftCornerRadius = CornerRadius(cornerRadiusPx),
                    topRightCornerRadius = CornerRadius(cornerRadiusPx)
                )
            )
        }
        clipPath(clip) {
            val solid = solidColor
            when {
                solid != null -> {
                    // 纯色背板（关闭模糊）：整块铺满，不受模糊图/压暗影响。
                    // 刻意与 BlurBand 同一块 Canvas、同一套高度裁剪，保持「背板恒定、只露抽屉盖住那块」的语义。
                    drawRect(solid, topLeft = Offset(0f, top), size = Size(size.width, h))
                }
                bandImage != null -> {
                    // 这张 Canvas 永远铺满整屏，直接把整屏图铺上去：
                    // 像素坐标与屏幕一一对应，抽屉揭开到哪儿都严丝合缝。
                    drawImage(
                        image = bandImage,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(bandImage.width, bandImage.height),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
                    )
                    // 压暗：让面板上的文字/图标有对比度
                    drawRect(scrim, topLeft = Offset(0f, top), size = Size(size.width, h))
                }
                else -> {
                    drawRect(fallbackColor, topLeft = Offset(0f, top), size = Size(size.width, h))
                }
            }
        }
    }
}

/** 从 Context 链里找 Activity（LocalView.context 常被包了主题壳）。 */
fun Context.findHostActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
