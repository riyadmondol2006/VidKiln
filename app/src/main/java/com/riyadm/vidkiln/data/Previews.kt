package com.riyadm.vidkiln.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import com.riyadm.vidkiln.engine.audio.AudioReader
import com.riyadm.vidkiln.engine.media.Images
import com.riyadm.vidkiln.model.Src
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

/** Timeline thumbnails and waveforms, produced off the main thread. [version] ticks when something new is ready. */
class Previews(private val ctx: Context) {
    val version = MutableStateFlow(0)
    private val lifo = object : LinkedBlockingDeque<Runnable>() { override fun offer(e: Runnable) = super.offerFirst(e) }
    private val exec = ThreadPoolExecutor(2, 2, 5, TimeUnit.SECONDS, lifo).apply { allowCoreThreadTimeOut(true) }
    private val waveExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 12).toInt()) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount / 1024 }
    private val busy = ConcurrentHashMap.newKeySet<String>(); private val failed = ConcurrentHashMap.newKeySet<String>(); private val waves = ConcurrentHashMap<String, FloatArray>()
    private val open = ConcurrentHashMap<String, MediaMetadataRetriever>()

    fun thumb(s: Src, t: Long): Bitmap? {
        val bucket = if (s.video) (t / 1_000_000).coerceAtLeast(0) else 0; val k = "${s.uri}@$bucket"; cache.get(k)?.let { return it }
        if (k !in failed && busy.add(k)) runCatching { exec.execute { val b = if (!s.video) runCatching { Images.load(ctx, s.uri, 240) }.getOrNull() else listOfNotNull(s.proxy, s.uri, s.uri).firstNotNullOfOrNull { u -> runCatching { grab(u, bucket * 1_000_000) }.getOrNull() } /* Again, as the other worker may have closed the file. */; if (b != null) cache.put(k, b) else failed += k; busy -= k; tick() } }
        return cache.get("${s.uri}@${bucket - 1}") ?: cache.get("${s.uri}@0")
    }
    private fun grab(uri: String, t: Long): Bitmap? {
        val r = open.getOrPut(uri) { if (open.size > 5) { open.keys.firstOrNull()?.let { x -> open.remove(x)?.let { o -> synchronized(o) { runCatching { o.release() } } } } }; MediaMetadataRetriever().apply { if (uri.startsWith("/")) setDataSource(uri) else if (uri.startsWith("asset:")) ctx.assets.openFd(uri.drop(6)).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) } else setDataSource(ctx, Uri.parse(uri)) } }
        return synchronized(r) { if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160) else r.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { b -> val k = 160f / max(b.width, b.height); Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true) } }
    }

    /** Closes video files. An open one keeps its storage in use even after the project is deleted. */
    fun close() = open.keys.toList().forEach { k -> open.remove(k)?.let { o -> synchronized(o) { runCatching { o.release() } } } }
    private fun tick() = version.update { it + 1 }

    private val fills = ConcurrentHashMap<String, Bitmap>()
    fun fill(id: String): Bitmap? = fills[id]
    fun putFill(id: String, b: Bitmap) { fills[id] = b; tick() }

    /** Peak levels, [PPS] per second of source. */
    fun wave(s: Src): FloatArray? {
        if (!s.audio) return null; waves[s.uri]?.let { return it }; val k = "w:${s.uri}"
        if (k !in failed && busy.add(k)) waveExec.execute {
            val f = File(File(ctx.cacheDir, "waves").apply { mkdirs() }, "${s.uri.hashCode().toUInt().toString(36)}_${s.size}_${s.dur}"); val r = runCatching {
                if (f.exists()) { val b = f.readBytes(); FloatArray(b.size) { (b[it].toInt() and 255) / 255f } } else {
                    val o = ArrayList<Float>((s.dur / 1_000_000 * PPS + 8).toInt()); var pk = 0f; var n = 0; val step = 48000 / PPS; AudioReader.scan(ctx, s.uri) { b, c -> for (i in 0 until c) { pk = max(pk, max(abs(b[i * 2]), abs(b[i * 2 + 1]))); if (++n == step) { o += pk; pk = 0f; n = 0 } }; true }; val a = o.toFloatArray(); val t = File(f.path + ".tmp"); t.writeBytes(ByteArray(a.size) { (a[it].coerceIn(0f, 1f) * 255).toInt().toByte() }); t.renameTo(f); a } }.getOrNull()
            if (r != null) waves[s.uri] = r else failed += k; busy -= k; tick()
        }
        return null
    }
    fun retry() { failed.clear(); tick() }
    fun clear() { close(); cache.evictAll(); waves.clear(); File(ctx.cacheDir, "waves").deleteRecursively(); retry() }
    companion object { const val PPS = 50 }
}
