package com.splislices.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.splislices.app.BuildConfig
import com.splislices.app.R
import com.splislices.app.audio.*
import com.splislices.app.library.LibraryViewModel
import com.splislices.app.library.PlayerSettings
import com.splislices.app.package_loader.StemPackage
import kotlin.math.roundToInt

internal class PlayerSong(
    val songId: String, val versionId: String, packageInfo: StemPackage, val originalTimeline: SongTimeline,
    edits: SongEdits, settings: PlayerSettings
) {
    var packageInfo by mutableStateOf(packageInfo)
    var edits by mutableStateOf(edits)
    val timeline by derivedStateOf { originalTimeline.withEdits(this.edits) }
    var currentSettings by mutableStateOf(settings)
    var lyricsVisible by mutableStateOf(true)
    var metronome by mutableStateOf(false)
    var clickVolume by mutableFloatStateOf(.8f)
    var subdivision by mutableIntStateOf(2)
}
private enum class PlayerSheet { OPTIONS, METRONOME, LOOP, RESET, DIAGNOSTICS }
private val controlsShape = RoundedCornerShape(9.dp)
private val stemOrder = listOf("vocals", "drums", "bass", "guitar", "piano", "other")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun PlayerScreen(
    song: PlayerSong,
    player: AudioPlayerManager,
    library: LibraryViewModel,
    onClose: () -> Unit,
    onFileInfo: () -> Unit,
    onEdit: (EditorKind) -> Unit
) {
    val pkg = song.packageInfo
    val position by player.currentPositionSec.collectAsState()
    val seekRevision by player.seekRevision.collectAsState()
    val isPlaying by player.isPlaying.collectAsState()
    val stems by player.stems.collectAsState()
    val bpm by player.currentBpm.collectAsState()
    val tempo by player.tempoPercent.collectAsState()
    val transpose by player.transpose.collectAsState()
    val prefs by library.chordPreferences.collectAsState()
    val context = LocalContext.current
    val settings = song.currentSettings
    val lyricsVisible = song.lyricsVisible
    val metronome = song.metronome
    val clickVolume = song.clickVolume
    val subdivision = song.subdivision
    var sheet by remember { mutableStateOf<PlayerSheet?>(null) }
    var draftLoop by remember { mutableStateOf<LoopRange?>(null) }
    var seek by remember { mutableStateOf<Double?>(null) }
    var stemMenu by remember { mutableStateOf<String?>(null) }
    val displayedPosition = seek ?: position
    val lyrics = song.timeline.lyrics
    val hasBpm = pkg.bpm?.let { it.isFinite() && it > 0 } == true
    val tempoLabel = if (hasBpm) bpm.toString() else "$tempo%"
    val duration = pkg.durationSec
    val editingLoop = sheet == PlayerSheet.LOOP

    fun save(next: PlayerSettings) {
        song.currentSettings = next
        library.savePlayerSettings(song.songId, next)
    }

    fun saveMixer() = save(song.currentSettings.copy(stems = player.stems.value.associateBy(StemState::id)))
    fun closeSheet() { sheet = null; draftLoop = null }
    fun leave() { player.setMetronome(false, clickVolume, subdivision); onClose() }
    fun changeMetronome(enabled: Boolean, volume: Float, division: Int) {
        song.metronome = enabled
        song.clickVolume = volume
        song.subdivision = division
        player.setMetronome(enabled, volume, division)
    }

    BackHandler { if (sheet != null) closeSheet() else leave() }
    BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        val stemHeight = if (maxHeight < 675.dp && stems.size > 4) 42.dp else 58.dp
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(56.dp)) {
                PlayerIconButton(R.drawable.player_back, "Back", Modifier.align(Alignment.CenterStart), action = ::leave)
                Column(Modifier.align(Alignment.Center).padding(horizontal = 48.dp).then(
                    if (BuildConfig.DEBUG) Modifier.combinedClickable(onClick = {}, onLongClick = { sheet = PlayerSheet.DIAGNOSTICS }) else Modifier
                ), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(pkg.title, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val key = pkg.key?.let { shiftNote(it, transpose, prefs.flat) } ?: "—"
                    Text(listOf(pkg.artist, "Key: $key").filter(String::isNotBlank).joinToString(" • "),
                        color = if (transpose == 0) secondary else Color.White, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                PlayerIconButton(R.drawable.player_menu, "Song options", Modifier.align(Alignment.CenterEnd)) { sheet = PlayerSheet.OPTIONS }
            }
            key(song.versionId) {
                ChordLane(song.timeline.gridChords, displayedPosition, isPlaying, seekRevision,
                    transpose, settings.capo, prefs.flat, prefs.detail, settings.gridStartBeat ?: song.timeline.gridPhase)
            }
            stems.withIndex().sortedBy { stemOrder.indexOf(it.value.id) }.forEach { (index, stem) ->
                Row(Modifier.fillMaxWidth().height(stemHeight), verticalAlignment = Alignment.CenterVertically) {
                    val icon = when (stem.id) {
                        "vocals" -> R.drawable.player_vocals
                        "drums" -> R.drawable.player_drums
                        "bass" -> R.drawable.player_bass_four
                        "guitar" -> R.drawable.player_guitar_six
                        "piano" -> R.drawable.player_piano
                        else -> R.drawable.player_other
                    }
                    val silent = stem.isMuted || stem.volume == 0f
                    val tint by animateColorAsState(if (silent) muted else Color.White, label = "stem icon")
                    IconButton(onClick = { player.toggleStemMute(index); saveMixer() }, modifier = Modifier.size(42.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            PlayerIcon(icon, if (stem.isMuted) "Unmute ${stem.label}" else "Mute ${stem.label}",
                                modifier = Modifier.size(30.dp), tint = tint)
                            val slash by animateFloatAsState(if (silent) 1f else 0f, label = "mute slash")
                            Canvas(Modifier.size(23.dp).alpha(slash)) {
                                val from = Offset(size.width * .08f, size.height * .08f)
                                val to = Offset(size.width * .92f, size.height * .92f)
                                drawLine(canvas, from, to, strokeWidth = 4.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                                drawLine(secondary, from, to, strokeWidth = 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                            }
                        }
                    }
                    ThinSlider(stem.volume, { player.setStemVolume(index, it) }, Modifier.weight(1f),
                        onFinish = ::saveMixer, faded = silent, enabled = !stem.isMuted, showValue = true)
                    Box {
                        PlayerIconButton(R.drawable.fig_more, "${stem.label} options", Modifier.size(42.dp)) {
                            stemMenu = stem.id
                        }
                        DropdownMenu(stemMenu == stem.id, onDismissRequest = { stemMenu = null }) {
                            DropdownMenuItem(text = { Text("Export") }, onClick = {}, enabled = false)
                        }
                    }
                }
            }
            PlayerLyricsSpace(lyrics, lyricsVisible, displayedPosition, Modifier.weight(1f), player::seekToSeconds)
            Timeline(
                position = seek ?: position, duration = duration, loop = settings.loop, editing = false,
                onSeek = {
                    if (seek == null) player.onSeekStarted()
                    seek = it
                },
                onSeekDone = { seek?.let(player::seekToSeconds); seek = null },
                onLoop = { draftLoop = it }
            )
            TransportControls(player, isPlaying, Modifier.height(76.dp))
            Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                PlayerToggle(R.drawable.player_metronome, "Metronome", metronome,
                    caption = tempoLabel.takeIf { metronome || tempo != 100 }) { sheet = PlayerSheet.METRONOME }
                PlayerToggle(R.drawable.player_loop, "Loop A-B", settings.loop != null) {
                    draftLoop = settings.loop ?: LoopRange.initial(position, duration)
                    sheet = PlayerSheet.LOOP
                }
                PlayerToggle(R.drawable.player_lyrics, "Lyrics", lyricsVisible && lyrics.isNotEmpty(), enabled = lyrics.isNotEmpty()) {
                    song.lyricsVisible = !lyricsVisible
                }
            }
        }

        AnimatedVisibility(editingLoop, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                // The editing controls live in the timeline overlay, leaving both handles touchable.
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .57f)).combinedClickable(onClick = ::closeSheet))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 6.dp)) {
                    Timeline(position, duration, draftLoop, true, {}, {}, { draftLoop = it },
                        modifier = Modifier.background(canvas, controlsShape).padding(8.dp))
                    Surface(shape = RoundedCornerShape(24.dp), color = panel, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(stringResource(R.string.player_ui_loop), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text("A  ${time(draftLoop?.start ?: 0.0, true)}     B  ${time(draftLoop?.end ?: 0.0, true)}",
                                color = secondary, modifier = Modifier.padding(vertical = 8.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                if (settings.loop != null) TextButton(onClick = {
                                    player.setLoop(null); save(settings.copy(loop = null)); closeSheet()
                                }) { Text(stringResource(R.string.player_ui_remove_loop)) }
                                TextButton(onClick = ::closeSheet) { Text(stringResource(R.string.player_ui_cancel)) }
                                Button(onClick = {
                                    player.setLoop(draftLoop); save(settings.copy(loop = draftLoop)); closeSheet()
                                }) { Text(stringResource(R.string.player_ui_ok)) }
                            }
                        }
                    }
                }
            }
        }
    }

    val openSheet = sheet
    if (openSheet != null && openSheet != PlayerSheet.LOOP) {
        ModalBottomSheet(
            onDismissRequest = ::closeSheet, containerColor = panel,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
                AnimatedContent(openSheet, label = "player sheet") { page ->
                    Column {
                    when (page) {
                        PlayerSheet.OPTIONS -> {
                            PlayerSheetHeader(stringResource(R.string.player_ui_song_options), ::closeSheet)
                            OptionRow(R.drawable.player_edit_chords, "Edit chords", onClick = { closeSheet(); onEdit(EditorKind.CHORDS) }) { PlayerIcon(R.drawable.player_next, null) }
                            OptionRow(R.drawable.player_edit_lyrics, "Edit lyrics", onClick = { closeSheet(); onEdit(EditorKind.LYRICS) }) { PlayerIcon(R.drawable.player_next, null) }
                            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = border)
                            OptionRow(R.drawable.player_format, "Format chords") {
                                Choices(listOf("#", "♭"), if (prefs.flat) 1 else 0) { library.setChordPreferences(flat = it == 1) }
                            }
                            OptionRow(R.drawable.player_mode, "Chord mode") {
                                Choices(listOf("Simple", "Detail"), if (prefs.detail) 1 else 0) { library.setChordPreferences(detail = it == 1) }
                            }
                            OptionRow(R.drawable.player_format, "Grid start") {
                                Choices(listOf("Auto", "1", "2", "3", "4"), settings.gridStartBeat?.plus(1) ?: 0) {
                                    save(settings.copy(gridStartBeat = if (it == 0) null else it - 1))
                                }
                            }
                            OptionRow(R.drawable.player_capo, "Add capo") {
                                Stepper(settings.capo, -6..11, "capo") { save(settings.copy(capo = it)) }
                            }
                            OptionRow(R.drawable.player_transpose, "Transpose pitch") {
                                Stepper(transpose, -6..6, "transpose") {
                                    player.stepTranspose(it - transpose); save(settings.copy(transpose = it))
                                }
                            }
                            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = border)
                            OptionRow(R.drawable.player_info, "File info", onClick = { closeSheet(); onFileInfo() }) {
                                PlayerIcon(R.drawable.player_next, null)
                            }
                            OptionRow(R.drawable.player_reset, "Reset to original", onClick = { sheet = PlayerSheet.RESET }) {}
                        }
                        PlayerSheet.METRONOME -> {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.player_ui_metronome), Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                Switch(metronome, { changeMetronome(it, clickVolume, subdivision) },
                                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = canvas,
                                        checkedBorderColor = secondary, uncheckedTrackColor = secondary,
                                        uncheckedThumbColor = canvas, uncheckedBorderColor = Color.Transparent))
                            }
                            Text(stringResource(R.string.player_ui_volume), color = secondary, modifier = Modifier.padding(top = 8.dp))
                            ThinSlider(clickVolume, { changeMetronome(metronome, it, subdivision) }, Modifier.fillMaxWidth(), showValue = true, ringColor = panel)
                            Text(stringResource(R.string.player_ui_subdivision), color = secondary, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
                            Choices(listOf("0.5x", "1x", "2x"), subdivision - 1, Modifier.fillMaxWidth()) {
                                changeMetronome(metronome, clickVolume, it + 1)
                            }
                            TempoRuler(tempoLabel, { delta ->
                                val factor = player.stepBpm(delta)
                                save(song.currentSettings.copy(tempoStep = null, tempoFactor = factor))
                            }, { player.resetTempo(); save(settings.copy(tempoStep = null, tempoFactor = null)) })
                        }
                        PlayerSheet.RESET -> {
                            PlayerSheetHeader(stringResource(R.string.player_ui_reset_to_original), ::closeSheet)
                            Text(stringResource(R.string.player_ui_tempo_transpose_capo_and_volumes_return_to_their_original_values), color = secondary)
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = ::closeSheet) { Text(stringResource(R.string.player_ui_cancel)) }
                                Button(onClick = {
                                    val reset = PlayerSettings(loop = settings.loop, gridStartBeat = settings.gridStartBeat,
                                        defaultStemVolume = settings.defaultStemVolume)
                                    player.applySettings(reset); save(reset); closeSheet()
                                }) { Text(stringResource(R.string.player_ui_reset)) }
                            }
                        }
                        PlayerSheet.DIAGNOSTICS -> {
                            val diagnostics by player.diagnostics.collectAsState()
                            val fallback = song.timeline.lyrics.count { it.words.isEmpty() && it.text.isNotBlank() }
                            val report = diagnostics.toFormattedLog("${pkg.artist} - ${pkg.title} (${pkg.stems.size} stems · ${pkg.modelId})") +
                                "\nPackage ID: ${pkg.songId} | Installed version: ${song.versionId}" +
                                "\nBeat map: ${song.timeline.beats.size} beats | Source BPM: ${pkg.bpm} | Tempo: $tempo%" +
                                "\nGrid: ${settings.gridStartBeat?.let { "manual +$it" } ?: "auto +${song.timeline.gridPhase}"}" +
                                " | Metronome: ${if (metronome) "on" else "off"} (subdivision $subdivision)" +
                                "\nLyric lines with estimated word times: $fallback"
                            PlayerSheetHeader(stringResource(R.string.player_ui_audio_diagnostics), ::closeSheet)
                            Button(onClick = {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard.setPrimaryClip(ClipData.newPlainText("Splislices audio diagnostics", report))
                            }) { Text(stringResource(R.string.player_ui_copy_log)) }
                            Text(report, color = secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                        }
                        PlayerSheet.LOOP -> Unit
                    }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransportControls(player: AudioPlayerManager, playing: Boolean, modifier: Modifier) {
    Row(modifier.fillMaxWidth().offset(y = (-8).dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        PlayerIconButton(R.drawable.player_rewind, "Back 10 seconds") { player.skipSeconds(-10.0) }
        FilledIconButton(player::togglePlayPause, Modifier.size(64.dp).semantics {
            contentDescription = if (playing) "Pause" else "Play"
        },
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = canvas)) {
            val pauseAlpha by animateFloatAsState(if (playing) 1f else 0f, tween(120), label = "transport icon")
            Canvas(Modifier.size(24.dp)) {
                val w = size.width
                val h = size.height
                val play = Path().apply {
                    moveTo(w * .27f, h * .12f)
                    lineTo(w * .85f, h * .50f)
                    lineTo(w * .27f, h * .88f)
                    close()
                }
                drawPath(play, canvas, alpha = 1f - pauseAlpha)
                for (left in listOf(.23f, .59f)) {
                    drawRoundRect(canvas, topLeft = Offset(w * left, h * .12f),
                        size = androidx.compose.ui.geometry.Size(w * .18f, h * .76f),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * .035f), alpha = pauseAlpha)
                }
            }
        }
        PlayerIconButton(R.drawable.player_forward, "Forward 10 seconds") { player.skipSeconds(10.0) }
    }
}

@Composable
internal fun PlayerIcon(icon: Int, description: String?, modifier: Modifier = Modifier, tint: Color? = null) {
    Image(painterResource(icon), description, modifier, colorFilter = tint?.let { ColorFilter.tint(it) })
}

@Composable
internal fun PlayerIconButton(icon: Int, description: String, modifier: Modifier = Modifier, action: () -> Unit) {
    IconButton(action, modifier) { PlayerIcon(icon, description) }
}

@Composable
private fun PlayerToggle(icon: Int, label: String, active: Boolean, caption: String? = null, enabled: Boolean = true, action: () -> Unit) {
    val fill by animateColorAsState(if (active) panel else Color.Transparent, label = "toggle fill")
    val tint by animateColorAsState(when {
        !enabled -> muted.copy(alpha = .38f)
        active -> Color.White
        else -> muted
    }, label = "toggle icon")
    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(action, enabled = enabled, modifier = Modifier.size(44.dp).clip(controlsShape).background(fill)) {
            PlayerIcon(icon, label, tint = tint)
        }
        caption?.let { Text(it, fontSize = 11.sp, lineHeight = 12.sp) }
    }
}

@Composable
private fun ChordLane(
    cells: List<ChordCell>, seconds: Double, playing: Boolean, seekRevision: Int,
    transpose: Int, capo: Int, flat: Boolean, detail: Boolean, gridStartBeat: Int
) {
    val groups = remember(cells.size, gridStartBeat) { chordGridGroups(cells.size, gridStartBeat) }
    if (groups.isEmpty()) return
    val current = atOrBefore(cells, seconds, ChordCell::time)
    val group = atOrBefore(groups, current.coerceAtLeast(0).toDouble()) { it.first.toDouble() }
    val scroll = remember(gridStartBeat) { Animatable(group.toFloat()) }
    var previousGroup by remember(gridStartBeat) { mutableIntStateOf(group) }
    var previousSeek by remember { mutableIntStateOf(seekRevision) }
    LaunchedEffect(group, playing, seekRevision) {
        val advance = playing && seekRevision == previousSeek && group == previousGroup + 1
        previousGroup = group
        previousSeek = seekRevision
        if (advance) scroll.animateTo(group.toFloat(), tween(155, easing = FastOutSlowInEasing))
        else scroll.snapTo(group.toFloat())
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(if (capo == 0) 48.dp else 60.dp).clip(controlsShape)) {
        val slotGap = 1.dp
        val slotWidth = maxWidth * .155f
        val gap = 10.dp
        val first = scroll.value.toInt().coerceIn(groups.indices)
        val next = groups.getOrNull(first + 1)
        val firstWidth = (slotWidth + slotGap) * (groups[first].last - groups[first].first + 1) - slotGap
        Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).graphicsLayer {
            translationX = if (next == null) 0f else -(scroll.value - first) * (firstWidth + gap).toPx()
        }, horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (range in groups.subList(first, minOf(first + 4, groups.size))) {
                ChordGridRow(cells.subList(range.first, range.last + 1), range.first, current,
                    slotWidth = slotWidth, transpose = transpose, capo = capo, flat = flat, detail = detail)
            }
        }
        Box(Modifier.align(Alignment.TopEnd).height(45.dp).width(32.dp)
            .background(Brush.horizontalGradient(listOf(Color.Transparent, canvas))))
        if (capo != 0) Text("Capo $capo", Modifier.align(Alignment.BottomStart), fontSize = 10.sp, lineHeight = 12.sp, color = secondary)
    }
}

@Composable
internal fun ChordGridRow(
    cells: List<ChordCell>, first: Int, current: Int, modifier: Modifier = Modifier,
    slotWidth: androidx.compose.ui.unit.Dp? = null, transpose: Int = 0, capo: Int = 0,
    flat: Boolean, detail: Boolean, selected: Int = -1, onSelect: ((Int) -> Unit)? = null
) {
    val editor = slotWidth == null
    val height = if (editor) 56.dp else 45.dp
    Box(modifier.clip(RoundedCornerShape(if (editor) 10.dp else 6.dp))) {
        Row(horizontalArrangement = Arrangement.spacedBy(if (editor) 3.dp else 1.dp)) {
            val slots = if (editor) 4 else cells.size
            repeat(slots) { offset ->
                val size = if (slotWidth == null) Modifier.weight(1f) else Modifier.width(slotWidth)
                val cell = cells.getOrNull(offset)
                if (cell == null) {
                    Spacer(size.height(height))
                } else {
                    val index = first + offset
                    val active = index == current || index == selected
                    val foreground = when {
                        active -> canvas
                        cell.continuation -> secondary
                        index < current -> muted
                        else -> Color.White
                    }
                    val click = if (onSelect == null) Modifier else Modifier.clickable { onSelect(index) }
                    Box(size.height(height).background(if (active) Color.White else Color(0xff303034))
                        .then(click), contentAlignment = Alignment.Center) {
                        when {
                            index == selected && cell.continuation ->
                                Text(stringResource(R.string.player_ui_edit), color = foreground, fontSize = 15.sp)
                            cell.chord?.root == null || cell.chord.quality == "none" -> ChordRest(foreground)
                            cell.showGridLabel(offset == 0) ->
                                Text(formatChord(cell.copy(continuation = false), transpose, capo, flat, detail),
                                    color = foreground, fontSize = if (editor) 19.sp else 17.sp,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.CenterStart).width(4.dp).height(height).background(secondary.copy(alpha = .7f)))
    }
}

@Composable
private fun ChordRest(color: Color) {
    Canvas(Modifier.size(12.dp, 19.dp).semantics { contentDescription = "No chord" }) {
        val w = size.width
        val h = size.height
        val rest = Path().apply {
            moveTo(.32f * w, .07f * h)
            lineTo(.72f * w, .34f * h)
            lineTo(.43f * w, .53f * h)
            quadraticTo(.19f * w, .68f * h, .73f * w, .77f * h)
            quadraticTo(.23f * w, .70f * h, .43f * w, .95f * h)
        }
        drawPath(rest, color, style = Stroke(width = 1.7.dp.toPx()))
    }
}

@Composable
private fun PlayerLyricsSpace(
    lines: List<LyricLine>, visible: Boolean, position: Double, modifier: Modifier, onSeek: (Double) -> Unit
) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        AnimatedVisibility(visible && lines.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
            LyricsPanel(lines, position, onSeek)
        }
    }
}

@Composable
private fun LyricsPanel(lines: List<LyricLine>, seconds: Double, onSeek: (Double) -> Unit) {
    val latestSeconds by rememberUpdatedState(seconds)
    val latestSeek by rememberUpdatedState(onSeek)
    var preview by remember(lines) { mutableStateOf<Double?>(null) }
    val shown = preview ?: seconds
    val prior = atOrBefore(lines, shown, LyricLine::start)
    val current = lines.getOrNull(prior)?.takeIf { shown < it.end }
    val token = if (current != null) prior * 2 + 1 else (prior + 1) * 2
    Box(Modifier.fillMaxWidth().clipToBounds().pointerInput(lines) {
        var base = 0
        var distance = 0f
        val step = 36.dp.toPx()
        detectVerticalDragGestures(
            onDragStart = {
                base = atOrBefore(lines, latestSeconds, LyricLine::start).coerceAtLeast(0)
                distance = 0f
            },
            onDragCancel = { preview = null },
            onDragEnd = {
                preview?.let(latestSeek)
                preview = null
            }
        ) { change, delta ->
            change.consume()
            distance -= delta
            val offset = (distance / step).roundToInt()
            preview = if (offset == 0) null else lines.getOrNull((base + offset).coerceIn(lines.indices))?.start
        }
    }, contentAlignment = Alignment.Center) {
        AnimatedContent(token, modifier = Modifier.fillMaxWidth(), transitionSpec = {
            val direction = if (targetState >= initialState) 1 else -1
            val motion = tween<Float>(350, easing = FastOutSlowInEasing)
            (slideInVertically(tween(350, easing = FastOutSlowInEasing)) { it * direction / 3 } +
                scaleIn(motion, initialScale = .82f) + fadeIn(tween(350))) togetherWith
                (slideOutVertically(tween(350, easing = FastOutSlowInEasing)) { -it * direction / 3 } +
                    scaleOut(motion, targetScale = .82f) + fadeOut(tween(270)))
        }, contentAlignment = Alignment.Center, label = "lyric change") { step ->
            val hasActive = step % 2 == 1
            val index = step / 2
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                SurroundingLyric(lines.getOrNull(index - 1)?.text.orEmpty(), previous = true)
                Text(if (hasActive) lines[index].text else "...", textAlign = TextAlign.Center, fontSize = 20.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2, lineHeight = 23.sp, overflow = TextOverflow.Ellipsis)
                SurroundingLyric(lines.getOrNull(if (hasActive) index + 1 else index)?.text.orEmpty(), previous = false)
            }
        }
    }
}

@Composable
private fun SurroundingLyric(text: String, previous: Boolean) {
    Box(Modifier.fillMaxWidth().height(38.dp),
        contentAlignment = if (previous) Alignment.BottomCenter else Alignment.TopCenter) {
        Text(text, Modifier.graphicsLayer { rotationX = if (previous) -20f else 20f; cameraDistance = 16.dp.toPx() },
            color = secondary.copy(alpha = .75f), fontSize = 16.sp, maxLines = 2, lineHeight = 18.sp,
            textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThinSlider(
    value: Float, onChange: (Float) -> Unit, modifier: Modifier, onFinish: (() -> Unit)? = null,
    faded: Boolean = false, showGradient: Boolean = true, overlay: LoopRange? = null,
    enabled: Boolean = true, showValue: Boolean = false, ringColor: Color = canvas
) {
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val opacity by animateFloatAsState(if (faded) .42f else 1f, label = "slider opacity")
    Slider(value.coerceIn(0f, 1f), onChange, modifier.height(42.dp).alpha(opacity),
        enabled = enabled, interactionSource = interaction, onValueChangeFinished = onFinish,
        thumb = {
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.size(if (showValue) 17.dp else 14.dp)
                    .background(if (showValue) ringColor else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(13.dp).background(if (showGradient) Color(0xffcbd5e1) else Color.White, CircleShape))
                }
                AnimatedVisibility(showValue && enabled && (dragged || pressed),
                    modifier = Modifier.align(Alignment.Center).offset(y = 15.dp).requiredWidth(30.dp),
                    enter = fadeIn(tween(120)), exit = fadeOut(tween(140))) {
                    Text((value * 100).roundToInt().toString(), Modifier.fillMaxWidth(), fontSize = 10.sp,
                        lineHeight = 12.sp, textAlign = TextAlign.Center, color = Color.White)
                }
            }
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                val y = size.height / 2
                val shape = androidx.compose.ui.graphics.StrokeCap.Round
                drawLine(border, Offset(0f, y), Offset(size.width, y), 4.dp.toPx(), shape)
                if (overlay != null) {
                    drawLine(Color(0xff777982), Offset((size.width * overlay.start).toFloat(), y),
                        Offset((size.width * overlay.end).toFloat(), y), 8.dp.toPx(), shape)
                }
                val x = size.width * state.value
                if (x > 0) drawLine(Brush.horizontalGradient(
                    if (showGradient) listOf(Color(0xff475569), Color(0xffcbd5e1)) else listOf(Color.White, Color.White), endX = x
                ), Offset(0f, y), Offset(x, y), 4.dp.toPx(), shape)
            }
        }
    )
}

@Composable
internal fun Timeline(
    position: Double, duration: Double, loop: LoopRange?, editing: Boolean, onSeek: (Double) -> Unit,
    onSeekDone: () -> Unit, onLoop: (LoopRange) -> Unit, modifier: Modifier = Modifier
) {
    val latestLoop by rememberUpdatedState(loop)
    val update by rememberUpdatedState(onLoop)
    val normalized = loop?.let { LoopRange(it.start / duration, it.end / duration) }
    Column(modifier.fillMaxWidth()) {
        if (!editing) {
            ThinSlider((position / duration).toFloat(), { onSeek(it * duration) }, Modifier.fillMaxWidth(),
                onFinish = onSeekDone, showGradient = false, overlay = normalized)
        }
        if (loop != null && normalized != null) {
            val handles = if (!editing) Modifier.height(15.dp) else Modifier.height(45.dp).pointerInput(duration) {
                var movingStart = true
                detectDragGestures(
                    onDragStart = { point ->
                        latestLoop?.let { movingStart = kotlin.math.abs(point.x / size.width - it.start / duration) <=
                            kotlin.math.abs(point.x / size.width - it.end / duration) }
                    }
                ) { change, _ ->
                    change.consume()
                    val range = latestLoop ?: return@detectDragGestures
                    val time = (change.position.x / size.width * duration).coerceIn(0.0, duration)
                    val minimum = minOf(duration, .1)
                    update(if (movingStart) range.copy(start = time.coerceAtMost((range.end - minimum).coerceAtLeast(0.0)))
                    else range.copy(end = time.coerceAtLeast((range.start + minimum).coerceAtMost(duration))))
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().then(handles)) {
                val width = maxWidth
                if (editing) Canvas(Modifier.fillMaxSize()) {
                    val y = size.height * .55f
                    drawLine(border, Offset(0f, y), Offset(size.width, y), 4.dp.toPx())
                    drawLine(secondary, Offset((size.width * normalized.start).toFloat(), y),
                        Offset((size.width * normalized.end).toFloat(), y), 5.dp.toPx())
                }
                listOf("A" to normalized.start, "B" to normalized.end).forEach { (label, fraction) ->
                    Box(Modifier.offset(x = (width * fraction.toFloat() - 9.dp).coerceIn(0.dp, (width - 18.dp).coerceAtLeast(0.dp)))
                        .align(Alignment.CenterStart).size(18.dp).clip(controlsShape)
                        .background(if (editing) Color.White else panel), contentAlignment = Alignment.Center) {
                        Text(label, color = if (editing) canvas else secondary, fontSize = 10.sp, lineHeight = 12.sp)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(time(position.coerceIn(0.0, duration)), color = secondary, fontSize = 12.sp)
            Text("-" + time((duration - position).coerceAtLeast(0.0)), color = secondary, fontSize = 12.sp)
        }
    }
}

internal fun time(seconds: Double, decimals: Boolean = false): String {
    val value = seconds.coerceAtLeast(0.0)
    val whole = value.toInt()
    val text = "%d:%02d".format(java.util.Locale.ROOT, whole / 60, whole % 60)
    return if (decimals) "$text.${((value * 10).toInt() % 10)}" else text
}

@Composable
private fun PlayerSheetHeader(title: String, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        PlayerIconButton(R.drawable.player_close, "Close", action = close)
    }
}

@Composable
private fun OptionRow(icon: Int, label: String, enabled: Boolean = true, onClick: (() -> Unit)? = null, control: @Composable () -> Unit) {
    val row = if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier
    Row(row.fillMaxWidth().heightIn(min = 52.dp).alpha(if (enabled) 1f else .42f), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(30.dp)) { PlayerIcon(icon, null) }
        Text(label, Modifier.weight(1f))
        control()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choices(labels: List<String>, selected: Int, modifier: Modifier = Modifier, onChoice: (Int) -> Unit) {
    val fill = modifier != Modifier
    Row(modifier.clip(controlsShape).background(Color(0xff232325)).border(1.dp, border, controlsShape).padding(3.dp)) {
        labels.forEachIndexed { index, name ->
            val active = index == selected
            val fillColor by animateColorAsState(if (active) Color.White else Color.Transparent, label = "choice fill")
            val textColor by animateColorAsState(if (active) canvas else secondary, label = "choice text")
            val sizing = if (fill) Modifier.weight(1f).height(42.dp) else Modifier.height(32.dp)
            Box(sizing.clip(RoundedCornerShape(7.dp)).background(fillColor)
                .clickable(onClick = { onChoice(index) }).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Text(name, fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = textColor)
            }
        }
    }
}

@Composable
private fun Stepper(value: Int, range: IntRange, label: String, onValue: (Int) -> Unit) {
    Row(Modifier.clip(controlsShape).background(Color(0xff232325)).border(1.dp, border, controlsShape),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton({ onValue(value - 1) }, Modifier.size(36.dp), enabled = value > range.first) {
            PlayerIcon(R.drawable.player_down, "Decrease $label")
        }
        Text(value.toString(), Modifier.width(25.dp), textAlign = TextAlign.Center)
        IconButton({ onValue(value + 1) }, Modifier.size(36.dp), enabled = value < range.last) {
            PlayerIcon(R.drawable.player_up, "Increase $label")
        }
    }
}

@Composable
private fun TempoRuler(value: String, step: (Int) -> Unit, reset: () -> Unit) {
    val latestStep by rememberUpdatedState(step)
    var dragOffset by remember { mutableFloatStateOf(0f) }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.player_ui_tempo), color = secondary, fontSize = 12.sp)
        Box(Modifier.padding(top = 12.dp).size(56.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
            Text(value, color = canvas, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedIconButton(onClick = { step(-1) }) { Text("−", fontSize = 20.sp) }
            Canvas(Modifier.weight(1f).height(43.dp).padding(horizontal = 9.dp).pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragOffset = 0f }, onDragEnd = { dragOffset = 0f },
                    onDragCancel = { dragOffset = 0f }
                ) { change, delta ->
                    change.consume()
                    val pitch = (size.width / 22f).coerceAtLeast(1f)
                    dragOffset += delta
                    val steps = (dragOffset / pitch).toInt()
                    if (steps != 0) {
                        latestStep(-steps)
                        dragOffset -= steps * pitch
                    }
                }
            }) {
                for (i in 0..22) {
                    val x = size.width * i / 22 + if (i == 11) 0f else dragOffset
                    val height = when { i == 11 -> .9f; i % 2 == 0 -> .65f; else -> .45f }
                    val top = (1 - height) * size.height / 2
                    drawLine(if (i == 11) Color.White else muted.copy(alpha = .53f), Offset(x, top),
                        Offset(x, size.height - top), strokeWidth = if (i == 11) 2.dp.toPx() else 1.dp.toPx())
                }
            }
            OutlinedIconButton(onClick = { step(1) }) { Text("+", fontSize = 20.sp) }
        }
        TextButton(onClick = reset) { Text(stringResource(R.string.player_ui_reset), color = secondary) }
    }
}
