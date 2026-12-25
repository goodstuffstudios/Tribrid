package moe.shizuku.manager.freeze

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the full screen and the quick panel have in common. */
abstract class FreezeHost : ComponentActivity() {
    /** Null until the first load. */
    protected var all by mutableStateOf<List<FreezeApp>?>(null)
    protected var listed by mutableStateOf(Freezer.listed)
    var busy by mutableStateOf<String?>(null)
        private set
    var front by mutableStateOf(Freezer.front)
        private set
    var sort by mutableStateOf(Freezer.sort)
        private set

    protected abstract fun load(): List<FreezeApp>
    /** Something to show while [load] runs, if there is anything. */
    protected open fun quick(): List<FreezeApp>? = null
    protected open fun opened() {}

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        lifecycleScope.launch {
            if (all == null) all = withContext(Dispatchers.IO) { quick() }
            all = withContext(Dispatchers.IO) { load() }
            listed = Freezer.listed
        }
    }

    /** In the order the user chose. */
    protected fun ordered(apps: List<FreezeApp>) = sortFrozen(apps, sort, front, Freezer.opens())

    fun say(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()

    private fun work(what: String, block: suspend () -> Unit) {
        if (busy != null) return
        busy = what
        lifecycleScope.launch { block(); busy = null; reload() }
    }

    fun open(app: FreezeApp) = work("Opening ${app.label}") {
        val (intent, problem) = Freezer.wake(app.pkg)
        if (intent != null) { startActivity(intent); opened() } else say(problem!!)
    }

    fun freeze(pkgs: List<String>) = work("Freezing") {
        val failed = Freezer.freeze(pkgs)
        if (failed.isNotEmpty()) {
            val names = all.orEmpty().filter { it.pkg in failed }.joinToString { it.label }
            say("Couldn't freeze $names. Is the service running?")
        }
    }

    fun unfreeze(app: FreezeApp, forGood: Boolean) = work("${if (app.asleep) "Waking" else "Unfreezing"} ${app.label}") {
        if (!Freezer.thaw(app.pkg, forGood)) say("Couldn't ${if (app.asleep) "wake" else "unfreeze"} ${app.label}. Is the service running?")
    }

    fun pin(app: FreezeApp) {
        if (!OpenFrozenActivity.pin(this, app)) say("Your home screen doesn't take shortcuts")
    }

    fun keepInFront(app: FreezeApp) {
        Freezer.front = if (app.pkg in front) front - app.pkg else front + app.pkg
        front = Freezer.front
    }

    fun sortBy(by: FreezeSort) { Freezer.sort = by; sort = by }

    fun settings(app: FreezeApp) = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.pkg, null)))

    /** Android asks before it removes anything. */
    fun uninstall(app: FreezeApp) = startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.pkg, null)))
}

@Composable
internal fun FreezeMenu(host: FreezeHost, app: FreezeApp, expanded: Boolean, close: () -> Unit) {
    @Composable fun Choice(text: String, enabled: Boolean = host.busy == null, action: () -> Unit) =
        DropdownMenuItem({ Text(text) }, { close(); action() }, enabled = enabled)
    DropdownMenu(expanded, close) {
        if (app.frozen) Choice("Unfreeze") { host.unfreeze(app, false) } else Choice("Freeze") { host.freeze(listOf(app.pkg)) }
        if (app.asleep) Choice("Wake up") { host.unfreeze(app, true) }
        else Choice(if (app.frozen) "Unfreeze and take off this list" else "Take off this list") { host.unfreeze(app, true) }
        HorizontalDivider()
        Choice(if (app.pkg in host.front) "Don't keep at the front" else "Keep at the front") { host.keepInFront(app) }
        if (app.opens) Choice("Add to home screen") { host.pin(app) }
        HorizontalDivider()
        Choice("App settings") { host.settings(app) }
        if (!app.preinstalled) Choice("Uninstall") { host.uninstall(app) }
    }
}

@Composable
internal fun SortMenu(host: FreezeHost, expanded: Boolean, close: () -> Unit) = DropdownMenu(expanded, close) {
    for (by in FreezeSort.entries) DropdownMenuItem({ Text(if (by == host.sort) "${by.label} ✓" else by.label) }, { close(); host.sortBy(by) })
}
