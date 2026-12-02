package com.wilmer.reproductor.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.wilmer.reproductor.data.DOWNLOADS_RELATIVE
import com.wilmer.reproductor.data.DownloadPrefs
import com.wilmer.reproductor.data.ReelPrefs
import com.wilmer.reproductor.data.RemoteImages
import com.wilmer.reproductor.data.StockClip
import com.wilmer.reproductor.data.StockVideos
import kotlinx.coroutines.launch

/**
 * Buscar y bajar videos cortos por tema en Pexels y Pixabay. Lo bajado queda en
 * Movies/Repropower/<Tema>/, que se conecta a Reels: cada tema sale como filtro allí.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopicDownloadScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val store = remember { DownloadPrefs.get(context) }
    val settings by store.state.collectAsState()
    val scope = rememberCoroutineScope()

    var keysOpen by remember { mutableStateOf(false) }
    var topicsOpen by remember { mutableStateOf(false) }
    var topic by remember { mutableStateOf(settings.topics.firstOrNull().orEmpty()) }
    val clips = remember { mutableStateListOf<StockClip>() }
    var page by remember { mutableStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var endReached by remember { mutableStateOf(false) }
    // Cada búsqueda nueva invalida las anteriores que sigan en camino
    var generation by remember { mutableStateOf(0) }

    fun load(reset: Boolean) {
        if (topic.isBlank() || !settings.hasAnyKey || (loading && !reset)) return
        val next = if (reset) 1 else page + 1
        val gen = if (reset) ++generation else generation
        if (reset) { clips.clear(); errors = emptyList(); endReached = false }
        loading = true
        scope.launch {
            val result = StockVideos.search(settings, topic, next)
            if (gen != generation) return@launch
            val known = clips.map { it.key }.toSet()
            clips += result.clips.filter { it.key !in known }
            errors = result.errors
            endReached = result.clips.isEmpty()
            page = next
            loading = false
        }
    }

    LaunchedEffect(topic, settings.pexelsKey, settings.pixabayKey) { load(reset = true) }

    fun download(clip: StockClip) {
        val ok = runCatching { StockVideos.download(context, clip, topic) }.isSuccess
        if (ok) {
            store.update { it.copy(downloaded = it.downloaded + clip.key) }
            // La carpeta de descargas va directo a Reels, con un tema por subcarpeta
            ReelPrefs.get(context).setReelFolder(DOWNLOADS_RELATIVE, true)
            Toast.makeText(context, "Descargando… aparecerá en Reels › $topic", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "No se pudo iniciar la descarga", Toast.LENGTH_SHORT).show()
        }
    }

    fun openLink(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Descargar por tema") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Atrás")
                    }
                },
                actions = {
                    IconButton(onClick = { topicsOpen = true }) { Icon(Icons.Default.Edit, contentDescription = "Editar temas") }
                    IconButton(onClick = { keysOpen = true }) { Icon(Icons.Default.Key, contentDescription = "Llaves") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!settings.hasAnyKey) {
                KeysIntro(onOpenKeys = { keysOpen = true }, openLink = ::openLink)
                return@Column
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(settings.topics, key = { it }) { t ->
                    FilterChip(selected = t == topic, onClick = { topic = t }, label = { Text(t) })
                }
            }
            errors.forEach { e ->
                Text(
                    e,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
            Box(Modifier.weight(1f)) {
                if (clips.isEmpty() && !loading) {
                    EmptyMessage(
                        if (topic.isBlank()) "Agrega un tema con el lápiz de arriba."
                        else "No encontré videos cortos de \"$topic\". Prueba otro tema o escríbelo en inglés.",
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(clips, key = { it.key }) { clip ->
                            ClipCard(clip, downloaded = clip.key in settings.downloaded, onDownload = { download(clip) })
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                when {
                                    loading -> CircularProgressIndicator(Modifier.size(28.dp))
                                    !endReached && clips.isNotEmpty() -> OutlinedButton(onClick = { load(reset = false) }) { Text("Ver más") }
                                }
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                "Videos gratis de Pexels y Pixabay. Toca un video para bajarlo; mantén presionado para verlo en su página.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (keysOpen) {
        KeysDialog(
            pexels = settings.pexelsKey,
            pixabay = settings.pixabayKey,
            openLink = ::openLink,
            onDismiss = { keysOpen = false },
            onSave = { px, pb -> store.update { it.copy(pexelsKey = px.trim(), pixabayKey = pb.trim()) }; keysOpen = false },
        )
    }
    if (topicsOpen) {
        TopicsDialog(
            topics = settings.topics,
            onDismiss = { topicsOpen = false },
            onSave = { list ->
                store.update { it.copy(topics = list) }
                if (topic !in list) topic = list.firstOrNull().orEmpty()
                topicsOpen = false
            },
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ClipCard(clip: StockClip, downloaded: Boolean, onDownload: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState(RemoteImages.cached(clip.thumbUrl), clip.thumbUrl) {
        if (value == null) value = RemoteImages.load(clip.thumbUrl)
    }
    Column {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(9f / 16f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .combinedClickable(
                    onClick = onDownload,
                    onLongClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, clip.pageUrl.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                ),
        ) {
            bitmap?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Text(
                "%d:%02d".format(clip.durationSec / 60, clip.durationSec % 60),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (downloaded) Icons.Default.CheckCircle else Icons.Default.Download,
                    contentDescription = if (downloaded) "Descargado" else "Descargar",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Text(
            "${clip.author} · ${clip.source}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun KeysIntro(onOpenKeys: () -> Unit, openLink: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Falta un paso", style = MaterialTheme.typography.titleLarge)
        Text(
            "Los videos salen de Pexels y Pixabay, que son gratis y permiten bajarlos. " +
                "Cada uno pide una llave gratuita (API key): te registras, copias la llave y la pegas aquí. " +
                "Con una sola ya funciona.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = { openLink("https://www.pexels.com/api/") }) { Text("Pedir llave de Pexels") }
        OutlinedButton(onClick = { openLink("https://pixabay.com/api/docs/") }) { Text("Pedir llave de Pixabay") }
        Spacer(Modifier.height(4.dp))
        GradientButton("Pegar mis llaves", onClick = onOpenKeys, icon = Icons.Default.Key)
    }
}

@Composable
private fun KeysDialog(
    pexels: String,
    pixabay: String,
    openLink: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var px by remember { mutableStateOf(pexels) }
    var pb by remember { mutableStateOf(pixabay) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Llaves de Pexels y Pixabay") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(px, { px = it }, label = { Text("Llave de Pexels") }, singleLine = true)
                TextButton(onClick = { openLink("https://www.pexels.com/api/") }) { Text("¿Dónde la consigo?") }
                OutlinedTextField(pb, { pb = it }, label = { Text("Llave de Pixabay") }, singleLine = true)
                TextButton(onClick = { openLink("https://pixabay.com/api/docs/") }) { Text("¿Dónde la consigo?") }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(px, pb) }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun TopicsDialog(topics: List<String>, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    var text by remember { mutableStateOf(topics.joinToString(", ")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mis temas") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Escribe los temas separados por comas. Cada tema tendrá su carpeta y su filtro en Reels.")
                OutlinedTextField(text, { text = it }, label = { Text("Temas") })
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct())
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
