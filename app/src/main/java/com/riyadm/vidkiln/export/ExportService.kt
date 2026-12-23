package com.riyadm.vidkiln.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.riyadm.vidkiln.MainActivity
import com.riyadm.vidkiln.R
import com.riyadm.vidkiln.engine.Player
import com.riyadm.vidkiln.engine.gl.Hdr
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.uid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors

/** One finished or running export. */
data class Job(val id: String = uid(), val project: Project, val spec: ExportSpec, val name: String, val state: State = State.WAITING, val progress: Float = 0f, val started: Long = 0, val ended: Long = 0, val uri: String? = null, val error: String? = null, val bytes: Long = 0, val note: String? = null) {
    enum class State { WAITING, RUNNING, DONE, FAILED, CANCELLED }
    val active get() = state == State.WAITING || state == State.RUNNING
    /** Remaining seconds, once there is enough signal. */
    val left: Long? get() = if (state != State.RUNNING || progress < .03f) null else ((System.currentTimeMillis() - started) / progress * (1 - progress) / 1000).toLong()
}

/** Export queue. The service keeps running when the app is in the background or the screen is off. */
object Exports {
    val jobs = MutableStateFlow<List<Job>>(emptyList())
    fun add(c: Context, p: Project, s: ExportSpec) { jobs.update { it.filter { j -> j.active } + it.filter { j -> !j.active }.takeLast(8) + Job(project = p, spec = s, name = p.name) }; ContextCompat.startForegroundService(c, Intent(c, ExportService::class.java)) }
    fun cancel(id: String) = set(id) { if (it.active) it.copy(state = Job.State.CANCELLED, ended = System.currentTimeMillis()) else it }
    fun remove(id: String) = jobs.update { it.filter { j -> j.id != id || j.active } }
    fun set(id: String, f: (Job) -> Job) = jobs.update { l -> l.map { if (it.id == id) f(it) else it } }
    fun get(id: String) = jobs.value.find { it.id == id }
}

class ExportService : Service() {
    private val exec = Executors.newSingleThreadExecutor(); private var busy = false; private var wake: PowerManager.WakeLock? = null; @Volatile private var latest: Notification? = null
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == CANCEL) { i.getStringExtra("id")?.let { Exports.cancel(it) }; if (!busy) stopSelf(id); return START_NOT_STICKY }
        val n = latest ?: note(getString(R.string.app_name), "Preparing export", 0, null)
        // Each type has its own six hours a day on Android 15 and later, so the second one still works when the first is used up.
        for (t in if (Build.VERSION.SDK_INT >= 35) listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)) try { if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, t) else startForeground(1, n); break } catch (e: Exception) { Log.w("VidKiln", "foreground: ${e.message}") }
        begin(); return START_NOT_STICKY
    }
    /** Main thread only, like [busy], so a job added while the queue runs dry is never forgotten. */
    private fun begin() { if (busy || exec.isShutdown) return; busy = true; exec.execute { loop() } }
    override fun onDestroy() { exec.shutdown(); super.onDestroy() }
    override fun onTimeout(startId: Int, type: Int) { Exports.jobs.value.filter { it.active }.forEach { j -> Exports.set(j.id) { it.copy(state = Job.State.FAILED, error = "Android stopped this export after six hours") } }; stopSelf() }

    private fun loop() {
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vidkiln:export").apply { acquire(6 * 3600_000L) }
        temp().listFiles()?.forEach { it.delete() }; Player.rest()  // left behind when the app was killed during an export
        while (!exec.isShutdown) { val j = Exports.jobs.value.firstOrNull { it.state == Job.State.WAITING } ?: break; run(j) }
        wake?.let { if (it.isHeld) it.release() }; android.os.Handler(mainLooper).post { busy = false; latest = null; if (Exports.jobs.value.any { it.state == Job.State.WAITING }) begin() else { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } }
    }

    /** Not the cache: Android and the clean-up in settings may empty that while an export is still writing. */
    private fun temp() = File(noBackupFilesDir, "export").apply { mkdirs() }
    private fun run(j: Job) {
        Exports.set(j.id) { if (it.state == Job.State.WAITING) it.copy(state = Job.State.RUNNING, started = System.currentTimeMillis()) else it }; val tmp = File(temp(), "${j.id}.${j.spec.ext}"); var spec = j.spec; var note: String? = null; var last = 0L; var shown = -1
        val stop = { Exports.get(j.id)?.state != Job.State.RUNNING }
        val tick = { v: Float -> val now = System.currentTimeMillis(); if (now - last > 200) { last = now; Exports.set(j.id) { if (it.state == Job.State.RUNNING) it.copy(progress = v) else it }; val q = (v * 100).toInt(); if (q != shown) { shown = q; val n = note(j.name, "Exporting, $q%", q, j.id); latest = n; notify(1, n) } } }
        prefs().edit().putString("exporting", "${j.project.id}|${j.name}").commit()  // survives the app being killed
        try {
            if (stop()) throw Cancelled()  // cancelled while it was still waiting
            // Room for the working file and for its copy in the gallery, which exist side by side at the end.
            val need = spec.bytes(j.project) * 22 / 10 + 20_000_000; check(tmp.parentFile!!.usableSpace > need) { "Not enough free storage. This export needs about ${need / 1_000_000} MB." }
            while (true) try { Exporter(this, j.project, spec, tmp, tick, stop).run(); break } catch (c: Cancelled) { throw c } catch (e: Exception) {
                // Work down a list of safer settings before giving up.
                Log.e("VidKiln", "export failed with $spec", e); if (HOPELESS.any { it in e.message.orEmpty() }) throw e; val next = fallback(spec) ?: throw e; note = remark(j.project, j.spec, next); spec = next
            }
            val u = publish(this, tmp, "${clean(j.name)}_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())}.${spec.ext}", spec.mime); val size = tmp.length(); tmp.delete(); if (stop()) { runCatching { contentResolver.delete(u, null, null) }; throw Cancelled() }
            Exports.set(j.id) { it.copy(state = Job.State.DONE, progress = 1f, ended = System.currentTimeMillis(), uri = u.toString(), bytes = size, note = note) }; notify(j.id.hashCode(), done(j.name, "Saved to your gallery", u, spec.mime))
        } catch (e: Cancelled) { tmp.delete(); Exports.set(j.id) { if (it.active) it.copy(state = Job.State.CANCELLED, ended = System.currentTimeMillis()) else it } } catch (e: Throwable) { Log.e("VidKiln", "export", e); tmp.delete(); val m = reason(e); Exports.set(j.id) { if (it.active) it.copy(state = Job.State.FAILED, error = m, ended = System.currentTimeMillis()) else it }; notify(j.id.hashCode(), done(j.name, m, null, "")) }
        prefs().edit().remove("exporting").apply()
    }
    private fun prefs() = getSharedPreferences("vidkiln", MODE_PRIVATE)
    private fun reason(e: Throwable): String { val m = e.message.orEmpty(); return when { "ENOSPC" in m || "No space" in m -> "Storage is full. Free some space and export again."; e is OutOfMemoryError -> "This phone ran out of memory. Try a lower resolution."; m.isEmpty() -> "Something went wrong while encoding."; else -> m } }

    private val nm get() = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    private fun notify(id: Int, n: Notification) { runCatching { nm.notify(id, n) } }
    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("exports", true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun builder(): Notification.Builder { nm.createNotificationChannel(NotificationChannel("export", getString(R.string.export_channel), NotificationManager.IMPORTANCE_LOW)); return Notification.Builder(this, "export").setSmallIcon(R.drawable.ic_stat).setColor(0xFFFF5A2E.toInt()).setContentIntent(open()) }
    private fun note(t: String, s: String, p: Int, id: String?): Notification = builder().setContentTitle(t).setContentText(s).setOngoing(true).setOnlyAlertOnce(true).setProgress(100, p, p == 0).apply { if (id != null) addAction(Notification.Action.Builder(null, "Cancel", PendingIntent.getService(this@ExportService, id.hashCode(), Intent(this@ExportService, ExportService::class.java).setAction(CANCEL).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE)).build()) }.build()
    private fun done(t: String, s: String, u: Uri?, mime: String): Notification = builder().setContentTitle(t).setContentText(s).setAutoCancel(true).apply { if (u != null) setContentIntent(PendingIntent.getActivity(this@ExportService, u.hashCode(), Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), PendingIntent.FLAG_IMMUTABLE)) }.build()

    companion object {
        private const val CANCEL = "cancel"
        /** Failures that other encoder settings cannot cure, so repeating a long export would only waste time. */
        private val HOPELESS = listOf("could not be opened", "could not be decoded", "No space")
        /** The next safer settings after [s] failed, or null when there are none. */
        fun fallback(s: ExportSpec): ExportSpec? = when { s.format == "copy" -> s.copy(format = "mp4"); s.format == "webm" -> if (s.fine) s.copy(fine = false) else if (s.short > 720) s.copy(short = if (s.short > 1080) 1080 else 720, mbps = s.mbps * .6f) else null; s.format != "mp4" -> null; s.hdr.isNotEmpty() && !s.fine -> s.copy(hdr = "", fine = true); s.fine -> s.copy(fine = false); s.codec != "avc" -> s.copy(codec = "avc", mbps = s.mbps * 1.4f); s.fps > 30 -> s.copy(fps = 30); s.short > 720 -> s.copy(short = if (s.short > 1080) 1080 else 720, mbps = s.mbps * .6f); else -> null }
        private fun describe(s: ExportSpec) = "${s.short}p, ${s.fps} fps, ${if (s.format == "webm") "WebM" else s.codec.uppercase()}${if (s.hdr.isEmpty()) "" else " HDR"}"
        /** What to tell people when [now] is saved instead of what they [asked] for. Null while nothing they chose is lost. */
        fun remark(p: Project, asked: ExportSpec, now: ExportSpec): String? {
            val flat = now.hdr.isEmpty() && (asked.hdr.isNotEmpty() || asked.format == "copy" && Hdr.inProject(p))
            return if (asked.format == "copy") "This video could not be copied as it is, so it was encoded as ${describe(now)}${if (flat) " and its HDR colors were converted to standard range" else ""}." else if (now.hdr.isNotEmpty()) null else if (flat) "This phone could not save this video in HDR, so its colors were converted to standard range (${describe(now)})." else "This phone could not encode the chosen settings, so ${describe(now)} was used."
        }
        fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(60).ifEmpty { "VidKiln" }

        /** Moves a finished file into the shared gallery folders. */
        fun publish(c: Context, f: File, name: String, mime: String): Uri {
            // A folder picked in settings comes first. If it is gone, the gallery still gets the file.
            c.getSharedPreferences("vidkiln", Context.MODE_PRIVATE).getString("saveTree", null)?.let { t -> runCatching { val tree = Uri.parse(t); val u = checkNotNull(DocumentsContract.createDocument(c.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), mime, name)); try { c.contentResolver.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o, 1 shl 20) } } } catch (e: Exception) { runCatching { DocumentsContract.deleteDocument(c.contentResolver, u) }; throw e }; return u }.onFailure { Log.w("VidKiln", "export folder", it) } }
            val kind = mime.substringBefore('/'); val dir = when (kind) { "video" -> Environment.DIRECTORY_MOVIES; "image" -> Environment.DIRECTORY_PICTURES; "audio" -> Environment.DIRECTORY_MUSIC; else -> Environment.DIRECTORY_DOWNLOADS }
            if (Build.VERSION.SDK_INT >= 29) {
                val base = when (kind) { "video" -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY); "image" -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY); "audio" -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY); else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI }
                val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime); put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/VidKiln"); put(MediaStore.MediaColumns.IS_PENDING, 1) }; val u = checkNotNull(c.contentResolver.insert(base, v)) { "The gallery refused the file" }
                try { c.contentResolver.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o, 1 shl 20) } } } catch (e: Exception) { c.contentResolver.delete(u, null, null); throw e }; c.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null); return u
            }
            @Suppress("DEPRECATION") val d = File(Environment.getExternalStoragePublicDirectory(dir), "VidKiln"); val ok = c.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED && (d.isDirectory || d.mkdirs()); val out = File(if (ok) d else File(c.getExternalFilesDir(dir), "").apply { mkdirs() }, name); try { f.copyTo(out, true) } catch (e: Exception) { out.delete(); throw e }; MediaScannerConnection.scanFile(c, arrayOf(out.path), arrayOf(mime), null); return FileProvider.getUriForFile(c, "${c.packageName}.files", out)
        }
    }
}
