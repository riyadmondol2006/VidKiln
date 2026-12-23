package com.riyadm.vidkiln.engine.gl

import com.riyadm.vidkiln.model.Cube
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Original colour looks, defined by grading parameters and baked to a 3D table on first use.
 * c contrast, s saturation, w warmth, t tint, f fade, g gamma, sh/hi split-tone colours with strength k, v vibrance.
 */
class Look(val id: String, val label: String, val cat: String, val c: Float = 0f, val s: Float = 0f, val w: Float = 0f, val t: Float = 0f, val f: Float = 0f, val g: Float = 0f, val sh: Int = 0, val hi: Int = 0, val k: Float = 0f, val v: Float = 0f, val mono: Float = 0f)

object Looks {
    val cats = listOf("Kiln", "Basic", "Cinema", "Warm", "Cold", "Vivid", "Low saturation", "Mono", "Film", "Food & travel")
    val all: List<Look> = buildList {
        fun a(cat: String, vararg l: Look) = l.forEachIndexed { i, x -> add(Look(cat.lowercase().take(3) + (i + 1), x.label, cat, x.c, x.s, x.w, x.t, x.f, x.g, x.sh, x.hi, x.k, x.v, x.mono)) }
        fun l(n: String, c: Float = 0f, s: Float = 0f, w: Float = 0f, t: Float = 0f, f: Float = 0f, g: Float = 0f, sh: Int = 0, hi: Int = 0, k: Float = 0f, v: Float = 0f, m: Float = 0f) = Look("", n, "", c, s, w, t, f, g, sh, hi, k, v, m)
        a("Kiln", l("Ember", .18f, .1f, .28f, sh = 0x3A1420, hi = 0xFFC27A, k = .35f), l("Terracotta", .08f, -.08f, .32f, .05f, .1f, sh = 0x4A2418, hi = 0xF6D9B8, k = .4f), l("Celadon", .06f, -.12f, -.08f, -.18f, .12f, sh = 0x16342E, hi = 0xE6F2DC, k = .4f), l("Cobalt glaze", .16f, .08f, -.24f, sh = 0x0B1E4A, hi = 0xF2EAD8, k = .4f), l("Raku", .34f, -.2f, .1f, sh = 0x0F1614, hi = 0xF2C48C, k = .45f), l("Bone china", -.06f, -.18f, .06f, f = .16f, g = .1f, sh = 0x3B3640, hi = 0xFFFAF0, k = .3f), l("Ash", .1f, -.45f, .04f, f = .14f, sh = 0x2A2A2E, hi = 0xEDE7DD, k = .3f), l("Salt fire", .22f, .02f, .16f, .06f, .04f, sh = 0x1C2A2E, hi = 0xFFD9A0, k = .45f))
        a("Basic", l("Clean", .08f, .06f, v = .15f), l("Bright", .02f, .05f, g = .16f), l("Soft", -.14f, -.02f, .04f, f = .08f), l("Crisp", .24f, .04f), l("Punch", .28f, .16f, v = .1f), l("Airy", -.08f, -.06f, .02f, f = .1f, g = .22f), l("Deep", .2f, .08f, g = -.16f), l("Matte", -.05f, -.1f, f = .2f), l("Neutral pop", .14f, .02f, v = .3f), l("Gentle S", .16f), l("Milk", -.18f, -.12f, .03f, f = .18f, g = .14f), l("Studio", .12f, -.03f, -.03f, g = .06f), l("Lift", -.1f, .02f, f = .06f, g = .2f), l("Shade", .1f, -.05f, -.04f, g = -.2f), l("Pearl", -.04f, -.15f, .05f, .04f, .1f, .12f), l("Natural", .05f, .03f, .04f, v = .1f), l("Contrast +", .42f), l("Fade light", -.1f, -.1f, f = .28f), l("Rose tint", .04f, 0f, .04f, .16f, .05f), l("Green tint", .04f, 0f, 0f, -.16f, .05f), l("Silver", .15f, -.35f, -.03f), l("Glow skin", -.02f, .04f, .1f, .05f, .02f, .12f))
        a("Cinema", l("Teal & orange", .2f, .06f, .02f, sh = 0x0C3A44, hi = 0xFFC48A, k = .55f), l("Blockbuster", .32f, .02f, sh = 0x0A2A3A, hi = 0xFFB46E, k = .6f), l("Noir color", .4f, -.35f, -.05f, g = -.1f, sh = 0x0A0E1A, hi = 0xE8E0D0, k = .35f), l("Neon city", .22f, .22f, -.1f, .14f, sh = 0x1A0A4A, hi = 0x7FE8FF, k = .45f), l("Desert epic", .18f, -.05f, .36f, sh = 0x3A2410, hi = 0xFFE0A8, k = .45f), l("Matrix", .24f, -.15f, -.05f, -.3f, sh = 0x04200E, hi = 0xD8F5C8, k = .5f), l("Moonlight", .14f, -.2f, -.34f, g = -.1f, sh = 0x081028, hi = 0xC8D8FF, k = .5f), l("Western", .16f, -.12f, .3f, .04f, .08f, sh = 0x3A2A14, hi = 0xF8E2B0, k = .4f), l("Thriller", .3f, -.3f, -.14f, -.08f, sh = 0x0E1C1C, hi = 0xD0DCC8, k = .4f), l("Romance", -.04f, .02f, .14f, .14f, .1f, sh = 0x4A2438, hi = 0xFFE4D0, k = .35f), l("Sci-fi", .26f, -.08f, -.28f, .04f, sh = 0x06183A, hi = 0xBFF0FF, k = .5f), l("Bleach", .45f, -.5f))
        a("Warm", l("Golden hour", .1f, .1f, .34f, sh = 0x4A2410, hi = 0xFFE09A, k = .3f), l("Honey", .05f, .08f, .26f), l("Autumn", .14f, .02f, .3f, .04f, sh = 0x3C1E10, hi = 0xFFD28A, k = .3f), l("Candle", .08f, 0f, .42f, g = -.08f), l("Peach", -.04f, .04f, .2f, .1f, .06f, .08f), l("Amber", .2f, .06f, .38f), l("Sunday", -.06f, -.06f, .18f, f = .12f), l("Toast", .16f, -.14f, .28f, sh = 0x30180C, hi = 0xF8E0C0, k = .35f), l("Apricot", .02f, .1f, .24f, .06f, .03f, .1f), l("Savanna", .18f, .04f, .32f, -.05f), l("Copper", .22f, -.1f, .3f, .08f, sh = 0x2A1210, hi = 0xFFC49A, k = .4f), l("Late summer", .06f, .12f, .22f, f = .06f))
        a("Cold", l("Ice", .1f, -.05f, -.3f, g = .08f), l("Nordic", .06f, -.2f, -.2f, f = .08f), l("Deep sea", .16f, .06f, -.36f, -.08f, sh = 0x062038, hi = 0xD8F4F8, k = .35f), l("Winter", .04f, -.25f, -.26f, f = .06f, g = .12f), l("Steel", .22f, -.3f, -.18f), l("Blue hour", .1f, .02f, -.32f, .08f, sh = 0x101A48, hi = 0xF2D8E0, k = .35f), l("Mint", -.02f, .02f, -.14f, -.14f, .06f, .08f), l("Glacier", .18f, -.1f, -.34f), l("Fogbound", -.16f, -.28f, -.12f, f = .18f), l("Midnight", .2f, -.05f, -.3f, g = -.22f), l("Aqua", .08f, .12f, -.22f, -.06f))
        a("Vivid", l("Pop", .2f, .32f, v = .2f), l("Tropical", .14f, .3f, .1f, -.04f, v = .25f), l("Candy", .06f, .34f, .02f, .12f, .02f, .08f), l("Electric", .28f, .38f, -.08f, .06f), l("Festival", .22f, .34f, .12f), l("Lush", .12f, .24f, 0f, -.1f, v = .3f), l("Carnival", .18f, .44f, .06f, .05f), l("Jewel", .3f, .28f, -.05f, g = -.1f))
        a("Low saturation", l("Muted", .04f, -.3f), l("Dusty", -.06f, -.32f, .1f, f = .1f), l("Overcast", -.02f, -.4f, -.08f, f = .08f), l("Linen", -.08f, -.3f, .12f, f = .12f, g = .1f), l("Concrete", .16f, -.5f, -.03f), l("Washed", -.16f, -.35f, .02f, f = .2f), l("Sage", 0f, -.3f, .02f, -.12f, .1f), l("Mocha", .1f, -.38f, .2f, .04f, .06f), l("Slate", .12f, -.42f, -.14f), l("Quiet", -.05f, -.25f, .04f, .02f, .06f), l("Driftwood", .06f, -.36f, .16f, -.03f, .1f), l("Pebble", .02f, -.45f, .05f, f = .08f, g = .06f), l("Old denim", .1f, -.28f, -.16f, .02f, .08f))
        a("Mono", l("Mono", .08f, m = 1f), l("Mono high", .45f, m = 1f), l("Mono soft", -.14f, f = .12f, m = 1f), l("Ink", .6f, g = -.16f, m = 1f), l("Silver print", .2f, sh = 0x1A1C22, hi = 0xF6F2EA, k = .3f, m = 1f), l("Sepia tone", .08f, sh = 0x2E1A0A, hi = 0xF8E6C4, k = .6f, m = 1f), l("Cyanotype", .16f, sh = 0x0A2A52, hi = 0xEAF4FA, k = .75f, m = 1f), l("Selenium", .24f, sh = 0x221428, hi = 0xF0EAE8, k = .4f, m = 1f), l("Fog mono", -.2f, f = .24f, g = .1f, m = 1f), l("Newsprint", .3f, f = .1f, sh = 0x201E1A, hi = 0xF0EAD8, k = .4f, m = 1f))
        a("Film", l("Portrait 400", -.02f, -.04f, .1f, .04f, .06f, .06f, 0x2A2E3A, 0xFFF0DC, .25f), l("Gold 200", .1f, .1f, .2f, 0f, .05f, 0f, 0x3A2A1A, 0xFFEBB0, .3f), l("Slide 50", .3f, .26f, .03f, .02f, v = .1f), l("Superia", .1f, .06f, -.02f, -.08f, .06f, 0f, 0x14302A, 0xFFF0E0, .25f), l("Expired", -.06f, -.1f, .12f, .12f, .18f, 0f, 0x3A1E4A, 0xF8F0B8, .45f), l("Instant", -.02f, -.1f, .08f, -.04f, .18f, .06f, 0x24384A, 0xFFF4D8, .4f), l("Tungsten", .12f, .02f, -.22f, .03f, .03f, 0f, 0x0C2038, 0xFFDFB8, .4f), l("Cross film", .3f, .16f, .04f, -.12f, 0f, 0f, 0x0A2444, 0xF8F8A8, .45f), l("70s", -.04f, -.05f, .26f, .04f, .16f, 0f, 0x40281A, 0xFFE8B0, .4f), l("90s disposable", .16f, .08f, .06f, .04f, .06f, .04f, 0x1E2440, 0xFFF0D0, .3f))
        a("Food & travel", l("Fresh", .08f, .16f, .04f, -.04f, g = .1f, v = .2f), l("Bakery", .06f, .06f, .24f, .02f, .02f, .1f), l("Sashimi", .14f, .12f, -.1f, .04f, g = .08f), l("Spice", .2f, .2f, .22f), l("Beach", .06f, .14f, .08f, -.03f, g = .14f, sh = 0x0A3A4A, hi = 0xFFF0CC, k = .25f), l("Forest", .12f, .06f, -.02f, -.12f, sh = 0x0C2418, hi = 0xF4F0C8, k = .35f), l("Old town", .1f, -.1f, .18f, f = .08f, sh = 0x2E2030, hi = 0xFFE4BC, k = .35f), l("Alpine", .16f, .08f, -.14f, g = .06f, v = .15f))
    }
    private val index = all.associateBy { it.id }
    fun get(id: String) = index[id]

    fun bake(l: Look, n: Int = 33): Cube = Cube.build(n) { r0, g0, b0, o ->
        var r = r0; var g = g0; var b = b0; val gm = 2f.pow(-l.g * 1.4f); r = r.pow(gm); g = g.pow(gm); b = b.pow(gm)
        r *= 1 + l.w * .3f; b *= 1 - l.w * .34f; g *= 1 - l.t * .16f; r *= 1 + l.t * .1f; b *= 1 + l.t * .1f
        fun ct(x: Float): Float { val c = x.coerceIn(0f, 1f); return if (l.c >= 0) c + (c * c * (3 - 2 * c) - c) * l.c * 1.7f else c + (.5f - c) * -l.c * .5f }
        r = ct(r); g = ct(g); b = ct(b)
        var y = r * .2126f + g * .7152f + b * .0722f; val sat = max(r, max(g, b)) - min(r, min(g, b)); val k = max(0f, (1 + l.s * 1.2f) * (1 + l.v * (1 - sat))) * (1 - l.mono)
        r = y + (r - y) * k; g = y + (g - y) * k; b = y + (b - y) * k
        if (l.k > 0) {
            y = (r * .2126f + g * .7152f + b * .0722f).coerceIn(0f, 1f); val a = (1 - y) * (1 - y) * l.k; val h = y * y * l.k * .8f
            fun tone(c: Float, s: Int, hh: Int): Float { val sc = s / 255f; val hc = hh / 255f; val x = c + (sc + c * (1 - sc) * .72f - c) * a; return x + (x * hc - x) * h }
            r = tone(r, l.sh shr 16 and 255, l.hi shr 16 and 255); g = tone(g, l.sh shr 8 and 255, l.hi shr 8 and 255); b = tone(b, l.sh and 255, l.hi and 255)
        }
        o[0] = r * (1 - l.f * .62f) + l.f * .3f; o[1] = g * (1 - l.f * .62f) + l.f * .29f; o[2] = b * (1 - l.f * .62f) + l.f * .31f
    }
}
