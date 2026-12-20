package com.dsh.launcher.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * Modern UI helpers used by all programmatically-built screens.
 * Keeps colors, radii, and component styling consistent across the app.
 */
object Ui {

    /** Palette — Material 3 dark color roles */
    var BG = 0xFF0F1116.toInt()
    var SURFACE = 0xFF151922.toInt()
    var SURFACE_ALT = 0xFF141824.toInt()
    var SURFACE_INPUT = 0xFF1E2430.toInt()
    var OUTLINE = 0xFF2C3547.toInt()
    var BRAND = 0xFF6C8CFF.toInt()
    var BRAND_DEEP = 0xFF4D6BFE.toInt()
    var TEXT_PRIMARY = 0xFFE4E8F2.toInt()
    var TEXT_SECONDARY = 0xFFAAB4C6.toInt()
    var TEXT_MUTED = 0xFF7A8496.toInt()
    var SUCCESS = 0xFF7FD086.toInt()
    var WARNING = 0xFFE0B45A.toInt()
    var DANGER = 0xFFFF6B6B.toInt()

    // Material 3 surface container roles
    var SURFACE_CONTAINER_LOWEST = 0xFF0F1116.toInt()
    var SURFACE_CONTAINER_LOW = 0xFF171C27.toInt()
    var SURFACE_CONTAINER = 0xFF1A2029.toInt()
    var SURFACE_CONTAINER_HIGH = 0xFF202733.toInt()
    var SURFACE_CONTAINER_HIGHEST = 0xFF262E3C.toInt()
    var PRIMARY_CONTAINER = 0xFF23316B.toInt()
    var ON_PRIMARY_CONTAINER = 0xFFDDE4FF.toInt()
    var SECONDARY_CONTAINER = 0xFF2A3552.toInt()
    var ON_SECONDARY_CONTAINER = 0xFFDDE4FF.toInt()

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /**
     * 读取当前 Activity 主题中的 Material You 动态色（Android 12+）。
     * 调用前应已通过 DynamicColors.applyToActivityIfAvailable(activity) 应用动态主题。
     * 在低版本或读取失败时保持内置深色配色。
     */
    fun applyDynamicColors(context: Context) {
        if (Build.VERSION.SDK_INT < 31) return
        try {
            val primary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorPrimary, BRAND)
            val primaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorPrimaryContainer, PRIMARY_CONTAINER)
            val onPrimaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer, ON_PRIMARY_CONTAINER)
            val secondary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondary, BRAND)
            val secondaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondaryContainer, SECONDARY_CONTAINER)
            val onSecondaryContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSecondaryContainer, ON_SECONDARY_CONTAINER)
            val surface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, SURFACE)
            val onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, TEXT_PRIMARY)
            val onSurfaceVariant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, TEXT_SECONDARY)
            val surfaceVariant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceVariant, SURFACE_INPUT)
            val outline = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, OUTLINE)
            val surfaceContainerLowest = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerLowest, SURFACE_CONTAINER_LOWEST)
            val surfaceContainerLow = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow, SURFACE_CONTAINER_LOW)
            val surfaceContainer = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainer, SURFACE_CONTAINER)
            val surfaceContainerHigh = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, SURFACE_CONTAINER_HIGH)
            val surfaceContainerHighest = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHighest, SURFACE_CONTAINER_HIGHEST)

            BG = surfaceContainerLowest
            SURFACE = surface
            SURFACE_ALT = surfaceVariant
            SURFACE_INPUT = surfaceVariant
            OUTLINE = outline
            BRAND = primary
            BRAND_DEEP = primary
            TEXT_PRIMARY = onSurface
            TEXT_SECONDARY = onSurfaceVariant
            TEXT_MUTED = withAlpha(onSurfaceVariant, 0x99)
            SURFACE_CONTAINER_LOWEST = surfaceContainerLowest
            SURFACE_CONTAINER_LOW = surfaceContainerLow
            SURFACE_CONTAINER = surfaceContainer
            SURFACE_CONTAINER_HIGH = surfaceContainerHigh
            SURFACE_CONTAINER_HIGHEST = surfaceContainerHighest
            PRIMARY_CONTAINER = primaryContainer
            ON_PRIMARY_CONTAINER = onPrimaryContainer
            SECONDARY_CONTAINER = secondaryContainer
            ON_SECONDARY_CONTAINER = onSecondaryContainer
        } catch (_: Throwable) {
            // 主题资源缺失/低版本时保留默认配色
        }
    }

    /** Alpha-combine a solid color with a given alpha (0..255). */
    fun withAlpha(color: Int, alpha: Int): Int =
        (alpha shl 24) or (color and 0x00FFFFFF)

    fun rounded(
        context: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeWidthDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radiusDp).toFloat()
        if (strokeColor != null) {
            setStroke(dp(context, strokeWidthDp), strokeColor)
        }
    }

    /** Small colored status dot used in headers/cards. */
    fun dot(context: Context, sizeDp: Int, color: Int): View = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        val size = dp(context, sizeDp)
        layoutParams = LinearLayout.LayoutParams(size, size)
    }

    /** Small rounded status pill for compact labels. */
    fun pill(context: Context, text: String, color: Int): TextView = TextView(context).apply {
        this.text = text
        textSize = 11f
        setTextColor(color)
        background = rounded(context, withAlpha(color, 0x1A), 8, color, 1)
        setPadding(dp(context, 8), dp(context, 3), dp(context, 8), dp(context, 3))
    }

    /** Material 3 card with configurable elevation and surface container role. */
    fun card(
        context: Context,
        radiusDp: Int = 16,
        background: Int = SURFACE_CONTAINER_LOW,
        stroke: Int? = null,
        elevationDp: Float = 0f
    ): MaterialCardView = MaterialCardView(context).apply {
        radius = dp(context, radiusDp).toFloat()
        setCardBackgroundColor(background)
        cardElevation = elevationDp * context.resources.displayMetrics.density
        strokeWidth = if (stroke != null) dp(context, 1) else 0
        strokeColor = stroke ?: Color.TRANSPARENT
        useCompatPadding = false
        setContentPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
    }

    /**
     * Material 3 buttons:
     * filled -> primary filled button;
     * otherwise -> tonal button using primary/secondary container.
     *
     * 长文案可读性：允许换行（最多 3 行、居中），不再硬截成一行省略号——
     * 旧实现 maxLines=1 + END 省略在窄按钮（等宽分栏选项行等）里把文案截到
     * 完全不可读。字号保持 14sp 全局一致。
     */
    fun button(
        context: Context,
        text: String,
        onClick: () -> Unit,
        filled: Boolean = true,
        compact: Boolean = true,
        color: Int = BRAND_DEEP,
        textColor: Int = Color.WHITE
    ): MaterialButton = MaterialButton(context).apply {
        this.text = text
        this.isAllCaps = false
        minWidth = 0 // 去掉 MaterialButton 默认 88dp 最小宽：compact 按钮贴合内容，窄栏（如终端顶栏）不再溢出
        textSize = 14f
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END // 超过 3 行才兜底省略
        gravity = android.view.Gravity.CENTER
        setHorizontallyScrolling(false) // 允许在按钮宽度内换行，而不是单行横向排开
        insetTop = if (compact) 0 else dp(context, 6)
        insetBottom = if (compact) 0 else dp(context, 6)
        cornerRadius = dp(context, 12)
        if (filled) {
            backgroundTintList = ColorStateList.valueOf(color)
            setTextColor(textColor)
        } else {
            // MD3 tonal button: container color + on-container text, no border
            val container = if (color == BRAND_DEEP || color == BRAND) PRIMARY_CONTAINER else withAlpha(color, 0x1A)
            val onContainer = if (color == BRAND_DEEP || color == BRAND) ON_PRIMARY_CONTAINER else color
            backgroundTintList = ColorStateList.valueOf(container)
            setTextColor(onContainer)
            strokeWidth = 0
        }
        setOnClickListener { onClick() }
    }

    /** A small uppercase-style section label used to group cards on a screen. */
    fun sectionLabel(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TEXT_SECONDARY)
            setPadding(dp(context, 2), dp(context, 4), dp(context, 2), dp(context, 2))
            letterSpacing = 0.06f
        }

    /**
     * 单选选项组（Material Choice Chip，流式布局）：替代等宽挤压的多按钮行——
     * 选项多、文案长时按钮会被压得过窄不可读；Chip 宽度贴合内容，一行放不下
     * 自动换到下一行。选中态由控件自身管理，无需整页刷新。
     */
    fun <T> optionChips(
        context: Context,
        options: List<Pair<String, T>>,
        selected: T?,
        onSelect: (T) -> Unit
    ): ChipGroup = ChipGroup(context).apply {
        isSingleSelection = true
        setSelectionRequired(true) // 该版本无 isSelectionRequired getter，只能用 setter
        chipSpacingHorizontal = dp(context, 8)
        chipSpacingVertical = dp(context, 2)
        val idToValue = LinkedHashMap<Int, T>()
        options.forEach { (label, value) ->
            val chip = Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = value == selected
                id = View.generateViewId()
            }
            idToValue[chip.id] = value
            addView(chip)
        }
        // 填充完成后再挂监听：避免构建期 isChecked=true 触发回调
        setOnCheckedStateChangeListener { _, checkedIds ->
            checkedIds.firstOrNull()?.let { id -> idToValue[id]?.let(onSelect) }
        }
    }

    /**
     * 流式动作行（ChipGroup 作 FlowLayout 使用）：子控件按内容自然宽度排布，
     * 一行放不下自动换行——适合数量少、长短不一的动作。
     */
    fun flowRow(context: Context): ChipGroup = ChipGroup(context).apply {
        chipSpacingHorizontal = dp(context, 8)
        chipSpacingVertical = dp(context, 4)
    }

    /**
     * 等宽按钮网格：[columns] 列等分、行内等高对齐、末行补空位保持网格整齐。
     * 兼顾两点：按钮不因等分被挤压（配合 Ui.button 的换行能力，长文案完整可读），
     * 同时行列严格对齐、视觉整齐。
     */
    fun buttonGrid(
        context: Context,
        buttons: List<View>,
        columns: Int = 2,
        rowSpacingDp: Int = 8,
        colSpacingDp: Int = 8
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        buttons.chunked(columns).forEachIndexed { r, rowButtons ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowButtons.forEachIndexed { c, b ->
                row.addView(b, LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f
                ).apply {
                    if (c < rowButtons.lastIndex) rightMargin = dp(context, colSpacingDp)
                })
            }
            // 末行空位补齐，保持网格对齐
            repeat(columns - rowButtons.size) {
                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }
            addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { if (r > 0) topMargin = dp(context, rowSpacingDp) })
        }
    }
    // ---------------- 启动器主界面组件（v4.15） ----------------

    /** 一个小型品牌徽记；只作视觉装饰，不向读屏重复播报。 */
    fun brandMark(context: Context, label: String = "D"): TextView = TextView(context).apply {
        text = label
        textSize = 21f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(BRAND, 0xFF8B6DFF.toInt())).apply {
            cornerRadius = dp(context, 13).toFloat()
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    data class ActionTile(val view: MaterialCardView, val subtitle: TextView)

    /**
     * 次级工具磁贴：低饱和表面 + 单色图标徽章，只有主行动才用实心品牌按钮。
     * 卡片整体是一个可访问节点，说明文字也纳入朗读；父网格让行内卡片等高。
     */
    fun actionTile(
        context: Context,
        iconRes: Int,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): ActionTile {
        val card = MaterialCardView(context).apply {
            radius = dp(context, 18).toFloat()
            setCardBackgroundColor(SURFACE_CONTAINER)
            strokeColor = withAlpha(OUTLINE, 0xCC)
            strokeWidth = dp(context, 1)
            cardElevation = 0f
            useCompatPadding = false
            rippleColor = ColorStateList.valueOf(withAlpha(BRAND, 0x33))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 10), dp(context, 12), dp(context, 8), dp(context, 12))
            // 读屏把整张磁贴读成一句，不逐个念装饰图标。
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val badge = FrameLayout(context).apply {
            background = rounded(context, withAlpha(BRAND, 0x1F), 12, withAlpha(BRAND, 0x36))
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(BRAND)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        badge.addView(icon, FrameLayout.LayoutParams(dp(context, 20), dp(context, 20), Gravity.CENTER))
        row.addView(badge, LinearLayout.LayoutParams(dp(context, 36), dp(context, 36)).apply {
            rightMargin = dp(context, 9)
        })
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TEXT_PRIMARY)
            maxLines = 2
        })
        val sub = TextView(context).apply {
            text = subtitle
            textSize = 11.5f
            setTextColor(TEXT_SECONDARY)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(context, 3), 0, 0)
        }
        texts.addView(sub, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        card.contentDescription = title + "，" + subtitle
        return ActionTile(card, sub)
    }

    /**
     * 运行环境芯片：带色调的轻量胶囊，48dp 可点高度；颜色之外始终有状态文字。
     * onClick 为空表示纯展示（例如尚未到可处理时机的只读项）。
     */
    fun statusChip(context: Context, label: String, color: Int, onClick: (() -> Unit)? = null): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            minWidth = 0
            minHeight = dp(context, 48)
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(color)
            backgroundTintList = ColorStateList.valueOf(withAlpha(color, 0x1C))
            strokeColor = ColorStateList.valueOf(withAlpha(color, 0x55))
            strokeWidth = dp(context, 1)
            cornerRadius = dp(context, 24)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(context, 11), 0, dp(context, 11), 0)
            isClickable = onClick != null
            isFocusable = onClick != null
            if (onClick != null) setOnClickListener { onClick() }
            contentDescription = label
        }
    // ---------------- 子页面共享组件（v4.17） ----------------

    /** 统一的 48dp 图标按钮：返回、刷新、更多、复制等。 */
    fun iconButton(
        context: Context,
        iconRes: Int,
        description: String,
        onClick: () -> Unit,
        tint: Int = TEXT_SECONDARY,
        tonal: Boolean = true
    ): AppCompatImageButton = AppCompatImageButton(context).apply {
        setImageResource(iconRes)
        setColorFilter(tint)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
        background = if (tonal) rounded(context, SURFACE_CONTAINER, 14, withAlpha(OUTLINE, 0x99))
        else rounded(context, Color.TRANSPARENT, 12)
        contentDescription = description
        minimumWidth = dp(context, 48)
        minimumHeight = dp(context, 48)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    /** 紧凑的状态徽标：淡色底 + 描边 + 明确文字，用于卡片右上角/标题行。 */
    fun badge(context: Context, label: String, color: Int): TextView = TextView(context).apply {
        text = label
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        gravity = Gravity.CENTER
        setTextColor(color)
        setPadding(dp(context, 9), dp(context, 6), dp(context, 9), dp(context, 6))
        background = rounded(context, withAlpha(color, 0x1F), 11, withAlpha(color, 0x55))
        contentDescription = label
    }

    /** 统一子页面页头：左侧返回图标、标题/副标题，可选尾部动作。 */
    fun subpageHeader(
        context: Context,
        title: String,
        subtitle: String? = null,
        onBack: (() -> Unit)? = null,
        trailing: View? = null
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (onBack != null) {
            addView(iconButton(context, R.drawable.ic_ux_back, "返回", onBack), LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)).apply {
                rightMargin = dp(context, 10)
            })
        }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = title
                textSize = 23.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(TEXT_PRIMARY)
                letterSpacing = -0.015f
            })
            if (!subtitle.isNullOrBlank()) addView(TextView(context).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(TEXT_SECONDARY)
                setPadding(0, dp(context, 2), 0, 0)
            })
        }
        addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(context, 8)
        })
    }

    /** 子页面分区标题：13sp 粗体次级字色，右侧可跟一个数量/状态徽标。 */
    fun sectionHeading(context: Context, title: String, trailing: String? = null): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = title
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TEXT_SECONDARY)
            letterSpacing = 0.02f
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(badge(context, trailing, TEXT_SECONDARY))
    }
}
