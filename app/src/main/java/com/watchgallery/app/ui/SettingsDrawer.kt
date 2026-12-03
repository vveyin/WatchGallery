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
    /** 底部索引条：主界面屏数（1 = 图片视频合并，只画一条线；2 = 图片/视频两屏画两段） */
    pageCount: Int = 1,
    /** 连续翻页进度：currentPage + currentPageOffsetFraction，索引条据此实时插值。
     *  同样用 lambda：每帧都变的值放到绘制阶段读，只重绘、不引起任何重组。 */
    pageProgress: () -> Float = { 0f },
    /** 底部把手（索引条）的不透明度：打开大图时渐隐、右划返回时随手指进度渐显。
     *  同样在绘制阶段读，只重绘这一小块。 */
    handleAlpha: () -> Float = { 1f },
    /** 底部把手是否接管「上滑打开设置」的手势。进图集详情时是 false —— 那一屏有自己的抽屉。 */
    handleEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val slopPx = with(density) { 5.dp.toPx() }
    val screenW = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }

    val view = LocalView.current
    val window = remember(view) { view.context.findHostActivity()?.window }
    val screenH = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }

    DrawerSettle(state) { open -> if (open) onOpened() else onClosed() }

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
                            awaitDrawerDrag(
                                state = state,
                                down = down,
                                travelPx = collapsedY,
                                slopPx = slopPx,
                                onClaimed = { BlurBackdrop.setCovered(true) }
                            )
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
                    GrabLine(modifier = Modifier.padding(top = 10.dp))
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
 * - 两屏（图片 / 视频）：画两段半透明短条。宽度与亮度按**连续翻页进度**插值，
 *   手指拖动时两段实时渐变（像手机相册的页码条），不是等翻完页才跳变；
 * - 单屏（图片视频共同展示）：退化为原来的一条细线。
 * 位置本身不会被点击切页（切页靠左右滑），只是视觉指示 + 上滑手势区。
 *
 * 整条用 Canvas 画、进度在绘制阶段读：每段槽位宽度固定，条宽在槽内居中变化，
 * 于是每帧只重绘这一小块，不会因为「宽度是布局参数」而每帧重新测量整行。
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
    val slot = 20.dp
    val gap = 6.dp
    val totalWidth = slot * pageCount + gap * (pageCount - 1)
    androidx.compose.foundation.Canvas(
        modifier = modifier.width(totalWidth).height(3.dp)
    ) {
        val p = progress()
        if (!p.isFinite()) return@Canvas
        val slotPx = slot.toPx()
        val gapPx = gap.toPx()
        val minW = 8.dp.toPx()
        val maxW = 20.dp.toPx()
        for (i in 0 until pageCount) {
            // 1 = 完全停在当前页；0 = 完全离开。相邻两页随滑动连续过渡
            val near = (1f - kotlin.math.abs(p - i)).coerceIn(0f, 1f)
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
