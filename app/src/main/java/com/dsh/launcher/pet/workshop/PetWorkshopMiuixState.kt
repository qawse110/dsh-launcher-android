package com.dsh.launcher.pet.workshop

import android.graphics.Bitmap

internal enum class WorkshopTone { MUTED, ACCENT, SUCCESS, WARNING, ERROR }

internal enum class WorkshopConfirmKind { INSTALL, REPLACE }

internal data class WorkshopConfirmUi(
    val kind: WorkshopConfirmKind,
    val title: String,
    val message: String,
    val confirmText: String,
    val dismissText: String,
)

internal data class WorkshopEntryUi(
    val key: String,
    val id: String,
    val title: String,
    val meta: String,
    val details: String,
    val installed: Boolean,
    val selected: Boolean,
    val installing: Boolean,
    val previewBitmap: Bitmap?,
    val previewLoaded: Boolean,
)

internal data class WorkshopUiState(
    val status: String = "正在获取公开宠物目录…",
    val tone: WorkshopTone = WorkshopTone.MUTED,
    val progress: Float? = null,
    val cancelVisible: Boolean = false,
    val cancelEnabled: Boolean = true,
    val query: String = "",
    val category: String = "全部",
    val categories: List<String> = listOf("全部"),
    val countText: String = "",
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val busy: Boolean = false,
    val entries: List<WorkshopEntryUi> = emptyList(),
    val confirm: WorkshopConfirmUi? = null,
)
