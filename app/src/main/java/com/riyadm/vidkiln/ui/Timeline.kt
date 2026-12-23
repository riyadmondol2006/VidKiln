package com.riyadm.vidkiln.ui

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.data.Previews
import com.riyadm.vidkiln.model.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Timeline view state that must survive panel changes. */
class TimelineState { var pps by mutableFloatStateOf(70f) /* dp per second */; var scrollY by mutableFloatStateOf(0f); var dragging by mutableStateOf(false) }

private class Row(val top: Float, val h: Float, val lane: Int, val kind: Int) // kind 0 main, 1 layer, 2 audio
/** [Dot] is a keyframe diamond or, with vol set, a point on the volume line [Line]. Both are part of the clip body, so a long press on them still moves the clip. */
private sealed interface Hit { open class Body(val it: Item, val row: Row) : Hit; class Dot(it: Item, row: Row, val t: Long, val vol: Boolean) : Body(it, row); class Line(it: Item, row: Row) : Body(it, row); class Edge(val it: Item, val left: Boolean, val row: Row) : Hit; class Cut(val it: Item) : Hit; class Mark(val m: Marker) : Hit; object None : Hit }
/** What a key or volume drag shows: the finger, the key's time in the item (-1 for none) and the volume, if that is what changes. */
private class Grip(val at: Offset, val t: Long, val v: Float?)
private const val GOLD = 0xFFFFC23D.toInt(); private const val INK = 0xFF1D1A20.toInt()

/** The item whose volume line is on show: a selected sound, or any selected clip with sound while the volume panel is open. */
private fun EditorModel.envelope(): Item? = item?.takeIf { i -> !multi && (i.kind == Kind.AUDIO || tool == "volume" && i.kind.timed && (i.src?.audio == true || i.group != null)) }
/** Height of a volume in a row: 200% at the top, 100% in the middle, silence at the bottom. */
private fun volY(v: Float, top: Float, h: Float, d: Float) = top + h / 2 - (v.coerceIn(0f, 2f) - 1) * (h / 2 - 6 * d)

/** The playhead stays centred; the timeline scrolls under it. Everything is drawn on one canvas so long projects stay smooth. */
@Composable fun Timeline(m: EditorModel, st: TimelineState, modifier: Modifier = Modifier, compact: Boolean = false, cuts: Boolean = !compact) {
    val p = m.project; val pos by m.player.position.collectAsStateWithLifecycle(); val ver by m.previews.version.collectAsStateWithLifecycle()
    val den = LocalDensity.current; val haptic = LocalHapticFeedback.current; val c = pal; val dp1 = den.density
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }; val textP = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) } }
    val ruler = 26 * dp1; val mainH = (if (compact) 44 else 56) * dp1; val laneH = 34 * dp1; val gap = 5 * dp1
    val layerLanes = p.layers.map { it.lane }.distinct().sortedDescending(); val audioLanes = p.audio.map { it.lane }.distinct().sorted()
    val rows = remember(p, compact, dp1) { var y = ruler + mainH + gap * 2; val r = arrayListOf(Row(ruler + gap, mainH, 0, 0)); layerLanes.forEach { r += Row(y, laneH, it, 1); y += laneH + gap }; audioLanes.forEach { r += Row(y, laneH, it, 2); y += laneH + gap }; r }
    val contentH = rows.last().let { it.top + it.h } + gap * 3
    // The row of what is selected stays in sight, which matters when a panel leaves little height. The main row never scrolls away.
    var seen by remember { mutableIntStateOf(0) }; val sel = m.item?.takeIf { i -> !p.isMain(i.id) }; val at = sel?.let { i -> rows.firstOrNull { r -> r.kind == (if (i.kind == Kind.AUDIO) 2 else 1) && r.lane == i.lane } }
    LaunchedEffect(contentH, seen) { if (seen > 0 && !st.dragging) st.scrollY = st.scrollY.coerceIn(0f, max(0f, contentH - seen)) }  // more height, or fewer rows, never leaves rows hidden above an empty space
    LaunchedEffect(sel?.id, at?.top, seen) { if (at != null && seen > 0 && !st.dragging) { val first = ruler + mainH + gap * 2; val far = max(0f, at.top - first); st.scrollY = st.scrollY.coerceIn(min(far, max(0f, at.top + at.h + gap - seen)), min(far, max(0f, max(contentH - seen, at.top + at.h + gap - seen)))) } }
    val fills = remember(p.main, p.layers) { (p.main + p.layers).filter { it.kind == Kind.COLOR }.map { it.fill }.distinct() }; LaunchedEffect(fills) { fills.forEach { f -> if (m.previews.fill(f) == null) m.player.still(Project(w = 96, h = 96, main = listOf(Item(kind = Kind.COLOR, fill = f, dur = SEC))), 0, 96)?.let { b -> m.previews.putFill(f, b) } } }
    val cur by rememberUpdatedState(p); val curRows by rememberUpdatedState(rows); val curH by rememberUpdatedState(contentH); val curCuts by rememberUpdatedState(cuts)
    var ghost by remember { mutableStateOf<Pair<String, Offset>?>(null) }; var snapAt by remember { mutableStateOf<Long?>(null) }; var insertAt by remember { mutableStateOf<Int?>(null) }; var grip by remember { mutableStateOf<Grip?>(null) }
    fun tick() { if (m.prefs.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }

    Canvas(modifier.fillMaxSize().clipToBounds().onSizeChanged { seen = it.height }.then(if (compact) Modifier else Modifier.systemGestureExclusion()).semantics { contentDescription = "Timeline, ${p.main.size} clips, ${p.layers.size} layers, ${p.audio.size} audio"; customActions = listOf(CustomAccessibilityAction("Select clip under playhead") { val t = m.time; p.main.find { t >= it.start && t < it.end }?.let { m.selection = setOf(it.id) }; true }, CustomAccessibilityAction("Forward one second") { m.player.seek(m.time + SEC); true }, CustomAccessibilityAction("Back one second") { m.player.seek(m.time - SEC); true }) }
        .pointerInput(Unit) {
            coroutineScope {
                var fling: Job? = null; var tap: Job? = null; var tapAt = Offset.Zero; var tapOn: Pair<String?, String?>? = null
                /** Ends a single tap on the volume line, once it is clear that no second one follows. */
                fun letGo() { if (tapOn == Pair(m.item?.id, m.tool)) { m.selection = emptySet(); m.tool = null } }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false); fling?.cancel(); val wasPlaying = m.player.playing.value; val cx = size.width / 2f; val vt = VelocityTracker(); vt.addPosition(down.uptimeMillis, down.position)
                    val again = tap?.isActive == true && (down.position - tapAt).getDistance() < 24 * dp1; if (tap?.isActive == true) { tap?.cancel(); if (!again) letGo() }
                    fun pxs() = st.pps * dp1 / SEC.toFloat()
fun tx(t: Long) = cx + (t - m.time) * pxs()
                    /** The diamond, volume point or volume line under [o] on the selected item. Areas are 36dp wide and move clear of trim handles and transition buttons. */
                    fun keyAt(i: Item, row: Row, o: Offset): Hit? {
                        val a = tx(i.start); val b = tx(i.end); if (o.x < a || o.x > b) return null; val y = row.top - if (row.kind == 0) 0f else st.scrollY; val env = m.envelope()?.id == i.id
                        var lo = a + 28 * dp1; var hi = b - 28 * dp1; if (row.kind == 0 && curCuts) { val l = cur.main; val k = l.indexOfFirst { it.id == i.id }; if (k > 0) lo = max(lo, tx(l[k - 1].end - (l[k - 1].trans?.dur ?: 0) / 2) + 33 * dp1); if (k in 0 until l.lastIndex) hi = min(hi, tx(i.end - (i.trans?.dur ?: 0) / 2) - 33 * dp1) }
                        var best: Hit? = null; var bd = Float.MAX_VALUE
                        fun near(t: Long, ky: Float, vol: Boolean) { if (t < 0 || t > i.dur) return; val x = tx(i.start + t); val mid = if (lo < hi) x.coerceIn(lo, hi) else (lo + hi) / 2; val e = hypot(o.x - x, o.y - ky); if (abs(o.x - mid) <= 18 * dp1 && abs(o.x - x) <= 46 * dp1 && e < bd) { bd = e; best = Hit.Dot(i, row, t, vol) } }
                        if (o.y >= y + row.h - 25 * dp1) KeyEdit.times(i, if (env) "vol" else null).forEach { t -> near(t, y + row.h - 7 * dp1, false) }
                        if (env) i.keys["vol"]?.forEach { k -> near(k.t, volY(k.v, y, row.h, dp1), true) }
                        if (best == null && env && !i.locked && abs(o.y - volY(i.v("vol", ((o.x - a) / pxs()).toLong()), y, row.h, dp1)) <= 14 * dp1) best = Hit.Line(i, row)
                        return best
                    }
                    fun hit(o: Offset): Hit {
                        val q = cur; if (o.y < 26 * dp1) { q.markers.minByOrNull { abs(tx(it.t) - o.x) }?.let { if (abs(tx(it.t) - o.x) < 14 * dp1) return Hit.Mark(it) }; return Hit.None }
                        val row = curRows.firstOrNull { r -> val y = r.top - if (r.kind == 0) 0f else st.scrollY; o.y >= y - 2 * dp1 && o.y <= y + r.h + 2 * dp1 && (r.kind == 0 || o.y > 26 * dp1 + curRows[0].h + 8 * dp1) } ?: return Hit.None
                        val list = when (row.kind) { 0 -> q.main; 1 -> q.layers.filter { it.lane == row.lane }; else -> q.audio.filter { it.lane == row.lane } }
                        list.find { it.id in m.selection && !m.multi }?.let { i -> val a = tx(i.start); val b = tx(i.end); val g = 22 * dp1; if (o.x in a - g..a + g * .45f) return Hit.Edge(i, true, row); if (o.x in b - g * .45f..b + g) return Hit.Edge(i, false, row) }
                        val own = if (m.multi || m.selection.size != 1) null else list.find { it.id in m.selection }; if (own != null && !curCuts) keyAt(own, row, o)?.let { return it }
                        if (row.kind == 0) q.main.forEachIndexed { k, i -> if (k < q.main.lastIndex) { val x = tx(i.end - (i.trans?.dur ?: 0) / 2); if (abs(o.x - x) < 15 * dp1) return Hit.Cut(i) } }
                        if (own != null && curCuts) keyAt(own, row, o)?.let { return it }
                        return list.find { o.x >= tx(it.start) && o.x <= tx(it.end) }?.let { Hit.Body(it, row) } ?: Hit.None
                    }
                    val h = hit(down.position); val slop = viewConfiguration.touchSlop
                    /** Moves the view when a drag reaches the edge of the screen. */
                    fun edgePull(x: Float): Long { val z = 48 * dp1; return if (x < z) -((z - x) / z * 14 * dp1 / pxs()).toLong() else if (x > size.width - z) ((x - size.width + z) / z * 14 * dp1 / pxs()).toLong() else 0 }

                    if (h is Hit.Edge && !h.it.locked) { // ---- trim ----
                        down.consume(); m.player.pause(); st.dragging = true; val start = cur; var base = 0f; val pts = Edit.snapPoints(start, setOf(h.it.id)) + m.time; val e0 = if (h.left) h.it.start else h.it.end; var lastSnap: Long? = null; val t0 = m.time; var moved = false; var preview = t0
                        while (true) { val ev = awaitPointerEvent(); val ch = ev.changes.first(); if (!ch.pressed) break; ch.consume(); base += ch.positionChangeIgnoreConsumed().x; if (!moved && abs(base) < slop / 2) continue; moved = true; val raw = e0 + (base / pxs()).toLong(); val sn = if (start.set.snapTime && h.row.kind != 0) Edit.snap(pts, raw, (9 * dp1 / pxs()).toLong()) else if (start.set.snapTime) Edit.snap(longArrayOf(m.time) + start.markers.map { it.t }, raw, (9 * dp1 / pxs()).toLong()) else raw
                            if (sn != raw) { if (lastSnap != sn) tick(); lastSnap = sn; snapAt = sn } else { lastSnap = null; snapAt = null }
                            m.edit(if (h.left) "Trim start" else "Trim end", "trim") { if (h.left) Edit.dragLeft(start, h.it.id, sn - e0) else Edit.dragRight(start, h.it.id, sn - e0) }; m.project.find(h.it.id)?.let { i -> preview = if (h.left) i.start else (i.end - 1).coerceAtLeast(i.start) }; m.player.peek(preview) }
                        m.done(); m.player.seek(t0.coerceAtMost(cur.dur)); st.dragging = false; snapAt = null; return@awaitEachGesture
                    }

                    /** True when a drag that starts with [o] belongs to the key or volume line under the finger and not to scrolling. */
                    fun claims(o: Offset): Boolean { val side = abs(o.x) >= abs(o.y); return if (h !is Hit.Body || h.it.locked) false else if (h is Hit.Dot) h.vol || side || curH < size.height else h is Hit.Line && !side && h.it.keys["vol"].isNullOrEmpty() }
                    // ---- wait for the gesture to declare itself: tap, long press, scroll or pinch ----
                    var mode = 0; var over = Offset.Zero; val up = try { withTimeout(viewConfiguration.longPressTimeoutMillis) { while (true) { val ev = awaitPointerEvent(); if (ev.changes.size > 1) { mode = 3; break }; val ch = ev.changes.first(); if (!ch.pressed) { ch.consume(); mode = 1; break }; over += ch.positionChangeIgnoreConsumed(); vt.addPosition(ch.uptimeMillis, ch.position); if (over.getDistance() > slop) { ch.consume(); mode = if (claims(over)) 6 else if (abs(over.x) >= abs(over.y) || curH < size.height) 2 else 4; break } }; true } } catch (_: PointerEventTimeoutCancellationException) { false }
                    if (!up) mode = 5
                    when (mode) {
                        1 -> when (h) {
                            is Hit.Cut -> { m.transAt = h.it.id; m.selection = emptySet(); m.tool = "transition" }
                            is Hit.Mark -> { m.player.seek(h.m.t); m.tool = "markers" }
                            is Hit.Dot -> m.player.seek((h.it.start + h.t).coerceAtMost(h.it.end - 1))
                            is Hit.Line -> if (again) { val t = m.time + ((down.position.x - cx) / pxs()).toLong() - h.it.start; m.edit("Add volume point") { q -> q.update(h.it.id) { KeyEdit.add(it, "vol", t) } }; m.done(); tick() } else { val wait = viewConfiguration.doubleTapTimeoutMillis; tapAt = down.position; tapOn = Pair(h.it.id, m.tool); tap = launch { delay(wait); letGo() } }
                            is Hit.Body -> if (m.multi) { m.selection = if (h.it.id in m.selection) m.selection - h.it.id else m.selection + h.it.id } else { val same = h.it.id in m.selection; m.selection = if (same) emptySet() else setOf(h.it.id); m.tool = null; if (!same && (m.time < h.it.start || m.time >= h.it.end)) m.player.seek(if (m.time < h.it.start) h.it.start else h.it.end - 1) }
                            is Hit.Edge -> { m.selection = emptySet(); m.tool = null }
                            else -> { if (!m.multi) m.selection = emptySet(); val r = curRows[0]; m.tool = if (cur.main.isEmpty() && m.nest.isEmpty() && down.position.y in r.top..r.top + r.h && down.position.x > cx) "media" else null }
                        }
                        2 -> { // scroll time
                            if (wasPlaying) m.player.pause(); var t = m.time.toDouble() - over.x / pxs(); m.player.seek(t.toLong()); while (true) { val ev = awaitPointerEvent(); if (ev.changes.size > 1) break; val ch = ev.changes.first(); vt.addPosition(ch.uptimeMillis, ch.position); if (!ch.pressed) break; ch.consume(); t = (t - ch.positionChangeIgnoreConsumed().x / pxs()).coerceIn(0.0, cur.dur.toDouble()); m.player.seek(t.toLong()) }
                            val v = -vt.calculateVelocity().x; if (abs(v) > 120 * dp1) fling = launch { var last = 0f; AnimationState(0f, v).animateDecay(splineBasedDecay(den)) { val d = value - last; last = value; val n = m.time + (d / pxs()).toLong(); m.player.seek(n); if (n <= 0 || n >= cur.dur) cancelAnimation() } }
                        }
                        4 -> { val lim = max(0f, curH - size.height); st.scrollY = (st.scrollY - over.y).coerceIn(0f, lim); while (true) { val ch = awaitPointerEvent().changes.first(); if (!ch.pressed) break; ch.consume(); st.scrollY = (st.scrollY - ch.positionChangeIgnoreConsumed().y).coerceIn(0f, lim) } }
                        3 -> { var d0 = 0f; val z0 = st.pps; while (true) { val ev = awaitPointerEvent(); val a = ev.changes.filter { it.pressed }; if (a.size < 2) break; val d = abs(a[0].position.x - a[1].position.x).coerceAtLeast(20f); if (d0 == 0f) d0 = d; st.pps = (z0 * d / d0).coerceIn(4f, 900f); a.forEach { it.consume() } } }
                        6 -> if (h is Hit.Body) { // ---- drag a diamond, a volume point or the flat volume line ----
                            val i = h.it; val dot = h as? Hit.Dot; val vol = dot == null || dot.vol; if (dot != null) m.player.pause(); st.dragging = true; val from = dot?.t ?: -1L; val ids = if (vol) setOf("vol") else i.keys.keys; val v0 = if (dot != null) i.v("vol", from) else i.p("vol"); val t0 = m.time; val snap = cur.set.snapTime
                            // Rows are low, so a full sweep of the volume takes at least 80dp of finger travel. That keeps single percents reachable.
                            val reach = max(h.row.h - 12 * dp1, 80 * dp1); var dx = over.x; var dy = over.y; var at = down.position + over; var side = false; var lift = false; var lastSnap: Long? = null
                            while (true) {
                                if (dot != null && abs(dx) > slop) side = true; if (vol && abs(dy) > slop) lift = true // Each direction joins in on its own, so raising a point does not nudge its time.
                                val raw = from + if (side) (dx / pxs()).toLong() else 0L; val sn = if (side && snap) Edit.snap(longArrayOf(t0 - i.start), raw, (9 * dp1 / pxs()).toLong()) else raw; val held = sn != raw && KeyEdit.target(i, from, sn, ids) == sn; val to = if (dot == null) from else KeyEdit.target(i, from, if (held) sn else raw, ids)
                                val v = if (lift) (((v0 - (dy - if (dy > 0) slop else -slop) / reach * 2) * 100).roundToInt() / 100f).coerceIn(0f, 2f) else v0
                                if (held) { if (lastSnap != sn) tick(); lastSnap = sn; snapAt = i.start + sn } else { lastSnap = null; snapAt = null }
                                val n = if (dot == null) (if (lift) i.copy(props = i.props + ("vol" to v)) else i) else if (vol) KeyEdit.drag(i, "vol", from, to, v) else KeyEdit.move(i, from, to)
                                m.edit(if (dot == null) "Volume" else if (vol) "Volume point" else "Move keyframe", "key") { q -> q.update(i.id) { it.copy(props = n.props, keys = n.keys) } }; if (side) m.player.peek((i.start + to).coerceAtMost(i.end - 1)); grip = Grip(at, to, if (vol) v else null)
                                val ch = awaitPointerEvent().changes.first(); if (!ch.pressed) break; ch.consume(); val o = ch.positionChangeIgnoreConsumed(); dx += o.x; dy += o.y; at = ch.position
                            }
                            m.done(); if (dot != null) m.player.seek(t0); grip = null; snapAt = null; st.dragging = false
                        }
                        5 -> if (h is Hit.Body && !h.it.locked) { // ---- move ----
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress); m.player.pause(); if (h.it.id !in m.selection) m.selection = if (m.multi) m.selection + h.it.id else setOf(h.it.id); st.dragging = true; val start = cur; val ids = m.selection; var dx = 0f; var pt = down.position; val grab = tx(h.it.start) - down.position.x; val pts = Edit.snapPoints(start, ids) + m.time; var lastSnap: Long? = null; var released = false
                            val puller = launch { while (!released) { val e = edgePull(pt.x); if (e != 0L) { m.player.seek(m.time + e); dx += e * pxs() }; delay(16) } }
                            try { while (true) {
                                val ch = awaitPointerEvent(PointerEventPass.Main).changes.first(); if (!ch.pressed) break; ch.consume(); dx += ch.positionChangeIgnoreConsumed().x; pt = ch.position
                                if (h.row.kind == 0) { ghost = h.it.id to Offset(pt.x + grab, 0f); val t = m.time + ((pt.x - cx) / pxs()).toLong(); val others = start.main.filter { it.id != h.it.id }; var n = others.count { (it.start + it.dur / 2) < t }; if (pt.y > curRows[0].top + curRows[0].h + 26 * dp1) n = -1; if (n != insertAt) { insertAt = n; tick() } }
                                else {
                                    val d = (dx / pxs()).toLong(); val s0 = h.it.start + d; var s = s0; if (start.set.snapTime) { val tol = (9 * dp1 / pxs()).toLong(); val a = Edit.snap(pts, s0, tol); val b = Edit.snap(pts, s0 + h.it.dur, tol) - h.it.dur; s = if (a != s0 && (b == s0 || abs(a - s0) <= abs(b - s0))) a else b; if (s != s0) { snapAt = if (s == a) a else b + h.it.dur; if (lastSnap != snapAt) tick(); lastSnap = snapAt } else { snapAt = null; lastSnap = null } }
                                    if (ids.size > 1) m.edit("Move", "move") { Edit.moveBy(start, ids, s - h.it.start) } else { val y = pt.y + st.scrollY; val same = curRows.filter { it.kind == h.row.kind }; val r = same.minByOrNull { abs(it.top + it.h / 2 - y) }; val lane = if (h.row.kind == 1 && y < (same.firstOrNull()?.top ?: 0f) - 4 * dp1) (same.maxOf { it.lane } + 1) else if (y > (same.lastOrNull()?.let { it.top + it.h } ?: 0f) + 8 * dp1) (if (h.row.kind == 1) 0 else same.maxOf { it.lane } + 1) else r?.lane ?: h.it.lane; m.edit("Move", "move") { Edit.move(start, h.it.id, s, lane) } }
                                }
                            } } finally { released = true; puller.cancel() }
                            insertAt?.let { n -> if (n == -1) { m.edit("Move to layer") { val (q, id) = Edit.toLayer(it, h.it.id, true); m.selection = setOf(id); q } } else m.edit("Reorder") { Edit.reorder(it, h.it.id, n) } }; m.done(); ghost = null; insertAt = null; snapAt = null; st.dragging = false
                        } else while (true) { val e = awaitPointerEvent(); if (e.changes.none { it.pressed }) break }
                    }
                }
            }
        }) {
        ver.let { }; val pxs = st.pps * dp1 / SEC; val cx = size.width / 2; val t0 = pos - (cx / pxs).toLong(); val t1 = pos + (cx / pxs).toLong(); fun tx(t: Long) = cx + (t - pos) * pxs
val nc = drawContext.canvas.nativeCanvas
        val d = Draw(this, paint, textP, dp1, c, m.previews, ::tx, pxs, t0, t1, m.selection, if (ghost == null) m.envelope()?.id else null, grip?.t ?: -1L)
        drawRect(c.bg)
        nc.save(); nc.clipRect(0f, ruler + mainH + gap * 1.5f, size.width, size.height)
        for (r in rows) if (r.kind != 0) { val y = r.top - st.scrollY; if (y > size.height || y + r.h < ruler) continue; val l = if (r.kind == 1) p.layers else p.audio; for (i in l) if (i.lane == r.lane && i.end >= t0 && i.start <= t1) d.item(i, y, r.h, false) }
        nc.restore()
        val mr = rows[0]; // Neighbours meet in the middle of their transition; the selected clip shows its full length on top.
        for (pass in 0..1) for ((k, i) in p.main.withIndex()) if (i.end >= t0 && i.start <= t1 && ghost?.first != i.id && (i.id in m.selection) == (pass == 1)) {
            val g = gap * .25f; if (pass == 1) d.item(i, mr.top, mr.h, true) else d.block(i, tx(i.start), tx(i.end), mr.top, mr.h, true, if (k > 0) tx(i.start + (p.main[k - 1].trans?.dur ?: 0) / 2) + g else tx(i.start), if (k < p.main.lastIndex) tx(i.end - (i.trans?.dur ?: 0) / 2) - g else tx(i.end), if (k > 0 && cuts) 9 * dp1 else 0f)
        }
        if (cuts) for ((k, i) in p.main.withIndex()) if (k < p.main.lastIndex && ghost == null) d.cut(i, mr)
        if (p.main.isEmpty()) { textP.color = c.muted.toArgb(); textP.textSize = 13 * dp1; textP.textAlign = Paint.Align.LEFT; paint.color = c.surface.toArgb(); paint.style = Paint.Style.FILL; nc.drawRoundRect(RectF(tx(0), mr.top, tx(0) + 230 * dp1, mr.top + mr.h), 8 * dp1, 8 * dp1, paint); nc.drawText("Add a video or photo to start", tx(0) + 14 * dp1, mr.top + mr.h / 2 + 5 * dp1, textP) }
        ghost?.let { (id, o) -> p.main.find { it.id == id }?.let { i -> paint.alpha = 255; d.block(i, o.x, o.x + max(40 * dp1, min(i.dur * pxs, 160 * dp1)), mr.top - 5 * dp1, mr.h, true) } }
        insertAt?.let { n -> if (n >= 0) { val o = p.main.filter { it.id != ghost?.first }; val x = if (o.isEmpty()) tx(0) else if (n < o.size) tx(o[n].start) else tx(o.last().end); drawRoundRect(c.gold, Offset(x - 2 * dp1, mr.top - 4 * dp1), androidx.compose.ui.geometry.Size(4 * dp1, mr.h + 8 * dp1), androidx.compose.ui.geometry.CornerRadius(2 * dp1)) } }
        d.ruler(p, ruler)
        snapAt?.let { t -> drawLine(c.gold, Offset(tx(t), ruler), Offset(tx(t), size.height), 1.5f * dp1) }
        drawLine(c.accent, Offset(cx, 6 * dp1), Offset(cx, size.height), 2 * dp1); drawCircle(c.accent, 5 * dp1, Offset(cx, 8 * dp1))
        grip?.let { g -> if (g.v != null) d.percent(Params.volume.show(g.v), g.at) }
    }
}

private class Draw(val s: DrawScope, val p: Paint, val tp: Paint, val d: Float, val c: Palette, val pv: Previews, val tx: (Long) -> Float, val pxs: Float, val t0: Long, val t1: Long, val sel: Set<String>, val env: String?, val hot: Long) {
    private val nc = s.drawContext.canvas.nativeCanvas; private val r = RectF(); private val src = Rect(); private val path = android.graphics.Path()
    fun ruler(q: Project, h: Float) {
        p.style = Paint.Style.FILL; p.color = c.bg.toArgb(); nc.drawRect(0f, 0f, s.size.width, h, p); val steps = longArrayOf(33_333, 100_000, 200_000, 500_000, SEC, 2 * SEC, 5 * SEC, 10 * SEC, 30 * SEC, 60 * SEC, 300 * SEC, 600 * SEC); val st = steps.firstOrNull { it * pxs > 62 * d } ?: steps.last(); tp.textSize = 10.5f * d; tp.textAlign = Paint.Align.CENTER; tp.color = c.muted.toArgb(); p.color = c.line.toArgb(); p.strokeWidth = d; val end = max(q.dur, 0) + 1
        var t = max(0L, t0 / st * st); while (t <= min(t1, end)) { val x = tx(t); nc.drawText(if (st < SEC) "%d.%01d".format(t / SEC, t % SEC / 100_000) else "%d:%02d".format(t / SEC / 60, t / SEC % 60), x, 16 * d, tp); val m = tx(t + st / 2); if (t + st / 2 <= end) nc.drawCircle(m, 12 * d, 1.2f * d, p); t += st }
        for (m in q.markers) if (m.t in t0..t1) { val x = tx(m.t); p.color = if (m.color == 1) 0xFF7B61D1.toInt() else c.gold.toArgb(); nc.drawCircle(x, h - 4 * d, if (m.color == 1) 2.4f * d else 4 * d, p) }
    }
    fun cut(i: Item, row: Row) { val x = tx(i.end - (i.trans?.dur ?: 0) / 2); if (x < -20 * d || x > s.size.width + 20 * d) return; val y = row.top + row.h / 2; val a = 11 * d; p.style = Paint.Style.FILL; p.color = if (i.trans != null) c.text.toArgb() else c.surface.toArgb(); r.set(x - a, y - a, x + a, y + a); nc.drawRoundRect(r, 5 * d, 5 * d, p); p.color = if (i.trans != null) c.bg.toArgb() else c.text.toArgb(); if (i.trans != null) { val q = android.graphics.Path(); q.moveTo(x - 6 * d, y - 5 * d); q.lineTo(x, y); q.lineTo(x - 6 * d, y + 5 * d); q.close(); q.moveTo(x + 6 * d, y - 5 * d); q.lineTo(x, y); q.lineTo(x + 6 * d, y + 5 * d); q.close(); nc.drawPath(q, p) } else { nc.drawRect(x - 5 * d, y - .9f * d, x + 5 * d, y + .9f * d, p); nc.drawRect(x - .9f * d, y - 5 * d, x + .9f * d, y + 5 * d, p) } }

    fun item(i: Item, y: Float, h: Float, main: Boolean, inset: Float = 0f) = block(i, tx(i.start) + inset, tx(i.end) - inset, y, h, main)
    /** [x0]..[x1] is the clip's real span; [a0]..[a1] is the part to paint. */
    fun block(i: Item, x0: Float, x1: Float, y: Float, h: Float, main: Boolean, a0: Float = x0, a1: Float = x1, pad: Float = 0f) {
        val rad = 7 * d; val on = i.id in sel; val vol = i.id == env; val g = i.kind.glaze(); r.set(a0, y, max(a1, a0 + 3 * d), y + h); p.style = Paint.Style.FILL; p.shader = null; p.color = g.toArgb(); p.alpha = if (i.hidden) 90 else 255; nc.drawRoundRect(r, rad, rad, p); p.alpha = 255
        nc.save(); nc.clipPath(android.graphics.Path().apply { addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW) }); val vis0 = max(a0, 0f); val vis1 = min(a1, s.size.width)
        val media = i.kind == Kind.VIDEO || i.kind == Kind.IMAGE
        if (media && i.src != null) { val th = h; val tw = (th * (i.src.dw.coerceAtLeast(1).toFloat() / i.src.dh.coerceAtLeast(1)).coerceIn(.5f, 2f)); var k = ((vis0 - x0) / tw).toInt(); val wave = vol || main && i.src.audio && !i.muted; val wy = if (vol) y else y + h * .66f // The volume line needs the whole height.
            while (x0 + k * tw < vis1) { val x = x0 + k * tw; val b = pv.thumb(i.src, i.srcTime((((k + .5f) * tw) / pxs).toLong().coerceIn(0, i.dur))); if (b != null) { val ba = b.width.toFloat() / b.height; val ra = tw / th; if (ba > ra) { val w = (b.height * ra).toInt(); src.set((b.width - w) / 2, 0, (b.width + w) / 2, b.height) } else { val hh = (b.width / ra).toInt(); src.set(0, (b.height - hh) / 2, b.width, (b.height + hh) / 2) }; p.alpha = if (i.hidden) 90 else 255; nc.drawBitmap(b, src, RectF(x, y, x + tw + 1, y + th), p); p.alpha = 255 }; k++ }
            if (wave) { p.color = 0x73000000; nc.drawRect(vis0, wy, vis1, y + h, p); wave(i, x0, vis0, vis1, wy, y + h - wy, 0xCCFFFFFF.toInt()) } }
        else if (i.kind == Kind.COLOR) pv.fill(i.fill)?.let { b -> var x = x0 + ((vis0 - x0) / h).toInt() * h; while (x < vis1) { nc.drawBitmap(b, null, RectF(x, y, x + h + 1, y + h), p); x += h } }
        else if (i.kind == Kind.AUDIO) wave(i, x0, vis0, vis1, y + 2 * d, h - 4 * d, 0xB3FFFFFF.toInt())
        // Label on a scrim so it reads over any thumbnail.
        // An open template slot also gets a swap badge, which stays when there is no room for the name.
        val slot = i.mustReplace; val chip = slot || media || i.kind == Kind.AUDIO || i.kind == Kind.COLOR; val lx = max(a0 + pad, 0f) + 8 * d; val bw = if (slot) 14 * d else 0f; val room = vis1 - lx - bw; val named = room > 26 * d
        if ((named || slot && room > 0) && (slot || !(main && media && !on))) { tp.textSize = 11 * d; tp.textAlign = Paint.Align.LEFT; tp.color = -1; val t = if (!named) "" else { val tag = buildString { if (i.locked) append("Locked  "); if (i.pinned && !main) append("Pinned  "); append(i.label.replace('\n', ' ')); if (i.speed != 1f || i.curve.isNotEmpty()) append(if (i.curve.isNotEmpty()) "  curve" else "  ${num(i.speed)}×") }; val n = tp.breakText(tag, true, room - 6 * d, null); if (n < tag.length) tag.take(max(0, n - 1)).trimEnd() + "…" else tag }
            if (chip) { p.color = 0x8C000000.toInt(); r.set(lx - 4 * d, y + 3 * d, if (named) lx + bw + tp.measureText(t) + 4 * d else lx + 11 * d, y + 18 * d); nc.drawRoundRect(r, 4 * d, 4 * d, p) }; if (slot) swap(lx - 3 * d, y + 4 * d); if (named) nc.drawText(t, lx + bw, if (chip) y + 14.5f * d else y + h / 2 + 4 * d, tp) }
        if (vol) volume(i, x0, vis0, vis1, y, h)
        // Volume keys show as points on the line instead, while there is one.
        if (i.keys.isNotEmpty()) { p.color = GOLD; for (k in KeyEdit.times(i, if (vol) "vol" else null)) { val x = tx(i.start + k); if (x < vis0 || x > vis1) continue; val e = if (on && k == hot) 6 * d else 4.2f * d; val yy = y + h - 7 * d; path.rewind(); path.moveTo(x, yy - e); path.lineTo(x + e, yy); path.lineTo(x, yy + e); path.lineTo(x - e, yy); path.close(); nc.drawPath(path, p) } }
        nc.restore(); r.set(x0, y, max(x1, x0 + 3 * d), y + h)
        if (on) { p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * d; p.color = c.gold.toArgb(); if (c.dark.not()) p.color = c.accent.toArgb(); nc.drawRoundRect(r, rad, rad, p); p.style = Paint.Style.FILL; if (sel.size == 1 && !i.locked) for (left in booleanArrayOf(true, false)) { val x = if (left) x0 - 11 * d else x1; val q = android.graphics.Path(); q.addRoundRect(RectF(x, y - 1.2f * d, x + 11 * d, y + h + 1.2f * d), if (left) floatArrayOf(6 * d, 6 * d, 0f, 0f, 0f, 0f, 6 * d, 6 * d) else floatArrayOf(0f, 0f, 6 * d, 6 * d, 6 * d, 6 * d, 0f, 0f), android.graphics.Path.Direction.CW); nc.drawPath(q, p); val pc = p.color; p.color = if (c.dark) 0xFF1D1A20.toInt() else -1; r.set(x + 4.5f * d, y + h / 2 - 7 * d, x + 6.5f * d, y + h / 2 + 7 * d); nc.drawRoundRect(r, d, d, p); p.color = pc } }
        if (vol) i.keys["vol"]?.let { l -> for (k in l) { val x = tx(i.start + k.t); if (k.t > i.dur || x < -9 * d || x > s.size.width + 9 * d) continue; val yy = volY(k.v, y, h, d); val e = if (k.t == hot) 6.5f * d else 4.5f * d; p.color = INK; nc.drawCircle(x, yy, e + 1.5f * d, p); p.color = GOLD; nc.drawCircle(x, yy, e, p) } }
    }
    /** The gain the mixer reads from the "vol" keys, easing included. Fades are separate and not part of it. */
    private fun volume(i: Item, x0: Float, a: Float, b: Float, y: Float, h: Float) {
        path.rewind(); if (i.keys["vol"].isNullOrEmpty()) { val yy = volY(i.p("vol"), y, h, d); path.moveTo(a, yy); path.lineTo(b, yy) }
        else { var x = a; path.moveTo(x, volY(i.v("vol", ((x - x0) / pxs).toLong()), y, h, d)); while (x < b) { x = min(x + 2 * d, b); path.lineTo(x, volY(i.v("vol", ((x - x0) / pxs).toLong()), y, h, d)) } }
        p.style = Paint.Style.STROKE; p.color = 0x99000000.toInt(); p.strokeWidth = 4 * d; nc.drawPath(path, p); p.color = GOLD; if (i.muted) p.alpha = 110; p.strokeWidth = 2 * d; nc.drawPath(path, p); p.style = Paint.Style.FILL; p.alpha = 255
    }
    /** Two opposite arrows on gold: this slot is waiting for footage. */
    private fun swap(x: Float, y: Float) {
        val cx = x + 6.5f * d; val cy = y + 6.5f * d; p.color = GOLD; r.set(x, y, x + 13 * d, y + 13 * d); nc.drawRoundRect(r, 3 * d, 3 * d, p); p.color = INK; nc.drawRect(cx - 4 * d, cy - 3.1f * d, cx + d, cy - 1.7f * d, p); nc.drawRect(cx - d, cy + 1.7f * d, cx + 4 * d, cy + 3.1f * d, p)
        path.rewind(); path.moveTo(cx + d, cy - 4.8f * d); path.lineTo(cx + 4.4f * d, cy - 2.4f * d); path.lineTo(cx + d, cy); path.close(); path.moveTo(cx - d, cy); path.lineTo(cx - 4.4f * d, cy + 2.4f * d); path.lineTo(cx - d, cy + 4.8f * d); path.close(); nc.drawPath(path, p)
    }
    /** A value beside the finger, on whichever side has room. */
    fun percent(t: String, at: Offset) { tp.textSize = 13 * d; tp.textAlign = Paint.Align.CENTER; val w = tp.measureText(t) + 18 * d; val x = if (at.x + 26 * d + w < s.size.width) at.x + 26 * d else at.x - 26 * d - w; val y = (at.y - 46 * d).coerceIn(2 * d, max(2 * d, s.size.height - 28 * d)); p.style = Paint.Style.FILL; p.color = c.text.toArgb(); r.set(x, y, x + w, y + 26 * d); nc.drawRoundRect(r, 8 * d, 8 * d, p); tp.color = c.bg.toArgb(); nc.drawText(t, x + w / 2, y + 17.6f * d, tp) }
    private fun wave(i: Item, x0: Float, a: Float, b: Float, y: Float, h: Float, col: Int) {
        val w = i.src?.let { pv.wave(it) } ?: return; if (w.isEmpty()) return; p.color = col; val step = max(2.5f * d, 1f); var x = x0 + ceil((a - x0) / step).toInt() * step; val keyed = !i.keys["vol"].isNullOrEmpty(); val flat = i.p("vol"); val len = i.src.dur
        while (x < b) { val rel0 = ((x - x0) / pxs).toLong(); val g = (if (keyed) i.v("vol", rel0) else flat).coerceIn(0f, 1.6f); fun at(rel: Long): Int { var t = i.srcTime(rel.coerceIn(0, i.dur)); if (i.loop && len > i.trimIn) t = i.trimIn + (t - i.trimIn) % (len - i.trimIn); return (t * Previews.PPS / SEC).toInt() }; val k0 = at(rel0); val k1 = max(k0 + 1, at(rel0 + (step / pxs).toLong())); var pk = 0f; for (k in k0 until min(k1, w.size)) if (k >= 0) pk = max(pk, w[k]); val e = max(1f * d, min(1f, pk * g) * h * .92f); r.set(x, y + (h - e) / 2, x + step * .62f, y + (h + e) / 2); nc.drawRoundRect(r, d, d, p); x += step }
    }
}
