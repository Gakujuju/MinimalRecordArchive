package com.kuju.minimalarchive.editor

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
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

    private val _ui = MutableStateFlow(EditorUiState())
    val ui: StateFlow<EditorUiState> = _ui

    private val exporter = VideoExportUseCase()

    fun setSource(uri: Uri) {
        viewModelScope.launch {
            val dur = withContext(Dispatchers.IO) { getDurationMs(uri) }
            val initialClip = Clip(uri = uri, startMs = 0L, endMs = dur, durationMs = dur)

            _ui.value = _ui.value.copy(
                selectedSourceUri = uri,
                sourceDurationMs = dur,
                clips = listOf(initialClip),
                selectedClipIndex = 0,
                errorMessage = null,
                exportMessage = null,
                exportResultUri = null
            )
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
     * トリムは「選択中クリップの範囲内」で行うのが直感的。
     * rangeStartMs / rangeEndMs は “元動画に対する絶対ms” を想定。
     */
    fun updateTrim(rangeStartMs: Long, rangeEndMs: Long) {
        val st = _ui.value
        val idx = st.selectedClipIndex
        if (idx !in st.clips.indices) return
        val clip = st.clips[idx]

        // クリップ内にクランプ（絶対ms）
        val clipMin = min(clip.startMs, clip.endMs)
        val clipMax = max(clip.startMs, clip.endMs)

        // 入力をクリップ範囲内に収める
        var s = rangeStartMs.coerceIn(clipMin, clipMax)
        var e = rangeEndMs.coerceIn(clipMin, clipMax)

        // もし逆転してたら入れ替え
        if (e < s) {
            val tmp = s
            s = e
            e = tmp
        }

        // 長さ最低 1ms を保証（端に張り付くケースの安全策）
        if (e <= s) {
            e = (s + 1L).coerceAtMost(clipMax)
            s = (e - 1L).coerceAtLeast(clipMin)
        }

        // それでも同値になったら何もしない（クリップ長が1ms未満の異常ケース）
        if (e <= s) return

        val newClip = clip.copy(startMs = s, endMs = e)
        val newList = st.clips.toMutableList().apply { this[idx] = newClip }

        _ui.value = st.copy(clips = newList, errorMessage = null)
    }

    fun splitAt(positionMs: Long) {
        val st = _ui.value
        val idx = st.selectedClipIndex
        if (idx !in st.clips.indices) return

        val clip = st.clips[idx]
        val pos = positionMs.coerceIn(clip.startMs, clip.endMs)

        // 端っこでsplitしないための簡易チェック (例: 200ms未満のクリップは作らない)
        val minClipDuration = 200L
        if ((pos - clip.startMs < minClipDuration) || (clip.endMs - pos < minClipDuration)) {
            _ui.value = st.copy(errorMessage = "分割位置が端すぎます（クリップは最低${minClipDuration}ms必要です）")
            return
        }

        val left = clip.copy(startMs = clip.startMs, endMs = pos)
        val right = clip.copy(startMs = pos, endMs = clip.endMs)

        val newList = st.clips.toMutableList().apply {
            removeAt(idx)
            // add(idx, right) -> add(idx, left) で left が idx に残る
            add(idx, right)
            add(idx, left)
        }

        _ui.value = st.copy(
            clips = newList,
            selectedClipIndex = idx, // left を選択した状態にする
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
        if (idx == 0) return // 先頭クリップは上に移動できない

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
        if (idx == st.clips.lastIndex) return // 末尾クリップは下に移動できない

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
        if (st.exporting) return // 多重エクスポート防止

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