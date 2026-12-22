package com.nasmusicdrop.app.data.local

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

object LocalStorageService {

    data class LocalSaveResult(
        val success: Boolean,
        val localDisplayPath: String = "",
        val fileSizeBytes: Long = 0L,
        val errorMessage: String? = null
    )

    @Volatile
    private var cachedMusicRootEntries: List<File>? = null
    @Volatile
    private var cachedMusicRootAt: Long = 0L
    private const val LOCAL_SCAN_CACHE_TTL_MS = 15_000L

    private fun getMusicRootEntries(musicDir: File): List<File> {
        val now = System.currentTimeMillis()
        val cached = cachedMusicRootEntries
        if (cached != null && (now - cachedMusicRootAt) < LOCAL_SCAN_CACHE_TTL_MS) {
            return cached
        }
        val entries = musicDir.listFiles()?.toList() ?: emptyList()
        cachedMusicRootEntries = entries
        cachedMusicRootAt = now
        return entries
    }

    private fun sanitizeFilename(name: String): String {
        val cleaned = name
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "Desconocido" else cleaned
    }

    private fun getRelativeDirectory(
        artistName: String,
        albumName: String,
        organizeByAlbum: Boolean,
        folderStructure: String = if (organizeByAlbum) "ARTIST_ALBUM" else "ARTIST"
    ): String {
        val safeArtist = sanitizeFilename(artistName)
        val safeAlbum = sanitizeFilename(albumName)
        return when (folderStructure) {
            "NONE" -> "Music"
            "ARTIST_ALBUM" -> if (albumName.isNotBlank() && safeAlbum != "Desconocido") {
                "Music/$safeArtist/$safeAlbum"
            } else {
                "Music/$safeArtist"
            }
            else -> if (organizeByAlbum && albumName.isNotBlank() && safeAlbum != "Desconocido") {
                "Music/$safeArtist/$safeAlbum"
            } else {
                "Music/$safeArtist"
            }
        }
    }

    private data class IndexedTrack(val relativePath: String, val folderName: String, val fileName: String)
    private data class LocalLibraryIndex(val builtAtMs: Long, val tracks: List<IndexedTrack>)

    private const val LOCAL_INDEX_TTL_MS = 30_000L
    @Volatile
    private var cachedIndex: LocalLibraryIndex? = null

    fun invalidateLocalIndex() {
        cachedIndex = null
    }

    private fun getOrBuildLocalIndex(musicDir: File): LocalLibraryIndex {
        val existing = cachedIndex
        val now = System.currentTimeMillis()
        if (existing != null && now - existing.builtAtMs < LOCAL_INDEX_TTL_MS) {
            return existing
        }
        val audioExts = setOf("m4a", "aac", "flac", "mp3")
        val tracks = mutableListOf<IndexedTrack>()
        val rootEntries = musicDir.listFiles() ?: emptyArray()
        for (entry in rootEntries) {
            if (entry.isFile && entry.length() > 0 && entry.extension.lowercase() in audioExts) {
                tracks.add(IndexedTrack("Music/${entry.name}", "", entry.name))
            } else if (entry.isDirectory) {
                val artistChildren = entry.listFiles() ?: continue
                for (child in artistChildren) {
                    if (child.isFile && child.length() > 0 && child.extension.lowercase() in audioExts) {
                        tracks.add(IndexedTrack("Music/${entry.name}/${child.name}", entry.name, child.name))
                    } else if (child.isDirectory) {
                        val albumChildren = child.listFiles() ?: continue
                        for (sub in albumChildren) {
                            if (sub.isFile && sub.length() > 0 && sub.extension.lowercase() in audioExts) {
                                tracks.add(IndexedTrack("Music/${entry.name}/${child.name}/${sub.name}", entry.name, sub.name))
                            }
                        }
                    }
                }
            }
        }
        val built = LocalLibraryIndex(now, tracks)
        cachedIndex = built
        return built
    }

    suspend fun checkTrackExistsLocally(
        context: Context,
        artistName: String,
        trackTitle: String,
        albumName: String = "",
        organizeByAlbum: Boolean = false,
        folderStructure: String = if (organizeByAlbum) "ARTIST_ALBUM" else "ARTIST"
    ): String? = withContext(Dispatchers.IO) {
        val artistVariants = com.nasmusicdrop.app.data.repository.DuplicateMatcher.extractArtistVariants(artistName)
        val safeTitle = sanitizeFilename(trackTitle)
        val relativeDir = getRelativeDirectory(artistName, albumName, organizeByAlbum, folderStructure)

        try {
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val audioExts = listOf("m4a", "aac", "flac", "mp3")

            // 1. Comprobación directa rápida por ruta esperada
            for (artist in artistVariants) {
                val safeArtist = sanitizeFilename(artist)
                val subPath = getRelativeDirectory(artist, albumName, organizeByAlbum, folderStructure)
                    .removePrefix("Music/").removePrefix("Music").trimStart('/')
                for (ext in audioExts) {
                    val targetFilename = "$safeArtist - $safeTitle.$ext"
                    val directFile = if (subPath.isEmpty()) File(musicDir, targetFilename) else File(musicDir, "$subPath/$targetFilename")
                    if (directFile.exists() && directFile.length() > 0) {
                        return@withContext if (subPath.isEmpty()) "Music/$targetFilename" else "Music/$subPath/$targetFilename"
                    }
                }
            }

            // 2. Búsqueda sobre el índice cacheado de la biblioteca local (evita re-escanear en cada canción de una lista)
            val index = getOrBuildLocalIndex(musicDir)
            for (t in index.tracks) {
                if (t.folderName.isEmpty()) {
                    if (com.nasmusicdrop.app.data.repository.DuplicateMatcher.doesFilenameMatchTitle(t.fileName, trackTitle) &&
                        com.nasmusicdrop.app.data.repository.DuplicateMatcher.doesArtistFolderMatch(t.fileName, artistName)
                    ) {
                        return@withContext t.relativePath
                    }
                } else {
                    if (com.nasmusicdrop.app.data.repository.DuplicateMatcher.doesArtistFolderMatch(t.folderName, artistName) &&
                        com.nasmusicdrop.app.data.repository.DuplicateMatcher.doesFilenameMatchTitle(t.fileName, trackTitle)
                    ) {
                        return@withContext t.relativePath
                    }
                }
            }

            // 3. Fallback puntual a MediaStore solo si el índice no encontró coincidencia
            val primarySafeArtist = sanitizeFilename(artistVariants.firstOrNull() ?: artistName)
            val targetFilenames = audioExts.map { ext -> "$primarySafeArtist - $safeTitle.$ext" }
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME
            )
            val placeholders = targetFilenames.joinToString(",") { "?" }
            val selection = "${MediaStore.Audio.Media.DISPLAY_NAME} IN ($placeholders)"
            val selectionArgs = targetFilenames.toTypedArray()

            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                    val matchedName = if (nameIdx >= 0) cursor.getString(nameIdx) else targetFilenames.first()
                    return@withContext "$relativeDir/$matchedName"
                }
            }
        } catch (_: Exception) {}

        return@withContext null
    }

    suspend fun saveTrackToDevice(
        context: Context,
        localFile: File,
        artistName: String,
        trackTitle: String,
        albumName: String,
        organizeByAlbum: Boolean,
        coverBytes: ByteArray? = null,
        saveFolderCoverJpg: Boolean = false,
        fileNameFormat: String = "ARTIST_TITLE",
        folderStructure: String = if (organizeByAlbum) "ARTIST_ALBUM" else "ARTIST",
        fileExtension: String = "mp3",
        mimeType: String = "audio/mpeg",
        onProgress: (percent: Int, statusText: String) -> Unit = { _, _ -> }
    ): LocalSaveResult = withContext(Dispatchers.IO) {
        val safeArtist = sanitizeFilename(artistName)
        val safeTitle = sanitizeFilename(trackTitle)
        val cleanExt = fileExtension.trim().trimStart('.').ifBlank { "mp3" }
        val targetFilename = if (fileNameFormat == "TITLE_ONLY") "$safeTitle.$cleanExt" else "$safeArtist - $safeTitle.$cleanExt"
        val relativeDir = getRelativeDirectory(artistName, albumName, organizeByAlbum, folderStructure)
        val displayPath = "$relativeDir/$targetFilename"
        invalidateLocalIndex()

        try {
            onProgress(95, "Guardando en $displayPath...")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Eliminar entrada previa con el mismo nombre y ruta para evitar duplicados tipo "canción (1).mp3"
                deleteExistingMediaStoreEntry(
                    context = context,
                    collectionUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    displayName = targetFilename,
                    relativePath = "$relativeDir/"
                )

                // Android 10+ vía MediaStore con RELATIVE_PATH
                val contentValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, targetFilename)
                    put(MediaStore.Audio.Media.TITLE, trackTitle)
                    put(MediaStore.Audio.Media.ARTIST, artistName)
                    if (albumName.isNotBlank()) {
                        put(MediaStore.Audio.Media.ALBUM, albumName)
                    }
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "$relativeDir/")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }

                val uri: Uri? = context.contentResolver.insert(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    contentValues
                )

                if (uri == null) {
                    return@withContext LocalSaveResult(
                        success = false,
                        errorMessage = "No se pudo crear la entrada en el almacenamiento del dispositivo."
                    )
                }

                val outStream = context.contentResolver.openOutputStream(uri, "w")
                if (outStream == null) {
                    try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
                    return@withContext LocalSaveResult(
                        success = false,
                        errorMessage = "No se pudo abrir el flujo de escritura en el almacenamiento del dispositivo."
                    )
                }

                outStream.use { out ->
                    FileInputStream(localFile).use { input ->
                        val buffer = ByteArray(32768)
                        var bytes: Int
                        var written = 0L
                        val total = localFile.length()
                        while (input.read(buffer).also { bytes = it } != -1) {
                            out.write(buffer, 0, bytes)
                            written += bytes
                            val p = if (total > 0L) 95 + ((written.toDouble() / total) * 4).toInt().coerceIn(0, 4) else 99
                            onProgress(p, "Guardando en $displayPath...")
                        }
                        out.flush()
                    }
                }

                contentValues.clear()
                contentValues.put(MediaStore.Audio.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, contentValues, null, null)

                // Guardar cover.jpg opcional (solo si no existe ya y no está en modo Sin carpetas)
                if (folderStructure != "NONE" && saveFolderCoverJpg && coverBytes != null && coverBytes.isNotEmpty() &&
                    !mediaStoreEntryExists(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "cover.jpg", "$relativeDir/")
                ) {
                    try {
                        val imgValues = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, "cover.jpg")
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            put(MediaStore.Images.Media.RELATIVE_PATH, "$relativeDir/")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val imgUri = context.contentResolver.insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            imgValues
                        )
                        if (imgUri != null) {
                            context.contentResolver.openOutputStream(imgUri, "w")?.use { imgOut ->
                                imgOut.write(coverBytes)
                                imgOut.flush()
                            }
                            imgValues.clear()
                            imgValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                            context.contentResolver.update(imgUri, imgValues, null, null)
                        }
                    } catch (_: Exception) {}
                }

            } else {
                // Fallback directo a carpeta Music en Android 8-9 (API 26-28)
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val subPath = relativeDir.removePrefix("Music/").removePrefix("Music")
                val targetDir = File(musicDir, subPath)
                if (!targetDir.exists()) targetDir.mkdirs()

                val destFile = File(targetDir, targetFilename)
                localFile.copyTo(destFile, overwrite = true)

                if (folderStructure != "NONE" && saveFolderCoverJpg && coverBytes != null && coverBytes.isNotEmpty()) {
                    try {
                        val coverFile = File(targetDir, "cover.jpg")
                        if (!coverFile.exists()) {
                            coverFile.writeBytes(coverBytes)
                        }
                    } catch (_: Exception) {}
                }

                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(destFile.absolutePath),
                    arrayOf("audio/mpeg"),
                    null
                )
            }

            cachedMusicRootEntries = null
            onProgress(100, com.nasmusicdrop.app.data.AppStrings.get(com.nasmusicdrop.app.R.string.local_saved_ok, displayPath))
            return@withContext LocalSaveResult(
                success = true,
                localDisplayPath = displayPath,
                fileSizeBytes = localFile.length()
            )

        } catch (e: Exception) {
            return@withContext LocalSaveResult(
                success = false,
                errorMessage = "Error al guardar en el dispositivo: ${e.localizedMessage ?: e.javaClass.simpleName}"
            )
        }
    }

    private fun deleteExistingMediaStoreEntry(
        context: Context,
        collectionUri: Uri,
        displayName: String,
        relativePath: String
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
            val args = arrayOf(displayName, relativePath)
            context.contentResolver.query(
                collectionUri,
                arrayOf(MediaStore.MediaColumns._ID),
                selection,
                args,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val itemUri = android.content.ContentUris.withAppendedId(collectionUri, id)
                    context.contentResolver.delete(itemUri, null, null)
                }
            }
        } catch (_: Exception) {}
    }

    fun deleteTrackByRemotePath(context: Context, remotePath: String) {
        if (!remotePath.startsWith("Music/")) return
        val rel = remotePath.removePrefix("Music/").trimStart('/')
        if (rel.isBlank() || rel.contains("..")) return
        try {
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val file = File(musicDir, rel)
            if (file.exists()) {
                file.delete()
                cleanupEmptyParentDirs(file.parentFile, musicDir)
            }
            invalidateLocalIndex()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val lastSlash = rel.lastIndexOf('/')
                val displayName = if (lastSlash >= 0) rel.substring(lastSlash + 1) else rel
                val dirPart = if (lastSlash >= 0) "Music/${rel.substring(0, lastSlash)}/" else "Music/"
                deleteExistingMediaStoreEntry(
                    context = context,
                    collectionUri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    displayName = displayName,
                    relativePath = dirPart
                )
            }
        } catch (_: Exception) {}
    }

    private fun cleanupEmptyParentDirs(dir: File?, stopAt: File) {
        var current = dir
        while (current != null && current != stopAt && current.isDirectory) {
            val children = current.listFiles()
            if (children != null && children.isEmpty()) {
                val parent = current.parentFile
                current.delete()
                current = parent
            } else {
                break
            }
        }
    }

    private fun mediaStoreEntryExists(
        context: Context,
        collectionUri: Uri,
        displayName: String,
        relativePath: String
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
            val args = arrayOf(displayName, relativePath)
            context.contentResolver.query(
                collectionUri,
                arrayOf(MediaStore.MediaColumns._ID),
                selection,
                args,
                null
            )?.use { cursor -> cursor.moveToFirst() } ?: false
        } catch (_: Exception) {
            false
        }
    }
}
