package com.watchgallery.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow

/** 抽屉收起时，屏幕底部用于「上滑拉起抽屉」的把手区高度 */
val ActionDrawerHandleZone = 38.dp

/**
 * 上滑操作抽屉 —— **一份实现，两处使用**：查看大图页的看图抽屉、图集详情的图集抽屉。
 *
 * 两块东西被刻意抽出来共用，因为它们对用户来说必须是同一个抽屉：
 *  - 底部那条 44dp 的白色短把手（收起态），上滑拉起；
 *  - 玻璃面板：整屏高、18dp 圆角、面板自身透明，背后是固定的毛玻璃背板
 *    （[BlurBand] 只揭开面板盖住的那一段，所以拖动时背景色块是钉死的）；
 *  - 面板里是缩放列表（[ScalingScrollColumn]）：居中项最大、上下渐隐，表冠可滚。
 *
 * 谁传什么：
 *  - 看图页：`channel = VIEWER`（糊的是大图），列表是编辑 / 详细信息 / 加入图集 / 重命名 / 删除；
 *  - 图集详情：`channel = GALLERY`（糊的是相册），列表是详细信息 / 重命名 / 删除图集。
 *
 * @param title 面板顶部那行文字（看图页是文件名，图集页是「图集名 · N 张照片」）
 * @param crownEvents 表冠增量流；[crownEnabled] 为 false 时不响应（例如弹窗开着）
 * @param onVisibleChanged 抽屉从「完全收起」变成「露出一点」或反之时的回调
 */
@Composable
fun ActionDrawer(
    state: DrawerState,
    title: String,
    blurEnabled: Boolean,
    channel: BlurBackdrop.Channel,
    crownEvents: Flow<Float>,
    crownEnabled: () -> Boolean = { true },
    onVisibleChanged: (Boolean) -> Unit = {},
    /** 绘制阶段的整层不透明度：套二级页（如加入图集）时淡出到 0，视觉让位但不销毁状态。
     *  用 lambda 在绘制阶段读，不引起重组。 */
    visualAlpha: () -> Float = { 1f },
    content: LazyListScope.() -> Unit
) {
    val density = LocalDensity.current
    val cfg = LocalConfiguration.current
    val screenH = with(density) { cfg.screenHeightDp.dp.toPx() }
    val slopPx = with(density) { 6.dp.toPx() }
    val view = LocalView.current
    val window = remember(view) { view.context.findHostActivity()?.window }

    // 吸附动画：整条抽屉生命周期只有这一条协程
    DrawerSettle(state)

    // 露出一点点就不许再抓背景，否则几帧之后面板上的按钮会被糊进毛玻璃里；
    // 完全收起之后再补一帧干净的（只在真的打开过才补，避免进页面就白拍一张）。
    val visible by remember { derivedStateOf { state.progress.floatValue > 0.002f } }
    var everOpen by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        onVisibleChanged(visible)
        if (visible) {
            everOpen = true
            BlurBackdrop.setCovered(true, channel)
        } else {
            BlurBackdrop.setCovered(false, channel)
            if (everOpen && blurEnabled && window != null) {
                BlurBackdrop.refreshSoon(window, 80, channel)
            }
        }
    }
    // 离开这一屏时把门开回来，否则下次进来拍到的永远是「抽屉盖着」那一帧
    DisposableEffect(Unit) {
        onDispose { BlurBackdrop.setCovered(false, channel) }
    }

    Box(Modifier.fillMaxSize().graphicsLayer { alpha = visualAlpha() }) {
        // ── 收起状态：底部把手，从这里上滑拉起抽屉 ──
        // ⚠️ 这个节点必须**常驻**：以前写成 `if (!drawerOpen)`，手指正拉到一半、
        // progress 刚过 0.5 时它被移出组合，指针协程随之取消 —— release() 不执行、
        // dragging 一直是 true，吸附协程直接 return，抽屉就冻在屏幕中间。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(ActionDrawerHandleZone)
                .graphicsLayer { alpha = (1f - state.progress.floatValue).coerceIn(0f, 1f) }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // 按下就抓一帧：此刻抽屉还在屏幕外，拍到的是干净背景
                        if (blurEnabled && window != null) {
                            BlurBackdrop.capture(window, channel)
                        }
                        awaitDrawerDrag(
                            state = state,
                            down = down,
                            travelPx = screenH,
                            slopPx = slopPx
                        )
                    }
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                Modifier
                    .padding(bottom = 10.dp)
                    .width(44.dp)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.55f))
            )
        }

        // ── 毛玻璃条：固定在屏幕底部，只露出抽屉盖住的那一条 ──
        if (blurEnabled) {
            BlurBand(
                heightPx = { (state.progress.floatValue * screenH).coerceIn(0f, screenH) },
                dim = 0.20f,
                cornerRadiusPx = with(density) { 18.dp.toPx() },
                channel = channel
            )
        }

        // ── 抽屉面板：整屏高，靠 translationY 升降，自身透明（玻璃板）──
        // 拖拽只挂在顶部把手上（设置抽屉同款），下面的操作做成一个列表：
        // 加功能直接往下加 item、超出一屏能滚动，且列表滚动不与抽屉拖拽抢手势。
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(with(density) { screenH.toDp() })
                .graphicsLayer { translationY = (1f - state.progress.floatValue) * screenH },
            color = if (blurEnabled) Color.Transparent else MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 顶部把手：下滑收起抽屉
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                awaitDrawerDrag(
                                    state = state,
                                    down = down,
                                    travelPx = screenH,
                                    slopPx = with(density) { 8.dp.toPx() }
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .width(40.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.55f))
                    )
                }

                // ── 标题：居中一行 ──
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 6.dp)
                )

                // ── 操作项列表：往下加 item 即可，超出一屏可滚动 ──
                ScalingScrollColumn(
                    crownEvents = crownEvents,
                    crownEnabled = crownEnabled,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    content = content
                )
            }
        }
    }
}
