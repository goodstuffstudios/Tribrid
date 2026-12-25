@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.backup

import android.content.Intent
import android.content.pm.ApplicationInfo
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.files.FilesActivity
import moe.shizuku.manager.files.percent
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.Card
import moe.shizuku.manager.sd.Device
import moe.shizuku.manager.sd.TribridTheme

private const val PHONE = "/storage/emulated/0"

class BackupActivity : ComponentActivity() {
    private var apps by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var cards by mutableStateOf<List<Card>>(emptyList())
    private var backups by mutableStateOf<List<AppBackup>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val job by Backups.job.collectAsState()
            LaunchedEffect(job?.finished) { reload() }
            TribridTheme { Screen(apps, cards, backups, job, ::finish) }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            apps = packageManager.getInstalledApplications(0).filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != packageName }
                .map { it.packageName to it.loadLabel(packageManager).toString() }.sortedBy { it.second.lowercase() }
        }
    }

    private fun reload() {
        lifecycleScope.launch(Dispatchers.IO) {
            cards = Device(application).cards()
            backups = runCatching { Backups.list(listOf(PHONE) + cards.map { it.path }) }.getOrDefault(emptyList())
        }
    }
}

@Composable
private fun Screen(apps: List<Pair<String, String>>, cards: List<Card>, backups: List<AppBackup>?, job: BackupJob?, back: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var saved by remember { mutableStateOf(false) }
    var root by remember { mutableStateOf(PHONE) }
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var open by remember { mutableStateOf<AppBackup?>(null) }
    var deleting by remember { mutableStateOf<AppBackup?>(null) }
    val busy = job?.finished == false
    val copying by Files.job.collectAsState()
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Back up apps", fontWeight = FontWeight.Bold) },
                    navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
                )
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!saved, { saved = false }, { Text("Installed apps") })
                    FilterChip(saved, { saved = true }, { Text(if (backups.isNullOrEmpty()) "Backups" else "Backups, ${backups.size}") })
                }
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                if (job != null) Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(job.step, fontWeight = FontWeight.Medium)
                        job.failed.take(5).forEach { Text(it, color = muted, style = MaterialTheme.typography.bodySmall) }
                        if (busy) copying?.takeIf { it.running }?.let { p -> LinearProgressIndicator({ p.percent() / 100f }, Modifier.fillMaxWidth().padding(top = 8.dp), drawStopIndicator = {}) }
                            ?: LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    TextButton(onClick = { if (busy) Files.cancel() else Backups.job.value = null }) { Text(if (busy) "Stop" else "OK") }
                } else if (!saved && picked.isNotEmpty()) Button(
                    onClick = { Backups.make(apps.filter { it.first in picked }, root); picked = emptySet() }, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp),
                ) { Text(if (picked.size == 1) "Back up 1 app" else "Back up ${picked.size} apps") }
            }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            if (!saved) {
                item("about") {
                    Text("Saves the app itself and the files it keeps in shared storage, such as game downloads and media. Logins, settings and saves in its private storage aren't included: Android only opens that with root. Check that an app syncs or exports those before you delete it.",
                        Modifier.padding(8.dp, 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
                }
                if (cards.isNotEmpty()) item("where") {
                    Text("Save to", Modifier.padding(8.dp, 12.dp, 8.dp, 0.dp), style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((path, name) in listOf(PHONE to "Phone") + cards.map { it.path to it.name }) FilterChip(path == root, { root = path }, { Text(name) })
                    }
                }
                item("search") { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true) }
                items(apps.filter { it.second.contains(query.trim(), true) || it.first.contains(query.trim(), true) }, key = { it.first }) { (pkg, label) ->
                    Row(Modifier.fillMaxWidth().toggleable(pkg in picked, enabled = !busy, role = Role.Checkbox) { picked = if (it) picked + pkg else picked - pkg }.padding(8.dp, 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(pkg)
                        Text(label, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
                        Checkbox(pkg in picked, null, enabled = !busy)
                    }
                }
            } else {
                if (backups?.isEmpty() == true) item("none") { Text("No backups on this phone or its cards yet. They go in Tribrid/Backups.", Modifier.padding(8.dp, 24.dp), color = muted) }
                items(backups.orEmpty(), key = { it.path }) { b ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(!busy) { open = b }.padding(8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(b.pkg)
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Text(b.label, style = MaterialTheme.typography.titleMedium)
                            Text(b.name + ", " + (cards.firstOrNull { b.path.startsWith(it.path + "/") }?.name ?: "Phone"), color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
    open?.let { b -> Restore(b, { open = null }) { open = null; deleting = b } }
    deleting?.let { b ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this backup of ${b.label}?") },
            text = { Text("${b.name}. The installed app isn't touched.") },
            confirmButton = { TextButton(onClick = { deleting = null; Backups.delete(b) }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Restore(b: AppBackup, close: () -> Unit, delete: () -> Unit) {
    val c = LocalContext.current
    val installed = remember(b) { runCatching { c.packageManager.getApplicationInfo(b.pkg, 0) }.isSuccess }
    val hasFiles = FILE_PARTS.any { it in b.parts }
    var app by remember(b) { mutableStateOf(!installed) }
    var files by remember(b) { mutableStateOf(hasFiles) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(b.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(b.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Tick("The app", if (installed) "Already installed. An older version can't replace a newer one" else "Not installed now", app) { app = it }
            if (hasFiles) Tick("Its files", "Replaces files with the same name, and closes the app first", files) { files = it }
            Button(onClick = { Backups.restore(b, app, files); close() }, Modifier.fillMaxWidth().padding(top = 12.dp), enabled = app || files && installed) { Text("Restore") }
            Row {
                TextButton(onClick = { close(); c.startActivity(Intent(c, FilesActivity::class.java).putExtra(FilesActivity.PATH, b.path)) }) { Text("Show in Files") }
                TextButton(onClick = delete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun Tick(title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Checkbox(on, null)
    }
