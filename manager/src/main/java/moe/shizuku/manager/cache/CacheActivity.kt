@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package moe.shizuku.manager.cache

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.reliability.Shortcuts
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.TribridTheme
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.worker.CacheWorker
import rikka.shizuku.Shizuku

private data class Ui(
    val loading: Boolean = true, val service: Boolean = false, val measured: Boolean = false,
    val total: Long? = null, val free: Long = 0, val apps: List<CacheApp> = emptyList(),
    val plan: CachePlan = CachePlan(), val message: String? = null,
)

class CacheActivity : ComponentActivity() {
    private var ui by mutableStateOf(Ui())
    private val listener: (ShizukuStateMachine.State) -> Unit = { reload() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        CacheCleaner.loadHistory()
        ui = ui.copy(plan = CacheCleaner.plan)
        ShizukuStateMachine.addListener(listener)
        // Also refreshes when a background run ends while this is open
        lifecycleScope.launch { CacheCleaner.history.collect { reload() } }
        setContent {
            val clearing by CacheCleaner.running.collectAsState()
            val history by CacheCleaner.history.collectAsState()
            TribridTheme { Screen(ui, clearing, history, ::finish, ::clear, ::choose) }
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        ShizukuStateMachine.removeListener(listener)
        super.onDestroy()
    }

    private fun reload() {
        lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) {
                val service = Shizuku.pingBinder()
                val measured = if (service) CacheCleaner.allowMeasuring(applicationContext) else CacheCleaner.canMeasure(applicationContext)
                Ui(false, service, measured, CacheCleaner.totalCache(applicationContext), CacheCleaner.freeBytes(), CacheCleaner.apps(applicationContext))
            }
            ui = fresh.copy(plan = ui.plan, message = ui.message)
        }
    }

    private fun clear() {
        lifecycleScope.launch {
            val message = withContext(Dispatchers.IO) {
                runCatching { CacheCleaner.clear(applicationContext, Reason.MANUAL) }.fold(
                    { if (it == null) null else "Freed ${Formatter.formatShortFileSize(this@CacheActivity, it)}" },
                    { "Couldn't clear: ${it.message ?: "the service stopped"}" },
                )
            }
            ui = ui.copy(message = message)
        }
    }

    private fun choose(plan: CachePlan) {
        CacheCleaner.plan = plan
        CacheWorker.sync(applicationContext)
        ui = ui.copy(plan = plan)
    }
}

@Composable
private fun Screen(
    ui: Ui, clearing: Boolean, history: List<CacheRun>, back: () -> Unit, clear: () -> Unit, choose: (CachePlan) -> Unit,
) {
    val c = LocalContext.current
    fun size(b: Long) = Formatter.formatShortFileSize(c, b)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("App cache", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, pad.calculateTopPadding(), 16.dp, pad.calculateBottomPadding() + 24.dp),
        ) {
            item("total") {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text("Cache in all apps", style = MaterialTheme.typography.titleMedium)
                        Text(
                            when { ui.total != null -> size(ui.total); ui.loading -> "…"; else -> "Unknown" },
                            style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                        )
                        if (!ui.loading) Text("${size(ui.free)} free on this phone", color = muted)
                        Button(onClick = clear, enabled = ui.service && !clearing, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                            Text(if (clearing) "Clearing…" else "Clear all caches now")
                        }
                        val note = if (!ui.loading && !ui.service) "Start the service from the home screen first." else ui.message
                        if (note != null) Text(note, Modifier.padding(top = 8.dp), fontWeight = FontWeight.Medium)
                    }
                }
            }
            item("auto") {
                Surface(Modifier.padding(top = 12.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Clear automatically", style = MaterialTheme.typography.titleMedium)
                        Text("Waits until the screen is off. Keeps working after a reboot.", color = muted, style = MaterialTheme.typography.bodyMedium)
                        Choices(listOf(0 to "Off", 6 to "Every 6 hours", 24 to "Daily", 168 to "Weekly"), ui.plan.everyHours) {
                            choose(ui.plan.copy(everyHours = it))
                        }
                        Text("When space is low", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
                        Text("Clears right away when free space drops below this.", color = muted, style = MaterialTheme.typography.bodyMedium)
                        Choices(listOf(0 to "Never", 1 to "1 GB", 2 to "2 GB", 5 to "5 GB"), ui.plan.lowSpaceGb) {
                            choose(ui.plan.copy(lowSpaceGb = it))
                        }
                    }
                }
                Text(
                    "Your files, logins and settings stay. Apps fill their cache again as you use them, and may load a little slower or use some data the first time. Android itself holds on to a small part.",
                    Modifier.padding(8.dp, 12.dp), color = muted, style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (history.isNotEmpty()) {
                item("history") { Heading("Recent, ${size(CacheCleaner.totalFreed)} freed in total") }
                items(history.take(5), key = { "run${it.time}" }) { run ->
                    Row(Modifier.fillMaxWidth().padding(8.dp, 8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(DateUtils.formatDateTime(c, run.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL))
                            Text(run.reason.label, color = muted, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(size(run.freed), fontWeight = FontWeight.Medium)
                    }
                }
            }
            if (!ui.loading && !ui.measured) item("access") {
                TextButton(onClick = { Shortcuts.usageAccess(c) }) { Text("Allow usage access to see each app") }
            }
            if (ui.apps.isNotEmpty()) {
                item("apps") { Heading("Largest caches") }
                items(ui.apps, key = { it.pkg }) { app ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            runCatching { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.pkg, null))) }
                        }.padding(8.dp, 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIcon(app.pkg)
                        Text(app.label, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
                        Text(size(app.bytes), color = muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) =
    Text(text, Modifier.padding(8.dp, 16.dp, 8.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)

@Composable
private fun Choices(options: List<Pair<Int, String>>, chosen: Int, onChoose: (Int) -> Unit) =
    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options)
            FilterChip(selected = value == chosen, onClick = { onChoose(value) }, label = { Text(label) })
    }
