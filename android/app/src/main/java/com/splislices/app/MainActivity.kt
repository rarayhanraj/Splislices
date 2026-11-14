package com.splislices.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.ViewModelProvider
import com.splislices.app.audio.AudioPlayerManager
import com.splislices.app.library.LibraryViewModel
import com.splislices.app.ui.LibraryApp
import kotlinx.coroutines.delay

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
        setContent {
            var showBrand by remember { mutableStateOf(savedInstanceState == null) }
            LaunchedEffect(Unit) {
                if (showBrand) {
                    delay(450)
                    showBrand = false
                }
            }
            Box {
                LibraryApp(library, playerManager)
                AnimatedVisibility(showBrand, exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                    Image(painterResource(R.drawable.launch_art), "SpliSliceS",
                        Modifier.fillMaxSize().background(Color(0xff101014)), contentScale = ContentScale.Fit)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::playerManager.isInitialized) {
            playerManager.release()
        }
    }
}
