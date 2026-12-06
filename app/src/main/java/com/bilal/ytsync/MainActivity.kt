package com.bilal.ytsync

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Base = Color(0xFF1E1E2E)
private val Mantle = Color(0xFF181825)
private val Card = Color(0xFF313244)
private val Txt = Color(0xFFCDD6F4)
private val Sub = Color(0xFFA6ADC8)
private val Mauve = Color(0xFFCBA6F7)

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.statusBarColor = 0xFF181825.toInt()
        window.navigationBarColor = 0xFF181825.toInt()
        Sync.schedule(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Mauve, onPrimary = Base, background = Base, surface = Card,
                onSurface = Txt, onBackground = Txt, surfaceVariant = Card, onSurfaceVariant = Sub)) { Screen() }
        }
    }
}

private fun title(f: DocumentFile) = (f.name ?: "").substringBeforeLast(" [").substringBeforeLast(".")

@Composable
fun Screen() {
    val c = LocalContext.current
    val p = Sync.prefs(c)
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(p.getString("url", "") ?: "") }
    var tree by remember { mutableStateOf(p.getString("tree", null)) }
    var log by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(listOf<DocumentFile>()) }
    var playing by remember { mutableStateOf(false) }
    var cur by remember { mutableIntStateOf(-1) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    val player = remember { ExoPlayer.Builder(c).build() }

    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(b: Boolean) { playing = b }
            override fun onMediaItemTransition(m: MediaItem?, r: Int) { cur = player.currentMediaItemIndex }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    LaunchedEffect(Unit) {
        while (true) { pos = player.currentPosition; dur = player.duration.coerceAtLeast(0); delay(500) }
    }
    fun load() {
        files = tree?.let { t ->
            DocumentFile.fromTreeUri(c, Uri.parse(t))?.listFiles()
                ?.filter { it.type?.startsWith("audio") == true }?.sortedBy { it.name }
        } ?: emptyList()
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            c.contentResolver.takePersistableUriPermission(
                u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            tree = u.toString(); p.edit().putString("tree", tree).apply()
        }
    }
    LaunchedEffect(tree) { load() }
    val folder = tree?.let { DocumentFile.fromTreeUri(c, Uri.parse(it))?.name } ?: "Klasör seç"

    Scaffold(containerColor = Base, bottomBar = {
        if (cur in files.indices) Surface(color = Card, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text(title(files[cur]), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Slider(value = if (dur > 0) pos.toFloat() / dur else 0f,
                    onValueChange = { player.seekTo((it * dur).toLong()) })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ player.seekToPreviousMediaItem() }) { Icon(Icons.Rounded.SkipPrevious, null, Modifier.size(32.dp)) }
                    Spacer(Modifier.width(16.dp))
                    FilledIconButton({ if (playing) player.pause() else player.play() }, Modifier.size(56.dp)) {
                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(32.dp))
                    }
                    Spacer(Modifier.width(16.dp))
                    IconButton({ player.seekToNextMediaItem() }) { Icon(Icons.Rounded.SkipNext, null, Modifier.size(32.dp)) }
                }
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 16.dp)) {
            Text("YT Sync", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp))
            Text("${files.size} şarkı", color = Sub, fontSize = 14.sp)
            Surface(color = Card, shape = RoundedCornerShape(20.dp), modifier = Modifier.padding(vertical = 14.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(url, { url = it; p.edit().putString("url", it).apply() },
                        label = { Text("Playlist linki") }, singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Link, null) },
                        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton({ pick.launch(null) }, Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                            Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                            Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Button({
                            if (!syncing) { syncing = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { Sync.run(c) { log = it } }.onFailure { log = "Hata: ${it.message}" }
                                    syncing = false
                                    withContext(Dispatchers.Main) { load() }
                                }
                            }
                        }, Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                            Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                            Text(if (syncing) "Eşitleniyor" else "Eşitle")
                        }
                    }
                    if (syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (log.isNotEmpty()) Text(log, color = Sub, fontSize = 13.sp)
                }
            }
            if (files.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text("Henüz şarkı yok", color = Sub)
            } else LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(files) { i, f ->
                    val on = i == cur
                    Row(Modifier.fillMaxWidth().clip14().background(if (on) Card else Color.Transparent)
                        .clickable {
                            player.setMediaItems(files.map { MediaItem.fromUri(it.uri) }, i, 0)
                            player.prepare(); player.play(); cur = i
                        }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.MusicNote, null, tint = if (on) Mauve else Sub)
                        Spacer(Modifier.width(12.dp))
                        Text(title(f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (on) Mauve else Txt, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

private fun Modifier.clip14() = this.then(Modifier.clip(RoundedCornerShape(14.dp)))
