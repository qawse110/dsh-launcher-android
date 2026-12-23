package com.dsh.launcher.ui

internal enum class OverlayTone { MUTED, ACCENT, SUCCESS, WARNING, ERROR }

internal enum class OverlayConfirmKind { REMOVE_NATIVE_PET, A11Y_FIX }

internal enum class OverlayToggle {
    PET_BUBBLE, PET_TTS, PET_NAME, AMBIENT, PET_FALL, EDGE_SNAP, OVERLAY,
    SHOW_STATUS, SHOW_LAST_TEXT, HIDE_IDLE, AUTO_MODE, FULL_MODE, SOUND, NOTIFY,
}

internal data class OverlayConfirmUi(
    val kind: OverlayConfirmKind,
    val title: String,
    val message: String,
    val confirmText: String,
    val alternateText: String? = null,
)

internal data class OverlayPetRowUi(
    val id: String,
    val title: String,
    val meta: String,
    val native: Boolean,
)

internal data class OverlaySettingsUiState(
    val activeTab: Int = 0,
    val style: String = "pill",
    val petSize: String = "medium",
    val showPetBubble: Boolean = true,
    val petTts: Boolean = false,
    val showPetName: Boolean = true,
    val showAmbientBubble: Boolean = true,
    val petFall: Boolean = true,
    val petCompletionHoldMs: Long = 30_000L,
    val pets: List<OverlayPetRowUi> = emptyList(),
    val selectedPetId: String = "",
    val edgeSnap: Boolean = true,
    val overlayEnabled: Boolean = false,
    val showStatus: Boolean = true,
    val showLastText: Boolean = true,
    val hideWhenIdle: Boolean = false,
    val displayModeAuto: Boolean = true,
    val displayModeFull: Boolean = false,
    val soundEnabled: Boolean = true,
    val notifyEnabled: Boolean = false,
    val ttsEngine: String = "system",
    val ttsVoice: String = "zh-CN-XiaoxiaoNeural",
    val ttsVoiceLabel: String = "",
    val idleKeepAliveMinutes: Int = 30,
    val permissionHint: String? = null,
    val permissionTone: OverlayTone = OverlayTone.MUTED,
    val importHint: String? = null,
    val previewStatus: String? = null,
    val previewTone: OverlayTone = OverlayTone.MUTED,
    val importingNative: Boolean = false,
    val confirm: OverlayConfirmUi? = null,
)
