package com.dsh.launcher.overlay

import kotlin.math.roundToInt

/**
 * 屏幕像素与密度快照。单位统一为像素，纯 Kotlin，便于 JVM 单测覆盖各种分辨率。
 */
data class ScreenMetrics(val widthPx: Int, val heightPx: Int, val density: Float) {
    val shortSidePx: Int get() = minOf(widthPx, heightPx).coerceAtLeast(1)
    val shortSideDp: Float get() = shortSidePx / density.coerceAtLeast(0.1f)
    val heightDp: Float get() = heightPx.coerceAtLeast(1) / density.coerceAtLeast(0.1f)
}

/**
 * 桌宠显示尺寸换算。
 *
 * 旧实现把桌宠高度写死成 dp（Codex 88/120/160，DSH-Go 身体 22/30/40），于是：
 * - 小屏高密度机（640×1136 @2x）桌宠占到屏宽三分之一；
 * - 平板/大屏低密度机（1600×2560 @2x）桌宠小得看不清；
 * - 横屏或分屏后高度只剩一半，桌宠却仍是竖屏尺寸，被裁掉或糊满。
 *
 * 这里按「短边 dp」与「长边 dp」双约束相对参考机（360dp 宽 / 760dp 高）等比缩放，
 * 再用屏幕高度占比封顶。长边不随旋转方向改变，因此同一设备的竖屏/横屏保持相同档位尺寸；
 * 只有分屏/小窗真的矮到无法容纳时才由高度占比上限收紧。三档大小始终严格有序。
 */
object PetDisplaySizing {

    /** 参考机型：短边 360dp、高 760dp（1080×2280 @3x）。 */
    const val REFERENCE_SHORT_DP = 360f
    const val REFERENCE_HEIGHT_DP = 760f

    /** 缩放上下限：极小屏不至于消失，平板不至于夸张。 */
    const val MIN_SCALE = 0.5f
    const val MAX_SCALE = 1.7f

    /** 桌宠高度最多占屏幕高度的比例：横屏/分屏时自动收紧。 */
    const val MAX_HEIGHT_FRACTION = 0.24f

    /** 桌宠可见身体高度的下限（dp）：极小屏/极端横屏时仍能看清。 */
    const val MIN_VISIBLE_DP = 28

    /** 三档「可见身体高度」（dp，参考机型上）。Codex 与 DSH-Go 共用同一基准。 */
    const val SMALL_VISIBLE_DP = 40
    const val MEDIUM_VISIBLE_DP = 56
    const val LARGE_VISIBLE_DP = 76

    /** 相对参考机型的等比缩放系数：宽、高两个方向取更紧的一侧。 */
    fun scale(screen: ScreenMetrics): Float {
        val byWidth = screen.shortSideDp / REFERENCE_SHORT_DP
        val longSideDp = maxOf(screen.widthPx, screen.heightPx).coerceAtLeast(1) / screen.density.coerceAtLeast(0.1f)
        val byLongSide = longSideDp / REFERENCE_HEIGHT_DP
        return minOf(byWidth, byLongSide).coerceIn(MIN_SCALE, MAX_SCALE)
    }

    /** 屏幕高度换算出的桌宠高度上限（dp）。 */
    fun maxHeightDp(screen: ScreenMetrics): Int =
        (screen.heightDp * MAX_HEIGHT_FRACTION).roundToInt().coerceAtLeast(1)

    /** 档位名 → 参考机可见身体高度（dp）。未知档位按中号。 */
    fun visibleHeightDpForSize(size: String): Int = when (size) {
        "small" -> SMALL_VISIBLE_DP
        "large" -> LARGE_VISIBLE_DP
        else -> MEDIUM_VISIBLE_DP
    }

    /**
     * 当前屏幕上的可见身体高度（dp）：屏幕等比缩放 → 屏高占比封顶 → 最小可见高度。
     * Codex 图集与 DSH-Go 原生桌宠共用本函数，保证同档位观感一致。
     */
    fun scaledVisibleHeightDp(size: String, screen: ScreenMetrics): Int =
        scaledVisibleHeightDp(visibleHeightDpForSize(size), screen)

    fun scaledVisibleHeightDp(baseDp: Int, screen: ScreenMetrics): Int {
        val cap = maxHeightDp(screen)
        val floor = minOf(MIN_VISIBLE_DP, cap)
        val adapted = (baseDp.coerceAtLeast(1) * scale(screen)).roundToInt()
        return adapted.coerceIn(floor, cap)
    }
}
