package com.watchgallery.app

import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import com.watchgallery.app.data.CrownMode
import com.watchgallery.app.data.CrownPrefs
import com.watchgallery.app.ui.GalleryViewModel
import com.watchgallery.app.util.CrashLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter

/**
 * 所有页面 Activity 的基类：集中表冠 / 按键采集。
 *
 * 多 Activity 结构下每一屏都是独立 Activity，但表冠事件要投递到同一个
 * [GalleryViewModel]（Application 级单例）。把采集逻辑放在基类，各屏只需
 * setContent 自己的 Composable，无需重复写 dispatchGenericMotionEvent。
 */
abstract class BaseWearActivity : ComponentActivity() {

    /** 全应用共享的 ViewModel */
    protected val viewModel: GalleryViewModel
        get() = (application as WatchGalleryApp).viewModel

    private var crownMode: CrownMode = CrownMode.OPPO
    private var crownSpeed: Float = 1f

    /**
     * 本 Activity 是否在前台。多 Activity 栈里底层 stop 的 Activity 其 Composable
     * 仍留在组合中、仍在 collect 共享的 crownEvents —— 若不过滤，转表冠时上下两层
     * 列表会一起滚。这里让每个 Activity 只在前台时才转发表冠事件给自己的页面。
     */
    private val foreground = MutableStateFlow(false)

    /** 供页面 collect 的表冠流：仅本 Activity 处于前台时放行。 */
    protected fun uiCrownEvents(): Flow<Float> = viewModel.crownEvents.filter { foreground.value }

    /** 视频页用的方向已校准表冠流，同样只在前台放行。 */
    protected fun uiRotaryEvents(): Flow<Float> = viewModel.rotaryEvents.filter { foreground.value }

    override fun onResume() {
        super.onResume()
        foreground.value = true
        applyCrownPrefs()
    }

    override fun onPause() {
        foreground.value = false
        super.onPause()
    }

    protected fun applyCrownPrefs() {
        val (mode, speed) = CrownPrefs.load(this)
        crownMode = mode
        crownSpeed = speed
    }

    /**
     * 用 dispatchGenericMotionEvent 比 onGenericMotionEvent 更早拦截。
     * OPPO 走普通滚轮轴；华为/三星走 ACTION_SCROLL + 编码器来源。
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        try {
            val amount = scrollAmount(event)
            reportDebug(event, amount)
            if (amount != 0f) {
                viewModel.pushCrown(amount)
                return true
            }
        } catch (_: Exception) {
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun reportDebug(event: MotionEvent, amount: Float) {
        val axes = SCROLL_AXES.toList().mapNotNull { axis: Int ->
            val v = event.getAxisValue(axis)
            if (v != 0f && v.isFinite()) "ax$axis=$v" else null
        }
        if (axes.isNotEmpty()) {
            viewModel.reportCrownDebug(
                "action=${event.action} src=0x${event.source.toString(16)} ${axes.joinToString(" ")} → ${"%.2f".format(amount)}"
            )
        }
    }

    private fun scrollAmount(event: MotionEvent): Float {
        val raw = when (crownMode) {
            CrownMode.OPPO -> oppoRaw(event)
            CrownMode.HUAWEI_SAMSUNG -> huaweiSamsungRaw(event)
        }
        if (raw == 0f) return 0f
        val scaled = raw * crownSpeed
        return if (scaled.isFinite()) scaled else 0f
    }

    private fun oppoRaw(event: MotionEvent): Float {
        for (axis in SCROLL_AXES) {
            val v = event.getAxisValue(axis)
            if (v != 0f && v.isFinite()) return v
        }
        return 0f
    }

    private fun huaweiSamsungRaw(event: MotionEvent): Float {
        if (event.action != MotionEvent.ACTION_SCROLL) return 0f
        if (!event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) return 0f
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val scroll = event.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (scroll != 0f) scroll else event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        } else {
            event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        }
        if (v == 0f || !v.isFinite()) return 0f
        return v * ROTARY_RAW_SCALE
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                viewModel.reportCrownDebug("key=$keyCode（音量键 +）")
                viewModel.pushVolumeKey(1)
                viewModel.pushCrownFromKey(3f * crownSpeed)
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                viewModel.reportCrownDebug("key=$keyCode（音量键 -）")
                viewModel.pushVolumeKey(-1)
                viewModel.pushCrownFromKey(-3f * crownSpeed)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_PAGE_UP -> {
                viewModel.reportCrownDebug("key=$keyCode（表冠映射为按键）")
                viewModel.pushCrownFromKey(3f * crownSpeed)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                viewModel.reportCrownDebug("key=$keyCode（表冠映射为按键）")
                viewModel.pushCrownFromKey(-3f * crownSpeed)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    protected companion object {
        const val ROTARY_RAW_SCALE = 15f

        val SCROLL_AXES: IntArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intArrayOf(
                MotionEvent.AXIS_SCROLL,
                MotionEvent.AXIS_VSCROLL,
                MotionEvent.AXIS_HSCROLL,
                MotionEvent.AXIS_WHEEL
            )
        } else {
            intArrayOf(
                MotionEvent.AXIS_VSCROLL,
                MotionEvent.AXIS_HSCROLL,
                MotionEvent.AXIS_WHEEL
            )
        }
    }
}
