package com.riyadm.vidkiln.engine.media

import android.content.Context
import android.database.Cursor
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import com.riyadm.vidkiln.model.Src
import java.io.File

/** Reads size, duration, frame rate and track layout of a media file. */
object Probe {
    fun src(c: Context, uri: String): Src? = runCatching {
        var name = uri.substringAfterLast('/'); var size = 0L
        if (uri.startsWith("content:")) c.contentResolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { q: Cursor -> if (q.moveToFirst()) { name = q.getString(0) ?: name; size = if (q.isNull(1)) 0 else q.getLong(1) } } else if (uri.startsWith("/")) size = File(uri).length()
        val mime = if (uri.startsWith("content:")) c.contentResolver.getType(Uri.parse(uri)) ?: "" else guess(uri)
        // The system photo picker hides real names behind numbers.
        if (uri.startsWith("content:") && name.substringBeforeLast('.').all { it.isDigit() }) name = if (mime.startsWith("image/")) "Photo" else if (mime.startsWith("audio/")) "Audio" else "Video"
        if (mime.startsWith("image/")) image(c, uri, name, size, mime) else media(c, uri, name, size, mime) ?: image(c, uri, name, size, mime)
    }.getOrNull()

    private fun guess(u: String) = when (u.substringAfterLast('.').lowercase()) { "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; "mp4" -> "video/mp4"; "m4a" -> "audio/mp4"; "wav" -> "audio/wav"; "ogg" -> "audio/ogg"; else -> "" }

    private fun image(c: Context, uri: String, name: String, size: Long, mime: String): Src? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; openStream(c, uri).use { BitmapFactory.decodeStream(it, null, o) }; if (o.outWidth <= 0) return null
        val e = runCatching { openStream(c, uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } }.getOrDefault(1); val turn = e in 5..8; val gif = (o.outMimeType ?: mime) == "image/gif"; val webp = o.outMimeType == "image/webp" && runCatching { openStream(c, uri).use { s -> val h = ByteArray(24); var n = 0; while (n < 24) { val k = s.read(h, n, 24 - n); if (k < 0) break; n += k }; WebpAnim.animated(h) } }.getOrDefault(false); val dur = if (gif) (Images.gif(c, uri)?.duration() ?: 0) * 1000L else if (webp) (WebpAnim.of(c, uri)?.length ?: 0) * 1000L else 0L
        return Src(uri, name, if (turn) o.outHeight else o.outWidth, if (turn) o.outWidth else o.outHeight, 0, dur, size = size, mime = o.outMimeType ?: mime, hdr = dur == 0L && runCatching { Images.isHdr(c, uri, o.outColorSpace) }.getOrDefault(false), animated = dur > 0)
    }
    /** Time of the last sample, for recordings that were never finalised and do not say how long they are, such as WebM from a browser. */
    private fun tail(ex: MediaExtractor): Long { var e = 0L; do e = maxOf(e, ex.sampleTime) while (ex.advance()); return e }
    private fun media(c: Context, uri: String, name: String, size: Long, mime: String): Src? {
        val ex = MediaExtractor(); try {
            runCatching { ex.open(c, uri) }.onFailure { return null }; val v = ex.track("video/"); val a = ex.track("audio/"); if (v < 0 && a < 0) return null; var dur = 0L; for (i in 0 until ex.trackCount) dur = maxOf(dur, ex.getTrackFormat(i).long(MediaFormat.KEY_DURATION)); if (v < 0 && dur <= 0) { ex.selectTrack(a); dur = tail(ex) }; if (v < 0) return Src(uri, name, dur = dur, audio = true, size = size, mime = mime.ifEmpty { "audio/*" })
            val f = ex.getTrackFormat(v); var fps = f.int(MediaFormat.KEY_FRAME_RATE).toFloat()
            // Measured timestamps beat the header for phone footage with a variable rate.
            ex.selectTrack(v); val ts = ArrayList<Long>(); while (ts.size < 60) { val t = ex.sampleTime; if (t < 0) break; ts += t; if (!ex.advance()) break }; ts.sort(); if (ts.size > 8) { val m = (ts.last() - ts.first()) / (ts.size - 1f); if (m > 0) (1e6f / m).let { r -> if (fps <= 0 || kotlin.math.abs(r - fps) > 2) fps = r } }
            if (dur <= 0 && ts.isNotEmpty()) dur = maxOf(ts.last(), tail(ex)) + if (fps > 0) (1e6f / fps).toLong() else 0
            return Src(uri, name, f.int(MediaFormat.KEY_WIDTH), f.int(MediaFormat.KEY_HEIGHT), f.int(MediaFormat.KEY_ROTATION), dur, true, a >= 0, fps.coerceIn(1f, 480f).let { if (it <= 1f) 30f else it }, size, mime.ifEmpty { "video/*" }, hdr = f.tone() in 1..2, alpha = Alpha.kind(c, uri))
        } finally { ex.release() }
    }
}
