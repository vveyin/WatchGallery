package com.watchgallery.app

import android.os.Bundle
import androidx.activity.compose.setContent
import com.watchgallery.app.ui.PrivacyScreen
import com.watchgallery.app.ui.SubActivityTheme
import com.watchgallery.app.ui.rememberIsRound

/** 隐私空间：右划结束本 Activity 回到相册。 */
class PrivacyActivity : BaseWearActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSubWindow()
        applyCrownPrefs()

        setContent {
            SubActivityTheme(viewModel) {
                val isRound = rememberIsRound(viewModel)
                PrivacyScreen(
                    isRound = isRound,
                    onBack = { finish() }
                )
            }
        }
    }
}
