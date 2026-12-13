package com.splislices.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.delay
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.splislices.app.R
import com.splislices.app.audio.AudioPlayerManager
import com.splislices.app.library.InstalledVersion
import com.splislices.app.library.LibraryViewModel
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val unknown = "—"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongFileInfo(id: String, library: LibraryViewModel, player: AudioPlayerManager, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var versions by remember(id) { mutableStateOf<List<InstalledVersion>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var copiedAt by remember { mutableLongStateOf(0L) }
    var updating by remember(id) { mutableStateOf(false) }
    var loading by remember(id) { mutableStateOf(true) }
    val busy = loading || updating
    var renaming by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<InstalledVersion?>(null) }
    val active = versions.firstOrNull { it.row.active }
    val pkg = active?.pkg
    val original = remember(id) {
        File(context.filesDir, "originals/$id").listFiles()?.singleOrNull { it.isFile }
    }
    val specs by produceState<AudioSpecs?>(null, original) {
        value = original?.let { withContext(Dispatchers.IO) { readSpecs(it) } }
    }
    val stemSpecs by produceState<InstalledStemSpecs?>(null, pkg?.rootDir) {
        value = pkg?.let { version ->
            withContext(Dispatchers.IO) {
                val files = version.stems.mapNotNull { it.localOpusFile }
                val channels = files.mapNotNull { file ->
                    runCatching { readAudioTrack(file) { format -> format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } }.getOrNull()
                }.distinct()
                InstalledStemSpecs(files.sumOf(File::length), channels.joinToString(" / ") { channelLabel(it) })
            }
        }
    }
    val showingCopy = copiedAt != 0L
    LaunchedEffect(copiedAt) {
        if (showingCopy) {
            delay(2000)
            copiedAt = 0L
        }
    }
    fun update(operation: suspend () -> Unit) {
        if (busy) return
        updating = true
        scope.launch {
            try {
                operation()
                versions = library.versions(id)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                error = failure.localizedMessage ?: "Could not update this song"
            } finally {
                updating = false
            }
        }
    }

    LaunchedEffect(id) {
        try {
            versions = library.versions(id)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Could not load file info" }
        finally { loading = false }
    }
    BackHandler { if (!updating) onClose() }
    val importVersion = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) update { library.importPackage(uri, asVersionOf = id) }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayerIconButton(R.drawable.player_close, "Close File Info") { if (!updating) onClose() }
            Text(stringResource(R.string.player_ui_file_info), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (pkg != null) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(80.dp).clip(RoundedCornerShape(8.dp)).background(panel), contentAlignment = Alignment.Center) {
                    val cover = specs?.cover
                    if (cover != null) Image(cover.asImageBitmap(), null, Modifier.fillMaxSize())
                    else PlayerIcon(R.drawable.fig_note, null)
                }
                Column(Modifier.weight(1f).padding(start = 12.dp).clickable(enabled = !busy) {
                    title = pkg.title
                    artist = pkg.artist
                    renaming = true
                }) {
                    Text(pkg.title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(pkg.artist.ifBlank { unknown }, color = secondary, fontSize = 15.sp)
                    if (pkg.album.isNotBlank()) Text(pkg.album, color = muted)
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = Arrangement.SpaceAround) {
                InfoField(stringResource(R.string.player_ui_key), pkg.key ?: unknown, centered = true)
                InfoField(stringResource(R.string.player_ui_tempo), pkg.bpm?.let { "${Math.round(it)} BPM" } ?: unknown, centered = true)
                InfoField(stringResource(R.string.player_ui_meter), "4/4", centered = true)
            }
            InfoHeading(stringResource(R.string.player_ui_audio_specifications))
            Text(if (original == null) "Installed package • stems" else "Original audio",
                color = secondary, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    InfoField(stringResource(R.string.player_ui_duration), specs?.duration ?: time(pkg.durationSec))
                    InfoField(stringResource(R.string.player_ui_codec_container), specs?.codec ?: if (original == null) "Ogg • Opus" else unknown)
                    InfoField(stringResource(R.string.player_ui_sample_rate), specs?.sampleRate ?: if (original == null) "${pkg.sampleRate / 1000.0} kHz (pipeline)" else unknown)
                }
                Column(Modifier.weight(1f)) {
                    val bytes = original?.length() ?: stemSpecs?.bytes
                    InfoField(if (original == null) "Total stem file size" else stringResource(R.string.player_ui_file_size),
                        bytes?.let { android.text.format.Formatter.formatFileSize(context, it) } ?: unknown)
                    if (original == null) {
                        InfoField("Target bitrate per stem", pkg.opusBitrateKbps.takeIf { it > 0 }?.let { "$it kbps" } ?: unknown)
                        InfoField("Stem channels", stemSpecs?.channels?.ifBlank { unknown } ?: unknown)
                    } else {
                        InfoField(stringResource(R.string.player_ui_bitrate_channels), specs?.bitrateChannels ?: unknown)
                    }
                }
            }
            InfoHeading(stringResource(R.string.player_ui_demix_isolation))
            InfoRow(stringResource(R.string.player_ui_processing_model), pkg.modelName)
            InfoRow(stringResource(R.string.player_ui_engine_timestamp), displayDate(pkg.processedAt))
            InfoHeading(stringResource(R.string.player_ui_versions))
            versions.forEach { version ->
                val highlight by animateColorAsState(if (version.row.active) Color.White.copy(alpha = .07f) else Color.Transparent,
                    animationSpec = tween(200), label = "active version")
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(10.dp))
                    .background(highlight).clickable(enabled = !busy && !version.row.active) {
                    update { library.activateVersion(id, version.row.id) }
                }.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        val quality = if (version.pkg.modelId == "bs_roformer_sw") "High Quality" else "Medium Quality"
                        Text("${version.pkg.stems.size}-Stem • $quality", fontWeight = FontWeight.Medium)
                        Text(displayDate(version.pkg.processedAt), color = muted, fontSize = 12.sp)
                    }
                    VersionCheckmark(version.row.active)
                    if (versions.size > 1) Box {
                        PlayerIconButton(R.drawable.fig_more, "Version actions") { if (!busy) menu = version.row.id }
                        DropdownMenu(menu == version.row.id, onDismissRequest = { menu = null },
                            shape = RoundedCornerShape(12.dp), containerColor = Color(0xff36363a)) {
                            Text(stringResource(R.string.player_ui_delete_version),
                                Modifier.heightIn(min = 40.dp).clickable { menu = null; deleting = version }
                                    .padding(horizontal = 16.dp, vertical = 10.dp))
                        }
                    }
                }
            }
            FilledTonalButton(onClick = { importVersion.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                enabled = !busy, modifier = Modifier.padding(top = 6.dp), shape = CircleShape,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color(0xff303034))) {
                Text("+ " + stringResource(R.string.player_ui_import_version))
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.player_ui_device_storage_path), Modifier.weight(1f), color = secondary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                IconButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Package path", pkg.rootDir.absolutePath))
                    copiedAt = android.os.SystemClock.elapsedRealtime()
                }) {
                    Canvas(Modifier.size(20.dp).semantics { contentDescription = "Copy storage path" }) {
                        val stroke = Stroke(1.6.dp.toPx())
                        drawRoundRect(Color.White, Offset(size.width * .05f, size.height * .05f),
                            Size(size.width * .62f, size.height * .62f), style = stroke)
                        drawRoundRect(canvas, Offset(size.width * .34f, size.height * .34f),
                            Size(size.width * .6f, size.height * .6f))
                        drawRoundRect(Color.White, Offset(size.width * .34f, size.height * .34f),
                            Size(size.width * .6f, size.height * .6f), style = stroke)
                    }
                }
            }
            Text(pkg.rootDir.absolutePath, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xff303034)).padding(10.dp),
                color = secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            AnimatedVisibility(showingCopy) {
                Text("Copied to clipboard", Modifier.padding(top = 6.dp), color = secondary, fontSize = 12.sp)
            }
            Spacer(Modifier.height(20.dp))
            OutlinedButton(enabled = original != null, onClick = {
                if (original != null) {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", original)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "audio/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(context.contentResolver, original.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, null))
                }
            }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(stringResource(R.string.player_ui_share_audio)) }
            Spacer(Modifier.height(8.dp))
            Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(stringResource(R.string.player_ui_re_process)) }
            Spacer(Modifier.height(20.dp))
        }
    }
    if (renaming) ModalBottomSheet(onDismissRequest = { renaming = false }, containerColor = panel) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.player_ui_rename_song), fontWeight = FontWeight.Bold, fontSize = 18.sp)
            OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.player_ui_title)) }, singleLine = true)
            OutlinedTextField(artist, { artist = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.player_ui_artist)) }, singleLine = true)
            Button(onClick = {
                renaming = false
                update { library.rename(id, title, artist) }
            }, enabled = title.isNotBlank()) { Text(stringResource(R.string.player_ui_save)) }
        }
    }
    deleting?.let { version ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.player_ui_delete_version)) },
            text = { Text(stringResource(R.string.player_ui_this_removes_the_package_and_edits_for_this_version_from_this_phone)) },
            confirmButton = { TextButton(onClick = {
                deleting = null
                update {
                    if (player.currentPackage.value?.rootDir == version.pkg.rootDir) player.unload()
                    library.deleteVersion(id, version.row.id)
                }
            }) { Text(stringResource(R.string.player_ui_delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.player_ui_cancel)) } })
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, title = { Text(stringResource(R.string.player_ui_file_info)) }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text(stringResource(R.string.player_ui_ok)) } })
    }
}

@Composable
private fun VersionCheckmark(active: Boolean) {
    Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
        AnimatedVisibility(active, enter = fadeIn(), exit = fadeOut()) {
            Text("✓", color = Color.White, fontSize = 23.sp)
        }
    }
}

@Composable
private fun InfoHeading(label: String) {
    Text(label, Modifier.padding(top = 26.dp, bottom = 10.dp), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
}

@Composable
private fun InfoField(label: String, value: String, centered: Boolean = false) {
    Column(Modifier.padding(bottom = 9.dp), horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
        Text(label, color = muted, fontSize = 12.sp)
        Text(value, fontSize = if (centered) 18.sp else 14.sp, fontWeight = if (centered) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), color = muted)
        Text(value, color = secondary)
    }
}

private fun displayDate(value: String?): String = value?.let {
    runCatching {
        OffsetDateTime.parse(it).atZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MMM d, yyyy • HH:mm", Locale.ENGLISH))
    }.getOrDefault(it)
} ?: unknown

private data class AudioSpecs(
    val duration: String?, val codec: String?, val sampleRate: String?, val bitrateChannels: String?,
    val cover: android.graphics.Bitmap?
)

private data class InstalledStemSpecs(val bytes: Long, val channels: String)

private fun channelLabel(channels: Int) = when (channels) {
    1 -> "Mono"
    2 -> "Stereo"
    else -> "$channels channels"
}

private fun <T> readAudioTrack(file: File, read: (MediaFormat) -> T): T? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        return (0 until extractor.trackCount).asSequence().map(extractor::getTrackFormat)
            .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?.let(read)
    } finally { extractor.release() }
}

private fun readSpecs(file: File): AudioSpecs? = runCatching {
    val format = runCatching { readAudioTrack(file) { it } }.getOrNull()
    MediaMetadataRetriever().use { metadata ->
        metadata.setDataSource(file.absolutePath)
        fun value(key: Int) = metadata.extractMetadata(key)?.toLongOrNull()
        fun field(key: String) = format?.takeIf { it.containsKey(key) }?.getInteger(key)
        val mime = format?.getString(MediaFormat.KEY_MIME)?.substringAfter('/')
        val codec = listOfNotNull(file.extension.uppercase(Locale.ROOT).takeIf(String::isNotBlank), mime)
            .distinctBy(String::lowercase).joinToString(" • ").ifBlank { null }
        val bitrate = value(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.let { "${it / 1000} kbps" }
        val channels = field(MediaFormat.KEY_CHANNEL_COUNT)?.let(::channelLabel)
        val bytes = metadata.embeddedPicture
        AudioSpecs(
            value(MediaMetadataRetriever.METADATA_KEY_DURATION)?.let { time(it / 1000.0) }, codec,
            field(MediaFormat.KEY_SAMPLE_RATE)?.let { "${it / 1000.0} kHz" },
            listOfNotNull(bitrate, channels).joinToString(" • ").ifBlank { null },
            bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
        )
    }
}.getOrNull()
