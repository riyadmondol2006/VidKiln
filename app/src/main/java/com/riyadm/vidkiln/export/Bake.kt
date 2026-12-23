package com.riyadm.vidkiln.export

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.util.Log
import com.riyadm.vidkiln.engine.Native
import com.riyadm.vidkiln.engine.ai.MagicTouch
import com.riyadm.vidkiln.engine.ai.MatteFile
import com.riyadm.vidkiln.engine.ai.StabPath
import com.riyadm.vidkiln.engine.ai.Resample
import com.riyadm.vidkiln.engine.ai.StyleNet
import com.riyadm.vidkiln.engine.ai.Tiles
import com.riyadm.vidkiln.engine.ai.Upscale
import com.riyadm.vidkiln.engine.ai.UpscaleNet
import com.riyadm.vidkiln.engine.ai.VocalNet
import com.riyadm.vidkiln.engine.ai.VocalSplitter
import com.riyadm.vidkiln.engine.ai.VoiceListener
import com.riyadm.vidkiln.engine.ai.VoiceNet
import com.riyadm.vidkiln.engine.ai.VoiceSpeaker
import com.riyadm.vidkiln.engine.audio.AudioReader
import com.riyadm.vidkiln.engine.audio.Mixer
import com.riyadm.vidkiln.engine.audio.RATE
import com.riyadm.vidkiln.engine.audio.frames
import com.riyadm.vidkiln.engine.gl.Egl
import com.riyadm.vidkiln.engine.gl.Fbo
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Renderer
import com.riyadm.vidkiln.engine.gl.Shaders
import com.riyadm.vidkiln.engine.media.Images
import com.riyadm.vidkiln.engine.media.track
import com.riyadm.vidkiln.engine.media.Alpha
import com.riyadm.vidkiln.engine.media.Probe
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Key
import com.riyadm.vidkiln.model.Kind
import com.riyadm.vidkiln.model.MaskStroke
import com.riyadm.vidkiln.model.Project
import com.riyadm.vidkiln.model.SEC
import com.riyadm.vidkiln.model.Src
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Long jobs that turn a clip into a new file or analysis data. All run on the calling worker thread. */
class Bake(private val ctx: Context, private val dir: File, private val progress: (Float) -> Unit, private val cancelled: () -> Boolean) {
    init { dir.mkdirs() }
    private fun file(kind: String, ext: String) = File(dir, "${kind}_${System.currentTimeMillis().toString(36)}.$ext")
    private fun check() { if (cancelled()) throw Cancelled() }
    class Full(e: Throwable? = null) : IllegalStateException("There is not enough free storage for this. Free some space and try again.", e)
    /** Asked before long jobs, so that nobody waits half an hour to learn that [bytes] do not fit. */
    private fun room(bytes: Long) { if (dir.usableSpace < bytes + 50_000_000) throw Full() }

    /** A project holding just one source, upright, at its own size. An odd size loses its last pixel in the source as well, or the picture would no longer fill the frame. */
    private fun solo(s: Src, from: Long = 0, dur: Long = s.dur) = Project(w = s.dw / 2 * 2, h = s.dh / 2 * 2, main = listOf(Item(kind = Kind.VIDEO, src = s.copy(proxy = null, w = s.w / 2 * 2, h = s.h / 2 * 2), trimIn = from, dur = dur)))
    private fun encode(p: Project, short: Int, fps: Int, mbps: Float, name: String, key: Float, mute: Boolean, scale: (Float) -> Float = { it }, post: ((Renderer, Fbo) -> Fbo)? = null): File { val f = file(name, "mp4"); Exporter(ctx, p, ExportSpec(short = min(short, min(p.w, p.h)), fps = fps, mbps = mbps, fine = false, keySec = key, mute = mute), f, { progress(scale(it)) }, cancelled).also { it.post = post }.run(); return f }

    /** Copies are ordinary H.264, which has no transparency. A see-through clip is therefore drawn on a frame of twice the size: colors on one half, its transparency as a grey picture on the other. [Alpha] reads that back. */
    private fun side(s: Src) = if (s.dw >= s.dh) "below" else "right"
    /** [short], or the next smaller size of [p] that this phone can encode. Frames of twice the size are often more than it takes. Sizes are rounded to what every encoder accepts, as [Exporter] does. */
    private fun cap(p: Project, short: Int, fps: Int): Int = generateSequence(short) { it * 15 / 16 }.takeWhile { it >= 96 }.firstOrNull { n -> val (w, h) = ExportSpec(short = n).size(p); Encoders.fits("avc", w, h, fps) || Encoders.fits("avc", w / 16 * 16, h / 16 * 16, fps) } ?: short
    private fun copy(s: Src, short: Int, fps: Int, mbps: Float, name: String, key: Float, mute: Boolean, scale: (Float) -> Float = { it }, post: ((Renderer, Fbo) -> Fbo)? = null): File {
        if (s.alpha.isEmpty()) return encode(solo(s), short, fps, mbps, name, key, mute, scale, post); val low = side(s) == "below"; val p = solo(s); val w = if (low) p.w else p.w * 2; val h = if (low) p.h * 2 else p.h
        val q = p.copy(w = w, h = h, set = p.set.copy(transparent = true), main = p.main.map { it.copy(props = mapOf((if (low) "y" else "x") to -.25f)) }); return encode(q, cap(q, min(short, min(p.w, p.h)) * min(w, h) / min(p.w, p.h), fps), fps, mbps * 1.5f, name, key, mute, scale) { r, f ->
            val see = r.pool.get(f.w, f.h).also { o -> o.bind(); r.prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, f.tex); Gl.draw() }; val c = post?.invoke(r, f) ?: f; val o = r.pool.get(see.w, see.h); o.bind()
            r.prog("twin") { Shaders.HEAD + "uniform sampler2D a,b; uniform vec2 d; uniform float cut; void main(){ bool far=d.x>0.0?uv.x>=0.5:uv.y>=0.5; float t=texture(a,far?uv-d:uv).a; o=vec4(far?vec3(t):texture(b,uv).rgb*(cut>0.5?t:1.0),1.0); }" }.use().tex("a", 0, see.tex).tex("b", 1, c.tex).f("d", if (low) 0f else .5f, if (low) .5f else 0f).f("cut", if (post != null) 1f else 0f); Gl.draw(); r.pool.put(see); r.pool.put(c); o }
    }
    /** Marks a file made by [copy] as see-through again. */
    private fun again(f: Src, s: Src) = if (s.alpha.isEmpty()) f else Alpha.set(f, side(s) + "-pre")
    /** The file a reversed or painted copy was made from, for when no undo step remembers it. It does not say that a matte was chosen by hand, but its shape does: next to a see-through copy it is twice as wide or as high. */
    fun source(s: Src): Src? {
        val n = s.original?.let { Probe.src(ctx, it) } ?: return null; if (s.alpha.isEmpty()) return Alpha.set(n, ""); if (n.alpha.isNotEmpty()) return n
        val k = n.dw * s.dh.toFloat() / (n.dh * s.dw).coerceAtLeast(1); val at = if (k > 1.5f) "right" else if (k < .67f) "below" else return n
        return Alpha.set(n, if ("$at-pre" == s.alpha && n.uri.startsWith("${dir.path}/") && File(n.uri).name.substringBefore('_') in setOf("trans", "reverse", "style", "upscale")) s.alpha else Alpha.suggest(ctx, n).ifEmpty { at })
    }

    /** Small short-GOP copy for smooth scrubbing. */
    fun proxy(s: Src): String { val sh = min(540, min(s.dw, s.dh)); return encode(solo(s), sh, s.fps.roundToInt().coerceIn(15, 30), 5f, "proxy", .25f, true).path }

    fun transcode(s: Src, short: Int): Src { val sh = min(short, min(s.dw, s.dh)); val fps = s.fps.roundToInt().coerceIn(15, 60); val k = sh.toFloat() / min(s.dw, s.dh); return again(Probe.src(ctx, copy(s, sh, fps, ExportSpec.suggest((s.dw * k).toInt(), (s.dh * k).toInt(), fps, "avc") * 1.6f, "trans", 1f, false).path)!!.copy(name = s.name), s) }

    /** Encodes key frames only, then writes them back to front. Needs a single encode pass. */
    fun reverse(s: Src): Src {
        val fps = s.fps.roundToInt().coerceIn(15, 60); val sh = min(1080, min(s.dw, s.dh)); val k = sh.toFloat() / min(s.dw, s.dh); val out = file("reverse", "mp4"); val used = ArrayList<File>(); var ok = false
        fun own(f: File) = f.also { used += it }
        try {
            val mid = own(copy(s, sh, fps, (ExportSpec.suggest((s.dw * k).toInt(), (s.dh * k).toInt(), fps, "avc") * 3.2f).coerceAtMost(120f), "intra", 0f, true, { it * .85f })); val wav = if (s.audio) own(reversedWav(s)) else null; val ex = MediaExtractor(); var silent: File? = null
            try {
                ex.setDataSource(mid.path); val t = ex.track("video/"); ex.selectTrack(t); val pts = ArrayList<Long>(); var sync = true; while (true) { val q = ex.sampleTime; if (q < 0) break; pts += q; sync = sync && ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0; if (!ex.advance()) break }
                check(pts.isNotEmpty()) { "This clip has no readable picture" }
                if (sync) { val f = own(file("rv", "mp4")); silent = f; val m = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); try { val o = m.addTrack(ex.getTrackFormat(t)); m.start(); val b = ByteBuffer.allocateDirect(12 * 1024 * 1024); val i = MediaCodec.BufferInfo(); val last = pts.last()
                    for (n in pts.indices.reversed()) { check(); ex.seekTo(pts[n], MediaExtractor.SEEK_TO_CLOSEST_SYNC); val z = ex.readSampleData(b, 0); if (z > 0) { i.set(0, z, last - pts[n], MediaCodec.BUFFER_FLAG_KEY_FRAME); m.writeSampleData(o, b, i) } }
                    m.stop() } finally { runCatching { m.release() } } }
            } finally { ex.release() }
            val v = silent ?: own(backwards(s, sh, fps)); if (wav == null) v.renameTo(out) else join(v, wav, out, s)
            progress(1f); return again(Probe.src(ctx, out.path)!!.copy(name = s.name, original = s.uri), s).also { ok = true }
        } finally { used.forEach { it.delete() }; if (!ok) out.delete() }
    }
    /** For encoders that will not make every frame a key frame: draws the clip from its last frame to its first. Slower, but it needs nothing special. */
    private fun backwards(s: Src, sh: Int, fps: Int): File {
        val mid = copy(s, sh, fps, 24f, "gop", .2f, true, { it * .3f }); try { val x = Probe.src(ctx, mid.path)!!; val sh = min(x.dw, x.dh); val step = 1_000_000L / fps; var n = 0L
            return encode(Project(w = x.dw / 2 * 2, h = x.dh / 2 * 2, main = listOf(Item(kind = Kind.COLOR, fill = "#000000", dur = x.dur))), sh, fps, 24f, "rv", 1f, true, { .3f + it * .55f }) { r, f -> val t = (x.dur - step / 2 - n++ * step).coerceAtLeast(0); val o = r.render(Project(w = x.dw / 2 * 2, h = x.dh / 2 * 2, main = listOf(Item(id = "rv", kind = Kind.VIDEO, src = x, trimIn = t, dur = step * 2))), 0, f.w, f.h, true); r.pool.put(f); o }
        } finally { mid.delete() } }
    private fun join(v: File, a: File, out: File, s: Src) { // adds reversed sound by encoding it through the normal audio path, copying the picture
        val m4a = file("ra", "m4a"); val wavSrc = Probe.src(ctx, a.path)!!; Exporter(ctx, Project(audio = listOf(Item(kind = Kind.AUDIO, src = wavSrc, dur = wavSrc.dur)), set = com.riyadm.vidkiln.model.Settings(autoVolume = false)), ExportSpec("m4a", audioKbps = 256), m4a, {}, cancelled).run(); try { mux(v, m4a, out) } finally { m4a.delete() }; check(s.audio)
    }
    private fun mux(v: File, a: File, out: File) {
        val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); val ex = ArrayList<MediaExtractor>()
        try { for ((f, k) in listOf(v to "video/", a to "audio/")) MediaExtractor().also { ex += it }.apply { setDataSource(f.path); selectTrack(track(k)) }; val t = ex.mapIndexed { i, e -> m.addTrack(e.getTrackFormat(e.track(if (i == 0) "video/" else "audio/"))) }; m.start(); val b = ByteBuffer.allocateDirect(12 * 1024 * 1024); val i = MediaCodec.BufferInfo(); ex.forEachIndexed { n, e -> while (true) { check(); val z = e.readSampleData(b, 0); if (z < 0) break; i.set(0, z, e.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME); m.writeSampleData(t[n], b, i); e.advance() } }; m.stop() } finally { ex.forEach { it.release() }; runCatching { m.release() } }
    }

    class Wav(val f: File) { private val r = RandomAccessFile(f, "rw").apply { setLength(0); write(ByteArray(44)) }; var n = 0L; private set
        private var bb = ByteBuffer.allocate(0)
        fun add(b: FloatArray, k: Int) { if (bb.capacity() < k * 4) bb = ByteBuffer.allocate(k * 4).order(ByteOrder.LITTLE_ENDIAN); bb.clear(); for (i in 0 until k * 2) bb.putShort((b[i].coerceIn(-1f, 1f) * 32767).toInt().toShort()); try { r.write(bb.array(), 0, k * 4) } catch (e: java.io.IOException) { throw Full(e) }; n += k }
        /** Adds silence until there are [to] frames. */
        fun pad(to: Long) { val z = FloatArray(8192); while (n < to) add(z, min(4096L, to - n).toInt()) }
        fun done(): File { val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN); h.put("RIFF".toByteArray()).putInt((36 + n * 4).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(RATE).putInt(RATE * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt((n * 4).toInt()); r.seek(0); r.write(h.array()); r.close(); return f }
        fun drop() { runCatching { r.close() }; f.delete() } }
    private fun wav(name: String) = Wav(file(name, "wav"))

    /** Played backwards, sound has to line up at the end of the picture, so it is first padded or cut to exactly that length. */
    private fun reversedWav(s: Src): File {
        val total = frames(s.dur); room(total * 8); val fw = File(dir, "fw.tmp"); val o = Wav(fw); val w = wav("rva"); var ok = false
        try {
            AudioReader.scan(ctx, s.uri) { b, n -> check(); o.add(b, min(n.toLong(), total - o.n).toInt()); o.n < total }; o.pad(total); o.done()
            RandomAccessFile(fw, "r").use { r -> val block = 48000; var end = (r.length() - 44) / 4; val raw = ByteArray(block * 4); val fl = FloatArray(block * 2); while (end > 0) { check(); val n = min(block.toLong(), end).toInt(); r.seek(44 + (end - n) * 4); r.readFully(raw, 0, n * 4); val q = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(); for (i in 0 until n) { fl[i * 2] = q.get((n - 1 - i) * 2) / 32768f; fl[i * 2 + 1] = q.get((n - 1 - i) * 2 + 1) / 32768f }; w.add(fl, n); end -= n } }
            return w.done().also { ok = true }
        } finally { o.drop(); if (!ok) w.drop() }
    }

    /** Frames of sound a job will read. A loop asks for more than its file holds. */
    private fun heard(s: Src, from: Long, dur: Long) = frames(if (s.dur > from) min(dur, s.dur - from) else dur).coerceAtLeast(1)
    /** Splits sound into a vocal and a music file with a neural network. If a phone cannot run it, the centre channel is taken out instead, as before. */
    fun vocals(s: Src, from: Long, dur: Long): Pair<Src, Src> {
        room(heard(s, from, dur) * 8); try { return split(s, from, dur) { out -> val net = VocalNet(ctx); val sp = VocalSplitter(net::run, out); Splitter(sp::push, sp::end, net::close) } } catch (e: Cancelled) { throw e } catch (e: Full) { throw e } catch (e: Throwable) { check(); Log.w("VidKiln", "neural vocal split", e) }
        return split(s, from, dur) { out -> centre(out) }
    }
    private class Splitter(val push: (FloatArray, Int) -> Unit, val end: () -> Unit, val close: () -> Unit)
    private fun split(s: Src, from: Long, dur: Long, make: ((FloatArray, FloatArray, Int) -> Unit) -> Splitter): Pair<Src, Src> {
        val v = wav("vocal"); val m = wav("music"); val total = heard(s, from, dur); var done = 0L; var ok = false; var sp: Splitter? = null
        try {
            val p = make { a, b, n -> v.add(a, n); m.add(b, n) }.also { sp = it }; AudioReader.scan(ctx, s.uri, from, from + dur) { i, n -> check(); p.push(i, n); done += n; progress((done.toFloat() / total).coerceAtMost(1f)); true }; check(done > 0) { "There is no sound in this part of the clip." }; p.end(); check()  // the last block takes a while, and a short clip is nothing but that
            return (Probe.src(ctx, v.done().path)!!.copy(name = "Vocals") to Probe.src(ctx, m.done().path)!!.copy(name = "Music")).also { ok = true }
        } finally { sp?.close?.invoke(); if (!ok) { v.drop(); m.drop() } }
    }
    /** Keeps what both channels share, inside the range of a voice. Needs a stereo mix with the singer in the middle. */
    private fun centre(out: (FloatArray, FloatArray, Int) -> Unit): Splitter {
        val h = Native.splitNew(); var drop = Native.splitLatency(); val a = FloatArray(8192); val b = FloatArray(8192)
        fun push(i: FloatArray, n: Int) { Native.splitRun(h, i, n, a, b); val d = min(drop, n); drop -= d; if (n > d) { if (d > 0) { System.arraycopy(a, d * 2, a, 0, (n - d) * 2); System.arraycopy(b, d * 2, b, 0, (n - d) * 2) }; out(a, b, n - d) } }
        return Splitter(::push, { push(FloatArray(8192), 4096) }, { Native.splitFree(h) })
    }

    /** Speaks a recording again in one of the preset [VoiceNet.voices], with the same words, timing and melody. The sound is read twice: first for the melody, then for the words. */
    fun aiVoice(s: Src, from: Long, dur: Long, voice: String): Src {
        val total = heard(s, from, dur); room(total * 4); val net = VoiceNet(ctx, voice); var w: Wav? = null; var ok = false
        fun hear(base: Float, part: Float, to: (FloatArray, Int) -> Unit): Long { val mono = FloatArray(4096); val r = Resample(1, 3, to); var done = 0L; AudioReader.scan(ctx, s.uri, from, from + dur) { b, n -> check(); for (i in 0 until n) mono[i] = (b[i * 2] + b[i * 2 + 1]) * .5f; r.push(mono, n); done += n; progress(base + part * (done.toFloat() / total).coerceAtMost(1f)); true }; r.end(); return done }
        try {
            val o = wav("aivoice").also { w = it }; val l = VoiceListener(net::pitch); val length = hear(0f, .3f, l::push); l.end(); check(); check(l.track.n > 0) { "There is no sound in this part of the clip." }; l.track.centre(VoiceNet.voices.first { it.id == voice }.hz)
            val st = FloatArray(4096); val up = Resample(2, 1) { b, n -> for (i in 0 until n) { st[i * 2] = b[i]; st[i * 2 + 1] = b[i] }; o.add(st, min(n.toLong(), length - o.n).toInt()) }
            val sp = VoiceSpeaker(l.track, net.window, net::content, net::synth, up::push); hear(.3f, .7f, sp::push); sp.end(); up.end(); check(); o.pad(length)  // speech comes in steps of 10 ms, and a loop would drift by the difference
            return Probe.src(ctx, o.done().path)!!.copy(name = "AI voice").also { ok = true }
        } finally { net.close(); if (!ok) w?.drop() }
    }

    /** A copy of a clip or photo at twice the size, with edges and texture restored by a neural network. Clips are done from [from] for [dur] only; the result starts at zero. */
    fun upscale(s: Src, from: Long, dur: Long): Src {
        check(!s.animated) { "AI upscale does not work on animated pictures" }; if (!s.video) return photo(s)
        val w = s.dw / 2 * 2; val h = s.dh / 2 * 2; check(max(w, h) <= 1920 && min(w, h) <= 1088) { "This clip is large already. AI upscale is for clips up to 1080p." }; val fps = s.fps.roundToInt().coerceIn(15, 60); val see = s.alpha.isNotEmpty(); val low = side(s) == "below"; val W = w * if (see && !low) 4 else 2; val H = h * if (see && low) 4 else 2; val pic = solo(s, from, dur).let { if (see) it.copy(set = it.set.copy(transparent = true)) else it }
        val p = Project(w = W, h = H, main = listOf(Item(kind = Kind.COLOR, fill = "#000000", dur = dur)), audio = if (s.audio) listOf(Item(kind = Kind.AUDIO, src = s.copy(proxy = null), trimIn = from, dur = dur)) else emptyList(), set = com.riyadm.vidkiln.model.Settings(autoVolume = false)); val short = cap(p, min(W, H), fps); val f = file("upscale", "mp4"); val mbps = ExportSpec.suggest(W, H, fps, "avc") * 1.4f
        check(short * 8 > min(W, H) * 5) { "This phone cannot save a video larger than this clip, so upscaling would not make it any sharper." }; room((mbps * dur / 8).toLong())
        val t = Tiles(w, h); val net = UpscaleNet(ctx, UpscaleNet.CLIP, t.tw, t.th); val rb = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); val luma = ByteArray(w * h); val res = ByteArray(w * h * 4); val total = max(1f, dur * fps / 1e6f); var n = 0; var tex = 0
        val post: (Renderer, Fbo) -> Fbo = { r, f ->
            r.pool.put(f); val a = r.render(pic, min((n * 1e6 / fps).toLong(), dur - 1), w, h, true); Gl.read(a, rb); Upscale.luma(rb, w * h, luma); t.run(luma, res, net::run) { check(); progress(((n + it.toFloat() / t.count) / total).coerceAtMost(.99f)) }; tex = Gl.rgba(w, h, res, tex)
            val o = r.pool.get(w * 2, h * 2); o.bind(); r.prog("upscale") { Shaders.HEAD + Upscale.FRAG }.use().tex("a", 0, a.tex).tex("b", 1, tex).f("k", net.scale).f("z", net.zero.toFloat()); Gl.draw(); n++
            if (!see) { r.pool.put(a); o } else { val q = r.pool.get(W, H); q.bind(); r.prog("uppack") { Shaders.HEAD + "uniform sampler2D a,b; uniform vec2 m; void main(){ vec2 u=uv*m; bool far=u.x>=1.0||u.y>=1.0; u-=far?m-1.0:vec2(0.0); o=far?vec4(vec3(texture(a,u).a),1.0):vec4(texture(b,u).rgb,1.0); }" }.use().tex("a", 0, a.tex).tex("b", 1, o.tex).f("m", if (low) 1f else 2f, if (low) 2f else 1f); Gl.draw(); r.pool.put(a); r.pool.put(o); q }
        }
        try { Exporter(ctx, p, ExportSpec(short = short, fps = fps, mbps = mbps, fine = false, keySec = 1f), f, {}, cancelled).also { it.post = post }.run() } finally { net.close() }
        progress(1f); return again(Probe.src(ctx, f.path)!!.copy(name = s.name), s)
    }
    /** Stabilization and tracked cutouts are kept by source time, so a clip whose source has lost its first [by] microseconds needs its own copies. */
    fun later(i: Item, by: Long): Item {
        val p = i.stab?.let { val f = file("stab", "path"); StabPath.load(File(it)).later(by).save(f); f.path }
        val m = i.mask.file?.takeIf { i.mask.ai == "matte" && File(it).exists() }?.let { val f = file("matte", "vkm"); MatteFile.later(File(it), f, by); f.path }
        return i.copy(stab = p, mask = if (m == null) i.mask else i.mask.copy(file = m))
    }
    private fun clear(b: Bitmap): Boolean { if (!b.hasAlpha()) return false; val l = IntArray(b.width); return (0 until b.height).any { y -> b.getPixels(l, 0, b.width, 0, y, b.width, 1); l.any { it ushr 24 != 255 } } }
    /** Android ends a picture early without an error when storage runs out. */
    private fun picture(name: String, b: Bitmap, clear: Boolean): Src { val f = file(name, if (clear) "png" else "jpg"); if (!f.outputStream().use { b.compress(if (clear) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, it) }) { f.delete(); throw Full() }; return Probe.src(ctx, f.path)!! }
    private fun photo(s: Src): Src {
        check(max(s.dw, s.dh) <= 2048) { "This picture is large already. AI upscale is for pictures up to 2048 pixels wide or high." }
        val b = Images.load(ctx, s.uri, 2048) ?: error("This picture could not be opened"); val w = b.width; val h = b.height; val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); val clear = clear(b)
        val luma = ByteArray(w * h); Upscale.luma(px, w * h, luma); val res = ByteArray(w * h * 4); val t = Tiles(w, h); val net = UpscaleNet(ctx, UpscaleNet.PHOTO, t.tw, t.th); val k = net.scale; val z = net.zero
        try { t.run(luma, res, net::run) { check(); progress(it * .85f / t.count) } } finally { net.close() }
        val o = Bitmap.createBitmap(w * 2, h * 2, Bitmap.Config.ARGB_8888); Upscale.rows(px, w, h, res, k, z) { y, l -> if (y % 64 == 0) { check(); progress(.85f + .1f * y / (h * 2)) }; o.setPixels(l, 0, w * 2, 0, y, w * 2, 1) }
        val r = picture("upscale", o, clear); o.recycle(); progress(1f); return r.copy(name = s.name)
    }

    /** 16 kHz mono of a clip as heard on the timeline. */
    fun speechPcm(p: Project, id: String?): FloatArray {
        val q = if (id == null) p else { val it = p.find(id)!!; Project(w = p.w, h = p.h, audio = listOf(it.copy(kind = if (it.kind == Kind.GROUP) Kind.GROUP else Kind.AUDIO, start = 0, muted = false, trans = null, lane = 0)), set = com.riyadm.vidkiln.model.Settings(autoVolume = false)) }
        val mix = com.riyadm.vidkiln.engine.audio.Mixer(ctx); val total = frames(q.dur); val out = FloatArray((total / 3).toInt() + 1); val b = FloatArray(6144); var n = 0L; var k = 0; var l1 = 0f; var l2 = 0f
        try { while (n < total) { check(); val c = min(3072L, total - n).toInt() / 3 * 3; if (c == 0) break; mix.render(q, n, b, c, master = false); for (i in 0 until c) { val x = (b[i * 2] + b[i * 2 + 1]) * .5f; l1 += (x - l1) * .55f; l2 += (l1 - l2) * .55f; if (i % 3 == 2 && k < out.size) out[k++] = l2 }; n += c; progress(n.toFloat() / total * .15f) } } finally { mix.release() }
        return out
    }

    /** Neural style. Video frames keep their own fine detail; only colour and strokes come from the network. */
    fun style(s: Src, style: Bitmap): Src {
        val net = StyleNet(ctx, style); val n = StyleNet.N; val rb = ByteBuffer.allocateDirect(n * n * 4).order(ByteOrder.nativeOrder()); val res = ByteArray(n * n * 4); var tex = 0
        val post: (Renderer, Fbo) -> Fbo = { r, f -> val sm = r.pool.get(n, n); sm.bind(); r.prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, f.tex); Gl.draw(); Gl.read(sm, rb); net.run(rb, res); tex = Gl.rgba(n, n, res, tex); val o = r.pool.get(f.w, f.h); o.bind(); r.prog("styled") { Shaders.HEAD + Shaders.LIB + "uniform sampler2D a,b,c; void main(){ float d=luma(texture(a,uv).rgb)-luma(texture(c,uv).rgb); o=vec4(clamp(texture(b,uv).rgb+d*0.75,0.0,1.0),1.0); }" }.use().tex("a", 0, f.tex).tex("b", 1, tex).tex("c", 2, sm.tex); Gl.draw(); r.pool.put(sm); r.pool.put(f); o }
        try {
            if (s.video) return again(Probe.src(ctx, copy(s, min(1080, min(s.dw, s.dh)), s.fps.roundToInt().coerceIn(15, 30), 16f, "style", 1f, false, post = post).path)!!.copy(name = s.name, original = s.uri), s)
            val egl = Egl(); egl.current(); val r = Renderer(ctx, false, 1); try {
                val see = !s.animated && Images.load(ctx, s.uri, 512)?.let(::clear) == true; val q = Project(w = s.dw, h = s.dh, set = com.riyadm.vidkiln.model.Settings(transparent = see), main = listOf(Item(kind = Kind.IMAGE, src = s, fit = "stretch"))); val k = min(1f, 2160f / max(s.dw, s.dh)); val a = r.render(q, 0, (s.dw * k).toInt(), (s.dh * k).toInt(), true)
                val mat = r.pool.get(a.w, a.h).also { it.bind(); r.prog("copy") { Shaders.COPY }.use().f("alpha", 1f).tex("tex", 0, a.tex); Gl.draw() }; val c = post(r, a); val f = r.pool.get(c.w, c.h); f.bind(); r.prog("cutstyle") { Shaders.HEAD + "uniform sampler2D a,b; void main(){ float t=texture(a,uv).a; o=vec4(texture(b,uv).rgb*t,t); }" }.use().tex("a", 0, mat.tex).tex("b", 1, c.tex); Gl.draw()
                return picture("style", com.riyadm.vidkiln.engine.Player.grab(f.w, f.h) { Gl.read(f, it) }, see).copy(name = s.name, original = s.uri)
            } finally { r.release(); egl.release() }
        } finally { net.close() }
    }

    /** Calls [f] with small upright frames of a project. */
    private fun tap(p: Project, from: Long, to: Long, step: Long, w: Int, h: Int, f: (Long, ByteBuffer) -> Boolean) {
        val egl = Egl(); egl.current(); val r = Renderer(ctx, false, 3); val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        try { var t = from; while (t < to) { check(); val q = r.render(p, t, w, h, true); Gl.read(q, b); r.pool.put(q); if (!f(t, b)) break; t += step; progress((t - from).toFloat() / (to - from)) } } finally { r.release(); egl.release() }
    }
    private fun gray(b: ByteBuffer, o: ByteArray) { b.rewind(); for (i in o.indices) { val r = b.get().toInt() and 255; val g = b.get().toInt() and 255; val c = b.get().toInt() and 255; b.get(); o[i] = ((r * 54 + g * 183 + c * 19) shr 8).toByte() } }

    fun stabilize(s: Src, from: Long, to: Long): String {
        val k = 360f / max(s.dw, s.dh); val w = (s.dw * k / 2).toInt() * 2; val h = (s.dh * k / 2).toInt() * 2; var a = ByteArray(w * h); var b = ByteArray(w * h); var first = true; val m = FloatArray(5); val box = floatArrayOf(0f, 0f, w.toFloat(), h.toFloat()); val sb = StabPath.Builder(w, h); val p = solo(s); val st = (1e6 / s.fps.coerceIn(12f, 60f)).toLong()
        tap(p, from, min(to, s.dur), st, w, h) { t, px -> gray(px, b); val ok = !first && Native.motion(a, b, w, h, box, m) && m[4] > .25f; sb.add(t, if (ok) m else null); first = false; val c = a; a = b; b = c; true }
        val f = file("stab", "path"); sb.build().save(f); return f.path
    }

    /**
     * Follows what is inside a circle on the canvas and writes position and scale keys for a layer.
     * [cx], [cy], [r] are canvas fractions at time [from].
     */
    fun track(p0: Project, layer: String, cx: Float, cy: Float, r: Float, from: Long, to: Long): Map<String, List<Key>>? {
        val it = p0.find(layer) ?: return null; val p = p0.copy(layers = p0.layers.filter { l -> l.id != layer && l.kind != Kind.TEXT && l.kind != Kind.STICKER }); val k = 420f / max(p.w, p.h); val w = (p.w * k / 2).toInt() * 2; val h = (p.h * k / 2).toInt() * 2; val ref = min(w, h); var x = cx * w; var y = cy * h; var rad = r * ref; var ang = 0f
        var a = ByteArray(w * h); var b = ByteArray(w * h); var first = true; val m = FloatArray(5); val rel0 = from - it.start; val x0 = it.v("x", rel0); val y0 = it.v("y", rel0); val s0 = it.v("scale", rel0); val a0 = it.v("rot", rel0); val r0 = rad; val sx = x; val sy = y; val kx = ArrayList<Key>(); val ky = ArrayList<Key>(); val ks = ArrayList<Key>(); val kr = ArrayList<Key>(); var lost = 0; val step = 1_000_000L / 15
        tap(p, from, to, step, w, h) { t, px ->
            gray(px, b); if (!first) { val bx = floatArrayOf(x - rad, y - rad, x + rad, y + rad); if (Native.motion(a, b, w, h, bx, m) && m[4] > .2f) { val nx = m[0] * x - m[1] * y + m[2]; val ny = m[1] * x + m[0] * y + m[3]; val g = kotlin.math.hypot(m[0], m[1]).coerceIn(.9f, 1.1f); x = nx; y = ny; rad = (rad * g).coerceIn(6f, ref * .8f); ang += kotlin.math.atan2(m[1], m[0]) * 57.29578f; lost = 0 } else lost++ }
            first = false; val c = a; a = b; b = c; val q = t - it.start; val g = rad / r0; val th = ang / 57.29578f; val ox = (x0 * w + w / 2f - sx) * g; val oy = (y0 * h + h / 2f - sy) * g; kx += Key(q, (x + ox * kotlin.math.cos(th) - oy * kotlin.math.sin(th) - w / 2f) / w); ky += Key(q, (y + ox * kotlin.math.sin(th) + oy * kotlin.math.cos(th) - h / 2f) / h); ks += Key(q, s0 * g); kr += Key(q, a0 + ang); lost < 12 && x > -rad && y > -rad && x < w + rad && y < h + rad
        }
        if (kx.size < 2) return null
        fun smooth(l: List<Key>) = l.mapIndexed { i, q -> val n = l.subList(max(0, i - 1), min(l.size, i + 2)); Key(q.t, n.map { z -> z.v }.average().toFloat()) }
        return mapOf("x" to smooth(kx), "y" to smooth(ky), "scale" to smooth(ks), "rot" to smooth(kr))
    }

    /** Object matte: segments the painted object, then carries it through the clip. */
    fun matte(s: Src, strokes: List<MaskStroke>, at: Long, from: Long, to: Long, forward: Boolean): String {
        val net = MagicTouch(ctx); val n = MagicTouch.N; val o = 256; val f = file("matte", "vkm"); val w = MatteFile.Writer(f, o, o); val p = if (s.video) solo(s) else Project(w = s.dw, h = s.dh, main = listOf(Item(kind = Kind.IMAGE, src = s, dur = SEC)))
        val minus = MagicTouch.heat(strokes, false).also { h -> val c = h.copyOf(); for (i in c.indices) if (c[i] > 0) MagicTouch.dot(h, (i % n).toFloat(), (i / n).toFloat(), 14f) }; val plus = MagicTouch.heat(strokes, true); var prev: FloatArray? = null; var a = ByteArray(n * n); var b = ByteArray(n * n); var pts = MagicTouch.interior(FloatArray(n * n)); val m = FloatArray(5)
        fun save(t: Long, q: FloatArray) { val r = ByteArray(o * o); for (y in 0 until o) for (x in 0 until o) r[y * o + x] = ((q[y * 2 * n + x * 2] + q[y * 2 * n + x * 2 + 1] + q[(y * 2 + 1) * n + x * 2] + q[(y * 2 + 1) * n + x * 2 + 1]) * 63.75f).toInt().toByte(); w.add(t, r) }
        try {
            val end = if (!s.video || !forward) at + 1 else to; val st = (1e6 / s.fps.coerceIn(10f, 30f)).toLong(); if (from < at) w.add(from, ByteArray(o * o))
            tap(p, if (s.video) at else 0, if (s.video) end else 1, st, n, n) { t, px ->
                val pv = prev; val heat: FloatArray
                if (pv == null) heat = plus else { gray(px, b); val bx = bounds(pv, n); if (!Native.motion(a, b, n, n, bx, m)) { m[0] = 1f; m[1] = 0f; m[2] = 0f; m[3] = 0f }; heat = FloatArray(n * n); for ((x, y) in pts) MagicTouch.dot(heat, m[0] * x - m[1] * y + m[2], m[1] * x + m[0] * y + m[3], 6f) }
                val q = net.run(px, heat); if (pv == null) { gray(px, b); for (i in q.indices) if (minus[i] > 0) q[i] = 0f else if (plus[i] > 0) q[i] = max(q[i], .9f) } else limit(q, pv, m, n)
                val area = q.count { it > .5f }; if (area < 40 && pv != null) { save(t, FloatArray(n * n)); return@tap false }
                save(t, q); prev = q; pts = MagicTouch.interior(q); val c = a; a = b; b = c; pts.isNotEmpty()
            }
            return w.finish().path
        } catch (e: Throwable) { w.abort(); throw e } finally { net.close() }
    }
    private fun bounds(m: FloatArray, n: Int): FloatArray { var x0 = n; var y0 = n; var x1 = 0; var y1 = 0; for (i in m.indices step 3) if (m[i] > .5f) { val x = i % n; val y = i / n; x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }; return floatArrayOf(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat()) }
    /** Rejects new regions that are far from where the object was, which stops the mask leaping to neighbours. */
    private fun limit(q: FloatArray, pv: FloatArray, m: FloatArray, n: Int) { val c = 16; val g = n / c; val near = BooleanArray(g * g); for (i in pv.indices step 5) if (pv[i] > .5f) { val x = ((m[0] * (i % n) - m[1] * (i / n) + m[2]) / c).toInt(); val y = ((m[1] * (i % n) + m[0] * (i / n) + m[3]) / c).toInt(); for (dy in -1..1) for (dx in -1..1) { val u = x + dx; val v = y + dy; if (u in 0 until g && v in 0 until g) near[v * g + u] = true } }; for (i in q.indices) if (!near[i / n / c * g + i % n / c]) q[i] = 0f }

    /** Faces in a still, as canvas fractions (x, y, size). */
    @Suppress("DEPRECATION") fun faces(b: Bitmap): List<FloatArray> { val w = b.width / 2 * 2; val c = Bitmap.createBitmap(b, 0, 0, w, b.height).copy(Bitmap.Config.RGB_565, false); val r = arrayOfNulls<android.media.FaceDetector.Face>(6); val n = android.media.FaceDetector(w, c.height, 6).findFaces(c, r); return (0 until n).mapNotNull { i -> val f = r[i] ?: return@mapNotNull null; val m = android.graphics.PointF(); f.getMidPoint(m); floatArrayOf(m.x / w, m.y / c.height, f.eyesDistance() * 3 / w) } }

    /** Pan keys that keep the subject in view when a clip fills a different aspect ratio. */
    fun reframe(p: Project, it: Item): Map<String, List<Key>>? {
        val s = it.src ?: return null; val seg = com.riyadm.vidkiln.engine.ai.Segmenter(ctx); val n = com.riyadm.vidkiln.engine.ai.Segmenter.N; val q = if (s.video) solo(s, it.trimIn, it.srcSpan) else Project(w = s.dw, h = s.dh, main = listOf(Item(kind = Kind.IMAGE, src = s, dur = SEC))); val pt = ArrayList<Triple<Long, Float, Float>>(); var lx = .5f; var ly = .5f
        try { tap(q, 0, if (s.video) it.srcSpan else 1, 400_000, n, n) { t, px -> val m = seg.person(px, "r", t); var a = 0f; var x = 0f; var y = 0f; for (i in m.indices step 3) { val v = (m[i].toInt() and 255) / 255f; if (v > .5f) { a += v; x += i % n * v; y += i / n * v } }; if (a > n * n / 3 * .01f) { lx = x / a / n; ly = y / a / n }; pt += Triple(t, lx, ly); true } } finally { seg.close() }
        if (pt.isEmpty()) return null; val sa = s.dw.toFloat() / s.dh; val oa = p.aspect; val vx = if (sa > oa) oa / sa else 1f; val vy = if (sa > oa) 1f else sa / oa
        fun plan(v: List<Float>, vis: Float): List<Float> { val r = v.indices.map { i -> v.subList(max(0, i - 3), min(v.size, i + 4)).average().toFloat() }; var c = r[0]; return r.map { x -> if (kotlin.math.abs(x - c) > vis * .12f) c += (x - c) * .55f; (c - .5f).coerceIn(-(1 - vis) / 2, (1 - vis) / 2) } }
        val kx = plan(pt.map { z -> z.second }, vx); val ky = plan(pt.map { z -> z.third }, vy); return mapOf("zx" to pt.mapIndexed { i, z -> Key(it.relTime(it.trimIn + z.first), kx[i], "inout") }, "zy" to pt.mapIndexed { i, z -> Key(it.relTime(it.trimIn + z.first), ky[i], "inout") })
    }

    /** Item-relative silent ranges. */
    fun silence(p: Project, id: String, thresholdDb: Float, minUs: Long, padUs: Long): List<LongRange> {
        val x = speechPcm(p, id); val win = 160; val th = Math.pow(10.0, thresholdDb / 20.0).toFloat(); val quiet = BooleanArray(x.size / win) { i -> var s = 0f; for (k in 0 until win) { val v = x[i * win + k]; s += v * v }; kotlin.math.sqrt(s / win) < th }; val out = ArrayList<LongRange>(); var i = 0
        while (i < quiet.size) { if (!quiet[i]) { i++; continue }; var j = i; while (j < quiet.size && (quiet[j] || (j + 3 < quiet.size && quiet[j + 1] && quiet[j + 2] && quiet[j + 3]))) j++; val a = i * 10_000L + if (i == 0) 0 else padUs; val b = j * 10_000L - if (j >= quiet.size) 0 else padUs; if (b - a >= minUs) out += a..b; i = j + 1 }
        return out
    }

    /** Beat times on the timeline for one item, plus tempo. */
    fun beats(it: Item, sensitivity: Float): Pair<List<Long>, Float> {
        val s = it.src ?: return emptyList<Long>() to 0f; val o = FloatArray((frames(it.srcSpan) / 2).toInt() + 2); var k = 0; AudioReader.scan(ctx, s.uri, it.trimIn, it.trimIn + it.srcSpan) { b, n -> check(); for (i in 0 until n / 2) if (k < o.size) o[k++] = (b[i * 4] + b[i * 4 + 1] + b[i * 4 + 2] + b[i * 4 + 3]) * .25f; progress(k.toFloat() / o.size); true }
        val r = Native.beats(o.copyOf(k), RATE / 2, sensitivity) ?: return emptyList<Long>() to 0f; return r.drop(1).map { q -> it.start + it.relTime(it.trimIn + (q * 1e6f).toLong()) }.filter { t -> t in it.start..it.end } to r[0]
    }

    /** Loudness of the whole mix at master volume 1, in LUFS. */
    fun loudness(p: Project): Float? { val q = p.copy(set = p.set.copy(autoVolume = false, master = 1f)); val m = Mixer(ctx); val l = com.riyadm.vidkiln.engine.audio.Loudness(); val b = FloatArray(4096); val total = frames(p.dur); var at = 0L; try { while (at < total) { check(); val n = min(2048L, total - at).toInt(); m.render(q, at, b, n); l.push(b, n); at += n; if (at % 65536 < 2048) progress(at.toFloat() / total) } } finally { m.release() }; return l.lufs() }

    fun styleImage(id: String): Bitmap = Images.load(ctx, "asset:styles/$id.webp", 512) ?: error("Missing style")
}
