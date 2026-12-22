package com.nasmusicdrop.app.data.recognition

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class ShazamRecognizerTest {

    @Test
    fun ringBufferHandlesWrapAroundExtraction() {
        val ring = PcmRingBuffer(capacitySamples = 10)
        // Escribir 0..6 (7 muestras)
        ring.write(ShortArray(7) { it.toShort() }, 7)
        // Escribir 7..13 (7 muestras) -> desborda el final del búfer de 10 (disponibles: 4..13)
        ring.write(ShortArray(7) { (it + 7).toShort() }, 7)

        assertEquals(14L, ring.totalCaptured())
        val latest6 = ring.extractWindow(endExclusive = 14L, length = 6)
        assertArrayEquals(shortArrayOf(8, 9, 10, 11, 12, 13), latest6)

        // Ventana que pide más de lo disponible -> se recorta a [4..14)
        val clamped = ring.extractWindow(endExclusive = 14L, length = 15)
        assertArrayEquals(shortArrayOf(4, 5, 6, 7, 8, 9, 10, 11, 12, 13), clamped)
    }

    @Test
    fun ringBufferHandlesSingleWriteLargerThanCapacity() {
        val ring = PcmRingBuffer(capacitySamples = 5)
        val big = ShortArray(12) { (it + 100).toShort() }
        ring.write(big, big.size)
        assertEquals(12L, ring.totalCaptured())
        assertArrayEquals(shortArrayOf(107, 108, 109, 110, 111), ring.extractLatest(5))
    }

    @Test
    fun ringBufferMaintainsIndexContinuityAcrossAttempts() {
        val sr = 100 // escala reducida para test rápido (100 muestras = 1 s)
        val ring = PcmRingBuffer(capacitySamples = sr * 20)
        val total = sr * 17
        for (offset in 0 until total step 13) {
            val count = minOf(13, total - offset)
            val chunk = ShortArray(count) { ((offset + it) % 30000).toShort() }
            ring.write(chunk, count)
        }

        // Intento 1: [0, 5.5s), Intento 2: últimos 7s terminando en 10s, Intento 3: últimos 8s terminando en 14.5s
        val end1 = (sr * 5.5).toLong()
        val end2 = (sr * 10.0).toLong()
        val end3 = (sr * 14.5).toLong()

        val win1 = ring.extractWindow(end1, (sr * 5.5).toInt())
        val win2 = ring.extractWindow(end2, (sr * 7.0).toInt())
        val win3 = ring.extractWindow(end3, (sr * 8.0).toInt())

        assertEquals(550, win1.size)
        assertEquals(700, win2.size)
        assertEquals(800, win3.size)
        // Solape exacto entre win1 y win2: muestra 300..549
        assertEquals(win1[300], win2[0])
        assertEquals(win1[549], win2[249])
        // Solape exacto entre win2 y win3: muestra 650..999
        assertEquals(win2[350], win3[0])
        assertEquals(win2[699], win3[349])
    }

    @Test
    fun resolveAudioSourcesRespectsRealUnprocessedSupport() {
        val withSupport = ShazamAudioUtils.resolveAudioSources(supportsUnprocessed = true).map { it.second }
        assertEquals(listOf("UNPROCESSED", "VOICE_RECOGNITION", "MIC"), withSupport)

        val withoutSupport = ShazamAudioUtils.resolveAudioSources(supportsUnprocessed = false).map { it.second }
        assertEquals(listOf("VOICE_RECOGNITION", "MIC"), withoutSupport)
    }

    @Test
    fun highPassAndNormalizePreservesLengthAndNeverClips() {
        val sr = 16000
        val n = sr * 2
        // Onda de 1000 Hz + fuerte offset DC / baja frecuencia
        val input = ShortArray(n) { i ->
            val v = 4000.0 + 3000.0 * sin(2.0 * PI * 1000.0 * i / sr)
            v.roundToInt().coerceIn(-32767, 32767).toShort()
        }
        val out = ShazamAudioUtils.applyHighPassAndNormalize(input, sampleRate = sr, cutoffHz = 100.0, targetPeakDbfs = -1.0)
        assertEquals(input.size, out.size)

        var maxAbs = 0
        for (s in out) {
            val a = abs(s.toInt())
            if (a > maxAbs) maxAbs = a
        }
        // -1 dBFS ≈ 29204
        assertTrue("Expected peak near 29204 but was $maxAbs", maxAbs in 28800..29210)
    }

    @Test
    fun resampleLinearAdjustsLengthForPlusMinusTwoPercentWithoutClipping() {
        val sr = 16000
        val input = ShortArray(sr) { i ->
            (20000.0 * sin(2.0 * PI * 440.0 * i / sr)).roundToInt().toShort()
        }
        val faster = ShazamAudioUtils.resampleLinear(input, 1.02)
        val slower = ShazamAudioUtils.resampleLinear(input, 0.98)

        assertEquals((sr / 1.02).roundToInt(), faster.size)
        assertEquals((sr / 0.98).roundToInt(), slower.size)
        assertTrue(faster.all { abs(it.toInt()) <= 32767 })
        assertTrue(slower.all { abs(it.toInt()) <= 32767 })
    }

    @Test
    fun networkRetryClassificationMatchesPolicy() {
        assertEquals(NetworkRetryAction.NONE, ShazamAudioUtils.classifyHttpStatus(200))
        assertEquals(NetworkRetryAction.STOP_RATE_LIMIT, ShazamAudioUtils.classifyHttpStatus(429))
        assertEquals(NetworkRetryAction.RETRY_SAME_ONCE, ShazamAudioUtils.classifyHttpStatus(500))
        assertEquals(NetworkRetryAction.RETRY_SAME_ONCE, ShazamAudioUtils.classifyHttpStatus(503))
        assertEquals(NetworkRetryAction.NEXT_WINDOW, ShazamAudioUtils.classifyHttpStatus(400))
        assertEquals(NetworkRetryAction.NEXT_WINDOW, ShazamAudioUtils.classifyHttpStatus(404))
        assertEquals(NetworkRetryAction.RETRY_SAME_ONCE, ShazamAudioUtils.classifyNetworkError(isIoException = true, httpCode = null))
    }

    @Test
    fun resolveShazamLocaleUsesDeviceValuesOrEsFallback() {
        assertEquals("en" to "US", ShazamAudioUtils.resolveShazamLocale("EN", "us"))
        assertEquals("fr" to "FR", ShazamAudioUtils.resolveShazamLocale("fr", "FR"))
        assertEquals("es" to "ES", ShazamAudioUtils.resolveShazamLocale("", ""))
        assertEquals("es" to "ES", ShazamAudioUtils.resolveShazamLocale(null, "123"))
    }
}
