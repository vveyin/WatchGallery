package com.watchgallery.app.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * 安装包导出器 —— 把应用内下载好的 APK 复制到系统 Download 文件夹。
 *
 * 为什么需要它：更新包默认躺在 `filesDir/watchgallery_update.apk`，应用不卸就一直在。
 * 用户想自己拿这个包（比如传到电脑上、给别人装），就得能导出到一个系统里能看见的位置。
 *
 * 两条路：
 *  - Android 10（API 29）起：走 MediaStore.Downloads 写入。不需要任何权限，
 *    文件直接出现在文件管理器的「Download」里；
 *  - Android 9 及以下：直接写公共 Download 目录，需要 WRITE_EXTERNAL_STORAGE。
 *
 * 导出的是副本，应用内那份原封不动 —— 清不清由用户在设置里自己决定。
 */
object ApkExporter {

    const val MIME_APK = "application/vnd.android.package-archive"

    /**
     * 导出到 Download 文件夹。
     *
     * @param displayName 目标文件名（一般用服务器上的原始文件名）
     * @return 成功时返回给用户看的位置（形如 `Download/WatchGallery_v0138_self.apk`）
     */
    fun exportToDownloads(
        context: Context,
        apk: File,
        displayName: String
    ): Result<String> = runCatching {
        if (!apk.exists()) throw Exception("没有可导出的安装包")
        val wanted = displayName.ifBlank { apk.name }
        val savedName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            exportViaMediaStore(context, apk, wanted)
        } else {
            exportLegacy(apk, wanted)
        }
        "Download/$savedName"
    }

    /** Android 10+：MediaStore.Downloads 插入 + 写流，无需权限 */
    private fun exportViaMediaStore(context: Context, apk: File, displayName: String): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, MIME_APK)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            // 先挂起：写完再置 0，避免文件管理器和下载扫描器看到半个包
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("无法在 Download 目录创建文件")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                apk.inputStream().use { it.copyTo(out) }
            } ?: throw Exception("无法写入 Download 目录")
        } catch (e: Exception) {
            // 写失败要删掉占位，否则 Download 里会留一个 0 字节的坏文件
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }

        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)

        // 同名文件 MediaStore 会自动改名（xxx (1).apk），提示里要报实际落地的名字
        var actual = displayName
        runCatching {
            resolver.query(
                uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) actual = c.getString(0) ?: displayName
            }
        }
        return actual
    }

    /** Android 9 及以下：直接写公共 Download 目录 */
    @Suppress("DEPRECATION")
    private fun exportLegacy(apk: File, displayName: String): String {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) throw Exception("无法创建 Download 目录")
        val target = File(dir, displayName)
        apk.inputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target.name
    }
}
