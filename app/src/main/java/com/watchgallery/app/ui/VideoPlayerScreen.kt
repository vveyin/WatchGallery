package com.watchgallery.app.ui

import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.watchgallery.app.data.Photo

/**
 * 视频播放页 —— 全屏播放一个视频。
 *
 * 用系统自带的 [VideoView]（无需额外依赖），配 [MediaController] 提供播放/暂停、
 * 拖动进度；左上角返回键退出。播放失败时提示，并可点提示用系统播放器打开兜底。
 */
@Composable
fun VideoPlayerScreen(
    video: Photo,
    isRound: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (!failed) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    VideoView(ctx).apply videoView@ {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        val controller = MediaController(ctx).apply { setAnchorView(this@videoView) }
                        setMediaController(controller)
                        setOnErrorListener { _, _, _ ->
                            failed = true
                            true
                        }
                        setOnPreparedListener { mp ->
                            mp.isLooping = false
                            controller.show(4000)
                            start()
                        }
                        setVideoURI(video.uri)
                    }
                }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { openWithSystemPlayer(context, video.uri) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "无法播放这个视频\n点此用系统播放器打开",
                    color = Color.White,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
            }
        }

        // 返回键：圆屏放顶部正中（避开弧边），方屏放左上
        val backModifier = if (isRound) {
            Modifier.align(Alignment.TopCenter).padding(top = 20.dp)
        } else {
            Modifier.align(Alignment.TopStart).padding(12.dp)
        }
        Box(modifier = backModifier) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable { onBack() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/** 用系统播放器打开视频（播放失败时的兜底） */
private fun openWithSystemPlayer(context: android.content.Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "video/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}
