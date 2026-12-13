package com.watchgallery.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * 右划返回的共享进度：0 = 顶层铺满，widthPx = 顶层完全划走。
 *
 * **跟手阶段同步写**（[follow]），不经过协程 —— 手指走多少，这一屏就走多少。
 * 以前这里用 `Animatable.snapTo` 包在 `scope.launch` 里：每帧起一个协程，
 * 页面总比手指慢半拍；更糟的是松手后还有几帧残留的 snapTo 会执行，
 * 把已经开始甩出的 spring 动画拽回半路 —— 观感就是「顺着划也会莫名回弹一下」。
 *
 * 松手之后交给 [Animatable]：先把它的值对齐到手指离开的位置，再按 spring / tween 跑，
 * 保证从当前位置连续起飞，不会跳。
 */
class SwipeProgress(initial: Float = 0f) {
    /** 跟手位置（同步写）。 */
    private val drag = mutableFloatStateOf(initial)

    /** 松手后由动画驱动的值。 */
    private val anim = Animatable(initial)

    /** 松手瞬间记下手指离开的位置：对齐动画值之前先显示它，避免跳一帧。 */
    private var handoff by mutableStateOf<Float?>(null)

    private var dragging by mutableStateOf(false)

    /** 当前应该绘制的位置。 */
    val value: Float
        get() = when {
            dragging -> drag.floatValue
            handoff != null -> handoff!!
            else -> anim.value
        }

    /** 手势跟手：同步写，当帧就生效。 */
    fun follow(px: Float) {
        dragging = true
        handoff = null
        drag.floatValue = px
    }

    /** 松手：把控制权交回动画（真正对齐发生在下一次 [animateTo] / [snapTo] 里）。 */
    fun release() {
        if (dragging) {
            handoff = drag.floatValue
            dragging = false
        }
    }

    suspend fun snapTo(v: Float) {
        handoff = null
        dragging = false
        anim.snapTo(v)
    }

    suspend fun animateTo(
        target: Float,
        animationSpec: androidx.compose.animation.core.AnimationSpec<Float>,
        initialVelocity: Float = 0f
    ) {
        // 从手指离开的位置起跑：先把动画值对齐，再开始跑
        handoff?.let {
            handoff = null
            anim.snapTo(it)
        }
        dragging = false
        anim.animateTo(target, animationSpec, initialVelocity)
    }
}

// ───────────────────────── 动画参数（照 0o0next 那套弹性手感）─────────────────────────
//
// 和以前最大的不同：位移不再「手指走多少页面走多少」，而是一条饱和曲线 ——
// 起手 1:1 跟手（有重量），越往后越沉，拖满一屏也只让出 32% 屏宽；
// 松手够远/够快就**带着手指速度**用弹簧甩出去（几乎立刻走完，不是慢慢挪）；
// 不够远就弹回原位，阻尼 0.5 会冲过 0 一点点再归位 —— 就是那口「回弹」。

/** 跟手时最多让出多少屏宽（饱和曲线的终点）。 */
internal const val MAX_DRAG = 0.32f

/**
 * 页面转场缓动：起步就把速度拉满，最后一段慢慢贴住。
 * 线性 tween 会像「匀速平移的 PPT」，这条更像真机转场。
 */
internal val PAGE_EASE = CubicBezierEasing(0.22f, 0.90f, 0.20f, 1f)

/** 被揭开的下层：小一号 + 往左偏一点，露出来时归位。 */
internal const val UNDER_SCALE = 0.86f
internal const val UNDER_SHIFT_X = 0.10f

/** 跟手阶段下层归位的比例：剩下那一截留给松手之后上层退出去的那一程。 */
private const val UNDER_FOLLOW_END = 0.60f

/** 手指位移比例 → 页面进度（光滑饱和曲线，没有台阶）。 */
internal fun followProgress(raw: Float): Float {
    val t = raw.coerceAtLeast(0f)
    val a = 1f / MAX_DRAG          // MAX_DRAG · a = 1 → 起手 1:1
    return MAX_DRAG * a * t / (1f + (a - 1f) * t)
}

/** 上层进度 → 下层归位量：先三次缓出到 0.60，再二次缓出补完剩下四成。 */
internal fun underEaseOf(p: Float): Float {
    if (p <= MAX_DRAG) {
        val d = (p / MAX_DRAG).coerceIn(0f, 1f)
        val u = 1f - d
        return UNDER_FOLLOW_END * (1f - u * u * u)
    }
    val u = ((p - MAX_DRAG) / (1f - MAX_DRAG)).coerceIn(0f, 1f)
    return UNDER_FOLLOW_END + (1f - UNDER_FOLLOW_END) * (1f - (1f - u) * (1f - u))
}

/**
 * 归位量 → 缩放。过 1 之后涨得比位移快一点，避免左缘闪出黑缝。
 */
internal fun underScaleOf(e: Float): Float =
    if (e <= 1f) UNDER_SCALE + (1f - UNDER_SCALE) * e else 1f + 0.24f * (e - 1f)

/** 上层淡出量（0 = 不透明，1 = 全透明）：前四分之一几乎不淡，之后快速淡完。 */
internal fun frontFadeOf(p: Float): Float {
    val d = (p / MAX_DRAG).coerceIn(0f, 1f)
    val half = 0.5f * d * d * (3f - 2f * d)
    if (p <= MAX_DRAG) return half
    val u = ((p - MAX_DRAG) / (1f - MAX_DRAG)).coerceIn(0f, 1f)
    val tail = 1f - (1f - u) * (1f - u)
    return 0.5f + 0.5f * tail
}

/** 下层显现量：走一半行程就全实了，露出来的缝里必须是清楚的一屏。 */
internal fun underRevealOf(p: Float): Float {
    val t = (p / (MAX_DRAG * 0.55f)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * 上层**背板**（页面底色 / 毛玻璃）淡出的量。
 *
 * 跟手这一程只退到一半（拖到底背板还剩 50% 不透明）：全退掉会把圆屏边上直接
 * 露成桌面，看着像页面被撕开；退一半刚好既能透过玻璃看清下层，又还留着那层
 * 「浮在上面」的质感。真正甩出去的那一程（p 从 MAX_DRAG 到 1）再把剩下的一半补完。
 *
 * 与 [frontFadeOf] 的区别只在尾段：内容用二次收尾（贴住），背板用线性收尾
 * —— 背板是整屏一大片，线性看着更均匀，不会在末尾突然「啪」一下没了。
 */
internal fun glassFadeOf(p: Float): Float {
    val d = (p / MAX_DRAG).coerceIn(0f, 1f)
    val half = 0.5f * d * d * (3f - 2f * d)
    if (p <= MAX_DRAG) return half
    val u = ((p - MAX_DRAG) / (1f - MAX_DRAG)).coerceIn(0f, 1f)
    return 0.5f + 0.5f * u
}

/**
 * 松手之后，下层那屏自己跑的那一段收尾。
 *
 * 只做「长尾减速」：起步把剩下的路程吃掉，然后一路减速把速度磨到 0，
 * 落到终点是**停住**而不是撞住。甩得多快都一样 —— 不再有冲过终点再回踩那两下。
 *
 * 这段只看得见下层：上层在 p=1 时已经整屏移出屏幕、透明度也是 0。
 */
class UnderMotion {
    /** true = 这一段由自己驱动，不再看上层进度。 */
    var own by mutableStateOf(false)
        private set

    /** 下层归位量：0 = 小一号偏左，1 = 贴齐。 */
    var eased by mutableFloatStateOf(0f)
        private set

    private var job: Job? = null

    /** 接管收尾：从 [from] 减速贴到 1，320ms。 */
    fun release(scope: CoroutineScope, from: Float): Job {
        job?.cancel()
        own = true
        eased = from
        val j = scope.launch {
            // 兜一道超时：不管动画因为什么没走完，都把它收到 1。
            withTimeoutOrNull(900) {
                androidx.compose.animation.core.animate(
                    from, 1f,
                    animationSpec = tween(320, easing = PAGE_EASE)
                ) { v, _ -> eased = v }
            }
            eased = 1f
        }
        job = j
        return j
    }

    fun reset() {
        job?.cancel()
        job = null
        own = false
        eased = 0f
    }
}

/** 反悔弹回时允许往左冲过的上限（屏宽比例），别把右边露成黑边。 */
private const val CANCEL_OVER_BACK = 0.06f

/**
 * 交互式返回容器（iOS 风格 + 弹性收尾）：
 *
 * 底层始终渲染「返回后的界面」[backContent]，顶层是当前界面 [content]。
 * 手指从屏幕左边缘按下并向右划动时：
 *  - 顶层走饱和曲线跟手右移并逐渐淡出（拖到底也只让出 32% 屏宽）；
 *  - 底层从 0.86 倍、左偏 10% 的状态平滑放大归位，露出返回目标；
 * 松手若位移过阈值（或划得够快），带着手指速度把顶层用弹簧甩出屏幕，动画结束后再触发
 * [onBack]；否则用一条会轻微过冲的弹簧弹回原位 —— 就是「弹回来」而不是「滑回来」。
 *
 * 只接管「从左边缘开始的水平右划」：一旦判定为垂直滚动或反向滑动就立即放手，
 * 不干扰列表滚动与表冠事件。
 *
 * @param offsetX 可选的外部水平进度状态（0=顶层铺满，widthPx=顶层完全划走）。
 *  传入时，外部（例如常驻的相册/回收站底层）可读取它做同款跟手缩放/透明。
 * @param animateEnter 进这一屏时播一遍「从右侧推入」。
 * @param onEnterStart 入场动画真正开始（进度已摆到屏幕右缘外）时回调。
 */
@Composable
fun SwipeBackContainer(
    onBack: () -> Unit,
    backContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
    offsetX: SwipeProgress? = null,
    animateEnter: Boolean = false,
    onEnterStart: () -> Unit = {},
    /**
     * 下层收尾的共享状态：外部的常驻底层（相册 / 回收站）要跟着它做「弹一下」，
     * 就把它传进来；不传则容器内部自己建一个（文件夹详情、图集详情用）。
     */
    underMotion: UnderMotion? = null,
    /**
     * 这一屏的「背板」：页面底色 / 毛玻璃。**与 [content] 分开画**，这一点是
     * 0o0next 手感的关键 —— 背板钉在屏幕上只做透明度渐变，跟着手指走的是 [content]
     * 里的界面元素。以前底色和内容画在同一层，右划时是一整块不透明色板平移出去，
     * 下层被「盖着挪开」而不是「透出来」，看着就很硬。
     *
     * 传 null 时不存在背板层（大图页 / 视频页这种自带黑底的页面），行为与以前一致。
     */
    backdrop: (@Composable () -> Unit)? = null
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val internalOffset = remember { SwipeProgress(0f) }
    val ox = offsetX ?: internalOffset
    val edgePx = with(density) { 26.dp.toPx() }
    val slopPx = with(density) { 8.dp.toPx() }
    val thresholdPx = with(density) { 72.dp.toPx() }
    // 轻扫：划得够快也算数，不用非得拖满 72dp
    val flickPx = with(density) { 760.dp.toPx() }
    // 反悔：往回带一下、速度过线就算「明确取消」，立刻硬弹回去
    val cancelFlickPx = with(density) { 160.dp.toPx() }

    // 松手 → 甩走 / 弹回 的这段 Job：没跑完之前不接新手势，
    // 否则进度还在 1，新手势一上来就把它拉回 0，看着像页面被拽回来一下。
    val releaseJob = remember { mutableStateOf<Job?>(null) }
    val fallbackMotion = remember { UnderMotion() }
    val um = underMotion ?: fallbackMotion

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)

        // 入场：先把顶层摆到屏幕右缘外，再滑回 0，底层同步从 0.86 放大回正。
        var entered by remember { mutableStateOf(!animateEnter) }
        val enterStartS = rememberUpdatedState(onEnterStart)
        LaunchedEffect(widthPx, animateEnter) {
            if (!animateEnter || entered) return@LaunchedEffect
            ox.snapTo(widthPx)
            enterStartS.value()
            entered = true
            ox.animateTo(0f, tween(380, easing = PAGE_EASE))
        }

        // ── 底层：返回后的界面，跟着进度从「小一号 + 左偏」放大归位 ──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 入场还没定位时按「顶层完全在右缘外」算，和紧接着的第一帧连续
                    val progress = if (entered) (ox.value / widthPx).coerceIn(0f, 1f) else 1f
                    // 松手之后由 UnderMotion 接管（长尾减速或弹两下），跟手时看上层进度
                    val eased = if (um.own) um.eased else underEaseOf(progress)
                    val s = underScaleOf(eased)
                    scaleX = s
                    scaleY = s
                    translationX = -widthPx * UNDER_SHIFT_X * (1f - eased)
                    // 纯 reveal：起手是 0（本来就被上层盖着），露出来那一小段里迅速变实。
                    // 以前这里从 0.65 起步，等于下层一直是「半透明挂在那儿」，
                    // 右划时看到的不是「浮现」而是「本来就亮着的一层被挪开」。
                    alpha = underRevealOf(progress)
                }
        ) {
            backContent()
        }

        // ── 背板：钉在屏幕上，只做透明度渐变（不位移）──
        if (backdrop != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val progress = if (entered) (ox.value / widthPx).coerceIn(0f, 1f) else 1f
                        alpha = 1f - glassFadeOf(progress)
                    }
            ) {
                backdrop()
            }
        }

        // ── 顶层：当前界面，跟手右移 + 淡出 ──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 反悔弹回时进度会短暂冲过 0（弹簧），夹一下别让右边露黑边
                    translationX = ox.value.coerceAtLeast(-widthPx * CANCEL_OVER_BACK)
                    val progress = (ox.value / widthPx).coerceIn(0f, 1f)
                    alpha = (1f - frontFadeOf(progress)) * if (entered) 1f else 0f
                }
                .pointerInput(onBack) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (releaseJob.value?.isActive == true) return@awaitEachGesture
                        if (down.position.x > edgePx) return@awaitEachGesture
                        // 按下时先不 consume：左缘压着的按钮/照片要能正常响应，
                        // 等判定成右划之后才逐帧消费，点击自然被取消。
                        val tracker = VelocityTracker()
                        var dx = 0f
                        var dy = 0f
                        var decided = false
                        var abandoned = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.all { !it.pressed }) break
                            val change = event.changes.first()
                            dx += change.position.x - change.previousPosition.x
                            dy += change.position.y - change.previousPosition.y
                            if (!decided && !abandoned) {
                                if (abs(dx) > slopPx || abs(dy) > slopPx) {
                                    if (dx > 0f && abs(dx) > abs(dy) * 1.2f) decided = true
                                    else abandoned = true
                                }
                            }
                            if (decided) {
                                change.consume()
                                // 只拿横向位置喂速度：纵向抖动不进速度
                                tracker.addPosition(change.uptimeMillis, Offset(dx, 0f))
                                // 同步写：当帧就跟上手指，不经协程（否则慢半拍 + 松手后残留）
                                ox.follow(followProgress(dx / widthPx) * widthPx)
                            } else if (abandoned) {
                                break // 垂直 / 反向：交还列表
                            }
                        }
                        if (!decided) return@awaitEachGesture
                        val vx = runCatching { tracker.calculateVelocity().x }.getOrDefault(0f)
                        val vProg = (vx / widthPx).coerceIn(-8f, 8f)
                        val commit = dx > thresholdPx || (dx > slopPx * 2f && vx > flickPx)
                        // 手指抬起：控制权从「同步跟手」交回「动画」，从这一格起跑
                        ox.release()
                        if (commit) {
                            // 甩出去：弹簧 + 松手初速（封顶），轻推一下只剩百来毫秒。
                            // 松手那一刻先把下层接过去自己收尾：只有一条长尾减速，
                            // 不再「冲过终点再回踩」—— 上层在 p=1 时已整屏移出，这段只看得到下层。
                            val fromP = (ox.value / widthPx).coerceIn(0f, 1f)
                            val tail = um.release(scope, underEaseOf(fromP))
                            releaseJob.value = scope.launch {
                                ox.animateTo(
                                    widthPx,
                                    animationSpec = spring(dampingRatio = 1f, stiffness = 2000f),
                                    // ⚠️ 这里必须是 px/秒：vProg 是「屏宽/秒」，
                                    // 以前直接把它（+2.2）当 px/秒喂进去，等于 0 初速，
                                    // 弹簧只能从静止起步 —— 看着就是「慢慢挪出去」，没有甩的劲。
                                    initialVelocity = (vProg.coerceIn(0f, 6f) + 2.2f) * widthPx
                                )
                                // 下层还在弹：等它收住再出栈，否则新顶层一上位就立刻摆正，那两下白弹。
                                // UnderMotion 内部自带 900ms 兜底，这里 join 一定等得到。
                                tail.join()
                                onBack()
                            }
                        } else {
                            // 反悔 / 没划够：临界阻尼（不过冲）减速回去，不弹。
                            // 左划速度过线 = 明确取消，走更硬的弹簧，一百多毫秒就归位。
                            val snapBack = vx <= -cancelFlickPx
                            // 反悔：下层不用收尾，跟着进度退回去就是它该有的样子
                            um.reset()
                            releaseJob.value = scope.launch {
                                try {
                                    ox.animateTo(
                                        0f,
                                        animationSpec = spring(
                                            dampingRatio = 1f,
                                            stiffness = if (snapBack) 1100f else 420f
                                        ),
                                        // px/秒：反悔时把往回的速度带上，甩得越快回得越快
                                        initialVelocity = vProg.coerceAtMost(0f) * widthPx
                                    )
                                } finally {
                                    // 无论如何都要落回 0：停在负数上，下一屏会一直偏一点。
                                    ox.snapTo(0f)
                                }
                            }
                        }
                    }
                }
        ) {
            content()
        }
    }
}

/**
 * 右划返回手势：单独挂在「常驻的顶层页面」（如回收站）上，写共享的 [offsetX]，
 * 超阈值滑出后回调 [onBack]。曲线与 [SwipeBackContainer] 完全一致。
 */
@Composable
fun Modifier.swipeBackGesture(
    offsetX: SwipeProgress,
    onBack: () -> Unit,
    enabled: Boolean = true,
    /**
     * 下层收尾的共享状态：设置二级页这类「下层是常驻的一级菜单」的容器传进来，
     * 松手之后由它接着把下层弹完，跟大图页完全一套手感。不传就只有跟手那一段。
     */
    underMotion: UnderMotion? = null
): Modifier {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val edgePx = with(density) { 26.dp.toPx() }
    val slopPx = with(density) { 8.dp.toPx() }
    val thresholdPx = with(density) { 72.dp.toPx() }
    val flickPx = with(density) { 760.dp.toPx() }
    val cancelFlickPx = with(density) { 160.dp.toPx() }
    val widthPx = with(density) {
        LocalConfiguration.current.screenWidthDp.dp.toPx()
    }.coerceAtLeast(1f)
    val releaseJob = remember { mutableStateOf<Job?>(null) }
    if (!enabled) return this
    return this.pointerInput(enabled, onBack) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (releaseJob.value?.isActive == true) return@awaitEachGesture
            if (down.position.x > edgePx) return@awaitEachGesture
            val tracker = VelocityTracker()
            var dx = 0f
            var dy = 0f
            var decided = false
            var abandoned = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.all { !it.pressed }) break
                val change = event.changes.first()
                dx += change.position.x - change.previousPosition.x
                dy += change.position.y - change.previousPosition.y
                if (!decided && !abandoned) {
                    if (abs(dx) > slopPx || abs(dy) > slopPx) {
                        if (dx > 0f && abs(dx) > abs(dy) * 1.2f) decided = true
                        else abandoned = true
                    }
                }
                if (decided) {
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, Offset(dx, 0f))
                    // 同步写：当帧就跟上手指
                    offsetX.follow(followProgress(dx / widthPx) * widthPx)
                } else if (abandoned) {
                    break
                }
            }
            if (!decided) return@awaitEachGesture
            val vx = runCatching { tracker.calculateVelocity().x }.getOrDefault(0f)
            val vProg = (vx / widthPx).coerceIn(-8f, 8f)
            // 手指抬起：控制权从「同步跟手」交回「动画」
            offsetX.release()
            val commit = dx > thresholdPx || (dx > slopPx * 2f && vx > flickPx)
            if (commit) {
                // 松手那一刻把下层接过去自己收尾：甩得越快弹得越明显，慢拖到底只做长尾减速。
                // 上层在 p=1 时已整屏移出，这段只看得见下层 —— 与 SwipeBackContainer 同一套。
                val um = underMotion
                val tail: Job? = if (um != null) {
                    val fromP = (offsetX.value / widthPx).coerceIn(0f, 1f)
                    um.release(scope, underEaseOf(fromP))
                } else null
                releaseJob.value = scope.launch {
                    offsetX.animateTo(
                        widthPx,
                        animationSpec = spring(dampingRatio = 1f, stiffness = 2000f),
                        // px/秒（vProg 是屏宽/秒）：不换算就等于没有初速
                        initialVelocity = (vProg.coerceIn(0f, 6f) + 2.2f) * widthPx
                    )
                    // 下层还在弹：等它收住再切页，否则新一页一上位就立刻摆正，那两下白弹
                    tail?.join()
                    onBack()
                }
            } else {
                val snapBack = vx <= -cancelFlickPx
                // 反悔：下层不用收尾，跟着进度退回去就是它该有的样子
                underMotion?.reset()
                releaseJob.value = scope.launch {
                    try {
                        offsetX.animateTo(
                            0f,
                            animationSpec = spring(
                                dampingRatio = 1f,
                                stiffness = if (snapBack) 1100f else 420f
                            ),
                            initialVelocity = vProg.coerceAtMost(0f) * widthPx
                        )
                    } finally {
                        offsetX.snapTo(0f)
                    }
                }
            }
        }
    }
}
