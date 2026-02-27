package com.kuju.minimalarchive.editor

import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.ui.PlayerView
import com.kuju.minimalarchive.editor.player.PlayerHolder
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "TrimDbg"

// ステップ化（Float誤差を実害ゼロへ）
private const val STEP_MS = 33L
private const val MIN_TRIM_MS = 200L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(vm: EditorViewModel = viewModel()) {
    val ctx = LocalContext.current
    val state by vm.ui.collectAsState()

    val playerHolder = remember { PlayerHolder(ctx) }
    DisposableEffect(Unit) { onDispose { playerHolder.release() } }

    LaunchedEffect(Unit) {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            playerHolder.player.setAudioAttributes(attrs, /* handleAudioFocus= */ true)
            playerHolder.player.volume = 1f
            playerHolder.player.playWhenReady = false
        } catch (_: Throwable) {
        }
    }

    val openVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val flags =
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                ctx.contentResolver.takePersistableUriPermission(uri, flags)
            } catch (_: Throwable) {
            }
            vm.setSource(uri)
            playerHolder.setSource(uri)
        }
    }

    LaunchedEffect(state.selectedClipIndex, state.clips) {
        val idx = state.selectedClipIndex
        if (idx in state.clips.indices) {
            val clip = state.clips[idx]
            playerHolder.setSource(clip.uri)
            playerHolder.player.seekTo(clip.startMs)
            playerHolder.player.pause()
            vm.setPlaying(false)
            vm.setPlayerPosition(clip.startMs)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val p = playerHolder.player
            vm.setPlayerPosition(p.currentPosition.coerceAtLeast(0L))
            vm.setPlaying(p.isPlaying)
            delay(200)
        }
    }

    LaunchedEffect(state.isPlaying, state.selectedClipIndex, state.clips, state.playerPositionMs) {
        val idx = state.selectedClipIndex
        if (!state.isPlaying) return@LaunchedEffect
        if (idx !in state.clips.indices) return@LaunchedEffect
        val clip = state.clips[idx]
        val pos = state.playerPositionMs
        if (pos >= clip.endMs) {
            playerHolder.player.seekTo(clip.startMs)
        }
    }

    var confirmDelete by remember { mutableStateOf(false) }

    val idx = state.selectedClipIndex
    val selectedClip = if (idx in state.clips.indices) state.clips[idx] else null

    Scaffold(
        topBar = { TopAppBar(title = { Text("MinimalRecordArchive - Editor") }) },
        bottomBar = {
            EditorBottomBar(
                hasSelection = selectedClip != null,
                isPlaying = state.isPlaying,
                isExporting = state.exporting,
                exportProgress01 = state.exportProgress,
                onTogglePlay = {
                    val p = playerHolder.player
                    if (p.isPlaying) p.pause() else p.play()
                },
                onSplit = { vm.splitAt(state.playerPositionMs) },
                onDelete = { confirmDelete = true },
                onMoveUp = { vm.moveSelectedUp() },
                onMoveDown = { vm.moveSelectedDown() },
                onExport = { vm.export() }
            )
        }
    ) { pad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { openVideoLauncher.launch(arrayOf("video/*")) },
                        enabled = !state.exporting
                    ) {
                        Text("既存動画を選択")
                    }

                    Spacer(Modifier.width(8.dp))

                    Text(
                        text = "source:",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                val srcText = state.selectedSourceUri?.toString() ?: "(未選択)"
                Text(
                    text = srcText,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            item {
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp),
                    factory = { context ->
                        PlayerView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            player = playerHolder.player
                            useController = true
                        }
                    },
                    update = { pv ->
                        pv.player = playerHolder.player
                    }
                )

                Spacer(Modifier.height(6.dp))
                Text(
                    text = "pos: ${formatMs(state.playerPositionMs)}",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("トリム（選択中クリップ）")

                        if (selectedClip == null) {
                            Text("クリップ未選択")
                        } else {
                            // base範囲が“伸縮できる上限”
                            val baseStart = min(selectedClip.baseStartMs, selectedClip.baseEndMs)
                            val baseEnd = max(selectedClip.baseStartMs, selectedClip.baseEndMs)
                            val baseLen = max(0L, baseEnd - baseStart)

                            // 現在トリム範囲を相対化（0..baseLen）
                            val relStartMs = (min(selectedClip.startMs, selectedClip.endMs) - baseStart).coerceIn(0L, baseLen)
                            val relEndMs = (max(selectedClip.startMs, selectedClip.endMs) - baseStart).coerceIn(0L, baseLen)

                            // steps 設計
                            val maxStep = max(1, (baseLen / STEP_MS).toInt())
                            val minLenSteps = max(1, ((MIN_TRIM_MS + STEP_MS - 1L) / STEP_MS).toInt())

                            fun snapStep(v: Float): Int = v.roundToInt().coerceIn(0, maxStep)
                            fun stepToMs(step: Int): Long {
                                // 端まで行った時は baseLen ぴったりに吸着（余りを吸収）
                                return if (step >= maxStep) baseLen else step.toLong() * STEP_MS
                            }

                            val initialStepStart = snapStep((relStartMs / STEP_MS.toFloat()))
                            val initialStepEnd = snapStep((relEndMs / STEP_MS.toFloat())).coerceAtLeast(initialStepStart + minLenSteps)

                            var rsSteps by remember(selectedClip.baseStartMs, selectedClip.baseEndMs, selectedClip.startMs, selectedClip.endMs) {
                                mutableStateOf(initialStepStart.toFloat()..initialStepEnd.toFloat())
                            }

                            // UIログ（必須）
                            LaunchedEffect(baseLen, maxStep) {
                                Log.d(TAG, "[UI] baseLen=$baseLen STEP_MS=$STEP_MS maxStep=$maxStep minLenSteps=$minLenSteps")
                            }

                            RangeSlider(
                                value = rsSteps,
                                valueRange = 0f..maxStep.toFloat(),
                                onValueChange = { new ->
                                    var s = snapStep(new.start)
                                    var e = snapStep(new.endInclusive)

                                    if (e < s) {
                                        val tmp = s
                                        s = e
                                        e = tmp
                                    }

                                    if (e - s < minLenSteps) {
                                        e = (s + minLenSteps).coerceAtMost(maxStep)
                                        if (e - s < minLenSteps) {
                                            s = (e - minLenSteps).coerceAtLeast(0)
                                        }
                                    }

                                    rsSteps = s.toFloat()..e.toFloat()
                                },
                                onValueChangeFinished = {
                                    val stepStart = snapStep(rsSteps.start)
                                    val stepEnd = snapStep(rsSteps.endInclusive)

                                    val newRelStart = stepToMs(stepStart)
                                    val newRelEnd = stepToMs(stepEnd)

                                    Log.d(
                                        TAG,
                                        "[UI] relStartMs=$relStartMs relEndMs=$relEndMs stepStart=$stepStart stepEnd=$stepEnd -> VM relativeStartMs=$newRelStart relativeEndMs=$newRelEnd"
                                    )

                                    vm.updateTrim(
                                        relativeStartMs = newRelStart,
                                        relativeEndMs = newRelEnd
                                    )

                                    val newAbsStart = baseStart + newRelStart
                                    playerHolder.player.seekTo(newAbsStart)
                                }
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("BASE: ${formatMs(baseStart)} - ${formatMs(baseEnd)}")
                                Text("LEN: ${formatMs(baseLen)}")
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("IN: ${formatMs(selectedClip.startMs)}")
                                Text("OUT: ${formatMs(selectedClip.endMs)}")
                                Text("TRIM: ${formatMs(max(0L, selectedClip.endMs - selectedClip.startMs))}")
                            }

                            Divider()

                            Text(
                                text = "※ steps化（STEP_MS=$STEP_MS）＋base範囲基準で非破壊トリム。何度でも伸縮できます。",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("クリップ一覧")
                        Spacer(Modifier.height(8.dp))

                        if (state.clips.isEmpty()) {
                            Text("クリップがありません")
                        }
                    }
                }
            }

            itemsIndexed(state.clips) { i, c ->
                val selected = i == state.selectedClipIndex
                OutlinedCard(
                    onClick = { vm.selectClip(i) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Clip #$i  ${formatMs(c.startMs)} - ${formatMs(c.endMs)}")
                        Text("base: ${formatMs(c.baseStartMs)} - ${formatMs(c.baseEndMs)}", style = MaterialTheme.typography.bodySmall)
                        Text("uri: ${c.uri}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Export")

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (state.exporting) "書き出し中…" else "待機中",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.width(12.dp))
                            if (state.exporting) {
                                LinearProgressIndicator(
                                    progress = { state.exportProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        state.exportMessage?.let { Text(it) }
                        state.exportResultUri?.let { Text("出力: $it") }
                        state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }

                Spacer(Modifier.height(90.dp))
            }
        }
    }

    ConfirmDeleteDialog(
        open = confirmDelete,
        onDismiss = { confirmDelete = false },
        onConfirm = {
            confirmDelete = false
            vm.deleteSelectedClip()
        }
    )
}

@Composable
private fun EditorBottomBar(
    hasSelection: Boolean,
    isPlaying: Boolean,
    isExporting: Boolean,
    exportProgress01: Float,
    onTogglePlay: () -> Unit,
    onSplit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onExport: () -> Unit
) {
    Surface(tonalElevation = 3.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            if (isExporting) {
                LinearProgressIndicator(
                    progress = { exportProgress01.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    enabled = hasSelection && !isExporting,
                    onClick = onTogglePlay,
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text(if (isPlaying) "停止" else "再生")
                }

                OutlinedButton(
                    enabled = hasSelection && !isExporting,
                    onClick = onSplit,
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("Split")
                }

                OutlinedButton(
                    enabled = hasSelection && !isExporting,
                    onClick = onDelete,
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("削除")
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    enabled = hasSelection && !isExporting,
                    onClick = onMoveUp,
                    modifier = Modifier.weight(1f).height(44.dp)
                ) { Text("↑") }

                OutlinedButton(
                    enabled = hasSelection && !isExporting,
                    onClick = onMoveDown,
                    modifier = Modifier.weight(1f).height(44.dp)
                ) { Text("↓") }

                Button(
                    enabled = !isExporting,
                    onClick = onExport,
                    modifier = Modifier.width(200.dp).height(44.dp)
                ) {
                    Text(if (isExporting) "Exporting…" else "Export MP4")
                }
            }
        }
    }
}

@Composable
private fun ConfirmDeleteDialog(
    open: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    if (!open) return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("削除しますか？") },
        text = { Text("この操作は元に戻せません。") },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("削除") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("キャンセル") }
        }
    )
}

private fun formatMs(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = (safe / 1000L).toInt()
    val m = totalSec / 60
    val s = totalSec % 60
    return "%02d:%02d".format(m, s)
}
