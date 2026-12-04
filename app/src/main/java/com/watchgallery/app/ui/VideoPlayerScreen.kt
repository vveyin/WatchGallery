package com.watchgallery.app.ui

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.watchgallery.app.data.Photo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlin.math.abs

/**
 * 视频播放页 —— 全屏播放一个视频，播放控制全部收进底部抽屉。
 *
 * 抽屉直接复用 [ActionDrawer]（与大图查看器同一套：底部把手、毛玻璃背板、整屏透明玻璃面板、
 * 缩放操作列表、表冠滚动），因此外观和手感与看图抽屉完全一致：
 *  - 上滑拉抽屉的过程、以及抽屉展开期间，视频**强制暂停**；抽屉收起后按用户意愿恢复播放；
 *  - 抽屉里是 播放/暂停、±10 秒、可拖动进度条、"用系统播放器打开"兜底；
 *  - 左上角（圆屏顶部正中）返回键退出。
 *
 * 用系统自带的 [VideoView]（无需额外依赖），不再挂原生 MediaController —— 控制器全在抽屉里。
 */
@Composable
fun VideoPlayerScreen(
    video: Photo,
    isRound: Boolean,
    blurEnabled: Boolean,
    crownEvents: Flow<Float>,
    crownVolume: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val window = remember(view) { view.context.findHostActivity()?.window }

    var failed by remember { mutableStateOf(false) }
    var videoView by remember { mutableStateOf<VideoView?>(null) }
    var prepared by remember { mutableStateOf(false) }
    var wantPlay by remember { mutableStateOf(true) }
    var positionMs by remember { mutableIntStateOf(0) }
    var durationMs by remember { mutableIntStateOf(0) }

    val drawer = rememberDrawerState(false)
    // 抽屉露出（拖动中 / 展开）就暂停；derivedStateOf 保证只在跨阈值时重组，不跟每一帧
    val drawerEngaged by remember { derivedStateOf { drawer.progress.floatValue > 0.002f } }

    // ── 表冠调音量 ──
    val audioManager = remember {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val volumeMax = remember {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }
    var volume by remember {
        mutableIntStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
    // 胶囊提示：显示→淡出。volumeTick 只当计时器的 key —— 连续调音量时即使胶囊
    // 已经可见，也要靠它重新启动「再等 1.5 秒」的计时。
    var volumeVisible by remember { mutableStateOf(false) }
    var volumeTick by remember { mutableIntStateOf(0) }
    // 表冠增量累积器：一格表冠约 1f，攒够 GRID 才动一档，避免转太快音量乱跳
    var crownAcc by remember { mutableFloatStateOf(0f) }
    val crownVolumeRef = rememberUpdatedState(crownVolume)
    val volumeMaxRef = rememberUpdatedState(volumeMax)

    // 进页面抓一帧喂 VIEWER 通道（视频与大图同属全屏浮层）。VideoView 的 SurfaceView
    // 有可能抓不到画面，但底部把手按下时 ActionDrawer 会再抓一帧、收起后会刷新，交互不受影响。
    LaunchedEffect(Unit) {
        if (blurEnabled && window != null) {
            BlurBackdrop.setCovered(false, BlurBackdrop.Channel.VIEWER)
            delay(300)
            BlurBackdrop.capture(window, BlurBackdrop.Channel.VIEWER)
        }
    }
    DisposableEffect(Unit) {
        onDispose { BlurBackdrop.setCovered(false, BlurBackdrop.Channel.VIEWER) }
    }

    // 播放 / 暂停总闸：抽屉露出 → 强制暂停；否则按 wantPlay 决定。
    // videoView 与 prepared 也在 key 里：factory 赋引用、onPrepared 之后能重新触发。
    LaunchedEffect(drawerEngaged, wantPlay, failed, prepared, videoView) {
        val vv = videoView ?: return@LaunchedEffect
        if (!prepared || failed) return@LaunchedEffect
        if (drawerEngaged) {
            if (vv.isPlaying) vv.pause()
        } else if (wantPlay) {
            if (!vv.isPlaying) vv.start()
        } else if (vv.isPlaying) {
            vv.pause()
        }
    }

    // 进度刷新：播放中且抽屉没露出时每 200ms 读一次当前位置
    LaunchedEffect(drawerEngaged, failed) {
        if (drawerEngaged || failed) return@LaunchedEffect
        while (true) {
            videoView?.let { vv ->
                if (vv.isPlaying) {
                    positionMs = vv.currentPosition
                    val d = vv.duration
                    if (d > 0 && d != durationMs) durationMs = d
                }
            }
            delay(200)
        }
    }

    // 表冠调音量：开关开时独占表冠事件（抽屉列表此时让出表冠）。
    // 各表模式单格增量差 15 倍（华为 ~15f / OPPO ~1f / 按键 3f），所以按「攒够阈值调一档、
    // 触发后清零」处理：既不会一格跳好几档，也不会按一次没反应。正向 delta → 音量增
    // （与按键 VOLUME_UP = +3f 的方向一致）。
    LaunchedEffect(crownEvents, crownVolume) {
        if (!crownVolume) return@LaunchedEffect
        crownAcc = 0f
        crownEvents.collect { raw ->
            if (!crownVolumeRef.value || !raw.isFinite() || raw == 0f) return@collect
            crownAcc += raw
            if (abs(crownAcc) >= CROWN_VOLUME_GRID) {
                val step = if (crownAcc > 0f) 1 else -1
                crownAcc = 0f
                val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val next = (cur + step).coerceIn(0, volumeMaxRef.value)
                if (next != cur) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                    volume = next
                }
                volumeTick++
            }
        }
    }

    // 胶囊：每次音量变化重新点亮，然后 1.5 秒后淡出
    LaunchedEffect(volumeTick) {
        if (volumeTick == 0) return@LaunchedEffect
        volumeVisible = true
        delay(1500)
        volumeVisible = false
    }
    val volumeAlpha by animateFloatAsState(
        targetValue = if (volumeVisible) 1f else 0f,
        animationSpec = tween(180),
        label = "volume_tip_alpha"
    )

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!failed) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    VideoView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        // 不再挂系统 MediaController：控制器全部进抽屉
                        setOnErrorListener { _, _, _ ->
                            failed = true
                            true
                        }
                        setOnPreparedListener { mp ->
                            mp.isLooping = false
                            durationMs = mp.duration
                            prepared = true
                        }
                        setOnCompletionListener {
                            wantPlay = false
                            positionMs = durationMs
                        }
                        setVideoURI(video.uri)
                    }.also { videoView = it }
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

        // ── 抽屉：与大图查看器完全同一份实现（ui/ActionDrawer.kt）──
        ActionDrawer(
            state = drawer,
            title = video.displayName,
            blurEnabled = blurEnabled,
            channel = BlurBackdrop.Channel.VIEWER,
            crownEvents = crownEvents,
            // 抽屉收起时不滚那个看不见的列表；开了「表冠调音量」后表冠归音量独占，
            // 即便抽屉展开也不滚列表（调音量与滚列表不能同时响应同一串事件）。
            crownEnabled = { drawerEngaged && !crownVolumeRef.value }
        ) {
            item(key = "video_playback") {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "${formatMs(positionMs)} / ${formatMs(durationMs)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    VideoSeekBar(positionMs, durationMs) { ms ->
                        videoView?.seekTo(ms)
                        positionMs = ms
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            videoView?.let { vv ->
                                vv.seekTo((vv.currentPosition - 10_000).coerceAtLeast(0))
                            }
                        }) {
                            Icon(
                                Icons.Filled.Replay, "后退10秒",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = {
                                // 播完了再点播放 → 从头开始
                                if (!wantPlay && durationMs > 0 && positionMs >= durationMs) {
                                    videoView?.seekTo(0)
                                    positionMs = 0
                                }
                                wantPlay = !wantPlay
                                // 想播放就顺手收起抽屉，省得用户再滑一次
                                if (wantPlay) drawer.close()
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                if (wantPlay) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                if (wantPlay) "暂停" else "播放",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        IconButton(onClick = {
                            videoView?.let { vv ->
                                val target = (vv.currentPosition + 10_000).coerceAtMost(durationMs)
                                vv.seekTo(target)
                                positionMs = target
                            }
                        }) {
                            Icon(
                                Icons.Filled.FastForward, "前进10秒",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
            item(key = "video_system_player") {
                OutlinedButton(
                    onClick = { openWithSystemPlayer(context, video.uri) },
                    modifier = Modifier.width(160.dp)
                ) {
                    Text("用系统播放器打开", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // ── 音量胶囊提示：浮在最上层（抽屉之上），转表冠调音量时短暂显示 ──
        // 常驻组合、只改 alpha：显隐不进出组合，避免闪烁。alpha=0 时不吃任何手势。
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (isRound) 54.dp else 60.dp)
                .graphicsLayer { alpha = volumeAlpha }
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.72f),
                tonalElevation = 0.dp
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (volume == 0) Icons.Filled.VolumeDown else Icons.Filled.VolumeUp,
                        contentDescription = "音量",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    // 音量条：按档位填充
                    Canvas(Modifier.width(72.dp).height(6.dp)) {
                        val r = CornerRadius(size.height / 2f)
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.28f),
                            size = size,
                            cornerRadius = r
                        )
                        val frac = (volume.toFloat() / volumeMax).coerceIn(0f, 1f)
                        drawRoundRect(
                            color = Color.White,
                            size = Size(size.width * frac, size.height),
                            cornerRadius = r
                        )
                    }
                    Text(
                        "${volume * 100 / volumeMax}%",
                        color = Color.White,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

/** 可水平拖动的进度条：拖动即 seek；在抽屉的垂直列表里只消费水平手势 */
@Composable
private fun VideoSeekBar(
    positionMs: Int,
    durationMs: Int,
    onSeek: (Int) -> Unit
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (durationMs > 0) {
                            onSeek((offset.x / size.width * durationMs).toInt().coerceIn(0, durationMs))
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        if (durationMs > 0) {
                            onSeek(
                                (change.position.x / size.width * durationMs)
                                    .toInt().coerceIn(0, durationMs)
                            )
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxWidth().height(4.dp)) {
            val radius = CornerRadius(size.height / 2f)
            drawRoundRect(
                color = Color.White.copy(alpha = 0.3f),
                size = size,
                cornerRadius = radius
            )
            val frac = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
            drawRoundRect(
                color = Color.White,
                size = Size(size.width * frac, size.height),
                cornerRadius = radius
            )
        }
    }
}

/**
 * 表冠调音量：攒够多少增量才动一档。
 * 表冠一格约 1f（华为/三星 15 倍放大后单格偏大、OPPO 更小），取 3f 约等于「转两三格加一档」，
 * 音量共 15 档左右，不至于一转就顶到头。
 */
private const val CROWN_VOLUME_GRID = 3f

private fun formatMs(ms: Int): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

/** 用系统播放器打开视频（播放失败时的兜底） */
private fun openWithSystemPlayer(context: android.content.Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "video/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}
