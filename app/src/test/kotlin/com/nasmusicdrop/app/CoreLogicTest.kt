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
}
