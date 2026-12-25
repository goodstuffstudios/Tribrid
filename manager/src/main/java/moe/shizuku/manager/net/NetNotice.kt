package moe.shizuku.manager.net

import android.content.Context
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import moe.shizuku.manager.R
import moe.shizuku.manager.ftp.Ftp

/** What the Watchdog notification says about the connection. */
class NetNotice(s: NetStatus, o: NetOptions, private val said: String?) {
    private val down = speedText(s.down)
    private val up = speedText(s.up)
    val speed = "$down down, $up up"
    val link = listOfNotNull(s.kind ?: "Offline", if (!o.ping || s.kind == null || s.pings.last.isEmpty()) null else s.pings.now?.let { "$it ms" } ?: "no reply").joinToString(" · ")
    private val limit = if (o.cut) o.cutGb else o.warnGb
    /** Offer to pause or resume. */
    val button: String? = when { s.paused -> Net.RESUME; (s.today ?: 0) >= o.warnGb * GB -> Net.PAUSE; else -> null }
    val use = said ?: s.alert ?: when {
        s.paused -> "Data paused until midnight · Today ${gbText(s.today ?: 0)}"
        s.today == null || s.cycle == null -> "Data use can't be read yet"
        else -> "Today ${ofText(s.today, limit, "/")} · Total ${ofText(s.cycle, o.plan.gb.toDouble(), "/")}"
    }
    private val part = ((s.today ?: 0) / (limit * GB) * 1000).toInt().coerceIn(0, 1000)
    private val left = perDay(o.plan, (s.cycle ?: 0) - (s.today ?: 0), System.currentTimeMillis(), s.cycleEnd)
    private val note = s.note ?: if (s.paused) "Calls and texts still work." else null
    private val end = s.cycleEnd
    private val start = cycleAt(o.plan, System.currentTimeMillis()).first
    private val known = s.cycle != null

    /** Everything that is visible, to tell whether the notification has to change. */
    val key = "$speed|$link|$use|$part|$button|${s.note}|${Ftp.notice}"

    fun view(c: Context, more: Boolean) = RemoteViews(c.packageName, R.layout.net_notice).apply {
        // The arrows are pictures, because some fonts lack them
        setTextViewText(R.id.net_down, down)
        setTextViewText(R.id.net_up, up)
        setTextViewText(R.id.net_link, link)
        setTextViewText(R.id.net_use, use)
        // The bar shows today. Its colour can't be changed from here, so there are two
        val over = part >= 1000
        setViewVisibility(R.id.net_bar, if (over) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.net_bar_over, if (over) View.VISIBLE else View.GONE)
        setProgressBar(if (over) R.id.net_bar_over else R.id.net_bar, 1000, part, false)
        if (more && known) {
            setViewVisibility(R.id.net_more, View.VISIBLE)
            setTextViewText(R.id.net_more, (note?.let { "$it " } ?: "") + (Ftp.notice?.let { "$it. " } ?: "") + "Today counts from midnight, the total from ${date(c, start)}. To last until ${date(c, end)}, use up to ${gbText(left)} a day.")
        }
    }
}

fun date(c: Context, t: Long): String =
    DateUtils.formatDateTime(c, t, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR)
