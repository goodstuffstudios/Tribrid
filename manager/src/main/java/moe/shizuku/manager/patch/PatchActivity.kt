@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.patch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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

class PatchActivity : ComponentActivity() {
    private var apps by mutableStateOf<List<PatchApp>?>(null)
    private var modules by mutableStateOf<List<Module>>(emptyList())
    private var app by mutableStateOf<PatchApp?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val job by Patch.job.collectAsState()
            fun leave() { if (job?.step == null) { Patch.forget(); app = null; reload() } else finish() }
            BackHandler(app != null || job != null) { leave() }
            TribridTheme {
                val now = job
                val chosen = app
                when {
                    now != null -> Progress(now, ::leave)
                    chosen != null -> Choose(chosen, modules, ::reload, { app = null }, { Patch.make(chosen, it) }) { Patch.restore(chosen) }
                    else -> Pick(apps, ::finish) { app = it }
                }
            }
        }
        reload()
    }

    private fun reload() {
        lifecycleScope.launch(Dispatchers.IO) {
            val found = Patch.apps() to Patch.modules()
            withContext(Dispatchers.Main) { apps = found.first; modules = found.second }
        }
    }
}

@Composable
private fun Page(title: String, back: () -> Unit, bottom: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) = Scaffold(
    topBar = {
        TopAppBar(
            title = { Text(title, fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
        )
    },
    bottomBar = { Box(Modifier.navigationBarsPadding()) { bottom() } },
    content = content,
)

@Composable
private fun Pick(apps: List<PatchApp>?, back: () -> Unit, choose: (PatchApp) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var query by remember { mutableStateOf("") }
    val shown = remember(apps, query) { apps.orEmpty().filter { it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) } }
    Page("Patch apps", back) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp)) {
            item("about") {
                Text("Adds modules to one app, without root. The app has to be installed again with a new signature, so it starts empty and stops updating from the Play Store.",
                    Modifier.padding(8.dp, 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            item("search") { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true) }
            if (apps == null) item("wait") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            items(shown, key = { it.pkg }) { a ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { choose(a) }.padding(8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(a.pkg)
                    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                        Text(a.label, style = MaterialTheme.typography.titleMedium)
                        if (a.patched || a.missing) Text(if (a.missing) "Not installed. The original can go back" else "Patched", color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun Choose(app: PatchApp, modules: List<Module>, reload: () -> Unit, back: () -> Unit, patch: (List<Module>) -> Unit, restore: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var on by remember { mutableStateOf((if (app.patched) Patch.lastUsed(app.pkg) else null) ?: setOf(Patch.BUILT_IN)) }
    var online by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Module?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(app.pkg) {
        online = withContext(Dispatchers.IO) { Patch.onlineGame(app.pkg) }
        if (online) on = on - Patch.GAMES
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) scope.launch {
            adding = true
            val got = withContext(Dispatchers.IO) { runCatching { Patch.add(file) } }
            adding = false
            got.onSuccess { on = on + it.pkg; reload() }.onFailure { problem = it.message ?: "This file can't be used" }
        }
    }
    var asking by remember { mutableStateOf(false) }
    if (app.missing) return Page(app.label, back) { pad ->
        Column(Modifier.padding(pad).padding(24.dp)) {
            Text("Patching this app stopped halfway, so it isn't installed. Tribrid kept the original.")
            Button(onClick = restore, Modifier.padding(top = 16.dp)) { Text("Put the original back") }
        }
    }
    Page(app.label, back, bottom = {
        Button(onClick = { patch(modules.filter { it.pkg in on }) }, Modifier.fillMaxWidth().padding(16.dp, 8.dp), enabled = !adding && modules.any { it.pkg in on }) {
            Text(if (app.patched) "Patch again" else "Make a patched copy")
        }
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp)) {
            item("head") {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Modules", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    FilledTonalIconButton({ picker.launch(arrayOf("*/*")) }, enabled = !adding) { Icon(painterResource(R.drawable.ic_add_24), "Add a module file") }
                }
                if (adding) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            items(modules, key = { it.pkg }) { m ->
                val blocked = m.pkg == Patch.GAMES && online
                Row(Modifier.fillMaxWidth().toggleable(m.pkg in on, enabled = !blocked, role = Role.Checkbox) { on = if (it) on + m.pkg else on - m.pkg }.padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(m.label, style = MaterialTheme.typography.titleMedium)
                        if (blocked) Text("Not for this one, because it is an online game", color = muted, style = MaterialTheme.typography.bodyMedium)
                        else if (m.about.isNotEmpty()) Text(m.about, color = muted, style = MaterialTheme.typography.bodyMedium)
                        if (!madeFor(m.scope, app.pkg)) Text("Made for other apps, so it may do nothing here", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        Text(if (m.asset != null) "Made by Tribrid" else (if (m.added) "Added by you" else "Installed on this phone") + (if (m.version.isEmpty()) "" else ", version ${m.version}"),
                            color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (m.added) IconButton({ removing = m }) { Icon(painterResource(R.drawable.ic_close_24), "Remove ${m.label}") }
                    Checkbox(m.pkg in on, null, enabled = !blocked)
                }
            }
            item("add") {
                Text("Tap + to add a module you downloaded. A module can read and change everything in the app you put it in, so only use ones you trust. Some have settings that only work if the module is also installed as an app.",
                    Modifier.padding(8.dp, 12.dp, 8.dp, 0.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            item("note") {
                Text("Making the copy changes nothing yet. Apps that check their own signature on a server, like banking apps and some games, may refuse to work, and signing in with Google may fail.",
                    Modifier.padding(8.dp, 12.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (app.patched && app.restorable) item("restore") { OutlinedButton(onClick = { asking = true }, Modifier.padding(8.dp)) { Text("Put the original back") } }
        }
    }
    problem?.let {
        AlertDialog({ problem = null }, { TextButton({ problem = null }) { Text("OK") } }, title = { Text("This module can't be added") }, text = { Text(it) })
    }
    removing?.let { m ->
        AlertDialog({ removing = null }, { TextButton({ Patch.remove(m); on = on - m.pkg; removing = null; reload() }) { Text("Remove") } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } }, title = { Text("Remove ${m.label}?") },
            text = { Text("Removes Tribrid's copy of it. Apps you already patched with it keep it.") })
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Put the original ${app.label} back?") },
        text = { Text("Uninstalls the patched app with its data, then installs the original.") },
        confirmButton = { TextButton(onClick = { asking = false; restore() }) { Text("Put back") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Progress(j: PatchJob, leave: () -> Unit) {
    Page(j.label, leave) { pad ->
        Column(Modifier.padding(pad).padding(24.dp)) {
            when {
                j.step != null -> {
                    Text(j.step, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp))
                    Text("Big apps take a few minutes. This continues if you leave.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                j.error != null -> {
                    Text("That didn't work", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(j.error, Modifier.padding(vertical = 12.dp))
                    Button(onClick = leave) { Text("OK") }
                }
                j.ready -> {
                    Text("The patched copy is ready", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        if (j.replaces) "Installing it uninstalls ${j.label} first. Everything it keeps on this phone is deleted: logins, settings, and chats or saves that aren't backed up. Tribrid keeps a copy of the original app, but not of its data."
                        else "It replaces the patched ${j.label} you have. Its data stays.",
                        Modifier.padding(vertical = 12.dp),
                    )
                    Button(onClick = Patch::install) { Text(if (j.replaces) "Delete its data and install" else "Install") }
                    TextButton(onClick = leave) { Text("Cancel") }
                }
                else -> {
                    Text(j.done.orEmpty(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Button(onClick = leave, Modifier.padding(top = 16.dp)) { Text("OK") }
                }
            }
        }
    }
}
