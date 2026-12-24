package com.dsh.launcher.overlay

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 桌宠当前动画的可见轮廓（相对某一格/整张画布的像素矩形）。
 *
 * 只用于交互与窗口收紧，不改变精灵本身的比例。right/bottom 为开区间。
 */
data class VisualBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val centerX: Float get() = (left + right) / 2f

    /** 平移坐标，用于把格内 BBox 映射到整张精灵表。 */
    fun offset(dx: Int, dy: Int): VisualBounds =
        VisualBounds(left + dx, top + dy, right + dx, bottom + dy)

    /** 按像素比例映射到另一套坐标（通常用于缩放绘制）。 */
    fun scale(factor: Float): VisualBounds {
        if (isEmpty || factor <= 0f) return VisualBounds(0, 0, 0, 0)
        val l = floor(left * factor).toInt()
        val t = floor(top * factor).toInt()
        val r = ceil(right * factor).toInt().coerceAtLeast(l + 1)
        val b = ceil(bottom * factor).toInt().coerceAtLeast(t + 1)
        return VisualBounds(l, t, r, b)
    }

    /** 以另一坐标系的原尺寸表示（用于裁剪后的 view 坐标）。 */
    fun relativeTo(origin: VisualBounds): VisualBounds =
        VisualBounds(left - origin.left, top - origin.top, right - origin.left, bottom - origin.top)

    companion object {
        fun union(a: VisualBounds?, b: VisualBounds?): VisualBounds? = when {
            a == null || a.isEmpty -> b?.takeUnless { it.isEmpty }
            b == null || b.isEmpty -> a
            else -> VisualBounds(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
        }
    }
}

/** 扫描 Bitmap 的不透明轮廓；忽略抗锯齿/阴影尾部（alpha <= threshold）。 */
object AlphaBoundsScanner {
    const val DEFAULT_THRESHOLD = 16

    fun scan(
        bitmap: Bitmap,
        left: Int = 0,
        top: Int = 0,
        width: Int = bitmap.width,
        height: Int = bitmap.height,
        threshold: Int = DEFAULT_THRESHOLD,
    ): VisualBounds? {
        if (bitmap.isRecycled || width <= 0 || height <= 0) return null
        val l = left.coerceIn(0, bitmap.width)
        val t = top.coerceIn(0, bitmap.height)
        val r = (left + width).coerceIn(l, bitmap.width)
        val b = (top + height).coerceIn(t, bitmap.height)
        if (r <= l || b <= t) return null
        val w = r - l
        val pixels = IntArray(w * (b - t))
        try {
            // 一次性取整块像素：高分辨率图集逐行 JNI 调用会明显拖慢首次建窗。
            bitmap.getPixels(pixels, 0, w, l, t, w, b - t)
        } catch (_: Throwable) {
            return null
        }
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        for (y in 0 until (b - t)) {
            val rowBase = y * w
            for (x in 0 until w) {
                if (((pixels[rowBase + x] ushr 24) and 0xFF) <= threshold) continue
                val px = l + x
                val py = t + y
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
            }
        }
        if (maxX < minX || maxY < minY) return null
        return VisualBounds(minX, minY, maxX + 1, maxY + 1)
    }

    /** 扫描同一行动画的若干帧，并把结果归一到「格内」坐标后合并。 */
    fun scanCells(
        bitmap: Bitmap,
        cellW: Int,
        cellH: Int,
        row: Int,
        columns: Int,
        threshold: Int = DEFAULT_THRESHOLD,
    ): VisualBounds? {
        if (cellW <= 0 || cellH <= 0 || row < 0) return null
        val top = row * cellH
        if (top >= bitmap.height) return null
        var union: VisualBounds? = null
        for (col in 0 until columns.coerceAtLeast(1)) {
            val left = col * cellW
            if (left >= bitmap.width) break
            val b = scan(bitmap, left, top, cellW, cellH, threshold)
            // scan() 返回的是整表坐标，先减去本帧左上角，才能在格内坐标里逐帧求并集。
            union = VisualBounds.union(union, b?.offset(-left, -top))
        }
        return union
    }

    /** 像素是否可见（命中测试用，不做全图扫描）。 */
    fun isOpaque(bitmap: Bitmap, x: Int, y: Int, threshold: Int = DEFAULT_THRESHOLD): Boolean {
        if (bitmap.isRecycled || x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) return false
        return try {
            ((bitmap.getPixel(x, y) ushr 24) and 0xFF) > threshold
        } catch (_: Throwable) {
            false
        }
    }

    fun scaledHeightPx(bounds: VisualBounds, targetDp: Int, density: Float): Pair<Float, Int> {
        val targetPx = targetDp.coerceAtLeast(1) * density.coerceAtLeast(0.1f)
        if (bounds.isEmpty) return 1f to targetPx.roundToInt().coerceAtLeast(1)
        val scale = targetPx / bounds.height.toFloat()
        return scale to (bounds.height * scale).roundToInt().coerceAtLeast(1)
    }
}
