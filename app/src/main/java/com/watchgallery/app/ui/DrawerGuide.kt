package com.watchgallery.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 首次打开时「设置在哪里」的引导。
 *
 * 方式：整屏压暗 + 底部悬浮的箭头/文字，箭头做循环动画示意操作方向。
 * 点任意处关闭；打开设置抽屉时也会自动收起（由调用方把 visible 置 false）。
 *
 * @param isRound 圆屏底部弧边会切掉内容，底部留白要更大一些。
 * @param horizontal true = 设置做成了「视频右边第四屏」，箭头往右飘（左滑翻页）；
 *                   false = 设置是底部抽屉，箭头往上飘（上滑）。
 */
@Composable
fun DrawerGuideOverlay(
    visible: Boolean,
    isRound: Boolean,
    onDismiss: () -> Unit,
    horizontal: Boolean = false
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(260)),
        exit = fadeOut(tween(200))
    ) {
        // 循环浮动：箭头轻轻飘一下再回落，模拟「滑」的动作。
        // 抽屉模式往上飘（上滑），第四屏模式往右飘（左滑翻到视频右边）。
        val transition = rememberInfiniteTransition(label = "drawer_guide")
        val floatX by transition.animateFloat(
            initialValue = if (horizontal) -10f else 0f,
            targetValue = if (horizontal) 14f else 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(1000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "arrow_float_x"
        )
        val floatY by transition.animateFloat(
            initialValue = if (horizontal) 0f else 8f,
            targetValue = if (horizontal) 0f else -14f,
            animationSpec = infiniteRepeatable(
                animation = tween(1000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "arrow_float"
        )
        // 箭头透明度一起呼吸，上浮到头时最亮，落回时稍暗
        val arrowAlpha by transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "arrow_alpha"
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.7f))
                // 点任意处关闭；去掉水波纹，只做纯暗化引导
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Column(
                modifier = Modifier.padding(
                    start = 18.dp, end = 18.dp,
                    bottom = if (isRound) 64.dp else 44.dp
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (horizontal) Icons.Filled.KeyboardArrowRight
                    else Icons.Filled.KeyboardArrowUp,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = arrowAlpha),
                    modifier = Modifier
                        .size(38.dp)
                        .offset(x = floatX.dp, y = floatY.dp)
                )
                Text(
                    text = if (horizontal) "设置就在视频右边" else "上滑打开设置",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (horizontal) "从视频屏继续往左滑，第四屏就是设置"
                    else "从屏幕底部向上滑",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
