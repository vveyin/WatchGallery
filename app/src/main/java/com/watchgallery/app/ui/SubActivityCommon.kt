package com.watchgallery.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.watchgallery.app.data.ScreenShape
import com.watchgallery.app.theme.WatchGalleryTheme

/**
 * 子 Activity 共用的「当前是否按圆屏渲染」。
 * 与 MainActivity 的判定完全一致：先看设置里有没有强制圆/方屏，否则跟设备走。
 */
@Composable
fun rememberIsRound(viewModel: GalleryViewModel): Boolean {
    val context = LocalContext.current
    val deviceRound = remember {
        context.resources.configuration.screenLayout and
                android.content.res.Configuration.SCREENLAYOUT_ROUND_MASK ==
                android.content.res.Configuration.SCREENLAYOUT_ROUND_YES
    }
    val screenShape by viewModel.screenShape.collectAsState()
    return when (screenShape) {
        ScreenShape.ROUND -> true
        ScreenShape.SQUARE -> false
        ScreenShape.AUTO -> deviceRound
    }
}

/** 子 Activity 统一套主题：跟随共享 ViewModel 的 themeMode */
@Composable
fun SubActivityTheme(viewModel: GalleryViewModel, content: @Composable () -> Unit) {
    val themeMode by viewModel.themeMode.collectAsState()
    WatchGalleryTheme(themeMode = themeMode, content = content)
}
