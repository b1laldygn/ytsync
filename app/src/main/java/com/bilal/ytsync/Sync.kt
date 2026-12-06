package com.bilal.ytsync

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.*
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.URL
import java.util.concurrent.TimeUnit

object Sync {
    fun prefs(c: Context) = c.getSharedPreferences("p", 0)
    private val wifi = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

    // Wifi (ölçüsüz ağ) varken saatte bir kontrol eder
    fun schedule(c: Context) {
        val r = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS).setConstraints(wifi).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, r)
    }

    fun cover(c: Context, id: String) = File(c.filesDir, "covers/$id.jpg")

    fun fetchCover(c: Context, id: String) {
        val f = cover(c, id)
        if (f.exists()) return
        f.parentFile?.mkdirs()
        try { URL("https://i.ytimg.com/vi/$id/hqdefault.jpg").openStream().use { i -> f.outputStream().use { i.copyTo(it) } } }
        catch (_: Exception) { f.delete() }
    }

    fun run(c: Context, log: (String) -> Unit): Int {
        val p = prefs(c)
        val url = p.getString("url", "") ?: ""
        val tree = p.getString("tree", null)
        if (url.isBlank() || tree == null) { log("Önce playlist linki ve klasör seç"); return 0 }
        p.edit().putString("url", url).commit()
        val yt = YoutubeDL.getInstance()
        yt.init(c)
        try { yt.updateYoutubeDL(c, YoutubeDL.UpdateChannel.STABLE) } catch (_: Exception) {}
        val ids = yt.execute(YoutubeDLRequest(url).apply {
            addOption("--flat-playlist"); addOption("--print", "id")
        }).out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val done = p.getStringSet("done", emptySet())!!.toMutableSet()
        val dir = DocumentFile.fromTreeUri(c, Uri.parse(tree))!!
        val tmp = File(c.cacheDir, "dl").apply { deleteRecursively(); mkdirs() }
        var n = 0
        val todo = ids.filter { it !in done }
        log("Playlistte ${ids.size} şarkı, ${todo.size} yeni")
        log("Kapaklar kontrol ediliyor")
        ids.forEach { fetchCover(c, it) }
        for (id in todo) {
            try {
                log("İniyor (${n + 1}/${todo.size}): $id")
                yt.execute(YoutubeDLRequest("https://www.youtube.com/watch?v=$id").apply {
                    addOption("-f", "ba[ext=m4a]/ba")
                    addOption("--no-playlist")
                    addOption("-o", "${tmp.path}/%(title).80s [%(id)s].%(ext)s")
                })
                for (f in tmp.listFiles() ?: emptyArray()) {
                    val mime = when (f.extension) { "m4a" -> "audio/mp4"; "webm" -> "audio/webm"; else -> "audio/*" }
                    val out = dir.createFile(mime, f.name) ?: continue
                    c.contentResolver.openOutputStream(out.uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
                    f.delete()
                }
                done.add(id); p.edit().putStringSet("done", done).apply(); n++
            } catch (e: Exception) { log("Hata $id: ${e.message}") }
        }
        log("Bitti: $n yeni şarkı indirildi")
        return n
    }
}

class SyncWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result = try { Sync.run(applicationContext) {}; Result.success() } catch (e: Exception) { Result.retry() }
}
