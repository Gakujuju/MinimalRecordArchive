package com.kuju.minimalarchive.editor

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kuju.minimalarchive.editor.export.VideoExportUseCase
import com.kuju.minimalarchive.editor.model.Clip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

class EditorViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        private const val TAG = "TrimDbg"
        private const val MIN_TRIM_MS = 200L
    }

    private val _ui = MutableStateFlow(EditorUiState())
    val ui: StateFlow<EditorUiState> = _ui

    private val exporter = VideoExportUseCase()

    fun setSource(uri: Uri) {
        viewModelScope.launch {
            val dur = withContext(Dispatchers.IO) { getDurationMs(uri) }

            val initialClip = Clip(
                uri = uri,
                baseStartMs = 0L,
                baseEndMs = dur,
                startMs = 0L,
                endMs = dur,
                durationMs = dur
            )

            _ui.value = _ui.value.copy(
                selectedSourceUri = uri,
                sourceDurationMs = dur,
                clips = listOf(initialClip),
                selectedClipIndex = 0,
                errorMessage = null,
                exportMessage = null,
                exportResultUri = null
            )

            Log.d(TAG, "[VM] setSource dur=$dur")
        }
    }

    fun setPlayerPosition(ms: Long) {
        _ui.update { it.copy(playerPositionMs = ms) }
    }

    fun setPlaying(isPlaying: Boolean) {
        _ui.update { it.copy(isPlaying = isPlaying) }
    }

    fun selectClip(index: Int) {
        val st = _ui.value
        if (index !in st.clips.indices) return
        _ui.value = st.copy(
            selectedClipIndex = index,
            errorMessage = null,
            exportMessage = null,
            exportResultUri = null
        )
    }

    /**
     * 非破壊トリム：
     * - UIからは「base範囲内の相対ms(0..baseLen)」を受け取る
     * - ここで clamp / MIN_TRIM_MS を保証し、
     * - clip.baseStartMs + relative に変換して start/end(絶対ms) を更新する
     */
    fun updateTrim(relativeStartMs: Long, relativeEndMs: Long) {
        val st = _ui.value
        val idx = st.selectedClipIndex
        if (idx !in st.clips.indices) return
        val clip = st.clips[idx]

        val baseStart = clip.normalizedBaseStartMs()
        val baseEnd = clip.normalizedBaseEndMs()
        val baseLen = max(0L, baseEnd - baseStart)

        Log.d(
            TAG,
            "[VM] updateTrim INPUT relativeStartMs=$relativeStartMs relativeEndMs=$relativeEndMs baseStart=$baseStart baseEnd=$baseEnd baseLen=$baseLen MIN_TRIM_MS=$MIN_TRIM_MS"
        )

        if (baseLen <= MIN_TRIM_MS) {
            Log.w(TAG, "[VM] updateTrim WARN: baseLen <= MIN_TRIM_MS. Skip trim.")
            return
        }

        // 1) 相対値を baseLen 内に収める
        var rs = relativeStartMs.coerceIn(0L, baseLen)
        var re = relativeEndMs.coerceIn(0L, baseLen)

        // 2) 逆転してたら入れ替え
        if (re < rs) {
            val tmp = rs
            rs = re
            re = tmp
        }

        // 3) MIN_TRIM_MS を保証（まず end 側を伸ばす。ダメなら start 側を戻す）
        val minLen = MIN_TRIM_MS
        if (re - rs < minLen) {
            val desiredEnd = rs + minLen
            re = min(desiredEnd, baseLen)
            if (re - rs < minLen) {
                rs = max(0L, re - minLen)
            }
        }

        // 4) それでも成立しない場合は何もしない
        if (re <= rs) {
            Log.w(TAG, "[VM] updateTrim WARN: invalid after clamp rs=$rs re=$re")
            return
        }

        // 5) 絶対msへ
        val absStart = baseStart + rs
        val absEnd = baseStart + re

        Log.d(
            TAG,
            "[VM] updateTrim CLAMPED relative rs=$rs re=$re -> absStart=$absStart absEnd=$absEnd"
        )

        val newClip = clip.copy(startMs = absStart, endMs = absEnd)
        val newList = st.clips.toMutableList().apply { this[idx] = newClip }
        _ui.value = st.copy(clips = newList, errorMessage = null)
    }

    fun splitAt(positionMs: Long) {
        val st = _ui.value
        val idx = st.selectedClipIndex
        if (idx !in st.clips.indices) return

        val clip = st.clips[idx]

        // splitは「現在の表示範囲(start..end)」内で行う（トリム結果を確定させる挙動）
        val curMin = clip.normalizedStartMs()
        val curMax = clip.normalizedEndMs()

        val pos = positionMs.coerceIn(curMin, curMax)

        val minClipDuration = MIN_TRIM_MS
        if ((pos - curMin < minClipDuration) || (curMax - pos < minClipDuration)) {
            _ui.value = st.copy(errorMessage = "分割位置が端すぎます（クリップは最低${minClipDuration}ms必要です）")
            return
        }

        val left = Clip(
            uri = clip.uri,
            baseStartMs = curMin,
            baseEndMs = pos,
            startMs = curMin,
            endMs = pos,
            durationMs = clip.durationMs
        )
        val right = Clip(
            uri = clip.uri,
            baseStartMs = pos,
            baseEndMs = curMax,
            startMs = pos,
            endMs = curMax,
            durationMs = clip.durationMs
        )

        val newList = st.clips.toMutableList().apply {
            removeAt(idx)
            add(idx, right)
            add(idx, left) // left が idx に残る
        }

        _ui.value = st.copy(
            clips = newList,
            selectedClipIndex = idx,
            errorMessage = null
        )
    }

    fun deleteSelectedClip() {
        val st = _ui.value
        val idx = st.selectedClipIndex
        if (idx !in st.clips.indices) return
        val newList = st.clips.toMutableList().apply { removeAt(idx) }
        val newSel = when {
            newList.isEmpty() -> -1
            idx >= newList.size -> newList.lastIndex
            else -> idx
        }
        _ui.value = st.copy(clips = newList, selectedClipIndex = newSel, errorMessage = null)
    }

    fun moveSelectedUp() {
        val st = _ui.value
        val idx = st.selectedClipIndex
        if (idx !in st.clips.indices) return
        if (idx == 0) return

        val list = st.clips.toMutableList()
        val tmp = list[idx - 1]
        list[idx - 1] = list[idx]
        list[idx] = tmp
        _ui.value = st.copy(clips = list, selectedClipIndex = idx - 1, errorMessage = null)
    }

    fun moveSelectedDown() {
        val st = _ui.value
        val idx = st.selectedClipIndex
        if (idx !in st.clips.indices) return
        if (idx == st.clips.lastIndex) return

        val list = st.clips.toMutableList()
        val tmp = list[idx + 1]
        list[idx + 1] = list[idx]
        list[idx] = tmp
        _ui.value = st.copy(clips = list, selectedClipIndex = idx + 1, errorMessage = null)
    }

    fun export() {
        val st = _ui.value
        val clips = st.clips
        if (clips.isEmpty()) {
            _ui.value = st.copy(errorMessage = "クリップがありません")
            return
        }
        if (st.exporting) return

        _ui.value = st.copy(
            exporting = true,
            exportProgress = 0f,
            exportMessage = "書き出し開始…",
            exportResultUri = null,
            errorMessage = null
        )

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = exporter.export(getApplication(), clips) { p ->
                    _ui.update { it.copy(exportProgress = p) }
                }
                _ui.update {
                    it.copy(
                        exporting = false,
                        exportProgress = 1f,
                        exportMessage = "完了",
                        exportResultUri = result.outputUri
                    )
                }
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(
                        exporting = false,
                        exportMessage = null,
                        errorMessage = "書き出し失敗: ${t.message ?: "不明なエラー"}"
                    )
                }
            }
        }
    }

    private fun getDurationMs(uri: Uri): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(getApplication(), uri)
            val s = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            (s?.toLongOrNull() ?: 0L).coerceAtLeast(0L)
        } finally {
            try {
                r.release()
            } catch (_: Throwable) {
            }
        }
    }
}
