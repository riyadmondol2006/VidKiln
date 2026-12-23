package com.riyadm.vidkiln.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.engine.audio.Dsp
import com.riyadm.vidkiln.model.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Where a 3D sound comes from, and the plan it is drawn on: the listener in the middle, looking up. */
object Space {
    /** [az] in degrees, 0 in front and 90 at the right ear; [el] degrees up; [dist] in meters. */
    class Spot(val az: Float, val el: Float, val dist: Float)
    private const val FAR = 14f; private const val BEND = .6f
    /** The values the mixer itself uses at this moment, read from the table it fills for the sound engine. */
    fun at(it: Item, rel: Long, table: FloatArray = FloatArray(Dsp.COUNT)): Spot { Dsp.fill(it, rel, table); return Spot(table[Dsp.SP_AZ], table[Dsp.SP_EL], table[Dsp.SP_DIST]) }
    /** Distance as a part of the plan's radius. Near distances get more room, because they change the sound most. */
    fun ring(d: Float) = (d.coerceIn(0f, FAR) / FAR).pow(BEND)
    fun meters(r: Float) = FAR * r.coerceIn(0f, 1f).pow(1 / BEND)
    /** Place on the plan in radii from the middle. */
    fun place(s: Spot): Offset { val a = s.az * PI.toFloat() / 180; val r = ring(s.dist); return Offset(sin(a) * r, -cos(a) * r) }
    fun angle(o: Offset): Float = atan2(o.x, -o.y) * 180 / PI.toFloat()
    /** How loud each ear hears it, with the sums of Chain::process in dsp.cpp. */
    fun ears(s: Spot, spread: Float): Pair<Float, Float> { val az = s.az * PI.toFloat() / 180; val side = sin(az) * cos(s.el * PI.toFloat() / 180) * (1 - .8f * spread); val far = 1 / (1 + .55f * s.dist) * if (cos(az) < 0) .86f else 1f; return far * (1 - .55f * max(0f, side)) to far * (1 - .55f * max(0f, -side)) }
    /** The way it takes through the clip. An orbit repeats every six seconds, so one round is enough. */
    fun path(it: Item): List<Offset> { val t = FloatArray(Dsp.COUNT); val len = if (it.spatial == "orbit") min(it.dur, 6 * SEC) else it.dur; val n = if (it.spatial == "manual" && it.keys["sp.az"].isNullOrEmpty() && it.keys["sp.d"].isNullOrEmpty()) return emptyList() else 120; return (0..n).map { k -> place(at(it, (len * k / n).coerceAtMost(max(0, it.dur - 1)), t)) } }
    fun say(s: Spot): String { val a = s.az.roundToInt(); val side = if (abs(a) <= 3) "in front" else if (abs(a) >= 177) "behind" else "${abs(a)}° ${if (a > 0) "right" else "left"}"; val up = s.el.roundToInt(); return "$side, %.1f m away".format(s.dist) + if (up == 0) "" else ", ${abs(up)}° ${if (up > 0) "up" else "down"}" }
}

/** The room from above. The dot is the sound; it moves as the clip plays and can be dragged. */
@Composable fun SpaceView(m: EditorModel, it: Item) {
    val pos by m.player.position.collectAsStateWithLifecycle(); val rel = (pos - it.start).coerceIn(0L, max(0L, it.dur - 1)); val cur by rememberUpdatedState(it); val spot = Space.at(it, rel); val trail = remember(it.spatial, it.keys, it.props, it.dur) { Space.path(it) }
    val manual = it.spatial == "manual"; val ids = listOf("sp.az", "sp.d"); val haptic = LocalHapticFeedback.current; val c = pal; val ink = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    fun set(az: Float?, d: Float) = m.edit("3D sound", "space") { p -> p.update(it.id) { i -> val r = m.rel(i); val n = if (az == null) i else Edit.setValue(i, "sp.az", r, az.coerceIn(-180f, 180f)); Edit.setValue(n, "sp.d", r, d.coerceIn(0f, 10f)) } }
    fun nudge(az: Float, d: Float): Boolean { if (cur.locked) { m.snack = Snack("Unlock the item before changing it."); return true }; val s = Space.at(cur, m.rel(cur)); set(if (manual) ((s.az + az + 540) % 360) - 180 else null, m.value(cur, "sp.d") + d); m.done(); return true }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(Space.say(spot).replaceFirstChar { x -> x.uppercase() }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = c.text)
        if (manual) KeyDot(ids.any { k -> !it.keys[k].isNullOrEmpty() }, ids.any { k -> it.keys[k]?.any { q -> abs(q.t - rel) <= Edit.KEY_SNAP } == true }) { m.toggleKey(ids) { k -> Params.def(k) } }
    }
    val tall = (LocalConfiguration.current.screenHeightDp * .27f).coerceIn(172f, 240f).dp
    Canvas(Modifier.fillMaxWidth().height(tall).semantics {
        contentDescription = "Sound position seen from above"; stateDescription = Space.say(spot)
        customActions = buildList { if (manual) { add(CustomAccessibilityAction("Move left") { nudge(-15f, 0f) }); add(CustomAccessibilityAction("Move right") { nudge(15f, 0f) }) }; add(CustomAccessibilityAction("Move closer") { nudge(0f, -.5f) }); add(CustomAccessibilityAction("Move away") { nudge(0f, .5f) }) }
    }.pointerInput(it.id, manual) {
        awaitEachGesture {
            val d = awaitFirstDown(); val mid = Offset(size.width / 2f, size.height / 2f); val rad = min(size.width, size.height) / 2f - 16.dp.toPx(); if ((d.position - mid).getDistance() > rad + 16.dp.toPx()) return@awaitEachGesture // Beside the plan the panel scrolls.
            d.consume(); val i0 = cur; if (i0.locked) { m.snack = Snack("Unlock the item before changing it."); return@awaitEachGesture }
            // Keyframes belong to one moment, so the clip has to stand still for them.
            if (ids.any { k -> !i0.keys[k].isNullOrEmpty() }) m.player.pause()
            val dot = mid + Space.place(Space.at(i0, m.rel(i0))) * rad; val grip = (dot - d.position).takeIf { o -> o.getDistance() < 28.dp.toPx() } ?: Offset.Zero; var held = false; var p = d.position; var still = grip != Offset.Zero
            while (true) {
                if (!still) {
                    val o = (p + grip - mid) / rad; val i = cur; val far = Space.meters(o.getDistance())
                    if (manual) { var az = Space.angle(o); val near = (az / 90).roundToInt() * 90f; val sn = o.getDistance() > .12f && abs(az - near) < 4; if (sn) az = near; if (sn && !held && m.prefs.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); held = sn; set(az.coerceIn(-180f, 180f), far) }
                    else { val r = m.rel(i); set(null, far - (Space.at(i, r).dist - i.v("sp.d", r))) } // Some movements add distance of their own.
                }
                val ch = awaitPointerEvent().changes.first(); if (!ch.pressed) { ch.consume(); break }; ch.consume(); if (still && (ch.position - d.position).getDistance() > viewConfiguration.touchSlop / 2) still = false; p = ch.position
            }
            m.done()
        }
    }) {
        val mid = center; val rad = min(size.width, size.height) / 2 - 16.dp.toPx(); val u = 1.dp.toPx(); ink.textSize = 10.5f * u; ink.color = c.muted.toArgb()
        drawCircle(c.raised, rad, mid); for (r in listOf(1f, 2f, 5f, 10f)) { val q = Space.ring(r) * rad; drawCircle(c.line, q, mid, style = Stroke(u)); if (r >= 2f) drawContext.canvas.nativeCanvas.drawText("${r.toInt()} m", mid.x + q * .707f + 9 * u, mid.y + q * .707f + 9 * u, ink) }
        drawLine(c.line, mid - Offset(0f, rad), mid + Offset(0f, rad), u); drawLine(c.line, mid - Offset(rad, 0f), mid + Offset(rad, 0f), u)
        if (trail.isNotEmpty()) { val way = Path(); trail.forEachIndexed { k, o -> val q = mid + o * rad; if (k == 0) way.moveTo(q.x, q.y) else way.lineTo(q.x, q.y) }; drawPath(way, c.muted, style = Stroke(2 * u, cap = StrokeCap.Round)) }
        if (manual) (it.keys["sp.az"].orEmpty() + it.keys["sp.d"].orEmpty()).map { k -> k.t }.distinct().forEach { t -> val q = mid + Space.place(Space.at(it, t)) * rad; val e = 4.5f * u; drawPath(Path().apply { moveTo(q.x, q.y - e); lineTo(q.x + e, q.y); lineTo(q.x, q.y + e); lineTo(q.x - e, q.y); close() }, c.gold) }
        // The listener, nose up, with a bar beside each ear for what it hears.
        val head = 11 * u; drawPath(Path().apply { moveTo(mid.x - 4 * u, mid.y - head + u); lineTo(mid.x, mid.y - head - 5 * u); lineTo(mid.x + 4 * u, mid.y - head + u); close() }, c.text); drawCircle(c.text, head, mid)
        val (l, r) = Space.ears(spot, it.v("sp.s", rel)); for ((x, v) in listOf(-1f to l, 1f to r)) { val at = Offset(mid.x + x * (head + 7 * u) - 1.75f * u, mid.y + 9 * u); drawRoundRect(c.line, at - Offset(0f, 18 * u), Size(3.5f * u, 18 * u), CornerRadius(2 * u)); val h = 18 * u * v.coerceIn(0f, 1f); drawRoundRect(c.accent, at - Offset(0f, h), Size(3.5f * u, h), CornerRadius(2 * u)) }
        val s = mid + Space.place(spot) * rad; drawLine(c.accent.copy(alpha = .5f), mid, s, 1.5f * u); drawCircle(c.surface, 12 * u, s); drawCircle(c.accent, 9.5f * u, s)
    }
    Note(if (manual) "Seen from above, you in the middle. Drag the dot to set direction and distance." else "Seen from above, you in the middle. The dot follows the movement; drag it to change how far away it is.")
}
