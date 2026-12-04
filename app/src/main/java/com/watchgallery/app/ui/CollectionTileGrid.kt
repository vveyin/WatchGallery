package com.watchgallery.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.compose.rememberAsyncImagePainter
import com.watchgallery.app.data.CollectionEntry
import com.watchgallery.app.data.Photo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 图集磁贴网格。
 *
 * 每个图集占 spanCols×spanRows 个格子（1×1 / 2×2 / 2×3 …），像磁贴一样可拼；
 * 行优先放置、放不下换行、允许留空。卡片是圆角矩形，内部按占位拼成员图 + 底部名字条。
 *
 * - 捏合缩放改「每屏列数」（1~6）：缩小优先把右侧图集挤到下一行，放大按原尺寸放大；
 * - 长按图集进入调尺寸态：边框（白天黑 / 夜间白）+ 四边中点白点，拖动白点改 span。
 */
@Composable
fun CollectionTileGrid(
    collections: List<CollectionEntry>,
    columns: Int,
    onColumnsChanged: (Int) -> Unit,
    crownEvents: Flow<Float>,
    isRound: Boolean,
    onOpen: (CollectionEntry) -> Unit,
    onLongPress: (CollectionEntry) -> Unit,
    onResize: (CollectionEntry, Int, Int) -> Unit,
    /** 网格上方的固定内容（标题 + 新建按钮）。 */
    header: @Composable () -> Unit = {}
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val displayColumns = remember { mutableFloatStateOf(columns.toFloat()) }
    val pinching = remember { mutableStateOf(false) }
    LaunchedEffect(columns) {
        if (!pinching.value) displayColumns.floatValue = columns.toFloat()
    }
    val layoutColumns by remember {
        derivedStateOf { ceil(displayColumns.floatValue).toInt().coerceIn(1, 6) }
    }

    var resizingId by remember { mutableStateOf<String?>(null) }
    // 拖动白点时的预览 span：id -> (cols, rows)
    var preview by remember { mutableStateOf<Pair<String, Pair<Int, Int>>?>(null) }

    val scrollState = rememberScrollState()
    CrownScroll(crownEvents) { step ->
        scope.launch { scrollState.scrollTo((scrollState.value.toFloat() - step).coerceAtLeast(0f).toInt()) }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fullW = maxWidth
        val gap = 8.dp
        val cellSize = (fullW - gap * (layoutColumns + 1)) / layoutColumns

        val placements = remember(collections, layoutColumns, preview) {
            placeTiles(collections, layoutColumns, preview)
        }
        val totalRows = placements.maxOfOrNull { it.row + it.rows } ?: 0
        val contentH = if (totalRows > 0) cellSize * totalRows + gap * (totalRows + 1) else 0.dp

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .pointerPinchColumnsTiles(
                    enabled = resizingId == null,
                    scope = scope,
                    displayColumns = displayColumns,
                    pinching = pinching,
                    onSnap = { onColumnsChanged(it) }
                )
        ) {
            header()
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(contentH)) {
                placements.forEach { p ->
                    val c = p.entry
                    val x = gap + (cellSize + gap) * p.col
                    val y = gap + (cellSize + gap) * p.row
                    val w = cellSize * p.cols + gap * (p.cols - 1)
                    val h = cellSize * p.rows + gap * (p.rows - 1)
                    Box(
                        modifier = Modifier
                            .absoluteOffset(x = x, y = y)
                            .size(w, h)
                    ) {
                        CollectionTileCard(
                            entry = c,
                            cols = p.cols,
                            rows = p.rows,
                            isRound = isRound,
                            cellPx = with(density) { cellSize.toPx() },
                            resizing = resizingId == c.id,
                            onOpen = { onOpen(c) },
                            onLongPress = {
                                resizingId = c.id
                                onLongPress(c)
                            },
                            onResizeStart = { resizingId = c.id },
                            onResize = { nc, nr -> preview = c.id to (nc to nr) },
                            onResizeEnd = {
                                preview?.let { (id, span) ->
                                    val target = collections.firstOrNull { it.id == id }
                                    if (target != null && (span.first != target.spanCols || span.second != target.spanRows)) {
                                        onResize(target, span.first, span.second)
                                    }
                                }
                                preview = null
                                resizingId = null
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(72.dp))
        }
    }
}

private data class TilePlacement(
    val entry: CollectionEntry,
    val row: Int,
    val col: Int,
    val rows: Int,
    val cols: Int
)

/** 行优先放置：占 cols×rows 个格子；当前行放不下就换行；已占用格子跳过；允许留空。 */
private fun placeTiles(
    collections: List<CollectionEntry>,
    layoutColumns: Int,
    preview: Pair<String, Pair<Int, Int>>?
): List<TilePlacement> {
    val occupied = HashSet<Pair<Int, Int>>()
    val out = ArrayList<TilePlacement>(collections.size)
    var row = 0
    var col = 0
    for (c in collections) {
        val spanCols = (if (preview?.first == c.id) preview.second.first else c.spanCols).coerceIn(1, 3)
        val spanRows = (if (preview?.first == c.id) preview.second.second else c.spanRows).coerceIn(1, 3)
        val cc = spanCols.coerceAtMost(layoutColumns)
        val rr = spanRows
        while (true) {
            if (col + cc > layoutColumns) { row++; col = 0; continue }
            var free = true
            for (r in row until row + rr) {
                for (x in col until col + cc) {
                    if (occupied.contains(r to x)) { free = false; break }
                }
                if (!free) break
            }
            if (free) break
            col++
            if (col + cc > layoutColumns) { row++; col = 0 }
        }
        for (r in row until row + rr) for (x in col until col + cc) occupied.add(r to x)
        out.add(TilePlacement(c, row, col, rr, cc))
        col += cc
        if (col >= layoutColumns) { row++; col = 0 }
    }
    return out
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollectionTileCard(
    entry: CollectionEntry,
    cols: Int,
    rows: Int,
    isRound: Boolean,
    cellPx: Float,
    resizing: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onResizeStart: () -> Unit,
    onResize: (Int, Int) -> Unit,
    onResizeEnd: () -> Unit
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val handleColor = if (dark) Color.White else Color.Black

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
        ) {
            TileImages(covers = entry.covers, cols = cols, rows = rows, total = entry.count)
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(26.dp)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }

        if (resizing) {
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .drawBehind {
                        drawRoundRect(
                            color = handleColor,
                            cornerRadius = CornerRadius(12.dp.toPx()),
                            alpha = 0.9f,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                        )
                    }
            )
            ResizeHandle(Modifier.align(Alignment.CenterStart), handleColor, HandleAxis.LEFT, cols, rows, cellPx, onResizeStart, onResize, onResizeEnd)
            ResizeHandle(Modifier.align(Alignment.CenterEnd), handleColor, HandleAxis.RIGHT, cols, rows, cellPx, onResizeStart, onResize, onResizeEnd)
            ResizeHandle(Modifier.align(Alignment.TopCenter), handleColor, HandleAxis.TOP, cols, rows, cellPx, onResizeStart, onResize, onResizeEnd)
            ResizeHandle(Modifier.align(Alignment.BottomCenter), handleColor, HandleAxis.BOTTOM, cols, rows, cellPx, onResizeStart, onResize, onResizeEnd)
        }
    }
}

@Composable
private fun TileImages(covers: List<Photo>, cols: Int, rows: Int, total: Int) {
    if (covers.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Text("$total 张", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val slots = (cols * rows).coerceAtLeast(1)
    // 拼贴：把成员图按行列切成网格；不足的位置黑色填充
    Column(Modifier.fillMaxSize()) {
        for (r in 0 until rows) {
            RowOfImages(covers, r * cols, cols, Modifier.weight(1f))
        }
    }
}

@Composable
private fun RowOfImages(covers: List<Photo>, start: Int, count: Int, modifier: Modifier) {
    androidx.compose.foundation.layout.Row(modifier.fillMaxWidth()) {
        for (i in 0 until count) {
            val idx = start + i
            Box(Modifier.weight(1f).fillMaxSize()) {
                if (idx < covers.size) {
                    Image(
                        painter = rememberAsyncImagePainter(covers[idx].uri),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
                }
            }
        }
    }
}

private enum class HandleAxis { LEFT, RIGHT, TOP, BOTTOM }

@Composable
private fun ResizeHandle(
    modifier: Modifier,
    color: Color,
    axis: HandleAxis,
    cols: Int,
    rows: Int,
    cellPx: Float,
    onStart: () -> Unit,
    onResize: (Int, Int) -> Unit,
    onEnd: () -> Unit
) {
    val r = 6.dp
    var curCols by remember(cols) { mutableIntStateOf(cols) }
    var curRows by remember(rows) { mutableIntStateOf(rows) }
    LaunchedEffect(cols) { curCols = cols }
    LaunchedEffect(rows) { curRows = rows }
    Box(
        modifier
            .size(r * 2)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.9f))
            .pointerInput(axis) {
                detectDragGestures(
                    onDragStart = { onStart() },
                    onDrag = { change, amount ->
                        change.consume()
                        val delta = if (axis == HandleAxis.LEFT || axis == HandleAxis.RIGHT) amount.x else amount.y
                        val step = (delta / cellPx).roundToInt()
                        if (step != 0) {
                            val nc = when (axis) {
                                HandleAxis.LEFT -> (curCols - step).coerceIn(1, 3)
                                HandleAxis.RIGHT -> (curCols + step).coerceIn(1, 3)
                                else -> curCols
                            }
                            val nr = when (axis) {
                                HandleAxis.TOP -> (curRows - step).coerceIn(1, 3)
                                HandleAxis.BOTTOM -> (curRows + step).coerceIn(1, 3)
                                else -> curRows
                            }
                            if (nc != curCols || nr != curRows) {
                                curCols = nc
                                curRows = nr
                                onResize(nc, nr)
                            }
                        }
                    },
                    onDragEnd = { onEnd() },
                    onDragCancel = { onEnd() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(r - 2.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface))
    }
}

/** 双指捏合改列数：张开（ratio>1）减少列数，捏合增加列数，1~6；松手吸附。 */
private fun Modifier.pointerPinchColumnsTiles(
    enabled: Boolean,
    scope: CoroutineScope,
    displayColumns: MutableFloatState,
    pinching: MutableState<Boolean>,
    onSnap: (Int) -> Unit
): Modifier = this.pointerInput(enabled) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var zoomStarted = false
        var startDist = 1f
        var startColumns = displayColumns.floatValue
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size < 2) {
                if (zoomStarted) {
                    pinching.value = false
                    val from = displayColumns.floatValue
                    val target = ceil(from).toInt().coerceIn(1, 6)
                    scope.launch {
                        animate(
                            initialValue = from,
                            targetValue = target.toFloat(),
                            animationSpec = tween(200, easing = FastOutSlowInEasing)
                        ) { v, _ -> displayColumns.floatValue = v }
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
            }
            val dist = (pressed[0].position - pressed[1].position).getDistance().coerceAtLeast(1f)
            displayColumns.floatValue = (startColumns / (dist / startDist)).coerceIn(1f, 6f)
            event.changes.forEach { it.consume() }
        }
    }
}
