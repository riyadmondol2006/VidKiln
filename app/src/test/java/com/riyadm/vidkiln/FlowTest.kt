package com.riyadm.vidkiln

import com.riyadm.vidkiln.data.AutoEdit
import com.riyadm.vidkiln.data.Templates
import com.riyadm.vidkiln.engine.Anims
import com.riyadm.vidkiln.engine.Stickers
import com.riyadm.vidkiln.engine.Titles
import com.riyadm.vidkiln.engine.ai.VoiceNet
import com.riyadm.vidkiln.engine.ai.Whisper
import com.riyadm.vidkiln.engine.audio.Dsp
import com.riyadm.vidkiln.engine.gl.Effects
import com.riyadm.vidkiln.engine.gl.Looks
import com.riyadm.vidkiln.engine.gl.Shaders
import com.riyadm.vidkiln.engine.gl.Shapes
import com.riyadm.vidkiln.engine.gl.Transitions
import com.riyadm.vidkiln.export.ExportSpec
import com.riyadm.vidkiln.model.*
import com.riyadm.vidkiln.ui.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FlowTest {
    private fun clip(n: String, dur: Long, w: Int = 1920, h: Int = 1080) = Src("/x/$n.mp4", n, w, h, 0, dur, video = true, audio = true, fps = 30f)

    @Test fun templatesFillInOrderAndKeepWhatIsLeft() { for (t in Templates.all) {
        val p = t.build(t); val slots = p.all.count { it.mustReplace }; assertEquals(t.id, t.slots, slots)
        val some = (1..slots).map { clip("c$it", 20 * SEC) }; val q = AutoEdit.fill(p, some); assertEquals(t.id, 0, q.all.count { it.mustReplace }); assertEquals(some.map { it.uri }, q.all.filter { it.src?.uri?.startsWith("/x/") == true }.sortedBy { it.start }.map { it.src!!.uri }.toList()); assertEquals("${t.id} keeps its length", p.dur, q.dur)
        if (slots > 1) { val r = AutoEdit.fill(p, some.take(1)); assertEquals(slots - 1, r.all.count { it.mustReplace }) }
        assertEquals("extra clips are ignored", q.main.size, AutoEdit.fill(p, some + some).main.size) } }

    @Test fun shapeFollowsTheClips() { assertEquals(1920 to 1080, AutoEdit.shape(listOf(clip("a", SEC), clip("b", SEC)))); assertEquals(1080 to 1920, AutoEdit.shape(listOf(clip("a", SEC, 1080, 1920), clip("b", SEC, 1080, 1920), clip("c", SEC)))); assertEquals(1080 to 1080, AutoEdit.shape(listOf(clip("a", SEC, 1000, 1000)))) }

    @Test fun typedTimes() { assertEquals(1_500_000L, parseTime("1.5")); assertEquals(1_500_000L, parseTime("1,5")); assertEquals(65 * SEC, parseTime("1:05")); assertEquals(3723 * SEC, parseTime("1:02:03")); assertNull(parseTime("")); assertNull(parseTime("a:3")); assertNull(parseTime("-4")); assertNull(parseTime("1:2:3:4")) }
    @Test fun numbersHaveNoPadding() { assertEquals("0.125", num(.125f)); assertEquals("2", num(2f)); assertEquals("0.5", num(.5f)) }

    /** The reference tone from the standard: a 997 Hz sine at -20 dBFS in both channels reads -20 LUFS. */
    @Test fun loudnessMatchesTheReferenceTone() { fun tone(db: Double, secs: Int, l: com.riyadm.vidkiln.engine.audio.Loudness) { val a = Math.pow(10.0, db / 20); val b = FloatArray(9600); var k = 0L; repeat(secs * 10) { for (i in 0 until 4800) { val v = (a * Math.sin(2 * Math.PI * 997 * k++ / 48000)).toFloat(); b[i * 2] = v; b[i * 2 + 1] = v }; l.push(b, 4800) } }
        val a = com.riyadm.vidkiln.engine.audio.Loudness(); tone(-20.0, 5, a); assertEquals(-20f, a.lufs()!!, .1f)
        val b = com.riyadm.vidkiln.engine.audio.Loudness(); tone(-20.0, 5, b); tone(-60.0, 10, b); assertEquals("quiet parts are left out", -20f, b.lufs()!!, .25f)
        val c = com.riyadm.vidkiln.engine.audio.Loudness(); c.push(FloatArray(96000), 48000); assertNull(c.lufs()) }

    // ---- lessons ----
    private val lesson = Lessons.all.first { it.id == "cut" }; private fun shots(n: Int) = Project(name = "Lesson: ${lesson.title}", main = (1..n).map { Item(id = "c$it", kind = Kind.COLOR, fill = "bg.mesh", dur = 4 * SEC) }).laidOut()
    @Test fun undoIsNotAStep() {
        val more = { p: Project -> { b: Project -> p.main.size > b.main.size } }; val less = { p: Project -> { b: Project -> p.main.size < b.main.size } }; val run = LessonRun(lesson, shots(3))
        assertFalse(run.check(shots(3), false, more(shots(3)))); assertFalse("deleted instead of split", run.check(shots(2), false, more(shots(2)))); assertFalse("and taken back", run.check(shots(3), true, more(shots(3)))); assertTrue(run.check(shots(4), false, more(shots(4))))
        run.next(shots(4)); assertFalse("taking the split back is not deleting", run.check(shots(3), true, less(shots(3)))); val longer = shots(3).copy(fps = 60); assertFalse("nor is another edit after that", run.check(longer, false, less(longer))); assertTrue(run.check(shots(2), false, less(shots(2))))
    }
    @Test fun lessonsLookForTheRightThing() {
        val p = shots(3); assertTrue(Lessons.moved(p.copy(main = p.main.reversed()), p)); assertFalse(Lessons.moved(p, p)); assertFalse("another clip is not another order", Lessons.moved(p.copy(main = p.main.drop(1) + p.main[1].copy(id = "new")), p))
        val t = p.copy(main = p.main.mapIndexed { i, c -> if (i == 0) c.copy(trans = Trans("fade", SEC)) else c }).laidOut(); assertTrue(Lessons.crossing(t, 7 * SEC / 2)); assertFalse("the other cut has no transition", Lessons.crossing(t, 7 * SEC - 100_000)); assertFalse(Lessons.crossing(t, 5 * SEC)); assertTrue(Lessons.crossing(p, 4 * SEC - 100_000)); assertFalse(Lessons.crossing(p, 12 * SEC)); assertFalse(Lessons.crossing(Project(), 0))
    }
    @Test fun aPracticeProjectSomebodyMadeTheirOwnIsKept() { val p = shots(3); assertFalse(Lessons.kept(p, lesson)); assertFalse("music from the app is part of a lesson", Lessons.kept(p.copy(audio = listOf(Item(kind = Kind.AUDIO, src = Src("asset:music/Rise.ogg")))), lesson)); assertTrue(Lessons.kept(p.copy(name = "Birthday"), lesson)); assertTrue(Lessons.kept(p.copy(main = p.main + Item(kind = Kind.VIDEO, src = clip("a", SEC))), lesson)); assertTrue(Lessons.kept(p.copy(layers = listOf(Item(kind = Kind.DRAW))), lesson)); assertTrue("also inside a group", Lessons.kept(p.copy(layers = listOf(Item(kind = Kind.GROUP, group = Project(main = listOf(Item(kind = Kind.VIDEO, src = clip("a", SEC))))))), lesson)) }

    // ---- export ----
    @Test fun noOrderOfTapsLeavesASettingTheFormatCannotDo() { val all = listOf("mp4", "webm", "gif", "webp", "png")
        for (f in all) for (top in listOf(360, 720, 1080, 2160)) for (want in ExportSpec.sizes) { val s = Choices.size(want, f, top); assertTrue("$f $want up to $top gives $s", s in Choices.sizes(f, top)); assertTrue(s <= if (Choices.family(f) == "video") top else 1080) }
        for (f in all) for (want in listOf(6, 12, 24, 29, 60, 120, 240)) assertTrue("$f at $want", Choices.rate(want, f) in Choices.rates(f)); assertEquals(60, Choices.rate(120, "mp4")); assertEquals(15, Choices.rates("mp4").min()); assertEquals(30, Choices.rates("gif").max()); assertEquals("a GIF does not change the video", 3, listOf("mp4", "gif", "webp").map(Choices::family).toSet().size); assertEquals(Choices.family("mp4"), Choices.family("webm")) }
    @Test fun exportStartsWithAFormatThatFits() { val pic = shots(1); val see = Settings(transparent = true); val sound = Project(audio = listOf(Item(kind = Kind.AUDIO))); assertEquals("mp4", Choices.first(pic, true)); assertEquals("webm", Choices.first(pic.copy(set = see), true)); assertEquals("webp", Choices.first(pic.copy(set = see), false)); assertEquals("m4a", Choices.first(sound, true)); assertEquals("there is no picture to see through", "m4a", Choices.first(sound.copy(set = see), true)) }

    /** The table of what is bundled in docs/FEATURES.md. */
    @Test fun featureListCountsWhatIsThere() {
        val f = File("../docs/FEATURES.md"); if (!f.exists()) return; val doc = f.readText(); fun says(s: String) = assertTrue("docs/FEATURES.md should say: $s", s in doc)
        says("| Effects | ${Effects.all.size} |"); says("| Transitions | ${Transitions.all.size} |"); says("Includes ${words[Transitions.all.count { it.text }]} with a title"); says("| Color looks | ${Looks.all.size} |"); says("| Animated backgrounds | ${Effects.backgrounds.size} |"); says("| Gradients | ${gradients.size} |"); says("| Text presets | ${textPresets.size}, plus ${EditorModel.CaptionStyles.size} for captions |"); says("| Music tracks | ${File("src/main/assets/music").list()!!.size} |"); says("| Sound effects | ${File("src/main/assets/sfx").list()!!.size} |")
        says("| Fonts | ${File("src/main/assets/fonts").list()!!.count { it.endsWith(".ttf") }} |"); says("| Voice effects | ${Dsp.voices.size} |"); says("| EQ presets | ${Dsp.eqs.size} |"); says("| Reverbs | ${Dsp.reverbs.size} |"); says("| Templates | ${Templates.all.size} |"); says("| Caption languages | ${Whisper.languages.count { it.first != "auto" }} |"); says("| Animations | ${Anims.ins.size} in, ${Anims.outs.size} out, ${Anims.loops.size} overall |"); says("| Mask shapes | ${Shapes.all.count { it.first != "none" && it.first != "path" }}, plus freehand |")
        says("| Blend modes | ${Shaders.blendModes.size - 1}, plus Normal |"); says("| Easing curves | ${Ease.presets.size}, plus your own |"); says("| Titles and frames | ${Titles.all.size} |"); says("| Stickers | ${Stickers.all.size} (${Stickers.all.count { it.moves }} animated), plus ${Stickers.emoji.size} emoji |"); says("${Params.adjust.size} sliders, ${words[Params.hslBands.size]} color bands"); says("in one of ${words[VoiceNet.voices.size]} voices"); says("${words[Lessons.all.size].replaceFirstChar { it.uppercase() }} lessons")
    }
    private val words = listOf("no", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
}
