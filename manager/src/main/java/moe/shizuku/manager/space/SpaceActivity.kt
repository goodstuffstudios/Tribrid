@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.space

import android.app.Application
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.cache.CacheCleaner
import moe.shizuku.manager.files.Conflict
import moe.shizuku.manager.files.Entry
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.files.FilesActivity
import moe.shizuku.manager.files.Folder
import moe.shizuku.manager.files.Op
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.Card
import moe.shizuku.manager.sd.Device
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.sd.TribridTheme
import moe.shizuku.manager.traces.Traces
import moe.shizuku.manager.traces.TracesActivity

private const val PHONE = "/storage/emulated/0"

enum class View(val label: String) { OVERVIEW("Overview"), FOLDERS("Folders"), FILES("Big files"), LEFTOVERS("Leftovers"), APPS("Apps") }

data class SpaceState(
    val root: String = PHONE, val cards: List<Card> = emptyList(), val view: View = View.OVERVIEW, val folder: String = PHONE,
    val folders: Map<String, Folder> = emptyMap(), val big: List<Entry> = emptyList(), val phone: Phone? = null,
    val orphans: List<Folder> = emptyList(), val installers: List<Entry> = emptyList(), val picked: Set<String> = emptySet(),
    /** App whose details are open, and its folders in shared storage. Null places = still looking. */
    val app: AppSpace? = null, val places: List<String>? = null,
    val scanning: Boolean = false, val error: String? = null, val removing: String? = null,
) {
    val rootName get() = cards.firstOrNull { it.path == root }?.name ?: "Phone"
    val inside get() = folders.values.filter { it.path != folder && it.path.substringBeforeLast('/') == folder }.sortedByDescending { it.size }
}

class SpaceViewModel(app: Application) : AndroidViewModel(app) {
    private val device = Device(app)
    private val pm = app.packageManager
    private val _state = MutableStateFlow(SpaceState())
    val state = _state.asStateFlow()
    private var job: Job? = null

    init {
        scan()
        viewModelScope.launch {
            var running = false
            Files.job.collect { p ->
                if (running && p?.running != true) scan()
                running = p?.running == true
            }
        }
    }

    fun pick(path: String) = _state.update { it.copy(picked = if (path in it.picked) it.picked - path else it.picked + path) }

    fun deletePicked() {
        val paths = _state.value.picked.toList()
        _state.update { it.copy(picked = emptySet()) }
        viewModelScope.launch(Dispatchers.IO) {
            val problem = runCatching { Files.start(Op.DELETE, paths, null, Conflict.SKIP) }.getOrElse { it.message }
            if (problem != null) _state.update { it.copy(error = problem) }
        }
    }

    private suspend fun orphans(root: String, folders: Map<String, Folder>): List<Folder> {
        val known = pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES).mapTo(HashSet()) { it.packageName }
        val all = listOf("data", "obb", "media").flatMap { d -> runCatching { Files.list("$root/Android/$d") }.getOrDefault(emptyList()) }
        return orphans(all.filter { it.folder }.map { it.path }, known).map { folders[it] ?: Folder(it, 0, 0) }.sortedByDescending { it.size }
    }

    /** Views to return to. */
    private val past = ArrayDeque<Pair<View, String>>()

    private fun leaveTo(change: (SpaceState) -> SpaceState) {
        val s = _state.value
        past.addLast(s.view to s.folder)
        _state.update(change)
    }

    fun look(app: AppSpace?) {
        _state.update { it.copy(app = app, places = null) }
        if (app == null) return
        viewModelScope.launch(Dispatchers.IO) {
            val helper = runCatching { Files.helper() }.getOrNull()
            val found = (listOf(PHONE) + _state.value.cards.map { it.path }).flatMap { r -> listOf("data", "media", "obb").map { "$r/Android/$it/${app.pkg}" } }
                .filter { path -> runCatching { helper?.isFolder(path) }.getOrNull() == true }
            _state.update { if (it.app == app) it.copy(places = found) else it }
        }
    }

    /** Core parts of Android, which break if their data goes. */
    fun canClear(pkg: String) = pkg != getApplication<Application>().packageName &&
        runCatching { pm.getApplicationInfo(pkg, 0).uid % 100_000 >= 10_000 }.getOrDefault(false)

    /** Part of Android without a screen of its own: contacts, messages and media lists live in such apps. */
    fun isPart(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0 }.getOrDefault(false) &&
        pm.getLaunchIntentForPackage(pkg) == null

    fun clear(app: AppSpace) = act(app, "Couldn't clear ${app.label}") {
        val user = (Process.myUid() / 100_000).toString()
        Platform.shell("pm", "clear", "--user", user, app.pkg).second.trim().takeIf { "Success" !in it }
    }

    private fun act(app: AppSpace, failed: String, block: suspend () -> String?) {
        _state.update { it.copy(app = null, removing = app.pkg) }
        viewModelScope.launch(Dispatchers.IO) {
            val problem = runCatching { block() }.getOrElse { it.message ?: "the service stopped" }
            _state.update { it.copy(removing = null, error = problem?.let { p -> "$failed: $p" }) }
            if (problem == null) scan()
        }
    }

    fun choose(root: String) {
        past.clear()
        _state.update { SpaceState(root = root, folder = root, cards = it.cards, view = if (it.view == View.APPS && root != PHONE) View.OVERVIEW else it.view) }
        scan()
    }

    fun show(view: View) = leaveTo { it.copy(view = view) }
    fun enter(folder: String) = leaveTo { it.copy(folder = folder, view = View.FOLDERS) }

    fun back(): Boolean {
        val (view, folder) = past.removeLastOrNull() ?: return false
        _state.update { it.copy(view = view, folder = folder) }
        return true
    }

    fun scan() {
        job?.cancel()
        val root = _state.value.root
        _state.update { it.copy(scanning = true, error = null) }
        job = viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val cards = device.cards()
                _state.update { it.copy(cards = cards) }
                val apps = async { if (root == PHONE) runCatching { appSizes() }.getOrDefault(emptyList()) else null }
                val found = Files.scan(root)
                val map = found.folders.associateBy { it.path }
                val phone = apps.await()?.let { phone(it, map) }
                val orphans = orphans(root, map)
                _state.value.copy(folders = map, big = found.big, phone = phone, orphans = orphans, installers = found.installers, scanning = false)
            }
            _state.update {
                if (it.root != root) it
                else result.fold({ n -> it.copy(folders = n.folders, big = n.big, phone = n.phone, orphans = n.orphans, installers = n.installers, scanning = false) },
                    { e -> it.copy(scanning = false, error = e.message ?: "Couldn't read this storage") })
            }
        }
    }

    private suspend fun appSizes(): List<AppSpace> {
        if (Build.VERSION.SDK_INT < 26 || !CacheCleaner.allowMeasuring(getApplication())) return emptyList()
        return sizes26()
    }

    @RequiresApi(26)
    private suspend fun sizes26(): List<AppSpace> = coroutineScope {
        val stats = getApplication<Application>().getSystemService(StorageStatsManager::class.java)
        pm.getInstalledApplications(0).chunked(40).map { some -> async(Dispatchers.IO) { some.mapNotNull { info ->
            val s = runCatching { stats.queryStatsForPackage(info.storageUuid, info.packageName, Process.myUserHandle()) }.getOrNull() ?: return@mapNotNull null
            // Program files on the card don't use the phone's space. Preinstalled ones are part of the system
            val onPhone = info.sourceDir.orEmpty().startsWith("/data/")
            val code = if (onPhone) s.appBytes else 0
            // Names are slow to read, and the smallest apps aren't listed
            val label = if (code + s.dataBytes >= 1_000_000) info.loadLabel(pm).toString() else info.packageName
            AppSpace(info.packageName, label, code, (s.dataBytes - s.cacheBytes).coerceAtLeast(0), s.cacheBytes)
        } } }.awaitAll().flatten().sortedByDescending { it.total }
    }

    private fun ghosts(folders: Map<String, Folder>): List<Ghost> = Traces.packages().map { t ->
        Ghost(t.pkg, t.label, listOf("data", "obb").sumOf { d -> folders["$PHONE/Android/$d/${t.pkg}"]?.size ?: 0 })
    }.sortedByDescending { it.files }

    private fun phone(apps: List<AppSpace>, folders: Map<String, Folder>): Phone {
        val space = device.phoneSpace()
        val flash = if (Build.VERSION.SDK_INT >= 26) runCatching {
            getApplication<Application>().getSystemService(StorageStatsManager::class.java).getTotalBytes(StorageManager.UUID_DEFAULT)
        }.getOrDefault(space.total) else space.total
        val df = runCatching { Platform.shell("df", "-k").second }.getOrDefault("")
        return Phone(flash, space.total, space.free, apps, ghosts(folders), systemParts(df), ownFiles(folders, PHONE))
    }
}

class SpaceActivity : ComponentActivity() {
    private val vm: SpaceViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            BackHandler { if (!vm.back()) finish() }
            TribridTheme { Screen(s, vm) { if (!vm.back()) finish() } }
        }
    }
}

private fun Context.size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)
private fun Context.files(path: String, focus: String? = null) =
    startActivity(Intent(this, FilesActivity::class.java).putExtra(FilesActivity.PATH, path).putExtra(FilesActivity.FOCUS, focus))
private fun Context.file(path: String) = files(path.substringBeforeLast('/'), path)
private fun Context.appInfo(pkg: String) = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
private fun Context.store(pkg: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))) }
}

@Composable
private fun Screen(s: SpaceState, vm: SpaceViewModel, back: () -> Unit) {
    val c = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var confirming by remember { mutableStateOf(false) }
    val pickedSize = s.orphans.filter { it.path in s.picked }.sumOf { it.size } + s.installers.filter { it.path in s.picked }.sumOf { it.size }
    Scaffold(
        bottomBar = {
            if (s.picked.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${s.picked.size} selected, ${c.size(pickedSize)}", Modifier.weight(1f))
                    TextButton(onClick = { confirming = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Space", fontWeight = FontWeight.Bold) },
                    navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
                    actions = { TextButton(onClick = vm::scan, enabled = !s.scanning) { Text("Scan again") } },
                )
                if (s.cards.isNotEmpty()) Chips(listOf(PHONE to "Phone") + s.cards.map { it.path to it.name }, s.root, vm::choose)
                Chips(View.entries.filter { it != View.APPS || s.root == PHONE }.map { it to it.label }, s.view, vm::show)
                if (s.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            if (s.error != null) item("error") { Text(s.error, Modifier.padding(8.dp, 16.dp), style = MaterialTheme.typography.titleMedium) }
            if (s.folders.isEmpty()) {
                if (s.scanning) item("wait") { Text("Adding up every file…", Modifier.padding(8.dp, 24.dp), color = muted) }
                return@LazyColumn
            }
            when (s.view) {
                View.OVERVIEW -> {
                    val p = s.phone
                    if (p == null) {
                        val card = s.cards.firstOrNull { it.path == s.root }
                        val used = card?.space?.let { it.total - it.free } ?: 0
                        val top = s.folders.values.filter { it.path.substringBeforeLast('/') == s.root }.sortedByDescending { it.size }
                        item("card") { Heading("${c.size(used)} used of ${c.size(card?.space?.total ?: 0)}") }
                        items(top, key = { it.path }) { f -> FolderRow(f, used) { vm.enter(f.path) } }
                    } else {
                        val used = p.total - p.free
                        item("used") { Heading("${c.size(used + p.os)} used of ${c.size(p.flash)}, ${c.size(p.free)} free") }
                        item("code") { Bar("Apps", "Program files", p.code, p.flash) { vm.show(View.APPS) } }
                        item("data") { Bar("App data", "Saved by apps, including downloads kept inside them", p.data, p.flash) { vm.show(View.APPS) } }
                        item("cache") { Bar("App cache", "Can be cleared from App cache", p.cache, p.flash) { vm.show(View.APPS) } }
                        item("files") { Bar("Your files", "Photos, downloads, chat media and other folders", p.files, p.flash) { vm.enter(PHONE) } }
                        if (p.ghosts.isNotEmpty()) item("ghosts") {
                            Bar("Apps that are gone", "What ${if (p.ghosts.size == 1) "1 app" else "${p.ghosts.size} apps"} left on the phone. Tap to see and remove", p.ghostFiles, p.flash) { c.startActivity(Intent(c, TracesActivity::class.java)) }
                        }
                        item("hidden") { Bar("Android's private data", "In use, but no app may look inside: compiled apps, databases, logs, updates, and the inner data of missing apps", p.hidden, p.flash, null) }
                        item("os") { Bar("Android system", "Fixed. Removing preinstalled apps doesn't shrink it", p.os, p.flash, null) }
                        if (p.system.isNotEmpty()) {
                            item("inside") { Heading("Inside Android system") }
                            items(p.system, key = { it.detail }) { Bar(it.name, it.detail, it.bytes, p.os, null) }
                            item("rest") { Bar("Reserved", "Firmware, recovery, and the gap between advertised and real size", (p.os - p.system.sumOf { it.bytes }).coerceAtLeast(0), p.os, null) }
                        }
                    }
                }
                View.FOLDERS -> {
                    val here = s.folders[s.folder]
                    val loose = (here?.size ?: 0) - s.inside.sumOf { it.size }
                    item("here") {
                        Heading("${if (s.folder == s.root) s.rootName else s.folder.removePrefix(s.root + "/")}, ${c.size(here?.size ?: 0)}")
                        Row {
                            if (s.folder != s.root) TextButton(onClick = { vm.enter(s.folder.substringBeforeLast('/')) }) { Text("Up") }
                            TextButton(onClick = { c.files(s.folder) }) { Text("Open in Files") }
                        }
                    }
                    items(s.inside, key = { it.path }) { f -> FolderRow(f, here?.size ?: 0) { vm.enter(f.path) } }
                    if (loose > 0) item("loose") { Bar("Everything else here", "Single files and folders under 1 MB", loose, here!!.size) { c.files(s.folder) } }
                }
                View.FILES -> items(s.big, key = { it.path }) { f ->
                    Bar(f.name, f.path.substringBeforeLast('/').removePrefix(s.root).ifEmpty { "/" } + ", " +
                        DateUtils.formatDateTime(c, f.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH),
                        f.size, s.big[0].size) { c.file(f.path) }
                }
                View.LEFTOVERS -> {
                    item("orphanhead") {
                        Heading("Folders without an app")
                        Text(if (s.orphans.isEmpty()) "None found." else "Android doesn't know the apps these belong to. They may still hold saves or downloads, so look inside if unsure.",
                            Modifier.padding(horizontal = 8.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    items(s.orphans, key = { it.path }) { f ->
                        Pick(f.path.substringAfterLast('/'), f.path.removePrefix(s.root + "/").substringBeforeLast('/'), if (f.size > 0) c.size(f.size) else "under 1 MB",
                            f.path in s.picked, { c.files(f.path) }) { vm.pick(f.path) }
                    }
                    item("apkhead") {
                        Heading("App installers")
                        Text(if (s.installers.isEmpty()) "None found." else "APK files and app backups. Installed apps keep working without them.",
                            Modifier.padding(horizontal = 8.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    items(s.installers, key = { it.path }) { f ->
                        val folder = f.path.substringBeforeLast('/')
                        Pick(f.name, folder.removePrefix(s.root).trim('/').ifEmpty { s.rootName }, c.size(f.size), f.path in s.picked, { c.file(f.path) }) { vm.pick(f.path) }
                    }
                }
                View.APPS -> {
                    val apps = s.phone?.apps.orEmpty().filter { it.total >= 1_000_000 }
                    if (apps.isEmpty()) item("none") { Text("Start the service to measure apps.", Modifier.padding(8.dp, 24.dp), color = muted) }
                    items(apps, key = { it.pkg }) { a ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { vm.look(a) }.padding(8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(a.pkg)
                            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                                Text(a.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("App ${c.size(a.code)}, data ${c.size(a.data)}, cache ${c.size(a.cache)}", color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(if (s.removing == a.pkg) "Working…" else c.size(a.total), fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Delete ${s.picked.size} ${if (s.picked.size == 1) "item" else "items"}?") },
        text = { Text("Frees ${c.size(pickedSize)}. Folders are deleted with everything in them. This can't be undone.") },
        confirmButton = { TextButton(onClick = { confirming = false; vm.deletePicked() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
    )
    var clearing by remember { mutableStateOf<AppSpace?>(null) }
    s.app?.let { a -> AppSheet(a, s, vm) { clearing = a; vm.look(null) } }
    clearing?.let { a ->
        AlertDialog(
            onDismissRequest = { clearing = null },
            title = { Text("Clear all data of ${a.label}?") },
            text = {
                Text((if (vm.isPart(a.pkg)) "This is part of Android. Clearing it can delete things such as contacts, messages or alarms, or upset other apps. " else "") +
                    "Deletes its logins, settings, saves and the files it keeps in its own folders, as if it was just installed. This can't be undone.")
            },
            confirmButton = { TextButton(onClick = { clearing = null; vm.clear(a) }) { Text("Clear data", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { clearing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AppSheet(a: AppSpace, s: SpaceState, vm: SpaceViewModel, clear: () -> Unit) {
    val c = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val open = remember(a) { c.packageManager.getLaunchIntentForPackage(a.pkg) }
    ModalBottomSheet(onDismissRequest = { vm.look(null) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(a.pkg)
                Column(Modifier.padding(start = 16.dp)) {
                    Text(a.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("App ${c.size(a.code)}, data ${c.size(a.data)}, cache ${c.size(a.cache)}", color = muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("Its files", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium)
            if (s.places == null) Text("Looking…", color = muted)
            for (path in s.places.orEmpty()) Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { vm.look(null); c.files(path) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                val root = (listOf(PHONE to "Phone") + s.cards.map { it.path to it.name }).first { path.startsWith(it.first + "/") }
                Text("${root.second}, ${path.removePrefix(root.first + "/").substringBeforeLast('/')}", Modifier.weight(1f), color = MaterialTheme.colorScheme.secondary)
                Text(s.folders[path]?.let { c.size(it.size) } ?: if (path.startsWith(s.root + "/")) "under 1 MB" else "", color = muted)
            }
            Text(if (s.places?.isEmpty() == true) "None that can be opened. What it has is in its private storage, which Android closes to everything but the app itself unless the phone is rooted."
                else "The rest is in its private storage, which Android closes to everything but the app itself unless the phone is rooted.",
                Modifier.padding(top = 4.dp), color = muted, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (vm.canClear(a.pkg)) OutlinedButton(onClick = clear) { Text("Clear data", color = MaterialTheme.colorScheme.error) }
                if (open != null) OutlinedButton(onClick = { vm.look(null); c.startActivity(open) }) { Text("Open") }
                OutlinedButton(onClick = { vm.look(null); c.appInfo(a.pkg) }) { Text("App settings") }
            }
        }
    }
}

@Composable
private fun Pick(name: String, where: String, size: String, on: Boolean, look: () -> Unit, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = toggle).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, { toggle() })
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("$size, $where", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = look) { Text("Look") }
    }
}

@Composable
private fun <T> Chips(options: List<Pair<T, String>>, chosen: T, choose: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) FilterChip(value == chosen, { if (value != chosen) choose(value) }, { Text(label) })
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(8.dp, 16.dp, 8.dp, 4.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

@Composable
private fun FolderRow(f: Folder, of: Long, open: () -> Unit) {
    val name = f.path.substringAfterLast('/')
    Bar(if (name == ".android_secure") "Moved apps" else name,
        if (name == ".android_secure") "Apps on this card. Move them back from Apps on SD card" else "${f.files} ${if (f.files == 1) "file" else "files"}", f.size, of, open)
}

@Composable
private fun Bar(name: String, detail: String, bytes: Long, of: Long, open: (() -> Unit)?) {
    val c = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).then(if (open != null) Modifier.clickable(onClick = open) else Modifier).padding(8.dp, 10.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(name, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(c.size(bytes), fontWeight = FontWeight.Medium)
        }
        Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (of > 0) (bytes.toFloat() / of).coerceIn(0f, 1f) else 0f).background(MaterialTheme.colorScheme.secondary))
        }
    }
}
