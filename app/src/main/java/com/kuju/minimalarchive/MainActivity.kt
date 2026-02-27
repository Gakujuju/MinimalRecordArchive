package com.kuju.minimalarchive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.kuju.minimalarchive.editor.EditorScreen
import com.kuju.minimalarchive.ui.theme.MinimalRecordArchiveTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MinimalRecordArchiveTheme {
                EditorScreen()
            }
        }
    }
}