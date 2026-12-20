package com.amstudio.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import kotlin.math.min

object AudioTranscoder {
    private const val TIMEOUT_US = 5_000L

    private fun firstAudioTrack(extractor: MediaExtractor): Int =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
        } ?: -1

    fun ensureAac(context: Context, source: File, maxDurationUs: Long): File {
        val probe = MediaExtractor()
        val isAac = try {
            probe.setDataSource(source.absolutePath)
            val index = firstAudioTrack(probe)
            index >= 0 && probe.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        } catch (_: Exception) {
            true
        } finally {
            runCatching { probe.release() }
        }
        if (isAac) return source
        return runCatching { toAac(context, source, maxDurationUs) }.getOrNull() ?: source
    }

    private fun toAac(context: Context, source: File, maxDurationUs: Long): File {
        val out = File(context.cacheDir, "audio_${System.currentTimeMillis()}.m4a")
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor.setDataSource(source.absolutePath)
            val trackIndex = firstAudioTrack(extractor)
            require(trackIndex >= 0) { "Tidak ada track audio" }
            extractor.selectTrack(trackIndex)
            val inFormat = extractor.getTrackFormat(trackIndex)
            val mime = inFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            val sampleRate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)

            decoder = MediaCodec.createDecoderByType(mime).also {
                it.configure(inFormat, null, null, 0)
                it.start()
            }
            val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65_536)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                it.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val dInfo = MediaCodec.BufferInfo()
            val eInfo = MediaCodec.BufferInfo()
            var extractorDone = false
            var decoderDone = false
            var encoderInputEos = false
            var encoderDone = false
            var pending = ByteArray(0)
            var pendingPos = 0
            var samplesFed = 0L
            var track = -1

            while (!encoderDone) {
                if (!extractorDone) {
                    val idx = decoder.dequeueInputBuffer(0)
                    if (idx >= 0) {
                        val buf = decoder.getInputBuffer(idx)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0 || extractor.sampleTime > maxDurationUs) {
                            decoder.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            decoder.queueInputBuffer(idx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decoderDone && pendingPos >= pending.size) {
                    val oi = decoder.dequeueOutputBuffer(dInfo, 0)
                    if (oi >= 0) {
                        if (dInfo.size > 0) {
                            val ob = decoder.getOutputBuffer(oi)!!
                            ob.position(dInfo.offset)
                            ob.limit(dInfo.offset + dInfo.size)
                            pending = ByteArray(dInfo.size)
                            ob.get(pending)
                            pendingPos = 0
                        }
                        if (dInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoderDone = true
                        decoder.releaseOutputBuffer(oi, false)
                    }
                }

                if (!encoderInputEos && (pendingPos < pending.size || decoderDone)) {
                    val ei = encoder.dequeueInputBuffer(0)
                    if (ei >= 0) {
                        val eb = encoder.getInputBuffer(ei)!!
                        eb.clear()
                        val ptsUs = samplesFed * 1_000_000L / sampleRate
                        if (pendingPos < pending.size) {
                            val len = min(eb.remaining(), pending.size - pendingPos)
                            eb.put(pending, pendingPos, len)
                            pendingPos += len
                            samplesFed += len / (2 * channels)
                            encoder.queueInputBuffer(ei, 0, len, ptsUs, 0)
                        } else {
                            encoder.queueInputBuffer(ei, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            encoderInputEos = true
                        }
                    }
                }

                val oi = encoder.dequeueOutputBuffer(eInfo, TIMEOUT_US)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    oi >= 0 -> {
                        val data = encoder.getOutputBuffer(oi)!!
                        if (eInfo.size > 0 && muxerStarted && eInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            data.position(eInfo.offset)
                            data.limit(eInfo.offset + eInfo.size)
                            muxer.writeSampleData(track, data, eInfo)
                        }
                        encoder.releaseOutputBuffer(oi, false)
                        if (eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encoderDone = true
                    }
                }
            }
            return out
        } finally {
            runCatching { extractor.release() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }
}
