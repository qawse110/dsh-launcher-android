package com.dsh.launcher.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.dsh.launcher.R
import com.dsh.launcher.core.PreinstallCatalog
import com.dsh.launcher.core.PreinstallPlugin
import com.dsh.launcher.core.PreinstallStore
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.DynamicColors

/**
 * 首装前的可选在线内容选择页：仅 DSH 第三方插件。
 * Magpie 非插件环境工具已移至启动器设置按需安装，不出现在首装页，也不随首装写入环境。
 */
class PreinstallActivity : AppCompatActivity() {
    private val selected = linkedSetOf<String>()
    private lateinit var installBtn: MaterialButton
    private lateinit var summary: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)
        selected.addAll(PreinstallStore.pending(this))

        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }

        // ---- 顶部返回 + 标题 ----
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(20), 0)
        }
        val back = MaterialButton(this).apply {
            text = "返回"
            isAllCaps = false
            minWidth = 0
            minHeight = dp(48)
            textSize = 13.5f
            setTextColor(Ui.TEXT_SECONDARY)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            insetTop = 0; insetBottom = 0
            setPadding(dp(8), 0, dp(10), 0)
            setIconResource(R.drawable.ic_ux_back)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = dp(6)
            iconTint = ColorStateList.valueOf(Ui.TEXT_SECONDARY)
            contentDescription = "返回启动器，不开始安装"
            setOnClickListener { finish() }
        }
        top.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(22))
        }
        list.addView(TextView(this).apply {
            text = "首次安装 · 可选"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.BRAND)
            letterSpacing = 0.06f
        })
        list.addView(TextView(this).apply {
            text = "选择预装内容"
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
            setPadding(0, dp(7), 0, 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        list.addView(TextView(this).apply {
            text = "5 个平台内置组件始终随包安装。下面可按需勾选运行中的 DSH " + PreinstallCatalog.SOURCE_DSH_VERSION +
                " 的第三方扩展，选中后仅在安装阶段在线获取（npm / GitHub），不打入 APK。默认全部未选，不选也可继续。标注实验/开发版的插件可能有桌面依赖，请按需选择；Magpie 已移至启动器「设置」按需安装。"
            textSize = 13.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(10), 0, dp(4))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        list.addView(sectionHeading("第三方 DSH 插件", dp))
        for (item in PreinstallCatalog.plugins) list.addView(buildPluginCard(item, dp))

        scroll.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---- 固定底栏：选择计数 + 主操作（始终可继续，0 选择即跳过） ----
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.SURFACE_CONTAINER_HIGH)
            setPadding(dp(20), dp(12), dp(20), dp(18))
        }
        summary = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
        }
        footer.addView(summary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        installBtn = (Ui.button(this, "", {}, filled = true).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            cornerRadius = dp(18)
            setOnClickListener {
                // 唯一写入点：未知 id 由 Store/Codec 统一丢弃；空集合明确表示跳过。
                PreinstallStore.setPending(this@PreinstallActivity, selected)
                setResult(RESULT_OK)
                finish()
            }
        } as MaterialButton)
        footer.addView(installBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(10) })
        root.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
        refreshFooter(dp)
    }

    private fun buildPluginCard(item: PreinstallPlugin, dp: (Int) -> Int): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            strokeWidth = dp(1)
            cardElevation = 0f
            useCompatPadding = false
            rippleColor = ColorStateList.valueOf(Ui.withAlpha(Ui.BRAND, 0x33))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(13), dp(8), dp(13))
            // 整张卡作为一个读屏节点，避免读三遍装饰/重复点击。
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = item.title
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
            maxLines = 2
        })
        texts.addView(TextView(this).apply {
            text = item.summary
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(4), 0, 0)
        })
        texts.addView(TextView(this).apply {
            val sourceLabel = if (item.gitCommit != null) "GitHub" else "npm"
            text = sourceLabel + " · " + item.spec
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, dp(6), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val check = MaterialCheckBox(this).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            minWidth = dp(48)
            minHeight = dp(48)
            gravity = Gravity.CENTER
        }
        row.addView(check, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(6) })
        card.addView(row, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        fun bind() {
            val on = item.packageName in selected
            check.isChecked = on
            card.setCardBackgroundColor(if (on) Ui.withAlpha(Ui.BRAND, 0x26) else Ui.SURFACE_CONTAINER)
            card.strokeColor = if (on) Ui.BRAND else Ui.withAlpha(Ui.OUTLINE, 0xBB)
            card.contentDescription = item.title + "，" + (if (on) "已选择" else "未选择") + "。" +
                item.summary + " 来源 " + (if (item.gitCommit != null) "GitHub" else "npm") + " " + item.spec + "。点击切换。"
            if (Build.VERSION.SDK_INT >= 30) card.stateDescription = if (on) "已选择" else "未选择"
        }
        bind()
        card.setOnClickListener {
            if (item.packageName in selected) selected.remove(item.packageName) else selected.add(item.packageName)
            bind()
            refreshFooter(dp)
        }
        return card
    }

    private fun sectionHeading(title: String, dp: (Int) -> Int): TextView = TextView(this).apply {
        text = title
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT_PRIMARY)
        setPadding(0, dp(8), 0, 0)
    }

    private fun refreshFooter(dp: (Int) -> Int) {
        val n = selected.size
        summary.text = if (n == 0) "未选择预装项 · 仅安装 5 个内置组件" else "已选 " + n + " 个插件 · 安装时在线获取（npm / GitHub）"
        installBtn.text = if (n == 0) "跳过预装并安装" else "安装并启动（已选 " + n + " 项）"
        installBtn.contentDescription = summary.text.toString() + "。" + installBtn.text
    }
}