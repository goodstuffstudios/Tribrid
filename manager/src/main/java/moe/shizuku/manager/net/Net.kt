package moe.shizuku.manager.net

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.Vibrator
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.cache.CacheCleaner
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.ShizukuStateMachine

data class NetStatus(
    val down: Long = 0, val up: Long = 0,
    /** 5G, 4G, Wi-Fi and so on. Null = no connection. */
    val kind: String? = null,
    val pings: Pings = Pings(),
    /** Mobile data in bytes, or null if it can't be read. */
    val today: Long? = null, val cycle: Long? = null, val cycleEnd: Long = 0,
    val paused: Boolean = false,
    /** Something that just happened, shown for a minute. */
    val alert: String? = null,
    /** What is wrong for longer, if anything. */
    val note: String? = null,
    val fast: Fast = Fast.OFF,
)

enum class Fast { OFF, WAITING, ON, NO_SIGNAL, UNSUPPORTED }

data class NetOptions(
    val on: Boolean, val plan: Plan, /** Added to what the phone counted in the cycle that contains [fixAt]. */ val fix: Long, val fixAt: Long,
    val warnGb: Double, val cut: Boolean, val cutGb: Double,
    val ping: Boolean, val pingEvery: Int, val pingAsleep: Boolean, val pingHost: String, val keepFast: Boolean,
)

data class AppUse(val label: String, val bytes: Long)

/** Measures the connection and the data package while the Watchdog runs. */
@SuppressLint("StaticFieldLeak") // application context
object Net {
    private const val TAG = "Net"
    private const val ALERT_TIME = 60_000L
    const val PAUSE = "NET_PAUSE"
    const val RESUME = "NET_RESUME"
    /** Old phones have little to spare. */
    private val EVERY = if (Build.VERSION.SDK_INT < 30) 4_000L else 2_000L
    private const val EVERY_ASLEEP = 15_000L
    private const val RECOUNT = 60_000L
    private const val NO_SIGNAL_TIME = 45_000L
    private const val TRY_AGAIN = 15 * 60_000L

    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val nudge = Channel<Unit>(Channel.CONFLATED)
    val status = MutableStateFlow(NetStatus())
    private val prefs get() = ShizukuSettings.getPreferences()

    var options: NetOptions
        get() = prefs.run {
            NetOptions(getBoolean("net_on", false),
                Plan(getLong("net_start", midnight(System.currentTimeMillis())), getInt("net_days", 30), getInt("net_gb", 1000)),
                getLong("net_fix", 0), getLong("net_fix_at", 0),
                getFloat("net_warn", 11f).toDouble(), getBoolean("net_cut", false), getFloat("net_cut_gb", 13f).toDouble(),
                getBoolean("net_ping", false), getInt("net_ping_every", 5), getBoolean("net_ping_asleep", false),
                getString("net_ping_host", null) ?: "1.1.1.1", getBoolean("net_fast", false))
        }
        set(o) {
            prefs.edit().putBoolean("net_on", o.on).putLong("net_start", o.plan.start).putInt("net_days", o.plan.days).putInt("net_gb", o.plan.gb)
                .putLong("net_fix", o.fix).putLong("net_fix_at", o.fixAt).putFloat("net_warn", o.warnGb.toFloat())
                .putBoolean("net_cut", o.cut).putFloat("net_cut_gb", o.cutGb.toFloat()).putBoolean("net_ping", o.ping)
                .putInt("net_ping_every", o.pingEvery).putBoolean("net_ping_asleep", o.pingAsleep).putString("net_ping_host", o.pingHost)
                .putBoolean("net_fast", o.keepFast).apply()
            countedAt = 0
            nudge.trySend(Unit)
        }

    fun init(context: Context) { c = context }

    /** The Watchdog keeps this process alive, so it has to be on. */
    fun setOn(on: Boolean) {
        options = options.copy(on = on)
        if (on && !ShizukuSettings.getWatchdog()) ShizukuSettings.setWatchdog(c, true)
        else if (ShizukuSettings.getWatchdog()) WatchdogService.start(c)
    }

    /** [changed] is called whenever there is something new to show and the screen is on. */
    @Synchronized
    fun run(changed: () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            // 2.4 had separate warnings
            c.getSystemService(NotificationManager::class.java).run { cancel(1010); cancel(1011); if (Build.VERSION.SDK_INT >= 26) deleteNotificationChannel("tribrid_data") }
            val screen = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { nudge.trySend(Unit) }
            }
            c.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) })
            val cm = c.getSystemService(ConnectivityManager::class.java)
            cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), networks)
            try {
                coroutineScope {
                    launch { pingLoop() }
                    while (isActive) {
                        runCatching { tick() }.onFailure { Log.w(TAG, "Can't measure", it) }
                        if (awake()) changed()
                        withTimeoutOrNull(if (awake()) EVERY else EVERY_ASLEEP) { nudge.receive() }
                    }
                }
            } finally {
                runCatching { c.unregisterReceiver(screen) }
                runCatching { cm.unregisterNetworkCallback(networks) }
                known.clear()
                if (Build.VERSION.SDK_INT >= 31) stopListening()
                lastAt = 0
                countedAt = 0
            }
        }
    }

    /** Leaves nothing behind that needs this app to be running. */
    fun stop() {
        val old = synchronized(this) { job.also { job = null } }
        scope.launch {
            old?.cancelAndJoin()
            status.value = NetStatus()
            if (cutDay != 0L) resume()
            releaseFast()
        }
    }

    private fun awake() = c.getSystemService(PowerManager::class.java).isInteractive

    // Connection

    private class Known(val caps: NetworkCapabilities?, val link: LinkProperties?)
    private val known = ConcurrentHashMap<Network, Known>()
    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { known[network] = Known(caps, known[network]?.link) }
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) { known[network] = Known(known[network]?.caps, link) }
        override fun onAvailable(network: Network) { Pinger.reset(); nudge.trySend(Unit) }
        override fun onLost(network: Network) { known.remove(network); Pinger.reset(); nudge.trySend(Unit) }
    }

    /** The connection in use, without the VPN on top of it. */
    private fun current(): Map.Entry<Network, Known>? = known.entries.minByOrNull {
        val caps = it.value.caps
        when {
            caps == null -> 9
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
            else -> 2
        } + if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) 0 else 4
    }

    private fun onMobile() = current()?.value?.caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

    @Volatile private var generation: String? = null
    private var lastAt = 0L
    private var lastFrom = ""
    private var lastDown = 0L
    private var lastUp = 0L

    /** Totals would count everything twice while a VPN is on, so each real connection is read by itself. */
    private fun counters(): Triple<String, Long, Long> {
        if (Build.VERSION.SDK_INT < 31) return Triple("all", TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes())
        val names = known.values.mapNotNull { it.link?.interfaceName }.distinct().sorted()
        return Triple(names.joinToString(), names.sumOf { TrafficStats.getRxBytes(it).coerceAtLeast(0) }, names.sumOf { TrafficStats.getTxBytes(it).coerceAtLeast(0) })
    }

    private fun tick() {
        val o = options
        val at = SystemClock.elapsedRealtime()
        val (from, down, up) = counters()
        val time = at - lastAt
        val known = lastAt != 0L && from == lastFrom && time in 200..60_000
        val speedDown = if (known) (down - lastDown).coerceAtLeast(0) * 1000 / time else 0
        val speedUp = if (known) (up - lastUp).coerceAtLeast(0) * 1000 / time else 0
        lastAt = at; lastFrom = from; lastDown = down; lastUp = up
        val caps = current()?.value?.caps
        val kind = when {
            caps == null -> null
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> generation ?: "Mobile"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Cable"
            else -> "Online"
        }
        val now = System.currentTimeMillis()
        count(o, now)
        val live = liveMobile() - countedLive
        val today = countedToday?.plus(live.coerceAtLeast(0))
        val cycle = countedCycle?.plus(live.coerceAtLeast(0))
        fadeAlert(at)
        status.update { it.copy(note = null) }
        if (today != null) watchLimits(o, now, today, cycle ?: 0)
        if (Build.VERSION.SDK_INT >= 31) { listen(); keepFast(o, at) }
        status.update { it.copy(down = speedDown, up = speedUp, kind = kind, today = today, cycle = cycle,
            cycleEnd = cycleAt(o.plan, now).last + 1, paused = cutDay != 0L) }
    }

    // Data package

    @Volatile private var countedAt = 0L
    private var countedDay = 0L
    private var countedLive = 0L
    private var countedToday: Long? = null
    private var countedCycle: Long? = null

    private fun liveMobile() = TrafficStats.getMobileRxBytes().coerceAtLeast(0) + TrafficStats.getMobileTxBytes().coerceAtLeast(0)

    /** Android's own count, refreshed every minute. In between, what passed since is added. It includes the hotspot. */
    private fun count(o: NetOptions, now: Long) {
        val at = SystemClock.elapsedRealtime()
        val day = midnight(now)
        val live = liveMobile()
        if (countedAt != 0L && day == countedDay && at - countedAt < RECOUNT && live >= countedLive) return
        if (!CacheCleaner.allowMeasuring(c)) { countedToday = null; countedCycle = null; return }
        val cycle = cycleAt(o.plan, now)
        countedLive = live
        countedToday = used(day, now)
        countedCycle = used(cycle.first, now) + if (o.fixAt in cycle) o.fix else 0
        countedDay = day
        countedAt = at
    }

    @Suppress("DEPRECATION")
    private fun used(from: Long, to: Long): Long = c.getSystemService(NetworkStatsManager::class.java)
        .querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, from, to).let { it.rxBytes + it.txBytes }

    /** Sets what this cycle has used so far, for example what the provider says. */
    fun correct(usedNow: Long) {
        scope.launch {
            val o = options
            val now = System.currentTimeMillis()
            val counted = runCatching { used(cycleAt(o.plan, now).first, now) }.getOrNull() ?: return@launch
            options = o.copy(fix = usedNow - counted, fixAt = now)
        }
    }

    /** The apps that used most mobile data since [from]. */
    fun apps(from: Long): List<AppUse> {
        if (!CacheCleaner.allowMeasuring(c)) return emptyList()
        val sums = HashMap<Int, Long>()
        @Suppress("DEPRECATION")
        val stats = c.getSystemService(NetworkStatsManager::class.java).querySummary(ConnectivityManager.TYPE_MOBILE, null, from, System.currentTimeMillis())
        val b = NetworkStats.Bucket()
        while (stats.hasNextBucket()) { stats.getNextBucket(b); sums[b.uid] = (sums[b.uid] ?: 0) + b.rxBytes + b.txBytes }
        stats.close()
        val pm = c.packageManager
        return sums.entries.filter { it.value >= 1_000_000 }.sortedByDescending { it.value }.take(12).map { (uid, bytes) ->
            AppUse(when (uid) {
                NetworkStats.Bucket.UID_TETHERING -> "Hotspot"
                NetworkStats.Bucket.UID_REMOVED -> "Removed apps"
                else -> pm.getPackagesForUid(uid)?.let { p -> if (uid % 100_000 < 10_000) "Android" else p.firstNotNullOfOrNull { runCatching { pm.getApplicationInfo(it, 0).loadLabel(pm).toString() }.getOrNull() } } ?: "Android"
            }, bytes)
        }.groupBy { it.label }.map { (l, u) -> AppUse(l, u.sumOf { it.bytes }) }
    }

    // Limits. Which day things happened on is kept on disk, so a restart doesn't repeat or forget them

    /** The day (its midnight) that data was paused on, or 0. */
    private var cutDay: Long
        get() = prefs.getLong("net_cut_day", 0)
        set(v) { prefs.edit().putLong("net_cut_day", v).commit() }
    @Volatile private var cutAt = 0L

    private fun dataOn() = c.getSystemService(TelephonyManager::class.java).let { if (Build.VERSION.SDK_INT >= 26) it.isDataEnabled else true }

    private fun watchLimits(o: NetOptions, now: Long, today: Long, cycle: Long) {
        val day = midnight(now)
        if (cutDay != 0L) {
            if (day != cutDay) { Log.i(TAG, "a new day"); resume() }
            // Switched on again by hand
            else if (SystemClock.elapsedRealtime() - cutAt > 10_000 && dataOn()) { prefs.edit().putLong("net_resumed", day).commit(); cutDay = 0 }
            return
        }
        when (stepFor(today, o.warnGb, if (o.cut) o.cutGb else null, prefs.getLong("net_warned", 0) == day, prefs.getLong("net_resumed", 0) == day)) {
            Step.NONE -> {}
            Step.WARN -> {
                prefs.edit().putLong("net_warned", day).commit()
                tell("You passed ${planText(o.warnGb)} today")
            }
            Step.CUT -> if (dataOn()) {
                prefs.edit().putLong("net_warned", day).commit()
                if (!pause()) {
                    status.update { it.copy(note = "Data couldn't be paused, because the Tribrid service isn't running.") }
                    if (prefs.getLong("net_told_cant", 0) != day) {
                        prefs.edit().putLong("net_told_cant", day).commit()
                        tell("You passed ${planText(o.cutGb)} today")
                    }
                }
            }
        }
        val start = cycleAt(o.plan, now).first
        val part = listOf(100, 90).firstOrNull { cycle >= o.plan.gb * GB / 100 * it } ?: return
        // 100 also covers 90
        val told = prefs.getLong("net_told_cycle", 0)
        if (told == start + part || told == start + 100) return
        prefs.edit().putLong("net_told_cycle", start + part).commit()
        tell(if (part == 100) "Your ${planText(o.plan.gb)} is used up" else "You passed 90% of your ${planText(o.plan.gb)}")
    }

    @Volatile private var alertSince = 0L

    /** Shown in the Watchdog notification, with a short vibration because that one is silent. */
    private fun tell(text: String) {
        Log.i(TAG, "alert: $text")
        alertSince = 0
        status.update { it.copy(alert = text) }
        @Suppress("DEPRECATION")
        runCatching {
            c.getSystemService(Vibrator::class.java).vibrate(longArrayOf(0, 180, 120, 180), -1,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        }
    }

    /** The minute only counts while the screen is on. */
    private fun fadeAlert(at: Long) {
        if (status.value.alert == null || !awake()) return
        if (alertSince == 0L) alertSince = at
        else if (at - alertSince > ALERT_TIME) status.update { it.copy(alert = null) }
    }

    /** Switches mobile data off until midnight, or until the user wants it back. */
    fun pause(): Boolean {
        if (!ShizukuStateMachine.isRunning()) return false
        // Written first, so that it can always be undone
        cutAt = SystemClock.elapsedRealtime()
        cutDay = midnight(System.currentTimeMillis())
        val (code, out) = runCatching { Platform.shell("svc", "data", "disable") }.getOrElse { 1 to it.toString() }
        if (code != 0) { Log.w(TAG, "Can't pause: $out"); cutDay = 0; return false }
        Log.i(TAG, "mobile data paused")
        status.update { it.copy(paused = true) }
        tell("Mobile data is paused")
        nudge.trySend(Unit)
        return true
    }

    /** Also means: don't pause again today. */
    fun resume() {
        val ok = ShizukuStateMachine.isRunning() && runCatching { Platform.shell("svc", "data", "enable").first == 0 }.getOrDefault(false)
        if (!ok) { Log.w(TAG, "Can't resume yet"); return } // tried again with the next measurement
        Log.i(TAG, "mobile data resumed")
        if (midnight(System.currentTimeMillis()) == cutDay) prefs.edit().putLong("net_resumed", cutDay).commit()
        cutDay = 0
        status.update { it.copy(paused = false) }
        nudge.trySend(Unit)
    }

    /** For the buttons in notifications. */
    fun act(action: String) { scope.launch { if (action == PAUSE) pause() else resume() } }

    // Ping

    private suspend fun pingLoop() {
        // Held only if the user wants pings with the screen off; otherwise the phone may sleep in between
        val lock = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tribrid:ping").apply { setReferenceCounted(false) }
        try {
            while (true) {
                val o = options
                val stay = o.ping && o.pingAsleep
                if (stay) lock.acquire(10 * 60_000L) else if (lock.isHeld) lock.release()
                if (o.ping && (awake() || o.pingAsleep)) {
                    val net = current()
                    if (net != null) {
                        val ms = Pinger.ping(o.pingHost, net.key)
                        status.update { it.copy(pings = it.pings + ms) }
                    } else status.update { it.copy(pings = Pings()) }
                    delay(o.pingEvery * 1000L)
                } else {
                    if (!o.ping) status.update { it.copy(pings = Pings()) }
                    delay(2_000)
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    // 5G

    private var listener: TelephonyCallback? = null
    private var listeningTo = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    /** When the phone lost its mobile network, or 0. */
    @Volatile private var outSince = 0L
    private var notBefore = 0L
    private var checkedAt = 0L
    private var types: String?
        get() = prefs.getString("net_types", null)
        set(v) { prefs.edit().putString("net_types", v).commit() }

    @RequiresApi(31)
    private class Listener : TelephonyCallback(), TelephonyCallback.DisplayInfoListener, TelephonyCallback.ServiceStateListener {
        override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
            val five = setOf(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED)
            generation = when {
                info.overrideNetworkType in five || info.networkType == TelephonyManager.NETWORK_TYPE_NR -> "5G"
                info.networkType == TelephonyManager.NETWORK_TYPE_LTE -> "4G"
                info.networkType in setOf(TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GSM) -> "2G"
                info.networkType == TelephonyManager.NETWORK_TYPE_UNKNOWN -> null
                else -> "3G"
            }
            nudge.trySend(Unit)
        }

        override fun onServiceStateChanged(state: ServiceState) {
            outSince = when (state.state) {
                ServiceState.STATE_OUT_OF_SERVICE, ServiceState.STATE_EMERGENCY_ONLY -> if (outSince == 0L) SystemClock.elapsedRealtime() else outSince
                else -> 0L
            }
        }
    }

    private fun phone(sub: Int) = c.getSystemService(TelephonyManager::class.java).createForSubscriptionId(sub)

    @RequiresApi(31)
    private fun listen() {
        val sub = SubscriptionManager.getDefaultDataSubscriptionId()
        if (sub == listeningTo) return
        stopListening()
        if (sub == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return
        val l = Listener()
        runCatching { phone(sub).registerTelephonyCallback(c.mainExecutor, l) }.onFailure { Log.w(TAG, "Can't see the mobile network", it) }
        listener = l
        listeningTo = sub
    }

    @RequiresApi(31)
    private fun stopListening() {
        listener?.let { runCatching { phone(listeningTo).unregisterTelephonyCallback(it) } }
        listener = null
        listeningTo = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        generation = null
        outSince = 0
    }

    private fun readTypes(slot: Int) = typesToMask(Platform.shell("cmd", "phone", "get-allowed-network-types-for-users", "-s", "$slot").second)

    private fun writeTypes(slot: Int, mask: String): Boolean {
        Platform.shell("cmd", "phone", "set-allowed-network-types-for-users", "-s", "$slot", mask)
        return readTypes(slot) == mask
    }

    /**
     * Keeps the data SIM on 5G and 4G, so that it can't drop to 3G and stay there. The original setting is written
     * down before anything changes. Without any signal it goes back to that for a while.
     */
    @RequiresApi(31)
    private fun keepFast(o: NetOptions, at: Long) {
        if (!o.keepFast) { if (types != null || status.value.fast != Fast.OFF) releaseFast(); return }
        if (!ShizukuStateMachine.isRunning()) return
        if (types != null && outSince != 0L && at - outSince > NO_SIGNAL_TIME) {
            Log.i(TAG, "no signal on 4G or 5G, allowing everything for a while")
            notBefore = at + TRY_AGAIN
            releaseFast()
            status.update { it.copy(fast = Fast.NO_SIGNAL) }
            return
        }
        if (at < notBefore || at - checkedAt < RECOUNT && status.value.fast in setOf(Fast.ON, Fast.UNSUPPORTED)) return
        checkedAt = at
        val slot = SubscriptionManager.getSlotIndex(SubscriptionManager.getDefaultDataSubscriptionId())
        if (slot < 0) return
        // Another SIM is used for data now
        if (types?.substringBefore(':')?.toIntOrNull()?.let { it != slot } == true) releaseFast()
        val now = readTypes(slot)
        val want = now?.let(::fastOnly)
        if (now == null || want == null) { status.update { it.copy(fast = Fast.UNSUPPORTED) }; return }
        if (types == null) types = "$slot:$now"
        val ok = now == want || writeTypes(slot, want)
        Log.i(TAG, "slot $slot from $now to $want: $ok")
        status.update { it.copy(fast = if (ok) Fast.ON else Fast.UNSUPPORTED) }
        if (!ok) releaseFast()
    }

    /** Puts the network setting back. Kept on disk until that worked. */
    private fun releaseFast() {
        val old = types
        if (old != null) {
            if (!ShizukuStateMachine.isRunning()) return
            val ok = runCatching { writeTypes(old.substringBefore(':').toInt(), old.substringAfter(':')) }.getOrDefault(false)
            Log.i(TAG, "network setting put back: $ok")
            if (!ok) return
            types = null
        }
        checkedAt = 0
        if (status.value.fast != Fast.UNSUPPORTED) status.update { it.copy(fast = Fast.OFF) }
    }

    fun canKeepFast() = Build.VERSION.SDK_INT >= 31
}
