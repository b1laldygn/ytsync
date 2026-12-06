package com.bilal.ytsync

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Sync.schedule(this)
        setContent { MaterialTheme { Screen() } }
    }
}

@Composable
fun Screen() {
    val c = LocalContext.current
    val p = Sync.prefs(c)
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(p.getString("url", "") ?: "") }
    var tree by remember { mutableStateOf(p.getString("tree", null)) }
    var log by remember { mutableStateOf("") }
    var files by remember { mutableStateOf(listOf<DocumentFile>()) }
    val player = remember { ExoPlayer.Builder(c).build() }
    DisposableEffect(Unit) { onDispose { player.release() } }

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

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
        OutlinedTextField(url, { url = it; p.edit().putString("url", it).apply() },
            label = { Text("Playlist linki") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Button({ pick.launch(null) }) { Text("Klasör seç") }
            Button({
                scope.launch(Dispatchers.IO) { Sync.run(c) { log = it }; withContext(Dispatchers.Main) { load() } }
            }) { Text("Şimdi eşitle") }
        }
        Text(log)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Button({ player.seekToPreviousMediaItem() }) { Text("⏮") }
            Button({ if (player.isPlaying) player.pause() else player.play() }) { Text("⏯") }
            Button({ player.seekToNextMediaItem() }) { Text("⏭") }
        }
        LazyColumn {
            itemsIndexed(files) { i, f ->
                Text(f.name ?: "", Modifier.fillMaxWidth().clickable {
                    player.setMediaItems(files.map { MediaItem.fromUri(it.uri) }, i, 0)
                    player.prepare(); player.play()
                }.padding(8.dp))
            }
        }
    }
}
