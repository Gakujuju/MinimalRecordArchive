package com.kuju.minimalarchive.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import java.nio.ByteBuffer
import kotlin.math.max

object VideoExporter {

    private const val TAG = "VideoExporter"

    private const val MIME_MP4 = "video/mp4"
    private const val MIME_AVC = "video/avc"
    private const val MIME_AAC = "audio/mp4a-latm"
    private const val RELATIVE_PATH_MP4 = "Movies/MinimalRecordArchive"

    data class VideoResult(
        val uri: Uri,
        val width: Int,
        val height: Int,
        val mimeType: String,
        val displayName: String
    )

    /**
     * 現段階：既存動画を「無加工」で出力する
     * - H.264 + AAC の場合：remux（Extractor→Muxer詰め替え）で劣化なし＆高速
     * - それ以外：今は未対応（将来 decode→encode に拡張）
     */
    fun reencodeExistingVideoToMp4(
        context: Context,
        inputVideoUri: Uri,
        displayNameBase: String = "MinimalRecordArchive",
        // 互換用（現段階の remux では未使用）
        videoBitrate: Int? = null,
        audioBitrate: Int = 128_000,
        iFrameIntervalSec: Int = 2
    ): VideoResult {
        val meta = readVideoMeta(context, inputVideoUri)
        val srcWidth = max(16, meta.width)
        val srcHeight = max(16, meta.height)
        val rotation = meta.rotation

        val displayName = buildDisplayName(displayNameBase)
        val outUri = createVideoMediaStoreUri(context, displayName)

        Log.d(TAG, "Output uri=$outUri name=$displayName w=$srcWidth h=$srcHeight rot=$rotation")

        val cr = context.contentResolver

        cr.openFileDescriptor(outUri, "w")?.use { pfd ->
            val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            if (rotation != 0) {
                try { muxer.setOrientationHint(rotation) } catch (_: Throwable) {}
            }

            try {
                // 入力トラックのmimeを確認
                val (inVideoFormat, inAudioFormat) = sniffTrackFormats(context, inputVideoUri)
                val inVideoMime = inVideoFormat?.getString(MediaFormat.KEY_MIME)
                val inAudioMime = inAudioFormat?.getString(MediaFormat.KEY_MIME)

                Log.d(TAG, "Input video mime=$inVideoMime format=$inVideoFormat")
                Log.d(TAG, "Input audio mime=$inAudioMime format=$inAudioFormat")

                // ★まずは remux を優先（あなたのログだと video/avc + audio/mp4a-latm なのでここに入る）
                if (inVideoMime == MIME_AVC && (inAudioMime == null || inAudioMime == MIME_AAC)) {
                    remuxMp4(context, inputVideoUri, muxer)

                    try { muxer.stop() } catch (_: Throwable) {}
                    try { muxer.release() } catch (_: Throwable) {}

                    markMediaStoreItemFinished(context, outUri)

                    return VideoResult(
                        uri = outUri,
                        width = srcWidth,
                        height = srcHeight,
                        mimeType = MIME_MP4,
                        displayName = displayName
                    )
                }

                // 現段階では未対応（必要なら次で拡張）
                throw IllegalArgumentException(
                    "現段階の無加工出力(remux)対象外: video=$inVideoMime audio=$inAudioMime"
                )

            } catch (t: Throwable) {
                Log.e(TAG, "Export failed", t)
                try { muxer.release() } catch (_: Throwable) {}
                try { context.contentResolver.delete(outUri, null, null) } catch (_: Throwable) {}
                throw t
            } finally {
                try { muxer.release() } catch (_: Throwable) {}
            }
        } ?: run {
            try { context.contentResolver.delete(outUri, null, null) } catch (_: Throwable) {}
            throw IllegalStateException("Failed to open output file descriptor for $outUri")
        }
    }

    // -------------------------------------------------------------------------
    // Remux (Extractor -> Muxer)
    // -------------------------------------------------------------------------

    /**
     * 既存トラックをそのまま MP4 に詰め替える（デコード/再エンコードなし）
     * - 画質劣化なし
     * - 4Kでも通りやすい
     */
    private fun remuxMp4(
        context: Context,
        inputUri: Uri,
        muxer: MediaMuxer
    ) {
        val vExt = MediaExtractor()
        val aExt = MediaExtractor()

        try {
            vExt.setDataSource(context, inputUri, null)
            aExt.setDataSource(context, inputUri, null)

            val vTrack = selectTrack(vExt, isVideo = true)
            if (vTrack < 0) throw IllegalStateException("No video track found.")
            vExt.selectTrack(vTrack)
            val vFormat = vExt.getTrackFormat(vTrack)
            val outVideoTrack = muxer.addTrack(vFormat)

            val aTrack = selectTrack(aExt, isVideo = false)
            val outAudioTrack = if (aTrack >= 0) {
                aExt.selectTrack(aTrack)
                val aFormat = aExt.getTrackFormat(aTrack)
                muxer.addTrack(aFormat)
            } else {
                -1
            }

            muxer.start()

            // write video
            writeAllSamples(extractor = vExt, muxer = muxer, muxerTrackIndex = outVideoTrack, format = vFormat)

            // write audio
            if (outAudioTrack >= 0) {
                val aFormat = aExt.getTrackFormat(aTrack)
                writeAllSamples(extractor = aExt, muxer = muxer, muxerTrackIndex = outAudioTrack, format = aFormat)
            }

        } finally {
            try { vExt.release() } catch (_: Throwable) {}
            try { aExt.release() } catch (_: Throwable) {}
        }
    }

    private fun writeAllSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxerTrackIndex: Int,
        format: MediaFormat
    ) {
        val maxSize = format.getIntegerOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
            .coerceIn(64 * 1024, 2 * 1024 * 1024)

        val buffer = ByteBuffer.allocateDirect(maxSize)
        val info = MediaCodec.BufferInfo()

        extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break

            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = extractor.sampleTime

            // ★重要：MediaExtractor.sampleFlags は MediaCodec.BufferInfo.flags と互換ではないので使わない
            // remux では 0 固定でOK（多くの端末で問題なく再生できる）
            info.flags = 0

            buffer.position(0)
            buffer.limit(sampleSize)
            muxer.writeSampleData(muxerTrackIndex, buffer, info)

            extractor.advance()
        }
    }

    // -------------------------------------------------------------------------
    // Track sniff / MediaStore / Meta / Utils
    // -------------------------------------------------------------------------

    private fun sniffTrackFormats(context: Context, uri: Uri): Pair<MediaFormat?, MediaFormat?> {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, uri, null)
            var v: MediaFormat? = null
            var a: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val fmt = ex.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && v == null) v = fmt
                if (mime.startsWith("audio/") && a == null) a = fmt
            }
            Pair(v, a)
        } finally {
            try { ex.release() } catch (_: Throwable) {}
        }
    }

    private data class VideoMeta(
        val width: Int,
        val height: Int,
        val rotation: Int
    )

    private fun readVideoMeta(context: Context, uri: Uri): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            VideoMeta(w, h, rot)
        } catch (_: Throwable) {
            VideoMeta(1280, 720, 0)
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
    }

    private fun buildDisplayName(base: String): String {
        val ts = System.currentTimeMillis()
        return "${base}_${ts}.mp4"
    }

    private fun createVideoMediaStoreUri(context: Context, displayName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, MIME_MP4)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_PATH_MP4)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        return resolver.insert(collection, values)
            ?: throw IllegalStateException("Failed to insert into MediaStore.")
    }

    private fun markMediaStoreItemFinished(context: Context, uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            try { context.contentResolver.update(uri, values, null, null) } catch (_: Throwable) {}
        }
    }

    private fun selectTrack(extractor: MediaExtractor, isVideo: Boolean): Int {
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (isVideo && mime.startsWith("video/")) return i
            if (!isVideo && mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, def: Int): Int {
        return try { getInteger(key) } catch (_: Throwable) { def }
    }
}