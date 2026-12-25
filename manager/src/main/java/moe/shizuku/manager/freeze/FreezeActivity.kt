@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.freeze

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.TribridTheme

class FreezeActivity : FreezeHost() {
    private var auto by mutableStateOf(Freezer.auto)
    private var adding by mutableStateOf(false)

    override fun load() = Freezer.apps()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BackHandler(adding) { adding = false }
            TribridTheme {
                if (adding) Add(all.orEmpty().filter { !it.frozen && it.pkg !in listed }, { adding = false }) { pkgs -> adding = false; freeze(pkgs) }
                else Home(this, all?.let(::ordered), listed, auto, ::finish, { Freezer.auto = it; auto = it }) { adding = true }
            }
        }
    }
}

@Composable
private fun Home(
    host: FreezeHost, all: List<FreezeApp>?, listed: Set<String>, auto: Boolean, back: () -> Unit, onAuto: (Boolean) -> Unit, add: () -> Unit,
) {
    val busy = host.busy
    var sorting by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val awake = all.orEmpty().filter { !it.frozen && !it.asleep && it.pkg in listed }
    val asleep = all.orEmpty().filter { it.asleep }
    val frozen = all.orEmpty().filter { it.frozen }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Freeze apps", fontWeight = FontWeight.Bold) },
                    navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
                    actions = { TextButton(onClick = add, enabled = all != null && busy == null) { Text("Add apps") } },
                )
                if (busy != null || all == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp)) {
            item("about") {
                Text("Frozen apps can't run, notify you or use battery. They keep their data. Android takes their icons off the home screen, so open them here, from the Frozen apps button in the Watchdog notification, or with a shortcut.",
                    Modifier.padding(8.dp, 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            item("auto") {
                Row(Modifier.fillMaxWidth().toggleable(auto, role = Role.Switch, onValueChange = onAuto).padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Freeze again when the screen goes off", style = MaterialTheme.typography.titleMedium)
                        Text("Skips the app you were in, and any that is playing or working in the background.", color = muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    Switch(auto, null)
                }
            }
            if (awake.isNotEmpty()) {
                item("awake") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Heading("Awake", Modifier.weight(1f))
                        TextButton(onClick = { host.freeze(awake.map { it.pkg }) }, enabled = busy == null) { Text(if (awake.size == 1) "Freeze" else "Freeze all") }
                    }
                }
                items(awake, key = { it.pkg }) { Line(host, it) }
            }
            if (all != null) item("frozen") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Heading(if (frozen.isEmpty()) "No frozen apps yet" else "Frozen, ${frozen.size}", Modifier.weight(1f))
                    if (frozen.size > 1) Box {
                        TextButton(onClick = { sorting = true }) { Text("Sort") }
                        SortMenu(host, sorting) { sorting = false }
                    }
                }
            }
            items(frozen, key = { it.pkg }) { Line(host, it) }
            if (asleep.isNotEmpty()) item("asleep") {
                Heading("Asleep, ${asleep.size}")
                Text("Your phone put these to sleep because you hadn't used them for a while. They wake when you open them. Waking or freezing one from here opens it for a moment first, because Android allows no other way.",
                    Modifier.padding(8.dp, 0.dp, 8.dp, 8.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            items(asleep, key = { it.pkg }) { Line(host, it) }
        }
    }
}

@Composable
private fun Line(host: FreezeHost, app: FreezeApp) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(host.busy == null, "Open") { host.open(app) }.padding(8.dp, 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.alpha(if (app.frozen || app.asleep) 0.55f else 1f)) { AppIcon(app.pkg) }
        Text(app.label, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
        Box {
            IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more_24), "More for ${app.label}") }
            FreezeMenu(host, app, menu) { menu = false }
        }
    }
}

@Composable
private fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(8.dp, 16.dp, 8.dp, 4.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

@Composable
private fun Add(apps: List<FreezeApp>, back: () -> Unit, freeze: (List<String>) -> Unit) {
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val shown = remember(apps, query) { apps.filter { it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) }.sortedBy { it.preinstalled } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Choose apps to freeze", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
            )
        },
        bottomBar = {
            if (picked.isNotEmpty()) Button(onClick = { freeze(picked.toList()) }, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp)) {
                Text(if (picked.size == 1) "Freeze 1 app" else "Freeze ${picked.size} apps")
            }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp)) {
            item("search") { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true) }
            items(shown, key = { it.pkg }) { app ->
                Row(
                    Modifier.fillMaxWidth().toggleable(app.pkg in picked, role = Role.Checkbox) { picked = if (it) picked + app.pkg else picked - app.pkg }.padding(8.dp, 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(app.pkg)
                    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                        Text(app.label, style = MaterialTheme.typography.titleMedium)
                        if (app.preinstalled) Text("Came with the phone. Others may rely on it", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Checkbox(app.pkg in picked, null)
                }
            }
        }
    }
}
