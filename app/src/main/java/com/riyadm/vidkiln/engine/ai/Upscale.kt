package com.riyadm.vidkiln.engine.ai

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Runs one of the upscaling networks on tiles of [w] x [h] brightness values. The answer holds four signed corrections for each pixel, one for every quarter of it, in steps of [scale]. */
class UpscaleNet(c: Context, name: String, w: Int, h: Int) {
    private val net = model(c, name, Runtime.getRuntime().availableProcessors().coerceIn(2, 6)); private val inp: ByteBuffer; private val out: ByteBuffer
    val scale: Float; val zero: Int
    init { net.resizeInput(0, intArrayOf(1, h, w, 1)); net.allocateTensors(); val q = net.getOutputTensor(0).quantizationParams(); scale = q.scale; zero = q.zeroPoint; inp = ByteBuffer.allocateDirect(w * h).order(ByteOrder.nativeOrder()); out = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()) }
    fun run(luma: ByteArray, res: ByteArray) { inp.rewind(); for (v in luma) inp.put((v - 128).toByte()); inp.rewind(); out.rewind(); net.run(inp, out); out.rewind(); out.get(res) }
    fun close() = net.close()
    companion object { const val CLIP = "upscale_clip.tflite"; const val PHOTO = "upscale_photo.tflite"; /** Pixels each network looks past the edge of its answer, rounded up. */ const val MARGIN = 12 }
}

/**
 * Cuts a [w] x [h] picture into equal tiles. Each tile sees [margin] pixels more on every side than it answers for; that is at least as far as the network can look,
 * so the pieces are exactly what one run over the whole picture would give, and no seam can show.
 */
class Tiles(val w: Int, val h: Int, private val margin: Int = UpscaleNet.MARGIN, limit: Int = 480) {
    private val nx = (w + limit - 1) / limit; private val ny = (h + limit - 1) / limit; private val cw = (w + nx - 1) / nx; private val ch = (h + ny - 1) / ny
    val tw = cw + margin * 2; val th = ch + margin * 2; val count = nx * ny; private val a = ByteArray(tw * th); private val r = ByteArray(tw * th * 4)
    /** Fills [res], four values per pixel, from [luma]. [step] is told how many tiles are done. */
    fun run(luma: ByteArray, res: ByteArray, net: (ByteArray, ByteArray) -> Unit, step: (Int) -> Unit = {}) {
        for (n in 0 until count) {
            val x0 = n % nx * cw; val y0 = n / nx * ch
            for (y in 0 until th) { val s = (y0 + y - margin).coerceIn(0, h - 1) * w; val from = x0 - margin; val o = y * tw; val l = (-from).coerceIn(0, tw); val e = (w - from).coerceIn(l, tw); a.fill(luma[s], o, o + l); if (e > l) System.arraycopy(luma, s + from + l, a, o + l, e - l); a.fill(luma[s + w - 1], o + e, o + tw) }
            net(a, r); val cx = min(cw, w - x0); if (cx > 0) for (y in 0 until min(ch, h - y0)) System.arraycopy(r, ((y + margin) * tw + margin) * 4, res, ((y0 + y) * w + x0) * 4, cx * 4)
            step(n + 1)
        }
    }
}

/** The part of upscaling that is not learned: smooth enlargement to twice the size, to which the network's corrections are added. */
object Upscale {
    /** Weights of a cubic at three quarters of the way between two pixels; read backwards they are those at one quarter. */
    private val Q = floatArrayOf(-.10546875f, .87890625f, .26171875f, -.03515625f)
    /** Texture a is the picture, b the corrections as signed bytes. k is the size of a step and z its zero. */
    const val FRAG = """uniform sampler2D a,b; uniform float k,z; vec4 wt(int f){ return f==1?vec4(-0.10546875,0.87890625,0.26171875,-0.03515625):vec4(-0.03515625,0.26171875,0.87890625,-0.10546875); }
void main(){ ivec2 g=ivec2(gl_FragCoord.xy),f=g&1,p=(g+1)/2-2,m=textureSize(a,0)-1; vec4 u=wt(f.x),v=wt(f.y); vec3 s=vec3(0.0);
for(int y=0;y<4;y++) for(int x=0;x<4;x++) s+=texelFetch(a,clamp(p+ivec2(x,y),ivec2(0),m),0).rgb*u[x]*v[y];
vec4 r=texelFetch(b,g/2,0); float q=f.y==0?(f.x==0?r.r:r.g):(f.x==0?r.b:r.a); q=floor(q*255.0+0.5); if(q>127.5) q-=256.0; o=vec4(clamp(s+(q-z)*k,0.0,1.0),1.0); }"""
    fun luma(argb: IntArray, n: Int, o: ByteArray) { for (i in 0 until n) { val c = argb[i]; o[i] = (((c shr 16 and 255) * 54 + (c shr 8 and 255) * 183 + (c and 255) * 19 + 128) shr 8).toByte() } }
    fun luma(rgba: ByteBuffer, n: Int, o: ByteArray) { rgba.rewind(); for (i in 0 until n) { val r = rgba.get().toInt() and 255; val g = rgba.get().toInt() and 255; val b = rgba.get().toInt() and 255; rgba.get(); o[i] = ((r * 54 + g * 183 + b * 19 + 128) shr 8).toByte() } }

    /** Enlarges a still and hands out its rows from the top. Transparency and colour are enlarged together, so the hidden colour of clear pixels never shows. */
    fun rows(px: IntArray, w: Int, h: Int, res: ByteArray, k: Float, z: Int, out: (Int, IntArray) -> Unit) {
        val wide = Array(4) { FloatArray(w * 8) }; val holds = IntArray(4) { -1 }; val o = IntArray(w * 2); val one = FloatArray(w * 4)
        fun row(y: Int): FloatArray {
            val t = wide[y and 3]; if (holds[y and 3] == y) return t; holds[y and 3] = y
            for (x in 0 until w) { val c = px[y * w + x]; val a = c ushr 24; val g = a / 255f; one[x * 4] = a.toFloat(); one[x * 4 + 1] = (c shr 16 and 255) * g; one[x * 4 + 2] = (c shr 8 and 255) * g; one[x * 4 + 3] = (c and 255) * g }
            for (x in 0 until w) { val a = max(0, x - 2) * 4; val b = max(0, x - 1) * 4; val c = x * 4; val d = min(w - 1, x + 1) * 4; val e = min(w - 1, x + 2) * 4; for (i in 0..3) { t[x * 8 + i] = one[a + i] * Q[3] + one[b + i] * Q[2] + one[c + i] * Q[1] + one[d + i] * Q[0]; t[x * 8 + 4 + i] = one[b + i] * Q[0] + one[c + i] * Q[1] + one[d + i] * Q[2] + one[e + i] * Q[3] } }
            return t
        }
        for (y in 0 until h) for (fy in 0..1) {
            val r = Array(4) { row((y + fy - 2 + it).coerceIn(0, h - 1)) }; val q = FloatArray(4) { if (fy == 1) Q[it] else Q[3 - it] }
            for (x in 0 until w * 2) {
                fun mix(i: Int): Float { val j = x * 4 + i; return r[0][j] * q[0] + r[1][j] * q[1] + r[2][j] * q[2] + r[3][j] * q[3] }
                val a = mix(0).roundToInt().coerceIn(0, 255); if (a == 0) { o[x] = 0; continue }; val g = 255f / a; val d = (res[(y * w + x / 2) * 4 + fy * 2 + (x and 1)] - z) * k * 255
                fun put(i: Int) = (mix(i) * g + d).roundToInt().coerceIn(0, 255)
                o[x] = (a shl 24) or (put(1) shl 16) or (put(2) shl 8) or put(3)
            }
            out(y * 2 + fy, o)
        }
    }
}
