package com.riyadm.vidkiln.engine.ai

import android.content.Context
import com.riyadm.vidkiln.model.Word
import java.io.File
import java.util.Locale

/** Offline speech recognition (whisper.cpp). A small multilingual model ships with the app; larger ones can be imported. */
class Whisper(c: Context, modelName: String? = null, private val progress: (Int) -> Unit) {
    private external fun nOpen(path: String): Long
    private external fun nClose(h: Long)
    private external fun nCancel()
    private external fun nRun(h: Long, pcm: FloatArray, lang: String, translate: Boolean, threads: Int): Array<ByteArray>
    private external fun nDetected(h: Long): String
    @Suppress("unused") private fun onProgress(p: Int) = progress(p)

    private val h: Long
    init {
        lib
        val f = modelName?.let { File(models(c), it) }?.takeIf { it.exists() } ?: File(models(c), BUNDLED).also { d -> if (!d.exists()) { val t = File(d.path + ".tmp"); c.assets.open("models/$BUNDLED").use { i -> t.outputStream().use { o -> i.copyTo(o) } }; t.renameTo(d) } }
        h = nOpen(f.path); check(h != 0L) { "This speech model could not be opened" }
    }
    /** [pcm] is 16 kHz mono. Returns sentences made of timed words. */
    fun run(pcm: FloatArray, lang: String, translate: Boolean): List<List<Word>> {
        val out = ArrayList<List<Word>>(); var cur = ArrayList<Word>()
        for (b in nRun(h, pcm, lang, translate, Runtime.getRuntime().availableProcessors().coerceIn(2, 6))) {
            if (b.isEmpty()) { if (cur.isNotEmpty()) out += cur; cur = ArrayList(); continue }
            val p = String(b, Charsets.UTF_8).split('\t', limit = 3); val s = p[2].trim(); if (s.isEmpty() || s.startsWith("[") || s.startsWith("(")) continue
            val a = p[0].toLong() * 1000; cur += Word(a, maxOf(p[1].toLong() * 1000, a + 60_000), s)
        }
        if (cur.isNotEmpty()) out += cur; return out
    }
    fun cancel() = nCancel()
    fun language(): String = nDetected(h)
    fun close() = nClose(h)

    companion object {
        const val BUNDLED = "ggml-tiny-q5_1.bin"
        fun models(c: Context) = File(c.filesDir, "speech").apply { mkdirs() }
        private val lib: Unit by lazy { val f = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault(""); val v82 = "aarch64" in System.getProperty("os.arch").orEmpty() && "asimddp" in f && "asimdhp" in f; runCatching { System.loadLibrary(if (v82) "vkwhisper_v82" else "vkwhisper") }.getOrElse { System.loadLibrary("vkwhisper") } }
        val languages: List<Pair<String, String>> = listOf("auto") .map { it to "Detect automatically" } + "en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta no th ur hr bg lt la mi ml cy sk te fa lv bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw gl mr pa si km sn yo so af oc ka be tg sd gu am yi lo uz fo ht ps tk nn mt sa lb my bo tl mg as tt haw ln ha ba jw su".split(" ").map { it to Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH).ifEmpty { it } }.sortedBy { it.second }
    }
}
