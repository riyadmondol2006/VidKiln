package com.riyadm.vidkiln.ui

/** Filters for the bundled music and sound effects. */
object SoundTags {
    /** Moods are read from how lively and how bright a track is, so a new track with those two numbers sorts itself. */
    private val moods: List<Pair<String, (Float, Float) -> Boolean>> = listOf("Calm" to { e, _ -> e < .35f }, "Easygoing" to { e, _ -> e in .35f..<.6f }, "Lively" to { e, _ -> e >= .6f }, "Bright" to { _, b -> b >= .6f }, "Dark" to { _, b -> b <= .3f })
    val music: List<String> = moods.map { it.first }
    fun mood(track: String, mood: String): Boolean { val (e, b) = EditorModel.MusicMood[track] ?: return false; return moods.find { it.first == mood }?.second?.invoke(e, b) == true }
    fun moodsOf(track: String): List<String> = music.filter { mood(track, it) }

    private val sets = linkedMapOf(
        "Movement" to listOf("Slide down", "Slide up", "Swish", "Swoosh reverse", "Whoosh deep", "Whoosh fast", "Whoosh soft"),
        "Hits and risers" to listOf("Boom", "Cinematic hit", "Downlifter", "Drum roll", "Impact", "Riser", "Riser short"),
        "Interface" to listOf("Click", "Countdown beep", "Ding", "Error buzz", "Mouse click", "Notification", "Pop", "Success", "Typing"),
        "Fun" to listOf("Applause", "Ba dum tss", "Boing", "Bubble", "Coin", "Fail", "Laser", "Level up", "Magic", "Record scratch", "Sparkle"),
        "Everyday" to listOf("Alarm", "Camera shutter", "Clock tick", "Heartbeat", "Phone ring"),
        "Nature" to listOf("Kiln fire", "Ocean", "Rain", "Thunder", "Wind"),
        "Glitch" to listOf("Glitch", "Static", "Tape stop"),
    )
    private const val OTHER = "Other"
    val sorted: Map<String, List<String>> get() = sets
    fun group(sound: String): String = sets.entries.find { sound in it.value }?.key ?: OTHER
    /** The groups that hold something. A sound nobody sorted yet still shows up, under "Other". */
    fun groups(sounds: List<String>): List<String> { val used = sounds.map(::group).toSet(); return (sets.keys + OTHER).filter { it in used } }
}
