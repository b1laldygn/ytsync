package com.bilal.ytsync

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

data class RemoteSong(val index: Int, val id: String?, val title: String)

data class RemoteState(
    val cur: Int = -1,
    val playing: Boolean = false,
    val pos: Long = 0L,
    val dur: Long = 0L,
    val shuffle: Boolean = false,
    val repeat: Int = 0,
    val syncing: Boolean = false,
    val log: String = "",
    val vol: Int = 0,
    val maxVol: Int = 15,
    val queue: List<Int> = emptyList()
)

@SuppressLint("MissingPermission")
object BtRemote {
    private val APP_UUID: UUID = UUID.fromString("7a9c4b20-6f3e-4d1a-9b8c-1234567890ab")
    private const val SERVICE_NAME = "YTSyncRemote"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    // Server (Tablet) state
    private val _serverEnabled = MutableStateFlow(false)
    val serverEnabled = _serverEnabled.asStateFlow()

    private val _serverStatus = MutableStateFlow("Kapalı")
    val serverStatus = _serverStatus.asStateFlow()

    private val _localState = MutableStateFlow(RemoteState())
    val localState = _localState.asStateFlow()

    @Volatile
    private var shuffleEnabled = false

    private var appContext: Context? = null
    private var player: ExoPlayer? = null
    private var serverSocket: BluetoothServerSocket? = null
    private var serverClientSocket: BluetoothSocket? = null
    private var serverJob: Job? = null
    private var tickerJob: Job? = null
    private val serverWriteLock = Any()

    @Volatile
    private var serverSyncing = false

    @Volatile
    private var serverLog = ""

    // Client (Phone) state
    private val _clientConnected = MutableStateFlow(false)
    val clientConnected = _clientConnected.asStateFlow()

    private val _clientConnecting = MutableStateFlow(false)
    val clientConnecting = _clientConnecting.asStateFlow()

    private val _connectedDeviceName = MutableStateFlow<String?>(null)
    val connectedDeviceName = _connectedDeviceName.asStateFlow()

    private val _clientError = MutableStateFlow<String?>(null)
    val clientError = _clientError.asStateFlow()

    private val _remoteSongs = MutableStateFlow<List<RemoteSong>>(emptyList())
    val remoteSongs = _remoteSongs.asStateFlow()

    private val _remoteState = MutableStateFlow(RemoteState())
    val remoteState = _remoteState.asStateFlow()

    private var clientSocket: BluetoothSocket? = null
    private var clientJob: Job? = null
    private val clientWriteLock = Any()

    fun hasBtPermission(c: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(c, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun adapter(c: Context): BluetoothAdapter? =
        (c.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun pairedDevices(c: Context): List<BluetoothDevice> {
        if (!hasBtPermission(c)) return emptyList()
        val ad = adapter(c) ?: return emptyList()
        if (!ad.isEnabled) return emptyList()
        return try {
            ad.bondedDevices?.sortedBy { it.name ?: it.address } ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = broadcastState()
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = broadcastState()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = broadcastState()
        override fun onRepeatModeChanged(repeatMode: Int) = broadcastState()
        override fun onPlaybackStateChanged(playbackState: Int) = broadcastState()
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = broadcastState()
    }

    fun attachPlayer(c: Context, p: ExoPlayer) {
        appContext = c.applicationContext
        player?.removeListener(playerListener)
        player = p
        p.shuffleModeEnabled = false
        p.addListener(playerListener)
        broadcastState()
        if (Sync.prefs(c).getBoolean("bt_server", false) && hasBtPermission(c)) {
            startServer(c)
        }
    }

    fun detachPlayer() {
        player?.removeListener(playerListener)
        player = null
        stopServer(persist = false)
    }

    fun startServer(c: Context) {
        appContext = c.applicationContext
        if (!hasBtPermission(c)) {
            _serverStatus.value = "Bluetooth izni gerekli"
            return
        }
        val ad = adapter(c)
        if (ad == null || !ad.isEnabled) {
            _serverStatus.value = "Bluetooth kapalı"
            return
        }
        if (_serverEnabled.value && serverJob?.isActive == true) return

        Sync.prefs(c).edit().putBoolean("bt_server", true).apply()
        _serverEnabled.value = true
        _serverStatus.value = "Bağlantı bekleniyor..."

        serverJob?.cancel()
        serverJob = scope.launch {
            try {
                serverSocket = ad.listenUsingRfcommWithServiceRecord(SERVICE_NAME, APP_UUID)
            } catch (e: Exception) {
                _serverStatus.value = "Sunucu başlatılamadı: ${e.message}"
                _serverEnabled.value = false
                return@launch
            }

            while (isActive && _serverEnabled.value) {
                val sock = try {
                    serverSocket?.accept()
                } catch (_: Exception) {
                    null
                } ?: break

                try { serverClientSocket?.close() } catch (_: Exception) {}
                serverClientSocket = sock
                val name = try { sock.remoteDevice.name ?: sock.remoteDevice.address } catch (_: Exception) { "Telefon" }
                _serverStatus.value = "Bağlı: $name"

                sendServerSongs(c, sock)
                broadcastState()

                tickerJob?.cancel()
                tickerJob = scope.launch {
                    while (isActive && serverClientSocket === sock) {
                        delay(1000)
                        broadcastState()
                    }
                }

                try {
                    val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
                    while (isActive && _serverEnabled.value) {
                        val line = reader.readLine() ?: break
                        handleCommand(c, line)
                    }
                } catch (_: Exception) {
                } finally {
                    tickerJob?.cancel()
                    try { sock.close() } catch (_: Exception) {}
                    if (serverClientSocket === sock) serverClientSocket = null
                    if (_serverEnabled.value) _serverStatus.value = "Bağlantı bekleniyor..."
                }
            }
        }
    }

    fun stopServer(persist: Boolean = true) {
        if (persist) {
            appContext?.let { Sync.prefs(it).edit().putBoolean("bt_server", false).apply() }
        }
        _serverEnabled.value = false
        _serverStatus.value = "Kapalı"
        tickerJob?.cancel()
        serverJob?.cancel()
        try { serverClientSocket?.close() } catch (_: Exception) {}
        try { serverSocket?.close() } catch (_: Exception) {}
        serverClientSocket = null
        serverSocket = null
    }

    fun notifyLocalPlaylistChanged() {
        val c = appContext ?: return
        val sock = serverClientSocket ?: return
        scope.launch { sendServerSongs(c, sock) }
    }

    private fun loadAudioFiles(c: Context): List<DocumentFile> {
        val tree = Sync.prefs(c).getString("tree", null) ?: return emptyList()
        return DocumentFile.fromTreeUri(c, Uri.parse(tree))?.listFiles()
            ?.filter { it.type?.startsWith("audio") == true }
            ?.sortedBy { it.name } ?: emptyList()
    }

    private fun songTitle(f: DocumentFile) = (f.name ?: "").substringBeforeLast(" [").substringBeforeLast(".")
    private fun songId(f: DocumentFile) = Regex("\\[([A-Za-z0-9_-]{11})\\]\\.[A-Za-z0-9]+$").find(f.name ?: "")?.groupValues?.get(1)

    private fun sendServerSongs(c: Context, sock: BluetoothSocket) {
        val files = loadAudioFiles(c)
        val arr = JSONArray()
        files.forEachIndexed { idx, f ->
            arr.put(JSONObject().apply {
                put("index", idx)
                put("id", songId(f) ?: JSONObject.NULL)
                put("title", songTitle(f))
            })
        }
        val msg = JSONObject().apply {
            put("type", "songs")
            put("items", arr)
        }
        writeJsonLine(sock, serverWriteLock, msg)
    }

    fun getUpcomingQueue(p: Player): List<Int> {
        val count = p.mediaItemCount
        if (count <= 1) return emptyList()
        val curExo = p.currentMediaItemIndex
        if (curExo !in 0 until count) return emptyList()
        val res = ArrayList<Int>(count - curExo - 1)
        for (i in (curExo + 1) until count) {
            p.getMediaItemAt(i).mediaId.toIntOrNull()?.let { res.add(it) }
        }
        return res
    }

    fun playLocalIndex(c: Context, index: Int) {
        val files = loadAudioFiles(c)
        if (index !in files.indices) return
        main.post {
            val p = player ?: return@post
            p.shuffleModeEnabled = false
            if (p.mediaItemCount != files.size) {
                val items = files.mapIndexed { idx, f ->
                    MediaItem.Builder().setMediaId(idx.toString()).setUri(f.uri)
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(songTitle(f)).build())
                        .build()
                }
                if (shuffleEnabled) {
                    val rest = items.filterIndexed { i, _ -> i != index }.shuffled()
                    p.setMediaItems(listOf(items[index]) + rest, 0, 0L)
                } else {
                    p.setMediaItems(items, index, 0L)
                }
            } else {
                var targetExo = -1
                for (i in 0 until p.mediaItemCount) {
                    if (p.getMediaItemAt(i).mediaId == index.toString()) {
                        targetExo = i
                        break
                    }
                }
                if (targetExo >= 0) p.seekTo(targetExo, 0L)
                else {
                    val items = files.mapIndexed { idx, f ->
                        MediaItem.Builder().setMediaId(idx.toString()).setUri(f.uri)
                            .setMediaMetadata(MediaMetadata.Builder().setTitle(songTitle(f)).build())
                            .build()
                    }
                    p.setMediaItems(items, index, 0L)
                }
            }
            p.prepare()
            p.play()
            broadcastState()
        }
    }

    fun toggleLocalShuffle() {
        main.post {
            val p = player ?: return@post
            shuffleEnabled = !shuffleEnabled
            p.shuffleModeEnabled = false
            val count = p.mediaItemCount
            if (count > 1) {
                val curExo = p.currentMediaItemIndex.coerceAtLeast(0)
                if (curExo > 0) p.moveMediaItem(curExo, 0)
                val rest = (1 until count).map { p.getMediaItemAt(it) }
                val nextItems = if (shuffleEnabled) rest.shuffled()
                else rest.sortedBy { it.mediaId.toIntOrNull() ?: 0 }
                p.removeMediaItems(1, count)
                p.addMediaItems(nextItems)
            }
            broadcastState()
        }
    }

    fun moveLocalQueueItem(fromQueuePos: Int, toQueuePos: Int) {
        main.post {
            val p = player ?: return@post
            val curExo = p.currentMediaItemIndex
            if (curExo < 0) return@post
            val fromExo = curExo + 1 + fromQueuePos
            val toExo = curExo + 1 + toQueuePos
            if (fromExo in (curExo + 1) until p.mediaItemCount &&
                toExo in (curExo + 1) until p.mediaItemCount &&
                fromExo != toExo
            ) {
                p.moveMediaItem(fromExo, toExo)
                broadcastState()
            }
        }
    }

    private fun broadcastState() {
        val p = player ?: return
        val c = appContext ?: return
        main.post {
            val queue = getUpcomingQueue(p)
            val cur = if (p.mediaItemCount > 0) (p.currentMediaItem?.mediaId?.toIntOrNull() ?: p.currentMediaItemIndex) else -1
            val playing = p.isPlaying
            val pos = p.currentPosition.coerceAtLeast(0L)
            val dur = p.duration.coerceAtLeast(0L)
            val shuffle = shuffleEnabled
            val repeat = p.repeatMode
            val am = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val vol = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
            val maxVol = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15

            _localState.value = RemoteState(
                cur = cur,
                playing = playing,
                pos = pos,
                dur = dur,
                shuffle = shuffle,
                repeat = repeat,
                syncing = serverSyncing,
                log = serverLog,
                vol = vol,
                maxVol = maxVol,
                queue = queue
            )

            val sock = serverClientSocket ?: return@post
            scope.launch {
                val qArr = JSONArray()
                queue.forEach { qArr.put(it) }
                val msg = JSONObject().apply {
                    put("type", "state")
                    put("cur", cur)
                    put("playing", playing)
                    put("pos", pos)
                    put("dur", dur)
                    put("shuffle", shuffle)
                    put("repeat", repeat)
                    put("syncing", serverSyncing)
                    put("log", serverLog)
                    put("vol", vol)
                    put("maxVol", maxVol)
                    put("queue", qArr)
                }
                writeJsonLine(sock, serverWriteLock, msg)
            }
        }
    }

    private fun handleCommand(c: Context, line: String) {
        val json = try { JSONObject(line) } catch (_: Exception) { return }
        val cmd = json.optString("type")
        when (cmd) {
            "play_index" -> {
                val index = json.optInt("index", -1)
                if (index >= 0) playLocalIndex(c, index)
            }
            "toggle" -> main.post {
                player?.let { if (it.isPlaying) it.pause() else it.play() }
            }
            "play" -> main.post { player?.play() }
            "pause" -> main.post { player?.pause() }
            "next" -> main.post { player?.seekToNextMediaItem() }
            "prev" -> main.post { player?.seekToPreviousMediaItem() }
            "seek" -> {
                val pos = json.optLong("pos", 0L)
                main.post { player?.seekTo(pos) }
            }
            "shuffle" -> toggleLocalShuffle()
            "repeat" -> main.post {
                player?.let { it.repeatMode = when (it.repeatMode) { 0 -> 2; 2 -> 1; else -> 0 } }
            }
            "move_queue" -> {
                val from = json.optInt("from", -1)
                val to = json.optInt("to", -1)
                moveLocalQueueItem(from, to)
            }
            "set_vol" -> {
                val vol = json.optInt("vol", -1)
                if (vol >= 0) {
                    val am = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    am?.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
                    broadcastState()
                }
            }
            "refresh" -> {
                serverClientSocket?.let { sendServerSongs(c, it) }
                broadcastState()
            }
            "sync" -> {
                if (serverSyncing) return
                serverSyncing = true
                serverLog = "Eşitleniyor..."
                broadcastState()
                scope.launch {
                    runCatching {
                        Sync.run(c) { msg ->
                            serverLog = msg
                            broadcastState()
                        }
                    }.onFailure {
                        serverLog = "Hata: ${it.message}"
                    }
                    serverSyncing = false
                    serverClientSocket?.let { sendServerSongs(c, it) }
                    broadcastState()
                }
            }
        }
    }

    // --- Client (Phone) methods ---

    fun connect(c: Context, device: BluetoothDevice) {
        if (!hasBtPermission(c)) {
            _clientError.value = "Bluetooth izni gerekli"
            return
        }
        val ad = adapter(c)
        if (ad == null || !ad.isEnabled) {
            _clientError.value = "Bluetooth kapalı"
            return
        }
        disconnect()
        _clientConnecting.value = true
        _clientError.value = null

        clientJob = scope.launch {
            var sock: BluetoothSocket? = null
            try {
                try { ad.cancelDiscovery() } catch (_: Exception) {}
                sock = device.createRfcommSocketToServiceRecord(APP_UUID)
                sock.connect()
                clientSocket = sock
                _clientConnecting.value = false
                _clientConnected.value = true
                _connectedDeviceName.value = try { device.name ?: device.address } catch (_: Exception) { "Tablet" }

                val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
                while (isActive) {
                    val line = reader.readLine() ?: break
                    handleServerMessage(line)
                }
            } catch (e: Exception) {
                if (!_clientConnected.value) {
                    _clientError.value = "Bağlanamadı: tablette 'Uzaktan Kontrole İzin Ver' açık olmalı"
                }
            } finally {
                _clientConnecting.value = false
                _clientConnected.value = false
                _connectedDeviceName.value = null
                try { sock?.close() } catch (_: Exception) {}
                if (clientSocket === sock) clientSocket = null
            }
        }
    }

    fun disconnect() {
        clientJob?.cancel()
        try { clientSocket?.close() } catch (_: Exception) {}
        clientSocket = null
        _clientConnecting.value = false
        _clientConnected.value = false
        _connectedDeviceName.value = null
        _remoteSongs.value = emptyList()
        _remoteState.value = RemoteState()
    }

    fun sendCommand(type: String, extras: JSONObject.() -> Unit = {}) {
        val sock = clientSocket ?: return
        val msg = JSONObject().apply {
            put("type", type)
            extras()
        }
        scope.launch {
            val ok = writeJsonLine(sock, clientWriteLock, msg)
            if (!ok) disconnect()
        }
    }

    private fun handleServerMessage(line: String) {
        val json = try { JSONObject(line) } catch (_: Exception) { return }
        when (json.optString("type")) {
            "songs" -> {
                val arr = json.optJSONArray("items") ?: return
                val list = ArrayList<RemoteSong>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val idVal = if (o.isNull("id")) null else o.optString("id")
                    list.add(RemoteSong(o.optInt("index", i), idVal, o.optString("title")))
                }
                _remoteSongs.value = list
            }
            "state" -> {
                val qArr = json.optJSONArray("queue")
                val qList = if (qArr != null) {
                    List(qArr.length()) { idx -> qArr.optInt(idx) }
                } else emptyList()
                _remoteState.value = RemoteState(
                    cur = json.optInt("cur", -1),
                    playing = json.optBoolean("playing", false),
                    pos = json.optLong("pos", 0L),
                    dur = json.optLong("dur", 0L),
                    shuffle = json.optBoolean("shuffle", false),
                    repeat = json.optInt("repeat", 0),
                    syncing = json.optBoolean("syncing", false),
                    log = json.optString("log", ""),
                    vol = json.optInt("vol", 0),
                    maxVol = json.optInt("maxVol", 15),
                    queue = qList
                )
            }
        }
    }

    private fun writeJsonLine(sock: BluetoothSocket, lock: Any, json: JSONObject): Boolean {
        return synchronized(lock) {
            try {
                val w = OutputStreamWriter(sock.outputStream, Charsets.UTF_8)
                w.write(json.toString())
                w.write("\n")
                w.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
