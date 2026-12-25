@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.running

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.TribridTheme

data class RunningState(
    val apps: List<RunningApp>? = null, val memory: Memory = Running.memory(), val kept: Set<String> = Running.kept, val alone: Set<String> = Running.alone,
    val strict: Boolean = Running.strict, val busy: Boolean = false, val message: String? = null, val installed: List<Pair<String, String>> = emptyList(),
)

class RunningViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(RunningState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val pm = app.packageManager
            val all = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }.filter { it.packageName != app.packageName }.map { it.packageName to it.loadLabel(pm).toString() }
            _state.update { s -> s.copy(installed = all.sortedWith(compareBy({ it.first !in s.alone }, { it.second.lowercase() }))) }
        }
    }

    fun refresh() = work { null }

    private fun work(block: suspend () -> String?) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val said = runCatching { block() }
            val apps = runCatching { Running.list() }
            _state.update { it.copy(busy = false, apps = apps.getOrNull() ?: it.apps, memory = Running.memory(),
                message = if (said.isFailure || apps.isFailure) "Start the Tribrid service to see what is running" else said.getOrNull()) }
        }
    }

    fun close(pkgs: List<String>) = work {
        Running.closeAndMeasure(pkgs)
    }

    fun keep(pkg: String, on: Boolean) { Running.keep(pkg, on); _state.update { it.copy(kept = Running.kept) } }
    fun alone(pkg: String, on: Boolean) { Running.setAlone(pkg, on); _state.update { it.copy(alone = Running.alone) } }
    fun strict(on: Boolean) { Running.strict = on; _state.update { it.copy(strict = on) } }
}

class RunningActivity : ComponentActivity() {
    private val vm: RunningViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            TribridTheme { Screen(s, vm, ::finish) }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refresh()
    }
}

@Composable
private fun Screen(s: RunningState, vm: RunningViewModel, back: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    // Read here so that keeping an app or changing the switch redraws the button
    val closable = remember(s.apps, s.kept, s.strict) { Running.closable(s.apps.orEmpty()) }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Running apps", fontWeight = FontWeight.Bold) },
                    navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
                    actions = { if (!choosing) TextButton(onClick = vm::refresh, enabled = !s.busy) { Text("Refresh") } },
                )
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!choosing, { choosing = false }, { Text("Running now") })
                    FilterChip(choosing, { choosing = true }, { Text("Open alone") })
                }
                if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            if (!choosing && closable.isNotEmpty()) Button(
                onClick = { vm.close(closable.map { it.pkg }) }, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), enabled = !s.busy,
            ) { Text(if (closable.size == 1) "Close 1 background app" else "Close ${closable.size} background apps") }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            if (choosing) {
                item("about") { Note("When you open one of these, Tribrid closes the other background apps first, and checks again after 15 seconds. Apps you keep running are left alone. For games, Game boost does more.") }
                item("strict") { Strict(s.strict, vm::strict) }
                item("search") { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true) }
                items(s.installed.filter { it.second.contains(query.trim(), true) || it.first.contains(query.trim(), true) }, key = { it.first }) { (pkg, label) ->
                    Row(Modifier.fillMaxWidth().toggleable(pkg in s.alone, role = Role.Switch) { vm.alone(pkg, it) }.padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(pkg)
                        Text(label, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
                        Switch(pkg in s.alone, null)
                    }
                }
            } else {
                item("memory") {
                    val c = LocalContext.current
                    val used = s.memory.total - s.memory.available
                    Column(Modifier.padding(8.dp)) {
                        Text("${Formatter.formatShortFileSize(c, s.memory.available)} available of ${Formatter.formatShortFileSize(c, s.memory.total)}",
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        LinearProgressIndicator({ used.toFloat() / s.memory.total }, Modifier.fillMaxWidth().padding(vertical = 12.dp), drawStopIndicator = {})
                        if (s.message != null) Text(s.message, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Medium)
                    }
                    Note("Android keeps idle apps in memory so that they open faster, and drops them when it needs room. Closing them helps most just before something heavy.")
                }
                item("strict") { Strict(s.strict, vm::strict) }
                for (use in Use.entries) {
                    val apps = s.apps.orEmpty().filter { it.use == use }
                    if (apps.isEmpty()) continue
                    item(use.name) { Text(use.label, Modifier.padding(8.dp, 16.dp, 8.dp, 4.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                    items(apps, key = { it.pkg }) { Line(it, it.pkg in s.kept, !s.busy, vm) }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) =
    Text(text, Modifier.padding(8.dp, 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Strict(on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
        Text("Close busy apps too", style = MaterialTheme.typography.titleMedium)
        Text("Stops music, downloads, VPNs and ad blockers in the background.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Switch(on, null)
}

@Composable
private fun Line(app: RunningApp, kept: Boolean, enabled: Boolean, vm: RunningViewModel) {
    val c = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var menu by remember { mutableStateOf(false) }
    // Tribrid, the system and the app on screen can't be closed from here
    val can = !app.needed && app.use != Use.ANDROID
    Box {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { menu = true }.padding(8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(app.pkg)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(app.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val notes = listOfNotNull(if (app.processes > 1) "${app.processes} processes" else null, if (kept) "kept running" else if (app.needed && app.use != Use.ANDROID) "needed by the phone" else null)
                if (notes.isNotEmpty()) Text(notes.joinToString(", ").replaceFirstChar { it.uppercase() }, color = muted, style = MaterialTheme.typography.bodySmall)
            }
            Text(Formatter.formatShortFileSize(c, app.kb * 1024), fontWeight = FontWeight.Medium)
        }
        DropdownMenu(menu, { menu = false }) {
            if (can) {
                DropdownMenuItem({ Text("Close") }, { menu = false; vm.close(listOf(app.pkg)) }, enabled = enabled)
                DropdownMenuItem({ Text(if (kept) "Don't keep running" else "Keep running") }, { menu = false; vm.keep(app.pkg, !kept) })
            }
            DropdownMenuItem({ Text("App settings") }, {
                menu = false
                runCatching { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.pkg, null))) }
            })
        }
    }
}
