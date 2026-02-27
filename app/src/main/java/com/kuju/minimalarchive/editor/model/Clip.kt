package com.kuju.minimalarchive.editor.model

import android.net.Uri

data class Clip(
    val uri: Uri,
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long, // 元動画の長さ
)