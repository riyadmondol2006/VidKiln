package com.riyadm.vidkiln.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.riyadm.vidkiln.engine.Fonts
import com.riyadm.vidkiln.engine.Player
import com.riyadm.vidkiln.engine.Stickers
import com.riyadm.vidkiln.engine.Titles
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Transitions
import com.riyadm.vidkiln.model.*
import kotlinx.coroutines.delay

/** Browser tiles rendered by the real engine, so a preview shows exactly what will be applied. */
object ArtCache { val map = HashMap<String, ImageBitmap>(); var base = "" }

@Composable fun EngineArt(m: EditorModel, key: String, build: (Project) -> Project, at: Long? = null) {
    val p = m.project; val t = remember { m.time }; val host = p.main.find { t >= it.start && t < it.end }; val stamp = "${p.id}|${host?.id}|${host?.src?.uri}|${t / SEC}"; if (ArtCache.base != stamp) { ArtCache.base = stamp; ArtCache.map.keys.filter { !it.startsWith("tr:") && !it.startsWith("bg.") }.forEach { ArtCache.map.remove(it) } }
    val img by produceState(ArtCache.map[key], key, stamp) { if (value == null) { delay(30); if (m.player.playing.value) return@produceState
        val still = host != null && at == null; val base = if (still) Project(w = 160, h = 160, main = listOf(host!!.copy(id = host.id, start = 0, fx = emptyList(), lut = null, graphic = null, trans = null, animIn = null, animOut = null, animLoop = null, fit = "fill", keys = emptyMap(), props = emptyMap(), mask = Mask(), keyColor = null, stab = null))) else Project(w = 160, h = 160, main = listOf(Item(kind = Kind.COLOR, fill = "bg.mesh", dur = 3 * SEC)))
        value = m.player.withRenderer { r -> val q = build(base).laidOut(); val f = r.render(q, at ?: if (still) t - host!!.start else SEC, 160, 160, false); val b: Bitmap = Player.grab(f.w, f.h) { Gl.read(f, it) }; r.pool.put(f); b.asImageBitmap() }?.also { ArtCache.map[key] = it } } }
    img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
}
fun setProject(s: SavedFx) = { p: Project -> p.copy(layers = listOf(Item(kind = Kind.EFFECT, dur = 60 * SEC * 60, fx = s.fx, props = s.props, keys = s.keys, lut = s.lut))) }
fun effectProject(id: String) = { p: Project -> val f = Fx(id); p.copy(layers = listOf(Item(kind = Kind.EFFECT, dur = 60 * SEC * 60, fx = listOf(f)))) }
fun lookProject(id: String) = { p: Project -> p.copy(main = p.main.map { it.copy(lut = id) }) }
fun transProject(id: String) = { _: Project -> Project(w = 160, h = 160, main = listOf(Item(kind = Kind.COLOR, fill = "grad:#FF7A3D,#7A1E4E@60", dur = 3 * SEC, trans = Trans(id, SEC, if (Transitions.get(id)?.color == true) 0xFFFF5A2E.toInt() else 0xFF000000.toInt(), text = "Title")), Item(kind = Kind.COLOR, fill = "grad:#21C296,#1B2C6B@60", dur = 3 * SEC))) }
const val TRANS_AT = 2 * SEC + 480_000

@Composable fun StickerArt(id: String, tint: Int? = null, live: Boolean = false) { var t by remember { mutableFloatStateOf(.55f) }; if (live && Stickers.moves(id)) LaunchedEffect(id) { val a = withFrameNanos { it }; while (true) withFrameNanos { t = (it - a) / 1e9f } }
    Canvas(Modifier.fillMaxSize().padding(8.dp)) { val a = Stickers.aspect(id); val w = minOf(size.width, size.height * a); val h = w / a; drawContext.canvas.nativeCanvas.let { c -> c.save(); c.translate((size.width - w) / 2, (size.height - h) / 2); Stickers.draw(c, id, w, h, t, tint); c.restore() } } }
@Composable fun TitleArt(m: EditorModel, id: String) = Canvas(Modifier.fillMaxSize()) { val n = drawContext.canvas.nativeCanvas; n.drawColor(0xFF3A3742.toInt()); Titles.draw(n, id, size.width, size.height, 1.4f, 3.2f, "", null) { Fonts.get(m.ctx, it) } }

/** Whether a color changes a drawing: it is drawn small in two colors at a few moments and compared. */
private fun differs(w: Int, h: Int, draw: (android.graphics.Canvas, Float, Int) -> Unit): Boolean = listOf(.3f, .9f, 1.7f, 2.6f).any { t -> val (a, b) = listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()).map { c -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { draw(android.graphics.Canvas(it), t, c) } }; !a.sameAs(b) }
private val tints = HashMap<String, Boolean>()
/** Whether a sticker takes a color. Emoji and stickers with fixed colors do not. */
fun tintable(id: String?): Boolean = id != null && Stickers.get(id) != null && tints.getOrPut(id) { val w = 48 * Stickers.aspect(id); differs(w.toInt(), 48) { c, t, v -> Stickers.draw(c, id, w, 48f, t, v) } }
fun titleTints(m: EditorModel, id: String): Boolean = tints.getOrPut("title:$id") { differs(96, 96) { c, t, v -> Titles.draw(c, id, 96f, 96f, t, 3.2f, "", v) { Fonts.get(m.ctx, it) } } }
