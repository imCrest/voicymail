package com.sujal.voicymail.ui

import android.content.*
import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import com.sujal.voicymail.*
import com.sujal.voicymail.service.CallControls
import kotlinx.coroutines.*
import java.io.File
import java.text.DateFormat

internal class Player(private val context: Context) {
    private var media: MediaPlayer? = null
    var playing by mutableStateOf(false)
    var position by mutableIntStateOf(0)
    var duration by mutableIntStateOf(0)

    fun stop() {
        media?.release()
        media = null
        playing = false
        position = 0
        duration = 0
    }

    fun toggle(file: File) {
        try {
            if (media == null) {
                val created = MediaPlayer()
                media = created
                created.setDataSource(file.path)
                created.setOnCompletionListener { stop() }
                created.setOnErrorListener { _, _, _ -> stop(); true }
                created.prepare()
                duration = created.duration
            }
            if (playing) media?.pause() else media?.start()
            playing = !playing
        } catch (e: Exception) {
            stop()
            Toast.makeText(context, "Could not play recording", Toast.LENGTH_SHORT).show()
        }
    }

    fun seek(value: Int) { media?.seekTo(value); position = value }
    fun tick() { position = media?.currentPosition ?: 0 }
}

@Composable
internal fun rememberPlayer(): Player {
    val context = LocalContext.current
    val player = remember { Player(context) }
    val session by CallControls.active.collectAsStateWithLifecycle()
    LaunchedEffect(session) { if (session != null) player.stop() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.stop() }
    DisposableEffect(player) { onDispose { player.stop() } }
    LaunchedEffect(player.playing) {
        while (player.playing) { player.tick(); delay(200) }
    }
    return player
}

@Composable
internal fun Avatar(name: String, modifier: Modifier) {
    Surface(modifier, shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            val initial = name.firstOrNull()?.takeIf { it.isLetter() }
            if (initial == null) Icon(Icons.Default.Person, null)
            else Text(initial.uppercase(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
        }
    }
}

private fun share(context: Context, message: Voicemail, audio: Boolean) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = if (audio) "audio/wav" else "text/plain"
        if (!audio) putExtra(Intent.EXTRA_TEXT, message.transcript)
        if (audio) {
            val uri = FileProvider.getUriForFile(context, "$APP_ID.files", message.audio)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, message.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    context.startActivity(Intent.createChooser(intent, "Share voicemail"))
}

@Composable
fun Inbox(app: VoicemailApp) {
    val context = LocalContext.current
    val messages by app.repository.messages.collectAsStateWithLifecycle()
    val active by CallControls.active.collectAsStateWithLifecycle()
    val player = rememberPlayer()
    var selected by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Voicemail?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        app.scope.launch { app.repository.refresh() }
    }
    if (messages.isEmpty()) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.Voicemail, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
            Text("No messages yet", style = MaterialTheme.typography.titleLarge)
            Text("Recordings and transcripts will appear here.", style = MaterialTheme.typography.bodyMedium)
        }
    } else LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(messages, key = { it.id }) { message ->
            val expanded = selected == message.id
            Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().clickable(
                    onClickLabel = if (expanded) "Collapse voicemail" else "Expand voicemail"
                ) {
                    player.stop()
                    selected = if (expanded) null else message.id
                }.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(message.name, Modifier.size(48.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(message.name, style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (message.number.isNotBlank() && message.number != message.name) {
                            Text(message.number, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(message.created),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val seconds = message.durationSeconds
                        Text("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (expanded) Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(message.transcript.ifBlank { "No speech recognized" }, Modifier.padding(vertical = 10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ player.toggle(message.audio) }, enabled = active == null) {
                            if (player.playing) Icon(Icons.Default.Pause, "Pause") else Icon(Icons.Default.PlayArrow, "Play")
                        }
                        Slider(player.position.toFloat(), { player.seek(it.toInt()) }, Modifier.weight(1f),
                            enabled = player.duration > 0, valueRange = 0f..player.duration.coerceAtLeast(1).toFloat())
                        Text("${player.position / 1000} s", style = MaterialTheme.typography.labelMedium)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ share(context, message, true) }) { Text("Share audio") }
                        TextButton({ share(context, message, false) }, enabled = message.transcript.isNotBlank()) {
                            Text("Share text")
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton({ deleting = message }) {
                            Icon(Icons.Default.DeleteOutline, "Delete", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
    deleting?.let { message ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete voicemail?") },
            text = { Text("The audio and transcript from ${message.name} will be removed.") },
            confirmButton = {
                TextButton({
                    player.stop()
                    app.scope.launch {
                        runCatching { app.repository.delete(message) }.onFailure {
                            withContext(Dispatchers.Main) { Toast.makeText(app, "Delete failed", Toast.LENGTH_SHORT).show() }
                        }
                    }
                    deleting = null
                }) { Text("Delete") }
            }, dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
}
