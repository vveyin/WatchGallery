package com.watchgallery.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.compose.rememberAsyncImagePainter
import com.watchgallery.app.data.CollectionEntry
import com.watchgallery.app.data.FolderEntry
import com.watchgallery.app.data.Photo
import com.watchgallery.app.theme.AppColors
import com.watchgallery.app.util.CrashLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil

/**
 * 多选手势方向判定的最小位移（px）：离开起点超过这个距离才判定方向，
 * 判定一次即锁定到手指抬起，避免中途来回摆动导致滚动/选取反复切换。
 */
private const val SELECT_DIRECTION_SLOP = 20f

/** 分页预加载提前量：还剩这么多排就加载下一批 */
private const val PRELOAD_ROWS = 5

/**
 * 跨屏预热的条数：约等于圆表首屏能看到的格子数（1~3 列 × 3~4 排）。
 * 只预热这么多，滑过去正好够铺满一屏，不会为了「预加载」把整个列表都解码一遍。
 */
private const val PREFETCH_SCREEN_ITEMS = 9

/** 视频时长显示：m:ss 或 h:mm:ss */
private fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val s = total % 60
    val m = (total / 60) % 60
    val h = total / 3600
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun mediaPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        Manifest.permission.READ_MEDIA_IMAGES
    else
        Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasMediaPermission(context: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(context, mediaPermission()) == PackageManager.PERMISSION_GRANTED

/**
 * 相册主界面 —— 正方形网格列表（列数可配置，默认两列）。
 * 全屏铺满，靠「中间行大、上下行淡出」的缩放自然避开表盘弧边。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    isRound: Boolean,
    crownEvents: Flow<Float> = emptyFlow(),
    animateGifs: Boolean = true,
    /** 模糊背景开关：图集详情抽屉的玻璃背板与设置抽屉同款 */
    blurEnabled: Boolean = true,
    onPhotoClick: (Photo) -> Unit,
    onVideoClick: (Photo) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onCheckUpdate: () -> Unit = {},
    /**
     * 设置抽屉是否**还盖着屏幕**（含正在滑入 / 滑出的过程，不只是「设置开着」）。
     * 盖着时不演列数动画，等抽屉真正离开屏幕再演 —— 否则动画会在抽屉背后演完，
     * 露出来时已经是最终列数，看起来就是瞬间跳变。
     */
    settingsOpen: Boolean = false,
    /**
     * 「设置」作为视频右边第四屏时这里渲染真正的设置界面（由 MainActivity 传入）。
     * 参数是这一屏专属的表冠事件流：只有翻到第四屏、且没有浮层时才给。
     */
    settingsPage: @Composable (Flow<Float>) -> Unit = {},
    /** 设置第四屏是否停在一级菜单：进了二级页就关掉横向翻页，免得翻到视频屏 */
    settingsPageAtRoot: Boolean = true,
    /** 选图器模式：被外部 ACTION_PICK / GET_CONTENT 拉起，底部常驻多选栏且只给「确定」 */
    pickerMode: Boolean = false,
    /** 选图器模式点「确定」：把当前选中的图片 uri 返回给调用方 */
    onPickerConfirm: () -> Unit = {}
) {
    val context = LocalContext.current
    // 多选「加入图集」浮层要自己抓一帧当毛玻璃底，需要 window
    val view = LocalView.current
    val window = remember(view) { view.context.findHostActivity()?.window }
    // 手指此刻是否按在屏幕上：抓毛玻璃底图要等「没人碰屏幕」时才干净
    var touchActive by remember { mutableStateOf(false) }
    val photos by viewModel.photos.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val report by viewModel.scanReport.collectAsState()
    val visibleCount by viewModel.visibleCount.collectAsState()
    val totalCount by viewModel.totalCountFlow.collectAsState()
    val gridColumns by viewModel.gridColumns.collectAsState()
    val sortMode by viewModel.sortMode.collectAsState()
    val showPhotoNames by viewModel.showPhotoNames.collectAsState()
    val selectionMode by viewModel.selectionMode.collectAsState()
    val selectedUris by viewModel.selectedUris.collectAsState()
    val viewMode by viewModel.viewMode.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val openFolder by viewModel.openFolder.collectAsState()
    val folderPhotos by viewModel.folderPhotos.collectAsState()
    val mixedMedia by viewModel.mixedMedia.collectAsState()
    val videoPhotos by viewModel.videoPhotos.collectAsState()
    val vmPage by viewModel.currentPage.collectAsState()
    // 视频屏自己的文件夹视图（与图片屏的 openFolder 互不干扰）
    val videoFolders by viewModel.videoFolders.collectAsState()
    val openVideoFolder by viewModel.openVideoFolder.collectAsState()
    val videoFolderPhotos by viewModel.videoFolderPhotos.collectAsState()
    val hiddenFolderPaths by viewModel.hiddenFolders.collectAsState()

    // ── 图集：一屏独立的「篮子」列表，成员只是照片 uri，不动文件路径 ──
    val collectionEntries by viewModel.collectionEntries.collectAsState()
    val collectionMode by viewModel.collectionMode.collectAsState()
    // 磁贴网格自己的列数与「是否允许捏合」开关（和照片列表的每排张数分开）
    val tileColumns by viewModel.tileColumns.collectAsState()
    val tilePinch by viewModel.tilePinchEnabled.collectAsState()
    val openCollectionId by viewModel.openCollection.collectAsState()
    val collectionPhotos by viewModel.collectionPhotos.collectAsState()
    // 是否停在某个图集的详情页（二级菜单）：这一屏不参与 pager 横向翻页
    val collectionDetail = openCollectionId != null
    // 详情页对应的图集条目：抽屉标题、详细信息、重命名/删除都拿它
    val openCollectionEntry = collectionEntries.firstOrNull { it.id == openCollectionId }
    // 图集详情自己的抽屉（详细信息 / 重命名 / 删除），与设置抽屉同一套跟手升降
    val collectionDrawer = rememberDrawerState(false)
    // 图集详情抽屉里的「详细信息」弹窗
    var showCollectionDetail by remember { mutableStateOf(false) }
    // 离开详情页（右划返回 / 删除 / 隐藏）时把抽屉收回去、弹窗关掉，
    // 下次进来是干净的收起态，也不会残留一个悬空的「详细信息」。
    LaunchedEffect(collectionDetail) {
        if (!collectionDetail) {
            collectionDrawer.snap(false)
            showCollectionDetail = false
        }
    }
    // 图集首页 / 详情之间的横向进度（0 = 详情不在；屏宽 = 详情完全铺满）。
    // 首页始终在组合里，靠这条进度做「跟手缩小、变暗」，进出详情都不重建首页。
    val collectionSwipe = remember { SwipeProgress(0f) }
    val collectionSwipeScope = rememberCoroutineScope()
    // 入场动画是否已把进度摆到右缘外。没摆好之前，首页不能按进度做缩放 ——
    // 那一刻进度还是 0，会算成「详情已完全铺满」，首页直接瞬移到 0.90/半透明的终态，
    // 下一帧再跳回原样重新演，看起来就是点击后图集「瞬移到返回动画开始的位置」。
    var collectionEntered by remember { mutableStateOf(false) }
    if (!collectionDetail) collectionEntered = false

    // 三屏：0 = 图集，1 = 图片，2 = 视频。共同展示开启时只有前两屏（图片里已含视频）。
    // 「显示方式 = 视频右边第四屏」时再补一屏设置：3 = 设置。
    // 初始停在「主页设置」选的那一屏：选图集就从图集开始，选图片列表就从图片开始。
    val settingsPlacement by viewModel.settingsPlacement.collectAsState()
    val settingsAsPage = settingsPlacement == GalleryViewModel.SettingsPlacement.PAGE
    // 设置页的页码：普通是第四屏（3）；图片视频合并展示时没有视频屏，它顶到第三屏（2）
    val settingsPageIndex = viewModel.settingsPageIndex
    val pageCount = when {
        mixedMedia -> if (settingsAsPage) 3 else 2
        settingsAsPage -> 4
        else -> 3
    }
    val pagerState = rememberPagerState(
        initialPage = viewModel.startPage.coerceAtMost(pageCount - 1),
        pageCount = { pageCount }
    )
    // 屏数变少（比如从「第四屏」切回「底部抽屉」）时，当前页可能越界：
    // 立刻收回到最后一屏，别停在已经不存在的设置页上。
    LaunchedEffect(pageCount) {
        if (pagerState.currentPage > pageCount - 1) {
            pagerState.animateScrollToPage(pageCount - 1)
        }
    }
    // 索引条与 pager 双向同步：pager 滑动 → 写回 ViewModel（供底部索引条读），
    // ViewModel 被外部改（如开关切换）→ 让 pager 跟到对应页。
    LaunchedEffect(pagerState.currentPage) {
        viewModel.setCurrentPage(pagerState.currentPage)
    }
    // 连续翻页进度（currentPage + offsetFraction）实时写给底部索引条：
    // 手指拖到一半时索引条就跟着变，不用等翻完页
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage + pagerState.currentPageOffsetFraction }
            .collect { viewModel.setPageProgress(it) }
    }
    LaunchedEffect(vmPage) {
        if (pagerState.currentPage != vmPage && vmPage < pageCount) {
            pagerState.animateScrollToPage(vmPage)
        }
    }

    // ── 毛玻璃底图：只有「界面静止 + 手指没按着屏幕 + 满 100ms」才抓 ──
    // 抓图的本质是给窗口拍一张照：正在滑、正在缩放、手指还压着，拍下来都是半帧脏画面。
    // 所以等三种条件同时满足再等 100ms —— 既躲开动画尾帧，也躲开「刚抬手还有惯性」。
    // 停在设置页本身绝不抓：那拍下来就是把设置自己糊成背景，越刷越黑。
    LaunchedEffect(blurEnabled, window, settingsAsPage, settingsPageIndex) {
        if (!blurEnabled || window == null) return@LaunchedEffect
        snapshotFlow {
            Triple(pagerState.isScrollInProgress, touchActive, pagerState.settledPage)
        }
            .distinctUntilChanged()
            .collect { (scrolling, touch, page) ->
                if (page == settingsPageIndex) {
                    // 设置页在画面上：关掉抓图门，别的路径（改排序、换主题触发的刷新）
                    // 也不会把设置拍成底图。
                    if (settingsAsPage) {
                        BlurBackdrop.setCovered(true, BlurBackdrop.Channel.GALLERY)
                    }
                    return@collect
                }
                if (scrolling || touch) return@collect
                // 静止且没有触摸：再守 100ms，确认不是「刚划完还没抬手」
                delay(100)
                if (pagerState.isScrollInProgress || touchActive) return@collect
                if (pagerState.settledPage == settingsPageIndex) return@collect
                if (viewModel.currentPage.value == settingsPageIndex) return@collect
                if (settingsAsPage) {
                    BlurBackdrop.setCovered(false, BlurBackdrop.Channel.GALLERY)
                }
                BlurBackdrop.capture(window, BlurBackdrop.Channel.GALLERY)
            }
    }

    // 图集页的表冠归属：同一串表冠事件不能既滚抽屉又滚照片网格。
    // 抽屉露出一点 → 归抽屉；详细信息弹窗打开 → 归弹窗；都没开 → 归网格。
    val collectionCrown: Flow<Float> =
        if (pagerState.currentPage == viewModel.PAGE_COLLECTIONS) crownEvents else emptyFlow()
    val collectionDrawerVisible by remember {
        derivedStateOf { collectionDrawer.progress.floatValue > 0.002f }
    }

    // 缩略图取帧器固定住身份：以前是每次重组都新建一个 lambda 传进列表，
    // 列表里每张视频的 produceState 把 lambda 当 key，于是任何一次重组（滑动翻页、
    // 多选状态变化、设置项改动…）都会把一屏视频的首帧重新解一遍 —— 这是切屏卡顿的元凶。
    val videoThumbProvider = remember(viewModel) {
        { p: Photo, px: Int -> viewModel.videoThumbnail(p, px) }
    }

    // 两屏交叉预热：停在图片页时先把视频页首屏的缩略图抓出来，停在视频页时反过来预取图片。
    // 不是把整个列表都加载，只取首屏量级（数量见 PREFETCH_SCREEN_ITEMS），
    // 保证滑过去的那一刻格子已经能立刻显示出来。
    val prefetchDensity = LocalDensity.current
    val prefetchCellPx = with(prefetchDensity) {
        (LocalConfiguration.current.screenWidthDp.dp.toPx() / gridColumns.toFloat())
            .toInt().coerceAtLeast(96)
    }
    LaunchedEffect(pagerState.currentPage, mixedMedia, photos, videoPhotos, prefetchCellPx) {
        // 图片屏与视频屏互为预热对象；图集屏是列表、切过去再点开才铺图，
        // 所以停在图集屏时只把图片屏预热好即可。
        viewModel.prefetchThumbs(photos, PREFETCH_SCREEN_ITEMS, prefetchCellPx)
        if (!mixedMedia) viewModel.prefetchThumbs(videoPhotos, PREFETCH_SCREEN_ITEMS, prefetchCellPx)
    }

    // 文件夹列表的滚动状态提升到父级：进入子文件夹、右滑返回时复用同一个实例，
    // 退出子文件夹后列表仍停在原来的位置（否则新建的 LazyListState 从顶部开始）。
    val folderListState = rememberLazyListState()
    // 视频屏的文件夹列表用独立滚动状态：两页可能同时组合，共用一个 LazyListState 会互相干扰
    val videoFolderListState = rememberLazyListState()
    // 图集列表的滚动状态（独立一份，与文件夹列表互不干扰）
    val collectionListState = rememberLazyListState()

    var permissionGranted by remember { mutableStateOf(hasMediaPermission(context)) }
    var needSettings by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }

    // ── 创建 / 删除文件夹弹窗 ──
    var showCreateFolder by remember { mutableStateOf(false) }
    var pendingDeleteFolder by remember { mutableStateOf<FolderEntry?>(null) }
    // 文件夹长按菜单（隐藏 / 重命名 / 删除；重命名只对应用内创建的文件夹显示）
    var folderMenu by remember { mutableStateOf<FolderEntry?>(null) }
    var renameFolderTarget by remember { mutableStateOf<FolderEntry?>(null) }

    // ── 图集：新建 / 重命名 / 隐藏 / 删除 ──
    var showCreateCollection by remember { mutableStateOf(false) }
    // 多选「加入图集」浮层
    var showAddToCollection by remember { mutableStateOf(false) }
    var collectionMenu by remember { mutableStateOf<CollectionEntry?>(null) }
    var pendingDeleteCollection by remember { mutableStateOf<CollectionEntry?>(null) }
    var renameCollectionTarget by remember { mutableStateOf<CollectionEntry?>(null) }
    // 图集多选：与图片多选同一套交互（点右上角复选圈 / 划过连选 / 底部操作栏）
    var collectionSelectionMode by remember { mutableStateOf(false) }
    var selectedCollectionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 多选中切到文件夹形式（会在设置抽屉里改）：磁贴网格没了，多选也没有意义，直接退出
    LaunchedEffect(collectionMode) {
        if (collectionMode != CollectionViewMode.TILE) {
            collectionSelectionMode = false
            selectedCollectionIds = emptySet()
        }
    }
    // 多选时按系统返回：先退出多选，而不是退出应用（详情打开时先退详情，交给全局返回）
    androidx.activity.compose.BackHandler(
        enabled = collectionSelectionMode && !collectionDetail
    ) {
        collectionSelectionMode = false
        selectedCollectionIds = emptySet()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted
        if (granted) {
            needSettings = false
            viewModel.refresh()
        } else {
            val act = context as? Activity
            needSettings = act != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(act, mediaPermission())
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> viewModel.importPhotos(uris) }

    // 系统删除确认弹窗：MediaStore.createDeleteRequest 生成的 IntentSender，
    // 由系统自己的界面询问「删除这些照片？」，用户确认后系统执行删除。
    val deleteRequest by viewModel.deleteRequest.collectAsState()
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onDeleteRequestResult(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(deleteRequest) {
        val sender = deleteRequest?.sender ?: return@LaunchedEffect
        runCatching {
            deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }.onFailure { viewModel.onDeleteRequestUnavailable() }
    }

    fun launchImport() {
        runCatching { importLauncher.launch(arrayOf("image/*")) }
            .onFailure { hint = "系统没有文件选择器，可将照片放到 Pictures 目录后点重新扫描" }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = hasMediaPermission(context)
                permissionGranted = granted
                if (granted) {
                    needSettings = false
                    viewModel.refresh()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // 只观察、不消费：用来判断「此刻手指是否按在屏幕上」（毛玻璃抓图时机）
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = e.changes.any { it.pressed }
                        if (pressed != touchActive) touchActive = pressed
                    }
                }
            }
    ) {
        when {
            !permissionGranted -> PermissionOverlay(
                needSettings = needSettings,
                onRequest = { permissionLauncher.launch(mediaPermission()) },
                onOpenSettings = { openAppSettings(context) }
            )
            photos.isEmpty() && videoPhotos.isEmpty() && isLoading -> CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(30.dp),
                color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp
            )
            photos.isEmpty() && videoPhotos.isEmpty() -> EmptyOverlay(
                summary = report.summary,
                scanCount = "${report.imagesRows}/${report.dirHits}/${report.importedCount}",
                hint = hint,
                onRefresh = { viewModel.refresh() },
                onImport = { launchImport() },
                onOpenSettings = onOpenSettings
            )
            else -> {
                // ── 图片页（原主界面内容）：文件夹视图 / 平铺列表 ──
                val imagePage: @Composable () -> Unit = {
                    when {
                        viewMode == GalleryViewMode.FOLDER && openFolder != null -> SwipeBackContainer(
                            onBack = { viewModel.closeFolder() },
                            // 与文件夹详情同款：从右缘推入，底层列表同步放大回正
                            animateEnter = true,
                            backContent = {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                    FolderList(
                                        folders = folders,
                                        crownEvents = emptyFlow(),
                                        isRound = isRound,
                                        listState = folderListState,
                                        onOpen = { viewModel.openFolder(it.path) },
                                        onCreateFolder = { showCreateFolder = true },
                                        onLongPress = { folderMenu = it }
                                    )
                                }
                            },
                            content = {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                    if (folderPhotos.isEmpty()) {
                                        FolderHint("这个文件夹里已经没有照片了")
                                    } else {
                                        ScalingPhotoList(
                                            items = folderPhotos,
                                            columns = gridColumns,
                                            columnsObscured = settingsOpen,
                                            onColumnsChanged = { viewModel.setGridColumns(it) },
                                            // 表冠只驱动当前显示的那页
                                            crownEvents = if (pagerState.currentPage == viewModel.PAGE_IMAGES) crownEvents else emptyFlow(),
                                            animateGifs = animateGifs,
                                            showNames = showPhotoNames,
                                            hasMore = false,
                                            totalCount = folderPhotos.size,
                                            selectionMode = selectionMode,
                                            selectedUris = selectedUris,
                                            centerScale = isRound,
                                            onLoadMore = {},
                                            onPhotoClick = onPhotoClick,
                                            onRecordOrigin = { rect, painter ->
                                                viewModel.viewerOrigin = rect
                                                viewModel.viewerThumb = painter
                                            },
                                            onOpenPhoto = { uri ->
                                                folderPhotos.firstOrNull { it.uri.toString() == uri }?.let(onPhotoClick)
                                            },
                                            onLongPress = { viewModel.enterSelectionMode(it) },
                                            onToggle = { viewModel.toggleSelected(it) },
                                            onSelectRange = { viewModel.addSelected(it) },
                                            onDeselectRange = { viewModel.removeSelected(it) },
                                            onCancelSelection = { viewModel.exitSelectionMode() },
                                            onDeleteSelected = { viewModel.deleteSelected() },
                                            sortMode = sortMode,
                                            videoThumb = videoThumbProvider
                                        )
                                    }
                                }
                            }
                        )
                        viewMode == GalleryViewMode.FOLDER -> FolderList(
                            folders = folders,
                            crownEvents = if (pagerState.currentPage == viewModel.PAGE_IMAGES) crownEvents else emptyFlow(),
                            isRound = isRound,
                            listState = folderListState,
                            onOpen = { viewModel.openFolder(it.path) },
                            onCreateFolder = { showCreateFolder = true },
                            onLongPress = { folderMenu = it }
                        )
                        else -> ScalingPhotoList(
                            items = photos,
                            title = "照片 · $totalCount",
                            columns = gridColumns,
                                            columnsObscured = settingsOpen,
                            onColumnsChanged = { viewModel.setGridColumns(it) },
                            crownEvents = if (pagerState.currentPage == viewModel.PAGE_IMAGES) crownEvents else emptyFlow(),
                            animateGifs = animateGifs,
                            showNames = showPhotoNames,
                            hasMore = visibleCount < totalCount,
                            totalCount = totalCount,
                            selectionMode = selectionMode,
                            selectedUris = selectedUris,
                            centerScale = isRound,
                            onLoadMore = { viewModel.loadMore() },
                            onPhotoClick = { photo ->
                                if (photo.isVideo) onVideoClick(photo) else onPhotoClick(photo)
                            },
                            onRecordOrigin = { rect, painter ->
                                viewModel.viewerOrigin = rect
                                viewModel.viewerThumb = painter
                            },
                            onOpenPhoto = { uri ->
                                photos.firstOrNull { it.uri.toString() == uri }?.let(onPhotoClick)
                            },
                            onLongPress = { viewModel.enterSelectionMode(it) },
                            onToggle = { viewModel.toggleSelected(it) },
                            onSelectRange = { viewModel.addSelected(it) },
                            onDeselectRange = { viewModel.removeSelected(it) },
                            onCancelSelection = { viewModel.exitSelectionMode() },
                            onDeleteSelected = { viewModel.deleteSelected() },
                            sortMode = sortMode,
                            videoThumb = videoThumbProvider,
                            // 列表已在顶部时继续下拉 → 重新扫描媒体库
                            onRefresh = { viewModel.refresh() },
                            refreshing = isLoading
                        )
                    }
                }

                // ── 视频页（第二屏）：同样支持文件夹视图，点视频进播放器 ──
                val videoPage: @Composable () -> Unit = {
                    when {
                        // 已打开某个视频文件夹：显示该目录的视频网格，右划返回文件夹列表
                        viewMode == GalleryViewMode.FOLDER && openVideoFolder != null -> SwipeBackContainer(
                            onBack = { viewModel.closeVideoFolder() },
                            // 与文件夹详情同款：从右缘推入，底层列表同步放大回正
                            animateEnter = true,
                            backContent = {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                    FolderList(
                                        folders = videoFolders,
                                        crownEvents = emptyFlow(),
                                        isRound = isRound,
                                        listState = videoFolderListState,
                                        onOpen = { viewModel.openVideoFolder(it.path) },
                                        onCreateFolder = { showCreateFolder = true },
                                        onLongPress = { folderMenu = it }
                                    )
                                }
                            },
                            content = {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                    if (videoFolderPhotos.isEmpty()) {
                                        FolderHint("这个文件夹里已经没有视频了")
                                    } else {
                                        ScalingPhotoList(
                                            items = videoFolderPhotos,
                                            columns = gridColumns,
                                            columnsObscured = settingsOpen,
                                            onColumnsChanged = { viewModel.setGridColumns(it) },
                                            crownEvents = if (pagerState.currentPage == viewModel.PAGE_VIDEOS) crownEvents else emptyFlow(),
                                            animateGifs = animateGifs,
                                            showNames = showPhotoNames,
                                            hasMore = false,
                                            totalCount = videoFolderPhotos.size,
                                            selectionMode = selectionMode,
                                            selectedUris = selectedUris,
                                            centerScale = isRound,
                                            onLoadMore = {},
                                            onPhotoClick = onVideoClick,
                                            onRecordOrigin = { rect, painter ->
                                                viewModel.viewerOrigin = rect
                                                viewModel.viewerThumb = painter
                                            },
                                            onOpenPhoto = { uri ->
                                                videoFolderPhotos.firstOrNull { it.uri.toString() == uri }
                                                    ?.let(onVideoClick)
                                            },
                                            onLongPress = { viewModel.enterSelectionMode(it) },
                                            onToggle = { viewModel.toggleSelected(it) },
                                            onSelectRange = { viewModel.addSelected(it) },
                                            onDeselectRange = { viewModel.removeSelected(it) },
                                            onCancelSelection = { viewModel.exitSelectionMode() },
                                            onDeleteSelected = { viewModel.deleteSelected() },
                                            sortMode = PhotoSortMode.NONE,
                                            videoThumb = videoThumbProvider
                                        )
                                    }
                                }
                            }
                        )
                        // 文件夹模式：视频文件夹列表
                        viewMode == GalleryViewMode.FOLDER -> FolderList(
                            folders = videoFolders,
                            crownEvents = if (pagerState.currentPage == viewModel.PAGE_VIDEOS) crownEvents else emptyFlow(),
                            isRound = isRound,
                            listState = videoFolderListState,
                            onOpen = { viewModel.openVideoFolder(it.path) },
                            onCreateFolder = { showCreateFolder = true },
                            onLongPress = { folderMenu = it }
                        )
                        videoPhotos.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("没有视频", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        else -> ScalingPhotoList(
                            items = videoPhotos,
                            title = "视频 · ${videoPhotos.size}",
                            columns = gridColumns,
                                            columnsObscured = settingsOpen,
                            onColumnsChanged = { viewModel.setGridColumns(it) },
                            crownEvents = if (pagerState.currentPage == viewModel.PAGE_VIDEOS) crownEvents else emptyFlow(),
                            animateGifs = animateGifs,
                            showNames = showPhotoNames,
                            hasMore = false,
                            totalCount = videoPhotos.size,
                            // 视频同样支持长按多选 / 滑动框选（选中集合与图片页共用同一套状态）
                            selectionMode = selectionMode,
                            selectedUris = selectedUris,
                            centerScale = isRound,
                            onLoadMore = {},
                            onPhotoClick = onVideoClick,
                            onRecordOrigin = { rect, painter ->
                                viewModel.viewerOrigin = rect
                                viewModel.viewerThumb = painter
                            },
                            onOpenPhoto = { uri ->
                                videoPhotos.firstOrNull { it.uri.toString() == uri }?.let(onVideoClick)
                            },
                            onLongPress = { viewModel.enterSelectionMode(it) },
                            onToggle = { viewModel.toggleSelected(it) },
                            onSelectRange = { viewModel.addSelected(it) },
                            onDeselectRange = { viewModel.removeSelected(it) },
                            onCancelSelection = { viewModel.exitSelectionMode() },
                            onDeleteSelected = { viewModel.deleteSelected() },
                            sortMode = PhotoSortMode.NONE,
                            videoThumb = videoThumbProvider,
                            // 视频列表同样支持顶部下拉重新扫描
                            onRefresh = { viewModel.refresh() },
                            refreshing = isLoading
                        )
                    }
                }

                // ── 图集首页内容：按「图集显示方式」在磁贴 / 文件夹形式之间切换 ──
                val collectionHomeContent: @Composable (Flow<Float>) -> Unit = { crown ->
                    if (collectionMode == CollectionViewMode.TILE) {
                        CollectionTileGrid(
                            collections = collectionEntries,
                            columns = tileColumns,
                            onColumnsChanged = { viewModel.setTileColumns(it) },
                            crownEvents = crown,
                            isRound = isRound,
                            pinchEnabled = tilePinch,
                            onOpen = { viewModel.openCollection(it.id) },
                            onLongPress = { collectionMenu = it },
                            selectionMode = collectionSelectionMode,
                            selectedIds = selectedCollectionIds,
                            onToggleSelect = { id ->
                                selectedCollectionIds =
                                    if (id in selectedCollectionIds) selectedCollectionIds - id
                                    else selectedCollectionIds + id
                            },
                            onSelectDrag = { ids ->
                                selectedCollectionIds = selectedCollectionIds + ids
                            },
                            onResize = { entry, c, r, nc, nr, layout ->
                                viewModel.commitTileResize(entry.id, c, r, nc, nr, layout)
                            },
                            header = {
                                ListTitleBar(
                                    text = "图集 · ${collectionEntries.size}",
                                    isRound = isRound,
                                    // 顶部留白与其余列表一致，切换几屏时标题不会上下跳
                                    modifier = Modifier.padding(top = ListTitleGap),
                                    trailing = {
                                        Box(
                                            modifier = Modifier
                                                .size(26.dp).clip(CircleShape)
                                                .clickable { showCreateCollection = true },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Filled.Add, "新建图集",
                                                modifier = Modifier.size(20.dp), tint = AppColors.Primary)
                                        }
                                    }
                                )
                            }
                        )
                    } else {
                        CollectionList(
                            collections = collectionEntries,
                            crownEvents = crown,
                            isRound = isRound,
                            listState = collectionListState,
                            onOpen = { viewModel.openCollection(it.id) },
                            onCreate = { showCreateCollection = true },
                            onLongPress = { collectionMenu = it }
                        )
                    }
                }

                // ── 图集页（第一屏）：图集列表；点进某个图集后是它的照片网格 ──
                // 图集首页始终是同一个组合（进出详情都不重建）。
                // 旧写法把首页塞进 SwipeBackContainer 的 backContent：进详情时整张磁贴网格
                // 会被重新组合一次，封面图重新走 Coil 请求 —— 第一帧还没拿到固有尺寸，
                // ContentScale.Crop 退化成一比一拉伸，就是「封面横向压扁闪一帧」。
                // 现在首页原地不动，详情只作为上层盖上来，缩/暗仍读同一条进度。
                val collectionPage: @Composable () -> Unit = {
                    val swipePx = with(LocalDensity.current) {
                        LocalConfiguration.current.screenWidthDp.dp.toPx()
                    }.coerceAtLeast(1f)
                    Box(Modifier.fillMaxSize()) {
                        // 底层：图集首页。详情滑入 / 右划时跟手缩小、变暗（与 SwipeBack 同款曲线），
                        // 详情关掉后再缓动回 1.0。
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    // 只有详情在场、且入场进度已摆好时才做「缩小 + 变暗」；
                                    // 详情一关就恢复原样。
                                    if (collectionDetail && collectionEntered) {
                                        val p = (collectionSwipe.value / swipePx).coerceIn(0f, 1f)
                                        val eased = 1f - (1f - p) * (1f - p)
                                        val sc = 0.90f + 0.10f * eased
                                        scaleX = sc
                                        scaleY = sc
                                        translationX = -swipePx * 0.05f * (1f - eased)
                                        alpha = 0.65f + 0.35f * eased
                                    } else {
                                        scaleX = 1f
                                        scaleY = 1f
                                        translationX = 0f
                                        alpha = 1f
                                    }
                                }
                        ) {
                            collectionHomeContent(
                                if (collectionDetail) emptyFlow()
                                else if (pagerState.currentPage == viewModel.PAGE_COLLECTIONS) crownEvents
                                else emptyFlow()
                            )
                        }

                        if (collectionDetail) {
                            // 顶层：图集详情。与文件夹详情同款：从右缘推入、右划返回。
                            // 入栈进度写进共享的 collectionSwipe，底层首页读它做同款缩放。
                            SwipeBackContainer(
                                onBack = {
                                    viewModel.closeCollection()
                                    // 进度归零，下次进详情从 0 开始。
                                    // 此时详情已出栈，首页不再读这条进度，归零不会闪。
                                    collectionSwipeScope.launch { collectionSwipe.snapTo(0f) }
                                },
                                animateEnter = true,
                                offsetX = collectionSwipe,
                                // 入场进度摆到右缘外之后再让首页开始跟手缩放
                                onEnterStart = { collectionEntered = true },
                                // 底层就是上面那份常驻的图集首页，这里留空
                                backContent = {},
                                content = {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                    // 用「图集条目里记的张数」兜一层：切进来那一帧照片列表
                                    // 还没算完（StateFlow 才刚 emit），只看 isEmpty() 会闪一下「图集为空」。
                                    if (collectionPhotos.isEmpty() && (openCollectionEntry?.count ?: 0) == 0) {
                                        // 空图集：明确说「图集为空」，再告诉用户照片从哪儿进来
                                        FolderHint("图集为空\n在大图抽屉点「加入图集」可以把照片放进来\n底部上滑还能重命名或删除这个图集")
                                    } else {
                                        ScalingPhotoList(
                                            items = collectionPhotos,
                                            columns = gridColumns,
                                            columnsObscured = settingsOpen,
                                            onColumnsChanged = { viewModel.setGridColumns(it) },
                                            // 抽屉 / 详细信息弹窗开着时让出表冠，否则转一下会同时滚两处
                                            crownEvents = if (collectionDrawerVisible || showCollectionDetail) emptyFlow()
                                            else collectionCrown,
                                            animateGifs = animateGifs,
                                            showNames = showPhotoNames,
                                            hasMore = false,
                                            totalCount = collectionPhotos.size,
                                            // 图集里不做多选删除：图集只是篮子，删照片请回图片列表，
                                            // 避免「在篮子里删了一张，别的图集里也少了一张」的误操作。
                                            selectionMode = false,
                                            selectedUris = emptySet(),
                                            centerScale = isRound,
                                            onLoadMore = {},
                                            onPhotoClick = { photo ->
                                                if (photo.isVideo) onVideoClick(photo) else onPhotoClick(photo)
                                            },
                                            onRecordOrigin = { rect, painter ->
                                                viewModel.viewerOrigin = rect
                                                viewModel.viewerThumb = painter
                                            },
                                            onOpenPhoto = { uri ->
                                                collectionPhotos.firstOrNull { it.uri.toString() == uri }
                                                    ?.let(onPhotoClick)
                                            },
                                            onLongPress = {},
                                            onToggle = {},
                                            onSelectRange = {},
                                            onDeselectRange = {},
                                            onCancelSelection = {},
                                            onDeleteSelected = {},
                                            sortMode = sortMode,
                                            videoThumb = videoThumbProvider
                                        )
                                    }
                                }
                                }
                            )
                        }
                    }
                }

                // 三屏（共同展示时两屏）：横向滑动切换，纵向滚动与表冠交给各页列表。
                // 多选时禁用翻页，避免横向框选手势被 pager 抢走。
                // 进了图集详情同样禁用：那是「二级菜单」，退出（右划 / 返回）才能回图集列表，
                // 否则横划会整页翻到图片列表，跟文件夹详情的交互完全不是一回事。
                // beyondBoundsPageCount = 1：把相邻那一屏也组合出来（各页列表只组合首屏可见项），
                // 滑过去时列表结构、缩略图请求都已就绪，不会滑到一半才开始建树。
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = !selectionMode && !collectionSelectionMode && !collectionDetail &&
                        // 设置第四屏进了二级页（主题 / 每排照片…）：横向翻页先停掉，
                        // 那一屏的交互是「右划返回上一级」，不是「翻到隔壁视频」
                        !(settingsAsPage && pagerState.currentPage == settingsPageIndex &&
                            !settingsPageAtRoot),
                    beyondBoundsPageCount = 1
                ) { page ->
                    Box(Modifier.fillMaxSize()) {
                        when (page) {
                            viewModel.PAGE_COLLECTIONS -> collectionPage()
                            viewModel.PAGE_IMAGES -> imagePage()
                            settingsPageIndex -> settingsPage(
                                // 表冠只给「当前就是这一屏」的时候：pager 会预先组合邻页，
                                // 不加这个门，转一下表冠会把设置列表和视频列表一起滚。
                                if (pagerState.currentPage == settingsPageIndex) crownEvents
                                else emptyFlow()
                            )
                            else -> videoPage()
                        }
                    }
                }

                // ── 图集详情自己的抽屉：详细信息 / 重命名 / 删除图集 ──
                // 和看图抽屉是**同一份实现**（[ActionDrawer]）：同一条把手、同一张玻璃面板、
                // 同样可表冠滚动的缩放列表 —— 只是按钮换成图集这三个。
                // 只在这一屏出现；设置抽屉的底部把手此时整条隐藏（见 MainActivity）。
                if (collectionDetail) {
                    ActionDrawer(
                        state = collectionDrawer,
                        title = openCollectionEntry?.let { "${it.name} · ${collectionPhotos.size} 张照片" }
                            ?: "图集",
                        blurEnabled = blurEnabled,
                        // 糊的是相册自己那张图（不是大图通道），与设置抽屉同一通道
                        channel = BlurBackdrop.Channel.GALLERY,
                        crownEvents = collectionCrown,
                        // 只有抽屉真的露出来才接管表冠：收起状态下这条列表还在组合里，
                        // 不加这个门，转一下表冠会把照片网格和它一起滚。
                        // 详细信息弹窗开着时也让给弹窗。
                        crownEnabled = { collectionDrawerVisible && !showCollectionDetail }
                    ) {
                        item(key = "collection_detail") {
                            OutlinedButton(
                                onClick = { showCollectionDetail = true },
                                modifier = Modifier
                                    .widthIn(min = 118.dp)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp)
                            ) {
                                Icon(Icons.Filled.Info, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("详细信息", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        item(key = "collection_rename") {
                            OutlinedButton(
                                onClick = {
                                    collectionDrawer.close()
                                    openCollectionEntry?.let { renameCollectionTarget = it }
                                },
                                modifier = Modifier
                                    .widthIn(min = 118.dp)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp)
                            ) {
                                Icon(
                                    Icons.Filled.DriveFileRenameOutline, null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("重命名", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        item(key = "collection_delete") {
                            OutlinedButton(
                                onClick = {
                                    collectionDrawer.close()
                                    openCollectionEntry?.let { pendingDeleteCollection = it }
                                },
                                modifier = Modifier
                                    .widthIn(min = 118.dp)
                                    .height(34.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Icon(Icons.Filled.Delete, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("删除图集", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }

        // 多选模式 / 选图器模式：底部操作栏（覆盖在网格之上）。从屏幕下方滑上来，退出时滑回去
        AnimatedVisibility(
            visible = selectionMode || pickerMode,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(200)) { it } + fadeIn(tween(160)),
            exit = slideOutVertically(tween(150)) { it } + fadeOut(tween(120))
        ) {
            SelectionBar(
                selectedCount = selectedUris.size,
                onDelete = { viewModel.deleteSelected() },
                onCancel = { viewModel.exitSelectionMode() },
                // 选图器模式只显示「确定」；普通多选只在图片页显示「+ 加入图集」
                onAddToCollection = if (!pickerMode && pagerState.currentPage == viewModel.PAGE_IMAGES) {
                    {
                        // 自己抓一帧当前画面做毛玻璃底（不复用大图抽屉那张）
                        window?.let {
                            BlurBackdrop.setCovered(false, BlurBackdrop.Channel.GALLERY)
                            BlurBackdrop.capture(it, BlurBackdrop.Channel.GALLERY)
                        }
                        showAddToCollection = true
                    }
                } else null,
                pickerMode = pickerMode,
                onConfirm = if (pickerMode) onPickerConfirm else null,
                modifier = Modifier
            )
        }

        // 图集多选：底部操作栏（与图片多选同一个组件、同一套出入动画）
        AnimatedVisibility(
            visible = collectionSelectionMode && !collectionDetail &&
                pagerState.currentPage == viewModel.PAGE_COLLECTIONS,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(200)) { it } + fadeIn(tween(160)),
            exit = slideOutVertically(tween(150)) { it } + fadeOut(tween(120))
        ) {
            SelectionBar(
                selectedCount = selectedCollectionIds.size,
                unit = "个图集",
                onDelete = {
                    viewModel.deleteCollections(selectedCollectionIds)
                    collectionSelectionMode = false
                    selectedCollectionIds = emptySet()
                },
                onCancel = {
                    collectionSelectionMode = false
                    selectedCollectionIds = emptySet()
                },
                modifier = Modifier
            )
        }

        // 多选「加入图集」浮层：盖在多选栏之上，二级菜单入场动画
        if (showAddToCollection && selectionMode) {
            AddSelectedToCollectionOverlay(
                viewModel = viewModel,
                isRound = isRound,
                crownEvents = crownEvents,
                onDismiss = { showAddToCollection = false },
                onDone = {
                    showAddToCollection = false
                    viewModel.exitSelectionMode()
                }
            )
        }

        // 创建文件夹：复用重命名弹窗，只改标题 / 确认按钮文字
        if (showCreateFolder && viewMode == GalleryViewMode.FOLDER) {
            RenameDialog(
                initial = "",
                title = "创建文件夹",
                confirmLabel = "创建",
                onDismiss = { showCreateFolder = false },
                onConfirm = { name ->
                    showCreateFolder = false
                    if (viewModel.createFolder(name) == null) {
                        viewModel.showToast("文件夹已存在或名称无效")
                    }
                }
            )
        }

        // 文件夹长按菜单：隐藏 / 重命名 / 删除
        // 重命名只对「应用内创建的文件夹」开放：系统自带目录里可能混着别的应用放的文件，
        // 改名会影响它们，所以只让应用自己建的目录改名。
        folderMenu?.let { target ->
            WatchDialog(
                onDismiss = { folderMenu = null },
                title = target.name,
                cancelLabel = "取消",
                onCancel = { folderMenu = null }
            ) {
                FolderMenuAction(
                    icon = Icons.Filled.VisibilityOff,
                    label = "隐藏"
                ) {
                    viewModel.setFolderHidden(target.path, true)
                    // 正打开着这个文件夹就先退出，避免隐藏后停在空页
                    if (openFolder == target.path) viewModel.closeFolder()
                    if (openVideoFolder == target.path) viewModel.closeVideoFolder()
                    folderMenu = null
                }
                if (viewModel.isCreatedFolder(target.path)) {
                    Spacer(Modifier.height(6.dp))
                    FolderMenuAction(
                        icon = Icons.Filled.DriveFileRenameOutline,
                        label = "重命名"
                    ) {
                        folderMenu = null
                        renameFolderTarget = target
                    }
                }
                Spacer(Modifier.height(6.dp))
                FolderMenuAction(
                    icon = Icons.Filled.Delete,
                    label = "删除文件夹",
                    danger = true
                ) {
                    folderMenu = null
                    pendingDeleteFolder = target
                }
            }
        }

        // 文件夹重命名（只有应用内创建的文件夹会出现这个入口）
        renameFolderTarget?.let { target ->
            RenameDialog(
                initial = target.name,
                title = "重命名文件夹",
                confirmLabel = "确定",
                onDismiss = { renameFolderTarget = null },
                onConfirm = { name ->
                    renameFolderTarget = null
                    if (!viewModel.renameCreatedFolder(target.path, name)) {
                        viewModel.showToast("重命名失败：名称无效或已存在")
                    }
                }
            )
        }

        // ── 图集长按菜单：隐藏 / 重命名 / 删除（和文件夹同一个样式）──
        collectionMenu?.let { target ->
            WatchDialog(
                onDismiss = { collectionMenu = null },
                title = target.name,
                cancelLabel = "取消",
                onCancel = { collectionMenu = null }
            ) {
                FolderMenuAction(
                    icon = Icons.Filled.Checklist,
                    label = "多选"
                ) {
                    collectionMenu = null
                    // 文件夹形式没有多选界面，先切到磁贴（磁贴是默认形式，支持框选）
                    if (collectionMode != CollectionViewMode.TILE) {
                        viewModel.setCollectionMode(CollectionViewMode.TILE)
                    }
                    selectedCollectionIds = setOf(target.id)
                    collectionSelectionMode = true
                }
                Spacer(Modifier.height(6.dp))
                FolderMenuAction(
                    icon = Icons.Filled.VisibilityOff,
                    label = "隐藏"
                ) {
                    viewModel.setCollectionHidden(target.id, true)
                    collectionMenu = null
                }
                Spacer(Modifier.height(6.dp))
                FolderMenuAction(
                    icon = Icons.Filled.DriveFileRenameOutline,
                    label = "重命名"
                ) {
                    collectionMenu = null
                    renameCollectionTarget = target
                }
                Spacer(Modifier.height(6.dp))
                FolderMenuAction(
                    icon = Icons.Filled.Delete,
                    label = "删除图集",
                    danger = true
                ) {
                    collectionMenu = null
                    pendingDeleteCollection = target
                }
            }
        }

        // 重命名图集
        renameCollectionTarget?.let { target ->
            RenameDialog(
                initial = target.name,
                title = "重命名图集",
                confirmLabel = "确定",
                onDismiss = { renameCollectionTarget = null },
                onConfirm = { name ->
                    renameCollectionTarget = null
                    if (!viewModel.renameCollection(id = target.id, name = name)) {
                        viewModel.showToast("图集已存在或名称无效")
                    }
                }
            )
        }

        // 新建图集
        if (showCreateCollection) {
            RenameDialog(
                initial = "",
                title = "新建图集",
                confirmLabel = "创建",
                onDismiss = { showCreateCollection = false },
                onConfirm = { name ->
                    showCreateCollection = false
                    if (viewModel.createCollection(name)) {
                        viewModel.showToast("已新建图集「${name.trim()}」")
                    } else {
                        viewModel.showToast("图集已存在或名称无效")
                    }
                }
            )
        }

        // 图集详情抽屉里的「详细信息」：**复用看图页那个弹窗**，
        // 同一套「标签 → 值」排版、同一块圆内正方形面板、同样能用表冠往下滚。
        if (showCollectionDetail) {
            val createdAt = remember(openCollectionEntry?.createdAt) {
                val ts = openCollectionEntry?.createdAt ?: 0L
                if (ts <= 0L) "—"
                else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
            }
            InfoDialog(
                title = "详细信息",
                rows = listOf(
                    "名称" to (openCollectionEntry?.name ?: "图集"),
                    "照片" to "${collectionPhotos.size} 张",
                    "创建于" to createdAt,
                    "说明" to "图集只是分类，照片仍在原来的文件夹"
                ),
                onClose = { showCollectionDetail = false },
                crownEvents = collectionCrown,
                crownEnabled = { true }
            )
        }

        // 删除图集：只删这个篮子，照片一张都不动
        pendingDeleteCollection?.let { target ->
            WatchDialog(
                onDismiss = { pendingDeleteCollection = null },
                title = "删除图集",
                cancelLabel = "取消",
                confirmLabel = "删除",
                onCancel = { pendingDeleteCollection = null },
                onConfirm = {
                    viewModel.deleteCollection(target.id)
                    pendingDeleteCollection = null
                }
            ) {
                Text(
                    "确定删除图集「${target.name}」吗？\n图集只是归类，里面的 ${target.count} 张照片不会被删除，会回到图片列表。删除后可在设置抽屉「撤销删除」恢复。",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        // 删除文件夹：所有文件夹都可以删，内容先进最近删除，并可在设置抽屉撤销
        pendingDeleteFolder?.let { target ->
            WatchDialog(
                onDismiss = { pendingDeleteFolder = null },
                title = "删除文件夹",
                cancelLabel = "取消",
                confirmLabel = "删除",
                onCancel = { pendingDeleteFolder = null },
                onConfirm = {
                    viewModel.deleteFolder(target.path, target.name)
                    pendingDeleteFolder = null
                }
            ) {
                Text(
                    if (target.count == 0)
                        "确定删除文件夹「${target.name}」吗？\n这是空文件夹，删除后可在设置抽屉「撤销删除」恢复。"
                    else
                        "确定删除文件夹「${target.name}」吗？\n里面的 ${target.count} 项照片/视频会移入最近删除，删除后可在设置抽屉「撤销删除」恢复。",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/**
 * 命中照片：先看是否落在某个 cell 矩形内；不在矩形内时取最近的 cell（间隙内也算）。
 *
 * 关键：cellRects 存的是**未缩放**的布局矩形，而照片实际是按行缩放绘制的
 * （graphicsLayer 中间 1.10 / 边缘 0.78，围绕「屏幕水平中线 + 本行竖直中心」缩放）。
 * 命中判定必须走和绘制完全一致的「视觉矩形」，否则会偏移小半格到一格——
 * 表现就是「点这张的复选圈却选中了上/下一张」。命中检测发生在交互期，
 * 此时条目浮现动画（0.88→1.0）早已结束，按 1.0 算即可。
 */
private fun hitCellOrNearest(
    cellRects: Map<String, Rect>, p: Offset, slop: Float,
    viewportCenterY: Float, screenWidthPx: Float, centerScale: Boolean
): String? {
    var best: String? = null
    var bestDist = Float.MAX_VALUE
    for ((uri, r) in cellRects) {
        val v = visualCellRect(r, viewportCenterY, screenWidthPx, centerScale)
        val dx = maxOf(v.left - p.x, 0f, p.x - v.right)
        val dy = maxOf(v.top - p.y, 0f, p.y - v.bottom)
        val d = if (dx == 0f && dy == 0f) 0f else kotlin.math.hypot(dx, dy)
        if (d < bestDist) {
            bestDist = d
            best = uri
        }
    }
    return if (bestDist <= slop) best else null
}

/**
 * 照片 cell 此刻被 graphicsLayer 缩放后的「视觉矩形」，命中检测统一用它。
 * 缩放公式与绘制处（item 的 graphicsLayer lambda）完全一致，避免两套算法对不上。
 */
private fun visualCellRect(
    cell: Rect, viewportCenterY: Float, screenWidthPx: Float, centerScale: Boolean
): Rect {
    val cy = (cell.top + cell.bottom) / 2f
    val s = if (centerScale && viewportCenterY > 0f) {
        val t = (abs(cy - viewportCenterY) / (viewportCenterY * 1.05f)).coerceIn(0f, 1f)
        1.10f - 0.32f * t * t
    } else 1f
    val px = screenWidthPx / 2f
    return Rect(
        px + (cell.left - px) * s,
        cy + (cell.top - cy) * s,
        px + (cell.right - px) * s,
        cy + (cell.bottom - cy) * s
    )
}

/** 某张照片右上角复选圈的热区，坐标在**视觉矩形**空间里；inset/radius 随该行缩放同步放大。 */
private fun inCheckCircle(
    visualCell: Rect, p: Offset, inset: Float, radius: Float, scale: Float
): Boolean {
    val cx = visualCell.right - inset * scale
    val cy = visualCell.top + inset * scale
    return kotlin.math.hypot(p.x - cx, p.y - cy) <= radius * scale
}

/**
 * 多选模式下的「普通滑动快捷多选」手势（一次按下 → 抬起）。
 *
 * 两个入口共用这一份逻辑，避免两套判定各写一遍、行为还不一致：
 *  - 长按成立后手指还没抬起 → 从长按点起直接接着滑（不用抬手指）；
 *  - 多选覆盖层 → 从按下点起滑。
 *
 * 规则（45° 分界，判定一次即锁定）：
 *  - 横向滑动 = 起点到当前点的矩形覆盖到的照片全部选中；
 *  - 纵向滑动 = 滚动图片列表；
 *  - 横向锁定后再纵向滑动，仍只是扩大选取范围，不会切成滚动；
 *  - 完全没移动 = 轻点，交给 [onTapAt]（打开大图 / 点复选圈切换）。
 */
private suspend fun AwaitPointerEventScope.runSelectionDrag(
    down: PointerInputChange,
    onScroll: (Float) -> Unit,
    onSelectRect: (Offset, Offset) -> Unit,
    allowTap: Boolean,
    onTapAt: (Offset) -> Unit,
    /** 把指针坐标换算到 root 视觉空间供框选用；覆盖层是恒等，长按接续要把 cell 局部坐标换过来。
     *  注意：滚动/方向判定用**原始**局部坐标——graphicsLayer 只作用于绘制，输入坐标本就是未缩放的，
     *  若把 delta 也缩放，滚动量会被放大 1/scale 倍。 */
    mapPoint: (Offset) -> Offset = { it }
) {
    val rawAnchor = down.position
    var last = rawAnchor
    var mode = 0            // 0=未判定 1=纵向滚动 2=横向选取
    var tapped = true
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        change.consume()
        val raw = change.position
        val dx = raw.x - rawAnchor.x
        val dy = raw.y - rawAnchor.y
        if ((raw - rawAnchor).getDistance() > 8f) tapped = false

        if (mode == 0) {
            if (maxOf(abs(dx), abs(dy)) > SELECT_DIRECTION_SLOP) {
                mode = if (abs(dx) > abs(dy)) 2 else 1
                if (mode == 1) onScroll(-dy)      // 补上判定前已移动的纵向距离，起手不丢位移
                else onSelectRect(mapPoint(rawAnchor), mapPoint(raw))
            }
        } else if (mode == 1) {
            onScroll(-(raw.y - last.y))           // 手指往下拖 → 内容往前
        } else {
            onSelectRect(mapPoint(rawAnchor), mapPoint(raw))
        }
        last = raw
        if (!change.pressed) break
    }
    if (allowTap && tapped && mode == 0) onTapAt(mapPoint(rawAnchor))
}

/** 图片列表的一行：要么是跨整行的日期标题，要么是一张照片 */
/**
 * 顶部下拉刷新的提示胶囊：一颗转圈箭头 + 一行小字。
 *
 * 进度用 lambda 传进来、只在绘制阶段读，所以拉动过程中只重绘这一小块，
 * 不会让整个照片网格每帧重组（列表里几十个格子，重组一次很贵）。
 * 文案只在跨过阈值时变一次，用 derivedStateOf 包住。
 */
@Composable
private fun PullRefreshHint(
    pull: () -> Float,
    thresholdPx: Float,
    refreshing: Boolean,
    modifier: Modifier = Modifier
) {
    val spin = rememberInfiniteTransition(label = "pull_refresh_spin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = androidx.compose.animation.core.LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spin"
    )
    val label = remember(thresholdPx) {
        derivedStateOf {
            when {
                refreshing -> "正在扫描"
                pull() >= thresholdPx -> "松手刷新"
                else -> "下拉刷新"
            }
        }
    }
    Row(
        modifier = modifier
            .graphicsLayer {
                val p = (pull() / thresholdPx).coerceIn(0f, 1f)
                alpha = if (refreshing) 1f else p
                // 没拉出来时躲在上面一点，拉的过程里滑到位
                translationY = -(1f - p) * 24.dp.toPx()
            }
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Filled.Refresh,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .size(14.dp)
                .graphicsLayer { rotationZ = if (refreshing) spin.value else 0f }
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label.value,
            color = Color.White,
            fontSize = 10.sp,
            maxLines = 1
        )
    }
}

private sealed class PhotoRow {
    data class Header(val label: String, val key: String) : PhotoRow()
    data class Photo(val photo: com.watchgallery.app.data.Photo) : PhotoRow()
}

/** 把照片按排序方式拆成「日期标题 + 照片」的行序列；不排序时原样平铺。
 *  数据源已按 dateAdded 倒序，因此相同分组键的照片天然相邻，直接顺序扫描即可。 */
private fun buildPhotoRows(items: List<com.watchgallery.app.data.Photo>, mode: PhotoSortMode): List<PhotoRow> {
    if (mode == PhotoSortMode.NONE || items.isEmpty()) return items.map { PhotoRow.Photo(it) }
    val cal = Calendar.getInstance().apply { timeZone = TimeZone.getDefault() }
    val dayFmt = SimpleDateFormat("M月d日", Locale.getDefault())
    val monthFmt = SimpleDateFormat("yyyy年M月", Locale.getDefault())
    val yearFmt = SimpleDateFormat("yyyy年", Locale.getDefault())
    val rows = ArrayList<PhotoRow>(items.size + 8)
    var lastKey: String? = null
    for (photo in items) {
        cal.timeInMillis = photo.dateAdded * 1000L
        val (key, label) = when (mode) {
            PhotoSortMode.DAY -> {
                val y = cal.get(Calendar.YEAR)
                val d = cal.get(Calendar.DAY_OF_YEAR)
                "${y}-${d}" to dayFmt.format(Date(photo.dateAdded * 1000L))
            }
            PhotoSortMode.MONTH -> {
                val key2 = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.MONTH)}"
                key2 to monthFmt.format(Date(photo.dateAdded * 1000L))
            }
            PhotoSortMode.YEAR -> {
                val y = cal.get(Calendar.YEAR)
                "$y" to yearFmt.format(Date(photo.dateAdded * 1000L))
            }
            PhotoSortMode.NONE -> "" to ""
        }
        if (key != lastKey) {
            rows.add(PhotoRow.Header(label, "hdr_$key"))
            lastKey = key
        }
        rows.add(PhotoRow.Photo(photo))
    }
    return rows
}

/** 跨整行的日期标题：左边一小截主色竖条 + 日期文字，圆屏上收窄避免顶到弧边。
 *  与照片 cell 同款：越靠近视口中心越大、越清晰，越远离越小越淡。 */
@Composable
private fun DateHeader(
    label: String,
    centerScale: Boolean,
    gridState: LazyGridState,
    screenHeightPx: Float
) {
    // 圆屏上左右各留一点（缩小到原来的 1/3），让日期文字更贴近左边；方屏不收窄
    val sidePad = if (centerScale) LocalConfiguration.current.screenWidthDp.dp * (0.14f / 3f) else 0.dp
    // 与照片同款的入场浮现
    val appear = remember(label) { Animatable(0f) }
    LaunchedEffect(label) {
        appear.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
    }
    // 本行中心的 root y 坐标，用于算到视口中心的距离；measured 防止滚出顶部时跳回原尺寸
    val headerCenterY = remember(label) { mutableFloatStateOf(0f) }
    val measured = remember(label) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                val pos = coords.positionInRoot()
                headerCenterY.floatValue = pos.y + coords.size.height / 2f
                measured.value = true
            }
            .graphicsLayer {
                // 读滚动状态，使缩放随滚动在绘制阶段实时重算，不触发重组
                gridState.firstVisibleItemIndex
                gridState.firstVisibleItemScrollOffset

                val cy = headerCenterY.floatValue
                val viewportCenter = screenHeightPx / 2f
                if (centerScale && measured.value && viewportCenter > 0f) {
                    val distance = kotlin.math.abs(cy - viewportCenter)
                    val radius = viewportCenter * 1.05f
                    val t = (distance / radius).coerceIn(0f, 1f)
                    val eased = t * t
                    val sc = (1.10f - 0.32f * eased) * (0.88f + 0.12f * appear.value)
                    scaleX = sc
                    scaleY = sc
                    alpha = (1f - 0.55f * t) * appear.value
                    // 本行铺满整宽，锚点取自身中线即屏幕水平中线，与照片整排缩放一致
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                } else {
                    val a = appear.value
                    alpha = a
                    scaleX = 0.88f + 0.12f * a
                    scaleY = 0.88f + 0.12f * a
                }
            }
            .padding(top = 10.dp, bottom = 2.dp, start = sidePad, end = sidePad),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(15.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * 正方形网格照片列表：每排 [columns] 张，越靠近视口中心的「行」越大、上下淡出。
 * 缩放/透明度在 graphicsLayer 绘制阶段按滚动位置实时计算，不触发重组。
 */
@Composable
/**
 * 双指捏合改列数手势。
 *
 * - 单指事件一律放行：网格滚动、单击看大图、长按多选都不受影响。
 * - 一旦检测到第二根手指按下，立即接管：把整串事件 consume 掉，网格不再滚动。
 * - 张开 → 列数减少（图变大），捏合 → 列数增加（图变小），范围 1~10。
 * - 松手后按「视觉列数」吸附（向上取整）：屏幕上看着是几列，松手就停在几列，
 *   不再四舍五入（那样捏到看着 3 列却弹回 2 列），并回写持久化。
 */
private fun Modifier.pointerPinchColumns(
    enabled: Boolean,
    scope: CoroutineScope,
    displayColumns: androidx.compose.runtime.MutableFloatState,
    layoutColumns: androidx.compose.runtime.MutableIntState,
    pinching: androidx.compose.runtime.MutableState<Boolean>,
    haptics: () -> Unit,
    onSnap: (Int) -> Unit
): Modifier = this.pointerInput(enabled) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // 只用前两根手指算距离；出现第二指的那帧才开始接管
        var zoomStarted = false
        var startDist = 1f
        var startColumns = displayColumns.floatValue
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size < 2) {
                // 所有手指抬起。若刚才在缩放，做吸附动画
                if (zoomStarted) {
                    pinching.value = false
                    val from = displayColumns.floatValue
                    // 视觉列数 = ceil(displayColumns)（网格就是按 ceil 排的），
                    // 松手吸附到视觉列数：看着是 3 列就停 3 列，不再四舍五入弹回 2 列。
                    val target = ceil(from).toInt().coerceIn(1, 10)
                    scope.launch {
                        animate(
                            initialValue = from,
                            targetValue = target.toFloat(),
                            animationSpec = tween(220, easing = FastOutSlowInEasing)
                        ) { value, _ -> displayColumns.floatValue = value }
                        onSnap(target)
                    }
                }
                break
            }
            if (!zoomStarted) {
                zoomStarted = true
                pinching.value = true
                startColumns = displayColumns.floatValue
                startDist = (pressed[0].position - pressed[1].position).getDistance().coerceAtLeast(1f)
                haptics()
            }
            val dist = (pressed[0].position - pressed[1].position).getDistance().coerceAtLeast(1f)
            val ratio = dist / startDist
            // 张开 ratio>1 → 列数减少（图片变大）；捏合 ratio<1 → 列数增加
            val v = (startColumns / ratio).coerceIn(1f, 10f)
            displayColumns.floatValue = v
            // 布局列数跟手更新：ceil(视觉列数)，超出的那一列被裁在屏幕右缘之外。
            // 捏合期间两列数字始终一致（视觉列数的小数部分就是「露出多少」），
            // 因此格宽 = 屏宽 / 视觉列数，是一帧一帧连续变大的，不存在重排跳变。
            layoutColumns.intValue = ceil(v).toInt().coerceIn(1, 10)
            // 接管这串指针：阻止 LazyGrid 把它当成滚动
            event.changes.forEach { it.consume() }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ScalingPhotoList(
    items: List<Photo>,
    columns: Int,
    /** 双指捏合吸附到新列数后回调，供外部持久化；不传则只改当前显示 */
    onColumnsChanged: (Int) -> Unit = {},
    crownEvents: Flow<Float>,
    animateGifs: Boolean,
    showNames: Boolean,
    hasMore: Boolean,
    totalCount: Int,
    selectionMode: Boolean,
    selectedUris: Set<String>,
    /** 中间一排放大、上下淡出。圆屏靠它避开弧边；方屏关掉（每张一样大、不透明） */
    centerScale: Boolean = true,
    onLoadMore: () -> Unit,
    onPhotoClick: (Photo) -> Unit,
    onRecordOrigin: (Rect?, androidx.compose.ui.graphics.painter.Painter?) -> Unit,
    onOpenPhoto: (String) -> Unit,
    onLongPress: (String) -> Unit,
    onToggle: (String) -> Unit,
    onSelectRange: (Collection<String>) -> Unit,
    onDeselectRange: (Collection<String>) -> Unit,
    onCancelSelection: () -> Unit,
    onDeleteSelected: () -> Unit,
    /** 排序 / 分组方式：非 NONE 时在每组照片前插入跨整行的日期标题 */
    sortMode: PhotoSortMode = PhotoSortMode.NONE,
    /** 视频缩略图取帧器；仅 when item.isVideo 时调用。返回 null 时显示占位色块 */
    videoThumb: ((Photo, Int) -> android.graphics.Bitmap?)? = null,
    /** 列表顶部标题（跨整行）。null 不显示。图集 / 文件夹详情不传。 */
    title: String? = null,
    /** 被设置抽屉盖住：列数变化先记住旧值，等抽屉收起再动画，避免动画在背后演完 */
    columnsObscured: Boolean = false,
    /** 顶部下拉刷新：非 null 才启用。列表已在顶部再往下拉过阈值，松手就调用它重新扫描。 */
    onRefresh: (() -> Unit)? = null,
    /** 是否正在扫描：转圈提示停在高位，扫完自动收回去 */
    refreshing: Boolean = false
) {
    val gridState = rememberLazyGridState()
    val density = LocalDensity.current
    val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // ── 顶部下拉刷新 ──
    // 列表已经在顶部时，继续往下拉的这段位移不再交给网格（它没得滚），而是变成
    // 「下拉距离」：顶部浮出一个小胶囊提示，拉过阈值松手就重新扫描媒体库。
    var pullPx by remember { mutableFloatStateOf(0f) }
    val pullMaxPx = with(density) { 64.dp.toPx() }
    val pullThresholdPx = with(density) { 46.dp.toPx() }
    val refreshConnection = remember(gridState, onRefresh) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                // 手指往下拉（available.y > 0）且列表已到顶 → 全部用来拉刷新提示
                if (onRefresh != null && available.y > 0f && !gridState.canScrollBackward) {
                    pullPx = (pullPx + available.y * 0.55f).coerceIn(0f, pullMaxPx)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (onRefresh == null || pullPx <= 0f) return Velocity.Zero
                if (pullPx >= pullThresholdPx) {
                    onRefresh()
                    // 停在略高于阈值的位置等扫描结束；refreshing 变 false 后由下面的
                    // LaunchedEffect 收回去 —— 中途收回去会像「刷新被打断了」。
                    animate(
                        pullPx, pullThresholdPx * 0.75f,
                        animationSpec = spring(dampingRatio = 1f, stiffness = 900f)
                    ) { v, _ -> pullPx = v }
                } else {
                    // 没拉够：带一点回弹掉回去
                    animate(
                        pullPx, 0f,
                        animationSpec = spring(dampingRatio = 0.55f, stiffness = 700f)
                    ) { v, _ -> pullPx = v }
                }
                return Velocity.Zero
            }
        }
    }
    // 扫描结束：提示自动收回
    LaunchedEffect(refreshing) {
        if (!refreshing && pullPx > 0f) {
            animate(
                pullPx, 0f,
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 600f)
            ) { v, _ -> pullPx = v }
        }
    }

    // ── 双指捏合改列数 ──────────────────────────────────────────────
    // displayColumns 是「视觉列数」（可带小数）。网格的列宽 = 屏宽 / displayColumns，
    // 于是布局列数取 ceil：例如 3.8 → 布局 4 列，每格宽 = 屏宽/3.8，第 4 列右缘
    // 超出屏幕被裁掉，正好露出 0.8 列 —— 松手前就看到「吸附后的列数」且部分列露出。
    // 因为改的是真实布局宽度（不是绘制期 graphicsLayer），点击/划选坐标天然对齐。
    val displayColumns = remember { mutableFloatStateOf(columns.toFloat()) }
    // 外部（设置项 / 其它页面）改了列数时同步过来；捏合进行中不同步，避免打架
    val pinching = remember { mutableStateOf(false) }
    // 真实布局列数（整数）。它是**独立状态**，不再由 displayColumns 派生：
    //  - 捏合时跟着 ceil(displayColumns) 走（跟手，允许最后一列部分出屏）；
    //  - 外部改列数时**立刻**切到新列数，再由 displayColumns 从旧视觉列数动画追上来。
    // 这样图形尺寸的变化全程由真实布局宽度驱动（格子真的在变大变小，图片被重新
    // 裁剪而不是位图拉伸），和图集磁贴的 cellSize 动画是同一种做法。
    val layoutColumnsState = remember { mutableIntStateOf(columns) }
    val layoutColumns = layoutColumnsState.intValue

    // 卡片圆角随视觉列数等比缩放：单元格宽度 ∝ 1/displayColumns，圆角按相同比例变化，
    // 于是整个卡片轮廓（含圆角）看起来是等比例放大/缩小的，而不是图变小了圆角却不变。
    // 基准取默认 2 列时为 14.dp；1~10 列对应圆角 28dp→2.8dp。
    // 必须用固定基准 2（而非当前持久列数 columns），否则松手吸附后 columns 更新会让
    // 圆角突然跳变；固定基准下 displayColumns 连续变化，圆角全程连续。
    val cardCornerRadius: Dp = 14.dp * (2f / displayColumns.floatValue)

    // 多选慢速拖动产生的滚动增量：手势回调处在受限协程作用域，不能直接调用
    // gridState.scroll{}，故把增量投递到普通协程里再执行滚动。
    val selectionScroll = remember {
        MutableSharedFlow<Float>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
    }
    LaunchedEffect(Unit) {
        selectionScroll.collect { dy -> gridState.scrollBy(dy) }
    }

    // 每张照片的屏幕矩形（px），供滑动刷选判定命中用。key = uri 字符串。
    val cellRects = remember { mutableMapOf<String, Rect>() }

    // 外部（设置滑杆 / 其他页面）改列数：
    //  1. 布局列数**立刻**切到新值 —— 位置重排从这一刻开始（placement 动画补上）；
    //  2. 视觉列数 displayColumns 用 220ms 从旧值动画到新值 —— 格子宽度 = 屏宽 / displayColumns
    //     真的从旧尺寸变到新尺寸（不是位图缩放），图片全程被真实裁剪。
    // 尺寸和位置同一帧起跑、同一条缓动、同样 220ms，合起来才是磁贴那种「边移动边缩放」。
    // 被设置抽屉盖着时先直接跳（反正看不见），等抽屉真滑走再补演，否则演在背后等于没演。
    var pendingCols by remember { mutableStateOf<Float?>(null) }
    // 这条动画要能被「用户开始捏合」打断：否则捏合已经按手指改了列数，
    // 旧动画协程还在往回写 displayColumns，两边打架（表现是捏合时格子忽大忽小）。
    var colsJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(pinching.value) {
        if (pinching.value) colsJob?.cancel()
    }
    LaunchedEffect(columns, columnsObscured) {
        val target = columns.toFloat()
        if (columnsObscured) {
            if (pendingCols == null && displayColumns.floatValue != target) {
                pendingCols = displayColumns.floatValue
            }
            layoutColumnsState.intValue = columns
            displayColumns.floatValue = target
            return@LaunchedEffect
        }
        val from = pendingCols
        pendingCols = null
        layoutColumnsState.intValue = columns
        if (from != null && from != target) displayColumns.floatValue = from
        val start = displayColumns.floatValue
        if (start == target) return@LaunchedEffect
        colsJob?.cancel()
        colsJob = launch {
            animate(
                initialValue = start,
                targetValue = target,
                animationSpec = tween(220, easing = FastOutSlowInEasing)
            ) { value, _ ->
                // 中途开始捏合就立刻让位（捏合自己会接管 displayColumns）
                if (!pinching.value) displayColumns.floatValue = value
            }
        }
    }

    // 每张照片当前那个已解码的缩略图 painter：多选覆盖层里点开大图时，
    // 大图页要拿它当入场动画的第一帧（此时网格 item 的组合可能已被复用）。
    val painterByUri = remember { mutableMapOf<String, androidx.compose.ui.graphics.painter.Painter>() }

    // 多选轻点的判定尺寸（px）：
    //  - 复选圈圆心距 cell 右上角各 5dp+11dp=16dp，热区半径放大到 20dp（手指粗，宁大勿小）；
    //  - 照片本体允许 22dp 的容差，吃掉行缩放（1.10 / 0.78）带来的边界误差。
    val circleInsetPx = with(density) { 16.dp.toPx() }
    val circleRadiusPx = with(density) { 20.dp.toPx() }
    val nearestSlopPx = with(density) { 22.dp.toPx() }

    // 多选覆盖层自身的 root 偏移。cellRects 存的是 positionInRoot()（相对整个应用根），
    // 而覆盖层 pointerInput 的 down.position 是相对覆盖层 Box 的局部坐标。主相册里覆盖层
    // 恰好铺满全屏（偏移为 0）所以 v0.61 看着是对的；回收站列表上方有标题栏 + 保留时长行，
    // 覆盖层原点被顶下去几十像素，局部坐标就比 root 坐标小这一截 —— 表现成「划过下面、
    // 选中的却是上面那张」。这里把覆盖层原点记下来，统一把局部坐标换算成 root 坐标。
    val overlayOrigin = remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    // 手势开始时读取最新的多选状态。不能拿它当 pointerInput 的 key —— 长按进入多选后
    // 状态翻转会让手势协程重启，后续拖动就收不到了。
    val selectionModeState = rememberUpdatedState(selectionMode)
    // 同理：手势里要判断「起点这张是不是已经选了」来定加选/取消，必须读最新值
    val selectedUrisState = rememberUpdatedState(selectedUris)

    // 起点→当前点的矩形覆盖到的照片批量加选 / 批量取消。
    // 四周加 3px，保证纯横向/纵向划动（矩形某一边为 0）也能命中最外一行/列。
    // gestureHits 记录本次手势已处理过的照片，只上报新增的，避免每个移动事件都重建选中集合。
    val gestureHits = remember { mutableSetOf<String>() }
    fun applyRect(a: Offset, b: Offset, deselect: Boolean) {
        val pad = 3f
        val r = Rect(
            left = minOf(a.x, b.x) - pad,
            top = minOf(a.y, b.y) - pad,
            right = maxOf(a.x, b.x) + pad,
            bottom = maxOf(a.y, b.y) + pad
        )
        val fresh = ArrayList<String>(4)
        for ((uri, cell) in cellRects) {
            // 用视觉矩形判定，和看到的照片边界一致
            val v = visualCellRect(cell, screenHeightPx / 2f, screenWidthPx, centerScale)
            if (v.overlaps(r) && gestureHits.add(uri)) fresh.add(uri)
        }
        if (fresh.isNotEmpty()) {
            if (deselect) onDeselectRange(fresh) else onSelectRange(fresh)
        }
    }

    // 表冠滚动：照搬 f-x，事件到达直接 scrollBy，即时跟手、无阻尼。
    // 关键：必须调用 LazyGridState.scrollBy（内部按像素即时滚动、不触发 overscroll 弹簧），
    // 而不是 gridState.scroll{} 里那套会走 fling/overscroll 的 ScrollScope — 后者滚到
    // 边界时会触发 Compose 的回弹动画，正是「滚动完向反方向弹一小段」的根因。
    CrownScroll(crownEvents) { step ->
        gridState.scrollBy(step)
    }

    // 按排序方式把照片拆成「日期标题 + 照片」的行序列。不排序时就是照片本身。
    val photoRows = remember(items, sortMode) { buildPhotoRows(items, sortMode) }

    // 快滑到底就预加载下一批：屏幕底部那一排和当前最后一张照片之间还剩
    // [PRELOAD_ROWS] 排的距离时就开始加载，不用等真的滚到最后一条。
    //
    // 这里必须把 photoRows.size / hasMore / columns 当 remember 的 key：
    // 旧写法是 remember { derivedStateOf { ... } }，lambda 在**首次组合**时就把
    // items（空列表）和 hasMore（false）捕获死了 —— 之后列表怎么变，判断里用的
    // 永远是「hasMore = false」，所以底部那行「继续下滑加载更多」一直挂着却从不加载。
    val needMore by remember(photoRows.size, hasMore, columns) {
        derivedStateOf {
            if (!hasMore) return@derivedStateOf false
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                ?: return@derivedStateOf false
            last >= photoRows.size - columns * PRELOAD_ROWS
        }
    }
    // 列数一变，needMore 的阈值（columns × PRELOAD_ROWS）就瞬间翻转：10 列 → 1 列
    // 时阈值一下缩小几十条，立刻回调 onLoadMore 会让列表数据「在同一帧里增长」，
    // 正好撞上因列数变化而重新布局的 LazyGrid，二次 measure 时容易把已放置过的
    // 节点再 place 一次（闪退）。这里错开一拍再确认，正常滚到底几乎无感。
    LaunchedEffect(needMore) {
        if (!needMore) return@LaunchedEffect
        delay(160)
        if (needMore) onLoadMore()
    }

    // 尺寸改用普通 Box + onSizeChanged 读取，**不用** BoxWithConstraints。
    // BoxWithConstraints 内部是 SubcomposeLayout，它的 content 在「测量阶段」执行；
    // 而这里要读 displayColumns（列数）算网格宽度。设置里改「每排照片」是瞬间跳变，
    // 会在测量过程中让子组合失效、重入布局，把已经放置过的节点再 place 一次，抛
    // IllegalStateException: Place was called on a node which was placed already（闪退）。
    // 换成 onSizeChanged 后，尺寸变化只触发普通重组，不会再重入测量阶段。
    var listSize by remember { mutableStateOf(IntSize.Zero) }
    Box(modifier = Modifier.fillMaxSize().clipToBounds().onSizeChanged { listSize = it }) {
        // 首帧还没量出尺寸时用屏幕尺寸兜底（这本就是全屏列表），第二帧起用实测值
        val boxWidth = if (listSize.width > 0) with(density) { listSize.width.toDp() }
                       else LocalConfiguration.current.screenWidthDp.dp
        val boxHeight = if (listSize.height > 0) with(density) { listSize.height.toDp() }
                        else LocalConfiguration.current.screenHeightDp.dp
        // 圆屏：靠大上/下留白把网格推到圆的「内接矩形」可视区，避开上下弧边。
        // 长屏（手机等方屏）：centerScale=false，不需要这个留白——原来照用圆屏的
        // 公式算，boxHeight 一大顶部就空出近半屏。改成从顶部开始，只留一点点边距。
        val edgePad = if (centerScale) (boxHeight / 2 - 72.dp).coerceAtLeast(24.dp)
                      else 12.dp
        // 方屏：顶部留白改成 ListTitleGap，让网格里的标题与图集列表、文件夹列表
        // 的标题落在同一条基线上（翻页时标题不再上下跳）。
        // 圆屏保持 edgePad —— 那是为了把照片推进圆形可视区的必要留白，不能动。
        val topPad = if (centerScale) edgePad else ListTitleGap
        // 关掉 Compose 的过度滚动回弹（stretch/glow）：表冠滚到列表边界时它会把内容
        // 拉出再弹回，表现就是「滚动完向相反方向滚一小段」。f-x 的 Material2 LazyColumn
        // 没有这套效果，这里显式关闭以对齐它的硬停止手感。
        @OptIn(ExperimentalFoundationApi::class)
        CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
        // 网格真实宽度 = 屏宽 × 布局列数 / 视觉列数。displayColumns 为整数时正好铺满屏幕；
        // 有小数字（如 3.8）时网格比屏幕宽，超出的最后一列被上层 Box 裁掉，实现「部分露出」。
        val gridWidth = boxWidth * layoutColumns / displayColumns.floatValue
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(layoutColumns),
            modifier = Modifier.width(gridWidth).height(boxHeight)
                // 下拉刷新：挂在网格外层，列表到顶后再往下拉的那段位移由它接管
                .nestedScroll(refreshConnection)
                // 双指捏合改列数：单指完全放行给网格滚动/点击；一旦识别双指就接管并 consume，
                // 阻止滚动。捏合中只改 displayColumns（真实布局宽度随之变），松手吸附到整数列。
                .pointerPinchColumns(
                    enabled = !selectionMode,
                    scope = scope,
                    displayColumns = displayColumns,
                    layoutColumns = layoutColumnsState,
                    pinching = pinching,
                    haptics = {},
                    onSnap = { snapped -> onColumnsChanged(snapped) }
                ),
            // 不在手势进行中切换 userScrollEnabled：长按进入多选时切换会重建滚动节点、
            // 打断正在进行的指针手势（v0.26 卡死崩溃的另一个诱因）。
            // 多选模式下覆盖层会消费掉全部事件，网格本来就滚不动，交给覆盖层手动滚动。
            userScrollEnabled = true,
            contentPadding = PaddingValues(
                start = 10.dp, top = topPad, end = 10.dp, bottom = edgePad
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            // 横向间隔取原来的一半（8dp → 4dp）：列宽随之变宽、照片变大，
            // 而左右 contentPadding 不变，所以整排的外沿位置保持原样。
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (title != null) {
                // 顶部标题：与图集列表、文件夹列表同一套规格（ListTitleBar），
                // 跨整行，高度 / 字号 / 留白全部一致
                item(span = { GridItemSpan(maxLineSpan) }, key = "list_title") {
                    ListTitleBar(
                        text = title,
                        modifier = Modifier.scalingItem("list_title", scale = false)
                    )
                }
            }
            items(
                items = photoRows,
                key = { row -> when (row) {
                    is PhotoRow.Header -> row.key
                    is PhotoRow.Photo -> row.photo.uri.toString()
                } },
                // 日期标题跨满整行：必须用 maxLineSpan（当前实际列数），
                // 不能用 GridItemSpan(layoutColumns) 这个「绝对列数」。
                // 绝对列数在列数跳变时会和旧的测量结果错位（比如 measure 时是 10 列、
                // place 时已成 1 列，剩余列数算成负数），LazyGrid 就会把同一个节点
                // 放进布局两次，抛 IllegalStateException: Place was called on a node
                // which was placed already —— 也就是「调完每排照片数就闪退」。
                // maxLineSpan 永远等于当前列数，天然不会错位。
                span = { row -> if (row is PhotoRow.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) }
            ) { row ->
              when (row) {
                is PhotoRow.Header -> {
                    DateHeader(
                        label = row.label,
                        centerScale = centerScale,
                        gridState = gridState,
                        screenHeightPx = screenHeightPx
                    )
                }
                is PhotoRow.Photo -> {
                val photo = row.photo
                // 滚出屏幕被回收时清掉矩形，避免复制剩余项里残留旧坐标、划选误中屏幕外的照片
                DisposableEffect(photo.uri) {
                    onDispose { cellRects.remove(photo.uri.toString()) }
                }
                // 缩略图：按单元格像素解码（不按原图），GIF 是否动由设置决定。
                // 关闭动图时强制走 BitmapFactoryDecoder —— 它只解第一帧，
                // 于是列表里是静态封面，点开看大图仍然是动的。
                //
                // 尺寸按「目标列数」算，不用动画中的 displayColumns：后者每帧都在变，
                // 会让每个可见格子每一帧都发一次新的 Coil 请求（一路重新解码），
                // 列数动画被解码卡成一段一段，看着就像还是在跳变。
                val cellPx = (screenWidthPx / columns.toFloat()).toInt().coerceAtLeast(96)
                // 视频：Coil 解不了视频 Uri，单独在 IO 线程取首帧做缩略图；图片仍走 Coil。
                // key 里只能放「数据相关」的值（uri / 格子像素）：把取帧 lambda 也当 key 的话，
                // 外层每次重组都会换一个 lambda 实例，produceState 就被重启、首帧重解一遍。
                val videoThumbLatest = rememberUpdatedState(videoThumb)
                val videoFrame by produceState<android.graphics.Bitmap?>(
                    initialValue = null, photo.uri, cellPx
                ) {
                    val fetch = videoThumbLatest.value
                    if (photo.isVideo && fetch != null) {
                        value = withContext(Dispatchers.IO) { fetch(photo, cellPx) }
                    }
                }
                val thumbModel = remember(photo.uri, animateGifs, cellPx) {
                    // 视频不给 Coil 发请求：Coil 解不了视频 Uri，请求只会走一遍
                    // 打开 → 解码失败 → 回退的完整流程，白白占 IO 与 CPU。
                    // 视频的首帧由上面的 videoFrame 提供，这里留空即可。
                    if (photo.isVideo) null else {
                        val b = coil.request.ImageRequest.Builder(context)
                            .data(photo.uri)
                            .size(cellPx, cellPx)
                        if (!animateGifs) b.decoderFactory(coil.decode.BitmapFactoryDecoder.Factory())
                        b.build()
                    }
                }
                val coilPainter = rememberAsyncImagePainter(thumbModel)
                val thumbPainter = if (photo.isVideo && videoFrame != null) {
                    remember(videoFrame) { BitmapPainter(videoFrame!!.asImageBitmap()) }
                } else coilPainter
                SideEffect { painterByUri[photo.uri.toString()] = thumbPainter }
                DisposableEffect(photo.uri) {
                    onDispose { painterByUri.remove(photo.uri.toString()) }
                }
                // 本单元格的长按信号：由 detectTapGestures 置位，拖动接续的协程读取
                val longPressed = remember { mutableStateOf(false) }
                // 同一排的所有照片共享一个「排缩放值」，并以屏幕水平中线为锚点统一缩放，
                // 这样整排是连在一起放大/缩小的，而不是每张照片各自以自身中心缩。
                val rowCenterY = remember { mutableFloatStateOf(-1f) }
                val leftX = remember { mutableFloatStateOf(0f) }
                val cellWidth = remember { mutableFloatStateOf(1f) }
                val measured = remember { mutableStateOf(false) }
                // 条目浮现缓动：新出现在列表里的条目淡入 + 轻微放大回正（220ms）。
                // 进列表、翻页加载、从文件夹视图切回来时，照片都是「浮现」出来的
                // 而不是硬贴上去；uri 不变的条目刷新列表时不重播。
                val appear = remember(photo.uri.toString()) { Animatable(0f) }
                LaunchedEffect(photo.uri.toString()) {
                    appear.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
                }
                Box(
                    modifier = Modifier
                        // 位置：交给 LazyGrid 自己的 placement 动画（跨列/跨行换位时从旧格滑到新格）。
                        // 尺寸：由 layoutColumns + displayColumns 驱动的**真实布局宽度**负责，
                        // 和 placement 同一帧起跑、同一条 220ms 缓动 —— 这才是磁贴那种
                        // 「边移动边缩放」，而不是「先跳大小再滑位置」。
                        .animateItemPlacement(tween(220, easing = FastOutSlowInEasing))
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .onGloballyPositioned { coords ->
                            val pos = coords.positionInRoot()
                            val w = coords.size.width.toFloat()
                            val h = coords.size.height.toFloat()
                            rowCenterY.floatValue = pos.y + h / 2f
                            leftX.floatValue = pos.x
                            cellWidth.floatValue = w.coerceAtLeast(1f)
                            measured.value = true
                            val r = Rect(pos.x, pos.y, pos.x + w, pos.y + h)
                            cellRects[photo.uri.toString()] = r
                        }
                        .graphicsLayer {
                            gridState.firstVisibleItemIndex
                            gridState.firstVisibleItemScrollOffset

                            val cy = rowCenterY.floatValue
                            val viewportCenter = screenHeightPx / 2f
                            // 关键：只要测量过就始终计算缩放，不再用 cy>=0 判断。
                            // 照片滚出屏幕顶部后 cy 会变负；旧代码此时跳过缩放、scale 恢复
                            // 默认 1.0，比周围缩小的照片大，看起来「突然变大」。
                            // 现在 cy 为负时 distance 更大、t 被 clamp 到 1，稳定停在最小缩放。
                            if (centerScale && measured.value && viewportCenter > 0f) {
                                val distance = kotlin.math.abs(cy - viewportCenter)
                                // 退出半径加大到 1.05×半屏，让顶部渐隐更平缓，不会到边缘突变。
                                val radius = viewportCenter * 1.05f
                                val t = (distance / radius).coerceIn(0f, 1f)
                                val eased = t * t
                                val sc = (1.10f - 0.32f * eased) * (0.88f + 0.12f * appear.value)
                                scaleX = sc
                                scaleY = sc
                                alpha = (1f - 0.55f * t) * appear.value
                                // 锚点统一到屏幕水平中线：同排照片围绕同一条竖线缩放，
                                // 间距随缩放同步变化，视觉上整排连在一起。
                                transformOrigin = TransformOrigin(
                                    pivotFractionX = ((screenWidthPx / 2f) - leftX.floatValue) / cellWidth.floatValue,
                                    pivotFractionY = 0.5f
                                )
                            } else {
                                // 方屏（不做居中放大）也要有浮现缓动
                                val a = appear.value
                                alpha = a
                                scaleX = 0.88f + 0.12f * a
                                scaleY = 0.88f + 0.12f * a
                            }
                        }
                        // 尺寸不再用位图缩放补间：格子宽度由 displayColumns 驱动真实布局，
                        // 每一帧都是「真的变宽/变窄」，图片被重新裁剪而不是拉伸，
                        // 和图集磁贴的 cellSize 动画是同一套观感（也不会糊）。
                        .then(
                            Modifier
                                // ── A：长按成立后，手指不用抬起就能直接接着滑动多选 ──
                                // 绝不能用 withTimeoutOrNull 自己算长按：超时会取消指针协程，
                                // Compose 的事件分发会卡住（v0.26 的卡死崩溃就是这么来的）。
                                // 这里只「观察、不消费」，等 detectTapGestures 的 onLongPress 置位后接管，
                                // 接管后走的是和多选覆盖层完全一样的那套滑动逻辑（runSelectionDrag）。
                                .pointerInput(photo.uri.toString()) {
                                    awaitEachGesture {
                                        // ⚠️ 顺序极其重要：必须先挂起等按下，再判断多选状态。
                                        // awaitEachGesture 的实现是
                                        //   while (isActive) { awaitPointerEventScope { block() } }
                                        // 如果 block 在**任何挂起点之前**就 return，下一轮会立刻再次
                                        // 调用 block —— 形成没有挂起点的空转循环，把主线程
                                        // （AndroidUiDispatcher.Main）占满：UI 立即卡死、几秒后 ANR 被杀。
                                        // 这正是 v0.26/v0.27「长按进多选后松手，卡几秒直接崩溃」的根因。
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        // 已在多选模式：交给覆盖层统一处理，本次手势什么都不做
                                        if (selectionModeState.value) return@awaitEachGesture
                                        longPressed.value = false
                                        // 长按前只观察：不消费，滚动/单击都不受影响
                                        while (!longPressed.value) {
                                            val e = awaitPointerEvent(PointerEventPass.Initial)
                                            val c = e.changes.firstOrNull { it.id == down.id }
                                                ?: return@awaitEachGesture
                                            if (!c.pressed) return@awaitEachGesture
                                        }
                                        // 长按成立：以长按点为锚点，立刻按普通滑动多选处理
                                        // （不触发轻点，长按本身已选中这张照片）
                                        // 长按是「从这里开始多选」的动作，所以这个手势永远只加选
                                        gestureHits.clear()
                                        // 这个 pointerInput 挂在 cell 上，change.position 是 cell 局部坐标；
                                        // 而 applyRect 用的是 root 视觉矩形，必须换过去，否则会从
                                        // 屏幕左上角开始框选（表现：选中的是滑动位置上面那张）。
                                        fun localToVisual(p: Offset): Offset {
                                            val base = cellRects[photo.uri.toString()]
                                                ?: return p
                                            val v = visualCellRect(
                                                base, screenHeightPx / 2f, screenWidthPx, centerScale
                                            )
                                            return Offset(
                                                v.left + p.x * (v.width / base.width.coerceAtLeast(1f)),
                                                v.top + p.y * (v.height / base.height.coerceAtLeast(1f))
                                            )
                                        }
                                        runSelectionDrag(
                                            down = down,
                                            onScroll = { selectionScroll.tryEmit(it) },
                                            onSelectRect = { a, b -> applyRect(a, b, deselect = false) },
                                            allowTap = false,
                                            onTapAt = {},
                                            mapPoint = ::localToVisual
                                        )
                                    }
                                }
                                // ── B：单击打开大图 / 长按进入多选 ──
                                .pointerInput(photo.uri.toString()) {
                                    detectTapGestures(
                                        onLongPress = {
                                            longPressed.value = true
                                            onLongPress(photo.uri.toString())
                                        },
                                        onTap = {
                                            // 记下这张缩略图在屏幕上的位置：大图页会从这里放大展开
                                            onRecordOrigin(
                                                cellRects[photo.uri.toString()],
                                                thumbPainter
                                            )
                                            onPhotoClick(photo)
                                        }
                                    )
                                }
                        )
                ) {
                    PhotoCard(photo, showNames, thumbPainter, cardCornerRadius)
                    // 长按进入多选后出现的复选圈：从右上角「弹」出来，不是硬冒出来
                    AnimatedVisibility(
                        visible = selectionMode,
                        modifier = Modifier.align(Alignment.TopEnd).padding(5.dp),
                        enter = fadeIn(tween(130)) + scaleIn(
                            initialScale = 0.35f,
                            animationSpec = spring(dampingRatio = 0.55f, stiffness = 700f)
                        ),
                        exit = fadeOut(tween(110)) + scaleOut(
                            targetScale = 0.35f,
                            animationSpec = tween(110)
                        )
                    ) {
                        SelectionCheck(checked = photo.uri.toString() in selectedUris)
                    }
                }
                } // PhotoRow.Photo
              } // when
            } // items(photoRows)
            if (hasMore) {
                // 同上：底部「加载更多」那一行也要跨满当前整行，用 maxLineSpan
                item(span = { GridItemSpan(maxLineSpan) }, key = "load_more_footer") {
                    Box(
                        Modifier.fillMaxWidth().height(44.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "继续下滑加载更多  ·  已显示 $items.size / $totalCount 张",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
        } // CompositionLocalProvider(LocalOverscrollConfiguration provides null)

        // 顶部下拉刷新的提示胶囊：跟着下拉距离从上方浮出。
        // 放在网格之上、多选手势层之下；列表到顶才会被拉出来。
        if (onRefresh != null) {
            PullRefreshHint(
                pull = { pullPx },
                thresholdPx = pullThresholdPx,
                refreshing = refreshing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = (topPad - 30.dp).coerceAtLeast(4.dp))
            )
        }

        // 多选模式下的手势层（手机厂商相册逻辑：按方向区分意图，判定一次即锁定）：
        //  - 横向滑动（|dx| > |dy|，45° 为分界）= 快捷多选：起点到当前位置的矩形覆盖到的照片全部选中；
        //    起手那张**已经选中**时反转为快捷键取消（滑过的都取消选中）
        //  - 纵向滑动（|dy| ≥ |dx|）= 滚动图片列表；
        //  - 横向锁定后不松手再纵向滑动，仍只是扩大选取矩形，不会切成滚动；
        //  - 轻点照片 = 打开大图查看；轻点右上角复选圈 = 切换这张的选中状态。
        // 全程不画任何可见框。具体判定在 runSelectionDrag 里，与长按接续手势共用。
        if (selectionMode) {
            Box(
                Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { overlayOrigin.value = it.positionInRoot() }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            gestureHits.clear()
                            // 覆盖层局部坐标 → root 坐标：所有命中判定（cellRects）都在 root 空间，
                            // 必须加上覆盖层原点的偏移，否则回收站里会选中划过区域上面那张。
                            fun localToRoot(p: Offset): Offset = p + overlayOrigin.value
                            val downRoot = localToRoot(down.position)
                            // 加选还是取消，由「起点这张照片当前是否已选中」决定（手机相册同款）：
                            // 从已选中的照片起手 → 整个滑动过程都是取消；从未选中的起手 → 加选。
                            // 这样同一个手势既能快速多选，也能快速反选，不用换按钮。
                            val startUri = hitCellOrNearest(
                                cellRects, downRoot, nearestSlopPx,
                                screenHeightPx / 2f, screenWidthPx, centerScale
                            )
                            val deselect = startUri != null && startUri in selectedUrisState.value
                            runSelectionDrag(
                                down = down,
                                onScroll = { selectionScroll.tryEmit(it) },
                                onSelectRect = { a, b -> applyRect(a, b, deselect) },
                                allowTap = true,
                                onTapAt = { p ->
                                    if (startUri != null) {
                                        val cell = cellRects[startUri]
                                        val visual = cell?.let {
                                            visualCellRect(it, screenHeightPx / 2f, screenWidthPx, centerScale)
                                        }
                                        val scale = if (centerScale && visual != null && cell != null) {
                                            visual.width / cell.width.coerceAtLeast(1f)
                                        } else 1f
                                        // p 是 runSelectionDrag 经 mapPoint 换算后的 root 坐标
                                        // 点在复选圈上才算「选择」，点照片本体是打开大图
                                        if (visual != null && inCheckCircle(
                                                visual, p, circleInsetPx, circleRadiusPx, scale
                                            )) {
                                            onToggle(startUri)
                                        } else {
                                            onRecordOrigin(cell, painterByUri[startUri])
                                            onOpenPhoto(startUri)
                                        }
                                    }
                                },
                                // 覆盖层的 pointerInput 坐标系相对自身 Box，需换算到 root
                                // 才能与 cellRects / visualCellRect 对齐。
                                mapPoint = ::localToRoot
                            )
                        }
                    }
            )
        }
    }
}

@Composable
private fun PhotoCard(
    photo: Photo,
    showName: Boolean,
    painter: androidx.compose.ui.graphics.painter.Painter,
    cornerRadius: Dp = 14.dp
) {
    Card(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(cornerRadius),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Box(Modifier.fillMaxSize()) {
            Image(
                painter = painter,
                contentDescription = photo.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            // 视频角标：右上角播放三角 + 时长，和普通照片一眼区分
            if (photo.isVideo) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "▶ ${formatDuration(photo.durationMs)}",
                        color = Color.White,
                        fontSize = 9.sp,
                        maxLines = 1
                    )
                }
            }
            // 文件名条：设置里关闭「显示图片名」后整条不渲染，照片占满整个卡片
            if (showName) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(26.dp)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        photo.displayName,
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
            }
        }
    }
}

/** 照片右上角的复选圈：选中实心对勾，未选中空心圈（位置由调用方的 AnimatedVisibility 给） */
@Composable
private fun SelectionCheck(checked: Boolean) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(
                if (checked) MaterialTheme.colorScheme.primary
                else Color.Black.copy(alpha = 0.45f)
            )
            .then(
                if (!checked) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape)
                else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                Icons.Filled.Check,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

/** 多选模式底部操作栏：已选数量 + 较小的删除按钮 + 取消；选图器模式只留「确定」 */
@Composable
private fun SelectionBar(
    selectedCount: Int,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    /** 非空才显示「加入图集」的 + 按钮。回收站不传，那里就没有这个按钮。 */
    onAddToCollection: (() -> Unit)? = null,
    /** 数量单位：图片是「张」，图集多选传「个图集」。 */
    unit: String = "张",
    /** 选图器模式：去掉退出/删除/加入图集，只显示「确定」 */
    pickerMode: Boolean = false,
    onConfirm: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .background(
                MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                RoundedCornerShape(24.dp)
            )
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f), RoundedCornerShape(24.dp))
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("已选 $selectedCount $unit", fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface)
        if (pickerMode) {
            // 选图器模式：只留「确定」，点了把选中的图片返回给调用方
            Button(
                onClick = { if (selectedCount > 0) onConfirm?.invoke() },
                enabled = selectedCount > 0,
                modifier = Modifier.height(30.dp),
                contentPadding = PaddingValues(horizontal = 14.dp)
            ) {
                Text("确定", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            // 加入图集：删除键左边的 + 号
            if (onAddToCollection != null) {
                IconButton(
                    onClick = onAddToCollection,
                    enabled = selectedCount > 0,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "加入图集",
                        tint = if (selectedCount > 0) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            // 删除：只留垃圾桶图标
            IconButton(
                onClick = onDelete,
                enabled = selectedCount > 0,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "删除",
                    tint = if (selectedCount > 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(19.dp)
                )
            }
            // 取消：标准返回箭头
            IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

/**
 * 多选「加入图集」整页浮层。
 *
 * 背景是**自己抓的一帧**（BlurBackdrop 的 GALLERY 通道），不复用大图抽屉那张毛玻璃；
 * 整页沿用二级菜单的「从右侧推入」入场动画，右滑 / 返回键退出。
 * 点某个图集把当前选中的照片一次性加进去。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AddSelectedToCollectionOverlay(
    viewModel: GalleryViewModel,
    isRound: Boolean,
    crownEvents: Flow<Float>,
    onDismiss: () -> Unit,
    onDone: () -> Unit
) {
    val entries by viewModel.collectionEntries.collectAsState()
    val density = LocalDensity.current
    val screenHpx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    var showCreate by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        // 自己渲染的毛玻璃：GALLERY 通道（多选时抓的那一帧主界面）
        BlurBand(heightPx = { screenHpx }, dim = 0.20f, channel = BlurBackdrop.Channel.GALLERY)

        SwipeBackContainer(
            onBack = onDismiss,
            animateEnter = true,
            backContent = {},
            content = {
                ScalingScrollColumn(crownEvents = crownEvents) {
                    item(key = "picksel_header") {
                        Box(
                            Modifier.fillMaxWidth().height(36.dp)
                                .scalingItem("picksel_header", scale = false)
                        ) {
                            val addButton: @Composable () -> Unit = {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .clickable { showCreate = true },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Filled.Add, "新建图集",
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (isRound) {
                                Row(
                                    modifier = Modifier.align(Alignment.Center),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "选择图集",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    addButton()
                                }
                            } else {
                                Text(
                                    "选择图集",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                                Box(modifier = Modifier.align(Alignment.CenterEnd)) { addButton() }
                            }
                        }
                    }

                    if (entries.isEmpty()) {
                        item(key = "picksel_empty") {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 10.dp)) {
                                Text(
                                    "还没有图集\n点标题右边的 + 新建一个，再把选中的照片放进去",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    entries.forEach { c ->
                        item(key = "picksel_${c.id}") {
                            val itemKey = "picksel_${c.id}"
                            Surface(
                                modifier = Modifier.fillMaxWidth().height(52.dp)
                                    .scalingItem(itemKey)
                                    .clickable {
                                        val n = viewModel.addSelectedToCollection(c.id)
                                        if (n > 0) viewModel.showToast("已加入图集「${c.name}」· $n 张")
                                        else viewModel.showToast("已在图集「${c.name}」中")
                                        onDone()
                                    },
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Row(
                                    Modifier.fillMaxSize().padding(horizontal = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        Modifier.size(38.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surface),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val cover = c.cover
                                        if (cover != null) {
                                            Image(
                                                painter = rememberAsyncImagePainter(cover.uri),
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Icon(
                                                Icons.Filled.Collections, null,
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            c.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            if (c.count == 0) "空图集" else "${c.count} 张照片",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        Icons.Filled.Add, null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        )

        if (showCreate) {
            RenameDialog(
                initial = "",
                title = "新建图集",
                confirmLabel = "创建",
                onDismiss = { showCreate = false },
                onConfirm = { name ->
                    showCreate = false
                    val before = viewModel.collections.value.map { it.id }.toSet()
                    if (!viewModel.createCollection(name)) {
                        viewModel.showToast("图集已存在或名称无效")
                    } else {
                        // 找到刚建的图集，直接把选中的照片放进去
                        val newId = viewModel.collections.value.firstOrNull { it.id !in before }?.id
                        if (newId != null) {
                            val n = viewModel.addSelectedToCollection(newId)
                            viewModel.showToast(
                                if (n > 0) "已新建图集「$name」· 加入 $n 张" else "已新建图集「$name」"
                            )
                            onDone()
                        }
                    }
                }
            )
        }
    }
}

/** 文件夹长按菜单里的一行操作（图标 + 文字，整行可点） */
@Composable
private fun FolderMenuAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = tint,
            maxLines = 1
        )
    }
}

/**
 * 图集列表：每一行是一个「篮子」。
 *
 * 与文件夹列表刻意长得一样（同样的标题 + 右侧新建按钮、同样的圆角行、同样的封面/张数），
 * 因为对用户来说它们是同一类东西 —— 只是图集不改文件路径，照片可以同时属于多个图集。
 * 长按弹出与文件夹相同的菜单：隐藏 / 重命名 / 删除。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollectionList(
    collections: List<CollectionEntry>,
    crownEvents: Flow<Float>,
    isRound: Boolean,
    listState: LazyListState,
    onOpen: (CollectionEntry) -> Unit,
    onCreate: () -> Unit,
    onLongPress: (CollectionEntry) -> Unit
) {
    // 标题行：图集数 + 右侧新建按钮。
    // 空列表也保留这一行 —— 用户要求「标题旁边要有创建按钮」，
    // 第一次进来（一个图集都还没有）正是最需要这个按钮的时候。
    val header: @Composable () -> Unit = {
        ListTitleBar(
            text = "图集 · ${collections.size}",
            isRound = isRound,
            modifier = Modifier.scalingItem("collection_header", scale = false),
            trailing = {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onCreate),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Add, "新建图集",
                        modifier = Modifier.size(20.dp),
                        tint = AppColors.Primary
                    )
                }
            }
        )
    }

    if (collections.isEmpty()) {
        Column(Modifier.fillMaxSize()) {
            // 空列表时标题上方也要有 ListTitleGap 的留白，与有内容时一致
            Box(Modifier.fillMaxWidth().padding(top = ListTitleGap)) { header() }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                FolderHint("还没有图集\n图集只是给照片分个类，不会移动或复制照片\n（隐藏的图集可在设置里恢复）")
            }
        }
        return
    }
    ScalingScrollColumn(crownEvents = crownEvents, listState = listState) {
        item(key = "collection_header") { header() }
        collections.forEach { c ->
            item(key = "collection_${c.id}") {
                CollectionRow(c, onOpen, onLongPress)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollectionRow(
    collection: CollectionEntry,
    onOpen: (CollectionEntry) -> Unit,
    onLongPress: (CollectionEntry) -> Unit
) {
    val itemKey = "collection_${collection.id}"
    Surface(
        modifier = Modifier.fillMaxWidth().height(56.dp).scalingItem(itemKey)
            .combinedClickable(
                onClick = { onOpen(collection) },
                onLongClick = { onLongPress(collection) }
            ),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center
            ) {
                val cover = collection.cover
                if (cover != null) {
                    Image(
                        painter = rememberAsyncImagePainter(cover.uri),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        Icons.Filled.Collections, null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    collection.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (collection.count == 0) "空图集" else "${collection.count} 张照片",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Filled.ChevronRight, null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 文件夹列表：一条 = 一个「直接含有图片」的文件夹，点子目录会作为独立条目并列显示 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderList(
    folders: List<FolderEntry>,
    crownEvents: Flow<Float>,
    isRound: Boolean,
    listState: LazyListState,
    onOpen: (FolderEntry) -> Unit,
    onCreateFolder: () -> Unit,
    onLongPress: (FolderEntry) -> Unit
) {
    if (folders.isEmpty()) {
        // 空列表也要能创建文件夹：给一个带「+」的入口
        Box(Modifier.fillMaxSize()) {
            FolderHint("没有可显示的文件夹\n可能都在设置里被隐藏了")
            Box(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                    .size(40.dp).clip(CircleShape)
                    .clickable(onClick = onCreateFolder),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Add, "创建文件夹",
                    modifier = Modifier.size(28.dp), tint = AppColors.Primary
                )
            }
        }
        return
    }
    ScalingScrollColumn(crownEvents = crownEvents, listState = listState) {
        item(key = "folder_header") {
            // 与图集列表同一套标题规格（ListTitleBar）：高度、字号、留白一致
            ListTitleBar(
                text = "文件夹 · ${folders.size}",
                isRound = isRound,
                modifier = Modifier.scalingItem("folder_header", scale = false),
                trailing = {
                    // 标题右侧「+」：比正文略大，点击创建文件夹
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onCreateFolder),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.Add, "创建文件夹",
                            modifier = Modifier.size(20.dp),
                            tint = AppColors.Primary
                        )
                    }
                }
            )
        }
        folders.forEach { folder ->
            item(key = "folder_${folder.path}") {
                FolderRow(folder, onOpen, onLongPress)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRow(
    folder: FolderEntry,
    onOpen: (FolderEntry) -> Unit,
    onLongPress: (FolderEntry) -> Unit
) {
    val itemKey = "folder_${folder.path}"
    Surface(
        modifier = Modifier.fillMaxWidth().height(56.dp).scalingItem(itemKey)
            .combinedClickable(
                onClick = { onOpen(folder) },
                // 现在所有文件夹都支持长按菜单（隐藏 / 删除）
                onLongClick = { onLongPress(folder) }
            ),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center
            ) {
                val cover = folder.cover
                if (cover != null) {
                    Image(
                        painter = rememberAsyncImagePainter(cover.uri),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        Icons.Filled.Folder, null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    folder.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val countText = "${folder.count} ${if (folder.isVideoOnly) "个视频" else "张"}"
                Text(
                    // 父级路径做副标题：拆出来的子目录与父目录并列时，能看出它原来在哪
                    if (folder.parentPath.isBlank()) countText else "$countText · ${folder.parentPath}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Filled.ChevronRight, null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun FolderHint(text: String) {
    Box(
        Modifier.fillMaxSize().padding(horizontal = 30.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun EmptyOverlay(
    summary: String,
    scanCount: String,
    hint: String?,
    onRefresh: () -> Unit,
    onImport: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .wrapContentSize(Alignment.Center)
            .padding(horizontal = 26.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Filled.PhotoLibrary, null,
            modifier = Modifier.size(36.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Text("没有找到照片", fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(4.dp))
        Text("媒体库/目录/导入：$scanCount\n$summary",
            fontSize = 10.sp, lineHeight = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, maxLines = 5)
        hint?.let {
            Spacer(Modifier.height(3.dp))
            Text(it, fontSize = 10.sp, lineHeight = 12.sp,
                color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = onRefresh,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp)) {
                Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(3.dp))
                Text("重新扫描", fontSize = 11.sp)
            }
            OutlinedButton(onClick = onImport,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp)) {
                Text("导入照片", fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(2.dp))
        TextButton(onClick = onOpenSettings, contentPadding = PaddingValues(2.dp)) {
            Text("权限与扫描诊断", fontSize = 10.sp)
        }
    }
}

private fun openAppSettings(context: android.content.Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

@Composable
private fun PermissionOverlay(
    needSettings: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().wrapContentSize(Alignment.Center).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Filled.PhotoLibrary, null,
            modifier = Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Text("需要照片权限", fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(4.dp))
        Text(
            if (needSettings) "权限被拒绝，请到系统设置开启「照片/存储」权限"
            else "用于浏览和编辑手表上的照片",
            fontSize = 11.sp, lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = if (needSettings) onOpenSettings else onRequest) {
            Text(if (needSettings) "去设置开启" else "授予权限", fontSize = 12.sp)
        }
    }
}
