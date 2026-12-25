package moe.shizuku.manager.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import moe.shizuku.manager.R
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.freeze.FrozenPanelActivity
import moe.shizuku.manager.ftp.Ftp
import moe.shizuku.manager.net.Net
import moe.shizuku.manager.net.NetNotice
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.running.Running
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class WatchdogService : Service() {

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        if (it == ShizukuStateMachine.State.CRASHED && !DevHide.usbHidden) {
            ShizukuReceiverStarter.start(applicationContext)
            warnIfStillDown()
        } else if (it == ShizukuStateMachine.State.RUNNING) {
            getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID_CRASH)
        }
    }
    /** What the Free RAM button did, shown for a while. */
    @Volatile private var said: String? = null
    private val freeing = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        isRunning.set(true)
        ShizukuStateMachine.addListener(stateListener)
        // If the system killed this process and the service died meanwhile, there was no crash event to react to
        scope.launch { KeepAlive.ensureRunning(applicationContext) }
        makeChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "ACTION_STOP_SERVICE") {
            ShizukuSettings.setWatchdog(applicationContext, false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (Net.options.on) Net.run(::showNet) else Net.stop()
        Ftp.run { if (isRunning.get()) show() }
        intent?.action?.takeIf { it == Net.PAUSE || it == Net.RESUME }?.let(Net::act)
        if (intent?.action == ACTION_FREE_RAM && freeing.compareAndSet(false, true)) {
            said = "Closing background apps"
            scope.launch {
                said = runCatching { Running.free() }.getOrDefault("That didn't work")
                show()
                delay(SAID_TIME)
                said = null
                freeing.set(false)
                show()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID_WATCHDOG,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(
                NOTIFICATION_ID_WATCHDOG,
                buildNotification()
            )
        }
        return START_STICKY
    }

    override fun onDestroy() {
        ShizukuStateMachine.removeListener(stateListener)
        isRunning.set(false)
        Net.stop()
        Ftp.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun show() = getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID_WATCHDOG, buildNotification())

    private var shown = ""

    /** Only when something visible changed. */
    private fun showNet() {
        val key = NetNotice(Net.status.value, Net.options, said).key
        if (key == shown || !isRunning.get()) return
        shown = key
        show()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun makeChannel() {
        // Android lists quiet channels last, and doesn't let an app raise one it already made
        val channelId = CHANNEL_ID
        val channelName = "Watchdog"

        val channel = NotificationChannel(
            channelId,
            channelName,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.deleteNotificationChannel("shizuku_watchdog")
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or 
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val launchPendingIntent = PendingIntent.getActivity(
            this, 0, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WatchdogService::class.java).apply {
            action = "ACTION_STOP_SERVICE"
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val frozenApps = PendingIntent.getActivity(
            this, 3, Intent(this, FrozenPanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val freeRam = PendingIntent.getService(
            this, 4, Intent(this, WatchdogService::class.java).setAction(ACTION_FREE_RAM), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val net = Net.options.takeIf { it.on }?.let { NetNotice(Net.status.value, it, said) }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            // Coloured notices of running services come before all others
            .setColorized(true)
            .setColor(getColor(R.color.tribrid_ink))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOnlyAlertOnce(true)
            // Samsung phones can sort by time instead, ahead of that rule. This date (in 2100) is never shown
            .setWhen(4_102_444_800_000L)
            .setShowWhen(false)
            .setContentText(net?.use ?: said ?: Ftp.notice)
            .setContentTitle(net?.speed ?: getString(R.string.watchdog_running))
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentIntent(launchPendingIntent)
            .addAction(R.drawable.ic_freeze_24, "Frozen apps", frozenApps)
            .addAction(R.drawable.ic_memory_24, "Free RAM", freeRam)
            .apply {
                // Only three fit. Turning off is also in the settings
                val data = net?.button
                if (data == null) addAction(R.drawable.ic_close_24, getString(R.string.watchdog_turn_off), stopPendingIntent)
                else addAction(R.drawable.ic_net_24, if (data == Net.PAUSE) "Pause data" else "Resume data", PendingIntent.getService(this@WatchdogService, 5,
                    Intent(this@WatchdogService, WatchdogService::class.java).setAction(data), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            .setOngoing(true)
            // Since Android 14 it can be cleared even though the service keeps running. Put it back then
            .setDeleteIntent(PendingIntent.getService(
                this, 2, Intent(this, WatchdogService::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            ))
            .apply {
                if (net != null) setStyle(NotificationCompat.DecoratedCustomViewStyle())
                    .setCustomContentView(net.view(this@WatchdogService, false)).setCustomBigContentView(net.view(this@WatchdogService, true))
            }
            .build()
    }

    /**
     * The service also stops for ordinary reasons, like an update or USB debugging being switched.
     * Bringing it back is routine, so only speak up when that didn't work.
     */
    private fun warnIfStillDown() {
        scope.launch {
            delay(RECOVERY_TIME)
            if (ShizukuStateMachine.isDead() && ShizukuSettings.isServiceWanted() && !DevHide.usbHidden) showStoppedNotification()
        }
    }

    private fun showStoppedNotification() {
        val channelId = CRASH_CHANNEL_ID
        val channelName = "Service stopped"

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            channelName,
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

        val disableIntent = SettingsPage.Notifications.NotificationChannel.buildIntent(applicationContext)
        val disablePendingIntent = PendingIntent.getActivity(this, 0, disableIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.settings_watchdog))
            .setContentText("The service stopped and isn't back yet. Tap to open Tribrid.")
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .addAction(0, getString(R.string.watchdog_shizuku_crashed_action_turn_off_alerts), disablePendingIntent)
            .build()

        nm.notify(NOTIFICATION_ID_CRASH, notification)
    }

    companion object {
        private const val TAG = "ShizukuWatchdog"
        private const val MARK = "/data/local/tmp/.tribrid_watchdog"
        private const val CHANNEL_ID = "tribrid_watchdog"
        private const val NOTIFICATION_ID_WATCHDOG = 1001
        private const val NOTIFICATION_ID_CRASH = 1002
        private const val ACTION_FREE_RAM = "FREE_RAM"
        private const val SAID_TIME = 20_000L
        private const val RECOVERY_TIME = 90_000L
        const val CRASH_CHANNEL_ID = "crash_reports"

        private val isRunning = AtomicBoolean(false)

        @JvmStatic
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, WatchdogService::class.java))
            } catch (e: Exception) {
                Log.e("ShizukuApplication", "Failed to start WatchdogService: ${e.message}" )
            }
        }

        /** Leaves a mark for the Tribrid service, which starts this app again if the phone kills it. */
        @JvmStatic
        fun tellService() {
            if (!ShizukuStateMachine.isRunning()) return // told when it comes up
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { if (ShizukuSettings.getWatchdog()) Platform.shell("touch", MARK) else Platform.shell("rm", "-f", MARK) }
                    .onFailure { Log.w(TAG, "Can't tell the service", it) }
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            context.stopService(Intent(context, WatchdogService::class.java))
        }

        @JvmStatic
        fun isRunning(): Boolean = isRunning.get()
    }
}