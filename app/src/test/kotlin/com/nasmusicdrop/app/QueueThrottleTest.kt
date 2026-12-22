package com.nasmusicdrop.app

import com.nasmusicdrop.app.data.model.QueueItem
import com.nasmusicdrop.app.data.model.QueueStatus
import com.nasmusicdrop.app.data.queue.ProgressThrottle
import com.nasmusicdrop.app.data.queue.queuePersistenceSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueThrottleTest {

    @Test
    fun throttle_dropsRepeatedAndTooFrequentTextOnlyUpdates() {
        var now = 0L
        val t = ProgressThrottle(250L) { now }
        assertTrue(t.shouldEmit("a", 30, "x"))            // primera vez
        assertFalse(t.shouldEmit("a", 30, "x"))           // idéntico
        now += 100
        assertFalse(t.shouldEmit("a", 30, "x2"))          // solo texto y <250 ms
        now += 200
        assertTrue(t.shouldEmit("a", 30, "x3"))           // solo texto pero ya pasaron 250 ms
        assertTrue(t.shouldEmit("a", 31, "x3"))           // cambia el porcentaje: siempre
    }

    @Test
    fun throttle_resetAlwaysAllowsNextStageAndClearForgets() {
        var now = 0L
        val t = ProgressThrottle(250L) { now }
        t.reset("a", 75, "Normalizando")
        assertFalse(t.shouldEmit("a", 75, "Normalizando"))
        t.clear("a")
        assertTrue(t.shouldEmit("a", 75, "Normalizando"))
    }

    @Test
    fun throttle_reducesEmissionsForRealisticDownload() {
        // 10 MB en bloques de 64 KB durante ~2 s; el porcentaje real va de 30 a 70 y el texto cambia en cada bloque
        var now = 0L
        val t = ProgressThrottle(250L) { now }
        val total = 10L * 1024 * 1024
        var downloaded = 0L
        var calls = 0
        var emitted = 0
        val blocks = (total / 65536).toInt()
        for (i in 0 until blocks) {
            downloaded += 65536
            now += 2000L / blocks
            val pct = 30 + ((downloaded.toDouble() / total) * 40).toInt()
            val text = "Descargando audio: ${String.format(java.util.Locale.US, "%.1f", downloaded / 1048576.0)} / 10.0 MB..."
            calls++
            if (t.shouldEmit("a", pct, text)) emitted++
        }
        println("BENCH progress: llamadas=$calls emitidas=$emitted (antes: emitidas=$calls)")
        assertTrue("Debe reducir notablemente las emisiones", emitted <= 45)
        assertTrue(emitted >= 30) // sigue habiendo progreso visible
    }

    private fun item(i: Int, status: QueueStatus = QueueStatus.QUEUED, progress: Int = 0) = QueueItem(
        id = "id$i", url = "https://youtu.be/v$i", videoId = "v$i", title = "Title $i", artist = "Artist $i",
        album = "Album $i", status = status, progressPercent = progress, lyrics = "la la la $i"
    )

    @Test
    fun signature_ignoresProgressButDetectsPersistedChanges() {
        val base = (0 until 10).map { item(it) }
        val sig = queuePersistenceSignature(base)
        val progressOnly = base.map { it.copy(progressPercent = 55, progressStatusText = "otro texto") }
        assertEquals(sig, queuePersistenceSignature(progressOnly))
        assertNotEquals(sig, queuePersistenceSignature(base.map { it.copy(status = QueueStatus.COMPLETED) }))
        assertNotEquals(sig, queuePersistenceSignature(base.map { it.copy(title = it.title + "!") }))
        assertNotEquals(sig, queuePersistenceSignature(base.map { it.copy(isUserEdited = true) }))
        assertNotEquals(sig, queuePersistenceSignature(base.drop(1)))
        assertNotEquals(sig, queuePersistenceSignature(base.map { it.copy(endTimeSeconds = 90L) }))
    }

    @Test
    fun signature_benchmarkAgainstOldStringSignature() {
        val list = (0 until 40).map { item(it, QueueStatus.DOWNLOADING, 40) }
        fun oldSig(l: List<QueueItem>) = l.joinToString("|") {
            "${it.id}:${it.status}:${it.videoId}:${it.title}:${it.artist}:${it.album}:${it.errorMessage}:${it.lyrics?.hashCode()}:${it.isUserEdited}:${it.isLyricsUserEdited}:${it.startTimeSeconds}:${it.endTimeSeconds}"
        }
        val iterations = 20000
        // calentamiento
        repeat(2000) { oldSig(list); queuePersistenceSignature(list) }
        var sink = 0L
        val t0 = System.nanoTime()
        repeat(iterations) { sink += oldSig(list).hashCode() }
        val oldNs = System.nanoTime() - t0
        val t1 = System.nanoTime()
        repeat(iterations) { sink += queuePersistenceSignature(list) }
        val newNs = System.nanoTime() - t1
        println("BENCH signature (40 canciones x $iterations): antes=${oldNs / 1_000_000} ms, ahora=${newNs / 1_000_000} ms (sink=$sink)")
        assertTrue(newNs < oldNs)
    }
}
