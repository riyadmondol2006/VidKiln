package com.riyadm.vidkiln.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.LastPage
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.model.Edit
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.SEC
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

@Composable fun EditorScreen(m: EditorModel, onBack: () -> Unit, onLesson: (Lesson) -> Unit = {}, onExport: () -> Unit) {
    val st = remember { TimelineState() }; var full by remember { mutableStateOf(false) }; val raw = m.prefs.raw(); val low = lowWindow; /* a phone on its side needs another split than one held upright */ val upright = m.project.aspect < UPRIGHT; val shareKey = if (!low) "timelineShare" else if (upright) "timelineShareUpright" else "timelineShareLow"; val usual = if (low && upright) .54f else .42f; var share by remember(shareKey) { mutableFloatStateOf(raw.getFloat(shareKey, usual)) }; var panelShare by remember { mutableFloatStateOf(raw.getFloat("panelShare", .42f)) }; val big = share > .6f; val flip = { share = if (big) usual else .74f }; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
    /** Saving can take a moment. A second press must not leave once more, or it would pull people away from the page they have opened meanwhile. */
    var leaving by remember { mutableStateOf(false) }
    fun back() { when { full -> full = false; m.task != null -> {}; m.tool != null -> { m.done(); m.tool = null; m.overlay = "normal" }; m.multi -> { m.multi = false; m.selection = emptySet() }; m.selection.isNotEmpty() -> m.selection = emptySet(); m.nest.isNotEmpty() -> m.closeGroup(); !leaving && !m.left -> { leaving = true; scope.launch { try { m.leave() } finally { leaving = false }; onBack() } } } }
    BackHandler { back() }
    LaunchedEffect(m.snack) { m.snack?.let { s -> val r = snack.showSnackbar(s.text, if (s.undo) "Undo" else null, duration = SnackbarDuration.Short); if (r == SnackbarResult.ActionPerformed) m.undo(); if (m.snack === s) m.snack = null } }
    LaunchedEffect(m.tool, m.selection) { m.dropEmptyText() }
    LaunchedEffect(m.tool) { if (m.tool !in setOf("draw", "adddraw", "track", "cutout", "mask", "chroma")) m.overlay = "normal" }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }; LaunchedEffect(m.tool) { if (m.tool == null) runCatching { focus.requestFocus() } }
    // The list goes away only when it was read. Android may build the screen again before that, for example after a change of the font size.
    val noteId = m.rootId; var notes by remember(noteId) { mutableStateOf(m.store.notes[noteId]) }; val read = { m.store.notes.remove(noteId); notes = null }
    notes?.let { l -> AlertDialog({ read() }, { TextButton({ read() }) { Text("Got it") } }, title = { Text("Opened from KineMaster") }, text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { Text("Clips, timing, keyframes and settings are in place. Some things look different:", style = MaterialTheme.typography.bodyMedium); l.forEach { Row { Text("•", Modifier.width(16.dp)); Text(it, style = MaterialTheme.typography.bodyMedium) } } } }) }
    HideStatusBar(low || full, WindowInsets.isImeVisible)
    // Turning the phone takes the keyboard away. Whoever was typing on the picture gets it back.
    val ime = WindowInsets.isImeVisible; val typedUntil = remember { longArrayOf(0) }; DisposableEffect(ime) { if (ime) typedUntil[0] = Long.MAX_VALUE; onDispose { if (ime) typedUntil[0] = android.os.SystemClock.uptimeMillis() } }
    val held = androidx.compose.ui.platform.LocalConfiguration.current.orientation; val last = remember { intArrayOf(held) }; LaunchedEffect(held) { if (last[0] != held) { last[0] = held; if (Typing.on(m) && typedUntil[0] > android.os.SystemClock.uptimeMillis() - 1000) { delay(350); if (Typing.on(m)) Typing.wake++ } } }
    // These move between the layouts instead of being built again, so turning the phone keeps the open panel, its scroll position and what was typed or picked in it.
    val preview = remember(m) { movableContentOf<Modifier> { md -> Preview(m, md) } }; val timeline = remember(m) { movableContentOf<Boolean, Boolean> { compact, cuts -> Timeline(m, st, compact = compact, cuts = cuts) } }; val panels = remember(m) { movableContentOf<String> { t -> key(t) { ToolPanel(m, t) } } }
    if (full) { FullPreview(m) { full = false }; return }
    Scaffold(Modifier.focusRequester(focus).focusable().onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && m.task == null && m.tool !in setOf("text", "tts", "ttsnew", "graphic", "transition", "rename", "textstyle", "audio", "stickers", "effects", "fx", "filter", "transcript", "replace")) Keys.handle(m, e, st, { back() }, { full = true }, flip, onExport) else false }, containerColor = pal.bg, snackbarHost = { SnackbarHost(snack, if (low) Modifier.windowInsetsPadding(WindowInsets.navigationBars) else Modifier) }, contentWindowInsets = if (low) WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).union(WindowInsets.ime) /* the timeline may go down to the edge, below the bar for gestures */ else WindowInsets.safeDrawing) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) { val density = LocalDensity.current.density
            val W = maxWidth; val H = maxHeight; val conf = androidx.compose.ui.platform.LocalConfiguration.current; val wide = W >= 560.dp /* less is too narrow for two columns, for example beside another app */ && (m.project.set.landscapeUi ?: (conf.screenWidthDp > conf.screenHeightDp || W >= 840.dp)) /* the whole screen decides, or the keyboard would flip the layout */; val squeezed = !wide && H < 440.dp && conf.screenHeightDp >= 480; val typed = m.tool != null && H < 480.dp && WindowInsets.isImeVisible
            if (wide && low) Low(m, W, H, typed, share, { d -> share = (share - d / (H.value * density * .9f)).coerceIn(.24f, .8f) }, { raw.edit().putFloat(shareKey, share).apply() }, big, flip, { back() }, { full = true }, onLesson, onExport, preview, timeline, panels)
            else if (wide) Column(Modifier.fillMaxSize()) {
                val side = (W * .34f).coerceIn(280.dp, 400.dp); if (!typed) { TopBar(m, { back() }, onExport); LessonBar(m, onLesson) } // nothing would be left of the picture above the keyboard
                fun drag(px: Float) { share = (share - px / (H.value * density * .8f)).coerceIn(.24f, .8f) }
                Row(Modifier.weight(1f - share)) {
                    Column(Modifier.weight(1f)) { if (typed) TopBar(m, { back() }, onExport, compact = true); preview(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp)); if (!typed) Transport(m, { full = true }, big, flip, W >= 560.dp, ::drag) { raw.edit().putFloat(shareKey, share).apply() } }
                    Box(Modifier.width(side).fillMaxHeight().background(pal.surface)) { val t = m.tool; if (t != null) panels(t) else ToolGrid(m) }
                }
                if (!typed) Box(Modifier.weight(share)) { timeline(false, true) }
            } else Column(Modifier.fillMaxSize()) {
                TopBar(m, { back() }, onExport); if (!squeezed) LessonBar(m, onLesson); val panel = m.tool; val typing = panel == "text" && WindowInsets.isImeVisible /* the picture needs the room then */; val ph = if (squeezed) (if (panel == "text") minOf(128.dp, H * .56f) else H * .56f) else (H * panelShare).coerceIn(minOf(230.dp, H * .5f), H * .66f)
                fun drag(px: Float) { share = (share - px / (H.value * density * .7f)).coerceIn(.24f, .8f) }
                preview(Modifier.weight(if (panel == null) 1f - share else 1f).fillMaxWidth()); if (!squeezed && !typing) Transport(m, { full = true }, big, flip, W >= 560.dp, if (panel == null) ::drag else null) { raw.edit().putFloat(shareKey, share).apply() }
                if (!squeezed && !typing) Box(if (panel == null) Modifier.weight(share) else Modifier.height(if (H > 720.dp) 104.dp else 76.dp)) { timeline(panel != null, panel == null) }
                AnimatedContent(panel, Modifier.fillMaxWidth(), transitionSpec = { (slideInVertically { it / 5 } + fadeIn()) togetherWith fadeOut() }, label = "panel") { t -> if (t == null) ToolBar(m) else Column(Modifier.fillMaxWidth().height(ph).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(pal.surface)) {
                    Handle("Resize panel", 16.dp, { d -> panelShare = (panelShare - d / (H.value * density)).coerceIn(.3f, .66f) }) { raw.edit().putFloat("panelShare", panelShare).apply() }
                    if (t == m.tool) panels(t) else Box(Modifier.fillMaxSize().background(pal.surface)) } }
            }
            m.task?.let { TaskCard(it) { m.cancelTask() } }
        }
    }
}

@Composable private fun TopBar(m: EditorModel, onBack: () -> Unit, onExport: () -> Unit, compact: Boolean = false) = Row(Modifier.fillMaxWidth().height(if (compact) 44.dp else 54.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = onBack); Text(if (m.nest.isNotEmpty()) "Inside group" else m.project.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    IconBtn(Icons.AutoMirrored.Rounded.Undo, "Undo", enabled = m.canUndo) { m.undo() }; IconBtn(Icons.AutoMirrored.Rounded.Redo, "Redo", enabled = m.canRedo) { m.redo() }; TurnButton(m); ExportBtn(m, onExport)
}
@Composable private fun ExportBtn(m: EditorModel, onExport: () -> Unit) { val inside = m.nest.isNotEmpty(); Button({ if (inside) m.closeGroup() else onExport() }, Modifier.padding(start = 4.dp, end = 8.dp).height(40.dp), enabled = inside || m.project.dur > 0, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 18.dp)) { Text(if (inside) "Done" else "Export", maxLines = 1, softWrap = false) } }
/** A bar to drag up and down. */
@Composable private fun Handle(label: String, height: Dp, onDrag: (Float) -> Unit, onEnd: () -> Unit) { val drag by rememberUpdatedState(onDrag); val end by rememberUpdatedState(onEnd); Box(Modifier.fillMaxWidth().height(height).draggable(rememberDraggableState { d -> drag(d) }, Orientation.Vertical, onDragStopped = { end() }).semantics { contentDescription = label }, Alignment.Center) { Box(Modifier.size(34.dp, 4.dp).clip(CircleShape).background(pal.line)) } }

/** Videos narrower than this get the full height of a low window. */
private const val UPRIGHT = .9f

/**
 * The editor for a phone on its side. There is no top bar: what it holds elsewhere stands in a strip under the left thumb, so the picture starts at the edge.
 * An upright video gets the whole height, with tools and timeline beside it. A wide one shares the top with the tools, over a timeline as wide as the screen.
 * An open panel takes the room of the timeline, which stays as a narrow strip for finding the moment.
 */
@Composable private fun Low(m: EditorModel, w: Dp, h: Dp, typed: Boolean, share: Float, onDrag: (Float) -> Unit, onDragEnd: () -> Unit, big: Boolean, onBig: () -> Unit, onBack: () -> Unit, onFull: () -> Unit, onLesson: (Lesson) -> Unit, onExport: () -> Unit, preview: @Composable (Modifier) -> Unit, timeline: @Composable (Boolean, Boolean) -> Unit, panels: @Composable (String) -> Unit) {
    val a = m.project.aspect; val tool = m.tool
    // Next to the keyboard only the picture and the panel have room. They stay where they are in the tree and the rest around them goes: a text field that is moved loses the keyboard.
    val keys = typed && tool != null; val side = (w * .46f).coerceIn(264.dp, 420.dp); val room = w - STRIP; val slim = if (keys) 0.dp else if (m.item?.let { i -> !m.project.isMain(i.id) } == true) 124.dp else 88.dp
    val tools: @Composable (Modifier) -> Unit = { md -> Column(md) { PlayBar(m, onExport); if (m.lesson != null) LessonBar(m, onLesson); ToolTiles(m) } }
    val foot: @Composable () -> Unit = { Row(Modifier.fillMaxWidth().height(slim)) { Column(Modifier.width(64.dp).fillMaxHeight(), Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { PlayBtn(m, 44.dp); val pos by m.player.position.collectAsStateWithLifecycle(); Text(timecode(pos), style = Digits, fontSize = 11.sp, color = pal.muted, maxLines = 1) }; Box(Modifier.weight(1f)) { timeline(true, false) } } }
    val sheet = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)
    Row(Modifier.fillMaxSize()) { if (!keys) Strip(m, h, big, onBig, onBack, onFull)
        if (a < UPRIGHT) { preview(Modifier.width(if (keys) w - side else min(h * a, room * .42f)).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp)) { if (tool != null) { Box(Modifier.weight(1f).clip(sheet).background(pal.surface)) { panels(tool) }; if (!keys) foot() } else { tools(Modifier.weight(1f - share)); Handle("Resize timeline", 14.dp, onDrag, onDragEnd); Box(Modifier.weight(share)) { timeline(true, true) } } }
        } else Column(Modifier.weight(1f).fillMaxHeight()) { val top = if (tool != null) h - slim else (h - 14.dp) * (1f - share)
            Row(Modifier.weight(1f)) { preview(Modifier.width(if (keys) w - side else min(top * a, room - if (tool != null) 316.dp else 304.dp)).fillMaxHeight()); if (tool != null) Box(Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp).clip(sheet).background(pal.surface)) { panels(tool) } else tools(Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp)) }
            if (tool == null) { Handle("Resize timeline", 14.dp, onDrag, onDragEnd); Box(Modifier.fillMaxWidth().height((h - 14.dp) * share)) { timeline(true, true) } } else if (!keys) foot()
        }
    }
}
private val STRIP = 50.dp
/** What is needed all the time, under the left thumb. With something selected, that is what you do with it. */
@Composable private fun Strip(m: EditorModel, h: Dp, big: Boolean, onBig: () -> Unit, onBack: () -> Unit, onFull: () -> Unit) { val sel = m.selection.isNotEmpty(); val n = 8; val each = (h / n).coerceIn(40.dp, 52.dp)
    Column(Modifier.width(STRIP).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.SpaceBetween, Alignment.CenterHorizontally) { val md = Modifier.height(each)
        IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Back", md, onClick = onBack); IconBtn(Icons.AutoMirrored.Rounded.Undo, "Undo", md, enabled = m.canUndo) { m.undo() }; IconBtn(Icons.AutoMirrored.Rounded.Redo, "Redo", md, enabled = m.canRedo) { m.redo() }
        if (sel) { IconBtn(Icons.Rounded.DeleteOutline, "Delete", md, tint = pal.danger) { m.delete() }; IconBtn(Icons.Rounded.ContentCopy, "Duplicate", md) { m.duplicate() } } else { IconBtn(Icons.Rounded.Fullscreen, "Full-screen preview", md, onClick = onFull); IconBtn(if (big) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore, if (big) "Smaller timeline" else "Bigger timeline", md, onClick = onBig) }
        Several(m, md); TurnButton(m, md); More(m, onFull, big, onBig, false, md) } }
/** Time, playback and Export over the tools. */
@Composable private fun PlayBar(m: EditorModel, onExport: () -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) { val room = maxWidth - 170.dp * (LocalDensity.current.fontScale - 1); Row(Modifier.fillMaxWidth().height(50.dp), verticalAlignment = Alignment.CenterVertically) { Clock(m, Modifier.weight(1f), total = room >= 300.dp); PlayKeys(m, 44.dp, cuts = room >= 380.dp); Spacer(Modifier.width(6.dp)); ExportBtn(m, onExport) } }
/** The tools as tiles without a heading: the timeline shows what they belong to. The way to all the others takes the last place that is in sight, so nobody has to scroll to find out that there is more. */
@Composable private fun ToolTiles(m: EditorModel) { val it = m.item; val l = tools(m); Column(Modifier.fillMaxSize()) { if (it?.src?.uri?.let { u -> u in m.missing } == true) Lost(m, it)
    BoxWithConstraints(Modifier.weight(1f)) { val seen = ((maxWidth - 4.dp) / TILE).toInt().coerceAtLeast(1) * ((maxHeight - 2.dp) / 60.dp).toInt().coerceAtLeast(1); val at = if (m.multi) -1 else (seen - 1).coerceIn(0, l.size)
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(TILE), Modifier.fillMaxSize(), contentPadding = PaddingValues(2.dp)) { items(if (at < 0) l.size else l.size + 1) { i -> if (i == at) ToolBtn(Icons.Rounded.Apps, "All tools", tint = pal.accent, width = TILE) { m.tool = "all" } else { val t = l[if (at in 0..<i) i - 1 else i]; ToolBtn(t.icon, t.label, width = TILE) { run(m, t) } } } } } } }
private val TILE = 70.dp

@Composable private fun Transport(m: EditorModel, onFull: () -> Unit, big: Boolean, onBig: () -> Unit, sides: Boolean, onDrag: ((Float) -> Unit)? = null, onDragEnd: () -> Unit = {}) {
    val state = rememberDraggableState { d -> onDrag?.invoke(d) }
    Row(Modifier.fillMaxWidth().height(48.dp).then(if (onDrag != null) Modifier.draggable(state, Orientation.Vertical, onDragStopped = { onDragEnd() }) else Modifier).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) { Clock(m, Modifier.weight(1f)); PlayKeys(m, 48.dp); Row(Modifier.weight(1f), Arrangement.End) { Several(m); More(m, onFull, big, onBig, sides) } }
}
/** The time, which opens [GoTo]. In a narrow place the length goes below it. */
@Composable private fun Clock(m: EditorModel, modifier: Modifier, total: Boolean = true) { var go by remember { mutableStateOf(false) }; if (go) GoTo(m) { go = false }; val pos by m.player.position.collectAsStateWithLifecycle()
    BoxWithConstraints(modifier.clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Go to a time") { m.player.pause(); go = true }.heightIn(min = 44.dp).padding(start = 10.dp), Alignment.CenterStart) { val now = timecode(pos, 30); val all = timecode(m.project.dur); if (!total) Text(now, style = Digits, color = pal.text, maxLines = 1) else if (maxWidth / LocalDensity.current.fontScale < 118.dp) Column { Text(now, style = Digits, color = pal.text, maxLines = 1); Text(all, style = MaterialTheme.typography.labelSmall, color = pal.muted, maxLines = 1) } else Row { Text(now, style = Digits, color = pal.text, maxLines = 1); Text(" / $all", style = Digits, color = pal.muted, maxLines = 1) } } }
@Composable private fun PlayBtn(m: EditorModel, size: Dp) { val playing by m.player.playing.collectAsStateWithLifecycle(); Box(Modifier.size(size).clip(CircleShape).background(pal.text).clickable(onClickLabel = if (playing) "Pause" else "Play") { m.player.toggle() }.semantics { contentDescription = if (playing) "Pause" else "Play" }, Alignment.Center) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = pal.bg) } }
@Composable private fun PlayKeys(m: EditorModel, size: Dp, cuts: Boolean = true) {
    if (cuts) IconBtn(Icons.Rounded.SkipPrevious, "Previous cut") { m.player.seek(Edit.snapPoints(m.project).lastOrNull { it < m.time - 20_000 } ?: 0) }
    PlayBtn(m, size)
    if (cuts) IconBtn(Icons.Rounded.SkipNext, "Next cut") { m.player.seek(Edit.snapPoints(m.project).firstOrNull { it > m.time + 20_000 } ?: m.project.dur) } }
@Composable private fun Several(m: EditorModel, modifier: Modifier = Modifier) = IconBtn(Icons.Rounded.Checklist, "Select several", modifier, on = m.multi) { m.multi = !m.multi; if (!m.multi) m.selection = emptySet() }
@Composable private fun More(m: EditorModel, onFull: () -> Unit, big: Boolean, onBig: () -> Unit, sides: Boolean, modifier: Modifier = Modifier) { var menu by remember { mutableStateOf(false) }; Box { IconBtn(Icons.Rounded.MoreVert, "More", modifier) { menu = true }; DropdownMenu(menu, { menu = false }) { LocalEditorMenu(m, onFull, big, onBig, sides).forEach { (ic, n, f) -> DropdownMenuItem({ Text(n) }, { menu = false; f() }, leadingIcon = { Icon(ic, null) }) } } } }
/** Type a time, or step frame by frame. */
@Composable private fun GoTo(m: EditorModel, onDismiss: () -> Unit) { val pos by m.player.position.collectAsStateWithLifecycle(); var t by remember { mutableStateOf("") }; val v = parseTime(t); val f = SEC / m.project.fps
    AlertDialog(onDismiss, { TextButton({ if (v != null) m.player.seek(v); onDismiss() }) { Text(if (v != null) "Go" else "Done") } }, title = { Text("Go to a time") }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { OutlinedTextField(t, { t = it.take(12) }, singleLine = true, placeholder = { Text(timecode(pos, 30)) }, isError = t.isNotEmpty() && v == null, supportingText = { Text("Seconds, or minutes:seconds. The project is ${timecode(m.project.dur, 30)} long.") }, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Go), keyboardActions = androidx.compose.foundation.text.KeyboardActions { if (v != null) { m.player.seek(v); onDismiss() } }); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip("Frame", false, Modifier.weight(1f), Icons.AutoMirrored.Rounded.KeyboardArrowLeft) { m.player.seek(m.time - f) }; Chip("Frame", false, Modifier.weight(1f), Icons.AutoMirrored.Rounded.KeyboardArrowRight) { m.player.seek(m.time + f) } } } }) }
fun parseTime(s: String): Long? { val p = s.trim().replace(',', '.').split(':'); if (s.isBlank() || p.size > 3) return null; var r = 0.0; for (x in p) r = r * 60 + (x.toDoubleOrNull()?.takeIf { it >= 0 && it < 1e6 } ?: return null); return (r * SEC).roundToLong() }
/** [sides] is whether there is room for two columns. */
private fun LocalEditorMenu(m: EditorModel, onFull: () -> Unit, big: Boolean, onBig: () -> Unit, sides: Boolean) = listOfNotNull(Triple(Icons.Rounded.Fullscreen, "Full-screen preview", onFull), Triple(Icons.Rounded.FirstPage, "Go to start") { m.player.seek(0) }, Triple(Icons.AutoMirrored.Rounded.LastPage, "Go to end") { m.player.seek(m.project.dur) }, Triple(if (big) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore, if (big) "Smaller timeline" else "Bigger timeline", onBig), Triple(Icons.Rounded.BookmarkAdd, "Marker here") { m.edit("Marker") { p -> p.copy(markers = (p.markers + com.riyadm.vidkiln.model.Marker(m.time)).sortedBy { it.t }) } }, Triple(Icons.Rounded.SelectAll, "Select all layers") { m.multi = true; m.selection = m.project.layers.map { it.id }.toSet() + m.project.audio.map { it.id } }, Triple(Icons.Rounded.ContentPaste, "Paste") { m.paste() }, if (!sides) null else Triple(Icons.Rounded.VerticalSplit, if (m.project.set.landscapeUi == true) "Automatic layout" else "Side-by-side layout") { m.edit("Layout") { p -> p.copy(set = p.set.copy(landscapeUi = if (p.set.landscapeUi == true) null else true)) } }, Triple(Icons.Rounded.AspectRatio, "Canvas and project") { m.selection = emptySet(); m.tool = "canvas" }, Triple(Icons.Rounded.History, "History") { m.tool = "history" })

@Composable private fun multiTools(m: EditorModel): List<Tool> { val n = m.selection; val l = m.project; return listOf(Tool("g", "Group", Icons.Rounded.Folder, "") { it.group() }, Tool("d", "Delete", Icons.Rounded.DeleteOutline, "") { it.delete() }, Tool("c", "Duplicate here", Icons.Rounded.ContentCopy, "") { it.duplicate(true) }, Tool("cp", "Copy", Icons.Rounded.FileCopy, "") { it.copy() }, Tool("mv", "To playhead", Icons.Rounded.VerticalAlignCenter, "") { q -> val s = q.project.all.filter { i -> i.id in n && !q.project.isMain(i.id) }.minOfOrNull { i -> i.start }; if (s != null) q.edit("Move to playhead") { p -> Edit.moveBy(p, n, q.time - s) } }, Tool("t", "Same type", Icons.Rounded.SelectAll, "") { q -> val k = l.all.filter { it.id in n }.map { it.kind to it.caption }.toSet(); q.selection = l.all.filter { (it.kind to it.caption) in k && !l.isMain(it.id) }.map { it.id }.toSet() }, Tool("p", "Pin", Icons.Rounded.PushPin, "") { q -> q.update("Pin") { it.copy(pinned = true) } }, Tool("lk", "Lock", Icons.Rounded.Lock, "") { q -> val s = q.selection; q.edit("Lock") { p -> val on = s.any { x -> p.find(x)?.locked != true }; p.update(s) { it.copy(locked = on) } } }, Tool("h", "Hide", Icons.Rounded.VisibilityOff, "") { q -> q.update("Hide") { it.copy(hidden = !it.hidden) } }, Tool("ps", "Paste style", Icons.Rounded.FormatPaint, "") { it.pasteStyle() }, Tool("s", "Split", Icons.Rounded.ContentCut, "") { it.split() }) }
@Composable private fun tools(m: EditorModel): List<Tool> { val it = m.item; return if (m.multi || m.selection.size > 1) multiTools(m) else if (it == null) addTools else { val main = m.project.isMain(it.id); itemTools.filter { t -> t.show(it, main) }.let { l -> l.filter { t -> t.top } } } }
private fun run(m: EditorModel, t: Tool) { if (t.act != null) t.act.invoke(m) else m.tool = t.id }

@Composable private fun ToolBar(m: EditorModel) { val it = m.item; val l = tools(m); val lost = it?.src?.uri?.let { u -> u in m.missing } == true
    Column(Modifier.fillMaxWidth().background(pal.surface)) { if (lost) Lost(m, it!!)
        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp), verticalAlignment = Alignment.CenterVertically) { if (it != null && !m.multi) ToolBtn(Icons.Rounded.DeleteOutline, "Delete", tint = pal.danger, width = 62.dp) { m.delete() }; LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) { items(l, key = { t -> t.id }) { t -> ToolBtn(t.icon, t.label) { run(m, t) } } }; if (!m.multi) { VerticalDivider(Modifier.height(36.dp), color = pal.line); ToolBtn(Icons.Rounded.Apps, "All tools", width = 66.dp) { m.tool = "all" } } else Text("${m.selection.size} selected", Modifier.padding(end = 14.dp), style = MaterialTheme.typography.labelMedium, color = pal.muted) } } }
@Composable private fun ToolGrid(m: EditorModel) { val it = m.item; val l = tools(m); Column { if (it?.src?.uri?.let { u -> u in m.missing } == true) Lost(m, it); Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) { Text(if (m.multi) "${m.selection.size} selected" else it?.label ?: "Add", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis); if (it != null) IconBtn(Icons.Rounded.DeleteOutline, "Delete", tint = pal.danger) { m.delete() }; if (!m.multi) IconBtn(Icons.Rounded.Apps, "All tools") { m.tool = "all" } }; androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(76.dp), contentPadding = PaddingValues(8.dp)) { items(l.size) { i -> ToolBtn(l[i].icon, l[i].label, width = 76.dp) { run(m, l[i]) } } } } }
@Composable private fun Lost(m: EditorModel, it: Item) { val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) m.relink(it.src!!.uri, u) }; Row(Modifier.fillMaxWidth().background(pal.raised).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.LinkOff, null, tint = pal.danger); Text("The original file was moved or deleted.", Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), style = MaterialTheme.typography.bodySmall, color = pal.text); TextButton({ pick.launch(arrayOf("video/*", "image/*", "audio/*")) }) { Text("Find it") } } }

@Composable private fun BoxScope.TaskCard(t: Task, onCancel: () -> Unit) { Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .45f)).clickable(enabled = false) {}, Alignment.Center) { Column(Modifier.widthIn(max = 340.dp).padding(24.dp).clip(RoundedCornerShape(20.dp)).background(pal.surface).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) { Row { Text(t.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = pal.text); if (t.progress >= 0) Text("${(t.progress * 100).toInt()}%", style = Digits, color = pal.muted) }; if (t.progress >= 0) LinearProgressIndicator({ t.progress }, Modifier.fillMaxWidth().height(6.dp), trackColor = pal.line) else LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp), trackColor = pal.line); TextButton(onCancel, Modifier.align(Alignment.End)) { Text("Cancel") } } } }

@Composable private fun FullPreview(m: EditorModel, onClose: () -> Unit) { val pos by m.player.position.collectAsStateWithLifecycle(); val playing by m.player.playing.collectAsStateWithLifecycle(); var show by remember { mutableStateOf(true) }; LaunchedEffect(show, playing) { if (show && playing) { delay(2500); show = false } }; LaunchedEffect(Unit) { m.player.play() }
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = "Show controls") { show = !show }) { Preview(m, Modifier.fillMaxSize(), full = true); if (show) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(.55f)).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { IconBtn(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White) { m.player.toggle() }; Slider(pos.toFloat(), { m.player.seek(it.toLong()) }, Modifier.weight(1f), valueRange = 0f..m.project.dur.coerceAtLeast(1).toFloat()); Text(timecode(pos), Modifier.padding(horizontal = 10.dp), style = Digits, color = Color.White); TurnButton(m, tint = Color.White); IconBtn(Icons.Rounded.FullscreenExit, "Leave full screen", tint = Color.White, onClick = onClose) } } }

/** Hardware keyboard shortcuts. */
object Keys {
    val help = listOf("Space" to "Play or pause", "← →" to "Move one frame", "Shift + ← →" to "Move 0.1 s", "Ctrl + ← →" to "Move 5 s", "Home / End" to "Start / end", "Ctrl + , / ." to "Previous / next cut", "Ctrl + Z" to "Undo", "Ctrl + Shift + Z, Ctrl + Y" to "Redo", "D" to "Split", "S / F" to "Trim before / after playhead", "W" to "Split and freeze", "Delete" to "Delete", "Ctrl + D, Shift + D" to "Duplicate, or duplicate as a layer", "Ctrl + C / V" to "Copy / paste", "Ctrl + G" to "Group", "K" to "Keyframe", "Alt + ← →" to "Previous / next keyframe", "B" to "Marker", "Alt + B, Alt + Shift + B" to "Next / previous marker", "X" to "Bigger timeline", "V / C" to "Zoom timeline in / out", "G" to "Full screen", "Ctrl + ↑ ↓" to "Layer forward / back (Shift: all the way)", "Ctrl + F, Ctrl + Alt + F" to "Flip across / down", "( / )" to "Rotate 5° (Ctrl 45°)", "Alt + M / L / A" to "Media / overlay / audio", "Alt + T / S / E / H / R" to "Text / sticker / effect / draw / record", "Alt + Y / U / I" to "Capture: save / clip / layer", "Ctrl + Enter" to "Export", "Esc" to "Back")
    fun handle(m: EditorModel, e: KeyEvent, st: TimelineState, back: () -> Unit, full: () -> Unit, big: () -> Unit, export: () -> Unit): Boolean {
        val c = e.isCtrlPressed; val s = e.isShiftPressed; val a = e.isAltPressed; val f = SEC / m.project.fps; fun seek(d: Long): Boolean { m.player.seek(m.time + d); return true }; fun tool(t: String): Boolean { m.tool = t; return true }; fun go(x: () -> Unit): Boolean { x(); return true }; val cuts = { Edit.snapPoints(m.project) }; val it = m.item
        return when (e.key) {
            Key.Spacebar -> go { m.player.toggle() }; Key.Escape -> go(back); Key.DirectionLeft -> if (a) go { m.stepKey(-1) } else seek(if (c) -5 * SEC else if (s) -SEC / 10 else -f); Key.DirectionRight -> if (a) go { m.stepKey(1) } else seek(if (c) 5 * SEC else if (s) SEC / 10 else f); Key.MoveHome -> go { m.player.seek(0) }; Key.MoveEnd -> go { m.player.seek(m.project.dur) }
            Key.Comma -> if (c) go { m.player.seek(cuts().lastOrNull { q -> q < m.time - 20_000 } ?: 0) } else false; Key.Period -> if (c) go { m.player.seek(cuts().firstOrNull { q -> q > m.time + 20_000 } ?: m.project.dur) } else false
            Key.Z -> if (c) go { if (s) m.redo() else m.undo() } else false; Key.Y -> if (c) go { m.redo() } else if (a) go { m.capture("file") } else false; Key.U -> if (a) go { m.capture("right") } else false; Key.I -> if (a) go { m.capture("layer") } else false
            Key.D -> go { if (c) m.duplicate() else if (s) m.duplicateAsLayer() else m.split() }; Key.S -> if (a) tool("stickers") else go { m.trim(true) }; Key.F -> if (c) go { val k = if (a) "fv" else "fh"; m.update("Flip") { i -> i.copy(props = i.props + (k to 1 - i.p(k))) } } else go { m.trim(false) }; Key.W -> go { m.capture("freeze") }; Key.Delete, Key.Backspace -> if (m.selection.isNotEmpty()) go { m.delete() } else false
            Key.C -> if (c) go { m.copy() } else go { st.pps = (st.pps / 1.3f).coerceAtLeast(4f) }; Key.V -> if (c) go { m.paste() } else go { st.pps = (st.pps * 1.3f).coerceAtMost(900f) }; Key.G -> if (c) go { m.group() } else go(full); Key.X -> go(big)
            Key.K -> if (it != null) go { m.toggleKey(it.keys.keys.toList().ifEmpty { if (it.kind == Kind.AUDIO) listOf("vol") else listOf("x", "y", "scale", "rot", "alpha") }) } else false
            Key.B -> go { val ms = m.project.markers; if (a) (if (s) ms.lastOrNull { q -> q.t < m.time - 20_000 } else ms.firstOrNull { q -> q.t > m.time + 20_000 })?.let { q -> m.player.seek(q.t) } else m.edit("Marker") { p -> val h = p.markers.find { q -> kotlin.math.abs(q.t - m.time) < 60_000 }; p.copy(markers = if (h != null) p.markers - h else (p.markers + com.riyadm.vidkiln.model.Marker(m.time)).sortedBy { q -> q.t }) } }
            Key.DirectionUp -> if (c && it != null) go { m.edit("Order") { p -> Edit.order(p, it.id, if (s) Edit.Order.FRONT else Edit.Order.FORWARD) } } else false; Key.DirectionDown -> if (c && it != null) go { m.edit("Order") { p -> Edit.order(p, it.id, if (s) Edit.Order.BACK else Edit.Order.BACKWARD) } } else false
            Key.Nine -> if (s && it != null) go { m.set("rot", m.value(it, "rot") - if (c && a) 90 else if (c) 45 else 5, "Rotate") } else false; Key.Zero -> if (s && it != null) go { m.set("rot", m.value(it, "rot") + if (c && a) 90 else if (c) 45 else 5, "Rotate") } else false
            Key.M -> if (a) tool("media") else false; Key.L -> if (a) tool("overlay") else false; Key.A -> if (a) tool("audio") else if (c) go { m.multi = true; m.selection = (m.project.layers + m.project.audio).map { q -> q.id }.toSet() } else false; Key.T -> if (a) go { m.addText() } else false; Key.E -> if (a) tool("effects") else false; Key.H -> if (a) tool("adddraw") else false; Key.R -> if (a) tool("record") else false
            Key.Enter -> if (c && m.nest.isEmpty() && m.project.dur > 0) go(export) else false; else -> false
        }
    }
}
