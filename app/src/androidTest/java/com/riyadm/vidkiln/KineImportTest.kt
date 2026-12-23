package com.riyadm.vidkiln

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.vidkiln.data.PbOut
import com.riyadm.vidkiln.data.Store
import com.riyadm.vidkiln.engine.Player
import com.riyadm.vidkiln.engine.gl.Egl
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Renderer
import com.riyadm.vidkiln.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/** Opens a whole KineMaster project file the way the app does, then looks at the picture it makes. */
@RunWith(AndroidJUnit4::class)
class KineImportTest {
    private val ins = InstrumentationRegistry.getInstrumentation(); private val ctx = ins.targetContext; private val store = Store(ctx)
    private fun asset(n: String) = ins.context.assets.open(n).use { it.readBytes() }
    /** 400 x 200: red on the left, green on the right. */
    private fun halves(): ByteArray { val b = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(Color.RED); c.drawRect(200f, 0f, 400f, 200f, Paint().apply { color = Color.GREEN }); return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
    private fun km(body: PbOut.() -> Unit): ByteArray { val o = ByteArrayOutputStream(); fun be(v: Int) { for (i in 3 downTo 0) o.write(v ushr (8 * i)) }; fun chunk(t: String, b: ByteArray) { o.write(t.toByteArray()); be(b.size); o.write(b) }
        o.write(byteArrayOf(0xF3.toByte(), 0x4B, 0x4D, 0xEA.toByte())); be(1); chunk("KHDR", PbOut().int(106, 16).int(107, 9).str(109, "Imported").done()); chunk("TLIN", PbOut().apply(body).done()); chunk("FTRX", ByteArray(0)); return o.toByteArray() }
    private fun zip(vararg f: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for ((n, b) in f) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }.toByteArray()
    private var n = 1L
    private fun PbOut.item(list: Int, type: Int, field: Int, f: PbOut.() -> Unit) = msg(list) { long(1, n++); long(2, 1); int(3, type); msg(field, f) }
    private fun PbOut.key(t: Float, x: Float, y: Float, s: Float, rot: Float) = msg(108) { float(101, t); float(102, s); float(103, x); float(104, y); float(105, rot); float(107, s); float(108, s) }

    private val sample = zip(
        "contents/halves.png" to halves(), "contents/a.mp4" to asset("a.mp4"), "contents/beat.ogg" to asset("beat.ogg"),
        "project.kmproject" to km {
            item(1, 1, 4) { str(153, "kmm://color/FF0000FF"); bool(147, true); int(135, 4000) }; item(1, 2, 5) { str(101, "none"); int(103, 0) }; item(1, 1, 4) { str(153, "kmm://path-rel/contents/a.mp4"); int(135, 1000); int(168, 100) }
            // Natural size, upright, its middle at (300, 160) of 1280 x 720.
            item(2, 7, 9) { str(101, "kmm://path-rel/contents/halves.png"); msg(100) { int(100, 0); int(101, 2000); long(105, 1); float(137, 400f / 1280); float(138, 200f / 720); key(0f, 300f, 160f, 1f, 0f) } }
            // Turned a quarter to the right at half size: red ends up on top.
            item(2, 7, 9) { str(101, "kmm://path-rel/contents/halves.png"); msg(100) { int(100, 0); int(101, 2000); long(105, 2); float(137, 400f / 1280); float(138, 200f / 720); key(0f, 900f, 200f, .5f, 90f) } }
            // Only the green half, cut out and moved.
            item(2, 7, 9) { str(101, "kmm://path-rel/contents/halves.png"); msg(100) { int(100, 0); int(101, 2000); long(105, 3); float(137, 400f / 1280); float(138, 200f / 720); bool(135, true); float(128, 0f); float(129, -100f); float(130, 200f); float(131, 100f); key(0f, 600f, 500f, 1f, 0f) } }
            item(2, 4, 7) { str(101, "Hi"); int(104, -1); str(103, "kmm://font/Nowhere"); msg(100) { int(100, 0); int(101, 2000); long(105, 4); key(0f, 1100f, 600f, 2f, 0f) } }
            item(2, 3, 6) { str(112, "kmm://path-rel/contents/beat.ogg"); int(106, 2000); int(101, 500); int(102, 1500); int(107, 0); int(108, 1000) }
            item(2, 8, 11) { str(101, "kmm://path/storage/emulated/0/gone.mp4"); int(109, 640); int(110, 360); int(108, 5000); msg(100) { int(100, 4200); int(101, 4600); long(105, 5) } }
        })

    @Test fun opensAndLooksRight() {
        val p = store.import(ByteArrayInputStream(sample)); try {
            assertEquals("Imported", p.name); assertEquals(1920 to 1080, p.w to p.h); assertEquals(5 * SEC, p.mainEnd); assertTrue(p.main[1].src!!.video); assertEquals(p, store.load(p.id)); assertEquals(SEC, p.audio.single().dur); assertTrue(p.audio.single().src!!.audio)
            val notes = store.notes.remove(p.id)!!; assertTrue("$notes", notes.any { "gone.mp4" in it } && notes.any { "Nowhere" in it }); assertTrue(p.layers.last().src!!.uri.startsWith("missing:"))
            val egl = Egl().also { it.current() }; val r = Renderer(ctx, false, 4); try {
                val f = r.render(p, SEC, 1280, 720, true); Gl.check("kine"); val b = Player.grab(1280, 720) { Gl.read(f, it) }
                fun at(x: Int, y: Int, what: String, c: Int) { val q = b.getPixel(x, y); assertTrue("$what at $x,$y is ${Integer.toHexString(q)}", abs(Color.red(q) - Color.red(c)) < 24 && abs(Color.green(q) - Color.green(c)) < 24 && abs(Color.blue(q) - Color.blue(c)) < 24) }
                at(106, 66, "corner", Color.RED); at(94, 160, "outside", Color.BLUE); at(290, 160, "left half", Color.RED); at(310, 160, "right half", Color.GREEN); at(494, 254, "corner", Color.GREEN); at(506, 160, "outside", Color.BLUE)
                at(900, 110, "top of the turned one", Color.RED); at(900, 290, "bottom of the turned one", Color.GREEN); at(960, 200, "beside the turned one", Color.BLUE); at(700, 500, "cut out part", Color.GREEN); at(590, 500, "cut away part", Color.BLUE); at(806, 500, "outside", Color.BLUE)
                var ink = 0; for (y in 540 until 660) for (x in 1000 until 1200) if (Color.red(b.getPixel(x, y)) > 200) ink++; assertTrue("text ink $ink", ink > 400)
            } finally { r.release(); egl.release() }
        } finally { store.delete(p.id) }
    }
    @Test fun bareProjectAndWrongFiles() {
        val p = store.import(ByteArrayInputStream(km { item(1, 1, 4) { str(153, "kmm://path-rel/contents/a.mp4"); int(135, 1000) } })); assertTrue(p.main.single().src!!.uri.startsWith("missing:")); store.delete(p.id); val before = store.list().size
        for (b in listOf(ByteArray(0), ByteArray(3), "hello world".toByteArray(), zip("readme.txt" to ByteArray(9)), zip("x.kmproject" to ByteArray(30)), km { })) try { store.import(ByteArrayInputStream(b)); fail("opened") } catch (e: IllegalStateException) { assertFalse(e.message.isNullOrBlank()) }; assertEquals(before, store.list().size)
    }
    private fun picture(n: Int) = ByteArrayOutputStream().also { Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    private class Watched(b: ByteArray) : ByteArrayInputStream(b) { var closed = false; override fun close() { closed = true } }
    private fun photos(vararg path: String) = km { for (p in path) { item(1, 1, 4) { str(153, "kmm://path-rel/$p"); bool(147, true); int(135, 1000) }; item(1, 2, 5) { str(101, "none"); int(103, 0) } } }
    private fun widths(b: ByteArray): List<Int> { val s = Watched(b); val p = store.import(s); assertTrue(s.closed); store.notes.remove(p.id); try { return p.main.map { if (it.src!!.uri.startsWith("missing:")) -1 else it.src!!.w } } finally { store.delete(p.id) } }

    @Test fun oddPackages() {
        // Zipped again together with its folder, on a computer that adds files of its own.
        assertEquals(listOf(10, 20), widths(zip("Trip/contents/1/a.png" to picture(10), "Trip/contents/2/a.png" to picture(20), "Trip/x.kmproject" to photos("contents/1/a.png", "contents/2/a.png"), "__MACOSX/Trip/._x.kmproject" to ByteArray(120))))
        assertEquals(listOf(10, 20, -1), widths(zip("contents/50% off.png" to picture(10), "contents/my photo.png" to picture(20), "x.kmproject" to photos("contents/50% off.png", "contents/my%20photo.png", "contents/none.png"))))
        // Paths that climb out of the folder: from version 14 on Android refuses such a file itself, before that the picture stays inside the project.
        try { assertEquals(listOf(30), widths(zip("contents/../../up.png" to picture(30), "x.kmproject" to photos("contents/up.png")))); assertTrue(android.os.Build.VERSION.SDK_INT < 34) } catch (e: IllegalStateException) { assertTrue(android.os.Build.VERSION.SDK_INT >= 34 && !e.message.isNullOrBlank()) }
        // The same name twice: the last one counts, and a namesake in another folder does not take its place.
        val twice = zip("contents/a.png" to picture(10), "contents/b.png" to picture(20), "contents/x/a.png" to picture(30), "x.kmproject" to photos("contents/a.png", "contents/x/a.png")).toString(Charsets.ISO_8859_1).replace("contents/b.png", "contents/a.png").toByteArray(Charsets.ISO_8859_1); assertEquals(listOf(20, 30), widths(twice))
    }
    @Test fun failedImportLeavesNothing() {
        val font = java.io.File(com.riyadm.vidkiln.engine.Fonts.userDir(ctx), "KineLeftover.ttf"); font.delete(); val folders = store.root.list()!!.toSet(); val good = zip("contents/a.png" to picture(10), "KineLeftover.ttf" to ByteArray(500), "x.kmproject" to photos("contents/a.png"))
        for (b in listOf(zip("contents/a.png" to picture(10), "KineLeftover.ttf" to ByteArray(500), "x.kmproject" to ByteArray(90)), good.copyOf(good.size / 2), zip("KineLeftover.ttf" to ByteArray(500), "contents/" + "n".repeat(400) + ".kmproject" to km { }))) {
            val s = Watched(b); try { store.import(s); fail("opened") } catch (e: IllegalStateException) { assertFalse(e.message.isNullOrBlank()) }; assertTrue(s.closed); assertFalse(font.exists()); assertEquals(folders, store.root.list()!!.toSet()) }
        try { store.delete(store.import(ByteArrayInputStream(good)).id); assertTrue(font.exists()) } finally { font.delete() }
    }
}
