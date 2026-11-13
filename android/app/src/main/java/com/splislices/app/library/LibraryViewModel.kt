package com.splislices.app.library

import android.app.Application
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.*
import com.splislices.app.package_loader.StemPackage
import com.splislices.app.package_loader.StemPackageLoader
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Entity(tableName = "songs")
data class Song(@PrimaryKey val id: String, val title: String, val artist: String, val album: String, val addedAt: Long)

@Dao
interface SongDao {
    @Query("SELECT * FROM songs")
    fun observe(): Flow<List<Song>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(song: Song)

    @Query("DELETE FROM songs WHERE id = :id")
    suspend fun remove(id: String)
}

@Database(entities = [Song::class], version = 1, exportSchema = false)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun songs(): SongDao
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

internal class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val database = Room.databaseBuilder(application, LibraryDatabase::class.java, "library.db").build()
    private val dao = database.songs()
    private val writes = Mutex()
    val songs = dao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val sort = application.libraryPreferences.data.map { preferences ->
        SongSort.entries.firstOrNull { it.name == preferences[sortKey] } ?: SongSort.NEWEST
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SongSort.NEWEST)

    suspend fun refresh() = withContext(Dispatchers.IO) {
        writes.withLock {
            val context = getApplication<Application>()
            val root = File(context.filesDir, "packages")
            root.listFiles()?.filter { it.name.startsWith(".import-") || it.name.startsWith(".removed-") }
                ?.forEach { it.deleteRecursively() }
            val packages = StemPackageLoader.listInstalledPackages(context)
            val ids = packages.mapTo(mutableSetOf()) { it.songId }
            database.withTransaction {
                dao.observe().first().filterNot { it.id in ids }.forEach { dao.remove(it.id) }
                packages.forEach { dao.add(it.asSong(it.rootDir.lastModified())) }
            }
        }
    }

    suspend fun importPackage(uri: Uri) = withContext(Dispatchers.IO) {
        writes.withLock {
            val context = getApplication<Application>()
            val pkg = requireNotNull(context.contentResolver.openInputStream(uri)).use {
                StemPackageLoader.unpackZip(context, it)
            }
            try {
                dao.add(pkg.asSong(System.currentTimeMillis()))
            } catch (failure: Exception) {
                pkg.rootDir.deleteRecursively()
                throw failure
            }
        }
    }

    suspend fun open(id: String): StemPackage = withContext(Dispatchers.IO) {
        writes.withLock {
            StemPackageLoader.parsePackage(File(getApplication<Application>().filesDir, "packages/$id"))
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        writes.withLock {
            val folder = File(getApplication<Application>().filesDir, "packages/$id")
            val removed = File(folder.parentFile, ".removed-$id")
            if (folder.exists()) Files.move(folder.toPath(), removed.toPath(), ATOMIC_MOVE)
            try {
                dao.remove(id)
            } catch (failure: Exception) {
                if (removed.exists()) Files.move(removed.toPath(), folder.toPath(), ATOMIC_MOVE)
                throw failure
            }
            removed.deleteRecursively()
        }
    }

    suspend fun setSort(sort: SongSort) {
        getApplication<Application>().libraryPreferences.edit { it[sortKey] = sort.name }
    }

    private fun StemPackage.asSong(addedAt: Long) = Song(songId, title, artist, album, addedAt)
}
