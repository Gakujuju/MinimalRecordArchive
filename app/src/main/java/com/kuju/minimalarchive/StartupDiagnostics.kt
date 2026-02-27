package com.kuju.minimalarchive

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object StartupDiagnostics {
    private const val TAG = "StartupDiag"
    private const val FILE_NAME = "startup_diag.txt"

    private fun nowStr(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return fmt.format(Date())
    }

    fun mark(context: Context, label: String) {
        val line = "${nowStr()} | +${SystemClock.uptimeMillis()}ms | $label"
        Log.d(TAG, line)
        runCatching {
            File(context.filesDir, FILE_NAME).appendText(line + "\n")
        }.onFailure {
            Log.w(TAG, "appendToFile failed: ${it.message}")
        }
    }

    fun filePath(context: Context): String =
        File(context.filesDir, FILE_NAME).absolutePath
}