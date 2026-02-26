package com.kuju.minimalarchive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.kuju.minimalarchive.ui.VideoEditScreen
import com.kuju.minimalarchive.ui.theme.MinimalRecordArchiveTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        setContent {
            MinimalRecordArchiveTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    VideoEditScreen()
                }
            }
        }
    }
}