package com.dsh.launcher.ui

internal enum class MainTone { NEUTRAL, ACCENT, SUCCESS, WARNING, ERROR }

internal enum class EnvAction { NONE, STORAGE, OVERLAY, ACCESSIBILITY, BATTERY }

internal data class EnvChipUi(val label: String, val tone: MainTone, val action: EnvAction = EnvAction.NONE)

internal data class RollbackUi(val confirmLine: String, val warning: String?, val rollbackLabel: String)

internal enum class MainConfirmKind { STOP, ROLLBACK, REPORT_OK, REPORT_FAILED }

internal data class MainConfirmUi(
    val kind: MainConfirmKind,
    val title: String,
    val message: String?,
    val confirmText: String,
    val dismissText: String? = "取消",
    val dismissible: Boolean = true,
    val danger: Boolean = false,
)

internal data class MainActivityUiState(
    val statusBadge: String = "准备中",
    val tone: MainTone = MainTone.NEUTRAL,
    val title: String = "正在准备本地工作台…",
    val subtitle: String = "正在检查本地运行环境，就绪后可从这里启动或进入工作台。",
    val primaryLabel: String = "请稍候…",
    val primaryEnabled: Boolean = false,
    val showProgress: Boolean = false,
    val flowTimer: String? = null,
    val showLog: Boolean = false,
    val miniLog: String = "",
    val showStop: Boolean = false,
    val helpExpanded: Boolean = false,
    val updateSubtitle: String = "安装后在此检查更新",
    val updateTone: MainTone = MainTone.NEUTRAL,
    val updateEnabled: Boolean = false,
    val updateAvailable: Boolean = false,
    val rollback: RollbackUi? = null,
    val envChips: List<EnvChipUi> = emptyList(),
    val confirm: MainConfirmUi? = null,
)
