package com.riyadm.vidkiln.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riyadm.vidkiln.App
import com.riyadm.vidkiln.data.Previews
import com.riyadm.vidkiln.engine.Player
import com.riyadm.vidkiln.engine.TextPainter
import com.riyadm.vidkiln.engine.ai.Whisper
import com.riyadm.vidkiln.engine.audio.AudioReader
import com.riyadm.vidkiln.engine.media.Alpha
import com.riyadm.vidkiln.engine.media.Probe
import com.riyadm.vidkiln.export.Bake
import com.riyadm.vidkiln.export.Cancelled
import com.riyadm.vidkiln.export.ExportService
import com.riyadm.vidkiln.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** A long task shown over the editor with progress and a cancel button. */
data class Task(val label: String, val progress: Float = -1f)
data class Snack(val text: String, val undo: Boolean = false, val id: Long = System.nanoTime())

class EditorModel(app: Application) : AndroidViewModel(app) {
    val ctx: App = app as App; val store = ctx.store; val prefs = ctx.prefs; val previews: Previews = ctx.previews
    lateinit var player: Player; private set
    private lateinit var history: History
    var project by mutableStateOf(Project()); private set
    var ready by mutableStateOf(false); private set
    var selection by mutableStateOf<Set<String>>(emptySet())
    var multi by mutableStateOf(false)
    var tool by mutableStateOf<String?>(null)
    /** Which cut the transition panel edits: the id of the clip before it. */
    var transAt by mutableStateOf<String?>(null)
    var task by mutableStateOf<Task?>(null); private set
    var snack by mutableStateOf<Snack?>(null)
    var steps by mutableIntStateOf(0); private set
    var clip by mutableStateOf<List<Item>>(emptyList()); private set
    var style by mutableStateOf<Item?>(null); private set
    var missing by mutableStateOf<Set<String>>(emptySet())
    /** Mode of the preview overlay: normal, eyedrop, draw, brush, track, path. */
    var overlay by mutableStateOf("normal")
    var brush by mutableStateOf(Brush())
    /** Breadcrumb of parent projects while editing inside a group. */
    var nest by mutableStateOf<List<Pair<Project, String>>>(emptyList()); private set
    /** The hands-on tutorial in progress, if any. */
    var lesson by mutableStateOf<LessonRun?>(null)
    /** Set once the user leaves the editor. Home may then rename or delete the project, so nothing here may write it back. */
    private var closed = false
    val left get() = closed
    /** What the rotate button asked for. */
    var turn by mutableStateOf(Turn.FREE)
    private var rootHistory: List<History> = emptyList()
    private var taskJob: Job? = null; private class Halt { @Volatile var on = false }; @Volatile private var stop = Halt(); private var saver: Job? = null; private var lastThumb = 0L

    data class Brush(val tool: String = "pen", val color: Int = 0xFFFF5A2E.toInt(), val size: Float = .014f, val add: Boolean = true)

    val time: Long get() = if (ready) player.position.value else 0
    val item: Item? get() = if (selection.size == 1) project.find(selection.first()) else null
    val canUndo get() = steps >= 0 && ready && history.canUndo; val canRedo get() = steps >= 0 && ready && history.canRedo
    val labels get() = if (steps >= 0) history.labels else emptyList(); val step get() = history.index

    fun open(id: String) {
        if (ready && !closed && (project.id == id || nest.firstOrNull()?.first?.id == id)) return
        val p = store.load(id) ?: return; if (ready) { cancelTask(); flush(); player.release() }; val old = store.history(id); player = Player(ctx).also { it.quality = prefs.quality; it.useProxy = prefs.proxies }; history = History(p, old); rootHistory = emptyList(); closed = false; multi = false; project = p; selection = emptySet(); tool = null; nest = emptyList(); player.setProject(p); lesson = null; ready = true
        viewModelScope.launch(Dispatchers.IO) { store.sweep(p, old.map { it.project }); val m = p.allMedia().filter { !store.readable(it) }.toSet(); withContext(Dispatchers.Main) { missing = m }; makeProxies(p) }
    }
    private fun Project.allMedia(): Set<String> = all.flatMap { i -> (listOfNotNull(i.src?.uri) + (i.group?.allMedia() ?: emptySet())).asSequence() }.toSet()

    // ---- editing ----
    fun edit(label: String, merge: String? = null, f: (Project) -> Project) { val n = f(project).laidOut(); if (n === project || n == project) return; push(label, n, merge?.let { "$it|${selection.hashCode()}|$transAt" }) }
    private fun push(label: String, n: Project, merge: String?) { val m = n.copy(modified = System.currentTimeMillis()); history.push(label, m, merge); apply(m) }
    private fun apply(p: Project) { if (snack?.undo == true) snack = null; project = p; steps++; selection = selection.filter { p.find(it) != null }.toSet(); player.setProject(p); save() }
    fun done() = history.endMerge()
    fun undo() { if (history.canUndo) apply(history.undo()) }
    fun redo() { if (history.canRedo) apply(history.redo()) }
    fun jump(i: Int) = apply(history.jump(i))
    fun update(label: String, merge: String? = null, f: (Item) -> Item) { val ids = selection; edit(label, merge) { p -> p.update(ids.filter { p.find(it)?.locked != true }.toSet(), f) } }
    /** Relative playhead time inside an item. */
    fun rel(it: Item) = (time - it.start).coerceIn(0, max(0, it.dur - 1))

    fun value(it: Item, id: String): Float = it.v(id, rel(it))
    fun set(id: String, v: Float, label: String) { edit(label, "p:$id") { p -> selection.fold(p) { q, s -> val i = q.find(s) ?: return@fold q; if (i.locked) q else q.update(s) { Edit.setValue(it, id, rel(it), v) } } } }
    fun toggleKey(ids: List<String>, defs: (String) -> Float? = { null }) { val it = item ?: return; if (held(listOf(it.id))) return; val r = rel(it); val here = ids.any { id -> it.keys[id]?.any { k -> kotlin.math.abs(k.t - r) <= Edit.KEY_SNAP } == true }; edit(if (here) "Remove keyframe" else "Add keyframe") { p -> p.update(it.id) { i -> ids.fold(i) { a, id -> if (here) Edit.removeKey(a, id, r) else Edit.addKey(a, id, r, defs(id)) } } } }
    fun stepKey(dir: Int) { val it = item ?: return; val r = time - it.start; val k = Edit.keyTimes(it); (if (dir > 0) k.firstOrNull { t -> t > r + 5000 } else k.lastOrNull { t -> t < r - 5000 })?.let { t -> player.seek(it.start + t) } }

    private fun save() {
        if (closed) return; saver?.cancel(); saver = viewModelScope.launch { delay(450); val p = rootNow(); val h = (rootHistory.firstOrNull() ?: history); val enc = withContext(Dispatchers.Default) { runCatching { h.encode() }.getOrNull() }; val ok = withContext(Dispatchers.IO) { store.save(p, enc) }; if (!ok) snack = Snack("Autosave failed. Check free storage."); if (System.currentTimeMillis() - lastThumb > 8000 && !player.playing.value && p.dur > 0) thumb(p) }
    }
    private suspend fun thumb(p: Project) { lastThumb = System.currentTimeMillis(); player.still(p, min(p.dur / 10, 2 * SEC), 320)?.let { b -> withContext(Dispatchers.IO) { store.saveThumb(p.id, b) } } }
    /** Blocks briefly so leaving the editor never loses the last change. */
    fun flush() { if (!ready || closed) return; saver?.cancel(); val p = rootNow(); if (!store.has(p.id)) return; store.save(p, runCatching { (rootHistory.firstOrNull() ?: history).encode() }.getOrNull()) }
    suspend fun leave() { if (!ready) return; player.pause(); while (nest.isNotEmpty()) closeGroup(); withContext(Dispatchers.IO) { flush() }; if (project.dur > 0) thumb(project); closed = true; previews.close() }
    private fun rootNow(): Project = nest.foldRight(project) { (parent, gid), inner -> parent.update(gid) { it.copy(group = inner) } }

    fun openGroup(id: String) { val g = project.find(id)?.group ?: return; player.pause(); nest = nest + (project to id); rootHistory = rootHistory + history; history = History(g); selection = emptySet(); tool = null; project = g; steps++; player.setProject(g); player.seek(0) }
    fun closeGroup() { val (parent, id) = nest.lastOrNull() ?: return; player.pause(); val inner = project; val changed = history.canUndo; nest = nest.dropLast(1); history = rootHistory.last(); rootHistory = rootHistory.dropLast(1); project = parent; if (changed) push("Edit group", Edit.place(parent, id, parent.find(id)!!.let { it.copy(group = inner, dur = if (inner.dur in 1 until it.dur || it.dur == it.group?.dur) inner.dur else it.dur) }), null) else { steps++; player.setProject(parent) }; selection = setOf(id) }

    // ---- adding ----
    /** Why the last file was turned down, when that can be said in plain words. */
    private var refused: String? = null
    private suspend fun probe(uris: List<Uri>): List<Src> = withContext(Dispatchers.IO) { refused = null; uris.mapNotNull { u -> store.persist(u); Probe.src(ctx, u.toString()).takeUnless { s -> s?.video != true && (s?.w ?: 0) == 0 && Alpha.refusal(ctx, u.toString())?.also { refused = it } != null }?.let { s -> if (prefs.copyMedia || !persisted(u)) runCatching { store.copyIn(rootId, s) }.getOrElse { e -> snack = Snack("${s.name} was linked, not copied. ${e.message.orEmpty()}"); s } else s } } }
    val rootId get() = nest.firstOrNull()?.first?.id ?: project.id
    private fun persisted(u: Uri) = u.scheme != "content" || PhoneMedia.lasting(ctx, u) || ctx.contentResolver.persistedUriPermissions.any { it.uri == u && it.isReadPermission }

    fun addMedia(uris: List<Uri>, layer: Boolean) = run("Adding media") {
        val s = probe(uris); val bad = uris.size - s.size; val vis = s.filter { it.video || it.w > 0 }; val snd = s.filter { !it.video && it.w == 0 }; val set = project.set.let { if (layer) it.copy(photoMode = "fit", photoDur = it.layerDur) else it }; val made = withContext(Dispatchers.Default) { vis.mapIndexed { i, x -> mediaItem(x, set, i) } }
        withContext(Dispatchers.Main) { if (vis.isNotEmpty()) { edit(if (layer) "Add layer" else "Add media") { p -> place(p, made, layer) }; item?.let { i -> if (time < i.start || time >= i.end) player.seek(i.start) } }; snd.forEach { addAudio(it) }; if (bad > 0) snack = Snack(if (bad == 1) refused ?: "One file could not be opened on this phone." else "$bad files could not be opened on this phone.") }; makeProxies(project)
    }
    fun mediaItem(s: Src, set: Settings, index: Int = 0): Item {
        val d = if (s.video) s.dur else if (s.animated) max(s.dur, set.photoDur) else set.photoDur; val mode = if (s.video || s.animated) "fit" else set.photoMode; val it = Item(kind = if (s.video) Kind.VIDEO else Kind.IMAGE, src = s, dur = d.coerceAtLeast(Edit.MIN), fit = if (mode == "fit") "fit" else "fill")
        return when (mode) { "random" -> { val r = java.util.Random(s.uri.hashCode().toLong() + index); val zi = r.nextBoolean(); val dx = (r.nextFloat() - .5f) * .1f; val dy = (r.nextFloat() - .5f) * .1f; it.copy(keys = mapOf("zoom" to listOf(Key(0, if (zi) 1f else 1.22f), Key(d, if (zi) 1.22f else 1f)), "zx" to listOf(Key(0, if (zi) 0f else dx), Key(d, if (zi) dx else 0f)), "zy" to listOf(Key(0, if (zi) 0f else dy), Key(d, if (zi) dy else 0f)))) }
            "face" -> { val f = runCatching { com.riyadm.vidkiln.engine.media.Images.load(ctx, s.uri, 640)?.let { b -> Bake(ctx, store.media(rootId), {}, { false }).faces(b) } }.getOrNull()?.firstOrNull(); val dx = ((f?.get(0) ?: .5f) - .5f).coerceIn(-.18f, .18f); val dy = ((f?.get(1) ?: .5f) - .5f).coerceIn(-.18f, .18f); it.copy(keys = mapOf("zoom" to listOf(Key(0, 1f), Key(d, 1.4f)), "zx" to listOf(Key(0, 0f), Key(d, dx)), "zy" to listOf(Key(0, 0f), Key(d, dy)))) }; else -> it }
    }
    private fun place(p: Project, items: List<Item>, layer: Boolean): Project {
        if (!layer) { selection = setOf(items.first().id); val q = if (p.main.isEmpty() && p.layers.isEmpty() && p.version == 0) p else p; return Edit.addMain(q, items, if (time >= p.mainEnd) p.main.size else Edit.insertIndex(p, time)) }
        var q = p; var t = time; items.forEach { x -> val it = x.copy(start = t, props = mapOf("scale" to .6f)); q = Edit.addLayer(q, it); selection = setOf(it.id); if (items.size > 1 && it.kind != Kind.VIDEO) t += it.dur }; return q
    }
    fun addAudio(s: Src, at: Long = time) { val it = Item(kind = Kind.AUDIO, src = s, name = s.name.substringBeforeLast('.'), start = at, dur = s.dur.coerceAtLeast(Edit.MIN)); edit("Add audio") { p -> Edit.addAudio(p, it) }; selection = setOf(it.id) }
    fun addAudioFiles(uris: List<Uri>) = run("Adding audio") { val s = probe(uris).filter { it.audio }; withContext(Dispatchers.Main) { s.forEach { addAudio(it.copy(video = false)) }; if (s.size < uris.size) snack = Snack("Some files have no sound this phone can read.") } }
    fun addAsset(dir: String, name: String) = run(null) { val s = withContext(Dispatchers.IO) { Probe.src(ctx, "asset:$dir/$name.ogg") }; withContext(Dispatchers.Main) { if (s != null) addAudio(s.copy(name = name, audio = true)) } }
    fun addLayer(it: Item, label: String) { val i = it.copy(start = time, dur = if (it.dur > 0) it.dur else project.set.layerDur); edit(label) { p -> Edit.addLayer(p, i) }; selection = setOf(i.id) }
    fun addText() { addLayer(Item(kind = Kind.TEXT, dur = 0, text = TextStyle("", font = prefs.lastFont)), "Add text"); tool = "text" }
    /** A text layer left blank would be invisible and impossible to find again. */
    fun dropEmptyText() { val keep = if (tool == "text" || tool == "textstyle") selection else emptySet(); val e = project.layers.filter { it.kind == Kind.TEXT && it.text?.text.isNullOrBlank() && it.id !in keep }.map { it.id }.toSet(); if (e.isNotEmpty()) edit("Remove empty text") { Edit.delete(it, e) } }
    fun addMainItem(it: Item) { edit("Add background") { p -> Edit.addMain(p, listOf(it), if (time >= p.mainEnd) p.main.size else Edit.insertIndex(p, time)) }; selection = setOf(it.id); item?.let { i -> if (time < i.start || time >= i.end) player.seek(i.start) } }
    fun replace(u: Uri) { val id = item?.id ?: return; run("Replacing") { val s = probe(listOf(u)).firstOrNull(); withContext(Dispatchers.Main) { if (s == null) snack = Snack(refused ?: "That file could not be opened.") else { val was = project.find(id)?.src?.uri; edit("Replace media") { p -> Edit.replace(p, id, s).update(id) { it.copy(fill = "", mustReplace = false, backdrop = if (it.kind == Kind.COLOR) "blur" else it.backdrop) } }; missing = missing - setOfNotNull(was) } } } }
    /** Points every use of a lost file at a new one, keeping trims. */
    fun relink(old: String, u: Uri) = run("Relinking") { val s = probe(listOf(u)).firstOrNull(); withContext(Dispatchers.Main) { if (s != null) { edit("Relink media") { p -> p.all.filter { it.src?.uri == old }.toList().fold(p) { q, i -> if ((i.kind == Kind.AUDIO || (i.kind == Kind.VIDEO) == s.video) && (!i.kind.timed || i.loop || i.trimIn + i.srcSpan <= s.dur + 100_000)) q.update(i.id) { it.copy(src = s) } else Edit.replace(q, i.id, s) } }; missing = missing - old; previews.retry() } else snack = Snack("That file could not be opened.") } }

    // ---- selection actions ----
    fun delete() { val n = selection; if (n.isEmpty()) return; val locked = n.any { project.find(it)?.locked == true }; if (locked) { snack = Snack("Unlock the item before deleting it."); return }; edit("Delete") { Edit.delete(it, n) }; selection = emptySet(); tool = null; snack = Snack(if (n.size == 1) "Deleted" else "${n.size} items deleted", true) }
    private fun held(ids: List<String>): Boolean { val l = ids.any { project.find(it)?.locked == true }; if (l) snack = Snack("Unlock the item before changing it."); return l }
    fun duplicate(atPlayhead: Boolean = false) { var made: Set<String> = emptySet(); edit("Duplicate") { val (p, m) = Edit.duplicate(it, selection, if (atPlayhead) time else null); made = m; p }; if (made.isNotEmpty()) selection = made }
    fun split() { val t = time; val ids = if (selection.isEmpty()) listOfNotNull(project.main.find { t > it.start && t < it.end }?.id) else selection.toList(); if (held(ids)) return; var ok = false; edit("Split") { p -> ids.fold(p) { q, id -> val (n, r) = Edit.split(q, id, t); if (r != null) { ok = true; if (ids.size == 1) selection = setOf(r) }; n } }; if (!ok) snack = Snack("Move the playhead inside a clip to split it.") }
    fun trim(left: Boolean) { val t = time; val ids = if (selection.isEmpty()) listOfNotNull(project.main.find { t > it.start && t < it.end }?.id) else selection.toList(); if (held(ids)) return; edit(if (left) "Trim start" else "Trim end") { p -> ids.fold(p) { q, id -> if (left) Edit.trimLeft(q, id, t) else Edit.trimRight(q, id, t) } }; if (left) ids.firstOrNull()?.let { id -> project.find(id)?.let { player.seek(it.start) } } }
    fun copy() { clip = project.all.filter { it.id in selection }.toList(); snack = Snack(if (clip.size == 1) "Copied" else "${clip.size} items copied") }
    fun paste() { val src = clip; if (src.isEmpty()) { snack = Snack("Copy an item first."); return }; val t = time; run(null) { val l = withContext(Dispatchers.IO) { store.adopt(rootId, Project(layers = src)).layers }; withContext(Dispatchers.Main) { val base = l.minOf { it.start }; val ids = l.associate { it.id to uid() }
        edit("Paste") { p -> fun link(x: String?) = ids[x] ?: x?.takeIf { p.find(it) != null }
            l.fold(p) { q, c -> val n = with(Edit) { c.cloned() }.copy(id = ids.getValue(c.id), start = t + c.start - base, trans = null, lane = 0, parent = link(c.parent), maskBy = link(c.maskBy)); if (n.kind == Kind.AUDIO) Edit.addAudio(q, n) else Edit.addLayer(q, n) } }; selection = ids.values.toSet() } } }
    /** Files are copied first, so deleting the other project later breaks nothing here. */
    fun merge(o: Project) = run("Copying media") { val q = withContext(Dispatchers.IO) { store.adopt(rootId, o) }; withContext(Dispatchers.Main) { edit("Merge project") { Edit.merge(it, q) }; snack = Snack("Added after your last clip", true) } }
    fun copyStyle() { style = item; snack = Snack("Style copied") }
    fun pasteStyle() { val s = style; if (s == null) { snack = Snack("Copy a style from another item first."); return }; update("Paste style") { i -> val skip = SoundKeys + setOf("x", "y"); i.copy(fx = s.fx, lut = s.lut, blend = s.blend, mask = if (s.mask.ai == "matte") i.mask else s.mask, keyColor = s.keyColor, animIn = s.animIn, animOut = s.animOut, animLoop = s.animLoop, shadowColor = s.shadowColor, glowColor = s.glowColor, outlineColor = s.outlineColor, text = if (i.text != null && s.text != null) s.text.copy(text = i.text.text, spans = emptyList()) else i.text, props = i.props.filterKeys { it in skip } + s.props.filterKeys { it !in skip }).let { o -> if (i.text != null && s.text != null) o.copy(keys = o.keys.filterKeys { !it.startsWith(TextKeys.PRE) } + s.keys.filterKeys { it.startsWith(TextKeys.PRE) }) else o } } }
    fun applyAll(what: String) { val it = item ?: return; val was = project; edit("Apply to all") { p -> Edit.applyToAll(p, it, what) }; snack = if (project === was) Snack("There is nothing else to change.") else Snack("Applied to all", true) }
    fun group() { var id: String? = null; edit("Group") { val (p, g) = Edit.group(it, selection); id = g; p }; id?.let { selection = setOf(it); multi = false } ?: run { snack = Snack("Select at least two items to group them.") } }
    fun ungroup() { val g = item?.takeIf { it.kind == Kind.GROUP } ?: return; edit("Ungroup") { Groups.open(it, g.id) }; selection = emptySet(); snack = Snack(if (Groups.loses(g)) "Ungrouped. Effects, animation and masks of the group itself were dropped." else "Ungrouped", true) }
    fun duplicateAsLayer() { val i = item ?: return duplicate(); if (project.isMain(i.id)) edit("Copy to layer") { val (p, id) = Edit.toLayer(it, i.id, false); selection = setOf(id); p } else duplicate() }
    fun capture(to: String) = run("Capturing frame") {
        val clean = if (to == "freeze") project.copy(layers = emptyList(), set = project.set.copy(vIn = 0, vOut = 0)) else project /* Text and effects stay live on top of a frozen clip. */; val b = player.still(clean, time, min(project.w, project.h)) ?: error("The frame could not be read"); val f = File(store.media(rootId), "frame_${System.currentTimeMillis().toString(36)}.png"); withContext(Dispatchers.IO) { f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        if (to == "file") { withContext(Dispatchers.IO) { ExportService.publish(ctx, f, "${ExportService.clean(project.name)}_${f.name}", "image/png"); f.delete() }; withContext(Dispatchers.Main) { snack = Snack("Frame saved to your gallery") } }
        else { val s = Probe.src(ctx, f.path)!!.copy(name = "Frame"); withContext(Dispatchers.Main) { val t = time; when (to) { "layer" -> addLayer(Item(kind = Kind.IMAGE, src = s, dur = project.set.layerDur), "Add frame"); "thumb" -> { withContext(Dispatchers.IO) { store.saveThumb(rootId, Bitmap.createScaledBitmap(b, 320 * b.width / b.height.coerceAtLeast(1), 320, true), true) }; lastThumb = Long.MAX_VALUE / 2; snack = Snack("Project cover updated") }
            else -> edit(if (to == "freeze") "Freeze frame" else "Insert frame") { p -> val it = Item(kind = Kind.IMAGE, src = s, dur = p.set.photoDur, fit = "fill", name = "Freeze"); val i = p.main.indexOfFirst { m -> t >= m.start && t < m.end }; if (i < 0) Edit.addMain(p, listOf(it)) else if (to == "freeze") { val (q, n) = Edit.split(p, p.main[i].id, t); Edit.addMain(q, listOf(it), if (n != null) i + 1 else i) } else Edit.addMain(p, listOf(it), if (to == "left") i else i + 1) } } } }
    }
    fun extractAudio() { val it = item ?: return; if (it.src?.audio != true && it.group == null) { snack = Snack("This clip has no sound."); return }; edit("Extract audio") { p -> val a = with(Edit) { it.cloned() }.copy(kind = if (it.group != null) Kind.GROUP else Kind.AUDIO, name = "${it.label} audio", trans = null, fx = emptyList(), lut = null, animIn = null, animOut = null, animLoop = null, keys = it.keys.filterKeys { k -> k in SoundKeys }, props = it.props.filterKeys { k -> k in SoundKeys }, graphic = null, mask = Mask(), stab = null); Edit.addAudio(p.update(it.id) { q -> q.copy(muted = true) }, a) } }

    fun addStroke(pts: List<Float>) { val s = Stroke(brush.tool, pts, brush.color, brush.size); val it = item?.takeIf { it.kind == Kind.DRAW && time >= it.start && time < it.end }; if (it == null) addLayer(Item(kind = Kind.DRAW, dur = 0, strokes = listOf(s)), "Draw") else edit("Draw") { p -> p.update(it.id) { i -> i.copy(strokes = i.strokes + s) } } }
    /** Reads a colour from the unkeyed picture. */
    fun pickColor(x: Float, y: Float, done: (Int) -> Unit) { val id = item?.id ?: return; val p = project.update(id) { it.copy(keyColor = null) }; viewModelScope.launch { val b = player.still(p, time, 360) ?: return@launch; val cx = (x * b.width).toInt(); val cy = (y * b.height).toInt(); var r = 0; var g = 0; var bl = 0; var n = 0; for (dy in -2..2) for (dx in -2..2) { val c = b.getPixel((cx + dx).coerceIn(0, b.width - 1), (cy + dy).coerceIn(0, b.height - 1)); r += c shr 16 and 255; g += c shr 8 and 255; bl += c and 255; n++ }; done(0xFF000000.toInt() or (r / n shl 16) or (g / n shl 8) or (bl / n)) } }

    // ---- background work ----
    fun cancelTask() { stop.on = true; taskJob?.cancel(); task = null }
    private fun run(label: String?, f: suspend () -> Unit) { val j = viewModelScope.launch { if (label != null) task = Task(label); try { f() } catch (e: Exception) { if (e !is kotlinx.coroutines.CancellationException) { Log.e("VidKiln", label ?: "task", e); snack = Snack(e.message ?: "That did not work.") } } finally { if (label != null && task?.label == label) task = null } }; if (label != null) taskJob = j }
    /** Runs a [Bake] job on a worker with progress. The result callback runs on the main thread. */
    fun <T> bake(label: String, work: (Bake) -> T, ok: (T) -> Unit) {
        player.pause(); val me = Halt(); stop = me; task = Task(label, 0f)
        val wake = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vidkiln:bake").apply { setReferenceCounted(false) }  // these jobs outlast the screen, and a sleeping phone stops them
        taskJob = viewModelScope.launch { try { wake.acquire(6 * 3600_000L); val r = withContext(Dispatchers.Default) { work(Bake(ctx, store.media(rootId), { v -> if (stop === me && !me.on) task = task?.copy(progress = v) }, { me.on })) }; if (!me.on) ok(r) } catch (_: Cancelled) { } catch (_: kotlinx.coroutines.CancellationException) { } catch (e: Throwable) { Log.e("VidKiln", label, e); snack = Snack(if (e is OutOfMemoryError) "This phone ran out of memory for that." else e.message ?: "$label failed.") } finally { wake.release(); if (stop === me && (!me.on || task?.label == label)) task = null } }  // a cancelled job ends a little later, when the card may already be another one's
    }
    private val baking = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun makeProxies(p: Project) { if (!prefs.proxies) return; val home = rootId; viewModelScope.launch(Dispatchers.Default) { val todo = p.all.mapNotNull { it.src }.filter { it.video && it.proxy == null && it.alpha.isEmpty() && (min(it.w, it.h) > 1080 || it.fps > 61) }.distinctBy { it.uri }; for (s in todo.toList()) { if (!baking.add(s.uri)) continue; try { while (task != null || player.playing.value) delay(1500); if (!isActive || closed || rootId != home) return@launch; val f = runCatching { Bake(ctx, store.media(home), {}, { !isActive }).proxy(s) }.getOrNull() ?: continue; withContext(Dispatchers.Main) { if (closed || rootId != home) return@withContext
        fun fix(q: Project): Project { val ids = q.all.filter { it.src?.uri == s.uri && it.src?.proxy == null }.map { it.id }.toSet(); return if (ids.isEmpty()) q else q.update(ids) { it.copy(src = it.src?.copy(proxy = f)) } }
        (rootHistory + history).forEach { it.amend(::fix) }; nest = nest.map { (q, id) -> fix(q) to id }; project = fix(project); steps++; player.setProject(project); save() } } finally { baking.remove(s.uri) } } } }

    /** The item as it was while it still played [uri], from the undo steps: the newest one, but this very item before any other. */
    private fun past(id: String, uri: String): Item? { var hit: Item? = null; fun look(p: Project) { for (i in p.all) { if (i.src?.uri == uri && (i.id == id || hit?.id != id)) hit = i; i.group?.let(::look) } }; (rootHistory + history).forEach { h -> h.amend { q -> look(q); q } }; return hit }
    /** What a reversed or painted copy was made from, and the style that had. Looking at the file again would lose a transparency setting made by hand. */
    private suspend fun source(it: Item, s: Src): Pair<Src, String?>? { val was = past(it.id, s.original ?: return null); return withContext(Dispatchers.IO) { val b = Bake(ctx, store.media(rootId), {}, { false }); if (was == null) b.source(s)?.let { n -> n to null } else if (Probe.src(ctx, was.src!!.uri) == null) null else was.src to was.style } }

    fun reverse() { val it = item ?: return; val s = it.src ?: return
        fun flip(n: Src, style: String? = null) = edit("Reverse") { p -> p.update(it.id) { i -> i.copy(src = n, style = style /* of a reversed copy, "original" is the painted clip, not the unpainted one */, trimIn = (s.dur - i.trimIn - i.srcSpan).coerceIn(0, max(0, n.dur - i.srcSpan)), stab = null, mask = if (i.mask.ai == "matte") i.mask.copy(ai = "", file = null) else i.mask, curve = i.curve.map { c -> CurvePt(1 - c.x, c.s) }.reversed()) } }
        if (s.original != null && "reverse_" in s.uri) { run("Restoring") { val (o, style) = source(it, s) ?: error("The original clip is missing"); withContext(Dispatchers.Main) { flip(o, style) } } } else bake("Reversing", { b -> b.reverse(s) }) { flip(it) } }
    fun transcode(short: Int) { val it = item ?: return; val s = it.src ?: return; bake("Converting", { b -> b.transcode(s, short) }) { n -> edit("Convert clip") { p -> p.update(it.id) { i -> i.copy(src = if (i.style == null) n else n.copy(original = s.original)) } } } }
    fun stabilize() { val it = item ?: return; val s = it.src ?: return; if (it.stab != null) { edit("Remove stabilization") { p -> p.update(it.id) { i -> i.copy(stab = null) } }; return }; bake("Analyzing motion", { b -> b.stabilize(s, it.trimIn, it.trimIn + it.srcSpan) }) { f -> edit("Stabilize") { p -> p.update(it.id) { i -> i.copy(stab = f) } } } }
    fun splitVocals() { val it = item ?: return; val s = it.src ?: return; bake("Separating vocals", { b -> b.vocals(s, it.trimIn, it.srcSpan) }) { (v, m) -> edit("Separate vocals") { p -> Edit.addAudio(Edit.addAudio(p.update(it.id) { i -> i.copy(muted = true) }, sounding(it, v, "Vocals")), sounding(it, m, "Music")) } } }
    /** A new sound that takes the place of [it]: same time, speed, loop, volume and effects. */
    private fun sounding(it: Item, s: Src, name: String) = Item(kind = Kind.AUDIO, src = s, name = name, start = it.start, dur = it.dur, speed = it.speed, curve = it.curve, span = it.span, keepPitch = it.keepPitch, loop = it.loop, eq = it.eq, reverb = it.reverb, voice = it.voice, spatial = it.spatial, duck = it.duck, keys = it.keys.filterKeys { k -> k in SoundKeys }, props = it.props.filterKeys { k -> k in SoundKeys })
    /** Speaks this item's sound again in a preset voice. The original stays where it is, muted. */
    fun aiVoice(id: String) { val it = item ?: return; val s = it.src ?: return; bake("Changing the voice", { b -> b.aiVoice(s, it.trimIn, it.srcSpan, id) }) { v -> edit("AI voice") { p -> Edit.addAudio(p.update(it.id) { i -> i.copy(muted = true) }, sounding(it, v, "AI voice").let { n -> n.copy(voice = "", keys = n.keys - "pitch", props = n.props - "pitch") /* the preset is the voice now */ }) } } }
    /** Only the used part of a clip is enlarged. The unpainted original of a styled clip has the old times, so it goes unless they stay the same. */
    fun aiUpscale() { val it = item ?: return; val s = it.src ?: return; val from = if (s.video) it.trimIn else 0L; val keep = it.style != null && from == 0L
        bake("Upscaling", { b -> b.upscale(s, from, min(s.dur, it.trimIn + it.srcSpan) - from) to if (from > 0) b.later(it, from) else it }) { (n, q) -> edit("AI upscale") { p -> p.update(it.id) { i -> i.copy(src = if (keep) n.copy(original = s.original) else n, trimIn = i.trimIn - from, stab = q.stab, mask = q.mask, style = if (keep) i.style else null) } }; makeProxies(project) } }
    fun neuralStyle(id: String?, custom: Uri? = null) { val it = item ?: return; val s = it.src ?: return
        if (id == null && custom == null) { if (it.style == null || s.original == null) return; run("Restoring") { val (n) = source(it, s) ?: error("The original is missing"); withContext(Dispatchers.Main) { edit("Remove AI style") { p -> p.update(it.id) { i -> i.copy(src = n, style = null) } } } }; return }
        val was = if (it.style != null && s.original != null) past(it.id, s.original)?.src else null
        bake("Painting frames", { b -> val base = was ?: if (it.style != null && s.original != null) b.source(s) ?: error("The original is missing") else s; b.style(base, if (custom != null) com.riyadm.vidkiln.engine.media.Images.load(ctx, custom.toString(), 512)!! else b.styleImage(id!!)) }) { n -> edit("AI style") { p -> p.update(it.id) { i -> i.copy(src = n, style = id ?: "custom") } } } }
    fun matte(strokes: List<MaskStroke>, forward: Boolean) { val it = item ?: return; val s = it.src ?: return; val at = it.srcTime(rel(it)); bake(if (s.video && forward) "Tracking the object" else "Selecting", { b -> b.matte(s, strokes, at, it.trimIn, it.trimIn + it.srcSpan, forward) }) { f -> edit("Magic mask") { p -> p.update(it.id) { i -> i.copy(mask = i.mask.copy(ai = "matte", file = f, strokes = strokes)) } } } }
    fun track(cx: Float, cy: Float, r: Float) { val it = item ?: return; val p = project; val t = time; if (t < it.start || t >= it.end) { snack = Snack("Move the playhead onto this layer first."); return }; overlay = "normal"; bake("Tracking", { b -> b.track(p, it.id, cx, cy, r, t, it.end) }) { k -> if (k == null) snack = Snack("There was nothing clear to follow. Try a spot with more contrast.") else edit("Tracking") { q -> q.update(it.id) { i -> i.copy(keys = i.keys + k) } } } }
    fun reframe() { val it = item ?: return; val p = project; bake("Finding the subject", { b -> b.reframe(p, it) }) { k -> if (k != null) edit("Auto reframe") { q -> q.update(it.id) { i -> i.copy(fit = "fill", keys = i.keys + k) } } } }
    fun removeSilence(db: Float, minS: Float, pad: Float) { val it = item ?: return; val p = project; bake("Listening for silence", { b -> b.silence(p, it.id, db, (minS * 1e6f).toLong(), (pad * 1e6f).toLong()) }) { c -> if (c.isEmpty()) snack = Snack("No silent parts found at this level.") else { edit("Remove silence") { q -> val i = q.find(it.id) ?: return@edit q; if (q.isMain(i.id)) Transcript.cut(q, c.map { r -> i.start + r.first..i.start + r.last }) else Edit.cutRanges(q, i.id, c) }; snack = Snack("Removed ${c.size} silent ${if (c.size == 1) "part" else "parts"} (${timecode(c.sumOf { r -> r.last - r.first })})", true) } } }
    fun beats(sens: Float, every: Int, done: (Float) -> Unit = {}) { val it = item ?: return; bake("Finding beats", { b -> b.beats(it, sens) }) { (t, bpm) -> if (t.size < 2) snack = Snack("No steady beat found.") else { edit("Beat markers") { p -> p.copy(markers = (p.markers.filter { m -> m.name != "beat" || m.t !in it.start..it.end } + t.filterIndexed { i, _ -> i % every == 0 }.map { x -> Marker(x, "beat", 1) }).sortedBy { m -> m.t }) }; done(bpm); snack = Snack("${t.size / every} beat markers at ${bpm.toInt()} BPM") } } }
    /** Sets the master volume so the mix lands on the level social apps play at. */
    fun matchLoudness(target: Float = -14f) { val p = project; bake("Measuring loudness", { b -> b.loudness(p) }) { l -> if (l == null) snack = Snack("This project has no sound to measure.") else { val g = Math.pow(10.0, (target - l) / 20.0).toFloat(); edit("Match loudness") { q -> q.copy(set = q.set.copy(autoVolume = false, master = g.coerceIn(0f, 2f))) }; snack = Snack(if (g > 2.05f) "Turned up as far as it goes. The mix is still quieter than %.0f LUFS.".format(target) else "Mix set from %.1f to %.0f LUFS".format(l, target), true) } } }
    fun cutToBeats() { val m = project.markers.filter { it.name == "beat" }.map { it.t }; val vis = project.main; if (m.size < 2 || vis.isEmpty()) { snack = Snack("Add beat markers first."); return }; edit("Fit clips to beats") { p -> var q = p.copy(main = p.main.map { it.copy(trans = null) }).laidOut(); for (i in q.main.indices) { val c = q.main[i]; val end = m.filter { b -> b > c.start + 200_000 }.minByOrNull { b -> kotlin.math.abs(b - c.end) } ?: continue; q = Edit.setDuration(q, c.id, end - c.start) }; q } }

    /** Speech to caption layers. */
    fun captions(id: String?, lang: String, translate: Boolean, words: Int, style: TextStyle?) {
        val p = project; var w: Whisper? = null
        bake("Writing captions", { b -> val me = stop; val pcm = b.speechPcm(p, id); val e = Whisper(ctx, prefs.speech) { v -> if (stop === me) task = task?.copy(progress = .15f + v * .0085f) }; w = e; val watch = Thread { while (!me.on) try { Thread.sleep(200) } catch (_: InterruptedException) { return@Thread }; e.cancel() }.also { it.start() }; try { e.run(pcm, lang, translate) } finally { watch.interrupt(); watch.join(); e.close() } }) { s ->
            if (s.isEmpty()) { snack = Snack("No speech found."); return@bake }; val off = if (id == null) 0 else p.find(id)?.start ?: 0; addCaptions(lines(s.map(::tighten), words).map { l -> Triple(off + l.first().a, off + l.last().b, l) }, style)
        }
    }
    /** The recognizer stretches words over the silence or music around them. Nobody says "the" for a second, so long words shrink towards their neighbours. */
    fun tighten(s: List<Word>): List<Word> = s.mapIndexed { i, w -> val cap = 300_000L + w.s.length * 70_000L; if (w.b - w.a <= cap) w else if (i == 0) w.copy(a = w.b - cap) else w.copy(b = w.a + cap) }
    /** Breaks sentences into caption lines at punctuation, pauses or a word limit. */
    fun lines(s: List<List<Word>>, words: Int): List<List<Word>> { val out = ArrayList<List<Word>>(); val cap = if (words > 0) words else 7; for (q in s) { var cur = ArrayList<Word>(); for ((i, w) in q.withIndex()) { cur += w; val next = q.getOrNull(i + 1); val br = cur.size >= cap || next == null || next.a - w.b > 600_000 || (words == 0 && cur.size >= 3 && w.s.last() in ".?!,;:।") || (words == 0 && cur.sumOf { it.s.length + 1 } > 34); if (br) { out += cur; cur = ArrayList() } } }; return out }
    private fun addCaptions(c: List<Triple<Long, Long, List<Word>>>, style: TextStyle?) { val base = style ?: CaptionStyles[0].second; edit("Add captions") { p -> val lane = (p.layers.maxOfOrNull { it.lane } ?: -1) + 1; val n = c.mapIndexed { i, (a, b, w) -> val end = min(max(b, a + 300_000), c.getOrNull(i + 1)?.first ?: Long.MAX_VALUE); Item(kind = Kind.TEXT, caption = true, start = a, dur = (end - a).coerceAtLeast(Edit.MIN), lane = lane, text = base.copy(text = w.joinToString(" ") { it.s }), words = w.map { Word(it.a - w.first().a, it.b - w.first().a, it.s) }, props = mapOf("y" to .32f)) }; p.copy(layers = Edit.settle(p.layers + n)) }; snack = Snack("${c.size} captions added", true) }
    fun importSubs(u: Uri) = run("Reading subtitles") { val t = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() } }.let { b -> if (b.size > 1 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) String(b, Charsets.UTF_16) else String(b, Charsets.UTF_8) }; val c = Subs.parse(t); check(c.isNotEmpty()) { "No subtitles were found in that file." }; withContext(Dispatchers.Main) { addCaptions(c.map { q -> val ws = q.text.split(Regex("\\s+")); val step = (q.b - q.a) / ws.size; Triple(q.a, q.b, ws.mapIndexed { i, w -> Word(q.a + i * step, q.a + (i + 1) * step, w) }) }, null) } }
    fun exportSubs(u: Uri, vtt: Boolean) = run("Saving subtitles") { val c = Subs.of(project); check(c.isNotEmpty()) { "This project has no captions." }; withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(u, "wt")!!.use { it.write((if (vtt) Subs.vtt(c) else Subs.srt(c)).toByteArray()) } }; withContext(Dispatchers.Main) { snack = Snack("Subtitles saved") } }

    /** Offline text to speech through the voices installed on the phone. */
    fun speak(text: String, locale: Locale, voice: String?, pitch: Float, rate: Float, fit: String?) = bake("Creating voice", { val f = File(store.media(rootId), "tts_${System.currentTimeMillis().toString(36)}.wav"); val up = CountDownLatch(1); var ok = false; val tts = TextToSpeech(ctx) { s -> ok = s == TextToSpeech.SUCCESS; up.countDown() }; try { up.await(8, TimeUnit.SECONDS); check(ok) { "No text-to-speech engine is installed on this phone." }; check(tts.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE) { "This voice language is not installed. Add it in Android's text-to-speech settings." }; voice?.let { v -> tts.voices?.find { it.name == v }?.let { tts.voice = it } }; tts.setPitch(pitch); tts.setSpeechRate(rate); val end = CountDownLatch(1); var err = false; tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() { override fun onStart(id: String?) {}; override fun onDone(id: String?) = end.countDown()
@Deprecated("") override fun onError(id: String?) { err = true; end.countDown() } }); check(tts.synthesizeToFile(text, null, f, "vk") == TextToSpeech.SUCCESS) { "The voice engine refused this text." }; end.await(90, TimeUnit.SECONDS); check(!err && f.length() > 100) { "The voice engine could not speak this text." } } finally { tts.shutdown() }; Probe.src(ctx, f.path) ?: error("The spoken audio could not be read") }) { s -> val at = fit?.let { project.find(it)?.start } ?: time; edit("Add voice") { p -> val a = Item(kind = Kind.AUDIO, src = s, name = text.take(24), start = at, dur = s.dur); var q = Edit.addAudio(p, a); if (fit != null) q.find(fit)?.let { i -> q = Edit.place(q, fit, i.copy(dur = s.dur.coerceAtLeast(Edit.MIN), speech = a.id)) }; q } }

    /** Suggests bundled tracks from how fast the edit cuts and how bright the picture is. */
    fun matchMusic(done: (List<String>) -> Unit) = run("Looking at your clips") {
        val p = project; val b = player.still(p, time, 90); var lum = 0f; var sat = 0f; if (b != null) { val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); val h = FloatArray(3); for (c in px) { android.graphics.Color.colorToHSV(c, h); lum += h[2]; sat += h[1] }; lum /= px.size; sat /= px.size }
        val cuts = if (p.main.isEmpty()) 4f else p.mainEnd / 1e6f / p.main.size; val energy = (1 - (cuts / 6f).coerceIn(0f, 1f)) * .6f + sat * .4f; done(MusicMood.entries.sortedBy { (_, m) -> kotlin.math.abs(m.first - energy) + kotlin.math.abs(m.second - lum) * .8f }.map { it.key })
    }
    val painter by lazy { TextPainter(ctx) }
    override fun onCleared() { stop.on = true; if (ready) { flush(); player.release() } }
    companion object {
        private val SoundKeys = (Params.mixer + Params.fades + Params.autoVol + Params.eq + Params.repair + Params.humHz + Params.fxAmount + Params.spatial + Params.duck).map { it.id }.toSet()
        /** Bundled tracks: energy, brightness. */
        val MusicMood = linkedMapOf("Kiln Glow" to (.25f to .5f), "Slow Glaze" to (.15f to .45f), "Rooftop Season" to (.85f to .8f), "Night Drive" to (.6f to .25f), "First Light" to (.1f to .75f), "Sunny Side" to (.7f to .85f), "Heavy Clay" to (.8f to .2f), "Long Road" to (.4f to .65f), "Rise" to (.55f to .3f), "Market Day" to (.65f to .6f), "Pixel Run" to (.95f to .6f), "Drift" to (.05f to .4f), "City Pulse" to (.9f to .4f), "Paper Planes" to (.5f to .8f), "Undertow" to (.3f to .15f), "Golden Hour" to (.45f to .7f))
        val CaptionStyles: List<Pair<String, TextStyle>> = listOf(
            "Clean" to TextStyle(font = "Poppins Bold", size = .062f, shadow = 0xB3000000.toInt(), shadowBlur = .16f, shadowDist = .03f), "Box" to TextStyle(font = "Poppins Bold", size = .055f, bg = 0xD91D1A20.toInt(), bgPad = .3f, bgRound = .3f), "Highlight" to TextStyle(font = "Archivo Black", size = .07f, outline = 0xFF111014.toInt(), outlineW = .07f, hl = "color", caps = true), "Pop box" to TextStyle(font = "Archivo Black", size = .066f, outline = 0xFF111014.toInt(), outlineW = .05f, hl = "box", hlColor = 0xFFFF5A2E.toInt(), caps = true),
            "Karaoke" to TextStyle(font = "Montserrat", bold = true, size = .062f, color = 0xCCFFFFFF.toInt(), hl = "karaoke", shadow = 0xCC000000.toInt()), "One word" to TextStyle(font = "Anton", size = .15f, hl = "single", caps = true, outline = 0xFF111014.toInt(), outlineW = .05f), "Bounce" to TextStyle(font = "Lilita One", size = .075f, hl = "scale", outline = 0xFF111014.toInt(), outlineW = .08f), "Yellow film" to TextStyle(font = "Oswald", size = .058f, color = 0xFFFFE14D.toInt(), shadow = 0xE6000000.toInt(), shadowBlur = .08f), "Typewriter" to TextStyle(font = "Special Elite", size = .055f, bg = 0xE6F6EEDC.toInt(), color = 0xFF2A2320.toInt(), bgPad = .3f, bgRound = .05f))
    }
}
