package com.amstudio.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.amstudio.engine.AmEngineController
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max

data class ExportResult(val displayName: String, val uri: Uri)

object VideoExporter {
    private const val BASE_PTS_US = 1_000_000L

    fun exportMp4(
        context: Context,
        scene: SceneDoc,
        mediaRepo: MediaRepository,
        engineController: AmEngineController,
        reqWidth: Int,
        reqHeight: Int,
        fps: Int,
        onProgress: (Float) -> Unit,
    ): ExportResult {
        val w = max(16, (reqWidth / 16) * 16)
        val h = max(16, (reqHeight / 16) * 16)
        val bitrate = if (fps >= 60) {
            if (w * h >= 1000 * 1000) 14_000_000 else 8_500_000
        } else {
            if (w * h >= 1000 * 1000) 9_000_000 else 5_500_000
        }
        val tempFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val primaryFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var videoTrack = -1
        var audioTrack = -1
        var audioExtractor: MediaExtractor? = null
        val bufferInfo = MediaCodec.BufferInfo()
        var inputSurface: android.view.Surface? = null

        try {
            val audioFile = mediaRepo.audioFile
            if (audioFile != null && audioFile.exists()) {
                runCatching {
                    val ex = MediaExtractor()
                    ex.setDataSource(AudioTranscoder.ensureAac(context, audioFile, scene.totalTimeMs * 1000L).absolutePath)
                    for (i in 0 until ex.trackCount) {
                        val fmt = ex.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                            ex.selectTrack(i)
                            audioExtractor = ex
                            break
                        }
                    }
                    if (audioExtractor == null) ex.release()
                }
            }

            try {
                codec.configure(primaryFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (_: Exception) {
                val fallback = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                codec.configure(fallback, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }

            inputSurface = codec.createInputSurface()
            codec.start()

            fun startMuxerIfReady() {
                if (muxerStarted) return
                val ex = audioExtractor
                if (ex != null) {
                    val trackIndex = (0 until ex.trackCount).firstOrNull {
                        ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
                    }
                    if (trackIndex != null) {
                        audioTrack = runCatching { muxer.addTrack(ex.getTrackFormat(trackIndex)) }.getOrDefault(-1)
                    }
                }
                muxer.start()
                muxerStarted = true
            }

            fun drain(endOfStream: Boolean) {
                if (endOfStream) codec.signalEndOfInputStream()
                while (true) {
                    val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            videoTrack = muxer.addTrack(codec.outputFormat)
                            startMuxerIfReady()
                        }
                        outIndex >= 0 -> {
                            val data = codec.getOutputBuffer(outIndex)
                            if (data != null && bufferInfo.size > 0 && muxerStarted) {
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                    data.position(bufferInfo.offset)
                                    data.limit(bufferInfo.offset + bufferInfo.size)
                                    val shifted = MediaCodec.BufferInfo().apply {
                                        set(
                                            bufferInfo.offset,
                                            bufferInfo.size,
                                            (bufferInfo.presentationTimeUs - BASE_PTS_US).coerceAtLeast(0L),
                                            bufferInfo.flags,
                                        )
                                    }
                                    muxer.writeSampleData(videoTrack, data, shifted)
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                        }
                    }
                }
            }

            engineController.renderExportSession(
                scene = scene,
                encoderSurface = inputSurface,
                fps = fps,
                onProgress = onProgress,
                onAfterFrame = ::drain,
            )

            val ex = audioExtractor
            if (ex != null && audioTrack >= 0 && muxerStarted) {
                runCatching {
                    val audioBuf = ByteBuffer.allocate(256 * 1024)
                    val info = MediaCodec.BufferInfo()
                    val maxPtsUs = scene.totalTimeMs * 1000L
                    while (true) {
                        val size = ex.readSampleData(audioBuf, 0)
                        if (size < 0) break
                        val sampleTime = ex.sampleTime
                        if (sampleTime > maxPtsUs) break
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = sampleTime
                        info.flags = ex.sampleFlags
                        muxer.writeSampleData(audioTrack, audioBuf, info)
                        ex.advance()
                    }
                }
            }
        } finally {
            runCatching { inputSurface?.release() }
            runCatching { audioExtractor?.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }

        val displayName = "${scene.title.replace(Regex("[^A-Za-z0-9_-]"), "_")}_${fps}fps_${System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/AMPresetStudio")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Gagal membuat file di MediaStore")
        context.contentResolver.openOutputStream(uri)?.use { out ->
            tempFile.inputStream().use { inp -> inp.copyTo(out) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
        runCatching { tempFile.delete() }
        return ExportResult(displayName, uri)
    }
}
