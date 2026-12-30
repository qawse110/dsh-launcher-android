package com.dsh.launcher.control

enum class ShizukuPhase { SERVICE_MISSING, UNSUPPORTED_VERSION, PERMISSION_REQUIRED, PERMISSION_PENDING, GRANTED_NOT_ENABLED, VERIFYING, READY, VERIFY_FAILED, DISABLED_BY_USER }
enum class ShizukuAction { NONE, REQUEST_PERMISSION, ENABLE_GRANTED, REVOKE_BACKEND, RECHECK }

data class ShizukuUiModel(
    val phase: ShizukuPhase,
    val status: String,
    val button: String,
    val action: ShizukuAction,
    val error: String? = null,
)

/**
 * Shizuku/SUI UI 状态纯策略。系统权限（可能被 API 缓存）、应用内启用标记和实际 shell uid 探测严格分开：
 * 只有 allowed && 缓存授权仍为真 && 实际探测 verified=true 才显示 Ready。
 */
object ShizukuControlPolicy {
    fun evaluate(
        binderAlive: Boolean,
        preV11: Boolean,
        cachedGranted: Boolean,
        appAllowed: Boolean,
        appRevoked: Boolean,
        awaitingResult: Boolean = false,
        probing: Boolean = false,
        verified: Boolean? = null,
        probeError: String? = null,
    ): ShizukuUiModel {
        if (!binderAlive) return ShizukuUiModel(ShizukuPhase.SERVICE_MISSING, "未检测到在线的 Shizuku/SUI 服务。请确认 Shizuku 管理器已启动并授予本应用权限；若使用 SUI / Zygisk-SUI，请确认模块已正确注入（安装或更新模块后通常需要重启手机）。应用不会自动安装管理器，也不会绕过系统授权。", "重新检测 Shizuku/SUI 服务", ShizukuAction.RECHECK)
        if (preV11) return ShizukuUiModel(ShizukuPhase.UNSUPPORTED_VERSION, "检测到旧版 Shizuku（v11 以前不受支持），请更新管理器。", "重新检测", ShizukuAction.RECHECK)
        if (appAllowed) {
            if (!cachedGranted) return ShizukuUiModel(ShizukuPhase.PERMISSION_REQUIRED, "服务在线 · 系统授权已不可用，请重新请求 Shizuku/SUI 授权。", "重新请求 Shizuku/SUI 授权", ShizukuAction.REQUEST_PERMISSION, "系统授权已撤销或失效")
            if (probing || verified == null) return ShizukuUiModel(ShizukuPhase.VERIFYING, "系统已授权，正在验证 shell uid 特权…", "正在验证…", ShizukuAction.NONE)
            if (verified) return ShizukuUiModel(ShizukuPhase.READY, "已授权并验证：可通过 shell uid 执行特权操作。", "撤销 Shizuku/SUI 后端", ShizukuAction.REVOKE_BACKEND)
            val why = probeError?.takeIf { it.isNotBlank() } ?: "未知错误"
            return ShizukuUiModel(ShizukuPhase.VERIFY_FAILED, "系统可能已授权，但实际特权执行失败：$why", "重新请求/检测授权", ShizukuAction.REQUEST_PERMISSION, "Shizuku/SUI 特权探测失败：$why")
        }
        if (appRevoked) {
            return if (cachedGranted) ShizukuUiModel(ShizukuPhase.DISABLED_BY_USER, "已在应用内停用后端（系统权限仍保留）；不会自动恢复，可点击重新启用。", "启用已授权的 Shizuku/SUI", ShizukuAction.ENABLE_GRANTED)
            else ShizukuUiModel(ShizukuPhase.DISABLED_BY_USER, "已在应用内停用后端；系统权限可在 Shizuku/SUI 管理器中撤销。", "请求 Shizuku/SUI 授权", ShizukuAction.REQUEST_PERMISSION)
        }
        if (cachedGranted) {
            if (awaitingResult || probing) return ShizukuUiModel(ShizukuPhase.PERMISSION_PENDING, "Shizuku/SUI 已授权，等待启用并验证实际能力…", "等待验证…", ShizukuAction.NONE)
            return ShizukuUiModel(ShizukuPhase.GRANTED_NOT_ENABLED, "系统已授权 · 应用内后端尚未启用。点击启用并验证 shell uid 能力。", "启用已授权的 Shizuku/SUI", ShizukuAction.ENABLE_GRANTED)
        }
        if (awaitingResult) return ShizukuUiModel(ShizukuPhase.PERMISSION_PENDING, "已向 Shizuku/SUI 请求系统授权，等待你在管理器弹窗中选择…", "等待系统授权…", ShizukuAction.NONE)
        return ShizukuUiModel(ShizukuPhase.PERMISSION_REQUIRED, "Shizuku/SUI 服务在线，尚未授权本应用。", "请求 Shizuku/SUI 授权", ShizukuAction.REQUEST_PERMISSION)
    }
}
