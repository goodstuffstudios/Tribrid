@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.traces

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.TribridTheme

class TracesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TribridTheme { Screen(::finish) } }
    }
}

@Composable
private fun Screen(back: () -> Unit) {
    val c = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val job by Traces.job.collectAsState()
    val busy = job?.finished == false
    var all by remember { mutableStateOf<List<Trace>?>(null) }
    var sizes by remember { mutableStateOf(emptyMap<String, Long>()) }
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var asking by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf<Checked?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(job?.finished) {
        if (job?.finished == false) return@LaunchedEffect
        val found = withContext(Dispatchers.IO) { Traces.list() }
        all = found
        picked = picked intersect found.map { it.pkg }.toSet()
        for (t in found) if (t.folders.isNotEmpty()) sizes = sizes + (t.pkg to withContext(Dispatchers.IO) { Traces.size(t) })
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) scope.launch {
            checking = true
            checked = withContext(Dispatchers.IO) { runCatching { Traces.check(file) }.getOrElse { Checked("", "This file can't be checked", it.message ?: "Something went wrong") } }
            checking = false
        }
    }
    val shown = all.orEmpty().filter { it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) }
    val chosen = all.orEmpty().filter { it.pkg in picked }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(title = { Text("Apps that are gone", fontWeight = FontWeight.Bold) },
                    navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } })
                if (all == null || checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            val j = job
            if (j != null || chosen.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                if (j != null) Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(j.step, fontWeight = FontWeight.Medium)
                        j.failed.take(5).forEach { Text(it, color = muted, style = MaterialTheme.typography.bodySmall) }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    if (!busy) TextButton({ Traces.job.value = null }) { Text("OK") }
                } else Button({ asking = true }, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp)) { Text("Remove " + if (chosen.size == 1) "1 record" else "${chosen.size} records") }
            }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            item("about") {
                Text("Android still has a record of these, so it offers an update, or refuses, when you install them again. Removing the record also deletes the data the app left, such as saved games.",
                    Modifier.padding(8.dp, 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
                Text("If an app was on an SD card you still have, put the card back instead. To keep the data, install the same app from the Play Store.",
                    Modifier.padding(8.dp, 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton({ picker.launch(arrayOf("*/*")) }, Modifier.padding(8.dp), enabled = !checking && !busy) { Text("Check an app file") }
            }
            item("search") { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search by name, or com.name") }, singleLine = true) }
            if (all != null && shown.isEmpty()) item("none") { Text(if (query.isBlank()) "None found. Every app Android knows is really there." else "No record of that", Modifier.padding(8.dp, 16.dp), color = muted) }
            items(shown, key = { it.pkg }) { t ->
                Row(Modifier.fillMaxWidth().toggleable(t.pkg in picked, enabled = !busy, role = Role.Checkbox) { picked = if (it) picked + t.pkg else picked - t.pkg }.padding(8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(t.label, style = MaterialTheme.typography.titleMedium)
                        if (t.label != t.pkg) Text(t.pkg, color = muted, style = MaterialTheme.typography.bodySmall)
                        Text(t.why.text, color = muted, style = MaterialTheme.typography.bodyMedium)
                        Text(if (t.folders.isEmpty()) "Private data only" else sizes[t.pkg]?.let { "${Formatter.formatShortFileSize(c, it)} of files, and private data" } ?: "Measuring…", color = muted, style = MaterialTheme.typography.bodySmall)
                        TextButton({ runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${t.pkg}"))) } }, contentPadding = PaddingValues(0.dp)) { Text("Install again from the Play Store") }
                    }
                    Checkbox(t.pkg in picked, null, enabled = !busy)
                }
            }
        }
    }
    checked?.let { r ->
        AlertDialog({ checked = null }, title = { Text(r.label) }, text = { Column { if (r.pkg.isNotEmpty()) Text(r.pkg, color = muted); Text(r.text, Modifier.padding(top = 8.dp)) } },
            confirmButton = { if (r.trace != null) TextButton({ picked = setOf(r.pkg); checked = null; asking = true }) { Text("Remove the record") } else TextButton({ checked = null }) { Text("OK") } },
            dismissButton = { if (r.trace != null) TextButton({ checked = null }) { Text("Cancel") } })
    }
    if (asking && chosen.isNotEmpty()) AlertDialog({ asking = false }, title = { Text(if (chosen.size == 1) "Remove ${chosen[0].label}?" else "Remove ${chosen.size} records?") },
        text = {
            Text((if (chosen.size > 1) chosen.take(8).joinToString { it.label } + (if (chosen.size > 8) " and ${chosen.size - 8} more" else "") + ". " else "") +
                "Everything " + (if (chosen.size == 1) "it" else "they") + " left on this phone is deleted, such as saves and logins. This can't be undone." +
                if (chosen.any { it.why == Why.PROFILE }) " Copies in other profiles, like Secure Folder, are uninstalled too." else "")
        },
        confirmButton = { TextButton({ asking = false; Traces.remove(chosen); picked = emptySet() }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ asking = false }) { Text("Cancel") } })
}
