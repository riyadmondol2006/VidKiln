package com.riyadm.vidkiln.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.App
import com.riyadm.vidkiln.data.paths
import com.riyadm.vidkiln.model.*
import kotlinx.coroutines.delay

/** One thing to try. [done] compares the editor with an earlier state of the project: once with the start of the step, once with the moment before the latest edit, so a detour never blocks the way. */
class Step(val say: String, val done: (EditorModel, Project) -> Boolean)
/** A tutorial you do instead of watch: a practice project and steps that tick themselves off. */
class Lesson(val id: String, val title: String, val about: String, val build: () -> Project, val steps: List<Step>)

class LessonRun(val lesson: Lesson, start: Project) {
    var step by mutableIntStateOf(0); private set
    var from by mutableStateOf(start); private set
    var last = start
    /** Whether the film has run since the step began. Scrolling the timeline is not playing. */
    var played = false
    val over get() = step >= lesson.steps.size
    fun next(p: Project) { step++; from = p; last = p; played = false }
    /** Whether [done] holds with [p] on the table. [back] says that undo brought [p] back: that alone is no progress, and the next edit counts from there. */
    fun check(p: Project, back: Boolean, done: (Project) -> Boolean): Boolean { if (back) { from = p; last = p }; val ok = done(from) || done(last); last = p; return ok }
}

object Lessons {
    private fun clip(fill: String, s: Int) = Item(kind = Kind.COLOR, name = "Practice clip", fill = fill, dur = s * SEC, fit = "fill")
    private fun three() = Project(main = listOf(clip("bg.mesh", 4), clip("bg.waves", 4), clip("bg.aurora", 4))).laidOut()
    private fun Project.words() = layers.filter { it.kind == Kind.TEXT }
    private fun EditorModel.playing() = player.playing.value
    private fun Project.changed(b: Project, f: (Item) -> Any?): Boolean = all.any { i -> b.find(i.id)?.let { o -> f(o) != f(i) } == true }
    /** The same clips in another order. */
    fun moved(p: Project, b: Project): Boolean { val x = p.main.map { it.id }; val y = b.main.map { it.id }; return x != y && x.sorted() == y.sorted() }
    /** Whether [t] lies in a transition, or just before a cut where the project has none. Never less than .3 s, because the position is only looked at four times a second. */
    fun crossing(p: Project, t: Long): Boolean { val l = p.main.dropLast(1); return l.filter { it.trans != null }.ifEmpty { l }.any { t in it.end - maxOf(it.trans?.dur ?: 0, 300_000)..it.end } }

    val all: List<Lesson> = listOf(
        Lesson("cut", "Cut and arrange", "Split, delete, reorder, trim", { three() }, listOf(
            Step("Press play. Pause when you have seen enough.") { m, _ -> m.lesson?.played == true && m.time > SEC / 2 && !m.playing() },
            Step("Tap the first clip in the timeline.") { m, _ -> m.item != null && m.item?.id == m.project.main.firstOrNull()?.id },
            Step("Drag the timeline until the line is inside that clip, then tap Split.") { m, b -> m.project.main.size > b.main.size },
            Step("Select the piece you do not want, then tap Delete. The outline shows which one is selected.") { m, b -> m.project.main.size < b.main.size },
            Step("Hold a clip until it lifts, then drag it past its neighbor.") { m, b -> moved(m.project, b) },
            Step("Select a clip and pull its end to make it shorter.") { m, b -> m.project.main.size == b.main.size && m.project.changed(b) { it.dur } },
            Step("Tap the Undo arrow at the top. Every step can be taken back.") { m, _ -> m.canRedo },
        )),
        Lesson("transition", "Join two shots", "Transitions and entrances", { three() }, listOf(
            Step("Drag the timeline to the end of the first clip. Tap the plus between the two clips.") { m, _ -> m.tool == "transition" },
            Step("Pick a transition.") { m, b -> m.project.changed(b) { it.trans?.id } },
            Step("Close the panel, go back a little and play across the cut.") { m, _ -> m.tool == null && m.playing() && crossing(m.project, m.time) },
            Step("Tap the last clip, open Animate and choose how it comes in.") { m, b -> m.project.changed(b) { it.animIn?.id } },
        )),
        Lesson("text", "Words on screen", "Type, style, place and time a title", { Project(main = listOf(clip("bg.silk", 8))) }, listOf(
            Step("With nothing selected, tap Text.") { m, _ -> m.project.words().isNotEmpty() || m.tool == "text" },
            Step("Type a few words.") { m, _ -> m.project.words().any { it.text!!.text.trim().length >= 3 } },
            Step("Open Text style. Change the font or the color.") { m, b -> m.project.changed(b) { it.text?.copy(text = "") } },
            Step("Close the panel and drag the words on the picture.") { m, b -> m.project.changed(b) { it.props["x"] to it.props["y"] } },
            Step("Open Animate and choose an entrance.") { m, b -> m.project.changed(b) { it.animIn?.id } },
            Step("Pull the end of the text in the timeline to set how long it stays.") { m, b -> m.project.changed(b) { it.dur } },
        )),
        Lesson("keys", "Make it move", "Keyframes on a sticker", { Project(main = listOf(clip("bg.stripes", 8)), layers = listOf(Item(kind = Kind.STICKER, name = "Star", sticker = "star", dur = 8 * SEC, props = mapOf("x" to -.25f, "y" to -.25f)))) }, listOf(
            Step("Tap the star on the picture.") { m, _ -> m.item?.kind == Kind.STICKER },
            Step("Open Keyframes and add one. It remembers this place at this moment.") { m, _ -> m.project.layers.any { it.keys.isNotEmpty() } },
            Step("Close the panel and drag the timeline on by a second or two.") { m, _ -> m.tool == null && m.project.layers.any { i -> i.keys.values.any { k -> m.time - i.start - k.first().t > SEC / 2 } } },
            Step("Drag the star somewhere else. The second keyframe adds itself.") { m, _ -> m.project.layers.any { i -> i.keys.values.any { it.size > 1 } } },
            Step("Go back to the start and press play.") { m, _ -> m.playing() && m.time < SEC / 2 },
        )),
        Lesson("color", "Color and effects", "Filters, sliders and timed effects", { Project(main = listOf(clip("bg.mesh", 8))) }, listOf(
            Step("Tap the clip, open Filters and pick one.") { m, b -> m.project.changed(b) { it.lut } },
            Step("Open Adjust and move any slider.") { m, b -> m.project.changed(b) { i -> i.props.filterKeys { it.substringBefore('.') in setOf("a", "h", "cv", "w") } to i.keys } },
            Step("Tap an empty part of the timeline, then Effects, and add one.") { m, _ -> m.project.layers.any { it.kind == Kind.EFFECT } },
            Step("Pull the effect's end in the timeline. It only works while it is under the line.") { m, b -> m.project.changed(b) { it.dur } },
        )),
        Lesson("sound", "Music and volume", "Add a track, balance it, find the beat", { three() }, listOf(
            Step("With nothing selected, tap Audio and add a track.") { m, _ -> m.project.audio.isNotEmpty() },
            Step("With the new track selected, open Volume and turn it down.") { m, b -> m.project.changed(b) { it.props["vol"] to it.keys["vol"] } },
            Step("Set a fade out in the same panel.") { m, _ -> m.project.audio.any { it.p("fo") > 0 } },
            Step("Open All tools, then Beats, and tap Find beats. Trims and moves now snap to the beat.") { m, _ -> m.project.markers.any { it.name == "beat" } },
        )),
        Lesson("layers", "Layers, blending, masks", "Stack pictures and cut shapes", { Project(main = listOf(clip("bg.plasma", 8)), layers = listOf(Item(kind = Kind.COLOR, name = "Panel", fill = "#FFC23D", dur = 8 * SEC, props = mapOf("scale" to .6f)))) }, listOf(
            Step("Tap the yellow panel. Pinch it to change its size.") { m, b -> m.project.changed(b) { it.props["scale"] to it.props["rot"] } },
            Step("Open Mask and choose a shape.") { m, _ -> m.project.layers.any { it.mask.shape != "none" } },
            Step("Open Blend & opacity and try another blend mode.") { m, b -> m.project.changed(b) { it.blend } },
            Step("Tap an empty part of the timeline, then Stickers, and add one on top.") { m, b -> m.project.layers.size > b.layers.size },
        )),
    )
    fun finished(app: App): Set<String> = app.prefs.raw().getStringSet("lessons", emptySet())!!
    fun finish(app: App, id: String) = app.prefs.raw().edit().putStringSet("lessons", finished(app) + id).apply()

    private fun name(l: Lesson) = "Lesson: ${l.title}"
    /** Whether the person made a practice project their own: it has another name, or files and drawings no lesson asks for. */
    fun kept(p: Project, l: Lesson): Boolean = p.name != name(l) || p.paths().any { !it.startsWith("asset:") } || p.all.any { it.kind == Kind.DRAW }
    /** Writes a fresh practice project. Each lesson keeps to one, so trying it again leaves no pile of copies. One that became somebody's own project stays, and the lesson moves to the next free place. */
    fun prepare(app: App, l: Lesson): Project { val now = System.currentTimeMillis(); val id = generateSequence(1) { it + 1 }.map { n -> "lesson_${l.id}" + if (n == 1) "" else "_$n" }.first { i -> app.store.load(i)?.let { kept(it, l) } != true }; val p = l.build().copy(id = id, name = name(l), created = now, modified = now); app.store.delete(p.id); app.store.save(p); return p }
}

/** What to do next, above the picture. */
@Composable fun LessonBar(m: EditorModel, onNext: (Lesson) -> Unit) {
    val run = m.lesson ?: return; val pos by m.player.position.collectAsStateWithLifecycle(); val playing by m.player.playing.collectAsStateWithLifecycle(); var ok by remember(run) { mutableStateOf(false) }
    LaunchedEffect(run, run.step, m.project, m.selection, m.tool, playing, pos / 250_000) { if (playing) run.played = true; if (m.nest.isEmpty() /* a group is another project, so there is nothing to compare */) { val d = run.lesson.steps.getOrNull(run.step)?.done; if (run.check(m.project, m.canRedo) { b -> d?.invoke(m, b) == true }) ok = true } }
    LaunchedEffect(ok) { if (ok) { delay(650); run.next(m.project); ok = false } }
    LaunchedEffect(run.over) { if (run.over) Lessons.finish(m.ctx, run.lesson.id) }
    val part by animateFloatAsState((run.step + if (ok) 1f else 0f) / run.lesson.steps.size, label = "lesson")
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(16.dp)).background(pal.raised)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (ok || run.over) Icons.Rounded.CheckCircle else Icons.Rounded.School, null, tint = pal.accent)
            AnimatedContent(run.step, Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, label = "step") { s -> Text(run.lesson.steps.getOrNull(s)?.say ?: "Lesson done. Keep playing here, or try the next one.", Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState()) /* very large type must leave room for the picture */, style = MaterialTheme.typography.bodyMedium, color = pal.text) }
            if (run.over) Lessons.all.getOrNull(Lessons.all.indexOfFirst { it.id == run.lesson.id } + 1)?.let { n -> TextButton({ onNext(n) }) { Text("Next") } } else IconBtn(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Skip this step") { if (!ok) run.next(m.project) }
            IconBtn(Icons.Rounded.Close, "Close the lesson") { m.lesson = null }
        }
        LinearProgressIndicator({ part }, Modifier.fillMaxWidth().height(3.dp), trackColor = pal.line, drawStopIndicator = {}, gapSize = 0.dp)
    }
}

/** The list of lessons, for the How to page. */
@Composable fun LessonList(app: App, onOpen: (Lesson) -> Unit) { val done = remember { Lessons.finished(app) }
    Lessons.all.forEach { l -> Row(Modifier.fillMaxWidth().clickable { onOpen(l) }.heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(if (l.id in done) Icons.Rounded.CheckCircle else Icons.Rounded.School, if (l.id in done) "Finished" else null, tint = if (l.id in done) pal.accent else pal.muted); Column(Modifier.weight(1f)) { Text(l.title, style = MaterialTheme.typography.titleSmall, color = pal.text); Text("${l.about}. ${l.steps.size} steps", style = MaterialTheme.typography.bodySmall, color = pal.muted) } } } }
