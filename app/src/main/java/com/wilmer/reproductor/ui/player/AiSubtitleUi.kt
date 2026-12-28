package com.wilmer.reproductor.ui.player

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.media3.common.Player
import com.wilmer.reproductor.ai.AiStatus
import com.wilmer.reproductor.ai.AiSubtitles
import com.wilmer.reproductor.ai.Cue
import com.wilmer.reproductor.ai.SOURCE_LANGUAGES
import com.wilmer.reproductor.ai.TARGET_LANGUAGES
import com.wilmer.reproductor.ai.WhisperModel
import com.wilmer.reproductor.ai.at
import kotlinx.coroutines.delay

/** Texto de los subtítulos de IA encima del video, sincronizado con el reproductor. */
@Composable
fun AiSubtitleOverlay(player: Player, currentId: String?, scale: Float, controlsVisible: Boolean, modifier: Modifier = Modifier) {
    val state by AiSubtitles.state.collectAsState()
    var cue by remember { mutableStateOf<Cue?>(null) }
    val active = state.visible && state.videoId == currentId && state.cues.isNotEmpty()
    LaunchedEffect(active, state.cues) {
        if (!active) {
            cue = null
            return@LaunchedEffect
        }
        while (true) {
            cue = state.cues.at(player.currentPosition)
            delay(80)
        }
    }
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = if (controlsVisible) 150.dp else 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val status = state.status
            if (state.videoId == currentId && status is AiStatus.Working && state.visible) {
                Text(
                    "IA · ${(status.fraction * 100).toInt()} %",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            cue?.let {
                Text(
                    it.text,
                    textAlign = TextAlign.Center,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = (18 * scale).sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = (23 * scale).sp,
                        shadow = Shadow(Color.Black, Offset(2f, 2f), 6f),
                    ),
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** Ventana para elegir modelo e idiomas y lanzar la generación. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AiSubtitleDialog(
    player: Player,
    currentId: String?,
    currentUri: Uri?,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val state by AiSubtitles.state.collectAsState()
    var options by remember { mutableStateOf(AiSubtitles.options(context)) }
    var usedMb by remember { mutableStateOf(WhisperModel.usedBytes(context) / 1_000_000) }
    val mine = state.videoId == currentId
    val status = if (mine) state.status else AiStatus.Idle
    val running = mine && AiSubtitles.isRunning

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Subtítulos con IA") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "La IA escucha el video y lo traduce aquí mismo, en tu teléfono. La primera vez baja los " +
                        "modelos (necesita internet); después funciona sin conexión. Empieza desde donde va el video.",
                    style = MaterialTheme.typography.bodySmall,
                )
                StatusBlock(status, mine && state.cues.isNotEmpty(), state.cues.size)

                Text("Modelo", style = MaterialTheme.typography.titleSmall)
                WhisperModel.entries.forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !running) { options = options.copy(model = m) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = options.model == m, onClick = { options = options.copy(model = m) }, enabled = !running)
                        Column {
                            val tail = if (m.isDownloaded(context)) "listo" else "≈${m.approxMb} MB"
                            Text("${m.label} · $tail")
                            Text(m.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                Text("Idioma del video", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(SOURCE_LANGUAGES) { l ->
                        FilterChip(
                            selected = options.source == l.code,
                            onClick = { options = options.copy(source = l.code) },
                            label = { Text(l.label) },
                            enabled = !running,
                        )
                    }
                }
                Text("Traducir a", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(TARGET_LANGUAGES) { l ->
                        FilterChip(
                            selected = options.target == l.code,
                            onClick = { options = options.copy(target = l.code) },
                            label = { Text(l.label) },
                            enabled = !running,
                        )
                    }
                }

                if (mine && state.cues.isNotEmpty()) {
                    TextButton(onClick = { AiSubtitles.setVisible(!state.visible) }) {
                        Text(if (state.visible) "Ocultar subtítulos de IA" else "Mostrar subtítulos de IA")
                    }
                    if (!running && currentId != null) {
                        TextButton(onClick = { shareSrt(context, currentId, options.target, onMessage) }) {
                            Text("Compartir como archivo .srt")
                        }
                        TextButton(onClick = { AiSubtitles.deleteCache(context, currentId, options.target) }) {
                            Text("Borrar estos subtítulos")
                        }
                    }
                }
                if (usedMb > 0 && !running) {
                    TextButton(onClick = {
                        WhisperModel.deleteAll(context)
                        usedMb = 0
                        onMessage("Modelos de IA borrados")
                    }) { Text("Borrar modelos descargados ($usedMb MB)") }
                }
            }
        },
        confirmButton = {
            if (running) {
                TextButton(onClick = { AiSubtitles.cancel() }) { Text("Detener") }
            } else {
                TextButton(
                    enabled = currentId != null && currentUri != null,
                    onClick = {
                        if (currentId == null || currentUri == null) return@TextButton
                        if (currentUri.scheme?.startsWith("http") == true || currentUri.scheme == "rtsp") {
                            onMessage("Por ahora solo funciona con videos guardados en el teléfono")
                            return@TextButton
                        }
                        AiSubtitles.start(context, currentId, currentUri, player.currentPosition, player.duration.coerceAtLeast(0), options)
                        onMessage(if (options.model.isDownloaded(context)) "Generando subtítulos…" else "Bajando el modelo de IA…")
                        onDismiss()
                    },
                ) { Text(if (mine && state.cues.isNotEmpty()) "Generar de nuevo" else "Generar") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
    )
}

@Composable
private fun StatusBlock(status: AiStatus, hasCues: Boolean, count: Int) {
    val (text, fraction) = when (status) {
        AiStatus.Idle -> (if (hasCues) "Hay $count subtítulos guardados de antes." else null) to null
        is AiStatus.Downloading -> "Bajando ${status.what}… ${(status.fraction * 100).toInt()} %" to status.fraction
        is AiStatus.Preparing -> status.what to -1f
        is AiStatus.Working -> {
            val lang = status.language?.let { code ->
                SOURCE_LANGUAGES.firstOrNull { it.code == code }?.label ?: code
            }
            ("Escuchando y traduciendo… ${(status.fraction * 100).toInt()} %" + (lang?.let { " · idioma: $it" } ?: "")) to status.fraction
        }
        AiStatus.Done -> "Listo: $count subtítulos." to null
        is AiStatus.Failed -> status.message to null
    }
    if (text == null) return
    Column(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        when {
            fraction == null -> Unit
            fraction < 0f -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun shareSrt(context: Context, videoId: String, target: String, onMessage: (String) -> Unit) {
    val file = AiSubtitles.cacheFile(context, videoId, target)
    if (!file.exists()) {
        onMessage("Todavía no hay archivo guardado")
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.archivos", file)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType("application/x-subrip")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(android.content.Intent.createChooser(send, "Compartir subtítulos").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { onMessage("No se pudo compartir el archivo") }
}
