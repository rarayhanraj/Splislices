package com.splislices.app.library

import android.app.Application
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.*
import androidx.room.migration.Migration
import com.splislices.app.sync.*
import androidx.sqlite.db.SupportSQLiteDatabase
import com.splislices.app.package_loader.StemPackage
import com.splislices.app.package_loader.StemPackageLoader
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Entity(tableName = "songs")
data class Song(@PrimaryKey val id: String, val title: String, val artist: String, val album: String, val addedAt: Long)

@Entity(
    tableName = "player_settings",
    foreignKeys = [ForeignKey(entity = Song::class, parentColumns = ["id"], childColumns = ["songId"], onDelete = ForeignKey.CASCADE)]
)
data class SongSettingsRow(@PrimaryKey val songId: String, val settings: String)

@Entity(
    tableName = "song_versions",
    indices = [Index("songId")],
    foreignKeys = [ForeignKey(entity = Song::class, parentColumns = ["id"], childColumns = ["songId"], onDelete = ForeignKey.CASCADE)]
)
data class SongVersion(@PrimaryKey val id: String, val songId: String, val active: Boolean, val edits: String? = null)

internal data class InstalledVersion(val row: SongVersion, val pkg: StemPackage)

@Dao
interface SongDao {
    @Query("SELECT * FROM songs")
    fun observe(): Flow<List<Song>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(song: Song)

    @Query("DELETE FROM songs WHERE id = :id")
    suspend fun remove(id: String)

    @Query("SELECT settings FROM player_settings WHERE songId = :id")
    suspend fun settings(id: String): String?

    @Upsert
    suspend fun saveSettings(row: SongSettingsRow)

    @Query("SELECT EXISTS(SELECT 1 FROM songs WHERE id = :id)")
    suspend fun contains(id: String): Boolean

    @Query("SELECT * FROM songs WHERE id = :id")
    suspend fun song(id: String): Song?

    @Query("UPDATE songs SET title = :title, artist = :artist WHERE id = :id")
    suspend fun rename(id: String, title: String, artist: String)

    @Query("SELECT * FROM song_versions WHERE songId = :id ORDER BY active DESC, id")
    suspend fun versions(id: String): List<SongVersion>

    @Insert
    suspend fun addVersion(version: SongVersion)

    @Query("UPDATE song_versions SET active = (id = :versionId) WHERE songId = :songId")
    suspend fun activate(songId: String, versionId: String)

    @Query("UPDATE song_versions SET edits = :value WHERE id = :versionId")
    suspend fun saveEdits(versionId: String, value: String)

    @Query("DELETE FROM song_versions WHERE id = :id")
    suspend fun deleteVersion(id: String)

    @Query("SELECT EXISTS(SELECT 1 FROM song_versions WHERE id = :id)")
    suspend fun containsVersion(id: String): Boolean
}

@Database(entities = [Song::class, SongSettingsRow::class, SongVersion::class, PendingJob::class], version = 4, exportSchema = false)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun songs(): SongDao
    internal abstract fun pending(): PendingDao

    companion object {
        @Volatile private var instance: LibraryDatabase? = null

        internal fun get(context: android.content.Context): LibraryDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, LibraryDatabase::class.java, "library.db")
                .addMigrations(PLAYER_SETTINGS_MIGRATION, SONG_VERSIONS_MIGRATION, PENDING_JOBS_MIGRATION)
                .build().also { instance = it }
        }

        val PENDING_JOBS_MIGRATION = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE pending_jobs (
                    id TEXT NOT NULL PRIMARY KEY, remoteId TEXT NOT NULL, kind TEXT NOT NULL, songId TEXT,
                    model TEXT NOT NULL, language TEXT NOT NULL, originalPath TEXT NOT NULL, fileName TEXT NOT NULL,
                    bytes INTEGER NOT NULL, status TEXT NOT NULL, error TEXT, createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL)""")
            }
        }

        val PLAYER_SETTINGS_MIGRATION = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS player_settings (songId TEXT NOT NULL PRIMARY KEY, settings TEXT NOT NULL, " +
                        "FOREIGN KEY(songId) REFERENCES songs(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
            }
        }
        val SONG_VERSIONS_MIGRATION = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE song_versions (id TEXT NOT NULL PRIMARY KEY, songId TEXT NOT NULL, " +
                    "active INTEGER NOT NULL, edits TEXT, FOREIGN KEY(songId) REFERENCES songs(id) ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_song_versions_songId ON song_versions(songId)")
                db.execSQL("INSERT INTO song_versions (id, songId, active) SELECT id, id, 1 FROM songs")
            }
        }
    }
}

internal enum class SongSort {
    NEWEST, OLDEST, TITLE_ASC, TITLE_DESC, ARTIST_ASC, ARTIST_DESC;

    fun apply(songs: List<Song>): List<Song> = when (this) {
        NEWEST -> songs.sortedByDescending(Song::addedAt)
        OLDEST -> songs.sortedBy(Song::addedAt)
        TITLE_ASC -> songs.sortedBy { it.title.lowercase() }
        TITLE_DESC -> songs.sortedByDescending { it.title.lowercase() }
        ARTIST_ASC -> songs.sortedBy { it.artist.lowercase() }
        ARTIST_DESC -> songs.sortedByDescending { it.artist.lowercase() }
    }
}

private val android.content.Context.libraryPreferences by preferencesDataStore("library")
private val sortKey = stringPreferencesKey("sort_order")
private val flatKey = booleanPreferencesKey("flat_chords")
private val detailKey = booleanPreferencesKey("detailed_chords")

internal class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val database = LibraryDatabase.get(application)
    val sync = JobSync.get(application)
    val pendingJobs = database.pending().observe()
    private val dao = database.songs()
    private val writes = packageWrites
    val songs = dao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val sort = application.libraryPreferences.data.map { preferences ->
        SongSort.entries.firstOrNull { it.name == preferences[sortKey] } ?: SongSort.NEWEST
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SongSort.NEWEST)
    val chordPreferences = application.libraryPreferences.data.map {
        ChordPreferences(flat = it[flatKey] ?: false, detail = it[detailKey] ?: false)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ChordPreferences())

    suspend fun playerSettings(id: String): PlayerSettings = PlayerSettings.decode(dao.settings(id))

    fun savePlayerSettings(id: String, settings: PlayerSettings) {
        viewModelScope.launch {
            writes.withLock {
                if (dao.contains(id)) dao.saveSettings(SongSettingsRow(id, settings.encode()))
            }
        }
    }

    fun setChordPreferences(flat: Boolean? = null, detail: Boolean? = null) {
        viewModelScope.launch {
            getApplication<Application>().libraryPreferences.edit {
                if (flat != null) it[flatKey] = flat
                if (detail != null) it[detailKey] = detail
            }
        }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        writes.withLock {
            val context = getApplication<Application>()
            val root = File(context.filesDir, "packages")
            root.listFiles()?.filter { it.name.startsWith(".import-") || it.name.startsWith(".removed-") }
                ?.forEach { pending ->
                    val id = pending.name.removePrefix(".removed-")
                    if (pending.name.startsWith(".removed-") && dao.containsVersion(id)) {
                        val destination = packageFolder(id)
                        if (!destination.exists()) Files.move(pending.toPath(), destination.toPath(), ATOMIC_MOVE)
                    } else pending.deleteRecursively()
                }
            val packages = StemPackageLoader.listInstalledPackages(context)
            val ids = packages.mapTo(mutableSetOf()) { it.rootDir.name }
            database.withTransaction {
                val knownVersions = mutableSetOf<String>()
                dao.observe().first().forEach { song ->
                    val versions = dao.versions(song.id)
                    val available = versions.filter { it.id in ids }
                    knownVersions.addAll(available.map(SongVersion::id))
                    (versions - available.toSet()).forEach { dao.deleteVersion(it.id) }
                    if (available.isEmpty()) dao.remove(song.id)
                    else if (available.none(SongVersion::active)) dao.activate(song.id, available.first().id)
                }
                packages.filter { it.rootDir.name !in knownVersions }.forEach {
                    if (it.rootDir.name == it.songId) {
                        dao.add(it.asSong(it.rootDir.lastModified()))
                        dao.addVersion(SongVersion(it.songId, it.songId, true))
                    } else {
                        it.rootDir.deleteRecursively()
                    }
                }
            }
        }
    }

    suspend fun importPackage(uri: Uri, asVersionOf: String? = null, onProgress: (Int) -> Unit = {}) = withContext(Dispatchers.IO) {
        val job = coroutineContext[kotlinx.coroutines.Job]
        writes.withLock {
            val context = getApplication<Application>()
            if (asVersionOf != null) require(dao.contains(asVersionOf)) { "Song no longer exists" }
            requireNotNull(context.contentResolver.openInputStream(uri)).use {
                installPackage(context, database, it, asVersionOf,
                    asVersionOf?.let { UUID.randomUUID().toString() }, { job?.ensureActive() }, onProgress)
            }
        }
    }

    suspend fun open(id: String): InstalledVersion = withContext(Dispatchers.IO) {
        val song = requireNotNull(dao.song(id))
        readVersion(song, dao.versions(id).first { it.active })
    }

    suspend fun versions(id: String): List<InstalledVersion> = withContext(Dispatchers.IO) {
        val song = requireNotNull(dao.song(id))
        dao.versions(id).map { readVersion(song, it) }
    }

    suspend fun rename(id: String, title: String, artist: String) = writes.withLock {
        require(title.isNotBlank()) { "Title is required" }
        dao.rename(id, title.trim(), artist.trim())
    }

    suspend fun activateVersion(id: String, version: String) = writes.withLock {
        require(dao.versions(id).any { it.id == version })
        dao.activate(id, version)
    }

    suspend fun saveEdits(version: String, json: String) = writes.withLock {
        require(dao.containsVersion(version)) { "Song version no longer exists" }
        dao.saveEdits(version, json)
    }

    suspend fun deleteVersion(id: String, version: String) = withContext(Dispatchers.IO) {
        writes.withLock {
            val versions = dao.versions(id)
            val selected = versions.first { it.id == version }
            val remaining = versions.filterNot { it.id == version }
            require(remaining.isNotEmpty()) { "The last version cannot be deleted" }
            removeFolders(listOf(version)) {
                database.withTransaction {
                    dao.deleteVersion(version)
                    if (selected.active) dao.activate(id, remaining.first().id)
                }
            }
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        writes.withLock {
            removeFolders(dao.versions(id).map(SongVersion::id)) { dao.remove(id) }
            File(getApplication<Application>().filesDir, "originals/$id").deleteRecursively()
        }
    }

    private suspend fun removeFolders(ids: List<String>, finish: suspend () -> Unit) {
        val moved = mutableListOf<Pair<File, File>>()
        try {
            for (id in ids) {
                val folder = packageFolder(id)
                if (!folder.exists()) continue
                val removed = File(folder.parentFile, ".removed-$id")
                Files.move(folder.toPath(), removed.toPath(), ATOMIC_MOVE)
                moved.add(folder to removed)
            }
            finish()
        } catch (failure: Exception) {
            moved.forEach { (folder, removed) -> Files.move(removed.toPath(), folder.toPath(), ATOMIC_MOVE) }
            throw failure
        }
        moved.forEach { (_, removed) -> removed.deleteRecursively() }
    }

    private fun packageFolder(versionId: String) = File(getApplication<Application>().filesDir, "packages/$versionId")

    private fun readVersion(song: Song, version: SongVersion): InstalledVersion =
        InstalledVersion(version, StemPackageLoader.parsePackage(packageFolder(version.id))
            .copy(title = song.title, artist = song.artist))

    suspend fun setSort(sort: SongSort) {
        getApplication<Application>().libraryPreferences.edit { it[sortKey] = sort.name }
    }

    private fun StemPackage.asSong(addedAt: Long) = Song(songId, title, artist, album, addedAt)
}


internal val packageWrites = Mutex()

internal suspend fun installPackage(
    context: android.content.Context, database: LibraryDatabase, input: java.io.InputStream,
    asVersionOf: String? = null, folderId: String? = null,
    checkCancelled: () -> Unit = {}, onProgress: (Int) -> Unit = {}, expectedSongId: String? = null,
) : String {
    val dao = database.songs()
    // Recover the folder if Android stopped after publishing it and before Room committed.
    val published = expectedSongId?.let { File(context.filesDir, "packages/${folderId ?: it}") }
    val pkg = if (published?.isDirectory == true && !dao.containsVersion(published.name))
        StemPackageLoader.parsePackage(published)
    else StemPackageLoader.unpackZip(context, input, folderId, checkCancelled = checkCancelled, onProgress = onProgress)
    try {
        require(expectedSongId == null || pkg.songId == expectedSongId) { "Package does not match this job" }
        database.withTransaction {
            val id = asVersionOf ?: pkg.songId
            if (asVersionOf == null) {
                require(!dao.contains(id)) { "This package is already in your library" }
                dao.add(Song(id, pkg.title, pkg.artist, pkg.album, System.currentTimeMillis()))
                dao.saveSettings(SongSettingsRow(id, PlayerSettings(defaultStemVolume = .8f).encode()))
            }
            dao.addVersion(SongVersion(pkg.rootDir.name, id, asVersionOf == null))
        }
    } catch (failure: Exception) {
        pkg.rootDir.deleteRecursively()
        throw failure
    }
    return pkg.songId
}
