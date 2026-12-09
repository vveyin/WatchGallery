package com.watchgallery.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import com.watchgallery.app.ui.BlurBackdrop
import com.watchgallery.app.ui.GalleryViewModel
import com.watchgallery.app.util.CrashLogger

/**
 * 必须在任何 Activity / ViewModel 创建之前安装崩溃捕获。
 *
 * 多 Activity 结构：相册、大图、编辑、视频、更新、最近删除、隐私各是一屏 Activity，
 * 右划由系统 swipe-to-dismiss 结束当前 Activity 自然露出下层。所有屏共享同一个
 * [viewModel]（Application 级单例）——数据、表冠事件流、导航参数全部走它，
 * 避免跨 Activity 用 Intent 序列化 Uri/Painter。
 */
class WatchGalleryApp : Application(), ImageLoaderFactory {
    /** 全应用唯一的 ViewModel，所有 Activity 共用 */
    val viewModel: GalleryViewModel by lazy { GalleryViewModel(this) }

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        CrashLogger.logStart(this)
        // 毛玻璃背景的 RenderScript 需要 applicationContext（后台线程复用实例）
        BlurBackdrop.appContext = this
    }

    /**
     * 全局图片加载器：注册动图解码器。
     *
     * Coil 默认只解第一帧（GIF 在相册里就是一张静态图），加上这两个之后
     * 大图页的 GIF 会自己动起来；列表里要不要动由请求上的 `decoderFactory` 决定
     * （设置里的「列表显示动图」）。
     *
     * - `ImageDecoderDecoder` 走系统 `AnimatedImageDrawable`（API 28+，目标机 Android 11）；
     * - `GifDecoder` 兜底老系统。
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components {
                add(ImageDecoderDecoder.Factory())
                add(GifDecoder.Factory())
            }
            .crossfade(false)
            .build()
}
