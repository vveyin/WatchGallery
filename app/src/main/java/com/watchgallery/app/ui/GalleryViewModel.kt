package com.watchgallery.app.ui

import android.app.Application
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.SnackbarDuration
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.watchgallery.app.data.Album
import com.watchgallery.app.data.CollectionEntry
import com.watchgallery.app.data.CollectionStore
import com.watchgallery.app.data.CrownMode
import com.watchgallery.app.data.CrownPrefs
import com.watchgallery.app.data.MAX_TILE_COLS
import com.watchgallery.app.data.MAX_TILE_ROWS
import com.watchgallery.app.data.FolderEntry
import com.watchgallery.app.data.MediaCollection
import com.watchgallery.app.data.MediaRepository
import com.watchgallery.app.data.Photo
import com.watchgallery.app.data.ScreenShape
import com.watchgallery.app.data.TrashRepository
import com.watchgallery.app.data.buildFolders
import com.watchgallery.app.data.isFolderHidden
import com.watchgallery.app.edit.EditAdjustments
import com.watchgallery.app.edit.ImageEditor
import com.watchgallery.app.edit.Stroke
import com.watchgallery.app.theme.ThemeMode
import com.watchgallery.app.util.ImageSaver
import com.watchgallery.app.util.ReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 照片列表的两种浏览方式 */
enum class GalleryViewMode { FLAT, FOLDER }

/** 图集列表的两种浏览方式：磁贴（默认）/ 文件夹形式 */
enum class CollectionViewMode { TILE, FOLDER }

/** 照片排序 / 分组方式：按天、按月、按年、不排序（默认按天） */
enum class PhotoSortMode {
    DAY, MONTH, YEAR, NONE;

    companion object {
        fun fromKey(key: String?): PhotoSortMode = when (key) {
            "month" -> MONTH
            "year" -> YEAR
            "none" -> NONE
            else -> DAY
        }
        fun key(mode: PhotoSortMode): String = when (mode) {
            DAY -> "day"
            MONTH -> "month"
            YEAR -> "year"
            NONE -> "none"
        }
    }
}

class GalleryViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = MediaRepository(app)
    private val trashRepo = TrashRepository(app)
    private val prefs = app.getSharedPreferences("watch_gallery", Context.MODE_PRIVATE)

    /** 完整扫描结果（未过滤），大图翻页与文件夹树都从这里派生 */
    private val _allPhotos = MutableStateFlow<List<Photo>>(emptyList())
    val allPhotosFlow: StateFlow<List<Photo>> = _allPhotos

    /** 每页条数 */
    private val pageSize = 30

    /** 当前列表已显示的条数：先显示前 30 张，滑到底再追加 */
    private val _visibleCount = MutableStateFlow(pageSize)
    val visibleCount: StateFlow<Int> = _visibleCount

    // ── 浏览方式：平铺 / 文件夹 ──
    private val _viewMode = MutableStateFlow(
        if (prefs.getString("view_mode", "flat") == "folder") GalleryViewMode.FOLDER
        else GalleryViewMode.FLAT
    )
    val viewMode: StateFlow<GalleryViewMode> = _viewMode

    fun setViewMode(mode: GalleryViewMode) {
        if (_viewMode.value == mode) return
        _viewMode.value = mode
        prefs.edit().putString("view_mode", if (mode == GalleryViewMode.FOLDER) "folder" else "flat").apply()
        requestGalleryBackdropRefresh()
    }

    fun toggleViewMode() {
        setViewMode(if (_viewMode.value == GalleryViewMode.FLAT) GalleryViewMode.FOLDER else GalleryViewMode.FLAT)
    }

    // ── 隐藏文件夹 ──
    /** 被隐藏的文件夹完整路径；隐藏父目录时子目录一起隐藏 */
    private val _hiddenFolders = MutableStateFlow(
        prefs.getStringSet("hidden_folders", emptySet())?.toSet() ?: emptySet()
    )
    val hiddenFolders: StateFlow<Set<String>> = _hiddenFolders

    fun setFolderHidden(path: String, hidden: Boolean) {
        val cur = _hiddenFolders.value
        val next = if (hidden) cur + path else cur - path
        if (next == cur) return
        _hiddenFolders.value = next
        prefs.edit().putStringSet("hidden_folders", HashSet(next)).apply()
    }

    fun toggleFolderHidden(path: String) {
        setFolderHidden(path, path !in _hiddenFolders.value)
    }

    // ── 软删除：被移入最近删除的照片原图 uri（原图仍在 MediaStore，仅从相册隐藏）──
    /**
     * 软删除的照片原图 uri 集合。这些照片的 MediaStore 记录从未被删除，
     * 只在相册列表里隐藏；恢复 = 从这里移除，彻底删除 = 这时才真正调系统删除。
     * 用 uri 字符串做 key（MediaStore 的 content uri 含稳定 id，导入图是稳定的 file uri）。
     */
    private val _hiddenPhotoUris = MutableStateFlow(
        prefs.getStringSet("hidden_photo_uris", emptySet())?.toSet() ?: emptySet()
    )
    val hiddenPhotoUris: StateFlow<Set<String>> = _hiddenPhotoUris

    private fun setHiddenPhotoUris(uris: Set<String>) {
        if (_hiddenPhotoUris.value == uris) return
        _hiddenPhotoUris.value = uris
        prefs.edit().putStringSet("hidden_photo_uris", HashSet(uris)).apply()
    }

    // ── 应用内创建的文件夹 ──
    /**
     * 应用内创建的文件夹相对路径集合。文件夹视图只从「有照片的目录」派生条目，
     * 空目录不会出现；这里单独记录应用创建的空文件夹，合并进列表，且只有这些
     * 文件夹允许长按删除（系统自带的有照片目录不允许删）。
     */
    private val _createdFolders = MutableStateFlow(
        prefs.getStringSet("created_folders", emptySet())?.toSet() ?: emptySet()
    )
    val createdFolders: StateFlow<Set<String>> = _createdFolders

    /** 创建一个空文件夹；返回其相对路径，重名或非法名返回 null */
    fun createFolder(name: String): String? {
        val path = repo.createUserFolderDir(name) ?: return null
        if (path in _createdFolders.value || path in allFolders.value.map { it.path }) return null
        val next = _createdFolders.value + path
        _createdFolders.value = next
        prefs.edit().putStringSet("created_folders", HashSet(next)).apply()
        return path
    }

    /** 仅删除应用内创建的文件夹（系统自带目录不允许删） */
    fun deleteCreatedFolder(path: String) {
        if (path !in _createdFolders.value) return
        val next = _createdFolders.value - path
        _createdFolders.value = next
        prefs.edit().putStringSet("created_folders", HashSet(next)).apply()
        repo.deleteUserFolderDir(path)
        if (_openFolder.value == path) _openFolder.value = null
    }

    /** 某个文件夹是否是应用内创建的（可删除） */
    fun isCreatedFolder(path: String): Boolean = path in _createdFolders.value

    /**
     * 重命名应用内创建的文件夹：目录改名 + 记录改名（隐藏记录、当前打开状态一并跟着走）。
     * 只允许改应用自己建的目录 —— 系统目录里可能混着别的应用放的文件。
     */
    fun renameCreatedFolder(path: String, newName: String): Boolean {
        if (path !in _createdFolders.value) return false
        val newPath = repo.renameUserFolderDir(path, newName) ?: return false
        if (newPath == path) return true
        if (newPath in _createdFolders.value) return false
        if (allFolders.value.any { it.path == newPath }) return false

        val created = _createdFolders.value - path + newPath
        _createdFolders.value = created
        prefs.edit().putStringSet("created_folders", HashSet(created)).apply()

        if (path in _hiddenFolders.value) {
            val hidden = _hiddenFolders.value - path + newPath
            _hiddenFolders.value = hidden
            prefs.edit().putStringSet("hidden_folders", HashSet(hidden)).apply()
        }
        if (_openFolder.value == path) _openFolder.value = newPath
        if (_openVideoFolder.value == path) _openVideoFolder.value = newPath
        refresh()
        return true
    }

    // ── 删除文件夹 + 撤销 ──

    /**
     * 最近一次删除文件夹的撤销信息（只存在内存里，重启后失效）。
     * [backupNames] 是删除时写进回收站的备份文件名，撤销时据此把内容原样恢复到原目录。
     */
    data class FolderUndo(
        val path: String,
        val name: String,
        val backupNames: List<String>,
        /** 应用内创建的空文件夹：没有媒体，撤销只需把文件夹记录加回去 */
        val wasEmptyCreated: Boolean
    )

    private val _folderUndo = MutableStateFlow<FolderUndo?>(null)
    val folderUndo: StateFlow<FolderUndo?> = _folderUndo

    /** 本次删除是否来自「删除文件夹」；成功后才写撤销信息 */
    private var pendingFolderDelete: Pair<String, String>? = null

    private fun finishFolderUndo(backupNames: List<String>) {
        val p = pendingFolderDelete ?: return
        pendingFolderDelete = null
        _folderUndo.value = FolderUndo(p.first, p.second, backupNames, false)
        _deleteToast.value = "已删除文件夹「${p.second}」，可在设置抽屉撤销"
    }

    /**
     * 删除文件夹：该目录（含子目录）里的全部照片和视频先进回收站，再走系统确认真删。
     * 应用内创建的空文件夹没有媒体，直接移除记录。
     */
    fun deleteFolder(path: String, name: String) {
        val targets = visiblePhotos.value.filter {
            it.folderPath == path || it.folderPath.startsWith("$path/")
        }
        if (targets.isEmpty()) {
            if (_createdFolders.value.contains(path)) {
                val next = _createdFolders.value - path
                _createdFolders.value = next
                prefs.edit().putStringSet("created_folders", HashSet(next)).apply()
                repo.deleteUserFolderDir(path)
            }
            if (_openFolder.value == path) _openFolder.value = null
            if (_openVideoFolder.value == path) _openVideoFolder.value = null
            _folderUndo.value = FolderUndo(path, name, emptyList(), true)
            _deleteToast.value = "已删除文件夹「$name」，可在设置抽屉撤销"
            return
        }
        pendingFolderDelete = path to name
        pendingCount = targets.size
        pendingAll = targets
        deleteFromViewer = false
        startRealDelete(targets)
    }

    /** 撤销最近一次文件夹删除：把回收站里对应的备份恢复到原目录，文件夹随之重建 */
    fun undoFolderDelete() {
        val u = _folderUndo.value ?: return
        viewModelScope.launch {
            var restored = 0
            if (u.backupNames.isNotEmpty()) {
                val items = trashRepo.listPhotos().filter {
                    it.uri.toString().substringAfterLast('/') in u.backupNames
                }
                if (items.isNotEmpty()) {
                    restored = trashRepo.restoreBatch(items, _restoreKeepOriginalDate.value).count
                }
            }
            if (u.wasEmptyCreated) {
                if (u.path !in _createdFolders.value) {
                    val next = _createdFolders.value + u.path
                    _createdFolders.value = next
                    prefs.edit().putStringSet("created_folders", HashSet(next)).apply()
                    repo.createUserFolderDir(u.name)
                }
            } else if (restored == 0) {
                // 删除后又被进回收站彻底删掉了：备份已不在，无法恢复
                _folderUndo.value = null
                _deleteToast.value = "内容已被彻底删除，无法撤销"
                refreshTrash()
                refresh()
                return@launch
            }
            _folderUndo.value = null
            _deleteToast.value = if (restored > 0) "已撤销删除，恢复 $restored 项" else "已撤销删除"
            refreshTrash()
            refresh()
        }
    }

    /**
     * 图片与视频共同展示开关（默认关）。
     * 关：图集、图片、视频三屏显示，底部索引条切换；
     * 开：图集、图片+视频两屏（图片视频合并成一条按时间排序的列表）。
     */
    private val _mixedMedia = MutableStateFlow(prefs.getBoolean("mixed_media", false))
    val mixedMedia: StateFlow<Boolean> = _mixedMedia

    fun setMixedMedia(on: Boolean) {
        if (_mixedMedia.value == on) return
        _mixedMedia.value = on
        prefs.edit().putBoolean("mixed_media", on).apply()
        // 切换后列表内容变了，重置分页与当前屏，避免停在一个越界的位置
        _visibleCount.value = pageSize
        // 合并后只剩「图集 / 图片」两屏：原来停在视频屏（2）的收回到图片屏（1）
        if (on && _currentPage.value > 1) _currentPage.value = PAGE_IMAGES
        requestGalleryBackdropRefresh()
    }

    // ── 主页设置：打开应用先显示图集还是图片列表 ──
    /** 主界面页序固定为：0 = 图集，1 = 图片，2 = 视频（共同展示时只有 0、1 两页） */
    enum class HomePage { COLLECTIONS, PHOTOS }

    val PAGE_COLLECTIONS = 0
    val PAGE_IMAGES = 1
    val PAGE_VIDEOS = 2
    /** 第四屏：设置。只有「显示方式 = 视频右边第四屏」时才有这一页 */
    val PAGE_SETTINGS = 3

    /**
     * 设置的显示方式：
     *  - [DRAWER] 屏幕底部上滑的抽屉（旧版行为）；
     *  - [PAGE]   视频列表右边再翻一屏（默认）。
     * 两者是同一份设置界面（[com.watchgallery.app.ui.SettingsScreen]），只是容器不同。
     */
    enum class SettingsPlacement { DRAWER, PAGE }

    private val _settingsPlacement = MutableStateFlow(
        if (prefs.getString("settings_placement", "page") == "drawer")
            SettingsPlacement.DRAWER else SettingsPlacement.PAGE
    )
    val settingsPlacement: StateFlow<SettingsPlacement> = _settingsPlacement

    fun setSettingsPlacement(placement: SettingsPlacement) {
        if (_settingsPlacement.value == placement) return
        _settingsPlacement.value = placement
        prefs.edit()
            .putString("settings_placement", if (placement == SettingsPlacement.DRAWER) "drawer" else "page")
            .apply()
        // 切回抽屉时第四屏就没了：停在那一屏的话先退回视频屏，避免 pager 页码越界
        if (placement == SettingsPlacement.DRAWER && _currentPage.value > maxPageIndex) {
            _currentPage.value = maxPageIndex
        }
        requestGalleryBackdropRefresh()
    }

    /**
     * 「设置」那一屏的页码。
     * 普通情况是第四屏（3）；「图片与视频共同展示」时没有视频屏，它就顶到第三屏（2）。
     * 只有显示方式选了第四屏才有意义。
     */
    val settingsPageIndex: Int
        get() = if (_mixedMedia.value) 2 else PAGE_SETTINGS

    /** 当前配置下最后一屏的页码 */
    private val maxPageIndex: Int
        get() = when {
            _settingsPlacement.value == SettingsPlacement.PAGE -> settingsPageIndex
            _mixedMedia.value -> PAGE_IMAGES
            else -> PAGE_VIDEOS
        }

    private val _homePage = MutableStateFlow(
        if (prefs.getString("home_page", "photos") == "collections") HomePage.COLLECTIONS
        else HomePage.PHOTOS
    )
    val homePage: StateFlow<HomePage> = _homePage

    fun setHomePage(page: HomePage) {
        if (_homePage.value == page) return
        _homePage.value = page
        prefs.edit().putString("home_page", if (page == HomePage.COLLECTIONS) "collections" else "photos")
            .apply()
        requestGalleryBackdropRefresh()
    }

    fun toggleHomePage() {
        setHomePage(
            if (_homePage.value == HomePage.COLLECTIONS) HomePage.PHOTOS else HomePage.COLLECTIONS
        )
    }

    /** 启动时停在第几屏 */
    val startPage: Int
        get() = if (_homePage.value == HomePage.COLLECTIONS) PAGE_COLLECTIONS else PAGE_IMAGES

    /** 主界面当前屏：0 = 图集，1 = 图片，2 = 视频（共同展示时只有 0、1） */
    private val _currentPage = MutableStateFlow(startPage)
    val currentPage: StateFlow<Int> = _currentPage

    fun setCurrentPage(page: Int) {
        val p = page.coerceIn(PAGE_COLLECTIONS, maxPageIndex)
        if (_currentPage.value != p) _currentPage.value = p
    }

    // ─────────────────────────── 图集 ───────────────────────────

    private val collectionStore = CollectionStore(app)

    /** 全部图集（含被隐藏的）；列表页再按 hidden 过滤 */
    private val _collections = MutableStateFlow(collectionStore.load())
    val collections: StateFlow<List<MediaCollection>> = _collections

    private fun updateCollections(next: List<MediaCollection>) {
        _collections.value = next
        collectionStore.save(next)
    }

    /** 当前打开的图集（图集详情页） */
    /** 图集显示方式：默认磁贴；设置里可切回文件夹形式 */
    private val _collectionMode = MutableStateFlow(
        if (prefs.getString("collection_mode", "tile") == "folder")
            CollectionViewMode.FOLDER else CollectionViewMode.TILE
    )
    val collectionMode: StateFlow<CollectionViewMode> = _collectionMode

    fun setCollectionMode(mode: CollectionViewMode) {
        if (_collectionMode.value == mode) return
        _collectionMode.value = mode
        prefs.edit().putString("collection_mode", if (mode == CollectionViewMode.TILE) "tile" else "folder").apply()
        requestGalleryBackdropRefresh()
    }

    /**
     * 提交一次磁贴调尺寸：自身的位置/占位 + 整个网格的最终坐标。
     *
     * 位置要一起写：拖左边的白点时「右边缘不动、左边缘跟着走」，
     * 等价于改宽度时把左上角往右挪；行压缩（整行空了被删掉）也会让别人的 row 变小，
     * 所以整张网格的坐标一起落盘，下次进来才不会又变回去。
     */
    fun commitTileResize(
        id: String,
        col: Int,
        row: Int,
        cols: Int,
        rows: Int,
        layout: Map<String, Pair<Int, Int>>
    ) {
        var changed = false
        val next = _collections.value.map { c ->
            var n = c
            val p = layout[c.id]
            if (p != null && (c.col != p.first || c.row != p.second)) {
                n = n.copy(col = p.first, row = p.second)
                changed = true
            }
            if (c.id == id) {
                // 最宽 = 网格当前列数（最多 6 列）；高度不限
                val cc = cols.coerceIn(1, minOf(_tileColumns.value, MAX_TILE_COLS))
                val rr = rows.coerceIn(1, MAX_TILE_ROWS)
                val x = col.coerceAtLeast(0)
                val y = row.coerceAtLeast(0)
                if (n.spanCols != cc || n.spanRows != rr || n.col != x || n.row != y) {
                    n = n.copy(spanCols = cc, spanRows = rr, col = x, row = y)
                    changed = true
                }
            }
            n
        }
        if (changed) updateCollections(next)
    }

    /** 磁贴网格每排的列数（1~6），设置里可以拉滑杆，也可以双指捏合 */
    private val _tileColumns = MutableStateFlow(
        prefs.getInt("tile_columns", 2).coerceIn(1, MAX_TILE_COLS)
    )
    val tileColumns: StateFlow<Int> = _tileColumns

    fun setTileColumns(columns: Int) {
        val c = columns.coerceIn(1, MAX_TILE_COLS)
        if (_tileColumns.value == c) return
        _tileColumns.value = c
        prefs.edit().putInt("tile_columns", c).apply()
        requestGalleryBackdropRefresh()
    }

    /** 是否允许在磁贴网格里双指捏合改列数 */
    private val _tilePinch = MutableStateFlow(prefs.getBoolean("tile_pinch", true))
    val tilePinchEnabled: StateFlow<Boolean> = _tilePinch

    fun setTilePinchEnabled(on: Boolean) {
        if (_tilePinch.value == on) return
        _tilePinch.value = on
        prefs.edit().putBoolean("tile_pinch", on).apply()
    }

    private val _openCollection = MutableStateFlow<String?>(null)
    val openCollection: StateFlow<String?> = _openCollection

    fun openCollection(id: String) {
        _openCollection.value = id
    }

    fun closeCollection() {
        _openCollection.value = null
    }

    /** 当前打开的图集名（详情页标题用） */
    val openCollectionName: StateFlow<String> =
        combine(_collections, _openCollection) { cols, id ->
            cols.firstOrNull { it.id == id }?.name ?: "图集"
        }.stateIn(viewModelScope, SharingStarted.Eagerly, "图集")

    fun createCollection(name: String): Boolean {
        val n = name.trim()
        if (n.isBlank()) return false
        if (_collections.value.any { it.name == n }) return false
        val now = System.currentTimeMillis()
        val c = MediaCollection(
            id = "c$now" + (0..999).random(),
            name = n,
            createdAt = now
        )
        updateCollections(_collections.value + c)
        return true
    }

    fun renameCollection(id: String, name: String): Boolean {
        val n = name.trim()
        if (n.isBlank()) return false
        if (_collections.value.any { it.id != id && it.name == n }) return false
        val cur = _collections.value.firstOrNull { it.id == id } ?: return false
        if (cur.name == n) return true
        updateCollections(_collections.value.map { if (it.id == id) it.copy(name = n) else it })
        return true
    }

    fun setCollectionHidden(id: String, hidden: Boolean) {
        val cur = _collections.value.firstOrNull { it.id == id } ?: return
        if (cur.hidden == hidden) return
        updateCollections(_collections.value.map { if (it.id == id) it.copy(hidden = hidden) else it })
        if (hidden && _openCollection.value == id) _openCollection.value = null
    }

    fun toggleCollectionHidden(id: String) {
        val cur = _collections.value.firstOrNull { it.id == id } ?: return
        setCollectionHidden(id, !cur.hidden)
    }

    /** 把一张照片加进图集；已经在里面返回 false */
    fun addToCollection(id: String, photo: Photo): Boolean {
        val cur = _collections.value.firstOrNull { it.id == id } ?: return false
        val uri = photo.uri.toString()
        if (uri in cur.uris) return false
        updateCollections(
            _collections.value.map { if (it.id == id) it.copy(uris = it.uris + uri) else it }
        )
        return true
    }

    /** 把当前多选的照片批量加入图集；返回新增张数（已存在的跳过） */
    fun addSelectedToCollection(id: String): Int {
        val uris = _selectedUris.value
        if (uris.isEmpty()) return 0
        val cur = _collections.value.firstOrNull { it.id == id } ?: return 0
        val merged = cur.uris.toMutableSet()
        var added = 0
        for (p in _allPhotos.value) {
            val u = p.uri.toString()
            if (u in uris && u !in merged) { merged.add(u); added++ }
        }
        if (added > 0) {
            updateCollections(_collections.value.map { if (it.id == id) it.copy(uris = merged) else it })
        }
        return added
    }

    fun removeFromCollection(id: String, photo: Photo) {
        val cur = _collections.value.firstOrNull { it.id == id } ?: return
        val uri = photo.uri.toString()
        if (uri !in cur.uris) return
        updateCollections(
            _collections.value.map { if (it.id == id) it.copy(uris = it.uris - uri) else it }
        )
    }

    /** 这张照片所在的图集（「选择图集」页里标「已加入」用） */
    fun collectionsContaining(photo: Photo): Set<String> {
        val uri = photo.uri.toString()
        return _collections.value.filter { uri in it.uris }.map { it.id }.toSet()
    }

    /**
     * 删除图集 = 只删这个篮子，**里面的照片一张都不动**。
     * 删下来的整个图集对象暂存起来，抽屉里的「撤销删除」可以原样放回去。
     */
    private val _collectionUndo = MutableStateFlow<MediaCollection?>(null)
    val collectionUndo: StateFlow<MediaCollection?> = _collectionUndo

    fun deleteCollection(id: String) {
        val target = _collections.value.firstOrNull { it.id == id } ?: return
        updateCollections(_collections.value.filter { it.id != id })
        if (_openCollection.value == id) _openCollection.value = null
        _collectionUndo.value = target
        _deleteToast.value = "已删除图集「${target.name}」，照片未删除，可在设置抽屉撤销"
    }

    /** 图集多选：一次删掉多个。照片不受影响，整批删除不提供撤销。 */
    fun deleteCollections(ids: Set<String>) {
        if (ids.isEmpty()) return
        val removed = _collections.value.filter { it.id in ids }
        if (removed.isEmpty()) return
        updateCollections(_collections.value.filter { it.id !in ids })
        if (_openCollection.value in ids) _openCollection.value = null
        _collectionUndo.value = null
        _deleteToast.value = "已删除 ${removed.size} 个图集，照片未删除"
    }

    fun undoCollectionDelete() {
        val target = _collectionUndo.value ?: return
        _collectionUndo.value = null
        if (_collections.value.none { it.id == target.id }) {
            updateCollections(_collections.value + target)
            _deleteToast.value = "已撤销删除，图集「${target.name}」已恢复"
        } else {
            _deleteToast.value = "图集「${target.name}」已存在"
        }
    }

    /**
     * 删除方式（默认关 = 系统删除）。
     * 关：走 MediaStore.createDeleteRequest，拉起系统「删除这些照片？」确认弹窗，由系统删除，
     *     应用不需要任何写权限；
     * 开：应用内直接删（ContentResolver.delete / File.delete），不弹系统确认窗，
     *     但需要「所有文件访问权限」（Android 11+）或 WRITE_EXTERNAL_STORAGE（Android 10-）。
     */
    private val _inAppDelete = MutableStateFlow(prefs.getBoolean("in_app_delete", false))
    val inAppDelete: StateFlow<Boolean> = _inAppDelete

    fun setInAppDelete(on: Boolean) {
        if (_inAppDelete.value == on) return
        _inAppDelete.value = on
        prefs.edit().putBoolean("in_app_delete", on).apply()
    }

    /** 隐藏过滤后的全部照片：两种浏览方式、大图翻页、文件夹树都基于它
     *  （软删除的照片原图仍在扫描结果里，这里按 uri 一并隐藏） */
    private val visiblePhotos: StateFlow<List<Photo>> =
        combine(_allPhotos, _hiddenFolders, _hiddenPhotoUris) { list, hidden, hiddenUris ->
            var out = list
            if (hidden.isNotEmpty()) out = out.filter { !isFolderHidden(it.folderPath, hidden) }
            if (hiddenUris.isNotEmpty()) out = out.filter { it.uri.toString() !in hiddenUris }
            out
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * 主屏列表（分页切片）。
     * mixedMedia 关：只有图片；开：图片 + 视频按时间顺序合并。
     * 这样现有的平铺 / 文件夹 / 大图翻页逻辑都无需区分媒体类型。
     */
    val photos: StateFlow<List<Photo>> =
        combine(visiblePhotos, _visibleCount, _mixedMedia) { list, count, mixed ->
            val source = if (mixed) list else list.filter { !it.isVideo }
            if (source.size <= count) source else source.take(count)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * 图集列表页的数据：过滤掉隐藏的，按创建时间倒序；
     * 成员按当前可见照片过滤（照片被删掉后不再计数，也不会拿一张不存在的图当封面）。
     */
    val collectionEntries: StateFlow<List<CollectionEntry>> =
        combine(_collections, visiblePhotos) { cols, photos ->
            val byUri = photos.associateBy { it.uri.toString() }
            cols.filter { !it.hidden }
                .sortedByDescending { it.createdAt }
                .map { c ->
                    val members = c.uris.mapNotNull { byUri[it] }
                    CollectionEntry(
                        id = c.id,
                        name = c.name,
                        count = members.size,
                        cover = members.maxByOrNull { it.dateAdded },
                        createdAt = c.createdAt,
                        // 封面拼贴不再截断：磁贴多大就铺多少格（最多 spanCols×spanRows 张）。
                        // 之前固定 take(9)，把图集拉成 6×3 这种大块时右下角会空一片。
                        covers = members.sortedByDescending { it.dateAdded },
                        spanCols = c.spanCols,
                        spanRows = c.spanRows,
                        col = c.col,
                        row = c.row
                    )
                }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 视频屏列表（只有视频，全量；视频通常远少于图片，无需分页） */
    val videoPhotos: StateFlow<List<Photo>> =
        visiblePhotos.map { list -> list.filter { it.isVideo } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 当前打开的图集里的照片（同样按可见照片过滤） */
    val collectionPhotos: StateFlow<List<Photo>> =
        combine(visiblePhotos, _collections, _openCollection) { photos, cols, id ->
            if (id == null) emptyList()
            else {
                val uris = cols.firstOrNull { it.id == id }?.uris ?: emptySet()
                photos.filter { it.uri.toString() in uris }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 主屏照片总数（图片，或共同展示时的图片+视频） */
    val totalCountFlow: StateFlow<Int> =
        combine(visiblePhotos, _mixedMedia) { list, mixed ->
            if (mixed) list.size else list.count { !it.isVideo }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** 主屏媒体池：共同展示关闭时只有图片，开启时图片+视频（文件夹视图也用它） */
    private val gallerySource: StateFlow<List<Photo>> =
        combine(visiblePhotos, _mixedMedia) { list, mixed ->
            if (mixed) list else list.filter { !it.isVideo }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 文件夹视图：含「直接有图片」的文件夹 + 应用内创建的空文件夹（已过滤隐藏） */
    val folders: StateFlow<List<FolderEntry>> =
        combine(gallerySource, _createdFolders) { list, created ->
            val base = buildFolders(list)
            val photoPaths = base.map { it.path }.toSet()
            // 应用创建的空文件夹按路径补条目；有照片时以照片派生条目为准（带封面/张数）
            val extras = created.filter { it !in photoPaths && !isFolderHidden(it, _hiddenFolders.value) }
                .map { path ->
                    val segs = path.split('/').filter { it.isNotBlank() }
                    FolderEntry(
                        path = path,
                        name = segs.lastOrNull() ?: path,
                        parentPath = segs.dropLast(1).joinToString("/"),
                        photos = emptyList()
                    )
                }
            (base + extras).sortedWith(compareByDescending<FolderEntry> { it.count }.thenBy { it.path })
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 所有识别到有图片的文件夹（包含已被隐藏的，供设置里取消隐藏） */
    val allFolders: StateFlow<List<FolderEntry>> =
        _allPhotos.map { buildFolders(it) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 视频屏的文件夹视图：只由视频派生的目录 + 应用内创建的空文件夹（已过滤隐藏） */
    val videoFolders: StateFlow<List<FolderEntry>> =
        combine(visiblePhotos, _createdFolders) { list, created ->
            val base = buildFolders(list.filter { it.isVideo })
            val vPaths = base.map { it.path }.toSet()
            val extras = created.filter { it !in vPaths && !isFolderHidden(it, _hiddenFolders.value) }
                .map { path ->
                    val segs = path.split('/').filter { it.isNotBlank() }
                    FolderEntry(
                        path = path,
                        name = segs.lastOrNull() ?: path,
                        parentPath = segs.dropLast(1).joinToString("/"),
                        photos = emptyList()
                    )
                }
            (base + extras).sortedWith(compareByDescending<FolderEntry> { it.count }.thenBy { it.path })
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // ── 当前打开的文件夹 ──
    private val _openFolder = MutableStateFlow<String?>(null)
    val openFolder: StateFlow<String?> = _openFolder

    fun openFolder(path: String) {
        if (_selectionMode.value) exitSelectionMode()
        _openFolder.value = path
    }

    fun closeFolder() {
        if (_selectionMode.value) exitSelectionMode()
        _openFolder.value = null
    }

    /** 视频屏独立打开的文件夹（与图片屏互不干扰，切屏不会串） */
    private val _openVideoFolder = MutableStateFlow<String?>(null)
    val openVideoFolder: StateFlow<String?> = _openVideoFolder

    fun openVideoFolder(path: String) {
        _openVideoFolder.value = path
    }

    fun closeVideoFolder() {
        _openVideoFolder.value = null
    }

    /** 打开的视频文件夹里的视频（直接属于该目录，不含子目录） */
    val videoFolderPhotos: StateFlow<List<Photo>> =
        combine(visiblePhotos, _openVideoFolder) { list, path ->
            if (path == null) emptyList()
            else list.filter { it.isVideo && it.folderPath == path }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 当前打开的文件夹里的媒体（直接属于该目录，不含子目录） */
    val folderPhotos: StateFlow<List<Photo>> =
        combine(gallerySource, _openFolder) { list, path ->
            if (path == null) emptyList() else list.filter { it.folderPath == path }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 大图翻页用的列表：只含图片（视频走播放器，不进大图）；在文件夹里就翻该文件夹 */
    val viewerPhotos: StateFlow<List<Photo>> =
        combine(visiblePhotos, _openFolder) { list, path ->
            val images = list.filter { !it.isVideo }
            if (path == null) images else images.filter { it.folderPath == path }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    val albums: StateFlow<List<Album>> = _albums

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _themeMode = MutableStateFlow(
        when (prefs.getString("theme", "dark")) {
            "light" -> ThemeMode.LIGHT
            "system" -> ThemeMode.SYSTEM
            else -> ThemeMode.DARK
        }
    )
    val themeMode: StateFlow<ThemeMode> = _themeMode

    /** 列表每排显示张数（1~10），默认 2；设置里滑动条或双指捏合都会写回，存 SharedPreferences 持久化 */
    private val _gridColumns = MutableStateFlow(
        prefs.getInt("grid_columns", 2).coerceIn(1, 10)
    )
    val gridColumns: StateFlow<Int> = _gridColumns

    fun setGridColumns(columns: Int) {
        val c = columns.coerceIn(1, 10)
        if (_gridColumns.value == c) return
        _gridColumns.value = c
        prefs.edit().putInt("grid_columns", c).apply()
        requestGalleryBackdropRefresh()
    }

    /** 图片排序 / 分组方式，默认按天；存 SharedPreferences 持久化 */
    private val _sortMode = MutableStateFlow(
        PhotoSortMode.fromKey(prefs.getString("sort_mode", "day"))
    )
    val sortMode: StateFlow<PhotoSortMode> = _sortMode

    /**
     * 主界面布局类设置变更后，通知毛玻璃背景刷新。
     * 此时设置抽屉通常正展开（GALLERY 通道 covered=true），[BlurBackdrop.requestRefresh]
     * 会记一笔 dirty，等抽屉收起露出干净画面时自动补抓 —— 于是收起后背景就是新布局。
     */
    private fun requestGalleryBackdropRefresh() {
        BlurBackdrop.requestRefresh(BlurBackdrop.Channel.GALLERY)
    }

    fun setSortMode(mode: PhotoSortMode) {
        if (_sortMode.value == mode) return
        _sortMode.value = mode
        prefs.edit().putString("sort_mode", PhotoSortMode.key(mode)).apply()
        requestGalleryBackdropRefresh()
    }

    /** 图片列表是否显示图片名，默认显示；设置页可关 */
    private val _showPhotoNames = MutableStateFlow(prefs.getBoolean("show_names", true))
    val showPhotoNames: StateFlow<Boolean> = _showPhotoNames

    fun setShowPhotoNames(show: Boolean) {
        _showPhotoNames.value = show
        prefs.edit().putBoolean("show_names", show).apply()
    }

    /** 查看大图时是否显示顶部的放大/缩小按键，默认显示；设置页可关（关掉后仍可双指/表冠缩放） */
    private val _showZoomButtons = MutableStateFlow(prefs.getBoolean("show_zoom_buttons", true))
    val showZoomButtons: StateFlow<Boolean> = _showZoomButtons

    fun setShowZoomButtons(show: Boolean) {
        _showZoomButtons.value = show
        prefs.edit().putBoolean("show_zoom_buttons", show).apply()
    }

    /**
     * 视频页是否用表冠调整音量，默认开。
     * 开启后视频页的表冠事件全部拿去调媒体音量（并弹音量胶囊），不再滚抽屉列表；
     * 关闭则维持原状 —— 表冠在抽屉露出时滚播放控制列表。
     */
    private val _crownVolume = MutableStateFlow(prefs.getBoolean("crown_volume", true))
    val crownVolume: StateFlow<Boolean> = _crownVolume

    fun setCrownVolume(on: Boolean) {
        _crownVolume.value = on
        prefs.edit().putBoolean("crown_volume", on).apply()
    }

    /**
     * 抽屉毛玻璃背景开关，默认开。
     * 关了之后设置 / 大图 / 编辑三处抽屉都退回纯色背板 —— 老设备 GPU 吃力时可以关掉省电。
     */
    private val _blurBackdrop = MutableStateFlow(prefs.getBoolean("blur_backdrop", true))
    val blurBackdrop: StateFlow<Boolean> = _blurBackdrop

    fun setBlurBackdrop(on: Boolean) {
        _blurBackdrop.value = on
        prefs.edit().putBoolean("blur_backdrop", on).apply()
    }

    /**
     * 图片列表里的 GIF 要不要动。
     *
     * 只影响**列表**：点开看大图时 GIF 一律按动图播，不受这个开关约束 ——
     * 用户要的是"列表里安静一点，点开还是动的"。
     */
    private val _animateGifs = MutableStateFlow(prefs.getBoolean("animate_gifs", true))
    val animateGifs: StateFlow<Boolean> = _animateGifs

    fun setAnimateGifs(on: Boolean) {
        _animateGifs.value = on
        prefs.edit().putBoolean("animate_gifs", on).apply()
    }

    /**
     * 屏蔽系统手势（仅 Android 10+）。
     *
     * 开启后由 MainActivity 把整个窗口登记成「系统手势排除区」：边缘滑动不再被系统
     * 拿去当返回 / 退出手势，全部交给应用自己的右划返回和抽屉拖动。
     * 低版本没有这套 API，设置里也不会显示这一项。
     */
    private val _blockGestures = MutableStateFlow(prefs.getBoolean("block_gestures", false))
    val blockGestures: StateFlow<Boolean> = _blockGestures

    fun setBlockGestures(on: Boolean) {
        _blockGestures.value = on
        prefs.edit().putBoolean("block_gestures", on).apply()
    }

    /**
     * 防止 Wear OS 系统右划退出（swipe-to-dismiss）。
     *
     * 华为 Watch4 等设备上，从屏幕左边缘右划会被系统当成「关闭当前 Activity」，
     * 直接 finish 掉应用 = 退出软件。这是 Wear OS 的系统级手势，和 Android 10
     * 手势导航（[blockGestures] 的 setSystemGestureExclusionRects）不是一回事，
     * 只能靠主题属性 android:windowSwipeToDismiss=false 关闭。
     *
     * 该值在 MainActivity.onCreate 里于 super.onCreate 之前读取，用于 setTheme；
     * 主题属性只在窗口创建时生效，所以设置页切换后会 recreate() 重建窗口。
     * 默认开启（防止误退出），保存 key 独立于其它开关。
     */
    private val _blockSwipeDismiss = MutableStateFlow(prefs.getBoolean("block_swipe_dismiss", true))
    val blockSwipeDismiss: StateFlow<Boolean> = _blockSwipeDismiss

    fun setBlockSwipeDismiss(on: Boolean) {
        _blockSwipeDismiss.value = on
        prefs.edit().putBoolean("block_swipe_dismiss", on).apply()
    }

    /**
     * 切换「防右划退出」需要 recreate() 重建窗口才能应用新主题。
     * ViewModel 跨 recreate 存活，用这个一次性标志在重建后把设置抽屉重新展开，
     * 免得用户切完开关被打回主界面。
     */
    var reopenSettingsAfterRecreate = false

    /**
     * 使用系统返回手势：开启后由应用接管系统的返回事件（BackHandler）。
     *
     * 背景：部分手表把「屏幕中间右划」识别成系统返回手势，而系统默认行为是直接
     * finish 掉 Activity = 退出软件，用户以为「中间右划退出了 App」。开启本项后，
     * 系统返回统一走应用自己的逐层返回逻辑：大图/编辑/更新 → 上一层，设置二级页 → 一级页，
     * 栈底（相册）才放行给系统退出。默认开启。
     */
    private val _useSystemBack = MutableStateFlow(prefs.getBoolean("use_system_back", true))
    val useSystemBack: StateFlow<Boolean> = _useSystemBack

    fun setUseSystemBack(on: Boolean) {
        _useSystemBack.value = on
        prefs.edit().putBoolean("use_system_back", on).apply()
    }

    /**
     * 屏幕形状：自动 / 圆屏 / 方屏。
     *
     * 系统 `SCREENLAYOUT_ROUND` 在部分设备上不准；而且圆屏那套「列表中间放大、
     * 上下淡出」在方屏上并不好看，所以允许手动指定。选方屏后整屏铺满、不做居中放大。
     */
    private val _screenShape = MutableStateFlow(
        ScreenShape.fromKey(prefs.getString("screen_shape", ScreenShape.AUTO.key))
    )
    val screenShape: StateFlow<ScreenShape> = _screenShape

    fun setScreenShape(shape: ScreenShape) {
        _screenShape.value = shape
        prefs.edit().putString("screen_shape", shape.key).apply()
    }

    /**
     * 最近一次点击的缩略图在屏幕上的矩形（px，相对窗口根布局）。
     * 只用于大图页的入场动画：从缩略图位置放大到全屏。不做状态观察，读一次即可。
     */
    var viewerOrigin: androidx.compose.ui.geometry.Rect? = null

    /**
     * 最近一次点击的那张缩略图 painter（Coil 已经解码在内存里的那张）。
     *
     * 大图页第一帧直接拿它铺满全屏来播入场动画：解码大图要几十到上百毫秒，
     * 若等大图出来再画，用户先看到的是黑屏，动画等于白播。
     * 缩略图先顶上，大图加载完成后再淡入替换，观感就是「点下去立刻放大」。
     */
    var viewerThumb: androidx.compose.ui.graphics.painter.Painter? = null

    /**
     * 全局提示：所有操作反馈统一走黑药丸 InAppToast（与删除提示同一个通道），
     * 不再用 Material Snackbar / 系统 Toast，避免同一个应用里出现三种提示样式。
     */
    private val _deleteToast = MutableStateFlow<String?>(null)
    val deleteToast: StateFlow<String?> = _deleteToast
    fun clearDeleteToast() { _deleteToast.value = null }

    /** 任意页面弹一条黑药丸提示 */
    fun showToast(text: String) { _deleteToast.value = text }

    /**
     * 主界面 / 最近删除的水平翻页进度：`currentPage + currentPageOffsetFraction`。
     * 连续值（0f..1f），底部索引条据此实时插值，而不是等翻完页才跳变。
     *
     * 刻意用 Compose 的 [mutableFloatStateOf] 而不是 StateFlow：
     * 这个值滑动时每帧都在变，走 StateFlow + collectAsState 会让读取它的整个
     * 界面作用域（MainActivity 里那一整棵树，含设置抽屉、相册两页）每帧重组一次，
     * 表上就是「两屏之间滑动很卡」。改成 SnapshotState 后，只要读取点放在
     * 绘制阶段（索引条的 Canvas），每帧只触发重绘，不触发任何重组。
     */
    val pageProgress = androidx.compose.runtime.mutableFloatStateOf(0f)

    fun setPageProgress(p: Float) {
        if (!p.isFinite()) return
        if (kotlin.math.abs(pageProgress.floatValue - p) > 0.001f) pageProgress.floatValue = p
    }


    // ── 启动自动检查到的新版本 ──
    /** 冷启动联网检测到的新版本；更新页读取后立即清空，避免下次手动进入时重复展示 */
    private val _pendingUpdate = MutableStateFlow<ReleaseInfo?>(null)
    val pendingUpdate: StateFlow<ReleaseInfo?> = _pendingUpdate

    fun setPendingUpdate(info: ReleaseInfo) { _pendingUpdate.value = info }

    fun consumePendingUpdate() { _pendingUpdate.value = null }

    // ── 多选状态 ──
    /**
     * 选图器模式：被外部 ACTION_PICK / ACTION_GET_CONTENT 拉起。
     * 常驻多选，底部操作栏只剩「确定」；确定后把选中的 uri 返回给调用方。
     */
    private val _pickerMode = MutableStateFlow(false)
    val pickerMode: StateFlow<Boolean> = _pickerMode

    /** 是否处于多选模式 */
    private val _selectionMode = MutableStateFlow(false)
    val selectionMode: StateFlow<Boolean> = _selectionMode

    /** 已选中的照片 uri 集合 */
    private val _selectedUris = MutableStateFlow<Set<String>>(emptySet())
    val selectedUris: StateFlow<Set<String>> = _selectedUris

    fun enterPickerMode() {
        _pickerMode.value = true
        _selectionMode.value = true
        _selectedUris.value = emptySet()
    }

    fun exitPickerMode() {
        _pickerMode.value = false
        _selectionMode.value = false
        _selectedUris.value = emptySet()
    }

    fun enterSelectionMode(uri: String) {
        _selectionMode.value = true
        _selectedUris.value = setOf(uri)
    }

    fun exitSelectionMode() {
        // 选图器模式下多选不能退出，只清空选择（底部没有取消键，这是兜底）
        if (_pickerMode.value) {
            _selectedUris.value = emptySet()
            return
        }
        _selectionMode.value = false
        _selectedUris.value = emptySet()
    }

    fun toggleSelected(uri: String) {
        val cur = _selectedUris.value
        _selectedUris.value = if (uri in cur) cur - uri else cur + uri
    }

    fun setSelected(uris: Collection<String>) {
        _selectedUris.value = uris.toSet()
    }

    /** 在已有选择基础上追加（用于滑动框选，不清除之前选中的） */
    fun addSelected(uris: Collection<String>) {
        if (uris.isEmpty()) return
        val cur = _selectedUris.value
        val next = cur + uris
        // 没有真正新增就不要动 state：否则每个移动事件都会触发一次全列表重组
        if (next.size != cur.size) _selectedUris.value = next
    }

    /** 从已选中移除（滑动快捷取消选择用） */
    fun removeSelected(uris: Collection<String>) {
        if (uris.isEmpty()) return
        val cur = _selectedUris.value
        val next = cur - uris.toSet()
        if (next.size != cur.size) _selectedUris.value = next
    }

    // ── 最近删除（回收站）──

    private val _trashPhotos = MutableStateFlow<List<Photo>>(emptyList())
    val trashPhotos: StateFlow<List<Photo>> = _trashPhotos

    private val _keepDays = MutableStateFlow(trashRepo.loadKeepDays())
    val keepDays: StateFlow<Long> = _keepDays

    fun setKeepDays(days: Long) {
        _keepDays.value = days
        trashRepo.saveKeepDays(days)
    }

    /**
     * 从最近删除恢复图片时是否保留原来的拍摄日期，默认开（保持原有行为）。
     * 关掉后恢复的图片日期改为恢复当时的时间。
     */
    private val _restoreKeepOriginalDate = MutableStateFlow(prefs.getBoolean("restore_keep_date", true))
    val restoreKeepOriginalDate: StateFlow<Boolean> = _restoreKeepOriginalDate

    fun setRestoreKeepOriginalDate(on: Boolean) {
        _restoreKeepOriginalDate.value = on
        prefs.edit().putBoolean("restore_keep_date", on).apply()
    }

    /** 进入最近删除页时刷新（顺带按保留时长清理过期项） */
    fun refreshTrash() {
        viewModelScope.launch {
            trashRepo.purgeExpired()
            _trashPhotos.value = trashRepo.listPhotos()
        }
    }

    fun restoreTrash(photo: Photo) {
        viewModelScope.launch {
            val result = trashRepo.restore(photo, _restoreKeepOriginalDate.value)
            _deleteToast.value = if (result != null)
                "已恢复${if (photo.isVideo) "视频" else "图片"}到原目录" else "恢复失败"
            if (result != null) {
                // 软删除项：原图从未删，取消隐藏即可让它原样回到相册（id/uri/日期全保留）
                if (result.wasSoftDelete && result.originalUri.isNotBlank()) {
                    setHiddenPhotoUris(_hiddenPhotoUris.value - result.originalUri)
                }
                refreshTrash()
                refresh()
            }
        }
    }

    /** 批量恢复：单次串行处理 + 一次刷新，避免多协程并发覆盖导致底部几张恢复不掉 */
    fun restoreTrashBatch(photos: List<Photo>) {
        if (photos.isEmpty()) return
        viewModelScope.launch {
            val result = trashRepo.restoreBatch(photos, _restoreKeepOriginalDate.value)
            _deleteToast.value = if (result.count > 0)
                "已恢复${resultText(result.count, photos)}到原目录" else "恢复失败"
            if (result.count > 0) {
                if (result.unhideUris.isNotEmpty()) {
                    setHiddenPhotoUris(_hiddenPhotoUris.value - result.unhideUris.toSet())
                }
                refreshTrash()
                refresh()
            }
        }
    }

    /**
     * 回收站彻底删除：第一次删除时原图已被系统真正删掉，这里只清备份。
     * 兼容旧版软删除项（原图仍在 MediaStore）：先用系统确认弹窗删原图，再清备份。
     */
    fun deleteTrashForever(photos: List<Photo>) {
        if (photos.isEmpty()) return
        val softUris = trashRepo.softDeleteUris(photos)
        pendingForeverPhotos = photos
        pendingForeverMode = true
        if (_inAppDelete.value) {
            // 应用内删除：旧软删项的原图也直接删，不弹系统确认窗
            viewModelScope.launch {
                if (softUris.isNotEmpty()) {
                    val want = softUris.map { it.toString() }.toSet()
                    val targets = _allPhotos.value.filter { it.uri.toString() in want }
                    if (targets.isNotEmpty()) repo.deletePhotos(targets)
                }
                finishTrashForever()
            }
            return
        }
        val sender = if (softUris.isNotEmpty()) repo.createSystemDeleteRequest(softUris) else null
        if (sender != null) {
            _deleteRequest.value = SystemDeleteRequest(sender, ++deleteRequestId)
        } else {
            // 无软删除原图（或系统弹窗拉不起）：直接清备份
            finishTrashForever()
        }
    }

    private var pendingForeverPhotos: List<Photo> = emptyList()
    /** 当前系统删除弹窗是否服务于「回收站彻底删除旧软删项」，用于和真删回调分流 */
    private var pendingForeverMode = false

    private fun finishTrashForever() {
        val photos = pendingForeverPhotos
        pendingForeverPhotos = emptyList()
        pendingForeverMode = false
        if (photos.isEmpty()) return
        viewModelScope.launch {
            val n = trashRepo.deleteForever(photos)
            _deleteToast.value = "已彻底删除${resultText(n, photos)}"
            refreshTrash()
        }
    }

    // ── 删除（第一次删除即真删：先备份，再走系统确认弹窗真删原图）──

    /**
     * 系统删除请求。带自增 id 而不是直接放 IntentSender —— 同一次删除可能连续触发，
     * 用 id 保证 UI 侧每次都能收到一个「新」事件去拉起弹窗。
     */
    data class SystemDeleteRequest(val sender: IntentSender, val id: Long)

    private val _deleteRequest = MutableStateFlow<SystemDeleteRequest?>(null)
    val deleteRequest: StateFlow<SystemDeleteRequest?> = _deleteRequest

    /** 从看图抽屉发起的删除成功后发一次，UI 据此退出看图页 */
    private val _viewerDeleteDone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val viewerDeleteDone: SharedFlow<Unit> = _viewerDeleteDone

    /** 本次删除是否来自看图抽屉：成功后除了刷新，还要通知退出看图 */
    private var deleteFromViewer = false
    /** 本次待删的全部照片（拉不起系统弹窗时兜底直接删） */
    private var pendingAll: List<Photo> = emptyList()
    /** 本次删除已写进回收站的备份文件名（用户取消系统弹窗时据此回滚） */
    private var pendingTrashNames: List<String> = emptyList()
    /** 系统弹窗确认后仍需应用自己删的私有文件 */
    private var pendingPrivate: List<Photo> = emptyList()
    /** 本次待删总数（用于提示文案） */
    private var pendingCount: Int = 0

    private var deleteRequestId = 0L

    /**
     * 从看图抽屉删除当前这一张：复用系统确认弹窗（先备份进最近删除，再真删原图）。
     * 不走多选模式，直接把待删集合设为这一张。
     */
    fun deleteOneFromViewer(photo: Photo) {
        val targets = listOf(photo)
        pendingCount = targets.size
        pendingAll = targets
        deleteFromViewer = true
        startRealDelete(targets)
    }

    /**
     * 删除选中的照片：第一次删除就真删原图。
     *
     * MediaStore 里的照片不直接 delete，而是用 MediaStore.createDeleteRequest 生成
     * 系统确认弹窗（Android 11+ 官方推荐）：用户点「删除」后由系统完成删除，
     * 应用无需 WRITE/MANAGE_EXTERNAL_STORAGE，也不会被权限卡住。
     * 删除前先把字节备份进回收站（供恢复），用户取消则回滚备份、原图不动。
     * 应用私有目录导入的照片不进系统弹窗，确认后顺带删掉。
     */
    fun deleteSelected() {
        val uris = _selectedUris.value
        if (uris.isEmpty()) return
        val targets = _allPhotos.value.filter { it.uri.toString() in uris }
        if (targets.isEmpty()) {
            exitSelectionMode()
            return
        }
        pendingCount = targets.size
        pendingAll = targets
        startRealDelete(targets)
    }

    /** 备份 + 生成系统删除弹窗；共用给多选删除和看图抽屉删除。 */
    private fun startRealDelete(targets: List<Photo>) {
        pendingForeverMode = false
        viewModelScope.launch {
            // 删除前先把原图备份进回收站（字节 + 文件名/时间）；备份失败则整个删除作废，
            // 绝不出现「删了找不回」。真删项的备份 softDeleted=false，恢复时重新 insert。
            val backup = trashRepo.backup(targets)
            if (!backup.ok) {
                _deleteToast.value = "备份失败，已取消删除"
                pendingCount = 0
                pendingAll = emptyList()
                deleteFromViewer = false
                // 文件夹删除作废，不要留到下一次删除时误挂撤销信息
                pendingFolderDelete = null
                exitSelectionMode()
                return@launch
            }
            pendingTrashNames = backup.names
            if (_inAppDelete.value) {
                // 应用内删除：不拉起系统确认窗，直接 ContentResolver.delete / File.delete。
                // 需要在设置里授予「所有文件访问权限」，否则会删不掉（下面 doDelete 会提示）。
                pendingPrivate = emptyList()
                doDelete(targets)
            } else {
                val plan = repo.buildDeletePlan(targets)
                pendingPrivate = plan.privatePhotos
                val sender = repo.createSystemDeleteRequest(plan.mediaUris)
                if (sender != null) {
                    _deleteRequest.value = SystemDeleteRequest(sender, ++deleteRequestId)
                } else {
                    // 旧系统/无系统弹窗或全是私有图：直接真删（含 MediaStore 与私有文件）
                    pendingPrivate = emptyList()
                    doDelete(targets)
                }
            }
        }
    }

    /** UI 拉起系统删除弹窗后的回调；confirmed = 用户在系统弹窗里点了删除。 */
    fun onDeleteRequestResult(confirmed: Boolean) {
        _deleteRequest.value = null
        // 回收站彻底删除旧软删项：系统已删原图，这里清备份，不走真删流程
        if (pendingForeverMode) {
            if (confirmed) finishTrashForever()
            else {
                pendingForeverPhotos = emptyList()
                pendingForeverMode = false
                _deleteToast.value = "已取消删除"
            }
            return
        }
        val priv = pendingPrivate
        val total = pendingCount
        // 先留下待删集合：提示文案要按图片/视频构成来写（不能一概说「张图片」）
        val deleted = pendingAll
        pendingPrivate = emptyList()
        pendingAll = emptyList()
        val backupNames = pendingTrashNames
        pendingTrashNames = emptyList()
        pendingCount = 0
        if (!confirmed) {
            // 用户取消：回滚回收站备份，原图保持不动
            trashRepo.rollback(backupNames)
            _deleteToast.value = "已取消删除"
            deleteFromViewer = false
            pendingFolderDelete = null
            return
        }
        viewModelScope.launch {
            // 系统已经真删掉 MediaStore 里的照片，这里只需清理私有原文件；
            // 备份留在回收站，随时可恢复。
            repo.deletePrivatePhotos(priv)
            _deleteToast.value = "已删除${resultText(total, deleted)}"
            finishFolderUndo(backupNames)
            exitSelectionMode()
            refreshTrash()
            refresh()
            if (deleteFromViewer) {
                deleteFromViewer = false
                _viewerDeleteDone.emit(Unit)
            }
        }
    }

    /** 系统删除弹窗拉不起来时的兜底（机型阉割 / URI 被拒）：直接真删。 */
    fun onDeleteRequestUnavailable() {
        _deleteRequest.value = null
        // 彻底删除模式弹窗拉不起：没有系统删除能力，原图（旧软删项）删不掉，
        // 只清备份并提示，避免误走真删逻辑把回收站备份回滚掉。
        if (pendingForeverMode) {
            finishTrashForever()
            return
        }
        val all = pendingAll
        pendingPrivate = emptyList()
        pendingAll = emptyList()
        pendingCount = 0
        doDelete(all)
    }

    /** 无系统弹窗时的直接真删兜底；删失败则回滚备份。 */
    private fun doDelete(targets: List<Photo>) {
        viewModelScope.launch {
            if (targets.isEmpty()) {
                _deleteToast.value = "删除失败"
                trashRepo.rollback(pendingTrashNames)
                pendingTrashNames = emptyList()
                deleteFromViewer = false
                pendingFolderDelete = null
                exitSelectionMode()
                return@launch
            }
            val ok = repo.deletePhotos(targets)
            if (ok > 0) {
                // 真删成功：备份留在回收站
                _deleteToast.value = "已删除${resultText(ok, targets)}"
                finishFolderUndo(pendingTrashNames)
            } else {
                // 一张都没删掉：回滚备份，提示失败
                trashRepo.rollback(pendingTrashNames)
                _deleteToast.value = if (_inAppDelete.value)
                    "删除失败：请到设置授予「所有文件访问权限」后重试"
                else "删除失败"
                pendingFolderDelete = null
            }
            pendingTrashNames = emptyList()
            pendingCount = 0
            exitSelectionMode()
            refreshTrash()
            refresh()
            if (deleteFromViewer) {
                deleteFromViewer = false
                _viewerDeleteDone.emit(Unit)
            }
        }
    }

    /**
     * 表冠增量事件流。
     *
     * 注意：这里必须是**事件流（SharedFlow）**而不是可累加的 StateFlow。
     * 之前用 `_crownDelta.value += delta` 把增量累加成一个总位移，UI 再按
     * `scrollBy(-crownDelta * 6f)` 滚动相对量 —— 累加值只会越来越大，
     * 屏幕滚到底后无论怎么转都"没反应"（这正是 OPPO 模式表冠失效的根因）。
     * 改成每次事件独立投递，UI 收到多少就滚多少。
     */
    private val _crownEvents = MutableSharedFlow<Float>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val crownEvents: SharedFlow<Float> = _crownEvents

    /**
     * 只有「真的转表冠」才会进来的事件流。
     *
     * 有些表把表冠映射成方向键 / 音量键，走的是 [pushCrownFromKey]。那些事件的符号
     * 与真实旋转相反（按键 + 是正的，旋转正方向却是负的），凡是跟方向有关的用途
     * （比如视频音量）都必须用这条流，不能混用。
     */
    private val _rotaryEvents = MutableSharedFlow<Float>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val rotaryEvents: SharedFlow<Float> = _rotaryEvents

    /** 音量键：语义化方向，+1 = 加大，-1 = 减小（与按键物理标注一致） */
    private val _volumeKeys = MutableSharedFlow<Int>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val volumeKeys: SharedFlow<Int> = _volumeKeys

    /**
     * 表冠增量投递：每个事件原样投递，不做任何累积或离散化。
     * 下游 [CrownScroll] 照搬 f-x：收到即 scrollBy，即时跟手、无阻尼。
     */
    fun pushCrown(delta: Float) {
        if (delta == 0f || !delta.isFinite()) return
        _crownEvents.tryEmit(delta)
        _rotaryEvents.tryEmit(delta)
    }

    /** 表冠被映射成按键时投递：只喂滚动，不进 [rotaryEvents]（方向语义不同）。 */
    fun pushCrownFromKey(delta: Float) {
        if (delta == 0f || !delta.isFinite()) return
        _crownEvents.tryEmit(delta)
    }

    /** 音量键：+1 / -1 */
    fun pushVolumeKey(step: Int) {
        if (step == 0) return
        _volumeKeys.tryEmit(if (step > 0) 1 else -1)
    }

    /** 表冠诊断：最近一次收到的原始运动事件，设置页实时显示，帮用户判断哪种模式有效 */
    private val _crownDebug = MutableStateFlow<String?>(null)
    val crownDebug: StateFlow<String?> = _crownDebug

    fun reportCrownDebug(info: String) { _crownDebug.value = info }

    /** 表冠模式（OPPO / 华为三星）与灵敏度，设置页读写 */
    private val _crownMode = MutableStateFlow<CrownMode>(CrownPrefs.load(app).first)
    val crownMode: StateFlow<CrownMode> = _crownMode

    private val _crownSpeed = MutableStateFlow(CrownPrefs.load(app).second)
    val crownSpeed: StateFlow<Float> = _crownSpeed

    /** 表冠缩放方向反转：false=现状（顺着转放大），true=方向相反。只影响缩放，不影响列表滚动。 */
    private val _zoomInvertCrown = MutableStateFlow(CrownPrefs.loadZoomInvert(app))
    val zoomInvertCrown: StateFlow<Boolean> = _zoomInvertCrown

    fun setCrownConfig(mode: CrownMode, speed: Float) {
        _crownMode.value = mode
        _crownSpeed.value = speed.coerceIn(CrownPrefs.SPEED_MIN, CrownPrefs.SPEED_MAX)
        CrownPrefs.save(getApplication(), mode, _crownSpeed.value)
    }

    fun setZoomInvert(invert: Boolean) {
        _zoomInvertCrown.value = invert
        CrownPrefs.saveZoomInvert(getApplication(), invert)
    }

    init {
        refresh()
    }

    /** 最近一次扫描的诊断信息（设置页「扫描诊断」展示） */
    private val _scanReport = MutableStateFlow(com.watchgallery.app.data.ScanReport())
    val scanReport: StateFlow<com.watchgallery.app.data.ScanReport> = _scanReport

    fun refresh() {
        viewModelScope.launch {
            _isLoading.value = true
            val result = repo.scan()
            _allPhotos.value = result.photos
            _visibleCount.value = pageSize
            _albums.value = repo.toAlbums(result.photos)
            _scanReport.value = result.report
            _isLoading.value = false
            // 当前打开的文件夹如果已经不存在（照片被删光），退回文件夹列表
            val open = _openFolder.value
            if (open != null && result.photos.none { it.folderPath == open }) _openFolder.value = null
        }
    }

    /** 滑到列表底部时追加下一批，避免一次性渲染全部照片 */
    fun loadMore() {
        val total = totalCountFlow.value
        val current = _visibleCount.value
        if (current >= total) return
        _visibleCount.value = (current + pageSize).coerceAtMost(total)
    }

    /** 取视频缩略图（IO 解码；GalleryScreen 在 Dispatchers.IO 里调用） */
    fun videoThumbnail(photo: Photo, sizePx: Int): android.graphics.Bitmap? = repo.videoThumbnail(photo, sizePx)

    /**
     * 预热「另一屏」首屏缩略图。
     *
     * 图片页 ↔ 视频页横向滑动时，pager 的相邻页虽然会提前组合（beyondBoundsPageCount），
     * 但首屏那十几张真正解码出来仍需时间：图片走 Coil、视频要抓首帧，
     * 等滑到位才开始解，就是「滑过去先白一片、然后一张张蹦出来」。
     * 这里在后台先把它们解码进各自的缓存（Coil 内存缓存 / 视频首帧缓存），
     * 滑到时直接命中，等于零等待。
     *
     * 只取前 [count] 张（首屏量级），不会把整个列表都读一遍。
     */
    fun prefetchThumbs(list: List<Photo>, count: Int, cellPx: Int) {
        if (list.isEmpty() || count <= 0 || cellPx <= 0) return
        val app = getApplication<Application>()
        val targets = list.take(count)
        viewModelScope.launch(Dispatchers.IO) {
            for (p in targets) {
                if (p.isVideo) {
                    // 视频：抓首帧（内部有内存缓存，重复调用几乎无开销）
                    runCatching { repo.videoThumbnail(p, cellPx) }
                } else {
                    // 图片：先用 Coil 解一遍。请求参数与网格里的完全一致（同 data、同 size），
                    // Coil 的内存缓存 key 因此相同，网格正式组合时直接命中缓存不重新解码。
                    runCatching {
                        coil.Coil.imageLoader(app).enqueue(
                            coil.request.ImageRequest.Builder(app)
                                .data(p.uri)
                                .size(cellPx, cellPx)
                                .build()
                        )
                    }
                }
            }
        }
    }

    /** 从系统文件选择器导入照片（复制进应用私有目录，之后一定读得到） */
    fun importPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isLoading.value = true
            val ok = repo.importFromUris(uris)
            _deleteToast.value = if (ok > 0) "已导入 $ok 张照片" else "导入失败"
            val result = repo.scan()
            _allPhotos.value = result.photos
            _visibleCount.value = pageSize
            _albums.value = repo.toAlbums(result.photos)
            _scanReport.value = result.report
            _isLoading.value = false
            // 当前打开的文件夹如果已经不存在（照片被删光），退回文件夹列表
            val open = _openFolder.value
            if (open != null && result.photos.none { it.folderPath == open }) _openFolder.value = null
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        prefs.edit().putString("theme", when (mode) {
            ThemeMode.DARK -> "dark"
            ThemeMode.LIGHT -> "light"
            ThemeMode.SYSTEM -> "system"
        }).apply()
    }

    /** 循环切换主题：夜间 -> 白天 -> 跟随系统 -> 夜间 */
    fun cycleTheme() {
        val next = when (_themeMode.value) {
            ThemeMode.DARK -> ThemeMode.LIGHT
            ThemeMode.LIGHT -> ThemeMode.SYSTEM
            ThemeMode.SYSTEM -> ThemeMode.DARK
        }
        setThemeMode(next)
    }

    /**
     * 对原图应用全部编辑并保存。
     * source 为已解码的原始 Bitmap（编辑页持有），adjustments/rotation/flip/strokes/crop 顺序执行。
     */
    fun saveEditedImage(
        source: Bitmap,
        adjustments: EditAdjustments,
        rotation: Int,
        flipH: Boolean,
        flipV: Boolean,
        cropRect: android.graphics.RectF?,
        strokes: List<Stroke>,
        texts: List<com.watchgallery.app.edit.TextStamp> = emptyList(),
        onDone: (Boolean) -> Unit
    ) {
        viewModelScope.launch {
            try {
                var bmp: Bitmap = source
                if (cropRect != null) bmp = ImageEditor.crop(bmp, cropRect)
                if (rotation != 0) bmp = ImageEditor.rotate(bmp, rotation.toFloat())
                if (flipH) bmp = ImageEditor.flip(bmp, true)
                if (flipV) bmp = ImageEditor.flip(bmp, false)
                bmp = ImageEditor.applyAdjustments(bmp, adjustments)
                if (strokes.isNotEmpty()) bmp = ImageEditor.drawStrokes(bmp, strokes)
                if (texts.isNotEmpty()) bmp = ImageEditor.drawTexts(bmp, texts)

                val name = "WatchGallery_${System.currentTimeMillis()}.png"
                val uri = ImageSaver.saveToGallery(getApplication(), bmp, name)
                _deleteToast.value = if (uri != null) "已保存到相册" else "保存失败"
                if (uri != null) {
                    // 新照片已经写进 MediaStore，重新扫描一次，
                    // 这样退回列表页时立刻能看到刚保存的这张
                    refresh()
                }
                onDone(uri != null)
            } catch (e: Exception) {
                _deleteToast.value = "保存失败：${e.message}"
                onDone(false)
            }
        }
    }


    /**
     * 重命名：成功 → 刷新列表；需要系统授权 → 把 IntentSender 交给界面去拉起。
     */
    fun renamePhoto(
        photo: Photo,
        newName: String,
        onResult: (ok: Boolean, needPermission: IntentSender?) -> Unit
    ) {
        viewModelScope.launch {
            when (val r = repo.rename(photo, newName)) {
                is com.watchgallery.app.data.RenameOutcome.Ok -> {
                    _deleteToast.value = "已重命名为 $newName"
                    refresh()
                    onResult(true, null)
                }
                is com.watchgallery.app.data.RenameOutcome.NeedPermission -> {
                    onResult(false, r.sender)
                }
                else -> {
                    _deleteToast.value = "重命名失败（系统不允许修改这张照片）"
                    onResult(false, null)
                }
            }
        }
    }


    /** 解码 Uri 为 Bitmap（按最大边采样，避免 OOM） */
    fun decodeUri(uri: Uri, maxSize: Int = 1600): Bitmap? {
        return try {
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 1 }
            val raw = getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts)
            } ?: return null
            ImageEditor.thumbnail(raw, maxSize)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * 媒体构成文案：「3 张图片」「2 个视频」「2 张图片、1 个视频」。
 * 图片论「张」、视频论「个」，混合时两段都写，避免删除视频却提示「已删除 N 张图片」。
 */
private fun mediaCountText(list: List<Photo>): String {
    val img = list.count { !it.isVideo }
    val vid = list.count { it.isVideo }
    return when {
        img > 0 && vid > 0 -> "$img 张图片、$vid 个视频"
        vid > 0 -> "$vid 个视频"
        img > 0 -> "$img 张图片"
        else -> "0 项"
    }
}

/**
 * 删除/恢复结果文案：全部成功时按真实构成写（图片几张、视频几个）；
 * 部分失败时数量对不上构成，退回中性的「N 项」。
 */
private fun resultText(done: Int, list: List<Photo>): String =
    if (done == list.size) mediaCountText(list) else "$done 项"
