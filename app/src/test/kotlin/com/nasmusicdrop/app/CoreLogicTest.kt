package com.nasmusicdrop.app

import com.nasmusicdrop.app.data.audio.YouTubeExtractor
import com.nasmusicdrop.app.data.nas.SmbNasService
import com.nasmusicdrop.app.data.repository.DuplicateMatcher
import com.nasmusicdrop.app.data.update.AppUpdateManager
import org.junit.Assert.*
import org.junit.Test

class CoreLogicTest {

    @Test
    fun duplicateMatcher_handlesAccentsAndMultipleArtists() {
        assertTrue(DuplicateMatcher.doesArtistFolderMatch("Rosalía", "Rosalia"))
        assertTrue(DuplicateMatcher.doesFilenameMatchTitle("Avicii - The Nights (Official Video).mp3", "The Nights"))
        val variants = DuplicateMatcher.extractArtistVariants("fun. feat. Janelle Monáe")
        assertTrue(variants.isNotEmpty())
    }

    @Test
    fun youTubeExtractor_parsesTimestampsAndUrls() {
        assertEquals(95L, YouTubeExtractor.parseTimestampToSeconds("01:35"))
        assertEquals(3661L, YouTubeExtractor.parseTimestampToSeconds("1:01:01"))
        assertEquals(0L, YouTubeExtractor.parseTimestampToSeconds("invalid"))
        assertEquals("01:35", YouTubeExtractor.formatTimestamp(95L))

        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://youtu.be/dQw4w9WgXcQ?t=42"))
        assertEquals(42L, YouTubeExtractor.parseStartTimeSeconds("https://youtu.be/dQw4w9WgXcQ?t=42"))
        assertEquals(90L, YouTubeExtractor.parseStartTimeSeconds("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1m30s"))
    }

    @Test
    fun appUpdateManager_validatesVersionsAndTrustedUrls() {
        assertTrue(AppUpdateManager.isNewerVersion("2.4.1", "2.4.0"))
        assertTrue(AppUpdateManager.isNewerVersion("2.10.0", "2.4.9"))
        assertFalse(AppUpdateManager.isNewerVersion("2.4.1", "2.4.1"))
        assertFalse(AppUpdateManager.isNewerVersion("2.3.9", "2.4.0"))

        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://github.com/oscarxaviercom/nas-music-drop/releases/download/v2.4.1/MusicDrop.apk"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset-2e65be/MusicDrop.apk"))
        assertFalse(AppUpdateManager.isAllowedUpdateUrl("http://github.com/oscarxaviercom/nas-music-drop/MusicDrop.apk"))
        assertFalse(AppUpdateManager.isAllowedUpdateUrl("https://evil.example.com/MusicDrop.apk"))
    }

    @Test
    fun smbNasService_sanitizesPathsAndFilenamesSafely() {
        assertEquals("Music\\Rock", SmbNasService.sanitizeSubPath("../Music/../Rock/"))
        assertEquals("Desconocido", SmbNasService.sanitizeFileName(".."))
        assertEquals("Desconocido", SmbNasService.sanitizeFileName("   "))
        assertEquals("AC_DC", SmbNasService.sanitizeFileName("AC/DC"))
    }

    @Test
    fun audioFormatAndBitrateSanitization() {
        assertEquals("FLAC", com.nasmusicdrop.app.data.model.sanitizeAudioFormat("flac"))
        assertEquals("AAC", com.nasmusicdrop.app.data.model.sanitizeAudioFormat("unknown"))
        assertEquals("AAC", com.nasmusicdrop.app.data.model.sanitizeAudioFormat("OPUS"))
        assertEquals(0, com.nasmusicdrop.app.data.model.sanitizeBitrateForFormat("FLAC", 192))
        assertEquals(256, com.nasmusicdrop.app.data.model.sanitizeBitrateForFormat("AAC", 256))
        assertEquals(192, com.nasmusicdrop.app.data.model.sanitizeBitrateForFormat("MP3", 320))
    }

    @Test
    fun flacFrameStartsWithSyncCode() {
        val left = ShortArray(4096) { (it % 1000).toShort() }
        val right = ShortArray(4096) { ((it * 2) % 1000).toShort() }
        val frame = com.nasmusicdrop.app.data.audio.FlacEncoder.encodeVerbatimFlacFrame(
            frameNumber = 0L,
            blockSize = 4096,
            sampleRate = 44100,
            channels = 2,
            left = left,
            right = right
        )
        assertEquals(0xFF.toByte(), frame[0])
        assertEquals(0xF8.toByte(), frame[1])
        assertTrue(frame.size > 4096 * 4)
    }

    @Test
    fun mp4TagWriter_writesTitleArtistAlbumLyricsAndCoverAtoms() {
        val tmpDir = java.nio.file.Files.createTempDirectory("mp4test").toFile()
        try {
            fun box(type: String, payload: ByteArray): ByteArray {
                val out = ByteArray(8 + payload.size)
                java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.BIG_ENDIAN).apply {
                    putInt(out.size)
                    put(type.toByteArray(Charsets.ISO_8859_1))
                    put(payload)
                }
                return out
            }
            val src = java.io.File(tmpDir, "src.m4a")
            val dst = java.io.File(tmpDir, "dst.m4a")
            val ftyp = box("ftyp", ByteArray(8))
            val mdat = box("mdat", ByteArray(16))
            val moov = box("moov", box("mvhd", ByteArray(16)))
            src.writeBytes(ftyp + mdat + moov)

            val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
            val ok = com.nasmusicdrop.app.data.audio.Mp4TagWriter.writeTags(
                src,
                dst,
                com.nasmusicdrop.app.data.audio.Id3TagWriter.TagData(
                    title = "Unbelievable",
                    artist = "EMF",
                    album = "Schubert Dip",
                    year = "1990",
                    trackNumber = 3,
                    genre = "Rock",
                    artworkUrl = "",
                    artworkBytes = fakeJpeg,
                    lyrics = "You're unbelievable"
                )
            )
            assertTrue("Mp4TagWriter should succeed", ok)
            val written = dst.readBytes()
            val latin1 = String(written, Charsets.ISO_8859_1)
            assertTrue(latin1.contains("udta"))
            assertTrue(latin1.contains("ilst"))
            assertTrue(latin1.contains("\u00A9nam"))
            assertTrue(latin1.contains("\u00A9ART"))
            assertTrue(latin1.contains("\u00A9alb"))
            assertTrue(latin1.contains("\u00A9day"))
            assertTrue(latin1.contains("\u00A9gen"))
            assertTrue(latin1.contains("\u00A9lyr"))
            assertTrue(latin1.contains("covr"))
            assertTrue(latin1.contains("Unbelievable"))
            assertTrue(latin1.contains("Schubert Dip"))
            assertTrue(latin1.contains("You're unbelievable"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
