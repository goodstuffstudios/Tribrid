package moe.shizuku.manager.fit

/** A task from `am stack list`. [bounds] = left, top, right, bottom. */
data class TaskLine(val id: Int, val pkg: String, val bounds: List<Int>, val visible: Boolean, val mode: String, val standard: Boolean, /** Shares the screen, as in split screen. */ val shared: Boolean)

private val BLOCK = Regex("^(?:RootTask|Stack) id=\\d+")
private val TASK = Regex("""^\s+taskId=(\d+): ([^/\s]+)/\S* bounds=\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)].*visible=(true|false)""")

/** Topmost first. */
fun parseTasks(list: String): List<TaskLine> {
    val found = ArrayList<TaskLine>()
    var mode = ""
    var standard = false
    var block = ArrayList<TaskLine>()
    fun close() { found += if (block.size > 1) block.map { it.copy(shared = true) } else block; block = ArrayList() }
    for (line in list.lineSequence()) {
        if (BLOCK.containsMatchIn(line)) { close(); mode = ""; standard = false; continue }
        Regex("mWindowingMode=([a-z-]+)").find(line)?.let { mode = it.groupValues[1] }
        if ("mActivityType=" in line) standard = "mActivityType=standard" in line
        TASK.find(line)?.let { m ->
            val v = m.groupValues
            block += TaskLine(v[1].toInt(), v[2], v.subList(3, 7).map { it.toInt() }, v[7] == "true", mode, standard, false)
        }
    }
    close()
    return found
}

enum class Can { FIT, UNDO, NO }

/** What can be done with a task, if [target] is the screen without the buttons. */
fun canDo(t: TaskLine?, target: List<Int>): Can = when {
    t == null || !t.standard || t.shared -> Can.NO
    t.mode == "fullscreen" -> Can.FIT
    t.mode == "multi-window" && t.bounds == target -> Can.UNDO
    else -> Can.NO
}
