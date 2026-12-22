package com.nasmusicdrop.app.data.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Medidor de sonoridad integrada ITU-R BS.1770-4 / EBU R128 + limitador peak (-1.0 dBTP).
 *
 * - Filtro K-weighting de dos etapas (pre-filter high-shelf + RLB high-pass) adaptado a `sampleRate`.
 * - Bloques de 400 ms con solape del 75 % (paso de 100 ms).
 * - Gating absoluto (-70.0 LUFS) y relativo (-10.0 LU respecto a la media tras el gating absoluto).
 * - Limitador con rodilla suave (soft-knee) a `-1.0 dBTP` (`≈ 0.89125` de escala completa) para evitar clipping.
 */
class LoudnessMeter(
    private val sampleRate: Int,
    private val channelCount: Int
) {
    private val channels = channelCount.coerceIn(1, 2)
    private val preFilters = Array(channels) { Biquad.kWeightPreFilter(sampleRate) }
    private val rlbFilters = Array(channels) { Biquad.kWeightRlbFilter(sampleRate) }

    // Paso de 100 ms -> cada bloque de 400 ms son 4 sub-bloques consecutivos
    private val stepFrames = (sampleRate / 10).coerceAtLeast(1)
    private var currentSubBlockSum = DoubleArray(channels)
    private var framesInSubBlock = 0
    private val recentSubBlocks = ArrayDeque<Double>(4)
    private val blockEnergies = ArrayList<Double>(2048)

    // Respaldo para señales muy cortas (< 400 ms)
    private var totalSumSq = 0.0
    private var totalFrames = 0L

    /** Alimenta el medidor con muestras PCM 16-bit little-endian intercaladas. */
    fun processPcm16(bytes: ByteArray, length: Int = bytes.size) {
        val frameBytes = 2 * channels
        var pos = 0
        while (pos + frameBytes <= length) {
            for (ch in 0 until channels) {
                val lo = bytes[pos + ch * 2].toInt() and 0xFF
                val hi = bytes[pos + ch * 2 + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
                val w1 = preFilters[ch].process(sample)
                val w2 = rlbFilters[ch].process(w1)
                val sq = w2 * w2
                currentSubBlockSum[ch] += sq
                totalSumSq += sq
            }
            totalFrames++
            framesInSubBlock++
            if (framesInSubBlock >= stepFrames) {
                var meanSq = 0.0
                for (ch in 0 until channels) {
                    meanSq += currentSubBlockSum[ch] / framesInSubBlock
                    currentSubBlockSum[ch] = 0.0
                }
                framesInSubBlock = 0
                if (recentSubBlocks.size == 4) recentSubBlocks.removeFirst()
                recentSubBlocks.addLast(meanSq)
                if (recentSubBlocks.size == 4) {
                    val blockEnergy = (recentSubBlocks[0] + recentSubBlocks[1] + recentSubBlocks[2] + recentSubBlocks[3]) / 4.0
                    blockEnergies.add(blockEnergy)
                }
            }
            pos += frameBytes
        }
    }

    /** Devuelve la sonoridad integrada en LUFS (BS.1770-4). */
    fun computeIntegratedLufs(): Double {
        if (blockEnergies.isEmpty()) {
            if (totalFrames == 0L) return -70.0
            val fallbackEnergy = totalSumSq / totalFrames
            return if (fallbackEnergy > 1e-12) (-0.691 + 10.0 * log10(fallbackEnergy)).coerceAtLeast(-70.0) else -70.0
        }

        // Gating absoluto: -70.0 LUFS
        val absThreshold = 10.0.pow((-70.0 + 0.691) / 10.0)
        var absSum = 0.0
        var absCount = 0
        for (e in blockEnergies) {
            if (e > absThreshold) {
                absSum += e
                absCount++
            }
        }
        if (absCount == 0) return -70.0

        val absLufs = -0.691 + 10.0 * log10(absSum / absCount)
        // Gating relativo: absLufs - 10.0 LU
        val relThreshold = 10.0.pow((absLufs - 10.0 + 0.691) / 10.0)
        var relSum = 0.0
        var relCount = 0
        for (e in blockEnergies) {
            if (e > absThreshold && e > relThreshold) {
                relSum += e
                relCount++
            }
        }
        if (relCount == 0) return absLufs
        return -0.691 + 10.0 * log10(relSum / relCount)
    }

    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            /** Etapa 1 BS.1770-4 (high-shelf +4 dB @ ~1681.97 Hz, Q ≈ 0.707175). */
            fun kWeightPreFilter(fs: Int): Biquad {
                if (fs == 48000) {
                    return Biquad(
                        1.53512485958697, -2.69169618940638, 1.19839281085285,
                        -1.69065929318241, 0.73248077421585
                    )
                }
                val f0 = 1681.974450955533
                val g = 3.999843853973347
                val q = 0.7071752369554196
                val k = kotlin.math.tan(PI * f0 / fs)
                val vh = 10.0.pow(g / 20.0)
                val vb = vh.pow(0.4996667741545416)
                val a0 = 1.0 + k / q + k * k
                val b0 = (vh + vb * k / q + k * k) / a0
                val b1 = 2.0 * (k * k - vh) / a0
                val b2 = (vh - vb * k / q + k * k) / a0
                val a1 = 2.0 * (k * k - 1.0) / a0
                val a2 = (1.0 - k / q + k * k) / a0
                return Biquad(b0, b1, b2, a1, a2)
            }

            /** Etapa 2 BS.1770-4 (high-pass RLB @ ~38.135 Hz, Q ≈ 0.500327). */
            fun kWeightRlbFilter(fs: Int): Biquad {
                if (fs == 48000) {
                    return Biquad(
                        1.0, -2.0, 1.0,
                        -1.99004745483398, 0.99007225036621
                    )
                }
                val f0 = 38.13547087602444
                val q = 0.5003270373238773
                val k = kotlin.math.tan(PI * f0 / fs)
                val a0 = 1.0 + k / q + k * k
                val b0 = 1.0 / a0
                val b1 = -2.0 / a0
                val b2 = 1.0 / a0
                val a1 = 2.0 * (k * k - 1.0) / a0
                val a2 = (1.0 - k / q + k * k) / a0
                return Biquad(b0, b1, b2, a1, a2)
            }
        }
    }

    companion object {
        /** Techo de limitación: -1.0 dBTP (`10^(-1/20) ≈ 0.89125`). */
        const val TRUE_PEAK_CEILING_NORM = 0.8912509381337456
        const val TRUE_PEAK_CEILING_SHORT = 29204 // 0.89125 * 32767

        /**
         * Aplica ganancia y limitador con rodilla suave a `-1.0 dBTP` sobre una muestra PCM 16-bit.
         * Por debajo del 80 % del techo es completamente lineal (sin coloración).
         */
        fun applyGainAndLimitSample(rawSample: Short, gainMultiplier: Double, fadeFactor: Double = 1.0): Short {
            val scaled = (rawSample.toDouble() / 32768.0) * gainMultiplier * fadeFactor
            val limited = limitSoftKnee(scaled, TRUE_PEAK_CEILING_NORM)
            return (limited * 32767.0).toInt().coerceIn(-TRUE_PEAK_CEILING_SHORT, TRUE_PEAK_CEILING_SHORT).toShort()
        }

        private fun limitSoftKnee(x: Double, ceiling: Double): Double {
            val ax = abs(x)
            val knee = ceiling * 0.80
            if (ax <= knee) return x
            val head = ceiling - knee
            val excess = (ax - knee) / head
            val compressed = knee + head * tanh(excess)
            return if (x < 0.0) -compressed else compressed
        }
    }
}
