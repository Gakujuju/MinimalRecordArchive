package com.kuju.minimalarchive.ui

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

private const val TAG = "VideoEditScreen"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoEditScreen(
    modifier: Modifier = Modifier,
    title: String = "MinimalRecordArchive",
    onPickVideo: () -> Unit = {},
    onExport: () -> Unit = {},
    viewModel: VideoEditViewModel
) {
    // ViewModelからのUI状態を収集。RangeSliderの状態は全てここから算出する。
    val uiState by viewModel.uiState.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onPickVideo,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.FolderOpen,
                        contentDescription = "Pick",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("Pick")
                }

                Button(
                    onClick = onExport,
                    enabled = !uiState.isProcessing,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors()
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = "Export",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(if (uiState.isProcessing) "Exporting..." else "Export")
                }
            }

            HorizontalDivider()

            Text(
                text = "Selected: " + (uiState.selectedVideoUri?.lastPathSegment ?: "None"),
                style = MaterialTheme.typography.bodyMedium
            )

            // selectedIndex は委譲プロパティなので、スマートキャストを効かせるためにローカル変数に受ける
            val selectedIdx = uiState.selectedIndex
            // 動画が選択されており、選択中のクリップが存在する場合のみトリムUIを表示
            if (uiState.selectedVideoUri != null && selectedIdx != null && selectedIdx in uiState.clips.indices) {
                val clip = uiState.clips[selectedIdx]

                // --- ここから新設計 ---
                val STEP_MS = VideoEditViewModel.STEP_MS

                // RangeSliderの基準となるベースの長さを算出 (非破壊トリムの全範囲)
                val baseLen = clip.baseLenMs

                // 全体のステップ数を計算
                val maxStep = if (STEP_MS > 0) baseLen / STEP_MS else 0L

                // 現在のトリム位置をベース範囲に対する相対値(ms)で算出
                val relStartMs = (clip.startMs - clip.baseStartMs).coerceIn(0L, baseLen)
                val relEndMs = (clip.endMs - clip.baseStartMs).coerceIn(0L, baseLen)

                // 現在のトリム位置をステップに変換
                val startStep = if (STEP_MS > 0) relStartMs.toFloat() / STEP_MS else 0f
                val endStep = if (STEP_MS > 0) relEndMs.toFloat() / STEP_MS else 0f

                Log.d(TAG, "[UI] RECOMPOSITION: baseLen=$baseLen, STEP_MS=$STEP_MS, maxStep=$maxStep")
                Log.d(TAG, "[UI] RECOMPOSITION: relStartMs=$relStartMs, relEndMs=$relEndMs")
                Log.d(TAG, "[UI] RECOMPOSITION: startStep=$startStep, endStep=$endStep")


                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "IN (abs): ${clip.startMs}ms",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = "OUT (abs): ${clip.endMs}ms",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                // RangeSlider の value はステップ化された値を使用
                // valueRange は全体のステップ数
                RangeSlider(
                    value = startStep..endStep,
                    valueRange = 0f..(maxStep.toFloat()),
                    onValueChange = { range ->
                        // Sliderから来る値はステップ
                        val stepStart = range.start
                        val stepEnd = range.endInclusive

                        // ステップをmsに変換してVMに渡す
                        val vmStartMs = (stepStart * STEP_MS).roundToLong()
                        val vmEndMs = (stepEnd * STEP_MS).roundToLong()

                        Log.d(TAG, "[UI] onValueChange: stepStart=$stepStart, stepEnd=$stepEnd")
                        Log.d(TAG, "[UI] onValueChange: VM <- vmStartMs=$vmStartMs, vmEndMs=$vmEndMs")

                        viewModel.updateTrim(vmStartMs, vmEndMs)
                    },
                    // ステップ数をSliderの内部Stepsに設定することで、正確に量子化される
                    steps = if (maxStep > 1) (maxStep - 1).toInt() else 0
                )
            } else {
                // 動画が選択されていない、またはクリップがない場合の表示
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Pos:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = "00:00", // 初期値またはダミー
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }

            HorizontalDivider()

            Text(
                text = "Progress:",
                style = MaterialTheme.typography.bodyMedium
            )

            // progress も委譲プロパティなので、スマートキャストを効かせるためにローカル変数に受ける
            val currentProgress = uiState.progress
            Text(
                text = when (currentProgress) {
                    null -> if (uiState.isProcessing) "Working..." else "-"
                    else -> "${(currentProgress * 100f).toInt()}%"
                },
                style = MaterialTheme.typography.titleMedium
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text = "※この画面は仮UIです。EditorScreenへ統合するならルーティング整理してOK。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
