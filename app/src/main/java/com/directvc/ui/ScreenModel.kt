package com.directvc.ui

/** Fully data-only snapshot; call IDs are captured when buttons are bound. */
data class ScreenModel(
    val state: UiState,
    val callAttemptId: String? = null,
    val canCancelCall: Boolean = false
)
