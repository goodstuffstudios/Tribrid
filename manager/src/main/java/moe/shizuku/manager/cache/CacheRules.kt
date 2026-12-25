package moe.shizuku.manager.cache

private const val HOUR = 3_600_000L
private const val GB = 1_000_000_000L
private const val WORTHWHILE = 50_000_000L

/** What the user chose. everyHours = 0 means no schedule; lowSpaceGb = 0 means no low-space rule. */
data class CachePlan(val everyHours: Int = 0, val lowSpaceGb: Int = 0) {
    val active get() = everyHours > 0 || lowSpaceGb > 0
}

enum class Reason(val label: String) { MANUAL("By you"), SCHEDULE("On schedule"), LOW_SPACE("Space was low") }

/**
 * Whether to clear now. Runs every 15 minutes in the background, so it must not repeat itself:
 * apps rebuild their caches, and clearing over and over only costs battery and data.
 */
fun dueReason(plan: CachePlan, now: Long, last: Long, lastFreed: Long, freeBytes: Long, screenOn: Boolean): Reason? {
    val since = if (last <= 0 || last > now) Long.MAX_VALUE else now - last
    if (plan.lowSpaceGb > 0 && freeBytes < plan.lowSpaceGb * GB) {
        val wait = if (lastFreed >= WORTHWHILE) HOUR else 6 * HOUR
        if (since >= wait) return Reason.LOW_SPACE
    }
    if (plan.everyHours > 0) {
        val every = plan.everyHours * HOUR
        // Prefer a moment when nobody is using the phone, but don't wait forever for one
        if (since >= every && (!screenOn || since >= every + 6 * HOUR && last > 0)) return Reason.SCHEDULE
    }
    return null
}
