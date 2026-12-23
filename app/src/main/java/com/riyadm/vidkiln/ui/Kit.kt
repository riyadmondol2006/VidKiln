package com.riyadm.vidkiln.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riyadm.vidkiln.model.Param
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Composable fun IconBtn(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, on: Boolean = false, tint: Color? = null, size: Dp = 22.dp, onClick: () -> Unit) {
    Box(modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size), tint = (tint ?: if (on) pal.accent else pal.text).copy(alpha = if (enabled) 1f else .35f))
    }
}

/** Toolbar button: icon above a short label. */
@Composable fun ToolBtn(icon: ImageVector, label: String, on: Boolean = false, tint: Color? = null, width: Dp = 68.dp, onClick: () -> Unit) {
    Column(Modifier.width(width).heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp, horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint ?: if (on) pal.accent else pal.text); Text(label, style = MaterialTheme.typography.labelSmall, color = if (on) pal.accent else pal.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable fun Chip(label: String, on: Boolean, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    val bg by animateColorAsState(if (on) pal.text else pal.raised, label = "chip")
    Row(modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(12.dp)).background(bg).semantics { if (on) selected = true }.clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = if (on) pal.bg else pal.text); if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) pal.bg else pal.text, maxLines = 1)
    }
}
@Composable fun <T> Chips(items: List<Pair<T, String>>, value: T?, modifier: Modifier = Modifier, onPick: (T) -> Unit) { LazyRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp)) { items(items) { (k, n) -> Chip(n, k == value) { onPick(k) } } } }

@Composable fun Toggle(label: String, value: Boolean, note: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = onChange).alpha(if (enabled) 1f else .5f).padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(label, style = MaterialTheme.typography.bodyMedium, color = pal.text); if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = pal.muted) }; Switch(value, null, enabled = enabled)
    }
}

/** Slider with a numeric value that can be typed, a centre notch at the default, double-tap reset and an optional keyframe button. */
@Composable fun ParamSlider(p: Param, value: Float, modifier: Modifier = Modifier, keyed: Boolean = false, keyHere: Boolean = false, onKey: (() -> Unit)? = null, onDone: () -> Unit = {}, shown: String? = null, typed: Triple<Param, Float, (Float) -> Unit>? = null, onChange: (Float) -> Unit) {
    var typing by remember { mutableStateOf(false) }; val cur by rememberUpdatedState(value); val change by rememberUpdatedState(onChange); val done by rememberUpdatedState(onDone)
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = if (onKey != null) 4.dp else 8.dp).heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(p.label, Modifier.width(100.dp), style = MaterialTheme.typography.bodySmall, color = pal.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val track = pal.line; val fill = pal.accent; val knob = pal.text; val f = ((value - p.min) / (p.max - p.min)).coerceIn(0f, 1f); val z = ((p.def - p.min) / (p.max - p.min)).coerceIn(0f, 1f)
        Canvas(Modifier.weight(1f).height(44.dp).padding(horizontal = 6.dp).semantics { contentDescription = p.label; stateDescription = shown ?: p.show(value); progressBarRangeInfo = ProgressBarRangeInfo(f, 0f..1f); setProgress { v -> change(p.min + v.coerceIn(0f, 1f) * (p.max - p.min)); done(); true } }.pointerInput(p.id) {
            var lastTap = 0L
            awaitEachGesture {
                val d = awaitFirstDown(); val x0 = d.position.x; val from = cur; var moved = false; val range = p.max - p.min; val slop = viewConfiguration.touchSlop
                while (true) {
                    val c = awaitPointerEvent().changes.first()
                    if (!c.pressed) { // A tap jumps there, two taps go back to the default.
                        if (!moved) { c.consume(); if (d.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis) { change(p.def); lastTap = 0 } else { if (abs(x0 - (cur - p.min) / range * size.width) > 24.dp.toPx()) change(p.min + (x0 / size.width).coerceIn(0f, 1f) * range); lastTap = d.uptimeMillis } }
                        done(); break
                    }
                    if (c.isConsumed && !moved) break
                    val dx = c.position.x - x0; val dy = c.position.y - d.position.y; if (!moved) { if (abs(dy) > slop && abs(dy) > abs(dx)) break; if (abs(dx) > slop / 2) moved = true }
                    if (moved) { c.consume(); val fine = if (abs(dy) > 72.dp.toPx()) .25f else 1f; var v = (from + dx / size.width * range * fine).coerceIn(p.min, p.max); if (fine == 1f && abs(v - p.def) < range * .012f) v = p.def; change(v) }
                }
            }
        }) {
            val y = size.height / 2; val h = 4.dp.toPx(); drawRoundRect(track, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h)); val a = min(z, f) * size.width; val b = max(z, f) * size.width; drawRoundRect(fill, Offset(a, y - h / 2), Size(max(1f, b - a), h), CornerRadius(h)); if (z > .02f && z < .98f) drawCircle(track, 4.dp.toPx(), Offset(z * size.width, y)); drawCircle(knob, 8.dp.toPx(), Offset(f * size.width, y))
        }
        Text(shown ?: p.show(value), Modifier.widthIn(min = 54.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Type a value") { typing = true }.padding(vertical = 8.dp, horizontal = 4.dp), style = Digits, color = pal.text, textAlign = TextAlign.End, maxLines = 1)
        if (onKey != null) KeyDot(keyed, keyHere, onKey)
    }
    if (typing) { if (typed != null) NumberDialog(typed.first, typed.second, { typing = false }) { typed.third(it); onDone(); typing = false } else NumberDialog(p, value, { typing = false }) { onChange(it); onDone(); typing = false } }
}
@Composable fun KeyDot(keyed: Boolean, here: Boolean, onClick: () -> Unit) { val c = if (here) pal.gold else if (keyed) pal.text else pal.muted
    Box(Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = if (here) "Remove keyframe" else "Add keyframe" }, contentAlignment = Alignment.Center) { Canvas(Modifier.size(12.dp).graphicsLayer { rotationZ = 45f }) { if (here) drawRoundRect(c, cornerRadius = CornerRadius(3f)) else drawRoundRect(c, cornerRadius = CornerRadius(3f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8.dp.toPx())) } } }

@Composable fun NumberDialog(p: Param, value: Float, onDismiss: () -> Unit, onSet: (Float) -> Unit) {
    var t by remember { mutableStateOf("%.${max(p.dec, if (p.scale == 1f && p.max <= 20) 2 else 0)}f".format(java.util.Locale.US, value * p.scale).trimEnd('0').trimEnd('.').ifEmpty { "0" }) }; val v = t.replace(',', '.').toFloatOrNull()?.div(p.scale); val ok = v != null && v in p.min..p.max
    AlertDialog(onDismiss, { TextButton({ onSet(v!!) }, enabled = ok) { Text("Set") } }, dismissButton = { TextButton({ onSet(p.def) }) { Text("Reset") } }, title = { Text(p.label) }, text = { OutlinedTextField(t, { t = it }, singleLine = true, isError = !ok, supportingText = { Text("${p.show(p.min)} to ${p.show(p.max)}") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { if (ok) onSet(v!!) }) })
}

@Composable fun TextDialog(title: String, value: String, action: String = "Save", onDismiss: () -> Unit, onSet: (String) -> Unit) { var t by remember { mutableStateOf(value) }
    AlertDialog(onDismiss, { TextButton({ onSet(t.trim()) }, enabled = t.isNotBlank()) { Text(action) } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } }, title = { Text(title) }, text = { OutlinedTextField(t, { t = it.take(80) }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions { if (t.isNotBlank()) onSet(t.trim()) }) }) }
@Composable fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onOk: () -> Unit) = AlertDialog(onDismiss, { TextButton({ onOk(); onDismiss() }) { Text(action) } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } }, title = { Text(title) }, text = { Text(text) })

val swatches = listOf(0xFFFFFF, 0x1D1A20, 0x8A8590, 0xFF5A2E, 0xFFC23D, 0xF0355A, 0xFF6FA3, 0x7A4CE0, 0x2F6BFF, 0x21B6E6, 0x21C296, 0x7BC043, 0xF6E7C8, 0xB4532A, 0x5E2413, 0x0F4C5C).map { it or 0xFF000000.toInt() }

/** Swatches, recent colours, a full picker and the eyedropper. */
@Composable fun ColorRow(value: Int?, onPick: (Int) -> Unit, modifier: Modifier = Modifier, none: String? = null, onNone: () -> Unit = {}, recent: List<Int> = emptyList(), onEyedrop: (() -> Unit)? = null, onCustom: (Int) -> Unit = onPick) {
    var open by remember { mutableStateOf(false) }
    LazyRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (none != null) item { Box(Modifier.size(40.dp).clip(CircleShape).border(if (value == null) 2.dp else 1.dp, if (value == null) pal.accent else pal.line, CircleShape).clickable { onNone() }.semantics { contentDescription = none }, Alignment.Center) { Icon(Icons.Rounded.Close, null, Modifier.size(18.dp), tint = pal.muted) } }
        item { Box(Modifier.size(40.dp).clip(CircleShape).background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red))).clickable { open = true }.semantics { contentDescription = "Custom color" }, Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = Color.White) } }
        if (onEyedrop != null) item { Box(Modifier.size(40.dp).clip(CircleShape).background(pal.raised).clickable { onEyedrop() }.semantics { contentDescription = "Pick from the picture" }, Alignment.Center) { Icon(Icons.Rounded.Colorize, null, Modifier.size(20.dp), tint = pal.text) } }
        val own = value?.or(0xFF000000.toInt())?.takeIf { it !in swatches && it !in recent }; items((listOfNotNull(own) + recent + swatches).distinct()) { c -> val on = value != null && (value or 0xFF000000.toInt()) == c; Box(Modifier.size(40.dp).clip(CircleShape).background(Color(c)).border(if (on) 3.dp else 1.dp, if (on) pal.accent else pal.line, CircleShape).clickable { onPick(c) }.semantics { contentDescription = "Color #%06X".format(c and 0xFFFFFF) }) }
    }
    if (open) ColorDialog(value ?: -1, { open = false }) { onCustom(it); open = false }
}

@Composable fun ColorDialog(value: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(value, it) } }; var h by remember { mutableFloatStateOf(hsv[0]) }; var s by remember { mutableFloatStateOf(hsv[1]) }; var v by remember { mutableFloatStateOf(hsv[2]) }; var a by remember { mutableFloatStateOf((value ushr 24) / 255f) }
    val c = android.graphics.Color.HSVToColor((a * 255).toInt(), floatArrayOf(h, s, v)); var hex by remember { mutableStateOf("%06X".format(value and 0xFFFFFF)) }
    fun sync() { hex = "%06X".format(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)) and 0xFFFFFF) }
    AlertDialog(onDismiss, { TextButton({ onPick(c) }) { Text("Use color") } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Canvas(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp)).semantics { contentDescription = "Saturation and brightness" }.pointerInput(Unit) { awaitEachGesture { var p = awaitFirstDown(); while (true) { s = (p.position.x / size.width).coerceIn(0f, 1f); v = 1 - (p.position.y / size.height).coerceIn(0f, 1f); sync(); p.consume(); p = awaitPointerEvent().changes.first(); if (!p.pressed) break } } }) { drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(h, 1f, 1f)))); drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black))); drawCircle(Color.White, 9.dp.toPx(), Offset(s * size.width, (1 - v) * size.height), style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx())) }
            Bar(h / 360, (0..6).map { Color.hsv(it * 60f % 360, 1f, 1f) }, "Hue") { h = it * 359.9f; sync() }
            Bar(a, listOf(Color.Transparent, Color(c).copy(alpha = 1f)), "Opacity") { a = it }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Color(c)).border(1.dp, pal.line, RoundedCornerShape(12.dp))); OutlinedTextField(hex, { t -> hex = t.filter { it.isLetterOrDigit() }.take(6).uppercase(); if (hex.length == 6) hex.toIntOrNull(16)?.let { x -> val q = FloatArray(3); android.graphics.Color.colorToHSV(x or 0xFF000000.toInt(), q); h = q[0]; s = q[1]; v = q[2] } }, prefix = { Text("#") }, singleLine = true, label = { Text("Hex") }) }
        }
    })
}
@Composable private fun Bar(f: Float, colors: List<Color>, label: String, on: (Float) -> Unit) { val set by rememberUpdatedState(on)
    Canvas(Modifier.fillMaxWidth().height(32.dp).semantics { contentDescription = label }.pointerInput(Unit) { awaitEachGesture { var p = awaitFirstDown(); while (true) { set((p.position.x / size.width).coerceIn(0f, 1f)); p.consume(); p = awaitPointerEvent().changes.first(); if (!p.pressed) break } } }) { val r = CornerRadius(size.height / 2); drawRoundRect(Color.Gray.copy(alpha = .3f), cornerRadius = r); drawRoundRect(Brush.horizontalGradient(colors), cornerRadius = r); drawCircle(Color.White, size.height / 2 - 3, Offset(f.coerceIn(0f, 1f) * (size.width - size.height) + size.height / 2, size.height / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx())) } }

/** Wrapping grid whose tiles always fill the row, whatever the screen width. */
@Composable fun TileFlow(min: Dp, content: @Composable (Modifier) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) { val n = ((maxWidth + 8.dp) / (min + 8.dp)).toInt().coerceAtLeast(1); val w = (maxWidth - 8.dp * (n - 1)) / n - .5.dp; FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content(Modifier.width(w)) } }

/** Square asset tile with a caption, selection ring and long-press favourite. */
@Composable fun Tile(label: String, on: Boolean, modifier: Modifier = Modifier, star: Boolean = false, ratio: Float = 1f, onStar: (() -> Unit)? = null, onClick: () -> Unit, art: @Composable BoxScope.() -> Unit) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).semantics { if (on) selected = true }.combinedClickable(onLongClick = onStar, onLongClickLabel = "Favorite", role = Role.Button, onClick = onClick).padding(2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(12.dp)).background(pal.raised).border(if (on) 2.5.dp else 0.dp, if (on) pal.accent else Color.Transparent, RoundedCornerShape(12.dp)), Alignment.Center) { art(); if (star) Canvas(Modifier.align(Alignment.TopEnd).padding(6.dp).size(12.dp)) { val p = androidx.compose.ui.graphics.Path(); for (i in 0 until 10) { val a = -1.5708 + i * .62832; val r = if (i % 2 == 0) size.width / 2 else size.width / 4.6f; val x = size.width / 2 + (Math.cos(a) * r).toFloat(); val y = size.height / 2 + (Math.sin(a) * r).toFloat(); if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }; drawPath(p, Color(0xFFFFC23D)) } }
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (on) pal.accent else pal.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
/** First thing in an empty Favorites tab. */
fun androidx.compose.foundation.lazy.grid.LazyGridScope.noStars(show: Boolean) { if (show) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { Note("Touch and hold an item to keep it here.") } }
@Composable fun Note(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = pal.muted)
@Composable fun Head(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = pal.text)
@Composable fun Scroller(content: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically, content)

/** Bezier curve pad. [h] is x1,y1,x2,y2. */
@Composable fun BezierPad(h: FloatArray, preview: (Float) -> Float, modifier: Modifier = Modifier, onChange: (FloatArray) -> Unit) {
    val cur by rememberUpdatedState(h); val set by rememberUpdatedState(onChange); val line = pal.line; val acc = pal.accent; val tx = pal.text
    Canvas(modifier.semantics { contentDescription = "Curve handles" }.pointerInput(Unit) {
        val m = .22f; fun pos(x: Float, y: Float) = Offset(x * size.width, size.height * (1 - (y + m) / (1 + 2 * m)))
        awaitEachGesture { val d = awaitFirstDown(); val a = (d.position - pos(cur[0], cur[1])).getDistance(); val b = (d.position - pos(cur[2], cur[3])).getDistance(); val k = if (a <= b) 0 else 2; while (true) { val c = awaitPointerEvent().changes.first(); if (!c.pressed) break; c.consume(); val n = cur.copyOf(); n[k] = (c.position.x / size.width).coerceIn(0f, 1f); n[k + 1] = ((1 - c.position.y / size.height) * (1 + 2 * m) - m).coerceIn(-m * 2.4f, 1 + m * 2.4f); set(n) } }
    }) {
        val m = .22f; fun pos(x: Float, y: Float) = Offset(x * size.width, size.height * (1 - (y + m) / (1 + 2 * m)))
        for (y in listOf(0f, .5f, 1f)) drawLine(line, pos(0f, y), pos(1f, y), 1.dp.toPx()); for (x in listOf(.25f, .5f, .75f)) drawLine(line.copy(alpha = .5f), pos(x, -m), pos(x, 1 + m), 1.dp.toPx())
        val p = androidx.compose.ui.graphics.Path(); for (i in 0..60) { val x = i / 60f; val o = pos(x, preview(x)); if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y) }; drawPath(p, acc, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
        drawLine(tx, pos(0f, 0f), pos(h[0], h[1]), 1.5.dp.toPx()); drawLine(tx, pos(1f, 1f), pos(h[2], h[3]), 1.5.dp.toPx()); drawCircle(tx, 8.dp.toPx(), pos(h[0], h[1])); drawCircle(tx, 8.dp.toPx(), pos(h[2], h[3]))
    }
}

/** Editable points on a vertical scale, used for speed and tone curves. */
@Composable fun PointPad(pts: List<Offset>, modifier: Modifier = Modifier, color: Color = pal.accent, guide: Float? = null, fixedX: Boolean = false, curve: (Float) -> Float, onDone: () -> Unit = {}, label: String, onChange: (Int, Offset) -> Unit) {
    val cur by rememberUpdatedState(pts); val set by rememberUpdatedState(onChange); val done by rememberUpdatedState(onDone); val line = pal.line; val tx = pal.text
    Canvas(modifier.semantics { contentDescription = label }.pointerInput(fixedX) {
        var k = -1; detectDragGestures(onDragStart = { o -> k = cur.indices.minByOrNull { i -> (Offset(cur[i].x * size.width, (1 - cur[i].y) * size.height) - o).getDistance() } ?: -1 }, onDragEnd = { done() }, onDragCancel = { done() }) { c, d -> c.consume(); if (k in cur.indices && c.positionChangeIgnoreConsumed() != Offset.Zero) { val p = cur[k]; set(k, Offset(if (fixedX) p.x else (p.x + d.x / size.width).coerceIn(0f, 1f), (p.y - d.y / size.height).coerceIn(0f, 1f))) } }
    }) {
        for (i in 0..4) drawLine(line.copy(alpha = .6f), Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), 1.dp.toPx()); if (guide != null) drawLine(line, Offset(0f, (1 - guide) * size.height), Offset(size.width, (1 - guide) * size.height), 2.dp.toPx())
        val p = androidx.compose.ui.graphics.Path(); for (i in 0..80) { val x = i / 80f; val y = (1 - curve(x).coerceIn(0f, 1f)) * size.height; if (i == 0) p.moveTo(0f, y) else p.lineTo(x * size.width, y) }; drawPath(p, color, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx())); pts.forEach { drawCircle(tx, 8.dp.toPx(), Offset(it.x * size.width, (1 - it.y) * size.height)); drawCircle(color, 5.dp.toPx(), Offset(it.x * size.width, (1 - it.y) * size.height)) }
    }
}
fun Int.compose() = Color(this)
fun Color.argb() = toArgb()
fun timecode(us: Long, fps: Int = 0): String { val t = us.coerceAtLeast(0) / 1000; val b = "%02d:%02d".format(t / 60000, t / 1000 % 60).let { if (t >= 3600000) "%d:%s".format(t / 3600000, "%02d:%02d".format(t / 60000 % 60, t / 1000 % 60)) else it }; return if (fps > 0) "$b.%03d".format(t % 1000) else b }
/** A number without padding zeros: 0.125, 0.5, 2. */
fun num(v: Float): String = "%.3f".format(java.util.Locale.US, v).trimEnd('0').trimEnd('.')
fun bytes(n: Long): String = when { n >= 1_000_000_000 -> "%.1f GB".format(n / 1e9); n >= 1_000_000 -> "%.0f MB".format(n / 1e6); else -> "%.0f KB".format(n / 1e3) }
