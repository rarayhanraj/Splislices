package com.splislices.app.audio

import org.json.JSONArray
import org.json.JSONObject

internal data class AddedLyric(val line: LyricLine, val initialStart: Double, val initialEnd: Double)

internal data class SongEdits(
    val chords: Map<Int, Chord> = emptyMap(),
    val lyrics: Map<Int, LyricLine> = emptyMap(),
    val gridChords: Map<Int, Chord> = emptyMap(),
    val addedLyrics: Map<String, AddedLyric> = emptyMap()
) {
    fun resetChordAt(beat: Int): SongEdits =
        copy(chords = chords - beat, gridChords = gridChords - beat)

    fun encode(): String = JSONObject().apply {
        put("chords", JSONArray(chords.map { (index, chord) ->
            JSONObject().put("index", index).put("root", chord.root).put("quality", chord.quality).put("bass", chord.bass)
        }))
        put("lyrics", JSONArray(lyrics.map { (index, line) ->
            JSONObject().put("index", index).put("text", line.text).put("start", line.start).put("end", line.end)
                .put("words", JSONArray(line.words.map { JSONObject().put("text", it.text).put("start", it.start).put("end", it.end) }))
        }))
        put("gridChords", JSONArray(gridChords.map { (index, chord) ->
            JSONObject().put("index", index).put("root", chord.root).put("quality", chord.quality).put("bass", chord.bass)
        }))
        put("addedLyrics", JSONArray(addedLyrics.map { (id, addition) ->
            JSONObject().put("id", id).put("text", addition.line.text)
                .put("start", addition.line.start).put("end", addition.line.end)
                .put("initialStart", addition.initialStart).put("initialEnd", addition.initialEnd)
        }))
    }.toString()

    companion object {
        fun decode(raw: String?): SongEdits {
            if (raw == null) return SongEdits()
            val data = JSONObject(raw)
            val chords = data.getJSONArray("chords").objects().associate {
                it.getInt("index") to Chord(it.nullable("root"), it.getString("quality"), it.nullable("bass"))
            }
            val lyrics = data.getJSONArray("lyrics").objects().associate {
                it.getInt("index") to LyricLine(it.getDouble("start"), it.getDouble("end"), it.getString("text"),
                    it.getJSONArray("words").objects().map { word ->
                        LyricWord(word.getString("text"), word.getDouble("start"), word.getDouble("end"))
                    })
            }
            val gridChords = data.optJSONArray("gridChords")?.objects()?.associate {
                it.getInt("index") to Chord(it.nullable("root"), it.getString("quality"), it.nullable("bass"))
            }.orEmpty()
            val addedLyrics = data.optJSONArray("addedLyrics")?.objects()?.associate {
                val line = LyricLine(it.getDouble("start"), it.getDouble("end"), it.getString("text"))
                it.getString("id") to AddedLyric(line.copy(words = line.linearWords()), it.getDouble("initialStart"), it.getDouble("initialEnd"))
            }.orEmpty()
            return SongEdits(chords, lyrics, gridChords, addedLyrics)
        }
    }
}

internal data class EditableLyric(val id: String, val line: LyricLine, val originalIndex: Int? = null)

internal fun SongEdits.editableLyrics(source: List<LyricLine>): List<EditableLyric> =
    (source.mapIndexed { index, line -> EditableLyric("source-$index", lyrics[index] ?: line, index) } +
        addedLyrics.map { (id, added) -> EditableLyric(id, added.line) }).sortedBy { it.line.start }

internal fun SongEdits.changeLyric(entry: EditableLyric, line: LyricLine): SongEdits {
    val index = entry.originalIndex
    return if (index != null) copy(lyrics = lyrics + (index to line))
    else copy(addedLyrics = addedLyrics + (entry.id to addedLyrics.getValue(entry.id).copy(line = line)))
}

internal fun validLyricRange(start: Double?, end: Double?, minimum: Double, maximum: Double): Boolean =
    start != null && end != null && start.isFinite() && end.isFinite() &&
        start >= minimum && end <= maximum && start < end

internal fun parseLyricTime(value: String): Double? {
    val fields = value.trim().split(':')
    val seconds = fields.last().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
    if (fields.size == 1) return seconds
    if (fields.size != 2 || seconds >= 60) return null
    val minutes = fields.first().toIntOrNull()?.takeIf { it >= 0 } ?: return null
    return minutes * 60.0 + seconds
}

private fun JSONObject.nullable(name: String) = if (isNull(name)) null else getString(name)
private fun JSONArray.objects() = List(length(), ::getJSONObject)

internal fun LyricLine.linearWords(): List<LyricWord> {
    val tokens = Regex("\\s*\\S+").findAll(text.trim()).map { it.value }.toList()
    if (tokens.isEmpty() || end <= start) return emptyList()
    val interval = (end - start) / tokens.size
    return tokens.mapIndexed { index, word -> LyricWord(word, start + index * interval, start + (index + 1) * interval) }
}

internal fun moveLyric(lines: List<LyricLine>, index: Int, target: Double, duration: Double): LyricLine {
    val line = lines[index]
    val minimum = lines.getOrNull(index - 1)?.end?.coerceAtMost(line.start) ?: 0.0
    val maximum = lines.getOrNull(index + 1)?.start?.coerceAtLeast(line.end) ?: duration.coerceAtLeast(line.end)
    val length = line.end - line.start
    val start = target.coerceIn(minimum, (maximum - length).coerceAtLeast(minimum))
    val shift = start - line.start
    return line.copy(start = start, end = start + length, words = line.words.map {
        it.copy(start = it.start + shift, end = it.end + shift)
    })
}

internal data class ChordBar(val first: Int, val cells: List<ChordCell>, val lyric: String)

internal fun SongTimeline.bars(phase: Int): List<ChordBar> {
    val groups = chordGridGroups(gridChords.size, phase)
    val lyricByBar = Array(groups.size) { mutableListOf<String>() }
    lyrics.forEach { line ->
        val wordsByBar = line.words.ifEmpty(line::linearWords)
            .groupBy { word -> atOrBefore(groups, word.start) { gridChords[it.first].time } }
        wordsByBar.forEach { (bar, words) ->
            lyricByBar.getOrNull(bar)?.add(words.joinToString("") { it.text }.trim())
        }
    }
    return groups.mapIndexed { i, group -> ChordBar(group.first, gridChords.slice(group), lyricByBar[i].joinToString(" ")) }
}

internal data class ChordQuality(val id: String, val label: String, val name: String, val intervals: List<Int>)

internal val chordQualities = listOf(
    ChordQuality("maj", "Maj", "Major", listOf(4, 7)),
    ChordQuality("min", "min (m)", "Minor", listOf(3, 7)),
    ChordQuality("7", "7", "Dominant seventh", listOf(4, 7, 10)),
    ChordQuality("min7", "m7", "Minor seventh", listOf(3, 7, 10)),
    ChordQuality("maj7", "maj7", "Major seventh", listOf(4, 7, 11)),
    ChordQuality("sus4", "sus4", "Suspended fourth", listOf(5, 7)),
    ChordQuality("sus2", "sus2", "Suspended second", listOf(2, 7)),
    ChordQuality("dim", "dim", "Diminished", listOf(3, 6)),
    ChordQuality("aug", "aug", "Augmented", listOf(4, 8)),
    ChordQuality("maj6", "6", "Major sixth", listOf(4, 7, 9)),
    ChordQuality("min6", "m6", "Minor sixth", listOf(3, 7, 9)),
    ChordQuality("add9", "add9", "Added ninth", listOf(4, 7, 2)),
    ChordQuality("dim7", "dim7", "Diminished seventh", listOf(3, 6, 9)),
    ChordQuality("hdim7", "m7♭5", "Half-diminished seventh", listOf(3, 6, 10)),
    ChordQuality("minmaj7", "m(maj7)", "Minor major seventh", listOf(3, 7, 11))
)
