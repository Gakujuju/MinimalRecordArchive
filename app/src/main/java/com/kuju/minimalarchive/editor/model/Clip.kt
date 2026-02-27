package com.kuju.minimalarchive.editor.model

import android.net.Uri
import kotlin.math.max
import kotlin.math.min

data class Clip(
    val uri: Uri,

    // このクリップが「伸縮できる上限範囲（非破壊の基準）」＝ split境界など
    val baseStartMs: Long,
    val baseEndMs: Long,

    // 実際のトリム結果（必ず baseStart..baseEnd の中に収まる）
    val startMs: Long,
    val endMs: Long,

    // 元動画全体の長さ（参照用）
    val durationMs: Long,
) {
    val baseLenMs: Long get() = max(0L, baseEndMs - baseStartMs)

    fun normalizedStartMs(): Long = min(startMs, endMs)
    fun normalizedEndMs(): Long = max(startMs, endMs)

    fun normalizedBaseStartMs(): Long = min(baseStartMs, baseEndMs)
    fun normalizedBaseEndMs(): Long = max(baseStartMs, baseEndMs)
}
