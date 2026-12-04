package com.watchgallery.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 设置抽屉 —— 常驻在主界面之上的一整屏面板。
 *
 * 进度语义和另外两处抽屉完全一致（[DrawerState]）：0 = 收起在屏幕外，1 = 铺满。
 * 拖动只写一个 Float，松手后由 [DrawerSettle] 一条协程吸附 —— 与 f-x 的 `TabDeck` 同款。
 *
 * 交互：
 *  - 主界面底部一条白线，上滑 → 抽屉跟手升起；
 *  - 抽屉顶部一条白线，下滑 → 跟手降下（二级菜单不响应，用左缘右划返回）；
 *  - 松手按**方向**吸附：往上拉过一点点就展开、往下拉过一点点就收起。
 *
 * 背景：抽屉背后铺一张静态毛玻璃（[BlurBand]），像素固定在屏幕坐标上，
 * 抽屉只负责"揭开"它。抓图时机是手指按下的那一瞬（抽屉还在屏幕外）。
 */
@Composable
fun SettingsDrawer(
    state: DrawerState,
    collapsedY: Float,
    canDragDown: Boolean,
    enabled: Boolean,
    blurEnabled: Boolean,
    onOpened: () -> Unit,
    onClosed: () -> Unit,
    /** 面板被浮层盖住的程度：1 = 完全露出，0 = 完全退开（回收站的返回底层）。
     *  用 lambda 而不是 Float：进度每帧都在变，放进绘制阶段读只重绘不重组。 */
    coverProgress: () -> Float = { 1f },
    /** 底部索引条：主界面屏数（1 = 图片视频合并，只画一条线；>1 = 一整条轨道 + 高亮滑块随进度平移） */
    pageCount: Int = 1,
    /** 连续翻页进度：currentPage + currentPageOffsetFraction，索引条据此实时插值。
     *  同样用 lambda：每帧都变的值放到绘制阶段读，只重绘、不引起任何重组。 */
    pageProgress: () -> Float = { 0f },
    /** 底部把手（索引条）的不透明度：打开大图时渐隐、右划返回时随手指进度渐显。
     *  同样在绘制阶段读，只重绘这一小块。 */
    handleAlpha: () -> Float = { 1f },
    /** 底部把手是否接管「上滑打开设置」的手势。进图集详情时是 false —— 那一屏有自己的抽屉。 */
    handleEnabled: Boolean = true,
    /** 底部把手区长按 3 秒进入隐私空间。上滑仍是开设置，两个手势共存。 */
    onLongPressPrivacy: () -> Unit = {},
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val slopPx = with(density) { 5.dp.toPx() }
    val screenW = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }

    val view = LocalView.current
    val window = remember(view) { view.context.findHostActivity()?.window }
    val screenH = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }

    DrawerSettle(state) { open -> if (open) onOpened() else onClosed() }

    // 底部把手长按计时用的作用域：awaitEachGesture 是受限挂起作用域，
    // 里面起不了协程，只能用组合层的 scope 启动 3 秒计时器。
    val gestureScope = rememberCoroutineScope()

    // 抽屉只要露出一点，任何抓图都不干净（会把面板自己糊进背景）
    val visible by remember { derivedStateOf { state.progress.floatValue > 0.002f } }
    LaunchedEffect(visible, enabled, blurEnabled) {
        // 不在相册页时这扇门归大图 / 编辑页管，这里一个字都不碰
        if (!enabled) return@LaunchedEffect
        if (visible) {
            BlurBackdrop.setCovered(true)
        } else {
            BlurBackdrop.setCovered(false)
            if (blurEnabled && window != null) BlurBackdrop.refreshSoon(window, 80)
        }
    }

    // 回到相册（抽屉确定在屏幕外）时补一张干净的底图：上一张可能是大图/编辑页留下的
    LaunchedEffect(enabled, blurEnabled) {
        if (!enabled) return@LaunchedEffect
        BlurBackdrop.setCovered(false)
        if (blurEnabled && window != null) {
            kotlinx.coroutines.delay(600)
            BlurBackdrop.capture(window)
        }
    }

    Box(Modifier.fillMaxSize()) {
        // ── 底部上滑把手：主界面可见；抽屉展开后被面板盖住，自然失效 ──
        // 节点**常驻**、只用 alpha 隐藏：打开大图 / 编辑页 / 进图集详情时，
        // 以前是直接把它从组合里摘掉，视觉上「啪」一下消失；现在淡出，
        // 右划返回时还会跟着手指进度一点点浮回来。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(46.dp)
                .graphicsLayer { alpha = handleAlpha().coerceIn(0f, 1f) }
                // 手势只挂在相册主页：图集详情那一屏的底部是它自己的抽屉把手，
                // 这里必须让开，否则上滑会被设置抽屉抢走。
                .then(
                    if (handleEnabled) Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // 按下就先拍一帧：此刻抽屉还在屏幕外，拍到的是干净相册
                            if (blurEnabled && window != null) {
                                BlurBackdrop.setCovered(false)
                                BlurBackdrop.capture(window)
                            }
                            // 上滑开抽屉 与 长按 3 秒进隐私空间共用这一段底部区域：
                            // 按下即启动 3 秒计时；一旦手指滑过 slop 认领为抽屉拖动就撤掉计时，
                            // 反之 3 秒到还按着、没动 → 触发隐私空间并吞掉这次手势。
                            var longPressed = false
                            var dragStarted = false
                            var total = 0f
                            val timer = gestureScope.launch {
                                delay(3000L)
                                if (!longPressed && !dragStarted) {
                                    longPressed = true
                                    onLongPressPrivacy()
                                }
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (longPressed) {
                                        change.consume()
                                        if (!change.pressed) break
                                        continue
                                    }
                                    total += change.position.y - change.previousPosition.y
                                    if (!dragStarted && abs(total) > slopPx) {
                                        dragStarted = state.beginDrag()
                                        if (!dragStarted) break
                                        timer.cancel()
                                        BlurBackdrop.setCovered(true)
                                    }
                                    if (dragStarted) {
                                        change.consume()
                                        state.dragTo(
                                            state.progress.floatValue -
                                                (change.position.y - change.previousPosition.y) / collapsedY
                                        )
                                    }
                                    if (!change.pressed) break
                                }
                            } finally {
                                timer.cancel()
                                if (dragStarted && state.dragging) state.release()
                            }
                        }
                    } else Modifier
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            PageIndicator(
                pageCount = pageCount,
                progress = pageProgress,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }

        // ── 背板：固定铺满整屏，只露出「抽屉盖住的那一块」——与面板退开动画完全解耦 ──
        // 开模糊 = 图片列表的毛玻璃；关模糊 = 纯色底。两者都在这一层画，
        // 不画进下面的面板里，因此回收站进出时面板淡出/淡入都不会带走背景，
        // 露出的始终是这块恒定背板（不再闪出相册图片列表）。
        // 也正因为进回收站前必定停在设置一级菜单、抽屉满展开，这块背板天然铺满全屏，
        // 回收站自身无需再画任何背景，直接复用它。
        BlurBand(
            heightPx = { (state.progress.floatValue * collapsedY).coerceIn(0f, screenH) },
            dim = 0.55f,
            solidColor = if (blurEnabled) null else MaterialTheme.colorScheme.background
        )

        // ── 抽屉面板：整屏，靠 translationY 升降，自身透明（玻璃板）──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = (1f - state.progress.floatValue) * collapsedY
                    // 浮层盖住时面板「缩小 + 左移 + 淡出」，露出时平滑回正：
                    // 与设置二级菜单的一级菜单退开完全同一套参数。
                    val cp = coverProgress().coerceIn(0f, 1f)
                    val eased = 1f - (1f - cp) * (1f - cp)
                    val s = 0.90f + 0.10f * eased
                    scaleX = s
                    scaleY = s
                    translationX = -screenW * 0.05f * (1f - eased)
                    alpha = cp
                }
        ) {
            // 背景不再画在面板里（面板会随浮层退开淡出，把背景一起淡没）。
            // 统一由上面那块独立背板负责，面板自身保持透明。
            content()

            // 顶部下滑把手：仅设置一级菜单显示，白线在抽屉内容顶部（非屏幕顶部）
            if (canDragDown) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(34.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                awaitDrawerDrag(
                                    state = state,
                                    down = down,
                                    travelPx = collapsedY,
                                    slopPx = slopPx
                                )
                            }
                        },
                    contentAlignment = Alignment.TopCenter
                ) {
                    // 收起态抽屉顶部会露出屏幕边缘一点点（长屏更明显），
                    // 让这条白线跟着进度淡入：完全收起时 alpha=0，不显示。
                    // 在绘制阶段读进度，只重绘、不引起重组；拖拽手势仍挂在外层 Box 上。
                    GrabLine(
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .graphicsLayer {
                                alpha = (state.progress.floatValue * 4f).coerceIn(0f, 1f)
                            }
                    )
                }
            }
        }
    }
}

/** 白色半透明引导细线（抽屉顶部下滑把手用） */
@Composable
private fun GrabLine(modifier: Modifier = Modifier) {
    Box(
        modifier
            .width(44.dp)
            .height(3.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.55f))
    )
}

/**
 * 主界面底部索引条：替代原来那条白色细线，同时仍是上滑打开设置的把手区域。
 *
 * 早先是「每屏一段短条」：三屏就是三段、中间带缝。现在三块合为一条 ——
 * 一条半透明整条轨道 + 一个高亮滑块，滑块位置随**连续翻页进度**在轨道上平移，
 * 手指拖动时实时跟手，不是等翻完页才跳变。单屏（图片视频共同展示）退化成一条细线。
 * 位置本身不会被点击切页（切页靠左右滑），只是视觉指示 + 上滑手势区。
 *
 * 整条用 Canvas 画、进度在绘制阶段读：每帧只重绘这一小块，不引起任何重组。
 */
@Composable
private fun PageIndicator(
    pageCount: Int,
    progress: () -> Float,
    modifier: Modifier = Modifier
) {
    if (pageCount <= 1) {
        GrabLine(modifier)
        return
    }
    val barW = 42.dp
    androidx.compose.foundation.Canvas(
        modifier = modifier.width(barW).height(3.dp)
    ) {
        val p = progress().coerceIn(0f, (pageCount - 1).toFloat())
        if (!p.isFinite()) return@Canvas
        val h = size.height
        val radius = androidx.compose.ui.geometry.CornerRadius(h / 2f)
        // 整条轨道
        drawRoundRect(
            color = Color.White.copy(alpha = 0.3f),
            topLeft = androidx.compose.ui.geometry.Offset.Zero,
            size = size,
            cornerRadius = radius
        )
        // 高亮滑块：宽度为整条的 1/pageCount，左端随进度在 [0, 整条-滑块] 之间平移
        val thumbW = size.width / pageCount
        val left = p * (size.width - thumbW) / (pageCount - 1)
        drawRoundRect(
            color = Color.White.copy(alpha = 0.92f),
            topLeft = androidx.compose.ui.geometry.Offset(left, 0f),
            size = androidx.compose.ui.geometry.Size(thumbW, h),
            cornerRadius = radius
        )
    }
}
