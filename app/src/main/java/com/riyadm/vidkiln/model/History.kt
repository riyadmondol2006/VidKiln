package com.riyadm.vidkiln.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** Undo stack. Snapshots share structure, so hundreds of steps stay cheap. The tail is saved with the project. */
class History(initial: Project, saved: List<Step> = emptyList()) {
    @Serializable data class Step(val label: String, val project: Project)

    /** Saved steps are used only if they lead to [initial]. A rename on the home screen is carried into every step. */
    private val steps = ArrayList<Step>().apply {
        val s = if (saved.isEmpty() || saved.last().project.name == initial.name) saved else saved.map { it.copy(project = it.project.copy(name = initial.name)) }
        if (s.isNotEmpty() && s.last().project.copy(modified = initial.modified) == initial) addAll(s) else add(Step("Opened", initial))
    }
    var index = steps.lastIndex; private set
    private var mergeKey: String? = null
    val now: Project get() = steps[index].project
    val canUndo get() = index > 0
    val canRedo get() = index < steps.lastIndex
    val labels: List<String> get() = steps.map { it.label }

    /** Records a step. Consecutive pushes with the same non-null [merge] key collapse into one (slider drags). */
    fun push(label: String, p: Project, merge: String? = null) {
        if (p === now) return
        while (steps.lastIndex > index) steps.removeAt(steps.lastIndex)
        if (merge != null && merge == mergeKey && index > 0) steps[index] = Step(label, p) else { steps += Step(label, p); if (steps.size > MAX) steps.removeAt(0) }
        index = steps.lastIndex; mergeKey = merge
    }
    fun endMerge() { mergeKey = null }
    fun undo(): Project { mergeKey = null; if (canUndo) index--; return now }
    fun redo(): Project { mergeKey = null; if (canRedo) index++; return now }
    fun jump(i: Int): Project { mergeKey = null; index = i.coerceIn(0, steps.lastIndex); return now }

    /** Rewrites every step in place, for background results such as preview copies that are not edits. Undo and redo stay as they are. */
    fun amend(f: (Project) -> Project) { for (i in steps.indices) { val s = steps[i]; val q = f(s.project); if (q !== s.project) steps[i] = s.copy(project = q) } }

    /** The last [keep] steps, fewer in big projects: this is written on every autosave. */
    fun encode(keep: Int = 30): String {
        var from = index; var n = 0
        while (from > 0 && index + 1 - from < keep) { n += steps[from - 1].project.run { main.size + layers.size + audio.size }; if (n > 4000) break; from-- }
        return Project.json.encodeToString(ListSerializer(Step.serializer()), steps.subList(from, index + 1))
    }

    companion object {
        const val MAX = 400
        fun decode(s: String): List<Step> = Project.json.decodeFromString(ListSerializer(Step.serializer()), s)
    }
}
