package com.watchgallery.app

import android.os.Bundle
import androidx.activity.compose.setContent
import com.watchgallery.app.ui.SubActivityTheme
import com.watchgallery.app.ui.VideoPlayerScreen
import com.watchgallery.app.ui.rememberIsRound

/** 视频播放器：右划结束本 Activity 回到底层（相册或最近删除）。 */
class VideoActivity : BaseWearActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSubWindow()
        applyCrownPrefs()

        setContent {
            SubActivityTheme(viewModel) {
                val isRound = rememberIsRound(viewModel)
                val video = viewModel.navVideo
                if (video != null) {
                    VideoPlayerScreen(
                        video = video,
                        isRound = isRound,
                        blurEnabled = viewModel.blurBackdrop.value,
                        crownEvents = uiCrownEvents(),
                        rotaryEvents = uiRotaryEvents(),
                        volumeKeys = viewModel.volumeKeys,
                        crownVolume = viewModel.crownVolume.value,
                        onBack = { finish() }
                    )
                }
            }
        }
    }
}
