package com.riyadm.vidkiln.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Whether the scopes show and which one. Kept while the editor moves from clip to clip. */
object ScopeView { var on by mutableStateOf(false); var kind by mutableStateOf("wave") }
private val scopeKinds = listOf(Triple("wave", "Waveform", Icons.Rounded.GraphicEq), Triple("parade", "RGB parade", Icons.Rounded.ViewColumn), Triple("vector", "Vectorscope", Icons.Rounded.Radar), Triple("hist", "Histogram", Icons.Rounded.BarChart))

/** Reads clips from their preview copies, like the preview does. A still would open the originals, and swapping files back and forth restarts the decoder every time. */
private fun Project.light(): Project { fun List<Item>.go() = map { i -> val f = i.src?.proxy; if (f != null && i.src.alpha.isEmpty()) i.copy(src = i.src.copy(uri = f)) else if (i.group != null) i.copy(group = i.group.light()) else i }
    return copy(main = main.go(), layers = layers.go()) }
/** Measures the frame under the playhead: a small still, read off the main thread, at most six times a second and never while playing. */
@Composable fun Scopes(m: EditorModel) { val playing by m.player.playing.collectAsStateWithLifecycle(); val kind = ScopeView.kind; val name = scopeKinds.first { it.first == kind }.second; var img by remember(kind) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(kind, playing) {
        if (!playing) snapshotFlow { m.project }.combine(m.player.position) { p, t -> p to t }.conflate().collect { (p, t) ->
            val b = if (p.dur > 0) m.player.still(if (m.player.useProxy) p.light() else p, t.coerceIn(0, p.dur - 1), 160) else null
            if (b != null) img = withContext(Dispatchers.Default) { ScopeDraw.of(kind, b).asImageBitmap() }; delay(170)
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(96.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF121114))) {
            img?.let { Image(it, "$name of this frame", Modifier.fillMaxSize().alpha(if (playing) .35f else 1f), contentScale = if (kind == "vector") ContentScale.Fit else ContentScale.FillBounds) }
            Text(name, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), style = MaterialTheme.typography.labelSmall, color = Color(0xFFABA5B1))
        }
        Column { scopeKinds.chunked(2).forEach { r -> Row { r.forEach { (id, n, ic) -> IconBtn(ic, n, on = kind == id) { ScopeView.kind = id } } } } }
    }
}

/** Turns pixels into scope pictures. Works on plain ARGB arrays; every result is [width] pixels wide and starts at the top. */
object ScopeDraw {
    const val H = 128; const val SIDE = 192
    private const val GRID = 0xFF2C2A32.toInt(); private const val TRACE = 0xF3F0EC; private val RGB = intArrayOf(0xFF5C57, 0x46C97A, 0x5A8BFF)

    fun of(kind: String, b: Bitmap): Bitmap { val w = b.width; val px = IntArray(w * b.height); b.getPixels(px, 0, w, 0, 0, w, b.height); val o = pixels(kind, px, w); val ow = width(kind, w); return Bitmap.createBitmap(o, ow, o.size / ow, Bitmap.Config.ARGB_8888) }
    fun width(kind: String, w: Int) = when (kind) { "vector" -> SIDE; "hist" -> 256; "parade" -> w * 3 + 8; else -> w }
    fun pixels(kind: String, px: IntArray, w: Int): IntArray = when (kind) { "vector" -> vector(px); "hist" -> hist(px); "parade" -> parade(px, w); else -> grid(w).also { o -> trace(o, w, 0, px, w, TRACE) { c -> luma(c) } } }

    private fun luma(c: Int) = ((c shr 16 and 255) * 54 + (c shr 8 and 255) * 183 + (c and 255) * 19) shr 8
    /** Lines at 0, 25, 50, 75 and 100 percent. */
    private fun grid(w: Int) = IntArray(w * H).also { o -> for (k in 0..4) { val y = k * (H - 1) / 4; o.fill(GRID, y * w, y * w + w) } }
    /** Adds light of a colour to a pixel. */
    private fun light(o: IntArray, i: Int, c: Int, a: Float) { val p = o[i]; fun ch(s: Int) = min(255, (p shr s and 255) + ((c shr s and 255) * a).toInt()) shl s
        o[i] = 0xFF000000.toInt() or ch(16) or ch(8) or ch(0) }
    /** Levels of each picture column, brighter where more pixels share a level. */
    private inline fun trace(o: IntArray, ow: Int, left: Int, px: IntArray, w: Int, color: Int, level: (Int) -> Int) {
        val n = IntArray(w * H); for (i in px.indices) if (px[i] ushr 24 > 0) n[(255 - level(px[i])) * (H - 1) / 255 * w + i % w]++
        val k = 14f / max(1, px.size / w); for (i in n.indices) if (n[i] > 0) light(o, i / w * ow + left + i % w, color, .18f + .82f * (1 - exp(-n[i] * k)))
    }
    private fun parade(px: IntArray, w: Int): IntArray { val ow = width("parade", w); val o = grid(ow); for (c in 0..2) trace(o, ow, c * (w + 4), px, w, RGB[c]) { p -> p shr (16 - c * 8) and 255 }; return o }
    private fun hist(px: IntArray): IntArray { val o = grid(256); val n = Array(3) { IntArray(256) }; for (p in px) if (p ushr 24 > 0) for (c in 0..2) n[c][p shr (16 - c * 8) and 255]++
        val top = max(1, n.maxOf { l -> (1..254).maxOf { l[it] } }) // Clipped blacks and whites would flatten everything else.
        for (c in 0..2) for (x in 0..255) { val h = ((n[c][x].toFloat() / top).coerceAtMost(1f).pow(.6f) * (H - 1)).roundToInt(); for (y in H - h until H) light(o, y * 256 + x, RGB[c], .62f) }; return o }
    private fun vector(px: IntArray): IntArray { val o = IntArray(SIDE * SIDE); val m = SIDE / 2; val r = m - 6
        fun at(c: Int): Int { val x = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255; val u = (-.1146f * x - .3854f * g + .5f * b) / 127.5f; val v = (.5f * x - .4542f * g - .0458f * b) / 127.5f; return (m - v * r).roundToInt().coerceIn(0, SIDE - 1) * SIDE + (m + u * r).roundToInt().coerceIn(0, SIDE - 1) }
        for (a in 0 until 720) { val f = a * PI / 360; o[(m + sin(f) * r).roundToInt() * SIDE + (m + cos(f) * r).roundToInt()] = GRID }; for (k in m - r..m + r) { o[m * SIDE + k] = GRID; o[k * SIDE + m] = GRID }
        for (k in 0..r) { val f = 123 * PI / 180; o[(m - sin(f) * k).roundToInt() * SIDE + (m + cos(f) * k).roundToInt()] = 0xFF6A5648.toInt() } // Skin of every tone lies along this line.
        val n = IntArray(SIDE * SIDE); for (p in px) if (p ushr 24 > 0) n[at(p)]++; val k = 900f / max(1, px.size)
        for (i in n.indices) if (n[i] > 0) { val u = (i % SIDE - m) / r.toFloat() * 127.5f; val v = (m - i / SIDE) / r.toFloat() * 127.5f; fun ch(x: Float) = (150 + x).roundToInt().coerceIn(40, 255)
            light(o, i, ch(1.5748f * v) shl 16 or (ch(-.1873f * u - .4681f * v) shl 8) or ch(1.8556f * u), .35f + .65f * (1 - exp(-n[i] * k))) }
        for (c in intArrayOf(0xBF0000, 0xBFBF00, 0x00BF00, 0x00BFBF, 0x0000BF, 0xBF00BF)) { val q = at(c); for (d in -3..3) for (i in intArrayOf(q + d - 3 * SIDE, q + d + 3 * SIDE, q + d * SIDE - 3, q + d * SIDE + 3)) if (i in o.indices) o[i] = c or 0xFF404040.toInt() } // Targets for 75 percent color bars.
        return o }
}
