package com.kuju.minimalarchive.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kuju.minimalarchive.video.VideoExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class VideoEditViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        private const val TAG = "VideoEditViewModel"
    }

    data class UiState(
        val videoUri: Uri? = null,
        val isExporting: Boolean = false,
        val lastExportedUri: Uri? = null,
        val error: String? = null
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState

    fun setVideoUri(uri: Uri?) {
        _uiState.value = _uiState.value.copy(videoUri = uri, error = null, lastExportedUri = null)
    }

    fun exportReencode() {
        val uri = _uiState.value.videoUri ?: run {
            _uiState.value = _uiState.value.copy(error = "動画が選択されていません")
            return
        }
        if (_uiState.value.isExporting) return

        _uiState.value = _uiState.value.copy(isExporting = true, error = null, lastExportedUri = null)

        viewModelScope.launch(Dispatchers.Default) {
            try {
                val res = VideoExporter.reencodeExistingVideoToMp4(
                    context = getApplication(),
                    inputVideoUri = uri,
                    displayNameBase = "MinimalRecordArchive"
                )
                _uiState.value = _uiState.value.copy(
                    isExporting = false,
                    lastExportedUri = res.uri,
                    error = null
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Export failed", t)
                val msg = buildString {
                    append(t::class.java.simpleName)
                    val m = t.message
                    if (!m.isNullOrBlank()) {
                        append(": ")
                        append(m)
                    }
                }
                _uiState.value = _uiState.value.copy(
                    isExporting = false,
                    error = msg
                )
            }
        }
    }
}