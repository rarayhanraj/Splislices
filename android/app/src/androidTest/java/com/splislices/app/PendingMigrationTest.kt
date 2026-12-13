package com.splislices.app

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.splislices.app.library.LibraryDatabase
import com.splislices.app.sync.PendingJob
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingMigrationTest {
    @Test fun opensLegacyRoomDatabaseAndKeepsSong() { runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-" + UUID.randomUUID()
        val path = context.getDatabasePath(name)
        path.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
            old.execSQL("CREATE TABLE songs (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL, addedAt INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE player_settings (songId TEXT NOT NULL PRIMARY KEY REFERENCES songs(id) ON DELETE CASCADE, settings TEXT NOT NULL)")
            old.execSQL("CREATE TABLE song_versions (id TEXT NOT NULL PRIMARY KEY, songId TEXT NOT NULL REFERENCES songs(id) ON DELETE CASCADE, active INTEGER NOT NULL, edits TEXT)")
            old.execSQL("CREATE INDEX index_song_versions_songId ON song_versions (songId)")
            old.execSQL("INSERT INTO songs VALUES ('legacy', 'Original', 'Artist', '', 123)")
            old.execSQL("INSERT INTO song_versions VALUES ('legacy', 'legacy', 1, NULL)")
            old.version = 3
        }
        val db = Room.databaseBuilder(context, LibraryDatabase::class.java, name)
            .addMigrations(LibraryDatabase.PENDING_JOBS_MIGRATION).build()
        try {
            assertEquals("Original", db.songs().song("legacy")?.title)
            assertTrue(db.songs().versions("legacy").single().active)
            val entry = PendingJob("local", "remote", "new", null, "default", "auto",
                "originals/local/source.wav", "audio.wav", 10, "uploading", null, 1, 1)
            db.pending().add(entry)
            assertEquals(entry, db.pending().find("local"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    } }
}

