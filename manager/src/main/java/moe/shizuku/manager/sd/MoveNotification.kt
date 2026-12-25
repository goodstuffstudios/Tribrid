package moe.shizuku.manager.sd

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import moe.shizuku.manager.R

/** Mirrors the move queue, so progress stays visible after leaving the screen. */
object MoveNotification {
    private const val CHANNEL = "sd_moves"
    private const val ID = 1460
    private var last = ""

    fun show(c: Context, b: Batch) {
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val where = if (b.toCard) "SD card" else "phone"
        val percent = (b.progress * 100).toInt()
        val title = when {
            !b.finished -> "Moving apps to $where"
            b.failed == 0 -> "Moved ${b.done} to $where"
            else -> "Moved ${b.done}, ${b.failed} failed"
        }
        val text = b.items.firstOrNull { it.step == Step.MOVING }
            ?.let { "${it.label} (${b.done + b.failed + 1} of ${b.items.size})" }
        // Android drops updates from apps that post too often, so only post real changes
        val key = "$title|$text|$percent"
        if (key == last) return
        last = key

        val nm = c.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Moving apps", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, SdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_sd_card_24)
            .setContentTitle(title).setContentText(text).setContentIntent(open)
            .setOngoing(!b.finished).setAutoCancel(b.finished).setOnlyAlertOnce(true)
        if (!b.finished) n.setProgress(100, percent, false)
        nm.notify(ID, n.build())
    }

    fun cancel(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID)
}
