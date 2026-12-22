package com.nasmusicdrop.app.data.recognition

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Búfer circular thread-safe para muestras PCM mono (en memoria, sin escribir a disco).
 * Permite lectura continua en un hilo de captura y extracción inmutable de ventanas por índice.
 */
internal class PcmRingBuffer(val capacitySamples: Int) {
    init {
        require(capacitySamples > 0) { "capacitySamples must be > 0" }
    }

    private val buffer = ShortArray(capacitySamples)
    private var totalWritten: Long = 0L
    private val lock = Any()

    fun write(src: ShortArray, count: Int) {
        if (count <= 0) return
        val safeCount = count.coerceAtMost(src.size)
        synchronized(lock) {
            if (safeCount >= capacitySamples) {
                val srcStart = safeCount - capacitySamples
                val writePos = ((totalWritten + srcStart) % capacitySamples).toInt()
                val firstPart = capacitySamples - writePos
                System.arraycopy(src, srcStart, buffer, writePos, firstPart)
                val secondPart = capacitySamples - firstPart
                if (secondPart > 0) {
                    System.arraycopy(src, srcStart + firstPart, buffer, 0, secondPart)
                }
                totalWritten += safeCount
            } else {
                val writePos = (totalWritten % capacitySamples).toInt()
                val firstPart = minOf(safeCount, capacitySamples - writePos)
                System.arraycopy(src, 0, buffer, writePos, firstPart)
                val remaining = safeCount - firstPart
                if (remaining > 0) {
                    System.arraycopy(src, firstPart, buffer, 0, remaining)
                }
                totalWritten += safeCount
            }
        }
    }

    fun totalCaptured(): Long = synchronized(lock) { totalWritten }

    /**
     * Extrae una copia inmutable de la ventana `[endExclusive - length, endExclusive)`
     * recortada al rango aún disponible en el búfer circular `[oldestAvailable, totalWritten]`.
     */
    fun extractWindow(endExclusive: Long, length: Int): ShortArray {
        if (length <= 0) return ShortArray(0)
        synchronized(lock) {
            val clampedEnd = endExclusive.coerceIn(0L, totalWritten)
            val oldestAvailable = max(0L, totalWritten - capacitySamples.toLong())
            val start = max(oldestAvailable, clampedEnd - length.toLong())
            val actualLen = (clampedEnd - start).toInt()
            if (actualLen <= 0) return ShortArray(0)

            val out = ShortArray(actualLen)
            val startPos = (start % capacitySamples).toInt()
            val firstPart = minOf(actualLen, capacitySamples - startPos)
            System.arraycopy(buffer, startPos, out, 0, firstPart)
            val remaining = actualLen - firstPart
            if (remaining > 0) {
                System.arraycopy(buffer, 0, out, firstPart, remaining)
            }
            return out
        }
    }

    fun extractLatest(length: Int): ShortArray {
        synchronized(lock) {
            return extractWindow(totalWritten, length)
        }
    }
}

internal enum class NetworkRetryAction {
    NONE,
    RETRY_SAME_ONCE,
    NEXT_WINDOW,
    STOP_RATE_LIMIT
}

internal data class SignalStats(
    val rms: Double,
    val clippedPercent: Double
)

internal object ShazamAudioUtils {

    const val SOURCE_ID_UNPROCESSED = 9   // MediaRecorder.AudioSource.UNPROCESSED
    const val SOURCE_ID_VOICE_RECOGNITION = 6 // MediaRecorder.AudioSource.VOICE_RECOGNITION
    const val SOURCE_ID_MIC = 1           // MediaRecorder.AudioSource.MIC

    /**
     * Orden de prioridad de fuentes de micrófono:
     * - `UNPROCESSED` solo si el dispositivo declara soporte real.
     * - `VOICE_RECOGNITION` como siguiente opción preferida.
     * - `MIC` como último respaldo.
     */
    fun resolveAudioSources(supportsUnprocessed: Boolean): List<Pair<Int, String>> {
        return if (supportsUnprocessed) {
            listOf(
                SOURCE_ID_UNPROCESSED to "UNPROCESSED",
                SOURCE_ID_VOICE_RECOGNITION to "VOICE_RECOGNITION",
                SOURCE_ID_MIC to "MIC"
            )
        } else {
            listOf(
                SOURCE_ID_VOICE_RECOGNITION to "VOICE_RECOGNITION",
                SOURCE_ID_MIC to "MIC"
            )
        }
    }

    fun computeSignalStats(samples: ShortArray): SignalStats {
        if (samples.isEmpty()) return SignalStats(0.0, 0.0)
        var sumSq = 0.0
        var clipped = 0
        for (s in samples) {
            val v = s.toInt()
            sumSq += v.toDouble() * v.toDouble()
            if (v >= 32760 || v <= -32760) clipped++
        }
        val rms = sqrt(sumSq / samples.size)
        val clippedPct = (clipped * 100.0) / samples.size
        return SignalStats(rms = rms, clippedPercent = clippedPct)
    }

    /**
     * Filtro paso alto de primer orden suave (~100 Hz) + normalización de pico a [targetPeakDbfs] (-1 dBFS).
     * Nunca satura (salida acotada a [-32767, 32767]).
     */
    fun applyHighPassAndNormalize(
        samples: ShortArray,
        sampleRate: Int = 16000,
        cutoffHz: Double = 100.0,
        targetPeakDbfs: Double = -1.0
    ): ShortArray {
        if (samples.isEmpty()) return ShortArray(0)
        val rc = 1.0 / (2.0 * PI * cutoffHz)
        val dt = 1.0 / sampleRate.toDouble()
        val alpha = rc / (rc + dt)

        val filtered = DoubleArray(samples.size)
        var prevIn = samples[0].toDouble()
        var prevOut = 0.0
        var maxAbs = 0.0
        for (i in samples.indices) {
            val x = samples[i].toDouble()
            val y = if (i == 0) 0.0 else alpha * (prevOut + x - prevIn)
            filtered[i] = y
            val a = abs(y)
            if (a > maxAbs) maxAbs = a
            prevIn = x
            prevOut = y
        }

        val targetPeak = 32767.0 * 10.0.pow(targetPeakDbfs / 20.0)
        val gain = if (maxAbs > 1.0) targetPeak / maxAbs else 1.0
        val out = ShortArray(samples.size)
        for (i in filtered.indices) {
            out[i] = (filtered[i] * gain).roundToInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    /**
     * Corrección de velocidad por remuestreo con interpolación lineal.
     * - `speedFactor = 1.02` (+2 % más rápido) produce ~len / 1.02 muestras.
     * - `speedFactor = 0.98` (-2 % más lento) produce ~len / 0.98 muestras.
     */
    fun resampleLinear(samples: ShortArray, speedFactor: Double): ShortArray {
        if (samples.size < 2 || speedFactor <= 0.0) return samples.copyOf()
        val outLen = (samples.size / speedFactor).roundToInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        val lastIdx = samples.size - 1
        for (i in 0 until outLen) {
            val srcPos = i * speedFactor
            val idx0 = srcPos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceAtMost(lastIdx)
            val frac = srcPos - idx0
            val s0 = samples[idx0].toDouble()
            val s1 = samples[idx1].toDouble()
            val interp = s0 + (s1 - s0) * frac
            out[i] = interp.roundToInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    /**
     * Clasifica si un fallo HTTP o de red debe reintentarse una vez sobre la misma firma,
     * pasar a la siguiente ventana o detener la sesión inmediatamente.
     */
    fun classifyHttpStatus(code: Int): NetworkRetryAction = when {
        code in 200..299 -> NetworkRetryAction.NONE
        code == 429 -> NetworkRetryAction.STOP_RATE_LIMIT
        code in 500..599 -> NetworkRetryAction.RETRY_SAME_ONCE
        code in 400..499 -> NetworkRetryAction.NEXT_WINDOW
        else -> NetworkRetryAction.NEXT_WINDOW
    }

    fun classifyNetworkError(isIoException: Boolean, httpCode: Int?): NetworkRetryAction {
        if (httpCode != null) return classifyHttpStatus(httpCode)
        return if (isIoException) NetworkRetryAction.RETRY_SAME_ONCE else NetworkRetryAction.NEXT_WINDOW
    }

    /**
     * Normaliza idioma/país para la URL y `Content-Language` de Shazam, con reserva a `es` / `ES`.
     */
    fun resolveShazamLocale(language: String?, country: String?): Pair<String, String> {
        val lang = language?.trim()?.lowercase()?.takeIf { it.length == 2 && it.all(Char::isLetter) } ?: "es"
        val ctry = country?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all(Char::isLetter) } ?: "ES"
        return lang to ctry
    }
}
