package com.kuju.minimalarchive.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun VideoEditScreen(
    vm: VideoEditViewModel = viewModel()
) {
    val context = LocalContext.current
    val st by vm.uiState.collectAsState()

    val pickVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            // ★重要：SAFの読み取り権限を永続化（Downloads provider等で必要になりがち）
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // 端末/提供元によっては persist 不可な場合もあるので無視して続行
            } catch (_: Throwable) {
                // ここで落とさない
            }
        }
        vm.setVideoUri(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "MinimalRecordArchive - 既存動画 再エンコード",
            style = MaterialTheme.typography.titleMedium
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { pickVideoLauncher.launch(arrayOf("video/*")) }) {
                Text("動画を選択")
            }
            Button(
                onClick = { vm.exportReencode() },
                enabled = (st.videoUri != null && !st.isExporting)
            ) {
                Text(if (st.isExporting) "Export中..." else "Export（無加工再エンコード）")
            }
        }

        Text("選択動画: ${st.videoUri ?: "-"}")

        if (st.lastExportedUri != null) {
            Text("書き出し完了: ${st.lastExportedUri}")
            Text("保存先: Movies/MinimalRecordArchive")
        }

        if (st.error != null) {
            Text("エラー: ${st.error}", color = MaterialTheme.colorScheme.error)
        }

        HorizontalDivider()

        Text(
            "次の段階：この Surface パスにフィルタ（モノクロ/セピア/フィルム）を挟む",
            style = MaterialTheme.typography.bodyMedium
        )
    }
}