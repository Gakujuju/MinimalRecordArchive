package com.kuju.minimalarchive.editor.export

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.kuju.minimalarchive.editor.model.Clip
import java.nio.ByteBuffer
import kotlin.math.max

class VideoExportUseCase {

    data class ExportResult(val outputUri: Uri)

    /**
     * クリップ配列を順に連結して MP4 を生成する（基本：再エンコードなし remux / trim）
     * - 各クリップは同じコーデック/フォーマット（少なくともMuxerに入れられる形式）である必要がある
     * - seekはキーフレームに寄る可能性あり
     */
    fun export(
        context: Context,
        clips: List<Clip>,
        onProgress: (Float) -> Unit
    ): ExportResult {
        require(clips.isNotEmpty()) { "No clips." }

        val totalMs = clips.sumOf { max(0L, it.endMs - it.startMs) }
        require(totalMs > 0L) { "Total duration is 0." }

        val outUri = MediaStoreSaver.createVideoOutputUri(
            context = context,
            displayName = "MinimalRecordArchive_${System.currentTimeMillis()}.mp4"
        )

        val pfd = context.contentResolver.openFileDescriptor(outUri, "w")
            ?: throw IllegalStateException("Failed to open output FD.")

        pfd.use { fd ->
            val muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var videoTrackIndex = -1
            var audioTrackIndex = -1
            var muxerStarted = false

            // 1) 先頭クリップからトラック情報を決める（全クリップで一致前提）
            val refInfo = readTrackInfo(clips.first().uri, context) // ClipではなくUriを渡す
            val refVideo = refInfo.videoFormat
            val refAudio = refInfo.audioFormat

            if (refVideo == null && refAudio == null) {
                muxer.release()
                throw IllegalStateException("No audio/video track found in source.")
            }

            if (refVideo != null) videoTrackIndex = muxer.addTrack(refVideo)
            if (refAudio != null) audioTrackIndex = muxer.addTrack(refAudio)

            muxer.start()
            muxerStarted = true

            val bufferSize = calcMaxInputSize(refVideo, refAudio)
            val buffer = ByteBuffer.allocateDirect(bufferSize)
            val info = MediaCodec.BufferInfo()

            var writtenUsOffset = 0L
            var writtenMsSoFar = 0L

            try {
                clips.forEachIndexed { idx, clip ->
                    val ti = readTrackInfo(clip.uri, context) // ClipではなくUriを渡す

                    // フォーマット一致チェック（最低限：mime一致）
                    ensureCompatible(refVideo, ti.videoFormat, "video", idx)
                    ensureCompatible(refAudio, ti.audioFormat, "audio", idx)

                    // video
                    if (refVideo != null && ti.videoTrack >= 0) {
                        writeOneTrack(
                            context = context,
                            clip = clip,
                            trackType = TrackType.VIDEO,
                            trackIndexInSource = ti.videoTrack,
                            muxer = muxer,
                            muxerTrackIndex = videoTrackIndex,
                            buffer = buffer,
                            info = info,
                            outOffsetUs = writtenUsOffset,
                            onWrittenMs = { deltaMs ->
                                writtenMsSoFar += deltaMs
                                onProgress((writtenMsSoFar.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f))
                            }
                        )
                    }

                    // audio
                    if (refAudio != null && ti.audioTrack >= 0) {
                        writeOneTrack(
                            context = context,
                            clip = clip,
                            trackType = TrackType.AUDIO,
                            trackIndexInSource = ti.audioTrack,
                            muxer = muxer,
                            muxerTrackIndex = audioTrackIndex,
                            buffer = buffer,
                            info = info,
                            outOffsetUs = writtenUsOffset,
                            onWrittenMs = { deltaMs ->
                                // audio側でも進捗を動かすと二重計上になるので、ここは無視
                            }
                        )
                    }

                    // 次クリップへ：映像の長さ基準でタイムオフセットを進める
                    val clipMs = max(0L, clip.endMs - clip.startMs)
                    writtenUsOffset += clipMs * 1000L
                    // ループの最後に100%にすることを考慮し、ここでは onProgressを呼ばない
                    // onProgress((writtenMsSoFar.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f))
                }

                onProgress(1f) // 最終的に100%にする
            } finally {
                if (muxerStarted) {
                    try { muxer.stop() } catch (_: Throwable) {}
                }
                try { muxer.release() } catch (_: Throwable) {}
                MediaStoreSaver.finalizePending(context, outUri)
            }

        }

        return ExportResult(outUri)
    }

    private enum class TrackType { VIDEO, AUDIO }

    private data class TrackInfo(
        val videoTrack: Int,
        val audioTrack: Int,
        val videoFormat: MediaFormat?,
        val audioFormat: MediaFormat?)

    private fun readTrackInfo(uri: Uri, context: Context): TrackInfo { // ClipではなくUriを受け取る
        val ex = MediaExtractor()
        context.contentResolver.openAssetFileDescriptor(uri, "r").use { afd ->
            if (afd == null) throw IllegalStateException("Failed to open AFD: $uri")
            ex.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
        }

        var vTrack = -1
        var aTrack = -1
        var vFmt: MediaFormat? = null
        var aFmt: MediaFormat? = null

        for (i in 0 until ex.trackCount) {
            val fmt = ex.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/") && vTrack < 0) {
                vTrack = i
                vFmt = fmt
            } else if (mime.startsWith("audio/") && aTrack < 0) {
                aTrack = i
                aFmt = fmt
            }
        }

        ex.release()
        return TrackInfo(vTrack, aTrack, vFmt, aFmt)
    }

    private fun ensureCompatible(ref: MediaFormat?, cur: MediaFormat?, label: String, idx: Int) {
        if (ref == null && cur == null) return
        if (ref == null || cur == null) {
            throw IllegalStateException("Track mismatch: $label exists in some clips but not others. clipIndex=$idx")
        }
        val refMime = ref?.getString(MediaFormat.KEY_MIME)
        val curMime = cur?.getString(MediaFormat.KEY_MIME)
        if (refMime != curMime) {
            throw IllegalStateException("Track mime mismatch: $label ref=$refMime cur=$curMime clipIndex=$idx")
        }
        // 厳密な一致（解像度/サンプルレート等）まで見たいならここで追加
    }

    private fun calcMaxInputSize(v: MediaFormat?, a: MediaFormat?): Int {
        val vSize = v?.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) ?: 0
        val aSize = a?.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) ?: 0
        val base = max(vSize, aSize)
        return max(base, 1_048_576) // 最低1MB
    }

    private fun writeOneTrack(
        context: Context,
        clip: Clip,
        trackType: TrackType,
        trackIndexInSource: Int,
        muxer: MediaMuxer,
        muxerTrackIndex: Int,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        outOffsetUs: Long,
        onWrittenMs: (Long) -> Unit
    ) {
        val extractor = MediaExtractor()
        context.contentResolver.openAssetFileDescriptor(clip.uri, "r").use { afd ->
            if (afd == null) throw IllegalStateException("Failed to open AFD: ${clip.uri}")
            extractor.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
        }

        extractor.selectTrack(trackIndexInSource)

        val startUs = clip.startMs * 1000L
        val endUs = clip.endMs * 1000L

        // seek to start（キーフレーム寄りになる可能性あり）
        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

        var lastPtsUs = Long.MIN_VALUE
        var wroteAny = false
        var lastProgressPtsUs = startUs

        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break // End of stream

            val sampleTimeUs = extractor.sampleTime
            if (sampleTimeUs < 0) break // Invalid sample time
            if (sampleTimeUs >= endUs) break // Reached or exceeded end time

            // startより前（seekが前に寄った）を捨てる
            if (sampleTimeUs < startUs) {
                extractor.advance()
                continue
            }

            val flags = extractor.sampleFlags
            info.offset = 0
            info.size = sampleSize
            // MediaExtractorのフラグをMediaCodec.BufferInfoのフラグに変換
            info.flags = 0
            if ((flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                info.flags = info.flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
            }
            // その他のフラグも必要であればここにマップ
            // info.flags = flags

            info.presentationTimeUs = (sampleTimeUs - startUs) + outOffsetUs

            // pts逆行を避ける（稀に発生）
            if (lastPtsUs != Long.MIN_VALUE && info.presentationTimeUs <= lastPtsUs) {
                info.presentationTimeUs = lastPtsUs + 1 // 1us進める
            }
            lastPtsUs = info.presentationTimeUs

            muxer.writeSampleData(muxerTrackIndex, buffer, info)
            wroteAny = true

            // 進捗は動画トラックのみで計上したいので、videoの時だけ呼ぶ
            if (trackType == TrackType.VIDEO) {
                val deltaUs = max(0L, sampleTimeUs - lastProgressPtsUs)
                if (deltaUs > 0) {
                    val deltaMs = deltaUs / 1000L
                    onWrittenMs(deltaMs)
                    lastProgressPtsUs = sampleTimeUs
                }
            }

            extractor.advance()
        }

        extractor.release()

        if (!wroteAny && trackType == TrackType.VIDEO) {
            // クリップ区間に映像サンプルが無かった等。この段階ではエラーにせず警告に留める。
            // 必要であれば、ここで例外を投げるように変更することも可能。
        }
    }
}