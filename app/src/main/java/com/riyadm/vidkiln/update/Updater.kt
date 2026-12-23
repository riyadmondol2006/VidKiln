package com.riyadm.vidkiln.update

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.riyadm.vidkiln.BuildConfig
import com.riyadm.vidkiln.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data class Available(val r: Release) : UpdateState
    data class Downloading(val r: Release, val progress: Float) : UpdateState
    /** Downloaded and checked. Installing closes the app, so that waits for a tap or an open update sheet. */
    data class Ready(val r: Release) : UpdateState
    data class Installing(val r: Release) : UpdateState
    /** Android wants the person to allow installs from VidKiln first. */
    data class NeedsPermission(val r: Release) : UpdateState
    /** [r] is null when the check itself failed. */
    data class Failed(val message: String, val r: Release?) : UpdateState
}
/** The version a state is about, if any. */
val UpdateState.release: Release? get() = when (this) { is UpdateState.Available -> r; is UpdateState.Downloading -> r; is UpdateState.Ready -> r; is UpdateState.Installing -> r; is UpdateState.NeedsPermission -> r; is UpdateState.Failed -> r; else -> null }

/**
 * Updates from the GitHub releases of this project. It is the only thing in VidKiln that uses the network.
 *
 * The check reads one small file, `update.json`, from the newest release. The APK is fetched only when the person asks for it, and is installed
 * only if its checksum, package, version and signing certificate are right. Android then shows its own confirmation.
 */
class Updater(c: Context, private val prefs: Prefs, private val base: String = BuildConfig.UPDATE_URL, private val current: Long = BuildConfig.VERSION_CODE.toLong(), private val abis: List<String> = Build.SUPPORTED_ABIS.toList()) {
    private val ctx = c.applicationContext; private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); private val dir = File(ctx.cacheDir, "updates")
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle); val state: StateFlow<UpdateState> = _state
    private var work: Job? = null; @Volatile private var live: HttpURLConnection? = null; private var session = -1; private var listening = false

    /** Runs [f] after whatever ran before has really stopped, so two downloads never write to one file. */
    private fun next(f: suspend () -> Unit) { val old = work; work = scope.launch { old?.join(); f() } }
    private fun halt() { val h = live; work?.cancel(); if (h != null) scope.launch(Dispatchers.IO) { h.disconnect() } }

    /** Once a day when the app opens, if the setting is on. Quiet when there is nothing to say. An update that was already started is picked up at once, because Android may restart the app when installs are allowed. */
    fun auto(now: Long = System.currentTimeMillis()) { if (_state.value != UpdateState.Idle || work?.isActive == true) return; if (prefs.updates && now - prefs.updateCheck !in 0..DAY || !dir.list().isNullOrEmpty()) check(false, now) }

    fun check(asked: Boolean = true, now: Long = System.currentTimeMillis()) {
        if (work?.isActive == true || _state.value.let { it is UpdateState.Ready || it is UpdateState.Installing }) return
        next {
            _state.value = UpdateState.Checking
            _state.value = try {
                val r = withContext(Dispatchers.IO) { val h = open("$base/latest/download/update.json"); val t = try { if (h.responseCode != 200) throw IOException("HTTP ${h.responseCode}"); h.inputStream.use { it.upTo(MAX_JSON) }.decodeToString() } finally { live = null; h.disconnect() }; Release.parse(t, current, Build.VERSION.SDK_INT, abis) }
                prefs.updateCheck = now
                if (r == null) { withContext(Dispatchers.IO) { dir.deleteRecursively() }; if (asked) UpdateState.Current else UpdateState.Idle } else if (!asked && prefs.updateSkip == r.code && now - prefs.updateSkipAt in 0..3 * DAY) UpdateState.Idle else UpdateState.Available(r)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "update check: $e"); prefs.updateCheck = now - DAY + RETRY; if (asked) UpdateState.Failed(if (e is UnknownHostException) OFFLINE else "The update check did not work. Try again later.", null) else UpdateState.Idle }
        }
    }

    /** Hides this version for three days. */
    fun later() { _state.value.release?.let { prefs.updateSkip = it.code; prefs.updateSkipAt = System.currentTimeMillis() }; halt(); scope.launch(Dispatchers.IO) { dir.deleteRecursively() }; _state.value = UpdateState.Idle }
    fun cancel() { val r = _state.value.release ?: return; halt(); _state.value = UpdateState.Available(r) }

    fun download() {
        val r = _state.value.release ?: return; if (work?.isActive == true) return
        _state.value = UpdateState.Downloading(r, 0f)
        next {
            _state.value = try { fetch(r) { _state.value = UpdateState.Downloading(r, it) }; UpdateState.Ready(r) }
            catch (e: CancellationException) { throw e } catch (e: Bad) { file(r).delete(); part(r).delete(); Log.w(TAG, "update refused: ${e.message}"); UpdateState.Failed("The downloaded file is not a genuine VidKiln update, so it was deleted.", r) }
            catch (e: Exception) { Log.w(TAG, "update download: $e"); UpdateState.Failed(when { e is UnknownHostException -> OFFLINE; dir.usableSpace < r.size -> "There is not enough free storage for the update."; else -> "The download stopped. Try again to continue where it left off." }, r) }
        }
    }

    private class Bad(m: String) : Exception(m)
    private fun file(r: Release) = File(dir, r.file); private fun part(r: Release) = File(dir, "${r.sha256}.part")

    private fun open(url: String, from: Long = 0): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000; setRequestProperty("User-Agent", "VidKiln"); setRequestProperty("Accept-Encoding", "identity"); useCaches = false; if (from > 0) setRequestProperty("Range", "bytes=$from-"); live = this }

    /** Continues a download that was cut off. The checksum covers the whole file either way. */
    private suspend fun fetch(r: Release, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val out = file(r); if (out.length() == r.size && runCatching { verify(out, r) }.isSuccess) return@withContext
        dir.mkdirs(); val p = part(r); dir.listFiles()?.forEach { if (it != p) it.delete() }; if (p.length() > r.size) p.delete(); if (dir.usableSpace < (r.size - p.length()) + r.size + SPARE) throw IOException("No space")
        if (p.length() < r.size) { val h = open("$base/download/v${r.name}/${r.file}", p.length())
            try { val code = h.responseCode; val more = code == 206; if (code != 200 && !more) throw IOException("HTTP $code"); var n = if (more) p.length() else 0L; var told = -1
                h.inputStream.use { i -> FileOutputStream(p, more).use { o -> val b = ByteArray(1 shl 16); while (true) { val k = i.read(b); ensureActive(); if (k < 0) break; n += k; if (n > r.size) throw Bad("too long"); o.write(b, 0, k); val pc = (n * 200 / r.size).toInt(); if (pc != told) { told = pc; withContext(Dispatchers.Main) { progress(n.toFloat() / r.size) } } } } }
                if (n < r.size) throw IOException("ended at $n of ${r.size}") } catch (e: IOException) { ensureActive(); throw e } finally { live = null; h.disconnect() } }
        verify(p, r); if (!p.renameTo(out)) throw IOException("rename")
    }

    /** Right bytes, right app, newer, and signed by the same people as the installed copy. */
    private fun verify(f: File, r: Release) {
        if (sha(f) != r.sha256) throw Bad("checksum"); val pm = ctx.packageManager
        val a = pm.getPackageArchiveInfo(f.path, SIGNERS) ?: throw Bad("unreadable"); if (a.packageName != ctx.packageName) throw Bad("package ${a.packageName}"); if (code(a) <= current || code(a) != r.code) throw Bad("version ${code(a)}")
        val mine = signers(pm.getPackageInfo(ctx.packageName, SIGNERS)); if (mine.isEmpty() || signers(a) != mine) throw Bad("signature")
    }

    /** Hands the checked file to Android. The app closes when Android replaces it. */
    fun install() {
        val r = _state.value.release ?: return; if (work?.isActive == true) return
        if (!ctx.packageManager.canRequestPackageInstalls()) { _state.value = UpdateState.NeedsPermission(r); return }
        _state.value = UpdateState.Installing(r); next {
            try { withContext(Dispatchers.IO) { verify(file(r), r); commit(file(r)) } } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "update install: $e"); _state.value = if (e is Bad || !file(r).exists()) UpdateState.Available(r) else UpdateState.Failed(REFUSED, r) } }
    }
    /** Called when the app is in front again, in case the person has just allowed installs. */
    fun resumed() { if (_state.value is UpdateState.NeedsPermission && ctx.packageManager.canRequestPackageInstalls()) install() }

    @SuppressLint("RequestInstallPackagesPolicy") private fun commit(f: File) {
        val pi = ctx.packageManager.packageInstaller; pi.mySessions.forEach { runCatching { pi.abandonSession(it.sessionId) } }
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(ctx.packageName); setSize(f.length()) }); session = id
        pi.openSession(id).use { s -> s.openWrite("base.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }; listen(); prefs.updating = System.currentTimeMillis()
            // Mutable, because Android adds the result to it. It is explicit, so nobody else can receive it.
            s.commit(PendingIntent.getBroadcast(ctx, id, Intent(ACTION).setPackage(ctx.packageName), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender) }
    }
    private fun listen() { if (listening) return; listening = true
        ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, session) != session) return; val r = _state.value.release ?: return
            when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> { val ask = IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java); if (ask == null || runCatching { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) _state.value = UpdateState.Failed(REFUSED, r) }
                PackageInstaller.STATUS_SUCCESS -> {}
                PackageInstaller.STATUS_FAILURE_ABORTED -> { prefs.updating = 0; _state.value = UpdateState.Ready(r) }  // the person said no
                else -> { prefs.updating = 0; Log.w(TAG, "install status $s ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"); _state.value = UpdateState.Failed(if (s == PackageInstaller.STATUS_FAILURE_STORAGE) "There is not enough free storage for the update." else REFUSED, r) }
            } } }, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    companion object {
        const val DAY = 24 * 3600_000L; private const val RETRY = 3 * 3600_000L; private const val MAX_JSON = 256 * 1024; private const val SPARE = 50L * 1024 * 1024; private const val TAG = "VidKiln"; private const val ACTION = "com.riyadm.vidkiln.UPDATE_RESULT"
        private const val OFFLINE = "GitHub could not be reached. Check your connection and try again."; private const val REFUSED = "Android did not install the update. Try again."
        @Suppress("DEPRECATION") private val SIGNERS = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        @Suppress("DEPRECATION") private fun code(p: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
        @Suppress("DEPRECATION") private fun signers(p: PackageInfo): Set<String> = (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory } else p.signatures).orEmpty().map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        private fun sha(f: File): String { val d = MessageDigest.getInstance("SHA-256"); f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }; return hex(d.digest()) }
        private fun java.io.InputStream.upTo(max: Int): ByteArray { val o = java.io.ByteArrayOutputStream(); val b = ByteArray(8192); while (true) { val n = read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > max) throw IOException("too long") }; return o.toByteArray() }
    }
}
