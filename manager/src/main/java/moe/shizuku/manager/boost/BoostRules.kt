package moe.shizuku.manager.boost

import kotlin.math.roundToInt

data class Frames(val fps: Double, val frames: Int)

/** One stretch of play. setup says what was active, so only like is averaged with like. */
data class Session(val pkg: String, val time: Long, val seconds: Int, val fps: Double, val setup: String, val hot: Boolean)

/** Finds the game's busiest layer in `dumpsys SurfaceFlinger --timestats -dump`. */
fun parseFrames(dump: String, pkg: String): Frames? {
    var mine = false
    var frames = 0
    var best: Frames? = null
    for (raw in dump.lineSequence()) {
        val line = raw.trim()
        fun value() = line.substringAfter('=').trim()
        when {
            line.startsWith("layerName") -> { mine = "$pkg/" in value(); frames = 0 }
            !mine -> {}
            line.startsWith("totalFrames") -> frames = value().toIntOrNull() ?: 0
            line.startsWith("averageFPS") -> {
                val fps = value().toDoubleOrNull() ?: 0.0
                if (fps > 0 && frames > (best?.frames ?: 0)) best = Frames(fps, frames)
            }
        }
    }
    return best
}

/** Average fps per setup, weighted by time played, best first. */
fun summarize(sessions: List<Session>): List<Pair<String, Int>> =
    sessions.groupBy { it.setup }.map { (setup, list) ->
        setup to (list.sumOf { it.fps * it.seconds } / list.sumOf { it.seconds }).roundToInt()
    }.sortedByDescending { it.second }
