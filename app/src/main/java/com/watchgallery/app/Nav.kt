package com.watchgallery.app

import android.content.Context
import android.content.Intent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat

/**
 * 多 Activity 导航：每屏一个 Activity，右划由 Wear OS 系统 swipe-to-dismiss
 * 结束当前 Activity，自然露出下层页面（下层 Activity 仍在返回栈里）。
 *
 * 所有 Activity 都用 《同一签名 + 同一任务栈》：startActivity 默认压栈，
 * finish 回退，符合 Wear OS 原生返回体验。
 */
object Nav {
    fun viewer(context: Context) = start(context, ViewerActivity::class.java)
    fun video(context: Context) = start(context, VideoActivity::class.java)
    fun editor(context: Context) = start(context, EditorActivity::class.java)
    fun update(context: Context) = start(context, UpdateActivity::class.java)
    fun trash(context: Context) = start(context, TrashActivity::class.java)
    fun privacy(context: Context) = start(context, PrivacyActivity::class.java)

    private fun start(context: Context, cls: Class<*>) {
        context.startActivity(Intent(context, cls))
    }
}

/** 子 Activity 通用窗口配置：全屏、常亮、允许系统右划结束（返回下层）。 */
fun ComponentActivity.configureSubWindow() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}
