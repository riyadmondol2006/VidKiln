package com.riyadm.vidkiln.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.model.*

/** What the caption list is doing. It outlives the panel, like the transcript's marks. */
object CaptionEdit { var find by mutableStateOf(""); var by by mutableStateOf(""); var case by mutableStateOf(false); var finding by mutableStateOf(false)
    /** The caption being edited. */
    var id by mutableStateOf<String?>(null) }

/** Every caption with its times. Text is edited in place, and the open row offers the tools for that caption. */
@Composable fun ColumnScope.CaptionList(m: EditorModel, head: @Composable () -> Unit) {
    val p = m.project; val e = CaptionEdit; val all = remember(p.layers) { Captions.all(p) }; val find = if (e.finding) e.find else ""; val l = remember(all, find, e.case, e.id) { all.filter { it.id == e.id || Captions.has(it, find, e.case) } }; val hits = remember(all, find, e.case) { Captions.count(p, find, e.case) }
    val pos = m.player.position.collectAsStateWithLifecycle(); val now by remember(all) { derivedStateOf { all.lastOrNull { it.start <= pos.value && pos.value < it.end }?.id } }; val list = rememberLazyListState(); var shift by remember { mutableStateOf(false) }; var times by remember { mutableStateOf<Item?>(null) }
    LaunchedEffect(Unit) { val k = l.indexOfFirst { it.id == (e.id ?: now) }; if (k > 2) list.scrollToItem(k + 1) }
    DisposableEffect(Unit) { onDispose { m.done(); e.id = null } }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "head") { Column { head(); Spacer(Modifier.height(8.dp)); Scroller { Chip("Find and replace", e.finding, icon = Icons.Rounded.FindReplace) { e.finding = !e.finding }; Chip("Shift all times", false, icon = Icons.Rounded.MoreTime) { shift = true } }
            if (e.finding) { Spacer(Modifier.height(8.dp)); Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Slot(e.find, "Find in captions", Modifier.weight(1f)) { e.find = it }; Text(if (find.isEmpty()) "" else "$hits found", Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.bodySmall, color = pal.muted) }
                Spacer(Modifier.height(8.dp)); Row(Modifier.padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Slot(e.by, "Replace with", Modifier.weight(1f)) { e.by = it }; TextButton({ m.edit("Replace in captions") { q -> Captions.replace(q, find, e.by, e.case) }; m.done(); m.snack = Snack("Replaced $hits ${if (hits == 1) "match" else "matches"}", true) }, Modifier.heightIn(min = 48.dp), enabled = hits > 0) { Text("Replace all") } }
                Toggle("Match capital letters", e.case) { e.case = it } }
            Spacer(Modifier.height(6.dp)); if (l.isEmpty()) Note("No caption contains \"$find\".") } }
        items(l, key = { it.id }) { c -> CaptionRow(m, c, e.id == c.id, now == c.id, { times = c }) }
    }
    if (shift) ShiftDialog(all, { shift = false }) { d -> shift = false; m.edit("Shift captions") { q -> Captions.shift(q, d) }; m.done(); val by = all.firstNotNullOfOrNull { c -> m.project.find(c.id)?.let { n -> n.start - c.start }?.takeIf { x -> x != 0L } } ?: 0L /* locked ones stay, so the first may not have moved */; m.snack = if (by == 0L) Snack(if (all.any { it.locked }) "Unlock the captions before moving them." else "The first caption is already at the start.") else Snack("Captions moved %s s %s".format(num(kotlin.math.abs(by) / 1e6f), if (by > 0) "later" else "earlier"), true) }
    times?.let { c -> TimesDialog(c, { times = null }) { a, b -> times = null; m.edit("Caption time") { q -> Captions.retime(q, c.id, a, b) }; m.done() } }
}

@Composable private fun CaptionRow(m: EditorModel, c: Item, open: Boolean, now: Boolean, onTimes: () -> Unit) {
    val text = c.text?.text.orEmpty(); var v by remember(c.id) { mutableStateOf(TextFieldValue(text)) }; if (v.text != text) v = TextFieldValue(text, TextRange(v.selection.end.coerceAtMost(text.length)))
    fun free(): Boolean { if (c.locked) m.snack = Snack("Unlock the caption before changing it."); return !c.locked }
    Column(Modifier.fillMaxWidth().background(if (open) pal.raised else Color.Transparent)) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp)) {
            Column(Modifier.widthIn(min = 72.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Go to this caption") { m.player.seek(c.start) }.padding(horizontal = 8.dp), Arrangement.Center) { Text(timecode(c.start, 30).dropLast(1), style = Digits, color = if (now) pal.accent else pal.text, maxLines = 1); Text(timecode(c.end, 30).dropLast(1), style = Digits, color = pal.muted, maxLines = 1) }
            BasicTextField(v, { n -> if (n.text == v.text) v = n else if (free()) { v = n; m.edit("Edit caption", "cap:${c.id}") { q -> q.update(c.id) { i -> Captions.retype(i, n.text) } } } },
                Modifier.weight(1f).heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 12.dp).onFocusChanged { f -> if (f.isFocused) { if (CaptionEdit.id != c.id) { m.done(); CaptionEdit.id = c.id; m.player.pause(); if (m.time < c.start || m.time >= c.end) m.player.seek(c.start + c.dur / 2) /* past any animation at its start */; if (!m.multi) m.selection = setOf(c.id) } } else m.done() }.semantics { contentDescription = "Caption at ${timecode(c.start)}" },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = pal.text), cursorBrush = SolidColor(pal.accent))
        }
        if (open) Box(Modifier.padding(bottom = 8.dp)) { Scroller {
            Chip("Split at cursor", false, Modifier.heightIn(min = 48.dp), Icons.Rounded.ContentCut) { if (free()) { val (n, id) = Captions.split(m.project, c.id, v.selection.end); if (id == null) m.snack = Snack("Put the cursor between two words first.") else { m.done(); m.edit("Split caption") { n }; m.done() } } }
            Chip("Join with next", false, Modifier.heightIn(min = 48.dp), Icons.AutoMirrored.Rounded.CallMerge) { val x = Captions.next(m.project, c.id); if (x == null) m.snack = Snack("This is the last caption.") else if (x.locked) m.snack = Snack("Unlock the next caption first.") else if (free()) { m.done(); m.edit("Join captions") { q -> Captions.merge(q, c.id) }; m.done() } }
            Chip("Times", false, Modifier.heightIn(min = 48.dp), Icons.Rounded.Timer) { if (free()) onTimes() }
            Chip("Delete", false, Modifier.heightIn(min = 48.dp), Icons.Rounded.DeleteOutline) { if (free()) { m.done(); CaptionEdit.id = null; m.edit("Delete caption") { q -> Edit.delete(q, setOf(c.id)) }; m.done(); m.snack = Snack("Deleted", true) } }
        } }
    }
}
/** A plain one-line field in the style of the panel search. */
@Composable private fun Slot(v: String, hint: String, modifier: Modifier, on: (String) -> Unit) = BasicTextField(v, { on(it.take(80)) }, modifier.height(48.dp).clip(RoundedCornerShape(12.dp)).background(pal.raised).semantics { contentDescription = hint }, textStyle = MaterialTheme.typography.bodyLarge.copy(color = pal.text), singleLine = true, cursorBrush = SolidColor(pal.accent)) { inner -> Box(Modifier.fillMaxSize().padding(horizontal = 12.dp), Alignment.CenterStart) { if (v.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = pal.muted, maxLines = 1); inner() } }

@Composable private fun ShiftDialog(all: List<Item>, onDismiss: () -> Unit, onSet: (Long) -> Unit) { var later by remember { mutableStateOf(true) }; var t by remember { mutableStateOf("0.5") }; val s = parseTime(t)?.takeIf { it > 0 }
    AlertDialog(onDismiss, { TextButton({ onSet(if (later) s!! else -s!!) }, enabled = s != null) { Text("Shift") } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } }, title = { Text("Shift all captions") }, text = { Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
        Text("Moves ${if (all.size == 1) "the caption" else "all ${all.size} captions"} together. The distances between them stay.", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip("Earlier", !later, Modifier.weight(1f).heightIn(min = 48.dp)) { later = false }; Chip("Later", later, Modifier.weight(1f).heightIn(min = 48.dp)) { later = true } }
        OutlinedTextField(t, { t = it.take(10) }, singleLine = true, label = { Text("Seconds") }, isError = s == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done)) } }) }
@Composable private fun TimesDialog(c: Item, onDismiss: () -> Unit, onSet: (Long, Long) -> Unit) { var a by remember { mutableStateOf(timecode(c.start, 30)) }; var b by remember { mutableStateOf(timecode(c.end, 30)) }; val s = if (a == timecode(c.start, 30)) c.start else parseTime(a); val e = if (b == timecode(c.end, 30)) c.end else parseTime(b) /* the fields round to milliseconds, and a time nobody touched has to stay exactly where it is */; val ok = s != null && e != null && e - s >= Edit.MIN
    AlertDialog(onDismiss, { TextButton({ onSet(s!!, e!!) }, enabled = ok) { Text("Set") } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } }, title = { Text("Caption times") }, text = { Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(a, { a = it.take(14) }, singleLine = true, label = { Text("Starts at") }, isError = s == null); OutlinedTextField(b, { b = it.take(14) }, singleLine = true, label = { Text("Ends at") }, isError = e == null || s != null && !ok, supportingText = { Text(if (s != null && e != null && !ok) "The end has to come after the start." else "Seconds, or minutes:seconds.") }) } }) }
