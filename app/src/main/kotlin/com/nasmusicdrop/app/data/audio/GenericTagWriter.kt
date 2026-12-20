package com.nasmusicdrop.app.data.audio

import android.util.Log
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.AndroidArtwork
import java.io.File

/**
 * Escritor de metadatos y carátula para contenedores no-MP3 (.m4a, .ogg/.opus) usando JAudioTagger.
 * Para MP3 sigue usándose Id3TagWriter (ID3v2.3).
 */
object GenericTagWriter {

    private const val TAG = "GenericTagWriter"

    fun applyTags(
        audioFile: File,
        tagData: Id3TagWriter.TagData,
        extension: String
    ): File {
        val ext = extension.trim().trimStart('.').lowercase()
        val taggedCopy = File(audioFile.parentFile, "tagged_${System.currentTimeMillis()}.$ext")
        return try {
            audioFile.copyTo(taggedCopy, overwrite = true)

            val f = AudioFileIO.read(taggedCopy)
            val tag = f.tagOrCreateAndSetDefault

            if (tagData.title.isNotBlank()) tag.setField(FieldKey.TITLE, tagData.title)
            if (tagData.artist.isNotBlank()) {
                tag.setField(FieldKey.ARTIST, tagData.artist)
                tag.setField(FieldKey.ALBUM_ARTIST, tagData.artist)
            }
            if (tagData.album.isNotBlank()) tag.setField(FieldKey.ALBUM, tagData.album)
            if (tagData.year.isNotBlank()) tag.setField(FieldKey.YEAR, tagData.year)
            if (tagData.genre.isNotBlank()) tag.setField(FieldKey.GENRE, tagData.genre)
            if (tagData.trackNumber > 0) tag.setField(FieldKey.TRACK, tagData.trackNumber.toString())
            if (!tagData.lyrics.isNullOrBlank()) tag.setField(FieldKey.LYRICS, tagData.lyrics)

            val coverBytes = tagData.artworkBytes
            if (coverBytes != null && coverBytes.isNotEmpty()) {
                val tmpCover = File(audioFile.parentFile, "cover_${System.currentTimeMillis()}.jpg")
                try {
                    tmpCover.writeBytes(coverBytes)
                    val artwork = AndroidArtwork.createArtworkFromFile(tmpCover)
                    artwork.mimeType = "image/jpeg"
                    artwork.pictureType = 3 // Front Cover
                    tag.deleteArtworkField()
                    tag.setField(artwork)
                } finally {
                    try { tmpCover.delete() } catch (_: Exception) {}
                }
            }

            f.commit()
            Log.i(TAG, "Tags/carátula escritos correctamente en .$ext (${taggedCopy.length()} bytes)")
            taggedCopy
        } catch (e: Exception) {
            Log.w(TAG, "No se pudieron incrustar tags en .$ext (se conserva archivo original): ${e.javaClass.simpleName}: ${e.message}")
            try { taggedCopy.delete() } catch (_: Exception) {}
            audioFile
        }
    }
}
