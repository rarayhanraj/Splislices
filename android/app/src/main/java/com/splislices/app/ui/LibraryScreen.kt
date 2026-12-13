package com.splislices.app.ui

import com.splislices.app.sync.*
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.Crossfade
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.splislices.app.BuildConfig
import com.splislices.app.R
import com.splislices.app.audio.AudioPlayerManager
import com.splislices.app.audio.SongTimeline
import com.splislices.app.audio.SongEdits
import com.splislices.app.library.InstalledVersion
import com.splislices.app.library.LibraryViewModel
import com.splislices.app.library.SongSort
import com.splislices.app.package_loader.StemPackage
import java.util.Locale
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val canvas = Color(0xff131315)
internal val panel = Color(0xff1b1b1d)
internal val secondary = Color(0xffc4c7c8)
internal val muted = Color(0xff8e9192)
internal val border = Color(0xff353437)
private val error = Color(0xffffb4ab)
private val inter = FontFamily(Font(R.font.inter))

private enum class Worker(@StringRes val label: Int) {
    OFFLINE(R.string.worker_offline), STARTING(R.string.worker_starting), READY(R.string.worker_ready),
    BUSY(R.string.worker_busy), ATTENTION(R.string.worker_attention)
}

private sealed interface QueueState {
    data object Queued : QueueState
    data class Uploading(val percent: Int) : QueueState
    data object Processing : QueueState
    data class Downloading(val percent: Int) : QueueState
    data class Preparing(val percent: Int?) : QueueState
    data class Failed(val reason: String) : QueueState
    data object PendingAction : QueueState
    data object Importing : QueueState
}

private data class QueueRow(
    val id: String, val title: String, val artist: String, val state: QueueState, @DrawableRes val cover: Int = 0
)

private val demoRows = listOf(
    QueueRow("demo-0", "No Surprises", "Radiohead", QueueState.Queued, R.drawable.demo_0),
    QueueRow("demo-1", "Basket Case", "Green Day", QueueState.Uploading(42), R.drawable.demo_1),
    QueueRow("demo-2", "Everlong", "Foo Fighters", QueueState.Processing, R.drawable.demo_2),
    QueueRow("demo-3", "Californication", "RHCP", QueueState.Downloading(88), R.drawable.demo_3),
    QueueRow("demo-4", "Hysteria", "Muse", QueueState.Failed("Audio processing failed"), R.drawable.demo_4)
)
private val demoReady = listOf(
    QueueRow("ready-1", "She Looks So Perfect", "5 Seconds of Summer • 5 Seconds of Summer", QueueState.Queued, R.drawable.demo_5),
    QueueRow("ready-2", "Let Down (Remastered)", "Radiohead • OK Computer", QueueState.Queued, R.drawable.demo_6),
    QueueRow("ready-3", "Tarot, Tarot", ".Feast • Membangun & Menghancurkan", QueueState.Queued, R.drawable.demo_7)
)

private sealed interface Sheet {
    data object Add : Sheet
    data object WorkerStatus : Sheet
    data object Sort : Sheet
    data class TrackActions(val id: String, val title: String) : Sheet
    data class QueueActions(val row: QueueRow) : Sheet
    data class Remove(val id: String) : Sheet
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun LibraryApp(library: LibraryViewModel, player: AudioPlayerManager) {
    val songs by library.songs.collectAsState()
    val sort by library.sort.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var demoWorker by remember { mutableStateOf(Worker.READY) }
    val remoteWorker by library.sync.worker.collectAsState()
    val jobs by library.pendingJobs.collectAsState(initial = emptyList())
    val progress by library.sync.progress.collectAsState()
    val device by library.sync.device.collectAsState()
    val lifecycle = (context as androidx.lifecycle.LifecycleOwner).lifecycle
    var reading by remember { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun requestSyncNotifications() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val preferences = context.getSharedPreferences("sync_notification", android.content.Context.MODE_PRIVATE)
        if (preferences.getBoolean("asked", false)) return
        preferences.edit().putBoolean("asked", true).apply()
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    var demo by remember { mutableStateOf(emptyList<QueueRow>()) }
    var demoEnabled by remember { mutableStateOf(false) }
    val worker = if (demoEnabled) demoWorker else Worker.entries[remoteWorker.light().ordinal]
    val realQueue = jobs.filter { it.status != "imported" }.map { item ->
        QueueRow(item.id, item.title, "", when (item.status) {
            "queued" -> QueueState.Queued
            "uploading", "retrying" -> QueueState.Uploading(progress[item.id] ?: 0)
            "processing" -> QueueState.Processing
            "downloading" -> QueueState.Downloading(progress[item.id] ?: 0)
            "preparing" -> QueueState.Preparing(progress[item.id])
            "failed" -> QueueState.Failed(item.error ?: "Audio processing failed")
            else -> QueueState.PendingAction
        })
    }
    var pending by remember { mutableStateOf<QueueRow?>(null) }
    val importProgress = remember { kotlinx.coroutines.flow.MutableStateFlow<Int?>(null) }
    val importingPercent by importProgress.collectAsState()
    val loadingPercent by player.loadProgress.collectAsState()
    var file by remember { mutableStateOf<SourceAudio?>(null) }
    var playerSong by remember { mutableStateOf<PlayerSong?>(null) }
    var opening by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var editor by remember { mutableStateOf<EditorKind?>(null) }
    var demoInfo by remember { mutableStateOf<QueueRow?>(null) }

    fun action(@StringRes message: Int = R.string.package_error, operation: suspend () -> Unit) {
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                snack.showSnackbar(context.getString(message, failure.localizedMessage.orEmpty()))
            }
        }
    }
    fun inspect(id: String) { sheet = null; info = id }
    suspend fun openPlayer(id: String) {
        val version = library.open(id)
        val pkg = version.pkg
        val timeline = withContext(Dispatchers.IO) { SongTimeline.read(pkg) }
        val settings = library.playerSettings(id)
        player.loadPackage(pkg, timeline)
        player.applySettings(settings, isOriginalVersion = version.row.id == id)
        playerSong = PlayerSong(id, version.row.id, pkg, timeline, SongEdits.decode(version.row.edits), settings)
    }
    fun closeInfo() {
        val id = info
        info = null
        if (id != null && playerSong?.songId == id) action {
            val latest = library.open(id)
            val current = playerSong
            if (current != null && current.versionId != latest.row.id) openPlayer(id)
            else if (current != null) current.packageInfo = latest.pkg
        }
    }
    fun cancel(row: QueueRow) {
        val job = jobs.find { it.id == row.id }
        if (job == null) demo = demo.filterNot { it.id == row.id }
        else action { library.sync.cancel(job) }
        sheet = null
    }
    fun clearSource() { file?.local?.parentFile?.deleteRecursively(); file = null }
    fun closeAdd() { sheet = null; if (!reading) clearSource() }

    LaunchedEffect(library) {
        library.refresh()
        library.sync.id()
        library.sync.check(tryStart = false, transfer = false)
        if (library.pendingJobs.first().any { it.status != "failed" }) library.sync.schedule()
    }
    LaunchedEffect(lifecycle, jobs.any { it.status != "failed" }) {
        if (jobs.any { it.status != "failed" }) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                library.sync.enqueue()
                kotlinx.coroutines.delay(10_000)
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && pending == null) action {
            reading = true
            try {
                clearSource()
                val (name, size) = withContext(Dispatchers.IO) { inspectName(context, uri) }
            if (name.endsWith(".stempack.zip", ignoreCase = true) ||
                context.contentResolver.getType(uri) in listOf("application/zip", "application/x-zip-compressed")) {
                sheet = null
                pending = QueueRow("import", name, "", QueueState.Importing)
                try { library.importPackage(uri, onProgress = { importProgress.value = it }) }
                finally { pending = null; importProgress.value = null }
            } else {
                val prepared = withContext(Dispatchers.IO) { prepareAudio(context, uri, name, size) }
                if (sheet == Sheet.Add) file = prepared
                else prepared.local?.parentFile?.deleteRecursively()
            }
            } finally { reading = false }
        }
    }
    fun choose() { picker.launch(arrayOf("audio/*", "application/zip", "application/octet-stream", "*/*")) }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = canvas, surface = canvas, surfaceContainer = panel,
            primary = Color.White, onPrimary = canvas, onSurface = Color.White,
            onSurfaceVariant = secondary, outline = border, error = error
        ),
        typography = Typography(
            bodyLarge = androidx.compose.ui.text.TextStyle(fontFamily = inter, fontSize = 16.sp, lineHeight = 22.sp),
            bodyMedium = androidx.compose.ui.text.TextStyle(fontFamily = inter, fontSize = 14.sp, lineHeight = 18.sp),
            bodySmall = androidx.compose.ui.text.TextStyle(fontFamily = inter, fontSize = 12.sp, lineHeight = 16.sp)
        )
    ) {
        val screen = when {
            playerSong != null && editor != null -> editor
            info != null -> info
            playerSong != null -> playerSong?.versionId
            demoInfo != null -> demoInfo?.id
            else -> null
        }
        val screenOpacity = remember { Animatable(1f) }
        LaunchedEffect(screen) {
            screenOpacity.snapTo(.66f)
            screenOpacity.animateTo(1f, tween(190))
        }
        Surface(Modifier.fillMaxSize().alpha(screenOpacity.value)) {
            BackHandler(info != null || demoInfo != null || searching) {
                when {
                    info != null -> closeInfo()
                    demoInfo != null -> demoInfo = null
                    else -> { searching = false; query = "" }
                }
            }
            val activeSong = playerSong
            val activeEditor = editor
            val infoId = info
            if (activeSong != null && activeEditor != null) {
                SongEditor(activeEditor, activeSong, player, library) { editor = null }
            } else if (infoId != null) {
                SongFileInfo(infoId, library, player, onClose = ::closeInfo)
            } else if (activeSong != null) {
                PlayerScreen(activeSong, player, library,
                    onClose = { player.unload(); playerSong = null },
                    onFileInfo = { player.pause(); info = activeSong.songId },
                    onEdit = { editor = it }
                )
            } else if (demoInfo != null) {
                TrackInfo(null, demoInfo) { demoInfo = null }
            } else {
                val visible = sort.apply(songs.filter {
                    it.title.contains(query.trim(), true) || it.artist.contains(query.trim(), true)
                })
                val queue = (listOfNotNull(pending) + realQueue + demo).filter {
                    it.title.contains(query.trim(), true) || it.artist.contains(query.trim(), true)
                }
                val previewTracks = if (demoEnabled) demoReady.filter {
                    it.title.contains(query.trim(), true) || it.artist.contains(query.trim(), true)
                } else emptyList()
                Scaffold(
                    containerColor = canvas, snackbarHost = { SnackbarHost(snack) },
                    topBar = {
                        Column(Modifier.statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                            Box(Modifier.fillMaxWidth().height(56.dp)) {
                                Text(
                                    stringResource(R.string.library), fontSize = 23.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.CenterStart).combinedClickable(
                                        onClick = {},
                                        onLongClick = if (BuildConfig.DEBUG) {
                                            {
                                                demoEnabled = !demoEnabled
                                                demo = if (demoEnabled) demoRows else emptyList()
                                                demoWorker = Worker.READY
                                            }
                                        } else null
                                    ).padding(vertical = 14.dp)
                                )
                                Row(
                                    Modifier.align(Alignment.Center).heightIn(min = 48.dp).clickable { sheet = Sheet.WorkerStatus },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        Modifier.clip(CircleShape).background(panel).padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        WorkerLight(worker)
                                        Text(stringResource(R.string.engine_status, stringResource(worker.label)), fontSize = 10.sp)
                                        Glyph(R.drawable.fig_chevron)
                                    }
                                }
                                IconButton(onClick = { searching = !searching; if (!searching) query = "" }, modifier = Modifier.align(Alignment.CenterEnd)) {
                                    Crossfade(searching, label = "search icon") { open ->
                                        Glyph(if (open) R.drawable.fig_cancel else R.drawable.fig_search,
                                            stringResource(if (open) R.string.close else R.string.search), size = 19.dp)
                                    }
                                }
                            }
                            AnimatedVisibility(searching) {
                                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.search_tracks)) })
                            }
                            if (opening) {
                                val progress = loadingPercent
                                if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                                else {
                                    Text(stringResource(R.string.preparing_audio_percent, progress), style = MaterialTheme.typography.bodySmall)
                                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    },
                    bottomBar = { LibraryNav() },
                    floatingActionButton = {
                        FloatingActionButton(
                            onClick = { clearSource(); sheet = Sheet.Add }, shape = CircleShape,
                            containerColor = Color.White, contentColor = canvas
                        ) { Glyph(R.drawable.fig_add, stringResource(R.string.add_song)) }
                    }
                ) { padding ->
                    LazyColumn(
                        Modifier.fillMaxSize().padding(padding),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 84.dp)
                    ) {
                        item {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Glyph(R.drawable.fig_tracks)
                                    Text(stringResource(R.string.track_count, songs.size + realQueue.size + demo.size + (if (demoEnabled) demoReady.size else 0) + (if (pending != null) 1 else 0)), style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { sheet = Sheet.Sort }) {
                                    Text(stringResource(sortLabel(sort)), style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.width(4.dp))
                                    Glyph(R.drawable.fig_sort)
                                }
                            }
                        }
                        if (queue.isNotEmpty()) {
                            item { Section(stringResource(R.string.queue_count, queue.size)) }
                            items(queue, key = { it.id }) { row ->
                                TrackRow(
                                    row.title, row.artist,
                                    if (row.state == QueueState.Importing && importingPercent != null)
                                        stringResource(R.string.preparing_audio_percent, importingPercent ?: 0)
                                    else queueLabel(row.state),
                                    row.cover, row.state,
                                    onOpen = null, onMenu = if (row.state != QueueState.Importing) { { sheet = Sheet.QueueActions(row) } } else null,
                                    onCancel = { cancel(row) }, modifier = Modifier.animateItem()
                                )
                            }
                        }
                        if (visible.isNotEmpty() || previewTracks.isNotEmpty()) {
                            item { Section(stringResource(R.string.ready_count, visible.size + previewTracks.size)) }
                            items(visible, key = { it.id }) { song ->
                                TrackRow(
                                    song.title, listOf(song.artist, song.album).filter(String::isNotBlank).joinToString(" • "),
                                    onOpen = {
                                        if (!opening) {
                                            opening = true
                                            action {
                                                try {
                                                    openPlayer(song.id)
                                                } finally { opening = false }
                                            }
                                        }
                                    },
                                    onMenu = { sheet = Sheet.TrackActions(song.id, song.title) },
                                    modifier = Modifier.animateItem()
                                )
                            }
                            items(previewTracks, key = { it.id }) { row ->
                                TrackRow(row.title, row.artist, cover = row.cover, onOpen = { demoInfo = row }, onMenu = null)
                            }
                        } else if (queue.isEmpty()) {
                            item {
                                Column(Modifier.fillMaxWidth().padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Glyph(R.drawable.fig_note)
                                    Spacer(Modifier.height(12.dp))
                                    Text(stringResource(if (query.isBlank()) R.string.empty_library else R.string.no_matches), fontWeight = FontWeight.SemiBold)
                                    if (query.isBlank()) Text(stringResource(R.string.empty_hint), color = muted)
                                }
                            }
                        }
                    }
                }
            }

            val activeSheet = sheet
            if (activeSheet != null) ModalBottomSheet(
                onDismissRequest = { if (activeSheet == Sheet.Add) closeAdd() else sheet = null }, containerColor = panel,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ) {
                val actions = activeSheet is Sheet.TrackActions || activeSheet is Sheet.QueueActions
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = if (actions) 0.dp else 16.dp).padding(bottom = 24.dp)) {
                    when (activeSheet) {
                        Sheet.Add -> if (reading) {
                            SheetTitle(stringResource(R.string.add_song), ::closeAdd)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else AddSong(file, ::choose, ::closeAdd) { model, language ->
                            val selected = file
                            if (selected?.local != null) {
                                file = null
                                sheet = null
                                action {
                                    library.sync.add(selected, model, language)
                                    requestSyncNotifications()
                                }
                            }
                        }
                        Sheet.Sort -> {
                            SheetTitle(stringResource(R.string.sort_tracks)) { sheet = null }
                            SongSort.entries.forEach { option ->
                                Row(Modifier.fillMaxWidth().clickable { action { library.setSort(option); sheet = null } }, verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(option == sort, onClick = null, modifier = Modifier.padding(12.dp))
                                    Text(stringResource(sortLabel(option, detailed = true)))
                                }
                            }
                        }
                        Sheet.WorkerStatus -> {
                            SheetTitle(stringResource(R.string.worker)) { sheet = null }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WorkerLight(worker); Text(stringResource(worker.label))
                            }
                            val seen = remoteWorker.heartbeat?.let { stamp ->
                                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
                                    .withZone(java.time.ZoneId.systemDefault()).format(stamp)
                            }
                            Text(seen?.let { "Last seen: $it" } ?: stringResource(R.string.seen_unknown), color = muted)
                            val waiting = if (demoEnabled) demo.count { it.state == QueueState.Queued }
                                else jobs.count { it.status == "queued" }
                            Text(stringResource(R.string.waiting_count, waiting), color = secondary)
                            val reason = when {
                                remoteWorker.unreachable -> "Server asleep or unreachable"
                                remoteWorker.reason != null -> workerError(remoteWorker.reason)
                                worker == Worker.ATTENTION -> "Worker did not respond after two attempts."
                                else -> null
                            }
                            reason?.let { Text(it, color = error) }
                            OutlinedButton(onClick = {
                                if (demoEnabled) demoWorker = Worker.entries[(demoWorker.ordinal + 1) % Worker.entries.size]
                                else action { library.sync.check(transfer = false); library.sync.schedule() }
                            }) { Text(stringResource(R.string.check_now)) }
                            if (BuildConfig.DEBUG && device.isNotBlank()) Text("Device ID: $device", color = muted)
                            if (!demoEnabled && worker in listOf(Worker.OFFLINE, Worker.ATTENTION)) {
                                TextButton(onClick = {
                                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse("https://www.kaggle.com/code/rayhanrajhendra/splislices-worker")))
                                }) { Text("Open worker on Kaggle") }
                            }
                        }
                        is Sheet.TrackActions -> {
                            Box(Modifier.padding(horizontal = 16.dp)) { SheetTitle(activeSheet.title) { sheet = null } }
                            TrackAction(stringResource(R.string.file_info)) { inspect(activeSheet.id) }
                            TrackAction(stringResource(R.string.remove)) { sheet = Sheet.Remove(activeSheet.id) }
                        }
                        is Sheet.QueueActions -> {
                            Box(Modifier.padding(horizontal = 16.dp)) { SheetTitle(activeSheet.row.title) { sheet = null } }
                            if (activeSheet.row.state is QueueState.Failed) {
                                TrackAction(stringResource(R.string.retry)) {
                                    val job = jobs.find { it.id == activeSheet.row.id }
                                    if (job != null) action { library.sync.retry(job) }
                                    else demo = demo.map { if (it.id == activeSheet.row.id) it.copy(state = QueueState.Queued) else it }
                                    sheet = null
                                }
                                TrackAction(stringResource(R.string.remove)) {
                                    val job = jobs.find { it.id == activeSheet.row.id }
                                    if (job != null) action { library.sync.remove(job) }
                                    else demo = demo.filterNot { it.id == activeSheet.row.id }
                                    sheet = null
                                }
                            } else if (activeSheet.row.state in listOf(QueueState.Queued, QueueState.Processing) ||
                                activeSheet.row.state is QueueState.Uploading) {
                                TrackAction(stringResource(R.string.cancel)) { cancel(activeSheet.row) }
                            }
                            TrackAction(stringResource(R.string.file_info)) { demoInfo = activeSheet.row; sheet = null }
                        }
                        is Sheet.Remove -> {
                            SheetTitle(stringResource(R.string.remove_question)) { sheet = null }
                            Text(stringResource(R.string.remove_message), color = secondary)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { sheet = null }) { Text(stringResource(R.string.cancel)) }
                                TextButton(onClick = { sheet = null; action { library.remove(activeSheet.id) } }) { Text(stringResource(R.string.remove)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Glyph(@DrawableRes icon: Int, description: String? = null, tint: Color? = null, size: androidx.compose.ui.unit.Dp? = null) {
    Image(painterResource(icon), description, modifier = if (size == null) Modifier else Modifier.size(size), colorFilter = tint?.let { ColorFilter.tint(it) })
}

@Composable private fun WorkerLight(state: Worker) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "worker")
    val pulse by transition.animateFloat(
        initialValue = .35f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(if (state == Worker.STARTING) 1_200 else 550),
            androidx.compose.animation.core.RepeatMode.Reverse
        ), label = "worker light"
    )
    val base = Modifier.size(8.dp)
    Box(
        when (state) {
            Worker.ATTENTION -> base.border(1.dp, secondary, CircleShape)
            Worker.OFFLINE -> base.background(muted.copy(alpha = .45f), CircleShape)
            Worker.READY -> base.background(Color.White, CircleShape)
            else -> base.background(Color.White.copy(alpha = pulse), CircleShape)
        }
    )
}

@Composable private fun LibraryNav() {
    Row(
        Modifier.fillMaxWidth().background(canvas).navigationBarsPadding().height(64.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(R.drawable.fig_library to R.string.library, R.drawable.fig_tuner to R.string.tuner, R.drawable.fig_settings to R.string.settings)
            .forEachIndexed { index, (icon, label) ->
                Column(Modifier.alpha(if (index == 0) 1f else .74f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Glyph(icon, size = 21.dp)
                    Text(stringResource(label), fontSize = 12.sp)
                }
            }
    }
}

@Composable private fun TrackAction(label: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
        .clickable(onClick = onClick).padding(horizontal = 24.dp), contentAlignment = Alignment.CenterStart) {
        Text(label)
    }
}

@Composable private fun Section(text: String) {
    Text(text, Modifier.padding(start = 4.dp, top = 12.dp, bottom = 10.dp), color = muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = .45.sp)
}

@Composable private fun TrackRow(
    title: String, artist: String, status: String? = null, @DrawableRes cover: Int = 0, state: QueueState? = null,
    onOpen: (() -> Unit)?, onMenu: (() -> Unit)?, onCancel: (() -> Unit)? = null, modifier: Modifier = Modifier
) {
    val failed = state is QueueState.Failed
    val row = modifier.fillMaxWidth().heightIn(min = if (status == null) 72.dp else 80.dp)
    Row(
        (if (onOpen == null) row else row.clickable(onClick = onOpen)).padding(horizontal = 8.dp)
            .alpha(if (status == null) 1f else .68f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(if (failed) Color(0xff440b10) else panel), contentAlignment = Alignment.Center) {
            if (cover != 0) Image(painterResource(cover), null, Modifier.fillMaxSize().alpha(if (failed) .35f else .62f), contentScale = ContentScale.Crop)
            when (state) {
                is QueueState.Uploading -> {
                    CircularProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.size(35.dp), color = secondary, strokeWidth = 3.dp)
                    Glyph(R.drawable.fig_upload)
                }
                is QueueState.Downloading -> {
                    CircularProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.size(35.dp), color = secondary, strokeWidth = 3.dp)
                    Glyph(R.drawable.fig_download)
                }
                is QueueState.Preparing -> {
                    val percent = state.percent
                    if (percent == null) CircularProgressIndicator(Modifier.size(26.dp), color = secondary, strokeWidth = 2.dp)
                    else CircularProgressIndicator(progress = { percent / 100f }, modifier = Modifier.size(26.dp), color = secondary, strokeWidth = 2.dp)
                }
                QueueState.Processing -> {
                    CircularProgressIndicator(Modifier.size(35.dp), color = secondary, strokeWidth = 3.dp)
                    Glyph(R.drawable.fig_wave)
                }
                QueueState.PendingAction -> CircularProgressIndicator(Modifier.size(20.dp), color = secondary, strokeWidth = 2.dp)
                QueueState.Importing -> CircularProgressIndicator(Modifier.size(26.dp), color = secondary, strokeWidth = 2.dp)
                QueueState.Queued -> IconButton(onClick = { onCancel?.invoke() }) { Glyph(R.drawable.fig_cancel, stringResource(R.string.cancel)) }
                is QueueState.Failed -> Glyph(R.drawable.fig_failed)
                null -> if (cover == 0) Glyph(R.drawable.fig_note)
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, fontSize = if (status == null) 16.sp else 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (artist.isNotBlank()) Text(artist, color = secondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (status != null) Text(status, Modifier.padding(top = 4.dp), color = if (failed) error else secondary, fontSize = 12.sp)
        }
        if (onMenu != null) IconButton(onClick = onMenu) { Glyph(R.drawable.fig_more, stringResource(R.string.track_actions)) }
    }
}

@Composable private fun queueLabel(state: QueueState): String = when (state) {
    QueueState.PendingAction -> "Updating…"
    QueueState.Queued -> stringResource(R.string.queued)
    is QueueState.Uploading -> stringResource(R.string.uploading, state.percent)
    QueueState.Processing -> stringResource(R.string.processing)
    is QueueState.Downloading -> stringResource(R.string.downloading, state.percent)
    is QueueState.Preparing -> state.percent?.let { stringResource(R.string.preparing_audio_percent, it) }
        ?: stringResource(R.string.preparing_audio)
    is QueueState.Failed -> stringResource(R.string.failed, state.reason)
    QueueState.Importing -> stringResource(R.string.importing)
}

@StringRes private fun sortLabel(sort: SongSort, detailed: Boolean = false) = when (sort) {
    SongSort.NEWEST -> if (detailed) R.string.newest else R.string.recently_added
    SongSort.OLDEST -> if (detailed) R.string.oldest else R.string.recently_added
    SongSort.TITLE_ASC -> R.string.title_asc
    SongSort.TITLE_DESC -> R.string.title_desc
    SongSort.ARTIST_ASC -> R.string.artist_asc
    SongSort.ARTIST_DESC -> R.string.artist_desc
}

@Composable private fun SheetTitle(title: String, close: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        IconButton(onClick = close) { Glyph(R.drawable.fig_cancel, stringResource(R.string.close)) }
    }
}

@Composable private fun AddSong(file: SourceAudio?, choose: () -> Unit, close: () -> Unit, proceed: (String, String) -> Unit) {
    SheetTitle(stringResource(R.string.add_song), close)
    AnimatedContent(file, label = "add song step") { selectedFile ->
        Column {
            if (selectedFile == null) {
                Button(onClick = choose, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp).height(56.dp), shape = RoundedCornerShape(12.dp)) {
                    Glyph(R.drawable.fig_choose, tint = canvas); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.choose_file), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Box(Modifier.fillMaxWidth().padding(bottom = 16.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.audio_formats), color = muted, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                val models = listOf(R.string.model_high, R.string.model_medium, R.string.model_four)
                val languages = listOf(R.string.auto, R.string.en, R.string.id)
                var model by remember { mutableIntStateOf(0) }
                var language by remember { mutableIntStateOf(0) }
                var expanded by remember { mutableStateOf(false) }
                val card = RoundedCornerShape(12.dp)
                val cardColor = Color(0xff303034)
                Row(Modifier.fillMaxWidth().clip(card).background(cardColor).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(R.drawable.fig_choose)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(selectedFile.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(selectedFile.millis?.let { duration(it) }, selectedFile.format, selectedFile.bytes?.let { android.text.format.Formatter.formatShortFileSize(LocalContext.current, it) }).joinToString(" • "), fontSize = 12.sp, color = secondary)
                    }
                    TextButton(onClick = choose) { Text(stringResource(R.string.change_file)) }
                }
                selectedFile.error?.let { Text(it, Modifier.padding(top = 8.dp), color = error) }
                Section(stringResource(R.string.separation_model))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val menuWidth = maxWidth
                    Row(Modifier.fillMaxWidth().clip(card).background(cardColor).clickable { expanded = true }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(models[model]))
                            Text(stringResource(if (model == 2) R.string.stems_four else R.string.stems_six), color = secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Glyph(R.drawable.fig_chevron)
                    }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.width(menuWidth), containerColor = Color(0xff38383d)) {
                        models.forEachIndexed { index, label ->
                            DropdownMenuItem(
                                text = { Column { Text(stringResource(label)); Text(stringResource(if (index == 2) R.string.stems_four else R.string.stems_six), style = MaterialTheme.typography.bodySmall) } },
                                onClick = { model = index; expanded = false }
                            )
                        }
                    }
                }
                Section(stringResource(R.string.lyrics_language))
                BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    val spacing = 5.dp
                    val optionWidth = (maxWidth - spacing * 2) / languages.size
                    val pill = RoundedCornerShape(8.dp)
                    val position by animateDpAsState((optionWidth + spacing) * language, tween(200), label = "language selection")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                        repeat(languages.size) { Box(Modifier.weight(1f).height(48.dp).background(cardColor, pill)) }
                    }
                    Box(Modifier.offset(x = position).width(optionWidth).height(48.dp).background(Color.White, pill))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                        languages.forEachIndexed { index, lang ->
                            val foreground by animateColorAsState(if (index == language) canvas else secondary, label = "language text")
                            Box(Modifier.weight(1f).height(48.dp).clip(pill).clickable { language = index },
                                contentAlignment = Alignment.Center) { Text(stringResource(lang), color = foreground) }
                        }
                    }
                }
                Button(onClick = {
                    proceed(listOf("bs_roformer_sw", "htdemucs_6s", "htdemucs_ft")[model],
                        listOf("auto", "en", "id")[language])
                }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 24.dp).height(48.dp),
                    enabled = selectedFile.local != null && selectedFile.error == null, shape = card) {
                    Text(stringResource(R.string.proceed), fontSize = 18.sp)
                }
            }
        }
    }
}

@Composable private fun TrackInfo(pkg: StemPackage?, row: QueueRow?, close: () -> Unit) {
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
        SheetTitle(stringResource(R.string.file_info), close)
        Text(pkg?.title ?: row?.title.orEmpty(), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(pkg?.artist ?: row?.artist.orEmpty(), color = secondary)
        if (!pkg?.album.isNullOrBlank()) Text(pkg!!.album, color = secondary)
        val dash = stringResource(R.string.unknown_value)
        listOf(
            R.string.track_duration to (pkg?.let { duration((it.durationSec * 1000).toLong()) } ?: dash),
            R.string.track_model to (pkg?.modelName ?: dash),
            R.string.track_key to (pkg?.key ?: dash),
            R.string.track_tempo to (pkg?.bpm?.let { "%.1f BPM".format(Locale.ROOT, it) } ?: dash)
        ).forEach { (label, value) ->
            ListItem(headlineContent = { Text(stringResource(label)) }, supportingContent = { Text(value) })
        }
    }
}

private fun duration(millis: Long) = "%d:%02d".format(Locale.ROOT, millis / 60_000, (millis / 1000) % 60)
