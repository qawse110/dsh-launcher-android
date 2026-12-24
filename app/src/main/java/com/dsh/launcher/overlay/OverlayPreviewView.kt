package com.dsh.launcher.overlay

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.dsh.launcher.pet.dshgo.DshGoInstalledPet
import com.dsh.launcher.pet.dshgo.DshGoPetView

/**
 * 设置页内的悬浮窗外观预览：复用真实的配色/文本规则和 Codex 精灵图，但不创建系统悬浮窗，
 * 不启动轮询、不申请权限、不触发 TTS。生命周期等同于普通设置页子 View，脱离窗口即停止动画。
 */
class OverlayPreviewView(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density

    init {
        background = OverlayStyle.roundedDrawable(0xFF080D18.toInt(), 22, density, dp(1), 0xFF1F304C.toInt())
        setPadding(dp(16), dp(14), dp(16), dp(14))
        minimumHeight = dp(112)
        contentDescription = "悬浮窗外观实时预览；示例内容随下方选项更新"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** 状态条预览：与真实悬浮窗共用 OverlayStyle 配色和 statusLabel。 */
    fun showPill(
        status: String,
        text: String,
        event: String?,
        showStatus: Boolean,
        showLastText: Boolean,
        fullMode: Boolean,
    ) {
        stopAndClear()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = OverlayStyle.roundedDrawable(
                OverlayStyle.statusBackground(status), 14, density, dp(1), OverlayStyle.statusBorder(status),
            )
            setPadding(dp(12), dp(9), dp(12), dp(9))
            elevation = dp(4).toFloat()
        }
        val dot = View(context).apply {
            background = OverlayStyle.circleDrawable(OverlayStyle.statusColor(status))
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(9), dp(9)).apply { rightMargin = dp(7) })
        val label = buildOverlayText(status, event, text, showStatus, showLastText, fullMode)
        val tv = TextView(context).apply {
            this.text = label.ifBlank { "　" }
            textSize = 12.5f
            setTextColor(0xFFF2F5FA.toInt())
            includeFontPadding = false
            maxWidth = (resources.displayMetrics.widthPixels * 0.68f).toInt()
            maxLines = if (fullMode) 3 else 1
            ellipsize = TextUtils.TruncateAt.END
            isSingleLine = !fullMode
        }
        row.addView(tv)
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        contentDescription = "状态条预览：" + label.ifBlank { statusLabel(status, event) }
    }

    /** 桌宠预览：真实精灵动画 + 可选状态气泡，使用与悬浮窗相同的 OverlayText.petBubble 文案。 */
    fun showPet(atlas: CodexPetAtlas?, petHeightDp: Int, bubbleText: String, showBubble: Boolean) {
        stopAndClear()
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        if (showBubble && bubbleText.isNotBlank()) {
            val bubble = TextView(context).apply {
                text = bubbleText
                textSize = 12f
                setTextColor(0xFFF2F5FA.toInt())
                includeFontPadding = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = minOf((resources.displayMetrics.widthPixels * 0.72f).toInt(), dp(250))
                setPadding(dp(11), dp(6), dp(11), dp(6))
                background = OverlayStyle.roundedDrawable(0xE0101722.toInt(), 12, density, dp(1), 0x556C8CFF.toInt())
            }
            column.addView(bubble, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5)
            })
        }
        if (atlas != null && atlas.cellH > 0) {
            val target = dp(petHeightDp.coerceIn(48, 260))
            val idle = atlas.idleBounds().let { if (it.isEmpty) atlas.fullCell() else it }
            val scale = target.toFloat() / idle.height.toFloat()
            val sprite = PetOverlayView(context, atlas, scale, idle)
            val bounds = sprite.currentVisualBounds()
            column.addView(sprite, LinearLayout.LayoutParams(bounds.width.coerceAtLeast(1), bounds.height.coerceAtLeast(1)))
            sprite.play(PetOverlayView.ROW_IDLE)
        } else {
            column.addView(TextView(context).apply {
                text = "桌宠图集暂不可用"
                textSize = 12.5f
                setTextColor(0xFFFF9A9A.toInt())
                setPadding(dp(8), dp(12), dp(8), dp(12))
            })
        }
        addView(column, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        contentDescription = "桌宠预览：" + if (showBubble) bubbleText.ifBlank { "仅桌宠本体" } else "已关闭状态气泡"
    }

    private fun stopAndClear() {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            stopPetAnimations(child)
        }
        removeAllViews()
    }

    private fun stopPetAnimations(view: View) {
        if (view is PetOverlayView) view.stop()
        if (view is DshGoPetView) view.stop()
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) stopPetAnimations(view.getChildAt(i))
        }
    }

    override fun onDetachedFromWindow() {
        // 只停动画不拆视图：窗口暂时脱离后仍可重新附着显示同一预览。下一次 render 才清空重建。
        for (i in 0 until childCount) stopPetAnimations(getChildAt(i))
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int): Int = (v * density).toInt().coerceAtLeast(if (v > 0) 1 else 0)

    /** DSH-Go 原生宠物预览：与悬浮窗共用 DshGoPetView 的帧时长/尺寸/命中渲染代码。 */
    fun showDshGoPet(
        installed: DshGoInstalledPet?,
        bodyDp: Int,
        bubbleText: String,
        showBubble: Boolean,
    ) {
        stopAndClear()
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        if (showBubble && bubbleText.isNotBlank()) {
            val bubble = TextView(context).apply {
                text = bubbleText
                textSize = 12f
                setTextColor(0xFFF2F5FA.toInt())
                includeFontPadding = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = minOf((resources.displayMetrics.widthPixels * 0.72f).toInt(), dp(250))
                setPadding(dp(11), dp(6), dp(11), dp(6))
                background = OverlayStyle.roundedDrawable(0xE0101722.toInt(), 12, density, dp(1), 0x556C8CFF.toInt())
            }
            column.addView(bubble, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5)
            })
        }
        if (installed != null) {
            val sprite = DshGoPetView(context, installed, bodyDp)
            column.addView(sprite, LinearLayout.LayoutParams(sprite.preferredWidth, sprite.preferredHeight))
            sprite.onForceIdle()
            contentDescription = "DSH-Go 桌宠预览：" + installed.displayName + if (showBubble) "，" + bubbleText.ifBlank { "已关闭状态气泡" } else "，已关闭状态气泡"
        } else {
            column.addView(TextView(context).apply {
                text = "桌宠资源暂不可用"
                textSize = 12.5f
                setTextColor(0xFFFF9A9A.toInt())
                setPadding(dp(8), dp(12), dp(8), dp(12))
            })
            contentDescription = "桌宠预览不可用"
        }
        addView(column, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }
}
