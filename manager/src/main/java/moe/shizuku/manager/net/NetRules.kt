package moe.shizuku.manager.net

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

const val GB = 1_000_000_000L
private const val DAY = 86_400_000L

/** [start] = when the package was activated. It renews every [days] days at that time of day. */
data class Plan(val start: Long, val days: Int, val gb: Int)

private fun shifted(t: Long, days: Int, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = t; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis

/** The cycle that [now] falls in, from start until just before end. */
fun cycleAt(plan: Plan, now: Long, zone: TimeZone = TimeZone.getDefault()): LongRange {
    val days = plan.days.coerceAtLeast(1)
    // Counted in calendar days, so that a change of the clocks doesn't move the renewal
    var n = Math.floorDiv(now - plan.start, days * DAY).toInt()
    while (shifted(plan.start, n * days, zone) > now) n--
    while (shifted(plan.start, (n + 1) * days, zone) <= now) n++
    return shifted(plan.start, n * days, zone) until shifted(plan.start, (n + 1) * days, zone)
}

fun midnight(now: Long, zone: TimeZone = TimeZone.getDefault()): Long = Calendar.getInstance(zone).apply {
    timeInMillis = now
    for (f in intArrayOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(f, 0)
}.timeInMillis

/** What can be used per day until the renewal, today included. */
fun perDay(plan: Plan, usedBeforeToday: Long, now: Long, end: Long): Long {
    val days = ((end - midnight(now) + DAY - 1) / DAY).coerceAtLeast(1)
    return ((plan.gb * GB - usedBeforeToday) / days).coerceAtLeast(0)
}

enum class Step { NONE, WARN, CUT }

/** [warned] and [resumed] = the user already got the warning, or switched data back on, today. */
fun stepFor(today: Long, warnGb: Double, cutGb: Double?, warned: Boolean, resumed: Boolean): Step = when {
    cutGb != null && !resumed && today >= cutGb * GB -> Step.CUT
    !warned && today >= warnGb * GB -> Step.WARN
    else -> Step.NONE
}

/** Short enough not to jump around while it changes. */
fun speedText(bytesPerSecond: Long): String = when {
    bytesPerSecond < 1_000 -> "0 KB/s"
    bytesPerSecond < 999_500 -> "${(bytesPerSecond + 500) / 1_000} KB/s"
    bytesPerSecond < 99_950_000 -> String.format(Locale.getDefault(), "%.1f MB/s", bytesPerSecond / 1e6)
    else -> "${(bytesPerSecond + 500_000) / 1_000_000} MB/s"
}

fun gbText(bytes: Long): String = when {
    bytes < 999_500_000 -> "${(bytes + 500_000) / 1_000_000} MB"
    bytes < 99_950_000_000 -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9)
    bytes < 1000 * GB -> "${(bytes + GB / 2) / GB} GB"
    else -> String.format(Locale.getDefault(), "%.2f TB", bytes / 1e12)
}

/** "42.6 of 11 GB": one unit for both, so that they can be compared at a glance. */
fun ofText(used: Long, gb: Double, of: String = " of "): String {
    val limit = if (gb % 1.0 == 0.0) gb.toLong().toString() else String.format(Locale.getDefault(), "%.1f", gb)
    val u = used / 1e9
    return (if (u < 99.95) String.format(Locale.getDefault(), "%.1f", u) else Math.round(u).toString()) + "$of$limit GB"
}

fun planText(gb: Number): String {
    val g = gb.toDouble()
    fun plain(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else String.format(Locale.getDefault(), "%.1f", d)
    return if (g >= 1000) "${plain(g / 1000)} TB" else "${plain(g)} GB"
}

/** The last replies in milliseconds, newest last. Null = no reply. */
data class Pings(val last: List<Int?> = emptyList()) {
    val now: Int? get() = last.lastOrNull()
    val lost: Int get() = last.count { it == null }
    val typical: Int? get() = last.filterNotNull().sorted().let { it.getOrNull(it.size / 2) }
    /** Average change from one reply to the next. */
    val jitter: Int? get() = last.filterNotNull().zipWithNext { a, b -> abs(a - b) }.takeIf { it.isNotEmpty() }?.average()?.toInt()
    operator fun plus(ms: Int?) = Pings((last + ms).takeLast(20))
}

/** Bit numbers of Android's network types, by the names `cmd phone` prints. */
private val TYPES = mapOf(
    "GPRS" to 0, "EDGE" to 1, "UMTS" to 2, "CDMA" to 3, "CDMA - EvDo rev. 0" to 4, "CDMA - EvDo rev. A" to 5, "CDMA - 1xRTT" to 6,
    "HSDPA" to 7, "HSUPA" to 8, "HSPA" to 9, "iDEN" to 10, "CDMA - EvDo rev. B" to 11, "LTE" to 12, "CDMA - eHRPD" to 13, "HSPA+" to 14,
    "GSM" to 15, "TD_SCDMA" to 16, "IWLAN" to 17, "LTE_CA" to 18, "NR" to 19,
)

/** From names to the number `cmd phone` takes. Null if any name is unknown, because guessing could cut the phone off. */
fun typesToMask(names: String): String? {
    val parts = names.trim().split('|').filter { it.isNotEmpty() }
    if (parts.isEmpty() || parts.any { it !in TYPES }) return null
    return parts.fold(0L) { m, n -> m or (1L shl TYPES.getValue(n)) }.toString(2)
}

/** 5G and 4G out of [mask]. 4G stays, because most 5G needs it. Null if the phone doesn't have both. */
fun fastOnly(mask: String): String? {
    val m = mask.toLong(2) and ((1L shl 19) or (1L shl 18) or (1L shl 12))
    return if (m and (1L shl 19) != 0L && m and (1L shl 12) != 0L) m.toString(2) else null
}
