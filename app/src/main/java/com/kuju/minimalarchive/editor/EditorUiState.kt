package com.kuju.minimalarchive.editor

import android.net.Uri
import com.kuju.minimalarchive.editor.model.Clip

data class EditorUiState(
    val selectedSourceUri: Uri? = null,
    val sourceDurationMs: Long = 0L,

    val clips: List<Clip> = emptyList(),
    val selectedClipIndex: Int = -1,

    val playerPositionMs: Long = 0L,
    val isPlaying: Boolean = false,

    val exporting: Boolean = false,
    val exportProgress: Float = 0f,
    val exportMessage: String? = null,
    val exportResultUri: Uri? = null,

    val errorMessage: String? = null,
)