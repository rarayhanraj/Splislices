package com.splislices.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.splislices.app.library.LibraryDatabase
import com.splislices.app.library.Song
import com.splislices.app.library.SongSort
import com.splislices.app.library.SongVersion
import com.splislices.app.audio.SongEdits
import com.splislices.app.audio.Chord
import com.splislices.app.audio.LyricLine
import com.splislices.app.package_loader.StemPackageLoader
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryImportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun roomPersistsAndSortsSongs() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val dao = db.songs()
            val alpha = Song("a", "Alpha", "Second", "", 10)
            val beta = Song("b", "Beta", "First", "", 20)
            dao.add(alpha)
            dao.add(beta)
            val songs = dao.observe().first()
            assertEquals(listOf(beta, alpha), SongSort.NEWEST.apply(songs))
            assertEquals(listOf(alpha, beta), SongSort.TITLE_ASC.apply(songs))
            assertEquals(listOf(beta, alpha), SongSort.ARTIST_ASC.apply(songs))
            dao.saveSettings(com.splislices.app.library.SongSettingsRow(alpha.id, "settings"))
            assertEquals("settings", dao.settings(alpha.id))
            dao.remove(alpha.id)
            assertEquals(listOf(beta), dao.observe().first())
            assertNull(dao.settings(alpha.id))
        } finally {
            db.close()
        }
    }

    @Test fun badImportLeavesNoPartialPackage() {
        val root = File(context.filesDir, "packages")
        val before = root.list().orEmpty().toSet()
        val broken = File.createTempFile("broken", ".zip", context.cacheDir)
        try {
            ZipOutputStream(broken.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("meta.json"))
                zip.write("{}".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("../escaped.opus"))
                zip.write(1)
                zip.closeEntry()
            }
            assertThrows(IllegalArgumentException::class.java) {
                StemPackageLoader.unpackZip(context, broken.inputStream())
            }
            assertEquals(before, root.list().orEmpty().toSet())
        } finally {
            broken.delete()
        }
    }

    @Test fun songVersionsKeepTheirOwnEditsAndAreRemovedWithSong() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val dao = db.songs()
            dao.add(Song("song", "Original", "Artist", "", 0))
            dao.addVersion(SongVersion("v1", "song", true))
            dao.addVersion(SongVersion("v2", "song", false))
            val edits = SongEdits(mapOf(0 to Chord("A", "min", "C")), mapOf(0 to LyricLine(1.0, 2.0, "Edited")))
            dao.saveEdits("v2", edits.encode())
            dao.activate("song", "v2")
            dao.rename("song", "Renamed", "New Artist")
            assertEquals("Renamed", dao.song("song")?.title)
            val versions = dao.versions("song")
            assertEquals("v2", versions.single { it.active }.id)
            assertEquals(edits, SongEdits.decode(versions.single { it.active }.edits))
            assertNull(versions.single { !it.active }.edits)
            dao.remove("song")
            assertTrue(dao.versions("song").isEmpty())
        } finally {
            db.close()
        }
    }

    @Test fun importProvidedPackagesAndPreserveExistingOnDuplicate() {
        val fixtures = File(context.filesDir, "test-fixtures").listFiles().orEmpty().filter { it.extension == "zip" }
        org.junit.Assume.assumeTrue("Provide private Opus fixtures on the test device", fixtures.isNotEmpty())
        val imported = mutableListOf<File>()
        try {
            fixtures.forEach { fixture ->
                val pkg = StemPackageLoader.unpackZip(context, fixture.inputStream())
                imported.add(pkg.rootDir)
                assertTrue(pkg.stems.all { it.localPcmFile!!.length() > 0 })
                assertTrue(StemPackageLoader.listInstalledPackages(context).any { it.songId == pkg.songId })
                assertThrows(IllegalArgumentException::class.java) {
                    StemPackageLoader.unpackZip(context, fixture.inputStream())
                }
                assertTrue(pkg.rootDir.isDirectory)
            }
        } finally {
            imported.forEach { it.deleteRecursively() }
        }
    }
}
