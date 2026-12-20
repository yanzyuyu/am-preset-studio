package com.amstudio.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

object VideoExporter {
    fun exportMp4(
        context: Context,
        scene: SceneDoc,
        outWidth: Int,
        outHeight: Int,
        fps: Int,
        onProgress: (Float) -> Unit,
    ): String {
        val w = (outWidth / 2) * 2
        val h = (outHeight / 2) * 2
        val bitrate = if (fps >= 60) 14_000_000 else 8_000_000
        val tempFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var trackIndex = -1
        val bufferInfo = MediaCodec.BufferInfo()
        val totalFrames = ((scene.totalTimeMs / 1000.0) * fps).toInt().coerceAtLeast(1)

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()

            fun drain(endOfStream: Boolean) {
                if (endOfStream) codec.signalEndOfInputStream()
                while (true) {
                    val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIndex >= 0 -> {
                            val data = codec.getOutputBuffer(outIndex)
                            if (data != null && bufferInfo.size > 0 && muxerStarted) {
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                    data.position(bufferInfo.offset)
                                    data.limit(bufferInfo.offset + bufferInfo.size)
                                    muxer.writeSampleData(trackIndex, data, bufferInfo)
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                        }
                    }
                }
            }

            for (frame in 0 until totalFrames) {
                val timeMs = (frame * 1000L) / fps
                val canvas = surface.lockHardwareCanvas()
                try {
                    SceneRenderer.render(canvas, w, h, scene, timeMs)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                drain(false)
                if (frame % 3 == 0 || frame == totalFrames - 1) {
                    onProgress((frame + 1).toFloat() / totalFrames.toFloat())
                }
            }
            drain(true)
            surface.release()
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }

        val displayName = "${scene.title.replace(Regex("[^A-Za-z0-9_-]"), "_")}_${fps}fps_${System.currentTimeMillis()}.mp4"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/AMPresetStudio")
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Gagal menyimpan ke Galeri")
        resolver.openOutputStream(uri)?.use { out ->
            tempFile.inputStream().use { inp -> inp.copyTo(out) }
        }
        tempFile.delete()
        return displayName
    }
}
