package com.riyadm.vidkiln.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** `update.json`, which every GitHub release carries. Written by `.github/scripts/release-files.sh`. */
@Serializable data class Manifest(val versionName: String, val versionCode: Long, val minSdk: Int = 26, val notes: String = "", val apks: Map<String, Apk> = emptyMap()) {
    @Serializable data class Apk(val file: String, val sha256: String, val size: Long)
}

/** A newer version, with the one APK that fits this phone. */
data class Release(val name: String, val code: Long, val notes: String, val file: String, val sha256: String, val size: Long) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val version = Regex("\\d{1,4}(\\.\\d{1,4}){1,3}"); private val safe = Regex("[A-Za-z0-9._-]{1,120}\\.apk"); private val hash = Regex("[0-9a-fA-F]{64}")
        const val MAX_APK = 400L * 1024 * 1024

        /** Null when [text] offers nothing newer than [current] for this phone. Anything malformed is an error, so it is never mistaken for "up to date". */
        fun parse(text: String, current: Long, sdk: Int, abis: List<String>): Release? {
            val m = json.decodeFromString<Manifest>(text); require(version.matches(m.versionName)) { "bad version" }
            if (m.versionCode <= current || sdk < m.minSdk) return null
            val a = (abis + "universal").firstNotNullOfOrNull { m.apks[it] } ?: return null
            require(safe.matches(a.file) && ".." !in a.file && hash.matches(a.sha256) && a.size in 1..MAX_APK) { "bad file entry" }
            return Release(m.versionName, m.versionCode, notes(m.notes), a.file, a.sha256.lowercase(), a.size)
        }
        /** Plain short lines, whatever Markdown the release was written in. */
        fun notes(s: String): String = s.lineSequence().map { it.trim().trimStart('#').trim().removePrefix("- ").removePrefix("* ").replace("**", "").replace("`", "") }.filter { it.isNotEmpty() && !it.startsWith("<!--") }.take(12).joinToString("\n").take(900)
    }
}
