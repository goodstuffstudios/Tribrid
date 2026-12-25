package moe.shizuku.manager.devhide

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.annotation.SuppressLint
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.boost.Boost
import moe.shizuku.manager.fit.Fit
import moe.shizuku.manager.freeze.Freezer
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.running.Running
import moe.shizuku.manager.utils.ShizukuStateMachine

/**
 * Really switches developer settings off while a chosen app is in use, and puts them back afterwards.
 * Without root the values can't be faked for one app only, so timing is everything.
 *
 * Turning off USB debugging also kills the service (it lives in adbd's process group). Keep-alive must
 * therefore hold still while [usbHidden], and the service is started again on restore.
 */
@SuppressLint("StaticFieldLeak") // application context
object DevHide {
    private const val TAG = "DevHide"
    private const val DEV = Settings.Global.DEVELOPMENT_SETTINGS_ENABLED
    private const val USB = Settings.Global.ADB_ENABLED
    private const val WIFI = "adb_wifi_enabled"
    // Long enough to fetch a code from a message and come back
    private const val LEAVE_DELAY = 30_000L

    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val watcher = FrontWatcher(::onFront)
    @Volatile private var front: String? = null
    private var leaving: Job? = null

    /** App that developer settings are hidden from right now, or null. */
    val hiddenFor = MutableStateFlow<String?>(null)
    /** Whether opening a chosen app is noticed automatically. */
    val watching = MutableStateFlow(false)

    private val prefs get() = ShizukuSettings.getPreferences()

    @Volatile var apps: Set<String> = emptySet()
        private set

    var includeUsb: Boolean
        get() = prefs.getBoolean("hide_usb", true)
        set(v) = prefs.edit().putBoolean("hide_usb", v).apply()

    /** The original values, kept on disk while hidden so a crash or reboot can't lose them. */
    private val saved: List<Int>? get() = prefs.getString("hide_saved", null)?.split(",")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 }

    @Volatile var usbHidden = false
        private set

    fun canWrite() = c.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun init(context: Context) {
        c = context
        apps = prefs.getStringSet("hide_apps", emptySet()).orEmpty().toSet()
        saved?.let { old ->
            // This process or the phone restarted while hidden
            usbHidden = old[3] == 1
            val now = foreground()
            if (now != null && now in apps) {
                hiddenFor.value = now
                pollUntilLeft()
            } else restore()
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_ON) front?.let(Boost::onFront) else { Boost.onScreenOff(); Freezer.onScreenOff() }
                val pkg = front?.takeIf { it in apps } ?: return
                if (intent.action == Intent.ACTION_SCREEN_ON) scope.launch { hide(pkg, true) } else leaveSoon()
            }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) })
        ShizukuStateMachine.addListener { if (it == ShizukuStateMachine.State.RUNNING) watch() }
    }

    private fun watch() {
        if (apps.isEmpty() && Boost.games.isEmpty() && Running.alone.isEmpty() && Fit.always.isEmpty() || watching.value) return
        scope.launch(Dispatchers.IO) { synchronized(watcher) { if (!watching.value) watching.value = watcher.register() } }
    }

    fun setApp(pkg: String, on: Boolean) {
        apps = if (on) apps + pkg else apps - pkg
        prefs.edit().putStringSet("hide_apps", apps).apply()
        if (on) keepWatching()
    }

    /** The watcher lives in this process, so the process has to stay alive. Also used by [Boost]. */
    fun keepWatching() {
        if (!ShizukuSettings.getWatchdog()) ShizukuSettings.setWatchdog(c, true)
        watch()
    }

    /** Runs on a binder thread, straight away: every millisecond counts here. */
    private fun onFront(pkg: String, certain: Boolean) {
        if (certain) front = pkg
        when {
            pkg in apps -> hide(pkg, certain)
            hiddenFor.value == null || !certain -> {}
            pkg == c.packageName -> restore()
            else -> leaveSoon()
        }
        if (certain) { Boost.onFront(pkg); Running.onFront(pkg); Fit.onFront(pkg) }
    }

    /** Hides first, then opens. Works even when apps can't be watched. */
    fun open(pkg: String) {
        val intent = c.packageManager.getLaunchIntentForPackage(pkg) ?: return
        scope.launch {
            hide(pkg, false)
            delay(300)
            c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (!watching.value) pollUntilLeft()
        }
    }

    @Synchronized
    private fun hide(pkg: String, certain: Boolean) {
        leaving?.cancel()
        // A task can be created without being shown; give up on it unless it comes to the front
        if (!certain) leaveSoon()
        if (hiddenFor.value != null) {
            hiddenFor.value = pkg
            return
        }
        if (!canWrite()) return
        val usb = includeUsb
        // Values may already be saved, if this lands in the middle of askThisComputer
        val old = saved?.let { it.take(3) + if (usb) 1 else 0 } ?: listOf(read(DEV), read(USB), read(WIFI), if (usb) 1 else 0)
        prefs.edit().putString("hide_saved", old.joinToString(",")).commit()
        usbHidden = usb
        hiddenFor.value = pkg
        try {
            write(DEV, 0)
            if (usb) {
                write(USB, 0)
                write(WIFI, 0)
            }
            Log.i(TAG, "hidden for $pkg")
        } catch (e: Exception) {
            Log.w(TAG, "Can't hide", e)
            restore()
        }
    }

    @Synchronized
    private fun leaveSoon() {
        leaving?.cancel()
        leaving = scope.launch {
            delay(LEAVE_DELAY)
            if (isActive) restore()
        }
    }

    @Synchronized
    fun restore() {
        val old = saved ?: return
        val hadUsb = old[3] == 1
        try {
            // Developer options first: some phones ignore USB debugging while they are off
            write(DEV, old[0])
            if (hadUsb) {
                write(USB, old[1])
                write(WIFI, old[2])
            }
        } catch (e: Exception) {
            Log.w(TAG, "Can't restore yet", e) // kept on disk; tried again at the next start
            return
        }
        prefs.edit().remove("hide_saved").commit()
        usbHidden = false
        hiddenFor.value = null
        leaving = null
        Log.i(TAG, "restored")
        if (hadUsb && ShizukuSettings.isServiceWanted()) scope.launch {
            delay(1_000)
            if (!usbHidden) ShizukuReceiverStarter.start(c)
        }
    }

    /**
     * Makes Android ask "Allow USB debugging?" again for a connected computer: restarting debugging
     * makes the computer reconnect. Also the way to switch USB debugging on.
     */
    fun askThisComputer() {
        synchronized(this) {
            if (hiddenFor.value != null || saved != null || !canWrite()) return
            // Saved first, so debugging ends up on even if this process dies in between
            prefs.edit().putString("hide_saved", "1,1,${read(WIFI)},1").commit()
            usbHidden = true
            write(USB, 0)
        }
        scope.launch {
            delay(1_500)
            if (hiddenFor.value == null) restore()
        }
    }

    private fun read(key: String) = Settings.Global.getInt(c.contentResolver, key, 0)

    private fun write(key: String, value: Int) {
        if (read(key) != value) Settings.Global.putInt(c.contentResolver, key, value)
    }

    /** Slower way to notice leaving, for when the system isn't telling us. */
    private fun pollUntilLeft() {
        scope.launch {
            delay(10_000)
            while (hiddenFor.value != null && !watching.value) {
                val now = foreground()
                if (now != null && now !in apps) {
                    leaveSoon()
                    return@launch
                }
                delay(5_000)
            }
        }
    }

    fun foreground(): String? = runCatching {
        val now = System.currentTimeMillis()
        val events = c.getSystemService(UsageStatsManager::class.java).queryEvents(now - 6 * 3_600_000L, now)
        val e = UsageEvents.Event()
        var last: String? = null
        while (events.getNextEvent(e)) {
            @Suppress("DEPRECATION")
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) last = e.packageName
            if (e.eventType == 26) last = null // DEVICE_SHUTDOWN
        }
        last
    }.getOrNull()
}
