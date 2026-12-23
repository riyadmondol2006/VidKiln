package com.riyadm.vidkiln.engine.gl

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES30
import android.os.Build
import android.util.Log
import android.view.Display
import com.riyadm.vidkiln.engine.media.Mp4Hdr
import com.riyadm.vidkiln.engine.media.open
import com.riyadm.vidkiln.engine.media.tone
import com.riyadm.vidkiln.engine.media.track
import com.riyadm.vidkiln.export.Encoders
import com.riyadm.vidkiln.export.ExportSpec
import com.riyadm.vidkiln.model.Project
import kotlin.math.abs

/**
 * HDR in one place: what a project holds, what this phone can save, what its screen can show.
 *
 * How it works. With [Renderer.hdr] off nothing here is used: the shaders are the same text as ever, and HDR footage becomes SDR while it is read ([Shaders.COLOR], a BT.2390 roll-off that keeps hue).
 * With it on, every shader is compiled again with HDR defined and all pictures are half-float in one working signal: gamma 2.2, BT.709 primaries, 1.0 = SDR white = 203 nits (BT.2408),
 * highlights up to 5.88 (10,000 nits), negative numbers for colours outside BT.709. SDR content has the same numbers as in an SDR project, so filters, blending and anti-aliased edges look the same;
 * linear or HLG numbers would change all of them. Stage by stage:
 * - Reading: HLG gets the 1000 nit display curve, PQ is taken as it is, both are converted to BT.709 primaries without clipping. SDR video, photos, text, stickers, titles and colours stay as they are. Ultra HDR photos get their map.
 * - Exposure, contrast, temperature, saturation, lift, gamma, fade: the same formulas without a ceiling. Looks, HSL and curves see a pixel scaled down until its brightest channel is SDR white; the result is scaled back up.
 * - Chroma key: compares the scaled-down colour, so bright and dark parts of a green screen match alike. Sharpening fades out towards SDR white as it always did, so highlights get none.
 * - Effects and transitions: moving, blurring and scaling keep highlights. Added light (flash, flares, snow, bloom) goes up to SDR white and never darkens what is brighter. Recolouring keeps each pixel's brightness.
 * - Blend modes: darkening ones and averages use real values, lightening ones add light up to SDR white, contrast and colour ones keep the brightness of the picture below.
 * - An item made of SDR content can never pass SDR white, whatever its exposure; HDR items, groups with HDR in them and adjustment layers can.
 * - Writing: BT.2020 with HLG (rolled off above 1000 nits) or PQ, 10 bits with a trace of noise against banding.
 */
object Hdr {
    const val HLG = "hlg"; const val PQ = "pq"
    /** The number shaders, decoders and [Renderer.presentHdr] use for a format. */
    fun tone(id: String) = when (id) { HLG -> 1; PQ -> 2; else -> 0 }

    /** One way to save HDR: [id] is [HLG] or [PQ], [short] the largest short side for the project's shape. Without [hw] it works, slowly. */
    data class Format(val id: String, val codec: String, val short: Int, val hw: Boolean) { val label get() = if (id == HLG) "HLG" else "HDR10" }
    /** An encoder and how frames reach it: over a 10-bit surface, or as P010 pictures in memory. */
    class Way(val codec: String, val info: MediaCodecInfo, val profile: Int, val surface: Boolean)

    /** True when anything visible in the project, also inside groups, was recorded in HDR. */
    fun inProject(p: Project): Boolean = (p.main + p.layers).any { !it.hidden && (it.src?.hdr == true || it.group?.let(::inProject) == true) }

    /** What this phone can save in HDR for a project of this shape, the best choice first. Empty when it has no 10-bit encoder. */
    fun formats(p: Project): List<Format> = listOf("hevc", "av1").flatMap { c -> listOf(HLG, PQ).mapNotNull { id ->
        val all = ways(id, c).filter { it.codec == c }; val hw = all.any { Encoders.hw(it.info) }; val use = all.filter { Encoders.hw(it.info) == hw }
        ExportSpec.sizes.lastOrNull { s -> val (w, h) = ExportSpec(short = s).size(p); use.any { fits(it, w, h) } }?.let { Format(id, c, it, hw) }
    } }.sortedBy { if (it.hw) 0 else 1 }
    private fun fits(w: Way, x: Int, y: Int) = runCatching { val v = w.info.getCapabilitiesForType(Encoders.mimes[w.codec]).videoCapabilities!!; v.isSizeSupported(x, y) || x < y && v.isSizeSupported(y, x) }.getOrDefault(false)

    /** Encoders for [id] in the order to try them: hardware first, then [codec], then surface before memory. Software encoders read surfaces in 8 bits, so they always get P010. */
    fun ways(id: String, codec: String = "hevc"): List<Way> = if (Build.VERSION.SDK_INT < 29) emptyList() else listOf("hevc", "av1").filter { it != "av1" || Build.VERSION.SDK_INT >= 34 }.sortedBy { if (it == codec) 0 else 1 }.flatMap { c -> Encoders.list(c).filter { !it.isAlias }.flatMap { i ->
        val cap = runCatching { i.getCapabilitiesForType(Encoders.mimes[c]) }.getOrNull(); val pr = cap?.let { profile(c, id, it) }; if (cap == null || pr == null) emptyList() else buildList {
            if (Encoders.hw(i) && (RGB10 in cap.colorFormats || cap.isFeatureSupported("hdr-editing") || id == HLG && cap.isFeatureSupported("hlg-editing"))) add(Way(c, i, pr, true)); if (MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010 in cap.colorFormats) add(Way(c, i, pr, false)) }
    } }.sortedBy { if (Encoders.hw(it.info)) 0 else 1 }
    /**
     * Some phones turn a 10-bit surface into video with every number a little too small (by 1020/1024 on the Pixel 6), which tints white. A few grey frames, saved and read back once per phone, show by how much.
     * 1 when the numbers are exact or cannot be checked.
     */
    fun skew(c: Context, y: Way): Float {
        val p = c.getSharedPreferences("vidkiln", Context.MODE_PRIVATE); val key = "skew.${y.info.name}.${Build.FINGERPRINT.hashCode()}"; if (p.contains(key)) return p.getFloat(key, 1f)
        val k = try { measure(y) } catch (e: Exception) { Log.w("VidKiln", "surface check of ${y.info.name}", e); 1f }; Log.i("VidKiln", "surface numbers of ${y.info.name} are off by $k"); p.edit().putFloat(key, k).apply(); return k
    }
    private fun measure(y: Way): Float {
        val mime = Encoders.mimes.getValue(y.codec); val w = 320; val h = 192; val f = MediaFormat.createVideoFormat(mime, w, h); f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); f.setInteger(MediaFormat.KEY_FRAME_RATE, 30); f.setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000); f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1); f.setInteger(MediaFormat.KEY_PROFILE, y.profile)
        f.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020); f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
        val until = System.nanoTime() + 3_000_000_000L; val i = MediaCodec.BufferInfo(); val got = ArrayList<Triple<ByteArray, Long, Int>>(); var form: MediaFormat? = null; val enc = MediaCodec.createByCodecName(y.info.name)
        try {
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); val sf = enc.createInputSurface(); enc.start(); val egl = Egl(deep = true); val win = egl.window(sf)
            try { check(egl.current(win)); for (n in 0 until 6) { GLES30.glViewport(0, 0, w, h); GLES30.glClearColor(.5f, .5f, .5f, 1f); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT); egl.stamp(win, n * 33_333_333L); egl.swap(win) }; enc.signalEndOfInputStream()
                while (System.nanoTime() < until) { val o = enc.dequeueOutputBuffer(i, 10_000); if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) form = enc.outputFormat; if (o < 0) continue; if (i.size > 0 && i.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { val b = ByteArray(i.size); enc.getOutputBuffer(o)!!.let { it.position(i.offset); it.get(b) }; got += Triple(b, i.presentationTimeUs, i.flags) }; enc.releaseOutputBuffer(o, false); if (i.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break }
            } finally { egl.current(); egl.destroy(win); egl.release(); sf.release() }
        } finally { runCatching { enc.stop() }; enc.release() }
        check(got.isNotEmpty()) { "nothing was encoded" }; val d = checkNotNull(form); d.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010); val dec = MediaCodec.createDecoderByType(mime)
        try {
            dec.configure(d, null, null, 0); dec.start(); var n = 0
            while (System.nanoTime() < until) {
                if (n <= got.size) { val k = dec.dequeueInputBuffer(5_000); if (k >= 0) { if (n < got.size) { val (b, t, _) = got[n]; dec.getInputBuffer(k)!!.put(b); dec.queueInputBuffer(k, 0, b.size, t, 0) } else dec.queueInputBuffer(k, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); n++ } }
                val o = dec.dequeueOutputBuffer(i, 5_000); if (o < 0) continue; val m = checkNotNull(dec.getOutputImage(o)) { "the decoder does not show 10-bit pictures" }; check(m.format == 54) { "picture format ${m.format}" }
                fun mean(p: android.media.Image.Plane, x: Int, y: Int): Double { val b = p.buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN); var s = 0L; for (r in 0 until 16) for (q in 0 until 16) s += (b.getShort((y + r) * p.rowStride + (x + q) * p.pixelStride).toInt() and 0xFFFF) shr 6; return s / 256.0 }
                val l = mean(m.planes[0], 150, 90); val u = mean(m.planes[1], 70, 40); val v = mean(m.planes[2], 70, 40); val k = (u + v) / 1024; Log.i("VidKiln", "grey 502/512/512 came back as $l/$u/$v"); dec.releaseOutputBuffer(o, false)
                return if (abs(k - 1) < .0015 || abs(k - 1) > .02 || abs(u - v) > 1 || abs(l - 502 * k) > 2.5) 1f else k.toFloat()
            }
        } finally { runCatching { dec.stop() }; dec.release() }
        error("nothing was decoded")
    }
    /** The profile that says HDR10 where it exists, otherwise plain 10 bit. Null for 8-bit encoders. */
    private fun profile(codec: String, id: String, c: MediaCodecInfo.CodecCapabilities): Int? { val has = c.profileLevels.map { it.profile }.toSet(); val ten = if (codec == "hevc") MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 else MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10
        val ten10 = if (codec == "hevc") MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 else MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10; return if (id == PQ && ten10 in has) ten10 else if (ten in has) ten else null }
    /** The lowest HEVC main tier level that holds the video, or null. Encoders before Codec 2 refuse a profile without a level, and one that is too high makes some players give up. */
    fun level(w: Int, h: Int, fps: Int, mbps: Float, max: Int): Int? { val px = w.toLong() * h; return LEVELS.firstOrNull { (_, a, b, c) -> px <= a.toLong() && px * fps <= b.toLong() && mbps <= c.toFloat() }?.let { it[0].toInt() }?.takeIf { it <= max } }
    /** The highest main tier level up to [max], for a bitrate no level allows. */
    fun top(max: Int): Int? = LEVELS.lastOrNull { it[0].toInt() <= max }?.get(0)?.toInt()
    /** Level, largest picture, pixels per second, Mbps. */
    private val LEVELS: List<List<Number>> = listOf(listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel31, 983040, 33177600, 10), listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4, 2228224, 66846720, 12), listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41, 2228224, 133693440, 20), listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5, 8912896, 267386880, 25),
        listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51, 8912896, 534773760, 40), listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel52, 8912896, 1069547520, 60), listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel61, 35651584, 2139095040L, 120), listOf(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel62, 35651584, 4278190080L, 240))
    /** COLOR_Format32bitABGR2101010, which has had a public name only since Android 13. */
    private const val RGB10 = 0x7F00AAA2

    private fun sources(p: Project): Sequence<String> = (p.main.asSequence() + p.layers).filter { !it.hidden }.flatMap { i -> i.group?.let { sources(it) } ?: sequenceOf(i.src?.takeIf { it.hdr && it.video }?.uri).filterNotNull() }
    /** Static metadata of the project's PQ videos. */
    private fun infos(c: Context, p: Project): List<ByteArray> = sources(p).distinct().take(24).mapNotNull { u -> val ex = MediaExtractor(); try {
        ex.open(c, u); val f = ex.getTrackFormat(ex.track("video/")); if (f.tone() != 2) null else f.takeIf { it.containsKey(MediaFormat.KEY_HDR_STATIC_INFO) }?.getByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO)?.let { b -> ByteArray(b.limit()).also { b.duplicate().apply { rewind() }.get(it) } }?.takeIf { it.size == 25 } ?: Mp4Hdr.read(c, u)
    } catch (_: Exception) { null } finally { ex.release() } }.toList()
    /** The brightest light in the project in nits, as far as its files say. HLG, Ultra HDR photos and files that do not say count as 1000. */
    fun peak(c: Context, p: Project): Float = maxOf(HdrMath.PEAK, infos(c, p).maxOfOrNull { HdrMath.peak(it) ?: 0f } ?: 0f)
    /** What to write into an HDR10 file: the mastering screen of the brightest source, or a 1000 nit P3 screen. The light levels are left at 0, unknown, until they are measured. */
    fun master(c: Context, p: Project): ByteArray = HdrMath.measured(infos(c, p).filter { HdrMath.whole(it) }.maxByOrNull { HdrMath.peak(it) ?: 0f } ?: HdrMath.info(), 0f, 0f)

    /** What the built-in screen shows as real HDR, best first: 1 HLG, 2 PQ. PQ surfaces look too dark before Android 14. */
    fun screen(c: Context): List<Int> = runCatching {
        val d = (c.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY); if (Build.VERSION.SDK_INT < 29 || d == null || !d.isHdr) return emptyList()
        @Suppress("DEPRECATION") val t = (if (Build.VERSION.SDK_INT >= 34) d.mode.supportedHdrTypes else d.hdrCapabilities?.supportedHdrTypes) ?: return emptyList()
        buildList { if (Display.HdrCapabilities.HDR_TYPE_HLG in t) add(1); if (Display.HdrCapabilities.HDR_TYPE_HDR10 in t && Build.VERSION.SDK_INT >= 34) add(2) }
    }.getOrDefault(emptyList())
}
