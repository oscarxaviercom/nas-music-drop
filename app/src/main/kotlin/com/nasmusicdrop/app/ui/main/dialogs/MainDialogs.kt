package com.nasmusicdrop.app.ui.main

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nasmusicdrop.app.R
import com.nasmusicdrop.app.data.external.ExternalCollection
import com.nasmusicdrop.app.data.model.PlaylistData
import com.nasmusicdrop.app.data.model.PlaylistItem
import com.nasmusicdrop.app.data.model.QueueItem
import com.nasmusicdrop.app.data.model.QueueStatus
import com.nasmusicdrop.app.data.model.SongCandidate
import com.nasmusicdrop.app.ui.theme.successColor
import kotlinx.coroutines.launch

@Composable
fun PlaylistSelectorDialog(
    playlistData: PlaylistData,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit
) {
    val initialSelected = remember(playlistData) {
        playlistData.items.filter { !it.isAlreadyInLibrary }.map { it.videoId }
    }
    val selectedIds = remember(playlistData) { mutableStateListOf<String>().apply { addAll(initialSelected) } }
    val allSelected = selectedIds.size == playlistData.items.size
    val alreadyInLibraryCount = playlistData.items.count { it.isAlreadyInLibrary }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.QueueMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = playlistData.title,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (alreadyInLibraryCount > 0)
                        stringResource(R.string.playlist_songs_new, playlistData.items.size, playlistData.items.size - alreadyInLibraryCount)
                    else
                        stringResource(R.string.playlist_songs_found, playlistData.items.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                if (allSelected) {
                                    selectedIds.clear()
                                } else {
                                    selectedIds.clear()
                                    selectedIds.addAll(playlistData.items.map { it.videoId })
                                }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = allSelected,
                            onCheckedChange = { checked ->
                                selectedIds.clear()
                                if (checked) {
                                    selectedIds.addAll(playlistData.items.map { it.videoId })
                                }
                            }
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (allSelected) stringResource(R.string.playlist_select_none) else stringResource(R.string.playlist_select_all),
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    if (alreadyInLibraryCount > 0) {
                        TextButton(
                            onClick = {
                                selectedIds.clear()
                                selectedIds.addAll(playlistData.items.filter { !it.isAlreadyInLibrary }.map { it.videoId })
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(stringResource(R.string.playlist_missing_only), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(playlistData.items, key = { it.videoId }) { track ->
                        val isChecked = selectedIds.contains(track.videoId)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (isChecked) selectedIds.remove(track.videoId)
                                    else selectedIds.add(track.videoId)
                                }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { checked ->
                                    if (checked) selectedIds.add(track.videoId)
                                    else selectedIds.remove(track.videoId)
                                }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            AsyncImage(
                                model = track.thumbnailUrl,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(6.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.uploader,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (track.isAlreadyInLibrary) {
                                    Text(
                                        text = stringResource(R.string.playlist_in_library),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = successColor(),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedIds.toList()) },
                enabled = selectedIds.isNotEmpty()
            ) {
                Text(stringResource(R.string.playlist_add_count, selectedIds.size))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
fun CandidateSelectorDialog(
    initialQuery: String,
    initialCandidates: List<SongCandidate>,
    currentCandidate: SongCandidate?,
    onDismiss: () -> Unit,
    onSelect: (SongCandidate) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf(initialQuery) }
    var candidateList by remember(initialCandidates) { mutableStateOf(initialCandidates) }
    var isSearchingItunes by remember { mutableStateOf(false) }

    // Si la lista de candidatos estaba vacía y tenemos término, buscar automáticamente
    LaunchedEffect(initialQuery) {
        if (candidateList.isEmpty() && initialQuery.isNotBlank()) {
            isSearchingItunes = true
            val results = com.nasmusicdrop.app.data.metadata.ItunesService.directSearch(initialQuery)
            candidateList = results
            isSearchingItunes = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.versions_dialog_title), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
            ) {
                Text(
                    text = stringResource(R.string.versions_dialog_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))

                // Barra de búsqueda en vivo dentro del diálogo
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text(stringResource(R.string.versions_search_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    IconButton(
                        onClick = {
                            if (searchQuery.isNotBlank()) {
                                coroutineScope.launch {
                                    isSearchingItunes = true
                                    val results = com.nasmusicdrop.app.data.metadata.ItunesService.directSearch(searchQuery)
                                    candidateList = results
                                    isSearchingItunes = false
                                }
                            }
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary)
                    ) {
                        if (isSearchingItunes) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Search, contentDescription = stringResource(R.string.nav_search), tint = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (isSearchingItunes) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (candidateList.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(R.string.versions_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(candidateList) { candidate ->
                            val isSelected = currentCandidate?.album == candidate.album && currentCandidate?.title == candidate.title
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(candidate) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AsyncImage(
                                        model = candidate.artworkUrl600,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = candidate.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = candidate.artist,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${candidate.album}${if (candidate.year.isNotBlank()) " (${candidate.year})" else ""}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (isSelected) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.versions_selected_cd), tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        }
    )
}

@Composable
fun ExternalCollectionSelectorDialog(
    collection: ExternalCollection,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit
) {
    // Las pistas que no están en la biblioteca se marcan por defecto
    val initialSelected = remember(collection) {
        collection.tracks.filter { !it.isAlreadyInLibrary }.map { it.id }
    }
    val selectedIds = remember(collection) {
        mutableStateListOf<String>().apply { addAll(initialSelected) }
    }
    val allSelected = selectedIds.size == collection.tracks.size
    val alreadyInLibraryCount = collection.tracks.count { it.isAlreadyInLibrary }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (collection.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = collection.coverUrl,
                        contentDescription = null,
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    val platformColor = when (collection.platform) {
                        "Spotify" -> Color(0xFF1DB954)
                        "Apple Music" -> Color(0xFFFA243C)
                        "Deezer" -> Color(0xFFA238FF)
                        "Amazon Music" -> Color(0xFF00A8E1)
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Surface(
                        color = platformColor.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        val typeLabel = if (collection.type.equals("album", ignoreCase = true)) {
                            stringResource(R.string.collection_type_album)
                        } else {
                            stringResource(R.string.collection_type_playlist)
                        }
                        Text(
                            text = "${collection.platform} · $typeLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = platformColor,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = collection.title,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = collection.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.playlist_songs_new, collection.tracks.size, collection.tracks.size - alreadyInLibraryCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (alreadyInLibraryCount > 0) {
                            TextButton(
                                onClick = {
                                    selectedIds.clear()
                                    selectedIds.addAll(collection.tracks.filter { !it.isAlreadyInLibrary }.map { it.id })
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(stringResource(R.string.playlist_missing_only), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        TextButton(
                            onClick = {
                                if (allSelected) {
                                    selectedIds.clear()
                                } else {
                                    selectedIds.clear()
                                    selectedIds.addAll(collection.tracks.map { it.id })
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = if (allSelected) stringResource(R.string.playlist_select_none) else stringResource(R.string.playlist_select_all),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(collection.tracks, key = { it.id }) { track ->
                        val isChecked = selectedIds.contains(track.id)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (isChecked) selectedIds.remove(track.id)
                                    else selectedIds.add(track.id)
                                }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { checked ->
                                    if (checked) selectedIds.add(track.id)
                                    else selectedIds.remove(track.id)
                                }
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = track.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (track.durationSeconds > 0) {
                                        val min = track.durationSeconds / 60
                                        val sec = track.durationSeconds % 60
                                        Text(
                                            text = " · ${String.format("%d:%02d", min, sec)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (track.isAlreadyInLibrary) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    color = successColor().copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.playlist_in_library_short),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = successColor(),
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedIds.toList()) },
                enabled = selectedIds.isNotEmpty()
            ) {
                Text(stringResource(R.string.collection_download_count, selectedIds.size))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
fun EditMetadataDialog(
    initialTitle: String,
    initialArtist: String,
    initialAlbum: String,
    initialStartTimeSeconds: Long = 0L,
    initialEndTimeSeconds: Long = 0L,
    showTimestamps: Boolean = true,
    showExtraTagFields: Boolean = false,
    initialYear: String = "",
    initialGenre: String = "",
    initialArtworkUrl: String = "",
    confirmButtonText: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (title: String, artist: String, album: String, startTimeSec: Long, endTimeSec: Long) -> Unit = { _, _, _, _, _ -> },
    onConfirmHistory: ((title: String, artist: String, album: String, year: String, genre: String, artworkUrl: String) -> Unit)? = null
) {
    var title by remember { mutableStateOf(initialTitle) }
    var artist by remember { mutableStateOf(initialArtist) }
    var album by remember { mutableStateOf(initialAlbum) }
    var year by remember { mutableStateOf(initialYear) }
    var genre by remember { mutableStateOf(initialGenre) }
    var artworkUrl by remember { mutableStateOf(initialArtworkUrl) }
    var startTimeText by remember {
        mutableStateOf(if (initialStartTimeSeconds > 0) com.nasmusicdrop.app.data.audio.YouTubeExtractor.formatTimestamp(initialStartTimeSeconds) else "00:00")
    }
    var endTimeText by remember {
        mutableStateOf(if (initialEndTimeSeconds > 0) com.nasmusicdrop.app.data.audio.YouTubeExtractor.formatTimestamp(initialEndTimeSeconds) else "")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.metadata_dialog_title), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.metadata_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (showExtraTagFields) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AsyncImage(
                            model = artworkUrl,
                            contentDescription = null,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentScale = ContentScale.Crop
                        )
                        OutlinedTextField(
                            value = artworkUrl,
                            onValueChange = { artworkUrl = it },
                            label = { Text(stringResource(R.string.metadata_artwork_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.metadata_title_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text(stringResource(R.string.metadata_artist_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text(stringResource(R.string.metadata_album_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (showExtraTagFields) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = year,
                            onValueChange = { year = it },
                            label = { Text(stringResource(R.string.metadata_year_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = genre,
                            onValueChange = { genre = it },
                            label = { Text(stringResource(R.string.metadata_genre_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (showTimestamps) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = startTimeText,
                            onValueChange = { startTimeText = it },
                            label = { Text(stringResource(R.string.metadata_start_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )

                        OutlinedTextField(
                            value = endTimeText,
                            onValueChange = { endTimeText = it },
                            label = { Text(stringResource(R.string.metadata_end_label)) },
                            placeholder = { Text("MM:SS") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank() && artist.isNotBlank()) {
                        if (onConfirmHistory != null) {
                            onConfirmHistory(
                                title.trim(),
                                artist.trim(),
                                album.trim(),
                                year.trim(),
                                genre.trim(),
                                artworkUrl.trim()
                            )
                        } else {
                            val parsedStart = com.nasmusicdrop.app.data.audio.YouTubeExtractor.parseTimestampToSeconds(startTimeText)
                            val parsedEnd = if (endTimeText.isNotBlank()) com.nasmusicdrop.app.data.audio.YouTubeExtractor.parseTimestampToSeconds(endTimeText) else 0L
                            onConfirm(title.trim(), artist.trim(), album.trim(), parsedStart, parsedEnd)
                        }
                    }
                },
                enabled = title.isNotBlank() && artist.isNotBlank()
            ) {
                Text(confirmButtonText ?: stringResource(R.string.metadata_apply_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}


@Composable
fun YouTubeManualPickerDialog(
    initialQuery: String,
    onDismiss: () -> Unit,
    onSelectVideo: (String) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var query by remember { mutableStateOf(initialQuery) }
    var results by remember { mutableStateOf<List<com.nasmusicdrop.app.data.model.SearchResultItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        isLoading = true
        results = com.nasmusicdrop.app.data.audio.YouTubeExtractor.searchYouTube(query)
        isLoading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.picker_dialog_title), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.picker_query_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    IconButton(
                        onClick = {
                            if (query.isNotBlank()) {
                                coroutineScope.launch {
                                    isLoading = true
                                    results = com.nasmusicdrop.app.data.audio.YouTubeExtractor.searchYouTube(query)
                                    isLoading = false
                                }
                            }
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary)
                    ) {
                        Icon(Icons.Default.Search, contentDescription = stringResource(R.string.nav_search), tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (isLoading) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (results.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(R.string.picker_no_videos),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(results, key = { it.videoId }) { item ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectVideo(item.videoId) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AsyncImage(
                                        model = item.thumbnailUrl,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(RoundedCornerShape(6.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = item.uploader,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (item.durationSeconds > 0) {
                                                Text(
                                                    text = " · ${com.nasmusicdrop.app.data.audio.YouTubeExtractor.formatTimestamp(item.durationSeconds)}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetadataActionChips(
    hasLyrics: Boolean,
    versionsCount: Int = 0,
    enabled: Boolean = true,
    onLyricsClick: () -> Unit,
    onEditClick: () -> Unit,
    onVersionsClick: () -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Chip Letra
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = if (hasLyrics)
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
            else
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = enabled, onClick = onLyricsClick)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Lyrics,
                    contentDescription = null,
                    tint = if (hasLyrics) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (hasLyrics) stringResource(R.string.queue_lyrics_yes) else stringResource(R.string.queue_lyrics_add),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (hasLyrics) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Chip Editar
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = enabled, onClick = onEditClick)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text(stringResource(R.string.queue_edit), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Chip Versiones
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = enabled, onClick = onVersionsClick)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Album,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                val countText = if (versionsCount > 0) " ($versionsCount)" else ""
                Text(
                    stringResource(R.string.queue_versions, countText),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
fun LyricsEditorDialog(
    initialQuery: String,
    initialLyrics: String?,
    initialSyncedLyrics: String? = null,
    onSearchLyrics: suspend (String) -> List<com.nasmusicdrop.app.data.metadata.LrclibService.LyricsCandidate>,
    onDismiss: () -> Unit,
    onUpdateLyrics: (String?, String?) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var editedLyrics by remember(initialLyrics) { mutableStateOf(initialLyrics ?: "") }
    var currentSyncedLyrics by remember(initialSyncedLyrics) { mutableStateOf(initialSyncedLyrics) }
    var isEditingText by remember { mutableStateOf(false) }

    var lyricsQuery by remember { mutableStateOf(initialQuery) }
    var candidateResults by remember { mutableStateOf<List<com.nasmusicdrop.app.data.metadata.LrclibService.LyricsCandidate>>(emptyList()) }
    var isSearchingLyrics by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Lyrics, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.lyrics_dialog_title),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
            ) {
                // Pestañas
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        label = { Text(stringResource(R.string.lyrics_tab_current)) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = {
                            selectedTab = 1
                            if (candidateResults.isEmpty() && !isSearchingLyrics) {
                                coroutineScope.launch {
                                    isSearchingLyrics = true
                                    candidateResults = onSearchLyrics(lyricsQuery)
                                    isSearchingLyrics = false
                                }
                            }
                        },
                        label = { Text(stringResource(R.string.lyrics_tab_search)) },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (selectedTab == 0) {
                    // Modo 0: Ver / Editar letra actual
                    if (editedLyrics.isNotBlank()) {
                        if (isEditingText) {
                            OutlinedTextField(
                                value = editedLyrics,
                                onValueChange = { editedLyrics = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                textStyle = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .verticalScroll(rememberScrollState())
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = editedLyrics,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 20.sp
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = stringResource(R.string.lyrics_none_assigned),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = {
                                        selectedTab = 1
                                        coroutineScope.launch {
                                            isSearchingLyrics = true
                                            candidateResults = onSearchLyrics(lyricsQuery)
                                            isSearchingLyrics = false
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.lyrics_search_lrclib))
                                }
                            }
                        }
                    }
                } else {
                    // Modo 1: Buscador de letras alternativas en LRCLIB
                    Column(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = lyricsQuery,
                                onValueChange = { lyricsQuery = it },
                                label = { Text(stringResource(R.string.lyrics_search_label)) },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            IconButton(
                                onClick = {
                                    coroutineScope.launch {
                                        isSearchingLyrics = true
                                        candidateResults = onSearchLyrics(lyricsQuery)
                                        isSearchingLyrics = false
                                    }
                                },
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                            ) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = stringResource(R.string.nav_search),
                                    tint = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        if (isSearchingLyrics) {
                            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                            }
                        } else if (candidateResults.isEmpty()) {
                            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.lyrics_none_found), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(candidateResults) { candidate ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = candidate.trackName,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1
                                                )
                                                Text(
                                                    text = "${candidate.artistName}${if (candidate.albumName.isNotBlank()) " · ${candidate.albumName}" else ""}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1
                                                )
                                                if (candidate.isSynced) {
                                                    Text(
                                                        text = stringResource(R.string.lyrics_synced_badge),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = successColor()
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Button(
                                                onClick = {
                                                    editedLyrics = candidate.lyrics
                                                    currentSyncedLyrics = candidate.syncedLyrics
                                                    selectedTab = 0
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                shape = RoundedCornerShape(8.dp)
                                            ) {
                                                Text(stringResource(R.string.lyrics_use_btn), fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onUpdateLyrics(editedLyrics.ifBlank { null }, currentSyncedLyrics)
                    onDismiss()
                }
            ) {
                Text(stringResource(R.string.lyrics_confirm_btn))
            }
        },
        dismissButton = {
            Row {
                if (selectedTab == 0 && editedLyrics.isNotBlank()) {
                    TextButton(onClick = { isEditingText = !isEditingText }) {
                        Text(if (isEditingText) stringResource(R.string.lyrics_view_btn) else stringResource(R.string.lyrics_edit_text_btn))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }
                TextButton(
                    onClick = {
                        onUpdateLyrics(null, null)
                        onDismiss()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.lyrics_delete_btn))
                }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioFormatConfigDialog(
    title: String = "Formato y recodificación",
    initialFormat: String,
    initialBitrateKbps: Int,
    initialNormalize: Boolean = true,
    initialTargetLufs: Double = -14.0,
    showNormalizationOptions: Boolean = true,
    isProcessing: Boolean = false,
    confirmLabel: String = "Aplicar",
    onDismiss: () -> Unit,
    onConfirm: (format: String, bitrateKbps: Int, normalize: Boolean, targetLufs: Double) -> Unit
) {
    var selectedFormat by remember {
        mutableStateOf(com.nasmusicdrop.app.data.model.sanitizeAudioFormat(initialFormat))
    }
    var selectedBitrate by remember {
        mutableIntStateOf(
            com.nasmusicdrop.app.data.model.sanitizeBitrateForFormat(selectedFormat, initialBitrateKbps)
        )
    }
    var normalize by remember { mutableStateOf(initialNormalize) }
    var targetLufs by remember { mutableDoubleStateOf(initialTargetLufs) }

    AlertDialog(
        onDismissRequest = { if (!isProcessing) onDismiss() },
        icon = {
            Icon(Icons.Default.AudioFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        title = {
            Text(title, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Formato de salida",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "AAC" to "AAC (.m4a)",
                        "FLAC" to "FLAC",
                        "MP3" to "MP3"
                    ).forEach { (fmt, label) ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            enabled = !isProcessing,
                            onClick = {
                                selectedFormat = fmt
                                selectedBitrate = com.nasmusicdrop.app.data.model.sanitizeBitrateForFormat(fmt, selectedBitrate)
                            },
                            label = { Text(label, maxLines = 1) }
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                Text(
                    text = "Bitrate / Calidad",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when (selectedFormat) {
                        "FLAC" -> {
                            FilterChip(
                                selected = true,
                                enabled = !isProcessing,
                                onClick = { selectedBitrate = 0 },
                                label = { Text("Lossless (16-bit PCM)") }
                            )
                        }
                        "AAC" -> {
                            listOf(
                                0 to "Original",
                                128 to "128 kbps",
                                160 to "160 kbps",
                                192 to "192 kbps",
                                256 to "256 kbps"
                            ).forEach { (kbps, label) ->
                                FilterChip(
                                    selected = selectedBitrate == kbps,
                                    enabled = !isProcessing,
                                    onClick = { selectedBitrate = kbps },
                                    label = { Text(label, maxLines = 1) }
                                )
                            }
                        }
                        else -> {
                            listOf(128, 160, 192).forEach { kbps ->
                                FilterChip(
                                    selected = selectedBitrate == kbps,
                                    enabled = !isProcessing,
                                    onClick = { selectedBitrate = kbps },
                                    label = { Text("$kbps kbps", maxLines = 1) }
                                )
                            }
                        }
                    }
                }

                Text(
                    text = when (selectedFormat) {
                        "AAC" -> if (selectedBitrate == 0) "Copia directa de itag 140 (128 kbps) sin recodificar." else "Codificación AAC-LC nativa a $selectedBitrate kbps (.m4a) con normalización."
                        "FLAC" -> "Audio sin pérdida (.flac 16-bit) compatible con carátula y etiquetas Vorbis."
                        else -> "MP3 CBR a $selectedBitrate kbps (LAME) con normalización EBU R128 y tags ID3v2.3."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (showNormalizationOptions && !(selectedFormat == "AAC" && selectedBitrate == 0)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Normalizar volumen (EBU R128)",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = normalize,
                            enabled = !isProcessing,
                            onCheckedChange = { normalize = it }
                        )
                    }
                    if (normalize) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(-16.0 to "-16 LUFS", -14.0 to "-14 LUFS", -11.0 to "-11 LUFS").forEach { (lufs, label) ->
                                FilterChip(
                                    selected = targetLufs == lufs,
                                    enabled = !isProcessing,
                                    onClick = { targetLufs = lufs },
                                    label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isProcessing,
                onClick = { onConfirm(selectedFormat, selectedBitrate, normalize, targetLufs) }
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Procesando...")
                } else {
                    Text(confirmLabel)
                }
            }
        },
        dismissButton = {
            OutlinedButton(enabled = !isProcessing, onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
