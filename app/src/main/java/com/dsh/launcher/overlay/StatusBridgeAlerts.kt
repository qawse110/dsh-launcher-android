package com.dsh.launcher.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * dsh 输出完成提醒：提示音 + 通知，两者完全独立。
 * - 提示音由应用自身 ToneGenerator 发声，不依赖通知音；
 * - 通知通道静音，只负责在通知栏展示完成信息。
 * 普通前台服务与无障碍服务都会调用；两通道同在主进程（服务曾用独立进程时
 * SharedPreferences 去重跨进程不可见），时间戳去重现在可靠生效。
 */
object StatusBridgeAlerts {

    private const val FINISH_NOTIFICATION_ID = 0x5A18
    private const val CHANNEL_ID = "dsh_status_bridge_finish_silent"
    private const val PREFS_NAME = "status_bridge"
    private const val LAST_ALERT_AT = "last_finish_alert_at"
    private const val DEDUPE_MS = 2000L

    fun onAiFinished(context: Context, text: String) {
        val now = System.currentTimeMillis()
        val rawPrefs = context.getSharedPreferences(AppState.Prefs.BRIDGE, Context.MODE_PRIVATE)
        if (now - rawPrefs.getLong(LAST_ALERT_AT, 0L) < DEDUPE_MS) return
        // 主线程回调路径：apply 异步落盘即可（内存值即时可见，去重语义不变）
        rawPrefs.edit().putLong(LAST_ALERT_AT, now).apply()
        val bp = BridgePrefs(context)

        if (bp.soundEnabled()) {
            playFinishSound()
        }
        if (bp.notifyEnabled()) {
            postFinishNotification(context, text)
        }
    }

    // ToneGenerator 打开音频设备有可感延迟（每次新建会拖慢提示音），懒加载单例复用
    @Volatile
    private var tone: ToneGenerator? = null

    private fun playFinishSound() {
        try {
            val t = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 80).also { tone = it }
            t.startTone(ToneGenerator.TONE_PROP_BEEP2, 500)
        } catch (t: Throwable) {
            // 音频服务不可用时静默失败，不影响通知；坏实例不缓存，下次重建
            tone = null
        }
    }

    /**
     * 释放提示音资源（M6）。
     *
     * ToneGenerator 持有底层音频设备句柄，进程存活期间从不释放会一直占着
     * AUDIO_DEVICE 句柄（部分 ROM 上还会阻止其它应用拿到独占音频焦点）。
     * 两个桥接服务收尾时调用；下次播报会懒加载重建，仅损失一次打开延迟。
     */
    fun release() {
        val t = tone
        tone = null
        try {
            t?.release()
        } catch (_: Exception) {
            // 已失效的实例释放失败可忽略
        }
    }

    private fun postFinishNotification(context: Context, text: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL_ID, "dsh 输出完成（静默）", NotificationManager.IMPORTANCE_DEFAULT)
            ch.setSound(null, null)
            ch.enableVibration(false)
            nm.createNotificationChannel(ch)
        }
        val content = if (text.isNotBlank()) "AI 输出完成：${text.take(50)}" else "AI 输出完成"
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val openIntent = PendingIntent.getActivity(
            context,
            1,
            Intent(context, WebViewActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("dsh AI 完成")
            .setContentText(content)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .setSound(null)
            .setVibrate(null)
        nm.notify(FINISH_NOTIFICATION_ID, builder.build())
    }
}
