package com.splislices.app

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.splislices.app.audio.AudioPlayerManager
import com.splislices.app.package_loader.StemPackage
import com.splislices.app.package_loader.StemPackageLoader
import com.splislices.app.ui.TestPlayerScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var installedPackages by remember { mutableStateOf<List<StemPackage>>(emptyList()) }
                    val scope = rememberCoroutineScope()

                    // Refresh package list helper
                    fun refreshPackages() {
                        installedPackages = StemPackageLoader.listInstalledPackages(applicationContext)
                    }

                    LaunchedEffect(Unit) {
                        refreshPackages()
                        if (installedPackages.isNotEmpty() && playerManager.currentPackage.value == null) {
                            playerManager.loadPackage(installedPackages.first())
                        }
                    }

                    // System SAF Document Picker launcher for .stempack.zip
                    val filePickerLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.OpenDocument()
                    ) { uri ->
                        if (uri != null) {
                            scope.launch(Dispatchers.IO) {
                                try {
                                    val inputStream = contentResolver.openInputStream(uri)
                                    if (inputStream != null) {
                                        val pkg = StemPackageLoader.unpackZip(applicationContext, inputStream)
                                        withContext(Dispatchers.Main) {
                                            refreshPackages()
                                            playerManager.loadPackage(pkg) {
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    "Loaded: ${pkg.title} (${pkg.stems.size} stems)",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    }
                                } catch (e: Exception) {
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(
                                            this@MainActivity,
                                            "Failed to load package: ${e.message}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        }
                    }

                    TestPlayerScreen(
                        playerManager = playerManager,
                        installedPackages = installedPackages,
                        onPickZipRequested = {
                            filePickerLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        }
                    )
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
