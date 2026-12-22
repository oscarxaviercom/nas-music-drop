package com.nasmusicdrop.app.data.audio

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Escritor puro Kotlin de metadatos iTunes/MP4 (`moov -> udta -> meta -> ilst`) para archivos `.m4a`.
 * No depende de JAudioTagger ni de FFmpeg; funciona en cualquier Android y es 100% compatible con
 * Symfonium, Ultrasonic, VLC, MediaStore, Windows y macOS.
 */
object Mp4TagWriter {

    private const val TAG = "Mp4TagWriter"

    /**
     * Escribe etiquetas y carátula JPEG en un archivo MP4/M4A estándar (no fragmentado).
     * Devuelve `true` si se escribieron correctamente.
     */
    fun writeTags(
        sourceFile: File,
        destFile: File,
        tagData: Id3TagWriter.TagData
    ): Boolean {
        return try {
            val fileLen = sourceFile.length()
            if (fileLen < 16) return false

            // Leer cajas de nivel superior (ftyp, mdat, moov, free...)
            val boxes = mutableListOf<Triple<String, Long, Long>>() // type, offset, size
            RandomAccessFile(sourceFile, "r").use { raf ->
                var pos = 0L
                val header = ByteArray(8)
                while (pos + 8 <= fileLen) {
                    raf.seek(pos)
                    raf.readFully(header)
                    val bb = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
                    val size32 = bb.int.toLong() and 0xFFFFFFFFL
                    val type = String(header, 4, 4, Charsets.ISO_8859_1)
                    var headerSize = 8L
                    val boxSize = when (size32) {
                        0L -> fileLen - pos
                        1L -> {
                            val ext = ByteArray(8)
                            raf.readFully(ext)
                            headerSize = 16L
                            ByteBuffer.wrap(ext).order(ByteOrder.BIG_ENDIAN).long
                        }
                        else -> size32
                    }
                    if (boxSize < headerSize || pos + boxSize > fileLen) break
                    boxes.add(Triple(type, pos, boxSize))
                    pos += boxSize
                }
            }

            val moovEntry = boxes.firstOrNull { it.first == "moov" } ?: return false
            val mdatEntry = boxes.firstOrNull { it.first == "mdat" }
            val moovIsAfterMdat = mdatEntry != null && moovEntry.second > mdatEntry.second

            val newUdtaBytes = buildUdtaBox(tagData)

            // Leer el cuerpo original de `moov` y descartar cualquier `udta` previo
            val moovPayloadOriginal = ByteArray((moovEntry.third - 8L).toInt())
            RandomAccessFile(sourceFile, "r").use { raf ->
                raf.seek(moovEntry.second + 8L)
                raf.readFully(moovPayloadOriginal)
            }
            val moovChildrenWithoutUdta = stripTopLevelChild(moovPayloadOriginal, "udta")
            val newMoovPayload = ByteArrayOutputStream(moovChildrenWithoutUdta.size + newUdtaBytes.size).apply {
                write(moovChildrenWithoutUdta)
                write(newUdtaBytes)
            }.toByteArray()

            val oldMoovSize = moovEntry.third
            val newMoovSize = 8L + newMoovPayload.size.toLong()
            val delta = newMoovSize - oldMoovSize

            // Si `moov` está antes de `mdat`, desplazar los chunk offsets (`stco` / `co64`) dentro de `moov`
            val finalMoovPayload = if (!moovIsAfterMdat && delta != 0L) {
                shiftChunkOffsetsInMoov(newMoovPayload, delta)
            } else {
                newMoovPayload
            }

            val newMoovBox = wrapBox("moov", finalMoovPayload)

            // Reconstruir el archivo final
            RandomAccessFile(sourceFile, "r").use { raf ->
                destFile.outputStream().buffered(65536).use { out ->
                    for ((type, offset, size) in boxes) {
                        if (type == "moov") {
                            out.write(newMoovBox)
                        } else {
                            raf.seek(offset)
                            var remaining = size
                            val buf = ByteArray(65536)
                            while (remaining > 0L) {
                                val toRead = minOf(remaining, buf.size.toLong()).toInt()
                                val read = raf.read(buf, 0, toRead)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                remaining -= read
                            }
                        }
                    }
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Error escribiendo átomos MP4: ${e.javaClass.simpleName}: ${e.message}", e)
            try { destFile.delete() } catch (_: Exception) {}
            false
        }
    }

    private fun buildUdtaBox(tagData: Id3TagWriter.TagData): ByteArray {
        val ilstItems = ByteArrayOutputStream()

        fun addTextAtom(atomType: String, text: String?) {
            if (text.isNullOrBlank()) return
            val dataPayload = ByteArrayOutputStream().apply {
                write(byteArrayOf(0, 0, 0, 1)) // data type 1 = UTF-8
                write(byteArrayOf(0, 0, 0, 0)) // locale
                write(text.toByteArray(Charsets.UTF_8))
            }.toByteArray()
            ilstItems.write(wrapBox(atomType, wrapBox("data", dataPayload)))
        }

        addTextAtom("\u00A9nam", tagData.title)
        addTextAtom("\u00A9ART", tagData.artist)
        addTextAtom("aART", tagData.artist)
        addTextAtom("\u00A9alb", tagData.album)
        addTextAtom("\u00A9day", tagData.year)
        addTextAtom("\u00A9gen", tagData.genre)
        addTextAtom("\u00A9lyr", tagData.lyrics)
        addTextAtom("\u00A9cmt", tagData.sourceUrl.trim().takeIf { it.isNotEmpty() })

        if (tagData.trackNumber > 0) {
            val trknPayload = ByteArrayOutputStream().apply {
                DataOutputStream(this).apply {
                    writeInt(0) // type 0 = binary / implicit
                    writeInt(0) // locale
                    writeShort(0)
                    writeShort(tagData.trackNumber)
                    writeShort(0) // total tracks (unknown)
                    writeShort(0)
                }
            }.toByteArray()
            ilstItems.write(wrapBox("trkn", wrapBox("data", trknPayload)))
        }

        val coverBytes = tagData.artworkBytes
        if (coverBytes != null && coverBytes.isNotEmpty()) {
            // Detectar PNG (89 50 4E 47) vs JPEG
            val isPng = coverBytes.size >= 4 &&
                coverBytes[0] == 0x89.toByte() &&
                coverBytes[1] == 0x50.toByte() &&
                coverBytes[2] == 0x4E.toByte() &&
                coverBytes[3] == 0x47.toByte()
            val imgType = if (isPng) 14 else 13 // 13 = JPEG, 14 = PNG
            val covrPayload = ByteArrayOutputStream().apply {
                write(byteArrayOf(0, 0, 0, imgType.toByte()))
                write(byteArrayOf(0, 0, 0, 0)) // locale
                write(coverBytes)
            }.toByteArray()
            ilstItems.write(wrapBox("covr", wrapBox("data", covrPayload)))
        }

        val hdlrPayload = byteArrayOf(
            0, 0, 0, 0, // version + flags
            0, 0, 0, 0, // pre_defined
            'm'.code.toByte(), 'd'.code.toByte(), 'i'.code.toByte(), 'r'.code.toByte(),
            'a'.code.toByte(), 'p'.code.toByte(), 'p'.code.toByte(), 'l'.code.toByte(),
            0, 0, 0, 0,
            0, 0, 0, 0,
            0, 0, 0, 0,
            0
        )

        val metaPayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0)) // FullBox version + flags
            write(wrapBox("hdlr", hdlrPayload))
            write(wrapBox("ilst", ilstItems.toByteArray()))
        }.toByteArray()

        return wrapBox("udta", wrapBox("meta", metaPayload))
    }

    private fun wrapBox(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(total)
        bb.put(type.toByteArray(Charsets.ISO_8859_1), 0, 4)
        bb.put(payload)
        return out
    }

    private fun stripTopLevelChild(containerPayload: ByteArray, typeToRemove: String): ByteArray {
        val out = ByteArrayOutputStream(containerPayload.size)
        var pos = 0
        while (pos + 8 <= containerPayload.size) {
            val bb = ByteBuffer.wrap(containerPayload, pos, 8).order(ByteOrder.BIG_ENDIAN)
            val size = bb.int
            val type = String(containerPayload, pos + 4, 4, Charsets.ISO_8859_1)
            if (size < 8 || pos + size > containerPayload.size) {
                out.write(containerPayload, pos, containerPayload.size - pos)
                break
            }
            if (type != typeToRemove) {
                out.write(containerPayload, pos, size)
            }
            pos += size
        }
        return out.toByteArray()
    }

    private fun shiftChunkOffsetsInMoov(payload: ByteArray, delta: Long): ByteArray {
        val copy = payload.copyOf()
        shiftRecursive(copy, 0, copy.size, delta)
        return copy
    }

    private fun shiftRecursive(data: ByteArray, start: Int, end: Int, delta: Long) {
        var pos = start
        while (pos + 8 <= end) {
            val bb = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.BIG_ENDIAN)
            val size = bb.int
            val type = String(data, pos + 4, 4, Charsets.ISO_8859_1)
            if (size < 8 || pos + size > end) break
            when (type) {
                "trak", "mdia", "minf", "stbl" -> shiftRecursive(data, pos + 8, pos + size, delta)
                "stco" -> {
                    if (pos + 16 <= end) {
                        val count = ByteBuffer.wrap(data, pos + 12, 4).order(ByteOrder.BIG_ENDIAN).int
                        var off = pos + 16
                        repeat(count) {
                            if (off + 4 <= pos + size) {
                                val oldVal = ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
                                val newVal = (oldVal + delta).toInt()
                                ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).putInt(newVal)
                                off += 4
                            }
                        }
                    }
                }
                "co64" -> {
                    if (pos + 16 <= end) {
                        val count = ByteBuffer.wrap(data, pos + 12, 4).order(ByteOrder.BIG_ENDIAN).int
                        var off = pos + 16
                        repeat(count) {
                            if (off + 8 <= pos + size) {
                                val oldVal = ByteBuffer.wrap(data, off, 8).order(ByteOrder.BIG_ENDIAN).long
                                ByteBuffer.wrap(data, off, 8).order(ByteOrder.BIG_ENDIAN).putLong(oldVal + delta)
                                off += 8
                            }
                        }
                    }
                }
            }
            pos += size
        }
    }
}
