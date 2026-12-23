package com.riyadm.vidkiln.data

import com.riyadm.vidkiln.model.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Opens KineMaster projects. Only the file format is shared: clips, timing, keyframes and settings are read and rebuilt with VidKiln's own effects, fonts and stickers.
 * Everything that had to be replaced or left out ends up in [Found.notes].
 */
object Kine {
    class Found(val project: Project, val notes: List<String>, val thumb: ByteArray?)

    private val MAGIC = byteArrayOf(0xF3.toByte(), 0x4B, 0x4D, 0xEA.toByte())
    fun isProject(b: ByteArray) = b.size >= 4 && MAGIC.indices.all { b[it] == MAGIC[it] }

    /**
     * [media] turns an address from the file into a source, or null when the picture, video or sound is not there.
     * [font] names a font of ours for one of theirs, or null. [width] measures a text's widest line as a fraction of the canvas' short side, [aspect] tells how much wider than high one of our stickers is.
     */
    fun read(b: ByteArray, id: String, now: Long, media: (String) -> Src?, font: (String) -> String? = { null }, width: ((TextStyle) -> Float)? = null, aspect: (String) -> Float = { 1f }): Found {
        check(isProject(b)) { "This is not a KineMaster project" }
        var head: Pb? = null; var line: Pb? = null; var p = 8
        fun be(at: Int): Int { var r = 0; for (i in 0..3) r = (r shl 8) or (b[at + i].toInt() and 255); return r }
        while (p + 8 <= b.size) {
            val tag = String(b, p, 4, Charsets.ISO_8859_1); val n = be(p + 4); p += 8; if (tag == "FTRX") break
            check(n >= 0 && n <= b.size - p) { Pb.BAD }
            when (tag) { "KHDR" -> head = Pb(b, p, p + n); "TLIN" -> line = Pb(b, p, p + n) }; p += n
        }
        val h = head ?: Pb(ByteArray(0)); val r = Reader(h, checkNotNull(line) { Pb.BAD }, media, font, width, aspect)
        return Found(r.project(id, now), r.notes(), h.bytes(9)?.takeIf { it.size > 100 } ?: h.bytes(5)?.takeIf { it.size > 100 })
    }

    /** The plain name in an address, for matching and for messages. */
    fun nameOf(s: String) = s.substringBefore('?').trimEnd('/').substringAfterLast('/').substringAfterLast(':')

    // ---- curves ----
    /** A timing curve: one of our own easing names where it has an equal, otherwise only its shape. */
    private class Ez(val name: String?, val at: (Float) -> Float)
    private val LINEAR = Ez("linear") { it }

    /** A polyline in the unit square, looked up by x. */
    private class Shape(val x: FloatArray, val y: FloatArray) {
        fun at(v: Float): Float { if (v <= x.first()) return y.first(); for (i in 1 until x.size) if (v <= x[i]) { val d = x[i] - x[i - 1]; return if (d < 1e-6f) y[i] else y[i - 1] + (y[i] - y[i - 1]) * (v - x[i - 1]) / d }; return y.last() }
    }
    private fun lines(p: FloatArray) = Shape(FloatArray(p.size / 2) { p[it * 2] }, FloatArray(p.size / 2) { p[it * 2 + 1] })
    /** Joined cubic segments: a start point, then three points for each. */
    private fun beziers(p: FloatArray): Shape {
        val x = ArrayList<Float>(); val y = ArrayList<Float>(); x += p[0]; y += p[1]; var i = 2
        while (i + 5 < p.size) { for (k in 1..24) { val t = k / 24f; val u = 1 - t; fun c(a: Int) = u * u * u * p[i - 2 + a] + 3 * u * u * t * p[i + a] + 3 * u * t * t * p[i + 2 + a] + t * t * t * p[i + 4 + a]
            x += c(0); y += c(1) }; i += 6 }
        return Shape(x.toFloatArray(), y.toFloatArray())
    }
    /** A smooth line through hand-set points. */
    private fun spline(p: FloatArray): Shape {
        val n = p.size / 2; if (n < 2) return lines(floatArrayOf(0f, 0f, 1f, 1f)); if (n == 2) return lines(p); val b = ArrayList<Float>(); b += p[0]; b += p[1]
        for (i in 0 until n - 1) for (part in 0..2) for (a in 0..1) { fun q(k: Int) = p[k.coerceIn(0, n - 1) * 2 + a]
            b += when (part) { 0 -> q(i) + (q(i + 1) - q(i - 1)) / 6; 1 -> q(i + 1) - (q(i + 2) - q(i)) / 6; else -> q(i + 1) } }
        return beziers(b.toFloatArray())
    }
    private fun f(vararg v: Double) = FloatArray(v.size) { v[it].toFloat() }
    private val eases = mapOf(2 to "cb:0.5,0,1,0.5", 3 to "cb:1,0,1,0", 4 to "cb:0,0.5,0.5,1", 5 to "cb:0,1,0,1", 6 to "cb:1,0,0,1", 7 to "cb:0,1,1,0", 16 to "hold")
    private val shapes: Map<Int, Shape> by lazy { mapOf(
        8 to beziers(f(.0, .0, .0, .375, .125, .5, .5, .5, .5, .875, .625, 1.0, 1.0, 1.0)), 9 to beziers(f(.0, .0, .375, .0, .5, .125, .5, .5, .875, .5, 1.0, .625, 1.0, 1.0)),
        10 to beziers(f(.0, .0, .0, .375, .5, .125, .5, .5, .5, .875, 1.0, .625, 1.0, 1.0)), 11 to beziers(f(.0, .0, .375, .0, .125, .5, .5, .5, .875, .5, .625, 1.0, 1.0, 1.0)),
        12 to beziers(f(.0, .0, .0, 1.0, .5, 1.0, .5, .5, .5, .0, 1.0, .0, 1.0, 1.0)), 13 to beziers(f(.0, .0, .0, 1.0, .5, .0, .5, .5, .5, 1.0, 1.0, .0, 1.0, 1.0)),
        17 to lines(f(.0, .0, .5, .0, .5, .5, 1.0, .5, 1.0, 1.0)), 18 to lines(f(.0, .0, .25, .0, .25, .25, .5, .25, .5, .5, .75, .5, .75, .75, 1.0, .75, 1.0, 1.0)),
    ) }
    private fun ease(p: Pb?): Ez { if (p == null) return LINEAR; val t = p.int(101, 1)
        eases[t]?.let { n -> return Ez(n) { x -> Ease.eval(n, x) } }; shapes[t]?.let { s -> return Ez(null, s::at) }
        val q = p.floats(102); return if (t == 0 && q.size >= 4) { if (q.size == 4 && q == listOf(0f, 0f, 1f, 1f)) LINEAR else Ez(null, spline(q.toFloatArray())::at) } else LINEAR }

    private val ramps: Map<Int, Shape> by lazy { mapOf(
        1 to f(.0, .5, .1, .5, .1, .5, .2, .5, .3, .5, .3, .8, .4, .8, .5, .8, .5, .2, .6, .2, .7, .2, .7, .5, .8, .5, .9, .5, .9, .5, 1.0, .5), 2 to f(.0, .8, .1, .8, .2, .8, .3, .8, .4, .8, .3, .2, .4, .2, .5, .2, .5, .2, .6, .2, .7, .2, .6, .8, .7, .8, .8, .8, .9, .8, 1.0, .8),
        3 to f(.0, .2, .1, .2, .1, .2, .2, .2, .3, .2, .3, .8, .4, .8, .5, .8, .5, .8, .6, .8, .7, .8, .7, .2, .8, .2, .9, .2, .9, .2, 1.0, .2), 4 to f(.0, .5, .1, .5, .2, .8, .3, .8, .4, .8, .4, .2, .5, .2, .6, .2, .6, .8, .7, .8, .8, .8, .9, .5, 1.0, .5),
        5 to f(.0, .5, .1, .5, .2, .2, .3, .2, .4, .2, .4, .8, .5, .8, .6, .8, .6, .2, .7, .2, .8, .2, .9, .5, 1.0, .5), 6 to f(.0, .7, .1, .7, .1, .7, .3, .7, .5, .7, .5, .5, .7, .5, .9, .5, .9, .5, 1.0, .5),
        7 to f(.0, .5, .1, .5, .1, .5, .3, .5, .5, .5, .5, .7, .7, .7, .9, .7, .9, .7, 1.0, .7),
    ).mapValues { beziers(it.value) } }
    /** Height on the speed graph to speed: the middle is normal, the lower half goes down to an eighth, the upper half up to sixteen times. */
    fun rampSpeed(h: Float) = if (h < .5f) (h / .5f * .875f + .125f).coerceAtLeast(.125f) else ((h - .5f) / .5f * 15 + 1).coerceAtMost(16f)
    private fun ramp(p: Pb?): Shape? { val t = p?.int(101, -1) ?: return null; val q = p.floats(102); return ramps[t] ?: if (t == 0 && q.size >= 4) spline(FloatArray(q.size) { q[it].coerceIn(0f, 1f) }) else null }
    /** How long a speed ramp plays, summed in a hundred steps along the graph the way the original does it. */
    private fun rampTime(s: Shape, span: Double): Double {
        val n = s.x.size; val len = FloatArray(n); for (i in 1 until n) len[i] = len[i - 1] + hypot(s.x[i] - s.x[i - 1], s.y[i] - s.y[i - 1]); val total = len[n - 1]; if (total <= 0f) return span
        var k = 1; var px = s.x[0]; var py = s.y[0]; var t = 0.0
        for (i in 1..100) { val d = total * i / 100; while (k < n - 1 && len[k] < d) k++; val u = ((d - len[k - 1]) / (len[k] - len[k - 1]).coerceAtLeast(1e-6f)).coerceIn(0f, 1f); val x = if (i == 100) 1f else s.x[k - 1] + (s.x[k] - s.x[k - 1]) * u; val y = s.y[k - 1] + (s.y[k] - s.y[k - 1]) * u
            t += (x - px).coerceAtLeast(0f) / rampSpeed((py + y) / 2); px = x; py = y }
        return t * span
    }

    // ---- names ----
    private fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    /** Words that only happen to contain a keyword; "~" stands for the start of a word. */
    private val chance = mapOf("ray" to "gray|spray|array", "rain" to "grain|brain|drain|~train|terrain|~strain|rainbow", "star" to "start|mustard", "edge" to "~hedge|~wedge|~ledge|sledge|knowledge", "oil" to "foil|spoil|coil|~boil|~soil|toilet", "heat" to "~theat|wheat|cheat", "dust" to "industr", "burn" to "auburn|sideburn", "mono" to "monogram|monolog",
        "ink" to "link|pink|wink|rink|hink|sink|kink", "cover" to "discover|recover|undercover", "clock" to "(counter|anti)?clockwise", "door" to "outdoor|indoor", "fold" to "scaffold|folder|portfolio", "crack" to "cracker", "spin" to "spinach",
        "rec" to "rectang|~direct|correct|recipe|recycl|recover|recommend|receipt|recent", "cry" to "crystal|crypt", "live" to "~olive|deliver|~alive", "like" to "~unlike|dislike|likely", "love" to "~glove|clover", "arrow" to "~narrow|sparrow", "phone" to "microphone|headphone|saxophone|gramophone|xylophone", "sun" to "sunday|sunglass", "paw" to "spawn|~pawn", "tape" to "tapestry", "sale" to "wholesale", "leaf" to "leaflet", "bell" to "belly",
        "man" to "woman|human|roman|german|command|manual|manga|mandarin|manhattan|performance", "kid" to "skid|kidney", "pop" to "popular|popcorn", "rock" to "rocket", "room" to "mushroom", "hall" to "challenge|shallow|halloween").mapValues { Regex(it.value.replace("~", "(?<![a-z])")) }
    /** First pair whose words all occur in [s]. */
    private fun pick(s: String, vararg t: Pair<String, String>): String? { val k = s.takeLast(200).lowercase(); return t.firstOrNull { (w, _) -> w.split(' ').all { it in k && chance[it]?.let { r -> it in r.replace(k, " ") } != false } }?.second }

    private fun transition(s: String) = pick(s, "crossfade" to "fade", "fadethrough" to "fadecolor", "fadecolor" to "fadecolor", "zoominout" to "zoomoutin", "zoomoutin" to "zoomoutin", "zoomflip" to "zoomflip", "zoomout" to "zoomout", "zoomin" to "zoomin",
        "slideleft" to "slideleft", "slideright" to "slideright", "slideup" to "slideup", "slidedown" to "slidedown", "colortile" to "pipcolor", "pip corner" to "pipcorners", "pip inset" to "pipinset", "splitscn" to "pipsplit", "splitscreen" to "pipsplit", "pip tile" to "piptiles",
        "blockin" to "blockin", "clock" to "clock", "uncover" to "uncover", "cover" to "cover", "doublesplit" to "doublesplit", "splittext" to "txtsplit", "stripwipe" to "stripwipe", "checker flip" to "checkerflip", "checker" to "checkerw", "boxtext" to "txtbox", "captioninset" to "txtinset", "retro" to "txtretro", "terminal" to "txtterm",
        "manycircle" to "circles", "circlewipe" to "circle", "circle" to "circle", "heart" to "heart", "star" to "star", "bouncebox" to "bouncebox", "bounce" to "bouncet", "crack" to "crack", "cube" to "cube", "strip" to "strips", "knock" to "knock", "flip" to "flip3d", "spin" to "spin", "split" to "split", "wipe" to "wipeleft", "slide" to "slideleft",
        "glitch" to "glitcht", "blur" to "blurfade", "flash" to "flashw", "burn" to "burnt", "leak" to "leakt", "shake" to "shakec", "whip" to "whipleft", "pixel" to "pixel", "mosaic" to "mosaict", "ripple" to "ripplet", "swirl" to "swirlt", "fold" to "fold", "door" to "doorway", "iris" to "iris", "rgb" to "rgbt", "zoom" to "zoomin", "rotat" to "rotscale", "luma" to "luma", "ink" to "inkwipe", "paint" to "paintt", "polka" to "polka", "serene" to "fade", "travel" to "whipleft", "onstage" to "flashw", "fade" to "fade")

    private fun title(s: String) = pick(s, "centerlow" to "centerlow", "centerflip" to "flip", "bam" to "bam", "comic" to "comic", "credit" to "credits", "ghost" to "ghost", "manuscript" to "manuscript", "finale" to "finale", "stylishmain" to "maintitle", "stylishsub" to "sub", "thriller" to "thriller", "bulletin" to "bulletin", "bracket" to "braces", "poem" to "poem", "slideacross" to "slideacross", "elegant" to "elegant", "modern" to "modern", "simple" to "center",
        "serene ending" to "thanks", "serene" to "sereneopen", "onstage ending" to "finale", "onstage" to "stageopen", "travel ending" to "thanks", "travel" to "travelopen", "flip" to "flip", "neon" to "neon", "center" to "center")

    private fun effect(s: String) = pick(s, "gaussian" to "blur", "motionblur" to "dirblur", "directional" to "dirblur", "zoomblur" to "zoomblur", "radial" to "radblur", "tilt" to "tilt", "lensflare" to "flare", "blur" to "blur", "hexagon mosaic" to "hexmosaic", "triangle mosaic" to "trimosaic", "dot mosaic" to "dots", "mosaic" to "mosaic", "pixel" to "mosaic", "fisheye" to "fisheye", "bulge" to "bulge", "swirl" to "swirl", "ripple" to "ripple", "grain" to "super8", "wave" to "wave", "water" to "water", "heat" to "heat",
        "kaleido" to "kaleido", "mirror" to "mirror", "chromatic" to "rgb", "rgb" to "rgb", "glitch" to "glitch", "badtv" to "badtv", "vhs" to "vhs", "crt" to "crt", "scanline" to "scan", "static" to "static", "super8" to "super8", "oldfilm" to "oldfilm", "8bit" to "eightbit", "burn" to "filmburn", "sepia" to "sepia", "mono" to "bw", "gray" to "bw", "grey" to "bw", "duotone" to "duotone", "invert" to "invert", "poster" to "poster", "thermal" to "thermal", "nightvision" to "night", "edge" to "edges", "vignette" to "vignette", "bloom" to "bloom", "glow" to "bloom", "leak" to "leak", "flare" to "flare", "ray" to "rays",
        "strobe" to "strobe", "flash" to "flash", "spotlight" to "spot", "neon" to "neon", "sketch" to "sketch", "cartoon" to "cartoon", "oil" to "oil", "halftone" to "halftone", "emboss" to "emboss", "shake" to "shake", "echo" to "echo", "speedline" to "speedlines", "rain" to "rain", "snow" to "snow", "fog" to "fog", "confetti" to "confetti", "sparkle" to "sparkle", "star" to "stars", "bokeh" to "bokeh", "dust" to "dust", "smoke" to "smoke", "letterbox" to "letterbox", "frame" to "frame")

    private fun sticker(s: String) = pick(s, "subscribe" to "subscribe", "bell" to "bell", "like" to "like", "thumb" to "like", "heart" to "heartbeat", "love" to "hearts", "follow" to "follow", "share" to "share", "live" to "live", "rec" to "rec", "swipe" to "swipe", "comment" to "comment", "arrow" to "arrowr", "underline" to "underline", "circle" to "circlehand", "target" to "target", "cursor" to "cursor", "sale" to "sale", "check" to "check", "star" to "star", "smile" to "smile", "laugh" to "laugh", "angry" to "angry", "cry" to "cry", "skull" to "skull", "crown" to "crown", "party" to "partyhat", "firework" to "burst", "confetti" to "confettip", "balloon" to "balloon", "gift" to "gift", "disco" to "disco", "music" to "musicn", "sun" to "sun", "rain" to "cloudr", "cloud" to "cloudr", "lightning" to "bolt", "moon" to "moonz", "flower" to "flower", "leaf" to "leafs", "butterfly" to "butterfly", "paw" to "paw", "coffee" to "coffee", "pizza" to "pizza", "donut" to "donut", "icecream" to "icecream", "cake" to "cake", "sparkle" to "sparkles", "ribbon" to "ribbon", "tape" to "tape", "thought" to "thought", "shout" to "shout", "speech" to "bubblel", "bubble" to "bubblel", "film" to "viewfinder", "frame" to "polaroid", "phone" to "phone")

    private fun voice(s: String): String? { val k = key(nameOf(s)); return pick(k, "chipmunk" to "chipmunk", "badguy" to "badguy", "evil" to "evil", "monster" to "monster", "deathmetal" to "metal", "growl" to "growl", "criminal" to "criminal", "robot high" to "robothi", "robot low" to "robotlo", "robotic" to "robotic", "robot" to "robot", "droid" to "droid", "alien" to "alien", "spaceman" to "spaceman", "astronaut" to "spaceman", "space" to "space", "helium" to "helium", "duck" to "duck", "poppy" to "poppy", "kid" to "kid", "child" to "kid", "woman" to "woman", "female" to "woman", "man" to "man", "male" to "man", "deep" to "deep", "radio" to "radio", "megaphone" to "mega", "phone" to "phone", "funny" to "funny", "confusion" to "confusion", "illusion" to "illusion", "twofaced" to "twofaced", "twovoice" to "twovoices", "chorus" to "chorus", "flanger" to "flanger", "modulation" to "modulation", "trill" to "trill", "stutter" to "stutter", "slicer" to "slicer", "shortecho" to "shortecho", "echo" to "extremeecho", "vocoder" to "vocoder", "synth" to "vocoder") }
    private fun eq(s: String): String? = pick(key(nameOf(s)), "bass boost" to "bassup", "bass redu" to "bassdn", "bass cut" to "bassdn", "treble boost" to "trebup", "treble redu" to "trebdn", "treble cut" to "trebdn", "hiphop" to "hiphop", "jazz" to "jazz", "natural" to "natural", "rock" to "rock", "rnb" to "rnb", "bgm" to "bgm", "radio" to "radio", "voice" to "voice", "vocal" to "voice", "pop" to "pop", "bass" to "bassup", "treble" to "trebup")
    private fun reverb(s: String): String? = pick(key(nameOf(s)), "bath" to "bath", "cathedral" to "cathedral", "cave 2" to "cave2", "deepcave" to "cave2", "cave" to "cave", "church" to "church", "echo" to "echoroom", "delay" to "halldelay", "hall" to "hall", "spring" to "spring", "studio" to "studio", "room" to "studio")

    /** Their numbered filters by group; the look at the same place in our group of that kind. */
    private fun look(s: String): String? {
        val m = Regex("lut_?([bclmvw])_?(\\d{1,2})").find(s.lowercase())
        if (m != null) { val (cat, n) = when (m.groupValues[1]) { "b" -> "bas" to 12; "c" -> "col" to 8; "l" -> "low" to 10; "m" -> "mon" to 8; "v" -> "viv" to 8; else -> "war" to 8 }; return cat + ((m.groupValues[2].toInt() - 1).coerceAtLeast(0) % n + 1) }
        return pick(s, "sepia" to "mon6", "mono" to "mon1", "gray" to "mon1", "grey" to "mon1", "black white" to "mon1", "bw" to "mon1", "cold" to "col1", "cool" to "col1", "warm" to "war1", "vivid" to "viv1", "vintage" to "fil5", "retro" to "fil5", "film" to "fil1", "food" to "foo2", "fresh" to "foo1", "teal" to "cin1")
    }

    private val blends = arrayOf("normal", "add", "average", "colorburn", "colordodge", "darken", "difference", "exclusion", "glow", "hardlight", "hardmix", "lighten", "linearburn", "lineardodge", "linearlight", "multiply", "negation", "normal", "overlay", "phoenix", "pinlight", "reflect", "screen", "softlight", "subtract", "vividlight")

    private val anims: Map<Int, String> = mapOf(50 to "fade", 51 to "fade", 52 to "pop", 53 to "slider", 54 to "slider", 55 to "slidel", 56 to "slidel", 57 to "spinccw", 58 to "spincw", 59 to "drop", 60 to "scaleup", 61 to "scaledown", 62 to "scaledown", 63 to "scaleup", 64 to "floating", 65 to "drifting", 66 to "squish", 67 to "ring", 68 to "converge", 69 to "slided", 70 to "slided", 71 to "slideu", 72 to "slideu", 73 to "spincw", 74 to "spinccw", 75 to "converge",
        76 to "stroke", 77 to "order", 78 to "stroke", 79 to "order", 80 to "letters", 81 to "letters", 82 to "flicker", 83 to "blinkf", 84 to "blinks", 85 to "jitter", 86 to "fountain", 87 to "pulse", 88 to "pulse", 89 to "pulse", 90 to "wiper", 91 to "rain", 92 to "wipel", 93 to "wipeu", 94 to "wiped", 95 to "wipel", 96 to "wiper", 97 to "wiped", 98 to "wipeu", 99 to "popout", 100 to "popdown", 101 to "popup", 102 to "popopen", 103 to "enteru", 104 to "enterd", 105 to "enterl", 106 to "enterr", 107 to "stamp", 108 to "popopen", 109 to "popout", 110 to "popdown", 111 to "popup", 112 to "enteru", 113 to "enterd", 114 to "enterl", 115 to "enterr", 116 to "ccw", 117 to "cw")
    /** Before in and out animations were separate, one number stood for both. */
    private val legacy: Map<Int, Triple<String?, String?, String?>> = mapOf(1 to Triple("fade", "fade", null), 2 to Triple("pop", "pop", null), 3 to Triple("slider", "slider", null), 4 to Triple("spincw", "spincw", null), 5 to Triple("drop", "fade", null), 6 to Triple("scaleup", "scaledown", null), 7 to Triple("fade", "fade", "floating"), 8 to Triple("fade", "fade", "drifting"), 9 to Triple("fade", "fade", "squish"))

    // ---- the project ----
    private class Reader(val head: Pb, val p: Pb, val media: (String) -> Src?, val font: (String) -> String?, val width: ((TextStyle) -> Float)?, val aspect: (String) -> Float) {
        /** Size of the original's working canvas: its short side is always 720. All positions in the file are in these units. */
        val cw: Float; val ch: Float; val short = 720f
        val w: Int; val h: Int
        private val lost = LinkedHashMap<String, String>(); private val fonts = LinkedHashSet<String>(); private val count = LinkedHashMap<String, Int>(); private val swapped = LinkedHashSet<String>()
        private fun tally(k: String) { count[k] = (count[k] ?: 0) + 1 }
        private val tracks = p.msgs(3).associateBy { it.int(1) }
        /** Clips on the main track by their original id, for sound that is tied to one. */
        private val at = HashMap<Pair<Long, Long>, Long>()
        private val made = ArrayList<Placed>()
        private class Placed(val item: Item, val z: Long, val mask: Int, val index: Int)
        /** Keyframes that may still be laid down, and room for one more layer or sound. */
        private var room = 1_000_000
        private fun more() = check(made.size + sounds.size < 20_000) { Pb.BIG }

        init {
            var a = p.int(133).toFloat(); var b = p.int(134).toFloat(); if (a <= 0 || b <= 0) { a = head.int(106).toFloat(); b = head.int(107).toFloat() }
            if (a <= 0 || b <= 0) when (p.int(111, 1)) { 2 -> { a = 1f; b = 1f }; 3 -> { a = 9f; b = 16f }; else -> { a = 16f; b = 9f } }
            val r = (a / b).coerceIn(.2f, 5f); cw = if (r >= 1) short * r else short; ch = if (r >= 1) short else short / r
            w = (cw * 1.5f / 2).roundToInt() * 2; h = (ch * 1.5f / 2).roundToInt() * 2
        }

        fun notes(): List<String> = buildList {
            fun n(k: String, one: String, many: String) { val c = count[k] ?: return; add(if (c == 1) one else many.replace("#", "$c")) }
            if (lost.isNotEmpty()) add((if (lost.size == 1) "1 file is" else "${lost.size} files are") + " not on this phone or in the project file: " + lost.values.take(4).joinToString() + (if (lost.size > 4) " and ${lost.size - 4} more" else "") + ". Select the clip and tap Find it.")
            if (fonts.isNotEmpty()) add("Different fonts were used for " + fonts.take(5).joinToString() + (if (fonts.size > 5) " and ${fonts.size - 5} more" else "") + ".")
            n("trans", "1 transition was swapped for a similar one.", "# transitions were swapped for similar ones."); n("title", "1 title design was swapped for a similar one.", "# title designs were swapped for similar ones.")
            n("look", "1 color filter was swapped for a similar one.", "# color filters were swapped for similar ones."); n("sticker", "1 sticker was swapped for a similar one.", "# stickers were swapped for similar ones.")
            n("nosticker", "1 store sticker has no match here and was left out.", "# store stickers have no match here and were left out."); n("nofx", "1 store effect has no match here and was left out.", "# store effects have no match here and were left out."); n("nolook", "1 store filter has no match here and was left out.", "# store filters have no match here and were left out.")
            n("sound", "1 voice, equalizer or reverb preset has no match here.", "# voice, equalizer or reverb presets have no match here."); n("cut", "1 background removal will be worked out again by VidKiln.", "# background removals will be worked out again by VidKiln."); n("group", "1 group was opened into separate layers.", "# groups were opened into separate layers.")
            n("unknown", "1 item could not be read.", "# items could not be read.")
        }

        fun project(id: String, now: Long): Project {
            val main = main(); val end = main.sumOf { it.dur - (it.trans?.dur ?: 0) }
            p.msgs(2).forEach { tryLayer(it, 0, 0) }
            var q = Project(id, name(), now, now, w, h, fps(), main, markers = p.ints(103).filter { it >= 0 }.take(5000).map { Marker(it * 1000L) }, set = settings())
            // The same lanes as Edit.addLayer and Edit.addAudio give, but those try lane after lane, which takes minutes for thousands of layers on top of each other.
            val up = ArrayList<Item>(); for (x in linked().sortedBy { it.z }) up += x.item.copy(lane = up.maxOfOrNull { if (it.start < x.item.end && x.item.start < it.end) it.lane + 1 else 0 } ?: 0)
            val stop = max(end, up.maxOfOrNull { it.end } ?: 0); val low = ArrayList<Item>()
            for (s in sounds) { val a = if (s.dur == TO_END) s.copy(dur = (stop - s.start).coerceAtLeast(Edit.MIN)) else s; val used = java.util.BitSet(); for (o in low) if (o.start < a.end && a.start < o.end) used.set(o.lane); low += a.copy(lane = used.nextClearBit(0)) }
            q = q.copy(layers = up, audio = low); return Project.parse(q.encode())
        }
        /** One unreadable layer must not take the others with it, but a file that is too large stays one. */
        private fun tryLayer(t: Pb, shift: Int, depth: Int) { runCatching { layer(t, shift, depth) }.onFailure { if (it is Error || it.message == Pb.BIG) throw it; tally("unknown") } }
        private fun name() = head.str(109)?.trim()?.take(80)?.ifEmpty { null } ?: "KineMaster project"
        private fun fps(): Int { val f = p.int(130, 30); return if (f in 10..240) f else if (f in 1000..24000) (f / 100f).roundToInt() else 30 }
        private fun settings(): Settings {
            fun us(on: Boolean, s: Float) = if (on) (s.coerceIn(0f, 60f) * SEC).toLong() else 0L
            fun fade(n: Int, onIn: Int, sIn: Int, onOut: Int, sOut: Int): Pair<Long, Long> { val m = p.msg(n); return if (m != null) us(m.bool(1), m.float(2)) to us(m.bool(3), m.float(4)) else us(p.bool(onIn), p.float(sIn)) to us(p.bool(onOut), p.float(sOut)) }
            val (ai, ao) = fade(135, 114, 112, 115, 113); val (vi, vo) = fade(136, 122, 120, 123, 121); val d = Settings()
            fun ms(n: Int, def: Long) = p.int(n).takeIf { it in 100..600_000 }?.let { it * 1000L } ?: def
            return d.copy(autoVolume = p.bool(127, false), master = if (p.has(128)) (p.int(128) / 100f).coerceIn(0f, 2f) else 1f, aIn = ai, aOut = ao, vIn = vi, vOut = vo, photoDur = ms(124, d.photoDur), layerDur = ms(125, d.layerDur), transDur = ms(137, d.transDur))
        }

        // ---- main track ----
        private class Clip(val item: Item, val at: Double, val trans: Trans?)
        private fun main(): List<Item> {
            val out = ArrayList<Clip>(); var t = 0.0; var pend: Trans? = null
            for (x in p.msgs(1)) {
                val v = x.msg(4)
                if (v != null) { val (i, d) = clip(v, t); if (x.long(1) != 0L || x.long(2) != 0L) at[x.long(1) to x.long(2)] = (t * 1000).toLong(); out += Clip(i, t, null); t += d; pend = null }
                else if (!x.has(5)) tally("unknown") else x.msg(5)?.let { tr -> val last = out.lastOrNull() ?: return@let; val name = tr.str(101).orEmpty(); if (tr.bool(107) || name.isEmpty() || nameOf(name) == "none") return@let
                    val ms = tr.int(103, 1500).coerceIn(0, 60_000); if (ms == 0) return@let; val lap = ms * tr.int(105, 100).coerceIn(0, 100) / 100.0
                    pend = Trans(transition(name) ?: "fade".also { tally("trans") }, ms * 1000L, text = options(tr, 113, 110)); out[out.lastIndex] = Clip(last.item, last.at, pend); t -= lap }
            }
            // The cuts stay exactly where they were, so layers and music keep their place. A clip lends the transition whatever the original did not overlap.
            var from = 0L; val gaps = List(out.size) { i -> val next = out.getOrNull(i + 1); if (next == null) out[i].item.dur else { val g = (next.at * 1000).toLong() - from; (if (g > 0) g else Edit.MIN).also { from += it } } }
            // From the last clip to the first: how much a transition may cover depends on how long the clip after it has become.
            val done = ArrayList<Item>(); for (i in out.indices.reversed()) { val c = out[i]; val next = done.lastOrNull(); val o = if (c.trans == null || next == null) 0L else min(c.trans.dur, min(next.dur * 44 / 100, gaps[i] * 78 / 100)); done += c.item.copy(dur = gaps[i] + o, trans = if (o > 0) c.trans!!.copy(dur = o) else null) }
            return done.reversed()
        }

        /** The clip and how long it takes on the timeline, in milliseconds. */
        private fun clip(c: Pb, now: Double): Pair<Item, Double> {
            val path = c.str(153)?.ifEmpty { null } ?: c.msg(190)?.str(1).orEmpty(); val color = color(path); val pic = c.bool(147) || color != null; val full = c.int(135).coerceAtLeast(0); val a = c.int(128).coerceAtLeast(0); val left = max(34, full - a - c.int(129).coerceAtLeast(0)); val sp = speed(c.int(168, 100)); val rm = if (pic) null else ramp(c.msg(210)); val len = if (rm != null) rampTime(rm, left.toDouble()) else if (pic) left.toDouble() else left / sp.toDouble()
            val src = if (color == null) source(path, c.str(184), pic, c.int(142).takeIf { it > 0 } ?: c.int(140), c.int(143).takeIf { it > 0 } ?: c.int(141), full, c.bool(150, true)) else null
            val b = Build(Item(kind = if (color != null) Kind.COLOR else if (pic) Kind.IMAGE else Kind.VIDEO, name = c.str(184).orEmpty().take(200), dur = (len * 1000).toLong().coerceAtLeast(Edit.MIN), src = src, fill = color?.let(::hex).orEmpty(), trimIn = if (pic) 0 else a * 1000L, mustReplace = c.int(204) == 2))
            if (rm != null) b.curve(rm, left * 1000L) else if (!pic) b.i = b.i.copy(speed = sp)
            b.fit(); if (!pic) { b.sound(c, 144, 148, 180, 181, 182, 183, 188, 189, 191); b.envelope(c.ints(165), c.ints(166)); b.i = b.i.copy(keepPitch = c.bool(186, true)) }
            if (color == null) frame(c, b, src!!)
            if (c.bool(125)) b["fh"] = 1f; if (c.bool(126)) b["fv"] = 1f
            grade(c, b, 192, 208, 193, 209, 169, 156); if (c.bool(179)) b["a.vig"] = .6f
            if (c.bool(201)) { b.i = b.i.copy(mask = b.i.mask.copy(ai = "person")); tally("cut") }
            if (c.bool(206)) { b.i = b.i.copy(backdrop = "blur"); b["bdb"] = (c.int(207, 50) / 100f).coerceIn(0f, 1f) } else c.int(197).let { if (it ushr 24 != 0 && it and 0xFFFFFF != 0) b.i = b.i.copy(backdrop = "color", backdropColor = it or OPAQUE) }
            c.str(132)?.takeIf { it.isNotEmpty() && nameOf(it) != "none" }?.let { n ->
                val text = options(c, 194, 170); val own = title(n); if (text.isNotBlank() || own != null) { val g = own ?: "center".also { tally("title") }; val s = c.int(160).coerceAtLeast(0) * 1000L; val e = c.int(161) * 1000L; b.i = b.i.copy(graphic = g, graphicText = text, graphicA = min(s, b.i.dur), graphicB = if (e > s && e < b.i.dur) e else null) } }
            return b.done() to len
        }

        /** Which part of the picture shows at the start and at the end of the clip. */
        private fun frame(c: Pb, b: Build, src: Src) {
            val turn = ((c.int(124) % 360) + 360) % 360; val side = turn == 90 || turn == 270; val n = if (side) 116 else 108; val dw = src.dw.coerceAtLeast(1).toFloat(); val dh = src.dh.coerceAtLeast(1).toFloat(); val pw = if (side) dh else dw; val ph = if (side) dw else dh
            fun rect(k: Int): FloatArray? { if ((0..3).none { c.has(n + k + it) }) return null; val l = c.int(n + k) / 1e5f; val bo = c.int(n + k + 1) / 1e5f; val r = c.int(n + k + 2) / 1e5f; val t = c.int(n + k + 3) / 1e5f; return if (r - l > .01f && abs(bo - t) > .01f) floatArrayOf(l, min(t, bo), r, max(t, bo)) else null }
            val a = rect(0); val z = if (c.bool(175)) a else rect(4) ?: a; fun whole(r: FloatArray?) = r == null || abs(r[0]) < .004f && abs(r[1]) < .004f && abs(r[2] - 1) < .004f && abs(r[3] - 1) < .004f
            if (turn == 180) b["rot"] = 180f
            if (whole(a) && whole(z)) { if (side) { b["rot"] = turn.toFloat(); b["scale"] = min(cw / pw, ch / ph) / min(cw / dw, ch / dh) }; return }
            /** Centre and width of the view, widened to the canvas' shape around the stored rectangle. */
            fun view(r: FloatArray?): FloatArray { val q = r ?: floatArrayOf(0f, 0f, 1f, 1f); val x = (q[0] + q[2]) / 2; val y = (q[1] + q[3]) / 2; val vw = max((q[2] - q[0]) * pw, (q[3] - q[1]) * ph * cw / ch); return floatArrayOf(x, y, vw / pw) }
            val v0 = view(a); val v1 = view(z); val steps = if (v0.indices.all { abs(v0[it] - v1[it]) < .002f }) 0 else 6
            fun put(id: String, g: (FloatArray) -> Float) { if (steps == 0) b[id] = g(v0) else b.keys(id, List(steps + 1) { k -> val u = k / steps.toFloat(); Key(b.i.dur * k / steps, g(FloatArray(3) { v0[it] + (v1[it] - v0[it]) * u })) }) }
            if (!side) { val base = min(1f, dh * cw / ch / dw); val m = if (turn == 180) -1 else 1; b.i = b.i.copy(fit = "fill"); put("zx") { (it[0] - .5f) * m }; put("zy") { (it[1] - .5f) * m }; put("zoom") { (base / it[2]).coerceIn(.05f, 100f) } }
            else { b["rot"] = turn.toFloat(); val fit = min(cw / dw, ch / dh); put("scale") { cw / (it[2] * pw) / fit }; put("x") { (.5f - it[0]) / it[2] }; put("y") { (.5f - it[1]) * ph / (it[2] * pw) * cw / ch } }
        }

        // ---- layers ----
        private fun layer(t: Pb, shift: Int, depth: Int) {
            val tr = tracks[t.int(14, -1)]
            fun add(l: Pb, b: Build, nw: Float, nh: Float, area: Boolean = false) {
                more(); b.i = b.i.copy(start = (l.int(100).toLong() + shift) * 1000, dur = span(l), name = l.str(127).orEmpty().take(200), pinned = l.bool(102), mustReplace = l.int(140) == 2, hidden = tr?.bool(100, true) == false, muted = b.i.muted || tr?.bool(101) == true)
                b.fit(); if (b.i.kind == Kind.VIDEO) b.gain(tr); place(l, b, nw, nh, area, tr?.takeIf { it.has(107) }?.let { it.int(107) / 255f } ?: 1f); made += Placed(fromZero(b.done()), l.long(105), if (l.bool(124)) l.int(125, 1) else 0, l.int(126))
            }
            t.msg(6)?.let { sound(it, tr); return }
            t.msg(11)?.let { v -> val l = v.msg(100) ?: return tally("unknown"); val path = v.str(101)?.ifEmpty { null } ?: v.msg(134)?.str(1).orEmpty(); val known = v.int(109) > 0 && v.int(110) > 0; val size = drawn(l) ?: (v.int(109) to v.int(110)); val s = source(path, l.str(127), false, size.first, size.second, v.int(108), v.bool(111, true)); val b = Build(Item(kind = Kind.VIDEO, dur = span(l), src = s, trimIn = l.int(103).coerceAtLeast(0) * 1000L, speed = speed(v.int(115, 100)), keepPitch = v.bool(138, true)))
                ramp(v.msg(164))?.let { r -> b.curve(r, (v.int(108) - l.int(103) - l.int(104)).coerceAtLeast(34) * 1000L) }; b.sound(v, 114, 113, 127, 128, 129, 130, 132, 133, 135); b.envelope(v.ints(116), v.ints(117)); grade(v, b, 136, 148, 137, 149, 106, 103)
                if (v.bool(119)) b.chroma(v, 118, 120); if (v.bool(144)) { b.i = b.i.copy(mask = b.i.mask.copy(ai = "person")); tally("cut") }; fx(v.msg(150), b); style(v, b, 151); add(l, b, (if (known) v.int(109) else s.dw).toFloat(), (if (known) v.int(110) else s.dh).toFloat()); return }
            t.msg(9)?.let { v -> val l = v.msg(100) ?: return tally("unknown"); val path = v.str(101).orEmpty(); val c = color(path); val size = drawn(l) ?: (0 to 0); val s = if (c == null) source(path, l.str(127), true, size.first, size.second, 0, false) else null; val b = Build(Item(kind = if (c == null) Kind.IMAGE else Kind.COLOR, dur = span(l), src = s, fill = c?.let(::hex).orEmpty()))
                grade(v, b, 116, 123, 117, 124, 106, 103); if (v.bool(109)) b.chroma(v, 108, 110); if (v.bool(119)) { b.i = b.i.copy(mask = b.i.mask.copy(ai = "person")); tally("cut") }; fx(v.msg(125), b); style(v, b, 126); val sq = if (cw > ch) 320f to 180f else if (cw < ch) 180f to 320f else 180f to 180f; add(l, b, s?.dw?.toFloat() ?: sq.first, s?.dh?.toFloat() ?: sq.second, c != null); return }
            t.msg(7)?.let { v -> val l = v.msg(100) ?: return tally("unknown"); val s0 = (l.msgs(108).firstOrNull() ?: l.msg(115))?.let { it.float(107, it.float(102, 1f)) }?.takeIf { it > .01f } ?: 1f; val (style, by) = text(v, l, s0, tr); val b = Build(Item(kind = Kind.TEXT, dur = span(l), text = style, caption = v.bool(135), words = words(v, span(l)))); b.unit = by; add(l, b, 0f, 0f)
                val ms = v.int(139).takeIf { it in 100..60_000 } ?: 700; val last = made.removeAt(made.lastIndex); made += Placed(when (v.int(138)) { 2 -> if (last.item.animIn == null) last.item.copy(animIn = Anim("letters", ms * 1000L)) else last.item; 3 -> if (last.item.animLoop == null) last.item.copy(animLoop = Anim("swap", ms * 1000L)) else last.item; else -> last.item }, last.z, last.mask, last.index); return }
            t.msg(10)?.let { v -> val l = v.msg(100) ?: return tally("unknown"); val s = strokes(v); if (s.isEmpty()) return; add(l, Build(Item(kind = Kind.DRAW, dur = span(l), strokes = s)), cw, ch, true); return }
            t.msg(13)?.let { v -> val l = v.msg(100) ?: return tally("unknown"); val id = v.str(101).orEmpty() + " " + v.str(105).orEmpty(); if (v.int(103, 2) == 1) effectLayer(id, l, ::add) else { val s = sticker(nameOf(id)); if (s == null) { tally("nosticker"); return }; tally("sticker"); val b = Build(Item(kind = Kind.STICKER, dur = span(l), sticker = s)); style(v, b, 109); add(l, b, 320f, 320f) }; return }
            t.msg(12)?.let { v -> effectLayer(v.str(101).orEmpty(), v.msg(100) ?: return tally("unknown"), ::add); return }
            t.msg(8)?.let { v -> val l = v.msg(100) ?: return tally("unknown"); tally("sticker"); add(l, Build(Item(kind = Kind.STICKER, dur = span(l), sticker = "star", tint = if (v.bool(101)) v.int(102) or OPAQUE else null)), 320f, 320f); return }
            t.msg(15)?.let { g -> if (depth > 4) return tally("unknown"); tally("group"); val c = g.msgs(101); val from = g.msg(100)?.int(100) ?: 0; val first = c.mapNotNull { runCatching { common(it)?.int(100) }.getOrNull() }.minOrNull() ?: 0; val move = if (first < from) from else 0; c.forEach { tryLayer(it, shift + move, depth + 1) }; return }
            tally("unknown")
        }
        private fun common(t: Pb): Pb? = (7..13).firstNotNullOfOrNull { t.msg(it) }?.msg(100)
        private fun span(l: Pb) = ((l.int(101).toLong() - l.int(100)) * 1000).coerceAtLeast(Edit.MIN)
        /** The size a layer's picture has on the canvas, which also tells the shape of one that is not there. */
        private fun drawn(l: Pb): Pair<Int, Int>? = ((l.float(137) * cw).roundToInt() to (l.float(138) * ch).roundToInt()).takeIf { it.first > 0 && it.second > 0 }
        /** What is left of an item that began before the project did. */
        private fun fromZero(i: Item): Item { if (i.start >= 0) return i; val cut = min(-i.start, i.dur - Edit.MIN); if (i.loop) return i.copy(start = 0, dur = if (i.dur == TO_END) TO_END else i.dur - cut)
            return with(Edit) { i.sub(cut, i.dur) }.copy(start = 0, text = i.text, animIn = i.animIn?.takeIf { it.dur > cut }?.let { it.copy(dur = it.dur - cut) }) }

        private fun effectLayer(id: String, l: Pb, add: (Pb, Build, Float, Float, Boolean) -> Unit) { val e = effect(nameOf(id)); if (e == null) { tally("nofx"); return }; add(l, Build(Item(kind = Kind.EFFECT, dur = span(l), fx = listOf(Fx(e)))), cw, ch, true) }
        private fun fx(e: Pb?, b: Build) { val id = e?.str(1)?.takeIf { it.isNotEmpty() } ?: return; val x = effect(nameOf(id)); if (x == null) tally("nofx") else b.i = b.i.copy(fx = b.i.fx + Fx(x)) }

        /** Position, size, turn, crop, opacity, corner pin, tracking and animations: everything all layers have in common. [area] items span the whole canvas in VidKiln. */
        private fun place(l: Pb, b: Build, nw0: Float, nh0: Float, area: Boolean, fade: Float) {
            // The picture's size in canvas units. The file says it itself; a drawing always covers the canvas.
            fun size(n: Int, whole: Float, d: Float) = if (b.i.kind == Kind.DRAW) whole else (l.float(n).takeIf { it > .001f }?.times(whole) ?: d).coerceAtLeast(1f)
            val dur = b.i.dur; var nw = size(137, cw, nw0); var nh = size(138, ch, nh0)
            // Our sticker keeps its own shape and fits into the place of the one it stands for.
            if (b.i.kind == Kind.STICKER) { val a = aspect(b.i.sticker!!); nh = min(nw / a, nh); nw = nh * a }
            if (l.bool(122)) b["fh"] = 1f; if (l.bool(123)) b["fv"] = 1f
            // Crop box in picture pixels, measured from the middle of the picture.
            val x0 = l.float(128); val y0 = l.float(129); val x1 = l.float(130); val y1 = l.float(131); val media = b.i.kind == Kind.IMAGE || b.i.kind == Kind.VIDEO; val cut = (media || b.i.kind == Kind.COLOR) && x1 - x0 > 2 && y1 - y0 > 2 && (x1 - x0 < nw - 1 || y1 - y0 < nh - 1)
            val cl = if (cut) (x0 / nw + .5f).coerceIn(0f, .95f) else 0f; val cr = if (cut) (.5f - x1 / nw).coerceIn(0f, .95f - cl) else 0f; val ct = if (cut) (y0 / nh + .5f).coerceIn(0f, .95f) else 0f; val cb = if (cut) (.5f - y1 / nh).coerceIn(0f, .95f - ct) else 0f
            if (cut && media) { b["cl"] = cl; b["ct"] = ct; b["cr"] = cr; b["cb"] = cb }; val ox = (cl - cr) / 2 * nw; val oy = (ct - cb) / 2 * nh; val fw = 1 - cl - cr; val fh = 1 - ct - cb
            if (l.bool(135)) shape(l.int(132))?.let { (s, path) -> b.i = b.i.copy(mask = b.i.mask.copy(shape = s, path = path)); b["m.w"] = 1f; b["m.h"] = 1f; if (l.int(132) == 1) b["m.round"] = .25f; l.float(133).let { f -> if (f > 0) b["m.f"] = (f / 100).coerceIn(0f, 1f) } }
            // Size of the item at scale 1 in VidKiln, in the units of the original canvas.
            val iw: Float; val ih: Float
            when { media -> { val sw = (b.i.src?.dw?.takeIf { it > 0 }?.toFloat() ?: nw) * fw; val sh = (b.i.src?.dh?.takeIf { it > 0 }?.toFloat() ?: nh) * fh; val k = min(cw / sw, ch / sh); iw = sw * k; ih = sh * k }
                b.i.kind == Kind.STICKER -> { ih = short * .32f; iw = ih * aspect(b.i.sticker!!) }; area -> { iw = cw; ih = ch }; else -> { iw = 1f; ih = 1f } }
            val split = l.int(116); if (split != 0 && media) { splitScreen(l, b, split, nw, nh); }
            else {
                // [w] and [h] are the size in multiples of the item's own, [x] and [y] the middle of the whole picture.
                class P(val t: Long, val x: Float, val y: Float, val w: Float, val h: Float, val rot: Float, val e: Ez)
                val box = l.msgs(143); val text = b.i.kind == Kind.TEXT
                val pts = l.msgs(108).ifEmpty { listOf(l.msg(115) ?: Pb(ByteArray(0))) }.sortedBy { it.float(101) }.map { q -> val one = q.float(102, 1f); val sx = q.float(107, one).let { if (it == 0f) one else it }; val sy = q.float(108, one).let { if (it == 0f) one else it }
                    P((q.float(101).coerceIn(0f, 1f) * dur).toLong(), q.float(103, cw / 2) / cw - .5f, q.float(104, ch / 2) / ch - .5f, abs(if (text) sx / b.unit else nw * fw * sx / iw).coerceIn(.002f, 60f), abs(if (text) sy / b.unit else nh * fh * sy / ih).coerceIn(.002f, 60f), q.float(105), ease(q.msg(109))) }
                fun put(id: String, g: (P) -> Float) { if (pts.all { abs(g(it) - g(pts[0])) < 1e-5f }) { if (g(pts[0]) != Params.def(id)) b[id] = g(pts[0]) } else b.track(id, pts.map { Triple(it.t, g(it), it.e) }) }
                // The part that was cut out lies beside the picture's middle, by this share of its own size. Where the layer turns or is tracked, that middle becomes the pivot; otherwise the place says it all.
                val ax = ox / (nw * fw); val ay = oy / (nh * fh); val pivot = cut && (box.isNotEmpty() || pts.any { it.rot != pts[0].rot }); if (pivot) { b["px"] = -ax; b["py"] = -ay }
                fun dx(q: P): Float { return ax * iw * q.w }; fun dy(q: P): Float { return ay * ih * q.h }; val ra = if (pivot) 0f else pts[0].rot * PI.toFloat() / 180
                put("x") { it.x + (cos(ra) * dx(it) - sin(ra) * dy(it)) / cw }; put("y") { it.y + (sin(ra) * dx(it) + cos(ra) * dy(it)) / ch }; put("rot") { it.rot }
                // Width and height that change by different amounts need keyframes of their own.
                val r = pts[0].h / pts[0].w; if (pts.all { abs(it.h / it.w / r - 1) < .004f }) { put("scale") { it.w }; if (abs(r - 1) > .004f) b["sy"] = r } else { val s = pts[0].w; b["scale"] = s; put("sx") { it.w / s }; put("sy") { it.h / s } }
                if (box.isNotEmpty()) follow(box, b, ax * iw / cw, ay * ih / ch)
            }
            // Opacity
            val all = (if (l.has(121)) l.int(121, 255) / 255f else 1f) * fade; val ak = l.msgs(142).sortedBy { it.float(1) }; val old = l.msgs(108).filter { it.has(106) }.sortedBy { it.float(101) }
            if (ak.isNotEmpty()) { if (ak.size == 1) b["alpha"] = (ak[0].float(2, 1f) * fade).coerceIn(0f, 1f) else b.track("alpha", ak.map { Triple((it.float(1).coerceIn(0f, 1f) * dur).toLong(), (it.float(2, 1f) * fade).coerceIn(0f, 1f), ease(it.msg(3))) }) }
            else if (old.size > 1 && old.any { it.float(106, 1f) < .999f }) b.track("alpha", old.map { Triple((it.float(101).coerceIn(0f, 1f) * dur).toLong(), (it.float(106, 1f) * all).coerceIn(0f, 1f), LINEAR) }) else (if (old.size == 1) all * old[0].float(106, 1f) else all).let { if (it < .999f) b["alpha"] = it.coerceIn(0f, 1f) }
            // Corner pin: offsets of each corner in picture pixels
            val hk = l.msgs(141).sortedBy { it.float(101) }
            for ((id, n, size) in listOf(Triple("c0x", 102, nw), Triple("c0y", 103, nh), Triple("c1x", 104, nw), Triple("c1y", 105, nh), Triple("c2x", 108, nw), Triple("c2y", 109, nh), Triple("c3x", 106, nw), Triple("c3y", 107, nh))) {
                val part = size * if (id.endsWith("x")) fw else fh; fun g(q: Pb): Float { return (q.float(n) / part).coerceIn(-1f, 1f) }; if (hk.all { abs(g(it)) < 1e-4f }) continue; if (hk.size == 1) b[id] = g(hk[0]) else b.track(id, hk.map { Triple((it.float(101).coerceIn(0f, 1f) * dur).toLong(), g(it), ease(it.msg(110))) }) }
            // Animations
            val draws = b.i.kind == Kind.DRAW; val letters = b.i.kind == Kind.TEXT; fun ok(id: String?) = id?.takeIf { !(it in setOf("stroke", "order") && !draws) && !(it in setOf("letters", "converge", "fountain", "rain") && !letters) }
            fun us(ms: Int, d: Int): Long { return (if (ms in 1..600_000) ms else d) * 1000L }; var i = ok(anims[l.int(109)]); var o = ok(anims[l.int(111)]); var loop = ok(anims[l.int(113)]); var di = us(l.int(110), 1000); var d2 = us(l.int(112), 1000)
            if (i == null && o == null && loop == null) legacy[l.int(106)]?.let { (a, z, r) -> i = a; o = z; loop = r; di = us(l.int(107), 1000); d2 = di }
            if (di + d2 > dur && i != null && o != null) { di = dur / 2; d2 = dur / 2 }
            b.i = b.i.copy(animIn = i?.let { Anim(it, min(di, dur)) }, animOut = o?.let { Anim(it, min(d2, dur)) }, animLoop = loop?.let { Anim(it) }, blend = blends.getOrElse(l.int(136)) { "normal" })
        }

        /** Motion tracking stores how far the followed box moved at each frame. [ox], [oy]: how far a cut-out part lies from the picture's middle at scale 1, which grows with the box. */
        private fun follow(box: List<Pb>, b: Build, ox: Float, oy: Float) {
            val i = b.i; val d = box.map { it to it.int(1) * 1000L - i.start }.filter { it.second in 0..i.dur }.sortedBy { it.second }.distinctBy { it.second }; if (d.size < 2) return
            val step = max(1, d.size / 400); val q = d.filterIndexed { k, _ -> k % step == 0 || k == d.lastIndex }; val base = b.peek()
            fun k(m: Pb): Float { return m.float(4, 1f).coerceIn(.02f, 50f) }; fun out(o: Float, side: String, m: Pb, t: Long): Float { return o * base.v("scale", t) * base.v(side, t) * (k(m) - 1) }
            b.keys("x", q.map { (m, t) -> Key(t, base.v("x", t) + m.float(2) / cw + out(ox, "sx", m, t)) }); b.keys("y", q.map { (m, t) -> Key(t, base.v("y", t) + m.float(3) / ch + out(oy, "sy", m, t)) })
            if (box.any { abs(it.float(4, 1f) - 1) > .004f }) b.keys("scale", q.map { (m, t) -> Key(t, base.v("scale", t) * k(m)) })
        }

        private fun splitScreen(l: Pb, b: Build, kind: Int, nw: Float, nh: Float) {
            fun part(n: Int, whole: Float) = l.int(n).toFloat().takeIf { it > 1 && it < whole } ?: (whole / 2)
            val r = when (kind) { 2 -> part(120, ch).let { floatArrayOf(0f, ch - it, cw, ch) }; 3 -> floatArrayOf(0f, 0f, cw, part(119, ch)); 4 -> floatArrayOf(0f, 0f, part(117, cw), ch); 5 -> part(118, cw).let { floatArrayOf(cw - it, 0f, cw, ch) }; else -> floatArrayOf(0f, 0f, cw, ch) }
            val rw = r[2] - r[0]; val rh = r[3] - r[1]; val s = max(rw / nw, rh / nh); val cx = ((1 - rw / (nw * s)) / 2).coerceIn(0f, .47f); val cy = ((1 - rh / (nh * s)) / 2).coerceIn(0f, .47f); b["cl"] = cx; b["cr"] = cx; b["ct"] = cy; b["cb"] = cy
            b["x"] = (r[0] + r[2]) / 2 / cw - .5f; b["y"] = (r[1] + r[3]) / 2 / ch - .5f; b["scale"] = max(rw / cw, rh / ch).let { if (rw / rh > cw / ch) rw / cw else rh / ch }
        }
        private fun shape(n: Int): Pair<String, List<Float>>? = when (n) { 0, 1 -> "rect" to emptyList(); 2 -> "ellipse" to emptyList(); 3 -> "path" to listOf(0f, 0f, 1f, 1f, 0f, 1f); 4 -> "path" to listOf(0f, 0f, 1f, 0f, 1f, 1f); 5 -> "triangle" to emptyList(); 6 -> "path" to listOf(1f, 0f, 1f, 1f, 0f, 1f); 7 -> "path" to listOf(0f, 0f, 1f, 0f, 0f, 1f); 8 -> "tridown" to emptyList(); 9 -> "heart" to emptyList(); 10 -> "star" to emptyList(); 11 -> "diamond" to emptyList(); 12 -> "octa" to emptyList(); 13 -> "hexa" to emptyList(); 14 -> "penta" to emptyList(); 15 -> "star8" to emptyList(); 16 -> "flower" to emptyList(); 17 -> "ticket" to emptyList(); else -> null }

        /** A layer that is "masked by" a number shows inside the layer that lends its shape to that number. */
        private fun linked(): List<Placed> = made.filter { it.mask == 1 }.groupBy { it.index }.let { lend -> made.map { m -> if (m.mask != 2) m else { val by = lend[m.index].orEmpty().filter { it.item.start < m.item.end && m.item.start < it.item.end }.maxByOrNull { min(it.item.end, m.item.end) - max(it.item.start, m.item.start) }; if (by == null) m else Placed(m.item.copy(maskBy = by.item.id), m.z, m.mask, m.index) } } }.let { l -> val used = l.mapNotNull { it.item.maskBy }.toSet(); l.map { if (it.item.id in used) Placed(it.item.copy(hidden = true), it.z, it.mask, it.index) else it } }

        // ---- text and drawing ----
        /** The text's look, and the part of its scale that went into the font size. */
        private fun text(v: Pb, l: Pb, s0: Float, tr: Pb?): Pair<TextStyle, Float> {
            val own = tr?.bool(110) == true; val f = (if (own) tr!!.str(111) else null) ?: v.str(103).orEmpty(); val name = nameOf(f).substringBeforeLast(".ttf").substringBeforeLast(".otf"); val mine = if (name.isEmpty() || name == "none") "" else font(f) ?: "".also { if (key(name) !in setOf("default", "roboto", "droidsans", "system")) fonts += name }
            val grad = v.ints(118).takeIf { v.bool(117) && it.size >= 2 }; val base = 45f / short
            var t = TextStyle(text = v.str(101).orEmpty().take(10_000), font = mine, size = base, color = grad?.first()?.or(OPAQUE) ?: if (own && tr!!.has(112)) tr.int(112) else v.int(104, -1), gradient = grad?.last()?.or(OPAQUE), align = when (v.int(122)) { 1 -> 0; 2 -> 2; else -> 1 }, bold = v.bool(137), italic = v.bool(136), underline = v.bool(130), strike = v.bool(133),
                spacing = (v.float(131) * .68f).coerceIn(-.3f, 1.5f), leading = (1.1f + v.float(132) * 2).coerceIn(.5f, 3f), outline = if (v.bool(114)) v.int(115, OPAQUE) else null, outlineW = (v.float(134, .15f) * .5f).coerceIn(.01f, .4f),
                shadow = if (v.bool(105)) v.int(106, OPAQUE) else null, shadowBlur = (v.float(126, .1f) * 1.2f).coerceIn(0f, .6f), shadowDist = v.float(124, .1f).coerceIn(0f, .6f), shadowAngle = turn(v.float(123, 225f) + 180), glow = if (v.bool(110)) v.int(111, -1) else null, glowR = (v.float(128, .2f) * 1.25f).coerceIn(.02f, .8f),
                bg = if (v.bool(119)) v.int(120, Int.MIN_VALUE) else null, bgPad = .14f, bgRound = 0f, bgWide = v.bool(121))
            // Their box tells how wide the text was. A small difference is the font, a big one means the text was wrapped.
            val was = l.float(137) * cw / short; var k = 1f; val now = width?.invoke(t.copy(wrap = 4f)) ?: 0f; var wrap = 0f
            if (was > .01f && now > .01f) { val r = was / now; if (r in .7f..1.45f) k = r else if (r < .7f) wrap = was }
            val size = (base * s0 * k).coerceIn(.012f, .6f); val by = size / (base * k); t = t.copy(size = size, wrap = if (t.bgWide) 1f else if (wrap > 0) (wrap * by * short / cw).coerceIn(.08f, 4f) else max(.86f, now * k * by * short / cw * 1.06f).coerceAtMost(6f))
            return t to by
        }
        private fun words(v: Pb, dur: Long): List<Word> {
            val w = v.msg(140)?.msgs(2).orEmpty().map { Triple(it.str(1).orEmpty().trim(), it.float(2), it.float(3)) }.filter { it.first.isNotEmpty() }; if (w.isEmpty()) return emptyList()
            // Seconds or milliseconds, counted from the text or from the start of the recording: whichever fits the layer.
            val first = w.first().second; val last = w.maxOf { it.third }; val unit = if (last - first > dur / 1e6f * 5) 1000f else 1e6f; val shift = if (last * unit > dur * 1.2f) first else 0f
            return w.map { (s, a, z) -> val x = ((a - shift) * unit).toLong().coerceIn(0, dur); Word(x, ((z - shift) * unit).toLong().coerceIn(x, dur), s) }
        }

        private fun strokes(v: Pb): List<Stroke> {
            val out = ArrayList<Stroke>()
            fun add(tool: String, p: List<Float>, color: Int, width: Float, sx: Float, sy: Float) { if (p.size >= 2) out += Stroke(tool, List(p.size / 2 * 2) { i -> p[i] / if (i % 2 == 0) sx else sy }.let { if (it.size == 2) it + it else it }, color, (width / short / if (tool == "eraser") 2.4f else 1f).coerceIn(.0005f, .4f)) }
            val a = v.msgs(104)
            if (a.isNotEmpty()) for (s in a) { val t = s.int(1); if (t == 1) { out.clear(); continue }; val pts = s.msgs(4).flatMap { listOf(it.float(1), it.float(2)) }; val wide = floatArrayOf(3f, 6f, 10f, 16f, 24f, 36f).getOrElse(s.int(3)) { 10f }
                add(when (t) { 2 -> "eraser"; 4 -> "brush"; 5 -> "rectf"; 6 -> "rect"; 7 -> "ovalf"; 8 -> "oval"; 9 -> "cross"; 10 -> "line"; 11 -> "arrow"; 12 -> "arrow2"; else -> "pen" }, pts, s.int(2, -1) or OPAQUE, wide, s.float(5).takeIf { it > 1 } ?: cw, s.float(6).takeIf { it > 1 } ?: ch) }
            else for (s in v.msgs(1)) { if (s.int(1) == 2) { out.clear(); continue }; val pts = s.floats(2); val from = s.int(9, 1) >= 3; val to = s.int(10, 1) >= 3; val straight = s.bool(7)
                add(if (s.bool(6)) "eraser" else when (s.int(8, 1)) { 3, 4 -> "rect"; 5 -> "oval"; 6 -> "cross"; 7, 8 -> "rectf"; 9 -> "ovalf"; else -> if (from && to) "arrow2" else if (from || to) "arrow" else if (straight) "line" else "pen" }, if (from && !to) pts.chunked(2).filter { it.size == 2 }.reversed().flatten() else pts, s.int(3, -1), s.float(4, 10f), cw, ch) }
            return out
        }

        // ---- sound ----
        private val sounds = ArrayList<Item>()
        private fun sound(a: Pb, tr: Pb?) {
            more()
            val path = a.str(112) ?: a.str(113).orEmpty(); val full = a.int(106); val s = source(path, a.str(134) ?: a.str(114), false, 0, 0, full, true, true); val sp = speed(a.int(140, 100)); val from = a.int(107).coerceAtLeast(0); val tied = if (a.bool(126)) null else at[a.long(120) to a.long(121)]
            val start = (tied ?: 0L) + (a.int(101).toLong() + a.int(100)) * 1000; val once = ((full - from - a.int(108)) / sp).toLong(); val loop = a.bool(116); val len = (a.int(102) - a.int(101)).toLong().let { if (it > 0 && (loop || once <= 0 || it <= once + 50)) it else once }
            val b = Build(Item(kind = Kind.AUDIO, name = (a.str(134) ?: a.str(114)).orEmpty().take(200), start = start, dur = if (loop && a.bool(128)) TO_END else (len * 1000).coerceAtLeast(Edit.MIN), src = s, trimIn = from * 1000L, speed = sp, keepPitch = a.bool(141, true), loop = loop, pinned = a.bool(126)))
            b.sound(a, 111, 115, 130, 131, 132, 133, 136, 137, 138); b.envelope(a.ints(123), a.ints(124)); if (tr?.bool(101) == true) b.i = b.i.copy(muted = true); b.gain(tr)
            sounds += fromZero(b.done())
        }

        // ---- pieces ----
        private fun source(path: String, name: String?, image: Boolean, w: Int, h: Int, ms: Int, sound: Boolean, only: Boolean = false): Src {
            media(path)?.let { return if (name.isNullOrBlank() || '.' in it.name) it else it.copy(name = name.take(200)) }
            val n = name?.takeIf { it.isNotBlank() } ?: nameOf(path).ifEmpty { if (only) "Sound" else if (image) "Photo" else "Video" }.let { it.take(200) }; lost[path.ifEmpty { n }] = n
            return Src("missing:" + path.ifEmpty { n }, n, w = if (only) 0 else w.takeIf { it > 0 } ?: 1920, h = if (only) 0 else h.takeIf { it > 0 } ?: 1080, dur = if (image) 0 else ms * 1000L, video = !image && !only, audio = sound && !image, fps = if (image || only) 0f else 30f)
        }
        /** Flat colours are stored as addresses, too. */
        private fun color(s: String): Int? { val h = s.removePrefix("kmm://color/").takeIf { it != s } ?: s.removePrefix("@solid:").takeIf { it != s } ?: return null; val v = h.take(8).toLongOrNull(16) ?: return OPAQUE; return if (h.length <= 6) v.toInt() or OPAQUE else v.toInt() }
        private fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)
        private fun speed(percent: Int) = if (percent <= 0) 1f else (percent / 100f).coerceIn(.05f, 32f)
        private fun turn(a: Float): Float { var r = a % 360; if (r > 180) r -= 360; if (r <= -180) r += 360; return r }
        /** Text the user typed into a title or a text transition. */
        private fun options(c: Pb, items: Int, map: Int): String {
            val a = c.msgs(items).filter { it.int(1) == 0 }.mapNotNull { it.str(3) }.ifEmpty { c.msg(map)?.msgs(1).orEmpty().filter { e -> e.str(1).orEmpty().let { "text" in it || "title" in it || "caption" in it } }.mapNotNull { it.str(2) } }
            return a.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.joinToString("\n").take(10_000)
        }
        private val tones = listOf("a.bri", "a.con", "a.sat", "a.vib", "a.tem", "a.hil", "a.sha", "a.gai", "a.gam", "a.lif", "a.hue")
        private fun tone(m: Pb, i: Int) = if (i == 10) (m.float(11) * 180).coerceIn(-180f, 180f) else m.float(i + 1).coerceIn(-1f, 1f)
        private fun grade(c: Pb, b: Build, one: Int, keys: Int, filter: Int, filterKeys: Int, old: Int, legacy: Int) {
            val k = c.msgs(keys).sortedBy { it.float(1) }; val m = c.msg(one) ?: k.firstOrNull()?.msg(2)
            if (k.size > 1) for (i in tones.indices) { val v = k.map { Triple((it.float(1).coerceIn(0f, 1f) * b.i.dur).toLong(), it.msg(2)?.let { q -> tone(q, i) } ?: 0f, ease(it.msg(3))) }; if (v.any { it.second != 0f }) b.track(tones[i], v) }
            else if (m != null) for (i in tones.indices) tone(m, i).let { if (abs(it) > .001f) b[tones[i]] = it }
            else for (i in 0..2) (c.int(legacy + i) / 255f).coerceIn(-1f, 1f).let { if (it != 0f) b[tones[i]] = it }
            val fk = c.msgs(filterKeys).sortedBy { it.float(1) }; val f = c.msg(filter) ?: fk.firstOrNull()?.msg(2); val id = f?.str(1)?.takeIf { it.isNotEmpty() } ?: c.msg(old)?.str(5)?.takeIf { it.isNotEmpty() }; if (id == null || nameOf(id) == "none") return
            val look = look(nameOf(id)); if (look == null) { tally("nolook"); return }; tally("look"); b.i = b.i.copy(lut = look)
            if (fk.size > 1) b.track("lut", fk.map { Triple((it.float(1).coerceIn(0f, 1f) * b.i.dur).toLong(), (it.msg(2)?.float(2, 1f) ?: 1f).coerceIn(0f, 1f), ease(it.msg(3))) }) else f?.float(2, 1f)?.let { if (it < .999f) b["lut"] = it.coerceIn(0f, 1f) }
        }
        /** Glow, shadow and outline: thirteen fields in the same order in every kind of layer. */
        private fun style(v: Pb, b: Build, n: Int) {
            if (v.bool(n)) { b["g.a"] = 1f; b["g.r"] = (v.float(n + 3, .2f) * .3f).coerceIn(.005f, .3f); b.i = b.i.copy(glowColor = v.int(n + 1, -1) or OPAQUE) }
            if (v.bool(n + 4)) { val c = v.int(n + 5, OPAQUE); b["s.a"] = (c ushr 24).let { if (it == 0) 1f else it / 255f }; b["s.an"] = turn(v.float(n + 6, 225f) + 180); b["s.d"] = (v.float(n + 7, .1f) * .3f).coerceIn(0f, .3f); b["s.b"] = (v.float(n + 9, .1f) * .3f).coerceIn(0f, .2f); b.i = b.i.copy(shadowColor = c or OPAQUE) }
            if (v.bool(n + 10)) { b["o.a"] = 1f; b["o.w"] = (v.float(n + 12, .15f) * .08f).coerceIn(.002f, .08f); b.i = b.i.copy(outlineColor = v.int(n + 11, -1) or OPAQUE) }
        }

        /** An item under construction. */
        private inner class Build(var i: Item) {
            private val props = HashMap<String, Float>(); private val keys = HashMap<String, List<Key>>()
            /** For text: the scale that already went into the font size. */
            var unit = 1f
            operator fun set(id: String, v: Float) { props[id] = v }
            fun keys(id: String, k: List<Key>) { room -= k.size; check(room >= 0) { Pb.BIG }; keys[id] = k }
            /** Keyframes in the original's timing. Curves we have no name for are laid down as short straight pieces. */
            fun track(id: String, all: List<Triple<Long, Float, Ez>>) {
                val every = all.size / 2000 + 1; val k = if (every == 1) all else all.filterIndexed { n, _ -> n % every == 0 || n == all.lastIndex }; val cuts = (4000 / k.size).coerceIn(2, 16); val out = ArrayList<Key>(); for ((n, q) in k.withIndex()) { val (t, v, e) = q; val next = k.getOrNull(n + 1); if (next != null && next.first <= t) continue; if (next == null || e.name != null || v == next.second) { out += Key(t, v, e.name ?: "linear"); continue }
                    for (s in 0 until cuts) out += Key(t + (next.first - t) * s / cuts, v + (next.second - v) * e.at(s / cuts.toFloat())) }
                keys(id, out)
            }
            fun curve(r: Shape, us: Long) { i = i.copy(curve = List(33) { k -> CurvePt(k / 32f, rampSpeed(r.at(k / 32f))) }, span = us, speed = 1f) }
            /** Our smoother version of a ramp takes a little more or less time than theirs; speeds are scaled so the clip neither stops early nor loses its end. */
            fun fit() { if (i.curve.isEmpty()) return; val k = SpeedMap(i.curve, i.span).total.toFloat() / i.dur; if (k in .7f..1.4f) i = i.copy(curve = i.curve.map { it.copy(s = it.s * k) }) }
            /** The volume of the track an item lies on. */
            fun gain(t: Pb?) { if (t == null || !t.has(102)) return; val g = t.int(102) / 100f; this["vol"] = ((props["vol"] ?: 1f) * g).coerceIn(0f, 2f); keys["vol"]?.let { l -> keys["vol"] = l.map { it.copy(v = (it.v * g).coerceIn(0f, 2f)) } } }
            fun sound(c: Pb, vol: Int, mute: Int, l: Int, r: Int, comp: Int, pitch: Int, voice: Int, eq: Int, rev: Int) {
                val v = (c.int(vol, 100) / 100f).coerceIn(0f, 2f); if (v != 1f) this["vol"] = v; val pan = if (c.has(l) || c.has(r)) ((c.int(l, -100) + c.int(r, 100)) / 200f).coerceIn(-1f, 1f) else 0f; if (pan != 0f) this["pan"] = pan
                c.int(comp).let { if (it > 0) this["comp"] = if (it <= 10) .5f else (it / 100f).coerceIn(0f, 1f) }; c.int(pitch).coerceIn(-12, 12).let { if (it != 0) this["pitch"] = it.toFloat() }
                fun name(n: Int, f: (String) -> String?): String { val s = c.str(n)?.takeIf { it.isNotBlank() && nameOf(it) != "none" } ?: return ""; return f(s) ?: "".also { tally("sound") } }
                i = i.copy(muted = c.bool(mute), voice = name(voice, Kine::voice), eq = name(eq, Kine::eq), reverb = name(rev, Kine::reverb))
            }
            /** Volume points in milliseconds and percent. */
            fun envelope(t: List<Int>, v: List<Int>) { val n = min(t.size, v.size); if (n == 0 || (0 until n).all { v[it] == 100 }) return; val base = props["vol"] ?: 1f; val k = (0 until n).map { Key((t[it] * 1000L).coerceAtLeast(0), (v[it] / 100f * base).coerceIn(0f, 2f)) }.sortedBy { it.t }.distinctBy { it.t }; if (k.size == 1) props["vol"] = k[0].v else keys("vol", k) }
            fun chroma(c: Pb, color: Int, first: Int) { i = i.copy(keyColor = c.int(color, 0xFF00FF00.toInt()) or OPAQUE); val fg = c.float(first, .72f).coerceIn(0f, 1f); val bg = c.float(first + 1, .5f).coerceIn(0f, 1f); this["k.lo"] = (bg * .56f).coerceIn(0f, .98f); this["k.hi"] = (fg * .625f).coerceIn(bg * .56f + .02f, 1f) }
            fun peek() = i.copy(props = i.props + props, keys = i.keys + keys)
            fun done() = peek()
        }
        private companion object { const val OPAQUE = 0xFF000000.toInt(); const val TO_END = 3_600_000 * SEC }
    }
}
