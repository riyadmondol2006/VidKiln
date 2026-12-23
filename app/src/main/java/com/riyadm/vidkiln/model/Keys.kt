package com.riyadm.vidkiln.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Pure keyframe edits behind the timeline's diamonds and volume points. Times are item-relative. */
object KeyEdit {
    /** Least distance between two keys of one property. [Edit] treats anything closer as the same key. */
    const val GAP = Edit.KEY_SNAP + 1

    /** Index of the key closest to [t] that still counts as being at [t], or -1. */
    private fun List<Key>.near(t: Long): Int { var b = -1; var d = GAP; for (i in indices) { val e = abs(this[i].t - t); if (e < d) { d = e; b = i } }; return b }

    /** Distinct key times, leaving out the property [skip]. */
    fun times(it: Item, skip: String? = null): List<Long> = if (skip == null || skip !in it.keys) Edit.keyTimes(it) else it.keys.filterKeys { id -> id != skip }.values.flatten().map { k -> k.t }.distinct().sorted()

    /**
     * Where the keys at [from] land when dragged to [to]: inside the item and at least [GAP] away from the next key of each moved property.
     * Keys that already sit closer than that can move apart but never closer. Returns [from] when no key of [ids] is there.
     */
    fun target(it: Item, from: Long, to: Long, ids: Set<String> = it.keys.keys): Long {
        var lo = 0L; var hi = it.dur; var any = false; val at = from.coerceIn(0, it.dur)
        for (id in ids) { val l = it.keys[id] ?: continue; val n = l.near(from); if (n < 0) continue; any = true; if (n > 0) lo = max(lo, l[n - 1].t + GAP); if (n < l.lastIndex) hi = min(hi, l[n + 1].t - GAP) }
        return if (any) to.coerceIn(min(lo, at), max(hi, at)) else from
    }

    /** Moves every key at [from] to [to] as one, keeping values and easing. Returns [it] itself when nothing changes. */
    fun move(it: Item, from: Long, to: Long, ids: Set<String> = it.keys.keys): Item {
        val t = target(it, from, to, ids); if (t == from) return it
        return it.copy(keys = it.keys.mapValues { (id, l) -> val n = if (id in ids) l.near(from) else -1; if (n < 0) l else l.toMutableList().also { m -> m[n] = m[n].copy(t = t) } })
    }

    /** Drags the single key of [id] at [from] to another time and value. Other properties stay where they are. */
    fun drag(it: Item, id: String, from: Long, to: Long, v: Float): Item {
        val l = it.keys[id] ?: return it; val n = l.near(from); if (n < 0) return it
        val k = l[n].copy(t = target(it, from, to, setOf(id)), v = v); return if (k == l[n]) it else it.copy(keys = it.keys + (id to l.toMutableList().also { m -> m[n] = k }))
    }

    /** Adds a key holding the value the curve already has at [rel]. Does nothing when a key is there. */
    fun add(it: Item, id: String, rel: Long): Item { val t = rel.coerceIn(0, it.dur); return if ((it.keys[id]?.near(t) ?: -1) >= 0) it else Edit.addKey(it, id, t) }
}
