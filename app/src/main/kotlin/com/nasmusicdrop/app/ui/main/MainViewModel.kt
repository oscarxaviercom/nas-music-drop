package com.nasmusicdrop.app.ui.main

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nasmusicdrop.app.R
import com.nasmusicdrop.app.data.external.*
import com.nasmusicdrop.app.data.model.*
import com.nasmusicdrop.app.data.nas.SmbNasService
import com.nasmusicdrop.app.data.queue.DownloadQueueManager
import com.nasmusicdrop.app.data.repository.NasSettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = NasSettingsRepository.getInstance(application)
    private val queueManager = DownloadQueueManager.getInstance(application)

    val nasConfig: StateFlow<NasConfig> = repository.configFlow
    val uploadHistory: StateFlow<List<UploadHistoryItem>> = repository.historyFlow
    val queueList: StateFlow<List<QueueItem>> = queueManager.queueList

    private val _selectedTabIndex = MutableStateFlow(0)
    val selectedTabIndex: StateFlow<Int> = _selectedTabIndex.asStateFlow()

    fun selectTab(index: Int) {
        _selectedTabIndex.value = index
    }

    sealed class UpdateUiState {
        data object Idle : UpdateUiState()
        data object Checking : UpdateUiState()
        data class Available(val info: com.nasmusicdrop.app.data.update.ReleaseUpdateInfo) : UpdateUiState()
        data class Downloading(val info: com.nasmusicdrop.app.data.update.ReleaseUpdateInfo, val progress: Int) : UpdateUiState()
        data class UpToDate(val currentVersion: String) : UpdateUiState()
        data class Error(val message: String) : UpdateUiState()
    }

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.nasmusicdrop.app.data.update.AppUpdateManager.cleanOldUpdateApks(getApplication())
        }
        if (nasConfig.value.autoCheckUpdates) {
            checkForUpdates(manual = false)
        }
    }

    fun getCurrentVersionName(): String {
        val app = getApplication<Application>()
        return try {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "2.3.2"
        } catch (_: Exception) {
            "2.3.2"
        }
    }

    fun checkForUpdates(manual: Boolean) {
        if (_updateState.value is UpdateUiState.Checking || _updateState.value is UpdateUiState.Downloading) return
        viewModelScope.launch {
            if (manual) _updateState.value = UpdateUiState.Checking
            val current = getCurrentVersionName()
            when (val res = com.nasmusicdrop.app.data.update.AppUpdateManager.checkForUpdate(current)) {
                is com.nasmusicdrop.app.data.update.UpdateCheckResult.Available -> {
                    _updateState.value = UpdateUiState.Available(res.info)
                }
                is com.nasmusicdrop.app.data.update.UpdateCheckResult.UpToDate -> {
                    if (manual) _updateState.value = UpdateUiState.UpToDate(current)
                }
                is com.nasmusicdrop.app.data.update.UpdateCheckResult.Error -> {
                    if (manual) _updateState.value = UpdateUiState.Error(res.message)
                }
            }
        }
    }

    fun downloadAndInstallUpdate(info: com.nasmusicdrop.app.data.update.ReleaseUpdateInfo) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            _updateState.value = UpdateUiState.Downloading(info, 0)
            val downloadRes = com.nasmusicdrop.app.data.update.AppUpdateManager.downloadAndInstallApk(
                context = app,
                apkUrl = info.apkDownloadUrl,
                expectedSizeBytes = info.apkSizeBytes,
                onProgress = { pct ->
                    _updateState.value = UpdateUiState.Downloading(info, pct)
                }
            )
            downloadRes.onSuccess { apkFile ->
                val launched = com.nasmusicdrop.app.data.update.AppUpdateManager.launchApkInstaller(app, apkFile)
                if (launched) {
                    _updateState.value = UpdateUiState.Idle
                } else {
                    _updateState.value = UpdateUiState.Error(app.getString(R.string.update_perm_needed))
                }
            }.onFailure { err ->
                _updateState.value = UpdateUiState.Error(
                    app.getString(R.string.update_download_failed, err.localizedMessage ?: "error")
                )
            }
        }
    }

    fun dismissUpdateState() {
        _updateState.value = UpdateUiState.Idle
    }

    // Estado para listas de reproducción de YouTube
    private val _isAnalyzingPlaylist = MutableStateFlow(false)
    val isAnalyzingPlaylist: StateFlow<Boolean> = _isAnalyzingPlaylist.asStateFlow()

    private val _playlistDialogData = MutableStateFlow<PlaylistData?>(null)
    val playlistDialogData: StateFlow<PlaylistData?> = _playlistDialogData.asStateFlow()

    // Estado para plataformas externas (Spotify, etc.)
    private val _isResolvingExternal = MutableStateFlow(false)
    val isResolvingExternal: StateFlow<Boolean> = _isResolvingExternal.asStateFlow()

    private val _externalBatchProgress = MutableStateFlow<String?>(null)
    val externalBatchProgress: StateFlow<String?> = _externalBatchProgress.asStateFlow()

    private val _externalCollectionDialogData = MutableStateFlow<ExternalCollection?>(null)
    val externalCollectionDialogData: StateFlow<ExternalCollection?> = _externalCollectionDialogData.asStateFlow()

    private val _externalErrorMessage = MutableStateFlow<Pair<String, String>?>(null)
    val externalErrorMessage: StateFlow<Pair<String, String>?> = _externalErrorMessage.asStateFlow()

    private val _playlistSummaryBanner = MutableStateFlow<String?>(null)
    val playlistSummaryBanner: StateFlow<String?> = _playlistSummaryBanner.asStateFlow()

    private var lastExternalUrl: String? = null

    fun dismissExternalError() {
        _externalErrorMessage.value = null
    }

    fun retryLastExternalUrl() {
        val url = lastExternalUrl ?: return
        _externalErrorMessage.value = null
        handleExternalPlatformUrl(url)
    }

    fun dismissPlaylistSummary() {
        _playlistSummaryBanner.value = null
    }

    // Estado del buscador de YouTube
    val previewPlayer = com.nasmusicdrop.app.data.audio.AudioPreviewManager
    val isQueuePaused: StateFlow<Boolean> = queueManager.isQueuePaused

    init {
        previewPlayer.onTrackCompleted = {
            playNextHistoryItem(autoAdvance = true)
        }
    }

    private val _searchResults = MutableStateFlow<List<SearchResultItem>>(emptyList())
    val searchResults: StateFlow<List<SearchResultItem>> = _searchResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    fun searchYouTube(query: String) {
        val trimmed = query.trim()
        _searchQuery.value = trimmed
        if (trimmed.isBlank()) {
            _searchResults.value = emptyList()
            return
        }

        viewModelScope.launch {
            _isSearching.value = true
            val results = com.nasmusicdrop.app.data.audio.YouTubeExtractor.searchYouTube(trimmed)
            _searchResults.value = results
            _isSearching.value = false
        }
    }

    fun clearSearch() {
        _searchQuery.value = ""
        _searchResults.value = emptyList()
        previewPlayer.stopPreview()
    }

    // Test de conexión NAS
    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()

    private val _connectionTestResult = MutableStateFlow<ConnectionTestResult?>(null)
    val connectionTestResult: StateFlow<ConnectionTestResult?> = _connectionTestResult.asStateFlow()

    fun handleInputUrl(rawText: String) {
        val trimmed = rawText.trim()

        // 1. Comprobar si es un enlace de plataforma externa (Spotify, Apple Music, Deezer, Amazon Music)
        val externalService = ExternalPlatformManager.findService(trimmed)
        if (externalService != null) {
            handleExternalPlatformUrl(trimmed)
            return
        }

        // 2. Comprobar si es un enlace de SoundCloud (descarga directa)
        if (com.nasmusicdrop.app.data.audio.YouTubeExtractor.isSoundCloudUrl(trimmed)) {
            viewModelScope.launch {
                _isAnalyzingPlaylist.value = true
                val resolved = com.nasmusicdrop.app.data.audio.YouTubeExtractor.resolveSoundCloudUrl(trimmed)
                if (resolved.contains("/sets/")) {
                    val data = com.nasmusicdrop.app.data.audio.YouTubeExtractor.fetchSoundCloudPlaylist(resolved)
                    _isAnalyzingPlaylist.value = false
                    if (data != null && data.items.isNotEmpty()) {
                        val enriched = enrichPlaylistDuplicateStatus(data)
                        _isAnalyzingPlaylist.value = false
                        _playlistDialogData.value = enriched
                        return@launch
                    }
                    _isAnalyzingPlaylist.value = false
                } else {
                    _isAnalyzingPlaylist.value = false
                }
                enqueueUrl(resolved)
            }
            return
        }

        // 2. Comprobar si es una playlist de YouTube
        val playlistId = com.nasmusicdrop.app.data.audio.YouTubeExtractor.extractPlaylistId(trimmed)
        if (playlistId != null) {
            viewModelScope.launch {
                _isAnalyzingPlaylist.value = true
                val data = com.nasmusicdrop.app.data.audio.YouTubeExtractor.fetchPlaylist(playlistId)
                if (data != null && data.items.isNotEmpty()) {
                    val enriched = enrichPlaylistDuplicateStatus(data)
                    _isAnalyzingPlaylist.value = false
                    _playlistDialogData.value = enriched
                } else {
                    _isAnalyzingPlaylist.value = false
                    enqueueUrl(trimmed)
                }
            }
        } else {
            enqueueUrl(trimmed)
        }
    }

    private suspend fun enrichPlaylistDuplicateStatus(data: PlaylistData): PlaylistData {
        val config = repository.getConfig()
        if (!config.checkDuplicates || data.items.isEmpty()) return data
        return try {
            val pseudoTracks = data.items.map { item ->
                val cleanArtist = com.nasmusicdrop.app.data.audio.YouTubeExtractor.cleanArtistName(item.uploader)
                val cleanTitle = com.nasmusicdrop.app.data.audio.YouTubeExtractor.cleanTrackTitle(item.title, cleanArtist)
                ExternalTrack(
                    title = cleanTitle,
                    artist = cleanArtist,
                    platform = "YouTube"
                )
            }
            val checked = ExternalPlatformManager.checkTracksAlreadyInLibrary(config, getApplication(), pseudoTracks)
            val updatedItems = data.items.mapIndexed { idx, item ->
                item.copy(isAlreadyInLibrary = checked.getOrNull(idx)?.isAlreadyInLibrary == true)
            }
            data.copy(items = updatedItems)
        } catch (_: Exception) {
            data
        }
    }

    private fun handleExternalPlatformUrl(url: String) {
        lastExternalUrl = url
        val app = getApplication<Application>()
        viewModelScope.launch {
            _isResolvingExternal.value = true
            _externalBatchProgress.value = app.getString(R.string.vm_connecting_platform)

            val result = ExternalPlatformManager.resolve(url)

            when (result) {
                is ExternalResult.Track -> {
                    _externalBatchProgress.value = app.getString(R.string.vm_checking_duplicates)
                    resolveAndEnqueueSingleExternalTrack(result.track)
                    _isResolvingExternal.value = false
                    _externalBatchProgress.value = null
                }
                is ExternalResult.Collection -> {
                    _externalBatchProgress.value = app.getString(R.string.vm_checking_library, result.collection.tracks.size)
                    val config = repository.getConfig()
                    val processedTracks = ExternalPlatformManager.checkTracksAlreadyInLibrary(
                        config = config,
                        context = app,
                        tracks = result.collection.tracks
                    )
                    _isResolvingExternal.value = false
                    _externalBatchProgress.value = null
                    _externalCollectionDialogData.value = result.collection.copy(tracks = processedTracks)
                }
                is ExternalResult.Error -> {
                    _isResolvingExternal.value = false
                    _externalBatchProgress.value = null
                    _externalErrorMessage.value = Pair(app.getString(R.string.vm_link_load_error), result.message)
                }
            }
        }
    }

    private suspend fun resolveAndEnqueueSingleExternalTrack(track: ExternalTrack) {
        val app = getApplication<Application>()
        val config = repository.getConfig()

        // Comprobación anticipada en la biblioteca
        val isDuplicate = ExternalPlatformManager.checkTrackAlreadyInLibrary(config, app, track)
        if (isDuplicate) {
            queueManager.enqueue(
                rawUrl = track.originalUrl.ifBlank { "https://music.drop" },
                initialTitle = track.title,
                initialArtist = track.artist,
                initialAlbum = track.album,
                initialThumbnailUrl = track.coverUrl,
                isExternalResolved = true,
                initialStatus = QueueStatus.DUPLICATE_FOUND
            )
            return
        }

        // Buscar coincidencia en YouTube
        _externalBatchProgress.value = app.getString(R.string.vm_searching_yt, track.artist, track.title)
        val match = ExternalPlatformManager.searchBestYouTubeMatch(track, config.durationToleranceSeconds.toLong())

        when (match) {
            is YouTubeMatchResult.Success -> {
                queueManager.enqueue(
                    rawUrl = "https://youtu.be/${match.videoId}",
                    initialTitle = track.title,
                    initialArtist = track.artist,
                    initialAlbum = track.album,
                    initialThumbnailUrl = track.coverUrl.ifBlank { match.matchedItem.thumbnailUrl },
                    isExternalResolved = true
                )
            }
            is YouTubeMatchResult.Failure -> {
                queueManager.enqueue(
                    rawUrl = track.originalUrl.ifBlank { "https://music.drop" },
                    initialTitle = track.title,
                    initialArtist = track.artist,
                    initialAlbum = track.album,
                    initialThumbnailUrl = track.coverUrl,
                    isExternalResolved = true,
                    initialStatus = QueueStatus.FAILED,
                    initialErrorMessage = match.reason
                )
            }
        }
    }

    fun enqueueExternalCollection(selectedTrackIds: List<String>) {
        val collection = _externalCollectionDialogData.value ?: return
        _externalCollectionDialogData.value = null

        viewModelScope.launch {
            _isResolvingExternal.value = true
            val config = repository.getConfig()
            val toleranceSec = config.durationToleranceSeconds.toLong()
            val selectedTracks = collection.tracks.filter { it.id in selectedTrackIds }
            val total = selectedTracks.size
            var successCount = 0
            var failedCount = 0

            val app = getApplication<Application>()
            val semaphore = kotlinx.coroutines.sync.Semaphore(2)
            val completed = java.util.concurrent.atomic.AtomicInteger(0)
            val okCounter = java.util.concurrent.atomic.AtomicInteger(0)
            val failCounter = java.util.concurrent.atomic.AtomicInteger(0)
            val rateLimited = java.util.concurrent.atomic.AtomicBoolean(false)
            val matchCache = java.util.concurrent.ConcurrentHashMap<String, YouTubeMatchResult>()

            kotlinx.coroutines.coroutineScope {
                selectedTracks.map { track ->
                    async(kotlinx.coroutines.Dispatchers.IO) {
                        semaphore.acquire()
                        try {
                            val idx = completed.incrementAndGet()
                            _externalBatchProgress.value = app.getString(R.string.vm_locating_yt_batch, idx, total, track.title)

                            val key = "${track.artist.lowercase().trim()}|${track.title.lowercase().trim()}"
                            val match = matchCache[key] ?: ExternalPlatformManager.searchBestYouTubeMatch(track, toleranceSec).also { res ->
                                if (res is YouTubeMatchResult.Success) {
                                    matchCache[key] = res
                                } else if (res is YouTubeMatchResult.Failure && res.reason.contains("429")) {
                                    rateLimited.set(true)
                                }
                            }

                            when (match) {
                                is YouTubeMatchResult.Success -> {
                                    okCounter.incrementAndGet()
                                    queueManager.enqueue(
                                        rawUrl = "https://youtu.be/${match.videoId}",
                                        initialTitle = track.title,
                                        initialArtist = track.artist,
                                        initialAlbum = track.album,
                                        initialThumbnailUrl = track.coverUrl.ifBlank { match.matchedItem.thumbnailUrl },
                                        isExternalResolved = true
                                    )
                                }
                                is YouTubeMatchResult.Failure -> {
                                    failCounter.incrementAndGet()
                                    queueManager.enqueue(
                                        rawUrl = "https://open.spotify.com",
                                        initialTitle = track.title,
                                        initialArtist = track.artist,
                                        initialAlbum = track.album,
                                        initialThumbnailUrl = track.coverUrl,
                                        isExternalResolved = true,
                                        initialStatus = QueueStatus.FAILED,
                                        initialErrorMessage = match.reason
                                    )
                                }
                            }

                            // Ritmo prudente: 250 ms normalmente; frena a 1000 ms si se detecta 429
                            kotlinx.coroutines.delay(if (rateLimited.get()) 1000L else 250L)
                        } finally {
                            semaphore.release()
                        }
                    }
                }.awaitAll()
            }
            successCount = okCounter.get()
            failedCount = failCounter.get()

            _isResolvingExternal.value = false
            _externalBatchProgress.value = null
            val skippedDuplicates = collection.tracks.count { it.isAlreadyInLibrary && it.id !in selectedTrackIds }
            val parts = mutableListOf<String>()
            if (successCount > 0) parts.add(app.getString(R.string.vm_batch_added, successCount))
            if (skippedDuplicates > 0) parts.add(app.getString(R.string.vm_batch_in_library, skippedDuplicates))
            if (failedCount > 0) parts.add(app.getString(R.string.vm_batch_no_match, failedCount))
            if (parts.isNotEmpty()) {
                _playlistSummaryBanner.value = "${collection.title}: ${parts.joinToString(" · ")}"
            }
        }
    }

    fun playHistoryItem(item: com.nasmusicdrop.app.data.model.UploadHistoryItem) {
        if (previewPlayer.currentTrackId.value == item.id) {
            if (previewPlayer.isPlaying.value) previewPlayer.pausePreview() else previewPlayer.resumePreview()
            return
        }

        val reqId = previewPlayer.setLoadingState(item.id, "${item.artist} - ${item.title}")
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val fileToPlay: java.io.File? = if (item.remotePath.startsWith("Music/")) {
                val musicDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC)
                val rel = item.remotePath.removePrefix("Music/")
                val f = java.io.File(musicDir, rel)
                if (f.exists() && f.length() > 0) f else null
            } else {
                val config = repository.getConfig()
                com.nasmusicdrop.app.data.nas.SmbNasService.downloadTrackToCache(
                    config = config,
                    remotePath = item.remotePath,
                    cacheDir = getApplication<android.app.Application>().cacheDir
                )
            }

            if (fileToPlay != null) {
                previewPlayer.playFile(item.id, "${item.artist} - ${item.title}", fileToPlay.absolutePath, reqId)
            } else {
                previewPlayer.stopPreview()
            }
        }
    }

    fun playNextHistoryItem(autoAdvance: Boolean = false) {
        val currentId = previewPlayer.currentTrackId.value ?: return
        val history = uploadHistory.value
        val currentIndex = history.indexOfFirst { it.id == currentId }
        if (currentIndex == -1 || history.size <= 1) return

        val nextIndex = if (currentIndex + 1 < history.size) {
            currentIndex + 1
        } else if (autoAdvance) {
            return // Al llegar al final del historial en reproducción continua, detener
        } else {
            0
        }
        playHistoryItem(history[nextIndex])
    }

    fun playPreviousHistoryItem() {
        val currentId = previewPlayer.currentTrackId.value ?: return
        val history = uploadHistory.value
        val currentIndex = history.indexOfFirst { it.id == currentId }
        if (currentIndex == -1 || history.size <= 1) return

        val prevIndex = if (currentIndex > 0) currentIndex - 1 else history.lastIndex
        playHistoryItem(history[prevIndex])
    }

    fun togglePauseQueue() {
        if (queueManager.isQueuePaused.value) {
            queueManager.resumeQueue()
        } else {
            queueManager.pauseQueue()
        }
    }

    fun dismissExternalCollectionDialog() {
        _externalCollectionDialogData.value = null
    }

    fun enqueuePlaylistItems(selectedVideoIds: List<String>) {
        val playlist = _playlistDialogData.value
        selectedVideoIds.forEach { vid ->
            val trackInfo = playlist?.items?.firstOrNull { it.videoId == vid }
            queueManager.enqueue(
                rawUrl = if (vid.startsWith("http")) vid else "https://youtu.be/$vid",
                initialTitle = trackInfo?.title,
                initialArtist = trackInfo?.uploader,
                initialThumbnailUrl = trackInfo?.thumbnailUrl
            )
        }
        _playlistDialogData.value = null
    }

    fun dismissPlaylistDialog() {
        _playlistDialogData.value = null
    }

    fun selectCandidate(itemId: String, candidate: SongCandidate) {
        queueManager.selectCandidate(itemId, candidate)
    }

    fun updateItemMetadata(
        itemId: String,
        title: String,
        artist: String,
        album: String,
        startTimeSeconds: Long? = null,
        endTimeSeconds: Long? = null
    ) {
        queueManager.updateItemMetadata(itemId, title, artist, album, startTimeSeconds, endTimeSeconds)
    }

    fun enqueueUrl(
        rawUrl: String,
        startTimeSeconds: Long = 0L,
        endTimeSeconds: Long = 0L,
        initialTitle: String? = null,
        initialArtist: String? = null,
        initialThumbnailUrl: String? = null
    ) {
        queueManager.enqueue(rawUrl, startTimeSeconds, endTimeSeconds, initialTitle, initialArtist, initialThumbnailUrl)
    }

    fun retryQueueItem(itemId: String) {
        queueManager.retry(itemId)
    }

    fun retryAllFailed() {
        queueManager.retryAllFailed()
    }

    fun resolveFailedWithYouTubeVideo(itemId: String, videoId: String) {
        queueManager.resolveWithYouTubeVideo(itemId, videoId)
    }

    fun cancelQueueItem(itemId: String) {
        queueManager.cancel(itemId)
    }

    fun skipDuplicate(itemId: String) {
        queueManager.skipDuplicate(itemId)
    }

    fun overwriteDuplicate(itemId: String) {
        queueManager.overwriteDuplicate(itemId)
    }

    fun removeQueueItem(itemId: String) {
        queueManager.remove(itemId)
    }

    fun updateQueueItemLyrics(itemId: String, newLyrics: String?, newSyncedLyrics: String? = null) {
        queueManager.updateItemLyrics(itemId, newLyrics, newSyncedLyrics)
    }

    suspend fun searchAlternativeLyrics(query: String): List<com.nasmusicdrop.app.data.metadata.LrclibService.LyricsCandidate> {
        return com.nasmusicdrop.app.data.metadata.LrclibService.searchLyricsCandidates(query)
    }

    suspend fun searchMetadataCandidates(query: String): List<com.nasmusicdrop.app.data.model.SongCandidate> {
        return com.nasmusicdrop.app.data.metadata.ItunesService.directSearch(query)
    }

    fun editHistoryItem(
        item: UploadHistoryItem,
        newTitle: String,
        newArtist: String,
        newAlbum: String,
        newYear: String,
        newGenre: String,
        newTrackNumber: Int,
        newArtworkUrl: String,
        newLyrics: String?,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<android.app.Application>()
            val config = repository.getConfig()
            val cleanTitle = newTitle.trim().ifBlank { item.title }
            val cleanArtist = newArtist.trim().ifBlank { item.artist }
            val cleanAlbum = newAlbum.trim().ifBlank { cleanTitle }
            val cleanYear = newYear.trim()
            val cleanGenre = newGenre.trim()
            val cleanArtUrl = newArtworkUrl.trim().ifBlank { item.artworkUrl }
            val cleanLyrics = newLyrics?.trim()?.ifBlank { null }

            try {
                if (previewPlayer.currentTrackId.value == item.id) {
                    previewPlayer.stopPreview()
                }

                val isLocal = item.remotePath.startsWith("Music/")
                val currentExt = item.remotePath.substringAfterLast('.', "").lowercase().ifBlank {
                    when (item.audioFormat.uppercase()) {
                        "AAC" -> "m4a"
                        else -> "mp3"
                    }
                }
                val currentMime = when (currentExt) {
                    "m4a", "aac" -> "audio/mp4"
                    else -> "audio/mpeg"
                }
                val sourceFile: java.io.File? = if (isLocal) {
                    val musicDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC)
                    val rel = item.remotePath.removePrefix("Music/")
                    val localFile = java.io.File(musicDir, rel)
                    if (localFile.exists() && localFile.length() > 0) {
                        val tempCopy = java.io.File(app.cacheDir, "edit_src_${System.currentTimeMillis()}.$currentExt")
                        localFile.copyTo(tempCopy, overwrite = true)
                        tempCopy
                    } else null
                } else {
                    SmbNasService.clearCachedTrack(config, item.remotePath, app.cacheDir)
                    SmbNasService.downloadTrackToCache(config, item.remotePath, app.cacheDir)
                }

                if (sourceFile == null || !sourceFile.exists()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        onResult(false, "No se encontró el archivo original (${item.remotePath})")
                    }
                    return@launch
                }

                val coverBytes = if (cleanArtUrl.isNotBlank()) {
                    com.nasmusicdrop.app.data.audio.Id3TagWriter.downloadAndResizeArtwork(cleanArtUrl, 600)
                } else null

                val tagData = com.nasmusicdrop.app.data.audio.Id3TagWriter.TagData(
                    title = cleanTitle,
                    artist = cleanArtist,
                    album = cleanAlbum,
                    year = cleanYear,
                    genre = cleanGenre,
                    trackNumber = newTrackNumber.coerceAtLeast(1),
                    artworkUrl = cleanArtUrl,
                    artworkBytes = coverBytes,
                    lyrics = cleanLyrics
                )
                val taggedFile = if (currentExt == "mp3") {
                    com.nasmusicdrop.app.data.audio.Id3TagWriter.applyId3v23Tags(
                        mp3File = sourceFile,
                        tagData = tagData
                    )
                } else {
                    com.nasmusicdrop.app.data.audio.GenericTagWriter.applyTags(
                        audioFile = sourceFile,
                        tagData = tagData,
                        extension = currentExt
                    )
                }

                var saveSuccess = false
                var newRemotePath = item.remotePath
                var newFileSize = taggedFile.length()
                var errorMsg = ""

                if (isLocal) {
                    val res = com.nasmusicdrop.app.data.local.LocalStorageService.saveTrackToDevice(
                        context = app,
                        localFile = taggedFile,
                        artistName = cleanArtist,
                        trackTitle = cleanTitle,
                        albumName = cleanAlbum,
                        organizeByAlbum = config.organizeByAlbum,
                        coverBytes = coverBytes,
                        saveFolderCoverJpg = config.saveFolderCoverJpg,
                        fileNameFormat = config.fileNameFormat,
                        folderStructure = config.folderStructure,
                        fileExtension = currentExt,
                        mimeType = currentMime
                    )
                    saveSuccess = res.success
                    newRemotePath = res.localDisplayPath
                    newFileSize = res.fileSizeBytes
                    errorMsg = res.errorMessage ?: ""
                    if (saveSuccess && newRemotePath != item.remotePath) {
                        com.nasmusicdrop.app.data.local.LocalStorageService.deleteTrackByRemotePath(app, item.remotePath)
                    }
                } else {
                    val res = SmbNasService.uploadTrack(
                        config = config,
                        localFile = taggedFile,
                        artistName = cleanArtist,
                        songTitle = cleanTitle,
                        albumName = cleanAlbum,
                        artworkBytes = coverBytes,
                        fileExtension = currentExt,
                        onProgress = { _, _ -> }
                    )
                    saveSuccess = res.success
                    newRemotePath = res.remotePath
                    newFileSize = res.fileSizeBytes
                    errorMsg = res.error ?: ""
                    if (saveSuccess && newRemotePath != item.remotePath) {
                        SmbNasService.deleteTrack(config, item.remotePath)
                    }
                    SmbNasService.clearCachedTrack(config, item.remotePath, app.cacheDir)
                }

                try { sourceFile.delete() } catch (_: Exception) {}
                try { taggedFile.delete() } catch (_: Exception) {}

                if (saveSuccess) {
                    val updatedItem = item.copy(
                        title = cleanTitle,
                        artist = cleanArtist,
                        album = cleanAlbum,
                        year = cleanYear,
                        genre = cleanGenre,
                        trackNumber = newTrackNumber.coerceAtLeast(1),
                        artworkUrl = cleanArtUrl,
                        remotePath = newRemotePath,
                        fileSizeBytes = newFileSize,
                        hasLyrics = !cleanLyrics.isNullOrBlank(),
                        coverResolution = if (coverBytes != null) "600x600 px (JPEG)" else item.coverResolution,
                        lyrics = cleanLyrics
                    )
                    repository.updateHistoryItem(updatedItem)
                    queueManager.updateCompletedItemByRemotePath(
                        oldRemotePath = item.remotePath,
                        newTitle = cleanTitle,
                        newArtist = cleanArtist,
                        newAlbum = cleanAlbum,
                        newThumbnailUrl = cleanArtUrl,
                        newRemotePath = newRemotePath
                    )
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        onResult(true, "Canción actualizada y movida a: $newRemotePath")
                    }
                } else {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        onResult(false, errorMsg.ifBlank { "Error al guardar los cambios" })
                    }
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onResult(false, e.localizedMessage ?: "Error al actualizar la canción")
                }
            }
        }
    }

    fun reencodeHistoryItem(
        item: UploadHistoryItem,
        targetFormat: String,
        targetBitrateKbps: Int,
        normalize: Boolean,
        targetLufs: Double,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<android.app.Application>()
            val config = repository.getConfig()
            val fmt = com.nasmusicdrop.app.data.model.sanitizeAudioFormat(targetFormat)
            val safeBitrate = com.nasmusicdrop.app.data.model.sanitizeBitrateForFormat(fmt, targetBitrateKbps)
            val isLocal = item.remotePath.startsWith("Music/")
            val srcExt = item.remotePath.substringAfterLast('.', "mp3").lowercase().ifBlank { "mp3" }

            var sourceFile: java.io.File? = null
            var encodedFile: java.io.File? = null
            var taggedFile: java.io.File? = null

            try {
                if (previewPlayer.currentTrackId.value == item.id) {
                    previewPlayer.stopPreview()
                }

                sourceFile = if (isLocal) {
                    val musicDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC)
                    val rel = item.remotePath.removePrefix("Music/")
                    val localFile = java.io.File(musicDir, rel)
                    if (localFile.exists() && localFile.length() > 0) {
                        val tempCopy = java.io.File(app.cacheDir, "reenc_src_${System.currentTimeMillis()}.$srcExt")
                        localFile.copyTo(tempCopy, overwrite = true)
                        tempCopy
                    } else null
                } else {
                    SmbNasService.clearCachedTrack(config, item.remotePath, app.cacheDir)
                    SmbNasService.downloadTrackToCache(config, item.remotePath, app.cacheDir)
                }

                if (sourceFile == null || !sourceFile.exists()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        onResult(false, "No se encontró el archivo original (${item.remotePath})")
                    }
                    return@launch
                }

                val coverBytes = if (item.artworkUrl.isNotBlank()) {
                    com.nasmusicdrop.app.data.audio.Id3TagWriter.downloadAndResizeArtwork(item.artworkUrl, 600)
                } else null

                val tagData = com.nasmusicdrop.app.data.audio.Id3TagWriter.TagData(
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    year = item.year,
                    genre = item.genre,
                    trackNumber = item.trackNumber.coerceAtLeast(1),
                    artworkUrl = item.artworkUrl,
                    artworkBytes = coverBytes,
                    lyrics = item.lyrics
                )

                val outExt: String
                val outMime: String
                var outBitrate = safeBitrate
                var outOrigLufs = item.originalLufs
                var outGainDb = item.appliedGainDb

                when (fmt) {
                    "AAC" -> {
                        val aacBitrate = if (safeBitrate in listOf(128, 160, 192, 256)) safeBitrate else 192
                        val res = com.nasmusicdrop.app.data.audio.AacM4aEncoder.processAndNormalizeToM4a(
                            context = app,
                            inputFile = sourceFile,
                            normalize = normalize,
                            targetLufs = targetLufs,
                            bitrateKbps = aacBitrate
                        )
                        if (!res.success || res.outputFile == null) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                onResult(false, res.error ?: "Error al recodificar a AAC")
                            }
                            return@launch
                        }
                        encodedFile = res.outputFile
                        outExt = "m4a"
                        outMime = "audio/mp4"
                        outBitrate = res.bitrateKbps
                        outOrigLufs = res.originalLufs
                        outGainDb = res.measuredGainDb
                        taggedFile = com.nasmusicdrop.app.data.audio.GenericTagWriter.applyTags(encodedFile, tagData, outExt)
                    }
                    else -> {
                        val mp3Bitrate = if (safeBitrate in 64..192) safeBitrate else 192
                        val res = com.nasmusicdrop.app.data.audio.AudioNormalizer.processAndNormalize(
                            context = app,
                            inputFile = sourceFile,
                            normalize = normalize,
                            targetLufs = targetLufs,
                            bitrateKbps = mp3Bitrate
                        ) { _, _ -> }
                        if (!res.success || res.outputFile == null) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                onResult(false, res.error ?: "Error al recodificar a MP3")
                            }
                            return@launch
                        }
                        encodedFile = res.outputFile
                        outExt = "mp3"
                        outMime = "audio/mpeg"
                        outBitrate = res.bitrateKbps
                        outOrigLufs = res.originalLufs
                        outGainDb = res.measuredGainDb
                        taggedFile = com.nasmusicdrop.app.data.audio.Id3TagWriter.applyId3v23Tags(encodedFile, tagData)
                    }
                }

                var saveSuccess = false
                var newRemotePath = item.remotePath
                var newFileSize = taggedFile.length()
                var errorMsg = ""

                if (isLocal) {
                    val res = com.nasmusicdrop.app.data.local.LocalStorageService.saveTrackToDevice(
                        context = app,
                        localFile = taggedFile,
                        artistName = item.artist,
                        trackTitle = item.title,
                        albumName = item.album,
                        organizeByAlbum = config.organizeByAlbum,
                        coverBytes = coverBytes,
                        saveFolderCoverJpg = config.saveFolderCoverJpg,
                        fileNameFormat = config.fileNameFormat,
                        folderStructure = config.folderStructure,
                        fileExtension = outExt,
                        mimeType = outMime
                    )
                    saveSuccess = res.success
                    newRemotePath = res.localDisplayPath
                    newFileSize = res.fileSizeBytes
                    errorMsg = res.errorMessage ?: ""
                    if (saveSuccess && newRemotePath != item.remotePath) {
                        com.nasmusicdrop.app.data.local.LocalStorageService.deleteTrackByRemotePath(app, item.remotePath)
                    }
                } else {
                    val res = SmbNasService.uploadTrack(
                        config = config,
                        localFile = taggedFile,
                        artistName = item.artist,
                        songTitle = item.title,
                        albumName = item.album,
                        artworkBytes = coverBytes,
                        fileExtension = outExt,
                        onProgress = { _, _ -> }
                    )
                    saveSuccess = res.success
                    newRemotePath = res.remotePath
                    newFileSize = res.fileSizeBytes
                    errorMsg = res.error ?: ""
                    if (saveSuccess && newRemotePath != item.remotePath) {
                        SmbNasService.deleteTrack(config, item.remotePath)
                    }
                    SmbNasService.clearCachedTrack(config, item.remotePath, app.cacheDir)
                }

                if (saveSuccess) {
                    val updatedItem = item.copy(
                        remotePath = newRemotePath,
                        fileSizeBytes = newFileSize,
                        audioFormat = fmt,
                        bitrateKbps = outBitrate,
                        originalLufs = outOrigLufs,
                        targetLufs = targetLufs,
                        appliedGainDb = outGainDb
                    )
                    repository.updateHistoryItem(updatedItem)
                    queueManager.updateCompletedItemByRemotePath(
                        oldRemotePath = item.remotePath,
                        newTitle = item.title,
                        newArtist = item.artist,
                        newAlbum = item.album,
                        newThumbnailUrl = item.artworkUrl,
                        newRemotePath = newRemotePath
                    )
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        onResult(true, "Recodificado a $fmt ($newRemotePath)")
                    }
                } else {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        onResult(false, errorMsg.ifBlank { "Error al guardar el archivo recodificado" })
                    }
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onResult(false, e.localizedMessage ?: "Error al recodificar la canción")
                }
            } finally {
                try { sourceFile?.delete() } catch (_: Exception) {}
                try { encodedFile?.delete() } catch (_: Exception) {}
                try { if (taggedFile != sourceFile && taggedFile != encodedFile) taggedFile?.delete() } catch (_: Exception) {}
            }
        }
    }

    fun clearCompleted() {
        queueManager.clearCompleted()
    }

    fun clearHistory() {
        repository.clearHistory()
    }

    fun deleteHistoryItem(id: String) {
        repository.deleteHistoryItem(id)
    }

    fun getCacheSizeBytes(): Long {
        return try {
            getApplication<android.app.Application>().cacheDir
                .walkTopDown()
                .filter { it.isFile }
                .sumOf { it.length() }
        } catch (_: Exception) {
            0L
        }
    }

    fun clearAppCache(onDone: (Long) -> Unit = {}) {
        previewPlayer.stopPreview()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val cacheDir = getApplication<android.app.Application>().cacheDir
            val before = getCacheSizeBytes()
            try {
                cacheDir.listFiles()?.forEach { file ->
                    // No borrar archivos activos en curso si existieran, pero el resto sí
                    if (file.isDirectory) {
                        file.deleteRecursively()
                    } else {
                        file.delete()
                    }
                }
            } catch (_: Exception) {}
            val after = getCacheSizeBytes()
            val freed = (before - after).coerceAtLeast(0L)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                onDone(freed)
            }
        }
    }

    fun requeueFromHistory(item: UploadHistoryItem, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val query = "${item.artist} ${item.title}".trim()
            val results = com.nasmusicdrop.app.data.audio.YouTubeExtractor.searchYouTube(query)
            val best = results.firstOrNull()
            if (best != null) {
                queueManager.enqueue(
                    rawUrl = "https://youtu.be/${best.videoId}",
                    initialTitle = item.title,
                    initialArtist = item.artist,
                    initialAlbum = item.album,
                    initialThumbnailUrl = item.artworkUrl.ifBlank { best.thumbnailUrl },
                    isExternalResolved = true
                )
                onResult(true)
            } else {
                onResult(false)
            }
        }
    }

    fun testNasConnection(config: NasConfig? = null) {
        val targetConfig = config ?: nasConfig.value
        viewModelScope.launch {
            _isTestingConnection.value = true
            _connectionTestResult.value = null
            val result = SmbNasService.testConnection(targetConfig)
            _connectionTestResult.value = result
            _isTestingConnection.value = false
        }
    }

    fun dismissConnectionTestDialog() {
        _connectionTestResult.value = null
    }

    fun saveConfig(newConfig: NasConfig) {
        repository.saveConfig(newConfig)
    }

    sealed class RecognitionUiState {
        data object Idle : RecognitionUiState()
        data class Listening(val progress: Float, val amplitude: Float, val isNoisyRetry: Boolean = false) : RecognitionUiState()
        data class Identifying(val isNoisyRetry: Boolean = false) : RecognitionUiState()
        data class MatchFound(val track: ExternalTrack) : RecognitionUiState()
        data object NoMatch : RecognitionUiState()
        data class Error(val message: String) : RecognitionUiState()
    }

    private val _recognitionState = MutableStateFlow<RecognitionUiState>(RecognitionUiState.Idle)
    val recognitionState: StateFlow<RecognitionUiState> = _recognitionState.asStateFlow()
    private var recognitionJob: kotlinx.coroutines.Job? = null

    fun startAudioRecognition(noisyEnvironment: Boolean = false) {
        previewPlayer.stopPreview()
        recognitionJob?.cancel()
        recognitionJob = viewModelScope.launch {
            _recognitionState.value = RecognitionUiState.Listening(0f, 0f, noisyEnvironment)
            val result = com.nasmusicdrop.app.data.recognition.ShazamRecognizer.recordAndRecognize(
                context = getApplication(),
                noisyEnvironment = noisyEnvironment,
                onListeningProgress = { prog, amp, isNoisyRetry ->
                    _recognitionState.value = RecognitionUiState.Listening(prog, amp, isNoisyRetry)
                },
                onAnalyzing = { isNoisyRetry ->
                    _recognitionState.value = RecognitionUiState.Identifying(isNoisyRetry)
                }
            )
            _recognitionState.value = when (result) {
                is com.nasmusicdrop.app.data.recognition.ShazamRecognizer.RecognitionResult.Success ->
                    RecognitionUiState.MatchFound(result.track)
                is com.nasmusicdrop.app.data.recognition.ShazamRecognizer.RecognitionResult.NoMatch ->
                    RecognitionUiState.NoMatch
                is com.nasmusicdrop.app.data.recognition.ShazamRecognizer.RecognitionResult.Error ->
                    RecognitionUiState.Error(result.message)
            }
        }
    }

    fun cancelAudioRecognition() {
        recognitionJob?.cancel()
        recognitionJob = null
        _recognitionState.value = RecognitionUiState.Idle
    }

    fun dismissAudioRecognition() {
        _recognitionState.value = RecognitionUiState.Idle
    }

    fun enqueueRecognizedTrack(track: ExternalTrack) {
        _recognitionState.value = RecognitionUiState.Idle
        viewModelScope.launch {
            _isResolvingExternal.value = true
            _externalBatchProgress.value = getApplication<Application>().getString(R.string.vm_locating_yt_single, track.artist, track.title)
            resolveAndEnqueueSingleExternalTrack(track)
            _isResolvingExternal.value = false
            _externalBatchProgress.value = null
        }
    }

    fun exportBackupJson(): String = repository.exportBackupJson()

    fun importBackupJson(jsonStr: String) = repository.importBackupJson(jsonStr)

    override fun onCleared() {
        recognitionJob?.cancel()
        previewPlayer.stopPreview()
        super.onCleared()
    }
}
