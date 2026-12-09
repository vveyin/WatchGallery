package com.watchgallery.app

import android.os.Bundle
import androidx.activity.compose.setContent
import com.watchgallery.app.ui.SubActivityTheme
import com.watchgallery.app.ui.TrashScreen
import com.watchgallery.app.ui.rememberIsRound

/**
 * 最近删除：从设置抽屉进入。右划结束本 Activity 回到相册（设置抽屉状态保留在
 * 共享 ViewModel，不会因 Activity 切换丢失）。
 */
class TrashActivity : BaseWearActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSubWindow()
        applyCrownPrefs()
        viewModel.refreshTrash()

        setContent {
            SubActivityTheme(viewModel) {
                val isRound = rememberIsRound(viewModel)
                TrashScreen(
                    viewModel = viewModel,
                    isRound = isRound,
                    crownEvents = uiCrownEvents(),
                    animateGifs = viewModel.animateGifs.value,
                    onBack = { finish() },
                    onOpenPhoto = { photo, all ->
                        viewModel.navPhoto = photo
                        viewModel.navViewerList = all
                        viewModel.navViewerFromTrash = true
                        Nav.viewer(this@TrashActivity)
                    },
                    onOpenVideo = { video ->
                        viewModel.navVideo = video
                        Nav.video(this@TrashActivity)
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 从看图/播放器返回时刷新列表（删除/恢复可能改变了回收站）
        viewModel.refreshTrash()
    }
}
