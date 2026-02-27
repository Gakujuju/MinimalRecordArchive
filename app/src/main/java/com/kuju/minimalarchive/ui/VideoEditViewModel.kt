package com.kuju.minimalarchive.ui

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kuju.minimalarchive.video.VideoExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

class VideoEditViewModel(
    app: Application
) : AndroidViewModel(app) {

    companion object {
        const val TAG = "VideoEditViewModel"
        // ステップ化の方針：Floatを完全排除し、33msごとのステップに量子化する
        const val STEP_MS = 33L
    }

    // Minimum trim length in milliseconds
    private val MIN_TRIM_MS = 200L

    // 連続で動画を選び直した時の「古い結果の上書き」を防ぐ
    @Volatile
    private var selectToken: Long = 0L

    data class Clip(
        val id: String,
        val baseStartMs: Long,
        val baseEndMs: Long,
        val startMs: Long,
        val endMs: Long
    ) {
        val baseLenMs: Long get() = baseEndMs - baseStartMs
    }

    data class UiState(
        val selectedVideoUri: Uri? = null,
        val isProcessing: Boolean = false,
        val progress: Float? = null, // 0.0..1.0（不明なら null）
        val message: String? = null,
        val lastOutputUri: Uri? = null,
        val originalVideoDurationMs: Long = 0L,
        val clips: List<Clip> = emptyList(),
        val selectedIndex: Int? = null,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState

    fun setSelectedVideo(uri: Uri?) {
        val myToken = ++selectToken

        if (uri == null) {
            _uiState.update { st ->
                st.copy(
                    selectedVideoUri = null,
                    isProcessing = false,
                    progress = null,
                    message = null,
                    lastOutputUri = null,
                    originalVideoDurationMs = 0L,
                    clips = emptyList(),
                    selectedIndex = null
                )
            }
            return
        }

        // まずは「読み込み中」状態にしてから、IOで duration を取る
        _uiState.update { st ->
            st.copy(
                selectedVideoUri = uri,
                isProcessing = true,
                progress = null,
                message = "動画情報を読み込み中…",
                lastOutputUri = null,
                originalVideoDurationMs = 0L,
                clips = emptyList(),
                selectedIndex = null
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>().applicationContext
            val retriever = MediaMetadataRetriever()

            var durationMs = 0L
            var errorMessage: String? = null

            try {
                retriever.setDataSource(ctx, uri)
                val durationStr =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                durationMs = durationStr?.toLongOrNull() ?: 0L
            } catch (e: Exception) {
                errorMessage = "動画の読み込みに失敗しました: ${e.message}"
                durationMs = 0L
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }

            // 途中で別動画が選ばれていたら捨てる
            if (myToken != selectToken) return@launch

            if (durationMs <= 0L) {
                _uiState.update { st ->
                    st.copy(
                        selectedVideoUri = null,
                        isProcessing = false,
                        progress = null,
                        message = errorMessage ?: "動画の長さが取得できませんでした",
                        lastOutputUri = null,
                        originalVideoDurationMs = 0L,
                        clips = emptyList(),
                        selectedIndex = null
                    )
                }
                return@launch
            }

            val initialClip = Clip(
                id = "clip_0",
                baseStartMs = 0L,
                baseEndMs = durationMs,
                startMs = 0L,
                endMs = durationMs
            )

            _uiState.update { st ->
                st.copy(
                    selectedVideoUri = uri,
                    isProcessing = false,
                    progress = null,
                    message = null,
                    lastOutputUri = null,
                    originalVideoDurationMs = durationMs,
                    clips = listOf(initialClip),
                    selectedIndex = 0
                )
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }

    /**
     * Updates the trim points of the currently selected clip.
     * UIからは量子化された ms 値 (step * STEP_MS) が渡される
     * @param relativeStartMs The new relative start time in milliseconds within the clip's base range (0..clip.baseLenMs).
     * @param relativeEndMs The new relative end time in milliseconds within the clip's base range (0..clip.baseLenMs).
     */
    fun updateTrim(relativeStartMs: Long, relativeEndMs: Long) {
        val idx = _uiState.value.selectedIndex ?: return
        val clips = _uiState.value.clips
        if (idx !in clips.indices) return

        val clip = clips[idx]
        val baseLen = clip.baseLenMs
        if (baseLen <= 0L) return

        Log.d(TAG, "[VM] updateTrim INPUT: relativeStartMs=$relativeStartMs, relativeEndMs=$relativeEndMs")

        // baseLen が MIN_TRIM_MS 以下だと coerceIn の範囲が壊れてクラッシュするので保護
        if (baseLen <= MIN_TRIM_MS) {
            // 長さが最小トリム未満の場合、値が base と異なっていればリセットする
            if (clip.startMs != clip.baseStartMs || clip.endMs != clip.baseEndMs) {
                val fixed = clip.copy(
                    startMs = clip.baseStartMs,
                    endMs = clip.baseEndMs
                )
                val newClips = clips.toMutableList()
                newClips[idx] = fixed
                _uiState.update { it.copy(clips = newClips) }
            }
            Log.w(TAG, "[VM] updateTrim WARN: baseLen <= MIN_TRIM_MS. Skip trim.")
            return
        }

        // RangeSliderはハンドルが交差することを許すため、常に start <= end になるように並び替える
        val tempStart = min(relativeStartMs, relativeEndMs)
        val tempEnd = max(relativeStartMs, relativeEndMs)

        // 値を baseLen の範囲内に clamp し、最小トリム長を保証する
        // 1. 開始点を clamp (0 〜 全長-最小トリム長)
        val relStart = tempStart.coerceIn(0L, baseLen - MIN_TRIM_MS)
        // 2. 終了点を clamp (開始点+最小トリム長 〜 全長)
        val relEnd = tempEnd.coerceIn(relStart + MIN_TRIM_MS, baseLen)

        Log.d(TAG, "[VM] updateTrim CLAMPED: relStart=$relStart, relEnd=$relEnd")

        val newStartAbs = clip.baseStartMs + relStart
        val newEndAbs = clip.baseStartMs + relEnd

        Log.d(TAG, "[VM] updateTrim FINAL ABS: newStartAbs=$newStartAbs, newEndAbs=$newEndAbs")

        val updatedClip = clip.copy(
            startMs = newStartAbs,
            endMs = newEndAbs
        )

        val newClips = clips.toMutableList()
        newClips[idx] = updatedClip

        _uiState.update { it.copy(clips = newClips) }
    }

    /**
     * UIボタンから呼ぶ：既存動画を 1080p に再エンコードして MediaStore へ保存
     */
    fun exportReencode1080p() {
        val inputUri = _uiState.value.selectedVideoUri
        if (inputUri == null) {
            _uiState.update { it.copy(message = "動画が選択されていません") }
            return
        }
        if (_uiState.value.isProcessing) return

        _uiState.update {
            it.copy(
                isProcessing = true,
                progress = 0f,
                message = "1080p再エンコード開始…",
                lastOutputUri = null
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ctx = getApplication<Application>().applicationContext

                val result = VideoExporter.exportMp4Reencode1080p(
                    context = ctx,
                    inputUri = inputUri,
                    onProgress = { p ->
                        _uiState.update { st ->
                            st.copy(progress = p.coerceIn(0f, 1f))
                        }
                    }
                )

                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        progress = 1f,
                        message = "完了：${result.displayName}",
                        lastOutputUri = result.uri
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        progress = null,
                        message = "失敗：${t.message ?: t.javaClass.simpleName}"
                    )
                }
            }
        }
    }
}
