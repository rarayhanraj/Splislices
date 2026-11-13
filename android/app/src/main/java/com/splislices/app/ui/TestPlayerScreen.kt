package com.splislices.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.splislices.app.audio.AudioPlayerManager
import com.splislices.app.package_loader.StemPackage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestPlayerScreen(
    playerManager: AudioPlayerManager,
    installedPackages: List<StemPackage>,
    onPickZipRequested: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentPkg by playerManager.currentPackage.collectAsState()
    val isPlaying by playerManager.isPlaying.collectAsState()
    val positionSec by playerManager.currentPositionSec.collectAsState()
    val totalDurationSec by playerManager.totalDurationSec.collectAsState()
    val stems by playerManager.stems.collectAsState()
    val masterVol by playerManager.masterVolume.collectAsState()
    val currentBpm by playerManager.currentBpm.collectAsState()
    val tempoPercent by playerManager.tempoPercent.collectAsState()
    val transpose by playerManager.transpose.collectAsState()
    val loopEnabled by playerManager.loopEnabled.collectAsState()
    val loopStartSec by playerManager.loopStartSec.collectAsState()
    val loopEndSec by playerManager.loopEndSec.collectAsState()
    val diagnostics by playerManager.diagnostics.collectAsState()
    val isDecoding by playerManager.isDecoding.collectAsState()

    var dropdownExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFFFBFBFB))
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        // 1. Temporary Banner (Mockup reference)
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF4D3)),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "TEMPORARY — layout reference for the Tahap 3 audio-engine test screen. Not the final UI.",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF6B581E),
                modifier = Modifier.padding(12.dp)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 2. Package Selector & Open Zip Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.weight(1f)) {
                OutlinedCard(
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { dropdownExpanded = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val titleText = currentPkg?.let {
                            "${it.title} — ${it.artist} · ${it.stems.size} stems · ${it.modelId}"
                        } ?: "Select or Pick a .stempack.zip"

                        Text(
                            text = titleText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF1F1F1F),
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                        Text(text = " ▼", fontSize = 11.sp, color = Color.Gray)
                    }
                }

                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false }
                ) {
                    if (installedPackages.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("No installed packages yet") },
                            onClick = { dropdownExpanded = false }
                        )
                    } else {
                        installedPackages.forEach { pkg ->
                            DropdownMenuItem(
                                text = {
                                    Text("${pkg.title} (${pkg.stems.size} stems · ${pkg.modelId})")
                                },
                                onClick = {
                                    playerManager.loadPackage(pkg)
                                    dropdownExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Button to open system file picker
            FilledTonalButton(
                onClick = onPickZipRequested,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = "Open Zip", modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Pick Zip", fontSize = 12.sp)
            }
        }

        if (isDecoding) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFE8F0FE), RoundedCornerShape(6.dp))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Decoding Opus stems via MediaCodec...", fontSize = 12.sp, color = Color(0xFF1967D2))
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 3. Progress bar & Time (Seek drag lifecycle with fade and single drop commit)
        var isDraggingSlider by remember { mutableStateOf(false) }
        var dragPosSec by remember { mutableDoubleStateOf(0.0) }

        val displayPositionSec = if (isDraggingSlider) dragPosSec else positionSec
        val sliderValue = if (totalDurationSec > 0) {
            (displayPositionSec / totalDurationSec).toFloat().coerceIn(0f, 1f)
        } else 0f

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatTime(displayPositionSec),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.Black
            )
            Slider(
                value = sliderValue,
                onValueChange = { frac ->
                    if (!isDraggingSlider) {
                        isDraggingSlider = true
                        playerManager.onSeekStarted()
                    }
                    dragPosSec = frac.toDouble() * totalDurationSec
                },
                onValueChangeFinished = {
                    isDraggingSlider = false
                    playerManager.seekToSeconds(dragPosSec)
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF1A73E8),
                    activeTrackColor = Color(0xFF1A73E8),
                    inactiveTrackColor = Color(0xFFE0E0E0)
                )
            )
            Text(
                text = formatTime(totalDurationSec),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.Black
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 4. Loop Row: [Set A] [Set B] [Loop] A 0:58 · B 1:20
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { playerManager.setPointA() },
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Set A", fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.width(6.dp))
            OutlinedButton(
                onClick = { playerManager.setPointB() },
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Set B", fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.width(6.dp))
            Button(
                onClick = { playerManager.toggleLoop() },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (loopEnabled) Color(0xFF1A73E8) else Color(0xFFF1F3F4),
                    contentColor = if (loopEnabled) Color.White else Color.Black
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Loop", fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(12.dp))
            val aText = loopStartSec?.let { formatTime(it) } ?: "--:--"
            val bText = loopEndSec?.let { formatTime(it) } ?: "--:--"
            Text(
                text = "A $aText · B $bText",
                fontSize = 12.sp,
                color = Color.DarkGray
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 5. Playback Controls: [-10] [Play/Pause] [+10]
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { playerManager.skipSeconds(-10.0) },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(width = 64.dp, height = 48.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("−10", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }

            Spacer(modifier = Modifier.width(16.dp))

            Button(
                onClick = { playerManager.togglePlayPause() },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF202124)),
                modifier = Modifier.size(width = 72.dp, height = 48.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                if (isPlaying) {
                    Icon(Icons.Default.Pause, contentDescription = "Pause", tint = Color.White)
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = Color.White)
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            OutlinedButton(
                onClick = { playerManager.skipSeconds(10.0) },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(width = 64.dp, height = 48.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("+10", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 6. Tempo (BPM) Row: [-] [ 120 ] [+] [ ↺ ]
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.width(110.dp)) {
                Text("Tempo (BPM)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.Black)
                Text("$tempoPercent% of original", fontSize = 11.sp, color = Color.Gray)
            }

            OutlinedButton(
                onClick = { playerManager.stepBpm(-1) },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(44.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("−", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 44.dp)
                    .border(1.dp, Color(0xFFCCCCCC), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text("$currentBpm", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(8.dp))

            OutlinedButton(
                onClick = { playerManager.stepBpm(1) },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(44.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("+", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(8.dp))

            OutlinedButton(
                onClick = { playerManager.resetTempo() },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(44.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Reset Tempo", modifier = Modifier.size(18.dp))
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 7. Transpose Row: [-] [ 0 ] [+] [ ↺ ]
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Transpose", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.Black, modifier = Modifier.width(110.dp))

            OutlinedButton(
                onClick = { playerManager.stepTranspose(-1) },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(44.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("−", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 44.dp)
                    .border(1.dp, Color(0xFFCCCCCC), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                val sign = if (transpose > 0) "+$transpose" else "$transpose"
                Text(sign, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(8.dp))

            OutlinedButton(
                onClick = { playerManager.stepTranspose(1) },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(44.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("+", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.width(8.dp))

            OutlinedButton(
                onClick = { playerManager.resetTranspose() },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(44.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Reset Transpose", modifier = Modifier.size(18.dp))
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 8. Master Volume Slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Master", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.Black, modifier = Modifier.width(70.dp))
            Slider(
                value = masterVol,
                onValueChange = { playerManager.setMasterVolume(it) },
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF1A73E8),
                    activeTrackColor = Color(0xFF1A73E8),
                    inactiveTrackColor = Color(0xFFE0E0E0)
                )
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("${Math.round(masterVol * 100)}%", fontSize = 12.sp, color = Color.DarkGray, modifier = Modifier.width(40.dp))
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 9. Stems List
        Text("Stems", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.Black)
        Spacer(modifier = Modifier.height(8.dp))

        stems.forEachIndexed { index, stem ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stem.label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.Black,
                    modifier = Modifier.width(65.dp)
                )

                Button(
                    onClick = { playerManager.toggleStemMute(index) },
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (stem.isMuted) Color(0xFFD93025) else Color(0xFFF1F3F4),
                        contentColor = if (stem.isMuted) Color.White else Color.Black
                    ),
                    modifier = Modifier.size(width = 44.dp, height = 38.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("M", fontWeight = FontWeight.Bold)
                }

                Spacer(modifier = Modifier.width(8.dp))

                Slider(
                    value = if (stem.isMuted) 0f else stem.volume,
                    onValueChange = { playerManager.setStemVolume(index, it) },
                    enabled = !stem.isMuted,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF1A73E8),
                        activeTrackColor = Color(0xFF1A73E8),
                        inactiveTrackColor = Color(0xFFE0E0E0)
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        HorizontalDivider(color = Color(0xFFE0E0E0))
        Spacer(modifier = Modifier.height(12.dp))

        // 10. Diagnostics Row & Copy Log Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val latStr = diagnostics.latencyMs?.let { String.format("%.0f ms", it) } ?: "n/a"
                val sliderStr = diagnostics.sliderResponseMs?.let { String.format("%.0f ms", it) } ?: "n/a"
                Text(
                    text = "Decode at import: ${diagnostics.decodeAtImportMs} ms | Loaded from: ${diagnostics.loadedFrom} | Load time: ${diagnostics.loadTimeMs} ms\nCache: ${diagnostics.activeCacheMb} MB (active) / ${diagnostics.totalCacheMb} MB (total)\nPSS ${diagnostics.totalPssMb}MB · VmRSS ${diagnostics.vmRssMb}MB · XRuns ${diagnostics.xrunsSincePlay} (${String.format("%.1f", diagnostics.xrunsPerSec)}/s) · Latency $latStr · Slider $sliderStr · Prod Avg ${String.format("%.0f", diagnostics.avgProducerTimeUs)}µs · RingBuf ${diagnostics.minRingBufferFrames}fr",
                    fontSize = 11.sp,
                    color = Color(0xFF5F6368),
                    lineHeight = 15.sp
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            val context = androidx.compose.ui.platform.LocalContext.current
            Button(
                onClick = {
                    val pkgName = currentPkg?.let { "${it.title} (${it.stems.size} stems · ${it.modelId})" } ?: "No Package"
                    val logText = diagnostics.toFormattedLog(pkgName)
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = ClipData.newPlainText("Splislices Diagnostics", logText)
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(context, "Diagnostics log copied to clipboard!", Toast.LENGTH_SHORT).show()
                },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A73E8)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Copy Log",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

private fun formatTime(seconds: Double): String {
    val totalSec = Math.max(0, seconds.toInt())
    val m = totalSec / 60
    val s = totalSec % 60
    return String.format("%d:%02d", m, s)
}
