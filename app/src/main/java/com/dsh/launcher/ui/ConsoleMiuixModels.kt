package com.dsh.launcher.ui

internal enum class ConsoleTone { MUTED, ACCENT, SUCCESS, ERROR }

internal enum class ConsoleConfirmKind { RESTART, STOP, CLEAR_HISTORY }

internal data class ConsoleConfirmUi(val kind: ConsoleConfirmKind, val title: String, val message: String, val confirmText: String)

internal data class ConsoleUiState(
    val output: String = "",
    val serviceUp: Boolean = false,
    val stateText: String = "空闲",
    val stateTone: ConsoleTone = ConsoleTone.MUTED,
    val advanced: Boolean = false,
    val confirm: ConsoleConfirmUi? = null,
)
