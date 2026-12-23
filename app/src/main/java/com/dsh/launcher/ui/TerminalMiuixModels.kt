package com.dsh.launcher.ui

internal enum class TerminalDialogKind { MORE, RESTART, EXIT }

internal data class TerminalUiState(
    val status: String = "内置终端 · 准备中",
    val fontSize: Int = 16,
    val ctrlActive: Boolean = false,
    val dialog: TerminalDialogKind? = null,
)
