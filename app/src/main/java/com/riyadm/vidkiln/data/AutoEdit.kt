package com.riyadm.vidkiln.data

import android.net.Uri
import com.riyadm.vidkiln.App
import com.riyadm.vidkiln.engine.media.Probe
import com.riyadm.vidkiln.export.Bake
import com.riyadm.vidkiln.model.*
import kotlin.math.max
import kotlin.math.min

/** Turns a handful of picked clips into a finished edit, either inside a template or cut to one of the bundled tracks. */
object AutoEdit {
    class Pace(val id: String, val label: String, val note: String, val beats: Int, val music: String, val trans: List<String?>, val td: Long, val zoom: Float)
    val paces = listOf(
        Pace("calm", "Calm", "Long shots and soft fades", 8, "First Light", listOf("fade"), 800_000, .08f),
        Pace("steady", "Steady", "A cut every bar", 4, "Golden Hour", listOf("slideleft", null, "zoomin", null), 400_000, .06f),
        Pace("fast", "Fast", "Quick cuts on the beat", 2, "Rooftop Season", listOf(null, "whipleft", null, "zoomin", null, "flashw"), 260_000, .05f),
    )

    /** Reads picked files and keeps them readable: a lasting permission, or a copy when that is not possible. */
    fun sources(app: App, project: String, uris: List<Uri>): List<Src> = uris.mapNotNull { u ->
        app.store.persist(u); val held = u.scheme != "content" || app.contentResolver.persistedUriPermissions.any { it.uri == u && it.isReadPermission }
        Probe.src(app, u.toString())?.let { s -> if (app.prefs.copyMedia || !held) runCatching { app.store.copyIn(project, s) }.getOrDefault(s) else s }
    }.filter { it.video || it.w > 0 }

    /** Puts clips into the empty slots of a template in time order. Slots without a clip stay as they are. */
    fun fill(p: Project, s: List<Src>): Project {
        val slots = p.all.filter { it.mustReplace && it.kind != Kind.AUDIO }.sortedBy { it.start }.map { it.id }.toList()
        return slots.zip(s).fold(p) { q, (id, src) -> Edit.replace(q, id, src).update(id) { it.copy(fill = "", mustReplace = false, backdrop = "blur") } }.laidOut()
    }

    /** Frame shape that suits most of the clips. */
    fun shape(s: List<Src>): Pair<Int, Int> { val tall = s.count { it.dh > it.dw * 1.1f }; val wide = s.count { it.dw > it.dh * 1.1f }; return if (tall > wide) 1080 to 1920 else if (wide > 0) 1920 to 1080 else 1080 to 1080 }

    fun build(app: App, id: String, s: List<Src>, pace: Pace, w: Int, h: Int, name: String, keepSound: Boolean): Project {
        val song = Probe.src(app, "asset:music/${pace.music}.ogg")!!.copy(name = pace.music, audio = true, video = false); val track = Item(kind = Kind.AUDIO, name = pace.music, src = song, dur = song.dur)
        val found = runCatching { Bake(app, app.store.media(id), {}, { false }).beats(track, .5f).first }.getOrDefault(emptyList()); val beats = if (found.size > 8) found else List(64) { it * 500_000L }
        // Several shots from long videos when only a few clips were picked.
        val rough = (beats[8] - beats[0]) / 8 * pace.beats; val room = if (s.size <= 3) 4 else if (s.size <= 6) 2 else 1; val takes = s.map { if (it.video) (it.dur / (rough * 3 / 2)).toInt().coerceIn(1, room) else 1 }
        val shots = (0 until room).flatMap { k -> s.indices.filter { takes[it] > k }.map { it to k } }
        val step = (beats.last() - beats.first()) / (beats.size - 1); fun beat(i: Int) = if (i < beats.size) beats[i] else beats.last() + (i - beats.size + 1) * step
        val cuts = listOf(0L) + (1..shots.size).map { beat(it * pace.beats) }
        val tr = shots.indices.map { i -> if (i == shots.lastIndex) null else pace.trans[i % pace.trans.size]?.let { t -> Trans(t, min(pace.td, (cuts[i + 1] - cuts[i]) / 2)) } }
        val main = shots.mapIndexed { i, (k, take) ->
            val x = s[k]; val want = cuts[i + 1] - cuts[i] + (tr.getOrNull(i - 1)?.dur ?: 0) / 2 + (tr[i]?.dur ?: 0) / 2; val z = 1 + pace.zoom; val zoomIn = i % 2 == 0
            if (x.video) { val sp = (x.dur.toFloat() / want).coerceIn(.4f, 1f); val span = (want * sp).toLong(); val mid = x.dur * (take + 1) / (takes[k] + 1); Item(kind = Kind.VIDEO, src = x, speed = sp, dur = min(want, (x.dur / sp).toLong()), trimIn = (mid - span / 2).coerceIn(0, max(0, x.dur - span)), fit = "fill", backdrop = "blur", muted = !keepSound, trans = tr[i]) }
            else Item(kind = Kind.IMAGE, src = x, dur = want, fit = "fill", trans = tr[i], keys = mapOf("zoom" to listOf(Key(0, if (zoomIn) 1f else z), Key(want, if (zoomIn) z else 1f))))
        }
        val now = System.currentTimeMillis(); val q = Project(id = id, name = name, created = now, modified = now, w = w, h = h, main = main).laidOut(); val len = q.mainEnd
        return q.copy(audio = listOf(track.copy(dur = if (len > song.dur) len else min(len, song.dur), loop = len > song.dur, props = mapOf("fo" to 1.5f) + if (keepSound) mapOf("vol" to .45f) else emptyMap())), markers = beats.filter { it < len }.map { Marker(it, "beat", 1) }, set = Settings(vOut = 600_000))
    }
}
