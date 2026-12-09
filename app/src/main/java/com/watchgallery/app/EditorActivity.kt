package com.watchgallery.app

import android.os.Bundle
import androidx.activity.compose.setContent
import com.watchgallery.app.ui.EditScreen
import com.watchgallery.app.ui.SubActivityTheme
import com.watchgallery.app.ui.rememberIsRound

/** 图片编辑器：调参数/涂鸦时禁用系统右划误触由主题 false 承担（见 Manifest），返回靠 onBack。 */
class EditorActivity : BaseWearActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSubWindow()
        applyCrownPrefs()

        setContent {
            SubActivityTheme(viewModel) {
                val isRound = rememberIsRound(viewModel)
                val photo = viewModel.navPhoto
                if (photo != null) {
                    EditScreen(
                        photo = photo,
                        viewModel = viewModel,
                        isRound = isRound,
                        blurEnabled = viewModel.blurBackdrop.value,
                        crownEvents = uiCrownEvents(),
                        showZoomButtons = viewModel.showZoomButtons.value,
                        onBack = { finish() }
                    )
                }
            }
        }
    }
}
