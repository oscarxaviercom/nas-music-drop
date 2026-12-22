package com.nasmusicdrop.app.data.recognition

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import com.nasmusicdrop.app.data.AppLog
import com.nasmusicdrop.app.data.external.ExternalTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

object ShazamRecognizer {

    private const val TAG = "ShazamRecognizer"
    private const val SAMPLE_RATE = 16000
    private const val RING_BUFFER_SECONDS = 20
    private const val INITIAL_RECORD_SECONDS = 5.5
    private const val NOISY_INITIAL_RECORD_SECONDS = 7.5
    private const val EXTRA_WINDOW_SECONDS = 4.5
    private const val MAX_ATTEMPTS = 8
    private const val NETWORK_RETRY_DELAY_MS = 700L
    private const val PROGRESS_THROTTLE_MS = 100L
    private const val MAX_CONSECUTIVE_READ_ERRORS = 5
    private const val WINDOW_SIZE = 2048
    private const val STEP_SIZE = 128
    private const val BINS_COUNT = 1025
    private const val RING_SIZE = 256
    private const val DATA_URI_PREFIX = "data:audio/vnd.shazam.sig;base64,"

    /**
     * Punto de extensión para preprocesado/separación de fuentes en servidor (p. ej. NAS/backend)
     * sin añadir modelos pesados al APK. Por defecto devuelve la señal PCM sin modificar.
     */
    fun interface AudioPreprocessorHook {
        suspend fun processPcm(samples: ShortArray, sampleRate: Int): ShortArray
    }

    @Volatile
    var preprocessorHook: AudioPreprocessorHook = AudioPreprocessorHook { samples, _ -> samples }

    sealed class RecognitionResult {
        data class Success(val track: ExternalTrack) : RecognitionResult()
        data object NoMatch : RecognitionResult()
        data class Error(val message: String) : RecognitionResult()
    }

    private sealed class QueryOutcome {
        data class Success(val track: ExternalTrack, val httpCode: Int) : QueryOutcome()
        data class NoMatch(val httpCode: Int, val matchesCount: Int) : QueryOutcome()
        data class RetryableFailure(val message: String, val httpCode: Int?) : QueryOutcome()
        data class NonRetryableFailure(val message: String, val httpCode: Int?, val isRateLimit: Boolean) : QueryOutcome()
    }

    private data class SignatureBuildResult(
        val uri: String,
        val bandPeakCounts: IntArray
    )

    private data class FrequencyPeak(
        val fftPassNumber: Int,
        val peakMagnitude: Int,
        val correctedPeakFrequencyBin: Int
    )

    private val hannWindow = FloatArray(WINDOW_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * (i + 1) / (WINDOW_SIZE + 1)))).toFloat()
    }

    private val userAgents = listOf(
        "Dalvik/2.1.0 (Linux; U; Android 13; Pixel 7 Build/TQ3A.230805.001)",
        "Dalvik/2.1.0 (Linux; U; Android 14; SM-S918B Build/UP1A.231005.007)",
        "Dalvik/2.1.0 (Linux; U; Android 12; Redmi Note 11 Build/SKQ1.211103.001)"
    )

    private fun logInfo(context: Context?, message: String) {
        if (context != null) AppLog.i(context, TAG, message) else Log.i(TAG, message)
    }

    private fun logWarn(context: Context?, message: String, error: Throwable? = null) {
        if (context != null) AppLog.w(context, TAG, message, error) else Log.w(TAG, message, error)
    }

    private fun supportsRealUnprocessed(context: Context?): Boolean {
        if (context == null) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(
        context: Context?,
        bufferBytes: Int
    ): Triple<AudioRecord?, String, Boolean> {
        val realUnprocessed = supportsRealUnprocessed(context)
        val sources = ShazamAudioUtils.resolveAudioSources(realUnprocessed)
        logInfo(context, "Soporte real UNPROCESSED=$realUnprocessed | orden fuentes=${sources.joinToString { it.second }}")

        for ((source, name) in sources) {
            val recorder = try {
                AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
            } catch (e: Exception) {
                logWarn(context, "AudioSource=$name falló al instanciar", e)
                null
            }
            if (recorder != null) {
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    logInfo(context, "AudioRecord inicializado con source=$name (supportsUnprocessed=$realUnprocessed, ${SAMPLE_RATE}Hz MONO PCM_16BIT)")
                    return Triple(recorder, name, realUnprocessed)
                } else {
                    logWarn(context, "AudioSource=$name no inicializado (state=${recorder.state}), probando fallback")
                    try { recorder.release() } catch (_: Exception) {}
                }
            }
        }
        return Triple(null, "NONE", realUnprocessed)
    }

    /**
     * Crea y desactiva AGC, NS y AEC en la sesión de captura si están disponibles.
     * Los objetos se mantienen vivos en la lista devuelta y deben liberarse al cerrar la sesión.
     */
    private fun disableAudioEffects(context: Context?, sessionId: Int): List<AudioEffect> {
        val effects = mutableListOf<AudioEffect>()

        fun tryDisable(name: String, available: Boolean, creator: () -> AudioEffect?) {
            if (!available) {
                logInfo(context, "Efecto $name no disponible")
                return
            }
            try {
                val fx = creator()
                if (fx == null) {
                    logInfo(context, "Efecto $name devolvió null al crear")
                    return
                }
                val wasEnabled = try { fx.enabled } catch (_: Exception) { false }
                try { fx.enabled = false } catch (e: Exception) {
                    logWarn(context, "No se pudo desactivar $name", e)
                }
                effects.add(fx)
                logInfo(context, "Efecto $name creado | estabaActivo=$wasEnabled | desactivado=${!fx.enabled}")
            } catch (e: Exception) {
                logWarn(context, "Error creando efecto $name", e)
            }
        }

        tryDisable("AGC", AutomaticGainControl.isAvailable()) { AutomaticGainControl.create(sessionId) }
        tryDisable("NS", NoiseSuppressor.isAvailable()) { NoiseSuppressor.create(sessionId) }
        tryDisable("AEC", AcousticEchoCanceler.isAvailable()) { AcousticEchoCanceler.create(sessionId) }

        return effects
    }

    @SuppressLint("MissingPermission")
    suspend fun recordAndRecognize(
        noisyEnvironment: Boolean = false,
        onListeningProgress: (progress: Float, amplitude: Float, isNoisyRetry: Boolean) -> Unit,
        onAnalyzing: (isNoisyRetry: Boolean) -> Unit,
        context: Context? = null
    ): RecognitionResult = withContext(Dispatchers.IO) {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes == AudioRecord.ERROR || minBufBytes == AudioRecord.ERROR_BAD_VALUE) {
            return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_unsupported_rate))
        }

        val bufferBytes = max(minBufBytes * 2, SAMPLE_RATE) // ~0.5s buffer
        val (audioRecord, sourceName, _) = createAudioRecordWithFallback(context, bufferBytes)
        if (audioRecord == null) {
            return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_mic_init_err))
        }

        val activeEffects = disableAudioEffects(context, audioRecord.audioSessionId)
        val released = AtomicBoolean(false)
        val sessionActive = AtomicBoolean(true)

        fun releaseResourcesOnce() {
            if (!released.compareAndSet(false, true)) return
            sessionActive.set(false)
            try { audioRecord.stop() } catch (_: Exception) {}
            for (fx in activeEffects) {
                try { fx.release() } catch (_: Exception) {}
            }
            try { audioRecord.release() } catch (_: Exception) {}
        }

        val initialSeconds = if (noisyEnvironment) NOISY_INITIAL_RECORD_SECONDS else INITIAL_RECORD_SECONDS
        val initialSamples = (SAMPLE_RATE * initialSeconds).toInt()
        val extraSamples = (SAMPLE_RATE * EXTRA_WINDOW_SECONDS).toInt()
        val target2 = initialSamples + extraSamples       // 10.0s normal / 12.0s noisy
        val target3 = initialSamples + extraSamples * 2   // 14.5s normal / 16.5s noisy

        val ringBuffer = PcmRingBuffer(SAMPLE_RATE * RING_BUFFER_SECONDS)
        val latestAmpBits = AtomicLong(0L) // Float bits
        val captureFatalError = AtomicBoolean(false)
        val stopCaptureRequested = AtomicBoolean(false)
        val lastProgressEmitMs = AtomicLong(0L)
        var captureJob: Job? = null

        fun emitProgressIfAllowed(progress: Float, amplitude: Float, isNoisyRetry: Boolean) {
            if (!sessionActive.get()) return
            val now = System.currentTimeMillis()
            val prev = lastProgressEmitMs.get()
            if (now - prev >= PROGRESS_THROTTLE_MS || progress >= 1f) {
                if (lastProgressEmitMs.compareAndSet(prev, now)) {
                    if (sessionActive.get()) {
                        onListeningProgress(progress.coerceIn(0f, 1f), amplitude.coerceIn(0f, 1f), isNoisyRetry)
                    }
                }
            }
        }

        suspend fun waitForSamples(targetSamples: Long, isNoisyRetry: Boolean) {
            val startCaptured = ringBuffer.totalCaptured()
            val span = (targetSamples - startCaptured).coerceAtLeast(1L)
            while (ringBuffer.totalCaptured() < targetSamples) {
                currentCoroutineContext().ensureActive()
                if (captureFatalError.get()) break
                val current = ringBuffer.totalCaptured()
                val prog = ((current - startCaptured).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                val amp = java.lang.Float.intBitsToFloat(latestAmpBits.get().toInt())
                emitProgressIfAllowed(prog, amp, isNoisyRetry)
                if (current >= targetSamples) break
                delay(25L)
            }
            if (sessionActive.get() && !captureFatalError.get()) {
                val amp = java.lang.Float.intBitsToFloat(latestAmpBits.get().toInt())
                emitProgressIfAllowed(1f, amp, isNoisyRetry)
            }
        }

        var queriesSent = 0
        var lastErrorMsg: String? = null

        suspend fun runAttempt(
            attemptNumber: Int,
            variantLabel: String,
            pcmSlice: ShortArray,
            applyHook: Boolean = false
        ): RecognitionResult? {
            if (queriesSent >= MAX_ATTEMPTS) return null
            currentCoroutineContext().ensureActive()

            val prepared = if (applyHook) preprocessorHook.processPcm(pcmSlice, SAMPLE_RATE) else pcmSlice
            val durationMs = (prepared.size * 1000L) / SAMPLE_RATE
            val stats = ShazamAudioUtils.computeSignalStats(prepared)
            val sigResult = buildSignatureWithStats(prepared)
            val sigSizeKb = sigResult.uri.length / 1024.0
            val peaksDesc = sigResult.bandPeakCounts.joinToString(",")

            queriesSent++
            val outcome = executeQueryWithSingleRetry(
                context = context,
                signatureUri = sigResult.uri,
                numberSamples = prepared.size,
                attempt = attemptNumber,
                variantLabel = variantLabel
            )

            val httpLog = when (outcome) {
                is QueryOutcome.Success -> "${outcome.httpCode}"
                is QueryOutcome.NoMatch -> "${outcome.httpCode}"
                is QueryOutcome.RetryableFailure -> "${outcome.httpCode ?: "IO"}"
                is QueryOutcome.NonRetryableFailure -> "${outcome.httpCode ?: "ERR"}"
            }
            val matchesLog = when (outcome) {
                is QueryOutcome.Success -> "match"
                is QueryOutcome.NoMatch -> "${outcome.matchesCount}"
                else -> "0"
            }
            logInfo(
                context,
                "Intento #$attemptNumber [$variantLabel] | src=$sourceName | dur=${durationMs}ms | sig=${String.format(Locale.US, "%.1f", sigSizeKb)}KB | rms=${String.format(Locale.US, "%.0f", stats.rms)} | clip=${String.format(Locale.US, "%.2f", stats.clippedPercent)}% | peaks=[$peaksDesc] | http=$httpLog | matches=$matchesLog"
            )

            return when (outcome) {
                is QueryOutcome.Success -> RecognitionResult.Success(outcome.track)
                is QueryOutcome.NoMatch -> null // continuar con siguiente intento
                is QueryOutcome.NonRetryableFailure -> {
                    lastErrorMsg = outcome.message
                    if (outcome.isRateLimit) {
                        RecognitionResult.Error(outcome.message)
                    } else {
                        null
                    }
                }
                is QueryOutcome.RetryableFailure -> {
                    lastErrorMsg = outcome.message
                    null
                }
            }
        }

        try {
            audioRecord.startRecording()

            // Bucle dedicado de captura continua al búfer circular (no se detiene entre intentos)
            captureJob = launch(Dispatchers.IO) {
                val chunkBuf = ShortArray(1024)
                var consecutiveErrors = 0
                while (isActive && !stopCaptureRequested.get()) {
                    val read = try {
                        audioRecord.read(chunkBuf, 0, chunkBuf.size)
                    } catch (_: Exception) {
                        AudioRecord.ERROR
                    }
                    if (read > 0) {
                        consecutiveErrors = 0
                        ringBuffer.write(chunkBuf, read)
                        var peakAmp = 0
                        for (i in 0 until read) {
                            val v = abs(chunkBuf[i].toInt())
                            if (v > peakAmp) peakAmp = v
                        }
                        val normAmp = (peakAmp / 12000f).coerceIn(0f, 1f)
                        latestAmpBits.set(java.lang.Float.floatToRawIntBits(normAmp).toLong())
                    } else if (read < 0) {
                        consecutiveErrors++
                        logWarn(context, "AudioRecord.read error=$read (consecutivos=$consecutiveErrors)")
                        val isFatalCode = read == AudioRecord.ERROR_INVALID_OPERATION ||
                            read == AudioRecord.ERROR_BAD_VALUE ||
                            read == AudioRecord.ERROR_DEAD_OBJECT
                        if (isFatalCode || consecutiveErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                            captureFatalError.set(true)
                            break
                        }
                        delay(20L)
                    }
                }
            }

            // INTENTO 1 (idéntico al actual: 5.5s o 7.5s en modo ruidoso, sin preprocesado)
            waitForSamples(initialSamples.toLong(), noisyEnvironment)
            currentCoroutineContext().ensureActive()
            if (captureFatalError.get() && ringBuffer.totalCaptured() < SAMPLE_RATE * 2L) {
                return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_mic_init_err))
            }
            if (ringBuffer.totalCaptured() < SAMPLE_RATE * 2L) {
                return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_too_short))
            }

            if (sessionActive.get()) onAnalyzing(noisyEnvironment)
            val end1 = minOf(ringBuffer.totalCaptured(), initialSamples.toLong())
            val slice1 = ringBuffer.extractWindow(end1, initialSamples)
            runAttempt(1, "initial_${initialSeconds}s", slice1, applyHook = true)?.let {
                return@withContext it
            }

            // INTENTO 2 (en 10.0s normal / 12.0s ruidoso -> ventana de últimos 7.0s)
            if (captureFatalError.get()) {
                return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_mic_init_err))
            }
            logInfo(context, "Intento 1 sin coincidencia. Continuando captura continua (intento 2)...")
            waitForSamples(target2.toLong(), isNoisyRetry = true)
            currentCoroutineContext().ensureActive()
            if (captureFatalError.get() && ringBuffer.totalCaptured() < target2.toLong()) {
                return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_mic_init_err))
            }
            if (sessionActive.get()) onAnalyzing(true)
            val end2 = ringBuffer.totalCaptured()
            val slice2 = ringBuffer.extractWindow(end2, (SAMPLE_RATE * 7.0).toInt())
            runAttempt(2, "window_7.0s", slice2, applyHook = true)?.let {
                return@withContext it
            }

            // INTENTO 3 (en 14.5s normal / 16.5s ruidoso -> ventana de últimos 8.0s)
            if (captureFatalError.get()) {
                return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_mic_init_err))
            }
            logInfo(context, "Intento 2 sin coincidencia. Continuando captura continua (intento 3)...")
            waitForSamples(target3.toLong(), isNoisyRetry = true)
            currentCoroutineContext().ensureActive()
            if (captureFatalError.get() && ringBuffer.totalCaptured() < target3.toLong()) {
                return@withContext RecognitionResult.Error(com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_mic_init_err))
            }
            if (sessionActive.get()) onAnalyzing(true)
            val lastEnd = ringBuffer.totalCaptured()
            val last8s = ringBuffer.extractWindow(lastEnd, (SAMPLE_RATE * 8.0).toInt())
            runAttempt(3, "window_8.0s", last8s, applyHook = true)?.let {
                return@withContext it
            }

            // Detener captura: los intentos de rescate (4–8) usan solo el audio ya capturado en el búfer circular
            stopCaptureRequested.set(true)
            captureJob.cancel()

            // INTENTOS DE RESCATE (solo si los 3 anteriores fallaron)
            if (sessionActive.get()) onAnalyzing(true)

            // 4 (a): Ventana larga de 12 s terminando en lastEnd
            val long12s = ringBuffer.extractWindow(lastEnd, (SAMPLE_RATE * 12.0).toInt())
            runAttempt(4, "rescue_long_12s", long12s)?.let { return@withContext it }

            // 5 (b): Ventana de 8 s desplazada 2 s hacia atrás respecto a la última
            val shiftedEnd = (lastEnd - (SAMPLE_RATE * 2.0).toLong()).coerceAtLeast((SAMPLE_RATE * 2.0).toLong())
            val shifted8s = ringBuffer.extractWindow(shiftedEnd, (SAMPLE_RATE * 8.0).toInt())
            if (shifted8s.size >= SAMPLE_RATE * 2) {
                runAttempt(5, "rescue_shifted_8s", shifted8s)?.let { return@withContext it }
            }

            // 6 (c): Últimos 8 s con paso alto suave (~100 Hz) + normalización de pico a -1 dBFS
            val hpNorm = ShazamAudioUtils.applyHighPassAndNormalize(last8s, SAMPLE_RATE, cutoffHz = 100.0, targetPeakDbfs = -1.0)
            runAttempt(6, "rescue_hp100_norm", hpNorm)?.let { return@withContext it }

            // 7 (d): Últimos 8 s con corrección de velocidad +2 %
            val speedPlus2 = ShazamAudioUtils.resampleLinear(last8s, 1.02)
            runAttempt(7, "rescue_speed_plus2", speedPlus2)?.let { return@withContext it }

            // 8 (e): Últimos 8 s con corrección de velocidad -2 %
            val speedMinus2 = ShazamAudioUtils.resampleLinear(last8s, 0.98)
            runAttempt(8, "rescue_speed_minus2", speedMinus2)?.let { return@withContext it }

            // Si no hubo coincidencia pero el último error fue de red/HTTP (y no hubo ningún 200 NoMatch limpio), devolver error
            val finalErr = lastErrorMsg
            return@withContext if (finalErr != null) {
                RecognitionResult.Error(finalErr)
            } else {
                RecognitionResult.NoMatch
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn(context, "Error en reconocimiento", e)
            return@withContext RecognitionResult.Error(
                com.nasmusicdrop.app.data.AppStrings.get(
                    com.nasmusicdrop.app.R.string.shazam_query_err,
                    e.localizedMessage ?: com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_offline)
                )
            )
        } finally {
            sessionActive.set(false)
            stopCaptureRequested.set(true)
            captureJob?.cancel()
            releaseResourcesOnce()
        }
    }

    private suspend fun executeQueryWithSingleRetry(
        context: Context?,
        signatureUri: String,
        numberSamples: Int,
        attempt: Int,
        variantLabel: String
    ): QueryOutcome {
        val first = queryShazamOnce(context, signatureUri, numberSamples, attempt, variantLabel, isRetry = false)
        if (first is QueryOutcome.RetryableFailure) {
            logWarn(context, "Intento #$attempt [$variantLabel] fallo reintentable (${first.httpCode ?: "IO"}). Reintentando misma firma tras ${NETWORK_RETRY_DELAY_MS}ms...")
            delay(NETWORK_RETRY_DELAY_MS)
            currentCoroutineContext().ensureActive()
            return queryShazamOnce(context, signatureUri, numberSamples, attempt, variantLabel, isRetry = true)
        }
        return first
    }

    private fun buildSignatureWithStats(pcmSamples: ShortArray): SignatureBuildResult {
        val ringSamples = ShortArray(WINDOW_SIZE)
        var ringIdx = 0
        val fftInput = DoubleArray(WINDOW_SIZE)
        val fftImag = DoubleArray(WINDOW_SIZE)

        val fftOutputs = Array(RING_SIZE) { FloatArray(BINS_COUNT) }
        var fftOutIdx = 0

        val spreadOutputs = Array(RING_SIZE) { FloatArray(BINS_COUNT) }
        var spreadOutIdx = 0
        var numSpreadDone = 0

        val bandPeaks = Array(4) { mutableListOf<FrequencyPeak>() }

        var pos = 0
        while (pos + STEP_SIZE <= pcmSamples.size) {
            // 1. Copy 128 samples into ring buffer
            for (i in 0 until STEP_SIZE) {
                ringSamples[ringIdx + i] = pcmSamples[pos + i]
            }
            ringIdx = (ringIdx + STEP_SIZE) and (WINDOW_SIZE - 1)

            // 2. Reorder & apply Hann window
            for (i in 0 until WINDOW_SIZE) {
                val sample = ringSamples[(i + ringIdx) and (WINDOW_SIZE - 1)].toDouble()
                fftInput[i] = sample * hannWindow[i]
                fftImag[i] = 0.0
            }

            // 3. In-place 2048-point FFT
            fftRadix2(fftInput, fftImag)

            val realFft = fftOutputs[fftOutIdx]
            val scale = (1 shl 17).toDouble()
            for (b in 0 until BINS_COUNT) {
                val power = (fftInput[b] * fftInput[b] + fftImag[b] * fftImag[b]) / scale
                realFft[b] = max(1e-10, power).toFloat()
            }
            fftOutIdx = (fftOutIdx + 1) and 0xFF

            // 4. Peak spreading
            val prevFft = fftOutputs[(fftOutIdx - 1) and 0xFF]
            val spread = spreadOutputs[spreadOutIdx]
            System.arraycopy(prevFft, 0, spread, 0, BINS_COUNT)

            for (p in 0..1022) {
                spread[p] = max(spread[p], max(spread[p + 1], spread[p + 2]))
            }
            val spreadCopy = spread.copyOf()
            for (p in 0..1024) {
                for (formerOffset in intArrayOf(1, 3, 6)) {
                    val former = spreadOutputs[(spreadOutIdx - formerOffset) and 0xFF]
                    if (spreadCopy[p] > former[p]) {
                        former[p] = spreadCopy[p]
                    }
                }
            }
            spreadOutIdx = (spreadOutIdx + 1) and 0xFF
            numSpreadDone++

            // 5. Peak recognition
            if (numSpreadDone >= 46) {
                val fftMinus46 = fftOutputs[(fftOutIdx - 46) and 0xFF]
                val fftMinus49 = spreadOutputs[(spreadOutIdx - 49) and 0xFF]
                val neighborOffsets = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
                val timeOffsets = intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)

                for (binPos in 10..1014) {
                    val centerVal = fftMinus46[binPos]
                    if (centerVal >= (1.0f / 64.0f) && centerVal >= fftMinus49[binPos - 1]) {
                        var maxNeighbor = 0.0f
                        for (off in neighborOffsets) {
                            val v = fftMinus49[binPos + off]
                            if (v > maxNeighbor) maxNeighbor = v
                        }

                        if (centerVal > maxNeighbor) {
                            var maxTimeNeighbor = maxNeighbor
                            for (tOff in timeOffsets) {
                                val otherFft = spreadOutputs[(spreadOutIdx + tOff) and 0xFF]
                                val v = otherFft[binPos - 1]
                                if (v > maxTimeNeighbor) maxTimeNeighbor = v
                            }

                            if (centerVal > maxTimeNeighbor) {
                                val passNum = numSpreadDone - 46
                                val mag = max(1.0 / 64.0, ln(centerVal.toDouble())) * 1477.3 + 6144.0
                                val magBefore = max(1.0 / 64.0, ln(fftMinus46[binPos - 1].toDouble())) * 1477.3 + 6144.0
                                val magAfter = max(1.0 / 64.0, ln(fftMinus46[binPos + 1].toDouble())) * 1477.3 + 6144.0

                                val var1 = mag * 2.0 - magBefore - magAfter
                                if (var1 <= 0.0) continue
                                val var2 = (magAfter - magBefore) * 32.0 / var1
                                val correctedBin = (binPos * 64 + var2.toInt()) and 0xFFFF

                                val freqHz = (correctedBin * (SAMPLE_RATE / 2.0 / 1024.0 / 64.0)).toInt()
                                val band = when (freqHz) {
                                    in 250..519 -> 0
                                    in 520..1449 -> 1
                                    in 1450..3499 -> 2
                                    in 3500..5500 -> 3
                                    else -> continue
                                }
                                bandPeaks[band].add(
                                    FrequencyPeak(
                                        fftPassNumber = passNum,
                                        peakMagnitude = mag.toInt().coerceIn(0, 65535),
                                        correctedPeakFrequencyBin = correctedBin
                                    )
                                )
                            }
                        }
                    }
                }
            }
            pos += STEP_SIZE
        }

        val bandPeakCounts = IntArray(4) { bandPeaks[it].size }
        val binary = encodeSignatureToBinary(pcmSamples.size, bandPeaks)
        val uri = DATA_URI_PREFIX + Base64.encodeToString(binary, Base64.NO_WRAP)
        return SignatureBuildResult(uri = uri, bandPeakCounts = bandPeakCounts)
    }

    private fun encodeSignatureToBinary(
        numberSamples: Int,
        bandPeaks: Array<MutableList<FrequencyPeak>>
    ): ByteArray {
        val bodyOut = ByteArrayOutputStream()

        // First chunk: 0x40000000 + size_minus_header (placeholder 0)
        bodyOut.write(intLe(0x40000000))
        bodyOut.write(intLe(0))

        for (band in 0 until 4) {
            val peaks = bandPeaks[band]
            if (peaks.isEmpty()) continue

            val peaksOut = ByteArrayOutputStream()
            var lastPass = 0
            for (peak in peaks) {
                if (peak.fftPassNumber - lastPass >= 255) {
                    peaksOut.write(0xFF)
                    peaksOut.write(intLe(peak.fftPassNumber))
                    lastPass = peak.fftPassNumber
                }
                peaksOut.write((peak.fftPassNumber - lastPass) and 0xFF)
                peaksOut.write(shortLe(peak.peakMagnitude))
                peaksOut.write(shortLe(peak.correctedPeakFrequencyBin))
                lastPass = peak.fftPassNumber
            }

            val peaksBytes = peaksOut.toByteArray()
            bodyOut.write(intLe(0x60030040 + band))
            bodyOut.write(intLe(peaksBytes.size))
            bodyOut.write(peaksBytes)
            val pad = (4 - (peaksBytes.size % 4)) % 4
            repeat(pad) { bodyOut.write(0) }
        }

        val bodyBytes = bodyOut.toByteArray()
        val sizeMinusHeader = bodyBytes.size
        // Patch size_minus_header inside first chunk (offset 4 of bodyBytes)
        System.arraycopy(intLe(sizeMinusHeader), 0, bodyBytes, 4, 4)

        // Build 48-byte header
        val header = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(0xcafe2580.toInt()) // magic1
        header.putInt(0) // crc32 placeholder
        header.putInt(sizeMinusHeader)
        header.putInt(0x94119c00.toInt()) // magic2
        header.putInt(0)
        header.putInt(0)
        header.putInt(0)
        header.putInt(3 shl 27) // 16000 Hz
        header.putInt(0)
        header.putInt(0)
        header.putInt(numberSamples + (SAMPLE_RATE * 0.24).toInt())
        header.putInt((15 shl 19) + 0x40000)

        val full = ByteArray(48 + bodyBytes.size)
        System.arraycopy(header.array(), 0, full, 0, 48)
        System.arraycopy(bodyBytes, 0, full, 48, bodyBytes.size)

        val crc = CRC32()
        crc.update(full, 8, full.size - 8)
        System.arraycopy(intLe(crc.value.toInt()), 0, full, 4, 4)
        return full
    }

    private fun queryShazamOnce(
        context: Context?,
        signatureUri: String,
        numberSamples: Int,
        attempt: Int,
        variantLabel: String,
        isRetry: Boolean
    ): QueryOutcome {
        val timestampMs = System.currentTimeMillis()
        val sampleMs = (numberSamples.toDouble() / SAMPLE_RATE.toDouble() * 1000.0).toInt()
        val locale = Locale.getDefault()
        val (lang, country) = ShazamAudioUtils.resolveShazamLocale(locale.language, locale.country)
        val timezoneId = TimeZone.getDefault().id.ifBlank { "Europe/Madrid" }

        val payload = JSONObject().apply {
            put("geolocation", JSONObject().apply {
                put("altitude", 300)
                put("latitude", 45)
                put("longitude", 2)
            })
            put("signature", JSONObject().apply {
                put("samplems", sampleMs)
                put("timestamp", timestampMs)
                put("uri", signatureUri)
            })
            put("timestamp", timestampMs)
            put("timezone", timezoneId)
        }.toString()

        val uuid1 = UUID.randomUUID().toString().uppercase(Locale.US)
        val uuid2 = UUID.randomUUID().toString()
        val endpoint = "https://amp.shazam.com/discovery/v5/$lang/$country/android/-/tag/$uuid1/$uuid2" +
            "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"

        val conn = try {
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 12000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Content-Language", "${lang}_$country")
                setRequestProperty("User-Agent", userAgents.random())
            }
        } catch (e: IOException) {
            return QueryOutcome.RetryableFailure(
                message = com.nasmusicdrop.app.data.AppStrings.get(
                    com.nasmusicdrop.app.R.string.shazam_query_err,
                    e.localizedMessage ?: com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_offline)
                ),
                httpCode = null
            )
        }

        val httpCode: Int
        val responseText: String
        try {
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            httpCode = conn.responseCode
            when (ShazamAudioUtils.classifyHttpStatus(httpCode)) {
                NetworkRetryAction.STOP_RATE_LIMIT -> {
                    logWarn(context, "Intento #$attempt [$variantLabel]${if (isRetry) " (retry)" else ""} | HTTP 429 (rate limit)")
                    return QueryOutcome.NonRetryableFailure(
                        message = com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_rate_limit),
                        httpCode = 429,
                        isRateLimit = true
                    )
                }
                NetworkRetryAction.RETRY_SAME_ONCE -> {
                    logWarn(context, "Intento #$attempt [$variantLabel]${if (isRetry) " (retry)" else ""} | HTTP $httpCode (5xx proveedor)")
                    return QueryOutcome.RetryableFailure(
                        message = com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_http_err, httpCode),
                        httpCode = httpCode
                    )
                }
                NetworkRetryAction.NEXT_WINDOW -> {
                    logWarn(context, "Intento #$attempt [$variantLabel]${if (isRetry) " (retry)" else ""} | HTTP $httpCode (sin reintento de firma)")
                    return QueryOutcome.NonRetryableFailure(
                        message = com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_http_err, httpCode),
                        httpCode = httpCode,
                        isRateLimit = false
                    )
                }
                NetworkRetryAction.NONE -> {
                    responseText = conn.inputStream.bufferedReader().use { it.readText() }
                }
            }
        } catch (e: IOException) {
            return QueryOutcome.RetryableFailure(
                message = com.nasmusicdrop.app.data.AppStrings.get(
                    com.nasmusicdrop.app.R.string.shazam_query_err,
                    e.localizedMessage ?: com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.shazam_offline)
                ),
                httpCode = null
            )
        } finally {
            conn.disconnect()
        }

        val json = try {
            JSONObject(responseText)
        } catch (e: Exception) {
            return QueryOutcome.NonRetryableFailure(
                message = com.nasmusicdrop.app.data.AppStrings.get(
                    com.nasmusicdrop.app.R.string.shazam_query_err,
                    e.localizedMessage ?: "JSON error"
                ),
                httpCode = httpCode,
                isRateLimit = false
            )
        }

        val matchesArr = json.optJSONArray("matches")
        val matchesCount = matchesArr?.length() ?: 0
        val firstMatch = matchesArr?.optJSONObject(0)
        val matchDiag = if (firstMatch != null) {
            val off = if (firstMatch.has("offset")) firstMatch.optDouble("offset").toString() else "n/a"
            val ts = if (firstMatch.has("timeskew")) firstMatch.optDouble("timeskew").toString() else "n/a"
            val fs = if (firstMatch.has("frequencyskew")) firstMatch.optDouble("frequencyskew").toString() else "n/a"
            " | offset=$off timeskew=$ts freqskew=$fs"
        } else ""

        val trackObj = json.optJSONObject("track")
        if (trackObj == null) {
            logInfo(context, "Intento #$attempt [$variantLabel] | HTTP $httpCode | matches=$matchesCount$matchDiag | NoMatch (sin track)")
            return QueryOutcome.NoMatch(httpCode, matchesCount)
        }

        val title = trackObj.optString("title", "").trim()
        val artist = trackObj.optString("subtitle", "").trim()
        if (title.isBlank() || artist.isBlank()) {
            logInfo(context, "Intento #$attempt [$variantLabel] | HTTP $httpCode | matches=$matchesCount$matchDiag | NoMatch (title/artist vacíos)")
            return QueryOutcome.NoMatch(httpCode, matchesCount)
        }
        logInfo(context, "Intento #$attempt [$variantLabel] | HTTP $httpCode | matches=$matchesCount$matchDiag | MATCH: '$artist - $title'")

        val imagesObj = trackObj.optJSONObject("images")
        val coverUrl = imagesObj?.optString("coverarthq", "")?.takeIf { it.isNotBlank() }
            ?: imagesObj?.optString("coverart", "")?.takeIf { it.isNotBlank() }
            ?: ""

        var album = ""
        val sections = trackObj.optJSONArray("sections")
        if (sections != null) {
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                val meta = sec.optJSONArray("metadata") ?: continue
                for (j in 0 until meta.length()) {
                    val m = meta.optJSONObject(j) ?: continue
                    val metaTitle = m.optString("title", "")
                    if (metaTitle.equals("Álbum", ignoreCase = true) || metaTitle.equals("Album", ignoreCase = true)) {
                        album = m.optString("text", "").trim()
                        break
                    }
                }
                if (album.isNotBlank()) break
            }
        }

        val shareUrl = trackObj.optString("url", "")
        return QueryOutcome.Success(
            track = ExternalTrack(
                title = title,
                artist = artist,
                album = album,
                durationSeconds = 0L,
                coverUrl = coverUrl,
                platform = "Reconocimiento de audio",
                originalUrl = shareUrl
            ),
            httpCode = httpCode
        )
    }

    /**
     * Cooley-Tukey iterative radix-2 FFT in-place (n must be power of 2 = 2048)
     */
    private fun fftRadix2(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenR = cos(ang)
            val wLenI = sin(ang)
            val half = len shr 1
            var i = 0
            while (i < n) {
                var wR = 1.0
                var wI = 0.0
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wR - imag[i + k + half] * wI
                    val vI = real[i + k + half] * wI + imag[i + k + half] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun intLe(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte()
    )

    private fun shortLe(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte()
    )
}
