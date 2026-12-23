package com.riyadm.vidkiln.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.widget.VideoView
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.riyadm.vidkiln.engine.Player
import com.riyadm.vidkiln.engine.media.Images
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.Src
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** A photo, a video or a sound the phone knows about. [date] is in milliseconds, [dur] in microseconds like everywhere else. */
class Shot(val uri: Uri, val name: String, val video: Boolean, val date: Long, val dur: Long, val size: Long, val w: Int, val h: Int, val folder: String, val folderName: String, val artist: String = "") { val key = uri.toString() }
enum class Access { NONE, SOME, FULL }

/** The phone's own list of media, read with permission. The system pickers work without any of this. */
object PhoneMedia {
    fun wanted(sound: Boolean): Array<String> = when {
        Build.VERSION.SDK_INT < 33 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        sound -> arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        Build.VERSION.SDK_INT < 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    }
    private fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    /** SOME is Android 14's "selected photos and videos", or only one of the two kinds. */
    fun access(c: Context, sound: Boolean): Access { val w = wanted(sound).filter { it != "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" }; val n = w.count { has(c, it) }
        return if (n == w.size) Access.FULL else if (n > 0 || !sound && Build.VERSION.SDK_INT >= 34 && has(c, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) Access.SOME else Access.NONE }
    /** Whether [u] is an entry of the phone's list that stays readable for as long as the permission does. Items from a partial selection do not count: the person can take those back at any time. */
    fun lasting(c: Context, u: Uri): Boolean {
        val s = u.pathSegments; if (u.authority != MediaStore.AUTHORITY || s.size < 4 || s[0].startsWith("picker")) return false
        return if (Build.VERSION.SDK_INT < 33) has(c, Manifest.permission.READ_EXTERNAL_STORAGE) else when (s[1]) { "images" -> has(c, Manifest.permission.READ_MEDIA_IMAGES); "video" -> has(c, Manifest.permission.READ_MEDIA_VIDEO); "audio" -> has(c, Manifest.permission.READ_MEDIA_AUDIO); else -> false }
    }

    private val PICS: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI; private val FILMS: Uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI; private val SONGS: Uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    fun load(c: Context, sound: Boolean): List<Shot> = if (sound) table(c, SONGS, false, true) else table(c, FILMS, true, false) + table(c, PICS, false, false)
    /** Folder names for sounds only became a column in Android 10; before that they come from the path. */
    private fun table(c: Context, at: Uri, video: Boolean, sound: Boolean): List<Shot> = runCatching {
        val bucket = !sound || Build.VERSION.SDK_INT >= 29
        val cols = listOfNotNull("_id", "_display_name", "date_added", "_size", if (bucket) "bucket_id" else null, if (bucket) "bucket_display_name" else "_data", if (sound) null else "width", if (sound) null else "height", if (sound) null else "datetaken", if (video || sound) "duration" else null, if (sound) "title" else null, if (sound) "artist" else null)
        c.contentResolver.query(at, cols.toTypedArray(), null, null, null)?.use { q ->
            val k = cols.associateWith { q.getColumnIndex(it) }; val out = ArrayList<Shot>(q.count)
            fun Cursor.n(n: String): Long = k[n]?.takeIf { it >= 0 && !isNull(it) }?.let { getLong(it) } ?: 0L
            fun Cursor.s(n: String): String = k[n]?.takeIf { it >= 0 && !isNull(it) }?.let { getString(it) }.orEmpty()
            while (q.moveToNext()) {
                val path = if (bucket) "" else q.s("_data").substringBeforeLast('/', ""); val dur = q.n("duration") * 1000; if (sound && dur < 500_000 && q.n("duration") > 0) continue
                out += Shot(ContentUris.withAppendedId(at, q.n("_id")), if (sound) q.s("title").ifEmpty { q.s("_display_name").substringBeforeLast('.') } else q.s("_display_name"), video, q.n("datetaken").takeIf { it > 0 } ?: (q.n("date_added") * 1000), dur, q.n("_size"), q.n("width").toInt(), q.n("height").toInt(), if (bucket) q.s("bucket_id") else path, (if (bucket) q.s("bucket_display_name") else File(path).name).ifEmpty { "Storage" }, q.s("artist").takeIf { it != "<unknown>" }.orEmpty())
            }
            out
        }.orEmpty()
    }.getOrDefault(emptyList())

    // ---- thumbnails ----
    private val exec = ThreadPoolExecutor(4, 4, 4, TimeUnit.SECONDS, LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 16).toInt().coerceIn(6_000, 32_000)) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount / 1024 }
    fun cached(s: Shot): Bitmap? = cache.get(s.key)
    fun forget() = cache.evictAll()
    /** Loads a small picture. A tile that scrolled away cancels its own request, so a fling only pays for the tiles it stops at. */
    suspend fun thumb(c: Context, s: Shot, px: Int): Bitmap? = cached(s) ?: suspendCancellableCoroutine { k ->
        val stop = CancellationSignal(); k.invokeOnCancellation { stop.cancel() }
        exec.execute { if (!k.isActive) return@execute; val b = runCatching { read(c, s, px, stop) }.getOrNull(); if (b != null) cache.put(s.key, b); if (k.isActive) k.resume(b) }
    }
    @Suppress("DEPRECATION") private fun read(c: Context, s: Shot, px: Int, stop: CancellationSignal): Bitmap? = when {
        Build.VERSION.SDK_INT >= 29 -> c.contentResolver.loadThumbnail(s.uri, android.util.Size(px, px), stop)
        s.video -> MediaStore.Video.Thumbnails.getThumbnail(c.contentResolver, ContentUris.parseId(s.uri), MediaStore.Video.Thumbnails.MINI_KIND, null)
        else -> Images.load(c, s.key, px)
    }

    /** Tells which entries the project already uses. Files that came through a picker or were copied have another address, so the exact size decides for them. */
    fun used(p: List<Project>): (Shot) -> Boolean {
        val uris = HashSet<String>(); val sizes = HashSet<Pair<Long, Boolean>>()
        fun add(s: Src) { uris += s.uri; s.original?.let { uris += it }; if (s.size > 0) sizes += s.size to s.video }
        fun walk(q: Project) { for (i in q.all) { i.src?.let(::add); i.group?.let(::walk) } }; p.forEach(::walk)
        return { s -> s.key in uris || s.size > 0 && (s.size to s.video) in sizes }
    }
    val sorts = listOf("new" to "Newest first", "old" to "Oldest first", "name" to "Name", "long" to "Longest first", "big" to "Largest first")
    fun arrange(l: List<Shot>, folder: String?, kind: String, sort: String, find: String): List<Shot> {
        val w = find.trim().split(' ').filter { it.isNotEmpty() }
        val f = l.filter { s -> (folder == null || s.folder == folder) && (kind == "all" || s.video == (kind == "video")) && w.all { x -> s.name.contains(x, true) || s.artist.contains(x, true) } }
        return when (sort) { "old" -> f.sortedBy { it.date }; "name" -> f.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }); "long" -> f.sortedByDescending { it.dur }; "big" -> f.sortedByDescending { it.size }; else -> f.sortedByDescending { it.date } }
    }
}

/** State of one browser. It lives outside the composition because turning the phone builds the editor again. The folder and the order are kept for next time. */
class Browse(private val id: String) {
    /** Which panel has it open, if any. */
    var owner by mutableStateOf<String?>(null); private set
    /** Whether the picks go on top of the main track. The panel that knew it is gone after the phone was turned. */
    var over = false
    var all by mutableStateOf<List<Shot>?>(null); /** What is left of [all] after the filters, or null until they ran. */ var shown by mutableStateOf<List<Shot>?>(null); var picked by mutableStateOf<List<Shot>>(emptyList())
    var folder by mutableStateOf<String?>(null); private set
    var sort by mutableStateOf("new"); private set
    var kind by mutableStateOf("all"); private set
    var find by mutableStateOf(Find()); private set
    fun open(m: EditorModel, by: String) { val r = m.prefs.raw(); folder = r.getString("browse.$id.folder", null); sort = r.getString("browse.$id.sort", "new")!!; kind = r.getString("browse.$id.kind", "all")!!; find = Find(); picked = emptyList(); owner = by; m.player.pause() }
    fun close() { owner = null; all = null; shown = null; picked = emptyList(); PhoneMedia.forget() }
    private fun keep(m: EditorModel, k: String, v: String?) = m.prefs.raw().edit().putString("browse.$id.$k", v).apply()
    fun folder(m: EditorModel, v: String?) { folder = v; keep(m, "folder", v) }
    fun sort(m: EditorModel, v: String) { sort = v; keep(m, "sort", v) }
    fun kind(m: EditorModel, v: String) { kind = v; keep(m, "kind", v) }
    companion object { val pics = Browse("pics"); val songs = Browse("songs") }
}
/** Whether the browser [b] is open for this panel. Leaving the panel closes it; a new layout of the same panel does not. */
@Composable fun rememberBrowse(m: EditorModel, b: Browse, by: String): Boolean { DisposableEffect(Unit) { val at = m.tool; onDispose { if (m.tool != at && b.owner == by) b.close() } }; return b.owner == by }

/** A page over the whole screen, in its own window, so the editor behind it keeps its layout when the keyboard opens. */
@Composable private fun Page(onClose: () -> Unit, back: Color = pal.bg, light: Boolean = !pal.dark, content: @Composable ColumnScope.() -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val v = LocalView.current; SideEffect { (v.parent as? DialogWindowProvider)?.window?.let { w -> WindowCompat.getInsetsController(w, v).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } } }
    Column(Modifier.fillMaxSize().background(back).windowInsetsPadding(WindowInsets.safeDrawing), content = content)
}

/** The frame both browsers share: permission, search, folders and order. */
@Composable private fun Browser(m: EditorModel, b: Browse, sound: Boolean, title: String, onClose: () -> Unit, onSystem: () -> Unit, chips: @Composable RowScope.() -> Unit, bottom: @Composable () -> Unit, list: @Composable ColumnScope.() -> Unit) {
    var access by remember { mutableStateOf(PhoneMedia.access(m.ctx, sound)) }; var stuck by remember { mutableStateOf(false) }; val sent = remember { longArrayOf(0L) }; var tick by remember { mutableIntStateOf(0) }; val act = LocalActivity.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { access = PhoneMedia.access(m.ctx, sound); stuck = access == Access.NONE && SystemClock.uptimeMillis() - sent[0] < 500 /* Android answered by itself: it does not show the question any more. */; tick++ }
    fun request() { sent[0] = SystemClock.uptimeMillis(); ask.launch(PhoneMedia.wanted(sound)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { val a = PhoneMedia.access(m.ctx, sound); if (a != access) { access = a; tick++ } }
    DisposableEffect(access) { val o = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(self: Boolean) { tick++ } }; if (access != Access.NONE) runCatching { m.ctx.contentResolver.registerContentObserver(if (sound) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Files.getContentUri("external"), true, o) }; onDispose { m.ctx.contentResolver.unregisterContentObserver(o) } }
    LaunchedEffect(access, tick) { if (access == Access.NONE) { b.all = null; return@LaunchedEffect }; if (b.all != null) delay(500) /* changes come in bursts */; val l = withContext(Dispatchers.IO) { PhoneMedia.load(m.ctx, sound) }; b.all = l; if (b.picked.isNotEmpty()) { val have = l.map { it.key }.toSet(); b.picked = b.picked.filter { it.key in have } } }
    val folders = remember(b.all) { b.all.orEmpty().groupBy { it.folder }.map { (k, l) -> Triple(k, l.first().folderName, l.size) }.sortedBy { it.second.lowercase() } }; val folder = b.folder?.takeIf { f -> folders.any { it.first == f } }
    LaunchedEffect(b.all, folder, b.kind, b.sort, b.find.q) { val l = b.all ?: return@LaunchedEffect; val k = b.kind; val s = b.sort; val q = if (b.find.on) b.find.q else ""; b.shown = withContext(Dispatchers.Default) { PhoneMedia.arrange(l, folder, k, s, q) } }
    Page(onClose) {
        var order by remember { mutableStateOf(false) }; var places by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Rounded.Close, "Close", onClick = onClose); if (b.find.open) FindField(b.find, title, Modifier.weight(1f)) else { Text(title, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis); if (access != Access.NONE) IconBtn(Icons.Rounded.Search, "Search by name") { b.find.show() } }
            if (access != Access.NONE) Box { IconBtn(Icons.AutoMirrored.Rounded.Sort, "Sort") { order = true }; DropdownMenu(order, { order = false }) { PhoneMedia.sorts.forEach { (k, n) -> DropdownMenuItem({ Text(n) }, { b.sort(m, k); order = false }, trailingIcon = { if (b.sort == k) Icon(Icons.Rounded.Check, "Selected", tint = pal.accent) }) } } }
        }
        if (access == Access.NONE) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 24.dp), Arrangement.Center, Alignment.CenterHorizontally) { Column(Modifier.widthIn(max = 420.dp)) {
            Text(if (sound) "To list your music here, VidKiln needs to see the sounds on this phone. They never leave it." else "To list your photos and videos here, VidKiln needs to see them. They never leave this phone.", Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyLarge, color = pal.text, textAlign = TextAlign.Center)
            if (stuck) { Primary("Open app settings") { runCatching { act!!.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", m.ctx.packageName, null))) } }; Note("Android no longer asks for this. You can allow it under Permissions.", Modifier.fillMaxWidth()) } else Primary("Allow access") { request() }
            Second(if (sound) "Choose files instead" else "Use the system gallery instead") { onClose(); onSystem() }
        } }
        else {
            if (access == Access.SOME) Row(Modifier.fillMaxWidth().background(pal.raised).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("VidKiln can see only the items you chose.", Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = pal.text); TextButton({ request() }, Modifier.heightIn(min = 48.dp)) { Text("Choose more") } }
            Box(Modifier.padding(vertical = 4.dp)) { Scroller {
                Box { Chip(folders.find { it.first == folder }?.second ?: "All folders", folder != null, icon = Icons.Rounded.Folder, modifier = Modifier.heightIn(min = 48.dp)) { places = true }
                    DropdownMenu(places, { places = false }) { (listOf(Triple(null as String?, "All folders", b.all.orEmpty().size)) + folders).forEach { (k, n, c) -> DropdownMenuItem({ Text("$n ($c)", maxLines = 1, overflow = TextOverflow.Ellipsis) }, { b.folder(m, k); places = false }, trailingIcon = { if (k == folder) Icon(Icons.Rounded.Check, "Selected", tint = pal.accent) }) } } }
                chips() } }
            if (b.all == null || b.shown == null) Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() } else list(); bottom()
        }
    }
}
private fun Browse.nothing(sound: Boolean) = if (find.on) "Nothing matches \"${find.q.trim()}\"." else if (sound) "No sounds here yet." else "No photos or videos here yet."

/** Every photo and video on the phone, in folders. With [single] a tap takes the item at once. */
@Composable fun MediaBrowser(m: EditorModel, title: String, single: Boolean = false, onSystem: () -> Unit, onPick: (List<Uri>) -> Unit) {
    val b = Browse.pics; val used = remember(m.project, m.nest) { PhoneMedia.used(m.nest.map { it.first } + m.project) }; val grid = rememberLazyGridState(); var peek by remember { mutableStateOf<Shot?>(null) }
    fun take(l: List<Shot>) { val u = l.map { it.uri }; b.close(); onPick(u) }
    fun flip(s: Shot) { if (single) take(listOf(s)) else b.picked = if (b.picked.any { it.key == s.key }) b.picked.filter { it.key != s.key } else b.picked + s }
    val view = listOf(b.folder, b.kind, b.sort, b.find.q); val was = remember { arrayOf(view) }; LaunchedEffect(b.shown) { if (was[0] != view) { was[0] = view; grid.scrollToItem(0) } }
    Browser(m, b, false, title, { b.close() }, onSystem, { listOf("all" to "All", "video" to "Videos", "photo" to "Photos").forEach { (k, n) -> Chip(n, b.kind == k, Modifier.heightIn(min = 48.dp)) { b.kind(m, k) } } }, bottom = {
        if (b.picked.isNotEmpty()) Row(Modifier.fillMaxWidth().background(pal.surface).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) { TextButton({ b.picked = emptyList() }, Modifier.heightIn(min = 48.dp)) { Text("Clear") }; Button({ take(b.picked) }, Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text(if (b.picked.size == 1) "Add 1 item" else "Add ${b.picked.size} items") } }
    }) {
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.weight(1f).fillMaxWidth(), grid, contentPadding = PaddingValues(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (b.shown.isNullOrEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Note(b.nothing(false)) }
            items(b.shown.orEmpty(), key = { it.key }, contentType = { 0 }) { s -> ShotTile(m, s, b.picked.indexOfFirst { it.key == s.key }, used(s), { peek = s }) { flip(s) } }
        }
    }
    peek?.let { s -> val on = b.picked.any { it.key == s.key }; PeekPage(m, s, if (single) "Use this" else if (on) "Remove from selection" else "Select", { peek = null }) { peek = null; flip(s) } }
}
@Composable private fun ShotTile(m: EditorModel, s: Shot, at: Int, used: Boolean, onPeek: () -> Unit, onClick: () -> Unit) {
    val img by produceState(PhoneMedia.cached(s)?.asImageBitmap(), s.key) { if (value == null) value = PhoneMedia.thumb(m.ctx, s, 256)?.asImageBitmap() }; val shape = RoundedCornerShape(6.dp); val on = at >= 0
    Box(Modifier.aspectRatio(1f).clip(shape).background(pal.raised).combinedClickable(role = Role.Button, onLongClickLabel = "Preview", onLongClick = onPeek, onClick = onClick).clearAndSetSemantics { contentDescription = listOfNotNull(if (s.video) "Video" else "Photo", s.name, if (s.video) timecode(s.dur) else null, if (used) "already in this project" else null).joinToString(", "); selected = on; if (on) stateDescription = "Number ${at + 1}" }) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (on) Box(Modifier.fillMaxSize().background(Color.Black.copy(.35f)).border(3.dp, pal.accent, shape))
        if (used) Tag("In project", Modifier.align(Alignment.TopStart)); if (s.video) Tag(timecode(s.dur), Modifier.align(Alignment.BottomEnd))
        if (on) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).defaultMinSize(24.dp, 24.dp).clip(CircleShape).background(pal.accent).padding(horizontal = 6.dp), Alignment.Center) { Text("${at + 1}", style = Digits, color = pal.onAccent, maxLines = 1) }
    }
}
@Composable private fun Tag(t: String, modifier: Modifier) = Text(t, modifier.padding(4.dp).clip(RoundedCornerShape(5.dp)).background(Color.Black.copy(.65f)).padding(horizontal = 5.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)

/** One item filling the screen. Videos play in a loop and a tap pauses them. */
@Composable private fun PeekPage(m: EditorModel, s: Shot, action: String, onClose: () -> Unit, onAction: () -> Unit) = Page(onClose, Color.Black, false) {
    var bad by remember { mutableStateOf(false) }; var going by remember { mutableStateOf(true) }; val film = remember { arrayOfNulls<VideoView>(1) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { film[0]?.pause(); going = false }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) { IconBtn(Icons.Rounded.Close, "Close preview", tint = Color.White, onClick = onClose); Column(Modifier.weight(1f).padding(horizontal = 4.dp)) { Text(s.name, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(listOfNotNull(if (s.video) timecode(s.dur) else null, if (s.w > 0) "${s.w} × ${s.h}" else null, if (s.size > 0) bytes(s.size) else null).joinToString(", "), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(.7f), maxLines = 1) } }
    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
        if (bad) Text(if (s.video) "This phone cannot play this video here. It may still work in the project." else "This picture could not be opened.", Modifier.padding(24.dp), style = MaterialTheme.typography.bodyMedium, color = Color.White, textAlign = TextAlign.Center)
        else if (s.video) {
            fun flip() { film[0]?.let { f -> if (f.isPlaying) { f.pause(); going = false } else { f.start(); going = true } } }
            AndroidView({ c -> Player.rest() /* The paused editor holds decoders this one may need. */; VideoView(c).apply { film[0] = this; setAudioFocusRequest(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT); setOnPreparedListener { p -> p.isLooping = true; start() }; setOnErrorListener { _, _, _ -> bad = true; true }; setVideoURI(s.uri) } }, Modifier.fillMaxSize().wrapContentSize(), onRelease = { v -> film[0] = null; v.stopPlayback() })
            Box(Modifier.fillMaxSize().clickable(onClickLabel = if (going) "Pause" else "Play", interactionSource = null, indication = null) { flip() }.semantics { contentDescription = "Video preview of ${s.name}" }, Alignment.Center) { if (!going) Box(Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(.6f)), Alignment.Center) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(34.dp), tint = Color.White) } }
        } else { val img by produceState<ImageBitmap?>(PhoneMedia.cached(s)?.asImageBitmap(), s.key) { val b = withContext(Dispatchers.IO) { runCatching { Images.load(m.ctx, s.key, 1600) }.getOrNull() }; if (b != null) value = b.asImageBitmap() else if (value == null) bad = true }
            img?.let { Image(it, s.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } }
    }
    Button(onAction, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text(action) }
}

/** The sounds on the phone, each with a play button. */
@Composable fun AudioBrowser(m: EditorModel, onSystem: () -> Unit, onPick: (List<Uri>) -> Unit) {
    val b = Browse.songs; val used = remember(m.project, m.nest) { PhoneMedia.used(m.nest.map { it.first } + m.project) }; val list = rememberLazyListState(); var play by remember { mutableStateOf<String?>(null) }; val mp = remember { MediaPlayer() }
    DisposableEffect(Unit) { onDispose { mp.release() } }; LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (play != null) { mp.reset(); play = null } }
    /** Not a snack: the editor shows those behind this page, where nobody sees them. */
    fun tell(t: String) = android.widget.Toast.makeText(m.ctx, t, android.widget.Toast.LENGTH_LONG).show()
    fun toggle(s: Shot) { val was = play; mp.reset(); play = null; if (was == s.key) return
        runCatching { mp.setDataSource(m.ctx, s.uri); mp.setOnPreparedListener { it.start() }; mp.setOnCompletionListener { play = null }; mp.setOnErrorListener { _, _, _ -> play = null; tell("This phone cannot play that file."); true }; mp.prepareAsync(); play = s.key }.onFailure { tell("That file could not be opened.") } }
    val view = listOf(b.folder, b.sort, b.find.q); val was = remember { arrayOf(view) }; LaunchedEffect(b.shown) { if (was[0] != view) { was[0] = view; list.scrollToItem(0) } }
    Browser(m, b, true, "Music on this phone", { b.close() }, onSystem, {}, {}) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (b.shown.isNullOrEmpty()) item { Note(b.nothing(true)) }
            items(b.shown.orEmpty(), key = { it.key }, contentType = { 0 }) { s -> val on = play == s.key
                Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (on) "Stop" else "Play") { toggle(s) }.padding(horizontal = 8.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(if (on) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (on) "Stop ${s.name}" else "Play ${s.name}", on = on) { toggle(s) }
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) { Text(s.name, style = MaterialTheme.typography.bodyLarge, color = if (on) pal.accent else pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(listOfNotNull(s.artist.ifEmpty { null }, timecode(s.dur), bytes(s.size), if (used(s)) "in project" else null).joinToString(", "), style = MaterialTheme.typography.bodySmall, color = pal.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    IconBtn(Icons.Rounded.AddCircle, "Add ${s.name}", tint = pal.accent, size = 26.dp) { runCatching { mp.reset() }; b.close(); onPick(listOf(s.uri)) } } }
        }
    }
}
