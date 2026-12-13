package com.watchgallery.app.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/** 一张图片的信息 */
data class Photo(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val dateAdded: Long,
    val width: Int,
    val height: Int,
    val bucketName: String,
    val mimeType: String,
    val size: Long,
    /**
     * 所在文件夹的规范化路径：相对存储根、无首尾斜杠，如 `Pictures/Watch`。
     * 存储根目录下的照片为空串；应用内导入的照片为 [IMPORTED_FOLDER]。
     */
    val folderPath: String = "",
    /** 是否为视频（图片与视频共用同一数据模型，便于统一列表 / 文件夹 / 大图浏览） */
    val isVideo: Boolean = false,
    /** 视频时长（毫秒），图片为 0 */
    val durationMs: Long = 0L
) {
    val isLandscape: Boolean get() = width > height

    /** 文件夹显示名（路径最后一段） */
    val folderName: String
        get() = folderPath.substringAfterLast('/').ifBlank { "根目录" }

    companion object {
        const val IMPORTED_FOLDER = "已导入"
    }
}

/**
 * 一个「自己直接含有图片」的文件夹（文件夹视图里的一条）。
 *
 * 只有直接含图片的文件夹才会成为条目：中间层目录（自己没图片、只有子目录）会被压掉，
 * 子目录因此自然「拆出来」和父目录并列显示，符合「父目录里既有图片又有子目录时只显示图片」。
 */
data class FolderEntry(
    val path: String,
    val name: String,
    val parentPath: String,
    val photos: List<Photo>
) {
    val count: Int get() = photos.size
    /** 封面优先用图片（Coil 解不了视频 uri）；纯视频文件夹返回 null，列表里显示文件夹图标 */
    val cover: Photo? get() = photos.firstOrNull { !it.isVideo }
    /** 整个文件夹都是视频（用于副标题显示「N 个视频」而不是「N 张」） */
    val isVideoOnly: Boolean get() = photos.isNotEmpty() && photos.all { it.isVideo }
}

/** 把照片按文件夹分组，只保留「直接有图片」的文件夹 */
fun buildFolders(photos: List<Photo>): List<FolderEntry> =
    photos.groupBy { it.folderPath }
        .map { (path, list) ->
            val segs = path.split('/').filter { it.isNotBlank() }
            FolderEntry(
                path = path,
                name = segs.lastOrNull() ?: "根目录",
                parentPath = segs.dropLast(1).joinToString("/"),
                photos = list
            )
        }
        .sortedWith(compareByDescending<FolderEntry> { it.count }.thenBy { it.path })

/** 该文件夹（含所有子目录）是否被隐藏 */
fun isFolderHidden(path: String, hidden: Set<String>): Boolean {
    if (hidden.isEmpty()) return false
    var p = path
    while (true) {
        if (p in hidden) return true
        val i = p.lastIndexOf('/')
        if (i < 0) break
        p = p.substring(0, i)
    }
    return "" in hidden
}

/** 相册分组 */
data class Album(
    val name: String,
    val photos: List<Photo>
) {
    val cover: Photo? get() = photos.firstOrNull()
}

/** 扫描过程的可诊断信息 —— 出问题时直接展示给用户，避免"空白页无解释" */
data class ScanReport(
    val sdk: Int = 0,
    val permissionGranted: Boolean = false,
    val imagesRows: Int = 0,
    val filesRows: Int = 0,
    val videosRows: Int = 0,
    val dirHits: Int = 0,
    val importedCount: Int = 0,
    val scanTriggered: Boolean = false,
    /** 最后一道去重合并掉的重复条目数（同一张图被系统登记了多次） */
    val dupMerged: Int = 0,
    val roots: List<String> = emptyList(),
    val errors: List<String> = emptyList()
) {
    val summary: String
        get() = "系统 Android $sdk · 权限${if (permissionGranted) "已授予" else "未授予"}\n" +
                "媒体库 $imagesRows 条 · 文件表 $filesRows 条 · 视频 $videosRows 条\n" +
                "目录扫描 $dirHits 张 · 已导入 $importedCount 张 · 合并重复 $dupMerged 张"
}

data class ScanResult(val photos: List<Photo>, val report: ScanReport)

/** 重命名的三种结局：成功 / 需要系统授权 / 失败 */
sealed class RenameOutcome {
    data object Ok : RenameOutcome()
    class NeedPermission(val sender: IntentSender) : RenameOutcome()
    data object Failed : RenameOutcome()
}

/**
 * 媒体库仓库 —— 通过 MediaStore 扫描设备上的图片，对标手机相册的数据源。
 *
 * 手表 ROM 的媒体索引普遍不可靠（用 adb push 或者某些同步工具塞进去的照片
 * 根本不会进 MediaStore），所以这里做成多级兜底：
 *   1. 各外部存储卷的 images 表
 *   2. files 表按 media_type=IMAGE 再查一遍（部分 ROM 只往这张表里写）
 *   3. 若还是 0 条 → 主动触发系统媒体扫描（MediaProvider 是系统进程，能读到我们读不到的目录），
 *      扫完再查一遍
 *   4. 目录直扫（Android 10 及以下 / 有全盘权限时有效）
 *   5. 应用内"导入"目录（用户通过系统文件选择器手动导入的照片，一定读得到）
 */
class MediaRepository(private val context: Context) {

    private val importedDir: File
        get() = File(context.filesDir, "imported").apply { if (!exists()) mkdirs() }

    /**
     * 应用内创建文件夹：按名字在 Pictures 下建目录，返回规范化相对路径（如 `Pictures/旅行`）。
     *
     * 物理目录创建只是 best-effort：手表 ROM 的 scoped storage 可能拒绝直接写公共目录。
     * 文件夹条目本身由 SharedPreferences 记录（见 GalleryViewModel.userFolders），
     * 所以即使这里失败，列表里依然能显示 / 删除这个文件夹。
     */
    fun createUserFolderDir(name: String): String? {
        val safe = name.trim().replace('/', '_').replace('\\', '_').trim('.')
        if (safe.isBlank()) return null
        val rel = "Pictures/$safe"
        runCatching {
            val dir = File(Environment.getExternalStorageDirectory(), rel)
            if (!dir.exists()) dir.mkdirs()
        }
        return rel
    }

    /** 删除应用内创建的目录（best-effort）。非空目录 delete() 会失败，正好保护里面有照片的情况。 */
    fun deleteUserFolderDir(path: String) {
        runCatching {
            val dir = File(Environment.getExternalStorageDirectory(), path)
            if (dir.exists() && dir.isDirectory) dir.delete()
        }
    }

    /**
     * 重命名应用内创建的目录（best-effort），返回新的相对路径。
     *
     * 目录本身在 scoped storage 下可能改不动（ROM 拒绝），此时条目记录仍然会改名 ——
     * 用户看到的是「文件夹换了名字，照片按新路径找不到就暂时消失」，比直接报错更糟，
     * 所以这里只有在旧目录不存在（从来没建成过，纯记录型空文件夹）或改成功时才返回新路径。
     */
    fun renameUserFolderDir(path: String, newName: String): String? {
        val safe = newName.trim().replace('/', '_').replace('\\', '_').trim('.')
        if (safe.isBlank()) return null
        val parent = path.substringBeforeLast('/', "")
        val newRel = if (parent.isBlank()) safe else "$parent/$safe"
        if (newRel == path) return path
        val oldDir = File(Environment.getExternalStorageDirectory(), path)
        val newDir = File(Environment.getExternalStorageDirectory(), newRel)
        if (newDir.exists()) return null
        return if (!oldDir.exists()) {
            // 记录型空文件夹：目录从没建成，只改记录
            newRel
        } else if (oldDir.renameTo(newDir)) {
            newRel
        } else {
            null
        }
    }

    suspend fun scan(): ScanResult = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        val collected = LinkedHashMap<String, Photo>()
        // 图片与视频的 MediaStore _ID 来自不同表，可能撞号；按「类型:id」命名空间去重，
        // 否则一张 id=5 的图片会把 id=5 的视频顶掉。uri 仍做第一重去重。
        val usedIds = HashSet<String>()
        // 「名称 + 大小」去重键：同一文件可能同时以 content://（MediaStore 索引）
        // 和 file://（应用导入目录直扫）出现，uri 与 id 都不同，前面的去重挡不住。
        val usedNames = HashSet<String>()
        var imagesRows = 0
        var filesRows = 0
        var videosRows = 0
        var dirHits = 0

        fun addAll(list: List<Photo>) {
            list.forEach { photo ->
                // 双重去重：uri 相同（同一条目被多卷查到）或「类型:id」相同（跨卷同 _ID）都跳过。
                // 只按 uri 去重时，两张 uri 不同但 _ID 相同的照片会让 Compose 的
                // key 重复，直接抛 IllegalArgumentException 崩溃（v0.8 实测）。
                if (collected.containsKey(photo.uri.toString())) return@forEach
                val idKey = "${if (photo.isVideo) "v" else "i"}:${photo.id}"
                if (!usedIds.add(idKey)) return@forEach
                // 再按「名称 + 大小」挡一次 content:// / file:// 双份：只对 file:// 生效，
                // content:// 全部保留，避免误杀不同目录下的同名图片。
                val nameKey = "${photo.displayName}:${photo.size}"
                if (photo.uri.scheme == "file") {
                    if (!usedNames.add(nameKey)) return@forEach
                } else {
                    usedNames.add(nameKey)
                }
                collected[photo.uri.toString()] = photo
            }
        }

        // 1) images 表（逐卷）
        val images = queryImages(errors).also { imagesRows = it.size }
        addAll(images)

        // 1b) video 表（逐卷）：视频单独一张表，和图片合并进同一列表
        val videos = queryVideos(errors).also { videosRows = it.size }
        addAll(videos)

        // 2) files 表兜底：图片、视频各自在没有任何命中时才查（部分 ROM 只维护 files 表）
        if (collected.none { !it.value.isVideo }) {
            val files = queryFilesTable(errors).also { filesRows = it.size }
            addAll(files)
        }
        if (collected.none { it.value.isVideo }) {
            val files = queryVideoFilesTable(errors).also { videosRows = maxOf(videosRows, it.size) }
            addAll(files)
        }

        // 3) 仍然为空 → 主动让系统重新索引常见目录，然后重查
        var scanTriggered = false
        if (collected.isEmpty()) {
            scanTriggered = triggerMediaScan()
            if (scanTriggered) {
                val again = queryImages(errors).also { imagesRows = maxOf(imagesRows, it.size) }
                addAll(again)
                if (collected.isEmpty()) {
                    val files = queryFilesTable(errors).also { filesRows = maxOf(filesRows, it.size) }
                    addAll(files)
                }
            }
        }

        // 4) 目录直扫仅作兜底：MediaStore 已经有照片时跳过。
        //    遍历整个存储目录（几千个文件逐个 stat）非常慢，是"主页一直转圈"的元凶。
        //    只有在前三级一个都没查到时才值得做这一步。
        if (collected.isEmpty()) {
            val dirPhotos = scanCommonDirs(errors)
            dirHits = dirPhotos.size
            addAll(dirPhotos)
        }

        // 5) 应用内导入目录，永远不会失败
        val imported = scanImported()
        addAll(imported)

        // 6) 最后一道防线：同一张照片被系统登记多条时，前面按 uri / _ID / 路径的去重仍可能漏
        //    （例如一条是 content://、另一条路径前缀写法不同）。这里按「内容指纹」再合并一次：
        //    · 同目录 + 同名 + 同大小 —— 同名文件不可能共存于一个目录，命中必然是同一条记录；
        //    · 跨目录的同名 + 同大小 + 同日期 —— 同步工具重复拷贝的同一张。
        //    保留先到的（images 表在前，content:// 天然优先于 file://）。
        val merged = LinkedHashMap<String, Photo>(collected.size)
        val byName = HashSet<String>()
        val byFingerprint = HashSet<String>()
        var dupMerged = 0
        collected.values.forEach { photo ->
            val type = if (photo.isVideo) "v" else "i"
            val lowerName = photo.displayName.lowercase()
            val nameKey = "$type|${photo.folderPath.lowercase()}|$lowerName|${photo.size}"
            val fpKey = "$type|$lowerName|${photo.size}|${photo.dateAdded}"
            val hasSize = photo.size > 0L
            val hasDate = photo.dateAdded > 0L
            if (nameKey in byName || (hasSize && hasDate && fpKey in byFingerprint)) {
                dupMerged++
                return@forEach
            }
            byName.add(nameKey)
            if (hasSize && hasDate) byFingerprint.add(fpKey)
            merged[photo.uri.toString()] = photo
        }

        val sorted = merged.values.sortedByDescending { it.dateAdded }
        ScanResult(
            photos = sorted,
            report = ScanReport(
                sdk = Build.VERSION.SDK_INT,
                permissionGranted = hasMediaPermission(),
                imagesRows = imagesRows,
                filesRows = filesRows,
                videosRows = videosRows,
                dirHits = dirHits,
                importedCount = imported.size,
                scanTriggered = scanTriggered,
                dupMerged = dupMerged,
                roots = candidateDirs().map { it.absolutePath },
                errors = errors
            )
        )
    }

    private fun hasMediaPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            Manifest.permission.READ_MEDIA_IMAGES
        else
            Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 把 RELATIVE_PATH / 绝对路径规范成「相对存储根、无首尾斜杠」的文件夹路径。
     * 例：`/storage/emulated/0/Pictures/Watch/` → `Pictures/Watch`；
     *     `/storage/1A2B-3C4D/DCIM/Camera/IMG_1.jpg`（调用方已去掉文件名）→ `DCIM/Camera`。
     */
    private fun normalizeFolder(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val segs = raw.replace('\\', '/').split('/').filter { it.isNotBlank() }
        if (segs.isEmpty()) return ""
        var i = 0
        when (segs[0]) {
            "storage" -> {
                i = 1
                i += if (segs.getOrNull(i) == "emulated") 2 else 1
            }
            "sdcard" -> i = 1
            "mnt" -> {
                i = 1
                i += if (segs.getOrNull(i) == "media_rw") 2 else 1
            }
        }
        return segs.drop(i.coerceAtMost(segs.size)).joinToString("/")
    }

    /** 从 MediaStore 的 RELATIVE_PATH / DATA 推出文件夹路径 */
    private fun folderOf(relative: String?, dataPath: String?, fallback: String): String = when {
        !relative.isNullOrBlank() -> normalizeFolder(relative)
        !dataPath.isNullOrBlank() -> normalizeFolder(canonicalPath(dataPath)?.substringBeforeLast('/', ""))
        else -> normalizeFolder(fallback)
    }

    /**
     * 把 MediaStore 返回的 `_data` 规范成同一种前缀。
     *
     * 同一张照片在不同 ROM 上可能被同时登记成
     * `/storage/emulated/0/DCIM/x.jpg`、`/data/media/0/DCIM/x.jpg`、
     * `/mnt/user/0/primary/DCIM/x.jpg` 等几种写法（华为 / 部分定制 ROM 实测如此）。
     * 只按原始字符串比较会把同一个文件当成两张，相册里就出现「每张图都显示两次」。
     * 这里统一收敛到 `/storage/emulated/N/...`，再做去重。
     */
    private fun canonicalPath(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var p = raw.replace('\\', '/').replace(Regex("/{2,}"), "/")
        p = when {
            p.startsWith("/data/media/") ->
                p.replaceFirst(Regex("^/data/media/(\\d+)/"), "/storage/emulated/$1/")
            p.startsWith("/mnt/user/") -> p
                .replaceFirst(Regex("^/mnt/user/(\\d+)/primary/"), "/storage/emulated/$1/")
                .replaceFirst(Regex("^/mnt/user/(\\d+)/emulated/(\\d+)/"), "/storage/emulated/$2/")
            p.startsWith("/mnt/runtime/") || p.startsWith("/mnt/pass_through/") ->
                p.replaceFirst(Regex("^/mnt/(?:runtime/[^/]+|pass_through/\\d+)/emulated/(\\d+)/"), "/storage/emulated/$1/")
            p.startsWith("/sdcard/") -> "/storage/emulated/0/" + p.removePrefix("/sdcard/")
            else -> p
        }
        return p.trimEnd('/')
    }

    // ---------------------------------------------------------------- MediaStore

    private fun imageCollections(): List<Uri> {
        val list = mutableListOf<Uri>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                MediaStore.getExternalVolumeNames(context).forEach {
                    list.add(MediaStore.Images.Media.getContentUri(it))
                }
            }
        }
        // external 是历史别名，某些 ROM 只认它
        list.add(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        )
        list.add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        return list.distinct()
    }

    /** 视频集合（逐卷），与图片集合同构 */
    private fun videoCollections(): List<Uri> {
        val list = mutableListOf<Uri>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                MediaStore.getExternalVolumeNames(context).forEach {
                    list.add(MediaStore.Video.Media.getContentUri(it))
                }
            }
        }
        list.add(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )
        list.add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        return list.distinct()
    }

    /** 从 MediaStore.Video 查视频，映射成统一的 Photo（isVideo=true） */
    private fun queryVideos(errors: MutableList<String>): List<Photo> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DATA
        )
        val out = mutableListOf<Photo>()
        val seen = HashSet<String>()
        videoCollections().forEach { collection ->
            try {
                context.contentResolver.query(collection, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.Video.Media._ID)
                    if (idCol < 0) return@use
                    val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                    val dateCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                    val modCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                    val wCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                    val hCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                    val bucketCol = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                    val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                    val durCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                    val relCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val uri = ContentUris.withAppendedId(collection, id)
                        // 同 queryImages：按绝对路径去重，挡同文件的多条 MediaStore 记录
                        val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                        val dedupKey = canonicalPath(dataPath)?.let { "d:$it" } ?: "u:$uri"
                        if (!seen.add(dedupKey)) continue
                        var date = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                        if (date == 0L && modCol >= 0) date = cursor.getLong(modCol)
                        val bucket = if (bucketCol >= 0) cursor.getString(bucketCol) ?: "其他" else "其他"
                        out.add(
                            Photo(
                                id = id,
                                uri = uri,
                                displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "VID_$id" else "VID_$id",
                                dateAdded = date,
                                width = if (wCol >= 0) cursor.getInt(wCol) else 0,
                                height = if (hCol >= 0) cursor.getInt(hCol) else 0,
                                bucketName = bucket,
                                mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "video/*" else "video/*",
                                size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                                folderPath = folderOf(
                                    if (relCol >= 0) cursor.getString(relCol) else null,
                                    if (dataCol >= 0) cursor.getString(dataCol) else null,
                                    bucket
                                ),
                                isVideo = true,
                                durationMs = if (durCol >= 0) cursor.getLong(durCol) else 0L
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                errors.add("videos($collection): ${e.javaClass.simpleName} ${e.message}")
            }
        }
        return out
    }

    /** files 表兜底查视频（只在 video 表一条都没查到时用） */
    private fun queryVideoFilesTable(errors: MutableList<String>): List<Photo> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else
            MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DURATION,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DATA
        )
        val out = mutableListOf<Photo>()
        val seen = HashSet<String>()
        try {
            val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
            val args = arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
            context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                if (idCol < 0) return@use
                val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
                val modCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val durCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DURATION)
                val relCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    // files 表同样可能对同一文件返回多条记录；按绝对路径去重（取不到退回 id）
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val dedupKey = canonicalPath(dataPath)?.let { "d:$it" } ?: "u:$id"
                    if (!seen.add(dedupKey)) continue
                    var date = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                    if (date == 0L && modCol >= 0) date = cursor.getLong(modCol)
                    out.add(
                        Photo(
                            id = id,
                            uri = ContentUris.withAppendedId(collection, id),
                            displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "VID_$id" else "VID_$id",
                            dateAdded = date,
                            width = 0,
                            height = 0,
                            bucketName = "其他",
                            mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "video/*" else "video/*",
                            size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                            folderPath = folderOf(
                                if (relCol >= 0) cursor.getString(relCol) else null,
                                if (dataCol >= 0) cursor.getString(dataCol) else null,
                                ""
                            ),
                            isVideo = true,
                            durationMs = if (durCol >= 0) cursor.getLong(durCol) else 0L
                        )
                    )
                }
            }
        } catch (e: Exception) {
            errors.add("video-files: ${e.javaClass.simpleName} ${e.message}")
        }
        return out
    }

    private fun queryImages(errors: MutableList<String>): List<Photo> {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            // 文件夹树需要真实目录（桶名只有最后一段，做不出层级）
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DATA
        )
        val out = mutableListOf<Photo>()
        val seen = HashSet<String>()
        imageCollections().forEach { collection ->
            try {
                // 排序交给内存做：部分手表 ROM 不支持按 DATE_ADDED 排序，会直接抛异常
                context.contentResolver.query(collection, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                    if (idCol < 0) return@use
                    val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                    val dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                    val modCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                    val wCol = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH)
                    val hCol = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT)
                    val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                    val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                    val relCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val uri = ContentUris.withAppendedId(collection, id)
                        // 同一物理文件可能被 MediaStore 登记了多条记录（不同 _ID、同一 DATA），
                        // 只按 uri 去重挡不住 —— 相册里每张图就会显示两次。
                        // 优先用绝对路径作为去重键，取不到（个别 ROM 返回 null）再退回 uri。
                        val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                        val dedupKey = canonicalPath(dataPath)?.let { "d:$it" } ?: "u:$uri"
                        if (!seen.add(dedupKey)) continue
                        var date = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                        if (date == 0L && modCol >= 0) date = cursor.getLong(modCol)
                        // 恢复图：系统 DATE_ADDED 是只读的、被强制设成恢复时间。
                        // 若这张 id 在「恢复日期映射表」里，用原图拍摄日期覆盖，
                        // 让相册排序、日期分组、详细信息都回到原来的时间位置。
                        val restored = RestoreDateStore.get(context, id)
                        if (restored > 0L) date = restored
                        val bucket = if (bucketCol >= 0) cursor.getString(bucketCol) ?: "其他" else "其他"
                        out.add(
                            Photo(
                                id = id,
                                uri = uri,
                                displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "IMG_$id" else "IMG_$id",
                                dateAdded = date,
                                width = if (wCol >= 0) cursor.getInt(wCol) else 0,
                                height = if (hCol >= 0) cursor.getInt(hCol) else 0,
                                bucketName = bucket,
                                mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "image/jpeg" else "image/jpeg",
                                size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                                folderPath = folderOf(
                                    if (relCol >= 0) cursor.getString(relCol) else null,
                                    if (dataCol >= 0) cursor.getString(dataCol) else null,
                                    bucket
                                )
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                errors.add("images($collection): ${e.javaClass.simpleName} ${e.message}")
            }
        }
        return out
    }

    /** files 表兜底：不少定制 ROM 只维护 files 表，images 视图是空的 */
    private fun queryFilesTable(errors: MutableList<String>): List<Photo> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else
            MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DATA
        )
        val out = mutableListOf<Photo>()
        val seen = HashSet<String>()
        try {
            val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
            val args = arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString())
            context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                if (idCol < 0) return@use
                val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
                val modCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val relCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    // files 表同样可能对同一文件返回多条记录；按绝对路径去重（取不到退回 id）
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val dedupKey = canonicalPath(dataPath)?.let { "d:$it" } ?: "u:$id"
                    if (!seen.add(dedupKey)) continue
                    var date = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                    if (date == 0L && modCol >= 0) date = cursor.getLong(modCol)
                    out.add(
                        Photo(
                            id = id,
                            uri = ContentUris.withAppendedId(collection, id),
                            displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "IMG_$id" else "IMG_$id",
                            dateAdded = date,
                            width = 0,
                            height = 0,
                            bucketName = "其他",
                            mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "image/*" else "image/*",
                            size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                            folderPath = folderOf(
                                if (relCol >= 0) cursor.getString(relCol) else null,
                                if (dataCol >= 0) cursor.getString(dataCol) else null,
                                ""
                            )
                        )
                    )
                }
            }
        } catch (e: Exception) {
            errors.add("files: ${e.javaClass.simpleName} ${e.message}")
        }
        return out
    }

    // ---------------------------------------------------------------- 媒体扫描

    /**
     * 让系统把常见图片目录重新索引进 MediaStore。
     *
     * 这是"照片明明在手表里、相册却是空的"最常见原因：adb push / 部分同步工具
     * 写文件不触发媒体扫描，MediaStore 里没有记录；而应用在 Android 11 的分区存储下
     * 又读不了 /sdcard/Pictures。MediaProvider 跑在系统进程里，能读能写索引，
     * 所以由它代扫一遍是唯一稳的办法。
     */
    private suspend fun triggerMediaScan(): Boolean {
        val paths = candidateDirs().map { it.absolutePath }
        if (paths.isEmpty()) return false
        return withTimeoutOrNull(3_500L) {
            suspendCancellableCoroutine { cont ->
                try {
                    var remaining = paths.size
                    MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ ->
                        remaining--
                        if (remaining <= 0 && cont.isActive) cont.resume(true)
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false
    }

    /** 常见图片目录 + 各存储卷根目录（用于媒体扫描与直扫） */
    private fun candidateDirs(): List<File> {
        val roots = mutableListOf<File>()

        // 通过应用专属目录反推外部存储根（不需要任何权限就能拿到路径）
        runCatching {
            context.getExternalFilesDirs(null).filterNotNull().forEach { dir ->
                // /storage/emulated/0/Android/data/pkg/files → /storage/emulated/0
                var f: File? = dir
                repeat(4) { f = f?.parentFile }
                f?.let { roots.add(it) }
            }
        }

        runCatching {
            Environment.getExternalStorageDirectory()?.let { roots.add(it) }
        }
        runCatching {
            File("/storage").listFiles()?.forEach { if (it.isDirectory) roots.add(it) }
        }
        runCatching { roots.add(File("/sdcard")) }

        val dirs = mutableListOf<File>()
        roots.filterNotNull().distinctBy { it.absolutePath }.forEach { root ->
            dirs.add(root)
            listOf("Pictures", "DCIM", "DCIM/Camera", "Download", "Downloads", "Screenshots", "Movies").forEach {
                dirs.add(File(root, it))
            }
        }
        return dirs.filter { it.exists() && it.isDirectory }.distinctBy { it.absolutePath }
    }

    /** 目录直扫（Android 10 及以下，或目标目录恰好可读时有效） */
    private fun scanCommonDirs(errors: MutableList<String>): List<Photo> {
        val exts = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif")
        val videoExts = setOf("mp4", "mkv", "webm", "3gp", "mov", "avi", "m4v")
        val out = mutableListOf<Photo>()
        val seen = HashSet<String>()

        fun walk(dir: File, depth: Int) {
            if (depth > 3 || !dir.isDirectory || !dir.canRead()) return
            val files = try { dir.listFiles() } catch (e: Exception) {
                errors.add("list(${dir.name}): ${e.javaClass.simpleName}")
                null
            } ?: return
            for (f in files) {
                if (out.size > 3000) return
                if (f.isDirectory) {
                    walk(f, depth + 1)
                } else {
                    val ext = f.extension.lowercase()
                    val isVid = ext in videoExts
                    if ((ext in exts || isVid) && f.length() > 0) {
                        val path = f.absolutePath
                        if (!seen.add(path)) continue
                        out.add(
                            Photo(
                                id = path.hashCode().toLong() and 0x7fffffff,
                                uri = Uri.fromFile(f),
                                displayName = f.name,
                                dateAdded = f.lastModified() / 1000,
                                width = 0,
                                height = 0,
                                bucketName = f.parentFile?.name ?: "其他",
                                mimeType = if (isVid) "video/*" else "image/*",
                                size = f.length(),
                                folderPath = normalizeFolder(f.absolutePath.substringBeforeLast('/', "")),
                                isVideo = isVid
                            )
                        )
                    }
                }
            }
        }
        candidateDirs().forEach { walk(it, 0) }
        return out
    }

    /** 应用内导入目录 */
    private fun scanImported(): List<Photo> {
        val dir = importedDir
        val files = try { dir.listFiles() } catch (_: Exception) { null } ?: return emptyList()
        return files.filter { it.isFile && it.length() > 0 }
            .map {
                Photo(
                    id = it.absolutePath.hashCode().toLong() and 0x7fffffff,
                    uri = Uri.fromFile(it),
                    displayName = it.name,
                    dateAdded = it.lastModified() / 1000,
                    width = 0,
                    height = 0,
                    bucketName = "已导入",
                    mimeType = "image/*",
                    size = it.length(),
                    folderPath = Photo.IMPORTED_FOLDER
                )
            }
    }

    /**
     * 从系统文件选择器导入图片：把内容复制进应用私有目录。
     * 不依赖 MediaStore、不依赖全盘读权限，是"相册空白"时最可靠的入口。
     */
    suspend fun importFromUris(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        var ok = 0
        uris.forEachIndexed { index, uri ->
            try {
                val name = "IMG_${System.currentTimeMillis()}_$index.jpg"
                val target = File(importedDir, name)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                if (target.length() > 0) {
                    ok++
                    runCatching {
                        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
                    }
                } else {
                    target.delete()
                }
            } catch (_: Exception) {
            }
        }
        ok
    }

    /**
     * 删除一组照片（旧系统兜底）。MediaStore 记录用 ContentResolver.delete（带 _ID），
     * 应用私有导入目录的文件直接删 File。返回成功删除的张数。
     */
    suspend fun deletePhotos(photos: List<Photo>): Int = withContext(Dispatchers.IO) {
        var ok = 0
        photos.forEach { photo ->
            try {
                val deleted = when {
                    photo.uri.scheme == "content" ->
                        context.contentResolver.delete(photo.uri, null, null) > 0
                    photo.uri.scheme == "file" ->
                        File(photo.uri.path ?: "").let { it.exists() && it.delete() }
                    else -> false
                }
                if (deleted) ok++
            } catch (_: Exception) {
                // 系统照片可能无删除权限（如只读卷），跳过即可
            }
        }
        ok
    }

    /** 删除计划：MediaStore 里的照片交给系统弹窗确认，应用私有文件直接删 */
    data class DeletePlan(
        val mediaUris: List<Uri>,
        val privatePhotos: List<Photo>
    ) {
        val isEmpty: Boolean get() = mediaUris.isEmpty() && privatePhotos.isEmpty()
    }

    fun buildDeletePlan(photos: List<Photo>): DeletePlan {
        val media = ArrayList<Uri>()
        val private = ArrayList<Photo>()
        photos.forEach { p ->
            val u = p.uri
            if (u.scheme == "content" && u.authority == MediaStore.AUTHORITY) media.add(u)
            else private.add(p)
        }
        return DeletePlan(media, private)
    }

    /**
     * 系统删除确认：MediaStore.createDeleteRequest（Android 11+）。
     * 拉起的是系统自己的「删除这些照片？」弹窗，用户在弹窗里点确认后**由系统删除**，
     * 应用拿不到也不需要 WRITE/MANAGE_EXTERNAL_STORAGE 权限，删完 MediaStore 自动刷新。
     * 旧系统或没有可删项时返回 null，调用方走 [deletePhotos] 兜底。
     */
    fun createSystemDeleteRequest(uris: List<Uri>): IntentSender? {
        if (uris.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender
        }.getOrNull()
    }

    /** 删除应用私有目录里的图片（不经过系统弹窗） */
    suspend fun deletePrivatePhotos(photos: List<Photo>): Int = withContext(Dispatchers.IO) {
        var ok = 0
        photos.forEach { photo ->
            val f = when (photo.uri.scheme) {
                "file" -> File(photo.uri.path ?: "")
                else -> File(importedDir, photo.displayName)
            }
            runCatching {
                if (f.exists() && f.delete()) ok++
            }
        }
        ok
    }

    suspend fun loadPhotos(): List<Photo> = scan().photos

    /** 由已扫描结果直接分组，避免重复扫盘 */
    fun toAlbums(photos: List<Photo>): List<Album> =
        photos.groupBy { it.bucketName }
            .map { (name, list) -> Album(name, list) }
            .sortedByDescending { it.photos.size }

    suspend fun loadAlbums(): List<Album> = withContext(Dispatchers.Default) {
        toAlbums(loadPhotos())
    }

    /**
     * 重命名一张照片。
     *
     * - 私有导入目录（file://）直接改文件名；
     * - MediaStore 里的照片改 DISPLAY_NAME（保留原扩展名）；
     * - Android 11 起改别人的照片要用户点头，抛 SecurityException 时
     *   用 `createWriteRequest` 生成系统确认弹窗，由调用方拉起、同意后再试一次。
     */
    suspend fun rename(photo: Photo, newName: String): RenameOutcome = withContext(Dispatchers.IO) {
        val name = newName.trim()
        if (name.isEmpty()) return@withContext RenameOutcome.Failed
        val ext = photo.displayName.substringAfterLast('.', "")
        val full = if (ext.isNotEmpty() && !name.endsWith(".$ext", ignoreCase = true)) {
            "$name.$ext"
        } else {
            name
        }
        try {
            when (photo.uri.scheme) {
                "file" -> {
                    val f = File(photo.uri.path ?: "")
                    if (!f.exists()) return@withContext RenameOutcome.Failed
                    val target = File(f.parentFile, full)
                    if (f.renameTo(target)) RenameOutcome.Ok else RenameOutcome.Failed
                }
                else -> {
                    val values = android.content.ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, full)
                    }
                    val n = context.contentResolver.update(photo.uri, values, null, null)
                    if (n > 0) RenameOutcome.Ok else RenameOutcome.Failed
                }
            }
        } catch (e: SecurityException) {
            val sender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    MediaStore.createWriteRequest(context.contentResolver, listOf(photo.uri)).intentSender
                }.getOrNull()
            } else {
                null
            }
            if (sender != null) RenameOutcome.NeedPermission(sender) else RenameOutcome.Failed
        } catch (e: Exception) {
            RenameOutcome.Failed
        }
    }

    /**
     * 视频缩略图内存缓存：key = "uri@px"，按字节上限 12MB（约 20~30 张首帧）。
     *
     * 没有这层缓存时，每次重组合（滑动翻页、选中态变化、设置项改动都会让列表重组）
     * 都会重新走一遍 MediaMetadataRetriever，一帧几十毫秒 × 一屏十几张，
     * 主线程等结果就表现为「翻页一顿一顿」。
     */
    private val videoThumbCache =
        object : android.util.LruCache<String, android.graphics.Bitmap>(12 * 1024 * 1024) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = value.byteCount
        }

    /**
     * 首帧解码的并发闸门（同时最多 2 个）。
     * 一屏十几张视频同时抓帧，弱 CPU 的手表会被解码占满，滑动自然掉帧；
     * 限流后单个稍慢一点，但整体平滑，且只影响首次（之后都走内存缓存）。
     */
    private val videoThumbGate = java.util.concurrent.Semaphore(2)

    /**
     * 取视频缩略图：优先内存缓存 → MediaStore 缓存的缩略图（已生成时最快）
     * → MediaMetadataRetriever 现场抓第一帧。失败返回 null。
     *
     * @param sizePx 目标边长（格子像素）；命中缓存或新解出的帧都按它缓存
     */
    fun videoThumbnail(photo: Photo, sizePx: Int): android.graphics.Bitmap? {
        val key = "${photo.uri}@$sizePx"
        videoThumbCache.get(key)?.let { if (!it.isRecycled) return it }
        // 抢不到名额就等一下（调用方都在 IO 线程，不会卡主线程）
        videoThumbGate.acquireUninterruptibly()
        try {
            // 排队期间别的线程可能已经解好了同一张
            videoThumbCache.get(key)?.let { if (!it.isRecycled) return it }
            val raw = decodeVideoThumbnail(photo) ?: return null
            // 原帧往往 1080p 起步，直接塞进格子会白白吃掉内存、上屏时还要做缩放开销；
            // 比目标尺寸大两倍以上就等比缩一次再缓存（不动用 recycle，避免别处还引用着同一张）
            val bmp = if (sizePx > 0 && maxOf(raw.width, raw.height) > sizePx * 2) {
                val ratio = sizePx.toFloat() / maxOf(raw.width, raw.height)
                try {
                    android.graphics.Bitmap.createScaledBitmap(
                        raw,
                        (raw.width * ratio).toInt().coerceAtLeast(1),
                        (raw.height * ratio).toInt().coerceAtLeast(1),
                        true
                    )
                } catch (_: Throwable) {
                    raw
                }
            } else raw
            videoThumbCache.put(key, bmp)
            return bmp
        } finally {
            videoThumbGate.release()
        }
    }

    private fun decodeVideoThumbnail(photo: Photo): android.graphics.Bitmap? {
        // 1) MediaStore 缩略图（仅 content:// 的 MediaStore 视频有）
        if (photo.uri.scheme == "content" && photo.mimeType.startsWith("video")) {
            try {
                MediaStore.Video.Thumbnails.getThumbnail(
                    context.contentResolver, photo.id,
                    MediaStore.Video.Thumbnails.MINI_KIND, null
                )?.let { return it }
            } catch (_: Exception) {
            }
        }
        // 2) 现场解第一帧
        return try {
            val retriever = android.media.MediaMetadataRetriever().apply {
                setDataSource(context, photo.uri)
            }
            val frame = retriever.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            retriever.release()
            frame
        } catch (_: Exception) {
            null
        }
    }

    /** 读取图片真实尺寸（部分 MediaStore 记录宽高为 0 时兜底） */    fun readImageSize(uri: Uri): Size? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeStream(input, null, opts)
            if (opts.outWidth > 0) Size(opts.outWidth, opts.outHeight) else null
        }
    } catch (_: Exception) {
        null
    }
}
