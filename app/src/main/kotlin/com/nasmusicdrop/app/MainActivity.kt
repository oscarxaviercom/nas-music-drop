package com.nasmusicdrop.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.nasmusicdrop.app.ui.main.HistoryScreen
import com.nasmusicdrop.app.ui.main.MainScreen
import com.nasmusicdrop.app.ui.main.MainViewModel
import com.nasmusicdrop.app.ui.main.SearchScreen
import com.nasmusicdrop.app.ui.main.SettingsScreen
import com.nasmusicdrop.app.ui.theme.NASMusicDropTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val pendingExternalUrl = androidx.compose.runtime.mutableStateOf<String?>(null)
    private val clipboardSuggestion = mutableStateOf<String?>(null)
    private var lastOfferedClipboardUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        com.nasmusicdrop.app.data.AppStrings.init(applicationContext)
        updateTaskDescription()

        // Solicitar permiso de notificaciones en Android 13+ para el servicio en segundo plano
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        // Manejar Intent inicial si la app fue abierta desde "Compartir" de YouTube
        handleIncomingIntent(intent)

        setContent {
            val nasConfig by viewModel.nasConfig.collectAsState()
            val isDarkTheme = when (nasConfig.themeMode) {
                "LIGHT" -> false
                "DARK" -> true
                else -> androidx.compose.foundation.isSystemInDarkTheme()
            }
            DisposableEffect(isDarkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDarkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDarkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                )
                onDispose {}
            }
            NASMusicDropTheme(darkTheme = isDarkTheme, accentColor = nasConfig.accentColor) {
                val selectedTabIndex by viewModel.selectedTabIndex.collectAsState()
                val updateState by viewModel.updateState.collectAsState()
                val saveableStateHolder = rememberSaveableStateHolder()
                val snackbarHostState = remember { SnackbarHostState() }
                val coroutineScope = rememberCoroutineScope()
                val showMessage: (String) -> Unit = { msg ->
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(msg)
                    }
                }

                LaunchedEffect(updateState) {
                    when (val st = updateState) {
                        is MainViewModel.UpdateUiState.UpToDate -> {
                            showMessage(getString(R.string.update_up_to_date, st.currentVersion))
                            viewModel.dismissUpdateState()
                        }
                        is MainViewModel.UpdateUiState.Error -> {
                            showMessage(st.message)
                            viewModel.dismissUpdateState()
                        }
                        else -> {}
                    }
                }

                val pendingClipUrl by clipboardSuggestion
                LaunchedEffect(pendingClipUrl) {
                    val url = pendingClipUrl ?: return@LaunchedEffect
                    val result = snackbarHostState.showSnackbar(
                        message = "Enlace detectado en el portapapeles",
                        actionLabel = "Descargar",
                        duration = SnackbarDuration.Long
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        viewModel.selectTab(0)
                        viewModel.handleInputUrl(url)
                    }
                    clipboardSuggestion.value = null
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        Column {
                            GlobalAudioMiniPlayer(
                                viewModel = viewModel,
                                onNavigateToSource = { isHistory ->
                                    viewModel.selectTab(if (isHistory) 2 else 1)
                                }
                            )
                            NavigationBar {
                                NavigationBarItem(
                                    selected = selectedTabIndex == 0,
                                    onClick = { viewModel.selectTab(0) },
                                    icon = { Icon(Icons.Default.CloudDownload, contentDescription = androidx.compose.ui.res.stringResource(R.string.nav_download)) },
                                    label = { Text(androidx.compose.ui.res.stringResource(R.string.nav_download)) }
                                )
                                NavigationBarItem(
                                    selected = selectedTabIndex == 1,
                                    onClick = { viewModel.selectTab(1) },
                                    icon = { Icon(Icons.Default.Search, contentDescription = androidx.compose.ui.res.stringResource(R.string.nav_search)) },
                                    label = { Text(androidx.compose.ui.res.stringResource(R.string.nav_search)) }
                                )
                                NavigationBarItem(
                                    selected = selectedTabIndex == 2,
                                    onClick = { viewModel.selectTab(2) },
                                    icon = { Icon(Icons.Default.History, contentDescription = androidx.compose.ui.res.stringResource(R.string.nav_history)) },
                                    label = { Text(androidx.compose.ui.res.stringResource(R.string.nav_history)) }
                                )
                                NavigationBarItem(
                                    selected = selectedTabIndex == 3,
                                    onClick = { viewModel.selectTab(3) },
                                    icon = { Icon(Icons.Default.Settings, contentDescription = androidx.compose.ui.res.stringResource(R.string.nav_settings)) },
                                    label = { Text(androidx.compose.ui.res.stringResource(R.string.nav_settings)) }
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    AnimatedContent(
                        targetState = selectedTabIndex,
                        transitionSpec = {
                            (fadeIn(animationSpec = tween(180)) +
                                scaleIn(initialScale = 0.98f, animationSpec = tween(180))) togetherWith
                                fadeOut(animationSpec = tween(120))
                        },
                        label = "tabTransition"
                    ) { tabIndex ->
                        saveableStateHolder.SaveableStateProvider(tabIndex) {
                            when (tabIndex) {
                                0 -> MainScreen(viewModel = viewModel, modifier = Modifier.padding(innerPadding), onShowMessage = showMessage)
                                1 -> SearchScreen(viewModel = viewModel, modifier = Modifier.padding(innerPadding), onShowMessage = showMessage)
                                2 -> HistoryScreen(viewModel = viewModel, modifier = Modifier.padding(innerPadding), onShowMessage = showMessage)
                                3 -> SettingsScreen(viewModel = viewModel, modifier = Modifier.padding(innerPadding), onShowMessage = showMessage)
                            }
                        }
                    }
                }

                val extUrlToConfirm = pendingExternalUrl.value
                if (!extUrlToConfirm.isNullOrBlank()) {
                    AlertDialog(
                        onDismissRequest = { pendingExternalUrl.value = null },
                        icon = { Icon(Icons.Default.Download, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        title = { Text(androidx.compose.ui.res.stringResource(R.string.common_download), fontWeight = FontWeight.Bold) },
                        text = { Text(extUrlToConfirm) },
                        confirmButton = {
                            Button(onClick = {
                                pendingExternalUrl.value = null
                                viewModel.handleInputUrl(extUrlToConfirm)
                            }) {
                                Text(androidx.compose.ui.res.stringResource(R.string.common_download))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingExternalUrl.value = null }) {
                                Text(androidx.compose.ui.res.stringResource(R.string.common_cancel))
                            }
                        }
                    )
                }

                when (val st = updateState) {
                    is MainViewModel.UpdateUiState.Available -> {
                        AlertDialog(
                            onDismissRequest = { viewModel.dismissUpdateState() },
                            icon = { Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                            title = { Text(androidx.compose.ui.res.stringResource(R.string.update_available_title, st.info.versionName), fontWeight = FontWeight.Bold) },
                            text = {
                                if (st.info.releaseNotes.isNotBlank()) {
                                    Column(
                                        modifier = Modifier
                                            .heightIn(max = 260.dp)
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        Text(
                                            text = formatReleaseNotesMarkdown(st.info.releaseNotes),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            },
                            confirmButton = {
                                val sizeSuffix = if (st.info.apkSizeBytes > 0L) {
                                    " (${String.format(java.util.Locale.US, "%.1f MB", st.info.apkSizeBytes / (1024.0 * 1024.0))})"
                                } else ""
                                Button(onClick = { viewModel.downloadAndInstallUpdate(st.info) }) {
                                    Text("${androidx.compose.ui.res.stringResource(R.string.update_install_btn)}$sizeSuffix")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { viewModel.dismissUpdateState() }) {
                                    Text(androidx.compose.ui.res.stringResource(R.string.update_later_btn))
                                }
                            }
                        )
                    }
                    is MainViewModel.UpdateUiState.Downloading -> {
                        AlertDialog(
                            onDismissRequest = {},
                            icon = { Icon(Icons.Default.Download, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                            title = { Text(androidx.compose.ui.res.stringResource(R.string.update_downloading_title, st.info.versionName, st.progress), fontWeight = FontWeight.Bold) },
                            text = {
                                LinearProgressIndicator(
                                    progress = { st.progress / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            },
                            confirmButton = {}
                        )
                    }
                    else -> {}
                }
            }
        }
    }

    private fun updateTaskDescription() {
        try {
            val appName = getString(R.string.app_name)
            val bmp = android.graphics.BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher)
            if (bmp != null) {
                try {
                    @Suppress("DEPRECATION")
                    setTaskDescription(
                        android.app.ActivityManager.TaskDescription(
                            appName,
                            bmp,
                            0xFF0F172A.toInt()
                        )
                    )
                } finally {
                    bmp.recycle()
                }
            }
        } catch (_: Throwable) {}
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: return
        if (clipText == lastOfferedClipboardUrl) return
        val lower = clipText.lowercase()
        val isSupportedMusicUrl = (lower.startsWith("http://") || lower.startsWith("https://")) && (
            lower.contains("youtube.com/") ||
            lower.contains("youtu.be/") ||
            lower.contains("open.spotify.com/") ||
            lower.contains("spotify.link/") ||
            lower.contains("music.apple.com/") ||
            lower.contains("deezer.com/") ||
            lower.contains("deezer.page.link/") ||
            lower.contains("music.amazon.")
        )
        if (isSupportedMusicUrl) {
            lastOfferedClipboardUrl = clipText
            clipboardSuggestion.value = clipText
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (Intent.ACTION_SEND == intent.action && "text/plain" == intent.type) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                intent.action = null // Consumir el Intent para no duplicar en rotaciones
                viewModel.selectTab(0)
                viewModel.handleInputUrl(sharedText)
            }
        } else if (Intent.ACTION_VIEW == intent.action) {
            val data = intent.data ?: return
            if (data.scheme == "musicdrop") {
                intent.action = null
                when (data.host) {
                    "search" -> {
                        val query = data.getQueryParameter("q")
                        viewModel.selectTab(1)
                        if (!query.isNullOrBlank()) {
                            viewModel.searchYouTube(query)
                        }
                    }
                    "download" -> {
                        val query = data.getQueryParameter("q")
                        viewModel.selectTab(0)
                        if (!query.isNullOrBlank()) {
                            pendingExternalUrl.value = query.trim()
                        }
                    }
                    "paste" -> {
                        viewModel.selectTab(0)
                        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        val clipText = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
                        if (!clipText.isNullOrBlank()) {
                            pendingExternalUrl.value = clipText
                        }
                    }
                }
            }
        }
    }
}


@Composable
fun GlobalAudioMiniPlayer(
    viewModel: MainViewModel,
    onNavigateToSource: (isHistory: Boolean) -> Unit = {}
) {
    val currentPlayingId by viewModel.previewPlayer.currentTrackId.collectAsState()
    if (currentPlayingId == null) return

    val currentTitle by viewModel.previewPlayer.currentTrackTitle.collectAsState()
    val isPlaying by viewModel.previewPlayer.isPlaying.collectAsState()
    val isLoading by viewModel.previewPlayer.isLoading.collectAsState()
    val currentPositionMs by viewModel.previewPlayer.currentPositionMs.collectAsState()
    val durationMs by viewModel.previewPlayer.durationMs.collectAsState()
    val uploadHistory by viewModel.uploadHistory.collectAsState()
    val isHistorySource = uploadHistory.any { it.id == currentPlayingId }
    val isHistoryTrack = isHistorySource && uploadHistory.size > 1

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isHistoryTrack) {
                    IconButton(
                        onClick = { viewModel.playPreviousHistoryItem() },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "Anterior",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                IconButton(
                    onClick = {
                        if (isPlaying) viewModel.previewPlayer.pausePreview()
                        else viewModel.previewPlayer.resumePreview()
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pausar" else "Reproducir",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (isHistoryTrack) {
                    IconButton(
                        onClick = { viewModel.playNextHistoryItem() },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Siguiente",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onNavigateToSource(isHistorySource) }
                ) {
                    Text(
                        text = currentTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val curSec = currentPositionMs / 1000
                    val durSec = durationMs / 1000
                    Text(
                        text = "${com.nasmusicdrop.app.data.audio.YouTubeExtractor.formatTimestamp(curSec)} / ${com.nasmusicdrop.app.data.audio.YouTubeExtractor.formatTimestamp(durSec)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = { viewModel.previewPlayer.stopPreview() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar reproductor", modifier = Modifier.size(18.dp))
                }
            }

            if (durationMs > 0) {
                Slider(
                    value = (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f),
                    onValueChange = { factor ->
                        val targetMs = (factor * durationMs).toLong()
                        viewModel.previewPlayer.seekTo(targetMs)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                )
            }
        }
    }
}

private fun formatReleaseNotesMarkdown(raw: String): androidx.compose.ui.text.AnnotatedString {
    val lines = raw.replace("\r\n", "\n").lines()
    return androidx.compose.ui.text.buildAnnotatedString {
        lines.forEachIndexed { index, rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
                append("\n")
                return@forEachIndexed
            }

            val isHeading = trimmed.startsWith("#")
            val content = when {
                isHeading -> trimmed.trimStart('#').trim()
                trimmed.startsWith("- ") -> "• ${trimmed.drop(2)}"
                trimmed.startsWith("* ") -> "• ${trimmed.drop(2)}"
                else -> rawLine.trimEnd()
            }
                .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
                .replace("``", "`")

            val startIdx = length
            var i = 0
            while (i < content.length) {
                if (content.startsWith("**", i)) {
                    val end = content.indexOf("**", i + 2)
                    if (end != -1) {
                        val inner = content.substring(i + 2, end).replace("`", "")
                        val boldStart = length
                        append(inner)
                        addStyle(
                            androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold),
                            boldStart,
                            length
                        )
                        i = end + 2
                        continue
                    }
                }
                if (content[i] == '*' && (i + 1 < content.length && content[i + 1] != ' ')) {
                    val end = content.indexOf('*', i + 1)
                    if (end != -1 && end > i + 1) {
                        val inner = content.substring(i + 1, end).replace("`", "")
                        val italicStart = length
                        append(inner)
                        addStyle(
                            androidx.compose.ui.text.SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
                            italicStart,
                            length
                        )
                        i = end + 1
                        continue
                    }
                }
                if (content[i] == '`') {
                    val end = content.indexOf('`', i + 1)
                    if (end != -1) {
                        val codeStart = length
                        append(content.substring(i + 1, end))
                        addStyle(
                            androidx.compose.ui.text.SpanStyle(
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                fontWeight = FontWeight.Medium
                            ),
                            codeStart,
                            length
                        )
                        i = end + 1
                        continue
                    }
                }
                append(content[i])
                i++
            }
            if (isHeading && length > startIdx) {
                addStyle(
                    androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold),
                    startIdx,
                    length
                )
            }
            if (index < lines.lastIndex) {
                append("\n")
            }
        }
    }
}
