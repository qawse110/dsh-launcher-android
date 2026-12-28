package com.dsh.launcher.control

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** 原生高权限确认：只由 DeviceControlService 内存中的待批准请求唤起，外部不可直接导出。 */
class ControlApprovalActivity : AppCompatActivity() {
    private var id: String? = null
    private var done = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor("#16171A")))
        id = intent.getStringExtra("approval_id")
        val kind = intent.getStringExtra("approval_kind") ?: ""
        val title = intent.getStringExtra("approval_title") ?: "确认手机操控请求"
        val detail = intent.getStringExtra("approval_detail") ?: ""
        if (id == null || ControlApprovals.current(id!!) == null) { finish(); return }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(56, 96, 56, 56); gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(TextView(this).apply {
            text = if (kind == "SHELL") "AI 请求执行高权限命令" else "AI 请求操作应用"
            textSize = 23f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = title; textSize = 17f; setTextColor(Color.parseColor("#D0BCFF")); gravity = Gravity.CENTER
            setPadding(0, 28, 0, 16)
        })
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            text = if (kind == "SHELL") "后端：" + detail.substringBefore("\n") + "\n\n完整命令：\n" + detail.substringAfter("\n") + "\n\n每次命令都必须单独批准；批准仅执行这一次。" else detail + "\n\n仅允许当前已认证会话，控制关闭或会话重启后失效。"
            textSize = 15f; setTextColor(Color.WHITE); setTextIsSelectable(true); typeface = android.graphics.Typeface.MONOSPACE
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = 12; bottomMargin = 24 })
        fun button(label: String, color: Int, allow: Boolean): Button = Button(this).apply {
            text = label; textSize = 16f; setTextColor(Color.WHITE); backgroundTintList = android.content.res.ColorStateList.valueOf(color)
            setOnClickListener { finishDecision(allow) }
        }
        root.addView(button(if (kind == "SHELL") "仅本次执行" else "本次会话允许", Color.parseColor("#3B6E52"), true), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 124).apply { bottomMargin = 12 })
        root.addView(button("拒绝", Color.parseColor("#5A3438"), false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 124))
        setContentView(root)
    }
    private fun finishDecision(allow: Boolean) {
        if (done) return; done = true
        id?.let { ControlApprovals.resolve(it, allow) }
        finish()
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { finishDecision(false); @Suppress("DEPRECATION") super.onBackPressed() }
    override fun onDestroy() {
        if (!done) id?.let { ControlApprovals.resolve(it, false) }
        super.onDestroy()
    }
}
