package com.dsh.launcher.overlay

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * 读取「物理」屏幕像素与密度。
 *
 * 必须用 real metrics：`resources.displayMetrics` 返回的是可用区域（扣掉状态栏与导航栏，
 * 1080×2280 上只有 1080×2058），拿它当物理高度会让参考机型也被判定为「偏矮」而缩一档，
 * 桌宠在每台机器上都偏小。
 */
object ScreenMetricsReader {

    /**
     * 悬浮窗几何统一使用的旋转感知物理屏幕尺寸。
     * 桌宠/气泡/状态条窗口启用 FLAG_LAYOUT_IN_SCREEN|FLAG_LAYOUT_NO_LIMITS 并允许短边切口，
     * 因此坐标可以到达左右/上下物理边缘；resources.displayMetrics 的 app 可用区会排除系统栏（横屏右栏 252px），
     * 只适合内容宽度限制，不再用于位置、拖动或夹紧。
     */
    fun readWindowSize(context: Context): OverlaySize {
        val real = read(context)
        return OverlaySize(real.widthPx, real.heightPx)
    }

    fun read(context: Context): ScreenMetrics {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        if (wm != null) {
            wm.defaultDisplay.getRealMetrics(dm)
        } else {
            dm.setTo(context.resources.displayMetrics)
        }
        if (dm.widthPixels <= 0 || dm.heightPixels <= 0 || dm.density <= 0f) {
            val fallback = context.resources.displayMetrics
            return ScreenMetrics(fallback.widthPixels, fallback.heightPixels, fallback.density)
        }
        return ScreenMetrics(dm.widthPixels, dm.heightPixels, dm.density)
    }
}
