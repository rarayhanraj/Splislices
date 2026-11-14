package com.splislices.app.audio

import com.splislices.app.package_loader.StemPackage
import java.io.File
import kotlin.math.roundToLong
import org.json.JSONObject

internal data class Chord(val root: String?, val quality: String, val bass: String?)
internal data class ChordCell(val time: Double, val chord: Chord?, val continuation: Boolean)
internal data class LyricWord(val text: String, val start: Double, val end: Double)
internal data class LyricLine(val start: Double, val end: Double, val text: String, val words: List<LyricWord> = emptyList())
internal data class ChordSegment(val start: Double, val end: Double, val chord: Chord)

internal data class SongTimeline(
    val beats: List<Double>,
    val chords: List<ChordCell>,
    val lyrics: List<LyricLine>,
    val chordSegments: List<ChordSegment> = emptyList(),
    val gridChords: List<ChordCell> = chords,
    val gridPhase: Int = 0,
) {
    fun withEdits(edits: SongEdits): SongTimeline {
        var override: Chord? = null
        val editedGrid = gridChords.toMutableList()
        val editedChords = chords.mapIndexed { index, cell ->
            val explicit = edits.chords[index]
            if (!cell.continuation) override = null
            if (explicit != null) override = explicit
            if (override != null && index in editedGrid.indices) override?.let {
                editedGrid[index] = editedGrid[index].copy(chord = it, continuation = explicit == null)
            }
            override?.let { cell.copy(chord = it, continuation = explicit == null) } ?: cell
        }
        var gridOverride: Chord? = null
        val patchedGrid = editedGrid.mapIndexed { index, cell ->
            val explicit = edits.gridChords[index]
            if (!gridChords[index].continuation || edits.chords.containsKey(index)) gridOverride = null
            if (explicit != null) gridOverride = explicit
            gridOverride?.let { cell.copy(chord = it, continuation = explicit == null) } ?: cell
        }
        return copy(chords = editedChords, gridChords = patchedGrid,
            lyrics = edits.editableLyrics(lyrics).map(EditableLyric::line))
    }

    companion object {
        fun read(pkg: StemPackage): SongTimeline {
            val chords = JSONObject(File(pkg.rootDir, "chords.json").readText())
            val beatsJson = chords.getJSONArray("beats")
            val beats = List(beatsJson.length()) { beatsJson.getDouble(it) }
                .filter { it.isFinite() && it >= 0 && it <= pkg.durationSec }.distinct().sorted()
                .ifEmpty { fallbackBeats(pkg.bpm, pkg.durationSec) }
            val segmentsJson = chords.getJSONArray("segments")
            val segments = List(segmentsJson.length()) { index ->
                val obj = segmentsJson.getJSONObject(index)
                ChordSegment(obj.getDouble("start_sec"), obj.getDouble("end_sec"),
                    Chord(obj.note("root"), obj.getString("quality"), obj.note("bass")))
            }.sortedBy(ChordSegment::start)
            val cellTimes = beats.ifEmpty { segments.map(ChordSegment::start).distinct() }
            var previous = -1
            val cells = cellTimes.map { time ->
                val index = atOrBefore(segments, time + .0001, ChordSegment::start)
                val chord = segments.getOrNull(index)?.takeIf { time < it.end }?.chord
                val continuation = chord?.root != null && chord.quality != "none" && previous == index
                previous = index
                ChordCell(time, chord, continuation)
            }
            val lyricsJson = JSONObject(File(pkg.rootDir, "lyrics.json").readText()).getJSONArray("lines")
            val lyrics = List(lyricsJson.length()) { index ->
                val obj = lyricsJson.getJSONObject(index)
                val words = obj.optJSONArray("words")
                LyricLine(obj.getDouble("start_sec"), obj.getDouble("end_sec"), obj.getString("text"),
                    List(words?.length() ?: 0) { wordIndex ->
                        val word = requireNotNull(words).getJSONObject(wordIndex)
                        LyricWord(word.getString("text"), word.getDouble("start_sec"), word.getDouble("end_sec"))
                    })
            }.filter { it.text.isNotBlank() }.sortedBy(LyricLine::start)
            val grid = gridChordCells(beats, segments)
            return SongTimeline(beats, cells, lyrics, segments, grid, estimateGridPhase(grid, segments))
        }
    }

    fun beatFrames(rate: Int) = beats.map { (it * rate).roundToLong() }.distinct().toLongArray()
}

internal fun gridChordCells(beats: List<Double>, segments: List<ChordSegment>): List<ChordCell> {
    var previous = -1
    return beats.mapIndexed { i, time ->
        // Snap a nearby late boundary onto its beat without moving the beat itself.
        val sampleTime = gridSampleTime(time, beats.getOrNull(i + 1))
        val index = atOrBefore(segments, sampleTime, ChordSegment::start)
        val chord = segments.getOrNull(index)?.takeIf { sampleTime < it.end }?.chord
        val continuation = chord?.root != null && chord.quality != "none" && previous == index
        previous = index
        ChordCell(time, chord, continuation)
    }
}

internal fun chordGridGroups(size: Int, phaseAnchor: Int = 0): List<IntRange> {
    if (size <= 0) return emptyList()
    val firstSize = Math.floorMod(phaseAnchor, 4).takeIf { it > 0 } ?: 4
    return buildList {
        add(0 until minOf(size, firstSize))
        for (start in firstSize until size step 4) add(start until minOf(size, start + 4))
    }
}

internal fun estimateGridPhase(cells: List<ChordCell>, segments: List<ChordSegment>): Int {
    if (cells.size < 16) return 0
    val scores = DoubleArray(4)
    var changes = 0
    for (i in cells.indices) {
        val cell = cells[i]
        if (cell.continuation || cell.chord?.root == null || cell.chord.quality == "none") continue
        val sampleTime = gridSampleTime(cells[i].time, cells.getOrNull(i + 1)?.time)
        val segment = segments.getOrNull(atOrBefore(segments, sampleTime, ChordSegment::start)) ?: continue
        // Sustained chord changes are stronger evidence than short passing chords.
        scores[i % 4] += (segment.end - segment.start).coerceIn(0.0, 2.5)
        changes++
    }
    val ranked = scores.indices.sortedByDescending { scores[it] }
    val best = ranked[0]
    return if (changes >= 8 && scores[best] > 1.5 * scores[ranked[1]]) best else 0
}

private fun gridSampleTime(time: Double, next: Double?): Double =
    time + minOf(.080, ((next ?: time) - time) * .20)

internal fun ChordCell.showGridLabel(firstInGroup: Boolean): Boolean = firstInGroup || !continuation

private fun JSONObject.note(key: String): String? = if (isNull(key)) null else getString(key)

internal fun fallbackBeats(bpm: Double?, duration: Double): List<Double> {
    if (bpm == null || !bpm.isFinite() || bpm !in 1.0..1_000.0) return emptyList()
    val interval = 60 / bpm
    return List((duration / interval).toInt() + 1) { it * interval }
}

internal fun <T> atOrBefore(items: List<T>, seconds: Double, time: (T) -> Double): Int {
    var low = 0
    var high = items.size
    while (low < high) {
        val middle = (low + high) / 2
        if (time(items[middle]) <= seconds) low = middle + 1 else high = middle
    }
    return low - 1
}

private val sharps = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
private val flats = listOf("C", "D♭", "D", "E♭", "E", "F", "G♭", "G", "A♭", "A", "B♭", "B")
private val naturalNotes = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)

internal fun shiftNote(note: String, shift: Int, flat: Boolean): String {
    val base = note.firstOrNull()?.let(naturalNotes::get) ?: return note
    val accidental = when (note.getOrNull(1)) {
        '#', '♯' -> 1
        'b', '♭' -> -1
        else -> 0
    }
    val suffix = note.drop(if (accidental == 0) 1 else 2)
    return (if (flat) flats else sharps)[Math.floorMod(base + accidental + shift, 12)] + suffix
}

internal fun formatChord(cell: ChordCell, transpose: Int, capo: Int, flat: Boolean, detail: Boolean): String {
    val chord = cell.chord ?: return "N"
    val root = chord.root ?: return "N"
    if (chord.quality == "none") return "N"
    if (cell.continuation) return "•"
    val shift = transpose - capo
    val suffix = when {
        chord.quality == "maj" -> ""
        !detail -> if (chord.quality.startsWith("min") || chord.quality in setOf("dim", "dim7", "hdim7")) "m" else ""
        else -> when (chord.quality) {
            "min" -> "m"
            "min7" -> "m7"
            "min6" -> "m6"
            "minmaj7" -> "m(maj7)"
            "hdim7" -> "m7♭5"
            "maj6" -> "6"
            else -> chord.quality
        }
    }
    val bass = if (detail) chord.bass?.let { "/" + shiftNote(it, shift, flat) }.orEmpty() else ""
    return shiftNote(root, shift, flat) + suffix + bass
}

internal data class LoopRange(val start: Double, val end: Double) {
    companion object {
        fun initial(position: Double, duration: Double): LoopRange {
            val minimum = minOf(duration, .1)
            val start = position.coerceIn(0.0, duration - minimum)
            return LoopRange(start, (start + 10).coerceAtMost(duration))
        }
    }
}
