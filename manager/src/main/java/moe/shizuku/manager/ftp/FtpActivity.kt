@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.ftp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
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
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.files.Entry
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.files.freeName
import moe.shizuku.manager.sd.TribridTheme

class FtpActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TribridTheme { Screen(::finish) } }
    }
}

private enum class Ask { NAME, PORT, USER, PASSWORD }

@Composable
private fun Screen(back: () -> Unit) {
    val c = LocalContext.current
    val s by Ftp.status.collectAsState()
    var o by remember { mutableStateOf(Ftp.options) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Share?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    fun set(n: FtpOptions) { Ftp.set(n); o = n }
    // The tile can switch it too
    LaunchedEffect(s.running) { o = Ftp.options }
    if (picking) return Picker({ picking = false }) { path, name ->
        val free = freeName(name.replace('\t', ' '), true) { n -> o.shares.any { it.name.equals(n, true) } }
        set(o.copy(shares = o.shares.filter { it.path != path } + Share(free, path)))
        picking = false
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("FTP server", fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            item("on") {
                Option("Share folders", "With computers and phones on the same Wi-Fi, or on this phone's hotspot. Keeps the Watchdog on.", o.on) { set(o.copy(on = it)) }
                s.problem?.let { Text(it, Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error) }
            }
            if (s.running) item("address") {
                Card(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.padding(20.dp)) {
                        if (s.addresses.isEmpty()) Text("Not on a Wi-Fi network or hotspot yet. It starts by itself when you are.")
                        else {
                            if (s.host.isNotEmpty()) {
                                Text("Always the same address")
                                Address(c, "ftp://${s.host}:${o.port}", true)
                                if (!s.host.startsWith(o.name + ".")) Text("Another device already uses ${o.name}.local. Choose another name below.", color = MaterialTheme.colorScheme.error)
                            }
                            Text(if (s.host.isEmpty()) "Address" else "If a device doesn't know that name, use the number. It can change.", Modifier.padding(top = 12.dp))
                            s.addresses.forEach { Address(c, "ftp://$it:${o.port}", s.host.isEmpty()) }
                        }
                        Text(when (s.clients) { 0 -> "Nobody is connected"; 1 -> "1 connection"; else -> "${s.clients} connections" }, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            item("login") {
                Heading("Log in with")
                Value("Name", o.user) { ask = Ask.USER }
                Value("Password", o.password) { ask = Ask.PASSWORD }
            }
            item("folders") {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Folders", Modifier.weight(1f).padding(8.dp), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.titleSmall)
                    FilledTonalIconButton({ picking = true }) { Icon(painterResource(R.drawable.ic_add_24), "Add a folder") }
                }
                if (o.shares.isEmpty()) Text("Nothing is shared yet. Tap + to choose a folder.", Modifier.padding(8.dp), color = muted)
            }
            items(o.shares, key = { it.path }) { f -> Value(f.name, if (f.readOnly) "Read only" else "Can change", f.path) { editing = f } }
            item("address settings") {
                Heading("Address")
                Value("Name on the network", "${o.name}.local") { ask = Ask.NAME }
                Value("Port", o.port.toString()) { ask = Ask.PORT }
                Text("On Windows, paste the address into the bar at the top of File Explorer. FTP isn't encrypted, so use it on networks you trust. It is never reachable over mobile data.",
                    Modifier.padding(8.dp, 16.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    when (ask) {
        Ask.NAME -> Typed("Name on the network", o.name, "Small letters, numbers and dashes. Your phones each need their own name.", { goodName(it) }, { ask = null }) { set(o.copy(name = it)) }
        Ask.PORT -> Typed("Port", o.port.toString(), "From 1024 to 65535. Usually 2121", { it.toIntOrNull() in 1024..65535 }, { ask = null }) { set(o.copy(port = it.toInt())) }
        Ask.USER -> Typed("Name", o.user, "Without spaces", { it.matches(Regex("[A-Za-z0-9._-]{1,30}")) }, { ask = null }) { set(o.copy(user = it)) }
        Ask.PASSWORD -> Typed("Password", o.password, "At least 6 characters, without spaces", { it.matches(Regex("[!-~]{6,60}")) }, { ask = null }) { set(o.copy(password = it)) }
        null -> {}
    }
    editing?.let { f ->
        var name by remember(f) { mutableStateOf(f.name) }
        var only by remember(f) { mutableStateOf(f.readOnly) }
        val ok = name.isNotBlank() && name.none { it == '/' || it == '\t' || it == '\n' } && name.trim() !in setOf(".", "..") && o.shares.none { it != f && it.name.equals(name.trim(), true) }
        AlertDialog({ editing = null }, title = { Text("Shared folder") }, text = {
            Column {
                Text(f.path, color = muted, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(name, { name = it }, Modifier.padding(vertical = 8.dp), label = { Text("Shown as") }, singleLine = true, isError = !ok)
                Option("Read only", "Others can copy from it, but not change it", only) { only = it }
            }
        }, confirmButton = {
            TextButton({ set(o.copy(shares = o.shares.map { if (it == f) f.copy(name = name.trim(), readOnly = only) else it })); editing = null }, enabled = ok) { Text("Save") }
        }, dismissButton = { TextButton({ set(o.copy(shares = o.shares - f)); editing = null }) { Text("Stop sharing") } })
    }
}

@Composable
private fun Address(c: Context, url: String, strong: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(url, Modifier.weight(1f), style = if (strong) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge, fontWeight = if (strong) FontWeight.Bold else null)
        TextButton({
            c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FTP", url))
            Toast.makeText(c, "Copied", Toast.LENGTH_SHORT).show()
        }) { Text("Copy") }
    }
}

@Composable
private fun Picker(cancel: () -> Unit, choose: (String, String) -> Unit) {
    val c = LocalContext.current
    val tops = remember {
        listOf("Phone" to Environment.getExternalStorageDirectory().path) + moe.shizuku.manager.sd.Device(c.applicationContext as android.app.Application).cards().map { it.name to it.path }
    }
    var at by remember { mutableStateOf<String?>(null) }
    var inside by remember { mutableStateOf<Result<List<Entry>>?>(null) }
    val top = tops.firstOrNull { at == it.second }
    fun up() { val a = at; when { a == null -> cancel(); top != null -> at = null; else -> at = a.substringBeforeLast('/') } }
    BackHandler { up() }
    LaunchedEffect(at) {
        inside = null
        val a = at ?: return@LaunchedEffect
        inside = withContext(Dispatchers.IO) { runCatching { Files.list(a).filter { it.folder }.sortedBy { it.name.lowercase() } } }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(at?.let { a -> top?.first ?: a.substringAfterLast('/') } ?: "Choose a folder", fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = ::up) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } })
    }, bottomBar = {
        at?.let { a -> Button({ choose(a, top?.first ?: a.substringAfterLast('/')) }, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp)) { Text("Share this folder") } }
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp)) {
            if (at == null) items(tops) { (name, path) -> Line(name) { at = path } }
            else {
                val r = inside
                if (r == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                r?.exceptionOrNull()?.let { item { Text(it.message ?: "This folder can't be opened", Modifier.padding(8.dp)) } }
                r?.getOrNull()?.let { l ->
                    if (l.isEmpty()) item { Text("No folders in here", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(l, key = { it.path }) { e -> Line(e.name) { at = e.path } }
                }
            }
        }
    }
}

@Composable
private fun Line(name: String, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(8.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(painterResource(R.drawable.ic_folder_24), null, tint = MaterialTheme.colorScheme.primary)
    Text(name, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Typed(title: String, old: String, hint: String, ok: (String) -> Boolean, close: () -> Unit, save: (String) -> Unit) {
    var text by remember { mutableStateOf(old) }
    val good = ok(text.trim())
    AlertDialog(close, title = { Text(title) }, text = { OutlinedTextField(text, { text = it }, singleLine = true, isError = !good, supportingText = { Text(hint) }) },
        confirmButton = { TextButton({ save(text.trim()); close() }, enabled = good) { Text("Save") } }, dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(8.dp, 20.dp, 8.dp, 4.dp), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.titleSmall)

@Composable
private fun Value(title: String, value: String, detail: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(8.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Text(value, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Option(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(on, null)
    }
}
