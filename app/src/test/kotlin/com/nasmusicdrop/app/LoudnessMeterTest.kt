package com.nasmusicdrop.app

import com.nasmusicdrop.app.data.audio.LoudnessMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class LoudnessMeterTest {

    private fun generateSinePcm16(freqHz: Double, dbPeak: Double, seconds: Double, sampleRate: Int = 48000, channels: Int = 2): ByteArray {
        val frames = (seconds * sampleRate).toInt()
        val amp = 10.0.pow(dbPeak / 20.0) * 32767.0
        val out = ByteArray(frames * channels * 2)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (n in 0 until frames) {
            val s = (amp * sin(2.0 * PI * freqHz * n / sampleRate)).toInt().coerceIn(-32767, 32767).toShort()
            for (c in 0 until channels) bb.putShort(s)
        }
        return out
    }

    @Test
    fun fullScale1kHzStereoMatchesBs1770Reference() {
        // Onda senoidal estéreo de 1 kHz a 0 dBFS peak -> ~-0.691 + 10*log10(2*0.5) = ~-0.69 LUFS (con K-weighting ~0 dB @ 1 kHz)
        val meter = LoudnessMeter(48000, 2)
        meter.processPcm16(generateSinePcm16(1000.0, 0.0, 3.0, 48000, 2))
        val lufs = meter.computeIntegratedLufs()
        println("BENCH LUFS 0dBFS 1kHz stereo = $lufs LUFS")
        assertEquals(0.0, lufs, 1.0)
    }

    @Test
    fun minus20dBfsSineMeasuresRoughlyMinus20LufsAndIgnoresSilence() {
        val meter = LoudnessMeter(44100, 2)
        // 3s de tono -20 dBFS + 10s de silencio absoluto: el gating BS.1770 debe ignorar el silencio
        meter.processPcm16(generateSinePcm16(1000.0, -20.0, 3.0, 44100, 2))
        meter.processPcm16(ByteArray(44100 * 10 * 4)) // silencio
        val lufs = meter.computeIntegratedLufs()
        println("BENCH LUFS -20dBFS + 10s silence = $lufs LUFS")
        assertEquals(-20.0, lufs, 1.5)
    }

    @Test
    fun truePeakLimiterCapsOutputAtMinus1DbTp() {
        val boosted = LoudnessMeter.applyGainAndLimitSample(32000, 10.0)
        assertTrue(
            "Sample debe quedar limitado a <= ${LoudnessMeter.TRUE_PEAK_CEILING_SHORT}, fue $boosted",
            abs(boosted.toInt()) <= LoudnessMeter.TRUE_PEAK_CEILING_SHORT
        )
        val negBoosted = LoudnessMeter.applyGainAndLimitSample(-32000, 10.0)
        assertTrue(abs(negBoosted.toInt()) <= LoudnessMeter.TRUE_PEAK_CEILING_SHORT)
    }
}
