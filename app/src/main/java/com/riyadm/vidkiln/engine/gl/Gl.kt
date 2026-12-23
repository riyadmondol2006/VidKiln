package com.riyadm.vidkiln.engine.gl

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** EGL display, ES 3 context and surfaces for one render thread. With [deep] windows have 10 bits per colour, for HDR; a context and its windows must share one pixel format, so it is chosen here. */
class Egl(share: EGLContext? = null, val deep: Boolean = false) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY).also { check(it != EGL14.EGL_NO_DISPLAY) { "No EGL display" }; val v = IntArray(2); check(EGL14.eglInitialize(it, v, 0, v, 1)) { "eglInitialize failed" } }
    private val config: EGLConfig = pick(true) ?: pick(false) ?: error("No EGL config")
    val context: EGLContext = EGL14.eglCreateContext(display, config, share ?: EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0).also { check(it != EGL14.EGL_NO_CONTEXT) { "OpenGL ES 3 is not available" } }
    private val idle: EGLSurface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)

    private fun pick(recordable: Boolean): EGLConfig? {
        val n8 = if (deep) 10 else 8; val a = intArrayOf(EGL14.EGL_RED_SIZE, n8, EGL14.EGL_GREEN_SIZE, n8, EGL14.EGL_BLUE_SIZE, n8, EGL14.EGL_ALPHA_SIZE, if (deep) 2 else 8, EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, if (recordable) 0x3142 else EGL14.EGL_NONE, 1, EGL14.EGL_NONE)
        val c = arrayOfNulls<EGLConfig>(if (deep) 32 else 1); val n = IntArray(1)
        if (deep) { val v = IntArray(1); return if (EGL14.eglChooseConfig(display, a, 0, c, 0, c.size, n, 0)) c.take(n[0]).firstOrNull { EGL14.eglGetConfigAttrib(display, it, EGL14.EGL_RED_SIZE, v, 0) && v[0] == 10 } else null }  // deeper formats sort first
        return if (EGL14.eglChooseConfig(display, a, 0, c, 0, 1, n, 0) && n[0] > 0) c[0] else null
    }
    fun window(surface: Any): EGLSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0).also { check(it != null && it != EGL14.EGL_NO_SURFACE) { "Could not create window surface" } }
    /** A window whose pixels the system reads as HLG (1) or PQ (2). Not for encoders: there the tag overrides the video settings and the file ends up in full range. */
    fun window(surface: Any, tone: Int): EGLSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(0x309D, if (tone == 1) 0x3540 else 0x3340, EGL14.EGL_NONE), 0).also { check(it != null && it != EGL14.EGL_NO_SURFACE) { "Could not create an HDR window surface" } }
    fun shows(tone: Int) = (if (tone == 1) "EGL_EXT_gl_colorspace_bt2020_hlg" else "EGL_EXT_gl_colorspace_bt2020_pq") in EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty()
    fun current(s: EGLSurface = idle): Boolean = EGL14.eglMakeCurrent(display, s, s, context)
    fun swap(s: EGLSurface): Boolean = EGL14.eglSwapBuffers(display, s)
    fun stamp(s: EGLSurface, ns: Long) { EGLExt.eglPresentationTimeANDROID(display, s, ns) }
    fun destroy(s: EGLSurface) { EGL14.eglDestroySurface(display, s) }
    fun size(s: EGLSurface): Pair<Int, Int> { val v = IntArray(2); EGL14.eglQuerySurface(display, s, EGL14.EGL_WIDTH, v, 0); EGL14.eglQuerySurface(display, s, EGL14.EGL_HEIGHT, v, 1); return v[0] to v[1] }
    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, idle); EGL14.eglDestroyContext(display, context); EGL14.eglReleaseThread()
    }
}

class Program(vs: String, fs: String) {
    val id: Int = glCreateProgram()
    private val locs = HashMap<String, Int>()
    /** Active length of each array uniform. Compilers may drop unused tail elements, and longer uploads are then an error. */
    private val sizes = HashMap<String, Int>()
    init {
        val a = compile(GL_VERTEX_SHADER, vs); val b = compile(GL_FRAGMENT_SHADER, fs)
        glAttachShader(id, a); glAttachShader(id, b); glBindAttribLocation(id, 0, "aUv"); glLinkProgram(id)
        val ok = IntArray(1); glGetProgramiv(id, GL_LINK_STATUS, ok, 0)
        glDeleteShader(a); glDeleteShader(b)
        if (ok[0] == 0) { val l = glGetProgramInfoLog(id); glDeleteProgram(id); throw ShaderError("link: $l") }
        val n = IntArray(1); glGetProgramiv(id, GL_ACTIVE_UNIFORMS, n, 0); val sz = IntArray(1); val ty = IntArray(1); for (i in 0 until n[0]) { val u = glGetActiveUniform(id, i, sz, 0, ty, 0); sizes[u.substringBefore('[')] = sz[0] }
    }
    private fun compile(type: Int, src: String): Int {
        val s = glCreateShader(type); glShaderSource(s, src); glCompileShader(s); val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { val l = glGetShaderInfoLog(s); glDeleteShader(s); throw ShaderError("compile: $l") }
        return s
    }
    var name = ""
    fun use(): Program { glUseProgram(id); if (Gl.debug) { Gl.check("before $name"); Gl.current = this }; return this }
    fun loc(n: String) = locs.getOrPut(n) { glGetUniformLocation(id, n) }
    fun f(n: String, v: Float) = apply { val l = loc(n); if (l >= 0) glUniform1f(l, v) }
    fun f(n: String, a: Float, b: Float) = apply { val l = loc(n); if (l >= 0) glUniform2f(l, a, b) }
    fun f(n: String, a: Float, b: Float, c: Float) = apply { val l = loc(n); if (l >= 0) glUniform3f(l, a, b, c) }
    fun f(n: String, a: Float, b: Float, c: Float, d: Float) = apply { val l = loc(n); if (l >= 0) glUniform4f(l, a, b, c, d) }
    fun fv(n: String, v: FloatArray) = apply { val l = loc(n); if (l >= 0) glUniform1fv(l, minOf(v.size, sizes[n] ?: 1), v, 0) }
    fun v4(n: String, v: FloatArray) = apply { val l = loc(n); if (l >= 0) glUniform4fv(l, minOf(v.size / 4, sizes[n] ?: 1), v, 0) }
    fun v3(n: String, v: FloatArray) = apply { val l = loc(n); if (l >= 0) glUniform3fv(l, minOf(v.size / 3, sizes[n] ?: 1), v, 0) }
    fun i(n: String, v: Int) = apply { val l = loc(n); if (l >= 0) glUniform1i(l, v) }
    fun m4(n: String, v: FloatArray) = apply { val l = loc(n); if (l >= 0) glUniformMatrix4fv(l, 1, false, v, 0) }
    fun color(n: String, argb: Int) = f(n, (argb shr 16 and 255) / 255f, (argb shr 8 and 255) / 255f, (argb and 255) / 255f, (argb ushr 24) / 255f)
    fun tex(n: String, unit: Int, id: Int, target: Int = GL_TEXTURE_2D) = apply { val l = loc(n); if (l >= 0) { glActiveTexture(GL_TEXTURE0 + unit); glBindTexture(target, id); glUniform1i(l, unit); if (Gl.debug) Gl.check("$name.$n = texture $id") } }
    fun delete() = glDeleteProgram(id)
}
class ShaderError(m: String) : RuntimeException(m)

/** Texture-backed framebuffer. Row 0 is the top of the picture everywhere in the engine. */
class Fbo(val w: Int, val h: Int, val half: Boolean) {
    val tex: Int; private val fb: Int
    init {
        val a = IntArray(1); glGenTextures(1, a, 0); tex = a[0]; glActiveTexture(Gl.SPARE); glBindTexture(GL_TEXTURE_2D, tex)
        glTexImage2D(GL_TEXTURE_2D, 0, if (half) GL_RGBA16F else GL_RGBA8, w, h, 0, GL_RGBA, if (half) GL_HALF_FLOAT else GL_UNSIGNED_BYTE, null); Gl.clampLinear(GL_TEXTURE_2D)
        glGenFramebuffers(1, a, 0); fb = a[0]; glBindFramebuffer(GL_FRAMEBUFFER, fb); glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) { delete(); throw ShaderError("This phone ran out of graphics memory at $w x $h. Try a smaller size.") }
    }
    fun bind() { glBindFramebuffer(GL_FRAMEBUFFER, fb); glViewport(0, 0, w, h) }
    fun clear(r: Float = 0f, g: Float = 0f, b: Float = 0f, a: Float = 0f) { bind(); glClearColor(r, g, b, a); glClear(GL_COLOR_BUFFER_BIT) }
    /** Keeps the picture as an ordinary texture that the caller owns. */
    fun detach(): Int { glDeleteFramebuffers(1, intArrayOf(fb), 0); return tex }
    fun delete() { glDeleteFramebuffers(1, intArrayOf(fb), 0); glDeleteTextures(1, intArrayOf(tex), 0) }
}

class FboPool(var half: Boolean = false) {
    private val free = ArrayList<Fbo>(); private val lent = ArrayList<Fbo>()
    fun get(w: Int, h: Int): Fbo {
        val i = free.indexOfFirst { it.w == w && it.h == h && it.half == half }
        val f = if (i >= 0) free.removeAt(i) else try { Fbo(w, h, half) } catch (e: ShaderError) { if (free.isEmpty()) throw e; clear(); Fbo(w, h, half) }
        lent += f; return f
    }
    fun put(f: Fbo?) { if (f == null) return; check(free.none { it === f }) { "Framebuffer returned twice" }; lent.remove(f); free += f; if (free.size > 14) free.removeAt(0).delete() }
    /** After a failed frame: deletes everything that was handed out and never came back, except [keep]. */
    fun reclaim(keep: List<Fbo>) { lent.filter { it !in keep }.forEach { it.delete() }; lent.retainAll(keep) }
    fun clear() { free.forEach { it.delete() }; free.clear() }
}

object Gl {
    private var quad = 0
    const val OES = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
    /** Unit used only for uploads, so creating a texture never disturbs ones already bound for a draw. */
    const val SPARE = GL_TEXTURE15
    /** Tests switch this on to pin a GL error to the draw that caused it. */
    var debug = false
    var current: Program? = null

    fun clampLinear(target: Int) {
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }
    private val verts = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }

    /** Draws the unit quad; the vertex shader turns aUv into a position. */
    fun draw() { glBindBuffer(GL_ARRAY_BUFFER, 0); glEnableVertexAttribArray(0); verts.position(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, verts); glDrawArrays(GL_TRIANGLE_STRIP, 0, 4); if (debug) check("draw " + (current?.name ?: "?")) }

    fun oes(): Int { val a = IntArray(1); glGenTextures(1, a, 0); glActiveTexture(SPARE); glBindTexture(OES, a[0]); clampLinear(OES); return a[0] }
    fun upload(b: Bitmap, reuse: Int = 0, mip: Boolean = false): Int {
        val id = if (reuse != 0) reuse else IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glActiveTexture(Gl.SPARE); glBindTexture(GL_TEXTURE_2D, id); GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0); clampLinear(GL_TEXTURE_2D)
        if (mip) { glGenerateMipmap(GL_TEXTURE_2D); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR) }
        return id
    }
    fun r8(w: Int, h: Int, data: ByteArray, reuse: Int = 0): Int {
        val id = if (reuse != 0) reuse else IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glActiveTexture(Gl.SPARE); glBindTexture(GL_TEXTURE_2D, id); glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, w, h, 0, GL_RED, GL_UNSIGNED_BYTE, ByteBuffer.wrap(data)); glPixelStorei(GL_UNPACK_ALIGNMENT, 4); clampLinear(GL_TEXTURE_2D); return id
    }
    fun r16f(w: Int, h: Int, data: FloatArray): Int {
        val a = IntArray(1); glGenTextures(1, a, 0); glActiveTexture(Gl.SPARE); glBindTexture(GL_TEXTURE_2D, a[0]); val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(data); b.position(0)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R16F, w, h, 0, GL_RED, GL_FLOAT, b); clampLinear(GL_TEXTURE_2D); return a[0]
    }
    fun rgba(w: Int, h: Int, data: ByteArray, reuse: Int = 0): Int {
        val id = if (reuse != 0) reuse else IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glActiveTexture(Gl.SPARE); glBindTexture(GL_TEXTURE_2D, id); glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, ByteBuffer.wrap(data)); clampLinear(GL_TEXTURE_2D); return id
    }
    fun rgba16f(w: Int, h: Int, data: FloatArray, reuse: Int = 0): Int {
        val id = if (reuse != 0) reuse else IntArray(1).also { glGenTextures(1, it, 0) }[0]; val b = ByteBuffer.allocateDirect(w * h * 16).order(ByteOrder.nativeOrder()).asFloatBuffer().put(data); b.position(0)
        glActiveTexture(Gl.SPARE); glBindTexture(GL_TEXTURE_2D, id); glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, w, h, 0, GL_RGBA, GL_FLOAT, b); clampLinear(GL_TEXTURE_2D); return id
    }
    fun cube(n: Int, rgb: ByteArray): Int {
        val a = IntArray(1); glGenTextures(1, a, 0); glActiveTexture(Gl.SPARE); glBindTexture(GL_TEXTURE_3D, a[0]); glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage3D(GL_TEXTURE_3D, 0, GL_RGB8, n, n, n, 0, GL_RGB, GL_UNSIGNED_BYTE, ByteBuffer.wrap(rgb)); glPixelStorei(GL_UNPACK_ALIGNMENT, 4); clampLinear(GL_TEXTURE_3D); glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE); return a[0]
    }
    fun delTex(vararg t: Int) { if (t.any { it != 0 }) glDeleteTextures(t.size, t, 0) }
    fun read(f: Fbo, buf: ByteBuffer) { f.bind(); buf.position(0); glReadPixels(0, 0, f.w, f.h, GL_RGBA, GL_UNSIGNED_BYTE, buf); buf.position(0) }
    /** Reads a half-float picture as it is, four floats per pixel. */
    fun readF(f: Fbo): FloatArray { val b = ByteBuffer.allocateDirect(f.w * f.h * 16).order(ByteOrder.nativeOrder()); f.bind(); glReadPixels(0, 0, f.w, f.h, GL_RGBA, GL_FLOAT, b); return FloatArray(f.w * f.h * 4).also { b.asFloatBuffer().get(it) } }
    fun mip(id: Int) { glActiveTexture(SPARE); glBindTexture(GL_TEXTURE_2D, id); glGenerateMipmap(GL_TEXTURE_2D); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR) }
    fun check(where: String) { val e = glGetError(); if (e != 0) throw ShaderError("GL error 0x${e.toString(16)} at $where") }
}

/** Reads frames back a little after they were drawn, so neither side waits for the other. [bytes] is the size of one picture, [type] GL_UNSIGNED_BYTE or GL_FLOAT. */
class Readback(private val bytes: Int, private val type: Int, private val depth: Int = 2) {
    private val free = ArrayDeque<Int>(); private val busy = ArrayDeque<Pair<Int, Int>>()
    val full get() = busy.size >= depth
    fun push(f: Fbo, tag: Int) {
        val id = free.removeFirstOrNull() ?: IntArray(1).also { glGenBuffers(1, it, 0) }[0].also { glBindBuffer(GL_PIXEL_PACK_BUFFER, it); glBufferData(GL_PIXEL_PACK_BUFFER, bytes, null, GL_STREAM_READ) }
        f.bind(); glBindBuffer(GL_PIXEL_PACK_BUFFER, id); glReadPixels(0, 0, f.w, f.h, GL_RGBA, type, 0); glBindBuffer(GL_PIXEL_PACK_BUFFER, 0); busy += id to tag
    }
    /** Hands the oldest picture and its tag to [use]. False when none is left. */
    fun take(use: (Int, ByteBuffer) -> Unit): Boolean {
        val (id, tag) = busy.removeFirstOrNull() ?: return false; glBindBuffer(GL_PIXEL_PACK_BUFFER, id)
        try { val b = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, bytes, GL_MAP_READ_BIT) as? ByteBuffer ?: throw ShaderError("A finished frame could not be read back"); use(tag, b.order(ByteOrder.nativeOrder())) } finally { glUnmapBuffer(GL_PIXEL_PACK_BUFFER); glBindBuffer(GL_PIXEL_PACK_BUFFER, 0); free += id }
        return true
    }
    fun release() { val l = free + busy.map { it.first }; if (l.isNotEmpty()) glDeleteBuffers(l.size, l.toIntArray(), 0); free.clear(); busy.clear() }
}
