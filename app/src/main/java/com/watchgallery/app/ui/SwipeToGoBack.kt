package com.watchgallery.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 交互式返回容器（iOS 风格）：
 *
 * 底层始终渲染「返回后的界面」[backContent]，顶层是当前界面 [content]。
 * 手指从屏幕左边缘按下并向右划动时：
 *  - 顶层跟手右移并逐渐淡出；
 *  - 底层从缩小/偏移状态平滑放大回正，露出返回目标；
 * 松手若位移超过阈值，先把顶层用动画完整滑出屏幕，动画结束后再触发 [onBack]，
 * 这样不会出现「划过去当前界面突然消失」的跳变；未超阈值则动画回弹归位。
 *
 * 只接管"从左边缘开始的水平右划"：一旦判定为垂直滚动或反向滑动就立即放手，
 * 不干扰列表滚动与表冠事件。
 *
 * @param offsetX 可选的外部水平进度状态（0=顶层铺满，widthPx=顶层完全划走）。
 *  传入时，外部（例如常驻的相册/回收站底层）可读取它做同款跟手缩放/透明，
 *  实现与设置页二级菜单一致的「底层跟手缓动」；不传则容器内部自建，行为与以前一致。
 * @param animateEnter 进这一屏时播一遍「从右侧推入」：顶层从屏幕右缘滑进来，
 *  底层（[backContent]）同时从缩小变暗的状态放大回正 —— 就是右划返回的**逆向预览**。
 *  文件夹详情、图集详情都靠它拿到同一个入场动画（同一个容器 = 同一套曲线）。
 * @param onEnterStart 入场动画真正开始（进度已摆到屏幕右缘外）时回调。
 *  外层若自己画了常驻底层并读 [offsetX] 做缩放，必须等这个回调之后才按进度变换，
 *  否则第一帧进度还是 0，底层会先「瞬移」到缩小态再跳回来。
 */
@Composable
fun SwipeBackContainer(
    onBack: () -> Unit,
    backContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
    offsetX: Animatable<Float, AnimationVector1D>? = null,
    animateEnter: Boolean = false,
    onEnterStart: () -> Unit = {}
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val internalOffset = remember { Animatable(0f) }
    val ox = offsetX ?: internalOffset
    val edgePx = with(density) { 26.dp.toPx() }
    val thresholdPx = with(density) { 72.dp.toPx() }
    val touchSlop = with(density) { 8.dp.toPx() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)

        // 入场：先把顶层摆到屏幕右缘外，再滑回 0，底层同步从 0.90 放大回正。
        // entered 之前顶层 alpha 记 0 —— 否则第一帧会以 ox=0 满屏画一次，
        // 下一帧才跳到右缘，看上去就是「闪一下再滑进来」。
        var entered by remember { mutableStateOf(!animateEnter) }
        val enterStartS = androidx.compose.runtime.rememberUpdatedState(onEnterStart)
        LaunchedEffect(widthPx, animateEnter) {
            if (!animateEnter || entered) return@LaunchedEffect
            ox.snapTo(widthPx)
            // 先告诉外面「进度已经摆到右缘外」，再把它置为已入场：
            // 外层常驻底层在同一帧就能拿到正确的起点，不会先缩一下再弹回。
            enterStartS.value()
            entered = true
            ox.animateTo(0f, tween(240, easing = FastOutSlowInEasing))
        }

        // 底层：返回后的界面。随手势进度从「缩小 + 左偏 + 变暗」平滑放大回正。
        // 外部若自己画了常驻底层（传了 offsetX），这里通常传空内容即可，
        // 由外部读同一个 ox 做同款变换；此处保留是为了兼容文件夹视图等独立用法。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 入场还没定位时按「顶层完全在右缘外」算：底层是全屏正常样子，
                    // 和紧接着的第一帧连续，不会先闪一下缩小版列表
                    val progress = if (entered) (ox.value / widthPx).coerceIn(0f, 1f) else 1f
                    // 缓出曲线：手势前半段就有明显层次变化
                    val eased = 1f - (1f - progress) * (1f - progress)
                    val scale = 0.90f + 0.10f * eased
                    scaleX = scale
                    scaleY = scale
                    translationX = -widthPx * 0.05f * (1f - eased)
                    alpha = 0.65f + 0.35f * eased
                }
        ) {
            backContent()
        }

        // 顶层：当前界面，跟手右移 + 淡出，超阈值时完整滑出后再切换页面。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = ox.value
                    val progress = (ox.value / widthPx).coerceIn(0f, 1f)
                    // 入场还没摆好位置时先不画（见上面的 entered）
                    alpha = (1f - 0.38f * progress) * if (entered) 1f else 0f
                }
                .pointerInput(onBack) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.position.x > edgePx) return@awaitEachGesture
                        // 不在按下瞬间 consume：窄屏上第一列照片正落在左缘 26dp 内，
                        // 立即消费会让这一列的单击完全没反应。改为确认是右划后才
                        // 在下面 decided 分支里 consume，单击照常传给照片的 onTap。
                        var totalDx = 0f
                        var totalDy = 0f
                        var decided = false
                        var abandoned = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.all { !it.pressed }) break
                            val change = event.changes.first()
                            val dx = change.position.x - change.previousPosition.x
                            val dy = change.position.y - change.previousPosition.y
                            totalDx += dx
                            totalDy += dy
                            if (!decided && !abandoned) {
                                if (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop) {
                                    if (totalDx > 0f && abs(totalDx) > abs(totalDy) * 1.2f) {
                                        decided = true
                                    } else {
                                        abandoned = true
                                    }
                                }
                            }
                            if (decided) {
                                change.consume()
                                scope.launch { ox.snapTo(totalDx.coerceAtLeast(0f)) }
                            } else if (abandoned) {
                                break // 垂直方向或反向，交还列表
                            }
                        }
                        if (decided && totalDx > thresholdPx) {
                            // 先把当前页完整滑出，动画结束后再切换页面，避免突然消失。
                            scope.launch {
                                ox.animateTo(widthPx, tween(170, easing = FastOutSlowInEasing))
                                onBack()
                                // 不要再在这里 snapTo(0)：此刻浮层还没真正移出组合，
                                // 归零会让它闪一帧原图。由导航层在出栈完成后统一归零。
                            }
                        } else {
                            scope.launch { ox.animateTo(0f, tween(200, easing = FastOutSlowInEasing)) }
                        }
                    }
                }
        ) {
            content()
        }
    }
}

/**
 * 右划返回手势：单独挂在「常驻的顶层页面」（如回收站）上，写共享的 [offsetX]，
 * 超阈值滑出后回调 [onBack]。手势曲线与 [SwipeBackContainer] 完全一致，
 * 这样回收站页无需被 SwipeBackContainer 包裹也能获得同款跟手返回与底层缓动。
 *
 * @param enabled 为 false 时不接管手势（例如正在看图，交给看图浮层）。
 */
@Composable
fun Modifier.swipeBackGesture(
    offsetX: Animatable<Float, AnimationVector1D>,
    onBack: () -> Unit,
    enabled: Boolean = true
): Modifier {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val edgePx = with(density) { 26.dp.toPx() }
    val thresholdPx = with(density) { 72.dp.toPx() }
    val touchSlop = with(density) { 8.dp.toPx() }
    val widthPx = with(density) {
        LocalConfiguration.current.screenWidthDp.dp.toPx()
    }.coerceAtLeast(1f)
    if (!enabled) return this
    return this.pointerInput(onBack) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.position.x > edgePx) return@awaitEachGesture
            // 不在按下瞬间 consume：否则左缘照片的单击会被吞、完全没反应。
            // 确认是右划后再在 decided 分支 consume，单击照常传给照片 onTap。
            var totalDx = 0f
            var totalDy = 0f
            var decided = false
            var abandoned = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.all { !it.pressed }) break
                val change = event.changes.first()
                val dx = change.position.x - change.previousPosition.x
                val dy = change.position.y - change.previousPosition.y
                totalDx += dx
                totalDy += dy
                if (!decided && !abandoned) {
                    if (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop) {
                        if (totalDx > 0f && abs(totalDx) > abs(totalDy) * 1.2f) decided = true
                        else abandoned = true
                    }
                }
                if (decided) {
                    change.consume()
                    scope.launch { offsetX.snapTo(totalDx.coerceAtLeast(0f)) }
                } else if (abandoned) {
                    break
                }
            }
            if (decided && totalDx > thresholdPx) {
                scope.launch {
                    offsetX.animateTo(widthPx, tween(170, easing = FastOutSlowInEasing))
                    onBack()
                    // 归零交给导航层在出栈完成后做，避免浮层闪一帧原图。
                }
            } else if (decided) {
                scope.launch { offsetX.animateTo(0f, tween(200, easing = FastOutSlowInEasing)) }
            }
        }
    }
}
