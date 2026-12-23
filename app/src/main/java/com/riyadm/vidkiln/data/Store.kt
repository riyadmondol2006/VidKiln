package com.riyadm.vidkiln.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import com.riyadm.vidkiln.engine.Fonts
import com.riyadm.vidkiln.engine.media.Probe
import com.riyadm.vidkiln.engine.media.openStream
import com.riyadm.vidkiln.model.History
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.Src
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Projects on disk: one folder each with project.json, a few rolling backups, undo history, a thumbnail and generated media. */
class Store(private val ctx: Context) {
    val root = File(ctx.filesDir, "projects").apply { mkdirs() }
    fun dir(id: String) = File(root, id).apply { mkdirs() }
    fun media(id: String) = File(dir(id), "media").apply { mkdirs() }
    fun thumb(id: String) = File(File(root, id), "thumb.jpg")

    class Entry(val project: Project, val thumb: File)
    fun list(): List<Entry> = root.listFiles { f -> f.isDirectory }.orEmpty().mapNotNull { d ->
        // A folder that never got a project file is what an interrupted import or copy leaves behind.
        if (files(d).none { it.exists() }) { if (System.currentTimeMillis() - d.lastModified() > 86_400_000) d.deleteRecursively(); null } else load(d.name)?.let { Entry(it, thumb(d.name)) }
    }
    private fun files(d: File) = listOf(File(d, "project.json")) + (1..KEEP).map { File(d, "backup$it.json") }

    fun load(id: String): Project? {
        val d = File(root, id); val at = "/projects/$id/media/"; val m = File(d, "media").path
        // A backup restored under another user or volume moves the app folder, so own files are looked up where they are now.
        for (f in files(d)) if (f.exists()) runCatching { val p = Project.parse(f.readText()); return if (p.paths().none { at in it && !it.startsWith("$m/") }) p else p.mapPaths { if (it.startsWith("/") && at in it) "$m/" + it.substringAfter(at) else it } }
        return null
    }
    /** Writes to a side file first, so a crash or a full disk never damages the last good copy. */
    @Synchronized fun save(p: Project, history: String? = null): Boolean = runCatching {
        val d = dir(p.id); val f = File(d, "project.json"); val t = File(d, "project.tmp"); t.outputStream().use { o -> o.write(p.encode().toByteArray()); o.fd.sync() }
        val b1 = File(d, "backup1.json"); if (f.exists() && (!b1.exists() || System.currentTimeMillis() - b1.lastModified() !in 0..5 * 60_000)) runCatching { // Losing a backup or the undo list to a full disk must not fail the save itself.
            val n = File(d, "backup.tmp"); try { f.copyTo(n, true); for (i in KEEP downTo 2) File(d, "backup${i - 1}.json").takeIf { it.exists() }?.renameTo(File(d, "backup$i.json")); n.renameTo(b1) } finally { n.delete() } }
        check(t.renameTo(f)); if (history != null) runCatching { val n = File(d, "history.tmp"); try { GZIPOutputStream(n.outputStream()).use { it.write(history.toByteArray()) }; n.renameTo(File(d, "history.gz")) } finally { n.delete() } }; true
    }.getOrDefault(false)
    fun history(id: String): List<History.Step> = runCatching { History.decode(GZIPInputStream(File(File(root, id), "history.gz").inputStream()).use { it.readBytes().decodeToString() }) }.getOrDefault(emptyList())
    /** A cover chosen by the user ([own]) is not replaced by automatic ones. */
    fun saveThumb(id: String, b: Bitmap, own: Boolean = false) { val mark = File(File(root, id), "cover"); if (!has(id) || !own && mark.exists()) return; runCatching { if (own) mark.createNewFile(); val t = File(dir(id), "thumb.tmp"); t.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }; t.renameTo(thumb(id)) } }
    fun has(id: String) = File(File(root, id), "project.json").exists()
    fun delete(id: String) { File(root, id).deleteRecursively() }
    fun size(id: String): Long = File(root, id).walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    fun duplicate(id: String, w: Int? = null, h: Int? = null): Project? { val p = load(id) ?: return null; val n = p.copy(id = com.riyadm.vidkiln.model.uid(), name = "${p.name} copy", created = System.currentTimeMillis(), modified = System.currentTimeMillis(), w = w ?: p.w, h = h ?: p.h); val from = media(id); val to = media(n.id)
        try { from.listFiles()?.forEach { it.copyTo(File(to, it.name), true) }; val q = n.mapPaths { s -> if (s.startsWith(from.path + "/")) to.path + s.removePrefix(from.path) else s }; check(save(q)); thumb(id).takeIf { it.exists() }?.copyTo(thumb(n.id), true); return q } catch (e: Exception) { delete(n.id); throw failed("The project could not be copied", e) } }
    private fun failed(m: String, e: Throwable) = IllegalStateException(if (root.usableSpace < SPARE) FULL else m, e)

    /** Copies files that live in another project's folder into project [id], so deleting that project later breaks nothing here. */
    fun adopt(id: String, q: Project): Project {
        val to = media(id)
        return q.mapPaths { s -> val f = File(s); if (!s.startsWith(root.path + "/") || f.parentFile == to || !f.exists()) s else {
            var g = File(to, f.name); if (g.exists() && g.length() != f.length()) g = File(to, "${com.riyadm.vidkiln.model.uid()}_${f.name}"); if (!g.exists()) put(g) { o -> f.inputStream().use { it.copyTo(o) } }; g.path } }
    }
    /** Fills a side file first, so [f] is either complete or absent. */
    private fun put(f: File, w: (OutputStream) -> Unit) { val t = File(f.path + ".tmp"); try { t.outputStream().use(w); if (!t.renameTo(f)) throw java.io.IOException() } catch (e: java.io.IOException) { throw failed("A file could not be copied into the project", e) } finally { t.delete() } }

    /** Keeps read access to picked media across restarts. */
    fun persist(u: Uri) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
    fun readable(uri: String): Boolean = runCatching { if (uri.startsWith("content:")) ctx.contentResolver.openFileDescriptor(Uri.parse(uri), "r")!!.close() else openStream(ctx, uri).close(); true }.getOrDefault(false)

    /** Copies a picked file into the project so it survives deletion of the original. */
    fun copyIn(id: String, s: Src): Src { val f = File(media(id), "in_${s.uri.hashCode().toUInt().toString(36)}_${s.name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(40)}"); if (!f.exists()) put(f) { o -> openStream(ctx, s.uri).use { it.copyTo(o) } }; return s.copy(uri = f.path) }

    // ---- .kiln files: a zip with project.json, media and fonts ----
    /** Returns how many media files could not be read and are missing from the archive. */
    fun export(p0: Project, out: OutputStream, progress: (Float) -> Unit): Int { val p = p0.dropProxies(); var lost = 0
        val files = LinkedHashMap<String, String>(); fun add(s: String): String { if (s.startsWith("asset:")) return s; return files.getOrPut(s) { "media/${files.size}_" + s.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(48) }.let { "zip:$it" } }
        val names = HashMap<String, String>(); fun walk(q: Project) { for (i in q.all) { i.src?.let { names[it.uri] = it.name; it.original?.let { o -> names[o] = it.name } }; i.group?.let(::walk) } }; walk(p)
        val q = p.mapPaths { s -> val e = names[s]?.substringAfterLast('.', "")?.takeIf { x -> x.length in 2..5 && x.all(Char::isLetterOrDigit) && !s.endsWith(".$x") }; if (e != null && s !in files) { files[s] = "media/${files.size}.$e" }; add(s) }
        val fonts = HashSet<String>(); fun fw(x: Project) { for (i in x.all) { i.text?.font?.takeIf { it.startsWith("user:") }?.let { fonts += it.drop(5).substringAfterLast('/') }; i.group?.let(::fw) } }; fw(p)
        ZipOutputStream(out.buffered()).use { z ->
            z.setLevel(1); z.putNextEntry(ZipEntry("project.json")); z.write(q.encode().toByteArray()); z.closeEntry(); thumb(p.id).takeIf { it.exists() }?.let { z.putNextEntry(ZipEntry("thumb.jpg")); it.inputStream().use { i -> i.copyTo(z) }; z.closeEntry() }
            fonts.forEach { n -> val f = File(Fonts.userDir(ctx), n); if (f.exists()) { z.putNextEntry(ZipEntry("fonts/$n")); f.inputStream().use { it.copyTo(z) }; z.closeEntry() } }
            files.entries.forEachIndexed { i, (s, n) -> runCatching { openStream(ctx, s) }.getOrNull().let { inp -> if (inp == null) lost++ else inp.use { z.putNextEntry(ZipEntry(n)); it.copyTo(z, 1 shl 16); z.closeEntry() } }; progress((i + 1f) / files.size) }
        }
        return lost
    }
    /** Copies at most [max] bytes and stops while the phone still has room to work. */
    private fun InputStream.guarded(o: OutputStream, max: Long) { val b = ByteArray(1 shl 16); var n = 0L; var mark = 0L; while (true) { val k = read(b); if (k < 0) break; n += k; check(n <= max) { "This project file is damaged" }; if (n >= mark) { check(root.usableSpace > SPARE) { FULL }; mark = n + (8L shl 20) }; o.write(b, 0, k) } }
    /** What had to be swapped or left out when a project from another app was opened, by project id. The editor shows it once. */
    val notes = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    /** Opens a .kiln file or a KineMaster project (.kine, or the bare .kmproject inside it), and closes [raw] whatever happens. */
    fun import(raw: InputStream): Project = raw.use(::unpack)
    private fun unpack(raw: InputStream): Project {
        val id = com.riyadm.vidkiln.model.uid(); val m = media(id); var json: String? = null; var seen = false; var n = 0; var other: ByteArray? = null; val extra = HashMap<String, String>(); val fonts = HashMap<String, String>(); val added = ArrayList<File>()
        // Fonts are shared by all projects: one that is already there stays, and a failed import takes its own away again.
        fun font(z: InputStream, base: String): Boolean { if (base.startsWith(".") || base.substringAfterLast('.').lowercase() !in setOf("ttf", "otf")) return false; val f = File(Fonts.userDir(ctx), base); if (!f.exists()) { added += f; put(f) { z.guarded(it, 64L shl 20) }; Fonts.forget("user:$base") }; return true }
        try {
            val inp = raw.buffered(); inp.mark(8); val start = ByteArray(4); var got = 0; while (got < 4) { val k = inp.read(start, got, 4 - got); if (k < 0) break; got += k }; inp.reset()
            if (Kine.isProject(start)) return inp.use { i -> foreign(id, java.io.ByteArrayOutputStream().also { i.guarded(it, 32L shl 20) }.toByteArray(), extra, fonts) }
            ZipInputStream(inp).use { z -> while (true) { val e = z.nextEntry ?: break; val base = e.name.substringAfterLast('/'); check(++n < 20_000) { "This project file is damaged" }; if (base.isEmpty() || base == "." || base == ".." || '\\' in base) continue
                when { e.name == "project.json" -> json = java.io.ByteArrayOutputStream().also { z.guarded(it, 32L shl 20) }.toByteArray().decodeToString(); e.name == "thumb.jpg" -> File(dir(id), "thumb.jpg").outputStream().use { z.guarded(it, 8L shl 20) }
                    e.name.startsWith("fonts/") -> font(z, base); e.name.startsWith("media/") -> { seen = true; File(m, base).outputStream().use { z.guarded(it, Long.MAX_VALUE) } }
                    base.endsWith(".kmproject", true) -> { val b = java.io.ByteArrayOutputStream().also { z.guarded(it, 32L shl 20) }.toByteArray(); if (other == null || Kine.isProject(b)) other = b }  // a Mac adds a "._" twin of every file
                    base.substringAfterLast('.').lowercase() in setOf("ttf", "otf") -> if (font(z, base)) fonts[base.substringBeforeLast('.').lowercase()] = "user:$base"
                    "/contents/" in "/${e.name}" -> { val f = File(m, "km${n}_" + base.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(60)); f.outputStream().use { z.guarded(it, Long.MAX_VALUE) }; extra.put(e.name.substring("/${e.name}".indexOf("/contents/")), f.path)?.let { File(it).delete() } } } } }
            other?.let { if (json == null) return foreign(id, it, extra, fonts) }
            val text = checkNotNull(json) { "This is not a VidKiln or KineMaster project file" }; val p = runCatching { Project.parse(text) }.getOrElse { throw IllegalStateException("This project file is damaged or was made by a newer version of VidKiln", it) }; val now = System.currentTimeMillis(); val q = p.copy(id = id, created = now, modified = now).mapPaths { s -> if (s.startsWith("zip:media/")) File(m, s.substringAfterLast('/')).path else if (s.startsWith("asset:")) s else "missing:$s" }; check(seen || q.all.none { it.src?.uri?.startsWith("/") == true }) { "The project file is incomplete" }; check(save(q)) { FULL }; return q
        } catch (t: Throwable) { delete(id); added.forEach { it.delete(); Fonts.forget("user:${it.name}") }; throw t as? IllegalStateException ?: failed("This project file could not be read", t) }
    }

    private fun foreign(id: String, b: ByteArray, files: Map<String, String>, fonts: Map<String, String>): Project {
        val cache = HashMap<String, Src?>(); val byName = files.entries.groupBy { it.key.substringAfterLast('/').lowercase() }; val own = Fonts.bundled(ctx) + Fonts.user(ctx).map { "user:$it" }; fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        fun find(a: String): Src? {
            val u = Uri.decode(a)
            for (s in listOf(a, u)) { val inside = s.removePrefix("kmm://path-rel/").removePrefix("./"); val hit = files[inside] ?: files["contents/$inside"] ?: byName[inside.substringAfterLast('/').lowercase()]?.singleOrNull()?.value ?: continue; return Probe.src(ctx, hit)?.copy(name = inside.substringAfterLast('/')) }
            // Not packed into the file, but the project may have been made on this very phone.
            val here = when { u.startsWith("content://") -> a; u.startsWith("kmm://media/") -> "content://media/" + u.removePrefix("kmm://media/"); u.startsWith("kmm://path/") -> "/" + u.removePrefix("kmm://path/").trimStart('/'); u.startsWith("/") -> u; else -> return null }
            return if (readable(here)) Probe.src(ctx, here) else null
        }
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val got = runCatching { Kine.read(b, id, System.currentTimeMillis(), { a -> if (a in cache) cache[a] else find(a).also { cache[a] = it } }, { f -> val k = key(Kine.nameOf(f).substringBeforeLast(".ttf").substringBeforeLast(".otf")); fonts.entries.find { key(it.key) == k }?.value ?: own.find { key(it.removePrefix("user:").substringBeforeLast(".ttf").substringBeforeLast(".otf")) == k } ?: own.filter { key(it).length > 3 && k.startsWith(key(it)) }.maxByOrNull { it.length } }, aspect = com.riyadm.vidkiln.engine.Stickers::aspect, width = { t ->
            paint.typeface = Fonts.get(ctx, t.font).let { f -> if (t.bold || t.italic) android.graphics.Typeface.create(f, (if (t.bold) 1 else 0) or (if (t.italic) 2 else 0)) else f }; paint.textSize = 200f; paint.letterSpacing = t.spacing; t.text.lines().maxOf { l -> paint.measureText(l) } / 200f * t.size }) }
            .getOrElse { throw it as? IllegalStateException ?: IllegalStateException("This KineMaster project could not be read", it) }
        check(got.project.all.any()) { "This KineMaster project is empty" }
        got.thumb?.let { t -> runCatching { File(dir(id), "thumb.jpg").writeBytes(t) } }; check(save(got.project)) { FULL }; if (got.notes.isNotEmpty()) notes[id] = got.notes; return got.project
    }

    /** Deletes generated files that neither the project, its undo steps nor its earlier versions refer to. Names are compared, so a moved app folder or a camera address still counts. */
    fun sweep(p: Project, steps: List<Project>) {
        val d = File(root, p.id); val old = files(d).filter { it.exists() }.map { f -> runCatching { Project.parse(f.readText()) }.getOrElse { return } }; val keep = HashSet<String>(); (steps + old + p).forEach { q -> q.paths().mapTo(keep) { it.substringAfterLast('/') } }
        File(d, "media").listFiles()?.filter { it.name !in keep && System.currentTimeMillis() - it.lastModified() > 60_000 }?.forEach { it.delete() }
    }

    companion object { private const val KEEP = 3; private const val SPARE = 50_000_000L; private const val FULL = "Not enough storage. Free some space and try again." }
}

/** Every file reference in a project, nested groups included. */
fun Project.paths(): Set<String> = HashSet<String>().also { l -> mapPaths { l += it; it } }

/** Rewrites every file reference in a project, including nested groups. */
fun Project.mapPaths(f: (String) -> String): Project {
    fun Item.m(): Item = copy(src = src?.let { s -> s.copy(uri = f(s.uri), original = s.original?.let(f), proxy = s.proxy?.let(f)) }, lut = lut?.let { if (it.startsWith("/") || it.startsWith("zip:")) f(it) else it }, stab = stab?.let(f), mask = mask.copy(file = mask.file?.let(f)), group = group?.mapPaths(f))
    return copy(main = main.map { it.m() }, layers = layers.map { it.m() }, audio = audio.map { it.m() })
}
fun Project.dropProxies(): Project { fun Item.m(): Item = copy(src = src?.copy(proxy = null), group = group?.dropProxies())
return copy(main = main.map { it.m() }, layers = layers.map { it.m() }, audio = audio.map { it.m() }) }

/** App preferences. */
class Prefs(c: Context) {
    private val s = c.getSharedPreferences("vidkiln", Context.MODE_PRIVATE)
    var theme: String get() = s.getString("theme", "system")!!; set(v) = s.edit().putString("theme", v).apply()
    var quality: Int get() = s.getInt("quality", 720); set(v) = s.edit().putInt("quality", v).apply()
    var proxies: Boolean get() = s.getBoolean("proxies", true); set(v) = s.edit().putBoolean("proxies", v).apply()
    var copyMedia: Boolean get() = s.getBoolean("copyMedia", false); set(v) = s.edit().putBoolean("copyMedia", v).apply()
    var haptics: Boolean get() = s.getBoolean("haptics", true); set(v) = s.edit().putBoolean("haptics", v).apply()
    var sort: String get() = s.getString("sort", "modified")!!; set(v) = s.edit().putString("sort", v).apply()
    var speech: String? get() = s.getString("speech", null); set(v) = s.edit().putString("speech", v).apply()
    var micSource: String get() = s.getString("mic", "voice")!!; set(v) = s.edit().putString("mic", v).apply()
    var photoDur: Long get() = s.getLong("photoDur", 4_000_000); set(v) = s.edit().putLong("photoDur", v).apply()
    var layerDur: Long get() = s.getLong("layerDur", 4_000_000); set(v) = s.edit().putLong("layerDur", v).apply()
    var transDur: Long get() = s.getLong("transDur", 700_000); set(v) = s.edit().putLong("transDur", v).apply()
    var photoMode: String get() = s.getString("photoMode", "fit")!!; set(v) = s.edit().putString("photoMode", v).apply()
    var welcomed: Boolean get() = s.getBoolean("welcomed", false); set(v) = s.edit().putBoolean("welcomed", v).apply()
    var lastFont: String get() = s.getString("lastFont", "Poppins Bold")!!; set(v) = s.edit().putString("lastFont", v).apply()
    /** Starred asset ids, prefixed by kind ("fx:", "tr:", "st:", "font:", "music:", "lut:"). */
    var stars: Set<String> get() = s.getStringSet("stars", emptySet())!!; set(v) = s.edit().putStringSet("stars", HashSet(v)).apply()
    var curves: Set<String> get() = s.getStringSet("curves", emptySet())!!; set(v) = s.edit().putStringSet("curves", HashSet(v)).apply()
    var colors: List<Int> get() = s.getString("colors", "")!!.split(",").mapNotNull { it.toIntOrNull() }; set(v) = s.edit().putString("colors", v.take(12).joinToString(",")).apply()
    /** Looking for a newer version once a day. */
    var updates: Boolean get() = s.getBoolean("updates", true); set(v) = s.edit().putBoolean("updates", v).apply()
    var updateCheck: Long get() = s.getLong("updateCheck", 0); set(v) = s.edit().putLong("updateCheck", v).apply()
    var updateSkip: Long get() = s.getLong("updateSkip", 0); set(v) = s.edit().putLong("updateSkip", v).apply()
    var updateSkipAt: Long get() = s.getLong("updateSkipAt", 0); set(v) = s.edit().putLong("updateSkipAt", v).apply()
    /** When the app handed an update to Android. Written at once, because the app is about to be closed. */
    var updating: Long get() = s.getLong("updating", 0); set(v) { s.edit().putLong("updating", v).commit() }
    fun raw() = s
    fun reset() = s.edit().clear().apply()
}
