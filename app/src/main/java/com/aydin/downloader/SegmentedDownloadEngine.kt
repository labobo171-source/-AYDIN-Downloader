package com.aydin.downloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Range-aware downloader. Parallel segments are used only when the server
 * advertises byte ranges and provides a stable content length.
 */
data class EngineDownload(
    val id: String,
    val url: String,
    val fileName: String,
    val downloaded: Long = 0,
    val total: Long = -1,
    val state: String = "queued",
    val speedBytesPerSecond: Long = 0,
    val outputUri: String? = null,
    val error: String? = null
) {
    val progress: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
}

object SegmentedDownloadEngine {
    private const val SEGMENTS = 4
    private val queue = Executors.newFixedThreadPool(2)
    private val workers = Executors.newCachedThreadPool()
    private val tasks = ConcurrentHashMap<String, EngineDownload>()
    private val paused = ConcurrentHashMap.newKeySet<String>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val contexts = ConcurrentHashMap<String, Context>()
    private val limits = ConcurrentHashMap<String, Long>()
    private val transferred = ConcurrentHashMap<String, AtomicLong>()
    private val rateLocks = ConcurrentHashMap<String, Any>()
    private val rateBytes = ConcurrentHashMap<String, AtomicLong>()
    private val rateStarted = ConcurrentHashMap<String, Long>()
    private val mutableItems = MutableStateFlow<List<EngineDownload>>(emptyList())
    val items: StateFlow<List<EngineDownload>> = mutableItems

    @Synchronized private fun publish() {
        val snapshot = tasks.values.sortedByDescending { it.id }.toList()
        mutableItems.value = snapshot
        snapshot.forEach { item ->
            contexts[item.id]?.let { context ->
                DownloadNotifications.update(context, item)
            }
        }
    }

    fun enqueue(context: Context, rawUrl: String, requestedName: String? = null): String? {
        val uri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return null
        if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank()) return null
        val id = System.currentTimeMillis().toString() + "-" + (tasks.size + 1)
        val guessed = requestedName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "aydin-download.bin"
        val safeName = guessed.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._ -]"), "_").take(120)
        tasks[id] = EngineDownload(id, uri.toString(), safeName)
        contexts[id] = context.applicationContext
        publish()
        queue.execute { runTask(id) }
        return id
    }

    fun pause(id: String) { paused.add(id); tasks[id]?.let { tasks[id] = it.copy(state = "paused") }; publish() }
    fun resume(id: String) {
        if (tasks[id] == null) return
        paused.remove(id)
        if (tasks[id]?.state == "paused") {
            tasks[id]?.let { tasks[id] = it.copy(state = "running", error = null) }
            publish()
        }
    }
    fun cancel(id: String) {
        cancelled.add(id); paused.remove(id)
        tasks[id]?.let { item ->
            contexts[id]?.cacheDir?.resolve("aydin-$id.part")?.delete()
            tasks[id] = item.copy(state = "cancelled")
        }
        publish()
    }
    fun setSpeedLimit(id: String, bytesPerSecond: Long) {
        if (bytesPerSecond <= 0) limits.remove(id) else limits[id] = bytesPerSecond
        rateBytes[id] = AtomicLong(0)
        rateStarted[id] = System.nanoTime()
    }

    private fun throttle(id: String, bytes: Int) {
        val cap = limits[id] ?: return
        val lock = rateLocks.computeIfAbsent(id) { Any() }
        synchronized(lock) {
            val total = rateBytes.computeIfAbsent(id) { AtomicLong(0) }.addAndGet(bytes.toLong())
            val started = rateStarted.computeIfAbsent(id) { System.nanoTime() }
            val elapsed = System.nanoTime() - started
            val expected = total * 1_000_000_000L / cap
            val waitMs = (expected - elapsed) / 1_000_000L
            if (waitMs > 0) Thread.sleep(waitMs.coerceAtMost(1000L))
        }
    }

    private fun awaitActive(id: String) {
        while (paused.contains(id) && !cancelled.contains(id)) Thread.sleep(200)
        if (cancelled.contains(id)) throw InterruptedException("Cancelled")
    }

    private fun connection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000; readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "AYDIN Downloader/2.0")
        }

    private fun runTask(id: String) {
        val initial = tasks[id] ?: return
        if (initial.state == "completed" || initial.state == "cancelled") return
        try {
            awaitActive(id)
            tasks[id] = initial.copy(state = "checking", error = null); publish()
            val probe = connection(initial.url)
            probe.requestMethod = "HEAD"
            val length = probe.contentLengthLong
            val advertisedRanges = probe.getHeaderField("Accept-Ranges")?.equals("bytes", true) == true
            val finalUrl = probe.url.toString()
            probe.disconnect()
            val context = contexts[id] ?: return
            val temp = context.cacheDir.resolve("aydin-$id.part")
            if (length > 0) RandomAccessFile(temp, "rw").use { it.setLength(length) }
            val rangeProbe = connection(finalUrl).apply { setRequestProperty("Range", "bytes=0-0") }
            val rangeCode = runCatching { rangeProbe.responseCode }.getOrDefault(500)
            runCatching { rangeProbe.inputStream.close() }
            rangeProbe.disconnect()
            val supportsRanges = advertisedRanges && rangeCode == HttpURLConnection.HTTP_PARTIAL
            transferred[id] = AtomicLong(0)
            tasks[id] = initial.copy(url = finalUrl, total = length, state = "running"); publish()
            if (supportsRanges && length > SEGMENTS * 256L * 1024L) {
                val jobs = (0 until SEGMENTS).map { part ->
                    workers.submit {
                        val start = length * part / SEGMENTS
                        val end = length * (part + 1) / SEGMENTS - 1
                        downloadRange(id, finalUrl, temp, start, end)
                    }
                }
                jobs.forEach { it.get() }
            } else {
                downloadRange(id, finalUrl, temp, 0, if (length > 0) length - 1 else -1)
            }
            awaitActive(id)
            if (cancelled.contains(id)) throw InterruptedException("Cancelled")
            val output = publishFile(context, temp, initial.fileName)
            tasks[id]?.let { tasks[id] = it.copy(state = "completed", outputUri = output.toString(), speedBytesPerSecond = 0) }
            publish()
            temp.delete()
        } catch (_: InterruptedException) {
            tasks[id]?.let { if (cancelled.contains(id)) it.copy(state = "cancelled") else it.copy(state = "paused") }?.also { tasks[id] = it }
            publish()
        } catch (e: Exception) {
            tasks[id]?.let { tasks[id] = it.copy(state = "failed", error = e.message ?: "Network error", speedBytesPerSecond = 0) }
            publish()
        }
    }

    private fun downloadRange(id: String, url: String, file: java.io.File, start: Long, end: Long) {
        val conn = connection(url)
        if (end >= start && end >= 0) conn.setRequestProperty("Range", "bytes=$start-$end")
        val code = conn.responseCode
        if (start > 0 && code != HttpURLConnection.HTTP_PARTIAL) {
            conn.disconnect()
            throw IllegalStateException("Server refused byte-range requests")
        }
        val buffer = ByteArray(64 * 1024)
        var position = start
        var lastUpdate = System.currentTimeMillis()
        val speedWindow = AtomicLong(0)
        val totalCounter = transferred.computeIfAbsent(id) { AtomicLong(0) }
        conn.inputStream.use { input ->
            RandomAccessFile(file, "rw").use { output ->
                output.seek(start)
                while (true) {
                    awaitActive(id)
                    val read = input.read(buffer)
                    if (read < 0) break
                    throttle(id, read)
                    output.write(buffer, 0, read)
                    position += read
                    val current = tasks[id] ?: continue
                    val totalDone = totalCounter.addAndGet(read.toLong())
                    val now = System.currentTimeMillis()
                    speedWindow.addAndGet(read.toLong())
                    if (now - lastUpdate >= 700) {
                        val delta = speedWindow.getAndSet(0)
                        tasks[id] = current.copy(downloaded = totalDone, speedBytesPerSecond = delta * 1000L / max(1L, now - lastUpdate), state = "running")
                        publish(); lastUpdate = now
                    }
                    if (end >= 0 && position > end) break
                }
            }
        }
        conn.disconnect()
        val latest = tasks[id]
        if (latest != null) {
            val bytes = transferred[id]?.get() ?: latest.downloaded
            tasks[id] = latest.copy(downloaded = bytes)
            publish()
        }
    }

    private fun publishFile(context: Context, source: java.io.File, name: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AYDIN")
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Cannot create output file")
        try {
            resolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
                ?: throw IllegalStateException("Cannot write output file")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
