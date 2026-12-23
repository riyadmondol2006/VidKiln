package com.riyadm.vidkiln.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import com.riyadm.vidkiln.engine.audio.Mixer
import com.riyadm.vidkiln.engine.audio.RATE
import com.riyadm.vidkiln.engine.audio.frames
import com.riyadm.vidkiln.engine.audio.micros
import com.riyadm.vidkiln.engine.gl.Egl
import com.riyadm.vidkiln.engine.gl.Gl
import com.riyadm.vidkiln.engine.gl.Hdr
import com.riyadm.vidkiln.engine.gl.Renderer
import com.riyadm.vidkiln.engine.gl.ShaderError
import com.riyadm.vidkiln.model.Project
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Live preview: one GL thread, one audio thread, the audio clock drives the picture. */
class Player(private val ctx: Context) {
    private val th = HandlerThread("vk-gl", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val h = Handler(th.looper)
    private var egl: Egl? = null; private var rd: Renderer? = null; private var win: EGLSurface? = null; private var sw = 0; private var sh = 0
    @Volatile private var project = Project(); @Volatile private var target = 0L; @Volatile private var seq = 0; private var drawn = -1
    @Volatile var quality = 720; @Volatile var useProxy = true
    val position = MutableStateFlow(0L); val playing = MutableStateFlow(false); val error = MutableStateFlow<String?>(null); val level = MutableStateFlow(0f)
    val missing = MutableStateFlow<Set<String>>(emptySet())
    val dropped = MutableStateFlow(0f)
    private var audio: AudioThread? = null
    @Volatile private var released = false

    /** Real HDR in the preview where project and screen have it. Off, HDR footage is shown converted to SDR, which is also what every other screen gets. */
    @Volatile var hdr = true; set(v) { field = v; draw() }
    /** What the engine is set up for now (0 SDR, 1 HLG, 2 PQ), what the screen offers, and the last project looked at. */
    private var mode = 0; private val screen by lazy { Hdr.screen(ctx) }; private var refused = false; private var seen: Project? = null; private var rich = false; private var proxied = false

    init { all += this; h.post { try { egl = Egl().also { it.current() }; rd = Renderer(ctx, true, 5) { draw() } } catch (e: Exception) { Log.e("VidKiln", "GL init", e); error.value = "This device could not start the video engine: ${e.message}" } } }

    private var shown: Surface? = null; @Volatile private var turn = 0
    fun setSurface(s: Surface, w: Int, h0: Int) { val n = ++turn
        h.post { val e = egl ?: return@post; if (n != turn) return@post; win?.let { e.current(); e.destroy(it) }; win = null; shown = null; if (!s.isValid) return@post
            shown = s; sw = w; sh = h0; win = open(e, s); if (win == null && mode != 0) { refused = true; runCatching { engine(0) }.onFailure { x -> error.value = x.message } }; paint(true) }
    }
    private fun open(e: Egl, s: Surface): EGLSurface? = runCatching { if (mode == 0) e.window(s) else e.window(s, mode).also { w -> if (!e.current(w)) { e.destroy(w); error("The HDR surface cannot be drawn on") } }  /* left alone it would keep the surface from every later window */ }.onFailure { x -> Log.e("VidKiln", "surface", x) }.getOrNull()
    /** Whether this project should be on screen in HDR. Preview copies are SDR, so a clip that plays from one keeps the whole preview SDR. */
    private fun wanted(p: Project): Boolean {
        if (!hdr || refused || shown == null || screen.isEmpty()) return false; fun copies(q: Project): Boolean = (q.main + q.layers).any { it.src?.let { s -> s.hdr && s.proxy != null } == true || it.group?.let(::copies) == true }
        if (p !== seen) { seen = p; rich = Hdr.inProject(p); proxied = rich && copies(p) }; return rich && !(useProxy && proxied)
    }
    /** Window, context and shaders all depend on the pixel format, so a change of [mode] starts them again. Anything the phone refuses falls back to SDR without a word. */
    private fun engine(to: Int) {
        val s = shown; runCatching { egl?.current(); rd?.release() }; rd = null; runCatching { win?.let { egl?.current(); egl?.destroy(it) } }; win = null; runCatching { egl?.release() }; egl = null; mode = to
        try { val e = Egl(deep = to != 0); egl = e; e.current(); check(to == 0 || e.shows(to)) { "No HDR surfaces in this format" }; val r = Renderer(ctx, true, 5) { draw() }; rd = r; if (to != 0) { r.hdr = true; check(r.hdr) { "No half-float drawing" } }; if (s != null && s.isValid) { win = open(e, s); check(win != null || to == 0) { "No HDR window" } } } catch (x: Exception) {
            if (to == 0) throw x; Log.w("VidKiln", "HDR preview $to: ${x.message}"); val next = screen.getOrNull(screen.indexOf(to) + 1); if (next == null) refused = true; engine(next ?: 0) }
    }
    /** Lets go of [s] before the system takes it away. A newer surface from another view is left alone. */
    fun dropSurface(s: Surface) { val d = java.util.concurrent.CountDownLatch(1); h.post { if (shown === s) { win?.let { egl?.current(); egl?.destroy(it) }; win = null; shown = null }; d.countDown() }; d.await(800, java.util.concurrent.TimeUnit.MILLISECONDS) }
    fun setProject(p: Project) { if (p === project) return; project = p; if (position.value > p.dur) { target = p.dur; position.value = p.dur }; if (!playing.value) draw() }
    fun draw() { if (released) return; seq++; h.removeCallbacks(paintJob); h.post(paintJob) }
    private val paintJob = Runnable { if (!playing.value) paint(true) }

    fun seek(t: Long) { val c = t.coerceIn(0, project.dur); target = c; position.value = c; if (playing.value) { audio?.jump(c) } else draw() }
    /** Shows another moment without moving the playhead, for trim previews. */
    fun peek(t: Long) { target = t.coerceIn(0, project.dur); draw() }
    fun toggle() = if (playing.value) pause() else play()
    fun play() {
        if (playing.value || project.dur <= 0) return; if (target >= project.dur - 20_000) target = 0; playing.value = true
        audio = try { AudioThread(target).also { it.start() } } catch (e: Exception) { Log.e("VidKiln", "audio output", e); playing.value = false; error.value = "This device could not open its sound output. Try again."; return }
        h.removeCallbacks(frame); h.post(frame)
    }
    fun pause() { if (!playing.value) return; playing.value = false; val t = audio?.halt() ?: target; audio = null; target = min(t, project.dur); position.value = target; draw() }

    private val frame = object : Runnable { private var ema = 0f
        override fun run() {
            if (!playing.value) return; val a = audio ?: return; val t = a.clock()
            if (t >= project.dur) { playing.value = false; a.halt(); audio = null; target = project.dur; position.value = target; paint(true); return }
            target = t; position.value = t; val t0 = System.nanoTime(); paint(false); val ms = (System.nanoTime() - t0) / 1e6f; ema += (ms - ema) * .1f; dropped.value = ema; h.postDelayed(this, if (win == null) 30 else 1)
        }
    }

    fun canvas(p: Project, limit: Int): Pair<Int, Int> { val k = min(1f, limit.toFloat() / min(p.w, p.h)); return ((p.w * k / 2).roundToInt() * 2).coerceAtLeast(16) to ((p.h * k / 2).roundToInt() * 2).coerceAtLeast(16) }

    private fun paint(exact: Boolean) {
        val at = seq; val need = win != null && egl != null && wanted(project) != (mode != 0); if (need) runCatching { engine(if (mode == 0) screen[0] else 0) }.onFailure { x -> Log.e("VidKiln", "GL restart", x); error.value = "This device could not start the video engine: ${x.message}" }
        val e = egl ?: return; val r = rd ?: return; val w = win ?: return
        try {
            if (!e.current(w)) return; r.hdr = mode != 0; r.useProxy = useProxy; r.cancel = { exact && seq != at }
            val p = project; val (cw, ch) = canvas(p, min(quality, max(sw, sh))); val f = r.render(p, target.coerceIn(0, max(0, p.dur - 1)), cw, ch, exact)
            if (mode != 0) r.presentHdr(f, sw, sh, mode, true) else r.present(f, sw, sh, false); r.pool.put(f); e.swap(w); drawn = at; if (r.broken != missing.value) missing.value = r.broken.toSet(); if (error.value != null) error.value = null
        } catch (x: Exception) { Log.e("VidKiln", "preview", x); runCatching { e.current() }; if (mode != 0 && x is ShaderError) { refused = true; draw() } else error.value = x.message }  // too much for this GPU in HDR, so the next frame is SDR
    }

    /** Renders a still at any size, off screen, without disturbing the preview. */
    suspend fun still(p: Project, t: Long, limit: Int): Bitmap? {
        val d = CompletableDeferred<Bitmap?>()
        val ok = h.post { d.complete(runCatching { val e = egl!!; val r = rd!!; e.current(); r.hdr = false; r.cancel = { false }; r.useProxy = false; val (w, hh) = canvas(p, limit); val f = r.render(p, t, w, hh, true); val b = grab(f.w, f.h) { Gl.read(f, it) }; r.pool.put(f); r.useProxy = useProxy; b }.onFailure { Log.e("VidKiln", "still", it) }.getOrNull()); if (!playing.value) paint(true) }
        if (!ok) d.complete(null); return d.await()
    }
    suspend fun <T> withRenderer(f: (Renderer) -> T): T? { val d = CompletableDeferred<T?>(); if (!h.post { d.complete(runCatching { egl!!.current(); rd!!.hdr = false; f(rd!!) }.getOrNull()) }) d.complete(null); return d.await() }
    fun release() { released = true; pause(); h.post { rd?.release(); win?.let { egl?.destroy(it) }; egl?.release(); egl = null; rd = null; th.quitSafely() } }

    private inner class AudioThread(from: Long) : Thread("vk-audio") {
        private val mix = Mixer(ctx); @Volatile private var run = true; @Volatile private var base = from; @Volatile private var jumpTo = -1L; @Volatile private var started = false; private val lock = Any()
        private val chunk = 1024
        private val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(max(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT), RATE / 6 * 8)).setTransferMode(AudioTrack.MODE_STREAM).build()
        private val ts = AudioTimestamp()
        fun jump(t: Long) { jumpTo = t }
        /** Never runs backwards: the first real timestamp is behind the estimate used until then, and stepping back would make every decoder seek. */
        fun clock(): Long = synchronized(lock) {
            if (jumpTo >= 0) return jumpTo; if (!started) return base
            val played = runCatching { if (track.getTimestamp(ts) && ts.framePosition > 0) ts.framePosition + (System.nanoTime() - ts.nanoTime) * RATE / 1_000_000_000L else (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) }.getOrDefault(0L)
            latest = max(latest, base + micros(max(0, played))); return latest
        }
        private var latest = from
        fun halt(): Long { val t = clock(); run = false; runCatching { track.pause() }; interrupt(); return t }
        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO); val b = FloatArray(chunk * 2); var at = frames(base); var primed = 0
            try {
                while (run) {
                    val j = jumpTo; if (j >= 0) synchronized(lock) { track.pause(); track.flush(); base = j; latest = j; at = frames(j); primed = 0; started = false; jumpTo = -1 }
                    try { mix.render(project, at, b, chunk) } catch (e: InterruptedException) { throw e } catch (e: Exception) { Log.e("VidKiln", "sound", e); b.fill(0f); mix.release() }; level.value = mix.level; var o = 0
                    while (run && o < b.size && jumpTo < 0) { val n = track.write(b, o, b.size - o, AudioTrack.WRITE_NON_BLOCKING); if (n < 0) break; o += n; primed += n / 2; if (!started && (n == 0 || primed >= RATE / 8)) synchronized(lock) { track.play(); started = true }; if (o < b.size) sleep(4) }
                    at += chunk
                }
            } catch (_: InterruptedException) { } catch (e: Exception) { Log.e("VidKiln", "audio", e) } finally { runCatching { track.stop() }; track.release(); mix.release(); level.value = 0f }
        }
    }
    companion object {
        private val all = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap<Player, Boolean>()))
        /** Paused previews give their decoders back before an export, which needs them more. The next drawn frame opens them again. */
        fun rest() { for (p in synchronized(all) { all.toList() }) p.h.post { if (!p.playing.value) { p.egl?.current(); p.rd?.sources?.release() } } }
        fun grab(w: Int, h: Int, read: (ByteBuffer) -> Unit): Bitmap { val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); read(b); return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(b) } }
    }
}
