package com.riyadm.vidkiln

import com.riyadm.vidkiln.engine.gl.*
import org.junit.Test
import java.io.File

/** Writes every shader the app can build so tools/check_shaders.sh can compile them on the host. */
class ShaderDump {
    @Test fun dump() {
        val d = File("build/shaders").apply { deleteRecursively(); mkdirs() }
        fun w(n: String, s: String) = File(d, "$n.frag").writeText(s)
        Effects.all.forEach { w("fx_${it.id}", Effects.source(it)) }; Effects.backgrounds.forEach { w("bg_${it.id}", Effects.source(it)) }
        Transitions.all.forEach { w("tr_${it.id}", Transitions.source(it)) }
        val f = listOf("SHARP", "CHROMA", "ADJ", "HSL", "CURVE", "LUT", "STAB", "BLEND2")
        w("content_0", Shaders.content(emptySet())); f.forEach { w("content_$it", Shaders.content(setOf(it))) }; w("content_all", Shaders.content(f.toSet()))
        w("composite", Shaders.COMPOSITE); w("copy", Shaders.COPY); w("out", Shaders.OUT); w("blur", Shaders.BLUR); w("style", Shaders.STYLE); w("blend", Shaders.BLEND); w("flow", Shaders.FLOW); w("warp", Shaders.WARP)
        File(d, "full.vert").writeText(Shaders.FULL); File(d, "quad.vert").writeText(Shaders.QUAD)
        check(Effects.all.map { it.id }.toSet().size == Effects.all.size); check(Effects.all.all { it.params.size <= 8 }); check(Looks.all.map { it.id }.toSet().size == Looks.all.size)
        println("${Effects.all.size} effects, ${Effects.backgrounds.size} backgrounds, ${Transitions.all.size} transitions, ${Looks.all.size} looks")
        Looks.all.forEach { l -> val c = Looks.bake(l, 9); val top = c.data.takeLast(3).map { it.toInt() and 255 }; check(top.max() > 150) { "${l.label} crushes white: $top" } }
    }
}
