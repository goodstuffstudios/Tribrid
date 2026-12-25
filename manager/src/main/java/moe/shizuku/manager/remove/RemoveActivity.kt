@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package moe.shizuku.manager.remove

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.TribridTheme

class RemoveActivity : ComponentActivity() {
    private var all by mutableStateOf<List<RemovableApp>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val job by Remover.job.collectAsState()
            LaunchedEffect(job?.finished) { if (job?.finished != false) all = withContext(Dispatchers.IO) { Remover.apps() } }
            TribridTheme { Screen(all, job, ::finish) }
        }
    }
}

private enum class Tab(val label: String) { SYSTEM("Came with the phone"), OWN("Your apps"), REMOVED("Removed") }

@Composable
private fun Screen(all: List<RemovableApp>?, job: RemoveJob?, back: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val context = androidx.compose.ui.platform.LocalContext.current
    val tailored = remember(all) { all.orEmpty().any { it.advice != null } }
    var tab by remember { mutableStateOf(Tab.SYSTEM) }
    var level by remember { mutableStateOf<Level?>(null) }
    var suggested by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var unsafe by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<RemovableApp?>(null) }
    var asking by remember { mutableStateOf(false) }
    val busy = job?.finished == false
    val removed = all.orEmpty().filter { !it.installed }
    val shown = remember(all, tab, level, suggested, query) {
        val q = query.trim()
        all.orEmpty().filter {
            when (tab) { Tab.SYSTEM -> it.installed && it.system; Tab.OWN -> it.installed && !it.system; Tab.REMOVED -> !it.installed } &&
                (tab != Tab.SYSTEM || (level == null || it.level == level) && (!suggested || it.advice?.remove == true)) &&
                (it.label.contains(q, true) || it.pkg.contains(q, true))
        }
    }
    val chosen = all.orEmpty().filter { it.pkg in picked && it.installed == (tab != Tab.REMOVED) }
    fun can(app: RemovableApp) = !busy && (!app.installed || app.blocked == null && (unsafe || !app.system || app.level != Level.UNSAFE))
    fun toggle(app: RemovableApp) { picked = if (app.pkg in picked) picked - app.pkg else picked + app.pkg }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Uninstall apps", fontWeight = FontWeight.Bold) },
                    navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (t in Tab.entries) FilterChip(t == tab, { tab = t; picked = emptySet() }, { Text(if (t == Tab.REMOVED && removed.isNotEmpty()) "${t.label}, ${removed.size}" else t.label) })
                }
                if (all == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                if (job != null) Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(job.step, fontWeight = FontWeight.Medium)
                        job.failed.take(5).forEach { Text(it, color = muted, style = MaterialTheme.typography.bodySmall) }
                        if (job.failed.size > 5) Text("and ${job.failed.size - 5} more", color = muted, style = MaterialTheme.typography.bodySmall)
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    if (!busy) TextButton(onClick = { Remover.job.value = null }) { Text("OK") }
                } else if (chosen.isNotEmpty()) Button(
                    onClick = { if (tab == Tab.REMOVED) { Remover.restore(chosen); picked = emptySet() } else asking = true },
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp),
                ) { Text((if (tab == Tab.REMOVED) "Put back " else "Uninstall ") + if (chosen.size == 1) "1 app" else "${chosen.size} apps") }
            }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            item("about") {
                Text(when (tab) {
                    Tab.SYSTEM -> "These are removed for you only. The original stays in Android's own storage, so you can put it back under Removed, but it frees little space. Tap an app to see what it does."
                    Tab.OWN -> "Uninstalling deletes the app and everything it keeps in its private storage. Tribrid can't put these back, but Back up apps can save the app and its files first."
                    Tab.REMOVED -> if (all != null && removed.isEmpty()) "Nothing removed. Apps that came with the phone show up here after you uninstall them." else "Apps that came with the phone and were removed. A big Android update may also bring some back."
                }, Modifier.padding(8.dp, 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (tab == Tab.OWN) item("gone") {
                TextButton({ context.startActivity(android.content.Intent(context, moe.shizuku.manager.traces.TracesActivity::class.java)) }) { Text("App missing, or won't uninstall? See apps that are gone") }
            }
            if (tab == Tab.SYSTEM) item("levels") {
                FlowRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tailored) FilterChip(suggested, { suggested = !suggested }, { Text("Suggested for this phone") })
                    for (l in Level.entries) FilterChip(level == l, { level = if (level == l) null else l }, { Text(l.label) })
                }
                level?.let { Text(it.meaning, Modifier.padding(8.dp, 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium) }
                if (level == Level.UNSAFE) Row(
                    Modifier.fillMaxWidth().toggleable(unsafe, role = Role.Switch) { on -> unsafe = on; if (!on) picked = picked - all.orEmpty().filter { it.level == Level.UNSAFE }.map { it.pkg }.toSet() }.padding(8.dp, 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Let me choose unsafe apps", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Switch(unsafe, null)
                }
            }
            item("search") { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true) }
            if (all != null && shown.isEmpty() && (tab != Tab.REMOVED || removed.isNotEmpty())) item("none") { Text("No apps match", Modifier.padding(8.dp, 16.dp), color = muted) }
            items(shown, key = { it.pkg }) { app ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { open = app }.padding(start = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.alpha(if (app.installed) 1f else 0.55f)) { AppIcon(app.pkg) }
                    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                        Text(app.label, style = MaterialTheme.typography.titleMedium)
                        if (app.label != app.pkg) Text(app.pkg, color = muted, style = MaterialTheme.typography.bodySmall)
                        if (app.system) Badge(app)
                    }
                    Checkbox(app.pkg in picked, { toggle(app) }, enabled = can(app))
                }
            }
        }
    }
    open?.let { app -> Details(app, all.orEmpty(), app.pkg in picked, can(app), { open = null }) { toggle(app); open = null } }
    if (asking) Confirm(chosen, all.orEmpty(), { asking = false }) { keep, drop -> asking = false; Remover.remove(chosen, keep, drop); picked = emptySet() }
}

@Composable
private fun colorOf(level: Level): Color = when (level) {
    Level.RECOMMENDED -> MaterialTheme.colorScheme.primary
    Level.UNSAFE, Level.EXPERT -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun Badge(app: RemovableApp) = Text(
    app.level.label + when (app.advice?.remove) { true -> ", suggested"; false -> ", better kept"; null -> "" },
    color = colorOf(app.level), style = MaterialTheme.typography.labelMedium,
)

@Composable
private fun Details(app: RemovableApp, all: List<RemovableApp>, picked: Boolean, can: Boolean, close: () -> Unit, toggle: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(app.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(app.pkg, color = muted, style = MaterialTheme.typography.bodyMedium)
            if (app.system) {
                app.advice?.let { Text((if (it.remove) "Suggested for this phone. " else "Better kept on this phone. ") + it.why, fontWeight = FontWeight.Medium) }
                Text("${app.level.label}. ${app.level.meaning}", color = colorOf(app.level))
                app.rating?.about?.takeIf { it.isNotBlank() }?.let { Text(it) }
                leftBehind(listOf(app), all)[app]?.let { need -> Text("Needed by ${need.joinToString { it.label }}.", fontWeight = FontWeight.Medium) }
            }
            if (app.installed) app.blocked?.let { Text("Can't be removed. $it.", color = muted) }
            if (app.installed && app.blocked == null && app.system && app.level == Level.UNSAFE && !can) Text("To choose it, tap the Unsafe filter and switch on Let me choose unsafe apps.", color = muted)
            if (can) Button(onClick = toggle, Modifier.fillMaxWidth()) { Text(if (picked) "Don't select" else if (app.installed) "Select to uninstall" else "Select to put back") }
        }
    }
}

@Composable
private fun Confirm(apps: List<RemovableApp>, all: List<RemovableApp>, close: () -> Unit, go: (Boolean, Boolean) -> Unit) {
    val system = apps.filter { it.system }
    val own = apps.filter { !it.system }
    val risky = system.filter { it.level > Level.ADVANCED }.groupBy { it.level }.toSortedMap(reverseOrder())
    val left = leftBehind(system, all)
    val against = system.filter { it.advice?.remove == false }
    var keep by remember { mutableStateOf(false) }
    var drop by remember { mutableStateOf(true) }
    var sure by remember { mutableStateOf(false) }
    val danger = Level.UNSAFE in risky
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (apps.size == 1) "Uninstall ${apps[0].label}?" else "Uninstall ${apps.size} apps?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (apps.size > 1) Text(apps.joinToString { it.label })
                if (own.isNotEmpty()) Text("Logins, settings and saves that aren't backed up elsewhere are deleted.")
                for ((level, list) in risky) Text("${level.label}: ${list.joinToString { it.label }}. ${level.meaning}", color = colorOf(level))
                for (app in against) Text("Better kept, ${app.label}: ${app.advice!!.why}", color = MaterialTheme.colorScheme.error)
                for ((app, need) in left) Text("${app.label} is needed by ${need.joinToString { it.label }}.")
                if (system.isNotEmpty()) {
                    if (system.any { it.updated }) Tick("Remove their updates too. Frees space, and the version from the factory is what you can put back", drop) { drop = it }
                    Tick("Keep their data, in case you put them back", keep) { keep = it }
                }
                if (risky.isNotEmpty()) Text("If the phone doesn't work properly afterwards, a computer can put apps back. The commands are saved in Tribrid/Removed apps.txt. Copy that file to a computer before you go on.")
                if (danger) Tick("I understand that I may have to erase the phone to use it again", sure) { sure = it }
            }
        },
        confirmButton = { TextButton(onClick = { go(keep, drop) }, enabled = !danger || sure) { Text("Uninstall", color = if (!danger || sure) MaterialTheme.colorScheme.error else Color.Unspecified) } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun Tick(text: String, on: Boolean, change: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, null, Modifier.padding(end = 12.dp))
        Text(text)
    }
