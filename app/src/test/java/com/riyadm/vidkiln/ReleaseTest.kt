package com.riyadm.vidkiln

import com.riyadm.vidkiln.update.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReleaseTest {
    private val h = "ab".repeat(32)
    private fun json(code: Long = 1002001, name: String = "1.2.1", file: String = "VidKiln-1.2.1-arm64-v8a.apk", sha: String = h, size: Long = 5, extra: String = "") = """{"versionName":"$name","versionCode":$code,"minSdk":26,"notes":"- First\n**Second**",$extra"apks":{"arm64-v8a":{"file":"$file","sha256":"$sha","size":$size},"universal":{"file":"VidKiln-1.2.1-universal.apk","sha256":"$h","size":9}}}"""
    private fun parse(t: String, current: Long = 1002000, sdk: Int = 34, abis: List<String> = listOf("arm64-v8a", "armeabi-v7a")) = Release.parse(t, current, sdk, abis)

    @Test fun picksTheFileForThisPhone() {
        assertEquals("VidKiln-1.2.1-arm64-v8a.apk", parse(json())!!.file); assertEquals("a chip without its own file gets the universal one", "VidKiln-1.2.1-universal.apk", parse(json(), abis = listOf("riscv64"))!!.file)
        assertEquals("First\nSecond", parse(json())!!.notes); assertEquals("later versions may add fields", 1002001L, parse(json(extra = "\"later\":[1],"))!!.code)
    }
    @Test fun offersOnlyNewerVersionsThatRunHere() { assertNull(parse(json(), current = 1002001)); assertNull(parse(json(), current = 1003000)); assertNull(parse(json(), sdk = 25)) }
    @Test fun refusesAnythingMalformed() {
        for (t in listOf("", "<html>", json(name = "1.2/../x"), json(file = "../evil.apk"), json(file = "a/b.apk"), json(file = "x.zip"), json(sha = "12"), json(size = 0), json(size = Release.MAX_APK + 1))) assertTrue(t.take(60), runCatching { parse(t) }.isFailure)
    }
    @Test fun versionCodesFollowVersionNames() { val (a, b, c) = BuildConfig.VERSION_NAME.split(".").map { it.toInt() }; assertEquals(a * 1_000_000 + b * 1000 + c, BuildConfig.VERSION_CODE) }

    /** The app tells people that only the updater goes online. */
    @Test fun onlyTheUpdaterUsesTheNetwork() {
        val net = Regex("""HttpURLConnection|HttpsURLConnection|openConnection|java\.net\.(URL\b|Socket|http)|okhttp|WebView|DownloadManager|\bSocket\(""")
        val root = File("src/main/java").takeIf { it.exists() } ?: File("app/src/main/java"); val found = root.walk().filter { it.extension == "kt" && net.containsMatchIn(it.readText()) }.map { it.name }.toList(); assertEquals(listOf("Updater.kt"), found)
        val native = File(root.parentFile, "cpp"); val hits = native.walk().filter { it.extension in setOf("c", "cpp", "h") && Regex("""#include\s*<(sys/socket|netinet|curl|arpa)""").containsMatchIn(it.readText()) }.map { it.name }.toList(); assertEquals(emptyList<String>(), hits)
    }
}
