package com.splislices.app

import com.splislices.app.audio.*
import com.splislices.app.library.PlayerSettings
import com.splislices.app.library.tempoFactorForStep
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerMathTest {
    @Test fun importedVersionDoesNotReuseLegacyAbsoluteBpm() {
        val old = PlayerSettings(tempoStep = 96)
        assertEquals(1f, old.playbackTempo(95.7, isOriginalVersion = true), .0001f)
        assertEquals(.512f, tempoFactorForStep(96, 187.5), .0001f)
        assertEquals(1f, old.playbackTempo(187.5, isOriginalVersion = false), .0001f)
        assertEquals(.9f, PlayerSettings(tempoFactor = .9f).playbackTempo(187.5, false), .0001f)
    }

    @Test fun automaticGridPhaseFindsSustainedChangesAndRejectsAmbiguity() {
        val beats = List(48) { it * .4 }
        val c = Chord("C", "maj", null)
        val g = Chord("G", "maj", null)
        val changes = (1..41 step 4).mapIndexed { i, beat ->
            ChordSegment(beats[beat] + .03, (beat + 4) * .4 + .03, if (i % 2 == 0) c else g)
        }
        assertEquals(1, estimateGridPhase(gridChordCells(beats, changes), changes))
        val ambiguous = (0..43).map { i -> ChordSegment(beats[i], beats[i + 1], if (i % 2 == 0) c else g) }
        assertEquals(0, estimateGridPhase(gridChordCells(beats, ambiguous), ambiguous))
    }

    @Test fun gridKeepsPickupAndFourBeatGroupsIndependentOfChordChanges() {
        assertEquals(listOf(0..1, 2..5, 6..9), chordGridGroups(10, phaseAnchor = 2))
        assertEquals(listOf(0..3, 4..7, 8..9), chordGridGroups(10))
        val c = Chord("C", "maj", null)
        val f = Chord("F", "maj", null)
        val rest = Chord(null, "none", null)
        val cells = gridChordCells(listOf(.4, .9, 1.45, 1.9, 2.4, 3.0), listOf(
            ChordSegment(.1, 1.51, c),
            ChordSegment(1.51, 2.8, f),
            ChordSegment(2.8, 4.0, rest),
        ))
        assertEquals(listOf(c, c, f, f, f, rest), cells.map(ChordCell::chord))
        assertEquals(listOf(false, true, false, true, true, false), cells.map(ChordCell::continuation))
        assertEquals(3, atOrBefore(cells, 2.0, ChordCell::time))
        assertEquals(listOf(0, 2, 4, 5), chordGridGroups(cells.size).flatMap { group ->
            group.filter { cells[it].showGridLabel(it == group.first) }
        })
    }

    @Test fun chordUsesTransposeMinusCapoAndPreservesDetail() {
        val chord = ChordCell(0.0, Chord("Bb", "add9", "F"), false)
        assertEquals("Badd9/F♯", formatChord(chord, 3, 2, false, true))
        assertEquals("B♭", formatChord(chord, -1, -1, true, false))
        assertEquals("C♯m7♭5", formatChord(ChordCell(0.0, Chord("C", "hdim7", null), false), 1, 0, false, true))
        assertEquals("Bm", formatChord(ChordCell(0.0, Chord("C", "dim7", null), false), -1, 0, false, false))
        assertEquals("•", formatChord(chord.copy(continuation = true), 0, 0, false, true))
        assertEquals("N", formatChord(ChordCell(0.0, null, false), 0, 0, false, true))
        assertEquals("D♭ minor", shiftNote("C minor", 1, true))
    }

    @Test fun beatLookupAndFallbackUseSourceSeconds() {
        val beats = fallbackBeats(120.0, 1.0)
        assertEquals(listOf(0.0, .5, 1.0), beats)
        assertEquals(0, atOrBefore(beats, .49) { it })
        assertEquals(1, atOrBefore(beats, .50) { it })
        assertEquals(-1, atOrBefore(beats, -.01) { it })
        assertEquals(emptyList<Double>(), fallbackBeats(null, 100.0))
    }

    @Test fun defaultLoopFitsNearEnd() {
        assertEquals(LoopRange(20.0, 30.0), LoopRange.initial(20.0, 60.0))
        assertEquals(LoopRange(59.9, 60.0), LoopRange.initial(60.0, 60.0))
    }

    @Test fun lyricWordsStayWithinLineAndEnterTheRightBar() {
        val lyrics = LyricLine(2.0, 6.0, "one two three four")
        val words = lyrics.linearWords()
        assertEquals("one two three four", words.joinToString("") { it.text })
        assertEquals(listOf(2.0, 3.0, 4.0, 5.0), words.map(LyricWord::start))
        val cells = (0..7).map { ChordCell(it.toDouble(), Chord("C", "maj", null), it != 0) }
        val timeline = SongTimeline(emptyList(), cells, listOf(lyrics))
        assertEquals(listOf("one two", "three four"), timeline.bars(0).map(ChordBar::lyric))
        val shifted = moveLyric(listOf(lyrics.copy(words = words), LyricLine(7.0, 8.0, "next")), 0, 10.0, 12.0)
        assertEquals(3.0, shifted.start, 0.000001)
        assertEquals(7.0, shifted.end, 0.000001)
        assertEquals(3.0, shifted.words.first().start, 0.000001)
    }

    @Test fun editOnContinuationCreatesNewSegmentUntilNextOriginalChord() {
        val c = Chord("C", "maj", null)
        val g = Chord("G", "maj", null)
        val d = Chord("D", "min", null)
        val cells = listOf(ChordCell(0.0, c, false), ChordCell(1.0, c, true),
            ChordCell(2.0, c, true), ChordCell(3.0, g, false))
        val edited = SongTimeline(emptyList(), cells, emptyList()).withEdits(SongEdits(chords = mapOf(1 to d)))
        assertEquals(listOf(c, d, d, g), edited.chords.map(ChordCell::chord))
        assertEquals(listOf(false, false, true, false), edited.chords.map(ChordCell::continuation))
    }

    @Test fun gridEditSurvivesPhaseChangesAndOverridesLegacyEditAtTheSameBeat() {
        val c = Chord("C", "maj", null)
        val g = Chord("G", "maj", null)
        val f = Chord("F", "maj", null)
        val cells = List(9) { ChordCell(it.toDouble(), c, it != 0) }
        val edited = SongTimeline(emptyList(), cells, emptyList())
            .withEdits(SongEdits(chords = mapOf(2 to f), gridChords = mapOf(2 to g)))
        assertEquals(g, edited.bars(0).first().cells[2].chord)
        assertEquals(g, edited.bars(2)[1].cells.first().chord)
    }

    @Test fun chordResetRestoresContinuationAndPreservesOtherEdits() {
        val c = Chord("C", "maj", null)
        val g = Chord("G", "maj", null)
        val n = Chord(null, "none", null)
        val cells = List(4) { ChordCell(it.toDouble(), c, it != 0) }
        val timeline = SongTimeline(emptyList(), cells, emptyList())
        val edits = SongEdits(chords = mapOf(1 to g), gridChords = mapOf(1 to n, 3 to g))

        val restored = timeline.withEdits(edits.resetChordAt(1)).gridChords
        assertEquals(c, restored[1].chord)
        assertEquals(true, restored[1].continuation)
        assertEquals(g, restored[3].chord)
    }

    @Test fun insertedLyricsKeepOriginalEditsAtTheirOriginalIndices() {
        val original = listOf(LyricLine(1.0, 2.0, "one"), LyricLine(4.0, 5.0, "two"))
        val inserted = AddedLyric(LyricLine(2.0, 3.0, "inserted"), 2.0, 3.0)
        val edits = SongEdits(lyrics = mapOf(1 to original[1].copy(text = "edited")), addedLyrics = mapOf("new" to inserted))
        assertEquals(listOf("one", "inserted", "edited"), edits.editableLyrics(original).map { it.line.text })
        assertEquals(159.5, requireNotNull(parseLyricTime("2:39.5")), .000001)
        assertEquals(null, parseLyricTime("2:60"))
        assertEquals(false, validLyricRange(1.9, 3.0, 2.0, 4.0))
        assertEquals(true, validLyricRange(2.0, 4.0, 2.0, 4.0))
    }
}
