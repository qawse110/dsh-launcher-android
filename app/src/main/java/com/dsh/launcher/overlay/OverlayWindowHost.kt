package com.dsh.launcher.overlay

import android.content.Context
import android.view.View
import android.view.WindowManager

/**
 * WindowManager 的薄封装：只负责把窗口操作从编排器里收口。
 *
 * - 所有 add/update/remove 的框架异常集中处理，窗口已被系统回收时不会拖垮轮询；
 * - 不持有第二个 Context，不决定显示策略；位置、可见性、样式仍由 BridgeOverlayManager 管。
 */
internal class OverlayWindowHost(context: Context) {
    private val appContext = context.applicationContext
    private val manager: WindowManager? by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager }.getOrNull()
    }

    val available: Boolean get() = manager != null

    fun add(view: View, params: WindowManager.LayoutParams): Boolean {
        val wm = manager ?: return false
        return try {
            wm.addView(view, params)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun update(view: View, params: WindowManager.LayoutParams): Boolean {
        val wm = manager ?: return false
        if (!view.isAttachedToWindow) return false
        return try {
            wm.updateViewLayout(view, params)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun remove(view: View) {
        val wm = manager ?: return
        try {
            wm.removeView(view)
        } catch (_: RuntimeException) {
            // 已经不在窗口树中：拆除必须幂等，供 resetViews/release 重复调用。
        }
    }
}
