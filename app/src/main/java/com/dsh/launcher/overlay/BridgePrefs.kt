package com.dsh.launcher.overlay

import android.content.Context
import com.dsh.launcher.core.AppState

/**
 * 状态桥接 / 悬浮窗偏好唯一门面。
 *
 * 所有键名与默认值集中在此，外部只通过具名 get/set/reset 访问；旧键原样保留，
 * 升级后可继续读取既有位置、桌宠与播报设置。overlayEnabled 的通道让位仍由
 * BridgeOverlayManager 结合 windowType 判断，这里只保存用户开关。
 */
class BridgePrefs(private val context: Context) {

    private fun prefs() = context.getSharedPreferences(AppState.Prefs.BRIDGE, Context.MODE_PRIVATE)

    // ---------------- 显示与外观 ----------------
    fun overlayEnabled(): Boolean = prefs().getBoolean("overlay_enabled", true)
    fun setOverlayEnabled(value: Boolean) = prefs().edit().putBoolean("overlay_enabled", value).apply()

    fun dismissed(): Boolean = prefs().getBoolean("overlay_dismissed", false)
    fun setDismissed(value: Boolean) = prefs().edit().putBoolean("overlay_dismissed", value).apply()
    fun resetDismissed() = setDismissed(false)

    fun overlayStyle(): String = prefs().getString("overlay_style", "pill") ?: "pill"
    fun setOverlayStyle(value: String) = prefs().edit().putString("overlay_style", value).apply()

    fun showStatus(): Boolean = prefs().getBoolean("show_status", true)
    fun setShowStatus(value: Boolean) = prefs().edit().putBoolean("show_status", value).apply()

    fun showLastText(): Boolean = prefs().getBoolean("show_last_text", true)
    fun setShowLastText(value: Boolean) = prefs().edit().putBoolean("show_last_text", value).apply()

    fun showPetName(): Boolean = prefs().getBoolean("pet_show_name", true)
    fun setShowPetName(value: Boolean) = prefs().edit().putBoolean("pet_show_name", value).apply()

    fun hideWhenIdle(): Boolean = prefs().getBoolean("hide_when_idle", false)
    fun setHideWhenIdle(value: Boolean) = prefs().edit().putBoolean("hide_when_idle", value).apply()

    fun displayModeAuto(): Boolean = prefs().getBoolean("display_mode_auto", true)
    fun setDisplayModeAuto(value: Boolean) = prefs().edit().putBoolean("display_mode_auto", value).apply()

    fun displayModeFull(): Boolean = prefs().getBoolean("display_mode_full", false)

    /** 「完整模式」与旧 display_mode 字符串必须同步，保持 BridgePrefs.displayMode 兼容。 */
    fun setDisplayModeFull(value: Boolean) {
        prefs().edit().putBoolean("display_mode_full", value)
            .putString("display_mode", if (value) "full" else "compact").apply()
    }

    fun displayMode(): String {
        return if (displayModeAuto()) "auto" else {
            prefs().getString("display_mode", "compact") ?: "compact"
        }
    }

    fun useFullMode(text: String): Boolean = when (displayMode()) {
        "full" -> true
        "compact" -> false
        else -> text.length > 20
    }

    // ---------------- 位置、吸附与桌宠行为 ----------------
    /** 松开后贴到较近侧边；关闭后回到原「松手停在哪里」行为。旧配置缺省开启。 */
    fun edgeSnapEnabled(): Boolean = prefs().getBoolean("overlay_edge_snap", true)
    fun setEdgeSnapEnabled(value: Boolean) = prefs().edit().putBoolean("overlay_edge_snap", value).apply()

    fun pillX(default: Int): Int = prefs().getInt("overlay_x", default)
    fun pillY(default: Int): Int = prefs().getInt("overlay_y", default)
    fun savePillPosition(x: Int, y: Int) = prefs().edit().putInt("overlay_x", x).putInt("overlay_y", y).apply()

    fun petX(default: Int): Int = prefs().getInt("pet_x", default)
    fun petY(default: Int): Int = prefs().getInt("pet_y", default)
    fun savePetPosition(x: Int, y: Int) = prefs().edit().putInt("pet_x", x).putInt("pet_y", y).apply()

    fun petHomeX(default: Int = -1): Int = prefs().getInt("pet_home_x", default)
    fun petHomeY(default: Int = -1): Int = prefs().getInt("pet_home_y", default)
    fun setPetHome(x: Int, y: Int) = prefs().edit().putInt("pet_home_x", x).putInt("pet_home_y", y).apply()

    fun petFall(): Boolean = prefs().getBoolean("pet_fall", true)
    fun setPetFall(value: Boolean) = prefs().edit().putBoolean("pet_fall", value).apply()

    /** 运行中的管理器每次 update 比较该序号；设置页重置后下一轮把当前窗口搬回默认点。 */
    fun positionResetGeneration(): Int = prefs().getInt("overlay_position_reset_seq", 0)

    /**
     * 一次清除两种样式的保存坐标与桌宠停靠点，并递增序号通知正在运行的窗口。
     * 只删除键，不写与屏幕尺寸相关的默认值，下一次建窗仍按当前屏幕计算默认点。
     */
    fun resetPositions(): Int {
        val next = positionResetGeneration() + 1
        prefs().edit()
            .remove("overlay_x").remove("overlay_y")
            .remove("pet_x").remove("pet_y")
            .remove("pet_home_x").remove("pet_home_y")
            .putInt("overlay_position_reset_seq", next)
            .apply()
        return next
    }

    fun petId(): String =
        prefs().getString("pet_id", CodexPetStore.DEFAULT_PET_ID) ?: CodexPetStore.DEFAULT_PET_ID
    fun setPetId(value: String) = prefs().edit().putString("pet_id", value).apply()

    fun petSize(): String = prefs().getString("pet_size", "medium") ?: "medium"
    fun setPetSize(value: String) = prefs().edit().putString("pet_size", value).apply()

    fun petHeightDp(): Int = when (petSize()) {
        "small" -> 88
        "large" -> 160
        else -> 120
    }

    fun showPetBubble(): Boolean = prefs().getBoolean("pet_show_bubble", true)
    fun setShowPetBubble(value: Boolean) = prefs().edit().putBoolean("pet_show_bubble", value).apply()

    fun petTts(): Boolean = prefs().getBoolean("pet_tts", true)
    fun setPetTts(value: Boolean) = prefs().edit().putBoolean("pet_tts", value).apply()

    fun showAmbientBubble(): Boolean = prefs().getBoolean("pet_ambient_bubble", true)
    fun setShowAmbientBubble(value: Boolean) = prefs().edit().putBoolean("pet_ambient_bubble", value).apply()

    /**
     * 任务完成后「已完成」气泡的停留时长（毫秒）；<=0 表示不自动收起，
     * 一直显示到状态变化为止。
     */
    fun petCompletionHoldMs(): Long = prefs().getLong("pet_completion_hold_ms", 30_000L)
    fun setPetCompletionHoldMs(value: Long) = prefs().edit().putLong("pet_completion_hold_ms", value).apply()

    // ---------------- 语音与提醒 ----------------
    fun ttsEngine(): String = prefs().getString("tts_engine", "system") ?: "system"
    fun setTtsEngine(value: String) = prefs().edit().putString("tts_engine", value).apply()

    fun ttsEdgeVoice(): String =
        prefs().getString("tts_edge_voice", "zh-CN-XiaoxiaoNeural") ?: "zh-CN-XiaoxiaoNeural"
    fun setTtsEdgeVoice(value: String) = prefs().edit().putString("tts_edge_voice", value).apply()

    fun soundEnabled(): Boolean = prefs().getBoolean("sound_enabled", true)
    fun setSoundEnabled(value: Boolean) = prefs().edit().putBoolean("sound_enabled", value).apply()

    fun notifyEnabled(): Boolean = prefs().getBoolean("notify_enabled", true)
    fun setNotifyEnabled(value: Boolean) = prefs().edit().putBoolean("notify_enabled", value).apply()

    // ---------------- 服务保活 ----------------
    fun idleKeepAliveMinutes(default: Int): Int = prefs().getInt("idle_keepalive_min", default)
    fun setIdleKeepAliveMinutes(value: Int) = prefs().edit().putInt("idle_keepalive_min", value).apply()
}
