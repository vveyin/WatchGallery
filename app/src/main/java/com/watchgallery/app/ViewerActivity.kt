package com.watchgallery.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import com.watchgallery.app.ui.PhotoViewerScreen
import com.watchgallery.app.ui.SubActivityTheme
import com.watchgallery.app.ui.rememberIsRound

/**
 * 大图查看器：从相册 / 最近删除点开照片时进入。
 *
 * 右划由系统 swipe-to-dismiss 结束本 Activity，回到下层（相册或最近删除）；
 * 删除 / 恢复成功后调用 finish() 达到同样回退效果。
 */
class ViewerActivity : BaseWearActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSubWindow()
        applyCrownPrefs()

        setContent {
            // 删除走系统确认弹窗，弹窗关掉后 ViewModel 发事件，本页结束回到下层
            LaunchedEffect(Unit) {
                viewModel.viewerDeleteDone.collect { finish() }
            }
            SubActivityTheme(viewModel) {
                val isRound = rememberIsRound(viewModel)
                val photo = viewModel.navPhoto
                val fromTrash = viewModel.navViewerFromTrash
                val baseList = viewModel.navViewerList ?: viewModel.viewerPhotos.value
                if (photo != null) {
                    // 定位锚点与 MainActivity 旧逻辑一致：uri 优先，id 兜底。
                    val anchored = baseList.firstOrNull { it.uri == photo.uri }
                        ?: baseList.firstOrNull { it.id == photo.id }
                    val target = anchored ?: photo
                    val viewerList = if (baseList.none { it.uri == target.uri || it.id == target.id })
                        listOf(target) + baseList else baseList
                    val idx = viewerList.indexOfFirst { it.uri == target.uri }
                        .takeIf { it >= 0 }
                        ?: viewerList.indexOfFirst { it.id == target.id }.coerceAtLeast(0)

                    PhotoViewerScreen(
                        viewModel = viewModel,
                        photos = viewerList,
                        initialIndex = idx,
                        isRound = isRound,
                        crownEvents = uiCrownEvents(),
                        showZoomButtons = viewModel.showZoomButtons.value,
                        origin = viewModel.viewerOrigin,
                        thumb = viewModel.viewerThumb,
                        blurEnabled = viewModel.blurBackdrop.value,
                        focusPhoto = target,
                        isTrash = fromTrash,
                        onBack = { finish() },
                        onEdit = { p ->
                            viewModel.navPhoto = p
                            Nav.editor(this@ViewerActivity)
                        },
                        onDelete = { p ->
                            if (fromTrash) viewModel.deleteTrashForever(listOf(p))
                            else viewModel.deleteOneFromViewer(p)
                        },
                        onRestore = { p ->
                            viewModel.restoreTrash(p)
                            finish()
                        }
                    )
                }
            }
        }
    }
}
