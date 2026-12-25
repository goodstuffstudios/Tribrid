package moe.shizuku.manager.running

/** What an app is doing, most noticeable first. */
enum class Use(val label: String) {
    SCREEN("On screen"), WORKING("Working in the background"), READY("Ready for other apps"), IDLE("Idle, kept in memory"), ANDROID("Part of Android")
}

data class Proc(val pid: Int, val name: String, val state: String, val kb: Long)

/**
 * Processes from `dumpsys meminfo -c`. Each is listed twice: with all the memory it touches, and with its
 * fair share of what it has in common with others. The smaller number is the fair one.
 */
fun parseMemory(dump: String): List<Proc> = dump.lineSequence().filter { it.startsWith("proc,") && !it.startsWith("proc,native,") }.mapNotNull {
    val f = it.split(',')
    Proc(f.getOrNull(3)?.toIntOrNull() ?: return@mapNotNull null, f[2], f[1], f.getOrNull(4)?.toLongOrNull() ?: return@mapNotNull null)
}.groupBy { it.pid }.map { (_, same) -> same.minBy { it.kb } }

/** User ids by process id, from `ps -A -o PID,UID`. */
fun parseUids(ps: String): Map<Int, Int> = ps.lineSequence().mapNotNull {
    val f = it.trim().split(Regex("\\s+"))
    (f[0].toIntOrNull() ?: return@mapNotNull null) to (f.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null)
}.toMap()

/** Apps with work the user can see a notification for, such as music, a download or a VPN. */
fun parseWorking(services: String): Set<String> {
    val found = HashSet<String>()
    var pkg = ""
    for (line in services.lineSequence()) {
        Regex("ServiceRecord\\{\\S+ \\S+ ([^/ ]+)/").find(line)?.let { pkg = it.groupValues[1] }
        if ("isForeground=true" in line && pkg.isNotEmpty()) found += pkg
    }
    return found
}

fun useOf(states: List<String>, front: Boolean, working: Boolean) = when {
    front -> Use.SCREEN
    working -> Use.WORKING
    states.any { it in setOf("sys", "pers", "persvc") } -> Use.ANDROID
    states.all { it in setOf("cached", "prev", "picked", "home") } -> Use.IDLE
    else -> Use.READY
}
