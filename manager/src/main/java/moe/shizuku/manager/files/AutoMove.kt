package moe.shizuku.manager.files

import android.content.Context
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.sd.Card
import moe.shizuku.manager.worker.MoveWorker
import org.json.JSONArray
import org.json.JSONObject

enum class Kind(val label: String) { VIDEOS("Videos"), MEDIA("Photos and videos"), ALL("All files") }

data class MoveRule(
    val id: String, val from: String, val to: String, val kind: Kind, val on: Boolean = true,
    val moved: Int = 0, val bytes: Long = 0, val lastRun: Long = 0, val problem: String? = null,
)

private const val SETTLED = 10 * 60_000L
private val UNFINISHED = setOf("tmp", "part", "partial", "crdownload", "download", "opdownload", "temp")

/**
 * Files directly in the folder that are finished: not empty, not hidden, not named like a download in progress,
 * and untouched for ten minutes. Folders stay, because their app may be using them.
 */
fun ready(entries: List<Entry>, kind: Kind, now: Long, mime: (String) -> String): List<Entry> = entries.filter { e ->
    !e.folder && e.size > 0 && !e.name.startsWith(".") && e.name.substringAfterLast('.', "").lowercase() !in UNFINISHED && e.time <= now - SETTLED &&
        when (kind) {
            Kind.ALL -> true
            Kind.VIDEOS -> mime(e.path).startsWith("video/")
            Kind.MEDIA -> mime(e.path).let { it.startsWith("video/") || it.startsWith("image/") }
        }
}

/** Moves new files from a folder to another place, again and again. */
object AutoMove {
    private const val KEY = "move_rules"
    const val REDDIT = "/storage/emulated/0/Android/data/com.reddit.frontpage/files/Pictures"
    private val running = Mutex()
    val rules = MutableStateFlow<List<MoveRule>>(emptyList())
    val busy = MutableStateFlow(false)

    fun load() {
        rules.value = runCatching {
            val a = JSONArray(ShizukuSettings.getPreferences().getString(KEY, "[]"))
            List(a.length()) { i -> a.getJSONObject(i).run {
                MoveRule(getString("id"), getString("from"), getString("to"), Kind.valueOf(getString("kind")), getBoolean("on"),
                    getInt("moved"), getLong("bytes"), getLong("last"), optString("problem").ifEmpty { null })
            } }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun change(block: (List<MoveRule>) -> List<MoveRule>) {
        rules.value = block(rules.value)
        val a = JSONArray()
        rules.value.forEach {
            a.put(JSONObject().put("id", it.id).put("from", it.from).put("to", it.to).put("kind", it.kind.name).put("on", it.on)
                .put("moved", it.moved).put("bytes", it.bytes).put("last", it.lastRun).put("problem", it.problem ?: ""))
        }
        ShizukuSettings.getPreferences().edit().putString(KEY, a.toString()).apply()
    }

    fun add(c: Context, from: String, to: String, kind: Kind): String? {
        if (from == to) return "Choose a different folder to move to"
        if (rules.value.any { it.from == from }) return "This folder already has an automatic move"
        // Two rules feeding each other would shuffle the same files for ever
        if (rules.value.any { it.from == to }) return "Files are already moved out of that folder automatically"
        if (rules.value.any { it.to == from }) return "This folder receives files from another automatic move"
        change { it + MoveRule(UUID.randomUUID().toString(), from, to, kind) }
        MoveWorker.sync(c)
        return null
    }

    fun update(c: Context, id: String, block: (MoveRule) -> MoveRule) {
        change { list -> list.map { if (it.id == id) block(it) else it } }
        MoveWorker.sync(c)
    }

    fun remove(c: Context, id: String) {
        change { list -> list.filter { it.id != id } }
        MoveWorker.sync(c)
    }

    /** Runs every rule that is on, or just [only]. Needs the service, or file access for this app. */
    suspend fun run(only: String? = null) = running.withLock {
        busy.value = true
        try {
            for (rule in rules.value.filter { if (only != null) it.id == only else it.on }) {
                val outcome = runCatching { move(rule) }.onFailure { Log.w("AutoMove", "Rule failed", it) }
                val done = outcome.getOrNull()
                change { list -> list.map {
                    if (it.id != rule.id) it else it.copy(moved = it.moved + (done?.done ?: 0), bytes = it.bytes + (done?.doneBytes ?: 0),
                        lastRun = System.currentTimeMillis(), problem = outcome.exceptionOrNull()?.message ?: done?.firstError)
                } }
            }
        } finally {
            busy.value = false
        }
    }

    private suspend fun move(rule: MoveRule): Progress? {
        val found = ready(Files.list(rule.from), rule.kind, System.currentTimeMillis(), FilesProvider::mimeOf)
        if (found.isEmpty()) return null
        Files.makeFolders(rule.to)
        val result = Files.run(Op.MOVE, found.map { it.path }, rule.to, Conflict.KEEP_BOTH)
        // Within one storage a move is a rename, which copies no bytes
        val bytes = if (result.failed == 0 && !result.cancelled) found.sumOf { it.size } else result.doneBytes
        Log.i("AutoMove", "moved ${result.done} of ${found.size}, failed ${result.failed}")
        return result.copy(doneBytes = bytes)
    }

    /** Reddit keeps saved videos inside its own folder, where the gallery can't see them. */
    suspend fun suggestion(cards: List<Card>): MoveRule? {
        // A partition that isn't used for apps has the room, and wearing it out doesn't endanger them
        val card = cards.firstOrNull { !it.holdsApps } ?: cards.firstOrNull() ?: return null
        if (rules.value.any { it.from == REDDIT } || runCatching { Files.list(REDDIT) }.isFailure) return null
        return MoveRule("", REDDIT, "${card.path}/Movies/Reddit", Kind.VIDEOS)
    }
}
