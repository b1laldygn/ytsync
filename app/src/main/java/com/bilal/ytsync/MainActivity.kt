package com.bilal.ytsync

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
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
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_CONNECT), 1)
        } else if (Build.VERSION.SDK_INT >= 31) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
        }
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
            id?.let {
                val f = Sync.cover(c, it)
                if (!f.exists()) Sync.fetchCover(c, it)
                f.takeIf { file -> file.exists() }?.let { file -> BitmapFactory.decodeFile(file.path) }
            }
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

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("MissingPermission")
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
    var showBt by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var accent by remember { mutableStateOf(Mauve) }
    val accentA by animateColorAsState(accent, tween(600), label = "accent")

    // Bluetooth states
    val btServerEnabled by BtRemote.serverEnabled.collectAsState()
    val btServerStatus by BtRemote.serverStatus.collectAsState()
    val btConnected by BtRemote.clientConnected.collectAsState()
    val btConnecting by BtRemote.clientConnecting.collectAsState()
    val btDeviceName by BtRemote.connectedDeviceName.collectAsState()
    val btError by BtRemote.clientError.collectAsState()
    val btSongs by BtRemote.remoteSongs.collectAsState()
    val btState by BtRemote.remoteState.collectAsState()
    val localQueue by BtRemote.localQueue.collectAsState()
    var hasBtPerm by remember { mutableStateOf(BtRemote.hasBtPermission(c)) }
    var paired by remember { mutableStateOf<List<BluetoothDevice>>(emptyList()) }

    val btPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasBtPerm = granted || BtRemote.hasBtPermission(c)
        if (hasBtPerm) paired = BtRemote.pairedDevices(c)
    }

    LaunchedEffect(showBt, hasBtPerm) {
        if (showBt) {
            hasBtPerm = BtRemote.hasBtPermission(c)
            if (hasBtPerm) paired = BtRemote.pairedDevices(c)
        }
    }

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
        BtRemote.notifyLocalPlaylistChanged()
    }
    fun sync() {
        if (btConnected) { BtRemote.sendCommand("sync"); return }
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

    val effSongs = remember(btConnected, btSongs, files) {
        if (btConnected) btSongs
        else files.mapIndexed { idx, f -> RemoteSong(idx, idOf(f), title(f)) }
    }
    val effCur = if (btConnected) btState.cur else cur
    val effPlaying = if (btConnected) btState.playing else playing
    val effPos = if (btConnected) btState.pos else pos
    val effDur = if (btConnected) btState.dur else dur
    val effShuffle = if (btConnected) btState.shuffle else shuffle
    val effRepeat = if (btConnected) btState.repeat else repeat
    val effSyncing = if (btConnected) btState.syncing else syncing
    val effQueue = if (btConnected) btState.queue else localQueue
    val nowSong = effSongs.getOrNull(effCur)

    fun togglePlay() {
        if (btConnected) BtRemote.sendCommand("toggle")
        else player?.let { if (playing) it.pause() else it.play() }
    }
    fun nextTrack() {
        if (btConnected) BtRemote.sendCommand("next")
        else player?.seekToNextMediaItem()
    }
    fun prevTrack() {
        if (btConnected) BtRemote.sendCommand("prev")
        else player?.seekToPreviousMediaItem()
    }
    fun seekToPos(fraction: Float) {
        val target = (fraction * effDur).toLong()
        if (btConnected) BtRemote.sendCommand("seek") { put("pos", target) }
        else player?.seekTo(target)
    }
    fun toggleShuffle() {
        if (btConnected) BtRemote.sendCommand("shuffle")
        else player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    }
    fun cycleRepeat() {
        if (btConnected) BtRemote.sendCommand("repeat")
        else player?.let { it.repeatMode = when (it.repeatMode) { 0 -> 2; 2 -> 1; else -> 0 } }
    }
    fun playAt(index: Int) {
        if (btConnected) {
            BtRemote.sendCommand("play_index") { put("index", index) }
        } else {
            player?.apply {
                if (mediaItemCount != files.size) {
                    setMediaItems(files.map { x -> MediaItem.Builder().setUri(x.uri)
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(title(x)).build()).build() }, index, 0)
                } else {
                    seekTo(index, 0)
                }
                prepare(); play()
            }
            cur = index
        }
    }
    fun moveQueue(from: Int, to: Int) {
        if (btConnected) BtRemote.sendCommand("move_queue") { put("from", from); put("to", to) }
        else BtRemote.moveLocalQueueItem(from, to)
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    @Composable
    fun SeekAndVolBlock(compact: Boolean = false) {
        var dragging by remember { mutableStateOf(false) }
        var dragVal by remember { mutableFloatStateOf(0f) }
        var volDragging by remember { mutableStateOf(false) }
        var volVal by remember { mutableFloatStateOf(btState.vol.toFloat()) }
        var lastSentVol by remember { mutableIntStateOf(btState.vol) }

        val sliderVal = if (dragging) dragVal else (if (effDur > 0) effPos.toFloat() / effDur else 0f)
        Slider(
            value = sliderVal.coerceIn(0f, 1f),
            onValueChange = { dragging = true; dragVal = it },
            onValueChangeFinished = { seekToPos(dragVal); dragging = false },
            colors = SliderDefaults.colors(thumbColor = accentA, activeTrackColor = accentA, inactiveTrackColor = Card)
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmt(if (dragging) (dragVal * effDur).toLong() else effPos), color = Sub, fontSize = 12.sp)
            Text(fmt(effDur), color = Sub, fontSize = 12.sp)
        }
        if (btConnected && btState.maxVol > 0) {
            Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.VolumeUp, null, tint = Sub, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Slider(
                    value = (if (volDragging) volVal else btState.vol.toFloat()).coerceIn(0f, btState.maxVol.toFloat()),
                    onValueChange = {
                        volDragging = true
                        volVal = it
                        val iv = it.toInt().coerceIn(0, btState.maxVol)
                        if (iv != lastSentVol) {
                            lastSentVol = iv
                            BtRemote.sendCommand("set_vol") { put("vol", iv) }
                        }
                    },
                    onValueChangeFinished = { volDragging = false },
                    valueRange = 0f..btState.maxVol.toFloat(),
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = accentA, activeTrackColor = accentA, inactiveTrackColor = Card)
                )
            }
        }
    }

    @Composable
    fun ControlsRow(btnSize: Dp = 72.dp, iconSize: Dp = 40.dp) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton({ toggleShuffle() }) {
                Icon(Icons.Rounded.Shuffle, null, tint = if (effShuffle) accentA else Sub)
            }
            IconButton({ prevTrack() }) { Icon(Icons.Rounded.SkipPrevious, null, Modifier.size(34.dp)) }
            FilledIconButton({ togglePlay() }, Modifier.size(btnSize),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = accentA, contentColor = Base)) {
                Icon(if (effPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(iconSize))
            }
            IconButton({ nextTrack() }) { Icon(Icons.Rounded.SkipNext, null, Modifier.size(34.dp)) }
            IconButton({ cycleRepeat() }) {
                Icon(if (effRepeat == 1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, null, tint = if (effRepeat != 0) accentA else Sub)
            }
        }
    }

    @Composable
    fun LibraryColumn(modifier: Modifier) {
        Column(modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("YT Sync", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("${effSongs.size} şarkı", color = Sub, fontSize = 13.sp)
                }
                IconButton({ showBt = true }) {
                    Icon(
                        if (btConnected || btServerEnabled) Icons.Rounded.BluetoothConnected else Icons.Rounded.Bluetooth,
                        null,
                        tint = if (btConnected || btServerEnabled) accentA else Txt
                    )
                }
                IconButton({ sync() }) {
                    if (effSyncing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = accentA)
                    else Icon(Icons.Rounded.Sync, null)
                }
                IconButton({ settings = true }) { Icon(Icons.Rounded.Settings, null) }
            }
            if (btConnected || btServerEnabled) {
                Spacer(Modifier.height(6.dp))
                Surface(
                    color = accentA.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .border(1.dp, accentA.copy(alpha = 0.35f), RoundedCornerShape(50))
                        .clip(RoundedCornerShape(50))
                        .clickable { showBt = true }
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(accentA))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (btConnected) "Kumanda • ${btDeviceName ?: "Tablet"}" else "Sunucu • $btServerStatus",
                            color = accentA, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            OutlinedTextField(
                q, { q = it },
                placeholder = { Text("Şarkı ara", color = Sub) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Sub) },
                trailingIcon = { if (q.isNotEmpty()) IconButton({ q = "" }) { Icon(Icons.Rounded.Close, null, tint = Sub) } },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Card, unfocusedContainerColor = Card,
                    focusedBorderColor = accentA.copy(alpha = 0.6f), unfocusedBorderColor = Color.Transparent
                ),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)
            )
            if (btConnected && (btState.syncing || btState.log.isNotEmpty())) {
                Text(btState.log, color = accentA, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 6.dp))
            }
            val shown = effSongs.filter { it.title.contains(q, ignoreCase = true) }
            if (shown.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    if (effSongs.isEmpty()) {
                        if (btConnected) "Tablette henüz şarkı yok" else "Henüz şarkı yok, Ayarlar'dan eşitle"
                    } else "Sonuç yok",
                    color = Sub
                )
            } else LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                itemsIndexed(shown) { _, s ->
                    val on = s.index == effCur
                    val rowBg by animateColorAsState(if (on) accentA.copy(alpha = 0.14f) else Color.Transparent, tween(250), label = "rowBg")
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(rowBg)
                        .then(if (on) Modifier.border(1.dp, accentA.copy(alpha = 0.3f), RoundedCornerShape(16.dp)) else Modifier)
                        .clickable { playAt(s.index) }
                        .padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(s.id, Modifier.size(48.dp), radius = 12.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(s.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (on) accentA else Txt, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                        if (on) {
                            Spacer(Modifier.width(8.dp))
                            Bars(effPlaying, accentA)
                        }
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Base)) {
        if (settings) {
            Box(Modifier.fillMaxSize().padding(16.dp), Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
            }
        } else if (isLandscape) {
            Row(Modifier.fillMaxSize().background(Base)) {
                LibraryColumn(Modifier.weight(1.1f).fillMaxHeight())
                Surface(
                    color = Mantle,
                    shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
                    modifier = Modifier.weight(0.9f).fillMaxHeight().padding(vertical = 10.dp).padding(end = 10.dp)
                        .border(1.dp, accentA.copy(alpha = 0.2f), RoundedCornerShape(28.dp))
                        .clip(RoundedCornerShape(28.dp))
                ) {
                    if (nowSong == null) {
                        Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                            Icon(Icons.Rounded.MusicNote, null, tint = Sub, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(10.dp))
                            Text("Çalmak için bir şarkı seç", color = Sub, fontSize = 15.sp)
                        }
                    } else {
                        Column(
                            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(accentA.copy(alpha = 0.22f), Mantle)))
                                .padding(18.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (btConnected) "Tablette çalıyor" else "Şimdi çalıyor", color = accentA, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                IconButton({ showQueue = true }, Modifier.size(34.dp)) { Icon(Icons.Rounded.QueueMusic, null, Modifier.size(20.dp)) }
                                IconButton({ full = true }, Modifier.size(34.dp)) { Icon(Icons.Rounded.OpenInFull, null, Modifier.size(18.dp)) }
                            }
                            Row(Modifier.fillMaxWidth().weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
                                Cover(nowSong.id, Modifier.sizeIn(maxWidth = 140.dp, maxHeight = 140.dp).fillMaxHeight(0.85f).aspectRatio(1f, matchHeightConstraintsFirst = true).clickable { full = true }, radius = 18.dp, onColor = { accent = it })
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(nowSong.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(6.dp))
                                    Bars(effPlaying, accentA)
                                }
                            }
                            Column {
                                SeekAndVolBlock(compact = true)
                                Spacer(Modifier.height(4.dp))
                                ControlsRow(btnSize = 56.dp, iconSize = 32.dp)
                            }
                        }
                    }
                }
            }
        } else Scaffold(containerColor = Base, bottomBar = {
            if (nowSong != null) Surface(
                color = Card,
                shape = RoundedCornerShape(22.dp),
                shadowElevation = 10.dp,
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .border(1.dp, accentA.copy(alpha = 0.25f), RoundedCornerShape(22.dp))
                    .clip(RoundedCornerShape(22.dp))
                    .clickable { full = true }
            ) {
                Column {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(nowSong.id, Modifier.size(48.dp), radius = 12.dp, onColor = { accent = it })
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(nowSong.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text(
                                if (btConnected) "Tablette • ${if (effPlaying) "Çalıyor" else "Duraklatıldı"}"
                                else if (effPlaying) "Çalıyor" else "Duraklatıldı",
                                color = if (effPlaying) accentA else Sub,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                        IconButton({ togglePlay() }) {
                            Icon(if (effPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(30.dp), tint = accentA)
                        }
                        IconButton({ nextTrack() }) { Icon(Icons.Rounded.SkipNext, null) }
                        IconButton({ showQueue = true }) { Icon(Icons.Rounded.QueueMusic, null, tint = Sub) }
                    }
                    LinearProgressIndicator(
                        progress = { if (effDur > 0) effPos.toFloat() / effDur else 0f },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = accentA,
                        trackColor = Base
                    )
                }
            }
        }) { pad ->
            LibraryColumn(Modifier.padding(pad).fillMaxSize())
        }
        AnimatedVisibility(full && nowSong != null, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            val coverScale by animateFloatAsState(if (effPlaying) 1f else 0.92f, spring(stiffness = Spring.StiffnessLow), label = "coverScale")

            Surface(
                color = Base,
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            ) {
                Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(accentA.copy(alpha = 0.45f), Base, Mantle)))
                    .padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ full = false }) { Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(32.dp)) }
                        Spacer(Modifier.weight(1f))
                        Text(if (btConnected) "Tablette çalıyor" else "Şimdi çalıyor", color = Sub, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        IconButton({ showQueue = true }) { Icon(Icons.Rounded.QueueMusic, null, Modifier.size(26.dp)) }
                    }
                    if (isLandscape) {
                        Row(
                            Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.weight(0.9f).fillMaxHeight(), Alignment.Center) {
                                Cover(
                                    nowSong?.id,
                                    Modifier.fillMaxHeight(0.88f).aspectRatio(1f, matchHeightConstraintsFirst = true)
                                        .scale(coverScale).shadow(24.dp, RoundedCornerShape(28.dp)),
                                    radius = 28.dp
                                )
                            }
                            Column(
                                Modifier.weight(1.1f).fillMaxHeight(),
                                verticalArrangement = Arrangement.SpaceEvenly
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(nowSong?.title ?: "", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.width(12.dp))
                                    Bars(effPlaying, accentA)
                                }
                                Column { SeekAndVolBlock(compact = true) }
                                ControlsRow(btnSize = 64.dp, iconSize = 36.dp)
                            }
                        }
                    } else {
                        Cover(
                            nowSong?.id,
                            Modifier.fillMaxWidth().aspectRatio(1f).scale(coverScale).shadow(24.dp, RoundedCornerShape(28.dp)),
                            radius = 28.dp
                        )
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(nowSong?.title ?: "", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.width(12.dp))
                                Bars(effPlaying, accentA)
                            }
                            Spacer(Modifier.height(6.dp))
                            SeekAndVolBlock()
                        }
                        Box(Modifier.padding(bottom = 12.dp)) {
                            ControlsRow()
                        }
                    }
                }
            }
        }
        if (showQueue) {
            ModalBottomSheet(onDismissRequest = { showQueue = false }, containerColor = Base) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Sıradaki Şarkılar", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (effShuffle) {
                            Surface(color = accentA.copy(alpha = 0.16f), shape = RoundedCornerShape(50)) {
                                Text("Karışık", color = accentA, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                            }
                        }
                    }
                    nowSong?.let { curSong ->
                        Surface(color = accentA.copy(alpha = 0.14f), shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.border(1.dp, accentA.copy(alpha = 0.3f), RoundedCornerShape(16.dp))) {
                            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Cover(curSong.id, Modifier.size(44.dp), radius = 10.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Şimdi çalıyor", color = accentA, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Text(curSong.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                }
                                Bars(effPlaying, accentA)
                            }
                        }
                    }
                    if (effQueue.isEmpty()) {
                        Text("Sırada başka şarkı yok.", color = Sub, fontSize = 14.sp, modifier = Modifier.padding(vertical = 16.dp))
                    } else {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(effQueue) { qPos, mediaIdx ->
                                val s = effSongs.getOrNull(mediaIdx) ?: return@itemsIndexed
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                        .background(Card)
                                        .clickable { playAt(mediaIdx) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("${qPos + 1}", color = Sub, fontSize = 12.sp, modifier = Modifier.width(24.dp))
                                    Cover(s.id, Modifier.size(40.dp), radius = 8.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text(s.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                    IconButton(
                                        onClick = { moveQueue(qPos, 0) },
                                        enabled = qPos > 0,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Rounded.VerticalAlignTop, null, Modifier.size(18.dp),
                                            tint = if (qPos > 0) accentA else Sub.copy(alpha = 0.3f))
                                    }
                                    IconButton(
                                        onClick = { moveQueue(qPos, qPos - 1) },
                                        enabled = qPos > 0,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Rounded.KeyboardArrowUp, null, Modifier.size(20.dp),
                                            tint = if (qPos > 0) Txt else Sub.copy(alpha = 0.3f))
                                    }
                                    IconButton(
                                        onClick = { moveQueue(qPos, qPos + 1) },
                                        enabled = qPos < effQueue.lastIndex,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(20.dp),
                                            tint = if (qPos < effQueue.lastIndex) Txt else Sub.copy(alpha = 0.3f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showBt) {
            ModalBottomSheet(onDismissRequest = { showBt = false }, containerColor = Base) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Bluetooth Kontrol", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    if (!hasBtPerm) {
                        Surface(color = Card, shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Bluetooth cihazlarını görmek ve bağlanmak için izin gerekiyor.", color = Sub, fontSize = 14.sp)
                                Button({
                                    if (Build.VERSION.SDK_INT >= 31) btPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                    Text("İzin Ver")
                                }
                            }
                        }
                    } else {
                        Surface(color = Card, shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Tablet Modu (Sunucu)", fontWeight = FontWeight.SemiBold)
                                        Text(btServerStatus, color = if (btServerEnabled) accentA else Sub, fontSize = 13.sp)
                                    }
                                    Switch(checked = btServerEnabled, onCheckedChange = {
                                        if (it) BtRemote.startServer(c) else BtRemote.stopServer()
                                    })
                                }
                                Text("Şarkıların bulunduğu tablette aç. Kulaklığın tablete bağlıyken telefondan yönetebilirsin.", color = Sub, fontSize = 12.sp)
                            }
                        }
                        Surface(color = Card, shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Telefon Modu (Kumanda)", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    if (!btConnected) {
                                        IconButton({ paired = BtRemote.pairedDevices(c) }, Modifier.size(32.dp)) {
                                            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                                        }
                                    }
                                }
                                if (btConnected) {
                                    Text("Bağlı: ${btDeviceName ?: "Tablet"}", color = accentA, fontSize = 14.sp)
                                    Button({ BtRemote.disconnect() }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                        Text("Bağlantıyı Kes")
                                    }
                                } else {
                                    if (btConnecting) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth())
                                        Text("Tablete bağlanılıyor...", color = Sub, fontSize = 13.sp)
                                    }
                                    btError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                                    if (paired.isEmpty()) {
                                        Text("Eşleşmiş cihaz yok. Önce Android Bluetooth ayarlarından tablet ile eşleştir.", color = Sub, fontSize = 13.sp)
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            paired.forEach { dev ->
                                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                                    .background(Base).clickable(enabled = !btConnecting) { BtRemote.connect(c, dev) }
                                                    .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Rounded.Devices, null, tint = accentA, modifier = Modifier.size(20.dp))
                                                    Spacer(Modifier.width(10.dp))
                                                    Text(dev.name ?: dev.address, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Icon(Icons.Rounded.ChevronRight, null, tint = Sub)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
