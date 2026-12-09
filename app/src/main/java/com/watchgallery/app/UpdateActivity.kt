package com.watchgallery.app

import android.os.Bundle
import androidx.activity.compose.setContent
import com.watchgallery.app.ui.SubActivityTheme
import com.watchgallery.app.ui.UpdateScreen
import com.watchgallery.app.ui.rememberIsRound

/** 检查更新页：右划结束本 Activity 回到相册。 */
class UpdateActivity : BaseWearActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSubWindow()
        applyCrownPrefs()

        setContent {
            SubActivityTheme(viewModel) {
                val isRound = rememberIsRound(viewModel)
                UpdateScreen(
                    viewModel = viewModel,
                    isRound = isRound,
                    crownEvents = uiCrownEvents(),
                    onBack = { finish() }
                )
            }
        }
    }
}
