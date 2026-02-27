package com.kuju.minimalarchive.editor.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

class PlayerHolder(context: Context) {

    val player: ExoPlayer = ExoPlayer.Builder(context).build().apply {
        repeatMode = Player.REPEAT_MODE_OFF
        playWhenReady = false
    }

    fun setSource(uri: Uri) {
        val item = MediaItem.fromUri(uri)
        player.setMediaItem(item)
        player.prepare()
    }

    fun release() {
        player.release()
    }
}