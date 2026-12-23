package com.riyadm.vidkiln

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.vidkiln.data.Templates
import com.riyadm.vidkiln.engine.Stickers
import com.riyadm.vidkiln.engine.media.Probe
import com.riyadm.vidkiln.model.*
import com.riyadm.vidkiln.ui.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Drives the real editor screen with injected touches. */
@RunWith(AndroidJUnit4::class)
class UiTest {
    private val ins = InstrumentationRegistry.getInstrumentation(); private val app get() = ins.targetContext.applicationContext as App
    private lateinit var act: MainActivity; private lateinit var m: EditorModel; private lateinit var p: Project; private var W = 0; private var H = 0; private var d = 1f
    private fun media(n: String): Src { val f = File(File(app.cacheDir, "t").apply { mkdirs() }, n); if (!f.exists()) ins.context.assets.open(n).use { i -> f.outputStream().use { i.copyTo(it) } }; return Probe.src(app, f.path)!! }
    private fun <T> ui(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun until(what: String, ms: Long = 5000, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + ms; while (!ui(f)) { if (SystemClock.uptimeMillis() > end) fail(what); SystemClock.sleep(50) } }
    private fun rest(ms: Long = 250) = SystemClock.sleep(ms)

    @Before fun up() {
        ins.setInTouchMode(true)  // keys sent by an earlier test switch to keyboard mode, which scrolls pages to the focused item
        val v = media("a.mp4"); val pic = media("pic.png"); val now = System.currentTimeMillis()
        val inner = Project(w = 640, h = 360, main = listOf(Item(kind = Kind.COLOR, fill = "bg.mesh", dur = 3 * SEC))).laidOut()
        var q = Project(name = "UI test", created = now, modified = now, w = 1920, h = 1080, main = listOf(Item(id = "v", kind = Kind.VIDEO, src = v, dur = v.dur, trans = Trans("fade", 500_000)), Item(id = "i", kind = Kind.IMAGE, src = pic, dur = 3 * SEC), Item(id = "c", kind = Kind.COLOR, fill = "bg.silk", dur = 3 * SEC))).laidOut()
        listOf(Item(id = "t", kind = Kind.TEXT, text = TextStyle("Hello there"), dur = 3 * SEC), Item(id = "s", kind = Kind.STICKER, sticker = Stickers.all.first().id, dur = 3 * SEC), Item(id = "d", kind = Kind.DRAW, dur = 3 * SEC, strokes = listOf(Stroke("pen", listOf(.1f, .1f, .5f, .5f), -1, .02f))), Item(id = "e", kind = Kind.EFFECT, dur = 3 * SEC, fx = listOf(Fx("gblur"))), Item(id = "g", kind = Kind.GROUP, group = inner, dur = 3 * SEC), Item(id = "n", kind = Kind.NULL, dur = 3 * SEC), Item(id = "pip", kind = Kind.VIDEO, src = v, dur = 2 * SEC, props = mapOf("scale" to .4f))).forEach { q = Edit.addLayer(q, it) }
        q = Edit.addAudio(q, Item(id = "a", kind = Kind.AUDIO, src = Probe.src(app, "asset:music/Rise.ogg")!!.copy(audio = true), dur = 6 * SEC)); p = q; assertTrue(app.store.save(q))
        act = ins.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("open", q.id)) as MainActivity; m = ui { ViewModelProvider(act)[EditorModel::class.java] }
        val end = SystemClock.uptimeMillis() + 15000; while (!ui { m.ready } && SystemClock.uptimeMillis() < end) rest(100); assertTrue("editor opened", ui { m.ready }); assertEquals(p.id, ui { m.project.id }); rest(1500); val b = act.window.decorView; W = b.width; H = b.height; d = act.resources.displayMetrics.density
    }
    @After fun down() { ui { act.finish() }; rest(300); app.store.delete(p.id) }

    /** Moves any number of fingers along straight lines. */
    private fun fingers(ms: Long, vararg f: FloatArray) {
        val t0 = SystemClock.uptimeMillis(); val n = f.size; val pp = Array(n) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(a: Int, k: Float, c: Int) { val pc = Array(c) { i -> MotionEvent.PointerCoords().apply { x = f[i][0] + (f[i][2] - f[i][0]) * k; y = f[i][1] + (f[i][3] - f[i][1]) * k; pressure = 1f; size = 1f } }; val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), a, c, pp, pc, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0); ins.uiAutomation.injectInputEvent(e, true); e.recycle() }
        send(MotionEvent.ACTION_DOWN, 0f, 1); for (i in 1 until n) send(MotionEvent.ACTION_POINTER_DOWN or (i shl 8), 0f, i + 1); val steps = 14; for (s in 1..steps) { rest(ms / steps); send(MotionEvent.ACTION_MOVE, s / steps.toFloat(), n) }; for (i in n - 1 downTo 1) send(MotionEvent.ACTION_POINTER_UP or (i shl 8), 1f, i + 1); send(MotionEvent.ACTION_UP, 1f, 1); rest(350)
    }
    private val lineY get() = H * .80f // An empty part of the timeline.

    @Test fun everyPanelOpensForEveryKindOfItem() {
        val skip = setOf("reframe", "extract", "vocals", "reverse", "freeze", "group"); var n = 0
        for (id in listOf("v", "i", "c", "t", "s", "d", "e", "g", "n", "pip", "a")) { val it = p.find(id)!!; val main = p.isMain(id); ui { m.selection = setOf(id); m.player.seek(it.start + SEC) }; rest(200)
            for (t in itemTools) if (t.show(it, main) && t.act == null && t.id !in skip) { ui { m.tool = t.id }; rest(130); assertEquals("panel ${t.id} on ${it.kind} stays open", t.id, ui { m.tool }); n++ }; ui { m.tool = null }; rest(120) }
        for (t in addTools) if (t.act == null) { ui { m.selection = emptySet(); m.tool = t.id }; rest(200); assertEquals(t.id, ui { m.tool }); n++ }
        ui { m.transAt = "v"; m.tool = "transition" }; rest(400); ui { m.tool = "all" }; rest(200); ui { m.tool = null; m.multi = true; m.selection = setOf("t", "s") }; rest(300); assertTrue("$n panels", n > 170)
    }
    @Test fun toolbarActionsEditTheProject() {
        ui { m.selection = setOf("v"); m.player.seek(SEC) }; rest(); ui { m.split() }; assertEquals(4, ui { m.project.main.size }); ui { m.undo() }; assertEquals(3, ui { m.project.main.size }); ui { m.redo() }; assertEquals(4, ui { m.project.main.size }); ui { m.undo() }
        for (id in listOf("dup", "tolayer", "duplayer", "tomain", "pin", "lock", "hide", "copystyle", "pastestyle")) { val t = itemTools.first { it.id == id }; val on = if (t.show(p.find("v")!!, true)) "v" else "pip"; ui { m.selection = setOf(on) }; ui { t.act!!(m) }; rest(80); while (ui { m.canUndo }) ui { m.undo() } }
        ui { m.selection = setOf("t", "s"); m.multi = true; m.group() }; val g = ui { m.item }; assertEquals(Kind.GROUP, g?.kind); ui { m.openGroup(g!!.id) }; rest(500); assertTrue(ui { m.project.layers.any { it.id == "t" } }); ui { m.closeGroup() }; rest(300); assertEquals(3, ui { m.project.main.size })
        ui { m.addText() }; rest(400); assertEquals("text", ui { m.tool }); until("text field is ready") { m.item != null }; val tid = ui { m.item!!.id }; ui { m.tool = null }; until("empty text is dropped") { m.project.find(tid) == null }
    }
    @Test fun scrollPinchAndDragOnTheTimeline() {
        ui { m.selection = emptySet(); m.player.seek(0) }; rest(); val dx = 300f; fingers(700, floatArrayOf(W * .8f, lineY, W * .8f - dx, lineY)); rest(500); val a = ui { m.time }; val want = dx / (70 * d) * SEC; assertTrue("scroll moved $a, wanted about $want", a > want * .8 && a < want * 1.7)
        ui { m.player.seek(0) }; fingers(500, floatArrayOf(W * .45f, lineY, W * .25f, lineY), floatArrayOf(W * .55f, lineY, W * .75f, lineY)); ui { m.player.seek(0) }; rest(); fingers(900, floatArrayOf(W * .8f, lineY, W * .8f - dx, lineY)); rest(600); val b = ui { m.time }; assertTrue("zoomed in, so the same drag covers less time: $a then $b", b < a * .55)
    }
    @Test fun pinchScalesAndTurnsALayer() {
        ui { m.selection = setOf("t"); m.player.seek(p.find("t")!!.start + SEC) }; rest(600); val s0 = ui { m.value(m.item!!, "scale") }; val cy = H * .34f; val r = 120f; val a = Math.toRadians(30.0)
        fingers(600, floatArrayOf(W / 2 - r, cy, W / 2 - (2 * r * cos(a)).toFloat(), cy - (2 * r * sin(a)).toFloat()), floatArrayOf(W / 2 + r, cy, W / 2 + (2 * r * cos(a)).toFloat(), cy + (2 * r * sin(a)).toFloat()))
        val s = ui { m.value(m.item!!, "scale") }; val rot = ui { m.value(m.item!!, "rot") }; assertTrue("scale $s0 to $s", s > s0 * 1.6f && s < s0 * 2.4f); assertTrue("turn $rot", abs(rot) in 20f..40f)
    }
    @Test fun playsWithSoundAndStopsAtTheEnd() {
        ui { m.selection = emptySet(); m.player.seek(0); m.player.play() }; rest(2500); val t = ui { m.time }; assertTrue("played $t", t in 900_000..3_400_000); assertTrue(ui { m.player.playing.value }); ui { m.player.seek(m.project.dur - 300_000); m.player.play() }; rest(2500); assertFalse("stops at the end", ui { m.player.playing.value })
    }
    @Test fun survivesRotationAndRecreation() {
        ui { m.selection = setOf("v"); m.tool = "adjust"; m.set("a.exp", .5f, "Adjust") }; rest(300); ui { act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }; rest(2500); assertEquals(.5f, ui { m.project.find("v")!!.p("a.exp") }, 0f); assertEquals("adjust", ui { m.tool }); ui { m.flush() }
        assertEquals("saved to disk", .5f, app.store.load(p.id)!!.find("v")!!.p("a.exp"), 0f)
    }
    // ---- direct manipulation ----
    private fun box(desc: String): android.graphics.Rect { val end = SystemClock.uptimeMillis() + 6000; while (SystemClock.uptimeMillis() < end) { fun find(n: android.view.accessibility.AccessibilityNodeInfo?): android.graphics.Rect? { if (n == null) return null; if (n.contentDescription?.startsWith(desc) == true || n.text?.toString() == desc) return android.graphics.Rect().also { n.getBoundsInScreen(it) }; for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }; return null }
        find(ins.uiAutomation.rootInActiveWindow)?.let { return it }; SystemClock.sleep(150) }; error("$desc is not on screen, only ${seen()}") }
    private fun seen(): List<String> { val o = ArrayList<String>(); fun go(n: android.view.accessibility.AccessibilityNodeInfo?) { if (n == null) return; (n.contentDescription ?: n.text)?.let { o += it.toString().take(24) }; for (i in 0 until n.childCount) go(n.getChild(i)) }; go(ins.uiAutomation.rootInActiveWindow); return o }
    private fun near(what: String, want: Float, got: Float, tol: Float) = assertTrue("$what: wanted $want, got $got", abs(want - got) <= tol)
    /** One video, one text layer with keys at 1 s, one sound. */
    private fun small(): Project { val v = media("a.mp4"); val now = System.currentTimeMillis(); val k = listOf(Key(SEC, .1f)); var q = Project(name = "UI test small", created = now, modified = now, w = 1920, h = 1080, main = listOf(Item(id = "v", kind = Kind.VIDEO, src = v, dur = v.dur))).laidOut()
        q = Edit.addLayer(q, Item(id = "t", kind = Kind.TEXT, text = TextStyle("Keys"), dur = 4 * SEC, keys = mapOf("x" to k, "y" to k))); q = Edit.addAudio(q, Item(id = "a", kind = Kind.AUDIO, src = Probe.src(app, "asset:music/Rise.ogg")!!.copy(audio = true), dur = 4 * SEC)); assertTrue(app.store.save(q)); ui { m.open(q.id); m.player.seek(0) }; rest(900); return q }

    @Test fun cropToolPansZoomsAndCrops() { val q = small(); try {
        ui { m.selection = setOf("v"); m.tool = "crop" }; rest(900); val r = box("Video preview"); val w = r.width().toFloat(); val cx = r.exactCenterX(); val cy = r.exactCenterY()
        fingers(600, floatArrayOf(cx, cy, cx + 100, cy)); near("pan", -100 / w, ui { m.value(m.item!!, "zx") }, .03f); near("no sideways drift", 0f, ui { m.value(m.item!!, "zy") }, .01f); ui { m.undo() }; near("one undo", 0f, ui { m.value(m.item!!, "zx") }, 0f)
        fingers(600, floatArrayOf(cx - 60, cy, cx - 120, cy), floatArrayOf(cx + 60, cy, cx + 120, cy)); val z = ui { m.value(m.item!!, "zoom") }; assertTrue("zoom $z", z in 1.5f..2.4f); ui { m.undo() }; near("zoom undone", 1f, ui { m.value(m.item!!, "zoom") }, 0f)
        val x0 = r.left + 16 * d; fingers(700, floatArrayOf(x0, cy, x0 + w / 4, cy)); near("left crop", .25f, ui { m.value(m.item!!, "cl") }, .05f); near("right crop", 0f, ui { m.value(m.item!!, "cr") }, .001f)
    } finally { app.store.delete(q.id) } }

    @Test fun splitScreenEdgeMovesBothSides() { ui { m.selection = emptySet(); m.edit("Halves") { z -> z.copy(layers = listOf("i" to -.25f, "v" to .25f).mapIndexed { n, (id, x) -> z.find(id)!!.copy(id = "h$n", start = 0, dur = 3 * SEC, trans = null, lane = n, fit = "fit", props = mapOf("x" to x, "cl" to .25f, "cr" to .25f)) }) }; m.player.seek(SEC); m.selection = setOf("h0"); m.tool = "splitscreen" }; rest(1000); val r = box("Video preview"); val w = r.width()
        val gap0 = ui { m.project.find("h0")!!.let { it.p("x") + (1 - it.p("cl") - it.p("cr")) / 2 } }; fingers(800, floatArrayOf(r.exactCenterX(), r.exactCenterY(), r.exactCenterX() + w * .2f, r.exactCenterY()))
        val a = ui { m.project.find("h0")!! }; val b = ui { m.project.find("h1")!! }; assertTrue("edge moved from $gap0: ${a.props} ${b.props}", a.p("x") > -.24f && b.p("x") > .26f); near("left layer", -.15f, a.p("x"), .04f); near("right layer", .35f, b.p("x"), .04f) }

    @Test fun pinchScalesSeveralLayersTogether() { ui { m.edit("Two") { z -> z.copy(layers = listOf(-.2f, .2f).mapIndexed { n, x -> z.find("i")!!.copy(id = "h$n", start = 0, dur = 3 * SEC, trans = null, lane = n, props = mapOf("x" to x, "scale" to .3f)) }) }; m.player.seek(SEC); m.multi = true; m.selection = setOf("h0", "h1") }; rest(900); val r = box("Video preview"); val cx = r.exactCenterX(); val cy = r.exactCenterY()
        fingers(700, floatArrayOf(cx - 100, cy, cx - 200, cy), floatArrayOf(cx + 100, cy, cx + 200, cy)); val a = ui { m.project.find("h0")!! }; val b = ui { m.project.find("h1")!! }; near("size", .6f, a.p("scale"), .1f); near("same size", a.p("scale"), b.p("scale"), .001f); near("spread", a.p("scale") / .3f * .2f, b.p("x"), .02f); near("mirror", -b.p("x"), a.p("x"), .02f) }

    @Test fun keyframesAndVolumeMoveOnTheTimeline() { val q = small(); try {
        ui { m.selection = setOf("t"); m.player.seek(0) }; rest(700); val r = box("Timeline,"); val pps = 70 * d; val row = r.top + (26 + 56 + 10) * d; fun x(t: Float) = r.exactCenterX() + t * pps
        fingers(500, floatArrayOf(x(1f), row + 27 * d, x(2f), row + 27 * d)); val k = ui { m.project.find("t")!!.keys }; near("x key", 2f, k["x"]!!.single().t / 1e6f, .25f); assertEquals("y key goes along", k["x"]!!.single().t, k["y"]!!.single().t); assertEquals("clip stays", 0L, ui { m.project.find("t")!!.start })
        ui { m.selection = setOf("a") }; rest(500); val ay = row + 39 * d + 17 * d; fingers(500, floatArrayOf(x(1.5f), ay, x(1.5f), ay - 28 * d)); val v = ui { m.project.find("a")!! }; assertTrue("volume ${v.p("vol")}", v.p("vol") in 1.2f..1.8f); assertTrue("no keys yet", v.keys["vol"].isNullOrEmpty())
    } finally { app.store.delete(q.id) } }

    @Test fun projectsRenamedOrDeletedAfterLeavingStayThatWay() {
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { m.leave() } }; app.store.save(app.store.load(p.id)!!.copy(name = "New name")); ui { m.flush() }; assertEquals("New name", app.store.load(p.id)!!.name)
        ui { m.open(p.id) }; assertEquals("New name", ui { m.project.name }); app.store.delete(p.id); ui { m.flush() }; assertFalse(app.store.has(p.id))
    }
    @Test fun everyTemplateOpens() { for (t in Templates.all) { val q = t.build(t); app.store.save(q); ui { m.open(q.id) }; rest(350); assertEquals(q.id, ui { m.project.id }); ui { m.player.seek(q.dur / 2) }; rest(200); app.store.delete(q.id) } }

    // ---- turning the phone ----
    private val isWide get() = act.window.decorView.let { it.width > it.height }
    private fun turned(wide: Boolean) { until("the screen turned", 8000) { isWide == wide }; rest(900) }
    private fun hold(t: com.riyadm.vidkiln.ui.Turn) { ui { m.turn = t }; turned(t == com.riyadm.vidkiln.ui.Turn.WIDE) }
    private fun click(desc: String) { val r = box(desc); fingers(60, floatArrayOf(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY())) }
    /** What has to be on screen, whole and apart from each other, however the phone is held. It may take a moment to settle. */
    private fun tidy(where: String, vararg parts: String) { val end = SystemClock.uptimeMillis() + 4000; while (true) { val w = untidy(*parts) ?: return; if (SystemClock.uptimeMillis() > end) fail("$where: $w"); rest(200) } }
    private fun untidy(vararg parts: String): String? { val w = act.window.decorView.width; val h = act.window.decorView.height; val l = parts.map { it to box(it) }
        for ((n, r) in l) if (r.left < 0 || r.top < 0 || r.right > w || r.bottom > h || r.width() <= 20 || r.height() <= 20) return "$n is not whole on the screen: $r of $w x $h"
        for (i in l.indices) for (j in 0 until i) if (android.graphics.Rect.intersects(l[i].second, l[j].second)) return "${l[i].first} ${l[i].second} lies on ${l[j].first} ${l[j].second}"; return null }
    private val always = arrayOf("Back", "Undo", "Redo", "Play", "Select several", "More")

    @Test fun theRotateButtonTurnsTheEditorBothWays() { if (isWide) hold(com.riyadm.vidkiln.ui.Turn.TALL); ui { m.player.seek(2 * SEC); m.selection = setOf("v") }; rest(500); tidy("upright", *always, "Turn to landscape", "Video preview", "Timeline,"); click("Turn to landscape"); turned(true); tidy("on its side", *always, "Turn to portrait", "Video preview", "Timeline,", "Delete", "Export", "All tools"); assertEquals(setOf("v"), ui { m.selection }); assertEquals(2 * SEC, ui { m.time })
        val pic = box("Video preview"); assertTrue("the picture has room: $pic", pic.height() > act.window.decorView.height * .4f)
        ui { m.edit("Canvas") { z -> z.copy(w = 1080, h = 1920) } }; rest(900); val tall = box("Video preview"); val h = act.window.decorView.height; assertTrue("an upright video gets the whole height: $tall of $h", tall.height() > h * .9f); tidy("upright video", *always, "Turn to portrait", "Video preview", "Timeline,", "Export", "All tools"); ui { m.tool = "filter" }; rest(700); assertTrue("also beside a panel", box("Video preview").height() > h * .9f); tidy("upright video with a panel", *always, "Done", "Video preview", "Timeline,"); ui { m.tool = null; m.undo() }; rest(500); click("Turn to portrait"); turned(false); tidy("upright again", *always, "Turn to landscape", "Video preview", "Timeline,"); assertEquals(setOf("v"), ui { m.selection }); assertEquals(2 * SEC, ui { m.time }) }
    /** The hold used to end by itself now and then in the middle of a turn, and the screen fell back. */
    @Test fun quickTurnsAllArrive() { for (n in 1..14) { val w = n % 2 == 1; ui { m.turn = if (w) com.riyadm.vidkiln.ui.Turn.WIDE else com.riyadm.vidkiln.ui.Turn.TALL }; until("turn $n", 8000) { isWide == w || m.turn == com.riyadm.vidkiln.ui.Turn.FREE }; assertNotEquals("the hold ended by itself at turn $n", com.riyadm.vidkiln.ui.Turn.FREE, ui { m.turn }); rest(listOf(1L, 60, 250, 900)[n % 4]); if (n % 4 >= 2) assertTrue("layout after turn $n", shown(if (w) "Turn to portrait" else "Turn to landscape", 3000)) } }
    @Test fun anOpenPanelStaysAsItIsWhenThePhoneTurns() { ui { m.selection = emptySet(); m.tool = "effects" }; rest(900); tap("Mosaic"); assertTrue(shown("Hexagon mosaic"))
        for (t in listOf(com.riyadm.vidkiln.ui.Turn.WIDE, com.riyadm.vidkiln.ui.Turn.TALL, com.riyadm.vidkiln.ui.Turn.WIDE)) { hold(t); assertEquals("effects", ui { m.tool }); assertTrue("still on the picked page, $t", shown("Hexagon mosaic", 2500)); tidy("$t with a panel", "Back", "Play", "Done", "Video preview") } }
    @Test fun typedTextAndPlayingSurviveTurning() { ui { m.addText() }; until("text field is ready") { m.item != null }; val id = ui { m.item!!.id }; ui { m.update("Edit text") { it.copy(text = it.text!!.copy(text = "Half a sent")) } }; hold(com.riyadm.vidkiln.ui.Turn.WIDE); assertEquals("text", ui { m.tool }); assertEquals("Half a sent", ui { m.project.find(id)!!.text!!.text }); hold(com.riyadm.vidkiln.ui.Turn.TALL); assertEquals("Half a sent", ui { m.project.find(id)!!.text!!.text }); ui { m.tool = null; m.selection = emptySet(); m.player.seek(0); m.player.play() }; rest(600)
        hold(com.riyadm.vidkiln.ui.Turn.WIDE); assertTrue("plays on", ui { m.player.playing.value }); assertTrue("moves on", ui { m.time } > SEC / 2); ui { m.player.pause() } }
    /** A late redraw used to put the cursor back by a letter, so quick typing swapped letters now and then. */
    @Test fun fastTypingKeepsTheOrderOfTheLetters() { ui { m.addText() }; until("text field is ready") { m.item != null }; rest(700); ui { com.riyadm.vidkiln.ui.Typing.wake++ }; rest(1200); val id = ui { m.item!!.id }; val w = "thequickbrownfoxjumps"
        for (n in 1..12) { ins.sendStringSync(w); rest(250); assertEquals("round $n", w, ui { m.project.find(id)!!.text!!.text }); ui { com.riyadm.vidkiln.ui.Typing.put(m, androidx.compose.ui.text.input.TextFieldValue("")) }; rest(120) } }
    /** The layout makes room for the keyboard. It must not move the field while doing so, or the keyboard closes again at once. */
    @Test fun typingOnItsSideKeepsTheKeyboard() { hold(com.riyadm.vidkiln.ui.Turn.WIDE); val keys = { ui { androidx.core.view.ViewCompat.getRootWindowInsets(act.window.decorView)!!.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) } }; for (tall in listOf(false, true)) { if (tall) ui { m.edit("Canvas") { z -> z.copy(w = 1080, h = 1920) } }; ui { m.addText() }; until("text field is ready") { m.item != null }; rest(500); ui { com.riyadm.vidkiln.ui.Typing.wake++ }; rest(2500)
        val shown = keys(); ins.sendStringSync("stay"); rest(500); assertEquals("stay", ui { m.item?.text?.text }); if (shown) assertTrue("keyboard still there", keys()); ui { m.tool = null; m.selection = emptySet() }; rest(1200); tidy("typed, upright video $tall", *always, "Export", "Video preview", "Timeline,") } }
    @Test fun everyPanelOpensOnItsSide() { hold(com.riyadm.vidkiln.ui.Turn.WIDE); var n = 0; val skip = setOf("reframe", "extract", "vocals", "reverse", "freeze", "group")
        for (id in listOf("v", "t", "s", "d", "e", "a")) { val it = p.find(id)!!; ui { m.selection = setOf(id); m.player.seek(it.start + SEC) }; rest(150); for (t in itemTools) if (t.show(it, p.isMain(id)) && t.act == null && t.id !in skip) { ui { m.tool = t.id }; rest(120); assertEquals("panel ${t.id} on ${it.kind}", t.id, ui { m.tool }); n++ }; ui { m.tool = null }; rest(120) }
        for (t in addTools) if (t.act == null) { ui { m.selection = emptySet(); m.tool = t.id }; rest(150); assertEquals(t.id, ui { m.tool }); n++ }; ui { m.tool = null }; rest(300); tidy("after $n panels", *always, "Video preview", "Timeline,") }

    // ---- ways in and out ----
    private fun find(t: String): android.view.accessibility.AccessibilityNodeInfo? { fun go(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? { if (n == null) return null; if (n.text?.contains(t) == true || n.contentDescription?.contains(t) == true) return n; for (i in 0 until n.childCount) go(n.getChild(i))?.let { return it }; return null }; return go(ins.uiAutomation.rootInActiveWindow) }
    private fun shown(t: String, ms: Long = 6000): Boolean { val end = SystemClock.uptimeMillis() + ms; do { if (find(t) != null) return true; rest(120) } while (SystemClock.uptimeMillis() < end); return false }
    private fun back() { ui { act.onBackPressedDispatcher.onBackPressed() }; rest(900) }
    /** One press only: a second one at home would close the app. */
    private fun goHome() { if (!shown("Settings", 300)) back(); assertTrue("home, not ${seen()}", shown("Settings", 15000)) }
    private fun exports() { ui { act.startActivity(Intent(act, MainActivity::class.java).putExtra("exports", true)) }; rest(1200) }

    /** Both ways in read files in the background first. Clearing the request too early used to cancel that reading, and nothing opened. */
    @Test fun filesFromOtherAppsOpen() {
        fun uri(f: File) = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        val pic = File(media("pic.png").uri); val f = File(pic.parentFile, "other.kiln"); f.outputStream().use { app.store.export(p, it) {} }
        ui { act.startActivity(Intent(Intent.ACTION_VIEW).setClass(act, MainActivity::class.java).setDataAndType(uri(f), "application/x-vidkiln").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }; until("the project file opened", 20000) { m.project.id != p.id && m.project.name == p.name }; val a = ui { m.project.id }
        ui { act.startActivity(Intent(Intent.ACTION_SEND).setClass(act, MainActivity::class.java).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri(pic)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }; until("the shared picture is in a project of its own", 20000) { m.project.id != a && m.project.main.size == 1 }; val b = ui { m.project.id }; rest(900); f.delete(); app.store.delete(a); app.store.delete(b)
    }
    @Test fun aClosedProjectIsNotReachedFromTheExports() { goHome(); exports(); assertFalse("on the exports page: ${find("Settings")?.let { n -> "${n.packageName} ${n.text} ${n.contentDescription}" }}", shown("Settings", 300)); back(); assertTrue("back leads home, not into a project that no longer saves", shown("Settings")) }
    /** With more than six projects home has a search field. On Android 8 it used to take the focus, so the keyboard came up and the page scrolled away. */
    @Test fun goingHomeLeavesTheKeyboardClosed() { val more = List(7) { n -> p.copy(id = uid(), name = "Filler $n") }; try { more.forEach { assertTrue(app.store.save(it)) }; ui { m.addText() }; until("text field is ready") { m.item != null }; ui { com.riyadm.vidkiln.ui.Typing.wake++ }; rest(900); ins.sendStringSync("hi"); ui { m.done(); m.tool = null; m.selection = emptySet() }; rest(700); goHome(); rest(1500); assertTrue("the top of the page, not ${seen()}", shown("New project", 500))
        assertFalse("keyboard", ui { androidx.core.view.ViewCompat.getRootWindowInsets(act.window.decorView)!!.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) }) } finally { more.forEach { app.store.delete(it.id) } } }
    /** A second press while the project was still being saved used to leave twice, and the late one pulled people back home from the page they had opened. */
    @Test fun backPressedTwiceLeavesOnce() { ui { repeat(6) { act.onBackPressedDispatcher.onBackPressed() } }; assertTrue("home", shown("Settings")); assertFalse("the app stays open", ui { act.isFinishing }); exports(); repeat(8) { assertFalse("pulled back home", shown("Settings", 100)); rest(150) } }
    /** Scrolls the page down until [t] shows. What is off screen is not in the tree. */
    private fun reach(t: String) { fun long(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? { if (n == null || n.isScrollable) return n; for (i in 0 until n.childCount) long(n.getChild(i))?.let { return it }; return null }
        repeat(20) { if (shown(t, if (it == 0) 1500 else 250)) return; long(ins.uiAutomation.rootInActiveWindow)?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); rest(350) }; fail("$t is not on the page, only ${seen()}") }
    private fun tap(t: String) { reach(t); var n = find(t); while (n != null && !n.isClickable) n = n.parent; assertNotNull("$t can be tapped", n); n!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK); rest(700) }
    @Test fun theAboutPageShowsTheVersionAndTheLicenses() { goHome(); tap("Settings"); tap("About and updates")
        for (t in listOf("Version ${BuildConfig.VERSION_NAME}", "Check for updates", "Check automatically", "VidKiln on GitHub")) reach(t); assertTrue("on unless switched off", app.prefs.updates); try { tap("Check automatically"); assertFalse(app.prefs.updates) } finally { app.prefs.updates = true }
        tap("Full license texts"); assertTrue(shown("third-party notices")); back(); assertTrue("back on the about page", shown("About VidKiln")); back(); assertTrue("back in the settings", shown("Appearance")) }
    @Test fun theExportsLeadBackIntoAnOpenGroup() { ui { m.openGroup("g") }; rest(700); exports(); assertFalse(shown("Inside group", 300)); back(); assertTrue("still inside the group", shown("Inside group")); ui { m.closeGroup() } }
    @Test fun importNotesStayUntilTheyAreRead() { val q = p.copy(id = uid(), name = "From elsewhere"); assertTrue(app.store.save(q)); app.store.notes[q.id] = listOf("One sticker was swapped."); try {
        ui { m.open(q.id) }; assertTrue(shown("One sticker was swapped")); ui { act.recreate() }; rest(3000); act = ui { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first() as MainActivity }; assertTrue("a new screen shows them again", shown("One sticker was swapped"))
        var n = find("Got it"); while (n != null && !n.isClickable) n = n.parent; n!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK); rest(500); assertFalse(shown("One sticker was swapped", 300)); assertNull(app.store.notes[q.id])
    } finally { app.store.notes.remove(q.id); app.store.delete(q.id) } }

    // ---- lessons ----
    @Test fun lessonStepsTickOnlyWhenTheyAreDone() { val l = Lessons.all.first { it.id == "cut" }; val q = ui { Lessons.prepare(app, l).also { m.open(it.id); m.lesson = LessonRun(l, m.project) } }
        fun step() = ui { m.lesson!!.step }
        fun gets(n: Int) = until("step $n", 8000) { m.lesson!!.step == n }
        try {
            rest(1200); ui { m.player.seek(2 * SEC) }; rest(1400); assertEquals("scrolling is not playing", 0, step()); ui { m.player.play() }; rest(1200); ui { m.player.pause() }; gets(1)
            ui { m.multi = true; m.selection = m.project.main.map { it.id }.toSet(); m.delete(); m.multi = false }; rest(1400); assertEquals("an empty track has no first clip", 1, step()); ui { m.undo() }; rest(500); ui { m.selection = setOf(m.project.main.first().id) }; gets(2)
            ui { m.player.seek(SEC); m.split() }; gets(3); ui { m.undo() }; rest(1400); assertEquals("taking the split back is not deleting", 3, step()); ui { m.redo() }; rest(1400); assertEquals(3, step()); ui { m.selection = setOf(m.project.main.first().id); m.delete() }; gets(4)
            ui { m.edit("Reorder") { z -> Edit.reorder(z, z.main.first().id, 2) } }; gets(5); ui { m.edit("Trim end") { z -> Edit.dragRight(z, z.main.first().id, -SEC) } }; gets(6); ui { m.undo() }; until("the lesson is over", 8000) { m.lesson!!.over }; until("and marked") { "cut" in Lessons.finished(app) }
        } finally { app.store.delete(q.id) } }
    @Test fun aPracticeProjectWithANameOfItsOwnStays() { val l = Lessons.all.first(); val a = Lessons.prepare(app, l); assertTrue(app.store.save(a.copy(name = "Birthday"))); val b = Lessons.prepare(app, l); try { assertNotEquals(a.id, b.id); assertEquals("Birthday", app.store.load(a.id)!!.name); assertEquals("no pile of copies", b.id, Lessons.prepare(app, l).id) } finally { app.store.delete(a.id); app.store.delete(b.id) } }
    @Test fun theOnlyCaptionCanBeEmptiedAndTypedAgain() { ui { m.edit("Caption") { z -> z.copy(layers = listOf(Item(id = "cap", kind = Kind.TEXT, caption = true, dur = 2 * SEC, text = TextStyle("one two"), words = listOf(Word(0, SEC, "one"), Word(SEC, 2 * SEC, "two"))))) }; Script.list = true; m.selection = setOf("cap"); m.tool = "transcript" }; try { assertTrue(shown("Find and replace")); ui { m.edit("Edit caption") { z -> z.update("cap") { Captions.retype(it, "") } } }; rest(700); assertTrue("the list stays open", shown("Find and replace", 1000)); assertNotNull(ui { m.project.find("cap") }) } finally { ui { Script.list = false; m.tool = null } } }
    @Test fun theBrowserRemembersWhereThePicksGo() { ui { Browse.pics.over = true; Browse.pics.open(m, "media"); m.tool = "media" }; try { assertTrue(shown("Add overlay")); ui { act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }; rest(2500); assertTrue("still for the overlay after a turn", shown("Add overlay")) } finally { ui { Browse.pics.close(); Browse.pics.over = false; m.tool = null } } }
}
