package com.dsh.launcher.ui

internal enum class ConsoleTone { MUTED, ACCENT, SUCCESS, ERROR }

internal enum class ConsoleConfirmKind { RESTART, STOP, CLEAR_HISTORY }

internal data class ConsoleConfirmUi(val kind: ConsoleConfirmKind, val title: String, val message: String, val confirmText: String)

/** 控制台行的稳定标识；LazyColumn 在持续追加时用它保持阅读位置与滚动锚点。 */
internal data class ConsoleLineUi(val id: Long, val text: String)

internal data class ConsoleUiState(
    val lines: List<ConsoleLineUi> = emptyList(),
    val serviceUp: Boolean = false,
    val stateText: String = "空闲",
    val stateTone: ConsoleTone = ConsoleTone.MUTED,
    val advanced: Boolean = false,
    val confirm: ConsoleConfirmUi? = null,
)
