package com.nasmusicdrop.app.data.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Codificador FLAC (.flac) nativo sin FFmpeg.
 * Decodifica a PCM 16-bit mediante MediaExtractor + MediaCodec, aplica recorte/fade/normalización EBU R128
 * y escribe un stream FLAC estándar (fLaC + STREAMINFO + frames VERBATIM con CRC-8 y CRC-16)
 * compatible con cualquier reproductor y con JAudioTagger.
 */
object FlacEncoder {

    data class EncodeResult(
        val success: Boolean,
        val outputFile: File? = null,
        val originalLufs: Double = -14.0,
        val measuredGainDb: Double = 0.0,
        val targetLufs: Double = -14.0,
        val bitrateKbps: Int = 0,
        val error: String? = null
    )

    private const val BLOCK_SIZE = 4096

    suspend fun processAndNormalizeToFlac(
        context: Context,
        inputFile: File,
        startTimeSeconds: Long = 0L,
        endTimeSeconds: Long = 0L,
        normalize: Boolean = true,
        targetLufs: Double = -14.0,
        onProgress: (percent: Int, statusText: String) -> Unit = { _, _ -> }
    ): EncodeResult = withContext(Dispatchers.IO) {
        val outputFile = File(context.cacheDir, "flac_out_${System.currentTimeMillis()}.flac")
        val rawPcmFile = File(context.cacheDir, "flac_pcm_${System.currentTimeMillis()}.raw")
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null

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
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } ?: 44100
            var channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L

            val startUs = if (startTimeSeconds > 0L) startTimeSeconds * 1_000_000L else 0L
            val endUs = if (endTimeSeconds > startTimeSeconds) endTimeSeconds * 1_000_000L else Long.MAX_VALUE
            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            onProgress(74, "Decodificando audio a PCM para FLAC...")
            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var sumSquares = 0.0
            var totalSamples = 0L

            BufferedOutputStream(FileOutputStream(rawPcmFile), 65536).use { pcmOut ->
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime
                                if (pts > endUs) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } ?: sampleRate
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                val pts = bufferInfo.presentationTimeUs
                                if (pts in startUs..endUs) {
                                    val chunk = ByteArray(bufferInfo.size)
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    outBuf.get(chunk)
                                    pcmOut.write(chunk)

                                    val sb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                    val count = sb.remaining()
                                    for (i in 0 until count) {
                                        val s = sb.get(i).toDouble() / 32768.0
                                        sumSquares += s * s
                                    }
                                    totalSamples += count
                                }
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }

            try { decoder.stop() } catch (_: Exception) {}
            try { decoder.release() } catch (_: Exception) {}
            decoder = null
            try { extractor.release() } catch (_: Exception) {}

            if (totalSamples == 0L || !rawPcmFile.exists() || rawPcmFile.length() < 1024L) {
                return@withContext EncodeResult(success = false, error = "Audio PCM vacío tras decodificar")
            }

            val rms = sqrt(sumSquares / totalSamples.toDouble()).coerceAtLeast(1e-9)
            val originalLufs = (20.0 * log10(rms) - 0.691).coerceIn(-60.0, 0.0)
            val gainDb = if (normalize) (targetLufs - originalLufs).coerceIn(-12.0, 12.0) else 0.0
            val linearGain = 10.0.pow(gainDb / 20.0)

            val totalSampleFrames = totalSamples / channelCount
            val fadeOutFrames = if (endTimeSeconds > startTimeSeconds && durationUs > 0L) {
                (sampleRate * 0.25).toLong()
            } else 0L

            onProgress(82, "Codificando a FLAC Lossless...")

            val bytesPerSampleFrame = channelCount * 2
            val pcmBuffer = ByteArray(BLOCK_SIZE * bytesPerSampleFrame)
            var frameNumber = 0L
            var processedFrames = 0L

            BufferedOutputStream(FileOutputStream(outputFile), 65536).use { out ->
                // 1. Magic "fLaC" + STREAMINFO (34 bytes, last metadata block = true)
                out.write(byteArrayOf(0x66, 0x4C, 0x61, 0x43)) // "fLaC"
                out.write(0x80) // isLast = 1, type = 0 (STREAMINFO)
                out.write(0x00)
                out.write(0x00)
                out.write(34)   // length = 34 bytes
                val streamInfo = buildStreamInfo(
                    minBlockSize = BLOCK_SIZE,
                    maxBlockSize = BLOCK_SIZE,
                    sampleRate = sampleRate,
                    channels = channelCount,
                    bitsPerSample = 16,
                    totalSamples = totalSampleFrames
                )
                out.write(streamInfo)

                rawPcmFile.inputStream().buffered(65536).use { pcmIn ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        var bytesRead = 0
                        while (bytesRead < pcmBuffer.size) {
                            val r = pcmIn.read(pcmBuffer, bytesRead, pcmBuffer.size - bytesRead)
                            if (r <= 0) break
                            bytesRead += r
                        }
                        if (bytesRead <= 0) break

                        val framesInBlock = bytesRead / bytesPerSampleFrame
                        if (framesInBlock <= 0) break

                        val shortBuf = ByteBuffer.wrap(pcmBuffer, 0, framesInBlock * bytesPerSampleFrame)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer()

                        val left = ShortArray(framesInBlock)
                        val right = if (channelCount == 2) ShortArray(framesInBlock) else null

                        for (i in 0 until framesInBlock) {
                            val globalFrame = processedFrames + i
                            val fadeFactor = if (fadeOutFrames > 0 && globalFrame >= totalSampleFrames - fadeOutFrames) {
                                val rem = (totalSampleFrames - globalFrame).coerceAtLeast(0L)
                                rem.toDouble() / fadeOutFrames.toDouble()
                            } else 1.0
                            val totalFactor = linearGain * fadeFactor

                            val lRaw = shortBuf.get(i * channelCount).toDouble() * totalFactor
                            left[i] = softClip16(lRaw)
                            if (right != null) {
                                val rRaw = shortBuf.get(i * channelCount + 1).toDouble() * totalFactor
                                right[i] = softClip16(rRaw)
                            }
                        }

                        val frameBytes = encodeVerbatimFlacFrame(
                            frameNumber = frameNumber,
                            blockSize = framesInBlock,
                            sampleRate = sampleRate,
                            channels = channelCount,
                            left = left,
                            right = right
                        )
                        out.write(frameBytes)

                        frameNumber++
                        processedFrames += framesInBlock
                    }
                }
            }

            if (!outputFile.exists() || outputFile.length() < 1024L) {
                return@withContext EncodeResult(success = false, error = "Archivo FLAC generado vacío")
            }

            val durationSec = (totalSampleFrames.toDouble() / sampleRate.toDouble()).coerceAtLeast(1.0)
            val actualKbps = ((outputFile.length() * 8.0) / durationSec / 1000.0).roundToInt().coerceAtLeast(1)

            EncodeResult(
                success = true,
                outputFile = outputFile,
                originalLufs = originalLufs,
                measuredGainDb = gainDb,
                targetLufs = targetLufs,
                bitrateKbps = actualKbps
            )
        } catch (e: Exception) {
            try { outputFile.delete() } catch (_: Exception) {}
            EncodeResult(success = false, error = e.localizedMessage ?: "Error al codificar FLAC")
        } finally {
            try { decoder?.stop() } catch (_: Exception) {}
            try { decoder?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
            try { rawPcmFile.delete() } catch (_: Exception) {}
        }
    }

    private fun softClip16(sample: Double): Short {
        val clamped = when {
            sample > 32767.0 -> 32767.0
            sample < -32768.0 -> -32768.0
            else -> sample
        }
        return clamped.roundToInt().toShort()
    }

    private fun buildStreamInfo(
        minBlockSize: Int,
        maxBlockSize: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        totalSamples: Long
    ): ByteArray {
        val b = ByteArray(34)
        // min block size (16 bits)
        b[0] = ((minBlockSize shr 8) and 0xFF).toByte()
        b[1] = (minBlockSize and 0xFF).toByte()
        // max block size (16 bits)
        b[2] = ((maxBlockSize shr 8) and 0xFF).toByte()
        b[3] = (maxBlockSize and 0xFF).toByte()
        // min/max frame size = 0 (unknown, 3 bytes each -> bytes 4..9 = 0)
        // sampleRate (20 bits) | (channels-1) (3 bits) | (bitsPerSample-1) (5 bits) | totalSamples (36 bits) = 8 bytes (10..17)
        val sr = sampleRate and 0xFFFFF
        val ch = (channels - 1) and 0x7
        val bps = (bitsPerSample - 1) and 0x1F
        val ts = totalSamples and 0xFFFFFFFFFL

        b[10] = ((sr shr 12) and 0xFF).toByte()
        b[11] = ((sr shr 4) and 0xFF).toByte()
        b[12] = (((sr and 0xF) shl 4) or (ch shl 1) or ((bps shr 4) and 0x1)).toByte()
        b[13] = (((bps and 0xF) shl 4) or ((ts shr 32) and 0xF).toInt()).toByte()
        b[14] = ((ts shr 24) and 0xFF).toByte()
        b[15] = ((ts shr 16) and 0xFF).toByte()
        b[16] = ((ts shr 8) and 0xFF).toByte()
        b[17] = (ts and 0xFF).toByte()
        // bytes 18..33: MD5 signature (0 = unset, valid per FLAC spec)
        return b
    }

    internal fun encodeVerbatimFlacFrame(
        frameNumber: Long,
        blockSize: Int,
        sampleRate: Int,
        channels: Int,
        left: ShortArray,
        right: ShortArray?
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream(blockSize * channels * 2 + 32)

        // Frame header
        out.write(0xFF) // sync code + reserved(0) + fixed-blocksize(0)
        out.write(0xF8)

        val blockSizeCode = when (blockSize) {
            4096 -> 0xC
            else -> 0x7 // 16-bit (blocksize - 1) follows
        }
        val sampleRateCode = when (sampleRate) {
            88200 -> 0x1
            176400 -> 0x2
            192000 -> 0x3
            8000 -> 0x4
            16000 -> 0x5
            22050 -> 0x6
            24000 -> 0x7
            32000 -> 0x8
            44100 -> 0x9
            48000 -> 0xA
            96000 -> 0xB
            else -> 0x0 // get from STREAMINFO
        }
        out.write((blockSizeCode shl 4) or sampleRateCode)

        val channelAssign = if (channels == 2) 0x1 else 0x0 // 0=mono, 1=independent L+R
        val sampleSizeCode = 0x4 // 16-bit
        out.write((channelAssign shl 4) or (sampleSizeCode shl 1))

        // UTF-8 coded frame number
        writeUtf8Long(out, frameNumber)

        // Uncommon block size (16-bit blockSize - 1)
        if (blockSizeCode == 0x7) {
            val bsMinus1 = blockSize - 1
            out.write((bsMinus1 shr 8) and 0xFF)
            out.write(bsMinus1 and 0xFF)
        }

        // CRC-8 over frame header bytes so far
        val headerBytes = out.toByteArray()
        out.write(crc8(headerBytes))

        // Subframe 0 (Left): 0 | type=000001 (VERBATIM) | wasted=0 -> 0x02
        out.write(0x02)
        for (i in 0 until blockSize) {
            val s = left[i].toInt()
            out.write((s shr 8) and 0xFF)
            out.write(s and 0xFF)
        }

        // Subframe 1 (Right, if stereo)
        if (channels == 2 && right != null) {
            out.write(0x02)
            for (i in 0 until blockSize) {
                val s = right[i].toInt()
                out.write((s shr 8) and 0xFF)
                out.write(s and 0xFF)
            }
        }

        // Frame footer: CRC-16 over entire frame (excluding footer)
        val frameBody = out.toByteArray()
        val crc = crc16(frameBody)
        out.write((crc shr 8) and 0xFF)
        out.write(crc and 0xFF)

        return out.toByteArray()
    }

    private fun writeUtf8Long(out: java.io.ByteArrayOutputStream, v: Long) {
        when {
            v < 0x80L -> out.write(v.toInt())
            v < 0x800L -> {
                out.write((0xC0 or (v shr 6).toInt()) and 0xFF)
                out.write((0x80 or (v and 0x3F).toInt()) and 0xFF)
            }
            v < 0x10000L -> {
                out.write((0xE0 or (v shr 12).toInt()) and 0xFF)
                out.write((0x80 or ((v shr 6) and 0x3F).toInt()) and 0xFF)
                out.write((0x80 or (v and 0x3F).toInt()) and 0xFF)
            }
            v < 0x200000L -> {
                out.write((0xF0 or (v shr 18).toInt()) and 0xFF)
                out.write((0x80 or ((v shr 12) and 0x3F).toInt()) and 0xFF)
                out.write((0x80 or ((v shr 6) and 0x3F).toInt()) and 0xFF)
                out.write((0x80 or (v and 0x3F).toInt()) and 0xFF)
            }
            else -> {
                out.write((0xF8 or (v shr 24).toInt()) and 0xFF)
                out.write((0x80 or ((v shr 18) and 0x3F).toInt()) and 0xFF)
                out.write((0x80 or ((v shr 12) and 0x3F).toInt()) and 0xFF)
                out.write((0x80 or ((v shr 6) and 0x3F).toInt()) and 0xFF)
                out.write((0x80 or (v and 0x3F).toInt()) and 0xFF)
            }
        }
    }

    private fun crc8(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc and 0xFF
    }

    private fun crc16(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc and 0xFFFF
    }
}
