package com.splislices.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.splislices.app.audio.AudioPlayerManager
import com.splislices.app.library.LibraryViewModel
import com.splislices.app.ui.LibraryApp

class MainActivity : ComponentActivity() {
    private lateinit var playerManager: AudioPlayerManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Global crash handler to dump crash stack trace for diagnosis without adb
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val crashDumpFile = java.io.File(filesDir, "crash_dump.txt")
                val dump = buildString {
                    appendLine("Time: ${System.currentTimeMillis()}")
                    appendLine("Thread: ${thread.name} (id=${thread.id})")
                    appendLine("Exception: ${throwable::class.java.name}: ${throwable.message}")
                    appendLine("Stacktrace:")
                    appendLine(android.util.Log.getStackTraceString(throwable))
                }
                crashDumpFile.writeText(dump)
            } catch (_: Exception) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }

        playerManager = AudioPlayerManager(applicationContext)

        enableEdgeToEdge()
        val library = ViewModelProvider(this)[LibraryViewModel::class.java]
        setContent { LibraryApp(library, playerManager) }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::playerManager.isInitialized) {
            playerManager.release()
        }
    }
}
