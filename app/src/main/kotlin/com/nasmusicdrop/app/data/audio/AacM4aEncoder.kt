package com.nasmusicdrop.app.data.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Codificador AAC-LC (.m4a) nativo con Android MediaCodec + MediaMuxer.
 * Permite transcodificar desde Opus/WebM (o recortar/normalizar AAC) sin FFmpeg
 * y sin pasar por un MP3 intermedio.
 */
object AacM4aEncoder {

    data class EncodeResult(
        val success: Boolean,
        val outputFile: File? = null,
        val originalLufs: Double = -14.0,
        val measuredGainDb: Double = 0.0,
        val targetLufs: Double = -14.0,
        val bitrateKbps: Int = 192,
        val error: String? = null
    )

    suspend fun processAndNormalizeToM4a(
        context: Context,
        inputFile: File,
        startTimeSeconds: Long = 0L,
        endTimeSeconds: Long = 0L,
        normalize: Boolean = true,
        targetLufs: Double = -14.0,
        bitrateKbps: Int = 192,
        onProgress: (percent: Int, statusText: String) -> Unit = { _, _ -> }
    ): EncodeResult = withContext(Dispatchers.IO) {
        val safeBitrate = when (bitrateKbps) {
            128, 160, 192, 256 -> bitrateKbps
            else -> 192
        }
        val outputFile = File(context.cacheDir, "aac_out_${System.currentTimeMillis()}.m4a")
        val rawPcmFile = File(context.cacheDir, "aac_pcm_${System.currentTimeMillis()}.raw")
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null

        try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                return@withContext EncodeResult(success = false, error = "No se encontró pista de audio")
            }

            extractor.selectTrack(audioTrackIndex)
            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: ""
            val sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L

            val startUs = (startTimeSeconds * 1_000_000L).coerceAtLeast(0L)
            val endUs = if (endTimeSeconds > startTimeSeconds && endTimeSeconds > 0L) {
                endTimeSeconds * 1_000_000L
            } else Long.MAX_VALUE

            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            onProgress(76, "Decodificando audio para AAC ${safeBitrate}k...")
            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var sumSq = 0.0
            var totalSamples = 0L

            java.io.BufferedOutputStream(rawPcmFile.outputStream(), 65536).use { pcmOut ->
                while (!outputEos) {
                    currentCoroutineContext().ensureActive()
                    if (!inputEos) {
                        val inIdx = decoder.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val size = extractor.readSampleData(inBuf, 0)
                                val pts = extractor.sampleTime
                                if (size < 0 || pts > endUs) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEos = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, size, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                    if (outIdx >= 0) {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0 && bufferInfo.presentationTimeUs >= startUs) {
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)

                            val shorts = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            while (shorts.hasRemaining()) {
                                val s = shorts.get().toDouble() / 32768.0
                                sumSq += s * s
                                totalSamples++
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                        if (durationUs > 0L && bufferInfo.presentationTimeUs > 0L) {
                            val p = 76 + ((bufferInfo.presentationTimeUs.toDouble() / durationUs.toDouble()) * 8).toInt()
                            onProgress(p.coerceIn(76, 84), "Decodificando audio para AAC ${safeBitrate}k...")
                        }
                    }
                }
            }

            try { decoder.stop() } catch (_: Exception) {}
            try { decoder.release() } catch (_: Exception) {}
            decoder = null

            val rms = if (totalSamples > 0) sqrt(sumSq / totalSamples) else 0.0
            val measuredDb = if (rms > 1e-6) (20.0 * log10(rms) + 3.0) else -14.0
            val gainDb = if (normalize) (targetLufs - measuredDb).coerceIn(-18.0, 14.0) else 0.0
            val gainMul = 10.0.pow(gainDb / 20.0)

            onProgress(85, "Codificando a AAC ${safeBitrate}k (.m4a)...")
            val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, safeBitrate * 1000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerTrack = -1
            var muxerStarted = false

            val encInfo = MediaCodec.BufferInfo()
            val frameBytes = 2048 * channelCount
            val readBuf = ByteArray(frameBytes)
            var encInputEos = false
            var encOutputEos = false
            var ptsFrames = 0L

            rawPcmFile.inputStream().use { pcmIn ->
                while (!encOutputEos) {
                    currentCoroutineContext().ensureActive()
                    if (!encInputEos) {
                        val inIdx = encoder.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = encoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val read = pcmIn.read(readBuf)
                                if (read <= 0) {
                                    encoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    encInputEos = true
                                } else {
                                    val sampleCount = read / 2
                                    val sb = ByteBuffer.wrap(readBuf, 0, read).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                    val outShorts = ShortArray(sampleCount)
                                    for (i in 0 until sampleCount) {
                                        outShorts[i] = (sb.get() * gainMul).roundToInt().coerceIn(-32767, 32767).toShort()
                                    }
                                    val outBytes = ByteArray(sampleCount * 2)
                                    ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(outShorts)
                                    inBuf.put(outBytes, 0, outBytes.size.coerceAtMost(inBuf.remaining()))
                                    val ptsUs = (ptsFrames * 1_000_000L) / sampleRate
                                    ptsFrames += (sampleCount / channelCount).toLong()
                                    encoder.queueInputBuffer(inIdx, 0, outBytes.size, ptsUs, 0)
                                }
                            }
                        }
                    }

                    val outIdx = encoder.dequeueOutputBuffer(encInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerTrack = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = encoder.getOutputBuffer(outIdx)
                            if (outBuf != null && encInfo.size > 0 && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                                outBuf.position(encInfo.offset)
                                outBuf.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(muxerTrack, outBuf, encInfo)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encOutputEos = true
                            }
                        }
                    }
                }
            }

            try { rawPcmFile.delete() } catch (_: Exception) {}
            try { inputFile.delete() } catch (_: Exception) {}
            onProgress(92, "AAC ${safeBitrate}k (.m4a) listo.")

            EncodeResult(
                success = true,
                outputFile = outputFile,
                originalLufs = measuredDb,
                measuredGainDb = gainDb,
                targetLufs = targetLufs,
                bitrateKbps = safeBitrate
            )
        } catch (e: Exception) {
            try { rawPcmFile.delete() } catch (_: Exception) {}
            try { outputFile.delete() } catch (_: Exception) {}
            EncodeResult(success = false, error = e.localizedMessage ?: "Error codificando AAC (.m4a)")
        } finally {
            try { extractor.release() } catch (_: Exception) {}
            try { decoder?.stop(); decoder?.release() } catch (_: Exception) {}
            try { encoder?.stop(); encoder?.release() } catch (_: Exception) {}
            try { muxer?.stop(); muxer?.release() } catch (_: Exception) {}
        }
    }
}
