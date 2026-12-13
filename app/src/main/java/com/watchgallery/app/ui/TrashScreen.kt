package com.watchgallery.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.watchgallery.app.data.Photo
import com.watchgallery.app.data.TrashRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * 最近删除（回收站）页面。
 *
 * 复用相册的 [ScalingPhotoList] 整套手势（长按多选 / 滑动框选 / 居中放大 / 浮现缓动），
 * 只是把选中状态放在本页局部；多选栏除了「删除」（彻底删除）还多一颗「恢复」按钮。
 *
 * 分屏规则与主界面一致：关闭「图片与视频共同展示」时图片、视频分两屏（底部半透明索引条
 * 指示当前屏，左右滑动切换）；开启时合并成一条列表按删除时间倒序平铺（单屏、无索引条）。
 */
/**
 * 最近删除的背板（毛玻璃）。
 *
 * 它本质上就是设置里的一屏二级菜单，所以用**和设置二级页同一张底**：
 * SETTINGS 通道那张（一级菜单的糊图），没有时退回相册那张。
 * 这块背板由调用方放在「钉住不动」的那一层 —— 右划返回时它原地淡出，
 * 跟手位移的是上面的界面元素。
 */
@Composable
fun TrashBackdrop(blurEnabled: Boolean) {
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val h = with(density) { config.screenHeightDp.dp.toPx() }
    BlurBand(
        heightPx = { h },
        dim = 0.45f,
        image = BlurBackdrop.imageOf(BlurBackdrop.Channel.SETTINGS)
            ?: BlurBackdrop.imageOf(BlurBackdrop.Channel.GALLERY),
        channel = BlurBackdrop.Channel.SETTINGS,
        // 关模糊时是纯色底，开了模糊但还没抓到图时也是纯色（不会露黑）
        solidColor = if (blurEnabled) null else MaterialTheme.colorScheme.background
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrashScreen(
    viewModel: GalleryViewModel,
    isRound: Boolean,
    crownEvents: Flow<Float> = emptyFlow(),
    animateGifs: Boolean = true,
    onBack: () -> Unit = {},
    /** 单击照片（或多选态点照片本体）打开大图；回传当前这张与当前屏整个列表 */
    onOpenPhoto: (photo: Photo, all: List<Photo>) -> Unit = { _, _ -> },
    /** 单击视频：进播放器（回收站里的备份是本地文件，可直接播） */
    onOpenVideo: (photo: Photo) -> Unit = {}
) {
    val photos by viewModel.trashPhotos.collectAsState()
    val mixedMedia by viewModel.mixedMedia.collectAsState()
    val keepDays by viewModel.keepDays.collectAsState()
    val gridColumns by viewModel.gridColumns.collectAsState()

    var selectionMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun enterSelection(uri: String) {
        selectionMode = true
        selected = setOf(uri)
    }
    fun exitSelection() {
        selectionMode = false
        selected = emptySet()
    }
    fun toggle(uri: String) {
        selected = if (uri in selected) selected - uri else selected + uri
    }
    fun addRange(uris: Collection<String>) { selected = selected + uris }
    fun removeRange(uris: Collection<String>) { selected = selected - uris.toSet() }

    fun doRestore() {
        val targets = photos.filter { it.uri.toString() in selected }
        if (targets.isEmpty()) return
        // 一次性批量恢复：避免逐张启动多个协程并发写 SharedPreferences 互相覆盖，
        // 那会让底部几张恢复不掉；批量接口也会把每张的原图时间写回，保持相册原顺序。
        viewModel.restoreTrashBatch(targets)
        exitSelection()
    }
    fun doDelete() {
        val targets = photos.filter { it.uri.toString() in selected }
        if (targets.isEmpty()) return
        viewModel.deleteTrashForever(targets)
        exitSelection()
    }

    // ── 图片 / 视频分流 ──
    // 合并展示时直接用 photos（本身按删除时间倒序），不再过滤，保证与主界面一致的时间顺序。
    val imageTrash = remember(photos) { photos.filter { !it.isVideo } }
    val videoTrash = remember(photos) { photos.filter { it.isVideo } }
    val pageCount = if (mixedMedia) 1 else 2
    val pagerState = rememberPagerState(pageCount = { pageCount })
    // 取帧 lambda 固定身份：否则每次重组都会让每个视频格子的 produceState 重启、首帧重解
    val trashVideoThumb = remember(viewModel) {
        { p: Photo, px: Int -> viewModel.videoThumbnail(p, px) }
    }
    // 开关把页数从 2 变成 1 时，当前页可能越界（停在不存在的第 2 屏），收敛回第一屏
    LaunchedEffect(pageCount) {
        if (pagerState.currentPage >= pageCount) pagerState.scrollToPage(0)
    }

    // 背景透明：模糊背景下层由抽屉的毛玻璃背板提供（关掉模糊时 ScreenLayer 垫纯黑）。
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // ── 顶部标题 + 全选胶囊（进入多选后才出现，带显隐动画）──
            Box(
                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("最近删除", style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground)
                    // 多选模式下，标题右边浮出一颗「全选 / 取消全选」胶囊。
                    // 显隐用 AnimatedVisibility：横向展开 + 淡入淡出，
                    // 胶囊出现时标题不会被顶走（它整体居中，展开过程平滑）。
                    AnimatedVisibility(
                        visible = selectionMode,
                        enter = fadeIn(tween(150)) + expandHorizontally(tween(200)),
                        exit = fadeOut(tween(110)) + shrinkHorizontally(tween(160))
                    ) {
                        Spacer(Modifier.width(8.dp))
                        // 「全选」作用于**当前这一屏**：合并展示时是全部回收站条目，
                        // 分屏时是当前屏（图片屏 / 视频屏）里的条目。
                        val pageItems = if (mixedMedia) photos
                        else if (pagerState.currentPage == 0) imageTrash
                        else videoTrash
                        val allSelected = pageItems.isNotEmpty() &&
                            pageItems.all { it.uri.toString() in selected }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (allSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                )
                                .clickable {
                                    val uris = pageItems.map { it.uri.toString() }.toSet()
                                    selected = if (allSelected) selected - uris else selected + uris
                                }
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (allSelected) "取消全选" else "全选",
                                fontSize = 11.sp,
                                color = if (allSelected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // ── 保留时长选择（1天 / 7天 / 30天 / 永久）──
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("保留", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TrashRepository.KEEP_OPTIONS.forEach { days ->
                    val active = keepDays == days
                    val label = if (days == TrashRepository.KEEP_FOREVER) "永久" else "${days}天"
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .clickable { viewModel.setKeepDays(days) }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label, fontSize = 11.sp,
                            color = if (active) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // ── 照片 / 视频网格（分屏）──
            Box(Modifier.fillMaxSize().weight(1f)) {
                if (photos.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("最近删除是空的", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    // 每屏的完整内容：空页提示 / 复用相册网格（视频带首帧缩略图与时长角标）
                    val pageContent: @Composable (Int) -> Unit = { idx ->
                        val items = when {
                            mixedMedia -> photos
                            idx == 0 -> imageTrash
                            else -> videoTrash
                        }
                        if (items.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (idx == 1) "没有视频" else "没有图片",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            ScalingPhotoList(
                                items = items,
                                columns = gridColumns,
                                onColumnsChanged = { viewModel.setGridColumns(it) },
                                // 表冠只驱动当前显示的那页，避免两页同时滚动
                                crownEvents = if (pagerState.currentPage == idx) crownEvents else emptyFlow(),
                                animateGifs = animateGifs,
                                showNames = false,
                                hasMore = false,
                                totalCount = items.size,
                                selectionMode = selectionMode,
                                selectedUris = selected,
                                centerScale = isRound,
                                onLoadMore = {},
                                // 单击：视频进播放器，图片进大图
                                onPhotoClick = { photo ->
                                    if (photo.isVideo) onOpenVideo(photo) else onOpenPhoto(photo, items)
                                },
                                // 记录被点缩略图的位置与已解码 painter，供大图页做同款放大入场动画
                                onRecordOrigin = { rect, painter ->
                                    viewModel.viewerOrigin = rect
                                    viewModel.viewerThumb = painter
                                },
                                // 多选态下点照片本体也打开（同一个分流）
                                onOpenPhoto = { uri ->
                                    items.firstOrNull { p -> p.uri.toString() == uri }?.let { p ->
                                        if (p.isVideo) onOpenVideo(p) else onOpenPhoto(p, items)
                                    }
                                },
                                onLongPress = { enterSelection(it) },
                                onToggle = { toggle(it) },
                                onSelectRange = { addRange(it) },
                                onDeselectRange = { removeRange(it) },
                                onCancelSelection = { exitSelection() },
                                onDeleteSelected = { doDelete() },
                                videoThumb = trashVideoThumb
                            )
                        }
                    }

                    if (mixedMedia) {
                        Box(Modifier.fillMaxSize()) { pageContent(0) }
                    } else {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                            // 多选时禁用翻页，横向手势留给框选
                            userScrollEnabled = !selectionMode,
                            // 相邻屏提前组合，滑过去不用等列表建树
                            beyondBoundsPageCount = 1
                        ) { idx ->
                            Box(Modifier.fillMaxSize()) { pageContent(idx) }
                        }
                    }
                }

                // ── 分屏索引条：半透明，当前屏更长更亮；合并展示 / 多选时隐藏 ──
                // 用 Canvas 在绘制阶段取翻页进度：滑动时只重绘这两段小条，不重组、不重新测量，
                // 否则每帧一次的组合 + 布局在表上就是「滑起来发涩」。
                if (!mixedMedia && !selectionMode && photos.isNotEmpty()) {
                    val slot = 20.dp
                    val gap = 6.dp
                    androidx.compose.foundation.Canvas(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 3.dp)
                            .width(slot * 2 + gap)
                            .height(3.dp)
                    ) {
                        val progress = pagerState.currentPage + pagerState.currentPageOffsetFraction
                        if (progress.isFinite()) {
                            val slotPx = slot.toPx()
                            val gapPx = gap.toPx()
                            val minW = 8.dp.toPx()
                            val maxW = 20.dp.toPx()
                            repeat(2) { i ->
                                // 连续进度：左右拖动时两段实时渐变，不是翻完页才跳
                                val near = (1f - kotlin.math.abs(progress - i)).coerceIn(0f, 1f)
                                val w = minW + (maxW - minW) * near
                                val left = i * (slotPx + gapPx) + (slotPx - w) / 2f
                                drawRoundRect(
                                    color = Color.White.copy(alpha = 0.4f + 0.45f * near),
                                    topLeft = androidx.compose.ui.geometry.Offset(left, 0f),
                                    size = androidx.compose.ui.geometry.Size(w, size.height),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f)
                                )
                            }
                        }
                    }
                }

                // ── 多选栏：删除 + 恢复（仅图标）+ 取消 ──
                if (selectionMode) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .background(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                                RoundedCornerShape(24.dp)
                            )
                            .border(
                                1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                                RoundedCornerShape(24.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("已选 ${selected.size} 张", fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface)
                        // 恢复（只有图标，没有文字）
                        IconButton(
                            onClick = { doRestore() },
                            enabled = selected.isNotEmpty(),
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Filled.Restore,
                                contentDescription = "恢复",
                                tint = if (selected.isNotEmpty()) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        // 彻底删除（只有图标）
                        IconButton(
                            onClick = { doDelete() },
                            enabled = selected.isNotEmpty(),
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "彻底删除",
                                tint = if (selected.isNotEmpty()) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        // 取消
                        IconButton(
                            onClick = { exitSelection() },
                            modifier = Modifier.size(32.dp)
                        ) {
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
        }
    }
}
