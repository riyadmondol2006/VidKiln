package com.riyadm.vidkiln.model

/** A numeric, keyframable property. */
data class Param(val id: String, val label: String, val min: Float, val max: Float, val def: Float, val unit: String = "", val scale: Float = 1f, val dec: Int = 0) {
    fun show(v: Float): String = "%.${dec}f".format(v * scale) + unit
}

private fun pc(id: String, label: String, min: Float = 0f, max: Float = 1f, def: Float = 0f) = Param(id, label, min, max, def, "", 100f)

/** Registry of every numeric property an item can have. Effect parameters live under "fx.<uid>.<param>". */
object Params {
    val transform = listOf(
        Param("x", "Position X", -1.5f, 1.5f, 0f, "", 100f, 1), Param("y", "Position Y", -1.5f, 1.5f, 0f, "", 100f, 1), Param("z", "Depth Z", -2f, 2f, 0f, "", 100f),
        Param("scale", "Scale", .02f, 8f, 1f, "%", 100f), Param("sx", "Width", .05f, 4f, 1f, "%", 100f), Param("sy", "Height", .05f, 4f, 1f, "%", 100f),
        Param("rot", "Rotation", -1080f, 1080f, 0f, "°", 1f, 1), Param("rx", "Tilt X", -180f, 180f, 0f, "°"), Param("ry", "Tilt Y", -180f, 180f, 0f, "°"),
        Param("px", "Pivot X", -.5f, .5f, 0f, "", 100f), Param("py", "Pivot Y", -.5f, .5f, 0f, "", 100f),
    )
    val opacity = pc("alpha", "Opacity", 0f, 1f, 1f)
    val blur = Param("mblur", "Motion blur", 0f, 1f, 0f, "", 100f)
    val corners = listOf("c0x" to "Top left X", "c0y" to "Top left Y", "c1x" to "Top right X", "c1y" to "Top right Y", "c2x" to "Bottom right X", "c2y" to "Bottom right Y", "c3x" to "Bottom left X", "c3y" to "Bottom left Y").map { Param(it.first, it.second, -1f, 1f, 0f, "", 100f, 1) }
    val crop = listOf(pc("cl", "Left"), pc("ct", "Top"), pc("cr", "Right"), pc("cb", "Bottom")).map { it.copy(max = .95f) }
    val panZoom = listOf(Param("zx", "Pan X", -1f, 1f, 0f, "", 100f), Param("zy", "Pan Y", -1f, 1f, 0f, "", 100f), Param("zoom", "Zoom", .2f, 6f, 1f, "×", 1f, 2), Param("zr", "Angle", -180f, 180f, 0f, "°"))
    val adjust = listOf(
        "exp" to "Exposure", "bri" to "Brightness", "con" to "Contrast", "sat" to "Saturation", "vib" to "Vibrance", "tem" to "Temperature", "tin" to "Tint",
        "hil" to "Highlights", "sha" to "Shadows", "whi" to "Whites", "bla" to "Blacks", "gai" to "Gain", "gam" to "Gamma", "lif" to "Lift",
    ).map { pc("a." + it.first, it.second, -1f, 1f) } + Param("a.hue", "Hue", -180f, 180f, 0f, "°") +
        listOf(pc("a.fad", "Fade"), pc("a.shp", "Sharpen"), pc("a.cla", "Clarity", -1f, 1f), pc("a.gra", "Grain"), pc("a.vig", "Vignette", -1f, 1f))
    val hslBands = listOf("Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta")
    val hsl = hslBands.flatMapIndexed { i, n -> listOf(Param("h.$i.h", "$n hue", -1f, 1f, 0f, "", 100f), Param("h.$i.s", "$n saturation", -1f, 1f, 0f, "", 100f), Param("h.$i.l", "$n lightness", -1f, 1f, 0f, "", 100f)) }
    /** Five-point curves per channel; value is the offset from the identity line. */
    val curves = listOf("m" to "Master", "r" to "Red", "g" to "Green", "b" to "Blue").flatMap { (c, n) -> (0..4).map { Param("cv.$c.$it", "$n ${it * 25}%", -1f, 1f, 0f, "", 100f) } }
    val wheels = listOf("s" to "Shadows", "m" to "Midtones", "h" to "Highlights").flatMap { (z, n) -> listOf("r", "g", "b").map { c -> Param("w.$z.$c", "$n ${c.uppercase()}", -1f, 1f, 0f, "", 100f) } }
    val lut = pc("lut", "Filter strength", 0f, 1f, 1f)
    val chroma = listOf(pc("k.lo", "Background threshold", 0f, 1f, .28f), pc("k.hi", "Foreground threshold", 0f, 1f, .45f), pc("k.spill", "Spill removal", 0f, 1f, .6f), pc("k.curve", "Edge detail", 0f, 1f, .5f), pc("k.choke", "Choke", 0f, 1f, 0f), pc("k.luma", "Luma key", 0f, 1f, 0f))
    val mask = listOf(Param("m.x", "Mask X", -1f, 1f, 0f, "", 100f), Param("m.y", "Mask Y", -1f, 1f, 0f, "", 100f), Param("m.w", "Mask width", .02f, 3f, .7f, "%", 100f), Param("m.h", "Mask height", .02f, 3f, .7f, "%", 100f), Param("m.r", "Mask rotation", -180f, 180f, 0f, "°"), pc("m.f", "Feather"), pc("m.round", "Roundness"))
    val matte = listOf(pc("mt.f", "Edge softness", 0f, 1f, .35f), pc("mt.e", "Edge shift", -1f, 1f, 0f))
    val shadow = listOf(pc("s.a", "Shadow"), Param("s.d", "Distance", 0f, .3f, .03f, "", 100f, 1), Param("s.an", "Angle", -180f, 180f, 45f, "°"), Param("s.b", "Softness", 0f, .2f, .03f, "", 100f, 1))
    val glow = listOf(pc("g.a", "Glow"), Param("g.r", "Glow size", 0f, .3f, .06f, "", 100f, 1))
    val outline = listOf(pc("o.a", "Outline"), Param("o.w", "Outline width", 0f, .08f, .012f, "", 100f, 1))
    val fxMix = pc("fxmix", "All effects", 0f, 1f, 1f)
    val styleMix = pc("style", "Style strength", 0f, 1f, .85f)
    val stab = pc("stab", "Stabilization", 0f, 1f, .6f)
    val upscale = pc("sr", "Quick sharpen", 0f, 1f, 0f)

    val volume = Param("vol", "Volume", 0f, 2f, 1f, "%", 100f)
    val mixer = listOf(volume, Param("gl", "Left", 0f, 2f, 1f, "%", 100f), Param("gr", "Right", 0f, 2f, 1f, "%", 100f), Param("pan", "Balance", -1f, 1f, 0f, "", 100f), Param("pitch", "Pitch", -12f, 12f, 0f, " st", 1f, 1))
    val fades = listOf(Param("fi", "Fade in", 0f, 10f, 0f, " s", 1f, 1), Param("fo", "Fade out", 0f, 10f, 0f, " s", 1f, 1))
    val autoVol = pc("comp", "Auto volume")
    val eq = listOf("31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k").mapIndexed { i, n -> Param("eq$i", "$n Hz", -12f, 12f, 0f, " dB", 1f, 1) }
    val repair = listOf(pc("nr", "Noise reduction"), pc("hum", "De-hum"), pc("ess", "De-esser"))
    val humHz = Param("humhz", "Hum frequency", 50f, 60f, 50f, " Hz")
    val fxAmount = listOf(pc("rev", "Reverb amount", 0f, 1f, .5f), pc("vc", "Voice effect amount", 0f, 1f, 1f))
    val spatial = listOf(Param("sp.az", "Direction", -180f, 180f, 0f, "°"), Param("sp.el", "Height", -90f, 90f, 0f, "°"), Param("sp.d", "Distance", 0f, 10f, 1f, " m", 1f, 1), pc("sp.o", "Occlusion"), pc("sp.s", "Spread"), pc("sp.room", "Room"))
    val duck = listOf(Param("dk.a", "Duck by", -30f, 0f, -12f, " dB"), Param("dk.at", "Attack", .02f, 1f, .15f, " s", 1f, 2), Param("dk.re", "Release", .1f, 3f, .6f, " s", 1f, 2))
    val anim = pc("lv", "Animation strength", 0f, 1f, .5f)

    private val index: Map<String, Param> = (transform + opacity + blur + corners + crop + panZoom + adjust + hsl + curves + wheels + lut + chroma + mask + matte + shadow + glow + outline + fxMix + styleMix + stab + upscale + mixer + fades + autoVol + eq + repair + humHz + fxAmount + spatial + duck + anim).associateBy { it.id }

    /** Filled by the effect registry: "<effectId>.<param>" to its definition. */
    @Volatile var fxLookup: (String) -> Param? = { null }

    fun get(id: String): Param? = index[id]
    fun def(id: String): Float = index[id]?.def ?: 0f
}
