package com.directvc.app

/** Presentation memory for one view lifetime; never used as call or media authority. */
data class UiLocalState(
    var previewDragStartX: Float = 0f,
    var previewDragStartY: Float = 0f,
    var previewStartLeft: Int = 0,
    var previewStartTop: Int = 0,
    var previewDidDrag: Boolean = false,
    var previewStashedSide: Int = 0,
    var previewTopAnchored: Boolean = true,
    var previewBottomAnchored: Boolean = false,
    var previewPositionTargetTop: Int? = null,
    var controlsAnimationGeneration: Int = 0,
    var areInCallControlsVisible: Boolean = true,
    var isLocalVideoExpanded: Boolean = false,
    var settingsOpen: Boolean = false,
    var diagnosticsOpen: Boolean = false,
    var qualityExpanded: Boolean = false
)
