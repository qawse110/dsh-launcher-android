package com.dsh.launcher.overlay

import kotlin.math.roundToInt

/**
 * 悬浮窗定位、气泡摆放与抛掷速度的纯 Kotlin 规则。
 *
 * 这里不依赖 Android 的 View / WindowManager，便于 JVM 单测覆盖；像素单位由调用方统一。
 * 管理器的职责仍是把结果写进 WindowManager.LayoutParams 并负责窗口生命周期。
 */
data class OverlayPoint(val x: Int, val y: Int)

data class OverlaySize(val width: Int, val height: Int)

data class MotionSample(val x: Float, val y: Float, val t: Long)

data class BubblePlacement(val x: Int, val y: Int, val abovePet: Boolean)

object OverlayGeometry {

    /**
     * 按下后是否允许拖动/抛掷。pet 样式只有命中不透明轮廓才能拖；
     * pill 样式整条可拖。与触控回调共用，避免“点透明留白拖走桌宠”。
     */
    fun allowsDrag(style: String?, downOnPet: Boolean): Boolean =
        style != "pet" || downOnPet

    /** 把悬浮窗完整夹在屏幕内；窗口比屏幕还大时优先保留左上角，不产生反向坐标。 */
    fun clampToScreen(point: OverlayPoint, window: OverlaySize, screen: OverlaySize, margin: Int = 0): OverlayPoint {
        val safeMargin = margin.coerceAtLeast(0)
        val maxX = (screen.width - window.width - safeMargin).coerceAtLeast(safeMargin)
        val maxY = (screen.height - window.height - safeMargin).coerceAtLeast(safeMargin)
        return OverlayPoint(point.x.coerceIn(safeMargin, maxX), point.y.coerceIn(safeMargin, maxY))
    }

    /**
     * 旋转/分屏后把旧窗口位置映射到新内容区：按旧窗口可移动范围归一化，四角与贴边关系保持，
     * 再用新窗口尺寸与边距夹紧。旧尺寸无效时退化为当前点的常规夹紧，绝不负坐标或越界。
     */
    fun remapPosition(
        point: OverlayPoint,
        oldScreen: OverlaySize,
        oldWindow: OverlaySize,
        newScreen: OverlaySize,
        newWindow: OverlaySize,
        margin: Int = 0,
    ): OverlayPoint {
        val safe = margin.coerceAtLeast(0)
        val oldMaxX = oldScreen.width - oldWindow.width - safe
        val oldMaxY = oldScreen.height - oldWindow.height - safe
        val oldRangeX = (oldMaxX - safe).toFloat()
        val oldRangeY = (oldMaxY - safe).toFloat()
        val fx = if (oldScreen.width > 0 && oldRangeX > 0f) ((point.x - safe) / oldRangeX).coerceIn(0f, 1f) else 0f
        val fy = if (oldScreen.height > 0 && oldRangeY > 0f) ((point.y - safe) / oldRangeY).coerceIn(0f, 1f) else 0f
        val newMaxX = (newScreen.width - newWindow.width - safe).coerceAtLeast(safe)
        val newMaxY = (newScreen.height - newWindow.height - safe).coerceAtLeast(safe)
        val x = (safe + fx * (newMaxX - safe)).roundToInt()
        val y = (safe + fy * (newMaxY - safe)).roundToInt()
        return clampToScreen(OverlayPoint(x, y), newWindow, newScreen, safe)
    }

    /** 横向吸附到更近的一侧，保留（夹紧后的）纵向位置。距离相等时留在左侧。 */
    fun snapToEdge(point: OverlayPoint, window: OverlaySize, screen: OverlaySize, edgeMargin: Int = 0): OverlayPoint {
        val safeMargin = edgeMargin.coerceAtLeast(0)
        val clamped = clampToScreen(point, window, screen, safeMargin)
        val rightX = (screen.width - window.width - safeMargin).coerceAtLeast(safeMargin)
        val leftDistance = clamped.x - safeMargin
        val rightDistance = rightX - clamped.x
        return OverlayPoint(if (leftDistance <= rightDistance) safeMargin else rightX, clamped.y)
    }

    /**
     * 重置位置时使用的近默认坐标（沿用旧版视觉位置）：状态条左上偏下，桌宠右下。
     * 最终仍应由调用方 clampToScreen，以处理横屏、极小屏或极大桌宠。
     */
    fun defaultPosition(style: String, screen: OverlaySize, density: Float): OverlayPoint {
        val d = density.coerceAtLeast(0f)
        return if (style == "pet") {
            OverlayPoint(
                (screen.width - (150f * d).toInt()).coerceAtLeast(0),
                (screen.height - (420f * d).toInt()).coerceAtLeast(0),
            )
        } else {
            OverlayPoint((10f * d).toInt().coerceAtLeast(0), (150f * d).toInt().coerceAtLeast(0))
        }
    }

    /**
     * 桌宠气泡独立窗的落点：优先宠物上方；上方放不下则下方；两端都放不下时选空间更大的
     * 一端并夹在屏内。贴右半屏时气泡朝内（与宠物右边缘对齐），左半屏时与左边缘对齐。
     */
    fun placeBubble(
        anchor: OverlayPoint,
        pet: OverlaySize,
        bubble: OverlaySize,
        screen: OverlaySize,
        gap: Int,
        margin: Int,
    ): BubblePlacement {
        val towardRight = anchor.x + pet.width / 2 >= screen.width / 2
        val rawX = if (towardRight) anchor.x + pet.width - bubble.width else anchor.x
        val spaceAbove = anchor.y - gap
        val spaceBelow = screen.height - (anchor.y + pet.height) - gap
        val above: Boolean
        val rawY: Int
        when {
            bubble.height <= spaceAbove -> { above = true; rawY = anchor.y - bubble.height - gap }
            bubble.height <= spaceBelow -> { above = false; rawY = anchor.y + pet.height + gap }
            spaceAbove >= spaceBelow -> { above = true; rawY = margin }
            else -> { above = false; rawY = screen.height - bubble.height - margin }
        }
        val maxX = (screen.width - bubble.width).coerceAtLeast(0)
        val minY = margin.coerceAtLeast(0)
        val maxY = (screen.height - bubble.height - margin).coerceAtLeast(minY)
        return BubblePlacement(rawX.coerceIn(0, maxX), rawY.coerceIn(minY, maxY), above)
    }

    /**
     * 根据最近拖动采样估算松手瞬时速率（px/s）。样本太少、时间跨度不在 30~350ms 内或
     * 时间倒流都视为无效（0），避免轻点/停顿后误触发抛掷。
     */
    fun estimateThrowVelocity(samples: List<MotionSample>): Float {
        if (samples.size < 3) return 0f
        val first = samples.first()
        val last = samples.last()
        val dtMs = last.t - first.t
        if (dtMs <= 30L || dtMs >= 350L) return 0f
        val dt = dtMs / 1000f
        val vx = (last.x - first.x) / dt
        val vy = (last.y - first.y) / dt
        return kotlin.math.sqrt(vx * vx + vy * vy)
    }

    /**
     * 抛掷向量的分量限幅（与旧物理兼容：各自限制在 ±limit）。返回 null 表示样本无效，
     * 调用方仍可令桌宠在重力下自然下落。
     */
    fun throwVector(samples: List<MotionSample>, limit: Float): Pair<Float, Float>? {
        if (samples.size < 3) return null
        val first = samples.first()
        val last = samples.last()
        val dtMs = last.t - first.t
        if (dtMs <= 30L || dtMs >= 350L) return null
        val dt = dtMs / 1000f
        return ((last.x - first.x) / dt).coerceIn(-limit, limit) to
            ((last.y - first.y) / dt).coerceIn(-limit, limit)
    }
}
