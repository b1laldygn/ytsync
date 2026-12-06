package com.bilal.ytsync

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.palette.graphics.Palette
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
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Sync.schedule(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Mauve, onPrimary = Base, background = Base, surface = Card,
                onSurface = Txt, onBackground = Txt, surfaceVariant = Card, onSurfaceVariant = Sub)) { Screen() }
        }
    }
}

private fun title(f: DocumentFile) = (f.name ?: "").substringBeforeLast(" [").substringBeforeLast(".")
private fun idOf(f: DocumentFile) = Regex("\\[([A-Za-z0-9_-]{11})\\]\\.[A-Za-z0-9]+$").find(f.name ?: "")?.groupValues?.get(1)
private fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
fun Cover(id: String?, modifier: Modifier, radius: Dp = 12.dp, onColor: (Color) -> Unit = {}) {
    val c = LocalContext.current
    val bmp by produceState<Bitmap?>(null, id) {
        value = withContext(Dispatchers.IO) {
            id?.let { Sync.cover(c, it) }?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        }
    }
    LaunchedEffect(bmp) {
        bmp?.let { b ->
            val col = withContext(Dispatchers.Default) { Palette.from(b).generate().getVibrantColor(0xFFCBA6F7.toInt()) }
            onColor(Color(col))
        }
    }
    Box(modifier.clip(RoundedCornerShape(radius)).background(Card), Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Icon(Icons.Rounded.MusicNote, null, tint = Sub)
    }
}

@Composable
fun Bars(active: Boolean, color: Color) {
    val t = rememberInfiniteTransition(label = "bars")
    val hs = listOf(380, 520, 440).map { d ->
        t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(d), RepeatMode.Reverse), label = "h")
    }
    Row(Modifier.height(16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        hs.forEach { h -> Box(Modifier.width(3.dp).fillMaxHeight(if (active) h.value else 0.3f).background(color, RoundedCornerShape(2.dp))) }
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
    var syncing by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(listOf<DocumentFile>()) }
    var playing by remember { mutableStateOf(false) }
    var shuffle by remember { mutableStateOf(false) }
    var repeat by remember { mutableIntStateOf(0) }
    var cur by remember { mutableIntStateOf(-1) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var player by remember { mutableStateOf<MediaController?>(null) }
    var q by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    var accent by remember { mutableStateOf(Mauve) }
    val accentA by animateColorAsState(accent, tween(600), label = "accent")

    DisposableEffect(Unit) {
        val f = MediaController.Builder(c, SessionToken(c, ComponentName(c, PlaybackService::class.java))).buildAsync()
        f.addListener({
            val mc = f.get()
            mc.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(b: Boolean) { playing = b }
                override fun onMediaItemTransition(m: MediaItem?, r: Int) { cur = mc.currentMediaItemIndex }
                override fun onShuffleModeEnabledChanged(b: Boolean) { shuffle = b }
                override fun onRepeatModeChanged(m: Int) { repeat = m }
            })
            playing = mc.isPlaying; shuffle = mc.shuffleModeEnabled; repeat = mc.repeatMode
            cur = if (mc.mediaItemCount > 0) mc.currentMediaItemIndex else -1
            player = mc
        }, ContextCompat.getMainExecutor(c))
        onDispose { MediaController.releaseFuture(f) }
    }
    LaunchedEffect(Unit) {
        while (true) { player?.let { pos = it.currentPosition; dur = it.duration.coerceAtLeast(0) }; delay(500) }
    }
    fun load() {
        files = tree?.let { t ->
            DocumentFile.fromTreeUri(c, Uri.parse(t))?.listFiles()
                ?.filter { it.type?.startsWith("audio") == true }?.sortedBy { it.name }
        } ?: emptyList()
    }
    fun sync() {
        if (syncing) return
        syncing = true
        scope.launch(Dispatchers.IO) {
            runCatching { Sync.run(c) { log = it } }.onFailure { log = "Hata: ${it.message}" }
            syncing = false
            withContext(Dispatchers.Main) { load() }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            c.contentResolver.takePersistableUriPermission(
                u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            tree = u.toString(); p.edit().putString("tree", tree).apply()
        }
    }
    LaunchedEffect(tree) { load() }
    BackHandler(full || settings) { if (full) full = false else settings = false }
    val folder = tree?.let { DocumentFile.fromTreeUri(c, Uri.parse(it))?.name } ?: "Klasör seç"
    val now = files.getOrNull(cur)

    Box(Modifier.fillMaxSize().background(Base)) {
        if (settings) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ settings = false }) { Icon(Icons.Rounded.ArrowBack, null) }
                    Text("Ayarlar", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                Surface(color = Card, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(url, { url = it; p.edit().putString("url", it).apply() },
                            label = { Text("Playlist linki") }, singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.Link, null) },
                            shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                        OutlinedButton({ pick.launch(null) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                            Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Button({ sync() }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                            Text(if (syncing) "Eşitleniyor" else "Şimdi eşitle")
                        }
                        if (syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (log.isNotEmpty()) Text(log, color = Sub, fontSize = 13.sp)
                    }
                }
            }
        } else Scaffold(containerColor = Base, bottomBar = {
            if (now != null) Surface(color = Card, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                modifier = Modifier.clickable { full = true }) {
                Column {
                    LinearProgressIndicator(progress = { if (dur > 0) pos.toFloat() / dur else 0f },
                        Modifier.fillMaxWidth(), color = accentA, trackColor = Base)
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(idOf(now), Modifier.size(48.dp), onColor = { accent = it })
                        Spacer(Modifier.width(12.dp))
                        Text(title(now), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        IconButton({ player?.let { if (playing) it.pause() else it.play() } }) {
                            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(30.dp))
                        }
                        IconButton({ player?.seekToNextMediaItem() }) { Icon(Icons.Rounded.SkipNext, null) }
                    }
                }
            }
        }) { pad ->
            Column(Modifier.padding(pad).padding(horizontal = 16.dp)) {
                Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("YT Sync", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        Text("${files.size} şarkı", color = Sub, fontSize = 14.sp)
                    }
                    IconButton({ sync() }) {
                        if (syncing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Icon(Icons.Rounded.Sync, null)
                    }
                    IconButton({ settings = true }) { Icon(Icons.Rounded.Settings, null) }
                }
                OutlinedTextField(q, { q = it }, placeholder = { Text("Şarkı ara") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
                val shown = files.filter { title(it).contains(q, ignoreCase = true) }
                if (shown.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(if (files.isEmpty()) "Henüz şarkı yok, Ayarlar'dan eşitle" else "Sonuç yok", color = Sub)
                } else LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(shown) { _, f ->
                        val gi = files.indexOf(f)
                        val on = gi == cur
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(if (on) Card else Color.Transparent)
                            .clickable {
                                player?.apply {
                                    setMediaItems(files.map { x -> MediaItem.Builder().setUri(x.uri)
                                        .setMediaMetadata(MediaMetadata.Builder().setTitle(title(x)).build()).build() }, gi, 0)
                                    prepare(); play()
                                }
                                cur = gi
                            }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover(idOf(f), Modifier.size(48.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(title(f), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (on) accentA else Txt, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                            if (on) Bars(playing, accentA)
                        }
                    }
                }
            }
        }
        AnimatedVisibility(full && now != null, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(accentA.copy(alpha = 0.55f), Base)))
                .padding(24.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ full = false }) { Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(32.dp)) }
                    Spacer(Modifier.weight(1f)); Text("Şimdi çalıyor", color = Sub, fontSize = 13.sp); Spacer(Modifier.weight(1f))
                    Spacer(Modifier.width(48.dp))
                }
                Cover(now?.let { idOf(it) }, Modifier.fillMaxWidth().aspectRatio(1f), radius = 28.dp)
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(now?.let { title(it) } ?: "", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                        Bars(playing, accentA)
                    }
                    Slider(value = if (dur > 0) pos.toFloat() / dur else 0f, onValueChange = { player?.seekTo((it * dur).toLong()) },
                        colors = SliderDefaults.colors(thumbColor = accentA, activeTrackColor = accentA, inactiveTrackColor = Card))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(fmt(pos), color = Sub, fontSize = 12.sp); Text(fmt(dur), color = Sub, fontSize = 12.sp)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }) {
                        Icon(Icons.Rounded.Shuffle, null, tint = if (shuffle) accentA else Sub)
                    }
                    IconButton({ player?.seekToPreviousMediaItem() }) { Icon(Icons.Rounded.SkipPrevious, null, Modifier.size(36.dp)) }
                    FilledIconButton({ player?.let { if (playing) it.pause() else it.play() } }, Modifier.size(72.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = accentA, contentColor = Base)) {
                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(40.dp))
                    }
                    IconButton({ player?.seekToNextMediaItem() }) { Icon(Icons.Rounded.SkipNext, null, Modifier.size(36.dp)) }
                    IconButton({ player?.let { it.repeatMode = when (it.repeatMode) { 0 -> 2; 2 -> 1; else -> 0 } } }) {
                        Icon(if (repeat == 1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, null, tint = if (repeat != 0) accentA else Sub)
                    }
                }
            }
        }
    }
}
