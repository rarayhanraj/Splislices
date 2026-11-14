package com.splislices.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import java.util.UUID
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.splislices.app.R
import com.splislices.app.audio.*
import com.splislices.app.library.LibraryViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class EditorKind { CHORDS, LYRICS }
private val editorShape = RoundedCornerShape(9.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongEditor(kind: EditorKind, song: PlayerSong, player: AudioPlayerManager, library: LibraryViewModel, onClose: () -> Unit) {
    var edits by remember { mutableStateOf(song.edits) }
    val draft = remember(edits, song.originalTimeline) { song.originalTimeline.withEdits(edits) }
    val chords = kind == EditorKind.CHORDS
    val phase = song.currentSettings.gridStartBeat ?: song.originalTimeline.gridPhase
    val bars = remember(draft, chords, phase) { if (chords) draft.bars(phase) else emptyList() }
    val entries = remember(edits) { edits.editableLyrics(song.originalTimeline.lyrics) }
    val starts = remember(draft, bars, chords) { if (chords) bars.map { it.cells.first().time } else draft.lyrics.map(LyricLine::start) }
    val position by player.currentPositionSec.collectAsState()
    val playing by player.isPlaying.collectAsState()
    val seekRevision by player.seekRevision.collectAsState()
    val preferences by library.chordPreferences.collectAsState()
    val duration = song.packageInfo.durationSec
    var seek by remember { mutableStateOf<Double?>(null) }
    val displayedPosition = seek ?: position
    val current = atOrBefore(starts, displayedPosition) { it }
    val beat = atOrBefore(draft.gridChords, displayedPosition, ChordCell::time)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
    var selected by remember { mutableIntStateOf(-1) }
    var selectedLyric by remember { mutableStateOf<String?>(null) }
    var timestamp by remember { mutableStateOf<LyricTimeTarget?>(null) }
    var keyboard by remember { mutableIntStateOf(-1) }
    var discard by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var browsing by remember { mutableStateOf(false) }
    val observeScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) browsing = true
                return Offset.Zero
            }
        }
    }
    val dirty = edits != song.edits

    fun back() {
        when {
            saving -> Unit
            keyboard >= 0 -> { keyboard = -1; selected = -1 }
            timestamp != null -> timestamp = null
            dirty -> discard = true
            else -> onClose()
        }
    }

    BackHandler { back() }
    LaunchedEffect(seekRevision) { browsing = false }
    LaunchedEffect(browsing, list.isScrollInProgress) {
        if (browsing && !list.isScrollInProgress) {
            delay(5000)
            browsing = false
        }
    }
    val previewing = seek != null
    LaunchedEffect(current, browsing, seekRevision, previewing, starts.size) {
        if ((!browsing || previewing) && starts.isNotEmpty()) {
            val index = current.coerceAtLeast(0)
            val previous = (index - 1).coerceAtLeast(0)
            if (previewing || list.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                list.scrollToItem(previous)
            } else if (list.firstVisibleItemIndex != previous) {
                list.animateScrollToItem(previous)
            }
        }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 16.dp)) {
        Box(Modifier.fillMaxWidth().height(64.dp)) {
            PlayerIconButton(R.drawable.player_back, "Back", Modifier.align(Alignment.CenterStart), action = ::back)
            Column(Modifier.align(Alignment.Center).padding(horizontal = 58.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (chords) "Edit Chords" else "Edit Lyrics", fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1)
                Text("${song.packageInfo.title} • ${song.packageInfo.artist}", color = secondary, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = {
                saving = true
                scope.launch {
                    try {
                        library.saveEdits(song.versionId, edits.encode())
                        song.edits = edits
                        onClose()
                    } catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        failure = error.localizedMessage ?: "Could not save changes"
                    } finally { saving = false }
                }
            }, modifier = Modifier.align(Alignment.CenterEnd), enabled = !saving) { Text(stringResource(R.string.player_ui_save)) }
        }
        HorizontalDivider(color = border)
        if (chords && starts.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("No chords available", color = secondary)
            }
        } else LazyColumn(Modifier.weight(1f).nestedScroll(observeScroll), state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
            if (chords) itemsIndexed(bars) { index, bar ->
                Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(42.dp).heightIn(min = 48.dp).clickable {
                            player.seekToSeconds(bar.cells.first().time)
                        }, contentAlignment = Alignment.Center) {
                            Text((index + 1).toString(), color = if (index == current) Color.White else secondary)
                        }
                        ChordGridRow(bar.cells, bar.first, beat, Modifier.weight(1f),
                            flat = preferences.flat, detail = true, selected = selected) { cellIndex ->
                            selected = cellIndex
                            keyboard = cellIndex
                        }
                    }
                    if (bar.lyric.isNotBlank()) Text(bar.lyric, Modifier.fillMaxWidth().padding(start = 38.dp, top = 8.dp),
                        textAlign = TextAlign.Center, color = secondary)
                }
            } else {
                itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                    val line = entry.line
                    val previousEnd = entries.getOrNull(index - 1)?.line?.end ?: 0.0
                    LyricGap(previousEnd, line.start) { timestamp = LyricTimeTarget(null, previousEnd, line.start) }
                    val active = selectedLyric == entry.id
                    val fill by animateColorAsState(if (active) panel else Color.Transparent, label = "lyric selection")
                    Row(Modifier.fillMaxWidth().clip(editorShape)
                        .background(fill).padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { timestamp = LyricTimeTarget(entry, previousEnd, entries.getOrNull(index + 1)?.line?.start ?: duration) }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(time(line.start, true), color = if (active || index == current) Color.White else muted)
                        }
                        if (active) {
                            val focus = remember { FocusRequester() }
                            BasicTextField(line.text, { text ->
                                val updated = line.copy(text = text)
                                edits = edits.changeLyric(entry, updated.copy(words = updated.linearWords()))
                            }, Modifier.weight(1f).focusRequester(focus).padding(8.dp), textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                                cursorBrush = SolidColor(Color.White))
                            LaunchedEffect(index) { focus.requestFocus() }
                            TextButton(onClick = { selectedLyric = null }) { Text(stringResource(R.string.player_ui_done)) }
                        } else {
                            Text(line.text, Modifier.weight(1f).clickable { selectedLyric = entry.id }.heightIn(min = 48.dp).padding(8.dp),
                                color = if (index == current) Color.White else secondary, fontSize = 16.sp)
                            PlayerIconButton(R.drawable.player_edit_lyrics, "Edit lyric") { selectedLyric = entry.id }
                        }
                    }
                }
                item(key = "last-gap") {
                    val from = entries.lastOrNull()?.line?.end ?: 0.0
                    LyricGap(from, duration) { timestamp = LyricTimeTarget(null, from, duration) }
                }
            }
        }
        HorizontalDivider(color = border)
        Timeline(seek ?: position, duration, null, false, {
            if (seek == null) player.onSeekStarted()
            seek = it
        }, {
            seek?.let(player::seekToSeconds)
            seek = null
        }, {})
        TransportControls(player, playing, Modifier.height(74.dp))
        Text(if (chords) "Tap a group number to seek" else "Tap a timestamp to edit",
            Modifier.fillMaxWidth().padding(bottom = 8.dp), color = muted, fontSize = 12.sp, textAlign = TextAlign.Center)
    }

    timestamp?.let { target ->
        val entry = target.entry
        val original = entry?.originalIndex?.let(song.originalTimeline.lyrics::get)
        val added = entry?.let { edits.addedLyrics[it.id] }
        val resetRange = original?.let { it.start to it.end } ?: added?.let { it.initialStart to it.initialEnd }
        LyricTimeSheet(target, resetRange, onClose = { timestamp = null }) { line ->
            if (entry == null) {
                val id = UUID.randomUUID().toString()
                edits = edits.copy(addedLyrics = edits.addedLyrics + (id to AddedLyric(line, line.start, line.end)))
                selectedLyric = null
            } else edits = edits.changeLyric(entry, line)
            timestamp = null
        }
    }
    if (keyboard >= 0) {
        val index = keyboard
        val cell = draft.gridChords[index]
        val closeKeyboard = {
            selected = -1
            keyboard = -1
        }
        val reset = if (index in edits.gridChords || index in edits.chords) {
            { edits = edits.resetChordAt(index); closeKeyboard() }
        } else null
        ChordKeyboard(cell.chord.takeUnless { cell.continuation }, preferences.flat,
            onDismiss = closeKeyboard, onReset = reset) {
            edits = edits.copy(gridChords = edits.gridChords + (index to it))
            closeKeyboard()
        }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text(stringResource(R.string.player_ui_discard_changes)) },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.player_ui_discard)) } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(R.string.player_ui_keep_editing)) } })
    failure?.let { message ->
        AlertDialog(onDismissRequest = { failure = null }, title = { Text(stringResource(R.string.player_ui_could_not_save_changes)) }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.player_ui_ok)) } })
    }
}

private data class LyricTimeTarget(val entry: EditableLyric?, val minimum: Double, val maximum: Double)

@Composable
private fun LyricGap(minimum: Double, maximum: Double, add: () -> Unit) {
    if (maximum - minimum >= .1 - 1e-8) {
        TextButton(onClick = add, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text("+", Modifier.semantics { contentDescription = "Add lyric line" }, fontSize = 22.sp)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricTimeSheet(target: LyricTimeTarget, resetRange: Pair<Double, Double>?,
    onClose: () -> Unit, onSave: (LyricLine) -> Unit) {
    val line = target.entry?.line
    var start by remember(target) { mutableStateOf(lyricTimeInput(line?.start ?: target.minimum)) }
    var end by remember(target) { mutableStateOf(lyricTimeInput(line?.end ?: target.maximum)) }
    var text by remember(target) { mutableStateOf(line?.text.orEmpty()) }
    val first = parseLyricTime(start)
    val last = parseLyricTime(end)
    val valid = validLyricRange(first, last, target.minimum, target.maximum)
    ModalBottomSheet(onDismissRequest = onClose, containerColor = panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (line == null) "Add lyric line" else "Lyric timestamp", Modifier.weight(1f),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold)
                TextButton(enabled = valid && text.isNotBlank(), onClick = {
                    val updated = LyricLine(requireNotNull(first), requireNotNull(last), text.trim())
                    val words = if (line != null && line.start == updated.start && line.end == updated.end &&
                        line.text == updated.text) line.words else updated.linearWords()
                    onSave(updated.copy(words = words))
                }) { Text(stringResource(R.string.player_ui_done)) }
            }
            if (line == null) OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(),
                label = { Text("Lyrics") }, singleLine = true)
            Text("${time(target.minimum, true)} – ${time(target.maximum, true)}", color = secondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val invalid = !valid
                OutlinedTextField(start, { start = it }, Modifier.weight(1f), isError = invalid,
                    label = { Text("Start") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
                OutlinedTextField(end, { end = it }, Modifier.weight(1f), isError = invalid,
                    label = { Text("End") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
            }
            AnimatedVisibility(!valid) {
                Text("Enter a start and end inside the available range. Start must be before end.",
                    color = MaterialTheme.colorScheme.error)
            }
            resetRange?.let { (originalStart, originalEnd) ->
                TextButton(onClick = {
                    start = lyricTimeInput(originalStart)
                    end = lyricTimeInput(originalEnd)
                }) { Text(stringResource(R.string.player_ui_reset)) }
            }
        }
    }
}

private fun lyricTimeInput(seconds: Double): String {
    val minutes = (seconds / 60).toInt()
    val remainder = java.math.BigDecimal.valueOf(seconds).subtract(java.math.BigDecimal.valueOf(minutes * 60L))
        .stripTrailingZeros().toPlainString()
    val fraction = if ('.' in remainder) remainder else "$remainder.0"
    return "$minutes:" + if (remainder.substringBefore('.').length == 1) "0$fraction" else fraction
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChordKeyboard(
    initial: Chord?, flat: Boolean, onDismiss: () -> Unit, onReset: (() -> Unit)?, onDone: (Chord) -> Unit
) {
    val roots = remember(flat) { List(12) { shiftNote("C", it, flat) } }
    var root by remember { mutableStateOf(initial?.root?.let { shiftNote(it, 0, flat) }) }
    var quality by remember { mutableStateOf(chordQualities.firstOrNull { it.id == initial?.quality } ?: chordQualities.first()) }
    var bass by remember { mutableStateOf(initial?.bass?.let { shiftNote(it, 0, flat) }) }
    val rootNote = root
    val bassNotes = rootNote?.let { note -> quality.intervals.map { shiftNote(note, it, flat) } }.orEmpty()
    val chord = Chord(rootNote, if (rootNote == null) "none" else quality.id, bass)
    val chordLabel = formatChord(ChordCell(0.0, chord, false), 0, 0, flat, true)
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = panel, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(color = Color.White, shape = editorShape) {
                    Text(chordLabel, Modifier.padding(8.dp), color = canvas, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                Text(if (rootNote == null) "No chord" else "$rootNote ${quality.name}", Modifier.weight(1f),
                    fontWeight = FontWeight.Bold, maxLines = 2)
                Button(onClick = { onDone(chord) }) { Text(stringResource(R.string.player_ui_done)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(enabled = onReset != null, onClick = { onReset?.invoke() }) {
                    Text(stringResource(R.string.player_ui_reset))
                }
                TextButton(onClick = { root = null; bass = null }) {
                    Text(stringResource(R.string.player_ui_clear))
                }
            }
            Text(stringResource(R.string.player_ui_root_note), color = secondary, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
            roots.chunked(6).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { note -> ChordKey(note, note == rootNote, Modifier.weight(1f)) { root = note; bass = null } }
                }
            }
            Text(stringResource(R.string.player_ui_chord_quality), color = secondary, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            chordQualities.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { option ->
                        ChordKey(option.label, option == quality, Modifier.weight(1f)) {
                            quality = option
                            if (root == null) root = "C"
                            bass = null
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Text(stringResource(R.string.player_ui_bass), color = secondary, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ChordKey("/ Root", bass == null, Modifier.weight(1.3f)) { bass = null }
                bassNotes.forEach { note -> ChordKey("/ $note", bass == note, Modifier.weight(1f)) { bass = note } }
            }
        }
    }
}

@Composable
private fun ChordKey(label: String, active: Boolean, modifier: Modifier, select: () -> Unit) {
    val fill by animateColorAsState(if (active) Color.White else Color(0xff28282a), label = "chord key fill")
    val tint by animateColorAsState(if (active) canvas else secondary, label = "chord key text")
    Box(modifier.heightIn(min = 48.dp).clip(editorShape).background(fill)
        .clickable(onClick = select).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
        Text(label, color = tint, fontSize = 13.sp, maxLines = 1, textAlign = TextAlign.Center)
    }
}
