package moe.shizuku.manager.freeze

/**
 * Apps to freeze again when the screen goes off: the ones on the list that are awake, except the one the
 * user was just in (they may only be glancing away) and any that is [busy], such as playing music.
 */
fun toRefreeze(listed: Set<String>, frozen: Set<String>, front: String?, busy: (String) -> Boolean): List<String> =
    listed.filter { it !in frozen && it != front && !busy(it) }

enum class FreezeSort(val label: String) { NAME("Name"), RECENT("Last opened"), MOST("Most opened") }

/** How often an app was opened through Tribrid, and when last. */
data class Opens(val times: Int, val last: Long) {
    override fun toString() = "$times,$last"

    companion object {
        fun of(text: String?): Opens = text?.split(',')?.takeIf { it.size == 2 }
            ?.let { Opens(it[0].toIntOrNull() ?: return@let null, it[1].toLongOrNull() ?: return@let null) } ?: Opens(0, 0)
    }
}

/** Apps in [front] lead, whatever the order. Apps never opened follow the others by name. */
fun sortFrozen(apps: List<FreezeApp>, by: FreezeSort, front: Set<String>, opens: Map<String, Opens>): List<FreezeApp> =
    apps.sortedWith(compareByDescending<FreezeApp> { it.pkg in front }.thenByDescending {
        val o = opens[it.pkg]
        when (by) { FreezeSort.NAME -> 0L; FreezeSort.RECENT -> o?.last ?: 0L; FreezeSort.MOST -> o?.times?.toLong() ?: 0L }
    }.thenBy { it.label.lowercase() })

/** Whether `dumpsys activity services <app>` shows work the user would notice stopping. */
fun hasForegroundService(dump: String) = "isForeground=true" in dump
