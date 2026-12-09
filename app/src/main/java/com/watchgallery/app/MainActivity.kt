package com.watchgallery.app

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.watchgallery.app.data.ScreenShape
import com.watchgallery.app.theme.WatchGalleryTheme
import com.watchgallery.app.util.CrashLogger
import com.watchgallery.app.util.UpdateChecker
import com.watchgallery.app.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow

/**
 * 主界面（相册 + 设置抽屉）。
 *
 * 多 Activity 结构：看图 / 编辑 / 视频 / 更新 / 最近删除 / 隐私各是独立 Activity，
 * 右划由 Wear OS 系统 swipe-to-dismiss 结束当前 Activity，自然露出下层页面。
 * MainActivity 是栈底，所有子页通过 [Nav] 启动，返回交给系统，不再自己维护导航栈。
 */
class MainActivity : BaseWearActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // 「防右划退出」只作用于栈底：关掉后主界面右划不退出（设置里切换后重建生效）。
        // 子 Activity 一律允许系统右划返回，这是多 Activity 返回的基础。
        val blockSwipeDismiss = getSharedPreferences("watch_gallery", Context.MODE_PRIVATE)
            .getBoolean("block_swipe_dismiss", true)
        setTheme(
            if (blockSwipeDismiss) R.style.Theme_WatchGallery_NoSwipeDismiss
            else R.style.Theme_WatchGallery
        )
        super.onCreate(savedInstanceState)
        val crashedLastTime = CrashLogger.hasPending(this)
        CrashLogger.log(this, "MainActivity.onCreate start (crashedLastTime=$crashedLastTime)")
        applyCrownPrefs()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        setContent {
            val themeMode by viewModel.themeMode.collectAsState()
            val deleteToast by viewModel.deleteToast.collectAsState()
            var showCrashReport by remember { mutableStateOf(crashedLastTime) }

            LaunchedEffect(deleteToast) {
                if (deleteToast != null) {
                    delay(1600)
                    viewModel.clearDeleteToast()
                }
            }

            WatchGalleryTheme(themeMode = themeMode) {
                val context = LocalContext.current
                val round = remember {
                    context.resources.configuration.screenLayout and
                            android.content.res.Configuration.SCREENLAYOUT_ROUND_MASK ==
                            android.content.res.Configuration.SCREENLAYOUT_ROUND_YES
                }
                if (showCrashReport) {
                    CrashReportScreen(
                        isRound = round,
                        crownEvents = viewModel.crownEvents,
                        onContinue = {
                            CrashLogger.log(context, "user dismissed crash report")
                            showCrashReport = false
                        }
                    )
                } else {
                    GalleryHome(
                        viewModel = viewModel,
                        crownEvents = uiCrownEvents(),
                        onCrownPrefsChanged = { applyCrownPrefs() },
                        onRebuild = { recreate() }
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryHome(
    viewModel: GalleryViewModel,
    crownEvents: kotlinx.coroutines.flow.Flow<Float>,
    onCrownPrefsChanged: () -> Unit,
    onRebuild: () -> Unit
) {
    val context = LocalContext.current
    val deleteToast by viewModel.deleteToast.collectAsState()
    val selectionMode by viewModel.selectionMode.collectAsState()
    val mixedMedia by viewModel.mixedMedia.collectAsState()
    val animateGifs by viewModel.animateGifs.collectAsState()
    val blurBackdrop by viewModel.blurBackdrop.collectAsState()
    val openCollectionId by viewModel.openCollection.collectAsState()

    val deviceRound = remember {
        context.resources.configuration.screenLayout and
                android.content.res.Configuration.SCREENLAYOUT_ROUND_MASK ==
                android.content.res.Configuration.SCREENLAYOUT_ROUND_YES
    }
    val screenShape by viewModel.screenShape.collectAsState()
    val isRound = when (screenShape) {
        ScreenShape.ROUND -> true
        ScreenShape.SQUARE -> false
        ScreenShape.AUTO -> deviceRound
    }
    val density = LocalDensity.current
    val collapsedY = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }

    // 设置抽屉：切「防右划退出」会 recreate()，用一次性标志恢复展开
    val settingsDrawer = rememberDrawerState(
        initiallyOpen = viewModel.reopenSettingsAfterRecreate.also {
            viewModel.reopenSettingsAfterRecreate = false
        }
    )
    val settingsCovered by remember {
        derivedStateOf { settingsDrawer.progress.floatValue > 0.02f }
    }
    var settingsOpen by remember { mutableStateOf(false) }
    var settingsAtRoot by remember { mutableStateOf(true) }
    var settingsBackTick by remember { mutableIntStateOf(0) }

    fun openSettings() {
        settingsOpen = true
        settingsDrawer.open()
    }

    fun closeSettings() {
        settingsOpen = false
        settingsAtRoot = true
        settingsDrawer.close()
    }

    // 系统返回：设置展开时收起抽屉 / 退回一级菜单；其余放行给系统（结束 Activity）。
    // 图集详情的返回由 GalleryScreen 内部的 BackHandler 处理，这里不抢。
    BackHandler(enabled = settingsOpen) {
        if (settingsAtRoot) closeSettings() else settingsBackTick++
    }

    // 底部索引条渐隐渐显：图集详情算「离开主页」，整条隐藏
    val navBarAlpha = remember { Animatable(1f) }
    val onGalleryHome = !settingsOpen && !selectionMode && openCollectionId == null
    LaunchedEffect(onGalleryHome) {
        navBarAlpha.animateTo(
            if (onGalleryHome) 1f else 0f,
            tween(durationMillis = if (onGalleryHome) 220 else 200, easing = FastOutSlowInEasing)
        )
    }

    // ── 冷启动自动检查更新（只在整个进程第一次进入时做一次）──
    LaunchedEffect(Unit) {
        if (LaunchUpdateCheck.ran) return@LaunchedEffect
        LaunchUpdateCheck.ran = true
        if (!UpdateChecker.isOnline(context)) return@LaunchedEffect
        delay(900)
        if (!UpdateChecker.isOnline(context)) return@LaunchedEffect
        val info = UpdateChecker.check(
            BuildConfig.GITEE_OWNER, BuildConfig.GITEE_REPO,
            BuildConfig.GITHUB_OWNER, BuildConfig.GITHUB_REPO
        ).getOrNull() ?: return@LaunchedEffect
        if (UpdateChecker.isNewer(
                UpdateChecker.versionNumber(info.versionName),
                UpdateChecker.versionNumber(BuildConfig.VERSION_NAME)
            )
        ) {
            viewModel.setPendingUpdate(info)
            Nav.update(context)
        }
    }

    CompositionLocalProvider(LocalCenterMagnify provides isRound) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // 相册层：常驻铺满。进子 Activity 时本 Activity 停在栈底，回来原样恢复。
        Box(Modifier.fillMaxSize()) {
            GalleryScreen(
                viewModel = viewModel,
                isRound = isRound,
                settingsOpen = settingsCovered,
                crownEvents = if (!settingsOpen) crownEvents else emptyFlow(),
                animateGifs = animateGifs,
                blurEnabled = blurBackdrop,
                onPhotoClick = { photo ->
                    if (settingsOpen) return@GalleryScreen
                    viewModel.navPhoto = photo
                    // 固化打开瞬间的列表快照，翻页全程稳定
                    viewModel.navViewerList = viewModel.viewerPhotos.value
                    viewModel.navViewerFromTrash = false
                    Nav.viewer(context)
                },
                onVideoClick = { video ->
                    if (settingsOpen) return@GalleryScreen
                    viewModel.navVideo = video
                    Nav.video(context)
                },
                onOpenSettings = { if (!settingsOpen) openSettings() },
                onCheckUpdate = { if (!settingsOpen) Nav.update(context) }
            )
        }

        // 设置抽屉：盖在相册之上
        SettingsDrawer(
            state = settingsDrawer,
            collapsedY = collapsedY,
            canDragDown = settingsAtRoot,
            enabled = !selectionMode && openCollectionId == null,
            blurEnabled = blurBackdrop,
            coverProgress = { 1f },
            pageCount = if (mixedMedia) 2 else 3,
            pageProgress = { viewModel.pageProgress.floatValue },
            handleAlpha = { if (openCollectionId != null) 0f else navBarAlpha.value },
            handleEnabled = !selectionMode && openCollectionId == null,
            onLongPressPrivacy = {
                if (!settingsOpen && !selectionMode) Nav.privacy(context)
            },
            onOpened = { settingsOpen = true },
            onClosed = { settingsOpen = false }
        ) {
            SettingsScreen(
                viewModel = viewModel,
                isRound = isRound,
                crownEvents = if (settingsOpen) crownEvents else emptyFlow(),
                onBack = {},
                onCrownPrefsChanged = onCrownPrefsChanged,
                onRebuildForSwipeDismiss = onRebuild,
                onSubPageChanged = { settingsAtRoot = it },
                onOpenTrash = { Nav.trash(context) },
                backTick = settingsBackTick
            )
        }

        InAppToast(
            message = deleteToast,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 42.dp)
        )
    }
    }
}

/** 进程级标记：本次进程是否已做过冷启动更新检测（进程重启才重置） */
private object LaunchUpdateCheck { var ran = false }
