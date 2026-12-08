package com.watchgallery.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 所有列表页顶部标题行的统一规格。
 *
 * 图集页、图集列表、文件夹列表、图片列表、视频列表共用同一套：
 *  - 标题栏高度 [ListTitleHeight]
 *  - 标题上方留白 [ListTitleGap]（都贴在页面最顶部第一行的位置）
 *  - 字号 titleSmall、颜色 onSurfaceVariant
 *
 * 这样在几个列表之间横向翻页时，标题不会一会儿高一会儿低。
 */
val ListTitleHeight: Dp = 36.dp

/** 标题栏上方的留白：所有列表一致。 */
val ListTitleGap: Dp = 20.dp

/**
 * 统一的列表标题栏。
 *
 * @param trailing 标题右侧的附加控件（新建按钮 / 全选胶囊等）。为空则只显示标题。
 * @param isRound 圆屏时附加控件与标题作为一个整体居中；方屏时标题居中、附加控件靠右。
 */
@Composable
fun ListTitleBar(
    text: String,
    modifier: Modifier = Modifier,
    isRound: Boolean = false,
    trailing: (@Composable () -> Unit)? = null
) {
    Box(
        modifier = modifier.fillMaxWidth().height(ListTitleHeight),
        contentAlignment = Alignment.Center
    ) {
        val titleText: @Composable () -> Unit = {
            Text(
                text,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (trailing == null) {
            titleText()
        } else if (isRound) {
            // 圆屏：标题与按钮一起居中，避免按钮贴到弧边被切掉
            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically
            ) {
                titleText()
                trailing()
            }
        } else {
            titleText()
            Box(modifier = Modifier.align(Alignment.CenterEnd)) { trailing() }
        }
    }
}
