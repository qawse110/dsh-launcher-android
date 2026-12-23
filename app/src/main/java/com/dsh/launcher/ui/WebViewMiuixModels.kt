package com.dsh.launcher.ui

internal data class WebViewUiState(
    val loadingVisible: Boolean = true,
    val errorVisible: Boolean = false,
    val progressVisible: Boolean = true,
    val progress: Int = 0,
)
