package com.splislices.app.ui

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloat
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
import com.splislices.app.library.LibraryViewModel
import com.splislices.app.library.SongSort
import com.splislices.app.package_loader.StemPackage
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val canvas = Color(0xff131315)
private val panel = Color(0xff1b1b1d)
private val secondary = Color(0xffc4c7c8)
private val muted = Color(0xff8e9192)
private val border = Color(0xff353437)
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
    data class Failed(@StringRes val reason: Int) : QueueState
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
    QueueRow("demo-4", "Hysteria", "Muse", QueueState.Failed(R.string.corrupt_source), R.drawable.demo_4)
)
private val demoReady = listOf(
    QueueRow("ready-1", "She Looks So Perfect", "5 Seconds of Summer • 5 Seconds of Summer", QueueState.Queued, R.drawable.demo_5),
    QueueRow("ready-2", "Let Down (Remastered)", "Radiohead • OK Computer", QueueState.Queued, R.drawable.demo_6),
    QueueRow("ready-3", "Tarot, Tarot", ".Feast • Membangun & Menghancurkan", QueueState.Queued, R.drawable.demo_7)
)
private data class AudioFile(val name: String, val format: String, val millis: Long?, val bytes: Long?)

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
    var worker by remember { mutableStateOf(Worker.OFFLINE) }
    var lastChecked by remember { mutableStateOf(false) }
    var demo by remember { mutableStateOf(emptyList<QueueRow>()) }
    var demoEnabled by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<QueueRow?>(null) }
    var file by remember { mutableStateOf<AudioFile?>(null) }
    var playing by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<StemPackage?>(null) }
    var demoInfo by remember { mutableStateOf<QueueRow?>(null) }

    fun notify(@StringRes message: Int) { scope.launch { snack.showSnackbar(context.getString(message)) } }
    fun action(@StringRes message: Int = R.string.package_error, operation: suspend () -> Unit) {
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                snack.showSnackbar(context.getString(message, failure.localizedMessage.orEmpty()))
            }
        }
    }
    fun inspect(id: String) = action { sheet = null; info = library.open(id) }
    fun cancel(row: QueueRow) { demo = demo.filterNot { it.id == row.id }; sheet = null }

    LaunchedEffect(library) { action { library.refresh() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && pending == null) action {
            val metadata = withContext(Dispatchers.IO) { readAudioFile(context, uri) }
            if (metadata.name.endsWith(".stempack.zip", ignoreCase = true) ||
                context.contentResolver.getType(uri) in listOf("application/zip", "application/x-zip-compressed")) {
                sheet = null
                pending = QueueRow("import", metadata.name, "", QueueState.Importing)
                try { library.importPackage(uri) } finally { pending = null }
            } else {
                file = metadata
                sheet = Sheet.Add
            }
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
        Surface(Modifier.fillMaxSize()) {
            BackHandler(playing || info != null || demoInfo != null || searching) {
                when {
                    info != null || demoInfo != null -> { info = null; demoInfo = null }
                    playing -> { player.pause(); playing = false }
                    else -> { searching = false; query = "" }
                }
            }
            if (playing) {
                Column(Modifier.systemBarsPadding()) {
                    TextButton(onClick = { player.pause(); playing = false }) { Text(stringResource(R.string.back_library)) }
                    TestPlayerScreen(player, emptyList(), onPickZipRequested = { player.pause(); playing = false; file = null; sheet = Sheet.Add })
                }
            } else if (info != null || demoInfo != null) {
                TrackInfo(info, demoInfo) { info = null; demoInfo = null }
            } else {
                val visible = sort.apply(songs.filter {
                    it.title.contains(query.trim(), true) || it.artist.contains(query.trim(), true)
                })
                val queue = (listOfNotNull(pending) + demo).filter {
                    it.title.contains(query.trim(), true) || it.artist.contains(query.trim(), true)
                }
                val previewTracks = if (demoEnabled) demoReady.filter {
                    it.title.contains(query.trim(), true) || it.artist.contains(query.trim(), true)
                } else emptyList()
                Scaffold(
                    containerColor = canvas, snackbarHost = { SnackbarHost(snack) },
                    topBar = {
                        Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp)) {
                            Box(Modifier.fillMaxWidth().height(56.dp)) {
                                Text(
                                    stringResource(R.string.library), fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.CenterStart).combinedClickable(
                                        onClick = {},
                                        onLongClick = if (BuildConfig.DEBUG) {
                                            {
                                                demoEnabled = !demoEnabled
                                                demo = if (demoEnabled) demoRows else emptyList()
                                                worker = if (demoEnabled) Worker.READY else Worker.OFFLINE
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
                                    Glyph(if (searching) R.drawable.fig_cancel else R.drawable.fig_search, stringResource(if (searching) R.string.close else R.string.search))
                                }
                            }
                            if (searching) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.search_tracks)) })
                        }
                    },
                    bottomBar = { LibraryNav() },
                    floatingActionButton = {
                        FloatingActionButton(
                            onClick = { file = null; sheet = Sheet.Add }, shape = CircleShape,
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
                                    Text(stringResource(R.string.track_count, songs.size + demo.size + (if (demoEnabled) demoReady.size else 0) + (if (pending != null) 1 else 0)), style = MaterialTheme.typography.bodySmall)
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
                                    row.title, row.artist, queueLabel(row.state), row.cover, row.state,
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
                                    onOpen = { action { val pkg = library.open(song.id); playing = true; player.loadPackage(pkg) } },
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
                onDismissRequest = { sheet = null }, containerColor = panel,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                    when (activeSheet) {
                        Sheet.Add -> AddSong(file, ::choose, { sheet = null }, { sheet = null; notify(R.string.processing_unavailable) })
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
                            Text(stringResource(if (lastChecked) R.string.seen_now else R.string.seen_unknown), color = muted)
                            Text(stringResource(R.string.waiting_count, demo.count { it.state == QueueState.Queued }), color = secondary)
                            OutlinedButton(onClick = {
                                lastChecked = true
                                if (BuildConfig.DEBUG && demo.isNotEmpty()) worker = Worker.entries[(worker.ordinal + 1) % Worker.entries.size]
                            }) { Text(stringResource(R.string.check_now)) }
                            Worker.entries.forEach { state ->
                                Row(Modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    WorkerLight(state); Text(stringResource(state.label), color = secondary)
                                }
                            }
                        }
                        is Sheet.TrackActions -> {
                            SheetTitle(activeSheet.title) { sheet = null }
                            TextButton(onClick = { inspect(activeSheet.id) }) { Text(stringResource(R.string.file_info)) }
                            TextButton(onClick = { sheet = Sheet.Remove(activeSheet.id) }) { Text(stringResource(R.string.remove)) }
                        }
                        is Sheet.QueueActions -> {
                            SheetTitle(activeSheet.row.title) { sheet = null }
                            if (activeSheet.row.state is QueueState.Failed) {
                                TextButton(onClick = {
                                    demo = demo.map { if (it.id == activeSheet.row.id) it.copy(state = QueueState.Queued) else it }
                                    sheet = null
                                }) { Text(stringResource(R.string.retry)) }
                            } else {
                                TextButton(onClick = { cancel(activeSheet.row) }) { Text(stringResource(R.string.cancel)) }
                            }
                            TextButton(onClick = { demoInfo = activeSheet.row; sheet = null }) { Text(stringResource(R.string.file_info)) }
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

@Composable private fun Glyph(@DrawableRes icon: Int, description: String? = null, tint: Color? = null) {
    Image(painterResource(icon), description, colorFilter = tint?.let { ColorFilter.tint(it) })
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
                Column(Modifier.alpha(if (index == 0) 1f else .45f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Glyph(icon)
                    Text(stringResource(label), fontSize = 12.sp)
                }
            }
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
                QueueState.Processing -> {
                    CircularProgressIndicator(Modifier.size(35.dp), color = secondary, strokeWidth = 3.dp)
                    Glyph(R.drawable.fig_wave)
                }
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
    QueueState.Queued -> stringResource(R.string.queued)
    is QueueState.Uploading -> stringResource(R.string.uploading, state.percent)
    QueueState.Processing -> stringResource(R.string.processing)
    is QueueState.Downloading -> stringResource(R.string.downloading, state.percent)
    is QueueState.Failed -> stringResource(R.string.failed, stringResource(state.reason))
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

@Composable private fun AddSong(file: AudioFile?, choose: () -> Unit, close: () -> Unit, proceed: () -> Unit) {
    SheetTitle(stringResource(R.string.add_song), close)
    if (file == null) {
        Button(onClick = choose, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp).height(56.dp), shape = RoundedCornerShape(12.dp)) {
            Glyph(R.drawable.fig_choose, tint = canvas); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.choose_file), fontWeight = FontWeight.SemiBold)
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
        Row(Modifier.fillMaxWidth().border(1.dp, border, card).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.fig_choose)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(file.millis?.let { duration(it) }, file.format, file.bytes?.let { android.text.format.Formatter.formatShortFileSize(LocalContext.current, it) }).joinToString(" • "), fontSize = 12.sp, color = secondary)
            }
            TextButton(onClick = choose) { Text(stringResource(R.string.change_file)) }
        }
        Section(stringResource(R.string.separation_model))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val menuWidth = maxWidth
            Row(Modifier.fillMaxWidth().clip(card).border(1.dp, border, card).clickable { expanded = true }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(models[model]))
                    Text(stringResource(if (model == 2) R.string.stems_four else R.string.stems_six), color = secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Glyph(R.drawable.fig_chevron)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.width(menuWidth)) {
                models.forEachIndexed { index, label ->
                    DropdownMenuItem(
                        text = { Column { Text(stringResource(label)); Text(stringResource(if (index == 2) R.string.stems_four else R.string.stems_six), style = MaterialTheme.typography.bodySmall) } },
                        onClick = { model = index; expanded = false }
                    )
                }
            }
        }
        Section(stringResource(R.string.lyrics_language))
        Row(Modifier.fillMaxWidth().clip(card).background(canvas).padding(4.dp)) {
            languages.forEachIndexed { index, lang ->
                val selected = index == language
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Color.White else canvas).clickable { language = index },
                    contentAlignment = Alignment.Center
                ) { Text(stringResource(lang), color = if (selected) canvas else secondary) }
            }
        }
        Button(proceed, Modifier.fillMaxWidth().padding(top = 16.dp).height(48.dp), shape = card) { Text(stringResource(R.string.proceed)) }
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

private fun readAudioFile(context: android.content.Context, uri: Uri): AudioFile {
    val (name, bytes) = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) (it.getString(0) ?: uri.lastPathSegment.orEmpty()) to (if (it.isNull(1)) null else it.getLong(1)) else null
    } ?: (uri.lastPathSegment.orEmpty() to null)
    val format = name.substringAfterLast('.', "").uppercase(Locale.ROOT)
    val isPackage = name.endsWith(".stempack.zip", true) || context.contentResolver.getType(uri) in listOf("application/zip", "application/x-zip-compressed")
    val millis = if (isPackage) null else runCatching {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        }
    }.getOrNull()
    return AudioFile(name, format, millis, bytes)
}

private fun duration(millis: Long) = "%d:%02d".format(Locale.ROOT, millis / 60_000, (millis / 1000) % 60)
