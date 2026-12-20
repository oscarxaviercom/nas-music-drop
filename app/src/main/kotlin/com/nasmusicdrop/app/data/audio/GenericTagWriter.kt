package com.nasmusicdrop.app.data.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.AndroidArtwork
import java.io.File
import java.nio.ByteBuffer

/**
 * Escritor de metadatos y carátula para contenedores no-MP3 (.m4a, .flac) usando JAudioTagger.
 * Para .m4a incluye fallback de remux sin recodificar (MediaExtractor -> MediaMuxer) por si el stream
 * de YouTube (itag 140) viene como MP4 fragmentado (fMP4), que JAudioTagger 2.2.3 no soporta directamente.
 */
object GenericTagWriter {

    private const val TAG = "GenericTagWriter"

    fun applyTags(
        audioFile: File,
        tagData: Id3TagWriter.TagData,
        extension: String
    ): File {
        val ext = extension.trim().trimStart('.').lowercase()

        // Para .m4a usamos nuestro escritor puro Kotlin de átomos MP4 (moov -> udta -> meta -> ilst),
        // mucho más fiable en Android que JAudioTagger 2.2.3. Si el origen es fMP4, remuxeamos primero sin pérdida.
        if (ext == "m4a") {
            val taggedDirect = File(audioFile.parentFile, "tagged_mp4_${System.currentTimeMillis()}.m4a")
            if (Mp4TagWriter.writeTags(audioFile, taggedDirect, tagData)) {
                Log.i(TAG, "Tags/carátula escritos en .m4a con Mp4TagWriter (${taggedDirect.length()} bytes)")
                return taggedDirect
            }
            try { taggedDirect.delete() } catch (_: Exception) {}

            val remuxed = File(audioFile.parentFile, "remux_${System.currentTimeMillis()}.m4a")
            val taggedAfterRemux = File(audioFile.parentFile, "tagged_mp4_rmx_${System.currentTimeMillis()}.m4a")
            return try {
                if (remuxToStandardM4a(audioFile, remuxed) && Mp4TagWriter.writeTags(remuxed, taggedAfterRemux, tagData)) {
                    try { remuxed.delete() } catch (_: Exception) {}
                    Log.i(TAG, "Tags/carátula escritos en .m4a tras remux sin recodificar (${taggedAfterRemux.length()} bytes)")
                    taggedAfterRemux
                } else {
                    try { remuxed.delete() } catch (_: Exception) {}
                    try { taggedAfterRemux.delete() } catch (_: Exception) {}
                    audioFile
                }
            } catch (e: Exception) {
                Log.w(TAG, "Fallback remux .m4a falló: ${e.javaClass.simpleName}: ${e.message}")
                try { remuxed.delete() } catch (_: Exception) {}
                try { taggedAfterRemux.delete() } catch (_: Exception) {}
                audioFile
            }
        }

        return tryWriteTags(audioFile, tagData, ext) ?: audioFile
    }

    private fun tryWriteTags(
        sourceFile: File,
        tagData: Id3TagWriter.TagData,
        ext: String
    ): File? {
        val taggedCopy = File(sourceFile.parentFile, "tagged_${System.currentTimeMillis()}.$ext")
        return try {
            sourceFile.copyTo(taggedCopy, overwrite = true)

            val f = AudioFileIO.read(taggedCopy)
            val tag = f.tagOrCreateAndSetDefault

            fun safeSet(key: FieldKey, value: String) {
                if (value.isBlank()) return
                try {
                    tag.setField(key, value)
                } catch (e: Exception) {
                    Log.w(TAG, "Campo $key omitido en .$ext: ${e.javaClass.simpleName}: ${e.message}")
                }
            }

            safeSet(FieldKey.TITLE, tagData.title)
            safeSet(FieldKey.ARTIST, tagData.artist)
            safeSet(FieldKey.ALBUM_ARTIST, tagData.artist)
            safeSet(FieldKey.ALBUM, tagData.album)
            safeSet(FieldKey.YEAR, tagData.year)
            safeSet(FieldKey.GENRE, tagData.genre)
            if (tagData.trackNumber > 0) safeSet(FieldKey.TRACK, tagData.trackNumber.toString())
            if (!tagData.lyrics.isNullOrBlank()) safeSet(FieldKey.LYRICS, tagData.lyrics)

            val coverBytes = tagData.artworkBytes
            if (coverBytes != null && coverBytes.isNotEmpty()) {
                try {
                    val artwork = AndroidArtwork().apply {
                        binaryData = coverBytes
                        mimeType = "image/jpeg"
                        isLinked = false
                        if (ext != "m4a") {
                            pictureType = 3 // Front Cover (Vorbis/FLAC)
                        }
                    }
                    try { tag.deleteArtworkField() } catch (_: Exception) {}
                    tag.setField(artwork)
                } catch (e: Exception) {
                    Log.w(TAG, "Carátula omitida en .$ext: ${e.javaClass.simpleName}: ${e.message}")
                }
            }

            f.commit()
            Log.i(TAG, "Tags/carátula escritos correctamente en .$ext (${taggedCopy.length()} bytes)")
            taggedCopy
        } catch (e: Exception) {
            Log.w(TAG, "No se pudieron incrustar tags en .$ext: ${e.javaClass.simpleName}: ${e.message}", e)
            try { taggedCopy.delete() } catch (_: Exception) {}
            null
        }
    }

    /**
     * Copia los paquetes AAC sin recodificar (0 % pérdida) a un contenedor MP4/M4A estándar no fragmentado.
     */
    private fun remuxToStandardM4a(inputFile: File, outputFile: File): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) return false

            extractor.selectTrack(audioTrackIndex)
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxTrack = muxer.addTrack(format)
            muxer.start()

            val buffer = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                info.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else 0
                muxer.writeSampleData(muxTrack, buffer, info)
                extractor.advance()
            }
            outputFile.exists() && outputFile.length() > 10_000L
        } finally {
            try { extractor.release() } catch (_: Exception) {}
            try { muxer?.stop(); muxer?.release() } catch (_: Exception) {}
        }
    }
}
