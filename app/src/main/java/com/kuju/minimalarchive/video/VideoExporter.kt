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
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.max

@UnstableApi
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

            var success = false
            try {
                val (inVideoFormat, inAudioFormat) = sniffTrackFormats(context, inputVideoUri)
                val inVideoMime = inVideoFormat?.getString(MediaFormat.KEY_MIME)
                val inAudioMime = inAudioFormat?.getString(MediaFormat.KEY_MIME)

                Log.d(TAG, "Input video mime=$inVideoMime format=$inVideoFormat")
                Log.d(TAG, "Input audio mime=$inAudioMime format=$inAudioFormat")

                if (inVideoMime == MIME_AVC && (inAudioMime == null || inAudioMime == MIME_AAC)) {
                    remuxMp4(context, inputVideoUri, muxer)

                    try { muxer.stop() } catch (_: Throwable) {}
                    success = true

                    markMediaStoreItemFinished(context, outUri)

                    return VideoResult(
                        uri = outUri,
                        width = srcWidth,
                        height = srcHeight,
                        mimeType = MIME_MP4,
                        displayName = displayName
                    )
                }

                throw IllegalArgumentException(
                    "現段階の無加工出力(remux)対象外: video=$inVideoMime audio=$inAudioMime"
                )

            } catch (t: Throwable) {
                Log.e(TAG, "Export failed", t)
                throw t
            } finally {
                try { muxer.release() } catch (_: Throwable) {}
                if (!success) {
                    try { context.contentResolver.delete(outUri, null, null) } catch (_: Throwable) {}
                }
            }
        } ?: run {
            try { context.contentResolver.delete(outUri, null, null) } catch (_: Throwable) {}
            throw IllegalStateException("Failed to open output file descriptor for $outUri")
        }
    }

    // -------------------------------------------------------------------------
    // Remux (Extractor -> Muxer)
    // -------------------------------------------------------------------------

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

            writeAllSamples(vExt, muxer, outVideoTrack, vFormat)

            if (outAudioTrack >= 0) {
                val aFormat = aExt.getTrackFormat(aTrack)
                writeAllSamples(aExt, muxer, outAudioTrack, aFormat)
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
            info.flags = 0

            buffer.position(0)
            buffer.limit(sampleSize)
            muxer.writeSampleData(muxerTrackIndex, buffer, info)

            extractor.advance()
        }
    }

    // -------------------------------------------------------------------------
    // 1080p Re-encode (Media3 Transformer)
    // -------------------------------------------------------------------------

    data class TranscodeOptions(
        val targetHeight: Int = 1080,
        val targetFps: Int = 30
    )

    /**
     * 1080p固定で再エンコード（フィルターなし）
     *
     * - Listener(onCompleted/onError) で完了判定（progressが取れなくなる端末差分に強くする）
     * - 1080p化は Presentation.createForHeight() で実施
     */
    suspend fun exportMp4Reencode1080p(
        context: Context,
        inputUri: Uri,
        options: TranscodeOptions = TranscodeOptions(),
        onProgress: (Float) -> Unit = {}
    ): VideoResult {
        val meta = readVideoMeta(context, inputUri)
        val srcWidth = max(16, meta.width)
        val srcHeight = max(16, meta.height)
        val rotation = meta.rotation

        val displayName = buildDisplayName("MinimalRecordArchive")
        val outUri = createVideoMediaStoreUri(context, displayName)

        val tempFile = File.createTempFile("mra_export_", ".mp4", context.cacheDir)

        Log.d(TAG, "Reencode1080p: in=$inputUri out=$outUri temp=${tempFile.absolutePath} src=${srcWidth}x${srcHeight} rot=$rotation")

        try {
            val mediaItem = MediaItem.fromUri(inputUri)

            // 1080p化（高さ基準）
            val presentation = Presentation.createForHeight(options.targetHeight)
            val effects = Effects(
                /* audioProcessors = */ emptyList(),
                /* videoEffects    = */ listOf(presentation)
            )

            val edited = EditedMediaItem.Builder(mediaItem)
                .setEffects(effects)
                .setFrameRate(options.targetFps)
                .build()

            val completed = CompletableDeferred<ExportResult>()
            val failed = CompletableDeferred<Throwable>()

            val transformer = withContext(Dispatchers.Main) {
                Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            Log.d(TAG, "Transformer completed: $exportResult")
                            if (!completed.isCompleted) completed.complete(exportResult)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            Log.e(TAG, "Transformer error: $exportResult", exportException)
                            if (!failed.isCompleted) failed.complete(exportException)
                        }
                    })
                    .build()
            }

            awaitTransformer(transformer, edited, tempFile.absolutePath, completed, failed, onProgress)

            copyFileToMediaStore(context, tempFile, outUri)
            markMediaStoreItemFinished(context, outUri)

            return VideoResult(
                uri = outUri,
                width = srcWidth,   // 表示用は元メタ（必要なら「出力のメタ読み直し」に変える）
                height = srcHeight,
                mimeType = MIME_MP4,
                displayName = displayName
            )

        } catch (t: Throwable) {
            Log.e(TAG, "Reencode1080p failed", t)
            try { context.contentResolver.delete(outUri, null, null) } catch (_: Throwable) {}
            throw t
        } finally {
            try { tempFile.delete() } catch (_: Throwable) {}
        }
    }

    /**
     * 再エンコードなしの動画トリミング機能
     *
     * MediaExtractor と MediaMuxer を使用し、指定された開始/終了ミリ秒に基づいて
     * 映像トラックと音声トラックをそのままコピーして新しい動画ファイルを作成します。
     *
     * @param context Context
     * @param inputVideoUri トリミングする入力動画の Uri
     * @param startMs トリミングの開始ミリ秒
     * @param endMs トリミングの終了ミリ秒
     * @return トリミングされた動画の MediaStore Uri
     * @throws IllegalArgumentException 無効なトリミング範囲が指定された場合
     * @throws IllegalStateException MediaStore へのファイルのオープンまたは書き込みに失敗した場合、
     *                               または入力動画にトラックが見つからなかった場合
     */
    fun trimVideo(
        context: Context,
        inputVideoUri: Uri,
        startMs: Long,
        endMs: Long
    ): Uri {
        val startUs = startMs * 1000L
        val endUs = endMs * 1000L

        // Safety check for start and end times
        if (startMs < 0 || endMs < 0 || startMs >= endMs) {
            throw IllegalArgumentException("Invalid trimming range: startMs=$startMs, endMs=$endMs")
        }

        val displayName = buildDisplayName("Trimmed")
        val outUri = createVideoMediaStoreUri(context, displayName)

        Log.d(TAG, "Trimmed video output uri=$outUri name=$displayName startMs=$startMs endMs=$endMs")

        val cr = context.contentResolver
        var success = false

        cr.openFileDescriptor(outUri, "w")?.use { pfd ->
            val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            // Read original video metadata for rotation
            val meta = readVideoMeta(context, inputVideoUri)
            val rotation = meta.rotation
            if (rotation != 0) {
                try { muxer.setOrientationHint(rotation) } catch (_: Throwable) {}
            }

            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()

            try {
                videoExtractor.setDataSource(context, inputVideoUri, null)
                audioExtractor.setDataSource(context, inputVideoUri, null)

                val muxerTrackIndices = mutableMapOf<Int, Int>() // Map from extractor track index to muxer track index

                // Video Track setup
                val videoTrackSourceIndex = selectTrack(videoExtractor, isVideo = true)
                if (videoTrackSourceIndex >= 0) {
                    videoExtractor.selectTrack(videoTrackSourceIndex)
                    val videoFormat = videoExtractor.getTrackFormat(videoTrackSourceIndex)
                    val muxerVideoTrackIndex = muxer.addTrack(videoFormat)
                    muxerTrackIndices[videoTrackSourceIndex] = muxerVideoTrackIndex
                    Log.d(TAG, "Added video track from source index $videoTrackSourceIndex: $videoFormat to muxer index $muxerVideoTrackIndex")
                } else {
                    Log.w(TAG, "No video track found in input.")
                }

                // Audio Track setup
                val audioTrackSourceIndex = selectTrack(audioExtractor, isVideo = false)
                if (audioTrackSourceIndex >= 0) {
                    audioExtractor.selectTrack(audioTrackSourceIndex)
                    val audioFormat = audioExtractor.getTrackFormat(audioTrackSourceIndex)
                    val muxerAudioTrackIndex = muxer.addTrack(audioFormat)
                    muxerTrackIndices[audioTrackSourceIndex] = muxerAudioTrackIndex
                    Log.d(TAG, "Added audio track from source index $audioTrackSourceIndex: $audioFormat to muxer index $muxerAudioTrackIndex")
                } else {
                    Log.w(TAG, "No audio track found in input.")
                }

                if (muxerTrackIndices.isEmpty()) {
                    throw IllegalStateException("No video or audio tracks found in the input video for trimming.")
                }

                muxer.start()

                // Write video samples
                if (videoTrackSourceIndex >= 0) {
                    val muxerVideoTrack = muxerTrackIndices[videoTrackSourceIndex] ?: throw IllegalStateException("Muxer video track index not found for source track $videoTrackSourceIndex.")
                    writeTrackSamples(videoExtractor, muxer, muxerVideoTrack, videoExtractor.getTrackFormat(videoTrackSourceIndex), startUs, endUs)
                }

                // Write audio samples
                if (audioTrackSourceIndex >= 0) {
                    val muxerAudioTrack = muxerTrackIndices[audioTrackSourceIndex] ?: throw IllegalStateException("Muxer audio track index not found for source track $audioTrackSourceIndex.")
                    writeTrackSamples(audioExtractor, muxer, muxerAudioTrack, audioExtractor.getTrackFormat(audioTrackSourceIndex), startUs, endUs)
                }

                try { muxer.stop() } catch (_: Throwable) {}
                success = true
                markMediaStoreItemFinished(context, outUri)
                return outUri

            } catch (t: Throwable) {
                Log.e(TAG, "Trimming failed for $inputVideoUri", t)
                throw t
            } finally {
                // Ensure all resources are released
                try { videoExtractor.release() } catch (_: Throwable) {}
                try { audioExtractor.release() } catch (_: Throwable) {}
                try { muxer.release() } catch (_: Throwable) {}
                if (!success) {
                    // Delete the partially created MediaStore item if export failed
                    try { context.contentResolver.delete(outUri, null, null) } catch (_: Throwable) {}
                }
            }
        } ?: run {
            // This happens if openFileDescriptor returns null, meaning we couldn't create the file.
            // In this case, there's no MediaStore item to delete yet unless it was inserted but opening failed.
            // The createVideoMediaStoreUri method inserts and sets IS_PENDING, so if this run block is hit,
            // it means insertion succeeded but file descriptor opening failed. We should still try to delete it.
            try { context.contentResolver.delete(outUri, null, null) } catch (_: Throwable) {}
            throw IllegalStateException("Failed to open output file descriptor for $outUri")
        }
    }

    private suspend fun awaitTransformer(
        transformer: Transformer,
        editedMediaItem: EditedMediaItem,
        outputPath: String,
        completed: CompletableDeferred<ExportResult>,
        failed: CompletableDeferred<Throwable>,
        onProgress: (Float) -> Unit
    ) {
        withContext(Dispatchers.Main) {
            transformer.start(editedMediaItem, outputPath)
        }

        val holder = ProgressHolder()
        val startMs = System.currentTimeMillis()
        val timeoutMs = 20 * 60 * 1000L // 20分（4K→1080pでも詰まらないように長め）

        while (true) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                withContext(Dispatchers.Main) { transformer.cancel() }
                throw kotlinx.coroutines.CancellationException("Transformer cancelled")
            }

            if (System.currentTimeMillis() - startMs > timeoutMs) {
                withContext(Dispatchers.Main) { transformer.cancel() }
                throw IllegalStateException("Transformer timeout (${timeoutMs}ms)")
            }

            if (failed.isCompleted) {
                throw failed.getCompleted()
            }

            if (completed.isCompleted) {
                return
            }

            val state = withContext(Dispatchers.Main) { transformer.getProgress(holder) }
            if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                val p = (holder.progress / 100f).coerceIn(0f, 1f)
                onProgress(p)
            }

            delay(500)
        }
    }

    private fun writeTrackSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxerTrackIndex: Int,
        format: MediaFormat,
        startUs: Long,
        endUs: Long
    ) {
        val maxSize = format.getIntegerOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
            .coerceIn(64 * 1024, 2 * 1024 * 1024)

        val buffer = ByteBuffer.allocateDirect(maxSize)
        val info = MediaCodec.BufferInfo()

        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break // End of stream

            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = extractor.sampleTime

            // Map MediaExtractor flags to MediaCodec flags
            info.flags = 0
            if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                info.flags = info.flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
            }
            // Other flags like ENCRYPTED, PARTIAL_FRAME are usually not directly passed to muxer this way.
            // MediaMuxer.writeSampleData expects MediaCodec.BufferInfo flags.

            if (info.presentationTimeUs >= endUs) {
                Log.d(TAG, "Stopping track copy at ${info.presentationTimeUs}us (endUs=$endUs)")
                break // Reached or exceeded end time
            }

            buffer.position(0)
            buffer.limit(sampleSize)
            muxer.writeSampleData(muxerTrackIndex, buffer, info)

            extractor.advance()
        }
    }

    private fun copyFileToMediaStore(context: Context, src: File, dstUri: Uri) {
        context.contentResolver.openFileDescriptor(dstUri, "w")?.use { pfd ->
            FileInputStream(src).use { fin ->
                FileOutputStream(pfd.fileDescriptor).use { fout ->
                    fin.copyTo(fout)
                    fout.flush()
                }
            }
        } ?: throw IllegalStateException("Failed to open output file descriptor for $dstUri")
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