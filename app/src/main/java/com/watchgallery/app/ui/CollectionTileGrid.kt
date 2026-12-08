package com.watchgallery.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.rememberAsyncImagePainter
import com.watchgallery.app.data.CollectionEntry
import com.watchgallery.app.data.MAX_TILE_COLS
import com.watchgallery.app.data.MAX_TILE_ROWS
import com.watchgallery.app.data.Photo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 图集磁贴网格。
 *
 * 每个图集占 spanCols×spanRows 个格子（最宽占满当前列数，最多 6 列；高度不限），位置是**格子坐标**（col,row），
 * 不是流式排布：所以四周可以留空，空的列永远保留；
 * 只有**一整行都没有磁贴**时才把这一行去掉（下面的整体上移）。
 *
 * 交互：
 *  - 长按磁贴出白框，不松手继续拖 = **移动**图集（整体换格子，尺寸不变）；
 *  - 白框出现后，按住框内任意位置拖动同样只移动，不会改尺寸；
 *  - 改尺寸**只能**按住四边中点的白点拖：拖右边 → 左边缘固定，拖左边 → 右边缘固定，上下同理；
 *  - 点框外任意位置收起白框。
 * 移动/放大压到别的磁贴时，对方往下让位（不会挤走别人）。
 */
@Composable
fun CollectionTileGrid(
    collections: List<CollectionEntry>,
    columns: Int,
    onColumnsChanged: (Int) -> Unit,
    crownEvents: Flow<Float>,
    isRound: Boolean,
    /** 是否允许双指捏合改列数（设置里可关） */
    pinchEnabled: Boolean = true,
    onOpen: (CollectionEntry) -> Unit,
    onLongPress: (CollectionEntry) -> Unit,
    /** 松手时提交：自身新位置/尺寸 + 整个网格的最终坐标（行压缩后会变） */
    onResize: (CollectionEntry, Int, Int, Int, Int, Map<String, Pair<Int, Int>>) -> Unit,
    /** 多选模式：点磁贴看详情、点右上角复选圈切换选中、划过即连选 */
    selectionMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onToggleSelect: (String) -> Unit = {},
    /** 划选：一次把划过的图集 id 全部报上来（由外部并入已选） */
    onSelectDrag: (List<String>) -> Unit = {},
    /** 网格上方的固定内容（标题 + 新建按钮）。 */
    header: @Composable () -> Unit = {}
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val gap = 8.dp

    val displayColumns = remember { mutableFloatStateOf(columns.toFloat()) }
    val pinching = remember { mutableStateOf(false) }
    LaunchedEffect(columns) {
        if (!pinching.value) displayColumns.floatValue = columns.toFloat()
    }
    val layoutColumns by remember {
        derivedStateOf { ceil(displayColumns.floatValue).toInt().coerceIn(1, MAX_TILE_COLS) }
    }

    var resizingId by remember { mutableStateOf<String?>(null) }
    // 拖动时的预览（含左上角坐标，拖左边/上边时它会跟着变）
    var preview by remember { mutableStateOf<TilePreview?>(null) }
    // 网格左上角在窗口中的位置，用来把磁贴坐标换算到整屏手势层
    var rootPos by remember { mutableStateOf(Offset.Zero) }
    var gridPos by remember { mutableStateOf(Offset.Zero) }
    val cardMove = remember { MoveState() }

    val scrollState = rememberScrollState()
    // 表冠滚动方向：和别的页面保持一致。
    // CrownScroll 传进来的 step 已经内化过负号（f-x 的 scrollBy(-amount) 语义），
    // 直接 scrollBy(step) 即可；这里以前又减了一次，方向就反了 —— 只有图集磁贴是反的。
    CrownScroll(crownEvents) { step ->
        scrollState.scrollBy(step)
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootPos = it.positionInRoot() }
    ) {
        val fullW = maxWidth
        // 捏合改列数时布局列数是整数，直接用它算 cellSize 会在跨列瞬间跳变；
        // 用 Dp 动画过渡，所有磁贴的尺寸与位置随之平滑缩放。
        val targetCell = (fullW - gap * (layoutColumns + 1)) / layoutColumns
        val cellSize by animateDpAsState(
            targetValue = targetCell,
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            label = "tile_cell"
        )
        val cellPx = with(density) { cellSize.toPx() }
        val gapPx = with(density) { gap.toPx() }
        val unitPx = (cellPx + gapPx).coerceAtLeast(1f)

        // 编辑中（出框未收起）不做行压缩：否则拖上边往下缩时，被腾空的那一行
        // 立刻被删掉、整块往上跳，手指会跟磁贴「对着干」。收起白框时再统一压缩。
        val compactRows = resizingId == null
        val placements = remember(collections, layoutColumns, preview, resizingId) {
            layoutTiles(collections, layoutColumns, preview, resizingId, compactRows)
        }
        val totalRows = placements.maxOfOrNull { it.row + it.rows } ?: 0
        val targetH = if (totalRows > 0) cellSize * totalRows + gap * (totalRows + 1) else 0.dp
        // 整行被去掉时高度也跟着收，动画过渡避免一下跳
        val contentH by animateDpAsState(
            targetValue = targetH,
            animationSpec = tween(220, easing = FastOutSlowInEasing),
            label = "tile_h"
        )

        // 只检查网格边界：越界就不许长。压到别人不算非法 —— 让对方往下让位。
        fun fits(c: Int, r: Int, cs: Int, rs: Int): Boolean =
            c >= 0 && r >= 0 && c + cs <= layoutColumns

        fun commitResize(id: String, col: Int, row: Int, cols: Int, rows: Int) {
            // 用最终预览重排一次，拿到最终坐标（此时不压缩行，和屏幕上看到的一致）
            val finalLayout =
                layoutTiles(collections, layoutColumns, TilePreview(id, col, row, cols, rows), id, compact = false)
            val self = finalLayout.firstOrNull { it.entry.id == id }
            val positions = finalLayout.associate { it.entry.id to (it.col to it.row) }
            val target = collections.firstOrNull { it.id == id }
            if (target != null) {
                onResize(target, self?.col ?: col, self?.row ?: row, cols, rows, positions)
            }
            preview = null
        }

        /** 移动结束：尺寸不变，只写新位置。 */
        fun commitMove(id: String, col: Int, row: Int) {
            val cur = placements.firstOrNull { it.entry.id == id } ?: return
            commitResize(id, col, row, cur.cols, cur.rows)
        }

        /** 收起白框：这时才做行压缩（整行没磁贴就删掉），并把最终坐标落盘。 */
        fun exitResize() {
            val id = resizingId ?: return
            val finalLayout = layoutTiles(collections, layoutColumns, null, null, compact = true)
            val self = finalLayout.firstOrNull { it.entry.id == id }
            val target = collections.firstOrNull { it.id == id }
            if (self != null && target != null) {
                val positions = finalLayout.associate { it.entry.id to (it.col to it.row) }
                onResize(target, self.col, self.row, self.cols, self.rows, positions)
            }
            resizingId = null
            preview = null
        }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState, enabled = resizingId == null)
                .pointerPinchColumnsTiles(
                    enabled = resizingId == null && pinchEnabled && !selectionMode,
                    scope = scope,
                    displayColumns = displayColumns,
                    pinching = pinching,
                    onSnap = { onColumnsChanged(it) }
                )
        ) {
            header()
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(contentH)
                    .onGloballyPositioned { gridPos = it.positionInRoot() }
            ) {
                placements.forEach { p ->
                    key(p.entry.id) {
                        val dragging = preview?.id == p.entry.id
                        // 拖的时候动画短一点，跟手；别人让位/整行收起用长一点的缓动
                        val spec = tween<Dp>(if (dragging) 120 else 220, easing = FastOutSlowInEasing)
                        val x by animateDpAsState(
                            targetValue = gap + (cellSize + gap) * p.col,
                            animationSpec = spec, label = "tile_x_${p.entry.id}"
                        )
                        val y by animateDpAsState(
                            targetValue = gap + (cellSize + gap) * p.row,
                            animationSpec = spec, label = "tile_y_${p.entry.id}"
                        )
                        val w by animateDpAsState(
                            targetValue = cellSize * p.cols + gap * (p.cols - 1),
                            animationSpec = spec, label = "tile_w_${p.entry.id}"
                        )
                        val h by animateDpAsState(
                            targetValue = cellSize * p.rows + gap * (p.rows - 1),
                            animationSpec = spec, label = "tile_h_${p.entry.id}"
                        )
                        Box(
                            modifier = Modifier
                                .absoluteOffset(x = x, y = y)
                                .size(w, h)
                        ) {
                            CollectionTileCard(
                                entry = p.entry,
                                cols = p.cols,
                                rows = p.rows,
                                resizing = resizingId == p.entry.id,
                                selectionMode = selectionMode,
                                selected = p.entry.id in selectedIds,
                                onToggleSelect = { onToggleSelect(p.entry.id) },
                                onOpen = { onOpen(p.entry) },
                                onEnterResize = { resizingId = p.entry.id },
                                onMenu = {
                                    resizingId = p.entry.id
                                    onLongPress(p.entry)
                                },
                                // 长按出框后不松手直接拖：这是「移动」，不是改尺寸。
                                // 位置一律用 root 坐标算，卡片本身在动也不会产生反馈抖动。
                                // 传进来的是窗口坐标（卡片自己换算好的）
                                onMoveStart = { root ->
                                    val id = resizingId ?: p.entry.id
                                    val cur = placements.firstOrNull { it.entry.id == id }
                                    if (cur != null) {
                                        cardMove.begin(root, cur.col, cur.row, cur.cols, cur.rows)
                                    }
                                },
                                onMove = { root ->
                                    val id = resizingId ?: p.entry.id
                                    val cur = placements.firstOrNull { it.entry.id == id }
                                    if (cur != null) {
                                        if (cardMove.resolve(root, unitPx, layoutColumns)) {
                                            preview = TilePreview(
                                                id, cardMove.col, cardMove.row, cur.cols, cur.rows
                                            )
                                        }
                                    }
                                },
                                onMoveEnd = {
                                    val id = resizingId
                                    if (id != null) commitMove(id, cardMove.col, cardMove.row)
                                }
                            )
                        }
                    }
                }

                // 多选划选层：盖在磁贴上方，只在**拖动**时接管（点击不消费，
                // 仍由卡片自己处理「看详情 / 点复选圈」）。手指划过的磁贴逐个报上去。
                if (selectionMode) {
                    val placementsS = rememberUpdatedState(placements)
                    val onDragS = rememberUpdatedState(onSelectDrag)
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    var dragging = false
                                    var abandoned = false
                                    val hit = LinkedHashSet<String>()
                                    while (true) {
                                        val e = awaitPointerEvent()
                                        val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                                        val dx = ch.position.x - down.position.x
                                        val dy = ch.position.y - down.position.y
                                        if (!dragging && !abandoned) {
                                            if (abs(dx) > viewConfiguration.touchSlop ||
                                                abs(dy) > viewConfiguration.touchSlop
                                            ) {
                                                // 横向为主 = 划选；纵向为主 = 交给列表滚动，直接放手
                                                if (abs(dx) > abs(dy) * 1.2f) dragging = true
                                                else abandoned = true
                                            }
                                        }
                                        if (!dragging && abandoned) break
                                        if (dragging) {
                                            ch.consume()
                                            val px = ch.position
                                            for (pl in placementsS.value) {
                                                val r = tileRect(pl, gapPx, unitPx, cellPx)
                                                if (px.x >= r.x && px.x <= r.x + r.w &&
                                                    px.y >= r.y && px.y <= r.y + r.h
                                                ) hit.add(pl.entry.id)
                                            }
                                            if (hit.isNotEmpty()) onDragS.value(hit.toList())
                                        }
                                        if (!ch.pressed) break
                                    }
                                }
                            }
                    )
                }
            }
            Spacer(Modifier.height(72.dp))
        }

        // 整屏手势层：盖在网格上面。
        // 放这里而不是磁贴卡片内部，是因为 Compose 只把触摸事件派发给父布局边界内的子节点，
        // 卡片四周的白点有一半在框外，挂在卡片里根本按不到。
        val active = placements.firstOrNull { it.entry.id == resizingId }
        if (active != null) {
            val origin = gridPos - rootPos
            val r = tileRect(active, gapPx, unitPx, cellPx)
            ResizeOverlay(
                rect = TileRect(r.x + origin.x, r.y + origin.y, r.w, r.h),
                baseCol = active.col,
                baseRow = active.row,
                baseCols = active.cols,
                baseRows = active.rows,
                columns = layoutColumns,
                unitPx = unitPx,
                fits = ::fits,
                onPreview = { c, rw, cs, rs -> preview = TilePreview(active.entry.id, c, rw, cs, rs) },
                onCommit = { c, rw, cs, rs -> commitResize(active.entry.id, c, rw, cs, rs) },
                onMenu = { onLongPress(active.entry) },
                onExit = { exitResize() }
            )
        }
    }
}

private data class TilePlacement(
    val entry: CollectionEntry,
    val col: Int,
    val row: Int,
    val cols: Int,
    val rows: Int
)

/** 拖动中的预览：左上角坐标 + 占位 */
private data class TilePreview(
    val id: String,
    val col: Int,
    val row: Int,
    val cols: Int,
    val rows: Int
)

/** 磁贴在屏幕上的矩形（px）。 */
private data class TileRect(val x: Float, val y: Float, val w: Float, val h: Float) {
    val centerX: Float get() = x + w / 2f
    val centerY: Float get() = y + h / 2f
    fun contains(p: Offset): Boolean = p.x >= x && p.x <= x + w && p.y >= y && p.y <= y + h
}

private fun tileOrigin(p: TilePlacement, gapPx: Float, unitPx: Float): Offset =
    Offset(gapPx + unitPx * p.col, gapPx + unitPx * p.row)

private fun tileRect(p: TilePlacement, gapPx: Float, unitPx: Float, cellPx: Float): TileRect {
    val o = tileOrigin(p, gapPx, unitPx)
    return TileRect(
        o.x, o.y,
        cellPx * p.cols + gapPx * (p.cols - 1),
        cellPx * p.rows + gapPx * (p.rows - 1)
    )
}

/**
 * 按格子坐标排布。
 *
 * - 有坐标的按坐标放（越界就夹回范围内），和别人的格子重叠时往下顺延找空位；
 * - 没有坐标（新建图集 / col=-1）的，行优先找第一个放得下的空位；
 * - 最后做**行压缩**：一整行都没有磁贴就把这一行删掉，下面的上移。列一律不动。
 */
private fun layoutTiles(
    entries: List<CollectionEntry>,
    columns: Int,
    preview: TilePreview?,
    activeId: String?,
    compact: Boolean
): List<TilePlacement> {
    if (entries.isEmpty()) return emptyList()
    val grid = HashSet<Pair<Int, Int>>()
    val out = HashMap<String, TilePlacement>()

    // 正在拖的那个优先占位：别的磁贴被它压住时往下让位（只压不让，不重排整张网）
    val ordered = if (activeId == null) entries else entries.sortedBy { if (it.id == activeId) 0 else 1 }

    for (e in ordered) {
        val pv = preview?.takeIf { it.id == e.id }
        val cols = (pv?.cols ?: e.spanCols).coerceIn(1, columns.coerceAtMost(MAX_TILE_COLS))
        val rows = (pv?.rows ?: e.spanRows).coerceIn(1, MAX_TILE_ROWS)
        var col = pv?.col ?: e.col
        var row = pv?.row ?: e.row
        val auto = col < 0 || row < 0
        if (auto) {
            // 新建 / 还没定位的图集：固定在**左边第一列**往下找第一个放得下的空位。
            // 不再从左上角开始行优先扫描 —— 那样新图集会挤到第一行中间，
            // 看着像「插到别人前面」。
            val c = 0
            var r = 0
            while (r <= 400) {
                var free = c + cols <= columns
                if (free) {
                    outer@ for (rr in r until r + rows) {
                        for (cc in c until c + cols) {
                            if (grid.contains(rr to cc)) { free = false; break@outer }
                        }
                    }
                }
                if (free) break
                r++
            }
            col = c
            row = r
        } else {
            col = col.coerceIn(0, (columns - cols).coerceAtLeast(0))
            row = row.coerceAtLeast(0)
            var guard = 0
            while (guard++ < 400) {
                var overlap = false
                for (rr in row until row + rows) {
                    for (cc in col until col + cols) {
                        if (grid.contains(rr to cc)) { overlap = true; break }
                    }
                    if (overlap) break
                }
                if (!overlap) break
                row++
            }
        }
        for (rr in row until row + rows) for (cc in col until col + cols) grid.add(rr to cc)
        out[e.id] = TilePlacement(e, col, row, cols, rows)
    }

    if (!compact) return entries.mapNotNull { out[it.id] }

    // 行压缩：整行为空才删，列保留（允许左右留空）
    val usedRows = grid.map { it.first }.toSortedSet()
    val shift = HashMap<Int, Int>()
    var next = 0
    for (r in usedRows) shift[r] = next++

    return entries.mapNotNull { e ->
        out[e.id]?.let { it.copy(row = shift[it.row] ?: 0) }
    }
}

/**
 * 按住白点拖动的尺寸状态。
 *
 * 按下时冻结起点、原始坐标与尺寸；之后每帧用「起点 → 当前点」的累计位移换算格数。
 * 用累计位移而不是单帧增量：单帧位移常常远小于一格，逐帧 roundToInt 永远是 0（拖不动）。
 * 拖左边/上边时**对边固定**，左上角跟着手指反向移动。
 */
private enum class HandleSide { LEFT, RIGHT, TOP, BOTTOM }

private class DragState {
    var col = 0
        private set
    var row = 0
        private set
    var cols = 1
        private set
    var rows = 1
        private set
    private var down = Offset.Zero
    private var centerX = 0f
    private var centerY = 0f
    private var baseCol = 0
    private var baseRow = 0
    private var baseCols = 1
    private var baseRows = 1
    private var decided = false
    private var horizontal = false
    private var fromStart = false
    private var started = false

    fun begin(
        down: Offset,
        rect: TileRect,
        col: Int,
        row: Int,
        cols: Int,
        rows: Int,
        handle: HandleSide? = null
    ) {
        this.down = down
        centerX = rect.centerX
        centerY = rect.centerY
        baseCol = col
        baseRow = row
        baseCols = cols
        baseRows = rows
        this.col = col
        this.row = row
        this.cols = cols
        this.rows = rows
        if (handle == null) {
            decided = false
            horizontal = false
            fromStart = false
        } else {
            decided = true
            horizontal = handle == HandleSide.LEFT || handle == HandleSide.RIGHT
            fromStart = handle == HandleSide.LEFT || handle == HandleSide.TOP
        }
        started = true
    }

    /** 返回 true 表示尺寸/位置变了。没变化返回 false。 */
    fun resolve(
        cur: Offset,
        unitPx: Float,
        columns: Int,
        fits: (Int, Int, Int, Int) -> Boolean
    ): Boolean {
        if (!started) return false
        val dx = (cur.x - down.x) / unitPx
        val dy = (cur.y - down.y) / unitPx
        if (!decided) {
            if (abs(dx) < 0.06f && abs(dy) < 0.06f) return false
            decided = true
            horizontal = abs(dx) >= abs(dy)
            fromStart = if (horizontal) down.x < centerX else down.y < centerY
        }
        val maxSpan = columns.coerceAtMost(MAX_TILE_COLS)
        var nc = cols
        var nr = rows
        var ncol = col
        var nrow = row

        if (horizontal) {
            val n = dx.roundToInt()
            if (fromStart) {
                // 拖左边：右边缘不动，左边跟着走
                val right = baseCol + baseCols
                nc = (baseCols - n).coerceIn(1, maxSpan)
                ncol = right - nc
                if (ncol < 0) {
                    ncol = 0
                    nc = right.coerceIn(1, maxSpan)
                }
            } else {
                // 拖右边：左边缘不动
                nc = (baseCols + n).coerceIn(1, maxSpan)
                ncol = baseCol
                if (ncol + nc > columns) nc = (columns - ncol).coerceAtLeast(1)
            }
        } else {
            val n = dy.roundToInt()
            if (fromStart) {
                // 拖上边：下边缘不动，上边跟着走
                val bottom = baseRow + baseRows
                nr = (baseRows - n).coerceIn(1, MAX_TILE_ROWS)
                nrow = bottom - nr
                if (nrow < 0) {
                    nrow = 0
                    nr = bottom.coerceIn(1, MAX_TILE_ROWS)
                }
            } else {
                nr = (baseRows + n).coerceIn(1, MAX_TILE_ROWS)
                nrow = baseRow
            }
        }

        if (ncol == col && nrow == row && nc == cols && nr == rows) return false
        if (!fits(ncol, nrow, nc, nr)) return false
        col = ncol
        row = nrow
        cols = nc
        rows = nr
        return true
    }
}

/**
 * 移动图集的状态：按下时冻结起点与原始格子坐标，之后按累计位移整体挪格子。
 * 尺寸保持不变；列夹在网格内，行只要求 ≥ 0（允许往下留空）。
 */
private class MoveState {
    var col = 0
        private set
    var row = 0
        private set
    private var down = Offset.Zero
    private var baseCol = 0
    private var baseRow = 0
    private var cols = 1
    private var started = false

    fun begin(down: Offset, col: Int, row: Int, cols: Int, rows: Int) {
        this.down = down
        baseCol = col
        baseRow = row
        this.col = col
        this.row = row
        this.cols = cols
        started = true
    }

    fun resolve(cur: Offset, unitPx: Float, columns: Int): Boolean {
        if (!started) return false
        val dc = ((cur.x - down.x) / unitPx).roundToInt()
        val dr = ((cur.y - down.y) / unitPx).roundToInt()
        val nc = (baseCol + dc).coerceIn(0, (columns - cols).coerceAtLeast(0))
        val nr = (baseRow + dr).coerceAtLeast(0)
        if (nc == col && nr == row) return false
        col = nc
        row = nr
        return true
    }
}

@Composable
private fun CollectionTileCard(
    entry: CollectionEntry,
    cols: Int,
    rows: Int,
    resizing: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onOpen: () -> Unit,
    onEnterResize: () -> Unit,
    onMenu: () -> Unit,
    onMoveStart: (Offset) -> Unit,
    onMove: (Offset) -> Unit,
    onMoveEnd: () -> Unit
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val handleColor = if (dark) Color.White else Color.Black
    val dotCore = MaterialTheme.colorScheme.surface
    // 右上角复选圈的热区（含一点余量）：点击这块不打开详情
    val checkHitPx = with(LocalDensity.current) { 26.dp.toPx() }

    // pointerInput 的 key 里不能带 resizing：一进调整态手势块就会被重建，
    // 正在按着的那根手指随之丢掉（表现为"长按出框后再拖没反应"）。
    val resizingS = rememberUpdatedState(resizing)
    val selectModeS = rememberUpdatedState(selectionMode)
    val openS = rememberUpdatedState(onOpen)
    val enterS = rememberUpdatedState(onEnterResize)
    val menuS = rememberUpdatedState(onMenu)
    // 卡片在窗口中的位置：手指局部坐标 + 它 = 屏幕坐标，
    // 卡片自身在动画移动时也不会算错位移。
    val cardRoot = remember { mutableStateOf(Offset.Zero) }
    val moveStartS = rememberUpdatedState(onMoveStart)
    val moveS = rememberUpdatedState(onMove)
    val moveEndS = rememberUpdatedState(onMoveEnd)

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { cardRoot.value = it.positionInRoot() }
    ) {
        Box(
            Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .then(
                    // 多选选中：加一圈主题色描边（画在裁剪范围内，不会溢出圆角）
                    if (selected) Modifier.border(
                        2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)
                    ) else Modifier
                )
                .pointerInput(entry.id) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop * 1.5f
                        var moved = false

                        // 已经出框：移动 / 白点改尺寸 / 点外部收起都交给整屏手势层
                        if (resizingS.value) return@awaitEachGesture

                        // 多选模式：短按抬手 = 打开图集详情；不响应长按（长按留给划选）。
                        // 右上角复选圈那块不打开详情 —— 那里由上面的 clickable 切换选中。
                        if (selectModeS.value) {
                            var moved2 = false
                            while (true) {
                                val e = awaitPointerEvent()
                                val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                                if ((ch.position - down.position).getDistance() > slop) moved2 = true
                                if (!ch.pressed) break
                            }
                            // 右上角复选圈那块不打开详情（那里由覆盖在上面的 clickable 切换选中）。
                            // 小磁贴上热区跟着缩小，否则整张卡都点不出详情。
                            val checkHit = minOf(checkHitPx, size.width * 0.55f)
                            val inCheck = down.position.x >= size.width - checkHit &&
                                down.position.y <= checkHit
                            if (!moved2 && !inCheck) openS.value()
                            return@awaitEachGesture
                        }

                        // 未出框：短按 = 打开；按住 500ms = 出调整框
                        val held500 = withTimeoutOrNull(500L) {
                            while (true) {
                                val e = awaitPointerEvent()
                                val ch = e.changes.firstOrNull { it.id == down.id }
                                    ?: return@withTimeoutOrNull
                                if ((ch.position - down.position).getDistance() > slop) {
                                    moved = true; return@withTimeoutOrNull
                                }
                                if (!ch.pressed) return@withTimeoutOrNull
                            }
                        }
                        if (moved) return@awaitEachGesture
                        if (held500 != null) {
                            openS.value()
                            return@awaitEachGesture
                        }

                        enterS.value()

                        // 出框后不松手：继续按着 → 满 1300ms 弹菜单；一拖动 → 移动图集
                        val held800 = withTimeoutOrNull(800L) {
                            while (true) {
                                val e = awaitPointerEvent()
                                val ch = e.changes.firstOrNull { it.id == down.id }
                                    ?: return@withTimeoutOrNull
                                if ((ch.position - down.position).getDistance() > slop) {
                                    moved = true; return@withTimeoutOrNull
                                }
                                if (!ch.pressed) return@withTimeoutOrNull
                            }
                        }
                        if (moved) {
                            moveStartS.value(cardRoot.value + down.position)
                            while (true) {
                                val e = awaitPointerEvent()
                                val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                                ch.consume()
                                val pressed = ch.pressed
                                moveS.value(cardRoot.value + ch.position)
                                if (!pressed) break
                            }
                            moveEndS.value()
                            return@awaitEachGesture
                        }
                        if (held800 == null) {
                            menuS.value()
                            consumeUntilUp(down.id)
                        }
                    }
                }
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // 名字固定在底部占一条；图片区在上面。尺寸随磁贴大小缩放，
                // 6 列的小磁贴上也不会让名字条吃掉整块。
                val nameH = (maxHeight * 0.24f).coerceIn(13.dp, 22.dp)
                val pad = (minOf(maxWidth, maxHeight) * 0.07f).coerceIn(2.dp, 7.dp)
                val gap = (pad * 0.55f).coerceIn(1.dp, 4.dp)
                // 字号跟着名字条高度走：6 列的小磁贴上也塞得下，不会被裁掉
                val nameSize = with(LocalDensity.current) { (nameH * 0.6f).toSp() }
                Column(Modifier.fillMaxSize()) {
                    TileImages(
                        covers = entry.covers,
                        cols = cols,
                        rows = rows,
                        total = entry.count,
                        pad = pad,
                        gap = gap,
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(nameH)
                            .padding(horizontal = pad),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            entry.name,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = nameSize,
                                lineHeight = nameSize
                            ),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                // 多选：右上角复选圈。点它切换选中；点磁贴本体仍是打开详情。
                // 尺寸跟着磁贴走 —— 6 列的小磁贴只有二十几 dp，固定 20dp 会盖掉大半张图。
                if (selectionMode) {
                    val checkD = (minOf(maxWidth, maxHeight) * 0.30f).coerceIn(13.dp, 21.dp)
                    val checkIcon = checkD * 0.62f
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(checkD)
                            .clip(CircleShape)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary
                                else Color.Black.copy(alpha = 0.42f)
                            )
                            .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                            .clickable { onToggleSelect() },
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = "已选中",
                                tint = Color.White,
                                modifier = Modifier.size(checkIcon)
                            )
                        }
                    }
                }
            }
        }

        if (resizing && !selectionMode) {
            Canvas(Modifier.matchParentSize()) {
                drawRoundRect(
                    color = handleColor,
                    cornerRadius = CornerRadius(12.dp.toPx()),
                    style = Stroke(2.dp.toPx()),
                    alpha = 0.95f
                )
                // 四边中点白点：圆心精确落在边框线上（一半框内一半框外）
                val outerR = 6.dp.toPx()
                val innerR = 4.dp.toPx()
                val dots = listOf(
                    Offset(size.width / 2f, 0f),
                    Offset(size.width / 2f, size.height),
                    Offset(0f, size.height / 2f),
                    Offset(size.width, size.height / 2f)
                )
                for (p in dots) {
                    drawCircle(handleColor, outerR, p)
                    drawCircle(dotCore, innerR, p)
                }
            }
        }

    }
}

/** 长按弹菜单后，吞掉本次手势直到抬起，避免抬手触发别的点击 */
private suspend fun AwaitPointerEventScope.consumeUntilUp(id: PointerId) {
    while (true) {
        val e = awaitPointerEvent()
        val ch = e.changes.firstOrNull { it.id == id } ?: break
        ch.consume()
        if (!ch.pressed) break
    }
}

/**
 * 整屏调整手势层。
 *
 * - 起点在框内：按住不动 500ms 弹菜单；抬手退出；拖动按主方向改尺寸。
 * - 起点在框外：抬手即收起调整框。
 */
@Composable
private fun ResizeOverlay(
    rect: TileRect,
    baseCol: Int,
    baseRow: Int,
    baseCols: Int,
    baseRows: Int,
    columns: Int,
    unitPx: Float,
    fits: (Int, Int, Int, Int) -> Boolean,
    onPreview: (Int, Int, Int, Int) -> Unit,
    onCommit: (Int, Int, Int, Int) -> Unit,
    onMenu: () -> Unit,
    onExit: () -> Unit
) {
    val rectS = rememberUpdatedState(rect)
    val colS = rememberUpdatedState(baseCol)
    val rowS = rememberUpdatedState(baseRow)
    val colsS = rememberUpdatedState(baseCols)
    val rowsS = rememberUpdatedState(baseRows)
    val columnsS = rememberUpdatedState(columns)
    val unitS = rememberUpdatedState(unitPx)
    val fitsS = rememberUpdatedState(fits)
    val previewS = rememberUpdatedState(onPreview)
    val commitS = rememberUpdatedState(onCommit)
    val menuS = rememberUpdatedState(onMenu)
    val exitS = rememberUpdatedState(onExit)
    val drag = remember { DragState() }
    val move = remember { MoveState() }

    val density = LocalDensity.current
    // 白点的触控热区：比画出来的点大得多，手指才按得住
    val handleR = with(density) { 24.dp.toPx() }

    /** 按下点是否落在四个白点之一上；是则返回对应边。 */
    fun hitHandle(p: Offset): HandleSide? {
        val r = rectS.value
        val dots = listOf(
            HandleSide.LEFT to Offset(r.x, r.centerY),
            HandleSide.RIGHT to Offset(r.x + r.w, r.centerY),
            HandleSide.TOP to Offset(r.centerX, r.y),
            HandleSide.BOTTOM to Offset(r.centerX, r.y + r.h)
        )
        var best: HandleSide? = null
        var bestD = handleR
        for ((side, c) in dots) {
            val d = (c - p).getDistance()
            if (d <= bestD) {
                bestD = d
                best = side
            }
        }
        return best
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start = down.position
                    val r = rectS.value
                    // 一次按下就把模式定死：按在白点上 = 改尺寸，按在框内 = 移动，按在框外 = 收起
                    val handle = hitHandle(start)

                    if (handle != null) {
                        drag.begin(
                            start, r,
                            colS.value, rowS.value, colsS.value, rowsS.value,
                            handle
                        )
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                            ch.consume()
                            val pressed = ch.pressed
                            if (drag.resolve(ch.position, unitS.value, columnsS.value, fitsS.value)) {
                                previewS.value(drag.col, drag.row, drag.cols, drag.rows)
                            }
                            if (!pressed) break
                        }
                        commitS.value(drag.col, drag.row, drag.cols, drag.rows)
                        return@awaitEachGesture
                    }

                    if (!r.contains(start)) {
                        var tapped = false
                        withTimeoutOrNull(600L) {
                            while (true) {
                                val e = awaitPointerEvent()
                                val ch = e.changes.firstOrNull { it.id == down.id }
                                    ?: return@withTimeoutOrNull
                                if ((ch.position - start).getDistance() > viewConfiguration.touchSlop) {
                                    return@withTimeoutOrNull
                                }
                                if (!ch.pressed) {
                                    tapped = true
                                    return@withTimeoutOrNull
                                }
                            }
                        }
                        if (tapped) exitS.value()
                        return@awaitEachGesture
                    }

                    // 框内：按住 500ms 弹菜单；拖动 = 移动（尺寸不变）；点一下保持白框
                    var moved = false
                    var released = false
                    val timedOut = withTimeoutOrNull(500L) {
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == down.id }
                                ?: return@withTimeoutOrNull
                            if ((ch.position - start).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                                return@withTimeoutOrNull
                            }
                            if (!ch.pressed) {
                                released = true
                                return@withTimeoutOrNull
                            }
                        }
                    }
                    if (timedOut == null && !moved && !released) {
                        menuS.value()
                        consumeUntilUp(down.id)
                        return@awaitEachGesture
                    }
                    if (released || !moved) return@awaitEachGesture

                    move.begin(start, colS.value, rowS.value, colsS.value, rowsS.value)
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                        ch.consume()
                        val pressed = ch.pressed
                        if (move.resolve(ch.position, unitS.value, columnsS.value)) {
                            previewS.value(move.col, move.row, colsS.value, rowsS.value)
                        }
                        if (!pressed) break
                    }
                    commitS.value(move.col, move.row, colsS.value, rowsS.value)
                }
            }
    )
}

/**
 * 拼贴封面：每张图独立成块，四周留白、彼此留缝；
 * 只有整块拼贴的四个外角是圆的，中间的图不带圆角
 * （例如 3×3 的右下角那张，只有右下角有圆角）。
 */
@Composable
private fun TileImages(
    covers: List<Photo>,
    cols: Int,
    rows: Int,
    total: Int,
    pad: Dp,
    gap: Dp,
    modifier: Modifier = Modifier
) {
    if (covers.isEmpty()) {
        Box(modifier, Alignment.Center) {
            Text("$total 张", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val radius = 8.dp
    Column(
        modifier.padding(pad),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        for (r in 0 until rows) {
            androidx.compose.foundation.layout.Row(
                Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap)
            ) {
                for (c in 0 until cols) {
                    val idx = r * cols + c
                    if (idx >= covers.size) {
                        // 空位留白：不画占位块，避免小磁贴里一堆色块
                        Box(Modifier.weight(1f).fillMaxHeight())
                        continue
                    }
                    val shape = RoundedCornerShape(
                        topStart = if (r == 0 && c == 0) radius else 0.dp,
                        topEnd = if (r == 0 && c == cols - 1) radius else 0.dp,
                        bottomStart = if (r == rows - 1 && c == 0) radius else 0.dp,
                        bottomEnd = if (r == rows - 1 && c == cols - 1) radius else 0.dp
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(shape)
                    ) {
                        Image(
                            painter = rememberAsyncImagePainter(covers[idx].uri),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

/** 双指捏合改列数：张开（ratio>1）减少列数，捏合增加列数，1~6 列；松手吸附。 */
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
                    val target = ceil(from).toInt().coerceIn(1, MAX_TILE_COLS)
                    scope.launch {
                        animate(
                            initialValue = from,
                            targetValue = target.toFloat(),
                            animationSpec = tween(220, easing = FastOutSlowInEasing)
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
            displayColumns.floatValue =
                (startColumns / (dist / startDist)).coerceIn(1f, MAX_TILE_COLS.toFloat())
            event.changes.forEach { it.consume() }
        }
    }
}
