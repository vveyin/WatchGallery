package com.watchgallery.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 应用内 toast —— 和 f-x 同一套观感：屏幕下方浮出一颗半透明黑药丸，白字居中，
 * 淡入 + 轻微上浮，1.5 秒后自己淡出。
 *
 * 为什么不用系统 Toast：手表屏幕是圆的，系统 Toast 固定贴着屏幕底部弹出，
 * 圆角那一刀会把文字切掉；自己画在安全区里才看得清。
 *
 * 传入 null 表示隐藏；退出动画期间保留最后一条文字，不会闪成空白。
 *
 * @param maxLines 最多显示几行。默认 2 给短提示用；路径之类的长文本传大一些，
 *        让它自己换行而不是被截断（配合 [maxWidthFraction] 限宽，保证一定显示得完）。
 */
@Composable
fun InAppToast(
    message: String?,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
    maxWidthFraction: Float = 0.82f
) {
    var shown by remember { mutableStateOf("") }
    LaunchedEffect(message) { if (message != null) shown = message }

    AnimatedVisibility(
        visible = message != null,
        modifier = modifier,
        enter = fadeIn(tween(140)) +
                slideInVertically(tween(200)) { it / 2 } +
                scaleIn(tween(200), initialScale = 0.92f),
        exit = fadeOut(tween(240)) +
                slideOutVertically(tween(200)) { it / 3 } +
                scaleOut(tween(200), targetScale = 0.94f)
    ) {
        // 限宽：不限的话长文本会按固有宽度铺开，在圆屏上直接溢出屏幕看不见。
        // 限宽后文字自然换行（softWrap + 足够多的 maxLines），保证内容完整显示。
        val maxWidth = with(LocalConfiguration.current) {
            (screenWidthDp * maxWidthFraction).dp
        }
        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
        Box(
            Modifier
                .widthIn(max = maxWidth)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                shown,
                color = Color.White,
                fontSize = 11.sp,
                maxLines = maxLines,
                softWrap = true,
                textAlign = TextAlign.Center,
                onTextLayout = { layout = it },
                modifier = Modifier.drawBehind {
                    // 整块画一颗圆角底：单行时是胶囊，多行时是圆角块。
                    // （不用逐行画胶囊 —— 相邻行的背景会叠在一起，反而糊成一片。）
                    val l = layout ?: return@drawBehind
                    val padH = 14.dp.toPx()
                    val padV = 6.dp.toPx()
                    // 单行：高度的一半做圆角，就是完整的药丸；多行：固定小圆角
                    val radius = if (l.lineCount <= 1) {
                        (l.getLineBottom(0) - l.getLineTop(0)).toFloat() / 2f + padV
                    } else {
                        14.dp.toPx()
                    }
                    val rect = androidx.compose.ui.geometry.Rect(
                        offset = androidx.compose.ui.geometry.Offset(-padH, -padV),
                        size = androidx.compose.ui.geometry.Size(
                            size.width + padH * 2,
                            size.height + padV * 2
                        )
                    )
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.86f),
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius)
                    )
                    // 淡白描边，和原来那颗药丸同款
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.14f),
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
                    )
                }
            )
        }
    }
}
